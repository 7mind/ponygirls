package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesPreparationJournal.*
import chronicle.api.*
import java.time.Clock
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.clickhouse.{RecordingWire, Wire as NativeWire, WireAnswer, WireRequest}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*

final class ClickHouseManifestReadTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  private val none = SearchFilter(None, None, None, None, Nil)
  private val tagQuery = TagSearchQuery("", none, None, 100, SessionScope.none)
  private def lexical(text: String, limit: Int = 10) = SearchQuery(text, SearchMode.Lexical, none, limit, 0)
  private def measured(name: String)(run: ClickHouseFixture => Unit): Unit = {
    val initial = load
    val (_, elapsed) = timed(ClickHouseFixture(run))
    println(s"ClickHouse pieces reader: $name $elapsed ms (load $initial to $load)")
  }
  private final class Parked extends RuntimeException(null, null, false, false)
  private final case class Installed(attempt: Attempt, plan: PublicationPieces.Plan, pieces: Vector[PublicationPieces.Piece]) {
    def id: UUID = attempt.key.session
    def generation: UUID = plan.publication.generation
    def view: ContentView = ContentView(plan.publication.revision, Some(generation))
  }
  /** Deliberately not the standing adapter, which is not on this unit's base. */
  private final class StandingStandIn(result: () => EmbeddingStanding.Visible) extends EmbeddingStanding {
    def visible(reader: String): EmbeddingStanding.Visible = result()
    def archive: EmbeddingStanding.Archive = fail("not part of the MCP reader")
    def rebuilding: Boolean = fail("not part of the MCP reader")
    def status(reader: String, session: UUID): ArchiveStatus = fail("not part of the MCP reader")
  }
  private def intervalScan(request: WireRequest): Boolean = ClickHouseFixture.text(request).contains("FROM segments WHERE n1 <= {version:Int64}")
  private final class World(fixture: ClickHouseFixture, of: Config = config, profilePrefix: Boolean = false) {
    private val catalog = IndexProfileCatalog.current(of)
    private val gate = new UnitGate
    val writer = fixture.storage(fixture.engine(), of, fixture.limits, gate)
    writer.start(declared(of), _ => ())
    val writing = new ClickHouseSearchUnits(writer, catalog.preferred)
    // Same database, independently opened storage/engine for both reads and the account write at the fence.
    val wire = new RecordingWire(fixture.db.wire())
    val engine = fixture.over(_ => new NativeWire {
      def send(request: WireRequest): WireAnswer = {
        // Profile only the measured interval probe, not the fixture's other statements.
        val logged = if (profilePrefix && intervalScan(request))
          request.copy(query = request.query ++ List("log_queries" -> "1", "log_profile_events" -> "1")) else request
        wire.send(logged)
      }
    })
    val handle = fixture.storage(engine, of)
    val beside = fixture.storage(fixture.engine(), of)
    engine.createTables(writing.tables).unsafeRunSync()
    writer.writing(writing.initialize)
    var atFence: () => Unit = () => ()
    val events = scala.collection.mutable.ListBuffer.empty[String]
    var standing = EmbeddingStanding.Visible(false, EmbeddingProgress(1, 0, 0))
    private val reading = new ClickHouseSearchUnits(handle, catalog.preferred, () => atFence())
    val index: SearchIndex = new ClickHouseManifestSearch(handle, reading, catalog.preferred,
      _ => new StandingStandIn(() => standing), 15.seconds, Clock.systemUTC(), event => { events += event; () })

    /** Planted shared-index admission facts, paired with the real account graph. This is not a joined writer test. */
    def admission(shared: Boolean): Unit = {
      if (shared) ClickHouseAccountHooks.sharing(writer, "b", "a", enabled = true)
      writing.write { (_, pieces, _) =>
        List("a", "b").foreach { account =>
          pieces.setAdmissionEnabled(account, true)
          if (shared) pieces.setAdmissionMembership(account, "planted-group", true)
        }
      }
    }
    def request(owner: String, name: String, source: SourceIdentity = identity(), expected: Int = 0): UUID = {
      val r = revision(source, expected, List("m0" -> "message"))
      writer.ingest(owner, r.copy(metadata = r.metadata.copy(title = name, project = Some(name), tags = List(name)))).sessionId
    }
    def complete(claim: Claim, rows: ProblemRows): Installed = {
      gate.before = name => if (name == Units.PublishSwitch) throw new Parked
      try intercept[Parked](writer.publishProblems(claim, rows)) finally gate.before = _ => ()
      val reader = PublicationPieces.Target.Candidate(claim)
      val (plan, native, tags) = writing.readSnapshot { (view, _, _, _) => ClickHousePublicationPieces.read(view, writer) { pieces =>
        val plan = pieces.plan(reader)
        (plan, pieces.pieces(plan, 0, plan.count.max(1), PublicationPieces.Selection.Whole), pieces.tags(plan, None, 128).tags)
      }}
      val source = claim.sessionId.toString
      val pairs = SessionProjection.publishedAttributes(SessionProjection.Publication(plan.publication.generation, claim.revision,
        plan.publication.lineage, claim.snapshot.metadata, tags.toList))
      val entries = native.map(p => SessionProjection.pieceChunk(p.value.chunk) -> Some(p.vector.widened.map(_.toDouble).toList))
      val expected = entries.foldLeft(StageProgress.Empty) { case (state, (chunk, vector)) => StageProgress.append(state, chunk, vector) }
      val attempt = writing.writeJoined { (view, _, pieces, _) =>
        val journal = ClickHousePiecesJournal.write(view)
        val current = pieces.incarnation(source)
        val life = if (current.live) current else pieces.createIncarnation(source, current)(true)
        val old = pieces.manifestHead(source)
        val carries = plan.ranges.exists(_.kind == PublicationPieces.RangeKind.Inherited)
        val parent = Option.when(carries)(old.get.pin)
        val indexed = Indexed(life, old, ManifestVectorForm.Float32, expected.digest, pairs.size, "fixture pairs", parent)
        val key = Key(claim.sessionId, plan.publication.generation)
        val started = pending(key, 1, claimed(claim, plan.basis, plan.count, Some(indexed)))
        val version = started.version.get
        val description = pieces.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(version, old, Set(claim.owner)), started.request,
          ManifestDescription(Vector.empty, Set.empty, true, false, None), pairs.size))
        val described = if (pairs.isEmpty) 0 else pieces.appendDescription(description, 0, pairs)
        val authority = Some(started.authority)
        val token = pieces.beginStage(StageSpec(source, life, version, old, started.authority, LexicalRule.id,
          ManifestMode.Vectors(writing.publicationProfile, ManifestVectorForm.Float32), plan.count, description, Set(claim.owner), Some(claim.owner),
          parent, expected.digest, None))(authority)
        val opened = started.copy(stage = Some(token), description = Some(description), pairs = described)
        journal.record(opened, None)
        var appended = StageProgress.Empty
        plan.ranges.foreach { range =>
          val part = if (range.kind == PublicationPieces.RangeKind.Inherited) StagePart.Carried(range.first, range.count, range.first) else {
            val offered = entries.slice(range.first, range.end)
            StagePart.Chunks(range.first, offered.map(_._1), offered.map(_._2))
          }
          appended = pieces.stagePart(token, part)(authority)
        }
        assertEquals(appended, expected)
        var seal = pieces.sealStage(token, appended, 0)(authority)
        while (!seal.sealedVersion) seal = pieces.sealStage(token, appended, seal.checked)(authority)
        val sealedAttempt = opened.copy(appended = appended, checked = seal.checked, state = State.Sealed)
        journal.record(sealedAttempt, None)
        sealedAttempt
      }
      assert(new ClickHousePiecesSwitch(writer, writing).complete(claim, rows, attempt))
      Installed(attempt, plan, native)
    }
    def install(owner: String, title: String, id: SourceIdentity = identity()): Installed = {
      val sid = request(owner, title, id)
      val claim = writer.claim(writer.knownProfiles, ClaimScope.Owner(owner), 300).get
      assertEquals(claim.sessionId, sid)
      complete(claim, new SyntheticRows(claim, 1, 1, of.embedding.dimensions))
    }
    def search(reader: String, query: SearchQuery, scope: SessionScope = SessionScope.none, vector: Option[List[Double]] = None,
        budget: ReadBudget = ReadBudget.unrestricted): SearchResult = index.search(reader, query, scope, vector, budget)
    def withoutBodies(run: => Any): Unit = {
      val sent = wire.requests.size
      events.clear()
      run
      assert(!events.exists(Set("description", "chunk")))
      val statements = wire.requests.drop(sent).map(ClickHouseFixture.text)
      assert(!statements.exists(s => s.contains("SELECT key, body FROM revisions") || s.contains(s"SELECT value FROM ${ChronicleTables.Pieces.name}")))
    }
  }

  test("real pieces rank and hydrate in all modes; native draft shadows the shared producer; only admitted pieces contribute values") {
    measured("rank, names and values") { f =>
      val w = new World(f)
      w.admission(shared = true)
      val named = identity().copy(producerSessionId = "shadowed")
      val shared = w.install("b", "shared-project", named)
      val own = w.install("a", "own-project")
      val ownDraft = w.request("a", "unpublished", identity().copy(producerSessionId = named.producerSessionId))
      val filter = none.copy(project = Some("shared-project"))
      val vector = Some(shared.pieces.head.vector.widened.map(_.toDouble).toList)
      SearchMode.all.foreach { mode =>
        val request = SearchQuery("piece", mode, filter, 10, 0)
        val result = w.search("a", request, vector = Option.when(mode != SearchMode.Lexical)(vector.get))
        assertEquals(result.hits.map(_.session.view), List(shared.view))
        assertEquals(result.hits.flatMap(_.chunks.map(_.id)), shared.pieces.map(_.id).toList)
      }
      assertEquals(w.search("a", lexical("piece"), SessionScope(Nil, List(named.producerSessionId))).hits, Nil)
      assertEquals(w.search("a", lexical("piece"), SessionScope(List(shared.id, shared.id, ownDraft), List(named.producerSessionId))).hits.map(_.session.id), List(shared.id))
      assertEquals(w.index.facets("a", filter).projects, List(Facet("shared-project", 1)))
      assertEquals(w.index.tags("a", tagQuery.copy(query = "project")), List(Facet("own-project", 1), Facet("shared-project", 1)))
      assertEquals(w.search("b", lexical("piece")).hits.map(_.session.id).toSet, Set(shared.id, own.id))
      val absent = SessionScope(List(UUID.randomUUID()), Nil)
      assertEquals(w.search("a", lexical("piece"), absent).total, 0)
      w.standing = EmbeddingStanding.Visible(true, EmbeddingProgress(0, 1, 0))
      assertEquals(w.index.embeddingProgress("a"), w.standing.sessions)
      val semantic = SearchQuery("", SearchMode.Semantic, none, 10, 0)
      assertEquals(code(w.search("a", semantic, absent, vector))._1, "unavailable")
      w.standing = w.standing.copy(unknown = false)
      assertEquals(code(w.search("a", semantic, absent, vector))._1, "embedding-change")
      val targets = ChronicleKinds.Target
      val key = targets.key("a")
      val actualTarget = w.writer.reading(_.get(targets.name, key).get)
      w.writer.writing(_.delete(targets.name, key))
      assertEquals(code(w.search("a", semantic, absent, vector))._1, "unavailable")
      w.writer.writing(_.put(actualTarget))
      // Paired changes to the planted edge and the authoritative ACL, not a joined-admission integration test.
      ClickHouseAccountHooks.sharing(w.beside, "b", "a", enabled = false)
      w.writing.write((_, pieces, _) => pieces.setAdmissionMembership("a", "planted-group", false))
      assertEquals(w.search("a", lexical("piece")).total, 1)
      assertEquals(w.index.facets("a", filter).projects, Nil)
      assertEquals(w.index.tags("a", tagQuery.copy(query = "project")), List(Facet("own-project", 1)))
    }
  }

  test("a carried slot serves the child revision across a newer ingest head and a concurrent publication switch") {
    measured("carried serving revision") { f =>
      val incremental = config.copy(indexing = config.indexing.copy(incrementalPublication = true, metadataHorizonWindows = 1))
      val w = new World(f, incremental)
      w.admission(shared = false)
      val identityOf = identity()
      val initial = List("n0-dense" -> "quince orchard") ++ List.tabulate(129)(i => s"k${i + 1}-dense" -> s"dense finding $i")
      def ingest(messages: List[(String, String)], title: String, expected: Int): Unit = {
        val r = revision(identityOf, expected, messages)
        w.writer.ingest("a", r.copy(metadata = r.metadata.copy(title = title)))
        ()
      }
      def publish(): Installed = {
        val landing = new java.util.concurrent.atomic.AtomicReference[scala.util.Try[Installed]]()
        val archive = new ForwardingArchive(w.writer) {
          override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = {
            val result = scala.util.Try(w.complete(claim, rows))
            landing.set(result)
            result.get; true
          }
        }
        val worker = ModelFixtures.worker(archive, new PublicationFixtures.Scripted(), new PublicationFixtures.Vectors,
          incremental, new WorkerLog().logger)
        val processed = worker.once.unsafeRunSync()
        assert(processed)
        landing.get().get
      }
      ingest(initial, "root title", 0)
      val root = publish()
      val second = initial :+ ("k130-dense" -> "next finding")
      ingest(second, "serving child", 1)
      val child = publish()
      assertEquals(child.pieces.head.value.pin.location.origin, root.generation)
      ingest(second :+ ("k131-dense" -> "latest finding"), "next head", 2)
      var next = Option.empty[Installed]
      w.atFence = () => { w.atFence = () => (); next = Some(publish()) }
      val held = w.search("a", lexical("quince")).hits.head
      assertEquals(held.session.view, child.view)
      assertEquals(held.session.metadata.title, "serving child")
      assertEquals(held.chunks.map(_.id), List(root.pieces.head.id))
      val fresh = w.search("a", lexical("quince")).hits.head
      assertEquals(fresh.session.view, next.get.view)
      assertEquals(fresh.session.metadata.title, "next head")
      assertEquals(fresh.chunks.map(_.id), held.chunks.map(_.id))
    }
  }

  test("non-retired stale content vetoes aggregates, even for an empty named scope") {
    measured("stale aggregate guard") { f =>
      val w = new World(f)
      w.admission(shared = false)
      val installed = w.install("a", "fruit")
      val key = GenRow.key(installed.id, installed.generation)
      val gen = w.writer.reading(view => GenRow.value(view.get(ChronicleKinds.Gen.name, key).get))
      w.writer.writing(_.put(GenRow.row(gen.copy(format = null))))
      val absent = SessionScope(List(UUID.randomUUID()), Nil)
      w.withoutBodies(assertEquals(code(w.index.facets("a", none, absent, ReadBudget.unrestricted))._1, "unavailable"))
      w.withoutBodies(assertEquals(code(w.index.tags("a", tagQuery.copy(scope = absent)))._1, "unavailable"))
      w.writer.writing(_.put(GenRow.row(gen.copy(format = null, retired = true))))
      assertEquals(w.index.tags("a", tagQuery.copy(scope = absent)), Nil)
      w.withoutBodies(assertEquals(code(w.search("a", lexical("piece")))._1, "indexed-view-retired"))
    }
  }

  test("a missing installed receipt or substituted same-slot ID fails before any body statement") {
    measured("receipt and native slot refusals") { f =>
      val w = new World(f)
      w.admission(shared = false)
      val installed = w.install("a", "fruit")
      val kind = ClickHousePiecesJournalRows.kind
      val key = ClickHousePiecesJournalRows.key(installed.attempt.key, installed.attempt.number)
      val receipt = w.writer.reading(_.get(kind.name, key).get)
      w.writer.writing(_.delete(kind.name, key))
      w.withoutBodies(assertEquals(code(w.search("a", lexical("piece")))._1, "projection"))
      w.writer.writing(_.put(receipt))
      val table = ChronicleTables.Pieces.name
      val native = installed.pieces.head.id
      val replacement = UUID.randomUUID()
      f.db.command(s"ALTER TABLE $table UPDATE value=replaceAll(value,'$native','$replacement') WHERE source='${installed.id}' AND ordinal=0 SETTINGS mutations_sync=2")
      w.withoutBodies(assertEquals(code(w.search("a", lexical("piece")))._1, "projection"))
    }
  }

  test("the measured payload byte charge can refuse a proved slot before touching either body") {
    measured("payload admission") { f =>
      val w = new World(f)
      w.admission(shared = false)
      val installed = w.install("a", "fruit")
      val charged = scala.collection.mutable.ListBuffer.empty[Long]
      val admission = ReadBudget.admitted(new ReadAdmission {
        def consume(bytes: Long): Unit = {
          assertEquals(w.events.toList, Nil)
          charged += bytes
          ()
        }
      })
      val result = w.search("a", lexical("piece"), budget = admission)
      assertEquals(result.hits.map(_.session.view), List(installed.view))
      assertEquals(w.events.toList, List("description", "chunk"))
      assertEquals(charged.size, 3)
      val oneByteShort = ReadBudget.admitted(ReadAdmission.limited(charged.sum - 1L).unsafeRunSync())
      w.withoutBodies(assertEquals(code(w.search("a", lexical("piece"), budget = oneByteShort))._1, "read-budget"))
    }
  }

  test("a preference commit on another handle vetoes both empty search and a materialized value answer") {
    measured("independent consent fence") { f =>
      val w = new World(f)
      w.admission(shared = false)
      val installed = w.install("a", "fruit")
      def atFence(choice: IndexingChoice): Unit = {
        w.atFence = () => {
          w.beside.accounts.write(_.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy).setChoice("a", choice))
          ()
        }
      }
      atFence(IndexingChoice.Disable)
      w.withoutBodies(assertEquals(code(w.search("a", lexical("no such term")))._1, "unavailable"))
      w.atFence = () => ()
      assertEquals(w.search("a", lexical("piece")).total, 0)
      atFence(IndexingChoice.Enable)
      assertEquals(code(w.index.facets("a", none))._1, "unavailable")
      atFence(IndexingChoice.Disable)
      assertEquals(code(w.index.tags("a", tagQuery))._1, "unavailable")
      assert(w.events.contains("values"))
      w.atFence = () => ()
      assertEquals(w.search("a", lexical("piece"), SessionScope(List(installed.id), Nil)).hits, Nil)
    }
  }

  test("combined native read reservations accept a ten-hit page and refuse an eleven-hit page without returning a prefix") {
    measured("cumulative envelope") { f =>
      val w = new World(f)
      w.admission(shared = false)
      val ids = (0 until 11).map(i => w.install("a", s"candidate-$i").id).toSet
      val (result, elapsed) = timed(w.search("a", lexical("piece", 10)))
      assertEquals(result.total, ids.size)
      assertEquals(result.hits.size, 10)
      assert(result.hits.forall(hit => ids(hit.session.id)))
      val ((), refused) = timed(w.withoutBodies(assertEquals(code(w.search("a", lexical("piece", 11)))._1, "read-budget")))
      println(s"ClickHouse pieces reader envelope: 10 of ${ids.size} one-piece sessions in $elapsed ms; whole 11-hit request refused in $refused ms (load $load)")
    }
  }

  test("a small rank page cannot bypass the physical interval-prefix guard") {
    measured("physical prefix envelope") { f =>
      val w = new World(f, profilePrefix = true)
      w.admission(shared = false)
      val installed = w.install("a", "fruit")
      val generation = installed.plan.publication.lineage.get.id
      def history(from: Int, through: Int): Unit = w.writer.writing { view =>
        (from to through).foreach { v =>
          // Not active in version zero. LIMIT 2 on active intervals must not make all this history free.
          view.put(LSegRow.row(Segment(generation, GenerationRows.Kind.Piece, v, (0, 0L), Points.Open, generation, v.toLong + 1L)))
        }
      }
      val fitting = 12000
      val excess = 50000 // This shape already refused before the second plant in the first measurement.
      def report(when: String, from: Int): Unit = {
        val sample = scala.util.Try {
          val query = w.wire.requests.drop(from).find(intervalScan).get.query.toMap.apply("query_id")
          val id = UUID.fromString(query).toString
          f.db.command("SYSTEM FLUSH LOGS")
          f.db.rows(s"SELECT read_rows, read_bytes, ProfileEvents['SelectedMarks'] AS marks, query_duration_ms, exception_code " +
            s"FROM system.query_log WHERE query_id='$id' AND type IN ('QueryFinish','ExceptionWhileProcessing')").map { row =>
            s"${row.whole("read_rows")} physical rows, ${row.whole("read_bytes")} bytes, ${row.whole("marks")} marks, " +
              s"${row.whole("query_duration_ms")} ms statement, server code ${row.whole("exception_code")}"
          }.headOption.getOrElse("no query log record")
        }.fold(err => s"no physical sample (${err.getClass.getSimpleName})", result => result)
        println(s"ClickHouse pieces reader prefix $when: $sample")
      }
      history(1, fitting)
      val fittedFrom = w.wire.requests.size
      val (result, elapsed) = timed(w.search("a", lexical("piece", 1)))
      assertEquals(result.hits.map(_.session.view), List(installed.view))
      report("fit", fittedFrom)
      history(fitting + 1, excess)
      val refusedFrom = w.wire.requests.size
      val ((), refused) = timed(w.withoutBodies(assertEquals(code(w.search("a", lexical("piece", 1)))._1, "read-budget")))
      report("refusal", refusedFrom)
      println(s"ClickHouse pieces reader prefix: $fitting inactive intervals in $elapsed ms; $excess refused in $refused ms (load $load)")
    }
  }

  test("stored vector lengths distinguish empty, retained narrow and new wider publications") {
    measured("stored widths") { f =>
      val narrow = new World(f)
      narrow.admission(shared = false)
      val empty = narrow.request("c", "empty")
      val installed = narrow.install("a", "narrow")
      val moving = narrow.install("b", "moving")
      assertEquals(store(narrow.writer).vectorWidths(empty), Set.empty[Int])
      val wide = config.copy(embedding = config.embedding.copy(dimensions = config.embedding.dimensions + 1, revision = "wider fixture"))
      // A new deployment queues the different space without renaming the retained generation's vector stage.
      val switched = new World(f, wide)
      val claim = switched.writer.claim(switched.writer.knownProfiles, ClaimScope.Owner("b"), 300).get
      assertEquals(claim.sessionId, moving.id)
      val larger = switched.complete(claim, new SyntheticRows(claim, 1, 1, wide.embedding.dimensions))
      val inspector = store(switched.handle)
      assertEquals(inspector.vectorWidths(installed.id), Set(config.embedding.dimensions))
      assertEquals(inspector.vectorWidths(larger.id), Set(config.embedding.dimensions, wide.embedding.dimensions))
      assertEquals(inspector.vectorWidths(empty), Set.empty[Int])
    }
  }
}
