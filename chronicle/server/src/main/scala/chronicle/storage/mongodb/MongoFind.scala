package chronicle.storage.mongodb

import chronicle.{Check, DomainError, MessageContextPolicy, ReadBudget}
import chronicle.api.{ContentView, ContextExcerpt, MessageContextResult, PassageSourceSpan, Span}
import com.mongodb.client.model.Filters
import io.circe.Json
import java.util.UUID
import org.bson.{BsonBoolean, BsonValue}
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored}
import scala.collection.mutable
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

/** What Find within a session and the context of a message read of a revision's messages (`MessageSearchReader`,
  * `ContextReader`), for the statements of a read's unit. Both read the pieces of the texts ([[Cut]]): Find their
  * folds, the context of a message their octets. Both read a revision below its count of messages in its epoch, so
  * what a later revision or an ingest in flight added to the epoch is no part of an answer.
  *
  * '''Find''' is statements over the folds, which the server matches by bytes: the fold of the literal occurs in a
  * piece's fold. That is the port's rule (`SessionMessageSearchPolicy.matches`): both are well-formed UTF-8, in
  * which an occurrence never begins inside a scalar, and a piece holds its slice of the fold with the bytes that
  * follow it, as many as the longest fold of a literal ([[Cut.FoldLookahead]]), so every occurrence lies whole in
  * the piece where it begins. Find has no index: it reads the folds of the revision past its cursor until its page
  * is full.
  *
  * '''The context of a message''' is computed in the process, from numbers that the server answers: whether a byte
  * of a text continues a scalar, and what a slice of a text measures. A text is stored as its octets, each byte the
  * code point of its number, so the server cuts and measures it by bytes: a byte that continues a scalar is a code
  * point from U+0080 to U+00BF, and the read budget's measure of a slice is its length and three counts.
  *
  * '''A read fetches after its charge.''' What either read returns (a locator; an excerpt) is measured by a
  * statement that answers numbers alone, by the read budget's measure of its row, charged, and fetched by later
  * statements only then. */
