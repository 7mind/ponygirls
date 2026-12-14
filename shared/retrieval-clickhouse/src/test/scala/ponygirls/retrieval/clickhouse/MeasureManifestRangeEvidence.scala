package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import io.circe.Json
import io.circe.syntax.*
import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.clickhouse.*
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

/** Owned-server measurement of the range evidence reader, not a lane case (`Test/runMain`). One real stage, then
  * layers of newer versions of its 1 024 range keys (at most 100 000 rows) until a statement of the reader reads
  * more than its physical bound and the call is refused whole. For every statement of a call it prints what the
  * server says it read (rows, bytes, and granules where `system.query_log` has them), the reply's size and the
  * statement's time; it fails where an admitted call or its slowest statement is not under half of the deadline that
  * bounds it (the engine's 20 s statement and 60 s unit). */
object MeasureManifestRangeEvidence {
  import ClickHouseManifestRangeEvidence.*
  import ManifestRows.*
  import ReverseFixture.*

  private final case class Seen(id: String, kind: String, code: Option[String], summary: Option[String], reply: Int, millis: Double)
  private final class Meter(under: Wire) extends Wire {
    val seen = new ConcurrentLinkedQueue[Seen]
    def send(request: WireRequest): WireAnswer = {
      val started = System.nanoTime()
      val answer = under.send(request)
      val kind = request.query.collectFirst { case ("param_snapshot_kind_0", k) => k }.getOrElse("(engine)")
      seen.add(Seen(Engines.asked(request).getOrElse(""), kind, answer.exceptionCode, answer.summary, answer.body.length, (System.nanoTime() - started) / 1e6))
      answer
    }
    def mark: Int = seen.size
    def since(mark: Int): Vector[Seen] = seen.asScala.toVector.drop(mark)
  }
  private def load(): String = new String(java.nio.file.Files.readAllBytes(java.nio.file.Path.of("/proc/loadavg"))).split(' ').head
  private def field(summary: Option[String], name: String): Long =
    summary.flatMap(s => io.circe.parser.parse(s).toOption).flatMap(_.hcursor.get[String](name).toOption).flatMap(_.toLongOption).getOrElse(0L)

  private val Layers = 66
  private val Width = 1024
  private val StatementBound = 20.seconds
  private val UnitBound = 60.seconds

