package ponygirls.clickhouse

import io.circe.{Json, JsonObject}
import java.nio.charset.StandardCharsets
import scala.concurrent.duration.*

/** The value of a statement parameter (`{name:Type}` in the text). It travels beside the statement and is never spliced
  * into it. */
enum Parameter {
  /** For `{name:String}`. Any text; ClickHouse reads a `String` parameter in its escaped form (design 2.8). */
  case Text(value: String)
  /** For `{name:UInt64}`, `{name:Int64}` and the smaller integer types. */
  case Whole(value: Long)
}
object Parameter {
  private[clickhouse] def encode(parameter: Parameter): String = parameter match {
    case Text(value) =>
      val escaped = new StringBuilder(value.length)
      value.foreach {
        case '\\' => escaped.append("\\\\")
        case '\n' => escaped.append("\\n")
        case '\t' => escaped.append("\\t")
        case '\r' => escaped.append("\\r")
        case '\u0000' => escaped.append("\\0")
        case other => escaped.append(other)
      }
      escaped.toString
    case Whole(value) => value.toString
  }
}

/** What a statement carries besides its text. */
enum Payload {
  /** Nothing: the text is the whole statement. */
  case Alone
  /** The rows of an `INSERT … FORMAT JSONEachRow`: one JSON object per line. One request body is one block and one part
    * up to the limits of design 2.1; the caller keeps below them. */
  case Rows(lines: Array[Byte])
  /** Rows the statement reads as tables (external data: a unit's own writes, design 5.5). */
  case Tables(tables: List[ExternalTable])
}

/** Rows that travel beside a statement and are read by it as the table `name`: `JSONEachRow` lines with the given
  * column structure. */
final case class ExternalTable(name: String, structure: String, lines: Array[Byte])

/** One statement: its text with `{name:Type}` placeholders, their values, its own settings and its payload. A `SELECT`
  * ends in `FORMAT JSONEachRow`. */
final case class Statement(text: String, parameters: List[(String, Parameter)], settings: List[(String, String)], payload: Payload)

/** Every statement's bounds: `serverSeconds` is its `max_execution_time` on the server, `deadline` how long the client
  * waits for the whole answer. A statement the client gave up is not stopped by that (design 2.8); the server's bound
  * ends it. */
final case class StatementLimits(serverSeconds: Int, deadline: FiniteDuration) {
  def validate(): Unit = {
    require(serverSeconds >= 1 && serverSeconds <= 3600, "invalid server execution bound")
    require(deadline >= 1.millis && deadline <= 1.hour, "invalid statement deadline")
  }
}
object StatementLimits {
  /** What a statement's own time bound ([[SnapshotQuery.within]]) leaves of the client's wait: the server ends the
    * statement at its bound, and its answer has to arrive while the client still waits, or the client gives the
    * statement up first and the caller is told `store-unavailable` where the bound promises `unit-too-long`. The
    * second is for the request's way to the server and the answer's way back. The server itself was observed to end
    * a statement within a millisecond of its bound (26.10.4.207, the host under load: 1 000.02 ms and 500.5 ms for
    * bounds of 1 s and 0.5 s). It does not cover a request that takes long to arrive (a unit's own rows of many
    * megabytes beside the statement): such a statement can still be given up by the client first. */
  val AnswerMargin: FiniteDuration = 1.second
}

