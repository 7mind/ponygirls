package blabber.storage

import blabber.application.PostLimiter
import blabber.retrieval.SearchIndex
import blabber.support.*
import blabber.support.Fixtures.{Projection, limits}
import cats.effect.IO
import cats.syntax.all.*
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.retrieval.{IndexingEvent, IndexingWorker, RetrievalProfile}
import scala.concurrent.duration.*

/** The contract on PostgreSQL: a database of the case's own, whose index has the scripted endpoint's profile. */
final class PostgresSearchContractSuite extends SearchPortContract {
  protected def label = "postgres"
  protected def embedded[A](setup: Setup)(body: Embedded => IO[A]): IO[A] = {
    val index = ponygirls.retrieval.postgres.WindowedIndex(SearchIndex.Namespace, Some(RetrievalProfile(ScriptedEmbedding.space, Projection.id)), IndexingService.Blabber, setup.policy, setup.window)
    PostgresAdapter.database(PostgresAdapter.config).evalTap(PostgresAdapter.registered(index)).use { database =>
      val storage = PostgresAdapter.storage(database, index)
      val scripted = new ScriptedEmbedding
      val queries = setup.clients.fold(scripted.client)(_.queries)
      val documents = setup.clients.fold(scripted.client)(_.documents)
      World.create(storage.chat, storage.chat, limits, PostLimiter.Capacity, setup.othersDirectAllowed, SearchSetup(Some(queries), setup.window, Projection), setup.at).flatMap { made =>
        val seen = new ConcurrentLinkedQueue[IndexingEvent]
        val indexing = SearchIndex.worker(PostgresAdapter.units(index, database), documents, 4, 120, 500.millis, made.time.now, event => IO(seen.add(event)).void)
        body(new Embedded {
          val world: World = made
          val chat: ChatStore = storage.chat
          val worker: IndexingWorker = indexing
          val events: ConcurrentLinkedQueue[IndexingEvent] = seen
          val embedding: ScriptedEmbedding = scripted
          def drain: IO[Int] = worker.once.flatMap(worked => if (worked) drain.map(_ + 1) else IO.pure(0))
          def choose(owner: String, choice: IndexingChoice): IO[Unit] = storage.accounts.transaction(_.indexing(IndexingService.Blabber, setup.policy).setChoice(owner, choice)).void
        })
      }
    }
  }
  protected def lexical[A](at: Instant)(body: World => IO[A]): IO[A] =
    PostgresAdapter.database(PostgresAdapter.config).use(database =>
      World.create(PostgresAdapter.chatStore(database), PostgresAdapter.chatStore(database), limits, PostLimiter.Capacity, othersDirectAllowed = true, SearchSetup.lexical, at).flatMap(body))
}
