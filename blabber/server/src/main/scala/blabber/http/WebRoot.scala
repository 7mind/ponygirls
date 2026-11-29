package blabber.http

import blabber.domain.{ConfigFault, Fault}
import cats.effect.IO
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.{AccessDeniedException, DirectoryIteratorException, Files, LinkOption, NoSuchFileException, OpenOption, Path, StandardOpenOption}
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import org.http4s.{EntityTag, Header, Headers, MediaType, Request, Response, Status, Uri}
import org.http4s.headers.{`Content-Length`, `Content-Type`, ETag, `If-None-Match`}
import org.typelevel.ci.CIString
import scodec.bits.ByteVector
import scala.collection.mutable
import scala.util.Using

/** Whether a request for a file of the page comes through the service's transport (design 4.5): exactly one `Host`,
  * one of the service's hosts, and at most one `Origin`, allowed and of the request's security class. No credential is
  * read: the page's files are no one's. */
trait PageTransport {
  def admits(request: Request[IO]): Boolean
}

/** The dashboard's files (design 7.1), served from the snapshot read at the start ([[WebRoot.load]]): no request touches
  * the file system. A path names a file of the snapshot exactly, `index.html` for `/`, no fallback for unknown paths,
  * `GET` only. Every answer, a refusal included, carries the page's security headers (the content security policy with `frame-ancestors`,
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

  /** A refusal of the page route (not found, a foreign host or origin): with a web root it carries the page's security
    * headers as every file does; without one it is the answer of any unknown path. */
  def refused(response: Response[IO]): Response[IO] = snapshot.fold(response)(_ => response.putHeaders(PageHeaders*))
}

object WebRoot {
  val Index = "index.html"
  /** The snapshot's bounds: a dashboard build is a few dozen files and a few MiB. Directories count as entries. */
  val MaxEntries = 1024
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
      val unchanged = tag.exists(own => request.headers.get[`If-None-Match`].exists(_.tags.forall(_.exists(_.tag == own.tag.tag))))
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

  /** Reads the web root once (`None`: no page) with [[Loader]] and nothing between its steps. */
  def load(root: Option[Path]): IO[Option[Snapshot]] = new Loader(None).load(root)

  /** Reads a web root into a snapshot, by paths: the configured root is resolved once (the packaged root is a link to
    * the web build's directory), then every entry's attributes are read without following links at any level and every
    * file is opened without following a link. Every entry is a regular file or a directory; a symbolic link or anything
    * else refuses the start, as does more than [[MaxEntries]] entries or [[MaxBytes]] bytes, counted while enumerating
    * and before a body is read, a file whose length is not the size seen, or any entry that cannot be read. A refusal
    * names the entry relative to the root, or the limit and what was found, never content or an exception's text.
    * Path-based access leaves a window during the load (blabber/README.md, "The web root"): closing it needs file access
    * relative to an open directory, which the native executable does not have.
    * `listed`: called with a directory's path relative to the root (empty for the root) after its entries were
    * enumerated and before any of them is opened; production has none, a test changes the tree there. */
  final class Loader(listed: Option[String => Unit]) {
    def load(root: Option[Path]): IO[Option[Snapshot]] = root match {
      case None => IO.pure(None)
      case Some(directory) => IO.blocking(Some(read(directory)))
    }

    private def read(directory: Path): Snapshot = {
      val base = attempt("")(directory.toRealPath())
      val budget = new Budget
      val pages = Map.newBuilder[String, Page]
      walk(base, "", budget, pages)
      new Snapshot(pages.result())
    }

    /** One directory: its entries enumerated and counted, then its files read and its directories walked. */
    private def walk(directory: Path, prefix: String, budget: Budget, pages: mutable.Builder[(String, Page), Map[String, Page]]): Unit = {
      val files = Vector.newBuilder[(Path, String, Long)]
      val directories = Vector.newBuilder[(Path, String)]
      Using.resource(attempt(prefix)(Files.newDirectoryStream(directory))) { stream =>
        val entries = attempt(prefix)(stream.iterator())
        while (attempt(prefix)(entries.hasNext)) {
          val path = attempt(prefix)(entries.next())
          val relative = if (prefix.isEmpty) path.getFileName.toString else prefix + "/" + path.getFileName
          budget.entry()
          val attributes = attempt(relative)(Files.readAttributes(path, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS))
          if (attributes.isSymbolicLink) refuse(s": $relative is a symbolic link")
          else if (attributes.isDirectory) directories += ((path, relative))
          else if (attributes.isRegularFile) {
            budget.bytes(attributes.size)
            files += ((path, relative, attributes.size))
          } else refuse(s": $relative is neither a regular file nor a directory")
        }
      }
      listed.foreach(_(prefix))
      files.result().foreach { (path, relative, size) => pages += relative -> page(relative, content(path, relative, size)) }
      directories.result().foreach { (path, relative) => walk(path, relative, budget, pages) }
    }

    /** The bytes of a regular file opened without following a link: exactly the size seen, then the end of the file. */
    private def content(path: Path, relative: String, size: Long): Array[Byte] =
      Using.resource(attempt(relative)(Files.newByteChannel(path, ReadOnly))) { channel =>
        val content = ByteBuffer.allocate(Math.toIntExact(size))
        while (content.hasRemaining && attempt(relative)(channel.read(content)) >= 0) ()
        if (content.hasRemaining || attempt(relative)(channel.read(ByteBuffer.allocate(1))) >= 0) refuse(s": $relative changed while it was read")
        content.array
      }
  }

  private val ReadOnly: java.util.Set[OpenOption] = java.util.Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)

  /** What a load has taken so far; refuses the start at the first entry or byte above a limit. Both counts stay within
    * their limits, so the arithmetic cannot overflow. */
  private final class Budget {
    private var entries = 0
    private var total = 0L
    def entry(): Unit = {
      if (entries == MaxEntries) refuse(s" holds more than $MaxEntries entries (files and directories): ${MaxEntries + 1} found before the load stopped")
      entries += 1
    }
    def bytes(size: Long): Unit = {
      if (size > MaxBytes - total) refuse(s" holds more than $MaxBytes bytes: ${BigInt(total) + size} found before the load stopped")
      total += size
    }
  }

  private def refuse(detail: String): Nothing = throw ConfigFault("invalid configuration: webRoot" + detail)

  /** An operation on the entry `relative` (empty: the root); its failure refuses the start, naming the entry only. */
  private def attempt[A](relative: String)(operation: => A): A = {
    def failed(cause: IOException): Nothing = {
      val entry = if (relative.isEmpty) "" else s": $relative"
      cause match {
        case _: NoSuchFileException => refuse(s"$entry disappeared while it was read")
        case _: AccessDeniedException => refuse(s"$entry is not readable")
        case _ => refuse(s"$entry could not be read")
      }
    }
    try operation catch {
      case failure: DirectoryIteratorException => failed(failure.getCause)
      case failure: IOException => failed(failure)
    }
  }

  private def page(relative: String, content: Array[Byte]): Page = {
    val file = relative.split('/').last
    new Page(ByteVector.view(content), contentType(file), file.matches(HashedName))
  }

  /** The type http4s's static files give a file name: by its last extension, none without one. */
  private def contentType(file: String): Option[`Content-Type`] = file.lastIndexOf('.') match {
    case -1 => None
    case dot => MediaType.forExtension(file.substring(dot + 1)).map(`Content-Type`(_))
  }
}
