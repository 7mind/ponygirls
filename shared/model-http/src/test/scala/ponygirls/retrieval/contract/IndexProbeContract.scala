package ponygirls.retrieval.contract

import cats.effect.unsafe.implicits.global
import ponygirls.auth.{IndexingChoice,IndexingPolicy}
import ponygirls.retrieval.*
import java.time.Instant
import scala.concurrent.duration.*

/** The shared index's probe: the state of an index for the models' readings ([[IndexState]]), as each store's own
  * call tells it (`MemoryRetrieval.indexState` states the numbers). Stated once, against the index through its port
  * and the probe beside it, and run on every store by a class in the module of its adapter.
  *
  * A state is written as its four numbers in [[IndexState]]'s order: sources, embedded, pending, failed.
  *
  * '''The property a probe is held to that a case makes through [[Probed.told]]''': `sources − embedded` is the `pending` of
  * a semantic query under the probe's profile, asked at the probe's instant by a reader who may see every source.
  * The port has no reader of every source: what stands for one is a query of the principal that is in the audience
  * of every source of the cases, archived sources included and without a filter. A probe that a case makes
  * directly is not held to it: the empty index's, and those of the case that a probe writes nothing.
  *
  * '''Instants.''' Every instant a case gives to a claim, a failure or a probe is the fixture's clock's; none is the
  * wall clock's. A lease is no instant of a case: each store counts it on its own clock, thirty seconds here, and
  * a case's lines after a claim are taken to run within them. */
abstract class IndexProbeContract extends BackendSuite {
  import ControlledFixtures.*
  /** Another profile of the same dimensions: what a restart with another embedding space gives an index. */
  private val other=RetrievalProfile(EmbeddingSpace("controlled-fixture","another-v1",3,false,"","","cosine"),"controlled-metadata-v1")
  protected val policy=IndexingPolicy(defaultEnabled=true,allowOptIn=true,allowOptOut=true)
  /** The instant a case's clock begins at: that of the fixtures' queries. */
  private val At=Instant.parse("2100-01-01T00:00:00Z")
  /** What a case lets the probe's statement last: no case of this suite comes near it, and it is within what every
    * store lets a statement of its own run (ClickHouse's engine: twenty seconds). */
  private val Deadline=15.seconds
  private val Lease=30
  protected def text(id: String): SourceProjection = source(id,s"alpha $id",Set("reader"))
  private def expiring(id: String,at: Instant): SourceProjection = text(id).copy(expiresAt=Some(EpochSeconds.fromInstant(at)))
  protected def state(sources: Long,embedded: Long,pending: Long,failed: Long): IndexState = IndexState(sources,embedded,pending,failed)
  private val nothing=state(0,0,0,0)

