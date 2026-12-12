package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, ReadView, Row}
import ponygirls.retrieval.InstantAttribute
import scala.util.Using

final class ClickHouseHeadDualWriteTest extends HeadDualWriteContract {
  import ChronicleKinds.{FileObject, Job, JobBy, JobKey, JobQ, JobSrc, RawSpan, Receipt, Rev, Seg, Src, SrcBy, Upload}

  private val config = Fixtures.config().copy(indexingPolicy = indexing)
  private val catalog = IndexProfileCatalog.current(config)

  private def writer(engine: ClickHouseEngine, limits: StorageLimits, files: Option[ClickHouseFilePlacement.Selection], hook: AfterHeadWrite): ClickHouseStorage =
    ClickHouseStorage.withHeadWrites(engine, config, catalog, global, limits, UnitSeam.none, files, hook.run)
  private def prepare(engine: ClickHouseEngine, storage: ClickHouseStorage): Unit = {
    storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    val units = storage.searchUnits.get
    engine.createTables(units.tables).unsafeRunSync()
    storage.writing(units.initialize)
  }
  private def index(handle: ClickHouseStorage): ClickHouseSearchUnits = new ClickHouseSearchUnits(handle, catalog.preferred)
  private def rows(view: ReadView, kind: Kind) = view.range(kind.page()(None, WitnessRows))
  private val WitnessRows = 64

  protected def fixture(run: (Store, (() => Unit) => Unit) => Unit): Unit = ClickHouseFixture { fixture =>
    val hook = new AfterHeadWrite
    val engine = fixture.engine()
    val storage = writer(engine, fixture.limits, None, hook)
    prepare(engine, storage)
    val other = fixture.storage(fixture.engine(), config)
    val reader = index(other)
    run(new Store {
      val archive = storage
      val uploads = storage.uploadStore(UploadPolicy.production)
      val units = storage.searchUnits.get
      def revisionAndAttemptCounts: (Long, Long) = other.reading(r => (rows(r, Rev).size.toLong, rows(r, Upload).size.toLong))
      def expire(attempt: UUID): Unit = storage.writing { view =>
        val held = ClickHouseUploadRows.required(view, attempt)
        ClickHouseUploadRows.putOpen(view, held.copy(lease = view.stamp - 1L))
      }
      def read[A](work: Reader[A]): A = reader.readSnapshot { (view, _, pieces, heads) =>
        work(id => SrcRow.value(view.get(Src.name, Src.key(id)).get).head, pieces, heads)
      }
      def readerAtBoundary(thread: Thread, inSnapshot: CountDownLatch): Unit = await(inSnapshot)
    }, hook.arm)
  }

