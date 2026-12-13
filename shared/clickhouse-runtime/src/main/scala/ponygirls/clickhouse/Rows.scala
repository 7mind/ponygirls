package ponygirls.clickhouse

import io.circe.Json
import java.nio.charset.StandardCharsets

/** The typed columns of a logical row: the small, fixed set ClickHouse itself can filter and order by (design 5.1).
  * `t1` is in microseconds since the epoch. */
final case class Columns(s1: String, s2: String, n1: Long, n2: Long, t1: Long, a1: Vector[String], a2: Vector[String])
object Columns {
  val empty: Columns = Columns("", "", 0L, 0L, 0L, Vector.empty, Vector.empty)
}

/** A logical row: its kind (the logical table), its key, its body in the service's codec and its typed columns. Kinds,
  * keys, bodies and typed strings are any well-formed Unicode text, NUL included; they are kept as written and compared
  * and ordered by their UTF-8 bytes (design 2.8, 6.1). */
final case class Row(kind: String, key: String, body: String, columns: Columns) {
  private[clickhouse] def validate(): Unit = {
    Rows.requireName(kind)
    require(key.nonEmpty, "a key is not empty")
    (List(key, body, columns.s1, columns.s2) ++ columns.a1 ++ columns.a2).foreach(Rows.requireText)
    require(columns.t1 >= 0 && columns.t1 <= Rows.MaxSeconds * Rows.Micros + (Rows.Micros - 1), "t1 is outside the supported instants")
  }
}

/** What a unit does to one logical row. */
private[clickhouse] enum Change(val kind: String, val key: String) {
  case Put(row: Row) extends Change(row.kind, row.key)
  case Delete(ofKind: String, ofKey: String) extends Change(ofKind, ofKey)
}

/** The header of a unit of work (design 5.2 step 3): the slot, the head the unit read, its commit id, the writer's
  * session id, the server's stamp of the opening read and the earliest lease the unit relied on, both in milliseconds
  * since the epoch. */
private[clickhouse] final case class Header(slot: Long, prev: Long, commitId: String, void: Boolean, writer: String, issuedAt: Long, validUntil: Long)

