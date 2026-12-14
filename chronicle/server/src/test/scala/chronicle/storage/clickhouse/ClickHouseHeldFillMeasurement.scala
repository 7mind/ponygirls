package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.clickhouse.{Columns, Planted, Row, Wire as NativeWire, WireAnswer, WireRequest}
import scala.util.Try

/** Envelope measurement of the held fill walk's key page on owned ClickHouse, not a lane case. */
object ClickHouseHeldFillMeasurement {
  import ClickHouseHeldInstallFixture.world
  import ClickHouseSearchFillFixture.load

  private final case class Statement(kind: String, rows: Long, bytes: Long, elapsed: Long, status: Int)
  private final class Meter(under: NativeWire) extends NativeWire {
    private val seen = new ConcurrentLinkedQueue[Statement]
    def drain(): Vector[Statement] = Iterator.continually(Option(seen.poll())).takeWhile(_.nonEmpty).flatten.toVector
    def send(request: WireRequest): WireAnswer = {
      val start = System.nanoTime()
      val answer = under.send(request)
      val elapsed = System.nanoTime() - start
      val summary = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
      def read(field: String) = summary.flatMap(c => c.get[Long](field).toOption.orElse(c.get[String](field).toOption.flatMap(_.toLongOption))).getOrElse(0L)
      val kind = if (ClickHouseFixture.text(request).contains("held-fill keys")) "key page" else ClickHouseFixture.named(request)
      seen.add(Statement(kind, read("read_rows"), read("read_bytes"), elapsed, answer.status))
      answer
    }
  }
  private def measure[A](name: String, meter: Meter)(work: => A): A = {
    meter.drain()
    val host = load
    val at = System.nanoTime()
    try work finally {
      val elapsed = System.nanoTime() - at
      val seen = meter.drain()
      println(f"$name: ${elapsed / 1e6}%.2f ms at load $host→$load, ${seen.size}%d statements, " +
        s"${seen.map(_.rows).sum} physical rows/${seen.map(_.bytes).sum} bytes, slowest ${seen.maxByOption(_.elapsed).fold(0L)(_.elapsed) / 1e6} ms")
      seen.groupBy(_.kind).toVector.sortBy(_._1).foreach { (kind, group) =>
        println(s"  $kind: ${group.size} statements, ${group.map(_.rows).sum} rows/${group.map(_.bytes).sum} bytes, " +
          s"peak ${group.map(_.rows).max}/${group.map(_.bytes).max}, HTTP ${group.map(_.status).distinct.mkString("/")}")
      }
      require(!seen.exists(_.kind == "block"))
    }
  }
  private def ended(id: UUID): Row = Row(ChronicleKinds.Tombstone.name, ChronicleKinds.Tombstone.key(id), "a", Columns.empty)

  /** The largest page passes; one more is refused whole before any statement; the same page crosses the real walk. */
  private def pageSize(): Unit = ClickHouseFixture { f =>
    val w = world(f)
    val ids = Vector.tabulate(ClickHouseHeldFillDirectory.PageSize)(i => new UUID(0L, i + 1L))
    w.storage.writing(view => ids.foreach(id => view.put(ended(id))))
    val meter = new Meter(f.db.wire())
    val on = f.storage(f.over(_ => meter), w.config)
    val page = measure(s"page of ${ids.size} keys", meter)(on.reading(view => ClickHouseHeldFillDirectory.page(view, None, ids.size)))
    require(page == ids.toList)
    val refused = measure(s"page of ${ids.size + 1} keys", meter)(Try(on.reading(view => ClickHouseHeldFillDirectory.page(view, None, ids.size + 1))))
    require(refused.failed.toOption.exists { case e: DomainError => e.code == "invalid"; case _ => false })
    val lane = new ClickHouseHeldFillWalk(on, w.catalog, ClickHouseHeldReading.observe(on, w.catalog))
    var reported = 0
    val complete = measure(s"the same ${ids.size} keys through the walk", meter)(
      HeldFillWalk.run(lane, ids.size, 40, 0)((_, result) => { require(result == HeldFillWalk.Result.NoPublication); reported += 1 }).unsafeRunSync())
    require(complete && reported == ids.size)
  }

  /** Every version of the four kinds is read from the start of its prefix, ended or not. */
  private def scan(versions: Int, refuse: Boolean): Unit = ClickHouseFixture { f =>
    new Planted(f.db).generated(ChronicleKinds.Tombstone.name, versions, deleted = true, body = "")
    val w = world(f)
    val meter = new Meter(f.db.wire())
    val on = f.storage(f.over(_ => meter), w.config)
    val observed = measure(s"empty key page over $versions physical versions", meter)(
      Try(on.reading(view => ClickHouseHeldFillDirectory.page(view, None, ClickHouseHeldFillDirectory.PageSize))))
    require(if (refuse) observed.failed.toOption.exists { case e: DomainError => e.code == "read-budget"; case _ => false }
      else observed.toOption.contains(Nil))
  }

  def main(args: Array[String]): Unit = {
    pageSize()
    val rows = ClickHouseSearchFillRows.ScanRows.toInt
    scan(rows - 1024, refuse = false)
    scan(rows + 1, refuse = true)
  }
}
