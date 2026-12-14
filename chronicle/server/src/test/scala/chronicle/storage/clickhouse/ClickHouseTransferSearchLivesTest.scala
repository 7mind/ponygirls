package chronicle.storage.clickhouse

import chronicle.{ArchiveProjection, EpochWriter, SessionProjection, UploadFixtures, Uploads, Wire as ApiWire}
import chronicle.api.{IngestReceipt, IngestRequest, Message}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import ponygirls.clickhouse.{ClickHouseEngine, Engines, RuntimeInventory as Physical, Wire as PhysicalWire}
import ponygirls.retrieval.{Incarnation, RetrievalError, RetrievalLayout}
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import ponygirls.retrieval.lexical.LexicalRule

/** A purged session's search-index life beside a kept session, as PostgreSQL's export holds it: the heads life of
  * the purged session is absent, dead and one epoch above the initial one. */
final class ClickHouseTransferSearchLivesTest extends ClickHouseTransferFixture {
  // Six cases; the slowest, the import of a life at the cap after 37 earlier cycles, completed in 202.4 s at a host load
  // of 33 to 41 on 14 December 2026. Three times that, rounded up to 15 s (Q626). Set by the coordinator.
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.Duration(615, "seconds")
  import ClickHouseTransferSearchHeadsRows.{description, index, piece, progress}
  private val owner = "owner"
  private val heads = SessionProjection.headsNamespace
  private val pieces = SessionProjection.piecesNamespace

  private def timed[A](name: String)(work: => A): A = {
    def load = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    val start = System.nanoTime(); val before = load
    try work finally println(f"lives $name%s: ${(System.nanoTime() - start) / 1e9}%.3f s; load $before%s -> $load%s")
  }
  private def snapshot(): IngestRequest = {
    val bytes = UploadFixtures.header(1) ++ UploadFixtures.pi("first", "s", "user", "head text α", 1)
    val r = UploadFixtures.request(UploadFixtures.source(), 0, bytes)
    r.copy(metadata = r.metadata.copy(title = "Needle in metadata", tags = Nil))
  }
  private def receipt(session: UUID, request: IngestRequest): Record = {
    val result = IngestReceipt(request.requestId, session, 1, UUID.randomUUID())
    Record.IngestReceipt(owner, Uploads.sourceKey(request.source), request.requestId,
      ApiWire.hash(ApiWire.canonical(ApiWire.encode(IngestRequest.codecJson, request))), Value.SemanticJson(ApiWire.encode(IngestReceipt.codecJson, result)))
  }
  /** A kept session: its archive rows and its heads search rows (the expectation, one installation and its slots). */
  private final case class Kept(archive: Vector[Record], search: Vector[Record])
  private def kept(session: UUID, request: IngestRequest): Kept = {
    val id = RevisionId(session, 1)
    val origin = ArchiveOrigin.Legacy(id)
    val s: Record.Source = Record.Source(session, owner, Uploads.sourceKey(request.source), id.revision, None, false)
    val r = new Record.Revision(id, UUID.randomUUID(), origin, Some(request.digest),
      Value.SemanticJson(ApiWire.parse(EpochWriter.envelope(request))), None, request.messages.size, request.files.size)
    val o = Record.Origin(origin, session, None, request.messages.size, 0)
    val messages = request.messages.zipWithIndex.map { (m, n) =>
      Record.Message(origin, n, m.id, Value.SemanticJson(ApiWire.encode(Message.codecJson, m)))
    }
    val files = request.files.zipWithIndex.flatMap { (f, n) =>
      val fid = FileId(origin, n)
      val bytes = utf8(f.content)
      val ref = ValueRef(bytes.size, Digest.hash(bytes))
      Vector(Record.File(fid, ref), Record.FileBlock(fid, 0L, bytes), Record.RevisionFile(id, n, fid, f.path, ref))
    }
    val stamp = request.messages.iterator.flatMap(m => ArchiveProjection.parsedTime(m.timestamp)).maxOption
    val info = chronicle.api.SessionInfo(chronicle.api.ContentView(s.revision, None), s.session, s.owner, s.revision, None,
      request.metadata, request.source, request.completion, request.redacted)
    val p = SessionProjection.liveHead(info, stamp.orElse(ArchiveProjection.latest(info.metadata, Iterator.empty)))
    val named = index(session, s.revision)
    val life = Incarnation.Initial.copy(live = true)
    val e: Record.IndexExpectation = Record.IndexExpectation(heads, session, life.epoch, true, Some(owner), None, None,
      IndexPolicy.Install, Some(named), Some(description(p)))
    val install: Record.IndexInstallation = Record.IndexInstallation(named, life.epoch, None, None, Vector(owner), Some(owner),
      InstallationState.Installed, p.chunks.size, Digest.parse(progress(p).digest), description(p), None, LexicalRule.id, None)
    Kept(Vector(s, r, o, receipt(session, request)) ++ messages ++ files,
      Vector(e, install) ++ p.chunks.zipWithIndex.map((c, n) => piece(install.id, n, c, owner)).toVector)
  }
  /** A purged session after the archive's cleanup: the tombstone and the receipt of its upload, nothing else. */
  private def purged(session: UUID, request: IngestRequest): Vector[Record] = {
    val s: Record.Source = Record.Source(session, owner, Uploads.sourceKey(request.source), 1, None, true)
    Vector(s, receipt(session, request))
  }
  private def dead(namespace: String, session: UUID, epoch: Long): Record.IndexExpectation = {
    val r: Record.IndexExpectation = Record.IndexExpectation(namespace, session, epoch, false, Some(owner), None, None, IndexPolicy.Absent, None, None)
    r
  }
  private val facts: Vector[Record] = Vector(heads, pieces).flatMap(ns => Vector(Record.AdmissionAccount(ns, owner),
    Record.AdmissionMember(ns, owner, group.toString), Record.AdmissionMember(ns, "reserved", group.toString)))

