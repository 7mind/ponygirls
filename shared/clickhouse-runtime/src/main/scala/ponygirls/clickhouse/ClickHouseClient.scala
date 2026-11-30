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
  /** Rows the statement reads as the table `name` (external data: a unit's own writes, design 5.5), `JSONEachRow` with
    * the given column structure. */
  case Table(name: String, structure: String, lines: Array[Byte])
}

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

/** What became of a statement. */
enum Answer {
  /** HTTP 200: the statement ran to its end; the rows of a `SELECT`. For an `INSERT` under a deduplication token it does
    * not say whether the block was written or dropped as a duplicate (design 2.2). */
  case Done(rows: Vector[Record])
  /** A `CHECK` constraint refused the block (exception code 469): nothing of this statement was written. */
  case Refused(constraint: String)
  /** The server answered another error. Whether the statement had an effect is not known from the answer. */
  case Failed(status: Int, exception: Option[Int])
  /** No complete answer: not sent, timed out, or the connection broke. Whether the statement ran is not known. */
  case Lost(reason: WireLost.Reason)
}
object Answer {
  private[clickhouse] val ViolatedConstraint = "469"
  private val Constraint = "Constraint `([^`]+)` for table".r.unanchored

  /** Reads a wire answer. A refusal is told by the exception code and the constraint's name in the text; a 200 that
    * carries an exception code is a failure (the server reports an error after its headers that way). */
  def of(answer: WireAnswer): Answer = {
    def text: String = new String(answer.body, StandardCharsets.UTF_8)
    (answer.status, answer.exceptionCode) match {
      case (200, None) => Done(Record.lines(text))
      case (_, Some(ViolatedConstraint)) => text match {
        case Constraint(name) => Refused(name)
        case _ => Failed(answer.status, Some(ViolatedConstraint.toInt))
      }
      case (status, code) => Failed(status, code.flatMap(_.toIntOption))
    }
  }
}

/** One row of a `JSONEachRow` answer. The readers are exact: a column that is absent or of another type is a fault of
  * the statement, never a default. 64-bit integers are read whether the server writes them as numbers or as strings.
  */
final class Record private (fields: JsonObject) {
  private def field(name: String): Json = fields(name).getOrElse(throw new IllegalStateException(s"column $name is absent from the answer"))
  def text(name: String): String = field(name).asString.getOrElse(wrong(name))
  def whole(name: String): Long = {
    val value = field(name)
    value.asNumber.flatMap(_.toLong).orElse(value.asString.flatMap(_.toLongOption)).getOrElse(wrong(name))
  }
  def texts(name: String): Vector[String] = field(name).asArray.flatMap(items => {
    val strings = items.flatMap(_.asString)
    Option.when(strings.size == items.size)(strings)
  }).getOrElse(wrong(name))
  def decimals(name: String): Vector[Float] = field(name).asArray.flatMap(items => {
    val numbers = items.flatMap(_.asNumber.map(_.toFloat))
    Option.when(numbers.size == items.size)(numbers)
  }).getOrElse(wrong(name))
  private def wrong(name: String): Nothing = throw new IllegalStateException(s"column $name has another type in the answer")
}
object Record {
  private[clickhouse] def lines(text: String): Vector[Record] =
    text.linesIterator.filter(_.nonEmpty).map { line =>
      io.circe.parser.parse(line).toOption.flatMap(_.asObject).map(new Record(_))
        .getOrElse(throw new IllegalStateException("the answer is not JSONEachRow"))
    }.toVector
}

/** ClickHouse's HTTP interface, one statement per request, no session and no state between statements.
  *
  * Every statement runs in `database` with `wait_end_of_query = 1` (the status then tells whether it failed, also for an
  * error late in a `SELECT`: design 2.8, observed on 26.10.4.207), `max_execution_time` and `async_insert = 0` (2.1).
  * The client sends a statement once and never repeats it; what to do after a lost answer is the caller's decision.
  */
final class ClickHouseClient(wire: Wire, database: String, limits: StatementLimits) {
  require(database.matches(Endpoint.Identifier), "invalid database name")
  limits.validate()
  private val common = List("database" -> database, "wait_end_of_query" -> "1", "max_execution_time" -> limits.serverSeconds.toString, "async_insert" -> "0")

  def execute(statement: Statement): Answer = execute(statement, limits.deadline)

  /** `within` replaces the client's deadline for this statement. */
  def execute(statement: Statement, within: FiniteDuration): Answer = {
    val query = common ++ statement.settings ++ statement.parameters.map((name, value) => ("param_" + name, Parameter.encode(value)))
    val request = statement.payload match {
      case Payload.Alone => WireRequest(query, statement.text.getBytes(StandardCharsets.UTF_8), None, within)
      case Payload.Rows(lines) => WireRequest(("query" -> statement.text) :: query, lines, None, within)
      case Payload.Table(name, structure, lines) =>
        val head = s"--${ClickHouseClient.Boundary}\r\nContent-Disposition: form-data; name=\"$name\"; filename=\"$name\"\r\n\r\n"
        val tail = s"\r\n--${ClickHouseClient.Boundary}--\r\n"
        val body = head.getBytes(StandardCharsets.UTF_8) ++ lines ++ tail.getBytes(StandardCharsets.UTF_8)
        val table = List("query" -> statement.text, name + "_structure" -> structure, name + "_format" -> "JSONEachRow")
        WireRequest(table ++ query, body, Some("multipart/form-data; boundary=" + ClickHouseClient.Boundary), within)
    }
    try Answer.of(wire.send(request)) catch { case lost: WireLost => Answer.Lost(lost.reason) }
  }
}
object ClickHouseClient {
  /** `JSONEachRow` lines hold no raw line break, so a line break followed by this boundary cannot occur in them. */
  private val Boundary = "ponygirls-clickhouse-external-data"
}
