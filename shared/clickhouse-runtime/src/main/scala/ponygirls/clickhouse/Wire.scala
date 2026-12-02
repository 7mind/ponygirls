package ponygirls.clickhouse

import java.io.IOException
import java.net.{URI, URLEncoder}
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.time.Duration as JavaDuration
import java.util.concurrent.{CancellationException, ExecutionException, Flow, TimeUnit, TimeoutException}
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.runtime.{CredentialFile, RuntimeFailure}
import scala.concurrent.duration.*

/** Where the HTTP interface of one ClickHouse server is, the database every statement runs in and who asks. The password
  * is read from its file for every request (a rotated file serves the next statement), never from the environment or
  * from the URI.
  */
final case class Endpoint(uri: URI, database: String, user: String, passwordFile: Option[Path]) {
  def validate(): Unit = {
    require(uri.getScheme == "http" || uri.getScheme == "https", "invalid ClickHouse URI")
    require(uri.getHost != null && uri.getUserInfo == null && uri.getRawQuery == null && uri.getRawFragment == null, "invalid ClickHouse URI")
    require(uri.getRawPath == null || uri.getRawPath.isEmpty || uri.getRawPath == "/", "invalid ClickHouse URI")
    require(database.matches(Endpoint.Identifier), "invalid database name")
    // The user travels as the value of an HTTP header: no control character and nothing beyond U+00FF.
    require(user.nonEmpty && user.length <= 128 && !user.exists(c => c.isControl || c > 0xFF), "invalid ClickHouse user")
    require(passwordFile.forall(_.isAbsolute), "password file must be absolute")
  }
  override def toString: String = "Endpoint(<redacted>)"
}
object Endpoint {
  /** Names the engine writes into statements unquoted: a database, a table, a column. */
  val Identifier = "[A-Za-z_][A-Za-z0-9_]{0,63}"
}

/** One request of ClickHouse's HTTP interface: the query string, the body, and how long the client waits for the whole
  * answer. */
final case class WireRequest(query: List[(String, String)], body: Array[Byte], contentType: Option[String], within: FiniteDuration) {
  /** The target of the request as its line holds it: `/?` and the fields of the query string, each a name and a value
    * in their encoded form. What the server's limits on a request's line are held against ([[RequestLimits]]). */
  private[clickhouse] def target: String = query.map((name, value) => WireRequest.encoded(name) + "=" + WireRequest.encoded(value)).mkString("/?", "&", "")
}
object WireRequest {
  /** A name or a value of a field as a request's line holds it: a letter, a digit and `.`, `-`, `*`, `_` as they are,
    * a space as `+`, every other byte of the UTF-8 form as `%XX`. */
  private[clickhouse] def encoded(text: String): String = URLEncoder.encode(text, StandardCharsets.UTF_8)
}
/** The answer: the status, `X-ClickHouse-Exception-Code`, `X-ClickHouse-Summary`, `X-ClickHouse-Query-Id` and the whole
  * body. */
final case class WireAnswer(status: Int, exceptionCode: Option[String], summary: Option[String], queryId: Option[String], body: Array[Byte])
/** No complete answer arrived. The request may or may not have reached the server, and a statement the server received
  * runs to its end there whatever the client does (design 2.8). */
final case class WireLost(reason: WireLost.Reason) extends RuntimeException(reason.toString)
object WireLost {
  enum Reason {
    /** The answer was not complete at the request's deadline. */
    case Deadline
    /** The connection failed, broke or was refused. */
    case Connection
    /** The password file could not be read, or its password cannot be the value of an HTTP header: the request was
      * not sent. */
    case Credential
  }
}

/** The one port between the engine and a server (design section 7): a request in; the status, the exception code, the
  * query id the answer names and the body out. `send` blocks until the answer is complete or the request's deadline passed, and sends a request at
  * most once: an implementation never repeats one on its own.
  */
trait Wire {
  /** @throws WireLost when no complete answer arrived in time */
  def send(request: WireRequest): WireAnswer
}

/** The wire over the JDK's `java.net.http.HttpClient`, HTTP/1.1, no redirect, no proxy.
  *
  * Repeats. The JDK client repeats a request on its own in two cases (`jdk.internal.net.http.MultiExchange`): once when
  * the connection attempt fails, before any byte was sent; and once when a kept connection turns out closed before an
  * answer, for `GET` and `HEAD` only unless `jdk.httpclient.enableAllMethodRetry` is set. Every request here is a `POST`
  * with a body that can be sent once ([[HttpWire.OnceBody]]): a second subscription to it, which is what a repeat would
  * be, fails the exchange instead of sending the statement again. So a statement reaches a server at most once whatever
  * the client's own rules are.
  *
  * Deadline. The wait for the whole answer, body included, ends at the request's deadline; the exchange is then
  * cancelled, which closes its connection. That does not stop the statement on the server (design 2.8): the engine
  * bounds it there with `max_execution_time`.
  */
