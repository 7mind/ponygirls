package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.util.UUID
import ponygirls.retrieval.RetrievalUnit

final class ManifestArchiveMongoDoorTest extends munit.FunSuite with ClauseSearchFixtures {
  test("a native publication installed by the jobless fill serves its published witness") { MongoFixture { db =>
    import PiecesPreparationContract.{Owner, claim as take, request, rows}
    val config = PiecesCarryFixture.config
    val catalog = IndexProfileCatalog.current(config)
    val f = new MongoPiecesFixture.Case(db, config, catalog)
    val id = f.archive.ingest(Owner, request(1, None, 0)).sessionId
    val taken = take(f, config)
    assert(f.withoutPreparation(f.archive.publishProblems(taken, rows(taken, 2, east))))
    val view = f.archive.session(Owner, id).view
    val index = ManifestArchiveMongoDoorAdapter.door(f.archive, config, catalog.preferred)
    val q = card("mode:lexical firstwinner")
    assertEquals(searched(index, q, Owner).page.rows, Nil)
    assertEquals(PiecesFill.run(id, new MongoPiecesFill(f.archive, catalog, id), RetrievalUnit.MaxManifestPieces),
      PiecesFill.Outcome.Installed)
    val found = searched(index, q, Owner)
    assertEquals((found.page.rows.map(_.head.id), found.page.total), (List(id), 1L))
    assertEquals(row(found, id).matchedView, Some(view))
    assert(places(found, id).exists(m => m.view == view && m.kind == ArchiveMatchKind.Literal))
  }}

  test("the table and statement cards pin the same published word and continue across an ordinary switch") {
    ManifestArchiveMongoDoorAdapter.store(Fixtures.config()) { s =>
      val old = head("bearing", List("copper latch"))
      val id = publish(s, "a", old, _ => east)
      val pinned = s.archive.session("a", id).view
      val other = publish(s, "a", head("hinge", List("copper bracket")), _ => east)
      val titleOnly = s.archive.ingest("a", head("sandstone", List("unpublished copperplate"))).sessionId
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
