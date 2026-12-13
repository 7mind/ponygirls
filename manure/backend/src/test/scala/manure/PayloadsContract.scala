package manure

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import io.circe.parser.parse
import java.io.IOException
import java.nio.file.{Files,Path}
import scala.util.{Failure,Success,Try,Using}

object PayloadsContract:
  // Legs use these adapter limits; 256 KiB is the smallest upload chunk Manure accepts.
  val limits = Limits(chunkBytes=256 * 1024)

  trait Leg:
    def resource: Resource[IO,Payloads]

  /** Owns one backing store; the inner resource can close and reopen its payload adapter. */
  trait Persistent extends Leg:
    def owned: Resource[IO,Resource[IO,Payloads]]
    final def resource: Resource[IO,Payloads] = owned.flatMap(identity)

  /** A leg with physical namespace entries and the file-system publication fault windows. */
  trait Filesystem extends Persistent:
    def directory: Resource[IO,Path]
    def at(root: Path): Resource[IO,Payloads]
    final def owned: Resource[IO,Resource[IO,Payloads]] = directory.map(at)

abstract class PayloadsContract(leg: PayloadsContract.Leg) extends munit.FunSuite:
  import PayloadsContract.*

  private val directory = "資料"
  private val filePath = s"$directory/nested/file.txt"
  private val emptyPath = s"$directory/empty/file.txt"
  private val emptyDirectory = s"$directory/empty-directory"
  private val first = Array.tabulate(limits.chunkBytes)(_.toByte)
  private val tailOffset = limits.chunkBytes.toLong
  private val last = Exact.utf8("end")
  private val bytes = first ++ last
  private val middle = 2L
  private val block = 3
  private val readBlockBytes = 64 * 1024
  private val badBytes = Exact.utf8("bad")
  private val now = 1700000000.125

  private def artifact(entries: Vector[ManifestEntry]): Artifact =
    val total = Manifest.validate(entries,ArtifactKind.Directory,limits)
    Artifact(SecretCodec.artifactId(),"payload-contract",ArtifactKind.Directory,Visibility.Public,"owner","token-id",
      Exact.displayTime(now),now,None,None,UploadState.Uploading,total,entries.size,total,None,now,
      Manifest.encode(entries),Vector.empty,None,None)
  private def file(path: String, data: Array[Byte]): ManifestEntry =
    ManifestEntry(path,false,data.length,SecretCodec.sha256(data))
  private def specimen(): Artifact = artifact(Vector(file(filePath,bytes)))
  private def emptyTree(): Artifact = artifact(Vector(ManifestEntry(emptyDirectory,true),file(emptyPath,Array.emptyByteArray)))
  private def receipt(a: Artifact, offset: Long, data: Array[Byte]): Receipt =
    Receipt(a.id,filePath,offset,data.length,SecretCodec.sha256(data))
  private def run(body: Payloads => Unit): Unit =
    leg.resource.use(p => IO.blocking { p.initialize(); body(p) }).unsafeRunSync()
  private def writeChunk(p: Payloads, a: Artifact, offset: Long, data: Array[Byte]): Unit =
    val size = a.manifest.find(_.path == filePath).getOrElse(fail(s"missing fixture file $filePath")).size
    UploadRules.chunk(size,offset,data.length,limits)
    p.write(a,filePath,offset,data)
  private def stageFull(p: Payloads, a: Artifact): Unit =
    p.stage(a); p.sidecar(a)
    writeChunk(p,a,0,first); writeChunk(p,a,tailOffset,last)
  private def publish(p: Payloads, a: Artifact): Artifact =
    p.publish(a.copy(state=UploadState.Publishing),NoFaults.apply)
    a.copy(state=UploadState.Ready)
  private def bytesOf(opened: OpenedPayload): Vector[Byte] =
    val size = opened.size()
    Iterator.iterate(0L)(_ + readBlockBytes).takeWhile(_ < size).flatMap { offset =>
      opened.read(offset,math.min(readBlockBytes.toLong,size-offset).toInt)
    }.toVector
  private def contents(p: Payloads, a: Artifact): Vector[Byte] =
    Using.resource(p.open(a,filePath))(bytesOf)
  private def refusesOpen(p: Payloads, a: Artifact, path: String): Unit =
    val result = Try(p.open(a,path))
    result.foreach(_.close())
    assert(result.isFailure,s"opened $path")
  private def unavailableOpen(p: Payloads, a: Artifact, path: String): Unit =
    Try(p.open(a,path)) match
      case Failure(_: IOException) => () // The file route maps I/O errors to unavailable.
      case Failure(error: DomainError) => assertEquals(error.code,"unavailable")
      case Failure(error) => throw error
      case Success(opened) => opened.close(); fail(s"opened $path")

  test("initialize prepares namespaces and preserves staged and live content when repeated") { run { p =>
    val staged = specimen()
    val live = specimen()
    stageFull(p,staged); stageFull(p,live); publish(p,live)
    p.initialize()
    assert(p.complete(staged,false))
    assert(p.complete(live,true))
  }}
  test("stage supplies nested directories and empty files but does not publish them") { run { p =>
    val a = emptyTree()
    assert(!p.structureComplete(a,false))
    p.stage(a)
    assert(p.structureComplete(a,false))
    assert(p.complete(a,false))
    assert(!p.complete(a,true))
    val ready = publish(p,a)
    Using.resource(p.open(ready,emptyPath)) { opened =>
      assertEquals(opened.size(),0L)
      assertEquals(opened.read(0,block).toVector,Vector.empty[Byte])
    }
  }}
  test("restaging preserves an incomplete upload and leaves live content alone") { run { p =>
    val staged = specimen()
    val live = specimen()
    p.stage(staged); p.sidecar(staged); writeChunk(p,staged,0,first)
    stageFull(p,live)
    val ready = publish(p,live)
    val kept = receipt(staged,0,first)
    assert(!p.structureComplete(staged,false))
    assert(p.receiptValid(staged,kept))
    p.stage(staged)
    assert(p.receiptValid(staged,kept))
    assert(!p.structureComplete(staged,false))
    assertEquals(contents(p,ready),bytes.toVector)
  }}
  test("out-of-order writes use aligned offsets and zero-fill a gap") { run { p =>
    val a = specimen()
    val tail = receipt(a,tailOffset,last)
    p.stage(a)
    writeChunk(p,a,tailOffset,last)
    assert(p.receiptValid(a,receipt(a,0,new Array[Byte](limits.chunkBytes))))
    assert(p.receiptValid(a,tail))
    assert(p.structureComplete(a,false))
    assert(!p.complete(a,false))
    writeChunk(p,a,0,first)
    assert(p.receiptValid(a,tail))
    assert(p.complete(a,false))
    assertEquals(contents(p,publish(p,a)),bytes.toVector)
  }}
  test("rewriting one whole chunk leaves its neighbours intact") { run { p =>
    val middleChunk = Array.fill(limits.chunkBytes)('m'.toByte)
    val firstAttempt = Array.fill(limits.chunkBytes)('x'.toByte)
    val rightOffset = tailOffset + middleChunk.length
    val a = artifact(Vector(file(filePath,first ++ middleChunk ++ last)))
    val left = receipt(a,0,first)
    val right = receipt(a,rightOffset,last)
    p.stage(a)
    writeChunk(p,a,0,first); writeChunk(p,a,rightOffset,last)
    // Bytes can survive a failed receipt commit and be replaced by the next put at that offset.
    writeChunk(p,a,tailOffset,firstAttempt)
    assert(p.receiptValid(a,receipt(a,tailOffset,firstAttempt)))
    assert(!p.complete(a,false))
    writeChunk(p,a,tailOffset,middleChunk)
    assert(p.receiptValid(a,left))
    assert(p.receiptValid(a,right))
    assert(p.receiptValid(a,receipt(a,tailOffset,middleChunk)))
    assert(p.complete(a,false))
  }}
  test("a matching logical zero gap can be published with only the final range written") { run { p =>
    val gap = new Array[Byte](limits.chunkBytes)
    val expected = gap ++ last
    val a = artifact(Vector(file(filePath,expected)))
    val tail = receipt(a,tailOffset,last)
    p.stage(a)
    writeChunk(p,a,tailOffset,last)
    p.stage(a)
    p.truncateTo(a,filePath,tail.offset + tail.length)
    assert(p.receiptValid(a,tail))
    assert(p.complete(a,false))
    Using.resource(p.open(publish(p,a),filePath)) { opened =>
      assertEquals(opened.size(),expected.length.toLong)
      assertEquals(bytesOf(opened),expected.toVector)
    }
  }}
  test("receipt validity requires staged bytes at the exact offset, length and digest") { run { p =>
    val a = specimen()
    val r = receipt(a,tailOffset,last)
    p.stage(a)
    assert(!p.receiptValid(a,r))
    writeChunk(p,a,tailOffset,last)
    assert(p.receiptValid(a,r))
    assert(!p.receiptValid(a,r.copy(offset=r.offset + 1)))
    assert(!p.receiptValid(a,r.copy(offset=0)))
    assert(!p.receiptValid(a,r.copy(sha256=SecretCodec.sha256(badBytes))))
    assert(!p.receiptValid(a,r.copy(offset = -1)))
    assert(!p.receiptValid(a,r.copy(length=0)))
    assert(!p.receiptValid(a,r.copy(length=limits.chunkBytes.toLong + 1)))
    val other = specimen()
    p.stage(other); writeChunk(p,other,tailOffset,badBytes)
    assert(!p.receiptValid(other,r.copy(artifactId=other.id)))
    writeChunk(p,a,0,first)
    publish(p,a)
    assert(!p.receiptValid(a,r),"a live file is not a staged receipt")
  }}
  test("truncate preserves the receipted prefix, removes the tail, and never creates or extends a file") { run { p =>
    val a = specimen()
    p.stage(a)
    p.truncateTo(a,filePath,bytes.length)
    assert(!p.structureComplete(a,false))
    writeChunk(p,a,0,first)
    p.truncateTo(a,filePath,bytes.length)
    assert(!p.structureComplete(a,false))
    val kept = receipt(a,0,first)
    val tail = receipt(a,tailOffset,last)
    writeChunk(p,a,tailOffset,last)
    assert(p.receiptValid(a,tail))
    p.truncateTo(a,filePath,tailOffset); p.truncateTo(a,filePath,tailOffset)
    assert(p.receiptValid(a,kept))
    assert(!p.receiptValid(a,tail))
    assert(!p.structureComplete(a,false))
    p.truncateTo(a,filePath,0)
    assert(!p.receiptValid(a,kept))
  }}
  test("structure checks existence and exact length; completeness additionally checks digest") { run { p =>
    val a = specimen()
    p.stage(a)
    assert(!p.structureComplete(a,false))
    assert(!p.complete(a,false))
    writeChunk(p,a,0,first)
    assert(!p.structureComplete(a,false))
    writeChunk(p,a,tailOffset,badBytes)
    assert(p.structureComplete(a,false))
    assert(!p.complete(a,false))
    writeChunk(p,a,tailOffset,last)
    assert(p.complete(a,false))
    assert(!p.structureComplete(a,true))
    assert(!p.complete(a,true))
  }}
  test("publication moves the complete tree from staged to readable live content") { run { p =>
    val a = specimen()
    stageFull(p,a)
    val staged = receipt(a,0,first)
    assert(p.receiptValid(a,staged))
    val ready = publish(p,a)
    assert(!p.receiptValid(a,staged))
    assert(!p.structureComplete(a,false))
    assert(!p.complete(a,false))
    assert(p.structureComplete(a,true))
    assert(p.complete(a,true))
    assertEquals(contents(p,ready),bytes.toVector)
  }}
  test("forceLive preserves the verified live tree without recreating the stage") { run { p =>
    val a = specimen()
    stageFull(p,a)
    val ready = publish(p,a)
    val pending = a.copy(state=UploadState.Publishing)
    p.forceLive(pending,NoFaults.apply); p.forceLive(pending,NoFaults.apply)
    assert(!p.structureComplete(a,false))
    assert(p.complete(a,true))
    assertEquals(contents(p,ready),bytes.toVector)
  }}
  test("cleanupStage is repeatable and keeps the live tree") { run { p =>
    val a = emptyTree()
    p.stage(a); p.sidecar(a)
    val ready = publish(p,a)
    p.cleanupStage(ready); p.cleanupStage(ready)
    assert(!p.complete(a,false))
    assert(p.complete(a,true))
  }}
  test("cleanup is repeatable and removes staged or live content only for the deleted id") { run { p =>
    val staged = emptyTree()
    val live = emptyTree()
    val other = emptyTree()
    p.stage(staged); p.stage(live); p.stage(other)
    val ready = publish(p,live)
    p.cleanup(staged); p.cleanup(staged)
    p.cleanup(ready); p.cleanup(ready)
    assert(!p.complete(staged,false))
    assert(!p.complete(live,true))
    assert(p.complete(other,false))
  }}
  test("orphan cleanup discards unknown live and staged ids, preserves known ids and can be repeated") { run { p =>
    val keptStage = emptyTree(); val lostStage = emptyTree()
    val keptLive = emptyTree(); val lostLive = emptyTree()
    Vector(keptStage,lostStage,keptLive,lostLive).foreach { a => p.stage(a); p.sidecar(a) }
    publish(p,keptLive); publish(p,lostLive)
    val known = Set(keptStage.id,keptLive.id)
    p.cleanupOrphans(known); p.cleanupOrphans(known)
    assert(p.complete(keptStage,false))
    assert(p.complete(keptLive,true))
    assert(!p.complete(lostStage,false))
    assert(!p.complete(lostLive,true))
  }}
  test("open distinguishes missing live bytes from an unlisted path") { run { p =>
    val ready = specimen().copy(state=UploadState.Ready)
    unavailableOpen(p,ready,filePath)
    assertEquals(intercept[DomainError](Using.resource(p.open(ready,emptyPath))(_ => ())).code,"not-found")
  }}
  test("open rejects invalid and unlisted paths and manifest directories") { run { p =>
    val a = emptyTree()
    p.stage(a)
    val ready = publish(p,a)
    assertEquals(intercept[DomainError](p.open(ready,"../escape")).code,"invalid-path")
    assertEquals(intercept[DomainError](p.open(ready,filePath)).code,"not-found")
    assertEquals(intercept[DomainError](p.open(ready,emptyDirectory)).code,"not-found")
  }}
  test("an open handle reads bounded byte ranges, including zero-length reads and EOF") { run { p =>
    val a = specimen()
    stageFull(p,a)
    Using.resource(p.open(publish(p,a),filePath)) { opened =>
      assertEquals(opened.size(),bytes.length.toLong)
      assertEquals(opened.read(tailOffset,block + 1).toVector,last.toVector)
      assertEquals(opened.read(middle,block).toVector,bytes.slice(middle.toInt,middle.toInt + block).toVector)
      assertEquals(opened.read(0,0).toVector,Vector.empty[Byte])
      assertEquals(opened.read(bytes.length,block).toVector,Vector.empty[Byte])
      assertEquals(opened.read(bytes.length.toLong + 1,block).toVector,Vector.empty[Byte])
    }
  }}
  test("an open handle keeps the opened bytes despite deletion, until its repeatable close") { run { p =>
    val a = specimen()
    stageFull(p,a)
    val ready = publish(p,a)
    val opened = p.open(ready,filePath)
    try
      p.cleanup(ready)
      assert(!p.complete(ready,true))
      assertEquals(opened.size(),bytes.length.toLong)
      assertEquals(bytesOf(opened),bytes.toVector)
    finally opened.close()
    opened.close()
    intercept[Exception](opened.size())
    intercept[Exception](opened.read(0,block))
  }}

  leg match
    case persistent: Persistent => persistenceCases(persistent)
    case _ => ()
  leg match
    case fs: Filesystem => filesystemCases(fs)
    case _ => ()

  private def persistenceCases(persistent: Persistent): Unit =
    test("persistent: reopening preserves staged ranges and a publication without a ready mark") {
      val staged = specimen()
      val a = specimen()
      val pending = a.copy(state=UploadState.Publishing)
      val kept = receipt(staged,0,first)
      val promoted = receipt(a,0,first)
      persistent.owned.use { open =>
        open.use(p => IO.blocking {
          p.initialize()
          p.stage(staged); p.sidecar(staged); writeChunk(p,staged,0,first)
          stageFull(p,a)
          p.publish(pending,NoFaults.apply)
        }) *> open.use(p => IO.blocking {
          p.initialize()
          assert(p.receiptValid(staged,kept))
          assert(!p.structureComplete(staged,false))
          assert(p.complete(pending,true))
          assert(!p.structureComplete(pending,false))
          assert(!p.receiptValid(pending,promoted))
          p.forceLive(pending,NoFaults.apply)
          assertEquals(contents(p,pending.copy(state=UploadState.Ready)),bytes.toVector)
        })
      }.unsafeRunSync()
    }

  private def filesystemCases(fs: Filesystem): Unit =
    def onDisk(body: (Payloads,Path) => Unit): Unit = fs.directory.use { path =>
      fs.at(path).use(p => IO.blocking { p.initialize(); body(p,path) })
    }.unsafeRunSync()
    test("file system: an unaligned fragment overwrites only its own bytes") { onDisk { (p,_) =>
      val a = specimen()
      stageFull(p,a)
      // FilesystemPayloads implements byte-offset writes even for fragments UploadRules rejects.
      val expected = first.clone()
      Array.copy(badBytes,0,expected,middle.toInt,badBytes.length)
      p.write(a,filePath,middle,badBytes)
      assert(p.receiptValid(a,receipt(a,0,expected)))
      assert(p.receiptValid(a,receipt(a,tailOffset,last)))
    }}
    test("file system: init record is private and staging cleanup removes its record and temp") { onDisk { (p,root) =>
      val a = emptyTree()
      val staging = root.resolve("staging")
      val sidecar = staging.resolve(a.id + ".json")
      val temporary = staging.resolve(a.id + ".tmp")
      p.stage(a); p.sidecar(a)
      Files.writeString(temporary,"interrupted record")
      p.sidecar(a)
      assert(!Files.exists(temporary))
      val record = parse(Files.readString(sidecar)).fold(throw _,identity)
      val manifest = parse(a.manifestJson).fold(throw _,identity)
      assertEquals(record.asObject.get.keys.toSet,Set("artifact_id","owner","token","activity","manifest"))
      assertEquals(record.hcursor.get[String]("artifact_id").toOption,Some(a.id))
      assertEquals(record.hcursor.get[String]("owner").toOption,Some(a.createdByUser))
      assertEquals(record.hcursor.get[String]("token").toOption,Some(a.createdByToken))
      assertEquals(record.hcursor.get[Double]("activity").toOption,Some(a.lastActivityAt))
      assertEquals(record.hcursor.downField("manifest").focus,Some(manifest))
      val ready = publish(p,a)
      assert(Files.exists(sidecar))
      Files.writeString(temporary,"interrupted record")
      p.cleanupStage(ready)
      assert(!Files.exists(sidecar) && !Files.exists(temporary) && !Files.exists(staging.resolve(a.id)))
      assert(p.complete(a,true))
    }}
    test("file system: orphan pass retains known records and removes abandoned records and temps") { onDisk { (p,root) =>
      val known = emptyTree()
      val orphan = emptyTree()
      for a <- Vector(known,orphan) do
        p.stage(a); p.sidecar(a)
        Files.writeString(root.resolve(s"staging/${a.id}.tmp"),"interrupted record")
      p.cleanupOrphans(Set(known.id))
      for suffix <- Vector(".json",".tmp") do
        assert(Files.exists(root.resolve(s"staging/${known.id}$suffix")))
        assert(!Files.exists(root.resolve(s"staging/${orphan.id}$suffix")))
    }}
    for (window,renamed) <- Vector("after_tree_fsync" -> false,"after_rename" -> true,
      "fsync_live_dir" -> true,"fsync_data_dir" -> true) do
      test(s"file system: reopen and recover after interruption at $window") {
        val a = specimen()
        val publishing = a.copy(state=UploadState.Publishing)
        // Stop at the production fault seam, then close and reacquire the root; this does not simulate power loss.
        fs.directory.use { path =>
          fs.at(path).use { p => IO.blocking {
            p.initialize(); stageFull(p,a)
            val interrupted = new IOException(window)
            val caught = intercept[IOException](p.publish(publishing,point => if point == window then throw interrupted))
            assert(caught eq interrupted)
          }} *> fs.at(path).use { p => IO.blocking {
            p.initialize()
            assertEquals(p.complete(a,true),renamed)
            assertEquals(p.complete(a,false),!renamed)
            if renamed then p.forceLive(a,NoFaults.apply) else publish(p,a)
            assertEquals(contents(p,a),bytes.toVector)
            assert(!p.complete(a,false))
          }}
        }.unsafeRunSync()
      }
    test("file system: a listed live file is size-checked, not rehashed, and unavailable if missing") { onDisk { (p,root) =>
      val a = specimen()
      stageFull(p,a)
      val ready = publish(p,a)
      val liveFile = root.resolve(s"live/${a.id}/$filePath")
      Files.write(liveFile,first ++ badBytes)
      assert(p.structureComplete(a,true))
      assert(!p.complete(a,true))
      assertEquals(contents(p,ready),(first ++ badBytes).toVector)
      Files.write(liveFile,first)
      assert(!p.structureComplete(a,true))
      assertEquals(intercept[DomainError](Using.resource(p.open(ready,filePath))(_ => ())).code,"unavailable")
      stageFull(p,a)
      assertEquals(contents(p,publish(p,a)),bytes.toVector)
      assert(!p.complete(a,false))
      Files.delete(liveFile)
      unavailableOpen(p,ready,filePath)
    }}
    test("file system: payload open never follows a link to another artifact") { onDisk { (p,root) =>
      val a = specimen()
      val other = specimen()
      stageFull(p,a); stageFull(p,other)
      val ready = publish(p,a); publish(p,other)
      val liveFile = root.resolve(s"live/${a.id}/$filePath")
      Files.delete(liveFile)
      Files.createSymbolicLink(liveFile,root.resolve(s"live/${other.id}/$filePath"))
      assert(!p.complete(a,true))
      refusesOpen(p,ready,filePath)
    }}
