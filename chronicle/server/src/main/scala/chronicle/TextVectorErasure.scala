package chronicle

import java.sql.{Connection,SQLException}
import scala.concurrent.duration.*

/** The erasure of the stored vectors of a space of the form `text` that no reference names
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R17, SV.R19, SV.R20, SV.R29).
  *
  * A vector belongs to an owner's text and to no piece: the reference of each piece names it, and every deletion of
  * a reference leaves the text's key in the queue (`ch_text_erasures`, migration 044), under its space and its owner.
  * A maintenance pass ([[PostgresMaintenance]]) takes the queue's rows, owner by owner, in units of this module. A
  * unit erases a vector only where no reference names it at the moment the unit decides, and that moment is exact:
  * the unit holds the owner's lock exclusively, a publication's batch holds it shared from before it reads or writes
  * a vector row or a reference to its end (`PassageStorage.shareOwnerLock`), and nothing else writes a reference. So
  * while the unit's statement runs no reference to a vector of its owner is being written, and what the statement
  * reads of them is what is true. A reference that another transaction is deleting meanwhile (a purge, a
  * retirement: neither takes the lock) is still there for the unit, which then keeps the vector; that deletion
  * queues the key again in its own transaction, and a later unit decides it. The foreign key of the references is
  * the last guard: a statement that would remove a vector to which a reference exists fails as a whole.
  *
  * Nothing is promised of when: a vector whose last reference a commit removed is erased by the next pass that
  * reaches its owner's queue rows, is granted the owner's lock within [[vectorLockWait]] and whose unit succeeds,
  * if no reference names it then. Until then no statement of the service returns it: every statement that reads a
  * stored vector reaches it through a piece's reference and that piece's search row. */
object TextVectorErasure {
  /** The queue rows that a unit takes at most. A unit deletes heap rows of 1.6 to 2 kB each and no entry of the
    * vector index, which a vacuum removes. Measured for the specification (its section 9, M5): a unit of 1,000 queue
    * rows took 21 to 75 ms, and wrote 0.12 MB of WAL where the rows it erased lay together and 11.0 MB where they
    * lay on as many pages, each logged whole after a checkpoint. */
  val vectorsPerStatement = 1000
  /** The longest that a unit waits for its owner's lock; a unit that is not granted the lock within it has changed
    * nothing, and its owner is passed over for this call. It is one of the wait's three bounds ([[awaiting]]): a
    * unit waits the least of this, of a quarter of the lock timeout of its own session ([[lockTimeoutDivisor]])
    * and of half of that session's statement timeout ([[statementTimeoutDivisor]]), in whole milliseconds and never
    * less than one. The session's two timeouts are the deployment's. */
  val vectorLockWait: FiniteDuration = 5.seconds
  /** A unit waits for its owner's lock at most this part of its session's lock timeout, a quarter: a batch of the
    * owner that arrives behind a waiting unit waits for that unit, and must not reach its own lock timeout by that
    * wait alone. */
  val lockTimeoutDivisor = 4
  /** A unit waits for its owner's lock at most this part of its session's statement timeout, a half. The request
    * of the lock is a statement: where the statement timeout ended it, it would end as a cancellation (SQLSTATE
    * 57014), which is no pass-over and fails the unit, its step and so the pass. The lock timeout must therefore end
    * the request first (SQLSTATE 55P03), and the other half is its margin. The request is given no longer statement
    * timeout than its session's, and a cancellation is never taken for a pass-over: an operator's cancellation of
    * the request ends it by the same SQLSTATE. */
  val statementTimeoutDivisor = 2

  /** What a unit did. */
  sealed trait Outcome
  /** The owner's lock was not granted within the wait: nothing was read and nothing changed. */
  case object PassedOver extends Outcome
  /** The lock was granted and the unit's statement ran: `queued` rows of the queue were taken off it; `erased`
    * vectors, to which no reference existed, were deleted; `referred` of the keys taken are kept, because a
    * reference names their vector. A key whose vector was gone already is counted in neither. */
  final case class Taken(queued: Int,erased: Int,referred: Int) extends Outcome

  /** The spaces and owners that have rows in the queue, in their order: one read of the queue's key, a probe for
    * each pair, whatever the number of rows of a pair. It reads the queue alone and locks no row. */
  def queued(c: Connection): List[(String,String)] =
    Sql.rows(c,"""WITH RECURSIVE pairs AS(
        (SELECT q.space,q.owner FROM ch_text_erasures q ORDER BY q.space,q.owner LIMIT 1)
        UNION ALL
        SELECT next.space,next.owner FROM pairs p CROSS JOIN LATERAL(SELECT q.space,q.owner FROM ch_text_erasures q WHERE (q.space,q.owner)>(p.space,p.owner) ORDER BY q.space,q.owner LIMIT 1) next)
      SELECT space,owner FROM pairs""")(r => (r.getString(1),r.getString(2)))

