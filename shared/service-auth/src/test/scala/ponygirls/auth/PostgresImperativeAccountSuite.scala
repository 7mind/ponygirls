package ponygirls.auth

import distage.{DIKey, Lifecycle}
import distage.StandardAxis.Repo
import izumi.distage.testkit.model.TestConfig
import java.sql.{Connection, DriverManager}
import org.scalatest.Assertions.{assert, assume}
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
    def core(settings: Option[ImperativeSettings], declared: DeclaredDirectory, sessions: AccountSessions, history: IdentityHistory, derived: Derived, clock: java.time.Clock): ImperativeAccounts =
      ImperativeAccountSql.accounts(database.connection(), settings, declared, sessions, history, derived, clock)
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
    created.commit()
    created
  }
  def close(): Unit = opened.foreach(_.close())
}

private[auth] class PostgresImperativeFixture(database: PostgresImperativeConnection) extends ImperativeFixture {
  def withBackend(body: ImperativeBackend => Unit): Unit = {
    val c = database.connection()
    Using.resource(c.createStatement())(_.execute("""TRUNCATE ponygirls_imperative_users,ponygirls_imperative_enrollments,
      ponygirls_account_users,ponygirls_account_sessions,ponygirls_account_tokens"""))
    c.commit()
    body(new ImperativeBackend {
      def transaction[A](work: (ImperativeUserRepository, AccountRepository) => A): A =
        try {
          val result = work(new PostgresImperativeUsers(c), new PostgresAccounts(c))
          c.commit()
          result
        } catch { case failure: Throwable => c.rollback(); throw failure }
    })
  }
}
