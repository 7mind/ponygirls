package manure

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.nio.file.Files
import java.util.UUID
import manure.{api => wire}
import manure.plugins.RuntimeServices
import org.http4s.{Header,Method,Request,Response,Status,Uri}
import org.typelevel.ci.CIString

object PayloadHttpContract:
  val authority = "127.0.0.1:47329"
  val origin = "http://" + authority
  val chunkBytes = PayloadsContract.limits.chunkBytes
  final case class Running(services: RuntimeServices,ownerToken: String)
  trait Leg:
    def resource: Resource[IO,Running]

  /** Fresh API-only configuration and credentials; the leg adds only its own storage and payload settings. */
  def configuration: Resource[IO,(java.nio.file.Path,Json,String)] = BackendFixture.temporary.evalMap { work => IO.blocking {
    val token = SecretCodec.token()
    val hash = Files.writeString(work.resolve("owner.hash"),SecretCodec.sha256(token)+"\n")
    val user = Json.obj("id" -> Json.fromString("owner"),"type" -> Json.fromString("agent"),"tokens" -> Json.arr(
      Json.obj("id" -> Json.fromString("primary"),"hashFile" -> Json.fromString(hash.toString))))
    val base = Json.obj("api_origin" -> Json.fromString(origin),"content_mode" -> Json.fromString("path"),
      "loopback_dev" -> Json.True,"chunk_bytes" -> Json.fromInt(chunkBytes),"users" -> Json.arr(user),
      "dashboard_dir" -> Json.Null,"unlock_shell_dir" -> Json.Null,"viewer_dir" -> Json.Null)
    (work,base,token)
  }}

  def memoryConfig(base: Json): Json = base.mapObject(_.add("storage",Json.fromString("memory")))

/** Production wiring and the real http4s routes, with explicit control of when a returned response body is read.
  * A leg owns its store for every scenario; add concrete suite classes beside their adapters. */
