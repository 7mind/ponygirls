package haystack.query

import munit.FunSuite
import java.time.Instant
import haystack.retrieval.ProjectionPolicy

/** Blackbox-Atomic: the exact decimals of a find's score, the relevance order, and the named bounds of the kernel. */
class FindScoreTest extends FunSuite {
  test("S1: a contribution is the reciprocal rank rounded half-even to 30 fractional digits") {
    assertEquals(Score.text(Score.contribution(1)), "0.016393442622950819672131147541")
    assertEquals(Score.text(Score.contribution(2)), "0.016129032258064516129032258065")
    assertEquals(Score.text(Score.contribution(100)), "0.006250000000000000000000000000")
    assertEquals(Score.contribution(Score.LexicalRank), Score.contribution(1))
    intercept[IllegalArgumentException](Score.contribution(0))
  }
  test("S1: a sum is exact, and its text has exactly 30 fractional digits") {
    assertEquals(Score.text(Score.sum(Vector(Score.contribution(1), Score.contribution(2)))), "0.032522474881015335801163405606")
    assertEquals(Score.text(Score.sum(Vector.fill(62)(Score.contribution(1)))), "1.016393442622950819672131147542")
    assertEquals(Score.text(Score.sum(Vector.fill(128)(Score.contribution(1)) ++ Vector.fill(128)(Score.contribution(100)))), "2.898360655737704918032786885248")
    assertEquals(Score.text(Score.sum(Vector.empty)), "0.000000000000000000000000000000")
    assertEquals(Score.text(Score.Zero), "0.000000000000000000000000000000")
    intercept[ArithmeticException](Score.text(BigDecimal("0.0000000000000000000000000000001")))
  }
  test("S1: the named bounds") {
    assertEquals(FindBounds.Paged, FindBounds(100, 100, 100))
    assertEquals((FindBounds.NearestPerText, FindBounds.NearestPage, ProjectionPolicy.MaxChunkBytes), (100, 100, 262144))
    // A later read by the weight of its chunks: whole pages, at most the ranking's thousand, at least a page.
    assertEquals(Vector(4, 8192, 26214, 26215, 32768, 131072, 131073, 262144).map(bytes => FindBounds.weighed(ProjectionPolicy("s1", true, Vector.empty, bytes))),
      Vector(1000, 1000, 1000, 900, 800, 200, 100, 100).map(FindBounds(100, 100, _)))
    assertEquals((FindBounds.MaxSemanticTexts, Evidence.Chars, Evidence.Lead, Score.Scale, Score.LexicalRank), (8, 240, 60, 30, 1))
    intercept[IllegalArgumentException](FindBounds(0, 1, 1))
    intercept[IllegalArgumentException](FindBounds(1, 0, 0))
    intercept[IllegalArgumentException](FindBounds(1, 2, 1))
    intercept[IllegalArgumentException](FindBounds(1, 2, 3))
  }
  test("S2: relevance order is the higher score, then the later modification, then the key by its UTF-8 bytes") {
    val at = Instant.parse("2026-10-07T18:00:00Z")
    def position(score: Int, seconds: Long, project: String, item: String): FindPosition.Relevance =
      FindPosition.Relevance(Score.contribution(score), at.plusSeconds(seconds), project, item)
    // U+FF5E is before U+1F600 by UTF-8 bytes and after it by UTF-16 code units.
    val ordered = Vector(position(1, 0, "p", "z"), position(2, 60, "p", "y"), position(2, 0, "a", "\uff5e"), position(2, 0, "a", "\ud83d\ude00"),
      position(2, 0, "b", "a"), position(2, 0, "\uff5e", "a"), position(2, 0, "\ud83d\ude00", "a"), position(3, 9000, "a", "a"))
    for ((earlier, i) <- ordered.zipWithIndex; (later, j) <- ordered.zipWithIndex)
      assertEquals(FindPosition.compareRelevance(earlier, later), Integer.signum(i.compare(j)), s"$i against $j")
    assertEquals(ordered.reverse.sortWith(FindPosition.compareRelevance(_, _) < 0), ordered)
  }
}
