package blabber.http

import blabber.domain.{ConfigFault, Fault}
import cats.effect.IO
import java.nio.file.{Files, LinkOption, NoSuchFileException, Path}
import java.security.MessageDigest
import org.http4s.{EntityTag, Header, Headers, MediaType, Request, Response, Status, Uri}
import org.http4s.headers.{`Content-Length`, `Content-Type`, ETag, `If-None-Match`}
import org.typelevel.ci.CIString
import scodec.bits.ByteVector
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Whether a request for a file of the page comes through the service's transport (design 4.5): exactly one `Host`,
  * one of the service's hosts, and at most one `Origin`, allowed and of the request's security class. No credential is
  * read: the page's files are no one's. */
trait PageTransport {
  def admits(request: Request[IO]): Boolean
}

/** The dashboard's files (design 7.1), served from the snapshot read at the start ([[WebRoot.load]]): no request touches
  * the file system. A path names a file of the snapshot exactly, `index.html` for `/`, no fallback for unknown paths,
  * `GET` only. Every answer carries the page's security headers (the content security policy with `frame-ancestors`,
  * which a `<meta>` cannot carry, `nosniff`, no framing, no referrer); names with a content hash are cached for good
  * with an entity tag of their content, every other file (the entry points, the shared account module, `/ui/`) is
  * `no-store` and without validators. */
final class WebRoot(snapshot: Option[WebRoot.Snapshot], transport: PageTransport) {
  import WebRoot.*

  /** Without a web root the server serves no page, and such a path is as unknown as any other. */
  def serve(request: Request[IO]): IO[Response[IO]] = snapshot.fold(IO.raiseError[Response[IO]](Unknown)) { pages =>
    IO {
      if (!transport.admits(request)) throw Disallowed
      pages.find(request.uri.path).getOrElse(throw Missing).answer(request)
    }
  }
}

object WebRoot {
  val Index = "index.html"
  /** The snapshot's bounds: a dashboard build is a few dozen files and a few MiB. */
  val MaxFiles = 1024
  val MaxBytes: Long = 16L * 1024 * 1024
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
  private val Immutable = "public, max-age=31536000, immutable"
  private val NoStore = "no-store"
  private val Missing = Fault.notFound("no such file")
  private val Unknown = Fault.notFound("unknown operation")
  private val Disallowed = Fault.forbidden("disallowed host or origin")

  /** One file of the snapshot and its answer. A hashed name carries an entity tag of its content. */
  final class Page private[WebRoot] (content: ByteVector, contentType: Option[`Content-Type`], hashed: Boolean) {
    private val tag: Option[ETag] = Option.when(hashed)(ETag(EntityTag(ByteVector.view(MessageDigest.getInstance("SHA-256").digest(content.toArray)).toHex)))
    def answer(request: Request[IO]): Response[IO] = {
      val unchanged = tag.exists(own => request.headers.get[`If-None-Match`].exists(_.tags.forall(_.exists(_ == own.tag))))
      val validators = tag.map(t => t: Header.ToRaw).toList
      val response =
        if (unchanged) Response[IO](Status.NotModified, headers = Headers(validators))
        else Response[IO](Status.Ok, headers = Headers(List[Header.ToRaw](`Content-Length`.unsafeFromLong(content.size)) ++ contentType.map(t => t: Header.ToRaw) ++ validators),
          body = fs2.Stream.chunk(fs2.Chunk.byteVector(content)))
      response.putHeaders(PageHeaders*).putHeaders(Header.Raw(CacheControl, if (hashed) Immutable else NoStore))
    }
  }

  /** The files of a web root by their path relative to it, `/`-separated. */
  final class Snapshot private[WebRoot] (pages: Map[String, Page]) {
    /** The page a request path names exactly: its decoded segments, or the index for `/`. A segment that is empty, a dot
      * segment or holds an (encoded) separator names nothing, nor does a path with a trailing slash. */
    def find(path: Uri.Path): Option[Page] =
      if (path.segments.isEmpty) Option.when(path.absolute)(Index).flatMap(pages.get)
      else if (path.endsWithSlash) None
      else {
        val names = path.segments.map(_.decoded())
        if (names.exists(name => name.isEmpty || name == "." || name == ".." || name.contains('/') || name.contains('\u0000'))) None
        else pages.get(names.mkString("/"))
      }
  }

  /** Reads the web root once (`None`: no page). Every entry is a regular file whose real path stays inside the root's
    * real path (links inside the root are followed); anything else, or more than [[MaxFiles]] files or [[MaxBytes]]
    * bytes, refuses the start with a message that names the entry relative to the root, or the limit and the size
    * found, never a file's content. The window in which the root's files are read is the start's alone. */
  def load(root: Option[Path]): IO[Option[Snapshot]] = root match {
    case None => IO.pure(None)
    case Some(directory) => IO.blocking(Some(read(directory)))
  }

  private def refuse(detail: String): Nothing = throw ConfigFault("invalid configuration: webRoot" + detail)

  private final case class Entry(name: String, real: Path, size: Long)

  private def read(directory: Path): Snapshot = {
    val base = directory.toRealPath()
    val entries = Using.resource(Files.walk(base)) { walk =>
      walk.iterator.asScala.filterNot(path => path == base || Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)).map(entry(base, _)).toVector
    }
    if (entries.size > MaxFiles) refuse(s" holds ${entries.size} files, above the limit of $MaxFiles files")
    val total = entries.map(_.size).sum
    if (total > MaxBytes) refuse(s" holds $total bytes, above the limit of $MaxBytes bytes")
    new Snapshot(entries.map(found => found.name -> page(found)).toMap)
  }

  /** An entry that is no directory: the regular file it is or leads to, inside the root. */
  private def entry(base: Path, path: Path): Entry = {
    val name = base.relativize(path).iterator.asScala.map(_.toString).mkString("/")
    val real = try path.toRealPath() catch { case _: NoSuchFileException => refuse(s": $name is not a regular file") }
    if (!real.startsWith(base)) refuse(s": $name leads outside the root")
    if (!Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) refuse(s": $name is not a regular file")
    Entry(name, real, Files.size(real))
  }

  /** The file's content, which must still be the size it had when the snapshot's bounds were checked. */
  private def page(found: Entry): Page = {
    val content = Using.resource(Files.newInputStream(found.real, LinkOption.NOFOLLOW_LINKS))(_.readNBytes(Math.toIntExact(found.size) + 1))
    if (content.length != found.size) refuse(s": ${found.name} changed while it was read")
    val file = found.name.split('/').last
    new Page(ByteVector.view(content), contentType(file), file.matches(HashedName))
  }

  /** The type http4s's static files give a file name: by its last extension, none without one. */
  private def contentType(file: String): Option[`Content-Type`] = file.lastIndexOf('.') match {
    case -1 => None
    case dot => MediaType.forExtension(file.substring(dot + 1)).map(`Content-Type`(_))
  }
}
