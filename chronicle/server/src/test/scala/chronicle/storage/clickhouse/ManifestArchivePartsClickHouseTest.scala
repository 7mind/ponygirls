package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.ManifestArchiveInterfaces.*
import chronicle.PiecesPreparationJournal.{Attempt, Key, Receipt}
import chronicle.api.*
import java.util.UUID
import ponygirls.clickhouse.{RecordingWire, WireAnswer, WireRequest}
import ponygirls.retrieval.*
import scala.collection.mutable.ArrayBuffer

final class ManifestArchivePartsClickHouseTest extends munit.FunSuite with ClickHouseContentFixtures {
  // Limit from the suite's first measurements (owner decision Q600: a case newly registered on ClickHouse; set by the
  // coordinator, not by a unit). Largest completed case, of 14 completed case runs kept: 19.2 s on 13 December 10:50 UTC, host load about 53.
  // Three times that, rounded up to 15 s: 60 s (before: munit's 30 seconds).
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(60, java.util.concurrent.TimeUnit.SECONDS)
  private val settings = PiecesCarryFixture.config
  private val catalog = IndexProfileCatalog.current(settings)
  private def check(name: String)(run: World => Unit): Unit = {
    val before = load
    try ClickHouseFixture(f => run(new World(f))) finally println(s"Archive parts $name load: $before -> $load")
  }
  private def query(text: String, limit: Int = 1, relevance: Boolean = false): ArchiveQuery =
    ArchiveQuery(text, ArchiveSort.Title, SortDirection.Asc, None, limit, relevance)
  private def ids(answer: Selection): List[UUID] = answer.page.rows.map(_.head.id)
  private def refuses(kind: String)(work: => Any): Unit = assertEquals(code(work)._1, kind)
  private def head(id: UUID, index: Int, slot: Int = 0): Word = Word(index, ValueCorpus.Heads, id.toString, "1", None, MemberMatch(index, slot, slot.toString))
  private final case class Installed(attempt: Attempt, pin: ManifestPin, life: Incarnation, slots: Vector[ManifestPiece]) {
    def id: UUID = attempt.key.session
    def view: ContentView = ContentView(attempt.binding.revision, Some(attempt.key.candidate))
    def address(slot: Int): Address = Address(ValueCorpus.Publications, id, pin.version, Some(pin.id), life, slot, slots(slot).chunkId)
    def rank(index: Int, ordinal: Int, score: Double): Candidate = {
      val a = address(ordinal)
      Candidate(index, RankedRef(a.session.toString, a.version, a.publication, a.slot, a.id, matched = false, 0L, Some(0.1), score, ordinal))
    }
  }
  private final class World(fixture: ClickHouseFixture) {
    private val wire = new RecordingWire(fixture.db.wire())
    private val metrics = ArrayBuffer.empty[(Long, Long)]
    private val engine = fixture.over(_ => new ponygirls.clickhouse.Wire {
      def send(req: WireRequest): WireAnswer = {
        val measured = ClickHouseFixture.text(req).contains("archive_facts")
        val answer = wire.send(if (measured) req.copy(query = req.query :+ ("send_progress_in_http_headers" -> "1")) else req)
        if (measured && answer.exceptionCode.nonEmpty)
          println(s"Archive mixed native exception ${answer.exceptionCode}: ${new String(answer.body, java.nio.charset.StandardCharsets.UTF_8).take(1000)}")
        if (measured) for {
          summary <- answer.summary
          json <- io.circe.parser.parse(summary).toOption
          rows <- json.hcursor.get[String]("read_rows").toOption
          bytes <- json.hcursor.get[String]("read_bytes").toOption
        } metrics.synchronized { metrics += rows.toLong -> bytes.toLong }
        answer
      }
    })
    val store = ClickHouseStorage.withHeadWrites(engine, settings, catalog, global, fixture.limits, UnitSeam.none, None, () => ())
    store.start(declared(settings), _ => ())
    val units = store.searchUnits.get
    engine.createTables(units.tables).unsafeRunSync()
    store.writing(units.initialize)
    val fetched = ArrayBuffer.empty[UUID]
    def withoutBodies(work: => Unit): Unit = {
      val sent = wire.requests.size
      val bodies = fetched.size
      work
      assertEquals(fetched.size, bodies)
      assert(!wire.requests.drop(sent).map(ClickHouseFixture.text).exists(_.contains(s"SELECT value FROM ${ChronicleTables.Pieces.name}")))
    }
    def share(owner: String, reader: String): () => Unit = {
      val (group, invite) = (UUID.randomUUID(), UUID.randomUUID())
      store.mutations.mutate(owner) { u => u.created(group, "Archive parts"); u.invited(invite, group, reader) }
      store.mutations.mutate(reader)(_.accepted(invite, group))
      () => store.mutations.mutate(owner)(_.removed(group, reader))
    }
    def raw(owner: String, title: String, project: String): UUID = {
      val r = revision(identity(), 0, List("m0" -> "body"))
      store.ingest(owner, r.copy(metadata = r.metadata.copy(title = title, project = Some(project), tags = Nil,
        startedAt = None, endedAt = None))).sessionId
    }
    def claim(owner: String): Claim = store.claim(catalog.knownProfiles, ClaimScope.Owner(owner), 300).get
    def installed(id: UUID): Installed = units.readSnapshot { (view, _, pieces, _) =>
      val source = SrcRow.value(view.get(ChronicleKinds.Src.name, id.toString).get)
      val key = Key(id, source.published.get.generation)
      val receipt = ClickHousePiecesJournal.read(view).latest(key).get
      val pin = pieces.manifestHead(id.toString).get.pin
      assertEquals(receipt.receipt, Some(Receipt.Installed(pin)))
      Installed(receipt, pin, pieces.incarnation(id.toString), pieces.manifestPieces(id.toString, pin, 0, receipt.binding.count.max(1)))
    }
    def publish(claim: Claim, count: Int): Installed = {
      assert(store.publishWithPieces(claim, new SyntheticRows(claim, 1, count, settings.embedding.dimensions)))
      installed(claim.sessionId)
    }
    def read[A](reader: String, q: ArchiveQuery, surface: Surface = Surface.Table, budget: ReadBudget = ReadBudget.unrestricted)
        (run: (Fields, Hydration) => A): A = units.readSnapshot { (view, _, pieces, heads) =>
      val page = ManifestArchiveRules.page(surface, reader, q)
      val hydration = new ManifestArchiveClickHouseHydration(view, reader, settings.indexingPolicy, pieces, heads, () => None, budget,
        id => { fetched += id; () })
      val fields = new ManifestArchiveClickHouseFields(view, reader, page, settings.indexingPolicy, () => None).operations(hydration, budget)
      run(fields, hydration)
    }
    def report(count: Int, millis: Long): Unit = println(s"Archive mixed envelope: $count facts, $millis ms, " +
      s"native statement physical rows/bytes: ${metrics.synchronized(metrics.toVector)}")
  }

