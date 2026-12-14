package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.{ArchiveDeclaration, Claim, OwnerUnit, PiecesCollection, PiecesFill, StorageFailure, StorageFailureClass, UploadHooks, WorkerLog}
import chronicle.PiecesPreparationJournal.{Key, Origin, claimed}
import chronicle.api.{MutationReceipt, Result}
import io.circe.Json
import java.util.UUID
import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.clickhouse.{ClickHouseEngine, Engines, Fault, FaultProxy, Row, Sent, Wire as NativeWire, WireAnswer, WireRequest, WriteView}
import scala.concurrent.duration.*
import java.time.Clock

final class ClickHousePiecesSweepNoticesTest extends munit.FunSuite with ShortUnitsClocked {
  import ClickHousePiecesFillFixtures.{Owner, World}

  // Ruling G: the in-flight prune case's short duration is a measured value, three times the largest honest unit that
  // ran under it, rounded up to a whole second. Measured 14 December 2026, 10:47-11:40 UTC, ten runs (.local/ch-repeat-measure, UnitClock): largest 353 ms of 5 honest units at load 54.3 (host load 10.9 to 54.3); 3 x 0.353 s rounded up is 2 s, the floor.
  private val short = Engines.Units.copy(duration = 2.seconds)
  protected def shortUnits: FiniteDuration = short.duration
  private def check(name: String)(work: ClickHouseFixture => Unit): Unit = test(name) {
    def load: String = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    val start = load
    try ClickHouseFixture(work) finally println(s"pieces sweep notices: $name (load $start to $load)")
  }

  check("legacy replacement prunes the filled receipt, not its still-named pin") { f =>
    val engine = f.engine()
    val w = new World(f, engine, new UnitGate)
    val first = w.request(1, None, 0, "first")
    val a = w.claim(first)
    assert(w.storage.publishProblems(a, new SyntheticRows(a, 1, 1, w.config.embedding.dimensions)))
    val old = w.key(a.sessionId)
    assertEquals(w.fill(old), PiecesFill.Outcome.Installed)
    val installed = w.seen(old)
    assert(installed.history.exists(_.receipt.nonEmpty))
    val joined = ClickHouseStorage.withHeadWrites(engine, w.config, w.catalog, global, f.limits, UnitSeam.none, None, () => ())
    joined.start(chronicle.ArchiveDeclaration.of(w.config, w.catalog), _ => ())
    val upkeep = new ClickHousePiecesUpkeep(joined, joined.searchUnits.get,
      ClickHousePiecesUpkeep.Settings(ClickHouseSweepFixture.silent, Clock.systemUTC(), 1))

    w.storage.ingest(Owner, w.request(2, Some(first.source), a.revision, "second"))
    upkeep.run.unsafeRunSync()
    assertEquals(w.seen(old), installed)

    val b = w.storage.claim(w.catalog.knownProfiles, chronicle.ClaimScope.Owner(Owner), 300).get
    assert(w.storage.publishProblems(b, new SyntheticRows(b, 1, 1, w.config.embedding.dimensions)))
    val replacement = w.key(a.sessionId)
    assertNotEquals(replacement, old)
    upkeep.run.unsafeRunSync()
    val after = w.seen(old)
    assertEquals(after.pointer, Some(replacement.candidate))
    assertEquals(after.point, installed.point)
    assertEquals(after.history, Vector.empty)
  }

  private def work(w: World, claim: Claim): SyntheticRows = new SyntheticRows(claim, 1, 1, w.config.embedding.dimensions)

  private def joinedOn(w: World, engine: ClickHouseEngine, seam: UnitSeam, limits: StorageLimits): ClickHouseStorage =
    ClickHouseStorage.withHeadWrites(engine, w.config, w.catalog, global, limits, seam, None, () => ())

  private def upkeep(joined: ClickHouseStorage): Unit =
    new ClickHousePiecesUpkeep(joined, joined.searchUnits.get,
      ClickHousePiecesUpkeep.Settings(ClickHouseSweepFixture.silent, Clock.systemUTC(), 1)).run.unsafeRunSync()

