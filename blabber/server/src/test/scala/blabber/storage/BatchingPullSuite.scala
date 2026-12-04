package blabber.storage

import blabber.domain.*
import blabber.support.*
import blabber.support.Fixtures.*
import cats.effect.{Deferred, IO, Ref}
import cats.syntax.all.*
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.auth.IndexingPolicy
import ponygirls.storage.StorageFailureClass
import scala.concurrent.duration.*

/** What [[ChatStore.pull]] lets a store do that neither the in-memory store nor PostgreSQL does, and what holds then:
  * the answer read in one state and the acknowledgement written in a later one, with those of other pulls
  * ([[PullRule.atSnapshot]], run by [[BatchingPullStore]]). Its steps are held back so that a case decides what takes
  * effect between a pull's answer and its acknowledgement: nothing here depends on how long anything takes.
  *
  * The cases run on the test store in each of its two modes: [[BatchingPullSuite]], where the rule compares what the
  * unit that writes reads with the answer's state ([[PullRule.Since.Unknown]]), and [[BatchingPullByMarkSuite]], where
  * the store says from a mark of its own whether anything but acknowledgements wrote the pull's participant
  * (`marked`). A case that holds in both is registered by `check`. The two forms differ where only a message was
  * stored between a pull's answer and its step: compared, the pull is decided again; by the mark, its answer stands.
  * There each form has its own case, registered for it alone by `comparing` or by `byMark`. */
abstract class BatchingPullCases(leg: HeldLeg) extends PullFixture {
  /** Whether the suite's store goes by a mark of its own. */
  private val marked = leg.marked
  private def check(name: String)(body: HeldStore[ChatStore] => IO[Unit]): Unit = test(name) { run(leg.store.use(body)) }
  /** A case of the form that compares alone. */
  private def comparing(name: String)(body: HeldStore[ChatStore] => IO[Unit]): Unit = if (!marked) check(name)(body)
  /** A case of the form that goes by the store's mark alone. */
  private def byMark(name: String)(body: HeldStore[ChatStore] => IO[Unit]): Unit = if (marked) check(name)(body)
  private def waits(store: HeldStore[?], pulls: Int): IO[Unit] = eventually(s"$pulls pulls have read their answers and wait for a step")(store.waiting.map(_ == pulls))

  check("pulls that wait are written in one step, and none answers before that step has ended: until then no unit of work reads their acknowledgements, and then every one does") { store =>
    World.create(store, limits).flatMap { world =>
      def acknowledged: IO[Vector[(String, Int, Option[java.time.Instant], Activity)]] =
        world.service.roster(Root, MainRoom).map(_.participants.map(v => (v.participant.handle.text, v.participant.ackedSeq, v.participant.lastSeenAt, v.participant.activity)))
      for {
        _ <- world.attach(Alice, "pi:a1", "api")
        _ <- world.attach(Bob, "pi:b1", "reviewer")
        _ <- world.attach(Carol, "pi:c1", "worker")
        _ <- world.post(Alice, "pi:a1", "one")
        _ <- world.time.advance(10.seconds)
        before <- (acknowledged, store.steps).tupled
        _ <- store.hold
        answered <- Ref.of[IO, Int](0)
        pulls <- List(world.pull(Bob, "pi:b1", after = 1, activity = Activity.Busy), world.pull(Carol, "pi:c1", after = 1, activity = Activity.Idle), world.pull(Bob, "pi:b1", after = 0))
          .traverse(pull => (pull <* answered.update(_ + 1)).start)
        _ <- waits(store, 3)
        held <- (answered.get, acknowledged, store.steps).tupled
        _ = assertEquals(held, (0, before._1, before._2))
        _ <- store.release
        answers <- pulls.traverse(_.joinWithNever)
        after <- (acknowledged, store.steps).tupled
        seen = Some(Start.plusSeconds(10))
        _ = assertEquals(answers.map(pulled => (pulled.messages.map(_.seq), pulled.next)), List((Vector.empty, 1), (Vector.empty, 1), (Vector(1), 1)))
        // Both of Bob's pulls are recorded: the larger cursor stands, whichever of the two the step wrote last.
        _ = assertEquals(after._1.map(row => (row._1, row._2, row._3)), Vector(("alice/api", 0, Some(Start)), ("bob/reviewer", 1, seen), ("carol/worker", 1, seen)))
        _ = assertEquals(after._2, before._2 :+ 3)
      } yield ()
    }
  }

