package reins

import cats.effect.{IO as Cats}
import com.comcast.ip4s.*
import distage.ModuleDef
import distage.plugins.PluginConfig
import izumi.distage.testkit.model.TestConfig
import org.http4s.HttpApp
import org.http4s.ember.server.EmberServerBuilder
import ponygirls.wire.Ueba
import reins.api.{ClientFrame, ServerFrame}
import reins.http.{Boundary, HttpPlugin, Sockets}
import zio.{IO, Scope, ZIO}

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.net.URI
import java.net.http.{HttpClient, WebSocket, WebSocketHandshakeException}
import java.util.concurrent.{CompletableFuture, CompletionStage, LinkedBlockingQueue}
import java.util.concurrent.atomic.AtomicBoolean

final class SocketSpec extends Conversations {
  override protected def config: TestConfig = super.config.copy(
    pluginConfig = PluginConfig.const(List(RelayPlugin, HttpPlugin)),
    moduleOverrides = super.config.moduleOverrides ++ new ModuleDef {
      make[SocketScene]
      make[SceneFactory].from[SocketScene]
    },
  )

  "The WebSocket edge" should {
    "check protocol and browser account before upgrading; reject a revoked socket without dispatching" in { (factory: SocketScene) =>
      ZIO.scoped(for {
        scene <- factory.start
        wrongAccount <- scene.connect(Side.Browser, Wire.Protocol, "different").either
        wrongVersion <- scene.connect(Side.Bridge, "reins.ueba.unknown", scene.actor).either
        legacy <- scene.connect(Side.Bridge, s"reins.${Wire.Version}", scene.actor).either
        browser <- scene.browser
        _ <- browser.read
        _ <- ZIO.succeed(scene.allowed.set(false))
        _ <- browser.send(Examples.ask)
        status <- browser.read.either
        _ <- ZIO.succeed {
          assert(List(wrongAccount, wrongVersion, legacy).forall(_.left.exists(_.isInstanceOf[WebSocketHandshakeException])))
          assert(status.left.exists { case SocketClosed(4401) => true; case _ => false })
        }
      } yield ()).timeoutFail(new AssertionError("socket not closed"))(zio.Duration.fromSeconds(10))
    }
    "accept a fragmented binary command but terminate on text even with a current handshake" in { (factory: SocketScene) =>
      ZIO.scoped(for {
        scene <- factory.start
        browser <- scene.connect(Side.Browser, Wire.Protocol, scene.actor)
        _ <- browser.read
        _ <- browser.fragmented(Examples.ask)
        result <- browser.read
        _ <- ZIO.succeed(assert(result == ServerFrame.Reply(Examples.ask.id, api.Result.Refused(api.Failure.Offline))))
        _ <- browser.text("""{"Watch":{"route":null}}""")
        status <- browser.read.either
        _ <- ZIO.succeed(assert(status == Left(SocketClosed(1003))))
      } yield ()).timeoutFail(new AssertionError("socket not closed"))(zio.Duration.fromSeconds(10))
    }
  }
}

final class SocketScene(boundary: Boundary[IO], sockets: Sockets) extends SceneFactory {
  def start: ZIO[Scope, Throwable, Running] = for {
    scope <- ZIO.service[Scope]
    allowed = new AtomicBoolean(true)
    actor = "owner"
    app = EmberServerBuilder.default[Cats].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get)
      .withMaxWebSocketMessageSize(Wire.FrameBytes).withHttpWebSocketApp { ws => HttpApp[Cats] { request =>
        val side = if (request.uri.path.renderString == "/bridge") Side.Bridge else Side.Browser
        sockets.upgrade(request, ws, side, Owner(actor), Cats(allowed.get()))
      }}.build
    server <- boundary.manage(app).toZIO
    client <- ZIO.acquireRelease(ZIO.attempt(HttpClient.newHttpClient()))(c => ZIO.attempt(c.close()).orDie)
  } yield new Running(server.address.getPort, scope, client, actor, allowed)
}

final case class SocketClosed(code: Int) extends Exception
trait SocketClient extends Client {
  def text(raw: String): IO[Throwable, Unit]
  def fragmented(frame: ClientFrame): IO[Throwable, Unit]
}
final class Running(port: Int, scope: Scope, http: HttpClient, val actor: String, val allowed: AtomicBoolean) extends Scene {
  def browser = connect(Side.Browser, Wire.Protocol, actor)
  def bridge = connect(Side.Bridge, Wire.Protocol, actor)
  def connect(side: Side, protocol: String, account: String): IO[Throwable, SocketClient] = {
    val path = if (side == Side.Browser) "browser" else "bridge"
    val builder = http.newWebSocketBuilder()
    if (side == Side.Browser) builder.subprotocols(protocol, s"actor.$account") else builder.subprotocols(protocol)
    val frames = new LinkedBlockingQueue[Either[Throwable, Array[Byte]]]
    val listener = new WebSocket.Listener {
      private val buffer = new ByteArrayOutputStream
      override def onText(socket: WebSocket, data: CharSequence, last: Boolean): CompletionStage[?] = {
        frames.add(Left(new AssertionError("unexpected text frame")))
        CompletableFuture.completedFuture(())
      }
      override def onBinary(socket: WebSocket, data: ByteBuffer, last: Boolean): CompletionStage[?] = {
        val chunk = new Array[Byte](data.remaining())
        data.get(chunk)
        buffer.write(chunk)
        if (last) { frames.add(Right(buffer.toByteArray)); buffer.reset() }
        socket.request(1)
        CompletableFuture.completedFuture(())
      }
      override def onClose(ws: WebSocket, code: Int, reason: String): CompletionStage[?] = {
        frames.add(Left(SocketClosed(code)))
        CompletableFuture.completedFuture(())
      }
      override def onError(ws: WebSocket, error: Throwable): Unit = frames.add(Left(error))
    }
    for {
      socket <- ZIO.fromCompletionStage(builder.buildAsync(URI.create(s"ws://127.0.0.1:$port/$path"), listener))
      _ <- scope.addFinalizer(ZIO.succeed(socket.abort()))
      _ <- ZIO.succeed(assert(socket.getSubprotocol == protocol))
    } yield new SocketClient {
      def text(raw: String) = ZIO.fromCompletionStage(socket.sendText(raw, true)).unit
      private def binary(bytes: Array[Byte], last: Boolean) = ZIO.fromCompletionStage(socket.sendBinary(ByteBuffer.wrap(bytes), last)).unit
      def send(frame: ClientFrame) = binary(Ueba.encode(ClientFrame.codecUeba, frame), true)
      def fragmented(frame: ClientFrame) = {
        val bytes = Ueba.encode(ClientFrame.codecUeba, frame)
        binary(bytes.take(1), false) *> binary(bytes.drop(1), true)
      }
      def read = for {
        bytes <- ZIO.attemptBlockingInterrupt(frames.take()).flatMap(ZIO.fromEither(_))
        frame <- ZIO.fromEither(Ueba.decode(ServerFrame.codecUeba, bytes))
      } yield frame
      def close = ZIO.fromCompletionStage(socket.sendClose(1000, "")).unit
    }
  }
}