  private def noticeRow(store: ClickHouseStorage, of: ClickHousePiecesSweepNotices.Subject): Option[Row] =
    store.reading(_.get(ClickHousePiecesJournalRows.seek.name, of.key))

  private def block(sent: Vector[WireRequest]): Sent.Commit = {
    val blocks = sent.filter(ClickHouseFixture.named(_) == "block").map(Sent.of).collect { case c: Sent.Commit => c }
    assertEquals(blocks.size, 1)
    blocks.head
  }

  check("only the winning replacement adds a notice; the plain and filled switches have the same legacy cost") { f =>
    val (engine, wire) = f.recorded()
    val w = new World(f, engine, new UnitGate)
    val stopped = new IllegalStateException("fixture rolls back the accepted switch")
    final class Capture extends UnitSeam {
      var rollback = false
      var from = 0
      var sent = Vector.empty[WireRequest]
      def unit[A](name: String, work: WriteView => A): WriteView => A = {
        if (name == Units.PublishSwitch) from = wire.requests.size
        view => {
          val result = work(view)
          if (name == Units.PublishSwitch && rollback) throw stopped
          result
        }
      }
      def left(name: String): Unit = if (name == Units.PublishSwitch) sent = wire.requests.drop(from).toVector
    }
    val seam = new Capture
    val storage = f.storage(engine, w.config, f.limits, seam)
    storage.start(ArchiveDeclaration.of(w.config, w.catalog), _ => ())
    def replace(fill: Boolean): (Vector[String], Vector[(String, Json)]) = {
      val first = w.request(1, None, 0, "first")
      val a = w.claim(first)
      assert(w.storage.publishProblems(a, work(w, a)))
      val old = w.key(a.sessionId)
      if (fill) assertEquals(w.fill(old), PiecesFill.Outcome.Installed)
      val before = w.seen(old)
      val b = w.claim(w.request(2, Some(first.source), a.revision, "second"))
      val notice = ClickHousePiecesSweepNotices.Subject.Candidate(old)
      seam.rollback = true
      try assert(intercept[IllegalStateException](storage.publishProblems(b, work(w, b))) eq stopped)
      finally seam.rollback = false
      assertEquals(w.seen(old), before)
      assertEquals(noticeRow(storage, notice), None)
      assert(storage.publishProblems(b, work(w, b)))
      val rows = block(seam.sent).rows.map { row =>
        val cursor = row.hcursor
        cursor.get[String]("kind").toOption.get -> cursor.downField("deleted").focus.get
      }
      assertEquals(noticeRow(storage, notice).size, if (fill) 1 else 0)
      (seam.sent.map(ClickHouseFixture.named), rows)
    }
    val (plain, plainRows) = replace(false)
    val (filled, filledRows) = replace(true)
    val (notices, rest) = filledRows.partition(_._1 == ClickHousePiecesJournalRows.seek.name)
    assertEquals(notices.size, 1)
    assertEquals(filled, plain)
    assertEquals(rest.groupMapReduce(identity)(_ => 1)(_ + _), plainRows.groupMapReduce(identity)(_ => 1)(_ + _))
  }

