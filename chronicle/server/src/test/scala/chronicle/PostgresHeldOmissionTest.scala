package chronicle

final class PostgresHeldOmissionTest extends HeldOmissionContract(PostgresPiecesPreparationFixture) {
  def lane(a: SessionArchive)=new PostgresHeldRestoreSwitch(a.asInstanceOf[PostgresArchive].db)
  def omitted(f: PiecesPreparationContract.Fixture,a: SessionArchive,c: Claim): Boolean = {
    val writer=new PostgresArchive(a.asInstanceOf[PostgresArchive].db,next) { override protected def piecesCountLimit=0 }
    writer.publishProblems(c,PiecesPreparationContract.rows(c,1,List(3d,4d,0d)))
  }
}
