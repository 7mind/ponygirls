package blabber.http

/** The standing of a browser session as the account system reports it now. `administrator`: the account is an
  * administrator of the service now (design 4.8; the role is read per request, never kept with the session). */
final case class Standing(administrator: Boolean)

/** What the live socket's upgrade asks the account system beyond its caller (design 4.5): whether the one `Origin` of
  * the upgrade is the service's own. A socket's standing is the caller re-checked through [[Callers.recheck]] (design
  * 4.7); the account system tells the [[LiveHub]] at once when a session ends ([[LiveHub.endSession]]) or an account
  * changes ([[LiveHub.accountChanged]]). */
trait LiveSessions {
  def allowsOrigin(origin: String): Boolean
}
