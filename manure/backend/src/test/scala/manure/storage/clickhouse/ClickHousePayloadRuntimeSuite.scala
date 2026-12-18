package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.time.Clock
import java.util.concurrent.atomic.AtomicInteger
import manure.*
import manure.storage.RootLease
import ponygirls.clickhouse.{EngineConfig,Engines,ManualPace,Wire,WireAnswer,WireRequest}
import scala.concurrent.duration.*

final class ClickHousePayloadRuntimeSuite extends munit.FunSuite:
  private val path = "specimen.bin"
  private val MiB = 1024 * 1024

  test("the production ClickHouse metadata unit lasts 60 seconds") {
    ClickHouseLeg.owned.use { (_,owned) => IO {
      assertEquals(EngineConfig.production(owned.database.endpoint).units.duration,60.seconds)
    }}.unsafeRunSync()
  }

  test("finish hashes and restart repairs an upload whose byte checks outlast a metadata unit") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      val bound = 5.seconds
      val perRead = 2.seconds
      val pace = new ManualPace
      val reads = new AtomicInteger
      val real = db.wire()
      val wire = new Wire:
        def send(request: WireRequest): WireAnswer =
          val answer = real.send(request)
          // Advance the engine's own deadline clock after each real payload SELECT, not after metadata reads.
          if request.query.contains("param_namespace" -> "manure.payload") && request.query.exists(_._1 == "param_cap") then
            reads.incrementAndGet()
            pace.advance(perRead)
          answer
      val config = deployment.config.copy(limits=deployment.config.limits.copy(chunkBytes=MiB / 4))
      val auth = new Auth(config.users)
      val identity = auth.authenticate(deployment.ownerToken).get
      val whole = new Array[Byte](16 * MiB + 1)
      val offsets = Vector(0,8 * MiB,16 * MiB)
      offsets.foreach(at => whole(at) = 17)
      val request = InitUpload("long verification",ArtifactKind.File,Visibility.Public,
        Vector(ManifestEntry(path,false,whole.length,SecretCodec.sha256(whole))),None,Vector.empty,None,None)
      def opened: Resource[IO,(ClickHouseStorage,Artifacts,Int)] = for
        engine <- Engines.over(db,Engines.Units.copy(duration=bound),wire,pace)
        lease <- Resource.make(IO(RootLease.processLocal()))(RootDirectories.close)
        session <- ClickHousePayloadSession.resource(engine)
        storage = new ClickHouseStorage(engine,lease,config,Clock.systemUTC(),Some(session))
        gate <- Resource.eval(Gate.shared)
        artifacts = TestArtifacts(storage.metadata,storage.payloads,config.limits,SystemDomainClock,auth,lease,gate,NoFaults,ClickHouseLeg.wired)
        skipped <- Resource.eval(storage.binding.migrate() *> storage.binding.initialize(_ => ()) *>
          AccountFixture.accounts(storage.metadata,auth,ClickHouseLeg.wired).initialize() *> artifacts.initialize())
      yield (storage,artifacts,skipped)
      def upload(artifacts: Artifacts): IO[Artifact] = artifacts.init(identity,request).flatMap { made =>
        offsets.traverse_ { at =>
          val bytes = whole.slice(at,at + config.limits.chunkBytes)
          artifacts.putChunk(identity,made.artifact.id,path,at,bytes,SecretCodec.sha256(bytes)).void
        }.as(made.artifact)
      }
      def checkedAll(expected: Int): IO[Unit] = IO {
        assertEquals(reads.get(),expected)
        assert(perRead * reads.get() > bound)
      }
      opened.use { (storage,artifacts,_) => for
        file <- upload(artifacts)
        _ <- IO(reads.set(0))
        finished <- artifacts.finish(identity,file.id)
        _ <- checkedAll(3)
        _ <- IO(assertEquals(finished.state,UploadState.Ready))
        pending <- upload(artifacts)
        _ <- IO.blocking(storage.payloads.write(pending,path,offsets(1),Array(9.toByte)))
      yield pending }.flatMap { pending =>
        IO(reads.set(0)) *> opened.use { (storage,artifacts,skipped) => for
          _ <- checkedAll(3)
          receipts <- storage.metadata.read(_.receipts(pending.id,path))
          _ <- IO {
            assertEquals(skipped,0)
            assertEquals(receipts.map(_.offset),Vector(0L,offsets.last.toLong))
          }
          at = offsets(1)
          correct = whole.slice(at,at + config.limits.chunkBytes)
          _ <- artifacts.putChunk(identity,pending.id,path,at,correct,SecretCodec.sha256(correct))
          _ <- IO.blocking(storage.payloads.write(pending,path,at,Array(9.toByte)))
          _ <- IO(reads.set(0))
          mismatch <- artifacts.finish(identity,pending.id).attempt
          _ <- checkedAll(6)
          repaired <- storage.metadata.read(_.receipts(pending.id,path))
          _ <- IO {
            assertEquals(mismatch.left.toOption.collect { case error: DomainError => error.code },Some("hash-mismatch"))
            assertEquals(repaired,receipts)
          }
        yield () }
      }
    }.unsafeRunSync()
  }
