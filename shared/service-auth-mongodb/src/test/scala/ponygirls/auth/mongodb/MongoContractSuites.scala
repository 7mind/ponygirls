package ponygirls.auth.mongodb

import cats.effect.unsafe.IORuntime
import distage.ModuleDef
import distage.StandardAxis.Repo
import java.time.Clock
import org.scalatest.Assertions.fail
import ponygirls.auth.{AccountContract, AccountEffects, AccountRepository, AccountRules, AccountStorage, AccountStorageContract, AccountStore, AccountUser,
  Accounts, CheckedInstallation, DeclaredDirectory, DeclaredInstallation, ImperativeAccountContract, ImperativeBackend, ImperativeFixture, ImperativeUserRepository,
  IndexingPolicy, IndexingPreferences, IndexingPreferencesContract, IndexingService, LibraryParts, RepositoryFixture, SessionSource, StorageFixture, StoredSession,
  StoredToken, StoredUser}
import ponygirls.auth.http4s.PlaneSnapshot
import scala.util.{Failure, Success, Try}

final class MongoAccountSuite extends AccountContract(Repo.Prod) {
  override protected def production: ModuleDef = new ModuleDef {
    make[RepositoryFixture].tagged(Repo.Prod).from(repositoryFixture)
  }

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

  private def repositoryFixture(users: Vector[AccountUser]): RepositoryFixture = body => TestStores.initialized { (_, engine) =>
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

final class MongoImperativeAccountSuite extends MongoImperativeContract(SessionSource.Accounts)

private[mongodb] abstract class MongoImperativeContract(source: SessionSource.AxisChoiceDef) extends ImperativeAccountContract(Repo.Prod, source) {
  override protected def production: ModuleDef = new ModuleDef {
    tag(Repo.Prod)
    make[ImperativeFixture].tagged(SessionSource.Accounts).from[MongoImperativeFixture]
    make[ImperativeFixture].tagged(SessionSource.Library).from[MongoLibraryFixture]
  }
}

private final class MongoImperativeFixture extends ImperativeFixture {
  def withBackend(body: ImperativeBackend => Unit): Unit = TestStores.initialized { (_, engine) =>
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

final class MongoImperativeOverLibrarySessionsSuite extends MongoImperativeContract(SessionSource.Library)

private final class MongoLibraryFixture extends ImperativeFixture {
  private var current = Option.empty[AccountStore]
  override def library: Option[LibraryParts] = Some(LibraryParts.over(current.getOrElse(fail("no unit of work is running"))))
  def withBackend(body: ImperativeBackend => Unit): Unit = TestStores.initialized { (_, engine) =>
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

final class MongoAccountStorageSuite extends AccountStorageContract(Repo.Prod) {
  override protected def production: ModuleDef = new ModuleDef {
    make[StorageFixture].tagged(Repo.Prod).from[MongoStorageFixture]
  }
}

private final class MongoStorageFixture(using IORuntime) extends StorageFixture {
  def withStorage(body: AccountStorage => Unit): Unit = TestStores.initialized((_, store) => body(TestStores.storage(store, Clock.systemUTC())))
  def withRules(rules: AccountRules)(body: (AccountStorage, (DeclaredDirectory, Vector[AccountUser]) => Unit) => Unit): Unit = TestStores.initialized { (_, engine) =>
    val storage = new MongoAccountStorage(engine, Clock.systemUTC(), (_, fingerprints) => fingerprints, rules)
    body(storage, CheckedInstallation(storage.checked[PlaneSnapshot]((_, _) => ())))
  }
  def withEffects(rules: AccountRules, effects: AccountEffects)(body: (AccountStorage, DeclaredInstallation[PlaneSnapshot]) => Unit): Unit = TestStores.initialized { (_, engine) =>
    val storage = new MongoAccountStorage(engine, Clock.systemUTC(), (_, fingerprints) => fingerprints, rules, _ => effects)
    body(storage, storage.checked[PlaneSnapshot]((_, _) => ()))
  }
}
