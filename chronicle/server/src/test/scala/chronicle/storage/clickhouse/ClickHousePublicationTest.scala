package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PublicationFixtures.*
import chronicle.api.*
import io.circe.Json
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}
import ponygirls.clickhouse.{Engines, Fault, FaultProxy, Wire, WireAnswer, WireRequest, WriteView}
import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scala.concurrent.duration.*

/** A wire that holds the next statement of the name `held` ([[ClickHouseFixture.named]]) until it is let go: a
  * case's place inside a unit that only reads, between two of its statements. */
private[clickhouse] final class HeldStatement(inner: Wire) extends Wire {
  @volatile var held = Option.empty[String]
  val (reached, release) = (new CountDownLatch(1), new CountDownLatch(1))
  def send(request: WireRequest): WireAnswer = {
    if (held.contains(ClickHouseFixture.named(request))) { held = None; reached.countDown(); Engines.await(release) }
    inner.send(request)
  }
}
/** A seam that counts what each unit of the names it is told changes: the rows it puts and deletes. */
private[clickhouse] final class CountedUnits(names: Set[String]) extends UnitSeam {
  val changes = new java.util.concurrent.ConcurrentLinkedQueue[(String, Int)]
  def unit[A](name: String, work: WriteView => A): WriteView => A = if (!names(name)) work else view => {
    val counted = new CountingView(view)
    val answer = work(counted)
    changes.add(name -> counted.changes)
    answer
  }
  def left(name: String): Unit = ()
}

/** A call of `publishProblems` as another process makes it, on a storage over an engine of its own, whose `nth` unit
  * of the name `unit` is held before it opens until the case lets it go: the place between what a call formed and
  * staged and the unit that records it. */
private[clickhouse] final class HeldCall(fixture: ClickHouseFixture, config: Config, unit: String, nth: Int = 1) {
  private val gate = new UnitGate
  val storage: ClickHouseStorage = fixture.storage(fixture.engine(), config, fixture.limits, gate)
  private val (reached, release, seen) = (new CountDownLatch(1), new CountDownLatch(1), new AtomicInteger(0))
  gate.before = name => if (name == unit && seen.incrementAndGet() == nth) { reached.countDown(); Engines.await(release) }
  private var task = Option.empty[java.util.concurrent.Future[Either[String, Boolean]]]
  /** Starts the call and returns once it has come to the held unit. */
  def start(name: String, claim: Claim, rows: ProblemRows): Unit = {
    task = Some(UploadHooks.started(name)(HeldCall.answer(storage.publishProblems(claim, rows)))._2)
    Engines.await(reached)
  }
  /** Lets the held unit go: what the call answers. */
  def answered(): Either[String, Boolean] = {
    release.countDown()
    try task.getOrElse(throw new IllegalStateException("the call was not started")).get(60, java.util.concurrent.TimeUnit.SECONDS) catch { case failed: java.util.concurrent.ExecutionException => throw failed.getCause }
  }
  /** The call ended, whatever became of its case: no thread of it is left in a unit. */
  def end(): Unit = { release.countDown(); task.foreach(of => try { of.get(60, java.util.concurrent.TimeUnit.SECONDS); () } catch { case _: Exception => () }) }
}
private[clickhouse] object HeldCall {
  /** What a call answered: its answer, or the code of the refusal or the class of the store's failure it ended with. */
  def answer(call: => Boolean): Either[String, Boolean] = try Right(call) catch {
    case refused: DomainError => Left(refused.code)
    case error: Throwable if StorageFailure.classOf(error).nonEmpty => Left(StorageFailure.classOf(error).get.toString)
  }
}
/** Two calls of one claim that overlap: the first is held before the `held`th unit of a name; then, with `discards`,
  * embedding parts of the claim are discarded, and a second call runs up to its first unit of the name `second`.
  * `prior`: before both, a publication of the claim recorded every part and stopped at its switch, and embedding
  * parts were discarded, so that the first call begins with the removal of the discarded pieces. `tables`: the
  * staged tables of the rows that the first call's held unit would record. */
private[clickhouse] final case class Overlap(place: String, prior: Boolean, held: (String, Int), discards: Boolean, second: String, tables: List[String])

/** Publications on the ClickHouse storage (slice A3 of the design): what the contract suites cannot arrange on this
  * store, and what only this store has. Two engines on one database are two processes that publish one job: one
  * publishes, the other is refused for the other writer and finds the job published; a switch whose outcome is
  * unknown is whole or absent, and the claim made again finds which; a part whose rows were staged when the server
  * went away is named by nothing, and the next attempt stages it again; a claim that lost its job publishes nothing,
  * wherever its publication stands; a reader's answer is of one state while a generation is retired beside it; the
  * maintenance deletes in bounded units what no run continues and no reader reads, and nothing else. An incremental
  * version, discarded embedding parts and the published lineage's precedence are held here as well, where the
  * contract's case of each needs a part of the store that is not built (`StorePart.Accounts`) or a last phase,
  * which this store does not have. A publication is the worker's: its accepted work replayed as rows. Two calls of
  * one claim that overlap, which no caller makes today, are held too: a unit of a publication writes only on the
  * staged generation as its call holds it. So are the two answers of a switch that no contract case reaches on this
  * store (a published generation of a newer revision; a parent that is no longer published), and that what a
  * generation holds is read the same whatever strictness the server's profile gives a join. */