  private def refusal(source: FrozenMemory, importer: StoreImport): Admission =
    try source.admit(importer) catch {
      case e: TransferFailure => fail(s"refused before any reservation: code=${e.code} kind=${e.kind} range=${e.range}")
    }

  test("the default importer admits a purged session's dead heads life beside a kept session and leaves the pristine inventory unchanged") {
    timed("default admission") { ClickHouseFixture { f =>
      val cfg = Engines.config(f.db, Engines.Units)
      val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
      val keptSession = UUID.randomUUID(); val purgedSession = UUID.randomUUID()
      val one = kept(keptSession, snapshot())
      val rows = authority ++ ClickHouseTransferSliceOpen.directory(deployment) ++ facts ++ one.archive ++ one.search ++
        purged(purgedSession, snapshot()) :+ dead(heads, purgedSession, Incarnation.Initial.epoch + 1L)
      val source = new FrozenMemory(TargetId(physical.identity(), f.db.name, Backend.ClickHouse), rows)
      run(ClickHouseTransfer.resource(cfg, deployment, Placement.Store, digest, digest, digest, batches, indexingDefault = false).use { importer =>
        cats.effect.IO.blocking {
          val before = run(TransferPairSupport.pristine(importer))
          assertEquals(refusal(source, importer).inventory, before)
          assertEquals(run(TransferPairSupport.pristine(importer)), before)
        }
      })
    }}
  }

  private def withSearch(f: ClickHouseFixture, engine: ClickHouseEngine): Target = {
    val cfg = Engines.config(f.db, Engines.Units)
    val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
    new Target(f, engine, Engines.Units, families = Vector(new ClickHouseTransferArchiveImport(physical, cfg, batches),
      ClickHouseTransferSearchDispatch(deployment, false, cfg, batches)))
  }
  private def headIndex = new ClickHouseRetrieval(heads, None, 1, None, RetrievalLayout.Manifest)
  private def pieceIndex = new ClickHouseRetrieval(pieces, None, 1, None, RetrievalLayout.Manifest)
  private def lifeOf(engine: ClickHouseEngine, index: ClickHouseRetrieval, id: UUID): Incarnation =
    run(engine.read(v => index.reads(v).incarnation(id.toString)))
  private def backlog(engine: ClickHouseEngine, index: ClickHouseRetrieval): Long = run(engine.read(v => index.reads(v).collectionBacklog.items))

