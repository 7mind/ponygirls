package chronicle

import cats.effect.{ExitCode, IO, Ref, Resource}
import cats.syntax.all.*
import chronicle.TransferCommandBindings.{Release, Seams}
import chronicle.TransferCommandConfig.{Invalid, Mode, Placements, Spec}
import chronicle.TransferProgram.{Declaration, Failure, Line, Prefix, Progress, Reply, Status}
import chronicle.storage.clickhouse.ClickHouseRelease
import chronicle.storage.files.DiskImmutableBytes
import chronicle.storage.mongodb.MongoRelease
import chronicle.storage.transfer.{Migration, MigrationIO, Refusal, SourceStanding, TransferFailure}
import chronicle.storage.transfer.LostTargetCancellation.{Confirmation, DeclaredLost, Outcome, TargetUnobserved}
import chronicle.storage.transfer.Manifest.Bounds
import chronicle.storage.transfer.StoreMigration.Result
import distage.ModuleDef
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.runtime.CheckedIO
import scala.util.control.NonFatal

/** `chronicle-server migrate-store CONFIG.json {run|resume|cancel} UUID` and `... CONFIG.json cancel UUID
  * --target-is-lost CONFIRMATION`: the offline command that moves one archive from PostgreSQL to one native store
  * through `StoreMigration`, and the one explicit way back when the reserved target is lost.
  *
  * Exit status: 0 when the requested terminal outcome is established (`completed source=retired target=complete` for
  * `run` and `resume`; `cancelled source=active target=disabled` for `cancel`; `cancelled source=active
  * target=declared-lost disable=not-performed` for the declaration), 2 for an invalid invocation or configuration
  * (nothing was opened that could change), 1 for a refusal, an interruption or a cleanup that is still pending. Lines
  * name the mode, the public freeze UUID, codes and counts, never configuration, credentials, native error text, a
  * cursor, a scratch name or a transcript. Terminal outcomes go to standard output, everything else to standard error.
  *
  * The release decision lives outside the runner, in each store's release leaf ([[NativeRelease]]): a store without a
  * released opener for the selected placement is refused as `NotReady` before anything is frozen or opened.
  *
  * The declaration is offered, never inferred: only an ordinary `cancel` that failed while acquiring or first
  * observing its target prints the confirmation, and only after PostgreSQL was read again independently. The flagged
  * call decides from PostgreSQL alone and never opens, inspects or probes the target; it restores PostgreSQL and says
  * nothing about the target, which is not disabled. */
