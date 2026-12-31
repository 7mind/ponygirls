package blabber.storage

import blabber.auth.{BlabberAuth, DeclaredIdRecords, Standing}
import blabber.domain.{ConfigFault, Handle}
import blabber.retrieval.{ProjectionPolicy, SearchIndex}
import cats.effect.IO
import java.nio.charset.StandardCharsets
import java.sql.Connection
import java.time.Instant
import ponygirls.auth.{AccountSql, ConnectionTransactions, DeclaredInstallation, IdentityHistory, ImperativeAccountSql, IndexingPolicy, IndexingPreferenceSql,
  IndexingService, SharedAccountStorage}
import ponygirls.retrieval.{AdoptedManifest, AdoptionHistory, EmbeddingSpace, IndexProbe, ManifestLedger, ModelReadingsStore, ModelReadingsWriter, RetrievalProfile,
  RetrievalStore}
import ponygirls.retrieval.postgres.{PostgresLexicalRebuild, PostgresManifestLedger, PostgresModelReadings, PostgresRetrieval, RetrievalTransactions, SemanticScan}
import ponygirls.runtime.{JdbcDatabase, Migration, RuntimeFailure}
import scala.util.Using

/** Blabber's storage in one PostgreSQL database: the chat tables, the shared account tables and the shared retrieval
  * library's tables. Everything is a transaction of `database`, and what must change together changes in one: a chat
  * transaction writes its message's source into `retrieval` and judges its caller on its own connection; an account
  * transaction reads the identities chat data retains on its own connection; an installation of the declared
  * directory reads and writes the table `declared_ids` on its own connection, under the directory lock and with the
  * rows locked (`FOR UPDATE`). Requests run on the request admission of the pool; retention, the live hints' reads,
  * the projection at start and the embedding worker on its background admission.
  *
  * `retrieval`: the index of the database, whose rows the chat transactions write. `standing`: the rule by which a
  * chat transaction judges its caller, from the account reads of its own connection. */
final class PostgresBlabberStorage(database: JdbcDatabase, retrieval: PostgresRetrieval, standing: Standing) extends BlabberStorage {
  val accounts: SharedAccountStorage = {
    val jdbc = ConnectionTransactions.jdbc(database)
    val transactions = new ConnectionTransactions {
      def transaction[A](run: Connection => A): IO[A] = jdbc.transaction(run).adaptError(PostgresTransfer.retirementFailure)
      def afterCommit(failure: Throwable): Boolean = jdbc.afterCommit(failure)
    }
    new SharedAccountStorage(transactions, (c, fingerprints) => PostgresBlabberStorage.identities(c, fingerprints))
  }
  def declared(check: (DeclaredIdRecords, BlabberAuth) => Unit): DeclaredInstallation[BlabberAuth] =
    accounts.checked[BlabberAuth]((c, s) => check(new PostgresBlabberStorage.DeclaredRows(c), s))
  /** One statement, without a lock: a unit that only reads excludes no installation. */
  def declaredIds: IO[Map[String, Boolean]] = database.transaction(PostgresBlabberStorage.recorded(_, "SELECT id, removed_at IS NOT NULL FROM declared_ids"))
  val chat: ChatStore = new PostgresChatStore(database, retrieval, standing, accounts)
  val background: ChatStore = new PostgresChatStore(database.background, retrieval, standing, accounts)
  /** The library's units of work on the background admission, beside retention: requests never wait behind the
    * worker. */
  val index: Option[RetrievalStore] = Option.when(retrieval.profile.nonEmpty)(retrieval.units(transactions(database.background)))
  private def transactions(of: JdbcDatabase): RetrievalTransactions = new RetrievalTransactions {
    def transaction[A](run: Connection => A): IO[A] = of.transaction(run).adaptError(PostgresTransfer.retirementFailure)
  }
  /** The models' readings are the rows of the library's own three tables (`PostgresModelReadings.AdapterTables`,
    * the library's fifth migration, which every layout of the storage applies), under the index's namespace. The
    * view reads them, and the record of manifests, on the request admission of the pool; the loop writes them and
    * probes the index on its background admission, beside retention and the worker. */
  val models: Option[ModelMeasurements] = Some(new ModelMeasurements {
    val readings: ModelReadingsStore = PostgresBlabberStorage.modelReadings.units(transactions(database))
    val recording: ModelReadingsStore = PostgresBlabberStorage.modelReadings.units(transactions(database.background))
    /** One transaction that reads the rows of the ledger's table. */
    val adoptions: AdoptionHistory = new AdoptionHistory {
      def last(limit: Int): IO[List[AdoptedManifest]] = database.transaction(c => PostgresBlabberStorage.ledger.on(c).history(limit))
    }
    /** The library's own probe of the index (`PostgresRetrieval.probe`): one statement in a transaction of its own,
      * whose statement timeout is the loop's wait for it. `config` for a storage without an embedding profile. */
    def probe(clock: IO[Instant]): IndexProbe = retrieval.probe(transactions(database.background), clock, ModelReadingsWriter.ProbeDeadline)
  })
  /** The service's schema, then the library's tables and its registered profile, as Haystack and Manure carry them:
    * the library's checksummed migration ledger. Its `CREATE EXTENSION IF NOT EXISTS vector` creates nothing where the
    * extension exists, which the database's provisioning creates (the role needs no superuser rights). */
  def migrate: IO[Unit] = migrate(_ => (), reportEmpty = true)
  /** [[migrate]] with a step of a start on the record of adopted manifests ([[PostgresBlabberStorage.opening]]):
    * `record` runs in the transaction that initialises the index, after the index's initialisation, so after the
    * transaction has taken the library's lock (the library's lock before the ledger's). The profile's row, its vector
    * index and what `record` writes are committed together or not at all. */
  private def migrate(record: ManifestLedger => Unit, reportEmpty: Boolean): IO[Unit] = {
    val start = PostgresBlabberStorage.startup(database)
    PostgresBlabberStorage.schema(database) *> start.transaction(PostgresRetrieval.migrate) *>
      PostgresLexicalRebuild.atStartup(retrieval.namespace, start, reportEmpty)(IO.println) *> start.transaction { c =>
        retrieval.initialize(c)
        record(PostgresBlabberStorage.ledger.on(c))
      }
  }
}

