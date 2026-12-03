package ponygirls.retrieval.contract

import ponygirls.auth.{IndexingChoice,IndexingPolicy}
import ponygirls.retrieval.*
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** Purge, stated against the port and run on every implementation. */
abstract class PurgeTest extends BackendSuite {
  import ControlledFixtures.*
  import IndexingChoice.*
  protected val policy: IndexingPolicy = IndexingPolicy(true,allowOptIn=true,allowOptOut=true)
  /** The same history for the source that is purged, a source beside it and a source of the same id in another namespace,
    * in account-controlled indexes: a publication, a newer head with an accepted batch, superseded before publication
    * by a head that an opted-out owner parks. */
  protected final class History(db: IndexFixture)(using Claiming) {
    private val owner=s"${db.namespace}/owner"
    private val elsewhere=db.beside(db.profile)
    val index: IndexUnderTest = db.open(db.profile,db.candidatesPerLeg,Some(policy))
    val other: IndexUnderTest = elsewhere.open(elsewhere.profile,elsewhere.candidatesPerLeg,Some(policy))
    private val subjects=List(index -> "purged",index -> "kept",other -> "purged")
    private def choice(value: IndexingChoice): Unit = db.backend.choose(policy,owner,value)
    private def projected(id: String,version: String,text: String): SourceProjection =
      source(id,text,Set("reader","writer")).copy(version=version,chunks=List(InputChunk("a",s"$text a",provenance),InputChunk("b",s"$text b",provenance)),owners=Set(owner))
    private def claimed(store: IndexUnderTest,id: String): WorkClaim = Iterator.continually(store.claim(120,Instant.now())).map(_.get).find(_.sourceId==id).get
    subjects.foreach { (store,id) =>
      store.put(projected(id,"version-1","alpha"))
      val first=claimed(store,id)
      store.unit { u => u.accept(first,0,List(vector,vector)); u.publish(first) }
      // A newer head with an accepted batch, superseded before publication.
      store.put(projected(id,"version-2","alpha newer"))
      val second=claimed(store,id)
      store.unit(_.accept(second,0,List(vector)))
    }
    // An opted-out owner parks the next head.
    choice(Disable)
    subjects.foreach((store,id) => store.put(projected(id,"version-3","alpha parked")))
    choice(Enable)
    /** What each index finds, mode by mode. */
    def found: List[(List[RetrievalHit],List[RetrievalHit])] = modes.map(mode => (index.search(query(mode)).hits,other.search(query(mode)).hits))
  }
  /** Nothing of the source is left for a query to see; an implementation with rows a case can read adds their absence. */
  protected def assertGone(f: IndexFixture,id: String): Unit = modes.foreach(mode => assert(!f.index.visible(query(mode),id),s"$mode $id"))

  claimCase("Effectual-GoodCommunication: purge of a source with a publication, a superseded job and a parked head leaves the source beside it and its namesake in another namespace as they were") {
    val history=new History(fixture())
    val before=history.found
    before.foreach((here,there) => assertEquals((here.map(_.id).toSet,there.map(_.id)),(Set("kept","purged"),List("purged"))))
    history.index.purge("purged")
    val after=history.found
    assertEquals(after,before.map((here,there) => (here.filter(_.id=="kept"),there)))
    // Idempotent; a source that never existed is a no-op.
    history.index.purge("purged"); history.index.purge("never-projected")
    assertEquals(history.found,after)
    modes.foreach(mode => assert(!history.index.visible(query(mode),"purged")))
  }

