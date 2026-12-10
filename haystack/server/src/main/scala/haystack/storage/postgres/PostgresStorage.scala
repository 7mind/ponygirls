package haystack.storage.postgres

import cats.effect.IO
import haystack.retrieval.ProjectionPolicy
import haystack.storage.{ExportView, HaystackStorage, IndexManifests, ModelMeasurements, PieceBounds, Retirement, StoreExport, StoreRetirement, StoreStanding}
import ponygirls.auth.{AccountStorage, ConnectionTransactions, IdentityHistory, IndexingPolicy, IndexingPreferenceSql, IndexingService, SharedAccountStorage}
import ponygirls.retrieval.{AdoptedManifest, AdoptionHistory, IndexProbe, ManifestLedger, ModelReadingsStore, ModelReadingsWriter, RetrievalProfile, RetrievalStore}
import ponygirls.retrieval.postgres.{PostgresCandidatePolicy, PostgresManifestLedger, PostgresModelReadings, PostgresRetrieval, RetrievalTransactions, SemanticScan}
import ponygirls.runtime.JdbcDatabase
import java.sql.Connection
import java.time.Instant
import scala.util.Using

/** Retained identities (design §4.1.3 rule 3): fingerprint rows, live or tombstoned, and every author or
  * replay identity stored in Haystack data, compared ASCII case-insensitively like the fingerprints. */
private final class HaystackIdentityHistory(c:Connection,fingerprints:IdentityHistory) extends IdentityHistory {
  private val Fold="translate(%s,'ABCDEFGHIJKLMNOPQRSTUVWXYZ','abcdefghijklmnopqrstuvwxyz')=?"
  private val Columns=Vector("items"->"created_by","items"->"modified_by","item_revisions"->"modified_by","write_requests"->"principal_user")
  private val Retained=Columns.map((table,column)=>s"EXISTS(SELECT 1 FROM $table WHERE ${Fold.format(column)})").mkString("SELECT ", " OR ", "")
  def retained(username:String):Boolean=fingerprints.retained(username) || Using.resource(c.prepareStatement(Retained)) { statement=>
    Columns.indices.foreach(index=>statement.setString(index+1,username))
    Using.resource(statement.executeQuery())(result=>result.next() && result.getBoolean(1))
  }
}

/** Haystack's storage in one PostgreSQL database: the composition point of the items, the shared account tables and
  * the shared retrieval index. Everything is a transaction of `database`, and what must change together changes in one:
  * an item commit writes its projection into `retrieval` on its own connection; an account transaction reads Haystack's
  * retained identities and writes the indexing preferences on its own connection, and the SQL of the item search and of
  * the index reads those preferences where it runs. Queries and account transactions run on the request admission of the
  * pool, the worker's units of work on its background admission.
  *
  * `retrieval`: the index of the database that commits project into under `policy`. `indexing`: the policy that binds
  * the free-text atoms of the item search to the accounts' preferences; none leaves them unbound. */
