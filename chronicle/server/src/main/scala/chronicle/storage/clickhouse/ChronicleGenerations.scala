package chronicle.storage.clickhouse

import chronicle.{DomainError, GenerationRows, PassageStorage, ProblemPassages, ProblemRows, Wire}
import chronicle.api.{Chunk, PassageInfo, PassageSourceSpan}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{Parameter, ReadView, Record, SnapshotQuery, SnapshotTable, StagedRow, StagedTable, StagedValue}
import scala.concurrent.duration.FiniteDuration

/** What a generation holds, read by one statement (the design's 2.4, Publication, point 3; `GenerationRows` on
  * PostgreSQL). A staged row is a generation's row when the recorded part that added its point is of an origin whose
  * range a segment of the generation's lineage holds at the generation's version: the statement joins the segments
  * valid at the version (`ch.lseg`), the recorded parts of their origins (`ch.batch`) and the staged table, and
  * compares each row's point with both ranges. So no staged row is compared with another: a row that a repeat staged
  * again under another stage lies below the range its part adds, and a row of an origin outside a segment's range is
  * the row of another version.
  *
  * Both joins say `ALL`: a segment is joined with every recorded part of its origin, and a staged row with every
  * range that its stage holds (one for each segment that a part meets). A join that states no strictness takes the
  * server's `join_default_strictness`, which a profile of the server's user can set to `ANY`: the statement would then
  * keep one part of a segment, or one row of a stage, and a page of a published generation would read as missing.
  * The engine sends no setting of SQL's meaning for an adapter's statement (its README, "An adapter's own
  * statement"), so the statement says it itself.
  *
  * A statement declares the lineage's segments and recorded parts of one kind of row: it reads every version of
  * those rows (they grow with the lineage's versions and with the parts of its generations, not with the archive),
  * and of the staged table the rows of the stages whose ranges meet the points asked for. */
