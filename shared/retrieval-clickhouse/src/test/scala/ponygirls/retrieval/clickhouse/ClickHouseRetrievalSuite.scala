package ponygirls.retrieval.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseFailure, Columns, Engines, Row, ServerSuite, TestDatabase}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** What only this store has, against the owned server: a second writer on the same database, vectors that a refused
  * `accept` left in their table, a kill of the server, the worker under a real refusal, and the name space the index
  * shares its tables in. Each case has a database of its own. */
final class ClickHouseRetrievalSuite extends ServerSuite {
  import ControlledFixtures.{profile, provenance, query, refusal, source, vector}
  private val Window = CandidatePolicy.candidatesPerLeg
  private val conflict = StorageFailure(StorageFailureClass.ConflictWithWriter, None)
  private def index(namespace: String): ClickHouseRetrieval = new ClickHouseRetrieval(namespace, Some(profile), Window, None)
  /** Two engines over one database: two writers that share nothing but the tables, as two processes of a service do. */
  private def writers(db: TestDatabase, index: ClickHouseRetrieval): Resource[IO, (ClickHouseEngine, ClickHouseEngine)] = for {
    first <- Engines.engine(db, Engines.Units)
    second <- Engines.engine(db, Engines.Units)
    _ <- Resource.eval(first.createTables(index.tables))
  } yield (first, second)
  private def count(db: TestDatabase, table: String, where: String): Long = db.rows(s"SELECT count() AS rows FROM $table WHERE $where").head.whole("rows")
  private def semantic(store: RetrievalStore, wanted: List[Double]): IO[RetrievalPage] = store.read(_.search(query(RetrievalMode.Semantic), Some(wanted)))
  private def lexical(store: RetrievalStore): IO[RetrievalPage] = store.read(_.search(query(RetrievalMode.Lexical), None))

