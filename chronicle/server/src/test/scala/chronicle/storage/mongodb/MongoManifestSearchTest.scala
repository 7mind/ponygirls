package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.util.UUID
import ponygirls.mongodb.{Doc, Stored}
import scala.concurrent.duration.FiniteDuration

final class MongoManifestSearchTest extends SearchIndexContract(MongoJoinedCapabilityAdapter.ManifestReader) {
  // The contract's case "a scope names at most 1,000 sessions the reader may read" ingests 1,000 sessions on eight
  // threads. On this store it completed in 27.0 s (the lane of 14 Dec 2026) and in 22.8 s, 26.6 s and 23.2 s (15 Dec,
  // host load 30 to 45), and the default 30 s cut it off twice at a host load of 50 to 57. The other 54 cases
  // complete within 9 s. The bound is three times the largest completed time, rounded up to 15 s.
  override val munitTimeout = FiniteDuration(90, java.util.concurrent.TimeUnit.SECONDS)
  test("a substituted chunk at the right slot and pin refuses before payload fetch") { MongoFixture { fixture =>
    import PiecesPreparationContract.{Owner, claim, request, rows}
    val config = Fixtures.config()
    val f = new MongoPiecesFixture.Case(fixture, config, IndexProfileCatalog.current(config))
    val id = f.archive.ingest(Owner, request(1, None, 0)).sessionId
    val current = claim(f, config)
    assert(f.archive.publishProblems(current, rows(current, 0, List(1.0, 0.0, 0.0))))
    val view = f.archive.session(Owner, id).view
    val fetched = scala.collection.mutable.ListBuffer.empty[String]
    val index = f.competing.manifestSearch(ManifestSearchAdapter.contractDeadline, ManifestSearchAdapter.clock, fetched += _)
    val query = SearchQuery("finding", SearchMode.Lexical, SearchFilter(None, None, None, None, Nil), 10, 0)
    assertEquals(index.search(Owner, query, None).hits.map(_.session.view), List(view))
    fetched.clear()
    f.archive.writing { unit =>
      val pieces = PieceDocs.collection.in(unit)
      val key = PieceDocs.key(view.generationId.get, 0)
      val original = pieces.get(key).get
      val chunk = PieceDocs.chunk(Stored(PieceDocs.collection.name, original))
      original.put(PublicationRows.Value, Doc.text(Wire.encode(Chunk.codecJson, chunk.copy(id = UUID.randomUUID())).noSpaces))
      pieces.put(original)
    }
    assertEquals(intercept[DomainError](index.search(Owner, query, None)).code, "projection")
    assertEquals(fetched.toList, Nil)
  }}
}

private[mongodb] object MongoManifestSearchFixture extends ManifestSearchAdapter(MongoAdapter) {
  import ManifestSearchAdapter.{clock, contractDeadline}
  override val parts: Set[StorePart] = MongoAdapter.parts
  override def form(config: Config): SpaceForm = SpaceForm.Piece
  override def store(config: Config)(run: ContractStore => Unit): Unit = MongoFixture(fixture => run(new Dark(fixture, config)))
  private def dark(s: ContractStore): Dark = s.asInstanceOf[Dark]
  def storage(s: ContractStore): MongoStorage = dark(s).archive
  def readPieces[A](s: ContractStore)(work: ponygirls.retrieval.RetrievalReads => A): A =
    storage(s).joinedPublication.get._1.read((_, _, pieces) => work(pieces))
  def index(s: ContractStore, within: FiniteDuration): SearchIndex = dark(s).index(within)
  def units(s: ContractStore): SearchUnits = dark(s).archive.searchUnits.get
  def probeWithin(s: ContractStore, within: FiniteDuration)(run: (SearchIndex, () => List[String]) => Unit): Unit = {
    val fetches = scala.collection.mutable.ListBuffer.empty[String]
    run(dark(s).publication.competing.manifestSearch(within, clock, fetches += _), () => fetches.toList)
  }
  override def preferenceDuring(s: ContractStore, change: () => Unit): SearchIndex =
    dark(s).publication.competing.manifestSearch(contractDeadline, clock, beforeFence = change)
  def publishWithLimit(s: ContractStore, taken: Claim, chunks: List[IndexedChunk], maximum: Int): Boolean =
    dark(s).publication.limitCount(maximum)(s.archive.publish(taken, chunks))

  private final class Dark(fixture: MongoFixture, settings: Config) extends ContractStore {
    val publication = new MongoPiecesFixture.Case(fixture, settings, IndexProfileCatalog.current(settings))
    private val base = publication.legacyStore
    export base.{archive as _, opened as _, search as _, epochs as _, lifecycle as _, maintenance as _, mutations as _, accounts as _,
      reindex as _, auth as _, purge as _, under as _, disable as _, enable as _, storePublication as _, form as _, *}
    def form: SpaceForm = SpaceForm.Piece
    def archive: MongoStorage = publication.archive
    def index(within: FiniteDuration): SearchIndex = publication.competing.manifestSearch(within, clock)
    def opened(): SessionArchive = publication.opened(config, catalog)
    def search: SearchIndex = index(contractDeadline)
    def epochs: AccessEpochs = archive
    def maintenance: StorageMaintenance = archive.maintenance
    def lifecycle: ArchiveLifecycle = archive
    def mutations: OwnerMutations = archive.mutations
    def accounts: AccountUnits = archive.accounts
    def reindex: OwnerReindex = archive.reindex
    def auth(declared: Config): Auth = auth(declared, new JobBudget(JobLimits.production, archive.accountClock))
    def auth(declared: Config, jobs: JobBudget): Auth = Auth.over(accounts, mutations, declared, jobs, archive.accountClock)
    def under(declared: Config): ContractStore = new Dark(fixture, declared)
    def purge(id: UUID): Unit = MongoAccountHooks.purge(archive, id)
    def disable(user: String): Unit = ManifestSearchAdapter.enable(this, user, false)
    def enable(user: String): Unit = ManifestSearchAdapter.enable(this, user, true)
    def storePublication(claim: Claim, chunks: List[IndexedChunk]): Unit =
      Check(archive.publish(claim, chunks), "test", "dark publication did not install")
  }
}
