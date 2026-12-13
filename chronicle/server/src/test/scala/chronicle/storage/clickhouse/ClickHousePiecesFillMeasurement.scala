package chronicle.storage.clickhouse

import chronicle.{GenerationRows, PiecesFill}
import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.clickhouse.{Wire, WireAnswer, WireRequest}
import scala.jdk.CollectionConverters.*

/** One non-production envelope on the owned server, using the same ordinary lineage and independent proof as the suite. */
object ClickHousePiecesFillMeasurement {
  import ClickHousePiecesFillFixtures.*

  private final case class Sample(request: WireRequest, rows: Long, bytes: Long, reply: Int)
  private final class Meter(wire: Wire) extends Wire {
    private val samples = new ConcurrentLinkedQueue[Sample]
    def drain(): Vector[Sample] = Iterator.continually(Option(samples.poll())).takeWhile(_.nonEmpty).flatten.toVector
    def send(request: WireRequest): WireAnswer = {
      val answer = wire.send(request)
      val summary = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
      def counter(key: String): Long = summary.flatMap(c => c.get[Long](key).toOption.orElse(c.get[String](key).toOption.flatMap(_.toLongOption))).getOrElse(0L)
      samples.add(Sample(request, counter("read_rows"), counter("read_bytes"), answer.body.length))
      answer
    }
  }

  def main(args: Array[String]): Unit = ClickHouseFixture { f =>
    val meter = new Meter(f.db.wire())
    val w = new World(f, f.over(_ => meter), new UnitGate)
    val load = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    val shape = w.carried()
    val key = shape.key
    meter.drain()
    var finishMillis = 0.0
    var finishSamples = Vector.empty[Sample]
    var pages = Vector.empty[Sample]
    val start = System.nanoTime()
    val lane = new Borrow(w.lane(key)) {
      override def finish[A](work: PiecesFill.Scope => A): A = {
        pages = meter.drain()
        val at = System.nanoTime()
        val result = super.finish(work)
        finishMillis = (System.nanoTime() - at) / 1e6
        finishSamples = meter.drain()
        result
      }
    }
    // Use the fixture's admitted count on the exact envelope; the suite proves the one-over omission separately.
    require(PiecesFill.run(key.session, lane, EnvelopePieces) == PiecesFill.Outcome.Installed)
    val totalMillis = (System.nanoTime() - start) / 1e6
    proveShape(w, shape)
    val payload = pages.filter(s => ClickHouseFixture.text(s.request).contains("AS membership_ok"))
    val vectors = pages.filter(s => ClickHouseFixture.text(s.request).contains("AS pbits"))
    require(payload.nonEmpty && vectors.nonEmpty)
    def report(label: String, scans: Vector[Sample]): Unit = {
      val heaviest = scans.maxBy(_.bytes)
      require(heaviest.rows > 0 && heaviest.bytes > 0, s"missing physical counters for $label")
      val windows = scans.map { sample =>
        val params = sample.request.query.toMap
        params.get("param_fo").zip(params.get("param_uo")).mkString
      }.distinct
      println(s"$label: ${scans.size} statements, ordinal windows ${windows.mkString(",")}; heaviest statement ${heaviest.rows} physical rows, " +
        s"${heaviest.bytes} read bytes, ${heaviest.reply} reply bytes; total ${scans.map(_.rows).sum} rows/${scans.map(_.bytes).sum} bytes")
    }
    val commits = finishSamples.filter(s => ClickHouseFixture.named(s.request) == "block")
    require(commits.size == 1)
    val block = commits.head.request.body
    val versions = new String(block, java.nio.charset.StandardCharsets.UTF_8).linesIterator.size
    require(versions == FinishRows)
    val piece = GenerationRows.Kind.Piece.sql
    val directory = Seq(ChronicleKinds.Batch, ChronicleKinds.LSeg).map(kind => s"${kind.name}:${kind.prefix(shape.lineageRoot, piece)}")
    println(s"physical prefixes: ${directory.mkString(", ")}; staged key ($Owner, ${key.session}, recorded stage, ordinal window)")
    report("native piece payload incl. membership proof", payload)
    report("native piece vector bits", vectors)
    println(f"$EnvelopePieces%d slots: total $totalMillis%.2f ms; finish $finishMillis%.2f ms, $versions%d control versions (with header), ${block.length}%d request bytes, load $load%s")
  }
}
