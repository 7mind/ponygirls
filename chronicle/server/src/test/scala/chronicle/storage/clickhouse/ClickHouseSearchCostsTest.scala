package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.time.{Clock, ZoneOffset}
import java.util.UUID
import ponygirls.clickhouse.{Wire, WireAnswer, WireRequest}
import scala.jdk.CollectionConverters.*

/** A wire that records what each statement cost the server: its name ([[ClickHouseFixture.named]]), the rows the
  * server says it read for it (the answer's summary) and the bytes of its answer. */
private[clickhouse] final class CostedWire(inner: Wire) extends Wire {
  val sent = new java.util.concurrent.CopyOnWriteArrayList[(String, Long, Long)]
  /** How long the server took to answer each statement, in the order of `sent`: milliseconds. */
  val took = new java.util.concurrent.CopyOnWriteArrayList[Long]
  def send(request: WireRequest): WireAnswer = {
    val started = System.nanoTime()
    val answer = inner.send(request)
    took.add((System.nanoTime() - started) / 1000000L)
    val rows = answer.summary.flatMap(text => io.circe.parser.parse(text).toOption).flatMap(_.hcursor.get[String]("read_rows").toOption).flatMap(_.toLongOption).getOrElse(0L)
    sent.add((ClickHouseFixture.named(request), rows, answer.body.length.toLong))
    answer
  }
}

/** What the reads of the search index cost on this store (slice A4b-1): the statements of each read, pinned, and each
  * read at two sizes of an owner, printed for the README's table (`chronicle-clickhouse search cost:`). The times are
  * of this host under its load, which each line states; none is a benchmark, and no case asserts one. */
final class ClickHouseSearchCostsTest extends munit.FunSuite {
  override val munitTimeout = ClickHouseAdapter.LegBound
  private val none = SearchFilter(None, None, None, None, Nil)
  private def load: String = f"${java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage}%.2f"
  private val floor = ClickHouseFixture.Floor
  private def scope(ids: UUID*): SessionScope = SessionScope(ids.toList, Nil)