final class ClickHousePublicationTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ChronicleKinds.*
  import GenerationRows.Kind as RowKind
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  private val profiles: Set[String] = IndexProfileCatalog.current(config).knownProfiles
  private def owned(storage: ClickHouseStorage, owner: String = "a"): Option[Claim] = storage.claim(profiles, ClaimScope.Owner(owner), 300)
  private def worker(archive: SessionArchive, of: Config, model: ProblemPassageAnnotator, embedder: Embedder = new Vectors): Worker = ModelFixtures.worker(archive, model, embedder, of, new WorkerLog().logger)
  private def once(archive: SessionArchive, of: Config = config, model: ProblemPassageAnnotator = new Scripted, embedder: Embedder = new Vectors): Boolean = worker(archive, of, model, embedder).once.unsafeRunSync()
  private def drain(archive: SessionArchive, of: Config = config, model: ProblemPassageAnnotator = new Scripted): Unit = while (once(archive, of, model)) {}
  private def tried[A](body: => A): Either[StorageFailureClass, A] = try Right(body) catch { case error: Throwable if StorageFailure.classOf(error).nonEmpty => Left(StorageFailure.classOf(error).get) }
  private def gated(fixture: ClickHouseFixture, engine: ponygirls.clickhouse.ClickHouseEngine): (ClickHouseStorage, UnitGate) = { val gate = new UnitGate; fixture.storage(engine, config, fixture.limits, gate) -> gate }
  /** One attempt of a worker over `storage` at the one job that waits, up to its publication, which `publish` makes
    * in the worker's place with the claim and the rows the worker gives its archive; the worker is then told that
    * nothing was published by its call. What `publish` throws fails the case. */
  private def publishing(storage: ClickHouseStorage, model: ProblemPassageAnnotator = new Scripted)(publish: (Claim, ProblemRows) => Unit): Unit = {
    val (failed, calls) = (new AtomicReference[Throwable], new AtomicInteger(0))
    val archive = new ForwardingArchive(storage) {
      override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = { if (calls.getAndIncrement() == 0) try publish(claim, rows) catch { case error: Throwable => failed.set(error) }; false }
    }
    assert(once(archive, config, model))
    Option(failed.get).foreach(error => throw error)
    assertEquals(calls.get, 1, "the worker published once")
  }
  /** An archive that records what each publication is asked of its rows. */
  private final class Asked(delegate: SessionArchive) extends ForwardingArchive(delegate) {
    val asked = mutable.ListBuffer.empty[List[String]]
    override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = {
      val steps = mutable.ListBuffer.empty[String]
      asked += Nil
      try delegate.publishProblems(claim, new ProblemRows {
        def parent: Option[PublicationParent] = rows.parent
        def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = { steps += s"passages from $from"; rows.passages(from)(write) }
        def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit = { steps += s"pieces from $from"; rows.pieces(from, stored)(write) }
      }) finally asked(asked.size - 1) = steps.toList
    }
  }
  private def rows(storage: ClickHouseStorage, kind: Kind): Vector[ponygirls.clickhouse.Row] = storage.reading(view => Users.rest(view, kind, view.range(kind.page()(None, Users.PageRows))))
  private def batches(storage: ClickHouseStorage): Vector[StoredBatch] = rows(storage, Batch).map(BatchRow.value)
  private def generations(storage: ClickHouseStorage, source: UUID): Vector[StoredGeneration] = rows(storage, Gen).map(GenRow.value).filter(_.source == source)
  private def stagings(storage: ClickHouseStorage): Vector[StoredStaging] = rows(storage, SGen).map(SGenRow.value)
  /** The rows of a staged table under stages that a recorded part of the storage's state names, and under stages
    * that none names: `column` of `ch.batch`, `s1` or, for the vectors, `s2`. */
  private def named(fixture: ClickHouseFixture, storage: ClickHouseStorage, table: String): (Long, Long) = {
    val names = batches(storage).flatMap(batch => List(batch.stage, batch.second)).filter(_.nonEmpty).toSet
    val staged = fixture.db.rows(s"SELECT stage, count() AS rows FROM $table GROUP BY stage").map(row => row.text("stage") -> row.whole("rows"))
    (staged.filter(found => names(found._1)).map(_._2).sum, staged.filterNot(found => names(found._1)).map(_._2).sum)
  }
  private def view(storage: ClickHouseStorage, session: UUID, reader: String = "a"): ContentView = storage.session(reader, session).view
  /** What a reader reads of the published generation of `session`, through every page. */
  private def read(storage: ClickHouseStorage, session: UUID, reader: String = "a"): Content = content(store(storage), reader, session, view(storage, session, reader))
  /** The same messages published whole for owner b, as a root: what any publication of them has to read as. */
  private def whole(storage: ClickHouseStorage, values: List[Message], of: Config = config): Content = {
    val receipt = storage.ingest("b", request(values)); drain(storage, of)
    read(storage, receipt.sessionId, "b")
  }

  for (horizon <- List(ProblemRows.metadataHorizonWindows, 2))
  test(s"an incremental generation reads as a full one (metadata horizon $horizon): each append's publication asks the models for the windows from its parent's cut on only and reads, through every page of passages, spans and chunks, as a root of the same revision does, from a root and from an incremental parent, where the open passage's metadata changes and after it closed; every earlier view reads as when it was published; the versions are of one lineage, and a later one stages the pieces it writes and no piece it shares") { ClickHouseFixture { fixture =>
    val of = config.copy(indexing = config.indexing.copy(metadataHorizonWindows = horizon))
    val storage = started(fixture, fixture.engine(), of); val reader = new ClickHouseStore(of, storage, () => storage); val model = new Scripted
    val revisions = List(long(150), long(260), long(300, 270))
    val first = storage.ingest("a", request(revisions.head)); drain(storage, of, model)
    val source = reader.headSnapshot("a", first.sessionId).source
    assertEquals(model.calls.get, windows(revisions.head))
    val views = mutable.ListBuffer(view(storage, first.sessionId) -> content(reader, "a", first.sessionId, view(storage, first.sessionId)))
    for ((values, revision) <- revisions.zipWithIndex.drop(1)) {
      val asked = model.calls.get
      val job = storage.ingest("a", request(values, Some(source), revision)).jobId; drain(storage, of, model)
      assertEquals(model.calls.get - asked, windows(values) - (windows(revisions(revision - 1)) - 1), "the windows from the parent's cut on")
      val published = view(storage, first.sessionId); val incremental = content(reader, "a", first.sessionId, published)
      assertEquals((published.revision, jobOf(storage, job).state), (revision + 1, JobState.Complete))
      val root = storage.ingest("b", request(values)); drain(storage, of)
      assertEquals(incremental, content(reader, "b", root.sessionId, view(storage, root.sessionId, "b")), s"revision ${revision + 1}")
      views += (published -> incremental)
    }
    views.foreach((pin, read) => assertEquals(content(reader, "a", first.sessionId, pin), read, s"the view of revision ${pin.revision}"))
    // One lineage, the root's, in versions 0, 1 and 2; a version's recorded parts add fewer pieces than it holds.
    val versions = generations(storage, first.sessionId).sortBy(_.version).toList
    assertEquals(versions.map(of => (of.version, of.lineage, of.published, of.revision)), List(0, 1, 2).map(version => (Option(version), versions.head.id, true, version + 1)))
    assertEquals(views.map(_._1.generationId).toList, versions.map(of => Option(of.id)))
    val rows = fixture.db.rows("SELECT stage, count() AS rows FROM ch_pieces GROUP BY stage").map(row => row.text("stage") -> row.whole("rows")).toMap
    val staged = batches(storage).filter(_.kind == RowKind.Piece).groupMapReduce(_.origin)(batch => rows(batch.stage))(_ + _)
    assertEquals(staged(versions.head.id), versions.head.pieces.toLong, "the root staged every piece it holds")
    // Under a horizon of two windows a version writes again the open passage's pieces of the last windows alone, and
    // stages fewer pieces than it holds; under the default horizon it writes every piece of that passage again while
    // the passage's metadata changes, and never more than it holds.
    versions.tail.foreach(of => assert(if (horizon == 2) staged(of.id) < of.pieces else staged(of.id) <= of.pieces, s"version ${of.version} staged ${staged(of.id)} of its ${of.pieces} pieces"))
    assertEquals((stagings(storage), store(storage).retirements), (Vector.empty, 0), "nothing is staged and an incremental switch leaves no retirement")
  }}

  test("two engines on one database publish one job: the engine whose switch read its head before the other published is refused for the other writer and nothing of its switch exists; made again it finds the job published and publishes nothing; the job is published once, whole") { ClickHouseFixture { fixture =>
    val first = started(fixture); val (second, gate) = gated(fixture, fixture.engine())
    val values = dense(100); val receipt = first.ingest("a", request(values))
    publishing(first) { (claim, rows) =>
      // The second engine stages every part and opens its switch; the first then publishes the same claim.
      val (reached, release) = (new CountDownLatch(1), new CountDownLatch(1))
      gate.inside = name => if (name == Units.PublishSwitch) { reached.countDown(); Engines.await(release) }
      val (_, pending) = UploadHooks.started("held-switch")(tried(second.publishProblems(claim, rows)))
      val before = try { Engines.await(reached); gate.inside = _ => (); assertEquals(tried(first.publishProblems(claim, rows)), Right(true)); slots(fixture) } finally release.countDown()
      assertEquals((UploadHooks.outcome(pending), slots(fixture)), (Left(StorageFailureClass.ConflictWithWriter), before))
      assertEquals((tried(second.publishProblems(claim, rows)), tried(first.publishProblems(claim, rows)), slots(fixture)), (Right(false), Right(false), before))
    }
    val published = generations(first, receipt.sessionId)
    assertEquals((published.map(of => (of.version, of.published)), jobOf(first, receipt.jobId).state, stagings(first), first.session("a", receipt.sessionId).indexedRevision),
      (Vector((Option(0), true)), JobState.Complete, Vector.empty, Option(1)))
    assertEquals(read(second, receipt.sessionId), whole(first, values))
  }}

  /** A started storage, a storage over an engine whose statements pass through a proxy and whose units last two
    * seconds, with its gate, and what a publication of `values` reads as. */
  private def doubted(fixture: ClickHouseFixture, values: List[Message]): (ClickHouseStorage, ClickHouseStorage, UnitGate, FaultProxy, Content) = {
    val steady = started(fixture)
    val (engine, proxy) = fixture.proxied(Engines.Units.copy(duration = 2.seconds))
    val (storage, gate) = gated(fixture, engine)
    (steady, storage, gate, proxy, whole(steady, values))
  }
  private def published(steady: ClickHouseStorage, session: UUID, job: UUID): (Option[Int], JobState, Int, Int) =
    (steady.session("a", session).indexedRevision, jobOf(steady, job).state, generations(steady, session).count(_.published), stagings(steady).count(_.source == session))
  test("a switch whose block landed while its answer was lost, the server away beyond the unit's deadline, is told an unknown outcome and is found published, whole: the generation, the source's view and the job Complete, nothing staged; the claim made again publishes nothing more and writes no block") { ClickHouseFixture { fixture =>
    val values = dense(70); val (steady, storage, gate, proxy, expected) = doubted(fixture, values)
    val receipt = steady.ingest("a", request(values))
    publishing(steady) { (claim, rows) =>
      val killed = new CountDownLatch(1)
      gate.before = name => if (name == Units.PublishSwitch) proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { fixture.db.server.kill(); killed.countDown() }))
      val (_, pending) = UploadHooks.started("switch-in-doubt")(tried(storage.publishProblems(claim, rows)))
      Engines.await(killed); gate.before = _ => ()
      assertEquals(UploadHooks.outcome(pending), Left(StorageFailureClass.OutcomeUnknown))
      fixture.db.server.start()
      assertEquals(published(steady, receipt.sessionId, receipt.jobId), (Option(1), JobState.Complete, 1, 0))
      val before = slots(fixture)
      assertEquals((tried(storage.publishProblems(claim, rows)), slots(fixture), proxy.unused), (Right(false), before, 0), "the claim made again finds the job published")
    }
    assertEquals(read(steady, receipt.sessionId), expected)
  }}
  test("a switch whose block never reached the server, which went away while the block was on its way, is told an unknown outcome and is found absent: no generation is published, the job is Running under its claim and every part is still staged for its run; the claim made again switches to that generation, whole") { ClickHouseFixture { fixture =>
    val values = dense(70); val (steady, storage, gate, proxy, expected) = doubted(fixture, values)
    val receipt = steady.ingest("a", request(values))
    publishing(steady) { (claim, rows) =>
      val (parked, open) = (new CountDownLatch(1), new CountDownLatch(1))
      gate.before = name => if (name == Units.PublishSwitch) proxy.arm(FaultProxy.commit, Fault.Pause(parked, open))
      val (_, pending) = UploadHooks.started("switch-not-sent")(tried(storage.publishProblems(claim, rows)))
      Engines.await(parked); gate.before = _ => ()
      fixture.db.server.kill(); open.countDown()
      assertEquals(UploadHooks.outcome(pending), Left(StorageFailureClass.OutcomeUnknown))
      fixture.db.server.start()
      assertEquals((published(steady, receipt.sessionId, receipt.jobId), steady.session("a", receipt.sessionId).view), ((None, JobState.Running, 0, 1), ContentView(1, None)))
      val staged = stagings(steady).head.generation
      assertEquals((tried(storage.publishProblems(claim, rows)), published(steady, receipt.sessionId, receipt.jobId), view(steady, receipt.sessionId)),
        (Right(true), (Option(1), JobState.Complete, 1, 0), ContentView(1, Some(staged))))
    }
    assertEquals((read(steady, receipt.sessionId), proxy.unused), (expected, 0))
  }}

  test("the server is killed between a part's staged rows and its record: the store is unavailable to the publication, nothing of the part is named and no reader sees anything; the next attempt stages the part again and publishes, and the first attempt's rows stay under stages that nothing names, which is what the engine's collection removes") { ClickHouseFixture { fixture =>
    val steady = started(fixture); val (storage, gate) = gated(fixture, fixture.engine())
    val values = dense(70); val expected = whole(steady, values); val receipt = steady.ingest("a", request(values))
    def own(table: String): (Long, Long) = { val (named, unnamed) = this.named(fixture, steady, table); (named - 70L, unnamed) }
    publishing(steady) { (claim, rows) =>
      val once = new AtomicBoolean(true)
      // The part's pieces and vectors were acknowledged before its unit is made: the server goes away between the two.
      gate.before = name => if (name == Units.PublishPieces && once.getAndSet(false)) {
        assertEquals((own("ch_pieces"), own("ch_vectors_3")), ((0L, 70L), (0L, 70L)))
        fixture.db.server.kill()
      }
      assertEquals(tried(storage.publishProblems(claim, rows)), Left(StorageFailureClass.Unavailable))
      fixture.db.server.start()
      val staged = stagings(steady)
      assertEquals(staged.map(staging => (staging.phase, staging.step, staging.added(RowKind.Piece), staging.source)), Vector((StagedPhase.Pieces, 0, Points.Before, receipt.sessionId)))
      assertEquals((steady.session("a", receipt.sessionId).view, batches(steady).count(batch => batch.kind == RowKind.Piece && batch.origin == staged.head.generation), own("ch_pieces")),
        (ContentView(1, None), 0, (0L, 70L)))
      assertEquals(intercept[DomainError](steady.pageChunks("a", receipt.sessionId, 0, 10, Some(ContentView(1, Some(staged.head.generation))))).code, "not-found")
      // An engine that had written nothing before the server went away, as a process started afterwards.
      val reopened = fixture.storage(fixture.engine(), config)
      assertEquals(tried(reopened.publishProblems(claim, rows)), Right(true))
      reopened.retire(claim)
      assertEquals(view(steady, receipt.sessionId), ContentView(1, Some(staged.head.generation)), "the run's staged generation is the one published")
    }
    assertEquals((own("ch_pieces"), own("ch_vectors_3")), ((70L, 70L), (70L, 70L)), "the generation's rows are named; the first attempt's are not")
    assertEquals(read(steady, receipt.sessionId), expected)
    // The maintenance has nothing to delete of them: no row of the store names those stages, and none ever will.
    val before = (steady.security(), slots(fixture))
    steady.maintenance.sweepStaged.unsafeRunSync(); steady.maintenance.retire.unsafeRunSync()
    assertEquals(((steady.security(), slots(fixture)), own("ch_pieces")._2), (before, 70L))
  }}

  test("a claim whose lease ends between two parts records no further part and publishes nothing: it answers false, what it staged stays staged for its run and is no view; the job's next claim continues it from the step the store kept, asks no model, and publishes that generation; the first claim made again publishes nothing") { ClickHouseFixture { fixture =>
    val (storage, gate) = { val (of, seam) = gated(fixture, fixture.engine()); of.start(declared(), _ => ()); (of, seam) }
    val values = dense(100); val receipt = storage.ingest("a", request(values)); val model = new Scripted
    var stale = Option.empty[(Claim, ProblemRows)]
    publishing(storage, model) { (claim, rows) =>
      val once = new AtomicBoolean(true)
      gate.before = name => if (name == Units.PublishPieces && once.getAndSet(false)) store(storage).advance(301.seconds)
      assertEquals(tried(storage.publishProblems(claim, rows)), Right(false))
      stale = Some(claim -> rows)
    }
    val staged = stagings(storage)
    assertEquals(staged.map(staging => (staging.phase, staging.step, staging.abandoned)), Vector((StagedPhase.Pieces, 0, false)))
    assertEquals((storage.session("a", receipt.sessionId).view, store(storage).staged(receipt.jobId), batches(storage).count(_.kind == RowKind.Piece)), (ContentView(1, None), Some(staged.head.generation), 0))
    assertEquals(intercept[DomainError](storage.passages("a", receipt.sessionId, 0, 10, Some(ContentView(1, Some(staged.head.generation))))).code, "not-found")
    // The lease has ended: the job is claimed again, under a new fence and its run.
    val (calls, recorded) = (model.calls.get, new Asked(storage))
    assert(once(recorded, config, model))
    assertEquals((recorded.asked.toList, model.calls.get, view(storage, receipt.sessionId), jobOf(storage, receipt.jobId).state), (List(List("pieces from 0")), calls, ContentView(1, Some(staged.head.generation)), JobState.Complete))
    val before = slots(fixture)
    assertEquals((stale.map((claim, rows) => tried(storage.publishProblems(claim, rows))), slots(fixture)), (Some(Right(false)), before))
    assertEquals(read(storage, receipt.sessionId), whole(storage, values))
  }}

  test("a lease that ends inside the switch's unit leaves nothing of it: the unit's opening read finds the claim current, the server refuses its block once the lease has ended by its clock, and the publication answers false; nothing is published and the generation stays staged for its run, whose next claim switches to it") { ClickHouseFixture { fixture =>
    val (storage, gate) = { val (of, seam) = gated(fixture, fixture.engine()); of.start(declared(), _ => ()); (of, seam) }
    val values = dense(70); val receipt = storage.ingest("a", request(values))
    val before = new AtomicInteger(0)
    publishing(storage) { (claim, rows) =>
      // The lease ends two seconds after the store's now, set right before the switch's unit, which waits for three
      // after its opening read: real time against the server's clock, by which the server judges the block.
      gate.before = name => if (name == Units.PublishSwitch) {
        store(storage).plant(claim.jobId)(row => row.copy(until = Some(store(storage).now.plusMillis(2000))))
        before.set(slots(fixture).toInt)
      }
      gate.inside = name => if (name == Units.PublishSwitch) Thread.sleep(3000)
      assertEquals(tried(storage.publishProblems(claim, rows)), Right(false))
      gate.before = _ => (); gate.inside = _ => ()
    }
    val staged = stagings(storage)
    assertEquals((slots(fixture).toInt, storage.session("a", receipt.sessionId).view, generations(storage, receipt.sessionId).map(_.published), jobOf(storage, receipt.jobId).state, staged.map(_.abandoned)),
      (before.get, ContentView(1, None), Vector(false), JobState.Running, Vector(false)))
    val recorded = new Asked(storage)
    assert(once(recorded))
    assertEquals((recorded.asked.toList, view(storage, receipt.sessionId), jobOf(storage, receipt.jobId).state), (List(Nil), ContentView(1, Some(staged.head.generation)), JobState.Complete))
  }}

  test("a claim whose job ended superseded, and a claim of a run that a rebuild replaced without advancing the retry epoch, publish nothing: each answers false at its start and at a part; the new run's publication deletes what the old run staged, which advances the security epoch, removes its recorded parts and publishes a root of its own") { ClickHouseFixture { fixture =>
    val (storage, gate) = { val (of, seam) = gated(fixture, fixture.engine()); of.start(declared(), _ => ()); (of, seam) }
    // Superseded: a newer revision is the head, the lease ends, and a claim of the head's job ends the older one.
    val values = dense(70); val older = storage.ingest("a", request(values))
    publishing(storage) { (claim, rows) =>
      storage.ingest("a", request(dense(80), Some(store(storage).headSnapshot("a", older.sessionId).source), 1))
      store(storage).advance(301.seconds)
      val head = owned(storage).getOrElse(fail("the head's job is claimed"))
      assertEquals((head.revision, jobOf(storage, older.jobId).error), (2, Some(Jobs.supersededRevision)))
      val before = slots(fixture)
      assertEquals((tried(storage.publishProblems(claim, rows)), slots(fixture), stagings(storage)), (Right(false), before, Vector.empty))
      store(storage).advance(301.seconds)
    }
    drain(storage)
    assertEquals(view(storage, older.sessionId).revision, 2)
    // A run that a rebuild replaced: the job is queued again under a new run, its retry epoch as it was.
    val replaced = storage.ingest("a", request(values))
    var old = Option.empty[StoredStaging]
    publishing(storage) { (claim, rows) =>
      val once = new AtomicBoolean(true)
      gate.before = name => if (name == Units.PublishPieces && once.getAndSet(false)) storage.writing { view =>
        val job = JobRows.value(JobRows.kind, view.get(JobRows.kind.name, JobRows.kind.key(claim.jobId)).get.body)
        JobRows.put(view, job.copy(state = JobState.Queued, run = UUID.randomUUID(), fence = job.fence + 1, attempts = 0, until = None, completed = 0, total = None))
      }
      assertEquals(tried(storage.publishProblems(claim, rows)), Right(false), "at a part")
      old = stagings(storage).headOption
      val before = slots(fixture)
      assertEquals((tried(storage.publishProblems(claim, rows)), slots(fixture)), (Right(false), before), "at its start")
    }
    val staged = old.getOrElse(fail("the old run staged its passages"))
    assertEquals((staged.run == jobOf(storage, replaced.jobId).run, staged.parts > 0, staged.described, storage.session("a", replaced.sessionId).view), (false, true, true, ContentView(1, None)))
    assert(batches(storage).exists(_.origin == staged.generation))
    val security = storage.security()
    drain(storage)
    val published = generations(storage, replaced.sessionId)
    assertEquals((published.map(of => (of.run, of.version, of.published)), storage.security() - security), (Vector((jobOf(storage, replaced.jobId).run, Option(0), true)), 1L))
    assertEquals((published.exists(_.id == staged.generation), batches(storage).count(_.origin == staged.generation), stagings(storage), rows(storage, Retire)), (false, 0, Vector.empty, Vector.empty))
    assertEquals(read(storage, replaced.sessionId), whole(storage, values))
  }}

  test("a reader's answer is of one state while a generation is retired beside it: a page of a generation that a root replaced, and that is then marked retired, read by a unit that had opened before, is the whole page as before; a read begun afterwards is refused indexed-view-retired; the retirement of the replaced lineage takes the names of its vectors' stages alone, and its view reads on") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val held = new AtomicReference[HeldStatement]
    val reader = fixture.storage(fixture.over { inner => val wire = new HeldStatement(inner); held.set(wire); wire }, config)
    val values = dense(100); val receipt = storage.ingest("a", request(values)); drain(storage)
    val replaced = view(storage, receipt.sessionId); val before = content(store(storage), "a", receipt.sessionId, replaced)
    // A replacement revision: its publication is a root, which replaces the lineage of the first.
    storage.ingest("a", request(dense(90).map(message => message.copy(id = "r" + message.id)), Some(store(storage).headSnapshot("a", receipt.sessionId).source), 1))
    var claimed = Option.empty[Claim]
    val recording = new ForwardingArchive(storage) { override def retire(claim: Claim): Unit = claimed = Some(claim) }
    assert(once(recording))
    val lineage = replaced.generationId.get
    assertEquals((view(storage, receipt.sessionId).revision, store(storage).retirements, rows(storage, Retire).map(RetireRow.value).map(entry => (entry.what, entry.id))), (2, 1, Vector((RetireRow.Lineage, lineage))))
    val vectors = batches(storage).filter(batch => batch.lineage == lineage && batch.kind == RowKind.Piece)
    assert(vectors.nonEmpty && vectors.forall(_.second.nonEmpty))
    // The reader's unit opens and is held at its read of the generation's row.
    held.get.held = Some("key of ch.gen")
    val (_, pending) = UploadHooks.started("held-read")(reader.pageChunks("a", receipt.sessionId, 0, 100, Some(replaced)))
    try {
      Engines.await(held.get.reached)
      storage.retire(claimed.getOrElse(fail("the worker retires after its switch")))
      store(storage).retire(lineage)
    } finally held.get.release.countDown()
    assertEquals(UploadHooks.outcome(pending).chunks.map(_.text), before.chunks.map(_.text), "the page of the state the read opened in")
    assertEquals(intercept[DomainError](reader.pageChunks("a", receipt.sessionId, 0, 100, Some(replaced))).code, "indexed-view-retired")
    // The retirement: the entry is gone, the parts of the replaced lineage's pieces name no vectors, and name their pieces.
    val after = batches(storage).filter(batch => batch.lineage == lineage && batch.kind == RowKind.Piece)
    assertEquals((store(storage).retirements, after.map(_.second).distinct, after.map(_.stage), named(fixture, storage, "ch_pieces")._2), (0, Vector(""), vectors.map(_.stage), 0L))
    assertEquals(named(fixture, storage, "ch_vectors_3"), (90L, 100L), "the vectors of the published generation are named, those of the replaced lineage are not")
    storage.writing(view => view.put(GenRow.row(generations(storage, receipt.sessionId).find(_.id == lineage).get.copy(retired = false))))
    assertEquals(content(store(storage), "a", receipt.sessionId, replaced), before, "a view of the replaced generation reads as before its retirement")
  }}

  test("the maintenance deletes in bounded units: a staged generation whose job ended is deleted by sweepStaged with a step of the security epoch, and its recorded parts in units of at most the bound and one row; a retirement renames a replaced lineage's parts in such units; a second pass changes nothing; the staged generation of a run that continues, the published generations and every row a view reads stay; the default bound is 500 rows") { ClickHouseFixture { fixture =>
    assertEquals((StorageLimits.MaintenanceRows, fixture.limits.maintenanceRows), (500, 500))
    val counted = new CountedUnits(Set(Units.Retire, Units.SweepStaged, Units.PublishRewrite))
    val storage = fixture.storage(fixture.engine(), config, fixture.limits.copy(maintenanceRows = 2), counted)
    storage.start(declared(), _ => ())
    // A published source, replaced by a root; a job that stopped at its switch and ended; a job that stopped and waits.
    val kept = storage.ingest("a", request(dense(70))); drain(storage)
    storage.ingest("a", request(dense(60).map(message => message.copy(id = "r" + message.id)), Some(store(storage).headSnapshot("a", kept.sessionId).source), 1))
    assert(once(new ForwardingArchive(storage) { override def retire(claim: Claim): Unit = () }))
    val read = (view(storage, kept.sessionId), this.read(storage, kept.sessionId), content(store(storage), "a", kept.sessionId, ContentView(1, generations(storage, kept.sessionId).find(_.revision == 1).map(_.id))))
    def stopped(owner: String): IngestReceipt = {
      val receipt = storage.ingest(owner, request(passages(40)))
      publishing(storage) { (claim, rows) =>
        assertEquals(tried(fixture.storage(fixture.engine(), config, fixture.limits, new UnitSeam {
          def unit[A](name: String, work: WriteView => A): WriteView => A = if (name == Units.PublishSwitch) throw StorageFailure(StorageFailureClass.Unavailable, None, new java.io.IOException("synthetic")) else work
          def left(name: String): Unit = ()
        }).publishProblems(claim, rows)), Left(StorageFailureClass.Unavailable))
      }
      receipt
    }
    val ended = stopped("a")
    storage.writing(view => JobRows.put(view, jobOf(storage, ended.jobId).copy(state = JobState.Failed, until = None)))
    val waiting = stopped("b")
    val staged = stagings(storage).map(staging => staging.job -> staging).toMap
    assertEquals((staged.keySet, jobOf(storage, waiting.jobId).state), (Set(ended.jobId, waiting.jobId), JobState.Queued))
    val parts = batches(storage).groupBy(_.origin).view.mapValues(_.size).toMap
    assert(parts(staged(ended.jobId).generation) >= 3, s"a staged generation of more recorded parts than a unit's bound: $parts")
    // With its recorded parts the deleted staged generation loses its changes of its lineage's tag counts.
    val counts = storage.reading(view => view.range(ChronicleKinds.GCount.page(staged(ended.jobId).generation)(None, 1000)).size)
    val security = storage.security()
    counted.changes.clear()
    storage.maintenance.sweepStaged.unsafeRunSync()
    val swept = counted.changes.asScala.toList
    assertEquals((storage.security() - security, stagings(storage).map(_.job), batches(storage).count(_.origin == staged(ended.jobId).generation), generations(storage, ended.sessionId)),
      (1L, Vector(waiting.jobId), 0, Vector.empty))
    // The sweep's unit deletes the staged generation, its generation's row and puts the entry; each unit after it at most two rows (parts, then changes of tag counts), the last the entry too.
    assertEquals(swept.head, Units.SweepStaged -> 4)
    assert(swept.tail.forall((name, changes) => name == Units.Retire && changes >= 1 && changes <= 3) && swept.tail.map(_._2).sum == parts(staged(ended.jobId).generation) + counts + 1 &&
      swept.tail.init.forall(_._2 == 2), swept)
    assertEquals(batches(storage).count(_.origin == staged(waiting.jobId).generation), parts(staged(waiting.jobId).generation), "the parts of a run that continues stay")
    counted.changes.clear()
    storage.maintenance.retire.unsafeRunSync()
    val retired = counted.changes.asScala.toList
    assert(retired.nonEmpty && retired.forall((name, changes) => name == Units.Retire && changes <= 3), retired)
    assertEquals((store(storage).retirements, rows(storage, Retire)), (0, Vector.empty))
    // A second pass finds nothing to do: no block, no epoch.
    val quiet = (slots(fixture), storage.security(), storage.indexing())
    counted.changes.clear()
    storage.maintenance.sweepStaged.unsafeRunSync(); storage.maintenance.retire.unsafeRunSync()
    assertEquals(((slots(fixture), storage.security(), storage.indexing()), counted.changes.asScala.toList.map(_._2).sum), (quiet, 0))
    assertEquals((view(storage, kept.sessionId), this.read(storage, kept.sessionId), content(store(storage), "a", kept.sessionId, ContentView(1, generations(storage, kept.sessionId).find(_.revision == 1).map(_.id)))), read)
    // The run that continues publishes what it staged.
    store(storage).advance(1.hour); drain(storage)
    assertEquals((view(storage, waiting.sessionId, "b"), this.read(storage, waiting.sessionId, "b")), (ContentView(1, Some(staged(waiting.jobId).generation)), whole(storage, passages(40))))
  }}

  test("discarded embedding parts make a publication that stopped at its switch write its staged pieces again: resumed by a worker that groups the embedding parts otherwise, it asks its pieces from the first step although every part was recorded, the recorded parts of its pieces are deleted in bounded units and their stages named by nothing, and it switches to the staged generation, which reads as a whole publication") { ClickHouseFixture { fixture =>
    val counted = new CountedUnits(Set(Units.PublishRewrite))
    val stop = new AtomicBoolean(true)
    val storage = fixture.storage(fixture.engine(), config, fixture.limits.copy(maintenanceRows = 1), new UnitSeam {
      def unit[A](name: String, work: WriteView => A): WriteView => A =
        if (name == Units.PublishSwitch && stop.getAndSet(false)) throw StorageFailure(StorageFailureClass.DeadlineExceeded, None, new java.io.IOException("synthetic")) else counted.unit(name, work)
      def left(name: String): Unit = ()
    })
    storage.start(declared(), _ => ())
    val (archive, model, vectors) = (new Asked(storage), new Scripted, new Vectors)
    val values = dense(100); val receipt = archive.ingest("a", request(values))
    assert(once(archive, config, model, vectors))
    val staged = store(storage).staged(receipt.jobId).getOrElse(fail("the stopped publication staged no generation"))
    val embedded = vectors.texts.get
    assertEquals((archive.asked.toList, embedded, jobOf(storage, receipt.jobId).state, named(fixture, storage, "ch_pieces")), (List(List("passages from 0", "pieces from 0")), values.size, JobState.Queued, (100L, 0L)))
    val regrouped = config.copy(indexing = config.indexing.copy(embeddingBatchSize = config.indexing.embeddingBatchSize / 2))
    store(storage).advance(1.hour); assert(once(archive, regrouped, model, vectors))
    assertEquals((archive.asked.toList.last, vectors.texts.get - embedded, model.calls.get), (List("pieces from 0"), values.size, windows(values)))
    assertEquals((view(storage, receipt.sessionId), store(storage).staged(receipt.jobId), named(fixture, storage, "ch_pieces")), (ContentView(1, Some(staged)), None, (100L, 100L)))
    assert(counted.changes.asScala.toList.nonEmpty && counted.changes.asScala.toList.forall(_._2 <= 2), counted.changes)
    assertEquals(read(storage, receipt.sessionId), whole(storage, values))
  }}

  test("a recorded part is progress of its attempt: an attempt that records a part of the pieces and fails in the next is held with a count of one; one that resumes in that part and fails in it again, having recorded nothing, adds to the count; one that records the part and stops at its switch starts the count again; the next publishes, and no window is asked twice") { ClickHouseFixture { fixture =>
    val (faults, stop) = (new StoreFaults, new AtomicBoolean(false))
    // The contract's case of this stops its third attempt in a publication's last phase, which this store does not have: here it stops at the switch.
    val storage = fixture.storage(fixture.engine(), config, fixture.limits, new UnitSeam {
      def unit[A](name: String, work: WriteView => A): WriteView => A =
        if (name == Units.PublishSwitch && stop.getAndSet(false)) throw StorageFailure(StorageFailureClass.DeadlineExceeded, None, new java.io.IOException("synthetic")) else faults.unit(name, work)
      def left(name: String): Unit = faults.left(name)
      override def part(part: StagedPart): Unit = faults.part(part)
    })
    storage.start(declared(), _ => ())
    val view = new ClickHouseStore(config, storage, () => storage, faults)
    val values = dense(640); val receipt = storage.ingest("a", request(values)); val model = new Scripted
    def refusing(): Unit = { view.failing(StoreFault(StoreOperation.StagePieces(600), StorageFailureClass.DeadlineExceeded, FaultEffect.Refused, 1)); () }
    def held(consecutive: Int): Unit = {
      val record = view.job(receipt.jobId)
      assertEquals((record.state, record.error, record.attempts, record.consecutive), (JobState.Queued, Some(Jobs.transientCode), 0, consecutive))
    }
    def due(): Unit = view.advance(view.job(receipt.jobId).until.fold(Duration.Zero)(end => java.time.Duration.between(view.now, end).toNanos.nanos.max(Duration.Zero)) + 1.second)
    def pieces: Int = batches(storage).count(_.kind == RowKind.Piece)
    refusing(); assert(once(storage, config, model)); held(1)
    assertEquals(pieces, 1, "the first part of the pieces is recorded")
    refusing(); due(); assert(once(storage, config, model)); held(2)
    assertEquals(pieces, 1, "the second attempt recorded nothing")
    stop.set(true); due(); assert(once(storage, config, model)); held(1)
    assertEquals(pieces, 2, "the third attempt recorded the part")
    due(); assert(once(storage, config, model))
    assertEquals((jobOf(storage, receipt.jobId).state, storage.session("a", receipt.sessionId).indexedRevision, model.calls.get), (JobState.Complete, Option(1), windows(values)))
  }}

  test("the published lineage's accepted work is reused first: of two runs that hold different outputs for one content, the run that published the source's generation is taken before the run of a newer revision; where neither published, the newest revision's is taken") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    def key(claim: Claim): CheckpointKey = IndexCheckpoints.key(claim, IndexingStage.Annotation, 0, 0, "synthetic-policy", Json.fromString("input"))
      .copy(contentHash = Some(IndexCheckpoints.hash(Json.fromString("synthetic content"))))
    def output(label: String): Json = Json.obj("accepted" -> Json.fromString(label))
    for ((published, owner) <- List(true -> "a", false -> "b")) {
      val first = storage.ingest(owner, request(dense(3)))
      val source = store(storage).headSnapshot(owner, first.sessionId).source
      def owned(): Option[Claim] = this.owned(storage, owner)
      val one = owned().getOrElse(fail("revision 1 is claimed"))
      storage.checkpoint(one, key(one), output("first"))
      if (published) store(storage).storePublication(one, Nil) else store(storage).advance(301.seconds)
      storage.ingest(owner, request(dense(4), Some(source), 1))
      val two = owned().getOrElse(fail("revision 2 is claimed"))
      assertEquals(two.revision, 2)
      storage.checkpoint(two, key(two), output("second"))
      storage.ingest(owner, request(dense(5), Some(source), 2))
      store(storage).advance(301.seconds)
      val three = owned().getOrElse(fail("revision 3 is claimed"))
      assertEquals((three.revision, storage.windowWork(three, key(three))), (3, Some(WindowWork.Reused(output(if (published) "first" else "second")))), s"published: $published")
      assertEquals(store(storage).references(three.jobId).get((IndexingStage.Annotation, 0, 0)).map(_._1), Some(if (published) first.jobId else two.jobId))
    }
  }}

  private val pieces = List("ch_pieces", "ch_vectors_3")
  private val overlaps = List(
    Overlap("its record of the passages, which the second call recorded meanwhile", prior = false, Units.PublishPassages -> 1, discards = false, Units.PublishPieces, List("ch_passages", "ch_spans", "ch_context")),
    Overlap("its first record of pieces, formed before embedding parts were discarded: the removal of the discarded pieces, which finds none, leaves the staged generation as the call found it but for the count of its invalidations",
      prior = false, Units.PublishPieces -> 1, discards = true, Units.PublishPieces, pieces),
    Overlap("its last record of pieces, the first of which the second call removed as discarded: recorded, it would complete a generation without its first pieces", prior = false, Units.PublishPieces -> 2, discards = true,
      Units.PublishPieces, pieces),
    Overlap("a unit that removes discarded pieces, while embedding parts are discarded again and the second call removes them", prior = true, Units.PublishRewrite -> 1, discards = true, Units.PublishPieces, pieces),
    Overlap("its switch, while the second call writes every piece again", prior = false, Units.PublishSwitch -> 1, discards = true, Units.PublishSwitch, pieces))
  for (overlap <- overlaps)
  test(s"a unit of a publication writes only on the staged generation as its call holds it: of two calls of one claim, the one held before ${overlap.place}, answers false when it is let go; it records none of its stages and nothing is published by it, so no page of a generation is ever missing; the second call publishes, whole") { ClickHouseFixture { fixture =>
    val steady = started(fixture)
    def claimed(owner: String): (Claim, ProblemRows) = { steady.ingest(owner, Fixtures.snapshot()); val claim = owned(steady, owner).getOrElse(fail("a job is claimed")); claim -> new SyntheticRows(claim, 6, 100, 3) }
    // What the rows read as when one call publishes them: six passages of a hundred pieces, two recorded parts of pieces.
    val expected = { val (claim, rows) = claimed("b"); assert(steady.publishProblems(claim, rows)); read(steady, claim.sessionId, "b") }
    assertEquals(batches(steady).filter(_.kind == RowKind.Piece).map(batch => (batch.lo, batch.hi)), Vector(((0, 0L), (0, 500L)), ((0, 500L), (0, 600L))))
    val (claim, rows) = claimed("a")
    def discard(): Unit = assertEquals(steady.discardCheckpoints(claim, IndexingStage.Embedding, 0), 0)
    def recorded: Set[String] = batches(steady).flatMap(batch => List(batch.stage, batch.second)).toSet
    def page: Either[String, Int] = try Right(steady.pageChunks("a", claim.sessionId, 0, 100, None).chunks.size) catch { case refused: DomainError => Left(refused.code) }
    if (overlap.prior) {
      val stopping = fixture.storage(fixture.engine(), config, fixture.limits, new UnitSeam {
        def unit[A](name: String, work: WriteView => A): WriteView => A = if (name == Units.PublishSwitch) throw StorageFailure(StorageFailureClass.Unavailable, None, new java.io.IOException("synthetic")) else work
        def left(name: String): Unit = ()
      })
      assertEquals(HeldCall.answer(stopping.publishProblems(claim, rows)), Left(StorageFailureClass.Unavailable.toString))
      discard()
    }
    val (first, second) = (new HeldCall(fixture, config, overlap.held._1, overlap.held._2), new HeldCall(fixture, config, overlap.second))
    try {
      first.start("first-call", claim, rows)
      // The stages that hold rows of the kinds the held unit records: none of them may be a recorded part's afterwards.
      val before = overlap.tables.flatMap(table => fixture.db.rows(s"SELECT DISTINCT stage FROM $table WHERE source = '${claim.sessionId}'").map(_.text("stage"))).toSet
      assert(before.nonEmpty, "rows of those kinds were staged for the claim's source before the held unit")
      if (overlap.discards) discard()
      second.start("second-call", claim, rows)
      assertEquals((first.answered(), steady.session("a", claim.sessionId).view, jobOf(steady, claim.jobId).state, page, recorded.intersect(before)),
        (Right(false), ContentView(1, None), JobState.Running, Right(0), Set.empty[String]), "the first call, let go")
      assertEquals((second.answered(), jobOf(steady, claim.jobId).state, stagings(steady).count(_.job == claim.jobId), recorded.intersect(before)), (Right(true), JobState.Complete, 0, Set.empty[String]), "the second call")
      assertEquals(read(steady, claim.sessionId), expected)
    } finally { first.end(); second.end() }
  }}

  test("what a generation holds is read the same whatever strictness the server's profile gives a join that states none: over a wire that adds join_default_strictness = ANY to every request, a page of chunks across the boundary of two recorded parts of a root, and every page of its passages, spans and chunks, read as under the normal profile; and so they do once the root's pieces are held in two segments, as a version's switch leaves the parts of a segment outside its own ranges") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val any = fixture.storage(fixture.over(inner => new Wire { def send(request: WireRequest): WireAnswer = inner.send(request.copy(query = request.query :+ ("join_default_strictness" -> "ANY"))) }), config)
    storage.ingest("a", Fixtures.snapshot())
    val claim = owned(storage).getOrElse(fail("a job is claimed"))
    assert(storage.publishProblems(claim, new SyntheticRows(claim, 6, 100, 3)))
    assertEquals(batches(storage).filter(_.kind == RowKind.Piece).map(batch => (batch.lo, batch.hi)), Vector(((0, 0L), (0, 500L)), ((0, 500L), (0, 600L))), "two recorded parts of the pieces")
    def across(of: ClickHouseStorage): Either[String, List[String]] = try Right(of.pageChunks("a", claim.sessionId, 450, 100, None).chunks.map(_.text.take(14))) catch { case refused: DomainError => Left(refused.code) }
    def whole(of: ClickHouseStorage): Either[String, Content] = try Right(read(of, claim.sessionId)) catch { case refused: DomainError => Left(refused.code) }
    val expected = (Right((450 until 550).map(ordinal => f"piece $ordinal%08d").toList), whole(storage))
    assertEquals(expected._2.map(read => (read.passages.size, read.spans.map(_.size), read.chunks.size)), Right((6, List.fill(6)(1), 600)))
    assertEquals((across(storage), across(any), whole(any)), (expected._1, expected._1, expected._2), "one segment, two recorded parts")
    // The root's pieces in two segments of its own rows, [0, 250) and from 250 on: the first recorded part meets both.
    val generation = view(storage, claim.sessionId).generationId.getOrElse(fail("a generation is published"))
    storage.writing { view =>
      val open = Segment(generation, RowKind.Piece, 0, (0, 0L), Points.Open, generation, Segment.Open)
      assertEquals(view.get(LSeg.name, LSegRow.key(open)).map(LSegRow.value), Some(open))
      view.put(LSegRow.row(open.copy(hi = (0, 250L))))
      view.put(LSegRow.row(open.copy(lo = (0, 250L))))
    }
    assertEquals((across(storage), whole(storage), across(any), whole(any)), (expected._1, expected._2, expected._1, expected._2), "two segments, the first recorded part in both")
  }}

  test("a switch whose block landed while its answer and the answer to its repeat are withheld, the server there all the time: a reader of another engine reads the generation at once, whole, the job Complete and nothing staged, while the publication's caller has been told nothing; the caller is told an unknown outcome at its unit's deadline; a further call of the claim, through the other engine and through the one that was in doubt, answers false and sends no block") { ClickHouseFixture { fixture =>
    val values = dense(70); val (steady, storage, gate, proxy, expected) = doubted(fixture, values)
    val receipt = steady.ingest("a", request(values))
    publishing(steady) { (claim, rows) =>
      val (landed, parked, open) = (new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1))
      // The block reaches the server and its answer is dropped; the engine's repeat of it waits in the proxy.
      gate.before = name => if (name == Units.PublishSwitch) { proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => landed.countDown())); proxy.arm(FaultProxy.commit, Fault.Pause(parked, open)) }
      val (_, pending) = UploadHooks.started("switch-unanswered")(tried(storage.publishProblems(claim, rows)))
      try {
        Engines.await(landed); gate.before = _ => ()
        assertEquals((published(steady, receipt.sessionId, receipt.jobId), read(steady, receipt.sessionId)), ((Option(1), JobState.Complete, 1, 0), expected), "read through the other engine, the writer in doubt")
        Engines.await(parked)
        assertEquals(UploadHooks.outcome(pending), Left(StorageFailureClass.OutcomeUnknown))
        val before = slots(fixture)
        assertEquals((tried(steady.publishProblems(claim, rows)), slots(fixture)), (Right(false), before), "a further call through the other engine")
        assertEquals((tried(storage.publishProblems(claim, rows)), slots(fixture), proxy.unused), (Right(false), before, 0), "a further call through the engine that was in doubt")
        assertEquals(published(steady, receipt.sessionId, receipt.jobId), (Option(1), JobState.Complete, 1, 0))
      } finally open.countDown()
    }
    assertEquals(read(steady, receipt.sessionId), expected)
  }}

  test("a publication that meets a published generation of a newer revision at its switch publishes nothing and its job ends superseded: it answers false, the newer generation stays the source's published one, the job is Failed as superseded and its staged generation, which is no view, is left to the maintenance, whose sweep deletes it with one step of the security epoch; the claim made again answers false and writes no block") { ClickHouseFixture { fixture =>
    val (storage, gate) = { val (of, seam) = gated(fixture, fixture.engine()); of.start(declared(), _ => ()); (of, seam) }
    val older = storage.ingest("a", request(dense(70)))
    var newer = Option.empty[UUID]
    publishing(storage) { (claim, rows) =>
      val once = new AtomicBoolean(true)
      // Between the last part and the switch a newer revision is stored and its job publishes: what a job that its
      // owner retries after a newer revision was published meets (the retry is slice A5's). Here the older job's
      // row is set aside while the newer job is claimed and published, and put back as it was.
      gate.before = name => if (name == Units.PublishSwitch && once.getAndSet(false)) {
        val kept = store(storage).queueRow(claim.jobId)
        storage.ingest("a", request(dense(80), Some(store(storage).headSnapshot("a", older.sessionId).source), 1))
        store(storage).plant(claim.jobId)(_.copy(state = JobState.Complete, until = None))
        val head = owned(storage).getOrElse(fail("the newer revision's job is claimed"))
        assertEquals(head.revision, 2)
        store(storage).storePublication(head, Nil)
        store(storage).plant(claim.jobId)(_ => kept)
        newer = view(storage, older.sessionId).generationId
        assertEquals((view(storage, older.sessionId).revision, jobOf(storage, claim.jobId).state, stagings(storage).map(_.job)), (2, JobState.Running, Vector(claim.jobId)))
      }
      assertEquals(tried(storage.publishProblems(claim, rows)), Right(false))
      val job = jobOf(storage, claim.jobId)
      assertEquals((job.state, job.error, job.until, view(storage, older.sessionId)), (JobState.Failed, Some(Jobs.supersededRevision), None, ContentView(2, newer)))
      val before = slots(fixture)
      assertEquals((tried(storage.publishProblems(claim, rows)), slots(fixture)), (Right(false), before), "the claim made again")
    }
    val staged = stagings(storage)
    assertEquals((staged.map(staging => (staging.job, staging.abandoned)), generations(storage, older.sessionId).map(of => (of.revision, of.published)).sorted), (Vector((older.jobId, false)), Vector((1, false), (2, true))))
    assertEquals(intercept[DomainError](storage.pageChunks("a", older.sessionId, 0, 10, Some(ContentView(1, Some(staged.head.generation))))).code, "not-found")
    val security = storage.security()
    storage.maintenance.sweepStaged.unsafeRunSync()
    assertEquals((storage.security() - security, stagings(storage), generations(storage, older.sessionId).map(_.revision), batches(storage).count(_.origin == staged.head.generation), view(storage, older.sessionId)),
      (1L, Vector.empty, Vector(2), 0, ContentView(2, newer)))
  }}

  test("a version whose parent is no longer the source's published generation at its switch publishes nothing and its staged generation is abandoned: it answers false, the job stays Running under its claim, the generation that took the parent's place stays published, and the abandoned one is no view and no run's to continue; the job's next attempt, which finds no parent, deletes it at its start with one step of the security epoch, removes its recorded parts and publishes a root, whole") { ClickHouseFixture { fixture =>
    val (storage, gate) = { val (of, seam) = gated(fixture, fixture.engine()); of.start(declared(), _ => ()); (of, seam) }
    val model = new Scripted
    val first = storage.ingest("a", request(long(150))); drain(storage, config, model)
    val parent = view(storage, first.sessionId)
    val values = long(260); val second = storage.ingest("a", request(values, Some(store(storage).headSnapshot("a", first.sessionId).source), 1))
    var placed = Option.empty[UUID]
    publishing(storage, model) { (claim, rows) =>
      assertEquals((rows.parent.map(_.generation), parent.generationId.nonEmpty), (parent.generationId, true), "the publication continues the published root")
      val once = new AtomicBoolean(true)
      // Between the version's last part and its switch another generation takes the parent's place, as a rebuild's
      // root would (slice A5): the fixture's stored publication, with the claim's job put back as it was.
      gate.before = name => if (name == Units.PublishSwitch && once.getAndSet(false)) {
        val kept = store(storage).queueRow(claim.jobId)
        store(storage).storePublication(claim, Nil)
        store(storage).plant(claim.jobId)(_ => kept)
        placed = view(storage, first.sessionId).generationId
        assertEquals((placed.nonEmpty, placed == parent.generationId), (true, false), "another generation is the source's published one")
      }
      assertEquals(tried(storage.publishProblems(claim, rows)), Right(false))
      assertEquals((stagings(storage).map(staging => (staging.job, staging.parent, staging.abandoned)), store(storage).staged(claim.jobId), jobOf(storage, claim.jobId).state, view(storage, first.sessionId)),
        (Vector((claim.jobId, parent.generationId, true)), None, JobState.Running, ContentView(2, placed)))
    }
    val abandoned = stagings(storage).head
    assert(batches(storage).exists(_.origin == abandoned.generation) && generations(storage, first.sessionId).exists(of => of.id == abandoned.generation && !of.published))
    assertEquals(intercept[DomainError](storage.passages("a", first.sessionId, 0, 10, Some(ContentView(2, Some(abandoned.generation))))).code, "not-found")
    // The lease ends and the job is claimed again: the generation in the parent's place has no cut, so it is no parent.
    val (security, recorded) = (storage.security(), new Asked(storage))
    store(storage).advance(301.seconds); assert(once(recorded, config, model))
    val published = generations(storage, first.sessionId).filter(_.published).sortBy(_.revision)
    assertEquals((recorded.asked.toList, storage.security() - security, jobOf(storage, second.jobId).state, stagings(storage), rows(storage, Retire)),
      (List(List("passages from 0", "pieces from 0")), 1L, JobState.Complete, Vector.empty, Vector.empty))
    assertEquals((generations(storage, first.sessionId).exists(_.id == abandoned.generation), batches(storage).count(_.origin == abandoned.generation)), (false, 0))
    val root = view(storage, first.sessionId)
    assertEquals((root.revision, published.find(of => root.generationId.contains(of.id)).map(of => (of.version, of.parent, of.lineage == of.id))), (2, Some((Option(0), None, true))))
    assertEquals(read(storage, first.sessionId), whole(storage, values))
  }}

  for ((by, retiring) <- List[(String, (ClickHouseStorage, Claim) => Unit)]("retire of the port" -> ((storage, claim) => storage.retire(claim)), "the maintenance's retire" -> ((storage, _) => storage.maintenance.retire.unsafeRunSync())))
  test(s"a version whose parent a root replaced while its publication was under way reads nothing of a retired lineage and publishes nothing: before its read of the parent's pieces another job of the source switches to a root and $by takes the names of the parent's vectors; the read, its claim current and its lease intact, finds in its own snapshot that the parent is no longer published and stops the parts; the switch answers false and abandons the staged generation, the job stays Running under its claim, nothing of the version is published or held by a version, and a reader reads the root") { ClickHouseFixture { fixture =>
    val storage = started(fixture); val model = new Scripted
    val first = storage.ingest("a", request(long(150)))
    // The first job publishes the parent, a root; its claim is kept: it publishes the replacing root below.
    var root = Option.empty[Claim]
    publishing(storage, model) { (claim, rows) => assertEquals(tried(storage.publishProblems(claim, rows)), Right(true)); root = Some(claim) }
    val parent = view(storage, first.sessionId)
    val second = storage.ingest("a", request(long(260), Some(store(storage).headSnapshot("a", first.sessionId).source), 1))
    val reads = new AtomicInteger(0)
    var answered = Option.empty[Either[String, Boolean]]
    var left = Option.empty[JobState]
    publishing(storage, model) { (claim, rows) =>
      assertEquals((rows.parent.map(_.generation), parent.generationId.nonEmpty), (parent.generationId, true), "the publication continues the published root")
      // Before the version's first read of its parent's pieces: another job of the source publishes a root, by the
      // port's own switch, and the retirement of the replaced lineage runs. No operation of a port has a second job
      // of one source and profile claimed beside a current claim on this store yet (an owner's profile switch will,
      // slice A5): the first job's row is made Running again by the fixture, under the claim it had.
      def replaced(): Unit = if (reads.getAndIncrement() == 0) {
        val other = root.getOrElse(fail("the first job's claim was kept"))
        store(storage).plant(other.jobId)(_.copy(state = JobState.Running, until = Some(store(storage).now.plusSeconds(300))))
        assertEquals(tried(storage.publishProblems(other, new SyntheticRows(other, 3, 4, 3))), Right(true), "the other job's root switch")
        assertEquals((view(storage, first.sessionId).generationId == parent.generationId, store(storage).retirements), (false, 1))
        retiring(storage, other)
        assertEquals((store(storage).retirements, batches(storage).filter(batch => parent.generationId.contains(batch.lineage) && batch.kind == RowKind.Piece).map(_.second).distinct), (0, Vector("")),
          "the names of the parent's vectors are gone")
        val job = jobOf(storage, claim.jobId)
        assertEquals((job.state, job.until.exists(_ > ClickHouseJobTimes.micros(store(storage).now))), (JobState.Running, true), "the version's claim is current and its lease intact")
      }
      answered = Some(HeldCall.answer(storage.publishProblems(claim, new ProblemRows {
        def parent: Option[PublicationParent] = rows.parent
        def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = rows.passages(from)(write)
        def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit = rows.pieces(from, new ProblemRows.Stored {
          def passage(ordinal: Int): ProblemRows.Final = stored.passage(ordinal)
          def carried(ordinals: Vector[Long]): Vector[ProblemRows.Final] = stored.carried(ordinals)
          def members(from: Long, until: Long): Vector[ProblemRows.Piece] = { replaced(); stored.members(from, until) }
        })(write)
      })))
      // The job as the switch's branch leaves it, before the worker of this attempt is told that nothing was published.
      left = Some(jobOf(storage, claim.jobId).state)
    }
    assertEquals((answered, reads.get > 0), (Some(Right(false)), true), "the version's publication, which read its parent's pieces after the retirement")
    val staged = stagings(storage)
    assertEquals((staged.map(staging => (staging.job, staging.parent, staging.abandoned)), store(storage).staged(second.jobId), left),
      (Vector((second.jobId, parent.generationId, true)), None, Some(JobState.Running)))
    // Nothing of the version is published or held by a version of a lineage; the source's published generation is the root.
    val now = view(storage, first.sessionId)
    val version = staged.head.generation
    assertEquals((now.revision, now.generationId.nonEmpty, now.generationId == parent.generationId, generations(storage, first.sessionId).filter(_.id == version).map(_.published),
      rows(storage, LSeg).map(LSegRow.value).exists(_.origin == version), rows(storage, LVer).map(LVerRow.value).exists(_.generation == version)), (1, true, false, Vector(false), false, false))
    val page = storage.pageChunks("a", first.sessionId, 0, 100, None)
    assertEquals((page.chunks.map(_.text.take(14)), storage.passages("a", first.sessionId, 0, 100, None).total), ((0 until 12).map(ordinal => f"piece $ordinal%08d").toList, 3L), "a reader reads the root")
  }}
}
