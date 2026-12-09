package haystack.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import haystack.domain.ItemMetadata
import haystack.retrieval.ProjectionPolicy
import haystack.storage.*
import haystack.storage.TestSupport.*
import haystack.storage.postgres.PostgresStorage
import ponygirls.auth.{AccountFailure, IndexingPolicy}
import ponygirls.auth.mongodb.{HaystackMongoAccountObserver, MongoAccounts}
import ponygirls.mongodb.{Doc, MongoStore}
import ponygirls.retrieval.RetrievalError
import ponygirls.retrieval.mongodb.MongoRetrieval

final class MongoImportSafetyTest extends ContractSuite {
  private val policy = ProjectionPolicy("mongo-import-safety", true, Vector.empty, 4096)
  private val source = ImportSource("postgresql://source.test:5432/haystack", "content-of-the-source")

  private def checkLaterSharedLayout(install: MongoStore => Unit)(isConfig: Throwable => Boolean): Unit =
    run(MongoStorageAdapter.fixture.use { (store, _, _) =>
      val target = MongoStorage(store, policy, None, IndexingPolicy.defaults, "test-target")
      for {
        _ <- IO.blocking(install(store))
        head <- IO.blocking(store.read(_.head))
        result <- target.beginImport(Activity, source, "start").attempt
        _ = assert(result.left.toOption.exists(isConfig), result)
        state <- target.importState
        _ = assertEquals(state, ImportState.Empty)
        after <- IO.blocking(store.read(unit => unit.head -> MongoStorage.value(unit, MongoStorage.ActivityKey)))
      } yield assertEquals(after, (head, None))
    })

  test("an incompatible account layout refuses the import before writing anything") {
    checkLaterSharedLayout(HaystackMongoAccountObserver.installLaterLayout) {
      case AccountFailure("config") => true
      case _ => false
    }
  }
  test("an incompatible retrieval layout refuses the import before writing anything") {
    checkLaterSharedLayout { store =>
      MongoRetrieval.prepareCollections(store)
      store.write { unit =>
        unit.admit(1, 1)
        unit.in(MongoRetrieval.Layouts).insert(Doc("_id" -> Doc.text("layout"), "n" -> Doc.int(MongoRetrieval.Layout + 1)))
      }
    } {
      case RetrievalError("config", _, _) => true
      case _ => false
    }
  }

  test("compatible shared layouts alone still permit import") {
    run(MongoStorageAdapter.fixture.use { (store, _, _) =>
      val target = MongoStorage(store, policy, None, IndexingPolicy.defaults, "test-target")
      for {
        _ <- IO.blocking { MongoAccounts.initialize(store); MongoRetrieval.prepare(store) }
        _ <- target.beginImport(Activity, source, "start")
        state <- target.importState
      } yield assertEquals(state, ImportState.Unfinished(source, ImportProgress(0L, "start")))
    })
  }

  for (layout <- Vector("retired", "unknown", "missing")) {
    test(s"read-back refuses the $layout layout before invoking its consumer, even with an activity binding") {
      run(MongoStorageAdapter.fixture.use { (store, _, _) =>
        val target = MongoStorage(store, policy, None, IndexingPolicy.defaults, "test-target")
        for {
          _ <- target.beginImport(Activity, source, "start")
          _ <- layout match {
            case "retired" => target.retireImport(source)
            case "missing" => IO.blocking(store.write { unit =>
              unit.admit(1, 1)
              assert(unit.in(Documents.Metadata).delete(MongoStorage.LayoutKey))
            })
            case other => IO.blocking(store.write(unit => MongoStorage.set(unit, MongoStorage.LayoutKey, other)))
          }
          result <- target.exporting(PieceBounds.production)(_ => IO(fail("read-back invoked its consumer"))).attempt
        } yield assertEquals(result, Left(TransferRefused(TransferRefusal.SourceNotCurrent)))
      })
    }
  }

  test("read-back rejects an imported recorded write stored at the wrong key") {
    run(MongoStorageAdapter.fixture.use { (store, _, _) =>
      val target = MongoStorage(store, policy, None, IndexingPolicy.defaults, "test-target")
      val operation = op()
      val key = Documents.writeKey(Alice.userId, Alice.tokenId, operation.requestId)
      val metadata = ItemMetadata(Now, Alice.userId, Now, Alice.userId)
      val record = RecordedWrite(Alice.userId, Alice.tokenId, operation.requestId, operation.digest, Right(CommitSuccess(1L, metadata, false)), Now)
      def readBack = target.exporting(PieceBounds.production)(_.writes(None))
      for {
        _ <- target.beginImport(Activity, source, "start")
        _ <- target.importRevisions(1L, Vector(RevisionSnapshot(operation.key, 1L, operation.documentCanonical, metadata, Alice.tokenId, true)), "one")
        _ <- target.importWrites(2L, Vector(record), "two")
        before <- readBack
        _ = assertEquals(before.records, Vector(record))
        _ <- IO.blocking(store.write { unit =>
          val writes = unit.in(Documents.Writes)
          val row = writes.get(key).get
          unit.admit(1, 1)
          assert(writes.delete(key))
          Documents.write(unit, Documents.Writes, row.append("_id", Doc.text("wrong-key")))
        })
        after <- readBack.attempt
      } yield assertEquals(after, Left(TransferRefused(TransferRefusal.SourceInconsistent)))
    })
  }

