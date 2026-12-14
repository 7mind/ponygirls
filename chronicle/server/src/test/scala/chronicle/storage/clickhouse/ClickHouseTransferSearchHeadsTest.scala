package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.{ArchiveProjection, EpochWriter, SessionProjection, UploadFixtures, Uploads, Wire as ApiWire}
import chronicle.api.{IngestReceipt, IngestRequest, Message}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import ponygirls.clickhouse.{ClickHouseEngine, Engines, ManualPace, RuntimeInventory as Physical, StagedValue, Wire as PhysicalWire, WireLost, WireRequest}
import ponygirls.retrieval.Incarnation
import scala.concurrent.duration.*
import ponygirls.retrieval.lexical.LexicalRule

final class ClickHouseTransferSearchHeadsTest extends ClickHouseTransferFixture {
  // Limit from the suite's first measurements (owner decision Q600: a case newly registered on ClickHouse; set by the
  // coordinator, not by the unit). Largest completed case (faults and inverse): 109.6 s on 13 December, host load 46 to 49; the substituted-stage case 84 s at load about 46.
  // Three times that, rounded up to 15 s: 330 s (before: the leg bound of 5 minutes).
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(330, java.util.concurrent.TimeUnit.SECONDS)
  import ClickHouseTransferSearchHeadsRows.*
  private val owner = "owner"
  private val id = RevisionId(UUID.randomUUID(), 1)
  private val origin = ArchiveOrigin.Legacy(id)

  private final case class Input(archive: Vector[Record], expectation: Record.IndexExpectation,
    installation: Record.IndexInstallation, slots: Vector[Record.IndexPiece]) {
    def search: Vector[Record] = Vector(expectation, installation) ++ slots
  }
  private def fixture(request: IngestRequest): Input = {
    val key = Uploads.sourceKey(request.source)
    val s: Record.Source = Record.Source(id.session, owner, key, id.revision, None, false)
    val r = new Record.Revision(id, UUID.randomUUID(), origin, Some(request.digest),
      Value.SemanticJson(ApiWire.parse(EpochWriter.envelope(request))), None, request.messages.size, request.files.size)
    val o = Record.Origin(origin, id.session, None, request.messages.size, 0)
    val messages = request.messages.zipWithIndex.map { (m, i) =>
      Record.Message(origin, i, m.id, Value.SemanticJson(ApiWire.encode(Message.codecJson, m)))
    }
    val files = request.files.zipWithIndex.flatMap { (f, i) =>
      val fid = FileId(origin, i)
      val bytes = utf8(f.content)
      val ref = ValueRef(bytes.size, Digest.hash(bytes))
      Vector(Record.File(fid, ref), Record.FileBlock(fid, 0L, bytes), Record.RevisionFile(id, i, fid, f.path, ref))
    }
    val receipt = IngestReceipt(request.requestId, s.session, s.revision, UUID.randomUUID())
    val receiptRow = Record.IngestReceipt(s.owner, s.sourceKey, request.requestId,
      ApiWire.hash(ApiWire.canonical(ApiWire.encode(IngestRequest.codecJson, request))), Value.SemanticJson(ApiWire.encode(IngestReceipt.codecJson, receipt)))
    val archive = Vector(s, r, o, receiptRow) ++ messages ++ files
    // Build fixture evidence from the product projection, not from scratch or the target's readback.
    val stamp = request.messages.iterator.flatMap(m => ArchiveProjection.parsedTime(m.timestamp)).maxOption
    val info = chronicle.api.SessionInfo(chronicle.api.ContentView(s.revision, None), s.session, s.owner, s.revision, None,
      request.metadata, request.source, request.completion, request.redacted)
    val p = SessionProjection.liveHead(info, stamp.orElse(ArchiveProjection.latest(info.metadata, Iterator.empty)))
    val i = index(s.session, s.revision)
    val incarnation = Incarnation.Initial.copy(live = true)
    val e: Record.IndexExpectation = Record.IndexExpectation(namespace, s.session, incarnation.epoch, true, Some(s.owner), None, None,
      IndexPolicy.Install, Some(i), Some(description(p)))
    val install: Record.IndexInstallation = Record.IndexInstallation(i, incarnation.epoch, None, None, Vector(owner), Some(owner), InstallationState.Installed,
      p.chunks.size, Digest.parse(progress(p).digest), description(p), None, LexicalRule.id, None)
    Input(archive, e, install, p.chunks.zipWithIndex.map((c, i) => piece(install.id, i, c, owner)).toVector)
  }
  private def timed[A](name: String)(work: => A): A = {
    def load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    val start = System.nanoTime(); val before = load
    try work finally println(f"heads $name%s: ${(System.nanoTime() - start) / 1e9}%.3f s; load $before%s -> $load%s")
  }
  private def snapshotRequest(): IngestRequest = {
    val bytes = UploadFixtures.header(1) ++ UploadFixtures.pi("first", "s", "user", "head text α", 1)
    val r = UploadFixtures.request(UploadFixtures.source(), 0, bytes)
    r.copy(metadata = r.metadata.copy(title = "Needle in metadata", tags = Nil))
  }
  private def checkPristine(f: ClickHouseFixture, rows: Vector[Record], code: Refusal, k: Key): Unit = {
    val cfg = Engines.config(f.db, Engines.Units)
    val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
    val t = new Target(f, f.engine(), Engines.Units, families = Vector(new ClickHouseTransferArchiveImport(physical, cfg, batches),
      new ClickHouseTransferSearchHeads(cfg, batches, defaultIndexing = false)))
    val source = new FrozenMemory(t.id, authority ++ rows)
    val before = run(TransferPairSupport.pristine(t.importer))
    assertEquals(refused(code, Some(k.kind))(source.admit(t.importer)).range, Some(rangeOf(k)))
    assertEquals(run(TransferPairSupport.pristine(t.importer)), before)
  }

