package blabber.storage

import blabber.domain.*
import cats.effect.IO
import java.time.Instant
import scala.util.control.NoStackTrace

/** What a pull records of its participant ([[ChatTransaction.seen]]): the sequence it acknowledges up to, the time of
  * the sight, and the activity where the pull reports one. What it leaves of the participant is written once, here
  * ([[Acknowledgement.left]]), for every store: a store that reads its rows out evaluates it ([[recorded]]); a store
  * that decides inside a statement of its own renders it into that statement ([[Acknowledgement.Values]]). */
final case class Acknowledgement(participant: Long, after: Int, at: Instant, activity: Option[Activity]) {
  /** `participant` as this acknowledgement leaves it when it is decided against the room head `head`, with that head;
    * empty for a participant that is not active, which is acknowledged nothing. */
  def recorded(participant: Participant, head: Int): Option[Seen] = Option.when(participant.active) {
    val left = Acknowledgement.left[Acknowledgement.Read](participant.ackedSeq, participant.activity, head, after, at, activity)
    Seen(participant.copy(ackedSeq = left.ackedSeq, lastSeenAt = Some(left.lastSeenAt), activity = left.activity), head)
  }
  /** This acknowledgement as it was decided against `head`: it reaches no further than that head, whatever the head
    * is when it is written. What a store writes later ([[PullRule.Decided]]). */
  def decidedAt(head: Int): Acknowledgement = copy(after = Acknowledgement.reach[Acknowledgement.Read](after, head))
}
object Acknowledgement {
  /** The values an acknowledgement is decided from, as a store has them: read out of its rows ([[Read]]), or the terms
    * of a statement that decides inside the store. */
  trait Values[V[_]] {
    def larger(left: V[Int], right: V[Int]): V[Int]
    def smaller(left: V[Int], right: V[Int]): V[Int]
    /** `reported` where it holds a value, otherwise `kept`. */
    def orKept[A](reported: V[Option[A]], kept: V[A]): V[A]
  }
  /** A value read out of the store. */
  type Read[A] = A
  given Values[Read] with {
    def larger(left: Int, right: Int): Int = left.max(right)
    def smaller(left: Int, right: Int): Int = left.min(right)
    def orKept[A](reported: Option[A], kept: A): A = reported.getOrElse(kept)
  }

  /** How far an acknowledgement of `after` reaches in a room whose head is `head`: never beyond the head. */
  def reach[V[_]](after: V[Int], head: V[Int])(using values: Values[V]): V[Int] = values.smaller(after, head)
  /** The acknowledged sequence after an acknowledgement of `after` at the head `head` on a participant that has
    * `stored`: never backwards ([[ChatTransaction.seen]], [[ChatTransaction.markRead]]). */
  def sequence[V[_]](stored: V[Int], after: V[Int], head: V[Int])(using values: Values[V]): V[Int] = values.larger(stored, reach(after, head))
  /** The three values a pull's acknowledgement writes. */
  final case class Left[V[_]](ackedSeq: V[Int], lastSeenAt: V[Instant], activity: V[Activity])
  /** What a pull's acknowledgement leaves of a participant that has the acknowledged sequence `stored` and the
    * activity `kept`, at the room head `head`: the sequence by [[sequence]], the sight `at`, and the reported activity
    * where one is reported. */
  def left[V[_]](stored: V[Int], kept: V[Activity], head: V[Int], after: V[Int], at: V[Instant], reported: V[Option[Activity]])(using values: Values[V]): Left[V] =
    Left(sequence(stored, after, head), at, values.orKept(reported, kept))
}

/** The rule of a pull, written once for every store ([[ChatStore.pull]]): whose pull it is, when its caller is judged,
  * what it acknowledges and what it delivers. No store decides any of it: a store supplies the steps as it can run
  * them ([[PullRule.Steps]]) and calls [[PullRule.pull]], through [[PullRule.asUnit]] where a pull is one unit of work
  * of the store, through [[PullRule.atSnapshot]] where the store reads the answer in one state and writes the
  * acknowledgement in a later one. */
object PullRule {
  /** What the rule asks of a store, each step as the store can run it. */
  trait Steps {
    /** The participant of the room, owner and session key, active or left ([[ChatReads.participantBySession]]). */
    def session(room: String, owner: String, sessionKey: String): Option[Participant]
    /** Names the participant the pull writes ([[ChatTransaction.lockParticipants]]). A store that orders its units
      * where it writes, without a wait, has nothing to do here. */
    def name(participant: Option[Long]): Unit
    /** Asks for the judgement of the caller ([[ChatReads.standing]]); what it throws ends the pull. */
    def judge(): Unit
    /** Decides `acknowledgement` for `found`, the participant as the store has it, against the head of its room:
      * the two of one state, the answer's. The store writes it there, or keeps what was decided and writes it later.
      * Empty when the participant is not active (any more). */
    def acknowledge(found: Participant, acknowledgement: Acknowledgement): Option[Seen]
    /** [[ChatReads.pending]]. */
    def pending(participant: Participant, after: Int, head: Int, limit: Int): Option[Pending]
  }

