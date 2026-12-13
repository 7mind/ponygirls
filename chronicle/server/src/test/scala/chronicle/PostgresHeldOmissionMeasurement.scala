package chronicle

import java.io.{FilterInputStream,FilterOutputStream,InputStream,OutputStream}
import java.lang.management.ManagementFactory
import java.lang.reflect.{InvocationTargetException,Method,Proxy}
import java.net.{InetAddress,Socket}
import java.sql.{Connection,PreparedStatement,Statement}
import java.util.{Properties,UUID}
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.net.SocketFactory
import ponygirls.runtime.JdbcConnectionFactory
import scala.util.Using

private[chronicle] object HeldOmissionPlant {
  val productionSize=80096
  val dimensions=256
  def load=ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
  def size(args: Array[String]): Int = args.toList match {
    case List("small") => 3
    case Nil => require(load>=0 && load<80,"large plant not admitted"); productionSize
    case _ => throw new IllegalArgumentException("expected no arguments or small")
  }
  val components=List.tabulate(dimensions)(i => ((i%47)+1).toDouble/47)
  def config={ val c=PiecesCarryFixture.config; c.copy(embedding=c.embedding.copy(dimensions=dimensions)) }
  def successor(a: Config)=a.copy(embedding=a.embedding.copy(revision="omission-measure-b"))
  def prepare(lane: HeldRestoreSwitch.Lane,id: UUID,count: Int): HeldRestorePreparation.Outcome.Prepared = {
    import HeldRestorePreparation.Outcome
    val writer=new HeldRestoreWriter(lane.preparation); var out=writer.open(id); var calls=0
    while(out.isInstanceOf[Outcome.More] && calls<count*4L+100) { out=writer.advance(out.asInstanceOf[Outcome.More].cursor,128); calls+=1 }
    val h=out.asInstanceOf[Outcome.Prepared]; require(h.row.appended.next==count); h
  }
}

/** Each sample is exactly one committing transaction. Count its actual socket traffic (not values
  * consumed by the application). Separate the first lock request/round trip from holding that lock
  * through the reply to COMMIT. The ordinary switch acquires its staging guard before the tables. */
