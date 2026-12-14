package ponygirls.retrieval.mongodb

import com.mongodb.client.MongoClients
import java.time.Instant
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, ServerSuite, TestDatabase}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexicalRule, WordCandidates}
import ponygirls.retrieval.contract.{ControlledFixtures, IndexUnderTest}
import scala.util.Using

final class MongoRankingSuite extends ServerSuite {
  import ControlledFixtures.{provenance, query, source}

  private val scope = query(RetrievalMode.Lexical).scope
  private def ranked(scope: RetrievalScope, text: String): RankRequest = RankRequest(scope, RetrievalMode.Lexical,
    Some(LexicalRule.compileWeb(text)), Vector.empty, HybridReach.Embedded, WordCandidates.AllMatches, SemanticWindow.Chunks,
    RankRequest.SemanticScan.BestEffort, SourceOrder.Utf8, 2, RankPage.Page(0, 20), ReadDeadline.StoreDefault)
  private def membership(scope: RetrievalScope, text: String): MembersRequest = MembersRequest(scope, ValueCorpus.Heads,
    Vector(MemberClause(LexicalRule.compileTerm(Vector(text)), Vector.empty, Vector.empty)), SourceOrder.Utf8, ReadDeadline.StoreDefault)

  database.test("rank and membership budget identities but do not fetch bodies; a refusal does not fold a partial answer") { db =>
    val backend = new MongoBackend(db, db.store())
    val namespace = "reference-budget"
    val normal = backend.adapter(namespace, None, 1, None)
    val index = new IndexUnderTest(normal.units(backend.store))
    val bytes = 4096
    val capped = new IndexUnderTest(new MongoRetrieval(namespace, None, 1, None, RetrievalLimits.production,
      SearchLimits.production.copy(bytes = bytes)).units(backend.store))
    val input = source("source", "", Set("reader")).copy(chunks = List(InputChunk("short", "alpha " + "!" * (2 * bytes), provenance)))
    index.put(input)
    assertEquals(capped.read(_.rank(ranked(scope, "alpha"), None)).refs.map(_.chunkId), List("short"))
    val request = membership(scope, "alpha")
    assertEquals(capped.read(_.members(request, List.empty[String])((acc, row) => row.matches.head.chunkId :: acc)), List("short"))
    index.put(input.copy(id = "zz", chunks = List(InputChunk("i" * (2 * bytes), "alpha", provenance))))
    assertEquals(intercept[RetrievalError](capped.read(_.rank(ranked(scope, "alpha"), None))).reason, Some(UnavailableReason.CapacityExceeded))
    val failure = intercept[RetrievalError](capped.read(_.members(request, List.empty[String])((acc, row) => row.source :: acc)))
    assertEquals(failure.reason, Some(UnavailableReason.CapacityExceeded))
  }

  database.test("one lexical page and membership fold order across separate explicit-id command batches") { db =>
    val backend = new MongoBackend(db, db.store())
    val index = new IndexUnderTest(backend.index("explicit-runs", None, 1, None))
    val first = "3a0"
    val second = "3a9"
    val fillers = (0 until 998).iterator.map { i =>
      val prefix = s"3a:$i"
      prefix + "x" * (RetrievalChecks.MaxSourceIdBytes - prefix.length)
    }.toSet
    val among = scope.copy(among = Some(SourceIds.of(fillers ++ Set(first, second))))
    index.unit { unit =>
      unit.put(source(first, "alpha", Set("reader")))
      unit.put(source(second, "alpha", Set("reader")))
      val page = ranked(among, "alpha").copy(page = RankPage.Page(1, 1))
      val answer = unit.rank(page, None)
      assertEquals((answer.total, answer.refs.map(_.source)), (2L, List(second)))
      assertEquals(unit.rank(page.copy(sourceOrder = SourceOrder.Encoded), None).refs.map(_.source), List(first))
      assertEquals(unit.members(membership(among, "alpha"), Vector.empty[String])((acc, ref) => acc :+ ref.source), Vector(first, second))
    }
  }

