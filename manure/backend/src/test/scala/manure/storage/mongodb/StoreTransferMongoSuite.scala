package manure.storage.mongodb

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import com.mongodb.WriteConcern
import com.mongodb.client.MongoClients
import com.mongodb.client.model.Filters
import org.bson.BsonDocument
import scala.util.Using
import io.circe.syntax.*
import manure.*
import manure.storage.*
import ponygirls.mongodb.{Doc,MongoLimits,MongoStore,OwnedMongo,Stored,TestDatabase}
import ponygirls.runtime.{DatabaseWait,JdbcDatabase}
import ponygirls.storage.{StorageFailure,StorageFailureClass}

final class StoreTransferMongoSuite extends StoreTransferContract:
  protected def target: Resource[IO,Target] = mongo.map(_._1)

  private def mongo: Resource[IO,(Target,TestDatabase,MongoStore)] = for
    db <- Resource.make(IO.blocking(new TestDatabase(OwnedMongo.required)))(db => IO.blocking(db.close()))
    store <- MongoStore.resource(db.endpoint,MongoLimits.production,"transfer-test")
    endpoint = db.endpoint
    section = Map("uri" -> endpoint.uri.asJson,"database" -> endpoint.database.asJson).asJson
  yield (Target(StoreConfig.Mongo(endpoint,DatabaseWait.defaultBound),"mongodb" -> section,
    (config,root) => Resource.pure(new MongoTransfer(store,config,root)),
    IO.blocking(store.write(view => RootDocuments.put(view,Doc("_id" -> Doc.text("bump-head")))))),db,store)

  private def fixtureDatabase[A](db: TestDatabase)(work: com.mongodb.client.MongoDatabase => A): IO[A] = IO.blocking {
    Using.resource(MongoClients.create(db.server.uri))(client => work(client.getDatabase(db.name).withWriteConcern(WriteConcern.MAJORITY)))
  }

  transferTest("Main still refuses to transfer store-backed payloads to MongoDB") { source =>
    (source,target).tupled.use { case ((config,token,_),to) =>
      for
        _ <- Main.resources(config.copy(files=ponygirls.storage.Files.InStore,payloadDirectory=None,nativeMode="linked",posixLibrary=None)).use(_ => IO.unit)
        settings <- MainHttpFixture.configure(config,token)(_.mapObject { json =>
          val database = json("database").get.mapObject(_.add("user",config.database.user.asJson)
            .add("passwordFile",config.database.passwordFile.toString.asJson))
          json.remove("data_dir").remove("native_mode").remove("posix_library").add("files","store".asJson)
            .add("database",database).add("storage",to.section._1.asJson).add(to.section._1,to.section._2)
        })
        log <- cats.effect.Ref.of[IO,Vector[String]](Vector.empty)
        result <- Main.runWithError(List("migrate-store",settings.path.toString),line => log.update(_ :+ line))
        lines <- log.get
        _ <- IO {
          assertEquals(result,cats.effect.ExitCode.Error)
          assert(lines.exists(_.contains(TransferFailure.Filesystem.detail)))
        }
        _ <- JdbcDatabase.resource(config.database).use(_.transaction(manure.storage.postgres.PostgresTransfer.requireActive))
        state <- to.open(config.copy(store=to.settings),RootLease.processLocal()).use(_.state)
        _ <- IO(assertEquals(state,ImportState.Empty))
      yield ()
    }.unsafeToFuture()
  }

  transferTest("a reservation seen on a primary that rolls back cannot authorize PostgreSQL retirement") { source =>
    (source,mongo).tupled.use { case ((config,_,_),(to,db,_)) =>
      val lostAnswer = to.copy(open = (cfg,root) => to.open(cfg,root).map { adapter =>
        new StoreImport:
          def state: IO[ImportState] = adapter.state
          def validateArtifact(a: Artifact,receipts: Long): Unit = adapter.validateArtifact(a,receipts)
          def begin(source: ImportSource): IO[Unit] = adapter.begin(source) *>
            IO.raiseError(StorageFailure(StorageFailureClass.OutcomeUnknown,None))
          def confirmReservation(source: ImportSource): IO[Unit] = adapter.confirmReservation(source)
          def take(mark: ImportMarker,page: TransferPage): IO[Unit] = adapter.take(mark,page)
          def exporting[A](work: ExportView => IO[A]): IO[A] = adapter.exporting(work)
          def complete(mark: ImportMarker,fence: TransferFence): IO[Unit] = adapter.complete(mark,fence)
      })
      for
        _ <- Main.resources(config).use(_ => IO.unit)
        first <- run(config,lostAnswer,_ => IO.unit).attempt
        _ <- IO(assert(first.left.toOption.exists(error => StorageFailure.classOf(error).contains(StorageFailureClass.OutcomeUnknown))))
        // Model the post-election state on this single-node, owned fixture: the first process lost its answer,
        // and the locally visible reservation disappears after the second process observes it.
        resumed <- run(config,to,step => IO.whenA(step == TransferStep.Validated)(fixtureDatabase(db)(_.drop()))).attempt
        _ <- IO(assertEquals(code(resumed),"transfer-changed"))
        active <- started(config)
        _ <- IO(assert(active.isRight,"a rolled-back reservation retired the source"))
        _ <- run(config,to,_ => IO.unit)
        _ <- Main.resources(config.copy(store=to.settings)).use(_ => IO.unit)
      yield ()
    }.unsafeToFuture()
  }

  transferTest("reusing a rolled-back numeric head cannot complete an unverified artifact") { source =>
    (source,mongo).tupled.use { case ((config,token,_),(to,db,store)) =>
      val runtime = "ponygirls_store"
      val headKey = Filters.eq("_id","head")
      val probeKey = Filters.eq("_id","bump-head")
      val witnessKey = Filters.eq("_id","store-transfer-witness-v1")
      for
        id <- Main.resources(config).use { service =>
          service.accounts.bearer(token).flatMap(identity => service.artifacts.init(identity.get,
            InitUpload("verified name",ArtifactKind.Directory,Visibility.Public,Vector.empty,None,Vector.empty,None,None))).map(_.artifact.id)
        }
        base <- cats.effect.Ref.of[IO,Option[BsonDocument]](None)
        result <- run(config,to,step => step match
          case TransferStep.Piece => IO.blocking(store.read(MongoTransferFixture.finished)).flatMap { finished =>
            IO.whenA(finished)(fixtureDatabase(db)(_.getCollection(runtime,classOf[BsonDocument]).find(headKey).first())
              .flatMap(row => base.set(Some(row))) *> to.bump)
          }
          case TransferStep.Verified =>
            for
              seen <- IO.blocking(store.read(_.head))
              previous <- base.get.map(_.get)
              witness <- fixtureDatabase(db)(database => Option(database.getCollection(Collections.Root,classOf[BsonDocument]).find(witnessKey).first()))
              _ <- IO {
                assert(witness.nonEmpty)
                assertEquals(seen,previous.getInt64("n").getValue + 2)
              }
              // Restore the state before the provisional suffix, without changing the import marker. Reuse its head
              // on a different branch. The fixture also removes any witness in that suffix to test the identity check.
              _ <- fixtureDatabase(db) { database =>
                database.getCollection(Collections.Root,classOf[BsonDocument]).deleteMany(Filters.or(probeKey,witnessKey))
                database.getCollection(runtime,classOf[BsonDocument]).replaceOne(headKey,previous)
                ()
              }
              _ <- IO.blocking(store.write { view =>
                val docs = view.in(Collections.Artifacts)
                val a = MetadataDocuments.artifact(Stored(Collections.Artifacts,docs.get(id).get))
                MetadataDocuments.Artifacts.put(view,MetadataDocuments.artifact(a.copy(name="different unverified name")))
              })
              _ <- to.bump
              reused <- IO.blocking(store.read(_.head))
              _ <- IO(assertEquals(reused,seen))
            yield ()
          case _ => IO.unit).attempt
        _ <- IO(assertEquals(code(result),"transfer-changed"))
        pending <- started(config.copy(store=to.settings))
        _ <- IO(assertEquals(code(pending),"store-importing"))
      yield ()
    }.unsafeToFuture()
  }

private object MongoTransferFixture:
  def finished(view: ponygirls.mongodb.ReadUnit): Boolean =
    view.in(Collections.Root).get("store-transfer-v1").exists(row =>
      ImportMarker.read(Stored(Collections.Root,row).text("value")).progress.finished)
