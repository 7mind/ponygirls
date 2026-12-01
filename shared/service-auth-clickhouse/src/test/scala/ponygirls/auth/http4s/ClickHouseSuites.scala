package ponygirls.auth.http4s

import cats.effect.unsafe.IORuntime
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import ponygirls.auth.{AccountFailure, AccountLifecycle, AccountStorage, BearerSecretPasswords, DeclarativeAccountService, DeclaredDirectory, DeclaredInstallation,
  DeclaredSignIn, ImperativeRuntime, ImperativeSettings, IndexingPolicy, IndexingService, PasswordHasher, Secrets}
import ponygirls.auth.boundary.{DeclaredIdRules, DeclaredTokenConfig, DeclaredUserConfig, DeclaredUsers, DigestRead, DigestReader, OriginPolicy, Presented}
import ponygirls.auth.clickhouse.{AccountKinds, ClickHouseAccounts, Synthetic, TestStores}
import ponygirls.clickhouse.{Columns, KeyRange, ReadView, Row, WriteView}
import scala.jdk.CollectionConverters.*

/** The account service and the account plane on ClickHouse: `ClickHouseAccountStorage` on an engine of its own for each
  * case, every unit of work committed, on the suites' fixed clock. The writes of imperative user rows are the row
  * versions of their kind in `control`, read straight from the table: one for each row a unit that committed put or
  * deleted (a unit that ended without committing left none). */
final class ClickHouseAccountPlaneSuite extends AccountPlaneContract {
  protected def withStorage(body: (AccountStorage, () => Long) => Unit): Unit = TestStores.engine { (db, engine) =>
    body(TestStores.storage(engine, FrozenTime.clock),
      () => db.rows(s"SELECT count() AS versions FROM control WHERE kind = '${AccountKinds.ImperativeUser}'").head.whole("versions"))
  }
}

/** A service's own routes on ClickHouse. The consumer keeps its declared-id records as rows of a kind of its own in the
  * same table and changes them through the installing unit's view (`ClickHouseAccountStorage.checked`), so that its
  * rule, its records and the reconciliation are one unit of work: the composition a service's storage makes. */
final class ClickHouseServiceCallersSuite extends ServiceCallersContract {
  private given IORuntime = FrozenTime.runtime
  private val Records = "consumer.declared-id"
  private val Removed = "removed"
  private val Declared = "declared"
  private def records(view: ReadView): Map[String, Boolean] =
    view.range(KeyRange(Records, "", None, 1000, reverse = false)).map(row => row.key -> (row.body == Removed)).toMap
  private def store(view: WriteView, next: Map[String, Boolean]): Unit = {
    records(view).keySet.diff(next.keySet).foreach(view.delete(Records, _))
    next.foreach((id, removed) => view.put(Row(Records, id, if (removed) Removed else Declared, Columns.empty)))
  }
  protected def withBackend(body: Backend => Unit): Unit = TestStores.engine { (_, engine) =>
    val accounts = TestStores.storage(engine, FrozenTime.clock)
    body(new Backend {
      val storage: AccountStorage = accounts
      val installation: DeclaredInstallation[ChatSnapshot] = accounts.checked[ChatSnapshot]((view, s) => store(view, DeclaredIdBinding.next(records(view), s)))
      def recorded(): Map[String, Boolean] = engine.read(records).unsafeRunSync()
      def administrator(settings: Option[ImperativeSettings], declared: DeclaredDirectory, userId: String): Boolean =
        engine.read(view => ClickHouseAccounts.reading(view, FrozenTime.clock)(_.administrator(settings, declared, userId))).unsafeRunSync()
    })
  }
}

/** ClickHouse's counterpart of the first case of `PostgresDeclaredRefusalSuite`: with bearer secrets refused as
  * passwords, a wrong or refused declared sign-in does no session work. There the database shows it (a trigger counts
  * the writes to the session table, a second connection holds the owner's lock); here the log does: a unit that wrote
  * nothing takes no slot. That suite's second case has no counterpart: an imperative sign-in with a wrong password
  * counts a failure, so its unit writes, and this store has no owner's lock to observe. */