  test("what a read of the search index costs: a lexical search is nine statements, four of them the engine's own, and a scope adds two; a semantic and a hybrid search cost the same nine; facets and a tag page are five; the archive's tag hints add one statement of the storage's to the hints' read") { ClickHouseFixture { fixture =>
    val config = Fixtures.config()
    val wire = new java.util.concurrent.atomic.AtomicReference[CostedWire]()
    val storage = fixture.storage(fixture.over { inner => wire.set(new CostedWire(inner)); wire.get }, config, fixture.limits)
    val s = new ClickHouseStore(config, storage, () => storage)
    storage.start(s.declaration(config), _ => ())
    val east = List(1.0, 0.0, 0.0)
    val sessions = List("copper bridge", "copper tunnel").map { text =>
      val receipt = s.archive.ingest("a", Fixtures.snapshot())
      s.storePublication(s.archive.claim(Set(config.profile), ClaimScope.Owner("a"), 300).get, List(IndexedChunk(Chunk(UUID.randomUUID(), receipt.sessionId, text, "summary", List("made"), Nil, 0.0), east)))
      receipt.sessionId
    }
    def cost(what: String, expected: List[String])(read: => Any): Unit = {
      wire.get.sent.clear()
      read
      assertEquals(wire.get.sent.asScala.toList.map(_._1), expected, what)
    }
    // The engine's own: the opening read of each of the read's two units, and the floor after each statement of the storage's.
    def search(statement: String, scoped: Boolean): List[String] = List("opening read", "several reads") ++ (if (scoped) List("statement: sessions of a scope", floor) else Nil) ++
      List(s"statement: $statement", floor, "several reads", "several reads", "statement: chunks of hits", floor, "opening read")
    cost("a lexical search", search("lexical search", scoped = false))(assertEquals(storage.search("a", SearchQuery("copper", SearchMode.Lexical, none, 10, 0), None).total, 2))
    cost("a lexical search under a scope", search("lexical search", scoped = true))(assertEquals(storage.search("a", SearchQuery("copper", SearchMode.Lexical, none, 10, 0), scope(sessions.head), None, ReadBudget.unrestricted).total, 1))
    cost("a lexical search without a hit", List("opening read", "several reads", "statement: lexical search", floor, "opening read"))(assertEquals(storage.search("a", SearchQuery("absent", SearchMode.Lexical, none, 10, 0), None).total, 0))
    cost("a semantic search", search("semantic search", scoped = false))(assertEquals(storage.search("a", SearchQuery("", SearchMode.Semantic, none, 10, 0), Some(east)).total, 2))
    cost("a semantic search under a scope", search("semantic search", scoped = true))(assertEquals(storage.search("a", SearchQuery("", SearchMode.Semantic, none, 10, 0), scope(sessions.head), Some(east), ReadBudget.unrestricted).total, 1))
    cost("a hybrid search", search("hybrid search", scoped = false))(assertEquals(storage.search("a", SearchQuery("copper bridge", SearchMode.Hybrid, none, 10, 0), Some(east)).total, 2))
    cost("a hybrid search of the empty text", search("hybrid search without words", scoped = false))(assertEquals(storage.search("a", SearchQuery("", SearchMode.Hybrid, none, 10, 0), Some(east)).total, 2))
    cost("facets", List("opening read", "several reads", "statement: facets", floor, "opening read"))(assertEquals(storage.facets("a", none).tags.map(_.value), List("made", "synthetic")))
    cost("facets under a scope", List("opening read", "several reads", "statement: sessions of a scope", floor, "statement: facets", floor, "opening read"))(
      assertEquals(storage.facets("a", none, scope(sessions.head), ReadBudget.unrestricted).tags.map(_.count), List(1, 1)))
    cost("a tag page", List("opening read", "several reads", "statement: tag page", floor, "opening read"))(assertEquals(storage.tags("a", TagSearchQuery("ma", none, None, 10, SessionScope.none)), List(Facet("made", 2))))
    // A read whose filter is malformed asks the corpus first where a refusal of the corpus as a whole comes before the filter's.
    cost("facets with a malformed filter", List("opening read", "several reads", "statement: facts of the corpus", floor))(
      assertEquals(intercept[DomainError](storage.facets("a", none.copy(after = Some("0000-01-01T00:00:00Z")))).code, "invalid"))
    val hints = new ClickHouseExpressionHints(storage, new ClickHouseActivity(storage, s.catalog, ActivityClaimOrderView.of(config), Clock.systemUTC()), Clock.fixed(java.time.Instant.parse("2026-12-04T00:00:00Z"), ZoneOffset.UTC))
    wire.get.sent.clear()
    assertEquals(hints.read("a", ExpressionHintTarget.Archive(), Some(HintField.Tag), "", 20).values, List("made", "synthetic"))
    val sent = wire.get.sent.asScala.toList.map(_._1)
    assertEquals((sent.size, sent.take(4), sent.count(_ == floor), sent.last),
      (7, List("opening read", "several reads", ActivityReadWire.Published, floor), 2, "opening read"),
      "generated and head tags each use one bounded projection in the same unit, followed by the indexing fence")
  }}

