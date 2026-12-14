package chronicle.storage.mongodb

import chronicle.GenerationRows
import java.util.UUID
import scala.math.Ordering.Implicits.*
import scala.util.Random

/** What the generations of a lineage hold, computed ([[Runs]]), against a model that keeps every version's rows
  * whole: for each version of a generated lineage and each point of a kind, the generation that wrote the row that
  * the version holds there. The runs of a version must name that generation at every point, lie end to end from the
  * first point to the open end, and be the parent's runs outside the version's own ranges; a page of ordinals must be
  * the parts of the runs at exactly those ordinals; what a version supersedes must be the parent's pieces under the
  * version's own; and the runs of a scope document must be the pieces that the generation has, no run empty. It
  * needs no server. */
final class MongoRunsTest extends munit.FunSuite {
  import Points.Point
  private def id(number: Int): UUID = new UUID(7L, number.toLong)
  /** The run of `runs` that holds `point`: exactly one, or the case fails. */
  private def origin(runs: Vector[Run], point: Point): UUID = runs.filter(run => run.lo <= point && point < run.hi) match {
    case Vector(one) => one.origin
    case found => fail(s"$point lies in ${found.size} runs of $runs")
  }
  private def endToEnd(runs: Vector[Run]): Unit = {
    assertEquals((runs.head.lo, runs.last.hi), (Points.First, Points.Open), runs.toString)
    runs.zip(runs.tail).foreach((one, next) => assertEquals(one.hi, next.lo, runs.toString))
    assert(runs.forall(run => run.lo < run.hi), s"an empty run: $runs")
  }
  /** Ranges of a version's own in the order of their points and apart from each other, the last of them open, as
    * `PublicationRules.ownRanges` gives them: between the points of `marks`, taken two by two. */
  private def own(random: Random, points: Vector[Point]): List[(Point, Point)] = {
    val marks = random.shuffle(points).take(1 + 2 * random.nextInt(3)).sorted
    marks.dropRight(1).grouped(2).collect { case Vector(lo, hi) if lo < hi => (lo, hi) }.toList :+ (marks.last, Points.Open)
  }

  test("the runs of each version of a lineage name, at every point, the generation whose row the version holds there: its own inside its own ranges, its parent's outside them; they lie end to end from the first point to the open end; and the parent's runs are not changed by it") {
    val random = new Random(20261208L)
    val ordinals = (0 until 60).toVector.map(ordinal => (0, ordinal.toLong): Point)
    val spans = (for { passage <- 0 until 8; span <- 0 until 6 } yield (passage, span.toLong): Point).toVector
    for (points <- List(ordinals, spans); _ <- 0 until 40) {
      var runs = Vector(Run(id(0), Points.First, Points.Open))
      var model = points.map(_ -> id(0)).toMap
      for (version <- 1 to 12) {
        val ranges = own(random, points)
        val parent = runs
        runs = Runs.next(parent, ranges, id(version))
        model = model.map((point, held) => point -> (if (ranges.exists((lo, hi) => lo <= point && point < hi)) id(version) else held))
        endToEnd(runs)
        points.foreach(point => assertEquals(origin(runs, point), model(point), s"version $version at $point of $runs, own $ranges"))
        assertEquals(origin(runs, (Points.Open._1, Points.Open._2 - 1L)), id(version), "the open end is the latest version's")
        assert(runs.size <= parent.size + 2 * ranges.size, s"${runs.size} runs of ${parent.size} and ${ranges.size} ranges")
      }
    }
  }

  test("a version holds what its parent holds of each kind outside its own ranges of that kind, and a root one open run of itself for each kind") {
    val root = Runs.root(id(0))
    assertEquals(root, Held(Vector(Run(id(0), (0, 0L), Points.Open)), Vector(Run(id(0), (0, 0L), Points.Open)), Vector(Run(id(0), (0, 0L), Points.Open))))
    assertEquals(root.size, 3)
    val kinds = GenerationRows.Kind
    val next = Runs.next(root, List(kinds.Piece -> List(((0, 10L), (0, 20L)), ((0, 50L), Points.Open)), kinds.Passage -> List(((0, 4L), Points.Open)), kinds.Span -> List(((4, 2L), Points.Open)),
      kinds.Context -> List(((0, 7L), Points.Open))), id(1))
    assertEquals(next.piece, Vector(Run(id(0), (0, 0L), (0, 10L)), Run(id(1), (0, 10L), (0, 20L)), Run(id(0), (0, 20L), (0, 50L)), Run(id(1), (0, 50L), Points.Open)))
    assertEquals(next.passage, Vector(Run(id(0), (0, 0L), (0, 4L)), Run(id(1), (0, 4L), Points.Open)))
    assertEquals(next.span, Vector(Run(id(0), (0, 0L), (4, 2L)), Run(id(1), (4, 2L), Points.Open)))
    assertEquals((next.size, next.of(kinds.Span), next.of(kinds.Piece)), (8, next.span, next.piece))
    val publication = PublicationMembership.next(PublicationMembership.root(id(0)), List(kinds.Context -> List(((0, 7L), Points.Open))), id(1), 1)
    val context = publication.of(kinds.Context).map(_.run)
    assertEquals((origin(context, (0, 6L)), origin(context, (0, 7L))), (id(0), id(1)))
    intercept[IllegalArgumentException](Runs.next(root, List(kinds.Piece -> List(((0, 1L), Points.Open))), id(1)))
  }

