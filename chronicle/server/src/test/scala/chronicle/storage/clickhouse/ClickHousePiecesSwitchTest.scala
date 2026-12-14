package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesPreparationJournal.*
import chronicle.api.JobState
import java.util.UUID
import java.util.concurrent.{CompletableFuture, ConcurrentLinkedQueue, CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseFailure, Engines, Fault, FaultProxy, UnitLimits, Wire, WireAnswer, WireLost, WireRequest, WriteView}
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** The dark completion entry on ClickHouse ([[ClickHousePiecesSwitch]]): a terminal pieces preparation consumed inside
  * the publication switch's own unit. The preparations are built here from the real index and the real journal
  * (`ClickHousePiecesJournal`), not by `PiecesPreparation.prepare`, which this slice does not invoke; what each case
  * reads back it reads through a handle of another engine. */
final class ClickHousePiecesSwitchTest extends munit.FunSuite with ClickHouseContentFixtures with ShortUnitsClocked {
  import ChronicleKinds.{Job, Src, SGen}
  private val reclaimCase = "a worker whose switch is still unresolved cannot record failure; after the lease expires the reclaimed job installs once"
  // Completed in 16.323 s at load 27.04 and 14.493 s at load 39.21 (1 ms timeout check) on 13 December; in 20.618 s
  // at load 30.00, 19.883 s at load 52.13, 17.918 s and 17.451 s on 14 December.
  // Three times the largest measurement, rounded up to the next 15-second increment (Q619, Q626). Set by the coordinator.
  private val reclaimBound = 75.seconds
  private var runningReclaim = false
  override def munitTimeout: Duration = if (runningReclaim) reclaimBound else ClickHouseAdapter.LegBound
  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("the reclaim case's own measured bound", test =>
      if (test.name != reclaimCase) test
      else test.withBody { () => runningReclaim = true; try test.body() finally runningReclaim = false })
  private val catalog = IndexProfileCatalog.current(config)
  private val owner = "a"

  /** A storage that names metadata heads, with its dark entry, over `engine`, and a handle of another engine for reading. */
  private final class World(fixture: ClickHouseFixture, engine: ClickHouseEngine, limits: StorageLimits, units: UnitLimits) {
    val gate = new UnitGate
    var switchOpened: WriteView => Unit = _ => ()
    var switchReturning: () => Unit = () => ()
    private val seam = new UnitSeam {
      def unit[A](name: String, work: WriteView => A): WriteView => A = gate.unit(name, view => {
        if (name == Units.PublishSwitch) switchOpened(view)
        val result = work(view)
        if (name == Units.PublishSwitch) switchReturning()
        result
      })
      def left(name: String): Unit = gate.left(name)
    }
    val storage: ClickHouseStorage = ClickHouseStorage.withHeadWrites(engine, config, catalog, global, limits, seam, None, () => ())
    storage.start(declared(), _ => ())
    val searching: ClickHouseSearchUnits = storage.searchUnits.get
    engine.createTables(searching.tables).unsafeRunSync()
    storage.writing(searching.initialize)
    val switching = new ClickHousePiecesSwitch(storage, searching)
    val other: ClickHouseSearchUnits = new ClickHouseSearchUnits(fixture.storage(if (units == Short) fixture.over(clock.wrap(subject = false), units) else fixture.engine(units), config), catalog.preferred)
    private val source = identity()
    private var revisions = List.empty[(String, String)]
    /** The next revision of the world's one source, claimed: its job is Running under the claim. */
    def claimed(): Claim = {
      revisions = revisions :+ (s"m${revisions.size}" -> s"message ${revisions.size}")
      storage.ingest(owner, revision(source, revisions.size - 1, revisions))
      storage.claim(storage.knownProfiles, ClaimScope.Owner(owner), 300).getOrElse(fail("a job is claimed"))
    }
    /** The claim's publication, stopped at its switch: every part is recorded and the generation is staged. */
    def staged(claim: Claim): ProblemRows = {
      val rows = new SyntheticRows(claim, 1, 1, 3)
      gate.before = name => if (name == Units.PublishSwitch) throw StorageFailure(StorageFailureClass.Unavailable, None, new java.io.IOException("synthetic"))
      assertEquals(HeldCall.answer(storage.publishProblems(claim, rows)), Left(StorageFailureClass.Unavailable.toString))
      gate.before = _ => ()
      rows
    }
    def staging(claim: Claim): StoredStaging = storage.reading(view => SGenRow.value(view.get(SGen.name, SGenRow.key(claim.jobId, claim.runId)).get))
    def pointer(claim: Claim): Option[UUID] = storage.reading(view => SrcRow.value(view.get(Src.name, Src.key(claim.sessionId)).get).published.map(_.generation))
  }
  private def world(fixture: ClickHouseFixture): World = new World(fixture, fixture.engine(), fixture.limits, Engines.Units)
  /** The units of every engine of a case that waits out a unit's deadline: [[Short]]. The table's `not_stale` bound is
    * the first engine's unit duration (or production's, under shorter units), so a case that relies on a block being
    * refused after the deadline makes its first engine, the world's, of this duration. */
  // Ruling G: a measured value, three times the largest honest unit that ran under it, rounded up to a whole second.
  // Measured 14 December 2026, 10:47-11:40 UTC, ten runs (.local/ch-repeat-measure, UnitClock): the largest honest unit under the short duration before a held switch, over the bounded, troubled, held-switch and reclaim cases, 1058 ms at load 59.4 (host load 11.6 to 64.7); 3 x 1.058 s rounded up: 4 s. Not counted: the reclaim case's segment after its held switch (the queued failure record and the engine's close, 8.7 to 10.2 s), which is not a unit before the held one.
  private val Short = Engines.Units.copy(duration = 4.seconds)
  protected def shortUnits: FiniteDuration = Short.duration
  // Ruling G, for the reclaim cases alone: their held switch's short unit is their own measured value. Measured 14
  // December 2026, 10:47-11:40 UTC, ten runs of the four reclaim cases (.local/ch-repeat-measure, UnitClock): the honest
  // units under it before the held switch (PublishStart, PrepareUnit) took at most 90 ms, at load 55.3 (host load 11.6
  // to 64.4); 3 x 0.09 s rounded up is below the 2 s floor: 2 s. It leaves the reads after the unknown switch the
  // base's window under the case's 6 s lease, which [[Short]] (4 s) would halve.
  private val ReclaimShort = Engines.Units.copy(duration = 2.seconds)
  private def bounded(fixture: ClickHouseFixture): World = new World(fixture, fixture.over(clock.wrap(subject = false), Short), fixture.limits, Short)

