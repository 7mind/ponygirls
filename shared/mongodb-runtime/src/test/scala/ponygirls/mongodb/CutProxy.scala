package ponygirls.mongodb

import java.io.{InputStream, OutputStream}
import java.net.{InetAddress, ServerSocket, Socket}
import java.nio.{ByteBuffer, ByteOrder}
import java.nio.charset.StandardCharsets.US_ASCII
import java.util.concurrent.{ConcurrentHashMap, ConcurrentLinkedQueue}
import java.util.concurrent.atomic.AtomicReference
import org.bson.{BsonDocument, RawBsonDocument}
import scala.jdk.CollectionConverters.*

/** A loopback TCP proxy before the owned server, for the cases of a unit whose end is lost: it passes bytes both ways
  * until it is armed, and then cuts every connection at the next command of the armed kind that a client sends, a
  * commit or an abort, having passed the command on to the server or not ([[CutProxy.Cut]]). From the cut on it
  * takes no connection until [[heal]], so a second try of the command does not reach the server either. */
final class CutProxy(serverPort: Int) extends AutoCloseable {
  private val listener = new ServerSocket(0, 50, InetAddress.getLoopbackAddress)
  private val sockets = new ConcurrentLinkedQueue[Socket]
  import CutProxy.*
  private val armed = new AtomicReference[Option[Armed]](None)
  private val beforeDispatch = new AtomicReference[Option[(String, () => Unit)]](None)
  private val awaited = new ConcurrentLinkedQueue[(String, () => Unit)]
  private val replyActions = new ConcurrentHashMap[Int, () => Unit]
  private val recording = new AtomicReference[Option[ConcurrentLinkedQueue[BsonDocument]]](None)
  @volatile private var down = false
  /** From the moment a command is to be cut: nothing the server sends reaches a client any more. */
  @volatile private var mute = false
  val port: Int = listener.getLocalPort
  def arm(cut: Cut): Unit = armed.set(Some(Armed(cut, None)))
  /** Pass all commands until `command` has been forwarded, then cut as with [[arm]]. */
  def armAfter(command: String, cut: Cut): Unit = armed.set(Some(Armed(cut, Some(command))))
  /** Runs once before forwarding a command with this name. */
  def before(command: String)(work: => Unit): Unit = beforeDispatch.set(Some(command -> (() => work)))
  /** Queues an action for the reply to the next matching command, before it reaches the client. */
  def onReply(command: String)(work: => Unit): Unit = { awaited.add(command -> (() => work)); () }
  /** Records the actual cursor replies to `work` before forwarding them. */
  def cursorReplies[A](work: => A): (A, Vector[BsonDocument]) = {
    val cursors = new ConcurrentLinkedQueue[BsonDocument]
    require(recording.compareAndSet(None, Some(cursors)), "the proxy is already recording replies")
    try (work, cursors.iterator().asScala.toVector) finally recording.set(None)
  }
  def heal(): Unit = { mute = false; down = false }

  private def close(socket: Socket): Unit = try socket.close() catch { case _: java.io.IOException => () }
  private def cutAll(): Unit = { down = true; sockets.forEach(close) }
  private def messages(from: InputStream)(use: (Int, Array[Byte]) => Unit): Unit = {
    var header = from.readNBytes(HeaderBytes)
    while (header.length == HeaderBytes) {
      val wire = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
      val length = wire.getInt(0)
      if (length < HeaderBytes || length > MaxMessageBytes) throw new java.io.IOException("invalid MongoDB message length")
      val message = java.util.Arrays.copyOf(header, length)
      if (from.readNBytes(message, HeaderBytes, length - HeaderBytes) != length - HeaderBytes) throw new java.io.EOFException
      use(wire.getInt(12), message)
      header = from.readNBytes(HeaderBytes)
    }
  }
  private def requests(from: InputStream, to: OutputStream): Unit = messages(from) { (opcode, message) =>
    def pass(): Unit = { to.write(message); to.flush() }
    lazy val command = if (opcode == OpMsg) commandName(message) else ""
    beforeDispatch.get match {
      case current @ Some((kind, work)) if command == kind && beforeDispatch.compareAndSet(current, None) => work()
      case _ => ()
    }
    val awaiting = awaited.peek()
    if (awaiting != null && command == awaiting._1 && awaited.remove(awaiting)) {
      replyActions.put(ByteBuffer.wrap(message).order(ByteOrder.LITTLE_ENDIAN).getInt(4), awaiting._2)
    }
    armed.get match {
      case current @ Some(Armed(cut, None)) if command == cut.command && armed.compareAndSet(current, None) =>
        mute = true
        if (cut.passed) { pass(); Thread.sleep(ServerTime) }
        cutAll()
      case current @ Some(Armed(cut, Some(after))) if command == after =>
        pass()
        armed.compareAndSet(current, Some(Armed(cut, None)))
      case _ => pass()
    }
  }
  private def replies(from: InputStream, to: OutputStream): Unit = messages(from) { (opcode, message) =>
    if (!mute) {
      Option(replyActions.remove(ByteBuffer.wrap(message).order(ByteOrder.LITTLE_ENDIAN).getInt(8))).foreach(_())
      if (opcode == OpMsg) recording.get.foreach { cursors =>
        val reply = new RawBsonDocument(message, BodyOffset, ByteBuffer.wrap(message).order(ByteOrder.LITTLE_ENDIAN).getInt(BodyOffset))
        Option(reply.getDocument("cursor", null)).foreach(cursors.add)
      }
      to.write(message); to.flush()
    }
  }
  private def pump(client: Socket, server: Socket)(work: => Unit): Unit =
    try work catch { case _: java.io.IOException => () } finally { close(client); close(server) }
  private def daemon(name: String)(work: => Unit): Unit = { val thread = new Thread(() => work, name); thread.setDaemon(true); thread.start() }

  daemon("cut-proxy-accept") {
    try while (true) {
      val client = listener.accept()
      if (down) close(client)
      else {
        val server = new Socket(InetAddress.getLoopbackAddress, serverPort)
        sockets.add(client); sockets.add(server)
        daemon("cut-proxy-up") { pump(client, server)(requests(client.getInputStream, server.getOutputStream)) }
        daemon("cut-proxy-down") { pump(client, server)(replies(server.getInputStream, client.getOutputStream)) }
      }
    } catch { case _: java.io.IOException => () }
  }
  def close(): Unit = { listener.close(); sockets.forEach(close) }
}
object CutProxy {
  private final case class Armed(cut: Cut, after: Option[String])
  private val HeaderBytes = 16
  private val MaxMessageBytes = 48_000_000
  private val OpMsg = 2013
  private val BodyOffset = HeaderBytes + 5 // flags (4) and section kind (1)
  /** The fixture uses uncompressed OP_MSG commands. Read the first BSON key of the kind-0 body, not the data:
    * a substring in a document (or in a partial TCP read) does not identify a command. */
  private def commandName(message: Array[Byte]): String = {
    val key = BodyOffset + 5 // BSON size (4) and first element type (1)
    if (message.length <= key || message(HeaderBytes + 4) != 0 || message(key - 1) == 0) ""
    else {
      val end = message.indexOf(0.toByte, key)
      if (end < 0) "" else new String(message, key, end - key, US_ASCII)
    }
  }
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
