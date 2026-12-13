package ponygirls.retrieval.mongodb

import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.Base64
import ponygirls.auth.{IndexingChoice, IndexingPolicy}
import ponygirls.mongodb.{ServerSuite, TestDatabase}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.{Claiming, ControlledFixtures, IndexUnderTest}
import scala.util.Random

/** The search rules of this store, against the owned server: the shared word rule and its ranking, held against the
  * in-memory index, which fuses by `Fusion.rank`, on the corpora the ClickHouse index is held on; and its own order
  * of equal candidates. Each case has a database of its own. */
final class MongoSearchSuite extends ServerSuite {
  // The claims of this suite's cases are made in a unit of work of the caller.
  private given Claiming = Claiming.InUnit
  import ControlledFixtures.{field, provenance, query, source, vector}

  /** The same index in memory and on MongoDB, for cases that hold one against the other. */
  private final class Pair(val memory: IndexUnderTest, val mongo: IndexUnderTest) {
    def each(work: IndexUnderTest => Unit): Unit = { work(memory); work(mongo) }
    /** Embeds and publishes every due job of both with the vectors `vectors` gives its chunks, in one unit of work. */
    def publish(vectors: (String, Int) => List[Double]): Unit = each(_.unit { unit =>
      Iterator.continually(unit.claim(60, Instant.now())).takeWhile(_.nonEmpty).flatten.foreach { claim =>
        if (claim.chunks.nonEmpty) unit.accept(claim, 0, claim.chunks.indices.toList.map(vectors(claim.sourceId, _)))
        unit.publish(claim)
      }
    })
  }
  private def paired[A](db: TestDatabase, profile: Option[RetrievalProfile], window: Int)(work: Pair => A): A = {
    val namespace = "search"
    val store = db.store()
    MongoRetrieval.prepare(store)
    work(new Pair(new IndexUnderTest(RetrievalStore.memory(new MemoryRetrieval(namespace, profile, window, None, new MemoryRetrieval.Rows, () => Instant.now()))),
      new IndexUnderTest(new MongoRetrieval(namespace, profile, window, None, RetrievalLimits.production).units(store))))
  }
  /** What a page says beside the ids of its generations, which each store draws by itself. */
  private def told(page: RetrievalPage): (List[(String, String, InputChunk, Option[String], Option[String])], Long, CountScope, Option[Int], Long) =
    (page.hits.map(hit => (hit.id, hit.version, hit.chunk, hit.profile, hit.embeddingSpace)), page.total, page.countScope, page.rankingLimit, page.pending)

