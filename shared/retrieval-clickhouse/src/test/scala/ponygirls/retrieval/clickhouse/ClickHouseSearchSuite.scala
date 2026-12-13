package ponygirls.retrieval.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.time.Instant
import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingPreference}
import ponygirls.clickhouse.{Columns, Engines, OwnedServer, Row, ServerSuite, TestDatabase, WriteView}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.{Claiming, ControlledFixtures, IndexUnderTest}
import scala.util.Random

/** The search rules of this store, against the owned server: the shared word rule, its ranking held against the
  * in-memory index, which fuses by `Fusion.rank`, and the accounts' preference rows in both shapes an account adapter
  * may keep them in. The read-only ranking cases share a corpus; the other cases have a database each. */
final class ClickHouseSearchSuite extends ServerSuite {
  // The claims of this suite's cases are made in a unit of work of the caller, as before the store had a call of its own.
  private given Claiming = Claiming.InUnit
  import ControlledFixtures.{field, provenance, query, source, vector}

  /** The same index in memory and on ClickHouse, for cases that hold one against the other. */
  private final class Pair(val memory: IndexUnderTest, val clickhouse: IndexUnderTest) {
    def each(work: IndexUnderTest => Unit): Unit = { work(memory); work(clickhouse) }
    /** Embeds and publishes every due job of both with the vectors `vectors` gives its chunks, in one unit of work. */
    def publish(vectors: (String, Int) => List[Double]): Unit = each(_.unit { unit =>
      Iterator.continually(unit.claim(60, Instant.now())).takeWhile(_.nonEmpty).flatten.foreach { claim =>
        if (claim.chunks.nonEmpty) unit.accept(claim, 0, claim.chunks.indices.toList.map(vectors(claim.sourceId, _)))
        unit.publish(claim)
      }
    })
  }
  private def indexes(db: TestDatabase, profile: Option[RetrievalProfile], window: Int): Resource[IO, Pair] = {
    val namespace = "search"
    val adapter = new ClickHouseRetrieval(namespace, profile, window, None)
    Engines.engine(db, Engines.Units).evalTap(_.createTables(adapter.tables)).map { engine =>
      new Pair(new IndexUnderTest(RetrievalStore.memory(new MemoryRetrieval(namespace, profile, window, None, new MemoryRetrieval.Rows, () => Instant.now()))),
        new IndexUnderTest(adapter.units(engine)))
    }
  }
  private def paired[A](db: TestDatabase, profile: Option[RetrievalProfile], window: Int)(work: Pair => A): A =
    run(indexes(db, profile, window).use(pair => IO.blocking(work(pair))))
  /** What a page says beside the ids of its generations, which each store draws by itself. */
  private def told(page: RetrievalPage): (List[(String, String, InputChunk, Option[String], Option[String])], Long, CountScope, Option[Int], Long) =
    (page.hits.map(hit => (hit.id, hit.version, hit.chunk, hit.profile, hit.embeddingSpace)), page.total, page.countScope, page.rankingLimit, page.pending)

