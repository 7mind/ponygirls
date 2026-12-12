package ponygirls.retrieval.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.time.Instant
import java.util.concurrent.CountDownLatch
import ponygirls.auth.{IndexingChoice, IndexingPolicy}
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, Fault, FaultProxy, RecordingWire, Row, ServerSuite, TestDatabase}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*

/** The queue of the jobs that can be claimed (`retrieval.due`), against the owned server: that every writer of a
  * job's row keeps the job's row of the queue with it, in its own unit; what a claim and a poll read; two writers
  * that claim at once and a claim in doubt; and the step that lays out a namespace of the layout before the queue.
  * Each case has a database of its own. The contract's cases, each followed by the same check of the queue
  * ([[OnClickHouse]]), are beside this suite. */
final class ClickHouseQueueSuite extends ServerSuite with SentStatements {
  import ControlledFixtures.{profile, provenance, refusal, source, vector}
  // A case here makes up to 60 units, or loads 20 000 sources: bounds of this suite's own, above munit's 30 s.
  override val munitTimeout: Duration = 3.minutes
  private val Bound = 150.seconds
  private def long[A](io: IO[A]): A = io.timeout(Bound).unsafeRunSync()
  private val Window = CandidatePolicy.candidatesPerLeg
  private val t0 = Instant.parse("2030-01-01T00:00:00Z")
  private val Queued = JobState.Queued
  private val Running = JobState.Running
  private val conflict = StorageFailure(StorageFailureClass.ConflictWithWriter, None)
  private val other = RetrievalProfile(profile.space, "another-policy-v1")
  private def index(namespace: String, of: Option[RetrievalProfile] = Some(profile), policy: Option[IndexingPolicy] = None): ClickHouseRetrieval =
    new ClickHouseRetrieval(namespace, of, Window, policy.map(TestPreferences.rows))
  private def opened(db: TestDatabase, index: ClickHouseRetrieval): Resource[IO, (ClickHouseEngine, ClickHouseBackend)] =
    Engines.engine(db, Engines.Units).evalTap(_.createTables(index.tables)).map(engine => engine -> new ClickHouseBackend(db, engine))
  /** An engine whose statements are recorded, with the index's tables. */
  private def watched(db: TestDatabase, index: ClickHouseRetrieval): Resource[IO, (ClickHouseEngine, RecordingWire)] = {
    val wire = new RecordingWire(db.wire())
    Engines.over(db, Engines.Units, wire).evalTap(_.createTables(index.tables)).map(_ -> wire)
  }
  /** A source without chunks: its projection stages nothing, so many of them are loaded in a few units. */
  private def bare(id: String, expires: Option[EpochSeconds] = None): SourceProjection = SourceProjection(id, "version-1", Nil, Vector.empty, Set("reader"), eligible = true, archived = false, expires)
  private def load(store: RetrievalStore, sources: Seq[SourceProjection]): Unit = sources.grouped(2000).foreach(group => store.unit(_.putAll(group)).unsafeRunSync())

  /** A walk over the store that checks the queue after each step: the queue is what the jobs imply
    * ([[ClickHouseBackend.queue]]), it holds the rows the step says, and none below the bound the index reads from. */
  private final class Walk(backend: ClickHouseBackend, read: ClickHouseRetrieval) {
    def step(what: String, expected: (String, JobState)*)(action: => Any): Unit = {
      action
      val held = backend.queue(read.namespace)
      assertEquals(held.map(row => row.source -> row.due.state).toMap, expected.toMap, what)
      assertEquals(held.size, expected.size, what)
      // The bound is of the queue of the index's own profile.
      assert(held.forall(row => !read.profile.exists(_.id == row.profile) || row.at >= read.floor), s"$what: a row of the queue lies below the bound the index reads the queue from")
    }
  }

