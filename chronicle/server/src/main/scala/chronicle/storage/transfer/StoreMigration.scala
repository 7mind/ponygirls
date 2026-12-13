package chronicle.storage.transfer

import cats.effect.IO
import cats.syntax.all.*
import java.util.UUID
import scala.util.control.NonFatal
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
  private type Lease = Option[RootTransferView]
  private type Standing = (SourceStanding, TargetStanding)

  def run: IO[Result] = execute(cancelling = false)
  def cancel: IO[Result] = execute(cancelling = true)

  private def check(ok: => Boolean, code: Refusal): IO[Unit] = IO(demand(ok, code))
  private def refuse[A](code: Refusal): IO[A] = IO.raiseError(TransferFailure(code))
  private def active: SourceStanding = SourceStanding.Active(archive)
  private def observing: IO[Standing] = (source.standing, targetStanding).tupled
  private def targetStanding: IO[TargetStanding] = target.standing(Some(request.id))
  private def expectSource(expected: SourceStanding): IO[Unit] = source.standing.flatMap(s => check(s == expected, Refusal.SourceChanged))
  private def expectTarget(expected: TargetStanding, code: Refusal): IO[Unit] = targetStanding.flatMap(t => check(t == expected, code))
  private def running: IO[Unit] = stop.flatMap(s => check(!s, Refusal.Interrupted))
  private def rootCheck(root: Lease): IO[Unit] = root.traverse_(_.requireUnchanged)
  private def at(step: Step, root: Lease): IO[Unit] = running *> report(Notice.At(step)) *> rootCheck(root)

  // Do not hand native error text (or causes containing it) to a command, even on a lost response.
  private def execute(cancelling: Boolean): IO[Result] = IO.defer {
    val bound = request.placement match {
      case Placement.Store => true
      case Placement.Files(binding) => binding.archive == archive
    }
    check(bound, Refusal.RootAuthority) *> at(Step.Inspect, None) *> observing.flatMap { initial =>
      terminal(initial, cancelling) match {
        case Some(done) => done
        case None =>
          IO(checkPair(initial, cancelling)) *> withRoot { root =>
            // Acquiring exclusive root authority may have taken time. Do not act on the earlier standings.
            observing.flatMap { current => terminal(current, cancelling).getOrElse {
              IO(checkPair(current, cancelling)) *> (if (cancelling) cancelOpen(current, root) else runOpen(current, root))
            }}
          }
      }
    }
  }.adaptError {
    case e: TransferFailure => TransferFailure(e.code, e.kind, e.range.filter(r => r >= 0 && r <= 255))
    case NonFatal(_) => TransferFailure(Refusal.Interrupted)
  }

  private def withRoot[A](work: Lease => IO[A]): IO[A] = request.placement match {
    case Placement.Store => work(None)
    case Placement.Files(binding) => roots match {
      case None => refuse(Refusal.RootAuthority)
      case Some(port) => port.exclusively(request) { view =>
        check(view.root == binding, Refusal.RootAuthority) *> view.requireUnchanged *> work(Some(view))
      }
    }
  }

  private def checkFrozen(f: Frozen): Unit = {
    demand(f.header.archive == archive, Refusal.SourceChanged)
    demand(f.request == request, Refusal.WrongReservation)
  }
  private def checkEmpty(i: RuntimeInventory): Unit = {
    demand(i.head.target == request.successor, Refusal.WrongReservation)
    i.requireEmpty()
  }
  private def checkDisabled(d: Disabled): Unit =
    demand(d.id == request.id && d.target == request.successor, Refusal.Disabled)
  private def checkVerified(v: Verified): Unit = {
    checkFrozen(v.reservation.frozen)
    val id = v.reservation.target
    demand(v.readHead.target == id && v.verifiedHead.target == id && v.readHead != v.verifiedHead, Refusal.TargetChanged)
  }
  private def checkRetired(r: Retirement): Unit = {
    checkVerified(r.verified)
    demand(r.reservation == r.verified.reservation, Refusal.WrongRetirement)
  }
  private def checkHandoff(r: Retirement, proof: Option[RootHandoff]): Unit = demand(r.reservation.placement match {
    case Placement.Store => proof.isEmpty
    case Placement.Files(binding) => proof.exists(p => p.root == binding && p.retirement == r)
  }, Refusal.RootAuthority)
  private def finished(r: Retirement, c: Complete): IO[Result] = for {
    evidence <- source.terminalEvidence(request.id)
    _ <- IO {
      checkRetired(r)
      demand(evidence.standing == SourceStanding.Retired(r) && evidence.cancellation.isEmpty, Refusal.WrongRetirement)
      demand(c.retirement == r && c.verified == r.verified, Refusal.WrongRetirement)
      // c.head is the event head read from durable target state, not the current serving head.
      demand(c.head.target == r.reservation.target && c.head != r.verified.readHead && c.head != r.verified.verifiedHead,
        Refusal.TargetChanged)
      checkHandoff(r, c.handoff)
      demand(evidence.handoff == c.handoff, Refusal.RootAuthority)
    }
    out <- finish(TransferTerminal.Completed(c))
  } yield out

  private def cancelled(d: Disabled, issued: Option[ClosedCancellation]): IO[Result] = for {
    _ <- IO(checkDisabled(d))
    evidence <- source.terminalEvidence(request.id)
    _ <- check(evidence.standing == active, Refusal.SourceChanged)
    saved <- evidence.cancellation.fold(refuse[ClosedCancellation](Refusal.MissingTerminalEvidence))(IO.pure)
    winner <- target.negativeDecision(request.id)
    _ <- IO {
      val n = saved.negative
      checkFrozen(n.cancelling.frozen)
      demand(winner.nonEmpty, Refusal.MissingTerminalEvidence)
      demand(winner.contains(n) && n.disabled == d && issued.forall(_ == saved), Refusal.Disabled)
      demand(evidence.handoff.isEmpty && (request.placement match {
        case Placement.Store => saved.reclaim.isEmpty
        case Placement.Files(binding) => saved.reclaim.exists(q => q.root == binding && q.cancelling == n.cancelling && q.disabled == d)
      }), Refusal.RootAuthority)
    }
    out <- finish(TransferTerminal.Cancelled(saved))
  } yield out

  private def finish(decision: TransferTerminal): IO[Result] = IO.defer(source.finishPreparation(decision)).attempt.flatMap {
    case Right(_) => decision match {
      case TransferTerminal.Completed(c) => report(Notice.CutoverComplete).as(Result.Finished(c))
      case TransferTerminal.Cancelled(c) => report(Notice.SourceActiveTargetDisabled).as(Result.Cancelled(c))
    }
    case Left(e: TransferFailure) => IO.pure(Result.CleanupIncomplete(decision, CleanupFailure(e.code)))
    case Left(NonFatal(_)) => IO.pure(Result.CleanupIncomplete(decision, CleanupFailure(Refusal.Interrupted)))
    case Left(fatal) => IO.raiseError(fatal)
  }

  private def terminal(states: Standing, cancelling: Boolean): Option[IO[Result]] = states match {
    case (SourceStanding.Retired(r), TargetStanding.Complete(c)) if !cancelling => Some(finished(r, c))
    case (s: SourceStanding.Active, TargetStanding.Disabled(d)) =>
      Some(check(s == active, Refusal.SourceChanged) *> cancelled(d, None))
    case _ => None
  }

  private def checkPair(states: Standing, cancelling: Boolean): Unit = {
    def attached(f: Frozen, allowDisabled: Boolean): Unit = {
      checkFrozen(f)
      states._2 match {
        case TargetStanding.Empty(i) => checkEmpty(i)
        case TargetStanding.Reserved(r, _) => demand(r.frozen == f, Refusal.WrongReservation)
        case TargetStanding.Verified(v) => checkVerified(v); demand(v.reservation.frozen == f, Refusal.WrongReservation)
        case TargetStanding.Disabled(d) if allowDisabled => checkDisabled(d)
        case TargetStanding.Disabled(_) => throw TransferFailure(Refusal.Disabled)
        case TargetStanding.Occupied => throw TransferFailure(Refusal.TargetOccupied)
        case TargetStanding.Complete(_) => throw TransferFailure(Refusal.WrongRetirement)
      }
    }
    states match {
      case (s: SourceStanding.Active, t) =>
        demand(s == active && !cancelling, Refusal.SourceChanged)
        t match {
          case TargetStanding.Empty(i) => checkEmpty(i)
          case TargetStanding.Occupied => throw TransferFailure(Refusal.TargetOccupied)
          case _ => throw TransferFailure(Refusal.WrongReservation)
        }
      case (SourceStanding.Frozen(f), _) => attached(f, allowDisabled = false)
      case (SourceStanding.Cancelling(c), _) =>
        demand(cancelling, Refusal.Disabled)
        attached(c.frozen, allowDisabled = true)
      case (SourceStanding.Retired(r), t) =>
        demand(!cancelling, Refusal.WrongRetirement)
        checkRetired(r)
        demand(t == TargetStanding.Verified(r.verified), Refusal.WrongRetirement)
    }
  }

  private def runOpen(states: Standing, root: Lease): IO[Result] = states match {
    case (_: SourceStanding.Active, TargetStanding.Empty(i)) => for {
      _ <- at(Step.Freeze, root)
      _ <- expectSource(active)
      _ <- expectTarget(TargetStanding.Empty(i), Refusal.TargetChanged)
      f <- source.freeze(request)
      _ <- IO(checkFrozen(f))
      _ <- expectSource(SourceStanding.Frozen(f))
      result <- importFrozen(f, TargetStanding.Empty(i), root)
    } yield result
    case (SourceStanding.Frozen(f), TargetStanding.Verified(v)) => retire(f, v, root)
    case (SourceStanding.Frozen(f), t) => importFrozen(f, t, root)
    case (SourceStanding.Retired(r), _) => complete(r, root)
    case _ => refuse(Refusal.SourceChanged)
  }

  private def watch(view: ExportView, root: Lease): ExportView = new ExportView {
    def witness: ExportWitness = view.witness
    def requireUnchanged: IO[Unit] = rootCheck(root) *> view.requireUnchanged
    def validateClosure: IO[Unit] = running *> rootCheck(root) *> view.validateClosure
    def page(kind: Kind, after: Option[Cursor]): IO[Page] = running *> rootCheck(root) *> view.page(kind, after)
    def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] =
      running *> rootCheck(root) *> view.fileWindow(file, offset, length)
  }
  private def frozenView[A](f: Frozen, root: Lease)(work: ExportView => IO[A]): IO[A] = source.exporting(bounds) { raw =>
    val view = watch(raw, root)
    val expected = ExportWitness.Source(f)
    def unchanged = check(view.witness == expected, Refusal.SourceChanged) *> view.requireUnchanged
    unchanged *> work(view).flatTap(_ => unchanged)
  }

  private def importFrozen(f: Frozen, t: TargetStanding, root: Lease): IO[Result] = for {
    _ <- at(Step.Seal, root)
    manifest <- frozenView(f, root)(ExportView.scan(_, bounds))
    _ <- report(Notice.Sealed(manifest.kinds.map(_.count).sum, manifest.kinds.map(_.bytes).sum))
    r = Reservation(f, manifest.root)
    progress <- t match {
      case TargetStanding.Empty(i) => reserve(r, manifest, i, root).as(Progress.Initial)
      case TargetStanding.Reserved(existing, progress) => check(existing == r, Refusal.WrongReservation).as(progress)
      case _ => refuse(Refusal.WrongReservation)
    }
    _ <- checkProgress(r, progress)
    _ <- if (progress == Progress.Initial) IO.unit else {
      // A reopened source may split pages differently. The committed predecessor, not a fresh page, defines this cut.
      val seq = Sequence(progress.sequence.value - 1)
      for {
        last <- committed(r, seq)
        _ <- check(last.next == progress, Refusal.JournalDivergence)
        input <- if (seq.value == 0) IO.pure(Progress.Initial) else committed(r, Sequence(seq.value - 1)).map(_.next)
        _ <- check(last.expected == input, Refusal.JournalDivergence)
      } yield ()
    }
    result <- advance(r, manifest, progress, root)
  } yield result

  private def reserve(r: Reservation, manifest: SealedManifest, i: RuntimeInventory, root: Lease): IO[Unit] = for {
    _ <- at(Step.Preflight, root)
    a <- frozenView(r.frozen, root)(target.preflight(r, manifest, _))
    _ <- IO {
      demand(a.reservation == r, Refusal.WrongReservation)
      checkEmpty(a.inventory)
      demand(a.inventory.head == i.head, Refusal.TargetChanged)
    }
    _ <- at(Step.Reserve, root)
    _ <- expectSource(SourceStanding.Frozen(r.frozen))
    _ <- targetStanding.flatMap {
      case TargetStanding.Empty(now) => IO { checkEmpty(now); demand(now.head == a.inventory.head, Refusal.TargetChanged) }
      case TargetStanding.Disabled(_) => refuse(Refusal.Disabled)
      case TargetStanding.Occupied => refuse(Refusal.TargetOccupied)
      case _ => refuse(Refusal.TargetChanged)
    }
    expected = TargetStanding.Reserved(r, Progress.Initial)
    reply <- target.reserve(a)
    _ <- expectTarget(expected, Refusal.JournalDivergence)
    _ <- check(reply == expected, Refusal.JournalDivergence)
  } yield ()

  private def checkProgress(r: Reservation, at: Progress): IO[Unit] = for {
    _ <- check(at.sequence.value != 0 || at == Progress.Initial, Refusal.JournalGap)
    _ <- expectTarget(TargetStanding.Reserved(r, at), Refusal.JournalDivergence)
    journal <- target.journal(r)
    _ <- check(journal == at, Refusal.JournalDivergence)
    future <- target.committed(r, at.sequence)
    _ <- check(future.isEmpty, Refusal.JournalDivergence)
  } yield ()

  private def committed(r: Reservation, seq: Sequence): IO[JournalEntry] = target.committed(r, seq).flatMap {
    case None => refuse(Refusal.JournalGap)
    case Some(e) => IO {
      demand(e.reservation == r && e.expected.sequence == seq && seq.value < Long.MaxValue && e.next.sequence == seq.next,
        Refusal.JournalDivergence)
      demand((e.expected == Progress.Initial) == (seq.value == 0), Refusal.JournalDivergence)
      val next = (e.expected.phase, e.next.phase) match {
        case (Phase.Copy(kind, after), later) =>
          val cursor = later match { case Phase.Copy(`kind`, c @ Some(_)) => c; case _ => None }
          val snapshot = ExportWitness.Source(r.frozen).snapshot
          after.foreach(_.check(kind, snapshot)); cursor.foreach(_.check(kind, snapshot))
          for (a <- after; b <- cursor) demand((a.position, b.position) match {
            case (CursorPosition.Keyset(last), CursorPosition.Keyset(next)) => keyOrder.lt(last, next)
            case (CursorPosition.Account(issuer, prior), CursorPosition.Account(other, next)) => issuer == other && prior != next
            case _ => false
          }, Refusal.JournalDivergence)
          Progress.copied(e.expected, cursor)
        case (Phase.Link(after), Phase.Link(c)) if c.nonEmpty && c != after => Progress.maintained(e.expected, c)
        case (_: Phase.Link, Phase.Fill(None)) => Progress.maintained(e.expected, None)
        case (Phase.Fill(after), Phase.Fill(c)) if c.nonEmpty && c != after => Progress.maintained(e.expected, c)
        case (_: Phase.Fill, Phase.Ready) => Progress.maintained(e.expected, None)
        case _ => throw TransferFailure(Refusal.JournalDivergence)
      }
      demand(next == e.next, Refusal.JournalDivergence)
      demand(e.evidence match {
        case CommitEvidence.Mongo(h, _) => h.target == r.target && r.target.backend == Backend.MongoDB
        case CommitEvidence.ClickHouse(h, _, _) => h.target == r.target && r.target.backend == Backend.ClickHouse
      }, Refusal.JournalDivergence)
      e
    }
  }

  private def advance(r: Reservation, manifest: SealedManifest, p: Progress, root: Lease): IO[Result] = {
    def persist(reply: IO[JournalEntry], copy: Option[ImportUnit]): IO[Result] = for {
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
        val unit = ImportUnit.prepare(r, p, page, bounds)
        persist(target.commit(unit), Some(unit))
      }
      case _: Phase.Link => at(Step.Link, root) *> persist(target.fill(r, p, bounds), None)
      case _: Phase.Fill => at(Step.Fill, root) *> persist(target.fill(r, p, bounds), None)
      case Phase.Ready => verify(r, manifest, root)
    }
  }

  private def verify(r: Reservation, manifest: SealedManifest, root: Lease): IO[Result] = for {
    _ <- at(Step.Readback, root)
    read <- target.exporting(bounds)(v => ReadbackWitness.scan(manifest, watch(v, root), bounds))
    _ <- check(read.reservation == r, Refusal.WrongReservation)
    _ <- at(Step.Verify, root)
    _ <- expectSource(SourceStanding.Frozen(r.frozen))
    claim <- target.verifyAt(r, read)
    v <- verifiedStanding
    _ <- check(v == claim && v.reservation == r && v.readHead == read.readHead, Refusal.TargetChanged)
    result <- retire(r.frozen, v, root)
  } yield result

  private def verifiedStanding: IO[Verified] = targetStanding.flatMap {
    case TargetStanding.Verified(v) => IO { checkVerified(v); v }
    case _ => refuse(Refusal.TargetChanged)
  }
  private def currentVerified(v: Verified, root: Lease): IO[Unit] = for {
    _ <- expectTarget(TargetStanding.Verified(v), Refusal.TargetChanged)
    _ <- target.exporting(bounds) { raw =>
      val view = watch(raw, root)
      val expected = ExportWitness.Target(v.reservation, v.verifiedHead)
      check(view.witness == expected, Refusal.TargetChanged) *> view.requireUnchanged *>
        check(view.witness == expected, Refusal.TargetChanged)
    }
  } yield ()

  private def retire(f: Frozen, v: Verified, root: Lease): IO[Result] = for {
    _ <- at(Step.Retire, root)
    _ <- expectSource(SourceStanding.Frozen(f))
    // Not cross-database atomicity. Verified must fence writes; Complete also independently CASes this head.
    _ <- currentVerified(v, root)
    claim <- source.retire(v.reservation, v)
    _ <- check(claim.reservation == v.reservation && claim.verified == v, Refusal.WrongRetirement)
    _ <- expectSource(SourceStanding.Retired(claim))
    result <- complete(claim, root)
  } yield result

  private def complete(r: Retirement, root: Lease): IO[Result] = for {
    handoff <- root.traverse { view => for {
      _ <- at(Step.Handoff, root)
      _ <- currentVerified(r.verified, root)
      _ <- expectSource(SourceStanding.Retired(r))
      receipt <- view.handoff(r)
    } yield receipt }
    _ <- IO(checkHandoff(r, handoff))
    _ <- at(Step.Complete, root)
    _ <- currentVerified(r.verified, root)
    _ <- expectSource(SourceStanding.Retired(r))
    claim <- target.complete(r.verified, r, handoff)
    _ <- expectTarget(TargetStanding.Complete(claim), Refusal.TargetChanged)
    _ <- check(claim.handoff == handoff, Refusal.RootAuthority)
    result <- finished(r, claim)
  } yield result

  private def cancelOpen(states: Standing, root: Lease): IO[Result] = {
    val begin = states._1 match {
      case SourceStanding.Frozen(f) => for {
        _ <- at(Step.BeginCancel, root)
        claim <- source.beginCancel(request.id)
        _ <- check(claim.frozen == f, Refusal.SourceChanged)
        _ <- expectSource(SourceStanding.Cancelling(claim))
      } yield claim
      case SourceStanding.Cancelling(c) => IO.pure(c)
      case _ => refuse(Refusal.SourceChanged)
    }
    for {
      c <- begin
      t <- targetStanding
      _ <- IO(checkPair((SourceStanding.Cancelling(c), t), cancelling = true))
      _ <- at(Step.Disable, root)
      _ <- expectSource(SourceStanding.Cancelling(c))
      d <- target.disable(c) // D alone does not identify which C won; both native adapters compare C on replay.
      _ <- IO(checkDisabled(d))
      _ <- t match {
        case TargetStanding.Disabled(prior) => check(d == prior, Refusal.Disabled)
        case _ => IO.unit
      }
      _ <- expectTarget(TargetStanding.Disabled(d), Refusal.Disabled)
      reclaimed <- root.traverse { view => for {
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
