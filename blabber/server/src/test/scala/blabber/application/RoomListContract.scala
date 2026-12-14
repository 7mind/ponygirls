package blabber.application

import blabber.domain.*
import blabber.storage.Reading
import blabber.support.Fixtures.*
import cats.effect.IO
import cats.syntax.all.*
import scala.concurrent.duration.*

trait RoomListContract { self: ContractBase =>
  check("a member's entry: membership, active people and agents and those online, the newest message it may see, and no reading without a joined person") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.attach(Bob, "pi:b2", "gone")
    _ <- world.detachSession(Bob, "pi:b2")
    _ <- world.join(BobPerson)
    _ <- world.service.shows(BobPerson, MainRoom)
    _ <- world.post(Alice, "pi:a1", "to the room")
    _ <- world.time.advance(1.second)
    _ <- world.post(Alice, "pi:a1", "to bob", to = Vector("bob/reviewer"))
    alice <- world.entry(Alice)
    carol <- world.service.rooms(Carol)
    _ = assertEquals((alice.member, alice.people, alice.agents, alice.peopleOnline, alice.agentsOnline, alice.lastVisibleAt, alice.reading),
      (true, 1, 2, 1, 2, Some(Start.plusSeconds(1)), None))
    _ = assertEquals(carol, Vector.empty)
    _ <- world.attach(Carol, "pi:c1", "worker")
    _ <- world.time.advance(1.second)
    _ <- world.post(Alice, "pi:a1", "to bob again", to = Vector("bob/reviewer"))
    // Carol may not see the direct message: her newest visible message is the room message.
    later <- world.entry(Carol)
    _ = assertEquals(later.lastVisibleAt, Some(Start))
    _ <- world.time.advance(PresenceWindow)
    _ <- world.pull(Bob, "pi:b1", after = 0)
    away <- world.entry(Bob)
    _ = assertEquals((away.people, away.agents, away.peopleOnline, away.agentsOnline), (1, 3, 0, 1))
  } yield () }

  check("a joined person's entry: the read mark, the Chat messages above it that the account may see and the person did not post, and those addressed to the person") { world => for {
    _ <- world.join(AlicePerson)
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.attach(Carol, "pi:c1", "worker")
    _ <- world.post(Bob, "pi:b1", "1 room")
    _ <- world.post(Bob, "pi:b1", "2 bob to carol", to = Vector("carol/worker"))
    _ <- world.post(Bob, "pi:b1", "3 bob to alice in person", to = Vector("alice/human"))
    _ <- world.say(AlicePerson, "4 alice's own")
    _ <- world.post(Alice, "pi:a1", "5 alice's agent to bob", to = Vector("bob/reviewer"))
    _ <- world.attach(Carol, "pi:c1", "worker", topic = Some("6 is a topic"))
    entry <- world.entry(AlicePerson)
    _ = assertEquals((entry.member, entry.reading), (true, Some(Reading(0, 3, 1))))
    // The same account reads the same through a token: a reading belongs to the account's person.
    token <- world.entry(Alice)
    _ = assertEquals(token.reading, Some(Reading(0, 3, 1)))
    _ <- world.service.markRead(AlicePerson, MarkRead(MainRoom, 3))
    marked <- world.entry(AlicePerson)
    _ = assertEquals(marked.reading, Some(Reading(3, 1, 0)))
    others <- List(world.entry(BobPerson), world.entry(Carol)).sequence
    _ = assertEquals(others.map(_.reading), List(None, None))
    _ <- world.service.leave(AlicePerson, MainRoom)
    left <- world.entry(AlicePerson)
    _ = assertEquals((left.member, left.reading), (true, None))
  } yield () }

  check("an administrator's list holds every room, member false where the account has no participant, without others' direct messages") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api", room = "one")
    _ <- world.attach(Bob, "pi:b1", "reviewer", room = "one")
    _ <- world.post(Alice, "pi:a1", "room message", room = "one")
    _ <- world.time.advance(1.second)
    _ <- world.post(Alice, "pi:a1", "direct message", to = Vector("bob/reviewer"), room = "one")
    _ <- world.join(Root, room = "two")
    _ <- world.archive(Root, true, room = "two")
    rooms <- world.service.rooms(Root)
    _ = assertEquals(rooms.map(e => (e.room.id, e.member, e.lastVisibleAt, e.room.archived.map(_.by), e.reading)), Vector(
      ("one", false, Some(Start), None, None), ("two", true, Some(Start.plusSeconds(1)), Some("root"), None)))
    token <- world.service.rooms(RootToken)
    _ = assertEquals(token.map(_.room.id), Vector("two"))
  } yield () }

  checkWith(RoomListContract.UnreadCap, limits.copy(postsPerMinute = 6000)) { world => for {
    _ <- world.join(AlicePerson)
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- (1 to ChatService.UnreadCap + 1).toList.traverse_(n => world.post(Bob, "pi:b1", s"message $n", to = Vector("alice/human")))
    entry <- world.entry(AlicePerson)
    _ = assertEquals(entry.reading, Some(Reading(0, ChatService.UnreadCap, ChatService.UnreadCap)))
    _ <- world.service.markRead(AlicePerson, MarkRead(MainRoom, 2))
    below <- world.entry(AlicePerson)
    _ = assertEquals(below.reading, Some(Reading(2, ChatService.UnreadCap - 1, ChatService.UnreadCap - 1)))
  } yield () }
}

object RoomListContract {
  /** The contract's name of its case of 1 001 posts one after another. A leg that declares a bound of its own for this
    * case names it by this value (`StoreAdapter.bounds`). */
  val UnreadCap = "unread counts stop at 1000"
}