  store.test("every writer of a job's row keeps the job's row of the queue with it, in its own unit: projections that queue, hide, show and supersede a job, a claim, a renewal, a return, a publication, a removal, purges, and indexes of another profile and of none") { db =>
    val shared = index("walk")
    long(opened(db, shared).use { (engine, backend) => IO.blocking {
      val store = shared.units(engine)
      def unit[A](work: RetrievalUnit => A): A = store.unit(work).unsafeRunSync()
      def claim(at: Instant): WorkClaim = unit(_.claim(30, at)).get
      val walk = new Walk(backend, shared)
      import walk.step
      val (a, b) = (source("a", "alpha", Set("reader")), source("b", "alpha", Set("reader")))
      step("a first projection queues a job", "a" -> Queued)(unit(_.put(a)))
      step("the same projection again changes nothing", "a" -> Queued)(unit(_.put(a)))
      step("the job of a source that is not eligible has no row", "a" -> Queued)(unit(_.put(b.copy(eligible = false))))
      val held = claim(t0)
      step("a claim keeps the row, as a running job's", "a" -> Running)(assertEquals(held.sourceId, "a"))
      step("the source made eligible, its head kept: the job's row is put", "a" -> Running, "b" -> Queued)(unit(_.put(b)))
      val expiry = EpochSeconds(BigDecimal("4102444800.5"))
      step("another expiry of a kept head is the row's", "a" -> Running, "b" -> Queued)(unit(_.put(b.copy(expiresAt = Some(expiry)))))
      assertEquals(backend.queue("walk").find(_.source == "b").map(_.due.expires), Some(Moment.code(expiry)))
      val leased = backend.queue("walk").find(_.source == "a").map(_.due.instant).get
      step("a renewal moves the row's lease", "a" -> Running, "b" -> Queued)(unit(_.renew(held, 600)))
      assert(backend.queue("walk").find(_.source == "a").map(_.due.instant).get > leased)
      step("a return queues the job from its retry time", "a" -> Queued, "b" -> Queued)(assertEquals(unit(_.fail(held, t0)), Some(t0.plusSeconds(2))))
      assertEquals(backend.queue("walk").find(_.source == "a").map(_.due.instant), Some(t0.plusSeconds(2).getEpochSecond * 1000000L))
      // Before a's retry time b is the only due job; then a is, the first by id.
      val second = claim(t0.plusSeconds(1))
      assertEquals(second.sourceId, "b")
      val again = claim(t0.plusSeconds(2))
      assertEquals((again.sourceId, again.attempt), ("a", 2))
      step("both claimed", "a" -> Running, "b" -> Running)(())
      step("an acceptance changes no job", "a" -> Running, "b" -> Running)(unit(_.accept(again, 0, List(vector))))
      step("a publication takes the job's row away", "b" -> Running)(unit(_.publish(again)))
      step("the same publication again", "b" -> Running)(unit(_.publish(again)))
      step("a new version queues a job beside the finished one's place", "a" -> Queued, "b" -> Running)(unit(_.put(a.copy(version = "version-2", chunks = List(InputChunk("first", "alpha two", provenance))))))
      step("a new version of a source whose job is claimed supersedes it: the new job's row alone", "a" -> Queued, "b" -> Queued)(
        unit(_.put(b.copy(version = "version-2", chunks = List(InputChunk("first", "alpha two", provenance))))))
      assertEquals(intercept[RetrievalError](unit(_.publish(second))).code, "stale-claim")
      step("a removal withdraws the job", "a" -> Queued)(unit(_.remove("b")))
      step("the removed source projected again has a new job", "a" -> Queued, "b" -> Queued)(unit(_.put(b.copy(version = "version-2", chunks = List(InputChunk("first", "alpha two", provenance))))))
      step("a purge deletes the job's row of the queue", "b" -> Queued)(unit(_.purge("a")))
      step("a purge of an unknown source", "b" -> Queued)(unit(_.purge("a")))
      step("sources projected together", "b" -> Queued, "c" -> Queued, "d" -> Queued, "e" -> Queued)(unit(_.putAll(List("c", "d", "e").map(id => source(id, "alpha", Set("reader"))))))
      step("projected together again: one hidden, one with another expiry, one as it was", "b" -> Queued, "d" -> Queued, "e" -> Queued)(
        unit(_.putAll(List(source("c", "alpha", Set("reader")).copy(eligible = false), source("d", "alpha", Set("reader")).copy(expiresAt = Some(expiry)), source("e", "alpha", Set("reader"))))))
      val taken = claim(t0.plusSeconds(3))
      assertEquals(taken.sourceId, "b")
      step("sources purged together, a claimed one among them", "e" -> Queued)(unit(_.purgeAll(List("b", "c", "d", "unknown"))))
      // An index of another profile over the same rows has a queue of its own: the job it replaces leaves the first one's.
      val beside = index("walk", Some(other))
      step("a projection for another profile replaces the job: its row is in that profile's queue, and this profile's is empty", "e" -> Queued) {
        beside.units(engine).unit(_.put(source("e", "alpha", Set("reader")))).unsafeRunSync()
        assertEquals(unit(_.claim(30, t0)), None)
      }
      step("which that profile's index claims", "e" -> Running)(assertEquals(beside.units(engine).unit(_.claim(30, t0)).unsafeRunSync().map(_.sourceId), Some("e")))
      // An index without a profile supersedes the unfinished job of a head it replaces.
      step("an index without a profile supersedes the job")(index("walk", None).units(engine).unit(_.put(source("e", "alpha", Set("reader")))).unsafeRunSync())
      assertEquals(beside.units(engine).unit(_.claim(30, t0)).unsafeRunSync(), None)
    } })
  }

