package chronicle.storage.clickhouse

import chronicle.storage.transfer.Progress
import ponygirls.clickhouse.Engines
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.{ClickHouseRetrieval, StagedManifest}
import ponygirls.retrieval.lexical.LexicalRule

final class ClickHouseTransferSearchPiecesTest extends ClickHouseTransferFixture {
  import ClickHouseTransferSearchPiecesRows.*
  private def elapsed[A](name: String)(f: => A): A = {
    val started = System.nanoTime()
    def load = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
    val before = load
    try f finally println(f"pieces $name%s: ${(System.nanoTime() - started) / 1e9}%.3f s; load $before%.2f -> $load%.2f")
  }
  test("the authority-only entrance persists its run identity") { elapsed("identity") { ClickHouseFixture { f =>
    val t = target(f)
    val frozen = new FrozenMemory(t.id, authority)
    run(t.importer.reserve(frozen.admit(t.importer)))
    val identity = run(t.engine.read(_.get(ClickHouseTransferRows.State, ClickHouseTransferRows.RunKey))).get.body
    // The identity from the unchanged f63b17126 formula for this authority-only entrance.
    assertEquals(identity, "35537666010dadec1974415ac470250ab3986ce0d7b0c5a5410fb1beba49d1a5")
    assertEquals(run(target(f).importer.journal(frozen.reservation)), Progress.Initial)
  }}}