  store.test("dropping the attempt that bound an empty namespace does not leave the next projection unbound") { db =>
    val shared = index("binding-in-attempt")
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(shared.tables)).use { engine =>
      engine.write { view =>
        val unit = shared.on(view)
        intercept[NoSuchElementException](view.attempt { unit.put(source("dropped", "alpha", Set("reader"))); throw new NoSuchElementException })
        unit.put(source("kept", "alpha", Set("reader")))
      } *> lexical(shared.units(engine)).map(page => assertEquals(page.hits.map(_.id), List("kept")))
    })
  }

  store.test("two engines on one database: of two units that read the same head the second to commit is refused conflict-with-writer, and nothing of it is visible although its chunks landed") { db =>
    val shared = index("two-writers")
    run(writers(db, shared).use { (first, second) =>
      val (here, beside) = (shared.units(first), shared.units(second))
      for {
        lost <- here.unit { unit =>
          unit.put(source("loser", "alpha loser", Set("reader")))
          // Beside this unit the other engine commits: the head moves before this unit's block is sent.
          beside.unit(_.put(source("winner", "alpha winner", Set("reader")))).unsafeRunSync()
        }.attempt
        landed <- IO.blocking(count(db, Names.Chunks.name, "body = 'alpha loser'"))
        found <- lexical(here)
        seen <- here.read(view => (view.visible(query(RetrievalMode.Lexical), "loser"), view.visible(query(RetrievalMode.Lexical), "winner")))
        claims <- here.unit(unit => List(unit.claim(30, Instant.now()), unit.claim(30, Instant.now())).map(_.map(_.sourceId)))
        // Made again, the unit reads the new head and commits.
        _ <- here.unit(_.put(source("loser", "alpha loser", Set("reader"))))
        both <- lexical(beside)
      } yield {
        assertEquals(lost, Left(conflict))
        assertEquals(here.failureCode(conflict), Some("conflict-with-writer"))
        assertEquals(landed, 1L, "the refused unit's chunk is in the staged table, under a stage nothing names")
        assertEquals((found.hits.map(_.id), found.total), (List("winner"), 1L))
        assertEquals(seen, (false, true))
        assertEquals(claims, List(Some("winner"), None))
        assertEquals(both.hits.map(_.id), List("loser", "winner"))
      }
    })
  }

  store.test("vectors that a claim staged before its accept lost the slot to the job's next claim are never read: not by `accepted`, not by a query") { db =>
    val shared = index("stale-accept")
    val wanted = List(0.6, 0.8, 0.0)
    val accepted = List(0.0, 0.0, 1.0)
    run(writers(db, shared).use { (first, second) =>
      val (stale, current) = (shared.units(first), shared.units(second))
      val other = new ClickHouseBackend(db, second)
      for {
        _ <- stale.unit(_.put(source("one", "alpha", Set("reader"))))
        old <- stale.unit(_.claim(30, Instant.now())).map(_.get)
        // The stale worker's acceptance passes its check and stages a vector equal to the query. Before its block is
        // sent, the claim's lease is ended and the job is claimed again: the acceptance loses its slot.
        taken <- stale.unit { unit =>
          unit.accept(old, 0, List(wanted))
          other.endLeases(shared.namespace)
          current.unit(_.claim(30, Instant.now())).unsafeRunSync().get
        }.attempt
        fresh <- current.unit(_.claim(30, Instant.now()))
        staged <- IO.blocking(count(db, shared.vectors.get.name, "1 = 1"))
        // The job's current claim is the one taken inside the refused unit.
        running <- IO.blocking(other.read(view => JobRow.of(view.get(Names.Job, shared.statements.key(Names.base64("one"))).get)))
        claim = WorkClaim(running.id, "one", "version-1", running.epoch, running.fence, running.run, running.profile, source("one", "alpha", Set("reader")).chunks, running.attempts, 0L)
        before <- current.read(_.accepted(claim, 0, 1))
        late <- stale.unit(_.accept(old, 0, List(wanted))).attempt
        _ <- current.unit { unit => unit.accept(claim, 0, List(accepted)); unit.publish(claim) }
        page <- semantic(current, wanted)
        physical <- IO.blocking(count(db, shared.vectors.get.name, "1 = 1"))
      } yield {
        assertEquals(taken, Left(conflict))
        assertEquals(fresh, None, "the job is held by the claim that took it")
        assertEquals(staged, 1L, "the refused acceptance's vector is in the table, under a stage nothing names")
        assertEquals(before, None)
        assertEquals(late.left.map(refusal), Left("stale-claim"))
        assertEquals(physical, 2L)
        // The source is found by the vector that was accepted, at a right angle to the query; the staged one would be at distance 0.
        assertEquals(page.hits.map(_.id), List("one"))
        assertEqualsDouble(page.hits.head.score, 0.0, 1e-9)
      }
    })
  }

  // Real time against the server's clock, with horizons of seconds: the engine's collection pass removes what is
  // older than its horizon, and the rows of a stage that nothing names once the stage is twice the staging horizon old.
  store.test("a collection pass in the middle of the index's work: every answer is what it was, the staged rows that no row names are gone and no other, and the work goes on") { db =>
    val shared = index("collected")
    val config = Engines.collecting(db, 2.seconds, 4.seconds, 4.seconds)
    val wanted = List(0.6, 0.8, 0.0)
    val engines = for {
      first <- ClickHouseEngine.resource(config).evalTap(_.createTables(shared.tables))
      second <- ClickHouseEngine.resource(config)
    } yield (first, second)
    run(engines.use { (first, second) =>
      val (here, beside) = (shared.units(first), shared.units(second))
      val one = source("one", "alpha one", Set("reader"))
      /** Every kind of read of the index: by words, by vectors, one source's visibility, the accepted vectors of a claim. */
      def answers(claim: WorkClaim): IO[(List[(String, String)], Long, List[(String, String)], Long, List[Boolean], Option[List[List[Double]]])] = for {
        words <- lexical(here)
        near <- semantic(here, wanted)
        rest <- here.read(view => (List("one", "two", "gone", "loser", "winner").map(view.visible(query(RetrievalMode.Lexical), _)), view.accepted(claim, 0, 1)))
      } yield (words.hits.map(hit => (hit.id, hit.version)), words.total, near.hits.map(hit => (hit.id, hit.version)), near.pending, rest._1, rest._2)
      for {
        _ <- here.unit(_.put(one))
        _ <- here.unit { unit => val claim = unit.claim(30, Instant.now()).get; unit.accept(claim, 0, List(wanted)); unit.publish(claim) }
        _ <- here.unit(_.put(source("two", "alpha two", Set("reader"))))
        _ <- here.unit(_.put(source("gone", "alpha gone", Set("reader"))))
        _ <- here.unit(_.remove("gone"))
        // A newer head of a published source, its vector accepted and not published: its chunks and the earlier head's.
        _ <- here.unit(_.put(one.copy(version = "version-2", chunks = List(InputChunk("second", "alpha newer", provenance)))))
        newer <- here.unit { unit => val claim = unit.claim(30, Instant.now()).get; unit.accept(claim, 0, List(List(0.0, 0.0, 1.0))); claim }
        // Register the competitor and catch it up to the head outside the two-second race.
        _ <- second.write(_ => ())
        opened <- IO.deferred[Unit]
        // The loser opens first. Stage in parallel, and let the winner commit before returning from the losing unit.
        lost <- (opened.get *> beside.unit(_.put(source("winner", "alpha winner", Set("reader"))))).background.use { winner =>
          here.unit { unit =>
            opened.complete(()).unsafeRunSync()
            unit.put(source("loser", "alpha loser", Set("reader")))
            winner.flatMap(_.embed(IO.raiseError(new AssertionError("the competing writer was cancelled")))).unsafeRunSync()
          }.attempt
        }
        observed <- IO.both(answers(newer).flatMap(before => IO.blocking(before -> count(db, Names.Chunks.name, "1"))), IO.sleep(8500.millis))
        (before, staged) = observed._1
        done <- first.collect(shared.tables)
        after <- answers(newer)
        left <- IO.blocking(count(db, Names.Chunks.name, "1"))
        // The work goes on: the newer head is published by the claim taken before the pass, and a source is added.
        _ <- here.unit(_.publish(newer))
        _ <- here.unit(_.put(source("three", "alpha three", Set("reader"))))
        later <- lexical(here)
        near <- semantic(here, List(0.0, 0.0, 1.0))
      } yield {
        assertEquals(lost, Left(conflict))
        assertEquals(after, before)
        assertEquals(before._1.map(_._1).sorted, List("one", "two", "winner"))
        assertEquals((done.ended, done.unfinished, done.floorAfter > 0), (Nil, Nil, true))
        assert(done.superseded.getOrElse(Names.Source, 0L) >= 1 && done.headers >= 5, done.line)
        // The loser's chunk went, with the chunks of the source that was removed; every chunk a query can reach is there.
        assertEquals(count(db, Names.Chunks.name, "body = 'alpha loser'"), 0L)
        assert(done.staged.getOrElse(Names.Chunks.name, 0L) >= 1 && left == staged - done.staged(Names.Chunks.name), done.line)
        assertEquals(later.hits.map(hit => (hit.id, hit.version)).sorted, List(("one", "version-2"), ("three", "version-1"), ("two", "version-1"), ("winner", "version-1")))
        assertEquals(near.hits.map(hit => (hit.id, hit.version)).headOption, Some(("one", "version-2")))
      }
    })
  }

  store.test("the vectors accepted for a newer head are read by no query until that head is published: the earlier publication is ranked by its own") { db =>
    val shared = index("accepted-not-published")
    val wanted = List(0.6, 0.8, 0.0)
    val published = List(0.0, 0.0, 1.0)
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(shared.tables)).use { engine =>
      val store = shared.units(engine)
      val first = source("one", "alpha", Set("reader"))
      for {
        _ <- store.unit(_.put(first))
        _ <- store.unit { unit => val claim = unit.claim(30, Instant.now()).get; unit.accept(claim, 0, List(published)); unit.publish(claim) }
        // The newer head's job has a vector equal to the query, committed and accepted, and no publication yet.
        _ <- store.unit(_.put(first.copy(version = "version-2", chunks = List(InputChunk("second", "alpha newer", provenance)))))
        newer <- store.unit { unit => val claim = unit.claim(30, Instant.now()).get; unit.accept(claim, 0, List(wanted)); claim }
        before <- semantic(store, wanted)
        _ <- store.unit(_.publish(newer))
        after <- semantic(store, wanted)
      } yield {
        assertEquals((before.hits.map(hit => (hit.id, hit.version)), before.pending), (List(("one", "version-1")), 1L))
        assertEqualsDouble(before.hits.head.score, 0.0, 1e-9)
        assertEquals((after.hits.map(hit => (hit.id, hit.version)), after.pending), (List(("one", "version-2")), 0L))
        assertEqualsDouble(after.hits.head.score, 1.0, 1e-6)
      }
    })
  }

  store.test("an acceptance whose claim's lease ends before its block lands is refused by the server, as stale-claim, and its staged vector is never read") { db =>
    val shared = index("lease-ended")
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(shared.tables)).use { engine =>
      val store = shared.units(engine)
      val backend = new ClickHouseBackend(db, engine)
      def serverNow: Long = db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS now").head.whole("now")
      for {
        _ <- store.unit(_.put(source("one", "alpha", Set("reader"))))
        // The shortest lease the port takes: the bound is the fixture's, the refusal the server's.
        claim <- store.unit(_.claim(1, Instant.now())).map(_.get)
        lease <- IO.blocking(backend.read(view => JobRow.of(view.get(Names.Job, shared.statements.key(Names.base64("one"))).get).lease.get))
        refused <- store.unit { unit =>
          unit.accept(claim, 0, List(vector))
          // The claim was current when the acceptance checked it; the unit ends only once the server's clock has passed its lease.
          while (serverNow <= lease) Thread.sleep(20)
        }.attempt
        staged <- IO.blocking(count(db, shared.vectors.get.name, "1 = 1"))
        again <- store.unit(_.claim(30, Instant.now())).map(_.get)
        held <- store.read(_.accepted(again, 0, 1))
      } yield {
        assertEquals(refused.left.map(refusal), Left("stale-claim"))
        assertEquals(staged, 1L)
        assertEquals((again.jobId, again.attempt), (claim.jobId, 2))
        assertEquals(held, None)
      }
    })
  }

  store.test("a claim outlives a kill of the server: after the restart the first unit that writes fails store-unavailable and leaves nothing, the claim is current, and its job is published") { db =>
    val shared = index("server-kill")
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(shared.tables)).use { engine =>
      val store = shared.units(engine)
      for {
        _ <- store.unit(_.put(source("one", "alpha", Set("reader"))))
        claim <- store.unit(_.claim(120, Instant.now())).map(_.get)
        _ <- IO.blocking { db.server.kill(); db.server.start() }
        // The claim and its lease are rows of the log: a unit that only reads finds them at once.
        _ <- store.read(_.requireCurrent(claim))
        // The writer's registration died with the server: its first block is refused, and nothing of that unit exists.
        first <- store.unit(_.accept(claim, 0, List(vector))).attempt
        nothing <- store.read(_.accepted(claim, 0, 1))
        _ <- store.unit { unit => unit.accept(claim, 0, List(vector)); unit.publish(claim) }
        page <- semantic(store, vector)
      } yield {
        assertEquals(first.left.map(store.failureCode), Left(Some("store-unavailable")))
        assert(first.left.exists { case failure: ClickHouseFailure => failure.kind == ClickHouseFailure.Kind.Unavailable; case _ => false })
        assertEquals(nothing, None)
        assertEquals(page.hits.map(_.id), List("one"))
      }
    })
  }

  store.test("the worker's acceptance that a second engine's commit refuses is made again within the attempt: the engine's own refusal is the class the worker repeats on") { db =>
    val shared = index("worker-conflict")
    run(writers(db, shared).use { (first, second) =>
      val (own, beside) = (shared.units(first), shared.units(second))
      val armed = new AtomicBoolean(false)
      val calls = new AtomicInteger()
      val events = new ConcurrentLinkedQueue[IndexingEvent]()
      // The worker's store, in which the unit that follows an embedding call (its acceptance) meets a commit of the other engine.
      val racing = new RetrievalStore {
        def namespace: String = own.namespace
        def controlsIndexing: Boolean = own.controlsIndexing
        def unit[A](work: RetrievalUnit => A): IO[A] = own.unit { view =>
          val result = work(view)
          if (armed.compareAndSet(true, false)) beside.unit(_.put(source("beside", "alpha beside", Set("reader")))).unsafeRunSync()
          result
        }
        def read[A](work: RetrievalReads => A): IO[A] = own.read(work)
        // The store's own claim: the race is armed by an embedding call, which no claim follows before the acceptance.
        def claim(leaseSeconds: Int, now: Instant): IO[Option[WorkClaim]] = own.claim(leaseSeconds, now)
        def failureCode(error: Throwable): Option[String] = own.failureCode(error)
      }
      val embedder = new EmbeddingClient {
        def documents(text: List[String]): IO[List[List[Double]]] = IO { calls.incrementAndGet(); armed.set(true); text.map(_ => vector) }
        def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
      }
      val worker = new IndexingWorker(racing, embedder, 1, 30, 100.millis, IO.realTimeInstant, event => IO(events.add(event)).void)
      for {
        // "beside" would be claimed first by its id; the worker's job is the only one when it claims.
        _ <- own.unit(_.put(source("one", "alpha", Set("reader"))))
        done <- worker.once
        page <- semantic(own, vector)
      } yield {
        assertEquals(done, true)
        assertEquals(calls.get(), 1, "the batch of the refused acceptance was not sent again")
        assertEquals(events.asScala.toList, List(IndexingEvent.UnitRepeated(shared.namespace, "one", 1, "conflict-with-writer")))
        assertEquals((page.hits.map(_.id), page.pending), (List("one"), 1L))
      }
    })
  }

  store.test("the index shares its tables: a row of another adapter under the same key, and a namespace whose name begins with another's, are untouched by a purge and unseen by a query") { db =>
    val (short, long) = (index("space"), index("space/one"))
    run(Engines.engine(db, Engines.Units).use { engine =>
      val (first, second) = (short.units(engine), long.units(engine))
      val key = short.statements.key(Names.base64("one"))
      val foreign = Row("other.source", key, "another adapter's row", Columns.empty)
      for {
        // Repeatable: the tables of both indexes, twice.
        _ <- engine.createTables(short.tables) *> engine.createTables(long.tables) *> engine.createTables(short.tables)
        _ <- engine.write(_.put(foreign))
        _ <- first.unit(_.put(source("one", "alpha short", Set("reader")))) *> second.unit(_.put(source("one", "alpha long", Set("reader"))))
        _ <- first.unit(unit => unit.put(source("one/two", "alpha nested", Set("reader"))))
        here <- lexical(first)
        there <- lexical(second)
        _ <- first.unit(_.purge("one"))
        kept <- engine.read(_.get("other.source", key))
        after <- lexical(first)
        still <- lexical(second)
      } yield {
        assertEquals(here.hits.map(hit => hit.id -> hit.chunk.text).toSet, Set("one" -> "alpha short", "one/two" -> "alpha nested"))
        assertEquals(there.hits.map(hit => hit.id -> hit.chunk.text), List("one" -> "alpha long"))
        assertEquals(kept, Some(foreign))
        assertEquals(after.hits.map(_.id), List("one/two"))
        assertEquals(still.hits.map(_.id), List("one"))
      }
    })
  }
}
