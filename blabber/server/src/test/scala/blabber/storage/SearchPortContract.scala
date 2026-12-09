package blabber.storage

import blabber.application.SearchPage
import blabber.domain.*
import blabber.support.*
import blabber.support.Fixtures.{Alice, AlicePerson, Root, RootToken}
import blabber.support.SearchScenario.*
import cats.effect.IO
import cats.syntax.all.*
import java.time.Instant
import java.time.temporal.ChronoUnit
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
  }
  protected def embedded[A](othersDirectAllowed: Boolean, at: Instant)(body: Embedded => IO[A]): IO[A]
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
      room <- Vector(None, Some(Fixtures.MainRoom))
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
}

/** The contract on the in-memory store. */
final class MemorySearchContractSuite extends SearchPortContract {
  protected def label = "memory"
  protected def embedded[A](othersDirectAllowed: Boolean, at: Instant)(body: Embedded => IO[A]): IO[A] = for {
    storage <- IO {
      val built = MemoryBlabberStorage.indexing(java.time.Clock.systemUTC(), _ => true, NoAccounts)
      built.profile(RetrievalProfile(ScriptedEmbedding.space, Fixtures.Projection.id))
      built
    }
    embedding = new ScriptedEmbedding
    made <- World.create(storage.chat, storage.chat, Fixtures.limits, blabber.application.PostLimiter.Capacity, othersDirectAllowed,
      SearchSetup(Some(embedding.client), CandidatePolicy.candidatesPerLeg, Fixtures.Projection), at)
    worker = blabber.retrieval.SearchIndex.worker(storage.index.getOrElse(fail("a storage with a profile has the worker's index")), embedding.client, 4, 120,
      scala.concurrent.duration.DurationInt(500).millis, made.time.now, _ => IO.unit)
    answer <- body(new Embedded {
      val world: World = made
      def drain: IO[Int] = worker.once.flatMap(worked => if (worked) drain.map(_ + 1) else IO.pure(0))
    })
  } yield answer
}
