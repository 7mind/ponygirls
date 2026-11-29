package blabber.application

import blabber.domain.*
import blabber.support.Fixtures.*
import cats.effect.IO
import cats.syntax.all.*
import scala.concurrent.duration.*

trait AttachContract { self: ContractBase =>
  check("attach creates the room with the default retention, no topic and the creator, and the participant at the room head") { world => for {
    attached <- world.attach(Alice, "pi:a1", "api", about = "writes the API")
    _ = assertEquals(attached.room, Room(MainRoom, "", RetentionDays, 0, "alice", Start, None))
    _ = assertEquals(attached.cursor, 0)
    own = attached.participant
    _ = assertEquals(own.participant.handle.text, "alice/api")
    _ = assertEquals((own.participant.owner, own.participant.nick, own.participant.kind), ("alice", "api", ParticipantKind.Agent))
    _ = assertEquals((own.participant.sessionKey, own.participant.agent, own.participant.displayName), (Some("pi:a1"), Some(AgentInfo("", "", "pi", "a1", "", "")), ""))
    _ = assertEquals((own.participant.about, own.participant.accept, own.participant.ackedSeq), ("writes the API", Accept.Room, 0))
    _ = assertEquals((own.presence, own.participant.activity, own.participant.lastSeenAt), (Presence.Online, Activity.Unknown, Some(Start)))
    _ = assertEquals(attached.roster, Vector(own))
    agent <- world.attach(Bob, "claude:b1", "reviewer")
    _ = assertEquals((agent.participant.participant.kind, agent.participant.participant.agent.map(_.harness)), (ParticipantKind.Agent, Some("claude")))
    _ = assertEquals(agent.roster.map(_.participant.handle.text), Vector("alice/api", "bob/reviewer"))
    _ = assertEquals(agent.room.createdBy, "alice")
  } yield () }

  check("attach refuses malformed identifiers and text as invalid and creates nothing") { world =>
    val long = "x" * 201
    val refused = List(
      world.attach(Alice, "pi:a1", "api", room = "Deploy"), world.attach(Alice, "pi:a1", "api", room = ""), world.attach(Alice, "pi:a1", "api", room = "-room"),
      world.attach(Alice, "pi:a1", "api", room = "r" * 64),
      world.attach(Alice, "pi", "api"), world.attach(Alice, "PI:a1", "api"), world.attach(Alice, "pi:a/1", "api"), world.attach(Alice, "pi:" + "s" * 129, "api"),
      world.attach(Alice, "abcdefghijklmnopq:a1", "api"), world.attach(Alice, ":a1", "api"), world.attach(Alice, "pi:", "api"), world.attach(Alice, "pi:a:1", "api"),
      world.attach(Alice, "pi:a1", "Api"), world.attach(Alice, "pi:a1", ""), world.attach(Alice, "pi:a1", "a/b"), world.attach(Alice, "pi:a1", "n" * 33),
      world.attach(Alice, "pi:a1", "api", about = long), world.attach(Alice, "pi:a1", "api", about = "line\nbreak"),
      world.attach(Alice, "pi:a1", "api", topic = Some(long)), world.attach(Alice, "pi:a1", "api", topic = Some("tab\there")))
    refused.traverse_(expectFault(_, FaultCode.Invalid)) *> world.service.rooms(Root).map(rooms => assertEquals(rooms, Vector.empty))
  }

  check("attach accepts the longest identifiers and 200 characters beyond the basic plane") { world =>
    val astral = "\ud83d\udcac" * 200
    val agent = AgentInfo("u" * 64, "h" * 253, "abcdefghijklmnop", "s" * 128, "m" * 200, "e" * 16)
    world.attach(Alice, agent.sessionKey, "n" * 32, room = "r" * 63, about = astral, topic = Some(astral), agent = Some(agent)).map { attached =>
      assertEquals(attached.participant.participant.about, astral)
      assertEquals(attached.participant.participant.agent, Some(agent))
      assertEquals(attached.room.topic, astral)
    }
  }

