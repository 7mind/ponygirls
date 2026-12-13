package chronicle

final class PostgresHeldServingTest extends HeldServingContract(PostgresPiecesPreparationFixture) {
  def readers(f: PiecesPreparationContract.Fixture,archive: SessionArchive,config: Config) = {
    val pg=archive.asInstanceOf[PostgresArchive]; val settings=SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline,SearchDoor.Scan.Exact)
    (new PostgresManifestSearch(pg,settings,ManifestSearchAdapter.clock),ManifestArchiveRanks.postgres(pg,config.indexingPolicy,settings,ManifestSearchAdapter.clock))
  }
  override def seed(archive: SessionArchive,generation: java.util.UUID): Unit = archive.asInstanceOf[PostgresArchive].db.transaction { c =>
    assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=NULL WHERE generation=?",generation),1)
  }
  def lane(archive: SessionArchive)=new PostgresHeldRestoreSwitch(archive.asInstanceOf[PostgresArchive].db)
}
