package chronicle

import java.io.{FilterInputStream,FilterOutputStream,InputStream,OutputStream}
import java.lang.management.ManagementFactory
import java.lang.reflect.{InvocationTargetException,Method,Proxy}
import java.net.{InetAddress,Socket}
import java.sql.{Connection,PreparedStatement,Statement}
import java.util.{Properties,UUID}
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory
import ponygirls.runtime.JdbcConnectionFactory
import scala.util.Using


/** Reporting runner, never a timing assertion. Only PostgresAdapter's interlocked runner database.
  * Count the measured pool's real socket bytes, not estimates from decoded JSON; retain no packet contents. */
object PostgresHeldRestorePreparationMeasurement {
  private[chronicle] final class Counters {
    val sent,received,statements,writes=new AtomicLong
    var locked=0L; var lockDuration=0L
  }
  // pgjdbc can connect on its login-timeout worker, not the thread opening the metered pool. Its
  // SocketFactory constructor gets the driver properties; a fresh key lives only for that login.
  private val opening=new java.util.concurrent.ConcurrentHashMap[String,Counters]
  private[chronicle] def forLogin(properties: Properties): Counters =
    Option(opening.get(properties.getProperty("socketFactoryArg"))).getOrElse(throw new IllegalStateException("no meter for this login"))
  private def call(ref: AnyRef,m: Method,args: Array[AnyRef]): AnyRef =
    try m.invoke(ref,Option(args).getOrElse(Array.empty[AnyRef])*) catch { case e: InvocationTargetException => throw e.getCause }
  private def wrap[A](t: Class[A])(run: (Method,Array[AnyRef]) => AnyRef): A =
    t.cast(Proxy.newProxyInstance(t.getClassLoader,Array(t),(_,m,a) => run(m,a)))
  private def meter(owned: String,count: Counters): JdbcConnectionFactory = new JdbcConnectionFactory {
    def open(url: String,properties: Properties): Connection = {
      require(url==owned)
      val p=new Properties; p.putAll(properties); p.setProperty("socketFactory",classOf[HeldRestoreCountingSocket].getName)
      val key=UUID.randomUUID().toString; p.setProperty("socketFactoryArg",key); opening.put(key,count)
      val c=try JdbcConnectionFactory.driverManager.open(url,p) finally opening.remove(key)
      def command[A<:Statement](kind: Class[A],s: A,sql: String): A = wrap(kind) { (m,args) =>
        val executes=m.getName.startsWith("execute"); if(executes) count.statements.incrementAndGet()
        val answer=call(s,m,args); if(executes && count.locked==0 && sql.contains("FOR UPDATE NOWAIT")) count.locked=System.nanoTime()
        if(executes && sql.startsWith("INSERT INTO ch_held_")) count.writes.incrementAndGet()
        answer
      }
      wrap(classOf[Connection]) { (m,args) =>
        val answer=call(c,m,args)
        m.getName match {
          case "prepareStatement" => command(classOf[PreparedStatement],answer.asInstanceOf[PreparedStatement],args(0).toString)
          case "createStatement" => command(classOf[Statement],answer.asInstanceOf[Statement],"")
          case "commit" | "rollback" if count.locked!=0 => count.lockDuration=System.nanoTime()-count.locked; count.locked=0; answer
          case _ => answer
        }
      }
    }
  }
  def main(args: Array[String]): Unit = {
    import HeldRestorePreparation.{Cursor,Outcome}
    import PiecesPreparationContract.{Owner,request,claim,rows}
    val count=80096; val dimensions=256; val width=128
    val base=PiecesCarryFixture.config; val a=base.copy(embedding=base.embedding.copy(dimensions=dimensions))
    val b=a.copy(embedding=a.embedding.copy(revision="restore-measure-successor"))
    val components=List.tabulate(dimensions)(i => ((i%47)+1).toDouble/47)
    val load=ManagementFactory.getOperatingSystemMXBean
    def footprint(db: Database,id: UUID): (Long,Long,Long,Long) = db.transaction { c =>
      val ns=java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(SessionProjection.piecesNamespace.getBytes(java.nio.charset.StandardCharsets.UTF_8))
      val source=java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(id.toString.getBytes(java.nio.charset.StandardCharsets.UTF_8))
      Sql.one(c,"""SELECT coalesce((SELECT pg_column_size(l) FROM pony_retrieval_mf_lives l WHERE namespace=? AND source_id=?),0),
        coalesce((SELECT pg_column_size(p) FROM ch_held_pieces_proof p WHERE session_id=?),0),
        coalesce((SELECT pg_column_size(r) FROM ch_held_restore_preparation r WHERE session_id=? ORDER BY ordinal DESC LIMIT 1),0),
        (SELECT count(*) FROM pony_retrieval_mf_descriptions WHERE namespace=? AND source_id=?)""",ns,source,id,id,ns,source)(r => (r.getLong(1),r.getLong(2),r.getLong(3),r.getLong(4))).get
    }
    PostgresPiecesPreparationFixture.use(a,SpaceForm.Piece) { f =>
      val id=f.archive.ingest(Owner,request(2,None,0)).sessionId; val c=claim(f,a)
      require(f.withoutPreparation(f.archive.publishProblems(c,rows(c,1,components))))
      val db=f.startTransitionProfile(b)._1.asInstanceOf[PostgresArchive].db
      try {
        val p=new PostgresHeldRestorePreparation(db).writer
        val create=p.open(id).asInstanceOf[Outcome.More]
        def allocated=db.transaction(c => Sql.one(c,"""SELECT pg_total_relation_size('pony_retrieval_mf_lives')+
          pg_total_relation_size('ch_held_pieces_proof')+pg_total_relation_size('ch_held_restore_preparation')""")(_.getLong(1)).get)
        val baseline=allocated; var out=p.advance(create.cursor,width)
        println(s"CREATE ONLY tuple bytes (life, proof, restore) and draft count: ${footprint(db,id)}; heap/TOAST/index allocation change ${allocated-baseline} bytes")
        require(db.transaction(c => Sql.exec(c,"DELETE FROM ch_search_chunks WHERE session_id=? AND ordinal=1",id))==1)
        var units=0; while(out.isInstanceOf[Outcome.More] && units<100) { out=p.advance(out.asInstanceOf[Outcome.More].cursor,width); units+=1 }
        require(out.isInstanceOf[Outcome.Omitted]); println(s"POST OMISSION tuple bytes (life, proof, restore) and draft count: ${footprint(db,id)}; heap/TOAST/index allocation change ${allocated-baseline} bytes")
      } finally f.purgeFilled(id)
    }
    PostgresPiecesPreparationFixture.use(a,SpaceForm.Piece) { f =>
      val m=new Counters
      Using.resource(Database.withFactory(b,IndexProfileCatalog.current(b),meter(b.jdbcUrl,m))) { measured =>
        measured.transaction(c => Sql.one(c,"SELECT 1")(_.getInt(1))); require(m.sent.get()>0 && m.received.get()>0)
        // Host admission of the large plant, not a timing assertion or a retry of the measurement.
        val admissionLoad=load.getSystemLoadAverage
        require(admissionLoad>=0 && admissionLoad<100,s"large plant not admitted: one-minute load $admissionLoad")
        println(s"PLANT $count x $dimensions Float32, v0 root, one generated tag, load=$admissionLoad")
        val line=new PiecesCarryFixture.Line(f,a,components,Vector(1),false); val first=line.next(1)
        require(f.withoutPreparation(f.archive.publishProblems(first,line.root(first,count,Vector.empty))))
        try {
          val db=f.startTransitionProfile(b)._1.asInstanceOf[PostgresArchive].db
          println(s"START work_mem=${db.transaction(c => Sql.one(c,"SHOW work_mem")(_.getString(1)).get)} load=${load.getSystemLoadAverage}")
          val p=new PostgresHeldRestorePreparation(measured).writer
          val phases=scala.collection.mutable.LinkedHashMap.empty[String,Meter]
          def step(phase: String)(run: => Outcome): Outcome = {
            val sql=m.statements.get(); val wire=m.received.get()+m.sent.get(); val writes=m.writes.get(); val start=System.nanoTime(); m.lockDuration=0
            val out=run; val nanos=System.nanoTime()-start; val delta=m.writes.get()-writes
            val tuple=if(delta==0) 0L else { val (_,proof,restore,_)=footprint(db,line.session); if(phase=="proof") proof else restore }
            phases.getOrElseUpdate(phase,new Meter).add(m.statements.get()-sql,m.sent.get()+m.received.get()-wire,delta,tuple,nanos,m.lockDuration)
            out
          }
          var out=step("open")(p.open(line.session)); var units=0; var reopened=false
          while(out.isInstanceOf[Outcome.More] && units<count*4L+100) {
            val cursor=out.asInstanceOf[Outcome.More].cursor
            val phase=cursor match {
              case Cursor.Target(binding) => if(binding.fence.incarnation.live) "proof" else "create"
              case _: Cursor.Proof => "proof"
              case _: Cursor.Start => "bind"
              case Cursor.Preparing(_) => db.transaction(c => Sql.one(c,"SELECT checkpoint->>'phase' FROM ch_held_restore_preparation WHERE session_id=? ORDER BY ordinal DESC LIMIT 1",line.session)(_.getString(1)).get)
            }
            if(!reopened && phase=="Append" && phases.get(phase).exists(_.units>=count/width/2)) {
              require(step("reopen")(new PostgresHeldRestorePreparation(measured).writer.open(line.session))==out); reopened=true
            }
            out=step(phase)(p.advance(cursor,width)); units+=1
          }
          val end=out.asInstanceOf[Outcome.Prepared]; require(end.row.appended.next==count && reopened)
          println(s"END units=$units raw component bytes=${count.toLong*dimensions*4} load=${load.getSystemLoadAverage}")
          phases.foreach((name,meter) => println(s"RESTORE METER $name $meter"))
        } finally f.purgeFilled(line.session)
      }
    }
  }
  private final class Meter {
    var units=0; var sql,wire,writes,tuple,elapsed,locks,maxSql,maxWire,maxLock,maxTuple=0L
    def add(s: Long,w: Long,j: Long,bytes: Long,n: Long,l: Long): Unit = {
      units+=1; sql+=s; wire+=w; writes+=j; tuple+=bytes; elapsed+=n; locks+=l
      maxSql=maxSql.max(s); maxWire=maxWire.max(w); maxLock=maxLock.max(l); maxTuple=maxTuple.max(bytes)
    }
    override def toString=s"units=$units sql=$sql wire=$wire journalWrites=$writes tupleImages=$tuple ms=${elapsed/1e6} lockedMs=${locks/1e6} maxSql=$maxSql maxWire=$maxWire maxTuple=$maxTuple maxLockMs=${maxLock/1e6}"
  }
}

