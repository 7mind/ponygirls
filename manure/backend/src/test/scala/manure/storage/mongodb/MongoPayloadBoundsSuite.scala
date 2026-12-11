package manure.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import manure.*
import ponygirls.mongodb.{MongoStore,Query,ServerSuite}
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.util.Using

final class MongoPayloadBoundsSuite extends ServerSuite:
  import MongoPayloadRows.{CandidatePieces,Files as FileRows,Heads,Pieces,Versions,fileId,lengthRow,pointers}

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

  test("the production Mongo store placement admits at most 256 MiB per file and 1,024 receipts per artifact") {
    assertEquals(MongoPayloads.MaximumFileBytes,268435456L)
    assertEquals(MongoPayloads.receiptCapacity(Limits()),1024L)
  }

  database.test("stage admits a file at the scaled bound and installs nothing for one more byte") { db =>
    val bytes = 786432L
    val at = specimen(bytes,"0" * 64)
    val over = specimen(bytes+1,"0" * 64)
    MongoPayloads.guarded(db.store(),Limits(maxFileBytes=bytes,chunkBytes=262144)).use { p => IO.blocking {
      p.stage(at)
      assert(p.structureComplete(at.copy(manifestJson="[]"),false),"the stage at the bound exists")
      assertEquals(intercept[DomainError](p.stage(over)).code,"invalid-manifest")
      assert(!p.structureComplete(over.copy(manifestJson="[]"),false),"no stage exists for the refused file")
      assertEquals(db.rows(Versions.collection).size,1)
    }}.unsafeRunSync()
  }

  database.test("stage refuses the directory whose tiny files overfill the ready projection") { db =>
    val limits = productionChunks.copy(maxRequestBodyBytes=8*1024*1024)
    val words = Vector.tabulate(240)(n => f"$n%03d").mkString("-")
    val entries = Vector.tabulate(6000) { n =>
      val data = if n == 0 then Array[Byte](1) else Array.emptyByteArray
      ManifestEntry(f"$words-$n%04d",false,data.length,SecretCodec.sha256(data))
    }
    val a = specimen(1L,"0" * 64).copy(kind=ArtifactKind.Directory,fileCount=6000,manifestJson=Manifest.encode(entries))
    assertEquals(Manifest.validate(entries,a.kind,limits),1L)
    assert(Exact.utf8(a.manifestJson).length < 8*1024*1024)
    MongoPayloads.guarded(db.store(),limits).use { p => IO.blocking {
      assertEquals(intercept[DomainError](p.stage(a)).code,"invalid-manifest")
      assertEquals(db.rows(Versions.collection).size,0)
    }}.unsafeRunSync()
  }

  database.test("stage limits the number of manifest paths and the aggregate minimum-size receipts") { db =>
    val emptySha = SecretCodec.sha256(Array.emptyByteArray)
    def directory(entries: Vector[ManifestEntry]): Artifact =
      specimen(entries.map(_.size).sum,emptySha).copy(kind=ArtifactKind.Directory,fileCount=entries.size,manifestJson=Manifest.encode(entries))
    val empty = Vector.tabulate(2304)(n => ManifestEntry(s"empty$n",false,0L,emptySha))
    val files = Vector.tabulate(128)(n => ManifestEntry(s"file$n",false,2097152L,"0" * 64))
    MongoPayloads.guarded(db.store(),productionChunks).use { p => IO.blocking {
      p.stage(directory(empty))
      assertEquals(intercept[DomainError](p.stage(directory(empty :+ ManifestEntry("extra",true)))).code,"invalid-manifest")
      p.stage(directory(files))
      val beyond = files.init :+ files.last.copy(size=2097153L)
      assertEquals(intercept[DomainError](p.stage(directory(beyond))).code,"invalid-manifest")
      assertEquals(db.rows(Versions.collection).size,2)
    }}.unsafeRunSync()
  }

  database.test("stage admits exactly sixteen MiB of projected path charges but not the next charge") { db =>
    val emptySha = SecretCodec.sha256(Array.emptyByteArray)
    // 203,000 scalars, 24 of them four-byte UTF-8, plus 256 rows of framing, charge 16,777,216 bytes.
    val entries = Vector.tabulate(256) { n =>
      val count = if n < 248 then 793 else 792
      val wide = if n == 0 then 24 else 0
      ManifestEntry("🧱"*wide + "x"*(count-wide-4) + f"$n%04d",false,0L,emptySha)
    }
    def directory(rows: Vector[ManifestEntry]): Artifact =
      specimen(0L,emptySha).copy(kind=ArtifactKind.Directory,fileCount=rows.size,manifestJson=Manifest.encode(rows))
    MongoPayloads.guarded(db.store(),productionChunks).use { p => IO.blocking {
      p.stage(directory(entries))
      val over = entries.updated(1,entries(1).copy(path="é"+entries(1).path.drop(1)))
      assertEquals(intercept[DomainError](p.stage(directory(over))).code,"invalid-manifest")
      assertEquals(db.rows(Versions.collection).size,1)
    }}.unsafeRunSync()
  }

  database.test("the largest chunk writes sixteen pieces aligned and seventeen unaligned, and one byte over is refused") { db =>
    val fresh = new Array[Byte](chunk)
    val data = Array.fill[Byte](chunk)(7)
    val a = specimen(chunk.toLong+1,SecretCodec.sha256(Array[Byte](0) ++ data))
    val store = db.store()
    MongoPayloads.guarded(store,productionChunks).use { p => IO.blocking {
      def rows = store.read(_.in(CandidatePieces.collection).count(Query.all.filter,None))
      p.write(a,path,0L,fresh)
      assertEquals(rows,16L)
      val before = store.read(_.head)
      p.write(a,path,1L,data)
      assertEquals(store.read(_.head)-before,3L)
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
      for (pieces,units) <- Vector(62 -> 5L,63 -> 6L) do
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
        for rows <- Vector(Pieces,CandidatePieces,FileRows,Versions) do assertEquals(store.read(_.in(rows.collection).count(Query.all.filter,None)),0L)
    }}.unsafeRunSync()
  }

  database.test("length verification checks the entries on both sides of a 128-file page") { db =>
    val store = db.store()
    val byte = Array[Byte](1)
    val entries = Vector.tabulate(129)(n => ManifestEntry(s"folder/$n",false,1L,SecretCodec.sha256(byte)))
    val a = specimen(129L,"0" * 64).copy(kind=ArtifactKind.Directory,fileCount=129,manifestJson=Manifest.encode(entries))
    MongoPayloads.guarded(store,productionChunks).use { p => IO.blocking {
      p.stage(a)
      entries.take(128).foreach(e => p.write(a,e.path,0L,byte))
      val exact = a.copy(manifestJson=Manifest.encode(entries.take(128)))
      assert(p.structureComplete(exact,false))
      assert(!p.structureComplete(a,false))
      p.write(a,entries.last.path,0L,Array[Byte](2))
      assert(p.structureComplete(a,false))
      assert(!p.complete(a,false))
      p.write(a,entries.last.path,0L,byte)
      assert(p.complete(a,false))
    }}.unsafeRunSync()
  }

  database.test("2,048 file lengths fit one cleanup step; 2,049 need two steps before retiring the version") { db =>
    val store = db.store()
    MongoPayloads.guarded(store,productionChunks).use { p => IO.blocking {
      for (count,remainingByStep) <- Vector(2048 -> Vector(0L),2049 -> Vector(1L,0L)) do
        val entries = Vector.tabulate(count)(n => ManifestEntry(s"file$n",false))
          .map(_.copy(sha256=SecretCodec.sha256(Array.emptyByteArray)))
        val a = specimen(0L,SecretCodec.sha256(Array.emptyByteArray))
          .copy(kind=ArtifactKind.Directory,fileCount=count,manifestJson=Manifest.encode(entries))
        p.stage(a)
        // The metadata state after truncating these files to zero, then detaching the stage for collection.
        val version = store.write { unit =>
          val version = pointers(unit,a.id).stage.getOrElse(fail("no staged version"))
          unit.admit(count,count)
          unit.in(FileRows.collection).insertAll(entries.map(e => lengthRow(fileId(version,e.path),0L)))
          Heads.delete(unit,a.id)
          version
        }
        val before = store.read(_.head)
        for remaining <- remainingByStep do
          assert(p.collectStep(a.id,version))
          store.read { unit =>
            assertEquals(unit.in(FileRows.collection).count(Query.all.filter,None),remaining)
            assert(unit.in(Versions.collection).get(version).nonEmpty)
          }
        assert(!p.collectStep(a.id,version))
        store.read { unit =>
          assertEquals(unit.in(Versions.collection).get(version),None)
          assertEquals(unit.head-before,remainingByStep.size.toLong+1L)
        }
    }}.unsafeRunSync()
  }

  database.test("truncation cannot delete a piece when its length update leaves no room; a later pass preserves the prefix") { db =>
    val normal = ServerSuite.Limits.copy(unitDocuments=4,unitIndexEntries=4)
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
      p.cleanupOrphans(Set(a.id))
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

  database.test("an orphan scan saves progress after sixteen work units and resumes against freshly known IDs") { db =>
    val observer = db.store()
    val resource = MongoStore.resource(db.endpoint,ServerSuite.Limits,"manure-payloads-test")
      .flatMap(MongoPayloads.guarded(_,productionChunks))
    val bytes = Array[Byte](1)
    def seed(p: MongoPayloads,n: Int): Vector[Artifact] = Vector.tabulate(n) { i =>
      val a = specimen(1L,SecretCodec.sha256(bytes)).copy(id=f"$i%032x")
      p.stage(a)
      p.write(a,path,0L,bytes)
      a
    }
    def checkpoints: Int = observer.read(_.in(MongoPayloadRows.OrphanScan.collection).count(Query.all.filter,None)).toInt
    resource.use { p => IO.blocking {
      val exact = seed(p,4)
      // A page, twelve units for three file versions, and three units for the version without pieces.
      p.truncateTo(exact.last,path,0L)
      p.cleanupOrphans(Set.empty)
      assertEquals(checkpoints,0)
      assertEquals(db.rows(Versions.collection).size,0)
      val extra = seed(p,5)
      intercept[PayloadExecution.CleanupIncomplete](p.cleanupOrphans(Set.empty))
      assertEquals(checkpoints,1)
      assert(p.structureComplete(extra.last,false))
      extra.last
    }}.flatMap { keep => resource.use { p => IO.blocking {
      p.cleanupOrphans(Set(keep.id))
      assertEquals(checkpoints,0)
      assertEquals(db.rows(Versions.collection).size,1)
      assert(p.complete(keep,false))
    }}}.unsafeRunSync()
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