  store.test("in an account-controlled index a job keeps its row while an owner refuses, a claim reads the owners' preferences beside the queue, and a publication without owners queues one rebuild") { db =>
    val policy = IndexingPolicy.defaults
    val shared = index("controlled", policy = Some(policy))
    long(opened(db, shared).use { (engine, backend) => IO.blocking {
      val store = shared.units(engine)
      def unit[A](work: RetrievalUnit => A): A = store.unit(work).unsafeRunSync()
      val walk = new Walk(backend, shared)
      import walk.step
      def owned(id: String, owner: String): SourceProjection = source(id, "alpha", Set("reader")).copy(owners = Set(owner))
      step("a head with an owner that allows", "x" -> Queued)(unit(_.put(owned("x", "ann"))))
      step("the owner refuses: nothing of the index is written, and nothing is due", "x" -> Queued) {
        backend.choose(policy, "ann", IndexingChoice.Disable)
        assertEquals(unit(_.claim(30, t0)), None)
      }
      step("a head projected while its owner refuses is parked, and its job queued", "x" -> Queued, "y" -> Queued)(unit(_.put(owned("y", "ann"))))
      step("a head of another owner is claimed past them", "x" -> Queued, "y" -> Queued, "z" -> Running) {
        unit(_.put(owned("z", "bob")))
        assertEquals(unit(_.claim(30, t0)).map(_.sourceId), Some("z"))
      }
      backend.choose(policy, "ann", IndexingChoice.Enable)
      val x = unit(_.claim(30, t0)).get
      step("the owner allows again: the first by id is claimed", "x" -> Running, "y" -> Queued, "z" -> Running)(assertEquals(x.sourceId, "x"))
      // A preference that changed since a claim makes the claimed job due at once, under the new fence.
      backend.choose(policy, "ann", IndexingChoice.Disable)
      backend.choose(policy, "ann", IndexingChoice.Enable)
      val retaken = unit(_.claim(30, t0)).get
      step("a claim taken under an earlier fence of the preferences is taken again", "x" -> Running, "y" -> Queued, "z" -> Running)(
        assertEquals((retaken.sourceId, retaken.attempt, retaken.preferenceEpoch > x.preferenceEpoch), ("x", 2, true)))
      step("published", "y" -> Queued, "z" -> Running)(unit { u => u.accept(retaken, 0, List(vector)); u.publish(retaken) })
      // A publication written without owners, as an index without account control writes it, then asked about.
      val plain = index("controlled").units(engine)
      step("a head and a publication without owners", "y" -> Queued, "z" -> Running) {
        plain.unit(_.put(source("w", "alpha", Set("reader")))).unsafeRunSync()
        plain.unit { u => val claim = u.claim(30, t0).get; assertEquals(claim.sourceId, "w"); u.accept(claim, 0, List(vector)); u.publish(claim) }.unsafeRunSync()
      }
      step("the head gets its owners: its finished job has no row", "y" -> Queued, "z" -> Running)(unit(_.put(owned("w", "ann"))))
      step("no owners are known of the published version: one rebuild is queued", "w" -> Queued, "y" -> Queued, "z" -> Running)(unit(_.backfillPublishedOwners("w")(_ => Set.empty)))
      step("and not a second one", "w" -> Queued, "y" -> Queued, "z" -> Running)(unit(_.backfillPublishedOwners("w")(_ => Set.empty)))
    } })
  }