  test("mixed list keeps negative-only and field-only rows, not opted-out word flags; empty tail keeps its total") { check("list") { w =>
    val indexed = w.raw("a", "B-indexed", "other")
    val pub = w.publish(w.claim("a"), 1)
    assertEquals(pub.id, indexed)
    val off = w.raw("b", "C-opted-out", "other")
    val raw = w.raw("b", "D-field-only", "keep")
    val negative = w.raw("a", "A-negative-only", "fallback")
    val excluded = w.raw("a", "E-excluded", "fallback")
    w.share("b", "a")
    store(w.store).chooseIndexing("b", false)
    val text = "mode:lexical ((copper AND NOT zinc) OR project:keep OR (project:fallback AND NOT zinc))"
    val q = query(text)
    val parsed = ArchiveExpression.parse(text)
    val copper = parsed.terms.indexWhere(_.text == "copper")
    val zinc = parsed.terms.indexWhere(_.text == "zinc")
    val a = pub.address(0)
    val facts = Facts(Vector(Word(copper, a.corpus, a.session.toString, a.version, a.publication, MemberMatch(copper, a.slot, a.id)),
      head(off, copper), head(excluded, zinc)), Vector.empty)
    w.withoutBodies {
      def read(q: ArchiveQuery): Selection = w.read("a", q)((f, _) => f.finishList(facts))
      val first = read(q)
      val second = read(q.copy(cursor = first.page.nextCursor))
      val third = read(q.copy(cursor = second.page.nextCursor))
      assertEquals(List(first, second, third).map(r => (ids(r), r.page.total)),
        List((List(negative), 3L), (List(indexed), 3L), (List(raw), 3L)))
      assertEquals(second.places(indexed).map(_.ref.view), List(pub.view))
      assertEquals(third.page.nextCursor, None)
      val last = third.page.rows.head
      val tail = read(q.copy(cursor = Some(ArchivePaging.cursor(q, "a", ArchiveRows.key(q.sort, last).map(_.text), last.head.id, 1))))
      assertEquals((ids(tail), tail.page.total, tail.page.nextCursor), (Nil, 3L, None))
      val relevance = q.copy(preferRelevance = true)
      val scored = read(relevance)
      assertEquals(ids(scored), List(indexed))
      val remaining = read(relevance.copy(cursor = scored.page.nextCursor, limit = 2))
      assertEquals((ids(remaining), remaining.page.total), (List(negative, raw).sortBy(_.toString), 3L))
    }
    val row = ClickHousePiecesJournalRows.row(pub.attempt.copy(receipt = None))
    w.store.writing(_.put(row))
    val later = ArchivePaging.cursor(q, "a", Some("d-field-only"), raw, 1)
    w.withoutBodies(refuses("projection")(w.read("a", q.copy(cursor = Some(later)))((f, _) => f.finishList(facts))))
  }}

