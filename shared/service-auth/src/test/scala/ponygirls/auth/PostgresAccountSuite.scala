package ponygirls.auth

import distage.StandardAxis.Repo
import java.lang.reflect.{InvocationHandler, InvocationTargetException, Method, Proxy}
import java.sql.{Connection, DriverManager}
import java.time.Instant
import scala.collection.mutable
import scala.util.Using

private[auth] final class PostgresRepositoryFixture(users: Vector[AccountUser]) extends RepositoryFixture {
  import org.scalatest.Assertions.{assert, assume, fail}

  def apply(body: AccountRepository => Unit): Unit = {
    val jdbc = sys.env.get("ACCOUNT_TEST_JDBC")
    if (jdbc.isEmpty) {
      assert(!sys.env.contains("ACCOUNT_REQUIRE_POSTGRES"), "PostgreSQL required")
      assume(false, "PostgreSQL explicitly skipped: use shared/service-auth/scripts/test-postgres.sh")
    }
    Using.resource(DriverManager.getConnection(jdbc.get, "account_test", "synthetic-test-password")) { connection =>
      connection.setAutoCommit(false)
      try {
        AccountSql.initialize(connection)
        Using.resource(connection.createStatement())(_.execute("TRUNCATE ponygirls_account_sessions,ponygirls_account_tokens"))
        AccountSql.reconcile(connection, users)
        body(new PostgresAccounts(connection))
      } finally connection.rollback()
    }
  }

  def required(): Connection = {
    val jdbc = sys.env.getOrElse("ACCOUNT_TEST_JDBC", fail("PostgreSQL required: run shared/service-auth/scripts/test-postgres.sh or nix/tests/shared-jvm.sh"))
    DriverManager.getConnection(jdbc, "account_test", "synthetic-test-password")
  }
}

final class PostgresAccountSuite extends AccountContract(Repo.Prod) {
  private def postgresCase(name: String)(body: PostgresRepositoryFixture => Unit): Unit = name in {
    (fixture: PostgresRepositoryFixture) => withinCase(body(fixture))
  }

  // ---- what PostgreSQL alone can show of the rows of slice L1: the statements, and the tables an older binary made ----

  /** `c`, with the text of every statement prepared through it added to `statements`. */
  private def recording(c: Connection, statements: mutable.ArrayBuffer[String]): Connection =
    Proxy.newProxyInstance(getClass.getClassLoader, Array[Class[?]](classOf[Connection]), new InvocationHandler {
      def invoke(proxy: Any, method: Method, arguments: Array[AnyRef]): AnyRef = {
        if (method.getName == "prepareStatement") statements += arguments(0).asInstanceOf[String]
        try method.invoke(c, (if (arguments == null) Array.empty[AnyRef] else arguments)*)
        catch { case failure: InvocationTargetException => throw failure.getCause }
      }
    }).asInstanceOf[Connection]
  private def exec(c: Connection, sql: String): Unit = Using.resource(c.createStatement()) { statement => statement.execute(sql); () }
  /** `body` over the connection of a case as `withRepository` prepares it (the tables, no session and no token, the
    * contract's users installed), over the same connection with its statements recorded, and those statements; in
    * one transaction, which is rolled back. */
  private def recorded(fixture: PostgresRepositoryFixture)(body: (Connection, Connection, mutable.ArrayBuffer[String]) => Unit): Unit = {
    Using.resource(fixture.required()) { c =>
      c.setAutoCommit(false)
      try {
        AccountSql.initialize(c)
        exec(c, "TRUNCATE ponygirls_account_sessions,ponygirls_account_tokens")
        AccountSql.reconcile(c, users)
        val statements = mutable.ArrayBuffer.empty[String]
        body(c, recording(c, statements), statements)
      } finally c.rollback()
    }
  }
  private val Digest = Secrets.digest("synthetic-older-row")
  private val Other = Secrets.digest("synthetic-other-older-row")
  private val At = Instant.parse("2026-01-01T00:00:00Z")
  /** The inserts of the code before these columns (`AccountSql.scala` at 455be7d1, lines 65 and 71): an older binary's. */
  private def olderSession(c: Connection, id: String, digest: String): Unit =
    exec(c, s"INSERT INTO ponygirls_account_sessions(id,owner,digest,password_identity) VALUES('$id','alice','$digest','$digest')")
  private def olderToken(c: Connection, id: String, digest: String): Unit =
    exec(c, s"INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at,revoked) VALUES('$id','alice','$digest','Older','$At'::timestamptz,false)")

