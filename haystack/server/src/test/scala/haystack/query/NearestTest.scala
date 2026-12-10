package haystack.query

import munit.FunSuite
import java.time.Instant
import ponygirls.retrieval.*
import haystack.domain.{Fault, ItemKey}

/** Blackbox-Atomic: the reading of a nearest set (`Nearest.read`) over a scripted index: the pages it asks for, when it
  * stops, what it keeps, and what fails the answer. */
class NearestTest extends FunSuite {
  private val policy = "0" * 64
  private val now = Instant.parse("2026-10-07T18:00:00.123456789Z")
  private val vector = List(1.0, 0.0, 0.0)
  private def hit(id: String, revision: Long): RetrievalHit =
    RetrievalHit(id, s"$revision/$policy", "generation", Some("profile"), Some("space"), InputChunk("chunk-" + id, "text of " + id, ChunkProvenance("title", Some("/title"), Some(0), Some(8))), 0.5)
  /** An index whose semantic ranking is `ranked`, counted as `total`; it records the queries it is sent. */
  private final class Scripted(ranked: Vector[RetrievalHit], total: Long, pendings: Vector[Long]) extends RetrievalReads {
    var asked = Vector.empty[(RetrievalQuery, Option[List[Double]])]
    def rank(request: RankRequest, vector: Option[List[Double]]): Ranked = throw new AssertionError("unexpected rank")
    def members[A](request: MembersRequest, initial: A)(append: (A, MemberRef) => A): A = throw new AssertionError("unexpected membership")
    def search(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = {
      val pending = pendings(math.min(asked.length, pendings.length - 1))
      asked :+= query -> vector
      RetrievalPage(ranked.slice(query.offset, query.offset + query.limit).toList, total, CountScope.CandidateWindow, Some(1000), pending)
    }
    def accepted(claim: WorkClaim, firstOrdinal: Int, count: Int): Option[List[List[Double]]] = throw new UnsupportedOperationException
    def requireCurrent(claim: WorkClaim): Unit = throw new UnsupportedOperationException
    def visible(query: RetrievalQuery, id: String): Boolean = throw new UnsupportedOperationException
    def visible(query: RetrievalQuery, hit: RetrievalHit): Boolean = throw new UnsupportedOperationException
    def values(query: ValuesQuery): List[ValueCount] = throw new UnsupportedOperationException
    def facets(query: FacetsQuery): List[FacetValueCount] = throw new UnsupportedOperationException
    def outstanding(sources: Seq[SourceProjection]): Outstanding = throw new UnsupportedOperationException
  }
  private def index(ids: String*): Scripted = new Scripted(ids.toVector.map(hit(_, 1L)), ids.length.toLong, Vector(0L))
  private def text(query: String): SearchText = FindPlan.of(query, Parser.parseUnified(query)).texts.head
  private val every: Vector[PublishedRevision] => Vector[ContextVerdict] = _.map(_ => ContextVerdict.Passes)
  private def read(index: RetrievalReads, bounds: FindBounds, verdicts: Vector[PublishedRevision] => Vector[ContextVerdict] = every): NearestSet =
    Nearest.read(index, text("rollback"), vector, includeArchived = false, now, bounds, verdicts)
  private def keys(set: NearestSet): Vector[String] = set.members.map(_.key.qualified)
  private def offsets(index: Scripted): Vector[Int] = index.asked.map(_._1.offset)
  private def identity(run: => Any)(implicit location: munit.Location): Unit = {
    val fault = intercept[Fault](run)
    assertEquals((fault.code, fault.getMessage), ("unavailable", "invalid published projection identity"))
  }

