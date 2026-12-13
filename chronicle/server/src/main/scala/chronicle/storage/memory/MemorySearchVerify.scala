package chronicle.storage.memory

import chronicle.*
import java.util.UUID
import ponygirls.retrieval.{AdmissionEdge,RetrievalReads,RetrievalUnit}

private[chronicle] final class MemorySearchVerify(archive: MemoryArchive) extends SearchVerify.Lane {
  import SearchVerify.*

  def preflight(): Unit = ()
  val accountOrder: Ordering[String] = Ordering.String
  def read[A](work: Reading => A): A = archive.committed {
    val units=archive.publicationSearchUnits
    units.readForVerify { (pieces,heads,history) =>
      work(new Reading {
        val publication: PublicationPieces = archive.publicationPieces
        def sources(after: Option[UUID]): List[SearchFill.Source] = archive.searchVerifySources(after)
        def source(id: UUID): Option[SearchFill.Source] = archive.searchVerifySource(id)
        def headDiffers(row: SearchFill.Source): Boolean = SearchFill.differs(row,pieces,heads)
        def expected(row: SearchFill.Source): PiecesFill.Expectation = {
          val scope=new MemoryPiecesFill(archive,row.id).entrance(units,pieces,history,archive.piecesFillPublication(row.id,row.owner))
          PiecesFill.expected(row.id,scope.authority,RetrievalUnit.MaxManifestPieces)
        }
        def index(namespace: Namespace): RetrievalReads = namespace match {
          case Namespace.Heads => heads
          case Namespace.Pieces => pieces
        }
        def enabled(after: Option[String],limit: Int): Vector[String] = archive.searchVerifyEnabled(after,limit)
        def memberships(after: Option[AdmissionEdge],limit: Int): Vector[AdmissionEdge] =
          archive.searchVerifyMemberships(after,limit,edgeOrder)
      })
    }
  }
  def heldLane: HeldSearchVerify.Lane = new HeldSearchVerify.Lane {
    def read[A](step: HeldSearchVerify.Step)(work: HeldSearchVerify.Reading => A): A = archive.admitHeldProof {
      archive.publicationSearchUnits.readForHeldVerify { (pieces,history,checkpoints,restores) =>
        val proof=new MemoryHeldPiecesProof(archive)
        work(new HeldSearchVerify.Reading {
          def index: RetrievalReads = pieces
          def sources(after: Option[UUID]): List[SearchFill.Source] = archive.searchVerifySources(after)
          def source(id: UUID): Option[SearchFill.Source] = archive.searchVerifySource(id)
          def ordinary(key: PiecesPreparationJournal.Key): Vector[PiecesPreparationJournal.Attempt] = history(key)
          def publicationOf(row: SearchFill.Source): Option[PiecesFill.Publication] = archive.piecesFillPublication(row.id,row.owner)
          def borrow[A](id: UUID)(use: (HeldPiecesWork.View,HeldRestoreJournal.Reader) => A): A =
            proof.joinedVerifyView(id,pieces,checkpoints(id))(use(_,restores(id)))
        })
      }
    }
  }
}

private[memory] object MemorySearchVerify {
  // The directory's in-process tables are unordered; keep only the next candidates.
  def page[A](rows: Iterator[A],after: Option[A],limit: Int,order: Ordering[A]): Vector[A] = {
    val kept=scala.collection.mutable.PriorityQueue.empty[A](using order)
    rows.filter(row => after.forall(order.lt(_,row))).foreach { row =>
      if(kept.size<limit) kept.enqueue(row)
      else if(order.lt(row,kept.head)) { kept.dequeue(); kept.enqueue(row) }
    }
    kept.dequeueAll.reverse.toVector
  }
}
