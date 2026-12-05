package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import cats.effect.IO
import java.sql.{Connection,ResultSet}
import java.time.{Instant,OffsetDateTime}
import java.time.temporal.ChronoUnit

/** The ledger of the manifests adopted for one namespace on PostgreSQL ([[ManifestLedger]]): the adapter's table
  * `pony_retrieval_manifests`, a row for each adoption with its place in their order, the manifest's id and its
  * document. `namespace` is the index's. Every call runs on the caller's Connection and in the caller's transaction,
  * as every call of [[PostgresRetrieval]] does: nothing here begins or ends a transaction, and a connection in
  * autocommit is `config`.
  *
  * It needs the adapter's tables and no index. A service applies [[PostgresRetrieval.migrate]] in its start
  * transaction, reads and adopts here, and only then constructs its [[PostgresRetrieval]] with the profile of the
  * adopted manifest and initializes it. From `migrate` on such a transaction holds the adapter's lock, so two starts
  * run one after the other as wholes: the second reads what the first adopted.
  *
  * '''Adoptions of one namespace are made one after another''', whatever else their transactions do. `adopt` takes an
  * advisory lock of the namespace, which lasts until the transaction ends, and reads the last adoption after it has
  * the lock. Under read committed that read holds what a transaction it waited for committed: of two transactions
  * that adopt manifests of one id, the second answers the first's adoption and writes nothing; of two that adopt
  * manifests of different ids, the second is the later adoption. Under an isolation level whose statements read the
  * state at the transaction's start, a transaction that adopts after another committed an adoption it does not read
  * fails by the table's key, and nothing of it exists. So no two transactions make the adoption of one place in the
  * order. `current` and `history` take no lock and wait for no transaction. A transaction that also applies the
  * adapter's migrations or initializes an index does so before it adopts: the adapter's lock before the namespace's.
  *
  * '''What the table holds is checked at every read.''' A row is what `adopt` writes or it is a fault: its document
  * is a valid manifest and, letter for letter, the compact document of that manifest (a text that a reader of JSON
  * would take for the same manifest is not: a member stated twice, a space, another order or escape); its id is its
  * document's; its source is one of [[ManifestSource]]. The call that reads any other row fails with an
  * `IllegalStateException` ("retrieval invariant"), and the row is neither left out nor rewritten. `current` and
  * `adopt` read the last row, `history` the rows it answers with. */
final class PostgresManifestLedger(val namespace: String) {
  import Jdbc.*
  import PostgresManifestLedger.*
  RetrievalChecks.text(namespace,128)
  private val ns=key(namespace)
  /** The ledger inside the caller's transaction. The caller owns the transaction: nothing here begins or ends it. */
  def on(c: Connection): ManifestLedger = new View(c)
  /** The ledger as a store: each unit of work is one transaction of `transactions`. A failure of `transactions` that
    * carries no class of [[ponygirls.storage.StorageFailureClass]] (the JDBC runtime's failures) leaves the outcome of
    * a unit that adopted unknown, as [[RetrievalStore]] states. */
  def units(transactions: RetrievalTransactions): ManifestLedgerStore = new ManifestLedgerStore {
    def unit[A](work: ManifestLedger => A): IO[A] = transactions.transaction(c => work(on(c)))
  }
  private final class View(c: Connection) extends ManifestLedger {
    private def transaction(): Unit = RetrievalChecks(!c.getAutoCommit,"config","retrieval requires caller transaction")
    /** The adoptions from the last one on, at most `limit`, each with its place in the order. */
    private def last(limit: Int): List[(Long,AdoptedManifest)] =
      rows(c,"SELECT ordinal,id,document,source,adopted_at FROM pony_retrieval_manifests WHERE namespace=? ORDER BY ordinal DESC LIMIT ?",ns,limit)(read)
    def current: Option[AdoptedManifest] = { transaction(); last(1).headOption.map(_._2) }
    def adopt(manifest: EmbeddingManifest,source: ManifestSource,at: Instant): AdoptedManifest = {
      transaction()
      manifest.validate()
      RetrievalChecks(!at.isBefore(ManifestLedger.FirstTime) && !at.isAfter(ManifestLedger.LastTime),"invalid","adoption time outside its bounds")
      exec(c,"SELECT pg_advisory_xact_lock(hashtextextended(?,?))",AdoptionLock+ns,AdoptionLockSeed)
      last(1).headOption match {
        case Some((_,held)) if held.manifest.id==manifest.id => held
        case latest =>
          val adopted=AdoptedManifest(manifest,source,at.truncatedTo(ChronoUnit.MICROS))
          exec(c,"INSERT INTO pony_retrieval_manifests(namespace,ordinal,id,document,source,adopted_at) VALUES(?,?,?,?,?,?)",ns,latest.fold(FirstOrdinal)(_._1+1),manifest.id,manifest.json.noSpaces,code(source),adopted.adoptedAt)
          adopted
      }
    }
    def history(limit: Int): List[AdoptedManifest] = {
      transaction()
      RetrievalChecks(limit>=1 && limit<=ManifestLedger.MaxHistory,"invalid","invalid manifest history limit")
      last(limit).map(_._2)
    }
  }
}
private[postgres] object PostgresManifestLedger {
  /** What names a namespace's advisory lock, before the namespace's key, and the seed of its hash: the number of the
    * adapter's own lock. */
  val AdoptionLock = "pony-retrieval-manifests:"
  val AdoptionLockSeed = 71393722L
  val FirstOrdinal = 1L
  def code(source: ManifestSource): String = source match {
    case ManifestSource.Reported => "reported"
    case ManifestSource.Declared => "declared"
  }
  private val sources: Map[String,ManifestSource] = ManifestSource.values.map(source => code(source) -> source).toMap
  private def fault(detail: String): Nothing = throw new IllegalStateException("retrieval invariant: "+detail)
  private def read(r: ResultSet): (Long,AdoptedManifest) = {
    val document=r.getString("document")
    val manifest=try EmbeddingManifest.parse(document) catch { case _: RetrievalError => fault("a row of the manifest ledger holds no valid manifest") }
    // A reader of JSON keeps one of two equal members and passes over spaces: only the text `adopt` writes is the row's.
    if(manifest.json.noSpaces!=document) fault("a row of the manifest ledger holds a text that is not its manifest's document")
    if(manifest.id!=r.getString("id")) fault("a row of the manifest ledger names another id than its document's")
    val source=sources.getOrElse(r.getString("source"),fault("a row of the manifest ledger names no known source"))
    (r.getLong("ordinal"),AdoptedManifest(manifest,source,r.getObject("adopted_at",classOf[OffsetDateTime]).toInstant))
  }
}
