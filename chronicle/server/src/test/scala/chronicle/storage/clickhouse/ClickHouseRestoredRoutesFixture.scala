package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.util.UUID
import ponygirls.auth.IndexingChoice
import ponygirls.clickhouse.{Wire as NativeWire, WireAnswer, WireRequest}
import ponygirls.retrieval.RetrievalReads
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
    def indexing(on: Boolean): Unit = choice(earlier.world.storage, if (on) IndexingChoice.Enable else IndexingChoice.Disable)
  }

  def restore[A](work: Plant => A): A = ClickHouseFixture { f =>
    val w = world(f)
    val (_, claim) = w.root(2)
    w.units.write((_, pieces, _) => pieces.setAdmissionEnabled(Owner, true))
    choice(w.storage, IndexingChoice.Disable)
    val e = new Earlier(f, w)
    val prepared = e.seal(claim.sessionId)
    val receipt = new HeldRestoreSwitch(e.lane()).install(prepared)
    work(Plant(f, e, claim, prepared, receipt))
  }

  private final class Meter(under: NativeWire) extends NativeWire {
    private var samples = Vector.empty[(String, Long, Long, Double)]
    def drain(): Vector[(String, Long, Long, Double)] = synchronized { val found = samples; samples = Vector.empty; found }
    def send(request: WireRequest): WireAnswer = {
      val start = System.nanoTime()
      val answer = under.send(request)
      val elapsed = (System.nanoTime() - start) / 1e6
      val attrs = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
      def counter(key: String) = attrs.flatMap(c => c.get[Long](key).toOption.orElse(c.get[String](key).toOption.flatMap(_.toLongOption)))
      synchronized { samples :+= ((ClickHouseFixture.named(request), counter("read_rows").getOrElse(0L), counter("read_bytes").getOrElse(0L), elapsed)) }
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
      require(samples.exists(_._2 > 0L))
      println(s"Publication witness, ${installed.binding.count} pieces: ${samples.size} statements, ${samples.map(_._2).sum} physical rows/${samples.map(_._3).sum} bytes")
      samples.foreach { (kind, rows, bytes, millis) => println(f"  $kind: $rows rows/$bytes bytes in $millis%.2f ms") }
    }
  }
}

object ClickHouseRestoredServingMeasurement {
  def main(args: Array[String]): Unit = ClickHouseRestoredRoutesFixture.measurePublication()
}