  /** One read of a pull over the steps of a store: the answer, or empty when the room has no active participant of the
    * pull's owner and session key. */
  def pull(steps: Steps, pull: SessionPull): Option[Pending] = {
    val session = steps.session(pull.room, pull.owner, pull.sessionKey)
    // Named before the judgement: where a store waits for the participant, no wait comes after the judgement. The
    // judgement is asked whatever the pull found: a caller that no longer stands learns nothing of the room.
    steps.name(session.map(_.id))
    steps.judge()
    for {
      found <- session.filter(_.active)
      // The participant as acknowledged and the head its acknowledgement was decided against are the answer's: what
      // it accepts in that state decides what is delivered, and what is stored above that head is not passed.
      seen <- steps.acknowledge(found, Acknowledgement(found.id, pull.after, pull.at, pull.activity))
      pending <- steps.pending(seen.participant, pull.after, seen.head, pull.limit)
    } yield pending
  }

  /** The steps in one unit of work that may write: each is the unit's primitive, and the acknowledgement is written
    * where it is decided. */
  def within(unit: ChatTransaction, judgement: CallerStanding => Unit): Steps = new Steps {
    def session(room: String, owner: String, sessionKey: String): Option[Participant] = unit.participantBySession(room, owner, sessionKey)
    def name(participant: Option[Long]): Unit = unit.lockParticipants(participant.toVector)
    def judge(): Unit = judgement(unit.standing)
    def acknowledge(found: Participant, acknowledgement: Acknowledgement): Option[Seen] =
      unit.seen(acknowledgement.participant, acknowledgement.after, acknowledgement.at, acknowledgement.activity)
    def pending(participant: Participant, after: Int, head: Int, limit: Int): Option[Pending] = unit.pending(participant, after, head, limit)
  }
  /** Ends the unit of work of a pull that answers empty as a `work` that threw: nothing of it exists, whatever the
    * unit did before it learnt that. One for each pull: a store may attach to it what it met while it undid the unit. */
  private final class Empty extends RuntimeException("a pull without an active participant") with NoStackTrace
  /** A pull as one unit of work that may write, for a store whose pull is that: `transaction` is the store's entry
    * ([[ChatStore.transaction]]). The answer's state is the unit's when its acknowledgement is written, and the
    * acknowledgement is recorded when the unit ends. */
  def asUnit(transaction: (ChatTransaction => Pending) => IO[Pending])(pull: SessionPull, judgement: CallerStanding => Unit): IO[Option[Pending]] =
    transaction(unit => PullRule.pull(within(unit, judgement), pull).getOrElse(throw new Empty)).map(Option(_)).recover { case _: Empty => None }

  /** A pull decided in one state of the store and not yet recorded: its answer, and the acknowledgement as it was
    * decided there. The store writes it later, in a unit of work of its own making and with whatever else that unit
    * writes, by [[written]]; the pull has its answer only when that unit has ended and `written` was true in it. */
  final case class Decided(answer: Pending, acknowledgement: Acknowledgement) {
    /** Writes the acknowledgement to the participant as it is in `unit`; false when the participant is not active any
      * more: then nothing is written and the pull answers empty. */
    def written(unit: ChatTransaction): Boolean = unit.seen(acknowledgement.participant, acknowledgement.after, acknowledgement.at, acknowledgement.activity).nonEmpty
  }
  /** A pull for a store that reads the answer in one state and writes the acknowledgement in a later one: `reads` is
    * a unit of work that only reads and answers every call from one state, the answer's. Nothing is written here.
    * Empty when the pull answers empty. */
  def atSnapshot(reads: ChatReads, pull: SessionPull, judgement: CallerStanding => Unit): Option[Decided] = {
    var decided = Option.empty[Acknowledgement]
    val steps = new Steps {
      def session(room: String, owner: String, sessionKey: String): Option[Participant] = reads.participantBySession(room, owner, sessionKey)
      def name(participant: Option[Long]): Unit = ()
      def judge(): Unit = judgement(reads.standing)
      def acknowledge(found: Participant, acknowledgement: Acknowledgement): Option[Seen] = for {
        room <- reads.room(found.room)
        seen <- acknowledgement.recorded(found, room.lastSeq)
      } yield { decided = Some(acknowledgement.decidedAt(room.lastSeq)); seen }
      def pending(participant: Participant, after: Int, head: Int, limit: Int): Option[Pending] = reads.pending(participant, after, head, limit)
    }
    for { answer <- PullRule.pull(steps, pull); acknowledgement <- decided } yield Decided(answer, acknowledgement)
  }
}
