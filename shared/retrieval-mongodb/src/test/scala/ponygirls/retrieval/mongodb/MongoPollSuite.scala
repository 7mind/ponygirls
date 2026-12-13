package ponygirls.retrieval.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.time.Instant
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import ponygirls.auth.{IndexingChoice, IndexingPolicy}
import ponygirls.mongodb.{Doc, MongoStore, ServerSuite}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** The store's own claim (`RetrievalStore.claim`, the indexing worker's poll) on this store, against the owned
  * server: a look in a unit that only reads, and a unit that writes only for a job the look found due, in which the
  * claim is decided again. What a poll that finds nothing due waits for and leaves; a job that another unit takes
  * between the look and the unit; two stores that poll one index; and that the look finds a job exactly where a
  * claim does. Each case has a database of its own. The contract's cases of a claim, each made by this call as well,
  * are beside this suite. */
final class MongoPollSuite extends ServerSuite {
  import ControlledFixtures.{profile, source, vector}
  private val Window = CandidatePolicy.candidatesPerLeg
  private val t0 = Instant.parse("2030-01-01T00:00:00Z")
  private val past = Some(EpochSeconds(BigDecimal(1000)))
  private def one(id: String, expires: Option[EpochSeconds] = None): SourceProjection = source(id, "alpha", Set("reader")).copy(expiresAt = expires)
  private def await(latch: CountDownLatch): Unit = assert(latch.await(30, TimeUnit.SECONDS), "a step of the case did not come")
  private def run[A](work: IO[A]): A = work.timeout(60.seconds).unsafeRunSync()
  private val idle = new EmbeddingClient {
    def documents(text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("nothing is claimed"))
    def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
  }
  /** A writing unit of `store` that is held open, with a write of its own sent, until the case lets it go. */
  private final class Held(store: MongoStore) {
    private val (begun, release) = (new CountDownLatch(1), new CountDownLatch(1))
    private val unit = IO.blocking(store.write { opened => opened.in("held").insert(Doc("_id" -> Doc.text("held"))); begun.countDown(); await(release) }).start.unsafeRunSync()
    await(begun)
    def end(): Unit = { release.countDown(); unit.joinWithNever.unsafeRunSync() }
  }

  database.test("a poll that finds nothing due waits for no unit that writes and writes nothing: the store's own claim, and the worker's poll, answer while a unit that writes is held open in the same store, whatever the queue holds that is not due, and the store's head is where it was") { db =>
    val backend = new MongoBackend(db, db.store())
    val adapter = backend.adapter("idle", Some(profile), Window, None)
    val load = adapter.units(backend.store)
    val polled = adapter.units(backend.store, IO.raiseError(new AssertionError("no job is due: no unit that writes follows a look")))
    val events = new ConcurrentLinkedQueue[IndexingEvent]()
    val worker = new IndexingWorker(polled, idle, 1, 30, 100.millis, IO.pure(t0), event => IO(events.add(event)).void)
    // A job that is finished; then jobs that are not due: a source that expired, a claimed job whose lease runs, a returned job whose back-off lasts.
    run(load.unit(_.put(one("finished").copy(chunks = Nil))) *> load.unit(unit => unit.publish(unit.claim(30, t0).get)))
    run(load.unit(_.putAll(List(one("expired", past), one("held"), one("returned")))))
    assertEquals(run(load.unit(_.claim(3600, t0))).map(_.sourceId), Some("held"))
    assertEquals(run(load.unit(unit => unit.fail(unit.claim(3600, t0).get, t0))), Some(t0.plusSeconds(2)))
    val before = backend.held("idle")
    val head = backend.store.read(_.head)
    val held = new Held(backend.store)
    try {
      (1 to 3).foreach { _ =>
        assertEquals(run(polled.claim(30, t0).timeout(10.seconds)), None)
        assertEquals(run(worker.once.timeout(10.seconds)), false)
      }
      assertEquals(backend.held("idle"), before, "the polls wrote nothing: the head is where it was, and so is every document of the namespace")
      // The same poll in a unit of the caller waits in the queue of writers, behind the unit that is held.
      val inUnit = polled.unit(_.claim(30, t0)).start.unsafeRunSync()
      assertEquals(run(inUnit.join.timeout(500.millis).attempt.map(_.isLeft)), true, "a unit that may write waits for the one that is open")
      held.end()
      assertEquals(run(inUnit.joinWithNever), None)
    } finally held.end()
    assertEquals(backend.store.read(_.head), head + 1, "the held unit's own write moved the head, and nothing else did")
    assertEquals(events.asScala.toList, Nil)
  }

