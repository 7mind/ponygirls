package ponygirls.auth.sso

import izumi.functional.bio.{Error2, F}
import java.net.{URI, URLEncoder}
import java.nio.charset.StandardCharsets.{US_ASCII, UTF_8}
import java.security.MessageDigest
import java.time.Duration
import java.util.Base64
import java.util.concurrent.{ConcurrentLinkedQueue, CopyOnWriteArrayList}
import java.util.concurrent.atomic.AtomicReference
import scala.jdk.CollectionConverters.*

/** The bounds of one call to a provider: the time to connect, the time for the whole answer, the bytes of its body. */
final case class TransportBounds(connect: Duration, request: Duration, body: Int)
object TransportBounds {
  val Production: TransportBounds = TransportBounds(Duration.ofSeconds(5), Duration.ofSeconds(10), 256 * 1024)
}

private[sso] object ProviderUrls {
  /** What every transport refuses before it connects: a URL that is not `https`, has user information or has no host. */
  def callable(url: URI): Boolean = "https".equalsIgnoreCase(url.getScheme) && url.getRawUserInfo == null && url.getHost != null
  /** One name or value of `application/x-www-form-urlencoded`, with `%20` for a space: a reader that decodes a form
    * and one that decodes percent escapes alone read the same text. */
  def encoded(text: String): String = URLEncoder.encode(text, UTF_8).replace("+", "%20")
  /** The challenge of PKCE for a verifier: RFC 7636, `S256`. */
  def challenge(verifier: String): String =
    Base64.getUrlEncoder.withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(US_ASCII)))
  def form(pairs: Vector[(String, String)]): String = pairs.map((name, value) => encoded(name) + "=" + encoded(value)).mkString("&")
}

/** The providers of a mock world: what answers at each authority (`host`, or `host:port`). */
final case class MemoryHosts(hosts: Map[String, ProviderRequest => ProviderResponse])

/** Answers from `MemoryHosts` on the calling fiber, with no connection. It refuses what the real transport refuses,
  * returns every status as it is and bounds the body. An authority that nobody answers at is unreachable. */
final class MemoryProviderTransport[F[+_, +_]: Error2](hosts: MemoryHosts, bounds: TransportBounds) extends ProviderTransport[F] {
  private val received = new ConcurrentLinkedQueue[ProviderRequest]
  private val failing = new AtomicReference[Option[TransportFailure]](None)
  private val observers = new CopyOnWriteArrayList[ProviderRequest => Unit]

  /** Every request it was given, in order. */
  def requests: Vector[ProviderRequest] = received.asScala.toVector
  /** The next request is answered with `failure`, and no host is asked. */
  def failNext(failure: TransportFailure): Unit = failing.set(Some(failure))
  /** `observer` is told of every request from now on, on the thread that makes it, before it is answered. */
  def observe(observer: ProviderRequest => Unit): Unit = { observers.add(observer); () }

  def exchange(request: ProviderRequest): F[TransportFailure, ProviderResponse] = F.fromEither {
    observers.forEach(_.apply(request))
    received.add(request)
    failing.getAndSet(None) match {
      case Some(failure) => Left(failure)
      case None if !ProviderUrls.callable(request.url) => Left(TransportFailure.Refused)
      case None => hosts.hosts.get(request.url.getAuthority).toRight(TransportFailure.Unreachable).map(_.apply(request))
        .filterOrElse(_.body.length <= bounds.body, TransportFailure.TooLarge)
    }
  }
}
