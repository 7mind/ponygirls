package blabber.storage

import blabber.domain.*
import blabber.retrieval.MessageProjection
import blabber.support.*
import blabber.support.Fixtures.*
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.*

/** What only the in-memory composition promises of its units: its chat unit and its index are one unit of work, whatever
  * the work does with a refusal, and its opening binds each handle to the profile asked for. */
final class MemoryUnitsSuite extends ChatSuite {
  private val Valid = ManifestServer.manifest("checkpoint-1", ManifestServer.NativeDimensions)
  private val Space = Valid.space
  private def opening: (StoreOpening, MemoryBlabberStorage) = {
    val opening = MemoryBlabberStorage.opening(java.time.Clock.systemUTC(), NoAccounts, Projection, IndexingPolicy.defaults)
    val storage = opening.unprofiled.map { case memory: MemoryBlabberStorage => memory; case _ => fail("the in-memory opening builds the in-memory storage") }
    (opening, storage.unsafeRunSync())
  }
  private def history(storage: MemoryBlabberStorage): List[AdoptedManifest] = storage.ledger.unit(_.history(ManifestLedger.MaxHistory))

  test("a refusal of the index that the work of a chat unit catches and goes on from aborts the unit: neither the chat rows nor the index rows written before or after it persist, and the manifest ledger is as it was") {
    val (opened, storage) = opening
    storage.ledger.unit(_.adopt(Valid, ManifestSource.Reported, Start))
    val before = history(storage)
    run(for {
      handle <- opened.profiled(Space, _ => ())
      chat = handle.chat
      alice <- chat.transaction { t =>
        val found = t.lockOrCreateRoom(MainRoom, RetentionDays, "alice", Start)
        t.insertParticipant(NewParticipant(found.id, "alice", "api", ParticipantKind.Agent, "", Some(agentOf("pi:a1")), Some("pi:a1"), "", Accept.Room, found.lastSeq, Some(Start), Start))
      }
      outcome <- chat.transaction { t =>
        val found = t.lockRoom(MainRoom).getOrElse(fail("the room is absent"))
        val message = Message(MainRoom, found.lastSeq + 1, MessageKind.Chat, alice.owner, Some(Sender(alice.id, alice.handle.text, alice.kind)), alice.agent, None, Vector.empty, "harbour one", None, Start)
        t.appendMessage(message, Some("request-1"), Vector.empty)
        val source = MessageProjection.of(Projection, found, message)
        t.indexSource(source)
        try t.indexSource(source.copy(id = "")) catch { case _: RetrievalError => () }
        "returned"
      }.attempt
      _ = assert(outcome.left.exists(_.isInstanceOf[RetrievalError]), outcome.toString)
      state <- chat.read { t =>
        (t.room(MainRoom).map(_.lastSeq), t.searchIndex(RetrievalQuery(Principals.one(blabber.retrieval.Labels.room(MainRoom)), "harbour", RetrievalMode.Lexical, Vector.empty, true, 0, 10,
          EpochSeconds.fromInstant(Start)), None).total)
      }
      _ = assertEquals((state, history(storage)), ((Some(0), 0L), before))
    } yield ())
  }

  test("a refusal of the store's own invariants that the work catches, an unknown room above all, aborts the unit as well: neither the chat rows nor the index rows written before it persist, and the ledger is as it was") {
    val (opened, storage) = opening
    storage.ledger.unit(_.adopt(Valid, ManifestSource.Reported, Start))
    val before = history(storage)
    run(for {
      handle <- opened.profiled(Space, _ => ())
      chat = handle.chat
      alice <- chat.transaction { t =>
        val found = t.lockOrCreateRoom(MainRoom, RetentionDays, "alice", Start)
        t.insertParticipant(NewParticipant(found.id, "alice", "api", ParticipantKind.Agent, "", Some(agentOf("pi:a1")), Some("pi:a1"), "", Accept.Room, found.lastSeq, Some(Start), Start))
      }
      outcome <- chat.transaction { t =>
        val found = t.lockRoom(MainRoom).getOrElse(fail("the room is absent"))
        val message = Message(MainRoom, found.lastSeq + 1, MessageKind.Chat, alice.owner, Some(Sender(alice.id, alice.handle.text, alice.kind)), alice.agent, None, Vector.empty, "harbour one", None, Start)
        t.appendMessage(message, Some("request-1"), Vector.empty)
        t.indexSource(MessageProjection.of(Projection, found, message))
        try t.appendMessage(message.copy(room = "absent", seq = 1), None, Vector.empty) catch { case _: IllegalStateException => () }
        "returned"
      }.attempt
      _ = assert(outcome.left.exists(_.isInstanceOf[IllegalStateException]), outcome.toString)
      state <- chat.read { t =>
        (t.room(MainRoom).map(_.lastSeq), t.searchIndex(RetrievalQuery(Principals.one(blabber.retrieval.Labels.room(MainRoom)), "harbour", RetrievalMode.Lexical, Vector.empty, true, 0, 10,
          EpochSeconds.fromInstant(Start)), None).total)
      }
      _ = assertEquals((state, history(storage)), ((Some(0), 0L), before))
    } yield ())
  }

  test("a start that its profile is refused in leaves the record of manifests as it was, and the storage of the unprofiled opening has no index for a worker after a profiled one was opened") {
    val (opened, storage) = opening
    val invalid = Space.copy(dimensions = 0)
    run(for {
      refused <- opened.profiled(invalid, _.adopt(Valid, ManifestSource.Reported, Start)).attempt
      _ = assert(refused.isLeft, refused.toString)
      saved <- opened.saved
      _ = assertEquals((saved, history(storage)), (None, Nil))
      profiled <- opened.profiled(Space, _.adopt(Valid, ManifestSource.Reported, Start))
      _ = assert(profiled.index.nonEmpty)
      again <- opened.unprofiled
      savedNow <- opened.saved
    } yield assertEquals((again.index.isEmpty, savedNow.map(_.manifest)), (true, Some(Valid))))
  }
}