  database.test("shared lexical rule: whole words, English stems, phrases, disjunction and negation; exact occurrence credit") { db =>
    val texts = List(
      "plain" -> List("Alpha beta gamma"), "repeated" -> List("alpha ALPHA Alpha beta", "alpha"), "cyrillic" -> List("Привет, МИР! Ёж"), "accented" -> List("ÄRGER über Öl"),
      "running" -> List("running runs runner"), "joined" -> List("alpha-beta_gamma/delta"), "digits" -> List("x1y2 2024 v2"), "quoted" -> List("\"alpha beta\" or -gamma"),
      "nul" -> List("alpha\u0000beta"), "best" -> List("beta", "alpha beta alpha", "alpha alpha beta"), "wordless" -> List("... !!! ---"), "greek" -> List("ΟΔΟΣ οδός"))
    val asked = List("alpha", "ALPHA", "alpha beta", "beta alpha", "alpha gamma", "привет мир", "ПРИВЕТ", "ёж", "ärger", "ÄRGER ÜBER", "öl", "run", "runs", "running", "alphabeta", "alpha-beta",
      "gamma delta", "x1y2", "x1", "2024", "v2", "\"alpha beta\"", "alpha or gamma", "-gamma", "or", "!!!", "", "οδός", "οδοσ", "alpha beta gamma delta", "beta, (alpha)!")
    paired(db, None, CandidatePolicy.candidatesPerLeg) { pair =>
      texts.foreach { (id, chunks) =>
        pair.each(_.put(source(id, "", Set("reader")).copy(chunks = chunks.zipWithIndex.map((text, ordinal) => InputChunk(s"c$ordinal", text, provenance)))))
      }
      def found(index: IndexUnderTest, text: String): (List[(String, InputChunk, Double)], Long) = {
        val page = index.search(query(RetrievalMode.Lexical).copy(text = text))
        (page.hits.map(hit => (hit.id, hit.chunk, hit.score)), page.total)
      }
      pair.each { index =>
        def ids(text: String): List[(String, Double)] = found(index, text)._1.map(hit => (hit._1, hit._3))
        assertEquals(ids("ALPHA"), List("repeated" -> 3.0, "best" -> 2.0, "joined" -> 1.0, "nul" -> 1.0, "plain" -> 1.0, "quoted" -> 1.0))
        assertEquals(found(index, "alpha")._1.collectFirst { case ("best", chunk, _) => chunk.id }, Some("c1"), "of equal chunks the first of the source")
        assertEquals(ids("привет МИР"), List("cyrillic" -> 2.0))
        assertEquals(ids("run"), List("running" -> 2.0))
        assertEquals(ids("\"alpha beta\""), List("repeated" -> 4.0, "best" -> 3.0, "joined" -> 2.0, "nul" -> 2.0, "plain" -> 2.0, "quoted" -> 2.0))
        assertEquals(ids("alpha or gamma"), List("repeated" -> 3.0, "best" -> 2.0, "joined" -> 1.0, "nul" -> 1.0, "plain" -> 1.0, "quoted" -> 1.0))
        assertEquals(ids("-gamma"), List("cyrillic", "accented", "best", "greek", "digits", "nul", "repeated", "running", "wordless").map(_ -> 0.0))
        assertEquals(ids("or"), Nil)
        assertEquals(ids("alphabeta"), Nil)
        assertEquals(ids("!!!"), Nil)
        assertEquals(ids("").map(_._2).distinct, List(0.0))
        assertEquals(ids("").size, texts.size)
        assertEquals(intercept[RetrievalError](index.search(query(RetrievalMode.Lexical).copy(text = "alpha\u0000beta"))).code, "invalid")
      }
      asked.foreach(text => assertEquals(found(pair.mongo, text), found(pair.memory, text), text))
    }
  }

  database.test("a 4,500-byte term is found and negated exactly, including in an all-negative query") { db =>
    val prefix = "界" * 1499
    val term = prefix + "界"
    paired(db, None, CandidatePolicy.candidatesPerLeg) { pair =>
      pair.each { index =>
        index.put(source("exact", s"$term $term", Set("reader")))
        index.put(source("different", prefix + "海", Set("reader")))
        index.put(source("termless", "...", Set("reader")))
        def found(text: String): List[(String, Double)] = index.search(query(RetrievalMode.Lexical).copy(text = text)).hits.map(hit => hit.id -> hit.score)
        assertEquals(found(term), List("exact" -> 2.0))
        assertEquals(found(prefix), Nil)
        assertEquals(found(s"-$term"), List("different" -> 0.0, "termless" -> 0.0))
      }
    }
  }

  test("the production lexical search limits are 32,768 inspected candidates and 64 MiB of returned BSON") {
    assertEquals(SearchLimits.production, SearchLimits(32768, 64L * 1024 * 1024))
  }

  database.test("search refuses beyond the candidate or read-byte limit instead of paging a partial answer") { db =>
    val backend = new MongoBackend(db, db.store())
    val namespace = "search-bounds"
    val normal = backend.adapter(namespace, Some(ControlledFixtures.profile), 1, None)
    val index = new IndexUnderTest(normal.units(backend.store))
    def bounded(limits: SearchLimits): IndexUnderTest = new IndexUnderTest(
      new MongoRetrieval(namespace, normal.profile, 1, None, RetrievalLimits.production, limits).units(backend.store))
    val capped = bounded(SearchLimits.production.copy(candidates = 2))
    def lexical(text: String): RetrievalQuery = query(RetrievalMode.Lexical).copy(text = text, limit = 1)
    List("red", "blue").foreach(id => index.put(source(id, id, Set("reader"))))
    index.put(source("hidden", "red blue", Set("other")))
    assertEquals(capped.search(lexical("-fox")).total, 2L)
    index.put(source("third", "green", Set("reader")))
    assertEquals(capped.search(lexical("red")).total, 1L)
    def refused(work: => RetrievalPage): Unit = assertEquals(intercept[RetrievalError](work).code, "unavailable")
    refused(capped.search(lexical("-fox")))
    refused(capped.search(lexical("")))
    index.publishAll()
    val hybrid = query(RetrievalMode.Hybrid).copy(text = "red or blue or green", limit = 1)
    refused(capped.search(hybrid))
    assertEquals(capped.search(hybrid.copy(mode = RetrievalMode.Semantic)).hits.size, 1)
    val body = "alpha " + "!" * 4000
    index.put(source("body", body, Set("reader")))
    val byteCapped = bounded(SearchLimits.production.copy(bytes = 2048L))
    assertEquals(byteCapped.search(lexical("red")).total, 1L)
    refused(byteCapped.search(lexical("alpha")))
  }

