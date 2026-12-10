package ponygirls.retrieval.mongodb

import ponygirls.mongodb.{Doc, ServerSuite}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.{field, profile, provenance, query, vector}
import ponygirls.retrieval.lexical.{LexicalRule, WordCandidates}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*

final class MongoStagedBoundsSuite extends ServerSuite {
  private val Source = "session"
  private val Version = "revision"
  private val authority = Some(ManifestAuthority("ingest", None))
  private def manifest(namespace: String): MongoRetrieval = new MongoRetrieval(namespace, None, window, None, RetrievalLimits.production, RetrievalLayout.Manifest)
  private val window = CandidatePolicy.candidatesPerLeg
  private def begin(index: RetrievalUnit, chunks: Vector[InputChunk], pairs: Vector[ProjectionAttribute], owner: Option[String]): StageToken = {
    val incarnation = index.createIncarnation(Source, Incarnation.Initial)(true)
    val expected = chunks.foldLeft(StageProgress.Empty)((progress, chunk) => StageProgress.append(progress, chunk, None))
    val meta = index.beginDescription(DescriptionSpec(Source, incarnation, DescriptionTarget.Install(Version, None, Set.empty), "prepare",
      ManifestDescription(Vector.empty, Set("reader"), true, false, None), pairs.size))
    if (pairs.nonEmpty) index.appendDescription(meta, 0, pairs)
    index.beginStage(StageSpec(Source, incarnation, Version, None, authority.get, LexicalRule.id, ManifestMode.WordsOnly, chunks.size, meta,
      Set.empty, owner, None, expected.digest, None))(authority)
  }
  database.test("a staged part accepts exactly its piece bound and refuses the next piece without advancing") { db =>
    val store = db.store()
    MongoRetrieval.prepare(store)
    val index = manifest("part-bound")
    val chunks = Vector.tabulate(StagedView.PageRows + 1)(i => InputChunk(s"chunk-$i", "alpha", provenance))
    val token = store.write(unit => begin(index.on(unit), chunks, Vector.empty, None))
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
      val stage = store.write(unit => begin(index.on(unit), Vector.empty, Vector.empty, None))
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
    val standalone = intercept[StorageFailure] {
      store.write { unit =>
        unit.admit(room - StagedWrites.SwitchDocuments + 1L, 0L)
        indexes.head.on(unit).installStage(stages.head)(authority)
      }
    }
    assertEquals(standalone.failureClass, StorageFailureClass.UnitTooLarge)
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
    val installed = held
    store.write { unit =>
      unit.admit(room, room)
      assertEquals(indexes.head.on(unit).installStage(stages.head)(None), installed._2.head.get.pin)
      assert(!unit.wrote)
    }
    assertEquals(held, installed)
  }

  database.test("seal resumes from status after a multi-piece leaf and after a metadata page") { db =>
    val store = db.store()
    MongoRetrieval.prepare(store)
    val index = manifest("seal-status")
    val chunks = Vector.tabulate(4)(i => InputChunk(s"chunk-$i", "alpha", provenance))
    val pairs = Vector("a", "b").map(value => ProjectionAttribute(field, AttributeValue(value)))
    val stage = store.write { unit =>
      val view = index.on(unit)
      val incarnation = view.createIncarnation(Source, Incarnation.Initial)(true)
      val meta = view.beginDescription(DescriptionSpec(Source, incarnation, DescriptionTarget.Install(Version, None, Set.empty), "prepare",
        ManifestDescription(Vector.empty, Set("reader"), true, false, None), pairs.size))
      pairs.zipWithIndex.foreach((pair, offset) => view.appendDescription(meta, offset, Vector(pair)))
      val expected = chunks.foldLeft(StageProgress.Empty)((progress, chunk) => StageProgress.append(progress, chunk, None))
      view.beginStage(StageSpec(Source, incarnation, Version, None, authority.get, LexicalRule.id, ManifestMode.WordsOnly, chunks.size, meta,
        Set.empty, None, None, expected.digest, None))(authority)
    }
    val progress = store.write { unit =>
      val view = index.on(unit)
      view.stagePart(stage, StagePart.Chunks(0, chunks.take(3), Vector.fill(3)(None)))(authority)
      view.stagePart(stage, StagePart.Chunks(3, chunks.drop(3), Vector(None)))(authority)
    }
    def seal(cursor: Int): Unit = store.write { unit => index.on(unit).sealStage(stage, progress, cursor)(authority); () }
    def recovered: SealProgress = store.read(index.reads(_).stageStatus(stage).verification.get)
    seal(0)
    assertEquals(recovered, SealProgress(1, false))
    seal(recovered.checked)
    seal(recovered.checked)
    assertEquals(recovered, SealProgress(3, false))
    seal(recovered.checked)
    assertEquals(recovered, SealProgress(4, true))
    assertEquals(store.write(index.on(_).installStage(stage)(authority)).version, Version)
  }

