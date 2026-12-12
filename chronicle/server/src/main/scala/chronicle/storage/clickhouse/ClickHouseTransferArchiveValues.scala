package chronicle.storage.clickhouse

import chronicle.storage.transfer.{Manifest, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import scala.util.control.NonFatal
import ponygirls.clickhouse.{Columns, Parameter, ReadView, Row, SnapshotQuery, SnapshotTable}

private[clickhouse] object ClickHouseTransferArchiveValues {
  def refuse(key: Key, code: Refusal): Nothing = throw TransferFailure(code, Some(key.kind), Some(rangeOf(key)))
  def check(key: Key, ok: Boolean, code: Refusal = Refusal.InvalidRecord): Unit = if (!ok) refuse(key, code)
  def checked[A](key: Key, code: Refusal)(read: => A): A = try read catch {
    case e: TransferFailure if e.range.nonEmpty => throw e
    case e: TransferFailure => refuse(key, e.code)
    case NonFatal(_) => refuse(key, code)
  }
  def digest(key: Key, value: String): Digest = checked(key, Refusal.InvalidRecord)(Digest.parse(value))
  def json(key: Key, value: Bytes): Json = checked(key, Refusal.InvalidRecord) {
    io.circe.parser.parse(UTF_8.newDecoder().decode(ByteBuffer.wrap(value.toArray)).toString).fold(_ => refuse(key, Refusal.InvalidRecord), identity)
  }
  /** Count canonical UTF-8 bytes without sorting objects, rendering strings or expanding decimal exponents. */
  def canonicalSize(key: Key, value: Json, maxBytes: Long): Long = {
    var size = 0L
    def add(n: Long): Unit = {
      check(key, n >= 0 && n <= maxBytes - size, Refusal.Limit)
      size += n
    }
    def string(text: String): Unit = {
      add(2)
      check(key, text.length <= maxBytes - size, Refusal.Limit)
      var i = 0
      while (i < text.length) {
        val c = text.charAt(i)
        add(c match {
          case '"' | '\\' | '\b' | '\f' | '\n' | '\r' | '\t' => 2
          case c if Character.isISOControl(c) => 6
          case c if c < 0x80 => 1
          case c if c < 0x800 => 2
          case c if Character.isHighSurrogate(c) =>
            check(key, i + 1 < text.length && Character.isLowSurrogate(text.charAt(i + 1)))
            i += 1; 4
          case c => check(key, !Character.isLowSurrogate(c)); 3
        })
        i += 1
      }
    }
    def loop(j: Json, depth: Int): Unit = {
      check(key, depth <= 64, Refusal.Limit)
      j.fold(add(4), b => add(if (b) 4 else 5), n => {
        val raw = n.toBigDecimal.getOrElse(refuse(key, Refusal.InvalidRecord)).bigDecimal
        if (raw.signum == 0) add(1)
        else {
          val number = raw.stripTrailingZeros
          val p = number.precision.toLong
          val scale = number.scale.toLong
          add((if (scale <= 0) p - scale else if (scale >= p) scale + 2 else p + 1) + (if (number.signum < 0) 1 else 0))
        }
      }, string, array => {
        add(2L + (array.size - 1).max(0))
        array.foreach(loop(_, depth + 1))
      }, obj => {
        add(2L + obj.size + (obj.size - 1).max(0))
        obj.toIterable.foreach { (k, v) => string(k); loop(v, depth + 1) }
      })
    }
    loop(value, 0)
    size
  }

  /** Leave room for escaped JSON on the native answer line. Revision preflight uses this same ceiling. */
  def nativeRowRoom(answerBytes: Long): Long = ((answerBytes - 1024L) / 8L).max(0L)

  /** The server returns only lengths for refused rows. Guard the whole body before extracting nested fields. */
  def boundedRow(view: ReadView, logical: Key, kind: String, native: String, fields: Vector[String], maxValueBytes: Long): Option[Row] = {
    val reply = nativeRowRoom(view.maxAnswerBytes)
    check(logical, maxValueBytes > 0, Refusal.Limit)
    // A revision's ordered files and other metadata are not part of its semantic envelope.
    val room = if (kind == ChronicleKinds.Rev.name) reply else (maxValueBytes.min(reply) * fields.size + 16L * 1024).min(reply)
    val members = if (fields.isEmpty) "1" else fields.map(n => s"length(JSONExtractRaw(body,'$n')) <= {value:UInt64}").mkString(" AND ")
    val sql = "SELECT admitted, if(admitted,body,'') AS payload, if(admitted,s1,'') AS first, if(admitted,s2,'') AS second, n1,n2,t1 " +
      s"FROM (SELECT *, if(length(body)+length(s1)+length(s2) <= {room:UInt64}, toUInt8($members), toUInt8(0)) AS admitted " +
      "FROM point WHERE key = {wanted:String}) SETTINGS short_circuit_function_evaluation = 'force_enable'"
    view.select(SnapshotQuery(sql, List(SnapshotTable("point", kind, native)), List("wanted" -> Parameter.Text(native),
      "value" -> Parameter.Whole(maxValueBytes.min(reply)), "room" -> Parameter.Whole(room)))) { row =>
      check(logical, row.whole("admitted") == 1, Refusal.Limit)
      Row(kind, native, row.text("payload"), Columns.empty.copy(s1 = row.text("first"), s2 = row.text("second"),
        n1 = row.whole("n1"), n2 = row.whole("n2"), t1 = row.whole("t1")))
    }.headOption
  }

  def same(key: Key, left: Json, right: Json): Unit = check(key, canonicalJson(left) == canonicalJson(right))
  def semantic(key: Key, body: Json, maxBytes: Long): Value = {
    val size = canonicalSize(key, body, maxBytes)
    if (size <= BlockBytes) Value.SemanticJson(body)
    else {
      val bytes = canonicalJson(body)
      check(key, bytes.size.toLong == size)
      Value.Blocked(ValueForm.SemanticJson, ValueRef(size, Digest.hash(bytes)))
    }
  }
  /** The importer calls this on the portable parent before allocating or requesting any of its blocks. */
  def admitValue(key: Key, value: Value, maxBytes: Long): Long = {
    val size = value match {
      case Value.SemanticJson(json) =>
        val size = canonicalSize(key, json, maxBytes)
        check(key, size <= BlockBytes, Refusal.Limit)
        size
      case Value.Blocked(ValueForm.SemanticJson, ref) =>
        check(key, ref.length > BlockBytes, Refusal.InvalidBytes)
        ref.length
      case _ => refuse(key, Refusal.InvalidRecord)
    }
    check(key, size <= maxBytes, Refusal.Limit)
    size
  }
  def restored(key: Key, value: Value, body: Json, maxBytes: Long): Unit = {
    admitValue(key, value, maxBytes)
    val actual = semantic(key, body, maxBytes)
    (value, actual) match {
      case (Value.SemanticJson(left), Value.SemanticJson(right)) => same(key, left, right)
      case _ => check(key, value == actual, Refusal.InvalidBytes)
    }
  }
}
