package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.util.UUID
import ponygirls.retrieval.RetrievalUnit
import PiecesPreparationJournal.{Attempt, Key}

final class ManifestArchiveMongoDoorTest extends munit.FunSuite with ClauseSearchFixtures {
  test("a native publication installed by the jobless fill serves its published witness") { MongoFixture { db =>
    import PiecesPreparationContract.{Marker, Owner, claim as take, request, rows}
    val config = PiecesCarryFixture.config
    val catalog = IndexProfileCatalog.current(config)
    val f = new MongoPiecesFixture.Case(db, config, catalog)
    val source = request(1, None, 0)
    val id = f.archive.ingest(Owner, source).sessionId
    val taken = take(f, config)
    assert(f.withoutPreparation(f.archive.publishProblems(taken, rows(taken, 2, east))))
    val view = f.archive.session(Owner, id).view
    val index = ManifestArchiveMongoDoorAdapter.door(f.archive, config, catalog.preferred)
    val q = card(s"mode:lexical $Marker", limit = 1).copy(sort = ArchiveSort.Title, direction = SortDirection.Asc, preferRelevance = false)
    assertEquals(searched(index, q, Owner).page.rows, Nil)
    assertEquals(PiecesFill.run(id, new MongoPiecesFill(f.archive, catalog, id), RetrievalUnit.MaxManifestPieces),
      PiecesFill.Outcome.Installed)
    val found = searched(index, q, Owner)
    assertEquals((found.page.rows.map(_.head.id), found.page.total), (List(id), 1L))
    assertEquals(row(found, id).matchedView, Some(view))
    val start = source.messages.head.text.indexOf(Marker)
    assertEquals(places(found, id), List(word(view, source.messages.head.id, start, start + Marker.length, Marker)))

    // A worker-installed, earlier sorting head at revision two is the only row on the first page.
    val first = request(1, None, 0)
    val other = f.archive.ingest(Owner, first).sessionId
    val previous = take(f, config)
    assert(f.archive.publishProblems(previous, rows(previous, 2, east)))
    val second = request(2, Some(first.source), 1)
    f.archive.ingest(Owner, second.copy(metadata = second.metadata.copy(title = "aaa")))
    val worker = take(f, config)
    assertEquals((worker.sessionId, worker.revision), (other, 2))
    assert(f.archive.publishProblems(worker, rows(worker, 2, east)))
    val healthy = searched(index, q, Owner)
    assertEquals((healthy.page.rows.map(_.head.id), healthy.page.total, healthy.page.nextCursor.nonEmpty), (List(other), 2L, true))

    def recorded(session: UUID, published: ContentView): Attempt =
      f.joined((journal, _) => journal.latest(Key(session, published.generationId.get)).get)
    val saved = recorded(id, view)
    val unrelated = recorded(other, f.archive.session(Owner, other).view)
    def replace(a: Attempt): Unit = f.archive.writing { unit => MongoPiecesJournalDocs.collection.in(unit).put(MongoPiecesJournalDocs.document(a)) }

    val fixture = new ManifestArchiveMongoFixture(new ContractStore {
      export f.legacyStore.{archive as _, *}
      def archive: MongoStorage = f.archive
    })
    val witnessed = ManifestArchiveMongoMeasurement.door(fixture)
    replace(saved.copy(receipt = unrelated.receipt))
    assertEquals(intercept[DomainError](searched(index, q, Owner)).code, "projection")
    assertEquals(intercept[DomainError](searched(witnessed, q, Owner)).code, "projection")
    assertEquals(fixture.fetchedPieces, Vector.empty)
    replace(saved)
    assertEquals(searched(index, q, Owner), healthy)

    fixture.replaceInstallWithoutReceipt(id)
    assertEquals(intercept[DomainError](searched(index, q, Owner)).code, "projection")
    assertEquals(intercept[DomainError](searched(witnessed, q, Owner)).code, "projection")
    assertEquals(fixture.fetchedPieces, Vector.empty)
  }}

