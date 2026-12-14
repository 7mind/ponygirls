package chronicle.storage.mongodb

import chronicle.{Check, DomainError, JsonUtf8Size, PassageStorage, ProblemPassages, ProblemRows, ReadBudget, Wire}
import chronicle.api.{Chunk, PassageInfo, PassageSourceSpan}
import com.mongodb.client.model.Filters
import io.circe.Json
import java.util.UUID
import org.bson.BsonDocument
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Index, Query, ReadUnit, Stored}
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*

/** The passages that generations wrote, a document each under `<generation>/<ordinal>` (`ch_passages`): `pid` text,
  * the passage's id, and `value` text, the passage as a reader is shown it (`PassageInfo`), as JSON. A generation's
  * passages are a range of keys in the order of their ordinals. The index [[ById]] (`pid`) answers the passages of
  * an id: a passage that was open at a lineage's cut keeps its id in the version that closes it, so an id names a
  * row of each generation that wrote the passage. A passage's row is written when the passage closes, with its
  * final values. About 2 KiB. */
private[mongodb] object PassageDocs {
  private val Id = "pid"
  val ById: Index = Index("byId", Doc(Id -> Doc.int(1)), unique = false)
  val collection: Collection = Collection("ch_passages", Vector(ById))
  def key(generation: UUID, ordinal: Int): String = Keys.of(Keys.id(generation), Keys.number(ordinal))
  private val Initial = "initial"
  def document(generation: UUID, passage: ProblemPassages.Passage): BsonDocument =
    document(generation, passage.ordinal, passage.id, passage.initialSummary,
      PublicationRows.text(PassageInfo.codecJson, PassageStorage.info(passage)), passage.spanCount)

  /** The original text belongs to this passage, not to the interpretation of its current metadata. In
    * particular closing an open passage must not replace its initial summary with the final summary. */
  def document(generation: UUID, ordinal: Int, id: UUID, initial: String, payload: String, spanCount: Long): BsonDocument = {
    val row = Doc("_id" -> Doc.text(key(generation, ordinal)), Id -> Doc.text(id.toString), Initial -> Doc.text(initial),
      PublicationRows.Value -> Doc.text(payload))
    if (checked(row).info.spanCount != spanCount) PublicationRows.broken(collection, PublicationRows.Value)
    row
  }
  def info(document: BsonDocument): PassageInfo = PublicationRows.value(collection, PassageInfo.codecJson, Stored(collection.name, document).text(PublicationRows.Value))
  final case class Payload(origin: UUID, info: PassageInfo, initial: String, json: String)
  def checked(document: BsonDocument): Payload = {
    val stored = Stored(collection.name, document)
    val (origin, ordinal) = named(document)
    val value = info(document)
    if (stored.id != key(origin, ordinal) || value.ordinal != ordinal || value.id != PublicationRows.id(collection, stored, Id) || value.spanCount < 1)
      PublicationRows.broken(collection, PublicationRows.Value)
    Payload(origin, value, stored.text(Initial), stored.text(PublicationRows.Value))
  }

  /** The product stage owns the first payload until closure. Its original text is carried into the
    * closed row even when the publication stopped after recording the opening. */
  final case class Opening(ordinal: Int, id: UUID, initial: String, payload: String)
  def opening(passage: ProblemPassages.Passage): Opening = Opening(passage.ordinal, passage.id, passage.initialSummary,
    PublicationRows.text(PassageInfo.codecJson, PassageStorage.info(passage)))
  def openingDocument(value: Opening): BsonDocument = Doc("ordinal" -> Doc.int(value.ordinal), Id -> Doc.text(value.id.toString),
    Initial -> Doc.text(value.initial), PublicationRows.Value -> Doc.text(value.payload))
  def opening(stored: Stored): Opening = {
    val json = stored.text(PublicationRows.Value)
    val info = PublicationRows.value(collection, PassageInfo.codecJson, json)
    val id = PublicationRows.id(collection, stored, Id)
    val ordinal = stored.int("ordinal")
    if (info.id != id || info.ordinal != ordinal) PublicationRows.broken(collection, PublicationRows.Value)
    Opening(ordinal, id, stored.text(Initial), json)
  }
  def identity(document: BsonDocument): UUID = PublicationRows.id(collection, Stored(collection.name, document), Id)
  val identityFields: Bson = ContentRows.only(Id)
  /** The generation that wrote the passage of a document, and the passage's ordinal. */
  def named(document: BsonDocument): (UUID, Int) = {
    val parts = ContentRows.parts(collection, Stored(collection.name, document).id, 2)
    ContentRows.uuid(collection, "_id", parts(0)) -> ContentRows.int(collection, parts(1))
  }
  /** The passages of the id `id`, whatever generation wrote each. */
  def ofId(id: UUID): Query = Query(Filters.eq(Id, id.toString)).hinted(ById.keys)
}