  database.test("a listing of many chunks of a long-id source budgets compact references and refuses oversized hit payloads") { db =>
    val backend = new MongoBackend(db, db.store())
    val namespace = "long-id"
    val normal = backend.adapter(namespace, None, CandidatePolicy.candidatesPerLeg, None)
    val index = new IndexUnderTest(normal.units(backend.store))
    val byteLimit = 256 * 1024
    val capped = new IndexUnderTest(new MongoRetrieval(namespace, None, CandidatePolicy.candidatesPerLeg, None,
      RetrievalLimits.production, SearchLimits.production.copy(bytes = byteLimit.toLong)).units(backend.store))
    val id = "x" * RetrievalChecks.MaxSourceIdBytes
    val chunks = List.tabulate(1000)(n => InputChunk(s"c$n", "alpha", provenance))
    val projection = source(id, "", Set("reader")).copy(chunks = chunks)
    val listing = query(RetrievalMode.Lexical).copy(text = "", limit = 1)
    index.put(projection)
    assertEquals(capped.search(listing).hits.map(hit => hit.id -> hit.chunk), List(id -> chunks.head))
    index.put(projection.copy(version = "v" * byteLimit))
    assertEquals(intercept[RetrievalError](capped.search(listing)).code, "unavailable")
    index.put(projection.copy(version = "large-body", chunks = InputChunk("c0", "alpha " + "!" * byteLimit, provenance) :: chunks.tail))
    assertEquals(capped.search(listing.copy(text = "missing")).hits, Nil)
    assertEquals(intercept[RetrievalError](capped.search(listing)).code, "unavailable")
  }

  database.test("delivery reads just the requested ordinal on each page, not another page's requested ordinal") { db =>
    val backend = new MongoBackend(db, db.store())
    val namespace = "hit-pages"
    val window = CandidatePolicy.candidatesPerLeg
    backend.adapter(namespace, None, window, None)
    val capped = new IndexUnderTest(new MongoRetrieval(namespace, None, window, None, RetrievalLimits.production,
      SearchLimits.production.copy(bytes = 4096L)).units(backend.store))
    val hit = InputChunk("hit", "needle", provenance)
    val other = InputChunk("other", "!" * 8192, provenance)
    val a = source("a", "", Set("reader")).copy(chunks = List(hit, other))
    val b = source("b", "", Set("reader")).copy(chunks = List(other, hit))
    capped.put(a); capped.put(b)
    val found = capped.search(query(RetrievalMode.Lexical).copy(text = "needle"))
    assertEquals((found.total, found.hits.map(result => result.id -> result.chunk)), (2L, List("a" -> hit, "b" -> hit)))
  }

  database.test("search charges preferences agreeing with the default even when no source is in scope") { db =>
    val backend = new MongoBackend(db, db.store())
    val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
    val namespace = "preference-budget"
    backend.adapter(namespace, Some(ControlledFixtures.profile), CandidatePolicy.candidatesPerLeg, Some(policy))
    val capped = new IndexUnderTest(new MongoRetrieval(namespace, Some(ControlledFixtures.profile), CandidatePolicy.candidatesPerLeg,
      Some(TestPreferences.documents(policy)), RetrievalLimits.production, SearchLimits.production.copy(bytes = 512L)).units(backend.store))
    List(RetrievalMode.Lexical, RetrievalMode.Hybrid, RetrievalMode.Semantic).foreach(mode => assertEquals(capped.search(query(mode)).total, 0L))
    (0 until 8).foreach(n => backend.choose(policy, s"owner-$n", IndexingChoice.Enable))
    List(RetrievalMode.Lexical, RetrievalMode.Hybrid, RetrievalMode.Semantic).foreach { mode =>
      assertEquals(intercept[RetrievalError](capped.search(query(mode))).code, "unavailable")
    }
  }

