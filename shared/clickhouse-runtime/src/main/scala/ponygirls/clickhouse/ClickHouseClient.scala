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

/** Whether a statement's text takes a parameter by a substitution, `{name:Type}`: what a parameter is in a
  * statement. The name by itself is none: in a literal, as an alias, in a comment it is a text of the statement's
  * own, and so is the whole spelling of a substitution there.
  *
  * The text is read as the server's lexer was observed to read it (26.10.4.207; probes `p03` and `p04` of X9-2's
  * repair round, a statement for each rule). A substitution is an opening brace, the name and a colon, with
  * whitespace and comments between them, which the server takes there: line ends, a no-break space, a zero-width
  * space, a byte order mark, comments of every kind. It is none inside what holds a text of the statement's own:
  *  - a string literal `'…'` and a quoted identifier `"…"` or `` `…` ``, in each of which a backslash keeps the next
  *    character and a doubled quote goes on; the same between Unicode quotes, `‘…’` and `“…”`, which have no such
  *    escapes;
  *  - a comment: `--`, `//`, `# ` and `#!` to the end of the line (a line feed; a carriage return ends none), and
  *    `/* … */`, which nests;
  *  - a heredoc, `$tag$ … $tag$` with a tag of word characters or none, where a token begins with the dollar sign
  *    and the same tag follows later; a dollar sign inside a word begins none.
  *
  * Where the reading here could differ from the server's, it errs to "takes": a character that is not ASCII counts
  * as whitespace between the brace, the name and the colon, and a text that spells the substitution and has a
  * literal, a quoted identifier or a comment without an end (which the server refuses as a statement) takes it. */
private[clickhouse] object Substitutions {
  private def word(char: Char): Boolean = (char >= 'a' && char <= 'z') || (char >= 'A' && char <= 'Z') || (char >= '0' && char <= '9') || char == '_'
  /** After the quoted text that begins at `from` with `quote`; -1 where it does not end. */
  private def quoted(text: String, from: Int, quote: Char): Int = {
    var at = from + 1
    while (at < text.length) {
      val char = text.charAt(at)
      if (char == '\\') at += 2
      else if (char != quote) at += 1
      else if (at + 1 < text.length && text.charAt(at + 1) == quote) at += 2
      else return at + 1
    }
    -1
  }
  /** After the comment that begins at `from`; `from` where none begins there; -1 where one begins and does not end. */
  private def comment(text: String, from: Int): Int = {
    def line: Int = { val end = text.indexOf('\n', from); if (end < 0) text.length else end + 1 }
    if (text.startsWith("--", from) || text.startsWith("//", from) || text.startsWith("# ", from) || text.startsWith("#!", from)) line
    else if (text.startsWith("/*", from)) {
      var (at, depth) = (from + 2, 1)
      while (depth > 0) {
        if (at + 1 >= text.length) return -1
        if (text.startsWith("*/", at)) { depth -= 1; at += 2 }
        else if (text.startsWith("/*", at)) { depth += 1; at += 2 }
        else at += 1
      }
      at
    }
    else from
  }
  /** After the whitespace and the comments from `from` on; -1 where a comment does not end. */
  private def gap(text: String, from: Int): Int = {
    var at = from
    while (at < text.length) {
      val char = text.charAt(at)
      if (char.isWhitespace || char > 127) at += 1
      else {
        val after = comment(text, at)
        if (after < 0) return -1
        if (after == at) return at
        at = after
      }
    }
    at
  }
  /** Whether a substitution of one of `names` is spelled from the brace at `at` on: the brace, the name, a colon,
    * with whitespace and comments between them. A comment without an end there counts as spelled. */
  private def spelled(text: String, at: Int, names: Set[String]): Boolean = {
    val name = gap(text, at + 1)
    name < 0 || {
      var end = name
      while (end < text.length && (word(text.charAt(end)) || text.charAt(end) == '$')) end += 1
      names(text.substring(name, end)) && {
        val colon = gap(text, end)
        colon < 0 || (colon < text.length && text.charAt(colon) == ':')
      }
    }
  }
  /** Whether `text` takes one of `names` by a substitution. Three questions, each asked only of a text that the one
    * before did not clear: whether a name stands in the text at all; whether a substitution of one is spelled
    * anywhere in it, also inside a literal or a comment; and whether such a spelling stands outside everything
    * that holds a text of the statement's own. So a text that only holds a name, as a literal or an alias does, is
    * never read for its literals and comments, and takes nothing whatever else it holds. */
  def takes(text: String, names: Set[String]): Boolean =
    names.exists(text.contains) && text.indices.exists(at => text.charAt(at) == '{' && spelled(text, at, names)) && outside(text, names)
  /** Whether a substitution of one of `names` is spelled outside every literal, quoted identifier, comment and
    * heredoc of `text`; true as well where one of those does not end, and the text cannot be read to its end. */
  private def outside(text: String, names: Set[String]): Boolean = {
    var at = 0
    while (at < text.length) {
      val char = text.charAt(at)
      if (char == '\'' || char == '"' || char == '`') {
        at = quoted(text, at, char)
        if (at < 0) return true
      }
      else if (char == '\u2018' || char == '\u201c') {
        val end = text.indexOf(if (char == '\u2018') '\u2019' else '\u201d', at + 1)
        if (end < 0) return true
        at = end + 1
      }
      else if (char == '{') {
        if (spelled(text, at, names)) return true
        at += 1
      }
      else if (char == '$') {
        // A token that begins with a dollar sign: a heredoc where a tag of word characters ends in a second one
        // and the same tag follows; else a word.
        var tag = at + 1
        while (tag < text.length && word(text.charAt(tag))) tag += 1
        val opening = if (tag < text.length && text.charAt(tag) == '$') text.substring(at, tag + 1) else ""
        val closing = if (opening.isEmpty) -1 else text.indexOf(opening, tag + 1)
        if (closing >= 0) at = closing + opening.length
        else { at += 1; while (at < text.length && (word(text.charAt(at)) || text.charAt(at) == '$')) at += 1 }
      }
      else if (word(char)) { at += 1; while (at < text.length && (word(text.charAt(at)) || text.charAt(at) == '$')) at += 1 }
      else {
        val after = comment(text, at)
        if (after < 0) return true
        at = if (after == at) at + 1 else after
      }
    }
    false
  }
}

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
  * believed. The same holds for the two exception codes by which a read's unit ends ([[Answer.Verdicts]]): a
  * [[Failed]] carries one of them only for an answer that names the statement's query id. */
