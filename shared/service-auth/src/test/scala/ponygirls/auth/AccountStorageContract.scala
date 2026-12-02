package ponygirls.auth

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.Files
import java.sql.{Connection, DriverManager}
import java.time.Clock
import ponygirls.auth.boundary.{ConfiguredTokens, DigestReader}
import ponygirls.auth.http4s.PlaneSnapshot
import scala.concurrent.duration.*
import scala.util.Using

/** What [[AccountStorage]] guarantees of its units of work whatever keeps the rows: stated once and run on the in-memory
  * storage and on the shared PostgreSQL tables. */
abstract class AccountStorageContract extends munit.FunSuite {
  /** A storage over empty stores, whose units of work run side by side where the store lets them. */
  protected def withStorage(body: AccountStorage => Unit): Unit
  /** A storage over empty stores under the rules a service states, and the installation of a declared directory as
    * the store installs it with a rule of the service's own (one that admits everything here): the storage's `checked`
    * installation, or `installDeclared` in a transaction where the storage has no such entry (in memory). */
  protected def withRules(rules: AccountRules)(body: (AccountStorage, (DeclaredDirectory, Vector[AccountUser]) => Unit) => Unit): Unit

  private val keys = Files.createTempDirectory("account-storage-rules-")
  override def afterAll(): Unit = {
    Using.resource(Files.walk(keys))(_.sorted(java.util.Comparator.reverseOrder()).forEach(Files.delete(_)))
    super.afterAll()
  }
  private def refused(code: String)(unit: IO[Any]): Unit = assertEquals(intercept[AccountFailure](unit.unsafeRunSync()).code, code)
  /** The rules of a service that differ from the standard ones in every value. */
  private val serviceRules = AccountRules(scopes = _.forall(Set("read", "raw")), tokenIds = TokenIds.Uuid, ownerTokens = OwnerTokens.Gated, revokedKept = 1,
    issuedNames = IssuedNames.AnyText, bearerForm = BearerForm.Also(_.startsWith("configured.")))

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

  test("a storage built without rules runs under the standard ones in every unit: a token carries api and an id of the standard form, and a list of scopes that is not api is invalid and writes nothing; a view of the port that states no rule admits api alone") {
    withStorage { storage =>
      val session = storage.transaction { store =>
        store.installDeclared(declared, users)
        store.loginReplacing(users, "alice", SyntheticPassword, verified, None).session
      }.unsafeRunSync()
      Vector(Vector("read"), Vector("api", "read"), Vector.empty).foreach(list => refused("invalid")(storage.transaction(_.issue(users, session.credential, "Refused", list))))
      refused("invalid")(storage.transaction(_.issue(users, session.credential, "tab\there")))
      assertEquals(storage.read(_.tokens("alice")).unsafeRunSync(), Vector.empty)
      val issued = storage.transaction(store => Vector(store.issue(users, session.credential, "Plain"), store.issue(users, session.credential, "Stated", AccountScopes.Api))).unsafeRunSync()
      assert(issued.forall(_.token.id.matches("issued-[0-9a-f-]{36}")), issued.map(_.token.id))
      assertEquals(storage.read(_.tokens("alice")).unsafeRunSync().map(token => (token.scopes, token.source)), Vector.fill(2)((Vector("api"), "issued")))
      // The port's own default, for a view that wraps a store and states nothing: api goes to the three-argument call.
      val wrapped = storage.transaction { store =>
        val view = new AccountStore {
          export store.{issue as _, *}
          def issue(users: Vector[AccountUser], session: AccountCredential, name: String): AccountIssued = store.issue(users, session, name)
        }
        (view.issue(users, session.credential, "Through a view", AccountScopes.Api).token.scopes, scala.util.Try(view.issue(users, session.credential, "Refused", Vector("read"))).failed.toOption)
      }.unsafeRunSync()
      assertEquals(wrapped, (Vector("api"), Some(AccountFailure("invalid"))))
    }
  }

  test("a storage built under a service's rules applies them in every unit and in its installation: the scopes it admits in their order, its form of ids and of names, the tokens of an owner that is not eligible kept and gated, the revoked tokens it keeps") {
    withRules(serviceRules) { (storage, install) =>
      install(declared, users)
      def signIn(): AccountSession = storage.transaction(_.loginReplacing(users, "alice", SyntheticPassword, verified, None)).unsafeRunSync().session
      val session = signIn()
      val issued = storage.transaction(_.issue(users, session.credential, "tab\there", Vector("raw", "read"))).unsafeRunSync()
      assertEquals(java.util.UUID.fromString(issued.token.id).toString, issued.token.id)
      assertEquals(storage.read(_.tokens("alice")).unsafeRunSync(), Vector(issued.token))
      assertEquals((issued.token.name, issued.token.scopes, issued.token.source, issued.token.revoked), ("tab\there", Vector("raw", "read"), "issued", false))
      // The rule refuses api, which the call without a list asks for, and a scope it does not know.
      refused("invalid")(storage.transaction(_.issue(users, session.credential, "Refused")))
      refused("invalid")(storage.transaction(_.issue(users, session.credential, "Refused", Vector("read", "admin"))))
      val bearer = storage.read(_.bearer(users, issued.secret)).unsafeRunSync().getOrElse(fail("the token does not authenticate"))
      // Gated: the installation that removes the owner leaves the token; it is refused, and authenticates again.
      install(DeclaredDirectory(Vector.empty, Set.empty), Vector.empty)
      assertEquals(storage.read(store => (store.bearer(Vector.empty, issued.secret), store.tokens("alice").map(_.revoked))).unsafeRunSync(), (None, Vector(false)))
      install(declared, users)
      assertEquals(storage.read(store => (store.bearer(users, issued.secret), store.browser(users, session.secret))).unsafeRunSync(), (Some(bearer), None))
      // One revoked token is kept.
      val again = signIn()
      val more = storage.transaction(store => Vector("first", "second").map(name => store.issue(users, again.credential, name, Vector("read")))).unsafeRunSync()
      more.foreach(token => storage.transaction(_.revoke(users, again.credential, token.token.id)).unsafeRunSync())
      assertEquals(storage.read(_.tokens("alice")).unsafeRunSync().filter(_.revoked).map(_.name), Vector("second"))
      // The service's form of a bearer's secret: a value of it is looked up, and finds no row here.
      assertEquals(storage.read(_.bearer(users, "configured.synthetic-value-of-no-row")).unsafeRunSync(), None)
    }
  }

