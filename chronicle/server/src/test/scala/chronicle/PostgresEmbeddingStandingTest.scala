package chronicle

import chronicle.api.IngestReceipt
import ponygirls.retrieval.{ModelReadingsWriter,ModelsPlane}

final class PostgresEmbeddingStandingTest extends EmbeddingStandingContract(PostgresAdapter) {
  private def postgres(store: ContractStore): PostgresStore = store.asInstanceOf[PostgresStore]
  protected def standing(store: ContractStore): PostgresEmbeddingStanding = {
    val pg=postgres(store)
    new PostgresEmbeddingStanding(pg.db,pg.postgres,pg.catalog.preferred,ModelReadingsWriter.ProbeDeadline,ModelsPlane.ReadDeadline)
  }
  protected def unknownPublication(store: ContractStore,session: IngestReceipt,owner: String): Unit = {
    val pg=postgres(store)
    val generation=pg.archive.session(owner,session.sessionId).view.generationId.get
    pg.db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_generations SET profile=? WHERE id=?",unknownProfile,generation),1))
  }
  protected def snapshotStore(run: SnapshotStore => Unit): Unit = PostgresAdapter.store(Fixtures.config()) { store =>
    val pg=postgres(store)
    val port=standing(store)
    run(new SnapshotStore {
      def archive: SessionArchive = pg.archive
      def profile: String = pg.catalog.preferred.profile
      val mutations: OwnerMutations = pg.mutations
      def standing: EmbeddingStanding = port
      def during[A](read: EmbeddingStanding => A)(change: => Unit): A = IndexedRead.transaction(pg.db) { c =>
        val snapshot=port.on(c)
        read(snapshot) // Establish the snapshot before the writer commits.
        val (_,writer)=UploadHooks.started("postgres-standing-group-change")(change)
        UploadHooks.outcome(writer)
        read(snapshot)
      }
    })
  }
}
