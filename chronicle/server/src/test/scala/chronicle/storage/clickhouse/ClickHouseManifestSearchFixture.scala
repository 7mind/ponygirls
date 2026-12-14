package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseEngine, RecordingWire, Wire as EngineWire}
import scala.concurrent.duration.{Duration, DurationInt, FiniteDuration}

private[clickhouse] object ClickHouseManifestSearchFixture extends ManifestSearchAdapter(ClickHouseAdapter) {
  import ManifestSearchAdapter.{clock, contractDeadline}

  // The Archive part is the joined door that `Dark` assembles on its own storage, units, catalog and deployment, beside
  // its MCP reader; the plain adapter advertises none.
  override val parts: Set[StorePart] = ClickHouseAdapter.parts + StorePart.Archive
  override def lastPhase: Boolean = ClickHouseAdapter.lastPhase
  override def caseBound(own: Duration): Duration = ClickHouseAdapter.caseBound(own)
  override def form(config: Config): SpaceForm = SpaceForm.Piece
  // The rank deadline runs on the JVM's monotonic time over all statements of the rank, not on `clock`; an honest
  // lexical search here is 33 wire statements, its rank three of them (rule binding, floor, frame). Three times the
  // largest completed honest read of the cases that use it, rounded up to 5 s: 3 x 1768.3 ms. Measured on 14 December
  // (a probe, not committed), one published piece, under the contract deadline, one-minute host load in brackets:
  // 48 lexical searches 986.7 to 1158.1 ms (27.2 to 23.8) and 1021.2 to 1768.3 ms (30.5 to 40.2), the rank's frame
  // alone 670.7 to 1300.1 ms; 24 tag reads with an admitted budget and the value fetch 262.4 to 335.4 ms, admission
  // reached after 165.4 to 231.2 ms (40.2 to 37.7).
  override val shortIndexDeadline: FiniteDuration = 10.seconds

  override def store(config: Config)(run: ContractStore => Unit): Unit =
    ClickHouseFixture(fixture => run(new Dark(fixture, config)))

  private def dark(store: ContractStore): Dark = store.asInstanceOf[Dark]
  def units(store: ContractStore): ClickHouseSearchUnits = dark(store).storage.searchUnits.get
  def index(store: ContractStore, within: FiniteDuration): SearchIndex = dark(store).index(within, _ => ())
  def probeWithin(store: ContractStore, within: FiniteDuration)(run: (SearchIndex, () => List[String]) => Unit): Unit = {
    val fetches = scala.collection.mutable.ListBuffer.empty[String]
    run(dark(store).index(within, event => { fetches += event; () }), () => fetches.toList)
  }
  def measuredReader(store: ContractStore)(run: (SearchIndex, () => List[String], RecordingWire) => Unit): Unit = {
    val source = dark(store)
    val (reader, wire) = source.recorded()
    val fetches = scala.collection.mutable.ListBuffer.empty[String]
    val index = reader.manifestSearch(source.catalog.preferred, contractDeadline, clock, event => { fetches += event; () })
    run(index, () => fetches.toList, wire)
  }
  /** An index of the store's deployment whose statements pass through `wrap` of the database's wire. */
  def indexOver(store: ContractStore, within: FiniteDuration, wrap: EngineWire => EngineWire): SearchIndex = {
    val source = dark(store)
    source.over(wrap).manifestSearch(source.catalog.preferred, within, clock, _ => ())
  }
  def unpublishedNames(store: ContractStore, owner: String, identity: SourceIdentity, count: Int): Unit = {
    dark(store).storage.writing { view =>
      (0 until count).foreach { _ =>
        val id = UUID.randomUUID()
        view.put(SrcRow.row(StoredSource(id, owner, Wire.hash(id.toString), 1, UUID.randomUUID(), None, tombstone = false)))
        view.put(SrcByRow.row(HeadDescription(owner, id, 1, 0, None, "")))
        view.put(ProducerRow.row(owner, id, identity))
      }
    }
  }
  def publishWithLimit(store: ContractStore, taken: Claim, chunks: List[IndexedChunk], maximum: Int): Boolean =
    dark(store).storage.publishWithPieces(taken, ProblemsPublication.rows(TestPublications.from(taken, chunks)), maximum)

  private final class Dark(fixture: ClickHouseFixture, settings: Config) extends ContractStore {
    private val deployed = IndexProfileCatalog.current(settings)
    private def on(engine: ClickHouseEngine): ClickHouseStorage = ClickHouseStorage.withHeadWrites(engine, settings, deployed,
      global, fixture.limits, UnitSeam.none, None, () => ())
    private def open(): ClickHouseStorage = on(fixture.engine())
    def recorded(): (ClickHouseStorage, RecordingWire) = {
      val (engine, wire) = fixture.recorded()
      on(engine) -> wire
    }
    def over(wrap: EngineWire => EngineWire): ClickHouseStorage = on(fixture.over(wrap))
    val storage: ClickHouseStorage = open()
    private val base = new ClickHouseStore(settings, storage, () => open())
    storage.start(base.declaration(settings), _ => ())

    export base.{storage as _, archive as _, archiveIndex as _, opened as _, search as _, under as _, storePublication as _, form as _,
      share as _, revokeSharing as _, disable as _, enable as _, *}
    def form: SpaceForm = SpaceForm.Piece
    def share(owner: String, reader: String): Unit = ManifestSearchAdapter.share(this, owner, reader)
    def revokeSharing(owner: String, reader: String): Unit = ManifestSearchAdapter.revoke(this, owner, reader)
    def disable(user: String): Unit = ManifestSearchAdapter.enable(this, user, false)
    def enable(user: String): Unit = ManifestSearchAdapter.enable(this, user, true)
    def under(declared: Config): ContractStore = new Dark(fixture, declared)
    def search: SearchIndex = index(contractDeadline, _ => ())
    // Lazy: the joined reader needs the started storage's units. Its lookup and its ranks read this storage's snapshot.
    lazy val archiveIndex: ArchiveIndex = new ManifestArchiveDoor(
      new ManifestArchiveClickHouseJoined(storage, storage.searchUnits.get, deployed.preferred, ManifestArchiveClickHouseFixture.options, clock),
      new ManifestArchiveClickHouseLookup(storage).apply)
    def index(within: FiniteDuration, fetched: String => Unit): SearchIndex =
      storage.manifestSearch(deployed.preferred, within, clock, fetched)

    private def forwarding(native: ClickHouseStorage): SessionArchive & SessionReads = new ForwardingArchive(native) with SessionReads {
      def readSession(reader: String, id: UUID, view: Option[ContentView], budget: ReadBudget): SessionResult = native.readSession(reader, id, view, budget)
      def messages(reader: String, id: UUID, from: Int, limit: Int, view: Option[ContentView], budget: ReadBudget): MessagesResult =
        native.messages(reader, id, from, limit, view, budget)
      def pageChunks(reader: String, id: UUID, from: Int, limit: Int, view: Option[ContentView], budget: ReadBudget): ChunksResult =
        native.pageChunks(reader, id, from, limit, view, budget)
      export native.{locateMessage, passages, passageSpans}
      def statuses(reader: String, from: Int, limit: Int, budget: ReadBudget): StatusResult = native.statuses(reader, from, limit, budget)
      def readMessageContext(reader: String, id: UUID, view: ContentView, anchor: Span, before: Int, after: Int, budget: ReadBudget): MessageContextResult =
        native.readMessageContext(reader, id, view, anchor, before, after, budget)
      def searchSessionMessages(reader: String, id: UUID, view: ContentView, literal: String, cursor: Option[String], limit: Int,
          budget: ReadBudget): SessionMessageSearchResult = native.searchSessionMessages(reader, id, view, literal, cursor, limit, budget)
      override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = native.publishWithPieces(claim, rows)
    }
    val archive: SessionArchive & SessionReads = forwarding(storage)
    def opened(): SessionArchive = forwarding(open())
    def storePublication(claim: Claim, chunks: List[IndexedChunk]): Unit =
      Check(archive.publish(claim, chunks), "test", "dark publication did not install")
  }
}
