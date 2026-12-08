package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import com.mongodb.client.MongoClients
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import org.bson.{BsonDocument, BsonString}
import ponygirls.mongodb.{Doc, MongoFailure, MongoStore, Stored}
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*

/** What only the search index of the MongoDB storage has: what it keeps of a piece ([[SearchEntry]]), with the index
  * entries that a piece of the largest size adds to a unit and the server's own count of them, and what it reads of a
  * published source's scope document ([[SearchPublication]]); and its reads against the in-memory index, which is
  * the port's reference and defines the same lexical language and the same scores: over documents that the suite
  * plants as a publication's units write them ([[MongoSearchCorpus]]), the same sessions by the same pieces with the
  * same scores, counts, facets, tags and charges. */
final class MongoSearchTest extends munit.FunSuite {
  /** The case over a corpus larger than a leg's bound takes 15 s on the development host at a load of 40, and the
    * lane runs its groups side by side. */
  override val munitTimeout: Duration = 2.minutes
  private val none = SearchFilter(None, None, None, None, Nil)
  private def recording(charges: ListBuffer[Long]): ReadBudget = ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = { charges += bytes; () } })
  /** The two stores of a case: the in-memory archive and this storage, started under one configuration. */
  private final class Both(val memory: ContractStore, val storage: MongoStorage) {
    /** What this storage holds of each session's publication: its revision, the runs of its pieces and the pieces. */
    private val held = scala.collection.mutable.Map.empty[UUID, (Int, Vector[PlantedRun], Vector[IndexedChunk])]
    private def stored(owner: String, request: IngestRequest, written: List[IndexedChunk]): (IngestReceipt, UUID) = {
      val receipt = memory.archive.ingest(owner, request)
      val taken = memory.archive.claim(Set(memory.config.profile), ClaimScope.Owner(owner), 300).get
      assertEquals((taken.sessionId, taken.revision), (receipt.sessionId, receipt.revision))
      memory.storePublication(taken, written.map(indexed => indexed.copy(chunk = indexed.chunk.copy(sessionId = receipt.sessionId))))
      receipt -> memory.archive.session(owner, receipt.sessionId).view.generationId.get
    }
    /** A session that `request` describes, published with the pieces `pieces` gives its id: in memory through the
      * archive's ports, and here planted as a switch leaves it, under the same id, generation and chunks. */
    def published(owner: String, request: IngestRequest, pieces: UUID => List[IndexedChunk]): UUID = {
      val receipt = memory.archive.ingest(owner, request)
      val taken = memory.archive.claim(Set(memory.config.profile), ClaimScope.Owner(owner), 300).get
      assertEquals(taken.sessionId, receipt.sessionId)
      val written = pieces(receipt.sessionId)
      memory.storePublication(taken, written)
      val generation = memory.archive.session(owner, receipt.sessionId).view.generationId.get
      storage.writing(MongoSearchCorpus.published(_, owner, receipt.sessionId, memory.headSnapshot(owner, receipt.sessionId), generation, memory.config.profile, written))
      held(receipt.sessionId) = (1, if (written.isEmpty) Vector.empty else Vector(PlantedRun(generation, 0L, written.size.toLong)), written.toVector)
      receipt.sessionId
    }
    /** The next revision of the session `id`, whose metadata is `change` of the head's, published with the first
      * `kept` pieces of what the session has published and then `added`. In memory it is a publication of them all.
      * Here it is what the switch of a version leaves (of a new root, where `kept` is 0): the added pieces under a
      * generation of their own, and the scope document with the runs of the kept pieces and the run of the added
      * ones. The entries of the pieces that are held no longer stay where they are. */
    def continued(owner: String, id: UUID, change: Metadata => Metadata, kept: Int, added: List[IndexedChunk]): Unit = {
      val (revision, runs, pieces) = held(id)
      val head = memory.headSnapshot(owner, id)
      val request = Fixtures.snapshot().copy(source = head.source, expectedRevision = revision, metadata = change(head.metadata))
      val (receipt, generation) = stored(owner, request, pieces.take(kept).toList ++ added)
      assertEquals((receipt.sessionId, receipt.revision), (id, revision + 1))
      val next = runs.filter(_.from < kept).map(run => run.copy(until = math.min(run.until, kept.toLong))) ++ Option.when(added.nonEmpty)(PlantedRun(generation, kept.toLong, kept.toLong + added.size))
      val all = pieces.take(kept) ++ added.map(indexed => indexed.copy(chunk = indexed.chunk.copy(sessionId = id)))
      storage.writing { unit =>
        MongoPlanting.revision(unit, id, receipt.revision, request, None)
        Sources.advance(unit, id, receipt.revision)
        Sources.publish(unit, id, Some(PublishedGeneration(generation, receipt.revision, runs.headOption.fold(generation)(_.generation), if (kept == 0) 0 else 1)))
        MongoSearchCorpus.pieces(unit, owner, id, generation, kept, all.drop(kept))
        SearchReads.published.in(unit).put(MongoSearchCorpus.scope(owner, id, generation, receipt.revision, memory.config.profile, request, next, all.flatMap(_.chunk.tags), current = true, retired = false))
      }
      held(id) = (receipt.revision, next, all)
    }
    /** A search of both stores, each with the charges it made: the answers and the charges are the same, and the
      * scores of a semantic search within what two computations of one cosine differ by. The answer. */
    def search(reader: String, q: SearchQuery, scope: SessionScope, vector: Option[List[Double]]): SearchResult = {
      val (ours, theirs) = (ListBuffer.empty[Long], ListBuffer.empty[Long])
      val expected = memory.search.search(reader, q, scope, vector, recording(theirs))
      val found = storage.search(reader, q, scope, vector, recording(ours))
      val what = s"$reader ${q.mode} '${q.query}' ${q.filter} $scope offset ${q.offset} limit ${q.limit}"
      if (q.mode == SearchMode.Semantic) {
        def unscored(result: SearchResult): SearchResult = result.copy(hits = result.hits.map(hit => hit.copy(chunks = hit.chunks.map(_.copy(score = 0.0)), score = 0.0)))
        assertEquals(unscored(found), unscored(expected), what)
        found.hits.zip(expected.hits).foreach { (one, other) => assertEqualsDouble(one.score, other.score, 1e-9, what); assertEquals(one.chunks.map(_.score), List(one.score), what) }
      } else {
        assertEquals(found, expected, what)
        assertEquals(ours.toList, theirs.toList, what)
      }
      found
    }
    /** The facets and the first two pages of the tag catalog of both stores, with their charges: the same. */
    def counted(reader: String, filter: SearchFilter, scope: SessionScope): FacetsResult = {
      val (ours, theirs) = (ListBuffer.empty[Long], ListBuffer.empty[Long])
      val what = s"$reader $filter $scope"
      val facets = storage.facets(reader, filter, scope, recording(ours))
      assertEquals(facets, memory.search.facets(reader, filter, scope, recording(theirs)), what)
      def page(of: SearchIndex, budget: ReadBudget, query: String, after: Option[String]): List[Facet] = of.tags(reader, TagSearchQuery(query, filter, after, 4, scope), budget)
      for (query <- List("", "tag", "TAG-1", "a")) {
        val first = page(storage, recording(ours), query, None)
        assertEquals(first, page(memory.search, recording(theirs), query, None), s"$what '$query'")
        assertEquals(page(storage, recording(ours), query, first.lastOption.map(_.value)), page(memory.search, recording(theirs), query, first.lastOption.map(_.value)), s"$what '$query' after ${first.lastOption}")
      }
      assertEquals(ours.toList, theirs.toList, what)
      facets
    }
  }
  private def both(config: Config)(run: Both => Unit): Unit = MongoFixture { fixture =>
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    MongoSearchCorpus.laid(storage)
    MemoryAdapter.store(config)(memory => run(new Both(memory, storage)))
  }
  private val ascii: Vector[String] = (('a' to 'z') ++ ('0' to '9')).map(_.toString).toVector
  /** A letter of four bytes that folds to itself and is no letter of [[ascii]]: an ideograph beyond U+FFFF. */
  private def letter(index: Int): String = new String(Character.toChars(0x20000 + index))
  private def scalars(text: String): Int = text.codePointCount(0, text.length)
  /** A piece of the largest size the profile admits whose document holds as many words that differ as such a piece
    * can: a fragment of `Fragments.maxBytes` bytes of the 36 words of one byte and then words of two bytes, a byte
    * between two words; a summary of single letters, a scalar between two; and every tag the same. */
  private def largest: Chunk = {
    val double = (for (first <- ascii; second <- ascii) yield first + second).take((Fragments.maxBytes - 2 * ascii.size + 1) / 3)
    val summary = Vector.tabulate((ProblemPassages.summaryScalars + 1) / 2)(letter)
    val tagged = (ProblemPassages.tagScalars + 1) / 2
    val tags = List.tabulate(ProblemPassages.maximumTags)(tag => Vector.tabulate(tagged)(word => letter(summary.size + tag * tagged + word)).mkString(" "))
    Chunk(UUID.randomUUID(), UUID.randomUUID(), (ascii ++ double).mkString(" "), summary.mkString(" "), tags, Nil, 0.0)
  }
  private def document(entry: SearchEntry, key: String): BsonDocument = Doc((List("_id" -> Doc.text(key), SearchEntry.Owner -> Doc.text("a")) ++ entry.fields)*)

  test("a piece of the largest size the profile admits has 1 707 words that differ, each once in its entry, and adds 1 708 index entries to the unit that writes it; its fields are under 64 KiB") {
    val piece = largest
    assertEquals((piece.text.getBytes(UTF_8).length, scalars(piece.summary) <= ProblemPassages.summaryScalars, piece.tags.size, piece.tags.forall(scalars(_) <= ProblemPassages.tagScalars)),
      (Fragments.maxBytes, true, ProblemPassages.maximumTags, true))
    // One word more in any of the three is beyond its bound: the fragment is full, and a summary and a tag end with a word.
    assert(scalars(piece.summary) + 2 > ProblemPassages.summaryScalars && piece.tags.forall(tag => scalars(tag) + 2 > ProblemPassages.tagScalars))
    val entry = SearchEntry.of(piece)
    assertEquals((entry.words.size, entry.words.distinct.size, entry.entries), (1707, 1707, 1708))
    assertEquals(entry.words, SearchWords.of(SearchWords.document(piece)))
    assertEquals(entry.counted.map(_._2).distinct, Vector(1))
    assertEquals(entry.id, piece.id)
    val stored = Stored("words", document(entry, "key"))
    assertEquals((stored.texts(SearchEntry.Words), stored.text(SearchEntry.Id)), (entry.words, piece.id.toString))
    assertEquals(entry.words.map(stored.nested(SearchEntry.Counts).int), entry.counted.map(_._2))
    val bytes = new org.bson.RawBsonDocument(document(entry, "key"), new org.bson.codecs.BsonDocumentCodec()).getByteBuffer.remaining()
    assert(bytes < 64 * 1024, s"$bytes bytes")
  }

  test("an entry holds each word of its piece's text, summary and tags once, with the number of times it stands there: the sum of the counts of a text's words is the piece's score by chronicle.SearchWords, over generated pieces and texts") {
    val random = new scala.util.Random(20261208L)
    val words = Vector("copper", "Copper", "COPPER", "bridge", "brücke", "BRÜCKE", "ΣΟΦΟΣ", "σοφος", "σοφοσ", "İstanbul", "i̇stanbul", "istanbul", "straße", "STRASSE", "x1", "1x", "42", "٤٢", "½", "中文",
      "naïve", "e\u0301te\u0301", "été", "a_b", "a-b", "rock'n'roll", "🙂", "C++", "ǅ", "ǆ", "\u0391\u0031\u03a3", "\u0391\u03a3\u0031\u0391", "\u0391\u03a3\u02b0", letter(1))
    val separators = Vector(" ", "  ", ",", "; ", "\n", "\t", " - ", "/", "… ", "\u00a0", " (", "\"", "' ", "!")
    def text(count: Int): String = List.fill(count)(words(random.nextInt(words.size)) + separators(random.nextInt(separators.size))).mkString
    val pieces = List.fill(40)(Chunk(UUID.randomUUID(), UUID.randomUUID(), text(random.nextInt(8)), text(random.nextInt(4)), List.fill(random.nextInt(3))(words(random.nextInt(words.size))), Nil, 0.0))
    val texts = List("", "!!!", " - ", "absentword", "copper absentword") ++ words ++ List.fill(60)(text(1 + random.nextInt(3)))
    var matched = 0
    for (piece <- pieces; asked <- texts) {
      val entry = SearchEntry.of(piece)
      val (counts, needles) = (entry.counted.toMap, SearchWords.of(asked).distinct)
      assertEquals(entry.words.distinct, entry.words)
      val score = if (asked.isEmpty) Some(0.0) else if (needles.isEmpty) None else Option.when(needles.forall(counts.contains))(needles.map(counts).sum.toDouble)
      assertEquals(score, SearchWords.query(asked).score(SearchWords.document(piece)), s"the text ${asked.map(char => f"\\u${char.toInt}%04x").mkString} of the piece ${SearchWords.document(piece)}")
      if (asked.nonEmpty && score.nonEmpty) matched += 1
    }
    assert(matched > 200, s"only $matched of the generated texts matched a piece")
    // A piece without a word: an entry all the same, which the index holds once.
    val bare = SearchEntry.of(Chunk(UUID.randomUUID(), UUID.randomUUID(), " … ", "", Nil, Nil, 0.0))
    assertEquals((bare.counted, bare.entries), (Vector.empty[(String, Int)], 2))
  }

  test("the index entries that an entry counts are the keys the server holds of its document: the `_id` and one of the words' index for each word, one for a piece without a word") { MongoFixture { fixture =>
    val collection = "search_entries"
    val store: MongoStore = fixture.store()
    store.direct.prepare()
    store.direct.ensure(collection, Seq(SearchEntry.owned))
    val entries = List(largest, Chunk(UUID.randomUUID(), UUID.randomUUID(), "copper Copper bridge", "a copper bridge", List("bridge", "Tag"), Nil, 0.0), Chunk(UUID.randomUUID(), UUID.randomUUID(), "", "", Nil, Nil, 0.0)).map(SearchEntry.of)
    assertEquals(entries.map(_.entries), List(1708, 5, 2))
    store.write(_.in(collection).insertAll(entries.zipWithIndex.map((entry, index) => document(entry, s"key-$index"))))
    val client = MongoClients.create(fixture.db.server.uri)
    val keys = try client.getDatabase(fixture.db.name).runCommand(new BsonDocument("validate", new BsonString(collection)), classOf[BsonDocument]).getDocument("keysPerIndex") finally client.close()
    assertEquals(keys.getNumber("_id_").longValue + keys.getNumber(SearchEntry.owned.name).longValue, entries.map(_.entries.toLong).sum)
    assertEquals(keys.getNumber("_id_").longValue, entries.size.toLong)
  }}

  test("the publication of a scope document is read by its fields as the switch writes them; a document without one of them, with one of another type or with an id that is no canonical UUID is stored-row") {
    val (source, generation) = (UUID.randomUUID(), UUID.randomUUID())
    val written = Doc("_id" -> Doc.text(source.toString), SearchPublication.Owner -> Doc.text("a"), SearchPublication.Generation -> Doc.text(generation.toString), SearchPublication.Revision -> Doc.int(3),
      SearchPublication.Current -> Doc.flag(true), SearchPublication.Retired -> Doc.flag(false), SearchPublication.Described -> Doc.long(417L))
    val read = SearchPublication.of(Stored("published", written))
    assertEquals(read, SearchPublication(source, generation, 3, current = true, retired = false, 417L))
    assertEquals(read.view, chronicle.api.ContentView(3, Some(generation)))
    def broken(change: BsonDocument => Unit): Unit = {
      val document = written.clone()
      change(document)
      assertEquals(intercept[MongoFailure](SearchPublication.of(Stored("published", document))).kind, MongoFailure.Kind.StoredRow)
    }
    SearchPublication.shown.foreach(field => broken { document => document.remove(field); () })
    broken { document => document.put(SearchPublication.Revision, Doc.long(3L)); () }
    broken { document => document.put(SearchPublication.Described, Doc.int(417)); () }
    broken { document => document.put(SearchPublication.Generation, Doc.text(generation.toString.toUpperCase)); () }
    broken { document => document.put("_id", Doc.text("1-1-1-1-1")); () }
  }

  test("the lexical rule of the store is the port's reference of it, chronicle.SearchWords, over generated texts: every text finds the sessions that the in-memory index finds, by the same pieces with the same scores, in the port's order, and charges the same") { both(Fixtures.config()) { stores =>
    val random = new scala.util.Random(20261204L)
    val words = Vector("copper", "Copper", "COPPER", "bridge", "brücke", "Brücke", "BRÜCKE", "ΣΟΦΟΣ", "σοφος", "σοφοσ", "İstanbul", "i̇stanbul", "istanbul", "straße", "STRASSE", "x1", "1x", "42", "٤٢", "½",
      "中文", "日本語", "naïve", "e\u0301te\u0301", "été", "a_b", "a-b", "a.b", "rock'n'roll", "🙂", "key=value", "C++", "ǅ", "ǆ", "Ω", "ω", "tab\there", "\u00e9", "E\u0301",
      // Words that the port's fold and `java.lang.String.toLowerCase` fold differently: a capital sigma after a
      // digit, and one before a digit and before a modifier letter.
      "\u0391\u0031\u03a3", "\u0391\u03a3\u0031\u0391", "\u0391\u03a3\u02b0")
    val separators = Vector(" ", "  ", ",", "; ", "\n", "\t", " - ", "/", "… ", " — ", "\u00a0", " (", ") ", "\"", "' ", "!", "? ")
    def text(count: Int): String = List.fill(count)(words(random.nextInt(words.size)) + separators(random.nextInt(separators.size))).mkString
    val sessions = List.fill(6)(stores.published("a", Fixtures.snapshot(), id =>
      List.fill(5)(IndexedChunk(Chunk(UUID.randomUUID(), id, text(1 + random.nextInt(6)), text(random.nextInt(3)), List.fill(random.nextInt(3))(words(random.nextInt(words.size))), Nil, 0.0), ProblemPublicationFixtures.vector))))
    val texts = List("", "!!!", " - ", "absentword", "copper absentword") ++ words ++ List.fill(60)(text(1 + random.nextInt(3)))
    var matched = 0
    texts.foreach { query =>
      val result = stores.search("a", SearchQuery(query, SearchMode.Lexical, none, 100, 0), SessionScope.none, None)
      assert(result.hits.map(_.session.id).toSet.subsetOf(sessions.toSet))
      if (result.hits.nonEmpty && query.nonEmpty) matched += 1
    }
    assert(matched > 40, s"only $matched of the generated texts matched a piece")
    assertEquals(stores.search("a", SearchQuery("", SearchMode.Lexical, none, 100, 0), SessionScope.none, None).total, 6)
  }}

  /** A corpus of the owner `a` of more pieces than a leg's bound, and a session of the owner `b`: words of a small
    * vocabulary, so that a word stands in a seventh of the pieces, and one word in every piece, once or twice, so
    * that more pieces match it than a leg holds; vectors of three numbers that single precision
    * holds, one piece in ten with the same one; projects, branches, starts and tags that filters tell apart; and a
    * producer's session id that several sessions carry. The sessions of `a`. */
  private def corpus(stores: Both, random: scala.util.Random): Vector[UUID] = {
    def word(): String = s"word${random.nextInt(40)}"
    val twin = List(0.25, -0.5, 0.75)
    def vector(): List[Double] = if (random.nextInt(10) == 0) twin else List.fill(3)(random.nextGaussian().toFloat.toDouble)
    def session(owner: String, index: Int): UUID = {
      val base = Fixtures.snapshot()
      val request = base.copy(source = base.source.copy(producerSessionId = s"producer-${index % 6}", subagentId = Option.when(index % 4 == 0)(s"agent-$index")),
        metadata = base.metadata.copy(project = Option.when(index % 5 != 0)(s"project-${index % 4}"), gitBranch = Option.when(index % 7 != 0)(s"branch-${index % 3}"),
          startedAt = Option.when(index % 6 != 0)(f"2026-01-${1 + index % 28}%02dT00:00:00Z"), tags = List(s"meta-${index % 5}", "Shared", s"tag-${index % 3}")))
      stores.published(owner, request, id => List.fill(26)(IndexedChunk(Chunk(UUID.randomUUID(), id, (List.fill(6)(word()) ++ List.fill(1 + random.nextInt(2))("common")).mkString(" "), s"${word()} ${word()}", List(s"tag-${random.nextInt(6)}"), Nil, 0.0), vector())))
    }
    session("b", 1000)
    Vector.tabulate(48)(session("a", _))
  }
  private val filters = List(none, none.copy(project = Some("project-1")), none.copy(gitBranch = Some("branch-2")), none.copy(tags = List("tag-1", "Shared")), none.copy(tags = List("meta-3")),
    none.copy(after = Some("2026-01-10T00:00:00Z")), none.copy(before = Some("2026-01-10T00:00:00Z")), none.copy(after = Some("2026-01-05T00:00:00Z"), before = Some("2026-01-20T00:00:00Z"), project = Some("project-2")),
    none.copy(project = Some("absent")))

  test("a semantic and a hybrid search over a corpus of more pieces than a leg's bound answer what the in-memory index answers: the same window, the same sessions by the same pieces in the same order, the same counts and pages, under each filter and scope; a lexical search, the facets and the tag catalog of the same corpus too") { both(Fixtures.config()) { stores =>
    val random = new scala.util.Random(20261208L)
    val sessions = corpus(stores, random)
    assert(sessions.size * 26 > SearchPolicy.candidatesPerLeg)
    def wanted(): Option[List[Double]] = Some(List.fill(3)(random.nextGaussian().toFloat.toDouble))
    val scopes = List(SessionScope.none, SessionScope(sessions.take(7).toList, Nil), SessionScope(Nil, List("producer-2", "producer-5", "producer-none")),
      SessionScope(List(sessions(3), UUID.randomUUID()), List("producer-0")), SessionScope(List(UUID.randomUUID()), Nil))
    val texts = List("", "!!!", "word3", "word3 word7", "word1 word2 word3", "word11 absent", "WORD5 word5", "common", "common word8")
    for (mode <- SearchMode.all; text <- texts; scope <- scopes) {
      val vector = Option.when(mode != SearchMode.Lexical)(wanted()).flatten
      val whole = stores.search("a", SearchQuery(text, mode, none, 100, 0), scope, vector)
      // The pages of the same search are the whole, cut.
      val paged = Iterator.from(0, 7).map(offset => stores.search("a", SearchQuery(text, mode, none, 7, offset), scope, vector)).takeWhile(_.hits.nonEmpty).take(8).toList
      assertEquals(paged.flatMap(_.hits), whole.hits.take(56), s"$mode '$text' $scope")
    }
    for (mode <- SearchMode.all; text <- List("", "word3", "word9 word4"); filter <- filters; scope <- scopes.take(2)) stores.search("a", SearchQuery(text, mode, filter, 20, 0), scope, Option.when(mode != SearchMode.Lexical)(wanted()).flatten)
    // The window holds a leg's bound of pieces, and the search of the empty text counts the sessions among them.
    val window = stores.search("a", SearchQuery("", SearchMode.Semantic, none, 100, 0), SessionScope.none, wanted())
    assertEquals((window.countScope, window.rankingLimit), (SearchCountScope.CandidateWindow, Some(SearchPolicy.candidatesPerLeg)))
    assertEquals(stores.search("a", SearchQuery("", SearchMode.Lexical, none, 100, 0), SessionScope.none, None).total, sessions.size)
    for (filter <- filters; scope <- scopes) stores.counted("a", filter, scope)
    // The other owner's corpus is its own, and a reader without a session has none.
    assertEquals(stores.search("b", SearchQuery("", SearchMode.Hybrid, none, 10, 0), SessionScope.none, wanted()).total, 1)
    assertEquals(stores.search("c", SearchQuery("word3", SearchMode.Hybrid, none, 10, 0), SessionScope(sessions.take(2).toList, Nil), wanted()).total, 0)
    assertEquals(stores.counted("c", none, SessionScope.none), FacetsResult(Nil, Nil, Nil))
  }}

  test("a search entry is of the corpus exactly while a run of its source's scope document holds it: the entries of a staged generation, of a replaced lineage and of the pieces that a version wrote again contribute no hit, no score, no place in a window, no count and no tag, before the switches and after them") { both(Fixtures.config()) { stores =>
    val random = new scala.util.Random(20261209L)
    val east = List(1.0, 0.0, 0.0)
    def vector(): List[Double] = List.fill(3)(random.nextGaussian().toFloat.toDouble)
    def piece(text: String, tag: String, of: List[Double]): IndexedChunk = IndexedChunk(Chunk(UUID.randomUUID(), new UUID(0L, 0L), text, "summary", List(tag), Nil, 0.0), of)
    def pieces(count: Int, tag: String)(id: UUID): List[IndexedChunk] = List.tabulate(count)(index => piece(s"copper bridge $index", tag, vector())).map(indexed => indexed.copy(chunk = indexed.chunk.copy(sessionId = id)))
    val versioned = stores.published("a", Fixtures.snapshot(), pieces(8, "root-tag"))
    val replaced = stores.published("a", Fixtures.snapshot(), pieces(6, "old-tag"))
    val plain = stores.published("a", Fixtures.snapshot(), pieces(4, "plain-tag"))
    // What no run names: of each source a generation whose every piece matches each text of the case better than a
    // published one and stands at the query's own vector.
    def unnamed(source: UUID, from: Int): Unit = stores.storage.writing(MongoSearchCorpus.pieces(_, "a", source, UUID.randomUUID(), from, List.fill(4)(piece("copper copper copper bridge bridge", "unnamed-tag", east))))
    def same(what: String): Unit = {
      for (mode <- SearchMode.all; text <- List("", "copper", "copper bridge", "bridge 5"); scope <- List(SessionScope.none, SessionScope(List(versioned, plain), Nil)))
        stores.search("a", SearchQuery(text, mode, none, 10, 0), scope, Option.when(mode != SearchMode.Lexical)(east))
      stores.counted("a", none, SessionScope.none)
      assertEquals(stores.storage.search("a", SearchQuery("copper", SearchMode.Lexical, none, 10, 0), SessionScope.none, None, ReadBudget.unrestricted).hits.map(_.score).toSet, Set(1.0), what)
    }
    same("published roots")
    List(versioned -> 5, replaced -> 0, plain -> 0).foreach(unnamed(_, _))
    same("with staged generations")
    // A version of the first source: its first five pieces stay, and four pieces take the place of the last three.
    stores.continued("a", versioned, _.copy(project = Some("continued"), tags = List("later")), 5, List.tabulate(4)(index => piece(s"copper tunnel $index", "version-tag", vector())))
    // A new root of the second source, which replaces its lineage.
    stores.continued("a", replaced, identity, 0, List.tabulate(3)(index => piece(s"copper quarry $index", "new-tag", vector())))
    same("after the switches")
    assertEquals(stores.storage.facets("a", none, SessionScope.none, ReadBudget.unrestricted).tags.map(_.value).toSet, Set("later", "new-tag", "plain-tag", "root-tag", "synthetic", "version-tag"))
    // The hit of the continued session by the text of a piece that its version wrote again is the version's piece.
    val tunnel = stores.search("a", SearchQuery("tunnel", SearchMode.Lexical, none, 10, 0), SessionScope.none, None)
    assertEquals(tunnel.hits.map(hit => (hit.session.id, hit.session.view.revision, hit.chunks.head.text)), List((versioned, 2, "copper tunnel 0")))
    assertEquals(stores.search("a", SearchQuery("bridge 6", SearchMode.Lexical, none, 10, 0), SessionScope.none, None).hits.map(_.session.id), Nil, "a piece that the version wrote again is found no more")
    List(versioned -> 9, replaced -> 3).foreach(unnamed(_, _))
    same("with generations staged after the switches")
    // What the store holds beside the published pieces: every entry that was ever written.
    assertEquals(stores.storage.reading(unit => SearchReads.words.in(unit).count(Doc(), None)), (8 + 6 + 4 + 12 + 4 + 3 + 8).toLong)
  }}

  test("the tag catalog pages under a filter's lower bound of the start: the page after a tag keeps the bound, every tag of the sessions that pass is listed once and in order, and no tag of a session that began before the bound") { both(Fixtures.config()) { stores =>
    def published(start: String, tags: List[String]): Unit = {
      val base = Fixtures.snapshot()
      stores.published("a", base.copy(metadata = base.metadata.copy(startedAt = Some(start))), id => List(IndexedChunk(Chunk(UUID.randomUUID(), id, "text", "summary", tags, Nil, 0.0), List(1.0, 0.0, 0.0))))
      ()
    }
    published("2026-01-01T00:00:00Z", List("early-1", "early-2"))
    published("2026-03-01T00:00:00Z", List("late-1", "late-2", "late-3"))
    published("2026-04-01T00:00:00Z", List("late-3", "late-4", "late-5"))
    val bounded = none.copy(after = Some("2026-02-01T00:00:00Z"))
    def pages(after: Option[String]): List[List[Facet]] = {
      val found = stores.storage.tags("a", TagSearchQuery("", bounded, after, 2, SessionScope.none), ReadBudget.unrestricted)
      assertEquals(found, stores.memory.search.tags("a", TagSearchQuery("", bounded, after, 2, SessionScope.none), ReadBudget.unrestricted))
      if (found.isEmpty) Nil else found :: pages(Some(found.last.value))
    }
    assertEquals(pages(None), List(List(Facet("late-1", 1), Facet("late-2", 1)), List(Facet("late-3", 2), Facet("late-4", 1)), List(Facet("late-5", 1), Facet("synthetic", 2))))
    assertEquals(stores.storage.tags("a", TagSearchQuery("early", none, None, 10, SessionScope.none), ReadBudget.unrestricted).map(_.value), List("early-1", "early-2"))
    // A cursor and a query that begin as an operator of the server's does are texts like any other.
    assertEquals(stores.storage.tags("a", TagSearchQuery("$late", none, Some("$early"), 10, SessionScope.none), ReadBudget.unrestricted), Nil)
    assertEquals(stores.storage.tags("a", TagSearchQuery("", none, Some("$early"), 2, SessionScope.none), ReadBudget.unrestricted).map(_.value), List("early-1", "early-2"))
  }}

  /** A storage of a database of its own, started under `config` and `limits`, with the stand-in's collections. */
  private def started(config: Config, limits: Limits)(run: MongoStorage => Unit): Unit = MongoFixture { fixture =>
    val storage = fixture.storage(fixture.store(), config, limits, UnitSeam.none)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    MongoSearchCorpus.laid(storage)
    run(storage)
  }
  private val east = List(1.0, 0.0, 0.0)
  private def carrying(producer: String): IngestRequest = { val base = Fixtures.snapshot(); base.copy(source = base.source.copy(producerSessionId = producer)) }
  /** Sources of `owner` without a publication that carry the producer's session id, as an ingest of each leaves them. */
  private def unpublished(storage: MongoStorage, owner: String, producer: String, count: Int): Unit =
    storage.writing(unit => (1 to count).foreach(_ => MongoSearchCorpus.source(unit, owner, UUID.randomUUID(), carrying(producer), None)))
  private def published(storage: MongoStorage, owner: String, request: IngestRequest, pieces: List[(String, List[String])]): UUID = {
    val id = UUID.randomUUID()
    storage.writing(MongoSearchCorpus.published(_, owner, id, request, UUID.randomUUID(), storage.knownProfiles.head, pieces.map((text, tags) => IndexedChunk(Chunk(UUID.randomUUID(), id, text, "summary", tags, Nil, 0.0), east))))
    id
  }
  /** Every read of the port under a scope, by its name: a search of the empty text in each mode, the facets' tags and
    * a page of the tag catalog. */
  private def reads(storage: MongoStorage, reader: String, within: SessionScope, budget: ReadBudget): List[(String, () => Any)] =
    SearchMode.all.map(mode => s"search $mode" -> (() => { val result = storage.search(reader, SearchQuery("", mode, none, 100, 0), within, Option.when(mode != SearchMode.Lexical)(east), budget); (result.hits.map(_.session.id), result.total) })) ++
      List[(String, () => Any)]("facets" -> (() => storage.facets(reader, none, within, budget).tags), "tags" -> (() => storage.tags(reader, TagSearchQuery("", none, None, 10, within), budget)))
  private def refused(storage: MongoStorage, reader: String, within: SessionScope): Unit = {
    val charges = ListBuffer.empty[Long]
    reads(storage, reader, within, recording(charges)).foreach { (name, read) =>
      val refusal = intercept[DomainError](read())
      assertEquals((refusal.code, refusal.detail), ("invalid", SessionScopePolicy.tooManySessions), name)
    }
    assertEquals(charges.toList, Nil)
  }

  test("a scope names at most 1,000 sessions of the reader, both lists together: at the bound every read is answered, one over it is refused `invalid` in every read, in the port's words, and nothing is charged; never cut") { started(Fixtures.config(), Limits.production) { storage =>
    val (one, other) = (published(storage, "a", carrying("p-many"), List("needle" -> List("tagged"))), published(storage, "a", carrying("p-other"), List("needle" -> Nil)))
    unpublished(storage, "a", "p-many", 999)
    // The other owner's sources of the id are no sessions of the reader's scope.
    unpublished(storage, "b", "p-many", 5)
    val many = SessionScope(Nil, List("p-many"))
    reads(storage, "a", many, ReadBudget.unrestricted).foreach { (name, read) =>
      assertEquals(read(), if (name.startsWith("search")) (List(one), 1) else List(Facet("synthetic", 1), Facet("tagged", 1)), s"$name at the bound: the session's metadata tag and its piece's")
    }
    // Both lists are one scope: the 1,000 the id names and one more session by its own id.
    refused(storage, "a", SessionScope(List(other), List("p-many")))
    assertEquals(storage.search("a", SearchQuery("", SearchMode.Lexical, none, 100, 0), SessionScope(List(one, UUID.randomUUID()), List("p-many", "p-none")), None, ReadBudget.unrestricted).total, 1,
      "a session named twice is one, and an id that names nothing none")
    unpublished(storage, "a", "p-many", 1)
    refused(storage, "a", many)
    // Nothing else changed: a scope within the bound, and no scope.
    assertEquals(storage.search("a", SearchQuery("", SearchMode.Lexical, none, 100, 0), SessionScope(List(one, other), Nil), None, ReadBudget.unrestricted).total, 2)
    assertEquals(storage.search("a", SearchQuery("", SearchMode.Lexical, none, 100, 0), SessionScope.none, None, ReadBudget.unrestricted).total, 2)
    assertEquals(reads(storage, "b", many, ReadBudget.unrestricted).map((_, read) => read()), List((Nil, 0), (Nil, 0), (Nil, 0), Nil, Nil), "the other owner's five sessions of the id are published nowhere")
  }}

  test("a scope is bounded for an enabled reader whose indexing is off, by the sessions the reader may read and not by its corpus, which is empty: at 1,000 sessions every read answers nothing, one over it is refused `invalid` in every read and nothing is charged; a reader that is no enabled user names nothing") {
    started({ val base = Fixtures.config(); base.copy(indexingPolicy = base.indexingPolicy.copy(defaultEnabled = false)) }, Limits.production) { storage =>
      published(storage, "a", carrying("p-many"), List("needle" -> List("tagged")))
      unpublished(storage, "a", "p-many", 999)
      val many = SessionScope(Nil, List("p-many"))
      reads(storage, "a", many, ReadBudget.unrestricted).foreach((name, read) => assertEquals(read(), if (name.startsWith("search")) (Nil, 0) else Nil, s"$name at the bound"))
      assertEquals(reads(storage, "a", SessionScope.none, ReadBudget.unrestricted).map((_, read) => read()), List((Nil, 0), (Nil, 0), (Nil, 0), Nil, Nil), "indexing is off: no corpus")
      unpublished(storage, "a", "p-many", 1)
      refused(storage, "a", many)
      storage.writing(Users.enable(_, "a", false))
      assertEquals(storage.search("a", SearchQuery("", SearchMode.Lexical, none, 100, 0), many, None, ReadBudget.unrestricted).total, 0)
      assertEquals((storage.facets("a", none, many, ReadBudget.unrestricted), storage.tags("a", TagSearchQuery("", none, None, 10, many), ReadBudget.unrestricted)), (FacetsResult(Nil, Nil, Nil), Nil))
      List(SearchMode.Semantic, SearchMode.Hybrid).foreach(mode => assertEquals(intercept[DomainError](storage.search("a", SearchQuery("", mode, none, 10, 0), many, Some(east), ReadBudget.unrestricted)).code, "unauthorized"))
    }
  }

  test("a stored document that this store's units do not write fails the read that reads it, a storage failure of the class Fault and the state stored-row, and no other read: a scope document whose folds are not as many as its tags, one whose label is no flag, an entry that holds a word without its count") { started(Fixtures.config(), Limits.production) { storage =>
    def stored(read: => Any, what: String): Unit = {
      val failure = intercept[StorageFailure](read)
      assertEquals((failure.failureClass, failure.state), (StorageFailureClass.Fault, Some("stored-row")), what)
    }
    val (uneven, labelled) = (published(storage, "a", Fixtures.snapshot(), List("copper bridge" -> List("made"))), published(storage, "b", Fixtures.snapshot(), List("copper" -> Nil)))
    def changed(collection: Collection, id: String)(change: BsonDocument => Unit): Unit = storage.writing { unit =>
      val document = collection.in(unit).get(id).get
      change(document)
      collection.in(unit).put(document)
    }
    def tags(reader: String): List[Facet] = storage.tags(reader, TagSearchQuery("", none, None, 10, SessionScope.none), ReadBudget.unrestricted)
    def lexical(reader: String, text: String): Int = storage.search(reader, SearchQuery(text, SearchMode.Lexical, none, 10, 0), SessionScope.none, None, ReadBudget.unrestricted).total
    assertEquals((tags("a"), tags("b"), lexical("a", "copper"), lexical("b", "copper")), (List(Facet("made", 1), Facet("synthetic", 1)), List(Facet("synthetic", 1)), 1, 1))
    // Folds that are not as many as the tags: the tag catalog reads them; the facets and a search do not.
    changed(SearchReads.published, uneven.toString) { document => document.put(SearchPublication.Folds, Doc.texts(List("made"))); () }
    stored(tags("a"), "the tag catalog")
    assertEquals((storage.facets("a", none, SessionScope.none, ReadBudget.unrestricted).tags, lexical("a", "copper"), tags("b")), (List(Facet("made", 1), Facet("synthetic", 1)), 1, List(Facet("synthetic", 1))))
    // A label that is no flag: every read that asks the corpus as a whole.
    changed(SearchReads.published, labelled.toString) { document => document.put(SearchPublication.Current, Doc.text("true")); () }
    stored(tags("b"), "the tag catalog")
    stored(storage.facets("b", none, SessionScope.none, ReadBudget.unrestricted), "the facets")
    stored(storage.search("b", SearchQuery("", SearchMode.Semantic, none, 10, 0), SessionScope.none, Some(east), ReadBudget.unrestricted), "a semantic search")
    stored(lexical("b", "copper"), "the search that returns the session")
    // An entry that holds a word without its count: the searches for that word, and for no other.
    val entry = storage.reading(unit => SearchReads.words.in(unit).first(ponygirls.mongodb.Query(Doc(SearchEntry.Source -> Doc.text(uneven.toString)))).get.getString("_id").getValue)
    changed(SearchReads.words, entry) { document => document.getDocument(SearchEntry.Counts).remove("copper"); () }
    stored(lexical("a", "copper"), "a search for the word")
    stored(lexical("a", "copper bridge"), "a search for the word and another")
    stored(storage.search("a", SearchQuery("copper", SearchMode.Hybrid, none, 10, 0), SessionScope.none, Some(east), ReadBudget.unrestricted), "a hybrid search for the word")
    assertEquals((lexical("a", "bridge"), lexical("a", "")), (1, 1))
  }}

  test("a statement of a read under an admitted budget is ended by the server at the bound of the storage's limits and the read fails DeadlineExceeded with nothing returned, where the same read without a budget answers; production's bound is five seconds") {
    assertEquals((SearchLimits.production, Limits.production.search), (SearchLimits(5.seconds), SearchLimits(5.seconds)))
    val config = { val base = Fixtures.config(); base.copy(embedding = base.embedding.copy(dimensions = 256)) }
    started(config, Limits.production.copy(search = SearchLimits(1.milli))) { storage =>
      val random = new scala.util.Random(7L)
      def vector(): List[Double] = List.fill(256)(random.nextGaussian())
      val profile = storage.knownProfiles.head
      (1 to 40).foreach { _ =>
        val id = UUID.randomUUID()
        storage.writing(MongoSearchCorpus.published(_, "a", id, Fixtures.snapshot(), UUID.randomUUID(), profile, List.fill(100)(IndexedChunk(Chunk(UUID.randomUUID(), id, "copper bridge", "summary", Nil, Nil, 0.0), vector()))))
      }
      val admitted = ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = () })
      val reads = List[(String, ReadBudget => Int)]("a lexical search" -> (budget => storage.search("a", SearchQuery("copper", SearchMode.Lexical, none, 10, 0), SessionScope.none, None, budget).total),
        "a semantic search" -> (budget => storage.search("a", SearchQuery("", SearchMode.Semantic, none, 10, 0), SessionScope.none, Some(vector()), budget).total))
      reads.foreach { (name, read) =>
        assertEquals(intercept[StorageFailure](read(admitted)).failureClass, StorageFailureClass.DeadlineExceeded, name)
        assertEquals(read(ReadBudget.unrestricted), 40, name)
      }
    }
  }

  test("the hints of the archive's tag fields offer the tags of what is published beside the heads' own: those whose fold begins with the prefix's, by fold and then by value, the first of the limit, with a tag left out for its size told; unavailable while a publication of the reader's corpus is stale, and the heads' tags alone while indexing is off") {
    val clock = java.time.Clock.fixed(java.time.Instant.parse("2026-12-08T00:00:00Z"), java.time.ZoneOffset.UTC)
    def tagged(tags: List[String]): IngestRequest = { val base = Fixtures.snapshot(); base.copy(metadata = base.metadata.copy(tags = tags)) }
    def hints(storage: MongoStorage): MongoExpressionHints = new MongoExpressionHints(storage, storage.activity(ActivityClaimOrderView.default, clock), clock)
    val long = "tag-" + "x" * ExpressionHintBounds.literalBytes
    def planted(storage: MongoStorage): (UUID, UUID) = {
      val first = published(storage, "a", tagged(List("head-tag", "Shared")), List("one" -> List("made", "Shared", long, ""), "two" -> List("Zed")))
      val second = published(storage, "a", tagged(List("other")), List("three" -> List("Made-2")))
      published(storage, "b", tagged(List("theirs")), List("four" -> List("private")))
      // A head newer than its publication: the head's own tags are the new revision's, the published ones stay.
      storage.writing { unit => MongoPlanting.revision(unit, second, 2, tagged(List("newer")), None); Sources.advance(unit, second, 2) }
      (first, second)
    }
    started(Fixtures.config(), Limits.production) { storage =>
      val (_, second) = planted(storage)
      val store = hints(storage)
      def read(field: HintField, prefix: String, limit: Int): (List[String], Boolean) = { val found = store.read("a", ExpressionHintTarget.Archive(), Some(field), prefix, limit); (found.values, found.truncated) }
      assertEquals(read(HintField.Tag, "", 20), (List("head-tag", "made", "Made-2", "newer", "Shared", "Zed"), true), "the empty tag and the long one are left out, and told")
      assertEquals(read(HintField.Tags, "", 20), read(HintField.Tag, "", 20))
      assertEquals(read(HintField.Tag, "MA", 20), (List("made", "Made-2"), false))
      assertEquals(read(HintField.Tag, "tag-", 20), (Nil, true))
      assertEquals(read(HintField.Tag, "", 2), (List("head-tag", "made"), true))
      assertEquals(read(HintField.Tag, "z", 1), (List("Zed"), false))
      assertEquals(store.read("b", ExpressionHintTarget.Archive(), Some(HintField.Tag), "", 20).values, List("private", "theirs"))
      assertEquals(store.read("c", ExpressionHintTarget.Archive(), Some(HintField.Tag), "", 20).values, Nil)
      // A stale publication of the reader's corpus: the tag fields are refused, another field and another reader are not.
      def labelled(current: Boolean, retired: Boolean): Unit = storage.writing { unit =>
        val document = SearchReads.published.in(unit).get(second.toString).get
        document.put(SearchPublication.Current, Doc.flag(current)); document.put(SearchPublication.Retired, Doc.flag(retired))
        SearchReads.published.in(unit).put(document)
      }
      labelled(current = false, retired = false)
      List(HintField.Tag, HintField.Tags).foreach(field => assertEquals(intercept[DomainError](read(field, "", 20)).code, "unavailable"))
      assertEquals(read(HintField.Project, "", 20), (List("project"), false))
      assertEquals(store.read("b", ExpressionHintTarget.Archive(), Some(HintField.Tag), "", 20).values, List("private", "theirs"))
      labelled(current = false, retired = true)
      assertEquals(read(HintField.Tag, "", 20)._1, List("head-tag", "made", "Made-2", "newer", "Shared", "Zed"), "a retired publication is not stale")
      storage.writing(Users.enable(_, "a", false))
      assertEquals(intercept[DomainError](read(HintField.Tag, "", 20)).code, "unauthorized")
      assertEquals(intercept[DomainError](store.read("nobody", ExpressionHintTarget.Archive(), None, "", 20)).code, "unauthorized")
    }
    started({ val base = Fixtures.config(); base.copy(indexingPolicy = base.indexingPolicy.copy(defaultEnabled = false)) }, Limits.production) { storage =>
      planted(storage)
      assertEquals(hints(storage).read("a", ExpressionHintTarget.Archive(), Some(HintField.Tag), "", 20).values, List("head-tag", "newer", "Shared"))
    }
  }
}
