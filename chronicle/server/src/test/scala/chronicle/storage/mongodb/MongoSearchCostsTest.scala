package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.util.UUID
import ponygirls.mongodb.ServerSuite
import scala.concurrent.duration.*

/** What the reads of the search index and of the hints' tags cost on this store: the statements of each read with
  * their plans, by the server's profiler ([[StatementLog]]), pinned; and each read at two sizes of an owner, printed
  * for the README's table (`chronicle-mongodb search cost:`). The times are of this host under its load, which each
  * line states; none is a benchmark, and no case asserts one. The documents are planted as a publication's units
  * write them ([[MongoSearchCorpus]]), in units within the storage's bounds of a unit. */
final class MongoSearchCostsTest extends munit.FunSuite {
  /** The second case plants 40 000 pieces of 1 024 dimensions and asks its sixteen reads six times at each size: 70 s
    * on the development host at a load of 42, and the lane runs its groups side by side. */
  override val munitTimeout: Duration = 10.minutes
  private val none = SearchFilter(None, None, None, None, Nil)
  private val east = List(1.0, 0.0, 0.0)
  private def load: String = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def started(config: Config)(run: (MongoFixture, MongoStorage) => Unit): Unit = MongoFixture { fixture =>
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    run(fixture, storage)
  }
  private val admitted = ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = () })
  // The statements of a read, as the server names them ([[Statement.named]]).
  private val Epoch = "ch_epochs query"
  private val User = "ch_users query"
  private val Target = "ch_targets query"
  private val Words = "ch_words aggregate"
  private val Scopes = "ch_published aggregate"
  private val More = "ch_published getmore"
  private val Sessions = "ch_sources query"
  private val Carrying = "ch_sources aggregate"
  private val Described = "ch_revisions query"
  private val Rows = "ch_pieces query"
  private val ByWords = "IXSCAN { owner: 1, w: 1 }"
  private val ByOwner = "IXSCAN { owner: 1 }"
  private val ByKey = "IXSCAN { _id: 1 }"
  private val BySourceKey = "IXSCAN { owner: 1, key: 1 }"
  /** A session of `owner`, published with a piece for each text, each with the tag `made` and the vector [[east]]. */
  private def published(storage: MongoStorage, owner: String, pieces: List[String]): UUID = {
    val id = UUID.randomUUID()
    storage.writing { unit =>
      MongoSearchCorpus.published(unit, owner, id, Fixtures.snapshot(), UUID.randomUUID(), storage.knownProfiles.head, pieces.map(text => IndexedChunk(Chunk(UUID.randomUUID(), id, text, "summary", List("made"), Nil, 0.0), east)))
      ()
    }
    id
  }

  test("the statements of each read and their plans: a lexical search of two words is ten statements under a budget, two of them the counts that choose the word the index is read by, and it reads the words' index by the rarer word and fetches the entries that hold it; a semantic search reads the scope documents of the owner and of each run a range of the vectors' keys, as many as the corpus holds; a hybrid search adds the lexical leg and the scores of the window; facets, a tag page and the hints' tags are one statement over the owner's scope documents; no statement reads a collection without an index") { started(Fixtures.config()) { (fixture, storage) =>
    def published(owner: String, pieces: List[String]): UUID = this.published(storage, owner, pieces)
    // 30 sessions of ten pieces: every piece holds `copper`, four of ten `bridge`, and seven pieces in all `quarry`.
    val sessions = List.tabulate(30)(source => published("a", List.tabulate(10)(piece => s"copper${if (piece % 3 == 0) " bridge" else ""}${if (source < 7 && piece == 4) " quarry" else ""}")))
    // What no run names: ten pieces of a staged generation of the first session, each with all three words.
    storage.writing(MongoSearchCorpus.pieces(_, "a", sessions.head, UUID.randomUUID(), 0, List.fill(10)(IndexedChunk(Chunk(UUID.randomUUID(), sessions.head, "copper bridge quarry", "summary", Nil, Nil, 0.0), east))))
    // Another owner's pieces hold the same words.
    List.fill(5)(published("b", List.fill(10)("copper quarry bridge")))
    val (pieces, entries, rare) = (300L, 310L, 17L)
    val log = new StatementLog(fixture)
    try {
      def cost(what: String, expected: List[String])(read: => Any): Vector[Statement] = {
        val statements = log.during { read; () }
        println(s"chronicle-mongodb search cost: $what: ${statements.size} statements: ${statements.mkString("; ")}")
        assertEquals(statements.map(_.named).toList, expected, what)
        assert(!statements.exists(_.scanned), s"$what: $statements")
        statements
      }
      def lexical(text: String, scope: SessionScope, budget: ReadBudget): Int = storage.search("a", SearchQuery(text, SearchMode.Lexical, none, 10, 0), scope, None, budget).total
      def ranked(mode: SearchMode, text: String, scope: SessionScope, budget: ReadBudget): Int = storage.search("a", SearchQuery(text, mode, none, 10, 0), scope, Some(east), budget).total
      val hits = List(Sessions, Described, Rows)
      // What ends a read that can return indexed content: the indexing epoch of the read's state, and of a second unit.
      val frame = List(Epoch, Epoch)
      def one(statements: Vector[Statement], named: String, index: Int = 0): Statement = statements.filter(_.named == named)(index)
      // A lexical search. The counts read the index alone; the search reads it by the rarer word: the entries that
      // hold it, each fetched, and the scope document of each that holds the other word too.
      val two = cost("a lexical search of two words, under a budget", List(User, Words, Words, Words, Sessions, Rows, Described, Rows) ++ frame)(assertEquals(lexical("copper quarry", SessionScope.none, admitted), 7))
      assertEquals(Vector(one(two, Words, 0), one(two, Words, 1)).map(count => (count.plan, count.keys, count.documents)), Vector((Some(ByWords), entries, 0L), (Some(ByWords), rare, 0L)))
      val search = one(two, Words, 2)
      assertEquals(search.plan, Some(ByWords))
      assert(search.keys >= rare && search.keys <= 2 * rare + 2 && search.documents <= 2 * rare + 2, s"the index's keys of the rarer word, and a scope document for each entry that holds both: $search")
      val single = one(cost("a lexical search of one word", List(User, Words) ++ hits ++ frame)(assertEquals(lexical("bridge", SessionScope.none, ReadBudget.unrestricted), 30)), Words)
      assert(single.keys >= 130 && single.keys <= 2 * 130 + 2, s"the index's keys of the word, and a scope document for each entry: $single")
      cost("a lexical search without a hit", List(User, Words) ++ frame)(assertEquals(lexical("absent", SessionScope.none, ReadBudget.unrestricted), 0))
      cost("a lexical search of a text without a word", User :: frame)(assertEquals(lexical("!!!", SessionScope.none, ReadBudget.unrestricted), 0))
      val empty = cost("a lexical search of the empty text", List(User, Scopes, Words) ++ hits ++ frame)(assertEquals(lexical("", SessionScope.none, ReadBudget.unrestricted), 30))
      assertEquals((one(empty, Scopes).plan, one(empty, Scopes).documents, one(empty, Words).plan), (Some(ByOwner), 30L, Some(ByKey)))
      cost("a lexical search under a scope of ids and of a producer's id", List(User, Sessions, Carrying, Words) ++ hits ++ frame)(
        assertEquals(lexical("copper", SessionScope(sessions.take(3), List("session")), ReadBudget.unrestricted), 30))
      // A semantic search: the corpus as a whole, then the window, whose answer comes in two parts.
      val semantic = cost("a semantic search, under a budget", List(User, Target, Scopes, Scopes, More, Words, Scopes, Sessions, Rows, Described, Rows) ++ frame)(assertEquals(ranked(SearchMode.Semantic, "", SessionScope.none, admitted), 30))
      val window = one(semantic, Scopes, 1)
      assertEquals((window.plan, window.documents), (Some(ByOwner), 30L + pieces), "the scope documents and the vectors that their runs hold, and no other vector")
      assert(window.keys >= 30L + pieces && window.keys <= 2 * 30L + pieces, s"each run a range of keys: $window")
      val scoped = one(cost("a semantic search under a scope", List(User, Target, Scopes, Sessions, Scopes, Words, Scopes) ++ hits ++ frame)(
        assertEquals(ranked(SearchMode.Semantic, "", SessionScope(sessions.take(3), Nil), ReadBudget.unrestricted), 3)), Scopes, 1)
      assertEquals((scoped.plan, scoped.documents), (Some(ByKey), 3L + 30L), "the scope's documents and their vectors")
      cost("a hybrid search of two words", List(User, Target, Scopes, Scopes, More, Words, Words, Words, Words, "ch_words getmore", Words, Scopes) ++ hits ++ frame)(
        assertEquals(ranked(SearchMode.Hybrid, "copper quarry", SessionScope.none, ReadBudget.unrestricted), 30))
      cost("a hybrid search of the empty text", List(User, Target, Scopes, Scopes, More, Words, Scopes) ++ hits ++ frame)(assertEquals(ranked(SearchMode.Hybrid, "", SessionScope.none, ReadBudget.unrestricted), 30))
      // Facets and the tag catalog. Under a scope, and with a malformed filter, the corpus as a whole is asked first.
      val counted = one(cost("facets", List(User, Scopes) ++ frame)(assertEquals(storage.facets("a", none, SessionScope.none, ReadBudget.unrestricted).tags.map(_.value), List("made", "synthetic"))), Scopes)
      assertEquals((counted.plan, counted.keys, counted.documents), (Some(ByOwner), 30L, 30L))
      cost("facets under a scope", List(User, Scopes, Sessions, Scopes) ++ frame)(assertEquals(storage.facets("a", none, SessionScope(sessions.take(3), Nil), ReadBudget.unrestricted).tags.map(_.count), List(3, 3)))
      cost("facets with a malformed filter", List(User, Scopes))(assertEquals(intercept[DomainError](storage.facets("a", none.copy(after = Some("0000-01-01T00:00:00Z")), SessionScope.none, ReadBudget.unrestricted)).code, "invalid"))
      cost("a tag page", List(User, Scopes) ++ frame)(assertEquals(storage.tags("a", TagSearchQuery("ma", none, None, 10, SessionScope.none), ReadBudget.unrestricted), List(Facet("made", 30))))
      // The hints: the reader's sources by the index of an owner's source keys, the descriptions of their heads, and
      // for a tag field the published tags, in the frame of a read of indexed content.
      val clock = java.time.Clock.systemUTC()
      val hints = new MongoExpressionHints(storage, storage.activity(ActivityClaimOrderView.default, clock), clock)
      val tagged = cost("the hints of the archive's tags", List(User, Sessions, Described, Scopes) ++ frame)(assertEquals(hints.read("a", ExpressionHintTarget.Archive(), Some(HintField.Tag), "", 20).values, List("made", "synthetic")))
      assertEquals(one(tagged, Sessions).plan, Some(BySourceKey))
      cost("the hints of the archive's projects", List(User, Sessions, Described))(assertEquals(hints.read("a", ExpressionHintTarget.Archive(), Some(HintField.Project), "", 20).values, List("project")))
    } finally log.close()
  }}

  test("every statement of a read under an admitted budget travels under the bound of an admitted read's statement, the reads by a key among them: a lexical search under a scope of ids and of a producer's id, a semantic and a hybrid search, the facets and a page of the tag catalog under a scope; and every statement of a hint of an expression, whatever it is asked of") { started(Fixtures.config()) { (fixture, storage) =>
    val sessions = List.fill(4)(published(storage, "a", List("copper bridge", "copper quarry")))
    val scope = SessionScope(sessions.take(2), List("session"))
    val admittedBound = storage.limits.content.admittedStatement.toMillis
    assert(admittedBound < ServerSuite.Limits.statement.toMillis, "the suites' store gives a statement longer than an admitted read gives one")
    val log = new StatementLog(fixture)
    try {
      /** The statements of the read that travelled under more than the bound of an admitted read's statement, or
        * under none that the profiler kept; a further batch of an answer has none of its own. */
      def over(read: => Any): List[(String, Option[Long])] = log.during { read; () }.filterNot(_.further).filterNot(_.bound.exists(_ <= admittedBound)).map(statement => statement.named -> statement.bound).toList
      def search(mode: SearchMode, text: String): Int = storage.search("a", SearchQuery(text, mode, none, 10, 0), scope, Option.when(mode != SearchMode.Lexical)(east), admitted).total
      assertEquals(over(assertEquals(search(SearchMode.Lexical, "copper quarry"), 4)), Nil, "a lexical search")
      assertEquals(over(assertEquals(search(SearchMode.Lexical, ""), 4)), Nil, "a lexical search of the empty text")
      assertEquals(over(assertEquals(search(SearchMode.Semantic, ""), 4)), Nil, "a semantic search")
      assertEquals(over(assertEquals(search(SearchMode.Hybrid, "copper quarry"), 4)), Nil, "a hybrid search")
      assertEquals(over(assertEquals(storage.facets("a", none, scope, admitted).tags.map(_.value), List("made", "synthetic"))), Nil, "the facets")
      assertEquals(over(assertEquals(storage.tags("a", TagSearchQuery("ma", none, None, 10, scope), admitted), List(Facet("made", 4)))), Nil, "a page of the tag catalog")
      val clock = java.time.Clock.systemUTC()
      val hints = new MongoExpressionHints(storage, storage.activity(ActivityClaimOrderView.default, clock), clock)
      for ((target, field) <- List[(ExpressionHintTarget, Option[HintField])](ExpressionHintTarget.Archive() -> Some(HintField.Tag), ExpressionHintTarget.Archive() -> Some(HintField.Project),
        ExpressionHintTarget.Archive() -> None, ExpressionHintTarget.ActivityJobs(ActivityJobScope.All, None) -> Some(HintField.Project), ExpressionHintTarget.ActivityCollectors() -> Some(HintField.Collector)))
        assertEquals(over(hints.read("a", target, field, "", 20)), Nil, s"a hint of $field of $target")
    } finally log.close()
  }}

  /** A corpus of an owner as the measurements of the storage's design had it: 16 pieces a source, a piece of 80 words
    * drawn from 100 000 by Zipf's law (the word of rank r in a share 1/r of the tokens), a tag of 5 000 drawn the same
    * way, and a vector of `dimensions` numbers; projects, branches and starts that a filter tells apart. */
  private final class Planted(storage: MongoStorage, owner: String, dimensions: Int, random: scala.util.Random) {
    private val Vocabulary = 100000
    private def cumulative(size: Int): Array[Double] = { var total = 0.0; Array.tabulate(size) { rank => total += 1.0 / (rank + 1); total } }
    private val (words, tags) = (cumulative(Vocabulary), cumulative(5000))
    private def drawn(weights: Array[Double]): Int = { val at = java.util.Arrays.binarySearch(weights, random.nextDouble() * weights.last); if (at >= 0) at else -at - 1 }
    /** The word of a rank, from 0: the most frequent first. */
    def word(rank: Int): String = "t" + Integer.toString(rank, 36)
    private val profile = storage.knownProfiles.head
    var sources: Vector[UUID] = Vector.empty
    /** Plants `count` published sources more, in units that the storage's bounds of a unit admit. */
    def plant(count: Int): Unit = {
      var (documents, entries) = (0L, 0L)
      var pending = Vector.empty[Planted.Source]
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
        val written = Vector.fill(16) {
          val tokens = Vector.fill(80)(word(drawn(words)))
          IndexedChunk(Chunk(UUID.randomUUID(), id, tokens.mkString(" "), tokens.take(12).mkString(" "), List(f"tag-${drawn(tags)}%04d"), Nil, 0.0), List.fill(dimensions)(random.nextGaussian()))
        }
        val pieces = written.zipWithIndex.map((indexed, ordinal) => MongoSearchCorpus.piece(owner, id, generation, ordinal, indexed))
        val (more, added) = (Planted.OfSource.size.toLong + PieceWrite.Documents.toLong * pieces.size, pieces.map(_.indexEntries.toLong).sum + Planted.OfSource.map(_.entries).sum)
        if (documents + more > storage.limits.unit.documents || entries + added > storage.limits.unit.indexEntries) flush()
        pending :+= Planted.Source(id, generation, request, pieces); documents += more; entries += added
        sources :+= id
      }
      flush()
    }
  }
  private object Planted {
    /** What a unit of the planting writes of one source: the pieces of its generation, with what makes them
      * searchable. */
    final case class Source(id: UUID, generation: UUID, request: IngestRequest, pieces: Vector[PieceWrite])
    /** The collections that hold a document of a planted source beside its pieces: the source, its revision, its
      * generation and its scope document. */
    val OfSource: Vector[Collection] = Vector(Sources.collection, Revisions.collection, GenerationDocs.collection, Published.collection)
  }

  test("the reads of the search index at two sizes of an owner, 8 000 and 40 000 pieces of 1 024 dimensions in 500 and 2 500 published sessions: each read's statements with what the server examined for them, and its time, printed; every read is answered at both sizes") {
    val config = { val base = Fixtures.config(); base.copy(embedding = base.embedding.copy(dimensions = 1024)) }
    started(config) { (fixture, storage) =>
      val random = new scala.util.Random(20261208L)
      val planted = new Planted(storage, "a", 1024, random)
      def vector(): Option[List[Double]] = Some(List.fill(1024)(random.nextGaussian()))
      val log = new StatementLog(fixture)
      try {
        def measured(size: String, what: String)(read: () => Int): Unit = {
          val samples = (1 to 5).map { _ => val began = System.nanoTime(); val found = read(); ((System.nanoTime() - began) / 1000000L, found) }
          var found = 0
          val statements = log.during { found = read() }
          assert(!statements.exists(_.scanned), s"$what: $statements")
          // Of the read's statements those that examined more than a hundred keys or documents: the ones its cost is of.
          val large = statements.filter(statement => statement.keys > 100 || statement.documents > 100)
          println(s"chronicle-mongodb search cost: $what at $size: ${statements.size} statements${if (large.isEmpty) "" else large.mkString(" (", "; ", ")")}; " +
            s"${samples.map(_._1).sorted.apply(2)} ms at the median of five (${samples.map(_._1).mkString(", ")}), found ${(samples.map(_._2) :+ found).distinct.mkString(", ")}; load $load")
        }
        for ((size, sources) <- List("8 000 pieces in 500 sessions" -> 500, "40 000 pieces in 2 500 sessions" -> 2000)) {
          val began = System.nanoTime()
          planted.plant(sources)
          println(s"chronicle-mongodb search cost: planting $sources sessions of 16 pieces: ${(System.nanoTime() - began) / 1000000L} ms; load $load")
          val owned = planted.sources
          def ten: SessionScope = SessionScope(random.shuffle(owned).take(10).toList, Nil)
          def lexical(text: String, filter: SearchFilter, within: SessionScope): Int = storage.search("a", SearchQuery(text, SearchMode.Lexical, filter, 20, 0), within, None, ReadBudget.unrestricted).total
          def ranked(mode: SearchMode, text: String, filter: SearchFilter, within: SessionScope): Int = storage.search("a", SearchQuery(text, mode, filter, 20, 0), within, vector(), ReadBudget.unrestricted).total
          def words(ranks: Int*): String = ranks.map(planted.word).mkString(" ")
          val project = none.copy(project = Some("project-3"))
          measured(size, "a lexical search, two words, one rare (ranks 10 and 5 000)")(() => lexical(words(10, 5000), none, SessionScope.none))
          measured(size, "a lexical search, two words of medium frequency (ranks 100 and 150)")(() => lexical(words(100, 150), none, SessionScope.none))
          measured(size, "a lexical search, two frequent words (ranks 10 and 20)")(() => lexical(words(10, 20), none, SessionScope.none))
          measured(size, "a lexical search, one frequent word (rank 10)")(() => lexical(words(10), none, SessionScope.none))
          measured(size, "a lexical search, the most frequent word (rank 0)")(() => lexical(words(0), none, SessionScope.none))
          measured(size, "a lexical search, one frequent word, a scope of 10 sessions")(() => lexical(words(10), none, ten))
          measured(size, "a lexical search, one frequent word, a project of ten")(() => lexical(words(10), project, SessionScope.none))
          measured(size, "a lexical search, the empty text")(() => lexical("", none, SessionScope.none))
          measured(size, "a semantic search")(() => ranked(SearchMode.Semantic, "", none, SessionScope.none))
          measured(size, "a semantic search, a project of ten")(() => ranked(SearchMode.Semantic, "", project, SessionScope.none))
          measured(size, "a semantic search, a scope of 10 sessions")(() => ranked(SearchMode.Semantic, "", none, ten))
          measured(size, "a hybrid search, two words of medium frequency")(() => ranked(SearchMode.Hybrid, words(100, 150), none, SessionScope.none))
          measured(size, "facets")(() => storage.facets("a", none, SessionScope.none, ReadBudget.unrestricted).tags.size)
          measured(size, "facets, a project of ten")(() => storage.facets("a", project, SessionScope.none, ReadBudget.unrestricted).tags.size)
          measured(size, "a tag page")(() => storage.tags("a", TagSearchQuery("tag-00", none, None, 100, SessionScope.none), ReadBudget.unrestricted).size)
          val clock = java.time.Clock.systemUTC()
          val hints = new MongoExpressionHints(storage, storage.activity(ActivityClaimOrderView.default, clock), clock)
          measured(size, "the hints of the archive's tags by a prefix")(() => hints.read("a", ExpressionHintTarget.Archive(), Some(HintField.Tag), "tag-00", 20).values.size)
          // Every read is answered: the corpus is whole at this size.
          assertEquals(lexical("", none, SessionScope.none), owned.size)
          assertEquals(ranked(SearchMode.Semantic, "", none, ten), 10)
          assertEquals(storage.facets("a", none, SessionScope.none, ReadBudget.unrestricted).projects.map(_.count).sum, owned.size)
        }
      } finally log.close()
    }
  }
}
