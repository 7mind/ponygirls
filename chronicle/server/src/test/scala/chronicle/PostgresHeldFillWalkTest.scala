package chronicle

final class PostgresHeldFillWalkTest extends HeldFillWalkContract(PostgresPiecesPreparationFixture) {
  def lane(a: SessionArchive): HeldFillWalk.Lane=new PostgresHeldFillWalk(a.asInstanceOf[PostgresArchive].db)
  def rawClearPointer(a: SessionArchive,id: java.util.UUID): Unit=a.asInstanceOf[PostgresArchive].db.transaction { c =>
    assertEquals(Sql.exec(c,"UPDATE ch_sources SET published=NULL WHERE id=? AND published IS NOT NULL",id),1)
  }
  test("an orphan proof-only key beyond the source directory is revisited after restart") {
    PostgresPiecesPreparationFixture.use(config,SpaceForm.Piece) { f =>
      val (id,_)=publish(f,2); val a=f.startTransitionProfile(next)._1; val l=lane(a)
      val writer=new HeldRestoreWriter(l.switch.preparation)
      var out=writer.open(id); var left=8
      while(l.switch.read(id,None)(_.source.checkpoint().isEmpty) && left>0) {
        out=writer.advance(out.asInstanceOf[HeldRestorePreparation.Outcome.More].cursor,1); left-=1
      }
      val orphan=java.util.UUID.randomUUID()
      val db=a.asInstanceOf[PostgresArchive].db
      db.transaction(c => assertEquals(Sql.exec(c,"""INSERT INTO ch_held_pieces_proof SELECT (jsonb_populate_record(NULL::ch_held_pieces_proof,
        to_jsonb(p)||jsonb_build_object('session_id',?::uuid))).* FROM ch_held_pieces_proof p WHERE session_id=?""",orphan,id),1))
      assertEquals(scan(lane(a)),Map(orphan->HeldFillWalk.Result.NoPublication,id->HeldFillWalk.Result.Installed))
      assertEquals(l.switch.read(orphan,None)(_.source.checkpoint()),None)
    }
  }
}