enum Answer[+A] {
  /** HTTP 200 that names the statement's query id, with a body that could be read: the statement ran to its end; the
    * rows of a `SELECT`. For an `INSERT` under a deduplication token it does not say whether the block was written or
    * dropped as a duplicate (design 2.2). */
  case Done(rows: Vector[A])
  /** A `CHECK` constraint refused the block (exception code 469), in an answer that names the statement's query id:
    * nothing of this statement was written. */
  case Refused(constraint: String) extends Answer[Nothing]
  /** The server answered another error. Whether the statement had an effect is not known from the answer.
    * `exception`: the server's exception code, for whoever reads the failure; one of [[Answer.Verdicts]] only in an
    * answer that names the statement's query id. */
  case Failed(status: Int, exception: Option[Int]) extends Answer[Nothing]
  /** No complete answer: not sent, timed out, or the connection broke. Whether the statement ran is not known. */
  case Lost(reason: WireLost.Reason) extends Answer[Nothing]
  /** The server refused the statement by one of the engine's own two checks of its snapshot: the snapshot's deadline
    * has passed, or a collection pass has recorded a floor above the snapshot's head. Nothing of the statement was
    * answered, and its unit is too old to go on.
    *
    * It is told of one answer only: the one that names the statement's query id, carries the exception code of
    * `throwIf`, and whose text begins with the message of a check that this statement carries, as the client made
    * that message for this sending ([[Statements.refusals]]: the check's word and a mark that the client draws for
    * the sending). The message is matched whole, where the server writes the message of a `throwIf`, at the head
    * of the error's text, up to the server's own frame after it ([[Answer.begins]], with the two continuations
    * that no head of a text tells from it). Every other error under that code is a `throwIf` of the statement's
    * own, an adapter's, and is [[Failed]]: an error of that statement on a snapshot that nothing need be wrong
    * with, whatever its message says.
    *
    * The mark is kept from a statement of an adapter's by its being a parameter that the adapter's text cannot
    * take ([[SnapshotQuery]], [[Substitutions]]), and by nothing else. It is not kept from a statement that is
    * written to fetch it: the server's list of running statements shows a statement's text with the values of its
    * parameters put in, and a statement that reads its own text there (`system.processes`), sent by a user that
    * may read that table, throws the engine's message as its own and is told the snapshot's refusal (observed,
    * probe `p03`). A grant closes that, not the engine: the managed provider's key users are refused the table.
    * (The code alone was taken for the refusal, and
    * then the words of the engine's checks wherever the text held them: `SELECT throwIf(count() = 0, 'missing
    * document') …` at a live head ended its unit `unit-too-long`, and after that
    * `throwIf(count() = 0, 'snapshot-collected: missing document')` still did, with the floor not asked. The
    * reviews of the combined tree.) */
  case Expired extends Answer[Nothing]
  /** HTTP 200 that is not the server's answer to this statement (it does not name the statement's query id: an
    * intermediary's page, an empty 200 of a proxy, the answer to another statement), or whose body is not what the
    * statement returns: cut short, without a column the statement selects, with a value of another type, with rows
    * where none belong. Whether the statement ran is not known from it. */
  case Unreadable extends Answer[Nothing]
  /** HTTP 200 that names the statement's query id, with a body longer than the bound the statement was sent with for
    * its answer ([[ClickHouseClient.bounded]]): the statement ran to its end, and what it returns is more than its
    * reader allows it. The body was not read. Only a statement with a bound of its own is answered so; what it
    * means is its reader's to say (a table that is not the engine's, [[TableCheck]]; a floor row of another layout,
    * [[Floor]]). */
  case Beyond extends Answer[Nothing]
}
object Answer {
  private[clickhouse] val ViolatedConstraint = "469"
  private val Constraint = "Constraint `([^`]+)` for table".r.unanchored
  /** How the server begins the text of an error of `throwIf`: the code, then the function's message (26.10.4.207:
    * `Code: 395. DB::Exception: <message>: while executing 'FUNCTION throwIf(…)'. (FUNCTION_THROW_IF_VALUE_IS_NON_ZERO)`;
    * the message is the constant the statement gave, byte for byte). */
  private val Thrown = s"Code: ${Statements.Expired}. DB::Exception: "
  /** How the server goes on after the message of a `throwIf`: with the place where it was thrown (26.10.4.207,
    * probe `p03` of X9-2's repair round). The end of the message as the server frames it. */
  private val Framed = ": while executing 'FUNCTION throwIf("
  /** Whether the server's text of an error begins with `message` as the message of a `throwIf`: at the head of the
    * text, then `message` whole, then the server's own frame ([[Framed]]). A text that holds the message elsewhere
    * is another's, and so is a longer message that begins with it and goes on with a space, a colon or any other
    * text: the frame does not follow the message there.
    *
    * What this cannot tell, exactly, and takes for `message`: a message that is `message` and a full stop, since
    * the server removes a message's last full stop before its frame (`M.` reads `M: while executing …`); and a
    * message that is `message` and then the words of the frame itself. No reading of the head of a text tells
    * these, and the rest of the server's text is the server's abbreviation of the statement, which cannot be held
    * to the message either (it cuts a long constant short with `...`). Each of them needs the message, mark and
    * all, before the statement is sent. */
  private def begins(text: String, message: String): Boolean = text.startsWith(Thrown + message + Framed)
  /** The exception codes that can be the server's verdict on a read's unit: the code of the engine's refusal of a
    * snapshot ([[Statements.Expired]]; the refusal itself is [[Expired]], told by its text as well), and a
    * statement's end at its time bound ([[Statements.TimedOut]]), which a read with a bound of its own is told as
    * its unit's end. Each can end a unit `unit-too-long`, so each is told only by the server's answer to the
    * statement: an answer under another
    * statement's query id, or under none, is a failure without a code, whatever code it carries. (The code was
    * told of any answer: the answer of an expired read that an intermediary returned to a read of a key, a page of
    * the chain or the floor's statement at a live head ended that unit as too old. The second review of slice X8,
    * its third round.) Any other code is told as the answer carries it: it classifies nothing, and says to whoever
    * reads the failure what the server, or something before it, answered. */
  private[clickhouse] val Verdicts: Set[Int] = Set(Statements.Expired, Statements.TimedOut)

