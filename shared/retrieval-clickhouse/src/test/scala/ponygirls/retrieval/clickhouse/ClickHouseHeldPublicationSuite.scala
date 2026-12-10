package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import ponygirls.clickhouse.*
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.{field, profile, provenance, query, vector}
import ponygirls.retrieval.lexical.{LexicalRule, TermPlan, WordCandidates}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*

final class ClickHouseHeldPublicationSuite extends ServerSuite with SentStatements {
  private val source = "session"
  private val owner = "owner"
  private val owners = Set(owner)
  private val authority = Some(ManifestAuthority("build", Some("run")))
  private val mode: ManifestMode.Vectors = ManifestMode.Vectors(profile, ManifestVectorForm.Float32)
  private val metadata = ManifestDescription(Vector.empty, Set("reader"), eligible = true, archived = false, None)
  private val pair = ProjectionAttribute(field, AttributeValue("retained"))
  private val policyKind = "test.held-policy"
  private val policyPrefix = "policy/"
  private val pref = PreferenceRows(policyKind, policyPrefix, identity, "n1", "n2", defaultEnabled = true)
  private val crash = new IllegalStateException("source export no longer authoritative")
  private val wanted = Some(vector)
  private val word = LexicalRule.compileWeb("alpha")
  private val data = Vector(
    RestorePiece(InputChunk("unknown", "alpha", provenance), HeldOrdinal.Legacy(None), Some(List(0.75, -0.0, 0.5))),
    RestorePiece(InputChunk("known", "alpha", provenance), HeldOrdinal.Legacy(Some(Int.MaxValue)), Some(List(0.75, -0.0, 0.5))))

  private def bits(d: List[Double]): List[Long] = d.map(java.lang.Double.doubleToRawLongBits)
  private def policy(engine: ClickHouseEngine, enabled: Boolean, epoch: Long): Unit =
    engine.write(_.put(Row(policyKind, policyPrefix + owner, "", Columns.empty.copy(n1 = if (enabled) 1L else 0L, n2 = epoch)))).unsafeRunSync()

