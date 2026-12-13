package chronicle

import chronicle.api.IngestRequest
import java.util.concurrent.{CountDownLatch,TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean,AtomicInteger}
import ponygirls.retrieval.RetrievalUnit

final class PostgresPiecesSweepTest extends PiecesSweepContract(PostgresPiecesSweepTest.Backend) {
  import PiecesPreparationContract.{Owner,claim,request,rows,SwitchStop}
  import PiecesPreparationJournal.*

  private val settings=Fixtures.config()
  private val vector=List(1.0,0.0,0.0)
  private enum Actor { case Preparation, Switch, Purge, Fill }
  private final class Gate {
    private val entered=new CountDownLatch(1)
    private val release=new CountDownLatch(1)
    def stop(): Unit = {
      entered.countDown()
      if(!release.await(UploadHooks.patience.toSeconds,TimeUnit.SECONDS)) throw new IllegalStateException("paused unit was not released")
    }
    def await(): Unit = if(!entered.await(UploadHooks.patience.toSeconds,TimeUnit.SECONDS))
      throw new IllegalStateException("unit did not reach the interleaving")
    def open(): Unit = release.countDown()
  }
  private def checkpoint(f: PiecesPreparationContract.Fixture,key: Key): Attempt = f.joined((j,_) => j.history(key).last)

  for(examine <- List(false,true)) test(s"sweep ${if(examine) "examination" else "seek"} defers when preparation holds the process publication permit") {
    PostgresPiecesPreparationFixture.sweepSameAdmission(settings,2) { (store,_,probe) =>
      val f=store.preparation
      val id=f.archive.ingest(Owner,request(2,None,0)).sessionId
      val c=claim(f,settings)
      val supplied=rows(c,1,vector)
      val a=hold(f,c,supplied,Stop.Seal)
      val db=f.archive.asInstanceOf[PostgresArchive].db.maintenance
      val lane=new PostgresPiecesSweep(db,db.searchUnits)
      val selected=lane.seek(None,None,2).get.head
      val gate=new Gate
      val trace=new PiecesCarryFixture.Trace(PiecesCarry.WorkingSlots)
      trace.status=(_,work) => { gate.stop(); work() }
      val (_,preparation)=UploadHooks.started("preparation holding the local publication permit") {
        f.traceCarry(trace)(f.archive.publishProblems(c,supplied))
      }
      try {
        gate.await()
        val prior=probe.statements
        val (thread,sweeping)=UploadHooks.started("sweep at the local publication gate") {
          if(examine) Some(lane.examine(selected)) else { store.sweepOnly; None }
        }
        def waiting: Boolean = thread.getState==Thread.State.TIMED_WAITING && thread.getStackTrace.exists(frame =>
          frame.getClassName==classOf[Database.PublicationGate].getName)
        var queued=false
        val observed=PiecesCollectionContract.observed { queued=waiting; queued || sweeping.isDone }
        assert(observed)
        assert(!queued,"sweep queued behind preparation at Chronicle's publication gate")
        val result=UploadHooks.outcome(sweeping)
        if(examine) assertEquals(result,Some(PiecesSweep.Result.Busy))
        else assert(store.logs.exists(_.contains("busy=1")))
        assertEquals(probe.statements,prior)
      } finally gate.open()
      assert(UploadHooks.outcome(preparation))
      assert(checkpoint(f,a.key).receipt.exists(_.isInstanceOf[Receipt.Installed]))
      assertEquals(f.archive.session(Owner,id).view.generationId,Some(a.key.candidate))
    }
  }

  test("an upgrade seeds superseded and tombstoned work in bounded pages alongside new notices") {
    PostgresPiecesPreparationFixture.sweep(settings,1) { (store,db,_) =>
      val f=store.preparation
      PostgresAdapter.removePruneSchema(db.db)
      def initial(): (IngestRequest,Key) = {
        val original=request(2,None,0)
        val id=f.archive.ingest(Owner,original).sessionId
        val c=claim(f,settings)
        assert(f.archive.publishProblems(c,rows(c,1,vector)))
        (original,Key(id,f.archive.session(Owner,id).view.generationId.get))
      }
      def replace(original: IngestRequest): Unit = {
        f.archive.ingest(Owner,request(2,Some(original.source),1))
        val next=claim(f,settings)
        assert(f.archive.publishProblems(next,rows(next,1,vector)))
      }
      val (original,old)=initial()
      val (_,purged)=initial()
      val (later,live)=initial()
      replace(original)
      store.purge(purged.session)
      db.db.initialize()
      store.sweepOnly
      assert(checkpoint(f,live).receipt.nonEmpty)
      assert(Vector(old,purged).count(k => f.joined((j,_) => j.latest(k)).nonEmpty)>=1)
      replace(later)
      // Restart while the persisted upgrade page still has work, and after the trigger took a new handoff.
      store.restartSweep()
      (1 to 8).foreach(_ => store.sweepOnly)
      Vector(old,purged,live).foreach(k => assertEquals(f.joined((j,_) => j.latest(k)),None))
      val current=Key(live.session,f.archive.session(Owner,live.session).view.generationId.get)
      assert(checkpoint(f,current).receipt.nonEmpty)
    }
  }

