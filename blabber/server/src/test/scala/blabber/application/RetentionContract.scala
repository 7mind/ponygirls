package blabber.application

import blabber.domain.*
import blabber.storage.Expired
import blabber.support.Fixtures.*
import cats.effect.{IO, Ref}
import cats.syntax.all.*
import scala.concurrent.duration.*

trait RetentionContract { self: ContractBase =>
  /** The interval a test injects; the production interval is the one of `blabber/docs/config.example.json`. */
  private val Interval = 5.minutes

  check("the sweeper deletes, at each interval, the messages older than their room's retention and the participants that left before it") { world => for {
    reports <- Ref.of[IO, Vector[String]](Vector.empty)
    sweeper <- new Sweeper(world.service, world.time, Interval, line => reports.update(_ :+ line)).run.start
    swept = (passes: Int) => eventually(s"$passes sweeps ended")((world.time.sleepers, world.time.now, world.store.used).mapN((timers, now, used) =>
      timers == Vector(now.plusMillis(Interval.toMillis)) && used.open == 0))
    _ <- world.attach(Alice, "pi:a1", "api", topic = Some("old topic"))
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.attach(Carol, "pi:c1", "worker")
    _ <- world.attach(Carol, "pi:c2", "idle")
    _ <- world.post(Alice, "pi:a1", "old room message")
    _ <- world.post(Alice, "pi:a1", "old direct message", to = Vector("carol/worker"))
    _ <- world.detachSession(Carol, "pi:c1")
    _ <- world.detachSession(Carol, "pi:c2")
    _ <- world.time.advance(RetentionDays.days - 1.day)
    _ <- swept(1)
    _ <- world.post(Alice, "pi:a1", "young message")
    _ <- world.detachSession(Bob, "pi:b1")
    untouched <- world.all()
    _ = assertEquals(seqs(untouched), Vector(1, 2, 3, 4))
    _ <- world.time.advance(1.day)
    _ <- swept(2)
    atTheEdge <- world.all()
    _ = assertEquals(seqs(atTheEdge), Vector(1, 2, 3, 4))
    // Alice's session is seen before the next pass starts, so that pass does not take it for absent.
    _ <- world.pull(Alice, "pi:a1", after = 0)
    _ <- world.time.advance(Interval)
    _ <- swept(3)
    kept <- world.all()
    _ = assertEquals(kept.map(m => m.seq -> m.body), Vector(4 -> "young message"))
    roster <- world.service.roster(Root, MainRoom)
    _ = assertEquals(roster.participants.map(v => v.participant.handle.text -> v.presence), Vector("alice/api" -> Presence.Away, "bob/reviewer" -> Presence.Left))
    _ = assertEquals((roster.room.lastSeq, roster.room.topic), (4, "old topic"))
    next <- world.post(Alice, "pi:a1", "after the sweep")
    _ = assertEquals(next.seq, 5)
    lines <- reports.get
    _ = assertEquals(lines, Vector("sweep messages=3 participants=2 absent=0"))
    _ <- sweeper.cancel
  } yield () }