/** The source spans of passages, a document each under `<generation>/<passage ordinal>/<span ordinal>`
  * (`ch_spans`): `value` text, the span as a reader is shown it (`PassageSourceSpan`), as JSON. The spans of a
  * passage that one generation wrote are a range of keys in the order of their ordinals. A span's row is written
  * when the span is final. No index beside the key's; about half a KiB. */
private[mongodb] object SpanDocs {
  val collection: Collection = Collection("ch_spans", Vector.empty)
  def key(generation: UUID, passage: Int, span: Long): String = Keys.of(Keys.id(generation), Keys.number(passage), Keys.number(span))
  def document(generation: UUID, passage: Int, span: ProblemPassages.SpanUpdate): BsonDocument = Doc("_id" -> Doc.text(key(generation, passage, span.ordinal)),
    PublicationRows.Value -> Doc.text(PublicationRows.text(PassageSourceSpan.codecJson, PassageSourceSpan(span.span.messageId, span.span.messagePosition, span.span.start, span.span.end))))
  def span(document: BsonDocument): PassageSourceSpan = PublicationRows.value(collection, PassageSourceSpan.codecJson, Stored(collection.name, document).text(PublicationRows.Value))
  private val Context = "context"
  def contextKey(origin: UUID, ordinal: Long): String = Keys.of(Keys.id(origin), Keys.text(Context), Keys.number(ordinal))
  def contextDocument(origin: UUID, ordinal: Long, span: ProblemPassages.SourceSpan): BsonDocument =
    Doc("_id" -> Doc.text(contextKey(origin, ordinal)), PublicationRows.Value -> Doc.text(PublicationRows.text(PassageSourceSpan.codecJson,
      PassageSourceSpan(span.messageId, span.messagePosition, span.start, span.end))))
  final case class Position(origin: UUID, passage: Option[Int], ordinal: Long)
  def position(document: BsonDocument): Position = {
    val id = Stored(collection.name, document).id
    val parts = ContentRows.parts(collection, id, 3)
    val origin = ContentRows.uuid(collection, "_id", parts(0))
    val passage = Option.when(parts(1) != Context)(ContentRows.int(collection, parts(1)))
    val at = ContentRows.long(collection, parts(2))
    if (id != passage.fold(contextKey(origin, at))(key(origin, _, at))) PublicationRows.broken(collection, "_id")
    Position(origin, passage, at)
  }
  def context(document: BsonDocument): (Position, PassageSourceSpan) = {
    val at = position(document)
    if (at.passage.nonEmpty) PublicationRows.broken(collection, "_id")
    at -> span(document)
  }
  /** The ordinal of a passage span; Context is not a passage span. */
  def ordinal(document: BsonDocument): Long = {
    val at = position(document)
    if (at.passage.isEmpty) PublicationRows.broken(collection, "_id")
    at.ordinal
  }
}

