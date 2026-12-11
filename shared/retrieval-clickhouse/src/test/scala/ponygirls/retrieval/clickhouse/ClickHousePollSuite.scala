package ponygirls.retrieval.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.time.Instant
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}
import ponygirls.auth.{IndexingChoice, IndexingPolicy}
import ponygirls.clickhouse.{ClickHouseEngine, Engines, RecordingWire, ServerSuite, TestDatabase, WireRequest}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** The store's own claim (`RetrievalStore.claim`, the indexing worker's poll) on this store, against the owned
  * server: a look in a unit that only reads, and a unit that writes only for a job the look found due, in which the
  * claim is decided again. What a poll that finds nothing due sends and waits for; a job that another unit takes
  * between the look and the unit; two engines that poll one index; and that the look finds a job exactly when a claim
  * does. Each case has a database of its own. The contract's cases of a claim, each made by this call as well
  * (`BackendSuite.claimed`), are beside this suite. */
final class ClickHousePollSuite extends ServerSuite with SentStatements {
  import ControlledFixtures.{profile, refusal, source, vector}
  private val Window = CandidatePolicy.candidatesPerLeg
  private val t0 = Instant.parse("2030-01-01T00:00:00Z")
  private val Running = JobState.Running
  private val conflict = StorageFailure(StorageFailureClass.ConflictWithWriter, None)
  private val past = Some(EpochSeconds(BigDecimal(1000)))
  private def index(namespace: String, policy: Option[IndexingPolicy] = None): ClickHouseRetrieval = new ClickHouseRetrieval(namespace, Some(profile), Window, policy.map(TestPreferences.rows))
  private def one(id: String, expires: Option[EpochSeconds] = None): SourceProjection = source(id, "alpha", Set("reader")).copy(expiresAt = expires)
  /** The index as a store over `engine`, as a service's worker has it, with what a case does between the two units of
    * a claim that found a job due: after the look has ended, before the unit that writes is asked for
    * (`ClickHouseRetrieval.units` with its hook; a service's store has none). `opened`: what the case does inside the
    * look, after its opening read and before it asks the queue. */
  private final class Polled(index: ClickHouseRetrieval, engine: ClickHouseEngine, between: IO[Unit], opened: () => Unit = () => ()) {
    val store: RetrievalStore = index.units(engine, between, opened)
  }
  /** An engine whose statements are recorded, with the index's tables. */
  private def watched(db: TestDatabase, index: ClickHouseRetrieval): Resource[IO, (ClickHouseEngine, RecordingWire)] = {
    val wire = new RecordingWire(db.wire())
    Engines.over(db, Engines.Units, wire).evalTap(_.createTables(index.tables)).map(_ -> wire)
  }
  /** [[named]], and the two statements that only an engine's units that write send: the registration of its writer,
    * before its first unit, and a page of the chain of headers, where the head has moved since its last unit. */
  private def what(request: WireRequest): String = {
    val text = statement(request)
    if (text.startsWith("INSERT INTO incarnation")) "registration" else if (text.startsWith("SELECT arrayMap(link -> link.1, links) AS slots")) "chain page" else named(request)
  }
  private val ofUnitsThatWrite = Set("registration", "chain page", "block", "read-back")
  private val idle = new EmbeddingClient {
    def documents(text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("nothing is claimed"))
    def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
  }
  private def job(backend: ClickHouseBackend, index: ClickHouseRetrieval, id: String): Option[JobRow] = backend.read(_.get(Names.Job, index.statements.key(Names.base64(id)))).map(JobRow.of)