private[mongodb] object Find {
  private def missing: Nothing = throw DomainError("projection", "message projection missing")
  private def of(operator: String, operands: BsonValue*): BsonValue = Doc(operator -> Doc.array(operands))
  private def let(variable: String, value: BsonValue, in: BsonValue): BsonValue = Doc("$let" -> Doc("vars" -> Doc(variable -> value), "in" -> in))
  /** A text as an expression of the server takes it as it is written: one that begins with `$` would name a field. */
  private def literal(text: String): BsonValue = Doc("$literal" -> Doc.text(text))
  private def digits(number: Int): Long = number.toString.length.toLong
  /** What the locator row `{"messageId","position"}` costs beside its id and the digits of its position, and the
    * excerpt row `{"source": {"messageId","messagePosition","start","end"},"role","text"}` beside its id, its role,
    * its text and the digits of its three numbers: the braces, the keys and the separators as `ReadBudget.bytes`
    * counts them. */
  private val LocatorFrame = 29L
  private val ExcerptFrame = 88L

  /** The first `most` messages after the position `after` whose text holds the literal of the fold `needle`, in the
    * order of their positions, each with what its locator row costs a read. A statement over the pieces of the
    * revision past `after` answers a key suffix and a cost per matching piece, not the shared epoch prefix or the
    * text. Coalesce consecutive pieces as the cursor yields them. If duplicates fill the statement's limit, seek
    * past the last message found, without evaluating the rest of that message's pieces. */
  def matches(unit: ReadUnit, extent: RevisionExtent, needle: String, after: Int, most: Int, within: Option[FiniteDuration]): Vector[(Int, Long)] = {
    val holds = Filters.expr(of("$gte", of("$indexOfBytes", Doc.text("$fold"), literal(needle)), Doc.int(0)))
    // Every key inside the interval has the same ASCII source and epoch prefix. Retain both numeric components
    // so the decoder still refuses a malformed piece key.
    val key = Doc.text("$_id")
    val prefixBytes = extent.epoch.key().length + Keys.Separator.length
    val projected = Doc("_id" -> Doc.flag(false), "piece" -> of("$substrBytes", key, Doc.int(prefixBytes), Doc("$strLenBytes" -> key)), "idCost" -> Doc.int(1))
    val found = Vector.newBuilder[(Int, Long)]
    var (from, count) = (if (after >= extent.messages) extent.messages else after + 1, 0)
    while (count < most && from < extent.messages) {
      val asked = most - count
      var (rows, last) = (0, from - 1)
      Pieces.collection.in(unit).foreach(ContentRows.bounded(Query(Filters.and(Pieces.between(extent.epoch, from, extent.messages), holds)).sorted(ContentRows.ascending)
        .projected(projected).limited(asked), within)) { document =>
        val stored = Stored(Pieces.collection.name, document)
        val parts = ContentRows.parts(Pieces.collection, stored.text("piece"), 2)
        val position = ContentRows.int(Pieces.collection, parts(0))
        val _ = ContentRows.int(Pieces.collection, parts(1))
        val idCost = stored.int("idCost")
        if (position != last) {
          found += position -> (LocatorFrame + idCost + digits(position))
          count += 1
          last = position
        }
        rows += 1
      }
      from = if (rows < asked) extent.messages else last + 1
    }
    found.result()
  }
  /** The ids of the messages at `positions`, which a read has charged: one statement, by the keys of their heads. */
  def ids(unit: ReadUnit, extent: RevisionExtent, positions: Vector[Int], within: Option[FiniteDuration]): Map[Int, String] = described(unit, extent, positions, within, "id")(_.text("id"))
  /** What `read` takes of the fields `fields` of the heads at `positions`: one statement, by the heads' keys, which
    * answers those fields and nothing else of a head. `projection` when the store does not hold one of the heads. */
  private def described[A](unit: ReadUnit, extent: RevisionExtent, positions: Vector[Int], within: Option[FiniteDuration], fields: String*)(read: Stored => A): Map[Int, A] =
    if (positions.isEmpty) Map.empty else {
      val found = Heads.collection.in(unit).all(ContentRows.bounded(Query(Filters.in("_id", positions.map(Heads.key(extent.epoch, _)).asJava)).projected(ContentRows.only(fields*)), within)).map { document =>
        val stored = Stored(Heads.collection.name, document)
        Heads.position(stored.id) -> read(stored)
      }.toMap
      if (found.keySet != positions.toSet) missing
      found
    }

  /** The piece that holds the element of `asked` that is its own, by the place of its key among `keys`. */
  private def own(keys: Vector[String], asked: Vector[BsonValue]): BsonValue = of("$arrayElemAt", Doc.array(asked), of("$indexOfArray", Doc.texts(keys), Doc.text("$_id")))
  /** Of the pieces of the keys `asked`, each with what is asked of it, what `projected` answers of each: one
    * statement by the pieces' keys. `projection` when the store does not hold one of them. */
  private def pieces[A](unit: ReadUnit, asked: Vector[(String, BsonValue)], projected: BsonValue => BsonValue, within: Option[FiniteDuration])(read: Stored => A): Map[String, A] =
    if (asked.isEmpty) Map.empty else {
      val keys = asked.map(_._1)
      val found = Pieces.collection.in(unit).all(ContentRows.bounded(Query(Filters.in("_id", keys.asJava)).projected(Doc("answer" -> projected(own(keys, asked.map(_._2))))), within)).map { document =>
        val stored = Stored(Pieces.collection.name, document)
        stored.id -> read(stored)
      }.toMap
      if (found.keySet != keys.toSet) missing
      found
    }
  /** Whether the byte at each of `points` of the text of each of `messages` continues a scalar: one statement, which
    * answers a flag a point. A point is a byte offset below the size of its message's text. */
  private def continued(unit: ReadUnit, extent: RevisionExtent, messages: Vector[(SizedMessage, Set[Int])], within: Option[FiniteDuration]): Map[(Int, Int), Boolean] = {
    val asked = messages.flatMap { (message, points) =>
      points.toVector.sorted.groupBy(_ / message.step).toVector.sortBy(_._1).map((number, held) => (message, number, held.map(_ % message.step)))
    }
    val flag = let("c", of("$substrCP", Doc.text("$octets"), Doc.text("$$this"), Doc.int(1)), of("$and", of("$gte", Doc.text("$$c"), Doc.text("\u0080")), of("$lte", Doc.text("$$c"), Doc.text("\u00bf"))))
    val found = pieces(unit, asked.map((message, number, offsets) => Pieces.key(extent.epoch, message.position, number) -> Doc.array(offsets.map(Doc.int))),
      mine => Doc("$map" -> Doc("input" -> mine, "in" -> flag)), within)(_.array("answer"))
    asked.flatMap { (message, number, offsets) =>
      val flags = found(Pieces.key(extent.epoch, message.position, number))
      if (flags.size != offsets.size) ContentRows.broken(Pieces.collection, "octets")
      offsets.zip(flags).map {
        case (offset, flag: BsonBoolean) => (message.position, number * message.step + offset) -> flag.getValue
        case _ => ContentRows.broken(Pieces.collection, "octets")
      }
    }.toMap
  }
  /** The bytes `[start, end)` of the text of `message` as the parts of the pieces that hold them: each piece's key
    * with where the part begins in the piece and how many bytes it has. */
  private def parts(extent: RevisionExtent, message: SizedMessage, start: Int, end: Int): Vector[(String, Int, Int)] = if (end <= start) Vector.empty else
    (start / message.step to (end - 1) / message.step).toVector.map { number =>
      val first = number.toLong * message.step
      val from = math.max(start.toLong, first)
      (Pieces.key(extent.epoch, message.position, number), (from - first).toInt, (math.min(end.toLong, first + message.step) - from).toInt)
    }
  private def slice(mine: BsonValue): BsonValue = let("a", mine, of("$substrCP", Doc.text("$octets"), Doc.text("$$a.from"), Doc.text("$$a.length")))
  private def asked(parts: Vector[(String, Int, Int)]): Vector[(String, BsonValue)] = parts.map((key, from, length) => key -> Doc("from" -> Doc.int(from), "length" -> Doc.int(length)))
  /** What the read budget's measure gives each of `parts` as a part of a JSON string, without the string's quotes:
    * its bytes; one more for `"` and for `\`; five more for a control below U+0020, or one where it has a short
    * escape (U+0008, U+0009, U+000A, U+000C, U+000D). `ReadBudget` states the rule. One statement, which answers
    * four numbers a part. `projection` where a piece does not hold the bytes that its message's head states. */
  private def measures(unit: ReadUnit, parts: Vector[(String, Int, Int)], within: Option[FiniteDuration]): Map[String, Long] = {
    def count(expression: String): BsonValue = Doc("$size" -> Doc("$regexFindAll" -> Doc("input" -> Doc.text("$$s"), "regex" -> Doc.text(expression))))
    val measure = (mine: BsonValue) => let("s", slice(mine), Doc("bytes" -> Doc("$strLenCP" -> Doc.text("$$s")), "escaped" -> count("[\"\\\\]"), "controls" -> count("[\\x00-\\x1f]"),
      "short" -> count("[\\x08\\x09\\x0a\\x0c\\x0d]")))
    val found = pieces(unit, asked(parts), measure, within) { stored => val numbers = stored.nested("answer"); (numbers.int("bytes"), numbers.int("escaped"), numbers.int("controls"), numbers.int("short")) }
    parts.map { (key, _, length) =>
      val (bytes, escaped, controls, short) = found(key)
      if (bytes != length) missing
      key -> (bytes.toLong + escaped + 5L * controls - 4L * short)
    }.toMap
  }
  /** The bytes of each of `parts`: one statement, once the read has charged them. */
  private def slices(unit: ReadUnit, parts: Vector[(String, Int, Int)], within: Option[FiniteDuration]): Map[String, Array[Byte]] =
    pieces(unit, asked(parts), slice, within)(Content.octets(_, "answer"))

  /** The context of the anchor in the revision of `extent`, as the port states it and PostgreSQL's adapter computes
    * it: the anchor's message with as many bytes of its text before and after the anchor as the sides' budgets allow,
    * cut where a scalar begins, and the messages next to it (at most four a side) where a side reaches its message's
    * edge, with or without budget left, an empty one included; a side ends at the first message it does not take
    * whole. `budget`: the read's own (`MessageContextPolicy.budget`), which the session's view was charged before.
    *
    * What is charged here, each a row by the read budget's measure, as the storage on ClickHouse charges them: the
    * anchor's row `{"position","bytes","total","valid","start","end"}` (nothing when the revision has no such
    * message); for each side that goes on beside the anchor's message, the rows `{"position","bytes","boundary"}`
    * of the messages read there, one charge a side, the side before the anchor first; last, in one charge, the
    * excerpts, before anything of them is fetched.
    *
    * The statements, each over one index: the anchor's head by its id, numbers; the flags of the points of the
    * anchor's message where the anchor and the two sides may end; where a side goes on, the numbers of the heads
    * beside the anchor's, and the flags of the one message of each side that the side ends inside (a message taken
    * whole, and an empty one, need none); the measures of the excerpts' parts; then the parts, and the ids and the
    * roles from the heads, by their two fields: what the excerpts' charge counted, and nothing else of a head, whose
    * other fields no rule of a request bounds ([[StoredHead]]). The first byte of a stored text begins a scalar, and
    * so does the point at its end. */
  def context(unit: ReadUnit, extent: RevisionExtent, session: UUID, selected: ContentView, anchor: Span, before: Int, after: Int, budget: ReadBudget, within: Option[FiniteDuration]): MessageContextResult = {
    def number(name: String, value: Long): (String, Json) = name -> Json.fromLong(value)
    def size(message: SizedMessage): Int = Math.toIntExact(message.size)
    val total = extent.messages
    val center = Content.locate(unit, extent, anchor.messageId, within).getOrElse(throw DomainError("not-found", "message not found"))
    val bytes = size(center)
    /** The points among which a side's end is sought: the first of them at which the text may be cut. The side
      * before a point ends at the first cut at or after `raw`, among four points and no later than `limit`; the
      * side after it at the last cut at or before `raw`, among four and no earlier than `limit`. */
    def atOrAfter(raw: Int, limit: Int): Vector[Int] = (raw.toLong until math.min(raw.toLong + 4, limit.toLong + 1)).map(_.toInt).toVector
    def atOrBefore(raw: Int, limit: Int): Vector[Int] = (math.max(raw - 3, limit) to raw).reverse.toVector
    /** The points of a text of `bytes` bytes whose bytes the server is asked about: those inside the text. */
    def inside(points: Iterable[Int], bytes: Int): Set[Int] = points.filter(point => point > 0 && point < bytes).toSet
    /** Of the points among which an end is sought, those that the server is asked about: the points before the
      * first at which every text may be cut, its start and its end. */
    def sought(points: Vector[Int], bytes: Int): Set[Int] = inside(points.takeWhile(point => point != 0 && point != bytes), bytes)
    val started = if (before > 0) atOrAfter(math.max(anchor.start - before, 0), anchor.start) else Vector.empty
    val ended = if (after > 0) atOrBefore(math.min(bytes.toLong, anchor.`end`.toLong + after).toInt, anchor.`end`) else Vector.empty
    val anchored = continued(unit, extent, Vector(center -> (inside(List(anchor.start, anchor.`end`), bytes) ++ sought(started, bytes) ++ sought(ended, bytes))), within)
    def cut(flags: Map[(Int, Int), Boolean], message: SizedMessage, point: Int): Boolean =
      point >= 0 && point <= size(message) && (point == 0 || point == size(message) || !flags.getOrElse((message.position, point), missing))
    def first(flags: Map[(Int, Int), Boolean], message: SizedMessage, points: Vector[Int]): Int = points.find(cut(flags, message, _)).getOrElse(missing)
    val valid = cut(anchored, center, anchor.start) && cut(anchored, center, anchor.`end`)
    val start = if (valid && before > 0) first(anchored, center, started) else anchor.start
    val end = if (valid && after > 0) first(anchored, center, ended) else anchor.`end`
    budget.admit(ReadBudget.bytes(Json.obj(number("position", center.position), number("bytes", bytes), number("total", total), "valid" -> Json.fromBoolean(valid),
      number("start", if (valid) start else 0), number("end", if (valid) end else 0))))
    Check(valid, "invalid", "context anchor is outside the message or cuts a Unicode scalar")
    // A side goes on beside the anchor's message when it has a budget, took the message to its edge, and a message is there.
    val tail = if (before > 0 && start == 0 && center.position > 0) before - anchor.start else -1
    val lead = if (after > 0 && end == bytes && center.position < total - 1) after - (end - anchor.`end`) else -1
    val beside = if (tail < 0 && lead < 0) Vector.empty[SizedMessage] else Content.sizes(unit, extent,
      if (tail >= 0) math.max(0, center.position - MessageContextPolicy.maximumAdjacentMessages) else center.position + 1,
      if (lead >= 0) math.min(total.toLong, center.position.toLong + MessageContextPolicy.maximumAdjacentMessages + 1).toInt else center.position, within).filter(_.position != center.position)
    /** The messages of a side, the nearest to the anchor's first, each with the points among which the side's end in
      * it is sought: a side reaches a message with what its budget has left once every message nearer to the
      * anchor's was taken whole. */
    def reached(side: Vector[SizedMessage], budget: Int, backwards: Boolean): Vector[(SizedMessage, Vector[Int])] = {
      var left = budget.toLong
      side.map { message =>
        val bytes = size(message)
        val remaining = math.max(left, 0L)
        left -= bytes
        message -> (if (backwards) atOrAfter(math.max(bytes - remaining, 0L).toInt, bytes) else atOrBefore(math.min(bytes.toLong, remaining).toInt, 0))
      }
    }
    val earlier = if (tail >= 0) reached(beside.filter(_.position < center.position).reverse, tail, backwards = true) else Vector.empty
    val later = if (lead >= 0) reached(beside.filter(_.position > center.position), lead, backwards = false) else Vector.empty
    val neighbours = continued(unit, extent, (earlier ++ later).map((message, points) => message -> sought(points, size(message))).filter(_._2.nonEmpty), within)
    val ranges = mutable.Map(center.position -> (start, end))
    val sized = mutable.Map(center.position -> center)
    def walk(side: Vector[(SizedMessage, Vector[Int])], backwards: Boolean): Unit = {
      val ends = side.map((message, points) => message -> first(neighbours, message, points))
      budget.admit(ends.map((message, outer) => ReadBudget.bytes(Json.obj(number("position", message.position), number("bytes", message.size), number("boundary", outer)))).sum)
      var stopped = false
      ends.foreach { (message, outer) =>
        if (!stopped) {
          sized(message.position) = message
          val at = if (backwards) size(message) else 0
          if (message.size == 0L || outer != at) ranges(message.position) = if (backwards) (outer, at) else (at, outer)
          stopped = if (backwards) outer > 0 else outer < size(message)
        }
      }
    }
    if (tail >= 0) walk(earlier, backwards = true)
    if (lead >= 0) walk(later, backwards = false)
    val taken = ranges.toVector.sortBy(_._1).map { case (position, (from, until)) => (sized(position), from, until, parts(extent, sized(position), from, until)) }
    val measured = measures(unit, taken.flatMap(_._4), within)
    // An excerpt's text costs its quotes and what its parts measure, which add up across the pieces.
    budget.admit(taken.map((message, from, until, held) => ExcerptFrame + message.idCost + message.roleCost + digits(message.position) + digits(from) + digits(until) + 2L + held.map(part => measured(part._1)).sum).sum)
    val texts = slices(unit, taken.flatMap(_._4), within)
    val heads = described(unit, extent, taken.map(_._1.position), within, "id", "role")(stored => stored.text("id") -> stored.text("role"))
    val read = taken.toList.map { (message, from, until, held) =>
      val text = new java.io.ByteArrayOutputStream(until - from)
      held.foreach(part => text.write(texts(part._1)))
      if (text.size != until - from) missing
      val (id, role) = heads(message.position)
      ContextExcerpt(PassageSourceSpan(id, message.position, from, until), role, Content.decoded(text.toByteArray))
    }
    val (head, last) = (read.head.source, read.last.source)
    val previous = if (head.start > 0 || head.messagePosition > 0) Some(Span(head.messageId, head.start, head.start)) else None
    val next = if (last.`end` < sized(last.messagePosition).size || last.messagePosition < total - 1) Some(Span(last.messageId, last.`end`, last.`end`)) else None
    MessageContextPolicy.result(MessageContextResult(session, selected, PassageSourceSpan(anchor.messageId, center.position, anchor.start, anchor.`end`), read, previous, next))
  }
}
