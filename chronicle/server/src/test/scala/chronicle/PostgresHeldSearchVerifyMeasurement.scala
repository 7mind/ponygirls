package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.io.{FilterInputStream,FilterOutputStream}
import java.lang.management.ManagementFactory
import java.lang.reflect.{InvocationTargetException,Method,Proxy}
import java.net.{InetAddress,Socket}
import java.sql.{Connection,PreparedStatement,Statement}
import java.util.{Properties,UUID}
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory
import ponygirls.runtime.JdbcConnectionFactory
import scala.collection.mutable
import scala.util.Using
import HeldSearchVerify.*

/** Run only with coordinator host admission and the durable owned-cluster fixture. */
object PostgresHeldSearchVerifyMeasurement {
  private[chronicle] final class Counters {
    val bytes=new AtomicLong
    val calls=new AtomicLong
    var lockStart,lockReply,releaseStart,releaseReply=0L
  }
  private val opening=new ConcurrentHashMap[String,Counters]
  private[chronicle] def forLogin(p: Properties): Counters = Option(opening.get(p.getProperty("socketFactoryArg"))).get
  private def call(ref: AnyRef,m: Method,args: Array[AnyRef]): AnyRef =
    try m.invoke(ref,Option(args).getOrElse(Array.empty[AnyRef])*) catch { case e: InvocationTargetException => throw e.getCause }
  private def wrap[A](kind: Class[A])(run: (Method,Array[AnyRef]) => AnyRef): A =
    kind.cast(Proxy.newProxyInstance(kind.getClassLoader,Array(kind),(_,m,a) => run(m,a)))
  private def meter(owned: String,count: Counters): JdbcConnectionFactory = new JdbcConnectionFactory {
    def open(url: String,properties: Properties): Connection = {
      require(url==owned)
      val p=new Properties; p.putAll(properties); p.setProperty("socketFactory",classOf[HeldVerifyCountingSocket].getName)
      val key=UUID.randomUUID().toString; p.setProperty("socketFactoryArg",key); opening.put(key,count)
      val c=try JdbcConnectionFactory.driverManager.open(url,p) finally opening.remove(key)
      def command[A<:Statement](kind: Class[A],s: A,sql: String): A = wrap(kind) { (m,args) =>
        val executes=m.getName.startsWith("execute")
        if(executes) count.calls.incrementAndGet()
        val lock=executes && sql.startsWith("LOCK TABLE ch_chunks,") && count.lockStart==0
        if(lock) count.lockStart=System.nanoTime()
        val answer=call(s,m,args)
        if(lock) count.lockReply=System.nanoTime()
        answer
      }
      wrap(classOf[Connection]) { (m,args) =>
        if(Set("commit","rollback")(m.getName) && count.lockReply!=0) count.releaseStart=System.nanoTime()
        val answer=call(c,m,args)
        m.getName match {
          case "prepareStatement" => command(classOf[PreparedStatement],answer.asInstanceOf[PreparedStatement],args(0).toString)
          case "createStatement" => command(classOf[Statement],answer.asInstanceOf[Statement],"")
          case "commit" | "rollback" if count.lockReply!=0 => count.releaseReply=System.nanoTime(); answer
          case _ => answer
        }
      }
    }
  }
  private final class Tally {
    var units=0L; var calls,bytes,lockUpper,lockLower,firstRoundTrip,unit,peakBytes,peakUpper,peakLower=0L
    def add(c: Long,b: Long,u: Long,lower: Long,upper: Long,roundTrip: Long): Unit = {
      units+=1; calls+=c; bytes+=b; unit+=u; lockUpper+=upper; lockLower+=lower; firstRoundTrip+=roundTrip
      peakBytes=peakBytes.max(b); peakUpper=peakUpper.max(upper); peakLower=peakLower.max(lower)
    }
    override def toString: String = s"units=$units jdbc=$calls wireBytes=$bytes peakPageWireBytes=$peakBytes unitMs=${unit/1e6} " +
      s"holdMs=[${lockLower/1e6},${lockUpper/1e6}] maxHoldMs=[${peakLower/1e6},${peakUpper/1e6}] firstLockRoundTripMs=${firstRoundTrip/1e6}"
  }

