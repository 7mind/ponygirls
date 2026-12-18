package manure.storage.mongodb

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import java.time.Clock
import manure.*
import manure.plugins.StorageWiring
import manure.storage.RootLease
import ponygirls.mongodb.{MongoLimits,MongoStore,ServerSuite}
import scala.concurrent.duration.*

final class MongoPayloadRuntimeSuite extends munit.FunSuite:
  private val metadataUnit = 2.seconds
  private val overrun = 100.millis
  private val path = "specimen.bin"
  private val first = Array.tabulate(PayloadsContract.limits.chunkBytes)(_.toByte)
  private val last = Exact.utf8("tail")
  private val release = () => ()
  private val later = StorageWiring.laterParts(_ => ())
  private final case class Running(artifacts: Artifacts,metadata: Metadata,payloads: MongoPayloads,identity: Identity)

  /** Add deterministic elapsed time to payload calls only; metadata, the service scheduler, and all byte I/O
    * are production implementations against the owned replica set. */
  private class Paced(p: MongoPayloads,beforeHash: () => Unit,beforeReceipt: () => Unit)
      extends Payloads,PayloadExecution.VerifyBetweenUnits:
    export p.{initialize,stage,sidecar,write,truncateTo,structureComplete,publish,forceLive,cleanupStage,cleanup,cleanupOrphans,open}
    def complete(a: Artifact,live: Boolean): Boolean =
      if !live then beforeHash()
      p.complete(a,live)
    def receiptValid(a: Artifact,r: Receipt): Boolean =
      beforeReceipt()
      p.receiptValid(a,r)

  private def fixture(config: Config,token: String,beforeHash: () => Unit,beforeReceipt: () => Unit): Resource[IO,Running] =
    val endpoint = config.store match
      case section: StoreConfig.Mongo => section.endpoint
      case _ => fail("expected owned Mongo configuration")
    for
      root <- Resource.make(IO(RootLease.processLocal()))(RootDirectories.close)
      metadataStore <- MongoStore.resource(endpoint,ServerSuite.Limits.copy(unit=metadataUnit),"manure-short-metadata-unit")
      payloads <- MongoPayloads.resource(endpoint,config.limits)
      _ <- Resource.eval(IO(assert(payloads.isInstanceOf[PayloadExecution.VerifyBetweenUnits])))
      gate <- Resource.eval(Gate.shared)
      auth = new Auth(config.users,config.accounts)
      identity = auth.authenticate(token).getOrElse(fail("fixture token not accepted"))
      storage = new MongoStorage(metadataStore,root,config,Clock.systemUTC())
      _ <- Resource.eval(storage.binding.migrate() *> storage.search.opening(None) *> storage.binding.initialize(_ => ()) *>
        AccountFixture.accounts(storage.metadata,auth,later).initialize())
      service = TestArtifacts(storage.metadata,new Paced(payloads,beforeHash,beforeReceipt),config.limits,
        SystemDomainClock,auth,root,gate,NoFaults,later)
    yield Running(service,storage.metadata,payloads,identity)

  private def upload(r: Running): IO[Artifact] =
    val entry = ManifestEntry(path,false,first.length.toLong+last.length,SecretCodec.sha256(first ++ last))
    val request = InitUpload("payload runtime",ArtifactKind.File,Visibility.Public,Vector(entry),None,Vector.empty,None,None)
    for
      initialized <- r.artifacts.init(r.identity,request)
      a = initialized.artifact
      _ <- r.artifacts.putChunk(r.identity,a.id,path,0L,first,SecretCodec.sha256(first))
      _ <- r.artifacts.putChunk(r.identity,a.id,path,first.length,last,SecretCodec.sha256(last))
    yield a

  test("the production Mongo unit is 45 seconds") {
    assertEquals(MongoLimits.production.unit,45.seconds)
  }

  test("finish can hash longer than a metadata unit and still commit publication") {
    val pause = () => Thread.sleep((metadataUnit+overrun).toMillis)
    MongoPayloadHttpLeg.configured.use { (config,token) =>
      fixture(config,token,pause,release).use { r => for
        a <- upload(r)
        start <- IO.monotonic
        ready <- r.artifacts.finish(r.identity,a.id)
        end <- IO.monotonic
        stored <- r.metadata.read(_.artifact(a.id))
        _ <- IO {
          assert(end-start > metadataUnit)
          assertEquals(ready.state,UploadState.Ready)
          assertEquals(stored.map(_.state),Some(UploadState.Ready))
        }
      yield () }
    }.unsafeRunSync()
  }

  test("startup repairs receipts even when checking them takes longer than one metadata unit") {
    val pause = () => Thread.sleep((metadataUnit/2+overrun).toMillis)
    MongoPayloadHttpLeg.configured.use { (config,token) =>
      fixture(config,token,release,release).use { r =>
        upload(r).flatTap(a => IO.blocking(r.payloads.write(a,path,first.length,Array.fill[Byte](last.length)(0))))
      }.flatMap { a =>
        fixture(config,token,release,pause).use { r => for
          start <- IO.monotonic
          passed <- r.artifacts.initialize()
          end <- IO.monotonic
          receipts <- r.metadata.read(_.receipts(a.id,path))
          _ <- IO.blocking {
            assert(end-start > metadataUnit)
            assertEquals(passed,0)
            val kept = Receipt(a.id,path,0L,first.length,SecretCodec.sha256(first))
            assertEquals(receipts,Vector(kept))
            assert(r.payloads.receiptValid(a,kept))
            assert(!r.payloads.structureComplete(a,false))
          }
        yield () }
      }
    }.unsafeRunSync()
  }

  test("a finish with a mismatched digest repairs receipts outside the metadata unit before returning the mismatch") {
    val pause = () => Thread.sleep((metadataUnit/2+overrun).toMillis)
    MongoPayloadHttpLeg.configured.use { (config,token) =>
      fixture(config,token,release,pause).use { r => for
        a <- upload(r)
        _ <- IO.blocking(r.payloads.write(a,path,first.length,Array.fill[Byte](last.length)(0)))
        start <- IO.monotonic
        refused <- r.artifacts.finish(r.identity,a.id).attempt
        end <- IO.monotonic
        stored <- r.metadata.read(tx => (tx.artifact(a.id),tx.receipts(a.id,path)))
        _ <- IO.blocking {
          assert(end-start > metadataUnit)
          assertEquals(refused.left.toOption.collect { case e: DomainError => e.code },Some("hash-mismatch"))
          val kept = Receipt(a.id,path,0L,first.length,SecretCodec.sha256(first))
          assertEquals(stored._1.map(_.state),Some(UploadState.Uploading))
          assertEquals(stored._2,Vector(kept))
          assert(!r.payloads.structureComplete(a,false))
        }
      yield () }
    }.unsafeRunSync()
  }