abstract class PayloadHttpContract(leg: PayloadHttpContract.Leg) extends munit.FunSuite:
  import PayloadHttpContract.*

  private val path = "specimen.bin"
  private val first = Array.tabulate(chunkBytes)(i => i.toByte)
  private val last = Exact.utf8("tail")
  private val whole = first ++ last
  private def header(name: String,value: String): Header.Raw = Header.Raw(CIString(name),value)
  private def request(method: Method,target: String): Request[IO] =
    Request[IO](method,Uri.unsafeFromString(target)).putHeaders(header("Host",authority))
  private def authorized(request: Request[IO],running: Running): Request[IO] =
    request.putHeaders(header("Authorization","Bearer " + running.ownerToken))
  private def submit(running: Running,value: wire.Command): IO[(UUID,Response[IO])] =
    val id = UUID.randomUUID()
    val body = CurrentWire.encode(wire.ClientEnvelope.codecJson,wire.ClientEnvelope(id,"1.0.0",value)).noSpaces
    val req = authorized(request(Method.POST,"/api/current"),running).withEntity(body)
      .putHeaders(header("Content-Type","application/json"))
    running.services.http.app.run(req).map(id -> _)
  private def command(running: Running,value: wire.Command): IO[wire.Result] =
    submit(running,value).flatMap { (id,response) => response.as[String].map { text =>
      assertEquals(response.status,Status.Ok,clue(text))
      val answer = CurrentWire.decode(wire.ServerEnvelope.codecJson,CurrentWire.parse(text))
      assertEquals(answer.requestId,id)
      answer.result
    }}

  private def init(running: Running,bytes: Array[Byte],visibility: wire.Visibility): IO[wire.Result.UploadInitialized] =
    command(running,wire.Command.InitUpload("payload HTTP contract",wire.ArtifactKind.File,visibility,None,
      List(wire.ManifestEntry.File(path,bytes.length,SecretCodec.sha256(bytes))),Nil,None,None)).map {
      case made: wire.Result.UploadInitialized => made
      case other => fail(s"expected UploadInitialized, got ${other.getClass.getSimpleName}")
    }
  private def put(running: Running,id: String,offset: Long,bytes: Array[Byte]): IO[Long] =
    val req = authorized(request(Method.PUT,s"/api/current/artifacts/$id/chunks?path=$path&offset=$offset"),running)
      .withBodyStream(fs2.Stream.emits(bytes).covary[IO]).putHeaders(header("Content-Type","application/octet-stream"),
        header("Content-Length",bytes.length.toString),header("X-Chunk-SHA256",SecretCodec.sha256(bytes)))
    running.services.http.app.run(req).flatMap(response => response.as[String].map { text =>
      assertEquals(response.status,Status.Ok,clue(text))
      CurrentWire.decode(wire.ChunkReceipt.codecJson,CurrentWire.parse(text)).receivedBytes
    })
  private def finish(running: Running,id: String): IO[Unit] =
    command(running,wire.Command.FinishUpload(id)).map(result =>
      assertEquals(result,wire.Result.UploadFinished(id,wire.ArtifactState.Ready,s"$origin/view/$id"): wire.Result))
  private def uploaded(running: Running,visibility: wire.Visibility): IO[wire.Result.UploadInitialized] = for
    made <- init(running,last,visibility)
    _ <- put(running,made.artifactId,0L,last)
    _ <- finish(running,made.artifactId)
  yield made

  private def fetch(running: Running,id: String,headers: Header.Raw*): IO[Response[IO]] =
    running.services.http.app.run(headers.foldLeft(request(Method.GET,s"/api/current/artifacts/$id/files/$path/content"))(_.putHeaders(_)))
  private def read(response: Response[IO]): IO[Vector[Byte]] = response.body.compile.toVector
  private def range(response: Response[IO]): Option[String] = response.headers.get(CIString("Content-Range")).map(_.head.value)
  private def run(body: Running => IO[Unit]): Unit = leg.resource.use(body).unsafeRunSync()

  test("catalogue routes list the upload and return a bad cursor under the original request id") { run { server =>
    val query = wire.CatalogueQuery("",false,None,None,wire.CatalogueSort.Name,wire.SortDirection.Asc,1,None,Nil,None,None)
    for
      made <- init(server,last,wire.Visibility.Internal)
      listed <- command(server,wire.Command.ListArtifacts(query))
      refused <- submit(server,wire.Command.ListArtifacts(query.copy(cursor=Some("!"))))
      answer <- refused._2.as[String].map(text => CurrentWire.decode(wire.ServerEnvelope.codecJson,CurrentWire.parse(text)))
      _ <- IO {
        listed match
          case wire.Result.Catalogue(page) => assertEquals(page.artifacts.map(_.artifactId),List(made.artifactId))
          case other => fail(s"expected catalogue, got ${other.getClass.getSimpleName}")
        assertEquals((refused._2.status,answer.requestId),(Status.BadRequest,refused._1))
        answer.result match
          case wire.Result.Error(failure) => assertEquals(failure.code,wire.ErrorCode.BadEnvelope)
          case other => fail(s"expected refusal, got ${other.getClass.getSimpleName}")
      }
    yield ()
  }}

  test("chunk upload resumes from acknowledged ranges, publishes, then fetches whole and across a chunk boundary") { run { server => for
    made <- init(server,whole,wire.Visibility.Public)
    id = made.artifactId
    received <- put(server,id,0L,first)
    progress <- command(server,wire.Command.GetUploadStatus(id))
    _ <- IO {
      assertEquals(made.chunkBytes,chunkBytes)
      assertEquals(received,chunkBytes.toLong)
      assertEquals(progress,wire.Result.UploadProgress(wire.UploadStatus(id,wire.ArtifactState.Uploading,chunkBytes,
        List(wire.FileProgress(path,whole.length,chunkBytes,List(wire.ByteRange(0L,chunkBytes)))))): wire.Result)
    }
    resumed <- put(server,id,chunkBytes.toLong,last)
    _ <- finish(server,id)
    fetched <- fetch(server,id)
    bytes <- read(fetched)
    start = chunkBytes - 2
    end = chunkBytes + 1
    part <- fetch(server,id,header("Range",s"bytes=$start-$end"))
    selected <- read(part)
    _ <- IO {
      assertEquals(resumed,whole.length.toLong)
      assertEquals((fetched.status,bytes),(Status.Ok,whole.toVector))
      assertEquals((part.status,range(part),selected),(Status.PartialContent,Some(s"bytes $start-$end/${whole.length}"),whole.slice(start,end+1).toVector))
    }
  yield () }}

  test("identical paths and ranges do not share bytes across artifacts") { run { server =>
    val other = Exact.utf8("moss")
    val selected = header("Range","bytes=1-2")
    def fetchPart(id: String,expected: Array[Byte]): IO[Unit] = for
      part <- fetch(server,id,selected)
      bytes <- read(part)
      _ <- IO(assertEquals((part.status,range(part),bytes),
        (Status.PartialContent,Some("bytes 1-2/4"),expected.slice(1,3).toVector)))
    yield ()
    for
      first <- uploaded(server,wire.Visibility.Public)
      second <- init(server,other,wire.Visibility.Public)
      _ <- put(server,second.artifactId,0L,other)
      _ <- finish(server,second.artifactId)
      _ <- fetchPart(first.artifactId,last)
      _ <- fetchPart(second.artifactId,other)
      _ <- fetchPart(first.artifactId,last)
    yield ()
  }}

  test("external content refuses a wrong password and serves bytes with the artifact's password") { run { server => for
    made <- uploaded(server,wire.Visibility.External)
    id = made.artifactId
    password <- command(server,wire.Command.GetExternalPassword(id))
    _ <- IO(assertEquals(password,wire.Result.ExternalPasswordRetrieved(made.externalPassword): wire.Result))
    fetch = request(Method.GET,s"/view/$id/__manure/raw/$path")
    denied <- server.services.http.app.run(fetch.putHeaders(header("X-Manure-Password","wrong")))
    granted <- server.services.http.app.run(fetch.putHeaders(header("X-Manure-Password",made.externalPassword.getOrElse(fail("no external password")))))
    bytes <- read(granted)
    _ <- IO(assertEquals((denied.status,granted.status,bytes),(Status.Unauthorized,Status.Ok,last.toVector)))
  yield () }}

  test("deletion removes the published payload while an already-open HTTP body still streams it") { run { server => for
    made <- uploaded(server,wire.Visibility.Public)
    id = made.artifactId
    artifact <- server.services.metadata.read(_.artifact(id).getOrElse(fail("missing published artifact")))
    held <- fetch(server,id)
    deleted <- command(server,wire.Command.DeleteArtifact(id))
    gone <- fetch(server,id)
    removed <- IO.blocking(!server.services.payloads.structureComplete(artifact,true))
    bytes <- read(held)
    _ <- IO {
      assertEquals(deleted,wire.Result.Ok(): wire.Result)
      assert(removed)
      assertEquals((gone.status,held.status,bytes),(Status.NotFound,Status.Ok,last.toVector))
    }
  yield () }}

  test("the sweep removes expired bytes and both namespaces' orphans without touching a known live payload") { run { server => for
    known <- uploaded(server,wire.Visibility.Public)
    expiring <- uploaded(server,wire.Visibility.Public)
    id = expiring.artifactId
    expired <- server.services.metadata.transaction { tx =>
      // Establish the state a past expiry would have left on the clock, without sleeping or changing a deadline.
      val expiry = 1.0
      val artifact = tx.artifact(id).getOrElse(fail("missing expiring artifact"))
        .copy(expiresAt=Some(Exact.displayTime(expiry)),expiresAtSeconds=Some(expiry))
      tx.put(artifact)
      artifact
    }
    expiredInfo <- submit(server,wire.Command.GetArtifact(id))
    before <- fetch(server,id)
    orphans <- IO.blocking {
      val payloads = server.services.payloads
      def seed(): Artifact =
        val a = expired.copy(id=SecretCodec.artifactId(),state=UploadState.Uploading)
        payloads.stage(a); payloads.sidecar(a); payloads.write(a,path,0L,last)
        assert(payloads.complete(a,false))
        a
      val staged = seed()
      val live = seed().copy(state=UploadState.Publishing)
      payloads.publish(live,NoFaults.apply)
      assert(payloads.complete(live,true))
      (staged,live)
    }
    swept <- server.services.artifacts.sweep()
    after <- fetch(server,id)
    kept <- fetch(server,known.artifactId)
    bytes <- read(kept)
    _ <- IO.blocking {
      val payloads = server.services.payloads
      assertEquals((expiredInfo._2.status,before.status,swept,after.status,kept.status,bytes),
        (Status.Gone,Status.NotFound,1,Status.NotFound,Status.Ok,last.toVector))
      assert(!payloads.structureComplete(expired,true))
      assert(!payloads.structureComplete(orphans._1,false))
      assert(!payloads.structureComplete(orphans._2,true))
    }
  yield () }}
