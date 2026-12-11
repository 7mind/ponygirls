package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.{Wire, WireAnswer, WireRequest}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** A wire that tells of every statement what the server answered and read for it, and that can answer one statement
  * as the server answers a statement it ended at its time bound. */
private[clickhouse] final class MeasuredWire(inner: Wire) extends Wire {
  /** A statement: its name, the bytes of its answer, the bytes the server read for it (its summary), and the time
    * bound it travelled with, in seconds. */
  final case class Sent(name: String, answered: Long, read: Long, bound: BigDecimal)
  private val record = new java.util.concurrent.CopyOnWriteArrayList[Sent]
  /** The name of the statement that the server is to have ended at its bound, once. */
  @volatile var ending: Option[String] = None
  def sent: List[Sent] = record.asScala.toList
  def send(request: WireRequest): WireAnswer = {
    val name = ClickHouseFixture.named(request)
    if (ending.contains(name)) { ending = None; WireAnswer(500, Some("159"), None, request.query.toMap.get("query_id"), "Code: 159. DB::Exception: Timeout exceeded: elapsed 5.0 seconds, maximum: 5. (TIMEOUT_EXCEEDED)".getBytes(UTF_8)) }
    else {
      val answer = inner.send(request)
      val read = answer.summary.flatMap(text => io.circe.parser.parse(text).toOption).flatMap(_.hcursor.get[String]("read_bytes").toOption).flatMap(_.toLongOption).getOrElse(0L)
      record.add(Sent(name, answer.body.length.toLong, read, request.query.toMap.get("max_execution_time").fold(BigDecimal(0))(BigDecimal(_))))
      answer
    }
  }
}

/** Find within a session and the context of a message on the ClickHouse storage (slice A4a of the design; `Find`):
  * what the contracts cannot arrange on this store. Find and the context across the segments of an epoch; a message
  * of megabytes and ids and roles of kilobytes, read in answers that do not grow with them; a read's unit that answers
  * of one state while a revision lands; what the reads cost, the time bound their statements travel with and what a
  * statement that the server ended is answered as. A message is one stored value on this store, as on PostgreSQL: no
  * match straddles two of them, so there is no such case. What every store has of the two reads is
  * SessionMessageSearchContract's and MessageContextContract's, whose ClickHouse legs run the cases this storage has
  * the parts for. */
