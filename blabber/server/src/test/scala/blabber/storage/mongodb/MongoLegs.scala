package blabber.storage.mongodb

import blabber.application.{ChatContract, ChatLeg, StoreFailureContract}
import blabber.auth.Standing
import blabber.domain.LiveLimits
import blabber.http.*
import blabber.storage.{BlabberStorage, ChatPullContract, ChatStore, ChatStoreContract, BlabberStorageContract}
import blabber.support.*
import cats.effect.{IO, Resource}
import java.time.Clock
import ponygirls.auth.IndexingPolicy
import ponygirls.mongodb.{MongoLimits, MongoStore, OwnedMongo, Query, ServerSuite, TestDatabase}
import ponygirls.retrieval.EmbeddingSpace

private[blabber] object MongoAdapter extends StoreAdapter {
  val label = "mongodb"
  def database: Resource[IO, TestDatabase] = Resource.make(IO.blocking(new TestDatabase(OwnedMongo.required)))(db => IO.blocking(db.close()))
  def open(db: TestDatabase, limits: MongoLimits): Resource[IO, MongoStore] = MongoStore.resource(db.endpoint, limits, "blabber-test")
  def open(db: TestDatabase): Resource[IO, MongoStore] = open(db, ServerSuite.Limits)
  def storage(store: MongoStore, standing: Standing, clock: Clock, indexing: IndexingPolicy, space: Option[EmbeddingSpace]): IO[MongoBlabberStorage] = {
    val built = new MongoBlabberStorage(store, MongoBlabberStorage.index(Fixtures.Projection, space, indexing), standing, clock)
    built.migrate.as(built)
  }
  def migrated(indexing: IndexingPolicy, space: Option[EmbeddingSpace]): Resource[IO, MongoBlabberStorage] =
    database.flatMap(open).evalMap(store => storage(store, NoAccounts, Clock.systemUTC(), indexing, space))
  def store(indexing: IndexingPolicy): Resource[IO, ChatStore] = migrated(indexing, None).map(_.chat)
  def searchRestart(from: IndexingPolicy, to: IndexingPolicy, space: EmbeddingSpace): Resource[IO, (BlabberStorage, IO[BlabberStorage])] =
    database.flatMap(open).evalMap { held =>
      def opening(policy: IndexingPolicy) = MongoBlabberStorage.opening(held, Fixtures.Projection, policy, NoAccounts)
      opening(from).unprofiled.map(_ -> opening(to).profiled(space, _ => ()))
    }
  def backend(store: MongoStore): Backend = new Backend {
    def create(clock: TestClock, standing: Standing): Resource[IO, BlabberStorage] =
      Resource.eval(storage(store, standing, clock, IndexingPolicy.defaults, None))
  }
}

private object MongoLeg extends StorageLeg {
  val label = MongoAdapter.label
  def backend: Resource[IO, Backend] = MongoAdapter.database.flatMap(MongoAdapter.open).map(MongoAdapter.backend)
  def exclusive: Resource[IO, Backend] = {
    val limits = ServerSuite.Limits
    MongoAdapter.database.flatMap(db => MongoAdapter.open(db, limits.copy(readers = limits.readers.copy(maxActive = 1)))).map(MongoAdapter.backend)
  }
}

private object MongoAccountsWorld extends AccountsWorld {
  val label = MongoAdapter.label
  private val Collections = Vector("ponygirls_account_fingerprints", "ponygirls_account_sessions", "ponygirls_account_tokens", "ponygirls_indexing_preferences",
    "ponygirls_imperative_users", "ponygirls_imperative_enrollments", "blabber_declared_ids")
  def fixture(live: LiveLimits, told: Boolean): Resource[IO, AccountsFixture] = MongoAdapter.database.flatMap(MongoAdapter.open).flatMap { store =>
    val rows = IO.blocking(store.read(view => Collections.map(name => view.in(name).all(Query.all).map(_.toJson).sorted.mkString("|")).mkString("\n")))
    Routes.over(Fixtures.limits, chat => new HookedStore(chat), live, MongoAdapter.backend(store), told, SearchSetup.lexical, None)
      .map((routes, hooks) => new AccountsFixture(routes, hooks, rows))
  }
}

private object MongoFailingRoutes extends FailingRoutes {
  val label = MongoAdapter.label
  val store: StoreAdapter = MongoAdapter
  def routes: Resource[IO, (Routes, FailingChatStore)] = MongoLeg.backend.flatMap { backend =>
    Routes.over(Fixtures.limits, chat => new FailingChatStore(chat), Fixtures.live, backend, told = true, SearchSetup.lexical, None)
  }
}

final class MongoChatSuite extends ChatContract(ChatLeg.Mongo)
final class MongoChatStoreSuite extends ChatStoreContract(MongoAdapter)
final class MongoChatPullSuite extends ChatPullContract(MongoAdapter)
final class MongoStoreFailureSuite extends StoreFailureContract(ChatLeg.Mongo)
final class MongoStoreFailureHttpSuite extends StoreFailureHttpContract(MongoFailingRoutes)
final class MongoHttpSuite extends HttpContract(identity, MongoLeg)
final class MongoAccountsSuite extends AccountsContract(MongoAccountsWorld)
final class MongoStandingSuite extends StandingContract(MongoLeg)
final class MongoProviderSignInSuite extends ProviderSignInContract(MongoLeg)
final class MongoDeclaredIdsSuite extends DeclaredIdsContract(MongoLeg)
final class MongoChatIdentitiesSuite extends ChatIdentitiesContract(MongoLeg)
final class MongoLiveSuite extends LiveContract(MongoAdapter)
final class MongoBlabberStorageSuite extends BlabberStorageContract {
  protected def label = MongoAdapter.label
  protected def storage: Resource[IO, BlabberStorage] = MongoAdapter.migrated(IndexingPolicy.defaults, None).map(built => built: BlabberStorage)
}