  store.test("a claim is the unit's opening read, one statement over the queue, the job and its source in one read, the block and its read-back; a poll that finds nothing due is the opening read and the statement, and sends no block: the same at 10 and at 10 000 jobs, and beside a hundred sources whose jobs are finished") { db =>
    val expired = Some(EpochSeconds(BigDecimal(1000)))
    def measured(jobs: Int, finished: Int): (List[String], List[String], List[String]) = {
      val (due, idle) = (index(s"due-$jobs-$finished"), index(s"idle-$jobs-$finished"))
      long(watched(db, due).use { (engine, wire) => IO.blocking {
        val (store, beside) = (due.units(engine), idle.units(engine))
        // Sources whose jobs are finished: published without a chunk, each in the unit that claims it.
        load(store, (0 until finished).map(n => bare(f"done$n%05d")))
        (0 until finished).foreach(_ => store.unit { u => u.publish(u.claim(30, t0).get) }.unsafeRunSync())
        load(store, (0 until jobs).map(n => bare(f"job$n%05d")))
        // The same number of jobs that are never due: their sources expired long before the claim's time.
        load(beside, (0 until jobs).map(n => bare(f"job$n%05d", expired)))
        val cold = sent(wire)(beside.unit(_.claim(30, t0)).map(found => assertEquals(found, None))).unsafeRunSync()
        val poll = sent(wire)(beside.unit(_.claim(30, t0)).map(found => assertEquals(found, None))).unsafeRunSync()
        store.unit(_.claim(30, t0)).unsafeRunSync()
        val claim = sent(wire)(store.unit(_.claim(30, t0)).map(found => assert(found.nonEmpty))).unsafeRunSync()
        (cold, poll, claim)
      } })
    }
    val small = measured(10, 0)
    // After each statement over declared tables the engine reads the recorded floor of collection: every read checks it.
    assertEquals(small._1, List("opening read", key(Names.Rule), key(Names.Layout), s"statement over ${Names.Job}", Floor, s"statement over ${Names.Due}", Floor), "the first claim of an index over a namespace without a layout row")
    assertEquals(small._2, List("opening read", key(Names.Rule), s"statement over ${Names.Due}", Floor))
    assertEquals(small._3, List("opening read", key(Names.Rule), s"statement over ${Names.Due}", Floor, s"keys of ${Names.Job},${Names.Source}", "block", "read-back"))
    assertEquals(measured(10000, 0), small)
    assertEquals(measured(10, 100), small)
  }

  store.test("the queue is read from the first row that is left on: the rows of finished jobs are not declared again, a job queued later is found, and a unit that failed moves nothing") { db =>
    val shared = index("floor")
    long((watched(db, shared), Engines.engine(db, Engines.Units)).tupled.use { case ((engine, wire), another) => IO.blocking {
      val store = shared.units(engine)
      def unit[A](work: RetrievalUnit => A): A = store.unit(work).unsafeRunSync()
      def beginnings(work: IO[Any]): List[String] = requests(wire)(work).unsafeRunSync().filter(named(_) == s"statement over ${Names.Due}").flatMap(_.query.collect {
        case (name, value) if name.startsWith("param_snapshot_prefix_") => value.substring(shared.statements.queue(profile.id).length)
      })
      unit(_.put(bare("a")))
      load(store, List("b", "c").map(bare(_)))
      assertEquals(shared.floor, 0L)
      // A unit that purges the oldest row and then fails: what its claim read is no state of the store.
      val failed = store.unit { u => u.purge("a"); u.purge("b"); u.purge("c"); assertEquals(u.claim(30, t0), None); throw new IllegalStateException("abandoned") }.attempt.unsafeRunSync()
      assert(failed.left.exists(_.getMessage == "abandoned"))
      assertEquals(shared.floor, 0L)
      assertEquals(beginnings(store.unit(u => u.publish(u.claim(30, t0).get))), List(""), "the whole queue, while nothing is known of it")
      (1 to 2).foreach(_ => unit(u => u.publish(u.claim(30, t0).get)))
      val first = shared.floor
      assert(first > 0L, "a unit that ended well left the head of the first row its claim read")
      assertEquals(unit(_.claim(30, t0)), None)
      val empty = shared.floor
      assert(empty > first)
      // From here the statement declares the queue under the beginnings of the heads from the bound on, and no others.
      unit(_.put(bare("d")))
      val read = beginnings(store.unit(_.claim(30, t0).map(_.sourceId)).map(found => assertEquals(found, Some("d"))))
      assertEquals(read.toVector, Queue.from(empty))
      assert(read.size <= Queue.Digits + 1 && read.forall(_.nonEmpty))
      // Every head from the bound on begins with exactly one of them, and no head below it with any.
      List(empty, empty + 1, empty * 2 + 5, (1L << Queue.Digits) - 1).foreach(head => assertEquals(read.count(Queue.digits(head).startsWith), 1, head))
      List(0L, 1L, first, empty - 1).foreach(head => assertEquals(read.count(Queue.digits(head).startsWith), 0, head))
      // Another object over the namespace has seen nothing: it reads the whole queue and finds the same.
      assertEquals(index("floor").units(another).unit(_.claim(30, t0)).unsafeRunSync(), None)
    } })
  }

