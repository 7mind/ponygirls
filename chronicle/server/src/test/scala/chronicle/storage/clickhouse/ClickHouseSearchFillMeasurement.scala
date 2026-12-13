package chronicle.storage.clickhouse

import chronicle.{DomainError, GenerationRows, SearchFillWalk}
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.clickhouse.{Wire, WireAnswer, WireRequest}
import scala.collection.mutable.ArrayBuffer
import scala.jdk.CollectionConverters.*

/** An owned-server walk across both kinds and the stock page boundary, then a refusal on physical versions
  * that do not enlarge the logical page. Counts come from ClickHouse's HTTP summary, including granule reads. */
object ClickHouseSearchFillMeasurement {
  import ClickHousePiecesFillFixtures.World
  import ClickHouseSearchFillFixture.*
  import ChronicleKinds.{LSeg, Src, Tombstone}

  private final case class Scan(kind: String, status: Int, rows: Long, bytes: Long, reply: Int)
  private final class Meter(wire: Wire) extends Wire {
    private val scans = new ConcurrentLinkedQueue[Scan]
    def seen: Vector[Scan] = scans.iterator().asScala.toVector
    def send(request: WireRequest): WireAnswer = {
      val answer = wire.send(request)
      val text = ClickHouseFixture.text(request)
      val kind = if (text.contains("/* search-fill sources */")) "sources"
        else if (text.contains("/* search-fill lineage */")) "lineage" else ""
      if (kind.nonEmpty) {
        val parsed = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
        def count(key: String): Long = parsed.flatMap(c => c.get[Long](key).toOption.orElse(c.get[String](key).toOption.flatMap(_.toLongOption))).getOrElse(0L)
        scans.add(Scan(kind, answer.status, count("read_rows"), count("read_bytes"), answer.body.length))
      }
      answer
    }
  }

  def main(args: Array[String]): Unit = ClickHouseFixture { f =>
    val meter = new Meter(f.db.wire())
    val w = new World(f, f.over(_ => meter), new UnitGate)
    val (key, _) = w.root(2)
    val paddingIds = padding :+ new UUID(-1L, -1L)
    ended(w, paddingIds)
    val command = walk(w)
    val lines = ArrayBuffer.empty[String]
    val before = System.nanoTime()
    val initialLoad = load
    require(run(command, lines))
    val elapsed = (System.nanoTime() - before) / 1e6
    val sample = meter.seen
    require(w.seen(key).history.last.receipt.nonEmpty)
    val corpus = paddingIds.size + 1
    require(corpus > SearchFillWalk.PageSize)
    println(f"walk: $corpus%d identities (one two-piece publication), $elapsed%.2f ms at load $initialLoad%s to $load%s")
    val piece = GenerationRows.Kind.Piece.sql
    val prefixes = Map("sources" -> s"${Src.name}:'', ${Tombstone.name}:''", "lineage" -> s"${LSeg.name}:${LSeg.prefix(key.candidate, piece)}")
    sample.groupBy(_.kind).toList.sortBy(_._1).foreach { (kind, scans) =>
      val heaviest = scans.maxBy(_.rows)
      require(heaviest.rows > 0L && heaviest.bytes > 0L)
      println(s"walk $kind (${prefixes(kind)}): ${scans.size} statements, ${heaviest.rows} physical rows/${heaviest.bytes} bytes " +
        s"heaviest, ${scans.map(_.rows).sum} rows/${scans.map(_.bytes).sum} bytes total; max reply ${scans.map(_.reply).max}")
    }

    // Exactly one more deletion version than the statement's physical row ceiling. They are valid exclusive key
    // coordinates but none is a live or tombstoned source at the snapshot. No production-sized corpus is planted.
    val over = Math.toIntExact(ClickHouseSearchFillRows.ScanRows) + 1
    w.storage.writing { view =>
      (0 until over).foreach(i => view.delete(Tombstone.name, Tombstone.key(new UUID(1L, i.toLong))))
    }
    val at = slots(f)
    val held = w.seen(key)
    val refusal = try { run(command, lines); None } catch { case e: DomainError => Some(e.code) }
    require(refusal.contains("read-budget") && slots(f) == at && w.seen(key) == held)
    println(s"walk refusal: $over deleted versions plus original corpus, $refusal; ${meter.seen.drop(sample.size)}; unchanged native head and receipt")
  }
}
