package ponygirls.auth

import distage.{DIKey, Lifecycle}
import distage.StandardAxis.Repo
import izumi.distage.testkit.model.TestConfig
import java.sql.{Connection, DriverManager}
import org.scalatest.Assertions.{assert, assume}
import ponygirls.auth.sso.{IdentityKey, ProviderName, RuleOutcome, StoredIdentity}
import scala.util.Using
import zio.{Task, ZIO}

/** The imperative-account contract on PostgreSQL: one connection for the suite, every contract transaction committed. */
final class PostgresImperativeAccountSuite extends PostgresImperativeContract(SessionSource.Accounts)

/** The imperative-account contract on PostgreSQL once more, over the public parts of the shared tables: the contract's
  * sessions pass every call on to `SharedAccountSessions` on the suite's connection, and the core is
  * `ImperativeAccountSql.accounts` over a caller's sessions. */
final class PostgresImperativeOverLibrarySessionsSuite extends PostgresImperativeContract(SessionSource.Library)

abstract class PostgresImperativeContract(sessions: SessionSource.AxisChoiceDef) extends ImperativeAccountContract(Repo.Prod, sessions) {
  override protected def config: TestConfig = {
    val base = super.config
    base.copy(memoizationRoots = base.memoizationRoots + DIKey[PostgresImperativeConnection])
  }
}

private[auth] final class PostgresLibraryFixture(database: PostgresImperativeConnection) extends PostgresImperativeFixture(database) {
  override def library: Option[LibraryParts] = Some(new LibraryParts {
    def sessions(directory: () => Vector[AccountUser]): AccountSessions = new SharedAccountSessions(database.connection(), identity, directory)
    def sessions(directory: () => Vector[AccountUser], ownerKey: String => String): AccountSessions = new SharedAccountSessions(database.connection(), ownerKey, directory)
    def core(settings: Option[ImperativeSettings], declared: DeclaredDirectory, sessions: AccountSessions, history: IdentityHistory, derived: Derived, clock: java.time.Clock): ImperativeAccounts =
      ImperativeAccountSql.accounts(database.connection(), settings, declared, sessions, history, derived, clock)
    def indexing(service: IndexingService, policy: IndexingPolicy): IndexingPreferences = IndexingPreferenceSql.store(database.connection(), service, policy)
  })
}

private[auth] object PostgresImperativeConnection {
  def managed: Lifecycle[Task, PostgresImperativeConnection] =
    Lifecycle.make[Task, PostgresImperativeConnection](ZIO.succeed(new PostgresImperativeConnection))(db => ZIO.attemptBlocking(db.close()))
}

private[auth] final class PostgresImperativeConnection {
  private var opened = Option.empty[Connection]
  def connection(): Connection = opened.getOrElse {
    val jdbc = sys.env.get("ACCOUNT_TEST_JDBC")
    if (jdbc.isEmpty) {
      assert(!sys.env.contains("ACCOUNT_REQUIRE_POSTGRES"), "PostgreSQL required")
      assume(false, "PostgreSQL explicitly skipped: use shared/service-auth/scripts/test-postgres.sh")
    }
    val created = DriverManager.getConnection(jdbc.get, "account_test", "synthetic-test-password")
    opened = Some(created)
    created.setAutoCommit(false)
    AccountSql.initialize(created)
    ImperativeAccountSql.initialize(created)
    IndexingPreferenceSql.initialize(created)
    created.commit()
    created
  }
  def close(): Unit = opened.foreach(_.close())
}

private[auth] class PostgresImperativeFixture(database: PostgresImperativeConnection) extends ImperativeFixture {
  def withBackend(body: ImperativeBackend => Unit): Unit = {
    val c = database.connection()
    Using.resource(c.createStatement())(_.execute("""TRUNCATE ponygirls_imperative_users,ponygirls_imperative_enrollments,
      ponygirls_account_identities,ponygirls_account_users,ponygirls_account_sessions,ponygirls_account_tokens,ponygirls_indexing_preferences"""))
    c.commit()
    // The identity rows of a case are removed when it ends: the suites of the account plane, which run on this
    // database too, empty the tables they know.
    try body(new ImperativeBackend {
      def transaction[A](work: (ImperativeUserRepository, AccountRepository) => A): A =
        try {
          val result = work(new PostgresImperativeUsers(c), new PostgresAccounts(c))
          c.commit()
          result
        } catch { case failure: Throwable => c.rollback(); throw failure }
    }) finally {
      Using.resource(c.createStatement())(_.execute("TRUNCATE ponygirls_account_identities"))
      c.commit()
    }
  }
}

