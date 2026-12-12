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
import HeldPiecesProof.Outcome

/** Reporting runner, never a timing assertion. Only PostgresAdapter's interlocked runner database.
  * Count the measured pool's real socket bytes, not estimates from decoded JSON; retain no packet contents. */
object PostgresHeldPiecesProofMeasurement {
  private[chronicle] final class Counters {
    val sent,received,statements=new AtomicLong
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
      val p=new Properties; p.putAll(properties); p.setProperty("socketFactory",classOf[HeldPiecesProofCountingSocket].getName)
      val key=UUID.randomUUID().toString; p.setProperty("socketFactoryArg",key); opening.put(key,count)
      val c=try JdbcConnectionFactory.driverManager.open(url,p) finally opening.remove(key)
      def command[A<:Statement](kind: Class[A],s: A,sql: String): A = wrap(kind) { (m,args) =>
        val executes=m.getName.startsWith("execute"); if(executes) count.statements.incrementAndGet()
        val answer=call(s,m,args); if(executes && sql.contains("pg_try_advisory_xact_lock")) count.locked=System.nanoTime(); answer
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
    val count=80096; val dimensions=256; val width=128
    val base=PiecesCarryFixture.config; val a=base.copy(embedding=base.embedding.copy(dimensions=dimensions))
    val b=a.copy(embedding=a.embedding.copy(revision="held-measure-successor"))
    val components=List.tabulate(dimensions)(i => ((i%47)+1).toDouble/47)
    PostgresPiecesPreparationFixture.use(a,SpaceForm.Piece) { f =>
      val meters=new Counters
      Using.resource(Database.withFactory(b,IndexProfileCatalog.current(b),meter(b.jdbcUrl,meters))) { measured =>
        measured.transaction(c => Sql.one(c,"SELECT 1")(_.getInt(1))) // establish the meter before planting
        require(meters.sent.get()>0 && meters.received.get()>0,"no measured socket traffic")
        val load=ManagementFactory.getOperatingSystemMXBean
        require(load.getSystemLoadAverage<100,"host too busy to start the measurement plant")
        println(s"HELD PLANT count=$count load=${load.getSystemLoadAverage}")
        val line=new PiecesCarryFixture.Line(f,a,components,Vector(1),false)
        val first=line.next(1)
        require(f.withoutPreparation(f.archive.publishProblems(first,line.root(first,count,Vector.empty))))
        val db=f.startTransitionProfile(b)._1.asInstanceOf[PostgresArchive].db
        try {
          val heap=db.transaction(c => Sql.one(c,"SHOW work_mem")(_.getString(1)).get)
          println(s"HELD PROOF shape=$count x $dimensions Float32, v0 root, one generated tag; pageRows=$width work_mem=$heap load=${load.getSystemLoadAverage}")
          val p=new PostgresHeldPiecesProof(measured).producer
          var units=0; var maxSent=0L; var maxReceived=0L; var maxStatements=0L; var maxLock=0L; var maxRow=0L; var writtenTupleBytes=0L
          var observedSlot=0; var rawBytes=0L; var maxRaw=0L
          val start=System.nanoTime(); val sent=meters.sent.get(); val received=meters.received.get(); val statements=meters.statements.get()
          def step(name: String)(run: => Outcome): Outcome = {
            val t=System.nanoTime(); val in=meters.received.get(); val out=meters.sent.get(); val sql=meters.statements.get()
            val result=run; val elapsed=System.nanoTime()-t
            val (row,slot)=db.transaction(c => Sql.one(c,"SELECT pg_column_size(r),slot FROM ch_held_pieces_proof r WHERE session_id=?",line.session)(r => (r.getLong(1),r.getInt(2))).get)
            val raw=(slot-observedSlot).toLong*dimensions*java.lang.Float.BYTES
            rawBytes+=raw; maxRaw=maxRaw.max(raw); observedSlot=slot
            val tx=meters.sent.get()-out; val rx=meters.received.get()-in; val n=meters.statements.get()-sql; val lock=meters.lockDuration
            units+=1; maxSent=maxSent.max(tx); maxReceived=maxReceived.max(rx); maxStatements=maxStatements.max(n); maxLock=maxLock.max(lock)
            if(name!="Reopen") writtenTupleBytes+=row
            maxRow=maxRow.max(row)
            println(s"HELD UNIT $units phase=$name slot=$slot sql=$n sent=$tx received=$rx rawComponents=$raw journalTuple=$row ms=${elapsed/1e6} lockReplyToCommitMs=${lock/1e6}")
            result
          }
          var result=step("Open")(p.open(line.session)); var resumed=false
          while(result.isInstanceOf[Outcome.More] && units<count*4L+100) {
            val cursor=result.asInstanceOf[Outcome.More].cursor
            if(!resumed && cursor.phase==HeldPiecesJournal.Phase.Content && observedSlot>=count/2) {
              require(step("Reopen")(new PostgresHeldPiecesProof(measured).producer.open(line.session))==result); resumed=true
            }
            result=step(cursor.phase.toString)(p.advance(cursor,width))
          }
          require(result.isInstanceOf[Outcome.Proven]); val held=result.asInstanceOf[Outcome.Proven].seal.request.held
          require(held.chunkCount==count && rawBytes==4L*dimensions*count)
          println(s"HELD TOTAL units=$units sql=${meters.statements.get()-statements} sent=${meters.sent.get()-sent} received=${meters.received.get()-received} " +
            s"maxSql=$maxStatements maxSent=$maxSent maxReceived=$maxReceived rawComponents=$rawBytes maxRawComponents=$maxRaw " +
            s"writtenTupleBytes=$writtenTupleBytes maxTupleBytes=$maxRow maxLockReplyToCommitMs=${maxLock/1e6} elapsedMs=${(System.nanoTime()-start)/1e6} load=${load.getSystemLoadAverage}")
        } finally f.purgeFilled(line.session)
      }
    }
  }
}

final class HeldPiecesProofCountingSocket(properties: Properties) extends SocketFactory {
  private val meter=PostgresHeldPiecesProofMeasurement.forLogin(properties)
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
