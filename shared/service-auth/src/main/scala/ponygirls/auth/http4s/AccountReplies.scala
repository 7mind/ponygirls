package ponygirls.auth.http4s

import cats.effect.IO
import cats.syntax.all.*
import io.circe.Json
import org.http4s.{Header, Response, Status}
import org.typelevel.ci.CIString
import ponygirls.auth.{AccountEvent, AccountReply, CookieEffect, ImperativeAccountApi}

/** The reply writer of the account protocol's dispatched requests, also for a service that keeps its own account boundary. */
object AccountReplies {
  /** A dispatcher reply after its transaction committed: status and body through `respond`, `Retry-After` when the reply
    * names one, then the reply's security events through `audit`, then its cookie effect — for a new session, `replaced`
    * (whatever the service keeps open for the session the new one replaced), then the cookie `setCookie` serialises.
    * `replaced` is evaluated only for a new session: a reply that keeps the cookie never builds it. */
  def write(reply: AccountReply, respond: (Status, Json) => Response[IO], audit: AccountEvent => IO[Unit], setCookie: String => Header.Raw,
      replaced: => IO[Unit]): IO[Response[IO]] = {
    val response = respond(Status.fromInt(reply.status).fold(throw _, identity), reply.body)
      .putHeaders(reply.retryAfterSeconds.toList.map(seconds => Header.Raw(CIString("Retry-After"), seconds.toString))*)
    reply.events.traverse_(audit) *> (reply.cookie match {
      case CookieEffect.Keep => IO.pure(response)
      case CookieEffect.Set(secret) => replaced.as(response.putHeaders(setCookie(secret)))
    })
  }
  /** The protocol's `Retry-After` on a `503` raised outside the dispatcher once a request was routed to it: a `503` without
    * one gets `ImperativeAccountApi.UnavailableRetryAfterSeconds`; every other response is returned as it is. */
  def unavailableRetryAfter(response: Response[IO]): Response[IO] =
    if (response.status != Status.ServiceUnavailable || response.headers.get(CIString("Retry-After")).nonEmpty) response
    else response.putHeaders(Header.Raw(CIString("Retry-After"), ImperativeAccountApi.UnavailableRetryAfterSeconds.toString))
}
