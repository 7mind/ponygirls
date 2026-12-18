package chronicle

import chronicle.TransferCommandConfig.{Invalid, Mode, Spec}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.LostTargetCancellation.{Closed, Confirmation, Decision, DeclaredLost, Outcome, TargetUnobserved}
import chronicle.storage.transfer.StoreMigration.{CleanupFailure, Notice, Result}
import distage.{ModuleDef, TagKK}
import izumi.functional.bio.{Error2, F}
import java.nio.file.Path
import java.util.UUID

private[chronicle] trait TransferProgram[F[+_, +_]] {
  def run(args: List[String]): F[Nothing, TransferProgram.Status]
}

private[chronicle] object TransferProgram {
  type Failure = Invalid | TransferFailure | DeclaredLost | TargetUnobserved
  enum Status { case Success, Error, Usage }
  enum Line { case Out(text: String); case Err(text: String) }
  final case class Reply(status: Status, lines: List[Line])
  final case class Progress(phase: Option[String], counts: Option[(Long, Long)])

  /** A declared loss has no target capability, even when a native opener is available. */
  trait Declaration[F[+_, +_]] {
    def observed: SourceStanding
    def lost: Option[Decision]
    def released: Boolean
    def scratch: F[Failure, Path]
    def decide(expected: SourceStanding, confirmation: Confirmation): F[Failure, Decision]
    def closed(id: FreezeId): F[Failure, Option[Closed]]
    def finish(decision: Decision, base: Path): F[TransferFailure, Unit]
  }
  /** Once a callback has returned, a later close failure cannot supersede its decision. */
  trait Resources[F[+_, +_]] {
    def load(args: List[String]): F[Invalid, Spec]
    def ordinary(spec: Spec)(use: Migration.Endpoints[F] => F[TransferFailure, Result]): F[Failure, Result]
    def declaring(spec: Spec)(use: Declaration[F] => F[Failure, Outcome]): F[Failure, Outcome]
    def reread(spec: Spec): F[Failure, SourceStanding]
  }
  trait Console[F[+_, +_]] {
    def stopped: F[Nothing, Boolean]
    def phase(value: String): F[Nothing, Option[String]]
    def counts(records: Long, bytes: Long): F[Nothing, Unit]
    def progress: F[Nothing, Progress]
    def err(line: String): F[Nothing, Unit]
    def print(reply: Reply): F[Nothing, Unit]
  }

  def module[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    include(Migration.module[F])
    make[TransferProgram[F]].from[Impl[F]]
  }

  final class Impl[F[+_, +_]: Error2](resources: Resources[F], console: Console[F], migration: Migration[F]) extends TransferProgram[F] {
    private def finish(reply: Reply): F[Nothing, Status] = console.print(reply).as(reply.status)

    def run(args: List[String]): F[Nothing, Status] = resources.load(args).redeem(
      error => finish(invalid(error.member)),
      spec => spec.invocation.lost match {
        case Some(confirmation) => resources.declaring(spec)(declare(_, confirmation)).attempt.flatMap { outcome =>
          finish(concludeLost(spec.invocation.id.value, confirmation, outcome))
        }
        case None => ordinary(spec)
      })

    private def ordinary(spec: Spec): F[Nothing, Status] = {
      val mode = spec.invocation.mode
      val id = spec.invocation.id.value
      val head = s"$Prefix mode=${name(mode)} id=$id"
      def report(notice: Notice): F[Nothing, Unit] = notice match {
        case Notice.At(step) =>
          val text = step.toString
          console.phase(text).flatMap(previous => if (previous.contains(text)) F.unit else console.err(s"$head phase=$text"))
        case Notice.Sealed(records, bytes) => console.counts(records, bytes) *> console.err(s"$head sealed records=$records bytes=$bytes")
        case Notice.CutoverComplete | Notice.SourceActiveTargetDisabled => F.unit
      }
      for {
        raw <- resources.ordinary(spec)(endpoints => migration.attempt(endpoints, console.stopped, report).execute(mode == Mode.Cancel)).attempt
        // Only the opener's own acquisition or first observation is tagged (see `TransferCommandBindings.tagged`).
        outcome = raw.left.map { case tag: TargetUnobserved => tag.failure; case other => other }
        progress <- console.progress
        status <- finish(conclude(mode, id, outcome, progress))
        _ <- raw match {
          case Left(tag: TargetUnobserved) if mode == Mode.Cancel => offer(spec, tag.frozen, head)
          case _ => F.unit
        }
      } yield status
    }

    /** Read PostgreSQL independently, after closing the failed acquisition. A stop, failed read, different freeze,
      * retirement or thaw gives no hint. Never probe the target again. */
    private def offer(spec: Spec, frozen: Frozen, head: String): F[Nothing, Unit] = console.stopped.flatMap { stopped =>
      if (stopped) F.unit
      else resources.reread(spec).attempt.flatMap { current =>
        val matches = current match {
          case Right(SourceStanding.Frozen(f)) => f == frozen
          case Right(SourceStanding.Cancelling(c)) => c.frozen == frozen
          case _ => false
        }
        if (matches) console.err(s"$head retry ordinary cancel first; declaring loss does not disable the target; confirm-target-lost=${Confirmation.of(frozen).hex}")
        else F.unit
      }
    }

    /** Active alone is never success. A replay uses only its own keyed lost receipt. A new declaration needs
      * both a released placement and confirmation of this exact freeze before touching scratch or taking the lease. */
    private def declare(source: Declaration[F], confirmation: Confirmation): F[Failure, Outcome] = {
      def cleanup(decision: Decision, base: Path, unknown: Boolean): F[Nothing, Outcome] =
        source.finish(decision, base).attempt.map {
          case Right(_) => if (unknown) Outcome.DeclaredAfterUnknown(decision) else Outcome.Declared(decision)
          case Left(e) => Outcome.CleanupIncomplete(decision, CleanupFailure(e.code))
        }
      def decide(expected: SourceStanding, frozen: Frozen): F[Failure, Outcome] =
        if (!source.released) F.fail(TransferFailure(Refusal.NotReady))
        else if (Confirmation.of(frozen) != confirmation) F.fail(TransferFailure(Refusal.WrongReservation))
        else for {
          base <- source.scratch
          reply <- source.decide(expected, confirmation).attempt
          // A new freeze may already have followed the commit. Only the keyed row certifies this decision.
          row <- source.closed(frozen.request.id).leftMap(_ => TransferFailure(Refusal.Interrupted))
          made <- F.fromEither(certified(frozen, reply, row))
          out <- cleanup(made, base, reply.isLeft)
        } yield out
      source.observed match {
        case _: SourceStanding.Active => source.lost match {
          case Some(d) if d.confirmation == confirmation => source.scratch.flatMap(cleanup(d, _, false))
          case _ => F.fail(TransferFailure(Refusal.WrongReservation))
        }
        case observed @ SourceStanding.Frozen(f) => decide(observed, f)
        case observed @ SourceStanding.Cancelling(c) => decide(observed, c.frozen)
        case _: SourceStanding.Retired => F.fail(TransferFailure(Refusal.WrongRetirement))
      }
    }
  }

  /** A lease release or reply may have failed after commit. A matching durable decision is authoritative;
    * a successful reply must agree with it, while a failed reply stands if nothing was committed. */
  def certified(frozen: Frozen, reply: Either[Failure, Decision], row: Option[Closed]): Either[Failure, Decision] = row match {
    case Some(Closed.Lost(d)) if d.frozen == frozen && reply.forall(_ == d) => Right(d)
    case _ => reply.flatMap(_ => Left(TransferFailure(Refusal.SourceChanged)))
  }

  val Prefix = "chronicle migrate-store"
  private val Usage = "usage: chronicle-server migrate-store CONFIG.json {run|resume|cancel} UUID | " +
    s"migrate-store CONFIG.json cancel UUID ${TransferCommandConfig.LostFlag} CONFIRMATION"
  val DeclaredLine = "cancelled source=active target=declared-lost disable=not-performed"

  private def name(mode: Mode): String = mode match {
    case Mode.Run => "run"
    case Mode.Resume => "resume"
    case Mode.Cancel => "cancel"
  }

  import Line.{Err, Out}
  private def invalid(member: String): Reply = Reply(Status.Usage, List(Err(s"$Prefix invalid member=$member"), Err(Usage)))
  private def error(line: String): Reply = Reply(Status.Error, List(Err(line)))
  private def success(line: String): Reply = Reply(Status.Success, List(Out(line)))

  /** The one place where the declaration's outcome becomes lines and an exit status. */
  def concludeLost(freeze: UUID, confirmation: Confirmation, outcome: Either[Failure, Outcome]): Reply = {
    val head = s"$Prefix mode=cancel id=$freeze"
    outcome match {
      case Right(Outcome.Declared(_)) => success(s"$head $DeclaredLine")
      case Right(Outcome.DeclaredAfterUnknown(_)) =>
        Reply(Status.Success, List(Err(s"$head interrupted status=unknown"), Out(s"$head $DeclaredLine")))
      case Right(Outcome.CleanupIncomplete(_, failure)) =>
        error(s"$head cleanup-pending decision=$DeclaredLine code=${failure.code} retry=cancel $freeze ${TransferCommandConfig.LostFlag} ${confirmation.hex}")
      case Left(Invalid(member)) => invalid(member)
      case Left(TransferFailure(code, _, _)) if code != Refusal.Interrupted => error(s"$head refused code=$code")
      case Left(_) => error(s"$head interrupted status=unknown")
    }
  }

  /** The one place where a result becomes lines and an exit status. */
  def conclude(mode: Mode, freeze: UUID, outcome: Either[Failure, Result], progress: Progress): Reply = {
    val head = s"$Prefix mode=${name(mode)} id=$freeze"
    val at = progress.phase.fold("")(p => s" phase=$p")
    val sized = progress.counts.fold("")((records, bytes) => s" records=$records bytes=$bytes")
    def refused(code: Refusal, detail: String): String = s"$head refused code=$code$detail$at"
    def contrary(decision: String, refusal: String): Reply = Reply(Status.Error, List(Out(s"$head $decision"), Err(refusal)))
    outcome match {
      case Right(Result.Finished(c)) if mode != Mode.Cancel =>
        success(s"$head completed source=retired target=complete$sized root=${c.retirement.reservation.root.hex}")
      case Right(Result.Cancelled(_)) if mode == Mode.Cancel => success(s"$head cancelled source=active target=disabled")
      // The other side's decision was already durable when this request was made: it is told, never relabelled.
      case Right(Result.Finished(c)) =>
        contrary(s"completed source=retired target=complete root=${c.retirement.reservation.root.hex}", refused(Refusal.WrongRetirement, ""))
      case Right(Result.Cancelled(_)) => contrary("cancelled source=active target=disabled", refused(Refusal.Disabled, ""))
      case Right(Result.CleanupIncomplete(decision, failure)) =>
        val (decided, retry) = decision match {
          case TransferTerminal.Completed(_) => ("completed source=retired target=complete", "resume")
          case TransferTerminal.Cancelled(_) => ("cancelled source=active target=disabled", "cancel")
        }
        error(s"$head cleanup-pending decision=$decided code=${failure.code} retry=$retry")
      case Left(Invalid(member)) => invalid(member)
      // An ordinary cancel found the durable declaration before it opened anything: told, then refused.
      case Left(DeclaredLost(_)) => contrary(DeclaredLine, s"$head refused code=${LostTargetCancellation.DeclaredLostCode}")
      case Left(TransferFailure(code, kind, range)) if code != Refusal.Interrupted =>
        error(refused(code, s"${kind.fold("")(k => s" kind=$k")}${range.fold("")(r => s" range=$r")}"))
      // The unit in progress may or may not have committed: the status is unknown, and so it is said.
      case Left(_) => error(s"$head interrupted status=unknown$at")
    }
  }
}
