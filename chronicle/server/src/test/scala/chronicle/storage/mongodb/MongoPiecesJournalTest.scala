package chronicle.storage.mongodb

import chronicle.*
import chronicle.PiecesPreparationJournal.*
import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

final class MongoPiecesJournalTest extends munit.FunSuite {
  private def uuid(): UUID = UUID.randomUUID()
  private val owner = "a"
  private def binding(origin: Origin, indexed: Option[Indexed]): Binding =
    Binding(origin, owner, 27L, 15L, "recorded profile", 4, uuid(), Some(uuid()), 1, indexed)

  private def owned(run: (MongoSearchUnits, MongoSearchUnits) => Unit): Unit = MongoFixture { fixture =>
    val config = Fixtures.config()
    val ready = new MongoSearchAdmissionFixture(fixture, (_, _) => ())
    ready.runtime.direct.ensure(MongoPiecesJournalDocs.collection.name, MongoPiecesJournalDocs.collection.indexes)
    val storage = ready.handle(config)
    ready.start(storage, config, _ => ())
    run(ready.search(storage), ready.search(ready.independent(config)))
  }
  private def write[A](units: MongoSearchUnits)(work: (SearchNative.Writing, Journal, RetrievalUnit) => A): A =
    units.writeJoined(MongoSearchUnits.Switches.Facts)((native, _, pieces, _) => work(native, MongoPiecesJournal.write(native), pieces))
  private def read[A](units: MongoSearchUnits)(work: (MongoPiecesJournal.Reading, RetrievalReads) => A): A =
    units.readForFill((native, _, pieces, _) => work(MongoPiecesJournal.read(native), pieces))