final class PostgresStorage(database: JdbcDatabase, policy: ProjectionPolicy, retrieval: PostgresRetrieval, indexing: Option[IndexingPolicy])
    extends HaystackStorage with StoreExport with StoreRetirement with IndexManifests with ModelMeasurements {
  private def units(transactions: JdbcDatabase): RetrievalStore = retrieval.units(new RetrievalTransactions {
    def transaction[A](run: Connection => A): IO[A] = transactions.transaction(run)
  })
  val items: PostgresItemRepository = new PostgresItemRepository(database, Some(new PostgresProjection(policy, retrieval)), indexing)
  val accounts: AccountStorage = PostgresStorage.accounts(database)
  val index: RetrievalStore = units(database)
  val background: RetrievalStore = units(database.background)
  /** The schema migrations of Haystack and of the shared account tables, in one transaction under the schema lock. */
  def migrate(activityProjectId: String): IO[Unit] = Migrations.initialize(database, activityProjectId)
  /** The migrations of the index, then every item in key order, each in a transaction of its own under the item's lock. */
  def initializeProjection: IO[Unit] = items.initializeProjection()
  /** The manifests adopted for the index's namespace are the rows of the adapter's own ledger table
    * (`PostgresManifestLedger`). One transaction, on the request admission of the pool: it brings the adapter's
    * tables up to date (`PostgresRetrieval.migrate`, which the start of the index finds done) and reads the last
    * adoption; it creates the preferences' table first, as the start of the account-controlled index does, so that
    * every transaction takes the preferences' lock before the adapter's. Check retirement again before
    * either migration: the initial `migrate` and this lookup are separate startup transactions. */
  def saved: IO[Option[AdoptedManifest]] = database.transaction { c =>
    Migrations.serverOwned(c)
    IndexingPreferenceSql.initialize(c)
    PostgresRetrieval.migrate(c)
    PostgresStorage.manifests.on(c).current
  }
  /** The unit is the transaction that initializes the index (its migrations, the profile's row, its vector index).
    * It begins under the schema lock with the check `migrate` made of the store's ledger, so a store that was
    * retired while the start asked its embedding service is refused here as a fresh start refuses it, and a
    * retirement that comes later waits until the transaction has ended. `record` is given the ledger on that
    * transaction's connection after the index is initialized, under the adapter's lock, which makes starts run one
    * after another, and under the ledger's own once it adopts. */
  def openIndex(record: ManifestLedger => Unit): IO[IO[Unit]] = items.openProjection(c => record(PostgresStorage.manifests.on(c)))
  private def transactions(of: JdbcDatabase): RetrievalTransactions = new RetrievalTransactions {
    def transaction[A](run: Connection => A): IO[A] = of.transaction(run)
  }
  /** The models' readings are the rows of the adapter's own three tables (`PostgresModelReadings.AdapterTables`,
    * the adapter's fifth migration, which the transaction that opens the index applies), under the index's
    * namespace. The view reads them on the request admission of the pool, the loop writes them on its background
    * admission, as the worker's units of work run. */
  val readings: ModelReadingsStore = PostgresStorage.modelReadings.units(transactions(database))
  val recording: ModelReadingsStore = PostgresStorage.modelReadings.units(transactions(database.background))
  /** One transaction that reads the rows of the ledger's table, on the request admission of the pool. */
  val adoptions: AdoptionHistory = new AdoptionHistory {
    def last(limit: Int): IO[List[AdoptedManifest]] = database.transaction(c => PostgresStorage.manifests.on(c).history(limit))
  }
  /** The adapter's own probe of the index (`PostgresRetrieval.probe`): one statement in a transaction of its own on
    * the background admission, whose statement timeout is the loop's wait for it. `config` for a storage opened
    * without a profile. */
  def probe(clock: IO[Instant]): IndexProbe = retrieval.probe(transactions(database.background), clock, ModelReadingsWriter.ProbeDeadline)
  /** One transaction of `database` that only reads, at one snapshot, for as long as `work` runs ([[PostgresExport]]):
    * it holds one connection of the pool and changes nothing, neither a row nor the layout. */
  def exporting[A](bounds: PieceBounds)(work: ExportView => IO[A]): IO[A] = PostgresExport.open(database, bounds, items.decodeOutcome)(work)
  /** The retirement is one row of the schema's ledger, which every build's `migrate` reads first and refuses
    * ([[Migrations]]): written and removed in a transaction of its own under the schema lock. */
  def standing: IO[StoreStanding] = Migrations.standing(database)
  def retire(retirement: Retirement): IO[Unit] = Migrations.retire(database, retirement)
  def restore(retirement: Retirement): IO[Unit] = Migrations.restore(database, retirement)
}
object PostgresStorage {
  /** The storage as a server opens it: the account-controlled index of Haystack's namespace in the shared retrieval
    * tables, with the adaptive semantic scan, and the item search bound to the same preferences. */
  def apply(database: JdbcDatabase, policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): PostgresStorage =
    new PostgresStorage(database, policy, new PostgresRetrieval(HaystackStorage.IndexNamespace, profile, IndexingService.Haystack, indexing, SemanticScan.Adaptive(PostgresCandidatePolicy.exactScanChunks)), Some(indexing))
  /** The ledger of the manifests adopted for Haystack's index: the adapter's own table, the index's namespace. */
  private val manifests = new PostgresManifestLedger(PostgresManifestLedger.AdapterTable, HaystackStorage.IndexNamespace)
  /** The models' readings of Haystack's index: the adapter's own tables, the index's namespace. */
  private val modelReadings = new PostgresModelReadings(PostgresModelReadings.AdapterTables, HaystackStorage.IndexNamespace)
  /** The shared account tables in Haystack's transactions, with Haystack's retained identities. Reuses the
    * application's connection admission and transaction owner. */
  def accounts(database: JdbcDatabase): AccountStorage =
    new SharedAccountStorage(ConnectionTransactions.jdbc(database), (c, fingerprints) => new HaystackIdentityHistory(c, fingerprints))
}