  store.test("shared lexical rule: whole words, English stems, phrases, disjunction and negation; exact occurrence credit") { db =>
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
      asked.foreach(text => assertEquals(found(pair.clickhouse, text), found(pair.memory, text), text))
    }
  }

  store.test("a 4,500-byte term and its negation compare the whole posting, including on a termless chunk") { db =>
    val word = "界" * 1500
    paired(db, None, CandidatePolicy.candidatesPerLeg) { pair =>
      val index = pair.clickhouse
      List("exact" -> word, "other" -> (word + "界"), "wordless" -> "!!!").foreach((id, text) => index.put(source(id, text, Set("reader"))))
      def hits(text: String) = index.search(query(RetrievalMode.Lexical).copy(text = text)).hits.map(h => h.id -> h.score).toMap
      assertEquals(hits(word), Map("exact" -> 1.0))
      assertEquals(hits("-" + word), Map("other" -> 0.0, "wordless" -> 0.0))
    }
  }

  store.test("the single-search row bound is inclusive, counts chunks before ranking, and refuses rather than returning a short page") { db =>
    paired(db, None, CandidatePolicy.candidatesPerLeg) { pair =>
      val index = pair.clickhouse
      val chunks = List.tabulate(RetrievalStatements.SearchRows)(i => InputChunk(s"c$i", "!!!", provenance))
      index.put(source("many", "", Set("reader")).copy(chunks = chunks))
      val q = query(RetrievalMode.Lexical).copy(text = "-needle", limit = 1)
      assertEquals(index.search(q).hits.map(_.chunk.id), List("c0"))
      index.put(source("one", "needle", Set("reader")))
      assertEquals(intercept[RetrievalError](index.search(q)).code, "unavailable")
      assertEquals(index.search(q.copy(text = "needle")).hits.map(_.id), List("one"))
    }
  }

  store.test("a single oversized search payload is refused, even for one hit") { db =>
    paired(db, None, CandidatePolicy.candidatesPerLeg) { pair =>
      val index = pair.clickhouse
      val chunk = InputChunk.withSegments("large", "!" * RetrievalStatements.SearchBytes.toInt, provenance, Vector("needle"))
      index.put(source("large", "", Set("reader")).copy(chunks = List(chunk)))
      assertEquals(intercept[RetrievalError](index.search(query(RetrievalMode.Lexical).copy(text = "needle"))).code, "unavailable")
      assertEquals(index.search(query(RetrievalMode.Lexical).copy(text = "other")).total, 0L)
    }
  }

  store.test("missing lexical identity on existing data refuses reads, writes and migration and names the rebuild") { db =>
    val index = new ClickHouseRetrieval("legacy", None, CandidatePolicy.candidatesPerLeg, None)
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(index.tables)).use { engine => IO.blocking {
      val store = new IndexUnderTest(index.units(engine))
      store.put(source("legacy", "needle", Set("reader")))
      engine.write(_.delete(Names.Rule, index.namespaceKey)).unsafeRunSync()
      val refused = List(intercept[RetrievalError](store.search(query(RetrievalMode.Lexical))),
        intercept[RetrievalError](store.put(source("new", "needle", Set("reader")))), intercept[RetrievalError](index.migrate(engine).unsafeRunSync()))
      assert(refused.forall(e => e.code == "config" && e.detail.contains("rebuild")))
    } })
  }

  store.test("a text of more words than the server's text function is documented to take in one call (64) is asked whole: by words and in a hybrid query, up to the longest text the port takes, as the in-memory index answers it") { db =>
    // 409 distinct words of four characters: 2044 characters, four below the port's bound.
    val vocabulary = Vector.tabulate(409)(i => f"w$i%03d")
    val longest = vocabulary.mkString(" ")
    assert(longest.length <= RetrievalUnit.MaxQueryLength && longest.length > RetrievalUnit.MaxQueryLength - 5)
    // The bound the server's function is documented with, whatever the adapter does about it.
    val calls = 64
    // What each source holds: every word; every word twice; all but the last; exactly one call's worth and one more; a
    // word of each call left out in turn, so that every call of a long text decides for some source.
    val held = List("all" -> vocabulary, "twice" -> (vocabulary ++ vocabulary), "but-last" -> vocabulary.dropRight(1), "one-call" -> vocabulary.take(calls),
      "one-call-and-one" -> vocabulary.take(calls + 1)) ++ (0 until vocabulary.size by calls).map(first => f"without-$first%03d" -> vocabulary.patch(first, Nil, 1))
    val texts = List(calls - 1, calls, calls + 1, 2 * calls, 2 * calls + 1, vocabulary.size).map(count => vocabulary.take(count).mkString(" ")) :+ vocabulary.reverse.mkString(" ")
    paired(db, Some(ControlledFixtures.profile), CandidatePolicy.candidatesPerLeg) { pair =>
      pair.each(_.unit(unit => held.foreach((id, words) => unit.put(source(id, words.mkString(" "), Set("reader"))))))
      val vectors = held.map(_._1).zipWithIndex.map((id, place) => id -> List(1.0, 0.01 * (place + 1), 0.0)).toMap
      pair.publish((id, _) => vectors(id))
      for (mode <- List(RetrievalMode.Lexical, RetrievalMode.Hybrid); text <- texts) {
        val q = query(mode).copy(text = text)
        val embedded = Option.when(mode != RetrievalMode.Lexical)(vector)
        val (here, there) = (pair.clickhouse.read(_.search(q, embedded)), pair.memory.read(_.search(q, embedded)))
        assertEquals(told(here), told(there), s"$mode ${text.take(24)} (${text.length} characters)")
        here.hits.zip(there.hits).foreach((mine, theirs) => assertEqualsDouble(mine.score, theirs.score, 1e-9, s"$mode ${text.length}"))
      }
      // The rule itself for the longest text: the sources that hold all 409 words, and no source that lacks one of any call.
      val found = pair.clickhouse.search(query(RetrievalMode.Lexical).copy(text = longest))
      assertEquals(found.hits.map(hit => hit.id -> hit.score), List("twice" -> 818.0, "all" -> 409.0))
      assertEquals(pair.clickhouse.search(query(RetrievalMode.Lexical).copy(text = vocabulary.take(calls + 1).mkString(" "))).hits.map(_.id).toSet,
        Set("all", "twice", "but-last", "one-call-and-one") ++ held.map(_._1).filter(id => id.startsWith("without-") && id != "without-000" && id != f"without-$calls%03d"))
    }
  }

  private final case class RankingCorpus(pair: Pair, scopes: List[Set[String]], wanted: List[Double])
  private var corpus = Option.empty[(RankingCorpus, IO[Unit])]

  private def rankingCorpus(db: TestDatabase): Resource[IO, RankingCorpus] = {
    val dimensions = 8
    val window = 12
    val profile = RetrievalProfile(EmbeddingSpace("controlled-differential", "immutable-v1", dimensions, false, "", "", "cosine"), "controlled-metadata-v1")
    val random = new Random(20261201L)
    val vocabulary = Vector("alpha", "beta", "gamma", "delta", "epsilon", "zeta", "eta", "theta")
    val labels = Vector("r:1", "r:2", "r:3")
    def words(): String = List.fill(3 + random.nextInt(6))(vocabulary(random.nextInt(vocabulary.size))).mkString(" ")
    def embedding(): List[Double] = List.fill(dimensions)(random.nextGaussian())
    val firstScope = Set(labels.head)
    val secondScope = labels.tail.toSet
    val controlled = ProjectionAttribute(field, AttributeValue("controlled"))
    val pendingHeads = 10
    val revisedHeads = 5
    // Ids of one length: their order, and the order of a source's chunks, is the same in both stores' ranking of equals.
    val sources = (0 until 70).map { i =>
      val audience = labels.filter(_ => random.nextInt(3) > 0).toSet
      source(f"s$i%02d", "", if (audience.isEmpty) Set(labels(i % 3)) else audience).copy(
        chunks = List.tabulate(1 + random.nextInt(3))(ordinal => InputChunk(s"c$ordinal", words(), provenance)),
        attributes = Vector(ProjectionAttribute(field, AttributeValue(if (i % 4 == 0) "other" else "controlled"))),
        archived = i % 11 == 0, expiresAt = Option.when(i % 13 == 0)(EpochSeconds(BigDecimal(1000 + i))))
    }
    val vectors = sources.flatMap(s => s.chunks.indices.map(ordinal => (s.id, ordinal) -> embedding())).toMap
    val candidates = sources.dropRight(pendingHeads)
    val revised = candidates.take(revisedHeads)
    val archived = candidates.find(s => s.archived && s.expiresAt.isEmpty).getOrElse(fail("no archived head to publish"))
    val exclusive = candidates.find(s => s.audience == firstScope && !s.archived && s.expiresAt.isEmpty)
      .getOrElse(fail("no head exclusive to the first scope"))
    val diverse = (revised :+ archived :+ exclusive).distinct
    // Overfill the window in each scope, even after filtering, without publishing all the generated sources.
    val overflow = candidates.filter(s => !diverse.contains(s) && !s.archived && s.expiresAt.isEmpty &&
      s.attributes.contains(controlled) && s.audience.exists(firstScope) && s.audience.exists(secondScope)).take(window + 1)
    assertEquals(overflow.size, window + 1)
    indexes(db, Some(profile), window).evalMap { pair => IO.blocking {
      pair.each(_.unit(_.putAll(diverse ++ overflow)))
      pair.publish((id, ordinal) => vectors((id, ordinal)))
      // Ten heads that are not published, and five published sources with a newer head.
      pair.each(_.unit { unit =>
        unit.putAll(sources.takeRight(pendingHeads) ++ revised.map(s => s.copy(version = "version-2", chunks = List(InputChunk("c0", "alpha beta newer", provenance)))))
      })
      RankingCorpus(pair, List(labels.toSet, firstScope, secondScope), embedding())
    } }
  }

  override def beforeAll(): Unit = {
    super.beforeAll()
    corpus = Some(run(Resource.fromAutoCloseable(IO.blocking(new TestDatabase(OwnedServer.required))).flatMap(rankingCorpus).allocated))
  }

  override def afterAll(): Unit = {
    try corpus.foreach((_, release) => run(release))
    finally super.afterAll()
  }

  private def compareRanking(corpus: RankingCorpus, mode: RetrievalMode): Int = {
    val asked = for {
      principals <- corpus.scopes
      text <- List("alpha", "beta gamma", "!!!")
      (filters, archived) <- List((Vector.empty[AttributeFilter], false), (Vector(AttributeFilter.Equal(field, AttributeValue("controlled"))), true))
      (offset, limit) <- List((0, 100), (3, 4))
    } yield query(mode).copy(principals = Principals.of(principals), text = text, filters = filters, includeArchived = archived, offset = offset, limit = limit)
    val embedded = Option.when(mode != RetrievalMode.Lexical)(corpus.wanted)
    // Nothing writes this corpus after setup; all pages of a mode can use one snapshot per store.
    def pages(index: IndexUnderTest): List[RetrievalPage] = index.read(view => asked.map(view.search(_, embedded)))
    val pair = corpus.pair
    asked.lazyZip(pages(pair.clickhouse)).lazyZip(pages(pair.memory)).map { (q, here, there) =>
      assertEquals(told(here), told(there), q.toString)
      here.hits.zip(there.hits).foreach((mine, theirs) => assertEqualsDouble(mine.score, theirs.score, 1e-6, q.toString))
      here.hits.size
    }.sum
  }

  // Each mode keeps its share of the 400-hit floor, so no mode can compare only empty pages.
  List(RetrievalMode.Semantic -> 115, RetrievalMode.Hybrid -> 150, RetrievalMode.Lexical -> 135).foreach { (mode, minimum) =>
    test(s"$mode ranks a corpus as the in-memory index ranks it: hits, totals, pending and scores, under scopes, windows and pages") {
      val compared = run(IO.blocking(compareRanking(corpus.getOrElse(fail("ranking corpus did not open"))._1, mode)))
      assert(compared > minimum, s"$mode compared $compared hits, expected more than $minimum")
    }
  }

  /** The stand-in of an account adapter that keeps a preference row as a JSON body: the account's choice, an
    * administrator's override and the epoch, each `null` or absent when it is not set. */
  private object JsonPreferences {
    val Kind = "test.account-preference"
    // Not ASCII: the index cuts an account's key out of a row's key on the server, which counts bytes.
    val Prefix = "préférence/индекс/"
    def rows(policy: IndexingPolicy): PreferenceRows = PreferenceRows(Kind, Prefix, Names.digest,
      "coalesce(JSONExtract(body, 'override', 'Nullable(UInt8)'), JSONExtract(body, 'choice', 'Nullable(UInt8)'))", "JSONExtractInt(body, 'epoch')", policy.defaultEnabled)
    private def read(body: Json): IndexingPreference = {
      def choice(name: String): IndexingChoice = IndexingChoice.values.find(_.setting == body.hcursor.get[Option[Boolean]](name).toOption.flatten).get
      IndexingPreference(choice("choice"), choice("override"), body.hcursor.get[Long]("epoch").toOption.get)
    }
    def change(view: WriteView, policy: IndexingPolicy, owner: String)(select: IndexingPreference => IndexingPreference): Unit = {
      val key = Prefix + Names.digest(owner)
      val before = view.get(Kind, key).fold(IndexingPreference.inherited)(row => read(io.circe.parser.parse(row.body).toOption.get))
      val requested = select(before)
      if (before != requested) {
        val next = requested.copy(epoch = if (before.enabled(policy) == requested.enabled(policy)) before.epoch else before.epoch + 1)
        def flag(value: IndexingChoice): Json = value.setting.fold(Json.Null)(Json.fromBoolean)
        view.put(Row(Kind, key, Json.obj("choice" -> flag(next.choice), "override" -> flag(next.overrideChoice), "epoch" -> Json.fromLong(next.epoch)).noSpaces, Columns.empty))
      }
    }
  }

  /** Account control over preference rows of one shape: `rows` tells the index where they are, `choose` and `overrule`
    * write them as the account adapter would. */
  private def controlled(db: TestDatabase, rows: IndexingPolicy => PreferenceRows, choose: (WriteView, IndexingPolicy, String, IndexingChoice) => Unit,
    overrule: Option[(WriteView, IndexingPolicy, String, IndexingChoice) => Unit]): Unit = {
    val allowing = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
    val refusing = allowing.copy(defaultEnabled = false)
    val profile = ControlledFixtures.profile
    val (author, editor) = ("account\u0000/α", "account/editor")
    def projected(id: String, version: String, text: String, owners: Set[String]): SourceProjection = source(id, text, Set("reader")).copy(version = version, owners = owners)
    val open = new ClickHouseRetrieval("preferences", Some(profile), CandidatePolicy.candidatesPerLeg, Some(rows(allowing)))
    val closed = new ClickHouseRetrieval("preferences-default-off", Some(profile), CandidatePolicy.candidatesPerLeg, Some(rows(refusing)))
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(open.tables)).use { engine =>
      IO.blocking {
        val (index, strict) = (new IndexUnderTest(open.units(engine)), new IndexUnderTest(closed.units(engine)))
        def set(policy: IndexingPolicy, owner: String, choice: IndexingChoice): Unit = engine.write(choose(_, policy, owner, choice)).unsafeRunSync()
        def found(store: IndexUnderTest, mode: RetrievalMode): (List[(String, String)], Long) = {
          val page = store.search(query(mode))
          (page.hits.map(hit => (hit.id, hit.version)), page.pending)
        }
        def physical(table: String, text: String): Long = db.rows(s"SELECT count() AS rows FROM $table WHERE position(body, '$text') > 0").head.whole("rows")
        // An account without a row has the service's default: allowed here.
        index.put(projected("item", "version-1", "alpha first", Set(author)))
        index.publishAll()
        ControlledFixtures.modes.foreach(mode => assertEquals(found(index, mode), (List("item" -> "version-1"), 0L), mode))
        // Its own row refuses: hidden in every mode, counted nowhere, and a new head is parked: no row of the table the text index is over.
        set(allowing, author, IndexingChoice.Disable)
        ControlledFixtures.modes.foreach(mode => assertEquals(found(index, mode), (Nil, 0L), mode))
        index.put(projected("item", "version-2", "alpha second", Set(author)))
        assertEquals(index.claim(), None)
        assertEquals((physical(Names.Chunks.name, "second"), physical(Names.Parked.name, "second")), (0L, 1L))
        // It allows again: the parked head is found by its words where it lies, its job is due, and its publication makes it indexed.
        set(allowing, author, IndexingChoice.Enable)
        assertEquals(found(index, RetrievalMode.Lexical), (List("item" -> "version-2"), 0L))
        assertEquals(found(index, RetrievalMode.Semantic), (List("item" -> "version-1"), 1L))
        assertEquals(physical(Names.Chunks.name, "second"), 0L)
        val claim = index.claim().get
        // A change of the preference, even back, ends the claim: its fence is the sum of the owners' epochs.
        set(allowing, author, IndexingChoice.Disable)
        set(allowing, author, IndexingChoice.Enable)
        assertEquals(intercept[RetrievalError](index.unit(_.accept(claim, 0, List(vector)))).code, "stale-claim")
        index.publishAll()
        assertEquals(found(index, RetrievalMode.Semantic), (List("item" -> "version-2"), 0L))
        assertEquals(physical(Names.Chunks.name, "second"), 1L)
        // Every owner of a source decides: a second owner who refuses hides it.
        index.put(projected("shared", "version-1", "alpha shared", Set(author, editor)))
        set(allowing, editor, IndexingChoice.Disable)
        assertEquals(found(index, RetrievalMode.Lexical), (List("item" -> "version-2"), 0L))
        // Where the service's default refuses, only an account whose own row allows is indexed.
        strict.put(projected("cold", "version-1", "alpha cold", Set("account/quiet")))
        assertEquals((found(strict, RetrievalMode.Lexical), strict.claim()), ((Nil, 0L), None))
        set(refusing, "account/quiet", IndexingChoice.Enable)
        assertEquals(found(strict, RetrievalMode.Lexical), (List("cold" -> "version-1"), 0L))
        assertEquals(strict.claim().map(_.sourceId), Some("cold"))
        // An administrator's override is before the account's own choice, in either direction.
        overrule.foreach { write =>
          def overruled(policy: IndexingPolicy, owner: String, choice: IndexingChoice): Unit = engine.write(write(_, policy, owner, choice)).unsafeRunSync()
          overruled(allowing, author, IndexingChoice.Disable)
          assertEquals(found(index, RetrievalMode.Semantic), (Nil, 0L))
          overruled(allowing, author, IndexingChoice.Inherit)
          assertEquals(found(index, RetrievalMode.Semantic), (List("item" -> "version-2"), 0L))
          overruled(allowing, editor, IndexingChoice.Enable)
          assertEquals(found(index, RetrievalMode.Lexical)._1.toSet, Set("item" -> "version-2", "shared" -> "version-1"))
        }
      }
    })
  }

  store.test("account control over preference rows that keep choice and epoch in typed columns: opt-out hides and parks, opt-in finds the parked head and makes its job due, a change fences a claim, the default decides for an account without a row") { db =>
    controlled(db, TestPreferences.rows, TestPreferences.choose, None)
  }
  store.test("the same over preference rows that keep choice, override and epoch in a JSON body, read by expressions over the body; an override is before the account's choice") { db =>
    controlled(db, JsonPreferences.rows, (view, policy, owner, choice) => JsonPreferences.change(view, policy, owner)(_.copy(choice = choice)),
      Some((view, policy, owner, choice) => JsonPreferences.change(view, policy, owner)(_.copy(overrideChoice = choice))))
  }
}
