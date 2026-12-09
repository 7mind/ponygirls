package blabber.storage.clickhouse

import blabber.application.PostLimiter
import blabber.retrieval.SearchIndex
import blabber.storage.SearchPortContract
import blabber.support.*
import blabber.support.Fixtures.{Projection, limits}
import cats.effect.IO
import java.time.{Clock, Instant}
import cats.syntax.all.*
import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingService}
import ponygirls.retrieval.clickhouse.{ClickHouseRetrieval, PreferenceRows}
import scala.concurrent.duration.*

/** The contract on ClickHouse: a database of the case's own on the server the runner owns, whose index has the
  * scripted endpoint's profile. */
final class ClickHouseSearchContractSuite extends SearchPortContract {
  override protected def bound: FiniteDuration = ClickHouseAdapter.bound
  private def preferences(policy: IndexingPolicy): Option[PreferenceRows] = Some(PreferenceRows(ponygirls.auth.clickhouse.IndexingPreferenceLayout.Kind,
    ponygirls.auth.clickhouse.IndexingPreferenceLayout.prefix(IndexingService.Blabber), ponygirls.auth.clickhouse.IndexingPreferenceLayout.key,
    ponygirls.auth.clickhouse.IndexingPreferenceLayout.Enabled, ponygirls.auth.clickhouse.IndexingPreferenceLayout.Epoch, policy.defaultEnabled))
  protected def label = "clickhouse"
  protected def embedded[A](policy: IndexingPolicy, window: Int, othersDirectAllowed: Boolean, at: Instant)(body: Embedded => IO[A]): IO[A] =
    ClickHouseAdapter.database.flatMap(ClickHouseAdapter.engine(_)).use { engine =>
      val whole = ClickHouseBlabberStorage.index(Projection, Some(ScriptedEmbedding.space), policy)
      val index = new ClickHouseRetrieval(whole.namespace, whole.profile, window, preferences(policy))
      val storage = new ClickHouseBlabberStorage(engine, index, NoAccounts, Clock.systemUTC(), ClickHouseAdapter.Shape, ClickHouseAdapter.Admissions, StepHook.None)
      val scripted = new ScriptedEmbedding
      for {
        _ <- storage.migrate
        made <- World.create(storage.chat, storage.chat, limits, PostLimiter.Capacity, othersDirectAllowed, SearchSetup(Some(scripted.client), window, Projection), at)
        worker = SearchIndex.worker(storage.index.getOrElse(fail("a storage with a profile has the worker's index")), scripted.client, 4, 120, 500.millis, made.time.now, _ => IO.unit)
        answer <- body(new Embedded {
          val world: World = made
          val embedding: ScriptedEmbedding = scripted
          def choose(owner: String, choice: IndexingChoice): IO[Unit] = storage.accounts.transaction(_.indexing(IndexingService.Blabber, policy).setChoice(owner, choice)).void
          def drain: IO[Int] = worker.once.flatMap(worked => if (worked) drain.map(_ + 1) else IO.pure(0))
        })
      } yield answer
    }
}
