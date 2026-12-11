package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import com.mongodb.client.model.Filters
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.mongodb.{Doc, ServerSuite}
import scala.concurrent.duration.*

/** The reads of a session on the MongoDB storage (`Reads`, `Views`, `Content`, `ClaimedContent`): who reads a source,
  * the views, what each read charges and that it charges before it fetches, pages across the appends of an epoch, the
  * status page, the port's last step, a read beside a writer and beside an ingest in flight, the messages a claim
  * reads, the bound of an admitted read's statements, and what the reads cost. What every store has of these reads is
  * SessionReadsContract's, whose MongoDB leg runs the cases this storage has the parts for: most of them arrange a
  * publication or a share, so the cases here state the same sentences for a revision without a generation. */
final class MongoSessionReadsTest extends munit.FunSuite with SessionReadsFixtures with MongoContentFixtures {
  override val munitTimeout: Duration = 3.minutes
  protected def adapter: StoreAdapter = MongoAdapter
  private def view(revision: Int): ContentView = ContentView(revision, None)
  private def charge(head: Int): Long = viewCharge(head, None)
  /** A budget whose first charge runs `work`, on a thread of its own, while the read's unit is open. */
  private def meanwhile(work: => Unit): ReadBudget = {
    var fired = false
    ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = if (!fired) { fired = true; elsewhere(work) } })
  }
  private def purged(storage: MongoStorage, id: UUID): Unit = { val live = sourceOf(storage, id); storage.writing(_.in("ch_sources").put(Sources.document(live.copy(tombstone = true)))) }

  test("a source is read by its owner while the owner is an enabled user and the source is not purged; any other id and reader is answered as an id that names no session, by every read, and nothing is charged for it") { MongoFixture { fixture =>
    val storage = started(fixture)
    val id = storage.ingest("a", request(List("one", "two", "three"))).sessionId
    val missing = UUID.randomUUID()
    val reads = List[(String, (String, UUID, ReadBudget) => Any)](
      ("session", (reader, id, _) => storage.session(reader, id)),
      ("readSession", (reader, id, budget) => storage.readSession(reader, id, None, budget)),
      ("readSession of a view", (reader, id, budget) => storage.readSession(reader, id, Some(view(1)), budget)),
      ("messages", (reader, id, budget) => storage.messages(reader, id, 0, 100, None, budget)),
      ("messages of a view", (reader, id, budget) => storage.messages(reader, id, 0, 100, Some(view(1)), budget)),
      ("pageChunks", (reader, id, budget) => storage.pageChunks(reader, id, 0, 100, None, budget)),
      ("pageChunks of a view", (reader, id, budget) => storage.pageChunks(reader, id, 0, 100, Some(view(1)), budget)),
      ("locateMessage", (reader, id, _) => storage.locateMessage(reader, id, view(1), "m1")))
    def nobody(why: String): Unit = reads.foreach { (name, read) => assertEquals(refused(read("a", id, ReadBudget.unrestricted)), noSession, s"$name: $why") }
    reads.foreach { (name, read) =>
      read("a", id, ReadBudget.unrestricted)
      List("unrestricted" -> (() => ReadBudget.unrestricted), "without a byte" -> (() => limited(0))).foreach { (budgeted, budget) =>
        assertEquals(refused(read("b", id, budget())), noSession, s"$name $budgeted: an id of another owner")
        assertEquals(refused(read("a", missing, budget())), noSession, s"$name $budgeted: an id of no session")
        assertEquals(refused(read("unknown-user", id, budget())), noSession, s"$name $budgeted: a reader that is no user")
        assertEquals(refused(read("x" * 2000, id, budget())), noSession, s"$name $budgeted: a reader of a long id")
      }
      val charged = new Charged
      assertEquals(refused(read("b", id, charged.budget)), noSession, name); assertEquals(charged.taken, Nil, s"$name charged an unreadable id")
    }
    assertEquals(refused(storage.readSession("a", id, None, limited(0)))._1, "read-budget", "a readable session is refused by the reader's own budget first")
    assertEquals(storage.statuses("b", 0, 100), StatusResult(Nil, 0)); assertEquals(storage.statuses("unknown-user", 0, 100), StatusResult(Nil, 0))
    assertEquals(storage.statuses("x" * 2000, 0, 100), StatusResult(Nil, 0))
    storage.writing(Users.enable(_, "a", false))
    nobody("a disabled owner, who reads as a disabled reader")
    assertEquals(storage.statuses("a", 0, 100), StatusResult(Nil, 0))
    storage.writing(Users.enable(_, "a", true))
    reads.foreach((_, read) => read("a", id, ReadBudget.unrestricted)); assertEquals(storage.statuses("a", 0, 100).total, 1)
    // A purged source, as a purge would leave its document: nothing of this storage sets the mark.
    purged(storage, id)
    nobody("a purged source")
  }}

  test("a read given a view answers of that view while the head moves on and its epoch grows, and the default view is the head while nothing is published; a view the session does not have is refused, never answered of another, having charged the session's view and nothing else") { MongoFixture { fixture =>
    val storage = started(fixture, small)
    val of = identity()
    // Three revisions of one epoch, each an append; then one that puts a message before the others, an epoch of its own.
    val first = revision(of, 0, numbered(3)); val id = storage.ingest("a", first).sessionId
    assertEquals(storage.session("a", id).view, view(1))
    val second = revision(of, 1, numbered(5)).copy(metadata = first.metadata.copy(title = "second title"))
    storage.ingest("a", second)
    def texts(of: Option[ContentView]): List[String] = storage.messages("a", id, 0, 100, of).messages.map(_.text)
    assertEquals((storage.session("a", id).view, texts(None), texts(Some(view(1)))), (view(2), numbered(5).map(_._2), numbered(3).map(_._2)))
    assertEquals(storage.locateMessage("a", id, view(1), "m1"), MessageLocation(view(1), 1, 3)); assertEquals(storage.locateMessage("a", id, view(2), "m4"), MessageLocation(view(2), 4, 5))
    assertEquals(refused(storage.locateMessage("a", id, view(1), "m4")), ("not-found", "message not found"), "a message of the epoch beyond the revision's count is no message of the revision")
    val third = revision(of, 2, numbered(40)).copy(metadata = first.metadata.copy(title = "third title"))
    storage.ingest("a", third)
    val fourth = revision(of, 3, ("m9" -> "zero") :: numbered(2)).copy(metadata = first.metadata.copy(title = "fourth title"))
    storage.ingest("a", fourth)
    assertEquals((1 to 4).map(number => revisionOf(storage, id, number).base), Vector(1, 1, 1, 4))
    assertEquals((storage.session("a", id).view, storage.session("a", id).revision, storage.session("a", id).indexedRevision, texts(None)), (view(4), 4, None, List("zero") ++ numbered(2).map(_._2)))
    // Every view answers of its own revision: its messages, its description, where a message stands; it has no chunks.
    List(view(1) -> (first, 3), view(2) -> (second, 5), view(3) -> (third, 40), view(4) -> (fourth, 3)).foreach { case (of, (stored, count)) =>
      val page = storage.messages("a", id, 0, 100, Some(of))
      assertEquals((page.view, page.total, page.messages), (of, count, stored.messages), of.toString)
      val read = storage.readSession("a", id, Some(of))
      assertEquals((read.session, read.chunks), (SessionInfo(of, id, "a", 4, None, stored.metadata, stored.source, stored.completion, stored.redacted), Nil), of.toString)
      assertEquals(storage.pageChunks("a", id, 0, 100, Some(of)), ChunksResult(Nil, 0, 0, of), of.toString)
      assertEquals(storage.locateMessage("a", id, of, stored.messages.last.id), MessageLocation(of, count - 1, count), of.toString)
    }
    assertEquals(storage.session("a", id), storage.readSession("a", id, None).session)
    assertEquals(storage.pageChunks("a", id, 100100, 100, None), ChunksResult(Nil, 0, 100100, view(4)))
    /** The reads that take a view, by name, under a budget. */
    def pinned(of: ContentView): List[(String, ReadBudget => Any)] = List(("readSession", storage.readSession("a", id, Some(of), _)), ("messages", storage.messages("a", id, 0, 100, Some(of), _)),
      ("pageChunks", storage.pageChunks("a", id, 0, 100, Some(of), _)), ("locateMessage", _ => storage.locateMessage("a", id, of, "m1")))
    def all(of: ContentView, expected: (String, String), why: String, charged: List[Long]): Unit = pinned(of).foreach { (name, read) =>
      assertEquals(refused(read(ReadBudget.unrestricted)), expected, s"$name: $why")
      val taken = new Charged
      assertEquals(refused(read(taken.budget)), expected, s"$name: $why"); assertEquals(taken.taken, if (name == "locateMessage") Nil else charged, s"$name: $why")
    }
    val invalid = ("invalid", "content revision must be positive")
    all(view(0), invalid, "revision 0", List(charge(4)))
    all(ContentView(-1, Some(UUID.randomUUID())), invalid, "a negative revision, whatever its generation", List(charge(4)))
    all(view(5), noView, "a revision past the head", List(charge(4)))
    all(ContentView(1, Some(UUID.randomUUID())), noView, "a generation, which is no published generation of a session that has published none", List(charge(4)))
    all(ContentView(5, Some(UUID.randomUUID())), noView, "a generation of a revision the source does not have", List(charge(4)))
    // What a read refuses of its own arguments it refuses before it asks the store, whatever the id.
    val taken = new Charged
    val asked = sent(fixture) {
      List("a" -> id, "b" -> id, "a" -> UUID.randomUUID()).foreach { (reader, session) =>
        List((-1, 100), (0, 0), (0, 101)).foreach { (offset, limit) =>
          assertEquals(refused(storage.messages(reader, session, offset, limit, None, taken.budget)), ("invalid", "invalid content page bounds"))
          assertEquals(refused(storage.pageChunks(reader, session, offset, limit, None, taken.budget)), ("invalid", "invalid content page bounds"))
        }
        List("", "m" * 257).foreach(message => assertEquals(refused(storage.locateMessage(reader, session, view(1), message)), ("invalid", "invalid text length")))
        assertEquals(refused(storage.statuses(reader, 0, 0, taken.budget)), ("invalid", "invalid page bounds"))
      }
    }
    assertEquals((taken.taken, asked), (Nil, Vector.empty))
    assertEquals(refused(storage.locateMessage("a", id, view(1), "m" * 256)), ("not-found", "message not found"))
    assertEquals(refused(storage.locateMessage("a", id, view(1), "M1")), ("not-found", "message not found"), "an id is matched as it is written")
  }}

  test("a read over its budget returns nothing and one within it returns what an unrestricted read returns; each read charges what the port states, in its order, and by the costs stored at the ingest") { MongoFixture { fixture =>
    val storage = started(fixture)
    val original = request(List("first source text", "second source text", "third source text")); val receipt = storage.ingest("a", original); val id = receipt.sessionId
    val messages = SnapshotProjection(original).messages
    val described = storage.readSession("a", id, None)
    val jobs = storage.statuses("a", 0, 100).jobs
    assertEquals(jobs.map(_.id), List(receipt.jobId))
    /** One read under budgets: what it charges, that exactly that much admits it, and that a byte less refuses it. */
    def budgeted[A](name: String, expected: List[Long])(read: ReadBudget => A): Unit = {
      val charged = new Charged; val open = read(ReadBudget.unrestricted)
      assertEquals(read(charged.budget), open, name); assertEquals(charged.taken, expected, s"$name: its charges")
      assertEquals(read(limited(expected.sum)), open, s"$name: a budget of exactly its charges")
      if (expected.sum > 0) assertEquals(refused(read(limited(expected.sum - 1))), ("read-budget", "source read limit exceeded"), s"$name: a byte short")
      expected.scanLeft(0L)(_ + _).dropRight(1).filter(_ < expected.sum).foreach(bytes => assertEquals(refused(read(limited(bytes)))._1, "read-budget", s"$name: $bytes bytes"))
      val shared = limited(2 * expected.sum - 1)
      assertEquals(read(shared), open, name); assertEquals(refused(read(shared))._1, "read-budget", s"$name: a shared admission")
    }
    val sessionView = charge(1)
    budgeted("readSession", List(sessionView, descriptionRow(described.session)))(storage.readSession("a", id, None, _))
    budgeted("readSession of the source view", List(sessionView, descriptionRow(described.session)))(storage.readSession("a", id, Some(view(1)), _))
    budgeted("messages", List(sessionView, countCharge("message_count", 3) + messages.map(messageRow).sum))(storage.messages("a", id, 0, 100, None, _))
    budgeted("messages from the second, one", List(sessionView, countCharge("message_count", 3) + messageRow(messages(1))))(storage.messages("a", id, 1, 1, Some(view(1)), _))
    budgeted("messages past the last", List(sessionView, countCharge("message_count", 3)))(storage.messages("a", id, 3, 100, None, _))
    budgeted("statuses", List(countCharge("count", 1) + jobs.map(jobRow).sum))(storage.statuses("a", 0, 100, _))
    budgeted("statuses past the last", List(countCharge("count", 1)))(storage.statuses("a", 1, 100, _))
    budgeted("statuses of a reader without a job", List(countCharge("count", 0)))(storage.statuses("c", 0, 100, _))
    budgeted("statuses of a reader that is no user", List(countCharge("count", 0)))(storage.statuses("unknown-user", 0, 100, _))
    // A view without a generation has no chunks to charge; the charge is made all the same.
    val chunks = new Charged
    assertEquals(storage.pageChunks("a", id, 0, 100, None, chunks.budget), ChunksResult(Nil, 0, 0, view(1))); assertEquals(chunks.taken, List(sessionView, 0L))
    // The numbers themselves: those of every store for these messages (SessionReadsContract, and the ClickHouse storage's suite).
    val numbers = List[(String, ReadBudget => Any)](("readSession", storage.readSession("a", id, None, _)), ("messages", storage.messages("a", id, 0, 100, None, _)),
      ("statuses", storage.statuses("a", 0, 100, _))).map { (name, read) => val charged = new Charged; read(charged.budget); name -> charged.taken }
    assertEquals(numbers, List("readSession" -> List(46L, 507L), "messages" -> List(46L, 394L), "statuses" -> List(245L)))
  }}

  test("a read charges before it fetches: the statements before a charge answer numbers and nothing of what the charge is for, in answers of some hundred bytes where the content is megabytes, and a refused charge is followed by no statement") { MongoFixture { fixture =>
    val storage = started(fixture)
    // Keep the megabytes in the page's message texts (1 MiB each); the description has a legal 8 KiB title.
    val mebibyte = 1024 * 1024
    val titleBytes = 8192
    val original = request(List("one ", "two ", "six ").map(word => word * (mebibyte / word.length)))
    val id = storage.ingest("a", original.copy(metadata = original.metadata.copy(title = "t" * titleBytes))).sessionId
    /** The statements of `read` under a budget that admits it, and of the same read under a budget that refuses its last charge. */
    def charged(read: ReadBudget => Any): (Vector[Sent], Vector[Sent]) = {
      val taken = new Charged
      val whole = sent(fixture) { read(taken.budget); () }
      (whole, sent(fixture)(assertEquals(refused(read(limited(taken.taken.sum - 1)))._1, "read-budget")))
    }
    val frame = Vector("ch_sources query", "ch_users query", "ponygirls_indexing_preferences query")
    val last = Vector("ch_epochs query", "ch_epochs query")
    def numbers(statements: Vector[Sent], what: String): Unit = assert(statements.map(_.bytes).sum < 4096, s"$what: ${statements.mkString(", ")}")
    // A page of messages: the extent of the revision and the numbers of its positions; then the heads' rests and the pieces.
    val (page, refusedPage) = charged(storage.messages("a", id, 0, 100, None, _))
    assertEquals(refusedPage.map(_.named), frame ++ Vector("ch_revisions query", "ch_messages query"), "no value of a refused page is fetched")
    numbers(refusedPage, "the statements before a page's charge")
    assertEquals(page.map(_.named).filterNot(_ == "ch_message_pieces getmore"), refusedPage.map(_.named) ++ Vector("ch_messages query", "ch_message_pieces query") ++ last)
    assert(page.filter(_.named.startsWith("ch_message_pieces")).map(_.bytes).sum > 3 * mebibyte, page.toString)
    // A description: the cost of the description, a number; then the envelope.
    val (description, refusedDescription) = charged(storage.readSession("a", id, None, _))
    assertEquals(refusedDescription.map(_.named), frame ++ Vector("ch_revisions query"), "no envelope of a refused description is fetched")
    numbers(refusedDescription, "the statements before a description's charge")
    assertEquals(description.map(_.named), refusedDescription.map(_.named) ++ Vector("ch_revisions query") ++ last)
    assert(description(4).bytes > titleBytes && description.patch(4, Nil, 1).map(_.bytes).sum < 4096, description.toString)
    // A status page: the pending purges, count and the costs of the page's jobs; then the jobs.
    val (status, refusedStatus) = charged(storage.statuses("a", 0, 100, _))
    assertEquals(refusedStatus.map(_.named), Vector("ch_users query", "ch_members query", "ponygirls_indexing_preferences query", "ch_purged_sources query", "ch_jobs aggregate", "ch_jobs query"), "no job of a refused page is fetched")
    assertEquals(status.map(_.named), refusedStatus.map(_.named) ++ Vector("ch_jobs query") ++ last)
    assert(refusedStatus.last.bytes < status(refusedStatus.size).bytes, s"the costs of a page's jobs are a projection of them: $status")
    // A page, a location and a page of chunks answer nothing of the envelope, whoever asks and under any budget.
    val pinned = Some(view(1))
    List[(String, () => Any)](
      ("messages, a budget of 0", () => refused(storage.messages("a", id, 0, 100, None, limited(0)))),
      ("messages, a reader who may not read the source", () => refused(storage.messages("b", id, 0, 100, pinned))),
      ("messages past the last", () => storage.messages("a", id, 3, 100, pinned)),
      ("pageChunks", () => storage.pageChunks("a", id, 0, 100, None)),
      ("pageChunks, a budget of 0", () => refused(storage.pageChunks("a", id, 0, 100, pinned, limited(0)))),
      ("locateMessage", () => storage.locateMessage("a", id, view(1), "m1")),
      ("locateMessage, a reader who may not read the source", () => refused(storage.locateMessage("b", id, view(1), "m1"))),
      ("readSession, a reader who may not read the source", () => refused(storage.readSession("b", id, pinned))),
      ("readSession, a budget of 0", () => refused(storage.readSession("a", id, pinned, limited(0))))).foreach((what, read) => numbers(sent(fixture) { read(); () }, what))
    // The envelope travels for a description alone: once, by its revision's key.
    List[(String, () => Any)](("session", () => storage.session("a", id)), ("readSession", () => storage.readSession("a", id, None)), ("readSession, a pinned view", () => storage.readSession("a", id, pinned))).foreach { (what, read) =>
      val statements = sent(fixture) { read(); () }
      assertEquals(statements.map(_.named), frame ++ Vector("ch_revisions query") ++ last, what)
      assert(statements(3).bytes > titleBytes && statements.patch(3, Nil, 1).map(_.bytes).sum < 4096, s"$what: $statements")
    }
  }}

  test("every statement of the reads goes by an index and examines the keys of what it answers: a page of a hundred messages a hundred keys of the heads, whatever its position; a message's id one key of the index of the ids; a status page the keys of the reader's jobs; Find the keys of the pieces past its cursor; the context of a message the keys of the pieces that it asks about") { MongoFixture { fixture =>
    val storage = started(fixture)
    val all = (0 until 300).map(index => s"m$index" -> (s"message $index " + (if (index % 100 == 7) "needle" else "plain"))).toList
    val id = storage.ingest("a", revision(identity(), 0, all)).sessionId
    (0 until 5).foreach(_ => storage.ingest("b", Fixtures.snapshot()))
    val log = new StatementLog(fixture)
    def plans(read: => Any): Vector[Statement] = { val statements = log.during { read; () }; assert(statements.nonEmpty && !statements.exists(_.scanned), statements.mkString("; ")); statements }
    def on(statements: Vector[Statement], collection: String): Vector[(Option[String], Long, Long, Long)] = statements.filter(_.collection == collection).map(statement => (statement.plan, statement.keys, statement.documents, statement.answered))
    try {
      val byKey = Some("IXSCAN { _id: 1 }")
      val page = plans(storage.messages("a", id, 200, 100, None, limited(1L << 30)))
      assertEquals(on(page, "ch_messages"), Vector((byKey, 100L, 100L, 100L), (byKey, 100L, 100L, 100L)), "the numbers of a page, and its heads")
      assertEquals(on(page, "ch_message_pieces"), Vector((byKey, 100L, 100L, 100L)))
      assertEquals(on(plans(storage.messages("a", id, 0, 100, None)), "ch_messages").map(_._2), Vector(100L, 100L), "a page at the first position examines as many keys")
      assertEquals(on(plans(storage.locateMessage("a", id, ContentView(1, None), "m299")), "ch_messages"), Vector((Some("IXSCAN { epoch: 1, id: 1 }"), 1L, 1L, 1L)))
      assertEquals(on(plans(refused(storage.locateMessage("a", id, ContentView(1, None), "absent"))), "ch_messages"), Vector((Some("IXSCAN { epoch: 1, id: 1 }"), 0L, 0L, 0L)))
      val status = plans(storage.statuses("a", 0, 100, limited(1L << 30)))
      assertEquals(on(status, "ch_jobs").map(found => (found._1.map(_.takeWhile(_ != '}')), found._2)), Vector((Some("COUNT_SCAN { owner: 1, _id: 1 "), 1L), (Some("IXSCAN { owner: 1, _id: 1 "), 1L), (Some("IXSCAN { owner: 1, _id: 1 "), 1L)),
        "the count, a scan of the keys alone, the costs and the page read the reader's one job and none of another owner's five")
      val found = plans(assertEquals(storage.searchSessionMessages("a", id, ContentView(1, None), "NEEDLE", None, 2).hits.map(_.position), List(7, 107)))
      assertEquals(on(found, "ch_message_pieces"), Vector((byKey, 208L, 208L, 3L)), "the pieces to the third message that holds the literal, the page's lookahead")
      val next = storage.searchSessionMessages("a", id, ContentView(1, None), "NEEDLE", None, 2).nextCursor
      assertEquals(on(plans(storage.searchSessionMessages("a", id, ContentView(1, None), "NEEDLE", next, 2)), "ch_message_pieces"), Vector((byKey, 192L, 192L, 1L)), "from the position after the cursor's to the revision's last")
      val around = plans(storage.readMessageContext("a", id, ContentView(1, None), Span("m150", 2, 5), 0, 2048))
      assertEquals(on(around, "ch_message_pieces").map(_._4), Vector(1L, 5L, 5L), "the anchor's piece for its flags; the pieces of the five messages read, for their measures and for their parts")
      assertEquals(on(around, "ch_messages").map(found => (found._1, found._4)), Vector((Some("IXSCAN { epoch: 1, id: 1 }"), 1L), (byKey, 4L), (byKey, 5L)), "the anchor by its id; the four heads after it; the heads of the excerpts")
      assert((on(around, "ch_message_pieces") ++ on(around, "ch_messages")).forall((_, keys, documents, answered) => documents == answered && keys <= answered + 1), around.mkString("; "))
    } finally log.close()
  }}

  test("a message page is its positions in order across the appends of its epoch, as many as asked for and no further than the revision, and holds the longest run whose rows fit the page's bound, at least one; a text of several pieces and an empty one are read as they were sent") { MongoFixture { fixture =>
    val storage = started(fixture, small)
    val of = identity()
    val all = (0 until 120).map(index => s"m$index" -> (if (index % 11 == 5) "" else s"text of message $index: ${"é" * (index % 7)}${"Σ long " * (index % 13)}")).toList
    val id = List(50, 100, 120).zipWithIndex.map((count, head) => storage.ingest("a", revision(of, head, all.take(count))).sessionId).head
    assertEquals((1 to 3).map(number => revisionOf(storage, id, number).base), Vector(1, 1, 1))
    assert(keys(fixture, Pieces.collection).size > 3 * 120, "most texts are several pieces")
    def page(offset: Int, limit: Int, of: Option[ContentView] = None): MessagesResult = storage.messages("a", id, offset, limit, of)
    def ids(from: Int, until: Int): List[String] = (from until until).map(index => s"m$index").toList
    assertEquals((page(0, 100).messages.map(_.id), page(0, 100).total, page(0, 100).offset, page(0, 100).view), (ids(0, 100), 120, 0, view(3)))
    assertEquals(page(0, 100).messages.map(_.text), all.take(100).map(_._2))
    assertEquals(page(95, 100).messages.map(_.id), ids(95, 120)); assertEquals(page(8, 5).messages.map(_.id), ids(8, 13)); assertEquals(page(49, 2).messages.map(_.id), ids(49, 51))
    assertEquals(page(119, 100).messages.map(_.id), ids(119, 120)); assertEquals(page(120, 100), MessagesResult(Nil, 120, 120, view(3))); assertEquals(page(Int.MaxValue, 100), MessagesResult(Nil, 120, Int.MaxValue, view(3)))
    assertEquals(Iterator.iterate(page(0, 7))(last => page(last.offset + last.messages.size, 7)).takeWhile(_.messages.nonEmpty).flatMap(_.messages).toList, revision(of, 2, all).messages)
    assertEquals(page(40, 100, Some(view(1))).messages.map(_.id), ids(40, 50)); assertEquals(page(40, 100, Some(view(2))).messages.map(_.id), ids(40, 100))
    // The bound of a page is the rows' cost by the read budget's measure.
    val rows = storage.messages("a", id, 0, 100, None).messages.map(messageRow)
    def within(offset: Int, bytes: Long): List[String] = storage.messages("a", id, offset, 100, Some(view(3)), ReadBudget.unrestricted, bytes).messages.map(_.id)
    assertEquals(within(0, rows.take(3).sum), ids(0, 3)); assertEquals(within(0, rows.take(3).sum - 1), ids(0, 2)); assertEquals(within(10, rows.slice(10, 12).sum), ids(10, 12))
    assertEquals(within(0, 1), ids(0, 1)); assertEquals(within(0, 0), ids(0, 1)); assertEquals(within(20, rows.slice(20, 100).sum), ids(20, 100))
    // A page whose first message is above the bound is that message alone, and a budget is charged its row.
    val charged = new Charged
    assertEquals(storage.messages("a", id, 12, 100, None, charged.budget, 10L).messages.map(_.id), ids(12, 13))
    assertEquals(charged.taken, List(charge(3), countCharge("message_count", 120) + rows(12)))
  }}

  test("a status page is the jobs of the reader's sources, in the order of their ids, every revision's and not only the head's; its count and its page are of one state, and its bounds are a page's; a Running job that its owner's indexing no longer admits is shown parked, and charged as it is shown") { MongoFixture { fixture =>
    val storage = started(fixture)
    val original = Fixtures.snapshot()
    val receipts = storage.ingest("a", original) :: List.fill(4)(storage.ingest("a", Fixtures.snapshot())); val foreign = storage.ingest("b", Fixtures.snapshot())
    val expected = receipts.map(_.jobId).sortBy(_.toString)
    val all = storage.statuses("a", 0, 100)
    assertEquals((all.jobs.map(_.id), all.total), (expected, 5))
    assertEquals(all.jobs.map(found => (found.sessionId, found.revision, found.state, found.attempts, found.error, found.completedWindows, found.totalWindows, found.failureStage)).toSet,
      receipts.map(receipt => (receipt.sessionId, 1, JobState.Queued, 0, Option.empty[String], 0, Option.empty[Int], Option.empty[IndexingFailureStage])).toSet)
    assertEquals((storage.statuses("a", 0, 2).jobs.map(_.id), storage.statuses("a", 0, 2).total), (expected.take(2), 5))
    assertEquals(storage.statuses("a", 2, 2).jobs.map(_.id), expected.slice(2, 4)); assertEquals(storage.statuses("a", 4, 100).jobs.map(_.id), expected.drop(4))
    assertEquals(storage.statuses("a", 5, 100), StatusResult(Nil, 5)); assertEquals(storage.statuses("a", 100000, 100), StatusResult(Nil, 5))
    assertEquals(storage.statuses("b", 0, 100).jobs.map(_.id), List(foreign.jobId)); assertEquals(storage.statuses("c", 0, 100), StatusResult(Nil, 0))
    val next = storage.ingest("a", original.copy(requestId = UUID.randomUUID(), expectedRevision = 1))
    assertEquals((storage.statuses("a", 0, 100).jobs.map(_.id), storage.statuses("a", 0, 100).total), ((next.jobId :: expected).sortBy(_.toString), 6))
    assertEquals(storage.statuses("a", 0, 100).jobs.filter(_.sessionId == next.sessionId).map(found => (found.revision, found.state, found.error)).sortBy(_._1),
      List((1, JobState.Failed, Some(Jobs.supersededRevision)), (2, JobState.Queued, None)))
    // An admitted read answers the page an unrestricted one answers, page by page.
    (0 to 6).foreach(offset => assertEquals(storage.statuses("a", offset, 2, limited(100000)), storage.statuses("a", offset, 2), s"from $offset"))
    val bounds = ("invalid", "invalid page bounds")
    List((-1, 100), (100001, 1), (0, 0), (0, 101)).foreach((offset, limit) => List("a", "c", "unknown-user").foreach(reader => assertEquals(refused(storage.statuses(reader, offset, limit)), bounds, s"$reader $offset+$limit")))
    // The count and the page are of one state: a job that arrives while the page is read is in neither.
    val across = storage.statuses("a", 0, 100, meanwhile { storage.ingest("a", Fixtures.snapshot()); () })
    assertEquals((across.jobs.size, across.total, storage.statuses("a", 0, 100).total), (6, 6, 7))
    // A Running job, as a claim leaves it, in the indexing epoch of its owner: shown as it is kept.
    val now = storage.reading(_.now)
    val running = jobOf(storage, next.jobId).copy(state = JobState.Running, fence = 1L, attempts = 2, until = Some(now.plusSeconds(300)), completed = 3, total = Some(9))
    storage.writing(JobDocs.put(_, running))
    def shown(of: MongoStorage, budget: ReadBudget = ReadBudget.unrestricted): JobInfo = of.statuses("a", 0, 100, budget).jobs.find(_.id == next.jobId).get
    assertEquals(shown(storage), JobInfo(next.jobId, next.sessionId, 2, JobState.Running, 2, None, 3, Some(9), None))
    // An attempt of another indexing epoch than its owner's, and any attempt while the owner's indexing is off: parked.
    val parked = JobInfo(next.jobId, next.sessionId, 2, JobState.Queued, 1, None, 0, None, None)
    storage.writing(JobDocs.put(_, running.copy(indexingEpoch = 7L)))
    val charged = new Charged
    assertEquals((shown(storage), shown(storage, charged.budget)), (parked, parked))
    val listed = storage.statuses("a", 0, 100).jobs
    assertEquals(charged.taken, List(countCharge("count", 7) + listed.map(jobRow).sum), "a parked job costs what the job that the page shows costs")
    assert(jobRow(parked) != jobRow(running.info))
    storage.writing(JobDocs.put(_, running))
    val off = fixture.storage(fixture.store(), config.copy(indexingPolicy = config.indexingPolicy.copy(defaultEnabled = false)), Limits.production, UnitSeam.none)
    assertEquals((shown(off), shown(storage)), (parked, running.info))
  }}

  test("a read that can return indexed content is unavailable when the indexing epoch moved between the state it read and its return, and is answered when made again; a read of a view without a generation is answered across the change, and any read across a unit that leaves the indexing epoch") { MongoFixture { fixture =>
    val storage = started(fixture)
    val id = storage.ingest("a", request(List("first source text", "second source text"))).sessionId
    var changes = 0
    /** What the switch of an owner's indexing would do to the counter (the account plane's): the next value, in a unit. */
    def switched(): Unit = { changes += 1; storage.writing(unit => assert(unit.in("ch_epochs").update(Filters.eq("_id", "indexing"), Doc("$inc" -> Doc("value" -> Doc.long(1L)))))) }
    val changed = ("unavailable", "indexing policy changed during read; retry the request")
    val indexed = List[(String, ReadBudget => Any)](("readSession", storage.readSession("a", id, None, _)), ("readSession of the source view", storage.readSession("a", id, Some(view(1)), _)),
      ("messages", storage.messages("a", id, 0, 100, None, _)), ("pageChunks", storage.pageChunks("a", id, 0, 100, None, _)), ("statuses", storage.statuses("a", 0, 100, _)))
    indexed.foreach { (name, read) =>
      val open = read(ReadBudget.unrestricted)
      assertEquals(refused(read(meanwhile(switched()))), changed, name)
      assertEquals(read(ReadBudget.unrestricted), open, s"$name: the read made again")
    }
    val unindexed = List[(String, ReadBudget => Any)](("messages of the source view", storage.messages("a", id, 0, 100, Some(view(1)), _)), ("pageChunks of the source view", storage.pageChunks("a", id, 0, 100, Some(view(1)), _)))
    unindexed.foreach { (name, read) => assertEquals(read(meanwhile(switched())), read(ReadBudget.unrestricted), name) }
    assertEquals((changes, storage.indexing()), (indexed.size + unindexed.size, (indexed.size + unindexed.size).toLong), "every read charged its budget, and so every read ran across a change")
    // A unit that leaves the indexing epoch: the last step reads the counter again and finds it as it was.
    indexed.foreach { (name, read) =>
      assertEquals(read(meanwhile { storage.ingest("b", Fixtures.snapshot()); () }), read(ReadBudget.unrestricted), s"$name: across another owner's ingest")
    }
    // The last step is a unit of its own, of one statement; a read of a view without a generation has none.
    assertEquals(sent(fixture) { storage.session("a", id); () }.map(_.named).takeRight(2), Vector("ch_epochs query", "ch_epochs query"))
    assert(!sent(fixture) { storage.messages("a", id, 0, 100, Some(view(1))); () }.exists(_.named == "ch_epochs query"))
  }}

  test("a read beside a writer answers from one state: a page read across an ingest of the same source, by the same store or by another, is of one revision, never a mix, and the next read is of the new head, whole; while an ingest larger than a unit is in flight every read is of the head that is there, and finds nothing of what is being written") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, small, seam)
    val other = beside(fixture, small)
    val of = identity()
    val first = revision(of, 0, numbered(2)); val id = storage.ingest("a", first).sessionId
    // An appended revision, by this storage's own store, while the read's unit is open, after it read the source.
    val second = revision(of, 1, numbered(4))
    val across = storage.messages("a", id, 0, 100, None, meanwhile { storage.ingest("a", second); () })
    assertEquals(across, MessagesResult(first.messages, 2, 0, view(1)))
    assertEquals(storage.messages("a", id, 0, 100, None), MessagesResult(second.messages, 4, 0, view(2)))
    // A revision that replaces the content, by another store: a second process.
    val third = revision(of, 2, numbered(3, 3))
    val replaced = storage.messages("a", id, 0, 100, None, meanwhile { other.ingest("a", third); () })
    assertEquals(replaced, MessagesResult(second.messages, 4, 0, view(2)))
    val described = storage.readSession("a", id, None, meanwhile { other.ingest("a", again(third, 3).copy(metadata = third.metadata.copy(title = "fourth"))); () })
    assertEquals((described.session.view, described.session.revision, described.session.metadata.title), (view(3), 3, third.metadata.title), "the description is of the head that the source named")
    assertEquals(storage.messages("a", id, 0, 100, None), MessagesResult(third.messages, 3, 0, view(4)))
    assertEquals(storage.readSession("a", id, None).session.metadata.title, "fourth")
    // An ingest of several units, which extends the head's epoch: between any two of its units the reads are of the head.
    val head = storage.messages("a", id, 0, 100, None)
    val fifth = revision(of, 4, numbered(3, 3) ++ numbered(40, 100))
    var observed = 0
    seam.outside { case (Ingest.ContentUnit | Ingest.NamingUnit, _) =>
      observed += 1
      assertEquals((storage.session("a", id).view, storage.messages("a", id, 0, 100, None), storage.messages("a", id, 0, 100, Some(view(4)))), (view(4), head, head))
      assertEquals(refused(storage.locateMessage("a", id, view(4), "m100")), ("not-found", "message not found"))
      assertEquals(storage.statuses("a", 0, 100).jobs.map(_.revision).max, 4)
    }
    assertEquals(storage.ingest("a", fifth).revision, 5)
    assert(observed > 5 && keys(fixture, Heads.collection).contains(Heads.key(ContentEpoch(id, 3), 3)), "the ingest wrote into the epoch of the head that the reads were of")
    assertEquals((storage.messages("a", id, 0, 100, None).messages, storage.messages("a", id, 0, 100, Some(view(4))), storage.locateMessage("a", id, view(5), "m100")),
      (fifth.messages, head, MessageLocation(view(5), 3, 43)))
  }}

  test("a claim reads its revision's messages by position in units of their own: the numbers of a batch before any value, runs within the bound of a fetch, a large message alone inside the large-decode admission, a message beyond the budget refused before a value of its batch is fetched; where the revision's content is gone the read is a stale claim") { MongoFixture { fixture =>
    val storage = started(fixture)
    val of = identity()
    val count = 3 * StoredMessages.sizeBatch + 1
    val all = (0 until count).map(index => s"m$index" -> s"synthetic message $index").toList
    val original = revision(of, 0, all)
    val id = storage.ingest("a", original).sessionId
    val stored = revisionOf(storage, id, 1)
    val claimed = Content.claimed(storage, stored.extent)
    assertEquals(claimed.count, count)
    var admitted = 0
    val large = new LargeDecodes { def apply[A](decode: => A): A = { admitted += 1; decode } }
    val reader = claimed.reader(MessageFetch(Long.MaxValue, large))
    def every(source: ProblemPassages.SourceMessages): List[Vector[Message]] = Iterator.unfold(0)(from => Option.when(from < source.count) { val read = source.read(from); (read, from + read.size) }).toList
    val first = sent(fixture) { assertEquals(reader.read(0).map(_.id), (0 until StoredMessages.sizeBatch).map(index => s"m$index").toVector); () }
    assertEquals(first.map(_.named), Vector("ch_sources query", "ch_messages query", "ch_messages query", "ch_message_pieces query"), "the numbers of a batch, then its values, in one unit")
    assert(first(1).bytes < first(2).bytes, "the numbers are a projection of the heads")
    val reads = every(claimed.reader(MessageFetch(Long.MaxValue, large)))
    assertEquals((reads.map(_.size), reads.flatten, admitted), (List(64, 64, 64, 1), original.messages, 0))
    assertEquals(sent(fixture) { reader.read(10); () }.map(_.named), Vector("ch_sources query", "ch_messages query", "ch_message_pieces query"), "a position whose numbers are known is read without them")
    // A message's size is its stored cost less the row around it; one whose decode exceeds the budget is refused first.
    val sizes = original.messages.map(message => ReadBudget.bytes(Wire.encode(Message.codecJson, message)))
    val budget = sizes.take(StoredMessages.sizeBatch).max * IndexingBudget.messageDecodeFactor
    assertEquals(claimed.reader(MessageFetch(budget, large)).read(0).size, StoredMessages.sizeBatch)
    val refusal = sent(fixture)(assertEquals(intercept[DomainError](claimed.reader(MessageFetch(budget - 1, large)).read(0)).code, IndexingBudget.exceededCode))
    assertEquals(refusal.map(_.named), Vector("ch_sources query", "ch_messages query"), "no value of the refused batch is fetched")
    assertEquals(intercept[DomainError](reader.read(count)).code, "internal")
    // A large message between small ones: the run before it ends at it, and it is read alone, admitted.
    val body = "z" * (SnapshotAdmission.largeBodyBytes + 1)
    val wide = storage.ingest("a", request(List("before", body, "after"))).sessionId
    val wideReads = every(Content.claimed(storage, revisionOf(storage, wide, 1).extent).reader(MessageFetch(Long.MaxValue, large)))
    assertEquals((wideReads.map(_.map(_.id)), wideReads(1).head.text.length, admitted), (List(Vector("m0"), Vector("m1"), Vector("m2")), body.length, 1))
    // Nothing of this storage removes a revision's content; where a removal took it, a claim reads fewer messages than it asks for.
    storage.writing(_.in("ch_messages").deleteAll(Heads.from(stored.extent.epoch, 100)))
    List(64, 128).foreach(from => assertEquals(code(claimed.reader(MessageFetch(Long.MaxValue, large)).read(from)), ("stale-claim", "indexing claim is no longer current")))
    assertEquals(claimed.reader(MessageFetch(Long.MaxValue, large)).read(0).size, StoredMessages.sizeBatch, "the messages that are there are read")
    storage.writing(_.in("ch_message_pieces").deleteAll(Pieces.from(stored.extent.epoch, 11)))
    assertEquals(code(reader.read(11)), ("stale-claim", "indexing claim is no longer current"), "also where the numbers were read before the removal")
  }}

  test("purge between sizing and large-decode admission refuses the large payload") { MongoFixture { fixture =>
    val storage = started(fixture)
    val body = "z" * (SnapshotAdmission.largeBodyBytes + 1)
    val id = storage.ingest("a", request(List(body))).sessionId
    val claim = storage.claim(storage.knownProfiles, ClaimScope.Owner("a"), 300).get
    val admission = new LargeDecodes {
      def apply[A](decode: => A): A = {
        assert(storage.mutations.mutate("a")(_.purge(id)))
        decode
      }
    }
    assertEquals(code(claim.messages.reader(MessageFetch(Long.MaxValue, admission)).read(0)), ("stale-claim", "indexing claim is no longer current"))
  }}

  test("a claim's reader keeps no numbers of a batch that it refused: a message whose decode is beyond the fetch's budget is refused by every read of that reader, each before a value is fetched") { MongoFixture { fixture =>
    val storage = started(fixture)
    val id = storage.ingest("a", request(List("a"))).sessionId
    val reader = Content.claimed(storage, revisionOf(storage, id, 1).extent).reader(MessageFetch(0, new LargeDecodes { def apply[A](decode: => A): A = decode }))
    (1 to 2).foreach { read =>
      val statements = sent(fixture)(assertEquals(intercept[DomainError](reader.read(0)).code, IndexingBudget.exceededCode, s"read $read"))
      assertEquals(statements.map(_.named), Vector("ch_sources query", "ch_messages query"), s"read $read: the numbers, and no value")
    }
  }}

  test("stored octets that are no UTF-8, which no writer of this storage stores, are the store's fault where a text is read, never a replacement character: a page of messages, a claim's read and the context of a message fail as a stored row that this storage does not write, and the message beside it reads as it did") { MongoFixture { fixture =>
    val storage = started(fixture)
    val id = storage.ingest("a", request(List("h\u00e9llo", "second"))).sessionId
    val extent = revisionOf(storage, id, 1).extent
    // The piece of the first text with the second byte of its two-byte letter replaced: a byte that begins a scalar of
    // two bytes, and no byte that continues it.
    val key = Pieces.key(extent.epoch, 0, 0)
    val piece = fixture.db.rows("ch_message_pieces").find(_.getString("_id").getValue == key).getOrElse(fail("the piece of the first text"))
    assertEquals(piece.getString("octets").getValue, "h\u00c3\u00a9llo")
    piece.put("octets", Doc.text("h\u00c3Xllo"))
    storage.writing(_.in("ch_message_pieces").put(piece))
    val fault = (Some(StorageFailureClass.Fault), Some("stored-row"))
    def claimed: ProblemPassages.SourceMessages = Content.claimed(storage, extent).reader(MessageFetch(1L << 30, new LargeDecodes { def apply[A](decode: => A): A = decode }))
    assertEquals(failure(storage.messages("a", id, 0, 10, None)), fault, "a page of messages")
    assertEquals(failure(storage.readMessageContext("a", id, view(1), Span("m0", 0, 6), 0, 0)), fault, "the context of a message")
    assertEquals(failure(claimed.read(0)), fault, "a claim's read")
    assertEquals(storage.messages("a", id, 1, 10, None).messages.map(_.text), List("second"))
    assertEquals(storage.readMessageContext("a", id, view(1), Span("m1", 0, 6), 0, 0).excerpts.map(_.text), List("second"))
  }}

  test("a read of a view with a generation bounds the read of the generation as its other statements: every statement of an admitted read of a session, and of Find and of the context of a message whatever their budget, travels with the admitted bound when the view is indexed") { MongoFixture { fixture =>
    val storage = started(fixture)
    val id = storage.ingest("a", request(List("first source text", "second source text", "third source text"))).sessionId
    val claimed = storage.claim(Set(config.profile), ClaimScope.AllOwners, 300).getOrElse(fail("no job to claim"))
    assert(storage.publish(claimed, Fragments.split(claimed.messages.decoded).map(chunk => IndexedChunk(chunk.copy(sessionId = claimed.sessionId), List(1.0, 0.0, 0.0)))))
    val indexed = storage.session("a", id).view
    assert(indexed.generationId.nonEmpty, indexed.toString)
    def admitted: ReadBudget = limited(1L << 30)
    def bounded(what: String)(read: => Any): Unit = {
      val statements = sent(fixture) { read; () }.filterNot(_.named.endsWith("getmore"))
      assert(statements.exists(_.named == "ch_generations query"), s"$what: $statements")
      assertEquals(statements.filter(_.bound != Some(5000L)).map(statement => statement.named -> statement.bound), Vector.empty, what)
    }
    bounded("readSession, the default view")(storage.readSession("a", id, None, admitted))
    bounded("readSession, the indexed view")(storage.readSession("a", id, Some(indexed), admitted))
    bounded("messages")(storage.messages("a", id, 0, 100, Some(indexed), admitted))
    bounded("pageChunks")(storage.pageChunks("a", id, 0, 100, Some(indexed), admitted))
    List[(String, () => ReadBudget)]("without a budget" -> (() => ReadBudget.unrestricted), "admitted" -> (() => admitted)).foreach { (budgeted, budget) =>
      bounded(s"Find, $budgeted")(storage.searchSessionMessages("a", id, indexed, "source", None, 100, budget()))
      bounded(s"the context of a message, $budgeted")(storage.readMessageContext("a", id, indexed, Span("m1", 0, 6), 4, 4, budget()))
    }
  }}

  test("every statement of a read under an admitted budget travels with the limits' bound of an admitted statement, 5 seconds in production, the reads of the reader's user and of the indexing epoch among them; the statements of a read without a budget have the store's bound; a read that the store ended for its time, one whose unit outlived its store's bound so that its next statement is not sent, fails as DeadlineExceeded") { MongoFixture { fixture =>
    val storage = started(fixture)
    val original = request(List.tabulate(60)(index => s"message $index " + ("lorem ipsum dolor sit amet " * 8)))
    val id = storage.ingest("a", original).sessionId
    assertEquals(ContentLimits.production.admittedStatement, 5.seconds)
    def bounds(read: => Any): Vector[(String, Option[Long])] = sent(fixture) { read; () }.filterNot(_.named.endsWith("getmore")).map(statement => statement.named -> statement.bound)
    def admitted: ReadBudget = limited(1L << 40)
    val (own, stores) = (Some(5000L), Some(20000L))
    def all(names: String*): Vector[(String, Option[Long])] = names.toVector.map(_ -> own)
    assertEquals(bounds(storage.messages("a", id, 0, 2, None, admitted)), all("ch_sources query", "ch_users query", "ponygirls_indexing_preferences query", "ch_revisions query", "ch_messages query", "ch_messages query", "ch_message_pieces query",
      "ch_epochs query", "ch_epochs query"))
    assertEquals(bounds(storage.messages("a", id, 60, 2, Some(view(1)), admitted)), all("ch_sources query", "ch_users query", "ponygirls_indexing_preferences query", "ch_revisions query"), "a page past the last, of a view without a generation")
    assertEquals(bounds(storage.readSession("a", id, None, admitted)), all("ch_sources query", "ch_users query", "ponygirls_indexing_preferences query", "ch_revisions query", "ch_revisions query", "ch_epochs query", "ch_epochs query"))
    assertEquals(bounds(storage.pageChunks("a", id, 0, 100, None, admitted)), all("ch_sources query", "ch_users query", "ponygirls_indexing_preferences query", "ch_revisions query", "ch_epochs query", "ch_epochs query"))
    assertEquals(bounds(storage.statuses("a", 0, 100, admitted)), all("ch_users query", "ch_members query", "ponygirls_indexing_preferences query", "ch_purged_sources query", "ch_jobs aggregate", "ch_jobs query", "ch_jobs query", "ch_epochs query", "ch_epochs query"))
    assertEquals(bounds(storage.statuses("unknown-user", 0, 100, admitted)), all("ch_users query", "ch_epochs query", "ch_epochs query"))
    // Find and the context of a message bound every statement so whatever their budget.
    List[ReadBudget](ReadBudget.unrestricted, admitted).foreach { budget =>
      assertEquals(bounds(storage.searchSessionMessages("a", id, view(1), "message 7", None, 100, budget)), all("ch_sources query", "ch_users query", "ponygirls_indexing_preferences query", "ch_revisions query", "ch_message_pieces query", "ch_messages query"))
      assertEquals(bounds(storage.readMessageContext("a", id, view(1), Span("m7", 100, 107), 4, 4, budget)), all("ch_sources query", "ch_users query", "ponygirls_indexing_preferences query", "ch_revisions query", "ch_messages query",
        "ch_message_pieces query", "ch_message_pieces query", "ch_message_pieces query", "ch_messages query"))
    }
    // Without a budget every statement has the store's bound; so has a read that takes none.
    List[(String, () => Any)]("messages" -> (() => storage.messages("a", id, 0, 2, None)), "readSession" -> (() => storage.readSession("a", id, None)),
      "statuses" -> (() => storage.statuses("a", 0, 100)), "locateMessage" -> (() => storage.locateMessage("a", id, view(1), "m1")), "session" -> (() => storage.session("a", id))).foreach { (name, read) =>
      assertEquals(bounds(read()).map(_._2).distinct, Vector(stores), name)
    }
    // The reads of sources, of revisions and of messages that another concern's read under a budget calls travel with
    // the bound that it gives them, each of their statements.
    val within = Some(1234.millis)
    val extent = revisionOf(storage, id, 1).extent
    val called = sent(fixture) {
      storage.reading { unit =>
        Sources.get(unit, id, within); Sources.all(unit, List(id), within); Sources.owned(unit, "a", within); Sources.readable(unit, "a", id, within)
        Content.extent(unit, id, 1, within); Content.extents(unit, id, List(1), within); Content.revision(unit, id, 1, within); Content.revisions(unit, List(id -> 1), within)
        Content.descriptions(unit, List(id -> 1), within); Content.description(unit, id, 1, within); Content.described(unit, id, 1, within)
        Content.values(unit, extent, Content.sizes(unit, extent, 0, 1, within), within); Content.locate(unit, extent, "m0", within)
      }
      ()
    }.filterNot(_.named.endsWith("getmore"))
    assertEquals((called.size, called.map(_.bound).distinct), (16, Vector(Some(1234L))), called.mkString("; "))
    // The bound is the limits': a storage of another bound of an admitted statement sends that one with every
    // statement of an admitted read, and the store's with those of a read without a budget; both answer the page.
    val other = beside(fixture, Limits.production.copy(content = ContentLimits.production.copy(admittedStatement = 1234.millis)))
    val page = storage.messages("a", id, 0, 100, Some(view(1)))
    assertEquals(page.messages.map(_.text), original.messages.map(_.text))
    assertEquals(bounds(assert(other.messages("a", id, 0, 100, Some(view(1)), admitted) == page)).map(_._2).distinct, Vector(Some(1234L)))
    assertEquals(bounds(assert(other.messages("a", id, 0, 100, Some(view(1))) == page)).map(_._2).distinct, Vector(stores))
    // A read that the store ended for its time fails as DeadlineExceeded. No case here waits for the server to end a
    // statement at its bound: whether it does within a case's time depends on the speed of the server and of this
    // host, and that it does is the runtime's to show. The read's unit is held beyond its store's bound of a unit
    // instead (half a second against 300 ms), so that the statement that follows the first charge is not sent: the
    // store's failure of the same class, by construction.
    val brief = fixture.storage(fixture.db.store(ServerSuite.Limits.copy(unit = 300.millis)), config, Limits.production, UnitSeam.none)
    assertEquals(failure(brief.messages("a", id, 0, 100, Some(view(1)), meanwhile(Thread.sleep(500)))), (Some(StorageFailureClass.DeadlineExceeded), Some("unit-too-long")))
  }}
}
