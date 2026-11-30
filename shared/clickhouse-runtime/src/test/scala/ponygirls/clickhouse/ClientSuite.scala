package ponygirls.clickhouse

import java.nio.charset.StandardCharsets
import scala.concurrent.duration.*

/** The client without a server: what a statement becomes on the wire, and how an answer is read. */
final class ClientSuite extends munit.FunSuite {
  private val limits = StatementLimits(7, 3.seconds)
  private def answer(status: Int, code: Option[String], body: String): WireAnswer = WireAnswer(status, code, None, body.getBytes(StandardCharsets.UTF_8))
  private def sent(statement: Statement): WireRequest = {
    val wire = new ScriptedWire(_ => answer(200, None, ""))
    new ClickHouseClient(wire, "db", limits).execute(statement)
    wire.requests.head
  }
  // Every statement fails at a limit: no profile of the server may answer 200 with a part of a result.
  private val Common = List("database" -> "db", "wait_end_of_query" -> "1", "max_execution_time" -> "7", "async_insert" -> "0",
    "timeout_overflow_mode" -> "throw", "timeout_overflow_mode_leaf" -> "throw", "read_overflow_mode" -> "throw", "read_overflow_mode_leaf" -> "throw",
    "result_overflow_mode" -> "throw", "group_by_overflow_mode" -> "throw", "sort_overflow_mode" -> "throw", "set_overflow_mode" -> "throw",
    "join_overflow_mode" -> "throw", "transfer_overflow_mode" -> "throw", "distinct_overflow_mode" -> "throw")

  test("a statement alone travels in the body, with the bounds of every statement, its settings and its parameters") {
    val request = sent(Statement("SELECT {a:String}, {b:UInt64}", List("a" -> Parameter.Text("x"), "b" -> Parameter.Whole(-5L)), List("max_threads" -> "1"), Payload.Alone))
    assertEquals(request.query, Common ++ List("max_threads" -> "1", "param_a" -> "x", "param_b" -> "-5"))
    assertEquals((new String(request.body, StandardCharsets.UTF_8), request.contentType, request.within), ("SELECT {a:String}, {b:UInt64}", None, 3.seconds))
  }

  test("a String parameter travels in the escaped form ClickHouse reads") {
    val request = sent(Statement("SELECT {a:String}", List("a" -> Parameter.Text("a\\b\nc\td\re\u0000f'g\"h é😀")), Nil, Payload.Alone))
    assertEquals(request.query.last, "param_a" -> "a\\\\b\\nc\\td\\re\\0f'g\"h é😀")
  }

  test("the rows of an INSERT are the body and the statement travels in the query string") {
    val request = sent(Statement("INSERT INTO t FORMAT JSONEachRow", Nil, List("insert_deduplication_token" -> "slot-1"), Payload.Rows("{\"x\":1}\n".getBytes(StandardCharsets.UTF_8))))
    assertEquals(request.query, ("query" -> "INSERT INTO t FORMAT JSONEachRow") :: Common ++ List("insert_deduplication_token" -> "slot-1"))
    assertEquals(new String(request.body, StandardCharsets.UTF_8), "{\"x\":1}\n")
  }

  test("rows beside a SELECT travel as external data: one multipart part per table, its structure and its format in the query string") {
    def lines(text: String): Array[Byte] = text.getBytes(StandardCharsets.UTF_8)
    val request = sent(Statement("SELECT * FROM own, other", Nil, Nil,
      Payload.Tables(List(ExternalTable("own", "x UInt8", lines("{\"x\":1}\n")), ExternalTable("other", "y String", lines("{\"y\":\"a\"}\n{\"y\":\"b\"}\n"))))))
    assertEquals(request.query, List("query" -> "SELECT * FROM own, other", "own_structure" -> "x UInt8", "own_format" -> "JSONEachRow",
      "other_structure" -> "y String", "other_format" -> "JSONEachRow") ++ Common)
    assertEquals(request.contentType, Some("multipart/form-data; boundary=ponygirls-clickhouse-external-data"))
    assertEquals(new String(request.body, StandardCharsets.UTF_8),
      "--ponygirls-clickhouse-external-data\r\nContent-Disposition: form-data; name=\"own\"; filename=\"own\"\r\n\r\n{\"x\":1}\n\r\n" +
        "--ponygirls-clickhouse-external-data\r\nContent-Disposition: form-data; name=\"other\"; filename=\"other\"\r\n\r\n{\"y\":\"a\"}\n{\"y\":\"b\"}\n\r\n" +
        "--ponygirls-clickhouse-external-data--\r\n")
  }

  test("a deadline given for one statement replaces the client's") {
    val wire = new ScriptedWire(_ => answer(200, None, ""))
    new ClickHouseClient(wire, "db", limits).execute(Statement("SELECT 1", Nil, Nil, Payload.Alone), 40.millis)
    assertEquals(wire.requests.map(_.within), List(40.millis))
  }

  test("a wire that loses the request is an answer, not an exception") {
    val client = new ClickHouseClient(new ScriptedWire(_ => throw WireLost(WireLost.Reason.Deadline)), "db", limits)
    assertEquals(client.execute(Statement("SELECT 1", Nil, Nil, Payload.Alone)), Answer.Lost(WireLost.Reason.Deadline))
  }

