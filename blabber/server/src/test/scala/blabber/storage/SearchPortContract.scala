package blabber.storage

import blabber.application.SearchPage
import blabber.domain.*
import blabber.support.*
import blabber.support.Fixtures.{Alice, AlicePerson, Bob, Carol, MainRoom, RetentionDays, Root, RootToken}
import blabber.support.SearchScenario.*
import cats.effect.IO
import cats.syntax.all.*
import java.time.Instant
import java.time.temporal.ChronoUnit
import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingService}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import ponygirls.retrieval.*

/** What the search port states of semantic and hybrid search, for a store whose index has the scripted endpoint's
  * profile and whose worker the case drives: before the worker every caller finds nothing and `pending` counts only
  * what it may see, after it what history shows it, and no hit, total or pending tells a non-party whether a direct
  * message between others exists. One suite a store runs it; the cases that state one store's own behaviour stay with
  * that store's suites. */
abstract class SearchPortContract extends ChatSuite {
  protected def label: String
  /** A world over a store of its own whose index has the scripted endpoint's profile, with the worker's `drain`. Its
    * service clock starts at `at`. */
  protected trait Embedded {
    def world: World
    /** Runs the worker until no job is due; how many it completed. */
    def drain: IO[Int]
    def embedding: ScriptedEmbedding
    def sent: Set[String] = embedding.sent.toSet
    /** The account plane's change of `owner`'s own choice, in a unit of the account storage. */
    def choose(owner: String, choice: IndexingChoice): IO[Unit]
  }
  /** `policy`: the configuration's answer to whose messages are found and embedded. `window`: the candidate window of
    * a leg of a semantic or hybrid query, in the index and in the service. */
  protected def embedded[A](policy: IndexingPolicy, window: Int, othersDirectAllowed: Boolean, at: Instant)(body: Embedded => IO[A]): IO[A]
  private def embedded[A](policy: IndexingPolicy, othersDirectAllowed: Boolean, at: Instant)(body: Embedded => IO[A]): IO[A] =
    embedded(policy, CandidatePolicy.candidatesPerLeg, othersDirectAllowed, at)(body)
  private def embedded[A](othersDirectAllowed: Boolean, at: Instant)(body: Embedded => IO[A]): IO[A] = embedded(IndexingPolicy.defaults, othersDirectAllowed, at)(body)
  /** A person may opt out and in again. */
  private val Choosing = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  /** The configuration's answer off: nobody's messages are found or embedded. */
  private val Off = IndexingPolicy(defaultEnabled = false, allowOptIn = false, allowOptOut = false)
  /** The configuration's answer off, with a person's choice to be indexed. */
  private val OffUnlessChosen = IndexingPolicy(defaultEnabled = false, allowOptIn = true, allowOptOut = true)
  private def alone[A](policy: IndexingPolicy)(body: Embedded => IO[A]): IO[A] = start.flatMap(at => embedded(policy, othersDirectAllowed = true, at)(body))
  /** What `caller` gets for the query in each mode by meaning: the sequences found, the total and the pending count. */
  private def answers(world: World, caller: Caller, query: String): IO[Vector[(Set[Int], Long, Long)]] =
    semantic.traverse(mode => world.find(caller, query, mode).map(page => (page.hits.map(_.message.seq).toSet, page.total, page.pending)))
  /** The service's clock starts at the time of the run. */
  private def start: IO[Instant] = IO.realTimeInstant.map(_.truncatedTo(ChronoUnit.MILLIS))
  private val semantic = Vector(RetrievalMode.Semantic, RetrievalMode.Hybrid)

