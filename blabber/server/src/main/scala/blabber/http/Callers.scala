package blabber.http

import blabber.domain.Caller
import cats.effect.IO
import org.http4s.{Request, Response}
import ponygirls.auth.Captured

/** Which kind of credential a route serves (design 4.4): a bearer token, a browser session, or either. The other kind
  * is `forbidden` once the caller is authenticated. */
enum Served { case Bearer, BrowserSession, Either }

/** How a route takes its caller: the kind it serves; whether a browser session's request names its account with
  * exactly one `X-Account-Actor` (every route but `whoami`, the live socket and the Models view, design 4.5); whether
  * a browser session's request needs the same-origin proof of a write (every `POST`). */
final case class Admission(served: Served, actor: Boolean, write: Boolean)
object Admission {
  /** `attach`, `post`, `pull`: an agent session acts. */
  val Bearer: Admission = Admission(Served.Bearer, actor = true, write = true)
  /** `join`, `leave`, `say`, `read-mark`, `archive`: the person acts. */
  val Person: Admission = Admission(Served.BrowserSession, actor = true, write = true)
  /** `history`, `roster`, `detach`, `search`: either credential, a `POST`. */
  val Either: Admission = Admission(Served.Either, actor = true, write = true)
  /** `rooms`, `capabilities`: either credential, a `GET`. */
  val EitherRead: Admission = Admission(Served.Either, actor = true, write = false)
  /** `whoami`: either credential, without the actor (the tab reads it there). */
  val Identity: Admission = Admission(Served.Either, actor = false, write = false)
  /** The live socket's upgrade: a browser session, without the actor (a browser cannot set it on a WebSocket). */
  val Live: Admission = Admission(Served.BrowserSession, actor = false, write = false)
  /** The dashboard's Models view (`/api/models/`): a browser session, a `GET`, without the actor. The actor names the
    * account a tab acts as; this answer is the whole service's, the same for every signed-in account, and names
    * none, and the shared module that asks for it sends the session's cookie and nothing else. */
  val Models: Admission = Admission(Served.BrowserSession, actor = false, write = false)
}

/** A request's caller and the credential the account system admitted it by. */
final case class Admitted(caller: Caller, credential: Captured)

/** The port through which the routes learn who calls. `admit` before a byte of the body is read; `recheck` after the
  * body and after every wait (a pull's wakes, search's query vector, a live socket's checks): the request still presents
  * the admitted credential and it still authenticates the same account and credential, with the caller as it is now
  * (its role included), or `unauthorized`; `delivered` renews a browser session's cookie on a response. Refusals are
  * [[blabber.domain.Fault]]s. */
trait Callers {
  def admit(request: Request[IO], admission: Admission): IO[Admitted]
  def recheck(request: Request[IO], admission: Admission, admitted: Admitted): IO[Admitted]
  def delivered(response: Response[IO], admitted: Admitted): Response[IO]
}
