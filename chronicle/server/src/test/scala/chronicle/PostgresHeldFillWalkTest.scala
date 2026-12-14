package chronicle

final class PostgresHeldFillWalkTest extends HeldFillWalkContract(PostgresPiecesPreparationFixture) {
  def lane(a: SessionArchive): HeldFillWalk.Lane=new PostgresHeldFillWalk(a.asInstanceOf[PostgresArchive].db)
  protected def mixedInstall(a: SessionArchive): HeldMixedInstallFixture=HeldMixedInstallFixture.postgres(a)
  protected def nativePointer(a: SessionArchive,id: java.util.UUID): Option[java.util.UUID]=a.asInstanceOf[PostgresArchive].db.transaction { c =>
    Sql.one(c,"SELECT published FROM ch_sources WHERE id=?",id)(r => Option(r.getObject(1,classOf[java.util.UUID]))).flatten
  }
  protected def installForeign(f: PiecesPreparationContract.Fixture,plant: HeldMixedInstallFixture.ForeignInstall): Unit=HeldMixedInstallFixture.genericForeignInstall(f,plant)
  protected def postingPresent(a: SessionArchive,id: java.util.UUID): Boolean=a.asInstanceOf[PostgresArchive].db.transaction(c =>
    Sql.one(c,"SELECT 1 FROM ch_search_chunks WHERE id=?",id)(_.getInt(1)).nonEmpty)
  protected def generationRetired(a: SessionArchive,generation: java.util.UUID): Boolean=a.asInstanceOf[PostgresArchive].db.transaction(c =>
    Sql.one(c,"SELECT retired FROM ch_generations WHERE id=?",generation)(_.getBoolean(1)).get)
  // These two journals intentionally have no source FK. A reset of just the product sources
  // leaves previous cases' discoveries behind; isolate the whole inventory on the owned DB.
  override def fixture(work: PiecesPreparationContract.Fixture => Unit): Unit=super.fixture { f =>
    val db=f.archive.asInstanceOf[PostgresArchive].db
    def reset(): Unit=db.transaction(c => { Sql.exec(c,"TRUNCATE ch_held_pieces_proof, ch_held_restore_preparation"); () })
    reset(); try work(f) finally reset()
  }
  def dropPosting(a: SessionArchive,id: java.util.UUID): Unit=a.asInstanceOf[PostgresArchive].db.transaction(c =>
    assertEquals(Sql.exec(c,"DELETE FROM ch_search_chunks WHERE id=?",id),1))
  def rawClearPointer(a: SessionArchive,id: java.util.UUID): Unit=a.asInstanceOf[PostgresArchive].db.transaction { c =>
    assertEquals(Sql.exec(c,"UPDATE ch_sources SET published=NULL WHERE id=? AND published IS NOT NULL",id),1)
  }
  for((admitted,prior) <- List(true->"fresh",false->"fresh",true->"sealed",false->"sealed",false->"installed"))
    test(s"$prior: walk uses forward legacy admission for an inherited ${if(admitted) "non-slot" else "NULL"} tie") {
    fixture { f =>
      val line=new PiecesCarryFixture.Line(f,config,List(3d,4d,0d),Vector(4,6),true)
      val root=line.next(1); assert(f.withoutPreparation(f.archive.publishProblems(root,line.root(root,4,Vector(0,3)))))
      val parent=line.key.candidate
      val child=line.next(2); assert(f.withoutPreparation(f.archive.publishProblems(child,line.child(child,6,Vector.empty,Vector.empty))))
      f.archive.asInstanceOf[PostgresArchive].db.transaction { c =>
        val tie=if(admitted) "1" else "NULL"
        assertEquals(Sql.exec(c,s"UPDATE ch_search_chunks SET ordinal=$tie WHERE generation=? AND ordinal=0",parent),1)
        assertEquals(Sql.one(c,s"SELECT count(*) FROM ch_search_chunks s WHERE s.session_id=? AND ${GenerationRows.publishedPiece("s")}",line.session)(_.getInt(1)),Some(if(admitted) 6 else 5))
      }
      val a=f.startTransitionProfile(next)._1; val l=lane(a); val id=line.session
      val command=new PostgresHeldRestoreSwitch(a.asInstanceOf[PostgresArchive].db)
      val weak=Option.when(prior!="fresh")(HeldSearchVerifyContract.prepare(command,id,8).asInstanceOf[HeldRestorePreparation.Outcome.Prepared])
      val installed=weak.filter(_ => prior=="installed").map(h => new HeldRestoreSwitch(command).install(h).head)
      val results=scala.collection.mutable.ListBuffer.empty[HeldFillWalk.Result]
      import cats.effect.unsafe.implicits.global
      val complete=HeldFillWalk.run(l,1,128,1)((_,r) => {results+=r; ()}).unsafeRunSync()
      val (clean,findings)=verify(l)
      if(admitted) {
        assert(complete && clean); assertEquals(results.toList,List(HeldFillWalk.Result.Installed))
        val row=l.switch.read(id,None)(_.journal.current.get)
        weak.foreach(h => assertNotEquals(row.cursor.attempt,h.row.cursor.attempt))
        assertEquals(scan(l)(id),HeldFillWalk.Result.RestoredCurrent)
      } else {
        assert(!complete && !clean,findings.toString)
        assertEquals(results.toList,List(HeldFillWalk.Result.UnprovedAdmission(id,HeldPiecesProof.Reason.Posting)))
        assertEquals(l.switch.read(id,None)(_.index.manifestHead(id.toString)),installed)
      }
    }
  }
  test("an orphan proof-only key beyond the source directory is revisited after restart") {
    fixture { f =>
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
  test("an exclusive restore seek skips a deep history in one session prefix") {
    fixture { f =>
      val (id,_)=publish(f,2); val a=f.startTransitionProfile(next)._1; val l=lane(a)
      val h=HeldSearchVerifyContract.prepare(l.switch,id,8).asInstanceOf[HeldRestorePreparation.Outcome.Prepared]
      val tail=java.util.UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff")
      val db=a.asInstanceOf[PostgresArchive].db
      db.transaction { c =>
        val history=512
        assertEquals(Sql.exec(c,"UPDATE ch_held_restore_preparation SET ordinal=? WHERE session_id=? AND attempt=?",history+1,id,h.row.cursor.attempt),1)
        assertEquals(Sql.exec(c,"""INSERT INTO ch_held_restore_preparation(session_id,attempt,ordinal,epoch,version,checkpoint)
          SELECT r.session_id,gen_random_uuid(),n,r.epoch,r.version,r.checkpoint FROM ch_held_restore_preparation r,generate_series(1,?) n
          WHERE session_id=? AND attempt=?""",history,id,h.row.cursor.attempt),history)
        assertEquals(Sql.exec(c,"""INSERT INTO ch_held_restore_preparation(session_id,attempt,ordinal,epoch,version,checkpoint)
          SELECT ?,gen_random_uuid(),1,epoch,version,checkpoint FROM ch_held_restore_preparation WHERE session_id=? AND attempt=?""",tail,id,h.row.cursor.attempt),1)
        Sql.exec(c,"ANALYZE ch_held_restore_preparation")
        val (sql,args)=PostgresHeldFillWalk.keys(Some(id),1)
        Sql.rows(c,"EXPLAIN (ANALYZE, BUFFERS, TIMING OFF) "+sql,args*)(_.getString(1)).foreach(println)
      }
      assertEquals(l.seek(None,1),List(id)); assertEquals(l.seek(Some(id),1),List(tail)); assertEquals(l.seek(Some(tail),1),Nil)
    }
  }
}
