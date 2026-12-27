package ponygirls.auth.http4s

import cats.effect.IO
import java.sql.{Connection, DriverManager}
import ponygirls.auth.{AccountSql, AccountStorage, ConnectionTransactions, ImperativeAccountSql, IndexingPreferenceSql, MemoryAccountStorage, SharedAccountStorage}
import scala.util.Using

/** The writes of imperative user rows are the calls of the in-memory rows that changed one, counted by the rows
  * themselves (`MemoryImperativeUsers.userWrites`). */
final class MemoryAccountPlaneSuite extends AccountPlaneContract {
  /** The clock of the store of the case that runs: it stands at the suites' fixed instant until a case moves it. */
  private val storeClock = new java.util.concurrent.atomic.AtomicReference(new MovedClock)
  protected def withStorage(body: (AccountStorage, () => Long) => Unit): Unit = {
    storeClock.set(new MovedClock)
    val storage = new MemoryAccountStorage(storeClock.get)
    body(storage, () => storage.imperativeUserWrites)
  }
  override protected def advanceStoreClock: Option[java.time.Duration => Unit] = Some(by => storeClock.get.advance(by))
}

/** The shared PostgreSQL tables through `SharedAccountStorage`: one connection for the suite, every transaction committed,
  * the tables emptied before and after each case. The writes of imperative user rows are counted by the database: a
  * trigger on `ponygirls_imperative_users` moves a sequence for each row inserted, updated or deleted, which a rollback
  * does not undo; the count is read from the sequence without moving it. */
final class PostgresAccountPlaneSuite extends AccountPlaneContract {
  private val Probe = "imperative_user_writes_probe"
  private var opened = Option.empty[Connection]
  private def execute(c: Connection, sql: String): Unit = Using.resource(c.createStatement())(_.execute(sql))
  private def connection(): Connection = opened.getOrElse {
    val jdbc = sys.env.getOrElse("ACCOUNT_TEST_JDBC",
      fail("PostgreSQL required: run shared/service-auth/scripts/test-postgres.sh or nix/tests/shared-jvm.sh, which own the database and set ACCOUNT_TEST_JDBC"))
    val created = DriverManager.getConnection(jdbc, "account_test", "synthetic-test-password")
    opened = Some(created)
    created.setAutoCommit(false)
    AccountSql.initialize(created)
    ImperativeAccountSql.initialize(created)
    IndexingPreferenceSql.initialize(created)
    execute(created, s"CREATE SEQUENCE IF NOT EXISTS $Probe")
    execute(created, s"CREATE OR REPLACE FUNCTION $Probe() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN PERFORM nextval('$Probe'); RETURN NULL; END $$$$")
    execute(created, s"DROP TRIGGER IF EXISTS $Probe ON ponygirls_imperative_users")
    execute(created, s"CREATE TRIGGER $Probe AFTER INSERT OR UPDATE OR DELETE ON ponygirls_imperative_users FOR EACH ROW EXECUTE FUNCTION $Probe()")
    created.commit()
    created
  }
  /** The probe's count: the sequence's last value once it was moved, read from the sequence itself. */
  private def rowWrites(c: Connection): Long = c.synchronized {
    try Using.resource(c.createStatement())(s => Using.resource(s.executeQuery(s"SELECT last_value, is_called FROM $Probe")) { r =>
      r.next()
      if (r.getBoolean(2)) r.getLong(1) else 0L
    }) finally c.commit()
  }
  override def afterAll(): Unit = {
    opened.foreach { c =>
      try {
        c.rollback()
        execute(c, s"DROP TRIGGER IF EXISTS $Probe ON ponygirls_imperative_users")
        execute(c, s"DROP FUNCTION IF EXISTS $Probe()")
        execute(c, s"DROP SEQUENCE IF EXISTS $Probe")
        c.commit()
      } finally c.close()
    }
    super.afterAll()
  }
  private def empty(c: Connection): Unit = {
    Using.resource(c.createStatement())(_.execute("""TRUNCATE ponygirls_imperative_users,ponygirls_imperative_enrollments,
      ponygirls_account_users,ponygirls_account_sessions,ponygirls_account_tokens,ponygirls_indexing_preferences,ponygirls_account_identities"""))
    c.commit()
  }
  protected def withStorage(body: (AccountStorage, () => Long) => Unit): Unit = {
    val c = connection()
    empty(c)
    val transactions = new ConnectionTransactions {
      def afterCommit(failure: Throwable): Boolean = false
      def transaction[A](work: Connection => A): IO[A] = IO.blocking(c.synchronized {
        try {
          val result = work(c)
          c.commit()
          result
        } catch { case failure: Throwable => c.rollback(); throw failure }
      })
    }
    try body(new SharedAccountStorage(transactions, (_, fingerprints) => fingerprints), () => rowWrites(c)) finally empty(c)
  }
}
