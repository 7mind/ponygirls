package chronicle

import cats.effect.IO
import izumi.functional.bio.{Error2,F}
import java.sql.Connection

final case class RunAuthority(identity: Identity,revision: Long) {
  private[chronicle] def verified(current: RunAuthority): Either[DomainError,Identity] =
    Either.cond(current.revision==revision,current.identity,DomainError("authorization-changed","access changed; run data is no longer available"))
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
  *  - '''The rows and the epoch are read by one snapshot.''' They are the rows by which the session is judged (the
  *    session's own row, the directory's rows, the projection row of its user) and the epoch that the capture
  *    answers. So a change of those rows that the epoch counts, the removal of the session for one, shows in the
  *    rows and in the epoch, or in neither; or, where a store removes rows without regard to a reader's snapshot
  *    (PostgreSQL's TRUNCATE), in the rows alone. It never shows in the epoch alone. The rows alone is the safe
  *    direction: the capture is then refused, or a later [[verify]] finds the epoch advanced.
  *  - '''The clock is not.''' Whether a session that has an end has reached it is judged at the moment the re-check
  *    reads the store's clock, which the snapshot does not fix. A session that is live when the snapshot is taken is
  *    refused `unauthorized` when its end comes before that reading; one whose end comes after the reading is judged
  *    live, also when the end comes before the epoch is read or before the capture returns.
  *  - '''A capture prevents nothing.''' That is what the port promises: no exclusion and no hold. Another unit may
  *    change what a capture read, and the session's end may come, while the capture runs and as soon as it has
  *    answered; what it answers is the authority of its snapshot and of its reading of the clock, which may be
  *    superseded already. What a store's own locks happen to delay beside a capture (PostgreSQL's, below) is that
  *    store's alone, and promised by nobody.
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
  * by it. The snapshot holds for ordinary changes of rows: one that commits after it was taken is not in what the
  * transaction reads. A TRUNCATE is not held back by it: once that has committed, a table which the transaction
  * had not read before is empty to it, while the epoch it reads is still the snapshot's. The clock is the
  * database's at the statement that asks it (`clock_timestamp()`, which the re-check sends only for a session that
  * has an end, and before the epoch is read): no snapshot fixes it. The transaction takes no row lock, so a unit
  * that changes a row does not wait for it. Its reads do hold their tables' ACCESS SHARE locks until it ends: an
  * operation that needs a table exclusively (a TRUNCATE, the lock of a migration or of a way-back script) waits
  * for a capture that has read the table, or ends by its own lock timeout. */
trait RunAuthorization {
  def capture(identity: Identity): IO[RunAuthority]
  def verify(authority: RunAuthority): IO[Identity]
}

/** Run policy above the store's atomic session/epoch snapshots. A failed verification always invalidates
  * the run, including an unavailable snapshot; only a caller awaiting the result receives that failure. */
private[chronicle] trait McpRunAuthorization[F[+_,+_]] {
  import McpRunService.Failure
  def capture(identity: Identity): F[Failure,RunAuthority]
  def verify(authority: RunAuthority)(lost: => F[Nothing,Unit]): F[Failure,Identity]
  def retain(authority: RunAuthority)(lost: => F[Nothing,Unit]): F[Nothing,Unit]
}

private[chronicle] object McpRunAuthorization {
  import McpRunService.{Failure,Faults,checked}

  trait Snapshots[F[+_,+_]] {
    def capture(identity: Identity): F[Failure,RunAuthority]
    def verify(authority: RunAuthority): F[Failure,Identity]
  }

  def revoked(error: DomainError): Boolean = Set("unauthorized","forbidden","security-state","authorization-changed").contains(error.code)

  final class Impl[F[+_,+_]: Error2](snapshots: Snapshots[F],faults: Faults[F]) extends McpRunAuthorization[F] {
    def capture(identity: Identity): F[Failure,RunAuthority] = F.fromEither(checked {
      identity.requireBrowser()
      identity.requireScope(chronicle.api.Scope.Read)
    }) *> snapshots.capture(identity)

    def verify(authority: RunAuthority)(lost: => F[Nothing,Unit]): F[Failure,Identity] =
      faults.onDefect(snapshots.verify(authority))(lost).catchAll(error => lost *> F.fail(error))

    def retain(authority: RunAuthority)(lost: => F[Nothing,Unit]): F[Nothing,Unit] =
      faults.recoverDefect(snapshots.verify(authority).void)(lost).catchAll(_ => lost)
  }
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

  def verify(authority: RunAuthority): IO[Identity] = capture(authority.identity).flatMap(current => IO.fromEither(authority.verified(current)))
}