  postgresCase("PostgreSQL: on tables of account schema 2 as an older binary left them the initialiser adds the three columns once, after one read of the catalog, and the rows there read with the standard values; run again it reads the catalog and alters nothing; the version stays 2, and the older binary's statements work on the tables after it") { fixture =>
    recorded(fixture) { (c, traced, statements) =>
      // A schema of this case's own, in which the tables are made by the statements of the code before (455be7d1).
      exec(c, "CREATE SCHEMA account_rows_older")
      exec(c, "SET LOCAL search_path TO account_rows_older")
      exec(c, "CREATE TABLE ponygirls_account_schema(version integer PRIMARY KEY CHECK(version>0))")
      exec(c, "INSERT INTO ponygirls_account_schema(version) VALUES(2)")
      exec(c, """CREATE TABLE ponygirls_account_users(
        id text PRIMARY KEY, identity text NOT NULL CHECK(identity ~ '^[0-9a-f]{64}$'), enabled boolean NOT NULL)""")
      exec(c, """CREATE TABLE ponygirls_account_sessions(
        id text NOT NULL UNIQUE, owner text NOT NULL, digest text PRIMARY KEY CHECK(digest ~ '^[0-9a-f]{64}$'),
        password_identity text NOT NULL CHECK(password_identity ~ '^[0-9a-f]{64}$'))""")
      exec(c, """CREATE TABLE ponygirls_account_tokens(
        id text PRIMARY KEY, owner text NOT NULL, digest text NOT NULL UNIQUE CHECK(digest ~ '^[0-9a-f]{64}$'),
        name text NOT NULL, created_at timestamptz NOT NULL, revoked boolean NOT NULL DEFAULT false)""")
      olderSession(c, "session-older", Digest)
      olderToken(c, "issued-older", Digest)
      assertEquals(AccountSql.addedColumns(c), Set.empty[String])
      def altered: Vector[String] = statements.toVector.filter(_.startsWith("ALTER TABLE"))
      def catalogReads: Int = statements.count(_.contains("pg_attribute"))

      AccountSql.initialize(traced)
      assertEquals(altered, Vector(
        "ALTER TABLE ponygirls_account_sessions ADD COLUMN expires_at timestamptz",
        "ALTER TABLE ponygirls_account_tokens ADD COLUMN scopes text[] NOT NULL DEFAULT '{api}', ADD COLUMN managed boolean NOT NULL DEFAULT false"))
      // No lock is upgraded: both ALTER TABLE come before the first CREATE INDEX IF NOT EXISTS, which takes SHARE on its table.
      assert(statements.lastIndexWhere(_.startsWith("ALTER TABLE")) < statements.indexWhere(_.startsWith("CREATE INDEX")), statements.toVector)
      assertEquals(catalogReads, 1)
      assertEquals(AccountSql.addedColumns(c), Set("ponygirls_account_tokens.scopes", "ponygirls_account_tokens.managed", "ponygirls_account_sessions.expires_at"))
      val rows = new PostgresAccounts(c)
      assertEquals(rows.session(Digest), Some(StoredSession("session-older", "alice", Digest, Digest, None)))
      assertEquals(rows.token("issued-older"), Some(StoredToken("issued-older", "alice", Digest, "Older", At, false, Vector("api"), false)))
      def versions: Vector[Int] = Using.resource(c.createStatement())(statement => Using.resource(statement.executeQuery("SELECT version FROM ponygirls_account_schema")) { result =>
        Iterator.continually(result).takeWhile(_.next()).map(_.getInt(1)).toVector
      })
      assertEquals(versions, Vector(2))

      statements.clear()
      AccountSql.initialize(traced)
      assertEquals((altered, catalogReads, versions), (Vector.empty, 1, Vector(2)))

      // The older binary on the tables the initialiser touched: its inserts name their columns, and the rows they
      // write have the standard values; its reads take the columns it knows by name, of a row this code wrote too.
      olderSession(c, "session-after", Other)
      olderToken(c, "issued-after", Other)
      assertEquals((rows.session(Other).map(_.expiresAt), rows.token("issued-after").map(row => (row.scopes, row.managed))), (Some(None), Some((Vector("api"), false))))
      val third = Secrets.digest("synthetic-current-row")
      rows.insertSession(StoredSession("session-current", "alice", third, third, Some(At)))
      rows.insertToken(StoredToken("issued-current", "alice", third, "Current", At, false, Vector("read", "raw"), true))
      val seen = Using.resource(c.createStatement()) { statement =>
        val sessions = Using.resource(statement.executeQuery("SELECT * FROM ponygirls_account_sessions ORDER BY id")) { r =>
          Iterator.continually(r).takeWhile(_.next()).map(r => (r.getString("id"), r.getString("owner"), r.getString("digest"), r.getString("password_identity"))).toVector
        }
        val tokens = Using.resource(statement.executeQuery("SELECT * FROM ponygirls_account_tokens ORDER BY revoked,created_at,id")) { r =>
          Iterator.continually(r).takeWhile(_.next()).map(r => (r.getString("id"), r.getString("owner"), r.getString("digest"), r.getString("name"), r.getTimestamp("created_at").toInstant, r.getBoolean("revoked"))).toVector
        }
        (sessions, tokens)
      }
      assertEquals(seen, (Vector(("session-after", "alice", Other, Other), ("session-current", "alice", third, third), ("session-older", "alice", Digest, Digest)),
        Vector(("issued-after", "alice", Other, "Older", At, false), ("issued-current", "alice", third, "Current", At, false), ("issued-older", "alice", Digest, "Older", At, false))))

      // A table that lacks one of its columns alone gets that one.
      exec(c, "ALTER TABLE ponygirls_account_tokens DROP COLUMN managed")
      statements.clear()
      AccountSql.initialize(traced)
      assertEquals(altered, Vector("ALTER TABLE ponygirls_account_tokens ADD COLUMN managed boolean NOT NULL DEFAULT false"))
    }
  }

