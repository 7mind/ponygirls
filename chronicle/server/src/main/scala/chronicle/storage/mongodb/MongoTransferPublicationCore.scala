package chronicle.storage.mongodb

import chronicle.storage.transfer.{ExportWitness, Manifest, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.model.{Aggregates, Filters}
import java.util.UUID
import org.bson.BsonDocument
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, MongoFailure, MongoStore, Query, ReadUnit, Stored}
import ponygirls.retrieval.ManifestVectorForm
import scala.collection.mutable

/** `retiredWithoutJob`: whether a retired generation (identity only; no reader serves it) may be read without the publishing job that the
  * transfer's Job record names. A reader that is only a codec check of a native store keeps it; the importer's own readback, which decides
  * whether the source may be retired, passes `false` at both of its sites and then refuses it like any other generation.
  *
  * Readback only. The caller opens the short majority read and authenticates the target witness. No data
  * is read or written on the importer stage. The optional prepared order contains locators, not records. */
private[mongodb] final class MongoTransferPublicationCore(order: Option[MongoTransferPublicationCore.Order] = None, retiredWithoutJob: Boolean = true) {
  import MongoTransferPublicationCore.*

  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page = checked(kind) {
    witness(unit, at, kind)
    after.foreach(_.check(kind, at.snapshot))
    val last = after.map(_.position match {
      case CursorPosition.Keyset(key) => key
      case _ => refuse(Refusal.InvalidCursor, kind)
    })
    def directory: Order = order.filter(_.snapshot == at.snapshot).getOrElse(refuse(Refusal.NotReady, kind))
    val room = new NativeRoom
    val rows = kind match {
      case Kind.StagedGeneration => noStage(unit); Iterator.empty
      case Kind.Generation => generations(unit, last, bounds.records + 1, room, retiredWithoutJob)
      case Kind.Passage => passages(unit, last, bounds.records + 1, room)
      case Kind.Interval => directory.intervals.after(last).take(bounds.records + 1).map { (key, address) =>
        val row = GenerationDocs.locatedInterval(unit, address)
        ensure(Manifest.key(row) == key, Refusal.InvalidInterval, kind, Some(key))
        row
      }
      case Kind.Span => spans(unit, directory, last, bounds.records + 1, room)
      case Kind.Context => contexts(unit, directory, last, bounds.records + 1, room)
      case _ => refuse(Refusal.InvalidRecord, kind)
    }
    build(kind, at.snapshot, after, bounds, rows)
  }

  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = {
    witness(unit, at, Kind.Generation)
    ensure(order.exists(_.snapshot == at.snapshot), Refusal.NotReady, Kind.Generation)
    MongoTransferPublicationCoreCoverage.step(unit, at, after, bounds)
  }

  /** A value window in the product parent's actual rendered value. Kind 57's merge is outside this reader. */
  def block(unit: ReadUnit, at: ExportWitness.Target, parent: Key, field: ValueField, offset: Long): Record.ValueBlock = checked(parent.kind) {
    witness(unit, at, parent.kind)
    ensure(offset >= 0L && offset % BlockBytes == 0L, Refusal.InvalidBytes, parent.kind, Some(parent))
    val values = (parent.kind, parent.parts, field) match {
      case (Kind.Generation, Vector(Part.Id(source), Part.Id(id)), ValueField.Cut) =>
        val document = found(unit, GenerationDocs.collection, id.toString, parent)
        val generation = GenerationDocs.generation(document)
        ensure(generation.source == source && generation.published && generation.version.nonEmpty, Refusal.MissingLink, parent.kind, Some(parent))
        GenerationDocs.cut(document).map { text =>
          GenerationDocs.restored(text, generation.source, generation.id)
          semantic(text, parent)._2
        }
      case (Kind.Passage, Vector(Part.Id(origin), Part.Num(position), Part.Id(id)), _) if position >= 0 && position <= Int.MaxValue =>
        publishedOrigin(unit, origin, parent)
        val payload = PassageDocs.checked(found(unit, PassageDocs.collection, PassageDocs.key(origin, position.toInt), parent))
        ensure(payload.info.id == id, Refusal.MissingLink, parent.kind, Some(parent))
        field match {
          case ValueField.Summary => Some(utf8(payload.initial))
          case ValueField.Payload => Some(semantic(payload.json, parent)._2)
          case _ => None
        }
      case _ => None
    }
    val raw = values.getOrElse(refuse(Refusal.InvalidBytes, parent.kind, Some(parent)))
    ensure(raw.size > BlockBytes && offset < raw.size.toLong, Refusal.InvalidBytes, parent.kind, Some(parent))
    Record.ValueBlock(parent, field, offset, raw.slice(offset.toInt, math.min(raw.size.toLong, offset + BlockBytes).toInt))
  }
}

