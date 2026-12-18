package chronicle.storage.transfer

import cats.effect.IO
import izumi.functional.bio.{Error2, F}
import java.util.UUID
import Manifest.*
import StoreMigration.*

private[chronicle] object StoreMigration {
  enum Step {
    case Inspect, Freeze, Seal, Preflight, Reserve, Link, Fill, Readback, Verify, Retire, Handoff, Complete
    case BeginCancel, Disable, Reclaim, Thaw
    case Copy(kind: Kind)
  }
  enum Notice {
    case At(step: Step)
    case Sealed(records: Long, bytes: Long)
    case CutoverComplete, SourceActiveTargetDisabled
  }
  enum Result {
    case Finished(receipt: Complete)
    case Cancelled(receipt: ClosedCancellation)
    case CleanupIncomplete(decision: TransferTerminal, failure: CleanupFailure)
    final override def toString: String = this match {
      case Finished(_) => "Finished"
      case Cancelled(_) => "Cancelled"
      case CleanupIncomplete(_, _) => "CleanupIncomplete"
    }
  }
  final case class CleanupFailure(code: Refusal)
}

/** Offline orchestration only. The command must keep a never-reused freeze ID bound to these two endpoints. */
private[chronicle] final class StoreMigration(source: StoreRetirement, target: StoreImport, roots: Option[StoreRootTransfer],
  archive: UUID, request: FreezeRequest, bounds: Bounds, stop: IO[Boolean], report: Notice => IO[Unit]) {
  private val endpoints = MigrationIO.endpoints(source, target, roots, archive, request, bounds)
  def run: IO[Result] = MigrationIO.standalone(endpoints, false, stop, report)
  def cancel: IO[Result] = MigrationIO.standalone(endpoints, true, stop, report)
}

