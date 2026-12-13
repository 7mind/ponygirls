package chronicle

import chronicle.storage.memory.{MemoryArchive,MemoryHeldRestoreSwitch,OpaqueSealCursorFixture}

final class MemoryHeldOmissionTest extends MemoryOmissionCases(MemoryPiecesPreparationFixture)
final class OpaqueSealCursorHeldOmissionTest extends MemoryOmissionCases(OpaqueSealCursorFixture)

private abstract class MemoryOmissionCases(backend: PiecesPreparationContract.Backend) extends HeldOmissionContract(backend) {
  def lane(a: SessionArchive)=new MemoryHeldRestoreSwitch(a.asInstanceOf[MemoryArchive])
  def omitted(f: PiecesPreparationContract.Fixture,a: SessionArchive,c: Claim)=f.limitCount(0)(a.publishProblems(c,PiecesPreparationContract.rows(c,1,List(3d,4d,0d))))
}
