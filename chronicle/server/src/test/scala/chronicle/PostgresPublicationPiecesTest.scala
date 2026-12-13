package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.Chunk
import java.util.UUID

final class PostgresPublicationPiecesTest extends PublicationPiecesContract(PostgresPublicationPiecesFixture) {
  import PublicationPieces.*

  test("a published piece under an unregistered profile still reads the stored Float32 row bits") {
    val config=Fixtures.config()
    PostgresAdapter.database(config,SpaceForm.Piece) { store =>
      val (target,chunk)=PublicationPiecesContract.publishOne(store.archive,config,List(0.125,-0.5,0.875))
      val unregistered=Wire.hash("legacy piece profile")
      store.db.transaction { c =>
        assertEquals(StoredVector.ofProfile(c,unregistered),None)
        assertEquals(Sql.exec(c,"UPDATE ch_generations SET profile=? WHERE id=?",unregistered,target.generation),1)
      }
      assertEquals(store.archive.pageChunks("a",target.source,0,1,None).chunks,List(chunk))
      store.db.transaction { c =>
        val reader=new PostgresPublicationPieces(c)
        val plan=reader.plan(target)
        val page=reader.pieces(plan,0,1,Selection.Whole)
        assertEquals(page.map(_.value.chunk),Vector(chunk))
        assertEquals(page.map(_.vector),Vector(VectorBits.Piece(Vector(0x3e000000,0xbf000000,0x3f600000))))
        assertEquals(reader.facts(plan),Facts(page.head.encodedBytes,0,0,0))
      }
    }
  }
}

private object PostgresPublicationPiecesFixture extends PublicationPiecesContract.Backend {
  val forms=List(SpaceForm.Piece,SpaceForm.Text)
  import PublicationPieces.*
  def use(config: Config,form: SpaceForm)(work: PublicationPiecesContract.Fixture => Unit): Unit =
    PostgresAdapter.database(config,form)(store => work(new Fixture(store,form)))

  private final class Fixture(store: PostgresStore,form: SpaceForm) extends PublicationPiecesContract.Fixture {
    private val db=store.db
    def archive: SessionArchive & SessionReads = store.postgres
    def read[A](work: PublicationPieces => A): A = db.transaction(c => work(new PostgresPublicationPieces(c)))
    def stop(claim: Claim,rows: ProblemRows): Boolean = {
      db.transaction { c =>
        Sql.exec(c,"CREATE FUNCTION ch_test_pieces_stop() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END $$")
        Sql.exec(c,"CREATE TRIGGER ch_test_pieces_stop BEFORE DELETE ON ch_staged_generations FOR EACH ROW EXECUTE FUNCTION ch_test_pieces_stop()")
      }
      try archive.publishProblems(claim,rows) finally db.transaction(c => Sql.exec(c,"DROP FUNCTION ch_test_pieces_stop() CASCADE"))
    }
    def sweep(): Unit = new PostgresMaintenance(db,logstage.IzLogger()).sweepStaged.unsafeRunSync()
    def legacy(plan: Plan): Vector[Piece] = db.transaction { c =>
      val stored=StoredVector.ofProfile(c,store.config.profile).get
      val (joins,embedding)=stored match {
        case StoredVector.Piece => ("","ch.embedding::text")
        case text: StoredVector.Text => (text.referred("ch.id"),"v.embedding::text")
      }
      Sql.rows(c,s"""SELECT ch.generation,ch.ordinal,s.ordinal,ch.value,$embedding FROM (${GenerationRows.members(GenerationRows.Kind.Piece)}) m
        JOIN ch_chunks ch ON ch.generation=m.origin AND ch.ordinal>=m.lo AND ch.ordinal<m.hi
        JOIN ch_search_chunks s ON s.id=ch.id $joins ORDER BY ch.ordinal""",plan.publication.generation) { r =>
        val chunk=Wire.decode(Chunk.codecJson,Sql.json(r,"value"))
        val ordinal=r.getInt(2)
        val floats=r.getString(5).stripPrefix("[").stripSuffix("]").split(',').toVector.map(_.toFloat)
        val bits=if(form==SpaceForm.Piece) VectorBits.Piece(floats.map(java.lang.Float.floatToRawIntBits))
          else VectorBits.Text(floats.map(java.lang.Float.floatToFloat16))
        Piece(ordinal,chunk.id,SessionProjection.Piece(SessionProjection.PiecePin(SessionProjection.PieceLocation(r.getObject(1,classOf[UUID]),ordinal),Some(r.getInt(3))),chunk),bits)
      }.toVector
    }
    def damaged[A](absent: UUID,zero: UUID)(work: PublicationPieces => A): A = db.transaction { c =>
      val restore=c.setSavepoint()
      try {
        if(form==SpaceForm.Piece) {
          Sql.exec(c,"UPDATE ch_chunks SET embedding=NULL WHERE id=?",absent)
          Sql.exec(c,"UPDATE ch_chunks SET embedding='[0,0,0]'::vector WHERE id=?",zero)
        } else {
          val text=StoredVector.ofProfile(c,store.config.profile).get.asInstanceOf[StoredVector.Text]
          // halfvec itself holds zero, but this space's invariant prevents it in normal publications.
          val constraint=Sql.one(c,"""SELECT quote_ident(conname) FROM pg_constraint
            WHERE conrelid=?::regclass AND contype='c' AND pg_get_constraintdef(oid) LIKE '%l2_norm%'""",text.vectors)(_.getString(1)).get
          Sql.exec(c,s"ALTER TABLE ${text.vectors} DROP CONSTRAINT $constraint")
          Sql.exec(c,s"DELETE FROM ${text.pieces} WHERE chunk=?",absent)
          Sql.exec(c,s"UPDATE ${text.vectors} v SET embedding='[0,0,0]'::halfvec FROM ${text.pieces} r WHERE r.chunk=? AND v.owner=r.owner AND v.text_key=r.text_key",zero)
        }
        work(new PostgresPublicationPieces(c))
      } finally {
        // Restores both the schema and the I1T audit rows; the damaged state never commits.
        c.rollback(restore)
        c.releaseSavepoint(restore)
      }
    }
  }
}
