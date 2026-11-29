package blabber.application

import blabber.domain.*
import blabber.support.Fixtures.*
import cats.effect.IO
import cats.syntax.all.*
import scala.concurrent.duration.*

trait PeopleContract { self: ContractBase =>
  check("join creates the room and the person (kind Human, nick human, the display name, no agent); the read mark starts at the head; joining again replaces about and keeps the mark") { world => for {
    joined <- world.join(AlicePerson, about = "reviews")
    _ = assertEquals(joined.room, Room(MainRoom, "", RetentionDays, 0, "alice", Start, None))
    person = joined.participant.participant
    _ = assertEquals((person.handle.text, person.kind, person.displayName, person.agent, person.sessionKey), ("alice/human", ParticipantKind.Human, "Alice Liddell", None, None))
    // A join is not a sight of the person: without a live socket the person is Away.
    _ = assertEquals((person.about, person.accept, person.activity, joined.participant.presence, person.lastSeenAt), ("reviews", Accept.Room, Activity.Unknown, Presence.Away, None))
    _ = assertEquals((joined.readSeq, joined.roster), (0, Vector(joined.participant)))
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.post(Bob, "pi:b1", "one")
    _ <- world.post(Bob, "pi:b1", "two")
    bob <- world.join(BobPerson)
    _ = assertEquals((bob.readSeq, bob.roster.map(_.participant.handle.text)), (2, Vector("alice/human", "bob/human", "bob/reviewer")))
    again <- world.join(AlicePerson.copy(displayName = "Alice L."), about = "now reading")
    _ = assertEquals((again.participant.participant.id, again.participant.participant.about, again.participant.participant.displayName, again.readSeq),
      (person.id, "now reading", "Alice L.", 0))
  } yield () }

  check("a join with a topic sets it and records a System message Topic of the person, without an agent") { world => for {
    joined <- world.join(AlicePerson, topic = Some("plans"))
    _ = assertEquals((joined.room.topic, joined.room.lastSeq, joined.readSeq), ("plans", 1, 1))
    same <- world.join(AlicePerson, topic = Some("plans"))
    _ = assertEquals(same.room.lastSeq, 1)
    stored <- world.history(AlicePerson)
    _ = assertEquals(stored.map(m => (m.kind, m.event, m.actor, m.sender.map(s => s.handle -> s.kind), m.agent, m.body)),
      Vector((MessageKind.System, Some(SystemEvent.Topic), "alice", Some("alice/human" -> ParticipantKind.Human), None, "plans")))
  } yield () }

  check("join, leave, say and read-mark need a browser session; attach, post, pull and detach by session key need a bearer token") { world => for {
    refused <- List(world.join(Alice).void, world.service.leave(Alice, MainRoom), world.say(Alice, "hello").void, world.service.markRead(Alice, MarkRead(MainRoom, 0)).void,
      world.attach(AlicePerson, "pi:a1", "api").void, world.post(AlicePerson, "pi:a1", "hello").void, world.pull(AlicePerson, "pi:a1", 0).void,
      world.detachSession(AlicePerson, "pi:a1"), world.join(RootToken).void).traverse(expectFault(_, FaultCode.Forbidden))
    _ = assertEquals(refused.map(_.message).distinct.size, 2, refused.map(_.message))
    rooms <- world.service.rooms(Root)
    _ = assertEquals(rooms, Vector.empty)
  } yield () }

  check("the nick human is reserved: attach refuses it") { world => for {
    refused <- expectFault(world.attach(Alice, "pi:a1", "human"), FaultCode.Invalid)
    _ = assertEquals(refused.message, "the nick human is reserved for people")
    _ <- world.attach(Alice, "pi:a1", "humans")
  } yield () }

