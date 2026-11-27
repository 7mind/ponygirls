package blabber.application

import blabber.domain.*
import blabber.support.StoreUse
import blabber.support.Fixtures.*
import cats.effect.{Deferred, IO}
import cats.syntax.all.*
import scala.concurrent.duration.*

trait PullContract { self: ContractBase =>
  private def twoParticipants(world: blabber.support.World): IO[Unit] =
    world.attach(Alice, "pi:a1", "api") *> world.attach(Bob, "pi:b1", "reviewer").void
  /** The pull has read the store `reads` times, found nothing and is waiting for a signal. */
  private def waiting(world: blabber.support.World, endedBefore: Int, reads: Int): IO[Unit] =
    eventually(s"the pull waits after $reads reads")((world.store.used, world.signals.subscribers(MainRoom), world.time.sleepers).mapN((used, subscribers, timers) =>
      used == StoreUse(0, endedBefore + reads) && subscribers == 1 && timers.size == 1))

  check("pull acknowledges after, never backwards and never beyond the room head, and records when and how the session was seen") { world => for {
    _ <- twoParticipants(world)
    _ <- (1 to 4).toList.traverse_(n => world.post(Alice, "pi:a1", s"message $n"))
    _ <- world.time.advance(10.seconds)
    _ <- world.pull(Bob, "pi:b1", after = 3, activity = Activity.BlockedOnUser)
    first <- world.participant(Alice, "bob/reviewer")
    _ = assertEquals((first.participant.ackedSeq, first.participant.lastSeenAt, first.participant.activity), (3, Some(Start.plusSeconds(10)), Activity.BlockedOnUser))
    _ <- world.pull(Bob, "pi:b1", after = 1, activity = Activity.Idle)
    back <- world.participant(Alice, "bob/reviewer")
    _ = assertEquals((back.participant.ackedSeq, back.participant.activity), (3, Activity.Idle))
    ahead <- world.pull(Bob, "pi:b1", after = 1000)
    _ = assertEquals((ahead.messages, ahead.next), (Vector.empty, 4))
    bounded <- world.participant(Alice, "bob/reviewer")
    _ = assertEquals(bounded.participant.ackedSeq, 4)
  } yield () }

  check("pull returns the messages above after, oldest first; beyond the limit the newest ones and the number left out") { world => for {
    _ <- twoParticipants(world)
    _ <- (1 to 7).toList.traverse_(n => world.post(Alice, "pi:a1", s"message $n"))
    _ <- world.post(Bob, "pi:b1", "bob's own")
    all <- world.pull(Bob, "pi:b1", after = 0)
    _ = assertEquals((seqs(all.messages), all.omitted, all.next), (Vector(1, 2, 3, 4, 5, 6, 7), 0, 8))
    above <- world.pull(Bob, "pi:b1", after = 5)
    _ = assertEquals((seqs(above.messages), above.omitted, above.next), (Vector(6, 7), 0, 8))
    newest <- world.pull(Bob, "pi:b1", after = 2, limit = 3)
    _ = assertEquals((seqs(newest.messages), newest.omitted, newest.next), (Vector(5, 6, 7), 2, 8))
    exact <- world.pull(Bob, "pi:b1", after = 4, limit = 3)
    _ = assertEquals((seqs(exact.messages), exact.omitted), (Vector(5, 6, 7), 0))
    none <- world.pull(Bob, "pi:b1", after = 8)
    _ = assertEquals((none.messages, none.omitted, none.next), (Vector.empty, 0, 8))
  } yield () }