  check("a participant that left is deleted by its own cutoff; a kept message that names it keeps its sender and recipients") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "sender", agent = Some(AgentInfo("bob", "host-b", "pi", "b1", "provider/model", "low")))
    _ <- world.attach(Bob, "pi:b2", "recipient")
    _ <- world.attach(Bob, "pi:b3", "neither")
    _ <- world.time.advance(1.hour)
    _ <- world.post(Bob, "pi:b1", "kept", to = Vector("bob/recipient", "alice/api"), requestId = "kept-1")
    // The wall clock steps back, so the three leave "before" the message they are named by.
    _ <- world.time.advance((-1).hour)
    _ <- List("pi:b1", "pi:b2", "pi:b3").traverse_(world.detachSession(Bob, _))
    // The cutoff falls after the three leaves and before the message.
    _ <- world.time.advance(RetentionDays.days + 30.minutes)
    _ <- world.pull(Alice, "pi:a1", after = 1)
    swept <- world.service.sweep
    _ = assertEquals((swept.messages, swept.participants), (0, 3))
    roster <- world.service.roster(Root, MainRoom)
    _ = assertEquals(roster.participants.map(_.participant.handle.text), Vector("alice/api"))
    history <- world.history(Alice)
    _ = assertEquals(history.map(m => (from(m), m.actor, m.agent.map(_.model), m.to.map(_.handle), m.body)),
      Vector((Some("bob/sender"), "bob", Some("provider/model"), Vector("bob/recipient", "alice/api"), "kept")))
    pulled <- world.pull(Alice, "pi:a1", after = 0)
    _ = assertEquals(pulled.messages, history)
    // The account without a participant left in the room is no member any more; its sessions may come back.
    _ <- expectFault(world.history(Bob), FaultCode.NotFound)
    back <- world.attach(Bob, "pi:b1", "sender")
    _ = assertEquals((back.cursor, back.roster.size), (1, 2))
  } yield () }

  check("the absence sweep measures from the later of the last sight and the start of the current participation: a person seen, gone and back is measured from its return") { world =>
    val retention = RetentionDays.days
    for {
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- world.join(AlicePerson)
      _ <- world.service.shows(AlicePerson, MainRoom)
      _ <- world.join(CarolPerson)
      _ <- world.time.advance(1.day)
      _ <- world.service.leave(AlicePerson, MainRoom)
      _ <- world.time.advance(9.days)
      back <- world.join(AlicePerson)
      _ = assertEquals(back.participant.participant.lastSeenAt, Some(Start))
      // Carol, never seen, is measured from her join: kept at exactly the retention, left one millisecond after.
      _ <- world.time.advance(retention - 10.days)
      _ <- world.pull(Bob, "pi:b1", after = 0)
      edge <- world.service.sweep
      _ = assertEquals(edge.absent, 0)
      _ <- world.time.advance(1.milli)
      _ <- world.pull(Bob, "pi:b1", after = 0)
      carolGone <- world.service.sweep
      _ = assertEquals(carolGone.absent, 1)
      afterCarol <- world.service.roster(Root, MainRoom)
      _ = assertEquals(afterCarol.participants.map(v => (v.participant.handle.text, v.presence)),
        Vector(("alice/human", Presence.Away), ("bob/reviewer", Presence.Online), ("carol/human", Presence.Left)))
      // Alice was last seen before she left: her return at day 10 is the reference.
      _ <- world.time.advance(10.days - 1.milli)
      _ <- world.pull(Bob, "pi:b1", after = 0)
      kept <- world.service.sweep
      _ = assertEquals(kept.absent, 0)
      _ <- world.time.advance(1.milli)
      _ <- world.pull(Bob, "pi:b1", after = 0)
      aliceGone <- world.service.sweep
      _ = assertEquals(aliceGone.absent, 1)
      gone <- world.participant(Root, "alice/human")
      _ = assertEquals(gone.presence, Presence.Left)
    } yield ()
  }

  check("a person who joins again while joined is measured from that join: kept past one retention after the first join, swept one retention after the second") { world =>
    val retention = RetentionDays.days
    for {
      _ <- world.join(AlicePerson)
      _ <- world.time.advance(retention - Interval)
      again <- world.join(AlicePerson)
      _ = assertEquals((again.participant.presence, again.participant.participant.lastSeenAt), (Presence.Away, None))
      _ <- world.time.advance(Interval * 2)
      pastFirst <- world.service.sweep
      kept <- world.participant(Root, "alice/human")
      _ = assertEquals((pastFirst.absent, kept.presence), (0, Presence.Away))
      _ <- world.time.advance(retention - Interval * 2)
      edge <- world.service.sweep
      _ = assertEquals(edge.absent, 0)
      _ <- world.time.advance(1.milli)
      swept <- world.service.sweep
      gone <- world.participant(Root, "alice/human")
      _ = assertEquals((swept.absent, gone.presence, gone.participant.leftAt), (1, Presence.Left, Some(Start.plus(java.time.Duration.ofDays(2L * RetentionDays)).minusMillis(Interval.toMillis).plusMillis(1))))
    } yield ()
  }

  check("the sweep marks an active participant not seen for longer than its room's retention as left, announces it, and wakes nothing it should not; it may attach or join again") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.join(AlicePerson)
    _ <- world.join(BobPerson)
    _ <- world.attach(Carol, "pi:c1", "worker", room = "elsewhere")
    _ <- world.time.advance(RetentionDays.days)
    // Bob's session and Bob in person are seen now; nobody is absent yet at exactly the retention.
    _ <- world.pull(Bob, "pi:b1", after = 0)
    _ <- world.join(BobPerson)
    edge <- world.service.sweep
    _ = assertEquals(edge, Expired(0, 0, 0))
    before <- world.announced
    _ <- world.time.advance(1.milli)
    swept <- world.service.sweep
    _ = assertEquals(swept, Expired(0, 0, 3))
    roster <- world.service.roster(Root, MainRoom)
    _ = assertEquals(roster.participants.map(v => (v.participant.handle.text, v.presence, v.participant.leftAt)), Vector(
      ("bob/human", Presence.Away, None), ("bob/reviewer", Presence.Online, None),
      ("alice/api", Presence.Left, Some(Start.plus(java.time.Duration.ofDays(RetentionDays.toLong)).plusMillis(1))),
      ("alice/human", Presence.Left, Some(Start.plus(java.time.Duration.ofDays(RetentionDays.toLong)).plusMillis(1)))))
    elsewhere <- world.service.roster(Root, "elsewhere")
    _ = assertEquals(elsewhere.participants.map(_.presence), Vector(Presence.Left))
    announced <- world.announced
    _ = assertEquals(announced.drop(before.size).map(_.room).sorted, Vector("deploy-sync", "elsewhere"))
    _ <- expectFault(world.pull(Alice, "pi:a1", after = 0), FaultCode.Forbidden)
    back <- world.attach(Alice, "pi:a1", "api")
    rejoined <- world.join(AlicePerson)
    _ = assertEquals((back.participant.presence, rejoined.participant.presence), (Presence.Online, Presence.Away))
  } yield () }
}