/** PostgreSQL only: the identities' table on a database that the release before it made and used. */
final class PostgresIdentityTableSuite extends munit.FunSuite {
  private def exec(c: Connection, sql: String): Unit = Using.resource(c.createStatement()) { statement => statement.execute(sql); () }
  private def versions(c: Connection): Vector[Int] = ImperativeStatements.query(c, "SELECT version FROM ponygirls_imperative_schema")(_.getInt(1))

  test("on a database with the imperative tables and rows of the release before, the initialiser run twice adds the identities' table and keeps the version; the rows there are read as before, an identity is written and read, and only then is the database one an export reads") {
    val jdbc = sys.env.get("ACCOUNT_TEST_JDBC")
    if (jdbc.isEmpty) {
      assert(!sys.env.contains("ACCOUNT_REQUIRE_POSTGRES"), "PostgreSQL required")
      assume(false, "PostgreSQL explicitly skipped: use shared/service-auth/scripts/test-postgres.sh")
    }
    Using.resource(DriverManager.getConnection(jdbc.get, "account_test", "synthetic-test-password")) { c =>
      c.setAutoCommit(false)
      try {
        // A schema of this case's own, in which the imperative tables are made by the statements of the release before
        // (`ImperativeAccountSql.scala` at ae05891f5), with a row in each.
        exec(c, "CREATE SCHEMA identity_table_older")
        exec(c, "SET LOCAL search_path TO identity_table_older")
        AccountSql.initialize(c)
        IndexingPreferenceSql.initialize(c)
        exec(c, "CREATE TABLE ponygirls_imperative_schema(version integer PRIMARY KEY CHECK(version>0))")
        exec(c, "INSERT INTO ponygirls_imperative_schema(version) VALUES(1)")
        exec(c, """CREATE TABLE ponygirls_imperative_users(
          id text PRIMARY KEY CHECK(id ~ '^[a-z][a-z0-9_-]{2,31}$'),
          status text NOT NULL CHECK(status IN ('pending','active','disabled')),
          email text NOT NULL CHECK(length(email) BETWEEN 3 AND 254),
          password_hash text NOT NULL,
          totp_key_id text NOT NULL, totp_nonce bytea NOT NULL, totp_secret bytea NOT NULL,
          totp_last_step bigint NOT NULL, totp_required boolean NOT NULL, admin boolean NOT NULL,
          password_failures integer NOT NULL CHECK(password_failures>=0), password_failed_at timestamptz,
          totp_failures integer NOT NULL CHECK(totp_failures>=0), totp_failed_at timestamptz,
          recovery_failures integer NOT NULL CHECK(recovery_failures>=0), recovery_failed_at timestamptz,
          created_at timestamptz NOT NULL, created_via text NOT NULL CHECK(created_via IN ('signup','enrollment')), created_by text,
          approved_by text, approved_at timestamptz, credentials_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
          CHECK(status<>'pending' OR NOT admin))""")
        exec(c, """CREATE TABLE ponygirls_imperative_enrollments(
          id text PRIMARY KEY, digest text NOT NULL UNIQUE CHECK(digest ~ '^[0-9a-f]{64}$'), username text NOT NULL UNIQUE,
          kind text NOT NULL CHECK(kind IN ('invite','reset')), created_by text NOT NULL, created_at timestamptz NOT NULL,
          expires_at timestamptz NOT NULL)""")
        exec(c, """INSERT INTO ponygirls_imperative_users VALUES('olga','active','olga@example.org','synthetic-hash','key','\x00'::bytea,'\x01'::bytea,7,false,true,
          0,NULL,0,NULL,0,NULL,'2026-01-01T00:00:00Z','signup',NULL,NULL,NULL,'2026-01-01T00:00:00Z','2026-01-01T00:00:00Z')""")
        exec(c, s"""INSERT INTO ponygirls_imperative_enrollments VALUES('enrollment-older','${Secrets.digest("synthetic older code")}','peter','invite','olga',
          '2026-01-01T00:00:00Z','2026-01-02T00:00:00Z')""")
        assert(!AccountExportSql.current(c), "a database without the identities' table is not one an export reads")
        ImperativeAccountSql.initialize(c)
        ImperativeAccountSql.initialize(c)
        assertEquals(versions(c), Vector(1))
        assert(AccountExportSql.current(c))
        val users = new PostgresImperativeUsers(c)
        assertEquals(users.users.map(row => (row.id, row.status, row.email, row.totpLastStep, row.admin)), Vector(("olga", AccountStatus.Active, "olga@example.org", 7L, true)))
        assertEquals(users.enrollments.map(row => (row.id, row.username)), Vector(("enrollment-older", "peter")))
        val identity = StoredIdentity(IdentityKey(ProviderName.parse("acme").get, "tenant-older", "subject-older"), Some("olga"), None, Some("Olga"), None, RuleOutcome.Admit,
          Some("staff"), java.time.Instant.parse("2026-01-01T00:00:00Z"), java.time.Instant.parse("2026-02-01T00:00:00Z"))
        users.putIdentity(identity)
        assertEquals((users.identity(identity.key), users.identities), (Some(identity), Vector(identity)))
      } finally c.rollback()
    }
  }
}

