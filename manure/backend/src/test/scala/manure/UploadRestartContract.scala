package manure

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.Files
import ponygirls.storage.StorageFailure

abstract class UploadRestartContract(leg: StoreLeg,refusesResume: Boolean) extends munit.FunSuite:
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
          service.putChunk(identity,a.id,path,0L,chunk,sha).attempt.flatMap {
            case Left(DomainError(Artifacts.RestartUploadRequired,_)) if refusesResume =>
              for
                status <- service.status(identity,a.id).attempt
                unchanged <- server.metadata.read(tx => (tx.artifact(a.id),tx.receipts(a.id,path)))
                _ <- IO {
                  assertEquals(status.left.toOption,Some(DomainError(Artifacts.RestartUploadRequired)))
                  assertEquals(unchanged,(Some(a),Vector.empty[Receipt]))
                  assert(!Files.exists(resumed.dataDir.resolve(s"staging/${a.id}/tree/$path")))
                }
              yield ()
            case Right(_) =>
              (1 until ChunkCount).toList.traverse_(i => service.putChunk(identity,a.id,path,i.toLong*ChunkBytes,chunk,sha)) *>
                service.finish(identity,a.id).attempt.flatMap {
                  case Right(ready) => IO {
                    assert(!refusesResume,"store admitted an upload beyond its receipt capacity")
                    assertEquals(ready.state,UploadState.Ready)
                  }
                  case Left(error) => IO(fail(s"resume accepted chunks but could not finish: ${StorageFailure.classOf(error)}",error))
                }
            case Left(error) => IO.raiseError(error)
          }
        }
      yield ()
    }.unsafeRunSync()
  }

final class UploadRestartMemorySuite extends UploadRestartContract(MemoryLeg,false)
final class UploadRestartPostgresSuite extends UploadRestartContract(PostgresLeg,false)