/** What the server takes of one request of its HTTP interface. A statement of the engine is one request, and the line
  * of that request holds a field for the statement's query id, for each setting and for each parameter, and beside
  * rows or external data also for the statement itself and for each table's structure and format: so what a caller
  * passes (the keys of a read, the prefixes of a declared table, the text and the parameters of its own statement)
  * decides whether the server takes the request.
  *
  * A statement beyond a limit is refused where it would be sent ([[ClickHouseClient]]), before anything is sent, with
  * an `IllegalArgumentException` that names the limit: its caller asked too much. Sent, the server would refuse it,
  * which the engine could only tell as `store-unavailable`, the failure of a store that may take the same statement
  * later. A read so refused has not failed: its unit goes on.
  *
  * Sizes are of what travels. In a request's line a letter, a digit and `.`, `-`, `*`, `_` are a byte each and so is a
  * space; every other byte of a text's UTF-8 form is three (`%XX`). A `String` parameter is escaped first
  * ([[Parameter]]), so a backslash is six bytes and a tab, a line break or a NUL four. A text of 21 845 bytes always
  * fits a field; one of ASCII letters fits up to 131 072.
  *
  * The four limits on the line are the server's own, of its default profile (its configuration): it reads a
  * request's line before it knows the user or any setting, so no setting that travels with a statement, no session
  * and no profile of the user moves them (observed on 26.10.4.207 for each of the four, and that a server started
  * with a configuration whose default profile lowers them refuses at the lower values). The engine cannot send them.
  * `max_query_size` is a setting of the statement: the request's own value holds, and a session's or a profile's
  * where the request has none. The engine does not send it: a profile that lowers it makes the server refuse a
  * statement that the engine admits (HTTP 400 with exception code 62), which is read as the failure it is and never
  * as an answer, as for every other setting under which the server fails a statement (README, "What a profile or a
  * session of the server can change").
  *
  * @param fields the fields of a request's line (`http_max_fields`). Observed on 26.10.4.207: a request of 1 000
  *   fields is answered, one of 1 001 is refused with HTTP 500 and exception code 1000, "Too many form fields". The
  *   parts of a multipart body (a unit's own rows beside a read) are counted apart
  * @param nameBytes a field's name as the line holds it (`http_max_field_name_size`): 4 096 answered, 4 097 refused
  *   with HTTP 500 and exception code 1000, "Field name too long". The engine's names and an adapter's parameter
  *   names (64 characters at the most) are far below it
  * @param valueBytes a field's value as the line holds it (`http_max_field_value_size`): 131 072 answered, 131 073
  *   refused with HTTP 500 and exception code 1000, "Field value too long". A kind, a key, a prefix, a bound, a
  *   parameter of an adapter's statement; and the statement itself where it travels in the line, beside a unit's own
  *   rows
  * @param lineBytes the request's target, `/?` and its fields (`http_max_uri_size`): 1 048 576 answered, 1 048 577
  *   refused with HTTP 400 and no exception code, "HTTP request URI invalid or too long"
  * @param statementBytes the statement's text in UTF-8 (`max_query_size`): 262 144 answered, 262 145 refused with
  *   HTTP 400 and exception code 62. The rows of an `INSERT` and external data are not part of it
  * @param besideBytes the rows that travel beside a statement as external data, those of all its tables together
  *   (`http_max_multipart_form_data_size`): 1 073 741 824 answered, one byte more refused with HTTP 500 and exception
  *   code 290. A unit's own rows of the kinds a read reaches, in their JSON form. Also a setting of the statement:
  *   what holds for `max_query_size` above holds for it
  */
final case class RequestLimits(fields: Int, nameBytes: Int, valueBytes: Int, lineBytes: Int, statementBytes: Int, besideBytes: Long) {
  /** A text that a read has to name as the value of a `String` parameter, a kind or a key that is being written:
    * what no read could name is not written. The measure and the limit are those of a read's field ([[valueBytes]]):
    * the text as a parameter in the request's line. A text of 14 563 characters always passes (a character travels
    * in nine bytes at the most, three of UTF-8 and each as `%XX`).
    * @throws IllegalArgumentException that names the limit */
  private[clickhouse] def nameable(what: String, text: String): Unit = if (text.length > valueBytes / 9) {
    val travels = WireRequest.encoded(Parameter.encode(Parameter.Text(text))).length
    require(travels <= valueBytes, s"a $what that travels in $travels bytes, which no read could name: the server takes $valueBytes of a field (http_max_field_value_size)")
  }
  /** What is known of a statement before its request is built.
    * @throws IllegalArgumentException when the server would refuse the request, naming the limit */
  private[clickhouse] def admit(statement: Statement): Unit = statement.payload match {
    case Payload.Tables(tables) =>
      val beside = tables.iterator.map(_.lines.length.toLong).sum
      require(beside <= besideBytes, s"rows of $beside bytes beside a statement: the server takes $besideBytes (http_max_multipart_form_data_size)")
    case _ => ()
  }
  /** @param statement the bytes of the statement's text
    * @throws IllegalArgumentException when the server would refuse the request, naming the limit */
  private[clickhouse] def admit(request: WireRequest, statement: Int): Unit = {
    require(request.query.size <= fields, s"a request of ${request.query.size} fields: the server takes $fields (http_max_fields)")
    // The target: "/?", the fields, and a "&" between two of them.
    var line = 1L + request.query.size
    request.query.foreach { (name, value) =>
      val (named, held) = (WireRequest.encoded(name).length, WireRequest.encoded(value).length)
      require(named <= nameBytes, s"a field's name of $named bytes in a request: the server takes $nameBytes (http_max_field_name_size)")
      require(held <= valueBytes, s"the field $name of a request travels in $held bytes: the server takes $valueBytes (http_max_field_value_size)")
      line += named + 1L + held
    }
    require(line <= lineBytes, s"a request line of $line bytes: the server takes $lineBytes (http_max_uri_size)")
    require(statement <= statementBytes, s"a statement of $statement bytes: the server takes $statementBytes (max_query_size)")
  }
}
object RequestLimits {
  /** The limits of ClickHouse 26.10.4.207 at its defaults, which are those of a server whose default profile sets
    * none of them (the managed provider's is empty). */
  val server: RequestLimits = RequestLimits(1000, 4096, 131072, 1048576, 262144, 1073741824L)
}