  check("next is the room head: it passes messages the caller may not see") { world => for {
    _ <- twoParticipants(world)
    _ <- world.attach(Carol, "pi:c1", "worker")
    _ <- world.post(Alice, "pi:a1", "for bob only", to = Vector("bob/reviewer"))
    _ <- world.post(Alice, "pi:a1", "for bob again", to = Vector("bob/reviewer"))
    carol <- world.pull(Carol, "pi:c1", after = 0)
    _ = assertEquals((carol.messages, carol.omitted, carol.next), (Vector.empty, 0, 2))
    alice <- world.pull(Alice, "pi:a1", after = 0)
    _ = assertEquals((alice.messages, alice.next), (Vector.empty, 2))
  } yield () }

  check("limit is 1 to pullMaxLimit, waitMs 0 to pullMaxWaitMs, after is not negative") { world => for {
    _ <- twoParticipants(world)
    _ <- List(world.pull(Bob, "pi:b1", 0, limit = 0), world.pull(Bob, "pi:b1", 0, limit = limits.pullMaxLimit + 1), world.pull(Bob, "pi:b1", 0, waitMs = -1),
      world.pull(Bob, "pi:b1", 0, waitMs = limits.pullMaxWait.toMillis.toInt + 1), world.pull(Bob, "pi:b1", after = -1)).traverse_(expectFault(_, FaultCode.Invalid))
    widest <- world.pull(Bob, "pi:b1", 0, limit = limits.pullMaxLimit)
    _ = assertEquals(widest.next, 0)
  } yield () }

  check("a pull that finds nothing waits until waitMs has passed on the injected clock, holding no transaction, and returns an empty list") { world =>
    val deadline = Start.plusMillis(limits.pullMaxWait.toMillis)
    for {
      _ <- twoParticipants(world)
      before <- world.store.used
      pull <- world.pull(Bob, "pi:b1", after = 0, waitMs = limits.pullMaxWait.toMillis.toInt).flatMap(result => world.time.now.map(result -> _)).start
      _ <- waiting(world, before.ended, reads = 1)
      sleepers <- world.time.sleepers
      _ = assertEquals(sleepers, Vector(deadline))
      _ <- world.time.advance(limits.pullMaxWait - 1.milli)
      // One millisecond short. The clock wakes a sleeper inside `advance`: the pull's one timer is still set, so the
      // pull, which ends by that timer or by a post, is still waiting; it is still subscribed and has not read again.
      short <- (world.store.used, world.signals.subscribers(MainRoom), world.time.sleepers).tupled
      _ = assertEquals(short, (StoreUse(0, before.ended + 1), 1, Vector(deadline)))
      _ <- world.time.advance(1.milli)
      (result, endedAt) <- pull.joinWithNever
      _ = assertEquals((result.messages, result.omitted, result.next, endedAt), (Vector.empty, 0, 0, deadline))
      // One read at the start and one at the deadline.
      after <- world.store.used
      _ = assertEquals(after, StoreUse(0, before.ended + 2))
      left <- (world.signals.rooms, world.time.sleepers).tupled
      _ = assertEquals(left, (0, Vector.empty))
    } yield ()
  }

  check("a pull without waitMs returns at once and registers nothing") { world => for {
    _ <- twoParticipants(world)
    result <- world.pull(Bob, "pi:b1", after = 0, waitMs = 0)
    _ = assertEquals((result.messages, result.next), (Vector.empty, 0))
    left <- (world.signals.rooms, world.time.sleepers).tupled
    _ = assertEquals(left, (0, Vector.empty))
  } yield () }

  check("a waiting pull returns as soon as a visible post commits, without the clock moving") { world => for {
    _ <- twoParticipants(world)
    before <- world.store.used
    pull <- world.pull(Bob, "pi:b1", after = 0, waitMs = 20000).start
    _ <- waiting(world, before.ended, reads = 1)
    posted <- world.post(Alice, "pi:a1", "wake up")
    result <- pull.joinWithNever
    _ = assertEquals((bodies(result.messages), result.omitted, result.next), (Vector("wake up"), 0, posted.seq))
    left <- (world.signals.rooms, world.time.sleepers).tupled
    _ = assertEquals(left, (0, Vector.empty))
  } yield () }

