package reins.http

import cats.effect.IO
import org.http4s.{Header, Response, Status}
import org.typelevel.ci.CIString

/** Only resources in the packaged web bundle are public, never arbitrary classpath files. */
trait Pages {
  def serve(path: String): IO[Response[IO]]
}
object Pages {
  private val Headers: List[Header.ToRaw] = List(
    "Cache-Control" -> "no-store",
    "X-Content-Type-Options" -> "nosniff",
    "X-Frame-Options" -> "DENY",
    "Referrer-Policy" -> "no-referrer",
    "Content-Security-Policy" -> "default-src 'self'; base-uri 'none'; frame-ancestors 'none'; object-src 'none'; form-action 'self'",
  ).map((name, value) => Header.Raw(CIString(name), value))
  private val Types = Map("js" -> "text/javascript", "css" -> "text/css", "html" -> "text/html; charset=utf-8", "woff2" -> "font/woff2", "svg" -> "image/svg+xml", "txt" -> "text/plain; charset=utf-8")

  final class Packaged extends Pages {
    def serve(path: String): IO[Response[IO]] = {
      val name = if (path == "/") "/index.html" else path
      val kind = Option.when(name.matches("/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_.-]+\\.[a-z0-9]+"))(name.substring(name.lastIndexOf('.') + 1)).flatMap(Types.get)
      IO.blocking {
        val response = for {
          mime <- kind
          stream <- Option(getClass.getResourceAsStream("/reins-web" + name))
        } yield scala.util.Using.resource(stream) { file =>
          Response[IO](Status.Ok).withEntity(file.readAllBytes()).putHeaders(Header.Raw(CIString("Content-Type"), mime))
        }
        response.getOrElse(Response[IO](Status.NotFound)).putHeaders(Headers*)
      }
    }
  }
}
