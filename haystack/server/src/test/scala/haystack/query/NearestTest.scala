package haystack.query

import munit.FunSuite
import java.time.Instant
import ponygirls.retrieval.*
import haystack.domain.{Fault, ItemKey}
import haystack.retrieval.ProjectionPolicy
import scala.util.Try

/** Blackbox-Atomic: the reading of a nearest set (`Nearest.read`) over a scripted index: the pages it asks for, when it
  * stops, what it keeps, and what fails the answer. N1: every read a page. N2: later reads of several pages, held
  * against the reading that asks for one page at a time ([[PagedNearest]]). */
class NearestTest extends FunSuite {
  private val policy = "0" * 64
  private val now = Instant.parse("2026-10-07T18:00:00.123456789Z")
  private val vector = List(1.0, 0.0, 0.0)
  private def hit(id: String, revision: Long): RetrievalHit =
    RetrievalHit(id, s"$revision/$policy", "generation", Some("profile"), Some("space"), InputChunk("chunk-" + id, "text of " + id, ChunkProvenance("title", Some("/title"), Some(0), Some(8))), 0.5)
  /** An index whose semantic ranking is `ranked`, counted as `total`; it records the queries it is sent. */
  private final class Scripted(ranked: Vector[RetrievalHit], total: Long, pendings: Vector[Long]) extends RetrievalReads {
    var asked = Vector.empty[(RetrievalQuery, Option[List[Double]])]
    def search(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = {
      val pending = pendings(math.min(asked.length, pendings.length - 1))
      asked :+= query -> vector
      RetrievalPage(ranked.slice(query.offset, query.offset + query.limit).toList, total, CountScope.CandidateWindow, Some(1000), pending)
    }
    def accepted(claim: WorkClaim, firstOrdinal: Int, count: Int): Option[List[List[Double]]] = throw new UnsupportedOperationException
    def requireCurrent(claim: WorkClaim): Unit = throw new UnsupportedOperationException
    def visible(query: RetrievalQuery, id: String): Boolean = throw new UnsupportedOperationException
    def visible(query: RetrievalQuery, hit: RetrievalHit): Boolean = throw new UnsupportedOperationException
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
    val set = read(seven, FindBounds(3, 2, 2))
    assertEquals(set.members.map(member => (member.key, member.rank, member.revision, member.hit.id)),
      Vector((ItemKey("p", "a"), 1, 1L, "p:a"), (ItemKey("p", "b"), 2, 1L, "p:b"), (ItemKey("p", "c"), 3, 1L, "p:c")))
    assertEquals(offsets(seven), Vector(0, 2))
  }
  test("N1: records that fail the context take no place, and the reading goes on for the ones that pass") {
    val seven = index("p:a", "p:b", "p:c", "p:d", "p:e", "p:f", "p:g")
    var askedOf = Vector.empty[Vector[ItemKey]]
    val set = read(seven, FindBounds(3, 2, 2), entries => { askedOf :+= entries.map(_.key); entries.map(entry => if (Set("b", "c", "d")(entry.key.item)) ContextVerdict.Fails else ContextVerdict.Passes) })
    assertEquals(keys(set), Vector("p:a", "p:e", "p:f"))
    assertEquals(set.members.map(_.rank), Vector(1, 2, 3))
    assertEquals(offsets(seven), Vector(0, 2, 4))
    assertEquals(askedOf, Vector(Vector(ItemKey("p", "a"), ItemKey("p", "b")), Vector(ItemKey("p", "c"), ItemKey("p", "d")), Vector(ItemKey("p", "e"), ItemKey("p", "f"))))
  }
  test("N1: a short page ends the reading, and a nearest set can be shorter than a page") {
    val three = new Scripted(Vector("p:a", "p:b", "p:c").map(hit(_, 1L)), 1000L, Vector(0L))
    assertEquals(keys(read(three, FindBounds(5, 2, 2))), Vector("p:a", "p:b", "p:c"))
    assertEquals(offsets(three), Vector(0, 2))
    val one = new Scripted(Vector(hit("p:a", 1L)), 1000L, Vector(0L))
    assertEquals(keys(read(one, FindBounds(3, 2, 2))), Vector("p:a"))
    assertEquals(offsets(one), Vector(0))
    val none = index()
    assertEquals(read(none, FindBounds(3, 2, 2)), NearestSet(Vector.empty, 0L))
    assertEquals(offsets(none), Vector(0))
  }
  test("N1: the index's total ends the reading: no page is asked for beyond it") {
    val four = index("p:a", "p:b", "p:c", "p:d")
    assertEquals(keys(read(four, FindBounds(5, 2, 2))), Vector("p:a", "p:b", "p:c", "p:d"))
    assertEquals(offsets(four), Vector(0, 2))
  }
  test("N1: a record the index repeats is taken once and asked about once") {
    val repeated = index("p:a", "p:b", "p:a", "p:c", "p:b", "p:d")
    var askedOf = Vector.empty[ItemKey]
    val set = read(repeated, FindBounds(4, 2, 2), entries => { askedOf ++= entries.map(_.key); every(entries) })
    assertEquals(keys(set), Vector("p:a", "p:b", "p:c", "p:d"))
    assertEquals(set.members.map(_.rank), Vector(1, 2, 3, 4))
    assertEquals(askedOf.map(_.item), Vector("a", "b", "c", "d"))
    assertEquals(offsets(repeated), Vector(0, 2, 4))
  }
  test("N1: pending is the first page's") {
    val counted = new Scripted(Vector("p:a", "p:b", "p:c", "p:d").map(hit(_, 1L)), 4L, Vector(5L, 9L))
    assertEquals(read(counted, FindBounds(4, 2, 2)).pending, 5L)
    assertEquals(offsets(counted), Vector(0, 2))
  }
  test("N1: the query sent: the one audience, the embedding text, the semantic mode, the context's filters, the archive flag, the page's bound, the instant as epoch seconds, the vector") {
    val scripted = index("p:a", "p:b", "p:c")
    val filtered = text("type:decision how do we \"roll back\" project:ponygirls tag:ops")
    Nearest.read(scripted, filtered, vector, includeArchived = true, now, FindBounds(2, 2, 2), every)
    val expected = RetrievalQuery(Principals.one("authenticated"), "how do we roll back", RetrievalMode.Semantic,
      Vector(AttributeFilter.Equal(AttributeKey.parse("type"), AttributeValue("decision")), AttributeFilter.Equal(AttributeKey.parse("project"), AttributeValue("ponygirls"))),
      true, 0, 2, EpochSeconds(BigDecimal("1791396000.123456789")), None)
    assertEquals(scripted.asked, Vector(expected -> Some(vector)))
    assertEquals(Nearest.Audience, "authenticated")
    val unfiltered = index("p:a")
    Nearest.read(unfiltered, text("deploy OR archived:all"), vector, includeArchived = false, now, FindBounds(2, 2, 2), every)
    assertEquals(unfiltered.asked.map(sent => (sent._1.filters, sent._1.includeArchived, sent._1.text)), Vector((Vector.empty, false, "deploy")))
  }
  test("N1: a member's revision is the one its publication was built from, and the store is asked about that revision") {
    val scripted = new Scripted(Vector(hit("p:a", 3L), hit("a%3Ab:%252F", 12L), hit("p:last", 2147483647L)), 3L, Vector(0L))
    var askedOf = Vector.empty[PublishedRevision]
    val set = read(scripted, FindBounds(3, 3, 3), entries => { askedOf ++= entries; every(entries) })
    assertEquals(set.members.map(member => (member.key, member.revision)), Vector((ItemKey("p", "a"), 3L), (ItemKey("a:b", "%2F"), 12L), (ItemKey("p", "last"), 2147483647L)))
    assertEquals(askedOf, Vector(PublishedRevision(ItemKey("p", "a"), 3L), PublishedRevision(ItemKey("a:b", "%2F"), 12L), PublishedRevision(ItemKey("p", "last"), 2147483647L)))
  }
  /** A store that holds these current revisions and whose every record passes the context. */
  private def holding(current: (String, Long)*): Vector[PublishedRevision] => Vector[ContextVerdict] =
    _.map(entry => if (current.exists((item, revision) => item == entry.key.item && revision >= entry.revision)) ContextVerdict.Passes else ContextVerdict.Absent)
  test("N1: a hit whose key no current item has fails the answer") {
    val scripted = index("p:a", "p:gone", "p:c")
    identity(read(scripted, FindBounds(3, 3, 3), holding("a" -> 1L, "c" -> 1L)))
    identity(read(index("p:a", "p:b", "p:gone"), FindBounds(1, 3, 3), holding("a" -> 1L, "b" -> 1L)))
  }
  test("N1: a hit whose revision is above the item's current one fails the answer, one of an earlier revision does not") {
    val published = new Scripted(Vector(hit("p:a", 1L), hit("p:b", 2L)), 2L, Vector(0L))
    assertEquals(keys(read(published, FindBounds(3, 3, 3), holding("a" -> 4L, "b" -> 2L))), Vector("p:a", "p:b"))
    identity(read(published, FindBounds(3, 3, 3), holding("a" -> 4L, "b" -> 1L)))
  }
  test("N1: a version whose revision is 0 or above 2147483647 is a malformed identity, and the store is not asked about it") {
    for (version <- Vector("0/" + policy, "2147483648/" + policy, "9223372036854775807/" + policy, "9223372036854775808/" + policy)) {
      var askedOf = 0
      identity(read(new Scripted(Vector(hit("p:a", 1L).copy(version = version)), 1L, Vector(0L)), FindBounds(3, 3, 3), entries => { askedOf += 1; every(entries) }))
      assertEquals(askedOf, 0, version)
    }
  }
  test("N1: the whole window is read for a record on its last page, and no page is asked for at its end") {
    val window = (0 until 1000).toVector.map(n => hit(f"p:r$n%04d", 1L))
    val scripted = new Scripted(window, 1000L, Vector(0L))
    val set = Nearest.read(scripted, text("rollback"), vector, includeArchived = false, now, FindBounds.Paged,
      _.map(entry => if (entry.key.item == "r0950") ContextVerdict.Passes else ContextVerdict.Fails))
    assertEquals(set.members.map(member => (member.key.item, member.rank)), Vector(("r0950", 1)))
    assertEquals(offsets(scripted), (0 until 1000 by 100).toVector)
  }
  test("N1: a hit whose id is no qualified key or whose version names no revision fails the answer") {
    identity(read(index("p:a", "no-colon"), FindBounds(3, 3, 3)))
    identity(read(index("p:a:b"), FindBounds(3, 3, 3)))
    identity(read(new Scripted(Vector(hit("p:a", 1L).copy(version = "x/" + policy)), 1L, Vector(0L)), FindBounds(3, 3, 3)))
    identity(read(new Scripted(Vector(hit("p:a", 1L).copy(version = "3")), 1L, Vector(0L)), FindBounds(3, 3, 3)))
  }
  test("N1: a callback that answers another number of verdicts than keys is refused") {
    intercept[IllegalArgumentException](read(index("p:a", "p:b"), FindBounds(3, 3, 3), _ => Vector(ContextVerdict.Passes)))
    intercept[IllegalArgumentException](read(index("p:a", "p:b"), FindBounds(3, 3, 3), _ => Vector.empty))
    intercept[IllegalArgumentException](read(index("p:a"), FindBounds(3, 3, 3), _ => Vector(ContextVerdict.Passes, ContextVerdict.Fails)))
  }

