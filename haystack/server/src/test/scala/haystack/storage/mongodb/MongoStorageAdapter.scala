package haystack.storage.mongodb

import cats.effect.{IO, Resource}
import com.mongodb.client.{MongoClients, MongoDatabase}
import com.mongodb.client.model.{Filters, Updates}
import haystack.retrieval.ProjectionPolicy
import haystack.storage.*
import java.time.Instant
import ponygirls.auth.IndexingPolicy
import ponygirls.auth.mongodb.HaystackMongoAccountObserver
import ponygirls.mongodb.{Doc, MongoStore, OwnedMongo, Query, TestDatabase}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestLedger, ManifestSource, RetrievalLimits, RetrievalProfile, RetrievalStore}
import ponygirls.retrieval.mongodb.{MongoManifestLedger, MongoRetrieval}

object MongoAdapter extends RepositoryAdapter {
  val label = "mongo"
  def resource: Resource[IO, ItemRepository] = MongoStorageAdapter.fixture.evalMap { (store, _, _) => IO.blocking {
    MongoStorage.prepare(store)
    new MongoItemRepository(store, None, None)
  }}
}

object MongoStorageAdapter extends StorageAdapter {
  val label = "mongo"
  private val Profile = "system.profile"
  private val ObservedCommands = Vector("find", "aggregate", "insert", "update", "delete", "findAndModify", "commitTransaction", "abortTransaction")
  private[mongodb] def fixture: Resource[IO, (MongoStore, TestDatabase, MongoDatabase)] = for {
    db <- Resource.fromAutoCloseable(IO.blocking(new TestDatabase(OwnedMongo.required)))
    client <- Resource.fromAutoCloseable(IO.blocking(MongoClients.create(db.server.uri)))
    store <- Resource.eval(IO.blocking(db.store()))
    _ <- Resource.eval(IO.blocking(client.getDatabase(db.name).runCommand(Doc("profile" -> Doc.int(2)))))
  } yield (store, db, client.getDatabase(db.name))

  def store: Resource[IO, StoreUnderTest] = fixture.map((store, _, db) => new Store(store, db))
  def counted: Resource[IO, (StoreUnderTest, IO[Vector[Int]])] = fixture.map { (store, fixture, db) =>
    new Store(store, db) -> IO.blocking(ObservedCommands.map(command => Math.toIntExact(fixture.ran(command))))
  }

  private final class Store(store: MongoStore, db: MongoDatabase) extends StoreUnderTest {
    private val ledger = new MongoManifestLedger(HaystackStorage.IndexNamespace)
    def open(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): MongoStorage = MongoStorage(store, policy, profile, indexing)
    override def serving(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): MongoStorage = open(policy, profile, indexing)
    override def target(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): HaystackStorage & StoreImport & StoreExport =
      new ObservedImport(open(policy, profile, indexing), store)
    def unbound(profile: Option[RetrievalProfile]): IO[(ItemRepository, RetrievalStore)] = IO.blocking {
      MongoStorage.prepare(store)
      MongoRetrieval.prepare(store)
      val index = new MongoRetrieval(HaystackStorage.IndexNamespace, profile, MongoRetrieval.CandidatesPerLeg, None, RetrievalLimits.production)
      new MongoItemRepository(store, None, None) -> index.units(store)
    }
    def recordedWrites: IO[Long] = IO.blocking(store.read(_.in(Documents.Writes).count(Query.all.filter, None)))
    // Inject an unreadable stored session without failing any other collection or changing the tested account port.
    def loseSessions: IO[Unit] = IO.blocking {
      val sessions = db.getCollection(HaystackMongoAccountObserver.Sessions)
      require(sessions.updateMany(Filters.empty(), Updates.unset("passwordIdentity")).getModifiedCount > 0, "no sessions to corrupt")
    }
    override def adoptions: IO[List[AdoptedManifest]] = IO.blocking(store.read(ledger.history(_, ManifestLedger.MaxHistory)))
    override def adopt(manifest: EmbeddingManifest, source: ManifestSource, at: Instant): IO[Unit] =
      IO.blocking(store.direct.ensure(MongoRetrieval.Manifests, Nil)) *> ledger.units(store).unit(_.adopt(manifest, source, at)).void
    override def jobs: IO[Vector[String]] = IO.blocking(store.read { unit =>
      val sources = unit.in(MongoRetrieval.Sources).all(Query.all.sorted(Doc("_id" -> Doc.int(1))))
      sources.map(_.toJson) :+ unit.head.toString
    })
    def imperativeUserWrites: IO[Long] = IO.blocking {
      val profiler = db.getCollection(Profile)
      profiler.countDocuments(Filters.and(Filters.eq("ns", db.getName + "." + HaystackMongoAccountObserver.Users), Filters.in("op", "insert", "update", "remove")))
    }
  }

  private final class ObservedImport(storage: MongoStorage, store: MongoStore) extends HaystackStorage with StoreImport with StoreExport {
    export storage.{migrate, items, accounts, index, background, initializeProjection, importState, beginImport, importRevisions, importWrites, importAccounts, completeImport, retireImport}
    def exporting[A](bounds: PieceBounds)(work: ExportView => IO[A]): IO[A] =
      MongoImportObservation.open(store, bounds, "mongodb-test-target")(work)
  }
}
