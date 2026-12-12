package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.{ClaimScope, Fixtures, IndexingStage, PostgresLifecycle, ProviderFailure, ProviderFailureClass, ProviderOutcome, Wire}
import chronicle.api.{CollectorCounters, CollectorPhase, CollectorProgressUpdate, JobState as ProductState}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, Part as Component, *}
import io.circe.Json
import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, Row, RuntimeInventory}

private[clickhouse] object WorkQueueWitness {
  val at = Instant.parse("2026-03-04T05:06:07.123456789Z")
  private val digest = Digest.hash(utf8("queue witness"))
  def fixed(f: ClickHouseFixture): ExportWitness.Target = {
    val inv = new RuntimeInventory(f.db.direct,f.db.name,Engines.Units)
    val target = TargetId(inv.identity(),f.db.name,Backend.ClickHouse)
    val freeze = FreezeId(UUID.randomUUID()); val req = FreezeRequest(freeze,target,Placement.Store)
    val frozen = Frozen(req,Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(),freeze.value,at,Placement.Store,digest,digest,digest,digest))
    val commit = inv.current().get
    ExportWitness.Target(Reservation(frozen,digest), NativeHead(target,commit.sequence,utf8(commit.id)))
  }
}

final class ClickHouseTransferWorkQueueTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound
  import ChronicleKinds.*
  import ClickHouseTransferWorkQueue as queue
  import WorkQueueWitness.{fixed, at}
  private def audit(engine: ClickHouseEngine,w: ExportWitness.Target): Unit = {
    var after = Option.empty[Bytes]; var steps = 0
    while (steps == 0 || after.nonEmpty) {
      assert(steps < 50); after = engine.read(queue.checkProducts(_,w,after,Bounds.Production)).unsafeRunSync(); steps += 1
    }
  }
  private def pages(engine: ClickHouseEngine,w: ExportWitness.Target,k: Logical,b: Bounds): Vector[Record] = {
    var after = Option.empty[Cursor]; var done = false; var result = Vector.empty[Record]
    while (!done) {
      assert(result.size < 256); val p = engine.read(queue.page(_,w,k,after,b)).unsafeRunSync()
      p.check(k,after,w.snapshot,b); result ++= p.records; after = p.next; done = after.isEmpty
    }; result
  }
  private def refused(code: Refusal,k: Key)(work: => Any): Unit = {
    val e = intercept[TransferFailure](work); assertEquals((e.code,e.kind,e.range),(code,Some(k.kind),Some(rangeOf(k))))
  }
  test("a product provider hold, failure count, progress and nullable order facts survive a native installation and a fresh take") { ClickHouseFixture { f =>
    val db = started(f); val empty = chronicle.api.RawFile("empty.jsonl", Wire.hash(""), "")
    val request = Fixtures.snapshot().copy(messages = Nil,files = List(empty), digest=empty.sha256)
    val receipt = db.ingest("a",request)
    val wait = at.minusNanos(789)
    store(db).plant(receipt.jobId)(_.copy(waitingSince=Some(wait),bulk=None))
    val claim = db.claim(db.knownProfiles,ClaimScope.Owner("a"),300).get
    val failure = ProviderFailure("model-timeout",IndexingStage.Embedding,ProviderFailureClass.Charged,None)
    val end = db.holdProvider(claim,failure,Deadline.now + 30.seconds) match {
      case ProviderOutcome.Held(1,end) => end
      case other => fail(s"no first hold: $other")
    }
    val original: Record.Job = Record.Job(receipt.jobId,RevisionId(receipt.sessionId,receipt.revision),claim.profile,claim.runId,JobState.Queued,1,claim.fence,Some(end),Some(failure.code),Some("Embedding"),0,None,0L,1,None,claim.indexingEpoch,Some(wait),None)
    val w = fixed(f); val read = f.engine()
    assertEquals(pages(read,w,Logical.Job,Bounds.Production).map(encode),Vector(encode(original)))
    audit(read,w)
    val source = this.source(db,receipt.sessionId)
    val link: Record.Source = Record.Source(source.id,source.owner,source.key,source.head,None,false)
    val k = key(original)
    refused(Refusal.UnrepresentableStaging,k)(queue.prepareJob(original.copy(transientRange=Some(0)),link))
    refused(Refusal.QueuePrecision,k)(queue.prepareJob(original.copy(waitingSince=Some(at)),link))
    refused(Refusal.QueuePrecision,k)(queue.prepareJob(original.copy(holdUntil=Some(Instant.EPOCH.minusNanos(1000))),link))
    refused(Refusal.MissingLink,k)(queue.prepareJob(original.copy(revision=RevisionId(source.id,source.head+1)),link))
    refused(Refusal.UnrepresentableStaging,k)(queue.prepareJob(original.copy(failureStage=Some("unknown")),link))
    refused(Refusal.Limit,k)(queue.prepareJob(original.copy(error=Some("a" * (JobRows.ErrorChars+1))),link))
    refused(Refusal.InvalidRecord,k)(queue.prepareJob(original.copy(state=JobState.Failed),link))
    val plan = queue.prepareJob(original,link)
    val exact=Engines.Units.copy(rows=plan.cost.versions.toInt+1,bytes=Measure.HeaderBytes+plan.cost.bytes,rowJson=plan.cost.largestRow.toInt)
    plan.admit(exact); refused(Refusal.Limit,k)(plan.admit(exact.copy(rows=exact.rows-1))); refused(Refusal.Limit,k)(plan.admit(exact.copy(bytes=exact.bytes-1)))
    refused(Refusal.Duplicate,k)(read.read(plan.checkFresh).unsafeRunSync())
    ClickHouseFixture { target =>
      val next = started(target)
      val deps = Vector(Src -> Src.key(source.id),SrcBy -> SrcBy.key(source.owner,source.id),Source -> SourceRow.key(source.owner,source.key),Rev -> Rev.key(source.id,source.head))
      val parents = db.reading(v => deps.map((t,raw) => v.get(t.name,raw).get))
      val finished = original.copy(job=UUID.randomUUID(),profile="old",state=JobState.Failed,holdUntil=None,completedWindows=2,totalWindows=Some(3),waitingSince=Some(Instant.EPOCH.minusNanos(1000)),bulk=Some(false))
      val complete = original.copy(job=UUID.randomUUID(),profile="complete",state=JobState.Complete,holdUntil=None,waitingSince=None,error=None,failureStage=None)
      val queued: Record.Job=original.copy(holdUntil=Some(end.plusNanos(1000)))
      val extreme: Record.Job=complete.copy(job=UUID.randomUUID(),profile="edge",waitingSince=Some(Instant.ofEpochSecond(-9223372036855L,224192000L)))
      val latest: Record.Job=complete.copy(job=UUID.randomUUID(),profile="latest",waitingSince=Some(Instant.ofEpochSecond(9223372036854L,775807000L)))
      val inputs=Vector(queued,finished,complete,extreme,latest)
      refused(Refusal.QueuePrecision,key(extreme))(queue.prepareJob(extreme.copy(waitingSince=extreme.waitingSince.map(_.minusNanos(1000))),link))
      refused(Refusal.QueuePrecision,k)(queue.prepareJob(queued.copy(holdUntil=Some(Instant.ofEpochSecond(10000000000L))),link))
      val plans = inputs.map(queue.prepareJob(_,link))
      next.writing { v => parents.foreach(v.put); plans.foreach { p => p.checkFresh(v); p.rows.foreach(v.put) } }
      val reopened = target.engine(); val tw = fixed(target)
      val expected = inputs.sortBy(key)(using keyOrder)
      assertEquals(pages(reopened,tw,Logical.Job,Bounds(1,4096)).map(encode),expected.map(encode)); audit(reopened,tw)
      val population=plans.zip(inputs).foldLeft(queue.JobPopulation.empty) { case (pop,(p,r)) => pop.add(r,p) }
      val collision: Record.Job=original.copy(job=UUID.randomUUID())
      refused(Refusal.Duplicate,key(collision))(population.add(collision,queue.prepareJob(collision,link)))
      val malformed=Cursor(Logical.Job,tw.snapshot,CursorPosition.Account(UUID.randomUUID(),Vector(1.toByte)))
      assertEquals(intercept[TransferFailure](reopened.read(queue.page(_,tw,Logical.Job,Some(malformed),Bounds.Production)).unsafeRunSync()).code,Refusal.InvalidCursor)
      val first = encode(expected.head).size
      assertEquals(pages(reopened,tw,Logical.Job,Bounds(2,expected.map(encode(_).size).max)).map(encode),expected.map(encode))
      refused(Refusal.Limit,key(expected.head))(pages(reopened,tw,Logical.Job,Bounds(3,first-1)))
      store(next).targetEpoch("a",77); store(next).plant(receipt.jobId)(_.copy(until=Some(Instant.EPOCH)))
      val take = next.claim(next.knownProfiles,ClaimScope.Owner("a"),300).get
      assertEquals((take.targetEpoch,take.fence,take.runId),(77L,claim.fence+1,claim.runId))
      refused(Refusal.LiveWork,k)(pages(reopened,fixed(target),Logical.Job,Bounds.Production))
      assertEquals(intercept[TransferFailure](pages(reopened,tw,Logical.Job,Bounds.Production)).code,Refusal.TargetChanged)
    }
  }}
  private def pagerCursor(r: Record,w: ExportWitness.Target) = Cursor(r.kind,w.snapshot,CursorPosition.Keyset(key(r)))
  private def report(id: String,n: Long): CollectorProgressUpdate = CollectorProgressUpdate(id,n,UUID.randomUUID(),CollectorPhase.Uploading,at.toString,
    CollectorCounters(1,1,0,0,0,0,2,0,0,0,0,0,9007199254740993L),100L,90L,Some(10L),None)
  test("collector order uses typed UTF-8 components, retains disabled-owner receipts and refuses ignored report members") { ClickHouseFixture { f =>
    val db=started(f); val port=new ClickHouseCollectorProgress(db)
    val expected=Vector("a" -> "x/1", "a" -> "x-", "a" -> "x", "a" -> "%😀", "b" -> "x/1").map { (owner,id) =>
      val r=report(id,9007199254740993L); port.update(owner,r,at); port.update(owner,r,at.plusSeconds(5)); port.update(owner,r.copy(sequence=r.sequence-1),at.plusSeconds(10))
      val row: Record.Collector = Record.Collector(owner,id,r.sequence,Value.SemanticJson(Wire.encode(CollectorProgressUpdate.codecJson,r)),at); row
    }.sortBy(key)(using keyOrder)
    store(db).disable("b"); val w=fixed(f); val read=f.engine()
    assertEquals(pages(read,w,Logical.Collector,Bounds(1,4096)).map(encode),expected.map(encode)); audit(read,w)
    val first=expected.head; val plan=queue.prepareCollector(first); val k=key(first)
    val raw=first.report.asInstanceOf[Value.SemanticJson].json
    refused(Refusal.Limit,k)(queue.prepareCollector(first.copy(report=Value.Blocked(ValueForm.SemanticJson,ValueRef(BlockBytes+1L,Digest.hash(Vector.empty))))))
    refused(Refusal.InvalidRecord,k)(queue.prepareCollector(first.copy(report=Value.Opaque(Vector.empty))))
    refused(Refusal.Limit,k)(queue.prepareCollector(first.copy(report=Value.SemanticJson(raw.deepMerge(Json.obj("extra"->io.circe.parser.parse("1e100000").toOption.get))))))
    refused(Refusal.UnrepresentableStaging,k)(queue.prepareCollector(first.copy(report=Value.SemanticJson(raw.deepMerge(Json.obj("extra"->Json.True))))))
    ClickHouseFixture { target =>
      val next=started(target); next.writing { v => expected.foreach { r => val p=queue.prepareCollector(r); p.checkFresh(v); p.rows.foreach(v.put) } }
      val re=target.engine(); assertEquals(pages(re,fixed(target),Logical.Collector,Bounds.Production).map(encode),expected.map(encode))
      val row=plan.rows.head
      val previous=fixed(target); val last=pagerCursor(expected.last,previous)
      val replacement=Wire.decode(CollectorProgressUpdate.codecJson,raw).copy(sequence=first.sequence+1)
      val changed: Record.Collector=first.copy(sequence=replacement.sequence,report=Value.SemanticJson(Wire.encode(CollectorProgressUpdate.codecJson,replacement)))
      val alternative = queue.prepareCollector(changed)
      next.writing(v => alternative.rows.foreach(v.put))
      assertEquals(intercept[TransferFailure](re.read(queue.page(_,previous,Logical.Collector,Some(last),Bounds.Production)).unsafeRunSync()).code,Refusal.TargetChanged)
      val current=fixed(target)
      assertEquals(intercept[TransferFailure](re.read(queue.page(_,current,Logical.Collector,Some(last),Bounds.Production)).unsafeRunSync()).code,Refusal.InvalidCursor)
      def manifest(rs: Vector[Record]) = seal(previous.reservation.frozen.header,Logical.values.toVector.map { k =>
        val a=new KindAccumulator(k); if (k==Logical.Collector) rs.foreach(a.add); a.finish()
      })
      val substituted=pages(re,current,Logical.Collector,Bounds.Production)
      assertEquals(substituted.map(key),expected.map(key)); refused(Refusal.ManifestMismatch,k)(manifest(expected).requireSame(manifest(substituted)))
      next.writing(v => { v.delete(row.kind,row.key); v.put(row.copy(key=Collector.key(first.owner,"wrong"))) })
      val wrong=Key(Logical.Collector,Vector(Component.Text(first.owner),Component.Text("wrong")))
      refused(Refusal.InvalidRecord,wrong)(pages(re,fixed(target),Logical.Collector,Bounds.Production))
      next.writing(_.delete(row.kind,Collector.key(first.owner,"wrong")))
      next.writing(_.put(row.copy(columns=row.columns.copy(n1=first.sequence-1))))
      refused(Refusal.InvalidRecord,k)(pages(re,fixed(target),Logical.Collector,Bounds.Production))
      next.writing(_.put(row.copy(body=io.circe.parser.parse(row.body).toOption.get.deepMerge(Json.obj("report"->Json.obj("ignored"->Json.True))).noSpaces)))
      refused(Refusal.UnrepresentableStaging,k)(pages(re,fixed(target),Logical.Collector,Bounds.Production))
    }
  }}
  test("replacing a published root retires its vector stages but keeps the ended job until the source is purged") { ClickHouseFixture { f =>
    val db=started(f); val req=Fixtures.snapshot(); val first=db.ingest("a",req)
    val one=db.claim(db.knownProfiles,ClaimScope.Owner("a"),300).get
    assert(db.publishProblems(one,new SyntheticRows(one,1,1,3)))
    val old = this.source(db,first.sessionId).published.get
    val read=f.engine()
    val before=pages(read,fixed(f),Logical.Job,Bounds.Production).head.asInstanceOf[Record.Job]
    assertEquals((before.job,before.run,before.state),(first.jobId,one.runId,JobState.Complete))
    def vectors = db.reading(v => v.range(Batch.page(old.lineage)(None,64)).map(BatchRow.value).filter(_.kind == chronicle.GenerationRows.Kind.Piece).map(_.second))
    assert(vectors.exists(_.nonEmpty))
    val next=db.ingest("a",again(req,1)); val two=db.claim(db.knownProfiles,ClaimScope.Owner("a"),300).get
    assert(db.publishProblems(two,new SyntheticRows(two,1,1,3)))
    db.retire(two); assert(!vectors.exists(_.nonEmpty))
    val after=pages(read,fixed(f),Logical.Job,Bounds.Production)
    assert(after.map(encode).contains(encode(before))); assertEquals(after.size,2)
    assert(db.mutations.mutate("a")(_.purge(first.sessionId)))
    val erased=fixed(f); assertEquals(pages(read,erased,Logical.Job,Bounds.Production),Vector.empty[Record]); audit(read,erased)
    db.maintenance.deletePurged.unsafeRunSync(); audit(read,fixed(f))
    assertEquals(db.reading(v => v.get(Job.name,Job.key(first.jobId))),None)
    assertEquals(db.reading(v => v.get(Job.name,Job.key(next.jobId))),None)
  }}

  test("reverse coverage finds a missing projection and an unpaired row on an empty family; the job census rejects malformed UUID prefixes") { ClickHouseFixture { f =>
    val db=started(f); val id=db.ingest("a",Fixtures.snapshot()).jobId; val j=jobOf(db,id); val read=f.engine(); val k=Key(Logical.Job,Vector(Component.Id(id)))
    db.writing(_.delete(JobBy.name,JobBy.key(j.owner,id))); refused(Refusal.MissingLink,k)(audit(read,fixed(f)))
    val original=JobRows.rows(j); db.writing(v => original.foreach(v.put))
    val foreign=new UUID(-1L,-1L); val dangling=JobRows.queue(j.copy(id=foreign))
    db.writing(_.put(dangling)); refused(Refusal.MissingLink,Key(Logical.Job,Vector(Component.Id(foreign))))(audit(read,fixed(f)))
    db.writing(_.delete(dangling.kind,dangling.key))
    db.writing(_.put(Row(Job.name,"!not-uuid","",Columns.empty))); assertEquals(intercept[TransferFailure](audit(read,fixed(f))).code,Refusal.InvalidRecord)
    db.writing { v => v.delete(Job.name,"!not-uuid"); original.foreach(r => v.delete(r.kind,r.key)); v.delete(JobQ.name,JobQ.key(id)) }
    refused(Refusal.MissingLink,k)(audit(read,fixed(f)))
    val physical=intercept[TransferFailure](read.read(ClickHouseTransferWorkQueueScan.census(_,Job,1)).unsafeRunSync()); assertEquals(physical.code,Refusal.Limit)
    assertEquals(intercept[TransferFailure](read.read(ClickHouseTransferWorkQueueScan.census(_,Job,maxBytes=1)).unsafeRunSync()).code,Refusal.Limit)
    db.writing(v => { JobRows.put(v,j); v.delete(Src.name,Src.key(j.source)) })
    refused(Refusal.MissingLink,k)(pages(read,fixed(f),Logical.Job,Bounds.Production))
  }}
}
