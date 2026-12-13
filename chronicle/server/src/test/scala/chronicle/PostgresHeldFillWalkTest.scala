package chronicle

final class PostgresHeldFillWalkTest extends HeldFillWalkContract(PostgresPiecesPreparationFixture) {
  def lane(a: SessionArchive): HeldFillWalk.Lane=new PostgresHeldFillWalk(a.asInstanceOf[PostgresArchive].db)
}