private[clickhouse] object Generations {
  import GenerationRows.Kind
  import Points.Point
  private def missing: Nothing = throw DomainError("projection", "publication projection missing")
  def table(kind: Kind): StagedTable = kind match {
    case Kind.Piece => ChronicleTables.Pieces
    case Kind.Passage => ChronicleTables.Passages
    case Kind.Span => ChronicleTables.Spans
    case Kind.Context => ChronicleTables.Context
  }
  /** The rows of one kind that a statement may read: of a version of a lineage ([[Held.version]]), or the rows
    * that the recorded parts of one origin added, whatever holds them ([[Held.own]]: a staged generation's). */
  final case class Held(owner: String, source: UUID, lineage: UUID, kind: Kind, version: Option[Int], origin: Option[UUID]) {
    private val parts = SnapshotTable("parts", ChronicleKinds.Batch.name, origin.fold(ChronicleKinds.Batch.prefix(lineage, kind.sql))(BatchRow.of(lineage, kind, _)))
    val tables: List[SnapshotTable] = parts :: version.toList.map(_ => SnapshotTable("segs", ChronicleKinds.LSeg.name, ChronicleKinds.LSeg.prefix(lineage, kind.sql)))
    /** The ranges that hold the points from `from` to below `until`: each a stage (`second`: of the vectors) with
      * the range its part adds and the range of the segment that holds it. */
    private val entries: String = {
      val part = "(toInt64(p.a1[1]), toInt64(p.a1[2])) < ({um:Int64}, {uo:Int64}) AND (toInt64(p.a1[3]), toInt64(p.a1[4])) > ({fm:Int64}, {fo:Int64})"
      val range = "p.s1 AS stage, p.s2 AS second, toInt64(p.a1[1]) AS pm1, toInt64(p.a1[2]) AS po1, toInt64(p.a1[3]) AS pm2, toInt64(p.a1[4]) AS po2, p.key AS batch, p.a2[1] AS origin"
      version match {
        case None => s"SELECT $range, toInt64(0) AS sm1, toInt64(-1) AS so1, toInt64(${GenerationRows.openMajor}) AS sm2, toInt64(${GenerationRows.openEnd}) AS so2 FROM parts AS p WHERE $part"
        case Some(_) => s"SELECT $range, toInt64(s.a1[1]) AS sm1, toInt64(s.a1[2]) AS so1, toInt64(s.a1[3]) AS sm2, toInt64(s.a1[4]) AS so2 FROM segs AS s ALL INNER JOIN parts AS p ON p.a2[1] = s.s1 " +
          s"WHERE s.n1 <= {version:Int64} AND s.n2 > {version:Int64} AND (toInt64(s.a1[1]), toInt64(s.a1[2])) < ({um:Int64}, {uo:Int64}) AND (toInt64(s.a1[3]), toInt64(s.a1[4])) > ({fm:Int64}, {fo:Int64}) AND $part"
      }
    }
    /** A slot projection checks the batch/segment claims before relying on any staged-table matches. Uses the
      * same snapshot tables and point/version parameters as query. */
    def projectionEntries: String = entries
    private def point: String = if (kind == Kind.Span) "(toInt64(r.passage), toInt64(r.span))" else "(toInt64(0), toInt64(r.ordinal))"
    /** A statement over the staged rows at the points from `from` to below `until`, at most `count` of them:
      * `selected` of each row `r`, in the order `order`; `vectors`: of the vectors of the pieces. */
    def query(selected: String, from: Point, until: Point, count: Long, order: String, also: String = "", more: List[(String, Parameter)] = Nil, vectors: Option[StagedTable] = None,
      bound: Option[FiniteDuration] = None): SnapshotQuery = {
      val stage = if (vectors.nonEmpty) "second" else "stage"
      // The ordinal is the table's last key column: a kind whose point is its ordinal is read by the key.
      val keyed = if (kind == Kind.Span) "" else " AND r.ordinal >= {fo:Int64} AND r.ordinal < {uo:Int64}"
      SnapshotQuery(s"SELECT $selected FROM ${vectors.getOrElse(table(kind)).name} AS r ALL INNER JOIN ($entries) AS h ON r.stage = h.$stage " +
        s"WHERE r.namespace = {owner:String} AND r.source = {source:String} AND r.stage IN (SELECT $stage FROM ($entries))$keyed " +
        s"AND $point >= (h.pm1, h.po1) AND $point < (h.pm2, h.po2) AND $point >= (h.sm1, h.so1) AND $point < (h.sm2, h.so2) " +
        s"AND $point >= ({fm:Int64}, {fo:Int64}) AND $point < ({um:Int64}, {uo:Int64})$also ORDER BY $order LIMIT {count:UInt64}", tables,
        List("owner" -> Parameter.Text(owner), "source" -> Parameter.Text(source.toString), "fm" -> Parameter.Whole(from._1.toLong), "fo" -> Parameter.Whole(from._2),
          "um" -> Parameter.Whole(until._1.toLong), "uo" -> Parameter.Whole(until._2), "count" -> Parameter.Whole(count)) ++
          version.toList.map(of => "version" -> Parameter.Whole(of.toLong)) ++ more, bound)
    }
  }
  object Held {
    def version(owner: String, generation: StoredGeneration, kind: Kind): Held =
      if (generation.flat) Held(owner, generation.source, generation.id, kind, None, Some(generation.id))
      else Held(owner, generation.source, generation.lineage, kind, Some(generation.version.getOrElse(Stored.broken(ChronicleKinds.Gen))), None)
    def version(owner: String, source: UUID, lineage: UUID, version: Int, kind: Kind): Held = Held(owner, source, lineage, kind, Some(version), None)
    def own(owner: String, staging: StoredStaging, kind: Kind): Held = Held(owner, staging.source, staging.lineage, kind, None, Some(staging.generation))
  }
  /** The rows at the ordinals from `from` to below `until` of a kind whose point is its ordinal, in their order:
    * `selected` of each, read by `decode` beside its ordinal. */
  private def ordinals[A](view: ReadView, held: Held, from: Long, until: Long, selected: String, bound: Option[FiniteDuration], vectors: Option[StagedTable] = None)(decode: Record => A): Vector[(Long, A)] =
    if (from >= until) Vector.empty
    else view.select(held.query(s"r.ordinal AS ordinal, $selected", (0, from), (0, until), until - from + 1L, "ordinal ASC", vectors = vectors, bound = bound))(record => record.whole("ordinal") -> decode(record))
  /** The same, of a range that the generation must hold whole: `projection` otherwise. */
  private def dense[A](view: ReadView, held: Held, from: Long, until: Long, selected: String, bound: Option[FiniteDuration], vectors: Option[StagedTable] = None)(decode: Record => A): Vector[A] = {
    val rows = ordinals(view, held, from, until, selected, bound, vectors)(decode)
    if (rows.map(_._1) != (from until until).toVector) missing
    rows.map(_._2)
  }

  // Chunks.
  /** What the rows `{"value"}` of the chunks at the ordinals from `from` to below `until` cost a read, each as it was
    * stored beside its piece: one statement, which fetches no chunk. */
  def costs(view: ReadView, held: Held, from: Long, until: Long, bound: Option[FiniteDuration]): Vector[Long] = dense(view, held, from, until, "toUInt64(r.cost) AS cost", bound)(_.whole("cost"))
  def chunks(view: ReadView, held: Held, from: Long, until: Long, bound: Option[FiniteDuration]): Vector[Chunk] =
    dense(view, held, from, until, "r.value AS value", bound)(record => Wire.decode(Chunk.codecJson, Wire.parse(record.text("value"))))

  // Passages and their spans.
  def passages(view: ReadView, held: Held, from: Long, until: Long): Vector[PassageInfo] =
    dense(view, held, from, until, "r.value AS value", None)(record => closedValue(record.text("value"))._1)
  /** The passage of the id `id` that the generation holds: its description. One statement over the ids of the
    * generation's passages, which grows with them. */
  def passage(view: ReadView, held: Held, id: UUID): Option[PassageInfo] = {
    val found = view.select(held.query("r.value AS value", (0, 0L), Points.Open, 2L, "r.ordinal ASC", " AND r.passage_id = {passage:String}", List("passage" -> Parameter.Text(id.toString))))(record =>
      closedValue(record.text("value"))._1)
    if (found.size > 1) missing
    found.headOption
  }
  /** The spans of the passage `passage` (its ordinal `ordinal`) with ordinals from `from` to below `until`. */
  def spans(view: ReadView, held: Held, passage: UUID, ordinal: Int, from: Long, until: Long): Vector[PassageSourceSpan] = if (from >= until) Vector.empty else {
    val rows = view.select(held.query("toInt64(r.span) AS span_ordinal, r.value AS value", (ordinal, from), (ordinal, until), until - from + 1L, "span_ordinal ASC", " AND r.passage_id = {passage:String}",
      List("passage" -> Parameter.Text(passage.toString))))(record => record.whole("span_ordinal") -> Wire.decode(PassageSourceSpan.codecJson, Wire.parse(record.text("value"))))
    if (rows.map(_._1) != (from until until).toVector) missing
    rows.map(_._2)
  }

  // What a publication reads back of what is staged and of its parent (`ProblemRows.Stored`).
  /** The final summary and tags of the passages from ordinal `from` on, at most `limit`: of a staged generation's own. */
  def finals(view: ReadView, held: Held, from: Int, limit: Int): Vector[ProblemRows.Final] =
    ordinals(view, held, from.toLong, from.toLong + limit, "r.value AS value", None)(record => closedValue(record.text("value"))._1).zipWithIndex
      .takeWhile { case ((ordinal, _), index) => ordinal == from.toLong + index }.map { case ((_, info), _) => ProblemRows.Final(info.summary, info.tags) }
  private def linked(text: String): (Int, Int) = text.split(' ') match {
    case Array(passage, position) => (passage.toIntOption.getOrElse(missing), position.toIntOption.getOrElse(missing))
    case _ => missing
  }
  /** The chunks at `ordinals` of what the version holds, by one statement. */
  def carried(view: ReadView, held: Held, ordinals: Vector[Long]): Map[Long, Chunk] = if (ordinals.isEmpty) Map.empty else {
    val (from, until) = (ordinals.min, ordinals.max + 1L)
    view.select(held.query("r.ordinal AS ordinal, r.value AS value", (0, from), (0, until), ordinals.size.toLong + 1L, "ordinal ASC", s" AND r.ordinal IN (${ordinals.distinct.mkString(",")})"))(record => record.whole("ordinal") -> Wire.decode(Chunk.codecJson, Wire.parse(record.text("value")))).toMap
  }
  /** The pieces at the ordinals from `from` to below `until` of what the version holds, with the ordinal of each one's
    * passage, its vector and where its source lies: two statements, of the pieces and of their vectors. */
  def members(view: ReadView, held: Held, vectors: StagedTable, from: Long, until: Long): Vector[ProblemRows.Piece] = {
    val pieces = ordinals(view, held, from, until, "r.value AS value, r.link AS link", None)(record => Wire.decode(Chunk.codecJson, Wire.parse(record.text("value"))) -> linked(record.text("link")))
    val embedded = ordinals(view, held, from, until, "r.embedding AS embedding", None, Some(vectors))(_.decimals("embedding")).toMap
    pieces.map { case (ordinal, (chunk, (passage, position))) =>
      val span = chunk.spans match { case List(value) => value; case _ => throw DomainError("internal", "a stored piece without its one source span") }
      ProblemRows.Piece(passage, Math.toIntExact(ordinal), chunk, ProblemRows.Embedded.Rewritten(chunk.id, Some(embedded.getOrElse(ordinal, missing).map(_.toDouble))), ProblemPassages.SourceSpan(span.messageId, position, span.start, span.end))
    }
  }

  /** The tags of the pieces at the ordinals from `from` to below `until` of what the version holds, by one statement
    * that answers nothing else of a piece: what the pieces a version's part adds replace of its parent's counts. */
  def tags(view: ReadView, held: Held, from: Long, until: Long): Map[Long, List[String]] =
    ordinals(view, held, from, until, "JSONExtract(r.value, 'tags', 'Array(String)') AS tags", None)(_.texts("tags").toList).toMap
  /** The runs of pieces that the version `version` of `lineage` holds, in the order of their ordinals: each recorded
    * part of pieces cut by the segment that holds it, the join by which every read of a generation finds its rows
    * ([[Held]]), here over the whole of the version and in the unit that publishes it, whose own rows the statement
    * reads with the committed ones. Bounded as a switch's segments are: more than `most` runs are refused
    * `unit-too-large` before the unit has put the row that would name them. */
  def runs(view: ReadView, lineage: UUID, version: Int, most: Int): Vector[PieceRun] = {
    val kind = Kind.Piece.sql
    val found = view.select(SnapshotQuery("SELECT p.s1 AS stage, p.s2 AS vectors, greatest(toInt64(p.a1[2]), toInt64(s.a1[2])) AS lo, least(toInt64(p.a1[4]), toInt64(s.a1[4])) AS hi " +
      "FROM segs AS s ALL INNER JOIN parts AS p ON p.a2[1] = s.s1 WHERE s.n1 <= {version:Int64} AND s.n2 > {version:Int64} AND toInt64(p.a1[2]) < toInt64(s.a1[4]) AND toInt64(p.a1[4]) > toInt64(s.a1[2]) " +
      "ORDER BY lo ASC LIMIT {most:UInt64}", List(SnapshotTable("segs", ChronicleKinds.LSeg.name, ChronicleKinds.LSeg.prefix(lineage, kind)), SnapshotTable("parts", ChronicleKinds.Batch.name, ChronicleKinds.Batch.prefix(lineage, kind))),
      List("version" -> Parameter.Whole(version.toLong), "most" -> Parameter.Whole(most.toLong + 1L))))(record => PieceRun(record.text("stage"), record.text("vectors"), record.whole("lo"), record.whole("hi")))
    if (found.size > most) throw chronicle.StorageFailure(chronicle.StorageFailureClass.UnitTooLarge, Some("published-runs"), new IllegalStateException(s"a published generation would hold more than $most runs of pieces"))
    found
  }

  // The rows a part stages.
  /** A piece's words under the lexical rule `words` ([[chronicle.SearchWords]]), joined by single spaces: what the
    * column `words` of `ch_pieces` holds and its text index splits again into the same words. */
  def words(chunk: Chunk): String = chronicle.SearchWords.of(chronicle.SearchWords.document(chunk)).mkString(" ")
  private def text(value: String): StagedValue = StagedValue.Text(value)
  /** The closed description and its accompanying opening bytes. Native publication takes the opening from
    * its closing notification; import supplies the opening independently. Older rows serve only the description. */
  def closedValue(value: String): (PassageInfo, Option[String]) = {
    val json = Wire.parse(value)
    val fields = json.asObject.getOrElse(missing)
    if (!fields.contains("opening") && !fields.contains("closed")) Wire.decode(PassageInfo.codecJson, json) -> None
    else {
      val opening = fields("opening").flatMap(_.asString).getOrElse(missing)
      val closed = fields("closed").getOrElse(missing)
      val info = Wire.decode(PassageInfo.codecJson, closed)
      if (fields.size != 2 || Wire.encode(PassageInfo.codecJson, info) != closed) missing
      info -> Some(opening)
    }
  }
  def closedRow(info: PassageInfo, opening: String): StagedRow =
    StagedRow(info.ordinal.toLong, List(text(info.id.toString), text(Json.obj("opening" -> Json.fromString(opening),
      "closed" -> Wire.encode(PassageInfo.codecJson, info)).noSpaces)))
  def passageRow(passage: ProblemPassages.Passage): StagedRow = closedRow(PassageStorage.info(passage), passage.initialSummary)
  def spanRow(index: Int, passage: Int, span: ProblemPassages.SpanUpdate): StagedRow = StagedRow(index.toLong, List(text(span.passageId.toString), text(passage.toString), text(span.ordinal.toString),
    text(Wire.encode(PassageSourceSpan.codecJson, PassageSourceSpan(span.span.messageId, span.span.messagePosition, span.span.start, span.span.end)).noSpaces)))
  def contextRow(ordinal: Long, span: ProblemPassages.SourceSpan): StagedRow = StagedRow(ordinal, List(text(
    Json.obj("messageId" -> Json.fromString(span.messageId), "messagePosition" -> Json.fromInt(span.messagePosition), "start" -> Json.fromInt(span.start), "end" -> Json.fromInt(span.end)).noSpaces)))
  def pieceRow(piece: ProblemRows.Piece): StagedRow = {
    val encoded = Wire.encode(Chunk.codecJson, piece.chunk)
    StagedRow(piece.ordinal.toLong, List(text(encoded.noSpaces), text(words(piece.chunk)),
      text(chronicle.ReadBudget.bytes(Json.obj("value" -> encoded)).toString), text(s"${piece.passageOrdinal} ${piece.source.messagePosition}")))
  }
  def vectorRow(piece: ProblemRows.Piece): StagedRow =
    StagedRow(piece.ordinal.toLong, List(StagedValue.Vector(piece.vector.getOrElse(throw DomainError("internal", "a piece without its vector")).iterator.map(_.toFloat).toVector)))
}