  test("contradictory cards clauses return an empty ranked page only for an enabled reader") { check("empty clauses") { w =>
    w.raw("a", "copper", "west")
    val q = query("copper AND NOT copper", relevance = true)
    def read(): Selection = w.read("a", q, Surface.Cards)((f, _) => f.finishClauses(Facts(Vector.empty, Vector.empty)))
    w.withoutBodies {
      val answer = read()
      assertEquals((ids(answer), answer.page.total, answer.page.nextCursor, answer.places), (Nil, 0L, None, Map.empty[UUID, List[Place]]))
      assertEquals(answer.page.textScope, ArchiveTextScope.BoundedCandidateSets)
      assert(answer.page.relevanceOrdered)
      store(w.store).disable("a")
      refuses("unauthorized")(read())
    }
  }}

  test("clauses qualify their own head flags, keep the exact flat tie and bind a losing duplicate before dropping it") { check("clauses") { w =>
    val piece = w.raw("a", "published", "east")
    val pub = w.publish(w.claim("a"), 1)
    val metadata = w.raw("a", "metadata", "west")
    val wrong = w.raw("a", "not qualified", "west")
    val q = query("mode:hybrid ((copper AND project:west) OR (silver AND project:east))", relevance = true)
    val flat = ManifestArchiveRules.flatScore.doubleValue()
    val primary = pub.rank(1, 0, flat)
    val losing = pub.rank(0, 0, Math.nextDown(flat))
    val facts = Facts(Vector(head(metadata, 0), head(wrong, 1)), Vector(primary, losing))
    def read(q: ArchiveQuery, facts: Facts): Selection = w.read("a", q, Surface.Cards)((f, _) => f.finishClauses(facts))
    w.withoutBodies {
      val first = read(q, facts)
      val tail = read(q.copy(cursor = first.page.nextCursor), facts)
      assertEquals((ids(first) ++ ids(tail), first.page.total, tail.page.total), (List(piece, metadata).sortBy(_.toString), 2L, 2L))
      assertEquals((first.places ++ tail.places)(piece).map(_.operand), List("silver"))
      val damaged = losing.copy(ref = losing.ref.copy(ordinal = 7))
      val token = if (ids(first).contains(piece)) None else first.page.nextCursor
      refuses("projection")(read(q.copy(cursor = token), facts.copy(candidates = Vector(primary, damaged))))
      val earlier = ArchivePaging.relevanceCursor(q, "a", ManifestArchiveRules.clauseRanking,
        ponygirls.retrieval.lexical.ScoreCodec.binary64(Math.nextDown(flat)), None, new UUID(0L, 0L))
      assertEquals(ids(read(q.copy(cursor = Some(earlier)), facts)), Nil)
    }
    w.store.writing { view =>
      val g = CohortRetirement.generation(view, piece, pub.attempt.key.candidate).get
      PublishedRows.relabel(view, "a", g.copy(retired = true))
    }
    w.withoutBodies {
      val raw = w.read("a", query("project:east"))((f, _) => f.browse())
      assertEquals(raw.rows.map(_.publishedView), List(None))
      val both = q.copy(limit = 2, cursor = None)
      refuses("indexed-view-retired")(w.read("a", both, Surface.Cards) { (f, h) =>
        val place = f.finishClauses(facts).places(piece).head
        ManifestArchiveRules.places(place, h.piece(place.ref), 2)
      })
      val damaged = losing.copy(ref = losing.ref.copy(ordinal = 7))
      refuses("projection")(read(both, facts.copy(candidates = Vector(primary, damaged))))
    }
  }}

