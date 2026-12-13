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

  def write[A](id: UUID)(work: (HeldRestoreWork.Scope, Option[String]) => A): A = {
    val intended = new AtomicReference[Option[(Image, A)]](None)
    try storage.unit(Install) { raw => units.writeJoinedOn(raw) { (view, index) =>
      val before = ClickHouseHeldRestoreJournal.readEntry(view, id)
      val answer = preparation.joined(view, index, id)(s => work(s, Some(Install)))
      // A peer may have installed between the first read and writer admission; an empty writer
      // has no intended block. Otherwise capture the journal's actual nonce, not a reconstruction.
      ClickHouseHeldRestoreJournal.readEntry(view, id).filterNot(before.contains).foreach { entry =>
        image(view, index, id, entry).foreach(after => intended.set(Some(after -> answer)))
      }
      answer
    }} catch { case NonFatal(original) if StorageFailure.classOf(original).contains(StorageFailureClass.OutcomeUnknown) =>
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
    // The neutral recovery callback assumes it excludes a pending writer. An independent native
    // snapshot cannot do that. On an inconclusive outcome the neutral handler rethrows the original
    // failure, with this inability to supply evidence suppressed. Never hand it a before-image.
    if (ended.nonEmpty) throw new NoExclusion
    units.readSnapshot((view, _, index, _) => ClickHouseHeldInstallRead(view, index, storage, deployed, id)(work))
  }
}

private[clickhouse] object ClickHouseHeldRestoreSwitch {
  val Install = "heldRestoreInstall"
  private final class NoExclusion extends RuntimeException("read snapshot does not exclude a pending ClickHouse writer", null, false, false)
  private final case class Image(entry: NativeRow, subject: HeldPiecesWork.Subject, proof: Option[NativeRow],
      anchor: Option[StageToken], ordinary: Vector[PiecesPreparationJournal.Attempt], point: PiecesSwitch.IndexPoint, status: StageStatus)
}