object PostgresBlabberStorage {
  /** The namespace of Blabber's schema in the shared runtime's migration ledger. */
  val Namespace = "blabber"
  private val preFenceVersions = Vector("0001-initial")
  private val versions = preFenceVersions :+ "0002-direct-ann-compat"

  /** The storage as a server opens it: with the index of [[index]]. */
  def apply(database: JdbcDatabase, policy: ProjectionPolicy, space: Option[EmbeddingSpace], indexing: IndexingPolicy,
    standing: Standing): PostgresBlabberStorage = new PostgresBlabberStorage(database, index(policy, space, indexing), standing)

  /** The shared retrieval library in Blabber: one index of room and direct messages (owner decision Q207) in the
    * namespace `blabber` of the library's tables (`pony_retrieval_*`), in the library's account-controlled form with
    * Blabber's key (`IndexingService.Blabber`), as Haystack and Manure use it: a source's owner is its sender's
    * account, whose indexing preference (the account plane's `/indexing`, under the configured `indexing` policy)
    * every query, claim, acceptance and publication reads (design 8.2, ruling R48). With an embedding space its
    * profile is that space and the projection's policy. The semantic leg is the exact scan over the chunks a query may
    * see (`SemanticScan.Exact`): no row hidden from the caller chooses the path or takes part in an index walk. The
    * ranking window of a leg is the library's `CandidatePolicy.candidatesPerLeg`. */
  def index(policy: ProjectionPolicy, space: Option[EmbeddingSpace], indexing: IndexingPolicy): PostgresRetrieval =
    new PostgresRetrieval(SearchIndex.Namespace, space.map(RetrievalProfile(_, policy.id)), IndexingService.Blabber, indexing, SemanticScan.Exact)

  /** The record of the manifests the index was built with: the library's own ledger (`pony_retrieval_manifests`)
    * under the index's namespace. */
  private val ledger = new PostgresManifestLedger(PostgresManifestLedger.AdapterTable, SearchIndex.Namespace)
  /** The models' readings of the index: the library's own tables (`pony_retrieval_model_*`) under its namespace. */
  private val modelReadings = new PostgresModelReadings(PostgresModelReadings.AdapterTables, SearchIndex.Namespace)
  /** The database as a start opens its index ([[StoreOpening]]), with the storages of [[apply]]. `saved` is one
    * transaction that first brings the library's tables up to date, so that it finds the ledger's table whatever
    * release laid the database out. All startup transactions take the schema lock before the preferences' lock.
    * `profiled` records in the transaction that registers the profile
    * ([[PostgresBlabberStorage.migrate]]): from the index's initialisation on that transaction holds the library's
    * lock, so two starts make it one after the other, and the second reads what the first adopted. */
  def opening(database: JdbcDatabase, policy: ProjectionPolicy, indexing: IndexingPolicy, standing: Standing): StoreOpening = new StoreOpening {
    def unprofiled: IO[BlabberStorage] = { val built = PostgresBlabberStorage(database, policy, None, indexing, standing); built.migrate.as(built) }
    def saved: IO[Option[AdoptedManifest]] = startup(database).transaction { c =>
      IndexingPreferenceSql.initialize(c)
      PostgresRetrieval.migrate(c)
      ledger.on(c).current
    }
    def profiled(space: EmbeddingSpace, record: ManifestLedger => Unit): IO[BlabberStorage] = {
      val built = PostgresBlabberStorage(database, policy, Some(space), indexing, standing)
      built.migrate(record, reportEmpty = false).as(built)
    }
  }

