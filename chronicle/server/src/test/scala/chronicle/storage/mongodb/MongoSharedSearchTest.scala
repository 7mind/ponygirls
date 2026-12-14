package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.mongodb.Doc

final class MongoSharedSearchTest extends munit.FunSuite {
  private val filter = SearchFilter(None, None, None, None, Nil)
  private val vector = List(1.0, 0.0, 0.0)
  private def started(body: MongoStorage => Unit): Unit = MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    storage.writing { unit =>
      List("a", "b").foreach(owner => Sharing.members.in(unit).insert(Doc("_id" -> Doc.text(owner), "user" -> Doc.text(owner), "group" -> Doc.text("shared"))))
    }
    body(storage)
  }
  private def request(producer: String): IngestRequest = {
    val base = Fixtures.snapshot()
    base.copy(source = base.source.copy(producerSessionId = producer))
  }
  private def published(storage: MongoStorage, owner: String, producer: String): UUID = {
    val id = UUID.randomUUID()
    val piece = IndexedChunk(Chunk(UUID.randomUUID(), id, "needle", "summary", List(producer), Nil, 0.0), vector)
    storage.writing(MongoSearchCorpus.published(_, owner, id, request(producer), UUID.randomUUID(), storage.knownProfiles.head, List(piece)))
    id
  }

  test("a reader's producer name shadows shared sources before the scope is bounded, across search, facets and tags") { started { storage =>
    val shadowed = "shadowed"
    storage.writing { unit =>
      (0 until SessionScopePolicy.resolutionRows).foreach(_ => MongoSearchCorpus.source(unit, "a", UUID.randomUUID(), request(shadowed)))
    }
    val first = published(storage, "b", shadowed)
    val second = published(storage, "a", "second")
    val scope = SessionScope(Nil, List(shadowed, "second"))
    val q = SearchQuery("needle", SearchMode.Lexical, filter, 10, 0)
    assertEquals(storage.search("b", q, scope, None, ReadBudget.unrestricted).hits.map(_.session.id).toSet, Set(first, second))
    assertEquals(storage.facets("b", filter, scope, ReadBudget.unrestricted).tags.map(_.value).toSet, Set(shadowed, "second", "synthetic"))
    assertEquals(storage.tags("b", TagSearchQuery("", filter, None, 10, scope), ReadBudget.unrestricted).map(_.value).toSet, Set(shadowed, "second", "synthetic"))
    val oversized = SessionScope(Nil, List(shadowed))
    assertEquals(intercept[DomainError](storage.search("a", q, oversized, None, ReadBudget.unrestricted)).code, "invalid")
  }}

  test("an eligible shared source with an unknown target refuses semantic and hybrid search outside the scope, even without a publication") { started { storage =>
    val own = published(storage, "a", "own")
    storage.writing { unit =>
      MongoSearchCorpus.source(unit, "b", UUID.randomUUID(), request("shared"))
      Targets.put(unit, "b", OwnerTarget("unregistered", 1L))
    }
    val scope = SessionScope(List(own), Nil)
    def search(mode: SearchMode): SearchResult = storage.search("a", SearchQuery("needle", mode, filter, 10, 0), scope, Some(vector), ReadBudget.unrestricted)
    val modes = List(SearchMode.Semantic, SearchMode.Hybrid)
    modes.foreach(mode => assertEquals(intercept[DomainError](search(mode)).code, "unavailable"))
    published(storage, "b", "published-shared")
    modes.foreach(mode => assertEquals(intercept[DomainError](search(mode)).code, "unavailable"))
    storage.accounts.write(_.accounts.indexing(IndexingService.Chronicle, Fixtures.config().indexingPolicy).setChoice("b", IndexingChoice.Disable))
    modes.foreach(mode => assertEquals(search(mode).hits.map(_.session.id), List(own)))
  }}

  test("the dark assembly refuses bounds that the shared runtime cannot enforce for the joined unit") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val prepared = new MongoSearchAdmissionFixture(fixture, (_, _) => ())
    val storage = prepared.handle(config)
    prepared.start(storage, config, _ => ())
    val current = Limits.production.unit
    for (bounds <- List(current.copy(documents = 2), current.copy(indexEntries = 2))) {
      val smaller = Limits.production.copy(unit = bounds)
      intercept[IllegalArgumentException](prepared.handle(prepared.runtime, config, smaller, UnitSeam.none))
      val legacy = fixture.storage(prepared.runtime, config, smaller, UnitSeam.none)
      assert(legacy.accounts.read(_.enabled("a")))
    }
  }}

  test("the combined native archive, account and Manifest write refuses whole at the first nonfit") {
    import ponygirls.mongodb.MongoStore
    import ponygirls.retrieval.*
    import ponygirls.retrieval.lexical.LexicalRule

    // Exercise both adjacent sizes against the real production document limit, including two planned switches.
    // One source, two account/epoch, two facts, both directions of the named attempt and two reserved switches.
    val lastFit = MongoStore.UnitDocuments - 21
    val firstNonfit = lastFit + 1
    val owner = "a"
    val changed = "c"
    val query = SearchQuery("needle", SearchMode.Lexical, filter, 10, 0)

    enum Work { case NativeOnly, ManifestOnly, Both }
    def scenario(work: Work): Unit = MongoFixture { fixture =>
      val indexing = ponygirls.auth.IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
      val config = Fixtures.config().copy(indexingPolicy = indexing)
      val prepared = new MongoSearchAdmissionFixture(fixture, (_, _) => ())
      val storage = prepared.handle(config)
      prepared.start(storage, config, _ => ())
      val id = published(storage, owner, "joined-boundary")
      val port = prepared.search(storage)
      val (source, revision) = storage.reading { view =>
        val row = Sources.get(view, id).get
        (row, Revisions.revision(Revisions.collection.in(view).get(Revisions.key(id, row.head)).get))
      }
      val name = id.toString
      val version = (source.head + lastFit).toString
      val authority = ManifestAuthority("joined-boundary", None)
      val owners = Set(owner)
      val scope = SessionScope(List(id), Nil)
      def legacy(handle: MongoStorage) = handle.search(owner, query, scope, None, ReadBudget.unrestricted)
      def stage(unit: RetrievalUnit, mode: ManifestMode, values: Option[List[Double]]): StageToken = {
        val incarnation = unit.createIncarnation(name, unit.incarnation(name))(true)
        val description = unit.beginDescription(DescriptionSpec(name, incarnation, DescriptionTarget.Install(version, None, owners),
          name, ManifestDescription(Vector.empty, Set.empty, true, false, None), 0))
        val chunk = InputChunk("one", "needle", ChunkProvenance("text", None, None, None))
        val progress = StageProgress.append(StageProgress.Empty, chunk, values)
        val token = unit.beginStage(StageSpec(name, incarnation, version, None, authority, LexicalRule.id,
          mode, 1, description, owners, Some(owner), None, progress.digest, None))(Some(authority))
        assertEquals(unit.stagePart(token, StagePart.Chunks(0, Vector(chunk), Vector(values)))(Some(authority)), progress)
        StageSeals.finish(unit, token, progress)(Some(authority))
        token
      }
      val (piece, head) = port.writeJoined(MongoSearchUnits.Switches.Facts) { (_, _, pieces, heads) =>
        val profile = port.publicationProfile
        val components = List.tabulate(profile.space.dimensions)(i => if (i == 0) 1d else 0d)
        (stage(pieces, ManifestMode.Vectors(profile, ManifestVectorForm.Float32), Some(components)), stage(heads, ManifestMode.WordsOnly, None))
      }
      val before = legacy(storage)
      assertEquals(before.hits.map(_.session.id), List(id))
      lazy val documents = Vector.tabulate(firstNonfit)(i =>
        Revisions.document(revision.copy(revision = source.head + i + 1, binding = UUID.randomUUID())))
      val cancelledRevision = source.head + firstNonfit + 1
      val cancelled = DomainError("conflict", "cancel the named archive step")
      def disable(account: AccountUnit): Unit = assert(account.updated(changed, account.credential(changed).get, false))
      def appendArchive(view: SearchNative.Writing, count: Int): Unit = {
        view.attempt {
          view.admit(1, Revisions.collection.entries)
          view.in(Revisions.collection.name).insert(Revisions.document(revision.copy(revision = cancelledRevision, binding = UUID.randomUUID())))
          throw cancelled
        } { case `cancelled` => () }
        view.admit(count + 1L, count.toLong * Revisions.collection.entries + Sources.collection.entries)
        view.in(Revisions.collection.name).insertAll(documents.take(count))
        prepared.advanceSource(view, id, source.head + count)
      }
      def writeArchive(view: SearchNative.Writing, account: AccountUnit, count: Int): Unit = {
        appendArchive(view, count)
        disable(account)
      }
      def install(pieces: RetrievalUnit, heads: RetrievalUnit): Unit = {
        pieces.installStage(piece)(Some(authority))
        heads.installStage(head)(Some(authority))
        ()
      }
      def inspect(expectedRevision: Int, installed: Boolean, enabled: Boolean): Unit = {
        val reopened = prepared.independent(config)
        assertEquals(reopened.session(owner, id).revision, expectedRevision)
        prepared.search(reopened).readJoined { (view, account, pieces, heads) =>
          Vector(pieces -> piece, heads -> head).foreach { (index, token) =>
            assertEquals(index.admissionAccounts(None, 20).rows.contains(changed), enabled)
            assertEquals(index.manifestHead(name).map(_.pin), Option.when(installed)(ManifestPin(version, token.id)))
            assertEquals(index.stageStatus(token).installed.nonEmpty, installed)
          }
          assertEquals(account.enabled(changed), enabled)
          assertEquals(view.in(Revisions.collection.name).get(Revisions.key(id, cancelledRevision)), None)
          assertEquals(view.in(Revisions.collection.name).get(Revisions.key(id, source.head + firstNonfit)).nonEmpty,
            expectedRevision == source.head + firstNonfit)
        }
      }
      if (work == Work.Both) {
        var caught = false
        val started = System.nanoTime()
        val load = java.lang.management.ManagementFactory.getOperatingSystemMXBean
        val loadBefore = load.getSystemLoadAverage
        val refused = intercept[ponygirls.storage.StorageFailure] {
          port.writeJoined(MongoSearchUnits.Switches.Pair) { (view, account, pieces, heads) =>
            writeArchive(view, account, firstNonfit)
            try install(pieces, heads) catch { case failure: ponygirls.storage.StorageFailure =>
              assertEquals(failure.failureClass, ponygirls.storage.StorageFailureClass.UnitTooLarge)
              caught = true
            }
          }
        }
        assert(caught)
        assertEquals(refused.failureClass, ponygirls.storage.StorageFailureClass.UnitTooLarge)
        inspect(source.head, installed = false, enabled = true)
        assertEquals(legacy(prepared.independent(config)), before)
        val refusedIn = (System.nanoTime() - started) / 1e9
        // This time both switches and the account change precede the refusal of the caller's own native budget.
        val nativeFailure = scala.util.Try {
          port.writeJoined(MongoSearchUnits.Switches.Pair) { (view, account, pieces, heads) =>
            install(pieces, heads)
            disable(account)
            val refused = intercept[ponygirls.storage.StorageFailure](appendArchive(view, firstNonfit))
            assertEquals(refused.failureClass, ponygirls.storage.StorageFailureClass.UnitTooLarge)
          }
        }
        inspect(source.head, installed = false, enabled = true)
        assertEquals(legacy(prepared.independent(config)), before)
        assertEquals(nativeFailure.failed.toOption.collect { case failure: ponygirls.storage.StorageFailure => failure.failureClass },
          Some(ponygirls.storage.StorageFailureClass.UnitTooLarge))
        val fitStarted = System.nanoTime()
        port.writeJoined(MongoSearchUnits.Switches.Pair) { (view, account, pieces, heads) =>
          writeArchive(view, account, lastFit)
          install(pieces, heads)
        }
        val committedIn = (System.nanoTime() - fitStarted) / 1e9
        inspect(source.head + lastFit, installed = true, enabled = false)
        println(f"MongoDB joined admission: $lastFit%d revision documents fit in $committedIn%.3f s; $firstNonfit%d refused in $refusedIn%.3f s including readback; load $loadBefore%.2f -> ${load.getSystemLoadAverage}%.2f (1 min)")
      } else if (work == Work.NativeOnly) {
        port.writeJoined(MongoSearchUnits.Switches.Facts)((view, account, _, _) => writeArchive(view, account, firstNonfit))
        inspect(source.head + firstNonfit, installed = false, enabled = false)
      } else {
        port.write((_, pieces, heads) => install(pieces, heads))
        inspect(source.head, installed = true, enabled = true)
      }
    }
    scenario(Work.NativeOnly)
    scenario(Work.ManifestOnly)
    scenario(Work.Both)
  }
}
