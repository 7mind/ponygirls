package chronicle.storage.clickhouse

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.ImportClosure.*
import io.circe.{Codec, Json}
import java.util.{Base64, HexFormat}
import ponygirls.clickhouse.{Columns, KeyRange, ReadView, Row, WriteView}
import scala.util.control.NonFatal

private[clickhouse] object ClickHouseTransferStage {
  import ClickHouseTransferRows.{check, given, *}
  private val hex = HexFormat.of()
  private def n(value: Long) = hex.toHexDigits(value ^ Long.MinValue)
  private def part(p: Part): String = p match {
    case Part.Num(x) => n(x)
    case Part.Text(x) => hex.formatHex(utf8(x).toArray)
    case Part.Id(x) => x.toString
    case Part.Hash(x) => x.hex
    case Part.Archive(ArchiveOrigin.Epoch(x)) => "0" + x.toString
    case Part.Archive(ArchiveOrigin.Legacy(x)) => "1" + x.session.toString + n(x.revision)
    case Part.OptionalNum(x) => x.fold("0")(i => "1" + n(i))
    case Part.OptionalId(x) => x.fold("0")(i => "1" + i.toString)
    case Part.Parent(x) => hex.formatHex(utf8(id(x)).toArray)
    case Part.Subject(IndexSubject.Head(i)) => "0" + n(i)
    case Part.Subject(IndexSubject.Publication(x)) => "1" + x.toString
  }
  def id(k: Key): String = (n(k.kind.id.toLong) +: k.parts.map(part)).mkString("!")
  def prefix(kind: Logical, parts: Vector[Part]): String = id(Key(kind,parts)) + "!"
  def alias(l: Link): String = l match {
    case Link.Generation(x) => s"gen:$x"
    case Link.PassageAt(x,i) => s"pa:$x:${n(i)}"
    case Link.PassageId(x,i) => s"pi:$x:$i"
    case Link.PieceId(x,i) => s"piece:$x:$i"
    case Link.Exact(k) => id(k)
  }
  def blockKey(parent: Key, field: ValueField, offset: Long): Key = Key(Logical.ValueBlock,Vector(Part.Parent(parent),Part.Num(field.ordinal),Part.Num(offset)))
  def keyToken(k: Key, binding: Digest): String = encodeCursor(Cursor(k.kind,binding,CursorPosition.Keyset(k)))
  def fromToken(s: String, binding: Digest): Key = {
    val c = decodeCursor(s); c.check(c.kind,binding); c.position.asInstanceOf[CursorPosition.Keyset].last
  }
  private final case class BlockFrame(parent: String, field: Int, offset: Long, data: String)
  private given Codec[BlockFrame] = Codec.forProduct4("parent","field","offset","data")(BlockFrame.apply)(b => (b.parent,b.field,b.offset,b.data))
  final case class Frame(binding: String, hash: String, native: Json)
  given Codec[Frame] = Codec.forProduct3("binding","hash","native")(Frame.apply)(f => (f.binding,f.hash,f.native))
  final case class Prepared(row: Record, value: String, ids: Vector[ClickHouseTransferKindSeam.NativeIdentity],logicalHash: Digest) {
    lazy val frameBytes: Long = utf8(value).size.toLong
    lazy val keyId = id(key(row))
    lazy val unique = ids.map(i => ClickHouseTransferAuthority.claim(i.kind,i.key))
  }
  /** Keep the neutral refusal's code and kind. It is the native census that knows which range
    * of this witnessed row was being processed. No parent key or field value is diagnostic text. */
  def obligationsAt(binding: Digest,row: Record): Vector[BlockObligation] = try ImportClosure.obligations(binding,row) catch {
    case TransferFailure(code,kind,None) => throw TransferFailure(code,kind,Some(rangeOf(key(row))))
  }
  def prepare(row: Record, binding: Digest, family: Logical => ClickHouseTransferKindSeam): Prepared = {
    val native = row match {
      case b: Record.ValueBlock => ClickHouseTransferKindSeam.NativeRow(summon[Codec[BlockFrame]].apply(BlockFrame(keyToken(b.parent,binding),b.field.ordinal,b.offset,
        Base64.getEncoder.encodeToString(b.bytes.toArray))),Vector.empty)
      case r => family(r.kind).stage(r)
    }
    val logical = Digest.hash(encode(row)); val f = Frame(binding.hex,logical.hex,native.document)
    val p = Prepared(row,pack(f),native.identities,logical)
    // This encoding contains only ASCII hex, dashes and separators. Only '!' expands in a URL field.
    check(p.keyId.length.toLong + 2L*p.keyId.count(_ == '!') <= ponygirls.clickhouse.RequestLimits.server.valueBytes,Refusal.Limit,Some(row.kind))
    check(p.unique.distinct.size == p.ids.size,Refusal.Duplicate,Some(row.kind)); p
  }
  def restore(value: String, kind: Logical, binding: Digest, family: Logical => ClickHouseTransferKindSeam): Prepared = try {
    val f = unpack[Frame](value); check(f.binding == binding.hex,Refusal.WrongReservation,Some(kind))
    val row = if (kind == Logical.ValueBlock) {
      val b = f.native.as[BlockFrame].fold(throw _,identity)
      Record.ValueBlock(fromToken(b.parent,binding),ValueField.fromOrdinal(b.field),b.offset,Base64.getDecoder.decode(b.data).toVector)
    } else family(kind).restore(kind,f.native)
    check(row.kind == kind,Refusal.InvalidBytes,Some(kind)); val actual = prepare(row,binding,family)
    check(actual.value == value,Refusal.InvalidBytes,Some(kind)); actual
  } catch { case e: TransferFailure => throw e; case NonFatal(_) => throw TransferFailure(Refusal.InvalidBytes,Some(kind)) }

  /** Bound the request line as well as the number of point keys. Index, alias and claim keys below are
    * ASCII; allow a three-byte URL escape for each character and room for the rest of the statement. */
  def keyPages[A](rows: Vector[A])(address: A => (String,String)): Vector[Vector[A]] = {
    val out = Vector.newBuilder[Vector[A]]; var page = Vector.empty[A]; var chars = 0L
    rows.foreach { r => val (kind,key) = address(r); val n = 3L*(kind.length+key.length)+128L
      if (page.nonEmpty && (page.size == ponygirls.clickhouse.ReadLimits.MaxKeys || chars+n > ponygirls.clickhouse.RequestLimits.server.lineBytes/2)) {
        out += page; page = Vector.empty; chars = 0
      }; page :+= r; chars += n
    }; if (page.nonEmpty) out += page; out.result()
  }
  /** A locator is published only with the named frame. n2 is used to precharge a prefix without its payload. */
  def locators(p: Prepared, name: String, ordinal: Int, digest: Digest, length: Long): Vector[Row] = {
    val cols = Columns.empty.copy(s1 = name,s2 = digest.hex,n1 = ordinal,n2 = length)
    Vector(Row(Index,p.keyId,"",cols)) ++ alternate(p.row).map(l => Row(Alias,alias(l),p.keyId,Columns.empty)) ++
      p.unique.map(empty(Claim,_))
  }
  def address(view: ReadView,l: Link): Option[Row] = l match {
    case Link.Exact(k) => view.get(Index,id(k))
    case other => view.get(Alias,alias(other)).flatMap(r => view.get(Index,r.body))
  }
}
