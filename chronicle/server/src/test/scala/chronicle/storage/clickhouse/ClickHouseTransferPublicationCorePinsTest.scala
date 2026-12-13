package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.PassageFormat
import chronicle.storage.transfer.{Backend,ExportWitness,FreezeId,FreezeRequest,Frozen,NativeHead,Refusal,Reservation,TargetId,TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{Engines,ReadView,RuntimeInventory}

final class ClickHouseTransferPublicationCorePinsTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ChronicleKinds.{Gen,LSeg,LVer,Src}
  import ClickHouseTransferPublicationCore as Core
  private class Scene(f: ClickHouseFixture) extends Core.WitnessedReads {
    val db=started(f); val raw=f.engine(); val n=new RuntimeInventory(f.db.direct,f.db.name,Engines.Units)
    val id=TargetId(n.identity(),f.db.name,Backend.ClickHouse); val digest=Digest.hash(utf8("checked generation")); val freeze=FreezeId(UUID.randomUUID())
    val r=Reservation(Frozen(FreezeRequest(freeze,id,Placement.Store),Header(PostgresLifecycle.searchFillSchema._2,UUID.randomUUID(),freeze.value,Instant.EPOCH,
      Placement.Store,digest,digest,digest,digest)),digest)
    db.ingest("a",Fixtures.snapshot()); val job=db.claim(db.knownProfiles,ClaimScope.Owner("a"),300).get
    assert(db.publishProblems(job,new SyntheticRows(job,2,2,config.embedding.dimensions)))
    val s=source(db,job.sessionId); val ptr=s.published.get; val g=raw.read(v=>GenRow.value(v.get(Gen.name,GenRow.key(s.id,ptr.generation)).get)).unsafeRunSync()
    val limits=Core.Limits(ClickHouseTransferPublicationCoreInventory.Limits(131072,32L*BlockBytes,256,10000,16L*BlockBytes),128,BlockBytes,16,6L*BlockBytes)
    def witness: ExportWitness.Target = { val head=n.current().get; ExportWitness.Target(r,NativeHead(id,head.sequence,utf8(head.id))) }
    def read[A](at: ExportWitness.Target)(f: ReadView=>A): IO[A] = raw.read { view =>
      if(n.identity()!=id.instance || witness!=at || view.head!=at.head.generation) throw TransferFailure(Refusal.TargetChanged)
      f(view)
    }
    def snap(at: ExportWitness.Target) = Core.census(at,limits,this).unsafeRunSync()
    def flatten(): Unit = db.writing { v =>
      v.put(GenRow.row(g.copy(version=None))); v.put(SrcRow.row(s.copy(published=Some(PublishedGeneration.Flat(g.id,g.revision)))))
      v.delete(LVer.name,LVer.key(g.lineage,g.version.get)); Points.kinds.foreach(lane=>v.delete(LSeg.name,LSegRow.key(Segment(g.lineage,lane,0,(0,0L),Points.Open,g.id,Segment.Open))))
    }
  }
  test("a real flat with two passages and four pieces exports neither a wire lineage nor an interval; the retained count must agree with the dense own links") { ClickHouseFixture { f =>
    val h=new Scene(f); h.flatten(); val w=h.witness; val view=h.snap(w)
    val expected: Record.Generation=Record.Generation(GenerationId(h.s.id,h.g.id),h.job.revision,h.job.profile,Some(PassageFormat.ContextAwareProblems.toString),2,false,Some(h.job.runId),None)
    assertEquals(h.read(w)(view.page(_,w,Logical.Generation,None,Bounds.Production)).unsafeRunSync().records.map(encode),Vector(encode(expected)))
    assertEquals(h.read(w)(view.page(_,w,Logical.Interval,None,Bounds.Production)).unsafeRunSync(),Page(Vector.empty,None))
    var next=h.read(w)(view.checkProducts(_,w,None,Bounds.Production)).unsafeRunSync(); var steps=1
    while(next.nonEmpty) { next=h.read(w)(view.checkProducts(_,w,next,Bounds.Production)).unsafeRunSync(); steps+=1; assert(steps<=128) }
    h.db.writing(v=>v.put(GenRow.row(h.g.copy(version=None,pieces=3))))
    val error=intercept[TransferFailure](h.snap(h.witness)); assertEquals((error.code,error.kind),(Refusal.InvalidDensity,Some(Logical.Generation)))
  }}
  test("a still-pointed retired pin is not a frozen generation head, even though a live root can replace it") { ClickHouseFixture { f =>
    val h = new Scene(f)
    store(h.db).retire(h.g.id)
    val pinned = chronicle.api.ContentView(h.g.revision,Some(h.g.id))
    assertEquals(code(h.db.pageChunks("a",h.s.id,0,10,Some(pinned)))._1,"indexed-view-retired")
    val k = ClickHouseTransferPublicationCoreValues.generationKey(h.s.id,h.g.id)
    val failure = intercept[TransferFailure](h.snap(h.witness))
    val expected = (Refusal.ManifestMismatch,Some(Logical.Generation),Some(rangeOf(k)))
    assertEquals((failure.code,failure.kind,failure.range),expected)
    val src: Record.Source = Record.Source(h.s.id,h.s.owner,h.s.key,h.s.head,Some(h.g.id),false)
    val retired: Record.Generation = Record.Generation(GenerationId(h.s.id,h.g.id),h.g.revision,h.g.profile,h.g.formatLabel,h.g.passages,true,
      h.g.publishingRun,Some(Lineage(h.g.lineage,h.g.version.get,None,None,None,h.g.pieces)))
    val frozen = new ClickHouseTransferKindSeam.FrozenRecord {
      val source = new chronicle.storage.transfer.ExportView {
        val witness: ExportWitness = ExportWitness.Source(h.r.frozen)
        def validateClosure: IO[Unit] = IO.unit
        def requireUnchanged: IO[Unit] = IO.unit
        def page(kind: Logical, after: Option[Cursor]): IO[Page] = IO.raiseError(new AssertionError)
        def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO.raiseError(new AssertionError)
      }
      def block(field: ValueField, offset: Long): IO[Record.ValueBlock] = IO.raiseError(new AssertionError)
    }
    val admitted = Core.admitGeneration(retired,frozen,None,None,Engines.Units,16L*BlockBytes,Bounds.Production).unsafeRunSync()
    val census = Core.frozenCensus(Placement.Store,h.limits); census.source(src)
    val errors = Vector(intercept[TransferFailure](Core.publishedPointer(src,Some(admitted))),intercept[TransferFailure](census.generation(admitted)))
    errors.foreach(e => assertEquals((e.code,e.kind,e.range),expected))
  }}
  for (tombstone <- Vector(false,true)) test(s"native census rejects an unpointed generation outside its source authority (tombstone=$tombstone)") { ClickHouseFixture { f =>
    val h = new Scene(f); val id = UUID.randomUUID()
    val src = if (tombstone) h.s.copy(id=UUID.randomUUID(),published=None,tombstone=true) else h.s
    val extra = h.g.copy(source=src.id,id=id,revision=if (tombstone) src.head else src.head+1,lineage=id,version=None,
      parent=None,cut=None,passages=0,pieces=0,publishingJob=None,publishingRun=None)
    h.db.writing { v => if (tombstone) v.put(SrcRow.row(src)); v.put(GenRow.row(extra)) }
    val k = ClickHouseTransferPublicationCoreValues.generationKey(src.id,id)
    val ex = intercept[TransferFailure](h.snap(h.witness))
    assertEquals((ex.code,ex.kind,ex.range),(Refusal.MissingLink,Some(Logical.Generation),Some(rangeOf(k))))
  }}
  for ((bad,reason) <- Vector("foreign duplicate id"->Refusal.Duplicate,"missing identity"->Refusal.MissingLink,"missing version"->Refusal.MissingLink,
    "missing lane"->Refusal.MissingLink,"extra version"->Refusal.MissingLink,"orphan lane"->Refusal.MissingLink,"pointed stage"->Refusal.MissingLink))
    test(s"reverse product census does not certify $bad even when there would be no record to page") { ClickHouseFixture { f =>
      val h=new Scene(f); val foreign=UUID.randomUUID()
      h.db.writing { v => bad match {
        case "foreign duplicate id" => v.put(GenRow.row(h.g.copy(source=foreign)))
        case "missing identity" => v.delete(Gen.name,GenRow.key(h.s.id,h.g.id))
        case "missing version" => v.delete(LVer.name,LVer.key(h.g.lineage,0))
        case "missing lane" => v.delete(LSeg.name,LSegRow.key(Segment(h.g.lineage,GenerationRows.Kind.Context,0,(0,0L),Points.Open,h.g.id,Segment.Open)))
        case "extra version" => v.put(LVerRow.row(StoredVersion(h.g.lineage,1,foreign,None,None)))
        case "orphan lane" => v.put(LSegRow.row(Segment(foreign,GenerationRows.Kind.Context,0,(0,0L),Points.Open,foreign,Segment.Open)))
        case "pointed stage" => v.put(GenRow.row(h.g.copy(published=false,version=None)))
        case _ => fail("unknown corruption")
      }}
      assertEquals(intercept[TransferFailure](h.snap(h.witness)).code,reason)
    }}
}
