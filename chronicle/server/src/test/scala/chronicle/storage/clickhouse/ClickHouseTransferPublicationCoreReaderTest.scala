package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PublicationFixtures.*
import chronicle.api.PassageFormat
import chronicle.storage.transfer.{Backend,ExportView,ExportWitness,FreezeId,FreezeRequest,Frozen,NativeHead,Refusal,Reservation,TargetId,TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.ImportClosure.BlockObligation
import io.circe.Json
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseClient,ClickHouseEngine,Engines,ReadView,RuntimeInventory,Wire as NativeWire,WireRequest,WireAnswer}

final class ClickHouseTransferPublicationCoreReaderTest extends munit.FunSuite with ClickHouseContentFixtures {
  // First completed owned measurements, seconds (start load): 30.986 (83.25), 15.703 (95.89),
  // 8.836 (97.05), 14.232 (101.53). Three times the largest, rounded up to 15 seconds (Q600/Q604).
  override val munitTimeout = scala.concurrent.duration.FiniteDuration(105, java.util.concurrent.TimeUnit.SECONDS)
  import ClickHouseTransferPublicationCore as Core
  import ClickHouseTransferPublicationCoreIntervals as Intervals
  private val scan = ClickHouseTransferPublicationCoreInventory.Limits(131072,32L*BlockBytes,256,10000,16L*BlockBytes)
  private val limits = Core.Limits(scan,2048,2L*BlockBytes,8192,6L*BlockBytes)

  private class Reader(f: ClickHouseFixture, e: ClickHouseEngine, observed: Option[RuntimeInventory] = None) extends Core.WitnessedReads {
    private val native = observed.getOrElse(new RuntimeInventory(f.db.direct,f.db.name,Engines.Units))
    private val id = TargetId(native.identity(),f.db.name,Backend.ClickHouse)
    private val freeze = FreezeId(UUID.randomUUID()); private val digest = Digest.hash(utf8("publication verification"))
    val frozen = Frozen(FreezeRequest(freeze,id,Placement.Store), Header(PostgresLifecycle.searchFillSchema._2,UUID.randomUUID(),freeze.value,Instant.EPOCH,Placement.Store,digest,digest,digest,digest))
    private val reservation = Reservation(frozen,digest)
    def at: ExportWitness.Target = { val head = native.current().get; ExportWitness.Target(reservation,NativeHead(id,head.sequence,utf8(head.id))) }
    def read[A](w: ExportWitness.Target)(f: ReadView => A): IO[A] = e.read { view =>
      if (w != at || native.identity() != id.instance || view.head != w.head.generation) throw TransferFailure(Refusal.TargetChanged)
      f(view)
    }
    def snapshot(w: ExportWitness.Target): ClickHouseTransferPublicationCore = Core.census(w,limits,this).unsafeRunSync()
    def all(c: ClickHouseTransferPublicationCore, w: ExportWitness.Target, kind: Logical, bounds: Bounds): Vector[Record] = {
      var page = read(w)(c.page(_,w,kind,None,bounds)).unsafeRunSync(); val rows = Vector.newBuilder[Record]; rows ++= page.records
      while(page.next.nonEmpty) { page=read(w)(c.page(_,w,kind,page.next,bounds)).unsafeRunSync(); rows ++= page.records }; rows.result()
    }
  }
  private def boundary(r: Record.Generation, frozen: Frozen, bytes: Bytes): ClickHouseTransferKindSeam.FrozenRecord = new ClickHouseTransferKindSeam.FrozenRecord {
    val source: ExportView = new ExportView {
      val witness: ExportWitness = ExportWitness.Source(frozen)
      def validateClosure: IO[Unit] = IO.unit
      def requireUnchanged: IO[Unit] = IO.unit
      def page(k: Logical,c: Option[Cursor]): IO[Page] = IO.raiseError(new AssertionError)
      def fileWindow(f: FileId,o: Long,n: Int): IO[Bytes] = IO.raiseError(new AssertionError)
    }
    def block(field: ValueField, offset: Long): IO[Record.ValueBlock] = IO(Record.ValueBlock(key(r),field,offset,bytes.slice(offset.toInt,offset.toInt+BlockBytes)))
  }
  private def sign(header: Header, records: Vector[Record]) = seal(header,Logical.values.toVector.map { k =>
    val a = new KindAccumulator(k); records.filter(_.kind==k).foreach(a.add); a.finish() })
  private def refused(reason: Refusal)(f: => Any): TransferFailure = { val ex = intercept[TransferFailure](f); assertEquals(ex.code,reason); ex }

