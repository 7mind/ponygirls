package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.util.UUID
import ponygirls.mongodb.Doc
import ponygirls.retrieval.ValueCorpus
import PiecesPreparationContract.{Marker, Owner, request, rows}

final class MongoRestoredRoutesTest extends munit.FunSuite with ClauseSearchFixtures {
  import MongoHeldServingFixture.*

  private def coded[A](read: => A): Either[String, A] = try Right(read) catch { case e: DomainError => Left(e.code) }
  private def query(text: String, offset: Int = 0) = SearchQuery(text, SearchMode.Lexical, filter, 10, offset)
  private val markerQuery = card(s"mode:lexical $Marker")
  private def hit(d: Deployment, reader: String = Owner): SearchResult = d.search.search(reader, query(Marker), None)
  private def matched(result: ArchiveResult): List[(UUID, Option[ContentView])] = result.rows.map(r => r.head.id -> r.matchedView)
  private def views(result: SearchResult): List[(UUID, ContentView)] = result.hits.map(h => h.session.id -> h.session.view)
  private def facets(d: Deployment, reader: String, budget: ReadBudget = ReadBudget.unrestricted): FacetsResult =
    d.search.facets(reader, filter, SessionScope.none, budget)
  private def tags(d: Deployment, reader: String, budget: ReadBudget = ReadBudget.unrestricted): List[Facet] =
    d.search.tags(reader, TagSearchQuery("tag0", filter, None, 10, SessionScope.none), budget)
  private def tail(d: Deployment, reader: String, budget: ReadBudget = ReadBudget.unrestricted): Int = {
    val result = d.search.search(reader, query(Marker, 1), SessionScope.none, None, budget)
    assertEquals(result.hits, Nil)
    result.total
  }

  test("the installed earlier-space receipt serves through all three routes") { timed("pin and equal-width return") {
    restored(advance = true, size = 2, ties = true) { t =>
      val current = t.active
      val mcp = current.mcp
      assertEquals(current.index(_.manifestHead(t.id.toString)), Some(t.receipt.head))
      assertEquals((wire(mcp, Owner, Marker, SearchMode.Lexical).map(views),
        coded(matched(listed(current.archive, markerQuery, Owner))), coded(matched(searched(current.archive, markerQuery, Owner).page))),
        (Right(List(t.id -> t.view)), Right(List(t.id -> Some(t.view))), Right(List(t.id -> Some(t.view)))))
      val table = listed(current.archive, markerQuery, Owner)
      assertEquals(table.rows.map(_.head.view), List(ContentView(2, None)))
      val found = wire(mcp, Owner, Marker, SearchMode.Lexical).toOption.get.hits.head
      assertEquals(found.chunks.head.spans.map(_.messageId), List("n0"))
      assertEquals(places(searched(current.archive, markerQuery, Owner), t.id).map(p => p.view -> p.span.messageId), List(t.view -> "n0"))
      val ahead = card("mode:lexical aheadonly")
      assertEquals(wire(mcp, Owner, "aheadonly", SearchMode.Lexical).map(_.total), Right(0))
      assertEquals((listed(current.archive, ahead, Owner).total, searched(current.archive, ahead, Owner).page.total), (0L, 0L))

      val meaning = card("mode:semantic observation")
      val vectors = Map("observation" -> direction)
      assertEquals(wire(mcp, Owner, "observation", SearchMode.Semantic).map(_.total), Right(0))
      assertEquals(searched(current.archive, meaning, Owner, vectors).page.total, 0L)
      val back = t.fixture.start(a)
      val near = wire(back.mcp, Owner, "observation", SearchMode.Semantic).toOption.get
      assertEquals(views(near), List(t.id -> t.view))
      assert(near.hits.head.score > 0.999999)
      assertEquals(near.hits.head.chunks.head.spans.map(_.messageId), List("n1"))
      val cards = searched(back.archive, meaning, Owner, vectors)
      assertEquals(places(cards, t.id).map(p => p.view -> p.span.messageId), List(t.view -> "n1", t.view -> "n0"))
      assertEquals(back.index(_.manifestHead(t.id.toString)), Some(t.receipt.head))
    }
  }}

