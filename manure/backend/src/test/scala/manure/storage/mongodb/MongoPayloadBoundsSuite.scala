package manure.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import manure.*
import ponygirls.mongodb.{MongoStore,Query,ServerSuite}
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.util.Using

final class MongoPayloadBoundsSuite extends ServerSuite:
  import MongoPayloadRows.{Files as FileRows,Pieces,Versions}

  private val block = 256 * 1024
  private val chunk = 4 * 1024 * 1024
  private val productionChunks = Limits(chunkBytes=chunk)
  private val now = 1700000000.125
  private val path = "specimen"
  private def specimen(size: Long,sha: String): Artifact =
    val entries = Vector(ManifestEntry(path,false,size,sha))
    Artifact(SecretCodec.artifactId(),"payload",ArtifactKind.File,Visibility.Public,"owner","token-id",
      Exact.displayTime(now),now,None,None,UploadState.Uploading,size,entries.size,size,None,now,
      Manifest.encode(entries),Vector.empty,None,None)
  private def receipt(a: Artifact,offset: Long,bytes: Array[Byte]): Receipt =
    Receipt(a.id,path,offset,bytes.length,SecretCodec.sha256(bytes))

  database.test("the largest chunk writes sixteen pieces aligned and seventeen unaligned, and one byte over is refused") { db =>
    val fresh = new Array[Byte](chunk)
    val data = Array.fill[Byte](chunk)(7)
    val a = specimen(chunk.toLong+1,SecretCodec.sha256(Array[Byte](0) ++ data))
    val store = db.store()
    MongoPayloads.guarded(store,productionChunks).use { p => IO.blocking {
      def rows = store.read(_.in(Pieces.collection).count(Query.all.filter,None))
      p.write(a,path,0L,fresh)
      assertEquals(rows,16L)
      val before = store.read(_.head)
      p.write(a,path,1L,data)
      assertEquals(store.read(_.head)-before,1L)
      assertEquals(rows,17L)
      intercept[IllegalArgumentException](p.write(a,path,0L,new Array[Byte](chunk+1)))
      assert(p.complete(a,false))
      p.publish(a,NoFaults.apply)
      Using.resource(p.open(a,path)) { opened =>
        assertEquals(opened.read(block-1L,3).toVector,Vector[Byte](7,7,7))
        assertEquals(opened.read(0L,chunk+1).toVector,(Array[Byte](0) ++ data).toVector)
      }
    }}.unsafeRunSync()
  }

  database.test("an eight MiB topology is admitted; one more byte is refused without a stage") { db =>
    val original = specimen(0,SecretCodec.sha256(Array.emptyByteArray))
    val json = original.manifestJson
    val at = original.copy(manifestJson=json + " " * (8 * 1024 * 1024 - json.length))
    val over = at.copy(id=SecretCodec.artifactId(),manifestJson=at.manifestJson+" ")
    MongoPayloads.guarded(db.store(),productionChunks).use { p => IO.blocking {
      p.stage(at)
      assert(p.structureComplete(at,false))
      assertEquals(intercept[DomainError](p.stage(over)).code,"invalid-manifest")
      assert(!p.structureComplete(over,false))
    }}.unsafeRunSync()
  }

  database.test("sixty-two full pieces fit a deletion unit; sixty-three take two, before the file and version are removed") { db =>
    val store = db.store()
    MongoPayloads.guarded(store,productionChunks).use { p => IO.blocking {
      for (pieces,units) <- Vector(62 -> 4L,63 -> 5L) do
        val size = block.toLong * pieces
        val a = specimen(size,"0" * 64)
        p.stage(a)
        var offset = 0L
        while offset < size do
          val bytes = new Array[Byte](math.min(chunk.toLong,size-offset).toInt)
          p.write(a,path,offset,bytes)
          offset += bytes.length
        val before = store.read(_.head)
        p.cleanup(a)
        assertEquals(store.read(_.head)-before,units)
        for rows <- Vector(Pieces,FileRows,Versions) do assertEquals(store.read(_.in(rows.collection).count(Query.all.filter,None)),0L)
    }}.unsafeRunSync()
  }

  database.test("truncation cannot delete a piece when its length update leaves no room; a later pass preserves the prefix") { db =>
    val normal = ServerSuite.Limits.copy(unitDocuments=2,unitIndexEntries=2)
    val cramped = normal.copy(unitDocuments=1,unitIndexEntries=1)
    val a = specimen(3L * block,"0" * 64)
    val data = Array.fill[Byte](block)(5)
    val at = receipt(a,0L,data)
    val tail = receipt(a,2L * block,data)
    def run(bounds: ponygirls.mongodb.MongoLimits)(work: MongoPayloads => Unit): IO[Unit] =
      MongoStore.resource(db.endpoint,bounds,"manure-payloads-test").flatMap(MongoPayloads.guarded(_,productionChunks))
        .use(p => IO.blocking(work(p)))
    (run(normal) { p =>
      p.stage(a)
      (0L until a.totalBytes by block.toLong).foreach(p.write(a,path,_,data))
    } *> run(cramped) { p =>
      val error = intercept[StorageFailure](p.truncateTo(a,path,block.toLong))
      assertEquals(StorageFailure.classOf(error),Some(StorageFailureClass.UnitTooLarge))
      assert(p.receiptValid(a,tail))
    } *> run(normal) { p =>
      p.truncateTo(a,path,block.toLong)
      assert(p.receiptValid(a,at))
      assert(!p.receiptValid(a,tail))
      p.write(a,path,2L * block,data)
      assert(p.receiptValid(a,receipt(a,block.toLong,new Array[Byte](block))))
    }).unsafeRunSync()
  }

  database.test("a detached version survives deletion while pinned and an orphan pass collects it only after close") { db =>
    val store = db.store()
    MongoPayloads.guarded(store,productionChunks).use { p => IO.blocking {
      val data = Array[Byte](1,2,3)
      val a = specimen(data.length,SecretCodec.sha256(data))
      p.write(a,path,0L,data)
      p.publish(a,NoFaults.apply)
      def pieces = store.read(_.in(Pieces.collection).count(Query.all.filter,None))
      Using.resource(p.open(a,path)) { opened =>
        p.cleanup(a)
        assert(!p.structureComplete(a,true))
        p.cleanupOrphans(Set.empty)
        assertEquals(pieces,1L)
        assertEquals(opened.read(1L,2).toVector,Vector[Byte](2,3))
      }
      p.cleanupOrphans(Set.empty)
      assertEquals(pieces,0L)
    }}.unsafeRunSync()
  }

  database.test("an orphan scan goes past a full key page") { db =>
    val store = db.store()
    MongoPayloads.guarded(store,productionChunks).use { p => IO.blocking {
      val a = specimen(0,SecretCodec.sha256(Array.emptyByteArray))
      val ids = Vector.tabulate(129)(n => f"$n%032x")
      ids.foreach(id => p.stage(a.copy(id=id)))
      p.cleanupOrphans(ids.take(128).toSet)
      assertEquals(store.read(_.in(Versions.collection).count(Query.all.filter,None)),128L)
      assert(!p.structureComplete(a.copy(id=ids.last),false))
    }}.unsafeRunSync()
  }

  database.test("closing a crashed writer's client does not release its durable claim") { db =>
    val resource = MongoStore.resource(db.endpoint,ServerSuite.Limits,"manure-payloads-test")
      .flatMap(MongoPayloads.guarded(_,productionChunks))
    val abandoned = MongoStore.resource(db.endpoint,ServerSuite.Limits,"manure-payloads-crashed-test")
      .use(store => MongoPayloads.guarded(store,productionChunks).allocated.void)
    (abandoned *> resource.use(_ => IO.unit).attempt.map { result =>
      result match
        case Left(error: DomainError) => assertEquals(error.code,"payload-store-locked")
        case Left(error) => throw error
        case Right(_) => fail("started despite an abandoned claim")
    }).unsafeRunSync()
  }