private[mongodb] object MongoTransferPublicationCore {
  def refuse(code: Refusal, kind: Kind, key: Option[Key] = None): Nothing = throw TransferFailure(code, Some(kind), key.map(rangeOf))
  def ensure(ok: Boolean, code: Refusal, kind: Kind, key: Option[Key] = None): Unit = if (!ok) refuse(code, kind, key)
  def checked[A](kind: Kind)(read: => A): A = try read catch {
    case e: MongoFailure if e.kind == MongoFailure.Kind.StoredRow => refuse(Refusal.InvalidRecord, kind)
  }
  def witness(unit: ReadUnit, at: ExportWitness.Target, kind: Kind): Unit =
    ensure(unit.head == at.head.generation && at.reservation.target == at.head.target, Refusal.TargetChanged, kind)

  def noStage(unit: ReadUnit): Unit = {
    val first = StagedDocs.collection.in(unit).first(Query.all.sorted(ContentRows.ascending).projected(ContentRows.only("generation")))
    first.foreach { doc =>
      val id = PublicationRows.id(StagedDocs.collection, Stored(StagedDocs.collection.name, doc), "generation")
      refuse(Refusal.UnrepresentableStaging, Kind.StagedGeneration, Some(Key(Kind.StagedGeneration, Vector(Part.Id(id)))))
    }
  }
  private val DocumentLimit = MongoStore.DocumentBytes
  private final class NativeFull(val key: Key) extends RuntimeException(null, null, false, false)
  private final class NativeRoom {
    private var remaining = Bounds.Production.bytes
    def take(bytes: Long, key: Key): Unit = {
      if (bytes > remaining) throw new NativeFull(key)
      remaining -= bytes
    }
  }
  private def charged(document: BsonDocument, key: Key): Unit =
    ensure(ContentRows.size(document) <= DocumentLimit, Refusal.Limit, key.kind, Some(key))
  private def found(unit: ReadUnit, collection: Collection, id: String, key: Key, room: Option[NativeRoom] = None): BsonDocument = {
    val rows = collection.in(unit)
    val size = rows.aggregate(Seq(Aggregates.`match`(Filters.eq("_id", id)),
      Aggregates.project(Doc("bytes" -> Doc("$bsonSize" -> Doc.text("$$ROOT"))))), None)
      .headOption.map(row => Stored(collection.name, row).int("bytes"))
      .getOrElse(refuse(Refusal.MissingLink, key.kind, Some(key)))
    ensure(size <= DocumentLimit, Refusal.Limit, key.kind, Some(key))
    room.foreach(_.take(size, key))
    val doc = rows.get(id).getOrElse(refuse(Refusal.MissingLink, key.kind, Some(key)))
    charged(doc, key)
    doc
  }
  private def publishedOrigin(unit: ReadUnit, origin: UUID, key: Key): Unit = {
    val published = GenerationDocs.ownsPublishedPayload(unit, origin).getOrElse {
      noStage(unit)
      refuse(Refusal.MissingLink, key.kind, Some(key))
    }
    ensure(published, Refusal.UnrepresentableStaging, key.kind, Some(key))
  }
  private def semantic(text: String, key: Key): (io.circe.Json, Bytes) = {
    val json = io.circe.parser.parse(text).getOrElse(refuse(Refusal.InvalidRecord, key.kind, Some(key)))
    // These are product integers (passage coordinates or cut counters), not arbitrary exponents
    // that could expand without bound in the canonical JSON renderer.
    val todo = mutable.ArrayDeque(json)
    while (todo.nonEmpty) todo.removeLast().fold((), _ => (), number => {
      ensure(number.toLong.nonEmpty, Refusal.InvalidRecord, key.kind, Some(key))
    }, _ => (), _.foreach(todo.append(_)), _.values.foreach(todo.append(_)))
    val raw = canonicalJson(json)
    ensure(raw.size <= DocumentLimit, Refusal.Limit, key.kind, Some(key))
    json -> raw
  }
  private def value(form: ValueForm, raw: Bytes)(inline: => Value): Value =
    if (raw.size > BlockBytes) Value.Blocked(form, ValueRef(raw.size.toLong, Digest.hash(raw))) else inline
  private def jsonValue(text: String, key: Key): Value = {
    val (json, raw) = semantic(text, key)
    value(ValueForm.SemanticJson, raw)(Value.SemanticJson(json))
  }
  def generation(document: BsonDocument): Record.Generation = {
    val gen = GenerationDocs.generation(document)
    val key = Key(Kind.Generation, Vector(Part.Id(gen.source), Part.Id(gen.id)))
    charged(document, key)
    ensure(gen.published, Refusal.UnrepresentableStaging, key.kind, Some(key))
    ensure(gen.revision > 0 && gen.passages >= 0 && gen.pieces >= 0, Refusal.InvalidRecord, key.kind, Some(key))
    // Decoding an old cut for its stored boundary alone does not publish or resume any run. The parser's
    // namespace is not part of the cut's encoding, and is never written back into this generation.
    val lastWindow = GenerationDocs.lastWindow(document, gen.source, gen.id)
    val lineage = gen.version.map { v =>
      Lineage(gen.lineage, v, gen.parent, lastWindow, GenerationDocs.cut(document).map(jsonValue(_, key)), gen.pieces.toLong)
    }
    Record.Generation(GenerationId(gen.source, gen.id), gen.revision, gen.profile, gen.formatLabel, gen.passages.toLong, gen.retired, gen.publishingRun, lineage)
  }
  private def generations(unit: ReadUnit, after: Option[Key], limit: Int, room: NativeRoom, retiredWithoutJob: Boolean): Iterator[Record.Generation] = {
    val collection = GenerationDocs.collection.in(unit)
    def find(filter: Bson, count: Int): Vector[BsonDocument] = collection.all(Query(filter).sorted(GenerationDocs.BySource.keys)
      .hinted(GenerationDocs.BySource.keys).projected(ContentRows.only("source")).limited(count))
    val documents = after match {
      case None => find(new BsonDocument(), limit)
      case Some(Key(_, Vector(Part.Id(source), Part.Id(id)))) =>
        val same = find(Filters.and(Filters.eq("source", source.toString), Filters.gt("_id", id.toString)), limit)
        if (same.size == limit) same else same ++ find(Filters.gt("source", source.toString), limit - same.size)
      case _ => refuse(Refusal.InvalidCursor, Kind.Generation)
    }
    documents.iterator.map { address =>
      val store = GenerationDocs.collection
      val row = Stored(store.name, address)
      val id = ContentRows.uuid(store, "_id", row.id)
      val key = Key(Kind.Generation, Vector(Part.Id(PublicationRows.id(store, row, "source")), Part.Id(id)))
      val document = found(unit, store, row.id, key, Some(room))
      val record = generation(document)
      ensure(Manifest.key(record) == key, Refusal.InvalidRecord, key.kind, Some(key))
      // A mark of the half form is the fact of a generation that its source POINTS at (the readback of the search family compares it with the
      // installation); on any other generation, a historical or an orphan one, it is none that an import writes.
      // The publishing job is the job that the transfer's own Job record names for the generation's source, revision and profile (as
      // the native lookup resolves it); none for a generation without a run. A stored job that differs, is absent where one is named,
      // or stands beside no run is none that an import writes.
      val stored = GenerationDocs.generation(document)
      val named = record.run.flatMap(_ => DecisionLookup.publishingJob(unit, stored.copy(publishingJob = None)).map(_.id))
      // Only a reader that asks for it (not the importer's) lets a retired generation carry no job where one is named; another job, or one beside no run, never.
      ensure(stored.publishingJob == named || (retiredWithoutJob && stored.retired && record.run.nonEmpty && stored.publishingJob.isEmpty), Refusal.ManifestMismatch, key.kind, Some(key))
      if (GenerationDocs.pieceForm(document) != ManifestVectorForm.Float32) {
        val owner = Sources.source(found(unit, Sources.collection, record.id.session.toString, key, Some(room)))
        ensure(!owner.tombstone && owner.published.exists(_.generation == record.id.id), Refusal.ManifestMismatch, key.kind, Some(key))
      }
      record
    }
  }
  private def passages(unit: ReadUnit, after: Option[Key], limit: Int, room: NativeRoom): Iterator[Record.Passage] = {
    val seek = after.map {
      case key @ Key(_, Vector(Part.Id(origin), Part.Num(ordinal), Part.Id(id))) if ordinal >= 0 && ordinal <= Int.MaxValue =>
        val at = PassageDocs.key(origin, ordinal.toInt)
        val row = PassageDocs.collection.in(unit).first(Query.id(at).projected(PassageDocs.identityFields))
        ensure(row.exists(PassageDocs.identity(_) == id), Refusal.InvalidCursor, Kind.Passage, Some(key))
        at
      case _ => refuse(Refusal.InvalidCursor, Kind.Passage)
    }
    native(unit, PassageDocs.collection, seek, limit, Some(PassageDocs.identityFields)).iterator.map { address =>
      val (origin, ordinal) = PassageDocs.named(address)
      val key = Key(Kind.Passage, Vector(Part.Id(origin), Part.Num(ordinal), Part.Id(PassageDocs.identity(address))))
      publishedOrigin(unit, origin, key)
      passage(found(unit, PassageDocs.collection, PassageDocs.key(origin, ordinal), key, Some(room)))
    }
  }
  def passage(document: BsonDocument): Record.Passage = {
    val parsed = PassageDocs.checked(document)
    val key = Key(Kind.Passage, Vector(Part.Id(parsed.origin), Part.Num(parsed.info.ordinal), Part.Id(parsed.info.id)))
    charged(document, key)
    val raw = utf8(parsed.initial)
    Record.Passage(parsed.origin, parsed.info.ordinal, parsed.info.id, value(ValueForm.Opaque, raw)(Value.Opaque(raw)), jsonValue(parsed.json, key), parsed.info.spanCount)
  }
  private def ranged(unit: ReadUnit, under: Bson, after: Option[String], limit: Int): Vector[BsonDocument] = {
    val filter = after.fold(under)(id => Filters.and(under, Filters.gt("_id", id)))
    SpanDocs.collection.in(unit).aggregate(Seq(Aggregates.`match`(filter), Aggregates.sort(ContentRows.ascending), Aggregates.limit(limit),
      Aggregates.project(Doc("bytes" -> Doc("$bsonSize" -> Doc.text("$$ROOT"))))), None)
  }
  private def rangedPayload(unit: ReadUnit, locator: BsonDocument, key: Key, room: NativeRoom): BsonDocument = {
    val meta = Stored(SpanDocs.collection.name, locator)
    val bytes = meta.int("bytes")
    ensure(bytes <= DocumentLimit, Refusal.Limit, key.kind, Some(key))
    room.take(bytes, key)
    SpanDocs.collection.in(unit).get(meta.id).getOrElse(refuse(Refusal.TargetChanged, key.kind, Some(key)))
  }
  private def point(span: chronicle.api.PassageSourceSpan, key: Key): SpanBytes = {
    ensure(span.messagePosition >= 0 && span.start >= 0 && span.end > span.start, Refusal.InvalidBytes, key.kind, Some(key))
    SpanBytes(span.messageId, span.messagePosition, span.start, span.end)
  }
  private def spans(unit: ReadUnit, order: Order, after: Option[Key], limit: Int, room: NativeRoom): Iterator[Record.Span] = {
    val prefix = after.map(k => k.copy(parts = k.parts.take(2)))
    order.spans.from(prefix).flatMap { (address, ordinal) =>
      val Vector(Part.Id(origin), Part.Id(passage)) = address.parts: @unchecked
      val seek = after.filter(_ => prefix.contains(address)).map(_.parts.last match {
        case Part.Num(ordinalInPassage) if ordinalInPassage >= 0L => SpanDocs.key(origin, ordinal, ordinalInPassage)
        case _ => refuse(Refusal.InvalidCursor, Kind.Span, after)
      })
      ranged(unit, Keys.under(Keys.id(origin), Keys.number(ordinal)), seek, limit).iterator.map { doc =>
        val at = SpanDocs.position(doc)
        val key = Key(Kind.Span, address.parts :+ Part.Num(at.ordinal))
        ensure(at.origin == origin && at.passage.contains(ordinal), Refusal.InvalidRecord, Kind.Span, Some(key))
        val stored = rangedPayload(unit, doc, key, room)
        Record.Span(origin, passage, at.ordinal, point(SpanDocs.span(stored), key))
      }
    }
  }
  private def contexts(unit: ReadUnit, order: Order, after: Option[Key], limit: Int, room: NativeRoom): Iterator[Record.Context] = {
    val prefix = after.map(k => k.copy(parts = k.parts.take(1)))
    order.contexts.from(prefix).flatMap { (address, origin) =>
      val seek = after.filter(_ => prefix.contains(address)).map(_.parts.last match {
        case Part.Num(ordinal) if ordinal >= 0L => SpanDocs.contextKey(origin, ordinal)
        case _ => refuse(Refusal.InvalidCursor, Kind.Context, after)
      })
      ranged(unit, Keys.under(Keys.id(origin), Keys.text("context")), seek, limit).iterator.map { doc =>
        val at = SpanDocs.position(doc)
        val key = Key(Kind.Context, address.parts :+ Part.Num(at.ordinal))
        ensure(at.origin == origin && at.passage.isEmpty, Refusal.InvalidRecord, Kind.Context, Some(key))
        val raw = rangedPayload(unit, doc, key, room)
        Record.Context(origin, at.ordinal, point(SpanDocs.context(raw)._2, key))
      }
    }
  }
  private def build(kind: Kind, snapshot: Digest, after: Option[Cursor], bounds: Bounds, input: Iterator[Record]): Page = {
    val rows = Vector.newBuilder[Record]
    var bytes = 0L
    var count = 0
    var next = Option.empty[Key]
    var more = false
    while (!more && input.hasNext) {
      if (count == bounds.records) more = true else try {
        val row = input.next()
        val key = Manifest.key(row)
        val charge = encode(row).size.toLong
        if (charge > bounds.bytes - bytes) {
          ensure(count > 0, Refusal.Limit, kind, Some(key))
          more = true
        } else {
          bytes += charge
          count += 1
          next = Some(key)
          rows += row
        }
      } catch {
        case full: NativeFull =>
          ensure(count > 0, Refusal.Limit, kind, Some(full.key))
          more = true
      }
    }
    val page = Page(rows.result(), next.filter(_ => more).map(k => Cursor(kind, snapshot, CursorPosition.Keyset(k))))
    page.check(kind, after, snapshot, bounds)
    page
  }
  def native(unit: ReadUnit, collection: Collection, after: Option[String], limit: Int, projection: Option[Bson] = None): Vector[BsonDocument] = {
    val q = Query(after.fold[Bson](new BsonDocument())(Filters.gt("_id", _))).sorted(ContentRows.ascending).limited(limit)
    collection.in(unit).all(projection.fold(q)(q.projected))
  }

  final class Seek[A](entries: Vector[(Key, A)]) {
    private def find(key: Key, strict: Boolean): Int = {
      var lo = 0
      var hi = entries.size
      while (lo < hi) {
        val mid = (lo + hi) >>> 1
        val compared = keyOrder.compare(entries(mid)._1, key)
        if (compared < 0 || (strict && compared == 0)) lo = mid + 1 else hi = mid
      }
      lo
    }
    def after(key: Option[Key]): Iterator[(Key, A)] = (key.fold(0)(find(_, strict = true)) until entries.size).iterator.map(entries)
    def from(key: Option[Key]): Iterator[(Key, A)] = (key.fold(0)(find(_, strict = false)) until entries.size).iterator.map(entries)
  }
  final case class Order(snapshot: Digest, intervals: Seek[GenerationDocs.IntervalLocation], spans: Seek[Int], contexts: Seek[UUID])
}
