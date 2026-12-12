package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures, Wire as ApiWire}
import chronicle.api.{CollectorCounters, CollectorPhase, CollectorProgressUpdate}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, Part as Component, *}
import java.lang.management.ManagementFactory
import java.util.UUID
import ponygirls.clickhouse.{Engines, Wire, WireRequest, WireAnswer}

final class ClickHouseTransferWorkQueueBoundsTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound
  import ClickHouseTransferWorkQueue as queue
  import ClickHouseTransferWorkQueueScan as scan
  import WorkQueueWitness.{fixed, at}
  private case class Observation(name: String, rows: Long, bytes: Long, response: Int)
  private class Meter(inner: Wire) extends Wire {
    var calls = Vector.empty[Observation]
    def send(r: WireRequest): WireAnswer = {
      val answer = inner.send(r)
      val summary = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
      def count(k: String) = summary.flatMap(_.get[String](k).toOption).flatMap(_.toLongOption).getOrElse(0L)
      synchronized { calls :+= Observation(ClickHouseFixture.named(r),count("read_rows"),count("read_bytes"),answer.body.length) }
      answer
    }
    def measure[A](label: String)(work: => A): A = {
      calls = Vector.empty; val start = System.nanoTime(); val result = work; val elapsed = (System.nanoTime() - start) / 1e9
      val (overhead,products) = calls.partition(o => o.name == "opening read" || o.name == ClickHouseFixture.Floor)
      def desc(c: Vector[Observation]) = s"${c.size} statements/${c.map(_.rows).sum} rows/${c.map(_.bytes).sum} bytes/${c.map(_.response.toLong).sum} answer bytes/${c.count(_.name == "block")} blocks"
      println(f"queue measurement $label $elapsed%.3fs; products ${desc(products)}; snapshot ${desc(overhead)}; load $load")
      result
    }
  }
  private def allocated[A](work: => A): (A,Long) = {
    val bean=ManagementFactory.getPlatformMXBean(classOf[com.sun.management.ThreadMXBean]); val thread=Thread.currentThread().threadId()
    assert(bean.isThreadAllocatedMemoryEnabled)
    val from=bean.getThreadAllocatedBytes(thread); val result=work; result -> (bean.getThreadAllocatedBytes(thread)-from)
  }
  private def cursor(id: UUID,w: ExportWitness.Target) = Cursor(Logical.Job,w.snapshot,CursorPosition.Keyset(Key(Logical.Job,Vector(Component.Id(id)))))
  test("early, late, sparse and EOF job reads at two populations; hot UUID prefix and frozen census reject one over") { ClickHouseFixture { f =>
    var wire = Option.empty[Meter]; val engine=f.over(inner => { val m=new Meter(inner); wire=Some(m); m }); val m=wire.get
    val db=started(f,engine); db.ingest("b",Fixtures.snapshot()) // pass the first guard; remove this row from the scale population
    val initial = db.reading(v => v.range(JobRows.kind.page()(None,1)).head); val seed=JobRows.value(JobRows.kind,initial.body)
    assert(db.mutations.mutate("b")(_.purge(seed.source))); db.maintenance.deletePurged.unsafeRunSync()
    val jobs=Vector.tabulate(scan.Jobs) { i =>
      val bucket=if (i < scan.JobPrefix) 0 else 1 + (i-scan.JobPrefix)%254
      ClaimPopulation.job(i+1,i+1,"a",config.profile,0).copy(id=new UUID(bucket.toLong << 56,2L*i))
    }
    val request=Fixtures.snapshot().copy(messages=Nil,files=Nil)
    def sample(pop: Vector[StoredJob]): Unit = {
      val w=fixed(f); val sorted=pop.map(_.id).sortBy(_.toString)
      def run(name: String,beyond: Option[UUID],want: Option[UUID]): Unit = {
        val got=m.measure(s"${pop.size} jobs $name") { engine.read(v => queue.page(v,w,Logical.Job,beyond.map(cursor(_,w)),Bounds(1,4096))).unsafeRunSync() }
        assertEquals(got.records.map(_.asInstanceOf[Record.Job].job),want.toVector)
      }
      run("early",None,sorted.headOption); run("late",Some(sorted(sorted.size-2)),sorted.lastOption)
      val mid=sorted(sorted.size/2); val gap=new UUID(mid.getMostSignificantBits,mid.getLeastSignificantBits-1)
      run("gap",Some(gap),Some(mid)); run("EOF",sorted.lastOption,None)
    }
    m.measure("plant 32 jobs")(ClaimPopulation.plant(db,request,jobs.take(32))); sample(jobs.take(32))
    m.measure("plant remaining jobs")(ClaimPopulation.plant(db,request,jobs.drop(32))); sample(jobs)
    val summaries=jobs.groupBy(_.id.getMostSignificantBits >>> 56).toVector.map((range, group) => RangeSummary(range.toInt,group.size,0,Digest.hash(Vector.empty)))
    queue.jobsCensus(summaries)
    val hot=summaries.find(_.range == 0).get
    assertEquals(intercept[TransferFailure](queue.jobsCensus(Vector(hot.copy(count=hot.count+1)))).code,Refusal.Limit)
    val extra=jobs.head.copy(id=new UUID(0,1)); db.writing(v => JobRows.queued(v,extra))
    assertEquals(intercept[TransferFailure](engine.read(queue.page(_,fixed(f),Logical.Job,None,Bounds.Production)).unsafeRunSync()).code,Refusal.Limit)
  }}
  private def report(id: String,error: Option[String]): CollectorProgressUpdate = CollectorProgressUpdate(id,3L,UUID.randomUUID(),CollectorPhase.Uploading,at.toString,
    CollectorCounters(1,1,0,0,0,0,2,0,0,0,0,0,9007199254740993L),100L,90L,Some(10L),error)
  private def row(id: String,error: Option[String]): Record.Collector = {
    val r=report(id,error); Record.Collector("a",id,r.sequence,Value.SemanticJson(ApiWire.encode(CollectorProgressUpdate.codecJson,r)),at)
  }
  test("collector order and parse/render admission at execution limits; one over returns no report or locator-sized refusal") { ClickHouseFixture { f =>
    var wire=Option.empty[Meter]; val engine=f.over(inner => { val m=new Meter(inner); wire=Some(m); m }); val m=wire.get
    val db=started(f,engine); db.ingest("b",Fixtures.snapshot())
    def id(i: Int) = f"$i%04d" + "x"*234 // native key including a/ is 240 UTF-8 bytes
    val rows: Vector[Record.Collector]=Vector.tabulate(scan.Collectors)(i => row(id(i),None).copy(owner=if (i % 2 == 0) "a" else "b"))
    val order=rows.foldLeft(queue.CollectorOrderCost())(_.add(_)); queue.admitOrder(order,engine.read(_.maxAnswerBytes).unsafeRunSync(),key(rows.last))
    val single=row(id(0),Some("")); val compact=canonicalJson(single.report.asInstanceOf[Value.SemanticJson].json).size
    val full=row(id(0),Some("x" * (queue.ReportBytes.toInt-compact)))
    val (plan,cost)=allocated(queue.prepareCollector(full))
    val fit=Engines.Units.copy(rows=2,bytes=Measure.HeaderBytes+plan.cost.bytes,rowJson=plan.cost.largestRow.toInt)
    plan.admit(fit); val short=f.engine(fit.copy(bytes=fit.bytes-1)); val before=slots(f)
    val failure=intercept[ponygirls.storage.StorageFailure](short.write(v => plan.rows.foreach(v.put)).unsafeRunSync())
    assertEquals(failure.failureClass,ponygirls.storage.StorageFailureClass.UnitTooLarge); assertEquals(slots(f),before)
    f.engine(fit).write(v => { plan.checkFresh(v); plan.rows.foreach(v.put) }).unsafeRunSync()
    assertEquals(slots(f),before + 1)
    assertEquals(intercept[TransferFailure](plan.admit(Engines.Units.copy(rows=2,bytes=Measure.HeaderBytes+plan.cost.bytes-1))).code,Refusal.Limit)
    assertEquals(intercept[TransferFailure](plan.admit(Engines.Units.copy(rowJson=plan.cost.largestRow.toInt-1))).code,Refusal.Limit)
    val tooLarge=row(id(0),Some("x" * (queue.ReportBytes.toInt-compact+1)))
    assertEquals(intercept[TransferFailure](queue.prepareCollector(tooLarge)).code,Refusal.Limit)
    m.measure("install 127 further reports") { db.writing { v => rows.tail.map(queue.prepareCollector).foreach(_.rows.foreach(v.put)) } }
    val w=fixed(f)
    val (page,allocatedRead)=m.measure("128-report wide order and maximum report") { engine.read(v => allocated(queue.page(v,w,Logical.Collector,None,Bounds(1,2*queue.ReportBytes)))).unsafeRunSync() }
    assertEquals(page.records.map(encode),Vector(encode(full)))
    println(s"queue collector order charge=${order.bytes} report canonical=${queue.ReportBytes} native=${plan.cost.bytes} input allocation=$cost read allocation=$allocatedRead (cumulative, not peak)")
    val excessive=report(id(0),Some("x" * (queue.ReportBytes.toInt-compact+1)))
    db.writing(v => v.put(CollectorRow.row(StoredReport("a",excessive,at))))
    val changed=fixed(f); val tooWide=m.measure("one over report") { intercept[TransferFailure](engine.read(queue.page(_,changed,Logical.Collector,None,Bounds.Production)).unsafeRunSync()) }
    assertEquals(tooWide.code,Refusal.Limit); assert(m.calls.forall(_.response < queue.ReportBytes))
    val extra=row("additional/collector",None); val e=intercept[TransferFailure](order.add(extra)); assertEquals(e.code,Refusal.Limit)
    db.writing(v => queue.prepareCollector(extra).rows.foreach(v.put)); val over=fixed(f)
    val refused=m.measure("one over order") { intercept[TransferFailure](engine.read(queue.page(_,over,Logical.Collector,None,Bounds.Production)).unsafeRunSync()) }
    assertEquals(refused.code,Refusal.Limit); assert(m.calls.map(_.response).sum < 8192)
  }}

  test("a real marked purge tail reaches EOF at the inspection ceiling and refuses one over, without an empty continuation") { ClickHouseFixture { f =>
    var wire=Option.empty[Meter]; val engine=f.over(inner => { val m=new Meter(inner); wire=Some(m); m }); val m=wire.get
    val db=started(f,engine); val n=scan.InspectPerPage
    val jobs=Vector.tabulate(n+1)(i => ClaimPopulation.job(i+1,i+1,"a",config.profile,0))
    ClaimPopulation.plant(db,Fixtures.snapshot().copy(messages=Nil,files=Nil),jobs)
    for (j <- jobs.tail) assert(db.mutations.mutate("a")(_.purge(j.source)))
    val w=fixed(f); val beyond=cursor(jobs.head.id,w)
    val page=m.measure(s"$n purged jobs at EOF")(engine.read(queue.page(_,w,Logical.Job,Some(beyond),Bounds.Production)).unsafeRunSync())
    assertEquals(page,Page(Vector.empty,None))
    assert(db.mutations.mutate("a")(_.purge(jobs.head.source))); val changed=fixed(f)
    val caught=intercept[TransferFailure](engine.read(queue.page(_,changed,Logical.Job,None,Bounds.Production)).unsafeRunSync())
    assertEquals((caught.code,caught.range),(Refusal.Limit,Some(0)))
    db.maintenance.deletePurged.unsafeRunSync(); val drained=fixed(f)
    assertEquals(engine.read(queue.page(_,drained,Logical.Job,None,Bounds.Production)).unsafeRunSync(),Page(Vector.empty,None))
  }}
}
