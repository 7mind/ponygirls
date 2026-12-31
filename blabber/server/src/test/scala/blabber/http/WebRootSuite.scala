package blabber.http

import blabber.domain.ConfigFault
import blabber.support.{ChatSuite, Fixtures, SearchSetup}
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.nio.charset.StandardCharsets
import java.net.{StandardProtocolFamily, UnixDomainSocketAddress}
import java.nio.channels.ServerSocketChannel
import java.nio.file.{Files, LinkOption, Path}
import org.http4s.{Header, Method, Request, Uri}
import org.typelevel.ci.CIString

/** The dashboard's files (design 7.1, U15): the page's headers, the files a path may name, the transport rule. */
final class WebRootSuite extends ChatSuite {
  private val Csp = "default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; font-src 'self'; " +
    "object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'"
  private val Hashed = "assets/index-CU165U6v.js"

  /** What lies outside every web root; never part of an answer or a message. */
  private val Canary = "outside-content-canary"

  /** Deletes a tree without following links. */
  private def remove(dir: Path): Unit = if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS))
    Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(path => Files.delete(path))
  private def write(root: Path, relative: String, text: String): Unit = {
    val file = root.resolve(relative)
    Files.createDirectories(file.getParent)
    Files.writeString(file, text, StandardCharsets.UTF_8)
  }
  /** A web root with an index, a hashed bundle, the shared modules' entry points; beside it a directory outside it with a
    * file and a subdirectory. */
  private def site: Resource[IO, (Path, Path)] = Resource.make(IO.blocking {
    val outside = Files.createTempDirectory("blabber-outside")
    val root = Files.createTempDirectory("blabber-web")
    write(root, "index.html", "<!doctype html><title>Blabber</title>")
    write(root, Hashed, "export const bundle = 1;")
    write(root, "account.js", "export const account = 1;")
    write(root, "account-ueba.js", "export const accountCodec = 1;")
    write(root, "models.js", "export const models = 1;")
    write(root, "models-ueba.js", "export const modelsCodec = 1;")
    write(root, "models-client.js", "export const client = 1;")
    write(root, "models.css", ".models {}")
    write(root, "ui/tokens.css", ":root {}")
    write(outside, "secret.txt", Canary)
    write(outside, "ui/tokens.css", Canary)
    (root, outside)
  })(dirs => IO.blocking { remove(dirs._1); remove(dirs._2) })

  private def routes(root: Option[Path]): Resource[IO, Routes] =
    Routes.create(Fixtures.limits, identity, Fixtures.live, Backend.memory, told = true, SearchSetup.lexical, root)
  private def withSite(name: String)(body: (Routes, Path) => IO[Unit]): Unit = test(name) {
    run(site.flatMap { case (root, outside) => routes(Some(root)).map((_, outside)) }.use(body.tupled))
  }
  /** The start with `root` as the web root is refused; the refusal's message. */
  private def refusedStart(root: Path): IO[String] = refusal(routes(Some(root)).use(_ => IO.unit))
  private def refusal(start: IO[Unit]): IO[String] = start.attempt.map {
    case Left(fault: ConfigFault) => fault.message
    case Left(other) => fail(s"expected a configuration refusal, got ${other.getClass.getName}")
    case Right(_) => fail("the start with this web root was not refused")
  }
  private def page(path: String, headers: (String, String)*): Request[IO] =
    Request[IO](Method.GET, Uri.unsafeFromString(path)).putHeaders(headers.map((name, value) => Header.Raw(CIString(name), value))*)
  private def fromService(path: String): Request[IO] = page(path, "Host" -> Accounts.Host)
  private val PageHeaderNames = List("Content-Security-Policy", "X-Content-Type-Options", "X-Frame-Options", "Referrer-Policy", "Cache-Control")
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
    _ = assertEquals(index.all("Content-Type"), List("text/html"))
    _ = assertPageHeaders(index)
    _ = assertEquals(index.headers.headers.map(_.name.toString), List("Content-Length", "Content-Type") ++ PageHeaderNames)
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
    _ = assertEquals((bundle.all("Content-Type"), bundle.all("Content-Length")), (List("application/javascript"), List("24")))
    // The entity tag is of the content; the Nix store's normalised modification time is no validator.
    _ = assertEquals(bundle.headers.headers.map(_.name.toString), List("Content-Length", "Content-Type", "ETag") ++ PageHeaderNames)
    unchanged <- routes.send(fromService("/" + Hashed).putHeaders(Header.Raw(CIString("If-None-Match"), bundle.header("ETag").get)))
    _ = assertEquals((unchanged.status, unchanged.body, unchanged.all("ETag")), (304, "", bundle.all("ETag")))
    _ = assertPageHeaders(unchanged)
    _ = assertEquals(unchanged.all("Cache-Control"), List("public, max-age=31536000, immutable"))
    // If-None-Match compares weakly: a compressing proxy hands the browser a weak form of the tag.
    weak <- routes.send(fromService("/" + Hashed).putHeaders(Header.Raw(CIString("If-None-Match"), "W/" + bundle.header("ETag").get)))
    listed <- routes.send(fromService("/" + Hashed).putHeaders(Header.Raw(CIString("If-None-Match"), "\"another\", W/" + bundle.header("ETag").get)))
    _ = assertEquals((weak.status, weak.body, listed.status), (304, "", 304))
    _ = assertPageHeaders(weak)
    other <- routes.send(fromService("/" + Hashed).putHeaders(Header.Raw(CIString("If-None-Match"), "\"another\"")))
    _ = assertEquals((other.status, other.body), (200, "export const bundle = 1;"))
    // The codec modules and `models-client.js` have hyphens but no content hash.
    entries <- List("/account.js", "/account-ueba.js", "/models.js", "/models-ueba.js", "/models-client.js", "/models.css", "/ui/tokens.css").traverse(path => routes.send(fromService(path)))
    _ = assertEquals(entries.map(_.all("Content-Type")), List.fill(5)(List("application/javascript")) ++ List.fill(2)(List("text/css")))
    _ = entries.foreach { reply =>
      assertEquals(reply.status, 200)
      assertPageHeaders(reply)
      assertEquals((reply.all("Cache-Control"), reply.header("ETag"), reply.header("Last-Modified")), (List("no-store"), None, None))
    }
  } yield () }

  withSite("nothing outside the root, no directory and no fallback: an unknown path is not-found") { (routes, _) => for {
    replies <- List("/missing.js", "/ui", "/ui/", "/../secret.txt", "/room/deploy-sync", "/assets/../../secret.txt").traverse(path => routes.send(fromService(path)))
    _ = replies.foreach(assertNotFound(_, "no such file"))
    _ = replies.foreach(reply => assert(!reply.body.contains(Canary), "a file outside the root is never sent"))
    // A refusal of the page route carries the page's headers as a file does, after the Failure's own.
    _ = replies.foreach { reply =>
      assertPageHeaders(reply)
      assertEquals(reply.headers.headers.map(_.name.toString), List("Content-Length", "Content-Type", "Cache-Control") ++ PageHeaderNames.init)
      assertEquals((reply.all("Content-Type"), reply.all("Cache-Control")), (List(ponygirls.wire.Ueba.MediaType), List("no-store")))
    }
    post <- routes.send(Request[IO](Method.POST, Uri.unsafeFromString("/")).putHeaders(Header.Raw(CIString("Host"), Accounts.Host)))
    _ = assertNotFound(post, "unknown operation")
    api <- routes.send(fromService("/api/nothing"))
    _ = assertNotFound(api, "unknown operation")
  } yield () }

  withSite("a path names a file of the snapshot exactly: encoded separators, dot segments and empty segments name none") { (routes, _) => for {
    replies <- List("/assets%2Findex-CU165U6v.js", "/assets%2f..%2f..%2fsecret.txt", "/%2E%2E/secret.txt", "/%2e%2e%2fsecret.txt",
      "/assets/%2e%2e/index.html", "/assets/../index.html", "/./index.html", "/ui/./tokens.css", "/ui/%2E/tokens.css", "//index.html",
      "/ui//tokens.css", "/index.html/", "/index.html%00", "/ui%5Ctokens.css", "/..", "/%2e%2e").traverse(path => routes.send(fromService(path)))
    _ = replies.foreach(assertNotFound(_, "no such file"))
    _ = replies.foreach(reply => assert(!reply.body.contains(Canary), "a file outside the root is never sent"))
  } yield () }

  test("the snapshot is read at the start: a file replaced, added or redirected afterwards is not served, the snapshot's content is") {
    run(site.flatMap { case (root, outside) => routes(Some(root)).map((_, root, outside)) }.use { (routes, root, outside) => for {
      before <- List("/", "/ui/tokens.css", "/account.js").traverse(path => routes.send(fromService(path)))
      _ <- IO.blocking {
        write(root, "index.html", Canary)
        write(root, "added.js", Canary)
        // A directory and a file replaced by links out of the root.
        remove(root.resolve("ui"))
        Files.createSymbolicLink(root.resolve("ui"), outside.resolve("ui"))
        Files.delete(root.resolve("account.js"))
        Files.createSymbolicLink(root.resolve("account.js"), outside.resolve("secret.txt"))
      }
      after <- List("/", "/ui/tokens.css", "/account.js").traverse(path => routes.send(fromService(path)))
      _ = assertEquals(after.map(reply => (reply.status, reply.body)), before.map(reply => (reply.status, reply.body)))
      _ = assertEquals(after.map(_.body), List("<!doctype html><title>Blabber</title>", ":root {}", "export const account = 1;"))
      added <- routes.send(fromService("/added.js"))
      _ = assertNotFound(added, "no such file")
    } yield () })
  }

  test("a symbolic link inside the root, or an entry that is neither a regular file nor a directory, refuses the start, named relative to it") {
    def refused(change: (Path, Path) => Unit): IO[String] = site.use { case (root, outside) => IO.blocking(change(root, outside)) *> refusedStart(root) }
    val messages = run(List[(Path, Path) => Unit](
      (root, outside) => Files.createSymbolicLink(root.resolve("linked.txt"), outside.resolve("secret.txt")),
      (root, outside) => Files.createSymbolicLink(root.resolve("ui/linked"), outside.resolve("ui")),
      (root, _) => Files.createSymbolicLink(root.resolve("ui/alias.css"), root.resolve("ui/tokens.css")),
      (root, _) => Files.createSymbolicLink(root.resolve("ui/dangling.css"), root.resolve("missing.css")),
      (root, _) => Files.createSymbolicLink(root.resolve("ui/self"), root.resolve("ui")),
      (root, _) => ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(UnixDomainSocketAddress.of(root.resolve("assets/socket"))).close()
    ).traverse(refused))
    assertEquals(messages, List(
      "invalid configuration: webRoot: linked.txt is a symbolic link",
      "invalid configuration: webRoot: ui/linked is a symbolic link",
      "invalid configuration: webRoot: ui/alias.css is a symbolic link",
      "invalid configuration: webRoot: ui/dangling.css is a symbolic link",
      "invalid configuration: webRoot: ui/self is a symbolic link",
      "invalid configuration: webRoot: assets/socket is neither a regular file nor a directory"))
    messages.foreach(message => assert(!message.contains(Canary) && !message.contains("/tmp"), "neither content nor an absolute path in a refusal"))
  }

  test("the configured root itself may be a link (the package's root is one): it is resolved once, then served") {
    val served = run(site.use { case (root, outside) =>
      IO.blocking(Files.createSymbolicLink(outside.resolve("web"), root)).flatMap(link =>
        routes(Some(link)).use(routes => routes.send(fromService("/ui/tokens.css")).map(reply => (reply.status, reply.body))))
    })
    assertEquals(served, (200, ":root {}"))
  }

  /** The load of `root` with `change` run after the directory `at` (relative, empty for the root) was enumerated. */
  private def loadChanged(root: Path, at: String)(change: => Unit): IO[Option[WebRoot.Snapshot]] =
    new WebRoot.Loader(Some(listed => if (listed == at) change)).load(Some(root))

  test("a file whose length changes between its enumeration and its read refuses the start, named relative to the root") {
    val messages = run(List[(String, Path => Unit)](
      "ui" -> (root => Files.writeString(root.resolve("ui/tokens.css"), " .more {}", java.nio.file.StandardOpenOption.APPEND)),
      "" -> (root => Files.writeString(root.resolve("index.html"), "<!doctype html>")),
      "" -> (root => Files.delete(root.resolve("account.js")))
    ).traverse((at, change) => site.use { case (root, _) => refusal(loadChanged(root, at)(change(root)).void) }))
    assertEquals(messages, List(
      "invalid configuration: webRoot: ui/tokens.css changed while it was read",
      "invalid configuration: webRoot: index.html changed while it was read",
      "invalid configuration: webRoot: account.js disappeared while it was read"))
    // The same seam with no change: the load is the production one.
    val unchanged = run(site.use { case (root, _) => loadChanged(root, "ui")(()).map(_.flatMap(_.find(Uri.Path.unsafeFromString("/ui/tokens.css"))).isDefined) })
    assert(unchanged, "an unchanged root loads")
  }

  test("an entry that cannot be read refuses the start, named relative to the root, without the exception's text") {
    def refused(entry: String): IO[String] = site.use { case (root, _) =>
      val path = root.resolve(entry)
      IO.blocking(Files.setPosixFilePermissions(path, java.util.Set.of()))
        .flatMap(_ => IO.blocking(assert(!Files.isReadable(path), s"the fixture cannot make $entry unreadable (a superuser runs the tests)")))
        .flatMap(_ => refusedStart(root))
        .guarantee(IO.blocking(Files.setPosixFilePermissions(path, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"))).void)
    }
    assertEquals(run(List("account.js", "ui", Hashed).traverse(refused)), List(
      "invalid configuration: webRoot: account.js is not readable",
      "invalid configuration: webRoot: ui is not readable",
      s"invalid configuration: webRoot: $Hashed is not readable"))
  }

  /** A web root of `files` files of `size` bytes each and one more of `rest` bytes. */
  private def sized(files: Int, size: Int, rest: Int): Resource[IO, Path] = Resource.make(IO.blocking {
    val root = Files.createTempDirectory("blabber-web-sized")
    (0 until files).foreach(n => Files.write(root.resolve(f"file-$n%05d.txt"), Array.fill[Byte](size)('x'.toByte)))
    Files.createDirectories(root.resolve("large"))
    Files.write(root.resolve("large/rest.bin"), Array.fill[Byte](rest)('y'.toByte))
    root
  })(root => IO.blocking(remove(root)))

  test("the snapshot is bounded while enumerating: at most 1024 entries and 16 MiB; one entry or one byte more refuses the start before a body is read") {
    val MiB = 1024 * 1024
    // `sized(n, …)` holds n + 2 entries: its files, the directory `large` and the file in it.
    val accepted = run(List(sized(1022, 1, 0), sized(0, 0, 16 * MiB), sized(1022, 1024, 16 * MiB - 1022 * 1024)).traverse(_.use(root =>
      routes(Some(root)).use(routes => routes.send(fromService("/large/rest.bin")).map(reply => (reply.status, reply.body.length))))))
    assertEquals(accepted, List((200, 0), (200, 16 * MiB), (200, 16 * MiB - 1022 * 1024)))
    // An unreadable file of the root: the bound refuses before any body is read.
    def bounded(root: Path): IO[String] =
      IO.blocking(Files.setPosixFilePermissions(root.resolve("large/rest.bin"), java.util.Set.of())) *> refusedStart(root)
    val refused = run(List(sized(1023, 1, 0), sized(0, 0, 16 * MiB + 1), sized(1022, 1024, 16 * MiB - 1022 * 1024 + 1)).traverse(_.use(root =>
      bounded(root).guarantee(IO.blocking(Files.setPosixFilePermissions(root.resolve("large/rest.bin"),
        java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))).void))))
    assertEquals(refused, List(
      "invalid configuration: webRoot holds more than 1024 entries (files and directories): 1025 found before the load stopped",
      s"invalid configuration: webRoot holds more than ${16 * MiB} bytes: ${16 * MiB + 1} found before the load stopped",
      s"invalid configuration: webRoot holds more than ${16 * MiB} bytes: ${16 * MiB + 1} found before the load stopped"))
  }

  test("without a web root the server serves no page: every path outside /api/ is unknown") {
    run(routes(None).use(routes => for {
      replies <- List("/", "/index.html", "/assets/index-CU165U6v.js").traverse(path => routes.send(fromService(path)))
      _ = replies.foreach(assertNotFound(_, "unknown operation"))
      // As any unknown path: without the page's headers.
      _ = replies.foreach(reply => assertEquals(reply.all("Content-Security-Policy"), Nil))
    } yield ()))
  }

  withSite("the transport rule: one Host of the service, at most one Origin of the service; no credential is read") { (routes, _) => for {
    foreign <- routes.send(page("/", "Host" -> "elsewhere.test"))
    twoHosts <- routes.send(page("/", "Host" -> Accounts.Host, "Host" -> Accounts.Host))
    noHost <- routes.send(page("/"))
    foreignOrigin <- routes.send(page("/", "Host" -> Accounts.Host, "Origin" -> "http://elsewhere.test"))
    twoOrigins <- routes.send(page("/", "Host" -> Accounts.Host, "Origin" -> Accounts.Origin, "Origin" -> Accounts.Origin))
    _ = List(foreign, twoHosts, noHost, foreignOrigin, twoOrigins).foreach { reply =>
      assertEquals((reply.status, reply.failure.code, reply.failure.message), (403, "forbidden", "disallowed host or origin"))
      assertPageHeaders(reply)
    }
    own <- routes.send(page("/", "Host" -> Accounts.Host, "Origin" -> Accounts.Origin))
    withJunk <- routes.send(page("/", "Host" -> Accounts.Host, "Cookie" -> "blabber-dev=not-a-session", "Authorization" -> "Bearer not-a-token"))
    _ = assertEquals((own.status, withJunk.status), (200, 200))
    lines <- routes.lines.get
    statics = lines.filter(_.contains("\"route\":\"static\""))
    _ = assert(statics.nonEmpty, "the request log names the route")
    _ = assert(statics.forall(line => !line.contains("userId") && !line.contains("not-a-token") && !line.contains("not-a-session")), "no caller and no credential in the log")
  } yield () }
}