  /** An index of a fixture's namespace under a profile, account-controlled or not, with its probe on a clock that the
    * case moves. */
  protected final class Probed(val f: IndexFixture,val of: Option[RetrievalProfile],controlled: Option[IndexingPolicy]) {
    def this(f: IndexFixture,controlled: Option[IndexingPolicy]) = this(f,f.profile,controlled)
    val clock=new ManualClock(At)
    val index: IndexUnderTest = f.open(of,f.candidatesPerLeg,controlled)
    val probe: IndexProbe = f.probe(of,controlled,clock.now,Deadline)
    def now: Instant = clock.now.unsafeRunSync()
    /** An owner of this namespace alone: the stores keep the accounts' preferences beside every namespace. */
    def owner(name: String): String = s"${f.namespace}/$name"
    def owned(id: String,owners: String*): SourceProjection = text(id).copy(owners=owners.map(owner).toSet)
    def choose(name: String,choice: IndexingChoice): Unit = f.backend.choose(policy,owner(name),choice)
    /** A semantic query at the clock's instant whose scope holds every source of the cases, archived ones too. */
    def pending(): Long = index.search(query(RetrievalMode.Semantic).copy(includeArchived=true,now=EpochSeconds.fromInstant(now))).pending
    /** What the probe tells now: always numbers, each within its bounds, the last three adding up to the first, and
      * between the first two what a semantic query of every source counts as pending at the same instant. */
    def told(): IndexState = {
      val told=probe.state.unsafeRunSync().getOrElse(fail("a store's probe answered no state"))
      assert(told.wellFormed,told)
      assertEquals(told.embedded+told.failed+told.pending,told.sources,told)
      assertEquals(pending(),told.sources-told.embedded,s"the pending of a semantic query beside $told")
      told
    }
    /** The job that is due at the clock's instant, claimed. */
    def due(): Option[WorkClaim] = index.unit(_.claim(Lease,now))
    def claim(): WorkClaim = due().getOrElse(fail("no job is due"))
    /** The claim returned by a failed attempt at the clock's instant: when it may be claimed again. */
    def returned(claim: WorkClaim): Instant = index.unit(_.fail(claim,now)).getOrElse(fail("the claim was not current"))
    def embed(claim: WorkClaim): Unit = index.unit { unit => unit.accept(claim,0,List.fill(claim.chunks.size)(vector)); unit.publish(claim); () }
    /** Every job that is due at the clock's instant, embedded and published. */
    def embedAll(): Unit = Iterator.continually(due()).takeWhile(_.nonEmpty).flatten.foreach(embed)
  }
  protected def probed(controlled: Option[IndexingPolicy]=None): Probed = new Probed(fixture(),controlled)

