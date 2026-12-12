package manure.storage.mongodb

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import com.mongodb.ConnectionString
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import manure.*
import ponygirls.mongodb.{CutProxy,MongoEndpoint,MongoFailure,MongoStore,ServerSuite,TestDatabase}
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.concurrent.duration.*

final class MongoPayloadCommitSuite extends ServerSuite:
  private val path = "specimen"
  private val now = 1700000000.125
  private val limits = PayloadsContract.limits
  private val offset = 256 * 1024 - 1L // Overwrite a range spanning two pieces, with neighbours in the same pieces.
  private val before = Array[Byte](1,2)
  private val earlier = Array[Byte](3,4,5)
  private val candidate = Array[Byte](6,7,8)
  private val replacement = Array[Byte](9,10,11)
  private val after = Array[Byte](12,13)
  private val beforeOffset = offset - before.length
  private val afterOffset = offset + earlier.length
  private val size = afterOffset + after.length

  private def manifest(range: Array[Byte]): String =
    val bytes = new Array[Byte](size.toInt)
    Array.copy(before,0,bytes,beforeOffset.toInt,before.length)
    Array.copy(range,0,bytes,offset.toInt,range.length)
    Array.copy(after,0,bytes,afterOffset.toInt,after.length)
    Manifest.encode(Vector(ManifestEntry(path,false,size,SecretCodec.sha256(bytes))))

  private def specimen(): Artifact =
    Artifact(SecretCodec.artifactId(),"payload",ArtifactKind.File,Visibility.Public,"owner","token-id",
      Exact.displayTime(now),now,None,None,UploadState.Uploading,size,1,size,None,now,
      manifest(candidate),Vector.empty,None,None)

  private def seed(p: MongoPayloads,a: Artifact): Unit =
    p.stage(a)
    p.write(a,path,beforeOffset,before)
    p.write(a,path,offset,earlier)
    p.write(a,path,afterOffset,after)

  private def sees(p: MongoPayloads,a: Artifact,range: Array[Byte]): Unit =
    def valid(at: Long,bytes: Array[Byte]): Boolean =
      p.receiptValid(a,Receipt(a.id,path,at,bytes.length,SecretCodec.sha256(bytes)))
    assert(valid(beforeOffset,before),"left neighbour changed")
    assert(valid(afterOffset,after),"right neighbour changed")
    for possible <- Vector(earlier,candidate,replacement) do
      assertEquals(valid(offset,possible),possible.sameElements(range),"exact receipt digest")
    assert(p.structureComplete(a,false))
    assertEquals(p.complete(a,false),candidate.sameElements(range),"declared digest for the logical file")
    assert(p.complete(a.copy(manifestJson=manifest(range)),false),"full expected file, including both neighbours and holes")

  private def open(db: TestDatabase): Resource[IO,MongoPayloads] =
    MongoStore.resource(db.endpoint,ServerSuite.Limits,"manure-payloads-reopened")
      .flatMap(MongoPayloads.guarded(_,limits))

  private def cuttable(db: TestDatabase,checkpoint: CutProxy => Unit): Resource[IO,(CutProxy,MongoPayloads)] =
    val address = new ConnectionString(db.server.uri)
    val port = address.getHosts.get(0).split(":")(1).toInt
    Resource.fromAutoCloseable(IO.blocking(new CutProxy(port))).flatMap { proxy =>
      val uri = s"mongodb://127.0.0.1:${proxy.port}/?replicaSet=${address.getRequiredReplicaSetName}&directConnection=true"
      val endpoint = MongoEndpoint(uri,db.name,None)
      MongoStore.resource(endpoint,ServerSuite.Limits.copy(commit=2.seconds),"manure-payloads-test")
        .flatMap(MongoPayloads.guarded(_,limits,() => checkpoint(proxy))).map(proxy -> _)
    }

  private def cleanup(p: MongoPayloads,db: TestDatabase,a: Artifact): Unit =
    p.cleanupOrphans(Set(a.id))
    val rows = db.rows(MongoPayloadRows.CandidatePieces.collection)
    assertEquals(rows.size,0,"cleanup consumed the candidate without changing the selected bytes")

  private def resendAndRewrite(db: TestDatabase,a: Artifact,expected: Array[Byte]): IO[Unit] =
    open(db).use { p => IO.blocking {
      sees(p,a,expected)
      p.write(a,path,offset,candidate)
      sees(p,a,candidate)
      p.write(a,path,offset,replacement)
      sees(p,a,replacement)
    }} *> open(db).use(p => IO.blocking(sees(p,a,replacement)))

  private def losesReply(db: TestDatabase,atCheckpoint: Boolean,cut: CutProxy.Cut,expected: Array[Byte]): Unit =
    val a = specimen()
    val armed = new AtomicBoolean(false)
    val lost = cuttable(db,proxy => if armed.getAndSet(false) then proxy.arm(cut)).use { (proxy,p) => IO.blocking {
      seed(p,a)
      cleanup(p,db,a) // Make the initial settle unit read-only.
      if atCheckpoint then armed.set(true) else proxy.armAfter("insert",cut)
      try
        val error = intercept[StorageFailure](p.write(a,path,offset,candidate))
        assertEquals(error.failureClass,StorageFailureClass.OutcomeUnknown)
        assertEquals(db.rows(MongoPayloadRows.CandidatePieces.collection).size,2)
      finally proxy.heal()
      sees(p,a,expected)
      cleanup(p,db,a)
      sees(p,a,expected)
    }}
    (lost *> resendAndRewrite(db,a,expected)).unsafeRunSync()

  database.test("a lost reply after the byte unit leaves the earlier range, including after cleanup and restart") { db =>
    losesReply(db,atCheckpoint=false,CutProxy.Cut.AfterCommit,earlier)
  }

  database.test("a lost reply after checkpoint commit leaves the whole replacement, including after cleanup and restart") { db =>
    losesReply(db,atCheckpoint=true,CutProxy.Cut.AfterCommit,candidate)
  }

  database.test("a lost reply before checkpoint commit leaves the earlier range, including after cleanup and restart") { db =>
    losesReply(db,atCheckpoint=true,CutProxy.Cut.BeforeCommit,earlier)
  }

  database.test("a lost reply at the read-only settle commit leaves the earlier range and receipts until resend") { db =>
    val a = specimen()
    def unchanged(p: MongoPayloads): Unit =
      assert(db.rows(MongoPayloadRows.Chunks.collection).isEmpty,"no chunk checkpoint was created")
      assert(db.rows(MongoPayloadRows.CandidatePieces.collection).isEmpty,"no candidate bytes were written")
      sees(p,a,earlier)
    val lost = cuttable(db,_ => ()).use { (proxy,p) => IO.blocking {
      seed(p,a)
      cleanup(p,db,a)
      unchanged(p)
      proxy.arm(CutProxy.Cut.AfterCommit)
      try assertEquals(intercept[MongoFailure](p.write(a,path,offset,candidate)).code,"store-unavailable")
      finally proxy.heal()
      unchanged(p)
      cleanup(p,db,a)
      unchanged(p)
    }}
    (lost *> open(db).use { p => IO.blocking {
      unchanged(p)
      p.write(a,path,offset,candidate)
      sees(p,a,candidate)
    }}).unsafeRunSync()
  }

  database.test("process loss between the two units leaves the earlier range, including after restart and cleanup") { db =>
    import MongoPayloadRows.{Claim,Claims}
    val a = specimen()
    val armed = new AtomicBoolean(false)
    val interrupted = new IOException("process interrupted before checkpoint")
    val crash = MongoStore.resource(db.endpoint,ServerSuite.Limits,"manure-payloads-crashed").use { store =>
      val stop = () => if armed.get() then throw interrupted
      MongoPayloads.guarded(store,limits,stop).allocated.flatMap { (p,_) => IO.blocking {
        seed(p,a)
        armed.set(true)
        assert(intercept[IOException](p.write(a,path,offset,candidate)) eq interrupted)
        assertEquals(db.rows(MongoPayloadRows.CandidatePieces.collection).size,2)
        sees(p,a,earlier)
      }} // Close the client's connections without releasing the process's claim.
    }
    val removeStaleClaim = IO.blocking(db.store().write(unit => Claims.delete(unit,Claim)))
    val recovered = open(db).use { p => IO.blocking {
      sees(p,a,earlier)
      cleanup(p,db,a)
      sees(p,a,earlier)
    }}
    (crash *> removeStaleClaim *> recovered *> resendAndRewrite(db,a,earlier)).unsafeRunSync()
  }
