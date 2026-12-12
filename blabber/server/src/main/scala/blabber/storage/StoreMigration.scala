package blabber.storage

import cats.effect.IO
import cats.syntax.all.*

/** Copy one PostgreSQL snapshot; verify target reads at one head; fence the source before completing at that head. */
final class StoreMigration(source: StoreExport & StoreRetirement, target: StoreExport & StoreImport, successor: String,
    bounds: TransferBounds, report: String => IO[Unit], after: StoreMigration.Step => IO[Unit], stopped: IO[Boolean]) {
  import StoreMigration.*
  import TransferRefused.*
  private val proceed = stopped.flatMap(IO.raiseWhen(_)(Interrupted))
  private def copy(view: ExportView, from: ImportProgress): IO[Long] = from.kind match {
    case None => IO.pure(from.sequence)
    case Some(kind) => proceed *> view.page(kind, from.after).flatMap { piece =>
      val next = TransferRows.advance(from, piece)
      target.take(from, piece) *> report(s"copy kind=${kind.label} piece=${next.sequence} records=${piece.records.size}") *>
        after(Step.Piece(next.sequence)) *> copy(view, next)
    }
  }
  private def digest(view: ExportView): IO[TransferDigest.Content] = {
    def pages(kind: TransferKind, from: Option[String], held: TransferDigest.Content): IO[TransferDigest.Content] =
      proceed *> view.page(kind, from).flatMap { piece =>
        val next = held.add(piece.records)
        piece.next.fold(IO.pure(next))(position => pages(kind, Some(position), next))
      }
    TransferKind.values.toVector.foldLeftM(TransferDigest.empty(view.nextParticipant))((held, kind) => pages(kind, None, held))
  }

  def run: IO[Unit] = (proceed *> source.exporting(bounds) { view =>
    val standing = view.source.getOrElse(throw SourceLayout)
    IO.raiseWhen(standing.retirement.exists(_.successor != successor))(OtherTarget) *> target.importState.flatMap {
      case ImportState.Present(marker) if marker.complete =>
        IO.raiseUnless(standing.retirement.contains(Retirement(successor, marker.source)) && marker.source.origin == standing.origin)(OtherSource) *>
          report("already complete").as(None)
      case ImportState.Occupied => IO.raiseError(TargetOccupied)
      case state => digest(view).flatMap { carried =>
        val from = ImportSource(standing.origin, carried.id)
        val retirement = Retirement(successor, from)
        val start = state match {
          case ImportState.Present(marker) if marker.source == from => IO.pure(marker.progress)
          case ImportState.Empty => proceed *> target.begin(from, view.nextParticipant) *> report("target begun") *> after(Step.Begun).as(TransferRows.Initial)
          case _ => IO.raiseError(OtherSource)
        }
        IO.raiseWhen(standing.retirement.exists(_ != retirement))(OtherTarget) *> report("source " + carried.counts) *>
          start.flatMap(copy(view, _)).map(sequence => Some((carried, retirement, sequence)))
      }
    }
  }).flatMap(_.traverse_ { (carried, retirement, sequence) =>
    target.exporting(bounds) { view =>
      digest(view).flatMap(held => IO.raiseUnless(held == carried)(Verify)) *>
        IO.fromOption(view.head)(TargetChanged)
    }.flatMap { head =>
      report("verified " + carried.counts) *> after(Step.Verified) *>
        proceed *> source.retire(retirement, bounds) *> report("source retired") *> after(Step.Retired) *>
        proceed *> target.complete(sequence, head) *> report(s"complete pieces=$sequence") *> after(Step.Completed)
    }
  })
}
object StoreMigration {
  enum Step {
    case Begun, Verified, Retired, Completed
    case Piece(sequence: Long)
  }
}
