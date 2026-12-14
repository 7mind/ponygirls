package chronicle.storage.clickhouse

import chronicle.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import ponygirls.clickhouse.{ReadView, Row as NativeRow}
import ponygirls.retrieval.*
import scala.util.control.NonFatal

/** Dark installation: the pieces pointer and the receipt are part of the same named native block. */
private[clickhouse] final class ClickHouseHeldRestoreSwitch(storage: ClickHouseStorage, units: ClickHouseSearchUnits, deployed: IndexProfile)
    extends HeldRestoreSwitch.Lane {
  import ClickHouseHeldRestoreSwitch.*
  import ChronicleKinds.HeldPieces

  val preparation: ClickHouseHeldRestorePreparation = new ClickHouseHeldRestorePreparation(storage, units, deployed)

  /** What this lane instance knows of its own engine calls that RETURNED, by the xid it hands to `work`: a call that returned
    * normally with its committed image (nonce included), or one that ended by the error of its own callback (nothing of the
    * unit exists). In memory only, taken by the recovery read of that xid, at most [[Kept]], dropped with the lane. A call that
    * ended any other way (wire failure, deadline, unknown outcome, an error thrown after the commit) leaves none. */
  private val records = new java.util.LinkedHashMap[String, Record]() {
    override def removeEldestEntry(eldest: java.util.Map.Entry[String, Record]): Boolean = size() > Kept
  }
  private def keep(xid: String, record: Record): Unit = records.synchronized { records.put(xid, record); () }
  private def take(xid: String): Option[Record] = records.synchronized(Option(records.remove(xid)))

  def write[A](id: UUID)(work: (HeldRestoreWork.Scope, Option[String]) => A): A = {
    val xid = s"$Install/${UUID.randomUUID()}"
    val intended = new AtomicReference[Option[(Image, A)]](None)
    val escaped = new AtomicReference[Option[Throwable]](None)
    def returned(done: A): A = { intended.get().foreach((after, _) => keep(xid, Returned(after))); done }
    try returned(storage.unit(Install) { raw => units.writeJoinedOn(raw) { (view, index) =>
      val before = ClickHouseHeldRestoreJournal.readEntry(view, id)
      val answer = preparation.joined(view, index, id)(s => try work(s, Some(xid)) catch { case NonFatal(t) => escaped.set(Some(t)); throw t })
      // A peer may have installed between the first read and writer admission; an empty writer
      // has no intended block. Otherwise capture the journal's actual nonce, not a reconstruction.
      ClickHouseHeldRestoreJournal.readEntry(view, id).filterNot(before.contains).foreach { entry =>
        image(view, index, id, entry).foreach(after => intended.set(Some(after -> answer)))
      }
      answer
    }}) catch {
      // The same error that left the unit's own callback: the engine committed nothing.
      case NonFatal(original) if escaped.get().exists(_ eq original) => keep(xid, Aborted); throw original
      case NonFatal(original) if StorageFailure.classOf(original).contains(StorageFailureClass.OutcomeUnknown) =>
      val (expected, answer) = intended.get().getOrElse(throw original)
      val exact = try units.readSnapshot { (view, _, index, _) =>
        ClickHouseHeldRestoreJournal.readEntry(view, id).filter(_ == expected.entry)
          .flatMap(image(view, index, id, _)).contains(expected)
      } catch { case NonFatal(read) => if (read ne original) original.addSuppressed(read); throw original }
      if (exact) answer else throw original
    }
  }

  private def image(view: ReadView, index: RetrievalReads, id: UUID, entry: NativeRow): Option[Image] = {
    val row = ClickHouseHeldRestoreRows.current(id, entry)
    row.receipt.flatMap { receipt =>
      val token = receipt.token.stage
      val journal = ClickHouseHeldRestoreJournal.read(view, id)
      val key = PiecesPreparationJournal.Key(id, receipt.binding.source.generation)
      val point = PiecesSwitch.point(index, id.toString)
      val anchor = journal.anchor(token.incarnation, token.version)
      val status = index.stageStatus(token)
      ClickHouseHeldPiecesInventory(view, index, id, storage, deployed).subject match {
        case subject: HeldPiecesWork.Subject.Ready if point == PiecesSwitch.IndexPoint(receipt.life, Some(receipt.head)) &&
            anchor.contains(token) && status == StageStatus(receipt.content, row.verification, Some(receipt.head.pin)) =>
          Some(Image(entry, subject, view.get(HeldPieces.name, HeldPieces.key(id)), anchor,
            ClickHousePiecesJournal.read(view).history(key), point, status))
        case _ => None
      }
    }
  }

  def read[A](id: UUID, ended: Option[String])(work: HeldRestoreSwitch.Read => A): A = {
    def observe(guard: ReadView => Unit): A = units.readSnapshot { (view, _, index, _) =>
      guard(view)
      ClickHouseHeldInstallRead(view, index, storage, deployed, id)(work)
    }
    // A snapshot cannot exclude a pending writer, and the neutral recovery assumes it does. Only a call of this lane that
    // returned is observed after it (the engine resolved it, whole or absent); any other xid is refused at once, never
    // waited for, and the neutral handler rethrows the original failure with this refusal suppressed.
    ended.map(take) match {
      case None | Some(Some(Aborted)) => observe(_ => ())
      case Some(Some(Returned(wrote))) =>
        // The neutral witness has no nonce: the recorded content under another nonce is not this call's receipt.
        observe(v => if (ClickHouseHeldRestoreJournal.readEntry(v, id).exists(e => e != wrote.entry && e.body == wrote.entry.body)) throw new NoExclusion)
      case Some(None) => throw new NoExclusion
    }
  }
}

private[clickhouse] object ClickHouseHeldRestoreSwitch {
  val Install = "heldRestoreInstall"
  private val Kept = 16
  private sealed trait Record
  private case object Aborted extends Record
  private final case class Returned(wrote: Image) extends Record
  private[clickhouse] final class NoExclusion extends RuntimeException("read snapshot does not exclude a pending ClickHouse writer", null, false, false)
  private final case class Image(entry: NativeRow, subject: HeldPiecesWork.Subject, proof: Option[NativeRow],
      anchor: Option[StageToken], ordinary: Vector[PiecesPreparationJournal.Attempt], point: PiecesSwitch.IndexPoint, status: StageStatus)
}
