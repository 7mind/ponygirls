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



final class PostgresHeldRestoreSwitchTest extends HeldRestoreSwitchContract(PostgresPiecesPreparationFixture) {
  def lane(a: SessionArchive)=new PostgresHeldRestoreSwitch(a.asInstanceOf[PostgresArchive].db)
  protected def mixedInstall(a: SessionArchive): HeldMixedInstallFixture=HeldMixedInstallFixture.postgres(a)
  def ties(a: SessionArchive,generation: java.util.UUID,count: Int) = {
    a.asInstanceOf[PostgresArchive].db.transaction { c => Sql.exec(c,"UPDATE ch_search_chunks SET ordinal=CASE ordinal WHEN 1 THEN NULL WHEN 2 THEN 31 ELSE ordinal END WHERE generation=?",generation) }
    Vector.tabulate(count) { case 1 => None; case 2 => Some(31); case i => Some(i) }
  }
  def contest(f: PiecesPreparationContract.Fixture,a: SessionArchive,trace: PiecesCarryFixture.Trace,c: Claim): Boolean = {
    val competing=new PostgresArchive(a.asInstanceOf[PostgresArchive].db,next) {
      override protected def piecesPreparationLane(original: PiecesPreparation.CandidateLane)=trace.lane(original)
    }
    competing.publishProblems(c,PiecesPreparationContract.rows(c,2,List(3d,4d,0d)))
  }
  for(flat <- List(false,true)) test(s"compatible replay rechecks the published count, flat=$flat") {
    PostgresPiecesPreparationFixture.use(config,SpaceForm.Piece) { f =>
      val line=new PiecesCarryFixture.Line(f,config,List(3d,4d,0d),Vector(4,6),true)
      val root=line.next(1); assert(f.withoutPreparation(f.archive.publishProblems(root,line.root(root,4,Vector(0,3)))))
      val db=f.archive.asInstanceOf[PostgresArchive].db
      if(flat) {
        val g=line.key.candidate
        db.transaction { c =>
          Sql.exec(c,"DELETE FROM ch_lineage_segments WHERE lineage=?",g); Sql.exec(c,"DELETE FROM ch_lineage_tags WHERE lineage=?",g)
          Sql.exec(c,"DELETE FROM ch_generation_lineage WHERE generation=?",g); Sql.exec(c,"UPDATE ch_generations SET lineage=NULL,lineage_version=NULL WHERE id=?",g)
        }
      } else {
        val child=line.next(2); assert(f.withoutPreparation(f.archive.publishProblems(child,line.child(child,6,Vector.empty,Vector.empty))))
      }
      val foreign=lane(f.startTransitionProfile(next)._1); val h=seal(foreign,line.session)
      val receipt=new HeldRestoreSwitch(foreign).install(h); val home=lane(f.startTransitionProfile(config)._1)
      val worker=readonly(home); assertEquals(worker.install(h),receipt)
      val g=receipt.binding.source.generation
      db.transaction { c =>
        val changed=if(flat) Sql.exec(c,"UPDATE ch_chunks SET ordinal=ordinal+1 WHERE generation=? AND ordinal=?",g,receipt.content.next-1)
          else Sql.exec(c,"UPDATE ch_generation_lineage SET pieces=pieces+1 WHERE generation=?",g)
        assertEquals(changed,1)
      }
      assertEquals(intercept[DomainError](worker.install(h)).code,"stale-publication")
      home.read(line.session,None) { v => assertEquals(v.journal.current.flatMap(_.receipt),Some(receipt)); assertEquals(v.index.manifestHead(line.session.toString),Some(receipt.head)) }
    }
  }
  test("pre-receipt checkpoint decodes uninstalled, and an actual receipt constraint failure rolls the head back") { plant(SpaceForm.Piece,2,false) { p =>
    val db=p.a.asInstanceOf[PostgresArchive].db
    db.transaction { c =>
      assertEquals(Sql.exec(c,"UPDATE ch_held_restore_preparation SET checkpoint=checkpoint-'receipt' WHERE session_id=? AND attempt=?",p.id,p.h.row.cursor.attempt),1)
      Sql.exec(c,"ALTER TABLE ch_held_restore_preparation ADD CONSTRAINT switch_receipt_fault CHECK (checkpoint->'receipt' IS NULL OR checkpoint->'receipt'='null'::jsonb) NOT VALID")
    }
    try {
      assertEquals(new HeldRestoreWriter(p.l.preparation).open(p.id),p.h)
      val failed=intercept[StorageFailure](p.switch.install(p.h)); assertEquals(failed.state,Some("23514"))
      assertEquals(p.row,p.h.row); assertEquals(p.head,None); assertEquals(p.read(_.index.stageStatus(p.h.token.stage)).installed,None)
    } finally db.transaction(c => Sql.exec(c,"ALTER TABLE ch_held_restore_preparation DROP CONSTRAINT switch_receipt_fault"))
    p.switch.install(p.h)
  }}
  test("measure the sealed switch and its fresh observation on a small owned plant") { HeldRestoreSwitchMeasurement.measure(3) }
  test("a still-committing writer is not the exact before-state") { plant(SpaceForm.Piece,2,false) { p =>
    val ready=new java.util.concurrent.CountDownLatch(1); val release=new java.util.concurrent.CountDownLatch(1)
    val failure=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("disconnected")); var task=Option.empty[java.util.concurrent.Future[?]]
    val interrupted=new HeldRestoreSwitch.Lane {
      def preparation=p.l.preparation
      def read[A](id: UUID,ended: Option[String])(work: HeldRestoreSwitch.Read => A): A=p.l.read(id,ended)(work)
      def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A = {
        task=Some(UploadHooks.started("unresolved-held-commit")(p.l.write(id) { (s,x) =>
          val answer=work(s,x); ready.countDown()
          require(release.await(UploadHooks.patience.toSeconds,java.util.concurrent.TimeUnit.SECONDS)); answer
        })._2)
        require(ready.await(UploadHooks.patience.toSeconds,java.util.concurrent.TimeUnit.SECONDS)); throw failure
      }
    }
    try {
      val error=intercept[StorageFailure](new HeldRestoreSwitch(interrupted).install(p.h)); assert(error eq failure)
      assert(error.getSuppressed.exists { case e: DomainError => e.code=="unavailable"; case _ => false })
    } finally { release.countDown(); task.foreach(UploadHooks.outcome(_)) }
    assertEquals(p.row.receipt.map(_.head),p.head); assert(p.head.nonEmpty)
  }}
}

