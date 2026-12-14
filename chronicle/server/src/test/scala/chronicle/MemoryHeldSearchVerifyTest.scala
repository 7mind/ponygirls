package chronicle

import chronicle.storage.memory.{MemoryArchive,MemoryHeldRestoreSwitch,MemoryPublications,MemorySearchUnits,MemorySearchVerify}
import java.util.UUID
import ponygirls.retrieval.*
import scala.collection.immutable.TreeMap

final class MemoryHeldSearchVerifyTest extends HeldSearchVerifyContract(MemoryPiecesPreparationFixture) with HeldInventoryKeepsDamagedPostingReady {
  private def archive(a: SessionArchive): MemoryArchive = a.asInstanceOf[MemoryArchive]
  def verifyLane(a: SessionArchive): HeldSearchVerify.Lane = new MemorySearchVerify(archive(a)).heldLane
  def switchLane(a: SessionArchive): HeldRestoreSwitch.Lane = new MemoryHeldRestoreSwitch(archive(a))
  def beforeProof(a: SessionArchive,generation: UUID,count: Int): Unit = ()
  private def postings(a: MemoryArchive): MemoryPublications =
    classOf[MemoryArchive].getDeclaredMethod("publications").invoke(a).asInstanceOf[MemoryPublications]
  def legacyState(a: SessionArchive,generation: UUID): Any = archive(a).locked {
    val kept=classOf[MemoryArchive].getDeclaredMethod("generations").invoke(archive(a)).asInstanceOf[scala.collection.mutable.Map[UUID,Product]]
    val p=postings(archive(a)); val entries=p.entries.iterator.filter(_._2.origin==generation).toMap
    (kept(generation),entries,entries.keysIterator.flatMap(id => p.vectorReferences.get(id).map(k => id -> (k,p.textVectors.get(k)))).toMap)
  }
  def dropPosting(a: SessionArchive,id: UUID): Unit = archive(a).locked {
    assert(postings(archive(a)).entries.remove(id).nonEmpty)
  }
  test("the actual dense posting, not the slot substituted for it, supplies the legacy tie") {
    plant(SpaceForm.Piece,4,false) { p =>
      p.install(); val a=archive(p.a); val id=p.piece
      a.locked {
        val entries=postings(a).entries; entries(id)=entries(id).copy(ordinal=Some(19))
      }
      assertEquals(run(p.a)._2.map(_.result),List(HeldSearchVerify.Result.Legacy(HeldPiecesProof.Reason.Posting)))
    }
  }

  // Mutate the fixture's real immutable index root under its archive and Rows locks. No journal,
  // pin, progress or folded digest is changed, nor is a false read furnished to the verifier.
  def changeIndex(a: SessionArchive,receipt: HeldRestoreJournal.Receipt,damage: String): Unit = archive(a).locked {
    val units=archive(a).publicationSearchUnits
    def field(obj: AnyRef,name: String): java.lang.reflect.Field = {
      // The compiler may give a private member a qualified name (it does once an inner class reads it).
      val f=obj.getClass.getDeclaredFields.find(f => f.getName==name || f.getName.endsWith("$$"+name)).getOrElse(throw new NoSuchFieldException(name)); f.setAccessible(true); f
    }
    def get(p: Product,name: String): Any = p.productElement(p.productElementNames.indexOf(name))
    def copy(p: Product,change: (String,Any)*): Product = {
      val replacements=change.toMap
      val m=p.getClass.getMethods.find(_.getName=="copy").get; m.setAccessible(true)
      m.invoke(p,p.productElementNames.zip(p.productIterator).map((field,value) => replacements.getOrElse(field,value).asInstanceOf[AnyRef]).toSeq*).asInstanceOf[Product]
    }
    val state=field(units,"state").get(units)
    val rows=state.getClass.getMethod("rows").invoke(state)
    rows.synchronized {
      val rootField=field(rows,"root"); val root=rootField.get(rows).asInstanceOf[Product]
      val namespaces=get(root,"namespaces").asInstanceOf[Map[String,Product]]; val ns=SessionProjection.piecesNamespace
      val old=namespaces(ns); val manifest=get(old,"manifest").asInstanceOf[Option[Product]].get
      val changed=damage match {
        case "attributes" | "header" =>
          val heads=get(manifest,"heads").asInstanceOf[TreeMap[String,Product]]; val source=receipt.at.session.toString
          val head=heads(source); val record=get(head,"record").asInstanceOf[ManifestRecord]
          val update=if(damage=="header") record.copy(admissionOwner=Some("wrong-owner")) else {
            val pairs=record.description.attributes
            record.copy(description=record.description.copy(attributes=pairs.updated(0,pairs.head.copy(value=AttributeValue("different")))))
          }
          copy(manifest,"heads" -> heads.updated(source,copy(head,"record" -> update)))
        case "component" | "tie" | "missing-slot" =>
          val parts=get(manifest,"parts").asInstanceOf[Map[Product,Product]]
          val (key,part)=parts.find((origin,_) => get(origin,"stage")==receipt.token.stage && get(origin,"first")==0).get
          val pieces=get(part,"pieces").asInstanceOf[Vector[Option[Product]]]; val piece=pieces.head.get
          val dirty=damage match {
            case "missing-slot" => None
            case "tie" => Some(copy(piece,"ordinal" -> HeldOrdinal.Legacy(None)))
            case _ => Some(copy(piece,"vector" -> Some(List(1d,0d,0d))))
          }
          copy(manifest,"parts" -> parts.updated(key,copy(part,"pieces" -> pieces.updated(0,dirty))))
      }
      rootField.set(rows,copy(root,"namespaces" -> namespaces.updated(ns,copy(old,"manifest" -> Some(changed)))))
    }
  }

  test("a head enumeration that returns a key which does not advance is an unproved finding, not a loop") {
    import java.lang.reflect.{InvocationTargetException,Proxy}
    def proxy[T <: AnyRef](face: Class[T],real: T)(over: (String,Array[AnyRef],() => AnyRef) => AnyRef): T = face.cast(Proxy.newProxyInstance(face.getClassLoader,Array[Class[?]](face),(_,m,a) => {
      val args=Option(a).getOrElse(Array.empty[AnyRef])
      over(m.getName,args,() => try m.invoke(real,args*) catch { case e: InvocationTargetException => throw e.getCause })
    }))
    plant(SpaceForm.Piece,4,false) { p =>
      p.install()
      var seen=List.empty[ManifestRecord]
      val (clean,observed)=run(p.a,selected=real => new HeldSearchVerify.Lane {
        def read[A](step: HeldSearchVerify.Step)(work: HeldSearchVerify.Reading => A): A = real.read(step) { at =>
          work(proxy(classOf[HeldSearchVerify.Reading],at) { (name,_,call) =>
            if(name!="index") call() else proxy(classOf[RetrievalReads],at.index) { (method,args,real) =>
              if(method=="manifestRecords" && args(0).asInstanceOf[Option[String]].nonEmpty && seen.nonEmpty) seen
              else { val made=real(); if(method=="manifestRecords") seen=made.asInstanceOf[List[ManifestRecord]]; made }
            }
          })
        }
      })
      assert(!clean)
      assert(observed.exists { case HeldSearchVerify.Finding(HeldSearchVerify.Address.Manifest(Some(id)),HeldSearchVerify.Result.Unproved(HeldSearchVerify.Step.ManifestSeek,HeldSearchVerify.Failure.NonAdvancingSeek)) => id==p.id.toString; case _ => false })
    }
  }
}
