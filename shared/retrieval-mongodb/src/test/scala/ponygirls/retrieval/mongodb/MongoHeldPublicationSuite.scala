package ponygirls.retrieval.mongodb

import java.util.concurrent.{CountDownLatch, FutureTask, TimeUnit}
import ponygirls.auth.{IndexingChoice, IndexingPolicy}
import ponygirls.mongodb.{ServerSuite, TestDatabase, WriteUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.{profile, provenance, query, vector}
import ponygirls.retrieval.lexical.{LexicalRule, WordCandidates}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

final class MongoHeldPublicationSuite extends ServerSuite {
  private val Owner = "owner"
  private val Source = "session"
  private val Owners = Set(Owner)
  private val Auth = ManifestAuthority("writer", Some("lease"))
  private val Mode: ManifestMode.Vectors = ManifestMode.Vectors(profile, ManifestVectorForm.Float32)
  private val Name = AttributeKey.parse("name")
  private val Label = AttributeValue("held")
  private val Header = ManifestDescription(Vector.empty, Set("reader"), true, false, None)
  private val Policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  private val Deadline = ReadDeadline.StoreDefault
  private val JoinSeconds = 30L
  private def bits(xs: List[Double]): List[Long] = xs.map(java.lang.Double.doubleToRawLongBits)
  private def content(pieces: Vector[RestorePiece]): StageProgress = pieces.foldLeft(StageProgress.Empty)(HeldProgress.append)
  private def refusal(code: String)(op: => Any): Unit = assertEquals(intercept[RetrievalError](op).code, code)
  private def authorize(spec: RestoreSpec): HeldProof = _ == HeldAccess.Import(spec)
  private def pieces(components: List[Double]): Vector[RestorePiece] = Vector(
    RestorePiece(InputChunk("unknown", "alpha", provenance), HeldOrdinal.Legacy(None), Some(components)),
    RestorePiece(InputChunk("known", "alpha", provenance), HeldOrdinal.Legacy(Some(Int.MaxValue)), Some(components)))

  private final class Session(db: TestDatabase, ns: String) {
    val store = db.store()
    MongoRetrieval.prepare(store)
    store.direct.ensure(TestPreferences.Collection, Nil)
    val index = new MongoRetrieval(ns, Some(profile), CandidatePolicy.candidatesPerLeg, Some(TestPreferences.documents(Policy)),
      RetrievalLimits.production, RetrievalLayout.Manifest)
    def write[A](f: RetrievalUnit => A): A = store.write(unit => f(index.on(unit)))
    def read[A](f: RetrievalReads => A): A = store.read(unit => f(index.reads(unit)))
    def choose(unit: WriteUnit, choice: IndexingChoice): Unit = TestPreferences.choose(unit, Policy, Owner, choice)
    val life = write(_.createIncarnation(Source, Incarnation.Initial)(true))
    def target(version: String, mode: ManifestMode, declared: StageProgress, parent: Option[ManifestPin]): StageSpec = {
      val current = read(_.manifestHead(Source))
      val draft = write(_.beginDescription(DescriptionSpec(Source, life, DescriptionTarget.Install(version, current, Owners), version, Header, 1)))
      write(_.appendDescription(draft, 0, Vector(ProjectionAttribute(Name, Label))))
      StageSpec(Source, life, version, current, Auth, LexicalRule.id, mode, declared.next, draft, Owners, Some(Owner), parent, declared.digest, None)
    }
    def spec(version: String, data: Vector[RestorePiece], mode: ManifestMode, holding: ManifestMode.Vectors, parent: Option[ManifestPin]): RestoreSpec = {
      val declared = content(data)
      RestoreSpec(target(version, mode, declared, parent), HeldPublication("legacy", Source, life, ManifestPin(version, "sealed-export"),
        Owners, Some(Owner), LexicalRule.id, holding, declared.next, declared.digest), "checkpoint")
    }
    def seal(spec: RestoreSpec, token: RestoreToken, declared: StageProgress): SealProgress = {
      var state = SealProgress(0, false)
      (0 to declared.next).iterator.takeWhile(_ => !state.sealedVersion).foreach { _ =>
        state = write(_.sealRestore(token, declared, state.checked)(Some(Auth), authorize(spec)))
      }
      assert(state.sealedVersion)
      state
    }
    def prepare(spec: RestoreSpec, part: RestorePart): RestoreToken = {
      val token = write(_.beginRestore(spec)(Some(Auth), authorize(spec)))
      val declared = write(_.restorePart(token, part)(Some(Auth), authorize(spec)))
      seal(spec, token, declared)
      token
    }
    def readHeld(pin: ManifestPin, count: Int): PublishedVectors = read(_.publishedVectors(Source, pin, 0, count, Deadline) {
      case HeldAccess.Export(h) => h.namespace == ns && h.source == Source && h.pin == pin && h.incarnation == life && h.owners == Owners
      case _ => false
    })
  }

  database.test("proof observes the untouched joint unit at every preparation and switch, not at receipt replay") { db =>
    val s = new Session(db, "proof")
    val offered = pieces(vector)
    val spec = s.spec("copy", offered, Mode, Mode, None)
    def step[A](permit: Boolean)(op: (RetrievalUnit, HeldProof) => A): (A, (Long, Long)) = {
      var calls = 0
      try s.store.write { unit =>
        MongoRetrieval.joint(unit, Vector(s.index)) { views =>
          val proof: HeldProof = access => {
            calls += 1
            assertEquals(access, HeldAccess.Import(spec))
            assert(!unit.wrote)
            permit
          }
          if (!permit) {
            refusal("stale-claim")(op(views.head, proof))
            assert(!unit.wrote)
          }
          op(views.head, proof) -> UnitCounts.written(unit)
        }
      } finally assertEquals(calls, 1)
    }
    def denied[A](op: (RetrievalUnit, HeldProof) => A): Unit = {
      val before = s.store.read(_.head)
      refusal("stale-claim")(step(false)(op))
      assertEquals(s.store.read(_.head), before)
    }
    val begin = (v: RetrievalUnit, p: HeldProof) => v.beginRestore(spec)(Some(Auth), p)
    denied(begin)
    val (token, beginCost) = step(true)(begin)
    assertEquals(beginCost, (4L, 4L))
    assertEquals(step(true)(begin), token -> (0L, 0L))
    val append = (v: RetrievalUnit, p: HeldProof) => v.restorePart(token, RestorePart.Chunks(0, offered))(Some(Auth), p)
    denied(append)
    val (progress, appendCost) = step(true)(append)
    assertEquals(appendCost, (6L, 6L))
    assertEquals(step(true)(append), progress -> (0L, 0L))
    val seal = (v: RetrievalUnit, p: HeldProof) => v.sealRestore(token, progress, 0)(Some(Auth), p)
    denied(seal)
    val (verified, sealCost) = step(true)(seal)
    assertEquals(sealCost, (4L, 4L))
    val last = (v: RetrievalUnit, p: HeldProof) => v.sealRestore(token, progress, verified.checked)(Some(Auth), p)
    denied(last)
    assert(step(true)(last)._1.sealedVersion)
    val switch = (v: RetrievalUnit, p: HeldProof) => v.restore(token)(Some(Auth), p)
    denied(switch)
    val (pin, switchCost) = step(true)(switch)
    assertEquals(switchCost, (7L, 7L))
    assertEquals(s.write(_.restore(token)(fail("receipt checked authority"), _ => fail("receipt checked proof"))), pin)
  }

  database.test("restore widens final fresh and carried leaf ends before testing the dense prefix") { db =>
    val s = new Session(db, "last-leaf")
    val size = RetrievalUnit.MaxManifestPieces
    val declared = StageProgress(size, RetrievalChecks.hash("header-only restore"))
    val spec = RestoreSpec(s.target("large", Mode, declared, None), HeldPublication("legacy", Source, s.life,
      ManifestPin("large", "sealed-export"), Owners, Some(Owner), LexicalRule.id, Mode, size, declared.digest), "checkpoint")
    val token = s.write(_.beginRestore(spec)(Some(Auth), authorize(spec)))
    val last = (size - 1) / StagedView.PageRows * StagedView.PageRows
    assertEquals(last -> size, 999424 -> 1000000)
    val tail = Vector.tabulate(size - last)(n => RestorePiece(InputChunk(s"id-$n", "alpha", provenance), HeldOrdinal.Dense, Some(vector)))
    def append(part: RestorePart): StageProgress = s.write(_.restorePart(token, part)(Some(Auth), authorize(spec)))
    refusal("conflict")(append(RestorePart.Chunks(last, tail)))
    refusal("invalid")(append(RestorePart.Chunks(last + 1, tail)))
    refusal("invalid")(append(RestorePart.Chunks(Int.MaxValue, tail)))
    refusal("conflict")(append(RestorePart.Carried(last, tail.size, last)))
    refusal("invalid")(append(RestorePart.Carried(last, tail.size + 1, last)))
    refusal("invalid")(append(RestorePart.Carried(Int.MaxValue, tail.size, 0)))
    assertEquals(s.read(_.stageStatus(token.stage)), StageStatus(StageProgress.Empty, None, None))
    assertEquals(s.read(_.manifestHead(Source)), None)
  }

  database.test("restore refuses oversize fresh and carried pages, and export admits projected BSON before reading vectors") { db =>
    val s = new Session(db, "page-bounds")
    val count = StagedView.PageRows + 1
    val data = Vector.tabulate(count)(n => RestorePiece(InputChunk(s"id-$n", "alpha", provenance), HeldOrdinal.Dense, Some(vector)))
    val spec = s.spec("bounded", data, Mode, Mode, None)
    val token = s.write(_.beginRestore(spec)(Some(Auth), authorize(spec)))
    val refusal = Some(UnavailableReason.CapacityExceeded)
    def tooLarge(op: => Any): Unit = assertEquals(intercept[RetrievalError](op).reason, refusal)
    val status = s.read(_.stageStatus(token.stage))
    tooLarge(s.write(_.restorePart(token, RestorePart.Chunks(0, data))(Some(Auth), authorize(spec))))
    assertEquals(s.read(_.stageStatus(token.stage)), status)
    val first = data.take(StagedView.PageRows)
    val tail = data.drop(first.size)
    s.write(_.restorePart(token, RestorePart.Chunks(0, first))(Some(Auth), authorize(spec)))
    val digest = s.write(_.restorePart(token, RestorePart.Chunks(first.size, tail))(Some(Auth), authorize(spec)))
    s.seal(spec, token, digest)
    val pin = s.write(_.restore(token)(Some(Auth), authorize(spec)))
    tooLarge(s.readHeld(pin, count))
    val smallRead = new MongoRetrieval(s.index.namespace, Some(profile), CandidatePolicy.candidatesPerLeg, s.index.preferences,
      RetrievalLimits.production, SearchLimits(SearchLimits.MaxCandidates, 8L * 1024), RetrievalLayout.Manifest)
    val acceptedProof: HeldProof = {
      case HeldAccess.Export(h) => h.pin == pin && h.contentDigest == digest.digest
      case _ => false
    }
    def readHeld(n: Int): PublishedVectors = s.store.read(unit => smallRead.reads(unit).publishedVectors(Source, pin, 0, n, Deadline)(acceptedProof))
    assertEquals(readHeld(1).pieces.map(_.chunkId), Vector(data.head.chunk.id))
    tooLarge(readHeld(first.size))
    val child = s.spec("carried", data, Mode, Mode, Some(pin))
    val continued = s.write(_.beginRestore(child)(Some(Auth), authorize(child)))
    tooLarge(s.write(_.restorePart(continued, RestorePart.Carried(0, count, 0))(Some(Auth), authorize(child))))
    assertEquals(s.read(_.stageStatus(continued.stage)), status)
  }

  database.test("restore conflicts atomically with another store's install, purge, opt-out and opt-in commits") { db =>
    val offered = pieces(vector)
    Vector("install", "purge", "opt-out", "opt-in").foreach { winner =>
      val s = new Session(db, winner)
      val other = db.store()
      s.store.write(s.choose(_, if (winner == "opt-in") IndexingChoice.Disable else IndexingChoice.Enable))
      val spec = s.spec("restore", offered, Mode, Mode, None)
      val token = s.prepare(spec, RestorePart.Chunks(0, offered))
      val ordinary = if (winner == "install") {
        val chunk = InputChunk("ordinary", "alpha", provenance)
        val expected = StageProgress.append(StageProgress.Empty, chunk, Some(vector))
        val plan = s.target("ordinary", Mode, expected, None)
        val stage = s.write(_.beginStage(plan)(Some(Auth)))
        assertEquals(s.write(_.stagePart(stage, StagePart.Chunks(0, Vector(chunk), Vector(Some(vector))))(Some(Auth))), expected)
        val first = s.write(_.sealStage(stage, expected, 0)(Some(Auth)))
        assert(s.write(_.sealStage(stage, expected, first.checked)(Some(Auth))).sealedVersion)
        Some(stage)
      } else None
      val (entered, release) = (new CountDownLatch(1), new CountDownLatch(1))
      val result = new FutureTask(() => intercept[StorageFailure] {
        s.store.write { unit =>
          MongoRetrieval.joint(unit, Vector(s.index)) { views =>
            views.head.restore(token)(Some(Auth), access => {
              entered.countDown()
              assert(release.await(JoinSeconds, TimeUnit.SECONDS))
              access == HeldAccess.Import(spec)
            })
          }
        }
      }.failureClass)
      val thread = new Thread(result, s"restore-race-$winner")
      thread.setDaemon(true)
      thread.start()
      val pin = try {
        assert(entered.await(JoinSeconds, TimeUnit.SECONDS))
        winner match {
          case "install" => Some(other.write(unit => s.index.on(unit).installStage(ordinary.get)(Some(Auth))))
          case "purge" => other.write(unit => s.index.on(unit).purgeManifest(Source, s.life)); None
          case "opt-out" => other.write(s.choose(_, IndexingChoice.Disable)); None
          case "opt-in" => other.write(s.choose(_, IndexingChoice.Enable)); None
        }
      } finally release.countDown()
      assertEquals(result.get(JoinSeconds, TimeUnit.SECONDS), StorageFailureClass.ConflictWithWriter)
      assertEquals(s.read(_.manifestHead(Source)).map(_.pin), pin)
      refusal(if (winner == "install") "conflict" else "stale-claim")(s.write(_.restore(token)(Some(Auth), authorize(spec))))
      if (winner != "purge") assertEquals(s.read(_.stageStatus(token.stage)).installed, None)
      else assertEquals(s.read(_.incarnation(Source)), Incarnation(s.life.epoch + 1L, false))
      assertEquals(s.read(_.search(query(RetrievalMode.Semantic), Some(vector))).hits.map(_.chunk.id), ordinary.toList.map(_ => "ordinary"))
    }
  }

  database.test("nonservable held origins stay behind admission; exact single and half bits survive carry without selecting WordsOnly vectors") { db =>
    val single = List(0.123456789f.toDouble, -0.0, 1e-20f.toDouble)
    val half = List(0x3555, 0x8000, 0x0401).map(n => java.lang.Float.float16ToFloat(n.toShort).toDouble)
    Vector(ManifestVectorForm.Float32 -> single, ManifestVectorForm.Float16 -> half).foreach { (form, components) =>
      val s = new Session(db, form.toString)
      val holding: ManifestMode.Vectors = ManifestMode.Vectors(profile, form)
      val offered = pieces(components)
      s.store.write(s.choose(_, IndexingChoice.Disable))
      val spec = s.spec("off", offered, holding, holding, None)
      val token = s.prepare(spec, RestorePart.Chunks(0, offered))
      val pin = s.write(_.restore(token)(Some(Auth), authorize(spec)))
      val sem = query(RetrievalMode.Semantic)
      val lex = query(RetrievalMode.Lexical).copy(text = "alpha")
      def rank(mode: RetrievalMode, reach: HybridReach) = RankRequest(sem.scope, mode, Some(LexicalRule.compileWeb("alpha")), Vector.empty,
        reach, WordCandidates.AllMatches, SemanticWindow.Sources, RankRequest.SemanticScan.BestEffort, SourceOrder.Encoded, 2,
        RankPage.WholeWindow, Deadline)
      s.read { r =>
        assert(!r.visible(lex, Source)); assert(!r.visible(sem, Source))
        assertEquals(r.search(lex, None).hits, Nil)
        assertEquals(r.search(sem, Some(vector)).hits, Nil)
        assertEquals(r.rank(rank(RetrievalMode.Hybrid, HybridReach.Every), Some(vector)).refs, Nil)
        Vector(ValueCorpus.Heads, ValueCorpus.Publications).foreach { corpus =>
          assertEquals(r.values(ValuesQuery(lex.scope, corpus, Name, ValueOrder.ByValue, None, None, 2, ValuesBudget.Unrestricted)), Nil)
          assertEquals(r.facets(FacetsQuery(lex.scope, corpus, Vector(FacetField(1, Name, 2)), ValuesBudget.Unrestricted)), Nil)
          val members = MembersRequest(lex.scope, corpus, Vector(MemberClause(LexicalRule.compileTerm(Vector("alpha")), Vector.empty, Vector.empty)),
            SourceOrder.Encoded, Deadline)
          assertEquals(r.members(members, Vector.empty[MemberRef])(_ :+ _), Vector.empty)
        }
      }
      assertEquals(s.readHeld(pin, 2).pieces.map(v => bits(v.components)), Vector.fill(2)(bits(components)))
      s.store.write(s.choose(_, IndexingChoice.Enable))
      s.read { r =>
        val hit = r.search(sem, Some(vector)).hits.head
        assertEquals(hit.chunk.id, "known")
        assert(r.visible(sem, hit)); assert(r.visible(lex, Source))
        val first = r.rank(rank(RetrievalMode.Semantic, HybridReach.Embedded), Some(vector)).refs.head
        assertEquals((first.chunkId, first.ordinal), ("known", 1))
      }
      val parked = s.spec("words-with-held-vectors", offered.reverse, ManifestMode.WordsOnly, holding, Some(pin))
      // Carry one range twice, shifting both logical slots without touching origin components.
      val child = s.write(_.beginRestore(parked)(Some(Auth), authorize(parked)))
      s.write(_.restorePart(child, RestorePart.Carried(0, 1, 1))(Some(Auth), authorize(parked)))
      val swapped = s.write(_.restorePart(child, RestorePart.Carried(1, 1, 0))(Some(Auth), authorize(parked)))
      s.seal(parked, child, swapped)
      val next = s.write(_.restore(child)(Some(Auth), authorize(parked)))
      assertEquals(s.readHeld(next, 2).pieces.map(p => (p.slot, p.ordinal, bits(p.components))),
        offered.reverse.zipWithIndex.map((p, n) => (n, p.ordinal, bits(components))))
      assertEquals(s.write(_.claim(30, java.time.Instant.now())), None)
      s.read { r =>
        assert(!r.visible(sem, Source)); assert(r.visible(lex, Source))
        assertEquals(r.search(sem, Some(vector)).hits, Nil)
        assertEquals(r.rank(rank(RetrievalMode.Semantic, HybridReach.Embedded), Some(vector)).refs, Nil)
        val word = r.rank(rank(RetrievalMode.Hybrid, HybridReach.Every), Some(vector)).refs
        assertEquals(word.map(_.chunkId), List("known", "unknown"))
        assert(word.forall(_.distance.isEmpty))
      }
    }
  }
}
