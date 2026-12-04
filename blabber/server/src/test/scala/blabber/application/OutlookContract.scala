package blabber.application

import blabber.domain.*
import blabber.support.StoreUse
import blabber.support.Fixtures.*
import cats.effect.IO
import cats.syntax.all.*
import scala.concurrent.duration.*

/** Rulings R24 and R25 through the service and its store: what a pull reports is stored and shown, and every post
  * computes and stores the outlooks of rule R25 (`domain.OutlookRuleSuite` holds the rule's whole table). */
trait OutlookContract { self: ContractBase =>
  check("every activity a pull reports is stored and shown in the roster, also after a restart") { world =>
    val sessions = Activity.values.toVector.zipWithIndex.map((activity, n) => (activity, s"pi:s$n", s"bob/s$n"))
    for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- sessions.traverse_((_, key, handle) => world.attach(Bob, key, handle.stripPrefix("bob/")))
      _ <- sessions.traverse_((activity, key, _) => world.pull(Bob, key, after = 0, activity = activity))
      roster <- world.service.roster(Alice, MainRoom)
      afterRestart <- restarted(world).flatMap(_.service.roster(Alice, MainRoom))
      expected = sessions.map((activity, _, handle) => handle -> activity).toMap
      _ = Vector(roster, afterRestart).foreach(read =>
        assertEquals(read.participants.collect { case v if v.participant.owner == "bob" => v.participant.handle.text -> v.participant.activity }.toMap, expected))
    } yield ()
  }

  check("a pull records its activity once, at admission: an older pull still waiting does not replace a newer report at its deadline (R34)") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "worker")
    _ <- world.join(BobPerson)
    before <- world.store.used
    older <- world.pull(Bob, "pi:b1", after = 0, waitMs = 10000, activity = Activity.IdleBudgetSpent).start
    _ <- eventually("the older pull waits")((world.store.used, world.signals.subscribers(MainRoom), world.time.sleepers).mapN((used, subscribers, timers) =>
      used == StoreUse(0, before.ended + 1) && subscribers == 1 && timers.size == 1))
    _ <- world.time.advance(1.second)
    _ <- world.pull(Bob, "pi:b1", after = 0, activity = Activity.IdleHeld)
    _ <- world.time.advance(9.seconds)
    expired <- older.joinWithNever
    _ = assertEquals(expired.messages, Vector.empty)
    seen <- world.participant(Alice, "bob/worker")
    // The deadline's read is a sight of the session: it records the time, not the activity.
    _ = assertEquals((seen.participant.activity, seen.participant.lastSeenAt), (Activity.IdleHeld, Some(Start.plusSeconds(10))))
    fromPerson <- world.say(BobPerson, "from bob in person", to = Vector("bob/worker"))
    _ = assertEquals(fromPerson.recipients, Vector(RecipientOutlook("bob/worker", Outlook.Held)))
  } yield () }

  check("the outlook of a spent budget, a hold and an unreported activity depends on who sends and to whom; a replay returns what was stored") { world =>
    def outlooks(posted: Posted): Map[String, Outlook] = posted.recipients.map(r => r.handle -> r.outlook).toMap
    for {
      _ <- world.attach(Alice, "pi:a1", "api")
      _ <- world.attach(Bob, "pi:sib", "sibling")
      _ <- world.attach(Bob, "pi:spent", "spent")
      _ <- world.attach(Bob, "pi:held", "held")
      _ <- world.attach(Bob, "pi:fresh", "fresh")
      _ <- world.join(AlicePerson)
      _ <- world.join(BobPerson)
      _ <- world.pull(Bob, "pi:spent", after = 0, activity = Activity.IdleBudgetSpent)
      _ <- world.pull(Bob, "pi:held", after = 0, activity = Activity.IdleHeld)
      _ <- world.pull(Bob, "pi:sib", after = 0, activity = Activity.Busy)
      _ <- world.pull(Alice, "pi:a1", after = 0, activity = Activity.Idle)
      direct <- world.say(BobPerson, "from bob in person to his sessions", to = Vector("bob/spent", "bob/held", "bob/fresh"), requestId = "own-direct")
      _ = assertEquals(direct.recipients, Vector(RecipientOutlook("bob/spent", Outlook.BudgetRestored), RecipientOutlook("bob/held", Outlook.Held),
        RecipientOutlook("bob/fresh", Outlook.Unknown)))
      room <- world.say(BobPerson, "from bob in person to the room")
      _ = assertEquals(outlooks(room), Map("alice/api" -> Outlook.Idle, "alice/human" -> Outlook.Away, "bob/sibling" -> Outlook.Busy,
        "bob/spent" -> Outlook.BudgetSpent, "bob/held" -> Outlook.Held, "bob/fresh" -> Outlook.Unknown))
      sibling <- world.post(Bob, "pi:sib", "from a sibling session", to = Vector("bob/spent", "bob/held"))
      _ = assertEquals(outlooks(sibling), Map("bob/spent" -> Outlook.BudgetSpent, "bob/held" -> Outlook.Held))
      otherPerson <- world.say(AlicePerson, "from alice in person", to = Vector("bob/spent"))
      otherAgent <- world.post(Alice, "pi:a1", "from alice's agent", to = Vector("bob/spent"))
      _ = assertEquals(Vector(otherPerson, otherAgent).map(outlooks), Vector.fill(2)(Map("bob/spent" -> Outlook.BudgetSpent)))
      // Bob's sessions change, and everybody goes away: a replay still returns what its post reported.
      _ <- world.pull(Bob, "pi:spent", after = 0, activity = Activity.Busy)
      _ <- world.time.advance(PresenceWindow + 1.second)
      awayNow <- world.say(BobPerson, "from bob in person, later", to = Vector("bob/spent", "bob/held"))
      _ = assertEquals(outlooks(awayNow), Map("bob/spent" -> Outlook.Away, "bob/held" -> Outlook.Away))
      replay <- world.say(BobPerson, "from bob in person to his sessions", to = Vector("bob/spent", "bob/held", "bob/fresh"), requestId = "own-direct")
      again <- restarted(world).flatMap(_.say(BobPerson, "from bob in person to his sessions", to = Vector("bob/spent", "bob/held", "bob/fresh"), requestId = "own-direct"))
      _ = assertEquals((replay, again), (direct.copy(replayed = true), direct.copy(replayed = true)))
    } yield ()
  }
}
