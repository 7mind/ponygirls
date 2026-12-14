package chronicle.storage.clickhouse

import chronicle.{ArchiveProjection, SessionProjection, UploadFixtures, EpochWriter, Uploads, Wire}
import chronicle.api.{ContentView, IngestRequest, SessionInfo}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.BlockObligation
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{Engines, RuntimeInventory as Physical}
import ponygirls.retrieval.{Incarnation, RetrievalLayout}
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import ponygirls.retrieval.lexical.LexicalRule

final class ClickHouseTransferSearchDispatchTest extends ClickHouseTransferFixture {
  private val sid = UUID.randomUUID()
  private val candidate = UUID.randomUUID()
  private val heads = SessionProjection.headsNamespace
  private val pieces = SessionProjection.piecesNamespace
  // A purged source's heads life, as PostgreSQL's export emits it: dead and one epoch above the initial one.
  private val h: Record.IndexExpectation = Record.IndexExpectation(heads, sid, Incarnation.Initial.epoch + 1L, false, Some("owner"),
    None, None, IndexPolicy.Absent, None, None)
  private val p: Record.IndexExpectation = Record.IndexExpectation(pieces, sid, Incarnation.Initial.epoch, false, Some("owner"),
    Some(candidate), Some(profile.preferred.profile), IndexPolicy.Held(Hold.IndexingDisabled), None, None)
  private val facts = Vector(heads, pieces).flatMap(ns => Vector(Record.AdmissionAccount(ns, "owner"),
    Record.AdmissionMember(ns, "owner", group.toString), Record.AdmissionMember(ns, "reserved", group.toString)))
  private def elapsed[A](label: String)(work: => A): A = {
    def load = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
    val before = load; val start = System.nanoTime()
    try work finally println(f"dispatch $label%s: ${(System.nanoTime() - start) / 1e9}%.3f s; load $before%.2f -> $load%.2f")
  }
  private def targetWithSearch(f: ClickHouseFixture): Target = {
    val cfg = Engines.config(f.db, Engines.Units)
    val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
    new Target(f, f.engine(), Engines.Units, families = Vector(new ClickHouseTransferArchiveImport(physical, cfg, batches),
      ClickHouseTransferSearchDispatch(deployment, false, cfg, batches)))
  }
  private def parents(request: IngestRequest): Vector[Record] = {
    val id = RevisionId(sid, 1)
    val origin = ArchiveOrigin.Legacy(id)
    val files = request.files.zipWithIndex.flatMap { (file, i) =>
      val fid = FileId(origin, i)
      val bytes = utf8(file.content)
      val ref = ValueRef(bytes.size, Digest.hash(bytes))
      Vector(Record.File(fid, ref), Record.FileBlock(fid, 0L, bytes), Record.RevisionFile(id, i, fid, file.path, ref))
    }
    Vector(Record.Source(sid, "owner", Uploads.sourceKey(request.source), id.revision, None, false),
      new Record.Revision(id, UUID.randomUUID(), origin, Some(request.digest),
        Value.SemanticJson(Wire.parse(EpochWriter.envelope(request))), None, 0, request.files.size),
      Record.Origin(origin, sid, None, 0, 0)) ++ files
  }
  private def assertAt(code: Refusal, k: Key)(work: => Any): Unit =
    assertEquals(refused(code, Some(k.kind))(work).range, Some(rangeOf(k)))

  test("typed scratch restores both arms of the same kind without a decoder fallback or borrowed value windows") {
    elapsed("scratch") { ClickHouseFixture { f =>
      val t = target(f)
      val cfg = Engines.config(f.db, Engines.Units)
      intercept[IllegalArgumentException] {
        ClickHouseTransferParts.compose(Vector(new ClickHouseTransferSearchHeads(cfg, batches, false),
          new ClickHouseTransferSearchPieces(deployment, false, cfg, batches)))
      }
      val part = new ClickHouseTransferSearchDispatch(deployment, false, cfg, batches)
      Vector(h, p).foreach { r =>
        val staged = part.stage(r)
        assertEquals(encode(part.restore(r.kind, staged.document)), encode(r))
        val crossed = if (r == h) pieces else heads
        val swapped = staged.document.mapObject(_.add("namespace", Json.fromString(crossed)))
        refused(if (r == h) Refusal.InvalidBytes else Refusal.InvalidRecord, Some(r.kind))(part.restore(r.kind, swapped))
      }
      assertAt(Refusal.InvalidRecord, key(h.copy(namespace = "unknown")))(part.stage(h.copy(namespace = "unknown")))
      val id = IndexId(heads, sid, IndexSubject.Publication(candidate), candidate.toString)
      assertAt(Refusal.InvalidRecord, key(h))(part.stage(h.copy(incarnation = Incarnation.Initial.epoch, live = true, policy = IndexPolicy.Install, installation = Some(id))))
      val input = new FrozenMemory(t.id, authority)
      run(t.importer.reserve(input.admit(t.importer)))
      run(t.engine.read { unit =>
        val at: ExportWitness.Target = ExportWitness.Target(input.reservation, NativeHead(t.id, unit.head, digest.bytes))
        val bytes = utf8("x")
        val ref = ValueRef(bytes.size, Digest.hash(bytes))
        Vector(key(h), key(p)).foreach { parent =>
          assertAt(Refusal.UnrepresentableStaging, parent) {
            part.productBlock(unit, at, BlockObligation(input.reservation.binding, parent, ValueField.Attributes, ValueForm.SemanticJson, ref), 0L)
          }
        }
      })
    }}
  }

