package chronicle.storage.clickhouse

import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.clickhouse.{Wire, WireAnswer, WireRequest}
import scala.jdk.CollectionConverters.*

private[clickhouse] object ClickHouseHeldRestorePreparationMeasurement {
  private final case class Sample(kind: String, rows: Long, bytes: Long, blockVersions: Int, blockBytes: Int)
  final class Meter(under: Wire) extends Wire {
    private val samples = new ConcurrentLinkedQueue[Sample]
    private var longest = 0L
    def send(request: WireRequest): WireAnswer = {
      val answer = under.send(request)
      val summary = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
      def counter(key: String): Long = summary.flatMap(c => c.get[Long](key).toOption.orElse(c.get[String](key).toOption.flatMap(_.toLongOption))).getOrElse(0L)
      val sql = ClickHouseFixture.text(request)
      val kind = if (sql.contains("/* held legacy lexical */")) "reverse lexical (empty)"
        else if (sql.contains("/* held legacy vector */")) "reverse vector (empty)"
        else if (sql.contains("/* held acknowledged stage */")) "acknowledged Batch keys + named stages"
        else if (sql.contains(" AS membership_ok")) "legacy forward (lineage + named stages)"
        else if (sql.contains(" AS pbits")) "legacy vectors (named stages)"
        else if (sql.contains("held_directory")) "lineage directory prefixes"
        else if (sql.contains("held_scope")) "Pub/PubTag + SrcBy (empty)"
        else ClickHouseFixture.named(request)
      val block = kind == "block"
      samples.add(Sample(kind, counter("read_rows"), counter("read_bytes"),
        if (block) request.body.count(_ == '\n'.toByte) else 0, if (block) request.body.length else 0))
      answer
    }
    def turn[A](work: => A): A = {
      val at = System.nanoTime()
      try work finally longest = longest.max(System.nanoTime() - at)
    }
    def report(elapsed: Long): Unit = {
      val seen = samples.iterator().asScala.toVector
      println(f"held restore envelope wall ${elapsed / 1e6}%.2f ms; longest call ${longest / 1e6}%.2f ms; " +
        s"${seen.size} statements, ${seen.map(_.rows).sum} physical rows, ${seen.map(_.bytes).sum} read bytes; " +
        s"${seen.count(_.blockVersions > 0)} naming blocks total ${seen.map(_.blockVersions).sum} versions/${seen.map(_.blockBytes.toLong).sum} bytes, " +
        s"peak ${seen.map(_.blockVersions).max} versions/${seen.map(_.blockBytes).max} bytes")
      seen.groupBy(_.kind).toVector.sortBy(_._1).foreach { (kind, group) =>
        println(s"  $kind: ${group.size} statements, ${group.map(_.rows).sum} rows/${group.map(_.bytes).sum} bytes, " +
          s"peak ${group.map(_.rows).max} rows/${group.map(_.bytes).max} bytes")
      }
    }
  }
}