/** What became of a statement. `A` is what its rows were read as.
  *
  * Only an answer that names the query id the client sent with the statement says anything of the statement
  * ([[Done]], [[Refused]]): ClickHouse names it in `X-ClickHouse-Query-Id` on every such answer (observed on
  * 26.10.4.207 for every statement of the engine, the design's experiment 20), and an intermediary that answers by
  * itself, or with the answer to another statement, does not. One that copies the id into an answer of its own is
  * believed. */
enum Answer[+A] {
  /** HTTP 200 that names the statement's query id, with a body that could be read: the statement ran to its end; the
    * rows of a `SELECT`. For an `INSERT` under a deduplication token it does not say whether the block was written or
    * dropped as a duplicate (design 2.2). */
  case Done(rows: Vector[A])
  /** A `CHECK` constraint refused the block (exception code 469), in an answer that names the statement's query id:
    * nothing of this statement was written. */
  case Refused(constraint: String) extends Answer[Nothing]
  /** The server answered another error. Whether the statement had an effect is not known from the answer. */
  case Failed(status: Int, exception: Option[Int]) extends Answer[Nothing]
  /** No complete answer: not sent, timed out, or the connection broke. Whether the statement ran is not known. */
  case Lost(reason: WireLost.Reason) extends Answer[Nothing]
  /** HTTP 200 that is not the server's answer to this statement (it does not name the statement's query id: an
    * intermediary's page, an empty 200 of a proxy, the answer to another statement), or whose body is not what the
    * statement returns: cut short, without a column the statement selects, with a value of another type, with rows
    * where none belong. Whether the statement ran is not known from it. */
  case Unreadable extends Answer[Nothing]
}
object Answer {
  private[clickhouse] val ViolatedConstraint = "469"
  private val Constraint = "Constraint `([^`]+)` for table".r.unanchored

  /** Reads a wire answer to the statement sent under the query id `asked`; `rows` reads the body of a 200. A refusal is
    * told by the exception code and the constraint's name in the text; a 200 that carries an exception code is a
    * failure (the server reports an error after its headers that way); a 200 whose body `rows` cannot read is
    * [[Unreadable]]. An answer that does not name `asked` is not the server's answer to this statement: a 200 so is
    * [[Unreadable]], a refusal so a failure. Total: it throws nothing of its own. */
  private[clickhouse] def of[A](answer: WireAnswer, asked: String)(rows: String => Vector[A]): Answer[A] = {
    def text: String = new String(answer.body, StandardCharsets.UTF_8)
    val own = answer.queryId.contains(asked)
    (answer.status, answer.exceptionCode) match {
      case (200, None) if !own => Unreadable
      case (200, None) => try Done(rows(text)) catch { case _: UnreadableAnswer => Unreadable }
      case (_, Some(ViolatedConstraint)) => text match {
        case Constraint(name) if own => Refused(name)
        case _ => Failed(answer.status, Some(ViolatedConstraint.toInt))
      }
      case (status, code) => Failed(status, code.flatMap(_.toIntOption))
    }
  }
}

