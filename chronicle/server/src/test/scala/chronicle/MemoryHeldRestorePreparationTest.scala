package chronicle

import chronicle.storage.memory.{MemoryArchive,MemoryHeldRestorePreparation}

final class MemoryHeldRestorePreparationTest extends MemoryHeldRestoreCases(MemoryPiecesPreparationFixture)

private abstract class MemoryHeldRestoreCases(backend: PiecesPreparationContract.Backend) extends HeldRestorePreparationContract(backend) with PhysicallyReclaimedHeldRestoreCases {
  def lane(a: SessionArchive)=new MemoryHeldRestorePreparation(a.asInstanceOf[MemoryArchive])
  def maintenance(a: SessionArchive): Unit = { import cats.effect.unsafe.implicits.global; val m=a.asInstanceOf[MemoryArchive]; (m.sweepStaged *> m.collectIndex).unsafeRunSync() }
  def ordinals(a: SessionArchive,g: java.util.UUID,n: Int)=Vector.tabulate(n)(Some(_))
  def completePhysicalCollection(a: SessionArchive,token: ponygirls.retrieval.StageToken): Unit = ()
  def firstPart(a: SessionArchive,token: ponygirls.retrieval.StageToken): () => Boolean = {
    import chronicle.storage.memory.MemorySearchUnits
    // The compiler may give the private member a qualified name (it does once an inner class reads it).
    val archive=a.asInstanceOf[MemoryArchive]
    val field=classOf[MemorySearchUnits].getDeclaredFields.find(f => f.getName=="state" || f.getName.endsWith("$$state")).getOrElse(throw new NoSuchFieldException("state")); field.setAccessible(true)
    val state=field.get(archive.publicationSearchUnits); val rows=state.getClass.getMethod("rows").invoke(state)
    val has=classOf[ponygirls.retrieval.MemoryRetrieval.Rows].getMethod("hasManifestPart",classOf[ponygirls.retrieval.StageToken],classOf[Int])
    () => archive.locked(has.invoke(rows,token,Integer.valueOf(0)).asInstanceOf[Boolean])
  }
  def damagePosting(a: SessionArchive,chunk: java.util.UUID): Unit = {
    val m=a.asInstanceOf[MemoryArchive]; m.locked {
      val pubs=classOf[MemoryArchive].getDeclaredMethod("publications").invoke(m).asInstanceOf[chronicle.storage.memory.MemoryPublications]
      assert(pubs.entries.remove(chunk).nonEmpty)
    }
  }

  def changeHeldLeaf(a: SessionArchive,id: java.util.UUID): () => (() => Unit) = {
    val archive=a.asInstanceOf[MemoryArchive]
    val pub=classOf[MemoryArchive].getDeclaredMethod("publications").invoke(archive).asInstanceOf[chronicle.storage.memory.MemoryPublications]
    val (key,original)=archive.locked { val key=pub.vectorReferences(id); key -> pub.textVectors(key) }
    val replacement=List(-1d,0d,0d); assertNotEquals(original,replacement)
    () => { archive.locked { pub.textVectors.update(key,replacement) }; () => archive.locked { pub.textVectors.update(key,original) } }
  }
  def clearDisabledTarget(a: SessionArchive): Unit = {
    val m=a.asInstanceOf[MemoryArchive]; m.locked {
      classOf[MemoryArchive].getDeclaredMethod("targets").invoke(m).asInstanceOf[scala.collection.mutable.Map[String,OwnerTarget]].remove(PiecesPreparationContract.Owner); ()
    }
  }
  test("archive admission refuses a competing creator without leaving a proof or target") { fixture({ (f,h,_,l) =>
    val p=new HeldRestoreWriter(l); val cursor=p.open(h.id).asInstanceOf[HeldRestorePreparation.Outcome.More].cursor
    l.unit(h.id,false) { _ =>
      val (_,task)=UploadHooks.started("blocked-memory-restore")(p.advance(cursor,1))
      assertEquals(intercept[StorageFailure](UploadHooks.outcome(task)).failureClass,StorageFailureClass.ConflictWithWriter)
    }; assertEquals(p.open(h.id),HeldRestorePreparation.Outcome.More(cursor)); assert(!f.readIndex((i,_) => i.incarnation(h.id.toString)).live)
  })}
}
