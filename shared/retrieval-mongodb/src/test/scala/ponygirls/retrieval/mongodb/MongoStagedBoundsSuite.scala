package ponygirls.retrieval.mongodb

import ponygirls.mongodb.{Doc, ServerSuite}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.provenance
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.storage.{StorageFailure, StorageFailureClass}

final class MongoStagedBoundsSuite extends ServerSuite {
  private val Source = "session"
  private val Version = "revision"
  private val authority = Some(ManifestAuthority("ingest", None))
  private def manifest(namespace: String): MongoRetrieval = new MongoRetrieval(namespace, None, window, None, RetrievalLimits.production, RetrievalLayout.Manifest)
  private val window = CandidatePolicy.candidatesPerLeg
  private def begin(index: RetrievalUnit, chunks: Vector[InputChunk]): StageToken = {
    val incarnation = index.createIncarnation(Source, Incarnation.Initial)(true)
    val expected = chunks.foldLeft(StageProgress.Empty)((progress, chunk) => StageProgress.append(progress, chunk, None))
    val meta = index.beginDescription(DescriptionSpec(Source, incarnation, DescriptionTarget.Install(Version, None, Set.empty), "prepare",
      ManifestDescription(Vector.empty, Set("reader"), true, false, None), 0))
    index.beginStage(StageSpec(Source, incarnation, Version, None, authority.get, LexicalRule.id, ManifestMode.WordsOnly, chunks.size, meta,
      Set.empty, None, None, expected.digest, None))(authority)
  }
  database.test("a staged part accepts exactly its piece bound and refuses the next piece without advancing") { db =>
    val store = db.store()
    MongoRetrieval.prepare(store)
    val index = manifest("part-bound")
    val chunks = Vector.tabulate(StagedView.PageRows + 1)(i => InputChunk(s"chunk-$i", "alpha", provenance))
    val token = store.write(unit => begin(index.on(unit), chunks))
    val rows = () => store.read(unit => (unit.head, index.reads(unit).stageStatus(token)))
    val before = rows()
    val error = intercept[RetrievalError] {
      store.write { unit => index.on(unit).stagePart(token, StagePart.Chunks(0, chunks, Vector.fill(chunks.size)(None)))(authority) }
    }
    assertEquals((error.code, error.reason), ("unavailable", Some(UnavailableReason.CapacityExceeded)))
    assertEquals(rows(), before)
    val bound = chunks.take(StagedView.PageRows)
    val accepted = store.write(unit => index.on(unit).stagePart(token, StagePart.Chunks(0, bound, Vector.fill(bound.size)(None)))(authority))
    assertEquals(accepted.next, StagedView.PageRows)
    assertEquals(rows()._2.appended, accepted)
  }

  database.test("both namespaces reserve their switch beside caller work before the first write") { db =>
    val external = 2L
    val room = 2L * StagedWrites.SwitchDocuments + external
    val store = db.store(ServerSuite.Limits.copy(unitDocuments = room.toInt, unitIndexEntries = room.toInt))
    store.direct.prepare()
    MongoRetrieval.prepare(store)
    store.direct.ensure("caller", Nil)
    val indexes = Vector(manifest("switch-left"), manifest("switch-right"))
    val stages = indexes.map { index =>
      val stage = store.write(unit => begin(index.on(unit), Vector.empty))
      store.write(unit => assert(index.on(unit).sealStage(stage, StageProgress.Empty, 0)(authority).sealedVersion))
      stage
    }
    def held = store.read(unit => (unit.head, indexes.map(_.reads(unit).manifestHead(Source)), unit.in("caller").count(Doc(), None)))
    val before = held
    val error = intercept[StorageFailure] {
      store.write { unit =>
        unit.admit(external + 1L, external)
        MongoRetrieval.joint(unit, indexes) { views =>
          intercept[StorageFailure](views.head.installStage(stages.head)(authority))
          assert(!unit.wrote)
        }
      }
    }
    assertEquals(error.failureClass, StorageFailureClass.UnitTooLarge)
    assertEquals(held, before)
    val afterSwitch = intercept[StorageFailure] {
      store.write { unit =>
        MongoRetrieval.joint(unit, indexes) { views =>
          views.head.installStage(stages.head)(authority)
          assert(unit.wrote)
          unit.admit(external, external + 1L)
        }
      }
    }
    assertEquals(afterSwitch.failureClass, StorageFailureClass.UnitTooLarge)
    assertEquals(held, before)
    store.write { unit =>
      unit.admit(external, external)
      MongoRetrieval.joint(unit, indexes) { views =>
        views.zip(stages).foreach((view, token) => view.installStage(token)(authority))
        unit.in("caller").insertAll(Vector(Doc("_id" -> Doc.text("authority")), Doc("_id" -> Doc.text("projection"))))
        assert(views.forall(_.manifestHead(Source).nonEmpty))
      }
    }
    assertEquals(held._2.map(_.map(_.pin.version)), Vector(Some(Version), Some(Version)))
    assertEquals(held._3, external)
  }
}