  test("IP: an index that holds nothing has a state of four zeros, and a probe answers a state, never none; an index without a profile has no probe, which is config") {
    val p=probed()
    assertEquals(p.probe.state.unsafeRunSync(),Some(nothing))
    val unprofiled=fixture(None)
    assertEquals(refusal(intercept[RetrievalError](unprofiled.probe(None,None,p.clock.now,Deadline))),"config")
    assertEquals(refusal(intercept[RetrievalError](unprofiled.probe(None,Some(policy),p.clock.now,Deadline))),"config")
  }
  test("IP: a source that is not eligible is in no number: one projected so, and one that was removed after it was embedded") {
    val p=probed()
    p.index.put(text("ineligible").copy(eligible=false))
    assertEquals(p.told(),nothing)
    p.index.put(text("removed")); p.embedAll()
    assertEquals(p.told(),state(1,1,0,0))
    p.index.remove("removed")
    assertEquals(p.told(),nothing)
  }
  test("IP: a source that was projected for another profile is a source of this one, and pending under it: it has no job under this profile to fail; projected again it is pending under the other in turn") {
    val f=fixture()
    val (mine,theirs)=(new Probed(f,None),new Probed(f,Some(other),None))
    theirs.index.put(text("elsewhere"))
    assertEquals((mine.told(),theirs.told()),(state(1,0,1,0),state(1,0,1,0)))
    // Returned by a failed attempt under the other profile: failed there, and still pending here.
    theirs.returned(theirs.claim())
    assertEquals((mine.told(),theirs.told()),(state(1,0,1,0),state(1,0,0,1)))
    mine.index.put(text("elsewhere"))
    assertEquals((mine.told(),theirs.told()),(state(1,0,1,0),state(1,0,1,0)))
    mine.returned(mine.claim())
    assertEquals((mine.told(),theirs.told()),(state(1,0,0,1),state(1,0,1,0)))
  }
  test("IP: a source whose head is published under the profile is embedded; an archived one is a source like any other") {
    val p=probed()
    p.index.put(text("embedded")); p.index.put(text("archived").copy(archived=true))
    assertEquals(p.told(),state(2,0,2,0))
    p.embedAll()
    assertEquals(p.told(),state(2,2,0,0))
  }
  test("IP: a source that is published under the profile at an earlier version, its head not yet, is pending; published again it is embedded") {
    val p=probed()
    p.index.put(text("behind")); p.embedAll()
    assertEquals(p.told(),state(1,1,0,0))
    p.index.put(text("behind").copy(version="version-2",chunks=List(InputChunk("first","alpha behind, written again",provenance))))
    assertEquals(p.told(),state(1,0,1,0))
    p.embedAll()
    assertEquals(p.told(),state(1,1,0,0))
  }
  test("IP: a source that is published under another profile at its head's version is embedded under that one whatever it targets, and pending under this one; published under this one it is embedded here and pending there") {
    val f=fixture()
    val (mine,theirs)=(new Probed(f,None),new Probed(f,Some(other),None))
    theirs.index.put(text("moved")); theirs.embedAll()
    assertEquals((mine.told(),theirs.told()),(state(1,0,1,0),state(1,1,0,0)))
    // Projected again for this profile, the same version: it targets this one, and what the other published stands.
    mine.index.put(text("moved"))
    assertEquals((mine.told(),theirs.told()),(state(1,0,1,0),state(1,1,0,0)))
    mine.embedAll()
    assertEquals((mine.told(),theirs.told()),(state(1,1,0,0),state(1,0,1,0)))
  }
  test("IP: by its job a source that is not embedded is pending or failed: queued without an attempt and running it is pending, returned by a failed attempt it is failed until it is claimed again, and embedded once published") {
    val p=probed()
    p.index.put(text("worked"))
    assertEquals(p.told(),state(1,0,1,0))
    val first=p.claim()
    assertEquals((first.attempt,p.told()),(1,state(1,0,1,0)))
    val retry=p.returned(first)
    assertEquals((p.due(),p.told()),(None,state(1,0,0,1)))
    // The retry's time has come: the job is claimed again, and a running job is pending whatever came before it.
    p.clock.advance((retry.toEpochMilli-p.now.toEpochMilli).millis)
    val second=p.claim()
    assertEquals((second.attempt,p.told()),(2,state(1,0,1,0)))
    p.embed(second)
    assertEquals(p.told(),state(1,1,0,0))
  }
  test("IP: each source is counted by itself: one in each class of a job beside an embedded one, and two namespaces of one store do not mix; when the time of its retry has come, the returned job is claimed again and its source is pending") {
    val p=probed()
    val beside=new Probed(p.f.beside(Some(profile)),None)
    p.index.put(text("embedded")); p.embedAll()
    // Of the three that follow, one is claimed and returned by a failed attempt, one is claimed and runs, one stays queued.
    List("one","two","three").foreach(id => p.index.put(text(id)))
    val failed=p.claim()
    val retry=p.returned(failed)
    // At the same instant the returned job is not due: the next claim is another source's.
    val running=p.claim()
    assert(running.sourceId!=failed.sourceId)
    List("x","y","z").foreach(id => beside.index.put(text(id)))
    assertEquals((p.told(),beside.told()),(state(4,1,2,1),state(3,0,3,0)))
    beside.embedAll()
    assertEquals((p.told(),beside.told()),(state(4,1,2,1),state(3,3,0,0)))
    // Two seconds on, the returned job is due again; claimed, it runs, and nothing is failed.
    assertEquals(retry,p.now.plusSeconds(2))
    p.clock.advance(2.seconds)
    val claimed=List(p.claim(),p.claim()).map(_.sourceId).toSet
    assert(claimed(failed.sourceId) && !claimed(running.sourceId),claimed)
    assertEquals(p.told(),state(4,1,3,0))
  }
  test("IP: a source that has expired at the probe's instant is in no number, compared exactly: one that expires at that instant is expired, one that expires a microsecond later is a source") {
    val p=probed()
    p.index.put(expiring("expired",At.minusSeconds(1)))
    p.index.put(expiring("at-the-instant",At))
    assertEquals(p.told(),nothing)
    p.index.put(expiring("a-microsecond-later",At.plusNanos(1000)))
    assertEquals(p.told(),state(1,0,1,0))
  }
  test("IP: a probe reads the state of its instant: a source that expires between two probes is in the first and not in the second, embedded or not") {
    val p=probed()
    p.index.put(expiring("embedded-then-expired",At.plusSeconds(30))); p.embedAll()
    p.index.put(expiring("pending-then-expired",At.plusSeconds(30)))
    p.index.put(text("kept"))
    assertEquals(p.told(),state(3,1,2,0))
    p.clock.advance(29.seconds)
    assertEquals(p.told(),state(3,1,2,0))
    p.clock.advance(1.second)
    assertEquals(p.told(),state(1,0,1,0))
  }
  test("IP: a probe reads the state of its moment: what is published between two probes is pending in the first and embedded in the second, and the first answer is not kept") {
    val p=probed()
    List("one","two").foreach(id => p.index.put(text(id)))
    assertEquals(p.told(),state(2,0,2,0))
    p.embed(p.claim())
    assertEquals(p.told(),state(2,1,1,0))
    p.embedAll()
    assertEquals((p.told(),p.told()),(state(2,2,0,0),state(2,2,0,0)))
  }
  test("IP: in an account-controlled index a source whose owner's indexing is off is in no number, embedded or not, and is a source again when it is on; of several owners each decides; in an index without account control owners decide nothing") {
    val f=fixture()
    val (p,uncontrolled)=(new Probed(f,Some(policy)),new Probed(f,None))
    p.index.put(p.owned("embedded","first")); p.embedAll()
    p.index.put(p.owned("pending","first"))
    p.index.put(p.owned("shared","first","second"))
    p.index.put(p.owned("theirs","second"))
    assertEquals(p.told(),state(4,1,3,0))
    p.choose("first",IndexingChoice.Disable)
    assertEquals((p.told(),uncontrolled.told()),(state(1,0,1,0),state(4,1,3,0)))
    p.choose("second",IndexingChoice.Disable)
    assertEquals(p.told(),nothing)
    p.choose("first",IndexingChoice.Enable)
    assertEquals(p.told(),state(2,1,1,0))
    p.choose("second",IndexingChoice.Enable)
    assertEquals(p.told(),state(4,1,3,0))
  }
  test("IP: where accounts are off unless they choose, a source is one only once each of its owners chose; a source without an owner is none in an account-controlled index") {
    val optIn=IndexingPolicy(defaultEnabled=false,allowOptIn=true,allowOptOut=true)
    val p=new Probed(fixture(),Some(optIn))
    p.index.put(p.owned("chosen","first")); p.index.put(text("unowned"))
    assertEquals(p.told(),nothing)
    p.f.backend.choose(optIn,p.owner("first"),IndexingChoice.Enable)
    assertEquals(p.told(),state(1,0,1,0))
  }
  test("IP: a head whose publication names no owner (published before the index was account-controlled) is not embedded there: its job is complete and it is pending until the publication is attributed") {
    val f=fixture()
    val (uncontrolled,p)=(new Probed(f,None),new Probed(f,Some(policy)))
    uncontrolled.index.put(text("legacy")); uncontrolled.embedAll()
    assertEquals((uncontrolled.told(),p.told()),(state(1,1,0,0),nothing))
    // The head gets its owner; the publication, of the same version, still names none, and no job is due.
    p.index.put(p.owned("legacy","first"))
    assertEquals(p.due(),None)
    assertEquals(p.told(),state(1,0,1,0))
    p.index.unit(_.backfillPublishedOwners("legacy")(_ => Set(p.owner("first"))))
    assertEquals(p.told(),state(1,1,0,0))
  }
  test("IP: a publication is read by its own owners: where the head's owners allow and the publication's own owner refuses, the source is one and is not embedded; when that owner allows, it is") {
    val f=fixture()
    val (uncontrolled,p)=(new Probed(f,None),new Probed(f,Some(policy)))
    uncontrolled.index.put(text("attributed")); uncontrolled.embedAll()
    // The head is the first owner's; the publication of the same version is attributed to the second.
    p.index.put(p.owned("attributed","first"))
    p.index.unit(_.backfillPublishedOwners("attributed")(_ => Set(p.owner("second"))))
    assertEquals(p.told(),state(1,1,0,0))
    p.choose("second",IndexingChoice.Disable)
    assertEquals(p.told(),state(1,0,1,0))
    p.choose("second",IndexingChoice.Enable)
    assertEquals(p.told(),state(1,1,0,0))
  }
  test("IP: a namespace of every class at once, with account control and without: the probe counts each source once, and a semantic query of every source counts as pending what the probe leaves between sources and embedded") {
    List(None,Some(policy)).foreach { controlled =>
      val f=fixture()
      val (p,theirs)=(new Probed(f,controlled),new Probed(f,Some(other),controlled))
      p.index.put(p.owned("a","first")); p.embedAll()
      List("b","c","d","e").foreach(id => p.index.put(p.owned(id,"first")))
      p.index.put(p.owned("f-archived","first").copy(archived=true))
      p.index.put(p.owned("g-off","second"))
      p.index.put(p.owned("h-expired","first").copy(expiresAt=Some(EpochSeconds.fromInstant(At))))
      p.index.put(p.owned("i-ineligible","first").copy(eligible=false))
      theirs.index.put(p.owned("j-for-another-profile","first"))
      p.choose("second",IndexingChoice.Disable)
      val before=p.told()
      // One more is embedded; the first falls behind its publication; of the rest one is returned by a failed attempt and one runs.
      p.embed(p.claim())
      p.index.put(p.owned("a","first").copy(version="version-2",chunks=List(InputChunk("first","alpha a, written again",provenance))))
      p.returned(p.claim())
      p.claim()
      val after=p.told()
      // With account control the source of the account that is off is none; without it, it is one more.
      val more=if(controlled.isEmpty) 1L else 0L
      assertEquals((before,after),(state(7+more,1,6+more,0),state(7+more,1,5+more,1)),controlled.toString)
    }
  }
  test("IP: a probe writes nothing: what the store holds of the namespace is the same after probes as before them, and a claim taken before them is current after them") {
    val p=new Probed(fixture(),Some(policy))
    List("a","b","c","d").foreach(id => p.index.put(p.owned(id,"first")))
    p.index.put(p.owned("off","second")); p.choose("second",IndexingChoice.Disable)
    p.embed(p.claim())
    p.returned(p.claim())
    val running=p.claim()
    // Put after the claims, so that it is none of the three claimed: it waits, and expires between the probes.
    p.index.put(p.owned("expiring","first").copy(expiresAt=Some(EpochSeconds.fromInstant(At.plusSeconds(30)))))
    val before=p.f.held
    val told=(1 to 3).map(_ => p.probe.state.unsafeRunSync())
    p.clock.advance(1.minute)
    val later=p.probe.state.unsafeRunSync()
    assertEquals((told.toList,later),(List.fill(3)(Some(state(5,1,3,1))),Some(state(4,1,2,1))))
    assertEquals(p.f.held,before)
    p.index.read(_.requireCurrent(running))
  }
}
/** The probe's contract on the in-memory index, and what only that store has of it: a namespace of some thousands
  * of sources. */
class MemoryIndexProbeContract extends IndexProbeContract with OnMemory {
  test("IP: a namespace of some thousands of sources is told in one pass: five thousand queued sources, one of them returned by a failed attempt") {
    val p=probed()
    val Sources=5000
    p.index.unit(_.putAll((1 to Sources).map(n => text(f"source-$n%05d"))))
    p.returned(p.claim())
    assertEquals(p.told(),state(Sources,0,Sources-1,1))
  }
}
