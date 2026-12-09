package manure

import cats.effect.IO
import java.sql.Connection
import java.time.Instant
import manure.{api => wire}
import manure.storage.RootLease
import ponygirls.auth.{IndexingPolicy,IndexingPreferenceSql,IndexingService}
import ponygirls.retrieval.{AdoptedManifest,AdoptionHistory,IndexProbe,ModelReadingsStore,ModelReadingsWriter,RetrievalProfile,RetrievalReads,RetrievalStore,RetrievalUnit,WorkClaim}
import ponygirls.retrieval.postgres.{PostgresCandidatePolicy,PostgresLexicalRebuild,PostgresManifestLedger,PostgresModelReadings,PostgresRetrieval,RetrievalTransactions,SemanticScan}

object PostgresSearch:
  /** The namespace of the index of the artifacts and of the ledger of its manifests. */
  val Namespace = "manure"
  /** The ledger of the manifests the index was built with: the adapter's own table, in the index's namespace. */
  def ledger: PostgresManifestLedger = new PostgresManifestLedger(PostgresManifestLedger.AdapterTable,Namespace)
  /** The models' readings of the index: the adapter's own three tables (its fifth migration, which the unit that
    * opens the index applies), in the index's namespace. */
  private[manure] val modelReadings: PostgresModelReadings = new PostgresModelReadings(PostgresModelReadings.AdapterTables,Namespace)
  private[manure] def retrieval(policy: IndexingPolicy,profile: Option[RetrievalProfile]): PostgresRetrieval =
    new PostgresRetrieval(Namespace,profile,IndexingService.Manure,policy,SemanticScan.Adaptive(PostgresCandidatePolicy.exactScanChunks))

/** The search side of the store on PostgreSQL: the shared retrieval index, the ledger of the manifests it was built
  * with and `manure.search_versions`, the snapshots of the projected versions. Every method that takes a connection
  * runs on it and takes part in the caller's transaction; none begins or ends one. `put`, `remove`, `backfill` and
  * `pinned` are [[SearchProjection]]'s on that connection.
  *
  * The index has the profile a start opens it under: the service is wired before its start learns the manifest of its
  * embedding service, so the index is constructed by the start's unit ([[opening]], [[initialize]]) and not with this
  * object. `adopted` needs no opened index; everything else does, and is a fault before (`IllegalStateException`).
  */
