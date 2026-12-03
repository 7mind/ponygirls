package ponygirls.auth.clickhouse

import cats.effect.unsafe.implicits.global
import java.time.Clock
import ponygirls.auth.{AccountContract, AccountEffects, AccountRepository, AccountRules, AccountSessions, AccountStorage, AccountStorageContract, AccountStore, AccountUser,
  Accounts, CheckedInstallation, DeclaredDirectory, DeclaredInstallation, Derived, IdentityHistory, ImperativeAccountContract, ImperativeAccounts, ImperativeSettings, LibraryParts, ImperativeBackend, ImperativeUserRepository, IndexingPolicy, IndexingPreferences, IndexingPreferencesContract, IndexingService, StoredSession,
  StoredToken, StoredUser}
import ponygirls.auth.http4s.PlaneSnapshot
import scala.util.{Failure, Success, Try}

/** The account contract on ClickHouse: [[AccountRows]] under `Accounts`. A case runs in one unit of work of the engine,
  * as the PostgreSQL leg runs it in one transaction, on the test's thread ([[TestStores.inline]]), so the logic reads
  * its own writes through the unit. Where the
  * PostgreSQL leg rolls back, this one lets the unit end as the store ends it, and holds two things of that end which
  * the contract cannot: a unit in which the store refused a call commits nothing; any other unit commits, and a unit
  * that only reads then finds exactly the rows the case's unit read at its end, by every way of reading them. */
final class ClickHouseAccountSuite extends AccountContract {
  /** Every row as each read of the store gives it: the three tables, and each owner's sessions and tokens. */
  private final case class Held(users: Vector[StoredUser], sessions: Vector[StoredSession], tokens: Vector[StoredToken],
    owned: Vector[(String, Vector[StoredSession], Vector[StoredToken])], byKey: Vector[(Option[StoredSession], Option[StoredToken], Option[StoredToken])])
  private def held(repository: AccountRepository): Held = {
    val (sessions, tokens) = (repository.sessions.sortBy(_.digest), repository.allTokens.sortBy(_.digest))
    val owners = (sessions.map(_.owner) ++ tokens.map(_.owner)).distinct.sorted
    Held(repository.allUsers.sortBy(_.id), sessions, tokens,
      owners.map(owner => (owner, repository.ownerSessions(owner).sortBy(_.digest), repository.tokens(owner))),
      sessions.map(row => (repository.session(row.digest), None, None)) ++ tokens.map(row => (None, repository.tokenByDigest(row.digest), repository.token(row.id))))
  }
  private final class Refused(cause: Throwable) extends RuntimeException(cause)

  protected def withRepository(body: AccountRepository => Unit): Unit = TestStores.engine { (_, engine) =>
    val ended = Try(TestStores.inline(engine) { view =>
      val rows = new UnitRows(view, Some(view))
      val repository = new AccountRows(rows)
      new Accounts(repository).reconcile(users)
      body(repository)
      // A call of the store that failed ends the unit, whatever the case made of the failure.
      try rows.verify() catch { case failure: Throwable => throw new Refused(failure) }
      held(repository)
    })
    val after = engine.read(view => (view.head, held(new AccountRows(new UnitRows(view, None))))).unsafeRunSync()
    ended match {
      case Success(seen) => assertEquals(after, (1L, seen), "a later unit does not read what the case's unit read of its own writes")
      case Failure(_: Refused) => assertEquals(after, (0L, Held(Vector.empty, Vector.empty, Vector.empty, Vector.empty, Vector.empty)), "a refused unit committed")
      case Failure(failure) => throw failure
    }
  }
}

/** The imperative-account contract on ClickHouse: [[ImperativeRows]] and [[AccountRows]] under the imperative core and
  * `Accounts`, every contract transaction one unit of work of the engine, committed when its work returns. */
