package blabber.storage

import blabber.application.PostLimiter
import blabber.retrieval.SearchIndex
import blabber.support.*
import blabber.support.Fixtures.{Projection, limits}
import cats.effect.IO
import cats.syntax.all.*
import java.time.Instant
import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingService}
import ponygirls.retrieval.RetrievalProfile
import scala.concurrent.duration.*

/** The contract on PostgreSQL: a database of the case's own, whose index has the scripted endpoint's profile. */
final class PostgresSearchContractSuite extends SearchPortContract {
  protected def label = "postgres"
  protected def embedded[A](policy: IndexingPolicy, window: Int, othersDirectAllowed: Boolean, at: Instant)(body: Embedded => IO[A]): IO[A] = {
    val index = ponygirls.retrieval.postgres.WindowedIndex(SearchIndex.Namespace, Some(RetrievalProfile(ScriptedEmbedding.space, Projection.id)), IndexingService.Blabber, policy, window)
    PostgresAdapter.database(PostgresAdapter.config).evalTap(PostgresAdapter.registered(index)).use { database =>
      val storage = PostgresAdapter.storage(database, index)
      val scripted = new ScriptedEmbedding
      World.create(storage.chat, storage.chat, limits, PostLimiter.Capacity, othersDirectAllowed, SearchSetup(Some(scripted.client), window, Projection), at).flatMap { made =>
        val worker = SearchIndex.worker(PostgresAdapter.units(index, database), scripted.client, 4, 120, 500.millis, made.time.now, _ => IO.unit)
        body(new Embedded {
          val world: World = made
          val embedding: ScriptedEmbedding = scripted
          def drain: IO[Int] = worker.once.flatMap(worked => if (worked) drain.map(_ + 1) else IO.pure(0))
          def choose(owner: String, choice: IndexingChoice): IO[Unit] = storage.accounts.transaction(_.indexing(IndexingService.Blabber, policy).setChoice(owner, choice)).void
        })
      }
    }
  }
}
