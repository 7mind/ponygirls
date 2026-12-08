package ponygirls.retrieval.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.time.Instant
import java.util.concurrent.{CountDownLatch, TimeUnit}
import ponygirls.mongodb.{ServerSuite, Stored}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*

/** What only this store has of the index's probe (`MongoRetrieval.probe`; its contract is `IndexProbeContract`, on
  * four stores): that a probe is a unit that only reads, the bound its statement runs under and the server's end of
  * a statement at that bound, and what a probe is refused for. Each case has a database of its own. */
final class MongoIndexProbeSuite extends ServerSuite {
  import ControlledFixtures.{profile, refusal, source}
  private val Window = CandidatePolicy.candidatesPerLeg
  private val At = Instant.parse("2100-01-01T00:00:00Z")
  private def bare(id: String): SourceProjection = source(id, "", Set("reader")).copy(chunks = Nil)
  private def run[A](work: IO[A]): A = work.timeout(60.seconds).unsafeRunSync()

  database.test("a probe is one unit that only reads: it answers while a unit that writes is held open in the same store, what that unit has not committed is not in its answer, and nothing of the namespace is written") { db =>
    val backend = new MongoBackend(db, db.store())
    val adapter = backend.adapter("probed", Some(profile), Window, None)
    backend.store.write(adapter.on(_).putAll(List("a", "b", "c").map(bare)))
    val probe = adapter.probe(backend.store, IO.pure(At), 5.seconds)
    val before = backend.held("probed")
    val (begun, release) = (new CountDownLatch(1), new CountDownLatch(1))
    val held = IO.blocking(backend.store.write { unit => adapter.on(unit).put(bare("d")); begun.countDown(); assert(release.await(30, TimeUnit.SECONDS)) }).start.unsafeRunSync()
    try {
      assert(begun.await(30, TimeUnit.SECONDS))
      assertEquals(run(probe.state.timeout(10.seconds)), Some(IndexState(3, 0, 3, 0)))
      assertEquals(backend.held("probed"), before)
    } finally { release.countDown(); held.joinWithNever.unsafeRunSync() }
    assertEquals(run(probe.state), Some(IndexState(4, 0, 4, 0)))
    assertEquals(backend.store.read(unit => adapter.indexState(unit, At)), IndexState(4, 0, 4, 0))
  }

  database.test("the probe's statement runs under the deadline the probe was made with: the server ends one that is not done at the bound, and the probe fails unit-too-long; the same probe with a bound the statement keeps answers") { db =>
    val backend = new MongoBackend(db, db.store())
    val adapter = backend.adapter("probed", Some(profile), Window, None)
    // Twenty thousand sources, which no statement counts in a millisecond.
    val Sources = 20000
    (0 until Sources).grouped(10000).foreach(group => backend.store.write(adapter.on(_).putAll(group.map(n => bare(f"source-$n%05d")))))
    val failed = run(adapter.probe(backend.store, IO.pure(At), 1.milli).state.attempt)
    assertEquals(failed.left.map { case failure: StorageFailure => failure.failureClass }, Left(StorageFailureClass.UnitTooLong))
    assertEquals(run(adapter.probe(backend.store, IO.pure(At), 15.seconds).state), Some(IndexState(Sources, 0, Sources, 0)))
  }

  database.test("a probe needs an index with a profile and a deadline of whole milliseconds, at least one and at most the store's bound of a statement, else config; the state of an index without a profile is config") { db =>
    val backend = new MongoBackend(db, db.store())
    val adapter = backend.adapter("probed", Some(profile), Window, None)
    val statement = backend.store.limits.statement
    List(Duration.Zero, 999.micros, 1500.micros, 1.milli + 1.micro, statement + 1.milli).foreach { deadline =>
      assertEquals(refusal(intercept[RetrievalError](adapter.probe(backend.store, IO.pure(At), deadline))), "config", deadline.toString)
    }
    // A millisecond is a deadline: the probe is made, whether or not a statement keeps it. The store's own bound is one too.
    adapter.probe(backend.store, IO.pure(At), 1.milli)
    assertEquals(run(adapter.probe(backend.store, IO.pure(At), statement).state), Some(IndexState(0, 0, 0, 0)))
    val unprofiled = backend.adapter("probed", None, Window, None)
    assertEquals(refusal(intercept[RetrievalError](unprofiled.probe(backend.store, IO.pure(At), 1.second))), "config")
    assertEquals(refusal(intercept[RetrievalError](backend.store.read(unit => unprofiled.indexState(unit, At)))), "config")
  }

  database.test("a job of another epoch than its source's, which no call of the index leaves queued, decides nothing: the source is pending; the same job at the source's epoch is one returned by a failed attempt") { db =>
    val backend = new MongoBackend(db, db.store())
    val adapter = backend.adapter("probed", Some(profile), Window, None)
    val probe = adapter.probe(backend.store, IO.pure(At), 5.seconds)
    val key = Keys.source(adapter.ns, "held")
    /** The source's document written over with its job queued with two attempts made, at the epoch `of` gives from the source's. */
    def returned(of: Long => Long): Unit = backend.store.write { unit =>
      val held = SourceDoc.of(Stored(MongoRetrieval.Sources, unit.in(MongoRetrieval.Sources).get(key).getOrElse(fail("the index holds no such source"))))
      unit.in(MongoRetrieval.Sources).put(held.copy(job = held.job.map(_.copy(epoch = of(held.epoch), attempts = 2))).document(key, adapter.ns))
    }
    backend.store.write(adapter.on(_).put(bare("held")))
    val queued = run(probe.state)
    returned(_ + 1)
    val elsewhere = run(probe.state)
    returned(identity)
    val here = run(probe.state)
    assertEquals((queued, elsewhere, here), (Some(IndexState(1, 0, 1, 0)), Some(IndexState(1, 0, 1, 0)), Some(IndexState(1, 0, 0, 1))))
  }
}
