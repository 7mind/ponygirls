package ponygirls.retrieval.contract

import ponygirls.retrieval.*
import java.time.Instant
import scala.concurrent.duration.*

/** Projection, claims, fences and publication, stated against the port and run on every implementation. */
abstract class PublicationFenceTest extends BackendSuite {
  import ControlledFixtures.*
  claimCase("Effectual-GoodCommunication: projection and durable job roll back with authoritative mutation") {
    val f=fixture()
    intercept[IllegalStateException] { f.index.unit { u => u.put(source("rolled-back","alpha",Set("reader"))); throw new IllegalStateException("controlled rollback") } }
    assertEquals(f.index.claim(),None)
    assertEquals(f.index.search(query(RetrievalMode.Lexical)).total,0L)
  }
  claimCase("Blackbox-GoodCommunication: incomplete publication cannot expose partial vectors; accepted batch retry immutable") {
    val f=fixture(); val s=source("one","alpha",Set("reader")).copy(chunks=List(InputChunk("a","alpha a",provenance),InputChunk("b","alpha b",provenance)))
    f.index.put(s)
    val claim=f.index.claim().get
    f.index.unit(_.accept(claim,0,List(List(1.0,0.0,0.0))))
    assertEquals(f.index.unit(_.accepted(claim,0,1)),Some(List(List(1.0,0.0,0.0))))
    assertEquals(f.index.unit(_.accepted(claim,0,2)),None)
    assertEquals(intercept[RetrievalError](f.index.unit(_.publish(claim))).code,"incomplete-generation")
    assertEquals(intercept[RetrievalError](f.index.unit(_.accept(claim,0,List(List(0.0,1.0,0.0))))).code,"conflict")
    f.index.unit(_.accept(claim,1,List(List(0.0,1.0,0.0))))
    val generation=f.index.unit(_.publish(claim))
    assertEquals(f.index.unit(_.publish(claim)),generation)
    assertEquals(f.index.search(query(RetrievalMode.Semantic)).total,1L)
  }
  claimCase("Effectual-GoodCommunication: expired/reclaimed worker cannot overwrite and replacement reuses accepted batches") {
    val f=fixture(); f.index.put(source("one","alpha",Set("reader")))
    val old=f.index.claim().get
    f.index.unit(_.accept(old,0,List(List(1.0,0.0,0.0))))
    f.endLeases()
    val fresh=f.index.claim().get
    assert(fresh.fence>old.fence); assertEquals(fresh.run,old.run)
    assertEquals(intercept[RetrievalError](f.index.unit(_.publish(old))).code,"stale-claim")
    assertEquals(f.index.unit(_.accepted(fresh,0,1)),Some(List(List(1.0,0.0,0.0))))
    f.index.unit(_.publish(fresh)); assertEquals(f.index.search(query(RetrievalMode.Semantic)).total,1L)
  }
  claimCase("Blackbox-GoodCommunication: claim snapshot cannot relabel or substitute source versions/content") {
    val f=fixture(); f.index.put(source("one","alpha",Set("reader")))
    val claim=f.index.claim().get
    List(claim.copy(version="fabricated"),claim.copy(chunks=claim.chunks.map(_.copy(text="fabricated"))),claim.copy(run="fabricated")).foreach { forged =>
      assertEquals(intercept[RetrievalError](f.index.unit(_.accept(forged,0,List(List(1.0,0.0,0.0))))).code,"stale-claim")
    }
  }
  claimCase("Blackbox-GoodCommunication: delete/archive/expiry cannot be bypassed by a still-running old worker") {
    val f=fixture(); f.index.put(source("one","alpha",Set("reader")))
    val claim=f.index.claim().get
    f.index.remove("one")
    assertEquals(intercept[RetrievalError](f.index.unit(_.accept(claim,0,List(List(1.0,0.0,0.0))))).code,"stale-claim")
    assertEquals(f.index.search(query(RetrievalMode.Lexical)).total,0L)
    val archived=source("archive","alpha",Set("reader")).copy(archived=true,expiresAt=Some(EpochSeconds(BigDecimal(999))))
    f.index.put(archived); f.index.publishAll()
    assertEquals(f.index.search(query(RetrievalMode.Semantic)).total,0L)
    assertEquals(f.index.search(query(RetrievalMode.Semantic).copy(includeArchived=true)).total,0L)
  }
  test("Blackbox-GoodCommunication: model absence declares lexical-only; namespace never merges corpora") {
    val lexical=fixture(None); lexical.index.put(source("one","alpha",Set("reader")))
    assertEquals(lexical.index.search(query(RetrievalMode.Lexical)).total,1L)
    assertEquals(intercept[RetrievalError](lexical.index.search(query(RetrievalMode.Semantic))).code,"unavailable")
    val other=lexical.beside(Some(profile)); assertEquals(other.index.search(query(RetrievalMode.Lexical)).total,0L)
  }
  test("U1: unavailable reasons are closed and fixed: no profile is not-configured, a missing query vector is embedding-failed") {
    def reason(error: Throwable): (String,String,Option[UnavailableReason]) = error match {
      case e: RetrievalError => (e.code,e.detail,e.reason)
      case other => fail("expected a typed retrieval error, got "+other)
    }
    val notConfigured=("unavailable","semantic retrieval is not configured; lexical-only capability",Some(UnavailableReason.NotConfigured))
    val embeddingFailed=("unavailable","query embedding failed",Some(UnavailableReason.EmbeddingFailed))
    assertEquals(reason(intercept[RetrievalError](fixture(None).index.search(query(RetrievalMode.Hybrid)))),notConfigured)
    val f=fixture()
    assertEquals(reason(intercept[RetrievalError](f.index.unit(_.search(query(RetrievalMode.Semantic),None)))),embeddingFailed)
  }
  claimCase("Blackbox-GoodCommunication: incompatible profile rebuild retains publication but never mixes embedding spaces") {
    val f=fixture(); val s=source("one","alpha",Set("reader")); f.index.put(s); f.index.publishAll()
    val changed=profile.copy(space=profile.space.copy(revision="immutable-v2"))
    val replacement=f.open(Some(changed),f.candidatesPerLeg,None)
    replacement.put(s)
    assertEquals(f.index.search(query(RetrievalMode.Semantic)).hits.head.embeddingSpace,Some(profile.space.id))
    val rebuilding=replacement.unit(_.search(query(RetrievalMode.Semantic),Some(List(1.0,0.0,0.0))))
    assertEquals((rebuilding.hits,rebuilding.pending),(Nil,1L))
    val claim=replacement.claim().get
    replacement.unit(_.accept(claim,0,List(List(0.0,1.0,0.0))))
    replacement.unit(_.publish(claim))
    assertEquals(replacement.unit(_.search(query(RetrievalMode.Semantic),Some(List(0.0,1.0,0.0)))).hits.head.embeddingSpace,Some(changed.space.id))
  }
  claimCase("Blackbox-GoodCommunication: superseded source cannot overwrite current publication") {
    val f=fixture(); val s=source("one","alpha",Set("reader")); f.index.put(s)
    val stale=f.index.claim().get
    f.index.put(s.copy(version="version-2",chunks=s.chunks.map(_.copy(text="alpha newer"))))
    assertEquals(intercept[RetrievalError](f.index.unit(_.accept(stale,0,List(List(1.0,0.0,0.0))))).code,"stale-claim")
    f.index.publishAll(); assertEquals(f.index.search(query(RetrievalMode.Semantic)).hits.head.version,"version-2")
  }
  claimCase("Blackbox-GoodCommunication regression: remove then same-version restore creates executable durable replacement job") {
    val f=fixture(); val s=source("one","alpha",Set("reader")); f.index.put(s); f.index.publishAll()
    f.index.remove(s.id); f.index.put(s)
    val claim=f.index.claim()
    assert(claim.nonEmpty,"restored eligible source is stranded without an indexing job")
    f.index.unit(_.accept(claim.get,0,List(List(1.0,0.0,0.0))))
    f.index.unit(_.publish(claim.get))
    assertEquals(f.index.search(query(RetrievalMode.Semantic)).total,1L)
  }
  test("Blackbox-GoodCommunication regression: same vector space does not authorize old corpus-policy snippets") {
    val f=fixture(); val s=source("one","alpha removed-field",Set("reader")); f.index.put(s); f.index.publishAll()
    val restrictive=profile.copy(policy="controlled-restrictive-metadata-v2")
    val candidate=f.open(Some(restrictive),f.candidatesPerLeg,None)
    candidate.put(s.copy(version="policy-v2",chunks=List(InputChunk("approved","alpha approved",provenance))))
    // No implicit corpus compatibility: until approved rebuild, this profile serves nothing and declares the source pending.
    val page=candidate.unit(_.search(query(RetrievalMode.Semantic),Some(List(1.0,0.0,0.0))))
    assertEquals((page.hits,page.pending),(Nil,1L))
  }
  test("P1: semantic/hybrid serve published sources and declare in-scope unpublished ones as pending; lexical pending is 0") {
    val f=fixture()
    f.index.put(source("published","alpha",Set("reader"))); f.index.publishAll()
    f.index.put(source("unpublished","alpha",Set("reader")))
    f.index.put(source("other-principal","alpha",Set("other")))
    f.index.put(source("filtered-out","alpha",Set("reader")).copy(attributes=Vector(ProjectionAttribute(field,AttributeValue("excluded")))))
    val scoped=Vector(AttributeFilter.Equal(field,AttributeValue("controlled")))
    List(RetrievalMode.Semantic,RetrievalMode.Hybrid).foreach { mode =>
      val page=f.index.search(query(mode).copy(filters=scoped))
      assertEquals((page.hits.map(_.id),page.total,page.pending),(List("published"),1L,1L))
      assertEquals(f.index.search(query(mode)).pending,2L)
    }
    val lexical=f.index.search(query(RetrievalMode.Lexical).copy(filters=scoped))
    assertEquals((lexical.hits.map(_.id).toSet,lexical.pending),(Set("published","unpublished"),0L))
  }
  claimCase("R2: a failed attempt is claimable only after its back-off; delays double from 2 s and are capped at 5 min") {
    val f=fixture(); f.index.put(source("one","alpha",Set("reader")))
    val t0=Instant.parse("2030-01-01T00:00:00Z")
    val first=f.index.claim(30,t0).get
    assertEquals(f.index.unit(_.fail(first,t0)),Some(t0.plusSeconds(2)))
    assertEquals(f.index.claim(30,t0.plusMillis(1999)),None)
    val second=f.index.claim(30,t0.plusSeconds(2)).get
    assertEquals((second.jobId,second.attempt),(first.jobId,2))
    assertEquals(f.index.unit(_.fail(second,t0.plusSeconds(2))),Some(t0.plusSeconds(6)))
    assertEquals(f.index.claim(30,t0.plusMillis(5999)),None)
    assertEquals(List(1,2,8,9,Int.MaxValue).map(RetrievalUnit.retryDelay),List(2.seconds,4.seconds,256.seconds,5.minutes,5.minutes))
  }
  claimCase("Blackbox-GoodCommunication regression: expired sources are never claimed for a new model call") {
    val f=fixture()
    f.index.put(source("expired","alpha",Set("reader")).copy(expiresAt=Some(EpochSeconds(BigDecimal(1000)))))
    assertEquals(f.index.claim(),None)
  }
  claimCase("Blackbox-GoodCommunication regression: empty complete generation is idempotent under repeated same-version projection") {
    val f=fixture(); val empty=source("empty","",Set("reader")).copy(chunks=Nil)
    f.index.put(empty); f.index.publishAll(); f.index.put(empty)
    assertEquals(f.index.claim(),None)
    assertEquals(f.index.search(query(RetrievalMode.Semantic)).total,0L)
  }
  claimCase("Effectual-GoodCommunication regression: a crashed lease is reclaimed after expiry at any attempt count, never stranded or terminal") {
    val f=fixture(); f.index.put(source("one","alpha",Set("reader")))
    val claim=f.index.claim().get
    // Five claims whose worker never returns: each lease runs out and the next claim takes the same job.
    val fifth=(2 to 5).foldLeft(claim) { (held,attempt) =>
      f.endLeases()
      val next=f.index.claim().get
      assertEquals((next.jobId,next.attempt),(claim.jobId,attempt)); assert(next.fence>held.fence)
      next
    }
    f.endLeases()
    val reclaimed=f.index.claim().get
    assertEquals((reclaimed.jobId,reclaimed.attempt),(claim.jobId,6)); assert(reclaimed.fence>fifth.fence)
  }
}
