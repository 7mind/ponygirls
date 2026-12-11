package ponygirls.retrieval.mongodb

import java.net.{InetAddress, ServerSocket, Socket}
import java.nio.{ByteBuffer, ByteOrder}
import java.nio.charset.StandardCharsets.US_ASCII
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import scala.concurrent.duration.FiniteDuration

/** Send the first getMore through a slow loopback link; MongoDB never spends its execution allowance on the delay. */
private final class SlowGetMore(serverPort: Int, delay: FiniteDuration) extends AutoCloseable {
  private val loopback = InetAddress.getLoopbackAddress
  private val listener = new ServerSocket(0, 16, loopback)
  private val sockets = new ConcurrentLinkedQueue[Socket]
  private val delayed = new AtomicBoolean(false)
  val port: Int = listener.getLocalPort

  private def close(socket: Socket): Unit = try socket.close() catch { case _: java.io.IOException => () }
  private def daemon(work: => Unit): Unit = {
    val thread = new Thread(() => work, "retrieval-get-more-proxy")
    thread.setDaemon(true)
    thread.start()
  }
  private val HeaderBytes = 16
  private val OpMsg = 2013
  private val CommandOffset = 10 // OP_MSG flags, section kind, BSON length, BSON element type
  private val getMore = "getMore\u0000".getBytes(US_ASCII)

  private def forward(client: Socket, server: Socket): Unit = {
    val from = client.getInputStream
    val to = server.getOutputStream
    var header = from.readNBytes(HeaderBytes)
    while (header.length == HeaderBytes) {
      val wire = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
      val body = from.readNBytes(wire.getInt(0) - HeaderBytes)
      val firstGetMore = wire.getInt(12) == OpMsg && body.length >= CommandOffset + getMore.length &&
        getMore.indices.forall(i => body(CommandOffset + i) == getMore(i)) && delayed.compareAndSet(false, true)
      if (firstGetMore) Thread.sleep(delay.toMillis)
      to.write(header)
      to.write(body)
      to.flush()
      header = from.readNBytes(HeaderBytes)
    }
  }

  daemon {
    try while (true) {
      val client = listener.accept()
      val server = new Socket(loopback, serverPort)
      sockets.add(client); sockets.add(server)
      daemon {
        try forward(client, server) catch { case _: java.io.IOException => () }
        finally { close(client); close(server) }
      }
      daemon {
        try { server.getInputStream.transferTo(client.getOutputStream); () } catch { case _: java.io.IOException => () }
        finally { close(client); close(server) }
      }
    } catch { case _: java.io.IOException => () }
  }

  def close(): Unit = { listener.close(); sockets.forEach(close) }
}
