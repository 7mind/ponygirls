package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesPreparationJournal.*
import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

final class ClickHousePiecesJournalTest extends munit.FunSuite {
  private def uuid(): UUID = UUID.randomUUID()
  private val owner = "a"
  private def binding(origin: Origin, indexed: Option[Indexed], count: Int): Binding =
    Binding(origin, owner, 27L, 15L, "recorded/profile", 4, uuid(), Some(uuid()), count, indexed)

  private def owned(run: (ClickHouseSearchUnits, ClickHouseSearchUnits) => Unit): Unit = ClickHouseFixture { fixture =>
    val config = Fixtures.config()
    val catalog = IndexProfileCatalog.current(config)
    val engine = fixture.engine()
    val storage = fixture.storage(engine, config)
    val units = new ClickHouseSearchUnits(storage, catalog.preferred)
    storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    engine.createTables(units.tables).unsafeRunSync()
    storage.writing(units.initialize)
    run(units, new ClickHouseSearchUnits(fixture.storage(fixture.engine(), config), catalog.preferred))
  }
  private def write[A](units: ClickHouseSearchUnits)(work: (ClickHouseSearchUnits.ArchiveWrite, Journal, RetrievalUnit) => A): A =
    units.writeJoined((view, _, pieces, _) => work(view, ClickHousePiecesJournal.write(view), pieces))
  private def read[A](units: ClickHouseSearchUnits)(work: (ClickHousePiecesJournal.Reading, RetrievalReads) => A): A =
    units.readSnapshot((view, _, pieces, _) => work(ClickHousePiecesJournal.read(view), pieces))
  private def internal(work: => Any): Unit = assertEquals(intercept[DomainError](work).code, "internal")