final class PostgresSearch(ledger: PostgresManifestLedger,policy: IndexingPolicy,projection: SearchProjection):
  private val opened = new java.util.concurrent.atomic.AtomicReference(Option.empty[PostgresRetrieval])
  /** What a start told this store to open its index under, until the start's unit took it. */
  private val told = new java.util.concurrent.atomic.AtomicReference(Option.empty[Option[IndexOpening]])
  private def engine: PostgresRetrieval =
    opened.get.getOrElse(throw new IllegalStateException("manure invariant: the search index is used before a start opened it"))
  /** The index is the one of `profile` from here on: once; again under the same profile it changes nothing. It reads
    * and writes nothing: what a start's unit does after its record ([[initialize]]), and what opens the index of a
    * store that a start brought up before. */
  def open(profile: Option[RetrievalProfile]): Unit =
    if !opened.compareAndSet(None,Some(PostgresSearch.retrieval(policy,profile))) && engine.profile.map(_.id) != profile.map(_.id) then
      throw new IllegalStateException("manure invariant: the search index is opened under a second profile")
  /** The adoption made last, after the adapter's own tables are brought up to date without an index: the account
    * preferences first, so that this transaction takes their lock and the adapter's in the order every transaction
    * that initializes the index takes them. */
  def adopted(c: Connection): Option[AdoptedManifest] =
    IndexingPreferenceSql.initialize(c)
    PostgresRetrieval.migrate(c)
    ledger.on(c).current
  /** Schema and offline lexical maintenance commit before the root binding and profile are opened. */
  private[manure] def rebuild(transactions: JdbcTransactions): IO[Unit] =
    val owner = new RetrievalTransactions:
      def transaction[A](run: Connection => A): IO[A] = transactions.transaction(run)
    owner.transaction(PostgresRetrieval.migrate) *>
      PostgresLexicalRebuild.atStartup(PostgresSearch.Namespace,owner,reportEmpty=true)(IO.println)
  /** What the next [[initialize]] opens the index under ([[SearchStore.opening]]). */
  def opening(opening: Option[IndexOpening]): Unit = told.set(Some(opening))
  /** The index's part of the start's unit of the payload root, after that unit's own work. For an opening a start
    * told: the account preferences' lock and the adapter's (from `PostgresRetrieval.migrate` to the end of the
    * transaction starts run one after another, so the ledger this reads next is the one the record is compared
    * with), the record of the decision (`conflict` when another start adopted since this one read; an adoption is
    * written), then the index constructed under the decided profile. Then, whatever opened the index, its tables,
    * its profile's row and vector index, and the snapshots' table. */
  def initialize(c: Connection): Unit =
    told.getAndSet(None).foreach { opening =>
      opening.foreach { decided =>
        IndexingPreferenceSql.initialize(c)
        PostgresRetrieval.migrate(c)
        decided.record(ledger.on(c))
      }
      open(opening.map(_.profile))
    }
    engine.initialize(c)
    Jdbc.exec(c,"CREATE TABLE IF NOT EXISTS manure.search_versions(artifact_id bytea NOT NULL REFERENCES manure.artifacts(id) ON DELETE CASCADE, version bytea NOT NULL, metadata bytea NOT NULL, PRIMARY KEY(artifact_id,version))")
  def on(c: Connection): SearchTxn = new PostgresSearchTxn(c,engine)
  /** The view of a unit of work that only reads, on the caller's connection: no call that writes. */
  def reading(c: Connection): SearchReads = new PostgresSearchReads(c,engine)
  def put(c: Connection,a: Artifact): Unit = projection.put(on(c),a)
  def remove(c: Connection,id: String): Unit = projection.remove(on(c),id)
  def backfill(c: Connection,a: Artifact): Unit = projection.backfill(on(c),a)
  def pinned(c: Connection,id: String,version: String): wire.Artifact = projection.pinned(on(c),id,version)
  /** The index for code that runs units of work of its own, each a transaction of `transactions`. It is handed on when
    * the service is wired, so each call is one of the opened index's own store ([[PostgresRetrieval.units]]). */
  private[manure] def units(transactions: RetrievalTransactions): RetrievalStore = new RetrievalStore:
    private lazy val store = engine.units(transactions)
    val namespace: String = PostgresSearch.Namespace
    val controlsIndexing: Boolean = true
    def unit[A](work: RetrievalUnit => A): IO[A] = IO.defer(store.unit(work))
    def read[A](work: RetrievalReads => A): IO[A] = IO.defer(store.read(work))
    def claim(leaseSeconds: Int,now: Instant): IO[Option[WorkClaim]] = IO.defer(store.claim(leaseSeconds,now))
    def failureCode(error: Throwable): Option[String] = store.failureCode(error)
  /** The opened index's own probe (`PostgresRetrieval.probe`): each state is one statement in a transaction of
    * `transactions` that only reads, whose statement timeout is the wait of the loop that asks
    * (`ModelReadingsWriter.ProbeDeadline`). It is handed on when the service is wired, as [[units]] is, so the index
    * is looked for at each call; `config` for an index opened without a profile. */
  private[manure] def probe(transactions: RetrievalTransactions,clock: IO[Instant]): IndexProbe = new IndexProbe:
    private lazy val opened = engine.probe(transactions,clock,ModelReadingsWriter.ProbeDeadline)
    def state: IO[Option[ponygirls.retrieval.IndexState]] = IO.defer(opened.state)

private[manure] sealed abstract class PostgresSearchView(c: Connection) extends SearchReads:
  def snapshot(id: String,version: String): Option[String] =
    Jdbc.rows(c,"SELECT metadata FROM manure.search_versions WHERE artifact_id=? AND version=?",Exact.utf8(id),Exact.utf8(version))(r => Exact.string(r.getBytes(1))).headOption
  def snapshots(id: String): Vector[(String,String)] =
    Jdbc.rows(c,"SELECT version,metadata FROM manure.search_versions WHERE artifact_id=?",Exact.utf8(id))(r => (Exact.string(r.getBytes(1)),Exact.string(r.getBytes(2))))

/** The search side of a unit of work that only reads, on PostgreSQL: the reads of the accounts and of the index on
  * the unit's connection, with the statements they sent in [[PostgresSearchTxn]]. */
private[manure] final class PostgresSearchReads(c: Connection,engine: PostgresRetrieval) extends PostgresSearchView(c):
  val accounts: AuthReads = PostgresAuthReads(c)
  val index: RetrievalReads = engine.reads(c)