  /** What a reader of another handle finds of a publication: the job's state, the source's pointer, whether the
    * generation is still staged, the journal's receipt, the pieces index's life and pin, the metadata heads. */
  private final case class Seen(job: JobState, pointer: Option[UUID], staged: Boolean, receipt: Option[PiecesPreparationJournal.Receipt], life: Incarnation, pin: Option[ManifestPin], heads: List[ManifestRecord])
  private def seen(on: ClickHouseSearchUnits, claim: Claim, generation: UUID): Seen = on.readSnapshot { (view, _, pieces, heads) =>
    val rows = view.getAll(Vector(Job.name -> Job.key(claim.jobId), Src.name -> Src.key(claim.sessionId), SGen.name -> SGenRow.key(claim.jobId, claim.runId)), Vector.empty).rows
    val source = claim.sessionId.toString
    Seen(JobRows.value(Job, rows(0).get.body).state, SrcRow.value(rows(1).get).published.map(_.generation), rows(2).nonEmpty,
      ClickHousePiecesJournal.read(view).latest(Key(claim.sessionId, generation)).flatMap(_.receipt), pieces.incarnation(source), pieces.manifestHead(source).map(_.pin),
      heads.manifestRecords(None, 10))
  }
  private def tried[A](body: => A): Either[StorageFailureClass, A] = try Right(body) catch { case error: Throwable if StorageFailure.classOf(error).nonEmpty => Left(StorageFailure.classOf(error).get) }