  /** Bounds the lock waits of the transaction of `c` for the unit's request of its owner's lock, by the least of
    * three: `wait`; a quarter of the session's own lock timeout ([[lockTimeoutDivisor]]); and half of the session's
    * own statement timeout ([[statementTimeoutDivisor]]). A session without a lock timeout, or without a statement
    * timeout, has no bound of it. The bound is in whole milliseconds, as PostgreSQL counts a lock timeout, and never
    * less than one, because a lock timeout of 0 is none: so under a lock timeout below 4 ms the wait is 1 ms, more
    * than a quarter of it, and under a statement timeout of 1 or 2 ms the statement timeout can end the request
    * first. The session's own timeouts are the deployment's, read as `ServerTimeout.tightenTransaction` reads them;
    * the statement timeout is left as it is. Returns the lock timeout as it was, which the unit gives back once it
    * has the lock. */
  private[chronicle] def awaiting(c: Connection,wait: FiniteDuration): String =
    Sql.one(c,s"""SELECT current_setting('lock_timeout'),set_config('lock_timeout',greatest(1,least(?::bigint,
      coalesce(nullif((extract(epoch from current_setting('lock_timeout')::interval)*1000)::bigint,0)/$lockTimeoutDivisor,?::bigint),
      coalesce(nullif((extract(epoch from current_setting('statement_timeout')::interval)*1000)::bigint,0)/$statementTimeoutDivisor,?::bigint)))::text,true)""",
      wait.toMillis,wait.toMillis,wait.toMillis)(_.getString(1)).get

  /** One erasing unit, the whole of its transaction (the caller's, on `Database.maintenance`), for the space `space`
    * and the owner `owner`: at most `bound` rows of the queue, the owner's lock awaited at most `wait`.
    *
    * In its order. (1) The transaction is READ COMMITTED, or the unit is refused `internal` before any statement:
    * the statement after the lock must see what was committed before the lock was granted, and a snapshot older than
    * the lock would not. (2) The owner's lock, exclusively, asked while the transaction holds no lock of a table and
    * of no row: a unit that waits keeps nothing from anyone but the owner's batches behind it. It waits at most
    * the least of `wait`, a quarter of its session's lock timeout and half of its session's statement timeout
    * ([[awaiting]]). Where the wait runs out (SQLSTATE 55P03) the unit ends [[PassedOver]] with nothing changed; a
    * request that is cancelled (SQLSTATE 57014) fails the unit, as it fails any statement. (3) The form of the
    * space, read from its row (a queue row of a space that is not registered in the form `text` is an invariant
    * violated: `internal`). (4) One statement: the queue's first `bound` rows of the space and the owner in the order
    * of their ids; of the owner's vector rows whose key is among theirs, those to which no row of the space's
    * reference table refers are deleted; the queue rows taken are deleted. No row is locked beforehand and none is
    * skipped, so that nothing is taken for absent because a lock hid it. It updates no row and deletes nothing else.
    *
    * A unit that fails has changed nothing. One that took fewer rows than `bound` left none of the owner in the
    * queue that it could see. */
  def unit(c: Connection,space: String,owner: String,bound: Int,wait: FiniteDuration): Outcome = {
    Check(c.getTransactionIsolation==Connection.TRANSACTION_READ_COMMITTED,"internal","an erasing unit of a space of the form text runs in a read-committed transaction")
    Check(bound>0 && wait>=1.millisecond,"internal","an erasing unit takes at least one queue row and waits at least a millisecond for its lock")
    val before=awaiting(c,wait)
    val asking=c.setSavepoint()
    val granted=try { Sql.exec(c,"SELECT pg_advisory_xact_lock(hashtextextended(?,0))",StoredVector.Text.lock(space,owner)); true }
      catch { case timeout: SQLException if PostgresFailures.lockTimeout(timeout) => c.rollback(asking); false }
    if(!granted) PassedOver
    else {
      c.releaseSavepoint(asking)
      Sql.exec(c,"SELECT set_config('lock_timeout',?,true)",before)
      val text=StoredVector.of(c,space) match {
        case Some(text: StoredVector.Text) => text
        case other => throw DomainError("internal",s"the queue of vectors to erase names the space $space, which is ${other.fold("not registered")(_.form)}")
      }
      Sql.one(c,s"""WITH taken AS MATERIALIZED(SELECT q.id,q.text_key FROM ch_text_erasures q WHERE q.space=? AND q.owner=? ORDER BY q.id LIMIT ?),
          erased AS(DELETE FROM ${text.vectors} v WHERE v.owner=? AND v.text_key IN(SELECT t.text_key FROM taken t)
            AND NOT EXISTS(SELECT 1 FROM ${text.pieces} r WHERE r.owner=v.owner AND r.text_key=v.text_key) RETURNING v.text_key),
          removed AS(DELETE FROM ch_text_erasures q USING taken t WHERE q.space=? AND q.owner=? AND q.id=t.id RETURNING q.id)
        SELECT (SELECT count(*) FROM removed),(SELECT count(*) FROM erased),
          (SELECT count(DISTINCT t.text_key) FROM taken t WHERE EXISTS(SELECT 1 FROM ${text.pieces} r WHERE r.owner=? AND r.text_key=t.text_key))""",
        space,owner,bound,owner,space,owner,owner)(r => Taken(r.getInt(1),r.getInt(2),r.getInt(3))).get
    }
  }
}