  test("read-back rejects an item whose first imported revision is missing") {
    run(MongoStorageAdapter.fixture.use { (store, _, _) =>
      val target = MongoStorage(store, policy, None, IndexingPolicy.defaults, "test-target")
      val operation = op()
      val key = operation.key.qualified
      val metadata = ItemMetadata(Now, Alice.userId, Now, Alice.userId)
      val first = RevisionSnapshot(operation.key, 1L, operation.documentCanonical, metadata, Alice.tokenId, false)
      for {
        _ <- target.beginImport(Activity, source, "start")
        _ <- target.importRevisions(1L, Vector(first, first.copy(revision = 2L, current = true)), "one")
        _ <- IO.blocking(store.write { unit =>
          unit.admit(1, 1)
          assert(unit.in(Documents.Revisions).delete(Documents.revisionKey(key, 1L)))
        })
        after <- target.exporting(PieceBounds.production)(_.revisions(None)).attempt
      } yield assertEquals(after, Left(TransferRefused(TransferRefusal.SourceInconsistent)))
    })
  }


  test("read-back rejects a current item with no remaining history") {
    run(MongoStorageAdapter.fixture.use { (store, _, _) =>
      val target = MongoStorage(store, policy, None, IndexingPolicy.defaults, "test-target")
      val operation = op()
      val metadata = ItemMetadata(Now, Alice.userId, Now, Alice.userId)
      for {
        _ <- target.beginImport(Activity, source, "start")
        _ <- target.importRevisions(1L, Vector(RevisionSnapshot(operation.key, 1L, operation.documentCanonical, metadata, Alice.tokenId, true)), "one")
        _ <- IO.blocking(store.write { unit =>
          unit.admit(1, 1)
          assert(unit.in(Documents.Revisions).delete(Documents.revisionKey(operation.key.qualified, 1L)))
        })
        after <- target.exporting(PieceBounds.production)(_.revisions(None)).attempt
      } yield assertEquals(after, Left(TransferRefused(TransferRefusal.SourceInconsistent)))
    })
  }

  test("verification cannot retire the source after the target's account data changes between digest and answer checks") {
    run((TestSupport.emptyDatabase, MongoStorageAdapter.fixture).tupled.use { case (database, (store, _, _)) =>
      val indexing = IndexingPolicy.defaults
      val origin = PostgresStorage(database, policy, None, indexing)
      val target = MongoStorage(store, policy, None, indexing, TransferSupport.Successor)
      val report: String => IO[Unit] = line => IO.whenA(line.startsWith("verify content ")) {
        target.accounts.transaction(account => account.indexing(ponygirls.auth.IndexingService.Haystack, indexing)
          .setChoice("alice", ponygirls.auth.IndexingChoice.Disable)).void
      }
      for {
        _ <- origin.migrate(Activity) *> origin.initializeProjection
        _ <- origin.items.commit(op(), Alice, Now)
        changed <- new StoreMigration(origin, target, TransferSupport.Successor, Activity, PieceBounds.production,
          report, _ => IO.unit, IO.pure(false)).run.attempt
        _ = assertEquals(changed.left.toOption.map(ponygirls.runtime.StartFailure.unstage(_)._3), Some(StoreMigrationRefused(StoreMigrationRefusal.TargetChanged)))
        standing <- origin.standing
        _ = assertEquals(standing.retirement, None)
        state <- target.importState
      } yield assert(state.isInstanceOf[ImportState.Unfinished], state)
    })
  }

  test("a write after the last verification check cannot leave a servable target") {
    run((TestSupport.emptyDatabase, MongoStorageAdapter.fixture).tupled.use { case (database, (store, _, _)) =>
      val indexing = IndexingPolicy.defaults
      val origin = PostgresStorage(database, policy, None, indexing)
      val target = MongoStorage(store, policy, None, indexing, TransferSupport.Successor)
      for {
        _ <- origin.migrate(Activity) *> origin.initializeProjection
        _ <- origin.items.commit(op(), Alice, Now)
        verified <- IO.ref(false)
        stopped = verified.getAndSet(false).flatMap { armed => IO.whenA(armed) {
          target.accounts.transaction(account => account.indexing(ponygirls.auth.IndexingService.Haystack, indexing)
            .setChoice("alice", ponygirls.auth.IndexingChoice.Disable)).void
        }}.as(false)
        changed <- new StoreMigration(origin, target, TransferSupport.Successor, Activity, PieceBounds.production,
          _ => IO.unit, step => IO.whenA(step == StoreMigration.Step.Verified)(verified.set(true)), stopped).run.attempt
        _ = assertEquals(changed.left.toOption.map(ponygirls.runtime.StartFailure.unstage(_)).map { (stage, _, error) => stage -> error },
          Some("complete" -> StoreMigrationRefused(StoreMigrationRefusal.TargetChangedAfterRetire)))
        standing <- origin.standing
        _ = assertEquals(standing.retirement.map(_.successor), Some(TransferSupport.Successor))
        state <- target.importState
        _ = assert(state.isInstanceOf[ImportState.Unfinished], state)
        _ <- expectFault(target.migrate(Activity), "config")
      } yield ()
    })
  }

}
