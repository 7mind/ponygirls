package chronicle.storage.mongodb

import chronicle.TextOrder
import chronicle.storage.transfer.{ExportWitness, Refusal}
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.model.{Aggregates, Filters}
import java.util.UUID
import org.bson.BsonDocument
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Stored}

/** Product-only readback. The order is disposable and can be rebuilt in bounded reads after reopening. */
private[mongodb] final class MongoTransferPublicationTags(order: MongoTransferPublicationTagsOrder.Result) {
  import MongoTransferPublicationTags.*

  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page =
    measured(unit, at, kind, after, bounds).page

  def measured(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Measured = {
    order.witness(unit, at, kind)
    val keys = order.keys(kind)
    render(unit, at, kind, after, bounds, keys)
  }

  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] =
    order.checkProducts(unit, at, after, bounds, order.keys(Kind.PublicationTag))
}

private[mongodb] object MongoTransferPublicationTags {
  import MongoTransferPublicationCore.{ensure, refuse, witness}

  val GroupRows: Int = GenerationDocs.PublicationTagRows
  val NativeBytes: Long = Bounds.Production.bytes
  val Tags: Ordering[String] = TextOrder.codePoints // strictly equivalent to unsigned UTF-8 for valid scalars
  val Parents: Ordering[UUID] = (a, b) => {
    val high = java.lang.Long.compareUnsigned(a.getMostSignificantBits, b.getMostSignificantBits)
    if (high != 0) high else java.lang.Long.compareUnsigned(a.getLeastSignificantBits, b.getLeastSignificantBits)
  }
  def parentKey(kind: Kind, id: UUID): Key = Key(kind, Vector(Part.Id(id)))
  def tagKey(kind: Kind, id: UUID, tag: String): Key = Key(kind, Vector(Part.Id(id), Part.Text(tag)))
  def check(ok: Boolean, code: Refusal, kind: Kind, id: UUID): Unit = ensure(ok, code, kind, Some(parentKey(kind, id)))
  def native[A](kind: Kind, parent: Option[UUID])(read: => A): A = try read catch {
    case error: MongoFailure if error.kind == MongoFailure.Kind.StoredRow => refuse(Refusal.InvalidRecord, kind, parent.map(parentKey(kind, _)))
  }

  /** A flat-stage writer must exist before a nonempty source delta group can be admitted. Inspect the
    * row (not the current target's census): an empty target cannot prove the source has no deltas. */
  def checkSourceDelta(row: Record.TagDelta): Nothing = refuse(Refusal.UnrepresentableStaging, row.kind, Some(key(row)))

  private def admitted(id: UUID, tags: Iterator[String], unique: Boolean): Set[String] = {
    val kind = Kind.PublicationTag
    val actual = scala.collection.mutable.HashSet.empty[String]
    var bytes = 0L
    tags.foreach { tag =>
      check(TagCounts.valid(tag), Refusal.InvalidRecord, kind, id)
      if (!actual(tag)) {
        // Bound conversion and aggregate memory before encoding the string or adding it to the group.
        check(tag.length.toLong * 3L <= NativeBytes && actual.size < GroupRows, Refusal.Limit, kind, id)
        bytes += 2L * tag.length + utf8(tag).size
        check(bytes <= NativeBytes, Refusal.Limit, kind, id)
        actual += tag
      } else check(!unique, Refusal.Duplicate, kind, id)
    }
    actual.toSet
  }

  /** Preflight uses the physical (not resolved) rows it will promote. Passage tags are from closures only.
    * A versioned child contributes none of its piece tags, even from its rewrites. */
  def checkSourcePublicationTags(generation: StoredGeneration, source: Iterator[Record.PublicationTag],
    closed: Iterator[Iterable[String]], pieces: => Iterator[Iterable[String]]): Set[String] = {
    val id = generation.id
    val kind = Kind.PublicationTag
    val actual = admitted(id, source.map { row => check(row.generation == id, Refusal.MissingLink, kind, id); row.tag }, unique = true)
    if (!generation.flat) check(actual == derivePublicationTags(generation, closed, pieces), Refusal.ManifestMismatch, kind, id)
    actual
  }
  def derivePublicationTags(generation: StoredGeneration, closed: Iterator[Iterable[String]], pieces: => Iterator[Iterable[String]]): Set[String] =
    admitted(generation.id, closed.flatten ++ (if (generation.parent.isEmpty) pieces.flatten else Iterator.empty), unique = false)

  /** A point candidate must fit natively as well as canonically. This is the same counted document
    * the promotion will write: one product document and its primary key. */
  def sourceLineageTag(row: Record.LineageTag, bounds: Bounds): BsonDocument = {
    val id = row.lineage
    val kind = Kind.LineageTag
    check(row.pieces > 0L && TagCounts.valid(row.tag), Refusal.InvalidRecord, kind, id)
    // Reject before framing even when the source provides a tag that cannot fit a singleton.
    check(row.tag.length.toLong <= bounds.bytes, Refusal.Limit, kind, id)
    val document = TagCounts.counts.document(id, row.tag, row.pieces)
    check(ContentRows.size(document) <= NativeBytes && encode(row).size.toLong <= bounds.bytes, Refusal.Limit, kind, id)
    document
  }

  final case class Sized(id: String, parent: UUID, bytes: Long)
  private val BytesField = "bytes"
  private val TypeField = "keyType"
  private val Fragment = "fragment"
  private val StringType = "string"
  private val NativeId = Doc.text("$_id")
  private val NativeType = Doc("$type" -> NativeId)
  private val DigestChars = TagCounts.digest("").length
  // The counted key is the longest native locator here. Read one extra code point to detect truncation.
  private val KeyChars = TagCounts.counts.key(new UUID(0L, 0L), "").length
  def sizing(filter: Bson, ask: Int): Seq[Bson] = Seq(Aggregates.`match`(filter), Aggregates.sort(ContentRows.ascending), Aggregates.limit(ask),
    Aggregates.project(Doc("_id" -> Doc.int(0), TypeField -> NativeType, BytesField -> Doc("$bsonSize" -> Doc.text("$$ROOT")),
      Fragment -> Doc("$cond" -> Doc.array(Vector(Doc("$eq" -> Doc.array(Vector(NativeType, Doc.text(StringType)))),
        Doc("$substrCP" -> Doc.array(Vector(NativeId, Doc.int(0), Doc.int(KeyChars + 1)))), Doc.text("")))))))

  /** A string `$gt` cannot see BSON types above strings. One descending index probe checks that tail;
    * the initial ascending sizing batch checks the other end. Neither sends a raw key to the caller. */
  def stringTail(unit: ReadUnit, collection: Collection, kind: Kind): Unit = {
    val tail = collection.in(unit).aggregate(Seq(Aggregates.sort(Doc("_id" -> Doc.int(-1))), Aggregates.limit(1),
      Aggregates.project(Doc("_id" -> Doc.int(0), TypeField -> NativeType))), None)
    ensure(tail.forall(Stored(collection.name, _).text(TypeField) == StringType), Refusal.InvalidRecord, kind)
  }

  /** Checked before a locator is kept or used for a point lookup. A counted key must still match its
    * payload's digest, which is checked once the bounded payload is read. */
  def physicalParent(collection: Collection, id: String): UUID = {
    def uuid(text: String): UUID = ContentRows.uuid(collection, "_id", text)
    if (id.length > KeyChars) ContentRows.broken(collection, "_id")
    if (collection == TagCounts.counts.collection || collection == TagCounts.deltas.collection) {
      val parts = ContentRows.parts(collection, id, 2)
      if (parts(1).length != DigestChars || !parts(1).forall(c => (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) ContentRows.broken(collection, "_id")
      uuid(parts(0))
    } else if (collection == PassageDocs.collection || collection == PieceDocs.collection || collection == Revisions.collection) {
      val parts = ContentRows.parts(collection, id, 2)
      ContentRows.int(collection, parts(1))
      uuid(parts(0))
    } else if (collection == StagedDocs.collection) {
      val parts = ContentRows.parts(collection, id, 2)
      uuid(parts(1))
      uuid(parts(0))
    } else if (collection == Leftovers.collection) {
      val parts = id.split(Keys.Separator, -1)
      parts.toList match {
        case owner :: Leftovers.RangeKind :: origin :: point :: Nil => uuid(origin); ContentRows.long(collection, point); uuid(owner)
        case owner :: (Leftovers.StagedKind | Leftovers.LineageKind | Leftovers.RebuiltKind) :: origin :: Nil => uuid(origin); uuid(owner)
        case _ => ContentRows.broken(collection, "_id")
      }
    } else uuid(id)
  }

  def sized(unit: ReadUnit, collection: Collection, filter: Bson, ask: Int, kind: Kind, parent: Option[UUID]): Vector[Sized] =
    collection.in(unit).aggregate(sizing(filter, ask), None).map { doc =>
      val value = Stored(collection.name, doc)
      ensure(value.text(TypeField) == StringType, Refusal.InvalidRecord, kind, parent.map(parentKey(kind, _)))
      val id = value.text(Fragment)
      Sized(id, native(kind, parent)(physicalParent(collection, id)), value.int(BytesField).toLong)
    }
  def filter(after: Option[String], prefix: Option[UUID]): Bson = (after, prefix) match {
    case (None, None) => new BsonDocument()
    case (Some(last), None) => Filters.gt("_id", last)
    case (None, Some(id)) => Keys.under(Keys.id(id))
    case (Some(last), Some(id)) => Filters.and(Keys.under(Keys.id(id)), Filters.gt("_id", last))
  }

  final class Budget(limit: Long) {
    private var bytes = 0L
    private var rows = 0
    def readBytes: Long = bytes
    def fetched: Int = rows
    def fits(row: Sized): Boolean = row.bytes > 0 && row.bytes <= limit - bytes
    def take(unit: ReadUnit, collection: Collection, row: Sized, kind: Kind, id: UUID): BsonDocument = {
      check(fits(row), Refusal.Limit, kind, id)
      bytes += row.bytes
      rows += 1
      collection.in(unit).get(row.id).getOrElse(refuse(Refusal.MissingLink, kind, Some(parentKey(kind, id))))
    }
  }

  /** Only keys and their native parent are retained. For 48 the frame has no non-key payload. For 49/50
    * the digest suffix is determined by the verified parent/tag, but the count is read afresh. */
  type Groups = scala.collection.immutable.TreeMap[UUID, scala.collection.immutable.TreeSet[String]]
  def emptyGroups: Groups = scala.collection.immutable.TreeMap.empty(using Parents)
  def emptyGroup: scala.collection.immutable.TreeSet[String] = scala.collection.immutable.TreeSet.empty(using Tags)

  final case class Measured(page: Page, sized: Int, fetched: Int, nativeBytes: Long, frameBytes: Long)

  private def render(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds, keys: Groups): Measured = {
    val last = after.map { cursor =>
      cursor.check(kind, at.snapshot)
      cursor.position match {
        case CursorPosition.Keyset(Key(_, Vector(Part.Id(id), Part.Text(tag)))) if keys.get(id).exists(_.contains(tag)) => id -> tag
        case _ => refuse(Refusal.InvalidCursor, kind)
      }
    }
    val groups = last.fold(keys.iterator)((id, _) => keys.iteratorFrom(id))
    val input = groups.flatMap { (id, tags) =>
      val choices = last.filter(_._1 == id).fold(tags.iterator)((_, tag) => tags.iteratorFrom(tag).drop(1))
      choices.map(id -> _)
    }.buffered
    val output = Vector.newBuilder[Record]
    val budget = new Budget(NativeBytes)
    var sizedRows = 0
    var count = 0
    var frameBytes = 0L
    var previous = Option.empty[Key]
    var cut = false
    while (!cut && count < bounds.records && input.hasNext) {
      val (id, tag) = input.head
      val candidate = kind match {
        case Kind.PublicationTag => Some(Record.PublicationTag(id, tag))
        case Kind.LineageTag | Kind.TagDelta =>
          val counted = if (kind == Kind.LineageTag) TagCounts.counts else TagCounts.deltas
          val address = counted.key(id, tag)
          val size = sized(unit, counted.collection, Filters.eq("_id", address), 1, kind, Some(id)).headOption
            .getOrElse(refuse(Refusal.MissingLink, kind, Some(parentKey(kind, id))))
          sizedRows += 1
          if (!budget.fits(size)) None else {
            val document = budget.take(unit, counted.collection, size, kind, id)
            val (found, amount) = native(kind, Some(id))(counted.checked(id, document))
            check(found == tag && size.id == address, Refusal.InvalidRecord, kind, id)
            Some(if (kind == Kind.LineageTag) Record.LineageTag(id, found, amount) else Record.TagDelta(id, found, amount))
          }
        case _ => refuse(Refusal.InvalidRecord, kind)
      }
      candidate.map(row => row -> encode(row).size.toLong) match {
        case Some((row, bytes)) if bytes <= bounds.bytes - frameBytes =>
          input.next()
          count += 1
          frameBytes += bytes
          output += row
          previous = Some(key(row))
        case _ =>
          check(count > 0, Refusal.Limit, kind, id)
          cut = true
      }
    }
    val result = Page(output.result(), previous.filter(_ => input.hasNext).map(key => Cursor(kind, at.snapshot, CursorPosition.Keyset(key))))
    result.check(kind, after, at.snapshot, bounds)
    Measured(result, sizedRows, budget.fetched, budget.readBytes, frameBytes)
  }

  final class NativeDeltas private[MongoTransferPublicationTags](snapshot: Digest, order: Groups, val preparationRows: Int, val preparationBytes: Long) {
    def page(unit: ReadUnit, at: ExportWitness.Target, after: Option[Cursor], bounds: Bounds): Measured = {
      witness(unit, at, Kind.TagDelta)
      ensure(snapshot == at.snapshot, Refusal.TargetChanged, Kind.TagDelta)
      render(unit, at, Kind.TagDelta, after, bounds, order)
    }
  }

  /** A bounded parent preparation for the signed-row page path, not wire eligibility. Only the kind-40
    * unit can make a stage eligible. The batch is sized before any of its documents cross the wire. */
  def prepareNativeDeltas(unit: ReadUnit, at: ExportWitness.Target, parent: UUID): NativeDeltas = {
    val kind = Kind.TagDelta
    witness(unit, at, kind)
    val counted = TagCounts.deltas
    val prefix = filter(None, Some(parent))
    val sizedRows = sized(unit, counted.collection, prefix, GroupRows + 1, kind, Some(parent))
    val bytes = sizedRows.map(_.bytes).sum
    check(sizedRows.size <= GroupRows && bytes <= NativeBytes, Refusal.Limit, kind, parent)
    val docs = counted.collection.in(unit).all(Query(prefix).sorted(ContentRows.ascending).limited(GroupRows + 1))
    check(docs.size == sizedRows.size, Refusal.ManifestMismatch, kind, parent)
    val tags = docs.zip(sizedRows).foldLeft(emptyGroup) { case (known, (doc, expected)) =>
      val (tag, _) = native(kind, Some(parent))(counted.checked(parent, doc))
      check(counted.key(parent, tag) == expected.id, Refusal.ManifestMismatch, kind, parent)
      check(!known(tag), Refusal.Duplicate, kind, parent)
      known + tag
    }
    new NativeDeltas(at.snapshot, if (tags.isEmpty) emptyGroups else emptyGroups.updated(parent, tags), docs.size, bytes)
  }
}