  test("Effectual-GoodCommunication: a worker whose claimed source is purged during the model call is refused and re-creates nothing") {
    val f=fixture(); val events=new ConcurrentLinkedQueue[IndexingEvent]()
    f.index.put(source("purged","alpha",Set("reader")).copy(chunks=List(InputChunk("a","alpha a",provenance),InputChunk("b","alpha b",provenance))))
    f.index.put(source("kept","alpha",Set("reader")))
    val embedder=new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = f.index.store.unit(_.purge("purged")).as(text.map(_ => vector))
      def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
    }
    // The first claim is the first source by id: "kept" < "purged". Process "kept" with an embedder that does not purge.
    val plain=new EmbeddingClient {
      def documents(text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => vector))
      def query(text: String): IO[List[Double]] = IO.raiseError(new AssertionError("not a query"))
    }
    val clock=new ManualClock(Instant.parse("2030-01-01T00:00:00Z"))
    assertEquals(new IndexingWorker(f.index.store,plain,1,30,100.millis,clock.now,_ => IO.unit).once.unsafeRunSync(),true)
    val worker=new IndexingWorker(f.index.store,embedder,1,30,100.millis,clock.now,event => IO(events.add(event)).void)
    assertEquals(worker.once.attempt.unsafeRunSync().left.map(refusal),Left("stale-claim"))
    assertEquals(events.asScala.toList,List(IndexingEvent.AttemptFailed(f.namespace,"purged",1,None,"stale-claim")))
    assertGone(f,"purged")
    clock.advance(RetrievalUnit.RetryCap)
    assertEquals(worker.once.unsafeRunSync(),false)
    assertGone(f,"purged")
    modes.foreach(mode => assertEquals(f.index.search(query(mode)).hits.map(_.id),List("kept")))
  }

  claimCase("Effectual-GoodCommunication: after a purge every call of a held claim is refused: accept, renew, publish, fail") {
    val f=fixture(); f.index.put(source("purged","alpha",Set("reader")))
    val claim=f.index.claim().get
    f.index.unit(_.accept(claim,0,List(vector)))
    f.index.purge("purged")
    assertEquals(intercept[RetrievalError](f.index.unit(_.accepted(claim,0,1))).code,"stale-claim")
    assertEquals(intercept[RetrievalError](f.index.unit(_.accept(claim,0,List(vector)))).code,"stale-claim")
    assertEquals(intercept[RetrievalError](f.index.unit(_.renew(claim,30))).code,"stale-claim")
    assertEquals(intercept[RetrievalError](f.index.unit(_.publish(claim))).code,"stale-claim")
    assertEquals(f.index.unit(_.fail(claim,Instant.now())),None)
    assertEquals(f.index.claim(),None)
    assertGone(f,"purged")
  }

  /** Sources of one index with a history each, made in few units of work: a publication of the first version, and a
    * second version whose job is claimed and has both its vectors accepted, in one batch or in two. */
  protected final class Histories(val db: IndexFixture,ids: List[String]) {
    val index: IndexUnderTest = db.index
    def projected(id: String,version: String): SourceProjection =
      source(id,"alpha",Set("reader")).copy(version=version,chunks=List(InputChunk("a",s"alpha $version of $id",provenance),InputChunk("b",s"alpha $version second",provenance)))
    private def claims(unit: RetrievalUnit): List[WorkClaim] = Iterator.continually(unit.claim(120,Instant.now())).takeWhile(_.nonEmpty).flatten.toList
    index.unit(_.putAll(ids.map(projected(_,"version-1"))))
    index.unit { unit => claims(unit).foreach { claim => unit.accept(claim,0,List(vector,vector)); unit.publish(claim) } }
    index.unit(_.putAll(ids.map(projected(_,"version-2"))))
    /** The claims of the second versions' jobs, by source. */
    val held: Map[String,WorkClaim] = index.unit { unit =>
      val taken=claims(unit)
      taken.zipWithIndex.foreach { (claim,position) =>
        if(position%2==0) unit.accept(claim,0,List(vector,vector)) else { unit.accept(claim,0,List(vector)); unit.accept(claim,1,List(vector)) }
      }
      taken.map(claim => claim.sourceId -> claim).toMap
    }
    /** What is found in each mode, each source by its version and chunk, and how many sources are still to be embedded. */
    def found: List[(List[(String,String,InputChunk)],Long)] = modes.map { mode =>
      val page=index.search(query(mode))
      assertEquals(page.total,page.hits.size.toLong,mode)
      (page.hits.map(hit => (hit.id,hit.version,hit.chunk)),page.pending)
    }
    /** For each held claim the vectors accepted for it, or the refusal of a claim that is no longer current. */
    def accepted: Map[String,Either[String,Option[List[List[Double]]]]] =
      held.map((id,claim) => id -> scala.util.Try(index.read(_.accepted(claim,0,2))).toEither.left.map(refusal))
  }

  test("purgeAll leaves what purge of each id in its order leaves, and takes nothing else: sources with a publication and with accepted vectors under a held claim, an id given twice and an id the index does not hold; the source before them, the source between them whose id begins as another's, and their namesakes in another namespace are as they were") {
    // In the index's order: msg-04, msg-05, msg-01, msg-01-x, msg-02, msg-03.
    val ids=List("msg-01","msg-02","msg-03","msg-04","msg-05","msg-01-x")
    val first=fixture()
    val (together,apart)=(new Histories(first,ids),new Histories(first.beside(first.profile),ids))
    val elsewhere=first.beside(first.profile)
    elsewhere.index.unit(_.putAll(ids.map(source(_,"alpha",Set("reader")))))
    def namesakes: Set[String] = elsewhere.index.search(query(RetrievalMode.Lexical)).hits.map(_.id).toSet
    val named=List("msg-01","never-projected","msg-02","msg-01","msg-05","msg-03")
    val gone=named.toSet-"never-projected"
    val before=together.found
    // Every head is found by words, every publication by its vectors, and every head is newer than its publication.
    assertEquals(before.map((hits,pending) => (hits.map(_._1).toSet,pending)),List((ids.toSet,0L),(ids.toSet,ids.size.toLong),(ids.toSet,ids.size.toLong)))

    together.index.unit(_.purgeAll(named))
    apart.index.unit(unit => named.foreach(unit.purge))

    val after=(together.found,together.accepted)
    assertEquals(after,(apart.found,apart.accepted))
    // Nothing else is gone: the sources that were not named are found as they were, and their claims hold their vectors.
    assertEquals(after._1,before.zip(modes).map { case ((hits,pending),mode) => (hits.filterNot(hit => gone(hit._1)),if(mode==RetrievalMode.Lexical) 0L else pending-gone.size) })
    assertEquals(after._2,ids.map(id => id -> (if(gone(id)) Left("stale-claim") else Right(Some(List(vector,vector))))).toMap)
    assertEquals(namesakes,ids.toSet)
    gone.foreach(assertGone(together.db,_))
    // A source with a claim: that claim is no longer current, as after its purge.
    val claim=together.held("msg-01")
    assertEquals(intercept[RetrievalError](together.index.unit(_.accept(claim,0,List(vector)))).code,"stale-claim")
    assertEquals(together.index.unit(_.fail(claim,Instant.now())),None)
    // Nothing binds a later projection of a purged id to the earlier content: its first version with other chunks is a new source.
    def anew(history: Histories): List[(String,String)] = {
      history.index.put(history.projected("msg-03","version-1").copy(chunks=List(InputChunk("other","alpha projected anew",provenance))))
      history.index.search(query(RetrievalMode.Lexical)).hits.collect { case hit if hit.id=="msg-03" => (hit.version,hit.chunk.text) }
    }
    assertEquals((anew(together),anew(apart)),(List(("version-1","alpha projected anew")),List(("version-1","alpha projected anew"))))
  }

  test("purgeAll of no id and of ids the index does not hold changes nothing; an id that purge refuses is refused, and nothing of that unit is kept") {
    val f=fixture()
    f.index.unit(_.putAll(List("kept","other").map(source(_,"alpha",Set("reader")))))
    f.index.publishAll()
    def found: List[List[String]] = modes.map(mode => f.index.search(query(mode)).hits.map(_.id))
    val before=found
    assertEquals(before,modes.map(_ => List("kept","other")))
    f.index.unit(_.purgeAll(Nil))
    f.index.unit(_.purgeAll(List("never-projected","nor-this","never-projected")))
    assertEquals(found,before)
    // Text that cannot be encoded names no source.
    val unencodable="\ud800"
    assertEquals(intercept[RetrievalError](f.index.unit(_.purge(unencodable))).code,"invalid")
    assertEquals(intercept[RetrievalError](f.index.unit(_.purgeAll(List("kept",unencodable,"other")))).code,"invalid")
    assertEquals(found,before)
    f.index.unit(_.purgeAll(List("other","kept")))
    assertEquals(found,modes.map(_ => Nil))
    List("kept","other").foreach(assertGone(f,_))
  }
}