  database.test("an already-open poll refuses a changed or missing rule even when the last job is published") { db =>
    val backend = new MongoBackend(db, db.store())
    val namespace = "poll-rule"
    val store = backend.adapter(namespace, Some(profile), Window, None).units(backend.store)
    run(store.unit { unit =>
      unit.put(one("finished").copy(chunks = Nil))
      unit.publish(unit.claim(30, t0).get)
    })
    assertEquals(run(store.claim(30, t0)), None)
    val digest = lexical.LexicalRule.id.specSha256
    val wrong = RetrievalChecks.hash("poll-rule fixture")
    assert(backend.replaceRuleDigest(namespace, digest, wrong))
    def refused(): Unit = {
      assertEquals(run(store.claim(30, t0).attempt).left.map(ControlledFixtures.refusal), Left("config"))
      assertEquals(run(store.unit(_.claim(30, t0)).attempt).left.map(ControlledFixtures.refusal), Left("config"))
    }
    refused()
    backend.store.write { unit =>
      unit.admit(1L, 1L)
      assert(unit.in(MongoRetrieval.Layouts).delete("rule/" + Keys.base64(namespace)))
    }
    refused()
  }

  database.test("a job that the look found due and another unit took before the unit that writes began is not claimed twice: the claim is decided again at that unit's state and answers the next due job, or none when the other unit took, finished or purged every job; no fence and no attempt is counted for the job it did not get") { db =>
    val backend = new MongoBackend(db, db.store())
    val adapter = backend.adapter("between", Some(profile), Window, None)
    // Another caller of the same store, with units of its own; and what it does between the look and the unit of each claim of the store under test.
    val other = adapter.units(backend.store)
    val next = new AtomicReference[IO[Any]](IO.unit)
    val looked = new AtomicInteger()
    val store = adapter.units(backend.store, IO.defer { looked.incrementAndGet(); next.getAndSet(IO.unit) }.void)
    def between[A](step: IO[A]): IO[IO[A]] = IO.deferred[A].flatMap(result => IO(next.set(step.flatMap(result.complete))).as(result.get))
    def state(id: String): Option[(JobState, Int, Long)] = backend.sources("between").collectFirst { case (`id`, held) => held.job.map(job => (job.state, job.attempts, job.fence)) }.flatten
    def named(claim: Option[WorkClaim]): Option[(String, Int, Long)] = claim.map(found => (found.sourceId, found.attempt, found.fence))
    run(other.unit(_.putAll(List(one("a"), one("b")))))
    // The look finds a due; the other caller's unit takes it; the unit that writes decides again and takes b.
    val (theirs, mine) = run(for { taken <- between(other.unit(_.claim(30, t0))); mine <- store.claim(30, t0); theirs <- taken } yield (theirs, mine))
    assertEquals((named(theirs), named(mine)), (Some(("a", 1, 1L)), Some(("b", 1, 1L))), "the job the look found is the other caller's; the claim took the next")
    assertEquals((state("a"), state("b")), (Some((JobState.Running, 1, 1L)), Some((JobState.Running, 1, 1L))), "each job was claimed once")
    run(store.read(view => List(mine, theirs).flatten.foreach(view.requireCurrent)))
    // Nothing is due: the look finds none, and nothing runs between two units, since there is no second one.
    assertEquals((run(store.claim(30, t0)), looked.get), (None, 1), "a look that finds nothing due is followed by no unit")
    // The leases end. The look finds a due; the other caller takes a and b in one unit: none is left to decide for.
    backend.endLeases("between")
    val (both, left) = run(for { taken <- between(other.unit(unit => List(unit.claim(30, t0), unit.claim(30, t0)))); left <- store.claim(30, t0); both <- taken } yield (both, left))
    assertEquals((both.map(named), left), (List(Some(("a", 2, 2L)), Some(("b", 2, 2L))), None))
    assertEquals((state("a"), state("b")), (Some((JobState.Running, 2, 2L)), Some((JobState.Running, 2, 2L))), "the claim that found nothing left counted nothing")
    // The leases end. The look finds a due; the other caller publishes it in the unit that claims it: b is the next.
    backend.endLeases("between")
    val (finished, following) = run(for {
      taken <- between(other.unit { unit => val claim = unit.claim(30, t0).get; unit.accept(claim, 0, List(vector)); unit.publish(claim); claim })
      following <- store.claim(30, t0)
      finished <- taken
    } yield (finished, following))
    assertEquals((finished.sourceId, finished.attempt, named(following)), ("a", 3, Some(("b", 3, 3L))))
    // The lease ends. The look finds b due; the other caller purges its source: nothing is left.
    backend.endLeases("between")
    assertEquals(run(for { purged <- between(other.unit(_.purge("b"))); gone <- store.claim(30, t0); _ <- purged } yield gone), None)
    assertEquals((state("a"), state("b")), (Some((JobState.Complete, 3, 3L)), None))
    assertEquals(looked.get, 4, "the case came between the look and the unit of each claim whose look found a job, and of no other")
    backend.consistent()
  }