  test("filesystem whole and upload naming join exact metadata and extent owners; rollback and replay keep their snapshots") {
    ClickHouseFilesystemAdapter.withDisk { (fixture, root) =>
      Using.resource(ClickHouseFilesystemAdapter.diskSelection(root)) { selection =>
        import UploadFixtures.*
        import ClickHouseFileRows.{Disposition, entry}
        val hook = new AfterHeadWrite
        val engine = fixture.engine()
        val storage = writer(engine, fixture.limits, Some(selection), hook)
        prepare(engine, storage)
        selection.activate(storage)
        def reopen() = writer(fixture.engine(), fixture.limits, Some(selection), hook)
        val other = reopen()
        val identity = source()
        val first = header(3) ++ pi("u1", "s", "user", "base", 1)
        val laterRecord = pi("u2", "u1", "user", "tail", 2)
        val earlierTime = "2025-01-01T00:00:00Z"
        val delta = laterRecord.copy(lines = laterRecord.lines.map(_.replace("2026-01-01T00:00:02Z", earlierTime)),
          messages = laterRecord.messages.map(_.copy(timestamp = Some(earlierTime))))
        val next = first ++ delta
        val initial = request(identity, 0, first)
        val base = storage.ingest(owner, initial)
        val id = base.sessionId
        def head(handle: ClickHouseStorage) = index(handle).readSnapshot { (view, _, _, heads) =>
          val revision = SrcRow.value(view.get(Src.name, Src.key(id)).get).head
          (revision, heads.manifestRecords(None, 10).find(_.source == id.toString).get)
        }
        def extents(handle: ClickHouseStorage) = handle.reading { view =>
          rows(view, FileObject).map(entry(selection.placement.binding, _))
        }
        def raw(handle: ClickHouseStorage, revision: Int) = handle.rawStore(4096).raw(owner, id, Some(revision)).files.head.content
        val old = head(other)
        assertEquals((old._1, old._2.head.pin.version, raw(other, 1)), (1, "1", first.raw))
        val uploads = storage.uploadStore(UploadPolicy.production)
        val attempt = uploads.open(owner, declaration(identity, 1, next, Some(first))).uploadId
        send(uploads, owner, attempt, part(0, delta))
        val pending = extents(other)
        val tail = pending.find(_.upload.exists(_.id == attempt)).get
        assertEquals(tail.disposition, Disposition.UploadNamed)
        assertEquals(head(other), old)
        def attempts(handle: ClickHouseStorage) = handle.uploadStore(UploadPolicy.production).status(owner, attempt).copy(expiresInSeconds = 0)
        val receipts = other.reading(rows(_, Receipt))
        val open = attempts(other)
        val injected = new IllegalArgumentException("fixture after metadata install")
        hook.arm(() => throw injected)
        assert(intercept[IllegalArgumentException](uploads.commit(owner, attempt)) eq injected)
        val fresh = reopen()
        assertEquals((head(fresh), raw(fresh, 1), extents(fresh), fresh.reading(rows(_, Receipt)), attempts(fresh)),
          (old, first.raw, pending, receipts, open))
        val (measuredEngine, wire) = fixture.recorded()
        val measured = writer(measuredEngine, fixture.limits, Some(selection), hook)
        val commits = wire.commits.size
        val load = oneMinuteLoad
        val (committed, elapsed) = timed(measured.uploadStore(UploadPolicy.production).commit(owner, attempt))
        val blocks = wire.commits.drop(commits)
        assertEquals(blocks.size, 1)
        val encoded = blocks.head.body
        val versions = new String(encoded, UTF_8).linesIterator.map(Wire.parse).toVector
        val changes = versions.tail.map { json =>
          val c = json.hcursor
          def text(k: String) = c.get[String](k).toOption.get
          Row(text("kind"), text("key"), text("body"), Columns.empty.copy(s1 = text("s1"), s2 = text("s2"),
            a1 = c.get[Vector[String]]("a1").toOption.get, a2 = c.get[Vector[String]]("a2").toOption.get))
        }
        val measuredBytes = Measure.HeaderBytes + changes.iterator.map(Measure.of).sum
        val changedKeys = changes.map(r => r.kind -> r.key).toSet
        val superseded = Set(JobQ.name -> JobQ.key(base.jobId), JobBy.name -> JobBy.key(owner, base.jobId), JobSrc.name -> JobSrc.key(id, base.jobId))
        assert(superseded.subsetOf(changedKeys))
        println(s"joined filesystem promotion: ${versions.size}/${fixture.limits.unitRows} versions with header, " +
          s"$measuredBytes/${fixture.limits.unitBytes} measured bytes, ${encoded.length} encoded bytes, $elapsed ms at load $load")
        val promoted = head(other)
        assertEquals((promoted._1, promoted._2.head.pin.version, raw(other, 2)), (2, "2", next.raw))
        val max = InstantAttribute.value(Instant.parse("2026-01-01T00:00:01Z"))
        assert(promoted._2.description.attributes.contains(ponygirls.retrieval.ProjectionAttribute(SessionProjection.Keys.time, max)))
        val after = extents(other)
        val named = after.find(_.id == tail.id).get
        assertEquals((named.disposition, named.owner.map(o => (o.source, o.start, o.length)), named.upload),
          (Disposition.Named, Some((id, first.raw.length.toLong, delta.raw.length.toLong)), None))
        assertEquals(uploads.commit(owner, attempt), committed)
        assertEquals(storage.ingest(owner, initial), base)
        assertEquals((head(other), extents(other)), (promoted, after))
      }
    }
  }

  test("escaped metadata fields fit together without truncating the revision or its index head") { fixture { (f, _) =>
    import UploadFixtures.*
    val initial = request(source(), 0, header(3) ++ pi("u1", "s", "user", "base", 1))
    val quotes = "\"" * 8192
    val metadata = initial.metadata.copy(producer = quotes, project = Some(quotes), gitBranch = Some(quotes), model = Some(quotes))
    val receipt = f.archive.ingest(owner, initial.copy(metadata = metadata))
    assertEquals(f.archive.session(owner, receipt.sessionId).metadata, metadata)
    f.read { (revision, _, heads) =>
      val source = receipt.sessionId.toString
      val held = heads.manifestRecords(None, 1).head
      assertEquals((held.source, revision(receipt.sessionId), held.head.pin.version), (source, receipt.revision, receipt.revision.toString))
      assertEquals(heads.manifestHead(source), Some(held.head))
      val fields = List(SessionProjection.Keys.producer, SessionProjection.Keys.project, SessionProjection.Keys.branch, SessionProjection.Keys.model)
      val expected = fields.map(_.pair(quotes)).toSet
      val keys = fields.map(_.key).toSet
      assertEquals(held.description.attributes.filter(p => keys(p.key)).toSet, expected)
    }
  }}

