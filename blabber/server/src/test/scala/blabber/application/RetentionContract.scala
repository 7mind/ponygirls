package blabber.application

import blabber.domain.*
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
    untouched <- world.history(Root)
    _ = assertEquals(seqs(untouched), Vector(1, 2, 3, 4))
    _ <- world.time.advance(1.day)
    _ <- swept(2)
    atTheEdge <- world.history(Root)
    _ = assertEquals(seqs(atTheEdge), Vector(1, 2, 3, 4))
    _ <- world.time.advance(Interval)
    _ <- swept(3)
    kept <- world.history(Root)
    _ = assertEquals(kept.map(m => m.seq -> m.body), Vector(4 -> "young message"))
    roster <- world.service.roster(Root, MainRoom)
    _ = assertEquals(roster.participants.map(v => v.participant.handle.text -> v.presence), Vector("alice/api" -> Presence.Away, "bob/reviewer" -> Presence.Left))
    _ = assertEquals((roster.room.lastSeq, roster.room.topic), (4, "old topic"))
    next <- world.post(Alice, "pi:a1", "after the sweep")
    _ = assertEquals(next.seq, 5)
    lines <- reports.get
    _ = assertEquals(lines, Vector("sweep messages=3 participants=2"))
    _ <- sweeper.cancel
  } yield () }

  check("a participant that left stays while a kept message names it, also when the wall clock stepped back between the post and the detach") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "sender")
    _ <- world.attach(Bob, "pi:b2", "recipient")
    _ <- world.attach(Bob, "pi:b3", "neither")
    _ <- world.time.advance(1.hour)
    _ <- world.post(Bob, "pi:b1", "kept", to = Vector("bob/recipient"))
    _ <- world.time.advance((-1).hour)
    _ <- List("pi:b1", "pi:b2", "pi:b3").traverse_(world.detachSession(Bob, _))
    // The cutoff falls after the three leaves and before the message.
    _ <- world.time.advance(RetentionDays.days + 30.minutes)
    swept <- world.service.sweep
    _ = assertEquals((swept.messages, swept.participants), (0, 1))
    roster <- world.service.roster(Root, MainRoom)
    _ = assertEquals(roster.participants.map(_.participant.handle.text), Vector("alice/api", "bob/recipient", "bob/sender"))
    history <- world.history(Bob)
    _ = assertEquals(history.map(m => (m.senderHandle, m.to.map(_.handle))), Vector(("bob/sender", Vector("bob/recipient"))))
  } yield () }
}
