package blabber.support

import blabber.domain.*
import blabber.storage.*
import cats.effect.{IO, Ref}
import cats.syntax.all.*
import java.time.Instant
import ponygirls.retrieval.{RetrievalHit, RetrievalPage, RetrievalQuery, SourceProjection}

/** What a test may know about the store's use: how many units of work, of either kind, are open and how many have ended. */
final case class StoreUse(open: Int, ended: Int)

/** A store that counts its units of work and can run one test step right after the next one ends, before the caller
  * of that unit continues. A unit that only reads and a pull are counted and followed as a unit that may write, and
  * each reaches the underlying store through its own entry. */
final class ObservedStore private (underlying: ChatStore, use: Ref[IO, StoreUse], next: Ref[IO, Option[IO[Unit]]]) extends ChatStore {
  private def observed[A](unit: IO[A]): IO[A] =
    use.update(u => u.copy(open = u.open + 1)) *>
      unit.guarantee(use.update(u => StoreUse(u.open - 1, u.ended + 1))) <*
      next.getAndSet(None).flatMap(_.sequence_)
  def transaction[A](work: ChatTransaction => A): IO[A] = observed(underlying.transaction(work))
  def read[A](work: ChatReads => A): IO[A] = observed(underlying.read(work))
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = observed(underlying.pull(pull, judge))
  def used: IO[StoreUse] = use.get
  def afterNextTransaction(step: IO[Unit]): IO[Unit] = next.set(Some(step))
}
object ObservedStore {
  def create(underlying: ChatStore): IO[ObservedStore] =
    (Ref.of[IO, StoreUse](StoreUse(0, 0)), Ref.of[IO, Option[IO[Unit]]](None)).mapN(new ObservedStore(underlying, _, _))
}

/** Presents every room at the end of its sequence, which no test can reach by posting. */
final class ExhaustedStore(underlying: ChatStore) extends ChatStore {
  def transaction[A](work: ChatTransaction => A): IO[A] = underlying.transaction(transaction => work(new ForwardingTransaction(transaction) {
    override def lockRoom(id: String): Option[Room] = super.lockRoom(id).map(_.copy(lastSeq = Int.MaxValue))
    override def lockOrCreateRoom(id: String, retentionDays: Int, createdBy: String, createdAt: Instant): Room =
      super.lockOrCreateRoom(id, retentionDays, createdBy, createdAt).copy(lastSeq = Int.MaxValue)
  }))
  def read[A](work: ChatReads => A): IO[A] = underlying.read(work)
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = underlying.pull(pull, judge)
}

