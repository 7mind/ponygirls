package ponygirls.clickhouse

import java.io.{ByteArrayOutputStream, InputStream, OutputStream}
import java.net.{InetAddress, ServerSocket, Socket, URI}
import java.nio.charset.StandardCharsets
import java.util.concurrent.{ConcurrentLinkedQueue, CopyOnWriteArrayList}
import java.util.concurrent.atomic.AtomicInteger
import scala.jdk.CollectionConverters.*

/** One HTTP/1.1 request as it travelled: its head (request line and header lines) and its body. */
final case class WireCall(method: String, target: String, headers: Map[String, String], head: Array[Byte], body: Array[Byte]) {
  def text: String = new String(body, StandardCharsets.UTF_8)
  /** A parameter of the query string, decoded. */
  def parameter(name: String): Option[String] = target.dropWhile(_ != '?').drop(1).split('&').toList.map(_.split("=", 2)).collectFirst {
    case Array(key, value) if java.net.URLDecoder.decode(key, StandardCharsets.UTF_8) == name => java.net.URLDecoder.decode(value, StandardCharsets.UTF_8)
  }
}
object WireCall {
  /** Right: a whole request. Left(true): the stream ended inside a request. Left(false): it ended before one. */
  def read(in: InputStream): Either[Boolean, WireCall] = {
    val head = new ByteArrayOutputStream
    var matched = 0
    while (matched < 4) {
      val next = in.read()
      if (next < 0) return Left(head.size > 0)
      head.write(next)
      matched = if (next == "\r\n\r\n".charAt(matched)) matched + 1 else if (next == '\r') 1 else 0
    }
    val lines = new String(head.toByteArray, StandardCharsets.ISO_8859_1).split("\r\n").toList
    val Array(method, target, _) = lines.head.split(" ", 3): @unchecked
    val headers = lines.tail.map(_.split(":", 2)).collect { case Array(name, value) => name.trim.toLowerCase -> value.trim }.toMap
    val length = headers.get("content-length").fold(0)(_.toInt)
    val body = in.readNBytes(length)
    if (body.length < length) Left(true) else Right(WireCall(method, target, headers, head.toByteArray, body))
  }
}

/** A server that answers by a script and records what reached it: connections, whole requests, and requests that ended
  * before their announced body. One thread per connection; [[close]] returns when every connection has ended. */
final class FakeServer(script: (Int, WireCall) => FakeServer.Reply) extends AutoCloseable {
  private val listener = new ServerSocket(0, 16, InetAddress.getLoopbackAddress)
  private val sockets = new ConcurrentLinkedQueue[Socket]
  private val threads = new CopyOnWriteArrayList[Thread]
  private val received = new CopyOnWriteArrayList[WireCall]
  val connections = new AtomicInteger
  val incomplete = new AtomicInteger
  def calls: List[WireCall] = received.asScala.toList
  val uri: URI = URI.create(s"http://127.0.0.1:${listener.getLocalPort}")

  private def daemon(body: => Unit): Unit = { threads.add(Thread.ofPlatform().daemon().start(() => try body catch { case _: java.io.IOException => () })); () }
  daemon(while (true) {
    val socket = listener.accept()
    sockets.add(socket)
    connections.incrementAndGet()
    daemon(serve(socket))
  })

  private def serve(socket: Socket): Unit = try {
    val (in, out) = (socket.getInputStream, socket.getOutputStream)
    var open = true
    while (open) WireCall.read(in) match {
      case Left(inside) =>
        if (inside) incomplete.incrementAndGet()
        open = false
      case Right(call) =>
        val index = synchronized { received.add(call); received.size }
        script(index, call) match {
          case FakeServer.Reply.Status(status, exception, queryId, body) =>
            val bytes = body.getBytes(StandardCharsets.UTF_8)
            val code = exception.fold("")(value => s"X-ClickHouse-Exception-Code: $value\r\n") + queryId.fold("")(value => s"X-ClickHouse-Query-Id: $value\r\n")
            out.write((s"HTTP/1.1 $status Scripted\r\nContent-Length: ${bytes.length}\r\n$code\r\n").getBytes(StandardCharsets.ISO_8859_1))
            out.write(bytes)
            out.flush()
          case FakeServer.Reply.Close => open = false
          case FakeServer.Reply.Silence => while (in.read() >= 0) (); open = false
        }
    }
  } finally socket.close()

  /** Waits until every connection has ended (the client closed it, or the script did). */
  def close(): Unit = {
    listener.close()
    threads.asScala.toList.foreach(_.join(FakeServer.CloseMillis))
    sockets.forEach(_.close())
  }
}
object FakeServer {
  private val CloseMillis = 10000L
  enum Reply {
    /** An answer, with the exception code and the query id it names in its headers; the connection stays open. */
    case Status(status: Int, exception: Option[String], queryId: Option[String], body: String)
    /** The connection is closed without an answer. */
    case Close
    /** No answer; the connection stays open until the client closes it. */
    case Silence
  }
  val ok: Reply = Reply.Status(200, None, None, "")
}

/** A wire that answers by a script and records its requests: the state machine of a unit without a server. */
final class ScriptedWire(script: WireRequest => WireAnswer) extends Wire {
  private val sent = new CopyOnWriteArrayList[WireRequest]
  def requests: List[WireRequest] = sent.asScala.toList
  def send(request: WireRequest): WireAnswer = {
    sent.add(request)
    script(request)
  }
}