  test("a busy prune source uses its budget without preventing the next notice") {
    PostgresPiecesPreparationFixture.sweep(settings,1) { (store,db,_) =>
      val f=store.preparation
      val dead=Vector.fill(2) {
        val original=request(2,None,0)
        val id=f.archive.ingest(Owner,original).sessionId
        val c=claim(f,settings)
        assert(f.archive.publishProblems(c,rows(c,1,vector)))
        val prior=Key(id,f.archive.session(Owner,id).view.generationId.get)
        f.archive.ingest(Owner,request(2,Some(original.source),1))
        val next=claim(f,settings)
        assert(f.archive.publishProblems(next,rows(next,1,vector)))
        prior
      }.sortBy(_.session.toString)
      db.db.transaction { c =>
        Sql.one(c,"SELECT 1 FROM ch_sources WHERE id=? FOR NO KEY UPDATE",dead.head.session)(_ => true)
        store.sweepOnly
        assert(checkpoint(f,dead.head).receipt.nonEmpty)
        assert(checkpoint(f,dead.last).receipt.nonEmpty)
        store.sweepOnly
        assertEquals(f.joined((j,_) => j.latest(dead.last)),None)
      }
      store.sweepOnly
      assertEquals(f.joined((j,_) => j.latest(dead.head)),None)
    }
  }

  for(budget <- List(1,2)) test(s"a busy receipt is passed over within a tombstone notice and revisited with budget $budget") {
    PostgresPiecesPreparationFixture.sweep(settings,budget) { (store,db,_) =>
      val f=store.preparation
      PostgresAdapter.removePruneSchema(db.db)
      val original=request(2,None,0)
      val id=f.archive.ingest(Owner,original).sessionId
      def publish(): Key = {
        val c=claim(f,settings)
        assert(f.archive.publishProblems(c,rows(c,1,vector)))
        Key(id,f.archive.session(Owner,id).view.generationId.get)
      }
      val old=publish()
      f.archive.ingest(Owner,request(2,Some(original.source),1))
      val ordered=Vector(old,publish()).sortBy(_.candidate.toString)
      store.purge(id)
      db.db.initialize()
      // Both receipts predate pruning. The seed discovers them under one tombstone notice, not one per key.
      assert(new PostgresPiecesSweep(db.db,db.db.searchUnits).seedPrunes(ordered.size))
      val first=ordered.head
      val other=ordered.last
      val receipt=checkpoint(f,first)
      PostgresAdapter.withPruneReceiptLock(db.db,first,receipt.number) {
        store.sweepOnly
        assertEquals(checkpoint(f,first),receipt)
        if(budget==1) {
          assert(checkpoint(f,other).receipt.nonEmpty)
          store.sweepOnly
        }
        assertEquals(f.joined((j,_) => j.latest(other)),None)
        assertEquals(checkpoint(f,first),receipt)
        // A seek from the held row now reaches the tail, but the notice must not be acknowledged.
        store.sweepOnly
        if(budget==1) store.sweepOnly
        assert(PostgresAdapter.hasPiecesPrune(db.db,id))
      }
      store.sweepOnly
      assertEquals(f.joined((j,_) => j.latest(first)),None)
      store.sweepOnly
      assert(!PostgresAdapter.hasPiecesPrune(db.db,id))
    }
  }

  test("overlapping a new checkpoint with detached pruning leaves no older marker") {
    PostgresPiecesPreparationFixture.sweep(settings,1) { (store,db,probe) =>
      val f=store.preparation
      val original=request(2,None,0)
      val id=f.archive.ingest(Owner,original).sessionId
      def advance(previous: Int): Unit = {
        if(previous>0) f.archive.ingest(Owner,request(2,Some(original.source),previous))
        val c=claim(f,settings)
        assert(f.archive.publishProblems(c,rows(c,1,vector)))
      }
      advance(0)
      advance(1)
      f.archive.ingest(Owner,request(2,Some(original.source),2))
      val c=claim(f,settings)
      val supplied=rows(c,1,vector)
      val a=hold(f,c,supplied,Stop.Seal)
      f.archive.discardCheckpoints(c,IndexingStage.Embedding,0)
      store.sweepOnly
      val token=a.stage.get
      assert(checkpoint(f,a.key).stage.contains(token))
      f.joined((_,index) => index.purgeManifest(id.toString,token.incarnation))

      val gate=new Gate
      val worker="new checkpoint not yet committed"
      val inserted=new AtomicBoolean(false)
      val stopped=new AtomicBoolean(false)
      probe.observing(sql => if(Thread.currentThread().getName==worker && sql.startsWith("INSERT INTO ch_pieces_preparation")) inserted.set(true)) {
        probe.beforePreparationCommit(() => if(Thread.currentThread().getName==worker && inserted.get() && !stopped.getAndSet(true)) gate.stop()) {
          val (_,publishing)=UploadHooks.started(worker)(f.archive.publishProblems(c,supplied))
          try {
            gate.await()
            assertEquals(checkpoint(f,a.key),a.retired(true))
            (1 to 5).foreach(_ => store.sweepOnly)
          } finally gate.open()
          assert(UploadHooks.outcome(publishing))
        }
      }
      (1 to 5).foreach(_ => store.sweepOnly)
      assert(checkpoint(f,a.key).receipt.exists(_.isInstanceOf[Receipt.Installed]))
      assert(!PostgresAdapter.hasPiecesAttempt(db.db,a.key,a.number))
    }
  }

