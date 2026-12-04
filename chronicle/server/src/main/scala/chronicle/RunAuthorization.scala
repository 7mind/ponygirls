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
  *    its user's projection row is enabled, or the capture is refused `unauthorized`), and the security epoch.
  *  - '''The rows are of one snapshot.''' The rows by which the session is judged (the session's own row, the
  *    directory's rows, the projection row of its user) and the epoch that a capture answers come from one snapshot
  *    of the store. So a change of those rows that the epoch counts, the removal of the session for one, shows in
  *    the rows and in the epoch, or in neither.
  *  - '''The clock is not.''' Whether a session that has an end has reached it is judged at the moment the re-check
  *    reads the store's clock, which the snapshot does not fix. A session that is live when the snapshot is taken is
  *    refused `unauthorized` when its end comes before that reading; one whose end comes after the reading is judged
  *    live, also when the end comes before the epoch is read or before the capture returns.
  *  - '''A capture prevents nothing.''' The port promises no exclusion and no hold: another unit may change what a
  *    capture read, and the session's end may come, while the capture runs and as soon as it has answered. What it
  *    answers is the authority of its snapshot and of its reading of the clock, which may be superseded already.
  *  - '''[[verify]]''' judges a captured authority now, as a capture of its identity does, the session first. It
  *    refuses `unauthorized` when the session is no longer live, also while the epoch stands: a session that has an
  *    end ends by time alone, which advances no epoch. Of a session that is live it refuses `authorization-changed`
  *    when the epoch is not the captured one, whatever advanced it and also when what changed was changed back (the
  *    epoch only grows). Otherwise it answers the identity as the session is judged now.
  *
  * A [[RunAuthority]] holds the identity as `capture` answered it, which names the digest of the session's secret and
  * never the secret, and the epoch; it prints neither.
  *
  * PostgreSQL ([[PostgresRunAuthorization]]): one transaction at REPEATABLE READ, which only reads. Its snapshot is
  * taken by its first statement that reads, the first of the re-check; the re-check's rows and the epoch are read
  * from it. The clock is the database's at the statement that asks it (`clock_timestamp()`, which the re-check sends
  * only for a session that has an end, and before the epoch is read): no snapshot fixes it. The transaction holds
  * no row: a unit that changes one of them does not wait for it, and is not in its snapshot when it commits after
  * the snapshot was taken. */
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