  /** Reads a wire answer to the statement sent under the query id `asked`; `rows` reads the body of a 200. A refusal is
    * told by the exception code and the constraint's name in the text; a 200 that carries an exception code is a
    * failure (the server reports an error after its headers that way); a 200 whose body `rows` cannot read is
    * [[Unreadable]]. An answer that does not name `asked` is not the server's answer to this statement: a 200 so is
    * [[Unreadable]], a refusal so a failure, and a code that would end a unit ([[Verdicts]]) is not told of it.
    * `refusals`: the messages of the engine's checks as this sending of the statement carried them; none for a
    * statement that carries no check, of which [[Expired]] is then never told.
    * Total: it throws nothing of its own. */
  private[clickhouse] def of[A](answer: WireAnswer, asked: String, refusals: List[String] = Nil)(rows: String => Vector[A]): Answer[A] = {
    def text: String = new String(answer.body, StandardCharsets.UTF_8)
    val own = answer.queryId.contains(asked)
    (answer.status, answer.exceptionCode) match {
      case (200, None) if !own => Unreadable
      case (200, None) if answer.beyond => Beyond
      case (200, None) => try Done(rows(text)) catch { case _: UnreadableAnswer => Unreadable }
      case (_, Some(ViolatedConstraint)) => text match {
        case Constraint(name) if own => Refused(name)
        case _ => Failed(answer.status, Some(ViolatedConstraint.toInt))
      }
      case (_, Some(code)) if own && code == Statements.Expired.toString && refusals.exists(begins(text, _)) => Expired
      case (status, code) => Failed(status, code.flatMap(_.toIntOption).filter(code => own || !Verdicts(code)))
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
  * A statement that carries a check of the engine's own of its snapshot ([[Statements.Refusals]]) is given the
  * message of that check at each sending: the check's word and a mark drawn for the sending (`marks`: one that
  * nothing can know before it is drawn; 122 random bits unless a suite gives its own). The message travels as a
  * parameter of the request and is in no text that anyone wrote, and only an error that begins with it is the
  * engine's refusal ([[Answer.Expired]], which says what that match is and is not). The mark is not the query id:
  * a statement can ask the server for that (`currentQueryID()` is a constant to `throwIf`; observed, probe `p02`
  * of X9-2). Whether a statement carries a check is read from its text as the server reads it: by a
  * substitution of the check's parameter ([[Substitutions]]), not by the name standing somewhere in it.
  *
  * A statement whose request the server would not take (`requests`: [[RequestLimits]], the server's own unless a suite
  * gives others) is not sent: [[command]] and [[rows]] throw an `IllegalArgumentException` that names the limit, as
  * they do for a statement that is malformed. Every statement passes this one place, the engine's own and an
  * adapter's alike. Of the engine's own statements only a unit's reads depend on what a caller passes: the request
  * of a commit, of a staged `INSERT` and of a registration has a line that no caller changes, and its rows are the
  * body, which none of these limits is on.
  */
final class ClickHouseClient(wire: Wire, database: String, limits: StatementLimits, ids: () => String, private[clickhouse] val requests: RequestLimits = RequestLimits.server,
  private[clickhouse] val answers: Long = EngineConfig.ProductionAnswerBytes, marks: () => String = ClickHouseClient.Marks) {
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
  def command(statement: Statement, within: FiniteDuration): Answer[Nothing] = prepared(statement, within).send()
  /** A [[command]] in its two steps, for a sender that has something to ask between them (a writer asks whether its
    * engine's fault is raised: [[Writer]]). This is the first: everything that prepares the request, which is its
    * query id, its line and the server's limits held against it. Nothing is sent by it. The second is
    * [[ClickHouseClient.Prepared.send]], which hands the request to the wire and prepares nothing.
    * @throws IllegalArgumentException when the server would refuse the statement's request ([[RequestLimits]]) */
  private[clickhouse] def prepared(statement: Statement, within: FiniteDuration): ClickHouseClient.Prepared[Nothing] =
    prepare(statement, within)(text => if (text.isEmpty) Vector.empty else throw new UnreadableAnswer("rows where none belong"))

  /** A `SELECT … FORMAT JSONEachRow` whose rows `decode` reads: [[Answer.Done]] only if every row could be read. A
    * [[Record]] is read inside `decode`: what `decode` throws besides [[UnreadableAnswer]] is passed on. */
  def rows[A](statement: Statement)(decode: Record => A): Answer[A] = rows(statement, limits.deadline)(decode)
  /** `within` replaces the client's deadline for this statement. */
  def rows[A](statement: Statement, within: FiniteDuration)(decode: Record => A): Answer[A] = send(statement, within)(Record.lines(_).map(decode))

  /** A read of the engine's own of which the engine knows how long the answer can be: the definitions of its tables,
    * the recorded floor. `most` bytes of the answer's body are read for it, whatever the wire's bound for an answer
    * is: that bound is for rows of data ([[EngineConfig.maxAnswerBytes]]), and a store whose data is read in small
    * answers is still one whose tables the engine has to read. A longer body is not read, and a 200 with one that
    * names the statement's query id is [[Answer.Beyond]]: the statement's answer, which is not what the engine
    * expects of the store, and no failure of the server or of the way to it. */
  /** The same helper serves the reads of the protocol itself, whose answers the engine bounds by their form
    * ([[Statements.OneRowAnswer]], [[Statements.SlotAnswer]], [[Statements.pageAnswer]]), and the first statement of
    * a read that the floor's statement follows, which is held to `answers`, the engine's bound for an answer's rows
    * ([[EngineConfig.maxAnswerBytes]]), so that a longer one is told as [[Answer.Beyond]] and not as a lost answer
    * ([[Reads]]). */
  def bounded[A](statement: Statement, most: Long, within: FiniteDuration = limits.deadline)(decode: Record => A): Answer[A] = {
    require(most > 0, "invalid answer bound")
    send(statement, within, Some(most))(Record.lines(_).map(decode))
  }

  /** @throws IllegalArgumentException when the server would refuse the statement's request ([[RequestLimits]]): it is
    *   not sent */
  private def send[A](statement: Statement, within: FiniteDuration, most: Option[Long] = None)(read: String => Vector[A]): Answer[A] = prepare(statement, within, most)(read).send()

  /** The request of a statement, built and held against the server's limits; handed to the wire by the `send` of
    * what this returns, and not before.
    * @throws IllegalArgumentException when the server would refuse the statement's request ([[RequestLimits]]) */
  private def prepare[A](statement: Statement, within: FiniteDuration, most: Option[Long] = None)(read: String => Vector[A]): ClickHouseClient.Prepared[A] = {
    val id = ids()
    // The engine's checks that the statement carries, each with its message for this sending: a parameter of the
    // request, and what alone the answer may be refused by.
    val refusals = Statements.refusals(statement, marks)
    val sent = ClickHouseClient.marked(statement, refusals)
    // What the server would refuse is not sent: the caller asked too much, and is told so by the limit's name.
    requests.admit(sent)
    val request = ClickHouseClient.request(common, sent, id, within).copy(most = most)
    requests.admit(request, sent.payload match {
      case Payload.Alone => request.body.length
      case _ => sent.text.getBytes(StandardCharsets.UTF_8).length
    })
    new ClickHouseClient.Prepared[A] {
      private var handed = false
      def send(): Answer[A] = {
        if (handed) throw new IllegalStateException("a statement is sent once")
        handed = true
        val answer = try wire.send(request) catch { case lost: WireLost => return Answer.Lost(lost.reason) }
        Answer.of(answer, id, refusals.map(_._2))(read)
      }
    }
  }
}
object ClickHouseClient {
  /** A statement whose request is built and has not been handed to the wire ([[ClickHouseClient.prepared]]). */
  private[clickhouse] trait Prepared[+A] {
    /** Hands the request to the wire and reads the answer to it: between this call and the wire's `send` nothing is
      * prepared, so what its sender asked just before it was asked after everything that prepares the request.
      * Once: the client sends a statement once, and a second call is refused with an `IllegalStateException`. */
    def send(): Answer[A]
  }
  /** The marks of a client's sendings ([[Answer.Expired]]): each drawn at random, so that no text written before
    * the sending holds it. */
  private[clickhouse] val Marks: () => String = () => java.util.UUID.randomUUID().toString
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

  /** The statement as one sending carries it: the message of each check of the engine's own that it names
    * (`refusals`, [[Statements.refusals]]) is one parameter more, after its own. */
  private def marked(statement: Statement, refusals: List[(String, String)]): Statement =
    if (refusals.isEmpty) statement else statement.copy(parameters = statement.parameters ++ refusals.map((name, message) => name -> Parameter.Text(message)))

  /** The fields of the line of a statement's request, whichever client sends it: the number the server's limit is on
    * ([[RequestLimits.fields]]), counted on the request itself as a sending carries it, the messages of the engine's
    * checks among its parameters. */
  private[clickhouse] def fields(statement: Statement): Int =
    request(every("database", StatementLimits(1, 1.second)), marked(statement, Statements.refusals(statement, () => "")), "", 1.second).query.size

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
