package blabber.storage.clickhouse

import blabber.application.PostLimiter
import blabber.retrieval.SearchIndex
import blabber.storage.{ChatStore, SearchPortContract}
import blabber.support.*
import blabber.support.Fixtures.{Projection, limits}
import cats.effect.IO
import cats.syntax.all.*
import java.time.{Clock, Instant}
import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingService}
import ponygirls.retrieval.{IndexingEvent, IndexingWorker}
import ponygirls.retrieval.clickhouse.{ClickHouseRetrieval, PreferenceRows}
import scala.concurrent.duration.*

/** The contract on ClickHouse: a database of the case's own on the server the runner owns, whose index has the
  * scripted endpoint's profile. */
final class ClickHouseSearchContractSuite extends SearchPortContract {
  override protected def bound: FiniteDuration = ClickHouseAdapter.bound
  protected def label = "clickhouse"
  private def preferences(policy: IndexingPolicy): Option[PreferenceRows] = Some(PreferenceRows(ponygirls.auth.clickhouse.IndexingPreferenceLayout.Kind,
    ponygirls.auth.clickhouse.IndexingPreferenceLayout.prefix(IndexingService.Blabber), ponygirls.auth.clickhouse.IndexingPreferenceLayout.key,
    ponygirls.auth.clickhouse.IndexingPreferenceLayout.Enabled, ponygirls.auth.clickhouse.IndexingPreferenceLayout.Epoch, policy.defaultEnabled))
  protected def embedded[A](setup: Setup)(body: Embedded => IO[A]): IO[A] =
    ClickHouseAdapter.database.flatMap(ClickHouseAdapter.engine(_)).use { engine =>
      val whole = ClickHouseBlabberStorage.index(Projection, Some(ScriptedEmbedding.space), setup.policy)
      val index = new ClickHouseRetrieval(whole.namespace, whole.profile, setup.window, preferences(setup.policy))
      val storage = new ClickHouseBlabberStorage(engine, index, NoAccounts, Clock.systemUTC(), ClickHouseAdapter.Shape, ClickHouseAdapter.Admissions, StepHook.None)
      val scripted = new ScriptedEmbedding
      val queries = setup.clients.fold(scripted.client)(_.queries)
      val documents = setup.clients.fold(scripted.client)(_.documents)
      for {
        _ <- storage.migrate
        made <- World.create(storage.chat, storage.chat, limits, PostLimiter.Capacity, setup.othersDirectAllowed, SearchSetup(Some(queries), setup.window, Projection), setup.at)
        seen = new ConcurrentLinkedQueue[IndexingEvent]
        indexing = SearchIndex.worker(storage.index.getOrElse(fail("a storage with a profile has the worker's index")), documents, 4, 120, 500.millis, made.time.now,
          event => IO(seen.add(event)).void)
        answer <- body(new Embedded {
          val world: World = made
          val chat: ChatStore = storage.chat
          val worker: IndexingWorker = indexing
          val events: ConcurrentLinkedQueue[IndexingEvent] = seen
          val embedding: ScriptedEmbedding = scripted
          def drain: IO[Int] = worker.once.flatMap(worked => if (worked) drain.map(_ + 1) else IO.pure(0))
          def choose(owner: String, choice: IndexingChoice): IO[Unit] = storage.accounts.transaction(_.indexing(IndexingService.Blabber, setup.policy).setChoice(owner, choice)).void
        })
      } yield answer
    }
  protected def lexical[A](at: Instant)(body: World => IO[A]): IO[A] =
    ClickHouseAdapter.database.flatMap(ClickHouseAdapter.engine(_)).use { engine =>
      val storage = new ClickHouseBlabberStorage(engine, ClickHouseBlabberStorage.index(Projection, None, IndexingPolicy.defaults), NoAccounts, Clock.systemUTC(),
        ClickHouseAdapter.Shape, ClickHouseAdapter.Admissions, StepHook.None)
      storage.migrate *> World.create(storage.chat, storage.chat, limits, PostLimiter.Capacity, othersDirectAllowed = true, SearchSetup.lexical, at).flatMap(body)
    }
}
