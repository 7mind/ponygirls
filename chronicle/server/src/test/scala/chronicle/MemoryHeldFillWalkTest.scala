package chronicle

import chronicle.storage.memory.{MemoryArchive,MemoryHeldFillWalk,OpaqueSealCursorFixture}

final class MemoryHeldFillWalkTest extends MemoryHeldWalkCases(MemoryPiecesPreparationFixture)
final class OpaqueSealCursorHeldFillWalkTest extends MemoryHeldWalkCases(OpaqueSealCursorFixture)
private abstract class MemoryHeldWalkCases(backend: PiecesPreparationContract.Backend) extends HeldFillWalkContract(backend) {
  def lane(a: SessionArchive): HeldFillWalk.Lane=new MemoryHeldFillWalk(a.asInstanceOf[MemoryArchive])
}
