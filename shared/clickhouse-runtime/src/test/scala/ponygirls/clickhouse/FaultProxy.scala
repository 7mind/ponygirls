package ponygirls.clickhouse

import java.net.{InetAddress, ServerSocket, Socket, URI}
import java.nio.charset.StandardCharsets
import java.util.concurrent.{ConcurrentLinkedDeque, ConcurrentLinkedQueue, CopyOnWriteArrayList, CountDownLatch}
import scala.jdk.CollectionConverters.*

/** What the proxy does to one request instead of passing it on. */
enum Fault {
  /** The request does not reach the server; the client's connection is closed. */
  case DropRequest
  /** The request reaches the server and runs to its end there; `then` runs, and the client's connection is closed
    * without the answer. */
  case DropAnswer(andThen: () => Unit)
  /** The request reaches the server without its last bytes, so the server cannot evaluate it yet; the client's
    * connection is closed. The rest is sent by [[Held.release]]. */
  case Hold(held: Held)
  /** The request waits in the proxy until the gate opens, then travels as usual. */
  case Pause(parked: CountDownLatch, gate: CountDownLatch)
  /** The request reaches the server and runs to its end there; the client gets the server's answer, its status line
    * and its headers as they came, with `body` in place of its own: what a server answers whose profile changes the
    * statement's result, or an intermediary that cuts a body short. */
  case Garble(body: String)
  /** The request reaches the server and runs to its end there; the client gets a 200 with `body` and none of the
    * server's headers in place of the server's answer: what a broken or foreign intermediary would send. */
  case Replace(body: String)
  /** The request does not reach the server; the client gets a 200 with `body` and none of the server's headers: an
    * intermediary that answers a statement by itself. */
  case Invent(body: String)
}

/** A request held back inside the server. */
final class Held {
  val arrived = new CountDownLatch(1)
  @volatile private var pending: Option[(Socket, Array[Byte])] = None
  private[clickhouse] def hold(server: Socket, rest: Array[Byte]): Unit = { pending = Some((server, rest)); arrived.countDown() }
  /** Sends the rest of the request; the server's whole answer as text (its status line, headers and body). */
  def release(): String = {
    val (server, rest) = pending.getOrElse(throw new IllegalStateException("no request is held"))
    try {
      server.getOutputStream.write(rest)
      server.getOutputStream.flush()
      new String(server.getInputStream.readAllBytes(), StandardCharsets.UTF_8)
    } finally server.close()
  }
  def abandon(): Unit = pending.foreach((server, _) => server.close())
}

/** A proxy between the engine's client and the owned server that injects faults deterministically: a fault is armed for
  * the next request that matches and used once. Every request travels on a connection of its own to the server, so the
  * server may be killed and started meanwhile. */
final class FaultProxy(upstream: URI) extends AutoCloseable {
  private val listener = new ServerSocket(0, 64, InetAddress.getLoopbackAddress)
  private val sockets = new ConcurrentLinkedQueue[Socket]
  private val armed = new ConcurrentLinkedDeque[(WireCall => Boolean, Fault)]
  private val passed = new CopyOnWriteArrayList[WireCall]
  val uri: URI = URI.create(s"http://127.0.0.1:${listener.getLocalPort}")

  /** The requests that reached the proxy, in order. */
  def calls: List[WireCall] = passed.asScala.toList
  def arm(matches: WireCall => Boolean, fault: Fault): Unit = { armed.add((matches, fault)); () }
  /** Faults that were armed and not used. */
  def unused: Int = armed.size

  private def daemon(body: => Unit): Unit = { Thread.ofPlatform().daemon().start(() => try body catch { case _: java.io.IOException => () }); () }
  daemon(while (true) {
    val client = listener.accept()
    sockets.add(client)
    daemon(try serve(client) finally client.close())
  })

  private def server(): Socket = {
    val socket = new Socket(upstream.getHost, upstream.getPort)
    sockets.add(socket)
    socket
  }
  /** The head with `Connection: close`: the server ends the connection after its answer, which is how the proxy
    * knows the answer is complete. */
  private def closing(head: Array[Byte]): Array[Byte] = head.dropRight(2) ++ "Connection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1)

