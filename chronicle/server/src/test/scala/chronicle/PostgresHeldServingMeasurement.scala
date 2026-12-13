package chronicle

import java.lang.reflect.{InvocationTargetException,Method,Proxy}
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection,PreparedStatement,ResultSet,Statement}
import java.util.Properties
import ponygirls.runtime.JdbcConnectionFactory
import scala.util.Using

object PostgresHeldServingMeasurement {
  private def proxy[A](t: Class[A])(run: (Method,Array[AnyRef])=>AnyRef): A =
    t.cast(Proxy.newProxyInstance(t.getClassLoader,Array(t),(_,m,a)=>run(m,Option(a).getOrElse(Array.empty[AnyRef]))))
  private def invoke(obj: AnyRef,m: Method,args: Array[AnyRef]): AnyRef = try m.invoke(obj,args*) catch { case e: InvocationTargetException => throw e.getCause }
  private class Trace(url: String) extends JdbcConnectionFactory {
    var active=false
    var bodyBytes=0L
    val calls=scala.collection.mutable.Map.empty[String,Int]
    val transactions=scala.collection.mutable.ArrayBuffer.empty[String]
    def clear(): Unit={ bodyBytes=0; calls.clear(); transactions.clear() }
    def open(address: String,properties: Properties): Connection = {
      require(address==url); val c=JdbcConnectionFactory.driverManager.open(address,properties)
      var start=0L; var reply=0L
      def name(sql: String): String = {
        if(sql.contains("latest.stage_id")) "source/header"
        else if(sql.contains("FROM ch_held_restore_preparation")) "checkpoint"
        else if(sql.contains("t.retired") || sql.contains("h.token IS NOT NULL AS installed")) "stage-status"
        else if(sql.contains("AS posting_id")) "posting-batch"
        else if(sql.contains("p.installed_pin=")) "ordinary-receipt"
        else if(sql.contains("SELECT epoch,live FROM")) "life"
        else if(sql.contains("SELECT h.*,array_to_string")) "manifest-head"
        else "other"
      }
      def command[A<:Statement](kind: Class[A],s: A,text: String): A=proxy(kind) { (m,a) =>
        val sql=if(text.nonEmpty) text else a.headOption.collect { case v: String => v }.getOrElse("")
        val executing=active && Set("execute","executeUpdate","executeQuery")(m.getName)
        if(executing) calls.updateWith(name(sql))(v=>Some(v.getOrElse(0)+1))
        val first=executing && start==0 && !c.getAutoCommit && sql.contains("ch_")
        if(first) start=System.nanoTime()
        val result=invoke(s,m,a); if(first) reply=System.nanoTime()
        val body=sql.startsWith("SELECT ch.value,posting.ordinal") || sql.startsWith("SELECT id,value FROM ch_chunks")
        if(executing && body && m.getName=="executeQuery") proxy(classOf[ResultSet]) { (method,args) =>
          val v=invoke(result,method,args); if(method.getName=="getString" && args.headOption.contains("value") && v!=null) bodyBytes+=v.toString.getBytes(UTF_8).length
          v
        } else result
      }
      proxy(classOf[Connection]) { (m,a) =>
        if(active && start!=0 && Set("rollback","commit")(m.getName)) {
          // Sample the backend itself immediately before transaction end. Exclude this diagnostic from statement counts.
          val locks=Sql.rows(c,"SELECT locktype,mode,count(*) FROM pg_locks WHERE pid=pg_backend_pid() AND granted AND relation IS DISTINCT FROM 'pg_locks'::regclass GROUP BY 1,2 ORDER BY 1,2")(
            r=>s"${r.getString(1)}:${r.getString(2)}=${r.getInt(3)}")
          val v=invoke(c,m,a); val end=System.nanoTime(); transactions+=s"first-read-start/reply-to-end-ms=${(end-start)/1e6}/${(end-reply)/1e6} locks=${locks.mkString(",")}"
          start=0L; reply=0L; v
        } else {
          val v=invoke(c,m,a); m.getName match {
            case "prepareStatement" => command(classOf[PreparedStatement],v.asInstanceOf[PreparedStatement],a.head.toString)
            case "createStatement" => command(classOf[Statement],v.asInstanceOf[Statement],"")
            case _ => v
          }
        }
      }
    }
  }
  def main(args: Array[String]): Unit = {
    import HeldServingMeasurement.*
    val count=size(args); val a=config; val b=next(a); val settings=SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline,SearchDoor.Scan.Exact)
    for(restore <- List(false,true)) PostgresPiecesPreparationFixture.use(a,SpaceForm.Piece) { f =>
      val line=new PiecesCarryFixture.Line(f,a,direction,Vector(1),false); val first=line.next(1)
      def publish=f.archive.publishProblems(first,line.root(first,count,Vector.empty))
      require(if(restore) f.withoutPreparation(publish) else publish)
      try {
        val installed=Option.when(restore) {
          val l=new PostgresHeldRestoreSwitch(f.startTransitionProfile(b)._1.asInstanceOf[PostgresArchive].db)
          val p=install(l,line.session,count); f.startTransitionProfile(a); (l,p)
        }
        val trace=new Trace(a.jdbcUrl)
        Using.resource(Database.withFactory(a,IndexProfileCatalog.current(a),trace)) { db =>
          val pg=new PostgresArchive(db,a); val joined=ManifestArchiveRanks.postgres(pg,a.indexingPolicy,settings,ManifestSearchAdapter.clock)
          val door=new PostgresManifestSearch(pg,settings,ManifestSearchAdapter.clock)
          for(corrupt <- if(restore) List(false,true) else List(false)) {
            if(corrupt) installed.foreach((l,p)=>damage(l,p))
            read(joined,door,count,"piece",corrupt) { (label,run) =>
              trace.clear(); trace.active=true
              val (places,admitted)=try run() finally trace.active=false
              println(s"SERVE pg $label count=$count restored=$restore corrupt=$corrupt results=$places admitted=$admitted bodyJsonUtf8=${trace.bodyBytes} sql=${trace.calls.values.sum} probes=${trace.calls} transactions=${trace.transactions.mkString(";")}")
            }
          }
        }
      } finally f.purgeFilled(line.session)
    }
  }
}
