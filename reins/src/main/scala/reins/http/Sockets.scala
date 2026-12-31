package reins.http

import cats.effect.IO
import fs2.Stream
import izumi.functional.bio.Error2
import org.http4s.{Header, Headers, Request, Response, Status}
import org.http4s.server.websocket.WebSocketBuilder2
import org.http4s.websocket.WebSocketFrame
import org.typelevel.ci.CIString
import ponygirls.wire.Ueba
import scodec.bits.ByteVector
import reins.{Owner, Peer, Relay, Side, Wire}
import reins.api.{ClientFrame, ServerFrame}
import scala.concurrent.duration.*
import scala.util.control.NoStackTrace

trait Sockets {
  def upgrade(request: Request[IO], ws: WebSocketBuilder2[IO], side: Side, owner: Owner, current: IO[Boolean]): IO[Response[IO]]
}
object Sockets {
  private val Protocols = CIString("Sec-WebSocket-Protocol")
  val Heartbeat: FiniteDuration = 12.seconds
  private final case class End(code: Int) extends Exception with NoStackTrace
  private val Unauthorized = End(4401)
  private val Invalid = End(1008)
  private val Unavailable = End(1011)

  final class Live[F[+_, +_]: Error2](relay: Relay[F], boundary: Boundary[F]) extends Sockets {
    def upgrade(request: Request[IO], ws: WebSocketBuilder2[IO], side: Side, owner: Owner, current: IO[Boolean]): IO[Response[IO]] = {
      val protocols = request.headers.headers.filter(_.name == Protocols).flatMap(_.value.split(",", -1).map(_.trim))
      val required = side match {
        case Side.Browser => List(Wire.Protocol, "actor." + owner.actor)
        case Side.Bridge => List(Wire.Protocol)
      }
      if (protocols != required || request.uri.query.nonEmpty) IO.pure(Response[IO](Status.BadRequest))
      else ws.withHeaders(Headers(Header.Raw(Protocols, Wire.Protocol))).withHeartbeat(Heartbeat).withMaxMessageSize(Wire.FrameBytes)
        .build(incoming => exchange(side, owner, current, incoming))
    }

    private def exchange(side: Side, owner: Owner, current: IO[Boolean], incoming: Stream[IO, WebSocketFrame]): Stream[IO, WebSocketFrame] = {
      val authorize = current.flatMap(ok => IO.raiseUnless(ok)(Unauthorized))
      val acquire = authorize *> boundary.serve(relay.open(owner, side).attempt).flatMap {
        case Left(_) => IO.raiseError[Peer](Unavailable)
        case Right(peer) => IO.pure(peer)
      }
      // Do not register before the HTTP upgrade succeeds: an invalid handshake
      // or a dropped response never runs the WebSocket's finalizer.
      Stream.bracket(acquire)(peer => boundary.serve(relay.close(peer))).flatMap { peer =>
        val read = incoming.evalMap {
          case binary: WebSocketFrame.Binary if binary.last && binary.length <= Wire.FrameBytes =>
            Wire.decode(ClientFrame.codecUeba, binary.data.toArray) match {
              case Left(_) => IO.raiseError[Unit](Invalid)
              case Right(frame) => authorize *> boundary.serve(relay.receive(peer, frame).attempt).flatMap(r => IO.raiseWhen(r.isLeft)(Invalid))
            }
          case _: WebSocketFrame.Text => IO.raiseError[Unit](End(1003))
          case _ => IO.raiseError[Unit](Invalid)
        }.drain
        val write = Stream.repeatEval(boundary.serve(relay.next(peer))).unNoneTerminate.evalMap { frame =>
          authorize *> IO.defer {
            val bytes = Ueba.encode(ServerFrame.codecUeba, frame)
            if (bytes.length > Wire.FrameBytes) IO.raiseError[WebSocketFrame](End(1009))
            else IO.pure[WebSocketFrame](WebSocketFrame.Binary(ByteVector.view(bytes)))
          }
        }
        val check = Stream.awakeEvery[IO](Heartbeat).evalMap(_ => authorize *> boundary.serve(relay.pulse(peer)))
        write.mergeHaltBoth(read).concurrently(check)
      }.handleErrorWith { error =>
        val end = error match {
          case e: End => e
          case _ => Unavailable
        }
        Stream.eval(IO.fromEither(WebSocketFrame.Close(end.code)))
      }
    }
  }
}
