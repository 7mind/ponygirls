package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.util.UUID

/** A corpus of an owner as the measurements of the storage's design had it: 16 pieces a source, a piece of 80 words
  * drawn from 100 000 by Zipf's law (the word of rank r in a share 1/r of the tokens), a tag of 5 000 drawn the same
  * way, and a vector of `dimensions` numbers; projects, branches and starts that a filter tells apart. The documents
  * are planted as a publication's units write them ([[MongoSearchCorpus]]), in units within the storage's bounds of a
  * unit. What MongoSearchCostsTest holds the plans of the reads over, and what [[MongoSearchMeasurement]] measures
  * over. */
private[mongodb] final class SearchPlanting(storage: MongoStorage, val owner: String, val dimensions: Int, random: scala.util.Random) {
  private val Vocabulary = 100000
  private def cumulative(size: Int): Array[Double] = { var total = 0.0; Array.tabulate(size) { rank => total += 1.0 / (rank + 1); total } }
  private val (words, tags) = (cumulative(Vocabulary), cumulative(5000))
  private def drawn(weights: Array[Double]): Int = { val at = java.util.Arrays.binarySearch(weights, random.nextDouble() * weights.last); if (at >= 0) at else -at - 1 }
  /** The word of a rank, from 0: the most frequent first. */
  def word(rank: Int): String = "t" + Integer.toString(rank, 36)
  private val profile = storage.knownProfiles.head
  /** The sources planted so far, in the order of their planting. */
  var sources: Vector[UUID] = Vector.empty
  /** Plants `count` published sources more, in units that the storage's bounds of a unit admit. */
  def plant(count: Int): Unit = {
    var (documents, entries) = (0L, 0L)
    var pending = Vector.empty[SearchPlanting.Source]
    def flush(): Unit = if (pending.nonEmpty) {
      storage.limits.unit.admit(documents, entries)
      val batch = pending
      storage.writing { unit =>
        PieceWrite.insert(unit, batch.flatMap(_.pieces))
        batch.foreach { of =>
          MongoSearchCorpus.source(unit, owner, of.id, of.request)
          MongoSearchCorpus.switched(unit, owner, of.id, of.generation, 1, profile, of.request, None, of.pieces.size, of.pieces.flatMap(_.tags))
        }
      }
      pending = Vector.empty; documents = 0L; entries = 0L
    }
    (0 until count).foreach { _ =>
      val index = sources.size
      val (id, generation) = (UUID.randomUUID(), UUID.randomUUID())
      val base = Fixtures.snapshot()
      val request = base.copy(metadata = base.metadata.copy(project = Some(s"project-${index % 10}"), gitBranch = Some(s"branch-${index % 3}"), startedAt = Some(f"2026-02-${1 + index % 28}%02dT00:00:00Z"),
        tags = List(s"meta-${index % 20}", s"meta-${index % 7}", "shared").distinct))
      val written = Vector.fill(SearchPlanting.Pieces) {
        val tokens = Vector.fill(80)(word(drawn(words)))
        IndexedChunk(Chunk(UUID.randomUUID(), id, tokens.mkString(" "), tokens.take(12).mkString(" "), List(f"tag-${drawn(tags)}%04d"), Nil, 0.0), List.fill(dimensions)(random.nextGaussian()))
      }
      val pieces = written.zipWithIndex.map((indexed, ordinal) => MongoSearchCorpus.piece(owner, id, generation, ordinal, indexed))
      val (more, added) = (SearchPlanting.OfSource.size.toLong + PieceWrite.Documents.toLong * pieces.size, pieces.map(_.indexEntries.toLong).sum + SearchPlanting.OfSource.map(_.entries).sum)
      if (documents + more > storage.limits.unit.documents || entries + added > storage.limits.unit.indexEntries) flush()
      pending :+= SearchPlanting.Source(id, generation, request, pieces); documents += more; entries += added
      sources :+= id
    }
    flush()
  }
}
private[mongodb] object SearchPlanting {
  /** The pieces of a planted source. */
  val Pieces = 16
  /** What a unit of the planting writes of one source: the pieces of its generation, with what makes them
    * searchable. */
  final case class Source(id: UUID, generation: UUID, request: IngestRequest, pieces: Vector[PieceWrite])
  /** The collections that hold a document of a planted source beside its pieces: the source, its revision, its
    * generation and its scope document. */
  val OfSource: Vector[Collection] = Vector(Sources.collection, Revisions.collection, GenerationDocs.collection, Published.collection)
}