  for (mode <- semantic; othersDirectAllowed <- Vector(true, false)) {
    test(s"$mode, othersDirect ${if (othersDirectAllowed) "allowed" else "refused"} by the service: before the worker every caller finds nothing and pending counts only what it may see; after it, what history shows it [$label]") {
      run(start.flatMap(at => embedded(othersDirectAllowed, at)(e => for {
        _ <- SearchScenario.build(e.world, hidden = true)
        rows = SearchScenario.table(othersDirectAllowed).collect { case row @ Row(_, _, _, _, _, _, _, Right(words)) => row -> words }
        before <- rows.traverse((row, _) => SearchScenario.ask(e.world, row, Common, mode))
        _ = rows.zip(before).foreach { case ((row, words), answer) =>
          val page = answer.fold(fault => fail(s"${row.label}: refused ${fault.code.wire}"), identity)
          assertEquals((page.hits, page.total, page.pending), (Vector.empty, 0L, words.size.toLong), row.label)
        }
        // Eight Chat messages, each one source; the System message is not indexed.
        completed <- e.drain
        _ = assertEquals(completed, 8)
        _ <- SearchScenario.table(othersDirectAllowed).traverse_ { row =>
          SearchScenario.ask(e.world, row, Common, mode).map { answer =>
            row.expected match {
              case Right(words) =>
                val page = answer.fold(fault => fail(s"${row.label}: refused ${fault.code.wire}"), identity)
                assertEquals(SearchScenario.words(page).toSet, words, row.label)
                assertEquals((page.total, page.pending, page.countScope, page.rankingLimit), (words.size.toLong, 0L, CountScope.CandidateWindow,
                  Some(CandidatePolicy.rankingLimit(mode))), row.label)
              case Left(code) => assertEquals(answer.left.toOption.map(fault => (fault.code, fault.reason)), Some((code, None)), row.label)
            }
          }
        }
      } yield ())))
    }
  }

  test(s"no semantic or hybrid hit, total or pending tells a non-party whether a direct message between others exists [$label]") {
    def observed(e: Embedded): IO[Vector[Either[(FaultCode, String), SearchPage]]] = (for {
      caller <- Vector(Alice, AlicePerson, Dave, Erin, Frank, Grace, Root, RootToken)
      room <- Vector(None, Some(MainRoom))
      query <- Vector(Common, Hidden, "carol")
      mode <- semantic
      direct <- Vector(None, Some(true))
    } yield e.world.find(caller, query, mode, room = room, direct = direct)).traverse(_.attempt.map {
      case Left(fault: Fault) => Left((fault.code, fault.message))
      case Left(other) => throw other
      case Right(page) => Right(page)
    })
    /** Both worlds start at the same time, so that their messages are stored at equal times. */
    def both(hidden: Boolean, at: Instant): IO[(Vector[Either[(FaultCode, String), SearchPage]], Vector[Either[(FaultCode, String), SearchPage]])] =
      embedded(othersDirectAllowed = true, at) { e => SearchScenario.build(e.world, hidden) *> (observed(e), e.drain *> observed(e)).tupled }
    run(for {
      at <- start
      without <- both(hidden = false, at)
      present <- both(hidden = true, at)
      _ = List(present._1 -> without._1, present._2 -> without._2).foreach { (a, b) =>
        assertEquals(a.size, b.size)
        a.zip(b).zipWithIndex.foreach { case ((x, y), i) => assertEquals(x, y, s"probe $i") }
      }
      _ = assert(present._1.exists(_.exists(_.pending > 0)) && present._2.exists(_.exists(_.hits.nonEmpty)) && present._2.exists(_.isLeft))
    } yield ())
  }
  test(s"a query the endpoint cannot embed is unavailable with the fixed message; lexical search and an empty scope ask the endpoint nothing [$label]") {
    run(alone(IndexingPolicy.defaults)(e => for {
      _ <- e.world.attach(Alice, "pi:a1", "api")
      _ <- e.world.post(Alice, "pi:a1", "harbour words")
      _ <- e.drain
      _ <- e.world.find(Alice, "harbour")
      _ <- e.world.find(Grace, "harbour", RetrievalMode.Semantic)
      _ = assertEquals(e.embedding.queries.asScala.toVector, Vector.empty)
      _ = e.embedding.failQueries.set(true)
      refused <- semantic.traverse(mode => expectFault(e.world.find(Alice, "harbour", mode), FaultCode.Unavailable))
      _ = assertEquals(refused.map(fault => (fault.message, fault.retryAfterSeconds)), Vector.fill(2)(("query embedding failed", None)))
      _ = assertEquals(e.world.search.capabilities.modes, Vector(RetrievalMode.Lexical, RetrievalMode.Semantic, RetrievalMode.Hybrid))
      _ = assertEquals(e.world.search.capabilities.directModes, e.world.search.capabilities.modes)
    } yield ()))
  }

