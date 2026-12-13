package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Wire as ProductWire, *}
import chronicle.api.{CollectorCounters, CollectorPhase, CollectorProgressUpdate}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{Columns, Engines, Row}

final class ClickHouseTransferWorkQueueImportTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound
  private val at = Instant.parse("2026-03-04T05:06:07.123456Z")

  private def reported(i: Int): Record.Collector = {
    val owner = if (i < 100) "a" else "b"
    val n = 9007199254740993L + i
    val report = CollectorProgressUpdate(f"collector-$i%03d", n, new UUID(0L, i.toLong), CollectorPhase.Uploading, at.toString,
      CollectorCounters(1,1,0,0,0,0,2,0,0,0,0,0,17L), 100L, 90L, Some(10L), None)
    Record.Collector(owner, report.collectorId, n, Value.SemanticJson(ProductWire.encode(CollectorProgressUpdate.codecJson, report)), at)
  }
  private def refused(code: Refusal, k: Key)(work: => Any): Unit = {
    val e = intercept[TransferFailure](work)
    assertEquals((e.code, e.kind, e.range), (code, Some(k.kind), Some(rangeOf(k))))
  }

  test("the collector census ceiling fits native promotion and reverse readback; one more is refused before reserve") {
    ClickHouseFixture { f =>
      val storage = started(f)
      val part = new ClickHouseTransferWorkQueueImport(declared(), Engines.config(f.db, Engines.Units), Bounds.Production)
      val frozenWitness = ExportWitness.Source(WorkQueueWitness.fixed(f).reservation.frozen)
      val users = storage.reading(v => Users.all(v).toVector.map(u => Record.User(u.id, u.login, u.enabled, u.credential)))
      val in = new ClickHouseTransferKindSeam.StageView {
        val binding = frozenWitness.snapshot
        val bounds = Bounds.Production
        def get(target: Link): Option[Record] = users.find(r => Link.Exact(key(r)) == target)
        def next(kind: Logical, prefix: Vector[Part], after: Option[Key]): Option[Record] = fail("unexpected group walk")
        def group(kind: Logical, prefix: Vector[Part]): Vector[Record] = fail("unexpected group read")
        def block(parent: Key, field: ValueField, offset: Long): Record.ValueBlock = fail("unexpected value window")
      }
      val cap = ClickHouseTransferWorkQueueScan.Collectors
      val rows = Vector.tabulate(cap)(reported).sortBy(key)(using keyOrder)
      def preflight(records: Vector[Record.Collector]): ClickHouseTransfer.FrozenPlan = {
        val sourceView = new ExportView {
          val witness: ExportWitness = frozenWitness
          def requireUnchanged = IO.unit
          def validateClosure = IO.unit
          def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO(fail("unexpected file window"))
          def page(kind: Logical, after: Option[Cursor]): IO[Page] = IO {
            val rest = (kind match {
              case Logical.User => users.sortBy(key)(using keyOrder)
              case Logical.Collector => records
              case _ => Vector.empty
            }).filter(r => after.forall(c => keyOrder.lt(c.position.asInstanceOf[CursorPosition.Keyset].last, key(r))))
            val take = rest.take(32)
            Page(take, Option.when(rest.size > take.size)(Cursor(kind, witness.snapshot, CursorPosition.Keyset(key(take.last)))))
          }
        }
        val manifest = ExportView.scan(sourceView, Bounds.Production).unsafeRunSync()
        val plan = part.admitFrozen(sourceView, manifest).unsafeRunSync()
        val frozen = new ClickHouseTransferKindSeam.FrozenRecord {
          val source: ExportView = sourceView
          def block(field: ValueField, offset: Long): IO[Record.ValueBlock] = IO(fail("unexpected value block"))
        }
        records.foreach(r => plan.cost(r, frozen).unsafeRunSync())
        plan
      }
      val startedAt = System.nanoTime()
      val plan = preflight(rows)
      plan.finish.unsafeRunSync()
      val admittedAt = System.nanoTime()
      val extra = reported(cap)
      val fixed = WorkQueueWitness.fixed(f)
      refused(Refusal.Limit, key(extra))(preflight(rows :+ extra))
      assertEquals(WorkQueueWitness.fixed(f).head, fixed.head)
      val installingAt = System.nanoTime()

      rows.grouped(16).foreach { batch => storage.writing { write =>
        batch.foreach { r =>
          val scratch = part.stage(r)
          val restored = part.restore(Logical.Collector, scratch.document)
          assertEquals(encode(restored), encode(r))
          assertEquals(part.validate(in, restored, None), None)
          val promotion = part.promote(write, in, restored, None)
          promotion.install(write, Vector.empty)
        }
      }}
      val installedAt = System.nanoTime()
      val read = f.engine()
      val installed = WorkQueueWitness.fixed(f)
      val actual = Vector.newBuilder[Record]
      var page = Option.empty[Cursor]
      var position = Option.empty[Bytes]
      var steps = 0
      while (steps == 0 || page.nonEmpty) {
        val p = read.read(v => part.page(v, installed, Logical.Collector, page, Bounds.Production)).unsafeRunSync()
        actual ++= p.records
        page = p.next
        steps += 1
        assert(steps <= cap + 1)
      }
      assertEquals(actual.result().map(encode), rows.map(encode))
      steps = 0
      while (steps == 0 || position.nonEmpty) {
        position = read.read(v => part.checkProducts(v, installed, position, Bounds.Production)).unsafeRunSync()
        steps += 1
        assert(steps <= cap + 1)
      }
      val end = System.nanoTime()
      val charged = rows.foldLeft(ClickHouseTransferWorkQueue.CollectorOrderCost())(_.add(_))
      val disk = f.db.rows("SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE database=currentDatabase() AND active").head.whole("bytes")
      println(f"collector census: $cap rows, ${charged.bytes} order bytes; admit ${cap / ((admittedAt - startedAt) / 1e9)}%.3f rows/s; install ${cap / ((installedAt - installingAt) / 1e9)}%.3f rows/s; read/audit ${cap / ((end - installedAt) / 1e9)}%.3f rows/s; sampled active bytes $disk; load=$load")
    }
  }

  test("an empty Job page cannot hide a reverse-only queue row") {
    ClickHouseFixture { f =>
      val storage = started(f)
      val part = new ClickHouseTransferWorkQueueImport(declared(), Engines.config(f.db, Engines.Units), Bounds.Production)
      val queue = ChronicleKinds.JobQ
      val id = UUID.randomUUID()
      storage.writing(_.put(Row(queue.name, queue.key(id), "", Columns.empty)))
      val at = WorkQueueWitness.fixed(f)
      val read = f.engine()
      val none = read.read(v => part.page(v, at, Logical.Job, None, Bounds.Production)).unsafeRunSync()
      assertEquals(none, Page(Vector.empty, None))
      refused(Refusal.MissingLink, Key(Logical.Job, Vector(Part.Id(id)))) {
        read.read(v => part.checkProducts(v, at, None, Bounds.Production)).unsafeRunSync()
      }
    }
  }

}