  /** `body` over two more connections on a schema of the case's own, committed, with the tables as the code of
    * 455be7d1 made them (no column added since) and one token; the schema is dropped afterwards. */
  private def older(fixture: PostgresRepositoryFixture, schema: String)(body: (Connection, Connection, Connection) => Unit): Unit = {
    def connect(): Connection = { val c = fixture.required(); exec(c, s"SET search_path TO $schema"); c }
    Using.resource(fixture.required()) { owner =>
      exec(owner, s"DROP SCHEMA IF EXISTS $schema CASCADE")
      exec(owner, s"CREATE SCHEMA $schema")
      try {
        exec(owner, s"SET search_path TO $schema")
        exec(owner, "CREATE TABLE ponygirls_account_schema(version integer PRIMARY KEY CHECK(version>0))")
        exec(owner, "INSERT INTO ponygirls_account_schema(version) VALUES(2)")
        exec(owner, "CREATE TABLE ponygirls_account_users(id text PRIMARY KEY, identity text NOT NULL CHECK(identity ~ '^[0-9a-f]{64}$'), enabled boolean NOT NULL)")
        exec(owner, """CREATE TABLE ponygirls_account_sessions(id text NOT NULL UNIQUE, owner text NOT NULL, digest text PRIMARY KEY CHECK(digest ~ '^[0-9a-f]{64}$'),
          password_identity text NOT NULL CHECK(password_identity ~ '^[0-9a-f]{64}$'))""")
        exec(owner, "CREATE INDEX ponygirls_account_session_owner ON ponygirls_account_sessions(owner)")
        exec(owner, """CREATE TABLE ponygirls_account_tokens(id text PRIMARY KEY, owner text NOT NULL, digest text NOT NULL UNIQUE CHECK(digest ~ '^[0-9a-f]{64}$'),
          name text NOT NULL, created_at timestamptz NOT NULL, revoked boolean NOT NULL DEFAULT false)""")
        exec(owner, "CREATE INDEX ponygirls_account_token_owner ON ponygirls_account_tokens(owner)")
        Using.resources(connect(), connect(), connect())(body)
      } finally exec(owner, s"DROP SCHEMA IF EXISTS $schema CASCADE")
    }
  }