  private case class Published(record: Record.Generation, intervals: Vector[Record.Interval], job: StoredJob)
  private val start = Position(0,0L); private val end = Position(Points.Open._1,Points.Open._2)
  private def worker(db: ClickHouseStorage, first: Option[Published]): Published = {
    var result = Option.empty[Published]
    val a = new ForwardingArchive(db) {
      override def publishProblems(c: Claim,r: ProblemRows): Boolean = {
        var replay = Option.empty[ProblemRows.Replayed]; var rewritten = Set.empty[Long]
        val done = db.publishProblems(c,new ProblemRows {
          def parent = r.parent
          def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit) = { val v=r.passages(from)(write); replay=Some(v); v }
          def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece])=>Unit) =
            r.pieces(from,stored) { (step, batch) => rewritten ++= batch.collect { case p if p.embedded.isInstanceOf[ProblemRows.Embedded.Rewritten] => p.ordinal.toLong }; write(step,batch) }
        })
        if (done) {
          val id = ClickHouseTransferPublicationCoreReaderTest.this.source(db,c.sessionId).published.get.generation
          val p = replay.get; val v = if (first.nonEmpty) 1 else 0; val l = first.fold(id)(_.record.id.id)
          val rec: Record.Generation = Record.Generation(GenerationId(c.sessionId,id),c.revision,c.profile,
            Some(if(v==0) PassageFormat.ContextAwareProblems.toString else GenerationRows.lineageFormat),p.counts.passages,false,Some(c.runId),
            Some(Lineage(l,v,r.parent.map(_.generation),p.cut.map(_.window),p.cut.map(cut => Value.SemanticJson(ProblemRows.Cut.json(cut))),p.counts.pieces)))
          val ranges: Vector[Record.Interval] = first match {
            case None => SegmentKind.values.toVector.map { k => val i: Record.Interval = Record.Interval(id,k,Some(0),Some(id),start,id,None,end); i }
            case Some(root) => val cut=r.parent.get.cut
              val own=PublicationRules.ownRanges(cut, PublicationRules.rewriteWindows(cut).filter(p => rewritten(p._1)).toList).toMap
              root.intervals.flatMap { prior =>
                val added: List[Record.Interval] = own(GenerationRows.Kind.valueOf(prior.segment.toString)).map { (lo,hi) => prior.copy(since=Some(1), stagedBy=Some(id),origin=id,lo=Position(lo._1,lo._2),hi=Position(hi._1,hi._2)) }
                val preserved: List[Record.Interval] = (start +: added.map(_.hi)).zip(added.map(_.lo) :+ end).collect { case (lo,hi) if lo!=hi => prior.copy(since=Some(1),lo=lo,hi=hi) }
                Vector[Record.Interval](prior.copy(until=Some(1))) ++ added ++ preserved
              }
          }
          result=Some(Published(rec,ranges,jobOf(db,c.jobId)))
        }; done
      }
    }
    assert(ModelFixtures.worker(a,new Scripted,new Vectors,config,new WorkerLog().logger).once.unsafeRunSync()); result.get
  }
  private def frozenJob(p: Published): Record.Job = {
    val j=p.job
    Record.Job(j.id,RevisionId(j.source,j.revision),j.profile,j.run,JobState.Complete,j.attempts,j.fence,None,None,None,j.completed,j.total,j.retryEpoch,j.consecutive,None,j.indexingEpoch,None,j.bulk)
  }

  test("a product-written cut root and child and builder-installed rows on a reopened database give the same frames, ranges, byte counts and seal") {
    println(s"publication core root/child start load=$load")
    ClickHouseFixture { f => ClickHouseFixture { to =>
      val db=started(f); val first=db.ingest("a",request(dense(68))); val a=worker(db,None)
      val src=store(db).headSnapshot("a",first.sessionId).source
      db.ingest("a",request(dense(73),Some(src),1)); val b=worker(db,Some(a))
      val expected = (Vector(a.record,b.record) ++ b.intervals).sortBy(key)(using keyOrder)
      val from=new Reader(f,f.engine()); val witness=from.at
      val other=started(to); val dest=new Reader(to,to.engine()); val last=source(db,first.sessionId)
      val pins=Intervals.Pins(Vector(a,b).map(p=>Intervals.Pin.frozen(p.record)))
      val built=Vector(a,b).map { p =>
        val admitted=Core.admitGeneration(p.record,boundary(p.record,from.frozen,Vector.empty),Some(frozenJob(p)),None,Engines.Units,16L*BlockBytes,Bounds.Production).unsafeRunSync()
        other.writing { v => JobRows.queued(v,p.job.copy(state=chronicle.api.JobState.Queued,run=UUID.randomUUID())); Core.generationRows(admitted).foreach(v.put) }; admitted
      }
      val frozenSource: Record.Source=Record.Source(last.id,last.owner,last.key,last.head,Some(b.record.id.id),false)
      other.writing { v => v.put(SrcRow.row(last.copy(published=Core.publishedPointer(frozenSource,built.lastOption))))
        b.intervals.groupBy(_.segment).foreach { (lane,rs) => Core.admitIntervals(a.record.id.id,lane,rs,pins,scan.groupRows,native=false).records.foreach(r => v.put(Core.intervalRow(r))) } }
      val closure = new ClickHouseTransferPublicationCorePreflight(Placement.Store,limits)
      closure.source(frozenSource); built.foreach(closure.generation); closure.closeIdentities()
      b.intervals.groupBy(_.segment).foreach { (lane,rs) => closure.intervals(a.record.id.id,lane,rs.iterator) }; closure.finish()
      val wanted=sign(witness.header,expected); val bounds=Bounds(1,Bounds.Production.bytes)
      for ((reader,at) <- Vector(from->witness,dest->dest.at)) {
        val view=reader.snapshot(at); val actual=Vector(Logical.Generation,Logical.Interval).flatMap(reader.all(view,at,_,bounds))
        assertEquals(actual.map(encode),expected.map(encode)); assertEquals(sign(witness.header,actual),wanted)
        val changed=Cursor(Logical.Interval,at.snapshot,CursorPosition.Keyset(key(b.intervals.head.copy(lo=Position(23,47)))))
        refused(Refusal.InvalidCursor)(reader.read(at)(view.page(_,at,Logical.Interval,Some(changed),bounds)).unsafeRunSync())
      }
    }}
  }

  test("a blocked checked cut is charged before native assembly and each grid window comes from the actual witnessed pin") { ClickHouseFixture { f =>
    println(s"publication core blocked cut start load=$load")
    val db=started(f); db.ingest("a",request(dense(68))); val p=worker(db,None); val initial=p.record; val l=initial.lineage.get
    val reader=new Reader(f,f.engine()); val raw=l.cut.get.asInstanceOf[Value.SemanticJson].json
    def large(c: Char): Json = raw.hcursor.downField("state").downField("open").downField("passage").downField("summary").withFocus(_=>Json.fromString(c.toString * (BlockBytes + 137))).top.get
    val wide=large('x'); val bytes=canonicalJson(wide); val ref=ValueRef(bytes.size,Digest.hash(bytes))
    def rejectBad(bad: Record.Generation): Unit = {
      val error = refused(Refusal.InvalidRecord)(Core.admitGeneration(bad,boundary(bad,reader.frozen,Vector.empty),Some(frozenJob(p)),None,
        Engines.Units,16L*BlockBytes,Bounds.Production).unsafeRunSync()); assertEquals((error.kind,error.range),(Some(Logical.Generation),Some(rangeOf(key(bad)))))
    }
    rejectBad(initial.copy(lineage=Some(l.copy(lastWindow=None))))
    rejectBad(initial.copy(lineage=Some(l.copy(lastWindow=l.lastWindow.map(_+1)))))
    rejectBad(initial.copy(retired=true,lineage=Some(l.copy(cut=Some(Value.SemanticJson(Json.obj("window"->Json.fromInt(l.lastWindow.get))))))))
    val r=initial.copy(lineage=Some(l.copy(cut=Some(Value.Blocked(ValueForm.SemanticJson,ref)))))
    val cut=boundary(r,reader.frozen,bytes); val job=Some(frozenJob(p))
    val priced=Core.admitGeneration(r,cut,job,None,Engines.Units,16L*BlockBytes,Bounds.Production).unsafeRunSync()
    val c=priced.charge; val exact=Engines.Units.copy(bytes=c.bytes+Measure.HeaderBytes,rowJson=c.largestLine.toInt); val bound=Bounds(1,encode(r).size)
    def plan(unit: ponygirls.clickhouse.UnitLimits,row: Long,b: Bounds)=Core.admitGeneration(r,cut,job,None,unit,row,b).unsafeRunSync()
    plan(exact,c.largestRow,bound)
    refused(Refusal.Limit)(plan(exact,c.largestRow-1,bound)); refused(Refusal.Limit)(plan(exact.copy(bytes=exact.bytes-1),c.largestRow,bound))
    refused(Refusal.Limit)(plan(exact.copy(rowJson=exact.rowJson-1),c.largestRow,bound)); refused(Refusal.Limit)(plan(exact,c.largestRow,bound.copy(bytes=bound.bytes-1)))
    val admittedRows = Core.generationRows(priced)
    val before = reader.at
    val failed = intercept[ponygirls.storage.StorageFailure](f.engine(exact.copy(bytes=exact.bytes-1)).write(v => admittedRows.foreach(v.put)).unsafeRunSync())
    assertEquals(failed.failureClass,ponygirls.storage.StorageFailureClass.UnitTooLarge)
    assertEquals(reader.at,before)
    f.engine(exact).write(v => admittedRows.foreach(v.put)).unsafeRunSync()
    val w=reader.at; val ctx=reader.snapshot(w)
    val o=BlockObligation(w.reservation.binding,key(r),ValueField.Cut,ValueForm.SemanticJson,ref)
    def block(b: BlockObligation,off: Long)=reader.read(w)(ctx.productBlock(_,w,b,off)).unsafeRunSync()
    assertEquals(block(o,0) ++ block(o,BlockBytes),bytes)
    for (bad <- Vector(o.copy(field=ValueField.Resume),o.copy(ref=ref.copy(length=ref.length-1)),o.copy(form=ValueForm.Opaque))) refused(Refusal.InvalidBytes)(block(bad,0))
    refused(Refusal.InvalidBytes)(block(o,1)); refused(Refusal.InvalidBytes)(block(o,ref.length))
    db.writing(_.put(GenRow.row(priced.generation.copy(cut=Some(large('y'))))))
    val fresh=reader.at; refused(Refusal.TargetChanged)(reader.read(fresh)(ctx.page(_,fresh,Logical.Generation,None,bound)).unsafeRunSync())
    val replacement=reader.snapshot(fresh); refused(Refusal.InvalidBytes)(reader.read(fresh)(replacement.productBlock(_,fresh,o,0)).unsafeRunSync())
    println(s"checked blocked cut: ${bytes.size} canonical bytes, ${c.largestRow} generation bytes, ${c.largestLine} native line bound, ${exact.bytes} combined bytes, ${bound.bytes} frame bytes")
  }}
  test("frozen census rejects a generation whose inline cut cannot render on a one-record page") { ClickHouseFixture { f =>
    val db = started(f); db.ingest("a", request(dense(68)))
    val p = worker(db,None); val r = p.record; val reader = new Reader(f,f.engine())
    val before = reader.at; val src = source(db,r.id.session)
    val admitted = Core.admitGeneration(r,boundary(r,reader.frozen,Vector.empty),Some(frozenJob(p)),None,
      Engines.Units,16L*BlockBytes,Bounds.Production).unsafeRunSync()
    val census = Core.frozenCensus(Placement.Store,limits.copy(renderBytes=1))
    census.source(Record.Source(src.id,src.owner,src.key,src.head,Some(r.id.id),false))
    val ex = refused(Refusal.Limit)(census.generation(admitted))
    assertEquals((ex.kind,ex.range),(Some(Logical.Generation),Some(rangeOf(key(r)))))
    assertEquals(reader.at,before)
  }}

  test("frozen admission rejects an inline cut whose encoded generation exceeds the native parser budget") { ClickHouseFixture { f =>
    val db = started(f); db.ingest("a", request(dense(68)))
    val p = worker(db,None); val lineage = p.record.lineage.get; val reader = new Reader(f,f.engine())
    val raw = lineage.cut.get.asInstanceOf[Value.SemanticJson].json
    val extra = Json.fromValues(Vector.fill(90000)(Json.obj("a" -> Json.fromInt(0))))
    val cut = raw.mapObject(_.add("extra", extra))
    val r = p.record.copy(lineage=Some(lineage.copy(cut=Some(Value.SemanticJson(cut)))))
    val before = reader.at
    val ex = refused(Refusal.Limit)(Core.admitGeneration(r,boundary(r,reader.frozen,Vector.empty),Some(frozenJob(p)),None,
      Engines.Units,16L*BlockBytes,Bounds.Production).unsafeRunSync())
    assertEquals((ex.kind,ex.range),(Some(Logical.Generation),Some(rangeOf(key(r)))))
    assertEquals(reader.at,before)
  }}

  private final class Meter(wire: NativeWire) extends NativeWire {
    var rows = 0L; var bytes = 0L; var statements = 0
    def send(r: WireRequest): WireAnswer = {
      val ans = wire.send(r)
      ans.summary.flatMap(io.circe.parser.parse(_).toOption).foreach { j => synchronized {
        def n(k: String) = j.hcursor.get[String](k).toOption.flatMap(_.toLongOption).getOrElse(0L)
        rows += n("read_rows"); bytes += n("read_bytes"); statements += 1
      }}; ans
    }
  }
  for (n <- Vector(16, 2048)) test(s"early, late, sparse-gap and EOF work at $n interval boundaries") { ClickHouseFixture { f =>
    println(s"publication core population $n start load=$load")
    val a = new Meter(f.db.wire()); val b = new Meter(f.db.wire()); val engine = f.over(_ => a)
    val store=started(f,engine); val db=f.engine()
    val ids=Vector(new UUID(0x0200000000000000L,7)) ++ Vector.tabulate(if (n==16) 1 else 12)(i => new UUID(Long.MinValue+i,i.toLong)) :+ new UUID(0xff00000000000000L,7)
    val lane=GenerationRows.Kind.Context
    def point(i: Int) = if (i<n/2) i.toLong else Int.MaxValue.toLong + i
    val born=System.nanoTime(); var total=0
    ids.foreach { id =>
      val body=StoredGeneration(id,id,1,"profile",null,id,Some(0),None,None,None,0,0,None,false,true,None,None, pieceForm = ponygirls.retrieval.ManifestVectorForm.Float32)
      db.write { v => v.put(GenRow.row(body)); v.put(LVerRow.row(StoredVersion(id,0,id,None,None))); v.put(SrcRow.row(StoredSource(id,"a",id.toString,1,id,Some(body.pointer),false)))
        Points.kinds.filterNot(_==lane).foreach(k => v.put(LSegRow.row(Segment(id,k,0,(0,0L),Points.Open,id,Segment.Open)))) }.unsafeRunSync()
      val count=if(id==ids.last) n else 1
      (0 until count).grouped(256).foreach { batch => db.write(v=>batch.foreach(i=>v.put(LSegRow.row(Segment(id,lane,0,(0,point(i)),
        if(i+1==count) Points.Open else (0,point(i+1)),id,Segment.Open))))).unsafeRunSync() }; total+=6+count
    }
    val elapsed=(System.nanoTime()-born)/1e9
    val native = new RuntimeInventory(new ClickHouseClient(b,f.db.name,Engines.config(f.db,Engines.Units).statements,()=>UUID.randomUUID().toString),f.db.name,Engines.Units)
    val reader=new Reader(f,engine,Some(native)); val w=reader.at; val ctx=reader.snapshot(w)
    val rt=Runtime.getRuntime; println(s"population $n: $total native rows, ${total/elapsed} rows/s, JVM live heap after census ${rt.totalMemory()-rt.freeMemory()} bytes")
    def probe(label: String,k: Logical, after: Option[Key], expected: Option[Key]): Unit = {
      val before=(a.rows,a.bytes,b.rows,b.bytes); val got=reader.read(w)(ctx.page(_,w,k,after.map(x => Cursor(k,w.snapshot,CursorPosition.Keyset(x))),Bounds(1,Bounds.Production.bytes))).unsafeRunSync()
      assertEquals(got.records.map(key),expected.toVector)
      println(s"$n $k $label native(snapshot+product) ${a.rows-before._1}/${a.bytes-before._2}; witness ${b.rows-before._3}/${b.bytes-before._4} rows/bytes")
    }
    def g(id: UUID)=ClickHouseTransferPublicationCoreValues.generationKey(id,id)
    def seg(id: UUID,i: Int,k: GenerationRows.Kind=lane) = key(Intervals.record(Segment(id,k,0,(0,point(i)),Points.Open,id,Segment.Open)))
    probe("early",Logical.Generation,None,Some(g(ids.head))); probe("gap",Logical.Generation,Some(g(ids.head)),Some(g(ids(1))))
    probe("late",Logical.Generation,Some(g(ids(ids.size-2))),Some(g(ids.last))); probe("EOF",Logical.Generation,Some(g(ids.last)),None)
    probe("early",Logical.Interval,None,Some(seg(ids.head,0,GenerationRows.Kind.Piece)))
    probe("gap",Logical.Interval,Some(seg(ids.last,n/2-1)),Some(seg(ids.last,n/2)))
    probe("late",Logical.Interval,Some(seg(ids.last,n-2)),Some(seg(ids.last,n-1))); probe("EOF",Logical.Interval,Some(seg(ids.last,n-1)),None)
  }}

}
