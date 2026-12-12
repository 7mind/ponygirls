package chronicle.storage.clickhouse

import chronicle.storage.transfer.{Manifest, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import scala.util.control.NonFatal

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
  def same(key: Key, left: Json, right: Json): Unit = check(key, canonicalJson(left) == canonicalJson(right))
  def semantic(key: Key, body: Json, maxBytes: Long): Value = {
    val bytes = canonicalJson(body)
    check(key, bytes.size <= maxBytes, Refusal.Limit)
    if (bytes.size <= BlockBytes) Value.SemanticJson(body)
    else Value.Blocked(ValueForm.SemanticJson, ValueRef(bytes.size.toLong, Digest.hash(bytes)))
  }
  /** The importer calls this on the portable parent before allocating or requesting any of its blocks. */
  def admitValue(key: Key, value: Value, maxBytes: Long): Long = {
    val size = value match {
      case Value.SemanticJson(json) => canonicalJson(json).size.toLong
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