object PostgresHeldOmissionMeasurement {
  private val opening=new ConcurrentHashMap[String,AtomicLong]
  private[chronicle] def wire(properties: Properties): AtomicLong = Option(opening.get(properties.getProperty("socketFactoryArg"))).get
  private final class Meter(owned: String) extends JdbcConnectionFactory {
    var phase=""; var samples=Vector.empty[(Int,Long,Double,Double,Double)]
    private def call(ref: AnyRef,m: Method,args: Array[AnyRef]): AnyRef =
      try m.invoke(ref,Option(args).getOrElse(Array.empty[AnyRef])*) catch { case e: InvocationTargetException => throw e.getCause }
    private def wrap[A](t: Class[A])(run: (Method,Array[AnyRef]) => AnyRef): A =
      t.cast(Proxy.newProxyInstance(t.getClassLoader,Array(t),(_,m,a) => run(m,a)))
    def open(url: String,properties: Properties): Connection = {
      require(url==owned); val bytes=new AtomicLong; val key=UUID.randomUUID().toString
      val p=new Properties; p.putAll(properties); p.setProperty("socketFactory",classOf[HeldOmissionSocket].getName); p.setProperty("socketFactoryArg",key)
      opening.put(key,bytes); val c=try JdbcConnectionFactory.driverManager.open(url,p) finally opening.remove(key)
      var wireStart=0L; var sent=0; var requested,locked,tables=0L; var selected=false
      def command[A<:Statement](kind: Class[A],s: A,sql: String): A=wrap(kind) { (m,args) =>
        val executes=m.getName.startsWith("execute"); val table=sql.startsWith("LOCK TABLE ch_jobs IN ROW EXCLUSIVE MODE") || sql.startsWith("LOCK TABLE ch_chunks,")
        val first=executes && locked==0 && (table || sql.startsWith("SELECT pg_advisory_xact_lock_shared(hashtextextended"))
        if(first) requested=System.nanoTime(); if(executes) sent+=1
        val result=call(s,m,args)
        if(first) locked=System.nanoTime(); if(executes && table && tables==0) tables=System.nanoTime()
        if(executes && ((phase=="install" && sql.startsWith("INSERT INTO ch_held_restore_preparation")) ||
          (phase=="omission" && sql.startsWith("UPDATE ch_jobs SET state='Complete'")) || (phase=="reconcile" && table))) selected=true
        result
      }
      wrap(classOf[Connection]) { (m,args) =>
        if(m.getName=="setAutoCommit" && args(0)==java.lang.Boolean.FALSE) {
          wireStart=bytes.get; sent=0; requested=0; locked=0; tables=0; selected=false
        }
        val result=call(c,m,args)
        m.getName match {
          case "prepareStatement" => command(classOf[PreparedStatement],result.asInstanceOf[PreparedStatement],args(0).toString)
          case "createStatement" => command(classOf[Statement],result.asInstanceOf[Statement],"")
          case "commit" if selected =>
            val end=System.nanoTime(); require(locked>0 && tables>=locked)
            samples=samples:+((sent,bytes.get-wireStart,(locked-requested)/1e6,(end-locked)/1e6,(end-tables)/1e6)); selected=false; result
          case _ => result
        }
      }
    }
    def measure[A](name: String)(run: => A): A = {
      phase=name; samples=Vector.empty; val before=HeldOmissionPlant.load
      val result=try run finally phase=""
      require(samples.size==1,s"$name did not identify one commit: $samples")
      val (sql,wire,waitMs,holdMs,tablesMs)=samples.head
      println(s"$name maxJdbc=$sql maxWireBytes=$wire firstLockRequestMs=$waitMs maxHoldMs=$holdMs tablesHoldMs=$tablesMs load=$before/${HeldOmissionPlant.load}"); result
    }
  }
  def main(args: Array[String]): Unit = {
    import HeldOmissionPlant.*
    import PiecesPreparationContract.Owner
    val count=size(args); val a=config; val b=successor(a)
    PostgresPiecesPreparationFixture.use(a,SpaceForm.Piece) { f =>
      val meter=new Meter(b.jdbcUrl)
      Using.resource(Database.withFactory(b,IndexProfileCatalog.current(b),meter)) { db =>
        val durable=db.transaction(c => Sql.one(c,"SELECT current_setting('fsync'),current_setting('synchronous_commit'),current_setting('full_page_writes')")(r => (r.getString(1),r.getString(2),r.getString(3))).get)
        require(durable==(("on","on","on"))); if(count==productionSize) require(load>=0 && load<80)
        println(s"PostgreSQL $count x $dimensions Float32, v0 roots, durability=$durable load=$load")
        val line=new PiecesCarryFixture.Line(f,a,components,Vector(1),false); val first=line.next(1)
        require(f.withoutPreparation(f.archive.publishProblems(first,line.root(first,count,Vector.empty))))
        try {
          val process=f.startTransitionProfile(b)._1; val lane=new PostgresHeldRestoreSwitch(db); val h=prepare(lane,line.session,count)
          meter.measure("install")(new HeldRestoreSwitch(lane).install(h))
          val c=process.claim(Set(b.profile),ClaimScope.Owner(Owner),300).get
          val writer=new PostgresArchive(db,b) { override protected def piecesCountLimit=count-1 }
          require(meter.measure("omission")(writer.publishProblems(c,line.root(c,count,Vector.empty))))
          val key=line.key; require(meter.measure("reconcile")(new PostgresHeldOmissionReconcile(db).settle(key)).isInstanceOf[HeldOmissionReconcile.Outcome.Settled])
        } finally f.purgeFilled(line.session)
      }
    }
  }
}

final class HeldOmissionSocket(p: Properties) extends SocketFactory {
  private val bytes=PostgresHeldOmissionMeasurement.wire(p)
  override def createSocket(): Socket = new Socket {
    private lazy val input=new FilterInputStream(super.getInputStream()) {
      override def read(): Int={ val b=in.read(); if(b>=0) bytes.incrementAndGet(); b }
      override def read(b: Array[Byte],o: Int,l: Int): Int={ val n=in.read(b,o,l); if(n>0) bytes.addAndGet(n); n }
    }
    private lazy val output=new FilterOutputStream(super.getOutputStream()) {
      override def write(b: Int): Unit={ out.write(b); bytes.incrementAndGet(); () }
      override def write(b: Array[Byte],o: Int,l: Int): Unit={ out.write(b,o,l); bytes.addAndGet(l); () }
    }
    override def getInputStream(): InputStream=input
    override def getOutputStream(): OutputStream=output
  }
  override def createSocket(h: String,p: Int): Socket=throw new UnsupportedOperationException
  override def createSocket(h: InetAddress,p: Int): Socket=throw new UnsupportedOperationException
  override def createSocket(h: String,p: Int,l: InetAddress,q: Int): Socket=throw new UnsupportedOperationException
  override def createSocket(h: InetAddress,p: Int,l: InetAddress,q: Int): Socket=throw new UnsupportedOperationException
}
