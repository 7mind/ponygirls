package ponygirls.auth.http4s

import cats.effect.IO
import io.circe.Json
import izumi.functional.bio.Applicative2
import org.http4s.{Header, Headers, Response, Status}
import org.typelevel.ci.CIString
import ponygirls.auth.{AccountEvent, AccountReply, ImperativeAccountApi}
import ponygirls.auth.sso.{SignInAnswer, SignInStarted}
import ponygirls.runtime.{CheckedIO, CheckedIOError}

/** The reply writer of the account protocol's dispatched requests, also for a service that keeps its own account boundary. */
object AccountReplies {
  private given Applicative2[CheckedIO] = new CheckedIOError
  private[http4s] def render(reply: AccountReply, respond: (Status, Json) => Response[IO]): Response[IO] =
    respond(Status.fromInt(reply.status).fold(throw _, identity), reply.body)
      .putHeaders(reply.retryAfterSeconds.toList.map(seconds => Header.Raw(CIString("Retry-After"), seconds.toString))*)

  /** A dispatcher reply after its transaction committed: status and body through `respond`, `Retry-After` when the reply
    * names one, then the reply's security events through `audit`, then its cookie effect — for a new session, `replaced`
    * (whatever the service keeps open for the session the new one replaced), then the cookie `setCookie` serialises.
    * `replaced` is evaluated only for a new session: a reply that keeps the cookie never builds it. */
  def write(reply: AccountReply, respond: (Status, Json) => Response[IO], audit: AccountEvent => IO[Unit], setCookie: String => Header.Raw,
      replaced: => IO[Unit]): IO[Response[IO]] = {
    val response = render(reply, respond)
    ReplyEffects.write[CheckedIO, Response[IO]](reply, response, event => audit(event).map(Right(_)),
      secret => response.putHeaders(setCookie(secret)), replaced.map(Right(_))).rethrow
  }
  /** `response` with `header` beside the headers it has: a second `Set-Cookie` does not replace the first. */
  private[http4s] def adding(response: Response[IO], header: Header.Raw): Response[IO] = response.withHeaders(Headers(response.headers.headers :+ header))
  /** The `303` of a callback of provider sign-in: the service's responder with an empty object, which carries the
    * service's headers and whose body no browser reads; `Location`; and the two headers that keep the address of the
    * callback, which holds the code, out of caches and of the next request's `Referer`. */
  private[http4s] def redirect(location: String, respond: (Status, Json) => Response[IO]): Response[IO] =
    respond(Status.SeeOther, Json.obj()).putHeaders(Header.Raw(CIString("Location"), location), Header.Raw(CIString("Cache-Control"), "no-store"),
      Header.Raw(ReferrerPolicy, NoReferrer))
  private[http4s] val ReferrerPolicy = CIString("Referrer-Policy")
  private[http4s] val NoReferrer = "no-referrer"

  /** The answer of `start` of provider sign-in: the reply as `write` writes it and, for an accepted start, the flow
    * cookie that `flowCookie` serialises (`FlowCookie.serialize` under the name `SessionCookies.flow`). */
  def signInStarted(started: SignInStarted, respond: (Status, Json) => Response[IO], audit: AccountEvent => IO[Unit], setCookie: String => Header.Raw,
      replaced: => IO[Unit], flowCookie: String => Header.Raw): IO[Response[IO]] =
    write(started.reply, respond, audit, setCookie, replaced).map(response => started.flow.fold(response)(value => adding(response, flowCookie(value))))
  /** The answer of `callback` of provider sign-in, after its unit committed: a `303` through `respond` with `Location`,
    * `Cache-Control: no-store` and `Referrer-Policy: no-referrer`; the flow cookie cleared (`clearFlow`); then the
    * events through `audit`; then, for a new session, `replaced` and the session cookie `setCookie` serialises. */
  def signInAnswer(answer: SignInAnswer, respond: (Status, Json) => Response[IO], audit: AccountEvent => IO[Unit], setCookie: String => Header.Raw,
      replaced: => IO[Unit], clearFlow: Header.Raw): IO[Response[IO]] = {
    val response = redirect(answer.location, respond)
    ReplyEffects.effects[CheckedIO, Response[IO]](answer.events, answer.session, adding(response, clearFlow), event => audit(event).map(Right(_)),
      secret => adding(response.putHeaders(setCookie(secret)), clearFlow), replaced.map(Right(_))).rethrow
  }
  /** The protocol's `Retry-After` on a `503` raised outside the dispatcher once a request was routed to it: a `503` without
    * one gets `ImperativeAccountApi.UnavailableRetryAfterSeconds`; every other response is returned as it is. */
  def unavailableRetryAfter(response: Response[IO]): Response[IO] =
    if (response.status != Status.ServiceUnavailable || response.headers.get(CIString("Retry-After")).nonEmpty) response
    else response.putHeaders(Header.Raw(CIString("Retry-After"), ImperativeAccountApi.UnavailableRetryAfterSeconds.toString))
}