  test("the frozen converse refuses all missing heads, a shortened seal, and one missing namespace membership") {
    elapsed("frozen converse") { ClickHouseFixture { f =>
      val t = targetWithSearch(f)
      val before = run(TransferPairSupport.pristine(t.importer))
      val request = UploadFixtures.request(UploadFixtures.source(), 0, UploadFixtures.header(1))
      val archive = parents(request)
      val absent = new FrozenMemory(t.id, authority ++ facts ++ archive)
      assertAt(Refusal.MissingLink, key(h))(absent.admit(t.importer))
      val sealedInput = new FrozenMemory(t.id, authority ++ facts ++ archive ++ Vector(h, p))
      val shortened = new ExportView {
        export sealedInput.{witness, requireUnchanged, validateClosure, fileWindow}
        def page(kind: Logical, after: Option[Cursor]) = sealedInput.page(kind, after).map { pg =>
          if (kind == Logical.IndexExpectation) Page(pg.records.filterNot(_ == p), None) else pg
        }
      }
      refused(Refusal.ManifestMismatch, Some(Logical.IndexExpectation)) {
        run(t.importer.preflight(sealedInput.reservation, sealedInput.manifest, shortened))
      }
      val edge = Record.AdmissionMember(pieces, "reserved", group.toString)
      val missing = new FrozenMemory(t.id, authority ++ facts.filterNot(_ == edge))
      assertAt(Refusal.MissingLink, key(edge))(missing.admit(t.importer))
      assertEquals(run(TransferPairSupport.pristine(t.importer)), before)
    }}
  }

  test("equal UUID coverage frontiers are distinct across sweeps and cannot cross a binding") {
    elapsed("coverage positions") { ClickHouseFixture { f =>
      val cfg = Engines.config(f.db, Engines.Units)
      def reopened = new ClickHouseTransferSearchDispatch(deployment, false, cfg, batches)
      val source = Record.Source(sid, "owner", "retired-source", 1, None, true)
      def stage(at: Digest) = new ClickHouseTransferKindSeam.StageView {
        val binding = at
        val bounds = batches
        def get(target: Link): Option[Record] = None
        def next(kind: Logical, prefix: Vector[Part], after: Option[Key]): Option[Record] = {
          assertEquals(kind, Logical.Source)
          assertEquals(prefix, Vector.empty[Part])
          if (after.isDefined) assertEquals(after, Some(key(source)))
          Option.when(after.isEmpty)(source)
        }
        def group(kind: Logical, prefix: Vector[Part]): Vector[Record] = fail("unexpected group")
        def block(parent: Key, field: ValueField, offset: Long): Record.ValueBlock = fail("unexpected value window")
      }
      val v = stage(digest)
      val lastHead = reopened.coverage(v, None)
      val startPieces = reopened.coverage(v, lastHead)
      val lastPiece = reopened.coverage(v, startPieces)
      assert(lastPiece.nonEmpty && lastPiece != lastHead)
      assertEquals(reopened.coverage(v, lastPiece), None)
      refused(Refusal.InvalidCursor)(reopened.coverage(stage(Digest.hash(utf8("another reservation"))), lastHead))
      refused(Refusal.InvalidCursor)(reopened.coverage(v, lastHead.map(b => b.updated(b.size - 1, (b.last ^ 1).toByte))))
    }}
  }

  test("one head slot beyond the measured ordinary append refuses the whole composed entrance") {
    elapsed("over-limit preflight") { ClickHouseFixture { f =>
      import ClickHouseTransferSearchHeadsRows.{PartSlots, description, index, progress}
      val t = targetWithSearch(f)
      val request = UploadFixtures.request(UploadFixtures.source(), 0, UploadFixtures.header(1))
      val base = request.copy(metadata = request.metadata.copy(tags = Nil))
      val slots = PartSlots + 1 - ArchiveProjection.metadataValues(base.metadata, base.source).size
      val large = base.copy(metadata = base.metadata.copy(tags = List.tabulate(slots)(n => s"indexed-tag-$n")))
      val info = SessionInfo(ContentView(1, None), sid, "owner", 1, None, large.metadata, large.source, large.completion, large.redacted)
      val projection = SessionProjection.liveHead(info, ArchiveProjection.latest(large.metadata, Iterator.empty))
      val i = Record.IndexInstallation(index(sid, 1), Incarnation.Initial.epoch, None, None, Vector("owner"), Some("owner"),
        InstallationState.Installed, projection.chunks.size, Digest.parse(progress(projection).digest), description(projection), None, LexicalRule.id, None)
      assertEquals(projection.chunks.size, PartSlots + 1)
      // Oversized search header only: Archive holds the small source so its independent metadata cap is not the refusal.
      val input = new FrozenMemory(t.id, authority ++ facts ++ parents(base) :+ i)
      val before = run(TransferPairSupport.pristine(t.importer))
      assertAt(Refusal.Limit, key(i))(input.admit(t.importer))
      assertEquals(run(TransferPairSupport.pristine(t.importer)), before)
    }}
  }

