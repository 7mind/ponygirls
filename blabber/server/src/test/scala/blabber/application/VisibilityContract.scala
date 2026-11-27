package blabber.application

import blabber.domain.*
import blabber.support.Fixtures.*
import cats.effect.IO
import cats.syntax.all.*

trait VisibilityContract { self: ContractBase =>
  /** alice/api, alice/second, bob/reviewer, carol/worker; seven messages of every kind and addressing. */
  private def conversation(world: blabber.support.World): IO[Unit] = for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Alice, "pi:a2", "second")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.attach(Carol, "pi:c1", "worker")
    _ <- world.post(Alice, "pi:a1", "1 alice to the room")
    _ <- world.post(Bob, "pi:b1", "2 bob to carol", to = Vector("carol/worker"))
    _ <- world.post(Carol, "pi:c1", "3 carol to alice/second", to = Vector("alice/second"))
    _ <- world.post(Alice, "pi:a1", "4 alice to her second", to = Vector("alice/second"))
    _ <- world.attach(Bob, "pi:b1", "reviewer", topic = Some("release"))
    _ <- world.post(Bob, "pi:b1", "6 bob to alice/api and carol", to = Vector("alice/api", "carol/worker"))
    _ <- world.post(Carol, "pi:c1", "7 carol to the room")
  } yield ()

  check("pull returns what others sent to the room or to the participant: never its own messages, never direct messages between others") { world => for {
    _ <- conversation(world)
    api <- world.pull(Alice, "pi:a1", 0); second <- world.pull(Alice, "pi:a2", 0); bob <- world.pull(Bob, "pi:b1", 0); carol <- world.pull(Carol, "pi:c1", 0)
    _ = assertEquals(seqs(api.messages), Vector(5, 6, 7))
    _ = assertEquals(seqs(second.messages), Vector(1, 3, 4, 5, 7))
    _ = assertEquals(seqs(bob.messages), Vector(1, 7))
    _ = assertEquals(seqs(carol.messages), Vector(1, 2, 5, 6))
    _ = assertEquals(List(api, second, bob, carol).map(p => (p.next, p.omitted)), List.fill(4)((7, 0)))
    system = api.messages.head
    _ = assertEquals((system.kind, system.event, from(system), system.body, system.to), (MessageKind.System, Some(SystemEvent.Topic), Some("bob/reviewer"), "release", Vector.empty))
    direct = carol.messages.last
    _ = assertEquals((direct.kind, from(direct), direct.to.map(_.handle)), (MessageKind.Chat, Some("bob/reviewer"), Vector("alice/api", "carol/worker")))
  } yield () }

  check("history shows an account the room messages and the direct messages of its own participants; an administrator who asks sees all") { world => for {
    _ <- conversation(world)
    _ <- world.attach(RootToken, "pi:r1", "watcher")
    _ <- world.detachSession(Alice, "pi:a2")
    alice <- world.history(Alice); bob <- world.history(Bob); carol <- world.history(Carol)
    root <- world.history(Root); rootToken <- world.history(RootToken); asked <- world.read(Root, othersDirect = true)
    _ = assertEquals(seqs(alice), Vector(1, 3, 4, 5, 6, 7))
    _ = assertEquals(seqs(bob), Vector(1, 2, 5, 6, 7))
    _ = assertEquals(seqs(carol), Vector(1, 2, 3, 5, 6, 7))
    _ = assertEquals((seqs(root), seqs(rootToken)), (Vector(1, 5, 7), Vector(1, 5, 7)))
    _ = assertEquals(seqs(asked.messages), Vector(1, 2, 3, 4, 5, 6, 7))
    _ = assertEquals(asked.messages.map(_.body).take(2), Vector("1 alice to the room", "2 bob to carol"))
  } yield () }

  check("history pages backwards: the newest messages below before, oldest first; without before the newest messages, the room head included") { world => for {
    _ <- conversation(world)
    newest <- world.history(Bob, limit = 2)
    _ = assertEquals(seqs(newest), Vector(6, 7))
    page <- world.history(Bob, before = Some(6), limit = 2)
    _ = assertEquals(seqs(page), Vector(2, 5))
    first <- world.history(Bob, before = Some(2), limit = 2)
    _ = assertEquals(seqs(first), Vector(1))
    none <- world.history(Bob, before = Some(1))
    _ = assertEquals(none, Vector.empty)
    beyond <- world.history(Bob, before = Some(Int.MaxValue), limit = 1)
    _ = assertEquals(seqs(beyond), Vector(7))
    _ <- List(world.history(Bob, limit = 0), world.history(Bob, limit = limits.historyMaxLimit + 1), world.history(Bob, before = Some(0)),
      world.history(Bob, room = "Bad Room")).traverse_(expectFault(_, FaultCode.Invalid))
  } yield () }

  check("a participant that accepts its own owner only is not pulled what another owner's participant sent, and history is not filtered") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api", accept = Accept.Own)
    _ <- world.attach(Alice, "pi:a2", "second")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    room <- world.post(Bob, "pi:b1", "1 bob to the room")
    _ = assertEquals(room.recipients, Vector(RecipientOutlook("alice/api", Outlook.NotAccepting), RecipientOutlook("alice/second", Outlook.IdleNoWake)))
    direct <- world.post(Bob, "pi:b1", "2 bob to alice/api", to = Vector("alice/api"))
    _ = assertEquals(direct.recipients, Vector(RecipientOutlook("alice/api", Outlook.NotAccepting)))
    _ <- world.attach(Bob, "pi:b1", "reviewer", topic = Some("3 is a topic of bob"))
    _ <- world.post(Alice, "pi:a2", "4 alice/second to the room")
    _ <- world.post(Alice, "pi:a2", "5 alice/second to alice/api", to = Vector("alice/api"))
    own <- world.pull(Alice, "pi:a1", 0)
    _ = assertEquals((seqs(own.messages), own.omitted, own.next), (Vector(4, 5), 0, 5))
    open <- world.pull(Alice, "pi:a2", 0)
    _ = assertEquals(seqs(open.messages), Vector(1, 3))
    history <- world.history(Alice)
    _ = assertEquals(seqs(history), Vector(1, 2, 3, 4, 5))
    _ <- world.attach(Alice, "pi:a1", "api", accept = Accept.Room)
    admitted <- world.pull(Alice, "pi:a1", 0)
    _ = assertEquals(seqs(admitted.messages), Vector(1, 2, 3, 4, 5))
  } yield () }
}
