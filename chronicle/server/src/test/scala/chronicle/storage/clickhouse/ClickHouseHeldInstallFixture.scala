package chronicle.storage.clickhouse

import chronicle.*
import chronicle.HeldRestorePreparation.Outcome
import java.util.UUID
import ponygirls.clickhouse.ClickHouseEngine
import ponygirls.retrieval.StageToken

private[clickhouse] object ClickHouseHeldInstallFixture {
  import ClickHousePiecesFillFixtures.{Owner, World}

  final class Earlier(val fixture: ClickHouseFixture, val world: World) {
    val config = world.config.copy(embedding = world.config.embedding.copy(model = "restore deployment"))
    val deployed = IndexProfileCatalog.current(config).preferred
    world.storage.registerProfiles(List(deployed))
    val storage = handle(fixture.engine())
    val units = new ClickHouseSearchUnits(storage, deployed)
    def handle(engine: ClickHouseEngine, seam: UnitSeam = UnitSeam.none): ClickHouseStorage = fixture.storage(engine, config, fixture.limits, seam)
    def lane(on: ClickHouseStorage = storage): ClickHouseHeldRestoreSwitch =
      new ClickHouseHeldRestoreSwitch(on, new ClickHouseSearchUnits(on, deployed), deployed)
    def seal(id: UUID, on: ClickHouseHeldRestoreSwitch = lane()): Outcome.Prepared = {
      var result = on.preparation.open(id)
      var left = 40
      while (result.isInstanceOf[Outcome.More] && left > 0) {
        result = on.preparation.advance(result.asInstanceOf[Outcome.More].cursor, 128)
        left -= 1
      }
      result match {
        case p: Outcome.Prepared => p
        case other => throw new AssertionError(s"expected a sealed handoff, got $other")
      }
    }
    def row(id: UUID) = storage.reading(v => ClickHouseHeldRestoreJournal.read(v, id).current)
    def point(id: UUID) = units.readSnapshot((_, _, ix, _) => PiecesSwitch.point(ix, id.toString))
    def status(t: StageToken) = units.readSnapshot((_, _, ix, _) => ix.stageStatus(t))
  }

  def world(f: ClickHouseFixture): World = new World(f, f.engine(), new UnitGate)

  final class Succession(f: ClickHouseFixture) {
    val w = world(f)
    val root = w.request(1, None, 0, "held predecessor")
    val first = w.claim(root)
    require(w.storage.publishProblems(first, new SyntheticRows(first, 1, 1, w.config.embedding.dimensions)))
    val old = w.key(first.sessionId)
    val e = new Earlier(f, w)
    val handoff = e.seal(old.session)
    val receipt = new HeldRestoreSwitch(e.lane()).install(handoff)
    def next(previous: Claim, count: Int, title: String): (Claim, ProblemRows) = {
      val c = w.claim(w.request(count, Some(root.source), previous.revision, title))
      c -> new SyntheticRows(c, 1, count, w.config.embedding.dimensions)
    }
    def job(claim: Claim): chronicle.api.JobState = w.storage.reading { view =>
      val kind = ChronicleKinds.Job
      JobRows.value(kind, view.get(kind.name, kind.key(claim.jobId)).get.body).state
    }
    def candidate(claim: Claim): PiecesPreparationJournal.Key = w.storage.reading { view =>
      val s = SGenRow.value(view.get(ChronicleKinds.SGen.name, SGenRow.key(claim.jobId, claim.runId)).get)
      PiecesPreparationJournal.Key(claim.sessionId, s.generation)
    }
    def ordinary(claim: Claim, rows: ProblemRows, limit: Int, on: ClickHouseStorage = w.storage): Boolean = {
      val units = w.search(on)
      val prep = new ClickHousePiecesPreparation(on, units, w.catalog)
      new ClickHousePiecesSwitch(on, units).publish(claim, rows)(prep.prepare(claim, _, limit))
    }
  }
}

