package ponygirls.auth

import java.sql.{Connection, DriverManager}
import scala.util.Using

/** The imperative-account contract on PostgreSQL: one connection for the suite, every contract transaction committed. */
final class PostgresImperativeAccountSuite extends PostgresImperativeContract

/** The imperative-account contract on PostgreSQL once more, over the public parts of the shared tables: the contract's
  * sessions pass every call on to `SharedAccountSessions` on the suite's connection, and the core is
  * `ImperativeAccountSql.accounts` over a caller's sessions. */
final class PostgresImperativeOverLibrarySessionsSuite extends PostgresImperativeContract {
  override protected def library: Option[LibraryParts] = Some(new LibraryParts {
    def sessions(directory: () => Vector[AccountUser]): AccountSessions = new SharedAccountSessions(connection(), identity, directory)
    def core(settings: Option[ImperativeSettings], declared: DeclaredDirectory, sessions: AccountSessions, history: IdentityHistory, derived: Derived, clock: java.time.Clock): ImperativeAccounts =
      ImperativeAccountSql.accounts(connection(), settings, declared, sessions, history, derived, clock)
  })
}

abstract class PostgresImperativeContract extends ImperativeAccountContract {
  private var opened = Option.empty[Connection]
  protected def connection(): Connection = opened.getOrElse {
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
  override def afterAll(): Unit = {
    opened.foreach(_.close())
    super.afterAll()
  }

  protected def withBackend(body: ImperativeBackend => Unit): Unit = {
    val c = connection()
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
