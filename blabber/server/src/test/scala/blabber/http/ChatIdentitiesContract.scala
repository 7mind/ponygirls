package blabber.http

import blabber.domain.*
import blabber.storage.{ChatTransaction, NewParticipant}
import blabber.support.{ChatSuite, Fixtures}
import cats.effect.IO
import cats.syntax.all.*
import scala.concurrent.duration.*

/** The identities chat data retains (design 4.7): an account id that a room, a participant, a message or a recipient
  * row names is the name of a principal, which no new imperative account may take. The function behind the account
  * storage's `history` is the storage composition's own (`blabber.storage.BlabberStorage.accounts`); it is asked through
  * the account plane, by a sign-up under the name, on the in-memory composition and on PostgreSQL. Chat data that names
  * an id nobody was ever installed under is made through the chat store. */
abstract class ChatIdentitiesContract(leg: StorageLeg) extends ChatSuite {
  /** The bound of a case is the leg's (owner decision Q297). */
  override protected def bound: scala.concurrent.duration.FiniteDuration = leg.bound
  private def check(name: String)(body: Routes => IO[Unit]): Unit =
    test(s"$name [${leg.label}]") { run(leg.backend.flatMap(Routes.create(Fixtures.limits, identity, Fixtures.live, _, told = true)).use(body)) }

  /** With imperative accounts and sign-up on: a name is taken or free at once. */
  private def signingUp(routes: Routes): IO[Unit] =
    routes.reload(Accounts.imperative(Accounts.config(Accounts.users))).map(result => assert(result.isRight, "the configuration with imperative accounts is installed"))
  /** What a sign-up under each name answers: its status and code, each from a client address of its own. */
  private def signUps(routes: Routes, names: Vector[String]): IO[Vector[(String, Int, Option[String])]] =
    names.zipWithIndex.traverse((name, at) => routes.signUp(name, s"198.51.100.${at + 1}").map(reply => (name, reply.status, reply.code)))
  private def taken(name: String): (String, Int, Option[String]) = (name, 409, Some("username-unavailable"))
  private def free(name: String): (String, Int, Option[String]) = (name, 200, None)

  private val At = Fixtures.Start
  /** An agent session of `owner` in `room`, as the chat store keeps one. */
  private def session(unit: ChatTransaction, room: String, owner: String, key: String): Participant =
    unit.insertParticipant(NewParticipant(room, owner, key.replace(':', '-'), ParticipantKind.Agent, "", Some(Fixtures.agentOf(key)), Some(key), "", Accept.Room, 0, None, At))
  /** The next message of `room`: posted by `actor` through the session `through`, to `to` when it is direct; its
    * post reported the outlooks of `reported`, each a handle. */
  private def message(unit: ChatTransaction, room: String, actor: String, through: Participant, to: Vector[Recipient], reported: Vector[String] = Vector.empty): Unit = {
    val seq = unit.lockRoom(room).getOrElse(fail(s"no room $room")).lastSeq + 1
    unit.appendMessage(Message(room, seq, MessageKind.Chat, actor, Some(Sender(through.id, through.handle.text, ParticipantKind.Agent)), through.agent, None, to,
      s"message $seq", None, At), None, reported.map(RecipientOutlook(_, Outlook.Unknown)))
  }

  check("each of the six places retains the id: a sign-up under the name of a room's creator, of who archived a room, of a participant's owner, of a message's account, of a direct message's recipient and of the owner of a handle among a post's outlooks is username-unavailable; a name that chat data does not hold signs up") { routes =>
    for {
      _ <- signingUp(routes)
      // Each name in exactly one place; every other column of these rows names Alice.
      _ <- routes.storage.chat.transaction { unit =>
        unit.lockOrCreateRoom("r-created", 30, "creator1", At)
        unit.lockOrCreateRoom("r-archived", 30, "alice", At)
        unit.setArchived("r-archived", Some(Archive(At, "archiver1")))
        unit.lockOrCreateRoom("r-chat", 30, "alice", At)
        session(unit, "r-chat", "owner1", "pi:o1")
        val alice = session(unit, "r-chat", "alice", "pi:a1")
        message(unit, "r-chat", "sender1", alice, Vector.empty)
        message(unit, "r-chat", "alice", alice, Vector(Recipient(alice.id, "recipient1", "recipient1/told")))
        message(unit, "r-chat", "alice", alice, Vector.empty, Vector("reported1/away"))
      }
      answers <- signUps(routes, Vector("creator1", "archiver1", "owner1", "sender1", "recipient1", "reported1", "nobody1"))
      _ = assertEquals(answers, Vector(taken("creator1"), taken("archiver1"), taken("owner1"), taken("sender1"), taken("recipient1"), taken("reported1"), free("nobody1")))
    } yield ()
  }

