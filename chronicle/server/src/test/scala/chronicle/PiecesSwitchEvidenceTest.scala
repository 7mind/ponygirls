package chronicle

import chronicle.api.JobState
import java.lang.reflect.Proxy
import java.util.UUID
import ponygirls.retrieval.{Incarnation, RetrievalUnit}

final class PiecesSwitchEvidenceTest extends munit.FunSuite {
  import PiecesPreparationJournal.*
  import PiecesSwitch.{IndexPoint, Observation, Observed, RollbackEvidence}
  import RollbackEvidence.*

  private final class Script {
    private val source=UUID.randomUUID()
    private val snapshot=ProblemPublicationFixtures.request(List("message"))
    private val messages=ClaimedMessages.decoded(snapshot.messages)
    private val claim=Claim(UUID.randomUUID(),source,1,1,"profile",snapshot,"owner",0,UUID.randomUUID(),
      RevisionBinding.captured(UUID.randomUUID(),source,1,snapshot,messages),messages)
    private val key=Key(source,UUID.randomUUID())
    private val basis=PublicationPieces.Basis(None,Some("staged"))
    private val before=pending(key,1,claimed(claim,basis,1,None)).notIndexable(Reason.Count)
    private val life=Incarnation(0L,false)
    private val index=classOf[RetrievalUnit].cast(Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[RetrievalUnit]),
      (_,method,_) => method.getName match {
        case "incarnation" => life
        case "manifestHead" => None
        case name => fail(s"unexpected index call: $name")
      }))
    private var receipt=Option.empty[Receipt]
    private val journal=new Journal {
      def history(key: Key): Vector[Attempt] = Vector(before)
      def latest(key: Key): Option[Attempt] = fail("unexpected latest read")
      def openCount(key: Key): Int = fail("unexpected count")
      def replacement(key: Key,fill: Boolean,version: String,life: Incarnation): Option[Attempt] = fail("unexpected replacement")
      def record(attempt: Attempt,replaced: Option[Attempt]): Unit = fail("unexpected preparation")
      def switched(attempt: Attempt,value: Receipt): Unit = receipt=Some(value)
    }
    val lost=StorageFailure(StorageFailureClass.OutcomeUnknown,None,new java.io.IOException("lost commit answer"))
    def unchanged: Observation = Observation(Some(before),Some(JobState.Running),None,IndexPoint(life,None))
    def committed: Observation = unchanged.copy(attempt=Some(before.copy(receipt=Some(receipt.get))),job=Some(JobState.Complete),pointer=Some(key.candidate))
    def run(observe: => Observed): Boolean = {
      var writes=0
      var reads=0
      try PiecesSwitch.run { switching =>
        writes+=1
        switching.install(claim,key,basis,1,Some(before),journal,index,HeldOmissionReconcile.absent)(true)
        throw lost
      } { (seen,number,held,error) =>
        reads+=1
        assertEquals(seen,key)
        assertEquals(number,before.number)
        assertEquals(held,None)
        assert(error eq lost)
        observe
      } finally {
        assertEquals(writes,1)
        assertEquals(reads,1)
      }
    }
  }

  test("an exact commit is success even without rollback evidence") {
    val s=new Script
    assert(s.run(Observed(s.committed,SnapshotOnly)))
  }

  test("an unchanged tuple with exclusion evidence is a retryable conflict") {
    val s=new Script
    val result=intercept[StorageFailure](s.run(Observed(s.unchanged,ExcludesPendingWriter)))
    assertEquals(result.failureClass,StorageFailureClass.ConflictWithWriter)
    assert(result.origin eq s.lost)
  }

  test("an unchanged snapshot leaves the original failure standing") {
    val s=new Script
    assert(intercept[StorageFailure](s.run(Observed(s.unchanged,SnapshotOnly))) eq s.lost)
  }

  test("a committed receipt without its publication pointer leaves the original failure standing") {
    val s=new Script
    assert(intercept[StorageFailure](s.run(Observed(s.committed.copy(pointer=None),ExcludesPendingWriter))) eq s.lost)
  }

  test("an observer failure is suppressed without replacing the original failure") {
    val s=new Script
    val read=new java.io.IOException("could not observe")
    val result=intercept[StorageFailure](s.run(throw read))
    assert(result eq s.lost)
    assertEquals(result.getSuppressed.toList,List(read: Throwable))
  }
}
