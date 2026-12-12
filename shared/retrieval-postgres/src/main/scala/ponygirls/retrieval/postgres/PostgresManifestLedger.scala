package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import cats.effect.IO
import java.sql.{Connection,ResultSet}
import java.time.{Instant,OffsetDateTime}
import java.time.temporal.ChronoUnit

/** The ledger of the manifests adopted for one namespace on PostgreSQL ([[ManifestLedger]]): a table that the caller
  * names, a row for each adoption with its place in their order, the manifest's id and its document. Every call runs
  * on the caller's Connection and in the caller's transaction, as every call of [[PostgresRetrieval]] does: nothing
  * here begins or ends a transaction, and a connection in autocommit is `config`.
  *
  * '''The table.''' `table` is the name of a table of the definition [[PostgresManifestLedger.definition]] gives,
  * which the connection resolves by its search path. The adapter's own is
  * [[PostgresManifestLedger.AdapterTable]], created by its fourth migration: a service that keeps its index in the
  * adapter's tables names that one, and `namespace` is its index's. A service with a schema and migrations of its own
  * and none of the adapter's tables (Chronicle) creates a table from the definition in a migration of its own and
  * names it. The name is written into the statements, so it is a plain identifier as the code writes one: lower-case
  * ASCII letters, digits and underscores, no digit first, at most [[PostgresManifestLedger.MaxTableBytes]] bytes, else
  * `config`. PostgreSQL reads an unquoted name without regard to case; one spelling is taken here, so that one table
  * has one name and with it one lock. The name is not quoted: a reserved word of PostgreSQL passes this check and
  * fails the first statement that names it, with PostgreSQL's own error. It is a constant of the caller's code, never
  * a value of a configuration.
  *
  * '''With the adapter's table''' the ledger needs the adapter's tables and no index. A service applies
  * [[PostgresRetrieval.migrate]] in its start transaction, reads and adopts here, and only then constructs its
  * [[PostgresRetrieval]] with the profile of the adopted manifest and initializes it. From `migrate` on such a
  * transaction holds the adapter's lock, so two starts run one after the other as wholes: the second reads what the
  * first adopted. A transaction that also applies the adapter's migrations or initializes an index does so before it
  * adopts: the adapter's lock before the ledger's.
  *
  * '''Adoptions of one namespace of one table are made one after another''', whatever else their transactions do.
  * `adopt` takes an advisory lock, which lasts until the transaction ends, and reads the last adoption after it has
  * the lock. Under read committed that read holds what a transaction it waited for committed: of two transactions
  * that adopt manifests of one id, the second answers the first's adoption and writes nothing; of two that adopt
  * manifests of different ids, the second is the later adoption. Under an isolation level whose statements read the
  * state at the transaction's start, a transaction that adopts after another committed an adoption it does not read
  * fails by the table's key, and nothing of it exists. So no two transactions make the adoption of one place in the
  * order. `current` and `history` take no lock and wait for no transaction.
  *
  * '''The lock''' is PostgreSQL's advisory lock of two keys, `pg_advisory_xact_lock(key1, key2)`: `key1` is
  * [[PostgresManifestLedger.AdoptionLockClass]] for every ledger, and `key2` is `hashtext` of the table's name, `:`
  * and the namespace's key (the base64url form of its UTF-8 bytes, without padding). A lock of one key
  * (`pg_advisory_xact_lock(key)`: the adapter's migration lock, the account library's locks, a service's fixed keys)
  * is in another key space of PostgreSQL and never meets a ledger's, whatever its number. Ledgers of different tables
  * or namespaces have different texts and so do not wait for each other, unless their texts hash to the same 32
  * bits: then an adoption of one waits for an adoption of the other to end, as it waits for one of its own
  * namespace, and like every wait for a lock it can fail by the transaction's lock timeout if it lasts longer; the
  * rows of the two stay apart. The lock is by
  * the table's name: tables of one name in two schemas of one database share their ledgers' locks the same way.
  *
  * '''What decides an identity is checked at every read.''' A row's document, id and source are what `adopt` writes
  * or the row is a fault; its time is read as stored, because nothing is decided by it (the bounds of
  * [[ManifestLedger.adopt]] are of the time `adopt` is given). Its document
  * is a valid manifest and, letter for letter, the compact document of that manifest (a text that a reader of JSON
  * would take for the same manifest is not: a member stated twice, a space, another order or escape); its id is its
  * document's; its source is one of [[ManifestSource]]. The call that reads any other row fails with an
  * `IllegalStateException` ("retrieval invariant"), and the row is neither left out nor rewritten. `current` and
  * `adopt` read the last row, `history` the rows it answers with. */
