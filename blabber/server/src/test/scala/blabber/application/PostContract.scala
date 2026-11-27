package blabber.application

import blabber.domain.*
import blabber.support.{ExhaustedStore, World}
import blabber.support.Fixtures.*
import cats.effect.IO
import cats.syntax.all.*
import scala.concurrent.duration.*

trait PostContract { self: ContractBase =>
  check("posts get the room head plus one, in order, and the head follows") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    first <- world.post(Alice, "pi:a1", "one")
    second <- world.post(Bob, "pi:b1", "two")
    _ <- world.time.advance(1500.millis)
    third <- world.post(Alice, "pi:a1", "three", to = Vector("bob/reviewer"))
    _ = assertEquals(Vector(first, second, third).map(p => (p.seq, p.createdAt, p.replayed)),
      Vector((1, Start, false), (2, Start, false), (3, Start.plusMillis(1500), false)))
    roster <- world.service.roster(Alice, MainRoom)
    _ = assertEquals(roster.room.lastSeq, 3)
    stored <- world.all()
    _ = assertEquals(stored.map(m => (m.seq, m.kind, m.actor, from(m), m.sender.map(_.kind), m.event, m.to.map(_.handle), m.body, m.replyTo, m.createdAt)), Vector(
      (1, MessageKind.Chat, "alice", Some("alice/api"), Some(ParticipantKind.Agent), None, Vector.empty, "one", None, Start),
      (2, MessageKind.Chat, "bob", Some("bob/reviewer"), Some(ParticipantKind.Agent), None, Vector.empty, "two", None, Start),
      (3, MessageKind.Chat, "alice", Some("alice/api"), Some(ParticipantKind.Agent), None, Vector("bob/reviewer"), "three", None, Start.plusMillis(1500))))
  } yield () }

  check("a message carries its sender's self-description as it was when posted; a later attach changes the participant, not the message") { world =>
    val sonnet = AgentInfo("alice", "host-1.example", "pi", "a1", "anthropic/claude-sonnet-4-5", "medium")
    val opus = sonnet.copy(model = "anthropic/claude-opus-4-5", effort = "high")
    for {
      _ <- world.attach(Alice, "pi:a1", "api", agent = Some(sonnet))
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- world.post(Alice, "pi:a1", "with sonnet")
      _ <- world.post(Alice, "pi:a1", "direct with sonnet", to = Vector("bob/reviewer"))
      _ <- world.attach(Alice, "pi:a1", "api", agent = Some(opus), topic = Some("now with opus"))
      _ <- world.post(Alice, "pi:a1", "with opus")
      _ <- world.post(Bob, "pi:b1", "from bob")
      pulled <- world.pull(Bob, "pi:b1", after = 0)
      _ = assertEquals(pulled.messages.map(m => (m.seq, m.kind, m.agent)),
        Vector((1, MessageKind.Chat, Some(sonnet)), (2, MessageKind.Chat, Some(sonnet)), (3, MessageKind.System, Some(opus)), (4, MessageKind.Chat, Some(opus))))
      history <- world.history(Bob)
      _ = assertEquals(history.map(_.agent), Vector(sonnet, sonnet, opus, opus, agentOf("pi:b1")).map(Some(_)))
      alice <- world.participant(Bob, "alice/api")
      _ = assertEquals(alice.participant.agent, Some(opus))
      afterRestart <- restarted(world)
      again <- afterRestart.read(Root, before = Some(3), othersDirect = true)
      _ = assertEquals(again.messages.map(_.agent), Vector(Some(sonnet), Some(sonnet)))
    } yield ()
  }

  check("a post at the end of the i32 sequence is a conflict and stores nothing; so is a topic change") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.post(Alice, "pi:a1", "one")
    exhausted <- World.create(new ExhaustedStore(world.store), limits)
    _ <- expectRefusal(exhausted.post(Alice, "pi:a1", "beyond"), FaultCode.Conflict, FaultReason.SequenceExhausted)
    _ <- expectRefusal(exhausted.attach(Alice, "pi:a1", "api", topic = Some("beyond")), FaultCode.Conflict, FaultReason.SequenceExhausted)
    stored <- world.history(Root)
    _ = assertEquals(bodies(stored), Vector("one"))
    next <- world.post(Alice, "pi:a1", "two")
    _ = assertEquals(next.seq, 2)
  } yield () }

  check("the same sender and request id replay the original sequence and time and store no second message") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    original <- world.post(Alice, "pi:a1", "once", requestId = "call-1")
    _ <- world.time.advance(5.seconds)
    replay <- world.post(Alice, "pi:a1", "once", requestId = "call-1")
    _ = assertEquals((replay.seq, replay.createdAt, replay.replayed), (original.seq, Start, true))
    _ = assertEquals(replay.recipients, original.recipients)
    other <- world.post(Bob, "pi:b1", "mine", requestId = "call-1")
    _ = assertEquals((other.seq, other.replayed), (2, false))
    stored <- world.history(Root)
    _ = assertEquals(stored.map(m => (m.seq, m.body)), Vector((1, "once"), (2, "mine")))
    afterRestart <- restarted(world)
    again <- afterRestart.post(Alice, "pi:a1", "once", requestId = "call-1")
    _ = assertEquals((again.seq, again.createdAt, again.replayed), (1, Start, true))
  } yield () }

  check("a replay returns what the post reported, whatever has changed among the recipients since") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.attach(Carol, "pi:c1", "worker")
    _ <- world.pull(Bob, "pi:b1", after = 0, activity = Activity.Busy)
    room <- world.post(Alice, "pi:a1", "to the room", requestId = "room-1")
    direct <- world.post(Alice, "pi:a1", "to two", to = Vector("carol/worker", "bob/reviewer"), requestId = "direct-1")
    _ = assertEquals(room.recipients, Vector(RecipientOutlook("bob/reviewer", Outlook.Busy), RecipientOutlook("carol/worker", Outlook.Unknown)))
    _ = assertEquals(direct.recipients, Vector(RecipientOutlook("carol/worker", Outlook.Unknown), RecipientOutlook("bob/reviewer", Outlook.Busy)))
    // A recipient renames itself and stops accepting, another leaves, a third joins, and everybody goes away.
    _ <- world.attach(Bob, "pi:b1", "renamed", accept = Accept.Own)
    _ <- world.detachSession(Carol, "pi:c1")
    _ <- world.attach(Carol, "pi:c2", "late")
    _ <- world.time.advance(PresenceWindow + 1.second)
    roomReplay <- world.post(Alice, "pi:a1", "to the room", requestId = "room-1")
    directReplay <- world.post(Alice, "pi:a1", "to two", to = Vector("carol/worker", "bob/reviewer"), requestId = "direct-1")
    _ = assertEquals((roomReplay, directReplay), (room.copy(replayed = true), direct.copy(replayed = true)))
    afterRestart <- restarted(world)
    again <- afterRestart.post(Alice, "pi:a1", "to two", to = Vector("carol/worker", "bob/reviewer"), requestId = "direct-1")
    _ = assertEquals(again, direct.copy(replayed = true))
    fresh <- world.post(Alice, "pi:a1", "to the room now", requestId = "room-2")
    _ = assertEquals(fresh.recipients, Vector(RecipientOutlook("bob/renamed", Outlook.NotAccepting), RecipientOutlook("carol/late", Outlook.Away)))
  } yield () }

  checkWith("a replay is neither counted against the rate limit nor refused as a duplicate body", limits.copy(postsPerMinute = 2)) { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.post(Alice, "pi:a1", "once", requestId = "call-1")
    replays <- (1 to 5).toList.traverse(_ => world.post(Alice, "pi:a1", "once", requestId = "call-1"))
    _ = assertEquals(replays.map(r => (r.seq, r.replayed)), List.fill(5)((1, true)))
    second <- world.post(Alice, "pi:a1", "twice", requestId = "call-2")
    _ = assertEquals(second.seq, 2)
    _ <- expectFault(world.post(Alice, "pi:a1", "thrice", requestId = "call-3"), FaultCode.RateLimited)
    limited <- world.post(Alice, "pi:a1", "once", requestId = "call-1")
    _ = assertEquals((limited.seq, limited.replayed), (1, true))
  } yield () }

  check("a request id is 1 to 128 printable ASCII characters") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- List("", "x" * 129, "tab\tid", "caf\u00e9", "line\n").traverse_(id => expectFault(world.post(Alice, "pi:a1", "body " + id.length, requestId = id), FaultCode.Invalid))
    longest <- world.post(Alice, "pi:a1", "longest", requestId = "~" * 128)
    spaced <- world.post(Alice, "pi:a1", "spaced", requestId = "toolu 01/A:b")
    _ = assertEquals((longest.seq, spaced.seq), (1, 2))
  } yield () }

  check("post and pull need the caller's own active participant for the session key in that room") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer", room = "other")
    refusals = List(
      world.post(Bob, "pi:b1", "not attached here"), world.post(Bob, "pi:a1", "alice's key"), world.post(RootToken, "pi:a1", "administrator's token"),
      world.post(Alice, "pi:a2", "another session"), world.post(Alice, "pi:a1", "unknown room", room = "nowhere"),
      world.post(Alice, "pi:a1", "another room", room = "other"))
    faults <- refusals.traverse(expectFault(_, FaultCode.Forbidden))
    _ = assertEquals(faults.map(_.message).distinct.size, 1)
    pulls <- List(world.pull(Bob, "pi:b1", 0), world.pull(Bob, "pi:a1", 0), world.pull(RootToken, "pi:a1", 0), world.pull(Alice, "pi:a2", 0),
      world.pull(Alice, "pi:a1", 0, room = "nowhere"), world.pull(Alice, "pi:a1", 0, waitMs = 1000, room = "nowhere")).traverse(expectFault(_, FaultCode.Forbidden))
    _ = assertEquals((faults ++ pulls).map(_.message).distinct.size, 1)
    _ <- expectFault(world.post(Alice, "bad key", "x"), FaultCode.Invalid)
    _ <- expectFault(world.post(Alice, "pi:a1", "x", room = "Bad Room"), FaultCode.Invalid)
    stored <- world.all()
    _ = assertEquals(stored, Vector.empty)
    idle <- world.signals.rooms
    _ = assertEquals(idle, 0)
  } yield () }

  check("a participant cannot address itself, and a recipient handle must be well formed") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- expectFault(world.post(Alice, "pi:a1", "to me", to = Vector("alice/api")), FaultCode.Invalid)
    _ <- expectFault(world.post(Alice, "pi:a1", "to both", to = Vector("bob/reviewer", "alice/api")), FaultCode.Invalid)
    _ <- List("bob", "bob/", "/reviewer", "bob/reviewer/x", "Bob/reviewer", "").traverse_(h => expectFault(world.post(Alice, "pi:a1", "x", to = Vector(h)), FaultCode.Invalid))
    stored <- world.all()
    _ = assertEquals(stored, Vector.empty)
  } yield () }

  check("replyTo must name a message of the room that the sender's account can see") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.attach(Carol, "pi:c1", "worker")
    _ <- world.attach(Alice, "pi:a1", "api", room = "other")
    _ <- world.post(Alice, "pi:a1", "room message")
    _ <- world.post(Alice, "pi:a1", "for bob", to = Vector("bob/reviewer"))
    _ <- (1 to 5).toList.traverse_(n => world.post(Alice, "pi:a1", s"elsewhere $n", room = "other"))
    toRoom <- world.post(Carol, "pi:c1", "reply to the room message", replyTo = Some(1))
    toDirect <- world.post(Bob, "pi:b1", "reply to my direct message", replyTo = Some(2), to = Vector("alice/api"))
    _ = assertEquals((toRoom.seq, toDirect.seq), (3, 4))
    _ <- expectFault(world.post(Carol, "pi:c1", "reply to a direct message of others", replyTo = Some(2)), FaultCode.Invalid)
    _ <- expectFault(world.post(Carol, "pi:c1", "reply to a message of another room", replyTo = Some(5)), FaultCode.Invalid)
    _ <- expectFault(world.post(Carol, "pi:c1", "reply to zero", replyTo = Some(0)), FaultCode.Invalid)
    stored <- world.all()
    _ = assertEquals(stored.map(m => m.seq -> m.replyTo), Vector(1 -> None, 2 -> None, 3 -> Some(1), 4 -> Some(2)))
    delivered <- world.pull(Alice, "pi:a1", after = 2)
    _ = assertEquals(delivered.messages.map(m => m.seq -> m.replyTo), Vector(3 -> Some(1), 4 -> Some(2)))
  } yield () }

  check("the result lists each addressee of a direct message, and every other active participant for a room message") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.attach(Carol, "pi:c1", "worker")
    _ <- world.attach(Alice, "pi:a2", "second")
    room <- world.post(Alice, "pi:a1", "to the room")
    // A room message reports every other active participant by handle; a direct message its recipients as addressed.
    _ = assertEquals(room.recipients.map(_.handle), Vector("alice/second", "bob/reviewer", "carol/worker"))
    direct <- world.post(Alice, "pi:a1", "to two", to = Vector("carol/worker", "alice/second", "carol/worker"))
    _ = assertEquals(direct.recipients.map(_.handle), Vector("carol/worker", "alice/second"))
    stored <- world.all()
    _ = assertEquals(stored.last.to.map(_.handle), Vector("carol/worker", "alice/second"))
  } yield () }

  check("the outlook is the reported activity of a recipient seen within the presence window, Away after it, NotAccepting for another owner's session that accepts its own") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:busy", "busy")
    _ <- world.attach(Bob, "pi:idle", "idle")
    _ <- world.attach(Bob, "pi:nowake", "nowake")
    _ <- world.attach(Bob, "pi:blocked", "blocked")
    _ <- world.attach(Bob, "pi:unknown", "unknown")
    _ <- world.attach(Bob, "pi:fresh", "fresh")
    _ <- world.attach(Bob, "pi:own", "own", accept = Accept.Own)
    _ <- world.attach(Alice, "pi:mine", "mine", accept = Accept.Own)
    _ <- world.attach(Carol, "pi:away", "away")
    _ <- world.time.advance(PresenceWindow)
    _ <- world.pull(Bob, "pi:busy", 0, activity = Activity.Busy)
    _ <- world.pull(Bob, "pi:idle", 0, activity = Activity.Idle)
    _ <- world.pull(Bob, "pi:nowake", 0, activity = Activity.IdleNoWake)
    _ <- world.pull(Bob, "pi:blocked", 0, activity = Activity.BlockedOnUser)
    _ <- world.pull(Bob, "pi:unknown", 0, activity = Activity.Unknown)
    _ <- world.pull(Bob, "pi:own", 0, activity = Activity.Idle)
    _ <- world.pull(Alice, "pi:mine", 0, activity = Activity.Busy)
    _ <- world.attach(Bob, "pi:fresh", "fresh")
    _ <- world.time.advance(1.milli)
    posted <- world.post(Alice, "pi:a1", "who is there")
    expected = Map("bob/busy" -> Outlook.Busy, "bob/idle" -> Outlook.Idle, "bob/nowake" -> Outlook.IdleNoWake, "bob/blocked" -> Outlook.BlockedOnUser,
      "bob/unknown" -> Outlook.Unknown, "bob/fresh" -> Outlook.Unknown, "bob/own" -> Outlook.NotAccepting, "alice/mine" -> Outlook.Busy,
      "carol/away" -> Outlook.Away)
    _ = assertEquals(posted.recipients.map(r => r.handle -> r.outlook).toMap, expected)
    direct <- world.post(Alice, "pi:a1", "to three", to = Vector("carol/away", "bob/own", "bob/busy"))
    _ = assertEquals(direct.recipients, Vector(RecipientOutlook("carol/away", Outlook.Away), RecipientOutlook("bob/own", Outlook.NotAccepting),
      RecipientOutlook("bob/busy", Outlook.Busy)))
  } yield () }

  check("a reply to a direct message is direct and addressed to its participants' accounts only; a reply to a room or System message may have any audience") { world =>
    val onlyParticipants = "a reply to a direct message can only be addressed to its participants"
    for {
      _ <- world.attach(Alice, "pi:a1", "api", topic = Some("release"))
      _ <- world.attach(Alice, "pi:a2", "second")
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      _ <- world.attach(Bob, "pi:b2", "other")
      _ <- world.attach(Carol, "pi:c1", "worker")
      direct <- world.post(Alice, "pi:a1", "between alice and bob", to = Vector("bob/reviewer"))
      refused <- List(
        world.post(Bob, "pi:b1", "to the room", replyTo = Some(direct.seq)),
        world.post(Bob, "pi:b1", "to carol", to = Vector("carol/worker"), replyTo = Some(direct.seq)),
        world.post(Bob, "pi:b1", "to alice and carol", to = Vector("alice/api", "carol/worker"), replyTo = Some(direct.seq))).traverse(expectRefusal(_, FaultCode.Invalid, FaultReason.ReplyAudience))
      _ = assertEquals(refused.map(_.message).distinct, List(onlyParticipants))
      reply <- world.post(Bob, "pi:b1", "back to alice", to = Vector("alice/api"), replyTo = Some(direct.seq))
      // Other sessions of the parties' accounts are participants of the conversation too.
      across <- world.post(Alice, "pi:a2", "from alice's other session", to = Vector("bob/other"), replyTo = Some(direct.seq))
      carol <- world.history(Carol)
      _ = assert(!seqs(carol).exists(Set(direct.seq, reply.seq, across.seq)), carol.toString)
      room <- world.post(Carol, "pi:c1", "to the room")
      anyAudience <- List(world.post(Bob, "pi:b1", "carol, directly", to = Vector("carol/worker"), replyTo = Some(room.seq)),
        world.post(Bob, "pi:b1", "the room", replyTo = Some(room.seq)), world.post(Carol, "pi:c1", "on the topic", to = Vector("bob/reviewer"), replyTo = Some(1))).sequence
      stored <- world.all()
      _ = assertEquals(stored.map(m => m.seq -> m.replyTo).filter(_._2.nonEmpty),
        Vector(reply.seq -> Some(direct.seq), across.seq -> Some(direct.seq)) ++ anyAudience.map(p => p.seq -> Some(if (p == anyAudience.last) 1 else room.seq)).toVector)
    } yield ()
  }

  check("a replayed reply is not checked again") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    direct <- world.post(Alice, "pi:a1", "between alice and bob", to = Vector("bob/reviewer"))
    reply <- world.post(Bob, "pi:b1", "back", to = Vector("alice/api"), replyTo = Some(direct.seq), requestId = "reply-1")
    // The same request id with another audience: the stored message answers, nothing is checked or stored again.
    replay <- world.post(Bob, "pi:b1", "back", replyTo = Some(direct.seq), requestId = "reply-1")
    _ = assertEquals(replay, reply.copy(replayed = true))
  } yield () }
}