/** The reads of the search index and of the hints' tags that the README's table of their costs has a row for, asked
  * by the owner of a planted corpus ([[SearchPlanting]]) over the sources planted by then: a page of 20 hits without
  * a budget; a query vector and a scope of ten sessions are drawn anew for each read that takes one. */
private[mongodb] final class SearchCostReads(storage: MongoStorage, planted: SearchPlanting, random: scala.util.Random) {
  private val none = SearchFilter(None, None, None, None, Nil)
  private val project = none.copy(project = Some("project-3"))
  private def reader: String = planted.owner
  private def vector(): Option[List[Double]] = Some(List.fill(planted.dimensions)(random.nextGaussian()))
  private def ten: SessionScope = SessionScope(random.shuffle(planted.sources).take(10).toList, Nil)
  private def words(ranks: Int*): String = ranks.map(planted.word).mkString(" ")
  private def lexical(text: String, filter: SearchFilter, within: SessionScope): Int = storage.search(reader, SearchQuery(text, SearchMode.Lexical, filter, 20, 0), within, None, ReadBudget.unrestricted).total
  private def ranked(mode: SearchMode, text: String, filter: SearchFilter, within: SessionScope): Int = storage.search(reader, SearchQuery(text, mode, filter, 20, 0), within, vector(), ReadBudget.unrestricted).total
  private val hints: MongoExpressionHints = {
    val clock = java.time.Clock.systemUTC()
    new MongoExpressionHints(storage, storage.activity(ActivityClaimOrderView.default, clock), clock)
  }
  /** Each read under the name of its row, in the table's order. A read answers what it found: the sessions of a
    * search, the tags of the facets and of a tag page, the values of a hint. */
  val all: List[(String, () => Int)] = List(
    "a lexical search, two words, one rare (ranks 10 and 5 000)" -> (() => lexical(words(10, 5000), none, SessionScope.none)),
    "a lexical search, two words of medium frequency (ranks 100 and 150)" -> (() => lexical(words(100, 150), none, SessionScope.none)),
    "a lexical search, two frequent words (ranks 10 and 20)" -> (() => lexical(words(10, 20), none, SessionScope.none)),
    "a lexical search, one frequent word (rank 10)" -> (() => lexical(words(10), none, SessionScope.none)),
    "a lexical search, the most frequent word (rank 0)" -> (() => lexical(words(0), none, SessionScope.none)),
    "a lexical search, one frequent word, a scope of 10 sessions" -> (() => lexical(words(10), none, ten)),
    "a lexical search, one frequent word, a project of ten" -> (() => lexical(words(10), project, SessionScope.none)),
    "a lexical search, the empty text" -> (() => lexical("", none, SessionScope.none)),
    "a semantic search" -> (() => ranked(SearchMode.Semantic, "", none, SessionScope.none)),
    "a semantic search, a project of ten" -> (() => ranked(SearchMode.Semantic, "", project, SessionScope.none)),
    "a semantic search, a scope of 10 sessions" -> (() => ranked(SearchMode.Semantic, "", none, ten)),
    "a hybrid search, two words of medium frequency" -> (() => ranked(SearchMode.Hybrid, words(100, 150), none, SessionScope.none)),
    "facets" -> (() => storage.facets(reader, none, SessionScope.none, ReadBudget.unrestricted).tags.size),
    "facets, a project of ten" -> (() => storage.facets(reader, project, SessionScope.none, ReadBudget.unrestricted).tags.size),
    "a tag page" -> (() => storage.tags(reader, TagSearchQuery("tag-00", none, None, 100, SessionScope.none), ReadBudget.unrestricted).size),
    "the hints of the archive's tags by a prefix" -> (() => hints.read(reader, ExpressionHintTarget.Archive(), Some(HintField.Tag), "tag-00", 20).values.size))
  /** What three reads answer of the corpus as it is, each beside what it answers where the corpus is whole: a
    * lexical search of the empty text every session, a semantic search under a scope of ten sessions the ten, and
    * the facets every session under its project. */
  def whole(): List[(String, Int, Int)] = List(
    ("the sessions that a lexical search of the empty text finds", lexical("", none, SessionScope.none), planted.sources.size),
    ("the sessions that a semantic search under a scope of ten finds", ranked(SearchMode.Semantic, "", none, ten), 10),
    ("the sessions that the facets count under their projects", storage.facets(reader, none, SessionScope.none, ReadBudget.unrestricted).projects.map(_.count).sum, planted.sources.size))
}

