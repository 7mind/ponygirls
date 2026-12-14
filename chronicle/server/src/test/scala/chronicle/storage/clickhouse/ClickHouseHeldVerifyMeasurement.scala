package chronicle.storage.clickhouse

import chronicle.*
import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.clickhouse.{Planted, Wire as NativeWire, WireAnswer, WireRequest}
import scala.jdk.CollectionConverters.*
import scala.util.Try

/** Envelope measurement on owned ClickHouse, not a lane case. */
object ClickHouseHeldVerifyMeasurement {
  import ClickHouseHeldInstallFixture.{Earlier, world}
  import ClickHouseHeldVerifyFixture.*
  import ClickHousePiecesFillFixtures.{EnvelopePieces, World, choice}
  import ClickHouseSearchFillFixture.load
  import HeldSearchVerify.*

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
      val sql = ClickHouseFixture.text(request)
      val kind = if (sql.contains("held_seek")) "key-prefix seek"
        else if (sql.contains("/* held legacy lexical */")) "empty-prefix lexical"
        else if (sql.contains("/* held legacy vector */")) "empty-prefix vectors"
        else if (sql.contains("held_scope")) "empty-prefix scope"
        else ClickHouseFixture.named(request)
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
      val slowest = seen.maxByOption(_.elapsed)
      println(f"$name: ${elapsed / 1e6}%.2f ms at load $host→$load, ${seen.size}%d statements, " +
        s"${seen.map(_.rows).sum} physical rows/${seen.map(_.bytes).sum} bytes, " +
        f"slowest ${slowest.fold(0L)(_.elapsed) / 1e6}%.2f ms")
      seen.groupBy(_.kind).toVector.sortBy(_._1).foreach { (kind, group) =>
        println(s"  $kind: ${group.size} statements, ${group.map(_.rows).sum} rows/${group.map(_.bytes).sum} bytes, " +
          s"peak ${group.map(_.rows).max}/${group.map(_.bytes).max}, HTTP ${group.map(_.status).distinct.mkString("/")}")
      }
      require(!seen.exists(_.kind == "block"))
    }
  }

  private def heldBoundary(): Unit = ClickHouseFixture { f =>
    val w = world(f)
    val shape = w.carried()
    val e = new Earlier(f, w)
    choice(w.storage, ponygirls.auth.IndexingChoice.Disable)
    val receipt = new HeldRestoreSwitch(e.lane()).install(e.seal(shape.key.session))
    require(receipt.binding.count == EnvelopePieces)
    val meter = new Meter(f.db.wire())
    val on = e.handle(f.over(_ => meter))
    val catalog = IndexProfileCatalog.current(e.config)
    val raw = lane(on, catalog)
    val timed = new Lane {
      def read[A](step: Step)(work: Reading => A): A = {
        val at = System.nanoTime()
        try raw.read(step)(work) finally println(f"  verifier page $step ${ (System.nanoTime() - at) / 1e6 }%.2f ms")
      }
    }
    val before = state(f, w)
    val answer = measure("263 with ten carried", meter)(run(timed))
    require(answer == (false, Vector(named(shape.key.session, EnvelopePieces, Result.HeldResolvedPrefix),
      named(shape.key.session, EnvelopePieces, MissingPartition))))
    require(state(f, w) == before)
  }

  private def pieceRefusal(): Unit = ClickHouseFixture { f =>
    val w = world(f)
    val (key, _) = w.root(EnvelopePieces + 1)
    require(w.fill(key) == PiecesFill.Outcome.Installed)
    val meter = new Meter(f.db.wire())
    val raw = lane(f.storage(f.over(_ => meter), w.config), w.catalog)
    val before = state(f, w)
    val (clean, findings) = measure("264 ordinary pieces", meter)(run(raw))
    require(!clean && findings.nonEmpty && findings.forall { f =>
      f.address == Address.Publication(key.session.toString, None, None) && (f.result match {
        case Result.Unproved(Step.Header | Step.ManifestSeek, Failure.Domain("read-budget")) => true
        case _ => false
      })
    })
    require(state(f, w) == before)
  }

  private def sourceScan(versions: Int, refuse: Boolean): Unit = ClickHouseFixture { f =>
    // Deleted versions leave an empty logical inventory but the entire Tombstone prefix is still read.
    val log = new Planted(f.db)
    log.generated(ChronicleKinds.Tombstone.name, versions, deleted = true, body = "")
    val w = new World(f, f.engine(), new UnitGate)
    val meter = new Meter(f.db.wire())
    val raw = lane(f.storage(f.over(_ => meter), w.config), w.catalog)
    val observed = measure(s"empty tombstone seek with $versions physical versions", meter)(Try(raw.read(Step.SourceSeek)(_.sources(None))))
    require(if (refuse) observed.failed.toOption.exists { case e: DomainError => e.code == "read-budget"; case _ => false }
      else observed.toOption.contains(Nil))
  }

  def main(args: Array[String]): Unit = {
    heldBoundary()
    pieceRefusal()
    val rows = ClickHousePublicationPiecesRows.ScanRows.toInt
    sourceScan(rows - 1024, refuse = false)
    sourceScan(rows + 1, refuse = true)
  }
}
