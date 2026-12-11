package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.lang.reflect.{InvocationTargetException,Proxy}
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection,DriverManager}
import java.util.{Base64,Properties,UUID}
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import scala.util.Using
import ponygirls.retrieval.RetrievalReads
import ponygirls.runtime.JdbcConnectionFactory

final class PostgresPiecesCollectionTest extends PiecesCollectionContract(PostgresPiecesCollectionTest.Backend) {
  test("a heads collector already reclaiming a part does not refuse the next ingest") {
    import PiecesPreparationContract.{Owner,request}
    import PostgresPiecesCollectionTest.storedRows
    val config=PiecesCarryFixture.config
    PostgresAdapter.database(config,SpaceForm.Piece) { store =>
      val archive=store.postgres
      val first=request(1,None,0)
      val id=archive.ingest(Owner,first).sessionId
      archive.ingest(Owner,request(2,Some(first.source),1))
      val before=store.db.transaction(storedRows)._2
      val collectorPid=new AtomicInteger
      val release=new CountDownLatch(1)
      val factory=new JdbcConnectionFactory {
        def open(url: String,properties: Properties): Connection = {
          val physical=DriverManager.getConnection(url,properties)
          Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[Connection]),(_,method,raw) => {
            // Pause only the transaction actually reclaiming the retired head's part, before the lock can be released.
            if(method.getName=="commit" && collectorPid.get()==0 && storedRows(physical)._2<before) {
              collectorPid.set(physical.unwrap(classOf[org.postgresql.PGConnection]).getBackendPID)
              assert(release.await(UploadHooks.patience.toSeconds,java.util.concurrent.TimeUnit.SECONDS),"collector was not released")
            }
            try method.invoke(physical,Option(raw).getOrElse(Array.empty[AnyRef])*)
            catch { case error: InvocationTargetException => throw error.getCause }
          }).asInstanceOf[Connection]
        }
      }
      Using.resource(Database.withFactory(config,store.catalog,factory)) { collectorDb =>
        val (_,collecting)=UploadHooks.started("heads collector before ingest") {
          val units=collectorDb.maintenance.searchUnits
          while(collectorPid.get()==0 && units.collectIndexStep(PiecesCollection.Namespace.Heads).progressed) ()
        }
        val third=request(3,Some(first.source),2)
        val receipt=try {
          assert(UploadHooks.await(collectorPid.get()!=0 || collecting.isDone) && collectorPid.get()!=0,"collector did not reach reclamation")
          val (_,ingesting)=UploadHooks.started("ingest beside a heads collector")(archive.ingest(Owner,third))
          def waiting: Boolean = store.db.transaction(c => Sql.one(c,
            "SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid)))",collectorPid.get())(_.getBoolean(1)).get)
          assert(UploadHooks.await(ingesting.isDone || waiting),"ingest did not reach the collector's lock")
          // Surface a collector-first refusal while the test still holds the collector's transaction open.
          if(ingesting.isDone) UploadHooks.outcome(ingesting)
          release.countDown()
          UploadHooks.outcome(ingesting)
        } finally {
          release.countDown()
          UploadHooks.outcome(collecting)
        }
        assertEquals((receipt.sessionId,receipt.revision),(id,3))
        assertEquals(archive.ingest(Owner,third),receipt)
        assertEquals(archive.session(Owner,id).revision,3)
      }
    }
  }
}

private object PostgresPiecesCollectionTest {
  def storedRows(c: Connection): (Int,Int) = {
    def count(namespace: String): Int = {
      val key=Base64.getUrlEncoder.withoutPadding.encodeToString(namespace.getBytes(UTF_8))
      Sql.one(c,"SELECT count(*) FROM pony_retrieval_mf_pieces WHERE namespace=?",key)(_.getInt(1)).get
    }
    (count(SessionProjection.piecesNamespace),count(SessionProjection.headsNamespace))
  }

  object Backend extends PiecesCollectionContract.Backend {
    def use(config: Config,budget: Int)(work: PiecesCollectionContract.Store => Unit): Unit =
      PostgresPiecesPreparationFixture.collection(config) { (fixture,store) =>
        Using.Manager { use =>
          work(new PiecesCollectionContract.Store {
            private val log=new WorkerLog
            val preparation=fixture
            val logger=log.logger
            private var active=new PostgresMaintenance(store.db.maintenance,logger,budget)
            def maintenance: StorageMaintenance = active
            def lines: List[String] = log.lines.filter(_.startsWith("index collection:"))
            def purge(id: UUID): Unit = store.purge(id)
            def storedRows: Option[(Int,Int)] = Some(store.db.transaction(PostgresPiecesCollectionTest.storedRows))
            def refuseCollection[A](error: RuntimeException)(work: => A): A = {
              val db=store.db.maintenance
              val seam=new PostgresSearchUnits(db,config.indexingPolicy,(namespace,operation) =>
                if(namespace==SessionProjection.piecesNamespace && operation=="collectManifest") throw error)
              val runner=new PiecesCollection(budget,ns => IO.blocking(seam.collectIndexStep(ns)))
              val before=active
              active=new PostgresMaintenance(db,logger,PostgresMaintenance.partsPerStatement,PostgresMaintenance.statementsPerPass,
                TextVectorErasure.vectorsPerStatement,TextVectorErasure.vectorLockWait,runner)
              try work finally active=before
            }
            def restart(): Unit = {
              val reopened=use(new Database(config,store.catalog))
              reopened.initialize()
              active=new PostgresMaintenance(reopened.maintenance,logger,budget)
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