final class ClickHouseImperativeAccountSuite extends ImperativeAccountContract {
  protected def withBackend(body: ImperativeBackend => Unit): Unit = TestStores.engine { (_, engine) =>
    body(new ImperativeBackend {
      def transaction[A](work: (ImperativeUserRepository, AccountRepository) => A): A = TestStores.inline(engine) { view =>
        val rows = new UnitRows(view, Some(view))
        val result = work(new ImperativeRows(rows), new AccountRows(rows))
        rows.verify()
        result
      }
    })
  }
}

/** The imperative-account contract on ClickHouse once more, over the public parts of the module
  * ([[ClickHouseAccounts.writing]]): the contract's sessions pass every call on to the library's own sessions over the
  * unit's rows (`AccountStore.sessions`), and the core is the store's over a caller's sessions
  * (`AccountStore.imperativeOver`). The contract's own reads and writes of the rows go through row stores of the same
  * unit, as in the suite above. */
final class ClickHouseImperativeOverLibrarySessionsSuite extends ImperativeAccountContract {
  private var current = Option.empty[AccountStore]
  private def store: AccountStore = current.getOrElse(fail("no unit of work is running"))
  override protected def library: Option[LibraryParts] = Some(new LibraryParts {
    def sessions(directory: () => Vector[AccountUser]): AccountSessions = store.sessions(directory)
    def core(settings: Option[ImperativeSettings], declared: DeclaredDirectory, sessions: AccountSessions, history: IdentityHistory, derived: Derived, clock: Clock): ImperativeAccounts =
      store.imperativeOver(settings, declared, sessions, history, derived, clock)
  })
  protected def withBackend(body: ImperativeBackend => Unit): Unit = TestStores.engine { (_, engine) =>
    body(new ImperativeBackend {
      def transaction[A](work: (ImperativeUserRepository, AccountRepository) => A): A = TestStores.inline(engine) { view =>
        val rows = new UnitRows(view, Some(view))
        ClickHouseAccounts.writing(view, Clock.systemUTC(), fingerprints => fingerprints) { public =>
          current = Some(public)
          try {
            val result = work(new ImperativeRows(rows), new AccountRows(rows))
            rows.verify()
            result
          } finally current = None
        }
      }
    })
  }
}

/** The preferences' contract on ClickHouse: [[PreferenceRows]] of two services in one unit of work of the engine, as
  * the PostgreSQL leg has them on one connection. */
final class ClickHouseIndexingPreferencesSuite extends IndexingPreferencesContract {
  protected def withStores(test: (IndexingPreferences, IndexingPreferences) => Unit): Unit = TestStores.engine { (_, engine) =>
    TestStores.inline(engine) { view =>
      val rows = new UnitRows(view, Some(view))
      test(new PreferenceRows(rows, IndexingService.Manure, IndexingPolicy.defaults), new PreferenceRows(rows, IndexingService.Haystack, IndexingPolicy.defaults))
      rows.verify()
    }
  }
}

/** [[AccountStorage]]'s own contract on ClickHouse: units of work side by side, those that only read at snapshots. */
final class ClickHouseAccountStorageSuite extends AccountStorageContract {
  protected def withStorage(body: AccountStorage => Unit): Unit = TestStores.storage(Clock.systemUTC())(body)
  protected def withRules(rules: AccountRules)(body: (AccountStorage, (DeclaredDirectory, Vector[AccountUser]) => Unit) => Unit): Unit = TestStores.engine { (_, engine) =>
    val storage = new ClickHouseAccountStorage(engine, Clock.systemUTC(), (_, fingerprints) => fingerprints, rules)
    storage.initialize.unsafeRunSync()
    body(storage, CheckedInstallation(storage.checked[PlaneSnapshot]((_, _) => ())))
  }
  protected def withEffects(rules: AccountRules, effects: AccountEffects)(body: (AccountStorage, DeclaredInstallation[PlaneSnapshot]) => Unit): Unit = TestStores.engine { (_, engine) =>
    val storage = new ClickHouseAccountStorage(engine, Clock.systemUTC(), (_, fingerprints) => fingerprints, rules, _ => effects)
    storage.initialize.unsafeRunSync()
    body(storage, storage.checked[PlaneSnapshot]((_, _) => ()))
  }
}