  store.test("a poll that finds nothing due sends nothing through the writers' queue: the store's own claim, and the worker's poll, are the opening read of a unit that only reads and the statement over the queue, in an engine whose writer has not registered; and they return while a unit that writes is held open in that engine and another waits behind it") { db =>
    val shared = index("idle")
    run((watched(db, shared), Engines.engine(db, Engines.Units)).tupled.use { case ((engine, wire), loader) =>
      val (store, load) = (new Polled(shared, engine, IO.raiseError(new AssertionError("no job is due: no unit that writes follows a look"))).store, index("idle").units(loader))
      val events = new ConcurrentLinkedQueue[IndexingEvent]()
      val worker = new IndexingWorker(store, idle, 1, 30, 100.millis, IO.pure(t0), event => IO(events.add(event)).void)
      val (begun, release) = (new CountDownLatch(1), new CountDownLatch(1))
      val ran = new AtomicBoolean(false)
      val nothing = store.claim(30, t0).map(found => assertEquals(found, None))
      val polled = worker.once.map(found => assertEquals(found, false))
      for {
        // Through another engine, as another process. A job that is finished, whose row of the queue is deleted; then
        // jobs that are not due: a source that expired, a claimed job whose lease runs, a returned job whose back-off lasts.
        _ <- load.unit(_.put(one("finished").copy(chunks = Nil))) *> load.unit(unit => unit.publish(unit.claim(30, t0).get))
        _ <- load.unit(_.putAll(List(one("expired", past), one("held"), one("returned"))))
        _ <- load.unit(_.claim(3600, t0)).map(found => assertEquals(found.map(_.sourceId), Some("held")))
        _ <- load.unit(unit => unit.fail(unit.claim(3600, t0).get, t0)).map(retry => assertEquals(retry, Some(t0.plusSeconds(2))))
        cold <- sent(wire)(nothing)
        floor <- IO(shared.floor)
        asked <- requests(wire)(nothing)
        poll = asked.map(named)
        declared = asked.filter(named(_) == s"statement over ${Names.Due}").flatMap(_.query.collect {
          case (name, value) if name.startsWith("param_snapshot_prefix_") => value.substring(shared.statements.queue(profile.id).length)
        })
        once <- sent(wire)(polled)
        before <- IO(wire.requests.map(what))
        // A unit that writes, of another caller, is held open in this engine's queue of writers; a second one waits behind it.
        holding <- store.unit { _ => begun.countDown(); Engines.await(release) }.start
        during <- (for {
          _ <- IO.blocking(Engines.await(begun))
          waiting <- Engines.arriving(engine)(_ => ran.set(true))
          during <- sent(wire)((nothing *> polled).replicateA_(3)).timeout(10.seconds)
          behind <- IO(ran.get)
        } yield (during, behind, waiting)).guarantee(IO(release.countDown()))
        _ <- holding.joinWithNever *> during._3
        after <- IO(wire.requests.map(what))
        // The same poll in a unit of the caller, as a worker polled before the store had the call: a unit that may write.
        inUnit <- sent(wire)(store.unit(_.claim(30, t0)).map(found => assertEquals(found, None)))
        queue <- IO.blocking(new ClickHouseBackend(db, loader).queue("idle"))
      } yield {
        // After each statement over declared tables the engine reads the recorded floor of collection, here and in every poll.
        assertEquals(cold, List("opening read", key(Names.Rule), key(Names.Layout), s"statement over ${Names.Job}", Floor, s"statement over ${Names.Due}", Floor), "the first poll of an index over a namespace without a layout row")
        assertEquals((floor > 0L, Some(floor)), (true, queue.map(_.at).minOption), "a look that ended well leaves the index the bound it found, the head of the oldest row that is left, as a unit with a claim does")
        assertEquals(declared.toVector, Queue.from(floor), "and the next look declares the queue from that bound on")
        assertEquals(poll, List("opening read", key(Names.Rule), s"statement over ${Names.Due}", Floor))
        assertEquals(once, poll, "the worker's poll is the store's own claim")
        assertEquals(before.filter(ofUnitsThatWrite), Nil, "the engine has run no unit that writes: its writer has not registered, and no block was sent")
        assertEquals(during._1, List.fill(6)(poll).flatten, "three polls of the store and three of the worker, while the queue of writers is held")
        assertEquals(during._2, false, "the unit that waits in the queue has not run: the polls did not wait for it")
        assertEquals(ran.get, true)
        assertEquals(after.count(_ == "registration"), 1, "the held unit registered the engine's writer; no poll did")
        assertEquals(after.count(_ == "block"), 0, "nobody wrote")
        assertEquals(inUnit, poll, "the statements are those of the poll in a unit of the caller, which waits in the queue of writers")
        assertEquals(events.asScala.toList, Nil)
        assertEquals(queue.map(row => row.source -> row.due.state), Vector("expired" -> JobState.Queued, "held" -> Running, "returned" -> JobState.Queued))
      }
    })
  }

