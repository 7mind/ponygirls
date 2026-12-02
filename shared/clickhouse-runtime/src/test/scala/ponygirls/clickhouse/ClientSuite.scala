package ponygirls.clickhouse

import java.nio.charset.StandardCharsets
import scala.concurrent.duration.*

/** The client without a server: what a statement becomes on the wire, and how an answer is read. */
final class ClientSuite extends munit.FunSuite {
  private val limits = StatementLimits(7, 3.seconds)
  private val Asked = "asked"
  /** The server's own answer to a statement sent under [[Asked]]. */
  private def answer(status: Int, code: Option[String], body: String): WireAnswer = WireAnswer(status, code, None, Some(Asked), body.getBytes(StandardCharsets.UTF_8))
  private def read(answer: WireAnswer): Answer[Record] = Answer.of(answer, Asked)(Record.lines)
  /** A client whose every statement travels under [[Asked]]. */
  private def client(wire: Wire): ClickHouseClient = new ClickHouseClient(wire, "db", limits, () => Asked)
  private def sent(statement: Statement): WireRequest = {
    val wire = new ScriptedWire(_ => answer(200, None, ""))
    client(wire).execute(statement)
    wire.requests.head
  }
  // The statement's query id; its bounds; every statement fails at a limit (no profile of the server may answer 200 with
  // a part of a result); and every statement is answered as it is written (no profile or session may answer it from an
  // earlier one, before it ran, in another format or framing, without its row, with rows left out or reordered).
  private val Common = List("query_id" -> Asked, "database" -> "db", "wait_end_of_query" -> "1", "max_execution_time" -> "7", "async_insert" -> "0",
    "timeout_overflow_mode" -> "throw", "timeout_overflow_mode_leaf" -> "throw", "read_overflow_mode" -> "throw", "read_overflow_mode_leaf" -> "throw",
    "result_overflow_mode" -> "throw", "group_by_overflow_mode" -> "throw", "sort_overflow_mode" -> "throw", "set_overflow_mode" -> "throw",
    "join_overflow_mode" -> "throw", "transfer_overflow_mode" -> "throw", "distinct_overflow_mode" -> "throw",
    "use_query_cache" -> "0", "run_query_in_background" -> "0", "http_response_headers" -> "{}",
    "format" -> "", "input_format" -> "", "output_format" -> "", "output_format_json_array_of_rows" -> "0", "framing_output_format" -> "None", "compression" -> "",
    "empty_result_for_aggregation_by_empty_set" -> "0", "aggregate_functions_null_for_empty" -> "0",
    "limit" -> "0", "offset" -> "0", "order" -> "", "sort" -> "", "select" -> "", "additional_result_filter" -> "", "additional_table_filters" -> "{}",
    "implicit_table_at_top_level" -> "", "data_type_default_nullable" -> "0")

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
    client(wire).execute(Statement("SELECT 1", Nil, Nil, Payload.Alone), 40.millis)
    assertEquals(wire.requests.map(_.within), List(40.millis))
  }

  test("a wire that loses the request is an answer, not an exception") {
    val lossy = client(new ScriptedWire(_ => throw WireLost(WireLost.Reason.Deadline)))
    assertEquals(lossy.execute(Statement("SELECT 1", Nil, Nil, Payload.Alone)), Answer.Lost(WireLost.Reason.Deadline))
  }

  test("every statement travels under a query id of its own, and is answered only by an answer that names it") {
    var issued = 0
    val wire = new ScriptedWire(request => WireAnswer(200, None, None, Engines.asked(request), "{\"x\":1}\n".getBytes(StandardCharsets.UTF_8)))
    val counting = new ClickHouseClient(wire, "db", limits, () => { issued += 1; s"query-$issued" })
    val select = Statement("SELECT x FORMAT JSONEachRow", Nil, Nil, Payload.Alone)
    assertEquals(List.fill(3)(counting.rows(select)(_.whole("x"))), List.fill(3)(Answer.Done(Vector(1L))))
    assertEquals(wire.requests.map(Engines.asked), List(Some("query-1"), Some("query-2"), Some("query-3")))
  }

  // What ClickHouse 26.10.4.207 names in `X-ClickHouse-Query-Id` on every 200 and on a refusal (the design's experiment
  // 20), and an intermediary that answers by itself, or with the answer to another statement, does not.
  test("a 200 that does not name the statement's query id is not the server's answer, whatever its body; a refusal so is a failure") {
    val select = Statement("SELECT x FORMAT JSONEachRow", Nil, Nil, Payload.Alone)
    val insert = Statement("INSERT INTO t FORMAT JSONEachRow", Nil, Nil, Payload.Rows("{\"x\":1}\n".getBytes(StandardCharsets.UTF_8)))
    def answered(queryId: Option[String], body: String): ClickHouseClient =
      client(new ScriptedWire(_ => WireAnswer(200, None, None, queryId, body.getBytes(StandardCharsets.UTF_8))))
    assertEquals((answered(Some(Asked), "").command(insert), answered(Some(Asked), "{\"x\":1}\n").rows(select)(_.whole("x")), answered(Some(Asked), "").rows(select)(_.whole("x"))),
      (Answer.Done(Vector.empty), Answer.Done(Vector(1L)), Answer.Done(Vector.empty)))
    List(None, Some("of-another-statement"), Some("")).foreach { queryId =>
      assertEquals(answered(queryId, "").command(insert), Answer.Unreadable, s"an INSERT acknowledged under $queryId")
      assertEquals(answered(queryId, "{\"x\":1}\n").rows(select)(_.whole("x")), Answer.Unreadable, s"a row under $queryId")
      assertEquals(answered(queryId, "").rows(select)(_.whole("x")), Answer.Unreadable, s"no row under $queryId")
    }
    val lease = "Code: 469. DB::Exception: Constraint `lease` for table d.control (41af67a0) is violated at row 1. (VIOLATED_CONSTRAINT)"
    def refusal(status: Int, queryId: Option[String]): Answer[Record] = Answer.of(WireAnswer(status, Some("469"), None, queryId, lease.getBytes(StandardCharsets.UTF_8)), Asked)(Record.lines)
    // With `send_progress_in_http_headers` in a profile the server sends a refusal under status 200.
    assertEquals((refusal(500, Some(Asked)), refusal(200, Some(Asked))), (Answer.Refused("lease"), Answer.Refused("lease")))
    assertEquals(List(None, Some("of-another-statement")).map(refusal(500, _)), List(Answer.Failed(500, Some(469)), Answer.Failed(500, Some(469))))
  }

  // The three texts are those of ClickHouse 26.10.4.207, observed 2026-11-30.
  test("a refusal is told by exception code 469 and names its constraint") {
    val registered = "Code: 469. DB::Exception: Constraint `registered` for table exp1.control (41af67a0-623a-4703-8043-bc13e1e2b346) is violated at row 1. Expression: (joinGet('exp1.incarnation', 'ok', writer) = 1). Column values: writer = 'nobody'. (VIOLATED_CONSTRAINT) (version 26.10.4.207)\n"
    val notStale = "Code: 469. DB::Exception: Constraint `not_stale` for table exp1.control (41af67a0-623a-4703-8043-bc13e1e2b346) is violated at row 1. Expression: (issued_at >= (now64(3) - toIntervalSecond(60))). Column values: issued_at = '1796069696.259'. (VIOLATED_CONSTRAINT) (version 26.10.4.207)\n"
    val lease = "Code: 469. DB::Exception: Constraint `lease` for table exp1.control (41af67a0-623a-4703-8043-bc13e1e2b346) is violated at row 1. Expression: (valid_until >= now64(3)). Column values: valid_until = '1796069757.258'. (VIOLATED_CONSTRAINT) (version 26.10.4.207)\n"
    assertEquals(List(registered, notStale, lease).map(text => read(answer(500, Some("469"), text))),
      List(Answer.Refused("registered"), Answer.Refused("not_stale"), Answer.Refused("lease")))
  }

  test("a constraint's name in the text of another error is not a refusal, and code 469 without a name is a failure") {
    assertEquals(read(answer(500, Some("395"), "Code: 395. DB::Exception: Constraint `lease` for table d.control is violated")), Answer.Failed(500, Some(395)))
    assertEquals(read(answer(500, Some("469"), "Code: 469. DB::Exception: violated")), Answer.Failed(500, Some(469)))
    assertEquals(read(answer(500, None, "Constraint `lease` for table d.control is violated")), Answer.Failed(500, None))
  }

  test("an error status, a timeout of the server, and a 200 that carries an exception code are failures") {
    assertEquals(read(answer(408, Some("159"), "Code: 159. DB::Exception: Timeout exceeded")), Answer.Failed(408, Some(159)))
    assertEquals(read(answer(503, None, "")), Answer.Failed(503, None))
    assertEquals(read(answer(200, Some("395"), "{\"x\":1}\n")), Answer.Failed(200, Some(395)))
  }

  test("JSONEachRow is read exactly: 64-bit integers as numbers and as strings, text with NUL, arrays") {
    val body = "{\"u\":18446744073709551615,\"i\":-9223372036854775808,\"n\":9007199254740993,\"q\":\"9007199254740993\",\"s\":\"a\\u0000\\\"\\\\\\n\\té😀\",\"a\":[\"x\",\"\"],\"v\":[0.1,-2],\"v0\":0.1}\n"
    val Answer.Done(rows) = read(answer(200, None, body)): @unchecked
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
    val answering = (body: String) => client(new ScriptedWire(_ => answer(200, None, body)))
    val select = Statement("SELECT x FORMAT JSONEachRow", Nil, Nil, Payload.Alone)
    val insert = Statement("INSERT INTO t FORMAT JSONEachRow", Nil, Nil, Payload.Rows("{\"x\":1}\n".getBytes(StandardCharsets.UTF_8)))
    assertEquals(answering("{\"x\":1}\n{\"x\":2}\n").rows(select)(_.whole("x")), Answer.Done(Vector(1L, 2L)))
    List("1\t2\n", "<html><body>It works</body></html>", "{\"x\":1}\n{\"x\":", "{\"y\":1}\n", "{\"x\":\"one\"}\n", "[1]\n")
      .foreach(body => assertEquals(answering(body).rows(select)(_.whole("x")), Answer.Unreadable, body))
    assertEquals(answering("").command(insert), Answer.Done(Vector.empty))
    List("{\"x\":1}\n", "<html></html>", "Ok.\n").foreach(body => assertEquals(answering(body).command(insert), Answer.Unreadable, body))
    // What the decoder throws of its own is its caller's, not an answer.
    intercept[ArithmeticException](answering("{\"x\":0}\n").rows(select)(row => 1 / row.whole("x")))
  }

  test("a request has at most 1 000 fields, the most the server takes: a statement at the limit is sent, and one field more is refused before the wire sees it, alone, with rows and with external data") {
    def lines(text: String): Array[Byte] = text.getBytes(StandardCharsets.UTF_8)
    def numbered(count: Int): List[(String, Parameter)] = List.tabulate(count)(index => s"p$index" -> Parameter.Whole(index.toLong))
    // What a payload adds to the request line: nothing; the statement; the statement and two fields for each table.
    List[(Payload, Int)](Payload.Alone -> 0, Payload.Rows(lines("{}\n")) -> 1, Payload.Tables(List(ExternalTable("own", "x UInt8", lines("{\"x\":1}\n")))) -> 3).foreach { (payload, own) =>
      val wire = new ScriptedWire(_ => answer(200, None, ""))
      val most = 1000 - Common.size - own
      assertEquals(client(wire).execute(Statement("SELECT 1", numbered(most), Nil, payload)), Answer.Done(Vector.empty))
      val refused = intercept[IllegalArgumentException](client(wire).execute(Statement("SELECT 1", numbered(most + 1), Nil, payload)))
      assertEquals(refused.getMessage, "requirement failed: a request of 1001 fields: the server takes 1000 (http_max_fields)")
      assertEquals(wire.requests.map(_.query.size), List(1000), "the refused statement reached the wire")
    }
    assertEquals(RequestLimits.server, RequestLimits(1000, 4096, 131072, 1048576, 262144, 1073741824L))
  }

  test("the rows beside a statement are bounded together, at a gibibyte for the server's default: with a bound given to the client, rows of as many bytes are sent and one byte more is refused before the wire sees it") {
    val wire = new ScriptedWire(_ => answer(200, None, ""))
    val bounded = new ClickHouseClient(wire, "db", limits, () => Asked, RequestLimits.server.copy(besideBytes = 100))
    def beside(first: Int, second: Int): Statement = Statement("SELECT 1 FROM one, two", Nil, Nil,
      Payload.Tables(List(ExternalTable("one", "x UInt8", new Array[Byte](first)), ExternalTable("two", "x UInt8", new Array[Byte](second)))))
    assertEquals(bounded.execute(beside(60, 40)), Answer.Done(Vector.empty))
    assertEquals(intercept[IllegalArgumentException](bounded.execute(beside(60, 41))).getMessage,
      "requirement failed: rows of 101 bytes beside a statement: the server takes 100 (http_max_multipart_form_data_size)")
    assertEquals(wire.requests.size, 1, "the refused statement reached the wire")
  }

  test("a field's name of 4 096 bytes and its value of 131 072 as the request's line holds them, a line of 1 048 576 bytes and a statement of 262 144 are sent; one byte more of each is refused before the wire sees it, by the limit's name") {
    val wire = new ScriptedWire(_ => answer(200, None, ""))
    /** The request that went out for the statement, or the refusal of the statement. */
    def sent(statement: Statement): Either[String, WireRequest] = {
      val before = wire.requests.size
      try {
        client(wire).execute(statement)
        Right(wire.requests.drop(before).head)
      } catch { case refused: IllegalArgumentException => assertEquals(wire.requests.size, before, "the refused statement reached the wire"); Left(refused.getMessage) }
    }
    def one(value: String): Statement = Statement("SELECT {a:String}", List("a" -> Parameter.Text(value)), Nil, Payload.Alone)
    def encoded(text: String): Int = java.net.URLEncoder.encode(text, StandardCharsets.UTF_8).length
    def line(request: WireRequest): Int = 2 + request.query.map((name, value) => encoded(name) + 1 + encoded(value)).sum + request.query.size - 1
    // What a character of a value travels in: a letter and a space in one byte; an accented letter in six (two bytes of
    // UTF-8, each as %XX); a backslash in six (escaped as a parameter, then two %5C); a line break in four; an emoji in twelve.
    List("k" -> 1, " " -> 1, "\u00e9" -> 6, "\\" -> 6, "\n" -> 4, "\ud83d\ude00" -> 12).foreach { (character, travels) =>
      val most = 131072 / travels
      assertEquals(sent(one(character * most)).map(request => encoded(request.query.last._2)), Right(most * travels), character)
      assertEquals(sent(one(character * (most + 1))), Left(s"requirement failed: the field param_a of a request travels in ${(most + 1) * travels} bytes: the server takes 131072 (http_max_field_value_size)"))
    }
    def named(length: Int): Statement = Statement("SELECT 1", List("n" * length -> Parameter.Whole(1)), Nil, Payload.Alone)
    assertEquals(sent(named(4090)).map(_.query.last._1.length), Right(4096))
    assertEquals(sent(named(4091)), Left("requirement failed: a field's name of 4097 bytes in a request: the server takes 4096 (http_max_field_name_size)"))
    // Seven values of 131 072 bytes and an eighth as long as the line has room for.
    def lined(last: Int): Statement = Statement("SELECT 1", List.tabulate(7)(index => s"p$index" -> Parameter.Text("k" * 131072)) :+ ("last" -> Parameter.Text("k" * last)), Nil, Payload.Alone)
    val room = 1048576 - sent(lined(1)).map(line).getOrElse(0)
    assertEquals(sent(lined(1 + room)).map(request => line(request) -> request.target.length), Right(1048576 -> 1048576))
    assertEquals(sent(lined(2 + room)), Left("requirement failed: a request line of 1048577 bytes: the server takes 1048576 (http_max_uri_size)"))
    // The statement's bytes, not its characters; beside rows or external data it is a field of the line as well.
    def text(statement: String, payload: Payload = Payload.Alone): Statement = Statement(statement, Nil, Nil, payload)
    val rows = Payload.Rows("{}\n".getBytes(StandardCharsets.UTF_8))
    assertEquals((sent(text("x" * 262144)).map(_.body.length), sent(text("\u00e9" * 131072)).map(_.body.length)), (Right(262144), Right(262144)))
    assertEquals((sent(text("x" * 262145)), sent(text("\u00e9" * 131072 + "x"))), (Left("requirement failed: a statement of 262145 bytes: the server takes 262144 (max_query_size)"),
      Left("requirement failed: a statement of 262145 bytes: the server takes 262144 (max_query_size)")))
    assertEquals(sent(text("x" * 131072, rows)).map(_.query.head._2.length), Right(131072))
    assertEquals(sent(text("x" * 131073, rows)), Left("requirement failed: the field query of a request travels in 131073 bytes: the server takes 131072 (http_max_field_value_size)"))
  }

  test("statement limits and names outside their ranges are refused") {
    intercept[IllegalArgumentException](StatementLimits(0, 1.second).validate())
    intercept[IllegalArgumentException](StatementLimits(1, Duration.Zero).validate())
    intercept[IllegalArgumentException](new ClickHouseClient(new ScriptedWire(_ => answer(200, None, "")), "a b", limits, () => Asked))
  }
}
