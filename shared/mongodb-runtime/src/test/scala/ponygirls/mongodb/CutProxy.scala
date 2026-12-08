package ponygirls.mongodb

import java.io.{InputStream, OutputStream}
import java.net.{InetAddress, ServerSocket, Socket}
import java.nio.charset.StandardCharsets.US_ASCII
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference

/** A loopback TCP proxy before the owned server, for the cases of a commit whose answer is lost: it passes bytes both
  * ways until it is armed, and then cuts every connection at the next commit a client sends, having passed the commit
  * on to the server ([[CutProxy.Cut.AfterCommit]]: the server commits, the client is not told) or not
  * ([[CutProxy.Cut.BeforeCommit]]: the server never sees it). From the cut on it takes no connection until [[heal]]. */
final class CutProxy(serverPort: Int) extends AutoCloseable {
  private val listener = new ServerSocket(0, 50, InetAddress.getLoopbackAddress)
  private val sockets = new ConcurrentLinkedQueue[Socket]
  private val armed = new AtomicReference[Option[CutProxy.Cut]](None)
  @volatile private var down = false
  /** From the moment a commit is to be cut: nothing the server sends reaches a client any more. */
  @volatile private var mute = false
  val port: Int = listener.getLocalPort
  def arm(cut: CutProxy.Cut): Unit = armed.set(Some(cut))
  def heal(): Unit = { mute = false; down = false }

  private def close(socket: Socket): Unit = try socket.close() catch { case _: java.io.IOException => () }
  private def cutAll(): Unit = { down = true; sockets.forEach(close) }
  private def pump(from: InputStream, to: OutputStream, client: Boolean): Unit = {
    val buffer = new Array[Byte](1 << 16)
    try {
      var read = from.read(buffer)
      while (read >= 0) {
        val commit = client && new String(buffer, 0, read, US_ASCII).contains(CutProxy.Commit)
        armed.get match {
          // The reference read is the one compared: an equal `Some` of its own would never be the one stored.
          case current @ Some(cut) if commit && armed.compareAndSet(current, None) =>
            mute = true
            if (cut == CutProxy.Cut.AfterCommit) { to.write(buffer, 0, read); to.flush(); Thread.sleep(CutProxy.ServerTime) }
            cutAll()
          case _ => if (client || !mute) { to.write(buffer, 0, read); to.flush() }
        }
        read = from.read(buffer)
      }
    } catch { case _: java.io.IOException => () }
  }
  private def daemon(name: String)(work: => Unit): Unit = { val thread = new Thread(() => work, name); thread.setDaemon(true); thread.start() }

  daemon("cut-proxy-accept") {
    try while (true) {
      val client = listener.accept()
      if (down) close(client)
      else {
        val server = new Socket(InetAddress.getLoopbackAddress, serverPort)
        sockets.add(client); sockets.add(server)
        daemon("cut-proxy-up") { pump(client.getInputStream, server.getOutputStream, client = true); close(client); close(server) }
        daemon("cut-proxy-down") { pump(server.getInputStream, client.getOutputStream, client = false); close(client); close(server) }
      }
    } catch { case _: java.io.IOException => () }
  }
  def close(): Unit = { listener.close(); sockets.forEach(close) }
}
object CutProxy {
  enum Cut { case BeforeCommit, AfterCommit }
  /** The name of the command as it travels in a client's message. */
  private val Commit = "commitTransaction"
  /** How long the server is given to commit before the connections are cut, in milliseconds. */
  private val ServerTime = 500L
}