  test("an administrator disables an imperative account and enables it again, through the storage's own sessions for the core: under the standard rules its issued token is revoked for good, under Gated it is kept, refused while the account is disabled and authenticates again") {
    import AccountTransferSupport.{MovableClock, Ports, Start}
    val administered = DeclaredDirectory(users, Set("alice"))
    val SecondFactor = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    /** Whether the token is revoked while the account is disabled, and whom its secret authenticates then and once
      * the account is enabled again. */
    def scenario(storage: AccountStorage, install: (DeclaredDirectory, Vector[AccountUser]) => Unit): (Vector[Boolean], Option[String], Option[String]) = {
      val settings = AccountTransferSupport.unwritten(AccountTransferSupport.vault(keys)).settings
      val clock = new MovableClock(Start)
      def core[A](work: ImperativeAccounts => AccountOutcome[A]): A = {
        clock.advance(1)
        Ports.imperative(storage, settings, administered, clock)(work) match {
          case AccountOutcome.Completed(value) => value
          case AccountOutcome.Rejected(reason, _) => fail(s"the core refused: $reason")
        }
      }
      def bearer(secret: String): Option[String] = storage.read(store => store.bearer(store.directory(Some(settings), administered), secret)).unsafeRunSync().map(_.userId)
      install(administered, users)
      val admin = Ports.signIn(storage, users, "alice", SyntheticPassword)
      val member = core(_.signup("ivan", "ivan@example.test", NewCredentials(SyntheticPassword, SecondFactor, Ports.code(SecondFactor, clock.now), requireTotp = false), None)) match {
        case SignupResult.Active(signedIn) => signedIn.session
        case SignupResult.Pending => fail("the account was not activated")
      }
      val issued = storage.transaction(store => store.issue(store.directory(Some(settings), administered), member.credential, "Ivan's client")).unsafeRunSync()
      assertEquals(bearer(issued.secret), Some("ivan"))
      core(_.setEnabled(admin.credential, "ivan", false))
      val disabled = (storage.read(_.tokens("ivan")).unsafeRunSync().map(_.revoked), bearer(issued.secret))
      core(_.setEnabled(admin.credential, "ivan", true))
      (disabled._1, disabled._2, bearer(issued.secret))
    }
    withStorage(storage => assertEquals(scenario(storage, (directory, declaredUsers) => storage.transaction(_.installDeclared(directory, declaredUsers)).unsafeRunSync()),
      (Vector(true), None, None)))
    withRules(AccountRules.standard.copy(ownerTokens = OwnerTokens.Gated))((storage, install) => assertEquals(scenario(storage, install), (Vector(false), None, Some("ivan"))))
  }
}

final class MemoryAccountStorageSuite extends AccountStorageContract {
  protected def withStorage(body: AccountStorage => Unit): Unit = body(new MemoryAccountStorage(Clock.systemUTC()))
  protected def withRules(rules: AccountRules)(body: (AccountStorage, (DeclaredDirectory, Vector[AccountUser]) => Unit) => Unit): Unit = {
    val storage = new MemoryAccountStorage(Clock.systemUTC(), fingerprints => fingerprints, rules)
    body(storage, (declared, users) => storage.transaction(_.installDeclared(declared, users)).unsafeRunSync())
  }
}
/** The installation of a declared directory by a storage's `checked` entry, with a rule that admits everything. */
object CheckedInstallation {
  def apply(installation: DeclaredInstallation[PlaneSnapshot]): (DeclaredDirectory, Vector[AccountUser]) => Unit = (declared, users) => installation match {
    case DeclaredInstallation.Own(install) => install(PlaneSnapshot(users, declared, None, ConfiguredTokens.perCheck(Vector.empty, DigestReader.Bounded))).unsafeRunSync()
    case DeclaredInstallation.Reconciled => throw new AssertionError("no installation of the storage's own")
  }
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
  protected def withRules(rules: AccountRules)(body: (AccountStorage, (DeclaredDirectory, Vector[AccountUser]) => Unit) => Unit): Unit = {
    committed { c => AccountSql.initialize(c); ImperativeAccountSql.initialize(c); IndexingPreferenceSql.initialize(c) }
    empty()
    val transactions = new ConnectionTransactions {
      def afterCommit(failure: Throwable): Boolean = false
      def transaction[A](work: Connection => A): IO[A] = IO.blocking(committed(work))
    }
    val storage = new SharedAccountStorage(transactions, (_, fingerprints) => fingerprints, rules)
    try body(storage, CheckedInstallation(storage.checked[PlaneSnapshot]((_, _) => ()))) finally empty()
  }
}
