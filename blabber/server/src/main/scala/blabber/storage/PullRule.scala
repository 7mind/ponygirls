package blabber.storage

import blabber.domain.*
import cats.effect.IO
import java.time.Instant
import scala.util.control.{NoStackTrace, NonFatal}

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

  /** Whether `now` is `before` in everything but what an acknowledgement writes: the same participant of the same
    * session, active or not as it was, accepting what it accepted, described as it was. */
  def alone(before: Participant, now: Participant): Boolean =
    now.copy(ackedSeq = before.ackedSeq, lastSeenAt = before.lastSeenAt, activity = before.activity) == before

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
  * acknowledgement in a later one. One part of what a pull delivers is not here: which of the messages in its window
  * it returns (those [[blabber.domain.Message.deliverableTo]] its participant, the newest `limit`, the number of the
  * others) is selected by [[ChatReads.pending]], each store's own query. The rule decides what that read is asked:
  * the participant as acknowledged, the cursor, the answer's head, the limit. The stores' selections are held
  * together by the cases that run on all of them (the store's contract of a pull), not by a call. */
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

  /** What a store that writes a pull's acknowledgement in a later state than the answer's knows, when it records the
    * pull ([[Decided.written]]), of the pull's participant between the two states. */
  enum Since {
    /** Nothing: the rule compares what the unit that writes reads with what the answer's state had. The answer stands
      * where the participant of the session is as that state had it in everything but what acknowledgements write
      * ([[Acknowledgement.alone]]) and the head of its room is that state's; otherwise the pull is decided again. The
      * head is asked because one write of a participant moves no value of it, a session that attaches again as it is
      * at the instant of its last attach: where a message was stored before such an attach, the head tells it. Where
      * none was, nothing does, and the pull then stands although its participant was written in between: what it read
      * of its participant and of the room is what that attach left, but its caller was judged before the attach and
      * is not judged again, which is less than [[ChatStore.pull]] asks ("One step"). And every message stored between
      * the answer and the acknowledgement makes the pull be decided again, which is more than it asks. So `Unknown`
      * is a comparison, and a comparison cannot see a write that preserves every value: a store that passes it does
      * not judge the caller again after such a write. A production adapter must pass its own mark
      * ([[OnlyAcknowledgements]] or [[Written]]); `Unknown` is for a store that has none, as a test store. */
    case Unknown
    /** The store vouches that since the answer's state no unit of work has written the participant otherwise than by
      * an acknowledgement: no attach of its session, also none that moved no value of it, no detach, no archive, no
      * absence sweep, no deletion by retention. The answer stands whatever the head of the room has become. */
    case OnlyAcknowledgements
    /** A unit of work has written the participant otherwise than by an acknowledgement since the answer's state, or
      * the store cannot say that none has (the participant is gone, or the session's participant is another one):
      * the pull is decided again. */
    case Written
  }

  /** A pull decided in one state of the store, the answer's, and not yet recorded: what it read there (`found`, its
    * participant as that state had it; `answer`, with that state's head) and the acknowledgement it decided, with the
    * cursor as the pull asked it. The store writes it later, in a unit of work of its own making and with whatever
    * else that unit writes, by [[written]], and the pull has ended only when that unit has. */
  final case class Decided(pull: SessionPull, found: Participant, answer: Pending, acknowledgement: Acknowledgement) {
    /** How far the acknowledgement reaches as the answer's state decided it: the smaller of the pull's cursor and that
      * state's head ([[Acknowledgement.reach]]). This, and never the cursor, is what a later unit of work writes:
      * [[ChatTransaction.seen]] bounds what it is given by the head of the unit that writes, and where a message was
      * stored since the answer's state a cursor beyond the answer's head would be recorded up to that message, which
      * the pull neither returned nor passed. A head only grows, so the reach is never beyond the head of the unit that
      * writes, and `seen` records the larger of what the participant has there and the reach. */
    def reach: Int = Acknowledgement.reach[Acknowledgement.Read](acknowledgement.after, answer.head)

    /** Records the pull in `unit`, the unit of work that writes its acknowledgement, so that the pull is one step for
      * its participant ([[ChatStore.pull]]). `since`: what the store knows of the participant between the answer's
      * state and this unit ([[Since]]): a production store passes what its own mark says, never [[Since.Unknown]],
      * whose comparison cannot see a write that preserves every value.
      *
      * '''Where the answer stands''' (the store vouches for the participant, or the rule's comparison finds it and
      * the head as the answer's state had them), the acknowledgement is written as that state decided it:
      * [[ChatTransaction.seen]] is given [[reach]], in every form, with the pull's sight and activity. Nothing later
      * than the answer's state enters it: not the head of this unit, where a message was stored since.
      *
      * '''Otherwise the pull is decided again''', here, as one unit of work decides it ([[PullRule.pull]] over
      * [[within]]): its participant, the head and the messages as this unit has them, and the judgement of its
      * caller asked again.
      *
      * '''The outcome:''' the answer, the earlier one or the one decided here; nothing, when the participant is not
      * active (any more), and then nothing was written; or what the judgement threw, and then nothing of this pull
      * was written either and `unit` goes on with what else it writes.
      *
      * '''What `unit` must be:''' a unit of work whose reads of the participant and of the room and whose write of
      * the acknowledgement take effect as of one state, or that fails `conflict-with-writer`: the unit of a store that
      * orders its units where it writes (one writer at a time, or a unit that is refused when another wrote first).
      * The unit of a store that excludes by a lock is that only once it has named the participant
      * ([[ChatTransaction.lockParticipants]]), which this does not do before it reads: such a store runs a pull as one
      * unit of work ([[asUnit]]).
      *
      * '''A unit made again.''' A store that makes the unit that writes again, after it was refused for another
      * writer, calls this again for every pull in the new unit: what an earlier call returned is void with its unit,
      * and the judgement may be asked once in each call. */
    def written(unit: ChatTransaction, judgement: CallerStanding => Unit, since: Since): Either[Throwable, Option[Pending]] = {
      val stands = since match {
        case Since.OnlyAcknowledgements => true
        case Since.Written => false
        case Since.Unknown =>
          unit.participantBySession(pull.room, pull.owner, pull.sessionKey).exists(Acknowledgement.alone(found, _)) && unit.room(pull.room).exists(_.lastSeq == answer.head)
      }
      if (stands) Right(unit.seen(acknowledgement.participant, reach, acknowledgement.at, acknowledgement.activity).map(_ => answer))
      else {
        var refused = Option.empty[Throwable]
        val asked: CallerStanding => Unit = standing => try judgement(standing) catch { case NonFatal(error) => refused = Some(error); throw error }
        // The rule judges before it decides or writes anything: what the judgement threw left nothing of this pull.
        try Right(PullRule.pull(within(unit, asked), pull)) catch { case NonFatal(error) if refused.exists(_ eq error) => Left(error) }
      }
    }
  }
  /** A pull for a store that reads the answer in one state and writes the acknowledgement in a later one: `reads` is
    * a unit of work that only reads and answers every call from one state, the answer's. Nothing is written here.
    * Empty when the pull answers empty: such a pull is a unit that only read. */
  def atSnapshot(reads: ChatReads, pull: SessionPull, judgement: CallerStanding => Unit): Option[Decided] = {
    var decided = Option.empty[(Participant, Acknowledgement)]
    val steps = new Steps {
      def session(room: String, owner: String, sessionKey: String): Option[Participant] = reads.participantBySession(room, owner, sessionKey)
      def name(participant: Option[Long]): Unit = ()
      def judge(): Unit = judgement(reads.standing)
      def acknowledge(found: Participant, acknowledgement: Acknowledgement): Option[Seen] = for {
        room <- reads.room(found.room)
        seen <- acknowledgement.recorded(found, room.lastSeq)
      } yield { decided = Some((found, acknowledgement)); seen }
      def pending(participant: Participant, after: Int, head: Int, limit: Int): Option[Pending] = reads.pending(participant, after, head, limit)
    }
    for { answer <- PullRule.pull(steps, pull); (found, acknowledgement) <- decided } yield Decided(pull, found, answer, acknowledgement)
  }
}
