package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PublicationFixtures.{Scripted, Vectors, dense, request}
import chronicle.api.*
import java.util.UUID
import ponygirls.clickhouse.{Engines, WriteView}
import scala.collection.mutable.ListBuffer
import scala.jdk.CollectionConverters.*

/** What the search of the storage on ClickHouse keeps and answers that the contract suites cannot arrange (slice
  * A4b-1): the lexical rule of the store against the port's reference of it over generated texts; the tag counts of
  * a lineage after a repeated part, after discarded embedding parts and after a version, each against the pieces the
  * published generation holds; a switch that fails, which leaves nothing for a search; the counts of a lineage that
  * a root replaced, which the retirement removes as production runs it (the contracts' publication hook removes
  * them itself); a generation of more tags than a block of the engine takes, which is refused at its switch; and
  * the bound of a scope, whose contract case waits for the account plane and the archive index. */
final class ClickHouseSearchTest extends munit.FunSuite {
  override val munitTimeout = ClickHouseAdapter.LegBound
  private val none = SearchFilter(None, None, None, None, Nil)
  private val east = List(1.0, 0.0, 0.0)
  private def store(run: ClickHouseStore => Unit): Unit = ClickHouseAdapter.store(Fixtures.config())(s => run(s.asInstanceOf[ClickHouseStore]))
  private def claim(s: ContractStore, owner: String): Claim = s.archive.claim(Set(s.config.profile), ClaimScope.Owner(owner), 300).get
  private def lexical(text: String): SearchQuery = SearchQuery(text, SearchMode.Lexical, none, 100, 0)
  /** A revision of one message a piece, ingested and claimed: the claim and the publication's rows, each piece with
    * the tags `tags` gives its ordinal. */
  private def staged(s: ContractStore, owner: String, count: Int, tags: Int => List[String]): (Claim, ProblemRows) = {
    val base = Fixtures.snapshot()
    val messages = List.tabulate(count)(index => Message(s"m$index", None, "user", s"text $index", None, index))
    val raw = messages.map(value => Wire.encode(Message.codecJson, value).noSpaces).mkString("", "\n", "\n")
    val receipt = s.archive.ingest(owner, base.copy(messages = messages, files = List(RawFile("source.jsonl", Wire.hash(raw), raw)), digest = Wire.hash(raw)))
    val taken = claim(s, owner)
    assertEquals(taken.sessionId, receipt.sessionId)
    val pieces = messages.zipWithIndex.map((message, index) => Fragments.split(List(message)).head.copy(sessionId = receipt.sessionId, summary = "synthetic summary", tags = tags(index)))
    (taken, ProblemsPublication.rows(TestPublications.from(taken, pieces.map(IndexedChunk(_, east)))))
  }
  /** What the store keeps for the search of a source's publication: its lineage's tag counts, the tags of its tags'
    * row, the pieces its scope row's runs hold, and how many staged changes of tag counts the store holds at all. */
  private final case class Kept(counts: Map[String, Long], generated: Vector[String], pieces: Long, staged: Int)
  private def stagedCounts(s: ClickHouseStore): Int = s.storage.reading(view => view.range(ChronicleKinds.GCount.page()(None, 1000)).size)
  private def kept(s: ClickHouseStore, owner: String, id: UUID): Kept = s.storage.reading { view =>
    val published = view.get(SrcRow.kind.name, SrcRow.kind.key(id)).map(SrcRow.value).flatMap(_.published).getOrElse(fail("the source has published nothing"))
    val scope = view.get(PubRow.kind.name, PubRow.key(owner, id)).map(PubRow.value).getOrElse(fail("the published source has no scope row"))
    assertEquals((scope.generation, scope.revision, scope.lineage, scope.version), (published.generation, published.revision, published.lineage, published.version))
    Kept(TagCounts.all(view, ChronicleKinds.LTag, published.lineage).map((_, tag, count) => tag -> count).toMap,
      view.get(PubTagRow.kind.name, PubTagRow.key(owner, id)).map(PubTagRow.value).getOrElse(fail("the published source has no tags' row")).generated,
      scope.runs.map(run => run.hi - run.lo).sum, view.range(ChronicleKinds.GCount.page()(None, 1000)).size)
  }
  private def chunks(s: ContractStore, owner: String, id: UUID): List[Chunk] = {
    val view = s.archive.session(owner, id).view
    Iterator.iterate(0)(_ + 100).map(offset => s.chunks(owner, id, view, offset, 100).chunks).takeWhile(_.nonEmpty).flatten.toList
  }
  /** The counts are of the pieces the published generation holds, each piece once; the tags' row lists exactly the
    * counted tags; the scope row's runs hold exactly those pieces; no staged change is left. */
  private def consistent(s: ClickHouseStore, owner: String, id: UUID, what: String): Kept = {
    val (held, found) = (chunks(s, owner, id), kept(s, owner, id))
    assertEquals(found.counts, TagCounts.counted(held.map(_.tags)), s"$what: the lineage's tag counts")
    assertEquals(found.generated, found.counts.keys.toVector.sorted(using TextOrder.codePoints), s"$what: the tags' row")
    assertEquals((found.pieces, found.staged), (held.size.toLong, 0), s"$what: the scope row's pieces, and the staged changes left")
    found
  }

