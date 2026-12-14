package chronicle

final class PostgresHeldOmissionTest extends HeldOmissionContract(PostgresPiecesPreparationFixture,HeldOmissionDamageFixture.postgres) with SeparatelyStoredHeldOmissionMapping with PendingWriterRecovery {
  def lane(a: SessionArchive)=new PostgresHeldRestoreSwitch(a.asInstanceOf[PostgresArchive].db)
  def omitted(f: PiecesPreparationContract.Fixture,a: SessionArchive,c: Claim): Boolean = {
    val writer=new PostgresArchive(a.asInstanceOf[PostgresArchive].db,next) { override protected def piecesCountLimit=0 }
    writer.publishProblems(c,PiecesPreparationContract.rows(c,1,List(3d,4d,0d)))
  }
  def holdWriter(a: SessionArchive,id: java.util.UUID)(work: => Unit): Unit=a.asInstanceOf[PostgresArchive].db.transaction { c =>
    require(Sql.one(c,"SELECT 1 FROM ch_sources WHERE id=? FOR NO KEY UPDATE",id)(_.getInt(1)).nonEmpty); work
  }
  def changePublishedCount(a: SessionArchive,id: java.util.UUID,generation: java.util.UUID,before: Int,after: Int): Unit =
    a.asInstanceOf[PostgresArchive].db.transaction { c =>
      assertEquals(Sql.one(c,"SELECT published FROM ch_sources WHERE id=? FOR NO KEY UPDATE",id)(_.getObject(1,classOf[java.util.UUID])),Some(generation))
      assertEquals(Sql.exec(c,"UPDATE ch_generation_lineage SET pieces=? WHERE generation=? AND pieces=?",after,generation,before),1)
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
  for(column <- List("attempt","stage_id","absent stage")) test(s"a receipt cannot stand for a different physical $column") { plant { (f,a,c,h) =>
    val db=a.asInstanceOf[PostgresArchive].db; val l=lane(a); val r=new HeldRestoreSwitch(l).install(h)
    db.transaction { conn =>
      val replacement=java.util.UUID.randomUUID()
      val n=if(column=="attempt") Sql.exec(conn,"UPDATE ch_held_restore_preparation SET attempt=? WHERE session_id=? AND attempt=?",replacement,c.sessionId,r.at.attempt)
        else if(column=="absent stage") Sql.exec(conn,"UPDATE ch_held_restore_preparation SET checkpoint=jsonb_set(checkpoint,'{stage}','null'::jsonb) WHERE session_id=? AND attempt=?",c.sessionId,r.at.attempt)
        else Sql.exec(conn,"UPDATE ch_held_restore_preparation SET stage_id=? WHERE session_id=? AND attempt=?",replacement.toString,c.sessionId,r.at.attempt)
      assertEquals(n,1)
    }
    assertEquals(intercept[StorageFailure](omitted(f,a,c)).failureClass,StorageFailureClass.ConflictWithWriter)
    assertEquals(f.archive.session(PiecesPreparationContract.Owner,c.sessionId).view.generationId,Some(r.binding.source.generation))
    assertEquals(l.read(c.sessionId,None)(_.index.manifestHead(c.sessionId.toString)),Some(r.head))
  }}
  test("a rival sealed attempt at the same pointer and pin is not the unchanged rollback state") { plant { (f,a,c,h) =>
    val db=a.asInstanceOf[PostgresArchive].db; val l=lane(a); val installed=new HeldRestoreSwitch(l).install(h)
    val original=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("disconnected"))
    val stopped=new IllegalStateException("stop the rival after preparing")
    val rival=new PostgresArchive(db,next) { override protected def installPreparedPieces(work: => Unit): Unit=throw stopped }
    val error=intercept[StorageFailure](lose(f,a,c,false,original)(() => {
      val key=PiecesPreparationJournal.Key(c.sessionId,f.staged(c)); val before=f.joined((j,_) => j.latest(key).get)
      assert(intercept[IllegalStateException](rival.publishProblems(c,PiecesPreparationContract.rows(c,1,List(3d,4d,0d)))) eq stopped)
      val after=f.joined((j,_) => j.latest(key).get)
      assert(after.number>before.number); assertEquals(after.state,PiecesPreparationJournal.State.Sealed)
    }))
    assert(error eq original); assertEquals(l.read(c.sessionId,None)(_.index.manifestHead(c.sessionId.toString)),Some(installed.head))
  }}
  test("a proof-only reader cannot veto ordinary omission of a sealed but uninstalled predecessor") { plant { (f,a,c,h) =>
    val db=a.asInstanceOf[PostgresArchive].db; val id=c.sessionId
    // This actual proof transaction holds its checkpoint, not the source's publication lock.
    new PostgresHeldPiecesProof(db).unit(id,false) { v =>
      require(v.checkpoint().exists(_.cursor.attempt==h.row.seal.attempt))
      assert(omitted(f,a,c))
    }
    assertEquals(f.transitionJob(c.jobId).state,chronicle.api.JobState.Complete)
  }}
}
