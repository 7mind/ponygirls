package blabber.storage

import izumi.functional.bio.{Error2, F}

private[blabber] trait Transfer[F[+_, +_]] {
  def run(successor: String): F[TransferRefused, Unit]
}

private[storage] final case class Snapshot[F[+_, +_]](source: Option[SourceStanding], head: Option[Long], nextParticipant: Long,
    page: (TransferKind, Option[String]) => F[TransferRefused, ExportPiece])

private[storage] trait TransferSession[F[+_, +_]] {
  def source[A](work: Snapshot[F] => F[TransferRefused, A]): F[TransferRefused, A]
  def target[A](work: Snapshot[F] => F[TransferRefused, A]): F[TransferRefused, A]
  def importState: F[TransferRefused, ImportState]
  def begin(from: ImportSource, nextParticipant: Long): F[TransferRefused, Unit]
  def take(from: ImportProgress, piece: ExportPiece): F[TransferRefused, Unit]
  def retire(retirement: Retirement): F[TransferRefused, Unit]
  def complete(sequence: Long, head: Long): F[TransferRefused, Unit]
  def report(line: String): F[Nothing, Unit]
  def after(step: StoreMigration.Step): F[Nothing, Unit]
  def stopped: F[Nothing, Boolean]
}

private[blabber] object Transfer {
  /** Copy one PostgreSQL snapshot; verify target reads at one head; fence the source before completing at that head. */
  final class Impl[F[+_, +_]: Error2](session: TransferSession[F]) extends Transfer[F] {
    import StoreMigration.Step
    import TransferRefused.*
    import session.{after, report}

    private def proceed: F[TransferRefused, Unit] = session.stopped.flatMap(stop => F.ifThenFail(stop)(Interrupted))

    private def copy(view: Snapshot[F], from: ImportProgress): F[TransferRefused, Long] = from.kind match {
      case None => F.pure(from.sequence)
      case Some(kind) => for {
        _ <- proceed
        piece <- view.page(kind, from.after)
        next <- F.fromEither(try Right(TransferRows.advance(from, piece)) catch { case refused: TransferRefused => Left(refused) })
        _ <- session.take(from, piece)
        _ <- report(s"copy kind=${kind.label} piece=${next.sequence} records=${piece.records.size}")
        _ <- after(Step.Piece(next.sequence))
        end <- copy(view, next)
      } yield end
    }

    private def digest(view: Snapshot[F]): F[TransferRefused, TransferDigest.Content] = {
      def pages(kind: TransferKind, from: Option[String], held: TransferDigest.Content): F[TransferRefused, TransferDigest.Content] =
        proceed *> view.page(kind, from).flatMap { piece =>
          val next = held.add(piece.records)
          piece.next.fold(F.pure(next): F[TransferRefused, TransferDigest.Content])(position => pages(kind, Some(position), next))
        }
      F.foldLeft(TransferKind.values.toVector)(TransferDigest.empty(view.nextParticipant))((held, kind) => pages(kind, None, held))
    }

    private final case class Copied(content: TransferDigest.Content, retirement: Retirement, sequence: Long)

    private def transfer(view: Snapshot[F], successor: String): F[TransferRefused, Option[Copied]] = for {
      standing <- F.fromOption(SourceLayout)(view.source)
      _ <- F.ifThenFail(standing.retirement.exists(_.successor != successor))(OtherTarget)
      state <- session.importState
      result <- state match {
        case ImportState.Present(marker) if marker.complete =>
          F.ifThenFail(!standing.retirement.contains(Retirement(successor, marker.source)) || marker.source.origin != standing.origin)(OtherSource) *>
            report("already complete").as(None)
        case ImportState.Occupied => F.fail(TargetOccupied)
        case _ => for {
          carried <- digest(view)
          from = ImportSource(standing.origin, carried.id)
          retirement = Retirement(successor, from)
          _ <- F.ifThenFail(standing.retirement.exists(_ != retirement))(OtherTarget)
          _ <- report("source " + carried.counts)
          start <- state match {
            case ImportState.Present(marker) if marker.source == from => F.pure(marker.progress)
            case ImportState.Empty => proceed *> session.begin(from, view.nextParticipant) *> report("target begun") *> after(Step.Begun).as(TransferRows.Initial)
            case _ => F.fail(OtherSource)
          }
          sequence <- copy(view, start)
        } yield Some(Copied(carried, retirement, sequence))
      }
    } yield result

    def run(successor: String): F[TransferRefused, Unit] = (proceed *> session.source(transfer(_, successor))).flatMap {
      case None => F.unit
      case Some(Copied(carried, retirement, sequence)) => for {
        head <- session.target { view =>
          digest(view).flatMap(held => F.ifThenFail(held != carried)(Verify)) *> F.fromOption(TargetChanged)(view.head)
        }
        _ <- report("verified " + carried.counts)
        _ <- after(Step.Verified)
        _ <- proceed
        _ <- session.retire(retirement)
        _ <- report("source retired")
        _ <- after(Step.Retired)
        _ <- proceed
        _ <- session.complete(sequence, head)
        _ <- report(s"complete pieces=$sequence")
        _ <- after(Step.Completed)
      } yield ()
    }
  }
}