  test("the table and statement cards pin the same published word and continue across an ordinary switch") {
    ManifestArchiveMongoDoorAdapter.store(Fixtures.config()) { s =>
      val old = head("bearing", List("copper latch"))
      val id = publish(s, "a", old, _ => east)
      val pinned = s.archive.session("a", id).view
      val other = publish(s, "a", head("hinge", List("copper bracket")), _ => east)
      val titleOnly = s.archive.ingest("b", head("sandstone", List("unpublished copperplate"))).sessionId
      s.share("b", "a")
      val index = s.archiveIndex
      val q = card("mode:lexical copper", limit = 1).copy(sort = ArchiveSort.Title, direction = SortDirection.Asc, preferRelevance = false)

      def pages(expression: String): List[ArchiveResult] = {
        val asked = q.copy(expression = expression)
        List(listed(index, asked), searched(index, asked).page)
      }
      assertEquals(pages("mode:lexical opper").map(p => (p.rows, p.total)), List.fill(2)((Nil, 0L)))
      assertEquals(pages("mode:lexical copperplate").map(p => (p.rows, p.total)), List.fill(2)((Nil, 0L)))
      assertEquals(pages("mode:lexical sandstones").map(p => p.rows.map(r => (r.head.id, r.publishedView, r.matchedView))),
        List.fill(2)(List((titleOnly, None, Some(ContentView(1, None))))))

      val first = listed(index, q)
      val oldRow = first.rows.head
      assertEquals((first.rows.size, oldRow.head.id, oldRow.head.view, oldRow.publishedView, oldRow.matchedView, first.total),
        (1, id, ContentView(1, None), Some(pinned), Some(pinned), 2L))
      var moved = false
      val budget = ReadBudget.admitted(new ReadAdmission {
        def consume(bytes: Long): Unit = if (!moved) {
          moved = true
          val changed = PublicationFixtures.request(List(Message("new", None, "user", "copper rivet", Some(early), 0)),
            Some(old.source), 1).copy(metadata = old.metadata)
          assertEquals(publish(s, "a", changed, _ => east), id)
        }
      })
      val cards = searched(index, q, budget = budget)
      assert(moved)
      assertEquals(cards.page, first)
      assertEquals(places(cards, id), List(word(pinned, "m0", 0, 6, "copper")))
      val current = s.archive.session("a", id).view
      assertEquals(current.revision, 2)
      val now = searched(index, q)
      assertEquals((row(now, id).head.view, row(now, id).publishedView, row(now, id).matchedView),
        (ContentView(2, None), Some(current), Some(current)))
      assertEquals(places(now, id), List(word(current, "new", 0, 6, "copper")))
      val after = q.copy(cursor = Some(first.nextCursor.getOrElse(fail("missing continuation"))))
      val next = listed(index, after)
      assertEquals((next.rows.map(_.head.id), next.total, next.nextCursor), (List(other), 2L, None))
      assertEquals(searched(index, after).page, next)
    }
  }

  test("the lexical relevance cursor visits both published word matches in order") {
    ManifestArchiveMongoDoorAdapter.store(Fixtures.config()) { s =>
      val older = publish(s, "a", head("bearing", List("copper latch")), _ => east)
      val newer = publish(s, "b", head("hinge", List("copper bracket"), time = Some("2026-02-01T00:00:00Z")), _ => east)
      s.share("b", "a")
      val olderView = s.archive.session("a", older).view
      val newerView = s.archive.session("b", newer).view
      val q = card("mode:lexical copper", limit = 1).copy(sort = ArchiveSort.Title, direction = SortDirection.Asc)

      // One word match each ties by relevance: activity breaks the tie, in the opposite order to the title column.
      def matches(result: ArchiveResult): List[(UUID, Option[ContentView])] =
        result.rows.map(row => row.head.id -> row.matchedView)
      val first = listed(s.archiveIndex, q)
      assertEquals((matches(first), first.total, first.relevanceOrdered), (List(newer -> Option(newerView)), 2L, true))
      val cursor = first.nextCursor.getOrElse(fail("missing continuation"))
      val next = listed(s.archiveIndex, q.copy(cursor = Some(cursor)))
      assertEquals((matches(next), next.total, next.relevanceOrdered, next.nextCursor),
        (List(older -> Option(olderView)), 2L, true, None))
    }
  }