  // The first start of this release beside a process that serves (task L1-2). The order is forced: the unit has read
  // its table and is held; the initialiser is started and is seen waiting for a lock; then the unit writes.
  Vector(
    ("read the tokens' table and writes it, as a token's issue or revocation does", "ponygirls_account_tokens", "ALTER TABLE ponygirls_account_tokens"),
    ("read the sessions' table and writes it and the tokens', as a sign-out and an issue do", "ponygirls_account_sessions", "ALTER TABLE ponygirls_account_sessions")
  ).foreach { (what, read, waitsAt) =>
    postgresCase(s"PostgreSQL: the initialiser's first run beside a serving unit that has $what: the initialiser waits for the unit and upgrades no lock, the unit's writes go through, and both succeed") { fixture =>
      older(fixture, "account_rows_first_start") { (unit, initialiser, watcher) =>
        unit.setAutoCommit(false); initialiser.setAutoCommit(false)
        def scalar(c: Connection, sql: String): String = Using.resource(c.createStatement())(statement => Using.resource(statement.executeQuery(sql)) { r => r.next(); r.getString(1) })
        // The unit of a serving process, of the code before: it reads, and is held before it writes.
        assertEquals(scalar(unit, s"SELECT count(*) FROM $read WHERE owner='alice'"), "0")
        val pid = scalar(initialiser, "SELECT pg_backend_pid()")
        initialiser.rollback()
        val started = new java.util.concurrent.atomic.AtomicReference(Option.empty[scala.util.Try[Unit]])
        val start = new Thread(() => started.set(Some(scala.util.Try { try { AccountSql.initialize(initialiser); initialiser.commit() } catch { case failure: Throwable => initialiser.rollback(); throw failure } })))
        start.setDaemon(true)
        start.start()
        // The initialiser waits for a lock, at the ALTER TABLE of the table the unit read: a state, read from the server.
        def waiting: String = scalar(watcher, s"SELECT coalesce((SELECT wait_event_type || ' ' || query FROM pg_stat_activity WHERE pid = $pid), '')")
        val deadline = System.nanoTime() + 60000000000L
        while (started.get.isEmpty && !waiting.startsWith("Lock")) {
          if (System.nanoTime() > deadline) fail(s"the initialiser neither ended nor waited for a lock: $waiting")
          Thread.sleep(1)
        }
        assert(started.get.isEmpty && waiting.startsWith("Lock " + waitsAt), s"the initialiser did not wait for the unit at $waitsAt: ${started.get} $waiting")
        // The unit goes on: its writes, by the older code's inserts, and its commit. None waits for the initialiser.
        if (read == "ponygirls_account_sessions") olderSession(unit, "session-beside", Digest)
        olderToken(unit, "issued-beside", Digest)
        unit.commit()
        start.join(60000)
        assertEquals(started.get.map(_.isSuccess), Some(true), s"the initialiser did not end well: ${started.get}")
        assertEquals(AccountSql.addedColumns(watcher).size, 3)
        assertEquals(new PostgresAccounts(watcher).token("issued-beside").map(row => (row.scopes, row.managed)), Some((Vector("api"), false)))
      }
    }
  }