final class PostgresManifestLedger(val table: String,val namespace: String) {
  import Jdbc.*
  import PostgresManifestLedger.*
  plain(table)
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
      rows(c,s"SELECT ordinal,id,document,source,adopted_at FROM $table WHERE namespace=? ORDER BY ordinal DESC LIMIT ?",ns,limit)(read)
    def current: Option[AdoptedManifest] = { transaction(); last(1).headOption.map(_._2) }
    def adopt(manifest: EmbeddingManifest,source: ManifestSource,at: Instant): AdoptedManifest = {
      transaction()
      manifest.validate()
      RetrievalChecks(!at.isBefore(ManifestLedger.FirstTime) && !at.isAfter(ManifestLedger.LastTime),"invalid","adoption time outside its bounds")
      exec(c,"SELECT pg_advisory_xact_lock(?,hashtext(?))",AdoptionLockClass,table+LockSeparator+ns)
      last(1).headOption match {
        case Some((_,held)) if held.manifest.id==manifest.id => held
        case latest =>
          val adopted=AdoptedManifest(manifest,source,at.truncatedTo(ChronoUnit.MICROS))
          exec(c,s"INSERT INTO $table(namespace,ordinal,id,document,source,adopted_at) VALUES(?,?,?,?,?,?)",ns,latest.fold(FirstOrdinal)(_._1+1),manifest.id,manifest.json.noSpaces,code(source),adopted.adoptedAt)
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
object PostgresManifestLedger {
  /** The ledger's table among the adapter's own, which its fourth migration creates. */
  val AdapterTable = "pony_retrieval_manifests"
  /** The most bytes of a table's name: what PostgreSQL keeps of an identifier. */
  val MaxTableBytes = 63
  /** The first key of every ledger's advisory lock, in PostgreSQL's key space of the locks of two keys. */
  val AdoptionLockClass = 71393726
  /** Between the table's name and the namespace's key in the text a lock's second key is the hash of: neither holds
    * it, so two ledgers have one text only when they have one table's name and one namespace. */
  private val LockSeparator = ":"
  private val FirstOrdinal = 1L
  private val PlainIdentifier = "[a-z_][a-z0-9_]*"
  private def plain(table: String): Unit = RetrievalChecks(table.matches(PlainIdentifier) && table.length<=MaxTableBytes,"config","the manifest ledger's table is no plain identifier")
  /** The statement that creates a ledger's table under `table`, for a caller's own migration: for
    * [[AdapterTable]], letter for letter the statement of the adapter's fourth migration. `config` for a name that is
    * no plain identifier, as the ledger's constructor refuses it. */
  def definition(table: String): String = {
    plain(table)
    s"CREATE TABLE $table(namespace text NOT NULL,ordinal bigint NOT NULL,id text NOT NULL,document text NOT NULL,source text NOT NULL,adopted_at timestamptz NOT NULL,PRIMARY KEY(namespace,ordinal));"
  }
  private def code(source: ManifestSource): String = source match {
    case ManifestSource.Reported => "reported"
    case ManifestSource.Declared => "declared"
  }
  private val sources: Map[String,ManifestSource] = ManifestSource.values.map(source => code(source) -> source).toMap
  private def fault(detail: String): Nothing = throw new IllegalStateException("retrieval invariant: "+detail)
  private[postgres] def read(r: ResultSet): (Long,AdoptedManifest) = {
    val document=r.getString("document")
    val manifest=try EmbeddingManifest.parse(document) catch { case _: RetrievalError => fault("a row of the manifest ledger holds no valid manifest") }
    // A reader of JSON keeps one of two equal members and passes over spaces: only the text `adopt` writes is the row's.
    if(manifest.json.noSpaces!=document) fault("a row of the manifest ledger holds a text that is not its manifest's document")
    if(manifest.id!=r.getString("id")) fault("a row of the manifest ledger names another id than its document's")
    val source=sources.getOrElse(r.getString("source"),fault("a row of the manifest ledger names no known source"))
    (r.getLong("ordinal"),AdoptedManifest(manifest,source,r.getObject("adopted_at",classOf[OffsetDateTime]).toInstant))
  }
}
