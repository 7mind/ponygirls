package ponygirls.retrieval.postgres

import java.io.{ByteArrayOutputStream,FilterInputStream,FilterOutputStream,InputStream,OutputStream}
import java.lang.management.ManagementFactory
import java.lang.reflect.{InvocationTargetException,Method,Proxy}
import java.net.{InetAddress,InetSocketAddress,Socket}
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection,DriverManager,PreparedStatement}
import java.util.{Properties,UUID}
import javax.net.SocketFactory
import org.postgresql.PGConnection
import ponygirls.auth.{IndexingPolicy,IndexingService}
import ponygirls.retrieval.*
import scala.collection.mutable
import scala.concurrent.duration.*
import scala.util.Using

private[postgres] object ManifestStatementProfile {
  import Jdbc.*
  import ManifestStatementFixture.{PortCalls,Scenario,headDigestPass}

  private val Warmup=200
  private val Heads=1000
  private val Repetitions=3
  private val TopSql=15
  private val PreviewChars=80
  private val PlanCount=3
  private val LoadLimit=100d
  private val MaxLoadWait=20.minutes
  private val LoadPoll=10.seconds
  private val Db=ManagementFactory.getOperatingSystemMXBean
  private val Ports=Vector("incarnation","createIncarnation","manifestHead","beginDescription","appendDescription","beginStage",
    "stagePart","sealStage","installStage","commit")
  private val SavepointName="JDBC_SAVEPOINT_[0-9]+".r
  private val Whitespace="\\s+".r
  private def normalize(sql: String): String = Whitespace.replaceAllIn(SavepointName.replaceAllIn(sql,"JDBC_SAVEPOINT_N")," ").trim
  private def label(sql: String): String = RetrievalChecks.hash(sql).take(7)
  private def ms(ns: Long): Double = ns/1e6
  private def sec(ns: Long): Double = ns/1e9

  private enum Mode(val settings: Vector[String]) {
    case Default extends Mode(Vector.empty)
    case OneTransaction extends Mode(Vector.empty)
    case AsyncCommit extends Mode(Vector("SET synchronous_commit=off"))
    case Generic extends Mode(Vector("SET plan_cache_mode=force_generic_plan"))
  }

  private def loadAtStart(): Double = {
    val deadline=System.nanoTime()+MaxLoadWait.toNanos
    var load=Db.getSystemLoadAverage
    var remaining=deadline-System.nanoTime()
    while(load>LoadLimit && remaining>0) {
      Thread.sleep(math.min(LoadPoll.toMillis,remaining.nanos.toMillis))
      load=Db.getSystemLoadAverage
      remaining=deadline-System.nanoTime()
    }
    load
  }

  private def onServer[A](mode: Mode,wire: Option[Wire])(run: (Connection,PostgresRetrieval) => A): A = {
    val props=new Properties
    props.setProperty("user","postgres")
    props.setProperty("sslmode","disable") // The disposable loopback fixture uses plaintext.
    wire.foreach(_ => props.setProperty("socketFactory",classOf[ManifestTimingSocketFactory].getName))
    val connection=wire match {
      case None => DriverManager.getConnection(PostgresBackend.url,props)
      case Some(trace) => ManifestTimingSocketFactory.open(trace)(DriverManager.getConnection(PostgresBackend.url,props))
    }
    Using.resource(connection) { c =>
      c.setAutoCommit(false)
      val schema="head_profile_"+UUID.randomUUID().toString.replace("-","")
      exec(c,"CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public")
      exec(c,s"CREATE SCHEMA $schema")
      exec(c,s"SET search_path TO $schema,public")
      mode.settings.foreach(sql => exec(c,sql))
      val index=PostgresRetrieval.manifest(s"statements-${UUID.randomUUID()}",None,CandidatePolicy.candidatesPerLeg,
        Some(IndexingService.Chronicle -> IndexingPolicy(true,allowOptIn=true,allowOptOut=true)))
      index.initialize(c); ManifestNamespace.bind(c,index); c.commit()
      try run(c,index)
      finally {
        c.rollback()
        exec(c,s"DROP SCHEMA $schema CASCADE")
        c.commit()
      }
    }
  }

  private final class Totals {
    var count=0L
    var nanos=0L
    def add(ns: Long): Unit = { count+=1; nanos+=ns }
  }
  private final class CallTimes(wire: Wire) extends PortCalls {
    val wireTimes=Ports.map(_ -> new Totals).toMap
    val times=Ports.map(_ -> new Totals).toMap
    def call[A](name: String)(run: => A): A = {
      val start=System.nanoTime()
      val wireStart=wire.union
      try run finally {
        times(name).add(System.nanoTime()-start)
        wireTimes(name).add(wire.union-wireStart)
      }
    }
  }
  private final case class Plan(name: String,sql: String,generic: Long,custom: Long)
  private def plans(c: Connection): List[Plan] = {
    val saved=rows(c,"SELECT name,statement,generic_plans,custom_plans FROM pg_prepared_statements ORDER BY name")(
      r => Plan(r.getString(1),normalize(r.getString(2)),r.getLong(3),r.getLong(4)))
    c.commit()
    saved
  }
  private def workload(c: Connection,index: PostgresRetrieval,mode: Mode,rep: Int,wire: Option[Wire]): Long = {
    val f=new Scenario(c,index,None)
    (0 until Warmup).foreach(i => f.head(s"warmup-$i","1"))
    val before=plans(c)
    val threshold=c.unwrap(classOf[PGConnection]).getPrepareThreshold
    val calls=wire.map(new CallTimes(_))
    val observed=new Scenario(c,index,calls)
    def commit(): Unit = calls match {
      case Some(t) => t.call("commit")(c.commit())
      case None => c.commit()
    }
    val load=loadAtStart()
    wire.foreach(_.start(before.map(p => p.name -> p.sql)))
    val begin=System.nanoTime()
    val wall=try {
      (0 until Heads).foreach { i =>
        observed.headInTransaction(s"run-$rep-$i","1")
        if(mode!=Mode.OneTransaction) commit()
      }
      if(mode==Mode.OneTransaction) commit()
      System.nanoTime()-begin
    } finally wire.foreach(_.stop())
    val loadEnd=Db.getSystemLoadAverage
    val after=plans(c)
    val previous=before.iterator.map(p => p.name -> p).toMap
    val used=after.map { p =>
      // The commit ending the initial statistics snapshot is outside the measurement.
      val samplerCommit=if(p.sql=="COMMIT" && previous.contains(p.name)) 1 else 0
      val g=p.generic-previous.get(p.name).fold(0L)(_.generic)-samplerCommit
      val k=p.custom-previous.get(p.name).fold(0L)(_.custom)
      (p.sql,g,k)
    }.filter(p => p._2+p._3>0)
    println(f"$mode%s repetition $rep trace=${wire.nonEmpty}%s: ${sec(wall)}%.3f s load=$load%.2f -> $loadEnd%.2f, prepareThreshold=$threshold, " +
      s"${before.size}/${after.size} named statements before/after, ${used.size} used; ${used.map(_._2).sum} generic, ${used.map(_._3).sum} custom")
    for(t <- calls; w <- wire) {
      Ports.foreach { name =>
        val ns=t.times(name).nanos
        println(f"PORT $name%-18s ${sec(ns)}%.4f s  ${100.0*ns/wall}%.2f%%   non-wire=${sec(ns-t.wireTimes(name).nanos)}%.4f s")
      }
      val outside=wall-t.times.valuesIterator.map(_.nanos).sum
      println(f"PORT other              ${sec(outside)}%.4f s  ${100.0*outside/wall}%.2f%%")
      val sorted=w.totals.toVector.sortBy((_,t) => -t.nanos)
      sorted.zipWithIndex.foreach { case ((sql,t),rank) =>
        val mode=used.filter(_._1==sql)
        val section=if(rank<TopSql) "SQL" else "SQL-REST"
        println(f"$section%s ${label(sql)} ${t.count}%6d ${sec(t.nanos)}%7.4f s ${ms(t.nanos)/t.count}%7.4f ms " +
          s"${mode.map(_._2).sum} generic/${mode.map(_._3).sum} custom  ${sql.take(PreviewChars)}")
      }
      val rest=sorted.drop(TopSql).map(_._2)
      println(f"OTHER SQL ${rest.map(_.count).sum}%d ${sec(rest.map(_.nanos).sum)}%.4f s")
      println(f"WIRE UNION ${sec(w.union)}%.4f s   NON-WIRE ${sec(wall-w.union)}%.4f s (${100.0*(wall-w.union)/wall}%.2f%%)")
      explain(c,index,sorted.take(PlanCount).map(_._1))
    }
    wall
  }

  def run(): Unit = {
    val wire=new Wire
    onServer(Mode.Default,Some(wire)) { (c,index) =>
      println(one(c,"SELECT version(),current_setting('fsync'),current_setting('synchronous_commit'),current_setting('full_page_writes')")(
        r => s"${r.getString(1)} fsync=${r.getString(2)} synchronous_commit=${r.getString(3)} full_page_writes=${r.getString(4)}").get)
      c.commit()
      workload(c,index,Mode.Default,1,Some(wire))
    }
    val modes=Mode.values.toVector
    val times=mutable.Map.empty[Mode,Vector[Long]].withDefaultValue(Vector.empty)
    (0 until Repetitions).foreach { i =>
      val order=modes.drop(i)++modes.take(i)
      order.foreach { m =>
        val wall=onServer(m,None)((c,index) => workload(c,index,m,i+1,None))
        times(m)=times(m) :+ wall
      }
    }
    modes.foreach(m => println(f"MEDIAN $m%s ${sec(times(m).sorted.apply(Repetitions/2))}%.3f s"))
    val load=loadAtStart()
    val expected=headDigestPass()
    val start=System.nanoTime()
    (0 until Heads).foreach(_ => require(headDigestPass()==expected))
    val elapsed=System.nanoTime()-start
    println(f"DIGEST $Heads warmed 10-piece passes: ${sec(elapsed)}%.4f s load=$load%.2f -> ${Db.getSystemLoadAverage}%.2f")
  }

  private def invoke(target: AnyRef,method: Method,args: Array[AnyRef]): AnyRef =
    try method.invoke(target,args*) catch { case e: InvocationTargetException => throw e.getCause }

  /** A separate scratch head; run each EXPLAIN with its real bindings immediately before the original SQL. */
  private def explain(c: Connection,index: PostgresRetrieval,targets: Vector[String]): Unit = {
    val wanted=mutable.Set.from(targets.filter(s => s.startsWith("SELECT ") || s.startsWith("WITH ") ||
      s.startsWith("INSERT ") || s.startsWith("UPDATE ") || s.startsWith("DELETE ")))
    (targets.toSet -- wanted).toVector.sorted.foreach(s => println(s"EXPLAIN ${label(s)} not supported for utility SQL: $s"))
    val wrapped=Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[Connection]),(_,m,args) => {
      val parameters=Option(args).getOrElse(Array.empty[AnyRef])
      val actual=invoke(c,m,parameters)
      if(m.getName!="prepareStatement") actual
      else {
        val sql=parameters.head.asInstanceOf[String]
        val key=normalize(c.nativeSQL(sql))
        if(!wanted(key)) actual
        else {
          val setters=mutable.ArrayBuffer.empty[(Method,Array[AnyRef])]
          Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[PreparedStatement]),(_,method,args) => {
            val values=Option(args).getOrElse(Array.empty[AnyRef])
            if(method.getName.startsWith("set") && values.length>=2) setters+=((method,values.clone()))
            if(method.getName.startsWith("execute") && wanted.remove(key)) {
              println(s"EXPLAIN ${label(key)} ${key.take(PreviewChars)}")
              val point=c.setSavepoint()
              try Using.resource(c.prepareStatement(s"EXPLAIN (ANALYZE, BUFFERS) $sql")) { plan =>
                setters.foreach((setter,params) => invoke(plan,setter,params))
                Using.resource(plan.executeQuery()) { result => while(result.next()) println(result.getString(1)) }
              } finally { c.rollback(point); c.releaseSavepoint(point) }
            }
            invoke(actual,method,values)
          }).asInstanceOf[PreparedStatement]
        }
      }
    }).asInstanceOf[Connection]
    val load=loadAtStart()
    try new Scenario(wrapped,index,None).headInTransaction("explain-scratch","1") finally c.rollback()
    println(f"EXPLAIN load $load%.2f -> ${Db.getSystemLoadAverage}%.2f")
    require(wanted.isEmpty,s"no representative execution of ${wanted.mkString(",")}")
  }

  /** PostgreSQL v3 plaintext frames. No payload, bind value, SQL result, or auth data is retained. */
  private[postgres] final class Wire {
    private val statements=mutable.Map.empty[String,String]
    private val portals=mutable.Map.empty[String,String]
    private val pending=mutable.Queue.empty[(String,Long)]
    private val send=new Frames(frontend=true)
    private val receive=new Frames(frontend=false)
    private var active=false
    private var counting=false
    private var previousEnd=Long.MinValue
    private var requests=0L
    def requestCount: Long = requests
    // Count frontend executions, including a request the server refuses, without retaining binds or SQL.
    def startCounting(): Unit = { require(!active); counting=true }

    var union=0L
    private[ManifestStatementProfile] val totals=mutable.Map.empty[String,Totals]
    def start(names: Iterable[(String,String)]): Unit = {
      statements.clear(); statements++=names
      active=true
    }
    def stop(): Unit = { active=false; require(pending.isEmpty,"incomplete wire trace") }
    def sent(bytes: Array[Byte],off: Int,len: Int): Unit =
      if(counting) send.feed(bytes,off,len,0L)
      else if(active) send.feed(bytes,off,len,System.nanoTime())
    def got(bytes: Array[Byte],off: Int,len: Int): Unit = if(active && len>0) receive.feed(bytes,off,len,System.nanoTime())

    private final class Frames(frontend: Boolean) {
      private val header=new Array[Byte](5)
      private val text=new ByteArrayOutputStream
      private var used=0
      private var left=0
      private var kind=' '
      private var fields=0
      def feed(bytes: Array[Byte],offset: Int,length: Int,at: Long): Unit = {
        val end=offset+length
        var i=offset
        while(i<end) {
          if(used<header.length) {
            val n=math.min(header.length-used,end-i)
            System.arraycopy(bytes,i,header,used,n); used+=n; i+=n
            if(used==header.length) {
              kind=header(0).toChar
              left=java.nio.ByteBuffer.wrap(header,1,4).getInt-4
              require(left>=0,"invalid PostgreSQL message length")
              if(frontend && counting && (kind=='E' || kind=='Q')) requests+=1
              fields=if(frontend && !counting) kind match {
                case 'P' | 'B' => 2
                case 'Q' | 'E' => 1
                case _ => 0
              } else 0
            }
          }
          if(used==header.length) {
            val n=math.min(left,end-i)
            val next=i+n
            while(fields>0 && i<next) {
              val b=bytes(i); text.write(b); if(b==0) fields-=1; i+=1
            }
            i=next; left-=n
            if(left==0) {
              if(frontend && text.size()>0) {
                val data=text.toString(UTF_8)
                val first=data.indexOf('\u0000')
                val head=data.substring(0,first)
                kind match {
                  case 'P' => statements(head)=normalize(data.substring(first+1,data.length-1))
                  case 'B' => portals(head)=statements(data.substring(first+1,data.length-1))
                  case 'E' => pending.enqueue(portals(head) -> at)
                  case 'Q' => pending.enqueue(normalize(head) -> at)
                  case _ => ()
                }
                text.reset()
              } else if(!frontend && kind=='C') {
                val (sql,start)=pending.dequeue()
                totals.getOrElseUpdate(sql,new Totals).add(at-start)
                union+=at-math.max(start,previousEnd)
                previousEnd=at
              }
              used=0
            }
          }
        }
      }
    }
  }
}