final class HeldRestoreCountingSocket(properties: Properties) extends SocketFactory {
  private val meter=PostgresHeldRestorePreparationMeasurement.forLogin(properties)
  override def createSocket(): Socket = {
    new Socket {
      private lazy val input=new FilterInputStream(super.getInputStream()) {
        override def read(): Int = { val n=in.read(); if(n>=0) meter.received.incrementAndGet(); n }
        override def read(b: Array[Byte],o: Int,l: Int): Int = { val n=in.read(b,o,l); if(n>0) meter.received.addAndGet(n); n }
      }
      private lazy val output=new FilterOutputStream(super.getOutputStream()) {
        override def write(b: Int): Unit = { out.write(b); meter.sent.incrementAndGet(); () }
        override def write(b: Array[Byte],o: Int,l: Int): Unit = { out.write(b,o,l); meter.sent.addAndGet(l); () }
      }
      override def getInputStream(): InputStream=input
      override def getOutputStream(): OutputStream=output
    }
  }
  // The driver connects the ordinary socket to the address of the owned database. No proxy or redirection.
  override def createSocket(host: String,port: Int): Socket = throw new UnsupportedOperationException
  override def createSocket(host: InetAddress,port: Int): Socket = throw new UnsupportedOperationException
  override def createSocket(host: String,port: Int,local: InetAddress,localPort: Int): Socket = throw new UnsupportedOperationException
  override def createSocket(host: InetAddress,port: Int,local: InetAddress,localPort: Int): Socket = throw new UnsupportedOperationException
}