/** A 200 answer, or a row of one, is not what the statement returns. Thrown by the readers of a [[Record]]; where the
  * engine reads rows (its own statements, and the decoder of a snapshot statement) it never reaches a caller: the
  * statement then has no answer. */
final class UnreadableAnswer private[clickhouse] (what: String) extends RuntimeException(what)

/** One row of a `JSONEachRow` answer. The readers are exact: a column that is absent or of another type is never a
  * default but an [[UnreadableAnswer]]. 64-bit integers are read whether the server writes them as numbers or as
  * strings.
  */
final class Record private (fields: JsonObject) {
  private var open = true
  /** After the decoder of a snapshot statement returned, its record is not read any more. */
  private[clickhouse] def close(): Unit = open = false
  private def field(name: String): Json = {
    if (!open) throw new IllegalStateException("a record is read inside its decoder")
    fields(name).getOrElse(throw new UnreadableAnswer(s"column $name is absent from the answer"))
  }
  def text(name: String): String = field(name).asString.getOrElse(wrong(name))
  def whole(name: String): Long = {
    val value = field(name)
    value.asNumber.flatMap(_.toLong).orElse(value.asString.flatMap(_.toLongOption)).getOrElse(wrong(name))
  }
  def texts(name: String): Vector[String] = field(name).asArray.flatMap(items => {
    val strings = items.flatMap(_.asString)
    Option.when(strings.size == items.size)(strings)
  }).getOrElse(wrong(name))
  /** An array of arrays of text, each read as [[texts]] reads one. */
  def textArrays(name: String): Vector[Vector[String]] = field(name).asArray.flatMap(arrays => {
    val read = arrays.flatMap(_.asArray.flatMap(items => { val strings = items.flatMap(_.asString); Option.when(strings.size == items.size)(strings) }))
    Option.when(read.size == arrays.size)(read)
  }).getOrElse(wrong(name))
  def decimals(name: String): Vector[Float] = field(name).asArray.flatMap(items => {
    val numbers = items.flatMap(_.asNumber.map(_.toFloat))
    Option.when(numbers.size == items.size)(numbers)
  }).getOrElse(wrong(name))
  /** An array of integers, each read as [[whole]] reads one. */
  def wholes(name: String): Vector[Long] = field(name).asArray.flatMap(items => {
    val numbers = items.flatMap(item => item.asNumber.flatMap(_.toLong).orElse(item.asString.flatMap(_.toLongOption)))
    Option.when(numbers.size == items.size)(numbers)
  }).getOrElse(wrong(name))
  /** A decimal number, also one the server writes as a string or as an integer. */
  def decimal(name: String): BigDecimal = {
    val value = field(name)
    value.asNumber.flatMap(_.toBigDecimal).orElse(value.asString.flatMap(text => scala.util.Try(BigDecimal(text)).toOption)).getOrElse(wrong(name))
  }
  private def wrong(name: String): Nothing = throw new UnreadableAnswer(s"column $name has another type in the answer")
}
object Record {
  private[clickhouse] def lines(text: String): Vector[Record] =
    text.linesIterator.filter(_.nonEmpty).map { line =>
      io.circe.parser.parse(line).toOption.flatMap(_.asObject).map(new Record(_)).getOrElse(throw new UnreadableAnswer("the answer is not JSONEachRow"))
    }.toVector
}

