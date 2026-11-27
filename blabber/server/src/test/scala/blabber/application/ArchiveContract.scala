package blabber.application

import blabber.domain.*
import blabber.support.{Announced, StoreUse}
import blabber.support.Fixtures.*
import cats.effect.IO
import cats.syntax.all.*
import scala.concurrent.duration.*

trait ArchiveContract { self: ContractBase =>
  private val Archived = "room is archived"

  check("archive is for an administrator on a browser session; a token of an administrator's account is forbidden; an absent room is not-found") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.join(AlicePerson)
    _ <- List(world.archive(Alice, true), world.archive(AlicePerson, true), world.archive(RootToken, true), world.archive(RootToken, false))
      .traverse_(expectFault(_, FaultCode.Forbidden))
    // Decided before the room is looked at: an absent room and a malformed room id alike.
    _ <- List(world.archive(AlicePerson, true, room = "nowhere"), world.archive(AlicePerson, true, room = "Bad Room"), world.archive(RootToken, true, room = "nowhere"))
      .traverse_(expectFault(_, FaultCode.Forbidden))
    _ <- expectFault(world.archive(Root, true, room = "nowhere"), FaultCode.NotFound)
    _ <- expectFault(world.archive(Root, true, room = "Bad Room"), FaultCode.Invalid)
    roster <- world.service.roster(Root, MainRoom)
    _ = assertEquals((roster.room.archived, roster.room.lastSeq, roster.participants.map(_.presence)), (None, 0, Vector(Presence.Online, Presence.Away)))
  } yield () }

  check("archive detaches every active participant, records a System message Archived of the administrator without a sender, and marks the room") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.join(AlicePerson)
    // An administrator who has joined causes the event as an account, not as its person.
    _ <- world.join(Root)
    _ <- world.post(Alice, "pi:a1", "before")
    _ <- world.time.advance(1.second)
    room <- world.archive(Root, true)
    archivedAt = Start.plusSeconds(1)
    _ = assertEquals((room.archived, room.lastSeq), (Some(Archive(archivedAt, "root")), 2))
    roster <- world.service.roster(Alice, MainRoom)
    _ = assertEquals((roster.room, roster.participants.map(v => v.participant.handle.text -> v.participant.leftAt)), (room,
      Vector("alice/api" -> Some(archivedAt), "alice/human" -> Some(archivedAt), "bob/reviewer" -> Some(archivedAt), "root/human" -> Some(archivedAt))))
    stored <- world.history(Bob)
    _ = assertEquals(stored.map(m => (m.seq, m.kind, m.event, m.actor, m.sender, m.agent, m.to, m.body, m.createdAt)), Vector(
      (1, MessageKind.Chat, None, "alice", Some(Sender(1L, "alice/api", ParticipantKind.Agent)), Some(agentOf("pi:a1")), Vector.empty, "before", Start),
      (2, MessageKind.System, Some(SystemEvent.Archived), "root", None, None, Vector.empty, "", archivedAt)))
    lines <- world.moderated
    _ = assertEquals(lines, Vector(s"moderation action=archive account=root room=$MainRoom"))
  } yield () }

  check("while a room is archived, attach, join, a new post and a new say are conflict; members still read history, roster and the room list") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.join(AlicePerson)
    _ <- world.archive(Root, true)
    refused <- List(world.attach(Alice, "pi:a1", "api").void, world.attach(Bob, "pi:b1", "reviewer").void, world.join(AlicePerson).void, world.join(BobPerson).void,
      world.post(Alice, "pi:a1", "new").void, world.say(AlicePerson, "new").void).traverse(expectRefusal(_, FaultCode.Conflict, FaultReason.RoomArchived))
    _ = assertEquals(refused.map(_.message).distinct, List(Archived))
    // Nobody who is no member learns that the room exists.
    _ <- expectFault(world.post(Bob, "pi:b1", "not a member"), FaultCode.Forbidden)
    _ <- expectFault(world.say(BobPerson, "not a member"), FaultCode.Forbidden)
    _ <- expectFault(world.pull(Alice, "pi:a1", after = 0), FaultCode.Forbidden)
    history <- world.history(Alice)
    roster <- world.service.roster(AlicePerson, MainRoom)
    entry <- world.entry(AlicePerson)
    _ = assertEquals((seqs(history), roster.participants.size, entry.room.archived.map(_.by), entry.reading), (Vector(1), 2, Some("root"), None))
  } yield () }

  check("a post or say stored before the archive is replayed after it, also for a sender the archive detached; the same request never creates a message in an archived room") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.join(AlicePerson)
    posted <- world.post(Alice, "pi:a1", "stored", requestId = "post-1")
    said <- world.say(AlicePerson, "said", requestId = "say-1")
    _ <- world.archive(Root, true)
    postReplay <- world.post(Alice, "pi:a1", "stored", requestId = "post-1")
    sayReplay <- world.say(AlicePerson, "said", requestId = "say-1")
    _ = assertEquals((postReplay, sayReplay), (posted.copy(replayed = true), said.copy(replayed = true)))
    _ <- expectRefusal(world.post(Alice, "pi:a1", "new", requestId = "post-2"), FaultCode.Conflict, FaultReason.RoomArchived)
    _ <- expectRefusal(world.say(AlicePerson, "new", requestId = "say-2"), FaultCode.Conflict, FaultReason.RoomArchived)
    _ <- world.archive(Root, false)
    // Reopened: the request that was refused may be sent again once the session is back, and creates its message now.
    _ <- world.attach(Alice, "pi:a1", "api")
    reopened <- world.post(Alice, "pi:a1", "new", requestId = "post-2")
    stored <- world.all()
    _ = assertEquals(stored.map(m => (m.seq, m.kind, m.event, m.body)), Vector((1, MessageKind.Chat, None, "stored"), (2, MessageKind.Chat, None, "said"),
      (3, MessageKind.System, Some(SystemEvent.Archived), ""), (4, MessageKind.System, Some(SystemEvent.Unarchived), ""), (5, MessageKind.Chat, None, "new")))
    _ = assertEquals((reopened.seq, reopened.replayed), (5, false))
  } yield () }

  check("in an archived room a new post of a sender that left before the archive is conflict, and its stored post is replayed") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    posted <- world.post(Bob, "pi:b1", "stored", requestId = "post-1")
    _ <- world.detachSession(Bob, "pi:b1")
    _ <- expectFault(world.post(Bob, "pi:b1", "while open", requestId = "post-2"), FaultCode.Forbidden)
    _ <- world.archive(Root, true)
    refused <- expectRefusal(world.post(Bob, "pi:b1", "while archived", requestId = "post-3"), FaultCode.Conflict, FaultReason.RoomArchived)
    _ = assertEquals(refused.message, Archived)
    replay <- world.post(Bob, "pi:b1", "stored", requestId = "post-1")
    _ = assertEquals(replay, posted.copy(replayed = true))
  } yield () }

  check("in an archived room a caller without a participant record of its own is forbidden, as in a room that does not exist; one with a record replays first, then conflict") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Carol, "pi:c1", "worker")
    _ <- world.join(AlicePerson)
    posted <- world.post(Alice, "pi:a1", "stored", requestId = "post-1")
    _ <- world.archive(Root, true)
    unknownRoom <- expectFault(world.post(Bob, "pi:b1", "nowhere", room = "nowhere"), FaultCode.Forbidden)
    unknownPerson <- expectFault(world.say(BobPerson, "nowhere", room = "nowhere"), FaultCode.Forbidden)
    // No record for that session key or that person: another session of a member account, another account, a member
    // account without a person.
    posts <- List(world.post(Alice, "pi:a2", "another session"), world.post(Bob, "pi:b1", "another account"))
      .traverse(expectFault(_, FaultCode.Forbidden))
    pulls <- List(world.pull(Alice, "pi:a2", after = 0), world.pull(Bob, "pi:b1", after = 0)).traverse(expectFault(_, FaultCode.Forbidden))
    says <- List(world.say(BobPerson, "another account"), world.say(CarolPerson, "no person")).traverse(expectFault(_, FaultCode.Forbidden))
    marks <- List(world.service.markRead(BobPerson, MarkRead(MainRoom, 1)), world.service.markRead(CarolPerson, MarkRead(MainRoom, 1)))
      .traverse(expectFault(_, FaultCode.Forbidden))
    _ = assertEquals((posts ++ pulls).map(_.message).distinct, List(unknownRoom.message))
    _ = assertEquals((says ++ marks).map(_.message).distinct, List(unknownPerson.message))
    // A record of its own, ended by the archive: the replay comes first, a new message is conflict.
    replay <- world.post(Alice, "pi:a1", "stored", requestId = "post-1")
    _ = assertEquals(replay, posted.copy(replayed = true))
    refused <- List(world.post(Alice, "pi:a1", "new").void, world.say(AlicePerson, "new").void).traverse(expectRefusal(_, FaultCode.Conflict, FaultReason.RoomArchived))
    _ = assertEquals(refused.map(_.message).distinct, List(Archived))
    stored <- world.all()
    _ = assertEquals(stored.map(_.seq), Vector(1, 2))
  } yield () }

  check("a sender removed by an administrator after its post committed gets the stored result on retry, and nothing new") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    posted <- world.post(Alice, "pi:a1", "stored", requestId = "post-1")
    _ <- world.detachHandle(Root, "alice/api")
    replay <- world.post(Alice, "pi:a1", "stored", requestId = "post-1")
    _ = assertEquals(replay, posted.copy(replayed = true))
    _ <- expectFault(world.post(Alice, "pi:a1", "new", requestId = "post-2"), FaultCode.Forbidden)
  } yield () }

  check("archive wakes every waiting pull of the room, which ends forbidden, whether or not the System message is deliverable to it") { world =>
    for {
      _ <- world.attach(Alice, "pi:a1", "api", accept = Accept.Own)
      _ <- world.attach(Bob, "pi:b1", "reviewer")
      before <- world.store.used
      pulls <- List(world.pull(Alice, "pi:a1", after = 0, waitMs = 20000), world.pull(Bob, "pi:b1", after = 0, waitMs = 20000)).traverse(_.start)
      _ <- eventually("both pulls wait")((world.store.used, world.signals.subscribers(MainRoom), world.time.sleepers).mapN((used, subscribers, timers) =>
        used == StoreUse(0, before.ended + 2) && subscribers == 2 && timers.size == 2))
      _ <- world.archive(Root, true)
      outcomes <- pulls.traverse(_.joinWithNever.attempt)
      _ = assertEquals(outcomes.map(_.left.toOption.collect { case fault: Fault => fault.code }), List(Some(FaultCode.Forbidden), Some(FaultCode.Forbidden)))
      now <- world.time.now
      left <- (world.signals.rooms, world.time.sleepers).tupled
      _ = assertEquals((now, left), (Start, (0, Vector.empty)))
    } yield ()
  }

  check("unarchive reopens the room with a System message Unarchived and attaches nobody; sessions attach and people join again") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.join(BobPerson)
    _ <- world.archive(Root, true)
    reopened <- world.archive(Root, false)
    _ = assertEquals((reopened.archived, reopened.lastSeq), (None, 2))
    roster <- world.service.roster(Alice, MainRoom)
    _ = assertEquals(roster.participants.map(_.presence), Vector(Presence.Left, Presence.Left))
    back <- world.attach(Alice, "pi:a1", "api")
    // The returning session resumes from its acknowledged sequence: it is told of the archive and the reopening.
    missed <- world.pull(Alice, "pi:a1", after = back.cursor)
    _ = assertEquals(missed.messages.map(m => (m.event, m.actor, m.sender)), Vector((Some(SystemEvent.Archived), "root", None), (Some(SystemEvent.Unarchived), "root", None)))
    joined <- world.join(BobPerson)
    _ = assertEquals((joined.participant.presence, joined.participant.participant.state), (Presence.Away, ParticipantState.Active))
    lines <- world.moderated
    _ = assertEquals(lines, Vector(s"moderation action=archive account=root room=$MainRoom", s"moderation action=unarchive account=root room=$MainRoom"))
  } yield () }

  check("a person's read mark outlives the archive: no reading in the room list while archived, and a join after the reopening continues from it") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.join(BobPerson)
    _ <- world.post(Alice, "pi:a1", "one")
    _ <- world.post(Alice, "pi:a1", "two")
    _ <- world.service.markRead(BobPerson, MarkRead(MainRoom, 1))
    _ <- world.archive(Root, true)
    archived <- world.entry(BobPerson)
    _ = assertEquals((archived.member, archived.reading), (true, None))
    _ <- world.archive(Root, false)
    back <- world.join(BobPerson)
    _ = assertEquals(back.readSeq, 1)
    reading <- world.entry(BobPerson)
    _ = assertEquals(reading.reading.map(r => (r.readSeq, r.unread, r.unreadDirect)), Some((1, 1, 0)))
  } yield () }

  check("archiving an archived room and unarchiving an open one change nothing and record no System message and no announcement; the calls are logged") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    open <- world.archive(Root, false)
    archived <- world.archive(Root, true)
    _ <- world.time.advance(1.second)
    again <- world.archive(Root, true)
    _ = assertEquals((open.archived, open.lastSeq, again), (None, 0, archived))
    stored <- world.all()
    _ = assertEquals(stored.map(_.event), Vector(Some(SystemEvent.Archived)))
    announced <- world.announced
    _ = assertEquals(announced.map(_.head), Vector(0, 1))
    lines <- world.moderated
    _ = assertEquals(lines, Vector(s"moderation action=unarchive account=root room=$MainRoom", s"moderation action=archive account=root room=$MainRoom",
      s"moderation action=archive account=root room=$MainRoom"))
  } yield () }

  check("every commit that changes a room is announced to the listener with the room and its head; reads and refusals are not") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Alice, "pi:a1", "api", topic = Some("one"))
    _ <- world.post(Alice, "pi:a1", "hello")
    _ <- world.join(BobPerson)
    _ <- world.say(BobPerson, "hi")
    _ <- world.pull(Alice, "pi:a1", after = 0)
    _ <- world.history(Alice)
    _ <- world.service.roster(Alice, MainRoom)
    _ <- world.service.rooms(Alice)
    _ <- world.service.markRead(BobPerson, MarkRead(MainRoom, 3))
    _ <- expectFault(world.post(Bob, "pi:b1", "refused"), FaultCode.Forbidden)
    _ <- world.post(Alice, "pi:a1", "hello again", requestId = "replayed-1")
    _ <- world.post(Alice, "pi:a1", "hello again", requestId = "replayed-1")
    _ <- world.service.leave(BobPerson, MainRoom)
    _ <- world.detachSession(Alice, "pi:a1")
    _ <- world.archive(Root, true)
    _ <- world.archive(Root, true)
    _ <- world.archive(Root, false)
    announced <- world.announced
    _ = assertEquals(announced.map(_.head), Vector(0, 1, 2, 2, 3, 4, 4, 4, 5, 6))
    _ = assertEquals(announced.map(_.room).distinct, Vector(MainRoom))
  } yield () }
}
