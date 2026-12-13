package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Doc, Query}
import ponygirls.retrieval.RetrievalUnit

/** Equip only the joined MongoDB fixture with the dark Archive door. */
private[mongodb] object ManifestArchiveMongoDoorAdapter extends StoreAdapter {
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
      chooseIndexing as _, indexing as _, form as _, *}
    def form: SpaceForm = SpaceForm.Piece
    def archive: MongoStorage = publication.archive
    val archiveIndex: ArchiveIndex = door(archive, settings, catalogNow.preferred)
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

    // A preference with a different epoch but the same effective choice cannot be made through setChoice.
    // Plant it beside the charged read, including the two counters that a real preference change advances.
    override def indexing(owner: String, allowed: Boolean, epoch: Long): Unit = archive.writing { unit =>
      val preferences = MongoAccounts.preferenceDocuments(IndexingService.Chronicle, config.indexingPolicy)
      val before = archive.ownerIndexing(unit, owner, None)
      unit.in(preferences.collection).put(Doc("_id" -> Doc.text(preferences.prefix + preferences.key(owner)),
        "choice" -> Doc.flag(allowed), "override" -> Doc.optional(Option.empty[Boolean])(Doc.flag), "epoch" -> Doc.long(epoch)))
      if (before != archive.ownerIndexing(unit, owner, None)) Epochs.indexingChanged(unit)
    }

    def storePublication(claim: Claim, chunks: List[IndexedChunk]): Unit = {
      // This contract hook preserves even overlapping source spans (the clause window filler shares one span).
      // Publish its existing native fixture rows and install them through the real jobless lane, not the normal
      // annotation fixture which refuses such spans. The Archive authenticates every fetched piece as usual.
      base.storePublication(claim, chunks)
      Check(publication.fill(claim.sessionId, RetrievalUnit.MaxManifestPieces) == PiecesFill.Outcome.Installed,
        "test", "the stored publication fixture did not fill")
    }
  }

  def door(storage: MongoStorage, config: Config, profile: IndexProfile): ArchiveIndex =
    ManifestArchiveMongoDoor(storage, config, profile, ManifestArchiveMongoFixture.options, ManifestSearchAdapter.clock)
}