  private val pair = SessionProjection.Keys.publishedTag.pair("fruit")
  /** A terminal preparation of the staged generation, recorded in the journal as `number`: sealed in the real index
    * (a stage of the generation's pieces, described and verified), or, with `omit`, an unindexable piece. Its binding
    * is the claim, the source's prior generation and the hash of the staged generation's row as the store holds it. */
  private def prepared(w: World, claim: Claim, number: Int, omit: Boolean): Attempt = {
    val staging = w.staging(claim)
    val count = staging.counts.get.pieces
    val key = Key(claim.sessionId, staging.generation)
    val source = claim.sessionId.toString
    val owners = Set(owner)
    val chunks = Vector.tabulate(count)(i => InputChunk(s"p$i", s"pineapple $i", ChunkProvenance("text", None, None, None)))
    val done = chunks.foldLeft(StageProgress.Empty)((progress, chunk) => StageProgress.append(progress, chunk, None))
    val basis = PublicationPieces.Basis(w.pointer(claim), Some(Wire.hash(SGenRow.row(staging).body)))
    val first = w.searching.writeJoined { (view, _, index, _) =>
      val journal = ClickHousePiecesJournal.write(view)
      val now = index.incarnation(source)
      val life = if (now.live) now else index.createIncarnation(source, now)(true)
      val head = index.manifestHead(source)
      val indexed = Indexed(life, head, ManifestVectorForm.Float32, done.digest, 1, "pair digest", None)
      val a = pending(key, number, PiecesPreparationJournal.claimed(claim, basis, count, Some(indexed)))
      if (omit) { val omitted = a.notIndexable(Reason.Piece); journal.record(omitted, None); omitted } else {
        val description = index.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(a.version.get, head, owners), a.request,
          ManifestDescription(Vector.empty, Set.empty, true, false, None), indexed.pairCount))
        val pairs = index.appendDescription(description, 0, Vector(pair))
        val stage = index.beginStage(StageSpec(source, life, a.version.get, head, a.authority, LexicalRule.id, ManifestMode.WordsOnly, count, description, owners, Some(owner), None,
          done.digest, None))(Some(a.authority))
        val checkpoint = a.copy(description = Some(description), stage = Some(stage), pairs = pairs)
        journal.record(checkpoint, None)
        checkpoint
      }
    }
    if (omit) first else w.searching.writeJoined { (view, _, index, _) =>
      val journal = ClickHousePiecesJournal.write(view)
      val token = first.stage.get
      val authority = Some(first.authority)
      var progress = StageProgress.Empty
      chunks.zipWithIndex.foreach((chunk, at) => progress = index.stagePart(token, StagePart.Chunks(at, Vector(chunk), Vector(None)))(authority))
      var seal = index.sealStage(token, progress, 0)(authority)
      while (!seal.sealedVersion) seal = index.sealStage(token, progress, seal.checked)(authority)
      val ready = first.copy(appended = progress, checked = seal.checked, state = State.Sealed)
      journal.record(ready, None)
      ready
    }
  }

  private def blockOf(fixture: ClickHouseFixture, claim: Claim): (Long, Map[String, List[String]]) = {
    val slot = state(fixture)((Job.name, Job.key(claim.jobId)))._2
    slot -> block(fixture, slot)
  }

  test("an installed replacement: the generation's pointer, the job Complete, the staged generation's removal, the pieces index's install and the journal's receipt are one block, the metadata head untouched") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val w = new World(fixture, engine, fixture.limits, Engines.Units)
    val claim = w.claimed()
    val rows = w.staged(claim)
    val attempt = prepared(w, claim, 1, omit = false)
    val generation = attempt.key.candidate
    val before = seen(w.other, claim, generation)
    assertEquals((before.job, before.pointer, before.staged, before.receipt, before.pin), (JobState.Running, None, true, None, None))
    assertEquals(before.heads.size, 1, "the revision's metadata head is named")
    val (sent, slotsBefore) = (wire.requests.size, slots(fixture))
    val (answer, elapsed) = timed(w.switching.complete(claim, rows, attempt))
    assertEquals(answer, true)
    val after = seen(w.other, claim, generation)
    val pin = after.pin.getOrElse(fail("the pieces index serves the stage"))
    assertEquals((after.job, after.pointer, after.staged, after.receipt, after.heads), (JobState.Complete, Some(generation), false, Some(PiecesPreparationJournal.Receipt.Installed(pin)), before.heads))
    assertEquals(attempt.version, Some(pin.version))
    // One block holds all of it.
    val (slot, rowsOf) = blockOf(fixture, claim)
    val journalKey = ClickHousePiecesJournalRows.key(attempt.key, attempt.number)
    assert(rowsOf(Src.name).contains(Src.key(claim.sessionId)) && rowsOf(Job.name).contains(Job.key(claim.jobId)), "the pointer and the job are in the block")
    assert(rowsOf(ClickHousePiecesJournalRows.kind.name).contains(journalKey), "the receipt is in the block")
    assert(rowsOf(SGen.name).contains(SGenRow.key(claim.jobId, claim.runId)), "the staged generation's deletion is in the block")
    assert(rowsOf.keySet.intersect(ClickHouseRetrieval.Kinds.toSet).nonEmpty, "the index's install is in the block")
    val blocks = wire.requests.drop(sent).filter(ClickHouseFixture.named(_) == "block")
    val versions = rowsOf.values.map(_.size).sum + 1
    println(s"chronicle-clickhouse cost: dark completion of a root of one piece: ${slots(fixture) - slotsBefore} slot(s), the switch's block is $versions row versions with its header in slot $slot, ${blocks.map(_.body.length).mkString("+")} body bytes; kinds ${rowsOf.view.mapValues(_.size).toMap}")
    println(s"chronicle-clickhouse time: dark completion of a root of one piece: $elapsed ms (one run; load $load)")
  }}

  test("a preparation sealed against a staged generation that is then rewritten completes nothing and takes no receipt: the entry answers ConflictWithWriter, a fresh handle sees a Running job, no pointer, no receipt and no head, and the ordinary publication still completes without an index") { ClickHouseFixture { fixture =>
    val w = world(fixture)
    val claim = w.claimed()
    val rows = w.staged(claim)
    val attempt = prepared(w, claim, 1, omit = false)
    val generation = attempt.key.candidate
    val before = seen(w.other, claim, generation)
    assertEquals(w.storage.discardCheckpoints(claim, IndexingStage.Embedding, 0), 0)
    assertEquals(tried(w.switching.complete(claim, rows, attempt)), Left(StorageFailureClass.ConflictWithWriter))
    assertEquals(seen(w.other, claim, generation), before)
    assertEquals(w.other.readSnapshot((view, _, _, _) => ClickHousePiecesJournal.read(view).latest(attempt.key)), Some(attempt))
    assert(w.storage.publishProblems(claim, rows), "the legacy completion is unaffected")
    val after = seen(w.other, claim, generation)
    assertEquals((after.job, after.pointer, after.receipt, after.pin), (JobState.Complete, Some(generation), None, None))
  }}

  test("a preparation whose incarnation moved after it was sealed completes nothing and takes no receipt: ConflictWithWriter, and a fresh handle sees none of it") { ClickHouseFixture { fixture =>
    val w = world(fixture)
    val claim = w.claimed()
    val rows = w.staged(claim)
    val attempt = prepared(w, claim, 1, omit = false)
    val generation = attempt.key.candidate
    val life = attempt.binding.indexed.get.incarnation
    w.searching.writeJoined((_, _, index, _) => index.purgeManifest(claim.sessionId.toString, life))
    val before = seen(w.other, claim, generation)
    assertEquals(tried(w.switching.complete(claim, rows, attempt)), Left(StorageFailureClass.ConflictWithWriter))
    assertEquals(seen(w.other, claim, generation), before)
    assertEquals((before.job, before.pointer, before.receipt, before.pin, before.staged), (JobState.Running, None, None, None, true))
  }}

  test("a genuine omission replaces an installed generation in one block: the legacy completion, the receipt of the exact detached pin and the withdrawal of the pieces incarnation, the metadata head kept; a later fitting publication installs") { ClickHouseFixture { fixture =>
    val w = world(fixture)
    val first = w.claimed()
    val installed = prepared(w, { w.staged(first); first }, 1, omit = false)
    assert(w.switching.complete(first, new SyntheticRows(first, 1, 1, 3), installed))
    val pin = seen(w.other, first, installed.key.candidate).pin.getOrElse(fail("the first generation is installed"))
    val life = installed.binding.indexed.get.incarnation
    val second = w.claimed()
    val rows = w.staged(second)
    val omitted = prepared(w, second, 1, omit = true)
    val before = seen(w.other, second, omitted.key.candidate)
    assertEquals((before.job, before.pin, before.life), (JobState.Running, Some(pin), life))
    assert(w.switching.complete(second, rows, omitted))
    val after = seen(w.other, second, omitted.key.candidate)
    assertEquals((after.job, after.pointer, after.staged, after.pin, after.heads), (JobState.Complete, Some(omitted.key.candidate), false, None, before.heads))
    assertEquals(after.receipt, Some(PiecesPreparationJournal.Receipt.NotIndexed(Some(Detached(life, Some(pin))), Incarnation(life.epoch + 1L, false))))
    assertEquals(after.life, Incarnation(life.epoch + 1L, false))
    val third = w.claimed()
    val fitting = { w.staged(third); prepared(w, third, 1, omit = false) }
    assert(w.switching.complete(third, new SyntheticRows(third, 1, 1, 3), fitting))
    val last = seen(w.other, third, fitting.key.candidate)
    assertEquals((last.job, last.pointer, last.receipt.isEmpty, last.pin.map(_.version)), (JobState.Complete, Some(fitting.key.candidate), false, fitting.version))
  }}

  /** A storage over an engine whose units last [[Short]] and whose statements pass through a proxy, with the dark
    * entry over it: another process than `w`'s, whose block the case can hold or lose. */
  private def troubled(fixture: ClickHouseFixture): (ClickHousePiecesSwitch, UnitGate, FaultProxy, ClickHouseStorage) = {
    val (engine, proxy) = clockedProxy(fixture, Short, subject = true)
    val gate = new UnitGate
    val storage = fixture.storage(engine, config, fixture.limits, gate)
    (new ClickHousePiecesSwitch(storage, new ClickHouseSearchUnits(storage, catalog.preferred)), gate, proxy, storage)
  }
  private def arming(gate: UnitGate)(arm: => Unit): Unit = gate.before = name => if (name == Units.PublishSwitch) { clock.held(); arm }

  /** Hold the original request and every retransmission before they reach the server. The writer loses each
    * answer at the actual transport wait; the case can release the original once and observe its real answer. */
  private final class SwitchRequests {
    private val first = new CompletableFuture[(Wire, WireRequest)]()
    private val discard = new CountDownLatch(1)
    private val tokens = new ConcurrentLinkedQueue[String]()
    private val differentBlock = new AtomicBoolean(false)
    @volatile private var hold = false
    def arm(): Unit = hold = true
    private def token(request: WireRequest): String = request.query.toMap.apply("insert_deduplication_token")
    def wrap(wire: Wire): Wire = new Wire {
      def send(request: WireRequest): WireAnswer = if (hold && ClickHouseFixture.named(request) == "block") {
        tokens.add(token(request))
        // The token names a slot; a different switch against the same head still uses that token.
        if (!first.complete(wire -> request) && !java.util.Arrays.equals(first.join()._2.body, request.body))
          differentBlock.set(true)
        discard.await(request.within.toNanos, TimeUnit.NANOSECONDS)
        throw WireLost(WireLost.Reason.Deadline)
      } else wire.send(request)
    }
    private def original = first.get(UploadHooks.patience.toSeconds, TimeUnit.SECONDS)
    def awaitOriginal(product: java.util.concurrent.Future[?]): Unit = ClickHouseFixture.arriving(first.isDone, product, munitTimeout)
    def assertOnlyOriginalBlock(): Unit = {
      assertEquals(tokens.asScala.toSet, Set(token(original._2)))
      assert(!differentBlock.get(), "held requests included a different block, not just retransmissions")
    }
    def release(): WireAnswer = {
      val (wire, request) = original
      assertOnlyOriginalBlock()
      wire.send(request)
    }
    def abandon(): Unit = discard.countDown()
    def resume(): Unit = { hold = false; abandon() }
  }
  private def heldSwitch(fixture: ClickHouseFixture, requests: SwitchRequests): (ClickHousePiecesSwitch, UnitGate) = {
    val engine = fixture.over(wire => clock.wrap(subject = true)(requests.wrap(wire)), Short)
    val gate = new UnitGate
    val storage = fixture.storage(engine, config, fixture.limits, gate)
    (new ClickHousePiecesSwitch(storage, new ClickHouseSearchUnits(storage, catalog.preferred)), gate)
  }
  // ClickHouse's violated-constraint exception code. The test does not interpret the reply's body.
  private val constraintViolation = "469"

  test("a switch whose block landed while its answer and its repeat were lost: the caller's unknown outcome is resolved by a fresh readback of the exact committed tuple as success, with no second block") { ClickHouseFixture { fixture =>
    val w = world(fixture)
    val claim = w.claimed()
    val rows = w.staged(claim)
    val attempt = prepared(w, claim, 1, omit = false)
    val (entry, gate, proxy, _) = troubled(fixture)
    val (landed, parked, open) = (new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1))
    arming(gate) { proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => landed.countDown())); proxy.arm(FaultProxy.commit, Fault.Pause(parked, open)) }
    val (_, pending) = UploadHooks.started("lost-acknowledgement")(tried(entry.complete(claim, rows, attempt)))
    try {
      ClickHouseFixture.arriving(landed, pending, munitTimeout)
      val slotsAtLanding = slots(fixture)
      val (answer, elapsed) = timed(ClickHouseFixture.ended(pending, munitTimeout))
      val after = seen(w.other, claim, attempt.key.candidate)
      assertEquals((answer, slots(fixture), after.job, after.pointer, after.receipt.nonEmpty, after.pin.nonEmpty), (Right(true), slotsAtLanding, JobState.Complete, Some(attempt.key.candidate), true, true))
      println(s"chronicle-clickhouse time: a lost acknowledgement of the dark completion resolved by readback: told at the unit's ${Short.duration} deadline, answered $elapsed ms after the block landed (load $load)")
    } finally open.countDown()
    assertEquals(proxy.unused, 0)
  }}

  test("a switch whose block never reached the server, its caller told an unknown outcome at the deadline: the unchanged Running tuple leaves OutcomeUnknown standing, and the delayed block, let through after the deadline, is refused: nothing of the attempt appears") { ClickHouseFixture { fixture =>
    val w = bounded(fixture)
    val claim = w.claimed()
    val rows = w.staged(claim)
    val attempt = prepared(w, claim, 1, omit = false)
    val before = seen(w.other, claim, attempt.key.candidate)
    val requests = new SwitchRequests
    val (entry, gate) = heldSwitch(fixture, requests)
    arming(gate)(requests.arm())
    val (_, pending) = UploadHooks.started("block-in-flight")(tried(entry.complete(claim, rows, attempt)))
    try {
      requests.awaitOriginal(pending)
      assertEquals(ClickHouseFixture.ended(pending, munitTimeout), Left(StorageFailureClass.OutcomeUnknown))
      assertEquals(seen(w.other, claim, attempt.key.candidate), before)
      assertEquals(requests.release().exceptionCode, Some(constraintViolation))
      assertEquals(seen(w.other, claim, attempt.key.candidate), before)
    } finally requests.abandon()
  }}

  private val mixedEvidence = "a switch whose block never reached the server, while the job ended Failed beside it: mixed evidence is neither success nor conflict, the unknown outcome stands, and nothing of the attempt appears"
  test(mixedEvidence)(ClickHouseFixture(mixed(_, delayed = false)))
  test(s"$mixedEvidence: its claim took longer than the short unit lasts")(ClickHouseFixture(mixed(_, delayed = true)))

  private def mixed(fixture: ClickHouseFixture, delayed: Boolean): Unit = {
    // The world's work runs under the store's ordinary limits; the case relies on no block being refused for its age.
    val w = world(fixture)
    // With `delayed`, the claim's unit takes longer than the short unit lasts, as a slow disk or a cold JVM would.
    val slow = new AtomicBoolean(!delayed)
    w.gate.inside = name => if (name == Units.Claim && slow.compareAndSet(false, true)) Thread.sleep(Short.duration.toMillis + 500)
    val claim = w.claimed()
    assert(slow.get(), "the claim took longer than the short unit lasts")
    val rows = w.staged(claim)
    val attempt = prepared(w, claim, 1, omit = false)
    val (entry, gate, proxy, _) = troubled(fixture)
    val (parked, open) = (new CountDownLatch(1), new CountDownLatch(1))
    arming(gate)(proxy.arm(FaultProxy.commit, Fault.Pause(parked, open)))
    val (_, pending) = UploadHooks.started("block-in-flight")(tried(entry.complete(claim, rows, attempt)))
    try {
      ClickHouseFixture.arriving(parked, pending, munitTimeout)
      val job = jobOf(w.storage, claim.jobId)
      w.storage.writing(view => JobRows.put(view, job.copy(state = JobState.Failed, until = None)))
      assertEquals(ClickHouseFixture.ended(pending, munitTimeout), Left(StorageFailureClass.OutcomeUnknown))
    } finally open.countDown()
    val after = seen(w.other, claim, attempt.key.candidate)
    assertEquals((after.job, after.pointer, after.receipt, after.pin), (JobState.Failed, None, None, None))
  }

  private def measured(name: String)(run: ClickHouseFixture => Unit): Unit = {
    val host = load
    val (_, elapsed) = timed(ClickHouseFixture(run))
    println(s"chronicle-clickhouse time: $name: $elapsed ms (load $host)")
  }

  private def history(on: ClickHouseSearchUnits, key: Key): Vector[Attempt] =
    on.readSnapshot((view, _, _, _) => ClickHousePiecesJournal.read(view).history(key))

  private def installed(on: ClickHouseSearchUnits, claim: Claim, key: Key): Seen = {
    val after = seen(on, claim, key.candidate)
    val pin = after.pin.getOrElse(fail("the committed generation must have a pin"))
    val receipt = Receipt.Installed(pin)
    assertEquals((after.job, after.pointer, after.staged, after.receipt), (JobState.Complete, Some(key.candidate), false, Some(receipt)))
    assertEquals(history(on, key).flatMap(_.receipt), Vector(receipt))
    after
  }

  test("a held switch block can land after an unknown outcome; a fresh snapshot after it lands confirms the exact receipt") {
    val requests = new SwitchRequests
    measured("late switch landing") { fixture =>
      // The writer's reply is bounded by Short, but the table was opened with the longer server bound.
      val w = world(fixture)
      val claim = w.claimed()
      val rows = w.staged(claim)
      val attempt = prepared(w, claim, 1, omit = false)
      val before = seen(w.other, claim, attempt.key.candidate)
      val slotsBefore = slots(fixture)
      val (entry, gate) = heldSwitch(fixture, requests)
      arming(gate)(requests.arm())
      val (_, pending) = UploadHooks.started("late-switch")(tried(entry.complete(claim, rows, attempt)))
      try {
        requests.awaitOriginal(pending)
        assertEquals(ClickHouseFixture.ended(pending, munitTimeout), Left(StorageFailureClass.OutcomeUnknown))
        assertEquals(seen(w.other, claim, attempt.key.candidate), before)
        assertEquals(slots(fixture), slotsBefore)
        val answer = requests.release()
        assertEquals((answer.status, answer.exceptionCode), (200, None))
        val after = installed(w.other, claim, attempt.key)
        assertEquals(after.pin.map(_.version), attempt.version)
        assertEquals(after.life, attempt.binding.indexed.get.incarnation)
        assertEquals(history(w.other, attempt.key), Vector(attempt.copy(receipt = after.receipt)))
        // Abandon all other attempts. They carry the same block and token; once the successor is visible,
        // the server also rejects a later evaluation against the old predecessor head.
      } finally requests.abandon()
    }
    // Check once the writer has closed, including any requests held after release.
    requests.assertOnlyOriginalBlock()
  }

  test("runtime registration loss proves the switch absent: conflict on the unchanged tuple, then one install") {
    measured("unavailable switch and retry") { fixture =>
      val w = world(fixture)
      val claim = w.claimed()
      val rows = w.staged(claim)
      val attempt = prepared(w, claim, 1, omit = false)
      val before = seen(w.other, claim, attempt.key.candidate)
      val slotsBefore = slots(fixture)
      val unclassified = StorageFailure(StorageFailureClass.Unavailable, None, new java.io.IOException("callback unavailable"))
      w.switchReturning = () => throw unclassified
      assert(raised(w.switching.complete(claim, rows, attempt)) eq unclassified)
      assertEquals(seen(w.other, claim, attempt.key.candidate), before)
      w.switchReturning = () => ()
      // A server restart forgets this registration. Reproduce the registration loss on this case's owned database.
      w.switchOpened = _ => fixture.db.command("TRUNCATE TABLE incarnation")
      val error = raised(w.switching.complete(claim, rows, attempt))
      assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.ConflictWithWriter))
      assertEquals(StorageFailure.classOf(error.getCause), Some(StorageFailureClass.Unavailable))
      StorageFailure.reported(error.getCause) match {
        case native: ClickHouseFailure => assertEquals(native.kind, ClickHouseFailure.Kind.Unavailable)
        case other => fail(s"expected the runtime's refusal, got ${other.getClass.getName}")
      }
      assertEquals(seen(w.other, claim, attempt.key.candidate), before)
      assertEquals(slots(fixture), slotsBefore)
      w.switchOpened = _ => ()
      assert(w.switching.complete(claim, rows, attempt))
      val receipt = installed(w.other, claim, attempt.key).receipt
      assertEquals(history(w.other, attempt.key), Vector(attempt.copy(receipt = receipt)))
      assertEquals(slots(fixture), slotsBefore + 1)
    }
  }

  /** The reclaim case's scenario. The worker claims, stages and prepares on the world's storage, whose units last as
    * long as the store's ordinary ones; only the switch, which the case holds, is sent by a storage over an engine
    * whose units last [[ReclaimShort]], and so is the failure record. With `delayed`, the first unit of that name that the
    * worker opens before its switch takes longer than the short unit lasts; with `slowly`, every unit before the switch
    * takes 1.5 s: under the short duration, and together above ten seconds. */
  private def reclaiming(delayed: Option[String], slowly: Boolean = false, lateReads: Boolean = false): Unit = {
    measured("worker reclaim after unknown switch") { fixture =>
      val w = world(fixture)
      val queued = w.storage.ingest(owner, PublicationFixtures.request(PublicationFixtures.passages(1), Some(identity())))
      val requests = new SwitchRequests
      val engine = fixture.over(wire => clock.wrap(subject = true)(requests.wrap(wire)), ReclaimShort)
      clock.under = Some(ReclaimShort.duration)
      val gate = new UnitGate
      val storage = ClickHouseStorage.withHeadWrites(engine, config, catalog, global, fixture.limits, gate, None, () => ())
      def worker(archive: SessionArchive): Worker = new Worker(archive, new PublicationFixtures.Scripted, new PublicationFixtures.Vectors,
        config, catalog, ModelAdmission.make(config.indexing).unsafeRunSync(), new WorkerLog().logger,
        ModelFixtures.failureBackoff, ModelFixtures.snapshots)
      val failureQueued = new CountDownLatch(1)
      val failureOpened = new CountDownLatch(1)
      var offered = Option.empty[Claim]
      var answer = Option.empty[Either[StorageFailureClass, Boolean]]
      arming(gate) {
        // The model and preparation already ran. Arm a six-second lease by the same renewal the worker uses.
        assert(w.storage.renew(offered.get, reclaimLease.toSeconds.toInt))
        requests.arm()
      }
      gate.inside = name => if (name == Units.Fail) failureOpened.countDown()
      val slow = new AtomicBoolean(false)
      val lagging = new AtomicBoolean(slowly)
      w.gate.inside = name => {
        if (delayed.contains(name) && slow.compareAndSet(false, true)) Thread.sleep(ReclaimShort.duration.toMillis + 500)
        if (lagging.get) Thread.sleep(1500)
      }
      val entry = new ClickHousePiecesSwitch(storage, new ClickHouseSearchUnits(storage, catalog.preferred))
      val interrupted = new ForwardingArchive(w.storage) {
        override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = {
          assertEquals(offered, None)
          offered = Some(claim)
          // The claim's staging and preparation are the world's: its storage stops at the switch, as `staged` does.
          w.gate.before = name => if (name == Units.PublishSwitch) throw StorageFailure(StorageFailureClass.Unavailable, None, new java.io.IOException("synthetic"))
          try assertEquals(tried(w.storage.publishWithPieces(claim, rows)), Left(StorageFailureClass.Unavailable)) finally { w.gate.before = _ => (); lagging.set(false) }
          val attempt = history(w.other, Key(claim.sessionId, w.staging(claim).generation)).last
          try {
            val result = entry.complete(claim, rows, attempt)
            answer = Some(Right(result))
            result
          } catch {
            case error: StorageFailure => answer = Some(Left(error.failureClass)); throw error
          }
        }
        override def fail(claim: Claim, code: String, stage: IndexingStage): Unit = {
          assertEquals(stage, IndexingStage.Publication)
          failureQueued.countDown()
          storage.fail(claim, code, stage)
        }
      }
      val (_, pending) = UploadHooks.started("worker-switch-in-flight")(worker(interrupted).once.unsafeRunSync())
      try {
        requests.awaitOriginal(pending)
        ClickHouseFixture.arriving(failureQueued, pending, munitTimeout)
        if (lateReads) {
          // The honest reads after the unknown switch take as long as the lease leaves them beyond the suite's short
          // unit, as a slow disk or a loaded host would.
          val from = System.nanoTime()
          Thread.sleep((reclaimLease - Short.duration).toMillis)
          assert(System.nanoTime() - from >= (reclaimLease - Short.duration).toNanos, "the reads after the unknown switch lagged")
        }
        assertEquals(answer, Some(Left(StorageFailureClass.OutcomeUnknown)))
        val claim = offered.get
        assertEquals(claim.jobId, queued.jobId)
        val key = Key(claim.sessionId, w.staging(claim).generation)
        val first = seen(w.other, claim, key.candidate)
        assertEquals(history(w.other, key).last.state, State.Sealed)
        assertEquals((first.job, first.pointer, first.staged, first.receipt, first.pin), (JobState.Running, None, true, None, None))
        val end = ClickHouseJobTimes.leaseMillis(jobOf(w.storage, claim.jobId).until.get)
        assert(serverNow(fixture) < end)
        assertEquals(w.storage.claim(w.storage.knownProfiles, ClaimScope.Owner(owner), 300), None)
        assert(UploadHooks.await(serverNow(fixture) > end), "the original lease expired on the store clock")
        assertEquals(failureOpened.getCount, 1L)
        assertEquals(seen(w.other, claim, key.candidate), first)
        var reclaimed = Vector.empty[Claim]
        val reopened = new ForwardingArchive(w.storage) {
          override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = {
            reclaimed :+= claim
            w.storage.publishWithPieces(claim, rows)
          }
        }
        assert(worker(reopened).once.unsafeRunSync())
        assertEquals(reclaimed.map(_.jobId), Vector(claim.jobId))
        val next = reclaimed.head
        assert(next.fence > claim.fence)
        val generation = w.pointer(next).getOrElse(fail("the reclaimed job did not publish"))
        val receipt = installed(w.other, next, Key(next.sessionId, generation)).receipt
        assert(!worker(reopened).once.unsafeRunSync())
        assertEquals(reclaimed, Vector(next))
        // The original request now has neither its lease nor its predecessor head. Let this engine settle
        // its writer so the queued failure record runs under the old fence, too.
        assertEquals(requests.release().exceptionCode, Some(constraintViolation))
        requests.resume()
        assert(ClickHouseFixture.ended(pending, munitTimeout))
        assertEquals(failureOpened.getCount, 0L)
        assertEquals(installed(w.other, next, Key(next.sessionId, generation)).receipt, receipt)
        if (generation != key.candidate) assert(history(w.other, key).forall(_.receipt.isEmpty))
      } finally requests.resume()
    }
  }

  test(reclaimCase)(reclaiming(None))
  test(s"$reclaimCase: its claim took longer than the short unit lasts")(reclaiming(Some(Units.Claim)))
  test(s"$reclaimCase: every unit before its switch took 1.5 s")(reclaiming(None, slowly = true))
  test(s"$reclaimCase: its preparation took longer than the short unit lasts")(reclaiming(Some(ClickHousePiecesPreparation.Checkpoint)))
  test(s"$reclaimCase: its reads after the unknown switch lagged by what the lease leaves beyond the suite's short unit")(reclaiming(None, lateReads = true))

  /** The lease `reclaiming` renews before its held switch. */
  private val reclaimLease = 6.seconds
  private val leaseWindow = 6000L
  private def expiring(w: World, claim: Claim): Long = {
    val job = jobOf(w.storage, claim.jobId)
    w.storage.writing { view =>
      val end = view.stamp + leaseWindow
      JobRows.put(view, job.copy(until = Some(ClickHouseJobTimes.fromMillis(end))))
      end
    }
  }
  private def serverNow(fixture: ClickHouseFixture): Long = fixture.db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS stamp").head.whole("stamp")

  test("the sealed install probe refuses a lease that expired after opening without submitting a switch block") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val w = new World(fixture, engine, fixture.limits, Engines.Units)
    val claim = w.claimed()
    val rows = w.staged(claim)
    val attempt = prepared(w, claim, 1, omit = false)
    val before = seen(w.other, claim, attempt.key.candidate)
    val end = expiring(w, claim)
    w.switchOpened = view => {
      assert(view.stamp < end, "the switch opened while the lease was valid")
      Thread.sleep(leaseWindow + 1000L)
      assert(serverNow(fixture) > end, "the lease ended on the server before probing")
    }
    val sent = wire.requests.size
    val answer = tried(w.switching.complete(claim, rows, attempt))
    val submitted = wire.requests.drop(sent).count(ClickHouseFixture.named(_) == "block")
    assertEquals((answer, submitted), (Left(StorageFailureClass.ConflictWithWriter), 0))
    assertEquals(seen(w.other, claim, attempt.key.candidate), before)
  }}

  test("a lease that ends after the install probe leaves nothing of the attempt: the server rejects the switch block, the entry answers false, and a fresh handle sees a Running job, no pointer, no receipt and no head") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val w = new World(fixture, engine, fixture.limits, Engines.Units)
    val claim = w.claimed()
    val rows = w.staged(claim)
    val attempt = prepared(w, claim, 1, omit = false)
    val before = seen(w.other, claim, attempt.key.candidate)
    val end = expiring(w, claim)
    val reached = new java.util.concurrent.atomic.AtomicBoolean(false)
    w.switchOpened = view => assert(view.stamp < end, "the switch's unit was opened with the lease valid")
    w.switchReturning = () => {
      assert(serverNow(fixture) < end, "the switch decided while the lease was valid")
      reached.set(true)
      Thread.sleep(leaseWindow + 1000L)
      assert(serverNow(fixture) > end, "the lease ended on the server before commit")
    }
    val sent = wire.requests.size
    assertEquals(tried(w.switching.complete(claim, rows, attempt)), Right(false))
    assert(reached.get, "the switch returned from its work before the commit fence")
    assertEquals(wire.requests.drop(sent).count(ClickHouseFixture.named(_) == "block"), 1)
    assertEquals(seen(w.other, claim, attempt.key.candidate), before)
  }}

  test("the combined block of the legacy switch and the index's install over the row bound of a unit is refused whole, UnitTooLarge, with no committed prefix, where the legacy switch alone fits the same bound") { ClickHouseFixture { fixture =>
    val versions = {
      val measured = world(fixture)
      val claim = measured.claimed()
      val rows = measured.staged(claim)
      assert(measured.switching.complete(claim, rows, prepared(measured, claim, 1, omit = false)))
      blockOf(fixture, claim)._2.values.map(_.size).sum + 1
    }
    val bound = versions - 1
    println(s"chronicle-clickhouse cost: the combined switch block of one piece is $versions row versions with its header; refused whole at a unit bound of $bound rows")
    val w = world(fixture)
    val claim = w.claimed()
    val rows = w.staged(claim)
    val attempt = prepared(w, claim, 1, omit = false)
    val before = seen(w.other, claim, attempt.key.candidate)
    // Another process whose units hold one row version fewer than the combined switch needs.
    val (engine, limits) = fixture.configured(config => config.copy(units = config.units.copy(rows = bound)))
    val scaled = fixture.storage(engine, config, limits)
    val entry = new ClickHousePiecesSwitch(scaled, new ClickHouseSearchUnits(scaled, catalog.preferred))
    assertEquals(tried(entry.complete(claim, rows, attempt)), Left(StorageFailureClass.UnitTooLarge))
    assertEquals(seen(w.other, claim, attempt.key.candidate), before)
    assert(scaled.publishProblems(claim, rows), s"the legacy switch alone fits $bound rows")
    assertEquals(seen(w.other, claim, attempt.key.candidate).job, JobState.Complete)
  }}
}