/** What the reads of the search index and of the hints' tags cost at two sizes of an owner, measured: run by hand on
  * a server of its own, `chronicleServer/Test/runMain chronicle.storage.mongodb.MongoSearchMeasurement` under
  * `nix/tests/with-owned-mongodb.py`. A database of its own under production's limits; 500 published sessions of 16
  * pieces of 1 024 dimensions, 8 000 pieces, and then 2 000 sessions more, 40 000 pieces ([[SearchPlanting]]). At
  * each size every read of [[SearchCostReads]] is asked five times and once more under the server's profiler
  * ([[StatementLog]]); its line (`chronicle-mongodb search cost:`) has the statements of the read, those of them
  * that examined more than a hundred keys or documents with their plans, the median time, what the read found and
  * the host's load. The times are of the host under that load; none is a benchmark.
  *
  * No case of a lane: it is a measurement and takes more than a minute. It stops where a statement of a read reads a
  * collection without an index, or where a read is not answered whole ([[SearchCostReads.whole]]); the lane holds
  * both at a smaller size (MongoSearchCostsTest). */
object MongoSearchMeasurement {
  /** The width of a planted vector: the dimensions of the example configuration's embedding
    * (`chronicle/config.example.json`). */
  private val Dimensions = 1024
  /** The two sizes, each as the sessions that are planted for it beside those of the size before. */
  private val Sizes = List("8 000 pieces in 500 sessions" -> 500, "40 000 pieces in 2 500 sessions" -> 2000)
  private val Samples = 5
  /** A statement is of a read's cost when it examined more keys or documents than this. */
  private val Large = 100
  private def load: String = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')

  def main(arguments: Array[String]): Unit = MongoFixture { fixture =>
    val config = { val base = Fixtures.config(); base.copy(embedding = base.embedding.copy(dimensions = Dimensions)) }
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val random = new scala.util.Random(20261208L)
    val planted = new SearchPlanting(storage, "a", Dimensions, random)
    val reads = new SearchCostReads(storage, planted, random)
    def say(what: String): Unit = println(s"chronicle-mongodb search cost: $what; load $load")
    val log = new StatementLog(fixture)
    try for ((size, sources) <- Sizes) {
      val began = System.nanoTime()
      planted.plant(sources)
      say(s"planting $sources sessions of ${SearchPlanting.Pieces} pieces: ${(System.nanoTime() - began) / 1000000L} ms")
      for ((what, read) <- reads.all) {
        val samples = (1 to Samples).map { _ => val began = System.nanoTime(); val found = read(); ((System.nanoTime() - began) / 1000000L, found) }
        var found = 0
        val statements = log.during { found = read() }
        if (statements.exists(_.scanned)) throw new IllegalStateException(s"$what at $size reads a collection without an index: $statements")
        val large = statements.filter(statement => statement.keys > Large || statement.documents > Large)
        say(s"$what at $size: ${statements.size} statements${if (large.isEmpty) "" else large.mkString(" (", "; ", ")")}; " +
          s"${samples.map(_._1).sorted.apply(Samples / 2)} ms at the median of $Samples (${samples.map(_._1).mkString(", ")}), found ${(samples.map(_._2) :+ found).distinct.mkString(", ")}")
      }
      for ((what, found, expected) <- reads.whole()) if (found != expected) throw new IllegalStateException(s"at $size, $what: $found, not $expected")
    } finally log.close()
  }
}