  test("the lexical rule of the store is the port's reference of it, chronicle.SearchWords, over generated texts: the same sessions by the same pieces with the same scores, in the port's order") { store { s =>
    val random = new scala.util.Random(20261204L)
    val words = Vector("copper", "Copper", "COPPER", "bridge", "brücke", "Brücke", "BRÜCKE", "ΣΟΦΟΣ", "σοφος", "σοφοσ", "İstanbul", "i̇stanbul", "istanbul", "straße", "STRASSE", "x1", "1x", "42", "٤٢", "½",
      "中文", "日本語", "naïve", "e\u0301te\u0301", "été", "a_b", "a-b", "a.b", "rock'n'roll", "🙂", "key=value", "C++", "ǅ", "ǆ", "Ω", "ω", "tab\there", "\u00e9", "E\u0301",
      // Three words that the port's fold and `java.lang.String.toLowerCase` fold differently, so that words cut from
      // a plain lower-casing are not the rule's: a capital sigma after a digit, which the fold does not pass (alpha, 1,
      // sigma: not final, and final for Java), and one before a digit and before a modifier letter (final for the
      // fold, not final for Java).
      "\u0391\u0031\u03a3", "\u0391\u03a3\u0031\u0391", "\u0391\u03a3\u02b0")
    val separators = Vector(" ", "  ", ",", "; ", "\n", "\t", " - ", "/", "… ", " — ", "\u00a0", " (", ") ", "\"", "' ", "!", "? ")
    def text(count: Int): String = List.fill(count)(words(random.nextInt(words.size)) + separators(random.nextInt(separators.size))).mkString
    val sessions = List.fill(6) {
      val receipt = s.archive.ingest("a", Fixtures.snapshot())
      val pieces = List.fill(5)(Chunk(UUID.randomUUID(), receipt.sessionId, text(1 + random.nextInt(6)), text(random.nextInt(3)), List.fill(random.nextInt(3))(words(random.nextInt(words.size))), Nil, 0.0))
      s.storePublication(claim(s, "a"), pieces.map(IndexedChunk(_, ProblemPublicationFixtures.vector)))
      receipt.sessionId -> pieces
    }
    val texts = List("", "!!!", " - ", "absentword", "copper absentword") ++ words ++ List.fill(60)(text(1 + random.nextInt(3)))
    var matched = 0
    texts.foreach { query =>
      val asked = SearchWords.query(query)
      val expected = sessions.flatMap { (id, pieces) =>
        val scored = pieces.zipWithIndex.flatMap((piece, ordinal) => asked.score(SearchWords.document(piece)).map(score => (score, ordinal, piece.id)))
        Option.when(scored.nonEmpty) { val (score, _, piece) = scored.minBy((score, ordinal, _) => (-score, ordinal)); (id, piece, score) }
      }.sortBy((id, _, score) => (-score, id.toString))
      val result = s.search.search("a", lexical(query), None)
      assertEquals(result.hits.map(hit => (hit.session.id, hit.chunks.head.id, hit.score)), expected, s"the text ${query.map(char => f"\\u${char.toInt}%04x").mkString}")
      assertEquals(result.total, expected.size)
      if (expected.nonEmpty && query.nonEmpty) matched += 1
    }
    assert(matched > 40, s"only $matched of the generated texts matched a piece")
  }}

