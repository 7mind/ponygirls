package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.lang.reflect.{InvocationTargetException,Proxy}
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection,DriverManager}
import java.util.{Base64,Properties,UUID}
import java.time.Clock
import java.util.concurrent.{CountDownLatch,TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import scala.util.Using
import ponygirls.retrieval.{CollectionBacklog,RetrievalReads}
import ponygirls.runtime.JdbcConnectionFactory

final class PostgresPiecesCollectionTest extends PiecesCollectionContract(PostgresPiecesCollectionTest.Backend) {
  test("a backlog read failure is reported as unknown and does not replace an earlier failure") {
    import PiecesCollection.Namespace
    import PiecesPreparationContract.{Owner,request}
    for(earlier <- List(false,true)) PostgresPiecesPreparationFixture.collection(PiecesCarryFixture.config) { (f,store) =>
      val r=request(1,None,0)
      val stepFailure=new RuntimeException("collector step failed")
      val readFailure=new RuntimeException("backlog read failed")
      val seam=store.db.maintenance.searchUnits
      val collector=new PiecesCollection(1,Clock.systemUTC(),ns => IO.blocking {
        if(earlier && ns==Namespace.Pieces) throw stepFailure
        val result=seam.collectIndexStep(ns)
        // A writer queues work after the idle heads step commits and before backlog is read.
        if(ns==Namespace.Heads) {
          f.archive.ingest(Owner,r)
          f.archive.ingest(Owner,request(2,Some(r.source),1))
        }
        result
      },ns => IO.blocking {
        if(ns==Namespace.Pieces) throw readFailure
        seam.collectionBacklog(ns)
      })
      val log=new WorkerLog
      val failure=intercept[RuntimeException](collector.run(log.logger).unsafeRunSync())
      assert(failure eq (if(earlier) stepFailure else readFailure))
      if(earlier) assert(failure.getSuppressed.contains(readFailure))
      val lines=log.lines.filter(_.startsWith("index collection:"))
      assertEquals(lines.size,1)
      val line=lines.head
      assert(line.contains(s"end=${if(earlier) "failed" else "idle"} behind=false backlogItems=unknown;"))
      val remaining=seam.collectionBacklog(Namespace.Heads)
      assert(remaining.items>0)
      assert(line.contains(s"chronicle-heads steps=1 reclaimedParts=0 end=idle behind=false backlogItems=${remaining.items} oldestSeconds="))
    }
  }
}

private object PostgresPiecesCollectionTest {
  import PiecesCollection.Namespace

  private def count(c: Connection,namespace: Namespace): Int = {
    val key=Base64.getUrlEncoder.withoutPadding.encodeToString(namespace.label.getBytes(UTF_8))
    Sql.one(c,"SELECT count(*) FROM pony_retrieval_mf_pieces WHERE namespace=?",key)(_.getInt(1)).get
  }
  def storedRows(c: Connection): (Int,Int) = (count(c,Namespace.Pieces),count(c,Namespace.Heads))

  private def collectorFirst[A](store: PostgresStore,namespace: Namespace)(write: SessionArchive => A): A = {
    import munit.Assertions.assert
    val before=store.db.transaction(count(_,namespace))
    val collectorPid=new AtomicInteger
    val writerPid=new AtomicInteger
    val reached=new CountDownLatch(1)
    val release=new CountDownLatch(1)
    def observing(visit: (Connection,String) => Unit): JdbcConnectionFactory = new JdbcConnectionFactory {
      def open(url: String,properties: Properties): Connection = {
        val physical=DriverManager.getConnection(url,properties)
        Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[Connection]),(_,method,raw) => {
          visit(physical,method.getName)
          try method.invoke(physical,Option(raw).getOrElse(Array.empty[AnyRef])*)
          catch { case error: InvocationTargetException => throw error.getCause }
        }).asInstanceOf[Connection]
      }
    }
    def pid(c: Connection): Int = c.unwrap(classOf[org.postgresql.PGConnection]).getBackendPID
    val collectorFactory=observing { (c,call) =>
      // Gate the COMMIT of the call that actually removed a part, not an earlier discovery step.
      if(call=="commit" && collectorPid.get()==0 && count(c,namespace)<before) {
        collectorPid.set(pid(c))
        reached.countDown()
        if(!release.await(UploadHooks.patience.toSeconds,TimeUnit.SECONDS)) throw new IllegalStateException("collector was not released")
      }
    }
    val writerFactory=observing { (c,call) => if(call=="prepareStatement") writerPid.set(pid(c)) }
    Using.resources(Database.withFactory(store.config,store.catalog,collectorFactory),Database.withFactory(store.config,store.catalog,writerFactory)) { (collector,writer) =>
      val archive=new PostgresArchive(writer,store.config)
      val (_,collecting)=UploadHooks.started("PostgreSQL collector before writer") {
        val seam=collector.maintenance.searchUnits
        while(collectorPid.get()==0 && seam.collectIndexStep(namespace).progressed) ()
      }
      val writing=try {
        val paused=reached.await(UploadHooks.patience.toSeconds,TimeUnit.SECONDS)
        assert(paused,"collector did not reach reclamation")
        val (_,task)=UploadHooks.started("PostgreSQL writer beside collector")(write(archive))
        def blocked: Boolean = {
          val waiter=writerPid.get()
          waiter!=0 && store.db.transaction(c => Sql.one(c,"SELECT ?=ANY(pg_blocking_pids(?))",collectorPid.get(),waiter)(_.getBoolean(1)).get)
        }
        var waiting=false
        PiecesCollectionContract.observed { waiting=blocked; waiting || task.isDone }
        if(!waiting && task.isDone) UploadHooks.outcome(task) // Surface a refusal rather than a missing wait.
        assert(waiting,"writer did not wait for the collector on PostgreSQL")
        task
      } finally release.countDown()
      UploadHooks.outcome(collecting)
      UploadHooks.outcome(writing)
    }
  }

  object Backend extends PiecesCollectionContract.Backend {
    def use(config: Config,budget: Int)(work: PiecesCollectionContract.Store => Unit): Unit =
      PostgresPiecesPreparationFixture.collection(config) { (fixture,store) =>
        Using.Manager { use =>
          work(new PiecesCollectionContract.Store {
            private val log=new WorkerLog
            val preparation=fixture
            val logger=log.logger
            val collectionClock=new StoreClock(MemoryStore.start)
            private var active=new PostgresMaintenance(store.db.maintenance,logger,budget,collectionClock)
            def maintenance: StorageMaintenance = active
            def lines: List[String] = log.lines.filter(_.startsWith("index collection:"))
            def purge(id: UUID): Unit = store.purge(id)
            def storedRows: Option[(Int,Int)] = Some(store.db.transaction(PostgresPiecesCollectionTest.storedRows))
            def backlog(namespace: Namespace): CollectionBacklog = store.db.maintenance.searchUnits.collectionBacklog(namespace)
            def collectorFirst[A](namespace: Namespace)(write: SessionArchive => A): A = PostgresPiecesCollectionTest.collectorFirst(store,namespace)(write)
            def refuseCollection[A](error: RuntimeException)(work: => A): A = {
              val db=store.db.maintenance
              val seam=new PostgresSearchUnits(db,config.indexingPolicy,(namespace,operation) =>
                if(namespace==SessionProjection.piecesNamespace && operation=="collectManifest") throw error)
              val runner=PostgresMaintenance.collection(seam,budget,collectionClock)
              val before=active
              active=new PostgresMaintenance(db,logger,PostgresMaintenance.partsPerStatement,PostgresMaintenance.statementsPerPass,
                TextVectorErasure.vectorsPerStatement,TextVectorErasure.vectorLockWait,runner)
              try work finally active=before
            }
            def restart(): Unit = {
              val reopened=use(new Database(config,store.catalog))
              reopened.initialize()
              active=new PostgresMaintenance(reopened.maintenance,logger,budget,collectionClock)
            }
            def overlapRead(reader: RetrievalReads => Unit)(collect: => Unit): Unit = store.db.searchUnits.readJoined { (c,_,pieces,_) =>
              val before=PostgresPiecesCollectionTest.storedRows(c)
              reader(pieces)
              collect
              munit.Assertions.assertEquals(PostgresPiecesCollectionTest.storedRows(c),before)
              reader(pieces)
            }
          })
        }.get
      }
  }
}