  test("N1: pages are read until the set is full, and the set is the first of what passed, ranked from 1") {
    val seven = index("p:a", "p:b", "p:c", "p:d", "p:e", "p:f", "p:g")
    val set = read(seven, FindBounds(3, 2))
    assertEquals(set.members.map(member => (member.key, member.rank, member.revision, member.hit.id)),
      Vector((ItemKey("p", "a"), 1, 1L, "p:a"), (ItemKey("p", "b"), 2, 1L, "p:b"), (ItemKey("p", "c"), 3, 1L, "p:c")))
    assertEquals(offsets(seven), Vector(0, 2))
  }
  test("N1: records that fail the context take no place, and the reading goes on for the ones that pass") {
    val seven = index("p:a", "p:b", "p:c", "p:d", "p:e", "p:f", "p:g")
    var askedOf = Vector.empty[Vector[ItemKey]]
    val set = read(seven, FindBounds(3, 2), entries => { askedOf :+= entries.map(_.key); entries.map(entry => if (Set("b", "c", "d")(entry.key.item)) ContextVerdict.Fails else ContextVerdict.Passes) })
    assertEquals(keys(set), Vector("p:a", "p:e", "p:f"))
    assertEquals(set.members.map(_.rank), Vector(1, 2, 3))
    assertEquals(offsets(seven), Vector(0, 2, 4))
    assertEquals(askedOf, Vector(Vector(ItemKey("p", "a"), ItemKey("p", "b")), Vector(ItemKey("p", "c"), ItemKey("p", "d")), Vector(ItemKey("p", "e"), ItemKey("p", "f"))))
  }
  test("N1: a short page ends the reading, and a nearest set can be shorter than a page") {
    val three = new Scripted(Vector("p:a", "p:b", "p:c").map(hit(_, 1L)), 1000L, Vector(0L))
    assertEquals(keys(read(three, FindBounds(5, 2))), Vector("p:a", "p:b", "p:c"))
    assertEquals(offsets(three), Vector(0, 2))
    val one = new Scripted(Vector(hit("p:a", 1L)), 1000L, Vector(0L))
    assertEquals(keys(read(one, FindBounds(3, 2))), Vector("p:a"))
    assertEquals(offsets(one), Vector(0))
    val none = index()
    assertEquals(read(none, FindBounds(3, 2)), NearestSet(Vector.empty, 0L))
    assertEquals(offsets(none), Vector(0))
  }
  test("N1: the index's total ends the reading: no page is asked for beyond it") {
    val four = index("p:a", "p:b", "p:c", "p:d")
    assertEquals(keys(read(four, FindBounds(5, 2))), Vector("p:a", "p:b", "p:c", "p:d"))
    assertEquals(offsets(four), Vector(0, 2))
  }
  test("N1: a record the index repeats is taken once and asked about once") {
    val repeated = index("p:a", "p:b", "p:a", "p:c", "p:b", "p:d")
    var askedOf = Vector.empty[ItemKey]
    val set = read(repeated, FindBounds(4, 2), entries => { askedOf ++= entries.map(_.key); every(entries) })
    assertEquals(keys(set), Vector("p:a", "p:b", "p:c", "p:d"))
    assertEquals(set.members.map(_.rank), Vector(1, 2, 3, 4))
    assertEquals(askedOf.map(_.item), Vector("a", "b", "c", "d"))
    assertEquals(offsets(repeated), Vector(0, 2, 4))
  }
  test("N1: pending is the first page's") {
    val counted = new Scripted(Vector("p:a", "p:b", "p:c", "p:d").map(hit(_, 1L)), 4L, Vector(5L, 9L))
    assertEquals(read(counted, FindBounds(4, 2)).pending, 5L)
    assertEquals(offsets(counted), Vector(0, 2))
  }
  test("N1: the query sent: the one audience, the embedding text, the semantic mode, the context's filters, the archive flag, the page's bound, the instant as epoch seconds, the vector") {
    val scripted = index("p:a", "p:b", "p:c")
    val filtered = text("type:decision how do we \"roll back\" project:ponygirls tag:ops")
    Nearest.read(scripted, filtered, vector, includeArchived = true, now, FindBounds(2, 2), every)
    val expected = RetrievalQuery(Principals.one("authenticated"), "how do we roll back", RetrievalMode.Semantic,
      Vector(AttributeFilter.Equal(AttributeKey.parse("type"), AttributeValue("decision")), AttributeFilter.Equal(AttributeKey.parse("project"), AttributeValue("ponygirls"))),
      true, 0, 2, EpochSeconds(BigDecimal("1791396000.123456789")), None)
    assertEquals(scripted.asked, Vector(expected -> Some(vector)))
    assertEquals(Nearest.Audience, "authenticated")
    val unfiltered = index("p:a")
    Nearest.read(unfiltered, text("deploy OR archived:all"), vector, includeArchived = false, now, FindBounds(2, 2), every)
    assertEquals(unfiltered.asked.map(sent => (sent._1.filters, sent._1.includeArchived, sent._1.text)), Vector((Vector.empty, false, "deploy")))
  }
  test("N1: a member's revision is the one its publication was built from, and the store is asked about that revision") {
    val scripted = new Scripted(Vector(hit("p:a", 3L), hit("a%3Ab:%252F", 12L), hit("p:last", 2147483647L)), 3L, Vector(0L))
    var askedOf = Vector.empty[PublishedRevision]
    val set = read(scripted, FindBounds(3, 3), entries => { askedOf ++= entries; every(entries) })
    assertEquals(set.members.map(member => (member.key, member.revision)), Vector((ItemKey("p", "a"), 3L), (ItemKey("a:b", "%2F"), 12L), (ItemKey("p", "last"), 2147483647L)))
    assertEquals(askedOf, Vector(PublishedRevision(ItemKey("p", "a"), 3L), PublishedRevision(ItemKey("a:b", "%2F"), 12L), PublishedRevision(ItemKey("p", "last"), 2147483647L)))
  }
  /** A store that holds these current revisions and whose every record passes the context. */
  private def holding(current: (String, Long)*): Vector[PublishedRevision] => Vector[ContextVerdict] =
    _.map(entry => if (current.exists((item, revision) => item == entry.key.item && revision >= entry.revision)) ContextVerdict.Passes else ContextVerdict.Absent)
  test("N1: a hit whose key no current item has fails the answer") {
    val scripted = index("p:a", "p:gone", "p:c")
    identity(read(scripted, FindBounds(3, 3), holding("a" -> 1L, "c" -> 1L)))
    identity(read(index("p:a", "p:b", "p:gone"), FindBounds(1, 3), holding("a" -> 1L, "b" -> 1L)))
  }
  test("N1: a hit whose revision is above the item's current one fails the answer, one of an earlier revision does not") {
    val published = new Scripted(Vector(hit("p:a", 1L), hit("p:b", 2L)), 2L, Vector(0L))
    assertEquals(keys(read(published, FindBounds(3, 3), holding("a" -> 4L, "b" -> 2L))), Vector("p:a", "p:b"))
    identity(read(published, FindBounds(3, 3), holding("a" -> 4L, "b" -> 1L)))
  }
  test("N1: a version whose revision is 0 or above 2147483647 is a malformed identity, and the store is not asked about it") {
    for (version <- Vector("0/" + policy, "2147483648/" + policy, "9223372036854775807/" + policy, "9223372036854775808/" + policy)) {
      var askedOf = 0
      identity(read(new Scripted(Vector(hit("p:a", 1L).copy(version = version)), 1L, Vector(0L)), FindBounds(3, 3), entries => { askedOf += 1; every(entries) }))
      assertEquals(askedOf, 0, version)
    }
  }
  test("N1: the whole window is read for a record on its last page, and no page is asked for at its end") {
    val window = (0 until 1000).toVector.map(n => hit(f"p:r$n%04d", 1L))
    val scripted = new Scripted(window, 1000L, Vector(0L))
    val set = Nearest.read(scripted, text("rollback"), vector, includeArchived = false, now, FindBounds.Production,
      _.map(entry => if (entry.key.item == "r0950") ContextVerdict.Passes else ContextVerdict.Fails))
    assertEquals(set.members.map(member => (member.key.item, member.rank)), Vector(("r0950", 1)))
    assertEquals(offsets(scripted), (0 until 1000 by 100).toVector)
  }
  test("N1: a hit whose id is no qualified key or whose version names no revision fails the answer") {
    identity(read(index("p:a", "no-colon"), FindBounds(3, 3)))
    identity(read(index("p:a:b"), FindBounds(3, 3)))
    identity(read(new Scripted(Vector(hit("p:a", 1L).copy(version = "x/" + policy)), 1L, Vector(0L)), FindBounds(3, 3)))
    identity(read(new Scripted(Vector(hit("p:a", 1L).copy(version = "3")), 1L, Vector(0L)), FindBounds(3, 3)))
  }
  test("N1: a callback that answers another number of verdicts than keys is refused") {
    intercept[IllegalArgumentException](read(index("p:a", "p:b"), FindBounds(3, 3), _ => Vector(ContextVerdict.Passes)))
    intercept[IllegalArgumentException](read(index("p:a", "p:b"), FindBounds(3, 3), _ => Vector.empty))
    intercept[IllegalArgumentException](read(index("p:a"), FindBounds(3, 3), _ => Vector(ContextVerdict.Passes, ContextVerdict.Fails)))
  }
}