private[chronicle] final class MigrationAttempt[F[+_, +_]: Error2](endpoints: Migration.Endpoints[F],
  stop: F[Nothing, Boolean], report: Notice => F[Nothing, Unit]) extends Migration.Attempt[F] {
  import endpoints.*
  private type Lease = Option[Migration.Root[F]]
  private type Standing = (SourceStanding, TargetStanding)

  // The manifest and journal validators are synchronous and signal only this protocol's refusals.
  private def validated[A](value: => A): F[TransferFailure, A] = F.fromEither {
    try Right(value) catch { case e: TransferFailure => Left(e) }
  }
  private def check(ok: => Boolean, code: Refusal): F[TransferFailure, Unit] =
    validated(ok).flatMap(valid => if (valid) F.unit else refuse(code))
  private def refuse[A](code: Refusal): F[TransferFailure, A] = F.fail(TransferFailure(code))
  private def active: SourceStanding = SourceStanding.Active(archive)
  private def observing: F[TransferFailure, Standing] = source.standing.flatMap(s => targetStanding.map((s, _)))
  private def targetStanding: F[TransferFailure, TargetStanding] = target.standing(request.id)
  private def expectSource(expected: SourceStanding): F[TransferFailure, Unit] = source.standing.flatMap(s => check(s == expected, Refusal.SourceChanged))
  private def expectTarget(expected: TargetStanding, code: Refusal): F[TransferFailure, Unit] = targetStanding.flatMap(t => check(t == expected, code))
  private def running: F[TransferFailure, Unit] = stop.flatMap(s => check(!s, Refusal.Interrupted))
  private def rootCheck(root: Lease): F[TransferFailure, Unit] = root.fold[F[TransferFailure, Unit]](F.unit)(_.requireUnchanged)
  private def at(step: Step, root: Lease): F[TransferFailure, Unit] = running *> report(Notice.At(step)) *> rootCheck(root)

  def execute(cancelling: Boolean): F[TransferFailure, Result] = {
    val bound = request.placement match {
      case Placement.Store => true
      case Placement.Files(binding) => binding.archive == archive
    }
    check(bound, Refusal.RootAuthority) *> at(Step.Inspect, None) *> observing.flatMap { initial =>
      terminal(initial, cancelling) match {
        case Some(done) => done
        case None =>
          checkPair(initial, cancelling) *> withRoot { root =>
            // Acquiring exclusive root authority may have taken time. Do not act on the earlier standings.
            observing.flatMap { current => terminal(current, cancelling).getOrElse {
              checkPair(current, cancelling) *> (if (cancelling) cancelOpen(current, root) else runOpen(current, root))
            }}
          }
      }
    }
  }

  private def withRoot[A](work: Lease => F[TransferFailure, A]): F[TransferFailure, A] = request.placement match {
    case Placement.Store => work(None)
    case Placement.Files(binding) => roots match {
      case None => refuse(Refusal.RootAuthority)
      case Some(port) => port.exclusively(request) { view =>
        check(view.root == binding, Refusal.RootAuthority) *> view.requireUnchanged *> work(Some(view))
      }
    }
  }

  private def checkFrozen(f: Frozen): F[TransferFailure, Unit] =
    check(f.header.archive == archive, Refusal.SourceChanged) *> check(f.request == request, Refusal.WrongReservation)
  private def checkEmpty(i: RuntimeInventory): F[TransferFailure, Unit] =
    check(i.head.target == request.successor, Refusal.WrongReservation) *> validated(i.requireEmpty())
  private def checkDisabled(d: Disabled): F[TransferFailure, Unit] =
    check(d.id == request.id && d.target == request.successor, Refusal.Disabled)
  private def checkVerified(v: Verified): F[TransferFailure, Unit] = {
    val id = v.reservation.target
    checkFrozen(v.reservation.frozen) *>
      check(v.readHead.target == id && v.verifiedHead.target == id && v.readHead != v.verifiedHead, Refusal.TargetChanged)
  }
  private def checkRetired(r: Retirement): F[TransferFailure, Unit] =
    checkVerified(r.verified) *> check(r.reservation == r.verified.reservation, Refusal.WrongRetirement)
  private def checkHandoff(r: Retirement, proof: Option[RootHandoff]): F[TransferFailure, Unit] = check(r.reservation.placement match {
    case Placement.Store => proof.isEmpty
    case Placement.Files(binding) => proof.exists(p => p.root == binding && p.retirement == r)
  }, Refusal.RootAuthority)
  private def finished(r: Retirement, c: Complete): F[TransferFailure, Result] = for {
    evidence <- source.terminalEvidence(request.id)
    _ <- checkRetired(r)
    _ <- check(evidence.standing == SourceStanding.Retired(r) && evidence.cancellation.isEmpty, Refusal.WrongRetirement)
    _ <- check(c.retirement == r && c.verified == r.verified, Refusal.WrongRetirement)
    // c.head is the event head read from durable target state, not the current serving head.
    _ <- check(c.head.target == r.reservation.target && c.head != r.verified.readHead && c.head != r.verified.verifiedHead,
      Refusal.TargetChanged)
    _ <- checkHandoff(r, c.handoff)
    _ <- check(evidence.handoff == c.handoff, Refusal.RootAuthority)
    out <- finish(TransferTerminal.Completed(c))
  } yield out

  private def cancelled(d: Disabled, issued: Option[ClosedCancellation]): F[TransferFailure, Result] = for {
    _ <- checkDisabled(d)
    evidence <- source.terminalEvidence(request.id)
    _ <- check(evidence.standing == active, Refusal.SourceChanged)
    saved <- F.fromOption(TransferFailure(Refusal.MissingTerminalEvidence))(evidence.cancellation)
    winner <- target.negativeDecision(request.id)
    n = saved.negative
    _ <- checkFrozen(n.cancelling.frozen)
    _ <- check(winner.nonEmpty, Refusal.MissingTerminalEvidence)
    _ <- check(winner.contains(n) && n.disabled == d && issued.forall(_ == saved), Refusal.Disabled)
    _ <- check(evidence.handoff.isEmpty && (request.placement match {
      case Placement.Store => saved.reclaim.isEmpty
      case Placement.Files(binding) => saved.reclaim.exists(q => q.root == binding && q.cancelling == n.cancelling && q.disabled == d)
    }), Refusal.RootAuthority)
    out <- finish(TransferTerminal.Cancelled(saved))
  } yield out

  private def finish(decision: TransferTerminal): F[TransferFailure, Result] = source.finishPreparation(decision).attempt.flatMap {
    case Right(_) => decision match {
      case TransferTerminal.Completed(c) => report(Notice.CutoverComplete).as(Result.Finished(c))
      case TransferTerminal.Cancelled(c) => report(Notice.SourceActiveTargetDisabled).as(Result.Cancelled(c))
    }
    case Left(e) => F.pure(Result.CleanupIncomplete(decision, CleanupFailure(e.code)))
  }

  private def terminal(states: Standing, cancelling: Boolean): Option[F[TransferFailure, Result]] = states match {
    case (SourceStanding.Retired(r), TargetStanding.Complete(c)) if !cancelling => Some(finished(r, c))
    case (s: SourceStanding.Active, TargetStanding.Disabled(d)) =>
      Some(check(s == active, Refusal.SourceChanged) *> cancelled(d, None))
    case _ => None
  }

  private def checkPair(states: Standing, cancelling: Boolean): F[TransferFailure, Unit] = {
    def attached(f: Frozen, allowDisabled: Boolean): F[TransferFailure, Unit] = checkFrozen(f) *> (states._2 match {
      case TargetStanding.Empty(i) => checkEmpty(i)
      case TargetStanding.Reserved(r, _) => check(r.frozen == f, Refusal.WrongReservation)
      case TargetStanding.Verified(v) => checkVerified(v) *> check(v.reservation.frozen == f, Refusal.WrongReservation)
      case TargetStanding.Disabled(d) if allowDisabled => checkDisabled(d)
      case TargetStanding.Disabled(_) => refuse(Refusal.Disabled)
      case TargetStanding.Occupied => refuse(Refusal.TargetOccupied)
      case TargetStanding.Complete(_) => refuse(Refusal.WrongRetirement)
    })
    states match {
      case (s: SourceStanding.Active, t) => check(s == active && !cancelling, Refusal.SourceChanged) *> (t match {
        case TargetStanding.Empty(i) => checkEmpty(i)
        case TargetStanding.Occupied => refuse(Refusal.TargetOccupied)
        case _ => refuse(Refusal.WrongReservation)
      })
      case (SourceStanding.Frozen(f), _) => attached(f, allowDisabled = false)
      case (SourceStanding.Cancelling(c), _) => check(cancelling, Refusal.Disabled) *> attached(c.frozen, allowDisabled = true)
      case (SourceStanding.Retired(r), t) =>
        check(!cancelling, Refusal.WrongRetirement) *> checkRetired(r) *>
          check(t == TargetStanding.Verified(r.verified), Refusal.WrongRetirement)
    }
  }

  private def runOpen(states: Standing, root: Lease): F[TransferFailure, Result] = states match {
    case (_: SourceStanding.Active, TargetStanding.Empty(i)) => for {
      _ <- at(Step.Freeze, root)
      _ <- expectSource(active)
      _ <- expectTarget(TargetStanding.Empty(i), Refusal.TargetChanged)
      f <- source.freeze(request)
      _ <- checkFrozen(f)
      _ <- expectSource(SourceStanding.Frozen(f))
      result <- importFrozen(f, TargetStanding.Empty(i), root)
    } yield result
    case (SourceStanding.Frozen(f), TargetStanding.Verified(v)) => retire(f, v, root)
    case (SourceStanding.Frozen(f), t) => importFrozen(f, t, root)
    case (SourceStanding.Retired(r), _) => complete(r, root)
    case _ => refuse(Refusal.SourceChanged)
  }

  private def watch(view: Migration.View[F], root: Lease): Migration.View[F] = new Migration.View[F] {
    def witness: ExportWitness = view.witness
    def requireUnchanged: F[TransferFailure, Unit] = rootCheck(root) *> view.requireUnchanged
    def validateClosure: F[TransferFailure, Unit] = running *> rootCheck(root) *> view.validateClosure
    def page(kind: Kind, after: Option[Cursor]): F[TransferFailure, Page] = running *> rootCheck(root) *> view.page(kind, after)
    def fileWindow(file: FileId, offset: Long, length: Int): F[TransferFailure, Bytes] =
      running *> rootCheck(root) *> view.fileWindow(file, offset, length)
  }
  private def frozenView[A](f: Frozen, root: Lease)(work: Migration.View[F] => F[TransferFailure, A]): F[TransferFailure, A] = source.exporting(bounds) { raw =>
    val view = watch(raw, root)
    val expected = ExportWitness.Source(f)
    def unchanged = check(view.witness == expected, Refusal.SourceChanged) *> view.requireUnchanged
    unchanged *> work(view).tap(_ => unchanged)
  }

  private def importFrozen(f: Frozen, t: TargetStanding, root: Lease): F[TransferFailure, Result] = for {
    _ <- at(Step.Seal, root)
    manifest <- frozenView(f, root)(source.scan(_, bounds))
    _ <- report(Notice.Sealed(manifest.kinds.map(_.count).sum, manifest.kinds.map(_.bytes).sum))
    r = Reservation(f, manifest.root)
    progress <- t match {
      case TargetStanding.Empty(i) => reserve(r, manifest, i, root).as(Progress.Initial)
      case TargetStanding.Reserved(existing, progress) => check(existing == r, Refusal.WrongReservation).as(progress)
      case _ => refuse(Refusal.WrongReservation)
    }
    _ <- checkProgress(r, progress)
    _ <- if (progress == Progress.Initial) F.unit else {
      // A reopened source may split pages differently. The committed predecessor, not a fresh page, defines this cut.
      val seq = Sequence(progress.sequence.value - 1)
      for {
        last <- committed(r, seq)
        _ <- check(last.next == progress, Refusal.JournalDivergence)
        input <- if (seq.value == 0) F.pure(Progress.Initial) else committed(r, Sequence(seq.value - 1)).map(_.next)
        _ <- check(last.expected == input, Refusal.JournalDivergence)
      } yield ()
    }
    result <- advance(r, manifest, progress, root)
  } yield result

  private def reserve(r: Reservation, manifest: SealedManifest, i: RuntimeInventory, root: Lease): F[TransferFailure, Unit] = for {
    _ <- at(Step.Preflight, root)
    a <- frozenView(r.frozen, root)(target.preflight(r, manifest, _))
    _ <- check(a.reservation == r, Refusal.WrongReservation)
    _ <- checkEmpty(a.inventory)
    _ <- check(a.inventory.head == i.head, Refusal.TargetChanged)
    _ <- at(Step.Reserve, root)
    _ <- expectSource(SourceStanding.Frozen(r.frozen))
    _ <- targetStanding.flatMap {
      case TargetStanding.Empty(now) => checkEmpty(now) *> check(now.head == a.inventory.head, Refusal.TargetChanged)
      case TargetStanding.Disabled(_) => refuse(Refusal.Disabled)
      case TargetStanding.Occupied => refuse(Refusal.TargetOccupied)
      case _ => refuse(Refusal.TargetChanged)
    }
    expected = TargetStanding.Reserved(r, Progress.Initial)
    reply <- target.reserve(a)
    _ <- expectTarget(expected, Refusal.JournalDivergence)
    _ <- check(reply == expected, Refusal.JournalDivergence)
  } yield ()

  private def checkProgress(r: Reservation, at: Progress): F[TransferFailure, Unit] = for {
    _ <- check(at.sequence.value != 0 || at == Progress.Initial, Refusal.JournalGap)
    _ <- expectTarget(TargetStanding.Reserved(r, at), Refusal.JournalDivergence)
    journal <- target.journal(r)
    _ <- check(journal == at, Refusal.JournalDivergence)
    future <- target.committed(r, at.sequence)
    _ <- check(future.isEmpty, Refusal.JournalDivergence)
  } yield ()

  private def committed(r: Reservation, seq: Sequence): F[TransferFailure, JournalEntry] = target.committed(r, seq).flatMap {
    case None => refuse(Refusal.JournalGap)
    case Some(e) => for {
      _ <- check(e.reservation == r && e.expected.sequence == seq && seq.value < Long.MaxValue && e.next.sequence == seq.next,
        Refusal.JournalDivergence)
      _ <- check((e.expected == Progress.Initial) == (seq.value == 0), Refusal.JournalDivergence)
      _ <- check(advances(e), Refusal.JournalDivergence)
      _ <- check(e.evidence match {
        case CommitEvidence.Mongo(h, _) => h.target == r.target && r.target.backend == Backend.MongoDB
        case CommitEvidence.ClickHouse(h, _, _) => h.target == r.target && r.target.backend == Backend.ClickHouse
      }, Refusal.JournalDivergence)
    } yield e
  }

  private def advances(e: JournalEntry): Boolean = (e.expected.phase, e.next.phase) match {
    case (Phase.Copy(kind, after), later) =>
      val cursor = later match { case Phase.Copy(`kind`, c @ Some(_)) => c; case _ => None }
      val snapshot = ExportWitness.Source(e.reservation.frozen).snapshot
      after.foreach(_.check(kind, snapshot)); cursor.foreach(_.check(kind, snapshot))
      val forward = after.forall(a => cursor.forall(b => (a.position, b.position) match {
        case (CursorPosition.Keyset(last), CursorPosition.Keyset(next)) => keyOrder.lt(last, next)
        case (CursorPosition.Account(issuer, prior), CursorPosition.Account(other, next)) => issuer == other && prior != next
        case _ => false
      }))
      forward && Progress.copied(e.expected, cursor) == e.next
    case (Phase.Link(after), Phase.Link(c)) if c.nonEmpty && c != after => Progress.maintained(e.expected, c) == e.next
    case (_: Phase.Link, Phase.Fill(None)) => Progress.maintained(e.expected, None) == e.next
    case (Phase.Fill(after), Phase.Fill(c)) if c.nonEmpty && c != after => Progress.maintained(e.expected, c) == e.next
    case (_: Phase.Fill, Phase.Ready) => Progress.maintained(e.expected, None) == e.next
    case _ => false
  }

  private def advance(r: Reservation, manifest: SealedManifest, p: Progress, root: Lease): F[TransferFailure, Result] = {
    def persist(reply: => F[TransferFailure, JournalEntry], copy: Option[ImportUnit]): F[TransferFailure, Result] = for {
      _ <- expectSource(SourceStanding.Frozen(r.frozen))
      _ <- check(p.sequence.value < Long.MaxValue, Refusal.JournalGap)
      claim <- reply
      e <- committed(r, p.sequence)
      _ <- check(e == claim && e.expected == p && copy.forall(u => u.digest == e.digest && u.next == e.next), Refusal.JournalDivergence)
      _ <- checkProgress(r, e.next)
      result <- advance(r, manifest, e.next, root)
    } yield result
    p.phase match {
      case Phase.Copy(kind, after) => at(Step.Copy(kind), root) *> frozenView(r.frozen, root)(_.page(kind, after)).flatMap { page =>
        validated(ImportUnit.prepare(r, p, page, bounds)).flatMap(unit => persist(target.commit(unit), Some(unit)))
      }
      case _: Phase.Link => at(Step.Link, root) *> persist(target.fill(r, p, bounds), None)
      case _: Phase.Fill => at(Step.Fill, root) *> persist(target.fill(r, p, bounds), None)
      case Phase.Ready => verify(r, manifest, root)
    }
  }

  private def verify(r: Reservation, manifest: SealedManifest, root: Lease): F[TransferFailure, Result] = for {
    _ <- at(Step.Readback, root)
    read <- target.exporting(bounds)(v => target.readback(manifest, watch(v, root), bounds))
    _ <- check(read.reservation == r, Refusal.WrongReservation)
    _ <- at(Step.Verify, root)
    _ <- expectSource(SourceStanding.Frozen(r.frozen))
    claim <- target.verifyAt(r, read)
    v <- verifiedStanding
    _ <- check(v == claim && v.reservation == r && v.readHead == read.readHead, Refusal.TargetChanged)
    result <- retire(r.frozen, v, root)
  } yield result

  private def verifiedStanding: F[TransferFailure, Verified] = targetStanding.flatMap {
    case TargetStanding.Verified(v) => checkVerified(v).as(v)
    case _ => refuse(Refusal.TargetChanged)
  }
  private def currentVerified(v: Verified, root: Lease): F[TransferFailure, Unit] = for {
    _ <- expectTarget(TargetStanding.Verified(v), Refusal.TargetChanged)
    _ <- target.exporting(bounds) { raw =>
      val view = watch(raw, root)
      val expected = ExportWitness.Target(v.reservation, v.verifiedHead)
      check(view.witness == expected, Refusal.TargetChanged) *> view.requireUnchanged *>
        check(view.witness == expected, Refusal.TargetChanged)
    }
  } yield ()

  private def retire(f: Frozen, v: Verified, root: Lease): F[TransferFailure, Result] = for {
    _ <- at(Step.Retire, root)
    _ <- expectSource(SourceStanding.Frozen(f))
    // Not cross-database atomicity. Verified must fence writes; Complete also independently CASes this head.
    _ <- currentVerified(v, root)
    claim <- source.retire(v.reservation, v)
    _ <- check(claim.reservation == v.reservation && claim.verified == v, Refusal.WrongRetirement)
    _ <- expectSource(SourceStanding.Retired(claim))
    result <- complete(claim, root)
  } yield result

  private def onRoot[A](root: Lease)(work: Migration.Root[F] => F[TransferFailure, A]): F[TransferFailure, Option[A]] = root match {
    case Some(view) => work(view).map(Some(_))
    case None => F.pure(None)
  }

  private def complete(r: Retirement, root: Lease): F[TransferFailure, Result] = for {
    handoff <- onRoot(root) { view => for {
      _ <- at(Step.Handoff, root)
      _ <- currentVerified(r.verified, root)
      _ <- expectSource(SourceStanding.Retired(r))
      receipt <- view.handoff(r)
    } yield receipt }
    _ <- checkHandoff(r, handoff)
    _ <- at(Step.Complete, root)
    _ <- currentVerified(r.verified, root)
    _ <- expectSource(SourceStanding.Retired(r))
    claim <- target.complete(r.verified, r, handoff)
    _ <- expectTarget(TargetStanding.Complete(claim), Refusal.TargetChanged)
    _ <- check(claim.handoff == handoff, Refusal.RootAuthority)
    result <- finished(r, claim)
  } yield result

  private def cancelOpen(states: Standing, root: Lease): F[TransferFailure, Result] = {
    val begin = states._1 match {
      case SourceStanding.Frozen(f) => for {
        _ <- at(Step.BeginCancel, root)
        claim <- source.beginCancel(request.id)
        _ <- check(claim.frozen == f, Refusal.SourceChanged)
        _ <- expectSource(SourceStanding.Cancelling(claim))
      } yield claim
      case SourceStanding.Cancelling(c) => F.pure(c)
      case _ => refuse(Refusal.SourceChanged)
    }
    for {
      c <- begin
      t <- targetStanding
      _ <- checkPair((SourceStanding.Cancelling(c), t), cancelling = true)
      _ <- at(Step.Disable, root)
      _ <- expectSource(SourceStanding.Cancelling(c))
      d <- target.disable(c) // D alone does not identify which C won; both native adapters compare C on replay.
      _ <- checkDisabled(d)
      _ <- t match {
        case TargetStanding.Disabled(prior) => check(d == prior, Refusal.Disabled)
        case _ => F.unit
      }
      _ <- expectTarget(TargetStanding.Disabled(d), Refusal.Disabled)
      reclaimed <- onRoot(root) { view => for {
        _ <- at(Step.Reclaim, root)
        _ <- expectSource(SourceStanding.Cancelling(c))
        _ <- expectTarget(TargetStanding.Disabled(d), Refusal.Disabled)
        proof <- view.reclaim(c, d)
        _ <- check(proof.root == view.root && proof.cancelling == c && proof.disabled == d, Refusal.RootAuthority)
      } yield proof }
      _ <- at(Step.Thaw, root)
      _ <- expectSource(SourceStanding.Cancelling(c))
      _ <- expectTarget(TargetStanding.Disabled(d), Refusal.Disabled)
      claim <- source.thaw(c, d, reclaimed)
      _ <- check(claim == active, Refusal.SourceChanged)
      result <- cancelled(d, Some(ClosedCancellation(NegativeDecision(c,d),reclaimed)))
    } yield result
  }
}