  test("a new handle resumes the exact checkpoint; a caught refusal after index mutation rolls both back") { owned { (units, other) =>
    val key = Key(uuid(), uuid())
    val chunk = InputChunk("p", "pineapple", ChunkProvenance("text", None, None, None))
    val progress = StageProgress.append(StageProgress.Empty, chunk, None)
    val before = write(units) { (_, journal, index) =>
      val source = key.session.toString
      val life = index.createIncarnation(source, index.incarnation(source))(true)
      val indexed = Indexed(life, None, ManifestVectorForm.Float32, progress.digest, 0, StageProgress.Empty.digest, None)
      val a = pending(key, 1, binding(Origin.Claimed(uuid(), uuid(), 321L, "exact staged identity"), Some(indexed)))
      val owners = Set(owner)
      val description = index.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(a.version.get, None, owners),
        a.request, ManifestDescription(Vector.empty, Set.empty, true, false, None), 0))
      val stage = index.beginStage(StageSpec(source, life, a.version.get, None, a.authority, LexicalRule.id, ManifestMode.WordsOnly, 1,
        description, owners, Some(owner), None, progress.digest, None))(Some(a.authority))
      val checkpoint = a.copy(description = Some(description), stage = Some(stage))
      journal.record(checkpoint, None)
      checkpoint
    }
    val token = before.stage.get
    def witness(): (Vector[Attempt], StageStatus) = read(other)((journal, index) => (journal.history(key), index.stageStatus(token)))
    val checkpoint = witness()
    assertEquals(checkpoint, (Vector(before), StageStatus(StageProgress.Empty, None, None)))
    val refused = intercept[DomainError] {
      write(units) { (_, journal, index) =>
        val end = index.stagePart(token, StagePart.Chunks(0, Vector(chunk), Vector(None)))(Some(before.authority))
        assertEquals(end, progress)
        // A caller handing over a changed immutable binding is not allowed to publish progress.
        intercept[DomainError](journal.record(before.copy(binding = before.binding.copy(revisionBinding = uuid()), appended = end), None))
      }
    }
    assertEquals(refused.code, "internal")
    assertEquals(witness(), checkpoint)
    write(units) { (_, journal, index) =>
      val resumed = journal.latest(key).get
      val end = index.stagePart(token, StagePart.Chunks(0, Vector(chunk), Vector(None)))(Some(resumed.authority))
      journal.record(resumed.copy(appended = end), None)
    }
    assertEquals(witness(), (Vector(before.copy(appended = progress)), StageStatus(progress, None, None)))
  }}

  test("an inert latest ordains the next number but cannot impersonate a replacement or a switch receipt") { owned { (units, other) =>
    val key = Key(uuid(), uuid())
    val life = Incarnation(4L, true)
    val pin = ManifestPin("preceding", "old pin")
    val indexed = Indexed(life, Some(ManifestHead(pin, "original metadata")), ManifestVectorForm.Float32,
      StageProgress.Empty.digest, 7, "pair digest", Some(pin))
    val b = binding(Origin.Claimed(uuid(), uuid(), 9L, "physical revision identity"), Some(indexed))
    val a = pending(key, 1, b)
    val anchor = a.copy(stage = Some(StageToken(SessionProjection.piecesNamespace, key.session.toString, life, a.version.get, "old stage"))).retired(true)
    val marker = pending(key, 2, b).retired(false)
    write(units) { (native, _, _) =>
      // Future sweep's postcondition, seeded without adding sweep operations to this unit.
      val c = MongoPiecesJournalDocs.collection
      native.admit(2, 2L * c.entries)
      native.in(c.name).insertAll(Vector(anchor, marker).map(MongoPiecesJournalDocs.document))
    }
    val refused = intercept[DomainError] { write(units) { (_, journal, _) =>
      assertEquals(journal.latest(key), Some(marker))
      assertEquals(journal.replacement(key, false, a.version.get, life), Some(anchor))
      assertEquals(journal.replacement(key, true, a.version.get, life), None)
      assertEquals(journal.replacement(key, false, a.version.get, life.copy(live = false)), None)
      journal.record(pending(key, 3, b.copy(origin = Origin.PublishedFill)).copy(stage = anchor.stage.map(_.copy(id = "new stage"))), Some(anchor))
    }}
    assertEquals(refused.code, "internal")
    assertEquals(read(other)((j, _) => j.history(key)), Vector(marker))
    val omission = pending(key, 3, b).notIndexable(Reason.Piece)
    val headless = Receipt.NotIndexed(Some(Detached(life, None)), Incarnation(5L, false))
    val noDetach = Receipt.NotIndexed(None, life)
    val following = pending(key, 4, b).notIndexable(Reason.Piece)
    write(units) { (_, journal, _) =>
      journal.record(omission, None)
      journal.switched(omission, headless)
      journal.record(following, None)
      journal.switched(following, noDetach)
    }
    assertEquals(read(other)((j, _) => j.history(key)), Vector(omission.copy(receipt = Some(headless)), following.copy(receipt = Some(noDetach))))
  }}

  test("open attempts, not settled history, take space in the candidate budget") { owned { (units, other) =>
    val key = Key(uuid(), uuid())
    val b = binding(Origin.PublishedFill, None)
    val settled = pending(key, 1, b).notIndexable(Reason.Count)
    val receipt = Receipt.NotIndexed(None, Incarnation.Initial)
    write(units) { (_, journal, _) =>
      journal.record(settled, None)
      journal.switched(settled, receipt)
      for (number <- 2 to AttemptsPerCandidate + 1) journal.record(pending(key, number, b), None)
      assertEquals(journal.openCount(key), AttemptsPerCandidate)
    }
    val observed = read(other)((j, _) => j.history(key))
    assertEquals(observed.head, settled.copy(receipt = Some(receipt)))
    assertEquals(observed.size, AttemptsPerCandidate + 1)
    val refusal = intercept[StorageFailure] { write(units) { (_, journal, _) =>
      journal.record(pending(key, AttemptsPerCandidate + 2, b), None)
    }}
    assertEquals(refusal.failureClass, StorageFailureClass.UnitTooLarge)
    assertEquals(read(other)((j, _) => j.history(key)), observed)
  }}
}
