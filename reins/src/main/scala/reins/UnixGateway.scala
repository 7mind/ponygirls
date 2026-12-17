package reins

import io.circe.{Json, parser}
import izumi.functional.bio.{BlockingIO2, Error2, F}
import reins.api.{NetworkRequest, NetworkState, NetworkStatus}

import java.net.{StandardProtocolFamily, UnixDomainSocketAddress}
import java.nio.ByteBuffer
import java.nio.channels.{SelectionKey, Selector, SocketChannel}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.PosixFilePermissions
import scala.concurrent.duration.*
import scala.util.Using

final case class GatewayConfig(socket: String)

/** A bounded exchange on the service-private socket. Never retry enrollment:
  * a lost reply doesn't establish whether the gateway consumed the key. */
final class UnixGateway[F[+_, +_]: Error2](config: GatewayConfig, blocking: BlockingIO2[F]) extends Gateway[F] {
  private val path = Path.of(config.socket)
  private val deadline = 5.seconds
  private val maxReplyBytes = 4096

  def exchange(owner: Owner, request: NetworkRequest): F[NetworkError, NetworkStatus] = {
    val (operation, key) = request match {
      case NetworkRequest.Status() => ("status", "")
      case NetworkRequest.Connect(authKey) => ("connect", authKey)
      case NetworkRequest.Disconnect() => ("disconnect", "")
    }
    val line = Json.obj("operation" -> Json.fromString(operation), "owner" -> Json.fromString(owner.actor), "authKey" -> Json.fromString(key)).noSpaces
    val lost = if (request == NetworkRequest.Status()) NetworkError.Unavailable else NetworkError.Uncertain
    blocking.syncBlocking(call(line + "\n")).leftMap(_ => lost).flatMap { reply =>
      F.fromEither(reply.flatMap(decode).getOrElse(Left(lost)))
    }
  }

  private def decode(line: String): Option[Either[NetworkError, NetworkStatus]] = parser.parse(line).toOption.flatMap { json =>
    val cursor = json.hcursor
    cursor.get[String]("error").toOption match {
      case Some("invalid") => Some(Left(NetworkError.Invalid))
      case Some("conflict") => Some(Left(NetworkError.Conflict))
      case Some("unavailable") => Some(Left(NetworkError.Unavailable))
      case Some(_) => None
      case None => for {
        state <- cursor.get[String]("state").toOption.flatMap {
          case "off" => Some(NetworkState.Off)
          case "connecting" => Some(NetworkState.Connecting)
          case "online" => Some(NetworkState.Online)
          case "failed" => Some(NetworkState.Failed)
          case _ => None
        }
        url <- cursor.get[String]("url").toOption
        if (if (state == NetworkState.Online) url.matches("https://[a-zA-Z0-9.-]+") else url.isEmpty)
      } yield Right(NetworkStatus(state, url))
    }
  }

  private def call(request: String): Option[String] = {
    if (!path.isAbsolute || !Files.isDirectory(path.getParent, LinkOption.NOFOLLOW_LINKS) ||
      Files.getPosixFilePermissions(path.getParent) != PosixFilePermissions.fromString("rwx------") ||
      Files.isSymbolicLink(path) || Files.getOwner(path) != Files.getOwner(path.getParent)) None
    else Using.resource(SocketChannel.open(StandardProtocolFamily.UNIX)) { socket =>
      Using.resource(Selector.open()) { selector =>
        val started = System.nanoTime()
        socket.configureBlocking(false)
        val key = socket.register(selector, SelectionKey.OP_CONNECT)
        def ready(operation: Int): Boolean = {
          val left = deadline.toNanos - (System.nanoTime() - started)
          key.interestOps(operation)
          selector.selectedKeys().clear()
          left > 0 && selector.select(math.max(1L, left.nanos.toMillis)) > 0
        }
        val connected = socket.connect(UnixDomainSocketAddress.of(path)) || (ready(SelectionKey.OP_CONNECT) && socket.finishConnect())
        val output = UTF_8.encode(request)
        while (connected && output.hasRemaining && ready(SelectionKey.OP_WRITE)) socket.write(output)
        if (output.hasRemaining) None
        else {
          val reply = ByteBuffer.allocate(maxReplyBytes)
          var end = false
          while (reply.hasRemaining && !end && ready(SelectionKey.OP_READ)) {
            val count = socket.read(reply)
            end = count < 0 || (count > 0 && reply.get(reply.position() - 1) == '\n'.toByte)
          }
          Option.when(end && reply.position() > 0 && reply.get(reply.position() - 1) == '\n'.toByte)(UTF_8.newDecoder().decode(reply.flip()).toString)
        }
      }
    }
  }
}