  postgresCase("PostgreSQL: the two inserts name the new columns, with no end, the token's scopes and whether configuration manages it; a session without an end is resolved by the statements of before, and the database's clock is asked by one statement for a session that has an end") { fixture =>
    recorded(fixture) { (c, traced, statements) =>
      val accounts = new Accounts(new PostgresAccounts(traced))
      val derived = DerivedBefore.signIn("synthetic-account-password", users.flatMap(_.passwordHash).head)
      val session = accounts.login(users, "alice", "synthetic-account-password", derived)
      val issued = accounts.issue(users, session.credential, "Synthetic client")
      assertEquals(statements.toVector.filter(_.startsWith("INSERT INTO")), Vector(
        "INSERT INTO ponygirls_account_sessions(id,owner,digest,password_identity,expires_at) VALUES(?,?,?,?,?::timestamptz)",
        "INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at,revoked,scopes,managed) VALUES(?,?,?,?,?::timestamptz,?,?,?)"))
      val rows = new PostgresAccounts(c)
      assertEquals(rows.session(session.credential.digest).map(_.expiresAt), Some(None))
      assertEquals(rows.token(issued.token.id).map(row => (row.scopes, row.managed)), Some((Vector("api"), false)))
      val resolution = Vector("SELECT * FROM ponygirls_account_sessions WHERE digest=?", "SELECT * FROM ponygirls_account_users WHERE id=?")
      statements.clear()
      assertEquals(accounts.browser(users, session.secret), Some(session.credential))
      assertEquals(statements.toVector, resolution)
      // With an end, an hour ahead by the database's clock: one statement more, the clock's, asked last.
      exec(c, s"UPDATE ponygirls_account_sessions SET expires_at = clock_timestamp() + interval '1 hour' WHERE digest = '${session.credential.digest}'")
      statements.clear()
      assertEquals(accounts.browser(users, session.secret), Some(session.credential))
      assertEquals(statements.toVector, resolution :+ "SELECT clock_timestamp()")
      // The clock is the statement's, not the transaction's start: an end set to this instant has passed at the next statement.
      exec(c, s"UPDATE ponygirls_account_sessions SET expires_at = clock_timestamp() WHERE digest = '${session.credential.digest}'")
      assertEquals(accounts.browser(users, session.secret), None)
      val (began, now) = Using.resource(c.createStatement())(statement => Using.resource(statement.executeQuery("SELECT now(), clock_timestamp()")) { r =>
        r.next()
        (r.getObject(1, classOf[java.time.OffsetDateTime]).toInstant, r.getObject(2, classOf[java.time.OffsetDateTime]).toInstant)
      })
      val stored = rows.now
      assert(stored.isAfter(began) && !stored.isBefore(now), s"the store's clock $stored is not the statement's (transaction began $began, a statement before read $now)")
    }
  }

  postgresCase("PostgreSQL: a row whose scopes are no list of texts is a fault of the read, never a default: a null among them, more than one dimension") { fixture =>
    Vector("ARRAY['read', NULL]::text[]", "ARRAY[ARRAY['read'], ARRAY['raw']]::text[]").foreach { scopes =>
      recorded(fixture) { (c, _, _) =>
        exec(c, s"INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at,revoked,scopes,managed) VALUES('issued-odd','alice','$Digest','Odd','$At'::timestamptz,false,$scopes,false)")
        val rows = new PostgresAccounts(c)
        Vector[(String, () => Any)]("by id" -> (() => rows.token("issued-odd")), "by digest" -> (() => rows.tokenByDigest(Digest)), "of the owner" -> (() => rows.tokens("alice")),
          "of all" -> (() => rows.allTokens)).foreach { (read, call) =>
          val failure = scala.util.Try(call()).failed.toOption.getOrElse(fail(s"the read $read took $scopes for a list of scopes"))
          assert(!failure.isInstanceOf[AccountFailure] && failure.getMessage.contains("scopes that are no list of texts"), s"$read: $failure")
        }
      }
    }
  }

  // ---- what PostgreSQL alone can show of the operations of slice L2: the statements ----