  private final class Session(val engine: ClickHouseEngine, val index: ClickHouseRetrieval) {
    def unit[A](f: RetrievalUnit => A): A = index.units(engine).unit(f).unsafeRunSync()
    def read[A](f: RetrievalReads => A): A = index.units(engine).read(f).unsafeRunSync()
    def head: Option[ManifestHead] = read(_.manifestHead(source))
    def target(version: String, installAs: ManifestMode, size: Int, digest: String, parent: Option[ManifestPin]): StageSpec = unit { u =>
      val life = u.incarnation(source)
      val expected = u.manifestHead(source)
      val d = u.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(version, expected, owners), s"metadata-$version", metadata, 1))
      u.appendDescription(d, 0, Vector(pair))
      StageSpec(source, life, version, expected, authority.get, LexicalRule.id, installAs, size, d, owners, Some(owner), parent, digest, None)
    }
    def spec(version: String, pieces: Vector[RestorePiece], binding: ManifestMode.Vectors, installAs: ManifestMode): RestoreSpec = {
      val progress = pieces.foldLeft(StageProgress.Empty)(HeldProgress.append)
      val held = HeldPublication("legacy", "source", Incarnation(4L, true), ManifestPin("exported", "immutable-pin"), owners, Some(owner),
        LexicalRule.id, binding, progress.next, progress.digest)
      RestoreSpec(target(version, installAs, progress.next, progress.digest, None), held, "signed-export")
    }
    def begin(s: RestoreSpec): RestoreToken = unit(_.beginRestore(s)(authority, imported(s)))
    def prepare(s: RestoreSpec, pieces: Vector[RestorePiece]): RestoreToken = {
      val t = begin(s)
      val p = unit(_.restorePart(t, RestorePart.Chunks(0, pieces))(authority, imported(s)))
      assert(unit(_.sealRestore(t, p, 0)(authority, imported(s))).sealedVersion)
      t
    }
    def exported(pin: ManifestPin, s: RestoreSpec, count: Int): PublishedVectors = read { u =>
      val publication = s.held.copy(namespace = index.namespace, source = source, incarnation = u.incarnation(source), pin = pin)
      u.publishedVectors(source, pin, 0, count, ReadDeadline.StoreDefault)(_ == HeldAccess.Export(publication))
    }
    def ordinaryPrepared(version: String): StageToken = {
      val progress = StageProgress.append(StageProgress.Empty, data.head.chunk, wanted)
      val spec = target(version, mode, 1, progress.digest, None)
      val t = unit(_.beginStage(spec)(authority))
      assertEquals(unit(_.stagePart(t, StagePart.Chunks(0, Vector(data.head.chunk), Vector(wanted)))(authority)), progress)
      assert(unit(_.sealStage(t, progress, 0)(authority)).sealedVersion)
      t
    }
  }
  private def imported(s: RestoreSpec): HeldProof = _ == HeldAccess.Import(s)
  private def session(db: TestDatabase, configured: Option[RetrievalProfile])(work: (Session, RecordingWire) => Unit): Unit =
    sessionOn(db, configured, db.wire())(work)
  private def sessionOn(db: TestDatabase, configured: Option[RetrievalProfile], transport: Wire)(work: (Session, RecordingWire) => Unit): Unit = {
    val index = new ClickHouseRetrieval("held", configured, 10, Some(pref), RetrievalLayout.Manifest)
    val wire = new RecordingWire(transport)
    run(Engines.over(db, Engines.Units, wire).evalTap(_.createTables(index.tables)).use { engine => IO.blocking {
      val s = new Session(engine, index)
      s.unit(_.createIncarnation(source, Incarnation.Initial)(true))
      work(s, wire)
    } })
  }
  private def inserts(wire: RecordingWire): Int = wire.requests.count(_.query.exists { case (key, text) =>
    key == "query" && (text.startsWith("INSERT INTO retrieval_manifest_") || text.startsWith("INSERT INTO control "))
  })

  store.test("each restore phase consults a fresh proof before its first write, but the current receipt does not") { db =>
    session(db, Some(profile)) { (s, wire) =>
      val spec = s.spec("target", data, mode, mode)
      var calls = 0
      def phase[A](refuse: Boolean)(action: HeldProof => A): A = {
        val before = inserts(wire)
        val probes = calls
        val result = try Right(action { access =>
          assertEquals(inserts(wire), before)
          calls += 1
          assertEquals(access, HeldAccess.Import(spec))
          if (refuse) throw crash else true
        }) catch { case e: RetrievalError => Left(e) }
        assertEquals(calls, probes + 1)
        if (refuse) assertEquals(inserts(wire), before)
        result.fold(throw _, identity)
      }
      def prepare(proof: HeldProof): RestoreToken = s.unit(_.beginRestore(spec)(authority, proof))
      assertEquals(intercept[RetrievalError](phase(true)(prepare)).code, "stale-claim")
      val token = phase(false)(prepare)
      assertEquals(phase(false)(prepare), token)
      val changed = spec.copy(checkpoint = "new-export")
      assertEquals(intercept[RetrievalError](s.unit(_.beginRestore(changed)(authority, imported(changed)))).code, "conflict")
      def append(proof: HeldProof): StageProgress = s.unit(_.restorePart(token, RestorePart.Chunks(0, data))(authority, proof))
      assertEquals(intercept[RetrievalError](phase(true)(append)).code, "stale-claim")
      assertEquals(s.read(_.stageStatus(token.stage)).appended, StageProgress.Empty)
      val p = phase(false)(append)
      def seal(proof: HeldProof): SealProgress = s.unit(_.sealRestore(token, p, 0)(authority, proof))
      assertEquals(intercept[RetrievalError](phase(true)(seal)).code, "stale-claim")
      assertEquals(s.read(_.stageStatus(token.stage)).verification, None)
      assert(phase(false)(seal).sealedVersion)
      def install(proof: HeldProof): ManifestPin = s.unit(_.restore(token)(authority, proof))
      assertEquals(intercept[RetrievalError](phase(true)(install)).code, "stale-claim")
      assertEquals(s.head, None)
      val pin = phase(false)(install)
      s.unit(u => u.describeManifest(source, u.manifestHead(source).get, metadata.copy(audience = Set("new-reader"))))
      val before = inserts(wire)
      assertEquals(s.unit(_.restore(token)(fail("receipt checked authority"), _ => fail("receipt checked proof"))), pin)
      assertEquals(inserts(wire), before)
    }
  }

  store.test("a restore can stage under no profile; live consent and the install binding gate every serving leg") { db =>
    session(db, None) { (s, _) =>
      policy(s.engine, false, 1L)
      val spec = s.spec("retained", data, mode, mode)
      val t = s.prepare(spec, data)
      val pin = s.unit(_.restore(t)(authority, imported(spec)))
      val compatible = new ClickHouseRetrieval(s.index.namespace, Some(profile), 10, Some(pref), RetrievalLayout.Manifest)
      s.engine.createTables(compatible.tables).unsafeRunSync()
      val reader = new Session(s.engine, compatible)
      val semantic = query(RetrievalMode.Semantic)
      val lexical = query(RetrievalMode.Lexical)
      val rank = RankRequest(lexical.scope, RetrievalMode.Hybrid, Some(word), Vector.empty, HybridReach.Every,
        WordCandidates.AllMatches, SemanticWindow.Chunks, RankRequest.SemanticScan.BestEffort, SourceOrder.Utf8, 2, RankPage.Page(0, 10), ReadDeadline.StoreDefault)
      val values = ValuesQuery(lexical.scope, ValueCorpus.Publications, field, ValueOrder.ByValue, None, None, 10, ValuesBudget.Unrestricted)
      val facets = FacetsQuery(lexical.scope, ValueCorpus.Publications, Vector(FacetField(0, field, 10)), ValuesBudget.Unrestricted)
      val members = MembersRequest(lexical.scope, ValueCorpus.Publications, Vector(MemberClause(TermPlan(word, Vector.empty), Vector.empty, Vector.empty)), SourceOrder.Utf8, ReadDeadline.StoreDefault)
      reader.read { u =>
        for (q <- List(semantic, lexical, query(RetrievalMode.Hybrid))) {
          assert(!u.visible(q, source))
          assertEquals(u.search(q, if (q.mode == RetrievalMode.Lexical) None else wanted).hits, Nil)
        }
        assertEquals(u.rank(rank, wanted).refs, Nil)
        for (corpus <- List(ValueCorpus.Heads, ValueCorpus.Publications)) {
          assertEquals(u.members(members.copy(corpus = corpus), Vector.empty[MemberRef])(_ :+ _), Vector.empty)
          assertEquals(u.values(values.copy(corpus = corpus)), Nil)
          assertEquals(u.facets(facets.copy(corpus = corpus)), Nil)
        }
      }
      assertEquals(s.exported(pin, spec, 2).pieces.map(v => bits(v.components)), data.map(v => bits(v.components.get)))
      policy(s.engine, true, 2L)
      reader.read { u =>
        val ranked = u.rank(rank, wanted).refs
        assertEquals(ranked.map(r => (r.ordinal, r.chunkId)), List(1 -> "known", 0 -> "unknown"))
        assert(ranked.forall(r => r.distance.nonEmpty && r.publication.contains(pin.id)))
        val hits = u.search(semantic, wanted).hits
        assertEquals(hits.map(_.chunk.id), List("known"))
        assert(hits.forall(h => h.generation == pin.id && u.visible(semantic, h)))
        assertEquals(u.search(lexical, None).hits.map(_.chunk.id), List("known"))
        assertEquals(u.members(members, Vector.empty[MemberRef])(_ :+ _).map(_.matches.head.ordinal), Vector(0))
        assertEquals(u.values(values), List(ValueCount(pair.value, 1L)))
        assertEquals(u.facets(facets), List(FacetValueCount(0, 1, pair.value, 1L)))
      }
      assertEquals(reader.exported(pin, spec, 2).pieces.map(v => bits(v.components)), data.map(v => bits(v.components.get)))
      assertEquals(reader.unit(_.claim(30, java.time.Instant.EPOCH)), None)
      val words = reader.spec("parked", data, mode, ManifestMode.WordsOnly)
      val parked = reader.prepare(words, data)
      val wordPin = reader.unit(_.restore(parked)(authority, imported(words)))
      reader.read { u =>
        assertEquals(u.search(semantic, wanted).hits, Nil)
        assertEquals(u.rank(rank.copy(reach = HybridReach.Embedded), wanted).refs, Nil)
        val wordRefs = u.rank(rank, wanted).refs
        assertEquals(wordRefs.map(_.chunkId), List("known", "unknown"))
        assert(wordRefs.forall(_.distance.isEmpty))
      }
      assertEquals(reader.exported(wordPin, words, 2).pieces.map(v => bits(v.components)), data.map(v => bits(v.components.get)))
    }
  }

  store.test("an ordinary child carries clipped exact half bits and the explicit tie key from a restored origin") { db =>
    session(db, Some(profile)) { (s, _) =>
      val half = List(0x0001, 0x8000, 0x3555).map(n => java.lang.Float.float16ToFloat(n.toShort).toDouble)
      val binding = mode.copy(form = ManifestVectorForm.Float16)
      val input = data.map(_.copy(components = Some(half)))
      val spec = s.spec("half", input, binding, binding)
      val t = s.prepare(spec, input)
      val pin = s.unit(_.restore(t)(authority, imported(spec)))
      val slice = s.read(_.manifestPieces(source, pin, 1, 1)).head
      val digest = StageProgress.combine(StageProgress.Empty, slice.digest)
      val target = s.target("child", binding, 1, digest.digest, Some(pin))
      val child = s.unit(_.beginStage(target)(authority))
      assertEquals(s.unit(_.stagePart(child, StagePart.Carried(0, 1, 1))(authority)), digest)
      assert(s.unit(_.sealStage(child, digest, 0)(authority)).sealedVersion)
      val current = s.unit(_.installStage(child)(authority))
      val single = s.exported(current, spec.copy(held = spec.held.copy(chunkCount = 1, contentDigest = digest.digest)), 1).pieces.head
      assertEquals((single.slot, single.ordinal, bits(single.components)), (0, input.last.ordinal, bits(half)))
    }
  }

  store.test("another committed ordinary switch, purge or off-on invalidates the restore snapshot and leaves no partial switch") { db =>
    session(db, Some(profile)) { (s, _) =>
      Engines.engine(db, Engines.Units).use { other => IO.blocking {
        val contender = new Session(other, s.index)
        def race(version: String, refusal: String)(win: => Unit): Unit = {
          val spec = s.spec(version, data, mode, mode)
          val t = s.prepare(spec, data)
          val conflict = intercept[StorageFailure](s.unit { u =>
            // Both run against real engine slots; let the other engine finish after this unit acquired its snapshot.
            assertEquals(u.manifestHead(source), spec.target.expected)
            win
            u.restore(t)(authority, imported(spec))
          })
          assertEquals(conflict.failureClass, StorageFailureClass.ConflictWithWriter)
          assertEquals(intercept[RetrievalError](s.unit(_.restore(t)(authority, imported(spec)))).code, refusal)
        }
        val old = s.ordinaryPrepared("ordinary")
        var won = Option.empty[ManifestPin]
        race("racing-install", "conflict") { won = Some(contender.unit(_.installStage(old)(authority))) }
        assertEquals(s.head.map(_.pin), won)
        race("racing-opt-out", "stale-claim") { policy(other, false, 1L) }
        assertEquals(s.head.map(_.pin), won)
        race("racing-opt-in", "stale-claim") { policy(other, true, 2L) }
        assertEquals(s.head.map(_.pin), won)
        race("racing-purge", "stale-claim") { contender.unit(_.purgeManifest(source, old.incarnation)) }
        assertEquals(s.head, None)
      } }.unsafeRunSync()
    }
  }

  store.test("equal legacy ordinals use the same chunk-ID order in search and in rank") { db =>
    session(db, Some(profile)) { (s, _) =>
      val supplementary = new String(Character.toChars(0x10000))
      val input = Vector("\ue000", supplementary).map(id => RestorePiece(InputChunk(id, "alpha", provenance), HeldOrdinal.Legacy(None), wanted))
      val spec = s.spec("tie", input, mode, mode)
      val t = s.prepare(spec, input)
      s.unit(_.restore(t)(authority, imported(spec)))
      val index = new ClickHouseRetrieval(s.index.namespace, Some(profile), 1, Some(pref), RetrievalLayout.Manifest)
      new Session(s.engine, index).read { u =>
        val selected = List(RetrievalMode.Lexical, RetrievalMode.Semantic, RetrievalMode.Hybrid).map { mode =>
          val q = query(mode)
          val v = Option.when(mode != RetrievalMode.Lexical)(vector)
          val request = RankRequest(q.scope, mode, Option.when(mode != RetrievalMode.Semantic)(word), Vector.empty, HybridReach.Embedded,
            WordCandidates.AllMatches, SemanticWindow.Sources, RankRequest.SemanticScan.BestEffort, SourceOrder.Utf8, 1, RankPage.Page(0, 1), ReadDeadline.StoreDefault)
          (u.search(q, v).hits.map(_.chunk.id), u.rank(request, v).refs.map(_.chunkId))
        }
        assertEquals(selected, List.fill(3)((List(supplementary), List(supplementary))))
      }
    }
  }

  store.test("a held page larger than the engine answer bound is refused without exchanging payload") { db =>
    val bytes = 1024L * 1024
    val dimensions = 768
    val wide = profile.copy(space = profile.space.copy(dimensions = dimensions))
    val binding: ManifestMode.Vectors = ManifestMode.Vectors(wide, ManifestVectorForm.Float32)
    val components = Some(List.fill(dimensions)(0.75))
    val input = Vector.tabulate(256)(n => RestorePiece(InputChunk(s"id-$n", "alpha", provenance), HeldOrdinal.Dense, components))
    session(db, Some(wide)) { (s, _) =>
      val spec = s.spec("wide", input, binding, binding).copy(checkpoint = "sealed-export-" + "x" * 2048)
      val t = s.prepare(spec, input)
      val pin = s.unit(_.restore(t)(authority, imported(spec)))
      val verify: HeldProof = _ == HeldAccess.Export(spec.held.copy(namespace = s.index.namespace, source = source, incarnation = t.stage.incarnation, pin = pin))
      val configured = Engines.config(db, Engines.Units).copy(maxAnswerBytes = bytes)
      // Record the real exchange, with the client's production transport enforcing the configured bound.
      val http = HttpWire(configured.endpoint, configured.connectTimeout, configured.maxAnswerBytes)
      val observed = new RecordingWire(http)
      try HeldReadEngine.over(observed, configured).use { engine => IO.blocking {
        def page(u: RetrievalReads, size: Int) = u.publishedVectors(source, pin, 0, size, ReadDeadline.StoreDefault)(verify)
        List[() => PublishedVectors](
          () => s.index.units(engine).read(page(_, input.size)).unsafeRunSync(),
          () => engine.write(view => ClickHouseRetrieval.joint(view)(joint => page(joint.view(s.index), input.size))).unsafeRunSync()
        ).foreach { call =>
          val before = observed.requests.size
          assertEquals(intercept[RetrievalError](call()).reason, Some(UnavailableReason.CapacityExceeded))
          assert(!observed.requests.drop(before).exists(req => statement(req).contains("FROM joined WHERE measured")))
        }
        val fitting = 64
        val pageRead = s.index.units(engine).read(page(_, fitting)).unsafeRunSync()
        assertEquals(pageRead.pieces.map(_.chunkId), input.take(fitting).map(_.chunk.id))
      } }.unsafeRunSync() finally http.close()
      ClickHouseEngine.resource(configured.copy(maxAnswerBytes = 1024L)).use { engine => IO.blocking {
        val refused = intercept[RetrievalError](s.index.units(engine).read { u =>
          u.publishedVectors(source, pin, 0, 1, ReadDeadline.StoreDefault)(_ => fail("oversized header reached proof"))
        }.unsafeRunSync())
        assertEquals(refused.reason, Some(UnavailableReason.CapacityExceeded))
      } }.unsafeRunSync()
    }
  }

  store.test("timed export stops after a late missing binding and bounds every populated metadata request") { db =>
    val index = new ClickHouseRetrieval("empty", None, 1, None, RetrievalLayout.Manifest)
    val real = db.wire()
    val late = 1100.millis
    val within = 1.second
    val delayed = new RecordingWire(request => {
      val reply = real.send(request)
      if (request.query.exists((name, value) => (name == "param_kind" || name == "param_snapshot_kind_0") && value == Names.Rule))
        Thread.sleep(late.toMillis)
      reply
    })
    val pin = ManifestPin("unknown", "unknown")
    run(Engines.over(db, Engines.Units, delayed).use { engine => IO.blocking {
      val before = delayed.requests.size
      val error = intercept[RetrievalError](index.units(engine).read(_.publishedVectors(source, pin, 0, 1, ReadDeadline.Within(within))(_ => true)).unsafeRunSync())
      assertEquals(error.reason, Some(UnavailableReason.DeadlineExceeded))
      val sent = delayed.requests.drop(before).map(named).filterNot(_ == Floor)
      assertEquals(sent, List("opening read", s"statement over ${Names.Rule}"))
    } })
    session(db, Some(profile)) { (s, wire) =>
      val spec = s.spec("deadline", data, mode, mode)
      val t = s.prepare(spec, data)
      val current = s.unit(_.restore(t)(authority, imported(spec)))
      val before = wire.requests.size
      assertEquals(s.read(_.publishedVectors(source, current, 0, data.size, ReadDeadline.Within(5.seconds))(_ => true)).pieces.size, data.size)
      val reads = wire.requests.drop(before).filterNot(req => Set("opening read", Floor)(named(req)))
      assertEquals(reads.map(named), List(Names.Rule, ManifestRows.Head, ManifestRows.Life, ManifestRows.Stage, ManifestRows.Range, ManifestRows.Range)
        .map(kind => s"statement over $kind"))
      assert(reads.forall(_.query.exists((name, value) => name == "max_execution_time" && value.toDouble <= 5.0)))
      val direct = new ClickHouseRetrieval("empty", None, 1, None)
      val at = wire.requests.size
      assertEquals(intercept[RetrievalError](direct.units(s.engine).read(_.publishedVectors(source, current, 0, 1, ReadDeadline.Within(5.seconds))(_ => true)).unsafeRunSync()).code, "config")
      assertEquals(wire.requests.drop(at).map(named), List("opening read"))
    }
  }

  store.test("a missing successful aggregate response cannot return a short held page") { db =>
    val real = db.wire()
    val failAt = new java.util.concurrent.atomic.AtomicInteger(-1)
    val slices = new java.util.concurrent.atomic.AtomicInteger
    val disconnected = new java.util.concurrent.atomic.AtomicBoolean(false)
    val transport: Wire = request => {
      if (statement(request).contains("FROM joined WHERE measured")) {
        if (disconnected.get()) throw WireLost(WireLost.Reason.Connection)
        if (slices.getAndIncrement() == failAt.get()) Engines.answered(request, "") else real.send(request)
      } else real.send(request)
    }
    sessionOn(db, Some(profile), transport) { (s, _) =>
      val spec = s.spec("two-ranges", data, mode, mode)
      val token = s.begin(spec)
      data.zipWithIndex.foreach { (p, first) => s.unit(_.restorePart(token, RestorePart.Chunks(first, Vector(p)))(authority, imported(spec))) }
      val progress = StageProgress(data.size, spec.held.contentDigest)
      val next = s.unit(_.sealRestore(token, progress, 0)(authority, imported(spec)))
      assert(s.unit(_.sealRestore(token, progress, next.checked)(authority, imported(spec))).sealedVersion)
      val pin = s.unit(_.restore(token)(authority, imported(spec)))
      for (missing <- 0 until 2) {
        slices.set(0); failAt.set(missing)
        val reason = intercept[RetrievalError](s.exported(pin, spec, 2)).reason
        assertEquals(reason, Some(UnavailableReason.Incomplete))
      }
      failAt.set(-1)
      assertEquals(s.exported(pin, spec, 2).pieces.map(_.chunkId), data.map(_.chunk.id))
      disconnected.set(true)
      assertEquals(intercept[ClickHouseFailure](s.exported(pin, spec, 2)).kind, ClickHouseFailure.Kind.Unavailable)
    }
  }

  store.test("ordinary stages seal and sample a 900000-byte chunk on a 1 MiB answer engine") { db =>
    val configured = Engines.config(db, Engines.Units).copy(maxAnswerBytes = 1024L * 1024)
    val index = new ClickHouseRetrieval("ordinary", None, 10, Some(pref), RetrievalLayout.Manifest)
    run(ClickHouseEngine.resource(configured).evalTap(_.createTables(index.tables)).use { engine => IO.blocking {
      val s = new Session(engine, index)
      s.unit(_.createIncarnation(source, Incarnation.Initial)(true))
      val chunk = InputChunk.withSegments("large", "x" * 900000, provenance, Vector("alpha"))
      val pieceDigest = StageProgress.pieceDigest(chunk, None)
      val progress = StageProgress.combine(StageProgress.Empty, pieceDigest)
      val spec = s.target("large", ManifestMode.WordsOnly, 1, progress.digest, None)
      val token = s.unit(_.beginStage(spec)(authority))
      assertEquals(s.unit(_.stagePart(token, StagePart.Chunks(0, Vector(chunk), Vector(None)))(authority)), progress)
      assert(s.unit(_.sealStage(token, progress, 0)(authority)).sealedVersion)
      val pin = s.unit(_.installStage(token)(authority))
      assertEquals(s.read(_.manifestPieces(source, pin, 0, 1)), Vector(ManifestPiece(0, chunk.id, pieceDigest, false)))
    } })
  }

  store.test("fresh seal and carried restore admit staged verification replies against the reading engine") { db =>
    val bytes = 1024L * 1024
    val dimensions = 768
    val wide = profile.copy(space = profile.space.copy(dimensions = dimensions))
    val binding: ManifestMode.Vectors = ManifestMode.Vectors(wide, ManifestVectorForm.Float32)
    val components = Some(List.fill(dimensions)(0.75))
    val input = Vector.tabulate(256)(n => RestorePiece(InputChunk(s"id-$n", "alpha", provenance), HeldOrdinal.Dense, components))
    session(db, Some(wide)) { (s, _) =>
      val configured = Engines.config(db, Engines.Units).copy(maxAnswerBytes = bytes)
      val http = HttpWire(configured.endpoint, configured.connectTimeout, configured.maxAnswerBytes)
      val oversized = new java.util.concurrent.atomic.AtomicInteger
      val disconnected = new java.util.concurrent.atomic.AtomicBoolean(false)
      val wire: Wire = request => {
        if (disconnected.get() && statement(request).contains(s"FROM ${Names.HeldVectors.name}")) throw WireLost(WireLost.Reason.Connection)
        val answer = http.send(request)
        if (answer.beyond) oversized.incrementAndGet()
        answer
      }
      try HeldReadEngine.over(wire, configured).use { engine => IO.blocking {
        val small = new Session(engine, s.index)
        def capacity(body: => Any): Unit =
          assertEquals(intercept[RetrievalError](body).reason, Some(UnavailableReason.CapacityExceeded))

        val spec = small.spec("fresh", input, binding, binding)
        val fresh = small.begin(spec)
        val progress = small.unit(_.restorePart(fresh, RestorePart.Chunks(0, input))(authority, imported(spec)))
        def seal(on: Session): SealProgress = on.unit(_.sealRestore(fresh, progress, 0)(authority, imported(spec)))
        capacity(seal(small))
        assertEquals(small.read(_.stageStatus(fresh.stage)).verification, None)
        disconnected.set(true)
        assertEquals(intercept[ClickHouseFailure](seal(small)).kind, ClickHouseFailure.Kind.Unavailable)
        disconnected.set(false)
        assertEquals(small.read(_.stageStatus(fresh.stage)).verification, None)
        assert(seal(s).sealedVersion)
        val parent = s.unit(_.restore(fresh)(authority, imported(spec)))

        val child = small.spec("carry", input, binding, binding)
        val fromParent = child.copy(target = child.target.copy(parent = Some(parent)))
        val carried = small.begin(fromParent)
        def append(count: Int): StageProgress = small.unit(_.restorePart(carried, RestorePart.Carried(0, count, 0))(authority, imported(fromParent)))
        capacity(append(input.size))
        assertEquals(small.read(_.stageStatus(carried.stage)).appended, StageProgress.Empty)
        assertEquals(append(64), input.take(64).foldLeft(StageProgress.Empty)(HeldProgress.append))

        val bulky = Vector(input.head.copy(chunk = InputChunk.withSegments("large-body", "x" * (bytes.toInt + 1), provenance, Vector("alpha"))))
        val body = small.spec("bulky", bulky, binding, binding)
        val t = small.begin(body)
        val p = small.unit(_.restorePart(t, RestorePart.Chunks(0, bulky))(authority, imported(body)))
        capacity(small.unit(_.sealRestore(t, p, 0)(authority, imported(body))))
        assertEquals(small.read(_.stageStatus(t.stage)).verification, None)
        assertEquals(oversized.get(), 0)
      } }.unsafeRunSync() finally http.close()
    }
  }

  store.test("a caught stage-recording refusal rolls back the companion switch and escapes joint scope unchanged") { db =>
    val real = db.wire()
    val ahead = new java.util.concurrent.atomic.AtomicLong
    val transport: Wire = request => {
      val floor = ahead.get()
      if (floor != 0L && named(request) == key("engine.floor"))
        Engines.answered(request, s"""{"seq":1,"key":"floor","deleted":0,"body":"2","s1":"3600000","s2":"$floor","n1":0,"n2":600000,"t1":0,"a1":[],"a2":[]}""")
      else real.send(request)
    }
    sessionOn(db, Some(profile), transport) { (left, wire) =>
      val right = new Session(left.engine, new ClickHouseRetrieval("right", Some(profile), 10, Some(pref), RetrievalLayout.Manifest))
      right.unit(_.createIncarnation(source, Incarnation.Initial)(true))
      val ready = left.ordinaryPrepared("companion")
      val spec = right.spec("open", data, mode, mode)
      val target = right.begin(spec)
      val before = wire.commits.size
      val floor = left.engine.read(_.stamp).unsafeRunSync() + 1.hour.toMillis
      ahead.set(floor)
      var caught = Option.empty[StageTooOld]
      val refused = intercept[StageTooOld](left.engine.write { view => ClickHouseRetrieval.joint(view) { joint =>
        joint.view(left.index).installStage(ready)(authority)
        assert(joint.view(left.index).manifestHead(source).nonEmpty)
        caught = Some(intercept[StageTooOld](joint.view(right.index).restorePart(target, RestorePart.Chunks(0, data))(authority, imported(spec))))
      } }.unsafeRunSync())
      assert(caught.exists(_ eq refused))
      assertEquals(refused.stageFloor, Some(floor))
      assert(refused.ahead > Duration.Zero)
      assertEquals(wire.commits.size, before)
      assertEquals(left.head, None)
      assertEquals(right.head, None)
      assertEquals(right.read(_.stageStatus(target.stage)).appended, StageProgress.Empty)
    }
  }

  store.test("restore append admits checkpoint and range before inserting either staged payload") { db =>
    session(db, Some(profile)) { (s, _) =>
      val spec = s.spec("budget", data, mode, mode)
      val t = s.begin(spec)
      val wire = new RecordingWire(db.wire())
      Engines.over(db, Engines.Units.copy(rows = 2), wire).use { small => IO.blocking {
        val narrow = new Session(small, s.index)
        val before = inserts(wire)
        val e = intercept[RetrievalError](narrow.unit { u =>
          val caught = intercept[RetrievalError](u.restorePart(t, RestorePart.Chunks(0, data))(authority, imported(spec)))
          assertEquals(caught.reason, Some(UnavailableReason.CapacityExceeded))
          assertEquals(u.stageStatus(t.stage).appended, StageProgress.Empty)
        })
        assertEquals(e.reason, Some(UnavailableReason.CapacityExceeded))
        assertEquals(inserts(wire), before)
        assertEquals(s.read(_.stageStatus(t.stage)).appended, StageProgress.Empty)
      } }.unsafeRunSync()
    }
  }
}