  test("a missing or exchanged restore fact refuses selected, excluding and off-page witnesses") { timed("terminal evidence and losing witnesses") {
    restored(advance = true) { t =>
      val active = t.active
      val original = MongoHeldServingFixture.row(active.storage, t.id)
      val not = card(s"mode:lexical NOT $Marker")
      assertEquals(listed(active.archive, not, Owner).total, 0L)
      val aggregates = (tail(active, Owner), facets(active, Owner), tags(active, Owner))
      assertEquals(aggregates._1, 1)
      terminal(active.storage, original.copy(receipt = None))
      assertEquals(wire(active.mcp, Owner, Marker, SearchMode.Lexical), Left("projection"))
      assertEquals(coded(listed(active.archive, not, Owner)), Left("projection"))
      assertEquals((tail(active, Owner), facets(active, Owner), tags(active, Owner)), aggregates)

      val received = t.receipt
      for (damaged <- List(original.installed(received.life.copy(epoch = received.life.epoch + 1), received.head),
          original.installed(received.life, received.head.copy(metadataRevision = UUID.randomUUID().toString)))) {
        terminal(active.storage, original.copy(receipt = Some(damaged)))
        assertEquals(coded(hit(active)), Left("projection"))
        assertEquals(coded(listed(active.archive, markerQuery, Owner)), Left("projection"))
      }
      val binding = original.seal.binding
      for (foreign <- List(binding.source.copy(firstRevision = UUID.randomUUID()), binding.source.copy(revisionBinding = UUID.randomUUID()))) {
        val changed = MongoHeldSwitchFixture.rebound(original, binding.copy(source = foreign))
        terminal(active.storage, changed.copy(receipt = Some(changed.installed(received.life, received.head))))
        assertEquals(coded(hit(active)), Left("projection"))
      }
      terminal(active.storage, original)
      val back = t.fixture.start(a)
      val otherOwner = "b"
      new Share(back.storage, otherOwner, Owner).add()
      val control = back.storage.ingest(otherOwner, request(1, None, 0)).sessionId
      val taken = back.storage.claim(Set(a.profile), ClaimScope.Owner(otherOwner), 300).get
      assertEquals(taken.sessionId, control)
      val nearer = List(0d, 0d, 1d)
      assert(back.storage.publishProblems(taken, rows(taken, 2, nearer)))
      val clause = card("mode:semantic (observation OR finding)", limit = 1)
      def offPage = searched(back.archive, clause, Owner, Map("observation" -> nearer, "finding" -> nearer))
      val healthy = offPage
      assertEquals((healthy.page.rows.map(_.head.id), healthy.page.total, healthy.page.nextCursor.nonEmpty), (List(control), 2L, true))
      val anchor = replaceAnchor(back.storage, received.token.stage, UUID.randomUUID().toString)
      back.bodies.clear()
      assertEquals(coded(offPage), Left("projection"))
      assertEquals(coded(listed(back.archive, markerQuery, Owner)), Left("projection"))
      assertEquals(back.bodies.toVector, Vector.empty)
      removeAnchor(back.storage, received.token.stage)
      assertEquals(coded(offPage), Left("projection"))
      assertEquals(back.bodies.toVector, Vector.empty)
      put(back.storage, MongoHeldRestoreJournal.collection, anchor)
      assertEquals(offPage, healthy)
    }
  }}

  test("the legacy posting is proved before admitting references or fetching bodies") { timed("locator and body admission") {
    restored() { t =>
      val active = t.active
      val chunk = hit(active).hits.head.chunks.head.id
      val key = PieceDocs.key(t.view.generationId.get, 0)
      assertEquals(matched(listed(active.archive, markerQuery, Owner)), List(t.id -> Some(t.view)))
      assertEquals(active.bodies.toVector, Vector.empty)
      assertEquals(places(searched(active.archive, markerQuery, Owner), t.id).map(_.view), List(t.view))
      assertEquals(active.bodies.toVector, Vector(chunk))
      val nothingAdmitted = ReadBudget.admitted(new ReadAdmission {
        def consume(n: Long): Unit = fail(s"admitted $n bytes for an unbound witness")
      })
      def refused(): Unit = {
        active.bodies.clear()
        active.fetches.clear()
        assertEquals(coded(active.search.search(Owner, query(Marker), SessionScope.none, None, nothingAdmitted)), Left("projection"))
        assertEquals(coded(listed(active.archive, markerQuery, Owner)), Left("projection"))
        assertEquals(coded(searched(active.archive, markerQuery, Owner)), Left("projection"))
        assertEquals((active.bodies.toVector, active.fetches.toVector), (Vector.empty, Vector.empty))
      }
      val saved = removePosting(active.storage, key)
      refused()
      put(active.storage, SearchDocs.words, saved)
      val correct = misattribute(active.storage, key, UUID.randomUUID())
      refused()
      put(active.storage, SearchDocs.words, correct)
      val tie = update(active.storage, SearchDocs.vectors, key)(_.put(SearchDocs.Rank, Doc.int(77)))
      refused()
      put(active.storage, SearchDocs.vectors, tie)
      assertEquals(views(hit(active)), List(t.id -> t.view))
    }
  }}