  check("a nested receipt rollback writes no purge notice; a permanent tombstone prunes the old life only once") { f =>
    val engine = f.engine()
    val w = new World(f, engine, new UnitGate)
    val (old, _) = w.root(1)
    assertEquals(w.fill(old), PiecesFill.Outcome.Installed)
    val installed = w.seen(old)
    val subject = ClickHousePiecesSweepNotices.Subject.Source(old.session)
    val request = UUID.randomUUID()
    val receipt = Result.Mutation(MutationReceipt(request, "Purge", Some(old.session)))
    val refusal = chronicle.DomainError("conflict", "fixture refused")
    def execute(unit: OwnerUnit) = unit.receipted(request, "purge", None) { assert(unit.purge(old.session)); receipt }
    w.storage.mutations.mutate(Owner) { unit =>
      assert(unit.attempt[Boolean] { execute(unit); throw refusal } { case e if e eq refusal => true })
    }
    assertEquals(noticeRow(w.storage, subject), None)
    assertEquals(w.seen(old), installed)
    assertEquals(w.storage.mutations.mutate(Owner)(execute).replayed, false)
    assert(noticeRow(w.storage, subject).nonEmpty)
    // Legacy erasure may have already finished. Only the permanent tombstone is authority for the notice.
    w.storage.writing(_.delete(ChronicleKinds.PurgeQ.name, ChronicleKinds.PurgeQ.key(old.session)))
    val joined = joinedOn(w, engine, UnitSeam.none, f.limits)
    w.units.write { (_, pieces, _) =>
      pieces.createIncarnation(old.session.toString, pieces.incarnation(old.session.toString))(true)
    }
    val point = w.seen(old).point
    val sweep = new ClickHousePiecesSweep(joined, joined.searchUnits.get, 1, ClickHouseSweepFixture.silent)
    sweep.pass()
    assertEquals(noticeRow(w.storage, subject), None)
    assertEquals(w.seen(old).history, Vector.empty)
    assertEquals(w.seen(old).point, point)
    assertEquals(w.storage.mutations.mutate(Owner)(execute).replayed, true)
    assert(w.storage.mutations.mutate(Owner)(_.purge(old.session)))
    assertEquals(noticeRow(w.storage, subject), None)
    assertEquals(w.seen(old).point, point)
  }

  check("late fill retirement reopens a drained notice and survives a budget-one restart") { f =>
    val engine = f.engine()
    val w = new World(f, engine, new UnitGate)
    val first = w.request(1, None, 0, "first")
    val a = w.claim(first)
    assert(w.storage.publishProblems(a, work(w, a)))
    val old = w.key(a.sessionId)
    assertEquals(w.fill(old), PiecesFill.Outcome.Installed)
    val b = w.claim(w.request(2, Some(first.source), a.revision, "next"))
    assert(w.storage.publishProblems(b, work(w, b)))
    val notice = ClickHousePiecesSweepNotices.Subject.Candidate(old)
    val seam = new UnitGate
    val joined = joinedOn(w, engine, seam, f.limits)
    def make() = new ClickHousePiecesSweep(joined, joined.searchUnits.get, 1, ClickHouseSweepFixture.silent)
    val sweep = make()
    sweep.pass()
    assertEquals(w.seen(old).history, Vector.empty)
    assertEquals(noticeRow(w.storage, notice), None)
    val pin = w.seen(old).point
    val late = ClickHouseSweepFixture.pendingFill(old, 1)
    ClickHouseSweepFixture.seed(joined, late)
    // The receipt turn comes before the open turn: the pass retires the late attempt and leaves the reopened notice for the next pass.
    sweep.pass()
    assertEquals(w.seen(old).history, Vector(late.retired(false)))
    assert(noticeRow(w.storage, notice).nonEmpty)
    make().pass()
    assertEquals(w.seen(old).history, Vector.empty)
    assertEquals(w.seen(old).point, pin)
  }