/** Owned-server envelope, deliberately outside the test lanes. */
object ClickHouseHeldInstallMeasurement {
  import ClickHouseHeldInstallFixture.*
  import ClickHousePiecesFillFixtures.{EnvelopePieces, choice}
  import chronicle.HeldRestorePreparation.Outcome
  import ponygirls.auth.IndexingChoice
  import ponygirls.clickhouse.{Wire as NativeWire, WireAnswer, WireRequest, WriteView}
  import scala.jdk.CollectionConverters.*

  private final case class Sample(kind: String, rows: Long, bytes: Long, versions: Int, blockBytes: Int, millis: Double, deadline: Double)
  private final class Meter(under: NativeWire) extends NativeWire {
    private val samples = new java.util.concurrent.ConcurrentLinkedQueue[Sample]
    def drain(): Vector[Sample] = Iterator.continually(Option(samples.poll())).takeWhile(_.nonEmpty).flatten.toVector
    def send(request: WireRequest): WireAnswer = {
      val start = System.nanoTime()
      val answer = under.send(request)
      val elapsed = (System.nanoTime() - start) / 1e6
      val attrs = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
      def counter(key: String) = attrs.flatMap(c => c.get[Long](key).toOption.orElse(c.get[String](key).toOption.flatMap(_.toLongOption))).getOrElse(0L)
      val kind = ClickHouseFixture.named(request)
      val block = kind == "block"
      val client = request.within.toNanos / 1e6
      val server = request.query.toMap.get("max_execution_time").flatMap(_.toDoubleOption).filter(_ > 0).fold(client)(_ * 1000)
      samples.add(Sample(kind, counter("read_rows"), counter("read_bytes"), if (block) request.body.count(_ == '\n'.toByte) else 0,
        if (block) request.body.length else 0, elapsed, client.min(server)))
      answer
    }
  }
  private def load = ClickHouseSearchFillFixture.load
  private def report(name: String, start: Long, host: String, all: Vector[Sample]): Unit = {
    val blocks = all.filter(_.versions > 0)
    val slowest = all.maxBy(_.millis)
    val closest = all.maxBy(x => x.millis / x.deadline)
    println(f"$name: ${(System.nanoTime() - start) / 1e6}%.2f ms, load $host→$load; ${all.size} statements, ${all.map(_.rows).sum} physical rows/${all.map(_.bytes).sum} bytes; " +
      s"${blocks.size} blocks, ${blocks.map(_.versions).sum} versions including headers/${blocks.map(_.blockBytes.toLong).sum} encoded bytes, " +
      s"peak ${blocks.map(_.versions).maxOption.getOrElse(0)} versions/${blocks.map(_.blockBytes).maxOption.getOrElse(0)} bytes; " +
      f"slowest ${slowest.kind}: ${slowest.millis}%.2f/${slowest.deadline}%.2f ms, closest ${closest.kind}: ${closest.millis}%.2f/${closest.deadline}%.2f ms")
    all.groupBy(_.kind).toVector.sortBy(_._1).foreach { (kind, group) =>
      println(s"  $kind: ${group.size} statements, ${group.map(_.rows).sum} rows/${group.map(_.bytes).sum} bytes")
    }
  }

