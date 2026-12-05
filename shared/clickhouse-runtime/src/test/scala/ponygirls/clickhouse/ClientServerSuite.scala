package ponygirls.clickhouse

import io.circe.Json
import java.nio.charset.StandardCharsets
import scala.concurrent.duration.*

/** The client and the tables of design 5.1 against the owned server: the facts of design section 2 that the engine
  * rests on, as this client meets them. */
final class ClientServerSuite extends ServerSuite {
  private val Odd = "a\u0000b\"c\\d\ne\tf\rg'h é😀 \u4e2d"
  private def lines(rows: Json*): Payload = Payload.Rows(rows.map(_.noSpaces + "\n").mkString.getBytes(StandardCharsets.UTF_8))
  private def select(text: String, parameters: (String, Parameter)*): Statement = Statement(text + " FORMAT JSONEachRow", parameters.toList, Nil, Payload.Alone)

  store.test("text with NUL, quotes, backslashes, line breaks and other scripts is kept through JSONEachRow and through a parameter") { db =>
    db.command("CREATE TABLE texts(k String, v String) ENGINE = MergeTree ORDER BY k")
    val insert = Statement("INSERT INTO texts FORMAT JSONEachRow", Nil, Nil, lines(Json.obj("k" -> Json.fromString(Odd), "v" -> Json.fromString(Odd.reverse))))
    assertEquals(db.direct.execute(insert), Answer.Done(Vector.empty))
    val found = ServerSuite.done(db.direct.execute(select("SELECT k, v, length(k) AS bytes FROM texts WHERE k = {k:String}", "k" -> Parameter.Text(Odd))))
    assertEquals(found.map(row => (row.text("k"), row.text("v"), row.whole("bytes"))), Vector((Odd, Odd.reverse, Odd.getBytes(StandardCharsets.UTF_8).length.toLong)))
  }

  store.test("64-bit integers come back exactly, as numbers and as strings") { db =>
    val text = "SELECT toInt64(-9223372036854775808) AS low, toUInt64(9223372036854775807) AS high, toUInt64(9007199254740993) AS odd"
    val expected = Vector((Long.MinValue, Long.MaxValue, 9007199254740993L))
    def read(settings: List[(String, String)]): Vector[(Long, Long, Long)] =
      ServerSuite.done(db.direct.execute(Statement(text + " FORMAT JSONEachRow", Nil, settings, Payload.Alone))).map(row => (row.whole("low"), row.whole("high"), row.whole("odd")))
    assertEquals(read(List("output_format_json_quote_64bit_integers" -> "0")), expected)
    assertEquals(read(List("output_format_json_quote_64bit_integers" -> "1")), expected)
  }

  store.test("an error late in a SELECT is told by the status, not by a broken body") { db =>
    val late = Statement("SELECT throwIf(number = 500000, 'late') FROM numbers(1000000) FORMAT JSONEachRow", Nil, List("max_block_size" -> "1000"), Payload.Alone)
    assertEquals(db.direct.execute(late), Answer.Failed(500, Some(395)))
  }

  // The second review of X9-2's first candidate (`refusal-suffix-check-is-not-a-message-boundary`). Where the
  // message of the engine's check ends in the server's text of an error is the server's to say: it goes on with
  // `: while executing 'FUNCTION throwIf(`. A longer message that begins with the engine's is told from it there,
  // with two exceptions that are the server's own doing and are held here as what they are.
  store.test("the server frames the message of a throwIf, and the engine's refusal is the message of this sending up to that frame: the message itself is the refusal, the same with a space or a colon and more after it is the statement's own error, and two continuations read as the message itself: a last full stop, which the server removes, and the words of its frame") { db =>
    var drawn = 0
    val marked = new ClickHouseClient(db.wire(), db.name, ServerSuite.Statements, ServerSuite.queryIds, marks = () => { drawn += 1; s"mark-$drawn" })
    def thrown(message: String): Answer[Long] = marked.rows(select(s"SELECT (SELECT throwIf(1, $message)) = 0 AS kept"))(_.whole("kept"))
    // The message of the sending, as the engine's checks take it; and in the floor's check, as the engine writes that.
    assertEquals(thrown("{snapshot_expired:String}"), Answer.Expired)
    assertEquals(marked.rows(select("SELECT (SELECT throwIf(max(number) > {head:UInt64}, {snapshot_collected:String}) FROM numbers(10)) = 0 AS kept", "head" -> Parameter.Whole(5)))(_.whole("kept")), Answer.Expired)
    assertEquals(marked.rows(select("SELECT (SELECT throwIf(max(number) > {head:UInt64}, {snapshot_collected:String}) FROM numbers(10)) = 0 AS kept", "head" -> Parameter.Whole(9)))(_.whole("kept")), Answer.Done(Vector(1L)))
    // A longer message that begins with it: the frame does not follow the message, and the error is the statement's own.
    assertEquals(List("' missing document'", "': missing document'", "'; '", "')'", "'. '", "'0'").map(suffix => thrown(s"concat({snapshot_expired:String}, $suffix)")), List.fill(6)(Answer.Failed(500, Some(395))))
    // What no head of a text tells from the message. The server removes a message's last full stop before its
    // frame, so `M.` reads as `M` does; and a message can go on with the frame's own words.
    assertEquals(List("'.'", "': while executing ''FUNCTION throwIf(imitated)'").map(suffix => thrown(s"concat({snapshot_expired:String}, $suffix)")), List(Answer.Expired, Answer.Expired))
    // The same statements by a client whose sending has another mark than the text was made with: no refusal.
    assertEquals(thrown("'snapshot-expired mark-1'"), Answer.Failed(500, Some(395)))
    assertEquals(drawn, 11, "a mark for each sending that takes a check's parameter, and none for one that takes none")
  }