/** Every read of a view, forwarded: a test overrides what it observes or changes. */
class ForwardingReads(underlying: ChatReads) extends ChatReads {
  def standing: CallerStanding = underlying.standing
  def room(id: String): Option[Room] = underlying.room(id)
  def roomIds: Vector[String] = underlying.roomIds
  def rooms(reader: Reader, onlineSince: Instant, unreadCap: Int): Vector[RoomSummary] = underlying.rooms(reader, onlineSince, unreadCap)
  def participants(room: String): Vector[Participant] = underlying.participants(room)
  def participantBySession(room: String, owner: String, sessionKey: String): Option[Participant] = underlying.participantBySession(room, owner, sessionKey)
  def person(room: String, owner: String): Option[Participant] = underlying.person(room, owner)
  def readable(room: String, reader: Reader): Option[Room] = underlying.readable(room, reader)
  def readableRooms(reader: Reader): Map[String, Int] = underlying.readableRooms(reader)
  def message(room: String, seq: Int): Option[Message] = underlying.message(room, seq)
  def postByRequest(senderId: Long, requestId: String): Option[StoredPost] = underlying.postByRequest(senderId, requestId)
  def pending(participant: Participant, after: Int, head: Int, limit: Int): Option[Pending] = underlying.pending(participant, after, head, limit)
  def history(room: String, reader: Reader, page: HistoryPage, limit: Int): Option[HistoryRead] = underlying.history(room, reader, page, limit)
  def roster(room: String, reader: Reader): Option[(Room, Vector[Participant])] = underlying.roster(room, reader)
  def memberRooms(account: String): Map[String, Boolean] = underlying.memberRooms(account)
  def visibleMessage(room: String, seq: Int, reader: Reader): Option[Message] = underlying.visibleMessage(room, seq, reader)
  def chatMessages(room: String, sender: Option[String], after: Int, limit: Int): Vector[Message] = underlying.chatMessages(room, sender, after, limit)
  def chatMessagesOf(bytes: Int): Vector[Message] = underlying.chatMessagesOf(bytes)
  def searchIndex(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = underlying.searchIndex(query, vector)
  def deliverable(query: RetrievalQuery, hit: RetrievalHit): Boolean = underlying.deliverable(query, hit)
}

class ForwardingTransaction(underlying: ChatTransaction) extends ForwardingReads(underlying) with ChatTransaction {
  def lockRoom(id: String): Option[Room] = underlying.lockRoom(id)
  def lockParticipants(ids: Vector[Long]): Unit = underlying.lockParticipants(ids)
  def lockOrCreateRoom(id: String, retentionDays: Int, createdBy: String, createdAt: Instant): Room = underlying.lockOrCreateRoom(id, retentionDays, createdBy, createdAt)
  def setTopic(room: String, topic: String): Unit = underlying.setTopic(room, topic)
  def setArchived(room: String, archived: Option[Archive]): Unit = underlying.setArchived(room, archived)
  def insertParticipant(participant: NewParticipant): Participant = underlying.insertParticipant(participant)
  def reattach(id: Long, nick: String, agent: AgentInfo, about: String, accept: Accept, activity: Option[Activity], seenAt: Instant): Participant =
    underlying.reattach(id, nick, agent, about, accept, activity, seenAt)
  def rejoin(id: Long, displayName: String, about: String, at: Instant): Participant = underlying.rejoin(id, displayName, about, at)
  def touch(id: Long, at: Instant, unlessAfter: Instant): Option[Int] = underlying.touch(id, at, unlessAfter)
  def withdraw(id: Long): Option[Int] = underlying.withdraw(id)
  def leave(id: Long, at: Instant): Unit = underlying.leave(id, at)
  def seen(id: Long, after: Int, at: Instant, activity: Option[Activity]): Option[Seen] = underlying.seen(id, after, at, activity)
  def markRead(id: Long, seq: Int): Option[Int] = underlying.markRead(id, seq)
  def appendMessage(message: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook]): Unit = underlying.appendMessage(message, requestId, outlooks)
  def absent(room: String, seenBefore: Instant, at: Instant): Int = underlying.absent(room, seenBefore, at)
  def expire(room: String, cutoff: Instant): ExpiredPart = underlying.expire(room, cutoff)
  def indexSource(source: SourceProjection): Unit = underlying.indexSource(source)
  def indexSources(sources: Vector[SourceProjection]): Unit = underlying.indexSources(sources)
  def purgeSource(id: String): Unit = underlying.purgeSource(id)
}

/** A store with barriers a test arms: each completes once, when the store reaches its point, so that a test waits for
  * a state of an operation instead of polling for it. `beforeLock`: the next `lockRoom` is about to wait for the room's
  * lock (the barrier completes before the statement); `afterPendingRead`: the next pull read has read its messages
  * (its last statement); `beforeTransaction`: a step that runs before the next transaction starts; `beforeParticipantLock`:
  * the next statement that writes or locks a participant's row is about to run; `afterSearchIndex`: a step that runs
  * right after the next read of the search index. A pull through it is the rule in one unit of work of the underlying
  * store, behind the same barriers, as the in-memory store and PostgreSQL run a pull: a store that runs a pull
  * otherwise is put around this one, not under it. */
