package ponygirls.auth.sso

import cats.effect.unsafe.implicits.global
import distage.ModuleDef
import java.net.URI
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.runtime.CheckedIO
import scala.jdk.CollectionConverters.*

/** What both transports hold of one call: on the memory transport, and on the JDK's client against a loopback TLS
  * listener. A leg gives a host that answers by a function, the transport under given bounds, and the trust to ask with. */
abstract class ProviderTransportContract extends munit.FunSuite {
  protected final class Reached(val transport: ProviderTransport[CheckedIO], val authority: String, val trust: Trust) {
    def get(path: String): ProviderRequest = ProviderRequest(ProviderMethod.Get, URI.create(s"https://$authority$path"), Vector.empty, Vector.empty, trust)
    def exchange(request: ProviderRequest): Either[TransportFailure, ProviderResponse] = ProviderWorld.run(transport.exchange(request))
  }
  protected def reaching[A](bounds: TransportBounds, host: ProviderRequest => ProviderResponse)(body: Reached => A): A

  protected val bounds: TransportBounds = TransportBounds(Duration.ofSeconds(5), Duration.ofSeconds(10), 4096)
  protected final class Recording(answer: ProviderRequest => ProviderResponse) extends (ProviderRequest => ProviderResponse) {
    private val seen = new ConcurrentLinkedQueue[ProviderRequest]
    def requests: Vector[ProviderRequest] = seen.asScala.toVector
    def apply(request: ProviderRequest): ProviderResponse = { seen.add(request); answer(request) }
  }
  private def answering(status: Int, body: Array[Byte]): Recording = new Recording(_ => ProviderResponse(status, Some("application/json"), body))

  test("an answer arrives with its status, its content type and every byte of its body, and the host got the path, the query and the headers") {
    val body = Array.tabulate[Byte](bounds.body)(index => (index % 251).toByte)
    val host = answering(200, body)
    reaching(bounds, host) { reached =>
      val response = reached.exchange(reached.get("/metadata/keys?set=1").copy(headers = Vector("Accept" -> "application/json", "X-Asked-By" -> "contract")))
        .fold(failure => fail(s"no answer: $failure"), identity)
      assertEquals(response.status, 200)
      assertEquals(response.contentType, Some("application/json"))
      assert(java.util.Arrays.equals(response.body, body), "the body differs")
      val Vector(received) = host.requests
      assertEquals(received.method, ProviderMethod.Get)
      assertEquals(received.url.getRawPath -> received.url.getRawQuery, "/metadata/keys" -> "set=1")
      def header(name: String) = received.headers.collect { case (key, value) if key.equalsIgnoreCase(name) => value }
      assertEquals(header("Accept") -> header("X-Asked-By"), Vector("application/json") -> Vector("contract"))
    }
  }

  test("the members of a form arrive as they were given, in order, whatever characters they hold") {
    val form = Vector("code" -> "a&b=c+d e%20f", "redirect_uri" -> "https://tool.example.org/api/account/v1/sso/acme/callback?x=1&y=2",
      "note" -> "Ærø — 東京", "empty" -> "", "note" -> "twice")
    val host = answering(200, "{}".getBytes(UTF_8))
    reaching(bounds, host) { reached =>
      assertEquals(reached.exchange(reached.get("/token").copy(method = ProviderMethod.PostForm, form = form)).map(_.status), Right(200))
      val Vector(received) = host.requests
      assertEquals(received.method, ProviderMethod.PostForm)
      assertEquals(received.form, form)
    }
  }

  test("a URL that is not https, or that carries user information, is refused and no host receives anything") {
    val host = answering(200, Array.emptyByteArray)
    reaching(bounds, host) { reached =>
      Vector(s"http://${reached.authority}/metadata", s"https://user:secret@${reached.authority}/metadata", "https:///metadata").foreach { url =>
        assertEquals(reached.exchange(reached.get("/").copy(url = URI.create(url))).map(_.status), Left(TransportFailure.Refused), url.takeWhile(_ != ':'))
      }
      assertEquals(host.requests.size, 0)
    }
  }