/** Times the units that engines send over wires, for the cases whose short unit duration is a measured value: a unit
  * runs from its opening read to the end of the last statement that started before the next opening read of the same
  * wire (the units of one wire run one after another in those cases). On a wire that carries a case's held unit
  * (`subject`), the first unit that opens after each [[held]] mark is that held unit and is not reported. */
private[clickhouse] final class UnitClock {
  private final case class Statement(opening: Boolean, start: Long, end: Long)
  private final class Timed(val subject: Boolean) {
    val statements = new java.util.concurrent.ConcurrentLinkedQueue[Statement]
  }
  private val wires = new java.util.concurrent.CopyOnWriteArrayList[Timed]
  private val marks = new java.util.concurrent.CopyOnWriteArrayList[java.lang.Long]
  /** The short unit of the case's clocked engines, where it is not its suite's. */
  @volatile var under: Option[scala.concurrent.duration.FiniteDuration] = None
  def wrap(subject: Boolean)(inner: Wire): Wire = {
    val timed = new Timed(subject)
    wires.add(timed)
    new Wire {
      def send(request: WireRequest): WireAnswer = {
        val opening = ClickHouseFixture.named(request) == "opening read"
        val start = System.nanoTime()
        try inner.send(request) finally timed.statements.add(Statement(opening, start, System.nanoTime()))
      }
    }
  }
  /** The case's held unit is about to open: its opening read is the next one of its wire. */
  def held(): Unit = { marks.add(System.nanoTime()); () }
  /** The completed time in milliseconds of every unit of these wires but the held ones, in the order they opened. */
  def honest: Vector[Long] = {
    import scala.jdk.CollectionConverters.*
    val at = marks.asScala.toVector.map(_.longValue)
    wires.asScala.toVector.flatMap { timed =>
      val all = timed.statements.asScala.toVector.sortBy(_.start)
      val openings = all.filter(_.opening).map(_.start)
      val held = if (!timed.subject) Set.empty[Long] else at.flatMap(mark => openings.find(_ >= mark)).toSet
      openings.filterNot(held).map { start =>
        val next = openings.find(_ > start).getOrElse(Long.MaxValue)
        start -> (all.filter(s => s.start >= start && s.start < next).map(_.end).max - start)
      }
    }.sortBy(_._1).map(_._2 / 1000000L)
  }
  def report(name: String, duration: scala.concurrent.duration.FiniteDuration): Unit = if (!marks.isEmpty) {
    val times = honest
    val load = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    println(s"chronicle-clickhouse short units: $name: ${times.size} honest units under ${under.getOrElse(duration)}, largest ${times.maxOption.getOrElse(0L)} ms; " +
      s"slowest ${times.sorted.reverse.take(5).mkString(" ")} ms (load $load)")
  }
}