/** An owned fixture and its measured writer use separate pools. Only JDBC executions and wire byte
  * counts are retained; lock time runs from return of the publication prelude through commit. */
object HeldRestoreSwitchMeasurement {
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
      val p=new Properties; p.putAll(properties); p.setProperty("socketFactory",classOf[HeldSwitchCountingSocket].getName)
      val key=UUID.randomUUID().toString; p.setProperty("socketFactoryArg",key); opening.put(key,count)
      val c=try JdbcConnectionFactory.driverManager.open(url,p) finally opening.remove(key)
      def command[A<:Statement](kind: Class[A],s: A,sql: String): A = wrap(kind) { (m,args) =>
        val executes=m.getName.startsWith("execute"); if(executes) count.statements.incrementAndGet()
        val answer=call(s,m,args); if(executes && count.locked==0 && sql.startsWith("LOCK TABLE ch_chunks,")) count.locked=System.nanoTime()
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
    require(args.toList==List("large") && ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage<100)
    measure(80096)
  }
  def measure(count: Int): Unit = {
    import HeldRestorePreparation.Outcome
    val base=PiecesCarryFixture.config; val dimensions=256
    val a=base.copy(embedding=base.embedding.copy(dimensions=dimensions)); val b=a.copy(embedding=a.embedding.copy(revision="held-switch-next"))
    val load=ManagementFactory.getOperatingSystemMXBean; val components=List.tabulate(dimensions)(i => ((i%47)+1).toDouble/47)
    PostgresPiecesPreparationFixture.use(a,SpaceForm.Piece) { f =>
      val line=new PiecesCarryFixture.Line(f,a,components,Vector(1),false); val first=line.next(1)
      require(f.withoutPreparation(f.archive.publishProblems(first,line.root(first,count,Vector.empty))))
      try {
        val db=f.startTransitionProfile(b)._1.asInstanceOf[PostgresArchive].db
        val p=new PostgresHeldRestorePreparation(db).writer
        var out=p.open(line.session); var steps=0
        while(out.isInstanceOf[Outcome.More] && steps<count*4L+100) { out=p.advance(out.asInstanceOf[Outcome.More].cursor,128); steps+=1 }
        val h=out.asInstanceOf[Outcome.Prepared]; require(h.row.appended.next==count)
        val m=new Counters
        Using.resource(Database.withFactory(b,IndexProfileCatalog.current(b),meter(b.jdbcUrl,m))) { pool =>
          val settings=pool.transaction(c => Sql.one(c,"SELECT current_setting('fsync'),current_setting('synchronous_commit'),current_setting('full_page_writes')")(r => (r.getString(1),r.getString(2),r.getString(3))).get)
          require(m.sent.get()>0 && m.received.get()>0)
          def step[A](name: String)(run: => A): A = {
            val sql=m.statements.get; val wire=m.sent.get+m.received.get; val loadBefore=load.getSystemLoadAverage; m.lockDuration=0
            val answer=run
            println(s"HELD SWITCH $name pieces=$count dimensions=$dimensions sql=${m.statements.get-sql} wire=${m.sent.get+m.received.get-wire} lockMs=${m.lockDuration/1e6} durability=$settings load=$loadBefore/${load.getSystemLoadAverage}"); answer
          }
          val l=new PostgresHeldRestoreSwitch(pool); val lost=new HeldRestoreSwitch.Lane {
            def preparation=l.preparation
            def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A = {
              step("write")(l.write(id)(work)); throw StorageFailure(StorageFailureClass.OutcomeUnknown,None,new RuntimeException("lost commit reply"))
            }
            def read[A](id: UUID,ended: Option[String])(work: HeldRestoreSwitch.Read => A): A = step(if(ended.nonEmpty) "observe" else "receipt lookup")(l.read(id,ended)(work))
          }
          val receipt=new HeldRestoreSwitch(lost).install(h); require(new HeldRestoreSwitch(l).install(h)==receipt)
        }
      } finally f.purgeFilled(line.session)
    }
  }
}

final class HeldSwitchCountingSocket(properties: Properties) extends SocketFactory {
  private val meter=HeldRestoreSwitchMeasurement.forLogin(properties)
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
