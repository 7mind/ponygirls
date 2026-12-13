package chronicle.storage.clickhouse

import chronicle.api.PassageInfo
import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.util.UUID
import scala.collection.mutable
import scala.math.Ordering.Implicits.*

/** A bounded join of authored rows and the versions that resolve them. Never require dense authored suffixes. */
private[clickhouse] object ClickHouseTransferPublicationPayloadProof {
  import ClickHouseTransferArchiveValues.{check, refuse}
  import ClickHouseTransferPublicationPayloadRows.{kinds, lane, origin, point, shape, weight}

  val CensusRows = 128
  val PhysicalStageRows = CensusRows
  val ScanRows = 65536L
  val ScanBytes = 32L * BlockBytes
  val RetainedBytes = 4L * BlockBytes
  private val EntryRoom = 768L
  val PublicationKey = Key(Logical.Generation, Vector.empty)
  private val Zero: Points.Point = (0, 0L)

  final case class Pin(session: UUID, id: UUID, revision: Int, lineage: UUID, version: Option[Int], parent: Option[UUID], count: Long, retired: Boolean) {
    def key: Key = Key(Logical.Generation, Vector(Part.Id(session), Part.Id(id)))
  }
  def pin(g: Record.Generation): Pin = Pin(g.id.session, g.id.id, g.revision, g.lineage.fold(g.id.id)(_.id), g.lineage.map(_.version),
    g.lineage.flatMap(_.parent), g.passageCount, g.retired)
  def pin(g: StoredGeneration): Pin = Pin(g.source, g.id, g.revision, g.lineage, g.version, g.parent, g.passages.toLong, g.retired)
  def interval(s: Segment): Record.Interval = Record.Interval(s.lineage, SegmentKind.valueOf(s.kind.toString), Some(s.since), Some(s.origin),
    Position(s.lo._1, s.lo._2), s.origin, Option.when(s.until != Segment.Open)(Math.toIntExact(s.until)), Position(s.hi._1, s.hi._2))
  def payloadInterval(r: Record.Interval): Boolean = r.segment != SegmentKind.Piece
  private def coordinates(p: Position): Points.Point = (p.major, p.minor)

  /** Charge the directory and expanded byte fields before retaining them. Native control rows and staged bytes
    * have separate read ceilings. The logical count includes every payload lane, not the requested page. */
  final class Census(limit: Long) {
    private var bytes = 0L
    private val counts = mutable.Map.empty[String, Int].withDefaultValue(0)
    def admit(k: Key, category: String, data: Long): Unit = {
      val next = counts(category) + 1
      val room = limit.min(RetainedBytes) - bytes
      check(k, next <= CensusRows && data >= 0 && data <= room - EntryRoom, Refusal.Limit)
      bytes += data + EntryRoom
      counts(category) = next
    }
    def record(r: Record): Unit = r match {
      case p if kinds(p.kind) => shape(p); admit(key(p), "payload", weight(p) + encode(p).size)
      case g: Record.Generation => admit(key(g), "generations", encode(g).size)
      case i: Record.Interval => admit(key(i), "intervals", encode(i).size)
      case parent => admit(key(parent), parent.kind.toString, encode(parent).size)
    }
  }

  def pins(rows: Vector[Pin]): Map[UUID, Pin] = {
    val out = mutable.Map.empty[UUID, Pin]
    val versions = mutable.Set.empty[(UUID, Int)]
    rows.foreach { p =>
      check(p.key, !out.contains(p.id) && p.version.forall(v => versions.add((p.lineage, v))), Refusal.Duplicate)
      check(p.key, p.revision > 0 && p.version.forall(_ >= 0) && p.count >= 0 && p.count <= Int.MaxValue)
      out(p.id) = p
    }
    out.toMap
  }
  final class Directory(generations: Vector[Pin], val intervals: Vector[Record.Interval], records: Vector[Record]) {
    val byId: Map[UUID, Pin] = pins(generations)
    def generation(id: UUID, k: Key): Pin = byId.getOrElse(id, refuse(k, Refusal.MissingLink))
    private val payload = records.groupBy(_.kind)
    private val passages = payload.getOrElse(Logical.Passage, Vector.empty).map(_.asInstanceOf[Record.Passage])
    private val at = mutable.Map.empty[(UUID, Int), Record.Passage]
    private val id = mutable.Map.empty[(UUID, UUID), Record.Passage]
    passages.foreach { p =>
      check(key(p), !at.contains((p.origin, p.position)) && !id.contains((p.origin, p.id)), Refusal.Duplicate)
      at(p.origin -> p.position) = p; id(p.origin -> p.id) = p
    }
    def ordinal(row: Record): Int = row match {
      case s: Record.Span => id.getOrElse(s.origin -> s.passage, refuse(key(s), Refusal.MissingLink)).position
      case _ => 0
    }
    private def count(k: Key, n: Long, pos: Vector[Long]): Unit =
      check(k, pos.size.toLong == n && pos.indices.forall(i => pos(i) == i.toLong), Refusal.InvalidDensity)

    private def extentsOf(p: PassageInfo, spans: Vector[Record.Span], k: Key): Unit = {
      def lo(s: Record.Span) = (s.bytes.position, s.bytes.start)
      def hi(s: Record.Span) = (s.bytes.position, s.bytes.end)
      check(k, spans.headOption.exists(s => lo(s) == (p.start.messagePosition, p.start.byteOffset) && s.bytes.messageId == p.start.messageId) &&
        spans.lastOption.exists(s => hi(s) == (p.end.messagePosition, p.end.byteOffset) && s.bytes.messageId == p.end.messageId) &&
        spans.zip(spans.drop(1)).forall((a, b) => hi(a) <= lo(b)) &&
        spans.iterator.map(s => s.bytes.end.toLong - s.bytes.start).sum == p.sourceBytes, Refusal.MissingLink)
    }

    def prove(descriptions: Option[Map[Key, PassageInfo]]): Unit = {
      val versions = generations.flatMap(g => g.version.map(v => (g.lineage, v) -> g)).toMap
      intervals.foreach { r =>
        val k = key(r)
        val author = generation(r.origin, k)
        val first = r.since.getOrElse(refuse(k, Refusal.UnrepresentableStaging))
        val held = versions.getOrElse(r.lineage -> first, refuse(k, Refusal.MissingLink))
        check(k, r.stagedBy.contains(r.origin) && author.lineage == r.lineage && author.session == held.session && author.version.exists(_ <= first), Refusal.InvalidInterval)
        check(k, r.until.forall(v => v > first && versions.contains(r.lineage -> v)), Refusal.InvalidInterval)
        check(k, r.lo.major >= 0 && r.lo.minor >= 0 && coordinates(r.lo) < coordinates(r.hi) && coordinates(r.hi) <= Points.Open, Refusal.InvalidInterval)
        check(k, r.segment == SegmentKind.Span || (r.lo.major == 0 && (r.hi.major == 0 || coordinates(r.hi) == Points.Open)), Refusal.InvalidInterval)
      }
      val extents = intervals.groupBy(r => (r.lineage, r.segment))
      def active(p: Pin, segment: SegmentKind): Vector[Record.Interval] = {
        val k = Key(Logical.Interval, Vector(Part.Id(p.lineage), Part.Num(segment.ordinal)))
        val version = p.version.getOrElse(refuse(k, Refusal.InvalidInterval))
        val rows = extents.getOrElse((p.lineage, segment), Vector.empty)
          .filter(r => r.since.exists(_ <= version) && r.until.forall(_ > version)).sortBy(_.lo)
        var end = Zero
        rows.foreach { r => check(key(r), coordinates(r.lo) == end, Refusal.InvalidInterval); end = coordinates(r.hi) }
        check(k, end == Points.Open, Refusal.InvalidInterval)
        rows
      }
      // Before its own suffix a version holds exactly what its parent held, not just the same number
      // of rows. Compare the ownership function at every boundary, including the Context lane.
      def checkCarry(p: Pin, segment: SegmentKind, ranges: Vector[Record.Interval]): Unit = {
        val k = Key(Logical.Interval, Vector(Part.Id(p.lineage), Part.Num(segment.ordinal)))
        // Equal-origin boundary splits do not change ownership. Keep every interval and use the
        // first own boundary when checking the carried prefix against the parent.
        val firstOwn = ranges.indexWhere(_.origin == p.id)
        check(k, firstOwn >= 0 && ranges.iterator.drop(firstOwn).forall(_.origin == p.id), Refusal.InvalidInterval)
        p.parent match {
          case None => check(k, p.version.contains(0) && firstOwn == 0, Refusal.InvalidInterval)
          case Some(id) =>
            val parent = generation(id, k)
            check(k, parent.lineage == p.lineage && parent.session == p.session && parent.revision <= p.revision &&
              parent.version.exists(v => p.version.contains(v + 1)), Refusal.InvalidInterval)
            val earlier = active(parent, segment)
            val points = (earlier ++ ranges).iterator.map(_.lo).filter(_ < ranges(firstOwn).lo).toSet
            points.foreach { pt =>
              def ownerOf(rs: Vector[Record.Interval]) = rs.find(r => r.lo <= pt && pt < r.hi).map(_.origin)
              check(k, ownerOf(earlier) == ownerOf(ranges), Refusal.InvalidInterval)
            }
        }
      }
      val seen = mutable.Set.empty[Key]
      records.foreach { r =>
        val g = generation(origin(r), key(r))
        check(key(r), !g.retired, Refusal.MissingLink)
        ordinal(r)
      }
      generations.filterNot(_.retired).foreach { g =>
        val resolved = kinds.iterator.map { kind =>
          val segment = SegmentKind.valueOf(lane(kind).toString)
          val all = payload.getOrElse(kind, Vector.empty)
          val current = g.version match {
            case None => all.filter(origin(_) == g.id)
            case Some(_) =>
              val ranges = active(g, segment)
              checkCarry(g, segment, ranges)
              all.filter { r =>
                val pt = point(r, ordinal(r))
                ranges.exists(i => i.origin == origin(r) && pt >= coordinates(i.lo) && pt < coordinates(i.hi))
              }
          }
          current.foreach { r => if (origin(r) == g.id) seen += key(r) }
          kind -> current
        }.toMap
        val ps = resolved(Logical.Passage).map(_.asInstanceOf[Record.Passage]).sortBy(_.position)
        count(g.key, g.count, ps.map(_.position.toLong))
        check(g.key, ps.map(_.id).distinct.size == ps.size, Refusal.Duplicate)
        val spans = resolved(Logical.Span).map(_.asInstanceOf[Record.Span]).groupBy(ordinal)
        spans.foreach { (n, ss) => check(key(ss.head), ps.lift(n).exists(p => ss.forall(_.passage == p.id)), Refusal.MissingLink) }
        ps.foreach { p =>
          val k = key(p)
          val ss = spans.getOrElse(p.position, Vector.empty).sortBy(_.position)
          count(k, p.spanCount, ss.map(_.position))
          descriptions.foreach(ds => extentsOf(ds.getOrElse(k, refuse(k, Refusal.MissingLink)), ss, k))
        }
        val context = resolved(Logical.Context).map(_.asInstanceOf[Record.Context]).sortBy(_.position)
        // Context has a lane independently of messages and passages, including on an all-Context source.
        count(Key(Logical.Context, Vector(Part.Id(g.id))), context.size.toLong, context.map(_.position))
      }
      records.foreach(r => check(key(r), seen(key(r)), Refusal.InvalidInterval))
    }
  }
}