/** The pieces that generations wrote, a document each under `<generation>/<ordinal>` (`ch_pieces`), so that the
  * pieces of one generation are a range of keys in the order of their ordinals:
  *
  * | Field | Type | Holds |
  * |---|---|---|
  * | `value` | text | the piece's chunk as a reader is shown it (`Chunk`), as JSON |
  * | `cost` | long | what the row `{"value"}` of the chunk costs a read (`ReadBudget.bytes`) |
  * | `passage` | int | the ordinal of its passage |
  * | `position` | int | the position of the message that its source span lies in |
  *
  * No index beside the key's. A fragment of 2 048 bytes with a summary and tags is under 16 KiB. What makes a piece
  * searchable is two documents under the same key in collections of their own ([[SearchDocs]]), which a retirement
  * removes while the piece stays for the views of a replaced generation. */
private[mongodb] object PieceDocs {
  import chronicle.storage.transfer.Manifest.{PieceId, Record}
  private val Cost = "cost"
  val Passage = "passage"
  private val Position = "position"
  private val Archive = "archive"
  val collection: Collection = Collection("ch_pieces", Vector.empty)
  def key(generation: UUID, ordinal: Int): String = Keys.of(Keys.id(generation), Keys.number(ordinal))
  def named(stored: Stored): (UUID, Int) = {
    val parts = ContentRows.parts(collection, stored.id, 2)
    ContentRows.uuid(collection, "_id", parts(0)) -> ContentRows.int(collection, parts(1))
  }
  private def document(generation: UUID, ordinal: Int, chunk: Chunk, passage: org.bson.BsonValue, position: Int): BsonDocument = {
    val encoded = Wire.encode(Chunk.codecJson, chunk)
    Doc("_id" -> Doc.text(key(generation, ordinal)), PublicationRows.Value -> Doc.text(encoded.noSpaces), Cost -> Doc.long(ReadBudget.bytes(Json.obj(PublicationRows.Value -> encoded))),
      Passage -> passage, Position -> Doc.int(position))
  }
  def document(generation: UUID, piece: ProblemRows.Piece): BsonDocument =
    document(generation, piece.ordinal, piece.chunk, Doc.int(piece.passageOrdinal), piece.source.messagePosition)

  /** Independent archive evidence survives removal of the serving row. Missing field is the ordinary coupled
    * form, whose vector is only borrowed while the publication's parent is still current. BSON null is explicit
    * archive absence and never borrows a legacy vector. */
  def document(id: PieceId, chunk: Chunk, passage: Option[Int], position: Int, archive: Option[Array[Float]]): BsonDocument =
    document(id.origin, id.ordinal, chunk, Doc.optional(passage)(Doc.int), position).append(Archive, Doc.optional(archive)(Doc.vector))

  val costFields: Bson = ContentRows.only(Cost)
  val chunkFields: Bson = ContentRows.only(PublicationRows.Value)
  val pieceFields: Bson = ContentRows.only(PublicationRows.Value, Passage, Position, Archive)
  // The compact writer above emits the chunk id first. The server projects just that fixed-width
  // prefix for references; it must not return the payload before the serving budget admits it.
  private val IdPrefix = "{\"id\":\""
  private val IdWidth = new UUID(0L, 0L).toString.length
  val chunkIdText: BsonDocument = {
    def call(name: String, args: org.bson.BsonValue*): BsonDocument = Doc(name -> Doc.array(args))
    val value = Doc.text("$" + PublicationRows.Value)
    def part(start: Int, size: Int): BsonDocument = call("$substrCP", value, Doc.int(start), Doc.int(size))
    val nil = org.bson.BsonNull.VALUE
    val prefix = call("$eq", part(0, IdPrefix.length), Doc.text(IdPrefix))
    call("$cond", call("$eq", Doc("$type" -> value), Doc.text("string")),
      call("$cond", prefix, part(IdPrefix.length, IdWidth), nil), nil)
  }
  def physicalOwns(gen: StoredGeneration, ordinal: Int): Boolean = ordinal >= 0 && ordinal < gen.pieces &&
    Runs.ordinals(gen.holds.piece, ordinal.toLong, ordinal.toLong + 1L).exists(_.origin == gen.id)
  def validSpan(span: chronicle.api.Span): Boolean = span.start >= 0 && span.start < span.end
  def position(stored: Stored): Int = stored.int(Position)
  def link(stored: Stored, id: PieceId): Option[Record.PieceLink] =
    stored.intOption(Passage).map { passage =>
      if (passage < 0) PublicationRows.broken(collection, Passage)
      Record.PieceLink(id.origin, id.id, id.ordinal, passage)
    }
  def independent(stored: Stored): Boolean = stored.document.containsKey(Archive)
  private def archiveWith(stored: Stored, borrowed: => Option[Array[Float]])(decode: => Array[Float]): Option[Array[Float]] =
    if (!independent(stored)) borrowed
    else if (stored.document.get(Archive).isNull) None
    else Some(decode)
  def archive(stored: Stored, borrowed: => Option[Array[Float]]): Option[Array[Float]] =
    archiveWith(stored, borrowed)(readVector(stored, Archive))
  /** The projection classifies the exact stored Float32 bits, before the legacy serving validator. */
  def projectionVector(stored: Stored, borrowed: => Option[Array[Float]]): Option[Array[Float]] =
    archiveWith(stored, borrowed)(stored.vector(Archive))

  def readVector(stored: Stored, field: String): Array[Float] = {
    val values = try stored.vector(field) catch { case scala.util.control.NonFatal(_) => throw ponygirls.mongodb.MongoFailure.stored(stored.collection, field) }
    if (values.isEmpty || !values.forall(java.lang.Float.isFinite)) throw ponygirls.mongodb.MongoFailure.stored(stored.collection, field)
    values
  }
  def cost(stored: Stored): Long = stored.long(Cost)
  def chunk(stored: Stored): Chunk = PublicationRows.value(collection, Chunk.codecJson, stored.text(PublicationRows.Value))
  /** The piece of a document that holds [[pieceFields]] as a version writes it again from its parent: its chunk, its
    * passage's ordinal, where its source lies, and `vector`, the stored vector of that chunk. This store keeps a
    * vector for each piece (the form `piece` of a space's vectors), so a piece written again carries its parent's
    * (`ProblemRows.Embedded.Rewritten` with the vector). */
  def piece(stored: Stored, ordinal: Int, vector: Seq[Double]): ProblemRows.Piece = {
    val value = chunk(stored)
    val span = value.spans match { case List(one) => one; case _ => throw DomainError("internal", "a stored piece without its one source span") }
    ProblemRows.Piece(stored.int(Passage), ordinal, value, ProblemRows.Embedded.Rewritten(value.id, Some(vector)), ProblemPassages.SourceSpan(span.messageId, position(stored), span.start, span.end))
  }
}

