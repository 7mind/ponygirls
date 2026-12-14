package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PublicationFixtures.*
import chronicle.UploadFixtures.{Content as Data, declaration, part, pi, send}
import chronicle.api.UploadOpen
import chronicle.storage.files.{FileLayout, RootBinding}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.clickhouse.{Engines, ReadView, Row, RuntimeInventory as Physical}
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.control.NonFatal

/** The families that name revisions as parents (Uploads, Work, Publications) on an archive whose bytes lie in a
  * directory. Every case runs on a real directory-placed ClickHouse archive written by the product's own writers
  * (uploads, ingests, the publishing worker). The parents are read from the rows the product stored and from the
  * directory, by a reader of this test that holds no expected answer; the joined positive case with the Archive
  * family's own implementation of the interface is owed to the control unit.
  *
  * Every plant is made in the store's own stored form, read back before the families are called, and undone. */
final class ClickHouseTransferFilesParentsTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound
  private val owner = "a"
  private val limits = ClickHouseTransferPublicationCoreImport.limits
  private val wide = Bounds.Production
  private val witness = Digest.hash(utf8("files parents"))

  private def files[A](work: (ClickHouseFixture, ClickHouseStorage, Path) => A): A =
    ClickHouseFilesystemAdapter.withDisk { (fixture, root) =>
      Using.resource(ClickHouseFilesystemAdapter.diskSelection(root)) { selection =>
        work(fixture, ClickHouseFilesystemAdapter.open(fixture.engine(), fixture.limits, config, selection, UnitSeam.none), root.path)
      }
    }
  private def placementOf(storage: ClickHouseStorage): Placement.Files = Placement.Files(storage.filePlacement.get.binding)
  private def parentsOf(storage: ClickHouseStorage) = new StoredParents(placementOf(storage), storage)
  private def engineConfig(fixture: ClickHouseFixture) = Engines.config(fixture.db, Engines.Units)

  /** The reservation of a transfer of this directory archive, fixed at the store's present head. */
  private def target(fixture: ClickHouseFixture, storage: ClickHouseStorage): ExportWitness.Target = {
    val physical = new Physical(fixture.db.direct, fixture.db.name, Engines.Units)
    val id = TargetId(physical.identity(), fixture.db.name, Backend.ClickHouse)
    val freeze = FreezeId(UUID.randomUUID())
    val placement = placementOf(storage)
    val frozen = Frozen(FreezeRequest(freeze, id, placement), Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(), freeze.value,
      Instant.EPOCH, placement, witness, witness, witness, witness))
    val head = physical.current().get
    ExportWitness.Target(Reservation(frozen, witness), NativeHead(id, head.sequence, utf8(head.id)))
  }

  // The first upload ends on a SHA-256 block boundary; the append ends exactly one byte past one, in two parts.
  private val firstData: Data = {
    def whole(n: Int) = UploadFixtures.header(3) ++ pi("q", "s", "user", "a" * n, 1)
    whole((1 to 64).find(n => whole(n).raw.getBytes(UTF_8).length % 64 == 0).get)
  }
  private val deltaOne: Data = {
    def delta(n: Int) = pi("a", "q", "assistant", "x" * n, 2)
    val n = (1 to 64).find(n => (firstData ++ delta(n) ++ pi("r", "a", "user", "second", 3)).raw.getBytes(UTF_8).length % 64 == 1).get
    delta(n)
  }
  private val deltaTwo: Data = pi("r", "a", "user", "second", 3)
  private val secondData: Data = firstData ++ deltaOne ++ deltaTwo

  private def uploaded(storage: ClickHouseStorage): Unit = {
    val uploads = storage.uploadStore(UploadPolicy.production)
    val id = identity()
    val one = uploads.open(owner, declaration(id, 0, firstData, None)).uploadId
    send(uploads, owner, one, part(0, firstData))
    uploads.commit(owner, one)
    val two = uploads.open(owner, declaration(id, 1, secondData, Some(firstData))).uploadId
    send(uploads, owner, two, part(0, deltaOne))
    send(uploads, owner, two, part(1, deltaTwo))
    uploads.commit(owner, two)
  }
  /** Two revisions of one source, a publication of the first, then a queued job of the second: the head is newer than the
    * published revision. */
  private def published(storage: ClickHouseStorage): UUID = {
    val asked = request(dense(68))
    val first = storage.ingest(owner, asked)
    assert(ModelFixtures.worker(storage, new Scripted, new Vectors, config, new WorkerLog().logger).once.unsafeRunSync())
    storage.ingest(owner, request(dense(70), Some(asked.source), 1))
    first.sessionId
  }

  private def compactOf(data: Data): Vector[Byte] = ResumableSha256().update(data.raw.getBytes(UTF_8)).state.toVector.take(40)
  private def uploadsPage(storage: ClickHouseStorage, at: ExportWitness.Target, kind: Logical, parents: ClickHouseTransferArchiveParents): Page =
    storage.reading(ClickHouseTransferUploads.page(_, at, kind, None, wide, parents))
  private def uploadsAudit(storage: ClickHouseStorage, at: ExportWitness.Target, parents: ClickHouseTransferArchiveParents): Unit = {
    var after = Option.empty[Bytes]
    var steps = 0
    while (steps == 0 || after.nonEmpty) {
      assert(steps < 20)
      after = storage.reading(ClickHouseTransferUploads.checkProducts(_, at, after, wide, parents))
      steps += 1
    }
  }
  private def refusal[A](work: => A): TransferFailure = intercept[TransferFailure](work)
  private def refusedWith(codes: Set[Refusal], kinds: Set[Logical])(work: => Any): Unit = {
    val error = refusal(work)
    assert(codes(error.code) && error.kind.forall(kinds), s"unexpected refusal ${error.code} ${error.kind}")
  }

  /** The source and revision records that an exporter of this archive would hold, from the stored rows. */
  private def sourceRecords(storage: ClickHouseStorage, parents: ClickHouseTransferArchiveParents, session: UUID): Vector[Record] = storage.reading { view =>
    val s = SrcRow.value(view.get(ChronicleKinds.Src.name, ChronicleKinds.Src.key(session)).get)
    val source: Record = Record.Source(s.id, s.owner, s.key, s.head, s.published.map(_.generation), s.tombstone)
    source +: (1 to s.head).toVector.flatMap { n =>
      parents.revision(view, RevisionId(session, n)).toVector.flatMap((revision, held) => Vector[Record](revision) ++ held)
    }
  }
  private def receiptsOf(uploads: Vector[Record.TerminalUpload]): Vector[Record] = uploads.collect {
    case r if r.receipt.nonEmpty => Record.IngestReceipt(r.owner, r.sourceKey, r.request, r.declarationDigest, r.receipt.get)
  }
  private def sourceView(records: Vector[Record], frozen: Frozen): ExportView = new ExportView {
    val witness: ExportWitness = ExportWitness.Source(frozen)
    def requireUnchanged = IO.unit
    def validateClosure = IO.unit
    def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO(fail("unexpected file window"))
    def page(kind: Logical, after: Option[Cursor]): IO[Page] = IO {
      val rest = records.filter(_.kind == kind).sortBy(key)(using keyOrder)
        .filter(r => after.forall(c => keyOrder.lt(c.position.asInstanceOf[CursorPosition.Keyset].last, key(r))))
      val take = rest.take(32)
      Page(take, Option.when(rest.size > take.size)(Cursor(kind, witness.snapshot, CursorPosition.Keyset(key(take.last)))))
    }
  }
  private def frozenRecord(view: ExportView): ClickHouseTransferKindSeam.FrozenRecord = new ClickHouseTransferKindSeam.FrozenRecord {
    val source: ExportView = view
    def block(field: ValueField, offset: Long): IO[Record.ValueBlock] = IO(fail("unexpected value block"))
  }
  private def stageOf(records: Vector[Record], frozen: Frozen): ClickHouseTransferKindSeam.StageView = new ClickHouseTransferKindSeam.StageView {
    val binding = ExportWitness.Source(frozen).snapshot
    val bounds = wide
    def get(target: Link): Option[Record] = records.find(r => Link.Exact(key(r)) == target)
    def next(kind: Logical, prefix: Vector[Part], after: Option[Key]): Option[Record] =
      records.filter(r => r.kind == kind && key(r).parts.startsWith(prefix)).sortBy(key)(using keyOrder).find(r => after.forall(keyOrder.lt(_, key(r))))
    def group(kind: Logical, prefix: Vector[Part]): Vector[Record] =
      records.filter(r => r.kind == kind && key(r).parts.startsWith(prefix)).sortBy(key)(using keyOrder)
    def block(parent: Key, field: ValueField, offset: Long): Record.ValueBlock = fail("unexpected value window")
  }
  private def admit(importer: ClickHouseTransferUploadsImport, records: Vector[Record], frozen: Frozen): ClickHouseTransfer.FrozenPlan = {
    val view = sourceView(records, frozen)
    val manifest = ExportView.scan(view, wide).unsafeRunSync()
    val plan = importer.admitFrozen(view, manifest).unsafeRunSync()
    records.filter(r => r.kind == Logical.TerminalUpload || r.kind == Logical.UploadPart).foreach(plan.cost(_, frozenRecord(view)).unsafeRunSync())
    plan
  }

  private def bodies(fixture: ClickHouseFixture): Map[(String, String), String] = state(fixture).view.mapValues(_._1).toMap
  private def directory(path: Path): Map[Path, Long] = Using.resource(Files.walk(path)) { walk =>
    walk.iterator().asScala.map(entry => path.relativize(entry) -> (if (Files.isRegularFile(entry)) Files.size(entry) else -1L)).toMap
  }
  private def row(storage: ClickHouseStorage, kind: String, key: String): Row = storage.reading(_.get(kind, key)).getOrElse(fail(s"no $kind row"))
  private def put(storage: ClickHouseStorage, replacement: Row): Unit = storage.writing(_.put(replacement))
  private def delete(storage: ClickHouseStorage, gone: Row): Unit = storage.writing(_.delete(gone.kind, gone.key))
  private def revisionRow(storage: ClickHouseStorage, session: UUID, revision: Int): Row = row(storage, RevRow.kind.name, RevRow.key(session, revision))

  test("terminal uploads of a directory archive are exported through their Files parents") {
    files { (fixture, storage, _) =>
      uploaded(storage)
      val parents = parentsOf(storage)
      val at = target(fixture, storage)
      val (exported, readMs) = timed(uploadsPage(storage, at, Logical.TerminalUpload, parents))
      val uploads = exported.records.collect { case r: Record.TerminalUpload => r }.sortBy(_.end.rawBytes)
      assertEquals((uploads.size, exported.next), (2, None))
      val (a, b) = (uploads(0), uploads(1))
      // The frontier of a directory archive is the compact state: the independent hash of the very bytes uploaded.
      assertEquals(a.end.rawState, compactOf(firstData))
      assertEquals(b.end.rawState, compactOf(secondData))
      assertEquals((a.end.rawBytes % 64L, b.end.rawBytes % 64L, b.end.rawState.size, b.parts, b.append), (0L, 1L, 40, 2, true))
      val markers = uploadsPage(storage, at, Logical.UploadPart, parents).records.collect { case m: Record.UploadPart => m }
      assertEquals(markers.groupBy(_.upload).view.mapValues(_.size).toMap, Map(a.upload -> 1, b.upload -> 2))
      assert(parents.askedIds.nonEmpty)
      uploadsAudit(storage, at, parents)
      // Without the parents of the reservation's own placement a directory archive is refused, as it always was.
      assertEquals(refusal(storage.reading(ClickHouseTransferUploads.page(_, at, Logical.TerminalUpload, None, wide))).code, Refusal.Placement)
      assertEquals(refusal(storage.reading(ClickHouseTransferUploads.checkProducts(_, at, None, wide))).code, Refusal.Placement)
      val foreign = new StoredParents(Placement.Files(RootBinding(FileLayout.Version, UUID.randomUUID(), UUID.randomUUID(), 1, 1)), storage)
      assertEquals(refusal(uploadsPage(storage, at, Logical.TerminalUpload, foreign)).code, Refusal.Placement)
      assertEquals(foreign.asked.size, 0)

      // The frozen census, as a PostgreSQL export of this archive would give it: compact terminal frontiers, whole revisions.
      val frozen = at.reservation.frozen
      val records: Vector[Record] = uploads ++ markers ++ receiptsOf(uploads) ++ sourceRecords(storage, parents, a.session)
      val importer = ClickHouseTransferUploadsImport.files(engineConfig(fixture), wide, parents)
      val (plan, admitMs) = timed(admit(importer, records, frozen))
      // A Store-form (whole) continuation is not a directory archive's frontier.
      val whole = b.copy(end = b.end.copy(rawState = ResumableSha256().update(secondData.raw.getBytes(UTF_8)).state.toVector))
      assertEquals(whole.end.rawState.size, 41)
      val bad = refusal(admit(importer, records.map { case r: Record.TerminalUpload if r.upload == b.upload => whole; case r => r }, frozen))
      assertEquals((bad.code, bad.kind, bad.range), (Refusal.InvalidBytes, Some(Logical.TerminalUpload), Some(rangeOf(key(b)))))
      // An ended attempt whose stream stops one byte past a block keeps only the compact state: nothing survives of its tail.
      val ended = b.copy(upload = UUID.randomUUID(), terminal = Terminal.Aborted, receipt = None, failure = None)
      val lost = refusal(admit(importer, sourceRecords(storage, parents, a.session) :+ ended, frozen))
      assertEquals((lost.code, lost.kind, lost.range), (Refusal.UnrepresentableStaging, Some(Logical.TerminalUpload), Some(rangeOf(key(ended)))))
      // The same ended attempt on a block boundary is represented exactly, and the ordinary decoder reads what is written.
      val keptRecord = rerequested(a).copy(upload = UUID.randomUUID(), terminal = Terminal.Aborted, receipt = None, failure = None)
      admit(importer, Vector(keptRecord), frozen)
      val keptRows = ClickHouseUploadRows.filesTerminalRows(keptRecord, ClickHouseTransferUploadsImportRows.values(keptRecord), check.Dependencies(None, None, None))
      assertEquals(ClickHouseUploadRows.attempt(keptRows.head, 0L).history.flatMap(_.retained), Some(keptRecord.end.rawState))
      // Directory archives need the parents of the same reservation also at admission.
      assertEquals(refusal(admit(new ClickHouseTransferUploadsImport(engineConfig(fixture), wide), records, frozen)).code, Refusal.Placement)

      // Install what the census admitted over the same revisions: the product's own terminal rows are removed (typed, read back)
      // and restored from the records, then read back through the parents and compared with the export.
      uploads.foreach { r =>
        val parts = markers.filter(_.upload == r.upload)
        storage.writing { view =>
          view.delete(ChronicleKinds.Upload.name, ChronicleKinds.Upload.key(r.upload))
          view.delete(ChronicleKinds.Intent.name, ChronicleKinds.Intent.key(r.owner, r.sourceKey, r.request, r.attempt))
          parts.foreach(p => view.delete(ChronicleKinds.Part.name, ChronicleKinds.Part.key(p.upload, p.position)))
        }
        storage.reading { view =>
          assertEquals(view.get(ChronicleKinds.Upload.name, ChronicleKinds.Upload.key(r.upload)), None)
          assertEquals(parts.flatMap(p => view.get(ChronicleKinds.Part.name, ChronicleKinds.Part.key(p.upload, p.position))), Vector.empty)
        }
      }
      val stage = stageOf(records, frozen)
      records.foreach {
        case r: Record.TerminalUpload => assertEquals(importer.validate(stage, r, None), None)
        case m: Record.UploadPart => assertEquals(importer.validate(stage, m, None), None)
        case _ => ()
      }
      val (_, installMs) = timed {
        storage.writing { view => uploads.foreach(r => importer.promote(view, stage, r, None).install(view, Vector.empty)) }
        storage.writing { view => markers.foreach(m => importer.promote(view, stage, m, None).install(view, Vector.empty)) }
        storage.writing { view => importer.promote(view, stage, keptRecord, None).install(view, Vector.empty) }
      }
      val installed = target(fixture, storage)
      val again = uploadsPage(storage, installed, Logical.TerminalUpload, parents).records
      assertEquals(again.map(encode), (uploads :+ keptRecord).sortBy(key)(using keyOrder).map(encode))
      assertEquals(uploadsPage(storage, installed, Logical.UploadPart, parents).records.map(encode), markers.map(encode))
      var position = Option.empty[Bytes]
      var steps = 0
      while (steps == 0 || position.nonEmpty) {
        assert(steps < 20)
        position = storage.reading(importer.checkProducts(_, installed, position, wide))
        steps += 1
      }
      println(f"files parents uploads: export ${readMs}ms, frozen admission ${admitMs}ms, install ${installMs}ms, ${parents.asked.size} parent reads; load=$load")
    }
  }

  test("the job queue of a directory archive names its Files parents") {
    files { (fixture, storage, _) =>
      val session = published(storage)
      val parents = parentsOf(storage)
      val at = target(fixture, storage)
      val (page, ms) = timed(storage.reading(ClickHouseTransferWorkQueue.page(_, at, Logical.Job, None, wide, parents)))
      val jobs = page.records.collect { case j: Record.Job => j }
      assertEquals(jobs.map(_.revision).toSet, Set(RevisionId(session, 1), RevisionId(session, 2)))
      // Each job was identified against its own revision, not against the head.
      assertEquals(parents.askedIds.toSet, Set(RevisionId(session, 1), RevisionId(session, 2)))
      val reads = parents.asked.size
      var after = Option.empty[Bytes]
      var steps = 0
      while (steps == 0 || after.nonEmpty) {
        assert(steps < 64)
        after = storage.reading(ClickHouseTransferWorkQueue.checkProducts(_, at, after, wide, parents))
        steps += 1
      }
      assertEquals(refusal(storage.reading(ClickHouseTransferWorkQueue.page(_, at, Logical.Job, None, wide))).code, Refusal.Placement)
      assertEquals(refusal(storage.reading(ClickHouseTransferWorkQueue.checkProducts(_, at, None, wide))).code, Refusal.Placement)
      println(f"files parents work: page ${ms}ms with $reads parent reads, audit ${parents.asked.size - reads} reads in $steps steps; load=$load")
    }
  }

  test("a publication older than the head of a directory archive is read against its own revision") {
    files { (fixture, storage, _) =>
      val session = published(storage)
      val parents = parentsOf(storage)
      val at = target(fixture, storage)
      val part = ClickHouseTransferPublicationCoreImport.files(engineConfig(fixture), wide, parents)
      // The census pages one group of intervals at a time: read every page of a kind.
      def everything(kind: Logical): Vector[Record] = {
        var after = Option.empty[Cursor]
        val out = Vector.newBuilder[Record]
        var pages = 0
        while (pages == 0 || after.nonEmpty) {
          assert(pages < 40)
          val next = storage.reading(part.page(_, at, kind, after, wide))
          out ++= next.records
          after = next.next
          pages += 1
        }
        out.result()
      }
      val (generations, ms) = timed(everything(Logical.Generation))
      val pins = generations.collect { case g: Record.Generation => g }
      assertEquals(pins.map(g => g.id.session -> g.revision), Vector(session -> 1))
      // The head is the second revision; the publication asked for nothing but the first.
      assertEquals(parents.askedIds.distinct, Vector(RevisionId(session, 1)))
      val intervals = everything(Logical.Interval).collect { case i: Record.Interval => i }
      assert(intervals.nonEmpty)
      assertEquals(storage.reading(part.checkProducts(_, at, None, wide)), None)
      assertEquals(refusal(storage.reading(new ClickHouseTransferPublicationCoreImport(engineConfig(fixture), wide).page(_, at, Logical.Generation, None, wide))).code,
        Refusal.Placement)
      // The restored joins are checked under the selected placement, with the same parents' view of the revisions.
      val frozen = at.reservation.frozen
      val sources = sourceRecords(storage, parents, session)
      val jobs = storage.reading(ClickHouseTransferWorkQueue.page(_, at, Logical.Job, None, wide, parents)).records
      assertEquals(part.coverage(stageOf(sources ++ pins ++ intervals ++ jobs, frozen), None), None)
      // PayloadRead takes the same scope.
      val anchor = Key(Logical.Generation, Vector.empty)
      storage.reading(ClickHouseTransferPublicationPayloadRead.fixed(_, at, anchor, parents))
      assertEquals(refusal(storage.reading(ClickHouseTransferPublicationPayloadRead.fixed(_, at, anchor))).code, Refusal.Placement)
      assertEquals(refusal(storage.reading(ClickHouseTransferPublicationPayloadRead.fixed(_, at, anchor,
        new StoredParents(Placement.Files(RootBinding(FileLayout.Version, UUID.randomUUID(), UUID.randomUUID(), 1, 1)), storage)))).code, Refusal.Placement)
      println(f"files parents publication: page ${ms}ms, ${parents.asked.size} parent reads; load=$load")
    }
  }

  test("a removed, re-rooted or substituted Files parent is refused whole by uploads, jobs and publications") {
    files { (fixture, storage, path) =>
      uploaded(storage)
      val parents = parentsOf(storage)
      val before = uploadsPage(storage, target(fixture, storage), Logical.TerminalUpload, parents)
      val ordered = before.records.collect { case r: Record.TerminalUpload => r }.sortBy(_.end.rawBytes)
      val (a, b) = (ordered(0), ordered(1))
      val markers = uploadsPage(storage, target(fixture, storage), Logical.UploadPart, parents).records
      val session = a.session
      // The export of the kind and the audit of the products both refuse, with the typed reason and at the named kind.
      def refused(read: Logical, codes: Refusal*)(kinds: Logical*): Unit = {
        refusedWith(codes.toSet, kinds.toSet)(uploadsPage(storage, target(fixture, storage), read, parents))
        refusedWith(codes.toSet, kinds.toSet)(uploadsAudit(storage, target(fixture, storage), parents))
      }
      def restored(): Unit = {
        assertEquals(uploadsPage(storage, target(fixture, storage), Logical.TerminalUpload, parents).records.map(encode), before.records.map(encode))
        assertEquals(uploadsPage(storage, target(fixture, storage), Logical.UploadPart, parents).records.map(encode), markers.map(encode))
      }
      val rev1 = revisionRow(storage, session, 1)
      val rev2 = revisionRow(storage, session, 2)
      val image = bodies(fixture)
      val tree = directory(path)

      // The current revision stands where the base was.
      put(storage, Row(rev1.kind, rev1.key, rev2.body, rev2.columns))
      assertEquals(revisionRow(storage, session, 1).body, rev2.body)
      refused(Logical.TerminalUpload, Refusal.MissingLink, Refusal.InvalidRecord, Refusal.InvalidBytes)(Logical.TerminalUpload, Logical.Revision)
      put(storage, rev1)
      assertEquals(revisionRow(storage, session, 1).body, rev1.body)
      restored()

      // The committed revision is gone; the receipt, the intent, the markers and the terminal row stay.
      delete(storage, rev2)
      assertEquals(storage.reading(_.get(rev2.kind, rev2.key)), None)
      refused(Logical.TerminalUpload, Refusal.MissingLink, Refusal.InvalidBytes)(Logical.TerminalUpload)
      put(storage, rev2)
      restored()

      // Only the root of the revision is swapped for another of the same length.
      val rootText = ClickHouseFileRows.rootText(placementOf(storage).root)
      val other = rootText.init + (if (rootText.last == '0') '1' else '0')
      val swapped = Row(rev2.kind, rev2.key, rev2.body.replace(rootText, other), rev2.columns)
      assertEquals((swapped.body.length == rev2.body.length, swapped.body != rev2.body), (true, true))
      put(storage, swapped)
      assertEquals(revisionRow(storage, session, 2).body, swapped.body)
      refused(Logical.TerminalUpload, Refusal.Placement)(Logical.Revision)
      put(storage, rev2)
      restored()

      // Only the terminal part's end changes.
      val last = row(storage, ChronicleKinds.Part.name, ChronicleKinds.Part.key(b.upload, 1))
      val changed = ClickHouseUploadRows.part(last)
      put(storage, ClickHouseUploadRows.partRow(changed.copy(ends = changed.ends.map(e => e.copy(raw = e.raw - 1L)))))
      assertNotEquals(row(storage, ChronicleKinds.Part.name, last.key).body, last.body)
      refused(Logical.UploadPart, Refusal.InvalidRecord, Refusal.InvalidDensity)(Logical.UploadPart, Logical.TerminalUpload)
      put(storage, last)
      restored()

      // Only the latest intent of the append changes its upload.
      val intent = row(storage, ChronicleKinds.Intent.name, ChronicleKinds.Intent.key(b.owner, b.sourceKey, b.request, b.attempt))
      put(storage, Row(intent.kind, intent.key, a.upload.toString, intent.columns))
      assertEquals(row(storage, intent.kind, intent.key).body, a.upload.toString)
      refused(Logical.TerminalUpload, Refusal.MissingLink, Refusal.Duplicate)(Logical.TerminalUpload)
      put(storage, intent)
      restored()
      assertEquals(bodies(fixture), image)
      assertEquals(directory(path), tree)

      // Joint cost: the census of the admitted shape is priced with its parents' frames; one byte less is refused whole.
      val at = target(fixture, storage)
      val frozen = at.reservation.frozen
      val records = before.records ++ markers ++ receiptsOf(Vector(a, b)) ++ sourceRecords(storage, parents, session)
      val view = sourceView(records, frozen)
      val manifest = ExportView.scan(view, wide).unsafeRunSync()
      def outcome(bytes: Long): Option[TransferFailure] =
        try { ClickHouseTransferUploadsImport.files(engineConfig(fixture), Bounds(wide.records, bytes), parents).admitFrozen(view, manifest).unsafeRunSync(); None }
        catch { case e: TransferFailure => Some(e) }
      assertEquals(outcome(wide.bytes), None)
      var (low, high) = (1L, wide.bytes)
      while (high - low > 1L) {
        val mid = low + (high - low) / 2L
        if (outcome(mid).isEmpty) high = mid else low = mid
      }
      assertEquals(outcome(high), None)
      assertEquals(outcome(high - 1L).map(_.code), Some(Refusal.Limit))
      assertEquals(bodies(fixture), image)
      assertEquals(directory(path), tree)
      println(f"files parents uploads joint cost: admitted at $high bytes, refused whole at ${high - 1L}; load=$load")
    }
  }

  test("a removed, re-rooted or substituted Files parent is refused by the queue and the publication") {
    files { (fixture, storage, path) =>
      val session = published(storage)
      val parents = parentsOf(storage)
      def work(): Page = storage.reading(ClickHouseTransferWorkQueue.page(_, target(fixture, storage), Logical.Job, None, wide, parents))
      def publication(): Page = storage.reading(ClickHouseTransferPublicationCoreImport.files(engineConfig(fixture), wide, parents).page(_, target(fixture, storage), Logical.Generation, None, wide))
      val (jobs, generations) = (work(), publication())
      assertEquals((jobs.records.size, generations.records.size), (2, 1))
      def refused(codes: Refusal*): Unit = {
        refusedWith(codes.toSet, Set(Logical.Job, Logical.Revision, Logical.Source, Logical.Generation, Logical.FileExtent))(work())
        refusedWith(codes.toSet, Set(Logical.Job, Logical.Revision, Logical.Source, Logical.Generation, Logical.FileExtent))(publication())
      }
      val rev1 = revisionRow(storage, session, 1)
      val rev2 = revisionRow(storage, session, 2)
      val image = bodies(fixture)
      val tree = directory(path)

      // The published revision is gone while its job and publication stay.
      delete(storage, rev1)
      assertEquals(storage.reading(_.get(rev1.kind, rev1.key)), None)
      refused(Refusal.MissingLink)
      put(storage, rev1)

      // Only the root is swapped, lengths preserved.
      val rootText = ClickHouseFileRows.rootText(placementOf(storage).root)
      val other = rootText.init + (if (rootText.last == '0') '1' else '0')
      val swapped = Row(rev1.kind, rev1.key, rev1.body.replace(rootText, other), rev1.columns)
      assertEquals(swapped.body.length, rev1.body.length)
      put(storage, swapped)
      assertEquals(revisionRow(storage, session, 1).body, swapped.body)
      refused(Refusal.Placement)
      put(storage, rev1)

      // The head revision stands where the published one was: the publication's own revision is not the head.
      put(storage, Row(rev1.kind, rev1.key, rev2.body, rev2.columns))
      assertEquals(revisionRow(storage, session, 1).body, rev2.body)
      refusedWith(Set(Refusal.MissingLink, Refusal.InvalidRecord, Refusal.InvalidBytes), Set(Logical.Revision, Logical.Generation, Logical.Source))(publication())
      put(storage, rev1)
      assertEquals((work().records.map(encode), publication().records.map(encode)), (jobs.records.map(encode), generations.records.map(encode)))
      assertEquals(bodies(fixture), image)
      assertEquals(directory(path), tree)
    }
  }

  private def rerequested(r: Record.TerminalUpload): Record.TerminalUpload = {
    val fresh = UUID.randomUUID()
    val json = r.declaration match {
      case Value.SemanticJson(inline) => inline.mapObject(_.add("requestId", Json.fromString(fresh.toString)))
      case _ => fail("a declaration of this size is inline")
    }
    val open = UploadOpen.codecJson.decode(Wire.ctx, json).toOption.getOrElse(fail("the edited declaration decodes"))
    r.copy(request = fresh, declaration = Value.SemanticJson(json), declarationDigest = Uploads.declarationDigest(Uploads.stored(open)))
  }
  private val check = ClickHouseTransferUploadsChecks
}