  postgresCase("PostgreSQL: pin is a lock on the credential's row, for writing on a session and shared on a token, and endSession the pin and the delete, without an advisory lock; a rotation names neither the row's owner nor its creation time; a sweeping installation with managed tokens that finds nothing to change is one read each of the fingerprints, the sessions and the tokens under the directory's lock") { fixture =>
    recorded(fixture) { (c, traced, statements) =>
      val derived = DerivedBefore.signIn("synthetic-account-password", users.flatMap(_.passwordHash).head)
      val plain = new Accounts(new PostgresAccounts(c))
      val session = plain.login(users, "alice", "synthetic-account-password", derived)
      val issued = plain.issue(users, session.credential, "Synthetic client")
      val bearer = plain.bearer(users, issued.secret).getOrElse(fail("the token does not authenticate"))
      val accounts = new Accounts(new PostgresAccounts(traced), java.time.Clock.systemUTC(), AccountRules.standard.copy(installation = AccountInstallation.Sweeping))
      def sent(work: => Any): Vector[String] = { statements.clear(); work; statements.toVector }
      val fingerprint = "SELECT * FROM ponygirls_account_users WHERE id=?"
      val advisory = "SELECT pg_advisory_xact_lock(hashtextextended(?,71393723))"
      val readings = Vector("SELECT * FROM ponygirls_account_users", "SELECT * FROM ponygirls_account_sessions", "SELECT * FROM ponygirls_account_tokens")
      assertEquals(sent(assert(accounts.pin(users, session.credential))), Vector("SELECT * FROM ponygirls_account_sessions WHERE digest=? FOR UPDATE", fingerprint))
      assertEquals(sent(assert(accounts.pin(users, bearer))), Vector("SELECT * FROM ponygirls_account_tokens WHERE digest=? FOR SHARE", fingerprint))
      val listed = Vector(ManagedToken("cfg-a", "alice", Secrets.digest("synthetic-managed"), "Managed", Vector("api")))
      // The first installation of the list: the owner's lock, the tokens again under it, the insert.
      assertEquals(sent(accounts.install(users, Some(users), Some(listed), false)), (advisory +: readings) ++ Vector(advisory, "SELECT * FROM ponygirls_account_tokens",
        "SELECT * FROM ponygirls_account_sessions", "INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at,revoked,scopes,managed) VALUES(?,?,?,?,?::timestamptz,?,?,?)"))
      // Nothing to change: no owner's lock and no write; and no lock statement at all for a caller that holds the directory's.
      assertEquals(sent(accounts.install(users, Some(users), Some(listed), false)), advisory +: readings)
      assertEquals(sent(accounts.install(users, Some(users), Some(listed), true)), readings)
      val rotated = sent(accounts.install(users, Some(users), Some(listed.map(_.copy(digest = Secrets.digest("synthetic-rotated")))), true))
      assertEquals(rotated.filterNot(_.startsWith("SELECT")), Vector("UPDATE ponygirls_account_tokens SET digest=?,name=?,scopes=?,revoked=false WHERE id=?"))
      assertEquals(sent(accounts.endSession(users, session.credential)), Vector("SELECT * FROM ponygirls_account_sessions WHERE digest=? FOR UPDATE", fingerprint,
        "DELETE FROM ponygirls_account_sessions WHERE digest=?"))
    }
  }

  postgresCase("PostgreSQL: under the standard rules and without managed tokens the store's install sends the statements of installDeclared with reconcile, for a directory that is installed and for one that changes it") { fixture =>
    recorded(fixture) { (c, traced, statements) =>
      ImperativeAccountSql.initialize(c)
      exec(c, "TRUNCATE ponygirls_imperative_users,ponygirls_imperative_enrollments")
      val derived = DerivedBefore.signIn("synthetic-account-password", users.flatMap(_.passwordHash).head)
      val session = new Accounts(new PostgresAccounts(c)).login(users, "bob", "synthetic-account-password", derived)
      AccountSql.issue(c, users, session.credential, "Synthetic client")
      def sent(work: => Any): Vector[String] = { statements.clear(); work; statements.toVector }
      Vector(users, users.filterNot(_.id == "bob")).foreach { installing =>
        val declared = DeclaredDirectory(installing, Set.empty)
        val point = c.setSavepoint()
        val before = sent(ImperativeAccountSql.installDeclared(traced, declared)(AccountSql.reconcile(traced, installing)))
        c.rollback(point)
        assertEquals(sent(AccountSql.install(traced, imperativeAccountsOn = false, declared, installing, None)), before)
        c.rollback(point)
        assert(before.size >= 3, before)
      }
    }
  }
}