  test("one complete restore seal page and a vector statement preserve raw bits and null legacy ties") { elapsed("measured page") { ClickHouseFixture { f =>
    val (engine, wire) = f.answered()
    val deployed = chronicle.SearchUnits.profile(profile.preferred)
    val mode: ManifestMode.Vectors = ManifestMode.Vectors(deployed, ManifestVectorForm.Float32)
    val index = new ClickHouseRetrieval(namespace, Some(deployed), 1, None, RetrievalLayout.Manifest)
    run(engine.createTables(index.tables))
    val source = java.util.UUID.randomUUID().toString
    val life = Incarnation.Initial.copy(live = true)
    val owners = Set("owner")
    val auth = ManifestAuthority("checked-source", None)
    val desc = DescriptionToken(namespace, source, life, "checked-description")
    val values = List.tabulate(deployed.space.dimensions)(n => if (n == 0) -0.0 else 0.5)
    val slots = Vector.tabulate(PieceLimit)(n => RestorePiece(InputChunk(s"piece-$n", s"seed finding $n", ChunkProvenance("piece", None, None, None)),
      if (n % 2 == 0) HeldOrdinal.Legacy(None) else HeldOrdinal.Dense, Some(values)))
    val progress = slots.foldLeft(StageProgress.Empty)(HeldProgress.append)
    val spec = RestoreSpec(StageSpec(source, life, "version", None, auth, LexicalRule.id, mode, slots.size, desc,
      owners, Some("owner"), None, progress.digest, None), HeldPublication(namespace, source, life, ManifestPin("export-version", "export-pin"),
      owners, Some("owner"), LexicalRule.id, mode, slots.size, progress.digest), "checked-cut")
    val proof: HeldProof = _ == HeldAccess.Import(spec)
    val token = run(engine.write { w =>
      val r = index.on(w)
      r.createIncarnation(source, Incarnation.Initial)(true)
      r.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install("version", None, owners), desc.request, Header, 0))
      r.beginRestore(spec)(Some(auth), proof)
    })
    val append = StagedManifest.Append.Restore(token, RestorePart.Chunks(0, slots), proof)
    val plan = run(engine.read(v => StagedManifest.planAppend(index, v, Engines.Units, append)(Some(auth))))
    val stages = run(engine.staging(s => plan.inserts.map(p => s.open(p.table, p.namespace, p.source))))
    plan.inserts.zip(stages).foreach((p, s) => s.insert(p.rows))
    val reread = elapsed("two insert rereads") { run(engine.write { w =>
      val read = plan.inserts.zip(stages).map { (p, s) =>
        val actual = w.staged(p.table, p.namespace, p.source, s.id, 0L, p.rows.size + 1)
        assertEquals(actual, p.rows)
        StagedManifest.AcknowledgedAppend(p.table, p.namespace, p.source, w.record(s))
      }
      StagedManifest.installAcknowledgedAppend(index, w, append, plan, read)(Some(auth))
    }) }
    assertEquals(reread, progress)
    val before = head(f)
    val seal = elapsed("one seal page") { run(engine.write(w => index.on(w).sealRestore(token, progress, 0)(Some(auth), proof))) }
    assertEquals(seal, SealProgress(slots.size, true))
    val sealRows = f.db.rows(s"SELECT count() AS n FROM control WHERE seq > $before").head.whole("n")
    println(s"pieces seal: $sealRows versions; ${wire.answers.map(_._2).max} peak answer bytes")
    val pin = run(engine.write(w => ClickHouseRetrieval.joint(w)(j => j.view(index).restore(token)(Some(auth), proof))))
    val held = spec.held.copy(pin = pin)
    val exported = elapsed("one vector statement") { run(engine.read(v => index.reads(v)
      .publishedVectors(source, pin, 0, slots.size, ReadDeadline.StoreDefault)(_ == HeldAccess.Export(held)))) }
    assertEquals(exported.pieces.map(_.ordinal), slots.map(_.ordinal))
    assertEquals(exported.pieces.map(_.components.map(java.lang.Double.doubleToRawLongBits)),
      slots.map(_.components.get.map(java.lang.Double.doubleToRawLongBits)))
    assertEquals(exported.pieces.map(_.chunkId), slots.map(_.chunk.id))
  }}}
  test("the target census reads the declared population of sources and journal attempts and refuses one more") { elapsed("census limit") { ClickHouseFixture { f =>
    import chronicle.PiecesPreparationJournal as J
    import chronicle.storage.transfer.Refusal
    import java.util.UUID
    val engine = f.engine()
    val index = new ClickHouseRetrieval(namespace, Some(chronicle.SearchUnits.profile(profile.preferred)), 1, None, RetrievalLayout.Manifest)
    run(engine.createTables(index.tables))
    val read = new ClickHouseTransferSearchPiecesRead(deployment, new ClickHouseTransferSearchPiecesPolicy(deployment, true), index)
    def source(n: Int) = SrcRow.row(StoredSource(UUID.randomUUID(), "owner", s"source-$n", 1, UUID.randomUUID(), None, false))
    def attempt(n: Int) = ClickHousePiecesJournalRows.row(J.pending(J.Key(UUID.randomUUID(), UUID.randomUUID()), 1,
      J.Binding(J.Origin.PublishedFill, "owner", 0L, 0L, "profile", 1, UUID.randomUUID(), None, 1, None)))
    def put(rows: Vector[ponygirls.clickhouse.Row]): Unit = rows.grouped(64).foreach(g => run(engine.write(w => g.foreach(w.put))))
    put(Vector.tabulate(Population)(source) ++ Vector.tabulate(Population)(attempt))
    // The Src kind has no namespace key and the journal kind is read whole: the census asks for one row more than it admits.
    val (expected, journals) = elapsed("census at the population") { run(engine.read(v => (read.expected(v, Map.empty), read.journals(v)))) }
    assertEquals((expected.size, journals.size), (0, Population))
    put(Vector(source(Population)))
    refused(Refusal.Limit)(run(engine.read(v => read.expected(v, Map.empty))))
    assertEquals(run(engine.read(v => read.journals(v))).size, Population)
    put(Vector(attempt(Population)))
    refused(Refusal.Limit)(run(engine.read(v => read.journals(v))))
  }}}
  test("one slot beyond the indivisible restore is refused before reservation") { elapsed("over-limit preflight") { ClickHouseFixture { f =>
    import chronicle.storage.transfer.*
    import chronicle.storage.transfer.Manifest.*
    val cfg = Engines.config(f.db, Engines.Units)
    val t = new Target(f, f.engine(), Engines.Units, families = Vector(new ClickHouseTransferSearchPieces(deployment, true, cfg, batches)))
    val id = java.util.UUID.randomUUID()
    val g = java.util.UUID.randomUUID()
    val p = chronicle.SearchUnits.profile(profile.preferred)
    val d = Digest.hash(utf8("oversized restore fixture"))
    val i = Record.IndexInstallation(index(id, g, s"$g.${d.hex}"), Incarnation.Initial.epoch, Some(p.id), Some(p.space.id),
      Vector("owner"), Some("owner"), InstallationState.Installed, PieceLimit + 1, d, description(ClickHouseTransferSearchPiecesRows.Header), None, LexicalRule.id,
      Some(HeldVectorForm.Float32))
    // Synthetic size boundary only: it is refused at the installation header before loading any parents or slots.
    val frozen = new FrozenMemory(t.id, authority :+ i)
    val view = new ExportView {
      export frozen.{witness, requireUnchanged, fileWindow, page}
      def validateClosure = requireUnchanged
    }
    val seal = run(ExportView.scan(view, batches))
    val initial = run(TransferPairSupport.pristine(t.importer))
    val error = refused(Refusal.Limit, Some(Kind.IndexInstallation))(run(t.importer.preflight(Reservation(frozen.frozen, seal.root), seal, view)))
    assertEquals(error.range, Some(rangeOf(key(i))))
    assertEquals(run(TransferPairSupport.pristine(t.importer)), initial)
    // The registered default refuses the same installation whole, by the same limit, and installs nothing.
    run(ClickHouseTransfer.resource(cfg, deployment, Placement.Store, digest, digest, digest, batches, indexingDefault = false).use { ordinary =>
      ordinary.preflight(Reservation(frozen.frozen, seal.root), seal, view).attempt.flatMap { result =>
        cats.effect.IO {
          result match {
            case Left(e: TransferFailure) => assertEquals((e.code, e.kind, e.range), (Refusal.Limit, Some(Kind.IndexInstallation), Some(rangeOf(key(i)))))
            case _ => fail("the default entrance admitted the oversized installation")
          }
        } *> TransferPairSupport.pristine(ordinary).map(after => assertEquals(after, initial))
      }
    })
  }}}

  test("the readback links an installed publication to a job that still carries its run or was renewed after it, and to nothing else") { elapsed("job link") { ClickHouseFixture { f =>
    import chronicle.PiecesPreparationJournal as J
    import chronicle.api.JobState
    import chronicle.storage.transfer.Refusal
    import java.util.UUID
    val engine = f.engine()
    val index = new ClickHouseRetrieval(namespace, Some(chronicle.SearchUnits.profile(profile.preferred)), 1, None, RetrievalLayout.Manifest)
    run(engine.createTables(index.tables))
    val read = new ClickHouseTransferSearchPiecesRead(deployment, new ClickHouseTransferSearchPiecesPolicy(deployment, true), index)
    val session, job, published, renewed, generation, revisionBinding = UUID.randomUUID()
    val owner = "owner"
    val g = StoredGeneration(session, generation, 1, "profile", null, generation, Some(1), Some(published), Some(job), None, 1, 1, None, false, true, Some(job), None,
      ManifestVectorForm.Float32)
    val current = read.Current(StoredSource(session, owner, "source", 1, UUID.randomUUID(), None, false), g, revisionBinding,
      description(ClickHouseTransferSearchPiecesRows.Header), true, true, Some(0L), None)
    val at = chronicle.storage.transfer.Manifest.Key(chronicle.storage.transfer.Manifest.Kind.IndexInstallation, Vector.empty)
    run(engine.write(_.put(EpochRow.row(ChronicleKinds.IndexingKey, 0L))))
    // The attempt that installed the publication: its origin names the job, the run that published and the job's fence then (1).
    def attempt(origin: UUID, fence: Long) = J.pending(J.Key(session, generation), 1, J.Binding(J.Origin.Claimed(job, origin, fence, generation.toString), owner, 0L, 0L,
      "profile", 1, revisionBinding, None, 1, None))
    def stored(state: JobState, run: UUID, fence: Long, revision: Int = 1) = StoredJob(job, session, owner, revision, "profile", state, fence, run, 0, None, None, None, 0, None, 0L, 0L,
      None, None, 0)
    // The job as it is planted (in the store's own stored form), read back by an engine of its own before the readback is asked.
    def judge(planted: StoredJob, origin: UUID = published, fence: Long = 1L): Unit = {
      run(engine.write(w => JobRows.put(w, planted)))
      assertEquals(run(f.engine().read(_.get(JobRows.kind.name, JobRows.kind.key(job)))).map(r => JobRows.value(JobRows.kind, r.body)), Some(planted))
      run(engine.read(v => read.binding(v, current, attempt(origin, fence), at)))
    }
    def accepted(planted: StoredJob, origin: UUID = published, fence: Long = 1L): Unit = judge(planted, origin, fence)
    def refusedLink(planted: StoredJob, origin: UUID = published, fence: Long = 1L): Unit = refused(Refusal.ManifestMismatch)(judge(planted, origin, fence))
    // The job as the publication left it: Complete under the run, its fence not before the attempt's.
    accepted(stored(JobState.Complete, published, 1L))
    accepted(stored(JobState.Complete, published, 4L))
    refusedLink(stored(JobState.Complete, published, 0L))
    refusedLink(stored(JobState.Queued, published, 1L))
    refusedLink(stored(JobState.Failed, published, 2L))
    // Renewed after it (a rebuild queues it again, a worker's failure ends it, its retry queues it): another run, a later fence, not Complete.
    accepted(stored(JobState.Queued, renewed, 2L))
    accepted(stored(JobState.Failed, renewed, 5L))
    refusedLink(stored(JobState.Complete, renewed, 3L))
    refusedLink(stored(JobState.Queued, renewed, 1L))
    refusedLink(stored(JobState.Queued, renewed, 0L))
    // A job of another revision of the session, or an attempt that names a run that did not publish the generation.
    refusedLink(stored(JobState.Queued, renewed, 2L, revision = 2))
    refusedLink(stored(JobState.Queued, renewed, 2L), origin = renewed)
  }}}
}
