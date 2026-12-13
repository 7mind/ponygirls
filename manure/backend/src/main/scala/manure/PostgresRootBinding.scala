package manure

import cats.effect.{IO,Resource}
import manure.storage.postgres.{PostgresPayloads,PostgresTransfer}
import java.sql.Connection
import ponygirls.runtime.{JdbcDatabase,Migration}
import scala.util.Using

/** [[RootBindingStore]] on PostgreSQL: the binding is the one row of `manure.root_owner`, whose primary key admits no
  * second row and which `adopt` inserts with `ON CONFLICT DO NOTHING`; no statement here updates or deletes it.
  *
  * `observe` and `initialize` are one transaction each of `transactions`, the service's, which run under the root
  * lease on the request admission; `migrate` is the migration ledger's transaction on `database`, serialized with
  * every other migration run in the database by the ledger's advisory lock. None sets an isolation level: each runs
  * at the session's default, READ COMMITTED unless the deployment changed it, so `observe`'s reads are separate
  * snapshots, and an `adopt` beside another waits for it at the primary key and then reads what it committed.
  * `initialize` runs `work`, then the record of the start's embedding manifest and the bootstrap of the retrieval
  * index under it ([[PostgresSearch.initialize]]), of `manure.search_versions` and of the account tables, in that one
  * transaction; the ledger's migrations are not part of it.
  */
final class PostgresRootBinding(database: JdbcDatabase,transactions: JdbcTransactions,search: PostgresSearch) extends RootBindingStore:
  def observe(): IO[RootOwnershipState] = transactions.transaction { c =>
    PostgresTransfer.requireActive(c)
    PostgresRootSql.observe(c)
  }
  def migrate(): IO[Unit] = database.transaction(PostgresTransfer.requireActive) *> database.migrate("manure",PostgresRootBinding.migrations)
  def initialize(work: RootBindingUnit => Unit): IO[Unit] = transactions.transaction { c =>
    PostgresTransfer.schemaLock(c)
    PostgresTransfer.requireActive(c)
    work(new PostgresRootBindingUnit(c))
    search.initialize(c)
    ponygirls.auth.AccountSql.initialize(c)
    ponygirls.auth.ImperativeAccountSql.initialize(c)
  }

private[manure] object PostgresRootBinding:
  private def schema: String =
    val input = getClass.getResourceAsStream("/001_metadata.sql")
    Require(input != null, "unavailable")
    Using.resource(scala.io.Source.fromInputStream(input,"UTF-8"))(_.mkString)
  def preFenceMigrations: List[Migration] = List(Migration(1,"metadata-byte-exact",schema),Migration(2,"physical-root-binding","CREATE TABLE IF NOT EXISTS manure.root_owner(singleton boolean PRIMARY KEY CHECK(singleton),identity bytea NOT NULL)"),CatalogueProjection.migration,ExternalPasswords.migration,ArtifactMetadataProjection.migration,ArtifactValuesSchema.migration) ++ PostgresPayloads.migrations
  def migrations: List[Migration] =
    val previous = preFenceMigrations
    previous :+ Migration(previous.last.version + 1,"direct-ann-compat","SELECT 1;")

private final class PostgresRootBindingUnit(c: Connection) extends RootBindingUnit:
  def adopt(binding: RootBinding): Unit = PostgresRootSql.adopt(c,binding.bytes)
  def stored: Option[Array[Byte]] = PostgresRootSql.stored(c)

/** [[RootMigrationStore]] on PostgreSQL, for the database `config` reaches: every unit of work is one transaction of
  * `database`, not under a root lease (the commands validate theirs inside the unit).
  *
  * The client check counts the rows of `pg_stat_activity` for this database, other than this session, whose
  * `backend_type` is `client backend`. PostgreSQL shows that column only for sessions of the connected role or of a
  * role whose privileges it has, and to `pg_read_all_stats`: for the unprivileged role a deployment runs as, a
  * session of any other role (an administrator's, a service under another role) is not counted.
  * `snapshot` is READ ONLY and REPEATABLE READ; `read` is READ ONLY at the session's default isolation, READ
  * COMMITTED unless the deployment changed it; `exclusive` takes `LOCK TABLE manure.root_owner IN ACCESS EXCLUSIVE
  * MODE` first and waits for it at most the configured lock timeout. The receipt is the one row of
  * `manure.root_identity_migrations`, which `begin` creates with its trigger when the table is absent: the primary
  * key refuses a second row, the trigger every update but `pending` to `applied` and every delete, and a missing,
  * disabled or changed trigger refuses the unit when it reads the receipt. The store's identity is the configured
  * JDBC URL and user, and the database's name and OID.
  */
final class PostgresRootMigration(config: Config,database: JdbcDatabase) extends RootMigrationStore:
  def snapshot[A](work: RootMigrationView => A): IO[A] = database.transaction { c =>
    c.setReadOnly(true);c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
    work(PostgresRootSql.view(config,c))
  }
  def read[A](work: RootMigrationView => A): IO[A] = database.transaction { c =>
    c.setReadOnly(true)
    work(PostgresRootSql.view(config,c))
  }
  def exclusive[A](work: RootMigrationUnit => A): IO[A] = database.transaction { c =>
    PostgresTransfer.schemaLock(c)
    PostgresTransfer.requireActive(c)
    PostgresRootSql.lock(c)
    work(new PostgresRootMigrationUnit(c,PostgresRootSql.view(config,c)))
  }
object PostgresRootMigration:
  /** The store of the root-identity commands: a pool of its own, opened on first use (one connection). */
  def resource(config: Config): Resource[IO,RootMigrationStore] =
    JdbcDatabase.resource(config.database).map(database => new PostgresRootMigration(config,database))

private final class PostgresRootMigrationUnit(c: Connection,val view: RootMigrationView) extends RootMigrationUnit:
  def begin(plan: RootMigrationPlan): Unit = PostgresRootSql.begin(c,plan)
  def finish(plan: RootMigrationPlan): Unit = PostgresRootSql.finish(c,plan)
