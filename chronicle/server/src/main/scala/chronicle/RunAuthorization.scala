package chronicle

import cats.effect.IO
import java.sql.Connection

final case class RunAuthority(identity: Identity,revision: Long) {
  override def toString: String = "RunAuthority(redacted)"
}

/** The authority of a run that outlasts the request which began it (an MCP test run, [[McpTestRuns]]): the caller's
  * browser session is judged when the run begins ([[capture]]) and again whenever the run goes on or is read
  * ([[verify]]), so that the run goes on, and what it read stays available, only for a caller whose session is still
  * live and only while nothing has changed of what the security epoch counts ([[AccessEpochs]]). Whatever the store:
  *
  *  - '''[[capture]]''' takes the identity of a browser session that has the scope Read; any other is refused
  *    `forbidden`, and the store is not asked. It answers the caller's identity as its session is judged now, by the
  *    re-check of the credentials ([[Credentials]]: the session is live by the shared account library's answer and
  *    its user's projection row is enabled, or the capture is refused `unauthorized`), and the security epoch, both
  *    of one state of the store: the epoch it answers is the epoch of the state in which it judged the session, so
  *    that no end of the session and no change that the epoch counts lies between the two.
  *  - '''[[verify]]''' judges a captured authority now, as a capture of its identity does, the session first. It
  *    refuses `unauthorized` when the session is no longer live, also while the epoch stands: a session that has an
  *    end ends by time alone, which advances no epoch. Of a session that is live it refuses `authorization-changed`
  *    when the epoch is not the captured one, whatever advanced it and also when what changed was changed back (the
  *    epoch only grows). Otherwise it answers the identity as the session is judged now.
  *
  * A [[RunAuthority]] holds the identity as `capture` answered it, which names the digest of the session's secret and
  * never the secret, and the epoch; it prints neither.
  *
  * PostgreSQL ([[PostgresRunAuthorization]]) keeps the one state by one transaction at REPEATABLE READ: the
  * statements of the re-check and the reading of the epoch all answer from the state at its first statement. */
trait RunAuthorization {
  def capture(identity: Identity): IO[RunAuthority]
  def verify(authority: RunAuthority): IO[Identity]
}

object SecurityEpoch {
  def current(c: Connection): Long =
    Sql.one(c,"SELECT revision FROM ch_security_epoch WHERE singleton")(_.getLong(1))
      .getOrElse(throw DomainError("security-state","security epoch is unavailable"))
}

final class PostgresRunAuthorization(db: Database,auth: Auth) extends RunAuthorization {
  def capture(identity: Identity): IO[RunAuthority] = IO.blocking {
    identity.requireBrowser()
    identity.requireScope(chronicle.api.Scope.Read)
    db.transaction { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      val current=auth.currentBrowser(c,identity)
      RunAuthority(current,SecurityEpoch.current(c))
    }
  }

  def verify(authority: RunAuthority): IO[Identity] = capture(authority.identity).map { current =>
    Check(current.revision==authority.revision,"authorization-changed","access changed; run data is no longer available")
    current.identity
  }
}
