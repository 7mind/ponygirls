package chronicle.storage.clickhouse

import chronicle.GenerationRows
import chronicle.storage.transfer.{Manifest as M, Refusal, TransferFailure}
import io.circe.parser.parse
import java.util.UUID
import ponygirls.clickhouse.{Columns, Row, Wire, WireAnswer, WireRequest}
import scala.collection.mutable

final class ClickHouseTransferPublicationCoreInventoryTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ClickHouseTransferPublicationCoreInventory.*
  private val hot = 10000
  private val limits = Limits(131072, 32L * M.BlockBytes, 256, hot, 16L * M.BlockBytes)

  test("an orphan in an otherwise empty interval family cannot disappear at census EOF") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val bad = Row(ChronicleKinds.LSeg.name, "z", "", Columns.empty)
    storage.writing(_.put(bad))
    val reopened = started(fixture, fixture.engine())
    assertEquals(reopened.reading(_.get(bad.kind, bad.key)), Some(bad))
    val failure = intercept[TransferFailure](reopened.reading(groups(_, limits)))
    assertEquals((failure.code, failure.kind), (Refusal.InvalidRecord, Some(M.Kind.Interval)))
  }}

  test("one hot lane fits as a group, but an additional boundary or one missing native byte refuses the whole group") { ClickHouseFixture { fixture =>
    val metrics = mutable.ArrayBuffer.empty[(Long, Long)]
    val engine = fixture.over(inner => new Wire {
      def send(req: WireRequest): WireAnswer = {
        val ans = inner.send(req)
        if (ClickHouseFixture.text(req).contains("interval_rows") || ClickHouseFixture.text(req).contains("interval_keys") || ClickHouseFixture.text(req).contains("pub_key_audit")) {
          for (s <- ans.summary; j <- parse(s).toOption; r <- j.hcursor.get[String]("read_rows").toOption; b <- j.hcursor.get[String]("read_bytes").toOption)
            metrics.synchronized { metrics += r.toLong -> b.toLong }
        }
        ans
      }
    })
    val storage = started(fixture, engine)
    val id = UUID.randomUUID()
    val lane = GenerationRows.Kind.Context
    def row(i: Int, high: Points.Point) = LSegRow.row(Segment(id, lane, 0, (0, i.toLong), high, id, Segment.Open))
    val rows = Vector.tabulate(hot)(i => row(i, if (i == hot - 1) Points.Open else (0, i + 1L)))
    val groupCost = rows.map(Measure.of).sum
    val begin = System.nanoTime()
    rows.grouped(500).foreach(batch => storage.writing { v => batch.foreach(v.put) })
    val rate = hot.toDouble * 1e9 / (System.nanoTime() - begin)
    val group = Group(id, lane, hot)
    assertEquals(storage.reading(groups(_, limits)), Vector(group))
    val fit = limits.copy(groupBytes = groupCost)
    val pin = ClickHouseTransferPublicationCoreIntervals.Pin(M.GenerationId(id,id),Some(id->0),None,false,0,0)
    val ids = ClickHouseTransferPublicationCoreIntervals.Pins(Vector(pin))
    val (result,elapsed,allocated) = storage.reading { view =>
      val mem = java.lang.management.ManagementFactory.getPlatformMXBean(classOf[com.sun.management.ThreadMXBean]); val b = mem.getCurrentThreadAllocatedBytes
      val started = System.nanoTime(); val segments = intervals(view,group,fit)
      val checked = ClickHouseTransferPublicationCoreIntervals.admitIntervals(id,M.SegmentKind.Context,segments.map(ClickHouseTransferPublicationCoreIntervals.record),ids,hot,native=true)
      (checked.records,System.nanoTime()-started,mem.getCurrentThreadAllocatedBytes-b)
    }
    assertEquals(result.map(r => (r.lo.major,r.lo.minor,r.hi.major,r.hi.minor)), rows.map(LSegRow.value).map(s => (s.lo._1,s.lo._2,s.hi._1,s.hi._2)))
    val peak = scala.util.Using.resource(scala.io.Source.fromFile("/proc/self/status"))(_.getLines().find(_.startsWith("VmHWM:")))
    println(s"interval hot group: native load, membership and ordering ${1e9*hot/elapsed} rows/s; $allocated bytes allocated on the unit thread, whole test JVM peak RSS $peak")
    def refused(f: => Any): Unit = {
      val e = intercept[TransferFailure](f)
      assertEquals((e.code, e.kind, e.range), (Refusal.Limit, Some(M.Kind.Interval), Some((id.getMostSignificantBits >>> 56).toInt)))
    }
    refused(storage.reading(intervals(_, group, fit.copy(groupBytes = groupCost - 1))))
    storage.writing { view => view.put(row(hot - 1, (0, hot.toLong))); view.put(row(hot, Points.Open)) }
    refused(storage.reading(groups(_, limits)))
    println(s"interval hot group: $hot rows, $rate written/s, $groupCost measured native bytes, physical (rows, bytes) for census, exact fit, short, over: ${metrics.mkString(",")}")
  }}
}
