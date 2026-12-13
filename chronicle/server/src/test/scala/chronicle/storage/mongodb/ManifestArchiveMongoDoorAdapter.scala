package chronicle.storage.mongodb

import chronicle.*
import ponygirls.auth.{IndexingChoice, IndexingService}

/** Equip only the joined MongoDB fixture with the dark Archive door. */
private[mongodb] object ManifestArchiveMongoDoorAdapter extends StoreAdapter {
  override val parts: Set[StorePart] = MongoManifestSearchFixture.parts + StorePart.Archive
  override val lastPhase: Boolean = MongoAdapter.lastPhase
  override def form(config: Config): SpaceForm = SpaceForm.Piece
  def store(config: Config)(run: ContractStore => Unit): Unit =
    MongoManifestSearchFixture.store(config)(base => run(equip(base)))
  def unstarted(config: Config)(run: (ArchiveLifecycle, AccessEpochs) => Unit): Unit = MongoAdapter.unstarted(config)(run)
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = MongoAdapter.activity(seed)(run)
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = MongoAdapter.hints(seed)(run)

  private def equip(base: ContractStore): ContractStore = new ContractStore {
    export base.{archiveIndex as _, under as _, share as _, revokeSharing as _, chooseIndexing as _, *}
    val archiveIndex: ArchiveIndex = door(MongoManifestSearchFixture.storage(base), base.config, base.catalog.preferred)
    def under(declared: Config): ContractStore = equip(base.under(declared))
    def share(owner: String, reader: String): Unit = ManifestSearchAdapter.share(this, owner, reader)
    def revokeSharing(owner: String, reader: String): Unit = ManifestSearchAdapter.revoke(this, owner, reader)
    override def chooseIndexing(owner: String, on: Boolean): Unit = accounts.write { unit =>
      unit.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy)
        .setChoice(owner, if (on) IndexingChoice.Enable else IndexingChoice.Disable)
      ()
    }
  }

  def door(storage: MongoStorage, config: Config, profile: IndexProfile): ArchiveIndex =
    ManifestArchiveMongoDoor(storage, config, profile, ManifestArchiveMongoFixture.options, ManifestSearchAdapter.clock)
}
