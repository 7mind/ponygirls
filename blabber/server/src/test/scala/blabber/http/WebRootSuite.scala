package blabber.http

import blabber.storage.MemoryChatStore
import blabber.support.{ChatSuite, Fixtures, SearchSetup}
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import org.http4s.{Header, Method, Request, Uri}
import org.typelevel.ci.CIString

/** The dashboard's files (design 7.1, U15): the page's headers, the files a path may name, the transport rule. */
final class WebRootSuite extends ChatSuite {
  private val Csp = "default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; font-src 'self'; " +
    "object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'"
  private val Hashed = "assets/index-CU165U6v.js"

  /** A web root with an index, a hashed bundle, the shared module's entry points, a link to a file outside it. */
  private def site: Resource[IO, (Path, Path)] = Resource.make(IO.blocking {
    val outside = Files.createTempDirectory("blabber-outside")
    val root = Files.createTempDirectory("blabber-web")
    def write(relative: String, text: String): Unit = {
      val file = root.resolve(relative)
      Files.createDirectories(file.getParent)
      Files.writeString(file, text, StandardCharsets.UTF_8)
    }
    write("index.html", "<!doctype html><title>Blabber</title>")
    write(Hashed, "export const bundle = 1;")
    write("account.js", "export const account = 1;")
    write("ui/tokens.css", ":root {}")
    Files.writeString(outside.resolve("secret.txt"), "outside the root")
    Files.createSymbolicLink(root.resolve("linked.txt"), outside.resolve("secret.txt"))
    (root, outside)
  })(dirs => IO.blocking { List(dirs._1, dirs._2).foreach(dir => Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(path => Files.delete(path))) })

  private def withSite(name: String)(body: (Routes, Path) => IO[Unit]): Unit = test(name) {
    run(site.flatMap { case (root, outside) =>
      Routes.create(Fixtures.limits, new MemoryChatStore(_ => true), Fixtures.live, AccountBackend.memory, told = true, SearchSetup.lexical, Some(root)).map((_, outside))
    }.use(body.tupled))
  }
  private def page(path: String, headers: (String, String)*): Request[IO] =
    Request[IO](Method.GET, Uri.unsafeFromString(path)).putHeaders(headers.map((name, value) => Header.Raw(CIString(name), value))*)
  private def fromService(path: String): Request[IO] = page(path, "Host" -> Accounts.Host)
  private def assertPageHeaders(reply: Reply): Unit = {
    assertEquals(reply.all("Content-Security-Policy"), List(Csp))
    assertEquals(reply.all("X-Content-Type-Options"), List("nosniff"))
    assertEquals(reply.all("X-Frame-Options"), List("DENY"))
    assertEquals(reply.all("Referrer-Policy"), List("no-referrer"))
  }
  private def assertNotFound(reply: Reply, message: String): Unit =
    assertEquals((reply.status, reply.failure.code, reply.failure.message, reply.failure.reason), (404, "not-found", message, None))

  withSite("the index answers / with the page's security headers, no-store and no validators") { (routes, _) => for {
    index <- routes.send(fromService("/"))
    _ = assertEquals((index.status, index.body), (200, "<!doctype html><title>Blabber</title>"))
    _ = assert(index.header("Content-Type").exists(_.startsWith("text/html")), "Content-Type")
    _ = assertPageHeaders(index)
    _ = assertEquals(index.all("Cache-Control"), List("no-store"))
    _ = assertEquals((index.header("ETag"), index.header("Last-Modified")), (None, None))
    named <- routes.send(fromService("/index.html"))
    _ = assertEquals((named.status, named.body), (200, index.body))
  } yield () }

  withSite("a file with a content hash is cached for good; the shared entry points are no-store without validators") { (routes, _) => for {
    bundle <- routes.send(fromService("/" + Hashed))
    _ = assertEquals((bundle.status, bundle.body), (200, "export const bundle = 1;"))
    _ = assertPageHeaders(bundle)
    _ = assertEquals(bundle.all("Cache-Control"), List("public, max-age=31536000, immutable"))
    entries <- List("/account.js", "/ui/tokens.css").traverse(path => routes.send(fromService(path)))
    _ = entries.foreach { reply =>
      assertEquals(reply.status, 200)
      assertPageHeaders(reply)
      assertEquals((reply.all("Cache-Control"), reply.header("ETag"), reply.header("Last-Modified")), (List("no-store"), None, None))
    }
  } yield () }

  withSite("nothing outside the root, no directory and no fallback: an unknown path is not-found") { (routes, _) => for {
    replies <- List("/missing.js", "/ui", "/ui/", "/../secret.txt", "/linked.txt", "/room/deploy-sync", "/assets/../../secret.txt").traverse(path => routes.send(fromService(path)))
    _ = replies.foreach(assertNotFound(_, "no such file"))
    _ = replies.foreach(reply => assert(!reply.body.contains("outside the root"), "a file outside the root is never sent"))
    post <- routes.send(Request[IO](Method.POST, Uri.unsafeFromString("/")).putHeaders(Header.Raw(CIString("Host"), Accounts.Host)))
    _ = assertNotFound(post, "unknown operation")
    api <- routes.send(fromService("/api/nothing"))
    _ = assertNotFound(api, "unknown operation")
  } yield () }

  withSite("the transport rule: one Host of the service, at most one Origin of the service; no credential is read") { (routes, _) => for {
    foreign <- routes.send(page("/", "Host" -> "elsewhere.test"))
    twoHosts <- routes.send(page("/", "Host" -> Accounts.Host, "Host" -> Accounts.Host))
    noHost <- routes.send(page("/"))
    foreignOrigin <- routes.send(page("/", "Host" -> Accounts.Host, "Origin" -> "http://elsewhere.test"))
    twoOrigins <- routes.send(page("/", "Host" -> Accounts.Host, "Origin" -> Accounts.Origin, "Origin" -> Accounts.Origin))
    _ = List(foreign, twoHosts, noHost, foreignOrigin, twoOrigins).foreach(reply =>
      assertEquals((reply.status, reply.failure.code, reply.failure.message), (403, "forbidden", "disallowed host or origin")))
    own <- routes.send(page("/", "Host" -> Accounts.Host, "Origin" -> Accounts.Origin))
    withJunk <- routes.send(page("/", "Host" -> Accounts.Host, "Cookie" -> "blabber-dev=not-a-session", "Authorization" -> "Bearer not-a-token"))
    _ = assertEquals((own.status, withJunk.status), (200, 200))
    lines <- routes.lines.get
    statics = lines.filter(_.contains("\"route\":\"static\""))
    _ = assert(statics.nonEmpty, "the request log names the route")
    _ = assert(statics.forall(line => !line.contains("userId") && !line.contains("not-a-token") && !line.contains("not-a-session")), "no caller and no credential in the log")
  } yield () }
}