  check("pruning a detached returning claim preserves its latest ordinal") { f =>
    val engine = f.engine()
    val gate = new UnitGate
    val w = new World(f, engine, gate)
    val first = w.request(1, None, 0, "first")
    val a = w.claim(first)
    assert(w.storage.publishProblems(a, work(w, a)))
    val old = w.key(a.sessionId)
    assertEquals(w.fill(old), PiecesFill.Outcome.Installed)
    val switch = w.claim(w.request(2, Some(first.source), a.revision, "next"))
    assert(w.storage.publishProblems(switch, work(w, switch)))
    val predecessor = w.key(switch.sessionId)
    val returning = w.claim(w.request(3, Some(first.source), switch.revision, "returning"))
    val stagedKey = SGenRow.key(returning.jobId, returning.runId)
    def staging = w.storage.reading(v => SGenRow.value(v.get(ChronicleKinds.SGen.name, stagedKey).get))
    val refused = chronicle.DomainError("conflict", "fixture parks staging")
    gate.before = name => if (name == Units.PublishSwitch) throw refused
    try assertEquals(intercept[chronicle.DomainError](w.storage.publishProblems(returning, work(w, returning))).code, refused.code)
    finally gate.before = _ => ()
    val staged = staging
    val key = Key(old.session, staged.generation)
    val joined = joinedOn(w, engine, UnitSeam.none, f.limits)
    def make() = new ClickHousePiecesSweep(joined, joined.searchUnits.get, 1, ClickHouseSweepFixture.silent)
    val anchor = ClickHouseSweepFixture.sealedAttempt(joined, key, 1,
      i => claimed(returning, ClickHousePiecesSwitch.basis(Some(predecessor.candidate), staged), 1, Some(i)), None)
    val token = anchor.stage.get
    // Park the same generation for a later attempt, with a retired but still named replacement.
    w.units.writeJoined { (view, _, pieces, _) =>
      pieces.abandonStage(token)
      new ClickHousePiecesSweepJournal.Writing(view).settle(anchor, last = true, anchor = true)
    }
    w.units.write((_, pieces, _) => pieces.purgeManifest(key.session.toString, token.incarnation))
    val state = w.seen(key).point
    make().pass()
    assertEquals(w.seen(key).history, Vector(anchor.retired(false)))
    assertEquals(w.seen(key).point, state)
    val basis = ClickHousePiecesSwitch.basis(w.seen(key).pointer, staging)
    val next = ClickHouseSweepFixture.sealedAttempt(joined, key, 2, i => claimed(returning, basis, 1, Some(i)), None)
    assert(next.number > anchor.number && next.request != anchor.request)
  }

  check("a prune that fits as a whole refuses one version short without losing either collector turn") { f =>
    final class Meter(inner: NativeWire) extends NativeWire {
      var entries = Vector.empty[(WireRequest, WireAnswer)]
      def send(req: WireRequest): WireAnswer = {
        val answer = inner.send(req)
        synchronized { entries :+= (req -> answer) }
        answer
      }
    }
    val meter = new Meter(f.db.wire())
    val engine = f.over(_ => meter)
    val w = new World(f, engine, new UnitGate)
    def replaceFilled(): Key = {
      val first = w.request(1, None, 0, "first")
      val a = w.claim(first)
      assert(w.storage.publishProblems(a, work(w, a)))
      val key = w.key(a.sessionId)
      assertEquals(w.fill(key), PiecesFill.Outcome.Installed)
      val b = w.claim(w.request(2, Some(first.source), a.revision, "next"))
      assert(w.storage.publishProblems(b, work(w, b)))
      key
    }
    def noticed(key: Key) = noticeRow(w.storage, ClickHousePiecesSweepNotices.Subject.Candidate(key))
    def measure(label: String, meter: Meter)(run: => Unit): Vector[Sent.Commit] = {
      val offset = meter.synchronized(meter.entries.size)
      val start = System.nanoTime()
      run
      val elapsed = (System.nanoTime() - start) / 1000000L
      val got = meter.synchronized(meter.entries.drop(offset))
      def metric(name: String): Long = got.flatMap(_._2.summary).flatMap(io.circe.parser.parse(_).toOption)
        .flatMap(_.hcursor.get[String](name).toOption.flatMap(_.toLongOption)).sum
      val committed = got.map(_._1).filter(ClickHouseFixture.named(_) == "block").map(Sent.of).collect { case c: Sent.Commit => c }
      println(s"pieces prune $label: ${got.size} statements, ${metric("read_rows")} physical rows/${metric("read_bytes")} read bytes, " +
        s"blocks (versions including header, wire bytes)=${committed.map(c => c.rows.size -> c.request.body.length)}, $elapsed ms")
      committed
    }
    val first = replaceFilled()
    val joined = joinedOn(w, engine, UnitSeam.none, f.limits)
    val settled = measure("complete pass", meter)(upkeep(joined))
    assertEquals(noticed(first), None)
    assertEquals(w.seen(first).history, Vector.empty)
    val receiptBlock = settled.find(_.rows.exists(_.hcursor.get[String]("kind").contains(ClickHousePiecesJournalRows.kind.name))).get
    val cap = Engines.Units.copy(rows = receiptBlock.rows.size - 1)

    val second = replaceFilled()
    val before = w.seen(second) -> noticed(second)
    val probes = Vector.newBuilder[String]
    val trace = new UnitSeam {
      def unit[A](name: String, work: WriteView => A): WriteView => A = { probes += name; work }
      def left(name: String): Unit = ()
    }
    val small = new Meter(f.db.wire())
    val narrow = joinedOn(w, f.over(_ => small, cap), trace, StorageLimits.of(Engines.config(f.db, cap)))
    measure(s"refused at ${cap.rows} row versions", small) {
      assertEquals(StorageFailure.classOf(intercept[RuntimeException](upkeep(narrow))), Some(StorageFailureClass.UnitTooLarge))
    }
    val turns = probes.result()
    assert(turns.contains(ClickHousePiecesCollection.stepName(PiecesCollection.Namespace.Pieces)))
    assert(turns.contains(ClickHousePiecesCollection.stepName(PiecesCollection.Namespace.Heads)))
    assertEquals(w.seen(second) -> noticed(second), before)
  }

