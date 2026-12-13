package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.ManifestArchiveInterfaces.*
import chronicle.api.*
import java.time.Clock
import java.util.UUID
import ponygirls.clickhouse.{Engines, Wire}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*

private[clickhouse] object ManifestArchiveClickHouseFixture {
  val options: SearchDoor.SharedIndex = SearchDoor.SharedIndex(ArchiveSearchPolicy.statementDeadlineMillis.millis, SearchDoor.Scan.Exact)
  def apply(config: Config)(work: ManifestArchiveClickHouseFixture => Unit): Unit =
    ClickHouseFixture(f => work(new ManifestArchiveClickHouseFixture(f, config, f.db.wire())))

}

private[clickhouse] final class ManifestArchiveClickHouseFixture(owned: ClickHouseFixture, config: Config, wire: Wire)
    extends ManifestArchiveStoreContract.Fixture {
  private val catalog = IndexProfileCatalog.current(config)
  private def open(): ClickHouseStorage = ClickHouseStorage.withHeadWrites(owned.over(_ => wire, Engines.Units), config,
    catalog, global, owned.limits, UnitSeam.none, None, () => ())
  private val native = open()
  native.start(ArchiveDeclaration.of(config, catalog), _ => ())
  private val units = native.searchUnits.get
  private val base = new ClickHouseStore(config, native, () => open())

  // The legacy adapter still advertises no Archive. All writes here go through the ordinary joined
  // Chronicle storage, including the actual publication switch which installs the pin and receipt.
  private def forwarding(storage: ClickHouseStorage): SessionArchive & SessionReads = new ForwardingArchive(storage) with SessionReads {
    override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = storage.publishWithPieces(claim, rows)
    def readSession(reader: String, id: UUID, view: Option[ContentView], budget: ReadBudget) = storage.readSession(reader, id, view, budget)
    def messages(reader: String, id: UUID, offset: Int, limit: Int, view: Option[ContentView], budget: ReadBudget) =
      storage.messages(reader, id, offset, limit, view, budget)
    def pageChunks(reader: String, id: UUID, offset: Int, limit: Int, view: Option[ContentView], budget: ReadBudget) =
      storage.pageChunks(reader, id, offset, limit, view, budget)
    def passages(reader: String, id: UUID, offset: Int, limit: Int, view: Option[ContentView]) = storage.passages(reader, id, offset, limit, view)
    def passageSpans(reader: String, id: UUID, passage: UUID, offset: Int, limit: Int, view: Option[ContentView]) =
      storage.passageSpans(reader, id, passage, offset, limit, view)
    def locateMessage(reader: String, id: UUID, view: ContentView, message: String) = storage.locateMessage(reader, id, view, message)
    def statuses(reader: String, offset: Int, limit: Int, budget: ReadBudget) = storage.statuses(reader, offset, limit, budget)
    def readMessageContext(reader: String, id: UUID, view: ContentView, anchor: Span, before: Int, after: Int, budget: ReadBudget) =
      storage.readMessageContext(reader, id, view, anchor, before, after, budget)
    def searchSessionMessages(reader: String, id: UUID, view: ContentView, literal: String, cursor: Option[String], limit: Int, budget: ReadBudget) =
      storage.searchSessionMessages(reader, id, view, literal, cursor, limit, budget)
  }
  val store: ContractStore = new ContractStore {
    export base.{archive as _, archiveIndex as _, opened as _, under as _, *}
    val archive: SessionArchive & SessionReads = forwarding(native)
    def opened(): SessionArchive = forwarding(open())
    def archiveIndex: ArchiveIndex = door
    def under(declared: Config): ContractStore = restart(declared).store
  }
  def restart(declared: Config): ManifestArchiveClickHouseFixture = new ManifestArchiveClickHouseFixture(owned, declared, wire)

  @volatile private var advance = 0L
  private val recorded = scala.collection.mutable.ArrayBuffer.empty[(RetrievalScope, ReadDeadline, Option[QualifyingIds])]
  private val fetchedIds = scala.collection.mutable.ArrayBuffer.empty[UUID]
  private val rankProbe = new ManifestArchiveStoreContract.RankProbe(() => ())
  private val observer = new ManifestArchiveClickHouseJoined.Observer {
    override def retrieval(scope: RetrievalScope, deadline: ReadDeadline, ids: Option[QualifyingIds]): Unit = {
      recorded += ((scope, deadline, ids)); ()
    }
    override def fetched(id: UUID): Unit = { fetchedIds += id; () }
  }
  private def ticker(): Long = System.nanoTime() + advance
  val joined: Joined = assembled(ManifestArchiveClickHouseFixture.options, ticker)
  val door = new ManifestArchiveDoor(joined, new ManifestArchiveClickHouseLookup(native, ticker).apply)
  // The explicitly shortened contract page uses its supplied clock advances, not the host's scheduling delay.
  // Native cuts still execute on the real server under the remaining duration the read passes them.
  def reader(settings: SearchDoor.SharedIndex): Joined = assembled(settings, () => advance)
  private def assembled(settings: SearchDoor.SharedIndex, time: () => Long): Joined =
    new ManifestArchiveClickHouseJoined(native, units, catalog.preferred, settings, Clock.systemUTC(), time, rankProbe.rank, observer)
  def observations: Vector[(RetrievalScope, ReadDeadline, Option[QualifyingIds])] = recorded.toVector
  def libraryRanks: Int = rankProbe.count
  def advanceReadClock(by: FiniteDuration): Unit = advance += by.toNanos
  def fetchedPieces: Vector[UUID] = fetchedIds.toVector

  def installed(corpus: ValueCorpus, id: UUID): (Incarnation, ManifestPin) = units.readSnapshot { (_, _, pieces, heads) =>
    val reads = if (corpus == ValueCorpus.Heads) heads else pieces
    val source = id.toString
    reads.incarnation(source) -> reads.manifestHead(source).get.pin
  }

  def replaceInstallWithoutReceipt(id: UUID): Unit = {
    val record = units.readSnapshot((_, _, pieces, _) => pieces.manifestRecords(None, 100).find(_.source == id.toString).get)
    val authority = Some(ManifestAuthority("archive-test", None))
    val version = s"${record.head.pin.version}.without-receipt"
    val expected = Some(record.head)
    val stage = units.write { (_, pieces, _) =>
      val description = pieces.beginDescription(DescriptionSpec(record.source, record.incarnation,
        DescriptionTarget.Install(version, expected, record.owners), UUID.randomUUID().toString,
        record.description.copy(attributes = Vector.empty), record.description.attributes.size))
      if (record.description.attributes.nonEmpty) pieces.appendDescription(description, 0, record.description.attributes)
      pieces.beginStage(StageSpec(record.source, record.incarnation, version, expected, authority.get, LexicalRule.id,
        record.mode, record.chunkCount, description, record.owners, record.admissionOwner, Some(record.head.pin), record.digest, None))(authority)
    }
    val progress = units.write((_, pieces, _) => pieces.stagePart(stage, StagePart.Carried(0, record.chunkCount, 0))(authority))
    val sealedStage = units.write((_, pieces, _) => pieces.sealStage(stage, progress, 0)(authority))
    require(sealedStage.sealedVersion)
    val installed = units.write((_, pieces, _) => pieces.installStage(stage)(authority))
    require(installed != record.head.pin)
  }

  /** Lookup overflow only: plant the exact native producer and live-head directory keys. Ordinary
    * contract setup, matching, publication and evidence never use these planted rows. */
  def lookupBackground(owner: String, identity: SourceIdentity, count: Int): Unit = {
    val batchSize = 128
    (0 until count).grouped(batchSize).foreach { batch => native.writing { view =>
      batch.foreach { _ =>
        val id = UUID.randomUUID()
        view.put(ProducerRow.row(owner, id, identity))
        view.put(SrcByRow.row(HeadDescription(owner, id, 1, 0, None, "")))
      }
    }}
  }
}
