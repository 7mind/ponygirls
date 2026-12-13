package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.mongodb.Query
import ponygirls.retrieval.RetrievalUnit

/** Equip only the joined MongoDB fixture with the dark Archive door. */
private[mongodb] class ManifestArchiveMongoDoorAdapter(historicalPublications: Boolean) extends StoreAdapter {
  override val parts: Set[StorePart] = MongoManifestSearchFixture.parts + StorePart.Archive
  override val lastPhase: Boolean = MongoAdapter.lastPhase
  override def form(config: Config): SpaceForm = SpaceForm.Piece
  def store(config: Config)(run: ContractStore => Unit): Unit =
    MongoFixture(db => run(new Equipped(db, config)))
  def unstarted(config: Config)(run: (ArchiveLifecycle, AccessEpochs) => Unit): Unit = MongoAdapter.unstarted(config)(run)
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = MongoAdapter.activity(seed)(run)
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = MongoAdapter.hints(seed)(run)

  def registeredWidths(s: ContractStore): Set[Int] = s.asInstanceOf[Equipped].archive.reading { unit =>
    Registry.spaces.in(unit).all(Query.all).map(row => Registry.decodeSpace(row)._2.dimensions).toSet
  }

  private final class Equipped(db: MongoFixture, settings: Config) extends ContractStore {
    private val catalogNow = IndexProfileCatalog.current(settings)
    private val publication = new MongoPiecesFixture.Case(db, settings, catalogNow)
    private val base = publication.legacyStore
    export base.{archive as _, archiveIndex as _, opened as _, search as _, epochs as _, lifecycle as _, maintenance as _, mutations as _, accounts as _,
      reindex as _, auth as _, purge as _, under as _, disable as _, enable as _, storePublication as _, share as _, revokeSharing as _,
      chooseIndexing as _, indexing as _, searchRows as _, form as _, *}
    def form: SpaceForm = SpaceForm.Piece
    def archive: MongoStorage = publication.archive
    val archiveIndex: ArchiveIndex = ManifestArchiveMongoDoorAdapter.door(archive, settings, catalogNow.preferred)
    def under(declared: Config): ContractStore = new Equipped(db, declared)
    def opened(): SessionArchive = publication.opened(config, catalog)
    def search: SearchIndex = publication.shared
    def epochs: AccessEpochs = archive
    def maintenance: StorageMaintenance = archive.maintenance
    def lifecycle: ArchiveLifecycle = archive
    def mutations: OwnerMutations = archive.mutations
    def accounts: AccountUnits = archive.accounts
    def reindex: OwnerReindex = archive.reindex
    def auth(declared: Config): Auth = auth(declared, new JobBudget(JobLimits.production, archive.accountClock))
    def auth(declared: Config, jobs: JobBudget): Auth = Auth.over(accounts, mutations, declared, jobs, archive.accountClock)
    def purge(id: UUID): Unit = MongoAccountHooks.purge(archive, id)
    def disable(user: String): Unit = ManifestSearchAdapter.enable(this, user, false)
    def enable(user: String): Unit = ManifestSearchAdapter.enable(this, user, true)
    def share(owner: String, reader: String): Unit = ManifestSearchAdapter.share(this, owner, reader)
    def revokeSharing(owner: String, reader: String): Unit = ManifestSearchAdapter.revoke(this, owner, reader)
    override def chooseIndexing(owner: String, on: Boolean): Unit = accounts.write { unit =>
      unit.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy)
        .setChoice(owner, if (on) IndexingChoice.Enable else IndexingChoice.Disable)
      ()
    }

    private lazy val preferenceWriter = publication.opened(config, catalog)
    def indexing(owner: String, allowed: Boolean, epoch: Long): Unit =
      if (historicalPublications) MongoMaintenancePlant.indexing(preferenceWriter, config, owner, allowed, epoch)
      else base.indexing(owner, allowed, epoch)

    def searchRows: SearchRows = if (historicalPublications) MongoMaintenancePlant.searchRows(archive) else base.searchRows

    def storePublication(claim: Claim, chunks: List[IndexedChunk]): Unit =
      if (historicalPublications) {
        val generation = MongoMaintenancePlant.flat(archive, claim, chunks)
        val outcome = publication.fill(claim.sessionId, RetrievalUnit.MaxManifestPieces)
        MongoMaintenancePlant.assertEquals(outcome, PiecesFill.Outcome.Installed, "jobless fill of the flat predecessor")
        MongoMaintenancePlant.searchable(archive, search, claim, generation)
      } else {
        // Preserve the native publication, filling unchecked spans through the real jobless lane and leaving zero-piece decision fixtures unfilled.
        base.storePublication(claim, chunks)
        if (chunks.nonEmpty)
          Check(publication.fill(claim.sessionId, RetrievalUnit.MaxManifestPieces) == PiecesFill.Outcome.Installed,
            "test", "the stored publication fixture did not fill")
      }
  }
}

private[mongodb] object ManifestArchiveMongoDoorAdapter extends ManifestArchiveMongoDoorAdapter(historicalPublications = false) {
  // Only maintenance asks to fill and rebuild a historical flat publication rather than an ordinary root.
  val maintenance: StoreAdapter = new ManifestArchiveMongoDoorAdapter(historicalPublications = true)

  def door(storage: MongoStorage, config: Config, profile: IndexProfile): ArchiveIndex =
    ManifestArchiveMongoDoor(storage, config, profile, ManifestArchiveMongoFixture.options, ManifestSearchAdapter.clock)
}