  database.test("two workers that poll one index through two stores never hold the same claim: where both looks found the same job due, one unit claims it and the other is refused conflict-with-writer or decides again; asked again as a worker asks, the two claim every due job once") { db =>
    val backend = new MongoBackend(db, db.store())
    val second = db.store()
    val ids = (0 until 8).map(n => s"job-$n").toList
    // Each claim that found a job due tells the other poller and waits until both have looked: at their first claims both found the same job.
    val both = new CountDownLatch(2)
    val met = IO.blocking { both.countDown(); await(both) }
    val (here, beside) = (backend.adapter("two-pollers", Some(profile), Window, None).units(backend.store, met), backend.adapter("two-pollers", Some(profile), Window, None).units(second, met))
    run(here.unit(_.putAll(ids.map(one(_)))))
    // As a worker's `run` asks: again after a claim, and again after a claim that the store refused; until nothing is due.
    def polling(store: RetrievalStore, taken: List[WorkClaim], refusals: Int): IO[(List[WorkClaim], Int)] = store.claim(3600, t0).attempt.flatMap {
      case Right(Some(claim)) => polling(store, claim :: taken, refusals)
      case Right(None) => IO.pure((taken, refusals))
      case Left(StorageFailure(StorageFailureClass.ConflictWithWriter, _)) => polling(store, taken, refusals + 1)
      case Left(other) => IO.raiseError(other)
    }
    val ((mine, _), (theirs, _)) = run((polling(here, Nil, 0), polling(beside, Nil, 0)).parTupled)
    val claims = mine ++ theirs
    assertEquals(claims.map(_.sourceId).sorted, ids, "every due job was claimed, and none twice")
    assertEquals(claims.map(claim => (claim.attempt, claim.fence)).distinct, List((1, 1L)), "no job was charged a claim that was refused")
    run(here.read(view => claims.foreach(view.requireCurrent)))
    assertEquals(backend.sources("two-pollers").map((id, held) => id -> held.job.map(job => (job.state, job.attempts, job.fence))), ids.map(_ -> Some((JobState.Running, 1, 1L))).toVector)
  }

