package blabber.http

import blabber.domain.Fault
import cats.effect.IO
import java.nio.file.{Files, Path}
import org.http4s.{Header, Headers, Request, Response, StaticFile}
import org.typelevel.ci.CIString

/** Whether a request for a file of the page comes through the service's transport (design 4.5): exactly one `Host`,
  * one of the service's hosts, and at most one `Origin`, allowed and of the request's security class. No credential is
  * read: the page's files are no one's. */
trait PageTransport {
  def admits(request: Request[IO]): Boolean
}

/** The dashboard's files (design 7.1), as Haystack serves its own: a regular file whose real path stays inside the root,
  * `index.html` for `/`, no fallback for unknown paths, `GET` only. Every answer carries the page's security headers
  * (the content security policy with `frame-ancestors`, which a `<meta>` cannot carry, `nosniff`, no framing, no
  * referrer); names with a content hash are cached for good, every other file (the entry points, the shared account
  * module, `/ui/`) is `no-store` and without validators, because the Nix store normalises modification times. */
final class WebRoot(root: Option[Path], transport: PageTransport) {
  import WebRoot.*

  /** The file a path names under `directory`, or none: nothing outside it, nothing that is not a regular file. */
  private def file(directory: Path, path: String): IO[Option[Path]] = IO.blocking {
    val base = directory.toRealPath()
    val relative = path.stripPrefix("/")
    val target = base.resolve(if (relative.isEmpty) Index else relative).normalize()
    Option.when(target.startsWith(base) && Files.isRegularFile(target) && target.toRealPath().startsWith(base))(target)
  }

  /** Without a web root the server serves no page, and such a path is as unknown as any other. */
  def serve(request: Request[IO]): IO[Response[IO]] = root.fold(IO.raiseError[Response[IO]](Unknown)) { directory =>
    val path = request.uri.path.renderString
    IO(if (!transport.admits(request)) throw Disallowed) *> file(directory, path).flatMap {
      case None => IO.raiseError(Missing)
      case Some(found) =>
        val name = found.getFileName.toString
        val hashed = name.matches(HashedName)
        StaticFile.fromPath(fs2.io.file.Path.fromNioPath(found), if (hashed) Some(request) else None).getOrElseF(IO.raiseError(Missing)).map { response =>
          val fixed = if (hashed) response else response.transformHeaders(headers => Headers(headers.headers.filterNot(h => h.name == ETag || h.name == LastModified)))
          fixed.putHeaders(PageHeaders*).putHeaders(Header.Raw(CacheControl, if (hashed) Immutable else NoStore))
        }
    }
  }
}

object WebRoot {
  val Index = "index.html"
  /** The page's policy: everything from the page's own origin (the live socket included), no framing, no plugins, no
    * base or form elsewhere. The same rules as the `<meta>` of `index.html`, plus `frame-ancestors`. */
  val ContentSecurityPolicy: String = "default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; font-src 'self'; " +
    "object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'"
  private val PageHeaders: Seq[Header.ToRaw] = Seq[Header.ToRaw](
    Header.Raw(CIString("Content-Security-Policy"), ContentSecurityPolicy),
    Header.Raw(CIString("X-Content-Type-Options"), "nosniff"),
    Header.Raw(CIString("X-Frame-Options"), "DENY"),
    Header.Raw(CIString("Referrer-Policy"), "no-referrer"))
  /** A file name of the build that carries a content hash (`index-CU165U6v.js`). */
  private val HashedName = "[A-Za-z0-9_.-]+-[A-Za-z0-9_-]{8,}\\.(js|css|woff2?|svg|png|jpg|webp)"
  private val CacheControl = CIString("Cache-Control")
  private val ETag = CIString("ETag")
  private val LastModified = CIString("Last-Modified")
  private val Immutable = "public, max-age=31536000, immutable"
  private val NoStore = "no-store"
  private val Missing = Fault.notFound("no such file")
  private val Unknown = Fault.notFound("unknown operation")
  private val Disallowed = Fault.forbidden("disallowed host or origin")
}
