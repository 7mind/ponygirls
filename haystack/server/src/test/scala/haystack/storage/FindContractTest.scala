package haystack.storage

import cats.effect.IO
import cats.syntax.all.*
import haystack.domain.*
import haystack.query.*
import haystack.retrieval.{HaystackRetrieval, ProjectionPolicy}
import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingService}
import ponygirls.retrieval.*
import TestSupport.*

/** Blackbox-GoodCommunication: one page of the unified search through the items' port (`ItemRepository.find`), on each
  * storage: records committed through the port, published by the production worker over an embedding client that
  * answers scripted vectors by text. No model and no network.
  *
  * The vectors have four dimensions. A title lies in the plane of the first two, at the angle its record states from
  * the query vector `Rollback`; a description in the plane of the last two, at its angle from `Lock`; every other text
  * (a tag) is at distance 1 from both. So a record's distance to `Rollback` is its title's, its distance to `Lock`
  * its description's, and no two records are equally near to either: the angles of a corpus differ by 0.1 rad, which
  * is at least 0.005 of cosine distance, above what the stores' precisions tell apart differently. */
abstract class FindContract(adapter: StorageAdapter) extends ContractSuite {
  protected def check(name: String)(body: => Any)(implicit location: munit.Location): Unit = test(name + " [" + adapter.label + "]")(body)
  protected val space: EmbeddingSpace = EmbeddingSpace("synthetic-fixture", "v1", 4, false, "", "", "cosine")
  protected val policy: ProjectionPolicy = ProjectionPolicy("find-contract", true, Vector.empty, 4096)
  protected val profile: Option[RetrievalProfile] = Some(RetrievalProfile(space, policy.id))
  protected val Rollback: List[Double] = List(1.0, 0.0, 0.0, 0.0)
  protected val Lock: List[Double] = List(0.0, 0.0, 1.0, 0.0)
  private val Apart = List(0.0, 1.0, 0.0, 0.0)
  /** Three nearest, read in pages of two. */
  protected val Small: FindBounds = FindBounds(3, 2, 2)
  protected val ByKey: SearchSort = SearchSort("key", "asc")

