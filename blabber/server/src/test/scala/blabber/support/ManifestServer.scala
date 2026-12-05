package blabber.support

import cats.effect.{IO, Ref, Resource}
import com.comcast.ip4s.{Host, Port}
import io.circe.Json
import java.nio.file.Path
import org.http4s.{Header, HttpApp, Method, Response, Status}
import org.http4s.ember.server.EmberServerBuilder
import org.typelevel.ci.CIString
import ponygirls.retrieval.{EmbeddingEndpoint, EmbeddingManifest, EmbeddingService, EmbeddingSpace, EmbeddingTransport, ManifestDetails}
import scala.concurrent.duration.*
import scala.util.Using

/** A controlled embedding service on a loopback port, as a model server that reports its identity is: it publishes
  * the manifest a test gives it, and answers the embedding operation with a vector for each input, in the
  * dimensions of that manifest and stamped with its id (`X-Embedding-Space`). A vector counts the words of its input
  * in buckets, as [[ScriptedEmbedding]]'s does, without the manifest's prefix. While a test says the service is
  * away, both routes answer 503. It keeps how often it was asked for its manifest and every input of the operation,
  * and runs a step of a test inside each question for the manifest, before it answers. A declared identity uses the
  * operation alone and reads no stamp. */
final class ManifestServer private (port: Int, served: Ref[IO, Option[EmbeddingManifest]], manifestsAsked: Ref[IO, Int], inputs: Ref[IO, Vector[String]],
  inQuestion: Ref[IO, IO[Unit]]) {
  import ManifestServer.*
  val operationUrl = s"http://127.0.0.1:$port$OperationPath"
  val manifestUrl = s"http://127.0.0.1:$port$ManifestPath"
  /** From now on the service serves `manifest`: it reports it, embeds in its dimensions and stamps with its id. */
  def serve(manifest: EmbeddingManifest): IO[Unit] = served.set(Some(manifest))
  /** From now on the service cannot be asked: its manifest and its operation answer 503. */
  def away: IO[Unit] = served.set(None)
  /** How often the service was asked for its manifest. */
  def questions: IO[Int] = manifestsAsked.get
  /** From now on `step` runs inside each question for the manifest, before its answer: what a test observes while
    * its server waits for the answer. */
  def whenAsked(step: IO[Unit]): IO[Unit] = inQuestion.set(step)
  /** Every input the operation received, with its prefix, in the order of arrival. */
  def received: IO[Vector[String]] = inputs.get
  /** The inputs that began with `prefix`, without it. */
  def received(prefix: String): IO[Vector[String]] = received.map(_.filter(_.startsWith(prefix)).map(_.stripPrefix(prefix)))
  /** How the operation is reached, with the suites' bounds; the credential file is empty (no authentication). */
  def transport(credential: Path): EmbeddingTransport = ManifestServer.transport(operationUrl, credential)
}
object ManifestServer {
  private val ManifestPath = "/identity/manifest"
  private val OperationPath = "/v1/embeddings"
  private val Stamp = CIString(EmbeddingService.SpaceHeader)
  val Model = "controlled-bag-of-words"
  val DocumentPrefix = "passage: "
  val QueryPrefix = "query: "
  /** The width the controlled model computes, and the width it can be cut to. */
  val NativeDimensions = 8
  val CutDimensions = 4

