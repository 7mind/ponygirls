package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.JobState
import java.lang.reflect.{InvocationTargetException,Method,Proxy}
import java.sql.{Connection,PreparedStatement,ResultSet}
import java.util.{Properties,UUID}
import java.util.concurrent.{Callable,CountDownLatch,Executors,TimeUnit}
import scala.util.Using
import scala.concurrent.duration.*
import ponygirls.runtime.JdbcConnectionFactory
import ponygirls.retrieval.*

final class PostgresPiecesFillTest extends PiecesFillContract(PostgresPiecesPreparationFixture) {
  test("installing a fill after the child's head check costs only one ordinary repeat") {
    PostgresPiecesPreparationFixture.overtakenDescription()
  }
  test("only the first checkpoint takes a source key-share, without blocking source writers") {
    PostgresPiecesPreparationFixture.fillCheckpointLocks()
  }
  test("a source held for update refuses the first fill checkpoint before index mutation") {
    PostgresPiecesPreparationFixture.fillSourceBusy()
  }
  test("a duplicate storage slot is held after reading only a bounded page") {
    PostgresPiecesPreparationFixture.fillDuplicateSlot()
  }
  test("a child switch before the first fill mutation makes the parent fill stale") {
    PostgresPiecesPreparationFixture.overtakenFill()
  }
  test("a busy retrieval guard with an unchanged point is retryable") {
    PostgresPiecesPreparationFixture.fillGuardBusy()
  }
  test("a purge between pointer and header reads makes the fill stale and then absent") {
    PostgresPiecesPreparationFixture.fillPurgedBeforeHeader()
  }
  test("later checkpoint contention uses the fill's own committed incarnation") {
    PostgresPiecesPreparationFixture.contendedLaterFill()
  }
  test("a conflicting purge rolls back and can proceed after the fill unit") {
    PostgresPiecesPreparationFixture.purgeDuringFill()
  }
  test("a conflicting child switch rolls back and can proceed after the fill unit") {
    PostgresPiecesPreparationFixture.childSwitchDuringFill()
  }
  test("valid lineage coverage crosses bounded membership pages") {
    PostgresPiecesPreparationFixture.fillPagedMembership()
  }
  test("a purge waits for an ordinary preparation unit before detaching") {
    PostgresPiecesPreparationFixture.purgeDuringOrdinaryPreparation()
  }
  test("legacy null ranking ordinals are held without rewriting storage order") {
    PostgresPiecesPreparationFixture.nonDenseFill()
  }
  test("fill omissions cannot name a profile refusal or a detachment") {
    PostgresPiecesPreparationFixture.refuseInvalidFillOmissions()
  }
  test("pre-fill journal rows preserve their claimed authority, seal, carry and withdrawal") {
    PostgresPiecesPreparationFixture.upgradeFillJournal()
  }
}

object PostgresPiecesFillMeasurement {
  def main(args: Array[String]): Unit = PostgresPiecesPreparationFixture.measureFill()
}

final class PostgresPiecesCarryTest extends PiecesCarryContract(PostgresPiecesPreparationFixture) {
  test("a different finite stored origin vector cannot be carried into a new version") {
    PostgresPiecesPreparationFixture.corruptOriginVector()
  }
  test("parent sample capacity with a failed rollback does not fall back to whole staging") {
    PostgresPiecesPreparationFixture.uncleanParentSample()
  }
}

final class PostgresPiecesPreparationTest extends PiecesPreparationContract(PostgresPiecesPreparationFixture) with SwitchReachesFinalCompletionInsideGuardedScope {
  test("a joined reader still sees the previous publication after install, until the switch commits") {
    PostgresPiecesPreparationFixture.beforeSwitchCommit()
  }
  test("a singleton refusal cannot mark a rewritten candidate unindexable") {
    PostgresPiecesPreparationFixture.capacityRewrite()
  }
  test("preparation preflight reads do not exclude a staged writer") {
    PostgresPiecesPreparationFixture.pageDoesNotHoldWriteLock()
  }
  test("candidate table prelude keeps the publication timeout rather than the ordinary statement bound") {
    PostgresPiecesPreparationFixture.candidateTimeout()
  }
  test("singleton capacity with a failed rollback does not journal an omission") {
    PostgresPiecesPreparationFixture.uncleanCapacity()
  }
  test("claim expiry between candidate pages does not hide a failed staging rollback") {
    PostgresPiecesPreparationFixture.uncleanStagingLoss()
  }
  test("a committed proof readback with a failed mode reset retains the parent-status refusal") {
    PostgresPiecesPreparationFixture.uncleanProofReadback()
  }
  test("preparation does not wait on a rebuild while start waits for the chunks table") {
    PostgresPiecesPreparationFixture.lockOrder()
  }
  test("an earlier W rewrite cannot delete chunks after a concurrent rewrite seals") {
    PostgresPiecesPreparationFixture.delayedRewrite()
  }
  test("an older P3 cannot switch a rewritten stage paused after P2") {
    PostgresPiecesPreparationFixture.rewrittenP2()
  }
  test("the first journal insert refuses a locked source and preparation can resume") {
    PostgresPiecesPreparationFixture.journalSourceLock()
  }
  for((count,tags) <- List((104,8),(2643,104),(20000,104))) test(s"768 dimensions: sealed whole preparation of $count pieces and $tags generated tags") {
    PostgresPiecesPreparationFixture.large(count,tags)
  }
}

object PostgresPiecesCarryMeasurement {
  def main(args: Array[String]): Unit = PostgresPiecesPreparationFixture.measureCarry(args.map(_.toInt).toSet)
}

private object PostgresPiecesPreparationFixture extends PiecesPreparationContract.Backend {
  val forms=List(SpaceForm.Piece,SpaceForm.Text)
  val pieceCountSealCursor=true
  import PiecesPreparationContract.{Owner,ReaderFault,Step,SwitchStop,WidePiece}
  import PiecesPreparationJournal.Journal