  test("the tag counts of a lineage are of the pieces its published generation holds, each once: after an uninterrupted root, after a part of the pieces that was repeated, after discarded embedding parts made the staged pieces be written again, and after a version of the lineage; no staged change of a count is left") { store { s =>
    // 60 steps of nine pieces each, 540 pieces: a part of the pieces is cut at 500 rows, inside the step of the
    // pieces 495 to 503, so a repeat that starts at that step stages the pieces 495 to 499 again, in one part with
    // pieces it adds. Each piece carries `synthetic` and one of seven tags by its step.
    def rows(claim: Claim): ProblemRows = new SyntheticRows(claim, 60, 9, s.config.embedding.dimensions)
    def claimed(): Claim = { s.archive.ingest("a", Fixtures.snapshot()); claim(s, "a") }
    val refusal = StoreFault(StoreOperation.StagePieces(520), StorageFailureClass.DeadlineExceeded, FaultEffect.Refused, 1)
    // An uninterrupted root, in two parts of pieces.
    val whole = claimed()
    assert(s.archive.publishProblems(whole, rows(whole)))
    val expected = consistent(s, "a", whole.sessionId, "an uninterrupted root")
    assertEquals((expected.counts("synthetic"), expected.counts.size, expected.pieces), (540L, 8, 540L))
    // The second part of the pieces is refused once: the repeat stages the last step of the first part again.
    val repeated = claimed()
    s.failing(refusal)
    assertEquals(intercept[StorageFailure](s.archive.publishProblems(repeated, rows(repeated))).failureClass, StorageFailureClass.DeadlineExceeded)
    assert(stagedCounts(s) > 0, "the first part of the pieces recorded its changes of the counts")
    assert(s.archive.publishProblems(repeated, rows(repeated)))
    assertEquals(consistent(s, "a", repeated.sessionId, "a repeated part").counts, expected.counts)
    // Discarded embedding parts after the first part: the staged pieces are written again from the first step.
    val discarded = claimed()
    s.failing(refusal)
    intercept[StorageFailure](s.archive.publishProblems(discarded, rows(discarded)))
    assert(stagedCounts(s) > 0)
    s.archive.discardCheckpoints(discarded, IndexingStage.Embedding, 0)
    assert(s.archive.publishProblems(discarded, rows(discarded)))
    assertEquals(consistent(s, "a", discarded.sessionId, "discarded embedding parts").counts, expected.counts)
  }}

  test("a version of a lineage leaves the tag counts of the pieces it holds: the tags of the parent's pieces that the version wrote again are taken off as its own are added") { store { s =>
    val model = new Scripted
    def once(): Boolean = ModelFixtures.worker(s.archive, model, new Vectors, s.config, new WorkerLog().logger).once.unsafeRunSync()
    val first = s.archive.ingest("a", request(dense(120)))
    assert(once())
    val root = consistent(s, "a", first.sessionId, "the root")
    s.archive.ingest("a", request(dense(250), Some(s.headSnapshot("a", first.sessionId).source), 1))
    assert(once())
    assertEquals(s.archive.session("a", first.sessionId).view.revision, 2)
    val published = s.storage.reading(view => view.get(SrcRow.kind.name, SrcRow.kind.key(first.sessionId)).map(SrcRow.value).flatMap(_.published)).get
    assert(published.version > 0, "the second publication is the next version of the first one's lineage")
    val version = consistent(s, "a", first.sessionId, "the version")
    assert(version.pieces > root.pieces && version.counts.values.sum > root.counts.values.sum, s"the version holds more pieces: $root, then $version")
  }}