  test("intermittent source contention does not reset a guarded anchor frontier") {
    PostgresPiecesPreparationFixture.sweep(settings,1) { (store,db,_) =>
      val f=store.preparation
      val original=request(2,None,0)
      val id=f.archive.ingest(Owner,original).sessionId
      val initial=claim(f,settings)
      assert(f.archive.publishProblems(initial,rows(initial,1,vector)))
      f.archive.ingest(Owner,request(2,Some(original.source),1))
      val c=claim(f,settings)
      val ordered=Vector(vector,List(0.0,1.0,0.0)).map { offered =>
        val supplied=rows(c,1,offered)
        val a=hold(f,c,supplied,Stop.Seal)
        f.archive.discardCheckpoints(c,IndexingStage.Embedding,0)
        store.sweepOnly
        (a,supplied)
      }.sortBy(_._1.stage.get.version)
      assert(f.archive.publishProblems(c,ordered.head._2))
      val retained=checkpoint(f,ordered.head._1.key)
      val detached=ordered.last._1
      val token=detached.stage.get
      f.joined((_,index) => index.purgeManifest(id.toString,token.incarnation))
      assertEquals(f.joined((j,_) => j.replacement(detached.key,false,token.version,token.incarnation)),Some(detached.retired(true)))
      store.sweepOnly // The current receipt comes first in the replacement index under this candidate.
      db.db.transaction { c =>
        Sql.one(c,"SELECT 1 FROM ch_sources WHERE id=? FOR NO KEY UPDATE",id)(_ => true)
        store.sweepOnly
      }
      store.sweepOnly
      assertEquals(f.joined((j,_) => j.replacement(detached.key,false,token.version,token.incarnation)),None)
      assertEquals(checkpoint(f,retained.key),retained)
    }
  }

  test("a locked predecessor notice does not hide the next notice of the same source") {
    PostgresPiecesPreparationFixture.sweep(settings,1) { (store,db,_) =>
      val f=store.preparation
      val original=request(2,None,0)
      val id=f.archive.ingest(Owner,original).sessionId
      def current() = Key(id,f.archive.session(Owner,id).view.generationId.get)
      val first=claim(f,settings)
      val retired=hold(f,first,rows(first,1,vector),Stop.Seal)
      val token=retired.stage.get
      def anchor() = f.joined((j,_) => j.replacement(retired.key,false,token.version,token.incarnation))
      f.archive.discardCheckpoints(first,IndexingStage.Embedding,0)
      store.sweepOnly
      assert(f.archive.publishProblems(first,rows(first,1,List(0.0,1.0,0.0))))
      val a=current()
      f.archive.ingest(Owner,request(2,Some(original.source),1))
      val second=claim(f,settings)
      assert(f.archive.publishProblems(second,rows(second,1,vector)))
      val b=current()
      f.archive.ingest(Owner,request(2,Some(original.source),2))
      val third=claim(f,settings)
      assert(f.limitCount(0)(f.archive.publishProblems(third,rows(third,1,vector))))
      val c=current()
      val omission=checkpoint(f,c)
      assert(omission.receipt.exists {
        case Receipt.NotIndexed(Some(detached),_) => detached.incarnation==token.incarnation
        case _ => false
      })
      assertEquals(anchor(),Some(retired.retired(true)))
      val ordered=Vector(a,b).sortBy(_.candidate.toString)
      PostgresAdapter.withPruneNoticeLock(db.db,ordered.head) {
        (1 to 4).foreach(_ => store.sweepOnly)
        assert(checkpoint(f,ordered.head).receipt.nonEmpty)
        assert(!f.joined((j,_) => j.history(ordered.last)).exists(_.receipt.nonEmpty))
        assertEquals(anchor(),None)
        assertEquals(checkpoint(f,c),omission)
      }
    }
  }

  test("a busy detached replacement does not hide a later one or acknowledge the tombstone") {
    PostgresPiecesPreparationFixture.sweep(settings,1) { (store,db,_) =>
      val f=store.preparation
      val id=f.archive.ingest(Owner,request(2,None,0)).sessionId
      val c=claim(f,settings)
      val anchors=Vector(vector,List(0.0,1.0,0.0)).map { offered =>
        val a=hold(f,c,rows(c,1,offered),Stop.Seal)
        f.archive.discardCheckpoints(c,IndexingStage.Embedding,0)
        store.sweepOnly
        a
      }.sortBy(_.stage.get.version)
      def anchor(a: Attempt): Option[Attempt] = {
        val token=a.stage.get
        f.joined((j,_) => j.replacement(a.key,false,token.version,token.incarnation))
      }
      val first=anchors.head
      val later=anchors.last
      assertEquals(anchor(first),Some(first.retired(true)))
      assertEquals(anchor(later),Some(later.retired(true)))
      store.purge(id)
      PostgresAdapter.withPruneReceiptLock(db.db,first.key,first.number) {
        store.sweepOnly
        assertEquals(anchor(later),Some(later.retired(true)))
        store.sweepOnly
        assertEquals(anchor(later),None)
        store.sweepOnly
        assertEquals(anchor(first),Some(first.retired(true)))
        assert(PostgresAdapter.hasPiecesPrune(db.db,id))
      }
      store.sweepOnly
      store.sweepOnly
      assertEquals(anchor(first),None)
      assert(!PostgresAdapter.hasPiecesPrune(db.db,id))
    }
  }