  check("a person's message is a person's: senderKind Human, no agent; the outlook of a person is Present while its tab was seen within the presence window, Away otherwise") { world => for {
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.join(AlicePerson)
    _ <- world.join(BobPerson)
    unseen <- world.say(AlicePerson, "before bob's tab shows the room")
    _ = assertEquals(unseen.recipients, Vector(RecipientOutlook("bob/human", Outlook.Away), RecipientOutlook("bob/reviewer", Outlook.Unknown)))
    _ <- world.service.shows(BobPerson, MainRoom)
    room <- world.say(AlicePerson, "hello")
    _ = assertEquals(room.recipients, Vector(RecipientOutlook("bob/human", Outlook.Present), RecipientOutlook("bob/reviewer", Outlook.Unknown)))
    pulled <- world.pull(Bob, "pi:b1", after = 1)
    _ = assertEquals(pulled.messages.map(m => (m.seq, m.kind, m.actor, m.sender.map(s => s.handle -> s.kind), m.agent, m.event, m.body)),
      Vector((2, MessageKind.Chat, "alice", Some("alice/human" -> ParticipantKind.Human), None, None, "hello")))
    _ <- world.time.advance(PresenceWindow + 1.milli)
    direct <- world.say(AlicePerson, "to bob in person", to = Vector("bob/human"))
    _ = assertEquals(direct.recipients, Vector(RecipientOutlook("bob/human", Outlook.Away)))
    toAgent <- world.say(AlicePerson, "to bob's agent", to = Vector("bob/reviewer"))
    _ = assertEquals(toAgent.seq, 4)
    toPerson <- world.post(Bob, "pi:b1", "to alice in person", to = Vector("alice/human"))
    agentSide <- world.pull(Bob, "pi:b1", after = 2)
    _ = assertEquals(seqs(agentSide.messages), Vector(4))
    alice <- world.history(AlicePerson)
    _ = assertEquals(seqs(alice), Vector(1, 2, 3, 4, toPerson.seq))
  } yield () }

  checkWith("say has the limits and the replay of post, and a person cannot address itself", limits.copy(bodyBytes = 16, postsPerMinute = 3)) { world => for {
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.join(AlicePerson)
    first <- world.say(AlicePerson, "once", requestId = "say-1")
    _ <- world.time.advance(1.second)
    replay <- world.say(AlicePerson, "once", requestId = "say-1")
    _ = assertEquals(replay, first.copy(replayed = true))
    _ <- expectFault(world.say(AlicePerson, "to me", to = Vector("alice/human")), FaultCode.Invalid)
    _ <- expectFault(world.say(AlicePerson, ""), FaultCode.Invalid)
    _ <- expectFault(world.say(AlicePerson, "x" * 17), FaultCode.TooLarge)
    _ <- expectRefusal(world.say(AlicePerson, "once"), FaultCode.Conflict, FaultReason.DuplicateBody)
    _ <- expectRefusal(world.say(AlicePerson, "to nobody", to = Vector("carol/human")), FaultCode.Invalid, FaultReason.RecipientNotActive)
    _ <- world.say(AlicePerson, "two")
    _ <- world.say(AlicePerson, "three")
    _ <- expectFault(world.say(AlicePerson, "four"), FaultCode.RateLimited)
    stored <- world.all()
    _ = assertEquals(bodies(stored), Vector("once", "two", "three"))
  } yield () }