  test("a switch that fails leaves nothing for a search: no scope row, no tags' row and no count of its lineage, and the staged changes as they were; the repeat's switch writes them") { ClickHouseFixture { fixture =>
    val config = Fixtures.config()
    object failing extends UnitSeam {
      @volatile var armed = false
      def unit[A](name: String, work: WriteView => A): WriteView => A =
        if (name == Units.PublishSwitch && armed) view => { work(view); throw new IllegalStateException("the case fails the switch once its work is done") } else work
      def left(name: String): Unit = ()
    }
    val storage = fixture.storage(fixture.engine(), config, fixture.limits, failing)
    val s = new ClickHouseStore(config, storage, () => storage)
    storage.start(s.declaration(config), _ => ())
    val (taken, rows) = staged(s, "a", 3, index => List("kept", s"piece-$index"))
    def held: (Int, Int, Int, Int) = storage.reading(view => (view.range(ChronicleKinds.Pub.page()(None, 10)).size, view.range(ChronicleKinds.PubTag.page()(None, 10)).size,
      view.range(ChronicleKinds.LTag.page()(None, 10)).size, view.range(ChronicleKinds.GCount.page()(None, 10)).size))
    failing.armed = true
    intercept[IllegalStateException](storage.publishProblems(taken, rows))
    assertEquals(held, (0, 0, 0, 4), "nothing of the failed switch; the staged changes of the four tags stay")
    assertEquals((storage.search("a", lexical(""), None).total, storage.facets("a", none), storage.tags("a", TagSearchQuery("", none, None, 10, SessionScope.none))), (0, FacetsResult(Nil, Nil, Nil), Nil))
    failing.armed = false
    assert(storage.publishProblems(taken, rows))
    assertEquals(held, (1, 1, 4, 0))
    assertEquals(storage.search("a", lexical(""), None).hits.map(_.session.id), List(taken.sessionId))
    assertEquals(storage.tags("a", TagSearchQuery("piece", none, None, 10, SessionScope.none)), List(Facet("piece-0", 1), Facet("piece-1", 1), Facet("piece-2", 1)))
  }}

  test("a root that replaces a lineage leaves the replaced lineage's tag counts to its retirement, which removes them in units of at most the bound: `retire` of the claim, as the worker calls it after its switch, and the maintenance's `retire` for a retirement that was left; the counts of what is published and what a search answers stay") { ClickHouseFixture { fixture =>
    val config = Fixtures.config()
    val counted = new CountedUnits(Set(Units.Retire))
    val storage = fixture.storage(fixture.engine(), config, fixture.limits.copy(maintenanceRows = 2), counted)
    val s = new ClickHouseStore(config, storage, () => storage)
    storage.start(s.declaration(config), _ => ())
    def lineage(id: UUID): UUID = storage.reading(view => view.get(SrcRow.kind.name, SrcRow.kind.key(id)).map(SrcRow.value).flatMap(_.published)).getOrElse(fail("the source has published nothing")).lineage
    def counts(lineage: UUID): Map[String, Long] = storage.reading(view => TagCounts.all(view, ChronicleKinds.LTag, lineage).map((_, tag, count) => tag -> count).toMap)
    // A source published as a root of three pieces; then its next revision, of other messages, which continues
    // nothing: a root of two pieces that replaces the first one's lineage. The second claim and the two lineages.
    def replaced(owner: String): (Claim, UUID, UUID) = {
      val (first, rows) = staged(s, owner, 3, index => List("kept", s"old-$index"))
      assert(storage.publishProblems(first, rows))
      val old = lineage(first.sessionId)
      val messages = List.tabulate(2)(index => Message(s"r$index", None, "user", s"other $index", None, index))
      s.archive.ingest(owner, request(messages, Some(s.headSnapshot(owner, first.sessionId).source), 1))
      val second = claim(s, owner)
      assertEquals((second.sessionId, second.revision), (first.sessionId, 2))
      val pieces = messages.zipWithIndex.map((message, index) => Fragments.split(List(message)).head.copy(sessionId = second.sessionId, summary = "synthetic summary", tags = List("kept", s"new-$index")))
      assert(storage.publishProblems(second, ProblemsPublication.rows(TestPublications.from(second, pieces.map(IndexedChunk(_, east))))))
      (second, old, lineage(first.sessionId))
    }
    val ((worker, old, next), (_, left, other)) = (replaced("a"), replaced("b"))
    val (before, after) = (Map("kept" -> 3L, "old-0" -> 1L, "old-1" -> 1L, "old-2" -> 1L), Map("kept" -> 2L, "new-0" -> 1L, "new-1" -> 1L))
    assert(old != next && left != other)
    // A switch removes nothing of the lineage it replaces: its counts stand beside the new lineage's, and an entry names it.
    assertEquals((counts(old), counts(next), counts(left), counts(other), s.retirements), (before, after, before, after, 2))
    def answered(owner: String): (Int, List[Facet], List[Facet]) =
      (storage.search(owner, lexical(""), None).total, storage.tags(owner, TagSearchQuery("", none, None, 10, SessionScope.none)), storage.facets(owner, none).tags)
    val answers = (answered("a"), answered("b"))
    assertEquals(answers._1._2, List(Facet("kept", 1), Facet("new-0", 1), Facet("new-1", 1), Facet("synthetic", 1)), "a search reads the tags' row of what is published, not a lineage's counts")
    // `retire` of the claim: its source's entry alone. A unit changes at most two rows and, the last one, the entry:
    // the name of the vectors' stage of the lineage's one part of pieces and a count, two counts, a count and the entry.
    counted.changes.clear()
    storage.retire(worker)
    assertEquals(counted.changes.asScala.toList, List(Units.Retire -> 2, Units.Retire -> 2, Units.Retire -> 2))
    assertEquals((counts(old), counts(next), counts(left), counts(other), s.retirements), (Map.empty[String, Long], after, before, after, 1))
    // The maintenance's `retire`: what a worker that stopped after its switch left.
    counted.changes.clear()
    storage.maintenance.retire.unsafeRunSync()
    assertEquals(counted.changes.asScala.toList, List(Units.Retire -> 2, Units.Retire -> 2, Units.Retire -> 2))
    assertEquals((counts(old), counts(next), counts(left), counts(other), s.retirements), (Map.empty[String, Long], after, Map.empty[String, Long], after, 0))
    assertEquals((answered("a"), answered("b")), answers)
    assertEquals(storage.reading(view => view.range(ChronicleKinds.LTag.page()(None, 100)).size), 6, "the counts the store keeps are those of the two published lineages")
  }}

