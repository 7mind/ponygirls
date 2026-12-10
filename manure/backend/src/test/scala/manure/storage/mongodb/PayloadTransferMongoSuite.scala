package manure.storage.mongodb

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import com.mongodb.client.MongoClients
import io.circe.Json
import io.circe.syntax.*
import manure.*
import manure.{api as wire}
import manure.storage.*
import org.bson.BsonDocument
import ponygirls.mongodb.{MongoLimits,MongoStore,Query,TestDatabase}
import ponygirls.runtime.DatabaseWait
import ponygirls.storage.{Files as PayloadFiles,Store}
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class PayloadTransferMongoSuite extends PayloadTransferContract:
  private def owned: Resource[IO,(TestDatabase,MongoStore,MongoStore)] = for
    db <- MongoPayloadLeg.database
    companion = MongoPayloadRows.endpoint(db.endpoint)
    _ <- Resource.onFinalize(onServer(db)(_.getDatabase(companion.database).drop()))
    main <- MongoStore.resource(db.endpoint,MongoLimits.production,"transfer-test")
    payload <- MongoStore.resource(companion,MongoLimits.production,"payload-transfer-test")
  yield (db,main,payload)

  private def onServer[A](db: TestDatabase)(work: com.mongodb.client.MongoClient => A): IO[A] =
    IO.blocking(Using.resource(MongoClients.create(db.server.uri))(work))
  private def section(db: TestDatabase): Json = Map("uri" -> db.endpoint.uri,"database" -> db.name).asJson
  private def opened(store: MongoStore,config: Config): Resource[IO,MongoTransfer] =
    Resource.make(IO(RootLease.processLocal()))(RootDirectories.close).flatMap(root => MongoTransfer.opened(store,config,root))
  private def settings(db: TestDatabase): StoreConfig = StoreConfig.Mongo(db.endpoint,DatabaseWait.defaultBound)

  protected def target: Resource[IO,Target] = owned.map { (db,main,payload) =>
    val head = IO.blocking(Option.when(main.direct.prepared)(main.read(_.head)))
    val projected = ProjectionBoundary(199,n => {
      val prefix = s"dir-$n-"
      if n < 199 then prefix + "x" * (1024 - prefix.length)
      else prefix + "x" * (605 - prefix.length - 27) + "é" * 27
    },ManifestEntry("one-more",true),PayloadLimit("search projection paths",MongoPayloads.MaximumProjectionPathBytes,"bytes"))
    Target(settings(db),opened(main,_),head,IO.blocking(payload.direct.prepared),id => IO.blocking(payload.write { unit =>
      import MongoPayloadRows.*
      val stage = pointers(unit,id).stage.get
      val row = unit.in(Pieces.collection).first(Query(within(filePrefix(stage)))).get
      val bytes = piece(row)
      bytes(0) = (bytes(0) ^ 1).toByte
      Pieces.put(unit,pieceRow(Pieces.stored(row).id,bytes))
    }), (config,token) => MainHttpFixture.configure(config,token)(_.mapObject { json =>
      val database = json("database").get.mapObject(_.add("user",config.database.user.asJson)
        .add("passwordFile",config.database.passwordFile.toString.asJson))
      json.remove("data_dir").remove("native_mode").remove("posix_library").add("files","store".asJson)
        .add("database",database).add("storage","mongodb".asJson).add("mongodb",section(db))
    }).map(_.path),MongoPayloads.MaximumFileBytes,projected)
  }

  test("preparation-only MongoDB is empty for transfer and for filesystem serving") {
    def prepare(db: TestDatabase,main: MongoStore): IO[Unit] = IO.blocking(MongoTransfer.prepareLayout(main)) *> onServer(db) { client =>
      val database = client.getDatabase(db.name)
      val head = Vector(new BsonDocument("_id",new org.bson.BsonString("head"))
        .append("n",new org.bson.BsonInt64(0L)).append("layout",new org.bson.BsonInt32(1)))
      val collections = database.listCollectionNames().into(new java.util.ArrayList[String]()).asScala.toVector
      assert(collections.contains(Collections.Root))
      collections.foreach { name =>
        assert(!name.startsWith("manure_payload_"))
        assertEquals(db.rows(name),if name == "ponygirls_store" then head else Vector.empty)
      }
      val databases = client.listDatabaseNames().into(new java.util.ArrayList[String]()).asScala.toVector
      assert(!databases.contains(MongoPayloadRows.endpoint(db.endpoint).database))
    }
    val postgres = TransferPostgresFixture.sources.last._2
    (postgres,owned,owned).tupled.use { case ((base,token,_),(db,main,_),(fs,fsMain,_)) =>
      val source = stored(base)
      val imported = source.copy(store=settings(db))
      val selected = Store.activation(Store.Mongo) ++ PayloadFiles.activation(source.files)
      val path = "report.txt"
      val bytes = Exact.utf8("verified from a prepared MongoDB target")
      val sha = SecretCodec.sha256(bytes)
      for
        id <- Main.resources(source).use { service => for
          identity <- bearer(service,token)
          upload <- service.artifacts.init(identity,InitUpload("prepared transfer",ArtifactKind.File,Visibility.Public,
            Vector(ManifestEntry(path,false,bytes.length,sha)),None,Vector.empty,None,None))
          _ <- service.artifacts.putChunk(identity,upload.artifact.id,path,0L,bytes,sha)
          ready <- service.artifacts.finish(identity,upload.artifact.id)
        yield ready.id }
        _ <- prepare(db,main)
        before <- opened(main,imported).use(_.state)
        _ <- IO(assertEquals(before,ImportState.Empty))
        _ <- StoreCommands.migrate(imported,selected)
        after <- opened(main,imported).use(_.state)
        _ <- IO(after match
          case ImportState.Present(mark) => assert(mark.complete)
          case _ => fail("expected a verified transfer marker"))
        _ <- Main.resources(imported).use(_.artifacts.openContent(id,path,None,None,None).use { (_,file) =>
          IO.blocking(assertEquals(file.read(0,bytes.length).toVector,bytes.toVector))
        })
        _ <- prepare(fs,fsMain)
        beforeFs <- opened(fsMain,base.copy(store=settings(fs))).use(_.state)
        _ <- IO(assertEquals(beforeFs,ImportState.Empty))
        configured <- MainHttpFixture.configure(base,token)(_.mapObject(_.remove("database")
          .add("storage","mongodb".asJson).add("mongodb",section(fs))))
        _ <- MainHttpFixture.serve(configured) { origin =>
          val requestId = java.util.UUID.randomUUID()
          val envelope = CurrentWire.encode(wire.ClientEnvelope.codecJson,wire.ClientEnvelope(requestId,"1.0.0",wire.Command.Whoami()))
          MainHttpFixture.request(origin,"POST","/api/current",Some(Exact.utf8(envelope.noSpaces)),
            "Content-Type" -> "application/json","Authorization" -> ("Bearer " + token)).map { response =>
            assertEquals(response.status,200)
            assertEquals(CurrentWire.decode(wire.ServerEnvelope.codecJson,response.json).requestId,requestId)
          }
        }
      yield ()
    }.unsafeToFuture()
  }

  check("MongoDB admits its manifest entry ceiling and counts artifacts just over it") { (base,token,to) =>
    val source = stored(base)
    val limit = MongoPayloads.MaximumManifestEntries
    def entries(n: Int) = Vector.tabulate(n)(i => ManifestEntry(s"d-$i",true))
    def seed(c: java.sql.Connection,a: Artifact,count: Int,first: Int): Unit =
      Jdbc.exec(c,"UPDATE manure.artifacts SET manifest_json=?,file_count=? WHERE id=?",
        Exact.utf8(Manifest.encode(entries(count))),count,Exact.utf8(a.id))
      Jdbc.exec(c,"""INSERT INTO manure.payload_entries(version,path_key,path,directory)
        SELECT v.version,sha256(p.path),p.path,true FROM manure.payload_versions v
        CROSS JOIN (SELECT convert_to('d-'||n::text,'UTF8') AS path FROM generate_series(?,?) n) p
        WHERE v.artifact=? AND v.state=0""",first,count-1,a.id)
    for
      artifacts <- Main.resources(source).use(s => bearer(s,token).flatMap(id =>
        Vector("first","second").traverse(start(s,id,_,Vector.empty))))
      _ <- sql(source)(c => artifacts.foreach(seed(c,_,limit,0)))
      at <- transfer(source,to,source.limits)(step => IO.whenA(step == TransferStep.Validated)(IO.raiseError(Interrupted))).attempt
      _ <- IO(assertEquals(at,Left(Interrupted)))
      _ <- sql(source)(c => artifacts.foreach(seed(c,_,limit+1,limit)))
      over <- transfer(source,to,source.limits)(_ => IO(fail("manifest ceiling not enforced"))).attempt
      _ <- IO(assertEquals(failure(over),("transfer-payload-limit",s"manifest entries: 2 affected artifact(s), limit $limit entries")))
      _ <- sql(source)(manure.storage.postgres.PostgresTransfer.requireActive)
      h <- to.head
      _ <- IO(assertEquals(h,None))
    yield ()
  }

  check("MongoDB admits 1,024 receipt slots and refuses a 1,025th required slot") { (base,token,to) =>
    val source = stored(base)
    val limit = MongoPayloads.MaximumArtifactReceipts.toInt
    val sha = SecretCodec.sha256(Array[Byte](0))
    def seed(c: java.sql.Connection,a: Artifact,count: Int,first: Int): Unit =
      val manifest = Vector.tabulate(count)(i => ManifestEntry(s"f-$i",false,1L,sha))
      Jdbc.exec(c,"UPDATE manure.artifacts SET manifest_json=?,file_count=?,total_bytes=?,reserved_bytes=? WHERE id=?",
        Exact.utf8(Manifest.encode(manifest)),count,count,count,Exact.utf8(a.id))
      Jdbc.exec(c,"""INSERT INTO manure.payload_entries(version,path_key,path,directory,size)
        SELECT v.version,sha256(p.path),p.path,false,1 FROM manure.payload_versions v
        CROSS JOIN (SELECT convert_to('f-'||n::text,'UTF8') AS path FROM generate_series(?,?) n) p
        WHERE v.artifact=? AND v.state=0""",first,count-1,a.id)
      Jdbc.exec(c,"""INSERT INTO manure.receipts(artifact_id,path,"offset",length,sha256)
        SELECT ?,convert_to('f-'||n::text,'UTF8'),0,1,? FROM generate_series(?,?) n""",Exact.utf8(a.id),Exact.utf8(sha),first,count-1)
    for
      a <- Main.resources(source).use(s => bearer(s,token).flatMap(start(s,_,"receipt ceiling",Vector.empty)))
      _ <- sql(source)(seed(_,a,limit,0))
      at <- transfer(source,to,source.limits)(step => IO.whenA(step == TransferStep.Validated)(IO.raiseError(Interrupted))).attempt
      _ <- IO(assertEquals(at,Left(Interrupted)))
      _ <- sql(source)(seed(_,a,limit+1,limit))
      over <- transfer(source,to,source.limits)(_ => IO(fail("receipt ceiling not enforced"))).attempt
      _ <- IO(assertEquals(failure(over),("transfer-payload-limit",s"receipt count: 1 affected artifact(s), limit $limit receipts")))
      _ <- sql(source)(manure.storage.postgres.PostgresTransfer.requireActive)
      h <- to.head
      _ <- IO(assertEquals(h,None))
    yield ()
  }

  check("MongoDB rejects a BSON edit document one byte over its ceiling before reservation") { (base,token,to) =>
    val source = stored(base)
    val limit = MongoStore.DocumentBytes
    val limits = source.limits.copy(maxValueBytes=limit,maxValuesBytes=limit,maxEditHistoryBytes=limit.toLong)
    def edit(id: String,n: Int): Edit =
      Edit(id,1L,0.0,None,ValueChange(Vector(ValueEntry("k","\"" + ("x" * n) + "\"")),Vector.empty))
    def seed(c: java.sql.Connection,e: Edit): Unit =
      val entry = e.change.set.head
      val id = Exact.utf8(e.artifactId)
      Jdbc.exec(c,"""INSERT INTO manure.artifact_editing(artifact_id,editable,revision,history_bytes) VALUES(?,true,1,?)
        ON CONFLICT(artifact_id) DO UPDATE SET history_bytes=excluded.history_bytes""",id,EditRules.size(e.change))
      Jdbc.exec(c,"""INSERT INTO manure.artifact_values(artifact_id,key,value) VALUES(?,?,?)
        ON CONFLICT(artifact_id,key) DO UPDATE SET value=excluded.value""",id,Exact.utf8(entry.key),Exact.utf8(entry.json))
      Jdbc.exec(c,"""INSERT INTO manure.artifact_edits(artifact_id,revision,created_at,change) VALUES(?,1,?,?)
        ON CONFLICT(artifact_id,revision) DO UPDATE SET change=excluded.change""",id,Exact.timestamp(e.createdAt),Exact.utf8(EditRules.encode(e.change)))
    for
      a <- Main.resources(source).use { s => for
        identity <- bearer(s,token)
        upload <- start(s,identity,"BSON edit ceiling",Vector.empty)
        ready <- s.artifacts.finish(identity,upload.id)
      yield ready }
      framing = new org.bson.RawBsonDocument(MetadataDocuments.edit(edit(a.id,0)),new org.bson.codecs.BsonDocumentCodec())
        .getByteBuffer.remaining()
      _ <- sql(source)(seed(_,edit(a.id,limit-framing)))
      at <- transfer(source,to,limits)(step => IO.whenA(step == TransferStep.Validated)(IO.raiseError(Interrupted))).attempt
      _ <- IO(assertEquals(at,Left(Interrupted)))
      _ <- sql(source)(seed(_,edit(a.id,limit-framing+1)))
      over <- transfer(source,to,limits)(_ => IO(fail("BSON document ceiling not enforced"))).attempt
      _ <- IO(assertEquals(failure(over),("transfer-payload-limit",s"metadata document size: 1 affected artifact(s), limit $limit BSON bytes")))
      _ <- sql(source)(manure.storage.postgres.PostgresTransfer.requireActive)
      h <- to.head
      companion <- to.payloadTable
      _ <- IO { assertEquals(h,None); assert(!companion) }
    yield ()
  }

  check("MongoDB's metadata page budget includes the cursor and indexes") { (base,token,to) =>
    val source = stored(base)
    val documents = MongoStore.UnitDocuments
    val indexes = MongoStore.UnitIndexEntries
    val most = indexes / MetadataDocuments.Values.entries.toInt
    val limits = source.limits.copy(maxValueKeys=most)
    def values(c: java.sql.Connection,id: String,first: Int,last: Int): Unit = Jdbc.exec(c,"""INSERT INTO
      manure.artifact_values(artifact_id,key,value) SELECT ?,convert_to('k-'||n::text,'UTF8'),convert_to('0','UTF8')
      FROM generate_series(?,?) n""",Exact.utf8(id),first,last)
    val docDetail = s"metadata page documents: 1 affected artifact(s), limit $documents documents"
    val indexDetail = s"metadata page index entries: 1 affected artifact(s), limit $indexes index entries"
    def refused(expected: String): IO[Unit] = transfer(source,to,limits)(_ => IO(fail("metadata page budget not enforced"))).attempt
      .flatMap(result => IO(assertEquals(failure(result),("transfer-payload-limit",expected))))
    for
      a <- Main.resources(source).use { s => for
        identity <- bearer(s,token)
        upload <- start(s,identity,"metadata page ceiling",Vector.empty)
        ready <- s.artifacts.finish(identity,upload.id)
      yield ready }
      _ <- sql(source)(values(_,a.id,1,documents-1))
      at <- transfer(source,to,limits)(step => IO.whenA(step == TransferStep.Validated)(IO.raiseError(Interrupted))).attempt
      _ <- IO(assertEquals(at,Left(Interrupted)))
      _ <- sql(source)(values(_,a.id,documents,documents))
      _ <- refused(docDetail)
      _ <- sql(source)(values(_,a.id,documents+1,most))
      _ <- refused(s"$docDetail; $indexDetail")
      _ <- sql(source)(manure.storage.postgres.PostgresTransfer.requireActive)
      h <- to.head
      _ <- IO(assertEquals(h,None))
    yield ()
  }