  test("a failed anchor transaction rolls back its deletion and leaves the notice pending") {
    PostgresPiecesPreparationFixture.sweep(settings,1) { (store,db,probe) =>
      val f=store.preparation
      val id=f.archive.ingest(Owner,request(2,None,0)).sessionId
      val c=claim(f,settings)
      val a=hold(f,c,rows(c,1,vector),Stop.Seal)
      val token=a.stage.get
      def anchor() = f.joined((j,_) => j.replacement(a.key,false,token.version,token.incarnation))
      f.archive.discardCheckpoints(c,IndexingStage.Embedding,0)
      store.sweepOnly
      store.purge(id)
      val stop=new RuntimeException("stop after deleting a detached anchor")
      val failure=intercept[RuntimeException] {
        probe.observing(sql => if(sql.startsWith("DELETE FROM ch_pieces_preparation WHERE session_id=? AND candidate=? AND attempt=?")) throw stop) {
          store.sweepOnly
        }
      }
      assert(failure eq stop)
      assertEquals(anchor(),Some(a.retired(true)))
      assert(PostgresAdapter.hasPiecesPrune(db.db,id))
      store.restartSweep()
      store.sweepOnly
      assertEquals(anchor(),None)
    }
  }

  for(acknowledged <- List(false,true)) test(s"repairing a legacy tombstone revisits its detached replacement only if still noticed (acknowledged=$acknowledged)") {
    PostgresPiecesPreparationFixture.sweep(settings,1) { (store,db,_) =>
      val f=store.preparation
      val id=f.archive.ingest(Owner,request(2,None,0)).sessionId
      val c=claim(f,settings)
      val a=hold(f,c,rows(c,1,vector),Stop.Seal)
      val token=a.stage.get
      f.archive.discardCheckpoints(c,IndexingStage.Embedding,0)
      store.sweepOnly
      PostgresAdapter.tombstoneBeforeSearchDetach(db.db,id)
      store.sweepOnly
      if(acknowledged) store.sweepOnly
      assertEquals(PostgresAdapter.hasPiecesPrune(db.db,id),!acknowledged)
      assertEquals(f.readIndex((i,_) => i.incarnation(id.toString)),token.incarnation)
      val result=new SearchFillFixture.Fixture(db).run()
      assert(result.complete)
      assert(f.readIndex((i,_) => i.incarnation(id.toString)).epoch>token.incarnation.epoch)
      assertEquals(PostgresAdapter.hasPiecesPrune(db.db,id),!acknowledged)
      if(acknowledged) store.restartSweep()
      store.sweepOnly
      val residual=Option.when(acknowledged)(a.retired(true))
      assertEquals(f.joined((j,_) => j.replacement(a.key,false,token.version,token.incarnation)),residual)
      assertEquals(f.joined((j,_) => j.history(a.key)),residual.toVector)
    }
  }

  for((purge,base) <- List((false,false),(true,false),(true,true)))
    test(s"retiring a fill checkpoint that committed after notice acknowledgement (purge=$purge, base=$base)") {
    PostgresPiecesPreparationFixture.sweep(settings,2) { (store,db,probe) =>
      val f=store.preparation
      val original=request(2,None,0)
      val id=f.archive.ingest(Owner,original).sessionId
      val c=claim(f,settings)
      assert(f.withoutPreparation(f.archive.publishProblems(c,rows(c,1,vector))))
      val key=Key(id,f.archive.session(Owner,id).view.generationId.get)
      val successor=Option.unless(purge) {
        f.archive.ingest(Owner,request(2,Some(original.source),1))
        claim(f,settings)
      }
      val gate=new Gate
      val first=new AtomicBoolean(true)
      val worker="old omitted fill before commit"
      probe.beforePreparationCommit(() => if(Thread.currentThread().getName==worker && first.getAndSet(false)) gate.stop()) {
        val (_,filling)=UploadHooks.started(worker)(f.fill(id,0))
        try {
          gate.await()
          if(purge) store.purge(id)
          else {
            // A second replica has its own local publication permit; only PostgreSQL guards meet the paused fill.
            val replica=new PostgresArchive(db.db,settings) { override protected def piecesCountLimit: Int = 0 }
            successor.foreach(next => assert(replica.publishProblems(next,rows(next,1,vector))))
          }
          store.sweepOnly
          assertEquals(f.joined((j,_) => j.latest(key)),None)
          // Observe the actual handoff loss: the notice was acknowledged while the first row was invisible.
          assert(!PostgresAdapter.hasPiecesPrune(db.db,id))
        } finally gate.open()
        assertEquals(UploadHooks.outcome(filling),PiecesFill.Outcome.Stale)
      }
      val omitted=checkpoint(f,key)
      assertEquals(omitted.state,State.NotIndexable)
      assertEquals(omitted.receipt,None)
      if(base) {
        PostgresAdapter.baseSettlePurgedFill(db.db,key)
        val live=f.archive.ingest(Owner,request(2,None,0)).sessionId
        val running=claim(f,settings)
        val offered=rows(running,1,vector)
        val seal=hold(f,running,offered,Stop.Seal)
        assertEquals(seal.key.session,live)
        store.restartSweep()
        store.sweepOnly
        val (marker,deadCount,liveCount)=f.joined((j,_) => (j.latest(key),j.openCount(key),j.openCount(seal.key)))
        assertEquals(marker,Some(omitted.retired(false)))
        assertEquals(deadCount,0)
        assertEquals(liveCount,1)
        assertEquals(checkpoint(f,seal.key),seal)
        assert(f.archive.publishProblems(running,offered))
        assert(checkpoint(f,seal.key).receipt.exists(_.isInstanceOf[Receipt.Installed]))
      } else {
        store.sweepOnly
        assertEquals(checkpoint(f,key).state,State.Abandoned)
        store.sweepOnly
        assertEquals(f.joined((j,_) => j.latest(key)),None)
      }
    }
  }

