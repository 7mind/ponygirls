package chronicle

import java.util.UUID
import HeldSearchVerify.{Address,Finding,Lane,Step}
import HeldSearchVerify.Result.{InconsistentReceipt,Unproved}
import ponygirls.retrieval.*

final class PostgresHeldSearchVerifyTest extends HeldSearchVerifyContract(PostgresPiecesPreparationFixture) {
  private def db(a: SessionArchive): Database = a.asInstanceOf[PostgresArchive].db
  def verifyLane(a: SessionArchive): HeldSearchVerify.Lane = PostgresSearchVerify.held(db(a))
  def switchLane(a: SessionArchive): HeldRestoreSwitch.Lane = new PostgresHeldRestoreSwitch(db(a))
  def beforeProof(a: SessionArchive,generation: UUID,count: Int): Unit = if(count>2) db(a).transaction { c =>
    assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=CASE ordinal WHEN 1 THEN NULL ELSE 31 END WHERE generation=? AND ordinal IN (1,2)",generation),2)
  }
  def legacyState(a: SessionArchive,generation: UUID): Any = db(a).transaction { c =>
    val chunks=Sql.rows(c,"SELECT to_jsonb(ch)::text FROM ch_chunks ch WHERE generation=? ORDER BY ordinal,id",generation)(_.getString(1))
    val postings=Sql.rows(c,"SELECT to_jsonb(s)::text FROM ch_search_chunks s WHERE generation=? ORDER BY id",generation)(_.getString(1))
    (chunks,postings,Sql.rows(c,"SELECT tag,pieces FROM ch_lineage_tags WHERE lineage=? ORDER BY tag",generation)(r => (r.getString(1),r.getLong(2))))
  }
  def dropPosting(a: SessionArchive,id: UUID): Unit = db(a).transaction { c =>
    assertEquals(Sql.exec(c,"DELETE FROM ch_search_chunks WHERE id=?",id),1)
  }
  def changeIndex(a: SessionArchive,receipt: HeldRestoreJournal.Receipt,damage: String): Unit = db(a).transaction { c =>
    val ns=java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(SessionProjection.piecesNamespace.getBytes(java.nio.charset.StandardCharsets.UTF_8))
    val changed=damage match {
      case "attributes" => Sql.exec(c,"UPDATE pony_retrieval_mf_pairs SET value=convert_to('different','UTF8') WHERE namespace=? AND root=? AND ordinal=0",
        ns,receipt.head.metadataRevision)
      case "header" => Sql.exec(c,"UPDATE pony_retrieval_mf_heads SET admission_owner=convert_to('wrong-owner','UTF8') WHERE namespace=? AND token=?",
        ns,receipt.head.pin.id)
      case "missing-slot" => Sql.exec(c,"""DELETE FROM pony_retrieval_mf_pieces p USING pony_retrieval_mf_ranges r
        WHERE r.namespace=? AND r.token=? AND r.first=0 AND p.namespace=r.namespace AND p.part=r.part AND p.slot=r.part_first""",
        ns,receipt.head.pin.id)
      case "component" | "tie" =>
        val (set,offset)=if(damage=="tie") ("tie_ordinal=1",1) else ("embedding='[1,0,0]'::vector",0)
        Sql.exec(c,s"""UPDATE pony_retrieval_mf_pieces p SET $set FROM pony_retrieval_mf_ranges r
          WHERE r.namespace=? AND r.token=? AND r.first=0 AND p.namespace=r.namespace AND p.part=r.part AND p.slot=r.part_first+?""",
          ns,receipt.head.pin.id,offset)
    }
    assertEquals(changed,1)
  }

  for(column <- List("stage_id","attempt")) test(s"a corrupted physical restore $column is inconsistent despite the unchanged checkpoint") {
    plant(SpaceForm.Piece,4,false) { p =>
      val receipt=p.install()
      db(p.a).transaction { c =>
        val changed=if(column=="attempt") Sql.exec(c,"UPDATE ch_held_restore_preparation SET attempt=? WHERE session_id=? AND attempt=?",
          UUID.randomUUID(),p.id,receipt.at.attempt)
        else Sql.exec(c,"UPDATE ch_held_restore_preparation SET stage_id='wrong-anchor' WHERE session_id=? AND stage_id=?",
          p.id,receipt.token.stage.id)
        assertEquals(changed,1)
      }
      val (clean,observed)=run(p.a)
      assert(!clean); assert(observed.nonEmpty && observed.forall(_.result==InconsistentReceipt))
    }
  }