  /** A room of one day's retention that names `creator` as its creator, `owner` as the owner of a session, `sender` as
    * the account of a message and `recipient` as the recipient of a direct one; then two retention passes of the
    * service, each after the retention's time: the first deletes the messages and marks the session as left, the
    * second deletes the session. The room stays. */
  private def retained(routes: Routes, room: String, creator: String, owner: String, sender: String, recipient: String): IO[Unit] = for {
    _ <- routes.storage.chat.transaction { unit =>
      unit.lockOrCreateRoom(room, 1, creator, At)
      val through = session(unit, room, owner, "pi:o2")
      message(unit, room, sender, through, Vector.empty)
      message(unit, room, sender, through, Vector(Recipient(through.id, recipient, s"$recipient/told")))
    }
    _ <- routes.world.time.advance(2.days)
    first <- routes.world.service.sweep
    _ <- routes.world.time.advance(2.days)
    second <- routes.world.service.sweep
    _ = assertEquals((first.messages, first.absent, second.participants), (2, 1, 1), "retention deleted both messages and the session")
    left <- routes.storage.chat.read(view => (view.room(room).map(_.createdBy), view.participants(room).size, view.chatMessages(room, None, 0, 10).size))
    _ = assertEquals(left, (Some(creator), 0, 0))
  } yield ()

  // The port says that an id is retained at least while a row names it (owner decision Q294), and each store what it
  // does afterwards, which the leg states (`StorageLeg.keepsIdentities`). PostgreSQL and the in-memory composition
  // retain an id exactly while a row names it: this one case, as it always was. A store that records each named
  // account once keeps the id: the same arrangement, with the two refusals of the decision and their remedy.
  if (!leg.keepsIdentities) check("what retention removed is retained no longer: a sign-up under the name of a deleted session's owner, of a deleted message's account and of its recipient succeeds") { routes =>
    for {
      _ <- signingUp(routes)
      _ <- retained(routes, "r-swept", "creator2", "owner2", "sender2", "recipient2")
      answers <- signUps(routes, Vector("owner2", "sender2", "recipient2"))
      _ = assertEquals(answers, Vector(free("owner2"), free("sender2"), free("recipient2")))
    } yield ()
  }
  if (leg.keepsIdentities) check("what retention removed stays retained on a store that keeps every name chat data has held: a sign-up under the name of a deleted session's owner, of a deleted message's account and of its recipient is username-unavailable; declared as an id new to the record, such a name is refused until auth.reinstatedIds lists it") { routes =>
    def declaring(reinstated: Vector[String]) = routes.reload(Accounts.imperative(Accounts.config(
      Accounts.users :+ Accounts.agent("owner2", "Owner Two", Accounts.Unknown, enabled = true), reinstated)))
    for {
      _ <- signingUp(routes)
      _ <- retained(routes, "r-swept", "creator2", "owner2", "sender2", "recipient2")
      answers <- signUps(routes, Vector("owner2", "sender2", "recipient2"))
      _ = assertEquals(answers, Vector(taken("owner2"), taken("sender2"), taken("recipient2")))
      // The decision's second refusal, and the remedy of both: the operator's statement that the same principal returns.
      refused <- declaring(Vector.empty)
      _ = assertEquals(refused.left.toOption.collect { case fault: ConfigFault => fault.message },
        Some("invalid configuration: auth.users (declared ids that were removed or own chat data return only through auth.reinstatedIds: owner2)"))
      before <- routes.storage.declaredIds
      _ = assertEquals(before.get("owner2"), None, "a refused installation records nothing")
      installed <- declaring(Vector("owner2"))
      _ = assert(installed.isRight, "listed in auth.reinstatedIds, the id is installed")
      after <- routes.storage.declaredIds
      _ = assertEquals(after.get("owner2"), Some(false))
    } yield ()
  }

  check("a room's creator, and who archived it, stay retained when retention has emptied the room: a room is never deleted") { routes =>
    for {
      _ <- signingUp(routes)
      _ <- routes.storage.chat.transaction { unit =>
        unit.lockOrCreateRoom("r-swept", 1, "creator3", At)
        unit.setArchived("r-swept", Some(Archive(At, "archiver3")))
      }.void
      _ <- retained(routes, "r-swept", "creator3", "owner3", "sender3", "recipient3")
      answers <- signUps(routes, Vector("creator3", "archiver3"))
      _ = assertEquals(answers, Vector(taken("creator3"), taken("archiver3")))
    } yield ()
  }
}

final class MemoryChatIdentitiesSuite extends ChatIdentitiesContract(MemoryLeg)
final class PostgresChatIdentitiesSuite extends ChatIdentitiesContract(PostgresLeg)
final class ClickHouseChatIdentitiesSuite extends ChatIdentitiesContract(blabber.support.ClickHouseLeg)