/** What the Archive family's directory implementation of the interface will answer, over the rows that the product
  * stored and the bytes that the directory holds: the revision row as stored, the tail of its raw file read at the cut
  * through the placement and authenticated against the file's digest. It holds no expected answer. */
private final class StoredParents(val placement: Placement.Files, storage: ClickHouseStorage) extends ClickHouseTransferArchiveParents {
  val asked = new ConcurrentLinkedQueue[RevisionId]()
  def askedIds: Vector[RevisionId] = asked.asScala.toVector

  def revision(unit: ReadView, id: RevisionId): Option[(Record.Revision, Vector[Record.RevisionFile])] = {
    asked.add(id)
    if (unit.get(ChronicleKinds.Tombstone.name, ChronicleKinds.Tombstone.key(id.session)).nonEmpty) None
    else unit.get(RevRow.kind.name, RevRow.key(id.session, id.revision)).map(decode(unit, id, _))
  }

  private def decode(unit: ReadView, id: RevisionId, row: Row): (Record.Revision, Vector[Record.RevisionFile]) = {
    def damaged(code: Refusal): Nothing = throw TransferFailure(code, Some(Logical.Revision))
    try {
      val stored = RevRow.value(row)
      val (root, midstate) = RevRow.rawEncoding(stored.rawState)
      if (!root.contains(placement.root)) damaged(Refusal.Placement)
      val file = stored.files match {
        case List(only) => only
        case _ => damaged(Refusal.InvalidRecord)
      }
      val tail = (file.bytes & 63L).toInt
      val saved = chronicle.storage.clickhouse.Content.unhex(midstate.getOrElse(damaged(Refusal.InvalidBytes)))
      val bytes = if (tail == 0) Array.emptyByteArray
        else storage.filePlacement.get.window(unit, RawFiles.metadata(unit, id.session, id.revision), 0, file.bytes - tail, file.bytes)
      val whole = ResumableSha256.resume(saved ++ bytes)
      if (whole.length != file.bytes || Digest(whole.digest.toVector) != Digest.parse(file.sha256)) damaged(Refusal.InvalidBytes)
      val origin = ArchiveOrigin.Epoch(stored.epoch)
      val prefix = Manifest.Prefix(stored.messages, stored.records, file.bytes, stored.messageBytes, stored.fragments, whole.state.toVector,
        Digest(chronicle.storage.clickhouse.Content.unhex(stored.chain).toVector), stored.messageTime.map(Instant.parse))
      val envelope = ClickHouseTransferRegistryBlocks.value(stored.envelope, canonicalJson(stored.envelope))
      Record.Revision(id, stored.binding, origin, Some(file.sha256), envelope, Some(prefix), stored.messages, 1) ->
        Vector(Record.RevisionFile(id, 0, FileId(origin, 0), file.path, ValueRef(file.bytes, Digest.parse(file.sha256))))
    } catch {
      case e: TransferFailure => throw e
      case NonFatal(_) => damaged(Refusal.InvalidRecord)
    }
  }
}