private[manure] final class PostgresSearchTxn(c: Connection,engine: PostgresRetrieval) extends PostgresSearchView(c),SearchTxn:
  val accounts: AuthTxn = PostgresAuthTxn(c)
  val index: RetrievalUnit = engine.on(c)
  def keepSnapshot(id: String,version: String,metadata: String): Unit =
    Jdbc.exec(c,"INSERT INTO manure.search_versions(artifact_id,version,metadata) VALUES(?,?,?) ON CONFLICT DO NOTHING",
      Exact.utf8(id),Exact.utf8(version),Exact.utf8(metadata))
  def replaceSnapshot(id: String,version: String,metadata: String): Unit =
    Jdbc.exec(c,"UPDATE manure.search_versions SET metadata=? WHERE artifact_id=? AND version=?",Exact.utf8(metadata),Exact.utf8(id),Exact.utf8(version))

/** [[SearchStore]] on PostgreSQL. A query's unit of work is one transaction of the request admission, without the
  * metadata lock, and one that only reads is the transaction it was before the port had the entry, over a view that
  * has no call that writes; a unit of the worker is one transaction of the background admission (restart-robustness spec §5)
  * under the root lease; a step of `reproject` is one transaction of up to [[PostgresSearchStore.ReprojectBatch]]
  * artifacts, which also recomputes the catalogue's matching columns and tag rows.
  *
  * It is also the store's [[ModelMeasurements]], and those units are transactions of `unleased`, the process's
  * transactions WITHOUT the payload root's lease: the view's reads of the readings and of the ledger's history on
  * the request admission, the loop's write (with its settlement and expiry) and its probe of the index on the
  * background admission. They are rows of the shared adapter and counts over the index, neither the catalogue nor a
  * file of the payload root, so none of them waits for a body that holds the lease, and none holds it while it
  * waits for a lock of its own or for the index: a request of the process is not held up by the view or its loop.
  * Every other unit here is one of `database`, which the process gives the lease.
  */
final class PostgresSearchStore(database: JdbcTransactions,root: RootLease,search: PostgresSearch,unleased: JdbcTransactions) extends SearchStore,ModelMeasurements:
  def transaction[A](body: SearchTxn => A): IO[A] = database.transaction(c => body(search.on(c)))
  override def read[A](body: SearchReads => A): IO[A] = database.transaction(c => body(search.reading(c)))
  private val background = new RetrievalTransactions:
    def transaction[A](f: Connection => A): IO[A] = database.background.transaction(c => root.run(f(c)))
  val indexing: RetrievalStore = search.units(background)
  private val unleasedRequests = new RetrievalTransactions:
    def transaction[A](f: Connection => A): IO[A] = unleased.transaction(f)
  private val unleasedBackground = new RetrievalTransactions:
    def transaction[A](f: Connection => A): IO[A] = unleased.background.transaction(f)
  val readings: ModelReadingsStore = PostgresSearch.modelReadings.units(unleasedRequests)
  val recording: ModelReadingsStore = PostgresSearch.modelReadings.units(unleasedBackground)
  val adoptions: AdoptionHistory = new AdoptionHistory:
    def last(limit: Int): IO[List[AdoptedManifest]] = unleased.transaction(c => PostgresSearch.ledger.on(c).history(limit))
  def probe(clock: IO[Instant]): IndexProbe = search.probe(unleasedBackground,clock)
  def adopted(): IO[Option[AdoptedManifest]] = database.transaction(search.adopted)
  def opening(opening: Option[IndexOpening]): IO[Unit] = IO(search.opening(opening))
  def reproject(): IO[Unit] =
    def loop(after: Option[String]): IO[Unit] = database.transaction { c =>
      val tx = new PostgresTxn(c,search)
      val batch = tx.artifacts(after,PostgresSearchStore.ReprojectBatch)
      batch.foreach { a =>
        CatalogueProjection.backfill(c,a)
        ArtifactMetadataProjection.backfill(c,a)
        search.backfill(c,a)
      }
      batch.lastOption.map(_.id).filter(_ => batch.size == PostgresSearchStore.ReprojectBatch)
    }.flatMap {
      case Some(next) => loop(Some(next))
      case None => IO.unit
    }
    loop(None)
object PostgresSearchStore:
  val ReprojectBatch = 1000