  private val inFlightPrune = "an unchanged read of an in-flight prune returns unknown and does not resubmit it"
  check(inFlightPrune)(pruneInFlight(_, delayed = false))
  check(s"$inFlightPrune: a later pass's read took longer than the short unit lasts")(pruneInFlight(_, delayed = true))

  /** Holds the next data read that `proxy` passes for longer than the short unit lasts, as a slow disk or a cold JVM
    * would; true once one was held. */
  private def slowRead(proxy: FaultProxy): () => Boolean = {
    val (slow, open) = (new CountDownLatch(1), new CountDownLatch(1))
    proxy.arm(call => FaultProxy.pointRead(call) || FaultProxy.allRead(call) || call.text.startsWith("WITH ") || call.parameter("param_kind").nonEmpty,
      Fault.Pause(slow, open))
    Thread.ofPlatform().daemon().start(() => if (slow.await(20, TimeUnit.SECONDS)) { Thread.sleep(short.duration.toMillis + 500); open.countDown() })
    () => slow.getCount == 0
  }

  private def pruneInFlight(f: ClickHouseFixture, delayed: Boolean): Unit = {
    val engine = f.engine()
    val w = new World(f, engine, new UnitGate)
    val first = w.request(1, None, 0, "first")
    val a = w.claim(first)
    assert(w.storage.publishProblems(a, work(w, a)))
    val key = w.key(a.sessionId)
    assertEquals(w.fill(key), PiecesFill.Outcome.Installed)
    val b = w.claim(w.request(2, Some(first.source), a.revision, "next"))
    assert(w.storage.publishProblems(b, work(w, b)))
    val notice = ClickHousePiecesSweepNotices.Subject.Candidate(key)
    val before = w.seen(key) -> noticeRow(w.storage, notice)
    def loseReply(unit: String, session: UUID)(unchanged: => Unit): (ClickHousePiecesSweep, FaultProxy) = {
      val (lossy, proxy) = clockedProxy(f, short, subject = true)
      val gate = new UnitGate
      val calls = new AtomicInteger(0)
      val parked = new CountDownLatch(1)
      val release = new CountDownLatch(1)
      gate.before = name => if (name == unit && calls.incrementAndGet() == 1) {
        clock.held()
        proxy.arm(FaultProxy.commit, Fault.Pause(parked, release))
        proxy.arm(FaultProxy.commit, Fault.Pause(parked, release))
      }
      val joined = joinedOn(w, lossy, gate, f.limits)
      val log = new WorkerLog
      val sweep = new ClickHousePiecesSweep(joined, joined.searchUnits.get, 1, log.logger)
      val (_, answer) = UploadHooks.started(s"$unit-in-flight") {
        StorageFailure.classOf(intercept[RuntimeException](sweep.pass()))
      }
      try {
        ClickHouseFixture.arriving(parked, answer, munitTimeout)
        assertEquals(ClickHouseFixture.ended(answer, munitTimeout), Some(StorageFailureClass.OutcomeUnknown))
        assertEquals(calls.get(), 1)
        unchanged
        val definitive = "\\b(refused|busy|pruned|acknowledged|retired|removed)=(\\d+)".r
        assertEquals(log.lines.flatMap(definitive.findAllMatchIn(_).map(_.group(2).toInt)).sum, 0)
        val reported = log.lines.filter(_.contains(s"session=$session"))
        assert(reported.exists(_.contains(s"class=${StorageFailureClass.OutcomeUnknown}")))
        assert(!reported.exists(_.contains(" refused ")))
      } finally release.countDown()
      // The later healthy pass is another handle's, under the store's ordinary limits; only the unit whose reply is
      // lost ran on the two-second engine. Its proxy can hold a read of the pass.
      val (ordinary, passing) = f.proxied()
      val healthy = joinedOn(w, ordinary, UnitSeam.none, f.limits)
      new ClickHousePiecesSweep(healthy, healthy.searchUnits.get, 1, log.logger) -> passing
    }
    /** A later pass; with `delayed`, one of its data reads is held longer than the short unit lasts. */
    def later(sweep: ClickHousePiecesSweep, proxy: FaultProxy): Unit = {
      val slow = if (delayed) slowRead(proxy) else () => true
      sweep.pass()
      assert(slow(), "a read of the later pass was held longer than the short unit lasts")
    }
    val (sweep, sweepProxy) = loseReply(ClickHousePiecesSweepNotices.ReceiptUnit, key.session) {
      assertEquals(w.seen(key) -> noticeRow(w.storage, notice), before)
    }
    // A later writer, not the unchanged observation above, is what allows another pass: here another handle's, under
    // the store's ordinary limits, which meets the released block as a writer of another process would.
    later(sweep, sweepProxy)
    assertEquals(w.seen(key).history, Vector.empty)
    assertEquals(w.seen(key).point, before._1.point)

    val open = ClickHouseSweepFixture.pendingFill(Key(UUID.randomUUID(), UUID.randomUUID()), 1)
    val wide = joinedOn(w, engine, UnitSeam.none, f.limits)
    ClickHouseSweepFixture.seed(wide, open)
    val (settlement, settlementProxy) = loseReply(ClickHousePiecesSweep.SettleUnit, open.key.session) {
      assertEquals(w.seen(open.key).history, Vector(open))
    }
    later(settlement, settlementProxy)
    assertEquals(w.seen(open.key).history, Vector(open.retired(false)))
  }

