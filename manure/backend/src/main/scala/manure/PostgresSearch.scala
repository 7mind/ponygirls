package manure

import cats.effect.IO
import java.sql.Connection
import manure.{api => wire}
import manure.storage.RootLease
import ponygirls.auth.IndexingService
import ponygirls.retrieval.{CandidatePolicy,RetrievalReads,RetrievalStore,RetrievalUnit}
import ponygirls.retrieval.postgres.{PostgresRetrieval,RetrievalTransactions,SemanticScan}

object PostgresSearch:
  private[manure] def retrieval(config: Config): PostgresRetrieval =
    new PostgresRetrieval("manure",SearchProjection.profile(config),IndexingService.Manure,config.indexingPolicy,SemanticScan.Adaptive(CandidatePolicy.exactScanChunks))

/** The search side of the store on PostgreSQL: the shared retrieval index and `manure.search_versions`, the snapshots
  * of the projected versions. Every method runs on the caller's connection and takes part in the caller's transaction;
  * none begins or ends one. `put`, `remove`, `backfill` and `pinned` are [[SearchProjection]]'s on that connection.
  */
final class PostgresSearch(engine: PostgresRetrieval,projection: SearchProjection):
  def initialize(c: Connection): Unit =
    engine.initialize(c)
    Jdbc.exec(c,"CREATE TABLE IF NOT EXISTS manure.search_versions(artifact_id bytea NOT NULL REFERENCES manure.artifacts(id) ON DELETE CASCADE, version bytea NOT NULL, metadata bytea NOT NULL, PRIMARY KEY(artifact_id,version))")
  def on(c: Connection): SearchTxn = new PostgresSearchTxn(c,engine)
  /** The view of a unit of work that only reads, on the caller's connection: no call that writes. */
  def reading(c: Connection): SearchReads = new PostgresSearchReads(c,engine)
  def put(c: Connection,a: Artifact): Unit = projection.put(on(c),a)
  def remove(c: Connection,id: String): Unit = projection.remove(on(c),id)
  def backfill(c: Connection,a: Artifact): Unit = projection.backfill(on(c),a)
  def pinned(c: Connection,id: String,version: String): wire.Artifact = projection.pinned(on(c),id,version)
  private[manure] def units(transactions: RetrievalTransactions): RetrievalStore = engine.units(transactions)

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
  */
final class PostgresSearchStore(database: JdbcTransactions,root: RootLease,search: PostgresSearch) extends SearchStore:
  def transaction[A](body: SearchTxn => A): IO[A] = database.transaction(c => body(search.on(c)))
  override def read[A](body: SearchReads => A): IO[A] = database.transaction(c => body(search.reading(c)))
  private val background = new RetrievalTransactions:
    def transaction[A](f: Connection => A): IO[A] = database.background.transaction(c => root.run(f(c)))
  val indexing: RetrievalStore = search.units(background)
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