  store.test("the server ends a statement at its execution bound") { db =>
    val bounded = new ClickHouseClient(db.wire(), db.name, StatementLimits(1, 20.seconds), ServerSuite.queryIds)
    val started = System.nanoTime()
    val answer = bounded.execute(Statement("SELECT sleepEachRow(1) FROM numbers(5) FORMAT JSONEachRow", Nil, List("max_block_size" -> "1"), Payload.Alone))
    val elapsed = (System.nanoTime() - started).nanos
    assertEquals(answer, Answer.Failed(408, Some(159)))
    assert(elapsed >= 1.second, s"ended after $elapsed")
  }

  store.test("a statement the client gave up at its deadline runs to its end on the server") { db =>
    db.command("CREATE TABLE slow(x UInt64) ENGINE = MergeTree ORDER BY x")
    val insert = Statement("INSERT INTO slow SELECT number + sleepEachRow(1) FROM numbers(2)", Nil, Nil, Payload.Alone)
    assertEquals(db.direct.execute(insert, 300.millis), Answer.Lost(WireLost.Reason.Deadline))
    assertEquals(db.rows("SELECT count() AS rows FROM slow").map(_.whole("rows")), Vector(0L))
    val deadline = System.nanoTime() + 15.seconds.toNanos
    def rows(): Long = db.rows("SELECT count() AS rows FROM slow").head.whole("rows")
    while (rows() < 2 && System.nanoTime() < deadline) Thread.sleep(50)
    assertEquals(rows(), 2L)
  }

  store.test("rows passed beside a statement are read as a table") { db =>
    val own = (1 to 3).map(n => Json.obj("x" -> Json.fromInt(n), "s" -> Json.fromString(Odd + n)).noSpaces + "\n").mkString.getBytes(StandardCharsets.UTF_8)
    val statement = Statement("SELECT sum(x) AS total, max(s) AS last FROM own WHERE x >= {least:UInt8} FORMAT JSONEachRow", List("least" -> Parameter.Whole(2)), Nil,
      Payload.Tables(List(ExternalTable("own", "x UInt8, s String", own))))
    assertEquals(ServerSuite.done(db.direct.execute(statement)).map(row => (row.whole("total"), row.text("last"))), Vector((5L, Odd + 3)))
  }

  private def tables(db: TestDatabase, staleSeconds: Int): Unit = {
    db.command(ControlTable.incarnation)
    db.command(ControlTable.control(db.name, staleSeconds))
  }
  private def stamp(db: TestDatabase): Long = db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS stamp").head.whole("stamp")
  private def header(slot: Long, writer: String, issuedAt: Long, validUntil: Long): Header = Header(slot, slot - 1, s"commit-$slot", void = false, writer, issuedAt, validUntil)
  private def put(db: TestDatabase, header: Header, changes: Change*): Answer[Record] = db.direct.execute(Statements.commit(header.slot, Rows.block(header, changes)))

