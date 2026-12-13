package chronicle

import chronicle.storage.memory.MemoryManifestSearch

/** Keep the native fixture's archive (including its publisher and job hooks) and select both shared readers. */
private[chronicle] final class SharedEmbeddingAdapter(base: StoreAdapter) extends StoreAdapter {
  override def form(config: Config): SpaceForm = base.form(config)
  def unstarted(config: Config)(run: (ArchiveLifecycle,AccessEpochs) => Unit): Unit = base.unstarted(config)(run)
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = base.activity(seed)(run)
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = base.hints(seed)(run)
  def store(config: Config)(run: ContractStore => Unit): Unit = base.store(config)(s => run(new SharedEmbeddingAdapter.Equipped(s)))
}

private[chronicle] object SharedEmbeddingAdapter {
  private val settings=SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline,SearchDoor.Scan.Exact)
  private val clock=ManifestSearchAdapter.clock

  private final class Equipped(base: ContractStore) extends ContractStore {
    export base.{search as _, archiveIndex as _, under as _, share as _, revokeSharing as _, enable as _, disable as _, *}

    private val (mcp,ranks) = base match {
      case s: MemoryStore =>
        (new MemoryManifestSearch(s.storage,settings.within,clock),ManifestArchiveRanks.memory(s.storage,settings,clock))
      case s: PostgresStore =>
        (new PostgresManifestSearch(s.postgres,settings,clock),ManifestArchiveRanks.postgres(s.postgres,s.config.indexingPolicy,settings,clock))
      case _ => throw new IllegalArgumentException("shared embedding fixture requires a memory or PostgreSQL store")
    }
    val search: SearchIndex = mcp
    val archiveIndex: ArchiveIndex = new ManifestArchiveDoor(ranks,base.archiveIndex.producerSessions)

    def under(declared: Config): ContractStore = new Equipped(base.under(declared))
    // Use the real group and account updates so the shared admission index sees them too.
    def share(owner: String,reader: String): Unit = ManifestSearchAdapter.share(base,owner,reader)
    def revokeSharing(owner: String,reader: String): Unit = ManifestSearchAdapter.revoke(base,owner,reader)
    def enable(user: String): Unit = ManifestSearchAdapter.enable(base,user,true)
    def disable(user: String): Unit = ManifestSearchAdapter.enable(base,user,false)
  }
}

final class EmbeddingSpaceSearchCommonMemoryTest
  extends EmbeddingSpaceSearchCommonContract(new SharedEmbeddingAdapter(new MemoryFormAdapter(SpaceForm.Text)))
final class EmbeddingSpaceSearchCommonMemoryPieceTest
  extends EmbeddingSpaceSearchCommonContract(new SharedEmbeddingAdapter(new MemoryFormAdapter(SpaceForm.Piece)))
final class EmbeddingSpaceSearchCommonPostgresTest
  extends EmbeddingSpaceSearchCommonContract(new SharedEmbeddingAdapter(new PostgresFormAdapter(SpaceForm.Text)))
final class EmbeddingSpaceSearchCommonPostgresPieceTest
  extends EmbeddingSpaceSearchCommonContract(new SharedEmbeddingAdapter(new PostgresFormAdapter(SpaceForm.Piece)))
