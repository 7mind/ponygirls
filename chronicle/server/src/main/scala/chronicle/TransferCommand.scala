package chronicle

import cats.effect.{ExitCode, IO, Ref, Resource}
import chronicle.TransferCommandBindings.{Release, executing, executingFiles}
import chronicle.TransferCommandConfig.{Invalid, Mode}
import chronicle.storage.files.DiskImmutableBytes
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.Bounds
import chronicle.storage.transfer.StoreMigration.{Notice, Result}
import java.util.concurrent.atomic.AtomicBoolean
import scala.util.control.NonFatal

/** `chronicle-server migrate-store CONFIG.json {run|resume|cancel} UUID`: the offline command that moves one archive
  * from PostgreSQL to one native store through `StoreMigration`.
  *
  * Exit status: 0 when the requested terminal outcome is established (`completed source=retired target=complete` for
  * `run` and `resume`; `cancelled source=active target=disabled` for `cancel`), 2 for an invalid invocation or
  * configuration (nothing was opened that could change), 1 for a refusal, an interruption or a cleanup that is still
  * pending. Lines name the mode, the public freeze UUID, codes and counts, never configuration, credentials, native
  * error text, a cursor or a transcript. Terminal outcomes go to standard output, everything else to standard error.
  *
  * The release decision lives here, outside the runner: a store without a released opener is refused as `NotReady`
  * before anything is frozen or opened. */
private[chronicle] object TransferCommand {
  private val Prefix = "chronicle migrate-store"
  private val Usage = "usage: chronicle-server migrate-store CONFIG.json {run|resume|cancel} UUID"

  /** No store is released yet: every valid request ends `NotReady`. A release registers a store's opener here, together
    * with its rehearsal, and nowhere else; there is no option, file or environment variable that does it. */
  val shipped: Release = Release(mongo = None, clickhouse = None)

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
    err: String => IO[Unit], checkScratch: java.nio.file.Path => java.nio.file.Path = TransferCommandBindings.checkedScratch): IO[ExitCode] =
    executeWith(args, release, stop, out, err, checkScratch, DiskImmutableBytes.location)

  /** The same command with the opening of a file-placed source's directory given explicitly (production passes
    * `DiskImmutableBytes.location`; only a test passes another). A Store request never uses it. */
  private[chronicle] def executeWith(args: List[String], release: Release, stop: IO[Boolean], out: String => IO[Unit],
    err: String => IO[Unit], checkScratch: java.nio.file.Path => java.nio.file.Path,
    locate: java.nio.file.Path => DiskImmutableBytes.Location): IO[ExitCode] =
    TransferCommandConfig.load(args).attempt.flatMap {
      case Left(Invalid(member)) => invalid(member, err)
      case Left(NonFatal(_)) => invalid("CONFIG.json", err)
      case Left(fatal) => IO.raiseError(fatal)
      case Right(spec) =>
        val mode = spec.invocation.mode
        val id = spec.invocation.id.value.toString
        val head = s"$Prefix mode=${name(mode)} id=$id"
        for {
          phase <- Ref.of[IO, Option[String]](None)
          counts <- Ref.of[IO, Option[(Long, Long)]](None)
          held <- Ref.of[IO, Option[Either[Throwable, Result]]](None)
          report = (notice: Notice) => notice match {
            case Notice.At(step) =>
              val text = step.toString
              phase.getAndSet(Some(text)).flatMap(previous => if (previous.contains(text)) IO.unit else err(s"$head phase=$text"))
            case Notice.Sealed(records, bytes) => counts.set(Some((records, bytes))) *> err(s"$head sealed records=$records bytes=$bytes")
            case Notice.CutoverComplete | Notice.SourceActiveTargetDisabled => IO.unit
          }
          // The terminal result is kept before the resources close: a failure to close a connection afterwards must
          // not turn an established outcome into a refusal.
          running = spec.placements match {
            case TransferCommandConfig.Placements.Store => executing(spec, release, Bounds.Production, checkScratch)
            case _: TransferCommandConfig.Placements.Files => executingFiles(spec, release, Bounds.Production, checkScratch, locate)
          }
          closed <- running.use { x =>
            val migration = new StoreMigration(x.source, x.target, x.roots, x.archive, x.request, x.bounds, stop, report)
            (if (mode == Mode.Cancel) migration.cancel else migration.run).attempt.flatMap(r => held.set(Some(r)))
          }.attempt
          outcome <- held.get.map(_.getOrElse(Left(closed.left.toOption.getOrElse(TransferFailure(Refusal.Interrupted)))))
          last <- phase.get
          sealedCounts <- counts.get
          code <- conclude(mode, spec.invocation.id.value, outcome, last, sealedCounts, out, err)
        } yield code
    }

  private def name(mode: Mode): String = mode match {
    case Mode.Run => "run"
    case Mode.Resume => "resume"
    case Mode.Cancel => "cancel"
  }

  private def invalid(member: String, err: String => IO[Unit]): IO[ExitCode] =
    err(s"$Prefix invalid member=$member") *> err(Usage).as(ExitCode(2))

  /** The one place where a result becomes lines and an exit status. */
  private[chronicle] def conclude(mode: Mode, freeze: java.util.UUID, outcome: Either[Throwable, Result], phase: Option[String],
    counts: Option[(Long, Long)], out: String => IO[Unit], err: String => IO[Unit]): IO[ExitCode] = {
    val head = s"$Prefix mode=${name(mode)} id=$freeze"
    val at = phase.fold("")(p => s" phase=$p")
    val sized = counts.fold("")((records, bytes) => s" records=$records bytes=$bytes")
    def refused(code: Refusal, detail: String = ""): IO[ExitCode] = err(s"$head refused code=$code$detail$at").as(ExitCode.Error)
    outcome match {
      case Right(Result.Finished(c)) if mode != Mode.Cancel =>
        out(s"$head completed source=retired target=complete$sized root=${c.retirement.reservation.root.hex}").as(ExitCode.Success)
      case Right(Result.Cancelled(_)) if mode == Mode.Cancel => out(s"$head cancelled source=active target=disabled").as(ExitCode.Success)
      // The other side's decision was already durable when this request was made: it is told, never relabelled.
      case Right(Result.Finished(c)) =>
        out(s"$head completed source=retired target=complete root=${c.retirement.reservation.root.hex}") *> refused(Refusal.WrongRetirement)
      case Right(Result.Cancelled(_)) =>
        out(s"$head cancelled source=active target=disabled") *> refused(Refusal.Disabled)
      case Right(Result.CleanupIncomplete(decision, failure)) =>
        val (decided, retry) = decision match {
          case TransferTerminal.Completed(_) => ("completed source=retired target=complete", "resume")
          case TransferTerminal.Cancelled(_) => ("cancelled source=active target=disabled", "cancel")
        }
        err(s"$head cleanup-pending decision=$decided code=${failure.code} retry=$retry").as(ExitCode.Error)
      case Left(Invalid(member)) => invalid(member, err)
      // The unit in progress may or may not have committed: the status is unknown, and so it is said.
      case Left(TransferFailure(Refusal.Interrupted, _, _)) => err(s"$head interrupted status=unknown$at").as(ExitCode.Error)
      case Left(TransferFailure(code, kind, range)) =>
        refused(code, s"${kind.fold("")(k => s" kind=$k")}${range.fold("")(r => s" range=$r")}")
      case Left(NonFatal(_)) => err(s"$head interrupted status=unknown$at").as(ExitCode.Error)
      case Left(fatal) => IO.raiseError(fatal)
    }
  }
}
