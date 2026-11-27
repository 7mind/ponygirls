package blabber.http

import blabber.domain.Caller
import cats.effect.IO

/** The standing of a browser session as the account system reports it now. `administrator`: the account is an
  * administrator of the service now (design 4.8; the role is read per request, never kept with the session). */
final case class Standing(administrator: Boolean)

/** What the live socket asks the account system (design 4.7). The account unit implements it over its sessions and
  * accounts, and tells the [[LiveHub]] at once when a session ends ([[LiveHub.endSession]]) or an account changes
  * ([[LiveHub.accountChanged]]); these answers are what the socket checks on every received frame, on every heartbeat
  * and before it sends. */
trait LiveSessions {
  /** Whether `origin`, the one `Origin` header of an upgrade request, is the service's own. */
  def allowsOrigin(origin: String): Boolean
  /** The standing of the browser session `caller` holds (its credential id names it); empty when that session no longer
    * authenticates: logged out, replaced by another login in its browser, its account disabled, removed or switched
    * off. A failure is an outage, not a refusal. */
  def standing(caller: Caller): IO[Option[Standing]]
}
object LiveSessions {
  /** Until the account unit: [[Callers.bearer]] yields bearer callers only, so no socket is ever opened. No origin is
    * the service's own and no browser session is live. */
  val bearerOnly: LiveSessions = new LiveSessions {
    def allowsOrigin(origin: String): Boolean = false
    def standing(caller: Caller): IO[Option[Standing]] = IO.pure(None)
  }
}
