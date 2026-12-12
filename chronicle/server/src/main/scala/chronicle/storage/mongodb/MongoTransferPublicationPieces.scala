package chronicle.storage.mongodb

import chronicle.{PostgresTransferFrozenBudget, Wire as ProductWire}
import chronicle.api.Chunk
import chronicle.storage.transfer.{ExportWitness, Manifest, Refusal, TransferFailure}
import chronicle.storage.transfer.ImportClosure.BlockObligation
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.model.{Aggregates, Filters}
import java.nio.ByteBuffer
import java.util.UUID
import org.bson.{BsonBinary, BsonDocument, BsonNull, BsonValue, UuidRepresentation}
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, MongoStore, Query, ReadUnit, Stored}
import scala.collection.mutable

/** Product-only view: every call uses the caller's short snapshot at the same witnessed head. */
private[mongodb] object MongoTransferPublicationPieces {
  import MongoTransferPublicationCore.{ensure, refuse, witness}

  val OriginLimit = 100000
  private val NativeLimit = Bounds.Production.bytes
  private val ScanRow = 64L                    // key and presence in a sparse seek
  private val LocatorRow = 36L                 // BSON document of one binary UUID and one Int32
  private val LinkWork = 256L * Bounds.Production.records
  val GapLimit: Int = ((NativeLimit - 2L * (OriginLimit + 1) * LocatorRow - LinkWork) / (2L * ScanRow) - 2L).toInt
  private val Probe = "n"
  private val ChunkId = "i"
  private val Ordinal = "o"
  private val KeyBytes = "k"
  private val OriginEnd = (Keys.Separator.head + 1).toChar.toString
  private val ZeroId = new UUID(0L, 0L)
  private val OrdinalOffset = ZeroId.toString.length + Keys.Separator.length
  private val OrdinalDigits = PieceDocs.key(ZeroId, 0).length - OrdinalOffset
  private val GenerationFields = ContentRows.only(GenerationDocs.HeldField, "source", "profile", "format", "lineage", "run", "job", "revision",
    "passages", "pieces", "version", "parent", "retired")
  private val ValuePrefix = "{\"id\":\""

  private def op(name: String, args: BsonValue*): BsonDocument = Doc(name -> Doc.array(args))
  private def field(name: String): BsonValue = Doc.text("$" + name)
  private def stage(name: String, value: BsonValue): BsonDocument = Doc(name -> value)
  private val Yes = Doc.int(1)
  private val No = Doc.int(0)
  private val NilValue = BsonNull.VALUE

  private final class NativeFull(val key: Key) extends RuntimeException(null, null, false, false)
  private def native[A](run: => A): A = try run catch {
    case full: NativeFull => refuse(Refusal.Limit, full.key.kind, Some(full.key))
  }
  private def checked[A](kind: Kind, key: Option[Key] = None)(run: => A): A = try run catch {
    case e: ponygirls.mongodb.MongoFailure if e.kind == ponygirls.mongodb.MongoFailure.Kind.StoredRow => refuse(Refusal.InvalidRecord, kind, key)
    case e: TransferFailure if e.range.isEmpty && key.nonEmpty => refuse(e.code, kind, key)
  }
  private def linkRange(origin: UUID): Key = Key(Kind.PieceLink, Vector(Part.Id(origin)))
  private def pieceKey(id: PieceId): Key = Key(Kind.Piece, Vector(Part.Id(id.origin), Part.Num(id.ordinal), Part.Id(id.id)))
  private def pieceRef(origin: UUID, ordinal: Int): Key = Key(Kind.Piece, Vector(Part.Id(origin), Part.Num(ordinal)))
  private def pieceId(key: Key): PieceId = key.parts match {
    case Vector(Part.Id(origin), Part.Num(ordinal), Part.Id(id)) if ordinal >= 0L && ordinal <= Int.MaxValue => PieceId(origin, ordinal.toInt, id)
    case _ => refuse(Refusal.InvalidCursor, key.kind, Some(key))
  }
  private def before(after: Option[Cursor], kind: Kind, at: ExportWitness.Target): Option[Key] = after.map { cursor =>
    cursor.check(kind, at.snapshot)
    cursor.position match {
      case CursorPosition.Keyset(key) => key
      case _ => refuse(Refusal.InvalidCursor, kind)
    }
  }

  /** Preflight merges one frozen origin from 46 and 47 by identity, not by their different row orders.
    * Empty origins are never a native visit. These checks take counts from the merge, not a seal's summary. */
  def admitOrigin(origin: UUID, pieces: Long, links: Long): Unit = {
    val key = linkRange(origin)
    ensure(0L <= links && links <= pieces, Refusal.InvalidDensity, key.kind, Some(key))
    ensure(links == 0L || pieces <= OriginLimit, Refusal.Limit, key.kind, Some(key))
  }
  def admitGap(pieces: Long, following: Option[UUID]): Unit =
    ensure(0L <= pieces && pieces <= GapLimit, Refusal.Limit, Kind.PieceLink,
      Some(linkRange(following.getOrElse(new UUID(-1L, -1L)))))

  final case class OriginCensus(id: UUID, pieces: Long, links: Long, beforeFirstLink: Long)
  /** `beforeFirstLink` counts pieces below the lowest linked ordinal, not the ordinal itself. After an
    * emitting partition is consumed, the native seek starts above its entire prefix. */
  def admitOrder(origins: Iterator[OriginCensus]): Unit = {
    var gaps = 0L
    var prior = Option.empty[UUID]
    origins.foreach { o =>
      val key = linkRange(o.id)
      admitOrigin(o.id, o.pieces, o.links)
      ensure(prior.forall(compareUuid(_, o.id) < 0) && o.beforeFirstLink >= 0L && o.beforeFirstLink <= o.pieces - o.links &&
        (o.links > 0L || o.beforeFirstLink == o.pieces), Refusal.InvalidDensity, key.kind, Some(key))
      val sum = o.beforeFirstLink.min(GapLimit.toLong + 1L)
      gaps = (gaps + sum).min(GapLimit.toLong + 1L)
      if (o.links > 0L) { admitGap(gaps, Some(o.id)); gaps = 0L }
      prior = Some(o.id)
    }
    admitGap(gaps, None)
  }

  final case class Measured(page: Page, locatorVisits: Long, locatorBson: Long, gapVisits: Long, nativeBytes: Long)
  private final class Work(unit: ReadUnit) {
    var locatorVisits = 0L
    var locatorBson = 0L
    var gapVisits = 0L
    private var bytes = 0L
    def allocated: Long = bytes
    def debit(n: Long, key: Key): Unit = {
      ensure(n >= 0, Refusal.InvalidRecord, key.kind, Some(key))
      if (n > NativeLimit - bytes) throw new NativeFull(key)
      bytes += n
    }
    private val sized = Aggregates.project(Doc("_id" -> No, Probe -> Doc("$bsonSize" -> Doc.text("$$ROOT"))))
    private def find(collection: Collection, id: String, key: Key, projection: Option[Bson]): Option[BsonDocument] = {
      val table = collection.in(unit)
      val pipeline = Vector(Aggregates.`match`(Filters.eq("_id", id))) ++ projection.map(Aggregates.project) :+ sized
      table.aggregate(pipeline, None).headOption.map { row =>
        val n = Stored(collection.name, row).int(Probe).toLong
        ensure(n <= MongoStore.DocumentBytes, Refusal.Limit, key.kind, Some(key))
        debit(n, key)
        val query = Query.id(id)
        table.first(projection.fold(query)(query.projected)).getOrElse(refuse(Refusal.TargetChanged, key.kind, Some(key)))
      }
    }
    def found(collection: Collection, id: String, key: Key): Option[BsonDocument] = find(collection, id, key, None)
    def required(collection: Collection, id: String, key: Key): BsonDocument =
      found(collection, id, key).getOrElse(refuse(Refusal.MissingLink, key.kind, Some(key)))
    def generation(id: UUID, key: Key): StoredGeneration = GenerationDocs.generation(
      find(GenerationDocs.collection, id.toString, key, Some(GenerationFields)).getOrElse(refuse(Refusal.MissingLink, key.kind, Some(key))))
    private val origins = mutable.Map.empty[UUID, Binding]
    def binding(origin: UUID, key: Key): Binding = origins.getOrElseUpdate(origin, {
      val gen = generation(origin, key)
      ensure(gen.published, Refusal.UnrepresentableStaging, key.kind, Some(key))
      ensure(!gen.retired, Refusal.MissingLink, key.kind, Some(key))
      val source = Sources.source(required(Sources.collection, gen.source.toString, key))
      ensure(!source.tombstone, Refusal.MissingLink, key.kind, Some(key))
      val profile = Registry.decodeProfile(required(Registry.profiles, gen.profile, key))
      val (_, space, _) = Registry.decodeSpace(required(Registry.spaces, profile.space, key))
      Binding(gen, source.owner, space.dimensions)
    })
  }
  private final case class Binding(generation: StoredGeneration, owner: String, width: Int)
  private def sameOrigin(binding: Binding, ordinal: Int, key: Key): Unit = {
    val gen = binding.generation
    ensure(ordinal < gen.pieces && Runs.ordinals(gen.holds.piece, ordinal.toLong, ordinal.toLong + 1L).exists(_.origin == gen.id),
      Refusal.InvalidDensity, key.kind, Some(key))
  }

  private def canonical(stored: Stored, key: Key): (Chunk, io.circe.Json, Bytes) = {
    val text = stored.text(PublicationRows.Value)
    PostgresTransferFrozenBudget.preflight(key.kind, text, window = false)
    val json = io.circe.parser.parse(text).getOrElse(refuse(Refusal.InvalidRecord, key.kind, Some(key)))
    val chunk = PieceDocs.chunk(stored)
    ensure(java.lang.Double.isFinite(chunk.score) && ProductWire.encode(Chunk.codecJson, chunk) == json, Refusal.InvalidRecord, key.kind, Some(key))
    (chunk, json, canonicalJson(json))
  }
  private def messagePosition(unit: ReadUnit, binding: Binding, chunk: Chunk, key: Key): Int = {
    val gen = binding.generation
    val extent = Content.extents(unit, gen.source, List(gen.revision)).getOrElse(gen.revision, refuse(Refusal.MissingLink, key.kind, Some(key)))
    chunk.spans match {
      case List(span) =>
        ensure(span.start >= 0 && span.start < span.end, Refusal.InvalidBytes, key.kind, Some(key))
        Content.locate(unit, extent, span.messageId, None).map(_.position).getOrElse(refuse(Refusal.MissingLink, key.kind, Some(key)))
      case _ => refuse(Refusal.InvalidRecord, key.kind, Some(key))
    }
  }
  private def passageExists(unit: ReadUnit, link: Record.PieceLink, key: Key): Unit = {
    val row = PassageDocs.collection.in(unit).first(Query.id(PassageDocs.key(link.origin, link.passageOrdinal)).projected(PassageDocs.identityFields))
    ensure(row.exists(doc => PassageDocs.named(doc) == (link.origin -> link.passageOrdinal)), Refusal.MissingLink, key.kind, Some(key))
  }

  /** The promotion-side check uses predecessors already present in the caller's product unit; preflight uses
    * the same builder with the bound profile, space, link and coordinates independently resolved in the source. */
  def checkedWrite(unit: ReadUnit, record: Record.Piece, payload: io.circe.Json, link: Option[Record.PieceLink]): PieceWrite.Checked = {
    val key = pieceKey(record.id)
    native { checked(key.kind, Some(key)) {
      val b = new Work(unit).binding(record.id.origin, key)
      sameOrigin(b, record.id.ordinal, key)
      val chunk = Chunk.codecJson.decode(ProductWire.ctx, payload).toOption.getOrElse(refuse(Refusal.InvalidRecord, key.kind, Some(key)))
      val position = messagePosition(unit, b, chunk, key)
      val plan = PieceWrite.checked(b.owner, b.generation, b.width, record, payload, link, position)
      link.foreach(passageExists(unit, _, key))
      plan
    } }
  }
  private def boundLink(unit: ReadUnit, work: Work, stored: Stored, id: PieceId, kind: Kind): Option[Record.PieceLink] = {
    val key = if (kind == Kind.PieceLink) Key(kind, Vector(Part.Id(id.origin), Part.Id(id.id))) else pieceKey(id)
    val b = work.binding(id.origin, key)
    sameOrigin(b, id.ordinal, key)
    val link = PieceDocs.link(stored, id)
    ensure(link.nonEmpty || !b.generation.current, Refusal.MissingLink, kind, Some(key))
    link.foreach(passageExists(unit, _, key))
    link
  }
  private def piece(unit: ReadUnit, work: Work, origin: UUID, ordinal: Int): Record.Piece = checked(Kind.Piece, Some(pieceRef(origin, ordinal))) {
    val address = PieceDocs.key(origin, ordinal)
    val locator = pieceRef(origin, ordinal)
    val stored = Stored(PieceDocs.collection.name, work.required(PieceDocs.collection, address, locator))
    val (chunk, json, bytes) = canonical(stored, locator)
    val id = PieceId(origin, ordinal, chunk.id)
    val key = pieceKey(id)
    val b = work.binding(origin, key)
    ensure(chunk.sessionId == b.generation.source, Refusal.InvalidRecord, key.kind, Some(key))
    ensure(messagePosition(unit, b, chunk, key) == PieceDocs.position(stored), Refusal.MissingLink, key.kind, Some(key))
    boundLink(unit, work, stored, id, Kind.Piece)
    val word = work.found(SearchDocs.words, address, key).map(Stored(SearchDocs.words.name, _))
    val vector = work.found(SearchDocs.vectors, address, key).map(Stored(SearchDocs.vectors.name, _))
    val legacy = SearchDocs.evidence(b.owner, b.generation.source, id, b.width, word, vector)
    ensure(!word.exists(_.document.containsKey(SearchDocs.Rank)) || PieceDocs.independent(stored), Refusal.InvalidRecord, key.kind, Some(key))
    val archive = SearchDocs.bits(PieceDocs.archive(stored, vector.map(PieceDocs.readVector(_, SearchDocs.Embedding))), b.width, key)
    val value = if (bytes.size <= BlockBytes) Value.SemanticJson(json) else Value.Blocked(ValueForm.SemanticJson, ValueRef(bytes.size.toLong, Digest.hash(bytes)))
    Record.Piece(id, value, archive, legacy)
  }

  /** The fixed prefix is the product codec's first JSON field, not a search row or a text-vector lookup. Project
    * its UUID as native binary. Corrupt prefixes and malformed ordinals become null, never an omitted locator. */
  private def uuidOfChunk: BsonDocument = {
    val text = field(PublicationRows.Value)
    def head(n: Int, size: Int): BsonValue = op("$substrCP", text, Doc.int(n), Doc.int(size))
    val prefix = op("$eq", head(0, ValuePrefix.length), Doc.text(ValuePrefix))
    val uuid = Doc("$convert" -> Doc("input" -> head(ValuePrefix.length, ZeroId.toString.length), "to" -> Doc("type" -> Doc.text("binData"), "subtype" -> Doc.int(4)),
      "format" -> Doc.text("uuid"), "onError" -> NilValue, "onNull" -> NilValue))
    op("$cond", op("$eq", Doc("$type" -> text), Doc.text("string")), op("$cond", prefix, uuid, NilValue), NilValue)
  }
  private def ordinalPart: BsonDocument = {
    val suffix = op("$substrCP", field("_id"), Doc.int(OrdinalOffset), op("$strLenCP", field("_id")))
    val digits = Doc("$regexMatch" -> Doc("input" -> suffix, "regex" -> Doc.text(s"^[0-9]{$OrdinalDigits}$$")))
    op("$cond", digits, Doc("$convert" -> Doc("input" -> suffix, "to" -> Doc.text("int"), "onError" -> NilValue, "onNull" -> NilValue)), NilValue)
  }
  private def uuid(stored: Stored, key: Key): UUID = stored.document.get(ChunkId) match {
    case bson: BsonBinary if bson.getData.length == 16 && bson.getType == org.bson.BsonBinarySubType.UUID_STANDARD.getValue =>
      bson.asUuid(UuidRepresentation.STANDARD)
    case _ => refuse(Refusal.InvalidRecord, key.kind, Some(key))
  }
  private val identity = Doc("_id" -> No, ChunkId -> uuidOfChunk)
  private val linkPoint = Doc("_id" -> No, ChunkId -> uuidOfChunk, PieceDocs.Passage -> Yes)
  private def afterFilter(after: Option[String]): Bson = after.fold(Query.all.filter)(Filters.gt("_id", _))
  private def ids(unit: ReadUnit, store: Collection, after: Option[String], limit: Int): Vector[String] =
    store.in(unit).all(Query(afterFilter(after)).sorted(ContentRows.ascending).hinted(ContentRows.ascending).limited(limit).projected(ContentRows.keyAlone))
      .map(Stored(store.name, _).id)
  private def named(id: String): (UUID, Int) = PieceDocs.named(Stored(PieceDocs.collection.name, Doc("_id" -> Doc.text(id))))
  private def compareUuid(a: UUID, b: UUID): Int = {
    val compared = java.lang.Long.compareUnsigned(a.getMostSignificantBits, b.getMostSignificantBits)
    if (compared == 0) java.lang.Long.compareUnsigned(a.getLeastSignificantBits, b.getLeastSignificantBits) else compared
  }
  private val addressOrder: Ordering[PieceId] = (a, b) => {
    val n = compareUuid(a.id, b.id)
    if (n == 0) Integer.compare(a.ordinal, b.ordinal) else n
  }

  /** Look only at the bounded key window, then filter on the server. `seen` also reports an exhausted gap, and
    * `next` is only a single lookahead. Neither a filter on `passage` before the limit nor a skip is bounded. */
  private def discover(unit: ReadUnit, work: Work, previous: Option[UUID]): Option[UUID] = {
    val limit = GapLimit + 1
    // The cursor may read ahead of the first answering row. Charge the whole bounded index window,
    // including the shift's lookahead, before opening it rather than charging the returned prefix.
    work.debit((limit.toLong + 1L) * ScanRow, linkRange(previous.getOrElse(ZeroId)))
    val pipeline = Seq(Aggregates.`match`(afterFilter(previous.map(_.toString + OriginEnd))), Aggregates.sort(ContentRows.ascending),
      Aggregates.limit(limit + 1), Aggregates.project(ContentRows.only(PieceDocs.Passage)),
      stage("$setWindowFields", Doc("sortBy" -> Doc("_id" -> Yes), "output" -> Doc(
        Probe -> Doc("$documentNumber" -> Doc()), KeyBytes -> Doc("$shift" -> Doc("output" -> field("_id"), "by" -> Doc.int(1), "default" -> NilValue))))),
      Aggregates.`match`(Filters.or(Filters.ne(PieceDocs.Passage, NilValue), Filters.eq(KeyBytes, NilValue), Filters.gte(Probe, limit))),
      Aggregates.limit(1), Aggregates.project(ContentRows.only(Probe, PieceDocs.Passage)))
    PieceDocs.collection.in(unit).aggregate(pipeline, None).headOption.flatMap { doc =>
      val row = Stored(PieceDocs.collection.name, doc)
      val (origin, _) = PieceDocs.named(row)
      val linked = row.intOption(PieceDocs.Passage).nonEmpty
      val visited = row.document.get(Probe).asNumber().longValue()
      val gap = visited - (if (linked) 1L else 0L)
      admitGap(gap, Option.when(linked)(origin))
      work.gapVisits += visited + 1L
      Option.when(linked)(origin)
    }
  }

  /** A bounded heap retains only the best page plus one lookahead, in unsigned UUID order. Even a cursor at EOF
    * must identify a real, unique link; the projection that proves it contains no chunk JSON or embeddings. */
  private def order(unit: ReadUnit, work: Work, origin: UUID, after: Option[UUID], ask: Int): Vector[PieceId] = {
    val key = linkRange(origin)
    work.debit((OriginLimit + 1L) * LocatorRow, key)
    val query = Query(Keys.under(Keys.id(origin))).sorted(ContentRows.ascending).hinted(ContentRows.ascending).limited(OriginLimit + 1)
      .projected(Doc("_id" -> No, ChunkId -> op("$cond", op("$eq", op("$ifNull", field(PieceDocs.Passage), NilValue), NilValue), NilValue, op("$ifNull", uuidOfChunk, Doc.flag(false))),
        Ordinal -> ordinalPart))
    val picked = mutable.PriorityQueue.empty[PieceId](using addressOrder)
    var count = 0
    var anchors = 0
    var last = -1
    PieceDocs.collection.in(unit).foreach(query) { doc =>
      count += 1
      work.locatorVisits += 1L
      work.locatorBson += ContentRows.size(doc)
      admitOrigin(origin, count, 1L)
      val row = Stored(PieceDocs.collection.name, doc)
      val ordinal = row.intOption(Ordinal).getOrElse(refuse(Refusal.InvalidDensity, key.kind, Some(key)))
      ensure(ordinal > last, Refusal.InvalidDensity, key.kind, Some(key))
      last = ordinal
      if (!doc.get(ChunkId).isNull) {
        val chunk = uuid(row, key)
        if (after.contains(chunk)) anchors += 1
        else if (after.forall(compareUuid(_, chunk) < 0)) {
          val at = PieceId(origin, ordinal, chunk)
          if (picked.size < ask) picked.enqueue(at)
          else if (addressOrder.lt(at, picked.head)) { picked.dequeue(); picked.enqueue(at) }
        }
      }
    }
    ensure(after.isEmpty || anchors == 1, Refusal.InvalidCursor, key.kind, Some(key))
    picked.dequeueAll.reverse.toVector
  }

  private def readLink(unit: ReadUnit, work: Work, id: PieceId): Record.PieceLink = checked(Kind.PieceLink, Some(linkRange(id.origin))) {
    val key = Key(Kind.PieceLink, Vector(Part.Id(id.origin), Part.Id(id.id)))
    val row = PieceDocs.collection.in(unit).first(Query.id(PieceDocs.key(id.origin, id.ordinal)).projected(linkPoint))
      .map(Stored(PieceDocs.collection.name, _)).getOrElse(refuse(Refusal.MissingLink, key.kind, Some(key)))
    work.debit(ScanRow, key)
    ensure(uuid(row, key) == id.id, Refusal.MissingLink, key.kind, Some(key))
    boundLink(unit, work, row, id, key.kind).getOrElse(refuse(Refusal.MissingLink, key.kind, Some(key)))
  }
  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page =
    measured(unit, at, kind, after, bounds).page
  def measured(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Measured = native { checked(kind) {
    witness(unit, at, kind)
    val last = before(after, kind, at)
    val work = new Work(unit)
    val ask = bounds.records + 1
    val (rows, further) = kind match {
      case Kind.Piece =>
        val native = last.map { key =>
          val p = pieceId(key)
          val address = PieceDocs.key(p.origin, p.ordinal)
          val current = PieceDocs.collection.in(unit).first(Query.id(address).projected(identity)).map(Stored(PieceDocs.collection.name, _))
          ensure(current.exists(row => uuid(row, key) == p.id), Refusal.InvalidCursor, kind, Some(key))
          sameOrigin(work.binding(p.origin, key), p.ordinal, key)
          address
        }
        val window = ids(unit, PieceDocs.collection, native, ask).map(named)
        window.foreach((origin, ordinal) => work.debit(ScanRow, pieceRef(origin, ordinal)))
        (window.iterator.take(bounds.records).map { (origin, ordinal) =>
          piece(unit, work, origin, ordinal)
        }, () => window.size == ask)
      case Kind.PieceLink =>
        val cursor = last.map { key => key.parts match {
          case Vector(Part.Id(origin), Part.Id(chunk)) => origin -> chunk
          case _ => refuse(Refusal.InvalidCursor, kind, Some(key))
        }}
        val same = cursor.map { (origin, chunk) =>
          work.binding(origin, linkRange(origin))
          order(unit, work, origin, Some(chunk), ask)
        }.getOrElse(Vector.empty)
        val group = if (same.nonEmpty) same else discover(unit, work, cursor.map(_._1)).fold(Vector.empty[PieceId]) { origin =>
          val found = order(unit, work, origin, None, ask)
          ensure(found.nonEmpty, Refusal.MissingLink, kind, Some(linkRange(origin)))
          found
        }
        (group.iterator.take(bounds.records).map(readLink(unit, work, _)), () => group.size == ask ||
          group.lastOption.exists(last => discover(unit, work, Some(last.origin)).nonEmpty))
      case _ => refuse(Refusal.InvalidRecord, kind)
    }
    val picked = Vector.newBuilder[Record]
    var consumed = Option.empty[Key]
    var bytes = 0L
    var cut = false
    while (!cut && rows.hasNext) {
      try {
        val row = rows.next()
        val key = Manifest.key(row)
        val n = encode(row).size.toLong
        if (n > bounds.bytes - bytes) {
          ensure(consumed.nonEmpty, Refusal.Limit, kind, Some(key))
          cut = true
        } else {
          consumed = Some(key)
          bytes += n
          picked += row
        }
      } catch {
        case _: NativeFull if kind == Kind.Piece && consumed.nonEmpty => cut = true
      }
    }
    val next = if (cut || further()) consumed.map(key => Cursor(kind, at.snapshot, CursorPosition.Keyset(key))) else None
    val result = Page(picked.result(), next)
    result.check(kind, after, at.snapshot, bounds)
    Measured(result, work.locatorVisits, work.locatorBson, work.gapVisits, work.allocated)
  } }

  def productBlock(unit: ReadUnit, at: ExportWitness.Target, obligation: BlockObligation, offset: Long): Bytes = {
    val key = obligation.parent
    native { checked(key.kind, Some(key)) {
      witness(unit, at, key.kind)
      ensure(key.kind == Kind.Piece && obligation.binding == at.reservation.binding && obligation.field == ValueField.Payload &&
        obligation.form == ValueForm.SemanticJson && offset >= 0L && offset % BlockBytes == 0L && offset < obligation.ref.length,
        Refusal.InvalidBytes, key.kind, Some(key))
      val id = pieceId(key)
      val work = new Work(unit)
      val address = PieceDocs.key(id.origin, id.ordinal)
      val row = Stored(PieceDocs.collection.name, work.required(PieceDocs.collection, address, key))
      val (chunk, _, bytes) = canonical(row, key)
      val b = work.binding(id.origin, key)
      sameOrigin(b, id.ordinal, key)
      ensure(chunk.id == id.id && chunk.sessionId == b.generation.source && bytes.size > BlockBytes &&
        bytes.size.toLong == obligation.ref.length && Digest.hash(bytes) == obligation.ref.sha256, Refusal.InvalidBytes, key.kind, Some(key))
      bytes.slice(offset.toInt, math.min(offset + BlockBytes, bytes.size.toLong).toInt)
    } }
  }

  private enum Sweep { case Pins, Words, Vectors }
  private final case class Position(phase: Sweep, id: UUID, position: Int)
  private val ProgressBytes = 32 + 1 + 16 + 4
  private def progress(snapshot: Digest, p: Position): Bytes = ByteBuffer.allocate(ProgressBytes).put(snapshot.bytes.toArray)
    .put(p.phase.ordinal.toByte).putLong(p.id.getMostSignificantBits).putLong(p.id.getLeastSignificantBits).putInt(p.position).array().toVector
  private def position(snapshot: Digest, bytes: Bytes): Position = {
    ensure(bytes.size == ProgressBytes && bytes.startsWith(snapshot.bytes), Refusal.InvalidCursor, Kind.Piece)
    val in = ByteBuffer.wrap(bytes.drop(snapshot.bytes.size).toArray)
    val phase = Sweep.values.lift(in.get().toInt).getOrElse(refuse(Refusal.InvalidCursor, Kind.Piece))
    val id = new UUID(in.getLong(), in.getLong())
    val n = in.getInt()
    ensure(n >= 0, Refusal.InvalidCursor, Kind.Piece)
    Position(phase, id, n)
  }
  /** Independent reverse obligations: every pin resolves a dense slice including its required links, and every
    * auxiliary row belongs to an actual physical piece. Forward bytes and posting evidence are checked in page. */
  def checkProducts(unit: ReadUnit, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = native { checked(Kind.Piece) {
    witness(unit, at, Kind.Piece)
    def pin(after: Option[UUID]): Option[Position] = ids(unit, GenerationDocs.collection, after.map(_.toString), 1).headOption.map { id =>
      Position(Sweep.Pins, ContentRows.uuid(GenerationDocs.collection, "_id", id), 0)
    }
    def auxiliary(phase: Sweep, after: Option[String]): Option[Position] = {
      val table = if (phase == Sweep.Words) SearchDocs.words else SearchDocs.vectors
      ids(unit, table, after, 1).headOption.map { raw => val (id, n) = named(raw); Position(phase, id, n) }
        .orElse(Option.when(phase == Sweep.Words)(()).flatMap(_ => auxiliary(Sweep.Vectors, None)))
    }
    val next = after.map(position(at.snapshot, _)).orElse(pin(None)).orElse(auxiliary(Sweep.Words, None)).flatMap { p =>
      val work = new Work(unit)
      p.phase match {
        case Sweep.Pins =>
          val key = pieceRef(p.id, p.position)
          val gen = work.generation(p.id, key)
          ensure(gen.published, Refusal.UnrepresentableStaging, key.kind, Some(key))
          if (gen.retired || p.position == gen.pieces) pin(Some(p.id)).orElse(auxiliary(Sweep.Words, None))
          else {
            ensure(p.position < gen.pieces, Refusal.InvalidCursor, key.kind, Some(key))
            val until = p.position.toLong + math.min(bounds.records, gen.pieces - p.position)
            var expected = p.position.toLong
            for (run <- Runs.ordinals(gen.holds.piece, expected, until); ordinal <- run.lo._2 until run.hi._2) {
              ensure(ordinal == expected, Refusal.InvalidDensity, key.kind, Some(key))
              val address = PieceDocs.key(run.origin, ordinal.toInt)
              val found = PieceDocs.collection.in(unit).first(Query.id(address).projected(ContentRows.only(PieceDocs.Passage)))
              ensure(found.exists(doc => !gen.current || Stored(PieceDocs.collection.name, doc).intOption(PieceDocs.Passage).nonEmpty),
                Refusal.MissingLink, key.kind, Some(key))
              expected += 1L
            }
            ensure(expected == until, Refusal.InvalidDensity, key.kind, Some(key))
            Some(p.copy(position = expected.toInt))
          }
        case phase =>
          piece(unit, work, p.id, p.position)
          auxiliary(phase, Some(PieceDocs.key(p.id, p.position)))
      }
    }
    next.map(progress(at.snapshot, _))
  } }
}
