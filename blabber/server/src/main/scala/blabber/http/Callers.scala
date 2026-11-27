package blabber.http

import blabber.auth.Auth
import blabber.domain.Caller
import cats.effect.IO
import org.http4s.Request
import org.typelevel.ci.CIString

/** The port through which the routes learn who calls: one [[Caller]] per request, established before a byte of the
  * body is read, or a failure (`unauthorized`). The account layer replaces the bearer-only source with one that also
  * knows browser sessions. */
trait Callers {
  def identify(request: Request[IO]): IO[Caller]
}
object Callers {
  /** The configured bearer tokens of [[Auth]]: every caller holds credential kind Bearer. */
  def bearer(auth: Auth): Callers = request =>
    IO(auth.authenticate(request.headers.headers.filter(_.name == CIString("Authorization")).map(_.value).toVector))
}