private[postgres] object ManifestTimingSocketFactory {
  private val current=new ThreadLocal[ManifestStatementProfile.Wire]
  def open[A](trace: ManifestStatementProfile.Wire)(run: => A): A = {
    current.set(trace)
    try run finally current.remove()
  }
}

/** pgjdbc instantiates this only for the instrumented loopback connection. */
final class ManifestTimingSocketFactory extends SocketFactory {
  import ManifestTimingSocketFactory.*
  override def createSocket(): Socket = {
    val trace=Option(current.get()).getOrElse(throw new IllegalStateException("no wire trace for timing socket"))
    new Socket {
      private lazy val input=new FilterInputStream(super.getInputStream()) {
        private val single=new Array[Byte](1)
        override def read(): Int = {
          val b=in.read()
          if(b>=0) { single(0)=b.toByte; trace.got(single,0,1) }
          b
        }
        override def read(bytes: Array[Byte],off: Int,len: Int): Int = {
          val n=in.read(bytes,off,len); trace.got(bytes,off,n); n
        }
      }
      private lazy val output=new FilterOutputStream(super.getOutputStream()) {
        private val single=new Array[Byte](1)
        override def write(b: Int): Unit = { out.write(b); single(0)=b.toByte; trace.sent(single,0,1) }
        override def write(bytes: Array[Byte],off: Int,len: Int): Unit = { out.write(bytes,off,len); trace.sent(bytes,off,len) }
      }
      override def getInputStream(): InputStream = input
      override def getOutputStream(): OutputStream = output
    }
  }
  private def connect(remote: InetSocketAddress,local: Option[InetSocketAddress]): Socket = {
    val socket=createSocket()
    local.foreach(socket.bind)
    socket.connect(remote)
    socket
  }
  override def createSocket(host: String,port: Int): Socket = connect(new InetSocketAddress(host,port),None)
  override def createSocket(host: InetAddress,port: Int): Socket = connect(new InetSocketAddress(host,port),None)
  override def createSocket(host: String,port: Int,local: InetAddress,localPort: Int): Socket =
    connect(new InetSocketAddress(host,port),Some(new InetSocketAddress(local,localPort)))
  override def createSocket(host: InetAddress,port: Int,local: InetAddress,localPort: Int): Socket =
    connect(new InetSocketAddress(host,port),Some(new InetSocketAddress(local,localPort)))
}
