package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.ImportClosure.BlockObligation
import chronicle.storage.transfer.Manifest.*
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import io.circe.Json
import scala.util.control.NonFatal

private[clickhouse] object ClickHouseTransferRegistryBlocks {
  val ValueBytes = 2 * BlockBytes
  val BodyBytes = ValueBytes + BlockBytes / 4
  private val MaxDepth = 64
  private val MaxNodes = 32768
  private val MaxNumberChars = 256

  private def check(ok: Boolean, k: Key, code: Refusal): Unit =
    if (!ok) throw TransferFailure(code, Some(k.kind), Some(rangeOf(k)))

  /** A bound before asking Circe to allocate a tree. Opening containers and separators bound the number of nodes
    * even for very short scalar lexemes. The parser still checks grammar. */
  def syntax(text: String, k: Key): Unit = {
    check(text.length <= BodyBytes, k, Refusal.Limit)
    var depth = 0
    var nodes = 1
    var quoted = false
    var escape = false
    var token = 0
    text.foreach { c =>
      if (quoted) {
        if (escape) escape = false
        else if (c == '\\') escape = true
        else if (c == '"') quoted = false
      } else c match {
        case '"' => quoted = true; token = 0
        case '[' | '{' => depth += 1; nodes += 1; token = 0
        case ']' | '}' => depth -= 1; check(depth >= 0, k, Refusal.InvalidRecord); token = 0
        case ',' | ':' => nodes += 1; token = 0
        case ' ' | '\t' | '\r' | '\n' => token = 0
        case _ => token += 1
      }
      if (depth > MaxDepth + 1 || nodes > MaxNodes || token > MaxNumberChars) check(false, k, Refusal.Limit)
    }
  }

  def text(bytes: Bytes, k: Key): String =
    try UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toArray)).toString
    catch { case NonFatal(_) => throw TransferFailure(Refusal.InvalidBytes, Some(k.kind), Some(rangeOf(k))) }

  /** Price the *expanded* number from precision and scale, not by calling `toPlainString`. Also bound the compact
    * form which the product codec writes, even when a short canonical number came from a long native lexeme. */
  private def canonicalCharge(json: Json, k: Key): Long = {
    var nodes = 0
    var raw = 0L
    var plain = 0L
    def charge(compact: Long, expanded: Long): Unit = {
      raw += compact; plain += expanded
      check(raw <= ValueBytes && plain <= ValueBytes, k, Refusal.Limit)
    }
    def string(s: String): Unit = {
      check(s.length <= ValueBytes, k, Refusal.Limit)
      check(UTF_8.newEncoder().canEncode(s), k, Refusal.InvalidBytes)
      val length = Measure.json(s)
      charge(length, length)
    }
    def loop(j: Json, depth: Int): Unit = {
      nodes += 1
      check(depth <= MaxDepth && nodes <= MaxNodes, k, Refusal.Limit)
      j.fold(charge(4, 4), b => { val n = if (b) 4 else 5; charge(n, n) }, n => {
        val compact = n.toString.length
        check(compact <= MaxNumberChars, k, Refusal.Limit)
        val value = n.toBigDecimal.getOrElse(throw TransferFailure(Refusal.Limit, Some(k.kind), Some(rangeOf(k))))
        val expanded = if (value.signum == 0) 1L else {
          check(value.scale >= -MaxNumberChars && value.scale <= 2 * MaxNumberChars, k, Refusal.Limit)
          val v = value.bigDecimal.stripTrailingZeros()
          val scale = v.scale.toLong; val digits = v.precision.toLong
          val unsigned = if (scale <= 0) digits - scale else if (scale >= digits) scale + 2 else digits + 1
          unsigned + (if (value.signum < 0) 1 else 0)
        }
        check(expanded <= MaxNumberChars, k, Refusal.Limit)
        charge(compact, expanded)
      }, string, arr => {
        val frame = 2L + (arr.size - 1).max(0)
        charge(frame, frame); arr.foreach(loop(_, depth + 1))
      }, obj => {
        val frame = 2L + obj.size + (obj.size - 1).max(0)
        charge(frame, frame); obj.toIterable.foreach { (s, v) => string(s); loop(v, depth + 1) }
      })
    }
    loop(json, 0)
    plain
  }

  /** A rejected value never calls the canonical materializer. Charge even a rendered value whose frame won't fit
    * on the page. One instance belongs to one page or point read, not to the captured export view.
    *
    * `framed` is for a record that goes onto a checked page: an inline descriptor (at most one block) is rendered
    * twice more on the way, by the reader's frame size and by the contract's page check, so both are charged
    * with the first one and a record whose renderings do not fit beside the admitted ones yields `None` (before
    * the later renderings happen). A blocked descriptor is framed by its reference alone and is rendered once. */
  final class Materialization(limit: Long) {
    private var used = 0L
    def written: Long = used
    def canonical(json: Json, k: Key, framed: Boolean = false): Option[Bytes] = {
      val charge = canonicalCharge(json, k)
      val later = if (framed) FrameRenderings else 0L
      // The estimate bounds the rendering, so a descriptor whose estimate is inline is inline.
      val certain = if (charge <= BlockBytes) later else 0L
      if (charge + certain * charge > limit - used) None
      else {
        val bytes = canonicalJson(json)
        check(bytes.size <= charge, k, Refusal.Limit)
        used += bytes.size
        val extra = if (bytes.size <= BlockBytes) later * bytes.size else 0L
        if (extra > limit - used) None
        else { used += extra; Some(bytes) }
      }
    }
  }
  /** The renderings of an inline descriptor after the first on the way to a checked page: `encode` of the record for
    * its frame size, and `Page.check`'s own `encode` of every record. */
  val FrameRenderings = 2L
  def canonical(json: Json, k: Key): Bytes =
    new Materialization(ValueBytes).canonical(json, k).getOrElse(throw TransferFailure(Refusal.Limit, Some(k.kind), Some(rangeOf(k))))

  def value(json: Json, bytes: Bytes): Value =
    if (bytes.size <= BlockBytes) Value.SemanticJson(json)
    else Value.Blocked(ValueForm.SemanticJson, ValueRef(bytes.size.toLong, Digest.hash(bytes)))

  private final class Assembly(k: Key, ref: ValueRef, limit: Long) {
    check(ref.length > BlockBytes, k, Refusal.InvalidBytes)
    check(ref.length <= ValueBytes && ref.length <= limit, k, Refusal.Limit)
    private val hash = new ByteCheck(ref)
    private val buffer = new Array[Byte](ref.length.toInt)
    def offset: Long = hash.offset
    def done: Boolean = offset == ref.length
    def add(piece: Record.ValueBlock): Unit = {
      val at = offset
      check(piece.parent == k && piece.field == ValueField.Descriptor && piece.offset == at, k, Refusal.InvalidBytes)
      located(k)(hash.block(at, piece.bytes))
      piece.bytes.copyToArray(buffer, at.toInt)
    }
    def result(): (Json, Bytes) = {
      located(k)(hash.finish())
      val bytes = buffer.toVector
      val raw = text(bytes, k)
      syntax(raw, k)
      val j = io.circe.parser.parse(raw).getOrElse(throw TransferFailure(Refusal.InvalidBytes, Some(k.kind), Some(rangeOf(k))))
      val encoded = canonical(j, k)
      check(encoded == bytes, k, Refusal.InvalidBytes)
      j -> encoded
    }
  }
  private def located[A](k: Key)(work: => A): A = try work catch {
    case e: TransferFailure if e.range.isEmpty => throw e.copy(kind = e.kind.orElse(Some(k.kind)), range = Some(rangeOf(k)))
  }
  private def inlineDescriptor(j: Json, k: Key): (Json, Bytes) = {
    val bytes = canonical(j, k)
    check(bytes.size <= BlockBytes, k, Refusal.InvalidBytes)
    j -> bytes
  }
  def descriptor(row: Record, source: ClickHouseTransferKindSeam.FrozenRecord, materializationLimit: Long): IO[(Json, Bytes)] = IO.defer {
    val k = key(row)
    val field = ValueField.Descriptor
    values(row) match {
      case Vector((`field`, Value.SemanticJson(j))) => IO(inlineDescriptor(j, k))
      case Vector((`field`, Value.Blocked(ValueForm.SemanticJson, ref))) =>
        val assemble = new Assembly(k, ref, materializationLimit)
        def read(): IO[(Json, Bytes)] = if (assemble.done) IO(assemble.result())
        else source.block(field, assemble.offset).flatMap(piece => IO(assemble.add(piece))) *> IO.defer(read())
        read().adaptError { case e: TransferFailure if e.range.isEmpty => e.copy(kind = e.kind.orElse(Some(k.kind)), range = Some(rangeOf(k))) }
      case _ => IO.raiseError(TransferFailure(Refusal.InvalidRecord, Some(k.kind), Some(rangeOf(k))))
    }
  }
  def stagedDescriptor(row: Record, stage: ClickHouseTransferKindSeam.StageView): Json = {
    val k = key(row)
    val field = ValueField.Descriptor
    val (json, bytes) = values(row) match {
      case Vector((`field`, Value.SemanticJson(j))) => inlineDescriptor(j, k)
      case Vector((`field`, Value.Blocked(ValueForm.SemanticJson, ref))) =>
        val assemble = new Assembly(k, ref, stage.bounds.bytes)
        while (!assemble.done) assemble.add(located(k)(stage.block(k, field, assemble.offset)))
        assemble.result()
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(k.kind), Some(rangeOf(k)))
    }
    // Space identity is defined over the compact form of the canonical descriptor, not a JSON number lexeme.
    if (row.kind == Kind.Space) io.circe.parser.parse(text(bytes, k))
      .getOrElse(throw TransferFailure(Refusal.InvalidRecord, Some(k.kind), Some(rangeOf(k)))) else json
  }

  def window(o: BlockObligation, offset: Long, bytes: Bytes): Bytes = {
    check(bytes.size > BlockBytes && o.ref.length == bytes.size && o.ref.sha256 == Digest.hash(bytes) &&
      offset >= 0 && offset < bytes.size && offset % BlockBytes == 0, o.parent, Refusal.InvalidBytes)
    bytes.slice(offset.toInt, math.min(offset.toInt + BlockBytes, bytes.size))
  }
}