  /** Published sources of `owner`, planted as a switch leaves them, `pieces` pieces each with a vector of
    * `dimensions` numbers: twelve words of a vocabulary of 300 a piece, two tags of 50, a project of 10. */
  private def planted(storage: ClickHouseStorage, owner: String, profile: String, sources: Int, pieces: Int, dimensions: Int, random: scala.util.Random): Vector[UUID] = {
    def word(): String = f"w${random.nextInt(300)}%03d"
    val ids = Vector.fill(sources)(UUID.randomUUID())
    ids.zipWithIndex.grouped(40).foreach { group =>
      val staged = group.map { (id, index) =>
        val rows = Vector.tabulate(pieces)(ordinal => ProblemRows.Piece(0, ordinal, Chunk(UUID.randomUUID(), id, List.fill(12)(word()).mkString(" "), "summary of " + word(), List(s"tag-${random.nextInt(50)}", s"tag-${random.nextInt(50)}").distinct, Nil, 0.0),
          ProblemRows.Embedded.Accepted(Vector.fill(dimensions)(random.nextGaussian())), ProblemPassages.SourceSpan("", 0, 0, 0)))
        val stages = storage.staging { staging =>
          val held = staging.open(ChronicleTables.Pieces, owner, id.toString); held.insert(rows.map(Generations.pieceRow))
          val vectors = staging.open(ChronicleTables.vectors(dimensions), owner, id.toString); vectors.insert(rows.map(Generations.vectorRow))
          (held, vectors)
        }
        (id, index, rows, stages)
      }
      storage.writing { view => staged.foreach { case (id, index, rows, (held, vectors)) =>
        val (generation, epoch) = (UUID.randomUUID(), UUID.randomUUID())
        val base = Fixtures.snapshot()
        val request = base.copy(metadata = base.metadata.copy(project = Some(s"project-${index % 10}"), gitBranch = Some(s"branch-${index % 3}"), startedAt = Some("2026-02-03T00:00:00Z"), tags = List(s"meta-${index % 20}")),
          completion = Completion.Quiescent, redacted = false, messages = Nil, files = Nil)
        view.put(RevRow.row(StoredRevision(id, 1, UUID.randomUUID(), epoch, 0, 0, 0, 0L, 0L, Nil, "0" * 64, None, None, RevRow.described(request), chronicle.Wire.parse(EpochWriter.envelope(request)))))
        view.put(SrcRow.row(StoredSource(id, owner, s"planted-$id", 1, epoch, Some(PublishedGeneration(generation, 1, generation, 0)), tombstone = false)))
        view.put(SrcByRow.row(HeadDescription(owner, id, 1, 0, None, "")))
        val (stage, second) = (view.record(held), view.record(vectors))
        view.put(BatchRow.row(StoredBatch(generation, GenerationRows.Kind.Piece, generation, 0, stage, second, (0, 0L), (0, pieces.toLong), 0, held.rows)))
        view.put(LSegRow.row(Segment(generation, GenerationRows.Kind.Piece, 0, (0, 0L), Points.Open, generation, Segment.Open)))
        view.put(GenRow.row(StoredGeneration(id, generation, 1, profile, PassageFormat.ContextAwareProblems.toString, generation, Some(0), UUID.randomUUID(), UUID.randomUUID(), None, 0, pieces, None, retired = false, published = true, pieceForm = ponygirls.retrieval.ManifestVectorForm.Float32)))
        view.put(PubRow.row(PublishedScope(owner, id, generation, 1, generation, 0, profile, current = true, retired = false, RevRow.described(request), SearchPolicy.microsecond("2026-02-03T00:00:00Z"),
          request.metadata.project, request.metadata.gitBranch, Vector(PieceRun(stage, second, 0L, pieces.toLong)))))
        view.put(PubTagRow.row(PubTagRow.of(owner, id, rows.flatMap(_.chunk.tags), request.metadata.tags)))
      }}
    }
    ids
  }