  test("a disabled reader's Archive table and statement cards have no admitted heads") {
    ManifestArchiveMongoDoorAdapter.store(Fixtures.config()) { s =>
      val source = head("bearing", List("copper latch"))
      val id = publish(s, "a", source, _ => east, _ => List("generated"))
      s.share("a", "b")
      val fixture = new ManifestArchiveMongoFixture(s)
      val index = ManifestArchiveMongoMeasurement.door(fixture)
      val fields = card("tag:generated").copy(sort = ArchiveSort.Tags)
      val words = card("mode:lexical copper")
      assertEquals(listed(s.archiveIndex, fields, "b").rows.map(_.head.id), List(id))
      assertEquals(searched(s.archiveIndex, words, "b").page.rows.map(_.head.id), List(id))

      s.disable("b")
      for (q <- List(fields, words)) {
        val table = listed(index, q, "b")
        val cards = searched(index, q, "b")
        assertEquals((table.rows, table.total, table.nextCursor), (Nil, 0L, None))
        assertEquals(cards, ArchiveSearchResult(table, Nil))
      }
      assertEquals(fixture.projection, (0, 0L))
      assertEquals(fixture.observations, Vector.empty)
      assertEquals(fixture.fetchedPieces, Vector.empty)
      assertEquals(s.archiveIndex.producerSessions("b", source.source.producerSessionId, ReadBudget.unrestricted), Nil)
      assertEquals(intercept[DomainError](searched(index, card("mode:semantic copper"), "b")).code, "unauthorized")
    }
  }

  test("a head with maximum-width metadata lists in the table but is refused by the cards source budget") {
    ManifestArchiveMongoDoorAdapter.store(Fixtures.config()) { s =>
      import com.mongodb.client.model.Filters
      import ponygirls.mongodb.Query
      val storage = s.archive.asInstanceOf[MongoStorage]
      val base = head("heavy", List("needle heavy"), time = Some("2026-01-01T00:00:00.123456789Z"))
      val fieldBytes = 8192
      val nul = "\u0000" * fieldBytes
      val control = "\u0001" // Worst-case JSON escaping without NUL in structured fields.
      val identity = control * 256
      val request = base.copy(
        source = SourceIdentity(identity, identity, SourceFormat.Historian, identity, Some(identity)),
        metadata = base.metadata.copy(title = nul, producer = nul, project = Some(nul), gitBranch = Some(nul),
          gitCommit = Some(nul), gitRemote = Some(nul), model = Some(nul), workdir = Some(control * fieldBytes),
          tags = List.fill(32)(control * 128), endedAt = Some("+1000000000-12-31T23:59:59.123456789Z")))
      val result = storage.ingest("a", request)
      val key = Revisions.key(result.sessionId, result.revision)
      val projectedBytes = storage.reading { unit =>
        val row = Revisions.collection.in(unit).first(Query(Filters.eq("_id", key))
          .projected(ContentRows.only("envelope", "last", "messages"))).get
        ContentRows.size(row)
      }
      println(s"MongoDB Archive maximum-width head: $projectedBytes projected BSON bytes")
      val q = card("")
      val table = listed(s.archiveIndex, q)
      assertEquals((table.rows.map(_.head.id), table.total), (List(result.sessionId), 1L))
      val shared = intercept[DomainError](ArchiveSearchPolicy.budget(ReadBudget.unrestricted)
        .admit(ArchiveSearchPolicy.maximumSourceBytes + 1))
      assertEquals(intercept[DomainError](searched(s.archiveIndex, q)), shared)

      // Arrange a revision stored before the ingest field limit; only the native description is widened.
      val beyond = ManifestArchiveMongoStatements.ProjectionBytes + 1L
      storage.writing { unit =>
        val revisions = Revisions.collection.in(unit)
        val stored = Revisions.revision(revisions.first(Query(Filters.eq("_id", key))).get)
        val snapshot = Revisions.request(stored.envelope)
        val extra = "x" * Math.toIntExact(beyond - projectedBytes)
        val oversized = snapshot.copy(metadata = snapshot.metadata.copy(title = snapshot.metadata.title + extra))
        revisions.put(Revisions.document(stored.copy(envelope = Revisions.envelope(oversized))))
      }
      assertEquals(intercept[DomainError](listed(s.archiveIndex, q)).code, "read-budget")
    }
  }