  private def throughInstall(): Unit = ClickHouseFixture { f =>
    val w = world(f)
    val root = w.request(12, None, 0, "first revision")
    val a = w.claim(root)
    val inherited = 10
    require(w.storage.publishProblems(a, new PiecesCarryFixture.Rows(a, None, 12, Vector(0, inherited), Vector(0 until 12),
      List(0.125, -0.5, 0.875123456), PiecesCarryFixture.Horizon, faithful = true)))
    val b = w.claim(w.request(EnvelopePieces, Some(root.source), a.revision, "published revision"))
    val rows = new PiecesCarryFixture.Rows(b, w.storage.publicationParent(b), EnvelopePieces, Vector(0, EnvelopePieces - 2),
      Vector(inherited until EnvelopePieces), List(-0.75, 0.0625, 1.0), PiecesCarryFixture.Horizon, faithful = true)
    val labelled = new ProblemRows {
      export rows.{parent, passages}
      def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit =
        rows.pieces(from, stored)((step, ps) => write(step, ps.map(p => p.copy(chunk = p.chunk.copy(tags = p.chunk.tags :+ f"slot-${p.ordinal}%03d")))))
    }
    require(w.storage.publishProblems(b, labelled))
    choice(w.storage, IndexingChoice.Disable)
    val e = new Earlier(f, w)
    val meter = new Meter(f.db.wire())
    val lane = e.lane(e.handle(f.over(_ => meter)))
    meter.drain()
    var longest = 0L
    def turn[A](work: => A): A = {
      val tick = System.nanoTime()
      try work finally longest = longest.max(System.nanoTime() - tick)
    }
    val start = System.nanoTime(); val host = load
    var result = turn(lane.preparation.open(b.sessionId))
    var remaining = 40
    while (result.isInstanceOf[Outcome.More] && remaining > 0) {
      val cursor = result.asInstanceOf[Outcome.More].cursor
      result = turn(lane.preparation.advance(cursor, 128)); remaining -= 1
    }
    val sealedStage = result.asInstanceOf[Outcome.Prepared]
    val preparation = meter.drain()
    val since = System.nanoTime(); val before = load
    val receipt = turn(new HeldRestoreSwitch(lane).install(sealedStage))
    val installed = meter.drain()
    report("carried install only", since, before, installed)
    report("carried shape through install", start, host, preparation ++ installed)
    println(f"longest successful call (including readback) ${longest / 1e6}%.2f ms")
    require(receipt.binding.count == EnvelopePieces && receipt.binding.source.revisionBinding == b.revisionBinding.id)
    e.units.readSnapshot { (_, _, ix, _) =>
      val page = ix.publishedVectors(b.sessionId.toString, receipt.head.pin, 0, EnvelopePieces, ponygirls.retrieval.ReadDeadline.StoreDefault)(
        new ponygirls.retrieval.HeldProof {
          def verify(access: ponygirls.retrieval.HeldAccess): Boolean = access match {
            case ponygirls.retrieval.HeldAccess.Export(h) => h.pin == receipt.head.pin && h.incarnation == receipt.life && h.contentDigest == receipt.content.digest
            case _ => false
          }
        })
      require(page.pieces.size == EnvelopePieces)
      page.pieces.zipWithIndex.foreach { (p, slot) =>
        val origin = if (slot < inherited) a else b
        val values = if (slot < inherited) List(0.125, -0.5, 0.875123456) else List(-0.75, 0.0625, 1.0)
        require(p.slot == slot && p.chunkId == ProblemPassages.pieceId(origin.runId, slot.toLong).toString && p.components == values.map(_.toFloat.toDouble))
      }
    }
  }

  private def ceiling(): Unit = ClickHouseFixture { f =>
    val w = world(f)
    val (tooMany, _) = w.root(EnvelopePieces + 1)
    val e = new Earlier(f, w)
    val meter = new Meter(f.db.wire())
    val lane = e.lane(e.handle(f.over(_ => meter)))
    meter.drain()
    val refuseStart = System.nanoTime(); val refuseLoad = load
    val failure = scala.util.Try(lane.preparation.open(tooMany.session)).failed.get.asInstanceOf[DomainError]
    val refused = meter.drain()
    require(failure.code == "read-budget" && refused.forall(_.versions == 0))
    report("one over the upstream proof limit", refuseStart, refuseLoad, refused)
  }

  private def omission(): Unit = ClickHouseFixture { f =>
    val s = new Succession(f)
    val meter = new Meter(f.db.wire())
    var switched = false
    var start = 0L
    var host = ""
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteView => A): WriteView => A = {
        if (name == Units.PublishSwitch) { meter.drain(); start = System.nanoTime(); host = load }
        work
      }
      def left(name: String): Unit = if (name == Units.PublishSwitch) {
        report("authenticated omission switch", start, host, meter.drain())
        switched = true
      }
    }
    val (claim, rows) = s.next(s.first, 2, "count omission")
    require(s.ordinary(claim, rows, 1, f.storage(f.over(_ => meter), s.w.config, f.limits, seam)) && switched)
    require(s.w.seen(s.w.key(claim.sessionId)).history.last.receipt.exists(_.isInstanceOf[PiecesPreparationJournal.Receipt.NotIndexed]))
  }

  def main(args: Array[String]): Unit = { throughInstall(); ceiling(); omission() }
}
