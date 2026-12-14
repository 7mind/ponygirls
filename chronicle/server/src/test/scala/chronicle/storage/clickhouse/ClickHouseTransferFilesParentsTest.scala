package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PublicationFixtures.*
import chronicle.UploadFixtures.{part, pi, send}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{Engines, RuntimeInventory as Physical}
import scala.util.Using

/** The families that name revisions as parents (Uploads, Work, Publications) on an archive whose bytes lie in a
  * directory. Every case runs on a real directory-placed ClickHouse archive written by the product's own writers. */
final class ClickHouseTransferFilesParentsTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound
  private val owner = "a"
  private val limits = ClickHouseTransferPublicationCoreImport.limits
  private val witness = Digest.hash(utf8("files parents"))

  private def files[A](work: (ClickHouseFixture, ClickHouseStorage) => A): A =
    ClickHouseFilesystemAdapter.withDisk { (fixture, root) =>
      Using.resource(ClickHouseFilesystemAdapter.diskSelection(root)) { selection =>
        work(fixture, ClickHouseFilesystemAdapter.open(fixture.engine(), fixture.limits, config, selection, UnitSeam.none))
      }
    }

  /** The reservation of a transfer of this directory archive, fixed at the store's present head. */
  private def target(fixture: ClickHouseFixture, storage: ClickHouseStorage): ExportWitness.Target = {
    val physical = new Physical(fixture.db.direct, fixture.db.name, Engines.Units)
    val id = TargetId(physical.identity(), fixture.db.name, Backend.ClickHouse)
    val freeze = FreezeId(UUID.randomUUID())
    val placement = Placement.Files(storage.filePlacement.get.binding)
    val frozen = Frozen(FreezeRequest(freeze, id, placement), Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(), freeze.value,
      Instant.EPOCH, placement, witness, witness, witness, witness))
    val head = physical.current().get
    ExportWitness.Target(Reservation(frozen, witness), NativeHead(id, head.sequence, utf8(head.id)))
  }

  /** A first upload and an append whose raw stream ends exactly one byte past a SHA-256 block, in two parts. */
  private def uploaded(storage: ClickHouseStorage): Unit = {
    val uploads = storage.uploadStore(UploadPolicy.production)
    val id = identity()
    val first = UploadFixtures.header(3) ++ pi("q", "s", "user", "a question", 1)
    def whole(n: Int) = first ++ pi("a", "q", "assistant", "x" * n, 2) ++ pi("r", "a", "user", "second", 3)
    val n = (1 to 80).find(n => whole(n).raw.getBytes(UTF_8).length % 64 == 1).get
    val one = uploads.open(owner, UploadFixtures.declaration(id, 0, first, None)).uploadId
    send(uploads, owner, one, part(0, first))
    uploads.commit(owner, one)
    val two = uploads.open(owner, UploadFixtures.declaration(id, 1, whole(n), Some(first))).uploadId
    send(uploads, owner, two, part(0, pi("a", "q", "assistant", "x" * n, 2)))
    send(uploads, owner, two, part(1, pi("r", "a", "user", "second", 3)))
    uploads.commit(owner, two)
  }

  test("terminal uploads of a directory archive are exported through their Files parents") {
    files { (fixture, storage) =>
      uploaded(storage)
      val at = target(fixture, storage)
      val page = storage.reading(ClickHouseTransferUploads.page(_, at, Logical.TerminalUpload, None, Bounds.Production))
      assertEquals(page.records.size, 2)
    }
  }

  test("the job queue of a directory archive names its Files parents") {
    files { (fixture, storage) =>
      val first = request(dense(68))
      storage.ingest(owner, first)
      storage.ingest(owner, request(dense(70), Some(first.source), 1))
      val at = target(fixture, storage)
      val page = storage.reading(ClickHouseTransferWorkQueue.page(_, at, Logical.Job, None, Bounds.Production))
      assertEquals(page.records.size, 2)
    }
  }

  test("a publication older than the head of a directory archive is read against its own revision") {
    files { (fixture, storage) =>
      val first = request(dense(68))
      storage.ingest(owner, first)
      assert(ModelFixtures.worker(storage, new Scripted, new Vectors, config, new WorkerLog().logger).once.unsafeRunSync())
      storage.ingest(owner, request(dense(70), Some(first.source), 1))
      val at = target(fixture, storage)
      val census = storage.reading(ClickHouseTransferPublicationCore.censusInView(at, limits, _))
      assertEquals(storage.reading(census.checkProducts(_, at, None, Bounds.Production)), None)
    }
  }
}
