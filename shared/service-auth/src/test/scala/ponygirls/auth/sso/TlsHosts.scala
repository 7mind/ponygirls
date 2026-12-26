package ponygirls.auth.sso

import cats.effect.{IO, Resource}
import com.sun.net.httpserver.{HttpsConfigurator, HttpsServer}
import java.net.{InetSocketAddress, URI, URLDecoder}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.security.KeyStore
import java.time.Duration
import java.util.concurrent.{Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.{KeyManagerFactory, SSLContext}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Test tooling for the real transport: one loopback HTTPS listener whose certificate `keytool` of the running JDK
  * makes, answering by the function mounted on it. The function sees a request as the memory transport would hand it
  * over: the form decoded from the body. A `3xx` is sent with its body's text as `Location` too. */
final class TlsHosts private (val authority: String, val anchors: String) {
  private val mounted = new AtomicReference[ProviderRequest => ProviderResponse](_ => ProviderResponse(404, None, Array.emptyByteArray))
  private val delay = new AtomicReference[Duration](Duration.ZERO)
  def url(path: String): URI = URI.create(s"https://$authority$path")
  def mount(host: ProviderRequest => ProviderResponse): Unit = mounted.set(host)
  /** Every answer from now on sends its headers at once and its body after `time`. */
  def stallBodies(time: Duration): Unit = delay.set(time)
}

object TlsHosts {
  private def pairs(encoded: String): Vector[(String, String)] = encoded.split('&').toVector.filter(_.nonEmpty).map { pair =>
    val (name, value) = pair.span(_ != '=')
    URLDecoder.decode(name, UTF_8) -> URLDecoder.decode(value.drop(1), UTF_8)
  }
  /** The members of a query, decoded: what a browser would send to the address. */
  def query(address: URI): Map[String, String] = pairs(Option(address.getRawQuery).getOrElse("")).toMap

  private def keytool(arguments: String*): Unit = {
    val command = Vector(Path.of(System.getProperty("java.home"), "bin", "keytool").toString) ++ arguments
    val process = new ProcessBuilder(command*).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
    try require(process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0, "keytool failed")
    finally if (process.isAlive) { process.destroyForcibly(); () }
  }

  def resource: Resource[IO, TlsHosts] = for {
    directory <- Resource.make(IO.blocking(Files.createTempDirectory("tls-hosts-")))(directory => IO.blocking {
      Using.resource(Files.list(directory))(_.iterator().asScala.toVector).foreach(Files.delete)
      Files.delete(directory)
    })
    password = "synthetic-fixture-password"
    ssl <- Resource.eval(IO.blocking {
      val passwordFile = directory.resolve("store-password")
      val storeFile = directory.resolve("keys.p12")
      Files.writeString(passwordFile, password)
      keytool("-genkeypair", "-alias", "fixture", "-keyalg", "RSA", "-keysize", "2048", "-storetype", "PKCS12", "-dname", "CN=localhost",
        "-ext", "SAN=IP:127.0.0.1,DNS:localhost", "-validity", "1", "-keystore", storeFile.toString, "-storepass:file", passwordFile.toString, "-noprompt")
      keytool("-exportcert", "-rfc", "-alias", "fixture", "-keystore", storeFile.toString, "-storepass:file", passwordFile.toString,
        "-file", directory.resolve("ca.pem").toString)
      val store = KeyStore.getInstance("PKCS12")
      Using.resource(Files.newInputStream(storeFile))(store.load(_, password.toCharArray))
      val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm)
      keys.init(store, password.toCharArray)
      val context = SSLContext.getInstance("TLS")
      context.init(keys.getKeyManagers, null, null)
      context -> Files.readString(directory.resolve("ca.pem"))
    })
    executor <- Resource.make(IO(Executors.newVirtualThreadPerTaskExecutor()))(executor => IO { executor.shutdownNow(); () })
    server <- Resource.make(IO(HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0)))(server => IO.blocking(server.stop(0)))
    hosts <- Resource.eval(IO {
      val hosts = new TlsHosts("127.0.0.1:" + server.getAddress.getPort, ssl._2)
      server.setHttpsConfigurator(new HttpsConfigurator(ssl._1))
      server.setExecutor(executor)
      server.createContext("/", exchange => {
        try {
          val headers = exchange.getRequestHeaders.asScala.toVector.flatMap((name, values) => values.asScala.map(name -> _))
          val body = new String(exchange.getRequestBody.readAllBytes(), UTF_8)
          val form = exchange.getRequestMethod == "POST" && exchange.getRequestHeaders.getFirst("Content-Type") == "application/x-www-form-urlencoded"
          val request = ProviderRequest(if (exchange.getRequestMethod == "GET") ProviderMethod.Get else ProviderMethod.PostForm,
            hosts.url(exchange.getRequestURI.toString), headers, if (form) pairs(body) else Vector.empty, Trust.System)
          val response = hosts.mounted.get()(request)
          response.contentType.foreach(exchange.getResponseHeaders.add("Content-Type", _))
          if (response.status / 100 == 3) exchange.getResponseHeaders.add("Location", new String(response.body, UTF_8))
          exchange.sendResponseHeaders(response.status, if (response.body.isEmpty) -1L else response.body.length.toLong)
          exchange.getResponseBody.flush()
          Thread.sleep(hosts.delay.get().toMillis)
          if (response.body.nonEmpty) exchange.getResponseBody.write(response.body)
        } catch { case _: java.io.IOException | _: InterruptedException => () }
        finally exchange.close()
      })
      server.start()
      hosts
    })
  } yield hosts
}