  test("a page of ordinals is the parts of the runs at exactly those ordinals, in their order, each with the generation that wrote it; a page beyond what the runs of a kind hold is empty") {
    val random = new Random(8L)
    val points = (0 until 80).toVector.map(ordinal => (0, ordinal.toLong): Point)
    for (_ <- 0 until 60) {
      var runs = Vector(Run(id(0), Points.First, Points.Open))
      (1 to 5).foreach(version => runs = Runs.next(runs, own(random, points), id(version)))
      val (from, until) = { val one = random.nextInt(90); val other = random.nextInt(90); (math.min(one, other).toLong, math.max(one, other).toLong) }
      val parts = Runs.ordinals(runs, from, until)
      assertEquals(parts.flatMap(part => (part.lo._2 until part.hi._2).map(_ -> part.origin)), (from until until).toVector.map(ordinal => ordinal -> origin(runs, (0, ordinal))), s"$from to $until of $runs")
      assert(parts.forall(part => part.lo._1 == 0 && part.hi._1 == 0 && part.lo < part.hi))
    }
    assertEquals(Runs.ordinals(Vector(Run(id(0), (0, 0L), (0, 10L))), 10L, 20L), Vector.empty)
    assertEquals(Runs.cut(Vector(Run(id(0), (0, 0L), (3, 2L)), Run(id(1), (3, 2L), Points.Open)), (3, 0L), (3, 5L)), Vector(Run(id(0), (3, 0L), (3, 2L)), Run(id(1), (3, 2L), (3, 5L))))
  }

  test("what a version supersedes is the pieces that its parent holds under the version's own ranges, as far as the parent has pieces: each a generation with the ordinals of its pieces, and nothing else") {
    val random = new Random(99L)
    val points = (0 until 70).toVector.map(ordinal => (0, ordinal.toLong): Point)
    for (_ <- 0 until 80) {
      var parent = Vector(Run(id(0), Points.First, Points.Open))
      (1 to 4).foreach(version => parent = Runs.next(parent, own(random, points), id(version)))
      val ranges = own(random, points)
      val pieces = random.nextInt(90)
      val found = Runs.superseded(parent, ranges, pieces)
      val expected = (0 until pieces).filter(ordinal => ranges.exists((lo, hi) => lo <= (0, ordinal.toLong) && (0, ordinal.toLong) < hi)).map(ordinal => origin(parent, (0, ordinal.toLong)) -> ordinal.toLong)
      assertEquals(found.flatMap((generation, lo, hi) => (lo until hi).map(generation -> _)).sortBy(_._2), expected.toVector, s"own $ranges of $parent with $pieces pieces")
      assert(found.forall((_, lo, hi) => lo < hi), s"an empty range: $found")
    }
    assertEquals(Runs.superseded(Vector(Run(id(0), Points.First, Points.Open)), List(((0, 5L), Points.Open)), 5), Vector.empty, "a version that begins where its parent ends supersedes nothing")
    assertEquals(Runs.superseded(Vector(Run(id(0), Points.First, Points.Open)), List(((0, 2L), (0, 3L)), ((0, 5L), Points.Open)), 9), Vector((id(0), 2L, 3L), (id(0), 5L, 9L)))
  }

  test("the runs of a scope document are the pieces that the generation has, in their order and none of them empty: a generation without a piece has none, and a run beyond its last piece is cut or left out") {
    val held = Vector(Run(id(0), (0, 0L), (0, 10L)), Run(id(1), (0, 10L), (0, 20L)), Run(id(0), (0, 20L), (0, 50L)), Run(id(1), (0, 50L), Points.Open))
    assertEquals(Published.runs(held, 64), Vector(PieceRun(id(0), 0, 10), PieceRun(id(1), 10, 20), PieceRun(id(0), 20, 50), PieceRun(id(1), 50, 64)))
    assertEquals(Published.runs(held, 50), Vector(PieceRun(id(0), 0, 10), PieceRun(id(1), 10, 20), PieceRun(id(0), 20, 50)))
    assertEquals(Published.runs(held, 15), Vector(PieceRun(id(0), 0, 10), PieceRun(id(1), 10, 15)))
    assertEquals(Published.runs(Runs.root(id(0)).piece, 0), Vector.empty)
    assertEquals(Published.runs(Runs.root(id(0)).piece, Int.MaxValue), Vector(PieceRun(id(0), 0, Int.MaxValue)))
  }
}
