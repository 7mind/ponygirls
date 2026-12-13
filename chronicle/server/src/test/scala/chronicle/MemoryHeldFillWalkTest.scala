package chronicle

import chronicle.storage.memory.{MemoryArchive,MemoryHeldFillWalk,MemoryPublications,OpaqueSealCursorFixture}

final class MemoryHeldFillWalkTest extends MemoryHeldWalkCases(MemoryPiecesPreparationFixture)
final class OpaqueSealCursorHeldFillWalkTest extends MemoryHeldWalkCases(OpaqueSealCursorFixture)
private abstract class MemoryHeldWalkCases(backend: PiecesPreparationContract.Backend) extends HeldFillWalkContract(backend) {
  def lane(a: SessionArchive): HeldFillWalk.Lane=new MemoryHeldFillWalk(a.asInstanceOf[MemoryArchive])
  def dropPosting(a: SessionArchive,id: java.util.UUID): Unit = {
    val archive=a.asInstanceOf[MemoryArchive]; archive.locked {
      val published=classOf[MemoryArchive].getDeclaredMethod("publications").invoke(archive).asInstanceOf[MemoryPublications]
      assert(published.entries.remove(id).nonEmpty)
    }
  }
  def rawClearPointer(a: SessionArchive,id: java.util.UUID): Unit = {
    val archive=a.asInstanceOf[MemoryArchive]
    archive.locked {
      val published=classOf[MemoryArchive].getDeclaredMethod("published").invoke(archive).asInstanceOf[scala.collection.mutable.Map[java.util.UUID,?]]
      assert(published.remove(id).isDefined)
    }
  }
}
