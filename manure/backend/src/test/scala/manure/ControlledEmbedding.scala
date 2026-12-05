package manure

import cats.effect.{Deferred,IO,Ref,Resource}
import cats.syntax.all.*
import com.comcast.ip4s.{Host,Port}
import io.circe.Json
import java.net.{InetAddress,InetSocketAddress,Socket}
import org.http4s.{Header,HttpApp,Method,Response,Status}
import org.http4s.ember.server.EmberServerBuilder
import org.typelevel.ci.CIString
import ponygirls.retrieval.{EmbeddingManifest,EmbeddingService}
import scala.concurrent.duration.*

/** A controlled embedding service on the loopback interface, for the cases of the embedding identity: behaviour, not
  * relevance. It publishes the manifest it serves at [[manifestUrl]] and answers the embedding operation at
  * [[operationUrl]] with one fixed vector of that manifest's dimensions for every text, stamped with that manifest's
  * id ([[EmbeddingService.SpaceHeader]]). A case says what it serves and reads what it was asked; it can be told what
  * to do whenever its manifest is asked for, to keep its embedding answers back until the case lets them go, and to
  * refuse the embedding operation while it goes on publishing its manifest.
  *
  * Until its first [[serve]] nothing listens at its address, and nothing else can: the port is held by a socket that
  * is bound and does not listen, so a connection to it is refused. That is an embedding service that cannot be
  * reached, at an address where it answers later.
  */
final class ControlledEmbedding private (port: Int,held: Ref[IO,Option[Socket]],stop: Ref[IO,Option[IO[Unit]]],state: Ref[IO,ControlledEmbedding.State]):
  val operationUrl: String = s"http://127.0.0.1:$port/embeddings"
  val manifestUrl: String = s"http://127.0.0.1:$port/manifest"
  /** Another path of the same origin, where nothing of a manifest is published. */
  val elsewhereUrl: String = s"http://127.0.0.1:$port/elsewhere"
  private def json(status: Status,body: Json): Response[IO] =
    Response[IO](status).withEntity(body.noSpaces).putHeaders(Header.Raw(CIString("Content-Type"),"application/json"))
  /** The answer of the embedding operation for `texts` under what is served, which counts them; kept back while a
    * case suspended the answers. */
  private def embedded(texts: List[String]): IO[Response[IO]] = state.modify { now =>
    val documents = now.serving.filterNot(_ => now.refusing).toList.flatMap(manifest => texts.filter(_.startsWith(manifest.space.documentPrefix)).map(_.stripPrefix(manifest.space.documentPrefix)))
    (if now.refusing then now else now.copy(documents=now.documents ++ documents,queries=now.queries+texts.size-documents.size),now)
  }.flatMap(now => now.suspended.traverse_(_.get).as(now.serving.filterNot(_ => now.refusing))).map {
    case None => json(Status.ServiceUnavailable,Json.obj())
    case Some(manifest) =>
      val vector = Json.fromValues(Json.fromInt(1) +: Vector.fill(manifest.space.dimensions-1)(Json.fromInt(0)))
      json(Status.Ok,Json.obj("data" -> Json.fromValues(texts.indices.map(i => Json.obj("index" -> Json.fromInt(i),"embedding" -> vector)))))
        .putHeaders(Header.Raw(CIString(EmbeddingService.SpaceHeader),manifest.id))
  }
  private val app = HttpApp[IO] { request => (request.method,request.uri.path.renderString) match
    case (Method.GET,"/manifest") => state.modify(now => (now.copy(asked=now.asked+1),now)).flatMap(now => now.whenAsked.as(now.serving)).map {
      case Some(manifest) => json(Status.Ok,manifest.json)
      case None => json(Status.ServiceUnavailable,Json.obj())
    }
    // What a service answers that publishes no manifest there: a document of another kind.
    case (Method.GET,"/elsewhere") => state.update(now => now.copy(asked=now.asked+1)).as(json(Status.Ok,Json.obj("status" -> Json.fromString("ok"))))
    case (Method.POST,"/embeddings") => request.as[String].flatMap(raw => IO.fromEither(io.circe.parser.parse(raw).flatMap(_.hcursor.get[List[String]]("input")))).flatMap(embedded)
    case _ => IO.pure(Response[IO](Status.NotFound))
  }
  /** Serves `manifest` from here on: it is what the service publishes, and every answer is of its dimensions and
    * carries its stamp. The first call makes the service reachable. */
  def serve(manifest: EmbeddingManifest): IO[Unit] = state.update(_.copy(serving=Some(manifest))) *> held.getAndSet(None).flatMap {
    case None => IO.unit
    case Some(socket) => IO.blocking(socket.close()) *>
      EmberServerBuilder.default[IO].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(port).get).withHttpApp(app)
        .withShutdownTimeout(ControlledEmbedding.ShutdownBound).build.allocated.flatMap((_,release) => stop.set(Some(release)))
  }
  /** The texts the service embedded as documents so far, without their prefix, in the order it was asked. */
  def documents: IO[Vector[String]] = state.get.map(_.documents)
  /** How many texts the service embedded as queries so far. */
  def queries: IO[Int] = state.get.map(_.queries)
  /** How often the service was asked for what it publishes. */
  def asked: IO[Int] = state.get.map(_.asked)
  /** While `refusing`, the embedding operation answers 503 and embeds nothing; the manifest is published as before. */
  def refuse(refusing: Boolean): IO[Unit] = state.update(_.copy(refusing=refusing))
  /** Runs `action` each time the manifest is asked for, before the answer is given. */
  def whenAsked(action: IO[Unit]): IO[Unit] = state.update(_.copy(whenAsked=action))
  /** Keeps every answer of the embedding operation back, each after its texts were counted, until the answered
    * effect runs. */
  def suspend: IO[IO[Unit]] = Deferred[IO,Unit].flatMap(gate => state.update(_.copy(suspended=Some(gate))).as(state.update(_.copy(suspended=None)) *> gate.complete(()).void))
object ControlledEmbedding:
  private final case class State(serving: Option[EmbeddingManifest],documents: Vector[String],queries: Int,asked: Int,whenAsked: IO[Unit],suspended: Option[Deferred[IO,Unit]],refusing: Boolean)
  /** How long a service that is stopped waits for its connections: the cases' clients are released before it. */
  private val ShutdownBound = 1.second
  /** A service that cannot be reached until a case makes it serve a manifest. */
  def unreachable: Resource[IO,ControlledEmbedding] = Resource.make(for
    socket <- IO.blocking { val socket = new Socket(); socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress,0)); socket }
    held <- Ref.of[IO,Option[Socket]](Some(socket))
    stop <- Ref.of[IO,Option[IO[Unit]]](None)
    state <- Ref.of[IO,State](State(None,Vector.empty,0,0,IO.unit,None,false))
  yield (new ControlledEmbedding(socket.getLocalPort,held,stop,state),held,stop)) { (_,held,stop) =>
    stop.getAndSet(None).flatMap(_.getOrElse(IO.unit)) *> held.getAndSet(None).flatMap(_.fold(IO.unit)(socket => IO.blocking(socket.close())))
  }.map(_._1)
  /** A service that serves `manifest`. */
  def serving(manifest: EmbeddingManifest): Resource[IO,ControlledEmbedding] = unreachable.evalTap(_.serve(manifest))