  // The pieces namespace the default also registers: a held expectation for the same session and its admission facts.
  private def pieceFacts: Vector[Record] = Vector(Record.IndexExpectation(SessionProjection.piecesNamespace, id.session,
    Incarnation.Initial.epoch, false, Some(owner), Some(UUID.randomUUID()), Some(profile.preferred.profile), IndexPolicy.Held(Hold.IndexingDisabled), None, None)) ++
    Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace).flatMap(ns => Vector(Record.AdmissionAccount(ns, owner),
      Record.AdmissionMember(ns, owner, group.toString), Record.AdmissionMember(ns, "reserved", group.toString)))
  private def defaultImporter(f: ClickHouseFixture, rows: Vector[Record])(check: (StoreImport, FrozenMemory) => Unit): Unit = {
    val cfg = Engines.config(f.db, Engines.Units)
    val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
    val source = new FrozenMemory(TargetId(physical.identity(), f.db.name, Backend.ClickHouse), authority ++ rows)
    run(ClickHouseTransfer.resource(cfg, deployment, Placement.Store, digest, digest, digest, batches).use { importer =>
      cats.effect.IO.blocking(check(importer, source))
    })
  }

  test("the default importer admits complete heads evidence and leaves the pristine inventory unchanged") { timed("registered default") { ClickHouseFixture { f =>
    val input = fixture(snapshotRequest())
    defaultImporter(f, input.archive ++ input.search ++ pieceFacts) { (importer, source) =>
      val before = run(TransferPairSupport.pristine(importer))
      assertEquals(source.admit(importer).inventory, before)
      assertEquals(run(TransferPairSupport.pristine(importer)), before)
    }
  }}}

  test("the default importer refuses incomplete or disagreeing heads for the contract's own reason, not as an unregistered kind") { timed("registered default refusals") { ClickHouseFixture { f =>
    val input = fixture(snapshotRequest())
    val removed = input.slots.last
    val first = input.slots.head
    val replaced = first.copy(postings = first.postings.copy(digest = Digest.hash(utf8("wrong postings"))))
    val cases = Vector[(Vector[Record], Refusal, Key)](
      (input.archive ++ pieceFacts, Refusal.MissingLink, key(input.expectation)),
      (input.archive ++ input.search.filterNot(_ == removed) ++ pieceFacts, Refusal.InvalidDensity, key(removed)),
      (input.archive ++ input.search.map(r => if (r == first) replaced else r) ++ pieceFacts, Refusal.InvalidPosting, key(first)))
    cases.foreach { (rows, code, k) =>
      defaultImporter(f, rows) { (importer, source) =>
        val before = run(TransferPairSupport.pristine(importer))
        assertEquals(refused(code, Some(k.kind))(source.admit(importer)).range, Some(rangeOf(k)))
        assertEquals(run(TransferPairSupport.pristine(importer)), before)
      }
    }
  }}}

  test("frozen parents exclude a missing whole expectation kind and disagreeing dense postings") { timed("frozen closure") { ClickHouseFixture { f =>
    val input = fixture(snapshotRequest())
    checkPristine(f, input.archive, Refusal.MissingLink, key(input.expectation))
    val removed = input.slots.last
    checkPristine(f, input.archive ++ input.search.filterNot(_ == removed), Refusal.InvalidDensity, key(removed))
    val first = input.slots.head
    val replaced = first.copy(postings = first.postings.copy(digest = Digest.hash(utf8("wrong postings"))))
    checkPristine(f, input.archive ++ input.search.map(r => if (r == first) replaced else r), Refusal.InvalidPosting, key(first))
  }}}

  test("one slot above the measured part refuses without changing the pristine inventory") { timed("part limit") { ClickHouseFixture { f =>
    val base = snapshotRequest()
    val r = base.copy(metadata = base.metadata.copy(workdir = Some(""), gitRemote = Some("fixture-remote"), gitCommit = Some("fixture-commit")))
    val tagCount = PartSlots + 1 - ArchiveProjection.metadataValues(r.metadata, r.source).size
    val input = fixture(r.copy(metadata = r.metadata.copy(tags = List.tabulate(tagCount)(i => s"imported-tag-$i"))))
    checkPristine(f, input.archive ++ input.search, Refusal.Limit, key(input.installation))
  }}}

  private def line(req: WireRequest, kind: String): Boolean = ClickHouseFixture.named(req) == "block" &&
    new String(req.body, UTF_8).contains(s"\"kind\":\"$kind\"")

  test("a same-width substituted stage is refused at the importer's acknowledgement and the correct batch then completes") { timed("substituted stage") { ClickHouseFixture { f =>
    val cfg = Engines.config(f.db, Engines.Units)
    val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
    val heads = new ClickHouseTransferSearchHeadsPromotion(cfg, defaultIndexing = false)
    val table = heads.tables.head.name
    val input = fixture(snapshotRequest())
    val source = new FrozenMemory(TargetId(physical.identity(), f.db.name, Backend.ClickHouse), authority ++ input.archive ++ input.search)
    val r = source.reservation
    val begun = new AtomicBoolean(false)
    val armed = new AtomicBoolean(false)
    val substituted = new AtomicBoolean(false)
    val posting = "\"posting_data\":[".getBytes(UTF_8)
    // The stored row keeps the width of the row the importer sent: the last digit of the first posting changes.
    def substitute(body: Array[Byte]): Array[Byte] = {
      val at = Iterator.from(0).takeWhile(i => i + posting.length < body.length).find(i =>
        body.startsWith(posting, i) && body(i + posting.length) >= '0'.toByte && body(i + posting.length) <= '9'.toByte).get + posting.length
      val last = Iterator.from(at).takeWhile(i => body(i) >= '0'.toByte && body(i) <= '9'.toByte).max
      body.updated(last, (if (body(last) == '9'.toByte) '8' else (body(last) + 1).toChar).toByte)
    }
    val t = new ClickHouseTransfer(f.over(inner => req => {
      val send = if (ClickHouseFixture.text(req).startsWith(s"INSERT INTO $table ") && armed.get() && substituted.compareAndSet(false, true)) req.copy(body = substitute(req.body)) else req
      if (line(req, "retrieval.stage-pair-page") && line(req, "retrieval.stage-attempt")) begun.set(true)
      inner.send(send)
    }), physical, cfg, deployment, Placement.Store, digest, digest, digest, batches,
      Vector(new ClickHouseTransferArchiveImport(physical, cfg, batches), new ClickHouseTransferSearchHeads(cfg, batches, false)))
    run(t.reserve(source.admit(t)))
    var at = copyTo(t, source, !_.phase.isInstanceOf[Phase.Copy])
    while (!begun.get()) {
      assertNotEquals(at.phase, Phase.Ready)
      at = run(t.fill(r, at, batches)).next
    }
    val checkEngine = f.engine()
    val checker = new ClickHouseTransfer(checkEngine, physical, cfg, deployment, Placement.Store, digest, digest, digest, batches,
      Vector(new ClickHouseTransferArchiveImport(physical, cfg, batches), new ClickHouseTransferSearchHeads(cfg, batches, false)))
    assertEquals(run(checker.journal(r)), at)
    val headBefore = head(f)
    armed.set(true)
    refused(Refusal.InvalidBytes)(run(t.fill(r, at, batches)))
    assert(substituted.get())
    assertEquals(run(checker.journal(r)), at)
    assertEquals(run(checker.committed(r, at.sequence)), None)
    assertEquals(f.db.rows("SELECT count() AS n FROM control WHERE kind='retrieval.stage-range'").head.whole("n"), 0L)
    // The attempt's intent (and the state row that names it) is persisted before its INSERT, in a unit with its
    // header row ('commit'); nothing else of the control moved and no head is named.
    assertEquals(f.db.rows(s"SELECT DISTINCT kind FROM control WHERE seq > $headBefore AND kind != 'commit'").map(_.text("kind")).toSet,
      Set(ClickHouseTransferRows.Intent, ClickHouseTransferRows.State))
    assertEquals(run(checkEngine.read(v => heads.adapter.reads(v).manifestHead(id.session.toString))), None)
    val spent = f.db.rows(s"SELECT DISTINCT stage FROM $table").map(_.text("stage")).toSet
    assertEquals(spent.size, 1)

    val landed = run(t.fill(r, at, batches))
    val named = landed.evidence.asInstanceOf[CommitEvidence.ClickHouse].stages
    assertEquals(named.size, 1)
    assert(!spent.contains(new String(named.head.stage.toArray, UTF_8)))
    assertEquals(fill(t, source, landed.next).phase, Phase.Ready)
    run(t.exporting(batches)(ReadbackWitness.scan(source.manifest, _, batches)))
  }}}

  test("unacknowledged and expired payloads and a pending naming reply do not advance the transfer") { timed("append faults") { ClickHouseFixture { f =>
    val cfg = Engines.config(f.db, Engines.Units)
    val physical = new Physical(f.db.direct, f.db.name, Engines.Units)
    val heads = new ClickHouseTransferSearchHeadsPromotion(cfg, defaultIndexing = false)
    val table = heads.tables.head.name
    val inner = f.db.wire()
    def importer(engine: ClickHouseEngine) = new ClickHouseTransfer(engine, physical, cfg, deployment, Placement.Store, digest, digest,
      digest, batches, Vector(new ClickHouseTransferArchiveImport(physical, cfg, batches), new ClickHouseTransferSearchHeads(cfg, batches, false)))
    val input = fixture(snapshotRequest())
    val source = new FrozenMemory(TargetId(physical.identity(), f.db.name, Backend.ClickHouse), authority ++ input.archive ++ input.search)
    val r = source.reservation
    val begun = new AtomicBoolean(false)
    def atStep[A](label: String)(work: => A): A = try work catch {
      case e: TransferFailure => throw new AssertionError(s"$label: ${e.code}, kind=${e.kind}", e)
    }
    val mode = new AtomicReference("initial")
    def observed: PhysicalWire = req => {
      val answer = inner.send(req)
      if (answer.status == 200) {
        if (line(req, "retrieval.stage-pair-page") && line(req, "retrieval.stage-attempt")) begun.set(true)
        if (ClickHouseFixture.text(req).startsWith(s"INSERT INTO $table ")) {
          if (mode.compareAndSet("lose payload", "lost payload")) throw WireLost(WireLost.Reason.Connection)
          mode.compareAndSet("age payload", "age opening")
        }
        if (ClickHouseFixture.named(req) == "opening read" && mode.compareAndSet("age opening", "aged")) {
          val json = ApiWire.parse(new String(answer.body, UTF_8))
          val stamp = json.hcursor.get[Long]("stamp").orElse(json.hcursor.get[String]("stamp").map(_.toLong)).toOption.get
          val advanced = stamp + cfg.collection.stagingHorizon.toMillis + 1L
          val moved = json.mapObject(_.add("stamp", Json.fromLong(advanced)))
          Engines.answered(req, moved.noSpaces + "\n")
        } else answer
      } else {
        println(s"fault fixture native refusal: http=${answer.status}, code=${answer.exceptionCode}, mode=${mode.get()}")
        answer
      }
    }
    val t = importer(f.over(_ => observed))
    atStep("reserve")(run(t.reserve(source.admit(t))))
    var at = atStep("copy")(copyTo(t, source, !_.phase.isInstanceOf[Phase.Copy]))
    while (!begun.get()) {
      assertNotEquals(at.phase, Phase.Ready)
      at = atStep(s"to begin (${at.sequence.value})")(run(t.fill(r, at, batches))).next
    }
    def unchanged(checker: ClickHouseTransfer): Unit = {
      assertEquals(atStep(s"unchanged after ${mode.get()}")(run(checker.journal(r))), at)
      assertEquals(run(checker.committed(r, at.sequence)), None)
      assertEquals(f.db.rows("SELECT count() AS n FROM control WHERE kind='retrieval.stage-range'").head.whole("n"), 0L)
    }
    mode.set("lose payload")
    refused(Refusal.Interrupted)(run(t.fill(r, at, batches)))
    assertEquals(mode.get(), "lost payload")
    unchanged(t)
    mode.set("age payload")
    refused(Refusal.Interrupted)(run(t.fill(r, at, batches)))
    assertEquals(mode.get(), "aged")
    val checkEngine = f.engine()
    val checker = importer(checkEngine)
    unchanged(checker)

    // Hold the exact control request in the fault seam. Expire only the caller's monotonic clock;
    // the saved request can still land in the live database. No second logical operation is started.
    val pace = new ManualPace
    val sent = new AtomicReference[WireRequest]()
    val release = new CountDownLatch(1)
    val wire: PhysicalWire = req => {
      if (line(req, "retrieval.stage-range") && sent.compareAndSet(null, req)) {
        pace.advance(cfg.units.duration + 1.milli)
        pace.duringNextPause(() => Engines.await(release))
        throw WireLost(WireLost.Reason.Connection)
      }
      inner.send(req)
    }
    val landed = run(Engines.over(f.db, Engines.Units, wire, pace).use { engine => IO.blocking {
      val pending = importer(engine)
      try {
        refused(Refusal.Interrupted)(run(pending.fill(r, at, batches)))
        unchanged(checker)
        assert(sent.get() != null)
        assertEquals(inner.send(sent.get()).status, 200)
        run(checker.committed(r, at.sequence)).get
      } finally release.countDown()
    } })
    assertEquals(atStep("replay exact landed receipt")(run(checker.fill(r, at, batches))), landed)
    val physicalStages = f.db.rows(s"SELECT DISTINCT stage FROM $table").map(_.text("stage")).toSet
    val named = landed.evidence.asInstanceOf[CommitEvidence.ClickHouse].stages
    assertEquals(named.size, 1)
    assertEquals(physicalStages.size, 3)
    assert(physicalStages.contains(new String(named.head.stage.toArray, UTF_8)))
    assertEquals(atStep("seal, switch and finish")(fill(checker, source, landed.next)).phase, Phase.Ready)
    def scan = run(checker.exporting(batches)(ReadbackWitness.scan(source.manifest, _, batches)))
    scan
    val stage = new String(named.head.stage.toArray, UTF_8)
    val rangeKind = "retrieval.stage-range"
    val rangeKey = f.db.rows(s"SELECT key FROM control WHERE kind='$rangeKind' AND s1='$stage'").head.text("key")
    val range = run(checkEngine.read(_.get(rangeKind, rangeKey))).get
    val readPin = run(checkEngine.read(v => heads.adapter.reads(v).manifestHead(id.session.toString))).get.pin
    val orphan = UUID.randomUUID().toString
    run(checkEngine.write(v => heads.adapter.on(v).createIncarnation(orphan, Incarnation.Initial)(true)))
    refused(Refusal.MissingLink, Some(Logical.IndexExpectation))(scan)
    val b64 = java.util.Base64.getUrlEncoder.withoutPadding()
    def encoded(text: String): String = b64.encodeToString(text.getBytes(UTF_8))
    val lifeKey = encoded(namespace) + "/" + encoded(orphan)
    run(checkEngine.write(_.delete("retrieval.stage-life", lifeKey)))

    val declared = input.slots.size
    val tail = range.copy(key = range.key.take(range.key.lastIndexOf('/') + 1) + f"$declared%010d",
      columns = range.columns.copy(n1 = declared.toLong, n2 = 1L))
    run(checkEngine.write(_.put(tail)))
    assertEquals(run(checkEngine.read(v => heads.adapter.reads(v).manifestPieces(id.session.toString, readPin, 0, declared))).size, declared)
    refused(Refusal.InvalidDensity, Some(Logical.IndexPiece))(scan)
    run(checkEngine.write(_.delete(tail.kind, tail.key)))

    val chunkTable = heads.tables.head
    val origin = f.db.rows(s"SELECT namespace, source FROM $table WHERE stage='$stage' LIMIT 1").head
    val ns = origin.text("namespace"); val src = origin.text("source")
    val staged = run(checkEngine.read(_.staged(chunkTable, ns, src, stage, 0L, declared)))
    val posting = chunkTable.columns.indexWhere(_.name == "posting_data")
    val first = staged.head
    val changed = first.values(posting) match {
      case StagedValue.Wholes(bits) => StagedValue.Wholes(bits.updated(bits.size - 1, bits.last ^ 1L))
      case _ => fail("expected packed postings")
    }
    val wrong = first.copy(values = first.values.updated(posting, changed))
    val substituted = run(checkEngine.staging(_.open(chunkTable, ns, src)))
    substituted.insert(staged.updated(0, wrong))
    run(checkEngine.write(v => v.put(range.copy(columns = range.columns.copy(s1 = v.record(substituted))))))
    refused(Refusal.InvalidPosting, Some(Logical.IndexPiece))(scan)
    run(checkEngine.write(_.put(range)))
    scan
  }}}

}
