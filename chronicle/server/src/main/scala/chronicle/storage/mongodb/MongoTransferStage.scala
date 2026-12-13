package chronicle.storage.mongodb

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.ImportClosure.*
import com.mongodb.client.model.Filters
import java.util.HexFormat
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, Index, Query, ReadUnit, Stored, WriteUnit}

/** Separate equality (typed links and product uniqueness) from traversal. Hex preserves unsigned order;
  * ! is strictly below every digit, so a text prefix always precedes its extension, even mid-tuple. */
private[mongodb] object MongoTransferStage {
  val collection = Collection("ch_transfer_stage", Vector(Index("unique", Doc("unique" -> Doc.int(1)), unique = true)))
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
  def id(k: Key): String = (n(k.kind.id) +: k.parts.map(part)).mkString("!")
  def address(l: Link): String = l match {
    case Link.Exact(k) => id(k)
    case Link.Generation(x) => s"gen:$x"
    case Link.PassageAt(x, i) => s"passage-at:$x:${n(i)}"
    case Link.PassageId(x, i) => s"passage-id:$x:$i"
    case Link.PieceId(x, i) => s"piece:$x:$i"
  }
  def kindOf(doc: BsonDocument): Kind = Kind.values.find(_.id == Stored(collection.name, doc).int("kind")).getOrElse(throw TransferFailure(Refusal.InvalidRecord))
  def checked(ok: Boolean, reason: Refusal, k: Kind): Unit = if (!ok) throw TransferFailure(reason, Some(k))
  def limited(ok: Boolean, k: Key): Unit = if (!ok) throw TransferFailure(Refusal.Limit, Some(k.kind), Some(rangeOf(k)))
  def size(doc: BsonDocument): Long = MongoTransferAuthority.size(doc)
  def blockKey(parent: Key, field: ValueField, offset: Long): Key = Key(Kind.ValueBlock, Vector(Part.Parent(parent), Part.Num(field.ordinal), Part.Num(offset)))
  private def blockNative(b: Record.ValueBlock, binding: Digest): BsonDocument = Doc(
    "parent" -> Doc.text(encodeCursor(Cursor(b.parent.kind, binding, CursorPosition.Keyset(b.parent)))),
    "field" -> Doc.int(b.field.ordinal), "offset" -> Doc.long(b.offset), "bytes" -> Doc.bytes(b.bytes.toArray))
  private def restoredBlock(doc: BsonDocument, binding: Digest): Record.ValueBlock = {
    val in = Stored(collection.name, doc); val c = decodeCursor(in.text("parent")); c.check(c.kind, binding)
    Record.ValueBlock(c.position.asInstanceOf[CursorPosition.Keyset].last, ValueField.fromOrdinal(in.int("field")), in.long("offset"), in.bytes("bytes").toVector)
  }
  def envelope(binding: Digest, row: Record, native: MongoTransferKindSeam.NativeRow): BsonDocument = {
    val k = key(row); val position = id(k)
    val identities = Vector(position) ++ alternate(row).map(address) ++ native.identities.map { (name, value) =>
      s"native:${k.kind.id}:${part(Part.Text(name))}:${part(Part.Text(value))}"
    }
    Doc("_id" -> Doc.text(position), "binding" -> Doc.bytes(binding.bytes.toArray), "kind" -> Doc.int(row.kind.id), "row" -> native.document,
      "unique" -> Doc.texts(identities), "links" -> Doc.texts(links(row).map(address)), "frame" -> Doc.bytes(Digest.hash(encode(row)).bytes.toArray))
  }
}

