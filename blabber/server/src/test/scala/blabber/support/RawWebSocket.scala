package blabber.support

import blabber.api
import cats.effect.IO
import ponygirls.wire.Ueba
import java.io.{DataInputStream, InputStream}
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.{MessageDigest, SecureRandom}
import java.util.Base64

/** One frame as it arrived from the server. */
final case class RawFrame(opcode: Int, fin: Boolean, payload: Array[Byte]) {
  def text: String = new String(payload, StandardCharsets.UTF_8)
  /** The status code of a close frame. */
  def closeCode: Int = ((payload(0) & 0xff) << 8) | (payload(1) & 0xff)
}
object RawFrame {
  val Continuation = 0
  val Text = 1
  val Binary = 2
  val Close = 8
  val Ping = 9
  val Pong = 10
}

/** What the server answered an upgrade request with when it did not switch protocols. */
final case class Refusal(status: Int, body: api.Failure) {
  override def toString: String = s"Refusal($status)"
}

/** A WebSocket client (RFC 6455) over a plain socket that does only what a test tells it: it answers no ping by itself,
  * and it sends frames a browser would not. Its frames are masked, as a client's must be. */
/** `renewed`: the server's 101 answer set a session cookie with a value (nothing of it is kept). */
final class RawWebSocket private (socket: Socket, in: DataInputStream, val renewed: Boolean) {
  private val random = new SecureRandom()

  def send(opcode: Int, payload: Array[Byte], fin: Boolean): IO[Unit] = declaring(opcode, payload.length.toLong, payload, fin)
  /** A frame whose header declares `length` bytes, of which only `payload` is sent. */
  def declaring(opcode: Int, length: Long, payload: Array[Byte], fin: Boolean): IO[Unit] = IO.blocking {
    val header = new java.io.ByteArrayOutputStream()
    header.write((if (fin) 0x80 else 0) | opcode)
    if (length < 126) header.write(0x80 | length.toInt)
    else if (length < 65536) { header.write(0x80 | 126); header.write((length >> 8).toInt); header.write((length & 0xff).toInt) }
    else { header.write(0x80 | 127); (7 to 0 by -1).foreach(i => header.write(((length >> (8 * i)) & 0xff).toInt)) }
    val mask = new Array[Byte](4)
    random.nextBytes(mask)
    header.write(mask)
    header.write(payload.indices.map(i => (payload(i) ^ mask(i % 4)).toByte).toArray)
    socket.getOutputStream.write(header.toByteArray)
    socket.getOutputStream.flush()
  }
  def text(value: String): IO[Unit] = send(RawFrame.Text, value.getBytes(StandardCharsets.UTF_8), fin = true)
  def binary(frame: api.LiveFrame): IO[Unit] = send(RawFrame.Binary, Ueba.encode(api.LiveFrame.codecUeba, frame), fin = true)

  /** The next frame; fails when the connection ends first. */
  def frame: IO[RawFrame] = IO.blocking {
    val first = in.readUnsignedByte()
    val second = in.readUnsignedByte()
    if ((second & 0x80) != 0) throw new AssertionError("the server masked a frame")
    val length = second & 0x7f match {
      case 126 => in.readUnsignedShort().toLong
      case 127 => in.readLong()
      case small => small.toLong
    }
    val payload = new Array[Byte](length.toInt)
    in.readFully(payload)
    RawFrame(first & 0x0f, (first & 0x80) != 0, payload)
  }
  /** Whether the server has closed the connection: the next read sees its end. */
  def ended: IO[Boolean] = IO.blocking(in.read() < 0)
  def close: IO[Unit] = IO.blocking(socket.close())
}

object RawWebSocket {
  private val Guid = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
  def key(): String = {
    val bytes = new Array[Byte](16)
    new SecureRandom().nextBytes(bytes)
    Base64.getEncoder.encodeToString(bytes)
  }
  /** The headers of a valid upgrade request with `key`. */
  def upgrade(key: String): Vector[(String, String)] =
    Vector("Upgrade" -> "websocket", "Connection" -> "Upgrade", "Sec-WebSocket-Key" -> key, "Sec-WebSocket-Version" -> "13")

  /** `GET path` on a connection of its own to the loopback port with `headers` and `Host: host`: the socket once the server
    * switched protocols with the accept value of `key`, or the answer it gave instead. */
  def open(port: Int, host: String, path: String, key: String, headers: Vector[(String, String)]): IO[Either[Refusal, RawWebSocket]] = IO.blocking {
    val socket = new Socket("127.0.0.1", port)
    val request = (s"GET $path HTTP/1.1" +: s"Host: $host" +: headers.map((name, value) => s"$name: $value")).mkString("", "\r\n", "\r\n\r\n")
    socket.getOutputStream.write(request.getBytes(StandardCharsets.US_ASCII))
    socket.getOutputStream.flush()
    val in = new DataInputStream(socket.getInputStream)
    val head = responseHead(in)
    val lines = head.linesIterator.toVector
    val status = lines.head.split(" ")(1).toInt
    def header(name: String): Option[String] = lines.tail.collectFirst { case line if line.toLowerCase.startsWith(name.toLowerCase + ":") => line.drop(name.length + 1).trim }
    if (status == 101) {
      val expected = Base64.getEncoder.encodeToString(MessageDigest.getInstance("SHA-1").digest((key + Guid).getBytes(StandardCharsets.US_ASCII)))
      if (!header("Sec-WebSocket-Accept").contains(expected)) throw new AssertionError("no valid Sec-WebSocket-Accept")
      val renewed = lines.tail.exists { line =>
        val lower = line.toLowerCase
        lower.startsWith("set-cookie:") && { val value = line.drop("set-cookie:".length).trim; value.startsWith("blabber-dev=") && !value.startsWith("blabber-dev=;") }
      }
      Right(new RawWebSocket(socket, in, renewed))
    } else {
      val length = header("Content-Length").map(_.toInt).getOrElse(throw new AssertionError("no Content-Length"))
      val body = in.readNBytes(length)
      socket.close()
      if (!header("Content-Type").contains(Ueba.MediaType)) throw new AssertionError(s"upgrade refused with $status without UEBA")
      Left(Refusal(status, Ueba.decode(api.Failure.codecUeba, body).fold(throw _, identity)))
    }
  }
  private def responseHead(in: InputStream): String = {
    val head = new StringBuilder
    while (!head.endsWith("\r\n\r\n")) {
      val next = in.read()
      if (next < 0) throw new AssertionError("the connection ended inside a response head")
      head.append(next.toChar)
    }
    head.toString
  }
}