/** On demand, against one owned PostgreSQL runner database. Measures only paced reclamation, not setup or publication. */
object PostgresPiecesCollectionMeasurement {
  import PiecesPreparationContract.{Owner,request}
  import PiecesCarryFixture.Line

  def main(args: Array[String]): Unit = {
    val base=PiecesCarryFixture.config
    val dimensions=768
    val config=base.copy(embedding=base.embedding.copy(dimensions=dimensions))
    val vector=List.tabulate(dimensions)(i => ((i*13)%127-64)/64.0)
    def load(): Double = Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.takeWhile(_!=' ').toDouble)
    def waitForLoad(): Unit = while(load()>90) Thread.sleep(15000L)
    for((shape,count) <- List(("superseded-head",0),("superseded-104",104),("superseded-2643",2643),("purged-2643",2643))) {
      waitForLoad()
      PostgresPiecesPreparationFixture.collection(config) { (f,store) =>
        val db=store.db
        val log=new WorkerLog
        val pass=new PostgresMaintenance(db.maintenance,log.logger).collectIndex
        if(count==0) {
          val r=request(1,None,0)
          f.archive.ingest(Owner,r)
          f.archive.ingest(Owner,request(2,Some(r.source),1))
        } else {
          val line=new Line(f,config,vector,Vector(1,2),false)
          val claim=line.next(1)
          require(f.archive.publishProblems(claim,line.root(claim,count,Vector.empty)))
          if(shape.startsWith("purged")) store.purge(line.session)
          else {
            val next=line.next(2)
            pass.unsafeRunSync() // Remove the superseded head before measuring only the publication.
            require(f.archive.publishProblems(next,line.root(next,1,Vector.empty)))
          }
        }
        val beforeRows=db.transaction(PostgresPiecesCollectionTest.storedRows)
        val workMem=db.transaction(c => Sql.one(c,"SHOW work_mem")(_.getString(1)).get)
        def lsn(): String = db.transaction(c => Sql.one(c,"SELECT pg_current_wal_insert_lsn()::text")(_.getString(1)).get)
        def checkpoints: (Long,Long) = f.readIndex((p,h) => (p.collectionCheckpoint,h.collectionCheckpoint))
        val before=checkpoints
        waitForLoad()
        val loadBefore=load()
        val wal=lsn()
        val start=System.nanoTime()
        var more=true
        while(more) {
          val previous=log.lines.size
          pass.unsafeRunSync()
          more=log.lines.drop(previous).exists(_.contains("behind=true"))
        }
        val wallMs=(System.nanoTime()-start)/1000000.0
        val loadAfter=load()
        val bytes=db.transaction(c => Sql.one(c,"SELECT pg_wal_lsn_diff(pg_current_wal_insert_lsn(),?::pg_lsn)",wal)(_.getLong(1)).get)
        val after=checkpoints
        val afterRows=db.transaction(PostgresPiecesCollectionTest.storedRows)
        val gone=if(count==0) beforeRows._2-afterRows._2 else beforeRows._1-afterRows._1
        require(if(count==0) gone>0 else gone==count,s"unexpected number of reclaimed rows for $shape: $gone")
        println(f"INDEX COLLECTION: $shape piecesSteps=${after._1-before._1} headsSteps=${after._2-before._2} wallMs=$wallMs%.1f walBytes=$bytes work_mem=$workMem load=$loadBefore%.2f/$loadAfter%.2f")
      }
    }
  }
}
