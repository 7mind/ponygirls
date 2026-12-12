package chronicle.storage.clickhouse

import chronicle.{GenerationRows, Wire}
import chronicle.api.{Chunk, IngestRequest, PassageInfo}
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import java.util.UUID
import scala.collection.mutable
import scala.util.control.NonFatal

private[clickhouse] object ClickHouseTransferPublicationTagsFacts {
  val kinds = Set(Logical.PublicationTag, Logical.LineageTag, Logical.TagDelta)
  // Caps for the small offline census, not an estimate of the size of a serving corpus.
  val GroupRows = 128
  val GroupBytes = 128L * 1024
  val CensusRows = 512
  val CensusBytes = 1024L * 1024
  val restoredSweep = Vector(Logical.TagDelta, Logical.PublicationTag, Logical.LineageTag,
    Logical.Generation, Logical.Interval, Logical.Passage, Logical.Piece)
  val scan = restoredSweep ++ Vector(Logical.Source, Logical.Revision)

  def refuse(k: Key, code: Refusal): Nothing = throw TransferFailure(code, Some(k.kind), Some(rangeOf(k)))
  def requireAt(ok: Boolean, k: Key, code: Refusal): Unit = if (!ok) refuse(k, code)
  def checked[A](k: Key)(work: => A): A = try work catch {
    case e: TransferFailure => throw e
    case NonFatal(_) => refuse(k, Refusal.InvalidRecord)
  }
  def groupKey(kind: Logical, id: UUID): Key = Key(kind, Vector(Part.Id(id)))
  def tagKey(kind: Logical, id: UUID, tag: String): Key = Key(kind, Vector(Part.Id(id), Part.Text(tag)))
  def subject(k: Key): UUID = k.parts.head match {
    case Part.Id(id) => id
    case _ => refuse(k, Refusal.InvalidRecord)
  }
  def json(k: Key, value: Value): Json = value match {
    case Value.SemanticJson(j) => j
    case _: Value.Blocked => refuse(k, Refusal.Limit)
    case _ => refuse(k, Refusal.InvalidRecord)
  }
  def passage(k: Key, j: Json, id: UUID, ordinal: Long): List[String] = checked(k) {
    val info = Wire.decode(PassageInfo.codecJson, j)
    requireAt(info.id == id && info.ordinal.toLong == ordinal, k, Refusal.InvalidRecord)
    info.tags
  }
  def piece(k: Key, j: Json, id: Option[UUID]): List[String] = checked(k) {
    val chunk = Wire.decode(Chunk.codecJson, j)
    requireAt(id.forall(_ == chunk.id), k, Refusal.InvalidRecord)
    chunk.tags
  }
  def metadata(k: Key, j: Json): List[String] = checked(k) {
    Wire.decode(IngestRequest.codecJson, j.deepMerge(Json.obj("messages" -> Json.arr(), "files" -> Json.arr()))).metadata.tags
  }

  final class Budget(maxRows: Int, maxBytes: Long) {
    private var rows = 0
    private var bytes = 0L
    def add(k: Key, size: Long): Unit = {
      requireAt(size >= 0L && rows < maxRows && size <= maxBytes - bytes, k, Refusal.Limit)
      rows += 1
      bytes += size
    }
  }
  // Full order keys include the original UTF-8 bytes, not just the native digest used to find the row.
  def orderBytes(k: Key): Long = encodeKey(k).size.toLong + ClickHouseTransferStage.id(k).length + Measure.HeaderBytes

  final case class Generation(id: UUID, source: UUID, lineage: UUID, version: Option[Int], parent: Option[UUID], pieces: Long, retired: Boolean) {
    def originPieces: Boolean = parent.isEmpty
  }
  def generation(r: Record.Generation): Generation = Generation(r.id.id, r.id.session, r.lineage.fold(r.id.id)(_.id),
    r.lineage.map(_.version), r.lineage.flatMap(_.parent), r.lineage.fold(0L)(_.pieces), r.retired)
  final case class Points(origin: UUID, ordinal: Long, tags: List[String])
  final case class Window(origin: UUID, lo: Long, hi: Long)

  def window(k: Key, origin: UUID, lo: (Int, Long), hi: (Int, Long)): Window = {
    requireAt(lo._1 == 0 && lo._2 >= 0L && (hi._1 == 0 || hi == (GenerationRows.openMajor, GenerationRows.openEnd)) && hi._2 > lo._2,
      k, Refusal.InvalidInterval)
    Window(origin, lo._2, hi._2)
  }

  /** The generation relation on PostgreSQL's write path is not a projection of the lineage's current answer. */
  def membership(g: Generation, passages: Vector[Points], pieces: Vector[Points]): Set[String] = {
    val local = passages.iterator.filter(_.origin == g.id) ++ pieces.iterator.filter(p => p.origin == g.id && g.originPieces)
    local.flatMap(_.tags).toSet
  }

  /** Counts are for the points held by one version (including carried pieces), never its passage tags. */
  def counts(g: Generation, pieces: Vector[Points], windows: Vector[Window]): Map[String, Long] = {
    val k = groupKey(Logical.LineageTag, g.lineage)
    val ordered = windows.sortBy(_.lo)
    requireAt(ordered.zip(ordered.drop(1)).forall((a, b) => a.hi <= b.lo), k, Refusal.InvalidInterval)
    val admitted = pieces.filter(p => ordered.exists(w => p.origin == w.origin && p.ordinal >= w.lo && p.ordinal < w.hi)).sortBy(_.ordinal)
    requireAt(admitted.size == g.pieces && admitted.iterator.zipWithIndex.forall((p, i) => p.ordinal == i.toLong), k, Refusal.InvalidDensity)
    TagCounts.counted(admitted.map(_.tags))
  }

  def equal(kind: Logical, id: UUID, expected: Set[String], found: Set[String]): Unit = {
    (expected.diff(found).iterator ++ found.diff(expected).iterator).nextOption().foreach { tag =>
      refuse(tagKey(kind, id, tag), Refusal.ManifestMismatch)
    }
  }

  final class Census(answer: Long, bytes: Long, weight: Record => Long) {
    private val total = new Budget(CensusRows, CensusBytes.min(bytes).min(answer))
    private val tagGroups = mutable.Map.empty[(Logical, UUID), Budget]
    private val seen = mutable.HashSet.empty[Key]
    private val claim = mutable.HashSet.empty[(UUID, String)]
    private val generations = mutable.Map.empty[UUID, Generation]
    private val portable = mutable.Map.empty[UUID, Record.Generation]
    private val sourceIds = mutable.HashSet.empty[UUID]
    private val revisionIds = mutable.HashSet.empty[RevisionId]
    private val sources = mutable.Map.empty[UUID, Record.Source]
    private val revisions = mutable.Map.empty[RevisionId, Record.Revision]
    private val intervals = Vector.newBuilder[Record.Interval]
    private val passages = Vector.newBuilder[Points]
    private val pieces = Vector.newBuilder[Points]
    private val publication = mutable.Map.empty[UUID, Set[String]]
    private val lineage = mutable.Map.empty[UUID, Map[String, Long]]

    def add(row: Record): Unit = {
      val relevant = row match {
        case r: Record.Source => sourceIds(r.session)
        case r: Record.Revision => revisionIds(r.id)
        case _ => true
      }
      if (!relevant) return
      val k = key(row)
      // Do not turn a signed or zero outstanding delta into applied history, or waive its excluded flat stage.
      if (row.kind == Logical.TagDelta) refuse(k, Refusal.UnrepresentableStaging)
      val size = weight(row) + orderBytes(k)
      total.add(k, size)
      requireAt(seen.add(k), k, Refusal.Duplicate)
      if (kinds(row.kind) || row.kind == Logical.Passage || row.kind == Logical.Piece)
        tagGroups.getOrElseUpdate((row.kind, subject(k)), new Budget(GroupRows, GroupBytes.min(answer))).add(k, size)
      row match {
        case r: Record.Generation =>
          requireAt(!generations.contains(r.id.id), k, Refusal.Duplicate)
          // Gen's native row contains the cut itself, not just the portable window reference.
          requireAt(!r.lineage.flatMap(_.cut).exists(_.isInstanceOf[Value.Blocked]), k, Refusal.Limit)
          generations(r.id.id) = generation(r); portable(r.id.id) = r
          sourceIds += r.id.session
          if (!r.retired) revisionIds += RevisionId(r.id.session, r.revision)
        case r: Record.Source => sources(r.session) = r
        case r: Record.Revision => revisions(r.id) = r
        case r: Record.Interval if r.segment == SegmentKind.Piece => intervals += r
        case _: Record.Interval => ()
        case r: Record.Passage => passages += Points(r.origin, r.position.toLong, passage(k, json(k, r.payload), r.id, r.position.toLong))
        case r: Record.Piece => pieces += Points(r.id.origin, r.id.ordinal, piece(k, json(k, r.payload), Some(r.id.id)))
        case r: Record.PublicationTag => publication(r.generation) = publication.getOrElse(r.generation, Set.empty) + r.tag
        case r: Record.LineageTag =>
          requireAt(r.pieces > 0L, k, Refusal.InvalidRecord)
          requireAt(claim.add(r.lineage -> TagCounts.digest(r.tag)), k, Refusal.Duplicate)
          lineage(r.lineage) = lineage.getOrElse(r.lineage, Map.empty).updated(r.tag, r.pieces)
        case _ => refuse(k, Refusal.InvalidRecord)
      }
    }

    def archiveKeys: Vector[Key] = {
      val sourceKeys = sourceIds.iterator.map(id => Key(Logical.Source, Vector(Part.Id(id))))
      val revisionKeys = revisionIds.iterator.map(r => Key(Logical.Revision, Vector(Part.Id(r.session), Part.Num(r.revision.toLong))))
      (sourceKeys ++ revisionKeys).toVector.sorted(using keyOrder)
    }

    def finish(): Map[Key, ponygirls.clickhouse.Row] = {
      val pass = passages.result(); val ps = pieces.result(); val cuts = intervals.result()
      val current = sources.valuesIterator.flatMap(s => s.published.map(_ -> s)).toMap
      (publication.keySet.iterator ++ pass.iterator.map(_.origin) ++ ps.iterator.map(_.origin)).foreach { id =>
        requireAt(generations.get(id).exists(!_.retired), groupKey(Logical.PublicationTag, id), Refusal.MissingLink)
      }
      generations.valuesIterator.foreach { g =>
        val k = groupKey(Logical.PublicationTag, g.id)
        // A live flat pointer needs the joined flat search/pin representation, not an invented version zero.
        requireAt(g.retired || g.version.nonEmpty || !current.contains(g.id), k, Refusal.SourceLayout)
        equal(Logical.PublicationTag, g.id, if (g.retired) Set.empty else membership(g, pass, ps), publication.getOrElse(g.id, Set.empty))
      }
      val latest = generations.valuesIterator.filter(g => g.version.nonEmpty && !g.retired).toVector.groupBy(_.lineage).map { (id, history) =>
        val k = groupKey(Logical.LineageTag, id)
        requireAt(history.map(_.version).distinct.size == history.size, k, Refusal.Duplicate)
        id -> history.maxBy(_.version.get)
      }
      current.foreach { (id, s) =>
        val k = groupKey(Logical.LineageTag, id)
        val g = generations.getOrElse(id, refuse(k, Refusal.MissingLink))
        requireAt(g.source == s.session && !s.tombstone, k, Refusal.MissingLink)
        requireAt(g.retired || latest.get(g.lineage).exists(_.id == id), k, Refusal.InvalidInterval)
      }
      lineage.keysIterator.foreach { id =>
        requireAt(generations.get(id).exists(g => !g.retired && g.lineage == id && g.version.contains(0)),
          groupKey(Logical.LineageTag, id), Refusal.MissingLink)
      }
      latest.valuesIterator.flatMap { g =>
        val k = groupKey(Logical.LineageTag, g.lineage)
        val tags = lineage.getOrElse(g.lineage, Map.empty)
        val source = current.get(g.id)
        requireAt(generations.get(g.lineage).exists(r => r.source == g.source && r.version.contains(0)), k, Refusal.MissingLink)
        if (tags.nonEmpty || source.nonEmpty) {
          val windows = cuts.collect {
            case i if i.lineage == g.lineage && i.since.exists(_ <= g.version.get) && i.until.forall(_ > g.version.get) =>
              window(k, i.origin, (i.lo.major, i.lo.minor), (i.hi.major, i.hi.minor))
          }
          checkCounts(g, ps, windows, tags, complete = source.nonEmpty)
        }
        source.flatMap { s =>
          requireAt(s.session == g.source && !s.tombstone, k, Refusal.MissingLink)
          val rev = revisions.getOrElse(RevisionId(g.source, portable(g.id).revision), refuse(k, Refusal.MissingLink))
          val product = PubTagRow.row(PubTagRow.of(s.owner, g.source, tags.keys, metadata(k, json(k, rev.envelope))))
          requireAt(Measure.of(product) <= GroupBytes.min(answer), k, Refusal.Limit)
          tags.keysIterator.map(tagKey(Logical.LineageTag, g.lineage, _)).maxOption(using keyOrder).map(_ -> product)
        }
      }.toMap
    }
  }

  def checkCounts(g: Generation, pieces: Vector[Points], windows: Vector[Window], actual: Map[String, Long], complete: Boolean): Unit = {
    val expected = counts(g, pieces, windows)
    if (complete) equal(Logical.LineageTag, g.lineage, expected.keySet, actual.keySet)
    actual.foreach { (tag, count) =>
      requireAt(expected.get(tag).contains(count), tagKey(Logical.LineageTag, g.lineage, tag), Refusal.ManifestMismatch)
    }
  }
}