  test(s"the configured answer off: the endpoint receives nothing, nobody finds or counts a message in any mode; retention still deletes the messages [$label]") {
    run(alone(Off)(e => for {
      _ <- e.world.attach(Alice, "pi:a1", "api")
      _ <- e.world.attach(Bob, "pi:b1", "reviewer")
      _ <- e.world.post(Bob, "pi:b1", "harbour of bob")
      _ <- e.world.post(Alice, "pi:a1", "harbour for bob", to = Vector("bob/reviewer"))
      _ <- e.world.search.reproject
      worked <- e.drain
      _ = assertEquals((worked, e.embedding.sent), (0, Vector.empty))
      pages <- Vector(RetrievalMode.Lexical, RetrievalMode.Semantic, RetrievalMode.Hybrid).flatTraverse(mode =>
        Vector(e.world.find(Alice, "harbour", mode), e.world.find(Root, "harbour", mode, room = Some(MainRoom), othersDirect = true)).sequence)
      _ = assertEquals(pages.map(page => (page.total, page.pending)).distinct, Vector((0L, 0L)))
      _ <- e.world.time.advance(RetentionDays.days + 1.milli)
      swept <- e.world.service.sweep
      _ = assertEquals(swept.messages, 2)
    } yield ()))
  }

  test(s"an owner's preference parks and frees a message's job: while an account has paused, the endpoint receives no text of its messages and nobody finds or counts them; from its resume on the worker embeds them, each once [$label]") {
    run(alone(Choosing)(e => for {
      _ <- e.world.attach(Alice, "pi:a1", "api") *> e.world.attach(Bob, "pi:b1", "reviewer") *> e.world.attach(Carol, "pi:c1", "worker")
      _ <- e.world.post(Bob, "pi:b1", "kestrel harbour plan") *> e.world.post(Carol, "pi:c1", "kestrel from carol")
      _ <- e.choose("bob", IndexingChoice.Disable)
      first <- e.drain
      _ <- e.world.post(Bob, "pi:b1", "kestrel posted while paused")
      second <- e.drain
      parked <- answers(e.world, Alice, "kestrel")
      _ = assertEquals((first, second, e.sent), (1, 0, Set("kestrel from carol")), "only Carol's message was embedded; nothing of the paused account was sent")
      _ = assertEquals(parked, Vector.fill(2)((Set(2), 1L, 0L)))
      _ <- e.choose("bob", IndexingChoice.Enable)
      resumed <- e.drain
      freed <- answers(e.world, Alice, "kestrel")
      _ = assertEquals((resumed, e.embedding.sent.sorted), (2, Vector("kestrel from carol", "kestrel harbour plan", "kestrel posted while paused")), "after the resume Bob's messages were sent, each once")
      _ = assertEquals(freed, Vector.fill(2)((Set(1, 2, 3), 3L, 0L)))
    } yield ()))
  }

  test(s"with the configuration's answer off every message's job is parked from its post on, and an account's choice to be indexed frees that account's jobs and no other's [$label]") {
    run(alone(OffUnlessChosen)(e => for {
      _ <- e.world.attach(Alice, "pi:a1", "api") *> e.world.attach(Bob, "pi:b1", "reviewer") *> e.world.attach(Carol, "pi:c1", "worker")
      _ <- e.world.post(Bob, "pi:b1", "kestrel harbour plan") *> e.world.post(Carol, "pi:c1", "kestrel from carol")
      none <- e.drain
      _ = assertEquals((none, e.sent), (0, Set.empty[String]))
      _ <- e.choose("bob", IndexingChoice.Enable)
      chosen <- e.drain
      found <- answers(e.world, Alice, "kestrel")
      _ = assertEquals((chosen, e.sent), (1, Set("kestrel harbour plan")))
      _ = assertEquals(found, Vector.fill(2)((Set(1), 1L, 0L)))
    } yield ()))
  }

