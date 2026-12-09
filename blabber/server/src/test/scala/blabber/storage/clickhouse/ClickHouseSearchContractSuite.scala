package blabber.storage.clickhouse

import blabber.application.PostLimiter
import blabber.retrieval.SearchIndex
import blabber.storage.SearchPortContract
import blabber.support.*
import blabber.support.Fixtures.{Projection, limits}
import cats.effect.IO
import java.time.{Clock, Instant}
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.CandidatePolicy
import scala.concurrent.duration.*

/** The contract on ClickHouse: a database of the case's own on the server the runner owns, whose index has the
  * scripted endpoint's profile. */
final class ClickHouseSearchContractSuite extends SearchPortContract {
  override protected def bound: FiniteDuration = ClickHouseAdapter.bound
  protected def label = "clickhouse"
  protected def embedded[A](othersDirectAllowed: Boolean, at: Instant)(body: Embedded => IO[A]): IO[A] =
    ClickHouseAdapter.database.flatMap(ClickHouseAdapter.engine(_)).use { engine =>
      val index = ClickHouseBlabberStorage.index(Projection, Some(ScriptedEmbedding.space), IndexingPolicy.defaults)
      val storage = new ClickHouseBlabberStorage(engine, index, NoAccounts, Clock.systemUTC(), ClickHouseAdapter.Shape, ClickHouseAdapter.Admissions, StepHook.None)
      val embedding = new ScriptedEmbedding
      for {
        _ <- storage.migrate
        made <- World.create(storage.chat, storage.chat, limits, PostLimiter.Capacity, othersDirectAllowed, SearchSetup(Some(embedding.client), CandidatePolicy.candidatesPerLeg, Projection), at)
        worker = SearchIndex.worker(storage.index.getOrElse(fail("a storage with a profile has the worker's index")), embedding.client, 4, 120, 500.millis, made.time.now, _ => IO.unit)
        answer <- body(new Embedded {
          val world: World = made
          def drain: IO[Int] = worker.once.flatMap(worked => if (worked) drain.map(_ + 1) else IO.pure(0))
        })
      } yield answer
    }
}