  /** A manifest of the controlled model: `revision` and `dimensions` (the native ones or the cut ones) with the
    * fixed prefixes, and the details a reported manifest has. */
  def manifest(revision: String, dimensions: Int): EmbeddingManifest = EmbeddingManifest(
    EmbeddingSpace(Model, revision, dimensions, sendDimensions = false, QueryPrefix, DocumentPrefix, "cosine"),
    Some(ManifestDetails("Controlled bag of words", "a" * 64, "controlled 1", "float32", "mean", 512, NativeDimensions, List(NativeDimensions, CutDimensions))))
  /** The bounds of an operation at `operationUrl` as the suites configure them: every chunk and batch of the example
    * configuration fits them. */
  def transport(operationUrl: String, credential: Path): EmbeddingTransport = EmbeddingTransport(operationUrl, credential.toString, 10.seconds, 1048576, 64, 16384, 1048576)
  /** The endpoint of a declared identity: the operation at `operationUrl` and `space`, stated by the configuration. */
  def declared(operationUrl: String, credential: Path, space: EmbeddingSpace): EmbeddingEndpoint = transport(operationUrl, credential).endpoint(space)
  /** The member `retrieval.embedding` of a configuration file whose endpoint reports its identity: the operation and
    * the manifest at the given URLs, with the bounds of [[transport]]. */
  def reporting(operationUrl: String, manifestUrl: String, credential: Path): Json = {
    val bounds = transport(operationUrl, credential)
    Json.obj("operationUrl" -> Json.fromString(operationUrl), "manifestUrl" -> Json.fromString(manifestUrl), "credentialFile" -> Json.fromString(bounds.credentialFile),
      "deadlineMs" -> Json.fromLong(bounds.deadline.toMillis), "maxResponseBytes" -> Json.fromInt(bounds.maxResponseBytes), "maxBatch" -> Json.fromInt(bounds.maxBatch),
      "maxInputBytes" -> Json.fromInt(bounds.maxInputBytes), "maxRequestBytes" -> Json.fromInt(bounds.maxRequestBytes))
  }
  /** `configuration` with `embedding` as its `retrieval.embedding`. */
  def configured(embedding: Json)(configuration: Json): Json =
    configuration.hcursor.downField("retrieval").withFocus(_.mapObject(_.add("embedding", embedding))).top.getOrElse(throw new AssertionError("a configuration has the section retrieval"))
  /** The count of the words of `text` in `dimensions` buckets, the first of which is 1 so that no vector is zero. */
  def vector(text: String, dimensions: Int): List[Double] = {
    val buckets = Array.fill(dimensions)(0.0)
    buckets(0) = 1.0
    text.toLowerCase.split("[^\\p{L}\\p{N}]+").filter(_.nonEmpty).foreach(word => buckets(1 + Math.floorMod(word.hashCode, dimensions - 1)) += 1.0)
    buckets.toList
  }
  /** A loopback port on which nothing listens: it was bound and released. */
  def unusedPort(): Int = Using.resource(new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")))(_.getLocalPort)
  /** The operation and the manifest URL of a service that nothing serves: every request to it fails to connect. */
  def nowhere(): (String, String) = { val port = unusedPort(); (s"http://127.0.0.1:$port$OperationPath", s"http://127.0.0.1:$port$ManifestPath") }

  private val unavailable = IO.pure(Response[IO](Status.ServiceUnavailable))
  private def app(served: Ref[IO, Option[EmbeddingManifest]], manifestsAsked: Ref[IO, Int], inputs: Ref[IO, Vector[String]], inQuestion: Ref[IO, IO[Unit]]): HttpApp[IO] = HttpApp[IO] { request =>
    (request.method, request.uri.path.renderString) match {
      case (Method.GET, ManifestPath) => manifestsAsked.update(_ + 1) *> inQuestion.get.flatten *>
        served.get.flatMap(_.fold(unavailable)(manifest => IO.pure(Response[IO](Status.Ok).withEntity(manifest.json.noSpaces))))
      case (Method.POST, OperationPath) => request.as[String].flatMap { body =>
        val asked = io.circe.parser.parse(body).flatMap(_.hcursor.get[List[String]]("input")).fold(throw _, identity)
        inputs.update(_ ++ asked) *> served.get.flatMap(_.fold(unavailable) { manifest =>
          val data = asked.zipWithIndex.map { (input, index) =>
            val text = input.stripPrefix(manifest.space.documentPrefix).stripPrefix(manifest.space.queryPrefix)
            Json.obj("index" -> Json.fromInt(index), "embedding" -> Json.arr(vector(text, manifest.space.dimensions).map(Json.fromDoubleOrNull)*))
          }
          IO.pure(Response[IO](Status.Ok).withEntity(Json.obj("data" -> Json.arr(data*)).noSpaces).putHeaders(Header.Raw(Stamp, manifest.id)))
        })
      }
      case _ => IO.pure(Response[IO](Status.NotFound))
    }
  }

  /** The service, away until a test says what it serves; it ends with the resource. */
  def resource: Resource[IO, ManifestServer] = for {
    served <- Resource.eval(Ref.of[IO, Option[EmbeddingManifest]](None))
    asked <- Resource.eval(Ref.of[IO, Int](0))
    inputs <- Resource.eval(Ref.of[IO, Vector[String]](Vector.empty))
    inQuestion <- Resource.eval(Ref.of[IO, IO[Unit]](IO.unit))
    server <- EmberServerBuilder.default[IO].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get).withShutdownTimeout(1.second)
      .withHttpApp(app(served, asked, inputs, inQuestion)).build
  } yield new ManifestServer(server.address.getPort, served, asked, inputs, inQuestion)
}