private[clickhouse] object Rows {
  /** The kind of a header row; no logical row may use it. */
  val HeaderKind = "commit"
  /** The kind and the key of the engine's own row, the floor of a collected store ([[Floor]]); no logical row of an
    * adapter may use the kind, to read it or to write it. */
  val FloorKind = "engine.floor"
  val FloorKey = "floor"
  /** `valid_until` of a unit that relied on no lease: the last instant the server reads from epoch seconds (ten
    * digits, observed on 26.10.4.207), 2286-11-20. */
  val Forever: Long = 9999999999999L
  val MaxSeconds = 9999999999L
  val Micros = 1000000L
  val Millis = 1000L
  /** What a row version costs in a block before its own text: the fixed columns, one offset per string and array, and
    * the header's values that every row repeats (two ids of at most [[MaxId]] bytes). An upper bound of what ClickHouse
    * counts for it in memory, not its own measure. */
  val RowOverheadBytes = 512L
  val MaxId = 128

  def requireName(kind: String): Unit = {
    require(kind.nonEmpty && kind != HeaderKind && kind != FloorKind, "invalid kind")
    requireText(kind)
  }
  /** A lone surrogate has no UTF-8 form: it would reach the server as another character. */
  def requireText(text: String): Unit = {
    var index = 0
    while (index < text.length) {
      val char = text.charAt(index)
      if (Character.isHighSurrogate(char)) {
        require(index + 1 < text.length && Character.isLowSurrogate(text.charAt(index + 1)), "text is not well-formed Unicode")
        index += 2
      } else {
        require(!Character.isLowSurrogate(char), "text is not well-formed Unicode")
        index += 1
      }
    }
  }

  def slotKey(slot: Long): String = {
    require(slot >= 0, "invalid slot")
    "%020d".formatLocal(java.util.Locale.ROOT, slot)
  }
  def token(slot: Long): String = s"slot-$slot"
  def voidId(commitId: String): String = commitId + "/void"

  /** An instant as epoch seconds in ten digits with a fraction: what `DateTime64` reads without a time zone taking
    * part. Fewer digits are read as a date (observed on 26.10.4.207: `5.000001` is refused, `0000000005.000001` is
    * five seconds and a microsecond). */
  def instant(value: Long, perSecond: Long): String = {
    require(value >= 0 && value / perSecond <= MaxSeconds, "instant is outside the supported range")
    val fraction = perSecond.toString.length - 1
    String.format(java.util.Locale.ROOT, "%010d.%0" + fraction + "d", java.lang.Long.valueOf(value / perSecond), java.lang.Long.valueOf(value % perSecond))
  }

  private def utf8(text: String): Long = text.getBytes(StandardCharsets.UTF_8).length.toLong
  /** The engine's measure of one row version in a block (see [[RowOverheadBytes]]). */
  def measure(change: Change): Long = change match {
    case Change.Put(row) =>
      RowOverheadBytes + utf8(row.kind) + utf8(row.key) + utf8(row.body) + utf8(row.columns.s1) + utf8(row.columns.s2) +
        (row.columns.a1 ++ row.columns.a2).map(item => utf8(item) + ArrayItemBytes).sum
    case Change.Delete(kind, key) => RowOverheadBytes + utf8(kind) + utf8(key)
  }
  val ArrayItemBytes = 16L

  /** The order of keys: by their UTF-8 bytes, as the server compares and orders a `String`. It is the order of the
    * code points, and not that of a JVM string's units (U+FFFF is before U+1F600 here and after it there). */
  val keyOrder: Ordering[String] = (one: String, other: String) =>
    java.util.Arrays.compareUnsigned(one.getBytes(StandardCharsets.UTF_8), other.getBytes(StandardCharsets.UTF_8))

  private def common(header: Header): List[(String, Json)] = List(
    "commit_id" -> Json.fromString(header.commitId), "prev" -> Json.fromLong(header.prev), "void" -> Json.fromInt(if (header.void) 1 else 0),
    "writer" -> Json.fromString(header.writer), "issued_at" -> Json.fromString(instant(header.issuedAt, Millis)),
    "valid_until" -> Json.fromString(instant(header.validUntil, Millis)))

  private def line(header: Header, kind: String, key: String, deleted: Boolean, body: String, columns: Columns): String = Json.fromFields(List(
    "seq" -> Json.fromLong(header.slot), "kind" -> Json.fromString(kind), "key" -> Json.fromString(key),
    "deleted" -> Json.fromInt(if (deleted) 1 else 0), "body" -> Json.fromString(body),
    "s1" -> Json.fromString(columns.s1), "s2" -> Json.fromString(columns.s2), "n1" -> Json.fromLong(columns.n1), "n2" -> Json.fromLong(columns.n2),
    "t1" -> Json.fromString(instant(columns.t1, Micros)),
    "a1" -> Json.fromValues(columns.a1.map(Json.fromString)), "a2" -> Json.fromValues(columns.a2.map(Json.fromString))) ++ common(header)).noSpaces

  /** A row version as it travels, one JSON object on a line, is within the bound of a row ([[UnitLimits.rowJson]]):
    * the bytes of the line, the digits of its slot apart (the slot is the engine's and can be another when the block is
    * sent again, design 5.2: a row is within the bound in every slot or in none). Beyond it the unit is too large: the
    * server takes no such object, in a block or beside a read, and a block so refused could never land.
    * @throws ponygirls.storage.StorageFailure `unit-too-large` */
  private def bounded(line: String, slot: Long, most: Int): String = {
    // A character is at most three bytes of UTF-8: a line this short needs no count.
    if (line.length > most / 3) {
      var (bytes, index) = (0L, 0)
      while (index < line.length) {
        val char = line.charAt(index)
        if (char < 0x80) bytes += 1 else if (char < 0x800) bytes += 2 else if (Character.isHighSurrogate(char)) { bytes += 4; index += 1 } else bytes += 3
        index += 1
      }
      if (bytes - slot.toString.length > most) throw ClickHouseFailure.common(ponygirls.storage.StorageFailureClass.UnitTooLarge)
    }
    line
  }

  /** The one block of a unit (invariant I1): its header and one row version per changed logical row, all with the
    * header's `seq`, as `JSONEachRow`. A void header is a block of the header alone.
    * @param most the bound of a row's line ([[bounded]])
    * @throws ponygirls.storage.StorageFailure `unit-too-large` when the line of a row is beyond `most` */
  def block(header: Header, changes: Iterable[Change], most: Int = UnitLimits.MaxRowJson): Array[Byte] = {
    require(header.commitId.length <= MaxId && header.writer.length <= MaxId, "invalid id")
    require(!header.void || changes.isEmpty, "a void header changes no row")
    val lines = Iterator.single(line(header, HeaderKind, slotKey(header.slot), deleted = false, "", Columns.empty)) ++ changes.iterator.map {
      case Change.Put(row) => bounded(line(header, row.kind, row.key, deleted = false, row.body, row.columns), header.slot, most)
      case Change.Delete(kind, key) => bounded(line(header, kind, key, deleted = true, "", Columns.empty), header.slot, most)
    }
    lines.map(_ + "\n").mkString.getBytes(StandardCharsets.UTF_8)
  }

  /** All requested kinds' own versions, without bodies or columns: only a key and its deletion flag affect presence. */
  def presenceOverlay(changes: Vector[Change]): ExternalTable = {
    val lines = changes.iterator.map { change =>
      val deleted = change match {
        case Change.Put(_) => 0
        case Change.Delete(_, _) => 1
      }
      Json.obj("kind" -> Json.fromString(change.kind), "key" -> Json.fromString(change.key), "deleted" -> Json.fromInt(deleted)).noSpaces + "\n"
    }.mkString.getBytes(StandardCharsets.UTF_8)
    ExternalTable("overlay", "kind String, key String, deleted UInt8", lines)
  }

  /** The unit's own row versions of one kind, as the table a set read takes beside `control` (design 5.5).
    * @throws ponygirls.storage.StorageFailure `unit-too-large` when the line of a row is beyond `most` ([[bounded]]) */
  val OverlayStructure = "seq UInt64, key String, deleted UInt8, body String, s1 String, s2 String, n1 Int64, n2 Int64, t1 Int64, a1 Array(String), a2 Array(String)"
  def overlay(seq: Long, changes: Iterable[Change], most: Int = UnitLimits.MaxRowJson): Array[Byte] = {
    def row(key: String, deleted: Boolean, body: String, columns: Columns): String = Json.fromFields(List(
      "seq" -> Json.fromLong(seq), "key" -> Json.fromString(key), "deleted" -> Json.fromInt(if (deleted) 1 else 0), "body" -> Json.fromString(body),
      "s1" -> Json.fromString(columns.s1), "s2" -> Json.fromString(columns.s2), "n1" -> Json.fromLong(columns.n1), "n2" -> Json.fromLong(columns.n2),
      "t1" -> Json.fromLong(columns.t1), "a1" -> Json.fromValues(columns.a1.map(Json.fromString)), "a2" -> Json.fromValues(columns.a2.map(Json.fromString)))).noSpaces
    changes.iterator.map {
      case Change.Put(value) => row(value.key, deleted = false, value.body, value.columns)
      case Change.Delete(_, key) => row(key, deleted = true, "", Columns.empty)
    }.map(line => bounded(line, seq, most) + "\n").mkString.getBytes(StandardCharsets.UTF_8)
  }
}