final class ClickHouseDeclaredRefusalSuite extends munit.FunSuite {
  private given IORuntime = FrozenTime.runtime
  private val Password = "synthetic-refusal-password-not-a-secret"
  private val Token = Secrets.generate()
  private val directory = Files.createTempDirectory("clickhouse-declared-refusal-")
  private def file(name: String, value: String): String = Files.writeString(directory.resolve(name), value, StandardCharsets.UTF_8).toString
  override def afterAll(): Unit = {
    val paths = Files.walk(directory)
    try paths.iterator.asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.deleteIfExists(_)) finally paths.close()
  }

  test("a refused bearer secret and a wrong password both fail without a slot of the log, with the same failure; the earlier session stays, and a sign-in that replaces it is one block") {
    TestStores.engine { (db, engine) =>
      val storage = TestStores.storage(engine, FrozenTime.clock)
      val hash = file("password", ponygirls.auth.Password.hash(Password.toCharArray))
      // Dora's password is Alice's configured token.
      val declared = DeclaredUsers.load(Vector(
        DeclaredUserConfig("alice", "human", "Alice", Vector(DeclaredTokenConfig("laptop", file("alice.sha", Secrets.digest(Token)))), Some("alice"), Some(hash),
          true, true),
        DeclaredUserConfig("bob", "human", "Bob", Vector.empty, Some("bob"), Some(hash), true, false),
        DeclaredUserConfig("dora", "human", "Dora", Vector.empty, Some("dora"), Some(file("dora", ponygirls.auth.Password.hash(Token.toCharArray))), true, false)),
        DeclaredIdRules.Blabber, DigestRead.Snapshot, DigestReader.Bounded).fold(r => fail(s"refused: $r"), identity)
      val policy = OriginPolicy.load(Vector("chat.test"), Vector("https://chat.test:8448"), Vector.empty, cookieSecure = true).fold(r => fail(s"refused: $r"), identity)
      val snapshot = ChatSnapshot(declared.users, declared.directory, None, declared.tokens, policy, Set.empty)
      val (runtime, release) = ImperativeRuntime.resource(FrozenTime.clock, PasswordHasher.Pbkdf2).allocated.unsafeRunSync()
      try {
        val service = new DeclarativeAccountService[ChatSnapshot](storage, () => snapshot, runtime, IndexingService.Blabber, IndexingPolicy.defaults,
          BearerSecretPasswords.Refused, DeclaredInstallation.Reconciled, AccountLifecycle.Unobserved)
        service.install(snapshot).unsafeRunSync()
        val previous = DeclaredSignIn(service, "bob", Password, None).unsafeRunSync().session.secret
        val before = (Synthetic.head(db), Synthetic.state(db))
        val refused = intercept[AccountFailure](DeclaredSignIn(service, "dora", Token, Some(previous)).unsafeRunSync())
        val wrong = intercept[AccountFailure](DeclaredSignIn(service, "dora", "synthetic-wrong-password", Some(previous)).unsafeRunSync())
        assert((refused, wrong) == (AccountFailure("unauthorized"), AccountFailure("unauthorized")), "the two refusals differ")
        assertEquals((Synthetic.head(db), Synthetic.state(db)), before, "a refused sign-in took a slot of the log")
        assertEquals(service.resolve(_ => Presented(previous, true, true)).unsafeRunSync().authority.userId, "bob")
        // The log counts: a sign-in that replaces a session is one slot, whose one block holds the three rows of the
        // new session and the three of the replaced one, gone.
        DeclaredSignIn(service, "bob", Password, Some(previous)).unsafeRunSync()
        assertEquals(Synthetic.head(db), before._1 + 1)
        assertEquals(db.rows(s"SELECT countIf(deleted = 0) AS written, countIf(deleted = 1) AS removed, uniqExact(_block_number) AS blocks FROM control WHERE seq = ${before._1 + 1} AND kind != 'commit'")
          .map(row => (row.whole("written"), row.whole("removed"), row.whole("blocks"))), Vector((3L, 3L, 1L)))
      } finally release.unsafeRunSync()
    }
  }
}
