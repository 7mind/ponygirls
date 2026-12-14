package chronicle {

import java.util.UUID
import ponygirls.retrieval.*
import HeldRestoreJournal.{Receipt,Row}

/** These are intentionally inconsistent journal/index pairs, not legal journal transitions. */
private[chronicle] trait HeldMixedInstallFixture {
  import HeldMixedInstallFixture.*
  def plantReceipt(plant: ReceiptOnly): Unit
  def eraseReceipt(plant: HeadOnly): Unit
}

private[chronicle] object HeldMixedInstallFixture extends munit.Assertions {
  final case class ReceiptOnly private[HeldMixedInstallFixture] (sealedRow: Row, receipt: Receipt) {
    def source: UUID = sealedRow.cursor.session
  }
  final case class HeadOnly private[HeldMixedInstallFixture] (installedRow: Row, receipt: Receipt) {
    def source: UUID = installedRow.cursor.session
  }

  /** An ordinary head of `source` replaced, in one committing unit, by one in a new life with the given projection
    * (the projection's version is the version it replaces; its pin is another). Each store plants it in its own form. */
  final case class ForeignInstall(source: UUID,projection: SourceProjection,request: String)

  /** The stores whose generic head install runs in one call (memory, opaque memory, PostgreSQL): detach and install on one writer. */
  def genericForeignInstall(f: PiecesPreparationContract.Fixture,plant: ForeignInstall): Unit =
    f.verifyWrite { (i,_) =>
      PiecesPurge.detach(i,plant.source.toString)
      HeadDualWrite.install(i,plant.projection,plant.request)
    }

  /** Wrap the product's lane, not the lane used for plant readback. A refused snapshot (even
    * one that ran the callback) is not an observation returned to the switch. */
  final class Recovery(real: HeldRestoreSwitch.Lane,failure: StorageFailure) extends HeldRestoreSwitch.Lane {
    private var lost=Option.empty[UUID]
    private var observations=0
    def preparation: HeldRestoreWork.Lane=real.preparation
    def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A =
      try real.write(id)(work)
      catch { case e: StorageFailure if e eq failure => lost=Some(id); throw e }
    def read[A](id: UUID,ended: Option[String])(work: HeldRestoreSwitch.Read => A): A =
      if(!lost.contains(id)) real.read(id,ended)(work)
      else {
        var completed=0
        val answer=real.read(id,ended) { at =>
          val result=work(at)
          completed+=1
          result
        }
        observations+=completed
        answer
      }
    def assertObserved(seen: StorageFailure): Unit = {
      assert(seen eq failure)
      assertEquals(seen.getSuppressed.toList,Nil,"secondary recovery read errors")
      assertEquals(observations,1,"completed product recovery reads after the injected failure")
    }
  }

  private final case class Point(row: Option[Row],anchor: Option[StageToken],life: Incarnation,head: Option[ManifestHead],status: StageStatus)
  private def point(index: RetrievalReads,journal: HeldRestoreJournal.Reader,t: StageToken): Point =
    Point(journal.current,journal.anchor(t.incarnation,t.version),index.incarnation(t.source),index.manifestHead(t.source),index.stageStatus(t))
  private def read(lane: HeldRestoreSwitch.Lane,r: Row): Point =
    lane.read(r.cursor.session,None)(s => point(s.index,s.journal,r.stage.get.stage))
  private def sealedPoint(r: Row): Point = {
    val t=r.stage.get.stage
    assert(t.incarnation.live)
    assertEquals(r.phase,HeldRestoreJournal.Phase.Sealed)
    assert(r.verification.exists(_.sealedVersion))
    assertEquals(r.receipt,None)
    assertEquals(r.effective.target.expected,None)
    Point(Some(r),Some(t),t.incarnation,None,StageStatus(r.appended,r.verification,None))
  }
  private def installedPoint(r: Row,receipt: Receipt): Point = {
    val prior=sealedPoint(r)
    assertEquals(receipt,r.installed(prior.life,receipt.head))
    prior.copy(row=Some(r.copy(receipt=Some(receipt))),head=Some(receipt.head),status=prior.status.copy(installed=Some(receipt.head.pin)))
  }

  def captureInstall[A](work: (HeldRestoreWork.Scope,Option[String]) => A)
    (s: HeldRestoreWork.Scope,xid: Option[String]): (A,Row,Receipt) = {
    val before=s.journal.current.get
    assertEquals(point(s.index,s.journal,before.stage.get.stage),sealedPoint(before))
    val answer=work(s,xid)
    val receipt=s.journal.current.flatMap(_.receipt).get
    assertEquals(point(s.index,s.journal,before.stage.get.stage),installedPoint(before,receipt))
    (answer,before,receipt)
  }

  /** The work must return with the real receipt and installed stage in its writer, then that writer
    * must abort before we use the receipt. The sentinel and planting errors are not the lost reply. */
  def receiptOnly[A](lane: HeldRestoreSwitch.Lane,id: UUID,fixture: => HeldMixedInstallFixture,failure: StorageFailure)
    (work: (HeldRestoreWork.Scope,Option[String]) => A): Nothing = {
    val rollback=new IllegalStateException("abort the held installation before submission")
    var captured=Option.empty[(Row,Receipt)]
    val aborted=try {
      lane.write(id) { (s,xid) =>
        val (_,before,receipt)=captureInstall(work)(s,xid)
        assert(captured.isEmpty)
        captured=Some(before -> receipt)
        throw rollback
      }
      false
    } catch { case e: IllegalStateException if e eq rollback =>
      assertEquals(e.getSuppressed.toList,Nil)
      true
    }
    assert(aborted,"installation writer did not abort")
    val (before,receipt)=captured.get
    val sealedBefore=sealedPoint(before)
    assertEquals(read(lane,before),sealedBefore,"joint rollback before receipt-only plant")
    fixture.plantReceipt(ReceiptOnly(before,receipt))
    assertEquals(read(lane,before),sealedBefore.copy(row=Some(before.copy(receipt=Some(receipt)))),"receipt-only plant readback")
    throw failure
  }

  /** The caller has returned from the committing writer (or the walk that called it). */
  def headOnly(lane: HeldRestoreSwitch.Lane,sealedRow: Row,receipt: Receipt,fixture: HeldMixedInstallFixture): Unit = {
    val before=installedPoint(sealedRow,receipt)
    val installed=before.row.get
    assertEquals(read(lane,installed),before,"committed switch before head-only plant")
    fixture.eraseReceipt(HeadOnly(installed,receipt))
    assertEquals(read(lane,installed),before.copy(row=Some(installed.copy(receipt=None))),"head-only plant readback")
  }

  def postgres(archive: SessionArchive): HeldMixedInstallFixture = new HeldMixedInstallFixture {
    private val db=archive.asInstanceOf[PostgresArchive].db
    def plantReceipt(plant: ReceiptOnly): Unit = db.transaction { c =>
      val r=plant.receipt; val life=r.life; val head=r.head
      assertEquals(Sql.exec(c,"""UPDATE ch_held_restore_preparation SET checkpoint=jsonb_set(checkpoint,'{receipt}',
        jsonb_build_array(jsonb_build_array(?::bigint,?::boolean),jsonb_build_array(?::text,?::text,?::text)))
        WHERE session_id=? AND attempt=? AND stage_id=? AND checkpoint->'receipt'='null'::jsonb
          AND ordinal=(SELECT max(ordinal) FROM ch_held_restore_preparation WHERE session_id=?)""",
        life.epoch,life.live,head.pin.version,head.pin.id,head.metadataRevision,plant.source,plant.sealedRow.cursor.attempt,r.token.stage.id,plant.source),1)
    }
    def eraseReceipt(plant: HeadOnly): Unit = db.transaction { c =>
      assertEquals(Sql.exec(c,"""UPDATE ch_held_restore_preparation SET checkpoint=jsonb_set(checkpoint,'{receipt}','null'::jsonb)
        WHERE session_id=? AND attempt=? AND stage_id=? AND checkpoint->'receipt'<>'null'::jsonb
          AND ordinal=(SELECT max(ordinal) FROM ch_held_restore_preparation WHERE session_id=?)""",
        plant.source,plant.installedRow.cursor.attempt,plant.receipt.token.stage.id,plant.source),1)
    }
  }
}
}

