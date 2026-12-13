package haystack.storage.mongodb

import cats.effect.IO
import haystack.retrieval.ProjectionPolicy
import haystack.storage.*
import haystack.storage.TestSupport.*
import ponygirls.auth.IndexingPolicy
import ponygirls.auth.mongodb.{HaystackMongoAccountObserver, MongoAccounts}
import ponygirls.mongodb.{Doc, ServerSuite}
import ponygirls.retrieval.mongodb.MongoRetrieval
import ponygirls.storage.{StorageFailure, StorageFailureClass}

final class MongoStorageInvariantsTest extends ContractSuite {
  private val policy = ProjectionPolicy("mongo-storage-invariants", true, Vector.empty, 4096)
  private val source = ImportSource("postgresql://source.test:5432/haystack", "content-of-the-source")

  test("a refused first account piece does not advance the head or change what the import holds") {
    run(MongoStorageAdapter.fixture.use { (store, _, _) =>
      val target = MongoStorage(store, policy, None, IndexingPolicy.defaults, "test-target")
      val record = HaystackMongoAccountObserver.fingerprint
      for {
        _ <- target.beginImport(Activity, source, "start")
        head <- IO.blocking(store.read(_.head))
        _ <- target.exporting(PieceBounds.production) { view => for {
          refused <- target.importAccounts(1L, Vector(record, record), "one").attempt
          _ = assertEquals(refused, Left(TransferRefused(TransferRefusal.Duplicate)))
          state <- target.importState
          _ = assertEquals(state, ImportState.Unfinished(source, ImportProgress(0L, "start")))
          after <- IO.blocking(store.read(_.head))
          _ = assertEquals(after, head)
          _ <- IO.blocking(assert(!store.read(MongoAccounts.hasData)))
          accounts <- view.accounts(None)
        } yield assertEquals(accounts.records, Vector.empty) }
      } yield ()
    })
  }

  test("a migrate refused after shared preparation leaves an empty import target") {
    run(MongoStorageAdapter.fixture.use { (store, db, _) =>
      val target = MongoStorage(store, policy, None, IndexingPolicy.defaults, "test-target")
      for {
        limited <- IO.blocking(db.store(ServerSuite.Limits.copy(unitDocuments = 1)))
        before <- IO.blocking(store.read(_.head))
        failure <- MongoStorage(limited, policy, None, IndexingPolicy.defaults, "test-target").migrate(Activity).attempt
        _ = assertEquals(failure.left.toOption.flatMap(StorageFailure.classOf), Some(StorageFailureClass.UnitTooLarge))
        binding <- IO.blocking(store.read(MongoStorage.value(_, MongoStorage.ActivityKey)))
        _ = assertEquals(binding, None)
        after <- IO.blocking(store.read(_.head))
        _ = assertEquals(after, before)
        state <- target.importState
        _ = assertEquals(state, ImportState.Empty)
        _ <- target.beginImport(Activity, source, "start")
        begun <- target.importState
      } yield assertEquals(begun, ImportState.Unfinished(source, ImportProgress(0L, "start")))
    })
  }

  test("shared layout markers are not data, but an account row makes the target occupied") {
    run(MongoStorageAdapter.fixture.use { (store, _, _) =>
      val target = MongoStorage(store, policy, None, IndexingPolicy.defaults, "test-target")
      for {
        _ <- IO.blocking { MongoAccounts.initialize(store); MongoRetrieval.prepare(store) }
        layoutsOnly <- target.importState
        _ = assertEquals(layoutsOnly, ImportState.Empty)
        _ <- IO.blocking(store.write(unit => MongoAccounts.imported(unit, Vector(HaystackMongoAccountObserver.fingerprint))))
        data <- target.importState
        _ = assertEquals(data, ImportState.Occupied)
        refused <- target.beginImport(Activity, source, "start").attempt
      } yield assertEquals(refused, Left(TransferRefused(TransferRefusal.TargetOccupied)))
    })
  }

  test("startup reports a malformed stored item as unavailable, not an incoming invalid document") {
    run(MongoStorageAdapter.fixture.use { (store, _, _) =>
      val target = MongoStorage(store, policy, None, IndexingPolicy.defaults, "test-target")
      val operation = op()
      for {
        _ <- target.migrate(Activity)
        _ <- target.items.commit(operation, Alice, Now)
        _ <- IO.blocking(store.write { unit =>
          val key = operation.key.qualified
          val item = unit.in(Documents.Items).get(key).get
          Documents.write(unit, Documents.Items, item.append("document", Doc.text("{}")))
        })
        _ <- expectFault(target.initializeProjection, "unavailable")
        _ <- expectFault(target.items.current(operation.key), "unavailable")
      } yield ()
    })
  }
}
