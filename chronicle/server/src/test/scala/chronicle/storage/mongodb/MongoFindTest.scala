package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import com.mongodb.ConnectionString
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.locks.LockSupport
import org.bson.{BsonDocument, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.mongodb.{CutProxy, MongoEndpoint, MongoStore, ServerSuite}
import scala.concurrent.duration.*
import scala.util.{Random, Try}

/** Find within a session and the context of a message on the MongoDB storage (`Find`): what the contracts cannot
  * arrange on this store. A text is pieces here, each with a slice of its fold and what follows the slice: Find over
  * generated texts and literals whose occurrences lie across the slices, against the port's rule; the context over
  * generated anchors and budgets in texts of several pieces, against the in-memory reader. Both across the appends
  * of an epoch and of the revision that their view names and of no later one; a message of megabytes and a read's
  * answers that do not grow with it; a read's unit that answers of one state while a revision lands and while an
  * ingest is in flight; what the reads cost, the time bound their statements travel with and what a read that the
  * store ended for its time is answered as. What every store has of the two reads is SessionMessageSearchContract's and
  * MessageContextContract's, whose MongoDB legs run the cases this storage has the parts for. */
final class MongoFindTest extends munit.FunSuite with SessionReadsFixtures with MongoContentFixtures {
  override val munitTimeout: Duration = 3.minutes
  protected def adapter: StoreAdapter = MongoAdapter
  private def view(revision: Int): ContentView = ContentView(revision, None)
  /** A budget whose first charge runs `work`, on a thread of its own, while the read's unit is open. */
  private def meanwhile(work: => Unit): ReadBudget = {
    var fired = false
    ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = if (!fired) { fired = true; elsewhere(work) } })
  }
  /** Every page of a Find from its first: the hits in their order, and the number of pages. */
  private def pages(storage: MongoStorage, id: UUID, of: ContentView, literal: String, limit: Int): (List[MessageSearchHit], Int) = {
    var (hits, count, cursor, more) = (List.empty[MessageSearchHit], 0, Option.empty[String], true)
    while (more) {
      val page = storage.searchSessionMessages("a", id, of, literal, cursor, limit)
      assert(page.hits.size <= limit && (page.hits.nonEmpty || count == 0)); assertEquals(page.view, of)
      // A page goes on after the one before it: a Find that did not would never end.
      assert(page.hits.headOption.forall(hit => hits.lastOption.forall(_.position < hit.position)), s"the page after position ${hits.lastOption.map(_.position)} begins at ${page.hits.headOption.map(_.position)}")
      hits ++= page.hits; count += 1; cursor = page.nextCursor; more = cursor.nonEmpty
    }
    hits -> count
  }
  private def locators(hits: List[MessageSearchHit]): Long = hits.map(hit => ReadBudget.bytes(Wire.encode(MessageSearchHit.codecJson, hit))).sum
  private def excerpts(result: MessageContextResult): Long = result.excerpts.map(excerpt => ReadBudget.bytes(Wire.encode(ContextExcerpt.codecJson, excerpt))).sum
  private def bytes(text: String): Int = text.getBytes(UTF_8).length
  private def row(fields: (String, Long)*): Long = ReadBudget.bytes(Json.obj(fields.map((name, value) => name -> Json.fromLong(value))*))
  private def charged(read: ReadBudget => Any): List[Long] = { val taken = new Charged; read(taken.budget); taken.taken }

  test("Find gives one locator for each message that contains the literal, in the order of the positions across the appends of an epoch and page after page from its cursor, of the revision its view names and of no later one; the context of a message reads the messages beside it and ends where its view's revision ends") { MongoFixture { fixture =>
    val storage = started(fixture, small)
    val of = identity()
    val all = (0 until 120).map(index => s"m$index" -> (s"text of message $index" + (if (index % 7 == 0) " with a Needle é" else ""))).toList
    val id = List(50, 100, 120).zipWithIndex.map((count, head) => storage.ingest("a", revision(of, head, all.take(count))).sessionId).head
    assertEquals((1 to 3).map(number => revisionOf(storage, id, number).base), Vector(1, 1, 1))
    def matching(count: Int): List[MessageSearchHit] = (0 until count by 7).map(index => MessageSearchHit(s"m$index", index)).toList
    assertEquals(pages(storage, id, view(3), "NEEDLE É", 5), matching(120) -> 4)
    assertEquals(pages(storage, id, view(3), "needle", 100), matching(120) -> 1)
    assertEquals(pages(storage, id, view(1), "needle", 3), matching(50) -> 3)
    assertEquals(pages(storage, id, view(2), "a needle", 100), matching(100) -> 1)
    assertEquals(pages(storage, id, view(3), "no such text", 5), Nil -> 1)
    // A literal that every message holds in several of its pieces is one locator a message, page after page.
    assertEquals(pages(storage, id, view(3), "e", 9)._1.map(_.position), (0 until 120).toList)
    assertEquals(pages(storage, id, view(2), "T", 100)._1.map(_.position), (0 until 100).toList)
    // A page that ends at the last message of the first revision, and the page from its cursor, which the second added.
    val first = storage.searchSessionMessages("a", id, view(3), "needle", None, 8)
    assertEquals(first.hits.last, MessageSearchHit("m49", 49))
    assertEquals(storage.searchSessionMessages("a", id, view(3), "needle", first.nextCursor, 2).hits, List(MessageSearchHit("m56", 56), MessageSearchHit("m63", 63)))
    // A cursor is of its reader, its session, its view and its literal.
    assertEquals(intercept[DomainError](storage.searchSessionMessages("a", id, view(2), "needle", first.nextCursor, 8)).code, "invalid")
    assertEquals(intercept[DomainError](storage.searchSessionMessages("a", id, view(3), "needle é", first.nextCursor, 8)).code, "invalid")
    // The context of an anchor in the first revision's last message: four messages a side, across what the second added.
    def context(anchor: Span, of: ContentView): MessageContextResult = storage.readMessageContext("a", id, of, anchor, 2048, 2048)
    val across = context(Span("m49", 0, 4), view(3))
    assertEquals(across.excerpts.map(excerpt => (excerpt.source.messagePosition, excerpt.source.messageId, excerpt.role, excerpt.text)),
      (45 to 53).map(index => (index, s"m$index", if (index % 2 == 0) "user" else "assistant", all(index)._2)).toList)
    assertEquals((across.anchor, across.previous, across.next), (PassageSourceSpan("m49", 49, 0, 4), Some(Span("m45", 0, 0)), Some(Span("m53", bytes(all(53)._2), bytes(all(53)._2)))))
    // Of the view whose revision ends with that message, the same anchor has nothing after it.
    val ending = context(Span("m49", 0, 4), view(1))
    assertEquals((ending.excerpts.map(_.source.messagePosition), ending.next), ((45 to 49).toList, None))
    // The first message that a later revision added, backwards into the earlier one's; a view that holds no such message.
    assertEquals(context(Span("m100", 5, 5), view(3)).excerpts.map(_.source.messagePosition), (96 to 104).toList)
    assertEquals(intercept[DomainError](context(Span("m100", 5, 5), view(2))).code, "not-found")
  }}

  test("Find holds the port's rule for generated texts and literals, in texts whose folds are many slices: a message is found exactly when its stored text matches the literal under the archive's fold, whatever lies across the slices: a sigma and its final form, a dotted capital I, letters whose fold is longer than they are, scalars of the supplementary planes, a NUL, and a literal that the server must not take for the name of a field") { MongoFixture { fixture =>
    val storage = started(fixture, small)
    val random = new Random(20261208L)
    val alphabet = Vector("a", "B", "é", "É", "Σ", "σ", "ς", "İ", "i", "\u0307", "😀", "𝒳", "界", " ", "$", "$fold", "\"", "\\", "ß", "ǅ", "\u0000", "needle", "Ω", "x")
    def text(symbols: Int): String = Vector.fill(symbols)(alphabet(random.nextInt(alphabet.size))).mkString
    val texts = Vector.tabulate(70)(index => if (index % 9 == 4) "" else text(1 + random.nextInt(60)))
    val request = revision(identity(), 0, texts.zipWithIndex.map((value, index) => s"m$index" -> value).toList)
    val id = storage.ingest("a", request).sessionId
    val stored = SnapshotProjection(request).messages.map(_.text)
    assert(keys(fixture, Pieces.collection).size > 5 * texts.size, "a text is several pieces, each with a slice of its fold")
    /** Literals that texts hold, as they are written and in another case, and literals that are made of the alphabet. */
    def flipped(literal: String): String = if (random.nextBoolean()) literal.toUpperCase(java.util.Locale.ROOT) else literal.toLowerCase(java.util.Locale.ROOT)
    def part(of: String): Option[String] = {
      val points = of.codePoints().toArray
      Option.when(points.nonEmpty) { val from = random.nextInt(points.length); new String(points, from, 1 + random.nextInt(math.min(12, points.length - from))) }
    }
    val literals = (texts.flatMap(part) ++ texts.flatMap(part).map(flipped) ++ Vector.fill(40)(text(1 + random.nextInt(3))) ++ Vector("$", "$fold", "$$", "$$ROOT", "$_id", "σ", "ς", "Σ", "i\u0307", "İ", "ss", "ǆ", "\u0000", "\\u0000", "u0000"))
      .distinct.filter(literal => Try(SessionMessageSearchPolicy.validate(literal, None, 100)).isSuccess)
    assert(literals.size > 100)
    literals.foreach { literal =>
      val expected = stored.zipWithIndex.collect { case (value, position) if SessionMessageSearchPolicy.matches(value, literal) => position }
      assertEquals(pages(storage, id, view(1), literal, 25)._1.map(_.position), expected, s"the literal ${literal.map(char => f"U+${char.toInt}%04X").mkString(" ")}")
    }
    assert(literals.count(literal => stored.exists(SessionMessageSearchPolicy.matches(_, literal))) > 60 && literals.exists(literal => !stored.exists(SessionMessageSearchPolicy.matches(_, literal))))
    // The longest fold of a literal, 2 048 NULs as the archive stores them, where it begins at the last bytes of a
    // slice of its text's fold and at the first of the next: it lies whole in the piece where it begins.
    val nuls = "\u0000" * SessionMessageSearchPolicy.maximumQueryBytes
    val slice = 4096
    val sliced = beside(fixture, Limits.production.copy(content = ContentLimits.production.copy(pieceBytes = slice, foldBytes = slice)))
    val long = revision(identity(), 0, (0 until 12).map(index => s"n$index" -> ("p" * (slice - 6 + index) + (if (index % 2 == 0) nuls else nuls.drop(1)) + "tail")).toList)
    val wide = sliced.ingest("a", long).sessionId
    assertEquals(pages(sliced, wide, view(1), nuls, 3)._1.map(_.position), List(0, 2, 4, 6, 8, 10))
    assertEquals(pages(sliced, wide, view(1), nuls.drop(5) + "TAIL", 100)._1.map(_.position), (0 until 12).toList)
    assertEquals(pages(sliced, wide, view(1), "P" + nuls.drop(1), 100)._1.map(_.position), (0 until 12).toList)
    assertEquals(TextFold.fold(SnapshotProjection.text(nuls)).getBytes(UTF_8).length, Cut.FoldLookahead)
    assertEquals(fixture.db.rows("ch_message_pieces").filter(_.getString("_id").getValue.startsWith(wide.toString)).map(_.getString("fold").getValue.length).max, slice + Cut.FoldLookahead)
  }}

  test("the context of a message holds the port's rule for generated anchors and budgets in texts of several pieces: the excerpts, the anchor and the two continuations are the in-memory reader's, and an anchor that is none is refused as it refuses it; the read charges the view first, then its own rows, and last the excerpts that it returns") { MongoFixture { fixture =>
    val storage = started(fixture, small)
    val random = new Random(8121208L)
    val alphabet = Vector("a", "b", "é", "😀", "界", "e\u0301", " ", "\"", "\\", "\n", "\u0001", "\u0000", "Z")
    def text(symbols: Int): String = Vector.fill(symbols)(alphabet(random.nextInt(alphabet.size))).mkString
    val texts = Vector(text(70), "", text(3), text(120), "", "", text(1), text(45), text(200), "", text(9), text(30), "😀", text(60))
    val request = revision(identity(), 0, texts.zipWithIndex.map((value, index) => s"m$index" -> value).toList)
    val id = storage.ingest("a", request).sessionId
    val stored = SnapshotProjection(request).messages
    val budgets = Vector(0, 4, 5, 7, 16, 17, 64, 300, 2048)
    var (answered, refusals) = (0, Map.empty[String, Int])
    (0 until 260).foreach { _ =>
      val message = stored(random.nextInt(stored.size))
      val size = bytes(message.text)
      val start = random.nextInt(size + 3)
      val anchor = Span(if (random.nextInt(40) == 0) "absent" else message.id, start, start + (if (random.nextInt(3) == 0) 0 else random.nextInt(12)))
      val (before, after) = (budgets(random.nextInt(budgets.size)), budgets(random.nextInt(budgets.size)))
      val expected = Try(DummyMessageContext.read(id, view(1), stored, anchor, before, after, ReadBudget.unrestricted)).toEither.left.map { case error: DomainError => error.code; case other => throw other }
      val taken = new Charged
      val found = Try(storage.readMessageContext("a", id, view(1), anchor, before, after, taken.budget)).toEither.left.map { case error: DomainError => error.code; case other => throw other }
      assertEquals(found, expected, s"$anchor with $before before and $after after")
      found match {
        case Right(result) =>
          answered += 1
          assertEquals((taken.taken.head, taken.taken.last), (viewCharge(1, None), excerpts(result)), s"$anchor with $before before and $after after")
          assertEquals(storage.readMessageContext("a", id, view(1), anchor, before, after), result, "without a budget")
        case Left(code) => refusals = refusals.updated(code, refusals.getOrElse(code, 0) + 1)
      }
    }
    assert(answered > 60 && refusals.getOrElse("invalid", 0) > 30 && refusals.contains("not-found"), s"$answered answered, refused $refusals")
    // The rows between the view and the excerpts, of one read: the anchor's row; the rows of the messages beside it, a charge a side.
    val around = Span("m3", 0, bytes(stored(3).text))
    val result = storage.readMessageContext("a", id, view(1), around, 2048, 2048)
    assertEquals(result.excerpts.map(_.source.messagePosition), (0 to 7).toList, "the first messages whole, and four after the anchor's")
    val sizes = stored.map(message => bytes(message.text).toLong)
    val last = result.excerpts.last.source
    assertEquals(charged(storage.readMessageContext("a", id, view(1), around, 2048, 2048, _)), List(viewCharge(1, None),
      ReadBudget.bytes(Json.obj("position" -> Json.fromInt(3), "bytes" -> Json.fromLong(sizes(3)), "total" -> Json.fromInt(14), "valid" -> Json.True, "start" -> Json.fromInt(0), "end" -> Json.fromLong(sizes(3)))),
      List(2, 1, 0).map(position => row("position" -> position, "bytes" -> sizes(position), "boundary" -> 0)).sum,
      List(4, 5, 6, 7).map(position => row("position" -> position, "bytes" -> sizes(position), "boundary" -> (if (position == 7) last.`end`.toLong else sizes(position)))).sum,
      excerpts(result)))
    assertEquals(charged(budget => intercept[DomainError](storage.readMessageContext("a", id, view(1), Span("absent", 0, 0), 4, 4, budget))), List(viewCharge(1, None)), "a message that the revision does not have charges no row")
  }}

  test("a message of megabytes is found by a statement that reads its folds and answers numbers, and its context is computed from statements that answer numbers: neither read's answers grow with the message. A read fetches what it returns after it has charged for it, the ids of a page after the locators' charge and the excerpts after theirs; a refused charge is followed by no statement, and locators beyond what one read may select are refused under any budget before an id is fetched") { MongoFixture { fixture =>
    val storage = started(fixture)
    val half = 600 * 1024
    val giant = "x" * half + " é Needle in the middle é " + "y" * half
    val escaped = "m\"2\\"
    val id = storage.ingest("a", revision(identity(), 0, List("m0" -> "alpha needle", "big" -> giant, escaped -> "needle\twith an id to escape", "m3" -> "omega needle"))).sessionId
    val frame = Vector("ch_sources query", "ch_users query", "ponygirls_indexing_preferences query", "ch_revisions query")
    // Find: the frame and the statement over the folds; the locators' charge; the ids.
    val taken = new Charged
    var result = Option.empty[SessionMessageSearchResult]
    val found = sent(fixture) { result = Some(storage.searchSessionMessages("a", id, view(1), "NEEDLE", None, 100, taken.budget)) }
    assertEquals(result.get.hits, List(MessageSearchHit("m0", 0), MessageSearchHit("big", 1), MessageSearchHit(escaped, 2), MessageSearchHit("m3", 3)))
    assertEquals(taken.taken, List(viewCharge(1, None), locators(result.get.hits)))
    assertEquals(found.map(_.named), frame ++ Vector("ch_message_pieces query", "ch_messages query"))
    assert(found.map(_.bytes).sum < 4096, s"a message of ${bytes(giant)} bytes among four was found in answers of ${found.map(_.bytes).sum} bytes: $found")
    // A page of one and its lookahead: both are charged, one id is fetched.
    val one = new Charged
    assertEquals((storage.searchSessionMessages("a", id, view(1), "needle", None, 1, one.budget).hits, one.taken.last), (List(MessageSearchHit("m0", 0)), locators(result.get.hits.take(2))))
    // A budget one byte short of the locators: nothing is answered, and no id travelled.
    val short = sent(fixture)(assertEquals(intercept[DomainError](storage.searchSessionMessages("a", id, view(1), "needle", None, 100, limited(taken.taken.sum - 1))).code, "read-budget"))
    assertEquals(short.map(_.named), frame ++ Vector("ch_message_pieces query"))
    // The context of the needle in the giant message, 64 bytes a side: the anchor's head, the flags of its points, the measures, the parts, the head's rest.
    val start = bytes("x" * half + " é ")
    val around = new Charged
    var excerpt = Option.empty[MessageContextResult]
    val cut = sent(fixture) { excerpt = Some(storage.readMessageContext("a", id, view(1), Span("big", start, start + 6), 64, 64, around.budget)) }
    assertEquals(excerpt.get.excerpts.map(part => (part.source, part.role, part.text)), List((PassageSourceSpan("big", 1, start - 64, start + 70), "assistant", new String(giant.getBytes(UTF_8).slice(start - 64, start + 70), UTF_8))))
    assertEquals((excerpt.get.previous, excerpt.get.next), (Some(Span("big", start - 64, start - 64)), Some(Span("big", start + 70, start + 70))))
    assertEquals(cut.map(_.named), frame ++ Vector("ch_messages query", "ch_message_pieces query", "ch_message_pieces query", "ch_message_pieces query", "ch_messages query"))
    assertEquals((around.taken.head, around.taken.last, around.taken.size), (viewCharge(1, None), excerpts(excerpt.get), 3))
    assert(cut.map(_.bytes).sum < 4096, s"the context of a giant message was answered in ${cut.map(_.bytes).sum} bytes: $cut")
    val refused = sent(fixture)(assertEquals(intercept[DomainError](storage.readMessageContext("a", id, view(1), Span("big", start, start + 6), 64, 64, limited(around.taken.sum - 1))).code, "read-budget"))
    assertEquals(refused.map(_.named), cut.map(_.named).dropRight(2), "no part of a refused excerpt is fetched")
    // An anchor at the giant message's end goes on in the next messages: an id and a text that the measure escapes.
    val end = bytes(giant)
    val beyond = new Charged
    var beside = Option.empty[MessageContextResult]
    val next = sent(fixture) { beside = Some(storage.readMessageContext("a", id, view(1), Span("big", end, end), 0, 2048, beyond.budget)) }
    assertEquals(beside.get.excerpts.map(part => (part.source.messageId, part.role, part.text)), List(("big", "assistant", ""), (escaped, "user", "needle\twith an id to escape"), ("m3", "assistant", "omega needle")))
    assertEquals(next.map(_.named), frame ++ Vector("ch_messages query", "ch_messages query", "ch_message_pieces query", "ch_message_pieces query", "ch_messages query"),
      "an anchor at its text's end asks for no flag; the heads beside it; the measures, the parts and the heads' rests")
    assertEquals((beyond.taken.last, beyond.taken.size), (excerpts(beside.get), 4))
    // A cut inside a scalar of the giant message is no anchor; nor is one beyond its end.
    assertEquals(intercept[DomainError](storage.readMessageContext("a", id, view(1), Span("big", half + 2, half + 3), 0, 0)).code, "invalid")
    assertEquals(intercept[DomainError](storage.readMessageContext("a", id, view(1), Span("big", end, end + 1), 4, 4)).code, "invalid")
    // 101 locators of ids of 756 bytes exceed what one read may select: refused under any budget, and no id was fetched.
    val heavy = storage.ingest("a", revision(identity(), 0, (0 until 101).map(index => ("\u20ac" * 250 + f"$index%06d") -> "needle").toList)).sessionId
    List[() => ReadBudget](() => ReadBudget.unrestricted, () => limited(10000000)).foreach { budget =>
      val over = sent(fixture)(assertEquals(intercept[DomainError](storage.searchSessionMessages("a", heavy, view(1), "needle", None, 100, budget())).code, "read-budget"))
      assertEquals(over.map(_.named), frame ++ Vector("ch_message_pieces query"))
      assert(over.map(_.bytes).sum < 16384)
    }
    assertEquals(storage.searchSessionMessages("a", heavy, view(1), "needle", None, 50).hits.map(_.position), (0 until 50).toList, "a page whose locators fit is answered")
  }}

  test("a Find and a context read answer of the one state of their unit while a revision lands, appended or replacing, by this store or by another, and while an ingest larger than a unit is in flight: what arrives after a read has read its source, and what no revision holds yet, is none of its answer; the next read of the new view has it") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, small, seam)
    val other = beside(fixture, small)
    val of = identity()
    val messages = (0 until 6).map(index => s"m$index" -> s"needle $index").toList
    val id = storage.ingest("a", revision(of, 0, messages.take(2))).sessionId
    val before = storage.searchSessionMessages("a", id, view(1), "needle", None, 100)
    assertEquals(before.hits.map(_.position), List(0, 1))
    // An appended revision by another store, while the read's unit is open: what it added is none of the read's state.
    assertEquals(storage.searchSessionMessages("a", id, view(1), "needle", None, 100, meanwhile { other.ingest("a", revision(of, 1, messages.take(4))); () }), before)
    assertEquals(storage.searchSessionMessages("a", id, view(2), "needle", None, 100).hits.map(_.position), List(0, 1, 2, 3))
    assertEquals(storage.searchSessionMessages("a", id, view(1), "needle", None, 100), before, "the older revision is read as it was, though its epoch holds more")
    val around = storage.readMessageContext("a", id, view(2), Span("m3", 0, 6), 2048, 2048)
    assertEquals((around.excerpts.map(_.source.messagePosition), around.next), (List(0, 1, 2, 3), None))
    assertEquals(storage.readMessageContext("a", id, view(1), Span("m1", 0, 6), 2048, 2048).excerpts.map(_.source.messagePosition), List(0, 1), "the context of the older revision ends where the revision ends")
    // An appended revision by this storage's own store, while the context read's unit is open.
    assertEquals(storage.readMessageContext("a", id, view(2), Span("m3", 0, 6), 2048, 2048, meanwhile { storage.ingest("a", revision(of, 2, messages)); () }), around)
    assertEquals(storage.readMessageContext("a", id, view(3), Span("m3", 0, 6), 2048, 2048).excerpts.map(_.source.messagePosition), List(0, 1, 2, 3, 4, 5))
    // An ingest of several units that extends the head: between any two of its units both reads are of the head.
    val third = storage.searchSessionMessages("a", id, view(3), "needle", None, 100)
    val whole = storage.readMessageContext("a", id, view(3), Span("m5", 0, 6), 2048, 2048)
    val large = revision(of, 3, messages ++ (6 until 40).map(index => s"m$index" -> s"needle $index"))
    var observed = 0
    seam.outside { case (Ingest.ContentUnit | Ingest.NamingUnit, _) =>
      observed += 1
      assertEquals((storage.searchSessionMessages("a", id, view(3), "needle", None, 100), storage.readMessageContext("a", id, view(3), Span("m5", 0, 6), 2048, 2048)), (third, whole))
      assertEquals(intercept[DomainError](storage.readMessageContext("a", id, view(3), Span("m6", 0, 6), 0, 0)).code, "not-found")
    }
    assertEquals(storage.ingest("a", large).revision, 4)
    assert(observed > 5 && whole.next.isEmpty && third.hits.size == 6)
    seam.reset()
    assertEquals(storage.searchSessionMessages("a", id, view(4), "needle", None, 100).hits.map(_.position), (0 until 40).toList)
    assertEquals(storage.readMessageContext("a", id, view(4), Span("m5", 0, 6), 0, 2048).excerpts.map(_.source.messagePosition), List(5, 6, 7, 8, 9))
    // A revision that replaces the content (another epoch) while a Find of the head reads: the read is of the old head, whole.
    val fourth = storage.searchSessionMessages("a", id, view(4), "needle 3", None, 100)
    val replaced = storage.searchSessionMessages("a", id, view(4), "needle 3", None, 100, meanwhile { other.ingest("a", revision(of, 4, List("n0" -> "other text", "n1" -> "a needle elsewhere"))); () })
    assertEquals((replaced, fourth.hits.map(_.position)), (fourth, List(3, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39)))
    assertEquals(storage.searchSessionMessages("a", id, view(5), "needle", None, 100).hits, List(MessageSearchHit("n1", 1)))
    assertEquals(storage.readMessageContext("a", id, view(5), Span("n1", 2, 8), 4, 4).excerpts.map(_.text), List("xt", "a needle els"))
  }}

  test("what Find and the context of a message cost, and the bound of their statements: every statement of both travels with the limits' bound of an admitted statement whatever the budget; a read that the store ended for its time, one whose unit outlived its store's bound so that its next statement is not sent, is answered `deadline`; a larger legal envelope adds nothing to either read") { MongoFixture { fixture =>
    val storage = started(fixture)
    // Put the 3 MiB in the last message of both sources, outside the tested excerpts. Only their legal titles differ in size.
    val textBytes = 3 * 1024 * 1024
    val titleBytes = 8192
    val messageCount = 300
    val all = (0 until messageCount).map { index =>
      val text = if (index == messageCount - 1) "x" * textBytes else "lorem ipsum dolor " * 60
      s"m$index" -> (s"message $index " + text + (if (index % 50 == 0) "needle" else ""))
    }.toList
    val plain = revision(identity(), 0, all)
    val id = storage.ingest("a", plain).sessionId
    val large = storage.ingest("a", revision(identity(), 0, all).copy(metadata = plain.metadata.copy(title = "t" * titleBytes))).sessionId
    val own = Some(5000L)
    val frame = Vector("ch_sources query" -> own, "ch_users query" -> own, "ponygirls_indexing_preferences query" -> own, "ch_revisions query" -> own)
    def cost(what: String, expected: Vector[String])(read: UUID => Any): Unit = {
      val (of, ofLarge) = (sent(fixture) { read(id); () }, sent(fixture) { read(large); () })
      println(s"chronicle-mongodb cost: $what: ${of.size} statements, bytes answered: ${of.map(statement => s"${statement.named} ${statement.bytes}").mkString(", ")}")
      assertEquals(of.map(statement => statement.named -> statement.bound), frame ++ expected.map(_ -> own), what)
      assertEquals(ofLarge.map(_.named), of.map(_.named), s"$what, under a larger legal envelope")
      assert(math.abs(ofLarge.map(_.bytes).sum - of.map(_.bytes).sum) < 256, s"$what: a larger legal envelope's answers")
    }
    val (pieces, heads) = ("ch_message_pieces query", "ch_messages query")
    cost("searchSessionMessages, a page of 6 hits among 300 messages", Vector(pieces, heads))(of => assertEquals(storage.searchSessionMessages("a", of, view(1), "NEEDLE", None, 100).hits.size, 6))
    cost("searchSessionMessages, a page of 2 and its lookahead, admitted", Vector(pieces, heads))(of => assertEquals(storage.searchSessionMessages("a", of, view(1), "needle", None, 2, limited(1000000)).hits.size, 2))
    cost("searchSessionMessages, no message matches", Vector(pieces))(of => assertEquals(storage.searchSessionMessages("a", of, view(1), "absent", None, 100).hits, Nil))
    cost("readMessageContext, the anchor alone", Vector(heads, pieces, pieces, pieces, heads))(of => storage.readMessageContext("a", of, view(1), Span("m7", 1, 7), 0, 0))
    cost("readMessageContext, 64 bytes a side within the anchor's message", Vector(heads, pieces, pieces, pieces, heads))(of => assertEquals(storage.readMessageContext("a", of, view(1), Span("m7", 500, 507), 64, 64).excerpts.size, 1))
    cost("readMessageContext, 2048 bytes a side across four messages", Vector(heads, pieces, heads, pieces, pieces, pieces, heads))(of => assertEquals(storage.readMessageContext("a", of, view(1), Span("m7", 1, 7), 2048, 2048).excerpts.size, 4))
    // The bound is the limits': a storage of another bound of an admitted statement sends that one with every
    // statement of the two reads.
    val other = beside(fixture, Limits.production.copy(content = ContentLimits.production.copy(admittedStatement = 1234.millis)))
    val others = sent(fixture) { other.searchSessionMessages("a", id, view(1), "NEEDLE", None, 100); other.readMessageContext("a", id, view(1), Span("m7", 1, 7), 2048, 2048); () }
    assertEquals((others.size >= 15, others.map(_.bound).distinct), (true, Vector(Some(1234L))), others.mkString("; "))
    // A read that the store ended for its time is answered `deadline`. No case here waits for the server to end a
    // statement at its bound: whether it does within a case's time depends on the speed of the server and of this
    // host, and that it does is the runtime's to show. The read's unit is held beyond its store's bound of a unit
    // instead (half a second against 300 ms), so that the statement that follows the first charge is not sent: the
    // store's failure of the same class, by construction.
    val brief = fixture.storage(fixture.db.store(ServerSuite.Limits.copy(unit = 300.millis)), config, Limits.production, UnitSeam.none)
    assertEquals(code(brief.searchSessionMessages("a", id, view(1), "NEEDLE", None, 100, meanwhile(Thread.sleep(500)))), ("deadline", "message search statement deadline exceeded"))
    assertEquals(code(brief.readMessageContext("a", id, view(1), Span("m7", 500, 507), 64, 64, meanwhile(Thread.sleep(500)))), ("deadline", "context statement deadline exceeded"))
  }}

  test("duplicates in the first match batch do not displace a distant lookahead, and even a shortfall confined to the escaped lookahead refuses before IDs") { MongoFixture { fixture =>
    val step = 4096
    val limits = Limits.production.copy(content = ContentLimits.production.copy(pieceBytes = step, foldBytes = step))
    val storage = started(fixture, limits)
    val giant = ("needle" + "x" * (step - "needle".length)) * 20
    val between = numbered(80, 1)
    val escaped = "late\"\\€"
    val messages = List("large" -> giant) ++ between ++ List("middle" -> "needle", escaped -> "needle")
    val id = storage.ingest("a", revision(identity(), 0, messages)).sessionId
    val expected = List(MessageSearchHit("large", 0), MessageSearchHit("middle", messages.size - 2), MessageSearchHit(escaped, messages.size - 1))
    val limit = expected.size - 1
    val needed = viewCharge(1, None) + locators(expected)
    val first = storage.searchSessionMessages("a", id, view(1), "needle", None, limit, limited(needed))
    assertEquals(first.hits, expected.take(limit))
    assert(first.nextCursor.nonEmpty)
    val second = storage.searchSessionMessages("a", id, view(1), "needle", first.nextCursor, limit)
    assertEquals((second.hits, second.nextCursor), (expected.drop(limit), None))
    val short = sent(fixture) {
      assertEquals(intercept[DomainError](storage.searchSessionMessages("a", id, view(1), "needle", None, limit, limited(needed - 1))).code, "read-budget")
    }
    assert(short.exists(_.named.startsWith(Pieces.collection.name + " ")), short.mkString("; "))
    assert(!short.exists(_.named.startsWith(Heads.collection.name + " ")), short.mkString("; "))
  }}

  test("a cursor is refused by a restarted reader even though the same stored view starts the same page") { MongoFixture { fixture =>
    val process = fixture.store()
    val first = fixture.storage(process, config, Limits.production, UnitSeam.none)
    first.start(declared(), _ => ())
    val id = first.ingest("a", revision(identity(), 0, List("m0" -> "archive", "m1" -> "archive again"))).sessionId
    val page = first.searchSessionMessages("a", id, view(1), "archive", None, 1)
    assert(page.nextCursor.nonEmpty)
    assertEquals(first.searchSessionMessages("a", id, view(1), "archive", page.nextCursor, 1).hits, List(MessageSearchHit("m1", 1)))
    process.close()
    val restarted = started(fixture)
    assertEquals(intercept[DomainError](restarted.searchSessionMessages("a", id, view(1), "archive", page.nextCursor, 1)).code, "invalid")
    val current = restarted.searchSessionMessages("a", id, view(1), "archive", None, 1)
    assertEquals(current.hits, page.hits)
    assertEquals(restarted.searchSessionMessages("a", id, view(1), "archive", current.nextCursor, 1).hits, List(MessageSearchHit("m1", 1)))
  }}

  test("an indexed Find pin remains exact across a head append and replacement, but an indexing policy change after charge fences the page") { MongoFixture { fixture =>
    val declared = config.copy(indexingPolicy = config.indexingPolicy.copy(allowOptOut = true))
    val storage = started(fixture, of = declared)
    val other = fixture.storage(declared)
    val source = identity()
    val texts = List("old" -> "needle one", "late" -> "needle two", "another" -> "needle three")
    val id = storage.ingest("a", revision(source, 0, texts.take(2))).sessionId
    val claim = storage.claim(storage.knownProfiles, ClaimScope.Owner("a"), 300).get
    assert(storage.publish(claim, Nil))
    val pin = storage.session("a", id).view
    assert(pin.generationId.nonEmpty)
    val cursor = storage.searchSessionMessages("a", id, pin, "needle", None, 1).nextCursor
    assert(cursor.nonEmpty)
    val pinned = storage.searchSessionMessages("a", id, pin, "needle", cursor, 2, meanwhile { other.ingest("a", revision(source, 1, texts)); () })
    assertEquals((pinned.view, pinned.hits, pinned.nextCursor), (pin, List(MessageSearchHit("late", 1)), None))
    assertEquals(storage.searchSessionMessages("a", id, pin, "needle", cursor, 2, meanwhile { other.ingest("a", revision(source, 2, List("replacement" -> "needle four"))); () }), pinned)
    var charges = 0
    val changed = ReadBudget.admitted(new ReadAdmission {
      def consume(bytes: Long): Unit = {
        charges += 1
        if (charges == 2) elsewhere { other.accounts.write(_.accounts.indexing(IndexingService.Chronicle, declared.indexingPolicy).setChoice("a", IndexingChoice.Disable)); () }
      }
    })
    assertEquals(intercept[DomainError](storage.searchSessionMessages("a", id, pin, "needle", cursor, 2, changed)).code, "unavailable")
    assertEquals(charges, 2)
    assertEquals(intercept[DomainError](storage.searchSessionMessages("a", id, pin, "needle", cursor, 2)).code, "indexed-view-disabled")
  }}

  test("an indexed Find whose snapshot expires after its locator charge refuses whole, without ID fetch or epoch fence") { MongoFixture { fixture =>
    val storage = started(fixture)
    val id = storage.ingest("a", revision(identity(), 0, List("m0" -> "needle one", "m1" -> "needle two"))).sessionId
    val claim = storage.claim(storage.knownProfiles, ClaimScope.Owner("a"), 300).get
    assert(storage.publish(claim, Nil))
    val pin = storage.session("a", id).view
    assert(pin.generationId.nonEmpty)
    val bound = 1.second
    val brief = fixture.storage(fixture.db.store(ServerSuite.Limits.copy(unit = bound)), config, Limits.production, UnitSeam.none)
    def held(duration: FiniteDuration)(read: ReadBudget => Any): Vector[Sent] = {
      var charges = 0
      val budget = ReadBudget.admitted(new ReadAdmission {
        def consume(bytes: Long): Unit = {
          charges += 1
          if (charges == 2) {
            val until = duration.fromNow
            while (until.hasTimeLeft()) LockSupport.parkNanos(until.timeLeft.toNanos)
          }
        }
      })
      val ran = sent(fixture) { read(budget); () }
      assertEquals(charges, 2, "the snapshot must reach its locator charge before the hold")
      ran
    }
    val ok = held(25.millis)(budget => {
      val page = brief.searchSessionMessages("a", id, pin, "needle", None, 1, budget)
      assertEquals((page.hits, page.nextCursor.nonEmpty), (List(MessageSearchHit("m0", 0)), true))
    })
    assert(ok.exists(_.named.startsWith(Heads.collection.name + " ")) && ok.exists(_.named.startsWith(Epochs.collection.name + " ")), ok.mkString("; "))
    val expired = held(bound)(budget => assertEquals(intercept[DomainError](brief.searchSessionMessages("a", id, pin, "needle", None, 1, budget)).code, "deadline"))
    assert(expired.exists(_.named.startsWith(Pieces.collection.name + " ")), expired.mkString("; "))
    assert(!expired.exists(statement => List(Heads.collection.name, Epochs.collection.name).exists(name => statement.named.startsWith(name + " "))), expired.mkString("; "))
    val extent = revisionOf(storage, id, pin.revision).extent
    val error = raised(brief.reading { unit =>
      val found = Find.matches(unit, extent, "needle", -1, 2, None)
      assertEquals(found.map(_._1), Vector(0, 1))
      val until = bound.fromNow
      while (until.hasTimeLeft()) LockSupport.parkNanos(until.timeLeft.toNanos)
      Find.ids(unit, extent, found.map(_._1), None)
    })
    assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.DeadlineExceeded))
  }}

  test("the Find of a fixed suffix examines the target pieces, not the unrelated owner's archive; a shorter suffix removes their incremental work") { MongoFixture { fixture =>
    val step = 64
    val limits = Limits.production.copy(content = ContentLimits.production.copy(pieceBytes = step, foldBytes = step))
    val storage = started(fixture, limits)
    val (early, middle, late) = (6, 40, 87)
    val count = 97
    val texts = (0 until count).toList.map { position =>
      val prefix = if (Set(early, middle, late)(position)) "needle" else "other"
      s"m$position" -> (prefix + " " + "x" * (step * (position % 5)))
    }
    val id = storage.ingest("a", revision(identity(), 0, texts)).sessionId
    val target = keys(fixture, Pieces.collection).map(Pieces.named(_)._1)
    val first = storage.searchSessionMessages("a", id, view(1), "needle", None, 1)
    val second = storage.searchSessionMessages("a", id, view(1), "needle", first.nextCursor, 1)
    assertEquals((first.hits.map(_.position), second.hits.map(_.position)), (List(early), List(middle)))
    assert(first.nextCursor.nonEmpty && second.nextCursor.nonEmpty)
    MongoAccountHooks.sharing(storage, "a", "c", enabled = true)
    val shared = storage.searchSessionMessages("c", id, view(1), "needle", None, 1).nextCursor
    assert(shared.nonEmpty)
    MongoAccountHooks.sharing(storage, "a", "c", enabled = false)
    val log = new StatementLog(fixture)
    try {
      def sample(cursor: Option[String], expected: List[Int]): Vector[Statement] = log.during {
        val got = storage.searchSessionMessages("a", id, view(1), "needle", cursor, 100)
        assertEquals(got.hits, expected.map(position => MessageSearchHit(s"m$position", position)))
        assertEquals(got.nextCursor, None)
      }.filter(_.collection == Pieces.collection.name)
      def deny(reader: String, cursor: Option[String]): Unit = {
        val budget = new Charged
        val denied = log.during { assertEquals(intercept[DomainError](storage.searchSessionMessages(reader, id, view(1), "needle", cursor, 100, budget.budget)).code, "not-found") }
        assertEquals(budget.taken, Nil)
        assert(!denied.exists(statement => statement.collection == Pieces.collection.name || statement.collection == Heads.collection.name), denied.mkString("; "))
      }
      val before = sample(first.nextCursor, List(middle, late))
      deny("c", shared)
      (0 until 8).foreach(_ => storage.ingest("b", revision(identity(), 0, texts)))
      val crowded = sample(first.nextCursor, List(middle, late))
      deny("c", shared)
      val suffix = sample(second.nextCursor, List(late))
      def work(operations: Vector[Statement]): (Long, Long) = (operations.map(_.documents).sum, operations.map(_.keys).sum)
      def boundary(operations: Vector[Statement]): Long = operations.count(!_.further).toLong
      List((before, early), (crowded, early), (suffix, middle)).foreach { (operations, after) =>
        val (docs, keys) = work(operations)
        val remaining = target.count(_ > after)
        assert(operations.nonEmpty && operations.forall(!_.scanned), operations.mkString("; "))
        assertEquals(docs, remaining.toLong)
        assert(keys >= docs && keys - docs <= boundary(operations), operations.mkString("; "))
      }
      val (beforeDocs, beforeKeys) = work(before)
      val (crowdedDocs, crowdedKeys) = work(crowded)
      val (suffixDocs, suffixKeys) = work(suffix)
      assertEquals(crowdedDocs - beforeDocs, 0L)
      assert(math.abs(crowdedKeys - beforeKeys) <= math.max(boundary(before), boundary(crowded)))
      val removed = target.count(position => position > early && position <= middle).toLong
      assertEquals(crowdedDocs - suffixDocs, removed)
      assert(math.abs(crowdedKeys - suffixKeys - removed) <= math.max(boundary(crowded), boundary(suffix)))
      MongoAccountHooks.purge(storage, id)
      deny("a", first.nextCursor)
    } finally log.close()
  }}

  test("the context of a message fetches no more of a message than what it charged: of a message whose other fields are megabytes it answers the excerpt with the id and the role, in answers of some hundred bytes together, under a budget that the message's stored value is far beyond") { MongoFixture { fixture =>
    val storage = started(fixture)
    val megabytes = 3 * 1024 * 1024
    val original = request(List("a", "b"))
    val id = storage.ingest("a", original.copy(messages = original.messages.map(message => if (message.id == "m0") message.copy(id = "m", timestamp = Some("9" * megabytes)) else message))).sessionId
    val connection = new ConnectionString(fixture.db.server.uri)
    val proxy = new CutProxy(connection.getHosts.get(0).split(":")(1).toInt)
    val reader = MongoStore.open(MongoEndpoint(s"mongodb://127.0.0.1:${proxy.port}/?replicaSet=${connection.getRequiredReplicaSetName}&directConnection=true",
      fixture.db.name, None), ServerSuite.Limits, "ponygirls-test")
    try {
      val through = fixture.storage(reader, config, Limits.production, UnitSeam.none)
      def read(anchor: Span, left: Int): MessageContextResult = {
        var result = Option.empty[MessageContextResult]
        val (statements, cursors) = proxy.cursorReplies {
          sent(fixture) { result = Some(through.readMessageContext("a", id, view(1), anchor, left, 0, limited(1024))) }
        }
        assertEquals(cursors.map(_.getString("ns").getValue.stripPrefix(fixture.db.name + ".") + " query"), statements.map(_.named))
        val codec = new BsonDocumentCodec()
        def bytes(document: BsonDocument): Int = new RawBsonDocument(document, codec).getByteBuffer.remaining()
        // A snapshot read's first cursor reply carries the unit's time independently of the rows it returns.
        val timestamps = cursors.flatMap(cursor => Option(cursor.get("atClusterTime"))).map { time =>
          bytes(new BsonDocument("atClusterTime", time)) - bytes(new BsonDocument())
        }.sum
        val raw = statements.map(_.bytes).sum
        val adjusted = raw - timestamps
        println(s"chronicle-mongodb context reply bytes: $raw raw, $adjusted excluding atClusterTime")
        assert(adjusted < 4096, s"the read was answered in $raw bytes ($adjusted excluding atClusterTime): ${statements.mkString("; ")}")
        result.get
      }
      assertEquals(read(Span("m", 0, 1), 0).excerpts, List(ContextExcerpt(PassageSourceSpan("m", 0, 0, 1), "user", "a")))
      // Also where a side reads the message as a neighbour.
      assertEquals(read(Span("m1", 0, 1), 4).excerpts.map(excerpt => (excerpt.source.messageId, excerpt.role, excerpt.text)), List(("m", "user", "a"), ("m1", "assistant", "b")))
    } finally { reader.close(); proxy.close() }
    // Also for an id and a role that the row's measure escapes.
    val odd = storage.ingest("a", revision(identity(), 0, List("i\"d\\\n\u0001 é😀" -> "text")).copy(messages = List(Message("i\"d\\\n\u0001 é😀", None, "r\"o\\le\t\u007f é", "text", None, 1)))).sessionId
    assertEquals(storage.readMessageContext("a", odd, view(1), Span("i\"d\\\n\u0001 é😀", 0, 4), 0, 0).excerpts,
      List(ContextExcerpt(PassageSourceSpan("i\"d\\\n\u0001 é😀", 0, 0, 4), "r\"o\\le\t\u007f é", "text")))
  }}

  test("a reader who may not read the session is told that there is none, by Find and by the context of a message alike: another user, an id that no session has, and the owner once it is disabled, each with a cursor and an anchor that exist; nothing is charged and no statement follows the frame's") { MongoFixture { fixture =>
    val storage = started(fixture)
    val id = storage.ingest("a", revision(identity(), 0, (0 until 4).map(index => s"m$index" -> s"needle $index").toList)).sessionId
    val cursor = storage.searchSessionMessages("a", id, view(1), "needle", None, 2).nextCursor
    val anchor = Span("m1", 0, 6)
    assert(cursor.nonEmpty && storage.readMessageContext("a", id, view(1), anchor, 4, 4).excerpts.nonEmpty)
    def nobody(reader: String, session: UUID, asked: Vector[String]): Unit =
      List[ReadBudget => Any](budget => storage.searchSessionMessages(reader, session, view(1), "needle", cursor, 2, budget), budget => storage.readMessageContext(reader, session, view(1), anchor, 4, 4, budget)).foreach { read =>
        val charged = new Charged
        val statements = sent(fixture) { val error = intercept[DomainError](read(charged.budget)); assertEquals((error.code, error.detail), ("not-found", "session not found")) }
        assertEquals((charged.taken, statements.map(_.named)), (Nil, asked), s"reader $reader, session $session")
      }
    nobody("b", id, Vector("ch_sources query", "ch_users query", "ch_members query"))
    nobody("a", UUID.randomUUID(), Vector("ch_sources query"))
    storage.writing(Users.enable(_, "a", false))
    nobody("a", id, Vector("ch_sources query", "ch_users query"))
  }}

  test("Find matches the text of a message and nothing else of it: a literal that its role, its id or the stored document's own words hold and no text holds finds nothing, and the fold is the archive's, the same for the text and for the literal") { MongoFixture { fixture =>
    val storage = started(fixture)
    val id = storage.ingest("a", revision(identity(), 0, List("identifier-one" -> "First TEXT", "identifier-two" -> "second text with \"quotes\" and a \\ and İstanbul ΟΔΟΣ"))).sessionId
    def found(literal: String): List[Int] = storage.searchSessionMessages("a", id, view(1), literal, None, 100).hits.map(_.position)
    assertEquals(List("assistant", "user", "identifier", "role", "\"text\"", "timestamp", "octets", "fold", "idCost").map(found), List.fill(9)(Nil))
    assertEquals(List("text", "FIRST text", "\"QUOTES\" AND A \\", "i\u0307stanbul", "οδος", "ΟΔΟΣ").map(found), List(List(0, 1), List(0), List(1), List(1), List(1), List(1)))
    assertEquals(found("οδοσ"), Nil, "a final sigma is not the sigma inside a word")
  }}
}
