package ponygirls.auth.clickhouse

import cats.effect.unsafe.implicits.global
import java.time.Clock
import java.util.concurrent.LinkedBlockingQueue
import ponygirls.auth.{AccountOrigin, AccountUser, DeclaredDirectory, Derived, DerivedBefore, Password}
import ponygirls.clickhouse.{ClickHouseEngine, Engines, OwnedServer, TestDatabase, UnitLimits, WriteView}
import scala.concurrent.{Await, ExecutionContext}
import scala.concurrent.duration.Duration
import scala.util.{Failure, Success, Try}

/** The stores of these suites: for each case a database of its own on the ClickHouse server the runner owns (the
  * engine's fixture, `OwnedServer`), removed afterwards, and engines over it with production's bounds. Without the
  * fixture's environment a case fails: nothing here starts a server. */
object TestStores {
  def database[A](body: TestDatabase => A): A = {
    val db = new TestDatabase(OwnedServer.required)
    try body(db) finally db.close()
  }
  /** An engine over `db`, with its tables, closed after `body`. Two of them are two writers, as two processes are. */
  def engine[A](db: TestDatabase, units: UnitLimits)(body: ClickHouseEngine => A): A = {
    val (engine, release) = Engines.engine(db, units).allocated.unsafeRunSync()
    try body(engine) finally release.unsafeRunSync()
  }
  def engine[A](body: (TestDatabase, ClickHouseEngine) => A): A = database(db => engine(db, Engines.Units)(body(db, _)))
  /** The account storage over `engine` without identities of a service's own, its layout recorded. */
  def storage(engine: ClickHouseEngine, clock: Clock): ClickHouseAccountStorage = {
    val storage = new ClickHouseAccountStorage(engine, clock, (_, fingerprints) => fingerprints)
    storage.initialize.unsafeRunSync()
    storage
  }
  def storage[A](clock: Clock)(body: ClickHouseAccountStorage => A): A = engine((_, engine) => body(storage(engine, clock)))

  /** One unit of work of `engine` that may write, its work run on the calling thread. The engine runs a unit's work on
    * a thread of its own; the row-level contracts of `shared/service-auth` run a transaction's work on the test's
    * thread, and assert inside it (munit's `assert` holds the suite's monitor while it evaluates its condition, so an
    * assertion inside a transaction that another thread ran for it would wait for ever). Here the engine's thread hands
    * the unit's view to the caller and waits for what the work returned or threw: one thread at a time uses the view.
    * It ends as `engine.write` ends: with the work's result once the unit is committed, with what the work threw, or
    * with the store's failure. */
  def inline[A](engine: ClickHouseEngine)(work: WriteView => A): A = {
    val handed = new LinkedBlockingQueue[Either[Throwable, WriteView]]
    val worked = new LinkedBlockingQueue[Try[A]]
    val unit = engine.write { view =>
      handed.put(Right(view))
      worked.take().get
    }.unsafeToFuture()
    // A unit that failed before its work began hands over no view.
    unit.failed.foreach(failure => handed.put(Left(failure)))(using ExecutionContext.parasitic)
    handed.take() match {
      case Left(failure) => throw failure
      case Right(view) =>
        // Whatever the work throws goes back to the engine's thread, which must not wait for ever.
        worked.put(try Success(work(view)) catch { case failure: Throwable => Failure(failure) })
        Await.result(unit, Duration.Inf)
    }
  }
}

/** The declared directory of the adapter's own suites: synthetic names and one synthetic password. */
object Synthetic {
  val Secret = "synthetic-clickhouse-password-not-a-secret"
  /** A declared sign-in is verified with PBKDF2 at its full cost, whatever the store: derived once for the suites. */
  lazy val Hash: String = Password.hash(Secret.toCharArray)
  /** The check of `Secret` against `Hash`, which the declared sign-in of one of these users asks for: made once for the
    * suites, and never in a unit of work (owner decision Q266: nothing is derived while a unit is open). A suite that
    * signs one of them in forces it before its first case (`beforeAll`), and `Hash` with it: either of them forced
    * first inside a unit would be derived there. The sign-in finds the result by its material, or ends
    * `DerivationRequired`. */
  lazy val verified: Derived = DerivedBefore.signIn(Secret, Hash)
  def user(id: String): AccountUser = AccountUser(id, "human", id, Some(id), Some(Hash), true, AccountOrigin.Declarative)
  lazy val users: Vector[AccountUser] = Vector(user("alice"), user("bob"))
  lazy val declared: DeclaredDirectory = DeclaredDirectory(users, Set.empty)

  /** The account rows of the log's last state, read straight from the table: kind, key and body, in that order. */
  def state(db: TestDatabase): Vector[(String, String, String)] = db.rows(
    "SELECT kind, key, argMax(body, seq) AS body, argMax(deleted, seq) AS gone FROM control WHERE startsWith(kind, 'account.') " +
      "GROUP BY kind, key HAVING gone = 0 ORDER BY kind, key").map(row => (row.text("kind"), row.text("key"), row.text("body")))
  /** The slot of the newest header: units that committed nothing took none. */
  def head(db: TestDatabase): Long = db.rows("SELECT ifNull(max(seq), 0) AS head FROM control WHERE kind = 'commit'").head.whole("head")
}
