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
  * A state is written as its four numbers in [[IndexState]]'s order: sources, embedded, pending, failed. */
abstract class IndexProbeContract extends BackendSuite {
  import ControlledFixtures.*
  /** Another profile of the same dimensions: what a restart with another embedding space gives an index. */
  private val other=RetrievalProfile(EmbeddingSpace("controlled-fixture","another-v1",3,false,"","","cosine"),"controlled-metadata-v1")
  private val policy=IndexingPolicy(defaultEnabled=true,allowOptIn=true,allowOptOut=true)
  /** The instant of a case's first probe: that of the fixtures' queries, far after every instant a claim is made at. */
  private val At=Instant.parse("2100-01-01T00:00:00Z")
  /** What a case lets the probe's statement last: no case of this suite comes near it, and it is within what every
    * store lets a statement of its own run (ClickHouse's engine: twenty seconds). */
  private val Deadline=15.seconds
  private val Lease=30
  private def text(id: String): SourceProjection = source(id,s"alpha $id",Set("reader"))
  private def expiring(id: String,at: Instant): SourceProjection = text(id).copy(expiresAt=Some(EpochSeconds.fromInstant(at)))
  private def state(sources: Long,embedded: Long,pending: Long,failed: Long): IndexState = IndexState(sources,embedded,pending,failed)
  private val nothing=state(0,0,0,0)

