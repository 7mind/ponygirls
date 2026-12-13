package chronicle

import chronicle.storage.memory.{MemoryArchive,MemoryHeldOmissionReconcile,MemoryHeldRestoreSwitch,OpaqueSealCursorFixture}

final class MemoryHeldOmissionTest extends MemoryOmissionCases(MemoryPiecesPreparationFixture)
final class OpaqueSealCursorHeldOmissionTest extends MemoryOmissionCases(OpaqueSealCursorFixture)

private abstract class MemoryOmissionCases(backend: PiecesPreparationContract.Backend) extends HeldOmissionContract(backend) {
  def lane(a: SessionArchive)=new MemoryHeldRestoreSwitch(a.asInstanceOf[MemoryArchive])
  def omitted(f: PiecesPreparationContract.Fixture,a: SessionArchive,c: Claim)=f.limitCount(0)(a.publishProblems(c,PiecesPreparationContract.rows(c,1,List(3d,4d,0d))))
  def holdWriter(a: SessionArchive,id: java.util.UUID)(work: => Unit): Unit=a.asInstanceOf[MemoryArchive].locked(work)
  def reconciliation(a: SessionArchive)=new MemoryHeldOmissionReconcile(a.asInstanceOf[MemoryArchive])
  def lose(f: PiecesPreparationContract.Fixture,a: SessionArchive,c: Claim,commit: Boolean,failure: StorageFailure)(ended: () => Unit): Boolean = {
    def interrupted(): Unit = { ended(); throw failure }
    if(commit) f.atSwitch(PiecesPreparationContract.SwitchStop.Committed)(interrupted)(omitted(f,a,c))
    else f.catchInsideSwitch(interrupted)(omitted(f,a,c))
  }
}