  database.test("T2 and T3 refuse one oversized Boolean scope, not separate representable membership clauses") { db =>
    val backend = new MongoBackend(db, db.store())
    val index = new IndexUnderTest(backend.index("scope-command", None, 1, None))
    val key = ControlledFixtures.field
    val bytes = 9 * 1024 * 1024
    val a = AttributeFilter.Equal(key, AttributeValue("a" * bytes))
    val b = AttributeFilter.Equal(key, AttributeValue("b" * bytes))
    val tooWide = AttributeFilter.Or(a, b)
    val lexical = query(RetrievalMode.Lexical).copy(text = "alpha", filters = Vector(tooWide))
    val values = ValuesQuery(lexical.scope, ValueCorpus.Heads, key, ValueOrder.ByValue, None, None, 1, ValuesBudget.Unrestricted)
    val facets = FacetsQuery(lexical.scope, ValueCorpus.Heads, Vector(FacetField(0, key, 1)), ValuesBudget.Unrestricted)
    def refused[A](work: => A): Unit =
      assertEquals(intercept[RetrievalError](work).reason, Some(UnavailableReason.CapacityExceeded))
    index.put(source("source", "alpha", Set("reader")).copy(attributes = Vector.empty))
    val legacy = lexical.copy(filters = Vector(AttributeFilter.Not(tooWide)))
    assertEquals(index.search(legacy).hits.map(_.id), List("source"))
    refused(index.read(_.visible(lexical, "source")))
    refused(index.read(_.values(values)))
    refused(index.read(_.facets(facets)))
    refused(index.read(_.rank(ranked(lexical.scope, "alpha"), None)))
    val request = membership(scope, "alpha")
    val clause = request.clauses.head
    refused(index.read(_.members(request.copy(scope = lexical.scope), ())((_, _) => ())))
    refused(index.read(_.members(request.copy(clauses = Vector(clause.copy(filters = Vector(tooWide)))), ())((_, _) => ())))
    val clauses = Vector(a, b).map(filter => clause.copy(filters = Vector(AttributeFilter.Not(filter))))
    val shared = scope.copy(filters = Vector(AttributeFilter.Not(a)))
    val separate = index.read(_.members(request.copy(scope = shared, clauses = Vector(clauses(1))), Vector.empty[MemberRef])(_ :+ _))
    assertEquals(separate.map(_.source), Vector("source"))
    val chosen = index.read(_.members(request.copy(clauses = clauses), Vector.empty[MemberRef])(_ :+ _))
    assertEquals(chosen.flatMap(_.matches.map(_.clause)), Vector(0, 1))
  }

  database.test("exact proportional vectors tie before the source-key cut") { db =>
    val backend = new MongoBackend(db, db.store())
    val index = new IndexUnderTest(backend.index("proportional", Some(ControlledFixtures.profile), 1, None))
    index.put(source("b", "alpha", Set("reader")))
    index.put(source("a", "alpha", Set("reader")))
    index.unit { unit =>
      Iterator.continually(unit.claim(30, Instant.now())).takeWhile(_.nonEmpty).flatten.foreach { claim =>
        val component = if (claim.sourceId == "a") 3d else 1d
        unit.accept(claim, 0, List(List.fill(3)(component)))
        unit.publish(claim)
      }
    }
    val request = ranked(scope, "").copy(mode = RetrievalMode.Semantic, scan = RankRequest.SemanticScan.Completed, page = RankPage.WholeWindow)
    assertEquals(index.read(_.rank(request, Some(List(1d, 0d, 0d)))).refs.map(_.source), List("a"))
  }

  private def checkNoRead(db: TestDatabase)(work: => Unit): Unit = Using.resource(MongoClients.create(db.server.uri)) { client =>
    val database = client.getDatabase(db.name)
    database.runCommand(Doc("profile" -> Doc.int(2)))
    try work finally database.runCommand(Doc("profile" -> Doc.int(0)))
    val reads = database.getCollection("system.profile", classOf[BsonDocument]).countDocuments(Doc("ns" -> Doc("$in" -> Doc.texts(
      MongoRetrieval.Collections.map((name, _) => s"${db.name}.$name")))))
    assertEquals(reads, 0L)
  }

  database.test("rank and members do not send a read whose bounded reply is unaffordable") { db =>
    val backend = new MongoBackend(db, db.store())
    val namespace = "pre-admit"
    backend.adapter(namespace, None, 1, None)
    val capped = new IndexUnderTest(new MongoRetrieval(namespace, None, 1, None, RetrievalLimits.production,
      SearchLimits.production.copy(bytes = 1L)).units(backend.store))
    checkNoRead(db) {
      assertEquals(intercept[RetrievalError](capped.read(_.rank(ranked(scope, "alpha"), None))).reason, Some(UnavailableReason.CapacityExceeded))
      assertEquals(intercept[RetrievalError](capped.read(_.members(membership(scope, "alpha"), 0L)((n, _) => n + 1L))).reason,
        Some(UnavailableReason.CapacityExceeded))
    }
  }

  database.test("membership folds across source pages in both orders without waiting for later reads") { db =>
    val backend = new MongoBackend(db, db.store())
    val namespace = "ordered-fold"
    val index = new IndexUnderTest(backend.index(namespace, None, 1, None))
    val ids = Vector.tabulate(RetrievalViews.ScopeKeysPerRead + 1)(n => f"3a$n%04d") ++ Vector("\u0000", "z", "界", "😀")
    index.unit(_.putAll(ids.map(id => source(id, "alpha", Set("reader")))))
    val request = membership(scope, "alpha")
    for (order <- SourceOrder.values) {
      val ordered = ids.sortBy(order.key)
      assertEquals(index.read(_.members(request.copy(sourceOrder = order), Vector.empty[String])((acc, row) => acc :+ row.source)), ordered)
    }
    val bytes = 64 * 1024
    index.put(source("🫠", "", Set("reader")).copy(chunks = List(InputChunk("c" * (2 * bytes), "alpha", provenance))))
    val capped = new IndexUnderTest(new MongoRetrieval(namespace, None, 1, None, RetrievalLimits.production,
      SearchLimits.production.copy(bytes = bytes)).units(backend.store))
    val first = new IllegalStateException("first member reached")
    val result = intercept[RuntimeException](capped.read(_.members(request, ())((_, _) => throw first)))
    assert(result eq first)
  }