final class HookedStore(underlying: ChatStore) extends ChatStore {
  private val lock = new java.util.concurrent.atomic.AtomicReference(Option.empty[java.util.concurrent.CompletableFuture[Unit]])
  private val pendingRead = new java.util.concurrent.atomic.AtomicReference(Option.empty[java.util.concurrent.CompletableFuture[Unit]])
  private val participantLock = new java.util.concurrent.atomic.AtomicReference(Option.empty[java.util.concurrent.CompletableFuture[Unit]])
  private val nextTransaction = new java.util.concurrent.atomic.AtomicReference(Option.empty[IO[Unit]])
  private val searched = new java.util.concurrent.atomic.AtomicReference(Option.empty[IO[Unit]])
  private def afterSearch(): Unit = searched.getAndSet(None).foreach { step =>
    import cats.effect.unsafe.implicits.global
    step.unsafeRunSync()
  }
  private def afterPending(): Unit = pendingRead.getAndSet(None).foreach(_.complete(()))
  /** A unit that only reads passes the barriers of the reads it makes, and the step before a unit. */
  def read[A](work: ChatReads => A): IO[A] = IO(nextTransaction.getAndSet(None)).flatMap(_.sequence_) *>
    underlying.read(view => work(new ForwardingReads(view) {
      override def searchIndex(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = { val page = super.searchIndex(query, vector); afterSearch(); page }
      override def pending(participant: Participant, after: Int, head: Int, limit: Int): Option[Pending] = { val read = super.pending(participant, after, head, limit); afterPending(); read }
    }))
  def transaction[A](work: ChatTransaction => A): IO[A] = IO(nextTransaction.getAndSet(None)).flatMap(_.sequence_) *>
    underlying.transaction(transaction => work(new ForwardingTransaction(transaction) {
      private def row(): Unit = participantLock.getAndSet(None).foreach(_.complete(()))
      override def lockRoom(id: String): Option[Room] = { lock.getAndSet(None).foreach(_.complete(())); super.lockRoom(id) }
      override def lockParticipants(ids: Vector[Long]): Unit = { if (ids.nonEmpty) row(); super.lockParticipants(ids) }
      override def reattach(id: Long, nick: String, agent: AgentInfo, about: String, accept: Accept, activity: Option[Activity], seenAt: Instant): Participant = {
        row(); super.reattach(id, nick, agent, about, accept, activity, seenAt)
      }
      override def rejoin(id: Long, displayName: String, about: String, at: Instant): Participant = { row(); super.rejoin(id, displayName, about, at) }
      override def touch(id: Long, at: Instant, unlessAfter: Instant): Option[Int] = { row(); super.touch(id, at, unlessAfter) }
      override def leave(id: Long, at: Instant): Unit = { row(); super.leave(id, at) }
      override def seen(id: Long, after: Int, at: Instant, activity: Option[Activity]): Option[Seen] = { row(); super.seen(id, after, at, activity) }
      override def markRead(id: Long, seq: Int): Option[Int] = { row(); super.markRead(id, seq) }
      override def searchIndex(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = { val page = super.searchIndex(query, vector); afterSearch(); page }
      override def pending(participant: Participant, after: Int, head: Int, limit: Int): Option[Pending] = { val read = super.pending(participant, after, head, limit); afterPending(); read }
    }))
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = PullRule.asUnit(transaction)(pull, judge)
  private def armed(slot: java.util.concurrent.atomic.AtomicReference[Option[java.util.concurrent.CompletableFuture[Unit]]]): IO[IO[Unit]] = IO {
    val reached = new java.util.concurrent.CompletableFuture[Unit]
    slot.set(Some(reached))
    IO.fromCompletableFuture(IO.pure(reached))
  }
  /** Armed now; the returned wait completes when the next `lockRoom` starts. */
  def beforeLock: IO[IO[Unit]] = armed(lock)
  /** Armed now; the returned wait completes when the next pull read has read its messages. */
  def afterPendingRead: IO[IO[Unit]] = armed(pendingRead)
  /** `step` runs before the next transaction starts. */
  def beforeTransaction(step: IO[Unit]): IO[Unit] = IO(nextTransaction.set(Some(step)))
  /** Armed now; the returned wait completes when the next statement that writes or locks a participant's row is about
    * to run (before the statement, so that it waits for a lock another transaction holds on that row). */
  def beforeParticipantLock: IO[IO[Unit]] = armed(participantLock)
  /** `step` runs, to its end, right after the next read of the search index, inside that transaction. */
  def afterSearchIndex(step: IO[Unit]): IO[Unit] = IO(searched.set(Some(step)))
}
