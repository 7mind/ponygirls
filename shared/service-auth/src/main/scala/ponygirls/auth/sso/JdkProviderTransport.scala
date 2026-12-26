package ponygirls.auth.sso

import cats.effect.IO
import distage.Lifecycle
import java.io.{ByteArrayOutputStream, IOException}
import java.net.http.{HttpClient, HttpRequest, HttpResponse, HttpTimeoutException}
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.security.KeyStore
import java.util.concurrent.{CompletableFuture, CompletionStage, ExecutorService, Executors, Flow as Reactive}
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.{SSLContext, TrustManagerFactory}
import ponygirls.auth.boundary.TrustAnchors
import ponygirls.runtime.CheckedIO
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*

/** The provider calls of a process over the JDK's client: HTTP/1.1, `https` only, no redirect followed, the proxy of
  * the JDK's default selector. One answer is whole within `bounds.request` and `bounds.body`, or it is a failure. It
  * keeps one client for each trust it was asked with, the eight used last. */
final class JdkProviderTransport private (bounds: TransportBounds, executor: ExecutorService) extends ProviderTransport[CheckedIO] {
  import JdkProviderTransport.*

  // In the order of their last use.
  private val clients = new java.util.LinkedHashMap[Trust, HttpClient](Clients, 0.75f, true)

  private def client(trust: Trust): Option[HttpClient] = clients.synchronized {
    Option(clients.get(trust)).orElse {
      val made = context(trust).map { ssl =>
        val builder = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).followRedirects(HttpClient.Redirect.NEVER)
          .connectTimeout(bounds.connect).executor(executor)
        ssl.fold(builder)(builder.sslContext).build()
      }
      made.foreach { client =>
        clients.put(trust, client)
        if (clients.size > Clients) {
          val eldest = clients.entrySet().iterator()
          // The calls it is making end by themselves; it takes no other.
          eldest.next().getValue.shutdown()
          eldest.remove()
        }
      }
      made
    }
  }

  def exchange(request: ProviderRequest): CheckedIO[TransportFailure, ProviderResponse] =
    if (!ProviderUrls.callable(request.url)) IO.pure(Left(TransportFailure.Refused))
    else IO.blocking(built(request).flatMap(call => client(request.trust).map(_ -> call))).flatMap {
      case None => IO.pure(Left(TransportFailure.Refused))
      case Some((client, call)) =>
        val overflow = new AtomicBoolean(false)
        // Cancelling the fiber, which the bound on the whole answer does too, cancels the future and with it the call.
        IO.fromCompletableFuture(IO(client.sendAsync(call, (_: HttpResponse.ResponseInfo) => new LimitedBody(bounds.body, overflow))))
          .map(response => Right(ProviderResponse(response.statusCode(), response.headers().firstValue("Content-Type").toScala, response.body())))
          .recover {
            case _: IOException if overflow.get => Left(TransportFailure.TooLarge)
            case _: HttpTimeoutException => Left(TransportFailure.TimedOut)
            case _: IOException => Left(TransportFailure.Unreachable)
          }
          .timeoutTo(FiniteDuration(bounds.request.toNanos, scala.concurrent.duration.NANOSECONDS), IO.pure(Left(TransportFailure.TimedOut)))
    }

  private def built(request: ProviderRequest): Option[HttpRequest] = try {
    val builder = HttpRequest.newBuilder(request.url).timeout(bounds.request)
    request.headers.foreach((name, value) => builder.header(name, value))
    Some(request.method match {
      case ProviderMethod.Get => builder.GET().build()
      case ProviderMethod.PostForm => builder.header("Content-Type", "application/x-www-form-urlencoded")
        .POST(HttpRequest.BodyPublishers.ofString(ProviderUrls.form(request.form), UTF_8)).build()
    })
  } catch { case _: IllegalArgumentException => None }

  private def close(): Unit = {
    clients.synchronized(clients.values().asScala.toVector).foreach(_.shutdownNow())
    executor.shutdownNow()
    ()
  }
}

object JdkProviderTransport {
  private val Clients = 8

  /** The transport, whose clients and executor end with it. */
  final class Managed(bounds: TransportBounds) extends Lifecycle.Make[IO, JdkProviderTransport](
    IO(new JdkProviderTransport(bounds, Executors.newVirtualThreadPerTaskExecutor())))(transport => IO.blocking(transport.close()))

  /** None for the system's anchors; for anchors of a file a context that trusts exactly those certificates. */
  private def context(trust: Trust): Option[Option[SSLContext]] = trust match {
    case Trust.System => Some(None)
    case Trust.Anchors(pem) => Some(TrustAnchors.certificates(pem)).filter(_.nonEmpty).map { certificates =>
      val store = KeyStore.getInstance(KeyStore.getDefaultType)
      store.load(null, null)
      certificates.zipWithIndex.foreach((certificate, index) => store.setCertificateEntry("anchor-" + index, certificate))
      val trusting = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm)
      trusting.init(store)
      val ssl = SSLContext.getInstance("TLS")
      ssl.init(null, trusting.getTrustManagers, null)
      Some(ssl)
    }
  }

  /** The body, read whole; one byte beyond `limit` ends the call. */
  private final class LimitedBody(limit: Int, overflow: AtomicBoolean) extends HttpResponse.BodySubscriber[Array[Byte]] {
    private val result = new CompletableFuture[Array[Byte]]()
    private val output = new ByteArrayOutputStream()
    private var subscription: Option[Reactive.Subscription] = None
    def getBody(): CompletionStage[Array[Byte]] = result
    def onSubscribe(value: Reactive.Subscription): Unit = {
      subscription = Some(value)
      value.request(1L)
    }
    def onNext(values: java.util.List[ByteBuffer]): Unit = {
      val size = values.asScala.map(_.remaining().toLong).sum
      if (size > limit - output.size()) {
        overflow.set(true)
        subscription.foreach(_.cancel())
        result.completeExceptionally(new IOException("provider answer beyond the bound"))
        ()
      } else {
        values.asScala.foreach { buffer =>
          val bytes = new Array[Byte](buffer.remaining())
          buffer.get(bytes)
          output.write(bytes)
        }
        subscription.foreach(_.request(1L))
      }
    }
    def onError(error: Throwable): Unit = { result.completeExceptionally(error); () }
    def onComplete(): Unit = { result.complete(output.toByteArray); () }
  }
}