  test("a restored carried slot delivers the child view, but a posting attributed to the child refuses") { timed("carried writer") {
    use { f =>
      val older = f.earlier
      val line = new PiecesCarryFixture.Line(older, a, direction, Vector(4, 6), faithful = true)
      val root = line.next(1)
      assert(older.withoutPreparation(older.archive.publishProblems(root, line.root(root, 4, Vector(0, 3)))))
      val parent = line.key.candidate
      val child = line.next(2)
      assert(older.withoutPreparation(older.archive.publishProblems(child, line.child(child, 6, Vector.empty, Vector.empty))))
      val view = older.archive.session(Owner, line.session).view
      val active = f.start(b)
      val _ = new HeldRestoreSwitch(active.lane).install(MongoHeldSwitchFixture.prepared(active.lane, line.session))
      val text = "\"dense finding 0\""
      val asked = card(s"mode:lexical $text")
      val original = ProblemPassages.pieceId(root.runId, 0L)
      val mcp = active.mcp
      assertEquals(wire(mcp, Owner, text, SearchMode.Lexical).map(_.hits.flatMap(h => h.chunks.map(c => h.session.view -> c.id))),
        Right(List(view -> original)))
      assertEquals(places(searched(active.archive, asked, Owner), line.session).map(_.view), List(view))
      assertEquals(active.bodies.toVector, Vector(original))
      active.bodies.clear()
      val _ = misattribute(active.storage, PieceDocs.key(parent, 0), view.generationId.get)
      assertEquals(wire(mcp, Owner, text, SearchMode.Lexical), Left("projection"))
      assertEquals(coded(listed(active.archive, asked, Owner)), Left("projection"))
      assertEquals(coded(searched(active.archive, asked, Owner)), Left("projection"))
      assertEquals(active.bodies.toVector, Vector.empty)
    }
  }}

  test("live ACLs and indexing consent gate restored hits and contributor-free aggregates") { timed("live access and consent") {
    restored(consentAtInstall = false) { t =>
      val member = "b"
      val shared = new Share(t.active.storage, Owner, member)
      def seen(d: Deployment, reader: String) = (views(hit(d, reader)), tail(d, reader), facets(d, reader), tags(d, reader),
        matched(listed(d.archive, markerQuery, reader)), matched(searched(d.archive, markerQuery, reader).page))
      val none = (Nil, 0, FacetsResult(Nil, Nil, Nil), Nil, Nil, Nil)
      assertEquals(seen(t.active, Owner), none)
      t.active.indexing(true)
      val own = seen(t.active, Owner)
      assertEquals(own._1, List(t.id -> t.view)); assertEquals(own._2, 1)
      assertEquals(own._3.projects.map(_.count), List(1)); assertEquals(own._4, List(Facet("tag0", 1)))
      assertEquals(seen(t.active, member), none)
      shared.add()
      assertEquals(seen(t.active, member), own)
      val disabled = t.fixture.start(b.copy(users = b.users.map(u => if (u.id == member) u.copy(enabled = false) else u)))
      assertEquals(seen(disabled, member), none)
      val enabled = t.fixture.start(b)
      assertEquals(seen(enabled, member), own)
      shared.remove()
      assertEquals(seen(enabled, member), none)
      enabled.indexing(false)
      assertEquals(seen(enabled, Owner), none)
      enabled.indexing(true)
      assertEquals(seen(enabled, Owner), own)
      assertEquals(seen(enabled, member), none)
    }
  }}

  test("an indexing change at charging vetoes restored evidence and aggregates") { timed("final indexing veto") {
    restored() { t =>
      val other = t.fixture.start(b)
      val active = t.active
      def refuses(read: ReadBudget => Any): Unit = {
        var moved = false
        val budget = ReadBudget.admitted(new ReadAdmission {
          def consume(n: Long): Unit = if (!moved) { moved = true; other.indexing(false) }
        })
        assertEquals(coded(read(budget)), Left("unavailable"))
        assert(moved)
        other.indexing(true)
      }
      refuses(b => searched(active.archive, markerQuery, Owner, budget = b))
      refuses(b => tail(active, Owner, b))
      refuses(b => facets(active, Owner, b))
      refuses(b => tags(active, Owner, b))
    }
  }}