private[chronicle] object TransferCommand {
  /** What the declaration establishes, in the one place the lines and the tests take it from. */
  private[chronicle] val DeclaredLine = TransferProgram.DeclaredLine

  /** The four slots, each its store's leaf's own: a release registers a store's opener for one placement in that store's
    * leaf, together with that placement's rehearsal, and nowhere else; there is no option, file or environment variable
    * that does it. */
  val shipped: Release = Release(mongo = MongoRelease.storeTransfer, clickhouse = ClickHouseRelease.storeTransfer,
    mongoFiles = MongoRelease.filesTransfer, clickhouseFiles = ClickHouseRelease.filesTransfer)

  def run(args: List[String]): IO[ExitCode] = signals.use(stop =>
    execute(args, shipped, IO(stop.get()), line => IO.blocking(System.out.println(line)), line => IO.blocking(System.err.println(line))))

  /** A signal is told at once on standard error and takes effect before the next bounded unit; a unit in progress
    * ends first, and a reply lost to it is recovered by the next invocation, never rolled back. */
  private def signals: Resource[IO, AtomicBoolean] = {
    val stopped = new AtomicBoolean(false)
    val names = List("TERM", "INT")
    Resource.make(IO.blocking(names.map { name =>
      val signal = new sun.misc.Signal(name)
      signal -> sun.misc.Signal.handle(signal, new sun.misc.SignalHandler {
        def handle(received: sun.misc.Signal): Unit = {
          stopped.set(true)
          System.err.println(s"$Prefix stopping after the unit in progress")
        }
      })
    }))(installed => IO.blocking(installed.foreach((signal, previous) => { sun.misc.Signal.handle(signal, previous); () }))).map(_ => stopped)
  }

  private[chronicle] def execute(args: List[String], release: Release, stop: IO[Boolean], out: String => IO[Unit],
    err: String => IO[Unit], checkScratch: Path => Path = TransferCommandBindings.checkedScratch): IO[ExitCode] =
    executeWith(args, release, stop, out, err, checkScratch, DiskImmutableBytes.location)

  /** The same command with the opening of a file-placed source's directory given explicitly (production passes
    * `DiskImmutableBytes.location`; only a test passes another). A Store request never uses it. */
  private[chronicle] def executeWith(args: List[String], release: Release, stop: IO[Boolean], out: String => IO[Unit],
    err: String => IO[Unit], checkScratch: Path => Path, locate: Path => DiskImmutableBytes.Location): IO[ExitCode] =
    executeAround(args, release, stop, out, err, checkScratch, locate, TransferCommandBindings.productionSeams)

  /** The same command with its three seams given explicitly: a resource held around the whole run (its release is the
    * "close" that must not undo a certified result), the opening of the source's database and the root interlock's
    * entrance. Production passes `productionSeams`; only a test passes others. */
  private[chronicle] def executeAround(args: List[String], release: Release, stop: IO[Boolean], out: String => IO[Unit],
    err: String => IO[Unit], checkScratch: Path => Path, locate: Path => DiskImmutableBytes.Location, seams: Seams): IO[ExitCode] = IO.defer {
    val graph = new ModuleDef {
      include(TransferProgram.module[CheckedIO])
      make[Inputs].fromValue(Inputs(release, stop, out, err, checkScratch, locate, seams))
      make[Ref[IO, Progress]].fromEffect(Ref.of[IO, Progress](Progress(None, None)))
      make[TransferProgram.Console[CheckedIO]].from[Console]
      make[TransferProgram.Resources[CheckedIO]].from[Scopes]
    }
    ChronicleInjector().produceGet[TransferProgram[CheckedIO]](graph).use(_.run(args).map(_.fold(identity, exit)))
  }

  private final case class Inputs(release: Release, stop: IO[Boolean], out: String => IO[Unit], err: String => IO[Unit],
    checkScratch: Path => Path, locate: Path => DiskImmutableBytes.Location, seams: Seams)

  private final class Console(inputs: Inputs, state: Ref[IO, Progress]) extends TransferProgram.Console[CheckedIO] {
    def stopped = inputs.stop.map(Right(_))
    def phase(value: String) = state.modify(p => p.copy(phase = Some(value)) -> p.phase).map(Right(_))
    def counts(records: Long, bytes: Long) = state.update(_.copy(counts = Some((records, bytes)))).map(Right(_))
    def progress = state.get.map(Right(_))
    def err(line: String) = inputs.err(line).map(Right(_))
    def print(reply: Reply) = emit(reply, inputs.out, inputs.err).map(Right(_))
  }

  private final class Scopes(inputs: Inputs) extends TransferProgram.Resources[CheckedIO] {
    import inputs.*
    private def entrance(spec: Spec): Option[Path => DiskImmutableBytes.Location] = spec.placements match {
      case Placements.Store => None
      case _: Placements.Files => Some(locate)
    }
    def load(args: List[String]): CheckedIO[Invalid, Spec] = TransferCommandConfig.load(args).adaptError {
      case e: Invalid => e
      case NonFatal(_) => Invalid("CONFIG.json")
    }.attemptNarrow[Invalid]

    def ordinary(spec: Spec)(use: Migration.Endpoints[CheckedIO] => CheckedIO[TransferFailure, Result]) =
      holding(seams.closing.flatMap(_ => TransferCommandBindings.execution(spec, release, Bounds.Production, checkScratch,
        entrance(spec), seams.database))) { x =>
        MigrationIO.result(use(MigrationIO.endpoints(x.source, x.target, x.roots, x.archive, x.request, x.bounds)))
      }
    def declaring(spec: Spec)(use: Declaration[CheckedIO] => CheckedIO[Failure, Outcome]) =
      holding(seams.closing.flatMap(_ => TransferCommandBindings.declaring(spec, release, checkScratch, entrance(spec), seams)))(use)
    def reread(spec: Spec): CheckedIO[Failure, SourceStanding] = checked(TransferCommandBindings.reread(spec, release, seams.database))
  }

  /** Record the outcome before resources close. A subsequent close failure must not undo an established result. */
  private def holding[A, B](scope: Resource[IO, A])(use: A => CheckedIO[Failure, B]): CheckedIO[Failure, B] = checked {
    for {
      held <- Ref.of[IO, Option[Either[Throwable, B]]](None)
      closed <- scope.use(a => IO.defer(use(a)).flatMap(IO.fromEither).attempt.flatMap(r => held.set(Some(r)))).attempt
      saved <- held.get
      result <- IO.fromEither(saved.getOrElse(Left(closed.left.toOption.getOrElse(TransferFailure(Refusal.Interrupted)))))
    } yield result
  }

  private[chronicle] def checked[A](op: => IO[A]): CheckedIO[Failure, A] = IO.defer(op).redeemWith({
    case e: Invalid => IO.pure(Left(e))
    case e: TransferFailure => IO.pure(Left(e))
    case e: DeclaredLost => IO.pure(Left(e))
    case e: TargetUnobserved => IO.pure(Left(e))
    case NonFatal(_) => IO.pure(Left(TransferFailure(Refusal.Interrupted)))
    case fatal => IO.raiseError(fatal)
  }, value => IO.pure(Right(value)))

  private def emit(reply: Reply, out: String => IO[Unit], err: String => IO[Unit]): IO[Unit] = reply.lines.traverse_ {
    case Line.Out(text) => out(text)
    case Line.Err(text) => err(text)
  }
  private def exit(status: Status): ExitCode = status match {
    case Status.Success => ExitCode.Success
    case Status.Error => ExitCode.Error
    case Status.Usage => ExitCode(2)
  }

  private[chronicle] def concludeLost(freeze: java.util.UUID, confirmation: Confirmation, outcome: Either[Throwable, Outcome],
    out: String => IO[Unit], err: String => IO[Unit]): IO[ExitCode] = checked(IO.fromEither(outcome)).flatMap { typed =>
    val reply = TransferProgram.concludeLost(freeze, confirmation, typed)
    emit(reply, out, err).as(exit(reply.status))
  }

  private[chronicle] def conclude(mode: Mode, freeze: java.util.UUID, outcome: Either[Throwable, Result], phase: Option[String],
    counts: Option[(Long, Long)], out: String => IO[Unit], err: String => IO[Unit]): IO[ExitCode] = checked(IO.fromEither(outcome)).flatMap { typed =>
    val reply = TransferProgram.conclude(mode, freeze, typed, Progress(phase, counts))
    emit(reply, out, err).as(exit(reply.status))
  }
}
