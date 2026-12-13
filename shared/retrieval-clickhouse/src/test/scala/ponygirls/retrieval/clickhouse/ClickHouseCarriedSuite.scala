package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import ponygirls.clickhouse.{ClickHouseEngine, Engines, KeyRange, RecordingWire, ServerSuite, TestDatabase, Wire, WireAnswer, WireRequest}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.retrieval.lexical.{LexicalRule, WordCandidates}

final class ClickHouseCarriedSuite extends ServerSuite with SentStatements {
  import ControlledFixtures.{field, profile, provenance, query, vector}
  private val authority = Some(ManifestAuthority("build", Some("run")))
  private val metadata = ManifestDescription(Vector.empty, Set("reader"), eligible = true, archived = false, None)
  private val source = "session"
  private val words = ManifestMode.WordsOnly
  private val vectors = ManifestMode.Vectors(profile, ManifestVectorForm.Float32)
  private def chunk(n: Int): InputChunk = InputChunk(s"id-$n", s"alpha $n", provenance)

  private final class Session(engine: ClickHouseEngine, val index: ClickHouseRetrieval) {
    def unit[A](f: RetrievalUnit => A): A = index.units(engine).unit(f).unsafeRunSync()
    def read[A](f: RetrievalReads => A): A = index.units(engine).read(f).unsafeRunSync()
    def open(): Incarnation = unit(u => u.createIncarnation(source, u.incarnation(source))(true))
    def head: Option[ManifestHead] = read(_.manifestHead(source))
    def base(u: RetrievalUnit, version: String, chunks: Vector[InputChunk], mode: ManifestMode, owners: Set[String],
      admission: Option[String], parent: Option[ManifestPin]): StageSpec = {
      val life = u.incarnation(source)
      val expected = u.manifestHead(source)
      val draft = u.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(version, expected, owners), s"metadata-$version", metadata, 0))
      val progress = chunks.foldLeft(StageProgress.Empty)((p, c) => StageProgress.append(p, c, offered(mode)))
      StageSpec(source, life, version, expected, authority.get, LexicalRule.id, mode, chunks.size, draft, owners, admission, parent, progress.digest, None)
    }
    private def offered(mode: ManifestMode): Option[List[Double]] = Option.when(mode != words)(vector)
    def begin(version: String, chunks: Vector[InputChunk], mode: ManifestMode, parent: Option[ManifestPin]): StageToken =
      unit(u => u.beginStage(base(u, version, chunks, mode, Set.empty, None, parent))(authority))
    def fresh(t: StageToken, first: Int, chunks: Vector[InputChunk], mode: ManifestMode): StageProgress =
      unit(_.stagePart(t, StagePart.Chunks(first, chunks, Vector.fill(chunks.size)(offered(mode))))(authority))
    def carry(t: StageToken, first: Int, count: Int, parentFirst: Int): StageProgress =
      unit(_.stagePart(t, StagePart.Carried(first, count, parentFirst))(authority))
    def seal(t: StageToken, progress: StageProgress): Unit = {
      var page = SealProgress(0, false)
      while (!page.sealedVersion) {
        val next = unit(_.sealStage(t, progress, page.checked)(authority))
        assert(next.sealedVersion || next.checked > page.checked)
        page = next
      }
    }
    def install(t: StageToken): ManifestPin = unit(_.installStage(t)(authority))
    def whole(version: String, chunks: Vector[InputChunk], mode: ManifestMode, part: Int): (StageToken, ManifestPin) = {
      val t = begin(version, chunks, mode, None)
      var progress = StageProgress.Empty
      chunks.grouped(part).foreach(cs => progress = fresh(t, progress.next, cs, mode))
      seal(t, progress)
      t -> install(t)
    }
    def drain(): Unit = {
      var step = ManifestCollection(read(_.collectionCheckpoint), true, 0)
      (0 until 80).iterator.takeWhile(_ => step.progressed).foreach { _ => step = unit(_.collectManifest(step.next)) }
      assert(!step.progressed, "collector should reach idle")
    }
    def rangeExists(t: StageToken, first: Int): Boolean = engine.read { v =>
      val key = s"${index.statements.key(Names.base64(t.source))}/${ManifestWire.number(t.incarnation.epoch)}/${ManifestWire.indexed(t.id)}/${ManifestWire.digit(first)}"
      v.get(ManifestRows.Range, key).nonEmpty
    }.unsafeRunSync()
    def originName(t: StageToken): String = engine.read { v =>
      val key = s"${index.statements.key(Names.base64(t.source))}/${ManifestWire.number(t.incarnation.epoch)}/${ManifestWire.indexed(t.id)}/${ManifestWire.digit(0)}"
      v.get(ManifestRows.Range, key).get.columns.s1
    }.unsafeRunSync()
    def named(t: StageToken, physical: String): Boolean = engine.read(v => new ManifestState(index, v).originNamed(t.source, t.incarnation, physical, "")).unsafeRunSync()
    def heldAt: Long = engine.read(_.head).unsafeRunSync()
    def incompatible: Session = new Session(engine,
      new ClickHouseRetrieval(index.namespace, Some(profile.copy(policy = "another-policy")), 10, None, RetrievalLayout.Manifest))
  }
  private def over(db: TestDatabase, namespace: String)(work: (Session, RecordingWire) => Unit): Unit = {
    val index = new ClickHouseRetrieval(namespace, Some(profile), 10, None, RetrievalLayout.Manifest)
    val wire = new RecordingWire(db.wire())
    run(Engines.over(db, Engines.Units, wire).evalTap(_.createTables(index.tables)).use { engine => IO.blocking {
      val session = new Session(engine, index)
      session.open()
      work(session, wire)
    } })
  }

  store.test("a five-version chain resolves the same search statements at versions two and five, including after ancestor collection") { db =>
    over(db, "five") { (s, wire) =>
      val common = Vector.tabulate(4)(chunk)
      val (origin, root) = s.whole("v1", common :+ chunk(5), words, 5)
      val physical = s.originName(origin)
      var parent = root
      var atTwo = List.empty[String]
      for (v <- 2 to 5) {
        val next = common :+ chunk(v + 5)
        val t = s.begin(s"v$v", next, words, Some(parent))
        val carried = s.carry(t, 0, common.size, 0)
        val full = s.fresh(t, carried.next, next.takeRight(1), words)
        s.seal(t, full)
        assertEquals(s.carry(t, 0, common.size, 0), carried)
        assertEquals(intercept[RetrievalError](s.carry(t, 0, common.size - 1, 0)).code, "conflict")
        parent = s.install(t)
        s.drain()
        assert(!s.rangeExists(origin, 0))
        assert(s.named(origin, physical))
        if (v == 2 || v == 5) {
          val at = wire.requests.size
          val page = s.read(_.search(query(RetrievalMode.Lexical).copy(text = "alpha"), None))
          assertEquals(page.hits.head.generation, parent.id)
          val statements = wire.requests.drop(at).map(named)
          assertEquals(statements, List("opening read", key(Names.Rule),
            s"statement over ${ManifestRows.Head},${ManifestRows.Range}", Floor))
          if (v == 2) atTwo = statements else assertEquals(statements, atTwo)
          assertEquals(s.read(_.manifestPieces(source, parent, 0, next.size)).map(_.chunkId), next.map(_.id))
        }
      }
    }
  }

  store.test("two children protect a superseded parent; flat edges survive its collection until the incarnation is purged") { db =>
    over(db, "siblings") { (s, _) =>
      val chunks = Vector(chunk(0), chunk(1))
      val (old, parent) = s.whole("parent", chunks, vectors, 2)
      val physical = s.originName(old)
      val open = s.begin("open", chunks, vectors, Some(parent))
      val winner = s.begin("winner", chunks, vectors, Some(parent))
      s.seal(winner, s.carry(winner, 0, 2, 0))
      val current = s.install(winner)
      s.drain()
      assert(s.rangeExists(old, 0))
      assertEquals(intercept[RetrievalError](s.unit(_.abandonStage(old))).code, "conflict")
      s.seal(open, s.carry(open, 0, 2, 0))
      s.drain()
      assert(!s.rangeExists(old, 0))
      assert(s.named(old, physical))
      assertEquals(intercept[RetrievalError](s.install(open)).code, "conflict")
      val draft = s.begin("still-open", chunks, vectors, Some(current))
      s.unit(_.purgeManifest(source, winner.incarnation))
      List(open, winner, draft).foreach(t => assertEquals(intercept[RetrievalError](s.read(_.stageStatus(t))).code, "stale-claim"))
      assertEquals(s.head, None)
      val recreated = s.open()
      assertNotEquals(recreated, winner.incarnation)
      val (_, newPin) = s.whole("parent", chunks, vectors, 2)
      s.drain()
      assert(!s.named(old, physical))
      assertEquals(s.head.map(_.pin), Some(newPin))
      assertEquals(s.read(_.manifestPieces(source, newPin, 0, 2)).map(_.chunkId), chunks.map(_.id))
    }
  }

  store.test("wrong parent bindings do not pin anything or write") { db =>
    over(db, "mismatch") { (s, _) =>
      val pieces = Vector(chunk(0))
      val (first, original) = s.whole("parent", pieces, vectors, 1)
      def reject(handle: Session, code: String, chosen: ManifestPin, mode: ManifestMode, owners: Set[String], admission: Option[String])
          (change: StageSpec => StageSpec): Unit = {
        val at = s.heldAt
        val error = intercept[RetrievalError](handle.unit { u =>
          val spec = handle.base(u, "child", pieces, mode, owners, admission, Some(chosen))
          u.beginStage(change(spec))(authority)
        })
        assertEquals(error.code, code)
        assertEquals(s.heldAt, at)
      }
      reject(s, "conflict", original, vectors, Set("another"), None)(identity)
      reject(s, "conflict", original, vectors, Set.empty, Some("another"))(identity)
      reject(s, "config", original, vectors, Set.empty, None)(p => p.copy(rule = p.rule.copy(specSha256 = "other")))
      reject(s.incompatible, "config", original, ManifestMode.Vectors(profile.copy(policy = "another-policy"), ManifestVectorForm.Float32), Set.empty, None)(identity)
      reject(s, "config", original, ManifestMode.Vectors(profile, ManifestVectorForm.Float16), Set.empty, None)(identity)
      val (second, _) = s.whole("current", pieces, vectors, 1)
      reject(s, "conflict", original, vectors, Set.empty, None)(identity)
      s.drain()
      assert(!s.rangeExists(first, 0))
      s.unit(_.purgeManifest(source, second.incarnation))
      s.open()
      s.whole("parent", pieces, vectors, 1)
      reject(s, "conflict", original, vectors, Set.empty, None)(identity)
    }
  }

  store.test("carried append admits its full span and refuses an extra piece without writing") { db =>
    over(db, "span") { (s, _) =>
      val pieces = Vector.tabulate(ManifestWire.CarryPieces + 1)(chunk)
      val (_, parent) = s.whole("parent", pieces, words, ManifestWire.PartPieces)
      val t = s.begin("child", pieces, words, Some(parent))
      val at = s.heldAt
      assertEquals(intercept[RetrievalError](s.carry(t, 0, pieces.size, 0)).reason, Some(UnavailableReason.CapacityExceeded))
      assertEquals(s.heldAt, at)
      assertEquals(s.carry(t, 0, ManifestWire.CarryPieces, 0).next, ManifestWire.CarryPieces)
      assertEquals(s.carry(t, ManifestWire.CarryPieces, 1, ManifestWire.CarryPieces).next, pieces.size)
    }
  }

  store.test("carried append admits exactly the leaf budget without truncating over-limit requests") { db =>
    over(db, "leaves") { (s, _) =>
      val pieces = Vector.tabulate(ManifestWire.CarryLeaves + 1)(chunk)
      val (_, parent) = s.whole("parent", pieces, words, 1)
      val t = s.begin("child", pieces, words, Some(parent))
      val at = s.heldAt
      assertEquals(intercept[RetrievalError](s.carry(t, 0, pieces.size, 0)).reason, Some(UnavailableReason.CapacityExceeded))
      assertEquals(s.heldAt, at)
      val first = s.carry(t, 0, ManifestWire.CarryLeaves, 0)
      assertEquals(first.next, ManifestWire.CarryLeaves)
      assertEquals(s.carry(t, 0, ManifestWire.CarryLeaves, 0), first)
      assertEquals(intercept[RetrievalError](s.carry(t, 1, 1, 1)).code, "conflict")
      val finalPart = s.carry(t, first.next, 1, first.next)
      s.seal(t, finalPart)
      assertEquals(s.carry(t, 0, ManifestWire.CarryLeaves, 0), first)
      val pin = s.install(t)
      assertEquals(s.read(_.manifestPieces(source, pin, 0, pieces.size)).map(_.chunkId), pieces.map(_.id))
    }
  }

  store.test("two disjoint slices of one physical part retain both child rank slots under default ANY join strictness") { db =>
    val index = new ClickHouseRetrieval("any-origin", Some(profile), 10, None, RetrievalLayout.Manifest)
    val inner = db.wire()
    val any = new Wire {
      def send(request: WireRequest): WireAnswer = inner.send(request.copy(query = request.query :+ ("join_default_strictness" -> "ANY")))
    }
    run(Engines.over(db, Engines.Units, any).evalTap(_.createTables(index.tables)).use { engine => IO.blocking {
      val s = new Session(engine, index)
      s.open()
      val original = Vector(chunk(0), chunk(1), chunk(2))
      val (_, parent) = s.whole("parent", original, words, original.size)
      val child = s.begin("child", Vector(original(2), original(0)), words, Some(parent))
      s.carry(child, 0, 1, 2)
      s.seal(child, s.carry(child, 1, 1, 0))
      val pin = s.install(child)
      assertEquals(s.read(_.manifestPieces(source, pin, 0, 2)).map(p => (p.ordinal, p.chunkId)), Vector(0 -> original(2).id, 1 -> original(0).id))
      val request = RankRequest(query(RetrievalMode.Lexical).scope, RetrievalMode.Lexical, Some(LexicalRule.compileWeb("alpha")),
        Vector.empty, HybridReach.Embedded, WordCandidates.AllMatches, SemanticWindow.Chunks,
        RankRequest.SemanticScan.BestEffort, SourceOrder.Utf8, 2, RankPage.Page(0, 10), ReadDeadline.StoreDefault)
      assertEquals(s.read(_.rank(request, None)).refs.map(r => (r.ordinal, r.chunkId)), List(0 -> original(2).id, 1 -> original(0).id))
    } })
  }

  store.test("carried append exceeds the engine row budget before mutating the caller's view") { db =>
    val index = new ClickHouseRetrieval("carry-budget", None, 10, None, RetrievalLayout.Manifest)
    val limits = Engines.Units.copy(rows = 8)
    run(Engines.engine(db, limits).evalTap(_.createTables(index.tables)).use { engine => IO.blocking {
      val s = new Session(engine, index)
      s.open()
      val pieces = Vector.tabulate(7)(chunk)
      val (_, parent) = s.whole("parent", pieces, words, 1)
      val child = s.begin("child", pieces, words, Some(parent))
      val prefix = s"${index.statements.key(Names.base64(source))}/${ManifestWire.number(child.incarnation.epoch)}/${ManifestWire.indexed(child.id)}/"
      val at = s.heldAt
      var caughtInside = false
      val error = intercept[RetrievalError](engine.write { view =>
        ClickHouseRetrieval.joint(view) { joint =>
          val u = joint.view(index)
          val refused = intercept[RetrievalError](u.stagePart(child, StagePart.Carried(0, pieces.size, 0))(authority))
          assertEquals(refused.reason, Some(UnavailableReason.CapacityExceeded))
          assertEquals(u.stageStatus(child).appended, StageProgress.Empty)
          assertEquals(view.range(KeyRange(ManifestRows.Range, prefix, None, pieces.size, reverse = false)), Vector.empty)
          caughtInside = true
        }
      }.unsafeRunSync())
      assert(caughtInside)
      assertEquals(error.reason, Some(UnavailableReason.CapacityExceeded))
      assertEquals(s.heldAt, at)
      // Six range writes plus one checkpoint and the engine header fit this budget exactly.
      assertEquals(s.carry(child, 0, pieces.size - 1, 0).next, pieces.size - 1)
    } })
  }

}
