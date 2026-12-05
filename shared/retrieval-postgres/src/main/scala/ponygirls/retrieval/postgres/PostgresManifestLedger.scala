package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import cats.effect.IO
import java.nio.charset.StandardCharsets.UTF_8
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
  * '''What the table holds is checked at every read.''' A row whose document is no valid manifest, whose id is not
  * its document's, or whose source is none of [[ManifestSource]] is not what `adopt` writes: the call that reads it
  * fails with an `IllegalStateException` ("retrieval invariant"), and the row is neither left out nor rewritten.
  * `current` and `adopt` read the last row, `history` the rows it answers with.
  *
  * A manifest within its bounds is kept whatever the size of its document: [[EmbeddingManifest.MaxBytes]] bounds a
  * document read from text, and a row's document is not read under it. A manifest holding a text that UTF-8 cannot
  * encode is refused as `model-identity`: its document would not be read as it was given. An adoption at a time that
  * `timestamptz` does not hold as it is (before [[PostgresManifestLedger.FirstTime]], after
  * [[PostgresManifestLedger.LastTime]]) is refused as `invalid` and nothing is written. */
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
      val document=manifest.json.noSpaces
      RetrievalChecks(UTF_8.newEncoder().canEncode(document),"model-identity","a text of the manifest cannot be encoded")
      exec(c,"SELECT pg_advisory_xact_lock(hashtextextended(?,?))",AdoptionLock+ns,AdoptionLockSeed)
      last(1).headOption match {
        case Some((_,held)) if held.manifest.id==manifest.id => held
        case latest =>
          val adopted=AdoptedManifest(manifest,source,at.truncatedTo(ChronoUnit.MICROS))
          RetrievalChecks(!adopted.adoptedAt.isBefore(FirstTime) && !adopted.adoptedAt.isAfter(LastTime),"invalid","adoption time outside what the ledger's table holds")
          exec(c,"INSERT INTO pony_retrieval_manifests(namespace,ordinal,id,document,source,adopted_at) VALUES(?,?,?,?,?,?)",ns,latest.fold(FirstOrdinal)(_._1+1),manifest.id,document,code(source),adopted.adoptedAt)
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
  /** The times a row holds as they are: `timestamptz` reaches from 4713 BC to 294276 AD, to the microsecond. The
    * driver binds an earlier time as `-infinity`, and the database refuses a later one. */
  val FirstTime: Instant = Instant.parse("-4712-01-01T00:00:00Z")
  val LastTime: Instant = Instant.parse("+294276-12-31T23:59:59.999999Z")
  def code(source: ManifestSource): String = source match {
    case ManifestSource.Reported => "reported"
    case ManifestSource.Declared => "declared"
  }
  private val sources: Map[String,ManifestSource] = ManifestSource.values.map(source => code(source) -> source).toMap
  private def fault(detail: String): Nothing = throw new IllegalStateException("retrieval invariant: "+detail)
  private def read(r: ResultSet): (Long,AdoptedManifest) = {
    val manifest=io.circe.parser.parse(r.getString("document")).toOption.flatMap(document => try Some(EmbeddingManifest.parse(document)) catch { case _: RetrievalError => None })
      .getOrElse(fault("a row of the manifest ledger holds no valid manifest"))
    if(manifest.id!=r.getString("id")) fault("a row of the manifest ledger names another id than its document's")
    val source=sources.getOrElse(r.getString("source"),fault("a row of the manifest ledger names no known source"))
    (r.getLong("ordinal"),AdoptedManifest(manifest,source,r.getObject("adopted_at",classOf[OffsetDateTime]).toInstant))
  }
}