  test("the reads of the search index at two sizes of an owner, 2 000 and 8 000 pieces of 1 024 dimensions in 100 and 400 published sessions: each read's statements, the rows the server read for them, the bytes it answered, and its time, printed; every read is answered at both sizes") { ClickHouseFixture { fixture =>
    val config = { val base = Fixtures.config(); base.copy(embedding = base.embedding.copy(dimensions = 1024)) }
    val wire = new java.util.concurrent.atomic.AtomicReference[CostedWire]()
    val storage = fixture.storage(fixture.over { inner => wire.set(new CostedWire(inner)); wire.get }, config, fixture.limits)
    val declaration = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
    storage.start(declaration, _ => ())
    val random = new scala.util.Random(20261204L)
    def vector(): Option[List[Double]] = Some(List.fill(1024)(random.nextGaussian()))
    def words(): String = f"w${random.nextInt(300)}%03d w${random.nextInt(300)}%03d"
    def measured(size: String, what: String)(read: () => Int): Unit = {
      val samples = (1 to 5).map { _ =>
        wire.get.sent.clear(); wire.get.took.clear()
        val started = System.nanoTime()
        val found = read()
        ((System.nanoTime() - started) / 1000000L, wire.get.sent.asScala.toList.zip(wire.get.took.asScala.toList).map((of, took) => (of._1, of._2, of._3, took)), found)
      }
      val sent = samples.last._2
      // Each statement of the storage's own with the rows the server read for it and its median time over the five runs.
      val own = sent.zipWithIndex.filter(_._1._1.startsWith("statement:")).map((of, index) => (of._1, of._2, samples.map(_._2.lift(index).fold(0L)(_._4)).sorted.apply(2)))
      println(s"chronicle-clickhouse search cost: $what at $size: ${sent.size} statements (${own.size} of the storage's own: ${own.map(of => s"${of._1.stripPrefix("statement: ")} read ${of._2} rows in ${of._3} ms").mkString(", ")}); " +
        s"${sent.map(_._2).sum} rows read and ${sent.map(_._3).sum} bytes answered in all; ${samples.map(_._1).sorted.apply(2)} ms at the median of five (${samples.map(_._1).mkString(", ")}), found ${samples.map(_._3).mkString(", ")}; load $load")
    }
    var owned = Vector.empty[UUID]
    for ((size, sources) <- List("2 000 pieces in 100 sessions" -> 100, "8 000 pieces in 400 sessions" -> 300)) {
      val started = System.nanoTime()
      owned ++= planted(storage, "a", declaration.profiles.preferred.profile, sources, 20, 1024, random)
      println(s"chronicle-clickhouse search cost: planting $sources sessions of 20 pieces: ${(System.nanoTime() - started) / 1000000L} ms; load $load")
      def ten: SessionScope = SessionScope(random.shuffle(owned).take(10).toList, Nil)
      def lexical(text: String, within: SessionScope): Int = storage.search("a", SearchQuery(text, SearchMode.Lexical, none, 20, 0), within, None, ReadBudget.unrestricted).total
      def ranked(mode: SearchMode, text: String, within: SessionScope): Int = storage.search("a", SearchQuery(text, mode, none, 20, 0), within, vector(), ReadBudget.unrestricted).total
      measured(size, "a lexical search, two words")(() => lexical(words(), SessionScope.none))
      measured(size, "a lexical search, the empty text")(() => lexical("", SessionScope.none))
      measured(size, "a lexical search, two words, a scope of 10 sessions")(() => lexical(words(), ten))
      measured(size, "a semantic search")(() => ranked(SearchMode.Semantic, "", SessionScope.none))
      measured(size, "a semantic search, a scope of 10 sessions")(() => ranked(SearchMode.Semantic, "", ten))
      measured(size, "a hybrid search, two words")(() => ranked(SearchMode.Hybrid, words(), SessionScope.none))
      measured(size, "a lexical search, one word, a tag and a project")(() => storage.search("a", SearchQuery(words().take(4), SearchMode.Lexical, none.copy(project = Some(s"project-${random.nextInt(10)}"), tags = List(s"tag-${random.nextInt(50)}")), 20, 0), None).total)
      measured(size, "facets")(() => storage.facets("a", none.copy(project = Some(s"project-${random.nextInt(10)}"))).tags.size)
      measured(size, "a tag page")(() => storage.tags("a", TagSearchQuery(s"tag-${random.nextInt(5)}", none, None, 100, SessionScope.none)).size)
      // Every read is answered: the corpus is whole at this size.
      assertEquals(lexical("", SessionScope.none), owned.size)
      assertEquals(ranked(SearchMode.Semantic, "", ten), 10)
      assertEquals(storage.facets("a", none).projects.map(_.count).sum, owned.size)
    }
  }}
}