  /** What one engine sent: statements and the longest one, to measure a unit with. */
  private final class Counting {
    val statements = new AtomicLong(0L)
    val longest = new AtomicLong(0L)
    def wrap(inner: PhysicalWire): PhysicalWire = req => {
      val start = System.nanoTime()
      try inner.send(req) finally {
        statements.incrementAndGet()
        longest.accumulateAndGet(System.nanoTime() - start, (a, b) => Math.max(a, b))
      }
    }
  }

  test("a purged session beside a kept one is imported, stopped and reopened, and the readback reproduces the dead life and verifies") {
    timed("purged beside kept") { ClickHouseFixture { f =>
      val keptSession = UUID.randomUUID(); val purgedSession = UUID.randomUUID()
      val one = kept(keptSession, snapshot())
      val rows = authority ++ facts ++ one.archive ++ one.search ++ purged(purgedSession, snapshot()) :+ dead(heads, purgedSession, Incarnation.Initial.epoch + 1L)
      val first = withSearch(f, f.engine())
      val source = new FrozenMemory(first.id, rows)
      run(first.importer.reserve(source.admit(first.importer)))
      val copied = copyTo(first.importer, source, !_.phase.isInstanceOf[Phase.Copy])
      // Each phase opens its own engine: a stopped and reopened promotion.
      val second = withSearch(f, f.engine())
      assertEquals(run(second.importer.journal(source.reservation)), copied)
      val filled = fill(second.importer, source, copied)
      assertEquals(filled.phase, Phase.Ready)
      val checkEngine = f.engine()
      val checker = withSearch(f, checkEngine)
      val verified = run(checker.importer.verifyAt(source.reservation, run(checker.importer.exporting(batches)(ReadbackWitness.scan(source.manifest, _, batches)))))
      assertEquals(run(checker.importer.standing(Some(source.reservation.id))), TargetStanding.Verified(verified))
      // The stored lives, read independently of the export: the kept one open at its epoch, the purged one dead one above.
      assertEquals(lifeOf(checkEngine, headIndex, keptSession), Incarnation.Initial.copy(live = true))
      assertEquals(lifeOf(checkEngine, headIndex, purgedSession), Incarnation(Incarnation.Initial.epoch + 1L, false))
      assertEquals(backlog(checkEngine, headIndex), 0L)
    }}
  }

  test("a life is replayed as its native history in one unit, leaves nothing queued, and later ordinary operations go on from it") {
    timed("replay") { ClickHouseFixture { f =>
      val counting = new Counting
      val engine = f.over(inner => counting.wrap(inner))
      val index = pieceIndex
      run(engine.createTables(index.tables))
      def at(id: UUID) = ClickHouseTransferSearchPiecesRows.expectation(id)
      def install(id: UUID, life: Incarnation): Unit = run(engine.write(w => ClickHouseTransferSearchLives.install(index, w, id.toString, life, at(id))))
      val dead = UUID.randomUUID(); val open = UUID.randomUUID(); val big = UUID.randomUUID()
      install(dead, Incarnation(3L, false))
      install(open, Incarnation(2L, true))
      assertEquals(lifeOf(engine, index, dead), Incarnation(3L, false))
      assertEquals(lifeOf(engine, index, open), Incarnation(2L, true))
      assertEquals(run(engine.read(v => index.reads(v).manifestHead(dead.toString))), None)
      assertEquals(backlog(engine, index), 0L)
      // Three collector calls for each of the five cycles, and no more.
      assertEquals(run(engine.read(v => index.reads(v).collectionCheckpoint)), 15L)
      // The largest life, with earlier lives in the namespace: its unit, measured. Its time is not asserted.
      val before = head(f); val s0 = counting.statements.get; counting.longest.set(0L); val t0 = System.nanoTime()
      install(big, Incarnation(ClickHouseTransferSearchLives.Cap.toLong, true))
      val seconds = (System.nanoTime() - t0) / 1e9
      val versions = f.db.rows(s"SELECT count() AS n FROM control WHERE seq > $before").head.whole("n")
      println(f"lives cap unit: $seconds%.3f s; ${counting.statements.get - s0} statements; longest ${counting.longest.get / 1e9}%.3f s; $versions row versions")
      assertEquals(lifeOf(engine, index, big), Incarnation(ClickHouseTransferSearchLives.Cap.toLong, true))
      // Operations of the ordinary index go on from the number that was installed, not from zero.
      val failed = intercept[RetrievalError](run(engine.write(w => index.on(w).createIncarnation(dead.toString, Incarnation.Initial)(true))))
      assertEquals(failed.code, "conflict")
      assertEquals(run(engine.write(w => index.on(w).createIncarnation(dead.toString, Incarnation(3L, false))(true))), Incarnation(3L, true))
      run(engine.write(w => ClickHouseRetrieval.joint(w)(_.view(index).purgeManifest(open.toString, Incarnation(2L, true)))))
      assertEquals(lifeOf(engine, index, open), Incarnation(3L, false))
    }}
  }

