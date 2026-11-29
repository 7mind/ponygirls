package blabber.application

import blabber.domain.*
import blabber.support.Fixtures.*
import cats.effect.IO
import cats.syntax.all.*

trait DetachContract { self: ContractBase =>
  check("detach by session key makes the caller's participant Left; a second detach changes nothing") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.detachSession(Bob, "pi:b1")
    left <- world.participant(Alice, "bob/reviewer")
    _ = assertEquals((left.presence, left.participant.state, left.participant.leftAt), (Presence.Left, ParticipantState.Left, Some(Start)))
    _ <- world.detachSession(Bob, "pi:b1")
    _ <- world.detachHandle(Bob, "bob/reviewer")
    _ <- expectFault(world.post(Bob, "pi:b1", "still here"), FaultCode.Forbidden)
    _ <- expectFault(world.pull(Bob, "pi:b1", after = 0), FaultCode.Forbidden)
  } yield () }

  check("detach by handle is for the account's own participants and for an administrator") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Alice, "pi:a2", "worker")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- expectFault(world.detachHandle(Bob, "alice/worker"), FaultCode.Forbidden)
    _ <- expectFault(world.detachHandle(Bob, "alice/absent"), FaultCode.Forbidden)
    // A token of an administrator's account is an ordinary token.
    _ <- expectFault(world.detachHandle(RootToken, "bob/reviewer"), FaultCode.Forbidden)
    _ <- world.detachHandle(Alice, "alice/worker")
    own <- world.participant(Alice, "alice/worker")
    _ = assertEquals(own.presence, Presence.Left)
    _ <- world.detachHandle(Root, "bob/reviewer")
    other <- world.participant(Alice, "bob/reviewer")
    _ = assertEquals(other.presence, Presence.Left)
    kept <- world.participant(Alice, "alice/api")
    _ = assertEquals(kept.presence, Presence.Online)
  } yield () }

  check("detach needs exactly one of session key and handle, and an existing participant") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- expectFault(world.service.detach(Alice, Detach(MainRoom, Some("pi:a1"), Some("alice/api"))), FaultCode.Invalid)
    _ <- expectFault(world.service.detach(Alice, Detach(MainRoom, None, None)), FaultCode.Invalid)
    _ <- expectFault(world.detachHandle(Alice, "alice"), FaultCode.Invalid)
    _ <- expectFault(world.detachSession(Alice, "not a key"), FaultCode.Invalid)
    _ <- expectFault(world.detachSession(Alice, "pi:other"), FaultCode.NotFound)
    _ <- expectFault(world.detachSession(Bob, "pi:a1"), FaultCode.NotFound)
    _ <- expectFault(world.detachHandle(Alice, "alice/absent"), FaultCode.NotFound)
    _ <- expectFault(world.detachHandle(Root, "bob/absent"), FaultCode.NotFound)
    _ <- expectFault(world.detachSession(Alice, "pi:a1", room = "nowhere"), FaultCode.NotFound)
    still <- world.participant(Alice, "alice/api")
    _ = assertEquals(still.presence, Presence.Online)
  } yield () }

  check("a participant that left is no recipient: a room post does not list it and a direct message to it names the active handles") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.attach(Carol, "pi:c1", "worker")
    _ <- world.detachSession(Carol, "pi:c1")
    posted <- world.post(Alice, "pi:a1", "to the room")
    _ = assertEquals(posted.recipients.map(_.handle), Vector("bob/reviewer"))
    left <- expectRefusal(world.post(Alice, "pi:a1", "to carol", to = Vector("carol/worker")), FaultCode.Invalid, FaultReason.RecipientNotActive)
    _ = assertEquals(left.message, "no active participant carol/worker; active: alice/api, bob/reviewer")
    unknown <- expectRefusal(world.post(Alice, "pi:a1", "to nobody", to = Vector("bob/reviewer", "dave/x")), FaultCode.Invalid, FaultReason.RecipientNotActive)
    _ = assertEquals(unknown.message, "no active participant dave/x; active: alice/api, bob/reviewer")
    _ <- world.detachSession(Bob, "pi:b1")
    alone <- expectRefusal(world.post(Alice, "pi:a1", "to bob", to = Vector("bob/reviewer")), FaultCode.Invalid, FaultReason.RecipientNotActive)
    // The sender is active in the room, though it cannot address itself.
    _ = assertEquals(alone.message, "no active participant bob/reviewer; active: alice/api")
    stored <- world.history(Root)
    _ = assertEquals(bodies(stored), Vector("to the room"))
  } yield () }

  check("the refusal of an unknown recipient lists a bounded number of active handles") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- (1 to ChatService.RosterHint + 3).toList.traverse_(n => world.attach(Bob, s"pi:b$n", f"n$n%02d"))
    refused <- expectRefusal(world.post(Alice, "pi:a1", "hello", to = Vector("bob/absent")), FaultCode.Invalid, FaultReason.RecipientNotActive)
    listed = ("alice/api" +: (1 until ChatService.RosterHint).map(n => f"bob/n$n%02d")).mkString(", ")
    _ = assertEquals(refused.message, s"no active participant bob/absent; active: $listed and 4 more")
  } yield () }
}