  database.test("retained lexical evidence and membership reassemble postings split across chunk page batches") { db =>
    val backend = new MongoBackend(db, db.store())
    val namespace = "split-postings"
    val limits = RetrievalLimits.production.copy(pageBytes = 2048)
    val index = new IndexUnderTest(backend.adapter(namespace, None, 1, None, limits).units(backend.store))
    val text = "quiet " * 4000 + "alpha beta"
    val chunk = InputChunk("split", text, provenance)
    index.put(source("source", "", Set("reader")).copy(chunks = List(chunk, InputChunk("later", "alpha beta", provenance))))
    assert(backend.sources(namespace).head._2.head.get.pagesOf(0).size > RetrievalViews.SearchPagesPerRead)
    val answer = index.read(_.rank(ranked(scope, "\"alpha beta\""), None))
    assertEquals(answer.refs.map(r => (r.ordinal, r.chunkId, r.credit)), List((0, "split", 2L), (1, "later", 2L)))
    val members = index.read(_.members(membership(scope, "alpha beta"), Vector.empty[MemberRef])(_ :+ _))
    assertEquals(members.flatMap(_.matches), Vector(MemberMatch(0, 0, "split")))
  }

  database.test("restricted rank shares one byte budget across individually affordable source batches") { db =>
    val backend = new MongoBackend(db, db.store())
    val namespace = "restricted-budget"
    val writable = new IndexUnderTest(backend.index(namespace, None, 1, None))
    val capped = new IndexUnderTest(new MongoRetrieval(namespace, None, 1, None, RetrievalLimits.production,
      SearchLimits.production.copy(bytes = 250 * 1024L)).units(backend.store))
    val ids = Vector.tabulate(256)(i => f"$i%04d" + "x" * 512)
    writable.unit(_.putAll(ids.map(id => source(id, "alpha", Set("reader")))))
    def request(names: Vector[String]) = ranked(scope, "alpha").copy(page = RankPage.Page(0, 1), restriction = Some(RankRestriction.of(names)))
    val (left, right) = ids.splitAt(ids.size / 2)
    def answer(index: IndexUnderTest, names: Vector[String]) = {
      val result = index.read(_.rank(request(names), None))
      (result.total, result.refs.map(_.source))
    }
    assertEquals(answer(capped, left), (128L, List(left.head)))
    assertEquals(answer(capped, right), (128L, List(right.head)))
    assertEquals(answer(writable, ids), (256L, List(ids.head)))
    val refusal = intercept[RetrievalError](answer(capped, ids))
    assertEquals((refusal.code, refusal.reason), ("unavailable", Some(UnavailableReason.CapacityExceeded)))
  }

  database.test("Manifest read-only rank sees only restricted current installs") { db =>
    val store = db.store()
    MongoRetrieval.prepare(store)
    val index = new MongoRetrieval("restricted-installed", Some(ControlledFixtures.profile), 1, None,
      RetrievalLimits.production, RetrievalLayout.Manifest)
    val writer = ManifestAuthority("writer", None)
    def write[A](operation: RetrievalUnit => A): A = store.write(unit => operation(index.on(unit)))
    def installed(id: String, text: String): ManifestPin = {
      val chunk = InputChunk(id, text, provenance)
      val progress = StageProgress.append(StageProgress.Empty, chunk, None)
      val version = id + "-v1"
      val stage = write { u =>
        val life = u.createIncarnation(id, Incarnation.Initial)(true)
        val header = ManifestDescription(Vector.empty, Set("reader"), eligible = true, archived = false, None)
        val desc = u.beginDescription(DescriptionSpec(id, life, DescriptionTarget.Install(version, None, Set.empty), version, header, 0))
        val spec = StageSpec(id, life, version, None, writer, LexicalRule.id, ManifestMode.WordsOnly, 1, desc,
          Set.empty, None, None, progress.digest, None)
        u.beginStage(spec)(Some(writer))
      }
      write(_.stagePart(stage, StagePart.Chunks(0, Vector(chunk), Vector(None)))(Some(writer)))
      assert(write(_.sealStage(stage, progress, 0)(Some(writer))).sealedVersion)
      write(_.installStage(stage)(Some(writer)))
    }
    val kept = installed("kept", "alpha")
    installed("outside", "alpha alpha alpha")
    val request = ranked(scope, "alpha").copy(mode = RetrievalMode.Hybrid, reach = HybridReach.Every, page = RankPage.Page(0, 1),
      restriction = Some(RankRestriction.of(Vector("kept", "absent"))))
    val result = store.read(unit => index.reads(unit).rank(request, Some(ControlledFixtures.vector)))
    val witness = RankedRef("kept", kept.version, Some(kept.id), 0, "kept", true, 1L, None, 1d / 61, 1)
    assertEquals(result, Ranked(List(witness), 1L, CountScope.CandidateWindow, Some(2L), Some(0L)))
  }
}