  check("attach and join without a topic, or with the current one, do not wake a waiting pull; a topic that differs does") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api", topic = Some("plans"))
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    before <- world.store.used
    pull <- world.pull(Bob, "pi:b1", after = 1, waitMs = 20000).start
    _ <- waiting(world, before.ended, reads = 1)
    _ <- world.attach(Carol, "pi:c1", "worker")
    _ <- world.attach(Alice, "pi:a1", "api", topic = Some("plans"))
    _ <- world.join(CarolPerson)
    _ <- world.join(AlicePerson, topic = Some("plans"))
    // Four transactions, and the pull has not read again.
    _ <- waiting(world, before.ended + 4, reads = 1)
    _ <- world.join(BobPerson, topic = Some("release"))
    result <- pull.joinWithNever
    _ = assertEquals(result.messages.map(m => (m.seq, m.event, m.body)), Vector((2, Some(SystemEvent.Topic), "release")))
  } yield () }

  check("a pull that already has messages does not wait") { world => for {
    _ <- twoParticipants(world)
    _ <- world.post(Alice, "pi:a1", "already here")
    result <- world.pull(Bob, "pi:b1", after = 0, waitMs = 20000)
    _ = assertEquals(bodies(result.messages), Vector("already here"))
    left <- (world.signals.rooms, world.time.sleepers).tupled
    _ = assertEquals(left, (0, Vector.empty))
  } yield () }

  check("a post that commits after the pull's read and before its wait begins is not missed") { world => for {
    _ <- twoParticipants(world)
    // Runs when the pull's read has ended with nothing, before the pull goes on to wait.
    _ <- world.store.afterNextTransaction(world.post(Alice, "pi:a1", "in the gap").void)
    result <- world.pull(Bob, "pi:b1", after = 0, waitMs = 20000)
    _ = assertEquals((bodies(result.messages), result.next), (Vector("in the gap"), 1))
    now <- world.time.now
    _ = assertEquals(now, Start)
  } yield () }

  check("a post only others can see wakes the pull, which waits for the rest of its time and returns nothing with the advanced next") { world =>
    val deadline = Start.plusSeconds(20)
    for {
      _ <- twoParticipants(world)
      _ <- world.attach(Carol, "pi:c1", "worker")
      before <- world.store.used
      pull <- world.pull(Carol, "pi:c1", after = 0, waitMs = 20000).flatMap(result => world.time.now.map(result -> _)).start
      _ <- waiting(world, before.ended, reads = 1)
      _ <- world.time.advance(12.seconds)
      _ <- world.post(Alice, "pi:a1", "for bob only", to = Vector("bob/reviewer"))
      // The post is one more transaction; then the pull reads again and waits again, by the timer it started with.
      _ <- waiting(world, before.ended + 1, reads = 2)
      sleepers <- world.time.sleepers
      _ = assertEquals(sleepers, Vector(deadline))
      _ <- world.time.advance(8.seconds - 1.milli)
      short <- (world.store.used, world.signals.subscribers(MainRoom), world.time.sleepers).tupled
      _ = assertEquals(short, (StoreUse(0, before.ended + 3), 1, Vector(deadline)))
      _ <- world.time.advance(1.milli)
      (result, endedAt) <- pull.joinWithNever
      _ = assertEquals((result.messages, result.omitted, result.next, endedAt), (Vector.empty, 0, 1, deadline))
    } yield ()
  }

  check("a post that committed before the deadline is returned at the deadline, even when its announcement comes late") { world => for {
    _ <- twoParticipants(world)
    before <- world.store.used
    pull <- world.pull(Bob, "pi:b1", after = 0, waitMs = 20000).start
    _ <- waiting(world, before.ended, reads = 1)
    returned <- Deferred[IO, Pulled]
    // Runs when the post has committed and before it is announced: the pull's time passes and the pull returns.
    _ <- world.store.afterNextTransaction(world.time.advance(20.seconds) *> pull.joinWithNever.flatMap(returned.complete).void)
    posted <- world.post(Alice, "pi:a1", "committed in time")
    result <- returned.get
    _ = assertEquals((bodies(result.messages), result.next), (Vector("committed in time"), posted.seq))
  } yield () }

  check("a post whose caller is cancelled after the commit is still announced to the waiting pulls") { world => for {
    _ <- twoParticipants(world)
    before <- world.store.used
    pull <- world.pull(Bob, "pi:b1", after = 0, waitMs = 20000).start
    _ <- waiting(world, before.ended, reads = 1)
    committed <- Deferred[IO, Unit]
    release <- Deferred[IO, Unit]
    // Holds the post between its commit and its announcement until the test has cancelled it.
    _ <- world.store.afterNextTransaction(committed.complete(()) *> release.get)
    post <- world.post(Alice, "pi:a1", "announced anyway").start
    _ <- committed.get
    cancelling <- post.cancel.start
    _ <- release.complete(())
    _ <- cancelling.joinWithNever
    result <- pull.joinWithNever
    now <- world.time.now
    _ = assertEquals((bodies(result.messages), result.next, now), (Vector("announced anyway"), 1, Start))
  } yield () }

  check("a cancelled pull leaves no subscriber, no timer and no open transaction behind") { world => for {
    _ <- twoParticipants(world)
    before <- world.store.used
    pull <- world.pull(Bob, "pi:b1", after = 0, waitMs = 20000).start
    _ <- waiting(world, before.ended, reads = 1)
    second <- world.pull(Bob, "pi:b1", after = 0, waitMs = 20000).start
    _ <- eventually("two pulls wait")((world.signals.subscribers(MainRoom), world.time.sleepers).mapN((subscribers, timers) => subscribers == 2 && timers.size == 2))
    _ <- pull.cancel
    one <- (world.signals.subscribers(MainRoom), world.time.sleepers.map(_.size)).tupled
    _ = assertEquals(one, (1, 1))
    _ <- second.cancel
    left <- (world.signals.rooms, world.time.sleepers, world.store.used.map(_.open)).tupled
    _ = assertEquals(left, (0, Vector.empty, 0))
    // Nobody waits: a post has nothing to wake and the next pull still finds it.
    _ <- world.post(Alice, "pi:a1", "later")
    later <- world.pull(Bob, "pi:b1", after = 0)
    _ = assertEquals(bodies(later.messages), Vector("later"))
  } yield () }

  check("a detach wakes the waiting pull of the detached participant, which is refused") { world => for {
    _ <- twoParticipants(world)
    before <- world.store.used
    pull <- world.pull(Bob, "pi:b1", after = 0, waitMs = 20000).start
    _ <- waiting(world, before.ended, reads = 1)
    _ <- world.detachHandle(Root, "bob/reviewer")
    outcome <- pull.joinWithNever.attempt
    _ = assertEquals(outcome.left.toOption.collect { case fault: Fault => fault.code }, Some(FaultCode.Forbidden))
    left <- (world.signals.rooms, world.time.sleepers).tupled
    _ = assertEquals(left, (0, Vector.empty))
  } yield () }

  check("after a restart a client catches up from the store by its cursor") { world => for {
    _ <- twoParticipants(world)
    _ <- world.post(Alice, "pi:a1", "one")
    first <- world.pull(Bob, "pi:b1", after = 0)
    _ <- world.post(Alice, "pi:a1", "two")
    _ <- world.post(Alice, "pi:a1", "three")
    next <- restarted(world)
    caught <- next.pull(Bob, "pi:b1", after = first.next)
    _ = assertEquals((bodies(caught.messages), caught.next), (Vector("two", "three"), 3))
    attached <- next.attach(Bob, "pi:b1", "reviewer")
    _ = assertEquals(attached.cursor, 1)
  } yield () }
}
