package chronicle

import ponygirls.retrieval.RetrievalUnit
import scala.concurrent.duration.Duration

/** Keep each contract's native form and state, replacing only the reader and preparing the planted publications. */
private[chronicle] final class ArchiveSharedAdapter(base: StoreAdapter) extends StoreAdapter {
  override def form(config: Config): SpaceForm = base.form(config)
  override def parts: Set[StorePart] = base.parts
  override def caseBound(own: Duration): Duration = base.caseBound(own)
  def unstarted(config: Config)(run: (ArchiveLifecycle,AccessEpochs) => Unit): Unit = base.unstarted(config)(run)
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = base.activity(seed)(run)
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = base.hints(seed)(run)
  def store(config: Config)(run: ContractStore => Unit): Unit = base.store(config)(s => run(new ArchiveSharedAdapter.Equipped(s)))
}

private[chronicle] object ArchiveSharedAdapter {
  val flatScore = "0.01639344262295082"
  private val settings=SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline,SearchDoor.Scan.Exact)

  private class Equipped(base: ContractStore) extends ContractStore {
    export base.{archiveIndex as _, under as _, storePublication as _, share as _, revokeSharing as _, disable as _, *}

    private val store=base.asInstanceOf[PostgresStore]
    private val postgres=store.postgres
    lazy val archiveIndex: ArchiveIndex = new ManifestArchiveDoor(
      ManifestArchiveRanks.postgres(postgres,base.config.indexingPolicy,settings,ManifestSearchAdapter.clock),base.archiveIndex.producerSessions)
    def under(declared: Config): ContractStore = new Equipped(base.under(declared))
    def share(owner: String,reader: String): Unit = ManifestSearchAdapter.share(base,owner,reader)
    def revokeSharing(owner: String,reader: String): Unit = ManifestSearchAdapter.revoke(base,owner,reader)
    def disable(user: String): Unit = ManifestSearchAdapter.enable(base,user,false)
    def storePublication(claim: Claim,chunks: List[IndexedChunk]): Unit = {
      base.storePublication(claim,chunks)
      // The fill installs what the product writer writes; pre-ordinal search rows are held, not installed.
      store.db.transaction { c =>
        val copied=Sql.exec(c,"""UPDATE ch_search_chunks s SET ordinal=ch.ordinal FROM ch_sources src, ch_chunks ch
          WHERE src.id=? AND s.session_id=src.id AND s.generation=src.published AND s.revision=?
            AND ch.id=s.id AND ch.generation=src.published""",claim.sessionId,claim.revision)
        Check(copied==chunks.size,"test","planted search rows do not cover the publication")
      }
      val outcome=postgres.fillPieces(claim.sessionId,RetrievalUnit.MaxManifestPieces)
      if(outcome!=PiecesFill.Outcome.Installed) throw new AssertionError(s"planted publication did not install: $outcome")
    }
  }
}
