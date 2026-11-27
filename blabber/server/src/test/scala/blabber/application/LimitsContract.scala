package blabber.application

import blabber.domain.*
import blabber.storage.{ChatStore, ChatTransaction}
import blabber.support.{ForwardingTransaction, World}
import blabber.support.Fixtures.*
import cats.effect.IO
import cats.syntax.all.*
import java.util.concurrent.atomic.AtomicBoolean
import scala.concurrent.duration.*

/** Fails the storing of a message while `failing` is set, after every check of the service has passed. */
private final class RefusingStore(underlying: ChatStore, failing: AtomicBoolean) extends ChatStore {
  def transaction[A](work: ChatTransaction => A): IO[A] = underlying.transaction(transaction => work(new ForwardingTransaction(transaction) {
    override def appendMessage(message: Message, requestId: Option[String]): Unit =
      if (failing.get) throw new IllegalStateException("synthetic storage failure") else super.appendMessage(message, requestId)
  }))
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
    _ <- expectFault(world.post(Alice, "pi:a1", "same words"), FaultCode.Conflict)
    _ <- expectFault(world.post(Alice, "pi:a1", "same words", to = Vector("bob/reviewer")), FaultCode.Conflict)
    fromBob <- world.post(Bob, "pi:b1", "same words")
    different <- world.post(Alice, "pi:a1", "same words.")
    _ = assertEquals((fromBob.seq, different.seq), (2, 3))
    _ <- world.time.advance(limits.duplicateWindow - 1.milli)
    _ <- expectFault(world.post(Alice, "pi:a1", "same words"), FaultCode.Conflict)
    _ <- world.time.advance(1.milli)
    again <- world.post(Alice, "pi:a1", "same words")
    _ = assertEquals(again.seq, 4)
  } yield () }

  check("a post that is refused or not stored is not counted: the corrected or repeated post is no duplicate") { world =>
    val failing = new AtomicBoolean(false)
    World.create(new RefusingStore(world.store, failing), limits.copy(postsPerMinute = 2)).flatMap { limited => for {
      _ <- limited.attach(Alice, "pi:a1", "api")
      _ <- limited.attach(Bob, "pi:b1", "reviewer")
      _ <- expectFault(limited.post(Alice, "pi:a1", "review this", to = Vector("bob/reviewr")), FaultCode.Invalid)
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
    _ <- expectFault(world.attach(Carol, "pi:c1", "worker"), FaultCode.Conflict)
    _ <- world.attach(Bob, "pi:b1", "reviewer-2")
    elsewhere <- world.attach(Carol, "pi:c1", "worker", room = "other")
    _ = assertEquals(elsewhere.roster.size, 1)
    _ <- world.detachSession(Alice, "pi:a1")
    _ <- world.attach(Carol, "pi:c1", "worker")
    _ <- expectFault(world.attach(Alice, "pi:a1", "api"), FaultCode.Conflict)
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
    _ = assertEquals(world.limiter.participants, 1)
  } yield () }
}