  test("a redirect is the answer, and what it points at receives nothing") {
    lazy val host: Recording = new Recording(request =>
      if (request.url.getPath == "/moved") ProviderResponse(302, None, s"https://${request.url.getAuthority}/target".getBytes(UTF_8))
      else ProviderResponse(200, None, "followed".getBytes(UTF_8)))
    reaching(bounds, host) { reached =>
      assertEquals(reached.exchange(reached.get("/moved")).map(_.status), Right(302))
      assertEquals(host.requests.map(_.url.getPath), Vector("/moved"))
    }
  }

  test("a body of the bound arrives whole and one byte more is too large") {
    reaching(bounds, new Recording(request => ProviderResponse(200, None, new Array[Byte](bounds.body + request.url.getPath.stripPrefix("/").toInt)))) { reached =>
      assertEquals(reached.exchange(reached.get("/0")).map(_.body.length), Right(bounds.body))
      assertEquals(reached.exchange(reached.get("/1")).map(_.body.length), Left(TransportFailure.TooLarge))
    }
  }
}

final class MemoryProviderTransportSuite extends ProviderTransportContract {
  private val Authority = "provider.example.org"
  protected def reaching[A](bounds: TransportBounds, host: ProviderRequest => ProviderResponse)(body: Reached => A): A = {
    val world = ProviderWorld.mock(MemoryHosts(Map(Authority -> host)), new ModuleDef { make[TransportBounds].fromValue(bounds) })
    try body(new Reached(world.transport, Authority, Trust.System)) finally world.close()
  }

  test("an authority that nobody answers at is unreachable") {
    reaching(bounds, _ => ProviderResponse(200, None, Array.emptyByteArray)) { reached =>
      assertEquals(reached.exchange(reached.get("/").copy(url = URI.create("https://other.example.org/"))).map(_.status), Left(TransportFailure.Unreachable))
    }
  }
}

final class JdkProviderTransportSuite extends ProviderTransportContract {
  private lazy val (hosts, closeHosts) = TlsHosts.resource.allocated.unsafeRunSync()
  private lazy val (others, closeOthers) = TlsHosts.resource.allocated.unsafeRunSync()
  override def afterAll(): Unit = {
    closeHosts.unsafeRunSync()
    closeOthers.unsafeRunSync()
  }
  protected def reaching[A](bounds: TransportBounds, host: ProviderRequest => ProviderResponse)(body: Reached => A): A = {
    hosts.mount(host)
    hosts.stallBodies(Duration.ZERO)
    val world = ProviderWorld.real(new ModuleDef { make[TransportBounds].fromValue(bounds) })
    try body(new Reached(world.transport, hosts.authority, Trust.Anchors(hosts.anchors))) finally world.close()
  }

  test("a host whose certificate is not among the anchors is unreachable and receives no request") {
    val host = new Recording(_ => ProviderResponse(200, None, Array.emptyByteArray))
    reaching(bounds, host) { reached =>
      Vector(Trust.Anchors(others.anchors), Trust.System).foreach { trust =>
        assertEquals(reached.exchange(reached.get("/").copy(trust = trust)).map(_.status), Left(TransportFailure.Unreachable), trust.getClass.getSimpleName)
      }
      assertEquals(host.requests.size, 0)
      assertEquals(reached.exchange(reached.get("/")).map(_.status), Right(200))
    }
  }

  test("anchors that hold no certificate are refused") {
    reaching(bounds, _ => ProviderResponse(200, None, Array.emptyByteArray)) { reached =>
      assertEquals(reached.exchange(reached.get("/").copy(trust = Trust.Anchors("no certificate"))).map(_.status), Left(TransportFailure.Refused))
    }
  }

  test("a body that stalls ends the call as timed out when the bound on the whole answer has passed, and not before") {
    val stall = Duration.ofSeconds(20)
    val short = bounds.copy(request = Duration.ofMillis(600))
    reaching(short, _ => ProviderResponse(200, None, "late".getBytes(UTF_8))) { reached =>
      hosts.stallBodies(stall)
      val started = System.nanoTime()
      assertEquals(reached.exchange(reached.get("/")).map(_.status), Left(TransportFailure.TimedOut))
      val took = Duration.ofNanos(System.nanoTime() - started)
      assert(took.compareTo(short.request) >= 0 && took.compareTo(stall) < 0, s"timed out after $took")
    }
  }

  test("the bounds of a production command") {
    assertEquals(TransportBounds.Production, TransportBounds(Duration.ofSeconds(5), Duration.ofSeconds(10), 256 * 1024))
  }
}
