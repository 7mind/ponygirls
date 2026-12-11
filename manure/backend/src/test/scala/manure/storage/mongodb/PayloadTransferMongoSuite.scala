package manure.storage.mongodb

import cats.effect.{IO,Ref,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import com.mongodb.client.MongoClients
import io.circe.Json
import io.circe.syntax.*
import manure.*
import manure.{api as wire}
import manure.storage.*
import org.bson.{BsonDocument,RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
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

  protected def target: Resource[IO,Target] = owned.map(targetOn.tupled)

  private def targetOn(db: TestDatabase,main: MongoStore,payload: MongoStore): Target =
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

  private def prepare(db: TestDatabase,main: MongoStore): IO[Unit] = IO.blocking(MongoTransfer.prepareLayout(main)) *> onServer(db) { client =>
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

  TransferPostgresFixture.sources.foreach { (shape,postgres) =>
    test(s"preparation-only MongoDB is empty for transfer and for filesystem serving [$shape]") {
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
      fileLimit = MongoPayloads.MaximumFileBytes
      _ <- sql(source)(c => Jdbc.exec(c,"""UPDATE manure.payload_entries e SET directory=false,size=?
        FROM manure.payload_versions v WHERE v.version=e.version AND v.artifact=? AND e.path=?""",
        fileLimit+1,artifacts.head.id,Exact.utf8(s"d-${limit-1}")))
      tooLong <- transfer(source,to,source.limits)(_ => IO(fail("oversized last entry passed admission"))).attempt
      _ <- IO(assertEquals(failure(tooLong),("transfer-payload-limit",s"file size: 1 affected artifact(s), limit $fileLimit bytes")))
      _ <- sql(source)(c => Jdbc.exec(c,"""UPDATE manure.payload_entries e SET directory=true,size=NULL
        FROM manure.payload_versions v WHERE v.version=e.version AND v.artifact=? AND e.path=?""",
        artifacts.head.id,Exact.utf8(s"d-${limit-1}")))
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

  private def bsonBytes(row: BsonDocument): Long = new RawBsonDocument(row,new BsonDocumentCodec()).getByteBuffer.remaining().toLong

  TransferPostgresFixture.sources.foreach { (shape,postgres) =>
    test(s"MongoDB refuses oversized Extras before reservation and verifies Extras at the byte ceiling [$shape]") {
      (postgres,owned).tupled.use { case ((base,token,_),(db,main,payload)) =>
        val source = stored(base)
        val budget = 1024L
        val to = targetOn(db,main,payload).copy(open = config => Resource.make(IO(RootLease.processLocal()))(RootDirectories.close)
          .flatMap(root => MongoTransfer.opened(main,config,root,budget)))
        val imported = source.copy(store=to.settings)
        def entries(extraBytes: Int): Vector[ValueEntry] = Vector(ValueEntry("a","\"left\""),ValueEntry("b","\"" + ("x" * extraBytes) + "\""))
        def setValues(id: String,n: Int): IO[ArtifactValues] = Main.resources(source).use { service =>
          bearer(service,token).flatMap(service.artifacts.putValues(_,id,ValueChange(entries(n),Vector.empty)))
        }
        for
          made <- Main.resources(source).use { service => for
            who <- bearer(service,token)
            staged <- service.artifacts.init(who,InitUpload("Extras byte ceiling",ArtifactKind.Directory,Visibility.External,
              Vector.empty,None,Vector.empty,None,None))
            ready <- service.artifacts.finish(who,staged.artifact.id)
            _ <- service.artifacts.setEditable(who,ready.id,true)
            _ <- service.artifacts.putValues(who,ready.id,ValueChange(entries(0),Vector.empty))
            overhead <- service.metadata.read { tx =>
              bsonBytes(MetadataDocuments.password(ready.id,tx.externalPassword(ready.id).get)) +
                bsonBytes(MetadataDocuments.editing(tx.editing(ready.id).get)) +
                entries(0).map(e => bsonBytes(MetadataDocuments.value(ready.id,e))).sum
            }
          yield (ready.id,overhead) }
          (id,overhead) = made
          exact = Math.toIntExact(budget-overhead)
          _ <- IO {
            assert(exact > 0)
            val defaults = Limits()
            val widestKey = "🐴" * EditRules.MaxKeyScalars
            val biggestValueFraming = bsonBytes(MetadataDocuments.value(id,ValueEntry(widestKey,"")))
            val production = MongoTransfer.ExtrasBytes
            assertEquals(production,16L * 1024 * 1024)
            assert(defaults.maxValuesBytes + defaults.maxValueKeys * biggestValueFraming + overhead <= production)
            assert(128L * 1024 * 1024 > production)
          }
          _ <- setValues(id,exact+1)
          over <- transfer(source,to,source.limits)(step => IO.whenA(step == TransferStep.Validated)(IO.raiseError(Interrupted))).attempt
          _ <- IO(assertEquals(failure(over),("transfer-payload-limit",s"metadata extras size: 1 affected artifact(s), limit $budget BSON bytes")))
          head <- to.head
          companion <- to.payloadTable
          _ <- IO { assertEquals(head,None); assert(!companion) }
          _ <- sql(source)(manure.storage.postgres.PostgresTransfer.requireActive)
          before <- setValues(id,exact) // the PostgreSQL service can still serve and write
          _ <- transfer(source,to,source.limits)(_ => IO.unit)
          after <- opened(main,imported).use(_.state)
          _ <- IO(after match
            case ImportState.Present(mark) => assert(mark.complete)
            case _ => fail("expected a verified transfer marker"))
          actual <- Main.resources(imported).use(s => bearer(s,token).flatMap(s.artifacts.values(_,id)))
          _ <- IO(assertEquals(actual,before))
        yield ()
      }.unsafeToFuture()
    }
  }

  check("MongoDB rejects a BSON edit document one byte over its ceiling before reservation") { (base,token,to) =>
    val source = stored(base)
    val limit = MongoStore.DocumentBytes
    val limits = source.limits.copy(maxValueBytes=limit,maxValuesBytes=limit,maxEditHistoryBytes=limit.toLong)
    def edit(id: String,n: Int): Edit =
      Edit(id,1L,0.0,None,ValueChange(Vector(ValueEntry("k","\"" + ("x" * n) + "\"")),Vector.empty))
    def seed(c: java.sql.Connection,e: Edit): Unit =
      // Leave the large value in the history only: the current Extras must not mask this document limit.
      val entry = ValueEntry("k","0")
      val latest = ValueChange(Vector(entry),Vector.empty)
      val id = Exact.utf8(e.artifactId)
      Jdbc.exec(c,"""INSERT INTO manure.artifact_editing(artifact_id,editable,revision,history_bytes) VALUES(?,true,2,?)
        ON CONFLICT(artifact_id) DO UPDATE SET history_bytes=excluded.history_bytes""",id,EditRules.size(e.change)+EditRules.size(latest))
      Jdbc.exec(c,"""INSERT INTO manure.artifact_values(artifact_id,key,value) VALUES(?,?,?)
        ON CONFLICT(artifact_id,key) DO UPDATE SET value=excluded.value""",id,Exact.utf8(entry.key),Exact.utf8(entry.json))
      Jdbc.exec(c,"""INSERT INTO manure.artifact_edits(artifact_id,revision,created_at,change) VALUES(?,1,?,?),(?,2,?,?)
        ON CONFLICT(artifact_id,revision) DO UPDATE SET change=excluded.change""",id,Exact.timestamp(e.createdAt),Exact.utf8(EditRules.encode(e.change)),
        id,Exact.timestamp(e.createdAt),Exact.utf8(EditRules.encode(latest)))
    for
      a <- Main.resources(source).use { s => for
        identity <- bearer(s,token)
        upload <- start(s,identity,"BSON edit ceiling",Vector.empty)
        ready <- s.artifacts.finish(identity,upload.id)
      yield ready }
      framing = Math.toIntExact(bsonBytes(MetadataDocuments.edit(edit(a.id,0))))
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
    val tailDoc = s"deletion tail documents: 1 affected artifact(s), limit $documents documents"
    val tailIndex = s"deletion tail index entries: 1 affected artifact(s), limit $indexes index entries"
    val pageDoc = s"metadata page documents: 1 affected artifact(s), limit $documents documents"
    val pageIndex = s"metadata page index entries: 1 affected artifact(s), limit $indexes index entries"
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
      _ <- refused(s"$tailDoc; $pageDoc")
      _ <- sql(source)(values(_,a.id,documents+1,most))
      _ <- refused(s"$tailDoc; $tailIndex; $pageDoc; $pageIndex")
      _ <- sql(source)(manure.storage.postgres.PostgresTransfer.requireActive)
      h <- to.head
      _ <- IO(assertEquals(h,None))
    yield ()
  }

  TransferPostgresFixture.sources.foreach { (shape,postgres) =>
    test(s"an Extras page and deletion tail at the document ceiling copy and delete [$shape]") {
      (postgres,owned).tupled.use { case ((base,token,_),(db,main,payload)) =>
        val source = stored(base)
        val count = MongoStore.UnitDocuments - 2 // editing row plus cursor in copy, editing row plus artifact in delete
        val limits = source.limits.copy(maxValueKeys=count)
        val to = targetOn(db,main,payload)
        val imported = source.copy(store=to.settings,limits=limits)
        for
          a <- Main.resources(source).use { service => for
            id <- bearer(service,token)
            upload <- start(service,id,"Extras boundary",Vector.empty)
            ready <- service.artifacts.finish(id,upload.id)
            _ <- service.artifacts.setEditable(id,ready.id,true)
          yield ready }
          _ <- sql(source)(c => Jdbc.exec(c,"""INSERT INTO manure.artifact_values(artifact_id,key,value)
            SELECT ?,convert_to('k-'||n::text,'UTF8'),convert_to('0','UTF8') FROM generate_series(1,?) n""",Exact.utf8(a.id),count))
          insertBaseline <- Ref.of[IO,Option[Long]](None)
          observed <- Ref.of[IO,Option[Long]](None)
          _ <- opened(main,imported).use { out => transfer(source,to,limits) { step =>
            IO.whenA(step == TransferStep.Piece)(out.state.flatMap {
              case ImportState.Present(mark) if mark.progress.kind == TransferKind.Extras.ordinal =>
                IO.blocking(db.ran("insert")).flatMap { now => mark.progress.after match
                  case None => insertBaseline.set(Some(now))
                  case Some(_) => insertBaseline.get.flatMap(before => observed.set(Some(now-before.get)))
                }
              case _ => IO.unit
            })
          }}
          inserts <- observed.get
          _ <- IO(assertEquals(inserts,Some(2L))) // one editing insert and one batch of the short values
          _ <- Main.resources(imported).use { service => for
            id <- bearer(service,token)
            values <- service.metadata.read(_.values(a.id))
            _ <- IO(assertEquals(values.size,count))
            _ <- service.artifacts.delete(id,a.id)
          yield () }
          _ <- Main.resources(imported).use(s => bearer(s,token).flatMap(s.artifacts.info(_,a.id)).attempt
            .flatMap(result => IO(assertEquals(failure(result)._1,"not-found"))))
        yield ()
      }.unsafeToFuture()
    }
  }

  check("MongoDB counts the non-pageable deletion tail, including edits and the artifact") { (base,token,to) =>
    val source = stored(base)
    val limit = MongoStore.UnitDocuments
    val atLimit = limit - 3 // one value, editing row and artifact alongside the edits
    val limits = source.limits.copy(maxEdits=atLimit+1,maxValueKeys=1)
    def history(c: java.sql.Connection,id: String,first: Int,last: Int): Unit =
      val key = Exact.utf8(id)
      val zero = ValueChange(Vector(ValueEntry("k","0")),Vector.empty)
      val one = ValueChange(Vector(ValueEntry("k","1")),Vector.empty)
      Jdbc.exec(c,"""INSERT INTO manure.artifact_values(artifact_id,key,value) VALUES(?,?,?)
        ON CONFLICT(artifact_id,key) DO UPDATE SET value=excluded.value""",key,Exact.utf8("k"),Exact.utf8((last % 2).toString))
      Jdbc.exec(c,"""INSERT INTO manure.artifact_editing(artifact_id,editable,revision,history_bytes) VALUES(?,true,?,?)
        ON CONFLICT(artifact_id) DO UPDATE SET revision=excluded.revision,history_bytes=excluded.history_bytes""",
        key,last,last * EditRules.size(zero))
      Jdbc.exec(c,"""INSERT INTO manure.artifact_edits(artifact_id,revision,created_at,change)
        SELECT ?,n,?,CASE WHEN n % 2 = 0 THEN ? ELSE ? END FROM generate_series(?,?) n""",
        key,Exact.timestamp(0.0),Exact.utf8(EditRules.encode(zero)),Exact.utf8(EditRules.encode(one)),first,last)
    for
      artifacts <- Main.resources(source).use { s => for
        identity <- bearer(s,token)
        ready <- Vector("first","second").traverse(name => start(s,identity,name,Vector.empty).flatMap(a => s.artifacts.finish(identity,a.id)))
      yield ready }
      _ <- sql(source)(c => artifacts.foreach(a => history(c,a.id,1,atLimit)))
      at <- transfer(source,to,limits)(step => IO.whenA(step == TransferStep.Validated)(IO.raiseError(Interrupted))).attempt
      _ <- IO(assertEquals(at,Left(Interrupted)))
      _ <- sql(source)(c => artifacts.foreach(a => history(c,a.id,atLimit+1,atLimit+1)))
      over <- transfer(source,to,limits)(step => IO.whenA(step == TransferStep.Validated)(IO.raiseError(Interrupted))).attempt
      _ <- IO(assertEquals(failure(over),("transfer-payload-limit",s"deletion tail documents: 2 affected artifact(s), limit $limit documents")))
      _ <- sql(source)(manure.storage.postgres.PostgresTransfer.requireActive)
      h <- to.head
      companion <- to.payloadTable
      _ <- IO { assertEquals(h,None); assert(!companion) }
    yield ()
  }
