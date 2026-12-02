package ponygirls.auth

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.sql.{Connection, DriverManager}
import java.time.Clock
import scala.concurrent.duration.*
import scala.util.Using

/** What [[AccountStorage]] guarantees of its units of work whatever keeps the rows: stated once and run on the in-memory
  * storage and on the shared PostgreSQL tables. */
abstract class AccountStorageContract extends munit.FunSuite {
  /** A storage over empty stores, whose units of work run side by side where the store lets them. */
  protected def withStorage(body: AccountStorage => Unit): Unit

  private val SyntheticPassword = "synthetic-storage-password-not-a-secret"
  private lazy val users = Vector(AccountUser("alice", "human", "Alice", Some("alice"), Some(Password.hash(SyntheticPassword.toCharArray)), true, AccountOrigin.Declarative))
  private lazy val declared = DeclaredDirectory(users, Set.empty)
  /** The check of the password, made before the unit of work that signs in. */
  private lazy val verified: Derived = DerivedBefore.signIn(SyntheticPassword, users.flatMap(_.passwordHash)*)
  override def beforeAll(): Unit = {
    super.beforeAll()
    verified
    ()
  }

  test("the view of a unit of work that only reads has none of the calls that write or exclude: the compiler refuses them") {
    val refused = List(
      compileErrors("(??? : AccountReads).installDeclared(???, ???)"),
      compileErrors("(??? : AccountReads).loginReplacing(???, ???, ???, ???, ???)"),
      compileErrors("(??? : AccountReads).logout(???, ???)"),
      compileErrors("(??? : AccountReads).issue(???, ???, ???)"),
      compileErrors("(??? : AccountReads).revoke(???, ???, ???)"),
      compileErrors("(??? : AccountReads).imperative(???, ???, ???, ???, ???, ???)"),
      compileErrors("(??? : AccountReads).indexing(???, ???)"))
    refused.foreach(error => assert(error.contains("is not a member of ponygirls.auth.AccountReads"), error))
    // The same calls on the view of a transaction, and the reads on both views, are the port.
    assertEquals(compileErrors("(??? : AccountStore).logout(???, ???); (??? : AccountStore).tokens(???); (??? : AccountReads).tokens(???)"), "")
  }

  test("no call of a unit of work takes a password hasher: where the derivations made before the unit are expected the compiler refuses one, and nothing outside the module makes them") {
    val refused = List(
      compileErrors("(??? : AccountStore).loginReplacing(???, ???, ???, (??? : PasswordHasher), ???)"),
      compileErrors("(??? : AccountStore).imperative(???, ???, ???, (??? : PasswordHasher), ???, ???)"),
      compileErrors("(??? : ImperativeTransactions).run((??? : PasswordHasher))((core: ImperativeAccounts) => ())"),
      compileErrors("(??? : IndexingAccountTransactions).run((??? : PasswordHasher))((core: ImperativeAccounts, preferences: IndexingPreferences) => ())"))
    refused.foreach(error => assert(error.contains("Required: ponygirls.auth.Derived"), error))
    // A password alone, as the port took it before, is refused too.
    assert(compileErrors("(??? : AccountStore).loginReplacing(???, ???, ???, None)").nonEmpty)
    assert(compileErrors("new Derived(Map.empty, Map.empty, _ => false, () => ())").contains("cannot be accessed"), "the results of derivations can be made up")
    // The derivations made before a unit of work, and none, are what the calls take.
    assertEquals(compileErrors("(??? : AccountStore).loginReplacing(???, ???, ???, Derived.none, ???); (??? : ImperativeTransactions).run(Derived.none)(_ => ())"), "")
  }

  test("a unit of work that only reads sees what the transactions before it wrote, and of a transaction that runs beside it everything or nothing") {
    withStorage { storage =>
      val session = storage.transaction { store =>
        store.installDeclared(declared, users)
        store.loginReplacing(users, "alice", SyntheticPassword, verified, None).session
      }.unsafeRunSync()
      assertEquals(storage.read(store => (store.browser(users, session.secret), store.bearer(users, session.secret), store.tokens("alice"),
        store.directory(None, declared).map(_.id), store.administrator(None, declared, "alice"), store.activeImperativeUsers())).unsafeRunSync(),
        (Some(session.credential), None, Vector.empty, Vector("alice"), false, 0))
      val rounds = 20
      // Each transaction changes two tokens together: it issues a pair, or revokes the pair that is active.
      val writer = (1 to rounds).toList.traverse_ { round =>
        storage.transaction { store => store.issue(users, session.credential, s"first-$round"); store.issue(users, session.credential, s"second-$round"); () } *>
          storage.transaction(store => store.tokens("alice").filterNot(_.revoked).foreach(token => store.revoke(users, session.credential, token.id)))
      }
      val (observed, last) = (for {
        done <- IO.ref(false)
        seen <- IO.ref(Vector.empty[(Int, Int)])
        reader = storage.read(_.tokens("alice")).flatMap(listed => seen.update(_ :+ (listed.count(!_.revoked), listed.size))).whileM_(done.get.map(!_))
        _ <- (writer.guarantee(done.set(true)), reader, reader).parTupled
        observed <- seen.get
        last <- storage.read(_.tokens("alice"))
      } yield (observed, last)).timeout(60.seconds).unsafeRunSync()
      assert(observed.nonEmpty)
      // A pair half issued or half revoked is one active token, or an odd number of listed ones.
      assertEquals(observed.filterNot((active, listed) => (active == 0 || active == 2) && listed % 2 == 0), Vector.empty)
      assertEquals((last.count(!_.revoked), last.size), (0, 2 * rounds))
    }
  }
}

final class MemoryAccountStorageSuite extends AccountStorageContract {
  protected def withStorage(body: AccountStorage => Unit): Unit = body(new MemoryAccountStorage(Clock.systemUTC()))
}

/** The shared PostgreSQL tables through `SharedAccountStorage`, a connection of its own for each unit of work, so that
  * units run side by side as a service's pool lets them; the tables are emptied before and after each case. */
final class PostgresAccountStorageSuite extends AccountStorageContract {
  private def connect(): Connection = {
    val jdbc = sys.env.getOrElse("ACCOUNT_TEST_JDBC",
      fail("PostgreSQL required: run shared/service-auth/scripts/test-postgres.sh or nix/tests/shared-jvm.sh, which own the database and set ACCOUNT_TEST_JDBC"))
    val connection = DriverManager.getConnection(jdbc, "account_test", "synthetic-test-password")
    connection.setAutoCommit(false)
    connection
  }
  private def committed[A](work: Connection => A): A = Using.resource(connect()) { c =>
    try {
      val result = work(c)
      c.commit()
      result
    } catch { case failure: Throwable => c.rollback(); throw failure }
  }
  private def empty(): Unit = committed { c =>
    Using.resource(c.createStatement())(_.execute("""TRUNCATE ponygirls_imperative_users,ponygirls_imperative_enrollments,
      ponygirls_account_users,ponygirls_account_sessions,ponygirls_account_tokens,ponygirls_indexing_preferences"""))
    ()
  }
  protected def withStorage(body: AccountStorage => Unit): Unit = {
    committed { c => AccountSql.initialize(c); ImperativeAccountSql.initialize(c); IndexingPreferenceSql.initialize(c) }
    empty()
    val transactions = new ConnectionTransactions {
      def afterCommit(failure: Throwable): Boolean = false
      def transaction[A](work: Connection => A): IO[A] = IO.blocking(committed(work))
    }
    try body(new SharedAccountStorage(transactions, (_, fingerprints) => fingerprints)) finally empty()
  }
}