  test("retiring the still-named publication keeps semantic standing but refuses its witness") {
    ManifestArchiveMongoDoorAdapter.store(Fixtures.config()) { s =>
      val storage = s.archive.asInstanceOf[MongoStorage]
      val id = publish(s, "a", head("bearing", List("copper latch")), _ => east)
      val view = s.archive.session("a", id).view
      val q = card("mode:semantic copper")
      val standing = storage.embeddingStanding.visible("a")
      assertEquals(places(searched(s.archiveIndex, q), id), List(piece(view, "m0", 12, "copper")))
      s.retire(view.generationId.get)
      assertEquals(storage.embeddingStanding.visible("a"), standing)
      assertEquals(intercept[DomainError](searched(s.archiveIndex, q)).code, "indexed-view-retired")
    }
  }

  test("producer names shadow before the lookup bound and do not depend on publication or indexing consent") {
    ManifestArchiveMongoDoorAdapter.store(Fixtures.config()) { s =>
      val archive = s.archive.asInstanceOf[MongoStorage]
      def request(producer: String, subagent: Option[String] = None): IngestRequest = {
        val base = Fixtures.snapshot()
        base.copy(source = base.source.copy(producerSessionId = producer, subagentId = subagent))
      }
      val producer = "large family"
      val mainRequest = request(producer)
      val main = publish(s, "a", mainRequest, _ => east)
      val sub = s.archive.ingest("a", request(producer, Some("worker"))).sessionId
      val gone = s.archive.ingest("a", request("purged")).sessionId
      s.purge(gone)
      val privateName = s.archive.ingest("b", request("other project")).sessionId
      s.chooseIndexing("a", false)
      s.chooseIndexing("b", false)
      val noPayload = ReadBudget.admitted(new ReadAdmission {
        def consume(bytes: Long): Unit = fail(s"producer directory charged $bytes bytes")
      })
      def lookup(reader: String, producer: String): List[ProducerSession] = s.archiveIndex.producerSessions(reader, producer, noPayload)
      assertEquals(List("unknown", "purged", "other project").map(lookup("a", _)), List(Nil, Nil, Nil))
      assertEquals(intercept[DomainError](lookup("a", "nul\u0000")).code, "invalid")
      s.share("b", "a")
      s.share("b", "c")
      assertEquals(lookup("a", "other project"), List(ProducerSession(privateName, "b", None)))

      // Match the directory envelope using ordinary source and revision rows without publishing a thousand jobs.
      val prototype = request(producer, Some("shared-worker"))
      val raw = """{"type":"session","id":"background","version":3}""" + "\n"
      val digest = Wire.hash(raw)
      def plant(count: Int): List[ProducerSession] = (0 until count).grouped(128).flatMap { batch =>
        val records = batch.map { _ =>
          val id = UUID.randomUUID()
          val request = prototype.copy(source = prototype.source.copy(collectorNamespace = id.toString),
            digest = digest, messages = Nil, files = List(RawFile("session.jsonl", digest, raw)))
          val source = StoredSource(id, "b", Uploads.sourceKey(request.source), 1, false, producer, request.source.subagentId, None)
          source -> Cut.revision(id, 1, None, request, archive.limits.content)
        }
        archive.writing { unit =>
          Sources.collection.in(unit).insertAll(records.map((source, _) => Sources.document(source)))
          Revisions.collection.in(unit).insertAll(records.map((_, cut) => Revisions.document(cut.revision)))
          records.foreach { (_, cut) => cut.content().foreach(row => row.collection.in(unit).insert(row.document)) }
        }
        records.map((source, _) => ProducerSession(source.id, source.owner, source.subagent))
      }.toList
      val expected = plant(SessionScopePolicy.maximumSessions).sortBy(_.id.toString)
      val entered = System.nanoTime()
      val actual = lookup("c", producer)
      val millis = (System.nanoTime() - entered) / 1000000d
      assertEquals(actual, expected)
      println(f"MongoDB producer directory: ${actual.size}%d readable matches in $millis%.2f ms")
      plant(1)
      assertEquals(intercept[DomainError](lookup("c", producer)).code, "invalid")
      assertEquals(lookup("a", producer), List(ProducerSession(main, "a", None), ProducerSession(sub, "a", Some("worker"))).sortBy(_.id.toString))
      s.revokeSharing("b", "a")
      s.revokeSharing("b", "c")
      assertEquals(lookup("a", "other project"), Nil)
      assertEquals(lookup("c", producer), Nil)
    }
  }
}