  check("budget one acknowledges a harmless hint and a moving session does not hide a waiting anchor") { f =>
    val engine = f.engine()
    val w = new World(f, engine, new UnitGate)
    val joined = joinedOn(w, engine, UnitSeam.none, f.limits)
    val sweep = new ClickHousePiecesSweep(joined, joined.searchUnits.get, 1, ClickHouseSweepFixture.silent)
    def origin(title: String) = {
      val request = w.request(1, None, 0, title)
      val claim = w.claim(request)
      assert(w.storage.publishProblems(claim, work(w, claim)))
      val k = w.key(claim.sessionId)
      val candidate = Key(k.session, UUID.randomUUID())
      val draft = ClickHouseSweepFixture.pendingFill(candidate, 1).binding.copy(
        origin = Origin.Claimed(UUID.randomUUID(), UUID.randomUUID(), 1L, "gone"), count = 1)
      val a = ClickHouseSweepFixture.sealedAttempt(joined, candidate, 1, i => draft.copy(indexed = Some(i)), None)
      (request.source, k, claim.revision, a)
    }
    val sources = Vector(origin("one"), origin("two")).sortBy(_._2.session.toString)
    val (moving, first, rev, liveAnchor) = sources(0)
    val (waiting, other, otherRev, detached) = sources(1)
    sweep.pass()
    sweep.pass()
    assertEquals(w.seen(liveAnchor.key).history, Vector(liveAnchor.retired(true)))
    assertEquals(w.seen(detached.key).history, Vector(detached.retired(true)))

    def replace(src: chronicle.api.SourceIdentity, previous: Int): Key = {
      val c = w.claim(w.request(previous + 1, Some(src), previous, "replacement"))
      assert(w.storage.publishProblems(c, work(w, c)))
      w.key(c.sessionId)
    }
    def move(k: Key): Unit = {
      val id = k.session.toString
      w.units.write((_, pieces, _) => pieces.purgeManifest(id, pieces.incarnation(id)))
      w.units.write((_, pieces, _) => pieces.createIncarnation(id, pieces.incarnation(id))(true))
    }
    val current = replace(moving, rev)
    val harmless = ClickHousePiecesSweepNotices.Subject.Candidate(first)
    assert(noticeRow(w.storage, harmless).nonEmpty)
    sweep.pass()
    // The anchor walk acknowledges in a step of its own: this pass visited its last anchor, the next one finds none left.
    assert(noticeRow(w.storage, harmless).nonEmpty)
    assertEquals(w.seen(liveAnchor.key).history, Vector(liveAnchor.retired(true)))

    move(other)
    sweep.pass()
    assertEquals(noticeRow(w.storage, harmless), None)
    assertEquals(w.seen(detached.key).history, Vector(detached.retired(true)))
    replace(moving, rev + 1)
    assert(noticeRow(w.storage, ClickHousePiecesSweepNotices.Subject.Candidate(current)).nonEmpty)
    replace(waiting, otherRev)
    (1 to 2).foreach { _ => move(first); sweep.pass() }
    assertEquals(w.seen(detached.key).history, Vector(detached.retired(false)))
  }