  for(actor <- Actor.values; sweepFirst <- List(false,true)) test(s"$actor and sweep serialize (sweep first: $sweepFirst)") {
    PostgresPiecesPreparationFixture.sweep(settings,2) { (store,db,probe) =>
      val f=store.preparation
      val id=f.archive.ingest(Owner,request(2,None,0)).sessionId
      val c=claim(f,settings)
      val supplied=rows(c,1,vector)
      val a=if(actor==Actor.Fill) {
        assert(f.withoutPreparation(f.archive.publishProblems(c,supplied)))
        val key=Key(id,f.archive.session(Owner,id).view.generationId.get)
        val hooks=new PiecesFillFixture.Hooks
        val stopped=new RuntimeException("stop fill after its seal")
        hooks.committed=() => if(checkpoint(f,key).state==State.Sealed) throw stopped
        assert(intercept[RuntimeException](f.withFill(hooks)(f.fill(id,RetrievalUnit.MaxManifestPieces))) eq stopped)
        checkpoint(f,key)
      } else hold(f,c,supplied,Stop.Seal)
      val actorName="pieces actor beside sweep"
      def normal(): Unit = actor match {
        case Actor.Purge => store.purge(id)
        case Actor.Fill =>
          val result=f.fill(id,RetrievalUnit.MaxManifestPieces)
          assertEquals(result,PiecesFill.Outcome.Installed)
        case Actor.Preparation | Actor.Switch =>
          val result=f.archive.publishProblems(c,supplied)
          assert(result)
      }
      if(!sweepFirst) {
        val gate=new Gate
        val whenLocked=new PiecesCarryFixture.Trace(PiecesCarry.WorkingSlots)
        whenLocked.status=(_,work) => { gate.stop(); work() }
        val fill=new PiecesFillFixture.Hooks
        fill.beforeIndex=Some(op => if(op=="stageStatus") gate.stop())
        val atStatement: String => Unit = sql =>
          if(Thread.currentThread().getName==actorName && actor==Actor.Purge && sql.startsWith("UPDATE ch_sources SET tombstone=true")) gate.stop()
        probe.observing(atStatement) {
          val (_,running)=UploadHooks.started(actorName) {
            actor match {
              case Actor.Preparation => f.traceCarry(whenLocked) { normal(); true }
              case Actor.Switch => f.atSwitch(SwitchStop.Written)(() => gate.stop()) { normal(); true }
              case Actor.Purge => normal()
              case Actor.Fill => f.withFill(fill)(normal())
            }
          }
          try {
            gate.await()
            val logBefore=store.logs.size
            val tried=new AtomicBoolean
            probe.trying(sql => if(Thread.currentThread().getName!=actorName) {
              val attempt=if(actor==Actor.Purge) sql.startsWith("SELECT published FROM ch_sources") && sql.endsWith("NOWAIT")
                else sql.startsWith("SELECT pg_try_advisory_xact_lock(")
              if(attempt) tried.set(true)
            }) {
              val (_,sweeping)=UploadHooks.started("sweep beside live actor")(store.sweepOnly)
              UploadHooks.outcome(sweeping)
            }
            assert(tried.get(),"sweep did not try the actor's lock")
            assert(store.logs.drop(logBefore).exists(_.contains("busy=1")))
          } finally gate.open()
          UploadHooks.outcome(running)
        }
      } else {
        val scan=new Gate
        val beforeActor=new Gate
        val sweepPid=new AtomicInteger
        val beforePreparation=new PiecesCarryFixture.Trace(PiecesCarry.WorkingSlots)
        beforePreparation.before=() => beforeActor.stop()
        def contender(): Unit = actor match {
          case Actor.Preparation => f.traceCarry(beforePreparation) { normal(); true }; ()
          case Actor.Switch => f.afterCommit(() => if(Thread.currentThread().getName==actorName) beforeActor.stop()) { normal(); true }; ()
          case Actor.Purge => normal()
          case Actor.Fill =>
            val refused=intercept[StorageFailure](f.fill(id,RetrievalUnit.MaxManifestPieces))
            assertEquals(refused.failureClass,StorageFailureClass.ConflictWithWriter)
        }
        probe.observing(sql => if(sql.startsWith("SELECT * FROM ch_pieces_preparation") && sql.contains("FOR UPDATE NOWAIT")) {
          sweepPid.set(probe.backendPid)
          scan.stop()
        }) {
          val already=Option.when(actor==Actor.Preparation || actor==Actor.Switch)(UploadHooks.started(actorName)(contender())._2)
          try {
            if(already.nonEmpty) beforeActor.await()
            val (_,sweeping)=UploadHooks.started("sweep before live actor")(store.sweepOnly)
            try {
              scan.await()
              val running=already.getOrElse(UploadHooks.started(actorName)(contender())._2)
              beforeActor.open()
              if(actor==Actor.Fill) UploadHooks.outcome(running)
              else {
                var blocked=false
                PiecesCollectionContract.observed {
                  blocked=PostgresAdapter.sweepBlocks(db.db,sweepPid.get())
                  blocked || running.isDone
                }
                if(!blocked && running.isDone) UploadHooks.outcome(running)
                assert(blocked,"the writer did not reach the sweep's Chronicle lock")
              }
              scan.open()
              UploadHooks.outcome(sweeping)
              UploadHooks.outcome(running)
            } finally scan.open()
          } finally beforeActor.open()
        }
        if(actor==Actor.Fill) {
          assertEquals(checkpoint(f,a.key),a)
          normal()
        }
      }
      if(actor==Actor.Purge) {
        store.sweepOnly
        assertEquals(checkpoint(f,a.key).state,State.Abandoned)
        assert(f.readIndex((i,_) => !i.incarnation(id.toString).live))
        store.sweepOnly
        assertEquals(f.joined((j,_) => j.latest(a.key)),None)
      } else {
        val installed=checkpoint(f,a.key)
        assertEquals(installed.stage,a.stage)
        assert(installed.receipt.exists(_.isInstanceOf[Receipt.Installed]))
      }
    }
  }
}