/** ClickHouse's HTTP interface, one statement per request, no session and no state between statements.
  *
  * Every statement runs in `database` with `wait_end_of_query = 1` (the status then tells whether it failed, also for an
  * error late in a `SELECT`: design 2.8, observed on 26.10.4.207), `max_execution_time` and `async_insert = 0` (2.1).
  * The client sends a statement once and never repeats it; what to do after a lost answer is the caller's decision.
  * It is total: whatever the wire returns becomes an [[Answer]], also a 200 that cannot be read.
  *
  * No profile of the user and no session of the server decides what a statement answers. A statement that reaches a
  * limit fails: every overflow mode is set to `throw`, so that a limit is never a 200 with a part of the result
  * ([[ClickHouseClient.OverflowModes]]). And a statement is answered as it is written: the settings by which the
  * server would run it later, answer it from an earlier one, or shape its result otherwise travel with it
  * ([[ClickHouseClient.AsWritten]]).
  *
  * Every statement travels under a query id of its own (`ids`: a fresh one at each call, never one of a statement that
  * may still run), and only an answer that names it counts as the server's answer to the statement ([[Answer]]).
  *
  * A statement whose request the server would not take (`requests`: [[RequestLimits]], the server's own unless a suite
  * gives others) is not sent: [[command]] and [[rows]] throw an `IllegalArgumentException` that names the limit, as
  * they do for a statement that is malformed. Every statement passes this one place, the engine's own and an
  * adapter's alike. Of the engine's own statements only a unit's reads depend on what a caller passes: the request
  * of a commit, of a staged `INSERT` and of a registration has a line that no caller changes, and its rows are the
  * body, which none of these limits is on.
  */
final class ClickHouseClient(wire: Wire, database: String, limits: StatementLimits, ids: () => String, private[clickhouse] val requests: RequestLimits = RequestLimits.server) {
  require(database.matches(Endpoint.Identifier), "invalid database name")
  limits.validate()
  private val common = ClickHouseClient.every(database, limits)

  /** The most a statement's own bound may be: how long the server lets every statement of this client run
    * (`max_execution_time`), and the client's wait for an answer less the margin for the server's end of the statement
    * to arrive ([[StatementLimits.AnswerMargin]]). Nothing, for a client that waits no longer than the margin. */
  private[clickhouse] def bound: FiniteDuration = limits.serverSeconds.seconds.min(limits.deadline - StatementLimits.AnswerMargin).max(Duration.Zero)

  /** A statement that returns no rows (an `INSERT`, a `CREATE`): [[Answer.Done]] only for a 200 with an empty body. */
  def command(statement: Statement): Answer[Nothing] = command(statement, limits.deadline)
  /** `within` replaces the client's deadline for this statement. */
  def command(statement: Statement, within: FiniteDuration): Answer[Nothing] =
    send(statement, within)(text => if (text.isEmpty) Vector.empty else throw new UnreadableAnswer("rows where none belong"))

  /** A `SELECT … FORMAT JSONEachRow` whose rows `decode` reads: [[Answer.Done]] only if every row could be read. A
    * [[Record]] is read inside `decode`: what `decode` throws besides [[UnreadableAnswer]] is passed on. */
  def rows[A](statement: Statement)(decode: Record => A): Answer[A] = rows(statement, limits.deadline)(decode)
  /** `within` replaces the client's deadline for this statement. */
  def rows[A](statement: Statement, within: FiniteDuration)(decode: Record => A): Answer[A] = send(statement, within)(Record.lines(_).map(decode))

  /** @throws IllegalArgumentException when the server would refuse the statement's request ([[RequestLimits]]): it is
    *   not sent */
  private def send[A](statement: Statement, within: FiniteDuration)(read: String => Vector[A]): Answer[A] = {
    val id = ids()
    // What the server would refuse is not sent: the caller asked too much, and is told so by the limit's name.
    requests.admit(statement)
    val request = ClickHouseClient.request(common, statement, id, within)
    requests.admit(request, statement.payload match {
      case Payload.Alone => request.body.length
      case _ => statement.text.getBytes(StandardCharsets.UTF_8).length
    })
    val answer = try wire.send(request) catch { case lost: WireLost => return Answer.Lost(lost.reason) }
    Answer.of(answer, id)(read)
  }
}
object ClickHouseClient {
  /** What travels with every statement of a client: its database, its bounds, and the settings that no profile of the
    * server may decide. */
  private def every(database: String, limits: StatementLimits): List[(String, String)] =
    List("database" -> database, "wait_end_of_query" -> "1", "max_execution_time" -> limits.serverSeconds.toString, "async_insert" -> "0") ++ OverflowModes.map(_ -> "throw") ++ AsWritten

