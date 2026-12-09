package manure

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.Files

abstract class UploadRestartContract(leg: StoreLeg) extends munit.FunSuite:
  protected val ChunkBytes = 262144
  protected val ChunkCount = 24
  protected def deployment: Resource[IO,Deployment] = leg.deployment

  test("changing the chunk size on restart does not admit an unfinishable upload") {
    deployment.use { d =>
      val whole = new Array[Byte](ChunkCount * ChunkBytes)
      val chunk = whole.take(ChunkBytes)
      val sha = SecretCodec.sha256(chunk)
      val identity = new Auth(d.config.users).authenticate(d.ownerToken).get
      val path = "payload"
      val original = d.config.copy(limits=d.config.limits.copy(chunkBytes=4*ChunkBytes,
        maxArtifactBytes=whole.length,maxFileBytes=whole.length,maxFilesPerArtifact=1))
      val resumed = d.config.copy(limits=original.limits.copy(chunkBytes=ChunkBytes,maxArtifactBytes=ChunkBytes,maxFileBytes=ChunkBytes))
      val upload = InitUpload("restart",ArtifactKind.File,Visibility.Internal,Vector(ManifestEntry(path,false,whole.length,SecretCodec.sha256(whole))),None,Vector.empty,None,None)
      for
        a <- d.start(original).use(_.artifacts.init(identity,upload)).map(_.artifact)
        _ <- d.start(resumed).use { server =>
          val service = server.artifacts
          val accepted = server.metadata.uploadReceiptCapacity.filter(_ < ChunkCount).fold(ChunkCount)(_.toInt)
          def put(i: Int): IO[Long] = service.putChunk(identity,a.id,path,i.toLong*ChunkBytes,chunk,sha)
          for
            status <- service.status(identity,a.id)
            _ <- IO(assertEquals(status.files.map(_.receivedBytes),Vector(0L)))
            _ <- (0 until accepted).toList.traverse_(put)
            _ <- if accepted == ChunkCount then service.finish(identity,a.id).map(a => assertEquals(a.state,UploadState.Ready))
                 else for
                   prior <- server.metadata.read(tx => (tx.artifact(a.id),tx.receipts(a.id,path)))
                   refused <- put(accepted).attempt
                   after <- server.metadata.read(tx => (tx.artifact(a.id),tx.receipts(a.id,path)))
                   _ <- IO.blocking {
                     assertEquals(refused.left.toOption,Some(DomainError(Artifacts.RestartUploadRequired)))
                     assertEquals(prior._2.size,accepted)
                     assertEquals(after,prior)
                     assertEquals(Files.size(resumed.dataDir.resolve(s"staging/${a.id}/tree/$path")),accepted.toLong*ChunkBytes)
                   }
                 yield ()
          yield ()
        }
      yield ()
    }.unsafeRunSync()
  }

final class UploadRestartMemorySuite extends UploadRestartContract(MemoryLeg)
final class UploadRestartPostgresSuite extends UploadRestartContract(PostgresLeg)