  /** What a reading made of a scripted index: its set or its failure, the records it asked the store about, a call at
    * a time (a call about no record left out), and the offset and limit of each read of the index. */
  private final case class Reading(result: Either[(Class[?], String), NearestSet], askedOf: Vector[Vector[PublishedRevision]], reads: Vector[(Int, Int)])
  private def reading(ranked: Vector[RetrievalHit], total: Long, verdict: PublishedRevision => ContextVerdict)(
    read: (RetrievalReads, Vector[PublishedRevision] => Vector[ContextVerdict]) => NearestSet): Reading = {
    val scripted = new Scripted(ranked, total, Vector(7L, 9L))
    var askedOf = Vector.empty[Vector[PublishedRevision]]
    val result = Try(read(scripted, entries => { askedOf :+= entries; entries.map(verdict) })).toEither.left.map(failure => (failure.getClass, failure.getMessage))
    Reading(result, askedOf.filter(_.nonEmpty), scripted.asked.map((query, _) => (query.offset, query.limit)))
  }
  private def paged(ranked: Vector[RetrievalHit], total: Long, verdict: PublishedRevision => ContextVerdict, perText: Int, page: Int): Reading =
    reading(ranked, total, verdict)((index, verdicts) => PagedNearest.read(index, text("rollback"), vector, includeArchived = false, now, perText, page, verdicts))
  private def bounded(ranked: Vector[RetrievalHit], total: Long, verdict: PublishedRevision => ContextVerdict, bounds: FindBounds): Reading =
    reading(ranked, total, verdict)((index, verdicts) => Nearest.read(index, text("rollback"), vector, includeArchived = false, now, bounds, verdicts))
  private def policyOf(maxChunkBytes: Int): ProjectionPolicy = ProjectionPolicy("nearest-test", true, Vector.empty, maxChunkBytes)

