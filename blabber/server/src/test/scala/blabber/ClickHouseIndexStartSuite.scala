package blabber

import blabber.IndexStartContract.{Job, Process, Store}
import blabber.retrieval.SearchIndex
import blabber.storage.clickhouse.{ClickHouseBlabberStorage, StepHook, StoreAdmissions}
import blabber.support.{ClickHouseAdapter, NoAccounts}
import blabber.support.Fixtures.Projection
import cats.effect.{IO, Resource}
import ponygirls.auth.IndexingPolicy
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64
import ponygirls.clickhouse.{Columns, KeyRange, Row, TestDatabase}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestLedger, ManifestSource, RetrievalProfile}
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
  /** The kind of the row that holds the layout of an index, as it is in the store, and the number it held before the lexical rule was bound. */
  private val IndexLayoutKind = "retrieval.layout"
  /** The kind of the rows of the index's jobs, one row a source, and more rows than a case leaves in one read. */
  private val JobKind = "retrieval.job"
  private val JobsRead = 1000
  private val EarlierIndexLayout = "2"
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
        Process(ClickHouseBlabberStorage.opening(engine, Projection, IndexingPolicy.defaults, NoAccounts, ClickHouseAdapter.Shape, StoreAdmissions.production(1000), StepHook.None), idle)
      }
      def history: IO[List[AdoptedManifest]] = ClickHouseAdapter.engine(database).use(_.read(ledger.history(_, ManifestLedger.MaxHistory)))
      def jobs: IO[Vector[String]] = versions(database, JobKind)
      /** The job rows as a unit of the engine reads them now: the id and the attempts of a row's body, the profile
        * and the state of its columns. */
      def indexing: IO[Vector[Job]] = ClickHouseAdapter.engine(database).use(_.read(_.range(KeyRange(JobKind, "", None, JobsRead, reverse = false)))).map(_.map { row =>
        val body = io.circe.parser.parse(row.body).fold(throw _, _.hcursor)
        Job(body.get[String]("id").fold(throw _, identity), row.columns.s1, row.columns.s2, body.get[Int]("attempts").fold(throw _, identity))
      })
      val queued = "queued"
      val complete = "complete"
      def published: IO[Vector[String]] = versions(database, "retrieval.publication")
      /** This store keeps no row for a profile. */
      def profiles: IO[Int] = IO.pure(0)
      def adopt(manifest: EmbeddingManifest, at: Instant): IO[Unit] = ClickHouseAdapter.engine(database).use(ledger.units(_).unit(_.adopt(manifest, ManifestSource.Reported, at))).void
      /** The row of the index's layout under a number this binary does not know: every layout of a storage of the
        * namespace is refused from then on, whatever its profile (this store keeps nothing by which it could tell). */
      def spoil(profile: RetrievalProfile): IO[Unit] = ClickHouseAdapter.engine(database).use { engine =>
        engine.write(_.put(Row(IndexLayoutKind, Base64.getUrlEncoder.withoutPadding.encodeToString(SearchIndex.Namespace.getBytes(StandardCharsets.UTF_8)), EarlierIndexLayout, Columns.empty)))
      }
    }
  }
}