/** What a unit reads of the generations and of the rows they hold.
  *
  * '''What a generation holds''' is its runs ([[Held]]): the row at a point is the document that the run's origin
  * wrote under that point, so a page of ordinals is a few ranges of keys, read by one statement through the
  * collection's own index, and put in the order of the ordinals here (the keys of two origins do not order as their
  * ordinals do). A page that does not hold exactly its ordinals is `projection`, "publication projection missing".
  * No row is compared with another: a row exists exactly when the part that wrote it was recorded, and a row of an
  * origin outside a run is another version's. */
private[mongodb] object Generations {
  private def missing: Nothing = throw DomainError("projection", "publication projection missing")
  private def whole(ordinal: Long): Int = Math.toIntExact(ordinal)
  /** The ids that one statement asks for. */
  private val IdsAsked = 1000

  /** The generation `id` in the unit's state, staged or published, without its cut. */
  def get(unit: ReadUnit, id: UUID): Option[StoredGeneration] = GenerationDocs.get(unit, id, None)
  /** The versions of `lineage` up to the version `upTo`, each with its generation, its run and its job, in their
    * order: the root's first. */
  def versions(unit: ReadUnit, lineage: UUID, upTo: Int): Vector[StoredVersion] = GenerationDocs.versions(unit, lineage, upTo)
  /** The latest version of `lineage`. */
  def latest(unit: ReadUnit, lineage: UUID): Option[StoredVersion] = GenerationDocs.latest(unit, lineage)

  /** The published generation `generation` of the source `source` as a view of the revision `revision` names it
    * ([[PublicationPorts.forView]]): refused in the port's order (`SessionReads`, ''Views''). A staged generation
    * has no version and is no view. One statement, the generation's document by its id, under `within`. */
  def forView(unit: ReadUnit, source: UUID, generation: UUID, revision: Int, within: Option[FiniteDuration]): StoredGeneration = {
    val stored = GenerationDocs.get(unit, generation, within).filter(found => found.source == source && found.revision == revision && found.published)
      .getOrElse(throw DomainError("not-found", "content view not found"))
    Check(!stored.retired, "indexed-view-retired", "indexed content view was retired by an explicit rebuild")
    Check(stored.current, "unavailable", "indexed content view is not in the current passage format")
    stored
  }

  /** The rows of `collection`, keyed by `key`, at the ordinals of `parts`, which are parts of runs: `fields` of
    * each, with its ordinal, in the order of the ordinals. One statement, by the ranges of keys of the parts. */
  private def ordinals(unit: ReadUnit, collection: Collection, key: (UUID, Int) => String, parts: Vector[Run], fields: Bson, within: Option[FiniteDuration]): Vector[(Int, Stored)] =
    if (parts.isEmpty) Vector.empty else {
      val ranges = parts.map(part => ContentRows.between(key(part.origin, whole(part.lo._2)), key(part.origin, whole(part.hi._2))))
      collection.in(unit).all(ContentRows.bounded(Query(Filters.or(ranges.asJava)).projected(fields), within))
        .map(document => PublicationRows.ordinal(collection, Stored(collection.name, document).id, 2) -> Stored(collection.name, document)).sortBy(_._1)
    }
  /** [[ordinals]] of the ordinals from `from` to below `until` of what `runs` hold, which the generation must hold
    * whole: `projection` otherwise. */
  private def dense(unit: ReadUnit, collection: Collection, key: (UUID, Int) => String, runs: Vector[Run], from: Long, until: Long, fields: Bson, within: Option[FiniteDuration]): Vector[Stored] =
    if (from >= until) Vector.empty else {
      val rows = ordinals(unit, collection, key, Runs.ordinals(runs, from, until), fields, within)
      if (rows.map(_._1.toLong) != (from until until).toVector) missing
      rows.map(_._2)
    }

  /** The page of the chunks of `generation` at the ordinals from `offset`, at most `limit` and no further than its
    * pieces ([[PublicationPorts.chunkPage]]): what the page charges a read, the count of the generation's chunks,
    * and the fetch of the page. Under a bound a first statement asks for the stored costs of the page's chunks and
    * fetches none of them; without one the read is charged nothing and that statement is not made. */
  def chunkPage(unit: ReadUnit, generation: ViewedGeneration, offset: Int, limit: Int, bound: Option[FiniteDuration]): (Long, Int, () => List[Chunk]) = {
    val until = math.min(generation.pieces.toLong, offset.toLong + limit)
    def page(fields: Bson): Vector[Stored] = dense(unit, PieceDocs.collection, PieceDocs.key, generation.holds.piece, offset.toLong, until, fields, bound)
    val charge = bound.fold(0L)(_ => page(PieceDocs.costFields).map(PieceDocs.cost).foldLeft(JsonUtf8Size(Json.obj("count" -> Json.fromInt(generation.pieces))))(Math.addExact))
    (charge, generation.pieces, () => page(PieceDocs.chunkFields).map(PieceDocs.chunk).toList)
  }

  /** The passages of `generation` at the ordinals from `offset`, at most `limit` and no further than its passages:
    * one statement, under `within`. */
  def passages(unit: ReadUnit, generation: ViewedGeneration, offset: Int, limit: Int, within: Option[FiniteDuration]): Vector[PassageInfo] =
    dense(unit, PassageDocs.collection, PassageDocs.key, generation.holds.passage, offset.toLong, math.min(generation.passages.toLong, offset.toLong + limit), ContentRows.only(PublicationRows.Value), within)
      .map(stored => PassageDocs.info(stored.document))
  /** The passage of the id `id` that `generation` holds: of the rows of that id, which the generations that wrote
    * the passage each have one of, the one that lies in a run of the generation's passages. One statement, under
    * `within`. */
  def passage(unit: ReadUnit, generation: ViewedGeneration, id: UUID, within: Option[FiniteDuration]): Option[PassageInfo] = {
    import scala.math.Ordering.Implicits.*
    val found = PassageDocs.collection.in(unit).all(ContentRows.bounded(PassageDocs.ofId(id), within)).filter { document =>
      val (origin, ordinal) = PassageDocs.named(document)
      generation.holds.passage.exists(run => run.origin == origin && run.lo <= (0, ordinal.toLong) && (0, ordinal.toLong) < run.hi)
    }
    if (found.size > 1) missing
    found.headOption.map(PassageDocs.info)
  }
  /** The spans of `passage`, a passage that `generation` holds, at the ordinals from `offset`, at most `limit` and
    * no further than its spans: one statement, under `within`. */
  def spans(unit: ReadUnit, generation: ViewedGeneration, passage: PassageInfo, offset: Int, limit: Int, within: Option[FiniteDuration]): Vector[PassageSourceSpan] = {
    val until = math.min(passage.spanCount, offset.toLong + limit)
    if (offset.toLong >= until) Vector.empty else {
      val ranges = Runs.cut(generation.holds.span, (passage.ordinal, offset.toLong), (passage.ordinal, until))
        .map(part => ContentRows.between(SpanDocs.key(part.origin, passage.ordinal, part.lo._2), SpanDocs.key(part.origin, passage.ordinal, part.hi._2)))
      val rows = if (ranges.isEmpty) Vector.empty
        else SpanDocs.collection.in(unit).all(ContentRows.bounded(Query(Filters.or(ranges.asJava)), within)).map(document => SpanDocs.ordinal(document) -> document).sortBy(_._1)
      if (rows.map(_._1) != (offset.toLong until until).toVector) missing
      rows.map((_, document) => SpanDocs.span(document))
    }
  }

  // What a publication reads back of what it staged and of its parent (`ProblemRows.Stored`).
  /** The final summary and tags of the passages that the staged generation `generation` wrote, from the ordinal
    * `from` on and as far as they follow one another, at most `limit`. */
  def finals(unit: ReadUnit, generation: UUID, from: Int, limit: Int): Vector[ProblemRows.Final] = {
    val until = whole(math.min(from.toLong + limit, Int.MaxValue.toLong))
    PassageDocs.collection.in(unit).all(Query(ContentRows.between(PassageDocs.key(generation, from), PassageDocs.key(generation, until))).sorted(ContentRows.ascending))
      .zipWithIndex.takeWhile((document, index) => PassageDocs.named(document)._2 == from + index).map { (document, _) => val info = PassageDocs.info(document); ProblemRows.Final(info.summary, info.tags) }
  }
  /** The key of the piece at `ordinal` of what `runs` hold; None beyond what they hold. */
  private def pieceKey(runs: Vector[Run], ordinal: Long): Option[String] = Runs.ordinals(runs, ordinal, ordinal + 1L).headOption.map(run => PieceDocs.key(run.origin, whole(ordinal)))
  /** The ordinal of an already staged closure when a later part supplies its final spans. Read only
    * this stage's row, so a matching passage in the predecessor cannot satisfy a missing closure. */
  def stagedPassageOrdinal(unit: ReadUnit, generation: UUID, id: UUID): Option[Int] = {
    val query = PassageDocs.ofId(id)
    val filter = Filters.and(query.filter, Keys.under(Keys.id(generation)))
    val found = PassageDocs.collection.in(unit).all(query.copy(filter = filter).projected(ContentRows.keyAlone).limited(2))
    if (found.size > 1) missing
    found.headOption.map(doc => PublicationRows.ordinal(PassageDocs.collection, Stored(PassageDocs.collection.name, doc).id, 2))
  }

  /** The chunks of the pieces at `ordinals` of what `parent` holds, each that it holds. */
  def carried(unit: ReadUnit, parent: StoredGeneration, ordinals: Vector[Long]): Map[Long, Chunk] = {
    val keys = ordinals.distinct.flatMap(ordinal => pieceKey(parent.holds.piece, ordinal))
    keys.grouped(IdsAsked).flatMap { group =>
      PieceDocs.collection.in(unit).all(Query(Filters.in("_id", group.asJava)).projected(PieceDocs.chunkFields)).map { document =>
        val stored = Stored(PieceDocs.collection.name, document)
        PublicationRows.ordinal(PieceDocs.collection, stored.id, 2).toLong -> PieceDocs.chunk(stored)
      }
    }.toMap
  }
  /** The pieces at the ordinals from `from` to below `until` of what `parent` holds, in their order, each with its
    * passage's ordinal, where its source lies and its vector: two statements, of the pieces and of their vectors. A
    * piece without its vector is `projection`. */
  def members(unit: ReadUnit, parent: StoredGeneration, from: Long, until: Long): Vector[ProblemRows.Piece] = {
    val parts = Runs.ordinals(parent.holds.piece, from, math.min(until, parent.pieces.toLong))
    val vectors = ordinals(unit, SearchDocs.vectors, PieceDocs.key, parts, SearchDocs.vectorFields, None).iterator.map((_, row) => row.id -> row).toMap
    ordinals(unit, PieceDocs.collection, PieceDocs.key, parts, PieceDocs.pieceFields, None).map { (ordinal, stored) =>
      val vector = PieceDocs.archive(stored, vectors.get(stored.id).map { legacy =>
        if (legacy.document.containsKey(SearchDocs.Rank)) PublicationRows.broken(PieceDocs.collection, "archive")
        PieceDocs.readVector(legacy, SearchDocs.Embedding)
      }).getOrElse(missing)
      PieceDocs.piece(stored, ordinal, vector.iterator.map(_.toDouble).toVector)
    }
  }
  /** The tags of the pieces at `ordinals` of what `parent` holds, each that it holds: what the pieces that a version
    * puts in their place take from its lineage's counts. By the keys of those pieces and of no other, wherever the
    * ordinals lie, [[IdsAsked]] keys a statement: the read is as large as what it is asked for. */
  def tagsAt(unit: ReadUnit, parent: StoredGeneration, ordinals: Vector[Long]): Map[Long, List[String]] =
    carried(unit, parent, ordinals.filter(ordinal => ordinal >= 0L && ordinal < parent.pieces.toLong)).view.mapValues(_.tags).toMap
  /** The tags of the pieces at every ordinal from `from` to below `until` of what `parent` holds, each that it
    * holds: of a range that is wanted whole, one statement by the ranges of keys of its runs. */
  def tags(unit: ReadUnit, parent: StoredGeneration, from: Long, until: Long): Map[Long, List[String]] =
    ordinals(unit, PieceDocs.collection, PieceDocs.key, Runs.ordinals(parent.holds.piece, from, math.min(until, parent.pieces.toLong)), PieceDocs.chunkFields, None)
      .map((ordinal, stored) => ordinal.toLong -> PieceDocs.chunk(stored).tags).toMap
}