  def main(args: Array[String]): Unit = {
    val (count,tags)=args.toList match {
      case Nil | List("scale") => (HeldSearchVerifyMeasure.Scale,0)
      case List("tags") => (HeldSearchVerifyMeasure.Tags,HeldSearchVerifyMeasure.Tags)
      case _ => throw new IllegalArgumentException("choose scale or tags")
    }
    val (a,b)=HeldSearchVerifyMeasure.configs
    PostgresPiecesPreparationFixture.use(a,SpaceForm.Piece) { f =>
      HeldSearchVerifyMeasure.admit()
      val id=HeldSearchVerifyMeasure.plant(f,a,count,tags)
      try {
        val db=f.startTransitionProfile(b)._1.asInstanceOf[PostgresArchive].db
        val durable=db.transaction(c => Sql.one(c,"SELECT current_setting('fsync'),current_setting('synchronous_commit'),current_setting('full_page_writes')")(
          r => List(r.getString(1),r.getString(2),r.getString(3))).get)
        require(durable.forall(_=="on"),"measurement needs durable settings")
        HeldSearchVerifyMeasure.install(new PostgresHeldRestoreSwitch(db),id,count)
        val m=new Counters
        Using.resource(Database.withFactory(b,IndexProfileCatalog.current(b),meter(b.jdbcUrl,m))) { measured =>
          measured.transaction(c => Sql.one(c,"SELECT 1")(_.getInt(1)))
          require(m.bytes.get()>0)
          val tallies=mutable.LinkedHashMap.empty[Step,Tally]
          val real=PostgresSearchVerify.held(measured)
          val lane=new Lane {
            def read[A](step: Step)(work: Reading => A): A = {
              m.lockStart=0; m.lockReply=0; m.releaseStart=0; m.releaseReply=0
              val bytes=m.bytes.get(); val calls=m.calls.get(); val start=System.nanoTime()
              val result=real.read(step)(work); val elapsed=System.nanoTime()-start
              // The reply follows lock acquisition; the request preceded it. Bound hold without
              // falsely assigning the entire first command RTT (which includes any wait) to hold.
              require(m.lockStart>0 && m.lockReply>=m.lockStart && m.releaseStart>=m.lockReply && m.releaseReply>=m.releaseStart)
              tallies.getOrElseUpdate(step,new Tally).add(m.calls.get()-calls,m.bytes.get()-bytes,elapsed,
                m.releaseStart-m.lockReply,m.releaseReply-m.lockStart,m.lockReply-m.lockStart)
              result
            }
          }
          val elapsed=HeldSearchVerifyMeasure.verify(lane,id,count)
          tallies.foreach((step,tally) => println(s"$step $tally"))
          println(s"outsideUnitMs=${(elapsed-tallies.valuesIterator.map(_.unit).sum)/1e6}")
        }
      } finally f.purgeFilled(id)
    }
  }
}

final class HeldVerifyCountingSocket(properties: Properties) extends SocketFactory {
  private val meter=PostgresHeldSearchVerifyMeasurement.forLogin(properties)
  override def createSocket(): Socket = new Socket {
    private lazy val input=new FilterInputStream(super.getInputStream()) {
      override def read(): Int = { val n=in.read(); if(n>=0) meter.bytes.incrementAndGet(); n }
      override def read(b: Array[Byte],o: Int,l: Int): Int = { val n=in.read(b,o,l); if(n>0) meter.bytes.addAndGet(n); n }
    }
    private lazy val output=new FilterOutputStream(super.getOutputStream()) {
      override def write(b: Int): Unit = { out.write(b); meter.bytes.incrementAndGet(); () }
      override def write(b: Array[Byte],o: Int,l: Int): Unit = { out.write(b,o,l); meter.bytes.addAndGet(l); () }
    }
    override def getInputStream(): java.io.InputStream=input
    override def getOutputStream(): java.io.OutputStream=output
  }
  override def createSocket(host: String,port: Int): Socket = throw new UnsupportedOperationException
  override def createSocket(host: InetAddress,port: Int): Socket = throw new UnsupportedOperationException
  override def createSocket(host: String,port: Int,local: InetAddress,localPort: Int): Socket = throw new UnsupportedOperationException
  override def createSocket(host: InetAddress,port: Int,local: InetAddress,localPort: Int): Socket = throw new UnsupportedOperationException
}

private[chronicle] object HeldSearchVerifyMeasure {
  val Scale=80096
  val Tags=10000
  val Width=128
  private val Dimensions=256
  private val load=ManagementFactory.getOperatingSystemMXBean
  def configs: (Config,Config) = {
    val base=PiecesCarryFixture.config
    val a=base.copy(embedding=base.embedding.copy(dimensions=Dimensions))
    (a,a.copy(embedding=a.embedding.copy(revision="verify-measure-successor")))
  }
  def admit(): Unit = {
    val now=load.getSystemLoadAverage
    require(now>=0 && now<80,s"large plant not admitted at load $now")
    println(s"plant start load=$now")
  }
  def plant(f: PiecesPreparationContract.Fixture,a: Config,count: Int,tags: Int): UUID = {
    val components=List.tabulate(Dimensions)(i => ((i%47)+1).toDouble/47)
    val line=new PiecesCarryFixture.Line(f,a,components,Vector(1),false)
    val first=line.next(1); val root=line.root(first,count,Vector.empty)
    val rows=new ProblemRows {
      def parent=root.parent
      def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit)=root.passages(from)(write)
      def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece]) => Unit)=root.pieces(from,stored) { (step,page) =>
        write(step,page.map(p => if(p.ordinal>=tags) p else p.copy(chunk=p.chunk.copy(tags=List(f"tag-${p.ordinal}%05d")))))
      }
    }
    require(f.withoutPreparation(f.archive.publishProblems(first,rows)))
    line.session
  }
  def install(lane: HeldRestoreSwitch.Lane,id: UUID,count: Int): Unit = {
    val p=HeldSearchVerifyContract.prepare(lane,id,Width).asInstanceOf[HeldRestorePreparation.Outcome.Prepared]
    require(p.row.appended.next==count)
    new HeldRestoreSwitch(lane).install(p)
  }
  def verify(lane: Lane,id: UUID,count: Int): Long = {
    println(s"verify $count x $Dimensions start load=${load.getSystemLoadAverage}")
    val started=System.nanoTime(); var observed=false
    require(new HeldSearchVerify(lane,IO.unit,Width).run { finding =>
      require(finding==Finding(Address.Publication(id.toString,None,Some(count)),Result.HeldResolvedPrefix),finding.result.toString)
      observed=true
    }.unsafeRunSync() && observed)
    val elapsed=System.nanoTime()-started
    println(s"verify elapsedMs=${elapsed/1e6} end load=${load.getSystemLoadAverage}")
    elapsed
  }
}