  def use(config: Config,form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    instrumented(config,form)((fixture,_,_) => work(fixture))

  private def instrumented(config: Config,form: SpaceForm)(work: (Fixture,PostgresStore,Probe) => Unit): Unit =
    PostgresAdapter.database(config,form) { store =>
      val probe=new Probe
      Using.resource(Database.withFactory(config,store.catalog,probe)) { db =>
        val fixture=new Fixture(store,db,probe)
        // Startup projection of existing admission is a separate unit. These search oracles use a live admitted reader.
        fixture.joined((_,index) => index.setAdmissionEnabled(Owner,true))
        work(fixture,store,probe)
      }
    }

  def corruptOriginVector(): Unit = {
    import munit.Assertions.*
    import PiecesCarryFixture.{Line,Trace,OrdinaryVector,config as settings}
    val config=settings
    instrumented(config,SpaceForm.Piece) { (f,store,_) =>
      val line=new Line(f,config,OrdinaryVector,Vector(200,206),true)
      val parent=line.next(1)
      assert(f.archive.publishProblems(parent,line.root(parent,200,Vector(193))))
      val pin=line.head.get.pin
      val child=line.next(2)
      val rows=line.child(child,206,Vector.empty,Vector.empty)
      val source=line.session.toString
      val before=f.heldIndex(_.manifestPieces(source,pin,0,1)).head
      store.changePiecesOriginVector(pin,"[0.125,0.5,0.25]")
      val changed=f.heldIndex(_.manifestPieces(source,pin,0,1)).head
      assert(changed.hasVector)
      assertNotEquals(changed.digest,before.digest)
      val trace=new Trace(47)
      val error=intercept[StorageFailure](f.traceCarry(trace)(f.archive.publishProblems(child,rows)))
      assertEquals(StorageFailure.classOf(error),Some(StorageFailureClass.Fault))
      assertEquals(line.view.revision,1)
      assertEquals(line.head.map(_.pin),Some(pin))
      assert(trace.begins.isEmpty)
    }
  }

  def beforeSwitchCommit(): Unit = {
    import PiecesPreparationContract.{claim as take,request,rows}
    import PiecesPreparationJournal.{Key,Receipt}
    import munit.Assertions.*
    val config=Fixtures.config()
    instrumented(config,SpaceForm.Piece) { (f,store,_) =>
      val source=request(1,None,0)
      val id=f.archive.ingest(Owner,source).sessionId
      val vector=List(1.0,0.0,0.0)
      val first=take(f,config)
      assert(f.archive.publishProblems(first,rows(first,1,vector)))
      val original=f.archive.session(Owner,id).view.generationId.get
      f.archive.ingest(Owner,request(2,Some(source.source),1))
      val next=take(f,config)
      var candidate=Option.empty[UUID]
      def see(k: UUID,published: UUID,job: JobState,n: Int): Unit = store.db.searchUnits.readJoined { (c,_,pieces,_) =>
        val record=pieces.manifestRecords(None,16).find(_.source==id.toString).get
        assertEquals(record.chunkCount,n)
        assertEquals(Sql.one(c,"SELECT published FROM ch_sources WHERE id=?",id)(_.getObject(1,classOf[UUID])),Some(published))
        assertEquals(Sql.one(c,"SELECT state FROM ch_jobs WHERE id=?",next.jobId)(_.getString(1)),Some(job.toString))
        val journal=new PostgresPiecesPreparation(c)
        val current=journal.history(Key(id,published)).last
        assertEquals(current.receipt,Some(Receipt.Installed(record.head.pin)))
        assertEquals(record.digest,current.appended.digest)
        val staged=journal.history(Key(id,k)).last
        assertEquals(staged.receipt,Option.when(k==published)(Receipt.Installed(record.head.pin)))
      }
      assert(f.atSwitch(SwitchStop.Written)(() => {
        candidate=Some(f.staged(next))
        see(candidate.get,original,JobState.Running,1)
      })(f.archive.publishProblems(next,rows(next,1,vector))))
      see(candidate.get,candidate.get,JobState.Complete,2)
    }
  }

  def capacityRewrite(): Unit = {
    import PiecesPreparationContract.{claim as take,request,rows}
    import PiecesPreparationJournal.{Key,State}
    import munit.Assertions.*
    val config=Fixtures.config()
    instrumented(config,SpaceForm.Piece) { (f,store,probe) =>
      f.archive.ingest(Owner,request(1,None,0))
      val claim=take(f,config)
      val offered=rows(claim,1,List(1.0,0.0,0.0))
      val stopped=new RuntimeException("stop after begin")
      assert(intercept[RuntimeException] {
        f.readWithFault(ReaderFault.Oversized)(f.afterCommit(() => throw stopped)(f.archive.publishProblems(claim,offered)))
      } eq stopped)
      val key=Key(claim.sessionId,f.staged(claim))
      def history=f.joined((journal,_) => journal.history(key))
      val earlier=history.last
      assert(earlier.stage.nonEmpty)
      var rewritten=false
      probe.rolledBack=() => {
        assert(!rewritten)
        rewritten=true
        probe.fault=None
        // The rejected leaf's preparation is rolled back. A different lane now does W and real P2/P3
        // under the same claim/generation, then rolls back its own preparation before its journal write.
        store.postgres.discardCheckpoints(claim,IndexingStage.Embedding,0)
        val stop=new Probe
        val failure=RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
        stop.statement=sql => if(sql.startsWith("INSERT INTO ch_pieces_preparation")) throw failure
        Using.resource(Database.withFactory(config,store.catalog,stop)) { db =>
          val replay=new PostgresArchive(db,config)
          assertEquals(intercept[StorageFailure](replay.publishProblems(claim,offered)).failureClass,StorageFailureClass.DeadlineExceeded)
        }
      }
      // The old call must not switch another write identity, even if its preparation would now succeed.
      try assertEquals(intercept[StorageFailure](f.readWithFault(ReaderFault.Oversized)(f.archive.publishProblems(claim,offered))).failureClass,
        StorageFailureClass.ConflictWithWriter)
      finally probe.rolledBack=() => ()
      assert(rewritten)
      val after=history
      assertEquals(after,Vector(earlier))
      assert(f.archive.publishProblems(claim,offered))
      assertEquals(history.head,earlier)
      assertNotEquals(history.last.version,earlier.version)
      assertEquals(history.last.state,State.Sealed)
    }
  }

  def pageDoesNotHoldWriteLock(): Unit = {
    import PiecesPreparationContract.{claim as take,request,rows}
    import munit.Assertions.*
    val config=Fixtures.config()
    instrumented(config,SpaceForm.Piece) { (f,store,probe) =>
      f.archive.ingest(Owner,request(2,None,0))
      val claim=take(f,config)
      var otherWriter=Option.empty[Either[Option[StorageFailureClass],Boolean]]
      probe.statement=sql => if(otherWriter.isEmpty && sql.startsWith("WITH slots AS MATERIALIZED")) {
        val generation=f.staged(claim)
        otherWriter=Some(try Right(store.db.transaction(c => Sql.one(c,
          "SELECT 1 FROM ch_staged_generations WHERE generation=? FOR NO KEY UPDATE NOWAIT",generation)(_ => true).contains(true)))
          catch { case failure: StorageFailure => Left(StorageFailure.classOf(failure)) })
      }
      try assert(f.archive.publishProblems(claim,rows(claim,1,List(1.0,0.0,0.0))))
      finally probe.statement=_ => ()
      assertEquals(otherWriter,Some(Right(true)))
    }
  }

  def candidateTimeout(): Unit = {
    import PiecesPreparationContract.{claim as take,request,rows}
    import munit.Assertions.*
    val base=Fixtures.config()
    val config=base.copy(databaseLimits=base.databaseLimits.copy(statementTimeout=1.second,lockTimeout=4.seconds),
      indexing=base.indexing.copy(publicationStatementTimeout=Some(5.seconds)))
    instrumented(config,SpaceForm.Piece) { (f,store,probe) =>
      f.archive.ingest(Owner,request(2,None,0))
      val claim=take(f,config)
      val holder=Executors.newSingleThreadExecutor()
      val held=new CountDownLatch(1)
      val waiting=new CountDownLatch(1)
      val trace=new PiecesCarryFixture.Trace(PiecesCarry.WorkingSlots)
      var contender=Option.empty[java.util.concurrent.Future[Unit]]
      trace.beforeRead=() => if(contender.isEmpty) {
        contender=Some(holder.submit(new Callable[Unit] {
          def call(): Unit = store.db.publication { c =>
            Sql.exec(c,"LOCK TABLE ch_chunks IN ACCESS EXCLUSIVE MODE")
            held.countDown()
            assert(waiting.await(10,TimeUnit.SECONDS))
            Sql.one(c,"SELECT pg_sleep(2)")(_ => ()); ()
          }
        }))
        assert(held.await(10,TimeUnit.SECONDS))
      }
      probe.attempting=sql => if(contender.nonEmpty && sql=="LOCK TABLE ch_chunks,ch_search_chunks,ch_sources IN ACCESS SHARE MODE") waiting.countDown()
      try {
        val installed=f.traceCarry(trace)(f.archive.publishProblems(claim,rows(claim,1,List(1.0,0.0,0.0))))
        contender.get.get(10,TimeUnit.SECONDS)
        assert(installed)
      } finally { probe.attempting=_ => (); waiting.countDown(); holder.shutdown(); holder.awaitTermination(10,TimeUnit.SECONDS) }
    }
  }

  def uncleanCapacity(): Unit = {
    import PiecesPreparationContract.{claim as take,request,rows}
    import munit.Assertions.*
    val config=Fixtures.config()
    instrumented(config,SpaceForm.Piece) { (f,_,probe) =>
      val id=f.archive.ingest(Owner,request(1,None,0)).sessionId
      val claim=take(f,config)
      probe.statement=sql => if(sql.contains("INSERT INTO pony_retrieval_mf_parts")) {
        probe.failRollback=true
        throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
      }
      val failure=try intercept[StorageFailure](f.archive.publishProblems(claim,rows(claim,1,List(1.0,0.0,0.0))))
        finally probe.statement=_ => ()
      assertUncleanCapacity(failure)
      val key=PiecesPreparationJournal.Key(id,f.staged(claim))
      assertEquals(f.joined((j,_) => j.latest(key)),None)
      assertEquals(f.archive.session(Owner,id).view.generationId,None)
    }
  }

  private def assertUncleanCapacity(failure: StorageFailure): Unit = {
    import munit.Assertions.*
    assertEquals(failure.failureClass,StorageFailureClass.Fault)
    val refusal=StorageFailure.reported(failure)
    assertEquals(refusal.getCause.asInstanceOf[RetrievalError].reason,Some(UnavailableReason.CapacityExceeded))
    assert(refusal.getSuppressed.exists { case e: ponygirls.runtime.JdbcFailure => e.code=="database-rollback-failed"; case _ => false })
  }

  def uncleanParentSample(): Unit = {
    import munit.Assertions.*
    import PiecesCarryFixture.{Line,Trace,OrdinaryVector,config}
    instrumented(config,SpaceForm.Piece) { (f,_,probe) =>
      val line=new Line(f,config,OrdinaryVector,Vector(200,206),true)
      val parent=line.next(1)
      assert(f.archive.publishProblems(parent,line.root(parent,200,Vector(193))))
      val held=line.head
      val child=line.next(2)
      val trace=new Trace(PiecesCarry.WorkingSlots)
      trace.sample=(_,_,_) => {
        probe.failRollback=true
        throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
      }
      val failure=intercept[StorageFailure](f.traceCarry(trace)(f.archive.publishProblems(child,line.child(child,206,Vector.empty,Vector.empty))))
      assertUncleanCapacity(failure)
      assertEquals(line.history(PiecesPreparationJournal.Key(line.session,f.staged(child))),Vector.empty)
      assertEquals(line.head,held)
      assertEquals(line.view.revision,1)
    }
  }

  def uncleanStagingLoss(): Unit = {
    import PiecesPreparationContract.{claim as take,request,rows}
    import munit.Assertions.*
    val config=Fixtures.config()
    instrumented(config,SpaceForm.Piece) { (f,_,probe) =>
      val count=PiecesPreparation.WorkingRows+1
      val id=f.archive.ingest(Owner,request(count,None,0)).sessionId
      val claim=take(f,config)
      val trace=new PiecesCarryFixture.Trace(PiecesCarry.WorkingSlots)
      var expired=false
      trace.readCommitted=() => if(!expired && trace.legacy.nonEmpty) { f.expire(claim); expired=true }
      // Arm the real rollback probe after the stale read has closed, so it stops the fresh staging check.
      trace.readRefused=() => if(expired) probe.failRollback=true
      val failure=intercept[StorageFailure](f.traceCarry(trace)(f.archive.publishProblems(claim,rows(claim,1,List(1.0,0.0,0.0)))))
      assertEquals(failure.failureClass,StorageFailureClass.Fault)
      assert(expired && !probe.failRollback)
      val staging=StorageFailure.reported(failure)
      assert(staging.getSuppressed.exists {
        case e: ponygirls.runtime.JdbcFailure => e.code=="database-rollback-failed" && e.sqlState.contains("08006")
        case _ => false
      })
      assertEquals(f.joined((j,_) => j.latest(PiecesPreparationJournal.Key(id,f.staged(claim)))),None)
    }
  }

  def uncleanProofReadback(): Unit = {
    import munit.Assertions.*
    import PiecesCarryFixture.{Line,Trace,OrdinaryVector,config}
    instrumented(config,SpaceForm.Piece) { (f,_,probe) =>
      val line=new Line(f,config,OrdinaryVector,Vector(200,206),true)
      val parent=line.next(1)
      assert(f.archive.publishProblems(parent,line.root(parent,200,Vector(193))))
      val held=line.head
      val token=line.history(line.key).last.stage.get
      val child=line.next(2)
      val trace=new Trace(PiecesCarry.WorkingSlots)
      val refused=RetrievalError("stale-claim","refused parent proof")
      trace.status=(stage,read) => if(stage==token) throw refused else read()
      trace.readRefused=() => if(!probe.snapshotResetFailed) probe.failSnapshotReset=true
      val failure=intercept[StorageFailure](f.traceCarry(trace)(f.archive.publishProblems(child,line.child(child,206,Vector.empty,Vector.empty))))
      assert(probe.snapshotResetFailed)
      def evidence(error: Throwable): List[Throwable] =
        error :: (Option(error.getCause).toList++error.getSuppressed.toList).flatMap(evidence)
      val errors=evidence(failure)
      assert(errors.exists {
        case e: ponygirls.runtime.JdbcFailure => e.code=="database-close-failed" && e.sqlState.contains("XX000")
        case _ => false
      })
      assert(errors.exists(_ eq refused))
      assertEquals(line.history(PiecesPreparationJournal.Key(line.session,f.staged(child))),Vector.empty)
      assertEquals(line.head,held)
      assertEquals(line.view.revision,1)
    }
  }

  def lockOrder(): Unit = {
    import PiecesPreparationContract.{claim as take,request,rows}
    import munit.Assertions.*
    val config=Fixtures.config()
    instrumented(config,SpaceForm.Piece) { (f,store,probe) =>
      f.archive.ingest(Owner,request(1,None,0))
      val claim=take(f,config)
      val offered=rows(claim,1,List(1.0,0.0,0.0))
      val target=new CountDownLatch(1)
      val jobs=new CountDownLatch(1)
      val pool=Executors.newFixedThreadPool(2)
      // These two transactions model the locks that confirmed rebuild and start take around their contested writes.
      def rebuild(): Unit = store.db.transaction { c =>
        Sql.exec(c,"SELECT 1 FROM ch_owner_targets WHERE owner=? FOR UPDATE",Owner)
        target.countDown()
        assert(jobs.await(10,TimeUnit.SECONDS))
        Sql.exec(c,"UPDATE ch_jobs SET error=error WHERE id=?",claim.jobId)
        ()
      }
      def start(): Unit = store.db.transaction { c =>
        Sql.exec(c,"LOCK TABLE ch_jobs IN SHARE MODE")
        jobs.countDown()
        Sql.exec(c,"LOCK TABLE ch_chunks IN ACCESS EXCLUSIVE MODE")
        ()
      }
      def waits(relation: String,mode: String): Boolean = store.db.transaction(c => Sql.one(c,
        "SELECT 1 FROM pg_locks WHERE relation=?::regclass AND mode=? AND NOT granted",relation,mode)(_ => true).nonEmpty)
      var workers=List.empty[java.util.concurrent.Future[Unit]]
      val trace=new PiecesCarryFixture.Trace(PiecesCarry.WorkingSlots)
      var prelude=false
      trace.before=() => prelude=true
      probe.statement=sql => if(prelude && sql=="LOCK TABLE ch_chunks,ch_search_chunks,ch_sources IN ACCESS SHARE MODE") {
        workers=List(pool.submit(new Callable[Unit] { def call(): Unit = rebuild() }))
        assert(target.await(10,TimeUnit.SECONDS))
        workers=pool.submit(new Callable[Unit] { def call(): Unit = start() })::workers
        val deadline=10.seconds.fromNow
        while(deadline.hasTimeLeft() && !(waits("ch_chunks","AccessExclusiveLock") && waits("ch_jobs","RowExclusiveLock"))) { () }
        assert(waits("ch_chunks","AccessExclusiveLock") && waits("ch_jobs","RowExclusiveLock"))
      }
      try {
        val refused=intercept[StorageFailure](f.traceCarry(trace)(f.archive.publishProblems(claim,offered)))
        assertEquals(refused.failureClass,StorageFailureClass.ConflictWithWriter)
        workers.foreach(_.get(10,TimeUnit.SECONDS))
        probe.statement=_ => ()
        assert(f.archive.renew(claim,300))
        assert(f.archive.publishProblems(claim,offered))
      } finally pool.shutdownNow()
    }
  }

  def delayedRewrite(): Unit = {
    import PiecesPreparationContract.{claim as take,request,rows}
    import PiecesPreparationJournal.{Key,State}
    import munit.Assertions.*
    val config=Fixtures.config()
    instrumented(config,SpaceForm.Piece) { (f,store,_) =>
      val id=f.archive.ingest(Owner,request(1,None,0)).sessionId
      val c=take(f,config)
      val offered=rows(c,1,List(1.0,0.0,0.0))
      val stop=new RuntimeException("leave a staged P3 to invalidate")
      assert(intercept[RuntimeException](f.afterCommit(() => throw stop)(f.archive.publishProblems(c,offered))) eq stop)
      val generation=f.staged(c)
      f.archive.discardCheckpoints(c,IndexingStage.Embedding,0)
      val probe=new Probe
      val deleted=new RuntimeException("a destructive rewrite batch committed")
      probe.rewriteCommitted=() => throw deleted
      def chunks: Int = store.db.transaction(t => Sql.one(t,"SELECT count(*) FROM ch_chunks WHERE generation=?",generation)(_.getInt(1)).get)
      def latest=f.joined((j,_) => j.history(Key(id,generation))).last
      val before=latest
      var prepared=Option.empty[PiecesPreparationJournal.Attempt]
      Using.resource(Database.withFactory(config,store.catalog,probe)) { earlier =>
        val a=new PostgresArchive(earlier,config) {
          override protected def beforePiecesRewrite(): Unit = {
            // A has its invalid tuple from P0 but has not opened a rewrite transaction. On a separate
            // archive, run B to its committed seal and stop before its switch; then let A try its delete.
            val sealedStop=new RuntimeException("B sealed before A's delayed batch")
            assert(intercept[RuntimeException] {
              f.afterCommit(() => if(latest.state==State.Sealed && latest!=before) {
                prepared=Some(latest)
                throw sealedStop
              })(f.archive.publishProblems(c,offered))
            } eq sealedStop)
            assertEquals(chunks,1)
          }
        }
        val failure=scala.util.Try(a.publishProblems(c,offered)).failed.get
        assertEquals(chunks,1,"delayed rewrite removed pieces of the sealed stage")
        assertEquals(StorageFailure.classOf(failure),Some(StorageFailureClass.ConflictWithWriter),failure.toString)
      }
      val held=prepared.get
      assertEquals(latest,held)
      assert(f.afterCommit(() => assertEquals(latest,held))(f.archive.publishProblems(c,offered)))
      assertEquals(latest.stage,held.stage)
      assertEquals(f.archive.pageChunks(Owner,id,0,1,None).total,1)
      assertEquals(f.job(c.jobId),JobState.Complete)
    }
  }

  def rewrittenP2(): Unit = {
    import PiecesPreparationContract.{claim as take,request,rows}
    import munit.Assertions.*
    val config=Fixtures.config()
    instrumented(config,SpaceForm.Piece) { (f,store,_) =>
      val count=PiecesPreparation.WorkingRows+23
      val session=f.archive.ingest(Owner,request(count,None,0)).sessionId
      val claim=take(f,config)
      val original=rows(claim,1,List(1.0,0.0,0.0))
      val rewritten=rows(claim,1,List(0.0,1.0,0.0))
      val ready=new CountDownLatch(1)
      val proceed=new CountDownLatch(1)
      val pool=Executors.newSingleThreadExecutor()
      val replayProbe=new Probe
      try Using.resource(Database.withFactory(config,store.catalog,replayProbe)) { db =>
        val replayArchive=new PostgresArchive(db,config)
        var replay=Option.empty[java.util.concurrent.Future[Boolean]]
        def searchRows(generation: UUID): Int = store.db.transaction(c => Sql.one(c,
          "SELECT count(*) FROM ch_search_chunks WHERE generation=?",generation)(_.getInt(1)).get)
        var generation=Option.empty[UUID]
        try {
          def switched=f.afterCommit(() => if(replay.isEmpty) {
            val candidate=f.staged(claim)
            generation=Some(candidate)
            assertEquals(searchRows(candidate),count)
            replayProbe.stagedCommit=() => {
              val complete=store.db.transaction(c => Sql.one(c,"""SELECT 1 FROM ch_staged_generations WHERE generation=?
                AND phase='Pieces' AND NOT coalesce((resume->>'invalid')::boolean,false)
                AND (resume->>'step')::int=(resume->>'steps')::int""",candidate)(_ => true).nonEmpty)
              if(complete && ready.getCount!=0L) {
                Check(searchRows(candidate)==0,"test","rewritten P2 must be paused before P3")
                ready.countDown()
                Check(proceed.await(10,TimeUnit.SECONDS),"test","original publisher did not finish its switch")
              }
            }
            f.competing.discardCheckpoints(claim,IndexingStage.Embedding,0)
            replay=Some(pool.submit(new Callable[Boolean] { def call(): Boolean = replayArchive.publishProblems(claim,rewritten) }))
            assert(ready.await(10,TimeUnit.SECONDS))
          })(f.archive.publishProblems(claim,original))
          assertEquals(intercept[StorageFailure](switched).failureClass,StorageFailureClass.ConflictWithWriter)
          assertEquals(f.job(claim.jobId),JobState.Running)
          assertEquals(f.archive.session(Owner,session).view.generationId,None)
          assertEquals(searchRows(generation.get),0)
          proceed.countDown()
          assert(replay.get.get(10,TimeUnit.SECONDS))
          assertEquals(f.archive.session(Owner,session).view.generationId,generation)
          assertEquals(searchRows(generation.get),count)
        } finally proceed.countDown()
      } finally pool.shutdownNow()
    }
  }

  def journalSourceLock(): Unit = {
    import PiecesPreparationContract.{claim as take,request,rows}
    import PiecesPreparationJournal.Key
    import munit.Assertions.*
    val base=Fixtures.config()
    val config=base.copy(databaseLimits=base.databaseLimits.copy(lockTimeout=250.millis))
    instrumented(config,SpaceForm.Piece) { (f,store,probe) =>
      val session=f.archive.ingest(Owner,request(1,None,0)).sessionId
      val claim=take(f,config)
      val offered=rows(claim,1,List(1.0,0.0,0.0))
      val ready=new CountDownLatch(1)
      val proceed=new CountDownLatch(1)
      val pool=Executors.newSingleThreadExecutor()
      var holder=Option.empty[java.util.concurrent.Future[Unit]]
      probe.statement=sql => if(sql.contains("UPDATE pony_retrieval_mf_stages SET checked=")) {
        // Preparation has written to the index in its unit but has not written the journal. Nothing in
        // that unit should block a renewal, nor should its journal wait for a later source row writer.
        assert(f.competing.renew(claim,300))
        holder=Some(pool.submit(new Callable[Unit] { def call(): Unit = store.db.transaction { c =>
          Sql.exec(c,"SELECT 1 FROM ch_sources WHERE id=? FOR UPDATE",session)
          ready.countDown()
          Check(proceed.await(10,TimeUnit.SECONDS),"test","preparation did not refuse the source lock")
        }}))
        assert(ready.await(10,TimeUnit.SECONDS))
      }
      try {
        val refused=intercept[StorageFailure](f.archive.publishProblems(claim,offered))
        assertEquals(refused.failureClass,StorageFailureClass.ConflictWithWriter)
        val key=Key(session,f.staged(claim))
        f.joined { (journal,index) =>
          assertEquals(journal.history(key),Vector.empty)
          assertEquals(index.incarnation(session.toString),Incarnation.Initial)
        }
        proceed.countDown()
        holder.get.get(10,TimeUnit.SECONDS)
        probe.statement=_ => ()
        assert(f.archive.renew(claim,300))
        assert(f.archive.publishProblems(claim,offered))
      } finally {
        proceed.countDown()
        pool.shutdown()
      }
    }
  }

  def withAlternate(config: Config,catalog: IndexProfileCatalog)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    PostgresAdapter.database(config,SpaceForm.Piece) { store =>
      store.db.transaction(c => PostgresAdapter.registered(c,catalog,SpaceForm.Piece))
      val probe=new Probe
      try Using.resource(Database.withFactory(config,catalog,probe)) { db =>
        val f=new Fixture(store,db,probe)
        f.joined((_,index) => index.setAdmissionEnabled(Owner,true))
        work(f)
      }
      finally store.db.transaction(c => Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=0 WHERE owner=?",config.profile,Owner))
    }

  def overtakenDescription(): Unit = {
    import cats.effect.IO
    import munit.Assertions.*
    import PiecesCarryFixture.{Line,OrdinaryVector,Trace,config}
    import PiecesFill.Outcome
    instrumented(config,SpaceForm.Piece) { (f,store,_) =>
      val line=new Line(f,config,OrdinaryVector,Vector(12,15),true)
      val c1=line.next(1)
      assert(f.withoutPreparation(f.archive.publishProblems(c1,line.root(c1,12,Vector(0,10)))))
      val parent=line.key
      val child=line.next(2)
      val offered=line.child(child,15,Vector.empty,Vector.empty)
      val hooks=new PiecesFillFixture.Hooks
      val paused=new RuntimeException("stop after sealing the fill")
      hooks.committed=() => if(line.history(parent).lastOption.exists(_.state==PiecesPreparationJournal.State.Sealed)) throw paused
      val fillingArchive=new PostgresArchive(store.db,config) {
        override protected def piecesFillLane(lane: PiecesFill.Lane): PiecesFill.Lane = hooks.lane(lane)
      }
      assert(intercept[RuntimeException](fillingArchive.fillPieces(line.session,RetrievalUnit.MaxManifestPieces)) eq paused)
      assertEquals(line.history(parent).last.state,PiecesPreparationJournal.State.Sealed)
      hooks.committed=() => ()
      val trace=new Trace(PiecesCarry.WorkingSlots)
      var fillDone=false
      trace.beforeDescription=() => if(!fillDone) {
        assertEquals(fillingArchive.fillPieces(line.session,RetrievalUnit.MaxManifestPieces),Outcome.Installed)
        assertEquals(store.archive.session(Owner,line.session).view.generationId,Some(parent.candidate))
        fillDone=true
      }
      var calls=0
      val paid=f.attemptsUsed(child.jobId)
      val ordinary=IO {
        calls+=1
        f.traceCarry(trace)(f.archive.publishProblems(child,offered))
      }.handleErrorWith { failure => IO {
        assertEquals(StorageFailure.classOf(failure),Some(StorageFailureClass.ConflictWithWriter),failure.toString)
        assertEquals(f.job(child.jobId),JobState.Running)
        assertEquals(f.attemptsUsed(child.jobId),paid)
        throw failure
      }}
      assert(StoreUnits.unrefused(StoreUnits.Repeats.production)(ordinary).unsafeRunSync())
      assert(fillDone)
      assertEquals(calls,2)
      assertEquals(f.job(child.jobId),JobState.Complete)
      assertEquals(f.attemptsUsed(child.jobId),paid)
    }
  }

  /** A genuine legacy publication, with the index completely untouched. */
  private def legacyFill(f: Fixture,config: Config,count: Int): PiecesPreparationJournal.Key = {
    import munit.Assertions.*
    import PiecesPreparationContract.{request,rows,claim}
    val source=f.archive.ingest(Owner,request(count,None,0)).sessionId
    val c=claim(f,config)
    assert(f.withoutPreparation(f.archive.publishProblems(c,rows(c,2,PiecesCarryFixture.OrdinaryVector))))
    PiecesPreparationJournal.Key(source,f.archive.session(Owner,source).view.generationId.get)
  }

  def fillCheckpointLocks(): Unit = {
    import munit.Assertions.*
    import PiecesFill.Outcome
    val config=PiecesCarryFixture.config
    instrumented(config,SpaceForm.Piece) { (f,store,_) =>
      val key=legacyFill(f,config,PiecesPreparation.WorkingRows+1)
      val hooks=new PiecesFillFixture.Hooks
      var checked=0
      hooks.afterCheckpoint=Some { _ =>
        if(checked==0) {
          store.db.transaction { c => assert(Sql.one(c,"SELECT id FROM ch_sources WHERE id=? FOR NO KEY UPDATE NOWAIT",key.session)(_ => true).contains(true)) }
          val blocked=intercept[StorageFailure](store.db.transaction { c =>
            Sql.one(c,"SELECT id FROM ch_sources WHERE id=? FOR UPDATE NOWAIT",key.session)(_ => true)
          })
          assertEquals(StorageFailure.state(blocked),Some("55P03"))
        } else store.db.transaction { c =>
          assert(Sql.one(c,"SELECT id FROM ch_sources WHERE id=? FOR UPDATE NOWAIT",key.session)(_ => true).contains(true))
        }
        checked+=1
      }
      assertEquals(f.withFill(hooks)(f.fill(key.session,RetrievalUnit.MaxManifestPieces)),Outcome.Installed)
      assert(checked>=2)
    }
  }

  def fillSourceBusy(): Unit = {
    import munit.Assertions.*
    import PiecesFill.Outcome
    val config=PiecesCarryFixture.config
    instrumented(config,SpaceForm.Piece) { (f,store,_) =>
      val key=legacyFill(f,config,1)
      val hooks=new PiecesFillFixture.Hooks
      hooks.beforeIndex=Some {
        case "createIncarnation" | "beginDescription" => fail("the busy source must be discovered before the first index guard")
        case _ => ()
      }
      store.db.transaction { c =>
        assert(Sql.one(c,"SELECT id FROM ch_sources WHERE id=? FOR UPDATE",key.session)(_ => true).contains(true))
        val failure=intercept[StorageFailure](f.withFill(hooks)(f.fill(key.session,RetrievalUnit.MaxManifestPieces)))
        assertEquals(failure.failureClass,StorageFailureClass.ConflictWithWriter)
        assertEquals(StorageFailure.state(failure),Some("55P03"))
      }
      assert(f.joined((j,_) => j.history(key)).isEmpty)
      assertEquals(f.fill(key.session,RetrievalUnit.MaxManifestPieces),Outcome.Installed)
    }
  }

  def fillDuplicateSlot(): Unit = {
    import munit.Assertions.*
    val config=PiecesCarryFixture.config
    instrumented(config,SpaceForm.Piece) { (f,store,probe) =>
      val key=legacyFill(f,config,1)
      val duplicates=PiecesPreparation.WorkingRows*8
      store.db.transaction { c =>
        assertEquals(Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,value,embedding,ordinal)
          SELECT gen_random_uuid(),generation,value,embedding,ordinal FROM ch_chunks CROSS JOIN generate_series(1,?)
          WHERE generation=?""",duplicates,key.candidate),duplicates)
      }
      def read = f.readTransition((j,i,h,drafts) => (j.history(key),PiecesSwitch.point(i,key.session.toString),PiecesSwitch.point(h,key.session.toString),drafts))
      val before=read
      probe.measurePieceRows=true
      assertEquals(f.fill(key.session,RetrievalUnit.MaxManifestPieces),PiecesFill.Outcome.Held(PiecesFill.Hold.StoredForm))
      assertEquals(read,before)
      val largest=probe.maxPieceRows
      assert(largest>=2 && largest<duplicates)
      assert(largest<=2*PiecesPreparation.WorkingRows)
      println(s"PIECES FILL DUPLICATES: maxRowsInUnit=$largest duplicates=$duplicates")
    }
  }

  def overtakenFill(): Unit = {
    import munit.Assertions.*
    import PiecesCarryFixture.{Line,OrdinaryVector,Trace,config}
    import PiecesPreparationJournal.*
    import PiecesFill.Outcome
    instrumented(config,SpaceForm.Piece) { (f,store,_) =>
      val line=new Line(f,config,OrdinaryVector,Vector(12,15),true)
      val c1=line.next(1)
      assert(f.withoutPreparation(f.archive.publishProblems(c1,line.root(c1,12,Vector(0,10)))))
      val parent=line.key
      val child=line.next(2)
      val offered=line.child(child,15,Vector.empty,Vector.empty)
      val beforeSwitch=new RuntimeException("stop sealing before the ordinary switch")
      val trace=new Trace(PiecesCarry.WorkingSlots)
      trace.committed=() => if(trace.sealedVersion) throw beforeSwitch
      assert(intercept[RuntimeException](f.traceCarry(trace)(f.archive.publishProblems(child,offered))) eq beforeSwitch)
      val candidate=Key(line.session,f.staged(child))
      assertEquals(line.history(candidate).last.state,State.Sealed)
      var overtook=false
      val hooks=new PiecesFillFixture.Hooks
      hooks.beforeIndex=Some { name =>
        if(name=="beginDescription" && !overtook) {
          assert(store.archive.publishProblems(child,offered))
          overtook=true
        }
      }
      assertEquals(f.withFill(hooks)(f.fill(line.session,RetrievalUnit.MaxManifestPieces)),Outcome.Stale)
      assert(overtook)
      assertEquals(line.history(parent),Vector.empty)
      assertEquals(line.key,candidate)
      assertEquals(line.head.map(h => Receipt.Installed(h.pin)),line.history(candidate).last.receipt)
    }
  }

  def fillGuardBusy(): Unit = {
    import munit.Assertions.*
    import PiecesFill.Outcome
    val config=PiecesCarryFixture.config
    instrumented(config,SpaceForm.Piece) { (f,_,_) =>
      val key=legacyFill(f,config,1)
      val abort=new RuntimeException("release the uncommitted guard and incarnation")
      assert(intercept[RuntimeException](f.heldIndex { i =>
        i.createIncarnation(key.session.toString,Incarnation.Initial)(true)
        val failure=intercept[ponygirls.storage.StorageFailure](f.fill(key.session,RetrievalUnit.MaxManifestPieces))
        assertEquals(StorageFailure.classOf(failure),Some(StorageFailureClass.ConflictWithWriter))
        throw abort
      }) eq abort)
      assert(f.joined((j,_) => j.history(key)).isEmpty)
      assertEquals(f.fill(key.session,RetrievalUnit.MaxManifestPieces),Outcome.Installed)
    }
  }

  def contendedLaterFill(): Unit = {
    import munit.Assertions.*
    import PiecesFill.Outcome
    val config=PiecesCarryFixture.config
    instrumented(config,SpaceForm.Piece) { (f,store,_) =>
      val key=legacyFill(f,config,PiecesPreparation.WorkingRows+1)
      val hooks=new PiecesFillFixture.Hooks
      var first=Option.empty[PiecesPreparationJournal.Attempt]
      // A second transaction takes the actual checkpoint guard of another fill, without writing anything.
      val refused=intercept[StorageFailure](store.db.transaction { holder =>
        hooks.committed=() => if(first.isEmpty) {
          first=new PostgresPiecesPreparation(holder).history(key).lastOption
          assert(first.nonEmpty && first.get.receipt.isEmpty)
          assert(PostgresPiecesFill.tryCheckpoint(holder,key))
        }
        f.withFill(hooks)(f.fill(key.session,RetrievalUnit.MaxManifestPieces))
      })
      assertEquals(refused.failureClass,StorageFailureClass.ConflictWithWriter)
      f.joined { (j,i) =>
        assert(first.nonEmpty && i.incarnation(key.session.toString).live)
        assertEquals(i.manifestHead(key.session.toString),None)
        assertEquals(j.history(key),first.toVector)
      }
      assertEquals(f.fill(key.session,RetrievalUnit.MaxManifestPieces),Outcome.Installed)
    }
  }

  private def checkContention(work: => Any): Unit = {
    import munit.Assertions.*
    val refused=intercept[RuntimeException](work)
    assertEquals(StorageFailure.classOf(refused),Some(StorageFailureClass.ConflictWithWriter))
  }

  def purgeDuringFill(): Unit = {
    import munit.Assertions.*
    import PiecesFill.Outcome
    val config=PiecesCarryFixture.config
    instrumented(config,SpaceForm.Piece) { (f,store,_) =>
      val key=legacyFill(f,config,PiecesPreparation.WorkingRows+1)
      val purge=store.mutations
      val hooks=new PiecesFillFixture.Hooks
      var refused=false
      var purged=false
      hooks.afterIndex=Some { name =>
        if(name=="stagePart" && !refused) {
          def legacy = store.db.transaction { c =>
            val source=Sql.one(c,"SELECT tombstone,published FROM ch_sources WHERE id=?",key.session)(r => (r.getBoolean(1),r.getObject(2,classOf[UUID]))).get
            val jobs=Sql.rows(c,"SELECT id,state FROM ch_jobs WHERE session_id=? ORDER BY id",key.session)(r => (r.getString(1),r.getString(2)))
            val chunks=Sql.one(c,"SELECT count(*) FROM ch_chunks WHERE generation=?",key.candidate)(_.getLong(1)).get
            (source,jobs,chunks)
          }
          def indexed = f.readTransition((j,i,h,drafts) => (j.history(key),PiecesSwitch.point(i,key.session.toString),PiecesSwitch.point(h,key.session.toString),drafts))
          val (legacyBefore,indexedBefore)=(legacy,indexed)
          checkContention(purge.mutate(Owner)(_.purge(key.session)))
          assertEquals(legacy,legacyBefore)
          assertEquals(indexed,indexedBefore)
          refused=true
        }
      }
      hooks.committed=() => if(refused && !purged) {
        assert(purge.mutate(Owner)(_.purge(key.session)))
        purged=true
      }
      assertEquals(f.withFill(hooks)(f.fill(key.session,RetrievalUnit.MaxManifestPieces)),Outcome.Stale)
      assert(refused && purged)
      assertEquals(f.fill(key.session,RetrievalUnit.MaxManifestPieces),Outcome.Absent)
    }
  }

  def childSwitchDuringFill(): Unit = {
    import munit.Assertions.*
    import PiecesCarryFixture.{Line,OrdinaryVector,Trace,config}
    import PiecesPreparationJournal.*
    import PiecesFill.Outcome
    instrumented(config,SpaceForm.Piece) { (f,store,_) =>
      val line=new Line(f,config,OrdinaryVector,Vector(12,15),true)
      val root=line.next(1)
      assert(f.withoutPreparation(f.archive.publishProblems(root,line.root(root,12,Vector(0,10)))))
      val parent=line.key
      val child=line.next(2)
      val offered=line.child(child,15,Vector.empty,Vector.empty)
      val stopped=new RuntimeException("stop at the child's seal")
      val trace=new Trace(PiecesCarry.WorkingSlots)
      trace.committed=() => if(trace.sealedVersion) throw stopped
      assert(intercept[RuntimeException](f.traceCarry(trace)(f.archive.publishProblems(child,offered))) eq stopped)
      val candidate=Key(line.session,f.staged(child))
      val sealedChild=line.history(candidate).last
      assertEquals(sealedChild.state,State.Sealed)
      val hooks=new PiecesFillFixture.Hooks
      var refused=false
      var switched=false
      hooks.afterIndex=Some { name =>
        if(name=="stagePart" && !refused) {
          val job=store.job(child.jobId)
          def indexed = f.readTransition((j,i,h,_) => (j.history(parent),j.history(candidate),PiecesSwitch.point(i,line.session.toString),PiecesSwitch.point(h,line.session.toString)))
          val before=indexed
          checkContention(store.archive.publishProblems(child,offered))
          assertEquals(store.job(child.jobId),job)
          assertEquals(store.archive.session(Owner,line.session).view.generationId,Some(parent.candidate))
          assertEquals(indexed,before)
          refused=true
        }
      }
      hooks.committed=() => if(refused && !switched) {
        assert(store.archive.publishProblems(child,offered))
        switched=true
      }
      assertEquals(f.withFill(hooks)(f.fill(line.session,RetrievalUnit.MaxManifestPieces)),Outcome.Stale)
      assert(refused && switched)
      assertEquals(line.key,candidate)
      assertEquals(f.job(child.jobId),JobState.Complete)
      assertEquals(line.head.map(h => Receipt.Installed(h.pin)),line.history(candidate).last.receipt)
    }
  }

  def fillPagedMembership(): Unit = {
    import munit.Assertions.*
    val config=PiecesCarryFixture.config
    instrumented(config,SpaceForm.Piece) { (f,store,_) =>
      val count=PiecesPreparation.WorkingRows*2+1
      val key=legacyFill(f,config,count)
      store.db.transaction { c =>
        Sql.exec(c,"DELETE FROM ch_lineage_segments WHERE lineage=? AND kind='piece'",key.candidate)
        assertEquals(Sql.exec(c,"""INSERT INTO ch_lineage_segments(lineage,origin,kind,since,lo_major,lo,hi_major,hi)
          SELECT ?,?,'piece',0,0,n,CASE WHEN n=? THEN ? ELSE 0 END,CASE WHEN n=? THEN ? ELSE n+1 END
          FROM generate_series(0,?) n""",key.candidate,key.candidate,count-1,GenerationRows.openMajor,
          count-1,GenerationRows.openEnd,count-1),count)
      }
      val hooks=new PiecesFillFixture.Hooks
      hooks.measureReads=true
      assertEquals(f.withFill(hooks)(f.fill(key.session,RetrievalUnit.MaxManifestPieces)),PiecesFill.Outcome.Installed)
      assert(hooks.segmentPages.sum>=count)
      assert(hooks.segmentPages.max<=PiecesPreparation.WorkingRows+1)
    }
  }

  def purgeDuringOrdinaryPreparation(): Unit = {
    import cats.effect.IO
    import munit.Assertions.*
    import PiecesPreparationContract.{request,rows,claim}
    val config=PiecesCarryFixture.config
    instrumented(config,SpaceForm.Piece) { (f,store,probe) =>
      val source=f.archive.ingest(Owner,request(1,None,0)).sessionId
      val c=claim(f,config)
      val purge=store.mutations
      val pool=Executors.newSingleThreadExecutor()
      val stopped=new RuntimeException("release the ordinary preparation unit")
      var waiting=Option.empty[java.util.concurrent.Future[Boolean]]
      val trace=new PiecesCarryFixture.Trace(PiecesCarry.WorkingSlots)
      trace.part=(_,append) => {
        append()
        val holder=probe.backendPid
        waiting=Some(pool.submit(new Callable[Boolean] { def call(): Boolean = purge.mutate(Owner)(_.purge(source)) }))
        val result=waiting.get
        val blocked=McpTestFixtures.await(IO.blocking(store.db.transaction(c => Sql.one(c,
          "SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE ?=ANY(pg_blocking_pids(pid)))",holder)(_.getBoolean(1)).get)))(b => b || result.isDone).unsafeRunSync()
        assert(blocked,"purge waits on the ordinary preparation transaction")
        assert(!result.isDone)
        throw stopped
      }
      try {
        assert(intercept[RuntimeException](f.traceCarry(trace)(f.archive.publishProblems(c,rows(c,2,PiecesCarryFixture.OrdinaryVector)))) eq stopped)
        assert(waiting.get.get(10,TimeUnit.SECONDS))
        assertEquals(f.fill(source,RetrievalUnit.MaxManifestPieces),PiecesFill.Outcome.Absent)
      } finally pool.shutdown()
    }
  }

  def fillPurgedBeforeHeader(): Unit = {
    import munit.Assertions.*
    import PiecesFill.Outcome
    val config=PiecesCarryFixture.config
    instrumented(config,SpaceForm.Piece) { (f,store,_) =>
      val key=legacyFill(f,config,1)
      var purged=false
      val lane=new PostgresPiecesFill(f.archive.db,key.session,c => {
        if(c.getTransactionIsolation==Connection.TRANSACTION_READ_COMMITTED && !purged) {
          store.purge(key.session)
          purged=true
        }
      })
      assertEquals(PiecesFill.run(key.session,lane,RetrievalUnit.MaxManifestPieces),Outcome.Stale)
      assert(purged)
      assert(f.joined((j,_) => j.history(key)).isEmpty)
      assertEquals(f.fill(key.session,RetrievalUnit.MaxManifestPieces),Outcome.Absent)
    }
  }

  def nonDenseFill(): Unit = {
    import munit.Assertions.*
    import PiecesPreparationContract.{request,rows,claim}
    import PiecesPreparationJournal.Key
    val config=PiecesCarryFixture.config
    instrumented(config,SpaceForm.Piece) { (f,store,_) =>
      val source=f.archive.ingest(Owner,request(1,None,0)).sessionId
      val c=claim(f,config)
      assert(f.withoutPreparation(f.archive.publishProblems(c,rows(c,2,PiecesCarryFixture.OrdinaryVector))))
      val key=Key(source,f.archive.session(Owner,source).view.generationId.get)
      store.db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=NULL WHERE generation=?",key.candidate),1))
      def read = f.readTransition((j,i,h,drafts) => (j.history(key),PiecesSwitch.point(i,source.toString),PiecesSwitch.point(h,source.toString),drafts))
      val before=read
      for(_ <- 1 to 2) assertEquals(f.fill(source,RetrievalUnit.MaxManifestPieces),PiecesFill.Outcome.Held(PiecesFill.Hold.StoredForm))
      assertEquals(read,before)
    }
  }

  def refuseInvalidFillOmissions(): Unit = {
    import munit.Assertions.*
    import PiecesPreparationContract.{request,rows,claim}
    import PiecesPreparationJournal.{Key,Reason}
    val config=PiecesCarryFixture.config
    instrumented(config,SpaceForm.Piece) { (f,store,_) =>
      val id=f.archive.ingest(Owner,request(1,None,0)).sessionId
      val c=claim(f,config)
      assert(f.withoutPreparation(f.archive.publishProblems(c,rows(c,1,PiecesCarryFixture.OrdinaryVector))))
      val key=Key(id,f.archive.session(Owner,id).view.generationId.get)
      assertEquals(f.fill(id,0),PiecesFill.Outcome.NotIndexed(Reason.Count))
      val before=f.joined((j,_) => j.history(key))
      def reject(work: Connection => Unit): Unit = {
        val failure=intercept[StorageFailure](store.db.transaction(work))
        assertEquals(StorageFailure.state(failure),Some("23514"))
        assertEquals(f.joined((j,_) => j.history(key)),before)
      }
      reject(c => { Sql.exec(c,"UPDATE ch_pieces_preparation SET reason='profile' WHERE session_id=? AND candidate=?",id,key.candidate); () })
      reject(c => { Sql.exec(c,"UPDATE ch_pieces_preparation SET description_request='forged' WHERE session_id=? AND candidate=?",id,key.candidate); () })
      reject(c => { Sql.exec(c,"UPDATE ch_pieces_preparation SET stage_token='forged' WHERE session_id=? AND candidate=?",id,key.candidate); () })
      reject(c => { Sql.exec(c,"""UPDATE ch_pieces_preparation SET detached_epoch=remaining_epoch,remaining_epoch=remaining_epoch+1
        WHERE session_id=? AND candidate=?""",id,key.candidate); () })
    }
  }

  def upgradeFillJournal(): Unit = {
    import munit.Assertions.*
    import PiecesCarryFixture.{Line,OrdinaryVector,config}
    import PiecesPreparationJournal.*
    instrumented(config,SpaceForm.Piece) { (f,store,_) =>
      val line=new Line(f,config,OrdinaryVector,Vector(12,15,18),true)
      val c1=line.next(1)
      assert(f.archive.publishProblems(c1,line.root(c1,12,Vector(0,10))))
      val root=line.history(line.key).last
      val c2=line.next(2)
      assert(f.archive.publishProblems(c2,line.child(c2,15,Vector(0,13),Vector.empty)))
      val carried=line.history(line.key).last
      assert(carried.binding.indexed.exists(_.carryParent.nonEmpty))
      val c3=line.next(3)
      assert(f.limitCount(0)(f.archive.publishProblems(c3,line.child(c3,18,Vector.empty,Vector.empty))))
      val withdrawn=line.history(line.key).last
      assert(withdrawn.receipt.exists(_.isInstanceOf[Receipt.NotIndexed]))
      Fixtures.ownSchema(config,store.catalog) { (_,db) => db.transaction { c =>
        def execute(sql: String): Unit = { Using.resource(c.createStatement())(_.execute(sql)); () }
        def migration(resource: String): Unit = execute(Using.resource(scala.io.Source.fromInputStream(PostgresPiecesPreparationFixture.getClass.getResourceAsStream(resource),"UTF-8"))(_.mkString))
        def beforeFill(a: Attempt): Unit = assertEquals(Sql.exec(c,"""INSERT INTO ch_pieces_preparation
          SELECT (jsonb_populate_record(NULL::ch_pieces_preparation,to_jsonb(legacy))).*
          FROM public.ch_pieces_preparation legacy WHERE session_id=? AND candidate=? AND attempt=?""",a.key.session,a.key.candidate,a.number),1)
        execute("CREATE TABLE ch_sources(id uuid PRIMARY KEY)")
        execute("CREATE TABLE ch_schema_migrations(version integer PRIMARY KEY)")
        Sql.exec(c,"INSERT INTO ch_sources(id) VALUES(?)",line.session)
        migration("/060_pieces_preparation.sql")
        beforeFill(root)
        migration("/061_pieces_switch.sql")
        beforeFill(withdrawn)
        migration("/062_pieces_carry.sql")
        beforeFill(carried)
        migration("/063_pieces_fill.sql")
        val journal=new PostgresPiecesPreparation(c)
        for(expected <- List(root.copy(receipt=None),withdrawn,carried)) {
          val actual=journal.history(expected.key).last
          assertEquals(actual,expected)
          assertEquals(actual.authority,expected.authority)
        }
      }}
    }
  }

  def measureFill(): Unit = {
    import PiecesCarryFixture.{Line,Trace,config as settings}
    import munit.Assertions.*
    final class Prepared extends RuntimeException(null,null,false,false)
    val base=settings
    val dimensions=768
    val config=base.copy(embedding=base.embedding.copy(dimensions=dimensions))
    val vector=List.tabulate(dimensions)(i => ((i*13)%127-64)/64.0)
    for(count <- List(104,2643,20000)) instrumented(config,SpaceForm.Piece) { (f,store,probe) =>
      val whole=new Line(f,config,vector,Vector(1),false)
      val c=whole.next(1)
      val legacy=new Line(f,config,vector,Vector(1),false)
      val old=legacy.next(1)
      assert(f.withoutPreparation(f.archive.publishProblems(old,legacy.root(old,count,Vector.empty))))
      val workMem=store.db.transaction(c => Sql.one(c,"SHOW work_mem")(_.getString(1)).get)
      def lsn(): String = store.db.transaction(c => Sql.one(c,"SELECT pg_current_wal_insert_lsn()::text")(_.getString(1)).get)
      def load(): Double = Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.takeWhile(_!=' ').toDouble)
      def start(): (Long,String,Long,Long,Double) = {
        while(load()>90) Thread.sleep(15000L)
        val wal=lsn()
        (System.nanoTime(),wal,probe.allUnits,probe.allStatements,load())
      }
      def end(mode: String,before: (Long,String,Long,Long,Double)): Unit = {
        val (started,wal,units,statements,loadBefore)=before
        val wallMs=(System.nanoTime()-started)/1000000L
        val loadAfter=load()
        val bytes=store.db.transaction(c => Sql.one(c,"SELECT pg_wal_lsn_diff(pg_current_wal_insert_lsn(),?::pg_lsn)",wal)(_.getLong(1)).get)
        println(s"PIECES FILL: count=$count mode=$mode units=${probe.allUnits-units} statements=${probe.allStatements-statements} " +
          s"wallMs=$wallMs walBytes=$bytes work_mem=$workMem load=$loadBefore/$loadAfter")
      }
      val trace=new Trace(PiecesCarry.WorkingSlots)
      var before=Option.empty[(Long,String,Long,Long,Double)]
      trace.before=() => if(before.isEmpty) before=Some(start())
      trace.committed=() => if(trace.sealedVersion) { end("whole",before.get); throw new Prepared }
      intercept[Prepared](f.traceCarry(trace)(f.archive.publishProblems(c,whole.root(c,count,Vector.empty))))
      val opened=start()
      val hooks=new PiecesFillFixture.Hooks
      var firstCheckpoint=Option.empty[Long]
      hooks.committed=() => if(firstCheckpoint.isEmpty) firstCheckpoint=Some(hooks.latestUnitNanos)
      assertEquals(f.withFill(hooks)(f.fill(legacy.session,RetrievalUnit.MaxManifestPieces)),PiecesFill.Outcome.Installed)
      end("fill",opened)
      println(s"PIECES FILL CHECKPOINT: count=$count firstUnitMs=${firstCheckpoint.get/1000000.0}")
      assertEquals(legacy.history(legacy.key).last.appended.next,count)
    }
  }

  def measureCarry(shapes: Set[Int]): Unit = {
    import PiecesCarryFixture.{Line,Trace,config as settings}
    import PiecesPreparationJournal.{Key,State}
    import munit.Assertions.*
    final class Prepared extends RuntimeException(null,null,false,false)
    val dimensions=768
    val base=settings
    val config=base.copy(embedding=base.embedding.copy(dimensions=dimensions))
    val vector=List.tabulate(dimensions)(i => ((i*13)%127-64)/64.0)
    val workloads=List(
      (2643,Vector(2511),Vector.empty[Range]),
      (20000,Vector(0,3123,3189,9911,9978,19933),Vector(3123 until 3189,9911 until 9978)),
      (80096,Vector(79760),Vector.empty[Range]))
    workloads.filter(w => shapes.isEmpty || shapes(w._1)).foreach { (count,cut,rewritten) =>
      instrumented(config,SpaceForm.Piece) { (f,store,probe) =>
        def load(): Double = Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.takeWhile(_!=' ').toDouble)
        def waitForLoad(): Unit = while(load()>90) Thread.sleep(15000L)
        waitForLoad()
        val line=new Line(f,config,vector,Vector(1,2),false)
        val root=line.next(1)
        assert(f.archive.publishProblems(root,line.root(root,cut.last+1,cut)))
        val parent=line.key
        val child=line.next(2)
        val rows=line.child(child,count,Vector.empty,rewritten)
        val workMem=store.db.transaction(c => Sql.one(c,"SHOW work_mem")(_.getString(1)).get)
        def lsn(): String = store.db.transaction(c => Sql.one(c,"SELECT pg_current_wal_insert_lsn()::text")(_.getString(1)).get)
        var whole=Option.empty[PiecesPreparationJournal.Attempt]
        for(carried <- List(false,true)) {
          val trace=new Trace(PiecesCarry.WorkingSlots)
          trace.journal = a => if(!carried && a.key==parent) a.copy(receipt=None)
            else if(carried && whole.contains(a)) a.copy(state=State.Abandoned) else a
          var start=0L
          var wal=""
          var loadBefore=0.0
          var statements=0L
          trace.before=() => if(start==0L) {
            waitForLoad()
            loadBefore=load(); wal=lsn(); statements=probe.statements; start=System.nanoTime()
          }
          trace.committed=() => if(trace.sealedVersion) {
            val wallMs=(System.nanoTime()-start)/1000000L
            val loadAfter=load()
            val bytes=store.db.transaction(c => Sql.one(c,"SELECT pg_wal_lsn_diff(pg_current_wal_insert_lsn(),?::pg_lsn)",wal)(_.getLong(1)).get)
            val fresh=trace.parts.filter(_.parentFirst.isEmpty).map(_.count).sum
            assertEquals(fresh,if(carried) count-cut.last+rewritten.map(_.size).sum else count)
            println(s"PIECES CARRY: count=$count carried=$carried fresh=$fresh units=${trace.units} statements=${probe.statements-statements} " +
              s"wallMs=$wallMs walBytes=$bytes work_mem=$workMem load=$loadBefore/$loadAfter")
            if(!carried) throw new Prepared
          }
          if(carried) {
            assert(f.traceCarry(trace)(f.archive.publishProblems(child,rows)))
            val after=line.history(line.key).last
            assertEquals(after.version,whole.get.version)
            assertEquals(after.appended,whole.get.appended)
          } else {
            intercept[Prepared](f.traceCarry(trace)(f.archive.publishProblems(child,rows)))
            whole=line.history(Key(line.session,f.staged(child))).lastOption
          }
        }
      }
    }
  }

  def large(count: Int,tags: Int): Unit = {
    PostgresAdapter.required()
    val base=Fixtures.config()
    val dimensions=768
    val provisioned=base.databaseLimits.copy(statementTimeout=1.second,lockTimeout=250.millis)
    val config=base.copy(embedding=base.embedding.copy(dimensions=dimensions),maxMessages=base.maxMessages.max(count),databaseLimits=provisioned)
    val catalog=IndexProfileCatalog.current(config)
    Fixtures.ownSchema(config,catalog) { (schema,admin) =>
      admin.initialize()
      val probe=new Probe
      val factory=new JdbcConnectionFactory {
        def open(url: String,properties: Properties): Connection = {
          val scoped=new Properties()
          scoped.putAll(properties)
          scoped.setProperty("currentSchema",s"$schema,public")
          probe.open(url,scoped)
        }
      }
      Using.resource(Database.withFactory(config,catalog,factory)) { db =>
        val archive=new PostgresArchive(db,config)
        val snapshot=PiecesPreparationContract.request(count,None,0)
        val received=archive.ingest(Owner,snapshot)
        val claim=archive.claim(Set(config.profile),ClaimScope.Owner(Owner),300).get
        val vector=List.tabulate(dimensions)(i => (i%43+1)/43.0)
        val rows=PiecesPreparationContract.rows(claim,tags,vector)
        val workMem=admin.transaction(c => Sql.one(c,"SHOW work_mem")(_.getString(1)).get)
        val host=java.lang.management.ManagementFactory.getOperatingSystemMXBean
        val load=host.getSystemLoadAverage
        val start=System.nanoTime()
        munit.Assertions.assert(archive.publishProblems(claim,rows))
        val wall=(System.nanoTime()-start)/1000000L
        val generation=archive.session(Owner,received.sessionId).view.generationId.get
        val last=admin.transaction(c => new PostgresPiecesPreparation(c).history(PiecesPreparationJournal.Key(received.sessionId,generation)).last)
        munit.Assertions.assertEquals(last.state,PiecesPreparationJournal.State.Sealed)
        munit.Assertions.assertEquals(last.appended.next,count)
        munit.Assertions.assertEquals(last.checked,count)
        if(count==104) munit.Assertions.assertEquals(probe.units,1)
        println(s"PIECES PREPARATION: rows=$count tags=$tags work_mem=$workMem load=$load/${host.getSystemLoadAverage} units=${probe.units} " +
          s"statements=${probe.statements} prepMs=${probe.nanos/1000000L} publicationMs=$wall censusStatements=${probe.censusStatements} censusMs=${probe.censusNanos/1000000.0}")
      }
    }
  }

  private final class Fixture(store: PostgresStore,db: Database,probe: Probe) extends PiecesPreparationContract.Fixture {
    private[PostgresPiecesPreparationFixture] def sweepDatabase: Database = db
    private var carryTrace=Option.empty[PiecesCarryFixture.Trace]
    def traceCarry(trace: PiecesCarryFixture.Trace)(work: => Boolean): Boolean = {
      carryTrace=Some(trace)
      try work finally carryTrace=None
    }
    private var countLimit=RetrievalUnit.MaxManifestPieces
    private var catchRefusal=false
    private var skipInstall=false
    val archive: PostgresArchive = new PostgresArchive(db,store.config) {
      override protected def piecesPreparationLane(lane: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane =
        if(omitPreparation) PiecesFillFixture.noPreparation(lane) else carryTrace.fold(lane)(_.lane(lane))
      override protected def piecesCountLimit: Int = countLimit
      override protected def piecesFillLane(lane: PiecesFill.Lane): PiecesFill.Lane = fillHooks.fold(lane)(_.lane(lane))
      override protected def installPreparedPieces(work: => Unit): Unit =
        if(!skipInstall) try work catch { case e: RetrievalError if catchRefusal && e.code=="stale-claim" => () }
    }
    def withoutIndexInstall(work: => Boolean): Boolean = {
      skipInstall=true
      try work finally skipInstall=false
    }
    private var omitPreparation=false
    def withoutPreparation(work: => Boolean): Boolean = withoutIndexInstall {
      omitPreparation=true
      try work finally omitPreparation=false
    }
    private var fillHooks=Option.empty[PiecesFillFixture.Hooks]
    def fill(session: UUID,limit: Int): PiecesFill.Outcome = archive.fillPieces(session,limit)
    def fillFrom(archive: SessionArchive,session: UUID,limit: Int): PiecesFill.Outcome = archive.asInstanceOf[PostgresArchive].fillPieces(session,limit)
    def withFill[A](setup: PiecesFillFixture.Hooks)(work: => A): A = {
      fillHooks=Some(setup)
      try work finally fillHooks=None
    }
    def verifyLane(candidate: SessionArchive,settings: Config): SearchVerify.Lane = {
      val database=candidate.asInstanceOf[PostgresArchive].db
      val resolution=EmbeddingResolution.declared(settings,database.transaction(EmbeddingLedger.saved))
      new PostgresSearchVerify(database,new SearchFill(database,resolution,SearchFill.Retries,SearchFill.RetryPause))
    }
    def verifyWrite[A](work: (RetrievalUnit,RetrievalUnit) => A): A =
      db.searchUnits.write((_,pieces,heads) => work(pieces,heads))
    def verifyOwners: OwnerMutations = store.mutations
    def shared: SearchIndex = new PostgresManifestSearch(archive,SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline,
      SearchDoor.Scan.Exact),ManifestSearchAdapter.clock)
    def purgeFilled(session: UUID): Unit = store.purge(session)
    def retireFilled(generation: UUID): Unit = store.retire(generation)
    def addFillTail(key: PiecesPreparationJournal.Key): Unit = store.db.transaction { c =>
      Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,value,embedding,ordinal)
        SELECT gen_random_uuid(),generation,value,embedding,ordinal+1 FROM ch_chunks WHERE generation=? AND ordinal=0""",key.candidate)
      ()
    }
    def overlapFillOrigins(origin: PiecesPreparationJournal.Key,current: PiecesPreparationJournal.Key): Unit = store.db.transaction { c =>
      import munit.Assertions.*
      // The earlier origin holds [0,1); the current one also starts at 0 and is open-ended.
      assertEquals(Sql.exec(c,"UPDATE ch_lineage_segments SET hi_major=0,hi=1 WHERE lineage=? AND origin=? AND kind='piece'",
        origin.candidate,origin.candidate),1)
      assertEquals(Sql.exec(c,"UPDATE ch_generations SET lineage=?,lineage_version=1 WHERE id=?",origin.candidate,current.candidate),1)
      assertEquals(Sql.exec(c,"UPDATE ch_generation_lineage SET parent=? WHERE generation=?",origin.candidate,current.candidate),1)
      assertEquals(Sql.exec(c,"UPDATE ch_lineage_segments SET lineage=?,since=1 WHERE lineage=? AND origin=? AND kind='piece'",
        origin.candidate,current.candidate,current.candidate),1)
    }
    def attemptsUsed(job: UUID): Int = store.job(job).attempts
    def catchInsideSwitch(continued: () => Unit)(work: => Boolean): Boolean = {
      catchRefusal=true; probe.completing=_ => continued()
      try work finally { catchRefusal=false; probe.completing=_ => () }
    }
    def atSwitch(stop: SwitchStop)(action: () => Unit)(work: => Boolean): Boolean = stop match {
      case SwitchStop.Written =>
        probe.written=action
        try work finally probe.written=() => ()
      case SwitchStop.Committed =>
        probe.switched=action
        try work finally probe.switched=() => ()
    }
    def expireAtCompletion(claim: Claim)(work: => Boolean): Boolean = {
      probe.completing=c => { Sql.exec(c,"UPDATE ch_jobs SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",claim.jobId); () }
      try work finally probe.completing=_ => ()
    }
    def limitCount(limit: Int)(work: => Boolean): Boolean = {
      countLimit=limit
      try work finally countLimit=RetrievalUnit.MaxManifestPieces
    }
    def refuseSingleton(work: => Boolean): Boolean = {
      probe.statement=sql => if(sql.contains("INSERT INTO pony_retrieval_mf_parts")) throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
      try work finally probe.statement=_ => ()
    }
    def heldIndex[A](work: RetrievalUnit => A): A = store.db.transaction { c =>
      import ponygirls.auth.IndexingService
      import ponygirls.retrieval.postgres.PostgresRetrieval
      val index=PostgresRetrieval.manifest(SessionProjection.piecesNamespace,Some(SearchUnits.profile(store.catalog.preferred)),
        SearchPolicy.candidatesPerLeg,Some(IndexingService.Chronicle -> store.config.indexingPolicy))
      PostgresRetrieval.joint(c,Seq(index))(joint => work(joint.view(index)))
    }
    def readIndex[A](work: (RetrievalReads,RetrievalReads) => A): A = store.db.searchUnits.read((_,pieces,heads) => work(pieces,heads))
    def reindex: OwnerReindex = store.reindex
    def retirements: Int = store.retirements
    // The test observes physical COMMIT before the original callback releases its lane permit.
    def competing: SessionArchive = store.postgres
    private val search=new PostgresSearch(store.db,store.postgres,store.config)
    def legacy(id: UUID,text: String): List[(chronicle.api.ContentView,UUID)] = PiecesPreparationContract.searchLegacy(search,id,text)
    def removedTagsPage(work: => Boolean): Boolean = {
      probe.offerRemoved=true; probe.sawRemoved=false
      try {
        val answer=work
        munit.Assertions.assert(probe.sawRemoved,"preparation did not read the removed parent tag page")
        answer
      } finally probe.offerRemoved=false
    }
    def read[A](work: PublicationPieces => A): A = store.db.transaction(c => work(new PostgresPublicationPieces(c)))
    def joined[A](work: (Journal,RetrievalUnit) => A): A = store.db.searchUnits.writePublicationJoined { (c,_,pieces,_) =>
      work(new PostgresPiecesPreparation(c),pieces)
    }
    def interrupted(step: Step,nth: Int)(work: => Boolean): Boolean = {
      val selected=step match {
        case Step.Begin => "INSERT INTO pony_retrieval_mf_stages"
        case Step.Pairs => "INSERT INTO pony_retrieval_mf_pairs"
        case Step.Leaf => "INSERT INTO pony_retrieval_mf_parts"
        case Step.Seal => "UPDATE pony_retrieval_mf_stages SET checked="
        case Step.Record => "INSERT INTO ch_pieces_preparation"
      }
      var calls=0
      // These writes can be part of a larger statement (insert and advance, or verify and seal).
      probe.statement=sql => if(sql.contains(selected)) {
        calls+=1
        if(calls==nth) throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
      }
      try work finally probe.statement=_ => ()
    }
    def afterCommit(action: () => Unit)(work: => Boolean): Boolean = { probe.committed=action; try work finally probe.committed=() => () }
    def byteCeiling: Boolean = true
    def readWithFault(damage: ReaderFault)(work: => Boolean): Boolean = {
      if(damage==ReaderFault.NonFinite) {
        val refusal=scala.util.Try(store.db.transaction(c => Sql.exec(c,"SELECT '[NaN,0,0]'::vector")))
        munit.Assertions.assert(refusal.isFailure,"pgvector must reject a non-finite physical component")
      }
      probe.fault=Some(damage)
      try work finally probe.fault=None
    }
    def job(id: UUID): JobState = store.job(id).state
    def verdict(id: UUID): Option[String] = store.job(id).error
    def overlapping[A](claim: Claim)(work: => A): A = {
      def set(state: String): Unit = store.db.transaction(c => { Sql.exec(c,"UPDATE ch_jobs SET state=? WHERE id=?",state,claim.jobId); () })
      set("Complete")
      try work finally set("Running")
    }
    def expire(claim: Claim): Unit = store.db.transaction(c => { Sql.exec(c,"UPDATE ch_jobs SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",claim.jobId); () })
    def sweep(claim: Claim): Unit = {
      store.db.transaction(c => Sql.exec(c,"UPDATE ch_jobs SET state='Failed',lease_until=NULL WHERE id=?",claim.jobId))
      new PostgresMaintenance(store.db,logstage.IzLogger()).sweepStaged.unsafeRunSync()
    }
    def indexing(on: Boolean): Unit = store.chooseIndexing(Owner,on)
    def retarget(profile: String,epoch: Long): Unit = store.db.transaction(c => { Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=? WHERE owner=?",profile,epoch,Owner); () })
    def abandoned(key: PiecesPreparationJournal.Key): Boolean = store.db.transaction(c =>
      Sql.one(c,"SELECT generation=run_id FROM ch_staged_generations WHERE generation=?",key.candidate)(_.getBoolean(1)).contains(true))
    def staged(claim: Claim): UUID = store.staged(claim.jobId).get

    // Job transition contract. Physical rows key namespaces by their base64url-encoded UTF-8 bytes.
    private def transitionNamespaceKey(namespace: String): String =
      java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(namespace.getBytes(java.nio.charset.StandardCharsets.UTF_8))
    def readTransition[A](work: (Journal,RetrievalReads,RetrievalReads,AnyRef) => A): A =
      store.db.searchUnits.readJoined { (c,_,pieces,heads) =>
        val drafts=Sql.rows(c,"""SELECT to_jsonb(d)::text,to_jsonb(p)::text FROM pony_retrieval_mf_descriptions d
          LEFT JOIN pony_retrieval_mf_pairs p USING (namespace,root)
          WHERE d.namespace IN (?,?) AND d.request_key IS NOT NULL AND NOT d.retired
          AND (d.assigned IS NULL OR NOT EXISTS (SELECT 1 FROM pony_retrieval_mf_heads h
            WHERE h.namespace=d.namespace AND h.token=d.assigned))
          ORDER BY d.namespace,d.root,p.ordinal""",transitionNamespaceKey(SessionProjection.piecesNamespace),
          transitionNamespaceKey(SessionProjection.headsNamespace))(r => (r.getString(1),Option(r.getString(2))))
        work(new PostgresPiecesPreparation(c),pieces,heads,drafts)
      }
    // The test archive and the owner units do not all use the probe pool. Their joined readback is the oracle here.
    def observeTransitionWrites[A](observe: (String,String) => Unit)(work: => A): A = work
    def transitionJob(id: UUID): PiecesPreparationContract.TransitionJob = store.db.transaction { c =>
      Sql.one(c,"SELECT state,run_id,fence,indexing_epoch,lease_until FROM ch_jobs WHERE id=?",id) { r =>
        PiecesPreparationContract.TransitionJob(JobState.parse(r.getString(1)).get,r.getObject(2,classOf[UUID]),
          r.getLong(3),r.getLong(4),Option(r.getTimestamp(5)).map(_.toInstant))
      }.get
    }
    def positionTransitionHold(claim: Claim,pastEnd: Boolean): Unit = store.db.transaction { c =>
      // The record and its replays already observed the real back-off. Pin the queued row on the chosen
      // side of that boundary for the claim probe; elapsed test or scheduler time cannot flip the answer.
      val deadline=if(pastEnd) "-infinity" else "infinity"
      munit.Assertions.assertEquals(Sql.exec(c,"""UPDATE ch_jobs SET lease_until=?::timestamptz
        WHERE id=? AND run_id=? AND fence=? AND state='Queued' AND lease_until IS NOT NULL""",deadline,claim.jobId,claim.runId,claim.fence),1)
    }
    def loseTransitionRecord[A](provider: Boolean)(work: SessionArchive => A): A = {
      val operation=if(provider) StoreOperation.HoldProvider else StoreOperation.HoldTransient
      store.failing(StoreFault(operation,StorageFailureClass.Unavailable,FaultEffect.Lost,1))
      // Record the verdict in the UPDATE's own statement, before JDBC drops the acknowledgement.
      // Reading the verdict later does not put any test scheduling time inside the hold interval.
      store.db.transaction { c =>
        Sql.exec(c,"CREATE TABLE ch_test_hold_observation (future boolean NOT NULL)")
        Sql.exec(c,"""CREATE FUNCTION ch_test_observe_hold() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
          INSERT INTO ch_test_hold_observation VALUES ((NEW.lease_until > clock_timestamp()) IS TRUE);
          RETURN NULL;
          END $$""")
        Sql.exec(c,"""CREATE TRIGGER ch_test_observe_hold AFTER UPDATE ON ch_jobs FOR EACH ROW
          WHEN (OLD.state='Running' AND NEW.state='Queued') EXECUTE FUNCTION ch_test_observe_hold()""")
      }
      try work(store.opened()) finally {
        try {
          val observed=store.db.transaction(c => Sql.rows(c,"SELECT future FROM ch_test_hold_observation")(_.getBoolean(1)))
          munit.Assertions.assertEquals(observed,List(true),"the original record established a future hold")
        } finally store.db.transaction { c =>
          Sql.exec(c,"DROP TRIGGER ch_test_observe_hold ON ch_jobs")
          Sql.exec(c,"DROP FUNCTION ch_test_observe_hold()")
          Sql.exec(c,"DROP TABLE ch_test_hold_observation")
          ()
        }
      }
    }
    def transitionAuth: Auth = store.auth(store.config)
    def startTransitionProfile(config: Config): (SessionArchive,Auth) = {
      val next=store.under(config)
      (next.archive,next.auth(config))
    }
  }

  /** A proxy of the owned database, not an adapter substitute. Faults happen after the named real statement,
    * or after JDBC has sent and observed COMMIT (lost response). The reader fault leaves physical rows intact. */
  private final class Probe extends JdbcConnectionFactory {
    var statement: String => Unit = _ => ()
    var attempting: String => Unit = _ => ()
    var committed: () => Unit = () => ()
    private var beforeCommit: () => Unit = () => ()
    def beforePreparationCommit[A](stop: () => Unit)(run: => A): A = {
      beforeCommit=stop
      try run finally beforeCommit=() => ()
    }
    var rolledBack: () => Unit = () => ()
    var failRollback=false
    var failSnapshotReset=false
    var snapshotResetFailed=false
    var stagedCommit: () => Unit = () => ()
    var rewriteCommitted: () => Unit = () => ()
    var written: () => Unit = () => ()
    var completing: Connection => Unit = _ => ()
    var switched: () => Unit = () => ()
    var fault=Option.empty[ReaderFault]
    var offerRemoved=false
    var sawRemoved=false
    var allUnits=0L
    var allStatements=0L
    var backendPid=0
    var measurePieceRows=false
    var maxPieceRows=0
    var units=0
    var statements=0L
    var nanos=0L
    var censusStatements=0
    var censusNanos=0L
    def open(url: String,properties: Properties): Connection = {
      val physical=JdbcConnectionFactory.driverManager.open(url,properties)
      var preparation=false
      var snapshot=false
      var readOnly=false
      var readCommitted=false
      var switching=false
      var switchKind="root"
      var stagingHeld=0L
      var loadAtLock=0.0
      val host=java.lang.management.ManagementFactory.getOperatingSystemMXBean
      var stagedWrite=false
      var rewrite=false
      var started=0L
      var sent=0
      var pieceRows=0
      wrap(classOf[Connection],physical) { (method,args) =>
        val tagPage=method.getName=="prepareStatement" && offerRemoved && args(0).toString.startsWith("WITH parent_page AS MATERIALIZED") &&
          !args(0).toString.contains("AND tag>?")
        val actual=if(!tagPage) args else {
          // Feed the real candidate reader a full page of removed parent keys before its surviving rows.
          val statement=args(0).toString.replace("SELECT coalesce(p.tag,d.tag) AS tag,coalesce(p.pieces,0)+coalesce(d.delta,0)>0", """SELECT tag,present FROM (
            SELECT coalesce(p.tag,d.tag) AS tag,coalesce(p.pieces,0)+coalesce(d.delta,0)>0 AS present""")
            .replace("ON p.tag=d.tag ORDER BY tag LIMIT ?",s"""ON p.tag=d.tag
              UNION ALL SELECT '${PiecesPreparationContract.RemovedTagPrefix}'||lpad(n::text,8,'0'),false
              FROM generate_series(1,${PiecesPreparation.WorkingRows}) n) tags ORDER BY tag LIMIT ?""")
          Array[AnyRef](statement)++args.drop(1)
        }
        if(method.getName=="commit" && preparation) beforeCommit()
        if(method.getName=="setReadOnly" && args(0)==java.lang.Boolean.FALSE && readOnly && readCommitted && failSnapshotReset) {
          failSnapshotReset=false
          snapshotResetFailed=true
          throw new java.sql.SQLException("snapshot mode reset failed", "XX000")
        }
        val result=call(physical,method,actual)
        method.getName match {
          case "setAutoCommit" if args(0)==java.lang.Boolean.FALSE => started=System.nanoTime(); sent=0; pieceRows=0; snapshot=false; readCommitted=false; switchKind="root"; result
          case "setTransactionIsolation" => snapshot=args(0)==Integer.valueOf(Connection.TRANSACTION_REPEATABLE_READ); result
          case "setReadOnly" => readOnly=args(0)==java.lang.Boolean.TRUE; result
          case "commit" =>
            readCommitted=readOnly
            allUnits+=1L; allStatements+=sent
            val notify=preparation
            val notifyStaged=stagedWrite
            val notifySwitch=switching
            val notifyRewrite=rewrite
            rewrite=false
            preparation=false
            stagedWrite=false
            switching=false
            if(notifyStaged) stagedCommit()
            if(notifyRewrite) rewriteCommitted()
            if(notifySwitch) {
              println(s"PIECES SWITCH: $switchKind prepared statements=$sent locksMs=${(System.nanoTime()-stagingHeld)/1000000.0} load=$loadAtLock/${host.getSystemLoadAverage}")
              switched()
            }
            if(notify) {
              units+=1; statements+=sent; nanos+=System.nanoTime()-started
              committed()
            }
            result
          case "rollback" if args.isEmpty =>
            val notify=preparation
            rewrite=false
            preparation=false
            stagedWrite=false
            switching=false
            if(notify) rolledBack()
            if(failRollback) { failRollback=false; throw new java.sql.SQLException("rollback reply lost", "08006") }
            result
          case "prepareStatement" =>
            val sql=args(0).toString
            if(!switching && !snapshot && !readOnly && sql.startsWith("SELECT * FROM ch_pieces_preparation WHERE")) preparation=true
            if(sql.startsWith("SELECT (st.resume->>'pieces')::int,")) switching=true
            if(sql=="LOCK TABLE ch_chunks IN ACCESS SHARE MODE") switchKind="incremental"
            if(switching && sql.startsWith("INSERT INTO ch_generation_retirements(generation,payload)")) switchKind="replacement"
            val prepared=result.asInstanceOf[PreparedStatement]
            val searched=sql.startsWith("SELECT count(*) FROM ch_chunks ch JOIN ch_search_chunks s ON s.id=ch.id")
            wrap(classOf[PreparedStatement],prepared) { (method,args) =>
              val executing=method.getName.startsWith("execute")
              if(executing) attempting(sql)
              if(executing && switching && sql.startsWith("UPDATE ch_jobs SET state='Complete'")) completing(physical)
              val beforeCensus=if(executing && searched) System.nanoTime() else 0L
              val value=call(prepared,method,args)
              if(executing && searched) { censusStatements+=1; censusNanos+=System.nanoTime()-beforeCensus }
              if(executing) {
                backendPid=physical.unwrap(classOf[org.postgresql.PGConnection]).getBackendPID
                if(sql.startsWith("SELECT pg_advisory_xact_lock_shared(hashtextextended")) {
                  stagingHeld=System.nanoTime(); loadAtLock=host.getSystemLoadAverage
                }
                if(switching && sql.startsWith("WITH switched AS (INSERT INTO pony_retrieval_mf_heads")) written()
                sent+=1
                if(sql.startsWith("UPDATE ch_staged_generations SET phase=?,resume=?")) stagedWrite=true
                if(sql.startsWith("DELETE FROM ch_chunks WHERE generation=? AND ordinal>=(SELECT min(ordinal)")) rewrite=true
                statement(sql)
                if(tagPage) sawRemoved=true
              }
              val piecePage=sql.startsWith("WITH slots AS MATERIALIZED")
              val stageState=sql.startsWith("SELECT g.id,g.revision,g.profile,g.lineage,st.resume")
              if(method.getName=="executeQuery" && ((measurePieceRows && piecePage) || (fault.nonEmpty && (piecePage || stageState || searched)))) {
                val rows=value.asInstanceOf[ResultSet]
                wrap(classOf[ResultSet],rows) { (method,args) =>
                  val value=call(rows,method,args)
                  if(measurePieceRows && piecePage && method.getName=="next" && value==java.lang.Boolean.TRUE) {
                    pieceRows+=1
                    maxPieceRows=maxPieceRows.max(pieceRows)
                  }
                  val position=args.headOption
                  fault match {
                    case Some(ReaderFault.Absent) if piecePage && method.getName=="getBytes" && position.contains(Integer.valueOf(6)) => null
                    case Some(ReaderFault.NonFinite) if piecePage && method.getName=="getBytes" && position.contains(Integer.valueOf(6)) =>
                      val bytes=value.asInstanceOf[Array[Byte]].clone()
                      java.nio.ByteBuffer.wrap(bytes).putInt(2*java.lang.Short.BYTES,java.lang.Float.floatToRawIntBits(Float.NaN))
                      bytes
                    case Some(ReaderFault.Oversized) if piecePage && method.getName=="getString" && position.contains("value") =>
                      Wire.parse(value.toString).mapObject(_.add("text",io.circe.Json.fromString(WidePiece))).noSpaces
                    case Some(ReaderFault.OverCount) if stageState && method.getName=="getLong" && position.contains(Integer.valueOf(6)) =>
                      java.lang.Long.valueOf(RetrievalUnit.MaxManifestPieces.toLong+1)
                    case Some(ReaderFault.OverCount) if searched && method.getName=="getLong" && position.contains(Integer.valueOf(1)) =>
                      java.lang.Long.valueOf(RetrievalUnit.MaxManifestPieces.toLong+1)
                    case Some(ReaderFault.OverCount) if piecePage => throw new AssertionError("pieces read despite the count refusal")
                    case _ => value
                  }
                }
              } else value
            }
          case _ => result
        }
      }
    }
    private def wrap[A <: AnyRef](kind: Class[A],target: A)(handle: (Method,Array[AnyRef]) => AnyRef): A =
      kind.cast(Proxy.newProxyInstance(kind.getClassLoader,Array[Class[?]](kind),(_,method,raw) => handle(method,Option(raw).getOrElse(Array.empty[AnyRef]))))
    private def call(target: AnyRef,method: Method,args: Array[AnyRef]): AnyRef =
      try method.invoke(target,args*) catch { case wrapped: InvocationTargetException => throw wrapped.getCause }
  }

  // Index sweep fixture composition. These are the same joined units as maintenance, with a way to
  // stop after a statement or a successful port call and before the unit can commit.
  def sweep(config: Config,budget: Int)(work: (PiecesSweepContract.Store,PostgresStore,SweepProbe) => Unit): Unit =
    sweepWith(config,budget,sameAdmission=false)(work)

  def sweepSameAdmission(config: Config,budget: Int)(work: (PiecesSweepContract.Store,PostgresStore,SweepProbe) => Unit): Unit =
    sweepWith(config,budget,sameAdmission=true)(work)

  private def sweepWith(config: Config,budget: Int,sameAdmission: Boolean)(work: (PiecesSweepContract.Store,PostgresStore,SweepProbe) => Unit): Unit =
    instrumented(config,SpaceForm.Piece) { (fixture,store,probe) =>
      Using.Manager { use =>
        // Replicas contend on SQL locks but not on the process's publication permit.
        val sweepConnection=if(sameAdmission) fixture.sweepDatabase else use(Database.withFactory(config,store.catalog,probe))
        val log=new WorkerLog
        val db=sweepConnection.maintenance
        var observer: String => Unit = _ => ()
        val units=new PostgresSearchUnits(db,config.indexingPolicy,(ns,op) => if(ns==SessionProjection.piecesNamespace) observer(op))
        var sweep=PostgresMaintenance.sweep(db,units,budget)
        val collector=PostgresMaintenance.collection(units,PiecesCollection.stepsPerNamespace,java.time.Clock.systemUTC())
        val ports=new PiecesSweepContract.Store {
          val preparation=fixture
          def maintenance: StorageMaintenance = new PostgresMaintenance(db,log.logger,PostgresMaintenance.partsPerStatement,
            PostgresMaintenance.statementsPerPass,TextVectorErasure.vectorsPerStatement,TextVectorErasure.vectorLockWait,collector,sweep)
          def sweepOnly: Unit = sweep.pass(log.logger)
          def logs: List[String] = log.lines
          def purge(id: UUID): Unit = {
            Check(new PostgresOwnerMutations(new PostgresAccountUnits(fixture.sweepDatabase)).mutate(Owner)(_.purge(id)),"internal","fixture source not found")
          }
          def storedRows: Option[(Int,Int)] = Some(store.db.transaction(PostgresPiecesCollectionTest.storedRows))
          def backlog(namespace: PiecesCollection.Namespace): CollectionBacklog = units.collectionBacklog(namespace)
          def restartSweep(): Unit = sweep=PostgresMaintenance.sweep(db,units,budget)
          def observeSweep[A](observe: String => Unit)(run: => A): A = {
            observer=observe
            try run finally observer=_ => ()
          }
        }
        work(ports,store,new SweepProbe(probe))
      }.get
    }

  final class SweepProbe private[PostgresPiecesPreparationFixture] (probe: Probe) {
    def beforePreparationCommit[A](stop: () => Unit)(run: => A): A = probe.beforePreparationCommit(stop)(run)
    def statements: Long = probe.allStatements
    def backendPid: Int = probe.backendPid
    def trying[A](at: String => Unit)(run: => A): A = {
      probe.attempting=at
      try run finally probe.attempting=_ => ()
    }
    def observing[A](at: String => Unit)(run: => A): A = {
      probe.statement=at
      try run finally probe.statement=_ => ()
    }
  }

  // Index collection fixture composition.
  def collection(config: Config)(work: (PiecesPreparationContract.Fixture,PostgresStore) => Unit): Unit =
    instrumented(config,SpaceForm.Piece)((fixture,store,_) => work(fixture,store))
}
