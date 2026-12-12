package ponygirls.auth.mongodb

import java.time.Clock
import ponygirls.auth.{AccountContract, AccountEffects, AccountRepository, AccountRules, AccountSessions, AccountStorage, AccountStorageContract, AccountStore, AccountUser,
  Accounts, CheckedInstallation, DeclaredDirectory, DeclaredInstallation, Derived, IdentityHistory, ImperativeAccountContract, ImperativeAccounts, ImperativeSettings, LibraryParts, ImperativeBackend, ImperativeUserRepository, IndexingPolicy, IndexingPreferences, IndexingPreferencesContract, IndexingService, StoredSession,
  StoredToken, StoredUser}
import ponygirls.auth.http4s.PlaneSnapshot
import scala.util.{Failure, Success, Try}

final class MongoAccountSuite extends AccountContract {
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

  protected def withRepository(body: AccountRepository => Unit): Unit = TestStores.initialized { (_, engine) =>
    val before = engine.read(_.head)
    val ended = Try(engine.write { view =>
      val rows = new UnitRows(view, Some(view))
      val repository = new AccountRows(rows)
      new Accounts(repository).reconcile(users)
      body(repository)
      // A call of the store that failed ends the unit, whatever the case made of the failure.
      try rows.verify() catch { case failure: Throwable => throw new Refused(failure) }
      held(repository)
    })
    val after = engine.read(view => (view.head, held(new AccountRows(new UnitRows(view, None)))))
    ended match {
      case Success(seen) => assertEquals(after, (before + 1L, seen), "a later unit does not read what the case's unit read of its own writes")
      case Failure(_: Refused) => assertEquals(after, (before, Held(Vector.empty, Vector.empty, Vector.empty, Vector.empty, Vector.empty)), "a refused unit committed")
      case Failure(failure) => throw failure
    }
  }
}

final class MongoImperativeAccountSuite extends ImperativeAccountContract {
  protected def withBackend(body: ImperativeBackend => Unit): Unit = TestStores.initialized { (_, engine) =>
    body(new ImperativeBackend {
      def transaction[A](work: (ImperativeUserRepository, AccountRepository) => A): A = engine.write { view =>
        val rows = new UnitRows(view, Some(view))
        val result = work(new ImperativeRows(rows), new AccountRows(rows))
        rows.verify()
        result
      }
    })
  }
}

final class MongoImperativeOverLibrarySessionsSuite extends ImperativeAccountContract {
  private var current = Option.empty[AccountStore]
  private def store: AccountStore = current.getOrElse(fail("no unit of work is running"))
  override protected def library: Option[LibraryParts] = Some(new LibraryParts {
    def sessions(directory: () => Vector[AccountUser]): AccountSessions = store.sessions(directory)
    def core(settings: Option[ImperativeSettings], declared: DeclaredDirectory, sessions: AccountSessions, history: IdentityHistory, derived: Derived, clock: Clock): ImperativeAccounts =
      store.imperativeOver(settings, declared, sessions, history, derived, clock)
  })
  protected def withBackend(body: ImperativeBackend => Unit): Unit = TestStores.initialized { (_, engine) =>
    body(new ImperativeBackend {
      def transaction[A](work: (ImperativeUserRepository, AccountRepository) => A): A = engine.write { view =>
        val rows = new UnitRows(view, Some(view))
        MongoAccounts.writing(view, Clock.systemUTC(), fingerprints => fingerprints) { public =>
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

final class MongoIndexingPreferencesSuite extends IndexingPreferencesContract {
  protected def withStores(test: (IndexingPreferences, IndexingPreferences) => Unit): Unit = TestStores.initialized { (_, engine) =>
    engine.write { view =>
      val rows = new UnitRows(view, Some(view))
      test(new PreferenceRows(rows, IndexingService.Manure, IndexingPolicy.defaults), new PreferenceRows(rows, IndexingService.Haystack, IndexingPolicy.defaults))
      rows.verify()
    }
  }
}

final class MongoAccountStorageSuite extends AccountStorageContract {
  protected def withStorage(body: AccountStorage => Unit): Unit = TestStores.initialized((_, store) => body(TestStores.storage(store, Clock.systemUTC())))
  protected def withRules(rules: AccountRules)(body: (AccountStorage, (DeclaredDirectory, Vector[AccountUser]) => Unit) => Unit): Unit = TestStores.initialized { (_, engine) =>
    val storage = new MongoAccountStorage(engine, Clock.systemUTC(), (_, fingerprints) => fingerprints, rules)
    body(storage, CheckedInstallation(storage.checked[PlaneSnapshot]((_, _) => ())))
  }
  protected def withEffects(rules: AccountRules, effects: AccountEffects)(body: (AccountStorage, DeclaredInstallation[PlaneSnapshot]) => Unit): Unit = TestStores.initialized { (_, engine) =>
    val storage = new MongoAccountStorage(engine, Clock.systemUTC(), (_, fingerprints) => fingerprints, rules, _ => effects)
    body(storage, storage.checked[PlaneSnapshot]((_, _) => ()))
  }
}
