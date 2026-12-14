package chronicle

import io.circe.Json
import java.util.UUID
import scala.collection.immutable.TreeMap
import chronicle.storage.memory.{MemoryArchive,MemoryPublications}
import ponygirls.retrieval.{ManifestAuthority,RestoreSpec}
import ponygirls.retrieval.MemoryRetrieval.{Cell,Joint}
import HeldRestoreJournal.Row

/** The damages of the omission contract, each the change of one stored component of the installed restoration. Neither
  * the contract nor a fixture writes a row through the product journal: a store plants the component in its own stored
  * form. The origin pin and the attempt authority are components only of a store that records them as fields of its own
  * (SeparatelyStoredHeldOmissionMapping); a store that derives them from the seal inputs has no such damage. */
private[chronicle] enum HeldOmissionDamage {
  case MissingReceipt
  case Birth(revision: UUID)
  case Life(epoch: Long)
  case Metadata(revision: String)
  case OriginPin(id: String)
  case AttemptAuthority(authority: ManifestAuthority)
}

private[chronicle] trait HeldOmissionDamageFixture extends munit.Assertions {
  import HeldOmissionDamage.*

  /** A birth is an input to the mapping, not independently editable from its derived identities on every store. */
  def birthRequest(original: Row,binding: HeldPiecesProof.Binding,proof: => HeldPiecesWork.Row): RestoreSpec = original.seal.request

  def plant(archive: SessionArchive,lane: HeldRestoreSwitch.Lane,original: Row,damage: HeldOmissionDamage): Unit

  /** Capture what the store holds before the plant, and return the one operation that witnesses the stored damage: the
    * contract calls it right after the plant, before the ordinary writer, and again after the writer's refusal. This
    * default compares the row the product reads with the expected row. A store whose canonical decoder refuses the
    * damaged row (a receipt life that is not the target's) overrides it with a witness of the native stored field and
    * of every other stored field unchanged; it never turns the decoder's refusal into a typed answer. */
  def witness(archive: SessionArchive,lane: HeldRestoreSwitch.Lane,original: Row,damage: HeldOmissionDamage,expected: Row): () => Unit =
    () => assertEquals(lane.read(original.cursor.session,None)(_.journal.current),Some(expected))

  def publishedCount(archive: SessionArchive,id: UUID,generation: UUID): Int
}

