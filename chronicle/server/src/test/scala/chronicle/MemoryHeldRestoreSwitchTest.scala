package chronicle

import chronicle.storage.memory.{MemoryArchive,MemoryHeldRestoreSwitch,OpaqueSealCursorFixture}

final class MemoryHeldRestoreSwitchTest extends MemorySwitchCases(MemoryPiecesPreparationFixture)
final class OpaqueSealCursorHeldRestoreSwitchTest extends MemorySwitchCases(OpaqueSealCursorFixture)

private abstract class MemorySwitchCases(backend: PiecesPreparationContract.Backend) extends HeldRestoreSwitchContract(backend) {
  def lane(a: SessionArchive)=new MemoryHeldRestoreSwitch(a.asInstanceOf[MemoryArchive])
  protected def mixedInstall(a: SessionArchive): HeldMixedInstallFixture=storage.memory.MemoryMixedInstallFixture(a)
  def ties(a: SessionArchive,generation: java.util.UUID,count: Int)=Vector.tabulate(count)(Some(_))
  def contest(f: PiecesPreparationContract.Fixture,a: SessionArchive,trace: PiecesCarryFixture.Trace,c: Claim): Boolean =
    f.traceCarry(trace)(a.publishProblems(c,PiecesPreparationContract.rows(c,2,List(3d,4d,0d))))
}
