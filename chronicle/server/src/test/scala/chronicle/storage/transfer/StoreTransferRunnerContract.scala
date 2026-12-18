package chronicle.storage.transfer

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.util.UUID
import Fixtures.*
import Manifest.*
import StoreMigration.{CleanupFailure, Notice, Result, Step}

/** Each leg supplies independent endpoints and durable fault observations, not a mock of the runner. */
private[chronicle] abstract class StoreTransferRunnerContract extends munit.FunSuite {
  protected def pair(data: Seed, options: Options): Resource[IO, Pair]
  private val bounds = Bounds(7, Bounds.Production.bytes)
  private val files = Placement.Files(fileRoot)
  private val silent: Notice => IO[Unit] = _ => IO.unit
  private val interrupted = IO.raiseError[Nothing](TransferFailure(Refusal.Interrupted))

  private final class Session(val p: Pair, s: Seed) {
    val request: FreezeRequest = FreezeRequest(FreezeId(s.header.freeze), p.targetId, s.header.placement)
    val archive: UUID = s.header.archive
    val active: SourceStanding = SourceStanding.Active(archive)
    def source: StoreRetirement = p.source
    def target: IO[StoreImport] = p.reopenTarget
    def standing: IO[TargetStanding] = target.flatMap(_.standing(Some(request.id)))
    def runner(onSource: StoreRetirement = source, onTarget: StoreImport => StoreImport = identity,
      onRoots: StoreRootTransfer = p.roots, report: Notice => IO[Unit] = silent,
      stop: IO[Boolean] = IO.pure(false), wanted: FreezeRequest = request,
      from: UUID = archive, limits: Bounds = bounds): IO[StoreMigration] = target.map(t =>
      new StoreMigration(onSource, onTarget(t), Some(onRoots), from, wanted, limits, stop, report))
    def run: IO[Result] = runner().flatMap(_.run)
    def cancel: IO[Result] = runner().flatMap(_.cancel)
    def prepareFrozen: IO[Frozen] = request.placement match {
      case Placement.Store => source.freeze(request)
      case _: Placement.Files => p.roots.exclusively(request)(_ => source.freeze(request))
    }
  }
  private def exercise(name: String, data: => Seed = seed(), options: Options = Options())(testBody: Session => IO[Unit]): Unit =
    test(name) { IO(data).flatMap(s => pair(s, options).use(p => testBody(new Session(p, s)))).unsafeToFuture() }

  private def rejects[A](io: IO[A], code: Refusal): IO[Unit] = io.attempt.map {
    case Left(e: TransferFailure) => assertEquals(e.code, code)
    case Left(other) => throw other
    case Right(_) => fail(s"expected refusal $code")
  }
  private def receipt(r: Result): Complete = r match {
    case Result.Finished(c) => c
    case _ => fail("expected completed transfer")
  }
  private def completed(s: Session, result: Result): IO[Complete] = {
    val c = receipt(result)
    (s.source.standing, s.standing).mapN { (source, target) =>
      assertEquals(source, SourceStanding.Retired(c.retirement)); assertEquals(target, TargetStanding.Complete(c)); c
    }
  }
  private def cancelled(s: Session, result: Result): IO[Unit] = (s.source.standing, s.standing).mapN { (source, target) =>
    val saved = result match {
      case Result.Cancelled(c) => c
      case _ => fail("expected a recovered cancellation")
    }
    assertEquals(source, s.active)
    assertEquals(saved.negative.cancelling.frozen.request, s.request)
    target match {
      case TargetStanding.Disabled(d) =>
        assertEquals(d.id, s.request.id); assertEquals(d.target, s.p.targetId)
        assertEquals(saved.negative.disabled, d)
      case _ => fail("target was not durably disabled")
    }
  }
  private def frozen(s: Session): IO[Unit] = s.source.standing.map {
    case SourceStanding.Frozen(f) => assertEquals(f.request, s.request)
    case _ => fail("source did not stay frozen")
  }
  private def heldReady(s: Session): IO[Unit] = frozen(s) *> s.standing.map {
    case TargetStanding.Reserved(_, p) => assertEquals(p.phase, Phase.Ready)
    case _ => fail("target did not stay ready for independent readback")
  } *> rejects(s.p.ordinaryWrite, Refusal.NotReady)

  private class SourcePort(base: StoreRetirement) extends StoreRetirement {
    def terminalEvidence(id: FreezeId): IO[SourceTerminalEvidence] = base.terminalEvidence(id)
    def finishPreparation(d: TransferTerminal): IO[Unit] = base.finishPreparation(d)
    def standing: IO[SourceStanding] = base.standing
    def freeze(r: FreezeRequest): IO[Frozen] = base.freeze(r)
    def beginCancel(id: FreezeId): IO[Cancelling] = base.beginCancel(id)
    def thaw(c: Cancelling, d: Disabled, root: Option[RootReclaim]): IO[SourceStanding] = base.thaw(c, d, root)
    def retire(r: Reservation, v: Verified): IO[Retirement] = base.retire(r, v)
    def exporting[A](b: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(b)(work)
  }
  private class TargetPort(base: StoreImport) extends StoreImport {
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def standing(f: Option[FreezeId]): IO[TargetStanding] = base.standing(f)
    def preflight(r: Reservation, m: SealedManifest, view: ExportView): IO[Admission] = base.preflight(r, m, view)
    def reserve(a: Admission): IO[TargetStanding] = base.reserve(a)
    def journal(r: Reservation): IO[Progress] = base.journal(r)
    def committed(r: Reservation, seq: Sequence): IO[Option[JournalEntry]] = base.committed(r, seq)
    def commit(u: ImportUnit): IO[JournalEntry] = base.commit(u)
    def fill(r: Reservation, p: Progress, b: Bounds): IO[JournalEntry] = base.fill(r, p, b)
    def disable(c: Cancelling): IO[Disabled] = base.disable(c)
    def verifyAt(r: Reservation, w: ReadbackWitness): IO[Verified] = base.verifyAt(r, w)
    def complete(v: Verified, r: Retirement, root: Option[RootHandoff]): IO[Complete] = base.complete(v, r, root)
    def exporting[A](b: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(b)(work)
  }
  private class View(base: ExportView) extends ExportView {
    def witness: ExportWitness = base.witness
    def validateClosure: IO[Unit] = base.validateClosure
    def fileWindow(f: FileId, offset: Long, length: Int): IO[Bytes] = base.fileWindow(f, offset, length)
    def requireUnchanged: IO[Unit] = base.requireUnchanged
    def page(k: Kind, after: Option[Cursor]): IO[Page] = base.page(k, after)
  }
  private class RootView(base: RootTransferView) extends RootTransferView {
    def root = base.root
    def requireUnchanged: IO[Unit] = base.requireUnchanged
    def handoff(r: Retirement): IO[RootHandoff] = base.handoff(r)
    def reclaim(c: Cancelling, d: Disabled): IO[RootReclaim] = base.reclaim(c, d)
  }
  private def wrapRoots(base: StoreRootTransfer)(wrap: RootTransferView => RootTransferView): StoreRootTransfer = new StoreRootTransfer {
    def exclusively[A](r: FreezeRequest)(work: RootTransferView => IO[A]): IO[A] = base.exclusively(r)(v => work(wrap(v)))
  }
  private def unexpected[A]: IO[A] = IO.raiseError(new AssertionError("terminal retry touched a live endpoint operation"))
  private val noRoots = new StoreRootTransfer {
    def exclusively[A](r: FreezeRequest)(work: RootTransferView => IO[A]): IO[A] = unexpected
  }

  private enum MutationStep { case Freeze, Reserve, Copy, Validate, Link, Fill, Verify, Retire, Handoff, Complete, BeginCancel, Disable, Reclaim, Thaw }
  import MutationStep.*
  private final class Crash(s: Session, affected: MutationStep, when: FailurePoint) {
    var previous: Option[Progress] = None
    var rootHandoff: Option[RootHandoff] = None
    var rootReclaim: Option[RootReclaim] = None
    private def interrupt[A](step: MutationStep, progress: Option[Progress], run: IO[A]): IO[A] = {
      if (step != affected) run
      else IO { previous = progress } *> (when match {
        case FailurePoint.BeforeCommit => interrupted
        case FailurePoint.LostReply => run.flatMap { value =>
          IO(value match {
            case p: RootHandoff => rootHandoff = Some(p)
            case p: RootReclaim => rootReclaim = Some(p)
            case _ => ()
          }) *> interrupted
        }
      })
    }
    private val source = new SourcePort(s.source) {
      override def freeze(r: FreezeRequest): IO[Frozen] = interrupt(Freeze, None, super.freeze(r))
      override def retire(r: Reservation, v: Verified): IO[Retirement] = interrupt(Retire, None, super.retire(r, v))
      override def beginCancel(id: FreezeId): IO[Cancelling] = interrupt(BeginCancel, None, super.beginCancel(id))
      override def thaw(c: Cancelling, d: Disabled, root: Option[RootReclaim]): IO[SourceStanding] =
        interrupt(Thaw, None, super.thaw(c, d, root))
    }
    private def target(base: StoreImport): StoreImport = new TargetPort(base) {
      override def reserve(a: Admission): IO[TargetStanding] = interrupt(Reserve, None, super.reserve(a))
      override def commit(u: ImportUnit): IO[JournalEntry] = interrupt(Copy, Some(u.expected), super.commit(u))
      override def fill(r: Reservation, p: Progress, b: Bounds): IO[JournalEntry] = p.phase match {
        case _: Phase.Link => s.p.linkedRecords.flatMap { n =>
          interrupt(if (n == 0) Validate else Link, Some(p), super.fill(r, p, b))
        }
        case _ => interrupt(Fill, Some(p), super.fill(r, p, b))
      }
      override def verifyAt(r: Reservation, w: ReadbackWitness): IO[Verified] = interrupt(Verify, None, super.verifyAt(r, w))
      override def complete(v: Verified, r: Retirement, root: Option[RootHandoff]): IO[Complete] =
        interrupt(MutationStep.Complete, None, super.complete(v, r, root))
      override def disable(c: Cancelling): IO[Disabled] = interrupt(Disable, None, super.disable(c))
    }
    private val roots = wrapRoots(s.p.roots)(base => new RootView(base) {
      override def handoff(r: Retirement): IO[RootHandoff] = interrupt(Handoff, None, super.handoff(r))
      override def reclaim(c: Cancelling, d: Disabled): IO[RootReclaim] = interrupt(Reclaim, None, super.reclaim(c, d))
    })
    def runner: IO[StoreMigration] = s.runner(source, target, roots)
  }

  private val forward = Vector(Freeze, Reserve, Copy, Validate, Link, Fill, Verify, Retire, Handoff, MutationStep.Complete)
  private val cancelling = Vector(BeginCancel, Disable, Reclaim, Thaw)
  private def committedBeforeCrash(s: Session, crash: Crash, durable: Boolean): IO[Unit] = s.standing.flatMap {
    case TargetStanding.Reserved(r, p) => for {
      before <- IO(crash.previous.get)
      t <- s.target
      progress <- t.journal(r)
      entry <- t.committed(r, before.sequence)
      _ <- IO {
        assertEquals(progress, p)
        if (durable) { assertEquals(entry.map(_.expected), Some(before)); assertEquals(entry.map(_.next), Some(p)); assertNotEquals(p, before) }
        else { assertEquals(p, before); assertEquals(entry, None) }
      }
    } yield ()
    case _ => IO(fail("import progress not observable"))
  }
  private def interruptedForward(s: Session, crash: Crash, step: MutationStep, durable: Boolean): IO[Unit] =
    (s.source.standing, s.standing).tupled.flatMap { (source, target) =>
      val held = IO(assert(source.isInstanceOf[SourceStanding.Frozen]))
      val retired = IO(assert(source.isInstanceOf[SourceStanding.Retired]))
      val verified = IO(assert(target.isInstanceOf[TargetStanding.Verified]))
      val empty = IO(assert(target.isInstanceOf[TargetStanding.Empty]))
      val blocked = rejects(s.p.ordinaryWrite, Refusal.NotReady)
      step match {
        case Freeze => (if (durable) held else IO(assertEquals(source, s.active))) *> empty *> blocked
        case Reserve => held *> (if (durable) IO(target match {
          case TargetStanding.Reserved(_, p) => assertEquals(p, Progress.Initial)
          case _ => fail("reservation reply was lost without persisting reservation")
        }) else empty) *> blocked
        case Copy | Validate | Link | Fill => held *> committedBeforeCrash(s, crash, durable) *> blocked
        case Verify => if (durable) held *> verified *> blocked else heldReady(s)
        case Retire => (if (durable) retired else held) *> verified *> blocked
        case Handoff => retired *> verified *> blocked
        case MutationStep.Complete => retired *> (if (durable) IO(assert(target.isInstanceOf[TargetStanding.Complete])) *> s.p.ordinaryWrite
          else verified *> blocked)
        case _ => IO(fail("not a forward step"))
      }
    }

  for (step <- forward; when <- FailurePoint.values) exercise(s"forward $step: $when then reopen",
      seed(if (step == Handoff || step == MutationStep.Complete) files else Placement.Store)) { s =>
    val crash = new Crash(s, step, when)
    for {
      broken <- crash.runner
      _ <- rejects(broken.run, Refusal.Interrupted)
      _ <- interruptedForward(s, crash, step, when == FailurePoint.LostReply)
      result <- s.run
      c <- completed(s, result)
      _ <- IO(crash.rootHandoff.foreach(first => assertEquals(c.handoff, Some(first))))
      _ <- s.p.ordinaryWrite
    } yield ()
  }

  for (step <- cancelling; when <- FailurePoint.values) exercise(s"cancel $step: $when then reopen", seed(files)) { s =>
    val crash = new Crash(s, step, when)
    val durable = when == FailurePoint.LostReply
    val thawed = durable && step == Thaw
    val disabled = step == Reclaim || step == Thaw || (durable && step == Disable)
    for {
      _ <- s.prepareFrozen
      broken <- crash.runner
      _ <- rejects(broken.cancel, Refusal.Interrupted)
      source <- s.source.standing
      target <- s.standing
      _ <- IO {
        if (thawed) assertEquals(source, s.active)
        else if (!durable && step == BeginCancel) assert(source.isInstanceOf[SourceStanding.Frozen])
        else assert(source.isInstanceOf[SourceStanding.Cancelling])
        if (disabled) assert(target.isInstanceOf[TargetStanding.Disabled])
        else assert(target.isInstanceOf[TargetStanding.Empty])
      }
      _ <- rejects(s.p.ordinaryWrite, Refusal.NotReady)
      _ <- if (source.isInstanceOf[SourceStanding.Cancelling]) rejects(s.run, Refusal.Disabled) else IO.unit
      roots = if (thawed) noRoots else wrapRoots(s.p.roots)(base => new RootView(base) {
        override def reclaim(c: Cancelling, d: Disabled): IO[RootReclaim] = super.reclaim(c, d).flatTap(proof =>
          IO(crash.rootReclaim.foreach(first => assertEquals(proof, first))))
      })
      recover <- if (thawed) s.runner(onRoots = noRoots, onSource = new SourcePort(s.source) {
        override def thaw(c: Cancelling, d: Disabled, root: Option[RootReclaim]): IO[SourceStanding] = unexpected
      }, onTarget = t => new TargetPort(t) {
        override def disable(c: Cancelling): IO[Disabled] = unexpected
      }) else s.runner(onRoots = roots)
      _ <- if (thawed) recover.run.flatMap(cancelled(s, _)) else IO.unit
      done <- recover.cancel
      _ <- cancelled(s, done)
    } yield ()
  }

  private def inspectComplete(s: Session, observe: Complete => Complete): IO[StoreMigration] =
    s.runner(onSource = new SourcePort(s.source) {
      override def exporting[A](b: Bounds)(work: ExportView => IO[A]): IO[A] = unexpected
      override def retire(r: Reservation, v: Verified): IO[Retirement] = unexpected
    }, onTarget = t => new TargetPort(t) {
      override def standing(f: Option[FreezeId]): IO[TargetStanding] = super.standing(f).map {
        case TargetStanding.Complete(c) => TargetStanding.Complete(observe(c))
        case other => other
      }
      override def exporting[A](b: Bounds)(work: ExportView => IO[A]): IO[A] = unexpected
      override def complete(v: Verified, r: Retirement, proof: Option[RootHandoff]): IO[Complete] = unexpected
    }, onRoots = noRoots)

  exercise("matching Complete ignores serving writes with no export, mutation or FS reacquisition", seed(files)) { s =>
    for {
      result <- s.run
      expected <- completed(s, result)
      _ <- s.p.ordinaryWrite
      reopened <- inspectComplete(s, identity)
      done <- reopened.run
      _ <- IO(assertEquals(receipt(done), expected))
      _ <- rejects(reopened.cancel, Refusal.WrongRetirement)
    } yield ()
  }
  exercise("reopened Complete cannot name the Ready or Verified head", seed(files)) { s =>
    for {
      result <- s.run
      c <- completed(s, result)
      _ <- Vector(c.verified.readHead, c.verified.verifiedHead).traverse_ { old =>
        inspectComplete(s, _.copy(head = old)).flatMap(r => rejects(r.run, Refusal.TargetChanged))
      }
      _ <- completed(s, result)
    } yield ()
  }

  exercise("reopened Complete cannot name another handoff or none", seed(files)) { s =>
    for {
      result <- s.run
      c <- completed(s, result)
      _ <- Vector(c.handoff.map(h => h.copy(transition = UUID.randomUUID())), None).traverse_ { h =>
        inspectComplete(s, _.copy(handoff = h)).flatMap(r => rejects(r.run, Refusal.RootAuthority))
      }
      _ <- completed(s, result)
    } yield ()
  }

  /** Records every cleanup request; the replies are scripted. */
  private final class Cleaning(base: StoreRetirement, replies: Vector[IO[Unit]]) extends SourcePort(base) {
    val seen = new java.util.concurrent.atomic.AtomicReference(Vector.empty[TransferTerminal])
    override def finishPreparation(d: TransferTerminal): IO[Unit] = IO(seen.getAndUpdate(_ :+ d).size).flatMap(n =>
      replies.lift(n).getOrElse(IO.unit))
  }
  private def sourceOnly(base: StoreRetirement): StoreRetirement = new SourcePort(base) {
    override def freeze(r: FreezeRequest): IO[Frozen] = unexpected
    override def beginCancel(id: FreezeId): IO[Cancelling] = unexpected
    override def thaw(c: Cancelling, d: Disabled, root: Option[RootReclaim]): IO[SourceStanding] = unexpected
    override def retire(r: Reservation, v: Verified): IO[Retirement] = unexpected
  }
  private def unreachable(base: StoreImport): StoreImport = new TargetPort(base) {
    override def standing(f: Option[FreezeId]): IO[TargetStanding] = interrupted
    override def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = interrupted
    override def disable(c: Cancelling): IO[Disabled] = interrupted
    override def complete(v: Verified, r: Retirement, root: Option[RootHandoff]): IO[Complete] = interrupted
  }
  private val broken = Vector(IO.raiseError[Unit](TransferFailure(Refusal.SourceLayout)),
    IO.raiseError[Unit](new RuntimeException("native detail that no command may see")))

  for (backward <- Vector(false, true)) exercise(
      s"a failed scratch cleanup after ${if (backward) "a cancellation" else "a completion"} returns the known decision; a replay retries it",
      seed(files)) { s =>
    val cleaning = new Cleaning(s.source, broken)
    def attempt(roots: StoreRootTransfer): IO[Result] =
      s.runner(onSource = cleaning, onRoots = roots).flatMap(r => if (backward) r.cancel else r.run)
    for {
      _ <- if (backward) s.prepareFrozen.void else IO.unit
      first <- attempt(s.p.roots)
      // a terminal replay reads committed evidence only: no root, no export
      second <- attempt(noRoots)
      third <- attempt(noRoots)
      seen = cleaning.seen.get()
      _ <- IO {
        val sanitized = Vector(CleanupFailure(Refusal.SourceLayout), CleanupFailure(Refusal.Interrupted))
        val decisions = Vector(first, second).zip(sanitized).map {
          case (Result.CleanupIncomplete(d, failure), expected) => assertEquals(failure, expected); d
          case _ => fail("expected the known decision with its cleanup failure")
        }
        assertEquals(seen.size, 3)
        assertEquals(seen.distinct.size, 1)
        assertEquals(decisions.distinct, seen.distinct)
        (third, seen.head) match {
          case (Result.Finished(c), TransferTerminal.Completed(d)) => assertEquals(c, d)
          case (Result.Cancelled(c), TransferTerminal.Cancelled(d)) => assertEquals(c, d)
          case other => fail(s"unexpected replay answer $other")
        }
      }
      _ <- (s.source.standing, s.standing).mapN { (source, target) =>
        if (backward) { assertEquals(source, s.active); assert(target.isInstanceOf[TargetStanding.Disabled]) }
        else { assert(source.isInstanceOf[SourceStanding.Retired]); assert(target.isInstanceOf[TargetStanding.Complete]) }
      }
    } yield ()
  }

  exercise("no cleanup before the decision is recovered: a stopped completion cleans nothing, its replay cleans once", seed(files)) { s =>
    val cleaning = new Cleaning(s.source, Vector.empty)
    for {
      stopped <- s.runner(onSource = cleaning, onTarget = t => new TargetPort(t) {
        override def complete(v: Verified, r: Retirement, root: Option[RootHandoff]): IO[Complete] = interrupted
      })
      _ <- rejects(stopped.run, Refusal.Interrupted)
      _ <- rejects(s.runner(onSource = cleaning, onTarget = unreachable).flatMap(_.run), Refusal.Interrupted)
      _ <- IO(assertEquals(cleaning.seen.get(), Vector.empty))
      done <- s.runner(onSource = cleaning).flatMap(_.run)
      c <- completed(s, done)
      _ <- IO(assertEquals(cleaning.seen.get(), Vector(TransferTerminal.Completed(c))))
    } yield ()
  }

  exercise("an unreachable target after a stop before Disable commits leaves the source fenced: absence proves no rollback", seed(files)) { s =>
    for {
      _ <- s.prepareFrozen
      stopped <- new Crash(s, Disable, FailurePoint.BeforeCommit).runner
      _ <- rejects(stopped.cancel, Refusal.Interrupted)
      silent <- s.runner(onSource = sourceOnly(s.source), onTarget = unreachable, onRoots = noRoots)
      _ <- rejects(silent.cancel, Refusal.Interrupted)
      _ <- rejects(silent.run, Refusal.Interrupted)
      fenced <- s.source.standing
      _ <- IO(assert(fenced.isInstanceOf[SourceStanding.Cancelling]))
      _ <- rejects(s.p.ordinaryWrite, Refusal.NotReady)
      again <- s.runner()
      done <- again.cancel
      _ <- cancelled(s, done)
    } yield ()
  }

  exercise("an unreachable target after a stop before Complete commits leaves the source retired: forward only", seed(files)) { s =>
    for {
      stopped <- new Crash(s, MutationStep.Complete, FailurePoint.BeforeCommit).runner
      _ <- rejects(stopped.run, Refusal.Interrupted)
      silent <- s.runner(onSource = sourceOnly(s.source), onTarget = unreachable, onRoots = noRoots)
      _ <- rejects(silent.run, Refusal.Interrupted)
      _ <- rejects(silent.cancel, Refusal.Interrupted)
      held <- s.source.standing
      _ <- IO(assert(held.isInstanceOf[SourceStanding.Retired]))
      again <- s.runner()
      _ <- rejects(again.cancel, Refusal.WrongRetirement)
      done <- again.run
      _ <- completed(s, done)
    } yield ()
  }

  exercise("target with occupied runtime refuses before source freeze") { s =>
    s.p.foreign *> rejects(s.run, Refusal.TargetOccupied) *>
      (s.source.standing, s.standing).mapN { (a, t) => assertEquals(a, s.active); assertEquals(t, TargetStanding.Occupied) }
  }
  exercise("wrong archive, successor instance, backend or database refuses before source freeze") { s =>
    val t = s.request.successor
    val wrong = Vector(t.copy(instance = id(401)), t.copy(database = "other"), t.copy(backend = Backend.ClickHouse))
    for {
      r <- s.runner(from = id(405))
      _ <- rejects(r.run, Refusal.SourceChanged)
      _ <- wrong.traverse_(to => s.runner(wanted = s.request.copy(successor = to)).flatMap(r => rejects(r.run, Refusal.WrongReservation)))
      a <- s.source.standing
      b <- s.standing
      _ <- IO { assertEquals(a, s.active); assert(b.isInstanceOf[TargetStanding.Empty]) }
    } yield ()
  }
  exercise("a filesystem root naming another archive is refused before freezing", seed(files)) { s =>
    val wrong = s.request.copy(placement = Placement.Files(fileRoot.copy(archive = id(407))))
    for {
      r <- s.runner(wanted = wrong, onRoots = noRoots)
      _ <- rejects(r.run, Refusal.RootAuthority)
      a <- s.source.standing
      b <- s.standing
      _ <- IO { assertEquals(a, s.active); assert(b.isInstanceOf[TargetStanding.Empty]) }
    } yield ()
  }
  exercise("a different persisted freeze cannot be cancelled or resumed", seed(files)) { s =>
    for {
      f <- s.prepareFrozen
      wrong <- s.runner(wanted = s.request.copy(id = FreezeId(id(406))), onRoots = noRoots)
      _ <- rejects(wrong.run, Refusal.WrongReservation)
      _ <- rejects(wrong.cancel, Refusal.WrongReservation)
      a <- s.source.standing
      b <- s.standing
      _ <- IO { assertEquals(a, SourceStanding.Frozen(f)); assert(b.isInstanceOf[TargetStanding.Empty]) }
    } yield ()
  }
  exercise("foreign data arriving between preflight and native reserve exclusion is not overwritten") { s =>
    for {
      r <- s.runner(onTarget = t => new TargetPort(t) {
        override def reserve(a: Admission): IO[TargetStanding] = s.p.foreign *> super.reserve(a)
      })
      _ <- rejects(r.run, Refusal.TargetOccupied)
      _ <- frozen(s)
      b <- s.standing
      _ <- IO(assertEquals(b, TargetStanding.Occupied))
    } yield ()
  }
  exercise("cancel wins after admission; a delayed reserve cannot reopen the durably disabled UUID") { s =>
    for {
      r <- s.runner(onTarget = t => new TargetPort(t) {
        override def reserve(a: Admission): IO[TargetStanding] = s.cancel.flatMap(cancelled(s, _)) *> super.reserve(a)
      })
      _ <- rejects(r.run, Refusal.Disabled)
      state <- s.cancel
      _ <- cancelled(s, state)
      _ <- s.run.flatMap(cancelled(s, _))
    } yield ()
  }
  exercise("cancel can beat Verified, but an unreachable disable leaves the source in Cancelling") { s =>
    val crash = new Crash(s, Verify, FailurePoint.LostReply)
    for {
      broken <- crash.runner
      _ <- rejects(broken.run, Refusal.Interrupted)
      r <- s.runner(onTarget = t => new TargetPort(t) {
        override def disable(c: Cancelling): IO[Disabled] = IO.raiseError(new IllegalStateException("private native host"))
      })
      _ <- r.cancel.attempt.map {
        case Left(e: TransferFailure) =>
          assertEquals(e.code, Refusal.Interrupted)
          assert(!e.toString.contains("private native host")); assertEquals(Option(e.getCause), None)
        case other => fail(s"expected sanitized interruption, got ${other.isLeft}")
      }
      a <- s.source.standing
      b <- s.standing
      _ <- IO { assert(a.isInstanceOf[SourceStanding.Cancelling]); assert(b.isInstanceOf[TargetStanding.Verified]) }
      _ <- rejects(s.run, Refusal.Disabled)
      done <- s.cancel
      _ <- cancelled(s, done)
    } yield ()
  }

  exercise("source and target can repage after losing a Copy reply without replaying the old digest") { s =>
    val crash = new Crash(s, Copy, FailurePoint.LostReply)
    for {
      r <- crash.runner
      _ <- rejects(r.run, Refusal.Interrupted)
      _ <- committedBeforeCrash(s, crash, durable = true)
      next <- s.runner(limits = Bounds(1, bounds.bytes))
      done <- next.run
      _ <- completed(s, done)
    } yield ()
  }
  for (maintenance <- Vector(false, true); live <- Vector(false, true)) {
    val step = if (maintenance) Validate else Copy
    exercise(s"$step refuses a missing ${if (live) "fresh" else "predecessor"} durable entry") { s =>
      val crash = new Crash(s, step, FailurePoint.LostReply)
      def missing(t: StoreImport): StoreImport = new TargetPort(t) {
        override def committed(r: Reservation, seq: Sequence): IO[Option[JournalEntry]] = super.committed(r, seq).map(_.filterNot { e =>
          if (maintenance) e.expected.phase == Phase.Link(None) else e.expected == Progress.Initial
        })
      }
      for {
        r <- if (live) s.runner(onTarget = missing) else crash.runner
        _ <- rejects(r.run, if (live) Refusal.JournalGap else Refusal.Interrupted)
        _ <- if (live) IO.unit else s.runner(onTarget = missing).flatMap(reopened => rejects(reopened.run, Refusal.JournalGap))
        _ <- frozen(s)
        _ <- rejects(s.p.ordinaryWrite, Refusal.NotReady)
        done <- s.run
        _ <- completed(s, done)
      } yield ()
    }
  }
  exercise("Copy refuses a matching reply and journal whose digest is not that of the supplied page") { s =>
    def forge(e: JournalEntry): JournalEntry = e.copy(digest = hash)
    for {
      r <- s.runner(onTarget = t => new TargetPort(t) {
        override def commit(u: ImportUnit): IO[JournalEntry] = super.commit(u).map(forge)
        override def committed(r: Reservation, seq: Sequence): IO[Option[JournalEntry]] = super.committed(r, seq).map(_.map(forge))
      })
      _ <- rejects(r.run, Refusal.JournalDivergence)
      _ <- frozen(s)
      _ <- rejects(s.p.ordinaryWrite, Refusal.NotReady)
    } yield ()
  }
  exercise("maintenance refuses a plausible progress reply with no committed work") { s =>
    for {
      r <- s.runner(onTarget = t => new TargetPort(t) {
        override def fill(r: Reservation, p: Progress, b: Bounds): IO[JournalEntry] = IO.pure(
          JournalEntry(r, p, Progress.maintained(p, None), hash,
            CommitEvidence.Mongo(NativeHead(r.target, 9L, utf8("fake")), NativeCost.Mongo(1, 1, 1))))
      })
      _ <- rejects(r.run, Refusal.JournalGap)
      _ <- frozen(s)
      b <- s.standing
      linked <- s.p.linkedRecords
      _ <- IO {
        assertEquals(linked, 0)
        b match {
          case TargetStanding.Reserved(_, p) => assertEquals(p.phase, Phase.Link(None))
          case _ => fail("uncommitted progress moved the standing")
        }
      }
    } yield ()
  }
  exercise("maintenance cannot skip ahead by reporting contradictory durable progress on reopening") { s =>
    val crash = new Crash(s, Validate, FailurePoint.LostReply)
    for {
      r <- crash.runner
      _ <- rejects(r.run, Refusal.Interrupted)
      restarted <- s.runner(onTarget = t => new TargetPort(t) {
        override def committed(r: Reservation, seq: Sequence): IO[Option[JournalEntry]] = super.committed(r, seq).map(_.map { e =>
          e.copy(next = e.next.copy(phase = Phase.Ready))
        })
      })
      _ <- rejects(restarted.run, Refusal.JournalDivergence)
      _ <- frozen(s)
      linked <- s.p.linkedRecords
      _ <- IO(assertEquals(linked, 0))
    } yield ()
  }

  exercise("a locally valid Ready predecessor must start where the prior committed entry ended") { s =>
    for {
      r <- new Crash(s, Verify, FailurePoint.BeforeCommit).runner
      _ <- rejects(r.run, Refusal.Interrupted)
      _ <- heldReady(s)
      reopened <- s.runner(onTarget = t => new TargetPort(t) {
        override def committed(r: Reservation, seq: Sequence): IO[Option[JournalEntry]] = super.committed(r, seq).map(_.map { e =>
          if (e.next.phase == Phase.Ready) e.copy(expected = e.expected.copy(phase = Phase.Fill(Some(utf8("wrong-position")))))
          else e
        })
      })
      _ <- rejects(reopened.run, Refusal.JournalDivergence)
      _ <- heldReady(s)
    } yield ()
  }

  private def breakScan(base: ExportView): ExportView = new View(base) {
    override def page(k: Kind, after: Option[Cursor]): IO[Page] = if (k == Kind.Job) interrupted else super.page(k, after)
  }
  exercise("a refused export aborts both the source callback and the enclosing root lease", seed(files)) { s =>
    for {
      failures <- cats.effect.Ref.of[IO, Vector[Refusal]](Vector.empty)
      record = (e: Throwable) => e match {
        case failure: TransferFailure => failures.update(_ :+ failure.code)
        case _ => IO.unit
      }
      source = new SourcePort(s.source) {
        override def exporting[A](b: Bounds)(work: ExportView => IO[A]): IO[A] = super.exporting(b) { view =>
          work(new View(view) {
            override def witness: ExportWitness = view.witness match {
              case ExportWitness.Source(f) => ExportWitness.Source(f.copy(header = f.header.copy(archive = UUID.randomUUID())))
              case other => other
            }
          }).onError { case e => record(e) }
        }
      }
      roots = new StoreRootTransfer {
        def exclusively[A](r: FreezeRequest)(work: RootTransferView => IO[A]): IO[A] =
          s.p.roots.exclusively(r)(v => work(v).onError { case e => record(e) })
      }
      runner <- s.runner(onSource = source, onRoots = roots)
      _ <- rejects(runner.run, Refusal.SourceChanged)
      _ <- failures.get.map(seen => assertEquals(seen, Vector(Refusal.SourceChanged, Refusal.SourceChanged)))
      _ <- frozen(s)
      _ <- s.standing.map(t => assert(t.isInstanceOf[TargetStanding.Empty]))
      _ <- s.run.flatMap(completed(s, _))
    } yield ()
  }

  exercise("a partial source scan is discarded before reservation") { s =>
    for {
      r <- s.runner(onSource = new SourcePort(s.source) {
        override def exporting[A](b: Bounds)(work: ExportView => IO[A]): IO[A] = super.exporting(b)(v => work(breakScan(v)))
      })
      _ <- rejects(r.run, Refusal.Interrupted)
      _ <- frozen(s)
      target <- s.standing
      _ <- IO(assert(target.isInstanceOf[TargetStanding.Empty]))
      done <- s.run
      _ <- completed(s, done)
    } yield ()
  }
  exercise("an interrupted target scan stays ready and starts a fresh all-kind readback") { s =>
    for {
      r <- s.runner(onTarget = t => new TargetPort(t) {
        override def exporting[A](b: Bounds)(work: ExportView => IO[A]): IO[A] = super.exporting(b)(v => work(breakScan(v)))
      })
      _ <- rejects(r.run, Refusal.Interrupted)
      _ <- heldReady(s)
      done <- s.run
      _ <- completed(s, done)
    } yield ()
  }
  exercise("head movement during readback or before Verified CAS cannot retire the source") { s =>
    for {
      during <- s.runner(onTarget = t => new TargetPort(t) {
        override def exporting[A](b: Bounds)(work: ExportView => IO[A]): IO[A] = super.exporting(b)(v => work(new View(v) {
          override def page(k: Kind, after: Option[Cursor]): IO[Page] = super.page(k, after).flatTap(_ =>
            if (k == Kind.Job) s.p.mutate(Mutation.MoveHead) else IO.unit)
        }))
      })
      _ <- rejects(during.run, Refusal.TargetChanged)
      _ <- heldReady(s)
      before <- s.runner(onTarget = t => new TargetPort(t) {
        override def verifyAt(r: Reservation, w: ReadbackWitness): IO[Verified] = s.p.mutate(Mutation.MoveHead) *> super.verifyAt(r, w)
      })
      _ <- rejects(before.run, Refusal.TargetChanged)
      _ <- heldReady(s)
      done <- s.run // A fresh readback at the new head is independent of the last Ready journal head.
      _ <- completed(s, done)
    } yield ()
  }
  for (stage <- Vector(Verify, Retire)) exercise(s"moved post-Verified head on reopen after $stage refuses cutover") { s =>
    for {
      r <- new Crash(s, stage, FailurePoint.LostReply).runner
      _ <- rejects(r.run, Refusal.Interrupted)
      _ <- s.p.mutate(Mutation.MoveHead)
      before <- s.source.standing
      _ <- rejects(s.run, Refusal.TargetChanged)
      after <- s.source.standing
      t <- s.standing
      _ <- IO { assertEquals(after, before); assert(t.isInstanceOf[TargetStanding.Verified]) }
      _ <- rejects(s.p.ordinaryWrite, Refusal.NotReady)
    } yield ()
  }
  exercise("head movement exposed inside a reopened Verified probe refuses retirement") { s =>
    for {
      r <- new Crash(s, Verify, FailurePoint.LostReply).runner
      _ <- rejects(r.run, Refusal.Interrupted)
      reopened <- s.runner(onTarget = t => new TargetPort(t) {
        override def exporting[A](b: Bounds)(work: ExportView => IO[A]): IO[A] = super.exporting(b)(v => work(new View(v) {
          private var exposed = v.witness
          override def witness: ExportWitness = exposed
          override def requireUnchanged: IO[Unit] = super.requireUnchanged *> s.p.mutate(Mutation.MoveHead) *>
            t.exporting(b)(latest => IO { exposed = latest.witness })
        }))
      })
      _ <- rejects(reopened.run, Refusal.TargetChanged)
      _ <- frozen(s)
      _ <- rejects(s.p.ordinaryWrite, Refusal.NotReady)
    } yield ()
  }
  exercise("same-run head movement after the Verified commit refuses retirement") { s =>
    for {
      r <- s.runner(onTarget = t => new TargetPort(t) {
        override def verifyAt(r: Reservation, w: ReadbackWitness): IO[Verified] =
          super.verifyAt(r, w).flatTap(_ => s.p.mutate(Mutation.MoveHead))
      })
      _ <- rejects(r.run, Refusal.TargetChanged)
      _ <- frozen(s)
      b <- s.standing
      _ <- IO(assert(b.isInstanceOf[TargetStanding.Verified]))
      _ <- rejects(s.p.ordinaryWrite, Refusal.NotReady)
    } yield ()
  }
  exercise("movement immediately before Complete CAS leaves retirement forward-only") { s =>
    for {
      runner <- s.runner(onTarget = t => new TargetPort(t) {
        override def complete(v: Verified, r: Retirement, proof: Option[RootHandoff]): IO[Complete] =
          s.p.mutate(Mutation.MoveHead) *> super.complete(v, r, proof)
      })
      _ <- rejects(runner.run, Refusal.TargetChanged)
      a <- s.source.standing
      t <- s.standing
      _ <- IO { assert(a.isInstanceOf[SourceStanding.Retired]); assert(t.isInstanceOf[TargetStanding.Verified]) }
      _ <- rejects(runner.cancel, Refusal.WrongRetirement)
      _ <- rejects(s.p.ordinaryWrite, Refusal.NotReady)
    } yield ()
  }
  exercise("a Verified claim returned without a persisted standing cannot authorize retirement") { s =>
    for {
      runner <- s.runner(onTarget = t => new TargetPort(t) {
        override def verifyAt(r: Reservation, w: ReadbackWitness): IO[Verified] = IO.pure(
          Verified(r, w.readHead, w.readHead.copy(generation = w.readHead.generation + 1)))
      })
      _ <- rejects(runner.run, Refusal.TargetChanged)
      _ <- heldReady(s)
    } yield ()
  }

  exercise("a claimed reservation returned without a persisted standing cannot authorize Copy") { s =>
    for {
      r <- s.runner(onTarget = t => new TargetPort(t) {
        override def reserve(a: Admission): IO[TargetStanding] = IO.pure(TargetStanding.Reserved(a.reservation, Progress.Initial))
        override def commit(u: ImportUnit): IO[JournalEntry] = unexpected
      })
      _ <- rejects(r.run, Refusal.JournalDivergence)
      _ <- frozen(s)
      b <- s.standing
      _ <- IO(assert(b.isInstanceOf[TargetStanding.Empty]))
    } yield ()
  }
  exercise("a claimed retirement returned without a persisted standing cannot authorize Complete") { s =>
    for {
      r <- s.runner(onSource = new SourcePort(s.source) {
        override def retire(r: Reservation, v: Verified): IO[Retirement] = IO.pure(Retirement(r, v, id(900)))
      })
      _ <- rejects(r.run, Refusal.SourceChanged)
      _ <- frozen(s)
      b <- s.standing
      _ <- IO(assert(b.isInstanceOf[TargetStanding.Verified]))
      _ <- rejects(s.p.ordinaryWrite, Refusal.NotReady)
    } yield ()
  }
  exercise("a handoff naming a different root cannot complete the target", seed(files)) { s =>
    for {
      r <- s.runner(onRoots = wrapRoots(s.p.roots)(base => new RootView(base) {
        override def handoff(r: Retirement): IO[RootHandoff] = IO.pure(RootHandoff(root.copy(inode = root.inode + 1), r, id(902)))
      }))
      _ <- rejects(r.run, Refusal.RootAuthority)
      a <- s.source.standing
      b <- s.standing
      _ <- IO { assert(a.isInstanceOf[SourceStanding.Retired]); assert(b.isInstanceOf[TargetStanding.Verified]) }
      _ <- rejects(s.p.ordinaryWrite, Refusal.NotReady)
      done <- s.run
      _ <- completed(s, done)
    } yield ()
  }
  exercise("a reclaim naming a different disable cannot thaw the source", seed(files)) { s =>
    for {
      _ <- s.prepareFrozen
      r <- s.runner(onRoots = wrapRoots(s.p.roots)(base => new RootView(base) {
        override def reclaim(c: Cancelling, d: Disabled): IO[RootReclaim] = IO.pure(RootReclaim(root, c, d.copy(transition = id(904)), id(903)))
      }))
      _ <- rejects(r.cancel, Refusal.RootAuthority)
      a <- s.source.standing
      b <- s.standing
      _ <- IO { assert(a.isInstanceOf[SourceStanding.Cancelling]); assert(b.isInstanceOf[TargetStanding.Disabled]) }
      done <- s.cancel
      _ <- cancelled(s, done)
    } yield ()
  }
  for ((mutation, code) <- Vector(Mutation.RemovePiece -> Refusal.InvalidDensity,
      Mutation.ExtraPosting -> Refusal.InvalidPosting, Mutation.RemoveAdmission -> Refusal.ManifestMismatch,
      Mutation.SetEligibility -> Refusal.ManifestMismatch, Mutation.ChangeLegacyRank -> Refusal.ManifestMismatch))
    exercise(s"$mutation cannot authorize cutover") { s =>
    for {
      r <- new Crash(s, Verify, FailurePoint.BeforeCommit).runner
      _ <- rejects(r.run, Refusal.Interrupted)
      _ <- s.p.mutate(mutation)
      _ <- rejects(s.run, code)
      _ <- heldReady(s)
    } yield ()
  }

  exercise("target independently rereads a damaged filesystem extent after source sealing", seed(files)) { s =>
    val report: Notice => IO[Unit] = {
      case Notice.At(Step.Readback) => s.p.mutate(Mutation.DamageObject)
      case _ => IO.unit
    }
    for {
      r <- s.runner(report = report)
      _ <- rejects(r.run, Refusal.InvalidBytes)
      _ <- heldReady(s)
    } yield ()
  }

  private def indexPieces(v: ExportView, after: Option[Cursor]): IO[Vector[Record.IndexPiece]] =
    v.page(Kind.IndexPiece, after).flatMap { page =>
      val own = page.records.collect { case row: Record.IndexPiece => row }
      page.next.fold(IO.pure(own))(c => indexPieces(v, Some(c)).map(own ++ _))
    }
  /** The fake owns one native posting's words. Its product export and its test-only query observe the same words. */
  private final class PostingTarget(base: StoreImport, p: Pair) extends TargetPort(base) {
    private var nativeWords = counted(chronicle.SessionProjection.pieceChunk(nativeChunk(id(40), session)).segments)
    private def owns(row: Record.IndexPiece): Boolean = row.installation == installation && row.slot == 0

    def search(scope: String, query: String): IO[Vector[String]] = super.exporting(bounds) { v =>
      val queryWords = counted(Vector(query)).map(_.word)
      indexPieces(v, None).map(_.collect {
        case r if owns(r) && r.postings.owner == scope && queryWords.nonEmpty &&
            queryWords.forall(q => nativeWords.exists(_.word == q)) => r.id
      })
    }
    def substitute(query: String, replacement: String): IO[Unit] = p.mutate(Mutation.MoveHead) *> IO {
      val old = counted(Vector(query)).head.word
      val next = counted(Vector(replacement)).head.word
      nativeWords = nativeWords.map(w => if (w.word == old) w.copy(word = next) else w)
    }
    override def exporting[A](b: Bounds)(work: ExportView => IO[A]): IO[A] = super.exporting(b)(v => work(new View(v) {
      override def page(k: Kind, after: Option[Cursor]): IO[Page] = super.page(k, after).map { pg =>
        pg.copy(records = pg.records.map {
          case r: Record.IndexPiece if owns(r) =>
            val actual = r.postings
            r.copy(postings = PostingEvidence.fromWords(actual.owner, actual.session, actual.origin, actual.chunk, nativeWords))
          case r => r
        })
      }
    }))
  }

  exercise("same-count native posting substitution fails readback despite an unaffected scoped lexical hit") { s =>
    for {
      t <- s.target.map(new PostingTarget(_, s.p))
      r <- s.runner(onTarget = _ => new TargetPort(t) {
        override def verifyAt(r: Reservation, w: ReadbackWitness): IO[Verified] = interrupted
      })
      _ <- rejects(r.run, Refusal.Interrupted) // The fake export agreed with the independent seal before mutation.
      before <- t.exporting(bounds)(indexPieces(_, None))
      goodBefore <- t.search(owner, "quartz")
      changedBefore <- t.search(owner, "zebra")
      denied <- t.search("reserved", "quartz")
      _ <- t.substitute("zebra", "different")
      after <- t.exporting(bounds)(indexPieces(_, None))
      goodAfter <- t.search(owner, "quartz")
      changedAfter <- t.search(owner, "zebra")
      changes = before.zip(after).filter((a, b) => a != b)
      _ <- IO {
        assertEquals(goodBefore, Vector(id(40).toString))
        assertEquals(goodAfter, goodBefore)
        assertEquals(changedBefore, goodBefore)
        assertEquals(changedAfter, Vector.empty)
        assertEquals(denied, Vector.empty)
        assertEquals(changes.size, 1)
        val (a, b) = changes.head
        assertEquals(a.postings.terms, b.postings.terms)
        assertEquals(a.postings.occurrences, b.postings.occurrences)
      }
      reopened <- s.runner(onTarget = _ => t)
      _ <- rejects(reopened.run, Refusal.ManifestMismatch)
      _ <- heldReady(s)
    } yield ()
  }
  exercise("an explicit stop between durable units leaves resumable progress and reports no identifiers") { s =>
    var notices = Vector.empty[Notice]
    var stopping = false
    val report: Notice => IO[Unit] = n => IO {
      notices :+= n
      if (n == Notice.At(Step.Copy(Kind.Group))) stopping = true
    }
    for {
      r <- s.runner(report = report, stop = IO(stopping))
      _ <- rejects(r.run, Refusal.Interrupted)
      _ <- frozen(s)
      _ <- IO {
        val rendered = notices.mkString("\n")
        Vector(s.request.id.value.toString, s.p.targetId.instance.toString, s.p.targetId.database, owner,
          "retained-credential", hash.hex).foreach(secret => assert(!rendered.contains(secret)))
        assert(notices.exists { case Notice.Sealed(n, b) => n > 0 && b > 0; case _ => false })
      }
      done <- s.run
      _ <- completed(s, done)
    } yield ()
  }
  exercise("ClickHouse evidence can complete a store transfer", seed(), Options(backend = Backend.ClickHouse)) { s =>
    s.run.flatMap(completed(s, _)).void
  }
}
