package chronicle

final class PostgresHeldRestorePreparationTest extends HeldRestorePreparationContract(PostgresPiecesPreparationFixture) {
  def lane(a: SessionArchive)=new PostgresHeldRestorePreparation(a.asInstanceOf[PostgresArchive].db)
  def maintenance(a: SessionArchive): Unit = { import cats.effect.unsafe.implicits.global; val m=new PostgresMaintenance(a.asInstanceOf[PostgresArchive].db.maintenance,logstage.IzLogger()); (m.sweepStaged *> m.collectIndex).unsafeRunSync() }
  def ordinals(a: SessionArchive,g: java.util.UUID,n: Int) = {
    a.asInstanceOf[PostgresArchive].db.transaction { c => Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=CASE ordinal WHEN 1 THEN NULL WHEN 2 THEN 31 ELSE ordinal END WHERE generation=?",g) }
    Vector.tabulate(n) { case 1 => None; case 2 => Some(31); case i => Some(i) }
  }
  def firstPart(a: SessionArchive,token: ponygirls.retrieval.StageToken): () => Boolean = {
    val db=a.asInstanceOf[PostgresArchive].db
    val ns=java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(token.namespace.getBytes(java.nio.charset.StandardCharsets.UTF_8))
    val part=db.transaction(c => Sql.one(c,"SELECT part FROM pony_retrieval_mf_ranges WHERE namespace=? AND token=? AND first=0",ns,token.id)(_.getString(1)).get)
    () => db.transaction(c => Sql.one(c,"SELECT 1 FROM pony_retrieval_mf_pieces WHERE namespace=? AND part=? AND slot=0",ns,part)(_ => true).nonEmpty)
  }
  def damagePosting(a: SessionArchive,chunk: java.util.UUID): Unit = a.asInstanceOf[PostgresArchive].db.transaction(c => assertEquals(Sql.exec(c,"DELETE FROM ch_search_chunks WHERE id=?",chunk),1))

  def clearDisabledTarget(a: SessionArchive): Unit=a.asInstanceOf[PostgresArchive].db.transaction { c => Sql.exec(c,"DELETE FROM ch_owner_targets WHERE owner=?",PiecesPreparationContract.Owner); () }
  def changeHeldLeaf(a: SessionArchive,id: java.util.UUID): () => (() => Unit) = {
    val db=a.asInstanceOf[PostgresArchive].db
    def original(): Unit=db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=NULL WHERE id=? AND ordinal=0",id),1))
    original()
    () => { db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=0 WHERE id=? AND ordinal IS NULL",id),1)); () => original() }
  }
  test("creator refuses a locked source and cannot revive it after purge") { fixture({ (f,h,a,l) =>
    val db=a.asInstanceOf[PostgresArchive].db; val p=new HeldRestoreWriter(l)
    val before=p.open(h.id).asInstanceOf[HeldRestorePreparation.Outcome.More].cursor
    db.transaction { c =>
      assert(Sql.one(c,"SELECT id FROM ch_sources WHERE id=? FOR UPDATE",h.id)(_ => true).contains(true))
      assertEquals(intercept[StorageFailure](p.advance(before,1)).failureClass,StorageFailureClass.ConflictWithWriter)
    }; f.purgeFilled(h.id); assertEquals(p.advance(before,1),HeldRestorePreparation.Outcome.Stale)
    assert(!f.readIndex((i,_) => i.incarnation(h.id.toString)).live)
  })}
  for(commit <- List(true,false)) test(s"purge waits on the preparing backend through commit=$commit") { fixture({ (f,h,a,_) =>
    val db=a.asInstanceOf[PostgresArchive].db; val l=new PostgresHeldRestorePreparation(db)
    val p=new HeldRestoreWriter(l); val old=p.open(h.id).asInstanceOf[HeldRestorePreparation.Outcome.More].cursor
    val rollback=new IllegalStateException("roll back lock holder"); var purging=Option.empty[java.util.concurrent.Future[Unit]]
    def run(): Unit = db.searchUnits.writeJoined { (c,_,pieces,_) => l.joined(c,h.id,pieces,false) { _ =>
      val pid=Sql.one(c,"SELECT pg_backend_pid()")(_.getInt(1)).get
      val contender=new java.util.concurrent.CompletableFuture[Int]
      purging=Some(UploadHooks.started("purging-through-restore") {
        db.searchUnits.writeOwner { (connection,pending) =>
          contender.complete(Sql.one(connection,"SELECT pg_backend_pid()")(_.getInt(1)).get)
          val owner=PiecesPreparationContract.Owner
          val owning=new PostgresOwnerMutations.Owning(connection,owner,db,pending)
          owning.mutex(owner); assert(owning.purge(h.id))
        }
      }._2)
      val waiting=UploadHooks.outcome(contender); assertNotEquals(waiting,pid)
      assert(UploadHooks.await(Sql.one(c,"SELECT ?=ANY(pg_blocking_pids(?))",pid,waiting)(_.getBoolean(1)).get))
      if(!commit) throw rollback
    }}
    try { if(commit) run() else assert(intercept[IllegalStateException](run()) eq rollback) } finally purging.foreach(UploadHooks.outcome)
    assertEquals(p.open(h.id),HeldRestorePreparation.Outcome.Absent); assertEquals(p.advance(old,1),HeldRestorePreparation.Outcome.Stale)
  })}
}