  test("a singleton metadata pair that exceeds the row bound refuses the whole naming block") { ClickHouseFixture { fixture =>
    import UploadFixtures.*
    val engine = fixture.engine()
    val storage = writer(engine, fixture.limits, None, new AfterHeadWrite)
    prepare(engine, storage)
    val reader = index(fixture.storage(fixture.engine(), config))
    val input = request(source(), 0, header(3) ++ pi("u1", "s", "user", "base", 1))
    val fieldBytes = 8192
    val tooLarge = input.copy(metadata = input.metadata.copy(producer = 1.toChar.toString * fieldBytes))
    def snapshot = reader.readSnapshot((view, _, _, heads) =>
      (view.head, rows(view, Rev), rows(view, Receipt), heads.manifestRecords(None, 1)))
    val before = snapshot
    val refusal = intercept[StorageFailure](storage.ingest(owner, tooLarge))
    assertEquals(refusal.failureClass, StorageFailureClass.UnitTooLarge)
    assertEquals(snapshot, before)

    val accepted = input.copy(metadata = input.metadata.copy(producer = "a" * fieldBytes))
    val receipt = storage.ingest(owner, accepted)
    reader.readSnapshot { (view, _, _, heads) =>
      val source = receipt.sessionId.toString
      val revision = SrcRow.value(view.get(Src.name, Src.key(receipt.sessionId)).get).head
      val stored = Reads.revision(view, receipt.sessionId, revision)
      val held = heads.manifestRecords(None, 1).head
      assertEquals((revision, stored.request.metadata, held.source, held.head.pin.version),
        (receipt.revision, accepted.metadata, source, receipt.revision.toString))
      assert(held.description.attributes.contains(SessionProjection.Keys.producer.pair(accepted.metadata.producer)))
    }
  }}

  private def oneMinuteLoad: String = Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.takeWhile(_ != ' '))
  private def timed[A](work: => A): (A, Long) = { val start = System.nanoTime(); val result = work; (result, (System.nanoTime() - start) / 1000000L) }

  test("a native combined nonfit leaves no committed prefix after staging; a replay inside naming is inert") { ClickHouseFixture { fixture =>
    import UploadFixtures.*
    val hook = new AfterHeadWrite
    val engine = fixture.engine()
    val storage = writer(engine, fixture.limits, None, hook)
    prepare(engine, storage)
    val other = writer(fixture.engine(), fixture.limits, None, hook)
    val reader = index(fixture.storage(fixture.engine(), config))
    val first = header(3) ++ pi("u1", "s", "user", "base", 1)
    val initial = request(source(), 0, first)
    val kinds = List(Src, Rev, SrcBy, Seg, RawSpan, Receipt, Job, JobKey, JobQ, JobSrc, JobBy)
    def snapshot = reader.readSnapshot((view, _, pieces, heads) =>
      (view.head, kinds.map(rows(view, _)), heads.manifestRecords(None, 10), pieces.manifestRecords(None, 10)))
    var compare: chronicle.api.IngestReceipt => Unit = _ => fail("the outer request did not reach naming")
    val base = storage.ingest(owner, initial, initial, _ => {
      val winner = other.ingest(owner, initial)
      val published = snapshot
      compare = replay => {
        assertEquals(replay, winner)
        assertEquals(snapshot, published)
      }
    })
    compare(base)

    val bounds = Engines.Units.copy(rows = 24)
    val limited = writer(fixture.engine(bounds), StorageLimits.of(Engines.config(fixture.db, bounds)), None, hook)
    val delta = first ++ pi("u2", "u1", "user", "more", 2)
    val append = request(initial.source, 1, delta)
    val requestWithTags = append.copy(metadata = append.metadata.copy(tags = List("pears", "plums", "apples", "quince")))
    val before = snapshot
    def rawStages = fixture.db.rows(s"SELECT DISTINCT stage FROM ${ChronicleTables.Raw.name}").map(_.text("stage")).toSet
    val physical = rawStages
    val prepared = new java.util.concurrent.atomic.AtomicBoolean(false)
    val installed = new java.util.concurrent.atomic.AtomicBoolean(false)
    hook.arm(() => installed.set(true))
    val load = oneMinuteLoad
    val (error, elapsed) = timed(intercept[Throwable](limited.ingest(owner, requestWithTags, requestWithTags, _ => prepared.set(true))))
    assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.UnitTooLarge))
    assert(prepared.get() && installed.get(), "the engine judged the combined naming block after both sides had written")
    assertEquals(snapshot, before)
    assertEquals(other.rawStore(4096).raw(owner, base.sessionId, Some(base.revision)).files.head.content, first.raw)
    val unnamed = rawStages -- physical
    assert(unnamed.nonEmpty)
    println(s"joined native refusal: row cap ${bounds.rows}, ${unnamed.size} new physical raw stage(s) without a name, $elapsed ms at load $load")
  }}
}