  /** The request of a statement sent under the query id `id`: in its line the id, `common`, the statement's own settings
    * and its parameters, and beside rows or external data the statement itself and each table's structure and format. */
  private def request(common: List[(String, String)], statement: Statement, id: String, within: FiniteDuration): WireRequest = {
    // A setting that the statement sends itself (its own time bound) is not sent a second time with every statement's.
    val shared = if (statement.settings.exists((name, _) => Bound == name)) common.filterNot(_._1 == Bound) else common
    val query = ("query_id" -> id) :: shared ++ statement.settings ++ statement.parameters.map((name, value) => ("param_" + name, Parameter.encode(value)))
    statement.payload match {
      case Payload.Alone => WireRequest(query, statement.text.getBytes(StandardCharsets.UTF_8), None, within)
      case Payload.Rows(lines) => WireRequest(("query" -> statement.text) :: query, lines, None, within)
      case Payload.Tables(tables) =>
        require(tables.nonEmpty && tables.forall(_.name.matches(Endpoint.Identifier)), "invalid external table")
        val parts = tables.map { table =>
          s"--$Boundary\r\nContent-Disposition: form-data; name=\"${table.name}\"; filename=\"${table.name}\"\r\n\r\n".getBytes(StandardCharsets.UTF_8) ++
            table.lines ++ "\r\n".getBytes(StandardCharsets.UTF_8)
        }
        val body = parts.reduce(_ ++ _) ++ s"--$Boundary--\r\n".getBytes(StandardCharsets.UTF_8)
        val named = tables.flatMap(table => List(table.name + "_structure" -> table.structure, table.name + "_format" -> "JSONEachRow"))
        WireRequest(("query" -> statement.text) :: named ++ query, body, Some("multipart/form-data; boundary=" + Boundary), within)
    }
  }

  /** The fields of the line of a statement's request, whichever client sends it: the number the server's limit is on
    * ([[RequestLimits.fields]]), counted on the request itself. */
  private[clickhouse] def fields(statement: Statement): Int = request(every("database", StatementLimits(1, 1.second)), statement, "", 1.second).query.size

  /** The settings that say what happens at a limit. With `break` (or `any`) the server stops there and answers 200 with
    * what it has: a result cut short or empty, which would read as a smaller state. Sent as `throw` with every statement. */
  val OverflowModes: List[String] = List("timeout_overflow_mode", "timeout_overflow_mode_leaf", "read_overflow_mode", "read_overflow_mode_leaf",
    "result_overflow_mode", "group_by_overflow_mode", "sort_overflow_mode", "set_overflow_mode", "join_overflow_mode", "transfer_overflow_mode",
    "distinct_overflow_mode")
  /** The settings by which a profile of the user or a session of the server would make the server answer a statement
    * otherwise than the statement is written, each at the value the engine's statements are written for. Sent with
    * every statement: the statement's value holds, not the profile's. Each of them changed a 200 answer to one of the
    * engine's statements on 26.10.4.207 (the design's experiment 21, which tried every setting of `system.settings`):
    * an answer taken from an earlier statement (`use_query_cache`) or given before the statement ran
    * (`run_query_in_background`); another header where the query id belongs (`http_response_headers`); another format,
    * framing or encoding of the body, or of the rows of an `INSERT`; no row where an aggregate over nothing has one, or
    * a `NULL` in it; rows left out, reordered, replaced or multiplied; `Nullable` columns in a table the engine
    * creates. `filter` is of their kind and is not here: a request cannot replace a profile's (README, "What remains"). */
  val AsWritten: List[(String, String)] = List(
    "use_query_cache" -> "0", "run_query_in_background" -> "0", "http_response_headers" -> "{}",
    "format" -> "", "input_format" -> "", "output_format" -> "", "output_format_json_array_of_rows" -> "0", "framing_output_format" -> "None", "compression" -> "",
    "empty_result_for_aggregation_by_empty_set" -> "0", "aggregate_functions_null_for_empty" -> "0",
    "limit" -> "0", "offset" -> "0", "order" -> "", "sort" -> "", "select" -> "", "additional_result_filter" -> "", "additional_table_filters" -> "{}",
    "implicit_table_at_top_level" -> "", "data_type_default_nullable" -> "0")
  /** The one setting of every statement that a statement may send with a value of its own. */
  private val Bound = "max_execution_time"
  /** `JSONEachRow` lines hold no raw line break, so a line break followed by this boundary cannot occur in them. */
  private val Boundary = "ponygirls-clickhouse-external-data"
}