  /** A record of a corpus. `title` and `lock`: the angles, in radians, of its title from `Rollback` and of its
    * description from `Lock`. */
  protected final case class Record(key: String, docType: String, status: String, title: String, rollback: Double, lock: Double, tags: Vector[String], author: Principal,
    fields: String = "{}", links: String = "[]") {
    val item: String = key.substring(key.indexOf(':') + 1)
    val description: String = s"Notes kept under $item."
    def document: String = s"""{"title":"$title","description":"$description","fields":$fields,"type":"$docType","status":"$status","importance":"low","human-attention":"cleared","links":$links,"tags":[${tags.map("\"" + _ + "\"").mkString(",")}]}"""
  }
  /** The angle of the record that is `rank`th nearest of its corpus. */
  protected def nearness(rank: Int): Double = 0.1 * rank
  protected def embedding(records: Vector[Record]): EmbeddingClient = {
    val known = records.flatMap(record => Vector(record.title -> List(math.cos(record.rollback), math.sin(record.rollback), 0.0, 0.0),
      record.description -> List(0.0, 0.0, math.cos(record.lock), math.sin(record.lock)))).toMap
    new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(known.getOrElse(_, Apart)))
      def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("the port embeds no query"))
    }
  }
  /** Publishes everything that is due, with the production worker. */
  protected def publish(storage: HaystackStorage, records: Vector[Record]): IO[Unit] =
    new HaystackRetrieval(policy, profile, storage.index, storage.background, Some(embedding(records)), 4).worker(_ => IO.unit).get.once.iterateWhile(identity).void
  /** The commit of `record` as its first revision, at the instant of its place. */
  protected def commit(storage: HaystackStorage, record: Record, second: Int): IO[Unit] =
    storage.items.commit(op(record.key, 0L, record.document), record.author, Now.plusSeconds(second.toLong)).void
  /** A started storage of `store` holding `records`, committed one a second from `Now` on, in their order. */
  protected def started(store: StoreUnderTest, records: Vector[Record], profile: Option[RetrievalProfile], indexing: IndexingPolicy): IO[HaystackStorage] = for {
    storage <- IO(store.open(policy, profile, indexing))
    _ <- storage.migrate(Activity)
    _ <- storage.initializeProjection
    _ <- records.zipWithIndex.traverse_((record, index) => commit(storage, record, index + 1))
  } yield storage
  protected def loaded(store: StoreUnderTest, records: Vector[Record]): IO[HaystackStorage] =
    started(store, records, profile, IndexingPolicy.defaults).flatTap(publish(_, records))

  /** The query vector of a search text, by its embedding text: `Lock` for a text about flakes or nix, else `Rollback`. */
  protected def topic(text: String): List[Double] = if (Vector("flake", "nix").exists(text.toLowerCase(java.util.Locale.ROOT).contains)) Lock else Rollback
  /** The input the service builds for `query`: the directive's mode or `mode`, for a query with search text; relevance
    * order for such a query unless `order` says otherwise. */
  protected def input(query: String, mode: RetrievalMode = RetrievalMode.Hybrid, order: Option[FindOrder] = None, after: Option[FindPosition] = None, limit: Int = 100,
    evidence: Boolean = false, bounds: FindBounds = Small): FindInput = {
    val parsed = Parser.parseUnified(query)
    val plan = FindPlan.of(query, parsed)
    val answering = Option.when(plan.texts.nonEmpty)(parsed.directive.fold(mode)(_.mode))
    val vectors = if (answering.exists(_ != RetrievalMode.Lexical)) plan.texts.map(text => text.number -> topic(text.embeddingText)).toMap else Map.empty[Int, List[Double]]
    FindInput(plan, answering, vectors, order.getOrElse(FindOrder.of(ByKey, preferRelevance = true, plan.texts.nonEmpty)), after, limit, evidence, Later, bounds)
  }
  protected def keys(page: FindPage): Vector[String] = page.rows.map(row => row.summary.project + ":" + row.summary.item)
  protected def scores(page: FindPage): Vector[String] = page.rows.map(row => row.score.fold("none")(Score.text))
  protected def scored(page: FindPage): Vector[(String, String)] = keys(page).zip(scores(page))
  protected def sum(ranks: Int*): String = Score.text(Score.sum(ranks.map(Score.contribution)))
  /** Every page of `first`'s answer, each continued after the last row of the one before. */
  protected def pages(items: ItemRepository, first: FindInput): IO[Vector[FindPage]] = items.find(first).flatMap { page =>
    if (page.more) pages(items, first.copy(after = Some(page.rows.last.position(first.order)))).map(page +: _) else IO.pure(Vector(page))
  }

  private val corpus = Vector(
    Record("p:alpha", "decision", "actual", "Rollback runbook for a failed deploy", nearness(2), nearness(9), Vector("ops"), Alice, fields = """{"severity":3}"""),
    Record("p:bravo", "decision", "actual", "Staging hosts and their owners", nearness(1), nearness(8), Vector("ops"), Alice),
    Record("p:charlie", "fact", "actual", "How we roll back the staging host", nearness(5), nearness(7), Vector.empty, Bot, fields = """{"severity":2}"""),
    Record("p:delta", "decision", "actual", "Draft of the deploy policy", nearness(4), nearness(6), Vector.empty, Alice),
    Record("p:echo", "decision", "actual", "Deploy rollback checklist", nearness(9), nearness(5), Vector("nix"), Bot, links = """[["depends-on","p:alpha"]]"""),
    Record("p:foxtrot", "fact", "actual", "Nix flake lock update", nearness(8), nearness(1), Vector("nix"), Alice),
    Record("p:golf", "todo", "actual", "Flake inputs", nearness(7), nearness(2), Vector("nix"), Bot, fields = """{"severity":1}""", links = """[["see-also","p:foxtrot"]]"""),
    Record("p:hotel", "decision", "archived", "Old deploy rollback", nearness(3), nearness(3), Vector("ops"), Alice),
    Record("p:india", "fact", "actual", "Deploy and rollback both: the flake lock story", nearness(6), nearness(4), Vector("nix"), Bot, fields = """{"severity":5}""", links = """[["see-also","p:foxtrot"]]"""),
    Record("q:juliet", "decision", "actual", "Deploy rollback elsewhere", nearness(10), nearness(10), Vector.empty, Alice))
  /** One store for the cases that only read: `corpus`, all of it published. */
  private val shared = new Fixture[HaystackStorage]("the corpus, published") {
    private var allocated = Option.empty[(HaystackStorage, IO[Unit])]
    def apply(): HaystackStorage = allocated.fold(fail("the store was not started"))(_._1)
    override def beforeAll(): Unit = allocated = Some(run(adapter.store.evalMap(loaded(_, corpus)).allocated))
    override def afterAll(): Unit = allocated.foreach(held => run(held._2))
  }
  override def munitFixtures = List(shared)
  private def find(query: String, mode: RetrievalMode = RetrievalMode.Hybrid, order: Option[FindOrder] = None, limit: Int = 100, evidence: Boolean = false): FindPage =
    run(shared().items.find(input(query, mode, order, None, limit, evidence)))
  private val TwoTexts = "(rollback deploy) OR \"flake lock\""
  private val TwoTextsOrder = Vector("p:india" -> sum(1, 1, 3), "p:foxtrot" -> sum(1, 1), "p:alpha" -> sum(1, 2), "q:juliet" -> sum(1), "p:echo" -> sum(1), "p:bravo" -> sum(1),
    "p:golf" -> sum(2), "p:delta" -> sum(3))

  check("K1: a query without search text has the rows and pages of search, no total, no score, and reads no nearest set") {
    for (sort <- Vector(ByKey, SearchSort("modified-at", "desc"), SearchSort("title", "asc")); limit <- Vector(1, 2, 100)) {
      val first = input("type:decision", order = Some(FindOrder.Column(sort)), limit = limit)
      assertEquals(first.mode, None)
      def searched(cursor: Option[String]): IO[Vector[Vector[SearchSummary]]] = shared().items.search(SearchInput("type:decision", None, limit, cursor, sort)).flatMap { page =>
        if (page.cursor.nonEmpty) searched(page.cursor).map(page.items +: _) else IO.pure(Vector(page.items))
      }
      val found = run(pages(shared().items, first))
      assertEquals(found.map(_.rows.map(_.summary)), run(searched(None)), s"$sort $limit")
      assertEquals(found.map(page => (page.total, page.pending, page.rows.flatMap(_.score), page.rows.flatMap(_.evidence))).distinct, Vector((None, 0L, Vector.empty, Vector.empty)))
    }
    assertEquals(keys(find("type:decision")), Vector("p:alpha", "p:bravo", "p:delta", "p:echo", "q:juliet"))
    assertEquals(keys(find("mode:semantic type:decision")), Vector("p:alpha", "p:bravo", "p:delta", "p:echo", "q:juliet"))
  }
  check("K2: in lexical mode the rows are those of search for the same query without the directive") {
    val searched = run(shared().items.search(SearchInput("tag:nix \"flake lock\"", None, 100, None, ByKey)))
    val found = find("mode:lexical tag:nix \"flake lock\"", order = Some(FindOrder.Column(ByKey)))
    assertEquals(found.rows.map(_.summary), searched.items)
    assertEquals((keys(found), found.pending, found.total), (Vector("p:foxtrot", "p:india"), 0L, None))
    for (query <- Vector("deploy", "rollback OR \"flake lock\"", "deploy -draft archived:all", "NOT deploy", "\"roll back\" modified-by:bot"); sort <- Vector(ByKey, SearchSort("modified-at", "desc")))
      assertEquals(find(query, RetrievalMode.Lexical, Some(FindOrder.Column(sort))).rows.map(_.summary), run(shared().items.search(SearchInput(query, None, 100, None, sort))).items, query)
  }
  check("K3: in semantic mode the rows are exactly the nearest set, in its order") {
    val found = find("mode:semantic how do we roll back")
    assertEquals(scored(found), Vector("p:bravo" -> sum(1), "p:alpha" -> sum(2), "p:delta" -> sum(3)))
    assertEquals((found.total, found.more, found.pending), (Some(3L), false, 0L))
    assertEquals(sum(3), "0.015873015873015873015873015873")
  }
  check("K4: in hybrid mode a filtered text selects the records with its words and the records of its nearest set, and no record outside the filter") {
    val found = find("type:decision deploy rollback")
    assertEquals(scored(found), Vector("p:alpha" -> sum(1, 2), "q:juliet" -> sum(1), "p:echo" -> sum(1), "p:bravo" -> sum(1), "p:delta" -> sum(3)))
    assertEquals(found.total, Some(5L))
    assertEquals(found.rows.map(_.summary.docType).distinct, Vector("decision"))
  }
  check("K5: a negated atom excludes its records, and a nearer record with the word takes no place in the nearest set") {
    val found = find("deploy -draft")
    assertEquals(scored(found), Vector("p:alpha" -> sum(1, 2), "q:juliet" -> sum(1), "p:india" -> sum(1), "p:echo" -> sum(1), "p:bravo" -> sum(1), "p:charlie" -> sum(3)))
    assert(!keys(find("mode:semantic deploy -draft")).contains("p:delta"))
    assertEquals(keys(find("mode:semantic deploy -draft")), Vector("p:bravo", "p:alpha", "p:charlie"))
  }
  check("K6: two search texts have a nearest set each, and a record of both scores higher") {
    val found = find(TwoTexts)
    assertEquals(scored(found), TwoTextsOrder)
    assertEquals((found.total, found.pending), (Some(8L), 0L))
    assertEquals(scores(found).take(3), Vector("0.048659901118917512360135310955", "0.032786885245901639344262295082", "0.032522474881015335801163405606"))
    assertEquals(scored(find(TwoTexts, RetrievalMode.Semantic)), Vector("p:foxtrot" -> sum(1), "p:bravo" -> sum(1), "p:golf" -> sum(2), "p:alpha" -> sum(2), "p:india" -> sum(3), "p:delta" -> sum(3)))
  }
  check("K7: the nearest set is the nearest three that pass the context, read over several pages, and the other records match by their words only") {
    val found = find("deploy created-by:bot")
    assertEquals(scored(found), Vector("p:india" -> sum(1, 2), "p:echo" -> sum(1), "p:charlie" -> sum(1), "p:golf" -> sum(3)))
    assertEquals(keys(find("mode:semantic deploy created-by:bot")), Vector("p:charlie", "p:india", "p:golf"))
  }
  check("K8: context members the index cannot filter narrow the nearest set: a tag, a date, an author, a link, a field, an OR of predicates") {
    def nearest(context: String): Vector[String] = keys(find(s"mode:semantic rollback $context"))
    assertEquals(nearest("tag:nix"), Vector("p:india", "p:golf", "p:foxtrot"))
    assertEquals(nearest("created-at < \"2026-10-07T18:00:04Z\""), Vector("p:bravo", "p:alpha", "p:charlie"))
    assertEquals(nearest("modified-by:bot"), Vector("p:charlie", "p:india", "p:golf"))
    assertEquals(nearest("linked-to:\"p:foxtrot\""), Vector("p:india", "p:golf"))
    assertEquals(nearest("linked-from:\"p:echo\""), Vector("p:alpha"))
    assertEquals(nearest("link:[\"see-also\",\"p:foxtrot\"] NOT type:todo"), Vector("p:india"))
    assertEquals(nearest("field[\"/severity\"] >= 2"), Vector("p:alpha", "p:charlie", "p:india"))
    assertEquals(nearest("(tag:ops OR type:todo)"), Vector("p:bravo", "p:alpha", "p:golf"))
  }
  check("K9: relevance order is by score, then newest, then key; every row carries its score's text; total is the whole selection on every page") {
    val all = run(pages(shared().items, input(TwoTexts, limit = 1)))
    assertEquals(all.flatMap(scored), TwoTextsOrder)
    assertEquals(all.map(page => (page.rows.length, page.total)).distinct, Vector((1, Some(8L))))
    assertEquals(all.map(_.more), Vector.fill(7)(true) :+ false)
    val three = run(pages(shared().items, input(TwoTexts, limit = 3)))
    assertEquals((three.map(_.rows.length), three.flatMap(scored)), (Vector(3, 3, 2), TwoTextsOrder))
  }
  check("K9: a lexical query of 62 alternatives scores its records above 1, and its traversal with limit 1 meets every record once") {
    val query = "mode:lexical (" + Vector.fill(62)("deploy").mkString(" OR ") + ")"
    val all = run(pages(shared().items, input(query, limit = 1)))
    assertEquals(all.flatMap(scored), Vector("q:juliet", "p:india", "p:echo", "p:delta", "p:alpha").map(_ -> "1.016393442622950819672131147542"))
    assertEquals(all.map(_.total).distinct, Vector(Some(5L)))
  }
  check("K9: records of equal score and equal time come in the order of their keys' UTF-8 bytes, project and then item, and are traversed with limit 1") {
    // U+FF5E is before U+1F600 by UTF-8 bytes and after it by UTF-16 code units.
    val (tilde, face) = ("\uff5e", "\ud83d\ude00")
    val ordered = Vector(ItemKey("p", "z"), ItemKey("p", tilde), ItemKey("p", face), ItemKey(tilde, "b"), ItemKey(face, "a"))
    run(adapter.store.use { store => for {
      storage <- IO(store.open(policy, None, IndexingPolicy.defaults))
      _ <- storage.migrate(Activity)
      _ <- storage.initializeProjection
      _ <- ordered.reverse.traverse_(key => storage.items.commit(op(key.qualified, 0L, doc("deploy")), Alice, Now))
      all <- pages(storage.items, input("mode:lexical deploy", limit = 1))
      once <- storage.items.find(input("mode:lexical deploy"))
    } yield {
      assertEquals(all.flatMap(_.rows.map(row => ItemKey(row.summary.project, row.summary.item))), ordered)
      assertEquals(all.flatMap(scores).distinct, Vector(sum(1)))
      assertEquals(once.rows.map(row => ItemKey(row.summary.project, row.summary.item)), ordered)
    } })
  }
  check("K10: a text query in column order has the order and the pages of search, no score and no total") {
    val byTitle = FindOrder.Column(SearchSort("title", "asc"))
    val all = run(pages(shared().items, input(TwoTexts, order = Some(byTitle), limit = 3)))
    assertEquals(all.map(keys), Vector(Vector("p:india", "p:echo", "q:juliet"), Vector("p:delta", "p:golf", "p:foxtrot"), Vector("p:alpha", "p:bravo")))
    assertEquals(all.map(page => (page.total, page.rows.flatMap(_.score))).distinct, Vector((None, Vector.empty)))
    assertEquals(keys(find(TwoTexts, order = Some(FindOrder.Column(SearchSort("modified-at", "desc"))))),
      Vector("q:juliet", "p:india", "p:golf", "p:foxtrot", "p:echo", "p:delta", "p:bravo", "p:alpha"))
    assertEquals(keys(find(TwoTexts, order = Some(FindOrder.Column(SearchSort("type", "asc"))))),
      Vector("p:alpha", "p:bravo", "p:delta", "p:echo", "q:juliet", "p:foxtrot", "p:india", "p:golf"))
  }
  check("K12: the archive default and each archive selector, in every mode") {
    def selected(query: String, mode: RetrievalMode): Vector[String] = keys(find(query, mode)).sorted
    val words = Vector("p:alpha", "p:echo", "p:india", "q:juliet")
    val expected = Vector(
      "rollback" -> (words, Vector("p:alpha", "p:bravo", "p:delta")),
      "rollback archived:false" -> (words, Vector("p:alpha", "p:bravo", "p:delta")),
      "rollback NOT status:archived" -> (words, Vector("p:alpha", "p:bravo", "p:delta")),
      "rollback archived:all" -> (words :+ "p:hotel", Vector("p:alpha", "p:bravo", "p:hotel")),
      "rollback archived:true" -> (Vector("p:hotel"), Vector("p:hotel")),
      "rollback status:archived" -> (Vector("p:hotel"), Vector("p:hotel")))
    for ((query, (byWords, byMeaning)) <- expected) {
      assertEquals(selected(query, RetrievalMode.Lexical), byWords.sorted, query)
      assertEquals(selected(query, RetrievalMode.Semantic), byMeaning.sorted, query)
      assertEquals(selected(query, RetrievalMode.Hybrid), (byWords ++ byMeaning).distinct.sorted, query)
    }
  }
  check("K14: with evidence a page carries each record's description and its Words and Meaning entries, as the kernel computes them for the same records") {
    val asked = input(TwoTexts, evidence = true)
    val found = run(shared().items.find(asked))
    val entries = keys(found).zip(found.rows.map(_.evidence)).toMap
    assertEquals(entries("p:india"), Vector(
      Evidence(EvidenceKind.Words, "title", "/title", 1L, "Deploy and rollback both: the flake lock story", false, false, Vector(Mark(0, 6), Mark(11, 19))),
      Evidence(EvidenceKind.Meaning, "description", "/description", 1L, "Notes kept under india.", false, false, Vector.empty)))
    assertEquals(entries("p:foxtrot"), Vector(
      Evidence(EvidenceKind.Words, "title", "/title", 1L, "Nix flake lock update", false, false, Vector(Mark(4, 9), Mark(10, 14))),
      Evidence(EvidenceKind.Meaning, "description", "/description", 1L, "Notes kept under foxtrot.", false, false, Vector.empty)))
    assertEquals(entries("p:bravo"), Vector(Evidence(EvidenceKind.Meaning, "title", "/title", 1L, "Staging hosts and their owners", false, false, Vector.empty)))
    assertEquals(entries("p:echo"), Vector(Evidence(EvidenceKind.Words, "title", "/title", 1L, "Deploy rollback checklist", false, false, Vector(Mark(0, 6), Mark(7, 15)))))
    assertEquals(found.rows.map(_.description), keys(found).map(key => Some(DescriptionStart(s"Notes kept under ${key.drop(2)}.", false))))
    val reference = run(shared().items.allCurrent().flatMap(items => shared().index.read(view => FindKernel.answer(items, asked, Some(view), _ => true))))
    assertEquals(found, reference)
    val plain = find(TwoTexts)
    assertEquals((plain.rows.flatMap(_.description), plain.rows.flatMap(_.evidence)), (Vector.empty, Vector.empty))
    assertEquals(plain.rows.map(row => (row.summary, row.score)), found.rows.map(row => (row.summary, row.score)))
    val browsed = run(shared().items.find(input("type:todo", evidence = true)))
    assertEquals(browsed.rows.map(row => (row.description, row.evidence)), Vector((Some(DescriptionStart("Notes kept under golf.", false)), Vector.empty)))
  }
  check("K14: the beginning of a description has at most Evidence.Chars code units, stops before a surrogate pair it would split, and says whether the description goes on") {
    val face = "\ud83d\ude00"
    // By key, each with what is shown of it.
    val described = Vector(
      ("p:exact", "d" * Evidence.Chars, DescriptionStart("d" * Evidence.Chars, false)),
      ("p:longer", "d" * (Evidence.Chars + 1), DescriptionStart("d" * Evidence.Chars, true)),
      ("p:pair-across", "d" * (Evidence.Chars - 1) + face, DescriptionStart("d" * (Evidence.Chars - 1), true)),
      ("p:pair-inside", "d" * (Evidence.Chars - 2) + face, DescriptionStart("d" * (Evidence.Chars - 2) + face, false)))
    def document(description: String): String =
      s"""{"title":"deploy","description":"$description","fields":{},"type":"fact","status":"actual","importance":"low","human-attention":"cleared","links":[]}"""
    run(adapter.store.use { store => for {
      storage <- IO(store.open(policy, None, IndexingPolicy.defaults))
      _ <- storage.migrate(Activity)
      _ <- storage.initializeProjection
      _ <- described.traverse_((key, description, _) => storage.items.commit(op(key, 0L, document(description)), Alice, Now))
      found <- Vector("", "mode:lexical deploy").traverse(query => storage.items.find(input(query, evidence = true)))
    } yield assertEquals(found.map(page => keys(page).zip(page.rows.map(_.description))), Vector.fill(2)(described.map((key, _, shown) => key -> Some(shown)))) })
  }
  check("K16: a search text without context takes its nearest set among all records, and a record that matches no search text scores zero") {
    val found = find("deploy OR archived:all")
    assertEquals(scored(found), Vector("p:alpha" -> sum(1, 2), "p:hotel" -> sum(1, 3), "q:juliet" -> sum(1), "p:india" -> sum(1), "p:echo" -> sum(1), "p:delta" -> sum(1), "p:bravo" -> sum(1),
      "p:golf" -> sum(), "p:foxtrot" -> sum(), "p:charlie" -> sum()))
    assertEquals((found.total, sum()), (Some(10L), "0.000000000000000000000000000000"))
    val all = run(pages(shared().items, input("deploy OR archived:all", limit = 1)))
    assertEquals((all.flatMap(scored), all.map(_.total).distinct), (scored(found), Vector(Some(10L))))
  }

  private val harbour = Record("p:harbour", "fact", "actual", "Harbour notes", nearness(1), nearness(1), Vector.empty, Alice)
  check("K11: an account that disallows indexing is found by an attribute and by key, not by its words; by meaning as its publication's accounts allow, with the earlier revision") {
    val indexing = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
    val revised = harbour.copy(title = "Harbour notes revised")
    run(adapter.store.use { store =>
      def choose(storage: HaystackStorage, user: String, choice: IndexingChoice): IO[Unit] = storage.accounts.transaction { accounts =>
        accounts.indexing(IndexingService.Haystack, indexing).setChoice(user, choice)
        ()
      }
      def found(storage: HaystackStorage, query: String): IO[FindPage] = storage.items.find(input(query, evidence = true))
      for {
        storage <- started(store, Vector(harbour), profile, indexing)
        _ <- publish(storage, Vector(harbour))
        before <- Vector("mode:lexical harbour", "mode:semantic harbour").traverse(found(storage, _))
        _ = assertEquals(before.map(keys), Vector.fill(2)(Vector("p:harbour")))
        _ <- choose(storage, Bot.userId, IndexingChoice.Disable)
        _ <- storage.items.commit(op("p:harbour", 1L, revised.document), Bot, Now.plusSeconds(60))
        _ <- publish(storage, Vector(harbour, revised))
        byWords <- found(storage, "mode:lexical harbour")
        byAttribute <- found(storage, "type:fact")
        byKey <- found(storage, "id:\"p:harbour\"")
        byMeaning <- found(storage, "mode:semantic harbour")
        byEither <- found(storage, "harbour")
        negated <- found(storage, "mode:lexical NOT harbour")
        // Now the creator alone disallows: the author of the current revision allows again.
        _ <- choose(storage, Bot.userId, IndexingChoice.Inherit)
        _ <- choose(storage, Alice.userId, IndexingChoice.Disable)
        byCreator <- found(storage, "mode:lexical harbour")
        hidden <- found(storage, "mode:semantic harbour")
        _ <- choose(storage, Alice.userId, IndexingChoice.Inherit)
        _ <- publish(storage, Vector(harbour, revised))
        again <- found(storage, "harbour")
      } yield {
        assertEquals(keys(byWords), Vector.empty)
        assertEquals(Vector(byAttribute, byKey, negated).map(page => page.rows.map(row => (row.summary.item, row.summary.revision))), Vector.fill(3)(Vector(("harbour", 2L))))
        val earlier = Evidence(EvidenceKind.Meaning, "title", "/title", 1L, "Harbour notes", false, false, Vector.empty)
        assertEquals(byMeaning.rows.map(row => (row.summary.revision, row.summary.title, row.evidence)), Vector((2L, "Harbour notes revised", Vector(earlier))))
        assertEquals(byEither.rows.map(row => (row.summary.revision, row.score.map(Score.text), row.evidence)), Vector((2L, Some(sum(1)), Vector(earlier))))
        assertEquals((byMeaning.pending, keys(byCreator), keys(hidden)), (0L, Vector.empty, Vector.empty))
        assertEquals(again.rows.map(row => (row.summary.revision, row.score.map(Score.text), row.evidence.map(entry => (entry.kind, entry.revision, entry.excerpt)))),
          Vector((2L, Some(sum(1, 1)), Vector((EvidenceKind.Words, 2L, "Harbour notes revised"), (EvidenceKind.Meaning, 2L, "Harbour notes revised")))))
      }
    })
  }
  check("K13: pending is the largest count of the query's search texts, and zero when no nearest set is read") {
    val published = Vector(Record("p:one", "decision", "actual", "Rollback one", nearness(1), nearness(1), Vector.empty, Alice),
      Record("p:two", "fact", "actual", "Deploy two", nearness(2), nearness(2), Vector.empty, Alice))
    val waiting = Vector(Record("p:three", "fact", "actual", "Deploy three", nearness(3), nearness(3), Vector.empty, Alice),
      Record("p:four", "fact", "actual", "Deploy four", nearness(4), nearness(4), Vector.empty, Alice),
      Record("p:five", "fact", "actual", "Deploy five", nearness(5), nearness(5), Vector.empty, Alice),
      Record("p:six", "decision", "actual", "Rollback six", nearness(6), nearness(6), Vector.empty, Alice))
    run(adapter.store.use { store => for {
      storage <- loaded(store, published)
      _ <- waiting.zipWithIndex.traverse_((record, index) => commit(storage, record, 10 + index))
      pending <- Vector("(type:fact deploy) OR (type:decision rollback)", "(type:decision rollback) OR (type:fact deploy)", "mode:semantic type:decision rollback", "mode:semantic rollback",
        "mode:lexical deploy", "type:fact").traverse(query => storage.items.find(input(query)).map(_.pending))
      both <- storage.items.find(input("(type:fact deploy) OR (type:decision rollback)"))
    } yield {
      assertEquals(pending, Vector(3L, 3L, 1L, 4L, 0L, 0L))
      assertEquals(keys(both).sorted, Vector("p:five", "p:four", "p:one", "p:six", "p:three", "p:two"))
    } })
  }
  check("K15: vectors on a storage whose index has no profile are refused as not configured, and its lexical finds are answered") {
    run(adapter.store.use { store => for {
      storage <- started(store, Vector(harbour), None, IndexingPolicy.defaults)
      refused <- Vector("mode:semantic harbour", "harbour").traverse(query => storage.items.find(input(query)).attempt)
      lexical <- storage.items.find(input("mode:lexical harbour"))
    } yield {
      assertEquals(refused.map(_.left.map { case error: RetrievalError => (error.code, error.reason); case other => other }),
        Vector.fill(2)(Left(("unavailable", Some(UnavailableReason.NotConfigured)))))
      assertEquals(scored(lexical), Vector("p:harbour" -> sum(1)))
    } })
  }
  check("K17: a page continues after its cursor's position, whatever became of the record there; a relevance page after the last record is empty and carries the total") {
    val deploys = Vector("one", "two", "three", "four").zipWithIndex.map((name, index) => Record(s"p:$name", "fact", "actual", s"deploy $name", nearness(index + 1), nearness(index + 1), Vector.empty, Alice))
    val byTitle = FindOrder.Column(SearchSort("title", "asc"))
    run(adapter.store.use { store => for {
      storage <- started(store, deploys, None, IndexingPolicy.defaults)
      first <- storage.items.find(input("mode:lexical deploy", limit = 2))
      _ = assertEquals((keys(first), first.more, first.total), (Vector("p:four", "p:three"), true, Some(4L)))
      after = Some(first.rows.last.position(FindOrder.Relevance))
      // The record at the cursor's position is written again: it is the newest now, before that position.
      _ <- storage.items.commit(op("p:three", 1L, deploys(2).document), Alice, Now.plusSeconds(60))
      changed <- storage.items.find(input("mode:lexical deploy", limit = 2, after = after))
      _ = assertEquals((keys(changed), changed.more, changed.total), (Vector("p:two", "p:one"), false, Some(4L)))
      // And leaves the selection.
      _ <- storage.items.commit(op("p:three", 2L, deploys(2).copy(title = "three").document), Alice, Now.plusSeconds(61))
      left <- storage.items.find(input("mode:lexical deploy", limit = 2, after = after))
      _ = assertEquals((keys(left), left.more, left.total), (Vector("p:two", "p:one"), false, Some(3L)))
      beyond <- storage.items.find(input("mode:lexical deploy", limit = 2, after = Some(left.rows.last.position(FindOrder.Relevance))))
      _ = assertEquals((beyond.rows, beyond.more, beyond.total, beyond.pending), (Vector.empty, false, Some(3L), 0L))
      titled <- storage.items.find(input("mode:lexical deploy", order = Some(byTitle), limit = 2))
      _ = assertEquals((keys(titled), titled.more), (Vector("p:four", "p:one"), true))
      _ <- storage.items.commit(op("p:one", 1L, deploys(0).copy(title = "one").document), Alice, Now.plusSeconds(62))
      rest <- storage.items.find(input("mode:lexical deploy", order = Some(byTitle), limit = 2, after = Some(titled.rows.last.position(byTitle))))
    } yield assertEquals((keys(rest), rest.more, rest.total), (Vector("p:two"), false, None)) })
  }
  /** A source as the storage projects one, put into its index beside the items and published: of `key`, built from
    * `revision`. */
  private def planted(storage: HaystackStorage, key: String, revision: Long): IO[Unit] = {
    val source = SourceProjection(key, s"$revision/${policy.id}", List(InputChunk("planted-title", "Planted title", ChunkProvenance("title", Some("/title"), Some(0), Some(13)))),
      Vector.empty, Set(Nearest.Audience), true, false, None, Set(Alice.userId))
    storage.index.unit(_.put(source)) *> publish(storage, Vector(harbour))
  }
  private def unavailable(result: Either[Throwable, FindPage]): Either[Any, FindPage] = result.left.map { case fault: Fault => (fault.code, fault.getMessage); case other => other }
  private val Unavailable = Left(("unavailable", "invalid published projection identity"))
  check("K18: a published source of the index that has no item fails the find as unavailable") {
    run(adapter.store.use { store => for {
      storage <- loaded(store, Vector(harbour))
      sound <- storage.items.find(input("mode:semantic harbour"))
      _ = assertEquals(keys(sound), Vector("p:harbour"))
      _ <- planted(storage, "p:ghost", 1L)
      broken <- Vector("mode:semantic harbour", "harbour").traverse(query => storage.items.find(input(query)).attempt)
    } yield assertEquals(broken.map(unavailable), Vector.fill(2)(Unavailable)) })
  }
  check("K18: a source of an existing item published for a revision above its current one fails the find as unavailable") {
    // What the commit of the item's second revision projects, put and published before that commit exists.
    val second = op("p:harbour", 1L, harbour.document)
    val ahead = policy.project(StoredItem(second.key, 2L, second.document.fold(throw _, identity), second.documentCanonical,
      ItemMetadata(Now.plusSeconds(1), Alice.userId, Now.plusSeconds(60), Alice.userId)))
    run(adapter.store.use { store => for {
      storage <- loaded(store, Vector(harbour))
      _ <- storage.index.unit(_.put(ahead))
      _ <- publish(storage, Vector(harbour))
      broken <- Vector("mode:semantic harbour", "harbour").traverse(query => storage.items.find(input(query, evidence = true)).attempt)
      // The item reaches that revision: the publication is of a revision the store holds.
      _ <- storage.items.commit(second, Alice, Now.plusSeconds(60))
      held <- storage.items.find(input("mode:semantic harbour", evidence = true))
    } yield {
      assertEquals(broken.map(unavailable), Vector.fill(2)(Unavailable))
      assertEquals(held.rows.map(row => (row.summary.revision, row.evidence.map(entry => (entry.kind, entry.revision, entry.excerpt)))), Vector((2L, Vector((EvidenceKind.Meaning, 2L, "Harbour notes")))))
    } })
  }
  /** Registered by the stores whose bounds let a read after the first carry several pages
    * (`ItemRepository.findBounds`): bounds with such reads against bounds whose every read is a page, through the
    * port, on a generated store. Records are nearer to `Rollback` in the order of their numbers and to `Lock` in a
    * shuffled one; every record has the tag `all`, every second `half`, one in twelve `few`, and one in ten is
    * archived. */
  protected def laterReads(): Unit = check("X4: on a generated store, a find whose later reads of a ranking ask for several pages answers as one whose every read is a page: under production's bounds for the smallest and for the largest chunks and under small bounds, for contexts that few, half and all of the records pass, in the modes that read nearest sets, and where a publication without its item fails the find") {
    val count = 260
    val byLock = new scala.util.Random(20261205L).shuffle((1 to count).toVector)
    def angle(rank: Int): Double = 1.5 * rank / count
    val records = (1 to count).toVector.map { n =>
      val tags = Vector("all") ++ Option.when(n % 2 == 0)("half") ++ Option.when(n % 12 == 5)("few")
      Record(f"p:gen-$n%03d", if (n % 3 == 0) "decision" else "fact", if (n % 10 == 7) "archived" else "actual", (if (n % 3 == 1) "Release" else "Deploy") + s" note $n", angle(n), angle(byLock(n - 1)), tags, if (n % 2 == 0) Alice else Bot)
    }
    val queries = for {
      context <- Vector("tag:few", "tag:half", "tag:all", "tag:half archived:all", "type:decision tag:half", "-tag:half")
      text <- Vector("deploy", "mode:semantic deploy", "flake lock")
    } yield s"$context $text"
    val asked = queries ++ Vector("(tag:few deploy) OR (tag:half flake lock)", "mode:semantic ((tag:half deploy) OR (tag:all nix) OR (tag:few release))")
    val largest = FindBounds.weighed(ProjectionPolicy("largest-chunks", true, Vector.empty, ProjectionPolicy.MaxChunkBytes))
    // In each group the first bounds read a page at a time, and the others are held against them.
    val groups = Vector(Vector(largest, FindBounds.weighed(policy)), Vector(FindBounds(4, 10, 10), FindBounds(4, 10, 20), FindBounds(4, 10, 100)),
      Vector(FindBounds(20, 10, 10), FindBounds(20, 10, 20), FindBounds(20, 10, 100)))
    assertEquals((largest, FindBounds.weighed(policy)), (FindBounds.Paged, FindBounds(100, 100, 1000)))
    /** The first hundred rows of each query's answer, or its refusal. */
    def answers(storage: HaystackStorage, bounds: FindBounds): IO[Vector[Either[Any, FindPage]]] =
      asked.traverse(query => storage.items.find(input(query, limit = FindInput.MaxLimit, evidence = true, bounds = bounds)).attempt.map(_.left.map {
        case fault: Fault => (fault.code, fault.getMessage)
        case other => other
      }))
    run(adapter.store.use { store => for {
      storage <- loaded(store, records)
      sound <- groups.traverse(_.traverse(answers(storage, _)))
      few <- storage.items.find(input("mode:semantic tag:few deploy", bounds = FindBounds(4, 10, 100)))
      // A publication without an item, farther from both query vectors than every record.
      _ <- planted(storage, "p:ghost", 1L)
      broken <- groups.traverse(_.traverse(answers(storage, _)))
    } yield {
      // The nearest records with the tag that are not archived: the reading passes the first page for them.
      assertEquals(keys(few), Vector("p:gen-005", "p:gen-029", "p:gen-041", "p:gen-053"))
      for ((byBounds, at) <- (sound ++ broken).zipWithIndex; later <- byBounds.tail; ((paged, read), query) <- byBounds.head.zip(later).zip(asked))
        assertEquals(read, paged, s"$query, the bounds' place $at")
      assert(sound.flatten.flatten.forall(_.isRight), "every find of the sound store is answered")
      assert(sound.head.head.count(_.exists(_.rows.length == FindInput.MaxLimit)) > 0, "an answer under production's bounds fills its page")
      assertEquals(broken.flatten.flatten.collect { case Left(refusal) => refusal }.distinct, Vector[Any](("unavailable", "invalid published projection identity")))
      // A set that fills before the ranking's end never reaches the planted publication: with four records a text
      // every set fills, with twenty and with a hundred the sets of the rarest tag do not.
      val refused = broken.map(_.head.count(_.isLeft))
      assert(refused(1) == 0 && refused(2) > 0 && refused(0) > 0 && refused.forall(_ < asked.length), refused.toString)
    } })
  }
  check("K1: a request without search text, and a lexical one, pass on a storage whose index fails every nearest set that is read") {
    run(adapter.store.use { store => for {
      storage <- loaded(store, Vector(harbour))
      _ <- planted(storage, "p:ghost", 1L)
      broken <- storage.items.find(input("mode:semantic harbour")).attempt
      browsed <- Vector("type:fact", "", "mode:semantic type:fact").traverse(query => storage.items.find(input(query, evidence = true)))
      lexical <- storage.items.find(input("mode:lexical harbour", evidence = true))
    } yield {
      assertEquals(unavailable(broken), Unavailable)
      assertEquals(browsed.map(page => (keys(page), page.pending, page.total)), Vector.fill(3)((Vector("p:harbour"), 0L, None)))
      assertEquals((keys(lexical), lexical.pending, lexical.total), (Vector("p:harbour"), 0L, Some(1L)))
    } })
  }
}