  store.test("a job that the look found due and another unit took before the unit that writes began is not claimed twice: the claim is decided again at that unit's state and answers the next due job, or none when the other unit took, finished or purged every job; no fence and no attempt is counted for the job it did not get") { db =>
    val shared = index("between")
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(shared.tables)).use { engine =>
      // Another caller of the same store, with units of its own; and what it does between the look and the unit of each claim of the store under test.
      val other = index("between").units(engine)
      val backend = new ClickHouseBackend(db, engine)
      val next = new AtomicReference[IO[Any]](IO.unit)
      val looked = new AtomicInteger()
      val store = new Polled(shared, engine, IO.defer { looked.incrementAndGet(); next.getAndSet(IO.unit) }.void).store
      def between[A](step: IO[A]): IO[IO[A]] = IO.deferred[A].flatMap(result => IO(next.set(step.flatMap(result.complete))).as(result.get))
      def state(id: String): IO[Option[(JobState, Int, Long)]] = IO.blocking(job(backend, shared, id).map(row => (row.state, row.attempts, row.fence)))
      def named(claim: Option[WorkClaim]): Option[(String, Int, Long)] = claim.map(found => (found.sourceId, found.attempt, found.fence))
      for {
        _ <- other.unit(_.putAll(List(one("a"), one("b"))))
        // The look finds a due; the other caller's unit takes it; the unit that writes decides again and takes b.
        taken <- between(other.unit(_.claim(30, t0)))
        mine <- store.claim(30, t0)
        theirs <- taken
        first <- (state("a"), state("b")).tupled
        current <- store.read(view => List(mine, theirs).flatten.map(view.requireCurrent).size)
        // Nothing is due: the look finds none, and nothing runs between two units, since there is no second one.
        none <- store.claim(30, t0)
        idle <- IO(looked.get)
        // The leases end. The look finds a due; the other caller takes a and b in one unit: none is left to decide for.
        _ <- IO.blocking(backend.endLeases("between"))
        both <- between(other.unit(unit => List(unit.claim(30, t0), unit.claim(30, t0))))
        left <- store.claim(30, t0)
        again <- both
        second <- (state("a"), state("b")).tupled
        // The leases end. The look finds a due; the other caller publishes it in the unit that claims it: b is the next.
        _ <- IO.blocking(backend.endLeases("between"))
        published <- between(other.unit { unit => val claim = unit.claim(30, t0).get; unit.accept(claim, 0, List(vector)); unit.publish(claim); claim })
        following <- store.claim(30, t0)
        finished <- published
        third <- (state("a"), state("b")).tupled
        // The lease ends. The look finds b due; the other caller purges its source: nothing is left.
        _ <- IO.blocking(backend.endLeases("between"))
        purged <- between(other.unit(_.purge("b")))
        gone <- store.claim(30, t0)
        _ <- purged
        last <- (state("a"), state("b")).tupled
        runs <- IO(looked.get)
        queue <- IO.blocking(backend.queue("between"))
      } yield {
        assertEquals((named(theirs), named(mine)), (Some(("a", 1, 1L)), Some(("b", 1, 1L))), "the job the look found is the other caller's; the claim took the next")
        assertEquals(first, (Some((Running, 1, 1L)), Some((Running, 1, 1L))), "each job was claimed once")
        assertEquals(current, 2)
        assertEquals((none, idle), (None, 1), "a look that finds nothing due is followed by no unit")
        assertEquals((again.map(named), left), (List(Some(("a", 2, 2L)), Some(("b", 2, 2L))), None))
        assertEquals(second, (Some((Running, 2, 2L)), Some((Running, 2, 2L))), "the claim that found nothing left counted nothing")
        assertEquals((finished.sourceId, finished.attempt, named(following)), ("a", 3, Some(("b", 3, 3L))))
        assertEquals(third, (Some((JobState.Complete, 3, 3L)), Some((Running, 3, 3L))))
        assertEquals((gone, last), (None, (Some((JobState.Complete, 3, 3L)), None)))
        assertEquals(runs, 4, "the case came between the look and the unit of each claim whose look found a job, and of no other")
        assertEquals(queue, Vector.empty)
      }
    })
  }

  store.test("a poll whose look opened before a commit replaced the due job, and asks the queue after a later poll of the same index has moved the bound of the queue past that job, finds the job its own state holds: it asks under no bound learned at a later state. Its unit that writes decides again and claims the job that replaced it, once, and the later poll's unit finds nothing left") { db =>
    val shared = index("bound-of-a-later-state")
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(shared.tables)).use { engine =>
      val backend = new ClickHouseBackend(db, engine)
      val plain = shared.units(engine)
      val (opened, resume, looked, proceed) = (new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1))
      // Two polls of one process, over the one object of the index. The first waits inside its look, after the opening
      // read and before it asks the queue; the second waits between its look and its unit.
      val first = new Polled(shared, engine, IO.unit, () => { opened.countDown(); Engines.await(resume) }).store
      val second = new Polled(shared, engine, IO.blocking { looked.countDown(); Engines.await(proceed) }).store
      (for {
        _ <- plain.unit(_.put(one("j")))
        early <- first.claim(30, t0).start
        _ <- IO.blocking(Engines.await(opened))
        // One unit removes the job the first poll's state holds and queues another, whose row is under a later head.
        _ <- plain.unit { unit => unit.purge("j"); unit.put(one("k")) }
        late <- second.claim(30, t0).start
        _ <- IO.blocking(Engines.await(looked))
        bound <- IO(shared.floor)
        rows <- IO.blocking(backend.queue("bound-of-a-later-state"))
        _ <- IO(resume.countDown())
        claimed <- early.joinWithNever
        _ <- IO(proceed.countDown())
        left <- late.joinWithNever
        replaced <- IO.blocking(List("j", "k").map(id => job(backend, shared, id).map(row => (row.state, row.attempts, row.fence))))
      } yield {
        assertEquals((rows.map(_.source), Some(bound)), (Vector("k"), rows.map(_.at).headOption), "the later look found the replacing job's row the oldest and left the index its head")
        assert(bound > 0L, "the row of the job that was replaced lay below that bound")
        assertEquals(claimed.map(claim => (claim.sourceId, claim.attempt, claim.fence)), Some(("k", 1, 1L)), "the earlier poll found a job due at its own state, and its unit claimed the job that is due now")
        assertEquals(left, None, "the later poll's unit decides again and finds the job claimed")
        assertEquals(replaced, List(None, Some((Running, 1, 1L))))
      }).guarantee(IO { resume.countDown(); proceed.countDown() })
    })
  }

  store.test("a poll whose look opened in a namespace of the layout before the queue is refused config although a later poll of the same index has found the namespace laid out meanwhile: it takes the layout from no later state than its own. The later poll's unit claims the job that the migration queued") { db =>
    val shared = index("layout-of-a-later-state")
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(shared.tables)).use { engine =>
      val (opened, resume, looked, proceed) = (new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1))
      val first = new Polled(shared, engine, IO.unit, () => { opened.countDown(); Engines.await(resume) }).store
      val second = new Polled(shared, engine, IO.blocking { looked.countDown(); Engines.await(proceed) }).store
      (for {
        _ <- shared.units(engine).unit(_.put(one("one")))
        // As a binary of layout 1 left it: the due job names no row of the queue, and there is none; no layout row.
        _ <- engine.write { view =>
          ClickHouseBackend.all(view, Names.Due, shared.statements.prefix).foreach(row => view.delete(Names.Due, row.key))
          view.get(Names.Job, shared.statements.key(Names.base64("one"))).foreach(row => view.put(row.copy(body = io.circe.parser.parse(row.body).toOption.get.mapObject(_.remove(JobRow.QueueField)).noSpaces)))
        }
        early <- first.claim(30, t0).attempt.start
        _ <- IO.blocking(Engines.await(opened))
        // The first poll's state is of layout 1. The namespace is migrated, and a later poll finds it laid out and the job due.
        _ <- shared.migrate(engine)
        late <- second.claim(30, t0).start
        _ <- IO.blocking(Engines.await(looked))
        _ <- IO(resume.countDown())
        refused <- early.joinWithNever
        _ <- IO(proceed.countDown())
        claimed <- late.joinWithNever
      } yield {
        assertEquals(refused.left.map { case error: RetrievalError => (error.code, error.detail) }, Left(("config", ClickHouseRetrieval.EarlierLayout)), "the earlier poll checks the layout of its own state")
        assertEquals(claimed.map(claim => (claim.sourceId, claim.attempt)), Some(("one", 1)))
      }).guarantee(IO { resume.countDown(); proceed.countDown() })
    })
  }

  store.test("a unit that took a row out of the queue before it claimed leaves the index no bound: a poll whose look opened at the head of that unit, before it, still finds the job its own state holds, and its unit claims the next due job") { db =>
    val shared = index("bound-of-a-unit-that-deleted")
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(shared.tables)).use { engine =>
      val plain = shared.units(engine)
      val (opened, resume) = (new CountDownLatch(1), new CountDownLatch(1))
      val first = new Polled(shared, engine, IO.unit, () => { opened.countDown(); Engines.await(resume) }).store
      (for {
        _ <- plain.unit(_.put(one("j")))
        early <- first.claim(30, t0).start
        _ <- IO.blocking(Engines.await(opened))
        // At the head the look opened at: one unit of the same store purges the due job, queues two others and claims the first.
        taken <- plain.unit { unit => unit.purge("j"); unit.putAll(List(one("k"), one("m"))); unit.claim(30, t0) }
        bound <- IO(shared.floor)
        _ <- IO(resume.countDown())
        claimed <- early.joinWithNever
      } yield {
        assertEquals((taken.map(_.sourceId), bound), (Some("k"), 0L), "the unit's claim saw the queue without the row the unit had deleted: that is no bound of the committed state at its head")
        assertEquals(claimed.map(claim => (claim.sourceId, claim.attempt, claim.fence)), Some(("m", 1, 1L)), "the poll found a job due at its own state, and its unit claimed the job that is due now")
      }).guarantee(IO(resume.countDown()))
    })
  }

  store.test("a unit that purged the job of the layout before the queue and then claimed leaves the index no layout: a poll whose look opened at the head of that unit, before it, is refused config at its own state, which holds that job") { db =>
    val shared = index("layout-of-a-unit-that-wrote")
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(shared.tables)).use { engine =>
      val plain = shared.units(engine)
      val (opened, resume) = (new CountDownLatch(1), new CountDownLatch(1))
      val first = new Polled(shared, engine, IO.unit, () => { opened.countDown(); Engines.await(resume) }).store
      (for {
        _ <- plain.unit(_.put(one("one")))
        // As a binary of layout 1 left it: the due job names no row of the queue, and there is none; no layout row.
        _ <- engine.write { view =>
          ClickHouseBackend.all(view, Names.Due, shared.statements.prefix).foreach(row => view.delete(Names.Due, row.key))
          view.get(Names.Job, shared.statements.key(Names.base64("one"))).foreach(row => view.put(row.copy(body = io.circe.parser.parse(row.body).toOption.get.mapObject(_.remove(JobRow.QueueField)).noSpaces)))
        }
        early <- first.claim(30, t0).attempt.start
        _ <- IO.blocking(Engines.await(opened))
        // At the head the look opened at: a unit of the same store purges the job's source and then claims. Its own
        // state holds no job of layout 1, so its check of the layout passes; the committed state at its head holds one.
        found <- plain.unit { unit => unit.purge("one"); unit.claim(30, t0) }
        _ <- IO(resume.countDown())
        refused <- early.joinWithNever
      } yield {
        assertEquals(found, None)
        assertEquals(refused.left.map { case error: RetrievalError => (error.code, error.detail) }, Left(("config", ClickHouseRetrieval.EarlierLayout)), "the poll checks the layout of its own state: the unit that wrote a job's row before it checked left the index none")
      }).guarantee(IO(resume.countDown()))
    })
  }

  store.test("two workers that poll one index through two engines never hold the same claim: where both looks found the same job due, one unit claims it and the other is refused conflict-with-writer or decides again; asked again as a worker asks, the two claim every due job once") { db =>
    val shared = index("two-pollers")
    val engines = for {
      first <- Engines.engine(db, Engines.Units).evalTap(_.createTables(shared.tables))
      second <- Engines.engine(db, Engines.Units)
    } yield (first, second)
    run(engines.use { (first, second) =>
      val ids = (0 until 8).map(n => s"job-$n").toList
      // Each claim that found a job due tells the other poller and waits until both have looked: at their first claims both found the same job.
      val both = new CountDownLatch(2)
      val met = IO.blocking { both.countDown(); Engines.await(both) }
      val (here, beside) = (new Polled(shared, first, met).store, new Polled(index("two-pollers"), second, met).store)
      // As a worker's `run` asks: again after a claim, and again after a claim that the store refused; until nothing is due.
      def polled(store: RetrievalStore, held: List[WorkClaim], refusals: Int): IO[(List[WorkClaim], Int)] = store.claim(30, t0).attempt.flatMap {
        case Right(Some(claim)) => polled(store, claim :: held, refusals)
        case Right(None) => IO.pure((held, refusals))
        case Left(refused) if refused == conflict => polled(store, held, refusals + 1)
        case Left(other) => IO.raiseError(other)
      }
      val backend = new ClickHouseBackend(db, first)
      for {
        _ <- here.unit(_.putAll(ids.map(one(_))))
        held <- IO.both(polled(here, Nil, 0), polled(beside, Nil, 0))
        claims = held._1._1 ++ held._2._1
        current <- beside.read(view => claims.map(view.requireCurrent).size)
        jobs <- IO.blocking(ids.map(id => job(backend, shared, id).map(row => (row.state, row.attempts, row.fence))))
        queue <- IO.blocking(backend.queue("two-pollers"))
      } yield {
        assertEquals(claims.map(_.sourceId).sorted, ids, "every due job is held by one claim, and none by two")
        assertEquals(claims.map(claim => (claim.attempt, claim.fence)).distinct, List((1, 1L)))
        assertEquals(current, ids.size, "every claim that was answered is current")
        assertEquals(jobs, ids.map(_ => Some((Running, 1, 1L))), "no job was claimed a second time")
        assertEquals(queue.map(row => row.source -> row.due.state), ids.map(_ -> Running).toVector)
        // Whatever the refusals were, they were the store's and cost no job anything.
        assert(held._1._2 + held._2._2 <= ids.size, s"refusals ${held._1._2} and ${held._2._2}")
      }
    })
  }

  /** The look and the claim asked about one index at one instant, at a store where nothing else runs: what the look
    * answers in a unit that only reads; whether the store's own claim then opened a unit that writes (a second opening
    * read); what that claim answered; and, where it answered none, what a claim in a unit of the caller answers at the
    * same state. `expected`: the source and the attempt of the claim where both are to find the job, None where
    * neither is. Returns the claim. */
  private def agreed(engine: ClickHouseEngine, wire: RecordingWire)(what: String, index: ClickHouseRetrieval, at: Instant, expected: Option[(String, Int)]): IO[Option[WorkClaim]] = {
    val store = index.units(engine)
    for {
      looked <- engine.read(view => new RetrievalViews(index, view).due(30, at))
      before <- IO(wire.requests.size)
      answered <- store.claim(30, at)
      units <- IO(wire.requests.drop(before).map(named).count(_ == "opening read"))
      inUnit <- if (answered.isEmpty) store.unit(_.claim(30, at)) else IO.pure(None)
    } yield {
      assertEquals(looked, expected.nonEmpty, s"$what: the look")
      assertEquals(units, if (expected.nonEmpty) 2 else 1, s"$what: a unit that writes follows the look exactly when the look found a job due")
      assertEquals(answered.map(claim => (claim.sourceId, claim.attempt)), expected, s"$what: the store's own claim")
      assertEquals(inUnit, None, s"$what: a claim in a unit of the caller, where the look found none")
      answered
    }
  }

  store.test("the look finds a job due exactly when a claim does, for the jobs that stay in the queue: one returned with a retry time ahead and once that time has come, one claimed while its lease runs and once it has ended, one whose source expired and once it expires later, and one that fails on every attempt, at each of three attempts") { db =>
    val indexes = List("retry", "lease", "expired", "failing").map(namespace => namespace -> index(namespace)).toMap
    run(watched(db, indexes("retry")).use { (engine, wire) =>
      val backend = new ClickHouseBackend(db, engine)
      val agree = agreed(engine, wire)
      def put(namespace: String, projected: SourceProjection): IO[Unit] = indexes(namespace).units(engine).unit(_.put(projected))
      def returned(namespace: String, claim: Option[WorkClaim], at: Instant): IO[Option[Instant]] = indexes(namespace).units(engine).unit(_.fail(claim.get, at))
      for {
        _ <- put("retry", one("one"))
        first <- agree("queued by a projection", indexes("retry"), t0, Some(("one", 1)))
        retry <- returned("retry", first, t0)
        _ <- agree("returned, its retry time a second ahead", indexes("retry"), t0.plusSeconds(1), None)
        _ <- agree("returned, its retry time come", indexes("retry"), t0.plusSeconds(2), Some(("one", 2)))

        _ <- put("lease", one("one"))
        _ <- agree("queued", indexes("lease"), t0, Some(("one", 1)))
        _ <- agree("claimed, its lease running", indexes("lease"), t0, None)
        _ <- IO.blocking(backend.endLeases("lease"))
        _ <- agree("claimed, its lease ended", indexes("lease"), t0, Some(("one", 2)))

        _ <- put("expired", one("one", past))
        _ <- agree("queued, its source expired", indexes("expired"), t0, None)
        _ <- put("expired", one("one", Some(EpochSeconds.fromInstant(t0.plusSeconds(1)))))
        _ <- agree("queued, its source to expire a second after the claim's time", indexes("expired"), t0, Some(("one", 1)))
        _ <- IO.blocking(backend.endLeases("expired"))
        _ <- agree("claimed, its lease ended, its source expired at the claim's time", indexes("expired"), t0.plusSeconds(1), None)

        // No number of attempts is final: the job is returned with a back-off each time and is due again when it is over.
        _ <- put("failing", one("one"))
        ends <- (1 to 3).toList.foldLeftM(t0) { (at, attempt) =>
          for {
            claim <- agree(s"attempt $attempt, due", indexes("failing"), at, Some(("one", attempt)))
            again <- returned("failing", claim, at)
            _ = assertEquals(again, Some(at.plusNanos(RetrievalUnit.retryDelay(attempt).toNanos)))
            _ <- agree(s"attempt $attempt returned, its back-off lasting", indexes("failing"), again.get.minusSeconds(1), None)
          } yield again.get
        }
        queues <- IO.blocking(indexes.keys.toList.sorted.map(namespace => namespace -> backend.queue(namespace).map(row => row.due.state)))
      } yield {
        assertEquals(retry, Some(t0.plusSeconds(2)))
        assertEquals(ends, t0.plusSeconds(14))
        assertEquals(queues, List("expired" -> Vector(Running), "failing" -> Vector(JobState.Queued), "lease" -> Vector(Running), "retry" -> Vector(Running)))
      }
    })
  }

  store.test("in an account-controlled index the look finds a job due exactly when a claim does: a claimed job when an owner's preference has changed since, and not while that owner refuses; a head without owners never, and once it has owners who allow; a head parked while its owner refused, once the owner allows") { db =>
    val policy = IndexingPolicy.defaults
    val indexes = List("changed", "ownerless", "parked").map(namespace => namespace -> index(namespace, Some(policy))).toMap
    run(watched(db, indexes("changed")).use { (engine, wire) =>
      val backend = new ClickHouseBackend(db, engine)
      val agree = agreed(engine, wire)
      def owned(owner: String): SourceProjection = one("one").copy(owners = Set(owner))
      def put(namespace: String, projected: SourceProjection): IO[Unit] = indexes(namespace).units(engine).unit(_.put(projected))
      def choose(owner: String, choice: IndexingChoice): IO[Unit] = IO.blocking(backend.choose(policy, owner, choice))
      for {
        _ <- put("changed", owned("ann"))
        first <- agree("queued, its owner allows", indexes("changed"), t0, Some(("one", 1)))
        _ <- agree("claimed under its owners' preferences, its lease running", indexes("changed"), t0, None)
        _ <- choose("ann", IndexingChoice.Disable)
        _ <- agree("claimed, its owner refuses", indexes("changed"), t0, None)
        _ <- choose("ann", IndexingChoice.Enable)
        again <- agree("claimed, its owner's preference changed and back: due at once, its lease still running", indexes("changed"), t0, Some(("one", 2)))

        _ <- put("ownerless", one("one"))
        _ <- agree("a head without owners", indexes("ownerless"), t0, None)
        _ <- put("ownerless", owned("bob"))
        _ <- agree("the head projected with an owner who allows", indexes("ownerless"), t0, Some(("one", 1)))

        _ <- choose("cyd", IndexingChoice.Disable)
        _ <- put("parked", owned("cyd"))
        _ <- agree("a head parked while its owner refuses", indexes("parked"), t0, None)
        _ <- choose("cyd", IndexingChoice.Enable)
        _ <- agree("the parked head, its owner allowing", indexes("parked"), t0, Some(("one", 1)))
        queues <- IO.blocking(indexes.keys.toList.sorted.map(namespace => namespace -> backend.queue(namespace).map(row => row.due.state)))
      } yield {
        assert(again.get.preferenceEpoch > first.get.preferenceEpoch && again.get.fence > first.get.fence, "the claim taken again is under the owners' new fence")
        assertEquals(queues, List("changed" -> Vector(Running), "ownerless" -> Vector(Running), "parked" -> Vector(Running)))
      }
    })
  }

  store.test("the refusals of a claim are the look's, and no unit that writes is opened for them: a lease outside its bounds where nothing is due and where a job is, in an engine whose writer has not registered; a namespace of the layout before the queue is refused config by the store's own claim as by a claim in a unit, at every call") { db =>
    val (shared, old) = (index("refused"), index("earlier"))
    run((watched(db, shared), Engines.engine(db, Engines.Units)).tupled.use { case ((engine, wire), loader) =>
      val (store, load) = (shared.units(engine), index("refused").units(loader))
      def refusedLease: IO[List[String]] = List(0, -1, RetrievalUnit.MaxLeaseSeconds + 1).traverse(seconds => store.claim(seconds, t0).attempt.map(_.fold(refusal, found => s"answered $found")))
      for {
        empty <- sent(wire)(refusedLease.map(codes => assertEquals(codes, List.fill(3)("invalid"))))
        _ <- load.unit(_.put(one("one")))
        due <- sent(wire)(refusedLease.map(codes => assertEquals(codes, List.fill(3)("invalid"))))
        before <- IO(wire.requests.map(what))
        claim <- store.claim(30, t0)
        // A namespace as a binary of layout 1 left it: a queued job that names no row of the queue, no row of the queue, no layout row.
        _ <- index("earlier").units(loader).unit(_.put(one("one")))
        _ <- loader.write { view =>
          val key = old.statements.key(Names.base64("one"))
          ClickHouseBackend.all(view, Names.Due, old.statements.prefix).foreach(row => view.delete(Names.Due, row.key))
          view.get(Names.Job, key).foreach(row => view.put(row.copy(body = io.circe.parser.parse(row.body).toOption.get.mapObject(_.remove(JobRow.QueueField)).noSpaces)))
        }
        asked <- sent(wire)(List(old.units(engine).claim(30, t0), old.units(engine).claim(30, t0), old.units(engine).unit(_.claim(30, t0))).traverse(_.attempt).map { answers =>
          assertEquals(answers.map(_.left.map { case refused: RetrievalError => (refused.code, refused.detail) }), List.fill(3)(Left(("config", ClickHouseRetrieval.EarlierLayout))))
        })
      } yield {
        assertEquals(empty, List.fill(3)("opening read"), "refused before anything is asked of the queue")
        assertEquals(due, empty)
        assertEquals(before.filter(ofUnitsThatWrite), Nil, "no unit that writes was opened for a refused claim")
        assertEquals(claim.map(found => (found.sourceId, found.attempt)), Some(("one", 1)), "the refused claims claimed nothing")
        assertEquals(asked.count(_ == "opening read"), 3, "each refused by the unit that asked first: the look of the store's own claim, the unit of the caller")
        assertEquals(asked.filter(_ == "block"), Nil)
      }
    })
  }
}