private object PostgresPiecesSweepTest {
  object Backend extends PiecesSweepContract.Backend {
    def use(config: Config,budget: Int)(work: PiecesSweepContract.Store => Unit): Unit =
      PostgresPiecesPreparationFixture.sweep(config,budget)((fixture,_,_) => work(fixture))
  }
}

/** On demand, through the real maintenance entry on a runner-owned database. */
object PostgresPiecesSweepMeasurement {
  import cats.effect.unsafe.implicits.global
  import PiecesPreparationContract.{Owner,claim,request,rows}
  import PiecesPreparationJournal.{Key,State}
  import PiecesCarryFixture.Line
  import scala.util.Using

  def main(args: Array[String]): Unit = {
    val budget=32
    val count=2643
    val settled=20000
    val base=PiecesCarryFixture.config
    val dims=768
    val vector=List.tabulate(dims)(i => ((i*13)%127-64)/64.0)
    val settings=base.copy(embedding=base.embedding.copy(dimensions=dims))
    def load(): Double = Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.takeWhile(_!=' ').toDouble)
    def waitForLoad(): Unit = while(load()>90) Thread.sleep(15000L)
    def setup(f: PiecesPreparationContract.Fixture,c: Claim,supplied: ProblemRows): Key = {
      var ready=Option.empty[Key]
      val stop=new RuntimeException("stop at measured seal")
      try f.afterCommit(() => {
        val key=Key(c.sessionId,f.staged(c))
        if(f.joined((j,_) => j.history(key)).lastOption.exists(_.state==State.Sealed)) { ready=Some(key); throw stop }
      })(f.archive.publishProblems(c,supplied)) catch { case same: RuntimeException if same eq stop => () }
      ready.get
    }
    waitForLoad()
    PostgresPiecesPreparationFixture.sweep(settings,budget) { (ports,store,probe) =>
      val f=ports.preparation
      val workMem=store.db.transaction(c => Sql.one(c,"SHOW work_mem")(_.getString(1)).get)
      def timed[A](shape: String)(run: => A): A = {
        waitForLoad()
        val before=probe.statements
        val started=System.nanoTime()
        val answer=run
        println(s"PIECES SWEEP: $shape statements=${probe.statements-before} wallMs=${(System.nanoTime()-started)/1000000.0} work_mem=$workMem")
        answer
      }
      val live=Vector.fill(budget) {
        f.archive.ingest(Owner,request(2,None,0))
        val c=claim(f,settings)
        setup(f,c,rows(c,1,vector))
      }
      timed("32-live-pass")(ports.maintenance.collectIndex.unsafeRunSync())
      require(live.forall(key => f.joined((j,_) => j.latest(key)).exists(_.state==State.Sealed)))
      val lane=new PostgresPiecesSweep(f.archive.asInstanceOf[PostgresArchive].db,f.archive.asInstanceOf[PostgresArchive].db.searchUnits)
      def seek(label: String): Unit = {
        var query=Option.empty[String]
        probe.observing(sql => if(sql.startsWith("SELECT session_id,candidate,attempt,binding_kind")) query=Some(sql)) {
          require(timed(label)(lane.seek(None,None,budget)).exists(_.size==budget))
        }
        val plan=store.db.transaction(c => Sql.rows(c,"EXPLAIN (ANALYZE, BUFFERS) "+query.get,budget)(_.getString(1)))
        println(s"PIECES SWEEP PLAN $label:\n${plan.mkString("\n")}")
      }
      seek("seek-no-settled")
      val id=f.archive.ingest(Owner,request(2,None,0)).sessionId
      val c=claim(f,settings)
      require(f.limitCount(0)(f.archive.publishProblems(c,rows(c,1,vector))))
      val sample=Key(id,f.archive.session(Owner,id).view.generationId.get)
      PostgresAdapter.seedSweepReceipts(store.db,sample,settled-1)
      seek("seek-20000-settled")
    }
    waitForLoad()
    PostgresPiecesPreparationFixture.sweep(settings,budget) { (ports,store,probe) =>
      val f=ports.preparation
      val line=new Line(f,settings,vector,Vector(1),false)
      val c=line.next(1)
      val key=setup(f,c,line.root(c,count,Vector.empty))
      val seal=f.joined((j,_) => j.latest(key)).get
      require(seal.checked==count)
      f.archive.fail(c,"model-timeout",IndexingStage.Publication)
      val workMem=store.db.transaction(c => Sql.one(c,"SHOW work_mem")(_.getString(1)).get)
      waitForLoad()
      val before=probe.statements
      val started=System.nanoTime()
      ports.maintenance.collectIndex.unsafeRunSync()
      println(s"PIECES SWEEP: sealed-2643-pass statements=${probe.statements-before} wallMs=${(System.nanoTime()-started)/1000000.0} work_mem=$workMem")
      require(f.joined((j,_) => j.latest(key)).exists(_.state==State.Abandoned))
      require(ports.storedRows.exists(_._1==0))
    }
  }
}

