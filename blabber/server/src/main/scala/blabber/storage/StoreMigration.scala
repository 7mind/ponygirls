package blabber.storage

import cats.effect.IO
import distage.{ModuleDef, TagKK}
import ponygirls.runtime.{CatsIOInjector, CheckedIO}

/** The already-open ports and signal handlers of a single migrate-store invocation. */
final class StoreMigration(private val source: StoreExport & StoreRetirement, private val target: StoreExport & StoreImport, successor: String,
    private val bounds: TransferBounds, private val report: String => IO[Unit], private val after: StoreMigration.Step => IO[Unit], private val stopped: IO[Boolean]) {
  def run: IO[Unit] = {
    val graph = new ModuleDef {
      include(StoreMigration.logic[CheckedIO])
      make[StoreMigration].fromValue(StoreMigration.this)
      make[TransferSession[CheckedIO]].from[StoreMigration.Session]
    }
    CatsIOInjector().produceGet[Transfer[CheckedIO]](graph).use(_.run(successor).flatMap(IO.fromEither))
  }
}
object StoreMigration {
  enum Step {
    case Begun, Verified, Retired, Completed
    case Piece(sequence: Long)
  }

  private def logic[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[Transfer[F]].from[Transfer.Impl[F]]
  }

  private final class Session(args: StoreMigration) extends TransferSession[CheckedIO] {
    private def lift[A](action: IO[A]): CheckedIO[TransferRefused, A] =
      action.map[Either[TransferRefused, A]](Right(_)).recover { case refused: TransferRefused => Left(refused) }

    private def snapshot[A](store: StoreExport, work: Snapshot[CheckedIO] => CheckedIO[TransferRefused, A]): CheckedIO[TransferRefused, A] =
      lift(store.exporting(args.bounds) { view =>
        val read = Snapshot[CheckedIO](view.source, view.head, view.nextParticipant, (kind, after) => lift(view.page(kind, after)))
        // The export must observe a failed callback, not a successfully returned Left.
        work(read).flatMap(IO.fromEither)
      })
    def source[A](work: Snapshot[CheckedIO] => CheckedIO[TransferRefused, A]) = snapshot(args.source, work)
    def target[A](work: Snapshot[CheckedIO] => CheckedIO[TransferRefused, A]) = snapshot(args.target, work)
    def importState = lift(args.target.importState)
    def begin(from: ImportSource, nextParticipant: Long) = lift(args.target.begin(from, nextParticipant))
    def take(from: ImportProgress, piece: ExportPiece) = lift(args.target.take(from, piece))
    def retire(retirement: Retirement) = lift(args.source.retire(retirement, args.bounds))
    def complete(sequence: Long, head: Long) = lift(args.target.complete(sequence, head))
    def report(line: String): CheckedIO[Nothing, Unit] = args.report(line).map(Right(_))
    def after(step: Step): CheckedIO[Nothing, Unit] = args.after(step).map(Right(_))
    def stopped: CheckedIO[Nothing, Boolean] = args.stopped.map(Right(_))
  }
}