  test("a corrupt raw seek key cannot make the reverse walk revisit one installation") {
    plant(SpaceForm.Piece,4,false) { p =>
      val receipt=p.install()
      val ns=java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(SessionProjection.piecesNamespace.getBytes(java.nio.charset.StandardCharsets.UTF_8))
      db(p.a).transaction { c =>
        assertEquals(Sql.exec(c,"UPDATE pony_retrieval_mf_heads SET raw_source=convert_to('zzzz','UTF8') WHERE namespace=? AND token=?",
          ns,receipt.token.stage.id),1)
      }
      var seeks=0
      val (clean,observed)=run(p.a,selected=real => new Lane {
        def read[A](step: Step)(work: HeldSearchVerify.Reading => A): A = {
          // Bound the old verifier's loop without waiting for the suite timeout.
          if(step==Step.ManifestSeek) {
            seeks+=1
            if(seeks>5) throw new IllegalStateException("fixture stopped repeated seek")
          }
          real.read(step)(work)
        }
      })
      assert(!clean); assertEquals(observed.size,2)
      assert(observed.exists { case Finding(Address.Manifest(Some(id)),Unproved(Step.ManifestSeek,HeldSearchVerify.Failure.NonAdvancingSeek)) => id==p.id.toString; case _ => false })
    }
  }

  for(admitted <- List(true,false)) test(s"a carried posting is ${if(admitted) "admitted at its non-slot tie" else "not admitted at a NULL tie"}") {
    PostgresPiecesPreparationFixture.use(config,SpaceForm.Piece) { f =>
      val line=new PiecesCarryFixture.Line(f,config,components,Vector(4,6),true)
      val root=line.next(1); assert(f.withoutPreparation(f.archive.publishProblems(root,line.root(root,4,Vector(0,3)))))
      val parent=line.key.candidate
      val child=line.next(2); assert(f.withoutPreparation(f.archive.publishProblems(child,line.child(child,6,Vector.empty,Vector.empty))))
      db(f.archive).transaction { c =>
        val tie=if(admitted) "1" else "NULL"
        assertEquals(Sql.exec(c,s"UPDATE ch_search_chunks SET ordinal=$tie WHERE generation=? AND ordinal=0",parent),1)
        val count=Sql.one(c,s"SELECT count(*) FROM ch_search_chunks s WHERE s.session_id=? AND ${GenerationRows.publishedPiece("s")}",line.session)(_.getInt(1))
        assertEquals(count,Some(if(admitted) 6 else 5))
      }
      val a=f.startTransitionProfile(next)._1; val l=switchLane(a); new HeldRestoreSwitch(l).install(prepared(l,line.session))
      if(admitted) only(a,line.session,6,HeldSearchVerify.Result.HeldResolvedPrefix)
      else assertEquals(run(a)._2.map(_.result),List(HeldSearchVerify.Result.Legacy(HeldPiecesProof.Reason.Posting)))
    }
  }

  test("a reverse-only inherited posting cannot hide behind six verified logical slots") {
    PostgresPiecesPreparationFixture.use(config,SpaceForm.Piece) { f =>
      val line=new PiecesCarryFixture.Line(f,config,components,Vector(4,6),true)
      val root=line.next(1); assert(f.withoutPreparation(f.archive.publishProblems(root,line.root(root,4,Vector(0,3)))))
      val parent=line.key.candidate
      val child=line.next(2); assert(f.withoutPreparation(f.archive.publishProblems(child,line.child(child,6,Vector.empty,Vector.empty))))
      val a=f.startTransitionProfile(next)._1; val l=switchLane(a); new HeldRestoreSwitch(l).install(prepared(l,line.session))
      val extra=UUID.randomUUID()
      db(a).transaction { c =>
        assertEquals(Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,value,embedding,ordinal)
          SELECT ?,?,jsonb_set(value,'{id}',to_jsonb(?::text)),embedding,99 FROM ch_chunks WHERE generation=? AND ordinal=0""",
          extra,parent,extra.toString,parent),1)
        assertEquals(Sql.exec(c,"""INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,embedding,ordinal)
          SELECT ch.id,g.id,g.session_id,g.revision,g.profile,ch.embedding,0 FROM ch_chunks ch CROSS JOIN ch_generations g WHERE g.id=? AND ch.id=?""",parent,extra),1)
        assertEquals(Sql.one(c,s"SELECT count(*) FROM ch_search_chunks s WHERE s.session_id=? AND ${GenerationRows.publishedPiece("s")}",line.session)(_.getInt(1)),Some(7))
      }
      assertEquals(run(a)._2.map(_.result),List(HeldSearchVerify.Result.Legacy(HeldPiecesProof.Reason.Posting)))
      assertEquals(db(a).transaction(c => Sql.one(c,"SELECT 1 FROM ch_search_chunks WHERE id=?",extra)(_.getInt(1))),Some(1))
    }
  }
}