  test(s"a message that expires while its job is queued is not embedded, nobody finds or counts it, and the queue goes on with what is posted afterwards [$label]") {
    run(alone(IndexingPolicy.defaults)(e => for {
      _ <- e.world.attach(Alice, "pi:a1", "api")
      _ <- e.world.post(Alice, "pi:a1", "harbour embedded in time")
      embeddedInTime <- e.drain
      _ <- e.world.post(Alice, "pi:a1", "harbour queued until it expired")
      // The retention passes with the second message's job still queued.
      _ <- e.world.time.advance(RetentionDays.days + 1.milli)
      idle <- e.drain
      expired <- answers(e.world, Alice, Common)
      _ = assertEquals((embeddedInTime, idle, e.sent), (1, 0, Set("harbour embedded in time")), "the expired message's text never reached the endpoint")
      _ = assertEquals(expired, Vector.fill(2)((Set.empty[Int], 0L, 0L)), "nobody finds or counts either message")
      // Alice's session is seen, so that the sweep does not take it for absent.
      _ <- e.world.pull(Alice, "pi:a1", 0)
      swept <- e.world.service.sweep
      _ = assertEquals(swept.messages, 2)
      _ <- e.world.post(Alice, "pi:a1", "harbour posted afterwards")
      next <- e.drain
      found <- answers(e.world, Alice, Common)
      _ = assertEquals((next, found), (1, Vector.fill(2)((Set(3), 1L, 0L))))
    } yield ()))
  }
  test(s"sources hidden from the caller and nearer to the query than every visible one, more than the ranking window, change no hit, score, total or pending [$label]") {
    val Window = 4
    run(start.flatMap(at => embedded(IndexingPolicy.defaults, Window, othersDirectAllowed = true, at) { e =>
      val observe: IO[Vector[SearchPage]] = (for {
        mode <- semantic
        room <- Vector(None, Some(MainRoom))
        direct <- Vector(None, Some(false))
      } yield e.world.find(Alice, "kestrel", mode, room = room, direct = direct)).sequence
      // The query's own vector: nearer to it than any visible body, which holds other words too.
      val nearest = Vector("kestrel", "Kestrel", "KESTREL", "kestrel.", "kestrel!", "kestrel?")
      for {
        _ <- Vector(MainRoom, "elsewhere").traverse_(room => e.world.attach(Bob, "pi:b1", "reviewer", room = room) *> e.world.attach(Carol, "pi:c1", "worker", room = room))
        _ <- e.world.attach(Alice, "pi:a1", "api")
        _ <- Vector("harbour kestrel notes", "kestrel harbour plan", "harbour list kestrel").traverse_(body => e.world.post(Bob, "pi:b1", body))
        _ <- e.drain
        before <- observe
        _ = assertEquals(before.map(page => (page.hits.size, page.total, page.pending)).distinct, Vector((3, 3L, 0L)))
        // Twelve hidden sources: direct messages between bob and carol in alice's room, and room messages of a room alice is no member of.
        _ <- nearest.traverse_(body => e.world.post(Bob, "pi:b1", body, to = Vector("carol/worker")))
        _ <- nearest.traverse_(body => e.world.post(Bob, "pi:b1", body, room = "elsewhere"))
        pending <- observe
        _ = assertEquals(pending, before)
        completed <- e.drain
        _ = assertEquals(completed, 12)
        after <- observe
        _ = assertEquals(after, before)
        // The hidden ones rank first for a caller that may see them: selected before authorisation, they would have filled the window.
        carol <- e.world.find(Carol, "kestrel", RetrievalMode.Semantic, room = Some(MainRoom))
        _ = assertEquals((carol.hits.size, carol.hits.forall(hit => nearest.contains(hit.message.body))), (Window, true))
      } yield ()
    }))
  }
}

/** The contract on the in-memory store. */
final class MemorySearchContractSuite extends SearchPortContract {
  protected def label = "memory"
  protected def embedded[A](policy: IndexingPolicy, window: Int, othersDirectAllowed: Boolean, at: Instant)(body: Embedded => IO[A]): IO[A] = for {
    storage <- IO(MemoryBlabberStorage.preferring(java.time.Clock.systemUTC(), NoAccounts, policy, window).profiled(RetrievalProfile(ScriptedEmbedding.space, Fixtures.Projection.id)))
    scripted = new ScriptedEmbedding
    made <- World.create(storage.chat, storage.chat, Fixtures.limits, blabber.application.PostLimiter.Capacity, othersDirectAllowed,
      SearchSetup(Some(scripted.client), window, Fixtures.Projection), at)
    worker = blabber.retrieval.SearchIndex.worker(storage.index.getOrElse(fail("a storage with a profile has the worker's index")), scripted.client, 4, 120,
      500.millis, made.time.now, _ => IO.unit)
    answer <- body(new Embedded {
      val world: World = made
      val embedding: ScriptedEmbedding = scripted
      def drain: IO[Int] = worker.once.flatMap(worked => if (worked) drain.map(_ + 1) else IO.pure(0))
      def choose(owner: String, choice: IndexingChoice): IO[Unit] = storage.accounts.transaction(_.indexing(IndexingService.Blabber, policy).setChoice(owner, choice)).void
    })
  } yield answer
}