  /** What a claim in a unit of its own would take at the state the store is in: made, read, and not kept. */
  private def wouldClaim(store: MongoStore, adapter: MongoRetrieval, leaseSeconds: Int, now: Instant): Option[String] = {
    final class NotKept(val found: Option[String]) extends RuntimeException
    intercept[NotKept](store.write(unit => throw new NotKept(adapter.on(unit).claim(leaseSeconds, now).map(_.sourceId)))).found
  }
  private def looks(store: MongoStore, adapter: MongoRetrieval, leaseSeconds: Int, now: Instant): Option[String] =
    store.read(unit => new RetrievalViews(adapter, unit).due(leaseSeconds, now).map(found => Keys.id(Keys.base64(adapter.namespace), found.key)))

  database.test("the look finds a job due exactly where a claim in a unit of its own takes one, and the same one: a queued job, a returned job before and after its back-off, a claimed job before and after its lease, an expired source, a source that is not eligible, one that targets another profile, and none; and in an account-controlled index an owner who refuses, and a claim taken under preferences that changed since") { db =>
    val backend = new MongoBackend(db, db.store())
    val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
    def same(adapter: MongoRetrieval, now: Instant, expected: Option[String]): Unit =
      assertEquals((looks(backend.store, adapter, 30, now), wouldClaim(backend.store, adapter, 30, now)), (expected, expected), s"${adapter.namespace} at $now")
    def plain(namespace: String) = backend.adapter(namespace, Some(profile), Window, None)
    def unit[A](adapter: MongoRetrieval)(work: RetrievalUnit => A): A = backend.store.write(opened => work(adapter.on(opened)))
    same(plain("nothing"), t0, None)
    val queued = plain("queued"); unit(queued)(_.put(one("q"))); same(queued, t0, Some("q"))
    val returned = plain("returned"); unit(returned)(_.put(one("r"))); unit(returned)(view => view.fail(view.claim(30, t0).get, t0))
    same(returned, t0.plusSeconds(1), None); same(returned, t0.plusSeconds(2), Some("r"))
    val claimed = plain("claimed"); unit(claimed)(_.put(one("c"))); unit(claimed)(_.claim(30, t0))
    same(claimed, t0, None); backend.endLeases("claimed"); same(claimed, t0, Some("c"))
    val expired = plain("expired"); unit(expired)(_.putAll(List(one("e", past), one("f")))); same(expired, t0, Some("f"))
    val ineligible = plain("ineligible"); unit(ineligible)(_.put(one("i").copy(eligible = false))); same(ineligible, t0, None)
    // Projected for another profile: no job of this profile's queue.
    val moved = plain("moved"); unit(moved)(_.put(one("m")))
    val elsewhere = backend.adapter("moved", Some(profile.copy(policy = "another-corpus-policy")), Window, None)
    same(elsewhere, t0, None); unit(elsewhere)(_.put(one("m"))); same(moved, t0, None); same(elsewhere, t0, Some("m"))
    same(backend.adapter("queued", None, Window, None), t0, None)
    // Account control: the first source by id is the refusing owner's; a claim is due again when a preference changed, before its lease has ended.
    val controlled = backend.adapter("controlled", Some(profile), Window, Some(policy))
    backend.choose(policy, "refusing", IndexingChoice.Disable)
    unit(controlled)(_.putAll(List(one("a").copy(owners = Set("refusing")), one("b").copy(owners = Set("allowing")), one("z").copy(owners = Set.empty))))
    same(controlled, t0, Some("b"))
    unit(controlled)(_.claim(3600, t0)); same(controlled, t0, None)
    backend.choose(policy, "allowing", IndexingChoice.Disable); same(controlled, t0, None)
    backend.choose(policy, "allowing", IndexingChoice.Enable); same(controlled, t0, Some("b"))
    backend.choose(policy, "refusing", IndexingChoice.Enable); same(controlled, t0, Some("a"))
  }