  test("a unit that finds foreign work queued refuses, and stores nothing of the life") {
    timed("foreign work") { ClickHouseFixture { f =>
      val engine = f.engine()
      val index = pieceIndex
      run(engine.createTables(index.tables))
      val foreign = UUID.randomUUID(); val target = UUID.randomUUID()
      run(engine.write { w =>
        index.on(w).createIncarnation(foreign.toString, Incarnation.Initial)(true)
        ClickHouseRetrieval.joint(w)(_.view(index).purgeManifest(foreign.toString, Incarnation(0L, true)))
      })
      assertEquals(backlog(engine, index), 1L)
      val checkpoint = run(engine.read(v => index.reads(v).collectionCheckpoint))
      val k = ClickHouseTransferSearchPiecesRows.expectation(target)
      val failure = refused(Refusal.TargetChanged, Some(Logical.IndexExpectation))(
        run(engine.write(w => ClickHouseTransferSearchLives.install(index, w, target.toString, Incarnation(2L, false), k))))
      assertEquals(failure.range, Some(rangeOf(k)))
      assertEquals(lifeOf(engine, index, target), Incarnation.Initial)
      assertEquals(backlog(engine, index), 1L)
      assertEquals(run(engine.read(v => index.reads(v).collectionCheckpoint)), checkpoint)
      assertEquals(lifeOf(engine, index, foreign), Incarnation(1L, false))
    }}
  }

  test("lives beyond what a frozen source can hold, or above the measured cap, are refused whole before any reservation") {
    timed("refusals") { ClickHouseFixture { f =>
      val t = withSearch(f, f.engine())
      val before = run(TransferPairSupport.pristine(t.importer))
      def refuse(code: Refusal, k: Key, rows: Vector[Record]): Unit = {
        val failure = refused(code, Some(k.kind))(new FrozenMemory(t.id, authority ++ facts ++ rows).admit(t.importer))
        assertEquals(failure.range, Some(rangeOf(k)))
        assertEquals(run(TransferPairSupport.pristine(t.importer)), before)
      }
      val a = UUID.randomUUID(); val b = UUID.randomUUID()
      val cap = ClickHouseTransferSearchLives.Cap.toLong
      // One above the cap, beside a valid neighbour: no remedy, an epoch never decreases.
      refuse(Refusal.Limit, ClickHouseTransferSearchPiecesRows.expectation(b),
        purged(a, snapshot()) ++ purged(b, snapshot()) ++ Vector(dead(pieces, a, 1L), dead(pieces, b, cap + 1L)))
      // A heads life advanced further than a purge advances it is not representable.
      refuse(Refusal.UnrepresentableStaging, ClickHouseTransferSearchHeadsRows.expectationKey(a),
        purged(a, snapshot()) :+ dead(heads, a, 2L))
      // A live headless pieces life (a failed first preparation's draft, no tombstone, no publication): retry or purge first.
      val one = kept(a, snapshot())
      val draft: Record.IndexExpectation = Record.IndexExpectation(pieces, a, 1L, true, Some(owner), None, None, IndexPolicy.Absent, None, None)
      refuse(Refusal.UnrepresentableStaging, ClickHouseTransferSearchPiecesRows.expectation(a), one.archive ++ one.search :+ draft)
    }}
  }

