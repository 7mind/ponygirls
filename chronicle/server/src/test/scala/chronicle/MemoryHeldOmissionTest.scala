package chronicle

import chronicle.storage.memory.{MemoryArchive,MemoryHeldOmissionReconcile,MemoryHeldRestoreSwitch,OpaqueSealCursorFixture}

final class MemoryHeldOmissionTest extends MemoryOmissionCases(MemoryPiecesPreparationFixture)
final class OpaqueSealCursorHeldOmissionTest extends MemoryOmissionCases(OpaqueSealCursorFixture)

private abstract class MemoryOmissionCases(backend: PiecesPreparationContract.Backend) extends HeldOmissionContract(backend,HeldOmissionDamageFixture.memory) with SeparatelyStoredHeldOmissionMapping with PendingWriterRecovery {
  def lane(a: SessionArchive)=new MemoryHeldRestoreSwitch(a.asInstanceOf[MemoryArchive])
  def omitted(f: PiecesPreparationContract.Fixture,a: SessionArchive,c: Claim)=f.limitCount(0)(a.publishProblems(c,PiecesPreparationContract.rows(c,1,List(3d,4d,0d))))
  def holdWriter(a: SessionArchive,id: java.util.UUID)(work: => Unit): Unit=a.asInstanceOf[MemoryArchive].locked(work)
  def changePublishedCount(a: SessionArchive,id: java.util.UUID,generation: java.util.UUID,before: Int,after: Int): Unit =
    a.asInstanceOf[MemoryArchive].locked {
      val publications=classOf[MemoryArchive].getDeclaredMethod("publications").invoke(a)
      val field=classOf[chronicle.storage.memory.MemoryPublications].getDeclaredField("versions")
      field.setAccessible(true)
      val versions=field.get(publications).asInstanceOf[scala.collection.mutable.Map[java.util.UUID,Product]]
      val stored=versions(generation); val names=stored.productElementNames.toVector
      assertEquals(stored.productElement(names.indexOf("session")).asInstanceOf[java.util.UUID],id)
      assertEquals(stored.productElement(names.indexOf("pieces")).asInstanceOf[Int],before)
      val copy=stored.getClass.getMethods.find(_.getName=="copy").get
      copy.setAccessible(true)
      val args=names.zip(stored.productIterator).map((name,value) => (if(name=="pieces") after else value).asInstanceOf[AnyRef])
      versions(generation)=copy.invoke(stored,args*).asInstanceOf[Product]
    }
  def reconciliation(a: SessionArchive)=new MemoryHeldOmissionReconcile(a.asInstanceOf[MemoryArchive])
  def lose(f: PiecesPreparationContract.Fixture,a: SessionArchive,c: Claim,commit: Boolean,failure: StorageFailure)(ended: () => Unit): Boolean = {
    def interrupted(): Unit = { ended(); throw failure }
    if(commit) f.atSwitch(PiecesPreparationContract.SwitchStop.Committed)(interrupted)(omitted(f,a,c))
    else f.catchInsideSwitch(interrupted)(omitted(f,a,c))
  }
}
