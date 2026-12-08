package chronicle.storage.mongodb

import chronicle.{Fragments, ProblemPassages, SearchWords}
import chronicle.api.Chunk
import com.mongodb.client.MongoClients
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import org.bson.{BsonDocument, BsonString}
import ponygirls.mongodb.{Doc, MongoFailure, MongoStore, Stored}

/** What only the search index of the MongoDB storage has: what it keeps of a piece ([[SearchEntry]]), with the index
  * entries that a piece of the largest size adds to a unit and the server's own count of them, and what it reads of a
  * published source's scope document ([[SearchPublication]]). */
final class MongoSearchTest extends munit.FunSuite {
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
}