private[mongodb] final class MongoTransferStage(val binding: Digest, family: Kind => MongoTransferKindSeam) {
  import MongoTransferStage.*
  def document(row: Record): BsonDocument = {
    val native = row match {
      case b: Record.ValueBlock => MongoTransferKindSeam.NativeRow(blockNative(b, binding), Vector.empty)
      case other => family(other.kind).stage(other)
    }
    val doc = envelope(binding, row, native)
    limited(size(doc) <= Bounds.Production.bytes, key(row))
    checked(encode(restore(doc)) == encode(row), Refusal.InvalidRecord, row.kind)
    doc
  }
  def restore(doc: BsonDocument): Record = {
    val in = Stored(collection.name, doc); val kind = kindOf(doc)
    checked(in.bytes("binding").toVector == binding.bytes, Refusal.WrongReservation, kind)
    val native = in.nested("row").document
    val row = if (kind == Kind.ValueBlock) restoredBlock(native, binding) else family(kind).restore(kind, native)
    checked(row.kind == kind && id(key(row)) == in.id && Digest.hash(encode(row)).bytes == in.bytes("frame").toVector &&
      in.texts("links") == links(row).map(address), Refusal.ManifestMismatch, kind)
    row
  }

  /** Size check in the projection before fetching a potentially large BSON row. All matches below are _id
    * seeks, contiguous _id ranges, or a point probe of the unique alias index, never unindexed predicates. */
  final class View(unit: ReadUnit, val bounds: Bounds) extends MongoTransferKindSeam.StageView {
    val binding: Digest = MongoTransferStage.this.binding
    private var bytesRead = 0L
    private def find(filter: org.bson.conversions.Bson, ordered: Boolean): Option[BsonDocument] = {
      val sort = if (ordered) Vector(Doc("$sort" -> Doc("_id" -> Doc.int(1)))) else Vector.empty
      val rows = collection.in(unit)
      val filterDoc = filter.toBsonDocument(classOf[BsonDocument], com.mongodb.MongoClientSettings.getDefaultCodecRegistry)
      rows.aggregate(Vector(Doc("$match" -> filterDoc)) ++ sort ++ Vector(Doc("$limit" -> Doc.int(1)),
        Doc("$project" -> Doc("kind" -> Doc.int(1), "bytes" -> Doc("$bsonSize" -> Doc.text("$$ROOT"))))), None).headOption.map { result =>
        val in = Stored(collection.name, result); bytesRead += in.int("bytes")
        checked(bytesRead <= bounds.bytes, Refusal.Limit, kindOf(result))
        rows.get(in.id).getOrElse(throw TransferFailure(Refusal.TargetChanged))
      }
    }
    def after(position: String): Option[BsonDocument] = find(Filters.gt("_id", position), true)
    def byId(position: String): Option[BsonDocument] = find(Filters.eq("_id", position), false)
    def exact(k: Key): Option[BsonDocument] = byId(id(k))
    def get(target: Link): Option[Record] = target match {
      case Link.Exact(k) => exact(k).map(restore)
      case other => find(Filters.eq("unique", address(other)), false).map(restore)
    }
    def next(kind: Kind, prefix: Vector[Part], after: Option[Key]): Option[Record] = {
      checked(after.forall(k => k.kind == kind && k.parts.startsWith(prefix)), Refusal.InvalidCursor, kind)
      val p = id(Key(kind, prefix)); val low = after.fold(Filters.gte("_id", p))(k => Filters.gt("_id", id(k)))
      find(Filters.and(low, Filters.lt("_id", p + "\"")), true).map(restore)
    }
    def group(kind: Kind, prefix: Vector[Part]): Vector[Record] = {
      val rule = family(kind).groups.getOrElse(kind, throw TransferFailure(Refusal.UnrepresentableStaging, Some(kind)))
      checked(prefix.size == rule.prefixParts, Refusal.InvalidCursor, kind)
      val p = id(Key(kind,prefix)); val range = Doc("_id" -> Doc("$gte" -> Doc.text(p), "$lt" -> Doc.text(p + "\"")))
      val rows = collection.in(unit)
      val measured = rows.aggregate(Vector(Doc("$match" -> range),Doc("$limit" -> Doc.int(rule.rows + 1)),
        Doc("$group" -> Doc("_id" -> org.bson.BsonNull.VALUE,"count" -> Doc("$sum" -> Doc.int(1)),
          "bytes" -> Doc("$sum" -> Doc("$bsonSize" -> Doc.text("$$ROOT")))))),None).headOption
      measured.fold(Vector.empty[Record]) { doc =>
        val n = doc.getNumber("count").longValue(); val bytes = doc.getNumber("bytes").longValue()
        checked(n <= rule.rows && bytes <= rule.bytes && bytes <= bounds.bytes - bytesRead,Refusal.Limit,kind)
        bytesRead += bytes
        rows.all(Query(range).sorted(StoredKeys.ascending).limited(rule.rows)).map(restore)
      }
    }
    /** Cleanup does not fetch/decode the payload a second time. Return only ids with the current binding. */
    def firstBlockId(o: BlockObligation): Option[String] = {
      val p = id(Key(Kind.ValueBlock, Vector(Part.Parent(o.parent), Part.Num(o.field.ordinal))))
      val q = Query(Filters.and(Filters.gt("_id", p), Filters.lt("_id", p + "\""))).sorted(StoredKeys.ascending)
      collection.in(unit).first(q.projected(ContentRows.only("_id", "binding"))).map { doc =>
        val in = Stored(collection.name,doc); checked(in.bytes("binding").toVector == binding.bytes, Refusal.WrongReservation, o.parent.kind); in.id
      }
    }
    def block(parent: Key, field: ValueField, offset: Long): Record.ValueBlock =
      exact(blockKey(parent, field, offset)).map(restore).collect { case b: Record.ValueBlock => b }.getOrElse(throw TransferFailure(Refusal.InvalidBytes, Some(parent.kind)))
  }
}
