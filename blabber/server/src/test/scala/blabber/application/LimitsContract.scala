package blabber.application

import blabber.domain.*
import blabber.storage.{ChatReads, ChatStore, ChatTransaction, Pending, PullRule, SessionPull}
import blabber.support.{ForwardingTransaction, World}
import blabber.support.Fixtures.*
import cats.effect.IO
import cats.syntax.all.*
import java.util.concurrent.atomic.AtomicBoolean
import scala.concurrent.duration.*

/** While `failing` is set, lets the work of a transaction end and then rolls the transaction back with an error: for
  * the caller a commit that failed, here one that certainly stored nothing. */
private final class RollingBackStore(underlying: ChatStore, failing: AtomicBoolean) extends ChatStore {
  def transaction[A](work: ChatTransaction => A): IO[A] = underlying.transaction { transaction =>
    val result = work(transaction)
    if (failing.get) throw new IllegalStateException("synthetic commit failure, rolled back") else result
  }
  def read[A](work: ChatReads => A): IO[A] = transaction(work)
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = PullRule.asUnit(transaction)(pull, judge)
}
/** While `failing` is set, commits a transaction and then reports an error: a commit whose answer was lost. */
private final class LostAnswerStore(underlying: ChatStore, failing: AtomicBoolean) extends ChatStore {
  def transaction[A](work: ChatTransaction => A): IO[A] =
    underlying.transaction(work).flatMap(result => if (failing.get) IO.raiseError(new IllegalStateException("synthetic lost commit answer")) else IO.pure(result))
  def read[A](work: ChatReads => A): IO[A] = transaction(work)
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = PullRule.asUnit(transaction)(pull, judge)
}

/** Fails the storing of a message while `failing` is set, after every check of the service has passed. */
private final class RefusingStore(underlying: ChatStore, failing: AtomicBoolean) extends ChatStore {
  def transaction[A](work: ChatTransaction => A): IO[A] = underlying.transaction(transaction => work(new ForwardingTransaction(transaction) {
    override def appendMessage(message: Message, requestId: Option[String], outlooks: Vector[RecipientOutlook]): Unit =
      if (failing.get) throw new IllegalStateException("synthetic storage failure") else super.appendMessage(message, requestId, outlooks)
  }))
  def read[A](work: ChatReads => A): IO[A] = underlying.read(work)
  def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = underlying.pull(pull, judge)
}