  database.test("a text of as many words as the port's longest text holds is asked whole: by words and in a hybrid query, every word decides, as the in-memory index answers it") { db =>
    // 409 distinct words of four characters: 2044 characters, four below the port's bound.
    val vocabulary = Vector.tabulate(409)(i => f"w$i%03d")
    val longest = vocabulary.mkString(" ")
    assert(longest.length <= RetrievalUnit.MaxQueryLength && longest.length > RetrievalUnit.MaxQueryLength - 5)
    val stride = 64
    // What each source holds: every word; every word twice; all but the last; the first words and one more; a word
    // left out at each stride, so that every part of a long text decides for some source.
    val held = List("all" -> vocabulary, "twice" -> (vocabulary ++ vocabulary), "but-last" -> vocabulary.dropRight(1), "first" -> vocabulary.take(stride),
      "first-and-one" -> vocabulary.take(stride + 1)) ++ (0 until vocabulary.size by stride).map(first => f"without-$first%03d" -> vocabulary.patch(first, Nil, 1))
    val texts = List(stride - 1, stride, stride + 1, 2 * stride, 2 * stride + 1, vocabulary.size).map(count => vocabulary.take(count).mkString(" ")) :+ vocabulary.reverse.mkString(" ")
    paired(db, Some(ControlledFixtures.profile), CandidatePolicy.candidatesPerLeg) { pair =>
      pair.each(_.unit(unit => held.foreach((id, words) => unit.put(source(id, words.mkString(" "), Set("reader"))))))
      val vectors = held.map(_._1).zipWithIndex.map((id, place) => id -> List(1.0, 0.01 * (place + 1), 0.0)).toMap
      pair.publish((id, _) => vectors(id))
      for (mode <- List(RetrievalMode.Lexical, RetrievalMode.Hybrid); text <- texts) {
        val q = query(mode).copy(text = text)
        val embedded = Option.when(mode != RetrievalMode.Lexical)(vector)
        val (here, there) = (pair.mongo.read(_.search(q, embedded)), pair.memory.read(_.search(q, embedded)))
        assertEquals(told(here), told(there), s"$mode ${text.take(24)} (${text.length} characters)")
        here.hits.zip(there.hits).foreach((mine, theirs) => assertEqualsDouble(mine.score, theirs.score, 1e-9, s"$mode ${text.length}"))
      }
      // The rule itself for the longest text: the sources that hold all 409 words, and no source that lacks one.
      val found = pair.mongo.search(query(RetrievalMode.Lexical).copy(text = longest))
      assertEquals(found.hits.map(hit => hit.id -> hit.score), List("twice" -> 818.0, "all" -> 409.0))
      assertEquals(pair.mongo.search(query(RetrievalMode.Lexical).copy(text = vocabulary.take(stride + 1).mkString(" "))).hits.map(_.id).toSet,
        Set("all", "twice", "but-last", "first-and-one") ++ held.map(_._1).filter(id => id.startsWith("without-") && id != "without-000" && id != f"without-$stride%03d"))
    }
  }