  database.test("the claim's refusals are the look's, before any unit that writes: a lease outside its bounds, and an instant beyond what 64 bits of microseconds hold, are invalid while a unit that writes is held open; an index without a profile answers none whatever the instant") { db =>
    val backend = new MongoBackend(db, db.store())
    val store = backend.adapter("refusals", Some(profile), Window, None).units(backend.store)
    val bare = backend.adapter("refusals", None, Window, None).units(backend.store)
    run(store.unit(_.put(one("due"))))
    val beyond = Instant.MAX.minusSeconds(1)
    val held = new Held(backend.store)
    try {
      List(0, -1, RetrievalUnit.MaxLeaseSeconds + 1).foreach { seconds =>
        assertEquals(run(store.claim(seconds, t0).timeout(10.seconds).attempt).left.map(ControlledFixtures.refusal), Left("invalid"), seconds.toString)
        assertEquals(run(bare.claim(seconds, t0).timeout(10.seconds).attempt).left.map(ControlledFixtures.refusal), Left("invalid"), seconds.toString)
      }
      assertEquals(run(store.claim(30, beyond).timeout(10.seconds).attempt).left.map(ControlledFixtures.refusal), Left("invalid"))
      assertEquals(run(bare.claim(30, beyond).timeout(10.seconds)), None)
    } finally held.end()
    assertEquals(run(store.claim(30, t0)).map(claim => (claim.sourceId, claim.attempt)), Some(("due", 1)), "the refused claims claimed nothing")
  }

  database.test("a lease has ended at its own instant: in a unit whose instant is the lease's, the claim is not current and its job is due, in the look and in the claim, without account control and with it") { db =>
    val backend = new MongoBackend(db, db.store())
    val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
    List(None, Some(policy)).foreach { controlled =>
      val namespace = s"instant-${controlled.nonEmpty}"
      val adapter = backend.adapter(namespace, Some(profile), Window, controlled)
      backend.store.write(adapter.on(_).put(one("claimed").copy(owners = Set("owner"))))
      val claim = backend.store.write(adapter.on(_).claim(30, t0)).get
      val observed = backend.store.write { unit =>
        // The lease of the claimed job is set to this unit's own instant, which the unit reads once.
        unit.in(MongoRetrieval.Sources).updateAll(Doc("ns" -> Doc.text(Keys.base64(namespace))), Doc("$set" -> Doc("job.lease" -> Doc.long(Doc.micros(unit.now)))))
        val view = adapter.on(unit)
        val current = try { view.requireCurrent(claim); true } catch { case refused: RetrievalError if refused.code == "stale-claim" => false }
        val looked = new RetrievalViews(adapter, unit).due(30, t0).map(found => Keys.id(Keys.base64(namespace), found.key))
        (current, looked, view.claim(30, t0).map(next => (next.sourceId, next.fence)))
      }
      assertEquals(observed, (false, Some("claimed"), Some(("claimed", claim.fence + 1))), namespace)
    }
  }

  database.test("an instant of the caller's clock that 64 bits of microseconds do not hold is invalid, the greatest and the least instants among them: for a claim in a unit, for the look of the store's own claim and for the return of a current claim; nothing is written and the claim stays current") { db =>
    val backend = new MongoBackend(db, db.store())
    val store = backend.adapter("instants", Some(profile), Window, None).units(backend.store)
    run(store.unit(_.putAll(List(one("claimed"), one("due")))))
    val claim = run(store.unit(_.claim(3600, t0))).get
    val before = backend.held("instants")
    // The last instant that microseconds hold, to its last nanosecond, is read to the nearest microsecond: one beyond.
    val last = Doc.ofMicros(Long.MaxValue)
    List(Instant.MAX, Instant.MAX.minusSeconds(1), Instant.MIN, last.plusNanos(1000), last.plusNanos(999), last.plusNanos(500)).foreach { beyond =>
      assertEquals(run(store.unit(_.claim(30, beyond)).attempt).left.map(ControlledFixtures.refusal), Left("invalid"), s"a claim at $beyond")
      assertEquals(run(store.claim(30, beyond).attempt).left.map(ControlledFixtures.refusal), Left("invalid"), s"the look at $beyond")
    }
    // A return adds the back-off to the instant it is given: an instant whose sum is beyond is refused as one that is.
    List(Instant.MAX, Instant.MAX.minusSeconds(1), Instant.MIN, last.plusNanos(1000), last, last.minusSeconds(1)).foreach { beyond =>
      assertEquals(run(store.unit(_.fail(claim, beyond)).attempt).left.map(ControlledFixtures.refusal), Left("invalid"), s"a return at $beyond")
    }
    assertEquals(backend.held("instants"), before)
    run(store.read(_.requireCurrent(claim)))
    // Within the bound: the last instant whose back-off microseconds hold.
    val within = last.minusSeconds(2)
    assertEquals(run(store.unit(_.fail(claim, within))), Some(last))
    assertEquals(run(store.claim(30, last.plusNanos(499))).map(_.sourceId), Some("claimed"), "the returned job is due at its instant, read to the nearest microsecond")
  }