  test("carried slot binds at the child view; forged views, revoked sharing and missing admission deliver no body") { check("hydration") { w =>
    import chronicle.PublicationFixtures.{dense, request}
    def replay(claim: Claim, predecessor: Option[PublicationParent], count: Int, cuts: Vector[Int], start: Int): ProblemRows = new ProblemRows {
      private val rows = new PiecesCarryFixture.Rows(claim, predecessor, count, cuts, Vector(start until count),
        PiecesCarryFixture.OrdinaryVector, PiecesCarryFixture.Horizon, faithful = true)
      def parent: Option[PublicationParent] = predecessor
      def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = rows.passages(from)((_, part) => write(0, part))
      def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit = rows.pieces(from, stored)(write)
    }
    val initial = request(dense(3), None, 0)
    val id = w.store.ingest("b", initial).sessionId
    val root = w.claim("b")
    assert(w.store.publishWithPieces(root, replay(root, None, 3, Vector(0, 2), 0)))
    val parent = w.installed(id)
    w.store.ingest("b", request(dense(4), Some(initial.source), 1))
    val child = w.claim("b")
    assert(w.store.publishWithPieces(child, replay(child, w.store.publicationParent(child), 4, Vector(0, 2, 3), 2)))
    val current = w.installed(id)
    assertEquals(current.address(0).id, parent.address(0).id)
    val revoke = w.share("b", "a")
    val q = query("mode:lexical piece")
    val bound = w.read("a", q) { (_, h) => h.bind(current.address(0)) }
    assertEquals((bound.view, bound.tieOrdinal), (current.view, Some(0)))
    w.withoutBodies {
      refuses("projection")(w.read("a", q)((_, h) => h.piece(bound.copy(view = parent.view))))
      val deny = ReadBudget.admitted(new ReadAdmission {
        def consume(bytes: Long): Unit = if (bytes > 128L) throw DomainError("read-budget", "fixture whole piece budget")
      })
      refuses("read-budget")(w.read("a", q, budget = deny)((_, h) => h.piece(bound)))
    }
    val loaded = w.read("a", q)((_, h) => h.piece(bound)) match {
      case PieceRead.Available(chunk) => chunk
      case _ => fail("expected carried piece")
    }
    assertEquals(loaded.id.toString, current.address(0).id)
    w.store.writing { view =>
      val g = CohortRetirement.generation(view, id, current.attempt.key.candidate).get
      PublishedRows.relabel(view, "b", g.copy(retired = true))
    }
    w.withoutBodies {
      assertEquals(w.read("a", q)((_, h) => h.piece(bound)), PieceRead.Retired(bound))
      refuses("projection")(w.read("a", q)((_, h) => h.piece(bound.copy(tieOrdinal = None))))
      revoke()
      refuses("projection")(w.read("a", q)((_, h) => h.piece(bound)))
    }
  }}

  test("one complete mixed fact envelope fits; one extra fact refuses the page") { check("envelope") { w =>
    val real = w.raw("a", "A-seed", "seed")
    val src = source(w.store, real)
    val revision = revisionOf(w.store, real, 1)
    val behind = revision.envelope.mapObject(fields => fields.add("metadata", Wire.encode(Metadata.codecJson,
      revision.request.metadata.copy(title = "Z-behind"))))
    val n = ManifestArchiveClickHouseFields.FactRows
    val other = Vector.fill(n - 1)(UUID.randomUUID())
    other.grouped(128).foreach { batch => w.store.writing { view => batch.foreach { id =>
      view.put(SrcRow.row(src.copy(id = id, key = Wire.hash(id.toString))))
      view.put(RevRow.row(revision.copy(source = id, envelope = behind)))
      view.put(SrcByRow.row(HeadDescription("a", id, 1, revision.messages, None, "")))
    }}}
    val q = query("mode:lexical copper AND project:seed")
    val facts = Facts((real +: other).map(id => head(id, 0)), Vector.empty)
    val (answer, millis) = timed(w.read("a", q)((f, _) => f.finishList(facts)))
    assertEquals((ids(answer), answer.page.total), (List(real), n.toLong))
    w.report(n, millis)
    w.withoutBodies(refuses("read-budget")(w.read("a", q)((f, _) => f.finishList(facts.copy(words = facts.words :+ head(real, 0))))))
  }}
}