  // The three texts are those of ClickHouse 26.10.4.207, observed 2026-11-30.
  test("a refusal is told by exception code 469 and names its constraint") {
    val registered = "Code: 469. DB::Exception: Constraint `registered` for table exp1.control (41af67a0-623a-4703-8043-bc13e1e2b346) is violated at row 1. Expression: (joinGet('exp1.incarnation', 'ok', writer) = 1). Column values: writer = 'nobody'. (VIOLATED_CONSTRAINT) (version 26.10.4.207)\n"
    val notStale = "Code: 469. DB::Exception: Constraint `not_stale` for table exp1.control (41af67a0-623a-4703-8043-bc13e1e2b346) is violated at row 1. Expression: (issued_at >= (now64(3) - toIntervalSecond(60))). Column values: issued_at = '1796069696.259'. (VIOLATED_CONSTRAINT) (version 26.10.4.207)\n"
    val lease = "Code: 469. DB::Exception: Constraint `lease` for table exp1.control (41af67a0-623a-4703-8043-bc13e1e2b346) is violated at row 1. Expression: (valid_until >= now64(3)). Column values: valid_until = '1796069757.258'. (VIOLATED_CONSTRAINT) (version 26.10.4.207)\n"
    assertEquals(List(registered, notStale, lease).map(text => Answer.of(answer(500, Some("469"), text))(Record.lines)),
      List(Answer.Refused("registered"), Answer.Refused("not_stale"), Answer.Refused("lease")))
  }

  test("a constraint's name in the text of another error is not a refusal, and code 469 without a name is a failure") {
    assertEquals(Answer.of(answer(500, Some("395"), "Code: 395. DB::Exception: Constraint `lease` for table d.control is violated"))(Record.lines), Answer.Failed(500, Some(395)))
    assertEquals(Answer.of(answer(500, Some("469"), "Code: 469. DB::Exception: violated"))(Record.lines), Answer.Failed(500, Some(469)))
    assertEquals(Answer.of(answer(500, None, "Constraint `lease` for table d.control is violated"))(Record.lines), Answer.Failed(500, None))
  }

  test("an error status, a timeout of the server, and a 200 that carries an exception code are failures") {
    assertEquals(Answer.of(answer(408, Some("159"), "Code: 159. DB::Exception: Timeout exceeded"))(Record.lines), Answer.Failed(408, Some(159)))
    assertEquals(Answer.of(answer(503, None, ""))(Record.lines), Answer.Failed(503, None))
    assertEquals(Answer.of(answer(200, Some("395"), "{\"x\":1}\n"))(Record.lines), Answer.Failed(200, Some(395)))
  }

  test("JSONEachRow is read exactly: 64-bit integers as numbers and as strings, text with NUL, arrays") {
    val body = "{\"u\":18446744073709551615,\"i\":-9223372036854775808,\"n\":9007199254740993,\"q\":\"9007199254740993\",\"s\":\"a\\u0000\\\"\\\\\\n\\té😀\",\"a\":[\"x\",\"\"],\"v\":[0.1,-2],\"v0\":0.1}\n"
    val Answer.Done(rows) = Answer.of(answer(200, None, body))(Record.lines): @unchecked
    val row = rows.head
    assertEquals((row.whole("i"), row.whole("n"), row.whole("q")), (Long.MinValue, 9007199254740993L, 9007199254740993L))
    assertEquals((row.text("s"), row.texts("a"), row.decimals("v")), ("a\u0000\"\\\n\té😀", Vector("x", ""), Vector(0.1f, -2f)))
    assertEquals((row.decimal("n"), row.decimal("q"), row.decimal("v0")), (BigDecimal(9007199254740993L), BigDecimal(9007199254740993L), BigDecimal("0.1")))
    intercept[UnreadableAnswer](row.whole("u"))
    intercept[UnreadableAnswer](row.whole("s"))
    intercept[UnreadableAnswer](row.text("missing"))
    intercept[UnreadableAnswer](row.texts("v"))
    intercept[UnreadableAnswer](row.decimal("s"))
  }

  test("a 200 that cannot be read is an answer of its own, never an exception: a body that is not JSONEachRow, cut short, without a column, with rows where none belong") {
    val client = (body: String) => new ClickHouseClient(new ScriptedWire(_ => answer(200, None, body)), "db", limits)
    val select = Statement("SELECT x FORMAT JSONEachRow", Nil, Nil, Payload.Alone)
    val insert = Statement("INSERT INTO t FORMAT JSONEachRow", Nil, Nil, Payload.Rows("{\"x\":1}\n".getBytes(StandardCharsets.UTF_8)))
    assertEquals(client("{\"x\":1}\n{\"x\":2}\n").rows(select)(_.whole("x")), Answer.Done(Vector(1L, 2L)))
    List("1\t2\n", "<html><body>It works</body></html>", "{\"x\":1}\n{\"x\":", "{\"y\":1}\n", "{\"x\":\"one\"}\n", "[1]\n")
      .foreach(body => assertEquals(client(body).rows(select)(_.whole("x")), Answer.Unreadable, body))
    assertEquals(client("").command(insert), Answer.Done(Vector.empty))
    List("{\"x\":1}\n", "<html></html>", "Ok.\n").foreach(body => assertEquals(client(body).command(insert), Answer.Unreadable, body))
    // What the decoder throws of its own is its caller's, not an answer.
    intercept[ArithmeticException](client("{\"x\":0}\n").rows(select)(row => 1 / row.whole("x")))
  }

  test("statement limits and names outside their ranges are refused") {
    intercept[IllegalArgumentException](StatementLimits(0, 1.second).validate())
    intercept[IllegalArgumentException](StatementLimits(1, Duration.Zero).validate())
    intercept[IllegalArgumentException](new ClickHouseClient(new ScriptedWire(_ => answer(200, None, "")), "a b", limits))
  }
}