  test("pieces lives up to the cap are installed one in a unit, read back equal, and damage to a stored life defeats the verification") {
    timed("cap import") { ClickHouseFixture { f =>
      // Epochs in key order: every unit but the first runs with earlier advanced lives already in the namespace.
      val epochs = Vector(1L, 2L, 3L, 4L, 6L, 9L, 12L, ClickHouseTransferSearchLives.Cap.toLong)
      val lives = epochs.zipWithIndex.map((e, n) => new UUID(0L, n.toLong + 1L) -> e)
      val quiet = new UUID(0L, 100L)
      val rows = authority ++ facts ++ lives.flatMap((id, _) => purged(id, snapshot())) ++ purged(quiet, snapshot()) ++
        lives.map((id, e) => dead(pieces, id, e))
      val counting = new Counting
      val measured = withSearch(f, f.over(inner => counting.wrap(inner)))
      val source = new FrozenMemory(measured.id, rows)
      run(measured.importer.reserve(source.admit(measured.importer)))
      var at = copyTo(measured.importer, source, !_.phase.isInstanceOf[Phase.Copy])
      while (at.phase != Phase.Ready) {
        val s0 = counting.statements.get; val t0 = System.nanoTime(); counting.longest.set(0L)
        val entry = run(measured.importer.fill(source.reservation, at, batches))
        println(f"lives step ${at.sequence.value}%d: ${(System.nanoTime() - t0) / 1e9}%.3f s; ${counting.statements.get - s0} statements; " +
          f"longest ${counting.longest.get / 1e9}%.3f s; ${entry.evidence.asInstanceOf[CommitEvidence.ClickHouse].cost}")
        at = entry.next
      }
      val checkEngine = f.engine()
      val checker = withSearch(f, checkEngine).importer
      def scan = run(checker.exporting(batches)(ReadbackWitness.scan(source.manifest, _, batches)))
      val verified = run(checker.verifyAt(source.reservation, scan))
      assertEquals(run(checker.standing(Some(source.reservation.id))), TargetStanding.Verified(verified))
      lives.foreach((id, e) => assertEquals(lifeOf(checkEngine, pieceIndex, id), Incarnation(e, false)))
      assertEquals(lifeOf(checkEngine, pieceIndex, quiet), Incarnation.Initial)
      assertEquals(backlog(checkEngine, pieceIndex), 0L)

      // Damage is planted in the stored form and read back before the readers are asked.
      val b64 = java.util.Base64.getUrlEncoder.withoutPadding()
      def lifeKey(id: UUID) = b64.encodeToString(pieces.getBytes(UTF_8)) + "/" + b64.encodeToString(id.toString.getBytes(UTF_8))
      val table = "retrieval.stage-life"
      val (victim, epoch) = lives(3)
      val original = run(checkEngine.read(_.get(table, lifeKey(victim)))).get
      assertEquals(original.columns.n1, epoch)
      def plant(id: UUID, row: ponygirls.clickhouse.Row): Unit = run(checkEngine.write(_.put(row)))
      // A wrong stored epoch, the archive unchanged.
      plant(victim, original.copy(columns = original.columns.copy(n1 = epoch + 1L)))
      assertEquals(lifeOf(checkEngine, pieceIndex, victim), Incarnation(epoch + 1L, false))
      refused(Refusal.ManifestMismatch, Some(Logical.IndexExpectation))(scan)
      // A life row deleted.
      run(checkEngine.write(_.delete(table, lifeKey(victim))))
      assertEquals(lifeOf(checkEngine, pieceIndex, victim), Incarnation.Initial)
      refused(Refusal.ManifestMismatch, Some(Logical.IndexExpectation))(scan)
      plant(victim, original)
      scan
      // A stored row equal to the initial life.
      plant(quiet, original.copy(key = lifeKey(quiet), columns = original.columns.copy(n1 = 0L, n2 = 0L)))
      assertEquals(run(checkEngine.read(_.get(table, lifeKey(quiet)))).map(r => (r.columns.n1, r.columns.n2)), Some((0L, 0L)))
      refused(Refusal.ManifestMismatch, Some(Logical.IndexExpectation))(scan)
      run(checkEngine.write(_.delete(table, lifeKey(quiet))))
      scan
    }}
  }
}
