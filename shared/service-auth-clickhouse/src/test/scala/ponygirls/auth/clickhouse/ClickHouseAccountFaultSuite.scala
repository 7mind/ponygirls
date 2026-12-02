package ponygirls.auth.clickhouse

import cats.effect.unsafe.implicits.global
import java.time.{Clock, Instant, ZoneOffset}
import java.util.concurrent.CountDownLatch
import ponygirls.auth.{AccountRepository, AccountScopes, IndexingChoice, IndexingPolicy, IndexingPreference, IndexingService, Secrets, StoredToken}
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseFailure, Engines, Fault, FaultProxy, Held, TestDatabase, UnitLimits, WireCall}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*

/** ClickHouse only: the account storage when the store fails under it. A proxy between the engine and the owned server
  * (the engine's `FaultProxy`) loses an answer, holds a request back or answers in the server's place, and the
  * fixture's control command kills the server and starts it again on the same data: each case says which statement
  * meets which fault. What the engine does then is the engine's and has its own suite; these cases hold what follows
  * for accounts: an unknown outcome is told as one, a sign-in is whole or absent, and "no such row" is believed only
  * from the server. */
final class ClickHouseAccountFaultSuite extends munit.FunSuite {
  import Synthetic.{declared, head, state, users, verified}

  private val clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC)
  /** The check of the synthetic password, and the hash it is made against, before the first unit of work of a case:
    * nothing is derived while a unit is open (owner decision Q266). A sign-in of these cases is one unit, the one that
    * decides, so that the fault a case arms meets that unit. */
  override def beforeAll(): Unit = {
    super.beforeAll()
    verified
    ()
  }
  private val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  /** An engine whose statements travel through a proxy before the owned server. */
  private def proxied[A](units: UnitLimits)(body: (TestDatabase, ClickHouseEngine, FaultProxy) => A): A = TestStores.database { db =>
    val proxy = new FaultProxy(db.server.uri)
    try {
      val config = Engines.config(db, units)
      val (engine, release) = ClickHouseEngine.resource(config.copy(endpoint = config.endpoint.copy(uri = proxy.uri))).evalTap(_.createTables(Nil)).allocated.unsafeRunSync()
      try body(db, engine, proxy) finally release.unsafeRunSync()
    } finally proxy.close()
  }
  private def now(db: TestDatabase): Long = db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS now").head.whole("now")
  /** Real time against the server's clock, which the engine's bound is measured on. */
  private def passed(db: TestDatabase, instant: Long): Unit = while (now(db) <= instant) Thread.sleep(20)
  private def sessionRows(db: TestDatabase): (Int, Int, Int) = {
    val rows = state(db)
    (rows.count(_._1 == AccountKinds.Session), rows.count(_._1 == AccountKinds.SessionId), rows.count(_._1 == AccountKinds.SessionOwner))
  }
  private def disable(storage: ClickHouseAccountStorage) =
    storage.transaction(_.indexing(IndexingService.Haystack, policy).setOverride("alice", IndexingChoice.Disable))
  private val Disabled = IndexingPreference(IndexingChoice.Inherit, IndexingChoice.Disable, 1)

  // Real time: the unit's duration, given short through the engine's configuration (and the table's bound with it).
  test("a change whose commit landed while its answer was lost, the server down beyond the unit's deadline: the caller is told outcome-unknown, not that nothing was changed; made again it changes nothing a second time") {
    proxied(Engines.Units.copy(duration = 2.seconds)) { (db, engine, proxy) =>
      val storage = TestStores.storage(engine, clock)
      val killed = new CountDownLatch(1)
      proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { db.server.kill(); killed.countDown() }))
      val pending = disable(storage).attempt.start.unsafeRunSync()
      Engines.await(killed)
      val unknown = pending.joinWithNever.unsafeRunSync()
      assertEquals(unknown.left.map(failure => (StorageFailure.classOf(failure), storage.afterCommit(failure))), Left((Some(StorageFailureClass.OutcomeUnknown), false)))
      db.server.start()
      // The change had landed. Made again, it finds itself made: the epoch advanced once, and no slot is taken.
      assertEquals(disable(storage).unsafeRunSync(), Disabled)
      assertEquals((head(db), engine.read(ClickHouseAccounts.preference(_, IndexingService.Haystack, "alice")).unsafeRunSync()), (2L, Disabled))
      assertEquals(proxy.unused, 0)
    }
  }

  // Real time against the server's clock: the table's `not_stale` bound, given short through the engine's configuration.
  test("a change whose commit never reached the server before the unit's deadline: the caller is told outcome-unknown, not that the change was made; made again it is made once") {
    proxied(Engines.Units.copy(duration = 2.seconds)) { (db, engine, proxy) =>
      val storage = TestStores.storage(engine, clock)
      val (parked, gate) = (new CountDownLatch(2), new CountDownLatch(1))
      // The first attempt is lost. The second waits in the proxy and is given up at the unit's deadline; the third waits
      // there too, until the server's clock has passed the table's bound: then the slot is closed against the unit.
      proxy.arm(FaultProxy.commit, Fault.DropRequest)
      (1 to 2).foreach(_ => proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate)))
      val unknown = disable(storage).attempt.unsafeRunSync()
      assertEquals(unknown.left.map(StorageFailure.classOf), Left(Some(StorageFailureClass.OutcomeUnknown)))
      val told = now(db)
      Engines.await(parked)
      passed(db, told + 2000)
      gate.countDown()
      assertEquals(disable(storage).unsafeRunSync(), Disabled)
      assertEquals(engine.read(ClickHouseAccounts.preference(_, IndexingService.Haystack, "alice")).unsafeRunSync(), Disabled)
      assertEquals((db.rows("SELECT seq, void FROM control WHERE kind = 'commit' ORDER BY seq").map(row => (row.whole("seq"), row.whole("void"))), proxy.unused),
        (Vector((1L, 0L), (2L, 1L), (3L, 0L)), 0), "the layout, the void header that closed the lost unit's slot, the change")
    }
  }

  test("the server is killed after a sign-in's block was added and before its answer: after the restart the sign-in is committed and its session is whole") {
    proxied(Engines.Units) { (db, engine, proxy) =>
      val storage = TestStores.storage(engine, clock)
      storage.transaction(_.installDeclared(declared, users)).unsafeRunSync()
      val killed = new CountDownLatch(1)
      proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { db.server.kill(); killed.countDown() }))
      val pending = storage.transaction(_.loginReplacing(users, "alice", Synthetic.Secret, verified, None).session).attempt.start.unsafeRunSync()
      Engines.await(killed)
      db.server.start()
      val session = pending.joinWithNever.unsafeRunSync().fold(failure => fail(s"the sign-in that landed was reported $failure"), identity)
      assertEquals((sessionRows(db), storage.read(_.browser(users, session.secret)).unsafeRunSync()), ((1, 1, 1), Some(session.credential)))
      assertEquals(db.rows("SELECT uniqExact(_block_number) AS blocks FROM control WHERE kind LIKE 'account.session%'").head.whole("blocks"), 1L)
      storage.transaction(_.logout(users, session.secret)).unsafeRunSync()
      assertEquals(sessionRows(db), (0, 0, 0))
    }
  }

  test("the server is killed before a sign-in's block is whole there: the sign-in fails as a store that is unavailable, no row of a session exists after the restart, and the next sign-in is whole") {
    proxied(Engines.Units) { (db, engine, proxy) =>
      val storage = TestStores.storage(engine, clock)
      storage.transaction(_.installDeclared(declared, users)).unsafeRunSync()
      val held = new Held
      val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
      // The first attempt reaches the server without its last bytes; the repeat waits in the proxy until the server is dead.
      proxy.arm(FaultProxy.commit, Fault.Hold(held))
      proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate))
      val pending = storage.transaction(_.loginReplacing(users, "alice", Synthetic.Secret, verified, None).session).attempt.start.unsafeRunSync()
      Engines.await(held.arrived)
      Engines.await(parked)
      db.server.kill()
      gate.countDown()
      held.abandon()
      db.server.start()
      val absent = pending.joinWithNever.unsafeRunSync()
      // No class of the common vocabulary: the port has none for a store that may take the unit later. Never a conflict.
      assertEquals(absent.left.map { case failure: ClickHouseFailure => (failure.code, StorageFailure.classOf(failure)); case other => (other.toString, None) },
        Left(("store-unavailable", None)))
      assertEquals(sessionRows(db), (0, 0, 0))
      val session = storage.transaction(_.loginReplacing(users, "alice", Synthetic.Secret, verified, None).session).unsafeRunSync()
      assertEquals((sessionRows(db), storage.read(_.browser(users, session.secret)).unsafeRunSync()), ((1, 1, 1), Some(session.credential)))
    }
  }

  test("an empty answer that is not the server's is not \"no such row\": a lookup of a session fails instead of finding none, and a second token under a stored digest is not let through") {
    proxied(Engines.Units) { (db, engine, proxy) =>
      val storage = TestStores.storage(engine, clock)
      storage.transaction(_.installDeclared(declared, users)).unsafeRunSync()
      val session = storage.transaction(_.loginReplacing(users, "alice", Synthetic.Secret, verified, None).session).unsafeRunSync()
      val issued = storage.transaction(_.issue(users, session.credential, "Synthetic client")).unsafeRunSync()
      def reads(key: String)(call: WireCall): Boolean = FaultProxy.pointRead(call) && call.parameter("param_key").contains(key)
      def unavailable(outcome: Either[Throwable, Any]): Unit =
        assertEquals(outcome.left.map { case failure: ClickHouseFailure => failure.code; case other => other.toString }, Left("store-unavailable"))
      val before = (head(db), state(db))
      // Something between the engine and the server answers the read of the session by itself: 200 and nothing.
      proxy.arm(reads(session.credential.digest), Fault.Invent(""))
      unavailable(storage.read(_.browser(users, session.secret)).attempt.unsafeRunSync())
      assertEquals(storage.read(_.browser(users, session.secret)).unsafeRunSync(), Some(session.credential))
      // The same to the read that keeps a token unique by its digest.
      val digest = Secrets.digest(issued.secret)
      val second = StoredToken("issued-second", "bob", digest, "A second token under the digest", clock.instant(), false, AccountScopes.Api, false)
      def insert(): Either[Throwable, Unit] = engine.write { view =>
        val rows = new UnitRows(view, Some(view))
        val repository: AccountRepository = new AccountRows(rows)
        repository.insertToken(second)
        rows.verify()
      }.attempt.unsafeRunSync()
      proxy.arm(reads(digest), Fault.Invent(""))
      unavailable(insert())
      assertEquals((head(db), state(db), proxy.unused), (before._1, before._2, 0))
      // Answered by the server, the same insert is refused as a second token under a stored digest.
      assert(insert().left.exists(_.getMessage.contains("a token with this id or digest is stored")))
      assertEquals(storage.read(_.bearer(users, issued.secret)).unsafeRunSync().map(_.userId), Some("alice"))
    }
  }

  test("a store that is not there fails a unit as store-unavailable, without a class and never as a conflict; after the restart the first unit that writes fails so once more, and the next is whole") {
    TestStores.engine { (db, engine) =>
      val storage = TestStores.storage(engine, clock)
      storage.transaction(_.installDeclared(declared, users)).unsafeRunSync()
      def unavailable(outcome: Either[Throwable, Any]): Unit =
        assertEquals(outcome.left.map { case failure: ClickHouseFailure => (failure.code, StorageFailure.classOf(failure)); case other => (other.toString, None) },
          Left(("store-unavailable", None)))
      def signIn() = storage.transaction(_.loginReplacing(users, "alice", Synthetic.Secret, verified, None).session).attempt.unsafeRunSync()
      db.server.kill()
      val down = try Vector(storage.read(_.tokens("alice")).attempt.unsafeRunSync(), signIn()) finally db.server.start()
      down.foreach(unavailable)
      // A unit that only reads needs nothing of the server's memory.
      assertEquals(storage.read(_.tokens("alice")).unsafeRunSync(), Vector.empty)
      // The engine's writer was registered with the server that died: the new one refuses its block, and nothing of the
      // unit exists (the engine's step 5). The writer registers again with the next unit.
      unavailable(signIn())
      assertEquals(sessionRows(db), (0, 0, 0))
      val session = signIn().fold(failure => fail(s"the second sign-in after the restart: $failure"), identity)
      assertEquals((sessionRows(db), storage.read(_.browser(users, session.secret)).unsafeRunSync()), ((1, 1, 1), Some(session.credential)))
    }
  }
}
