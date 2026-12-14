package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.util.UUID
import ponygirls.auth.IndexingChoice
import ponygirls.clickhouse.{Wire as NativeWire, WireAnswer, WireRequest}
import ponygirls.retrieval.{RetrievalReads, StageProgress, StageToken}
import scala.collection.mutable.ArrayBuffer

private[clickhouse] object ClickHouseRestoredRoutesFixture {
  import ClickHouseHeldInstallFixture.{Earlier, world}
  import ClickHousePiecesFillFixtures.{Owner, choice}
  import ManifestSearchAdapter.{clock, contractDeadline}

  val filter = SearchFilter(None, None, None, None, Nil)
  val marker = "synthetic"
  def coded[A](read: => A): Either[String, A] = try Right(read) catch { case e: DomainError => Left(e.code) }
  def timed[A](name: String)(run: => A): A = {
    def load = ClickHouseSearchFillFixture.load
    val before = load
    val start = System.nanoTime()
    try run finally println(f"ClickHouse restored serving $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $before -> $load")
  }

  final class Deployment(val storage: ClickHouseStorage, val profile: IndexProfile, beforeFence: () => Unit = () => ()) {
    val units = new ClickHouseSearchUnits(storage, profile, beforeFence)
    val bodies = ArrayBuffer.empty[UUID]
    val fetches = ArrayBuffer.empty[String]
    val search: SearchIndex = new ClickHouseManifestSearch(storage, units, profile, new ClickHouseEmbeddingStanding(storage, profile).on,
      contractDeadline, clock, event => { fetches += event; () })
    val joined = new ManifestArchiveClickHouseJoined(storage, units, profile, SearchDoor.SharedIndex(contractDeadline, SearchDoor.Scan.Exact),
      clock, () => System.nanoTime(), ManifestArchiveRanks.rank, new ManifestArchiveClickHouseJoined.Observer {
        override def fetched(id: UUID): Unit = { bodies += id; () }
      })
    val archive = new ManifestArchiveDoor(joined, new ManifestArchiveClickHouseLookup(storage).apply)
    def index[A](read: RetrievalReads => A): A = units.readSnapshot((_, _, pieces, _) => read(pieces))
  }

  final case class Plant(fixture: ClickHouseFixture, earlier: Earlier, claim: Claim, prepared: HeldRestorePreparation.Outcome.Prepared,
      receipt: HeldRestoreJournal.Receipt) {
    def id: UUID = claim.sessionId
    def view: ContentView = earlier.world.storage.session(Owner, id).view
    def active: Deployment = new Deployment(earlier.storage, earlier.deployed)
    def original: Deployment = new Deployment(earlier.world.storage, earlier.world.catalog.preferred)
    def observed(meter: Meter): Deployment = new Deployment(earlier.handle(fixture.over(_ => meter)), earlier.deployed)
    def indexing(on: Boolean): Unit = choice(earlier.world.storage, if (on) IndexingChoice.Enable else IndexingChoice.Disable)
  }

  def restore[A](work: Plant => A): A = ClickHouseFixture { f =>
    val w = world(f)
    val (_, claim) = w.root(2)
    work(install(f, w, claim))
  }

  def install(f: ClickHouseFixture, w: ClickHousePiecesFillFixtures.World, claim: Claim): Plant = {
    w.units.write((_, pieces, _) => pieces.setAdmissionEnabled(Owner, true))
    choice(w.storage, IndexingChoice.Disable)
    val earlier = new Earlier(f, w)
    val prepared = earlier.seal(claim.sessionId)
    val receipt = new HeldRestoreSwitch(earlier.lane()).install(prepared)
    Plant(f, earlier, claim, prepared, receipt)
  }

  def terminal(t: Plant, row: HeldRestoreJournal.Row): HeldRestoreJournal.Row = {
    val at = ClickHouseHeldRestoreRows.entry(t.id, UUID.randomUUID(), row)
    t.earlier.storage.writing(_.put(at))
    t.earlier.row(t.id).get
  }

  def anchor(t: Plant, stage: StageToken): Option[StageToken] = {
    t.earlier.storage.writing(_.put(ClickHouseHeldRestoreRows.anchorEntry(t.id, stage)))
    t.earlier.storage.reading(v => ClickHouseHeldRestoreJournal.read(v, t.id).anchor(stage.incarnation, stage.version))
  }

  def rebound(row: HeldRestoreJournal.Row, binding: HeldPiecesProof.Binding): HeldRestoreJournal.Row = {
    val seal = HeldPiecesWork.seal(binding, HeldPiecesWork.Row(
      HeldPiecesJournal.Cursor(binding.source.session, row.seal.attempt, 0L, HeldPiecesJournal.Phase.Seal),
      binding.source.generation, "", 0L, StageProgress(binding.count, row.seal.request.held.contentDigest),
      row.seal.pairs, "", 0, true, None))
    val wanted = row.receipt.get
    val changed = row.copy(seal = seal, effective = seal.request.copy(target = seal.request.target.copy(replaces = row.effective.target.replaces)))
    changed.copy(receipt = Some(changed.installed(wanted.life, wanted.head)))
  }

  final case class NativePosting(owner: String, source: UUID, stage: String, slot: Int) {
    require(ClickHouseTransferSources.stageName(stage) && slot >= 0)
    private def text(raw: String): String = s"unhex('${java.util.HexFormat.of().formatHex(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8))}')"
    private def key: String = s"namespace=${text(owner)} AND source=${text(source.toString)} AND stage=${text(stage)} AND ordinal=$slot"
    def read(f: ClickHouseFixture): Option[Chunk] = f.db.rows(s"SELECT value FROM ${ChronicleTables.Pieces.name} WHERE $key LIMIT 2") match {
      case Vector(row) => Some(chronicle.Wire.decode(Chunk.codecJson, chronicle.Wire.parse(row.text("value"))))
      case Vector() => None
      case _ => throw new AssertionError("duplicate fixture posting")
    }
    def delete(f: ClickHouseFixture): Unit =
      f.db.command(s"ALTER TABLE ${ChronicleTables.Pieces.name} DELETE WHERE $key SETTINGS mutations_sync=2")
    def replace(f: ClickHouseFixture, chunk: Chunk): Unit =
      f.db.command(s"ALTER TABLE ${ChronicleTables.Pieces.name} UPDATE value=${text(chronicle.Wire.encode(Chunk.codecJson, chunk).noSpaces)} WHERE $key SETTINGS mutations_sync=2")
  }

  /** One statement as the wire carried it. `metered` marks the statements of the payload reader's own meter
    * (`ClickHouseManifestPayload.Work`, the request's shared budget of 64): they carry its physical limits. */
  final case class Sample(kind: String, rows: Long, bytes: Long, millis: Double, metered: Boolean)

  final class Meter(under: NativeWire) extends NativeWire {
    private var samples = Vector.empty[Sample]
    def drain(): Vector[Sample] = synchronized { val found = samples; samples = Vector.empty; found }
    /** What `read` sent, without a report of its own. */
    def taken[A](read: => A): (A, Vector[Sample]) = { drain(); val result = read; (result, drain()) }
    def summary(all: Vector[Sample]): String =
      s"${all.count(_.metered)} metered of ${all.size} statements, ${all.map(_.rows).sum} physical rows/${all.map(_.bytes).sum} bytes, " +
        f"slowest ${all.map(_.millis).maxOption.getOrElse(0.0)}%.2f ms"
    def measure[A](name: String)(read: => A): A = {
      drain()
      timed(name) { try read finally println(s"$name: ${summary(drain())}") }
    }
    def send(request: WireRequest): WireAnswer = {
      val start = System.nanoTime()
      val answer = under.send(request)
      val elapsed = (System.nanoTime() - start) / 1e6
      val attrs = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
      def counter(key: String) = attrs.flatMap(c => c.get[Long](key).toOption.orElse(c.get[String](key).toOption.flatMap(_.toLongOption)))
      val metered = ClickHouseFixture.text(request).contains(ClickHouseManifestPayload.Settings)
      synchronized { samples :+= Sample(ClickHouseFixture.named(request), counter("read_rows").getOrElse(0L), counter("read_bytes").getOrElse(0L), elapsed, metered) }
      answer
    }
  }

  def measurePublication(): Unit = ClickHouseFixture { f =>
    val w = world(f)
    val shape = w.carried()
    val e = new Earlier(f, w)
    val prepared = e.seal(shape.key.session)
    val installed = new HeldRestoreSwitch(e.lane()).install(prepared)
    val meter = new Meter(f.db.wire())
    val handle = e.handle(f.over(_ => meter))
    val units = new ClickHouseSearchUnits(handle, e.deployed)
    units.readSnapshot { (view, _, _, _) =>
      meter.drain()
      val live = timed("one native publication witness") { ClickHouseHeldInstallRead.publication(view, handle, shape.key.session).get }
      require(live.binds(installed.binding))
      val samples = meter.drain()
      require(samples.exists(_.rows > 0L))
      println(s"Publication witness, ${installed.binding.count} pieces: ${samples.size} statements, ${samples.map(_.rows).sum} physical rows/${samples.map(_.bytes).sum} bytes")
      samples.foreach(s => println(f"  ${s.kind}: ${s.rows} rows/${s.bytes} bytes in ${s.millis}%.2f ms"))
    }
  }
}
