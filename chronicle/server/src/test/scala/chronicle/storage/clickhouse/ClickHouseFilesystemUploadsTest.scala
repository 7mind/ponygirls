package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.{SourceIdentity, UploadPart, UploadPhase}
import chronicle.storage.files.{ByteFailure, DiskByteFixture, FileLayout, ObjectId, ObservedImmutableBytes, Sha256}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.nio.file.attribute.{BasicFileAttributes, PosixFilePermissions}
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import ponygirls.clickhouse.{ControlTable, Engines, Planted, Wire as ChWire, WireAnswer, WireLost, WireRequest, WriteView}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class ClickHouseFilesystemUploadsTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ClickHouseFilesystemAdapter.*
  import ClickHouseFileRows.{Entry, RootKey, Disposition, archiveRoot, entry, observation}
  import ChronicleKinds.{FileObject, FileRoot, Upload, UploadFileProof}
  import UploadFixtures.{Content as Data, declaration, part, pi, request, send}
  import Disposition.*

  // First timings on the takeover tree at a one-minute load of about 80: the two-object promotion 28.3 s, the SHA tail across the
  // base and several objects 25.4 s, interrupted sweep and purge 16.8 s.
  override val munitTimeout = 45.seconds

  test("a native attempt accepted before binding cannot promote an unborn source into a filesystem archive") { withDisk { (fixture, root) =>
    Using.resource(diskSelection(root)) { selection =>
      val filesystem = open(fixture.engine(), fixture.limits, config, selection, UnitSeam.none)
      val native = fixture.storage()
      val uploads = native.uploadStore(UploadPolicy.production)
      val owner = "a"
      val data = UploadFixtures.header(2) ++ pi("q", "s", "user", "native bytes before binding", 1)
      val binding = filesystem.reading(_.get(FileRoot.name, RootKey)).get
      // Real adoption refuses populated archives. Expose a native authority only during open and acceptance.
      native.writing(_.delete(FileRoot.name, RootKey))
      val attempt = uploads.open(owner, declaration(identity(), 0, data, None))
      val accepted = send(uploads, owner, attempt.uploadId, part(0, data))
      native.writing(_.put(binding))
      val result = try Right(uploads.commit(owner, attempt.uploadId)) catch { case _: ByteFailure.Binding => Left("binding") }
      assertEquals(result, Left("binding"))
      val after = uploads.status(owner, attempt.uploadId)
      assertEquals(after, accepted.copy(expiresInSeconds = after.expiresInSeconds))
      assertEquals(native.statuses(owner, 0, 100).total, 0)
    }
  }}

  private val owner = "a"
  private val policy = UploadPolicy.production
  private val empty = Data(Nil, Nil)
  private def lineOnly(raw: String): Data = Data(List(raw), Nil)
  private def setup(fixture: ClickHouseFixture, selection: ClickHouseFilePlacement.Selection, seam: UnitSeam = UnitSeam.none): ClickHouseStorage =
    open(fixture.engine(), fixture.limits, config, selection, seam)
  private def entries(storage: ClickHouseStorage): Vector[Entry] = storage.reading { view =>
    val binding = storage.filePlacement.get.binding
    view.range(FileObject.page()(None, 64)).map(entry(binding, _))
  }
  private def objectOf(storage: ClickHouseStorage, upload: UUID): Entry = entries(storage).find(_.upload.exists(_.id == upload)).get
  private def seam(inside: String => Unit, after: String => Unit): UnitSeam = new UnitSeam {
    def unit[A](name: String, work: WriteView => A): WriteView => A = view => { val answer = work(view); inside(name); answer }
    def left(name: String): Unit = after(name)
  }
  private def accept(storage: ClickHouseStorage, id: SourceIdentity, data: Data): UUID = {
    val uploads = storage.uploadStore(policy)
    val upload = uploads.open(owner, declaration(id, 0, data, None)).uploadId
    send(uploads, owner, upload, part(0, data))
    upload
  }

  private def bindingRefused[A](work: => A): Either[ByteFailure.Binding, A] =
    try Right(work) catch { case error: ByteFailure.Binding => Left(error) }

  private def diskSnapshot(path: Path): Map[Path, (AnyRef, Option[Vector[Byte]])] = Using.resource(Files.walk(path)) { walk =>
    walk.iterator().asScala.map { entry =>
      val attrs = Files.readAttributes(entry, classOf[BasicFileAttributes])
      path.relativize(entry) -> (attrs.fileKey(), Option.when(attrs.isRegularFile)(Files.readAllBytes(entry).toVector))
    }.toMap
  }

  for (stamped <- List(false, true)) {
    val ineligible = if (stamped) "a stamped root with the same binding" else "a foreign-marked root"
    test(s"start refuses $ineligible without reserving it; the same archive can upload on a different root") {
      withDisk { (fixture, root) =>
        val bound = root.reserve()
        root.adopt(bound)
        if (stamped) root.publishHandoff(bound, Sha256.fromBytes(MessageDigest.getInstance("SHA-256").digest(bound.encode)))
        val diskBefore = diskSnapshot(root.path)
        val engine = fixture.engine()
        engine.createTables(Nil).unsafeRunSync()
        val selection = if (stamped) ClickHouseFilePlacement.diskWith(_ => bound, root.checkAdoptable, root.adopt, root.openExclusive)
          else diskSelection(root)
        val (refused, before, after) = Using.resource(selection) { chosen =>
          val storage = unopened(engine, fixture.limits, config, chosen, UnitSeam.none)
          def archive = storage.reading(view => view.head -> archiveRoot(view))
          val before = archive
          assert(before._2.isEmpty)
          val start = bindingRefused(storage.start(declared(), _ => ()))
          val after = archive
          // A legacy start can appear to succeed, even though its recorded reservation cannot be adopted.
          if (start.isRight) intercept[ByteFailure.Binding](chosen.activate(storage))
          (start.isLeft, before, after)
        }
        assertEquals(diskSnapshot(root.path), diskBefore)
        val data = lineOnly("\"eligible root upload 😀\"")
        val readBack = withDirectory { other => Using.resource(diskSelection(other)) { chosen =>
          bindingRefused {
            val storage = open(engine, fixture.limits, config, chosen, UnitSeam.none)
            val receipt = storage.uploadStore(policy).commit(owner, accept(storage, identity(), data))
            storage.rawStore(64).raw(owner, receipt.sessionId, Some(receipt.revision)).files.head.content
          }
        }}
        assertEquals((refused, after, readBack.isRight), (true, before, true))
        assertEquals(readBack, Right(data.raw))
      }
    }
  }

  test("activation refuses a root replaced after exclusive open and releases the handle before returning") { withDisk { (fixture, root) =>
    val parked = root.base.resolve("parked")
    val selection = ClickHouseFilePlacement.diskWith(root.reserve, root.checkAdoptable, root.adopt, binding => {
      val disk = root.openExclusive(binding)
      try {
        Files.move(root.path, parked)
        Files.createDirectory(root.path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        disk
      } catch { case scala.util.control.NonFatal(error) =>
        disk.close()
        throw error
      }
    })
    val engine = fixture.engine()
    Using.resource(selection) { chosen =>
      val storage = unopened(engine, fixture.limits, config, chosen, UnitSeam.none)
      storage.start(declared(), _ => ())
      val reserved = storage.reading(archiveRoot).get
      assert(!reserved.ready)
      val refused = try bindingRefused(chosen.activate(storage)).isLeft
      finally if (Files.exists(parked)) {
        Files.deleteIfExists(root.path)
        Files.move(parked, root.path)
      }
      val unpublished = bindingRefused(chosen.placement).isLeft
      assertEquals(storage.reading(archiveRoot), Some(reserved.copy(ready = true)))
      val released = try { Using.resource(root.openExclusive(reserved.binding))(_ => ()); true }
      catch { case _: ByteFailure.Busy => false }
      assertEquals((refused, unpublished, released), (true, true, true))
      Using.resource(diskSelection(root)) { restored =>
        val next = open(engine, fixture.limits, config, restored, UnitSeam.none)
        assertEquals(next.filePlacement.get.binding, reserved.binding)
      }
    }
  }}

  test("a matching root can pass eligibility yet refuse interrupted-adoption recovery") { withDisk { (fixture, root) =>
    val bound = root.reserve()
    root.adopt(bound)
    // Leave the linked marker but damage the recovery contents of this reservation, not the ownership evidence.
    val objects = root.path.resolve(FileLayout.Objects)
    Files.delete(objects)
    val before = diskSnapshot(root.path)
    root.checkAdoptable(bound)
    Using.resource(ClickHouseFilePlacement.diskWith(_ => bound, root.checkAdoptable, root.adopt, root.openExclusive)) { chosen =>
      val storage = unopened(fixture.engine(), fixture.limits, config, chosen, UnitSeam.none)
      storage.start(declared(), _ => ())
      val reserved = storage.reading(archiveRoot).get
      assertEquals(reserved.binding, bound)
      assert(!reserved.ready)
      val error = intercept[ByteFailure.Io](chosen.activate(storage))
      assert(error.getCause.isInstanceOf[java.nio.file.NoSuchFileException])
      intercept[ByteFailure.Binding](chosen.placement)
      assertEquals(storage.reading(archiveRoot), Some(reserved))
      assertEquals(diskSnapshot(root.path), before)
    }
  }}

  private def alongsideArchive[A](root: DiskByteFixture.Root, data: Data)(work: java.nio.file.Path => A): A = {
    val path = Files.createDirectory(root.base.resolve("another-root"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    ClickHouseFixture { other => Using.resource(diskSelection(DiskByteFixture.Root(root.base, path))) { selection =>
      val storage = setup(other, selection)
      val accepted = objectOf(storage, accept(storage, identity(), data))
      work(DiskByteFixture.finalPath(path, accepted.id))
    }}
  }

  test("empty and raw-only promotion, and the SHA tail crossing the old revision and several new objects") { withDisk { (fixture, root) =>
    val id = identity()
    val base = lineOnly("\"first\"")
    val delta = List(lineOnly("\"second\""), lineOnly("\"third\""), lineOnly("\"fourth\""), empty)
    val whole = delta.foldLeft(base)(_ ++ _)
    val (first, upload, files) = Using.resource(diskSelection(root)) { selection =>
      val storage = setup(fixture, selection)
      val uploads = storage.uploadStore(policy)
      val emptyAttempt = uploads.open(owner, declaration(identity(), 0, empty, None)).uploadId
      val rootRow = storage.reading(_.get(FileRoot.name, RootKey)).get
      storage.writing(_.delete(FileRoot.name, RootKey))
      intercept[ByteFailure.Binding](uploads.commit(owner, emptyAttempt))
      storage.writing(_.put(rootRow))
      val emptyRevision = uploads.commit(owner, emptyAttempt)
      assertEquals(storage.rawStore(64).raw(owner, emptyRevision.sessionId, Some(1)).files.head.content, "")
      val native = fixture.storage()
      intercept[ByteFailure.Binding](native.rawStore(64).raw(owner, emptyRevision.sessionId, Some(1)))
      intercept[ByteFailure.Binding](native.uploadStore(policy).open(owner, declaration(identity(), 0, empty, None)))
      val first = uploads.commit(owner, accept(storage, id, base))
      val opening = uploads.open(owner, declaration(id, 1, whole, Some(base))).uploadId
      delta.zipWithIndex.foreach((data, i) => send(uploads, owner, opening, part(i, data)))
      val objects = entries(storage)
      assertEquals(objects.count(_.disposition == UploadNamed), 3)
      assertEquals(objects.count(_.disposition == Named), 1)
      assertEquals(storage.rawStore(64).raw(owner, first.sessionId, None).files.head.content, base.raw)
      val saved = storage.reading(view => ClickHouseUploadRows.required(view, opening).rawState)
      // A native attempt can resume this short stream from its row alone; this row has no partial block.
      assertEquals(code(ResumableSha256.resume(saved))._1, "internal")
      val control = state(fixture)(Upload.name -> Upload.key(opening))._1
      assert(!control.contains(Content.hex(whole.raw.getBytes(UTF_8))))
      val paths = objects.map(e => DiskByteFixture.finalPath(root.path, e.id))
      (first, opening, paths.map(path => path -> Files.getAttribute(path, "unix:ino")).toMap)
    }
    Using.resource(diskSelection(root)) { selection =>
      val storage = setup(fixture, selection)
      val port = storage.rawStore(64)
      val pin = port.pin(owner, _ => (), first.sessionId, 1, 0)
      val uploads = storage.uploadStore(policy)
      intercept[ByteFailure.Binding](fixture.storage().uploadStore(policy).commit(owner, upload))
      val receipt = uploads.commit(owner, upload)
      assertEquals(receipt.revision, 2)
      assertEquals(uploads.commit(owner, upload), receipt)
      val current = port.pin(owner, _ => (), first.sessionId, 2, 0)
      assertEquals(new String(port.window(owner, _ => (), pin, 0L, base.raw.length.toLong), UTF_8), base.raw)
      assertEquals(new String(port.window(owner, _ => (), current, 0L, whole.raw.length.toLong), UTF_8), whole.raw)
      assertEquals(entries(storage).map(e => DiskByteFixture.finalPath(root.path, e.id)).map(path => path -> Files.getAttribute(path, "unix:ino")).toMap, files)
      assertEquals(count(fixture, ChronicleTables.Raw.name), 0L)
      assert(!state(fixture).keys.exists(_._1 == UploadFileProof.name))
      assert(storage.mutations.mutate(owner)(_.purge(first.sessionId)))
      storage.maintenance.deletePurged.unsafeRunSync()
      assertEquals(code(port.window(owner, _ => (), pin, 0L, 1L))._1, "not-found")
      assertEquals(code(port.window(owner, _ => (), current, 0L, 1L))._1, "not-found")
    }
  }}

  test("installation starts after reservation; refusal to force or to settle cannot accept a part") { withDisk { (fixture, root) =>
    import DiskByteFixture.InstallStep
    val active = new AtomicReference[ClickHouseStorage]()
    var failSettlement = false
    var failForce = false
    val stop = new java.io.IOException("injected filesystem force refusal")
    val stopSettlement = new IllegalStateException("injected settlement refusal")
    val hooks = seam(name => if (name == ClickHouseUploadFiles.FailUnit && failSettlement) throw stopSettlement, _ => ())
    val selection = ClickHouseFilePlacement.diskWith(root.reserve, root.checkAdoptable, root.adopt, binding => root.openWithStops(binding) { step =>
      if (failForce && step == InstallStep.Write) {
        val pending = entries(active.get()).find(_.disposition == Pending).get
        assert(!Files.exists(DiskByteFixture.finalPath(root.path, pending.id)))
      }
      if (failForce && step == InstallStep.ShardForce) throw stop
    })
    Using.resource(selection) { chosen =>
      val storage = setup(fixture, chosen, hooks)
      active.set(storage)
      val uploads = storage.uploadStore(policy)
      val data = lineOnly("\"private raw\"")
      val live = objectOf(storage, accept(storage, identity(), data))
      val revision = storage.ingest(owner, request(identity(), 0, data))
      val published = entries(storage).find(_.owner.exists(_.source == revision.sessionId)).get
      failForce = true
      def failPart(): UUID = {
        val begun = uploads.open(owner, declaration(identity(), 0, data, None)).uploadId
        val error = intercept[ByteFailure.Io](send(uploads, owner, begun, part(0, data)))
        if (failSettlement) assert(error.getSuppressed.contains(stopSettlement))
        assertEquals(uploads.status(owner, begun).receivedParts, 0)
        begun
      }
      val failed = objectOf(storage, failPart())
      failSettlement = true
      val pending = objectOf(storage, failPart())
      failForce = false
      val placement = storage.filePlacement.get
      val collector = new ClickHouseFileRecovery(storage, placement)
      val objects = List(failed, pending)
      alongsideArchive(root, data) { foreign =>
        objects.map(_.id.shard).distinct.foreach(shard => collector.scan(shard, None))
        storage.writing(view => objects.foreach(e => view.put(observation(placement.binding, e.id, view.stamp - (ClickHouseFileRecovery.OrphanAge + 1.hour).toMillis))))
        objects.map(_.id.shard).distinct.foreach(shard => collector.scan(shard, None))
        assert(!Files.exists(DiskByteFixture.finalPath(root.path, failed.id)))
        val file = DiskByteFixture.finalPath(root.path, pending.id)
        List(file, DiskByteFixture.finalPath(root.path, live.id), DiskByteFixture.finalPath(root.path, published.id), foreign)
          .foreach(p => assertEquals(Files.readString(p), data.raw))
        println(s"upload force/settlement quarantine: 1 ID, ${Files.size(file)} bytes")
        assertEquals(count(fixture, ChronicleTables.Raw.name), 0L)
      }
    }
  }}

  test("sweep and purge resume a claim and an unlinked file without removing another attempt, a revision, or a sibling root") { withDisk { (fixture, root) =>
    val sibling = Files.createDirectory(root.base.resolve("another-root"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    val siblingRoot = DiskByteFixture.Root(root.base, sibling)
    val data = lineOnly("\"owned upload\"")
    ClickHouseFixture { other => Using.resource(diskSelection(siblingRoot)) { otherSelection =>
      val otherStorage = setup(other, otherSelection)
      val foreign = objectOf(otherStorage, accept(otherStorage, identity(), data))
      val foreignFile = DiskByteFixture.finalPath(sibling, foreign.id)
      var cutClaim = false
      var cutAck = false
      val stopped = new IllegalStateException("fixture stopped cleanup")
      val hooks = seam(name => if (cutAck && name == ClickHouseFileRecovery.AckUnit) throw stopped,
        name => if (cutClaim && name == ClickHouseFileRecovery.ClaimUnit) throw stopped)
      val (live, revision, purgedTail, receipt) = Using.resource(diskSelection(root)) { selection =>
        val storage = setup(fixture, selection, hooks)
        val uploads = storage.uploadStore(policy)
        def path(id: ObjectId) = DiskByteFixture.finalPath(root.path, id)
        val revision = storage.ingest(owner, request(identity(), 0, data))
        val committed = entries(storage).find(_.owner.exists(_.source == revision.sessionId)).get
        val key = identity()
        val first = accept(storage, key, data)
        val ended = objectOf(storage, first)
        uploads.abort(owner, first)
        val next = objectOf(storage, accept(storage, key, data))
        def preserved(): Unit = List(path(next.id), path(committed.id), foreignFile).foreach(p => assertEquals(Files.readString(p), data.raw))
        cutClaim = true
        assertEquals(intercept[IllegalStateException](storage.maintenance.sweepUploads.unsafeRunSync()), stopped)
        assert(Files.exists(path(ended.id)))
        preserved()
        cutClaim = false
        storage.maintenance.sweepUploads.unsafeRunSync()
        assert(!Files.exists(path(ended.id)))
        preserved()

        val purgeKey = identity()
        val purgedAttempt = accept(storage, purgeKey, data)
        val privateFile = objectOf(storage, purgedAttempt)
        uploads.abort(owner, purgedAttempt)
        val head = storage.ingest(owner, request(purgeKey, 0, data))
        assert(storage.mutations.mutate(owner)(_.purge(head.sessionId)))
        cutAck = true
        assertEquals(intercept[IllegalStateException](storage.maintenance.deletePurged.unsafeRunSync()), stopped)
        assert(!Files.exists(path(privateFile.id)))
        preserved()
        (next.id, committed.id, privateFile.id, revision)
      }
      Using.resource(diskSelection(root)) { selection =>
        val storage = setup(fixture, selection)
        storage.maintenance.deletePurged.unsafeRunSync()
        assert(!Files.exists(DiskByteFixture.finalPath(root.path, purgedTail)))
        List(DiskByteFixture.finalPath(root.path, live), DiskByteFixture.finalPath(root.path, revision), foreignFile)
          .foreach(p => assertEquals(Files.readString(p), data.raw))
        assertEquals(storage.rawStore(64).raw(owner, receipt.sessionId, None).files.head.content, data.raw)
      }
    }}
  }}

  test("binding is rejudged after force, and a lost committed reply is replayed without renewing or installing") { withDisk { (fixture, root) =>
    import DiskByteFixture.InstallStep
    val active = new AtomicReference[ClickHouseStorage]()
    var swap = false
    var lost = false
    val disconnected = new IllegalStateException("fixture lost the acknowledged part")
    val hook = seam(_ => (), name => if (name == ClickHouseUploads.PartUnit && lost) throw disconnected)
    val selection = ClickHouseFilePlacement.diskWith(root.reserve, root.checkAdoptable, root.adopt, binding => root.openWithStops(binding) { step =>
      if (step == InstallStep.RootForce && swap) {
        active.get().writing(_.put(ClickHouseFileRows.rootRow(ClickHouseFileRows.Root(binding, ready = false))))
      }
    })
    Using.resource(selection) { chosen =>
      val storage = setup(fixture, chosen, hook)
      active.set(storage)
      val uploads = storage.uploadStore(policy)
      val data = lineOnly("0")
      val sent = part(0, data)
      val id = uploads.open(owner, declaration(identity(), 0, data, None)).uploadId
      swap = true
      intercept[ByteFailure.Binding](send(uploads, owner, id, sent))
      assertEquals(uploads.status(owner, id).receivedParts, 0)
      val fs = storage.filePlacement.get
      storage.writing(_.put(ClickHouseFileRows.rootRow(ClickHouseFileRows.Root(fs.binding, ready = true))))
      swap = false
      lost = true
      assertEquals(intercept[IllegalStateException](send(uploads, owner, id, sent)), disconnected)
      val before = storage.reading(view => ClickHouseUploadRows.required(view, id).lease)
      val objects = entries(storage)
      lost = false
      assertEquals(send(uploads, owner, id, sent).receivedParts, 1)
      assertEquals(storage.reading(view => ClickHouseUploadRows.required(view, id).lease), before)
      assertEquals(entries(storage), objects)
      assertEquals(objects.count(_.disposition == UploadNamed), 1)
      assertEquals(objects.count(_.disposition == Pending), 1)
      val receipt = uploads.commit(owner, id)
      assertEquals(storage.rawStore(64).raw(owner, receipt.sessionId, None).files.head.content, data.raw)
    }
  }}

  test("another engine can win the ordinal without a late reservation overwriting its bytes") { withDisk { (fixture, root) =>
    import DiskByteFixture.InstallStep
    val (installed, release) = (new CountDownLatch(1), new CountDownLatch(1))
    val hold = new AtomicBoolean(true)
    val selection = ClickHouseFilePlacement.diskWith(root.reserve, root.checkAdoptable, root.adopt, binding => root.openWithStops(binding) { step =>
      if (step == InstallStep.RootForce && hold.compareAndSet(true, false)) { installed.countDown(); Engines.await(release) }
    })
    Using.resource(selection) { chosen =>
      val storage = setup(fixture, chosen)
      val competitor = unopened(fixture.engine(), fixture.limits, config, chosen, UnitSeam.none)
      val uploads = storage.uploadStore(policy)
      val winner = lineOnly("1")
      val loser = lineOnly("2")
      val id = uploads.open(owner, declaration(identity(), 0, winner, None)).uploadId
      val (_, slow) = UploadHooks.started("clickhouse-fs-upload-race")(code(send(uploads, owner, id, part(0, loser)))._1)
      val accepted = try {
        Engines.await(installed)
        send(competitor.uploadStore(policy), owner, id, part(0, winner))
      } finally release.countDown()
      assertEquals(UploadHooks.outcome(slow), "conflict")
      assertEquals(accepted.receivedParts, 1)
      val named = entries(storage).filter(_.disposition == UploadNamed)
      val failed = entries(storage).filter(_.disposition == Failed)
      assertEquals((named.size, failed.size), (1, 1))
      assertEquals(Files.readString(DiskByteFixture.finalPath(root.path, named.head.id)), winner.raw)
      assertEquals(Files.readString(DiskByteFixture.finalPath(root.path, failed.head.id)), loser.raw)
      val receipt = uploads.commit(owner, id)
      assertEquals(storage.rawStore(64).raw(owner, receipt.sessionId, None).files.head.content, winner.raw)
    }
  }}

  test("an aged reservation survives uncertainty; a late private name after cleanup is reclaimed without reviving the source") { withDisk { (fixture, root) =>
    val saved = new AtomicReference[WireRequest]()
    val duration = 5.seconds
    val units = Engines.Units.copy(duration = duration)
    val narrowWindow = 3
    val real = fixture.db.wire()
    val lost = new ChWire {
      def send(r: WireRequest): WireAnswer = {
        val block = ClickHouseFixture.named(r) == "block"
        val body = if (block) new String(r.body, UTF_8) else ""
        if (block && body.contains(s"\"kind\":\"${UploadFileProof.name}\"")) {
          saved.compareAndSet(null, r)
          throw WireLost(WireLost.Reason.Connection)
        }
        if (saved.get() != null && block && body.contains("\"void\":1")) throw WireLost(WireLost.Reason.Connection)
        real.send(r)
      }
    }
    val data = lineOnly("\"uncertain\"")
    val (upload, reserved, key) = Engines.narrow(fixture.db, units, lost, narrowWindow).use { engine => IO.blocking {
      Using.resource(diskSelection(root)) { selection =>
        val storage = open(engine, fixture.limits, config, selection, UnitSeam.none)
        val uploads = storage.uploadStore(policy)
        val key = identity()
        val id = uploads.open(owner, declaration(key, 0, data, None)).uploadId
        assertEquals(failure(send(uploads, owner, id, part(0, data)))._1, Some(StorageFailureClass.OutcomeUnknown))
        (id, objectOf(storage, id).id, key)
      }
    }}.unsafeRunSync()
    alongsideArchive(root, data) { foreign => Engines.narrow(fixture.db, units, fixture.db.wire(), narrowWindow).use { engine => IO.blocking {
      Using.resource(diskSelection(root)) { selection =>
        val storage = open(engine, fixture.limits, config, selection, UnitSeam.none)
        val uploads = storage.uploadStore(policy)
        uploads.abort(owner, upload)
        storage.maintenance.sweepUploads.unsafeRunSync()
        val next = accept(storage, key, data)
        val successor = DiskByteFixture.finalPath(root.path, objectOf(storage, next).id)
        val revision = storage.ingest(owner, request(identity(), 0, data))
        val published = entries(storage).find(_.owner.exists(_.source == revision.sessionId)).get
        val fs = storage.filePlacement.get
        val collector = new ClickHouseFileRecovery(storage, fs)
        val file = DiskByteFixture.finalPath(root.path, reserved)
        collector.scan(reserved.shard, None)
        storage.writing(view => view.put(observation(fs.binding, reserved, view.stamp - (ClickHouseFileRecovery.OrphanAge + 1.hour).toMillis)))
        collector.scan(reserved.shard, None)
        assertEquals(Files.readString(file), data.raw)
        println(s"upload late-naming quarantine: 1 ID, ${Files.size(file)} bytes")
        val held = saved.get()
        assert(held != null)
        val answer = Planted.unfenced(fixture.db, duration.toSeconds.toInt)(fixture.db.wire().send(held))
        assertEquals(answer.status, 200)
        assertEquals(objectOf(storage, upload).disposition, UploadNamed)
        collector.scan(reserved.shard, None)
        assert(!Files.exists(file))
        List(successor, DiskByteFixture.finalPath(root.path, published.id), foreign).foreach(p => assertEquals(Files.readString(p), data.raw))
        assertEquals(uploads.status(owner, upload).phase, UploadPhase.Aborted)
        assertEquals(storage.statuses(owner, 0, 100).jobs.map(_.id), List(revision.jobId))
      }
    }}.unsafeRunSync() }
  }}

  private final case class Call(name: String, requestBytes: Int, answerBytes: Int, rows: Int)
  private final class Meter(inner: ChWire) extends ChWire {
    private val seen = new java.util.concurrent.ConcurrentLinkedQueue[Call]()
    def calls: Vector[Call] = seen.iterator().asScala.toVector
    def send(r: WireRequest): WireAnswer = {
      val answer = inner.send(r)
      val name = ClickHouseFixture.named(r)
      val encodedRows = if (name == "block" || name.startsWith("staged ")) r.body.count(_ == '\n'.toByte) else 0
      seen.add(Call(name, r.body.length, answer.body.length, encodedRows))
      answer
    }
  }
  private def report(label: String, elapsed: Long, calls: Vector[Call]): Unit = {
    val blocks = calls.filter(_.name == "block")
    val staged = calls.filter(_.name.startsWith("staged "))
    println(s"filesystem upload $label: $elapsed ms, ${calls.size} statements, ${blocks.map(_.rows).sum} control versions, " +
      s"${blocks.map(_.requestBytes.toLong).sum} encoded control bytes, ${staged.map(_.rows).sum} staged rows, " +
      s"${staged.map(_.requestBytes.toLong).sum} encoded stage bytes, ${calls.map(_.requestBytes.toLong).sum} request and " +
      s"${calls.map(_.answerBytes.toLong).sum} answer bytes")
  }
  private def rawRecord(bytes: Int): String = {
    val prefix = "{\"id\":\"r\",\"text\":\""
    val suffix = "\"}\n"
    prefix + "x" * (bytes - prefix.length - suffix.length) + suffix
  }
  private def sendRaw(uploads: UploadStore, id: UUID, ordinal: Int, raw: String): chronicle.api.UploadState = {
    val p = UploadPart(ordinal, UploadValidation.partDigest(raw.getBytes(UTF_8), Nil), raw, Nil)
    val framing = Wire.encode(UploadPart.codecJson, p.copy(raw = "")).noSpaces.length - 2
    uploads.appendPart(owner, id, p, framing + Measure.json(raw))
  }

  test("reservation, two large objects, proof-bound promotion and bounded pinned I/O on the real wire and disk") { withDisk { (fixture, root) =>
    import DiskByteFixture.InstallStep
    val piece = RawFiles.MaxIngestBytes.toInt
    val total = 2L * piece
    val conf = config.copy(maxFileBytes = total + 1024L, maxRecordBytes = piece.toLong)
    val raw = rawRecord(piece)
    val rawBytes = raw.getBytes(UTF_8)
    val hash = MessageDigest.getInstance("SHA-256")
    hash.update(rawBytes)
    val changed = declaration(identity(), 0, empty, None).copy(digest = Content.hex(hash.digest(rawBytes)), rawBytes = total)
    val meter = new Meter(fixture.db.wire())
    val engine = fixture.over(_ => meter)
    val checkpoints = scala.collection.mutable.Map.empty[String, (Int, Long)]
    val steps = scala.collection.mutable.ArrayBuffer.empty[(InstallStep, Long)]
    val hook = seam(_ => (), name => checkpoints.synchronized { checkpoints(name) = meter.calls.size -> System.nanoTime() })
    val bound = root.reserve()
    root.adopt(bound)
    Using.resource(root.openWithStops(bound)(step => steps += step -> System.nanoTime())) { disk =>
      val observed = DiskByteFixture.observed(disk)
      var forcedAt = 0L
      observed.afterPrepare = _ => forcedAt = System.nanoTime()
      Using.resource(ClickHouseFilePlacement.withBytes(bound, observed)) { selection =>
        val storage = open(engine, fixture.limits, conf, selection, hook)
        val uploads = storage.uploadStore(policy)
        val predecessor = uploads.commit(owner, uploads.open(owner, declaration(changed.source, 0, empty, None)).uploadId)
        val id = uploads.open(owner, changed.copy(expectedRevision = 1, base = Some(empty.base))).uploadId
        val (_, elapsed) = timed(sendRaw(uploads, id, 0, raw))
        val prepare = checkpoints(ClickHouseUploads.PreparePartUnit)
        val reserve = checkpoints(ClickHouseUploadFiles.ReserveUnit)
        val accepted = checkpoints(ClickHouseUploads.PartUnit)
        def millis(from: Long, until: Long): Long = (until - from) / 1000000L
        report("reserve", millis(prepare._2, reserve._2), meter.calls.slice(prepare._1, reserve._1))
        val forces = Set(InstallStep.Inode, InstallStep.ShardForce, InstallStep.ObjectsForce, InstallStep.RootForce)
        println(s"filesystem upload install: ${steps.count(s => forces(s._1))} forces, " +
          s"${Files.size(DiskByteFixture.finalPath(root.path, objectOf(storage, id).id))} bytes, " +
          s"${millis(reserve._2, forcedAt)} ms from confirmed reservation to durable install")
        report(s"accept (end-to-end $elapsed ms)", millis(forcedAt, accepted._2), meter.calls.slice(reserve._1, accepted._1))

        val before = observed.operations
        assertEquals(failure(sendRaw(uploads, id, 1, rawRecord(piece + 1))), (Some(StorageFailureClass.UnitTooLarge), Some("upload-file-bytes")))
        assertEquals(observed.operations.collect { case p: ObservedImmutableBytes.Operation.Put => p }, before.collect { case p: ObservedImmutableBytes.Operation.Put => p })
        assertEquals(sendRaw(uploads, id, 1, raw).receivedRawBytes, total)
        assertEquals(failure(sendRaw(uploads, id, 2, "0\n")), (Some(StorageFailureClass.UnitTooLarge), Some("upload-offsets")))
        val retained = entries(storage).filter(_.disposition == UploadNamed)
        assertEquals(retained.map(e => Files.size(DiskByteFixture.finalPath(root.path, e.id))).sum, total)
        val beforeCommit = meter.calls.size
        val (receipt, promoteMs) = timed(uploads.commit(owner, id))
        report("promote", promoteMs, meter.calls.drop(beforeCommit))
        val port = storage.rawStore(64)
        val pin = port.pin(owner, _ => (), receipt.sessionId, 2, 0)
        val previous = observed.operations.size
        val beforeRead = meter.calls.size
        val (data, readMs) = timed(port.window(owner, _ => (), pin, total - 63L, total))
        assertEquals(new String(data, UTF_8), raw.takeRight(63))
        val reads = observed.operations.drop(previous).collect { case ObservedImmutableBytes.Operation.Read(_, _, bytes) => bytes }
        println(s"filesystem upload late pin: ${reads.sum} disk bytes for ${data.length} returned bytes")
        report("read", readMs, meter.calls.drop(beforeRead))
        assertEquals(entries(storage).filter(_.disposition == Named).map(_.id).toSet, retained.map(_.id).toSet)
        assertEquals(count(fixture, ChronicleTables.Raw.name), 0L)
        assertEquals(jobOf(storage, predecessor.jobId).state, chronicle.api.JobState.Failed)

        val hashTail = rawRecord(ClickHouseFileRows.ProofBytes.toInt - 1)
        val hashing = accept(storage, identity(), lineOnly(hashTail.stripSuffix("\n")))
        val beforeHash = observed.operations.size
        uploads.commit(owner, hashing)
        val hashReads = observed.operations.drop(beforeHash).collect { case ObservedImmutableBytes.Operation.Read(_, _, bytes) => bytes }
        println(s"filesystem upload SHA resume: ${hashReads.sum} disk bytes for ${hashTail.length % 64} pending bytes")

        val ended = uploads.open(owner, changed.copy(source = identity(), requestId = UUID.randomUUID())).uploadId
        sendRaw(uploads, ended, 0, raw)
        sendRaw(uploads, ended, 1, raw)
        val pending = entries(storage).filter(_.upload.exists(_.id == ended)).map(e => DiskByteFixture.finalPath(root.path, e.id))
        val bytes = pending.map(Files.size).sum
        assertEquals((pending.size, bytes), (2, total))
        uploads.abort(owner, ended)
        val beforeSweep = meter.calls.size
        val beforeSweepForces = steps.size
        val (_, sweepMs) = timed(storage.maintenance.sweepUploads.unsafeRunSync())
        report(s"sweep (${pending.size} objects, $bytes erased bytes, ${steps.drop(beforeSweepForces).count(s => forces(s._1))} forces)", sweepMs, meter.calls.drop(beforeSweep))
        assert(pending.forall(p => !Files.exists(p)))
        assertEquals(new String(port.window(owner, _ => (), pin, total - 63L, total), UTF_8), raw.takeRight(63))
      }
    }
  }}

  test("part and promotion fit at the exact measured row budget, and a narrow answer does not narrow open") { withDisk { (fixture, root) =>
    Using.resource(diskSelection(root)) { selection =>
      val meter = new Meter(fixture.db.wire())
      val primary = open(fixture.over(_ => meter), fixture.limits, config, selection, UnitSeam.none)
      val data = lineOnly("0")
      val uploads = primary.uploadStore(policy)
      val one = accept(primary, identity(), data)
      val acceptedRows = meter.calls.reverseIterator.find(_.name == "block").get.rows
      val sample = uploads.commit(owner, one)
      val promotionRows = meter.calls.reverseIterator.find(_.name == "block").get.rows
      def bounded(rows: Int): ClickHouseStorage = {
        val (engine, limits) = fixture.configured(cfg => cfg.copy(units = cfg.units.copy(rows = rows)))
        unopened(engine, limits, config, selection, UnitSeam.none)
      }
      def handle(rows: Int): UploadStore = bounded(rows).uploadStore(policy)
      val two = uploads.open(owner, declaration(identity(), 0, data, None)).uploadId
      val before = entries(primary)
      assertEquals(failure(send(handle(acceptedRows - 1), owner, two, part(0, data))), (Some(StorageFailureClass.UnitTooLarge), Some("upload-part-block")))
      assertEquals(entries(primary), before)
      assertEquals(send(handle(acceptedRows), owner, two, part(0, data)).receivedParts, 1)
      assertEquals(failure(handle(promotionRows - 1).commit(owner, two))._1, Some(StorageFailureClass.UnitTooLarge))
      assertEquals(uploads.status(owner, two).phase, UploadPhase.Open)
      assertEquals(handle(promotionRows).commit(owner, two).revision, sample.revision)
      val erased = accept(primary, identity(), data)
      uploads.abort(owner, erased)
      val cleanup = meter.calls.size
      primary.maintenance.sweepUploads.unsafeRunSync()
      val ackRows = meter.calls.drop(cleanup).filter(_.name == "block").takeRight(2).head.rows
      val kept = accept(primary, identity(), data)
      val bytes = DiskByteFixture.finalPath(root.path, objectOf(primary, kept).id)
      uploads.abort(owner, kept)
      assertEquals(failure(bounded(ackRows - 1).maintenance.sweepUploads.unsafeRunSync()), (Some(StorageFailureClass.UnitTooLarge), Some("upload-erase")))
      assertEquals(Files.readString(bytes), data.raw)
      bounded(ackRows).maintenance.sweepUploads.unsafeRunSync()
      assert(!Files.exists(bytes))
      println(s"filesystem upload scaled limits: accepted $acceptedRows versions; promoted $promotionRows versions; acknowledged $ackRows versions")

      val (engine, narrow) = fixture.configured(cfg => cfg.copy(maxAnswerBytes = 24 * 1024))
      val storage = unopened(engine, narrow, config, selection, UnitSeam.none)
      val room = storage.uploadStore(policy)
      val start = declaration(identity(), 0, data, None)
      val field = "?" * 4096
      val wide = start.copy(metadata = start.metadata.copy(title = field, producer = field, project = Some(field), gitRemote = Some(field),
        gitBranch = Some(field), gitCommit = Some(field), model = Some(field)))
      val id = room.open(owner, wide).uploadId
      assertEquals(room.open(owner, wide).uploadId, id)
      assertEquals(send(room, owner, id, part(0, data)).receivedParts, 1)
      assertEquals(failure(room.commit(owner, id)), (Some(StorageFailureClass.UnitTooLarge), Some("upload-revision-row")))
      val file = DiskByteFixture.finalPath(root.path, objectOf(storage, id).id)
      room.abort(owner, id)
      storage.maintenance.sweepUploads.unsafeRunSync()
      assert(!Files.exists(file))
      assertEquals(room.status(owner, id).receivedParts, 1)
    }
  }}

  test("a promotion whose reply was lost cannot publish over the file that the sweep of its aborted attempt erased") { withDisk { (fixture, root) =>
    val saved = new AtomicReference[WireRequest]()
    val duration = 5.seconds
    val units = Engines.Units.copy(duration = duration)
    val window = 3
    val real = fixture.db.wire()
    val lost = new ChWire {
      def send(r: WireRequest): WireAnswer = {
        val block = ClickHouseFixture.named(r) == "block"
        val body = if (block) new String(r.body, UTF_8) else ""
        if (block && body.contains(s"\"kind\":\"${ChronicleKinds.Rev.name}\"")) {
          saved.compareAndSet(null, r)
          throw WireLost(WireLost.Reason.Connection)
        }
        if (saved.get() != null && block && body.contains("\"void\":1")) throw WireLost(WireLost.Reason.Connection)
        real.send(r)
      }
    }
    val data = lineOnly("\"late promotion must not lose me\"")
    val (upload, reserved) = Engines.narrow(fixture.db, units, lost, window).use { engine => IO.blocking {
      Using.resource(diskSelection(root)) { selection =>
        val storage = open(engine, fixture.limits, config, selection, UnitSeam.none)
        val id = accept(storage, identity(), data)
        val e = objectOf(storage, id)
        val refusal = failure(storage.uploadStore(policy).commit(owner, id))
        assertEquals(refusal._1, Some(StorageFailureClass.OutcomeUnknown))
        (id, e.id)
      }
    }}.unsafeRunSync()
    Engines.narrow(fixture.db, units, fixture.db.wire(), window).use { engine => IO.blocking {
      Using.resource(diskSelection(root)) { selection =>
        val storage = open(engine, fixture.limits, config, selection, UnitSeam.none)
        storage.uploadStore(policy).abort(owner, upload)
        storage.maintenance.sweepUploads.unsafeRunSync()
        assert(!Files.exists(DiskByteFixture.finalPath(root.path, reserved)))
        val held = saved.get()
        assert(held != null)
        // With the two bounds against the clock lifted, only the server's check of the head can refuse the block that the
        // first engine lost: the abort and the sweep moved the head past its `prev`.
        val db = fixture.db
        db.command(s"ALTER TABLE control DROP CONSTRAINT ${ControlTable.NotStale}, DROP CONSTRAINT ${ControlTable.Lease}")
        val answer = try db.wire().send(held) finally db.command(s"ALTER TABLE control ADD CONSTRAINT ${ControlTable.NotStale} CHECK " +
          s"issued_at >= now64(3) - INTERVAL ${duration.toSeconds} SECOND, ADD CONSTRAINT ${ControlTable.Lease} CHECK valid_until >= now64(3)")
        assertEquals((answer.status, answer.exceptionCode, new String(answer.body, UTF_8).contains(s"Constraint `${ControlTable.FollowsHead}`")),
          (500, Some("469"), true))
        assertEquals(storage.uploadStore(policy).status(owner, upload).phase, UploadPhase.Aborted)
        assertEquals(storage.statuses(owner, 0, 100).total, 0)
      }
    }}.unsafeRunSync()
  }}
}
