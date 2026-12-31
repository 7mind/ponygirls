package reins

import izumi.functional.bio.{BlockingIO2, Error2, F}
import ponygirls.wire.Ueba
import reins.api.{GatewayReply, GatewayRequest, NetworkFailure, NetworkRequest, NetworkState, NetworkStatus}

import java.net.{StandardProtocolFamily, UnixDomainSocketAddress}
import java.nio.ByteBuffer
import java.nio.channels.{SelectionKey, Selector, SocketChannel}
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
  private val maxRequestBytes = 8192
  private val maxReplyBytes = 4096

  def exchange(owner: Owner, request: NetworkRequest): F[NetworkError, NetworkStatus] = {
    val lost = if (request == NetworkRequest.Status()) NetworkError.Unavailable else NetworkError.Uncertain
    blocking.syncBlocking(call(Ueba.encode(GatewayRequest.codecUeba, GatewayRequest(owner.actor, request)))).leftMap(_ => lost).flatMap { reply =>
      F.fromEither(reply.flatMap(UnixGateway.decode).getOrElse(Left(lost)))
    }
  }

  private def call(request: Array[Byte]): Option[Array[Byte]] = {
    if (request.length > maxRequestBytes || !path.isAbsolute || !Files.isDirectory(path.getParent, LinkOption.NOFOLLOW_LINKS) ||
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
        val output = ByteBuffer.wrap(request)
        while (connected && output.hasRemaining && ready(SelectionKey.OP_WRITE)) socket.write(output)
        if (output.hasRemaining) None
        else {
          // EOF delimits each direction; never accept a reply prefix on timeout or overflow.
          socket.shutdownOutput()
          val reply = ByteBuffer.allocate(maxReplyBytes + 1)
          var end = false
          while (reply.hasRemaining && !end && ready(SelectionKey.OP_READ)) end = socket.read(reply) < 0
          Option.when(end)(java.util.Arrays.copyOf(reply.array(), reply.position()))
        }
      }
    }
  }
}

object UnixGateway {
  // The gateway's words for a failed enrollment and its bound on the coordination server's text (tsnet/README.md).
  private val failures = Map(
    "unreachable" -> NetworkFailure.Unreachable, "refused" -> NetworkFailure.Refused,
    "approval-pending" -> NetworkFailure.ApprovalPending, "magicdns-off" -> NetworkFailure.MagicDnsOff,
    "https-off" -> NetworkFailure.HttpsOff, "node-invalid" -> NetworkFailure.NodeInvalid,
    "timeout" -> NetworkFailure.Timeout, "internal" -> NetworkFailure.Internal,
  )
  private val detailShape = "[ -~]{1,200}"

  /** Unknown reason codes leave the failure unexplained, not the status itself. */
  private[reins] def decode(bytes: Array[Byte]): Option[Either[NetworkError, NetworkStatus]] =
    Ueba.decode(GatewayReply.codecUeba, bytes).toOption.flatMap {
      case GatewayReply.Invalid() => Some(Left(NetworkError.Invalid))
      case GatewayReply.Conflict() => Some(Left(NetworkError.Conflict))
      case GatewayReply.Unavailable() => Some(Left(NetworkError.Unavailable))
      case GatewayReply.Status(state, url, reason, words) =>
        val validUrl = if (state == NetworkState.Online) url.matches("https://[a-zA-Z0-9.-]+") else url.isEmpty
        val failure = if (state == NetworkState.Failed) reason.flatMap(failures.get) else None
        val detail = if (failure.contains(NetworkFailure.Refused)) words else None
        Option.when(validUrl && detail.forall(_.matches(detailShape)))(Right(NetworkStatus(state, url, failure, detail)))
    }
}