package chronicle.storage.memory {

import chronicle.*
import java.util.UUID
import ponygirls.retrieval.MemoryRetrieval
import HeldMixedInstallFixture.{HeadOnly,ReceiptOnly}

private[chronicle] object MemoryMixedInstallFixture extends munit.Assertions {
  // Only test code bypasses the journal's participant; borrow the native cell under archive exclusion.
  private def field[A](owner: AnyRef,name: String): A = {
    val member=owner.getClass.getDeclaredFields.find(f => f.getName==name || f.getName.endsWith("$$"+name)).get
    member.setAccessible(true)
    member.get(owner).asInstanceOf[A]
  }
  def apply(a: SessionArchive): HeldMixedInstallFixture = new HeldMixedInstallFixture {
    private val archive=a.asInstanceOf[MemoryArchive]
    private def replace(before: HeldRestoreJournal.Row,after: HeldRestoreJournal.Row): Unit = archive.locked {
      val state=field[MemorySearchUnits.State](archive.publicationSearchUnits,"state")
      val rows=field[MemoryRetrieval.Rows](state,"rows")
      val cell=field[MemoryRetrieval.Cell[MemoryHeldRestoreJournal.State]](state,"heldRestore")
      rows.unit { joint =>
        val stored=joint.get(cell); val id=before.cursor.session
        assertEquals(stored.latest.get(id),Some(before))
        joint.set(cell,stored.copy(latest=stored.latest.updated(id,after)))
      }
    }
    def plantReceipt(plant: ReceiptOnly): Unit = replace(plant.sealedRow,plant.sealedRow.copy(receipt=Some(plant.receipt)))
    def eraseReceipt(plant: HeadOnly): Unit = replace(plant.installedRow,plant.installedRow.copy(receipt=None))
  }
  def pointer(a: SessionArchive,id: UUID): Option[UUID] = {
    val archive=a.asInstanceOf[MemoryArchive]
    archive.locked {
      val values=classOf[MemoryArchive].getDeclaredMethod("published").invoke(archive)
        .asInstanceOf[scala.collection.mutable.Map[UUID,(chronicle.api.ContentView,?,?)]]
      values.get(id).flatMap(_._1.generationId)
    }
  }
  def posting(a: SessionArchive,id: UUID): Boolean = {
    val archive=a.asInstanceOf[MemoryArchive]
    archive.locked {
      classOf[MemoryArchive].getDeclaredMethod("publications").invoke(archive).asInstanceOf[MemoryPublications].entries.contains(id)
    }
  }
  def retired(a: SessionArchive,generation: UUID): Boolean = {
    val archive=a.asInstanceOf[MemoryArchive]
    archive.locked {
      val retired=classOf[MemoryArchive].getDeclaredMethod("retired")
      retired.setAccessible(true)
      retired.invoke(archive).asInstanceOf[scala.collection.mutable.Set[UUID]].contains(generation)
    }
  }
}
}