private[chronicle] object HeldOmissionDamageFixture {
  import HeldOmissionDamage.*

  private def field[A](instance: AnyRef,name: String): A = {
    val member=instance.getClass.getDeclaredField(name)
    member.setAccessible(true)
    member.get(instance).asInstanceOf[A]
  }

  val memory: HeldOmissionDamageFixture = new HeldOmissionDamageFixture {
    def plant(archive: SessionArchive,lane: HeldRestoreSwitch.Lane,original: Row,damage: HeldOmissionDamage): Unit = {
      val id=original.cursor.session
      lane.preparation.unit(id,false) { scope =>
        // The latest-row cell and its anchors participate in the same immutable retrieval root.
        val journal=scope.journal
        val joint=field[Joint](journal,"j"); val cell=field[Cell[Product]](journal,"cell")
        val state=joint.get(cell); val latest=state.productElement(0).asInstanceOf[TreeMap[UUID,Row]]
        val r=latest(id)
        assertEquals(r,original)
        val changed=damage match {
          case MissingReceipt => r.copy(receipt=None)
          case Birth(revision) =>
            val b=r.seal.binding; val binding=b.copy(source=b.source.copy(firstRevision=revision))
            r.copy(seal=r.seal.copy(binding=binding),receipt=r.receipt.map(_.copy(binding=binding)))
          case Life(epoch) => r.copy(receipt=r.receipt.map(v => v.copy(life=v.life.copy(epoch=epoch))))
          case Metadata(revision) => r.copy(receipt=r.receipt.map(v => v.copy(head=v.head.copy(metadataRevision=revision))))
          case OriginPin(id) =>
            def pin(spec: RestoreSpec)=spec.copy(held=spec.held.copy(pin=spec.held.pin.copy(id=id)))
            r.copy(seal=r.seal.copy(request=pin(r.seal.request)),effective=pin(r.effective))
          case AttemptAuthority(authority) =>
            def target(spec: RestoreSpec)=spec.copy(target=spec.target.copy(authority=authority))
            r.copy(seal=r.seal.copy(request=target(r.seal.request)),effective=target(r.effective))
        }
        val copy=state.getClass.getMethods.find(_.getName=="copy").get
        copy.setAccessible(true)
        joint.set(cell,copy.invoke(state,latest.updated(id,changed),state.productElement(1).asInstanceOf[AnyRef]).asInstanceOf[Product])
      }
    }

    def publishedCount(archive: SessionArchive,id: UUID,generation: UUID): Int = archive.asInstanceOf[MemoryArchive].locked {
      val p=classOf[MemoryArchive].getDeclaredMethod("publications").invoke(archive).asInstanceOf[MemoryPublications]
      val stored=field[scala.collection.mutable.Map[UUID,Product]](p,"versions")(generation)
      val columns=stored.productElementNames.toVector
      assertEquals(stored.productElement(columns.indexOf("session")).asInstanceOf[UUID],id)
      stored.productElement(columns.indexOf("pieces")).asInstanceOf[Int]
    }
  }

  val postgres: HeldOmissionDamageFixture = new HeldOmissionDamageFixture {
    private def db(archive: SessionArchive)=archive.asInstanceOf[PostgresArchive].db
    def plant(archive: SessionArchive,lane: HeldRestoreSwitch.Lane,original: Row,damage: HeldOmissionDamage): Unit = {
      // Each member names the components of the stored checkpoint that it replaces; nothing else of the row is written.
      val fields: List[(String,Json)]=damage match {
        case MissingReceipt => List("{receipt}"->Json.Null)
        case Birth(revision) => List("{source,1}"->Json.fromString(revision.toString))
        case Life(epoch) => List("{receipt,0,0}"->Json.fromLong(epoch))
        case Metadata(revision) => List("{receipt,1,2}"->Json.fromString(revision))
        case OriginPin(id) => List("{origin,4}"->Json.fromString(id))
        case AttemptAuthority(authority) =>
          List("{target,2}"->Json.fromString(authority.build),"{target,3}"->authority.claim.fold(Json.Null)(Json.fromString))
      }
      db(archive).transaction { c =>
        fields.foreach { (path,value) =>
          assertEquals(Sql.exec(c,"""UPDATE ch_held_restore_preparation SET checkpoint=jsonb_set(checkpoint,?::text[],?::jsonb,false)
            WHERE session_id=? AND attempt=?""",path,value.noSpaces,original.cursor.session,original.cursor.attempt),1)
        }
      }
    }

    override def witness(archive: SessionArchive,lane: HeldRestoreSwitch.Lane,original: Row,damage: HeldOmissionDamage,expected: Row): () => Unit = {
      def physical = db(archive).transaction { c =>
        Sql.one(c,"""SELECT attempt,stage_id,epoch,version,ordinal FROM ch_held_restore_preparation
          WHERE session_id=? ORDER BY ordinal DESC LIMIT 1""",original.cursor.session)(r =>
          (r.getObject(1,classOf[UUID]),Option(r.getString(2)),r.getLong(3),r.getString(4),r.getLong(5))).get
      }
      val before=physical
      assertEquals(before._1,original.cursor.attempt)
      assertEquals(before._2,original.stage.map(_.stage.id))
      val decoded=super.witness(archive,lane,original,damage,expected)
      () => { assertEquals(physical,before); decoded() }
    }

    def publishedCount(archive: SessionArchive,id: UUID,generation: UUID): Int = db(archive).transaction { c =>
      Sql.one(c,"""SELECT g.pieces FROM ch_sources s JOIN ch_generation_lineage g ON g.generation=s.published
        WHERE s.id=? AND g.generation=?""",id,generation)(_.getInt(1)).get
    }
  }
}
