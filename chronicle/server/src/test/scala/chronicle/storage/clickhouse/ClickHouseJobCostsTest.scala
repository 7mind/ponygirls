package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.*

/** What a claim and the operations of a claimed job cost on the ClickHouse storage (slice A2 of the design; its 4.1):
  * the statements each sends on the engine's wire, in their order, and the row versions of its block. A unit that
  * only reads is its opening read and its reads; a unit that writes adds one block and its read-back; a value is
  * staged before its unit. The lists are pinned: an operation that came to read a row by a statement of its own, or
  * to write a block where it only read, fails here. The opening read, the block and the read-back are the engine's
  * own statements, and "several reads" is its one statement for several keys and ranges: a change of the engine's
  * protocol changes these lists. The times are printed with the host's load and pinned nowhere. */
final class ClickHouseJobCostsTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout: Duration = 5.minutes
  private val profiles: Set[String] = IndexProfileCatalog.current(config).knownProfiles
  private val reads = List("opening read", "several reads")
  private val unit = reads ++ List("block", "read-back")
  // Three statements are the engine's own beside the storage's: its statement that holds the recorded floor of
  // collection against the unit's head, after each statement of the storage's own and after each staged read; its one
  // read of the server's clock for the stage of a staging call outside a unit; and its own row, the stage floor, where a
  // unit records a stage.
  private val floor = ClickHouseFixture.Floor
  private val candidates = List("statement: candidates", floor)
  private val staged = List(ClickHouseFixture.Clock, "staged ch_values")
  private val valueRead = List("stage of ch_values", floor)
  /** A unit that records the value staged before it. */
  private val recording = reads ++ List("key of engine.floor", "block", "read-back")
  private def owned(storage: ClickHouseStorage, owner: String = "a", lease: Int = 300): Option[Claim] = storage.claim(profiles, ClaimScope.Owner(owner), lease)
  private def annotation(claim: Claim, window: Int): CheckpointKey = {
    val of = IndexCheckpoints.key(claim, IndexingStage.Annotation, window, 0, "synthetic-policy", Json.fromInt(window))
    of.copy(contentHash = Some(IndexCheckpoints.hash(Json.arr(Json.fromString("synthetic window"), Json.fromInt(window)))))
  }
  private def embedding(claim: Claim, window: Int, part: Int): CheckpointKey = {
    val of = IndexCheckpoints.key(claim, IndexingStage.Embedding, window, part, "synthetic-embedding", Json.fromString(s"slice $window $part"))
    of.copy(contentHash = Some(IndexCheckpoints.hash(Json.arr(Json.fromString("synthetic part"), Json.fromInt(window), Json.fromInt(part)))))
  }
  private val decision = Json.obj("parts" -> Json.arr(Json.obj("kind" -> Json.fromString("Problem"), "summary" -> Json.fromString("synthetic goal " * 20))))
  /** An embedding part as a worker accepts it: 16 pieces of 1,024 dimensions. */
  private val vectors = CheckpointJson.vectors(List.tabulate(16)(piece => List.tabulate(1024)(dimension => (piece * 1024 + dimension + 1) / 16384.0)))
  private def rowsOf(fixture: ClickHouseFixture, slot: Long): Long = fixture.db.rows(s"SELECT count() AS rows FROM control WHERE seq = $slot AND kind != 'commit'").head.whole("rows")

  test("one-owner claim scan at 892 and 8,920 queued heads, split evenly or concentrated in one owner") {
    for (count <- List(892, 8920); concentrated <- List(false, true)) ClickHouseFixture { fixture =>
      val wire = new java.util.concurrent.atomic.AtomicReference[CostedWire]()
      val engine = fixture.over { inner => wire.set(new CostedWire(inner)); wire.get }
      val storage = started(fixture, engine)
      val now = store(storage).now.toEpochMilli
      val jobs = (1 to count).toVector.map { i =>
        ClaimPopulation.job(i, i, if (i % 2 == 1 && !concentrated || i < count && concentrated) "a" else "b", config.profile, ClickHouseJobTimes.fromMillis(now - 1000L)).copy(until = Some(ClickHouseJobTimes.fromMillis(now + 3600000L)))
      }
      ClaimPopulation.plant(storage, Fixtures.snapshot().copy(messages = Nil, files = Nil), jobs)
      val winner = jobs.head
      def measure[A](order: String, phase: String)(call: => A): A = {
        import scala.jdk.CollectionConverters.*
        val at = load
        val before = slots(fixture)
        wire.get.sent.clear(); wire.get.took.clear()
        val (result, elapsed) = timed(call)
        val sent = wire.get.sent.asScala.toList.zip(wire.get.took.asScala.toList)
        val selections = sent.filter(_._1._1 == "statement: candidates")
        assertEquals(selections.size, if (phase == "idle") 1 else 2)
        assert(selections.forall(_._1._2 > 0), s"missing or empty candidate read_rows: $selections")
        assertEquals(slots(fixture) - before, if (phase == "idle") 0L else 1L)
        println(s"chronicle-clickhouse claim scan: heads=$count concentrated=$concentrated order=$order phase=$phase load=$at elapsed=$elapsed ms statements=${sent.size} rows=${sent.map(_._1._2).sum} bytes=${sent.map(_._1._3).sum}")
        println(s"chronicle-clickhouse claim wire (name, read_rows, answer bytes, ms): ${sent.map { case ((name, rows, bytes), ms) => (name, rows, bytes, ms) }.mkString(", ")}")
        result
      }
      for (waiting <- List(false, true)) {
        val order = if (waiting) "waiting" else "today"
        def claim(): Option[UUID] = if (!waiting) owned(storage).map(_.jobId) else storage.claimInLane(profiles, ClaimScope.Owner("a"), 300, ClaimLane.of(2, 1, 1)) match {
          case ClaimOutcome.Claimed(taken) => Some(taken.jobId)
          case ClaimOutcome.Idle => None
          case ClaimOutcome.Contended => fail("the measured claim was contended")
        }
        assertEquals(measure(order, "idle")(claim()), None)
        storage.writing(view => JobRows.put(view, winner.copy(until = None)))
        assertEquals(measure(order, "take")(claim()), Some(winner.id))
        storage.writing(view => JobRows.put(view, winner))
      }
    }
  }

  test("what a claim and the operations of a claimed job cost: a poll that finds no job is a unit that only reads and sends no block; a claim that takes a job is that read with the job's rows and its revision's, and one unit; every operation of a claim reads its authority in one statement and writes one block; a value is staged before its unit") { ClickHouseFixture { fixture =>
    val (storage, wire) = recorded(fixture)
    val view = store(storage)
    var statements = 0
    /** `work` sends exactly `expected`; its units wrote `blocks` blocks, the last of them of `rows` row versions. */
    def cost(what: String, expected: List[String], blocks: Int = 0, rows: Int = 0)(work: => Unit): Unit = {
      val at = load; val before = slots(fixture)
      val (sentNow, milliseconds) = timed(sent(wire)(work).map(QueueGuardTrace.name))
      println(s"chronicle-clickhouse cost: $what: ${sentNow.size}: ${sentNow.mkString(", ")}${if (blocks > 0) s"; $blocks block${if (blocks > 1) "s" else ""}, $rows row versions in the last" else ""}")
      println(s"chronicle-clickhouse time: $what: $milliseconds ms (one run; load $at)")
      assertEquals(sentNow, expected, what)
      assertEquals(slots(fixture) - before, blocks.toLong, s"$what: blocks")
      if (blocks > 0) assertEquals(rowsOf(fixture, slots(fixture)), rows.toLong, s"$what: the row versions of its block")
      statements += sentNow.size
    }
    val emptyPoll = reads ++ QueueGuardTrace.Empty ++ candidates
    val poll = reads ++ QueueGuardTrace.WithHeads ++ candidates
    cost("claim, a poll of all owners that finds no job", emptyPoll)(assertEquals(storage.claim(profiles, ClaimScope.AllOwners, 300), None))
    cost("claimInLane, a lane's poll that finds no job", emptyPoll)(assertEquals(storage.claimInLane(profiles, ClaimScope.AllOwners, 300, ClaimLane.of(2, 1, 1)), ClaimOutcome.Idle))
    cost("claim, a poll of one owner that finds no job", emptyPoll)(assertEquals(owned(storage), None))
    val request = Fixtures.snapshot(); val receipt = storage.ingest("a", request)
    var claim: Claim = null
    val taking = poll ++ List("several reads", "key of ch.rev") ++ poll ++ List("several reads", "block", "read-back")
    cost("claim, a job taken", taking, blocks = 1, rows = 4) { claim = storage.claim(profiles, ClaimScope.AllOwners, 300).get }
    assertEquals(claim.jobId, receipt.jobId)
    cost("renew", unit, blocks = 1, rows = 4)(assert(storage.renew(claim, 300)))
    cost("authorizeModelDispatch", reads)(storage.authorizeModelDispatch(claim))
    // What a job reads of its source's publication, once, before its first window: a unit that only reads, of its
    // two statements while the source has published nothing (a published generation: ClickHousePublicationCostsTest).
    cost("publishedContent, nothing published", reads)(assertEquals(storage.publishedContent(claim), None))
    val window = annotation(claim, 0); val part = embedding(claim, 0, 0)
    // A decision is read by windowDecision, which sends what windowWork sends for the same key, statement for
    // statement: whether a second embedding space of the claim's annotation identity is registered it asks of the
    // registry's rows, which are a range more of the one statement that reads the claim's authority.
    cost("windowWork, a window no run has accepted", reads)(assertEquals(storage.windowWork(claim, window), None))
    // One window, as a worker without annotation continuations indexes it, with one embedding part (the design's 4.1).
    statements = 0
    cost("windowDecision, a window no run has decided", reads)(assertEquals(storage.windowDecision(claim, window, false), WindowDecision.Undecided))
    cost("reserveAnnotation", unit, blocks = 1, rows = 1)(assertEquals(storage.reserveAnnotation(claim, window), AnnotationReservation.Reserved(1)))
    cost("checkpoint, a window's decision accepted", staged ++ recording, blocks = 1, rows = 2)(storage.checkpoint(claim, window, decision))
    cost("windowWork, an embedding part no run has accepted", reads)(assertEquals(storage.windowWork(claim, part.copy(contentHash = None)), None))
    cost("authorizeModelDispatch, before the embedding call", reads)(storage.authorizeModelDispatch(claim))
    cost("checkpoint, an embedding part of 16 pieces of 1,024 dimensions accepted", staged ++ recording, blocks = 1, rows = 2)(storage.checkpoint(claim, part, vectors))
    cost("progress", unit, blocks = 1, rows = 4)(assert(storage.progress(claim, 1, 3)))
    println(s"chronicle-clickhouse cost: a window with one embedding part, continuations off: $statements statements: 3 units that only read, 4 units that write, 2 staged values")
    assertEquals(statements, 3 * reads.size + 2 * unit.size + 2 * (staged.size + recording.size))
    // The same window's decision through the ledger of the continuation path, in the next window.
    val next = annotation(claim, 1)
    cost("reserveAnnotation, with continuations", unit, blocks = 1, rows = 1)(assertEquals(storage.reserveAnnotation(claim, next, false), AnnotationReservation.Reserved(1)))
    cost("rejectAnnotation", unit, blocks = 1, rows = 1)(assertEquals(storage.rejectAnnotation(claim, next, 1, "annotation-partition-incomplete", false), 1))
    assertEquals(storage.reserveAnnotation(claim, next, false), AnnotationReservation.Reserved(2))
    cost("acceptAnnotation, a window's decision accepted", staged ++ recording, blocks = 1, rows = 3)(storage.acceptAnnotation(claim, next, 2, 0, decision))
    cost("checkpoint, a run's accepted work read", reads ++ valueRead)(assertEquals(storage.checkpoint(claim, next), Some(decision)))
    cost("windowWork, the run's own work", reads ++ valueRead)(assertEquals(storage.windowWork(claim, part), Some(WindowWork.Accepted(vectors))))
    cost("windowDecision, the run's own decision", reads ++ valueRead)(assertEquals(storage.windowDecision(claim, next, true), WindowDecision.Accepted(decision)))
    // A window's kept parts: the first of a job also marks the job, which is written with them.
    val third = annotation(claim, 2)
    assertEquals(storage.reserveAnnotation(claim, third, false), AnnotationReservation.Reserved(1))
    val kept = AnnotationPartial(ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(1, 0), false, "synthetic goal", Nil))), 4, 2, 1, Vector(2), UUID.randomUUID())
    cost("continueAnnotation, the first kept parts of a job", staged ++ recording, blocks = 1, rows = 6)(assertEquals(storage.continueAnnotation(claim, third, 1, kept), 1))
    cost("loadPartial, a partial found", reads ++ valueRead)(assert(storage.loadPartial(claim, third).isInstanceOf[PartialLoad.Found]))
    cost("discardPartial", unit, blocks = 1, rows = 1)(storage.discardPartial(claim, third))
    storage.checkpoint(claim, embedding(claim, 0, 1), vectors)
    cost("discardCheckpoints, a window's two embedding parts", reads ++ valueRead ++ valueRead ++ unit, blocks = 1, rows = 4)(assertEquals(storage.discardCheckpoints(claim, IndexingStage.Embedding, 0), 2))
    // The records of a failure, each on a claim of its own.
    cost("holdTransient", unit, blocks = 1, rows = 4)(assert(storage.holdTransient(claim, Some(IndexingStage.Annotation), Deadline.now + 30.seconds).isInstanceOf[TransientOutcome.Held]))
    view.advance(Jobs.transientBackoff.delay(1))
    claim = owned(storage).get
    cost("holdProvider", unit, blocks = 1, rows = 4)(assert(storage.holdProvider(claim, ProviderFailure("model-http", IndexingStage.Annotation, ProviderFailureClass.Refunded, Some(1)), Deadline.now + 30.seconds).isInstanceOf[ProviderOutcome.Held]))
    view.advance(Jobs.transientBackoff.delay(2))
    claim = owned(storage).get
    cost("fail, the job queued again", unit, blocks = 1, rows = 4)(storage.fail(claim, "model-timeout", IndexingStage.Annotation))
    claim = owned(storage).get
    cost("defer", unit, blocks = 1, rows = 4)(assert(storage.defer(claim, 150)))
    // A newer revision while the older job is Running under a lease that then ends: the next claim ends the older job
    // superseded in a unit of its own (the job kept a part: its windows' rows are read and removed) and takes the head's.
    claim = owned(storage).get
    val head = storage.ingest("a", again(request, 1))
    view.advance(301.seconds)
    val superseding = poll ++ List("several reads", "key of ch.rev") ++ reads ++ QueueGuardTrace.WithHeads ++ List("statement: claim repairs", floor, "several reads", "statement: claim windows", floor, "block", "read-back") ++ poll ++ List("several reads", "block", "read-back")
    cost("claim, an older revision's job ended superseded and the head's job taken", superseding, blocks = 2, rows = 4) { claim = owned(storage).get }
    assertEquals((claim.jobId, jobOf(storage, receipt.jobId).error, view.chainMarkers(receipt.jobId)), (head.jobId, Some(Jobs.supersededRevision), Nil))
    // The head's run takes the first run's accepted decision of window 1 by reference: a read, and a unit that decides again.
    val reused = annotation(claim, 1)
    cost("windowWork, another run's work taken by reference", reads ++ List("key of ch.ckpt") ++ valueRead ++ reads ++ List("key of ch.ckpt", "block", "read-back"), blocks = 1, rows = 1) {
      assertEquals(storage.windowWork(claim, reused), Some(WindowWork.Reused(decision)))
    }
    cost("windowWork, a reference of the run", reads ++ List("key of ch.ckpt") ++ valueRead)(assertEquals(storage.windowWork(claim, reused), Some(WindowWork.Accepted(decision))))
    // The read of a decision takes the first run's decision of window 0 by the same statements and the same one row.
    val decided = annotation(claim, 0)
    cost("windowDecision, another run's decision taken by reference", reads ++ List("key of ch.ckpt") ++ valueRead ++ reads ++ List("key of ch.ckpt", "block", "read-back"), blocks = 1, rows = 1) {
      assertEquals(storage.windowDecision(claim, decided, true), WindowDecision.Reused(decision))
    }
    cost("windowDecision, a reference of the run", reads ++ List("key of ch.ckpt") ++ valueRead)(assertEquals(storage.windowDecision(claim, decided, false), WindowDecision.Accepted(decision)))
    val spent = storage.ingest("b", Fixtures.snapshot()).jobId
    view.plant(spent)(row => row.copy(state = JobState.Running, attempts = Jobs.attemptLimit, until = Some(view.now.minusSeconds(60))))
    val exhaustion = poll ++ poll ++ List("statement: claim repairs", floor, "several reads", "block", "read-back")
    cost("claim, exhaustion without a take", exhaustion, blocks = 1, rows = 4)(assertEquals(owned(storage, "b"), None))
    assertEquals(jobOf(storage, spent).error, Some("lease-exhausted"))
  }}

  test("what the read of a window's decision costs beside a registry of more profiles than one page holds: a statement more for each further page of the registry, a full last page costing the probe of the empty next one, in the read and again in the unit that records a reference; a second embedding space registered beyond the first page is found") { ClickHouseFixture { fixture =>
    val (storage, wire) = recorded(fixture)
    val view = store(storage)
    def cost(what: String, expected: List[String])(work: => Unit): Unit = {
      val sentNow = sent(wire)(work)
      println(s"chronicle-clickhouse cost: $what: ${sentNow.size}: ${sentNow.mkString(", ")}")
      assertEquals(sentNow, expected, what)
    }
    val page = List("range of ch.profile")
    val request = Fixtures.snapshot(); storage.ingest("a", request)
    val first = owned(storage).get
    storage.checkpoint(first, annotation(first, 0), decision)
    storage.checkpoint(first, annotation(first, 6).copy(part = 1), decision)
    view.advance(301.seconds)
    storage.ingest("a", again(request, 1))
    val claim = owned(storage).get
    val own = IndexProfileCatalog.current(config).preferred
    /** Profiles of annotation identities of their own, one each, as starts of that many configurations register them. */
    def plant(names: Seq[String]): Unit = names.grouped(200).foreach(group => storage.writing(unit => group.foreach(name =>
      unit.put(ProfileRow.row(own.copy(profile = name, descriptor = Json.arr(Json.fromString("planted"), Json.fromString(name))))))))
    def registered: Int = storage.reading(unit => Users.rest(unit, ChronicleKinds.Profile, unit.range(Registry.page)).size)
    // One profile fewer than a page: the registry travels in the statement that reads the authority.
    plant((1 to Users.PageRows - 2).map(index => f"planted-$index%04d"))
    assertEquals((Users.PageRows, registered), (1000, 999))
    cost("windowDecision, a window no run has decided, a registry of 999 profiles", reads)(assertEquals(storage.windowDecision(claim, annotation(claim, 5), true), WindowDecision.Undecided))
    // A full page: the probe of the next page, which is empty.
    plant(List("planted-1000"))
    assertEquals(registered, 1000)
    cost("windowDecision, a window no run has decided, a registry of 1,000 profiles", reads ++ page)(assertEquals(storage.windowDecision(claim, annotation(claim, 5), true), WindowDecision.Undecided))
    // A page and a half: the second page, in the read and again in the unit that records the reference.
    plant((1001 to 1500).map(index => f"planted-$index%04d"))
    assertEquals(registered, 1500)
    cost("windowDecision, a window no run has decided, a registry of 1,500 profiles", reads ++ page)(assertEquals(storage.windowDecision(claim, annotation(claim, 5), true), WindowDecision.Undecided))
    cost("windowDecision, another run's decision taken by reference, a registry of 1,500 profiles", reads ++ page ++ List("key of ch.ckpt") ++ valueRead ++ reads ++ page ++ List("key of ch.ckpt", "block", "read-back")) {
      assertEquals(storage.windowDecision(claim, annotation(claim, 0), true), WindowDecision.Reused(decision))
    }
    cost("windowWork, a window no run has accepted, a registry of 1,500 profiles", reads)(assertEquals(storage.windowWork(claim, annotation(claim, 5)), None))
    // A profile of the claim's annotation identity on another embedding space, registered beyond the first page.
    val second = IndexProfileCatalog.current(config.copy(embedding = config.embedding.copy(revision = "another-space"))).preferred
    val beyond = storage.reading(unit => unit.range(Registry.page).last.key)
    val legacy = annotation(claim, 6)
    assertEquals(storage.windowDecision(claim, legacy.copy(window = 9), true), WindowDecision.Reused(decision))
    storage.writing { unit =>
      unit.put(SpaceRow.row(second))
      unit.put(ProfileRow.row(second.copy(profile = "zz-a-second-space-beyond-the-first-page")))
    }
    assert(ProfileRow.kind.key("zz-a-second-space-beyond-the-first-page") > beyond && ProfileRow.kind.key(own.profile) < beyond, "the claim's profile is of the first page, the second space's of the second")
    // A one-space lookup just took this hash's Annotation/1; only the second-space rule excludes it.
    val before = slots(fixture)
    cost("windowDecision, second-page registration excludes Annotation/1", reads ++ page ++ List("several reads", "several reads")) {
      assertEquals(storage.windowDecision(claim, legacy, true), WindowDecision.Undecided)
    }
    assertEquals(slots(fixture), before)
  }}

  test("how long the units of a claimed job take, one after another and from several workers at once: the medians of a renewal, a progress report, a reservation, an accepted annotation, an accepted embedding part and a claim that takes a job, and how many renewals a second one queue carries") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val runs = 24
    def median(times: Seq[Long]): (Long, Long) = { val sorted = times.sorted; (sorted(sorted.size / 2), sorted((sorted.size * 9) / 10)) }
    def measured(what: String)(work: Int => Unit): Unit = {
      val at = load
      val times = (0 until runs).map(index => timed(work(index))._2)
      val (p50, p90) = median(times)
      println(f"chronicle-clickhouse median: $what: $p50 ms, p90 $p90 ms; ${1000.0 / p50}%.1f a second one after another ($runs runs; load $at to $load)")
    }
    val jobs = (0 until runs).map(_ => storage.ingest("b", Fixtures.snapshot()).jobId)
    val taken = new java.util.concurrent.ConcurrentLinkedQueue[Claim]
    measured("a poll that finds no job")(_ => assertEquals(owned(storage, "c"), None))
    measured("a claim that takes a job")(_ => { taken.add(owned(storage, "b").get); () })
    assertEquals(taken.size, jobs.size)
    val claim = taken.peek()
    measured("a renewal")(_ => assert(storage.renew(claim, 300)))
    measured("a progress report")(index => assert(storage.progress(claim, index, 1000)))
    measured("a reservation")(index => assertEquals(storage.reserveAnnotation(claim, annotation(claim, index)), AnnotationReservation.Reserved(1)))
    measured("an accepted annotation of one window")(index => storage.acceptAnnotation(claim, annotation(claim, index), 1, 0, decision))
    measured("an accepted embedding part (16 pieces of 1,024 dimensions)")(index => storage.checkpoint(claim, embedding(claim, index, 0), vectors))
    measured("a window's own work read")(index => assertEquals(storage.windowWork(claim, annotation(claim, index)), Some(WindowWork.Accepted(decision))))
    // Several workers at once, each renewing a claim of its own: what the writers' queue of one engine carries.
    import scala.jdk.CollectionConverters.*
    val claims = taken.asScala.toVector
    List(1, 4, 8, 16).foreach { workers =>
      val done = new AtomicInteger(0); val at = load
      val until = System.nanoTime() + 5.seconds.toNanos
      val threads = (0 until workers).map(worker => UploadHooks.started(s"renewing-$worker") { while (System.nanoTime() < until) { assert(storage.renew(claims(worker), 300)); done.incrementAndGet() } })
      threads.foreach((_, task) => task.get(2, TimeUnit.MINUTES))
      println(f"chronicle-clickhouse rate: renewals from $workers worker${if (workers > 1) "s" else ""} for 5 s: ${done.get / 5.0}%.1f a second (load $at to $load)")
      assert(done.get > 0)
    }
  }}
}
