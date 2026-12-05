package haystack

import com.sun.net.httpserver.{HttpExchange, HttpServer}
import io.circe.Json
import java.net.{InetAddress, InetSocketAddress}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.{ConcurrentLinkedQueue, Executors}
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import ponygirls.retrieval.{EmbeddingManifest, EmbeddingService, EmbeddingSpace, ManifestDetails}
import scala.jdk.CollectionConverters.*

/** A controlled embedding service for the suites that start a server with the block `retrieval.embedding`: an HTTP
  * server on a loopback port of its own, no model and no network beyond it. It publishes the manifest it serves at
  * [[manifestUrl]], answers the embedding operation at [[operationUrl]] with vectors of that manifest's dimensions,
  * each answer under the stamp of that manifest's id, and keeps what it was asked. What it serves is set while it
  * runs ([[serve]], [[serveFromNextRequest]], [[report]], [[leave]]); it starts away.
  *
  * A vector is a function of the text alone, whatever manifest is served: component `i` is 1 when the text holds
  * `ControlledEmbedding.Topics(i)` and 0 otherwise, for as many topics as the dimensions less one, and the last
  * component is [[ControlledEmbedding.Floor]], so that no vector is zero. A query that names one topic is nearest to
  * the texts that name it. */
final class ControlledEmbedding extends AutoCloseable {
  import ControlledEmbedding.*
  private val served = new AtomicReference(Option.empty[Answer])
  private val next = new AtomicReference(Option.empty[Answer])
  private val interposed = new AtomicReference(Option.empty[() => Unit])
  private val asked = new ConcurrentLinkedQueue[String]
  private val questions = new AtomicInteger
  private val workers = Executors.newCachedThreadPool()
  private val server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
  server.createContext("/", exchange => try answer(exchange) finally exchange.close())
  server.setExecutor(workers)
  server.start()
  private val origin = s"http://127.0.0.1:${server.getAddress.getPort}"
  val operationUrl: String = origin + OperationPath
  val manifestUrl: String = origin + ManifestPath

  /** From now on the service serves `manifest`: it publishes it, and answers the operation under its dimensions and stamp. */
  def serve(manifest: EmbeddingManifest): Unit = served.set(Some(Answer(manifest.json.noSpaces, manifest.space.dimensions, manifest.id)))
  /** The service serves `manifest` from the next request of the embedding operation on, that request included: what a
    * model server does that is replaced between two requests of a caller. Until then it serves what it served. */
  def serveFromNextRequest(manifest: EmbeddingManifest): Unit = next.set(Some(Answer(manifest.json.noSpaces, manifest.space.dimensions, manifest.id)))
  /** Before the next request for the manifest is answered, `effect` runs to its end, once: what happens in a store
    * while a start waits for its embedding service. */
  def beforeNextManifest(effect: () => Unit): Unit = interposed.set(Some(effect))
  /** From now on the service publishes `document` as its manifest, whatever that text is, and answers the operation
    * with vectors of `dimensions` under `stamp`. */
  def report(document: String, dimensions: Int, stamp: String): Unit = served.set(Some(Answer(document, dimensions, stamp)))
  /** From now on the service is away: a connection is accepted and closed without an answer. */
  def leave(): Unit = served.set(None)

  /** Every text the operation was asked to embed, in the order of the requests, each with the prefix its caller put
    * before it. */
  def inputs: List[String] = asked.asScala.toList
  /** The texts asked with the document prefix of [[ControlledEmbedding.manifest]], without it. */
  def documents: List[String] = inputs.filter(_.startsWith(DocumentPrefix)).map(_.drop(DocumentPrefix.length))
  /** The texts asked with the query prefix, without it. */
  def queries: List[String] = inputs.filter(_.startsWith(QueryPrefix)).map(_.drop(QueryPrefix.length))
  /** How often the manifest was asked for, answered or not. */
  def manifestQuestions: Int = questions.get

  private def answer(exchange: HttpExchange): Unit = {
    val path = exchange.getRequestURI.getPath
    val body = new String(exchange.getRequestBody.readAllBytes(), UTF_8)
    if (path == ManifestPath) { questions.incrementAndGet(); interposed.getAndSet(None).foreach(_()) }
    if (path == OperationPath) next.getAndSet(None).foreach(replacement => served.set(Some(replacement)))
    // Away: the exchange is closed without response headers, which closes the connection.
    served.get.foreach { serving =>
      (exchange.getRequestMethod, path) match {
        case ("GET", ManifestPath) => send(exchange, 200, serving.document, None)
        case ("POST", OperationPath) =>
          val texts = io.circe.parser.parse(body).flatMap(_.hcursor.get[List[String]]("input")).fold(error => throw new IllegalStateException("the controlled embedding service was sent no embedding request", error), identity)
          texts.foreach(asked.add)
          val data = texts.zipWithIndex.map((text, index) => Json.obj("index" -> Json.fromInt(index), "embedding" -> Json.arr(vector(text, serving.dimensions).map(Json.fromDoubleOrNull)*)))
          send(exchange, 200, Json.obj("data" -> Json.arr(data*)).noSpaces, Some(serving.stamp))
        case _ => send(exchange, 404, "{}", None)
      }
    }
  }
  private def send(exchange: HttpExchange, status: Int, text: String, stamp: Option[String]): Unit = {
    val bytes = text.getBytes(UTF_8)
    exchange.getResponseHeaders.add("Content-Type", "application/json")
    stamp.foreach(exchange.getResponseHeaders.add(EmbeddingService.SpaceHeader, _))
    exchange.sendResponseHeaders(status, bytes.length.toLong)
    exchange.getResponseBody.write(bytes)
  }
  def close(): Unit = { server.stop(0); workers.shutdownNow(); () }
}
object ControlledEmbedding {
  private final case class Answer(document: String, dimensions: Int, stamp: String)
  private val OperationPath = "/v1/embeddings"
  private val ManifestPath = "/v1/embeddings/manifest"
  val Model = "controlled-embedding"
  val QueryPrefix = "query: "
  val DocumentPrefix = "doc: "
  /** The words a vector tells apart, in the order of its components. */
  val Topics: Vector[String] = Vector("harbour", "meadow", "orchard")
  /** The last component of every vector. */
  val Floor = 0.25
  def vector(text: String, dimensions: Int): List[Double] = List.tabulate(dimensions - 1)(index => if (Topics.lift(index).exists(text.contains)) 1.0 else 0.0) :+ Floor
  /** The space of the controlled model at `revision` with `dimensions`: what a configuration declares of it. */
  def space(revision: String, dimensions: Int): EmbeddingSpace = EmbeddingSpace(Model, revision, dimensions, false, QueryPrefix, DocumentPrefix, "cosine")
  /** The manifest the service reports of that space: the model computes exactly `dimensions`. */
  def manifest(revision: String, dimensions: Int): EmbeddingManifest = EmbeddingManifest(space(revision, dimensions),
    Some(ManifestDetails("Controlled embedding", "c" * 64, "controlled-runtime 1", "float32", "mean", 512, dimensions, Nil)))
}