  test("a generation's tags are bounded by a block of the engine, at its switch: the record of a part of pieces holds a row version for each tag the part changes, the switch two for each tag of the generation and the tags' row; a switch whose block the engine does not take is refused with the store's unit-too-large and publishes nothing, and the same rows are published by a writer whose block holds them") { ClickHouseFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(fixture.engine(), config)
    val s = new ClickHouseStore(config, storage, () => storage)
    storage.start(s.declaration(config), _ => ())
    // 20 pieces of 16 tags each, the most a passage has: 320 distinct tags of nine or ten bytes.
    val (taken, rows) = staged(s, "a", 20, index => List.tabulate(16)(tag => s"tag-$index-$tag"))
    def held: (Int, Int, Int, Int) = storage.reading(view => (view.range(ChronicleKinds.Pub.page()(None, 10)).size, view.range(ChronicleKinds.PubTag.page()(None, 10)).size,
      view.range(ChronicleKinds.LTag.page()(None, 1000)).size, view.range(ChronicleKinds.GCount.page()(None, 1000)).size))
    // A second writer whose blocks hold 300,000 bytes by the engine's measure, which is 512 bytes and its text for a
    // row version (production's hold 256 MiB): the record of the part of pieces, 320 changes of some 630 bytes, fits
    // it; the switch, which deletes the 320 changes and puts 320 counts and the tags' row, some 430,000 bytes, does not.
    val small = fixture.storage(fixture.engine(Engines.Units.copy(bytes = 300000L)), config)
    small.start(s.declaration(config), _ => ())
    val refused = try { small.publishProblems(taken, rows); fail("the switch was not refused") } catch { case error: Throwable if StorageFailure.classOf(error).nonEmpty => error }
    assertEquals((StorageFailure.classOf(refused), StorageFailure.state(refused).orElse(StorageFailure.code(refused))), (Some(StorageFailureClass.UnitTooLarge), Some("unit-too-large")))
    assertEquals(held, (0, 0, 0, 320), "the part of pieces is recorded with its changes of the counts; nothing of the switch exists")
    assertEquals((storage.search("a", lexical(""), None).total, storage.facets("a", none), storage.tags("a", TagSearchQuery("", none, None, 10, SessionScope.none))), (0, FacetsResult(Nil, Nil, Nil), Nil))
    // Made again by the same writer it is refused again, and changes nothing.
    assertEquals(StorageFailure.classOf(intercept[Throwable](small.publishProblems(taken, rows))), Some(StorageFailureClass.UnitTooLarge))
    assertEquals(held, (0, 0, 0, 320))
    // The writer whose block holds the switch publishes the same rows from the parts that are recorded.
    assert(storage.publishProblems(taken, rows))
    assertEquals(held, (1, 1, 320, 0))
    assertEquals(storage.search("a", lexical(""), None).hits.map(_.session.id), List(taken.sessionId))
    assertEquals(storage.tags("a", TagSearchQuery("tag-19-1", none, None, 100, SessionScope.none)), List("tag-19-1", "tag-19-10", "tag-19-11", "tag-19-12", "tag-19-13", "tag-19-14", "tag-19-15").map(Facet(_, 1)))
  }}

  test("the tag catalog pages under a filter's lower bound of the start: the page after a tag keeps the bound, whose value travels beside the cursor's and is not the cursor; every tag of the sessions that pass is listed once and in order, and no tag of a session that began before the bound") { store { s =>
    def published(start: String, tags: List[String]): Unit = {
      val base = Fixtures.snapshot()
      val receipt = s.archive.ingest("a", base.copy(metadata = base.metadata.copy(startedAt = Some(start))))
      s.storePublication(claim(s, "a"), List(IndexedChunk(Chunk(UUID.randomUUID(), receipt.sessionId, "text", "summary", tags, Nil, 0.0), east)))
    }
    published("2026-01-01T00:00:00Z", List("early-1", "early-2"))
    published("2026-03-01T00:00:00Z", List("late-1", "late-2", "late-3"))
    published("2026-04-01T00:00:00Z", List("late-3", "late-4", "late-5"))
    val bounded = none.copy(after = Some("2026-02-01T00:00:00Z"))
    def pages(after: Option[String]): List[List[Facet]] = {
      val found = s.search.tags("a", TagSearchQuery("", bounded, after, 2, SessionScope.none), ReadBudget.unrestricted)
      if (found.isEmpty) Nil else found :: pages(Some(found.last.value))
    }
    assertEquals(pages(None), List(List(Facet("late-1", 1), Facet("late-2", 1)), List(Facet("late-3", 2), Facet("late-4", 1)), List(Facet("late-5", 1), Facet("synthetic", 2))))
    // The same pages without the bound hold the early session's tags too: the bound is what leaves them out.
    assertEquals(s.search.tags("a", TagSearchQuery("early", none, None, 10, SessionScope.none), ReadBudget.unrestricted).map(_.value), List("early-1", "early-2"))
  }}

  test("a scope is bounded for an enabled reader whose indexing is off, by the sessions the reader may read and not by its corpus, which is empty: at 1,000 sessions every read answers nothing, one over it is refused `invalid` in every read, in the port's words, and nothing is charged") {
    ClickHouseAdapter.store({ val base = Fixtures.config(); base.copy(indexingPolicy = base.indexingPolicy.copy(defaultEnabled = false)) }) { contract =>
      val s = contract.asInstanceOf[ClickHouseStore]
      def source(): IngestRequest = { val base = Fixtures.snapshot(); base.copy(source = base.source.copy(producerSessionId = "p-many")) }
      // One source of the reader that carries the id, by an ingest, and 999 more as an ingest of each writes them.
      s.archive.ingest("a", source())
      def carrying(count: Int): Unit = s.storage.writing { view => (1 to count).foreach { _ =>
        val id = UUID.randomUUID()
        view.put(ProducerRow.row("a", id, source().source))
        view.put(SrcByRow.row(HeadDescription("a", id, 1, 0, None, "")))
      } }
      carrying(999)
      val many = SessionScope(Nil, List("p-many"))
      def reads(budget: ReadBudget): List[(String, () => Any)] =
        SearchMode.all.map(mode => s"search $mode" -> (() => { val result = s.search.search("a", SearchQuery("", mode, none, 100, 0), many, Option.when(mode != SearchMode.Lexical)(east), budget); (result.hits, result.total) })) ++
          List[(String, () => Any)]("facets" -> (() => s.search.facets("a", none, many, budget)), "tags" -> (() => s.search.tags("a", TagSearchQuery("", none, None, 10, many), budget)))
      reads(ReadBudget.unrestricted).foreach((name, read) => assertEquals(read(), if (name.startsWith("search")) (Nil, 0) else if (name == "facets") FacetsResult(Nil, Nil, Nil) else Nil, s"$name at the bound"))
      carrying(1)
      val charges = ListBuffer.empty[Long]
      val recording = ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = { charges += bytes; () } })
      reads(recording).foreach { (name, read) =>
        val refusal = intercept[DomainError](read())
        assertEquals((refusal.code, refusal.detail), ("invalid", SessionScopePolicy.tooManySessions), name)
      }
      assertEquals(charges.toList, Nil)
      // A reader that is no enabled user names nothing, whatever the scope holds.
      assertEquals(s.search.search("nobody", lexical(""), many, None, ReadBudget.unrestricted).total, 0)
    }
  }

  test("a scope names at most 1,000 sessions of the reader, both lists together: at the bound every read is answered, one over it is refused `invalid` in every read, in the port's words, and nothing is charged; never cut") { store { s =>
    def source(producer: String): IngestRequest = { val base = Fixtures.snapshot(); base.copy(source = base.source.copy(producerSessionId = producer)) }
    def published(producer: String): UUID = {
      val receipt = s.archive.ingest("a", source(producer))
      s.storePublication(claim(s, "a"), List(IndexedChunk(Chunk(UUID.randomUUID(), receipt.sessionId, "needle", "synthetic", List("tagged"), Nil, 0.0), east)))
      receipt.sessionId
    }
    val (one, other) = (published("p-many"), published("p-other"))
    // 999 more sources of the reader that carry the id, as an ingest of each writes them under the id.
    def carrying(count: Int): Unit = s.storage.writing { view => (1 to count).foreach { _ =>
        val id = UUID.randomUUID()
        view.put(ProducerRow.row("a", id, source("p-many").source))
        view.put(SrcByRow.row(HeadDescription("a", id, 1, 0, None, "")))
      } }
    carrying(999)
    def reads(within: SessionScope, budget: ReadBudget): List[(String, () => Any)] =
      SearchMode.all.map(mode => s"search $mode" -> (() => { val result = s.search.search("a", SearchQuery("", mode, none, 100, 0), within, Option.when(mode != SearchMode.Lexical)(east), budget); (result.hits.map(_.session.id), result.total) })) ++
        List[(String, () => Any)]("facets" -> (() => s.search.facets("a", none, within, budget).tags), "tags" -> (() => s.search.tags("a", TagSearchQuery("", none, None, 10, within), budget)))
    val many = SessionScope(Nil, List("p-many"))
    reads(many, ReadBudget.unrestricted).foreach { (name, read) =>
      val answer = read()
      assertEquals(answer, if (name.startsWith("search")) (List(one), 1) else List(Facet("synthetic", 1), Facet("tagged", 1)), s"$name at the bound: the session's metadata tag and its piece's")
    }
    val charges = ListBuffer.empty[Long]
    val recording = ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = { charges += bytes; () } })
    def refused(within: SessionScope): Unit = reads(within, recording).foreach { (name, read) =>
      val refusal = intercept[DomainError](read())
      // A semantic leg may charge before it reads the scope; this store charges nothing there either.
      assertEquals((refusal.code, refusal.detail), ("invalid", SessionScopePolicy.tooManySessions), name)
    }
    // Both lists are one scope: the 1,000 the id names and one more session by its own id.
    refused(SessionScope(List(other), List("p-many")))
    assertEquals(s.search.search("a", lexical(""), SessionScope(List(one, UUID.randomUUID()), List("p-many", "p-none")), None, ReadBudget.unrestricted).total, 1, "a session named twice is one, and an id that names nothing none")
    carrying(1)
    refused(many)
    assertEquals(charges.toList, Nil)
    // Nothing else changed: a scope within the bound, and no scope.
    assertEquals(s.search.search("a", lexical(""), SessionScope(List(one, other), Nil), None, ReadBudget.unrestricted).total, 2)
    assertEquals(s.search.search("a", lexical(""), None).total, 2)
  }}
}
