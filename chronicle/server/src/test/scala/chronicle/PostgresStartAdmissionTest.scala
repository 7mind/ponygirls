package chronicle

import java.lang.management.ManagementFactory
import java.lang.reflect.{InvocationTargetException,Method,Proxy}
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection,DriverManager,PreparedStatement}
import java.time.Clock
import java.util.{Base64,Properties}
import ponygirls.retrieval.AdmissionEdge
import ponygirls.runtime.JdbcConnectionFactory
import scala.util.Using

final class PostgresStartAdmissionTest extends StartAdmissionContract {
  protected def fixture(initial: Config)(run: Store => Unit): Unit = {
    PostgresAdapter.required()
    val catalog=IndexProfileCatalog.current(initial)
    Fixtures.ownSchema(initial,catalog) { (schema,_) =>
      val observer=new Probe(schema)
      Using.resource(Database.withFactory(initial,catalog,observer)) { db =>
        val clock=Clock.systemUTC()
        val budget=new JobBudget(JobLimits.production,clock)
        val units=new PostgresAccountUnits(db)
        run(new Store {
          def start(config: Config,report: String => Unit): Unit = {
            val identity=EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved))
            new PostgresLifecycle(db,config,identity,_ => ()).start(ArchiveDeclaration.of(config,catalog),report)
          }
          lazy val auth: Auth = Auth.over(units,new PostgresOwnerMutations(units),initial,budget,clock)
          def accounts: AccountUnits = units
          def port: SearchUnits = db.searchUnits
          def epoch: Long = db.transaction(SecurityEpoch.current)
          val writes=observer.writes
          // In the owned schema, seed only legacy groups/members, never their admission facts.
          def legacyGroups(owners: Set[String]): Set[AdmissionEdge] = db.transaction { c =>
            val keys=Vector.fill(owners.size)("?").mkString(",")
            Sql.rows(c,s"""WITH made AS (
              INSERT INTO ch_groups(id,owner,name) SELECT gen_random_uuid(),id,'legacy' FROM ch_users WHERE id IN ($keys) RETURNING id,owner
            ) INSERT INTO ch_members(group_id,user_id) SELECT id,owner FROM made RETURNING user_id,group_id::text""",owners.toVector*)(r =>
              AdmissionEdge(r.getString(1),r.getString(2))).toSet
          }
          override def countedStart(config: Config,condition: String): Unit = {
            observer.authorityReads=0
            observer.pageReads=0
            val os=ManagementFactory.getOperatingSystemMXBean
            val loadBefore=os.getSystemLoadAverage
            val began=System.nanoTime()
            start(config,_ => ())
            val seconds=(System.nanoTime()-began)/1e9
            val loadAfter=os.getSystemLoadAverage
            println(f"start admission $condition: ${observer.authorityReads}%d authority reads, ${observer.pageReads}%d page reads, ${writes.recorded.size}%d writes, $seconds%.3f s whole start, load $loadBefore%.2f -> $loadAfter%.2f (1 min)")
            assertEquals(observer.authorityReads,2)
            assertEquals(observer.pageReads,if(condition=="cold") 4 else 12)
          }
        })
      }
    }
  }

  /** Count executed reconciliation statements on real connections and allow a fault after the SQL succeeds.
    * The probe is fixture-local, before commit, and does not intercept the result of a statement. */
  private final class Probe(schema: String) extends JdbcConnectionFactory {
    val writes=new Writes
    var authorityReads=0
    var pageReads=0
    private def called(target: AnyRef,method: Method,args: Array[AnyRef]): AnyRef =
      try method.invoke(target,args*) catch { case error: InvocationTargetException => throw error.getCause }
    def open(url: String,properties: Properties): Connection = {
      val options=new Properties(); options.putAll(properties); options.setProperty("currentSchema",s"$schema,pg_catalog,public")
      val c=DriverManager.getConnection(url,options)
      Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[Connection]),(_,method,raw) => {
        val args=Option(raw).getOrElse(Array.empty[AnyRef])
        val result=called(c,method,args)
        if(method.getName=="prepareStatement") observe(result.asInstanceOf[PreparedStatement],args(0).toString)
        else result
      }).asInstanceOf[Connection]
    }
    private def observe(p: PreparedStatement,sql: String): PreparedStatement = {
      val operation=if(sql.contains("pony_retrieval_enabled_accounts")) Some(enabledWrite)
        else if(sql.contains("pony_retrieval_memberships")) Some(membershipWrite) else None
      val authority=sql=="SELECT id FROM ch_users WHERE enabled" || sql=="SELECT user_id,group_id::text FROM ch_members"
      if(operation.isEmpty && !authority) p
      else {
        var namespace=Option.empty[String]
        Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[PreparedStatement]),(_,method,raw) => {
          val args=Option(raw).getOrElse(Array.empty[AnyRef])
          val result=called(p,method,args)
          if(operation.nonEmpty && method.getName=="setString" && args(0)==Int.box(1))
            namespace=Some(new String(Base64.getUrlDecoder.decode(args(1).toString),UTF_8))
          if(method.getName=="executeQuery") {
            if(authority) authorityReads+=1
            else pageReads+=1
          }
          if(method.getName=="executeUpdate") operation.foreach(op => writes.seen(namespace.get,op))
          result
        }).asInstanceOf[PreparedStatement]
      }
    }
  }
}
