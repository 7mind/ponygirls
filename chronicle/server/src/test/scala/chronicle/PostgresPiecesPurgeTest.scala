package chronicle

import cats.effect.unsafe.implicits.global
import java.lang.reflect.{InvocationTargetException,Proxy}
import java.sql.{Connection,DriverManager}
import java.time.Clock
import java.util.{Properties,UUID}
import java.util.concurrent.ConcurrentHashMap
import ponygirls.retrieval.*
import ponygirls.runtime.JdbcConnectionFactory
import scala.util.Using

final class PostgresPiecesPurgeTest extends PiecesPurgeContract {
  protected def fixture(run: Store => Unit): Unit = {
    PostgresAdapter.required()
    val settings=config
    val catalog=IndexProfileCatalog.current(settings)
    Fixtures.ownSchema(settings,catalog) { (schema,inspection) =>
      inspection.initialize()
      val barriers=new Hooks
      val backends=new ConcurrentHashMap[Thread,Int]
      val factory=new JdbcConnectionFactory {
        def open(url: String,properties: Properties): Connection = {
          val options=new Properties(); options.putAll(properties); options.setProperty("currentSchema",s"$schema,pg_catalog,public")
          val c=DriverManager.getConnection(url,options)
          val pid=c.unwrap(classOf[org.postgresql.PGConnection]).getBackendPID
          Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[Connection]),(_,method,raw) => {
            val args=Option(raw).getOrElse(Array.empty[AnyRef])
            // Ingest/part each owns one transaction. At commit its legacy locks are still held. For a publication
            // use a committed journal observation to recognize the seal or switch among its many transactions.
            if(method.getName=="prepareStatement") backends.put(Thread.currentThread(),pid)
            if(method.getName=="commit") barriers.reached(Stop.HeadWrite,Stop.PartWrite)
            val answer=try method.invoke(c,args*) catch { case error: InvocationTargetException => throw error.getCause }
            if(method.getName=="commit") barriers.reached(Stop.Sealed,Stop.Switched)
            answer
          }).asInstanceOf[Connection]
        }
      }
      Using.resource(Database.withFactory(settings,catalog,factory)) { db =>
        val clock=Clock.systemUTC()
        var purgeRefusal=Option.empty[String]
        var countLimit=RetrievalUnit.MaxManifestPieces
        val ownerSeam=new PostgresSearchUnits(db,settings.indexingPolicy,(namespace,operation) =>
          if(operation=="purgeManifest" && purgeRefusal.contains(namespace)) throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded))
        val postgres=new PostgresArchive(db,settings) {
          override protected def piecesCountLimit: Int = countLimit
        }
        val maintenance=new PostgresMaintenance(inspection.maintenance,logstage.IzLogger())
        run(new Store {
          val setup=settings
          val archive=postgres
          val index=ownerSeam
          val accounts: PostgresAccountUnits = new PostgresAccountUnits(db,() => ownerSeam)
          val mutations=new PostgresOwnerMutations(accounts)
          val auth=Auth.over(accounts,mutations,setup,new JobBudget(JobLimits.production,clock),clock)
          val uploads=new PostgresUploads(db,setup,UploadPolicy.production)
          val hooks=barriers
          def epochs: (Long,Long) = inspection.transaction(c => (SecurityEpoch.current(c),IndexedRead.epoch(c)))
          def history(key: PiecesPreparationJournal.Key): Vector[PiecesPreparationJournal.Attempt] =
            inspection.transaction(c => new PostgresPiecesPreparation(c).history(key))
          def candidate(claim: Claim): Option[UUID] = inspection.transaction { c =>
            Sql.one(c,"SELECT generation FROM ch_staged_generations WHERE job_id=? AND run_id=?",claim.jobId,claim.runId)(_.getObject(1,classOf[UUID]))
          }
          def waiting(contender: Thread,holder: Thread): Boolean = {
            val waiting=backends.getOrDefault(contender,0)
            val holding=backends.getOrDefault(holder,0)
            waiting!=0 && holding!=0 && inspection.transaction(c => Sql.one(c,"SELECT ? = ANY(pg_blocking_pids(?))",holding,waiting)(_.getBoolean(1)).get)
          }
          def refusePurge[A](namespace: String)(run: => A): A = {
            purgeRefusal=Some(namespace)
            try run finally purgeRefusal=None
          }
          def withSmallLimit[A](run: => A): A = {
            countLimit=1
            try run finally countLimit=RetrievalUnit.MaxManifestPieces
          }
          def deletePurged(): Unit = maintenance.deletePurged.unsafeRunSync()
          def retained(id: UUID): Int = inspection.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_epochs WHERE session_id=?",id)(_.getInt(1)).get)
          def restart(): Unit = inspection.initialize()
          def retire(): Unit = maintenance.retire.unsafeRunSync()
          def retirements: Int = inspection.transaction { c =>
            Sql.one(c,"SELECT (SELECT count(*) FROM ch_generation_retirements)+(SELECT count(*) FROM ch_lineage_retirements)+(SELECT count(*) FROM ch_search_retirements)")(_.getInt(1)).get
          }
        })
      }
    }
  }
}
