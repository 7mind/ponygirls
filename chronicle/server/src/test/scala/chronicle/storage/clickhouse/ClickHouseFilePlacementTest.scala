package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.{IngestRequest, RawFile}
import chronicle.storage.files.{BoundedBlocks, ByteFailure, Candidate, Cursor, DiskImmutableBytes, FileLayout, ObjectId, ObservedImmutableBytes, RootBinding, WriterGeneration}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import ponygirls.clickhouse.{Engines, Planted, RecordingWire, Wire as ClickHouseWire, WireAnswer, WireLost, WireRequest, WriteView}
import scala.concurrent.duration.*
import scala.util.Using

final class ClickHouseFilePlacementTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ChronicleKinds.*
  import ClickHouseFileRows.*
  import ClickHouseFilesystemAdapter.*
  import ObservedImmutableBytes.Operation
  override val munitTimeout = ClickHouseAdapter.LegBound
  private val judge: AccountReading => Unit = _ => ()

  private def input(raw: RawFile): IngestRequest = Fixtures.snapshot().copy(source = identity(), digest = raw.sha256, files = List(raw), messages = Nil)
  private def raw(text: String): RawFile = file("raw.jsonl", List(header, line("record", text)))
  private def exact(bytes: Int): RawFile = {
    val start = "{\"data\":\""
    val stop = "\"}\n"
    val text = start + ("x" * (bytes - start.length - stop.length)) + stop
    RawFile("raw.jsonl", Wire.hash(text), text)
  }
  private def contents(storage: ClickHouseStorage, id: UUID, revision: Int): List[RawFile] =
    storage.rawStore(64).raw("a", id, Some(revision)).files
  private def memory(bytes: ObservedImmutableBytes): ClickHouseFilePlacement.Selection =
    ClickHouseFilePlacement.withBytes(RootBinding(FileLayout.Version, UUID.randomUUID(), UUID.randomUUID(), 0L, 0L), bytes)
  private def make(fixture: ClickHouseFixture, selection: ClickHouseFilePlacement.Selection, seam: UnitSeam = UnitSeam.none,
      of: Config = config): ClickHouseStorage = open(fixture.engine(), fixture.limits, of, selection, seam)
  private def byteStore(storage: ClickHouseStorage): ClickHouseFilePlacement = storage.filePlacement.get
  private def entries(storage: ClickHouseStorage): Vector[Entry] = storage.reading { view =>
    view.range(FileObject.page()(None, 64)).map(entry(byteStore(storage).binding, _))
  }
  private def bytePath(path: Path, id: ObjectId): Path = path.resolve(FileLayout.Objects).resolve(id.shard.hex).resolve(FileLayout.finalName(id))
  private def purge(storage: ClickHouseStorage, id: UUID): Unit = assert(storage.mutations.mutate("a")(_.purge(id)))
  private def stop: IllegalStateException = new IllegalStateException("interrupted at a case's barrier")
  private def seam(inside: (String, WriteView) => Unit, after: String => Unit): UnitSeam = new UnitSeam {
    def unit[A](name: String, work: WriteView => A): WriteView => A = view => { val answer = work(view); inside(name, view); answer }
    def left(name: String): Unit = after(name)
  }

  test("only the reserved archive and directory can resume adoption; an empty manifest and a SHA tail survive reopening") { withDisk { (fixture, path) =>
    val initial = Using.resource(ClickHouseFilePlacement.disk(path)) { selection =>
      val storage = unopened(fixture.engine(), fixture.limits, config, selection, UnitSeam.none)
      storage.start(declared(), _ => ())
      assert(!Files.exists(path.resolve(FileLayout.Marker)))
      val root = storage.reading(archiveRoot).get.binding
      withDirectory { other => Using.resource(ClickHouseFilePlacement.disk(other)) { mismatched =>
        val next = unopened(fixture.engine(), fixture.limits, config, mismatched, UnitSeam.none)
        intercept[ByteFailure.Binding](next.start(declared(), _ => ()))
        assert(!Files.exists(other.resolve(FileLayout.Marker)))
      }}
      root
    }
    val (first, empty, original, emptyInput) = Using.resource(ClickHouseFilePlacement.disk(path)) { selection =>
      val storage = make(fixture, selection)
      assertEquals(byteStore(storage).binding, initial)
      val original = input(raw("tail 😀 before reopening"))
      val emptyInput = input(file("empty.jsonl", Nil))
      (storage.ingest("a", original), storage.ingest("a", emptyInput), original, emptyInput)
    }
    Using.resource(ClickHouseFilePlacement.disk(path)) { selection =>
      val storage = make(fixture, selection)
      val before = original.files.head.content
      assert(before.getBytes(UTF_8).length % 64 != 0)
      val next = before + line("next", "終") + "\n"
      val appended = again(original, 1).copy(files = List(RawFile("raw.jsonl", Wire.hash(next), next)), digest = Wire.hash(next))
      assertEquals(storage.ingest("a", appended).revision, 2)
      assertEquals(contents(storage, first.sessionId, 1), original.files)
      assertEquals(contents(storage, first.sessionId, 2), appended.files)
      assertEquals(contents(storage, empty.sessionId, 1), emptyInput.files)
      ClickHouseFixture { other => Using.resource(ClickHouseFilePlacement.disk(path)) { selection =>
        intercept[ByteFailure.Binding](make(other, selection))
      }}
      assertEquals(contents(storage, first.sessionId, 1), original.files)
      val named = entries(storage).flatMap(e => e.owner.map(o => e.id -> o.length)).toMap
      assertEquals(named.values.toList.sorted, List(before.getBytes(UTF_8).length.toLong, (next.getBytes(UTF_8).length - before.getBytes(UTF_8).length).toLong).sorted)
      named.foreach((id, length) => assertEquals(Files.size(bytePath(path, id)), length))
      assertEquals(count(fixture, ChronicleTables.Raw.name), 0L)
      assertEquals(count(fixture, s"control WHERE kind = '${RawSpan.name}'"), 0L)
      assertEquals(RevRow.rawEncoding(revisionOf(storage, first.sessionId, 2).rawState)._2.map(Content.unhex(_).length), Some(40))
      val native = fixture.storage()
      intercept[ByteFailure.Binding](native.start(declared(), _ => ()))
      intercept[ByteFailure.Binding](contents(native, empty.sessionId, 1))
      val old = revisionOf(storage, empty.sessionId, 1)
      storage.writing(_.put(RevRow.row(old.copy(rawState = None))))
      intercept[ByteFailure.Binding](contents(storage, empty.sessionId, 1))
    }
  }}

  test("a populated unmarked native archive is not adopted, even with no raw bytes in its manifest") { withDisk { (fixture, path) =>
    val native = started(fixture)
    val snapshot = input(file("empty.jsonl", Nil))
    val saved = native.ingest("a", snapshot)
    val before = slots(fixture)
    Using.resource(ClickHouseFilePlacement.disk(path)) { selection =>
      val storage = unopened(fixture.engine(), fixture.limits, config, selection, UnitSeam.none)
      intercept[ByteFailure.Binding](storage.start(declared(), _ => ()))
      assert(!Files.exists(path.resolve(FileLayout.Marker)))
      assertEquals(slots(fixture), before)
      assertEquals(contents(native, saved.sessionId, 1), snapshot.files)
    }
  }}

  test("metadata, denied windows and an oversized raw read do no byte I/O; poisoned, gapped and overlapping spans fail before a read") { ClickHouseFixture { fixture =>
    val bytes = ObservedImmutableBytes.memory()
    Using.resource(memory(bytes)) { selection =>
      val storage = make(fixture, selection, of = config.copy(maxRawReadBytes = 1L))
      val req = input(raw("hello"))
      val saved = storage.ingest("a", req)
      val other = storage.ingest("a", input(raw("there")))
      val port = storage.rawStore(64)
      val before = bytes.operations
      val manifest = port.manifest("a", judge, saved.sessionId, None)
      val pin = port.pin("a", judge, saved.sessionId, 1, 0)
      assertEquals(manifest.files.head.bytes, req.files.head.content.getBytes(UTF_8).length.toLong)
      assertEquals(code(port.raw("a", saved.sessionId, None))._1, "too-large")
      assertEquals(code(port.window("a", _ => throw DomainError("unauthorized", "refused judgement"), pin, 0L, 1L))._1, "unauthorized")
      assertEquals(code(port.window("a", judge, pin, -1L, 1L))._1, "internal")
      intercept[IllegalArgumentException](storage.rawStore(64).window("a", _ => fail("judged a foreign pin"), pin, 0L, 1L))
      val current = revisionOf(storage, saved.sessionId, 1)
      val key = FileSpan.key(saved.sessionId, current.epoch, 0, 0L, 0L)
      val row = storage.reading(_.get(FileSpan.name, key)).get
      def bad(): Unit = assertEquals(code(port.window("a", judge, pin, 0L, 3L))._1, "internal")
      storage.writing(_.put(row.copy(columns = row.columns.copy(s1 = "../../outside"))))
      bad()
      val foreign = entries(storage).find(_.owner.exists(_.source == other.sessionId)).get
      storage.writing(_.put(row.copy(columns = row.columns.copy(s1 = keyId(foreign.id).toString))))
      bad()
      storage.writing(_.delete(FileSpan.name, key))
      bad()
      val overlap = FileSpan.key(saved.sessionId, current.epoch, 0, 0L, 1L)
      storage.writing { view => view.put(row); view.put(row.copy(key = overlap, columns = row.columns.copy(n1 = 1L))) }
      bad()
      storage.writing(_.delete(FileSpan.name, overlap))
      assertEquals(bytes.operations, before)
      assertEquals(port.window("a", judge, pin, 0L, 3L).toList, req.files.head.content.take(3).getBytes(UTF_8).toList)
    }
  }}

  test("a missing, truncated or substituted physical file cannot answer a pin") { withDisk { (fixture, path) =>
    Using.resource(ClickHouseFilePlacement.disk(path)) { selection =>
      val storage = make(fixture, selection)
      val req = input(raw("original content"))
      val saved = storage.ingest("a", req)
      val port = storage.rawStore(64)
      val pin = port.pin("a", judge, saved.sessionId, 1, 0)
      val target = bytePath(path, entries(storage).head.id)
      val original = Files.readAllBytes(target)
      Files.write(target, original.take(4))
      intercept[ByteFailure.Short](port.window("a", judge, pin, 0L, 2L))
      Files.write(target, original.map(b => (b ^ 1).toByte))
      assertEquals(code(port.window("a", judge, pin, 0L, 2L))._1, "internal")
      Files.delete(target)
      intercept[ByteFailure.Missing](port.window("a", judge, pin, 0L, 2L))
    }
  }}

  test("force or install failure, rollback and lost committed reply keep the raw naming boundary") { ClickHouseFixture { fixture =>
    val bytes = ObservedImmutableBytes.memory()
    val failedInstall = ByteFailure.Io("prepare raw bytes", new java.io.IOException("injected install failure"))
    val failedForce = ByteFailure.Io("prepare raw bytes", new java.io.IOException("injected directory force failure"))
    val aborted = stop
    val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, Some("outcome-unknown"), stop)
    var rollback = false
    var lose = false
    val faults = seam((name, _) => if (name == ClickHouseFilePlacement.PublishUnit && rollback) throw aborted,
      name => if (name == ClickHouseFilePlacement.PublishUnit && lose) { lose = false; throw lost })
    Using.resource(memory(bytes)) { selection =>
      val storage = make(fixture, selection, faults)
      val req = input(raw("trial"))
      val baseline = state(fixture)
      bytes.before = { case _: Operation.Put => throw failedInstall; case _ => () }
      assertEquals(intercept[ByteFailure.Io](storage.ingest("a", req)), failedInstall)
      bytes.before = _ => ()
      val physical = new AtomicReference[ObjectId]()
      bytes.afterPrepare = made => { physical.set(made.id); throw failedForce }
      assertEquals(intercept[ByteFailure.Io](storage.ingest("a", req)), failedForce)
      assertEquals(state(fixture), baseline)
      assert(byteStore(storage).bytes.candidates(physical.get().shard, None, 2).entries.contains(Candidate.Final(physical.get())))
      bytes.afterPrepare = _ => ()
      rollback = true
      assertEquals(intercept[IllegalStateException](storage.ingest("a", req)), aborted)
      rollback = false
      assertEquals(state(fixture).filterNot(_._1._1 == FileObject.name), baseline)
      assertEquals(entries(storage).map(_.disposition), Vector(Disposition.Failed))
      lose = true
      assertEquals(failure(storage.ingest("a", req))._1, Some(StorageFailureClass.OutcomeUnknown))
      val before = bytes.operations
      val saved = storage.ingest("a", req)
      assertEquals(bytes.operations, before)
      assertEquals(contents(storage, saved.sessionId, 1), req.files)
      assertEquals(count(fixture, ChronicleTables.Raw.name), 0L)
    }
  }}

  test("a held prepared writer excludes collection in its shard; a later winning head and then a purge refuse stale naming") { ClickHouseFixture { fixture =>
    val bytes = ObservedImmutableBytes.memory()
    Using.resource(memory(bytes)) { selection =>
      val storage = make(fixture, selection)
      val initial = input(raw("before"))
      val first = storage.ingest("a", initial)
      def revised(text: String, at: Int): IngestRequest = {
        val file = raw(text)
        again(initial, at).copy(digest = file.sha256, files = List(file))
      }
      val stale = revised("stale", 1)
      val winning = revised("winner", 1)
      val recovery = new ClickHouseFileRecovery(storage, byteStore(storage))
      assertEquals(code(storage.ingest("a", stale, stale, staged => {
        val placed = staged.segment.get.rawExtents.head
        val (_, scan) = UploadHooks.started("clickhouse-fs-busy-shard") { recovery.scan(placed.id.shard, None) }
        assertEquals(UploadHooks.outcome(scan), None)
        assertEquals(contents(storage, first.sessionId, 1), initial.files)
        val (_, winner) = UploadHooks.started("clickhouse-fs-winning-writer") { storage.ingest("a", winning) }
        assertEquals(UploadHooks.outcome(winner).revision, 2)
      }))._1, "conflict")
      assertEquals(contents(storage, first.sessionId, 2), winning.files)
      val purged = revised("late", 2)
      assertEquals(code(storage.ingest("a", purged, purged, _ => purge(storage, first.sessionId)))._1, "gone")
      assertEquals(entries(storage).count(_.disposition == Disposition.Failed), 2)
      assertEquals(code(storage.rawStore(64).raw("a", first.sessionId, None))._1, "not-found")
    }
  }}

  test("an installed object whose reservation no longer belongs to its writer cannot be named") { ClickHouseFixture { fixture =>
    val bytes = ObservedImmutableBytes.memory()
    Using.resource(memory(bytes)) { selection =>
      val storage = make(fixture, selection)
      val initial = input(raw("first"))
      val saved = storage.ingest("a", initial)
      val next = raw("other")
      val append = again(initial, 1).copy(files = List(next), digest = next.sha256)
      val binding = byteStore(storage).binding
      intercept[ByteFailure.Busy](storage.ingest("a", append, append, staged => {
        val id = staged.segment.get.rawExtents.head.id
        storage.writing { view =>
          val pending = get(view, binding, id).get
          val other = pending.owner.get.copy(generation = WriterGeneration(UUID.randomUUID()))
          view.put(objectRow(binding, pending.copy(owner = Some(other))))
        }
      }))
      assertEquals(storage.rawStore(64).manifest("a", judge, saved.sessionId, None).revision, 1)
      assertEquals(contents(storage, saved.sessionId, 1), initial.files)
      assert(!state(fixture).contains(Receipt.name -> ReceiptRow.key(saved.sessionId, append.requestId)))
    }
  }}

  test("committed claim, unlink and acknowledgement resume separately on disk and keep a neighboring source") { withDisk { (fixture, path) =>
    val afterClaim = stop
    val beforeAck = stop
    val (source, id, neighbor, other) = Using.resource(ClickHouseFilePlacement.disk(path)) { selection =>
      val fault = seam((_, _) => (), name => if (name == ClickHouseFileRecovery.ClaimUnit) throw afterClaim)
      val storage = make(fixture, selection, fault)
      val source = storage.ingest("a", input(raw("purged"))).sessionId
      val neighbor = storage.ingest("a", input(raw("kept"))).sessionId
      val bySource = entries(storage).map(e => e.owner.get.source -> e.id).toMap
      purge(storage, source)
      assertEquals(intercept[IllegalStateException](storage.maintenance.deletePurged.unsafeRunSync()), afterClaim)
      assert(entries(storage).exists(e => e.id == bySource(source) && e.disposition == Disposition.PurgeClaim))
      assert(Files.exists(bytePath(path, bySource(source))))
      (source, bySource(source), neighbor, bySource(neighbor))
    }
    Using.resource(ClickHouseFilePlacement.disk(path)) { selection =>
      val fault = seam((name, _) => if (name == ClickHouseFileRecovery.AckUnit) throw beforeAck, _ => ())
      val storage = make(fixture, selection, fault)
      assertEquals(intercept[IllegalStateException](storage.maintenance.deletePurged.unsafeRunSync()), beforeAck)
      assert(!Files.exists(bytePath(path, id)))
      assert(state(fixture).contains(PurgeQ.name -> PurgeQ.key(source)))
    }
    Using.resource(ClickHouseFilePlacement.disk(path)) { selection =>
      val storage = make(fixture, selection)
      storage.maintenance.deletePurged.unsafeRunSync()
      assertEquals(entries(storage).find(_.id == id).map(_.disposition), Some(Disposition.Erased))
      assert(!state(fixture).contains(PurgeQ.name -> PurgeQ.key(source)))
      assert(!Files.exists(bytePath(path, id)))
      assert(Files.exists(bytePath(path, other)))
      assertEquals(contents(storage, neighbor, 1), List(raw("kept")))
    }
  }}

  test("a reader paused after admission and proof lookup does not receive a substituted ID after purge and erase") { ClickHouseFixture { fixture =>
    val bytes = ObservedImmutableBytes.memory()
    Using.resource(memory(bytes)) { selection =>
      val storage = make(fixture, selection)
      val initial = input(raw("original"))
      val saved = storage.ingest("a", initial)
      val id = entries(storage).head.id
      val token = bytes.operations.collectFirst { case Operation.Put(token, _) => token }.get
      val port = storage.rawStore(64)
      val pin = port.pin("a", judge, saved.sessionId, 1, 0)
      val (held, release) = (new CountDownLatch(1), new CountDownLatch(1))
      bytes.before = {
        case Operation.Read(`id`, _, count) if count > 0 => held.countDown(); Engines.await(release)
        case _ => ()
      }
      val (_, result) = UploadHooks.started("clickhouse-fs-paused-reader") {
        scala.util.Try(port.window("a", judge, pin, 0L, 3L))
      }
      try {
        Engines.await(held)
        purge(storage, saved.sessionId)
        storage.maintenance.deletePurged.unsafeRunSync()
        assertEquals(code(port.window("a", judge, pin, 0L, 3L))._1, "not-found")
        bytes.chooseId = _ => Some(id)
        val changed = initial.files.head.content.getBytes(UTF_8).map(b => (b ^ 1).toByte)
        bytes.withStaging(token)(bytes.put(token, BoundedBlocks(changed.length.toLong, None, Iterator(changed))))
      } finally release.countDown()
      UploadHooks.outcome(result) match {
        case scala.util.Failure(error: DomainError) => assertEquals(error.code, "internal")
        case scala.util.Success(found) => assertEquals(found.toList, initial.files.head.content.take(3).getBytes(UTF_8).toList)
        case scala.util.Failure(error) => throw error
      }
    }
  }}

  test("the production age before orphan reclamation is seven days") {
    assertEquals(ClickHouseFileRecovery.OrphanAge, 7.days)
  }

  test("orphan acknowledgement resumes after reopening a shard whose bytes have already been unlinked") { withDisk { (fixture, path) =>
    val stopped = stop
    val id = Using.resource(ClickHouseFilePlacement.disk(path)) { selection =>
      val faults = seam((name, _) => if (name == ClickHouseFileRecovery.AckUnit) throw stopped, _ => ())
      val storage = make(fixture, selection, faults)
      val placement = byteStore(storage)
      val token = RawFiles.token(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
      val pending = placement.bytes.withStaging(token)(placement.bytes.put(token, BoundedBlocks(1L, None, Iterator(Array(42.toByte))))).id
      storage.writing(view => view.put(observation(placement.binding, pending, view.stamp - (ClickHouseFileRecovery.OrphanAge + 1.hour).toMillis)))
      val collector = new ClickHouseFileRecovery(storage, placement)
      assertEquals(intercept[IllegalStateException](collector.scan(pending.shard, None)), stopped)
      assert(!Files.exists(bytePath(path, pending)))
      assertEquals(entries(storage).head.disposition, Disposition.OrphanClaim)
      pending
    }
    Using.resource(ClickHouseFilePlacement.disk(path)) { selection =>
      val storage = make(fixture, selection)
      assertEquals(new ClickHouseFileRecovery(storage, byteStore(storage)).scan(id.shard, None), Some(Option.empty[Cursor]))
      assertEquals(entries(storage).head.disposition, Disposition.Erased)
      assert(!Files.exists(bytePath(path, id)))
    }
  }}

  test("orphan continuation advances past a full shard page without removing an old named prefix") { ClickHouseFixture { fixture =>
    val bytes = ObservedImmutableBytes.memory()
    Using.resource(memory(bytes)) { selection =>
      val storage = make(fixture, selection)
      val initial = input(raw("old prefix"))
      val made = storage.ingest("a", initial)
      val protectedId = entries(storage).head.id
      val appended = initial.files.head.content + line("next", "kept too") + "\n"
      storage.ingest("a", again(initial, 1).copy(files = List(RawFile("raw.jsonl", Wire.hash(appended), appended)), digest = Wire.hash(appended)))
      val placement = byteStore(storage)
      val token = RawFiles.token(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()).copy(shard = protectedId.shard)
      val ids = bytes.withStaging(token) {
        Vector.fill(ClickHouseFileRecovery.PageSize + 1)(bytes.put(token, BoundedBlocks(1L, None, Iterator(Array(42.toByte)))).id)
      }
      storage.writing(view => ids.foreach(id => view.put(observation(placement.binding, id, view.stamp - (ClickHouseFileRecovery.OrphanAge + 1.hour).toMillis))))
      val recovery = new ClickHouseFileRecovery(storage, placement)
      val first = recovery.scan(token.shard, None).flatten
      assert(first.nonEmpty)
      val erased = bytes.operations.collect { case Operation.Erase(id) => id }
      assert(erased.nonEmpty && erased.size < ids.size)
      assertEquals(recovery.scan(token.shard, first), Some(Option.empty[Cursor]))
      assertEquals(bytes.operations.collect { case Operation.Erase(id) => id }.toSet, ids.toSet)
      assertEquals(contents(storage, made.sessionId, 1), initial.files)
      assertEquals(contents(storage, made.sessionId, 2).head.content, appended)
    }
  }}

  test("orphan aging erases never-submitted temp/final and definitely failed files, but preserves an unknown block's late bytes") { withDisk { (fixture, path) =>
    // The existing ClickHouse fixture models publication after judgement by releasing the original block with the
    // three judgement constraints suspended. A small dedup window makes its old token actually expire.
    val late = new AtomicReference[WireRequest]()
    val duration = 5.seconds
    val units = Engines.Units.copy(duration = duration)
    val window = 6
    val req = input(raw("unknown publication 🔒"))
    val aborted = stop
    val writerWire = fixture.db.wire()
    val dropped = new ClickHouseWire {
      def send(request: WireRequest): WireAnswer = {
        val block = ClickHouseFixture.named(request) == "block"
        val body = if (block) new String(request.body, UTF_8) else ""
        if (block && body.contains(req.requestId.toString) && body.contains(s"\"kind\":\"${Rev.name}\"")) {
          late.compareAndSet(null, request)
          throw WireLost(WireLost.Reason.Connection)
        }
        if (late.get() != null && block && body.contains("\"void\":1")) throw WireLost(WireLost.Reason.Connection)
        writerWire.send(request)
      }
    }
    val (failed, uncertain, temp, orphan) = Engines.narrow(fixture.db, units, dropped, window).use { engine => IO.blocking {
      Using.resource(ClickHouseFilePlacement.disk(path)) { selection =>
        val storage = open(engine, fixture.limits, config, selection, UnitSeam.none)
        val bad = input(raw("never got to submit"))
        assertEquals(intercept[IllegalStateException](storage.ingest("a", bad, bad, _ => throw aborted)), aborted)
        val failed = entries(storage).find(_.disposition == Disposition.Failed).get.id
        val placement = byteStore(storage)
        val token = RawFiles.token(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
        val payload = "an orphan prepared before any reservation".getBytes(UTF_8)
        val orphan = placement.bytes.withStaging(token)(placement.bytes.put(token, BoundedBlocks(payload.length.toLong, None, Iterator(payload)))).id
        // The seam's temporary name is in the same confined shard and uses only the generated ID.
        val temp = ObjectId(orphan.high, ~orphan.low)
        val temporary = bytePath(path, temp).resolveSibling(FileLayout.temporaryName(temp))
        Files.write(temporary, payload, java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)
        Files.setPosixFilePermissions(temporary, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
        assertEquals(failure(storage.ingest("a", req))._1, Some(StorageFailureClass.OutcomeUnknown))
        val uncertain = entries(storage).find(_.disposition == Disposition.Pending).get.id
        assert(late.get() != null)
        (failed, uncertain, temp, orphan)
      }
    }}.unsafeRunSync()
    Engines.narrow(fixture.db, units, fixture.db.wire(), window).use { engine => IO.blocking {
      Using.resource(ClickHouseFilePlacement.disk(path)) { selection =>
        val storage = open(engine, fixture.limits, config, selection, UnitSeam.none)
        val placement = byteStore(storage)
        val recovery = new ClickHouseFileRecovery(storage, placement)
        val ids = List(failed, uncertain, temp, orphan)
        val temporary = bytePath(path, temp).resolveSibling(FileLayout.temporaryName(temp))
        val files = List(bytePath(path, failed), bytePath(path, uncertain), temporary, bytePath(path, orphan))
        ids.map(_.shard).distinct.foreach(shard => recovery.scan(shard, None))
        assert(files.forall(Files.exists(_)))
        assert(storage.reading(view => ids.forall(id => observed(view, placement.binding, id).nonEmpty)))
        // Supply durable observations just before and just after the boundary, on the store's own clock.
        def age(by: FiniteDuration): Unit = storage.writing(view => ids.foreach(id => view.put(observation(placement.binding, id, view.stamp - by.toMillis))))
        age(ClickHouseFileRecovery.OrphanAge - 1.hour)
        ids.map(_.shard).distinct.foreach(shard => recovery.scan(shard, None))
        assert(files.forall(Files.exists(_)))
        age(ClickHouseFileRecovery.OrphanAge + 1.hour)
        ids.map(_.shard).distinct.foreach(shard => recovery.scan(shard, None))
        assertEquals(files.filter(Files.exists(_)), List(bytePath(path, uncertain)))
        val pending = entries(storage).filter(_.disposition == Disposition.Pending)
        assertEquals(pending.map(_.id), Vector(uncertain))
        println(s"chronicle-clickhouse filesystem quarantine: ${pending.size} id, ${Files.size(bytePath(path, uncertain))} bytes")
        val block = late.get()
        val source = pending.head.owner.get.source
        assertEquals(code(storage.rawStore(64).raw("a", source, None))._1, "not-found")
        val answer = Planted.unfenced(fixture.db, duration.toSeconds.toInt)(fixture.db.wire().send(block))
        assertEquals(answer.status, 200, new String(answer.body, UTF_8))
        assertEquals(contents(storage, source, 1), req.files)
      }
    }}.unsafeRunSync()
  }}

  test("a counted filesystem head switch refuses one more proof row before any object or stage is installed") { ClickHouseFixture { fixture =>
    val bytes = ObservedImmutableBytes.memory()
    Using.resource(memory(bytes)) { selection =>
      make(fixture, selection)
      val (engine, limits) = fixture.configured(base => base.copy(units = base.units.copy(rows = 17)))
      val narrow = unopened(engine, limits, config, selection, UnitSeam.none)
      val at = input(exact((2 * ProofBytes).toInt))
      val saved = narrow.ingest("a", at)
      assertEquals(contents(narrow, saved.sessionId, 1), at.files)
      val before = (state(fixture), stages(fixture), bytes.operations)
      assertEquals(failure(narrow.ingest("a", input(exact((2 * ProofBytes).toInt + 1))))._2, Some("raw-index"))
      assertEquals((state(fixture), stages(fixture), bytes.operations), before)
    }
  }}

  test("the production whole-ingest ceiling keeps one disk object and a bounded seek, not staged raw payload") { withDisk { (fixture, path) =>
    val size = RawFiles.MaxIngestBytes.toInt
    val of = config.copy(maxFileBytes = size.toLong + 1, maxBodyBytes = size + EpochWriter.segmentBytes)
    val captured = new AtomicReference[(RecordingWire, AnsweredWire)]()
    val engine = fixture.over { inner =>
      val requests = new RecordingWire(inner)
      val answers = new AnsweredWire(requests)
      captured.set(requests -> answers)
      answers
    }
    val binding = Using.resource(ClickHouseFilePlacement.disk(path)) { selection =>
      byteStore(open(engine, fixture.limits, of, selection, UnitSeam.none)).binding
    }
    Using.resource(DiskImmutableBytes.openExclusive(path, binding)) { disk =>
      val bytes = new ObservedImmutableBytes(disk, (_, _, _) => fail("the measured disk chooses its own object ID"))
      Using.resource(ClickHouseFilePlacement.withBytes(binding, bytes)) { selection =>
        val storage = open(engine, fixture.limits, of, selection, UnitSeam.none)
        val (requests, answers) = captured.get()
        val record = exact(16 * EpochWriter.segmentBytes).content
        val text = record * (size / record.length)
        val request = input(RawFile("large.jsonl", Wire.hash(text), text))
        val start = requests.requests.size
        val (saved, elapsed) = timed(storage.ingest("a", request))
        val recorded = requests.requests.drop(start)
        val blocks = recorded.filter(ClickHouseFixture.named(_) == "block").map(_.body.length)
        val spans = count(fixture, s"control WHERE kind = '${FileSpan.name}'")
        val objects = entries(storage)
        assertEquals(objects.size, 1)
        assertEquals(Files.size(bytePath(path, objects.head.id)), size.toLong)
        assertEquals(count(fixture, ChronicleTables.Raw.name), 0L)
        assertEquals(recorded.count(ClickHouseFixture.named(_) == "staged ch_raw"), 0)
        assertEquals(blocks.size, 2)
        val port = storage.rawStore(64)
        val pin = port.pin("a", judge, saved.sessionId, 1, 0)
        val before = answers.answers.size
        val operations = bytes.operations.size
        assertEquals(port.window("a", judge, pin, size - 61L, size.toLong).toList, record.takeRight(61).getBytes(UTF_8).toList)
        val seek = answers.answers.drop(before)
        val reads = bytes.operations.drop(operations).collect { case Operation.Read(id, offset, count) => (id, offset, count) }
        assertEquals(reads.map((_, offset, count) => offset -> count), Vector(size.toLong -> 0, (size - ProofBytes) -> ProofBytes.toInt))
        val total = count(fixture, "control")
        val jsonTail = "\"}\n"
        val bigger = text.dropRight(jsonTail.length) + "x" + jsonTail
        assertEquals(failure(storage.ingest("a", input(RawFile("large.jsonl", Wire.hash(bigger), bigger))))._2, Some("raw-ingest"))
        assertEquals(count(fixture, "control"), total)
        assertEquals(entries(storage).map(_.id), objects.map(_.id))
        println(s"chronicle-clickhouse filesystem ceiling: $size disk bytes, $elapsed ms, $spans proof rows, two control blocks $blocks encoded bytes; " +
          s"ingest ${recorded.size} statements (${recorded.map(ClickHouseFixture.named).mkString(", ")}), " +
          s"61-byte seek ${seek.size} statements / ${seek.map(_._2).sum} wire bytes, ${reads.map(_._3).sum} disk bytes")
      }
    }
  }}
}
