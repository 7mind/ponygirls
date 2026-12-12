package chronicle.storage.mongodb

import chronicle.GenerationRows
import chronicle.storage.transfer.{Manifest, Refusal, TransferFailure}
import java.util.UUID

/** Exact membership stored with the publication that uses it. At a switch the parent remains immutable.
  * The new generation holds the surviving/open intervals and owns the intervals its switch closed.
  * The three serving lanes are projections of the active intervals, not a second membership map. */
private[mongodb] object PublicationMembership {
  import GenerationRows.Kind
  import Points.Point
  import scala.math.Ordering.Implicits.*

  val lanes: List[Kind] = Points.kinds :+ Kind.Context
  final case class Active(run: Run, since: Int, stagedBy: Option[UUID])
  final case class Closed(kind: Kind, active: Active)
  final case class Slice(open: Map[Kind, Vector[Active]], closed: Vector[Closed]) {
    def of(kind: Kind): Vector[Active] = open.getOrElse(kind, Vector.empty)
    def held: Held = Held(of(Kind.Piece).map(_.run), of(Kind.Passage).map(_.run), of(Kind.Span).map(_.run))
  }

  def root(generation: UUID): Slice = {
    val initial = Vector(Active(Run(generation, Points.First, Points.Open), 0, Some(generation)))
    Slice(lanes.iterator.map(_ -> initial).toMap, Vector.empty)
  }

  /** A switch closes only the parent intervals that intersect one of its replacements. A remnant is a
    * new interval with the new since, not the old interval with a shortened range. Provenance stays put. */
  def next(parent: Slice, own: List[(Kind, List[(Point, Point)])], generation: UUID, version: Int): Slice = {
    val closed = Vector.newBuilder[Closed]
    val open = own.iterator.map { (kind, incoming) =>
      val carried = parent.of(kind).flatMap { active =>
        val run = active.run
        val touching = incoming.filter((lo, hi) => lo < run.hi && run.lo < hi)
        if (touching.isEmpty) Vector(active)
        else {
          closed += Closed(kind, active)
          val remaining = Vector.newBuilder[Active]
          def keep(lo: Point, hi: Point): Unit =
            if (lo < hi) remaining += active.copy(run = Run(run.origin, lo, hi), since = version)
          var available = run.lo
          touching.foreach { (lo, hi) =>
            keep(available, lo)
            if (available < hi) available = hi
          }
          keep(available, run.hi)
          remaining.result()
        }
      }
      val added = incoming.iterator.map((lo, hi) => Active(Run(generation, lo, hi), version, Some(generation)))
      kind -> (carried ++ added).sortBy(_.run.lo)
    }.toMap
    Slice(open, closed.result())
  }

  def record(lineage: UUID, kind: Kind, active: Active, until: Option[Int]): Manifest.Record.Interval = {
    val Run(origin, lo, hi) = active.run
    Manifest.Record.Interval(lineage, Manifest.SegmentKind.valueOf(kind.toString), Some(active.since), active.stagedBy,
      Manifest.Position(lo._1, lo._2), origin, until, Manifest.Position(hi._1, hi._2))
  }

  def validateLane(lineage: UUID, kind: Kind, rows: Iterator[(Point, Point)]): Unit = {
    val key = Manifest.Key(Manifest.Kind.Interval, Vector(Manifest.Part.Id(lineage), Manifest.Part.Num(Manifest.SegmentKind.valueOf(kind.toString).ordinal)))
    def invalid(): Nothing = throw TransferFailure(Refusal.InvalidInterval, Some(key.kind), Some(Manifest.rangeOf(key)))
    var until = Points.First
    rows.foreach { (lo, hi) =>
      if (lo != until || hi <= lo) invalid()
      until = hi
    }
    if (until != Points.Open) invalid()
  }

  /** The input is the authoritative intervals visible at this version and those closed by its switch.
    * Promotion derives the serving runs here and does not take a separate resolved map from the caller. */
  def at(lineage: UUID, version: Int, active: Vector[Manifest.Record.Interval], closed: Vector[Manifest.Record.Interval]): Slice = {
    def invalid(): Nothing = {
      val key = Manifest.Key(Manifest.Kind.Interval, Vector(Manifest.Part.Id(lineage)))
      throw TransferFailure(Refusal.InvalidInterval, Some(Manifest.Kind.Interval), Some(Manifest.rangeOf(key)))
    }
    def run(row: Manifest.Record.Interval): Active = Active(Run(row.origin, (row.lo.major, row.lo.minor), (row.hi.major, row.hi.minor)),
      row.since.getOrElse(invalid()), row.stagedBy)
    if (active.exists(r => r.lineage != lineage || r.since.forall(_ > version) || r.until.exists(_ <= version)) ||
      closed.exists(r => r.lineage != lineage || !r.until.contains(version))) invalid()
    Manifest.validateIntervals(active ++ closed)
    val open = active.groupMap(row => Kind.valueOf(row.segment.toString))(run).view.mapValues(_.sortBy(_.run.lo)).toMap
    lanes.foreach(kind => validateLane(lineage, kind, open.getOrElse(kind, Vector.empty).iterator.map(r => (r.run.lo, r.run.hi))))
    Slice(open, closed.map(row => Closed(Kind.valueOf(row.segment.toString), run(row))))
  }
}
