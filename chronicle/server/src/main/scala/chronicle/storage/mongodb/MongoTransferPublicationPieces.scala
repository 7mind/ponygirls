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
  private val UnlinkedLocatorRow = 15L
  // This is a server examination cap, measured separately from the page's BSON charge.
  val GapLimit = 8771
  private val Probe = "n"
  private val ChunkId = "i"
  private val Ordinal = "o"
  private val FirstLink = "first"
  private val Census = "census"
  private val OriginEnd = (Keys.Separator.head + 1).toChar.toString
  private val ZeroId = new UUID(0L, 0L)
  private val OrdinalOffset = ZeroId.toString.length + Keys.Separator.length
  private val OrdinalDigits = PieceDocs.key(ZeroId, 0).length - OrdinalOffset
  private val GenerationFields = ContentRows.only(GenerationDocs.HeldField, "source", "profile", "format", "lineage", "run", "job", "revision",
    "passages", "pieces", "version", "parent", "retired")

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

  final case class OriginCensus(id: UUID, pieces: Long, links: Long, beforeFirstLink: Long, bindingBson: Long)
  private val LiveFields = ContentRows.only("tombstone")
  private val GenFieldNames = GenerationFields.toBsonDocument.keySet()
  private val SizeProbeBson = ContentRows.size(Doc(Probe -> Doc.int(0)))
  private val NativeAddress = PieceDocs.key(ZeroId, 0)
  private val LocatorUUID = new BsonBinary(ZeroId, UuidRepresentation.STANDARD)
  private val LinkBson = ContentRows.size(Doc(ChunkId -> LocatorUUID, PieceDocs.Passage -> Doc.int(0))) +
    ContentRows.size(Doc("_id" -> Doc.text(NativeAddress), "pid" -> Doc.text(ZeroId.toString)))
  private val KeyTypeBson = ContentRows.size(Doc("keyType" -> Doc.text("string")))
  /** Use the exact generation document the Core builder prepares, including its membership.
    * The source dependency returns its canonical key and liveness, not the source envelope. */
  def linkBindingBson(generation: BsonDocument): Long = {
    import scala.jdk.CollectionConverters.*
    val projected = Doc(generation.entrySet().asScala.iterator.filter(e => e.getKey == "_id" || GenFieldNames.contains(e.getKey))
      .map(e => e.getKey -> e.getValue).toVector*)
    ContentRows.size(projected) + ContentRows.size(Doc("_id" -> Doc.text(ZeroId.toString), "tombstone" -> Doc.flag(false))) + 2L * SizeProbeBson
  }
  /** The piece arm can cut a page early, but its first candidate must fit after the native seek and
    * cursor binding. The importer supplies a measured singleton and any binding carried across origins. */
  def admitPieceRead(row: Record.Piece, bounds: Bounds, bson: Long): Unit = {
    val key = pieceKey(row.id)
    ensure(bson >= 0L && bson <= NativeLimit - ScanRow * (bounds.records + 1L) && encode(row).size.toLong <= bounds.bytes,
      Refusal.Limit, key.kind, Some(key))
  }
  private def discoveryBson(first: Boolean, examined: Boolean): Long = ContentRows.size(Doc(
    FirstLink -> Doc.array(Option.when(first)(Doc("_id" -> Doc.text(NativeAddress), Probe -> Doc.long(0L))).toList),
    Census -> Doc.array(Option.when(examined)(Doc(Probe -> Doc.int(1))).toList)))

  /** Counts from the frozen merge, in origin order. BeforeFirstLink counts native pieces below the
    * lowest linked ordinal, not the ordinal. Two adjacent emitting origins can contribute to one page.
    * A full candidate page is charged even if its wire byte boundary ultimately leaves one out. */
  def admitOrder(origins: Iterator[OriginCensus], bounds: Bounds): Unit = {
    var gaps = 0L
    var prior = Option.empty[UUID]
    var previous = Option.empty[(OriginCensus, Long)]
    var pending = Option.empty[(Key, Long)]
    def within(key: Key, charged: Long): Unit = ensure(charged <= NativeLimit, Refusal.Limit, key.kind, Some(key))
    origins.foreach { o =>
      val key = linkRange(o.id)
      admitOrigin(o.id, o.pieces, o.links)
      ensure(prior.forall(compareUuid(_, o.id) < 0) && o.bindingBson >= 0L &&
        o.beforeFirstLink >= 0L && o.beforeFirstLink <= o.pieces - o.links && (o.links > 0L || o.beforeFirstLink == o.pieces), Refusal.InvalidDensity, key.kind, Some(key))
      gaps = (gaps + o.beforeFirstLink.min(GapLimit.toLong + 1L)).min(GapLimit.toLong + 1L)
      if (o.links > 0L) {
        within(key, o.bindingBson)
        admitGap(gaps, Some(o.id))
        pending.foreach((k, charge) => within(k, charge + discoveryBson(first = true, examined = true)))
        val origin = o.bindingBson + o.links * LocatorRow + (o.pieces - o.links) * UnlinkedLocatorRow
        val points = LinkBson * o.links.min(bounds.records.toLong)
        // A nontransition page can exhaust this origin too, so charge its final successor probe.
        val single = origin + points
        val enter = single + discoveryBson(first = true, examined = true) + previous.fold(2L * KeyTypeBson)(_._2)
        // When the whole new origin is returned, this same transition establishes the next cursor or EOF.
        if (o.links <= bounds.records) pending = Some(key -> enter)
        else {
          within(key, enter)
          pending = Some(key -> single)
        }
        previous = Some(o -> origin)
        gaps = 0L
      }
      prior = Some(o.id)
    }
    admitGap(gaps, None)
    pending.foreach((k, charge) => within(k, charge + discoveryBson(first = false, examined = gaps > 0L)))
    previous.foreach((o, charge) => within(linkRange(o.id), charge + discoveryBson(first = false, examined = gaps > 0L)))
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
        debit(n + (if (key.kind == Kind.PieceLink) ContentRows.size(row) else 0L), key)
        val query = Query.id(id)
        table.first(projection.fold(query)(query.projected)).getOrElse(refuse(Refusal.TargetChanged, key.kind, Some(key)))
      }
    }
    def found(collection: Collection, id: String, key: Key): Option[BsonDocument] = find(collection, id, key, None)
    def required(collection: Collection, id: String, key: Key): BsonDocument =
      found(collection, id, key).getOrElse(refuse(Refusal.MissingLink, key.kind, Some(key)))
    def generation(id: UUID, key: Key): StoredGeneration = GenerationDocs.generation(
      find(GenerationDocs.collection, id.toString, key, Some(GenerationFields)).getOrElse(refuse(Refusal.MissingLink, key.kind, Some(key))))
    private val pins = mutable.Map.empty[UUID, StoredGeneration]
    def linkPin(origin: UUID, key: Key): StoredGeneration = pins.getOrElseUpdate(origin, {
      val gen = generation(origin, key)
      ensure(gen.published, Refusal.UnrepresentableStaging, key.kind, Some(key))
      ensure(!gen.retired, Refusal.MissingLink, key.kind, Some(key))
      val live = find(Sources.collection, gen.source.toString, key, Some(LiveFields)).map(Stored(Sources.collection.name, _))
      ensure(live.exists(!_.flag("tombstone")), Refusal.MissingLink, key.kind, Some(key))
      gen
    })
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
    ensure(PieceDocs.physicalOwns(binding.generation, ordinal), Refusal.InvalidDensity, key.kind, Some(key))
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
        ensure(PieceDocs.validSpan(span), Refusal.InvalidBytes, key.kind, Some(key))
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
  private def uuidOfChunk: BsonDocument = Doc("$convert" -> Doc("input" -> PieceDocs.chunkIdText,
    "to" -> Doc("type" -> Doc.text("binData"), "subtype" -> Doc.int(4)), "format" -> Doc.text("uuid"),
    "onError" -> NilValue, "onNull" -> NilValue))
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
  private val IdType = "keyType"
  /** Other BSON types sort outside the string bracket. Audit both edges of the index before a
    * census so a strict string range cannot silently jump past foreign keys. */
  private def keyTypes(unit: ReadUnit, store: Collection, kind: Kind): Long = {
    val bytes = Vector(1, -1).iterator.flatMap { direction =>
      store.in(unit).first(Query.all.sorted(Doc("_id" -> Doc.int(direction))).hinted(ContentRows.ascending)
        .projected(Doc("_id" -> No, IdType -> Doc("$type" -> field("_id")))))
    }.map { doc =>
      ensure(Stored(store.name, doc).text(IdType) == "string", Refusal.InvalidRecord, kind)
      ContentRows.size(doc)
    }.sum
    bytes
  }
  private def ids(unit: ReadUnit, store: Collection, after: Option[String], limit: Int): Vector[String] = {
    if (after.isEmpty) keyTypes(unit, store, Kind.Piece)
    store.in(unit).all(Query(afterFilter(after)).sorted(ContentRows.ascending).hinted(ContentRows.ascending).limited(limit).projected(ContentRows.keyAlone))
      .map(Stored(store.name, _).id)
  }
  private def named(id: String): (UUID, Int) = PieceDocs.named(Stored(PieceDocs.collection.name, Doc("_id" -> Doc.text(id))))
  private def compareUuid(a: UUID, b: UUID): Int = {
    val compared = java.lang.Long.compareUnsigned(a.getMostSignificantBits, b.getMostSignificantBits)
    if (compared == 0) java.lang.Long.compareUnsigned(a.getLeastSignificantBits, b.getLeastSignificantBits) else compared
  }
  private val addressOrder: Ordering[PieceId] = (a, b) => {
    val n = compareUuid(a.id, b.id)
    if (n == 0) Integer.compare(a.ordinal, b.ordinal) else n
  }

  /** Count the actual bounded index window on the server. Only its census and the first link
    * locator leave the statement, not a row per rejected candidate. */
  private def discover(unit: ReadUnit, work: Work, previous: Option[UUID]): Option[UUID] = {
    val pipeline = Seq(Aggregates.`match`(afterFilter(previous.map(_.toString + OriginEnd))), Aggregates.sort(ContentRows.ascending),
      Aggregates.limit(GapLimit + 1), Aggregates.project(ContentRows.only(PieceDocs.Passage)),
      stage("$setWindowFields", Doc("sortBy" -> Doc("_id" -> Yes), "output" -> Doc(Probe -> Doc("$documentNumber" -> Doc())))),
      stage("$facet", Doc(FirstLink -> Doc.array(Vector(Aggregates.`match`(Filters.ne(PieceDocs.Passage, NilValue)).toBsonDocument,
        Aggregates.limit(1).toBsonDocument, Doc("$project" -> Doc(Probe -> Doc("$toLong" -> field(Probe)))))),
        Census -> Doc.array(Vector(Doc("$count" -> Doc.text(Probe)), Doc("$project" -> Doc(Probe -> Doc("$toInt" -> field(Probe)))))))))
    val table = PieceDocs.collection
    val doc = table.in(unit).aggregate(pipeline, None).headOption.getOrElse(refuse(Refusal.InvalidRecord, Kind.PieceLink))
    val result = Stored(table.name, doc)
    val found = PublicationRows.documents(table, result, FirstLink).headOption
    val visited = PublicationRows.documents(table, result, Census).headOption.fold(0)(_.int(Probe))
    val following = found.map(PieceDocs.named(_)._1)
    admitGap(found.fold(visited.toLong)(_.long(Probe) - 1L), following)
    work.gapVisits += visited
    work.debit(ContentRows.size(doc), linkRange(following.orElse(previous).getOrElse(ZeroId)))
    following
  }

  /** A bounded heap retains only the best page plus one lookahead, in unsigned UUID order. Even a cursor at EOF
    * must identify a real, unique link; the projection that proves it contains no chunk JSON or embeddings. */
  private def order(unit: ReadUnit, work: Work, origin: UUID, after: Option[UUID], ask: Int): Vector[PieceId] = {
    val key = linkRange(origin)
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
      val bytes = ContentRows.size(doc)
      work.locatorBson += bytes
      admitOrigin(origin, count, 1L)
      work.debit(bytes, key)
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
    work.debit(ContentRows.size(row.document), key)
    ensure(uuid(row, key) == id.id, Refusal.MissingLink, key.kind, Some(key))
    val gen = work.linkPin(id.origin, key)
    ensure(PieceDocs.physicalOwns(gen, id.ordinal), Refusal.InvalidDensity, key.kind, Some(key))
    val link = PieceDocs.link(row, id).getOrElse(refuse(Refusal.MissingLink, key.kind, Some(key)))
    val passage = PassageDocs.collection.in(unit).first(Query.id(PassageDocs.key(id.origin, link.passageOrdinal)).projected(PassageDocs.identityFields))
      .getOrElse(refuse(Refusal.MissingLink, key.kind, Some(key)))
    work.debit(ContentRows.size(passage), key)
    ensure(PassageDocs.named(passage) == (id.origin -> link.passageOrdinal), Refusal.MissingLink, key.kind, Some(key))
    link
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
        if (cursor.isEmpty) work.debit(keyTypes(unit, PieceDocs.collection, kind), linkRange(ZeroId))
        val same = cursor.map { (origin, chunk) =>
          work.linkPin(origin, linkRange(origin))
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
  private def noTail(unit: ReadUnit, gen: StoredGeneration, bounds: Bounds, key: Key): Unit = {
    val ranges = Runs.ordinals(gen.holds.piece, gen.pieces.toLong, Int.MaxValue.toLong + 1L)
    val filters = ranges.map { run =>
      val from = PieceDocs.key(run.origin, Math.toIntExact(run.lo._2))
      val ends = Vector(Keys.under(Keys.id(run.origin)), Filters.gte("_id", from)) ++
        Option.when(run.hi._2 <= Int.MaxValue)(Filters.lt("_id", PieceDocs.key(run.origin, run.hi._2.toInt)))
      Filters.and(ends*)
    }
    val extra = filters.grouped(bounds.records).exists(group => PieceDocs.collection.in(unit)
      .first(Query(Filters.or(group*)).hinted(ContentRows.ascending).projected(ContentRows.keyAlone)).nonEmpty)
    ensure(!extra, Refusal.InvalidDensity, key.kind, Some(key))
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
          if (gen.retired || p.position == gen.pieces) {
            if (!gen.retired) noTail(unit, gen, bounds, key)
            pin(Some(p.id)).orElse(auxiliary(Sweep.Words, None))
          }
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