  database.test("the semantic leg, the hybrid legs and their fusion rank a corpus as the in-memory index ranks it: hits, totals, pending and scores, under scopes, windows and pages") { db =>
    val dimensions = 8
    val window = 12
    val profile = RetrievalProfile(EmbeddingSpace("controlled-differential", "immutable-v1", dimensions, false, "", "", "cosine"), "controlled-metadata-v1")
    val random = new Random(20261201L)
    val vocabulary = Vector("alpha", "beta", "gamma", "delta", "epsilon", "zeta", "eta", "theta")
    val labels = Vector("r:1", "r:2", "r:3")
    def words(): String = List.fill(3 + random.nextInt(6))(vocabulary(random.nextInt(vocabulary.size))).mkString(" ")
    def embedding(): List[Double] = List.fill(dimensions)(random.nextGaussian())
    // Ids of one length: their order, and the order of a source's chunks, is the same in both stores' ranking of equals.
    val sources = (0 until 70).map { i =>
      val audience = labels.filter(_ => random.nextInt(3) > 0).toSet
      source(f"s$i%02d", "", if (audience.isEmpty) Set(labels(i % 3)) else audience).copy(
        chunks = List.tabulate(1 + random.nextInt(3))(ordinal => InputChunk(s"c$ordinal", words(), provenance)),
        attributes = Vector(ProjectionAttribute(field, AttributeValue(if (i % 4 == 0) "other" else "controlled"))),
        archived = i % 11 == 0, expiresAt = Option.when(i % 13 == 0)(EpochSeconds(BigDecimal(1000 + i))))
    }
    val vectors = sources.flatMap(s => s.chunks.indices.map(ordinal => (s.id, ordinal) -> embedding())).toMap
    paired(db, Some(profile), window) { pair =>
      pair.each(_.unit(unit => sources.take(60).foreach(unit.put)))
      pair.publish((id, ordinal) => vectors((id, ordinal)))
      // Ten heads that are not published, and five published sources with a newer head.
      pair.each(_.unit { unit =>
        sources.drop(60).foreach(unit.put)
        sources.take(5).foreach(s => unit.put(s.copy(version = "version-2", chunks = List(InputChunk("c0", "alpha beta newer", provenance)))))
      })
      val scopes = List(labels.toSet, Set("r:1"), Set("r:2", "r:3"))
      val asked = for {
        mode <- List(RetrievalMode.Semantic, RetrievalMode.Hybrid, RetrievalMode.Lexical)
        principals <- scopes
        text <- List("alpha", "beta gamma", "!!!")
        (filters, archived) <- List((Vector.empty[AttributeFilter], false), (Vector(AttributeFilter.Equal(field, AttributeValue("controlled"))), true))
        (offset, limit) <- List((0, 100), (3, 4))
      } yield query(mode).copy(principals = Principals.of(principals), text = text, filters = filters, includeArchived = archived, offset = offset, limit = limit)
      val wanted = embedding()
      var compared = 0
      asked.foreach { q =>
        val embedded = Option.when(q.mode != RetrievalMode.Lexical)(wanted)
        val (here, there) = (pair.mongo.read(_.search(q, embedded)), pair.memory.read(_.search(q, embedded)))
        assertEquals(told(here), told(there), q.toString)
        here.hits.zip(there.hits).foreach((mine, theirs) => assertEqualsDouble(mine.score, theirs.score, 1e-6, q.toString))
        compared += here.hits.size
      }
      // The comparison is of pages with hits: most of the 108 queries have a full window or a full page.
      assert(compared > 400, compared)
    }
  }

  database.test("sources of which one's key begins another's: equal sources are found, and their jobs claimed, in the order of their ids, and a hybrid query ranks their equal chunks in that order, then by their places in a source") { db =>
    // The key of "abc" is the beginning of the key of "abcя", whose next letter is a digit: before every separator but a space.
    val ids = List("abcя", "abc", "abd")
    val keys = ids.map(id => id -> Base64.getUrlEncoder.withoutPadding.encodeToString(id.getBytes(UTF_8))).toMap
    assertEquals((keys("abc"), keys("abcя")), ("YWJj", "YWJj0Y8"))
    val ordered = List("abc", "abcя", "abd")
    assertEquals(ids.sortBy(keys), ordered)
    paired(db, Some(ControlledFixtures.profile), CandidatePolicy.candidatesPerLeg) { pair =>
      val index = pair.mongo
      // Two chunks of the same words and the same vector in each source: every candidate is equal to every other.
      ids.foreach(id => index.put(source(id, "", Set("reader")).copy(chunks = List(InputChunk("z", "alpha", provenance), InputChunk("a", "alpha", provenance)))))
      val claims = Iterator.continually(index.claim()).takeWhile(_.nonEmpty).flatten.toList
      assertEquals(claims.map(_.sourceId), ordered)
      claims.foreach(claim => index.unit { unit => unit.accept(claim, 0, List(vector, vector)); unit.publish(claim) })
      ControlledFixtures.modes.foreach { mode =>
        val page = index.search(query(mode))
        assertEquals(page.hits.map(_.id), ordered, mode)
        // Of a source's equal chunks the first in the source's order is the hit, whatever its id.
        assertEquals(page.hits.map(_.chunk.id).distinct, List("z"), mode)
      }
      // The three first chunks are the nearest candidates, in the order of their sources; all six match the text, and
      // the candidates are ranked by words and by distance in the order of their sources, then of their places: the
      // candidate of place n has the rank n in both, and a source is found by its better candidate.
      val reciprocal = (rank: Int) => 1.0 / (CandidatePolicy.reciprocalRankConstant + rank)
      val hybrid = index.search(query(RetrievalMode.Hybrid))
      assertEquals(hybrid.total, 3L)
      hybrid.hits.zip(List(1, 3, 5)).foreach((hit, rank) => assertEqualsDouble(hit.score, 2 * reciprocal(rank), 1e-12, hit.id))
    }
  }
}