  test("N2: over generated rankings, a reading whose later reads ask for any number of pages gives what the reading of one page at a time gives: the set, pending, the failure and the records asked about; it reads the index no more often, and as often where a later read is a page") {
    val random = new scala.util.Random(20261205L)
    val Rounds = 6000
    var (failures, full, short, fewerReads, repeats) = (0, 0, 0, 0, 0)
    val passingOf = Vector(0.05, 0.5, 1.0)
    val passed = Array(0, 0, 0)
    for (round <- 0 until Rounds) {
      val page = 1 + random.nextInt(4)
      val perText = 1 + random.nextInt(12)
      val later = page * (1 + random.nextInt(12))
      val length = random.nextInt(45)
      val share = random.nextInt(passingOf.length)
      val ids = Vector.tabulate(length)(n => if (n > 0 && random.nextInt(12) == 0) s"p:r${random.nextInt(n)}" else s"p:r$n")
      // At most one hit that is no published identity, and at most one record the store does not hold.
      val malformed = Option.when(length > 0 && random.nextInt(3) == 0)(random.nextInt(length))
      val gone = Option.when(length > 0 && random.nextInt(3) == 0)(s"r${random.nextInt(length)}")
      val ranked = ids.zipWithIndex.map { (id, place) =>
        if (!malformed.contains(place)) hit(id, 1L) else if (random.nextBoolean()) hit("no-colon", 1L) else hit(id, 1L).copy(version = "0/" + policy)
      }
      // The index's count: the ranking's length, or one that says more or less than the ranking gives.
      val total = random.nextInt(4) match {
        case 0 => length.toLong + random.nextInt(5)
        case 1 => math.max(0, length - random.nextInt(5)).toLong
        case _ => length.toLong
      }
      val passes = ids.distinct.filter(_ => random.nextDouble() < passingOf(share)).map(_.drop(2)).toSet
      val verdict = (entry: PublishedRevision) => if (gone.contains(entry.key.item)) ContextVerdict.Absent else if (passes(entry.key.item)) ContextVerdict.Passes else ContextVerdict.Fails
      val today = paged(ranked, total, verdict, perText, page)
      val read = bounded(ranked, total, verdict, FindBounds(perText, page, later))
      val clue = s"round $round: pages of $page, $perText a text, later reads of $later, $length hits counted as $total"
      assertEquals((read.result, read.askedOf), (today.result, today.askedOf), clue)
      assertEquals(read.reads.map(_._2), page +: Vector.fill(read.reads.length - 1)(later), clue)
      assert(read.reads.length <= today.reads.length, clue)
      if (later == page) assertEquals(read.reads, today.reads, clue)
      today.result match {
        case Left(_) => failures += 1
        case Right(set) =>
          passed(share) += 1
          if (set.members.length == perText) full += 1 else short += 1
          assertEquals(set.pending, 7L, clue)
      }
      if (read.reads.length < today.reads.length) fewerReads += 1
      if (ids.distinct.length < ids.length) repeats += 1
    }
    // What the generator reached: every kind of round often.
    assert(Vector(failures, full, short, fewerReads, repeats, passed(0), passed(1), passed(2)).forall(_ >= Rounds / 20),
      s"failures $failures, full sets $full, short sets $short, rounds with fewer reads $fewerReads, with a repeated record $repeats, answered by the share that passes ${passed.toVector}")
  }
  test("N2: under the bounds of chunks of 8 192 bytes the whole window is two reads, a page and the rest, and the store is asked about a page at a time") {
    val window = (0 until 1000).toVector.map(n => hit(f"p:r$n%04d", 1L))
    val verdict = (entry: PublishedRevision) => if (entry.key.item == "r0950") ContextVerdict.Passes else ContextVerdict.Fails
    val bounds = FindBounds.weighed(policyOf(8192))
    assertEquals(bounds, FindBounds(100, 100, 1000))
    val read = bounded(window, 1000L, verdict, bounds)
    assertEquals(read.result.map(_.members.map(member => (member.key.item, member.rank))), Right(Vector(("r0950", 1))))
    assertEquals(read.reads, Vector((0, 100), (100, 1000)))
    assertEquals(read.askedOf.map(_.map(_.key.item)), window.map(_.id.drop(2)).grouped(100).toVector)
    assertEquals(read, paged(window, 1000L, verdict, 100, 100).copy(reads = read.reads))
  }
  test("N2: under the bounds of the largest chunks a later read is a page, and the reads are those of the reading of one page at a time") {
    val window = (0 until 1000).toVector.map(n => hit(f"p:r$n%04d", 1L))
    val verdict = (entry: PublishedRevision) => if (entry.key.item == "r0950") ContextVerdict.Passes else ContextVerdict.Fails
    val bounds = FindBounds.weighed(policyOf(ProjectionPolicy.MaxChunkBytes))
    assertEquals(bounds, FindBounds.Paged)
    assertEquals(bounded(window, 1000L, verdict, bounds), paged(window, 1000L, verdict, 100, 100))
    assertEquals(bounded(window, 1000L, verdict, bounds).reads, (0 until 1000 by 100).toVector.map(_ -> 100))
  }
  test("N2: a hit of a read beyond the page that fills the set fails nothing and is not asked about; one on a page that is taken fails the answer") {
    val ranked = Vector(hit("p:a", 1L), hit("p:b", 1L), hit("p:c", 1L), hit("p:d", 1L), hit("no-colon", 1L), hit("p:gone", 1L), hit("p:g", 1L).copy(version = "0/" + policy), hit("p:h", 1L))
    val verdict = (entry: PublishedRevision) => if (entry.key.item == "gone") ContextVerdict.Absent else ContextVerdict.Passes
    val filled = bounded(ranked, 8L, verdict, FindBounds(3, 2, 6))
    assertEquals(filled.result.map(keys), Right(Vector("p:a", "p:b", "p:c")))
    assertEquals(filled.askedOf.map(_.map(_.key.item)), Vector(Vector("a", "b"), Vector("c", "d")))
    assertEquals(filled.reads, Vector((0, 2), (2, 6)))
    assertEquals(filled, paged(ranked, 8L, verdict, 3, 2).copy(reads = filled.reads))
    val reached = bounded(ranked, 8L, verdict, FindBounds(5, 2, 6))
    assertEquals(reached.result, Left((classOf[Fault], "invalid published projection identity")))
    assertEquals(reached.askedOf.map(_.map(_.key.item)), Vector(Vector("a", "b"), Vector("c", "d")))
    assertEquals(reached, paged(ranked, 8L, verdict, 5, 2).copy(reads = reached.reads))
  }
}
