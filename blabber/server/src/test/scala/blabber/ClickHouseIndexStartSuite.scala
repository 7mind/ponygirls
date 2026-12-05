package blabber

import blabber.IndexStartContract.{Process, Store}
import blabber.retrieval.SearchIndex
import blabber.storage.clickhouse.ClickHouseBlabberStorage
import blabber.support.{ClickHouseAdapter, NoAccounts}
import blabber.support.Fixtures.Projection
import cats.effect.{IO, Resource}
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.TestDatabase
import ponygirls.retrieval.{AdoptedManifest, ManifestLedger}
import ponygirls.retrieval.clickhouse.ClickHouseManifestLedger
import scala.concurrent.duration.*

/** The start of a server's index on ClickHouse: a database of the case's own on the server the runner owns, which
  * holds nothing before the first start lays it out, and for each process of a case an engine of its own, through
  * the companion's constructor and its record of manifests, as `Main` opens the store. */
final class ClickHouseIndexStartSuite extends IndexStartContract {
  protected def label = "clickhouse"
  override protected def bound: FiniteDuration = ClickHouseAdapter.bound
  private val ledger = new ClickHouseManifestLedger(SearchIndex.Namespace)
  /** How long the probe of an idle engine waits for its place in the engine's queue of units that may write. */
  private val IdleWait = 5.seconds
  /** Every version of every row of a kind as the server holds them: a row that a unit wrote again is one more. */
  private def versions(database: TestDatabase, kind: String): IO[Vector[String]] = IO.blocking {
    database.rows(s"SELECT key, seq, body FROM control WHERE kind = '$kind' ORDER BY key, seq").map(row => s"${row.text("key")} ${row.whole("seq")} ${row.text("body")}")
  }
  protected def store: Resource[IO, Store] = ClickHouseAdapter.database.map { database =>
    new Store {
      def process: Resource[IO, Process] = ClickHouseAdapter.engine(database).map { engine =>
        // A unit that may write waits behind every unit of the process's engine that is open: one that writes nothing
        // ends at once where none is, and not within the wait where one is.
        val idle = engine.write(_ => ()).as(true).timeoutTo(IdleWait, IO.pure(false))
        Process(ClickHouseBlabberStorage(engine, Projection, _, IndexingPolicy.defaults, NoAccounts, ClickHouseAdapter.Shape), _.migrate, ClickHouseBlabberStorage.manifests(engine), idle)
      }
      def history: IO[List[AdoptedManifest]] = ClickHouseAdapter.engine(database).use(_.read(ledger.history(_, ManifestLedger.MaxHistory)))
      def jobs: IO[Vector[String]] = versions(database, "retrieval.job")
      def published: IO[Vector[String]] = versions(database, "retrieval.publication")
    }
  }
}