  database.test("Direct admission facts apply before and after the same namespace binds Manifest") { db =>
    val store = db.store()
    MongoRetrieval.prepare(store)
    val index = manifest("shared-admission")
    val direct = new MongoRetrieval(index.namespace, None, window, None, RetrievalLimits.production)
    val reader = "reader"
    val owner = "owner"
    val group = "group"
    val request = query(RetrievalMode.Lexical).withReader(reader)
    store.write { unit =>
      val view = direct.on(unit)
      view.setAdmissionEnabled(reader, true)
      view.setAdmissionEnabled(owner, true)
      view.setAdmissionMembership(reader, group, true)
      index.on(unit).setAdmissionMembership(owner, group, true)
    }
    assertEquals(store.read(_.in(MongoRetrieval.Layouts).get(MongoRetrieval.ruleDocument(index.ns).getString("_id").getValue)), None)
    val stage = store.write(unit => begin(index.on(unit), Vector.empty, Vector.empty, Some(owner)))
    store.write { unit =>
      val view = index.on(unit)
      assert(view.sealStage(stage, StageProgress.Empty, 0)(authority).sealedVersion)
      view.installStage(stage)(authority)
    }
    assert(store.read(index.reads(_).visible(request, Source)))
    store.write(direct.on(_).setAdmissionMembership(reader, group, false))
    assert(!store.read(index.reads(_).visible(request, Source)))
    store.write(direct.on(_).setAdmissionMembership(reader, group, true))
    assert(store.read(index.reads(_).visible(request, Source)))
    store.write(direct.on(_).setAdmissionEnabled(reader, false))
    assert(!store.read(index.reads(_).visible(request, Source)))
  }

  database.test("values and facets charge just the selected rows without fetching large backing pages") { db =>
    val store = db.store()
    MongoRetrieval.prepare(store)
    val index = new MongoRetrieval("bounded-values", None, window, None, RetrievalLimits.production,
      SearchLimits(SearchLimits.MaxCandidates, 128L * 1024), RetrievalLayout.Manifest)
    val small = AttributeValue("a\n")
    val next = AttributeValue("b")
    val unrelated = AttributeKey.parse("unrelated")
    val pairs = Vector(ProjectionAttribute(field, small), ProjectionAttribute(field, next), ProjectionAttribute(field, AttributeValue("z" * (1024 * 1024))),
      ProjectionAttribute(unrelated, AttributeValue("y" * (1024 * 1024))))
    val stage = store.write(unit => begin(index.on(unit), Vector.empty, pairs, None))
    store.write { unit =>
      val view = index.on(unit)
      assert(view.sealStage(stage, StageProgress.Empty, 0)(authority).sealedVersion)
      view.installStage(stage)(authority)
    }
    val scope = query(RetrievalMode.Lexical).scope.copy(filters = Vector(AttributeFilter.Equal(field, small),
      AttributeFilter.Not(AttributeFilter.Range(unrelated, None, Some(small)))))
    val values = ValuesQuery(scope, ValueCorpus.Heads, field, ValueOrder.ByValue, None, None, 1, ValuesBudget.Unrestricted)
    val refused = new IllegalStateException("budget refusal")
    var charges = Vector.empty[Long]
    def budget(accept: Boolean): ValuesBudget = ValuesBudget.Admitted(15.seconds, bytes => {
      charges :+= bytes
      if (!accept) throw refused
    })
    assert(intercept[IllegalStateException] {
      store.read(index.reads(_).values(values.copy(budget = budget(false))))
    } eq refused)
    assertEquals(store.read(index.reads(_).values(values.copy(budget = budget(true)))), List(ValueCount(small, 1L)))
    val facet = FacetsQuery(scope, ValueCorpus.Publications, Vector(FacetField(2, field, 1)), budget(true))
    assertEquals(store.read(index.reads(_).facets(facet)), List(FacetValueCount(2, 1, small, 1L)))
    assertEquals(charges, Vector(ValueCount.bytes(small, 1L), ValueCount.bytes(small, 1L), FacetValueCount.bytes(2, 1, small, 1L)))
    assertEquals(store.read(index.reads(_).values(values.copy(contains = Some("A")))), List(ValueCount(small, 1L)))
    val after = values.copy(order = ValueOrder.ByCount, after = Some(ValueCursor.ByCount(1L, small)))
    assertEquals(store.read(index.reads(_).values(after)), List(ValueCount(next, 1L)))
    val changed = intercept[RetrievalError] {
      store.write { unit =>
        val view = index.on(unit)
        view.values(values.copy(budget = ValuesBudget.Admitted(15.seconds, _ =>
          view.describe(Source, Version, Vector(ProjectionAttribute(field, next)), Set("reader"), true, false, None))))
      }
    }
    assertEquals(changed.code, "invalid")
    assertEquals(store.read(index.reads(_).values(values)), List(ValueCount(small, 1L)))
  }

  database.test("an unrepresentable Hybrid search window refuses without narrowing T3 rank") { db =>
    val store = db.store()
    MongoRetrieval.prepare(store)
    val edge = Int.MaxValue / 2 + 1
    val index = new MongoRetrieval("wide-window", Some(profile), edge, None, RetrievalLimits.production, RetrievalLayout.Manifest)
    val request = query(RetrievalMode.Hybrid)
    val error = intercept[RetrievalError](store.read(index.reads(_).search(request, Some(vector))))
    assertEquals((error.code, error.reason), ("unavailable", Some(UnavailableReason.CapacityExceeded)))
    val rank = RankRequest(request.scope, request.mode, Some(LexicalRule.compileWeb(request.text)), Vector.empty,
      HybridReach.Embedded, WordCandidates.AllMatches, SemanticWindow.Chunks, RankRequest.SemanticScan.Completed,
      SourceOrder.Encoded, 1, RankPage.WholeWindow, ReadDeadline.StoreDefault)
    assertEquals(store.read(index.reads(_).rank(rank, Some(vector))).rankingLimit, Some(edge.toLong * 2L))
  }
}