  comparing("through the service, a post between a waiting pull's empty answer and its step is returned by the same request, without the clock moving") { store =>
    World.create(store, limits).flatMap { world => for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- store.hold
      pulling <- world.pull(Bob, "pi:b1", after = 0, waitMs = 20000).start
      _ <- waits(store, 1)
      posted <- world.post(Alice, "pi:a1", "in the gap")
      _ <- store.release
      pulled <- pulling.joinWithNever
      left <- (world.time.now, world.signals.rooms, world.time.sleepers).tupled
      _ = assertEquals((pulled.messages.map(_.body), pulled.next, left), (Vector("in the gap"), posted.seq, (Start, 0, Vector.empty)))
    } yield () }
  }

  byMark("through the service, a post between a waiting pull's empty answer and its step leaves that answer standing: the request returns the post by the read that its commit wakes, in a second step, without the clock moving") { store =>
    World.create(store, limits).flatMap { world => for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      before <- store.steps
      _ <- store.hold
      pulling <- world.pull(Bob, "pi:b1", after = 0, waitMs = 20000).start
      _ <- waits(store, 1)
      posted <- world.post(Alice, "pi:a1", "in the gap")
      _ <- store.release
      pulled <- pulling.joinWithNever
      left <- (world.time.now, world.signals.rooms, world.time.sleepers, store.steps).tupled
      // Two steps of one acknowledgement each: that of the read that stood empty, and that of the read after the wake.
      _ = assertEquals((pulled.messages.map(_.body), pulled.next, left), (Vector("in the gap"), posted.seq, (Start, 0, Vector.empty, before :+ 1 :+ 1)))
    } yield () }
  }

  check("through the service, a detach or an archive between a pull's answer and its step ends the pull forbidden, and nothing of it is recorded") { store =>
    World.create(store, limits).flatMap { world =>
      def recorded(room: String) = world.participant(Root, "bob/reviewer", room).map(v => (v.participant.ackedSeq, v.participant.lastSeenAt, v.participant.activity))
      /** A pull of Bob in `room`, `ends` run between its answer and its step: its refusal, what was recorded of Bob
        * before and after, and his presence after. */
      def gap(room: String, ends: IO[Unit]) = for {
        _ <- world.attach(Alice, "pi:a1", "api", room = room)
        _ <- world.attach(Bob, "pi:b1", "reviewer", room = room)
        _ <- world.post(Alice, "pi:a1", "one", room = room)
        before <- recorded(room)
        _ <- world.time.advance(10.seconds)
        _ <- store.hold
        pulling <- world.pull(Bob, "pi:b1", after = 1, activity = Activity.Busy, room = room).attempt.start
        _ <- waits(store, 1)
        _ <- ends
        _ <- store.release
        outcome <- pulling.joinWithNever
        after <- recorded(room)
        presence <- world.participant(Root, "bob/reviewer", room).map(_.presence)
      } yield (outcome.left.toOption.collect { case fault: Fault => fault.code }, after == before, presence)
      for {
        detached <- gap("r-detach", world.detachSession(Bob, "pi:b1", room = "r-detach"))
        archived <- gap("r-archive", world.archive(Root, true, room = "r-archive").void)
        _ = assertEquals((detached, archived), ((Some(FaultCode.Forbidden), true, Presence.Left), (Some(FaultCode.Forbidden), true, Presence.Left)))
      } yield ()
    }
  }

  comparing("through the service, a credential that ends between a pull's answer and its step: a pull that nothing else touched answers what it read while its caller stood, and is recorded; one that is decided again is judged again, refused, and records nothing") { store =>
    val ended = new java.util.concurrent.atomic.AtomicBoolean(false)
    val caller = Bob.copy(check = (admitted, _) => if (ended.get) throw Fault.unauthorized else admitted)
    World.create(store, limits).flatMap { world =>
      def recorded = world.participant(Root, "bob/reviewer").map(v => (v.participant.ackedSeq, v.participant.lastSeenAt))
      for {
        _ <- world.attach(Alice, "pi:a1", "api")
        _ <- world.attach(Bob, "pi:b1", "reviewer")
        _ <- world.post(Alice, "pi:a1", "one")
        _ <- world.time.advance(10.seconds)
        _ <- store.hold
        first <- world.pull(caller, "pi:b1", after = 1).attempt.start
        _ <- waits(store, 1)
        _ = ended.set(true)
        _ <- store.release
        stood <- first.joinWithNever
        kept <- recorded
        _ = assertEquals((stood.map(pulled => (pulled.messages, pulled.next)), kept), (Right((Vector.empty, 1)), (1, Some(Start.plusSeconds(10)))))
        // Again, and this time a message is stored in the gap too: the pull is decided again where it is written.
        _ = ended.set(false)
        _ <- world.time.advance(10.seconds)
        _ <- store.hold
        second <- world.pull(caller, "pi:b1", after = 2).attempt.start
        _ <- waits(store, 1)
        _ = ended.set(true)
        _ <- world.post(Alice, "pi:a1", "two")
        _ <- store.release
        refused <- second.joinWithNever
        after <- recorded
        _ = assertEquals((refused.left.toOption.collect { case fault: Fault => fault.code }, after), (Some(FaultCode.Unauthorized), kept))
      } yield ()
    }
  }

  byMark("through the service, a credential that ends between a pull's answer and its step: a pull beside which only a message was stored answers what it read while its caller stood, and is recorded as that state decided it; one that an attach of its session makes the store decide again is judged again, refused, and records nothing") { store =>
    val ended = new java.util.concurrent.atomic.AtomicBoolean(false)
    val caller = Bob.copy(check = (admitted, _) => if (ended.get) throw Fault.unauthorized else admitted)
    World.create(store, limits).flatMap { world =>
      def recorded = world.participant(Root, "bob/reviewer").map(v => (v.participant.ackedSeq, v.participant.lastSeenAt))
      for {
        _ <- world.attach(Alice, "pi:a1", "api")
        _ <- world.attach(Bob, "pi:b1", "reviewer")
        _ <- world.post(Alice, "pi:a1", "one")
        _ <- world.time.advance(10.seconds)
        _ <- store.hold
        first <- world.pull(caller, "pi:b1", after = 2).attempt.start
        _ <- waits(store, 1)
        _ = ended.set(true)
        _ <- world.post(Alice, "pi:a1", "two")
        _ <- store.release
        stood <- first.joinWithNever
        kept <- recorded
        // Its cursor was beyond the head its answer had: what is recorded is that head, not the message stored since.
        _ = assertEquals((stood.map(pulled => (pulled.messages, pulled.next)), kept), (Right((Vector.empty, 1)), (1, Some(Start.plusSeconds(10)))))
        // Again, and this time the session attaches again in the gap, by a credential that stands: the store's mark
        // tells it, and the pull is decided again where it is written.
        _ = ended.set(false)
        _ <- world.time.advance(10.seconds)
        _ <- store.hold
        second <- world.pull(caller, "pi:b1", after = 2).attempt.start
        _ <- waits(store, 1)
        _ = ended.set(true)
        _ <- world.time.advance(10.seconds)
        _ <- world.attach(Bob, "pi:b1", "reviewer")
        attached <- recorded
        _ <- store.release
        refused <- second.joinWithNever
        after <- recorded
        // The attach is the last sight: a pull that had been recorded would have left its own, of ten seconds before.
        _ = assertEquals((refused.left.toOption.collect { case fault: Fault => fault.code }, attached, after), (Some(FaultCode.Unauthorized), (1, Some(Start.plusSeconds(30))), attached))
      } yield ()
    }
  }

  comparing("a message stored between a pull's answer and its step: the pull is decided again where its acknowledgement is written, and answers and acknowledges the room as it is then") { store => for {
    alice <- agent(store, "alice", "pi:a1", "api")
    bob <- agent(store, "bob", "pi:b1", "reviewer")
    carol <- agent(store, "carol", "pi:c1", "worker")
    _ <- post(store, alice, "one")
    _ <- store.hold
    // Bob acknowledges everything there is; Carol reads from the start.
    ahead <- pull(store, bob, after = 100).start
    reading <- pull(store, carol, after = 0).start
    _ <- waits(store, 2)
    _ <- post(store, alice, "two")
    _ <- store.release
    answers <- (ahead.joinWithNever, reading.joinWithNever).tupled
    _ = assertEquals((answers._1.map(p => (p.head, p.messages.map(_.seq))), answers._2.map(p => (p.head, p.messages.map(_.seq)))), (Some((2, Vector.empty)), Some((2, Vector(1, 2)))))
    kept <- (recorded(store, bob.id), recorded(store, carol.id)).tupled
    _ = assertEquals((kept._1._1, kept._2._1), (2, 0))
  } yield () }

  byMark("a message stored between a pull's answer and its step, where the store vouches that only acknowledgements wrote the participant: the answer stands, the message is neither returned nor passed, the acknowledgement is the one decided with the answer, and the caller is judged once") { store =>
    val later = Start.plusSeconds(30)
    for {
      alice <- agent(store, "alice", "pi:a1", "api")
      bob <- agent(store, "bob", "pi:b1", "reviewer")
      carol <- agent(store, "carol", "pi:c1", "worker")
      _ <- post(store, alice, "one")
      judged <- IO((new AtomicInteger(0), new AtomicInteger(0)))
      before <- store.steps
      _ <- store.hold
      // Bob's cursor is the head; Carol reads from the start.
      level <- store.pull(asked(bob, after = 1, at = later, activity = Some(Activity.Busy)), _ => { judged._1.incrementAndGet(); () }).start
      reading <- store.pull(asked(carol, after = 0, at = later), _ => { judged._2.incrementAndGet(); () }).start
      _ <- waits(store, 2)
      _ <- post(store, alice, "two")
      _ <- store.release
      answers <- (level.joinWithNever, reading.joinWithNever).tupled
      _ = assertEquals((answers._1.map(p => (p.head, p.messages.map(_.seq))), answers._2.map(p => (p.head, p.messages.map(_.seq))), judged._1.get, judged._2.get),
        (Some((1, Vector.empty)), Some((1, Vector(1))), 1, 1))
      kept <- (recorded(store, bob.id), recorded(store, carol.id), store.steps).tupled
      _ = assertEquals(kept, ((1, Some(later), Activity.Busy, true), (0, Some(later), Activity.Unknown, true), before :+ 2))
      // Not passed: pulled on from the head of its answer, each session meets the message.
      next <- (pull(store, bob, after = 1), pull(store, carol, after = 1)).tupled
      _ = assertEquals((next._1.map(_.messages.map(_.seq)), next._2.map(_.messages.map(_.seq))), (Some(Vector(2)), Some(Vector(2))))
    } yield ()
  }

  check("through the service, a pull whose cursor is beyond the head, and a message stored between its answer and its step: what the roster then shows of the session as acknowledged, and the cursor that an attach of it is given, are the answer's next; pulled on from there the session meets the message, unless that answer's head had passed it") { store =>
    World.create(store, limits).flatMap { world => for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- world.post(Alice, "pi:a1", "one")
      _ <- store.hold
      pulling <- world.pull(Bob, "pi:b1", after = 5).start
      _ <- waits(store, 1)
      _ <- world.post(Alice, "pi:a1", "two")
      _ <- store.release
      pulled <- pulling.joinWithNever
      shown <- world.participant(Root, "bob/reviewer").map(_.participant.ackedSeq)
      back <- world.attach(Bob, "pi:b1", "reviewer")
      on <- world.pull(Bob, "pi:b1", after = back.cursor)
      // By the store's mark the answer stands with the head it read, 1, which does not pass the message stored since.
      // Compared, the pull is decided again where it is written: its answer has the head 2, which passes the message.
      next = if (marked) 1 else 2
      _ = assertEquals((pulled.messages, pulled.next, shown, back.cursor, on.messages.map(_.seq), on.next), (Vector.empty, next, next, next, (next + 1 to 2).toVector, 2))
    } yield () }
  }

  check("a session that attaches again as it is changes nothing of its participant: after a message stored before that attach, the pull's head is no older than the attach's") { store => for {
    alice <- agent(store, "alice", "pi:a1", "api")
    bob <- agent(store, "bob", "pi:b1", "reviewer")
    _ <- post(store, alice, "one")
    _ <- store.hold
    pulling <- pull(store, bob, after = 100).start
    _ <- waits(store, 1)
    _ <- post(store, alice, "two")
    // The same name, description and acceptance at the instant of its first attach: no value of the participant moves.
    attached <- store.transaction { t =>
      val room = t.lockRoom(MainRoom).getOrElse(fail("the room is absent"))
      t.lockParticipants(Vector(bob.id))
      (t.reattach(bob.id, bob.nick, agentOf("pi:b1"), bob.about, bob.accept, None, Start), room.lastSeq)
    }
    _ <- store.release
    answer <- pulling.joinWithNever
    kept <- recorded(store, bob.id)
    // The attach was given no acknowledgement of the pull, so the pull is after it: its head is the attach's or later.
    _ = assertEquals((attached._1.copy(lastSeenAt = bob.lastSeenAt), attached._1.ackedSeq, attached._2, answer.map(_.head), kept._1), (bob, 0, 2, Some(2), 2))
  } yield () }

  check("a session that attaches again as it is between a pull's answer and its step moves no value of its participant and is given no acknowledgement of the pull: with a message stored before the attach the pull is decided again after it, its caller judged twice; with none the store's mark still tells the attach, and the comparison cannot: there the pull stands as it was decided, its caller judged once") { store => for {
    alice <- agent(store, "alice", "pi:a1", "api")
    bob <- agent(store, "bob", "pi:b1", "reviewer")
    _ <- post(store, alice, "one")
    /** A pull of Bob from `after`; between its answer and its step `stored` and then the attach of the session as it
      * is: whether the attach left the participant as it found it, the acknowledged sequence it was given, the pull's
      * answer, what is acknowledged afterwards, and how often the pull's caller was judged. */
    gap = (after: Int, stored: IO[Unit]) => for {
      judged <- IO(new AtomicInteger(0))
      _ <- store.hold
      pulling <- store.pull(asked(bob, after), _ => { judged.incrementAndGet(); () }).start
      _ <- waits(store, 1)
      _ <- stored
      before <- store.read(_.participants(MainRoom).find(_.id == bob.id))
      // The same name, description and acceptance at the instant of its first attach, which is also its last sight.
      attached <- store.transaction { t =>
        t.lockRoom(MainRoom)
        t.lockParticipants(Vector(bob.id))
        t.reattach(bob.id, bob.nick, agentOf("pi:b1"), bob.about, bob.accept, None, Start)
      }
      _ <- store.release
      answer <- pulling.joinWithNever
      kept <- recorded(store, bob.id)
    } yield (before.contains(attached), attached.ackedSeq, answer.map(p => (p.head, p.messages.map(_.seq))), kept._1, judged.get)
    alone <- gap(1, IO.unit)
    // Decided again or not, the answer is the same: the attach changed nothing that a pull reads. The judgements tell.
    _ = assertEquals(alone, (true, 0, Some((1, Vector.empty)), 1, if (marked) 2 else 1))
    after <- gap(2, post(store, alice, "two").void)
    _ = assertEquals(after, (true, 1, Some((2, Vector.empty)), 2, 2))
  } yield () }

  check("through the service, a detach of the session or the absence sweep, with the end of the pull's credential, between a pull's answer and its step: the pull is decided again after the unit that ended its participant, and its caller, judged again, is refused as unauthorized and not told that the participant has left") { store =>
    val ended = new java.util.concurrent.atomic.AtomicBoolean(false)
    val caller = Bob.copy(check = (admitted, _) => if (ended.get) throw Fault.unauthorized else admitted)
    World.create(store, limits).flatMap { world =>
      /** A pull of Bob in `room` by the credential that ends; between its answer and its step the credential ends and
        * `ends` takes effect: what the pull raised, and Bob's presence afterwards. */
      def gap(room: String, ends: IO[Unit]) = for {
        _ <- IO(ended.set(false))
        _ <- world.attach(Alice, "pi:a1", "api", room = room)
        _ <- world.attach(Bob, "pi:b1", "reviewer", room = room)
        _ <- store.hold
        pulling <- world.pull(caller, "pi:b1", after = 0, room = room).attempt.start
        _ <- waits(store, 1)
        _ = ended.set(true)
        _ <- ends
        _ <- store.release
        outcome <- pulling.joinWithNever
        presence <- world.participant(Root, "bob/reviewer", room).map(_.presence)
      } yield (outcome.left.toOption.collect { case fault: Fault => fault.code }, presence)
      for {
        detached <- gap("r-detach", world.detachSession(Bob, "pi:b1", room = "r-detach"))
        // A sweep at a time beyond the room's retention marks the sessions of the room as left for absence.
        swept <- gap("r-absent", world.time.advance((RetentionDays + 1).days) *> world.service.sweep.void)
        // A pull that only found its participant ended would be refused as forbidden, which tells of the room.
        _ = assertEquals((detached, swept), ((Some(FaultCode.Unauthorized), Presence.Left), (Some(FaultCode.Unauthorized), Presence.Left)))
      } yield ()
    }
  }

  check("a participant that another unit of work ends between the answer and the step is acknowledged nothing, and its pull answers nothing") { store =>
    val later = Start.plusSeconds(60)
    for {
      alice <- agent(store, "alice", "pi:a1", "api")
      bob <- agent(store, "bob", "pi:b1", "reviewer")
      _ <- post(store, alice, "one")
      before <- recorded(store, bob.id)
      _ <- store.hold
      pulling <- pull(store, bob, after = 1, at = later, activity = Some(Activity.Busy)).start
      _ <- waits(store, 1)
      _ <- store.transaction(_.leave(bob.id, later))
      _ <- store.release
      answer <- pulling.joinWithNever
      after <- recorded(store, bob.id)
      _ = assertEquals((answer, after), (None, before.copy(_4 = false)))
    } yield ()
  }

  check("an attach of the session between a pull's answer and its step is given a cursor without the pull's acknowledgement, and the pull is decided again after it, its caller judged again: it answers by what its participant accepts now") { store =>
    val (pulled, returned) = (Start.plusSeconds(5), Start.plusSeconds(60))
    for {
      alice <- agent(store, "alice", "pi:a1", "api")
      bob <- agent(store, "bob", "pi:b1", "reviewer")
      _ <- post(store, alice, "one")
      _ <- post(store, alice, "two")
      judged <- IO(new AtomicInteger(0))
      _ <- store.hold
      pulling <- store.pull(asked(bob, after = 1, at = pulled, activity = Some(Activity.Busy)), _ => { judged.incrementAndGet(); () }).start
      _ <- waits(store, 1)
      // The session returns under another name and accepts its own account alone from now on.
      attached <- store.transaction { t =>
        t.lockRoom(MainRoom)
        t.lockParticipants(Vector(bob.id))
        t.reattach(bob.id, "renamed", agentOf("pi:b1"), "other words", Accept.Own, None, returned)
      }
      _ <- store.release
      answer <- pulling.joinWithNever
      // As where the two are ordered by a lock: the attach read no acknowledgement of the pull, so the pull is after
      // it and delivers nothing of another account.
      _ = assertEquals((attached.ackedSeq, answer.map(p => (p.head, p.messages)), judged.get), (0, Some((2, Vector.empty)), 2))
      kept <- store.read(_.participants(MainRoom).find(_.id == bob.id).map(p => (p.nick, p.about, p.accept, p.activeSince, p.ackedSeq, p.lastSeenAt, p.activity)))
      _ = assertEquals(kept, Some(("renamed", "other words", Accept.Own, returned, 1, Some(pulled), Activity.Busy)))
    } yield ()
  }

  check("pulls of one participant that one step takes are written in the order in which they came: the largest sequence, and the sight and the activity of the last") { store => for {
    alice <- agent(store, "alice", "pi:a1", "api")
    bob <- agent(store, "bob", "pi:b1", "reviewer")
    _ <- (1 to 3).toList.traverse_(n => post(store, alice, s"message $n"))
    before <- store.steps
    _ <- store.hold
    first <- pull(store, bob, after = 1, at = Start.plusSeconds(30), activity = Some(Activity.Busy)).start
    _ <- waits(store, 1)
    second <- pull(store, bob, after = 3, at = Start.plusSeconds(20)).start
    _ <- waits(store, 2)
    third <- pull(store, bob, after = 2, at = Start.plusSeconds(10), activity = Some(Activity.Idle)).start
    _ <- waits(store, 3)
    fourth <- pull(store, bob, after = 0, at = Start.plusSeconds(5)).start
    _ <- waits(store, 4)
    _ <- store.release
    answers <- List(first, second, third, fourth).traverse(_.joinWithNever)
    _ = assertEquals(answers.map(_.map(_.messages.map(_.seq))), List(Some(Vector(2, 3)), Some(Vector.empty), Some(Vector(3)), Some(Vector(1, 2, 3))))
    kept <- (recorded(store, bob.id), store.steps).tupled
    _ = assertEquals(kept, ((3, Some(Start.plusSeconds(5)), Activity.Idle, true), before :+ 4))
  } yield () }

  check("a pull that is cancelled while it waits for its step: the cancellation ends no earlier than the step, no unit of work reads the acknowledgement before, and then it is recorded whole") { store =>
    val later = Start.plusSeconds(60)
    for {
      alice <- agent(store, "alice", "pi:a1", "api")
      bob <- agent(store, "bob", "pi:b1", "reviewer")
      _ <- post(store, alice, "one")
      before <- (recorded(store, bob.id), store.steps).tupled
      _ <- store.hold
      pulling <- pull(store, bob, after = 1, at = later, activity = Some(Activity.Busy)).start
      _ <- waits(store, 1)
      cancelled <- Deferred[IO, Unit]
      cancelling <- (pulling.cancel *> cancelled.complete(())).start
      held <- (cancelled.tryGet, recorded(store, bob.id)).tupled
      _ = assertEquals(held, (None, before._1))
      _ <- store.release
      _ <- cancelling.joinWithNever
      after <- (recorded(store, bob.id), store.steps).tupled
      _ = assertEquals(after, ((1, Some(later), Activity.Busy, true), before._2 :+ 1))
    } yield ()
  }

  byMark("the rule under a store that vouches wrongly: where a unit of work ended the participant since the answer and the store still says that only acknowledgements wrote it, nothing is written and the pull answers nothing") { store =>
    val later = Start.plusSeconds(60)
    for {
      alice <- agent(store, "alice", "pi:a1", "api")
      bob <- agent(store, "bob", "pi:b1", "reviewer")
      _ <- post(store, alice, "one")
      // The pull as a store reads it, and its acknowledgement written by the rule in a unit of the case's own making.
      decided <- store.read(PullRule.atSnapshot(_, asked(bob, after = 1, at = later, activity = Some(Activity.Busy)), admitted)).map(_.getOrElse(fail("the pull answered nothing")))
      _ <- store.transaction(_.leave(bob.id, later))
      before <- recorded(store, bob.id)
      outcome <- store.transaction(unit => decided.written(unit, admitted, PullRule.Since.OnlyAcknowledgements))
      after <- recorded(store, bob.id)
      _ = assertEquals((outcome, after), (Right(None), before))
    } yield ()
  }

  test("a step that the store fails fails every pull it took, with the store's failure: refused, nothing of them exists and they are made again; of an outcome the store could not tell, all of them are recorded or none") {
    run(leg.failing.use { (store, failing) =>
      val later = Start.plusSeconds(60)
      val conflict = FailingChatStore.failure(StorageFailureClass.ConflictWithWriter)
      val unknown = FailingChatStore.failure(StorageFailureClass.OutcomeUnknown)
      /** Two pulls that one step takes, the step failing as armed: their outcomes. */
      def step(bob: Participant, carol: Participant, after: Int): IO[List[Either[Throwable, Option[Int]]]] = for {
        _ <- store.hold
        pulls <- List(pull(store, bob, after, at = later, activity = Some(Activity.Busy)), pull(store, carol, after, at = later)).traverse(_.map(_.map(_.head)).attempt.start)
        _ <- waits(store, 2)
        _ <- store.release
        outcomes <- pulls.traverse(_.joinWithNever)
      } yield outcomes
      for {
        alice <- agent(store, "alice", "pi:a1", "api")
        bob <- agent(store, "bob", "pi:b1", "reviewer")
        carol <- agent(store, "carol", "pi:c1", "worker")
        _ <- post(store, alice, "one")
        _ <- post(store, alice, "two")
        before <- (recorded(store, bob.id), recorded(store, carol.id)).tupled
        _ <- failing.failNext(StoreEntry.Transaction, conflict, FailurePoint.Refused)
        refused <- step(bob, carol, after = 1)
        nothing <- (recorded(store, bob.id), recorded(store, carol.id), store.steps).tupled
        _ = assertEquals((refused, nothing), (List(Left(conflict), Left(conflict)), (before._1, before._2, Vector.empty[Int])))
        again <- step(bob, carol, after = 1)
        made <- (recorded(store, bob.id), recorded(store, carol.id), store.steps).tupled
        _ = assertEquals((again, made), (List(Right(Some(2)), Right(Some(2))), ((1, Some(later), Activity.Busy, true), (1, Some(later), Activity.Unknown, true), Vector(2))))
        _ <- failing.failNext(StoreEntry.Transaction, unknown, FailurePoint.AfterCommit)
        lost <- step(bob, carol, after = 2)
        whole <- (recorded(store, bob.id), recorded(store, carol.id)).tupled
        _ = assertEquals((lost, whole._1._1, whole._2._1), (List(Left(unknown), Left(unknown)), 2, 2))
      } yield ()
    })
  }
}

/** The form that compares ([[BatchingPullStore.over]]). */
final class BatchingPullSuite extends BatchingPullCases(new BatchingHeld(marked = false))
/** The form that goes by the store's own mark ([[BatchingPullStore.marking]]). */
final class BatchingPullByMarkSuite extends BatchingPullCases(new BatchingHeld(marked = true))
/** The same cases on Blabber's storage on ClickHouse, its steps held through the hook it is built with
  * ([[blabber.support.ClickHouseHeld]]): the storage goes by its own mark, the count of the writes of a participant's
  * description, so the cases are those of the form that goes by the mark. */
final class ClickHouseHeldPullSuite extends BatchingPullCases(ClickHouseHeld) {
  /** The bound of a case is the leg's (owner decision Q297). */
  override protected def bound: scala.concurrent.duration.FiniteDuration = ClickHouseAdapter.bound
}