  store.test("two engines claim at once: of the two units, which read the same head and take the same job, one commits and the other is refused conflict-with-writer; made again it takes the next job, and no job is claimed twice") { db =>
    val shared = index("claimed-at-once")
    val writers = for {
      first <- Engines.engine(db, Engines.Units).evalTap(_.createTables(shared.tables))
      second <- Engines.engine(db, Engines.Units)
    } yield (first, second)
    long(writers.use { (first, second) =>
      val (here, beside) = (shared.units(first), index("claimed-at-once").units(second))
      val both = new CountDownLatch(2)
      // Each claims, tells the other and waits until both have: both units have read the head before either commits.
      def claimed(store: RetrievalStore): IO[Either[Throwable, Option[WorkClaim]]] = store.unit { unit => val claim = unit.claim(30, t0); both.countDown(); Engines.await(both); claim }.attempt
      for {
        _ <- here.unit(_.putAll(List("a", "b").map(id => source(id, "alpha", Set("reader")))))
        answers <- IO.both(claimed(here), claimed(beside)).map((one, two) => List(one, two))
        again <- beside.unit(_.claim(30, t0))
        last <- here.unit(_.claim(30, t0))
        backend = new ClickHouseBackend(db, first)
        jobs <- IO.blocking(List("a", "b").map(id => JobRow.of(backend.read(_.get(Names.Job, shared.statements.key(Names.base64(id))).get))))
        queue <- IO.blocking(backend.queue("claimed-at-once"))
        current <- here.read(view => answers.collect { case Right(Some(claim)) => view.requireCurrent(claim) }.size)
      } yield {
        assertEquals(answers.count(_ == Left(conflict)), 1, "the unit that lost its slot gets the store's refusal")
        assertEquals(answers.collect { case Right(found) => found.map(claim => (claim.sourceId, claim.attempt, claim.fence)) }, List(Some(("a", 1, 1L))))
        assertEquals((again.map(_.sourceId), last), (Some("b"), None))
        assertEquals(jobs.map(job => (job.state, job.attempts, job.fence)), List((Running, 1, 1L), (Running, 1, 1L)))
        assertEquals(queue.map(row => row.source -> row.due.state), Vector("a" -> Running, "b" -> Running))
        assertEquals(current, 1)
      }
    })
  }