class MemoryFindTest extends FindContract(MemoryStorageAdapter) {
  laterReads()
  check("X3: under production's bounds 150 records with the word are 100 by meaning and by the word, and 50 by the word only") {
    val records = (1 to 150).toVector.map(n => Record(f"p:nix-$n%03d", "fact", "actual", f"Nix note $n%03d", 0.01 * n, 0.01 * n, Vector.empty, Alice))
    run(MemoryStorageAdapter.store.use { store => for {
      storage <- loaded(store, records)
      _ = assertEquals(storage.items.findBounds, FindBounds.weighed(policy))
      asked = FindInput(FindPlan.of("nix", Parser.parseUnified("nix")), Some(RetrievalMode.Hybrid), Map(0 -> Rollback), FindOrder.Relevance, None, FindInput.MaxLimit, true, Later, storage.items.findBounds)
      first <- storage.items.find(asked)
      second <- storage.items.find(asked.copy(after = Some(first.rows.last.position(FindOrder.Relevance))))
    } yield {
      assertEquals(scored(first), (1 to 100).toVector.map(rank => f"p:nix-$rank%03d" -> sum(1, rank)))
      assertEquals((first.more, first.total, first.pending), (true, Some(150L), 0L))
      assertEquals(first.rows.map(_.evidence.map(_.kind)).distinct, Vector(Vector(EvidenceKind.Words, EvidenceKind.Meaning)))
      assertEquals(scored(second), (150 to 101 by -1).toVector.map(n => f"p:nix-$n%03d" -> sum(1)))
      assertEquals((second.more, second.total), (false, Some(150L)))
      assertEquals(second.rows.map(_.evidence.map(_.kind)).distinct, Vector(Vector(EvidenceKind.Words)))
    } })
  }
  check("a repository that projects into no index answers lexical finds and refuses vectors as not configured") {
    val repository = new MemoryItemRepository
    val record = Record("p:bare", "fact", "actual", "Bare deploy", nearness(1), nearness(1), Vector.empty, Alice)
    run(for {
      _ <- repository.commit(op(record.key, 0L, record.document), Alice, Now)
      lexical <- repository.find(input("mode:lexical deploy"))
      refused <- repository.find(input("deploy")).attempt
    } yield {
      assertEquals(scored(lexical), Vector("p:bare" -> sum(1)))
      assertEquals(refused.left.map { case error: RetrievalError => error.reason; case other => other }, Left(Some(UnavailableReason.NotConfigured)))
    })
  }
}
