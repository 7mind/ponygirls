package blabber.storage.mongodb

import blabber.domain.*
import blabber.retrieval.MessageProjection
import blabber.storage.{ChatStore, ChatTransaction, NewParticipant}
import blabber.support.{ChatSuite, NoAccounts}
import blabber.support.Fixtures.*
import cats.effect.IO
import ponygirls.auth.IndexingPolicy
import ponygirls.mongodb.{Doc, MongoFailure, ServerSuite, Stored, TestDatabase}
import ponygirls.retrieval.mongodb.MongoRetrieval
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.util.Try

final class MongoChatInvariantsSuite extends ChatSuite {
  import ChatDocuments.{Layouts, Messages, ParticipantCounter, Participants, Rooms}
  private val LayoutId = "layout"
  private val Policy = IndexingPolicy.defaults
  private def newAgent(owner: String): NewParticipant =
    NewParticipant(MainRoom, owner, "agent", ParticipantKind.Agent, "", Some(agentOf("pi:test")), Some("pi:test"), "", Accept.Room, 0, Some(Start), Start)
  private def attach(store: ChatStore): IO[(Room, Participant)] = store.transaction { tx =>
    val room = tx.lockOrCreateRoom(MainRoom, RetentionDays, "alice", Start)
    room -> tx.insertParticipant(newAgent("alice"))
  }
  private def message(sender: Participant): Message = Message(MainRoom, 1, MessageKind.Chat, sender.owner,
    Some(Sender(sender.id, sender.handle.text, sender.kind)), sender.agent, None, Vector.empty, "harbour", None, Start)
  private def snapshot(db: TestDatabase) = IO.blocking(Vector(Rooms, Participants, Layouts, Messages, MongoRetrieval.Sources, MongoRetrieval.Chunks).map(db.rows))

  test("caught admission refusals for a message, participant or projection still abort the entire writing unit") {
    run(MongoAdapter.database.use { db =>
      MongoAdapter.open(db).use { store =>
        val built = MongoBlabberStorage(store, Projection, None, Policy, NoAccounts)
        for {
          _ <- built.migrate
          (room, alice) <- attach(built.chat)
          before <- snapshot(db)
          posted = message(alice)
          _ <- MongoAdapter.open(db, ServerSuite.Limits.copy(unitDocuments = 2)).use { small =>
            val chat = MongoBlabberStorage(small, Projection, None, Policy, NoAccounts).chat
            def caught(change: ChatTransaction => Unit)(refused: ChatTransaction => Unit): IO[Unit] =
              chat.transaction { tx =>
                change(tx)
                assertEquals(StorageFailure.classOf(Try(refused(tx)).failed.get), Some(StorageFailureClass.UnitTooLarge))
              }.attempt.flatMap { outcome =>
                snapshot(db).map { after =>
                  assertEquals((outcome.left.toOption.flatMap(StorageFailure.classOf), after == before), (Some(StorageFailureClass.UnitTooLarge), true))
                }
              }
            caught(_.setTopic(MainRoom, "not committed"))(_.appendMessage(posted, None, Vector.empty)) *>
              caught(_.setTopic(MainRoom, "not committed"))(tx => { tx.insertParticipant(newAgent("bob")); () }) *>
              caught(_.appendMessage(posted, None, Vector.empty))(_.indexSource(MessageProjection.of(Projection, room, posted)))
          }
          bob <- built.chat.transaction { tx =>
            val bob = tx.insertParticipant(newAgent("bob"))
            tx.appendMessage(posted, None, Vector.empty)
            tx.indexSource(MessageProjection.of(Projection, room, posted))
            bob
          }
          after <- snapshot(db)
          _ = assertEquals(bob.id, alice.id + 1)
          _ = assertEquals(after.map(_.size), Vector(1, 2, 2, 1, 1, 1))
          _ = assertEquals(Stored(Rooms, after.head.head).int("lastSeq"), posted.seq)
        } yield ()
      }
    })
  }

  test("a caught refusal to read a malformed room also aborts a writing unit") {
    run(MongoAdapter.database.use { db => MongoAdapter.open(db).use { store =>
      val built = MongoBlabberStorage(store, Projection, None, Policy, NoAccounts)
      val malformed = "malformed"
      def storedRow(error: Throwable): Boolean = error match {
        case failure: MongoFailure => failure.kind == MongoFailure.Kind.StoredRow
        case _ => false
      }
      for {
        _ <- built.migrate
        (room, _) <- attach(built.chat)
        _ <- IO.blocking(store.write { view => view.admit(1, 1); view.in(Rooms).insert(Doc("_id" -> Doc.text(malformed))) })
        outcome <- built.chat.transaction { tx =>
          tx.setTopic(room.id, "not committed")
          assert(Try(tx.room(malformed)).failed.toOption.exists(storedRow))
        }.attempt
        kept <- built.chat.read(_.room(room.id))
        _ = assertEquals((outcome.left.toOption.exists(storedRow), kept), (true, Some(room)))
      } yield ()
    } })
  }

  test("migrate refuses a lost chat layout and an occupied counter cannot replace an existing participant") {
    run(MongoAdapter.database.use { db => MongoAdapter.open(db).use { store =>
      val built = MongoBlabberStorage(store, Projection, None, Policy, NoAccounts)
      for {
        _ <- built.migrate
        (_, alice) <- attach(built.chat)
        _ <- IO.blocking(store.write { view =>
          view.admit(2, 2)
          view.in(Layouts).delete(LayoutId)
          view.in(Layouts).delete(ParticipantCounter)
        })
        before <- snapshot(db)
        migrated <- built.migrate.attempt
        after <- snapshot(db)
        _ <- IO.blocking(store.write { view =>
          view.admit(2, 2)
          view.in(Layouts).put(Doc("_id" -> Doc.text(LayoutId), "version" -> Doc.int(1)))
          view.in(Layouts).put(Doc("_id" -> Doc.text(ParticipantCounter), "next" -> Doc.long(alice.id)))
        })
        insert <- built.chat.transaction(_.insertParticipant(newAgent("bob"))).attempt
        participants <- built.chat.read(_.participants(MainRoom))
        _ = assertEquals((migrated.left.toOption.map(_.getClass), after == before, insert.isLeft, participants),
          (Some(classOf[ConfigFault]), true, true, Vector(alice)))
      } yield ()
    } })
  }

  test("rejoining a departed agent as a person is refused and does not activate the session") {
    run(MongoAdapter.migrated(Policy, None).use { built => for {
      (_, alice) <- attach(built.chat)
      left = Start.plusSeconds(1)
      _ <- built.chat.transaction(_.leave(alice.id, left))
      outcome <- built.chat.transaction(_.rejoin(alice.id, "", "new about", Start.plusSeconds(2))).attempt
      kept <- built.chat.read(_.participantBySession(MainRoom, alice.owner, "pi:test"))
      _ = assertEquals((outcome.isLeft, kept), (true, Some(alice.copy(state = ParticipantState.Left, leftAt = Some(left)))))
    } yield () })
  }
}