  /** Whether an account id appears in chat data (design 4.7): a room it created or archived, a participant, a message it
    * posted or caused, a recipient, a handle of it among the outlooks a post reported (a participant of the room then,
    * which retention may have deleted since). One statement, so one state of the database. */
  private val Names = Vector("rooms" -> "created_by=?", "rooms" -> "archived_by=?", "participants" -> "owner=?", "messages" -> "sender_owner=?",
    "message_recipients" -> "owner=?",
    "messages" -> s"EXISTS(SELECT 1 FROM unnest(outlook_handles) handle WHERE split_part(handle,'${Handle.Separator}',1)=?)")
  private val Owns = Names.map((table, names) => s"EXISTS(SELECT 1 FROM $table WHERE $names)").mkString("SELECT ", " OR ", "")
  private def owns(c: Connection, id: String): Boolean = Using.resource(c.prepareStatement(Owns)) { statement =>
    Names.indices.foreach(index => statement.setString(index + 1, id))
    Using.resource(statement.executeQuery())(result => result.next() && result.getBoolean(1))
  }
  /** The names the shared module keeps from a new imperative account (signup, enrollment): the fingerprint rows, live
    * or tombstoned, and every account id in chat data, read on the connection of the account transaction that asks. */
  private def identities(c: Connection, fingerprints: IdentityHistory): IdentityHistory = username => fingerprints.retained(username) || owns(c, username)

  private def recorded(c: Connection, sql: String): Map[String, Boolean] = Using.resource(c.prepareStatement(sql)) { s =>
    Using.resource(s.executeQuery())(r => Iterator.continually(r).takeWhile(_.next()).map(row => row.getString(1) -> row.getBoolean(2)).toMap)
  }
  /** The table `declared_ids` on the installing connection. The times are the database's clock; nothing reads them. */
  private final class DeclaredRows(c: Connection) extends DeclaredIdRecords {
    private def update(sql: String, id: String): Unit = Using.resource(c.prepareStatement(sql)) { s => s.setString(1, id); s.executeUpdate(); () }
    /** Every row, locked until the installation ends: a second installation waits here (and before, at the directory
      * lock). */
    def recorded: Map[String, Boolean] = PostgresBlabberStorage.recorded(c, "SELECT id, removed_at IS NOT NULL FROM declared_ids FOR UPDATE")
    def install(id: String): Unit = update("INSERT INTO declared_ids(id, first_installed_at) VALUES (?, now())", id)
    def reinstate(id: String): Unit = update("UPDATE declared_ids SET removed_at = NULL WHERE id = ?", id)
    def remove(id: String): Unit = update("UPDATE declared_ids SET removed_at = now() WHERE id = ?", id)
    def ownsChatData(id: String): Boolean = owns(c, id)
  }

  private def load(name: String): String = {
    val resource = Option(getClass.getResourceAsStream("/" + name + ".sql")).getOrElse(throw ConfigFault("missing migration resource"))
    try new String(resource.readAllBytes(), StandardCharsets.UTF_8) finally resource.close()
  }
  /** The service's schema: the SQL files of `blabber/migrations`, read from the class path and applied through the
    * shared runtime's ledger (ordered, append-only, checksummed; an unknown or modified history fails closed); then,
    * in one transaction, the shared account tables (sessions, issued tokens, the declared directory, imperative
    * accounts, the indexing preferences) by their own versioned initialisers, as Haystack carries them. Nothing of it
    * needs a superuser. */
  private def readMigrations(resources: Vector[String]): List[Migration] =
    resources.zipWithIndex.map { case (name, index) => Migration(index + 1, name, load(name)) }.toList
  private[storage] def preFenceMigrations: List[Migration] = readMigrations(preFenceVersions)
  private[storage] def migrations: List[Migration] = readMigrations(versions)

  private[storage] def schema(database: JdbcDatabase): IO[Unit] = schema(database,migrations)

  private[storage] def schema(database: JdbcDatabase, declared: => List[Migration]): IO[Unit] =
    database.transaction(PostgresTransfer.requireActive) *> IO.blocking(declared)
      .flatMap(database.migrate(Namespace, _)).recoverWith {
        // If retirement won the schema lock after the first check, the runtime refused its ledger marker.
        case failure @ RuntimeFailure("migration-history-mismatch") =>
          database.transaction(PostgresTransfer.requireActive) *> IO.raiseError(failure)
      } *> startup(database).transaction { c =>
        AccountSql.initialize(c)
        ImperativeAccountSql.initialize(c)
        IndexingPreferenceSql.initialize(c)
      }

  private def startup(database: JdbcDatabase): RetrievalTransactions = new RetrievalTransactions {
    def transaction[A](run: Connection => A): IO[A] = database.transaction { c =>
      PostgresTransfer.lockActive(c)
      run(c)
    }
  }
}
