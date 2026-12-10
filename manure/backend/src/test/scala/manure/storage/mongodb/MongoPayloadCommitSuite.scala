package manure.storage.mongodb

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import com.mongodb.ConnectionString
import java.io.IOException
import java.util.concurrent.atomic.{AtomicBoolean,AtomicInteger}
import manure.*
import ponygirls.mongodb.{CutProxy,MongoEndpoint,MongoStore,Query,ServerSuite,TestDatabase}
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.concurrent.duration.*

final class MongoPayloadCommitSuite extends ServerSuite:
  private val path = "specimen"
  private val now = 1700000000.125
  private val bytes = Array[Byte](1,2,3)
  private val sha = SecretCodec.sha256(bytes)
  private val noFault = () => ()
  private def specimen(): Artifact =
    val entries = Vector(ManifestEntry(path,false,bytes.length,sha))
    Artifact(SecretCodec.artifactId(),"payload",ArtifactKind.File,Visibility.Public,"owner","token-id",
      Exact.displayTime(now),now,None,None,UploadState.Uploading,bytes.length,entries.size,bytes.length,None,now,
      Manifest.encode(entries),Vector.empty,None,None)

  private def open(db: TestDatabase): Resource[IO,MongoPayloads] =
    MongoStore.resource(db.endpoint,ServerSuite.Limits,"manure-payloads-reopened")
      .flatMap(MongoPayloads.guarded(_,PayloadsContract.limits))

  private def cuttable(db: TestDatabase,checkpoint: CutProxy => Unit,readBack: CutProxy => Unit): Resource[IO,(CutProxy,MongoPayloads)] =
    val address = new ConnectionString(db.server.uri)
    val port = address.getHosts.get(0).split(":")(1).toInt
    Resource.fromAutoCloseable(IO.blocking(new CutProxy(port))).flatMap { proxy =>
      val uri = s"mongodb://127.0.0.1:${proxy.port}/?replicaSet=${address.getRequiredReplicaSetName}&directConnection=true"
      val endpoint = MongoEndpoint(uri,db.name,None)
      MongoStore.resource(endpoint,ServerSuite.Limits.copy(commit=2.seconds),"manure-payloads-test")
        .flatMap(MongoPayloads.guarded(_,PayloadsContract.limits,() => checkpoint(proxy),() => readBack(proxy)))
        .map(proxy -> _)
    }

  database.test("losing the reply to a committed payload write leaves no valid receipt or publishable stage") { db =>
    val a = specimen()
    val r = Receipt(a.id,path,0L,bytes.length,sha)
    val observer = db.store()
    val pieces = MongoPayloadRows.CandidatePieces.collection
    def count = observer.read(_.in(pieces).count(Query.all.filter,None))
    val lost = cuttable(db,_ => (),_ => ()).use { (proxy,p) => IO.blocking {
      p.stage(a)
      proxy.arm(CutProxy.Cut.AfterCommit)
      try
        val error = intercept[StorageFailure](p.write(a,path,0L,bytes))
        assertEquals(error.failureClass,StorageFailureClass.OutcomeUnknown)
        assertEquals(count,1L,"the byte unit committed, independently of any metadata receipt")
      finally proxy.heal()
      assert(!p.receiptValid(a,r))
      assert(!p.complete(a,false))
      assertEquals(intercept[DomainError](p.open(a,path)).code,"unavailable")
    }}
    (lost *> open(db).use { p => IO.blocking {
      assert(!p.receiptValid(a,r))
      assert(!p.structureComplete(a,false))
      p.cleanupOrphans(Set(a.id))
      assertEquals(count,0L)
      p.write(a,path,0L,bytes)
      assert(p.receiptValid(a,r))
      assert(p.complete(a,false))
    }} *> open(db).use(p => IO.blocking(assert(p.receiptValid(a,r))))).unsafeRunSync()
  }

  database.test("losing the checkpoint reply succeeds after exact committed read-back; restart and resend preserve the bytes") { db =>
    val a = specimen()
    val r = Receipt(a.id,path,0L,bytes.length,sha)
    val readBack = new AtomicBoolean(false)
    val lost = cuttable(db,_.arm(CutProxy.Cut.AfterCommit),proxy => { readBack.set(true); proxy.heal() }).use {
      (_,p) => IO.blocking {
        p.stage(a)
        p.write(a,path,0L,bytes)
        assert(readBack.get())
        assert(p.receiptValid(a,r))
      }
    }
    (lost *> open(db).use { p => IO.blocking {
      assert(p.complete(a,false))
      p.write(a,path,0L,bytes)
      assert(p.receiptValid(a,r))
    }} *> open(db).use(p => IO.blocking(assert(p.complete(a,false))))).unsafeRunSync()
  }

  database.test("an unavailable checkpoint read-back fails closed until a resend reads the durable decision") { db =>
    val a = specimen()
    val r = Receipt(a.id,path,0L,bytes.length,sha)
    val first = new AtomicBoolean(true)
    val lost = cuttable(db,proxy => if first.getAndSet(false) then proxy.arm(CutProxy.Cut.AfterCommit),_ => ()).use { (proxy,p) => IO.blocking {
      p.stage(a)
      try
        val error = intercept[StorageFailure](p.write(a,path,0L,bytes))
        assertEquals(error.failureClass,StorageFailureClass.OutcomeUnknown)
      finally proxy.heal()
      assert(!p.receiptValid(a,r))
      assert(!p.complete(a,false))
      p.write(a,path,0L,bytes)
      assert(p.receiptValid(a,r))
    }}
    (lost *> open(db).use(p => IO.blocking(assert(p.complete(a,false))))).unsafeRunSync()
  }

  database.test("process loss between the two units preserves the previous accepted prefix and a resend after restart converges") { db =>
    import MongoPayloadRows.{Claim,Claims}
    val a = specimen()
    val prefix = bytes.take(1)
    val kept = Receipt(a.id,path,0L,prefix.length,SecretCodec.sha256(prefix))
    val full = Receipt(a.id,path,0L,bytes.length,sha)
    val calls = new AtomicInteger(0)
    val interrupted = new IOException("process interrupted before checkpoint")
    val crash = MongoStore.resource(db.endpoint,ServerSuite.Limits,"manure-payloads-crashed").use { store =>
      val stop = () => if calls.incrementAndGet() == 2 then throw interrupted
      MongoPayloads.guarded(store,PayloadsContract.limits,stop,noFault).allocated.flatMap { (p,_) => IO.blocking {
        p.stage(a)
        p.write(a,path,0L,prefix)
        assert(intercept[IOException](p.write(a,path,0L,bytes)) eq interrupted)
      }} // Close the process's store, not its payload-claim finalizer.
    }
    val removeStaleClaim = IO.blocking(db.store().write(unit => Claims.delete(unit,Claim)))
    (crash *> removeStaleClaim *> open(db).use { p => IO.blocking {
      assert(p.receiptValid(a,kept))
      assert(!p.receiptValid(a,full))
      assert(!p.structureComplete(a,false))
      p.write(a,path,0L,bytes)
      assert(p.receiptValid(a,full))
    }} *> open(db).use(p => IO.blocking(assert(p.complete(a,false))))).unsafeRunSync()
  }