  check("a persistently oversized open settlement does not starve a waiting notice") { f =>
    val engine = f.engine()
    val w = new World(f, engine, new UnitGate)
    val wide = joinedOn(w, engine, UnitSeam.none, f.limits)
    val ended = ClickHouseSweepFixture.sealedFill(wide, Key(UUID.randomUUID(), UUID.randomUUID()))
    val first = w.request(1, None, 0, "first")
    val a = w.claim(first)
    assert(w.storage.publishProblems(a, work(w, a)))
    val key = w.key(a.sessionId)
    assertEquals(w.fill(key), PiecesFill.Outcome.Installed)
    val b = w.claim(w.request(2, Some(first.source), a.revision, "next"))
    assert(w.storage.publishProblems(b, work(w, b)))
    val notice = ClickHousePiecesSweepNotices.Subject.Candidate(key)
    assert(noticeRow(w.storage, notice).nonEmpty)
    val pruneRows = 3 // header, receipt deletion, and notice frontier; the open settlement cannot fit
    val cap = Engines.Units.copy(rows = pruneRows)
    val narrow = joinedOn(w, f.engine(cap), UnitSeam.none, StorageLimits.of(Engines.config(f.db, cap)))
    val sweep = new ClickHousePiecesSweep(narrow, narrow.searchUnits.get, 1, ClickHouseSweepFixture.silent)
    (1 to 3).foreach { _ =>
      assertEquals(StorageFailure.classOf(intercept[RuntimeException](sweep.pass())), Some(StorageFailureClass.UnitTooLarge))
      assertEquals(w.seen(ended.key).history, Vector(ended))
      assertEquals(w.seen(key).history, Vector.empty)
      assertEquals(noticeRow(w.storage, notice), None)
    }
  }
}