  store.test("the control table of design 5.1 accepts a registered writer's block and keeps every column as written") { db =>
    tables(db, ControlTable.StaleSeconds)
    assertEquals(db.direct.execute(Statements.register("w")), Answer.Done(Vector.empty))
    val now = stamp(db)
    val row = Row("item", Odd, Odd.reverse, Columns(Odd, "s2", Long.MinValue, Long.MaxValue, 1767225600123456L, Vector("x", Odd, ""), Vector.empty))
    assertEquals(put(db, header(1, "w", now, now + 5000), Change.Put(row), Change.Delete("item", "gone")), Answer.Done(Vector.empty))
    val stored = db.rows("SELECT seq, kind, key, deleted, body, s1, s2, n1, n2, toUnixTimestamp64Micro(t1) AS t1, a1, a2, commit_id, prev, void, writer, " +
      "toUnixTimestamp64Milli(issued_at) AS issued_at, toUnixTimestamp64Milli(valid_until) AS valid_until, _block_number AS block FROM control ORDER BY kind, key")
    assertEquals(stored.map(r => (r.text("kind"), r.text("key"), r.whole("deleted"), r.text("body"))),
      Vector(("commit", "00000000000000000001", 0L, ""), ("item", Odd, 0L, Odd.reverse), ("item", "gone", 1L, "")))
    val kept = stored(1)
    assertEquals(Columns(kept.text("s1"), kept.text("s2"), kept.whole("n1"), kept.whole("n2"), kept.whole("t1"), kept.texts("a1"), kept.texts("a2")), row.columns)
    assertEquals(stored.map(r => (r.whole("seq"), r.text("commit_id"), r.whole("prev"), r.whole("void"), r.text("writer"), r.whole("issued_at"), r.whole("valid_until"))).distinct,
      Vector((1L, "commit-1", 0L, 0L, "w", now, now + 5000)))
    assertEquals(stored.map(_.whole("block")).distinct.size, 1, "the unit's rows are one block")
  }

  store.test("the server refuses a block of an unregistered writer, of a stale snapshot and of an ended lease, each by its constraint") { db =>
    tables(db, ControlTable.StaleSeconds)
    ServerSuite.done(db.direct.execute(Statements.register("w")))
    val now = stamp(db)
    assertEquals(put(db, header(1, "nobody", now, Rows.Forever)), Answer.Refused(ControlTable.Registered))
    assertEquals(put(db, header(1, "w", now - (ControlTable.StaleSeconds + 1) * 1000L, Rows.Forever)), Answer.Refused(ControlTable.NotStale))
    assertEquals(put(db, header(1, "w", now, now - 1)), Answer.Refused(ControlTable.Lease))
    assertEquals(db.rows("SELECT count() AS rows FROM control").map(_.whole("rows")), Vector(0L))
    assertEquals(put(db, header(1, "w", now - (ControlTable.StaleSeconds - 5) * 1000L, Rows.Forever)), Answer.Done(Vector.empty))
  }

  // The server judges a block by its constraints before it asks the token of the block's slot. So a second block for
  // a slot that holds one is refused by the check of the head; the token decides of a block that was judged while
  // its `prev` was the head, which here is one sent while the table is without the check.
  store.test("a second block under a slot's token is refused by the server's check of the head, which the first block moved; one that the check does not judge is answered 200 and dropped: the token is a put-if-absent") { db =>
    tables(db, ControlTable.StaleSeconds)
    ServerSuite.done(db.direct.execute(Statements.register("w")))
    val now = stamp(db)
    assertEquals(put(db, header(1, "w", now, Rows.Forever).copy(commitId = "first"), Change.Put(Row("item", "k", "first", Columns.empty))), Answer.Done(Vector.empty))
    assertEquals(put(db, header(1, "w", now, Rows.Forever).copy(commitId = "second"), Change.Put(Row("item", "k", "second", Columns.empty))), Answer.Refused(ControlTable.FollowsHead))
    assertEquals(Planted.unfenced(db)(put(db, header(1, "w", now, Rows.Forever).copy(commitId = "second"), Change.Put(Row("item", "k", "second", Columns.empty)))), Answer.Done(Vector.empty))
    assertEquals(db.rows("SELECT commit_id, body FROM control ORDER BY kind").map(row => (row.text("commit_id"), row.text("body"))), Vector(("first", ""), ("first", "first")))
  }

  store.test("a registration is lost with the server: after a restart the writer's block is refused") { db =>
    tables(db, ControlTable.StaleSeconds)
    ServerSuite.done(db.direct.execute(Statements.register("w")))
    db.server.kill()
    db.server.start()
    assertEquals(put(db, header(1, "w", stamp(db), Rows.Forever)), Answer.Refused(ControlTable.Registered))
  }
}