  def main(args: Array[String]): Unit = {
    require(args.isEmpty, "measure the range evidence reader's envelope")
    val db = new TestDatabase(OwnedServer.required)
    var failures = Vector.empty[String]
    try {
      val meter = new Meter(db.wire())
      val main = index("meter-ranges")
      Engines.over(db, Engines.Units, meter).evalTap(_.createTables(main.tables)).use { eng => IO.blocking {
        val local = new Store(eng, main)
        val life = local.create("session")
        val (token, pin) = local.install("session", life, "measured", Vector(InputChunk("id-0", "alpha 0", ControlledFixtures.provenance)))
        val prefix = local.read(view => ClickHouseManifestRangeEvidence.prefix(view, main, token))
        println(s"MEASURE range prefix=$prefix (${prefix.length} bytes) kind=$Range; binding probes: rule binding, then by exact key $Head, $Life, $Version, $Stage (one row each)")
        val template = local.read(view => view.get(Range, new Keys(main, view).range(token, 0)).get)
        def layer(n: Int): Unit = local.raw { view =>
          val keys = new Keys(main, view)
          (0 until Width).foreach { at =>
            val body = Bodies.parse(template).deepMerge(Json.obj("offered" -> s"layer-$n".asJson)).noSpaces
            view.put(template.copy(key = keys.range(token, at), body = body, columns = template.columns.copy(n1 = at.toLong, n2 = 1L)))
          }
        }
        /** One whole call: what it answered, and a line for it and for each statement of the reader. */
        def call(label: String, after: Option[RangePosition], request: PageRequest): (Boolean, Vector[String]) = {
          val mark = meter.mark
          val before = System.nanoTime()
          val host = load()
          val outcome = try {
            val page = local.read(ClickHouseManifestRangeEvidence.ranges(_, main, token, after, request, Production))
            s"admitted ranges=${page.ranges.size} end=${page.end}"
          } catch { case e: RetrievalError => s"refused ${e.code} ${e.reason.fold("")(_.id)}" }
          val total = (System.nanoTime() - before) / 1e6
          val statements = meter.since(mark)
          val reader = statements.filter(_.kind != "(engine)")
          val admitted = outcome.startsWith("admitted")
          if (admitted && (reader.exists(_.millis > StatementBound.toMillis / 2.0) || total > UnitBound.toMillis / 2.0))
            failures :+= s"$label: an admitted call is not under half of its deadline"
          (admitted, (f"MEASURE $label: $outcome call=$total%.1f ms load=$host statements(total)=${statements.size} reader=${reader.size} " +
            f"maxReply=${statements.map(_.reply).maxOption.getOrElse(0)} B slowest=${reader.map(_.millis).maxOption.getOrElse(0.0)}%.1f ms") +:
            reader.map(s => f"MEASURE   ${s.kind} id=${s.id} read_rows=${field(s.summary, "read_rows")} read_bytes=${field(s.summary, "read_bytes")} " +
              f"result_rows=${field(s.summary, "result_rows")} reply=${s.reply} B ${s.millis}%.1f ms code=${s.code.getOrElse("-")}"))
        }
        def show(label: String, after: Option[RangePosition], request: PageRequest): Unit = call(label, after, request)._2.foreach(println)
        layer(1)
        // The row and the byte caps of the page, one beyond: the first is refused before any statement.
        val full = PageRequest(MaxPageRows, MaxPageBytes)
        val need = local.read { view =>
          val k = new Keys(main, view)
          val binding = Vector(Head -> k.sourceKey("session"), Life -> k.sourceKey("session"), Version -> k.version(token), Stage -> k.stageAddress(token))
          (binding ++ (0 until Width).map(n => Range -> k.range(token, n))).map((kind, key) => ManifestWire.blockCharge(view.get(kind, key).get)).sum
        }
        println(s"MEASURE 1024 ranges: page reply charge $need B of ${MaxPageBytes} B")
        show("page at the row cap (1024)", None, full)
        show("one row beyond the cap (1025)", None, PageRequest(MaxPageRows + 1, MaxPageBytes))
        show("exact reply bytes", None, PageRequest(MaxPageRows, need))
        show("one reply byte less", None, PageRequest(MaxPageRows, need - 1))
        show("the end of the stage, after the last range", local.read(ranges(_, main, token, None, full)).next, full)
        // Older versions of the same keys: the statement reads them all under the prefix, whatever it returns.
        var last = 1
        var refused = false
        var previous = Vector.empty[String]
        while (!refused && last < Layers) {
          last += 1
          layer(last)
          val (admitted, lines) = call(s"layers=$last (${last * Width} row versions)", None, full)
          refused = !admitted
          if (refused) { println("MEASURE the last admitted call:"); previous.foreach(println); println("MEASURE the first refused call:"); lines.foreach(println) }
          else if (last % 8 == 0) println(lines.head)
          previous = lines
        }
        if (!refused) failures :+= s"no refusal within $Layers layers"
        // The last admitted layer, then the refusal, as whole calls with every statement.
        println(s"MEASURE physical bound: rows=${Production.physicalRows} bytes=${Production.physicalBytes}; layers planted=$last (${last * Width} row versions of ${Width} range keys)")
        // Granules of the primary key by the server's own plan, for the conditions every statement of a call puts on
        // `control` (kind and a key prefix), at the state the layers left.
        def granules(label: String, kind: String, at: String): Unit = {
          require(at.forall(c => c.isLetterOrDigit || "/-_".contains(c)))
          try {
            val plan = db.rows(s"EXPLAIN indexes = 1 SELECT key FROM control WHERE kind = '$kind' AND startsWith(key, '$at')").map(_.text("explain").trim)
            println(s"MEASURE granules $label: ${plan.filter(l => l.startsWith("Granules") || l.startsWith("Parts") || l.startsWith("Name") || l.startsWith("Condition")).mkString(" | ")}")
          } catch { case NonFatal(e) => println(s"MEASURE granules $label unavailable: ${e.getClass.getSimpleName} ${e.getMessage.take(200)}") }
        }
        granules("range prefix", Range, prefix)
        granules("head by its exact key", Head, local.read(view => new Keys(main, view).sourceKey("session")))
        println(s"MEASURE index_granularity=${db.rows("SELECT value FROM system.merge_tree_settings WHERE name = 'index_granularity'").headOption.map(_.text("value")).getOrElse("unknown")}")
      }}.unsafeRunSync()
    } finally db.close()
    if (failures.nonEmpty) { failures.foreach(f => println(s"MEASURE FAILED $f")); sys.exit(1) }
  }
}