  // Real time: the unit's duration, given short through the engine's configuration.
  store.test("a claim whose unit ends in doubt, outcome-unknown, and is made again: the claim that landed holds its job, the second claim takes the next one, and when the lost claim's lease has ended its job is claimed under a greater fence") { db =>
    val shared = index("in-doubt")
    val short = Engines.Units.copy(duration = 2.seconds)
    val proxied = for {
      proxy <- Resource.fromAutoCloseable(IO(new FaultProxy(db.server.uri)))
      engine <- Engines.over(db, short, db.wire(proxy.uri)).evalTap(_.createTables(shared.tables))
      // Another process of the service, which opens its engine when the server is back.
      beside <- Resource.eval(IO.ref(Option.empty[(ClickHouseEngine, IO[Unit])])).flatMap(held => Resource.make(IO.pure(held))(_.get.flatMap(_.fold(IO.unit)(_._2))))
    } yield (engine, proxy, beside)
    long(proxied.use { (engine, proxy, second) =>
      val store = shared.units(engine)
      val killed = new CountDownLatch(1)
      for {
        _ <- store.unit(_.putAll(List("a", "b").map(id => source(id, "alpha", Set("reader")))))
        // The block of the claim lands; its answer is lost and the server is gone beyond the unit's deadline.
        _ <- IO(proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { db.server.kill(); killed.countDown() })))
        lost <- store.unit(_.claim(30, t0)).attempt
        _ <- IO.blocking { Engines.await(killed); db.server.start() }
        // Of the service's own configuration: an engine starts only on a `control` whose bound its units make.
        beside <- Engines.engine(db, short).allocated.flatTap(opened => second.set(Some(opened))).map(_._1)
        again <- index("in-doubt").units(beside).unit(_.claim(30, t0))
        backend = new ClickHouseBackend(db, beside)
        held <- IO.blocking(backend.queue("in-doubt"))
        _ <- IO.blocking(backend.endLeases("in-doubt"))
        after <- index("in-doubt").units(beside).unit(_.claim(30, t0))
        ended <- IO.blocking(backend.queue("in-doubt"))
      } yield {
        assertEquals(lost.left.map(store.failureCode), Left(Some("outcome-unknown")))
        assertEquals(again.map(claim => (claim.sourceId, claim.attempt)), Some(("b", 1)), "the job of the claim in doubt is held: the claim had landed")
        assertEquals(held.map(row => row.source -> row.due.state), Vector("a" -> Running, "b" -> Running))
        assertEquals(after.map(claim => (claim.sourceId, claim.attempt, claim.fence)), Some(("a", 2, 2L)))
        assertEquals(ended.map(row => row.source -> row.due.state), Vector("a" -> Running, "b" -> Running))
      }
    })
  }

  /** The namespace as a binary of layout 1 left it: no row of the queue, no layout row, and no job that names one. */
  private def earlier(engine: ClickHouseEngine, namespace: String): Unit = engine.write { view =>
    val prefix = Names.base64(namespace) + "/"
    ClickHouseBackend.all(view, Names.Due, prefix).foreach(row => view.delete(Names.Due, row.key))
    ClickHouseBackend.all(view, Names.Job, prefix).foreach(row => view.put(row.copy(body = io.circe.parser.parse(row.body).toOption.get.mapObject(_.remove(JobRow.QueueField)).noSpaces)))
    if (view.get(Names.Layout, Names.base64(namespace)).nonEmpty) view.delete(Names.Layout, Names.base64(namespace))
  }.unsafeRunSync()

  store.test("a namespace of the layout before the queue: a claim is refused and names migrate; migrate gives every job that can be claimed its row, a queued one, a claimed one, one returned with a back-off, over more than one unit and again after an interruption; then the jobs are claimed in the port's order") { db =>
    val shared = index("upgraded")
    long(watched(db, shared).use { (engine, wire) => IO.blocking {
      val store = shared.units(engine)
      val backend = new ClickHouseBackend(db, engine)
      def unit[A](work: RetrievalUnit => A): A = store.unit(work).unsafeRunSync()
      val named = List("a-queued", "b-claimed", "c-returned", "d-removed", "e-published", "f-hidden").map(id => id -> source(id, "alpha", Set("reader"))).toMap
      List("b-claimed", "c-returned", "d-removed", "e-published").foreach(id => unit(_.put(named(id))))
      val b = unit(_.claim(3600, t0)).get
      val c = unit(_.claim(30, t0)).get
      assertEquals(unit(_.fail(c, t0)), Some(t0.plusSeconds(2)))
      unit(_.claim(30, t0)); unit(_.remove("d-removed"))
      unit { u => val e = u.claim(30, t0).get; u.accept(e, 0, List(vector)); u.publish(e) }
      unit(_.put(named("a-queued"))); unit(_.put(named("f-hidden").copy(eligible = false)))
      // More jobs than one unit of the step reads.
      load(store, (0 until 1100).map(n => bare(f"z$n%04d")))
      val before = backend.queue("upgraded").map(row => (row.source, row.due))
      assertEquals(before.size, 1103)
      earlier(engine, "upgraded")

      // A binary of this layout that was not told to migrate: its claim is refused, and nothing is written.
      val fresh = index("upgraded")
      val refused = intercept[RetrievalError](fresh.units(engine).unit(_.claim(30, t0)).unsafeRunSync())
      assertEquals((refused.code, refused.detail), ("config", ClickHouseRetrieval.EarlierLayout))
      assert(refused.detail.contains("run migrate"))
      // The step, interrupted after its first unit, which read a thousand jobs and wrote their rows.
      val next = engine.write(fresh.migrate(_, None)).unsafeRunSync()
      assert(next.nonEmpty, "more jobs than the first unit read")
      assertEquals(backend.read(_.get(Names.Layout, Names.base64("upgraded"))), None)
      assertEquals(intercept[RetrievalError](fresh.units(engine).unit(_.claim(30, t0)).unsafeRunSync()).code, "config")
      // Made again from the beginning: the first unit finds its jobs done and writes nothing, the second writes the rest and the number.
      val units = sent(wire)(fresh.migrate(engine)).unsafeRunSync()
      assertEquals(units.count(_ == "block"), 1)
      assertEquals(backend.read(_.get(Names.Layout, Names.base64("upgraded")).map(_.body)), Some(ClickHouseRetrieval.Layout.toString))
      // The queue is what the jobs imply, and holds what it held before: the same jobs with the same values.
      assertEquals(backend.queue("upgraded").map(row => (row.source, row.due)), before)
      assertEquals(before.collect { case (id, due) if !id.startsWith("z") => id -> due.state }, Vector("a-queued" -> Queued, "b-claimed" -> Running, "c-returned" -> Queued))
      // Again: one read of the layout's row, and nothing written.
      assertEquals(sent(wire)(fresh.migrate(engine)).unsafeRunSync(), List("opening read", key(Names.Rule), key(Names.Layout)))

      // The claim that was held when the binary changed is still the job's; once its lease has ended the jobs are claimed by id.
      val upgraded = fresh.units(engine)
      upgraded.read(_.requireCurrent(b)).unsafeRunSync()
      backend.endLeases("upgraded")
      // The order of the ids' base64url form, in which the queue's rows were read above: the three named jobs, then the first of the others.
      assertEquals(before.map(_._1).take(3), Vector("a-queued", "b-claimed", "c-returned"))
      assertEquals(List.fill(4)(upgraded.unit(_.claim(30, t0.plusSeconds(2))).unsafeRunSync().map(claim => (claim.sourceId, claim.attempt))),
        List(Some(("a-queued", 1)), Some(("b-claimed", 2)), Some(("c-returned", 2)), Some((before(3)._1, 1))))
      backend.queue("upgraded")

      // A namespace that a later binary laid out is refused by the step and by a claim.
      engine.write(_.put(Row(Names.Layout, Names.base64("later"), (ClickHouseRetrieval.Layout + 1).toString, Columns.empty))).unsafeRunSync()
      val later = index("later")
      assertEquals(intercept[RetrievalError](later.migrate(engine).unsafeRunSync()).detail, ClickHouseRetrieval.OtherLayout)
      assertEquals(intercept[RetrievalError](later.units(engine).unit(_.claim(30, t0)).unsafeRunSync()).detail, ClickHouseRetrieval.OtherLayout)
      assertEquals(refusal(intercept[RetrievalError](later.units(engine).unit(_.claim(30, t0)).unsafeRunSync())), "config")
    } })
  }

  test("the beginnings of the heads from a bound on: every head from it on begins with exactly one of them, no head below it with any, for bounds of every length") {
    val random = new scala.util.Random(20261203L)
    val bounds = List(1L, 2L, 3L, 7L, 8L, 1023L, 1024L, (1L << Queue.Digits) - 1) ++ List.fill(200)(random.nextLong(1L << random.nextInt(Queue.Digits + 1)).max(1L))
    assertEquals(Queue.from(0L), Vector(""))
    bounds.foreach { bound =>
      val beginnings = Queue.from(bound)
      assert(beginnings.size <= Queue.Digits + 1)
      val heads = List(bound, bound + 1, bound - 1, bound / 2, bound * 2, 0L, (1L << Queue.Digits) - 1) ++ List.fill(50)(random.nextLong(1L << Queue.Digits)) ++ List.fill(50)(random.nextLong(bound * 4))
      heads.filter(head => head >= 0L && head < (1L << Queue.Digits)).foreach(head => assertEquals(beginnings.count(Queue.digits(head).startsWith), if (head >= bound) 1 else 0, (bound, head)))
    }
    assert(Queue.digits(5L) < Queue.digits(6L) && Queue.digits(255L) < Queue.digits(256L) && Queue.head(Queue.digits(123456789L)) == 123456789L)
  }
}