  database.test("a return is answered wherever 64 bits of microseconds hold its instant and its retry, and is invalid elsewhere, at both ends: at the least instant that they hold, a first claim's return answers that instant and two seconds, and a nanosecond before it is invalid; at the last instant whose retry they hold, a second claim's return answers the last instant that they hold, and a microsecond after it is invalid; a claim, and the look, read the least instant as any other") { db =>
    val backend = new MongoBackend(db, db.store())
    val store = backend.adapter("ends", Some(profile), Window, None).units(backend.store)
    def refused(call: IO[Any]): Either[String, Any] = run(call.attempt).left.map(ControlledFixtures.refusal)
    run(store.unit(_.put(one("returned"))))
    val (least, last) = (Doc.ofMicros(Long.MinValue), Doc.ofMicros(Long.MaxValue))
    val first = run(store.unit(_.claim(3600, t0))).get
    assertEquals(first.attempt, 1)
    val claimed = backend.held("ends")
    // Below the least instant that microseconds hold: by a nanosecond, by the back-off of the attempt, and the least instant there is.
    List(least.minusNanos(1), least.minusSeconds(2), Instant.MIN).foreach { below =>
      assertEquals(refused(store.unit(_.fail(first, below))), Left("invalid"), s"a return at $below")
      assertEquals(refused(store.unit(_.claim(30, below))), Left("invalid"), s"a claim at $below")
      assertEquals(refused(store.claim(30, below)), Left("invalid"), s"the look at $below")
    }
    assertEquals(backend.held("ends"), claimed)
    // The least instant: the retry of a first attempt is two seconds after it.
    val retry = Doc.ofMicros(Long.MinValue + 2000000L)
    assertEquals(run(store.unit(_.fail(first, least))), Some(retry))
    // A claim reads the least instant: the returned job is not due at it, nor a microsecond before its retry, and is due at its retry.
    assertEquals((run(store.unit(_.claim(3600, least))), run(store.claim(3600, least)), run(store.claim(3600, retry.minusNanos(1000)))), (None, None, None))
    val second = run(store.unit(_.claim(3600, retry))).get
    assertEquals((second.sourceId, second.attempt), ("returned", 2))
    // The last instant whose retry microseconds hold: the back-off of a second attempt is four seconds.
    val within = last.minusSeconds(4)
    val again = backend.held("ends")
    List(within.plusNanos(1000), last, last.plusNanos(999), Instant.MAX).foreach(beyond => assertEquals(refused(store.unit(_.fail(second, beyond))), Left("invalid"), s"a return at $beyond"))
    assertEquals(backend.held("ends"), again)
    // To its last nanosecond, cut to the microsecond.
    assertEquals(run(store.unit(_.fail(second, within.plusNanos(999)))), Some(last))
    assertEquals((run(store.claim(3600, last.minusNanos(1000))), run(store.claim(3600, last)).map(_.attempt)), (None, Some(3)))
  }
}
