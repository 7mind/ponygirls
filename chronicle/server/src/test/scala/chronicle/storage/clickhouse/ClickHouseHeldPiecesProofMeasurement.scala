package chronicle.storage.clickhouse

import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.clickhouse.{Wire, WireAnswer, WireRequest}
import scala.jdk.CollectionConverters.*

private[clickhouse] object ClickHouseHeldPiecesProofMeasurement {
  private final case class Sample(kind: String, rows: Long, bytes: Long, reply: Int, nanos: Long)
  final class Meter(under: Wire) extends Wire {
    private val samples = new ConcurrentLinkedQueue[Sample]
    def clear(): Unit = samples.clear()
    def send(request: WireRequest): WireAnswer = {
      val at = System.nanoTime()
      val answer = under.send(request)
      val summary = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
      def counter(key: String): Long = summary.flatMap(c => c.get[Long](key).toOption.orElse(c.get[String](key).toOption.flatMap(_.toLongOption))).getOrElse(0L)
      val sql = ClickHouseFixture.text(request)
      val kind = if (sql.contains("/* held legacy lexical */")) "reverse lexical (empty prefix)"
        else if (sql.contains("/* held legacy vector */")) "reverse vector (empty prefix)"
        else if (sql.contains("/* held acknowledged stage */")) "acknowledged named stages"
        else if (sql.contains(" AS membership_ok")) "native forward pieces and directory"
        else if (sql.contains(" AS pbits")) "native forward vectors"
        else if (sql.contains("held_directory")) "directory prefixes"
        else if (sql.contains("held_scope")) "legacy Pub/PubTag + SrcBy (empty prefixes)"
        else ClickHouseFixture.named(request)
      samples.add(Sample(kind, counter("read_rows"), counter("read_bytes"), answer.body.length, System.nanoTime() - at))
      answer
    }
    def report(elapsed: Long): Unit = {
      val seen = samples.iterator().asScala.toVector
      println(f"held envelope wall ${elapsed / 1e6}%.2f ms; ${seen.size}%d statements, ${seen.map(_.rows).sum}%d physical rows, " +
        s"${seen.map(_.bytes).sum} read bytes, ${seen.map(_.reply.toLong).sum} reply bytes")
      val selected = seen.groupBy(_.kind)
      require(selected.keys.count(_.startsWith("reverse ")) == 2)
      selected.toVector.sortBy(_._1).foreach { (kind, group) =>
        println(f"  $kind: ${group.size}%d statements, ${group.map(_.rows).sum}%d rows, ${group.map(_.bytes).sum}%d bytes, " +
          f"peak ${group.map(_.rows).max}%d rows/${group.map(_.bytes).max}%d bytes, ${group.map(_.nanos).sum / 1e6}%.2f ms")
      }
    }
  }
}