  private def serve(client: Socket): Unit = WireCall.read(client.getInputStream) match {
    case Left(_) => ()
    case Right(call) =>
      passed.add(call)
      val fault = armed.asScala.find((matches, _) => matches(call)).filter(armed.remove).map(_._2)
      fault match {
        case Some(Fault.DropRequest) => ()
        case Some(Fault.Hold(held)) =>
          val socket = server()
          socket.getOutputStream.write(closing(call.head) ++ call.body.dropRight(FaultProxy.HeldBytes))
          socket.getOutputStream.flush()
          held.hold(socket, call.body.takeRight(FaultProxy.HeldBytes))
        case Some(Fault.DropAnswer(andThen)) =>
          val socket = server()
          try {
            socket.getOutputStream.write(closing(call.head) ++ call.body)
            socket.getOutputStream.flush()
            socket.getInputStream.readAllBytes()
          } finally socket.close()
          andThen()
        case Some(Fault.Garble(body)) =>
          val answer = new String(passed(call), StandardCharsets.ISO_8859_1)
          // The server's head without what frames its own body.
          val head = answer.take(answer.indexOf("\r\n\r\n")).split("\r\n").toList.filterNot(line => FaultProxy.Framing.exists(name => line.toLowerCase.startsWith(name)))
          own(client, head, body)
        case Some(Fault.Replace(body)) =>
          passed(call)
          own(client, List(FaultProxy.Ok), body)
        case Some(Fault.Invent(body)) => own(client, List(FaultProxy.Ok), body)
        case other =>
          other.foreach { case Fault.Pause(parked, gate) => parked.countDown(); Engines.await(gate); case _ => () }
          val socket = server()
          try {
            socket.getOutputStream.write(closing(call.head) ++ call.body)
            socket.getOutputStream.flush()
            socket.getInputStream.transferTo(client.getOutputStream)
            client.getOutputStream.flush()
          } finally socket.close()
      }
  }

  /** Sends the request to the server and returns its whole answer. */
  private def passed(call: WireCall): Array[Byte] = {
    val socket = server()
    try {
      socket.getOutputStream.write(closing(call.head) ++ call.body)
      socket.getOutputStream.flush()
      socket.getInputStream.readAllBytes()
    } finally socket.close()
  }
  /** An answer of the proxy's making: the lines of a head, then `body` as the whole body. */
  private def own(client: Socket, head: List[String], body: String): Unit = {
    val bytes = body.getBytes(StandardCharsets.UTF_8)
    val lines = head ++ List(s"Content-Length: ${bytes.length}", "Connection: close")
    client.getOutputStream.write((lines.mkString("\r\n") + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1) ++ bytes)
    client.getOutputStream.flush()
  }

  def close(): Unit = {
    listener.close()
    sockets.forEach(_.close())
  }
}
object FaultProxy {
  /** Bytes of a request's body that a hold keeps back: the end of its last row. */
  private val HeldBytes = 20
  private val Ok = "HTTP/1.1 200 OK"
  /** The header lines that say how an answer's body is framed: an answer with another body gets its own. */
  private val Framing = List("content-length:", "transfer-encoding:", "connection:")
  /** A block sent into `control`: a commit attempt or a void header. */
  def commit(call: WireCall): Boolean = call.parameter("query").contains("INSERT INTO control FORMAT JSONEachRow")
  /** The deduplication token a block travels under. */
  def token(call: WireCall): Option[String] = call.parameter("insert_deduplication_token")
  /** The read of a slot: the read-back, and the slot reads of the close and of the restart exit. */
  def slotRead(call: WireCall): Boolean = call.text.startsWith("SELECT groupArray(commit_id) AS holders FROM control")
  /** The head and the server's clock in one statement: the opening read of a unit, and the read of each round of the
    * close. */
  def headRead(call: WireCall): Boolean = call.text.startsWith("SELECT ifNull((SELECT seq FROM control")
  /** A point read at a snapshot. */
  def pointRead(call: WireCall): Boolean = call.text.startsWith("SELECT seq, key, deleted")
  /** Several reads in one statement at a snapshot (ReadView.getAll). */
  def allRead(call: WireCall): Boolean = call.text.startsWith("SELECT weight, arrayMap(r -> r.1, kept) AS kinds")
  /** What an intermediary that is not ClickHouse answers. */
  val Foreign = "<html><body>It works</body></html>"
}
