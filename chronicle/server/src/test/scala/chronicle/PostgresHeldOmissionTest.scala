package chronicle

final class PostgresHeldOmissionTest extends HeldOmissionContract(PostgresPiecesPreparationFixture) {
  def lane(a: SessionArchive)=new PostgresHeldRestoreSwitch(a.asInstanceOf[PostgresArchive].db)
  def omitted(f: PiecesPreparationContract.Fixture,a: SessionArchive,c: Claim): Boolean = {
    val writer=new PostgresArchive(a.asInstanceOf[PostgresArchive].db,next) { override protected def piecesCountLimit=0 }
    writer.publishProblems(c,PiecesPreparationContract.rows(c,1,List(3d,4d,0d)))
  }
  def reconciliation(a: SessionArchive)=new PostgresHeldOmissionReconcile(a.asInstanceOf[PostgresArchive].db)
  def lose(f: PiecesPreparationContract.Fixture,a: SessionArchive,c: Claim,commit: Boolean,failure: StorageFailure)(ended: () => Unit): Boolean = {
    val stops=new PostgresAdapter.FileConnectionStops
    val factory=new ponygirls.runtime.JdbcConnectionFactory {
      def open(url: String,properties: java.util.Properties): java.sql.Connection = {
        require(url==next.jdbcUrl); stops.wrap(ponygirls.runtime.JdbcConnectionFactory.driverManager.open(url,properties))
      }
    }
    scala.util.Using.resource(Database.withFactory(next,IndexProfileCatalog.current(next),factory)) { db =>
      stops.afterSql("UPDATE ch_jobs SET state='Complete'")(_ => stops.onCommit { physical =>
        if(commit) physical.commit() else physical.rollback()
        ended(); throw failure
      })
      val writer=new PostgresArchive(db,next) { override protected def piecesCountLimit=0 }
      writer.publishProblems(c,PiecesPreparationContract.rows(c,1,List(3d,4d,0d)))
    }
  }
}
