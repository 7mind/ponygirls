package blabber.storage

import blabber.auth.{ChatIdentityHistory, Standing}
import blabber.domain.ConfigFault
import blabber.retrieval.{ProjectionPolicy, SearchIndex}
import cats.effect.IO
import java.nio.charset.StandardCharsets
import java.sql.Connection
import ponygirls.auth.{AccountSql, ConnectionTransactions, ImperativeAccountSql, IndexingPolicy, IndexingPreferenceSql, IndexingService, SharedAccountStorage}
import ponygirls.retrieval.{EmbeddingSpace, RetrievalProfile, RetrievalStore}
import ponygirls.retrieval.postgres.{PostgresRetrieval, RetrievalTransactions, SemanticScan}
import ponygirls.runtime.{JdbcDatabase, Migration}

/** Blabber's storage in one PostgreSQL database: the chat tables, the shared account tables and the shared retrieval
  * library's tables. Everything is a transaction of `database`, and what must change together changes in one: a chat
  * transaction writes its message's source into `retrieval` and judges its caller on its own connection; an account
  * transaction reads the identities chat data retains on its own connection. Requests run on the request admission of
  * the pool; retention, the live hints' reads, the projection at start and the embedding worker on its background
  * admission.
  *
  * `retrieval`: the index of the database, whose rows the chat transactions write. `standing`: the rule by which a
  * chat transaction judges its caller, from the account reads of its own connection. */
final class PostgresBlabberStorage(database: JdbcDatabase, retrieval: PostgresRetrieval, standing: Standing) extends BlabberStorage {
  val accounts: SharedAccountStorage =
    new SharedAccountStorage(ConnectionTransactions.jdbc(database), (c, fingerprints) => new ChatIdentityHistory(c, fingerprints))
  val chat: ChatStore = new PostgresChatStore(database, retrieval, standing, accounts)
  val background: ChatStore = new PostgresChatStore(database.background, retrieval, standing, accounts)
  /** The library's units of work on the background admission, beside retention: requests never wait behind the
    * worker. */
  val index: Option[RetrievalStore] = Option.when(retrieval.profile.nonEmpty)(retrieval.units(new RetrievalTransactions {
    def transaction[A](run: Connection => A): IO[A] = database.background.transaction(run)
  }))
  /** The service's schema, then the library's tables and its registered profile, as Haystack and Manure carry them:
    * the library's checksummed migration ledger. Its `CREATE EXTENSION IF NOT EXISTS vector` creates nothing where the
    * extension exists, which the database's provisioning creates (the role needs no superuser rights). */
  def migrate: IO[Unit] = PostgresBlabberStorage.schema(database) *> database.transaction(retrieval.initialize)
}

object PostgresBlabberStorage {
  /** The namespace of Blabber's schema in the shared runtime's migration ledger. */
  val Namespace = "blabber"
  private val versions = Vector("0001-initial")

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

  private def load(name: String): String = {
    val resource = Option(getClass.getResourceAsStream("/" + name + ".sql")).getOrElse(throw ConfigFault("missing migration resource"))
    try new String(resource.readAllBytes(), StandardCharsets.UTF_8) finally resource.close()
  }
  /** The service's schema: the SQL files of `blabber/migrations`, read from the class path and applied through the
    * shared runtime's ledger (ordered, append-only, checksummed; an unknown or modified history fails closed); then,
    * in one transaction, the shared account tables (sessions, issued tokens, the declared directory, imperative
    * accounts, the indexing preferences) by their own versioned initialisers, as Haystack carries them. Nothing of it
    * needs a superuser. */
  private[storage] def schema(database: JdbcDatabase): IO[Unit] =
    IO.blocking(versions.zipWithIndex.map { case (name, index) => Migration(index + 1, name, load(name)) }.toList)
      .flatMap(database.migrate(Namespace, _)) *> database.transaction { c =>
        AccountSql.initialize(c)
        ImperativeAccountSql.initialize(c)
        IndexingPreferenceSql.initialize(c)
      }
}
