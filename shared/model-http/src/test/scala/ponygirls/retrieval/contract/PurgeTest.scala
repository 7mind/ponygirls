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
  protected final class History(db: IndexFixture) {
    private val owner=s"${db.namespace}/owner"
    private val elsewhere=db.beside(db.profile)
    val index: IndexUnderTest = db.open(db.profile,db.candidatesPerLeg,Some(policy))
    val other: IndexUnderTest = elsewhere.open(elsewhere.profile,elsewhere.candidatesPerLeg,Some(policy))
    private val subjects=List(index -> "purged",index -> "kept",other -> "purged")
    private def choice(value: IndexingChoice): Unit = db.backend.choose(policy,owner,value)
    private def projected(id: String,version: String,text: String): SourceProjection =
      source(id,text,Set("reader","writer")).copy(version=version,chunks=List(InputChunk("a",s"$text a",provenance),InputChunk("b",s"$text b",provenance)),owners=Set(owner))
    private def claimed(store: IndexUnderTest,id: String): WorkClaim = Iterator.continually(store.unit(_.claim(120,Instant.now()))).map(_.get).find(_.sourceId==id).get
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

  test("Effectual-GoodCommunication: purge of a source with a publication, a superseded job and a parked head leaves the source beside it and its namesake in another namespace as they were") {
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

  test("Effectual-GoodCommunication: after a purge every call of a held claim is refused: accept, renew, publish, fail") {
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
}
