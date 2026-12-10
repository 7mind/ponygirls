package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import ponygirls.clickhouse.*
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.{field, profile, provenance, query, vector}
import ponygirls.retrieval.lexical.{LexicalRule, TermPlan, WordCandidates}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

final class ClickHouseHeldPublicationSuite extends ServerSuite {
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
  private def session(db: TestDatabase, configured: Option[RetrievalProfile])(work: (Session, RecordingWire) => Unit): Unit = {
    val index = new ClickHouseRetrieval("held", configured, 10, Some(pref), RetrievalLayout.Manifest)
    val wire = new RecordingWire(db.wire())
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