final class HttpWire private (endpoint: Endpoint, http: HttpClient, maxAnswerBytes: Long) extends Wire with AutoCloseable {
  private val base = endpoint.uri.toString.stripSuffix("/")

  def send(request: WireRequest): WireAnswer = exchange(HttpWire.Method, request)

  /** `method` is always `POST` in the engine; the suites also send a `GET`, the request the JDK client would repeat. */
  private[clickhouse] def exchange(method: String, request: WireRequest): WireAnswer = {
    require(request.body.nonEmpty, "a request has a body")
    val builder = HttpRequest.newBuilder(URI.create(base + request.target)).version(HttpClient.Version.HTTP_1_1)
      .method(method, new HttpWire.OnceBody(request.body)).header("X-ClickHouse-User", endpoint.user)
    endpoint.passwordFile.foreach { file =>
      val password = HttpWire.password(file)
      // The client's own refusal of a header value quotes the value: it never leaves this method.
      try builder.header("X-ClickHouse-Key", password) catch { case _: IllegalArgumentException => throw WireLost(WireLost.Reason.Credential) }
    }
    request.contentType.foreach(builder.header("Content-Type", _))
    val pending = http.sendAsync(builder.build(), HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), maxAnswerBytes))
    try {
      val answer = pending.get(request.within.toNanos, TimeUnit.NANOSECONDS)
      def header(name: String): Option[String] = { val value = answer.headers.firstValue(name); if (value.isPresent) Some(value.get) else None }
      WireAnswer(answer.statusCode, header("X-ClickHouse-Exception-Code"), header("X-ClickHouse-Summary"), header("X-ClickHouse-Query-Id"), answer.body)
    } catch {
      case _: TimeoutException =>
        pending.cancel(true)
        throw WireLost(WireLost.Reason.Deadline)
      case _: ExecutionException | _: CancellationException => throw WireLost(WireLost.Reason.Connection)
      case _: InterruptedException =>
        pending.cancel(true)
        Thread.currentThread().interrupt()
        throw WireLost(WireLost.Reason.Connection)
    }
  }

  /** Ends the client: its connections close and its threads stop. Requests still under way fail. */
  def close(): Unit = {
    http.shutdownNow()
    http.close()
  }
}
object HttpWire {
  private val Method = "POST"

  def apply(endpoint: Endpoint, connectTimeout: FiniteDuration, maxAnswerBytes: Long): HttpWire = {
    endpoint.validate()
    require(connectTimeout >= 1.millis && connectTimeout <= 1.hour, "invalid connect timeout")
    require(maxAnswerBytes > 0, "invalid answer bound")
    val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).followRedirects(HttpClient.Redirect.NEVER)
      .proxy(HttpClient.Builder.NO_PROXY).connectTimeout(JavaDuration.ofNanos(connectTimeout.toNanos)).build()
    new HttpWire(endpoint, http, maxAnswerBytes)
  }

  /** Whether a character can be part of the value of an HTTP header as the JDK's client takes one: tab, and U+0020 to
    * U+00FF without U+007F. */
  private[clickhouse] def headerCharacter(c: Char): Boolean = c == '\t' || (c >= ' ' && c <= 0xFF && c != 0x7F)
  /** The password of a request, read from its file at each request. A file that cannot be read, and a password that
    * cannot travel as the value of a header, is a credential that cannot be used ([[WireLost.Reason.Credential]]): no
    * request is built for it, and the failure holds no character of it. */
  private[clickhouse] def password(file: java.nio.file.Path): String = {
    val read = try CredentialFile.read(file) catch { case _: RuntimeFailure => throw WireLost(WireLost.Reason.Credential) }
    if (!read.forall(headerCharacter)) throw WireLost(WireLost.Reason.Credential)
    read
  }

  /** A body that is sent once. The JDK client subscribes to a request's body each time it sends the request. */
  private[clickhouse] final class OnceBody(bytes: Array[Byte]) extends HttpRequest.BodyPublisher {
    private val taken = new AtomicBoolean(false)
    private val delegate = HttpRequest.BodyPublishers.ofByteArray(bytes)
    def contentLength(): Long = delegate.contentLength()
    def subscribe(subscriber: Flow.Subscriber[? >: ByteBuffer]): Unit =
      if (taken.compareAndSet(false, true)) delegate.subscribe(subscriber)
      else {
        subscriber.onSubscribe(new Flow.Subscription {
          def request(count: Long): Unit = ()
          def cancel(): Unit = ()
        })
        subscriber.onError(new IOException("a statement is sent once"))
      }
  }
}