/** A suite whose cases time the honest units that run under their short unit duration: a clock for each case, reported
  * after it, and the proxies its clocked engines run over, closed after the case's fixture. */
private[clickhouse] trait ShortUnitsClocked extends munit.FunSuite {
  /** The suite's short unit duration. */
  protected def shortUnits: scala.concurrent.duration.FiniteDuration
  @volatile protected var clock = new UnitClock
  private val opened = new java.util.concurrent.ConcurrentLinkedQueue[FaultProxy]
  override def beforeEach(context: BeforeEach): Unit = { super.beforeEach(context); clock = new UnitClock }
  override def afterEach(context: AfterEach): Unit =
    try clock.report(context.test.name, shortUnits) finally { while (!opened.isEmpty) opened.poll().close(); super.afterEach(context) }
  /** What `ClickHouseFixture.proxied` gives, over a wire the case's clock times. */
  protected def clockedProxy(fixture: ClickHouseFixture, units: ponygirls.clickhouse.UnitLimits, subject: Boolean): (ponygirls.clickhouse.ClickHouseEngine, FaultProxy) = {
    val proxy = new FaultProxy(fixture.db.server.uri)
    opened.add(proxy)
    fixture.over(_ => clock.wrap(subject)(fixture.db.wire(proxy.uri)), units) -> proxy
  }
}