/** PostgreSQL only: the library's sessions in a database that has the account tables and no table of indexing
  * preferences, which a service that keeps no such preference never makes. */
final class PostgresSessionsWithoutPreferencesSuite extends munit.FunSuite {
  private def exec(c: Connection, sql: String): Unit = Using.resource(c.createStatement()) { statement => statement.execute(sql); () }

  test("without the preferences' table the sessions hold what the sessions' and the tokens' tables hold and nothing else, and the unit that asked goes on; once the table is there, a preference in it is held") {
    val jdbc = sys.env.get("ACCOUNT_TEST_JDBC")
    if (jdbc.isEmpty) {
      assert(!sys.env.contains("ACCOUNT_REQUIRE_POSTGRES"), "PostgreSQL required")
      assume(false, "PostgreSQL explicitly skipped: use shared/service-auth/scripts/test-postgres.sh")
    }
    Using.resource(DriverManager.getConnection(jdbc.get, "account_test", "synthetic-test-password")) { c =>
      c.setAutoCommit(false)
      try {
        // A schema of this case's own, with the tables a service's start makes and no other.
        exec(c, "CREATE SCHEMA sessions_without_preferences")
        exec(c, "SET LOCAL search_path TO sessions_without_preferences")
        AccountSql.initialize(c)
        ImperativeAccountSql.initialize(c)
        val rows = new PostgresAccounts(c)
        val sessions = new SharedAccountSessions(c, identity, () => Vector.empty)
        def token(owner: String): StoredToken =
          StoredToken(s"token-of-$owner", owner, Secrets.digest(s"synthetic token of $owner"), "Contract client", java.time.Instant.parse("2026-01-01T00:00:00Z"), false, Vector("api"), false)
        rows.insertSession(StoredSession("session-of-anna", "anna", Secrets.digest("synthetic session of anna"), Secrets.digest("synthetic password hash"), None))
        assertEquals(Vector("anna", "bea").map(sessions.holds), Vector(true, false))
        // What the unit writes and asks after the answer about an owner that holds nothing.
        rows.insertToken(token("bea"))
        assertEquals(Vector("anna", "bea", "cleo").map(sessions.holds), Vector(true, true, false))
        IndexingPreferenceSql.initialize(c)
        IndexingPreferenceSql.store(c, IndexingService.Manure, IndexingPolicy.defaults).setOverride("cleo", IndexingChoice.Disable)
        assertEquals(Vector("cleo", "dina").map(sessions.holds), Vector(true, false))
      } finally c.rollback()
    }
  }
}
