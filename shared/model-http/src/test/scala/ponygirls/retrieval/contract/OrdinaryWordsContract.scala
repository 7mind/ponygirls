package ponygirls.retrieval.contract

import ponygirls.auth.{IndexingChoice, IndexingPolicy}
import ponygirls.retrieval.*
import java.time.Instant

/** Word and fusion examples of the ordinary retrieval port. No reference interpreter or adapter's ranking is used
  * to construct the answers. Inherited by RetrievalContractTest so each store runs the same examples. */
private[retrieval] trait OrdinaryWordsContract extends BackendSuite {
  import ControlledFixtures.*
  import RetrievalMode.{Hybrid, Lexical, Semantic}

  private type Row = (String, String, Double) // source id, chunk id, score, in page order
  private def rows(page: RetrievalPage): List[Row] = page.hits.map(h => (h.id, h.chunk.id, h.score))
  private def chunk(id: String, text: String): InputChunk = InputChunk(id, text, provenance)
  private def fields(id: String, body: String, segments: String*): InputChunk =
    InputChunk.withSegments(id, body, provenance, segments.toVector)
  private def doc(id: String, chunks: InputChunk*): SourceProjection =
    source(id, "", Set("reader")).copy(chunks = chunks.toList)
  private def corpus(sources: SourceProjection*): IndexUnderTest = {
    val index = fixture(None).index
    index.unit(_.putAll(sources))
    index
  }
  private def lexPage(index: IndexUnderTest, text: String, offset: Int, limit: Int, total: Long)(expected: Row*): Unit = {
    val page = index.search(query(Lexical).copy(text = text, offset = offset, limit = limit))
    assertEquals(rows(page), expected.toList, text)
    assertEquals((page.total, page.countScope, page.rankingLimit, page.pending), (total, CountScope.ExactMatches, None, 0L), text)
  }
  private def lex(index: IndexUnderTest, text: String)(expected: Row*): Unit =
    lexPage(index, text, 0, 100, expected.size.toLong)(expected*)

  private def exampleCorpus(): IndexUnderTest = corpus(
      doc("A", chunk("z", "Red fox runs runs"), chunk("a", "red fox")),
      doc("B", chunk("x", "fox red running")), doc("C", chunk("x", "red the fox")),
      doc("D", chunk("x", "blue fox")), doc("E", chunk("x", "the!")),
      doc("F", chunk("z", "red"), chunk("a", "fox")),
      doc("H", chunk("x", "red red fox")).copy(audience = Set("other")), doc("J"))

  List[(String,List[Row])](
    "red fox" -> List(("A", "z", 2), ("B", "x", 2), ("C", "x", 2)),
    "runs running run" -> List(("A", "z", 2), ("B", "x", 1)),
    "\"red fox\"" -> List(("A", "z", 2)),
    "\"red the fox\"" -> List(("C", "x", 2)),
    "\"red fox\" oR blue" -> List(("A", "z", 2), ("D", "x", 1)),
    "fox -red" -> List(("D", "x", 1), ("F", "a", 1)),
    "-fox" -> List(("E", "x", 0), ("F", "z", 0)),
    "red or fox run" -> List(("A", "z", 3), ("B", "x", 2), ("C", "x", 1), ("F", "z", 1)),
    "" -> List(("A", "z", 0), ("B", "x", 0), ("C", "x", 0), ("D", "x", 0), ("E", "x", 0), ("F", "z", 0))).foreach { (text,expected) =>
    test(s"Ordinary lexical: A–J scoped heads for [$text]") { lex(exampleCorpus(),text)(expected*) }
  }
  List(" ", "!!!", "the", "-the", "or", "\"\"", "\"or\"").foreach { text =>
    test(s"Ordinary lexical: no effective term in [$text]") { lex(exampleCorpus(),text)() }
  }
  test("Ordinary lexical: exact totals past the page and delivery visibility independent of a text match") {
    val index=exampleCorpus()
    lexPage(index, "red fox", 1, 1, 3)(("B", "x", 2))
    lexPage(index, "red fox", 3, 1, 3)()
    // Visibility reauthorizes the source, not a match of the query's text (even in a chunkless source).
    assert(index.visible(query(Lexical).copy(text = "red fox"), "J"))
    assert(!index.visible(query(Lexical).copy(text = "red fox"), "H"))
  }

  test("Ordinary lexical: ASCII whitespace separates items; punctuation runs, unclosed quotes and touching dashes") {
    val index = corpus(doc("A", chunk("z", "red fox")), doc("B", chunk("x", "fox red")), doc("C", chunk("x", "red quick fox")))
    for (separator <- List(' ', '\t', '\r', '\n', '\f', '\u000b'))
      lex(index, s"red${separator}fox")(("A", "z", 2), ("B", "x", 2), ("C", "x", 2))
    for (separator <- List('/', '\u00a0', '\u3000', '\u2028', '\ud800'))
      lex(index, s"red${separator}fox")(("A", "z", 2))
    lex(index, "\"the red the fox the")(("C", "x", 2))
    lex(index, "--\"the red fox\"")(("B", "x", 0), ("C", "x", 0))
    lex(index, "OR red or red OR OR")(("A", "z", 1), ("B", "x", 1), ("C", "x", 1))
  }

  test("Ordinary lexical: NUL separates document terms") {
    val index = corpus(doc("A", chunk("z", "CAFÉ42\u0000橋")), doc("B", chunk("x", "cafe42 橋")))
    lex(index, "café42 橋")(("A", "z", 2))
  }

  List(Lexical, Semantic, Hybrid).foreach { mode =>
    test(s"Ordinary query admission: NUL is invalid in $mode after profile and vector checks") {
      val index = fixture().index
      index.put(doc("A", chunk("z", "red fox"))); index.publishAll()
      val q = query(mode).copy(text = "red\u0000fox")
      assertEquals(intercept[RetrievalError](index.search(q)).code, "invalid")
    }
  }
  test("Ordinary query admission: unavailable precedes a hybrid NUL refusal") {
    val q = query(Hybrid).copy(text = "red\u0000fox")
    assertEquals(intercept[RetrievalError](fixture(None).index.search(q)).reason, Some(UnavailableReason.NotConfigured))
    assertEquals(intercept[RetrievalError](fixture().index.read(_.search(q, None))).reason, Some(UnavailableReason.EmbeddingFailed))
  }

  test("Ordinary lexical: one complete multibyte word including at maximum query length") {
    val long = "界" * 1500
    val longest = "橋" * RetrievalUnit.MaxQueryLength
    val index = corpus(doc("A", chunk("z", s"$long $long")), doc("B", chunk("x", long.dropRight(1) + "橋")),
      doc("C", chunk("x", longest)), doc("D", chunk("x", longest.dropRight(1) + "界")))
    lex(index, long)(("A", "z", 2))
    lex(index, longest)(("C", "x", 1))
  }

  test("Ordinary lexical: overlapping witnesses, page-spanning and late raw positions, exponent and fraction words") {
    val index = corpus(doc("A", chunk("z", "fox fox fox")), doc("B", chunk("x", "fox")),
      doc("C", chunk("x", "red the " * 16384 + "red the fox")), doc("D", chunk("x", "abc " * 255 + "red fox")),
      doc("E", chunk("x", "1.2e30 and 1/2")))
    lex(index, "\"fox fox\"")(("A", "z", 3))
    lex(index, "\"red the fox\"")(("C", "x", 16386))
    lex(index, "\"red fox\"")(("D", "x", 2))
    lex(index, "\"1 2e30\"")(("E", "x", 3))
    lex(index, "\"1 2\"")(("E", "x", 3))
  }

  test("Ordinary lexical: independently folded words, Unicode 16 letter and digit classes, no normalization") {
    val index = corpus(doc("A", chunk("z", "İstanbul αΣ E\u0301cole x²y½z कि Ⓐ")),
      doc("B", chunk("x", "istanbul ασ école xyz क a")), doc("C", chunk("x", "red\ud802\udd40")),
      doc("D", chunk("x", "red\u1c8a")), doc("E", chunk("x", "café٤٢")))
    lex(index, "stanbul")(("A", "z", 1))
    lex(index, "istanbul")(("B", "x", 1))
    lex(index, "ας")(("A", "z", 1))
    lex(index, "ασ")(("B", "x", 1))
    lex(index, "cole")(("A", "z", 1))
    lex(index, "école")(("B", "x", 1))
    lex(index, "\"x y z\"")(("A", "z", 3))
    lex(index, "कि ⓐ")(("A", "z", 2))
    lex(index, "red")(("C", "x", 1))
    lex(index, "CAFÉ٤٢")(("E", "x", 1))
    lex(index, "café")()
  }

  test("Ordinary lexical: typed compounds ask for plain words only; a phrase fits one stream and counts original spans once") {
    val index = corpus(doc("A", chunk("z", "HTTPServer sha256Sum PostgresArchiveIndex from_json RunRuns the runs")),
      doc("B", chunk("x", "http server sha256 sum ArchiveIndex fromJson")))
    lex(index, "HTTPServer")(("A", "z", 1))
    lex(index, "\"http server\"")(("A", "z", 2), ("B", "x", 2))
    lex(index, "\"httpserver server\"")()
    lex(index, "sha256Sum")(("A", "z", 1))
    lex(index, "\"sha256 sum\"")(("A", "z", 2), ("B", "x", 2))
    lex(index, "\"ArchiveIndex\"")(("B", "x", 1))
    lex(index, "\"archive index\"")(("A", "z", 2), ("B", "x", 2))
    lex(index, "fromJson")(("B", "x", 1))
    lex(index, "run")(("A", "z", 3))
  }

  test("Ordinary lexical: items can cross fields of one chunk and a phrase can cross tags within their one field") {
    val index = corpus(doc("A", fields("z", "display only", "red", "fox", "")),
      doc("B", fields("x", "body", "body", "summary", "red fox")),
      doc("C", fields("z", "value 1", "red"), fields("a", "value 2", "fox")),
      doc("D", fields("x", "red fox")))
    lex(index, "red fox")(("A", "z", 2), ("B", "x", 2))
    lex(index, "\"red fox\"")(("B", "x", 2))
    lex(index, "display")()
    lex(index, "-fox")(("C", "z", 0), ("D", "x", 0))
  }

  // Every hybrid example uses a one-source vector window and a one-chunk word window. The query vector is axis 0.
  private def window(): IndexUnderTest = fixture(Some(profile), 1).index
  private val orthogonal = List(0.0, 1.0, 0.0)
  private val opposite = List(-1.0, 0.0, 0.0)
  private def publishDoc(index: IndexUnderTest, s: SourceProjection, vectors: List[Double]*): String = index.unit { u =>
    u.put(s)
    val work = u.claim(60, Instant.now()).get
    assertEquals((work.sourceId, work.chunks), (s.id, s.chunks))
    u.accept(work, 0, vectors.toList)
    u.publish(work)
  }
  private def hybridPage(index: IndexUnderTest, text: String, pending: Long): RetrievalPage = {
    val page = index.search(query(Hybrid).copy(text = text))
    assertEquals((page.countScope, page.rankingLimit, page.pending), (CountScope.CandidateWindow, Some(2), pending), text)
    page
  }
  private def hybrid(index: IndexUnderTest, text: String, pending: Long)(expected: Row*): RetrievalPage = {
    val page = hybridPage(index, text, pending)
    assertEquals((rows(page), page.total), (expected.toList, expected.size.toLong), text)
    page
  }

  test("Ordinary hybrid: positive word window, no lexical reciprocal for listing, wordless or negative-only matches") {
    val index = window()
    publishDoc(index, doc("A", chunk("z", "blue")), vector)
    publishDoc(index, doc("B", chunk("x", "running")), orthogonal)
    hybrid(index, "runs", 0)(("B", "x", 1d/61 + 1d/62), ("A", "z", 1d/61))
    val tail = index.search(query(Hybrid).copy(text = "runs", offset = 1, limit = 1))
    assertEquals((rows(tail), tail.total, tail.countScope, tail.rankingLimit, tail.pending),
      (List(("A", "z", 1d/61)), 2L, CountScope.CandidateWindow, Some(2), 0L))
    List("-blue", "!!!", "").foreach(text => hybrid(index, text, 0)(("A", "z", 1d/61)))
    lex(index, "-blue")(("B", "x", 0))
    // The operator stays part of the word plan. Neither it nor a failed positive condition vetoes a vector hit.
    hybrid(index, "runs -blue", 0)(("B", "x", 1d/61 + 1d/62), ("A", "z", 1d/61))
    assertEquals(rows(index.search(query(Semantic).copy(text = "runs -blue"))), List(("A", "z", 1.0)))
  }

  test("Ordinary hybrid: rank both legs on the union of chunks before grouping, even positive vector-only candidates") {
    val index = window()
    // A/z is nearest but the better word hit A/a alone enters through the word window. Both tied final scores
    // count both reciprocals; the group returns ordinal zero, not the chunk whose id sorts first.
    publishDoc(index, doc("A", chunk("z", "run"), chunk("a", "runs running")), vector, opposite)
    hybrid(index, "run", 0)(("A", "z", 1d/62 + 1d/61))
  }

  test("Ordinary hybrid: typed minus only forbids its lexical clause and ACL is applied before both windows") {
    val index = window()
    publishDoc(index, doc("H", chunk("x", "copper copper copper")).copy(audience = Set("other")), vector)
    publishDoc(index, doc("A", chunk("z", "copper tunnel")), orthogonal)
    publishDoc(index, doc("B", chunk("x", "copper")), opposite)
    // The invisible publication is strictly closest and strongest. Its newer, pending edit is outside scope too.
    index.put(doc("H", chunk("x", "copper copper copper copper")).copy(version = "v2", audience = Set("other")))
    hybrid(index, "copper -tunnel", 0)(("B", "x", 1d/61 + 1d/62), ("A", "z", 1d/61))
    lex(index, "copper -tunnel")(("B", "x", 1))
  }

  test("Ordinary hybrid: compare encoded source key, then ordinal before cutting equal-distance and equal-credit windows") {
    for ((winner, loser) <- List(
      ("a", "aa"),
      // Actual encoded-key prefix YWJj vs YWJj0IA. Concatenating ':' + chunk key reverses their order.
      ("abc", "abc\u0400"),
      // The order here is *not* UUID order: compare the base64url of each complete text id.
      ("00400000-0000-0000-0000-000000000000", "00300000-0000-0000-0000-000000000000"))) {
      val index = window()
      publishDoc(index, doc(loser, chunk("a", "red")), opposite)
      publishDoc(index, doc(winner, chunk("z", "red"), chunk("a", "red")), opposite, opposite)
      hybrid(index, "", 0)((winner, "z", 1d/61))
      hybrid(index, "red", 0)((winner, "z", 2d/61))
      // A semantic hit reports the similarity itself, even when negative (no lexical or RRF score).
      assertEquals(rows(index.search(query(Semantic).copy(text = "-red"))), List((winner, "z", -1.0)))
    }
  }

  test("Ordinary hybrid: a pending head changes lexical immediately, but the hybrid score and segments name the publication") {
    val index = window()
    val first = doc("A", fields("z", "runs", "runs", "summary", "red fox"))
    val firstGen = publishDoc(index, first, vector)
    val next = doc("A", fields("z", "blue", "blue", "other", "red")).copy(version = "version-2")
    index.put(next)
    lex(index, "run")()
    lex(index, "blue")(("A", "z", 1))
    lex(index, "\"red fox\"")()
    for (q <- List("run", "\"red fox\"")) {
      val old = hybrid(index, q, pending = 1)(("A", "z", 2d/61)).hits.head
      assertEquals((old.version, old.generation, old.chunk), (first.version, firstGen, first.chunks.head))
    }
    index.publishAll()
    for (q <- List("run", "\"red fox\"")) {
      val fresh = hybrid(index, q, 0)(("A", "z", 1d/61)).hits.head
      assertNotEquals(fresh.generation, firstGen)
      assertEquals((fresh.version, fresh.chunk), (next.version, next.chunks.head))
    }
    hybrid(index, "blue", 0)(("A", "z", 2d/61))
  }

  test("Ordinary lexical: opting in exposes the parked version's fields without another projection; publication keeps its owners") {
    val f = fixture(Some(profile), 1)
    val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
    val index = f.open(Some(profile), 1, Some(policy))
    val oldOwner = f.namespace + "-writer"; val editor = f.namespace + "-editor"
    val old = doc("A", chunk("z", "blue")).copy(owners = Set(oldOwner))
    publishDoc(index, old, vector)
    val lexQuery = query(Lexical).copy(text = "fox")
    val hybridQuery = query(Hybrid).copy(text = "fox")
    val priorHead = index.search(query(Lexical).copy(text = "blue")).hits.head
    val published = hybrid(index, "fox", 0)(("A", "z", 1d/61)).hits.head
    f.backend.choose(policy, editor, IndexingChoice.Disable)
    val next = doc("A", fields("z", "fox fox", "fox", "fox", "")).copy(version = "version-2", owners = Set(editor))
    index.put(next)
    lex(index, "fox")()
    assert(!index.visible(lexQuery, "A"))
    assert(index.read(_.visible(hybridQuery, published)))
    hybrid(index, "fox", 0)(("A", "z", 1d/61))
    f.backend.choose(policy, editor, IndexingChoice.Enable)
    lex(index, "fox")(("A", "z", 2))
    lex(index, "\"fox fox\"")() // The two words in the display body are in separate lexical fields.
    val current = index.search(lexQuery).hits.head
    assertEquals((current.version, current.chunk), (next.version, next.chunks.head))
    assert(index.read(_.visible(lexQuery, current))); assert(!index.read(_.visible(lexQuery, priorHead)))
    hybrid(index, "fox", pending = 1)(("A", "z", 1d/61))
    f.backend.choose(policy, oldOwner, IndexingChoice.Disable)
    assert(index.visible(lexQuery, "A")); assert(!index.read(_.visible(hybridQuery, published)))
    hybrid(index, "fox", pending = 1)()
  }

  claimCase("Ordinary lexical: raw segment replay identity includes original spelling, order, and empty fields; a conflict leaves the claim intact") {
    val index = window()
    val original = doc("A", fields("z", "embedding body", "Red fox", ""))
    index.put(original)
    val work = index.claim().get
    assertEquals(work.chunks, original.chunks)
    index.put(original)
    assertEquals(index.read(_.outstanding(List(original))).projection, Set.empty[String])
    for (segments <- List(Vector("red fox", ""), Vector("Red fox"), Vector("", "Red fox"), Vector("Red", "fox"))) {
      val changed = doc("A", fields("z", "embedding body", segments*))
      assertEquals(index.read(_.outstanding(List(changed))).projection, Set("A"))
      assertEquals(intercept[RetrievalError](index.put(changed)).code, "conflict")
    }
    assertEquals(intercept[RetrievalError](index.put(doc("B", fields("x", "valid body", "invalid\ud800")))).code, "invalid")
    index.unit { u => u.requireCurrent(work); u.accept(work, 0, List(vector)); u.publish(work) }
    lex(index, "\"red fox\"")(("A", "z", 2))
    lex(index, "embedding")()
    val hit = hybrid(index, "\"red fox\"", 0)(("A", "z", 2d/61)).hits.head
    assertEquals((hit.version, hit.chunk), (original.version, original.chunks.head))
  }
}
