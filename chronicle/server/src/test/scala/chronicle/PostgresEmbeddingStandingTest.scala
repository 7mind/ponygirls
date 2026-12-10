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
  protected def snapshot[A](store: ContractStore)(read: EmbeddingStanding => A)(change: => Unit): (A,A) = {
    val port=standing(store)
    IndexedRead.transaction(postgres(store).db) { c =>
      val snapshot=port.on(c)
      val before=read(snapshot)
      val (_,writer)=UploadHooks.started("standing-group-change")(change)
      UploadHooks.outcome(writer)
      (before,read(snapshot))
    }
  }
}