  test("an independent writer resumes real description, append and seal checkpoints after a caught refusal") { owned { (units, other) =>
    val key = Key(uuid(), uuid())
    val source = key.session.toString
    def chunk(id: String, text: String) = InputChunk(id, text, ChunkProvenance("text", None, None, None))
    val first = chunk("p", "pineapple")
    val last = chunk("q", "quince")
    val progress = StageProgress.append(StageProgress.Empty, first, None)
    val end = StageProgress.append(progress, last, None)
    val pair = SessionProjection.Keys.publishedTag.pair("fruit")
    val (job, run) = (uuid(), uuid())
    def origin(invalidations: Int) = {
      val staged = StoredStaging(job, run, key.candidate, key.session, key.candidate, None, 4, StagedPhase.Pieces, 1, None,
        false, Map.empty, Vector.empty, Vector.empty, 2, false, false, invalidations)
      Origin.Claimed(job, run, 321L, SGenRow.row(staged).body)
    }
    val before = write(units) { (_, journal, index) =>
      val life = index.createIncarnation(source, index.incarnation(source))(true)
      val indexed = Indexed(life, None, ManifestVectorForm.Float32, end.digest, 1, "pair digest", None)
      val a = pending(key, 1, binding(origin(0), Some(indexed), 2))
      val owners = Set(owner)
      val description = index.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(a.version.get, None, owners),
        a.request, ManifestDescription(Vector.empty, Set.empty, true, false, None), indexed.pairCount))
      val pairs = index.appendDescription(description, 0, Vector(pair))
      val stage = index.beginStage(StageSpec(source, life, a.version.get, None, a.authority, LexicalRule.id, ManifestMode.WordsOnly, 2,
        description, owners, Some(owner), None, end.digest, None))(Some(a.authority))
      val checkpoint = a.copy(description = Some(description), stage = Some(stage), pairs = pairs)
      journal.record(checkpoint, None)
      checkpoint
    }
    val token = before.stage.get
    def witness(on: ClickHouseSearchUnits) = read(on)((j, index) => (j.history(key), index.stageStatus(token), index.manifestHead(source)))
    val checkpoint = witness(other)
    assertEquals(checkpoint, (Vector(before), StageStatus(StageProgress.Empty, None, None), None))
    internal(write(units) { (_, journal, index) =>
      val appended = index.stagePart(token, StagePart.Chunks(0, Vector(first), Vector(None)))(Some(before.authority))
      assertEquals(appended, progress)
      internal(journal.record(before.copy(binding = before.binding.copy(origin = origin(1)), appended = appended), None))
    })
    assertEquals(witness(other), checkpoint)
    val appended = write(other) { (_, journal, index) =>
      val resumed = journal.latest(key).get
      val next = resumed.copy(appended = index.stagePart(token, StagePart.Chunks(resumed.appended.next, Vector(first), Vector(None)))(Some(resumed.authority)))
      journal.record(next, None)
      next
    }
    val partial = witness(units)
    assertEquals(partial, (Vector(before.copy(appended = progress)), StageStatus(progress, None, None), None))
    internal(write(other)((_, j, _) => j.record(before, None)))
    assertEquals(witness(units), partial)
    val checking = write(other) { (_, journal, index) =>
      val resumed = journal.latest(key).get
      val done = index.stagePart(token, StagePart.Chunks(resumed.appended.next, Vector(last), Vector(None)))(Some(resumed.authority))
      val verified = index.sealStage(token, done, resumed.checked)(Some(resumed.authority))
      assertEquals(verified, SealProgress(1, false))
      val checkpoint = appended.copy(appended = done, checked = verified.checked)
      journal.record(checkpoint, None)
      checkpoint
    }
    assertEquals(witness(units), (Vector(checking), StageStatus(end, Some(SealProgress(1, false)), None), None))
    val sealedAttempt = write(units) { (_, journal, index) =>
      val resumed = journal.latest(key).get
      val verified = index.sealStage(token, resumed.appended, resumed.checked)(Some(resumed.authority))
      assert(verified.sealedVersion)
      val checkpoint = resumed.copy(checked = verified.checked, state = State.Sealed)
      journal.record(checkpoint, None)
      checkpoint
    }
    val ready = witness(units)
    assertEquals(ready, (Vector(sealedAttempt), StageStatus(end, Some(SealProgress(2, true)), None), None))
    internal(write(other) { (_, journal, index) =>
      val pin = index.installStage(token)(Some(sealedAttempt.authority))
      internal(journal.switched(sealedAttempt, Receipt.Installed(pin.copy(id = "other stage"))))
    })
    assertEquals(witness(units), ready)
    val pin = write(other) { (_, journal, index) =>
      val got = index.installStage(token)(Some(sealedAttempt.authority))
      journal.switched(sealedAttempt, Receipt.Installed(got))
      got
    }
    val (history, _, head) = witness(units)
    assertEquals(history, Vector(sealedAttempt.copy(receipt = Some(Receipt.Installed(pin)))))
    assertEquals(head.map(_.pin), Some(pin))
    read(units) { (_, index) => assertEquals(index.manifestRecords(None, 1).head.description.attributes, Vector(pair)) }
  }}

  test("replacement consumes only its exact anchor; inert ordinals and settled receipts do not spend open places") { owned { (units, other) =>
    val key = Key(uuid(), uuid())
    val life = Incarnation(4L, true)
    val pin = ManifestPin("preceding", "old pin")
    val indexed = Indexed(life, Some(ManifestHead(pin, "original metadata")), ManifestVectorForm.Float32,
      StageProgress.Empty.digest, 7, "pair digest", Some(pin))
    val b = binding(Origin.Claimed(uuid(), uuid(), 9L, "physical revision identity"), Some(indexed), 3)
    val a = pending(key, 1, b)
    val anchor = a.copy(stage = Some(StageToken(SessionProjection.piecesNamespace, key.session.toString, life, a.version.get, "old stage"))).retired(true)
    val marker = pending(key, 2, b).retired(false)
    write(units) { (view, _, _) =>
      // A sweep is out of this unit's scope. Seed the rows it would leave.
      Vector(anchor, marker).foreach { a =>
        val rows = ClickHousePiecesJournalRows
        view.put(rows.row(a))
        rows.lookup(a).foreach(k => view.put(rows.pointer(k, a)))
      }
    }
    val successor = pending(key, 3, b).copy(stage = anchor.stage.map(_.copy(id = "successor")))
    internal(write(units) { (_, journal, _) =>
      assertEquals(journal.latest(key), Some(marker))
      assertEquals(journal.replacement(key, false, a.version.get, life), Some(anchor))
      assertEquals(journal.replacement(key, true, a.version.get, life), None)
      assertEquals(journal.replacement(key, false, a.version.get, life.copy(live = false)), None)
      journal.record(successor.copy(binding = b.copy(origin = Origin.PublishedFill)), Some(anchor))
    })
    assertEquals(read(other)((j, _) => j.history(key)), Vector(marker))
    internal(write(units)((_, j, _) => j.record(successor.copy(number = marker.number), None)))
    val detached = Receipt.NotIndexed(Some(Detached(life, None)), Incarnation(5L, false))
    val unchanged = Receipt.NotIndexed(None, life)
    val omitted = successor.notIndexable(Reason.Piece)
    val fill = pending(key, 4, b.copy(origin = Origin.PublishedFill, indexed = None)).notIndexable(Reason.Count)
    val source = key.session.toString
    internal(write(units) { (_, journal, index) =>
      index.createIncarnation(source, index.incarnation(source))(true)
      journal.record(omitted, Some(anchor))
      internal(journal.switched(omitted, Receipt.NotIndexed(Some(Detached(life, None)), life)))
    })
    read(other) { (journal, index) =>
      assertEquals(journal.history(key), Vector(marker))
      assertEquals(index.incarnation(source), Incarnation.Initial)
    }
    val firstOpen = fill.number + 1
    val lastOpen = firstOpen + AttemptsPerCandidate - 1
    write(units) { (_, journal, _) =>
      journal.record(omitted, Some(anchor))
      journal.switched(omitted, detached)
      assertEquals(journal.replacement(key, false, a.version.get, life), None)
      journal.record(fill, None)
      journal.switched(fill, unchanged)
    }
    for (number <- firstOpen to lastOpen) write(units)((_, j, _) => j.record(pending(key, number, b), None))
    val refused = intercept[StorageFailure](write(units)((_, j, _) => j.record(pending(key, lastOpen + 1, b), None)))
    assertEquals(refused.failureClass, StorageFailureClass.UnitTooLarge)
    read(other) { (j, _) =>
      assertEquals(j.history(key), Vector(omitted.copy(receipt = Some(detached)), fill.copy(receipt = Some(unchanged))) ++
        (firstOpen to lastOpen).map(n => pending(key, n, b)))
      assertEquals(j.latest(key).map(_.number), Some(lastOpen))
    }
  }}
}
