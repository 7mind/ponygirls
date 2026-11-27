package blabber.application

import blabber.domain.*
import blabber.support.{ExhaustedStore, World}
import blabber.support.Fixtures.*
import cats.effect.IO
import cats.syntax.all.*

/** Rulings R35 and R36: the order of the refusals of attach and join when several apply to one request, and what a
  * refusal discloses about a room. */
trait RefusalContract { self: ContractBase =>
  private val Full = limits.copy(participantsPerRoom = 2)

  checkWith("attach: a nick held by another session of the account is refused before a full room (R35)", Full) { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    _ <- expectRefusal(world.attach(Alice, "pi:a2", "api"), FaultCode.Conflict, FaultReason.NickTaken)
    _ <- expectRefusal(world.attach(Alice, "pi:a2", "other"), FaultCode.Conflict, FaultReason.RoomFull)
  } yield () }

  checkWith("attach and join: a full room is refused before an exhausted sequence, a taken nick before both (R35)", Full) { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.attach(Bob, "pi:b1", "reviewer")
    exhausted <- World.create(new ExhaustedStore(world.store), Full)
    _ <- expectRefusal(exhausted.attach(Carol, "pi:c1", "worker", topic = Some("new topic")), FaultCode.Conflict, FaultReason.RoomFull)
    _ <- expectRefusal(exhausted.join(CarolPerson, topic = Some("new topic")), FaultCode.Conflict, FaultReason.RoomFull)
    _ <- expectRefusal(exhausted.attach(Alice, "pi:a2", "api", topic = Some("new topic")), FaultCode.Conflict, FaultReason.NickTaken)
    _ <- world.detachSession(Bob, "pi:b1")
    _ <- expectRefusal(exhausted.attach(Alice, "pi:a2", "api", topic = Some("new topic")), FaultCode.Conflict, FaultReason.NickTaken)
    _ <- expectRefusal(exhausted.attach(Carol, "pi:c1", "worker", topic = Some("new topic")), FaultCode.Conflict, FaultReason.SequenceExhausted)
  } yield () }

  check("attach and join: the credential, then the request's syntax, then an archived room, before an exhausted sequence (R35)") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api")
    _ <- world.archive(Root, true)
    exhausted <- World.create(new ExhaustedStore(world.store), limits)
    _ <- expectRefusal(exhausted.attach(Carol, "pi:c1", "worker", topic = Some("new topic")), FaultCode.Conflict, FaultReason.RoomArchived)
    _ <- expectRefusal(exhausted.join(CarolPerson, topic = Some("new topic")), FaultCode.Conflict, FaultReason.RoomArchived)
    _ <- expectFault(world.attach(Carol, "pi:c1", "worker", topic = Some("tab\there")), FaultCode.Invalid)
    _ <- expectFault(world.join(CarolPerson, about = "tab\there"), FaultCode.Invalid)
    _ <- expectFault(world.attach(CarolPerson, "pi:c1", "worker", topic = Some("tab\there")), FaultCode.Forbidden)
    _ <- expectFault(world.join(Carol), FaultCode.Forbidden)
  } yield () }

  check("attach and join tell a newcomer that a room is archived; a refusal tells nothing else (R36)") { world => for {
    _ <- world.attach(Alice, "pi:a1", "api", topic = Some("a topic"))
    _ <- world.archive(Root, true)
    refused <- List(world.attach(Carol, "pi:c1", "worker").void, world.join(CarolPerson).void)
      .traverse(expectRefusal(_, FaultCode.Conflict, FaultReason.RoomArchived))
    _ = assertEquals(refused.map(_.message).distinct, List("room is archived"))
  } yield () }

  check("post, pull, say, read-mark, history and roster without a participant record: an absent, an open and an archived room answer alike (R36)") { world =>
    val (absent, open, archived) = ("absent-room", "open-room", "archived-room")
    def answers(room: String): IO[List[(FaultCode, String, Option[FaultReason])]] = List(
      world.post(Bob, "pi:b1", "hello", room = room).void,
      world.pull(Bob, "pi:b1", after = 0, room = room).void,
      world.say(BobPerson, "hello", room = room).void,
      world.service.markRead(BobPerson, MarkRead(room, 1)).void,
      world.read(Bob, room = room).void,
      world.read(BobPerson, room = room).void,
      world.service.roster(Bob, room).void,
      world.service.roster(BobPerson, room).void
    ).traverse(_.attempt.map {
      case Left(fault: Fault) => (fault.code, fault.message, fault.reason)
      case other => fail(s"expected a refusal in $room, got $other")
    })
    for {
      _ <- List(open, archived).traverse_(room => world.attach(Alice, "pi:a1", "api", room = room, topic = Some("a topic")) *> world.join(AlicePerson, room = room))
      _ <- world.post(Alice, "pi:a1", "something to see", room = archived)
      _ <- world.archive(Root, true, room = archived)
      results <- List(absent, open, archived).traverse(answers)
      _ = assertEquals(results(1), results.head)
      _ = assertEquals(results(2), results.head)
      _ = assertEquals(results.head.map(r => (r._1, r._3)),
        List.fill(4)((FaultCode.Forbidden, None)) ++ List.fill(4)((FaultCode.NotFound, None)))
    } yield ()
  }
}