  check("say needs the caller's joined person; after a leave a new say is forbidden and a stored one is replayed") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- expectFault(world.say(AlicePerson, "not joined"), FaultCode.Forbidden)
    _ <- expectFault(world.say(AlicePerson, "nowhere", room = "nowhere"), FaultCode.Forbidden)
    _ <- world.join(AlicePerson)
    said <- world.say(AlicePerson, "before leaving", requestId = "say-1")
    _ <- world.service.leave(AlicePerson, MainRoom)
    replay <- world.say(AlicePerson, "before leaving", requestId = "say-1")
    _ = assertEquals((replay.seq, replay.replayed), (said.seq, true))
    _ <- expectFault(world.say(AlicePerson, "after leaving", requestId = "say-2"), FaultCode.Forbidden)
    stored <- world.all()
    _ = assertEquals(bodies(stored), Vector("before leaving"))
  } yield () }

  check("leave makes the person Left and is no address any more; leaving again succeeds; without a person it is not-found; the account stays a member") { world => for {
    _ <- expectFault(world.service.leave(AlicePerson, MainRoom), FaultCode.NotFound)
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.join(AlicePerson)
    _ <- expectFault(world.service.leave(AlicePerson, "Bad Room"), FaultCode.Invalid)
    _ <- world.service.leave(AlicePerson, MainRoom)
    _ <- world.service.leave(AlicePerson, MainRoom)
    left <- world.participant(Bob, "alice/human")
    _ = assertEquals((left.presence, left.participant.leftAt), (Presence.Left, Some(Start)))
    refused <- expectRefusal(world.post(Bob, "pi:b1", "to alice", to = Vector("alice/human")), FaultCode.Invalid, FaultReason.RecipientNotActive)
    _ = assertEquals(refused.message, "no active participant alice/human; active: bob/reviewer")
    _ <- world.post(Bob, "pi:b1", "to the room")
    read <- world.history(AlicePerson)
    _ = assertEquals(bodies(read), Vector("to the room"))
    back <- world.join(AlicePerson)
    _ = assertEquals((back.participant.participant.id, back.participant.presence, back.readSeq), (left.participant.id, Presence.Away, 0))
  } yield () }

  check("the read mark moves forward only and never beyond the head; it needs the caller's active person") { world => for {
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- expectFault(world.service.markRead(AlicePerson, MarkRead(MainRoom, 0)), FaultCode.Forbidden)
    _ <- world.join(AlicePerson)
    _ <- (1 to 3).toList.traverse_(n => world.post(Bob, "pi:b1", s"message $n"))
    beyond <- world.service.markRead(AlicePerson, MarkRead(MainRoom, 50))
    back <- world.service.markRead(AlicePerson, MarkRead(MainRoom, 1))
    _ = assertEquals((beyond, back), (3, 3))
    _ <- expectFault(world.service.markRead(AlicePerson, MarkRead(MainRoom, -1)), FaultCode.Invalid)
    rejoined <- world.join(AlicePerson)
    _ = assertEquals(rejoined.readSeq, 3)
    // The mark is the person's own: Bob's account and its sessions are not moved by it.
    bob <- world.participant(Bob, "bob/reviewer")
    _ = assertEquals(bob.participant.ackedSeq, 0)
    _ <- world.service.leave(AlicePerson, MainRoom)
    _ <- expectFault(world.service.markRead(AlicePerson, MarkRead(MainRoom, 3)), FaultCode.Forbidden)
  } yield () }

  check("accept own: an agent session admits the messages of its own account's person and not those of another account's person") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api", accept = Accept.Own)
    _ <- world.join(AlicePerson)
    _ <- world.join(BobPerson)
    fromBob <- world.say(BobPerson, "from bob in person")
    _ = assertEquals(fromBob.recipients, Vector(RecipientOutlook("alice/api", Outlook.NotAccepting), RecipientOutlook("alice/human", Outlook.Away)))
    fromAlice <- world.say(AlicePerson, "from alice in person", to = Vector("alice/api"))
    _ = assertEquals(fromAlice.recipients, Vector(RecipientOutlook("alice/api", Outlook.Unknown)))
    pulled <- world.pull(Alice, "pi:a1", after = 0)
    _ = assertEquals(bodies(pulled.messages), Vector("from alice in person"))
  } yield () }

  checkWith("a person counts against participantsPerRoom", limits.copy(participantsPerRoom = 2)) { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.join(BobPerson)
    _ <- expectRefusal(world.join(CarolPerson), FaultCode.Conflict, FaultReason.RoomFull)
    _ <- expectRefusal(world.attach(Carol, "pi:c1", "worker"), FaultCode.Conflict, FaultReason.RoomFull)
    _ <- world.join(BobPerson, about = "still in")
    _ <- world.service.leave(BobPerson, MainRoom)
    _ <- world.join(CarolPerson)
    _ <- expectRefusal(world.join(BobPerson), FaultCode.Conflict, FaultReason.RoomFull)
  } yield () }

  check("a person is removed by handle by its own account, from a token or a browser session, or by an administrator, who is logged") { world => for {
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.join(AlicePerson)
    _ <- expectFault(world.detachHandle(Bob, "alice/human"), FaultCode.Forbidden)
    _ <- expectFault(world.detachHandle(BobPerson, "alice/human"), FaultCode.Forbidden)
    _ <- world.detachHandle(Alice, "alice/human")
    _ <- world.join(AlicePerson)
    _ <- world.detachHandle(AlicePerson, "alice/human")
    _ <- world.join(AlicePerson)
    _ <- world.detachHandle(Root, "alice/human")
    _ <- world.detachHandle(Root, "bob/reviewer")
    roster <- world.service.roster(Root, MainRoom)
    _ = assertEquals(roster.participants.map(v => v.participant.handle.text -> v.presence), Vector("alice/human" -> Presence.Left, "bob/reviewer" -> Presence.Left))
    // Only an administrator acting on another account's participant is moderation.
    lines <- world.moderated
    _ = assertEquals(lines, Vector(s"moderation action=detach account=root room=$MainRoom target=alice/human", s"moderation action=detach account=root room=$MainRoom target=bob/reviewer"))
  } yield () }

  check("the presence port's withdrawal (R31): the person is Away at once in the roster, the room list and the outlook; the last sight stays; a report after it counts at once") { world =>
    for {
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- world.join(AlicePerson)
      _ <- expectFault(world.service.withdrawn(Alice, MainRoom), FaultCode.Forbidden)
      _ <- expectFault(world.service.withdrawn(AlicePerson, "Bad Room"), FaultCode.Invalid)
      before <- world.announced
      // Nothing was reported: nothing changes and nothing is announced.
      _ <- world.service.withdrawn(AlicePerson, MainRoom)
      _ <- world.service.withdrawn(AlicePerson, "nowhere")
      quiet <- world.announced
      _ = assertEquals(quiet, before)
      _ <- world.service.shows(AlicePerson, MainRoom)
      shown <- (world.participant(Bob, "alice/human").map(_.presence), world.entry(Root).map(_.peopleOnline),
        world.post(Bob, "pi:b1", "to alice, shown", to = Vector("alice/human")).map(_.recipients)).tupled
      _ = assertEquals(shown, (Presence.Online, 1, Vector(RecipientOutlook("alice/human", Outlook.Present))))
      _ <- world.time.advance(1.second)
      _ <- world.service.withdrawn(AlicePerson, MainRoom)
      away <- world.participant(Bob, "alice/human")
      _ = assertEquals((away.presence, away.participant.lastSeenAt, away.participant.reportedAt), (Presence.Away, Some(Start), None))
      counted <- world.entry(Root).map(_.peopleOnline)
      _ = assertEquals(counted, 0)
      outlook <- world.post(Bob, "pi:b1", "to alice", to = Vector("alice/human"))
      _ = assertEquals(outlook.recipients, Vector(RecipientOutlook("alice/human", Outlook.Away)))
      announced <- world.announced
      _ = assertEquals(announced.drop(quiet.size).map(_.room), Vector.fill(4)(MainRoom))
      // Within a third of the window of the report before: a report after a withdrawal is written all the same.
      _ <- world.service.shows(AlicePerson, MainRoom)
      again <- world.participant(Bob, "alice/human")
      _ = assertEquals((again.presence, again.participant.lastSeenAt), (Presence.Online, Some(Start.plusSeconds(1))))
    } yield ()
  }

  check("the presence port: a report that a visible tab shows the room makes the person Online, at most once per third of the presence window; a token is forbidden; without an active person nothing changes") { world =>
    val third = PresenceWindow / ChatService.PresenceRefreshDivisor.toLong
    for {
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- world.join(AlicePerson)
      _ <- expectFault(world.service.shows(Alice, MainRoom), FaultCode.Forbidden)
      _ <- expectFault(world.service.shows(AlicePerson, "Bad Room"), FaultCode.Invalid)
      _ <- world.service.shows(BobPerson, MainRoom)
      _ <- world.service.shows(AlicePerson, "nowhere")
      before <- world.announced
      _ <- world.service.shows(AlicePerson, MainRoom)
      seen <- world.participant(Bob, "alice/human")
      _ = assertEquals((seen.presence, seen.participant.lastSeenAt), (Presence.Online, Some(Start)))
      _ <- world.time.advance(third - 1.milli)
      _ <- world.service.shows(AlicePerson, MainRoom)
      kept <- world.participant(Bob, "alice/human")
      _ <- world.time.advance(1.milli)
      _ <- world.service.shows(AlicePerson, MainRoom)
      moved <- world.participant(Bob, "alice/human")
      _ = assertEquals((kept.participant.lastSeenAt, moved.participant.lastSeenAt), (Some(Start), Some(Start.plusMillis(third.toMillis))))
      announced <- world.announced
      _ = assertEquals(announced.drop(before.size), Vector(blabber.support.Announced(MainRoom, 0), blabber.support.Announced(MainRoom, 0)))
      _ <- world.time.advance(PresenceWindow + 1.milli)
      away <- world.participant(Bob, "alice/human")
      _ = assertEquals(away.presence, Presence.Away)
      // The production value: a third of the window.
      _ = assertEquals(ChatService.PresenceRefreshDivisor, 3)
    } yield ()
  }

  check("a person's reply to a direct message is addressed to its participants' accounts only") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.attach(Carol, "pi:c1", "worker")
    _ <- world.join(AlicePerson)
    direct <- world.post(Bob, "pi:b1", "to alice's agent", to = Vector("alice/api"))
    refused <- List(world.say(AlicePerson, "to the room", replyTo = Some(direct.seq)),
      world.say(AlicePerson, "to carol", to = Vector("carol/worker"), replyTo = Some(direct.seq))).traverse(expectRefusal(_, FaultCode.Invalid, FaultReason.ReplyAudience))
    _ = assertEquals(refused.map(_.message).distinct, List("a reply to a direct message can only be addressed to its participants"))
    reply <- world.say(AlicePerson, "to bob's agent", to = Vector("bob/reviewer"), replyTo = Some(direct.seq))
    carol <- world.history(Carol)
    _ = assertEquals(seqs(carol).filter(Set(direct.seq, reply.seq)), Vector.empty)
  } yield () }
}
