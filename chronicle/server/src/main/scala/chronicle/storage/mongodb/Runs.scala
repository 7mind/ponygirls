package chronicle.storage.mongodb

import chronicle.{GenerationRows, PublicationRules}
import java.util.UUID

/** A position in the rows of one kind that a generation holds (`PublicationRules.Point`): (major, ordinal), the major
  * the passage's ordinal of a span and 0 for every other kind. Points order by their major and then by their
  * ordinal. */
private[mongodb] object Points {
  type Point = PublicationRules.Point
  /** The first point of every kind. */
  val First: Point = (0, 0L)
  /** The open end of a run: a root holds all the rows that it wrote. */
  val Open: Point = (GenerationRows.openMajor, GenerationRows.openEnd)
  /** The kinds of rows that this storage keeps of a generation. It keeps no Context span: no member of a port reads
    * one. */
  val kinds: List[GenerationRows.Kind] = List(GenerationRows.Kind.Piece, GenerationRows.Kind.Passage, GenerationRows.Kind.Span)
}

/** A run of the rows of one kind that a generation holds: the rows that the generation `origin` wrote at the points
  * from `lo` to below `hi`. */
private[mongodb] final case class Run(origin: UUID, lo: Points.Point, hi: Points.Point)

/** What a published generation holds, for each kind of row the runs in the order of their points. The runs of a
  * kind lie end to end from the first point to the open end: every point is in exactly one of them, and the row at a
  * point is the row that the run's origin wrote there. So the ordinals of what a generation holds are dense, and a
  * page of them is the rows of a few runs.
  *
  * A root holds one open run of itself for each kind ([[Runs.root]]); a later version of a lineage holds what its
  * parent holds outside its own ranges, and its own rows inside them ([[Runs.next]]). A generation's runs are
  * computed once, by its switch, and never changed: a later version writes runs of its own. */
private[mongodb] final case class Held(piece: Vector[Run], passage: Vector[Run], span: Vector[Run]) {
  def of(kind: GenerationRows.Kind): Vector[Run] = kind match {
    case GenerationRows.Kind.Piece => piece
    case GenerationRows.Kind.Passage => passage
    case GenerationRows.Kind.Span => span
    case GenerationRows.Kind.Context => throw new IllegalArgumentException("this storage keeps no Context span")
  }
  /** The runs of all kinds together: what the bound of a generation's runs counts. */
  def size: Int = piece.size + passage.size + span.size
}

/** The runs of generations, computed: nothing here reads or writes the store. */
private[mongodb] object Runs {
  import Points.Point
  import scala.math.Ordering.Implicits.*

  /** What a root holds: for each kind every row that it wrote. */
  def root(generation: UUID): Held = {
    val all = Vector(Run(generation, Points.First, Points.Open))
    Held(all, all, all)
  }

  /** The runs of one kind that the next version of a lineage holds, `generation`, whose parent holds `parent` and
    * whose own ranges of the kind are `own`, in the order of their points and apart from each other
    * (`PublicationRules.ownRanges`): every run of the parent less the own ranges, the parts outside them with their
    * origin, and each own range with the version as its origin, in the order of their points. */
  def next(parent: Vector[Run], own: List[(Point, Point)], generation: UUID): Vector[Run] = {
    val kept = parent.flatMap { run =>
      val (parts, from) = own.foldLeft((Vector.empty[Run], run.lo)) { case ((parts, from), (lo, hi)) =>
        if (hi <= from || run.hi <= lo) (parts, from)
        else (if (from < lo) parts :+ Run(run.origin, from, lo) else parts, hi)
      }
      if (from < run.hi) parts :+ Run(run.origin, from, run.hi) else parts
    }
    (kept ++ own.map((lo, hi) => Run(generation, lo, hi))).sortBy(_.lo)
  }
  /** What the next version of a lineage holds ([[next]] for each kind): `own` is `PublicationRules.ownRanges` of the
    * parent's cut, of which the ranges of the Context spans are no kind of this storage. */
  def next(parent: Held, own: List[(GenerationRows.Kind, List[(Point, Point)])], generation: UUID): Held = {
    def of(kind: GenerationRows.Kind): Vector[Run] =
      next(parent.of(kind), own.collectFirst { case (`kind`, ranges) => ranges }.getOrElse(throw new IllegalArgumentException(s"a version without its ranges of the kind $kind")), generation)
    Held(of(GenerationRows.Kind.Piece), of(GenerationRows.Kind.Passage), of(GenerationRows.Kind.Span))
  }

  /** The parts of `runs` at the points from `from` to below `until`, in the order of their points. */
  def cut(runs: Vector[Run], from: Point, until: Point): Vector[Run] = runs.flatMap { run =>
    val (lo, hi) = (if (run.lo > from) run.lo else from, if (run.hi < until) run.hi else until)
    Option.when(lo < hi)(Run(run.origin, lo, hi))
  }
  /** The parts of the runs of a kind whose point is an ordinal, at the ordinals from `from` to below `until`. */
  def ordinals(runs: Vector[Run], from: Long, until: Long): Vector[Run] = cut(runs, (0, from), (0, until))

  /** The pieces of its parent that a version put pieces of its own in the place of: every run of pieces that the
    * parent holds, `parent`, cut by every range of the version's own pieces, `own`, and no further than the parent's
    * count of pieces, `pieces`. Each is an origin with the ordinals from the first number to below the second: the
    * search no longer selects these pieces of that origin once the version is published. */
  def superseded(parent: Vector[Run], own: List[(Point, Point)], pieces: Int): Vector[(UUID, Long, Long)] =
    own.toVector.flatMap((lo, hi) => cut(parent, lo, if (hi < (0, pieces.toLong)) hi else (0, pieces.toLong))).map(run => (run.origin, run.lo._2, run.hi._2))
}