  test("the default entrance refuses a sealed staged generation at its first range, ahead of every unsupported-kind refusal, and a delta alone at its own") {
    elapsed("sealed frontier") { ClickHouseFixture { f =>
      val cfg = Engines.config(f.db, Engines.Units)
      val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
      val id = TargetId(physical.identity(), f.db.name, Backend.ClickHouse)
      def staged(n: Long) = Record.StagedGeneration(new UUID(0L, n), Run(new UUID(1L, n), new UUID(2L, n)), PublicationPhase.Pieces,
        Value.SemanticJson(Json.obj("step" -> Json.fromInt(2))))
      val stages = Vector(staged(9L), staged(3L), staged(5L))
      val delta = Record.TagDelta(new UUID(0L, 3L), "a-zero", 0L)
      // The parents of these rows are not the subject: the closure is the real source's, and is not walked here.
      def admit(importer: StoreImport, rows: Vector[Record]): Admission = {
        val frozen = new FrozenMemory(id, authority ++ ClickHouseTransferSliceOpen.directory(deployment) ++ rows)
        val view = new ExportView {
          export frozen.{witness, requireUnchanged, fileWindow, page}
          def validateClosure = requireUnchanged
        }
        val seal = run(ExportView.scan(view, batches))
        run(importer.preflight(Reservation(frozen.frozen, seal.root), seal, view))
      }
      run(ClickHouseTransfer.resource(cfg, deployment, Placement.Store, digest, digest, digest, batches, indexingDefault = false).use { importer =>
        cats.effect.IO.blocking {
          val before = run(TransferPairSupport.pristine(importer))
          val first = stages.map(key).sorted(using keyOrder).head
          assertEquals(first, key(staged(3L)))
          Vector(stages, stages :+ delta).foreach { rows =>
            assertAt(Refusal.UnrepresentableStaging, first)(admit(importer, rows))
            assertEquals(run(TransferPairSupport.pristine(importer)), before)
          }
          assertAt(Refusal.UnrepresentableStaging, key(delta))(admit(importer, Vector(delta)))
          assertEquals(run(TransferPairSupport.pristine(importer)), before)
        }
      })
    }}
  }

  test("the default entrance carries the command's indexing default in its run: the run reopens with it and not with the other") {
    elapsed("default in the run") { ClickHouseFixture { f =>
      val cfg = Engines.config(f.db, Engines.Units)
      val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
      val source = new FrozenMemory(TargetId(physical.identity(), f.db.name, Backend.ClickHouse), authority ++ ClickHouseTransferSliceOpen.directory(deployment) ++ facts)
      def open(indexing: Boolean) = ClickHouseTransfer.resource(cfg, deployment, Placement.Store, digest, digest, digest, batches, indexing)
      run(open(false).use(t => t.reserve(source.admit(t))))
      assertEquals(run(open(false).use(_.journal(source.reservation))), Progress.Initial)
      // The reopening check fails at acquisition, the journal read would fail in any case: the other default is refused
      // whole and cannot resume the cursor of this run.
      refused(Refusal.Deployment)(run(open(true).use(_.journal(source.reservation))))
      assertEquals(run(open(false).use(_.journal(source.reservation))), Progress.Initial)
    }}
  }

  test("an otherwise empty pieces arm still audits unexpected native lives") {
    elapsed("empty arm") { ClickHouseFixture { f =>
      val t = targetWithSearch(f)
      val input = new FrozenMemory(t.id, authority ++ facts)
      run(t.importer.reserve(input.admit(t.importer)))
      val read = ready(t.importer, input)
      run(t.importer.verifyAt(input.reservation, read))
      val index = new ClickHouseRetrieval(pieces, None, 1, None, RetrievalLayout.Manifest)
      run(t.engine.write(v => index.on(v).createIncarnation(sid.toString, Incarnation.Initial)(true)))
      refused(Refusal.ManifestMismatch, Some(Logical.IndexExpectation)) {
        run(t.importer.exporting(batches)(_.validateClosure))
      }
    }}
  }
}
