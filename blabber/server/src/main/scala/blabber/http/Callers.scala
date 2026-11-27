package blabber.http

import blabber.auth.Auth
import blabber.domain.{Caller, Fault}
import cats.effect.IO
import org.http4s.Request
import org.typelevel.ci.CIString

/** The port through which the routes learn who calls: one [[Caller]] per request, established before a byte of the
  * body is read, or a failure (`unauthorized`). The account layer replaces the bearer-only source with one that also
  * knows browser sessions. */
trait Callers {
  def identify(request: Request[IO]): IO[Caller]
  /** The standing of the same credential now, for a request that waited after [[identify]] (search, after its query
    * vector): the caller as it is now, with its current role, or `unauthorized` when the credential no longer
    * authenticates the same account and credential id. */
  def recheck(request: Request[IO], caller: Caller): IO[Caller]
}
object Callers {
  /** The configured bearer tokens of [[Auth]]: every caller holds credential kind Bearer. A recheck authenticates the
    * request's token again. */
  def bearer(auth: Auth): Callers = new Callers {
    def identify(request: Request[IO]): IO[Caller] =
      IO(auth.authenticate(request.headers.headers.filter(_.name == CIString("Authorization")).map(_.value).toVector))
    def recheck(request: Request[IO], caller: Caller): IO[Caller] = identify(request).flatMap { now =>
      if (now.accountId == caller.accountId && now.credentialId == caller.credentialId) IO.pure(now) else IO.raiseError(Fault.unauthorized)
    }
  }
}
