package ponygirls.mongodb

import java.io.{InputStream, OutputStream}
import java.net.{InetAddress, ServerSocket, Socket}
import java.nio.charset.StandardCharsets.US_ASCII
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference

/** A loopback TCP proxy before the owned server, for the cases of a unit whose end is lost: it passes bytes both ways
  * until it is armed, and then cuts every connection at the next command of the armed kind that a client sends, a
  * commit or an abort, having passed the command on to the server or not ([[CutProxy.Cut]]). From the cut on it
  * takes no connection until [[heal]], so a second try of the command does not reach the server either. */
final class CutProxy(serverPort: Int) extends AutoCloseable {
  private val listener = new ServerSocket(0, 50, InetAddress.getLoopbackAddress)
  private val sockets = new ConcurrentLinkedQueue[Socket]
  private val armed = new AtomicReference[Option[CutProxy.Cut]](None)
  @volatile private var down = false
  /** From the moment a command is to be cut: nothing the server sends reaches a client any more. */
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
        armed.get match {
          // The reference read is the one compared: an equal `Some` of its own would never be the one stored.
          case current @ Some(cut) if client && new String(buffer, 0, read, US_ASCII).contains(cut.command) && armed.compareAndSet(current, None) =>
            mute = true
            if (cut.passed) { to.write(buffer, 0, read); to.flush(); Thread.sleep(CutProxy.ServerTime) }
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
  /** Where the proxy cuts: `command` is the name of the command as it travels in a client's message, and `passed`
    * says whether the server gets the message before the connections are cut. */
  enum Cut(val command: String, val passed: Boolean) {
    /** The server never sees the commit. */
    case BeforeCommit extends Cut("commitTransaction", false)
    /** The server commits, and the client is not told. */
    case AfterCommit extends Cut("commitTransaction", true)
    /** The server never sees the abort of a transaction: the transaction stays open there. */
    case BeforeAbort extends Cut("abortTransaction", false)
  }
  /** How long the server is given to commit before the connections are cut, in milliseconds. */
  private val ServerTime = 500L
}
