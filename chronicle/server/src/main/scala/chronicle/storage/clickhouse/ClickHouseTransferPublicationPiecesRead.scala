package chronicle.storage.clickhouse

import chronicle.GenerationRows.Kind as Lane
import chronicle.storage.transfer.{ExportWitness, Refusal}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.util.UUID
import scala.math.Ordering.Implicits.*
import ponygirls.clickhouse.{ClickHouseFailure, Columns, Parameter, ReadLimits, ReadView, Row, SnapshotQuery, SnapshotTable}

private[clickhouse] object ClickHouseTransferPublicationPiecesRead {
  import ChronicleKinds.{Batch, Gen, LSeg, Pub, Src}
  import ClickHouseTransferArchiveValues.{check, checked, refuse}
  import ClickHouseTransferPublicationPiecesProof.*
  import ClickHouseTransferPublicationPiecesRows as Rows

  private val ScanRows = 65536L
  private val ScanBytes = 32L * BlockBytes
  private val ScanMemory = 64L * BlockBytes
  private val ReadLimitCodes = Set(158, 241, 307)
  private val Settings = s" SETTINGS max_threads=1, max_rows_to_read=$ScanRows, max_bytes_to_read=$ScanBytes, " +
    s"max_memory_usage=$ScanMemory, read_overflow_mode='throw'"
  private def select[A](v: ReadView, k: Key, query: SnapshotQuery)(decode: ponygirls.clickhouse.Record => A): Vector[A] =
    try v.select(query.copy(text = query.text + Settings))(decode)
    catch { case e: ClickHouseFailure if e.exception.exists(ReadLimitCodes) => refuse(k, Refusal.Limit) }
  private def sql[A](v: ReadView, k: Key, text: String, tables: List[SnapshotTable], args: List[(String, Parameter)])(read: ponygirls.clickhouse.Record => A): Vector[A] =
    select(v, k, SnapshotQuery(text, tables, args))(read)
  private def text(s: String) = Parameter.Text(s)
  private def whole(n: Long) = Parameter.Whole(n)
  private def required[A](k: Key, a: Option[A]): A = a.getOrElse(refuse(k, Refusal.MissingLink))
  private def one[A](k: Key, all: Vector[A]): A = { check(k, all.size == 1, Refusal.MissingLink); all.head }

  final case class Native(g: StoredGeneration, source: StoredSource) {
    def origin = g.id
    def owner = source.owner
    def session = g.source
    def current = source.published.exists(_.generation == g.id)
    def key = Key(Logical.Generation, Vector(Part.Id(session), Part.Id(origin)))
  }
  def parent(v: ReadView, g: StoredGeneration, k: Key): Native = {
    val source = checked(k, Refusal.InvalidRecord)(SrcRow.value(required(k, v.get(Src.name, Src.key(g.source)))))
    check(k, g.published && !g.retired && source.id == g.source && !source.tombstone && g.revision <= source.head, Refusal.MissingLink)
    Native(g, source)
  }
  def parent(v: ReadView, source: UUID, origin: UUID, k: Key): Native = {
    val g = checked(k, Refusal.InvalidRecord)(GenRow.value(required(k, v.get(Gen.name, GenRow.key(source, origin)))))
    check(k, g.source == source && g.id == origin, Refusal.MissingLink)
    parent(v, g, k)
  }
  def width(v: ReadView, p: Native, k: Key): Int = checked(k, Refusal.InvalidRecord) {
    val profile = ProfileRow.checked(required(k, v.get(ProfileRow.kind.name, ProfileRow.kind.key(p.g.profile))))
    SpaceRow.checked(required(k, v.get(SpaceRow.kind.name, SpaceRow.kind.key(profile.space)))).dimensions
  }

  private def batches(v: ReadView, n: Native, k: Key): Vector[StoredBatch] = {
    val prefix = BatchRow.of(n.g.lineage, Lane.Piece, n.origin)
    val b = sql(v, k, s"SELECT key,body,s1,s2,a1,a2 FROM batch ORDER BY key LIMIT ${MaxPieces + 1}",
      List(SnapshotTable("batch", Batch.name, prefix)), Nil) { row =>
      val native = Row(Batch.name, row.text("key"), row.text("body"), Columns.empty.copy(s1 = row.text("s1"), s2 = row.text("s2"),
        a1 = row.texts("a1"), a2 = row.texts("a2")))
      val b = checked(k, Refusal.InvalidRecord)(BatchRow.value(native))
      check(k, BatchRow.row(b) == native && n.g.lineage == b.lineage && n.origin == b.origin && b.kind == Lane.Piece &&
        b.rows > 0 && b.rows <= MaxPieces && b.lo._1 == 0 && b.hi._1 == 0 && b.lo._2 >= 0L && b.hi._2 <= MaxPieces && b.lo < b.hi &&
        ClickHouseTransferSources.stageName(b.stage) && (b.second.isEmpty || ClickHouseTransferSources.stageName(b.second)), Refusal.InvalidRecord)
      b
    }
    check(k, b.size <= MaxPieces && b.iterator.map(_.rows).sum <= MaxPieces, Refusal.Limit)
    check(k, b.sortBy(_.lo).zip(b.sortBy(_.lo).drop(1)).forall((a, b) => a.hi <= b.lo), Refusal.InvalidInterval)
    b
  }

  /** A separate bounded complement proves no other origin has a piece name. It does not read data columns. */
  private def complement(v: ReadView, count: Int): Unit = {
    val actual = one(First, sql(v, First, "SELECT count() AS n FROM all_batches WHERE splitByChar('/',key)[2] = {lane:String}",
      List(SnapshotTable("all_batches", Batch.name, "")), List("lane" -> text(Lane.Piece.sql)))(_.whole("n")))
    check(First, actual == count, Refusal.MissingLink)
  }
  private def catalogue(v: ReadView): Vector[Native] = {
    val keys = sql(v, First, s"SELECT key FROM catalogue WHERE s1 = {published:String} ORDER BY key LIMIT ${ParentRows + 1}",
      List(SnapshotTable("catalogue", Gen.name, "")), List("published" -> text(GenRow.Published)))(_.text("key"))
    check(First, keys.size <= ParentRows, Refusal.Limit)
    keys.flatMap { k =>
      val g = checked(First, Refusal.InvalidRecord)(GenRow.value(required(First, v.get(Gen.name, k))))
      check(First, k == GenRow.key(g.source, g.id), Refusal.InvalidRecord)
      Option.when(!g.retired)(parent(v, g, First))
    }
  }

  private def member(v: ReadView, n: Native, k: Key, b: StoredBatch, limit: Long): Vector[Rows.Product] = {
    val scope = "WHERE namespace = {owner:String} AND source = {source:String} AND stage = {stage:String}"
    val base = List("owner" -> text(n.owner), "source" -> text(n.session.toString))
    val answer = ReadLimits.of(v.maxAnswerBytes).answerBytes
    val room = (BytesCap.min(limit).min(answer) - b.rows * 256L).max(0L)
    val named = List(SnapshotTable("batch", Batch.name, BatchRow.row(b).key))
    val read = sql(v, k, s"SELECT ordinal,if(ok,value,'') AS payload,if(ok,words,'') AS terms,if(ok,link,'') AS relation,if(ok,cost,'') AS charge,ok " +
      "FROM (SELECT *,toUInt8(sum(length(value)+length(words)+length(link)+length(cost)) OVER () <= {room:UInt64}) AS ok " +
      s"FROM (SELECT ordinal,value,words,link,cost FROM ${ChronicleTables.Pieces.name} $scope AND stage IN (SELECT s1 FROM batch) ORDER BY ordinal LIMIT ${b.rows + 1}))",
      named, base ++ List("stage" -> text(b.stage), "room" -> whole(room))) { r =>
      check(k, r.whole("ok") == 1L, Refusal.Limit)
      (r.whole("ordinal"), r.text("payload"), r.text("terms"), r.text("charge"), r.text("relation"))
    }
    check(k, read.size == b.rows && read.map(_._1).distinct.size == read.size && read.forall(r => r._1 >= 0 && r._1 < b.hi._2), Refusal.InvalidDensity)
    val vectors = if (b.second.isEmpty) Map.empty[Long, VectorBits] else {
      val w = width(v, n, k)
      check(k, b.rows * w * 12L <= room, Refusal.Limit)
      val t = ChronicleTables.vectors(w)
      val bits = sql(v, k, s"SELECT ordinal,arrayMap(x -> reinterpretAsUInt32(x),embedding) AS bits FROM ${t.name} " +
        s"$scope AND stage IN (SELECT s2 FROM batch) ORDER BY ordinal LIMIT ${b.rows + 1}", named, base :+ ("stage" -> text(b.second))) { r =>
        val words = r.wholes("bits")
        check(k, words.size == w && words.forall(n => n >= 0L && n <= 0xffffffffL && java.lang.Float.isFinite(java.lang.Float.intBitsToFloat(n.toInt))), Refusal.InvalidBytes)
        r.whole("ordinal") -> VectorBits.Present(w, words.map(_.toInt))
      }
      check(k, bits.map(_._1) == read.map(_._1), Refusal.InvalidDensity)
      bits.toMap
    }
    val owned = read.filter(_._1 >= b.lo._2)
    // A native incremental author's batch may start below its first fresh ordinal: the interval
    // supplies the cut. Reject missing resolved members below, not a gap outside the version's run.
    check(k, owned.lastOption.exists(_._1 + 1L == b.hi._2), Refusal.InvalidDensity)
    owned.map { case (ordinal, raw, words, cost, link) =>
      val product = Rows.product(k, n.origin, n.session, n.owner, ordinal.toInt, raw, words, cost, link, vectors.getOrElse(ordinal, VectorBits.Absent))
      // The stored text is what a native writer stores: the codec's encoding of the chunk, which the held proof's posting digest is taken of.
      check(k, raw == chronicle.Wire.encode(chronicle.api.Chunk.codecJson, product.chunk).noSpaces, Refusal.InvalidBytes)
      // And its words as they are written, which the source's piece contradicts otherwise: the posting evidence above counts them in any order, the held proof hashes the text.
      check(key(product.piece), words == Generations.words(product.chunk), Refusal.ManifestMismatch)
      product
    }
  }

  private def message(v: ReadView, n: Native, k: Key, chunk: chronicle.api.Chunk, position: Int): Unit = {
    val extent = checked(k, Refusal.MissingLink)(Reads.extent(v, n.session, n.g.revision, None))
    val held = Content.Held(n.owner, extent)
    val span = chunk.spans.head
    val place = ChronicleTables.SegmentTables.indexOf(ChronicleTables.Messages) + 1
    check(k, position >= 0 && position < extent.messages && span.start >= 0 && span.end > span.start, Refusal.MissingLink)
    val ok = s"message_id={id:String} AND length(JSONExtractString(value,'text')) >= {end:UInt64} " +
      "AND lower(hex(SHA256(substring(JSONExtractString(value,'text'),{from:UInt64},{length:UInt64}))))={excerpt:String}"
    val found = sql(v, k, s"SELECT toUInt8($ok) AS linked FROM ${ChronicleTables.Messages.name} " +
      s"WHERE ${held.rows(place)} AND ordinal={at:UInt32} LIMIT 2", List(held.table), held.parameters ++ List("id" -> text(span.messageId),
      "at" -> whole(position), "end" -> whole(span.end), "from" -> whole(span.start.toLong + 1L), "length" -> whole(span.end.toLong - span.start),
      "excerpt" -> text(Digest.hash(utf8(chunk.text)).hex)))(_.whole("linked"))
    check(k, found == Vector(1L), Refusal.MissingLink)
  }

  def locate(v: ReadView, n: Native, k: Key, chunk: chronicle.api.Chunk, ordinal: Int): Int = {
    val held = Generations.Held(n.owner, n.session, n.g.lineage, Lane.Passage, None, Some(n.origin))
    val at = ordinal.toLong
    val parent = one(k, select(v, k, held.query("r.passage_id AS id, r.value AS value", (0, at), (0, at + 1L), 2L, "r.ordinal")) { r =>
      val info = checked(k, Refusal.InvalidBytes)(Generations.closedValue(r.text("value"))._1)
      check(k, r.text("id") == info.id.toString && info.ordinal == at, Refusal.MissingLink)
      info
    })
    check(k, parent.spanCount > 0 && parent.spanCount <= ParentRows, Refusal.Limit)
    val source = chunk.spans.head
    val from: Points.Point = (parent.ordinal, 0L)
    val until: Points.Point = (parent.ordinal, parent.spanCount)
    val slices = n.g.version match {
      case None => Vector((n, from, until))
      case Some(version) => active(v, n, Lane.Span, version, k).flatMap { s =>
        val lo = if (s.lo > from) s.lo else from
        val hi = if (s.hi < until) s.hi else until
        Option.when(lo < hi)((author(v, n, s, k), lo, hi))
      }
    }
    val bound = slices.flatMap { (origin, lo, hi) =>
      // Preserve the origin-qualified Batch and staged-data reads even when a passage has carried spans.
      val spans = Generations.Held(n.owner, n.session, n.g.lineage, Lane.Span, None, Some(origin.origin))
      select(v, k, spans.query("r.passage_id AS id, toInt64(r.span) AS span_ordinal, r.value AS value", lo, hi,
        hi._2 - lo._2 + 1L, "span_ordinal")) { r =>
        check(k, r.text("id") == parent.id.toString, Refusal.MissingLink)
        val s = checked(k, Refusal.InvalidBytes)(chronicle.Wire.decode(chronicle.api.PassageSourceSpan.codecJson, chronicle.Wire.parse(r.text("value"))))
        r.whole("span_ordinal") -> s
      }
    }
    check(k, bound.map(_._1) == (0L until parent.spanCount).toVector, Refusal.MissingLink)
    val p = one(k, bound.map(_._2).filter(s => s.messageId == source.messageId && s.start <= source.start && source.end <= s.end)).messagePosition
    message(v, n, k, chunk, p)
    p
  }

  /** Scope base from the publication core, never synthesized from a passing search. */
  def scope(v: ReadView, n: Native, k: Key): Option[(Native, PublishedScope)] = n.source.published.map { at =>
    val head = if (n.current) n else parent(v, n.session, at.generation, k)
    val scope = checked(k, Refusal.InvalidRecord)(PubRow.value(required(k, v.get(Pub.name, PubRow.key(n.owner, n.session)))))
    check(k, head.g.pointer == at && scope.owner == head.owner && scope.source == head.session && scope.generation == head.origin &&
      scope.revision == head.g.revision && scope.profile == head.g.profile && scope.current == head.g.current && !scope.retired &&
      scope.lineage == head.g.lineage && scope.version == head.g.version.getOrElse(0), Refusal.MissingLink)
    head -> scope
  }
  private def active(v: ReadView, head: Native, lane: Lane, version: Int, k: Key): Vector[Segment] = {
    val prefix = LSeg.prefix(head.g.lineage, lane.sql)
    val held = sql(v, k, s"SELECT key,body,s1,n1,n2,a1 FROM ranges WHERE n1 <= {version:Int64} AND n2 > {version:Int64} ORDER BY key LIMIT ${ParentRows + 1}",
      List(SnapshotTable("ranges", LSeg.name, prefix)), List("version" -> whole(version))) { r =>
      checked(k, Refusal.InvalidInterval)(LSegRow.value(Row(LSeg.name, r.text("key"), r.text("body"),
        Columns.empty.copy(s1 = r.text("s1"), n1 = r.whole("n1"), n2 = r.whole("n2"), a1 = r.texts("a1")))))
    }.sortBy(_.lo)
    check(k, held.size <= ParentRows, Refusal.Limit)
    var end: Points.Point = (0, 0L)
    held.foreach { s =>
      check(k, s.lineage == head.g.lineage && s.kind == lane && s.lo == end && s.hi > s.lo && s.hi <= Points.Open &&
        (lane == Lane.Span || (s.lo._1 == 0 && (s.hi._1 == 0 || s.hi == Points.Open))), Refusal.InvalidInterval)
      end = s.hi
    }
    check(k, end == Points.Open, Refusal.InvalidInterval)
    held
  }
  private def author(v: ReadView, head: Native, s: Segment, k: Key): Native = {
    val owner = if (s.origin == head.origin) head else parent(v, head.session, s.origin, k)
    check(k, owner.g.lineage == head.g.lineage && owner.g.version.exists(_ <= s.since), Refusal.InvalidInterval)
    owner
  }
  def runs(v: ReadView, head: Native, k: Key): Vector[PieceRun] = head.g.version match {
    case Some(version) =>
      val all = active(v, head, Lane.Piece, version, k).flatMap { s =>
        batches(v, author(v, head, s, k), k).flatMap { b =>
          val from = b.lo._2.max(s.lo._2)
          val until = if (s.hi == Points.Open) b.hi._2 else b.hi._2.min(s.hi._2)
          Option.when(from < until)(PieceRun(b.stage, b.second, from, until))
        }
      }.sortBy(_.lo)
      check(k, all.size <= MaxPieces, Refusal.InvalidInterval)
      all
    case None => batches(v, head, k).sortBy(_.lo).map(b => PieceRun(b.stage, b.second, b.lo._2, b.hi._2))
  }
  def products(v: ReadView, limit: Long): Vector[Rows.Product] = {
    val found = catalogue(v).map(n => n -> batches(v, n, n.key))
    val all = found.flatMap(_._2)
    complement(v, all.size)
    check(First, all.iterator.map(_.rows).sum <= MaxPieces, Refusal.Limit)
    val names = all.flatMap(b => Vector(b.stage) ++ Option.when(b.second.nonEmpty)(b.second))
    check(First, names.distinct.size == names.size, Refusal.Duplicate)
    var room = limit.min(BytesCap)
    val byStage = found.flatMap { (n, bs) => bs.map { b =>
      val rows = member(v, n, n.key, b, room)
      rows.foreach { p =>
        room -= encode(p.piece).size.toLong + encode(p.link).size + p.windows.size
        check(key(p.piece), room >= 0, Refusal.Limit)
        check(key(p.link), locate(v, n, key(p.link), p.chunk, p.link.passageOrdinal) == p.message, Refusal.MissingLink)
      }
      b.stage -> rows
    }}.toMap
    found.foreach { (n, _) =>
      val named = runs(v, n, n.key)
      val dense = named.flatMap { run =>
        check(n.key, run.lo >= 0L && run.lo < run.hi && run.hi <= MaxPieces, Refusal.InvalidDensity)
        val actual = byStage.getOrElse(run.stage, refuse(n.key, Refusal.MissingLink)).map(_.piece.id.ordinal.toLong)
          .filter(i => i >= run.lo && i < run.hi)
        check(n.key, actual == (run.lo until run.hi).toVector, Refusal.InvalidDensity)
        actual
      }
      check(n.key, dense.size == n.g.pieces && dense.indices.forall(i => dense(i) == i.toLong), Refusal.InvalidDensity)
      if (n.current) scope(v, n, n.key).foreach { (_, s) =>
        check(n.key, s.runs == named && named.forall(_.vectors.nonEmpty), Refusal.MissingLink)
      }
    }
    val products = byStage.valuesIterator.flatten.toVector
    check(First, products.map(p => key(p.piece)).distinct.size == products.size && products.map(p => key(p.link)).distinct.size == products.size, Refusal.Duplicate)
    products
  }

  def fixed(v: ReadView, at: ExportWitness.Target, k: Key): Unit = ClickHouseTransferPublicationPayloadRead.fixed(v, at, k)
  /** The guard of an importer that was given the parents of a directory placement (Files), or the Store guard if it was not. */
  def fixed(v: ReadView, at: ExportWitness.Target, k: Key, parents: Option[ClickHouseTransferArchiveParents]): Unit =
    parents.fold(fixed(v, at, k))(ClickHouseTransferPublicationPayloadRead.fixed(v, at, k, _))
}