  check("a nick held by another active session of the same owner is a conflict; another owner may use it; it is free after a detach") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- expectRefusal(world.attach(Alice, "pi:a2", "api"), FaultCode.Conflict, FaultReason.NickTaken)
    other <- world.attach(Bob, "pi:b1", "api")
    _ = assertEquals(other.participant.participant.handle.text, "bob/api")
    _ <- world.detachSession(Alice, "pi:a1")
    second <- world.attach(Alice, "pi:a2", "api")
    _ = assertEquals(second.participant.participant.handle.text, "alice/api")
    _ <- expectRefusal(world.attach(Alice, "pi:a1", "api"), FaultCode.Conflict, FaultReason.NickTaken)
    back <- world.attach(Alice, "pi:a1", "api-old")
    _ = assertEquals(back.participant.presence, Presence.Online)
  } yield () }

  check("re-attach with the same session key replaces nick, about, accept and the agent's self-description and keeps the participant") { world =>
    val before = AgentInfo("alice", "workstation-1.example", "pi", "a1", "anthropic/claude-sonnet-4-5", "medium")
    val after = AgentInfo("", "laptop", "pi", "a1", "openai/gpt-5.1:high@eu+1", "")
    for {
      first <- world.attach(Alice, "pi:a1", "api", about = "one", agent = Some(before))
      _ = assertEquals(first.participant.participant.agent, Some(before))
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      again <- world.attach(Alice, "pi:a1", "backend", about = "two", accept = Accept.Own, agent = Some(after))
      p = again.participant.participant
      _ = assertEquals(p.id, first.participant.participant.id)
      _ = assertEquals((p.nick, p.about, p.accept, p.agent, p.state), ("backend", "two", Accept.Own, Some(after), ParticipantState.Active))
      _ = assertEquals(again.roster.map(v => v.participant.handle.text -> v.participant.agent), Vector("alice/backend" -> Some(after), "bob/reviewer" -> Some(agentOf("pi:b1"))))
      _ <- world.detachSession(Alice, "pi:a1")
      back <- world.attach(Alice, "pi:a1", "backend", agent = Some(before))
      _ = assertEquals(back.participant.participant.agent, Some(before))
      roster <- world.service.roster(Bob, MainRoom)
      _ = assertEquals(roster.participants.map(_.participant.agent), Vector(Some(before), Some(agentOf("pi:b1"))))
    } yield ()
  }

  check("an attach is invalid unless its session key is the agent's harness, a colon and its session id, and each agent value has its shape") { world =>
    val agent = AgentInfo("alice", "host-1.example", "pi", "a1", "anthropic/claude-sonnet-4-5", "high")
    val refused = List(
      "pi:a2" -> agent, "codex:a1" -> agent, "pi:a1" -> agent.copy(harness = "codex"), "pi:a1" -> agent.copy(sessionId = "a2"), "pi:a1:x" -> agent.copy(sessionId = "a1:x"),
      "Pi:a1" -> agent.copy(harness = "Pi"), ":a1" -> agent.copy(harness = ""), ("h" * 17 + ":a1") -> agent.copy(harness = "h" * 17), "pi_x:a1" -> agent.copy(harness = "pi_x"),
      // A harness id may hold digits and hyphens, a session key's prefix letters only: such a session cannot attach.
      "claude-code:a1" -> agent.copy(harness = "claude-code"), "pi2:a1" -> agent.copy(harness = "pi2"),
      "pi:" -> agent.copy(sessionId = ""), ("pi:" + "s" * 129) -> agent.copy(sessionId = "s" * 129), "pi:a 1" -> agent.copy(sessionId = "a 1"),
      "pi:a1" -> agent.copy(username = "u" * 65), "pi:a1" -> agent.copy(username = "al ice"), "pi:a1" -> agent.copy(username = "alice/root"),
      "pi:a1" -> agent.copy(hostname = "h" * 254), "pi:a1" -> agent.copy(hostname = "host_1"), "pi:a1" -> agent.copy(hostname = "host name"),
      "pi:a1" -> agent.copy(model = "m" * 201), "pi:a1" -> agent.copy(model = "model name"), "pi:a1" -> agent.copy(model = "model\nname"),
      "pi:a1" -> agent.copy(effort = "e" * 17), "pi:a1" -> agent.copy(effort = "High"), "pi:a1" -> agent.copy(effort = "very high"))
    for {
      _ <- refused.traverse_((key, reported) => expectFault(world.attach(Alice, key, "api", agent = Some(reported)), FaultCode.Invalid))
      rooms <- world.service.rooms(Root)
      _ = assertEquals(rooms, Vector.empty)
      accepted <- List(agent, agent.copy(username = "a.b_c@d-e"), agent.copy(hostname = ""), agent.copy(model = "a/b:c@d+e_f.g-h"), agent.copy(effort = "x-high"),
        AgentInfo("", "", "pi", "a1", "", "")).traverse(reported => world.attach(Alice, "pi:a1", "api", agent = Some(reported)).map(_.participant.participant.agent -> reported))
      _ = accepted.foreach((stored, reported) => assertEquals(stored, Some(reported)))
    } yield ()
  }

  check("the agent's self-description decides nothing: a session that names another account's user and host is still its owner's") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api", accept = Accept.Own)
    posing <- world.attach(Bob, "pi:b1", "api", agent = Some(AgentInfo("alice", "alice-host", "pi", "b1", "", "")))
    _ = assertEquals((posing.participant.participant.owner, posing.participant.participant.handle.text), ("bob", "bob/api"))
    posted <- world.post(Bob, "pi:b1", "from bob")
    _ = assertEquals(posted.recipients, Vector(RecipientOutlook("alice/api", Outlook.NotAccepting)))
    pulled <- world.pull(Alice, "pi:a1", after = 0)
    _ = assertEquals(pulled.messages, Vector.empty)
    _ <- expectFault(world.detachHandle(Bob, "alice/api"), FaultCode.Forbidden)
  } yield () }

  check("a reattach of an active participant keeps the activity and the acknowledgement its last pull recorded; one that left starts without an activity") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- (1 to 3).toList.traverse_(n => world.post(Alice, "pi:a1", s"message $n"))
    _ <- world.pull(Bob, "pi:b1", after = 2, activity = Activity.BlockedOnUser)
    _ <- world.time.advance(5.seconds)
    active <- world.attach(Bob, "pi:b1", "renamed")
    _ = assertEquals((active.participant.participant.activity, active.participant.participant.ackedSeq, active.cursor), (Activity.BlockedOnUser, 2, 2))
    _ = assertEquals(active.participant.participant.lastSeenAt, Some(Start.plusSeconds(5)))
    row <- world.participant(Alice, "bob/renamed")
    _ = assertEquals(row, active.participant)
    _ <- world.detachSession(Bob, "pi:b1")
    returning <- world.attach(Bob, "pi:b1", "renamed")
    _ = assertEquals((returning.participant.participant.activity, returning.participant.participant.ackedSeq, returning.cursor), (Activity.Unknown, 2, 2))
  } yield () }

  check("the cursor is the room head for a new participant and the acknowledged sequence for a returning one, also after a detach") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.post(Alice, "pi:a1", "one")
    _ <- world.post(Alice, "pi:a1", "two")
    fresh <- world.attach(Bob, "pi:b1", "reviewer")
    _ = assertEquals((fresh.cursor, fresh.participant.participant.ackedSeq), (2, 2))
    _ <- world.post(Alice, "pi:a1", "three")
    _ <- world.post(Alice, "pi:a1", "four")
    _ <- world.pull(Bob, "pi:b1", after = 3)
    _ <- world.post(Alice, "pi:a1", "five")
    active <- world.attach(Bob, "pi:b1", "reviewer")
    _ = assertEquals(active.cursor, 3)
    _ <- world.detachSession(Bob, "pi:b1")
    _ <- world.post(Alice, "pi:a1", "six")
    returning <- world.attach(Bob, "pi:b1", "reviewer")
    _ = assertEquals((returning.cursor, returning.room.lastSeq, returning.participant.presence), (3, 6, Presence.Online))
    missed <- world.pull(Bob, "pi:b1", after = returning.cursor)
    _ = assertEquals(bodies(missed.messages), Vector("four", "five", "six"))
  } yield () }

  check("a topic that differs is set and recorded as one System message Topic of the caller, whose body is the topic; the same topic records nothing") { world => for {
    created <- world.attach(Alice, "pi:a1", "api", topic = Some("release 12"))
    _ = assertEquals((created.room.topic, created.room.lastSeq, created.cursor), ("release 12", 1, 1))
    _ <- world.attach(Bob, "pi:b1", "reviewer", topic = Some("release 12"))
    unchanged <- world.attach(Bob, "pi:b1", "reviewer")
    _ = assertEquals((unchanged.room.topic, unchanged.room.lastSeq), ("release 12", 1))
    changed <- world.attach(Bob, "pi:b1", "reviewer", topic = Some("release 13"))
    _ = assertEquals((changed.room.topic, changed.room.lastSeq), ("release 13", 2))
    cleared <- world.attach(Bob, "pi:b1", "reviewer", topic = Some(""))
    _ = assertEquals((cleared.room.topic, cleared.room.lastSeq), ("", 3))
    all <- world.history(Root)
    _ = assertEquals(all.map(m => (m.seq, m.kind, m.event, m.actor, from(m), m.sender.map(_.kind), m.body, m.to, m.createdAt)), Vector(
      (1, MessageKind.System, Some(SystemEvent.Topic), "alice", Some("alice/api"), Some(ParticipantKind.Agent), "release 12", Vector.empty, Start),
      (2, MessageKind.System, Some(SystemEvent.Topic), "bob", Some("bob/reviewer"), Some(ParticipantKind.Agent), "release 13", Vector.empty, Start),
      (3, MessageKind.System, Some(SystemEvent.Topic), "bob", Some("bob/reviewer"), Some(ParticipantKind.Agent), "", Vector.empty, Start)))
    _ = assertEquals(all.map(_.agent), Vector(Some(agentOf("pi:a1")), Some(agentOf("pi:b1")), Some(agentOf("pi:b1"))))
    listed <- world.service.rooms(Alice)
    _ = assertEquals(listed.map(entry => (entry.room.topic, entry.room.lastSeq)), Vector(("", 3)))
    // The empty topic of a new room is its current one.
    fresh <- world.attach(Carol, "pi:c1", "worker", room = "fresh", topic = Some(""))
    _ = assertEquals((fresh.room.topic, fresh.room.lastSeq, fresh.cursor), ("", 0, 0))
  } yield () }

  check("presence is Online within the presence window, Away after it, Online again after a pull, Left after a detach") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.time.advance(PresenceWindow)
    edge <- world.participant(Alice, "bob/reviewer")
    _ = assertEquals(edge.presence, Presence.Online)
    _ <- world.time.advance(1.milli)
    late <- world.participant(Alice, "bob/reviewer")
    _ = assertEquals((late.presence, late.participant.lastSeenAt), (Presence.Away, Some(Start)))
    attached <- world.attach(Carol, "pi:c1", "worker")
    _ = assertEquals(attached.roster.map(v => v.participant.handle.text -> v.presence),
      Vector("alice/api" -> Presence.Away, "bob/reviewer" -> Presence.Away, "carol/worker" -> Presence.Online))
    _ <- world.pull(Bob, "pi:b1", after = 0, activity = Activity.Busy)
    seen <- world.participant(Alice, "bob/reviewer")
    _ = assertEquals((seen.presence, seen.participant.activity, seen.participant.lastSeenAt), (Presence.Online, Activity.Busy, Some(Start.plusMillis(60001))))
    _ <- world.detachSession(Bob, "pi:b1")
    roster <- world.service.roster(Alice, MainRoom)
    _ = assertEquals(roster.participants.map(v => v.participant.handle.text -> v.presence),
      Vector("alice/api" -> Presence.Away, "carol/worker" -> Presence.Online, "bob/reviewer" -> Presence.Left))
  } yield () }

  check("rooms lists the rooms of the caller's participants, active or left, and every room for an administrator") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api", room = "one")
    _ <- world.attach(Alice, "pi:a1", "api", room = "two")
    _ <- world.attach(Bob, "pi:b1", "reviewer", room = "two")
    _ <- world.attach(Bob, "pi:b1", "reviewer", room = "three")
    _ <- world.detachSession(Alice, "pi:a1", room = "two")
    alice <- world.service.rooms(Alice); bob <- world.service.rooms(Bob); carol <- world.service.rooms(Carol); root <- world.service.rooms(Root)
    rootToken <- world.service.rooms(RootToken)
    _ = assertEquals(alice.map(_.room.id), Vector("one", "two"))
    _ = assertEquals(bob.map(_.room.id), Vector("three", "two"))
    _ = assertEquals(carol.map(_.room.id), Vector.empty)
    _ = assertEquals(root.map(e => e.room.id -> e.member), Vector("one" -> false, "three" -> false, "two" -> false))
    // A token of an administrator's account is an ordinary token.
    _ = assertEquals(rootToken, Vector.empty)
  } yield () }

  check("history and roster are for member accounts and administrators on a browser session; nobody else learns whether a room exists") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.post(Alice, "pi:a1", "hello")
    _ <- world.detachSession(Bob, "pi:b1")
    left <- world.history(Bob)
    _ = assertEquals(bodies(left), Vector("hello"))
    _ <- world.service.roster(Bob, MainRoom)
    admin <- world.history(Root)
    _ = assertEquals(bodies(admin), Vector("hello"))
    _ <- world.service.roster(Root, MainRoom)
    existing <- expectFault(world.history(Carol), FaultCode.NotFound)
    absent <- expectFault(world.history(Carol, room = "nowhere"), FaultCode.NotFound)
    forAdmin <- expectFault(world.history(Root, room = "nowhere"), FaultCode.NotFound)
    _ = assertEquals(Set(existing.message, absent.message, forAdmin.message).size, 1)
    _ <- expectFault(world.history(RootToken), FaultCode.NotFound)
    _ <- expectFault(world.service.roster(RootToken, MainRoom), FaultCode.NotFound)
    rosterExisting <- expectFault(world.service.roster(Carol, MainRoom), FaultCode.NotFound)
    rosterAbsent <- expectFault(world.service.roster(Root, "nowhere"), FaultCode.NotFound)
    _ = assertEquals(rosterExisting.message, rosterAbsent.message)
    _ <- expectFault(world.service.roster(Alice, "No Room"), FaultCode.Invalid)
    rooms <- world.service.rooms(Root)
    _ = assertEquals(rooms.map(_.room.id), Vector(MainRoom))
  } yield () }
}
