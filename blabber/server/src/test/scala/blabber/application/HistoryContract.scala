package blabber.application

import blabber.domain.*
import blabber.support.Fixtures.*
import cats.effect.IO
import cats.syntax.all.*

trait HistoryContract { self: ContractBase =>
  /** alice/api, bob/reviewer, carol/worker; 1 room, 2 alice to carol, 3 room, 4 alice to carol, 5 alice to carol. */
  private def conversation(world: blabber.support.World): IO[Unit] = for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- world.attach(Carol, "pi:c1", "worker")
    _ <- world.post(Alice, "pi:a1", "1 to the room")
    _ <- world.post(Alice, "pi:a1", "2 to carol", to = Vector("carol/worker"))
    _ <- world.post(Bob, "pi:b1", "3 to the room")
    _ <- world.post(Alice, "pi:a1", "4 to carol", to = Vector("carol/worker"))
    _ <- world.post(Alice, "pi:a1", "5 to carol", to = Vector("carol/worker"))
  } yield ()
  private def page(result: HistoryResult): (Vector[Int], Int, Int) = (seqs(result.messages), result.head, result.next)

  check("history after: the oldest visible messages above it; beyond the limit next is the last returned, otherwise the head, which passes what the reader may not see") { world => for {
    _ <- conversation(world)
    first <- world.read(Bob, after = Some(0), limit = 1)
    second <- world.read(Bob, after = Some(first.next), limit = 1)
    caughtUp <- world.read(Bob, after = Some(second.next), limit = 1)
    _ = assertEquals(List(first, second, caughtUp).map(page), List((Vector(1), 5, 1), (Vector(3), 5, 5), (Vector.empty, 5, 5)))
    whole <- world.read(Carol, after = Some(1), limit = 2)
    rest <- world.read(Carol, after = Some(whole.next), limit = 2)
    exact <- world.read(Carol, after = Some(1), limit = 4)
    _ = assertEquals(List(whole, rest, exact).map(page), List((Vector(2, 3), 5, 3), (Vector(4, 5), 5, 5), (Vector(2, 3, 4, 5), 5, 5)))
    beyond <- world.read(Bob, after = Some(9))
    _ = assertEquals(page(beyond), (Vector.empty, 5, 5))
  } yield () }

  check("history newest and before: next equals the head; at most one of before and after; after is not negative") { world => for {
    _ <- conversation(world)
    newest <- world.read(Bob, limit = 1)
    below <- world.read(Bob, before = Some(3), limit = 5)
    _ = assertEquals((page(newest), page(below)), ((Vector(3), 5, 5), (Vector(1), 5, 5)))
    _ <- List(world.read(Bob, before = Some(3), after = Some(1)), world.read(Bob, after = Some(-1))).traverse_(expectFault(_, FaultCode.Invalid))
    empty <- world.read(Bob, after = Some(0), room = "quiet").attempt
    _ = assert(empty.left.exists { case fault: Fault => fault.code == FaultCode.NotFound; case _ => false }, empty.toString)
  } yield () }

  check("others' direct messages: only an administrator on a browser session may ask, and the request is applied before paging") { world => for {
    _ <- conversation(world)
    refused <- List(world.read(Alice, othersDirect = true), world.read(AlicePerson, othersDirect = true))
      .traverse(expectFault(_, FaultCode.Forbidden))
    _ = assertEquals(refused.map(_.message).distinct.size, 1)
    // Readability is decided first: a caller who may not read the room learns nothing else about it.
    _ <- world.attach(Alice, "pi:a1", "api", room = "private")
    unreadable <- List(world.read(Bob, othersDirect = true, room = "private"), world.read(BobPerson, othersDirect = true, room = "private"),
      world.read(Bob, othersDirect = true, room = "nowhere"), world.read(Root, othersDirect = true, room = "nowhere"),
      world.read(RootToken, othersDirect = true)).traverse(expectFault(_, FaultCode.NotFound))
    _ = assertEquals(unreadable.map(_.message).distinct, List("no such room"))
    plain <- world.read(Root, limit = 2)
    asked <- world.read(Root, limit = 2, othersDirect = true)
    _ = assertEquals((page(plain), page(asked)), ((Vector(1, 3), 5, 5), (Vector(4, 5), 5, 5)))
    plainForward <- world.read(Root, after = Some(0), limit = 2)
    askedForward <- world.read(Root, after = Some(0), limit = 2, othersDirect = true)
    _ = assertEquals((page(plainForward), page(askedForward)), ((Vector(1, 3), 5, 5), (Vector(1, 2), 5, 2)))
    below <- world.read(Root, before = Some(5), limit = 1, othersDirect = true)
    _ = assertEquals(page(below), (Vector(4), 5, 5))
  } yield () }

  checkWithoutOthersDirect("where the service does not allow it, an administrator's request for others' direct messages is forbidden; without it the administrator reads as before") { world => for {
    _ <- conversation(world)
    refused <- expectFault(world.read(Root, othersDirect = true), FaultCode.Forbidden)
    plain <- world.read(Root)
    _ = assertEquals(page(plain), (Vector(1, 3), 5, 5))
    rooms <- world.service.rooms(Root)
    _ = assertEquals(rooms.map(_.room.id), Vector(MainRoom))
  } yield () }
}