trait LimitsContract { self: ContractBase =>
  checkWith("a participant posts postsPerMinute messages in any minute; the refusal says when the next one is admitted", limits.copy(postsPerMinute = 3)) { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.post(Alice, "pi:a1", "one")
    _ <- world.time.advance(20.seconds)
    _ <- world.post(Alice, "pi:a1", "two")
    _ <- world.post(Alice, "pi:a1", "three")
    refused <- expectFault(world.post(Alice, "pi:a1", "four"), FaultCode.RateLimited)
    _ = assertEquals(refused.retryAfterSeconds, Some(40L))
    other <- world.post(Bob, "pi:b1", "bob is not limited by alice")
    _ = assertEquals(other.seq, 4)
    _ <- world.time.advance(40.seconds - 1.milli)
    close <- expectFault(world.post(Alice, "pi:a1", "four"), FaultCode.RateLimited)
    _ = assertEquals(close.retryAfterSeconds, Some(1L))
    _ <- world.time.advance(1.milli)
    admitted <- world.post(Alice, "pi:a1", "four")
    _ = assertEquals(admitted.seq, 5)
    _ <- expectFault(world.post(Alice, "pi:a1", "five"), FaultCode.RateLimited)
    stored <- world.history(Root)
    _ = assertEquals(bodies(stored), Vector("one", "two", "three", "bob is not limited by alice", "four"))
  } yield () }

  check("an identical body of the same participant within the duplicate window is a conflict") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.post(Alice, "pi:a1", "same words")
    _ <- expectRefusal(world.post(Alice, "pi:a1", "same words"), FaultCode.Conflict, FaultReason.DuplicateBody)
    _ <- expectRefusal(world.post(Alice, "pi:a1", "same words", to = Vector("bob/reviewer")), FaultCode.Conflict, FaultReason.DuplicateBody)
    fromBob <- world.post(Bob, "pi:b1", "same words")
    different <- world.post(Alice, "pi:a1", "same words.")
    _ = assertEquals((fromBob.seq, different.seq), (2, 3))
    _ <- world.time.advance(limits.duplicateWindow - 1.milli)
    _ <- expectRefusal(world.post(Alice, "pi:a1", "same words"), FaultCode.Conflict, FaultReason.DuplicateBody)
    _ <- world.time.advance(1.milli)
    again <- world.post(Alice, "pi:a1", "same words")
    _ = assertEquals(again.seq, 4)
  } yield () }

  check("a post that is refused or not stored is not counted: the corrected or repeated post is no duplicate") { world =>
    val failing = new AtomicBoolean(false)
    World.create(new RefusingStore(world.store, failing), limits.copy(postsPerMinute = 2)).flatMap { limited => for {
      _ <- limited.attach(Alice, "pi:a1", "api")
      _ <- limited.attach(Bob, "pi:b1", "reviewer")
      _ <- expectRefusal(limited.post(Alice, "pi:a1", "review this", to = Vector("bob/reviewr")), FaultCode.Invalid, FaultReason.RecipientNotActive)
      _ <- expectFault(limited.post(Alice, "pi:a1", "review this", replyTo = Some(9)), FaultCode.Invalid)
      _ = failing.set(true)
      lost <- limited.post(Alice, "pi:a1", "review this", requestId = "call-7").attempt
      _ = assert(lost.left.exists(_.isInstanceOf[IllegalStateException]), lost.toString)
      _ = failing.set(false)
      _ = assertEquals(limited.limiter.participants, 0)
      stored <- limited.post(Alice, "pi:a1", "review this", to = Vector("bob/reviewer"), requestId = "call-7")
      _ = assertEquals((stored.seq, stored.replayed), (1, false))
      second <- limited.post(Alice, "pi:a1", "and this")
      _ = assertEquals(second.seq, 2)
      _ <- expectFault(limited.post(Alice, "pi:a1", "and that"), FaultCode.RateLimited)
    } yield () }
  }

  checkWith("a body is 1 to bodyBytes UTF-8 bytes without NUL", limits.copy(bodyBytes = 16)) { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- expectFault(world.post(Alice, "pi:a1", ""), FaultCode.Invalid)
    _ <- expectFault(world.post(Alice, "pi:a1", "nul\u0000inside"), FaultCode.Invalid)
    _ <- expectFault(world.post(Alice, "pi:a1", "x" * 17), FaultCode.TooLarge)
    // Four characters of four bytes each are 16 bytes; five are 20.
    _ <- expectFault(world.post(Alice, "pi:a1", "\ud83d\udcac" * 4 + "x"), FaultCode.TooLarge)
    widest <- world.post(Alice, "pi:a1", "\ud83d\udcac" * 4)
    ascii <- world.post(Alice, "pi:a1", "x" * 16)
    lines <- world.post(Alice, "pi:a1", "a\n\tb")
    _ = assertEquals((widest.seq, ascii.seq, lines.seq), (1, 2, 3))
    stored <- world.history(Alice)
    _ = assertEquals(bodies(stored), Vector("\ud83d\udcac" * 4, "x" * 16, "a\n\tb"))
  } yield () }

  checkWith("a direct message names at most `recipients` distinct handles", limits.copy(recipients = 2)) { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "one")
    _ <- world.attach(Bob, "pi:b2", "two")
    _ <- world.attach(Bob, "pi:b3", "three")
    _ <- expectFault(world.post(Alice, "pi:a1", "to three", to = Vector("bob/one", "bob/two", "bob/three")), FaultCode.Invalid)
    two <- world.post(Alice, "pi:a1", "to two, named twice", to = Vector("bob/one", "bob/two", "bob/one", "bob/two"))
    _ = assertEquals(two.recipients.map(_.handle), Vector("bob/one", "bob/two"))
  } yield () }

  checkWith("a room holds participantsPerRoom active participants; an attach beyond that is a conflict until one leaves", limits.copy(participantsPerRoom = 2)) { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- expectRefusal(world.attach(Carol, "pi:c1", "worker"), FaultCode.Conflict, FaultReason.RoomFull)
    _ <- world.attach(Bob, "pi:b1", "reviewer-2")
    elsewhere <- world.attach(Carol, "pi:c1", "worker", room = "other")
    _ = assertEquals(elsewhere.roster.size, 1)
    _ <- world.detachSession(Alice, "pi:a1")
    _ <- world.attach(Carol, "pi:c1", "worker")
    _ <- expectRefusal(world.attach(Alice, "pi:a1", "api"), FaultCode.Conflict, FaultReason.RoomFull)
    roster <- world.service.roster(Root, MainRoom)
    _ = assertEquals(roster.participants.map(v => v.participant.handle.text -> v.presence),
      Vector("bob/reviewer-2" -> Presence.Online, "carol/worker" -> Presence.Online, "alice/api" -> Presence.Left))
  } yield () }

  check("the limiter keeps nothing of a participant that left or whose windows have passed") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.attach(Carol, "pi:c1", "worker")
    _ <- world.post(Alice, "pi:a1", "from alice")
    _ <- world.post(Bob, "pi:b1", "from bob")
    _ = assertEquals(world.limiter.participants, 2)
    _ <- world.detachSession(Bob, "pi:b1")
    _ = assertEquals(world.limiter.participants, 1)
    _ <- world.time.advance(limits.duplicateWindow)
    _ <- world.post(Carol, "pi:c1", "from carol")
    _ <- world.service.sweep
    _ = assertEquals(world.limiter.participants, 1)
  } yield () }

  check("a detach that is rolled back drops nothing of the participant's count") { world =>
    val failing = new AtomicBoolean(false)
    World.create(new RollingBackStore(world.store, failing), limits.copy(postsPerMinute = 2)).flatMap { failed => for {
      _ <- failed.attach(Alice, "pi:a1", "api")
      _ <- failed.post(Alice, "pi:a1", "same words")
      _ = failing.set(true)
      lost <- failed.detachSession(Alice, "pi:a1").attempt
      _ = assert(lost.left.exists(_.isInstanceOf[IllegalStateException]), lost.toString)
      _ = failing.set(false)
      still <- failed.participant(Alice, "alice/api")
      _ = assertEquals((still.presence, failed.limiter.participants), (Presence.Online, 1))
      _ <- expectRefusal(failed.post(Alice, "pi:a1", "same words"), FaultCode.Conflict, FaultReason.DuplicateBody)
      _ <- failed.post(Alice, "pi:a1", "other words")
      _ <- expectFault(failed.post(Alice, "pi:a1", "third words"), FaultCode.RateLimited)
    } yield () }
  }

  check("a post whose commit succeeded and whose answer was lost stays counted, and its retry is the replay") { world =>
    val failing = new AtomicBoolean(false)
    World.create(new LostAnswerStore(world.store, failing), limits.copy(postsPerMinute = 2)).flatMap { lossy => for {
      _ <- lossy.attach(Alice, "pi:a1", "api")
      _ = failing.set(true)
      lost <- lossy.post(Alice, "pi:a1", "same words", requestId = "call-1").attempt
      _ = assert(lost.left.exists(_.isInstanceOf[IllegalStateException]), lost.toString)
      _ = failing.set(false)
      _ <- expectRefusal(lossy.post(Alice, "pi:a1", "same words", requestId = "call-2"), FaultCode.Conflict, FaultReason.DuplicateBody)
      retried <- lossy.post(Alice, "pi:a1", "same words", requestId = "call-1")
      _ = assertEquals((retried.seq, retried.replayed), (1, true))
      _ <- lossy.post(Alice, "pi:a1", "other words")
      _ <- expectFault(lossy.post(Alice, "pi:a1", "third words"), FaultCode.RateLimited)
      stored <- lossy.history(Alice)
      _ = assertEquals(bodies(stored), Vector("same words", "other words"))
    } yield () }
  }

  check("a post whose commit failed without storing it stays counted once: its retry is admitted on that count and stored") { world =>
    val failing = new AtomicBoolean(false)
    World.create(new RollingBackStore(world.store, failing), limits.copy(postsPerMinute = 2)).flatMap { failed => for {
      _ <- failed.attach(Alice, "pi:a1", "api")
      _ = failing.set(true)
      lost <- failed.post(Alice, "pi:a1", "same words", requestId = "call-1").attempt
      _ = assert(lost.left.exists(_.isInstanceOf[IllegalStateException]), lost.toString)
      _ = failing.set(false)
      // The outcome was unknown to the service: the body stays counted against another request.
      _ <- expectRefusal(failed.post(Alice, "pi:a1", "same words", requestId = "call-2"), FaultCode.Conflict, FaultReason.DuplicateBody)
      retried <- failed.post(Alice, "pi:a1", "same words", requestId = "call-1")
      _ = assertEquals((retried.seq, retried.replayed), (1, false))
      // One count for both attempts: one more post fits the minute, a third does not.
      _ <- failed.post(Alice, "pi:a1", "other words")
      _ <- expectFault(failed.post(Alice, "pi:a1", "third words"), FaultCode.RateLimited)
    } yield () }
  }

  check("a participant that does not fit the limiter is refused as rate-limited until another participant's windows have passed") { world =>
    World.create(world.store, world.store, limits, limiterCapacity = 2).flatMap { small => for {
      _ <- small.attach(Alice, "pi:a1", "api")
      _ <- small.attach(Bob, "pi:b1", "reviewer")
      _ <- small.attach(Carol, "pi:c1", "worker")
      _ <- small.post(Alice, "pi:a1", "one")
      _ <- small.time.advance(10.seconds)
      _ <- small.post(Bob, "pi:b1", "two")
      refused <- expectFault(small.post(Carol, "pi:c1", "three"), FaultCode.RateLimited)
      _ = assertEquals(refused.retryAfterSeconds, Some(50L))
      inside <- small.post(Bob, "pi:b1", "four")
      _ = assertEquals((inside.seq, small.limiter.participants), (3, 2))
      _ <- small.time.advance(50.seconds)
      admitted <- small.post(Carol, "pi:c1", "three")
      _ = assertEquals((admitted.seq, small.limiter.participants), (4, 2))
    } yield () }
  }

  check("a detach forgets the participant's count before the session can attach and post again: its next count is kept") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.post(Alice, "pi:a1", "before the detach")
    // Runs when the detach has committed and before the detach goes on: the session returns and posts.
    _ <- world.store.afterNextTransaction(world.attach(Alice, "pi:a1", "api") *> world.post(Alice, "pi:a1", "same words").void)
    _ <- world.detachSession(Alice, "pi:a1")
    _ = assertEquals(world.limiter.participants, 1)
    _ <- expectRefusal(world.post(Alice, "pi:a1", "same words"), FaultCode.Conflict, FaultReason.DuplicateBody)
    stored <- world.history(Alice)
    _ = assertEquals(bodies(stored), Vector("before the detach", "same words"))
  } yield () }
}