  /** An index of a fixture's namespace under a profile, account-controlled or not, with its probe on a clock that the
    * case moves. */
  private final class Probed(val f: IndexFixture,val of: Option[RetrievalProfile],controlled: Option[IndexingPolicy]) {
    def this(f: IndexFixture,controlled: Option[IndexingPolicy]) = this(f,f.profile,controlled)
    val clock=new ManualClock(At)
    val index: IndexUnderTest = f.open(of,f.candidatesPerLeg,controlled)
    val probe: IndexProbe = f.probe(of,controlled,clock.now,Deadline)
    /** An owner of this namespace alone: the stores keep the accounts' preferences beside every namespace. */
    def owner(name: String): String = s"${f.namespace}/$name"
    def owned(id: String,owners: String*): SourceProjection = text(id).copy(owners=owners.map(owner).toSet)
    def choose(name: String,choice: IndexingChoice): Unit = f.backend.choose(policy,owner(name),choice)
    /** What the probe tells now: always numbers, each within its bounds, the last three adding up to the first. */
    def told(): IndexState = {
      val told=probe.state.unsafeRunSync().getOrElse(fail("a store's probe answered no state"))
      assert(told.wellFormed,told)
      assertEquals(told.embedded+told.failed+told.pending,told.sources,told)
      told
    }
    def claim(now: Instant): WorkClaim = index.unit(_.claim(Lease,now)).getOrElse(fail("no job is due"))
    def embed(claim: WorkClaim): Unit = index.unit { unit => unit.accept(claim,0,List.fill(claim.chunks.size)(vector)); unit.publish(claim); () }
    /** A semantic query at the probe's instant whose scope holds every source of the cases, archived ones too. */
    def pending(): Long = index.search(query(RetrievalMode.Semantic).copy(includeArchived=true,now=EpochSeconds.fromInstant(clock.now.unsafeRunSync()))).pending
  }
  private def probed(controlled: Option[IndexingPolicy]=None): Probed = new Probed(fixture(),controlled)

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
    p.index.put(text("removed")); p.index.publishAll()
    assertEquals(p.told(),state(1,1,0,0))
    p.index.remove("removed")
    assertEquals(p.told(),nothing)
  }
  test("IP: a source that targets another profile is in no number of this profile's probe, and in the other's; projected again under this one it is this one's") {
    val f=fixture()
    val (mine,theirs)=(new Probed(f,None),new Probed(f,Some(other),None))
    theirs.index.put(text("elsewhere"))
    assertEquals((mine.told(),theirs.told()),(nothing,state(1,0,1,0)))
    mine.index.put(text("elsewhere"))
    assertEquals((mine.told(),theirs.told()),(state(1,0,1,0),nothing))
  }
  test("IP: a source whose head is published under the profile is embedded; an archived one is a source like any other") {
    val p=probed()
    p.index.put(text("embedded")); p.index.put(text("archived").copy(archived=true))
    assertEquals(p.told(),state(2,0,2,0))
    p.index.publishAll()
    assertEquals(p.told(),state(2,2,0,0))
  }
  test("IP: a source that is published under the profile at an earlier version, its head not yet, is pending; published again it is embedded") {
    val p=probed()
    p.index.put(text("behind")); p.index.publishAll()
    assertEquals(p.told(),state(1,1,0,0))
    p.index.put(text("behind").copy(version="version-2",chunks=List(InputChunk("first","alpha behind, written again",provenance))))
    assertEquals(p.told(),state(1,0,1,0))
    p.index.publishAll()
    assertEquals(p.told(),state(1,1,0,0))
  }
  test("IP: a source that is published under another profile and targets this one is pending under this one, and no source under the other") {
    val f=fixture()
    val (mine,theirs)=(new Probed(f,None),new Probed(f,Some(other),None))
    theirs.index.put(text("moved")); theirs.index.publishAll()
    assertEquals((mine.told(),theirs.told()),(nothing,state(1,1,0,0)))
    mine.index.put(text("moved"))
    assertEquals((mine.told(),theirs.told()),(state(1,0,1,0),nothing))
    mine.index.publishAll()
    assertEquals((mine.told(),theirs.told()),(state(1,1,0,0),nothing))
  }
  test("IP: by its job a source that is not embedded is pending or failed: queued without an attempt and running it is pending, returned by a failed attempt it is failed until it is claimed again, and embedded once published") {
    val p=probed()
    p.index.put(text("worked"))
    assertEquals(p.told(),state(1,0,1,0))
    val first=p.claim(Instant.now())
    assertEquals((first.attempt,p.told()),(1,state(1,0,1,0)))
    val retry=p.index.unit(_.fail(first,Instant.now())).getOrElse(fail("the claim was not current"))
    assertEquals(p.told(),state(1,0,0,1))
    // The retry's time has come: the job is claimed again, and a running job is pending whatever came before it.
    val second=p.claim(retry)
    assertEquals((second.attempt,p.told()),(2,state(1,0,1,0)))
    p.embed(second)
    assertEquals(p.told(),state(1,1,0,0))
  }
  test("IP: each source is counted by itself: one in each class of a job beside an embedded one, and two namespaces of one store do not mix") {
    val p=probed()
    val beside=new Probed(p.f.beside(Some(profile)),None)
    p.index.put(text("embedded")); p.index.publishAll()
    // Of the three that follow, one is claimed and returned by a failed attempt, one is claimed and runs, one stays queued.
    List("one","two","three").foreach(id => p.index.put(text(id)))
    val failed=p.claim(Instant.now())
    p.index.unit(_.fail(failed,Instant.now()))
    val running=p.claim(Instant.now())
    assert(running.sourceId!=failed.sourceId)
    List("x","y","z").foreach(id => beside.index.put(text(id)))
    assertEquals((p.told(),beside.told()),(state(4,1,2,1),state(3,0,3,0)))
    beside.index.publishAll()
    assertEquals((p.told(),beside.told()),(state(4,1,2,1),state(3,3,0,0)))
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
    p.index.put(expiring("embedded-then-expired",At.plusSeconds(30))); p.index.publishAll()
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
    p.embed(p.claim(Instant.now()))
    assertEquals(p.told(),state(2,1,1,0))
    p.index.publishAll()
    assertEquals((p.told(),p.told()),(state(2,2,0,0),state(2,2,0,0)))
  }
  test("IP: in an account-controlled index a source whose owner's indexing is off is in no number, embedded or not, and is a source again when it is on; of several owners each decides; in an index without account control owners decide nothing") {
    val f=fixture()
    val (p,uncontrolled)=(new Probed(f,Some(policy)),new Probed(f,None))
    p.index.put(p.owned("embedded","first")); p.index.publishAll()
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
    uncontrolled.index.put(text("legacy")); uncontrolled.index.publishAll()
    assertEquals((uncontrolled.told(),p.told()),(state(1,1,0,0),nothing))
    // The head gets its owner; the publication, of the same version, still names none, and no job is due.
    p.index.put(p.owned("legacy","first"))
    assertEquals(p.index.unit(_.claim(Lease,Instant.now())),None)
    assertEquals(p.told(),state(1,0,1,0))
    p.index.unit(_.backfillPublishedOwners("legacy")(_ => Set(p.owner("first"))))
    assertEquals(p.told(),state(1,1,0,0))
  }
  test("IP: the probe and a semantic query read a publication alike: where every source targets the profile, a query whose scope holds them all counts as pending what the probe leaves between sources and embedded, with account control and without") {
    List(None,Some(policy)).foreach { controlled =>
      val p=new Probed(fixture(),controlled)
      def checked(): IndexState = { val told=p.told(); assertEquals(p.pending(),told.sources-told.embedded,controlled.toString); told }
      p.index.put(p.owned("a","first")); p.index.publishAll()
      List("b","c","d","e").foreach(id => p.index.put(p.owned(id,"first")))
      p.index.put(p.owned("f-archived","first").copy(archived=true))
      p.index.put(p.owned("g-off","second"))
      p.index.put(p.owned("h-expired","first").copy(expiresAt=Some(EpochSeconds.fromInstant(At))))
      p.index.put(p.owned("i-ineligible","first").copy(eligible=false))
      p.choose("second",IndexingChoice.Disable)
      val before=checked()
      // One more is embedded; the first falls behind its publication; of the rest one is returned by a failed attempt and one runs.
      p.embed(p.claim(Instant.now()))
      p.index.put(p.owned("a","first").copy(version="version-2",chunks=List(InputChunk("first","alpha a, written again",provenance))))
      val failed=p.claim(Instant.now())
      p.index.unit(_.fail(failed,Instant.now()))
      p.claim(Instant.now())
      val after=checked()
      // With account control the source of the account that is off is none; without it, it is one more.
      val more=if(controlled.isEmpty) 1L else 0L
      assertEquals((before,after),(state(6+more,1,5+more,0),state(6+more,1,4+more,1)),controlled.toString)
    }
  }
  test("IP: a probe writes nothing: what the store holds of the namespace is the same after probes as before them, and a claim taken before them is current after them") {
    val p=new Probed(fixture(),Some(policy))
    List("a","b","c","d").foreach(id => p.index.put(p.owned(id,"first")))
    p.index.put(p.owned("off","second")); p.choose("second",IndexingChoice.Disable)
    p.embed(p.claim(Instant.now()))
    val failed=p.claim(Instant.now())
    p.index.unit(_.fail(failed,Instant.now()))
    val running=p.claim(Instant.now())
    // Put after the claims, so that it is none of the three claimed: it waits, and expires between the probes.
    p.index.put(p.owned("expiring","first").copy(expiresAt=Some(EpochSeconds.fromInstant(At.plusSeconds(30)))))
    val before=p.f.held
    val told=(1 to 3).map(_ => p.told())
    p.clock.advance(1.minute)
    val later=p.told()
    assertEquals((told.toList,later),(List.fill(3)(state(5,1,3,1)),state(4,1,2,1)))
    assertEquals(p.f.held,before)
    p.index.read(_.requireCurrent(running))
  }
}
/** The probe's contract on the in-memory index. */
class MemoryIndexProbeContract extends IndexProbeContract with OnMemory
