package blabber.storage

import blabber.application.PostLimiter
import blabber.retrieval.SearchIndex
import blabber.support.*
import blabber.support.Fixtures.{Projection, limits}
import cats.effect.IO
import java.time.Instant
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.CandidatePolicy
import scala.concurrent.duration.*

/** The contract on PostgreSQL: a database of the case's own, whose index has the scripted endpoint's profile. */
final class PostgresSearchContractSuite extends SearchPortContract {
  protected def label = "postgres"
  private val index = PostgresBlabberStorage.index(Projection, Some(ScriptedEmbedding.space), IndexingPolicy.defaults)
  protected def embedded[A](othersDirectAllowed: Boolean, at: Instant)(body: Embedded => IO[A]): IO[A] =
    PostgresAdapter.database(PostgresAdapter.config).evalTap(PostgresAdapter.registered(index)).use { database =>
      val store = PostgresAdapter.chatStore(database, index)
      val embedding = new ScriptedEmbedding
      World.create(store, store, limits, PostLimiter.Capacity, othersDirectAllowed, SearchSetup(Some(embedding.client), CandidatePolicy.candidatesPerLeg, Projection), at).flatMap { made =>
        val worker = SearchIndex.worker(PostgresAdapter.units(index, database), embedding.client, 4, 120, 500.millis, made.time.now, _ => IO.unit)
        body(new Embedded {
          val world: World = made
          def drain: IO[Int] = worker.once.flatMap(worked => if (worked) drain.map(_ + 1) else IO.pure(0))
        })
      }
    }
}