/** Owned-cluster measurements of the production prune seeks and sweep, without collection time. */
object PostgresPiecesPruneMeasurement {
  import PiecesPreparationContract.{Owner,claim,request,rows}
  import PiecesPreparationJournal.{Key,State}
  import PiecesSweep.PruneKey

  def main(args: Array[String]): Unit = {
    val budget=32
    val retained=20000
    val settings=Fixtures.config()
    val vector=List(1.0,0.0,0.0)
    val anchors=args.contains("anchors")
    for(copies <- if(anchors) List(0,retained) else List(0)) PostgresPiecesPreparationFixture.sweep(settings,budget) { (store,db,probe) =>
      val f=store.preparation
      val instrumented=f.archive.asInstanceOf[PostgresArchive].db
      val lane=new PostgresPiecesSweep(instrumented,instrumented.searchUnits)
      val workMem=db.db.transaction(c => Sql.one(c,"SHOW work_mem")(_.getString(1)).get)
      def timed[A](label: String)(run: => A): A = {
        val statements=probe.statements
        val start=System.nanoTime()
        val result=run
        println(s"PIECES PRUNE: $label statements=${probe.statements-statements} wallMs=${(System.nanoTime()-start)/1000000.0} work_mem=$workMem")
        result
      }
      def obsolete(): (Key,Key) = {
        val original=request(2,None,0)
        val id=f.archive.ingest(Owner,original).sessionId
        def omit(): Key = {
          val c=claim(f,settings)
          require(f.limitCount(0)(f.archive.publishProblems(c,rows(c,1,vector))))
          Key(id,f.archive.session(Owner,id).view.generationId.get)
        }
        val first=omit()
        f.archive.ingest(Owner,request(2,Some(original.source),1))
        (first,omit())
      }
      val (dead,current)=obsolete()
      val tail=PruneKey(dead.session,Some(dead.candidate))
      def plan(label: String,stmt: String,params: Seq[Sql.Param]): Unit = {
        val actual=instrumented.transaction(c => Sql.rows(c,"EXPLAIN (ANALYZE, BUFFERS) "+stmt,params*)(_.getString(1)))
        println(s"PIECES PRUNE PLAN $label:\n${actual.mkString("\n")}")
      }
      def seeks(label: String): Unit = {
        for(late <- List(false,true)) {
          val shape=s"$label notice late=$late"
          var query=Option.empty[String]
          probe.observing(sql => if(sql.startsWith("SELECT session_id,specific,candidate FROM ch_pieces_prune")) query=Some(sql)) {
            require(timed(shape)(lane.seekPrunes(Option.when(late)(tail),None,budget)).contains(if(late) Vector.empty else Vector(tail)))
          }
          plan(shape,query.get,if(late) List(dead.session,true,dead.candidate,budget) else List(budget))
        }
        var rowSeek=Option.empty[String]
        probe.observing(sql => if(sql.startsWith("SELECT candidate,attempt FROM ch_pieces_preparation")) rowSeek=Some(sql)) {
          require(instrumented.transaction(c => new PostgresPiecesPreparation(c).nextPrunable(tail,None)).nonEmpty)
        }
        for(empty <- List(false,true)) {
          val shape=s"$label row empty=$empty"
          val params=List(dead.session,if(empty) new java.util.UUID(0,0) else dead.candidate)
          require(timed(shape)(instrumented.transaction(c => Sql.rows(c,rowSeek.get,params*)(_.getInt(2)))).size==(if(empty) 0 else 1))
          plan(shape,rowSeek.get,params)
        }
      }
      def mixedSweep(label: String,pending: Vector[Key]): Unit = {
        val mixed=8
        val obsoleteKeys=pending++Vector.fill(mixed-pending.size)(obsolete()._1)
        val open=Vector.fill(mixed) {
          f.archive.ingest(Owner,request(2,None,0))
          val c=claim(f,settings)
          val stopped=new RuntimeException("stop at measured seal")
          var key=Option.empty[Key]
          try f.afterCommit(() => {
            val selected=Key(c.sessionId,f.staged(c))
            if(f.joined((j,_) => j.latest(selected)).exists(_.state==State.Sealed)) { key=Some(selected); throw stopped }
          })(f.archive.publishProblems(c,rows(c,1,vector))) catch { case same: RuntimeException if same eq stopped => () }
          (c,key.get)
        }
        open.foreach((c,_) => f.archive.fail(c,"model-timeout",IndexingStage.Publication))
        timed(s"$label mixed sweep (8 open seals, 8 obsolete receipts and any anchor work), excluding collector")(store.sweepOnly)
        require(obsoleteKeys.forall(key => f.joined((j,_) => j.latest(key)).isEmpty))
        require(open.forall((_,key) => f.joined((j,_) => j.latest(key)).exists(_.state==State.Abandoned)))
      }
      if(anchors) {
        val original=request(2,None,0)
        f.archive.ingest(Owner,original)
        val claimAnchor=claim(f,settings)
        val stop=new RuntimeException("stop at measured anchor")
        var held=Option.empty[PiecesPreparationJournal.Attempt]
        try f.afterCommit(() => {
          val key=Key(claimAnchor.sessionId,f.staged(claimAnchor))
          f.joined((j,_) => j.latest(key)).filter(_.state==State.Sealed).foreach { a => held=Some(a); throw stop }
        })(f.archive.publishProblems(claimAnchor,rows(claimAnchor,1,vector))) catch { case same: RuntimeException if same eq stop => () }
        f.archive.discardCheckpoints(claimAnchor,IndexingStage.Embedding,0)
        store.sweepOnly
        val anchor=held.get
        val token=anchor.stage.get
        val live=f.readIndex((i,_) => i.incarnation(anchor.key.session.toString))
        require(live==token.incarnation)
        require(f.archive.publishProblems(claimAnchor,rows(claimAnchor,1,List(0.0,1.0,0.0))))
        f.archive.ingest(Owner,request(2,Some(original.source),1))
        val replacement=claim(f,settings)
        require(f.archive.publishProblems(replacement,rows(replacement,1,vector)))
        require(PostgresAdapter.hasPiecesPrune(db.db,anchor.key.session))
        val prefix=List[Sql.Param](anchor.key.session,anchor.key.candidate,"claimed")
        val select="""SELECT candidate,binding_kind,version,incarnation,attempt FROM ch_pieces_preparation
          WHERE session_id=? AND stage_token IS NOT NULL"""
        val order="ORDER BY candidate,binding_kind,version,incarnation,attempt DESC LIMIT ?"
        val within=s"""$select AND candidate=? AND binding_kind=? AND version=? AND incarnation=? AND attempt<? $order"""
        val after="AND (candidate,binding_kind,version,incarnation)>(?,?,?,?)"
        def measure(label: String,copies: Int): Unit = {
          val late=if(copies==0) "" else anchor.key.candidate.toString+"."+f"${copies-1}%064x"
          val start=s"$select $order"
          val tail=s"$select $after $order"
          def anchorSeek(name: String,stmt: String,params: List[Sql.Param]): Unit = {
            timed(s"$label anchor $name")(instrumented.transaction(c => Sql.rows(c,stmt,params*)(_.getInt(5))))
            plan(s"$label anchor $name",stmt,params)
          }
          anchorSeek("first",start,List(anchor.key.session,1))
          anchorSeek("same-prefix empty",within,prefix++List(token.version,live.epoch,anchor.number,1))
          anchorSeek("late",tail,prefix++List(late,live.epoch,1))
          anchorSeek("tail empty",tail,List(anchor.key.session,new java.util.UUID(-1L,-1L),"published-fill",token.version,live.epoch,1))
          anchorSeek("detached filter empty",s"$select AND incarnation<? $order",List(anchor.key.session,live.epoch,1))
          anchorSeek("mixed page",start,List(anchor.key.session,budget))
          mixedSweep(label,Vector.empty)
        }
        if(copies>0) PostgresAdapter.seedRetainedPruneAnchors(db.db,anchor,copies)
        measure(s"$copies retained copies",copies)
      } else {
        seeks("0 retained copies")
        PostgresAdapter.seedRetainedPruneReceipts(db.db,current,retained)
        seeks(s"$retained retained copies")
        mixedSweep(s"$retained retained copies",Vector(dead))
      }
    }
  }
}
