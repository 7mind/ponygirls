package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import ponygirls.clickhouse.{ClickHouseEngine, ReadView}
import ponygirls.retrieval.InstantAttribute
import scala.util.Using

final class ClickHouseHeadDualWriteTest extends HeadDualWriteContract {
  import ChronicleKinds.{FileObject, Receipt, Rev, Src, Upload}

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
        val committed = fresh.uploadStore(UploadPolicy.production).commit(owner, attempt)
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
}