  for (purge <- List(false, true)) test(s"a bound restored locator cannot hydrate after a switch or purge (purge=$purge)") {
    timed(s"stale locator purge=$purge") { restored(advance = true) { t =>
      import ManifestArchiveInterfaces.*
      val active = t.active
      val chunk = hit(active).hits.head.chunks.head.id
      val page = ManifestArchiveRules.page(Surface.Table, Owner, markerQuery)
      val pin = t.receipt.head.pin
      val address = Address(ValueCorpus.Publications, t.id, pin.version, Some(pin.id), t.receipt.life, 0, chunk.toString)
      val bound = active.joined.joined(Owner, page, ReadBudget.unrestricted)(_.hydration.bind(address))
      if (purge) {
        MongoAccountHooks.purge(active.storage, t.id)
        active.storage.searchUnits.get.writeJoined(MongoSearchUnits.Switches(1, 0)) { (_, _, i, _) =>
          val absent = i.incarnation(t.id.toString)
          assertNotEquals(i.createIncarnation(t.id.toString, absent)(!absent.live), t.receipt.life)
        }
      } else {
        val next = active.storage.claim(Set(b.profile), ClaimScope.Owner(Owner), 300).get
        assertEquals((next.sessionId, next.revision), (t.id, 2))
        assert(active.storage.publishProblems(next, rows(next, 2, direction)))
        assertEquals(active.search.search(Owner, query("aheadonly"), None).hits.map(_.session.view.revision), List(2))
      }
      assertEquals(hit(active).total, 0)
      assertEquals((listed(active.archive, markerQuery, Owner).total, searched(active.archive, markerQuery, Owner).page.total), (0L, 0L))
      assertEquals(coded(active.joined.joined(Owner, page, ReadBudget.unrestricted)(_.hydration.piece(bound))), Left("projection"))
    }}
  }

  test("an ordinary receipt of an ended life is not the current restore receipt") { timed("ended ordinary receipt") {
    restored(endedOrdinary = true) { t =>
      assertEquals(views(hit(t.active)), List(t.id -> t.view))
      assertEquals(matched(listed(t.active.archive, markerQuery, Owner)), List(t.id -> Some(t.view)))
      val active = t.active
      val storage = active.storage
      val key = PiecesPreparationJournal.Key(t.id, t.view.generationId.get)
      def readOrdinary = storage.joinedPublication.get._1.read((_, native, _) => MongoPiecesJournal.read(native).latest(key).get)
      val old = readOrdinary
      assert(old.binding.indexed.get.incarnation.epoch < t.receipt.life.epoch)
      val falseCurrent = old.copy(binding = old.binding.copy(indexed = old.binding.indexed.map(_.copy(incarnation = t.receipt.life))))
      put(storage, MongoPiecesJournalDocs.collection, MongoPiecesJournalDocs.document(falseCurrent))
      assertEquals(readOrdinary.binding.indexed.map(_.incarnation), Some(t.receipt.life))
      assertEquals(coded(hit(active)), Left("projection"))
      assertEquals(coded(searched(active.archive, markerQuery, Owner)), Left("projection"))
      put(storage, MongoPiecesJournalDocs.collection, MongoPiecesJournalDocs.document(old))
      val saved = MongoHeldServingFixture.row(storage, t.id)
      terminal(storage, saved.copy(receipt = None))
      assertEquals(coded(hit(active)), Left("projection"))
      assertEquals(coded(searched(active.archive, markerQuery, Owner)), Left("projection"))
    }
  }}

  test("a genuine flat root serves only as long as the pointer and restored receipt agree") { timed("flat root") {
    restored(flat = true) { t =>
      assertEquals(views(hit(t.active)), List(t.id -> t.view))
      assertEquals(matched(listed(t.active.archive, markerQuery, Owner)), List(t.id -> Some(t.view)))
      assertEquals(places(searched(t.active.archive, markerQuery, Owner), t.id).map(_.view), List(t.view))
      val s = t.active.storage
      val g = t.view.generationId.get
      val forged = PublishedGeneration.Lineage(g, t.view.revision, g, 0)
      s.writing { unit =>
        val source = Sources.get(unit, t.id).get
        Sources.collection.in(unit).put(Sources.document(source.copy(published = Some(forged))))
      }
      assertEquals(s.reading(Sources.get(_, t.id)).flatMap(_.published), Some(forged))
      assertEquals(coded(hit(t.active)), Left("projection"))
      assertEquals(coded(listed(t.active.archive, markerQuery, Owner)), Left("projection"))
    }
  }}

}
