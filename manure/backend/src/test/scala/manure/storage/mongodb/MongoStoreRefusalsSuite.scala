package manure.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.time.{Clock,Instant}
import manure.*
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc,MongoStore,ServerSuite,Stored,TestDatabase}
import ponygirls.retrieval.*
import ponygirls.storage.{StorageFailure,StorageFailureClass}

final class MongoStoreRefusalsSuite extends ServerSuite:
  private val clock = Clock.systemUTC()
  private val old = Artifact("1" * 32,"oldname",ArtifactKind.Directory,Visibility.Internal,"owner","token","1970-01-01T00:00:00Z",0,
    None,None,UploadState.Ready,0,0,0,None,0,"[]",Vector.empty,None,None)

  private def bound(db: TestDatabase)(work: (MongoStore,MongoStorage,RootDirectories,Config) => IO[Unit]): Unit =
    MongoLeg.temporary.use { path =>
      IO.blocking(BackendFixture.config(path,"jdbc:postgresql://127.0.0.1:1/unused",SecretCodec.token(),SecretCodec.token(),1048576L)).flatMap { config =>
        RootDirectories.resource(config,true).use { files =>
          val store = db.store()
          val storage = new MongoStorage(store,files.lease,config,clock)
          storage.binding.migrate() *> storage.binding.initialize(_.adopt(RootBinding.physical(files.payload))) *> work(store,storage,files,config)
        }
      }
    }.unsafeRunSync()

  private def lexical(storage: MongoStorage): IO[Unit] = storage.search.opening(None) *> storage.binding.initialize(_ => ())

  database.test("catching a projection budget refusal cannot commit the changed artifact") { db =>
    bound(db) { (_,storage,files,config) =>
      val next = old.copy(name="newname")
      val projection = new SearchProjection(config)
      val query = RetrievalQuery(Principals.one(ManagementSearchPrincipal.all.value),"",RetrievalMode.Lexical,Vector.empty,false,0,10,EpochSeconds.fromDouble(1))
      val small = new MongoStorage(db.store(ServerSuite.Limits.copy(unitDocuments=1)),files.lease,config,clock)
      for
        _ <- lexical(storage) *> storage.metadata.transaction(_.put(old)) *> lexical(small)
        refused <- small.metadata.transaction { tx =>
          val error = intercept[StorageFailure](tx.put(next))
          assertEquals(error.failureClass,StorageFailureClass.UnitTooLarge)
        }.attempt
        artifact <- storage.metadata.read(_.artifact(old.id))
        indexed <- storage.search.read { tx =>
          (tx.index.search(query,None).hits.map(_.version),tx.snapshot(old.id,projection.version(old)).nonEmpty,tx.snapshot(next.id,projection.version(next)))
        }
        _ <- IO {
          assertEquals(artifact,Some(old))
          assertEquals(indexed,(List(projection.version(old)),true,None))
          assertEquals(refused.left.toOption.collect { case error: StorageFailure => error.failureClass },Some(StorageFailureClass.UnitTooLarge))
        }
      yield ()
    }
  }

  database.test("deleting an already deleted ready artifact neither writes nor advances the store") { db =>
    bound(db) { (store,storage,_,_) => for
      _ <- lexical(storage) *> storage.metadata.transaction(_.put(old))
      _ <- storage.metadata.transaction(_.delete(old.id))
      before <- IO.blocking(store.read(_.head))
      more <- storage.metadata.transaction(_.delete(old.id))
      after <- IO.blocking(store.read(_.head))
      _ <- IO { assert(!more); assertEquals(after,before) }
    yield () }
  }

  database.test("metadata pages honor limits above SQL's cap and empty limits") { db =>
    bound(db) { (_,storage,_,_) => for
      _ <- lexical(storage) *> storage.metadata.transaction(_.put(old))
      _ <- storage.metadata.read { tx =>
        assertEquals(tx.artifacts(None,10001),Vector(old))
        assertEquals(tx.ids(None,10001),Vector(old.id))
        assertEquals(tx.due(None,10001,1),Vector(old.id))
        assertEquals(tx.artifacts(None,0),Vector.empty)
        assertEquals(tx.ids(None,0),Vector.empty)
        assertEquals(tx.due(None,0,1),Vector.empty)
      }
    yield () }
  }

  database.test("a content grant without an artifact is grant-invalid") { db =>
    bound(db) { (_,storage,_,_) => for
      _ <- lexical(storage)
      result <- storage.metadata.transaction(_.putContent(ContentGrant("hash",old.id,10,1,None,None,None,None))).attempt
      _ <- IO(assertEquals(result.left.toOption.collect { case error: DomainError => error.code },Some("grant-invalid")))
    yield () }
  }

  database.test("a binding-only unit does not choose an index profile") { db =>
    bound(db) { (_,storage,_,_) =>
      val manifest = EmbeddingManifest(EmbeddingSpace("model","revision",3,false,"","","cosine"),None)
      val opening = IndexOpening(None,Adoption.decide(None,Right(manifest)),ManifestSource.Declared,Instant.EPOCH)
      for
        _ <- storage.search.opening(Some(opening)) *> storage.binding.initialize(_ => ())
        saved <- storage.search.adopted()
        _ <- IO(assertEquals(saved.map(_.manifest),Some(manifest)))
      yield ()
    }
  }

  database.test("a driver option is absent from both the migration identity and the persisted receipt") { db =>
    bound(db) { (store,_,files,config) =>
      val sentinel = "synthetic-session-option"
      val endpoint = db.endpoint.copy(uri=db.endpoint.uri + "&authMechanismProperties=AWS_SESSION_TOKEN:" + sentinel)
      val migration = new MongoRootMigration(store,endpoint)
      for
        found <- migration.snapshot(identity)
        binding = RootBinding.physical(files.payload)
        witness = RootVolumeWitness(RootVolume("storage.example.test","owned-mongo-fixture"),"pod","claim","volume",config.dataDir)
        plan = RootMigrationPlan(found.database,config.dataDir,None,binding,binding,witness,None,None,Vector.fill(RootMarker.Bytes)(0.toByte),"owned options fixture")
        _ <- migration.exclusive(_.begin(plan))
        receipt <- IO.blocking(store.read(_.in(Collections.Root).get(Collections.Receipt).get))
        bytes = Stored(Collections.Root,receipt).bytes("plan")
        _ <- IO {
          assert(!found.database.url.contains(sentinel),"migration identity included a driver option value")
          assert(!Exact.string(bytes).contains(sentinel),"persisted receipt included a driver option value")
          assertEquals(found.database.url,db.endpoint.uri)
        }
      yield ()
    }
  }

  private def malformed(db: TestDatabase,document: BsonDocument,code: String): Unit =
    bound(db) { (store,storage,_,_) => for
      _ <- IO.blocking(store.write(view => RootDocuments.put(view,document)))
      startup <- storage.binding.observe().attempt
      command <- new MongoRootMigration(store,db.endpoint).snapshot(identity).attempt
      _ <- IO {
        assertEquals(startup.left.toOption.collect { case error: DomainError => error.code },Some(code))
        assertEquals(command.left.toOption.collect { case error: DomainError => error.code },Some(code))
      }
    yield () }

  database.test("a binding field of the wrong type is root-binding-invalid") { db =>
    malformed(db,Doc("_id" -> Doc.text(Collections.Binding),"identity" -> Doc.text("not binary")),"root-binding-invalid")
  }
  database.test("a missing receipt digest is migration-receipt-invalid") { db =>
    malformed(db,Doc("_id" -> Doc.text(Collections.Receipt),"plan" -> Doc.bytes(Array.emptyByteArray),"status" -> Doc.text(StoredRootMigration.Pending)),"migration-receipt-invalid")
  }
  database.test("an incomplete destination is migration-required") { db =>
    malformed(db,Doc("_id" -> Doc.text("destination"),"id" -> Doc.text("import"),"root" -> Doc.text("/payload"),"source" -> Doc.text("fixture")),"migration-required")
  }
  database.test("an undecodable plan keeps its own refusal ahead of an obsolete digest") { db =>
    malformed(db,Doc("_id" -> Doc.text(Collections.Receipt),"plan" -> Doc.bytes(Exact.utf8("{}")),"digest" -> Doc.text("obsolete"),
      "status" -> Doc.text(StoredRootMigration.Pending)),"migration-plan-invalid")
  }
