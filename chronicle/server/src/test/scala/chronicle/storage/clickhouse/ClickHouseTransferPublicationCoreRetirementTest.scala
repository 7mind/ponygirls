package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import java.util.UUID

final class ClickHouseTransferPublicationCoreRetirementTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ChronicleKinds.{Gen, LVer, LSeg, LTag, Batch, PurgeQ}
  for (rebuild <- Vector(false,true)) test(s"flat pin authorization and erasure with explicit rebuild=$rebuild") { ClickHouseFixture { f =>
    val db=started(f); val a=db.ingest("a",Fixtures.snapshot()); def claim()=db.claim(db.knownProfiles,ClaimScope.Owner("a"),300).get
    val c=claim(); assert(db.publishProblems(c,new SyntheticRows(c,2,2,config.embedding.dimensions)))
    val s=source(db,a.sessionId); val p=s.published.get; val pin=ContentView(p.revision,Some(p.generation))
    def held(v: ponygirls.clickhouse.ReadView) = v.get(Gen.name,GenRow.key(s.id,p.generation)).map(GenRow.value).get
    db.writing { v => v.put(GenRow.row(held(v).copy(version=None))); v.put(SrcRow.row(s.copy(published=Some(PublishedGeneration.Flat(p.generation,p.revision)))))
      v.delete(LVer.name,LVer.key(p.lineage,p.version)); Points.kinds.foreach(lane=>v.delete(LSeg.name,LSegRow.key(Segment(p.lineage,lane,p.version,(0,0L),Points.Open,p.generation,Segment.Open)))) }
    val shown=db.readSession("a",s.id,None); assertEquals(shown.chunks.size,4); assertEquals(shown.session.view,pin)
    assertEquals(code(db.pageChunks("missing-user",s.id,0,10,Some(pin)))._1,"not-found")
    store(db).indexing("a",false,1L); assertEquals(code(db.pageChunks("a",s.id,0,10,Some(pin)))._1,"indexed-view-disabled")
    store(db).indexing("a",true,2L); assertEquals(db.readSession("a",s.id,None),shown)
    if (rebuild) {
      val job=jobOf(db,c.jobId); db.writing(JobRows.put(_,job.copy(state=JobState.Queued,run=UUID.randomUUID(),fence=job.fence+1)))
      val next=claim(); assertEquals(db.publicationParent(next),None)
      val ref=MemberRef("a",UUID.randomUUID(),s.id)
      val member=CohortMember(ref,next.revision,next.profile,next.targetEpoch,next.jobId,next.runId,Some(p.generation),MemberWitness.empty,MemberWitness.empty)
      db.writing { v => v.put(CohortRequestRow.row(CohortRequest("a",ref.request,RequestFamily.Rebuild,next.profile,OwnerOperationRows.digest("selection"),1,0,v.stamp,0,0)))
        CohortRows.memberRows(member).foreach(v.put) }
      assert(db.publishProblems(next,new SyntheticRows(next,1,1,config.embedding.dimensions)))
      assert(!db.reading(held).retired)
      assertEquals(code(db.pageChunks("a",s.id,0,10,Some(pin)))._1,"indexed-view-retired")
      val ticket=db.reading(_.range(RetirementTicketRow.kind.page(s.id)(None,2)).map(RetirementTicketRow.value)).head
      var steps=0; var more=true
      // Only this loop writes to the fixture; the block read between steps leaves the slot count unchanged.
      var before=slots(f)
      while(more) {
        more=db.writing(RetirementCleanup.step(_,ticket,1))
        if(more) {
          val after=slots(f)
          assertEquals(after-before,1L)
          assert(block(f,before+1).getOrElse(Batch.name,Nil).size<=1)
          before=after
          steps+=1
        }
        assert(steps<64)
      }
      assert(db.reading(held).retired)
      assert(db.reading(_.range(Batch.page(p.generation)(None,1))).isEmpty)
    }
    assert(db.mutations.mutate("a")(_.purge(s.id)))
    assertEquals(code(db.pageChunks("a",s.id,0,10,Some(pin)))._1,"not-found")
    val reopened=f.storage(f.engine(),config,f.limits.copy(maintenanceRows=1)); reopened.maintenance.deletePurged.unsafeRunSync()
    reopened.reading { v => assert(v.range(Gen.page(s.id)(None,1)).isEmpty); assert(v.range(Batch.page(p.generation)(None,1)).isEmpty)
      assert(v.range(LSeg.page(p.generation)(None,1)).isEmpty); assert(v.range(LTag.page(p.generation)(None,1)).isEmpty); assert(v.get(PurgeQ.name,PurgeQ.key(s.id)).isEmpty) }
  }}
}
