package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.clickhouse.{RecordingWire, SnapshotQuery, SnapshotTable, StatementLimits}
import scala.collection.mutable
import scala.concurrent.duration.*

/** The reads of a session on the ClickHouse storage (slice A1 of the design; `Reads`, `Content`, `StagedMessages`): who
  * reads a source, the views, what each read charges and that it charges before it fetches, pages across the segments
  * of an epoch, the status page, the port's last step, a read beside a writer, the messages a claim reads, and what
  * the reads cost. What every store has of these reads is SessionReadsContract's, whose ClickHouse leg runs the cases
  * this storage has the parts for: most of them arrange a publication or a share, which later slices build, so the
  * cases here state the same sentences for the views this storage has, a revision without a generation. */
final class ClickHouseSessionReadsTest extends munit.FunSuite with SessionReadsFixtures with ClickHouseContentFixtures {
  override val munitTimeout: Duration = 2.minutes
  protected def adapter: StoreAdapter = ClickHouseAdapter
  private def view(revision: Int): ContentView = ContentView(revision, None)
  private def charge(head: Int): Long = viewCharge(head, None)
  /** A budget that admits everything and tells, at each charge, how many statements the engine had sent. */
  private final class Marked(wire: RecordingWire) {
    private val from = wire.requests.size
    private val marks = mutable.ListBuffer.empty[Int]
    val budget: ReadBudget = ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = { marks += wire.requests.size; () } })
    /** The statements sent before the first charge, between the charges, and after the last. */
    def statements: List[List[String]] = {
      val all = wire.requests.map(ClickHouseFixture.named)
      (from :: marks.toList).zip(marks.toList :+ all.size).map((start, end) => all.slice(start, end))
    }
  }
  /** A budget whose first charge runs `work`, inside the read's unit. */
  private def meanwhile(work: => Unit): ReadBudget = {
    var fired = false
    ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = if (!fired) { fired = true; work } })
  }

  test("a source is read by its owner while the owner is an enabled user and the source is not purged; any other id and reader is answered as an id that names no session, by every read, and nothing is charged for it") { ClickHouseFixture { fixture =>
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
        assertEquals(refused(read("x" * (Keys.MaxText + 1), id, budget())), noSession, s"$name $budgeted: a reader no key can hold")
      }
      val charged = new Charged
      assertEquals(refused(read("b", id, charged.budget)), noSession, name); assertEquals(charged.taken, Nil, s"$name charged an unreadable id")
    }
    assertEquals(refused(storage.readSession("a", id, None, limited(0)))._1, "read-budget", "a readable session is refused by the reader's own budget first")
    assertEquals(storage.statuses("b", 0, 100), StatusResult(Nil, 0)); assertEquals(storage.statuses("unknown-user", 0, 100), StatusResult(Nil, 0))
    assertEquals(storage.statuses("x" * (Keys.MaxText + 1), 0, 100), StatusResult(Nil, 0))
    storage.writing(Users.enable(_, "a", false))
    nobody("a disabled owner, who reads as a disabled reader")
    assertEquals(storage.statuses("a", 0, 100), StatusResult(Nil, 0))
    storage.writing(Users.enable(_, "a", true))
    reads.foreach((_, read) => read("a", id, ReadBudget.unrestricted)); assertEquals(storage.statuses("a", 0, 100).total, 1)
    // A purged source, as the owner's purge leaves its row (slice A5).
    storage.writing(_.put(SrcRow.row(source(storage, id).copy(tombstone = true))))
    nobody("a purged source")
  }}

  test("a read given a view answers of that view while the head moves on, and the default view is the head while nothing is published; a view the session does not have is refused, never answered of another, having charged the session's view and nothing else") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val first = request(List("one", "two", "three")); val id = storage.ingest("a", first).sessionId
    assertEquals(storage.session("a", id).view, view(1))
    // The second revision puts a message before the others: every position moves.
    val second = revised(first, 1)(r => r.copy(messages = Message("m9", None, "user", "zero", None, 2) :: r.messages, metadata = r.metadata.copy(title = "second title")))
    storage.ingest("a", second)
    val third = revised(second, 2)(r => r.copy(messages = r.messages.take(1), metadata = r.metadata.copy(title = "third title")))
    def texts(of: Option[ContentView]): List[String] = storage.messages("a", id, 0, 100, of).messages.map(_.text)
    assertEquals((storage.session("a", id).view, texts(None), texts(Some(view(1)))), (view(2), List("zero", "one", "two", "three"), List("one", "two", "three")))
    assertEquals(storage.locateMessage("a", id, view(1), "m1"), MessageLocation(view(1), 1, 3)); assertEquals(storage.locateMessage("a", id, view(2), "m1"), MessageLocation(view(2), 2, 4))
    assertEquals(refused(storage.locateMessage("a", id, view(1), "m9")), ("not-found", "message not found"))
    storage.ingest("a", third)
    assertEquals((storage.session("a", id).view, storage.session("a", id).revision, storage.session("a", id).indexedRevision, texts(None)), (view(3), 3, None, List("zero")))
    // Every view answers of its own revision: its messages, its description, where a message stands; it has no chunks.
    List(view(1) -> (first, 3), view(2) -> (second, 4), view(3) -> (third, 1)).foreach { case (of, (stored, count)) =>
      val page = storage.messages("a", id, 0, 100, Some(of))
      assertEquals((page.view, page.total, page.messages), (of, count, SnapshotProjection(stored).messages), of.toString)
      val read = storage.readSession("a", id, Some(of))
      assertEquals((read.session, read.chunks), (SessionInfo(of, id, "a", 3, None, stored.metadata, stored.source, stored.completion, stored.redacted), Nil), of.toString)
      assertEquals(storage.pageChunks("a", id, 0, 100, Some(of)), ChunksResult(Nil, 0, 0, of), of.toString)
      assertEquals(storage.locateMessage("a", id, of, stored.messages.last.id), MessageLocation(of, count - 1, count), of.toString)
    }
    assertEquals(storage.session("a", id), storage.readSession("a", id, None).session)
    assertEquals(storage.pageChunks("a", id, 100100, 100, None), ChunksResult(Nil, 0, 100100, view(3)))
    /** The reads that take a view, by name, under a budget. */
    def pinned(of: ContentView): List[(String, ReadBudget => Any)] = List(("readSession", storage.readSession("a", id, Some(of), _)), ("messages", storage.messages("a", id, 0, 100, Some(of), _)),
      ("pageChunks", storage.pageChunks("a", id, 0, 100, Some(of), _)), ("locateMessage", _ => storage.locateMessage("a", id, of, "m1")))
    def all(of: ContentView, expected: (String, String), why: String, charged: List[Long]): Unit = pinned(of).foreach { (name, read) =>
      assertEquals(refused(read(ReadBudget.unrestricted)), expected, s"$name: $why")
      val taken = new Charged
      assertEquals(refused(read(taken.budget)), expected, s"$name: $why"); assertEquals(taken.taken, if (name == "locateMessage") Nil else charged, s"$name: $why")
    }
    val invalid = ("invalid", "content revision must be positive")
    all(view(0), invalid, "revision 0", List(charge(3)))
    all(ContentView(-1, Some(UUID.randomUUID())), invalid, "a negative revision, whatever its generation", List(charge(3)))
    all(view(4), noView, "a revision past the head", List(charge(3)))
    all(ContentView(1, Some(UUID.randomUUID())), noView, "a generation, which is no published generation of a session on a store that has published none", List(charge(3)))
    all(ContentView(4, Some(UUID.randomUUID())), noView, "a generation of a revision the source does not have", List(charge(3)))
    // What a read refuses of its own arguments it refuses before it asks the store, whatever the id.
    val taken = new Charged
    List("a" -> id, "b" -> id, "a" -> UUID.randomUUID()).foreach { (reader, session) =>
      List((-1, 100), (0, 0), (0, 101)).foreach { (offset, limit) =>
        assertEquals(refused(storage.messages(reader, session, offset, limit, None, taken.budget)), ("invalid", "invalid content page bounds"))
        assertEquals(refused(storage.pageChunks(reader, session, offset, limit, None, taken.budget)), ("invalid", "invalid content page bounds"))
      }
      List("", "m" * 257).foreach(message => assertEquals(refused(storage.locateMessage(reader, session, view(1), message)), ("invalid", "invalid text length")))
      assertEquals(refused(storage.statuses(reader, 0, 0, taken.budget)), ("invalid", "invalid page bounds"))
    }
    assertEquals(taken.taken, Nil)
    assertEquals(refused(storage.locateMessage("a", id, view(1), "m" * 256)), ("not-found", "message not found"))
    assertEquals(refused(storage.locateMessage("a", id, view(1), "M1")), ("not-found", "message not found"), "an id is matched as it is written")
  }}

  test("a read over its budget returns nothing and one within it returns what an unrestricted read returns; each read charges what the port states, in its order, and by the costs stored at the ingest") { ClickHouseFixture { fixture =>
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
    // A view without a generation has no chunks to charge; the charge is made all the same.
    val chunks = new Charged
    assertEquals(storage.pageChunks("a", id, 0, 100, None, chunks.budget), ChunksResult(Nil, 0, 0, view(1))); assertEquals(chunks.taken, List(sessionView, 0L))
    // The numbers themselves: a message page's are those of every store for these messages (SessionReadsContract).
    val numbers = List[(String, ReadBudget => Any)](("readSession", storage.readSession("a", id, None, _)), ("messages", storage.messages("a", id, 0, 100, None, _)),
      ("statuses", storage.statuses("a", 0, 100, _))).map { (name, read) => val charged = new Charged; read(charged.budget); name -> charged.taken }
    assertEquals(numbers, List("readSession" -> List(46L, 507L), "messages" -> List(46L, 394L), "statuses" -> List(245L)))
  }}

  test("a read charges before it fetches: the statements before a charge select no row that the charge is for, and a refused charge is followed by no statement") { ClickHouseFixture { fixture =>
    val (storage, wire) = recorded(fixture)
    val id = storage.ingest("a", request(List("first source text", "second source text", "third source text"))).sessionId
    def marked(read: ReadBudget => Any): List[List[String]] = { val marked = new Marked(wire); read(marked.budget); marked.statements }
    /** The statements of a read whose budget refuses its last charge. */
    def refusedAt(read: ReadBudget => Any): List[String] = {
      val charged = new Charged; read(charged.budget)
      sent(wire)(assertEquals(refused(read(limited(charged.taken.sum - 1)))._1, "read-budget"))
    }
    val source = List("opening read", "several reads")
    val again = List("opening read")
    // Each statement of the storage's own is followed by the engine's, which holds the recorded floor against the unit's head.
    val floor = ClickHouseFixture.Floor
    assertEquals(marked(storage.messages("a", id, 0, 100, None, _)), List(source, List("statement: extent of a revision", floor, "statement: costs", floor), List("statement: values", floor) ++ again))
    assertEquals(refusedAt(storage.messages("a", id, 0, 100, None, _)), source ++ List("statement: extent of a revision", floor, "statement: costs", floor), "no value of a refused page is fetched")
    assertEquals(marked(storage.messages("a", id, 0, 100, Some(view(1)), _)), List(source, List("statement: extent of a revision", floor, "statement: costs", floor), List("statement: values", floor)))
    assertEquals(marked(storage.readSession("a", id, None, _)), List(source, List("statement: cost of a description", floor), List("key of ch.rev") ++ again))
    assertEquals(refusedAt(storage.readSession("a", id, None, _)), source ++ List("statement: cost of a description", floor), "no revision of a refused description is fetched")
    assertEquals(marked(storage.statuses("a", 0, 100, _)), List(source ++ List("statement: costs of jobs", floor), List("statement: jobs", floor) ++ again))
    assertEquals(refusedAt(storage.statuses("a", 0, 100, _)), source ++ List("statement: costs of jobs", floor), "no job of a refused page is fetched")
    // The first statements fetch no value: the costs' statement answers numbers alone.
    val costs = wire.requests.filter(request => ClickHouseFixture.named(request) == "statement: costs").map(ClickHouseFixture.text)
    assert(costs.nonEmpty && costs.forall(text => !text.contains("value") && text.contains("toUInt64(cost)")), costs.toString)
  }}

  test("a message page is its positions in order across the segments of its epoch, as many as asked for and no further than the revision, and holds the longest run whose rows fit the page's bound, at least one; values are fetched in statements within a bound of bytes, a larger one in windows") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val of = identity()
    val all = (0 until 120).map(index => s"m$index" -> s"text of message $index: ${"é" * (index % 7)}").toList
    val id = List(50, 100, 120).zipWithIndex.map((count, head) => storage.ingest("a", revision(of, head, all.take(count))).sessionId).head
    assertEquals(revisionOf(storage, id, 3).segments, 3)
    def page(offset: Int, limit: Int, of: Option[ContentView] = None): MessagesResult = storage.messages("a", id, offset, limit, of)
    def ids(from: Int, until: Int): List[String] = (from until until).map(index => s"m$index").toList
    assertEquals((page(0, 100).messages.map(_.id), page(0, 100).total, page(0, 100).offset, page(0, 100).view), (ids(0, 100), 120, 0, view(3)))
    assertEquals(page(0, 100).messages.map(_.text), all.take(100).map(_._2))
    assertEquals(page(95, 100).messages.map(_.id), ids(95, 120)); assertEquals(page(8, 5).messages.map(_.id), ids(8, 13)); assertEquals(page(49, 2).messages.map(_.id), ids(49, 51))
    assertEquals(page(119, 100).messages.map(_.id), ids(119, 120)); assertEquals(page(120, 100), MessagesResult(Nil, 120, 120, view(3))); assertEquals(page(Int.MaxValue, 100), MessagesResult(Nil, 120, Int.MaxValue, view(3)))
    assertEquals(Iterator.iterate(page(0, 7))(last => page(last.offset + last.messages.size, 7)).takeWhile(_.messages.nonEmpty).flatMap(_.messages.map(_.id)).toList, ids(0, 120))
    assertEquals(page(40, 100, Some(view(1))).messages.map(_.id), ids(40, 50)); assertEquals(page(40, 100, Some(view(2))).messages.map(_.id), ids(40, 100))
    // The bound of a page is the rows' cost by the read budget's measure.
    val rows = storage.messages("a", id, 0, 100, None).messages.map(messageRow)
    def within(offset: Int, bytes: Long): List[String] = storage.messages("a", id, offset, 100, Some(view(3)), ReadBudget.unrestricted, bytes).messages.map(_.id)
    assertEquals(within(0, rows.take(3).sum), ids(0, 3)); assertEquals(within(0, rows.take(3).sum - 1), ids(0, 2)); assertEquals(within(10, rows.slice(10, 12).sum), ids(10, 12))
    assertEquals(within(0, 1), ids(0, 1)); assertEquals(within(0, 0), ids(0, 1)); assertEquals(within(20, rows.slice(20, 100).sum), ids(20, 100))
    // The values of a page, fetched under a small bound: several statements, and a value above the bound in windows
    // whose ends fall inside its characters.
    val head = revisionOf(storage, id, 3); val held = Content.Held("a", head)
    val stored = SnapshotProjection(revision(of, 2, all)).messages
    List(40L, 100L, 150L, 1000L, Content.FetchBytes).foreach { most =>
      val values = storage.reading(view => Content.values(view, held, Content.sizes(view, held, 40, 70), most))
      assertEquals(values.map(Content.message).toList, stored.slice(40, 70), s"a bound of $most bytes")
    }
    val sized = storage.reading(view => Content.sizes(view, held, 40, 70)).map(_.size)
    assert(sized.min > 100 && sized.max < 150, s"each value is one of several windows of 40 bytes, of two of 100, and a statement of its own under 150: $sized")
    assertEquals(storage.reading(view => Content.sizes(view, held, 3, 6)).map(sized => (sized.position, sized.cost, sized.size)),
      stored.slice(3, 6).zipWithIndex.map((message, index) => (index + 3, messageRow(message), Wire.encode(Message.codecJson, message).noSpaces.getBytes(UTF_8).length.toLong)).toVector)
  }}

  test("a status page is the jobs of the reader's sources, in the order of their ids, every revision's and not only the head's; its count and its page are of one state, and its bounds are a page's") { ClickHouseFixture { fixture =>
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
  }}

  test("a read that can return indexed content is unavailable when the indexing epoch moved between the state it read and its return, and is answered when made again; a read of a view without a generation is answered across the change, and any read across a unit that leaves the indexing epoch") { ClickHouseFixture { fixture =>
    val (storage, wire) = recorded(fixture)
    val id = storage.ingest("a", request(List("first source text", "second source text"))).sessionId
    var changes = 0
    /** What the switch of an owner's indexing does to the counter (slice A5 builds the switch): the next value, in a unit. */
    def switched(): Unit = { changes += 1; storage.writing(view => view.put(EpochRow.row(ChronicleKinds.IndexingKey, Epochs.indexing(view) + 1))) }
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
    // A unit that leaves the indexing epoch moves the head: the last step reads the counter again and finds it as it was.
    indexed.foreach { (name, read) =>
      assertEquals(read(meanwhile { storage.ingest("b", Fixtures.snapshot()); () }), read(ReadBudget.unrestricted), s"$name: across another owner's ingest")
    }
    assertEquals(sent(wire) { storage.session("a", id); () }, List("opening read", "several reads", "key of ch.rev", "opening read"), "where the head stood still the last step is a unit's opening read")
    val across = sent(wire) { storage.messages("a", id, 0, 100, None, meanwhile(storage.writing(_.put(SrcRow.row(source(storage, id)))))); () }
    assertEquals(across.takeRight(2), List("opening read", "key of ch.epoch"), "where the head moved the last step reads the counter")
  }}

  test("a reading unit beside a writing one answers from its snapshot: a page read across an ingest of the same source, by the same engine or by another, is of one revision, never a mix; the next read is of the new head, whole") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val other = started(fixture)
    val of = identity()
    val messages = (0 until 6).map(index => s"m$index" -> s"text $index").toList
    val first = revision(of, 0, messages.take(2)); val id = storage.ingest("a", first).sessionId
    // An appended revision, by this storage's own engine, inside the read's unit, after it read the source.
    val second = revision(of, 1, messages.take(4))
    val across = storage.messages("a", id, 0, 100, None, meanwhile { storage.ingest("a", second); () })
    assertEquals(across, MessagesResult(first.messages, 2, 0, view(1)))
    assertEquals(storage.messages("a", id, 0, 100, None), MessagesResult(second.messages, 4, 0, view(2)))
    // A revision that replaces the content, by another engine: a second process.
    val third = revision(of, 2, messages.drop(3))
    val replaced = storage.messages("a", id, 0, 100, None, meanwhile { other.ingest("a", third); () })
    assertEquals(replaced, MessagesResult(second.messages, 4, 0, view(2)))
    val described = storage.readSession("a", id, None, meanwhile { other.ingest("a", again(third, 3).copy(metadata = third.metadata.copy(title = "fourth"))); () })
    assertEquals((described.session.view, described.session.revision, described.session.metadata.title), (view(3), 3, third.metadata.title), "the description is of the head that the source named")
    assertEquals(storage.messages("a", id, 0, 100, None), MessagesResult(third.messages, 3, 0, view(4)))
    assertEquals(storage.readSession("a", id, None).session.metadata.title, "fourth")
    val status = storage.statuses("a", 0, 100, meanwhile { other.ingest("a", Fixtures.snapshot()); () })
    assertEquals((status.jobs.size, status.total), (4, 4), "the count and the page are of the state before the other source arrived")
    assertEquals(storage.statuses("a", 0, 100).total, 5)
  }}

  test("a claim reads its revision's messages by position in units of their own: the sizes of a batch before any value, runs within the bound of a fetch, a large message alone inside the large-decode admission, a message beyond the budget refused before a value of its batch is fetched; once the revision's segments are gone the read is a stale claim") { ClickHouseFixture { fixture =>
    val (storage, wire) = recorded(fixture)
    val of = identity()
    val count = 3 * StoredMessages.sizeBatch + 1
    val all = (0 until count).map(index => s"m$index" -> s"synthetic message $index").toList
    val id = storage.ingest("a", revision(of, 0, all)).sessionId
    val stored = revisionOf(storage, id, 1)
    val claimed = storage.claimedMessages("a", stored)
    assertEquals(claimed.count, count)
    var admitted = 0
    val large = new LargeDecodes { def apply[A](decode: => A): A = { admitted += 1; decode } }
    val reader = claimed.reader(MessageFetch(Long.MaxValue, large))
    def every(source: ProblemPassages.SourceMessages): List[Vector[Message]] = Iterator.unfold(0)(from => Option.when(from < source.count) { val read = source.read(from); (read, from + read.size) }).toList
    val first = sent(wire) { assertEquals(reader.read(0).map(_.id), (0 until StoredMessages.sizeBatch).map(index => s"m$index").toVector); () }
    assertEquals(first, List("opening read", "key of ch.src", "statement: costs", ClickHouseFixture.Floor, "statement: values", ClickHouseFixture.Floor), "the sizes of a batch, then its values, in one unit")
    val reads = every(claimed.reader(MessageFetch(Long.MaxValue, large)))
    assertEquals((reads.map(_.size), reads.flatten, admitted), (List(64, 64, 64, 1), store(storage).headSnapshot("a", id).messages, 0))
    assertEquals(sent(wire) { reader.read(10); () }, List("opening read", "key of ch.src", "statement: values", ClickHouseFixture.Floor), "a position whose size is known is read without its sizes")
    // A message's size is its stored cost less the row around it; one whose decode exceeds the budget is refused first.
    val sizes = store(storage).headSnapshot("a", id).messages.map(message => ReadBudget.bytes(Wire.encode(Message.codecJson, message)))
    val budget = sizes.take(StoredMessages.sizeBatch).max * IndexingBudget.messageDecodeFactor
    assertEquals(claimed.reader(MessageFetch(budget, large)).read(0).size, StoredMessages.sizeBatch)
    val refusal = sent(wire)(assertEquals(intercept[DomainError](claimed.reader(MessageFetch(budget - 1, large)).read(0)).code, IndexingBudget.exceededCode))
    assertEquals(refusal, List("opening read", "key of ch.src", "statement: costs", ClickHouseFixture.Floor), "no value of the refused batch is fetched")
    assertEquals(intercept[DomainError](reader.read(count)).code, "internal")
    // A large message between small ones: the run before it ends at it, and it is read alone, admitted.
    val body = "z" * (SnapshotAdmission.largeBodyBytes + 1)
    val wideId = storage.ingest("a", request(List("before", body, "after"))).sessionId
    val wideReads = every(storage.claimedMessages("a", revisionOf(storage, wideId, 1)).reader(MessageFetch(Long.MaxValue, large)))
    assertEquals((wideReads.map(_.map(_.id)), wideReads(1).head.text.length, admitted), (List(Vector("m0"), Vector("m1"), Vector("m2")), body.length, 1))
    // Missing segments in a snapshot also make the fetch stale, even if it already knows their sizes.
    storage.writing(view => view.range(SegRow.kind.page(id, stored.epoch)(None, 100)).foreach(row => view.delete(row.kind, row.key)))
    List(0, 70).foreach(from => assertEquals(code(claimed.reader(MessageFetch(Long.MaxValue, large)).read(from)), ("stale-claim", "indexing claim is no longer current")))
    assertEquals(code(reader.read(11)), ("stale-claim", "indexing claim is no longer current"), "also where the sizes were read before the purge")
  }}

  test("what the reads cost: a description two statements of reads and the last step, a page of messages the extent's statement, the costs' and the values' after the source's, a pinned view the same statements as the default one") { ClickHouseFixture { fixture =>
    val (storage, wire) = recorded(fixture)
    val of = identity()
    // 300 messages of about 1.1 KiB each: a page of 100 is about 112 KiB of stored messages.
    val all = (0 until 300).map(index => s"m$index" -> (s"message $index " + "lorem ipsum dolor " * 60)).toList
    val id = storage.ingest("a", revision(of, 0, all)).sessionId
    val (source, last) = (List("opening read", "several reads"), List("opening read"))
    // Each statement of the storage's own is followed by the engine's, which holds the recorded floor against the unit's head.
    val floor = ClickHouseFixture.Floor
    val extent = List("statement: extent of a revision", floor)
    val page = extent ++ List("statement: costs", floor, "statement: values", floor)
    val costs = List[(String, () => Any, List[String])](
      ("session", () => storage.session("a", id), source ++ List("key of ch.rev") ++ last),
      ("readSession, the default view", () => storage.readSession("a", id, None), source ++ List("key of ch.rev") ++ last),
      ("readSession, a pinned view", () => storage.readSession("a", id, Some(view(1))), source ++ List("key of ch.rev") ++ last),
      ("readSession, the default view, admitted", () => storage.readSession("a", id, None, limited(1000000)), source ++ List("statement: cost of a description", floor, "key of ch.rev") ++ last),
      ("messages, a page of 100 of the default view", () => storage.messages("a", id, 100, 100, None), source ++ page ++ last),
      ("messages, a page of 100 of a pinned view", () => storage.messages("a", id, 200, 100, Some(view(1))), source ++ page),
      ("messages, a page of 100 of a pinned view, admitted", () => storage.messages("a", id, 0, 100, Some(view(1)), limited(1000000)), source ++ page),
      ("messages, past the last", () => storage.messages("a", id, 300, 100, Some(view(1))), source ++ extent),
      ("pageChunks, a view without a generation", () => storage.pageChunks("a", id, 0, 100, Some(view(1))), source ++ extent),
      ("locateMessage", () => storage.locateMessage("a", id, view(1), "m299"), source ++ extent ++ List("statement: locate", floor)),
      ("statuses", () => storage.statuses("a", 0, 100), source ++ List("statement: jobs", floor) ++ last),
      ("statuses, admitted", () => storage.statuses("a", 0, 100, limited(1000000)), source ++ List("statement: costs of jobs", floor, "statement: jobs", floor) ++ last))
    costs.foreach { (what, read, expected) =>
      val at = load
      val (statements, milliseconds) = timed(sent(wire) { read(); () })
      println(s"chronicle-clickhouse cost: $what: ${statements.size}: ${statements.mkString(", ")}")
      println(s"chronicle-clickhouse time: $what: $milliseconds ms (one run; load $at)")
      assertEquals(statements, expected, what)
    }
    val bytes = storage.messages("a", id, 100, 100, None).messages.map(message => Wire.encode(Message.codecJson, message).noSpaces.getBytes(UTF_8).length).sum
    assert(bytes > 100 * 1024 && bytes < 128 * 1024, s"a page of $bytes bytes")
  }}

  test("a page of a session answers nothing of its revision's envelope: a revision with megabytes of text is paged, located and asked for its chunks in answers of a few hundred bytes together, whoever asks and under any budget; the envelope travels for a description alone, by its row's key, once the reader may read the source and the description is charged") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.answered()
    val storage = started(fixture, engine)
    // The 3 MiB are now in a fourth message, outside the short page, and the envelope has a legal 8 KiB title.
    val textBytes = 3 * 1024 * 1024
    val titleBytes = 8192
    val pageSize = 3
    val original = request(List("one", "two", "three", "x" * textBytes))
    val id = storage.ingest("a", original.copy(metadata = original.metadata.copy(title = "t" * titleBytes))).sessionId
    val pinned = Some(view(1))
    /** How `read` ended, and what the server answered for it: each statement with the bytes of its answer. */
    def answered(read: => Any): (String, List[(String, Long)]) = {
      val before = wire.answers.size
      val outcome = try { read; "answered" } catch { case refused: DomainError => refused.code }
      outcome -> wire.answers.drop(before)
    }
    def shown(what: String, outcome: String, statements: List[(String, Long)]): Unit =
      println(s"chronicle-clickhouse answered: $what: $outcome; ${statements.map(_._2).sum} bytes in ${statements.size} statements: ${statements.map((name, bytes) => s"$name $bytes").mkString(", ")}")
    // What a page and a description charge: the session's view, then the page or the description.
    val (page, description) = (new Charged, new Charged)
    storage.messages("a", id, 0, pageSize, None, page.budget); storage.readSession("a", id, None, description.budget)
    assertEquals((page.taken.size, description.taken.size), (2, 2))
    def short(charged: Charged): ReadBudget = limited(charged.taken.sum - 1)
    val (budget, noSession) = ("read-budget", "not-found")
    val small = List[(String, String, () => Any)](
      ("messages, the default view, a budget that refuses the page", budget, () => storage.messages("a", id, 0, pageSize, None, short(page))),
      ("messages, a pinned view, a budget that refuses the page", budget, () => storage.messages("a", id, 0, pageSize, pinned, short(page))),
      ("messages, the default view, a budget of 0", budget, () => storage.messages("a", id, 0, pageSize, None, limited(0))),
      ("messages, a pinned view, a budget of 0", budget, () => storage.messages("a", id, 0, pageSize, pinned, limited(0))),
      ("messages, the default view, a reader who may not read the source", noSession, () => storage.messages("b", id, 0, 100, None)),
      ("messages, a pinned view, a reader who may not read the source", noSession, () => storage.messages("b", id, 0, 100, pinned)),
      ("pageChunks, a pinned view, a budget of 0", budget, () => storage.pageChunks("a", id, 0, 100, pinned, limited(0))),
      ("pageChunks, a pinned view, a reader who may not read the source", noSession, () => storage.pageChunks("b", id, 0, 100, pinned)),
      ("locateMessage, a reader who may not read the source", noSession, () => storage.locateMessage("b", id, view(1), "m1")),
      ("readSession, a pinned view, a reader who may not read the source", noSession, () => storage.readSession("b", id, pinned)),
      ("readSession, a pinned view, a budget that refuses the description", budget, () => storage.readSession("a", id, pinned, short(description))),
      ("readSession, a pinned view, a budget of 0", budget, () => storage.readSession("a", id, pinned, limited(0))),
      ("messages, the default view, the owner's page", "answered", () => storage.messages("a", id, 0, pageSize, None)),
      ("messages, a pinned view, the owner's page within its budget", "answered", () => storage.messages("a", id, 0, pageSize, pinned, limited(page.taken.sum))),
      ("pageChunks, the default view, the owner's page", "answered", () => storage.pageChunks("a", id, 0, 100, None)),
      ("locateMessage, the owner's", "answered", () => storage.locateMessage("a", id, view(1), "m1")))
    val read = small.map { (what, expected, read) =>
      val (outcome, statements) = answered(read())
      shown(what, outcome, statements)
      assertEquals(outcome, expected, what)
      what -> statements.map(_._2).sum
    }
    assertEquals(read.filter(_._2 >= 4096), Nil, "each of these reads is answered in less than 4 KiB")
    // The last message's megabytes are also excluded from replies when its own page's charge is refused.
    val lastPage = new Charged
    val lastMessage = storage.messages("a", id, pageSize, 1, pinned, lastPage.budget).messages.head
    assertEquals(lastMessage.text.length, textBytes)
    val (outcome, statements) = answered(storage.messages("a", id, pageSize, 1, pinned, short(lastPage)))
    assertEquals(outcome, budget)
    assert(statements.map(_._2).sum < 4096, statements.toString)
    // The envelope travels for a description: one statement, the row by its key, after the statement that says whether
    // the reader may read the source and, in an admitted read, after the description's cost.
    val before = List("opening read", "several reads")
    List[(String, () => Any, List[String])](
      ("session", () => storage.session("a", id), before), ("readSession, the default view", () => storage.readSession("a", id, None), before),
      ("readSession, a pinned view", () => storage.readSession("a", id, pinned), before),
      ("readSession, a pinned view, within its budget", () => storage.readSession("a", id, pinned, limited(description.taken.sum)), before ++ List("statement: cost of a description", ClickHouseFixture.Floor))).foreach { (what, read, first) =>
      val (outcome, statements) = answered(read())
      shown(what, outcome, statements)
      assertEquals(outcome, "answered", what)
      assertEquals(statements.map(_._1).take(first.size + 1), first ++ List("key of ch.rev"), what)
      assertEquals(statements.filter(_._2 >= 4096).map(_._1), List("key of ch.rev"), what)
      assert(statements(first.size)._2 > titleBytes, s"$what: the row was answered in ${statements(first.size)._2} bytes")
    }
  }}

  test("a statement of the storage's own in an admitted read is ended after 5 seconds, and the read then fails as DeadlineExceeded; the statements of a read without a budget, and the engine's own statements of any read, have the engine's bound") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val storage = started(fixture, engine)
    val id = storage.ingest("a", request(List("one", "two", "three"))).sessionId
    /** The statements `read` sent, each with the time bound it travelled with, in seconds. */
    def bounds(read: => Any): List[(String, BigDecimal)] = {
      val before = wire.requests.size; read
      wire.requests.drop(before).map(request => ClickHouseFixture.named(request) -> BigDecimal(request.query.toMap.apply("max_execution_time")))
    }
    assertEquals(fixture.limits.admittedStatement, 5.seconds)
    val (engines, own) = (BigDecimal(20), BigDecimal(5))
    // The engine's statement after each statement of the storage's own, under the engine's bound as every statement of the engine.
    val floor = ClickHouseFixture.Floor -> engines
    def admitted: ReadBudget = limited(1000000)
    assertEquals(bounds(storage.messages("a", id, 0, 100, None, admitted)), List("opening read" -> engines, "several reads" -> engines, "statement: extent of a revision" -> own,
      floor, "statement: costs" -> own, floor, "statement: values" -> own, floor, "opening read" -> engines))
    assertEquals(bounds(storage.readSession("a", id, None, admitted)), List("opening read" -> engines, "several reads" -> engines, "statement: cost of a description" -> own,
      floor, "key of ch.rev" -> engines, "opening read" -> engines))
    assertEquals(bounds(storage.statuses("a", 0, 100, admitted)), List("opening read" -> engines, "several reads" -> engines, "statement: costs of jobs" -> own, floor, "statement: jobs" -> own,
      floor, "opening read" -> engines))
    // Without a budget every statement has the engine's bound; so has a read that takes none.
    List[(String, () => Any)]("messages" -> (() => storage.messages("a", id, 0, 100, None)), "readSession" -> (() => storage.readSession("a", id, None)),
      "statuses" -> (() => storage.statuses("a", 0, 100)), "locateMessage" -> (() => storage.locateMessage("a", id, view(1), "m1")), "session" -> (() => storage.session("a", id))).foreach { (name, read) =>
      val sent = bounds(read())
      assert(sent.exists(_._1.startsWith("statement: ")) || name == "session" || name == "readSession", s"$name: $sent")
      assertEquals(sent.map(_._2).distinct, List(engines), name)
    }
    // Real time, of the server: the page's first statement made slow there (half a second for each of its three rows),
    // and a storage of the same engine whose admitted statements are ended after 400 ms.
    fixture.db.command("RENAME TABLE ch_messages TO ch_messages_kept")
    fixture.db.command("CREATE VIEW ch_messages AS SELECT namespace, source, stage, ordinal, message_id, value, fold, toString(toUInt64(kept.cost) + sleepEachRow(0.5)) AS cost, size FROM ch_messages_kept AS kept")
    val (page, slow) = timed(storage.messages("a", id, 0, 100, Some(view(1))))
    assertEquals(page.messages.map(_.text), List("one", "two", "three")); assert(slow >= 1400, s"the unrestricted page took $slow ms")
    val quick = fixture.storage(engine, config, fixture.limits.copy(admittedStatement = 400.millis))
    val charged = new Charged
    val (ended, took) = timed(failure(quick.messages("a", id, 0, 100, Some(view(1)), charged.budget)))
    assertEquals(ended, (Some(StorageFailureClass.DeadlineExceeded), Some("unit-too-long")))
    assert(took >= 350 && took < slow, s"ended after $took ms, where the statement runs $slow ms")
    assertEquals(charged.taken, List(charge(1)), "the session's view was charged, and nothing of the page")
    // Under production's bound the same admitted read is answered: its statement ends before 5 seconds.
    assertEquals(storage.messages("a", id, 0, 100, Some(view(1)), admitted), page)
    assertEquals(quick.messages("a", id, 0, 100, Some(view(1))), page, "a read without a budget is not bounded so")
  }}

  test("the bound of an admitted read's statement is stated within what the engine lets a statement's own bound be, how long its server lets a statement run or its client's wait less a second: limits beyond it are refused where they are stated, and the engine refuses a statement so bounded where a unit runs it") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val storage = started(fixture, engine)
    val id = storage.ingest("a", request(List("one", "two", "three"))).sessionId
    /** Whether the engine behind `of` takes a statement of the storage's kind with `bound` as its own. */
    def taken(of: ClickHouseStorage, bound: FiniteDuration): Boolean =
      try { of.reading(_.select(SnapshotQuery("SELECT count() AS rows FROM revs", List(SnapshotTable("revs", "ch.rev", "")), Nil, Some(bound)))(_.whole("rows"))); true }
      catch { case _: IllegalArgumentException => false }
    // The suites' engines, as production's: the server ends a statement after 20 s and the client waits 25 s.
    assertEquals((StorageLimits.statementBound(StatementLimits(20, 25.seconds)), fixture.limits.statement), (20.seconds, 20.seconds))
    assertEquals((taken(storage, 20.seconds), taken(storage, 20.seconds + 1.milli)), (true, false))
    intercept[IllegalArgumentException](fixture.limits.copy(admittedStatement = 20.seconds + 1.milli))
    List(Duration.Zero, 1500.micros).foreach(bound => intercept[IllegalArgumentException](fixture.limits.copy(admittedStatement = bound)))
    // At the engine's bound an admitted read is answered, its statements sent with that bound.
    val longest = fixture.storage(engine, config, fixture.limits.copy(admittedStatement = 20.seconds))
    val before = wire.requests.size
    assertEquals(longest.messages("a", id, 0, 100, None, limited(1000000)).messages.map(_.text), List("one", "two", "three"))
    val own = wire.requests.drop(before).filter(request => ClickHouseFixture.named(request).startsWith("statement: "))
    assertEquals((own.size, own.map(request => BigDecimal(request.query.toMap.apply("max_execution_time"))).distinct), (3, List(BigDecimal(20))), "the extent, the costs and the values")
    // An engine whose client waits half a second longer than its server lets a statement run: 19.5 s. Its limits say
    // so, and the engine takes a statement at that bound and none a millisecond beyond it.
    val (close, limits) = fixture.configured(_.copy(statements = StatementLimits(20, 20500.millis)))
    assertEquals((limits.statement, limits.admittedStatement), (19500.millis, 5.seconds))
    val closer = fixture.storage(close, config, limits)
    assertEquals((taken(closer, 19500.millis), taken(closer, 19501.millis)), (true, false))
    intercept[IllegalArgumentException](limits.copy(admittedStatement = 19501.millis))
    // An engine that lets no statement run as long as an admitted read's has no limits: its wiring is refused.
    val short = intercept[IllegalArgumentException](fixture.configured(_.copy(statements = StatementLimits(4, 25.seconds))))
    assert(short.getMessage.contains("5000 ms") && short.getMessage.contains("4000 ms"), short.getMessage)
  }}
}
