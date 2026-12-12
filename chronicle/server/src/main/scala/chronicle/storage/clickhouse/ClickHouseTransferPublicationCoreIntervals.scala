package chronicle.storage.clickhouse

import chronicle.GenerationRows
import chronicle.storage.transfer.{Manifest as M, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.util.UUID
import scala.collection.mutable

private[clickhouse] object ClickHouseTransferPublicationCoreIntervals {
  import ClickHouseTransferPublicationCoreValues.{generationKey, local, need}
  private val first = Position(0,0L)
  private val end = Position(Points.Open._1,Points.Open._2)
  private val points = summon[Ordering[Position]]
  final case class Pin(id: GenerationId, at: Option[(UUID, Int)], parent: Option[UUID], retired: Boolean, passages: Long, pieces: Long) {
    def key: Key = generationKey(id.session,id.id)
  }
  object Pin {
    def frozen(r: Record.Generation): Pin = Pin(r.id, r.lineage.map(l => l.id -> l.version), r.lineage.flatMap(_.parent), r.retired, r.passageCount, r.lineage.fold(0L)(_.pieces))
    def native(g: StoredGeneration, retired: Boolean): Pin = Pin(GenerationId(g.source,g.id),g.version.map(g.lineage -> _),g.parent,retired,g.passages,g.pieces)
  }
  /** Locators only. Do not retain cuts, decisions, prepared rows, or interval records between units. */
  final class Pins private(val byId: Map[UUID, Pin], val versions: Map[(UUID, Int), Pin], val lines: Map[UUID,Vector[Pin]])
  object Pins {
    def apply(pins: Vector[Pin]): Pins = {
      val ids = mutable.Map.empty[UUID,Pin]; val versions = mutable.Map.empty[(UUID, Int),Pin]
      pins.foreach { p => need(ids.put(p.id.id,p).isEmpty,p.key,Refusal.Duplicate)
        p.at.foreach(a => need(versions.put(a,p).isEmpty,p.key,Refusal.Duplicate)) }
      pins.foreach { p => p.at match {
        case None => need(p.parent.isEmpty,p.key,Refusal.InvalidRecord)
        case Some((lineage,0)) => need(lineage == p.id.id && p.parent.isEmpty,p.key,Refusal.InvalidRecord)
        case Some((lineage,n)) => need(n > 0 && p.id.id != lineage && versions.get((lineage,n-1)).exists(prior => prior.id.session == p.id.session && p.parent.contains(prior.id.id)),p.key,Refusal.MissingLink)
      }}
      new Pins(ids.toMap,versions.toMap,pins.filter(_.at.isDefined).groupBy(_.at.get._1).view.mapValues(_.sortBy(_.at.get._2)).toMap)
    }
  }
  def lane(k: GenerationRows.Kind): SegmentKind = SegmentKind.valueOf(k.toString)
  def record(s: Segment): Record.Interval = {
    val k = groupKey(s.lineage,lane(s.kind)); need(s.until == Segment.Open || s.until.isValidInt,k,Refusal.InvalidInterval)
    Record.Interval(s.lineage,lane(s.kind),Some(s.since),Some(s.origin),Position(s.lo._1,s.lo._2),s.origin,
      Option.when(s.until != Segment.Open)(s.until.toInt),Position(s.hi._1,s.hi._2))
  }
  def groupKey(line: UUID, kind: SegmentKind): Key = Key(Logical.Interval,Vector(Part.Id(line),Part.Num(kind.ordinal)))
  def intervalRow(r: Record.Interval): ponygirls.clickhouse.Row = {
    shape(r); LSegRow.row(Segment(r.lineage,GenerationRows.Kind.valueOf(r.segment.toString),r.since.get,(r.lo.major,r.lo.minor),(r.hi.major,r.hi.minor),r.origin,r.until.fold(Segment.Open)(_.toLong)))
  }
  private def shape(r: Record.Interval): Unit = {
    val k = key(r); need(r.stagedBy.contains(r.origin) && r.since.exists(_ >= 0) && r.until.forall(u => r.since.exists(_ < u)),k,Refusal.InvalidInterval)
    need(r.lo.major >= 0 && r.lo.minor >= 0 && r.hi.major >= 0 && r.hi.minor >= 0 && points.lt(r.lo,r.hi) && points.lteq(r.hi,end),k,Refusal.InvalidInterval)
  }
  /** The later payload validator checks ordinals on each RESOLVED pin, not on the raw origin
    * suffix. Span coordinates retain both the passage ordinal and the within-passage ordinal. */
  final case class Membership(pin: Pin, kind: SegmentKind, ranges: Vector[Record.Interval]) {
    def origin(at: Position): Option[UUID] = ranges.find(r => points.lteq(r.lo,at) && points.lt(at,r.hi)).map(_.origin)
    /** Payload handoff: a fully exhausted stream for this pin/axis, not an origin's raw suffix.
      * Span counts come from the selected passage; Context has no separately declared count. */
    def checkDense(major: Int, members: Iterator[(UUID,Long)], declared: Option[Long]): Long = {
      val k = groupKey(pin.at.get._1,kind)
      need(major >= 0 && (kind == SegmentKind.Span || major == 0) && count.forall(declared.contains), k, Refusal.InvalidDensity)
      var range = 0; var ordinal = 0L
      members.foreach { (origin,index) =>
        val at = Position(major,ordinal)
        while (range < ranges.size && points.lteq(ranges(range).hi,at)) range += 1
        need(index == ordinal && ranges.lift(range).exists(r => points.lteq(r.lo,at) && r.origin == origin),k,Refusal.InvalidDensity)
        need(ordinal < Long.MaxValue,k,Refusal.Limit); ordinal+=1
      }
      need(declared.forall(_ == ordinal),k,Refusal.InvalidDensity); ordinal
    }
    def count: Option[Long] = kind match { case SegmentKind.Piece => Some(pin.pieces); case SegmentKind.Passage => Some(pin.passages); case _ => None }
  }
  final class Group private[ClickHouseTransferPublicationCoreIntervals](val records: Vector[Record.Interval], line: UUID, kind: SegmentKind, pins: Pins) {
    def resolved(n: Int): Membership = {
      val pin = pins.versions.get((line,n)).filterNot(_.retired).getOrElse(throw TransferFailure(Refusal.MissingLink,Some(Logical.Interval),Some(rangeOf(groupKey(line,kind)))))
      Membership(pin,kind,records.filter(r => r.since.exists(_ <= n) && r.until.forall(_ > n)).sortBy(_.lo))
    }
  }
  def admitIntervals(line: UUID, kind: SegmentKind, input: Vector[Record.Interval], pins: Pins, groupLimit: Int, native: Boolean): Group = {
    val k = groupKey(line,kind)
    need(input.size <= groupLimit,k,Refusal.Limit)
    val history = pins.lines.getOrElse(line,throw TransferFailure(Refusal.MissingLink,Some(k.kind),Some(rangeOf(k))))
    val root = history.head
    val visible = input.filter { r =>
      shape(r); val key = M.key(r); need(r.lineage == line && r.segment == kind,key,Refusal.InvalidInterval)
      val from = pins.versions.get((line,r.since.get)); val to = r.until.flatMap(v => pins.versions.get((line,v)))
      val origin = pins.byId.get(r.origin)
      need(from.nonEmpty && to.size == r.until.size && origin.exists(p => p.id.session == root.id.session && p.at.exists(a => a._1 == line && a._2 <= r.since.get)),key,Refusal.MissingLink)
      val retired = root.retired || from.exists(_.retired)
      if (retired) need(native,key,Refusal.InvalidInterval)
      else need(!origin.exists(_.retired) && !to.exists(_.retired),key,Refusal.InvalidInterval)
      !retired
    }
    val ordered = visible.sortBy(M.key)(using keyOrder)
    ordered.indices.drop(1).foreach(i => need(keyOrder.lt(M.key(ordered(i-1)),M.key(ordered(i))),k,Refusal.Duplicate))
    // Sweep half-open lifetimes, removing before adding at each version. Track missing internal
    // adjacencies: completeness is O(1) per version rather than retaining a versions × rows matrix.
    val open = new java.util.TreeMap[Position,Position](points)
    val begins = ordered.groupBy(_.since.get); val ends = ordered.filter(_.until.nonEmpty).groupBy(_.until.get)
    var gaps = 0
    def gap(a: Position,b: Position): Int = if (a == null || b == null || a == b) 0 else 1
    history.foreach { p =>
      val n = p.at.get._2
      ends.getOrElse(n,Vector.empty).foreach { r =>
        val prev = Option(open.lowerEntry(r.lo)).map(_.getValue).orNull; val next = open.higherKey(r.lo)
        need(open.remove(r.lo) == r.hi,k,Refusal.InvalidInterval)
        gaps += gap(prev,next) - gap(prev,r.lo) - gap(r.hi,next)
      }
      begins.getOrElse(n,Vector.empty).foreach { r =>
        val prev = Option(open.lowerEntry(r.lo)).map(_.getValue).orNull; val next = open.ceilingKey(r.lo)
        need((prev == null || points.lteq(prev,r.lo)) && (next == null || points.lteq(r.hi,next)),k,Refusal.InvalidInterval)
        gaps += gap(prev,r.lo) + gap(r.hi,next) - gap(prev,next); open.put(r.lo,r.hi)
      }
      if (!p.retired) need(!open.isEmpty && open.firstKey() == first && open.lastEntry().getValue == end && gaps == 0,k,Refusal.InvalidDensity)
    }
    new Group(ordered,line,kind,pins)
  }
}