final class ClickHouseFindTest extends munit.FunSuite with SessionReadsFixtures with ClickHouseContentFixtures {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  protected def adapter: StoreAdapter = ClickHouseAdapter
  private def view(revision: Int): ContentView = ContentView(revision, None)
  /** The engine's statement after each statement of the storage's own: the recorded floor against the unit's head. */
  private val floor = ClickHouseFixture.Floor
  private def measured(fixture: ClickHouseFixture): (ClickHouseStorage, MeasuredWire) = {
    var wire: MeasuredWire = null
    val engine = fixture.over(inner => { wire = new MeasuredWire(inner); wire })
    started(fixture, engine) -> wire
  }
  /** The statements `read` sent. */
  private def statements(wire: MeasuredWire)(read: => Any): List[MeasuredWire#Sent] = { val before = wire.sent.size; read; wire.sent.drop(before) }
  /** A budget that admits everything and tells, at each charge, its bytes and how many statements had been sent. */
  private final class Marked(wire: MeasuredWire) {
    private val from = wire.sent.size
    private val marks = scala.collection.mutable.ListBuffer.empty[(Long, Int)]
    val budget: ReadBudget = ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = { marks += bytes -> wire.sent.size; () } })
    def charges: List[Long] = marks.toList.map(_._1)
    /** The statements sent before the first charge, between the charges, and after the last. */
    def statements: List[List[String]] = { val all = wire.sent.map(_.name); val at = marks.toList.map(_._2); (from :: at).zip(at :+ all.size).map((start, end) => all.slice(start, end)) }
  }
  /** A budget whose first charge runs `work`, inside the read's unit, once the read has read its source. */
  private def meanwhile(work: => Unit): ReadBudget = {
    var fired = false
    ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = if (!fired) { fired = true; work } })
  }
  /** Every page of a Find from its first: the hits in their order, and the number of pages. */
  private def pages(storage: ClickHouseStorage, id: UUID, of: ContentView, literal: String, limit: Int): (List[MessageSearchHit], Int) = {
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

  test("Find gives one locator for each message that contains the literal, in the order of the positions across the segments of an epoch and page after page from its cursor, of the revision its view names and of no later one; the context of a message reads the messages beside it across a segment's edge and ends where its view's revision ends") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val of = identity()
    val all = (0 until 120).map(index => s"m$index" -> (s"text of message $index" + (if (index % 7 == 0) " with a Needle é" else ""))).toList
    val id = List(50, 100, 120).zipWithIndex.map((count, head) => storage.ingest("a", revision(of, head, all.take(count))).sessionId).head
    assertEquals(revisionOf(storage, id, 3).segments, 3)
    def matching(count: Int): List[MessageSearchHit] = (0 until count by 7).map(index => MessageSearchHit(s"m$index", index)).toList
    assertEquals(pages(storage, id, view(3), "NEEDLE É", 5), matching(120) -> 4)
    assertEquals(pages(storage, id, view(3), "needle", 100), matching(120) -> 1)
    assertEquals(pages(storage, id, view(1), "needle", 3), matching(50) -> 3)
    assertEquals(pages(storage, id, view(2), "a needle", 100), matching(100) -> 1)
    assertEquals(pages(storage, id, view(3), "no such text", 5), Nil -> 1)
    // A page that ends at a segment's last message, and the page from its cursor, which begins in the next segment.
    val first = storage.searchSessionMessages("a", id, view(3), "needle", None, 8)
    assertEquals(first.hits.last, MessageSearchHit("m49", 49))
    assertEquals(storage.searchSessionMessages("a", id, view(3), "needle", first.nextCursor, 2).hits, List(MessageSearchHit("m56", 56), MessageSearchHit("m63", 63)))
    // A cursor is of its reader, its session, its view and its literal.
    assertEquals(intercept[DomainError](storage.searchSessionMessages("a", id, view(2), "needle", first.nextCursor, 8)).code, "invalid")
    assertEquals(intercept[DomainError](storage.searchSessionMessages("a", id, view(3), "needle é", first.nextCursor, 8)).code, "invalid")
    // The context of an anchor in the first segment's last message: four messages a side, across the edge.
    def context(anchor: Span, of: ContentView): MessageContextResult = storage.readMessageContext("a", id, of, anchor, 2048, 2048)
    val across = context(Span("m49", 0, 4), view(3))
    assertEquals(across.excerpts.map(excerpt => (excerpt.source.messagePosition, excerpt.source.messageId, excerpt.role, excerpt.text)),
      (45 to 53).map(index => (index, s"m$index", if (index % 2 == 0) "user" else "assistant", all(index)._2)).toList)
    assertEquals((across.anchor, across.previous, across.next), (PassageSourceSpan("m49", 49, 0, 4), Some(Span("m45", 0, 0)), Some(Span("m53", bytes(all(53)._2), bytes(all(53)._2)))))
    // Of the view whose revision ends with that message, the same anchor has nothing after it.
    val ending = context(Span("m49", 0, 4), view(1))
    assertEquals((ending.excerpts.map(_.source.messagePosition), ending.next), ((45 to 49).toList, None))
    // The first message of a later segment, backwards across the edge; a view that holds no such message.
    assertEquals(context(Span("m100", 5, 5), view(3)).excerpts.map(_.source.messagePosition), (96 to 104).toList)
    assertEquals(intercept[DomainError](context(Span("m100", 5, 5), view(2))).code, "not-found")
  }}

  test("a message of megabytes is found by one statement that reads its fold and answers numbers, and its context is computed in statements that answer numbers: neither read's answers grow with the message. A read fetches what it returns after it has charged for it, the ids of a page after the locators' charge and the excerpts after theirs, each measured in its statement as the read budget measures the row; a refused charge is followed by no statement, and locators beyond what one read may select are refused under any budget before an id is fetched") { ClickHouseFixture { fixture =>
    val (storage, wire) = measured(fixture)
    val half = 600 * 1024
    val giant = "x" * half + " é Needle in the middle é " + "y" * half
    val escaped = "m\"2\\"
    val id = storage.ingest("a", revision(identity(), 0, List("m0" -> "alpha needle", "big" -> giant, escaped -> "needle\twith an id to escape", "m3" -> "omega needle"))).sessionId
    // Find: the source's statements; the view's charge; the extent's statement and Find's; the locators' charge; the ids.
    val found = new Marked(wire)
    val result = storage.searchSessionMessages("a", id, view(1), "NEEDLE", None, 100, found.budget)
    assertEquals(result.hits, List(MessageSearchHit("m0", 0), MessageSearchHit("big", 1), MessageSearchHit(escaped, 2), MessageSearchHit("m3", 3)))
    assertEquals(found.charges, List(viewCharge(1, None), locators(result.hits)))
    assertEquals(found.statements, List(List("opening read", "several reads"), List("statement: extent of a revision", floor, "statement: find", floor), List("statement: ids of a page", floor)))
    val sent = wire.sent.takeRight(8)
    val scan = sent.find(_.name == "statement: find").get
    assert(scan.read >= 2L * half && scan.answered < 1024, s"the statement of Find read ${scan.read} bytes and answered ${scan.answered}")
    println(s"chronicle-clickhouse find: a message of ${bytes(giant)} bytes among four: the statement read ${scan.read} bytes and answered ${scan.answered}; the read's ${sent.size} statements answered ${sent.map(_.answered).sum} bytes")
    // A page of one and its lookahead: both are charged, one id is fetched.
    val paged = new Marked(wire)
    val one = storage.searchSessionMessages("a", id, view(1), "needle", None, 1, paged.budget)
    assertEquals((one.hits, paged.charges.last), (List(MessageSearchHit("m0", 0)), locators(result.hits.take(2))))
    // A budget one byte short of the locators: nothing is answered, and no id travelled.
    val short = statements(wire)(assertEquals(intercept[DomainError](storage.searchSessionMessages("a", id, view(1), "needle", None, 100, limited(found.charges.sum - 1))).code, "read-budget"))
    assertEquals(short.map(_.name).takeRight(2), List("statement: find", floor))
    // The context of the needle in the giant message, 64 bytes a side.
    val start = bytes("x" * half + " é ")
    val around = new Marked(wire)
    val excerpt = storage.readMessageContext("a", id, view(1), Span("big", start, start + 6), 64, 64, around.budget)
    assertEquals(excerpt.excerpts.map(part => (part.source, part.role, part.text)), List((PassageSourceSpan("big", 1, start - 64, start + 70), "assistant", new String(giant.getBytes(UTF_8).slice(start - 64, start + 70), UTF_8))))
    assertEquals((excerpt.previous, excerpt.next), (Some(Span("big", start - 64, start - 64)), Some(Span("big", start + 70, start + 70))))
    assertEquals(around.statements, List(List("opening read", "several reads"), List("statement: extent of a revision", floor, "statement: the anchor's message", floor), List("statement: costs of excerpts", floor), List("statement: excerpts", floor)))
    assertEquals((around.charges.head, around.charges.last, around.charges.size), (viewCharge(1, None), excerpts(excerpt), 3))
    val cut = wire.sent.takeRight(10)
    assert(cut.map(_.answered).sum < 2048, s"the context of a giant message was answered in ${cut.map(_.answered).sum} bytes")
    println(s"chronicle-clickhouse context: 64 bytes a side in a message of ${bytes(giant)} bytes: ${cut.size} statements answered ${cut.map(_.answered).sum} bytes and read ${cut.map(_.read).sum}")
    val refused = statements(wire)(assertEquals(intercept[DomainError](storage.readMessageContext("a", id, view(1), Span("big", start, start + 6), 64, 64, limited(around.charges.sum - 1))).code, "read-budget"))
    assertEquals(refused.map(_.name).takeRight(2), List("statement: costs of excerpts", floor))
    // An anchor at the giant message's end goes on in the next messages: an id and a text that the measure escapes.
    val end = bytes(giant)
    val beyond = new Marked(wire)
    val beside = storage.readMessageContext("a", id, view(1), Span("big", end, end), 0, 2048, beyond.budget)
    assertEquals(beside.excerpts.map(part => (part.source.messageId, part.role, part.text)), List(("big", "assistant", ""), (escaped, "user", "needle\twith an id to escape"), ("m3", "assistant", "omega needle")))
    assertEquals(beyond.statements.drop(1), List(List("statement: extent of a revision", floor, "statement: the anchor's message", floor), List("statement: messages beside the anchor", floor), List("statement: costs of excerpts", floor), List("statement: excerpts", floor)))
    assertEquals(beyond.charges.last, excerpts(beside))
    // A cut inside a scalar of the giant message is no anchor; nor is one beyond its end.
    assertEquals(intercept[DomainError](storage.readMessageContext("a", id, view(1), Span("big", half + 2, half + 3), 0, 0)).code, "invalid")
    assertEquals(intercept[DomainError](storage.readMessageContext("a", id, view(1), Span("big", end, end + 1), 4, 4)).code, "invalid")
    // 101 locators of ids of 756 bytes exceed what one read may select: refused under any budget, and no id was fetched.
    val heavy = storage.ingest("a", revision(identity(), 0, (0 until 101).map(index => ("\u20ac" * 250 + f"$index%06d") -> "needle").toList)).sessionId
    List(ReadBudget.unrestricted, limited(10000000)).foreach { budget =>
      val over = statements(wire)(assertEquals(intercept[DomainError](storage.searchSessionMessages("a", heavy, view(1), "needle", None, 100, budget)).code, "read-budget"))
      assertEquals(over.map(_.name).takeRight(2), List("statement: find", floor))
      assert(over.map(_.answered).sum < 8192)
    }
    assertEquals(storage.searchSessionMessages("a", heavy, view(1), "needle", None, 50).hits.map(_.position), (0 until 50).toList, "a page whose locators fit is answered")
  }}

  test("a Find and a context read answer of the one state of their unit while a revision lands, appended or replacing, by this engine or by another: what arrives after a read has read its source is none of its answer; the next read of the new view has it") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val other = started(fixture)
    val of = identity()
    val messages = (0 until 6).map(index => s"m$index" -> s"needle $index").toList
    val id = storage.ingest("a", revision(of, 0, messages.take(2))).sessionId
    val before = storage.searchSessionMessages("a", id, view(1), "needle", None, 100)
    assertEquals(before.hits.map(_.position), List(0, 1))
    // An appended revision by another engine, inside the read's unit: its segment is none of the read's state.
    assertEquals(storage.searchSessionMessages("a", id, view(1), "needle", None, 100, meanwhile { other.ingest("a", revision(of, 1, messages.take(4))); () }), before)
    assertEquals(storage.searchSessionMessages("a", id, view(2), "needle", None, 100).hits.map(_.position), List(0, 1, 2, 3))
    assertEquals(storage.searchSessionMessages("a", id, view(1), "needle", None, 100), before, "the older revision is read as it was")
    val around = storage.readMessageContext("a", id, view(2), Span("m3", 0, 6), 2048, 2048)
    assertEquals((around.excerpts.map(_.source.messagePosition), around.next), (List(0, 1, 2, 3), None))
    // An appended revision by this storage's own engine, inside the context read's unit.
    assertEquals(storage.readMessageContext("a", id, view(2), Span("m3", 0, 6), 2048, 2048, meanwhile { storage.ingest("a", revision(of, 2, messages)); () }), around)
    assertEquals(storage.readMessageContext("a", id, view(3), Span("m3", 0, 6), 2048, 2048).excerpts.map(_.source.messagePosition), List(0, 1, 2, 3, 4, 5))
    // A revision that replaces the content (another epoch) while a Find of the head reads: the read is of the old head, whole.
    val third = storage.searchSessionMessages("a", id, view(3), "needle", None, 100)
    val replaced = storage.searchSessionMessages("a", id, view(3), "needle", None, 100, meanwhile { other.ingest("a", revision(of, 3, List("n0" -> "other text", "n1" -> "a needle elsewhere"))); () })
    assertEquals(replaced, third)
    assertEquals(storage.searchSessionMessages("a", id, view(4), "needle", None, 100).hits, List(MessageSearchHit("n1", 1)))
    assertEquals(storage.readMessageContext("a", id, view(4), Span("n1", 2, 8), 4, 4).excerpts.map(_.text), List("xt", "a needle els"))
  }}

  test("what Find and the context of a message cost: after the source's two statements the extent's and Find's one, or the anchor's and, where a side goes on, the one of the messages beside it; the storage's own statements of both end after 5 seconds whatever the budget, and a statement that the server ended is answered `deadline`; a larger legal envelope adds nothing to either read") { ClickHouseFixture { fixture =>
    val (storage, wire) = measured(fixture)
    assertEquals(fixture.limits.admittedStatement, 5.seconds)
    // Put the 3 MiB in the last message of both sources, outside the tested excerpts. Only their legal titles differ in size.
    val textBytes = 3 * 1024 * 1024
    val titleBytes = 8192
    val messageCount = 300
    val all = (0 until messageCount).map { index =>
      val text = if (index == messageCount - 1) "x" * textBytes else "lorem ipsum dolor " * 60
      s"m$index" -> (s"message $index " + text + (if (index % 50 == 0) "needle" else ""))
    }.toList
    val small = revision(identity(), 0, all)
    val id = storage.ingest("a", small).sessionId
    val large = storage.ingest("a", revision(identity(), 0, all).copy(metadata = small.metadata.copy(title = "t" * titleBytes))).sessionId
    val (source, engines, own) = (List("opening read", "several reads"), BigDecimal(20), BigDecimal(5))
    val extent = "statement: extent of a revision"
    def cost(what: String, expected: List[String], bounds: List[BigDecimal])(read: UUID => Any): Unit = {
      val at = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
      val (of, ofLarge) = (statements(wire)(read(id)), statements(wire)(read(large)))
      val started = System.nanoTime(); read(id); val millis = (System.nanoTime() - started) / 1000000
      def each(sent: List[MeasuredWire#Sent]): String = sent.map(statement => s"${statement.name} ${statement.answered}/${statement.read}").mkString(", ")
      println(s"chronicle-clickhouse cost: $what: ${of.size} statements, bytes answered/read: ${each(of)}; with a title of $titleBytes bytes: ${each(ofLarge)}; $millis ms (one run; load $at)")
      assertEquals(of.map(_.name), expected, what)
      assertEquals(of.map(_.bound), bounds, s"$what: the time bounds")
      assertEquals(ofLarge.map(_.name), expected, s"$what, under a larger legal envelope")
      assert(math.abs(ofLarge.map(_.answered).sum - of.map(_.answered).sum) < 256, s"$what: a larger legal envelope's answers")
    }
    // The engine's statement follows each statement of the storage's own, under the engine's own bound.
    val find = source ++ List(extent, floor, "statement: find", floor)
    val (anchor, last) = ("statement: the anchor's message", List("statement: costs of excerpts", floor, "statement: excerpts", floor))
    cost("searchSessionMessages, a page of 6 hits among 300 messages", find ++ List("statement: ids of a page", floor), List(engines, engines, own, engines, own, engines, own, engines))(of => assertEquals(storage.searchSessionMessages("a", of, view(1), "NEEDLE", None, 100).hits.size, 6))
    cost("searchSessionMessages, a page of 2 and its lookahead, admitted", find ++ List("statement: ids of a page", floor), List(engines, engines, own, engines, own, engines, own, engines))(of => assertEquals(storage.searchSessionMessages("a", of, view(1), "needle", None, 2, limited(1000000)).hits.size, 2))
    cost("searchSessionMessages, no message matches", find, List(engines, engines, own, engines, own, engines))(of => assertEquals(storage.searchSessionMessages("a", of, view(1), "absent", None, 100).hits, Nil))
    cost("readMessageContext, the anchor alone", source ++ List(extent, floor, anchor, floor) ++ last, List(engines, engines, own, engines, own, engines, own, engines, own, engines))(of => storage.readMessageContext("a", of, view(1), Span("m7", 0, 7), 0, 0))
    cost("readMessageContext, 64 bytes a side within the anchor's message", source ++ List(extent, floor, anchor, floor) ++ last, List(engines, engines, own, engines, own, engines, own, engines, own, engines))(of =>
      assertEquals(storage.readMessageContext("a", of, view(1), Span("m7", 500, 507), 64, 64).excerpts.size, 1))
    cost("readMessageContext, 2048 bytes a side across four messages", source ++ List(extent, floor, anchor, floor, "statement: messages beside the anchor", floor) ++ last, List(engines, engines, own, engines, own, engines, own, engines, own, engines, own, engines))(of =>
      assertEquals(storage.readMessageContext("a", of, view(1), Span("m7", 0, 7), 2048, 2048).excerpts.size, 4))
    // A statement that the server ended at its bound: `deadline`, as PostgreSQL's adapters answer theirs.
    val (found, around) = (() => storage.searchSessionMessages("a", id, view(1), "needle", None, 100), () => storage.readMessageContext("a", id, view(1), Span("m7", 0, 7), 2048, 2048))
    List("statement: find" -> found, "statement: ids of a page" -> found, "statement: the anchor's message" -> around, "statement: messages beside the anchor" -> around,
      "statement: costs of excerpts" -> around, "statement: excerpts" -> around).foreach { (statement, read) =>
      wire.ending = Some(statement)
      val error = intercept[DomainError](read())
      assertEquals((error.code, wire.ending), ("deadline", None), statement)
    }
  }}

  test("a reader who may not read the session is told that there is none, by Find and by the context of a message alike: another user, an id that no session has, and the owner once it is disabled, each with a cursor and an anchor that exist; nothing is charged and no statement follows the source's") { ClickHouseFixture { fixture =>
    val (storage, wire) = measured(fixture)
    val id = storage.ingest("a", revision(identity(), 0, (0 until 4).map(index => s"m$index" -> s"needle $index").toList)).sessionId
    val cursor = storage.searchSessionMessages("a", id, view(1), "needle", None, 2).nextCursor
    val anchor = Span("m1", 0, 6)
    assert(cursor.nonEmpty && storage.readMessageContext("a", id, view(1), anchor, 4, 4).excerpts.nonEmpty)
    def refused(reader: String, session: UUID): Unit =
      List[ReadBudget => Any](budget => storage.searchSessionMessages(reader, session, view(1), "needle", cursor, 2, budget), budget => storage.readMessageContext(reader, session, view(1), anchor, 4, 4, budget)).foreach { read =>
        val charged = new Charged
        val sent = statements(wire) { val error = intercept[DomainError](read(charged.budget)); assertEquals((error.code, error.detail), ("not-found", "session not found")) }
        assertEquals((charged.taken, sent.map(_.name)), (Nil, List("opening read", "several reads")), s"reader $reader, session $session")
      }
    refused("b", id)
    refused("a", UUID.randomUUID())
    store(storage).disable("a")
    refused("a", id)
  }}

  test("Find matches the text of a message and nothing else of it: a literal that its role, its id or the stored value's own words hold and no text holds finds nothing, and the fold is the archive's, the same for the text and for the literal") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val id = storage.ingest("a", revision(identity(), 0, List("identifier-one" -> "First TEXT", "identifier-two" -> "second text with \"quotes\" and a \\ and İstanbul ΟΔΟΣ"))).sessionId
    def found(literal: String): List[Int] = storage.searchSessionMessages("a", id, view(1), literal, None, 100).hits.map(_.position)
    assertEquals(List("assistant", "user", "identifier", "role", "\"text\"", "timestamp").map(found), List.fill(6)(Nil))
    assertEquals(List("text", "FIRST text", "\"QUOTES\" AND A \\", "i\u0307stanbul", "οδος", "ΟΔΟΣ").map(found), List(List(0, 1), List(0), List(1), List(1), List(1), List(1)))
    assertEquals(found("οδοσ"), Nil, "a final sigma is not the sigma inside a word")
  }}
}
