package chronicle.storage.clickhouse

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.ImportClosure.*
import io.circe.Codec
import ponygirls.clickhouse.{ReadView, Row, WriteView}
import java.util.Base64

private[clickhouse] object ClickHouseTransferBlocks {
  import ClickHouseTransferRows.{given, *}
  import ClickHouseTransferStage.{keyToken, fromToken, id, blockKey}
  private final case class Saved(binding: String, parent: String, field: Int, form: String, length: Long, hash: String, offset: Long, sha: Option[String])
  private given Codec[Saved] = Codec.forProduct8("binding","parent","field","form","length","hash","offset","sha")(Saved.apply)(s =>
    (s.binding,s.parent,s.field,s.form,s.length,s.hash,s.offset,s.sha))
  def name(k: Key, f: ValueField) = id(blockKey(k,f,0))
  def state(o: BlockObligation, offset: Long, sha: Option[Bytes]): Row = {
    val s = Saved(o.binding.hex,keyToken(o.parent,o.binding),o.field.ordinal,o.form.toString,o.ref.length,o.ref.sha256.hex,offset,
      sha.map(b => Base64.getEncoder.encodeToString(b.toArray)))
    data(BlockState,name(o.parent,o.field),s,ponygirls.clickhouse.Columns.empty.copy(s1 = Digest.hash(utf8(pack(s))).hex))
  }
  def start(o: BlockObligation): Row = state(o,0,Some(begin(o).sha))
  def advance(view: WriteView,binding: Digest,b: Record.ValueBlock,proof: Boolean = false): Boolean = {
    val dest = if (proof) ValidatingBlock else BlockState
    val s = view.get(dest,name(b.parent,b.field)).map(r => { check(r.columns.s1 == Digest.hash(utf8(r.body)).hex,Refusal.InvalidBytes,Some(b.kind)); unpack[Saved](r.body) }).getOrElse(throw TransferFailure(Refusal.InvalidBytes,Some(b.kind)))
    val o = BlockObligation(binding,b.parent,b.field,valueForm(b.parent.kind,b.field),ValueRef(s.length,Digest.parse(s.hash)))
    check(s.binding == binding.hex && fromToken(s.parent,binding) == b.parent && s.field == b.field.ordinal && o.form.toString == s.form,
      Refusal.InvalidBytes,Some(b.kind))
    val sha = s.sha.map(x => Base64.getDecoder.decode(x).toVector).getOrElse(throw TransferFailure(Refusal.InvalidBytes,Some(b.kind)))
    append(o,BlockProgress(o,s.offset,sha),binding,b) match {
      case BlockResult.Continue(next) => view.put(state(o,next.offset,Some(next.sha)).copy(kind = dest)); false
      case BlockResult.Complete(_) => view.put(state(o,o.ref.length,None).copy(kind = dest)); true
    }
  }
  def validate(unit: ReadView,view: ClickHouseTransferKindSeam.StageView,o: BlockObligation): Unit = {
    val ended = state(o,o.ref.length,None)
    check(unit.get(ended.kind,ended.key).contains(ended),Refusal.InvalidBytes,Some(o.parent.kind))
    if (o.form == ValueForm.SemanticJson) semantic(o,Iterator.iterate(0L)(_ + BlockBytes).takeWhile(_ < o.ref.length)
      .map(n => view.block(o.parent,o.field,n).bytes),view.bounds.bytes)
  }
  /** Last-use progress for a streaming product is an offset in its existing obligation, not a
    * new traversal index. A resumed consumer point-seeks the remaining grid; it never scans the
    * retired prefix or runs a range over every other parent's blocks. */
  def remaining(v: ReadView,o: BlockObligation): Long = {
    val ended = state(o,o.ref.length,None).copy(kind = ValidatingBlock)
    val row = v.get(ended.kind,ended.key).getOrElse(throw TransferFailure(Refusal.InvalidBytes,Some(o.parent.kind)))
    val n = row.columns.n1
    check(row.copy(columns = row.columns.copy(n1 = 0L)) == ended && n >= 0 && n <= o.ref.length && (n == o.ref.length || n % BlockBytes == 0),Refusal.InvalidBytes,Some(o.parent.kind)); n
  }
  def release(v: WriteView,binding: Digest,b: Record.ValueBlock): Unit = {
    val n = name(b.parent,b.field); val saved = v.get(ValidatingBlock,n).getOrElse(throw TransferFailure(Refusal.InvalidBytes,Some(b.kind)))
    val s = unpack[Saved](saved.body)
    val o = BlockObligation(binding,b.parent,b.field,valueForm(b.parent.kind,b.field),ValueRef(s.length,Digest.parse(s.hash)))
    val at = remaining(v,o)
    check(b.offset == at && at < s.length && b.bytes.size == (s.length-at).min(BlockBytes),Refusal.InvalidBytes,Some(b.kind))
    v.put(saved.copy(columns = saved.columns.copy(n1 = at + b.bytes.size)))
  }
  def locatorBytes(o: BlockObligation): Long = 512L + 8L * encodeKey(o.parent).size
  /** One charged locator per blocked product field, no payload or per-window index. */
  final class Directory(bounds: Bounds) {
    private val fields = scala.collection.mutable.ArrayBuffer.empty[BlockObligation]
    private var bytes = 0L
    def add(o: BlockObligation): Unit = {
      bytes = Math.addExact(bytes,locatorBytes(o)); check(bytes <= bounds.bytes,Refusal.Limit,Some(o.parent.kind)); fields += o
    }
    def page(after: Option[Cursor],at: ExportWitness.Target,pageBounds: Bounds,read: (BlockObligation,Long) => Bytes): Page = {
      after.foreach(_.check(Logical.ValueBlock,at.snapshot))
      val (index,from) = after.fold(0 -> 0L)(_.position match {
        case CursorPosition.Keyset(Key(Logical.ValueBlock,Vector(Part.Parent(p),Part.Num(f),Part.Num(n)))) =>
          var lo = 0; var hi = fields.size
          while (lo < hi) { val m = (lo + hi) >>> 1; val c = keyOrder.compare(fields(m).parent,p)
            if (c < 0 || (c == 0 && fields(m).field.ordinal < f)) lo = m + 1 else hi = m }
          check(fields.lift(lo).exists(o => o.parent == p && o.field.ordinal == f && n >= 0 && n < o.ref.length && n % BlockBytes == 0),Refusal.InvalidCursor,Some(Logical.ValueBlock))
          if (fields(lo).ref.length - n > BlockBytes) lo -> (n + BlockBytes) else (lo+1) -> 0L
        case _ => throw TransferFailure(Refusal.InvalidCursor,Some(Logical.ValueBlock))
      })
      fields.lift(index).fold(Page(Vector.empty,None)) { o =>
        val length = (o.ref.length-from).min(BlockBytes)
        check(length > 0 && length <= pageBounds.bytes,Refusal.Limit,Some(Logical.ValueBlock))
        val bytes = read(o,from); check(bytes.size == length,Refusal.InvalidBytes,Some(Logical.ValueBlock))
        val row = Record.ValueBlock(o.parent,o.field,from,bytes); val more = o.ref.length-from > BlockBytes || index+1 < fields.size
        val result = Page(Vector(row),Option.when(more)(Cursor(Logical.ValueBlock,at.snapshot,CursorPosition.Keyset(key(row)))))
        result.check(Logical.ValueBlock,after,at.snapshot,pageBounds); result
      }
    }
  }
}
