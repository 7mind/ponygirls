package chronicle.storage.memory

import chronicle.*
import chronicle.PiecesPreparationJournal.Origin

private[memory] final class MemoryPiecesSweep(archive: MemoryArchive) extends PiecesSweep.Lane {
  import PiecesSweep.*

  def seek(after: Option[Position],through: Option[Position],limit: Int): Option[Vector[Selected]] = archive.trySweep {
    archive.publicationSearchUnits.sweepJoined((_,journal) => journal.seek(after,through,limit))
  }

  def seedPrunes(limit: Int): Boolean = true // The process has no journal from an earlier release.

  def seekPrunes(after: Option[PruneKey],through: Option[PruneKey],limit: Int): Option[Vector[PruneKey]] =
    archive.trySweep(archive.seekPiecesPrunes(after,through,limit))

  def prune(key: PruneKey,after: Option[Position]): PruneResult = archive.trySweep {
    if(!archive.canPrunePieces(key)) PruneResult.Unchanged
    else {
      val result=archive.publicationSearchUnits.sweepJoined((_,journal) => journal.prune(key,after))
      if(result==PruneResult.Unchanged) archive.acknowledgePiecesPrune(key)
      result
    }
  }.getOrElse(PruneResult.Busy(None))

  def examine(selected: Selected): Result = archive.trySweep {
    archive.withPruneNoticeUndo {
      archive.publicationSearchUnits.sweepJoined { (index,journal) =>
        journal.open(selected.position).filter(_.binding.origin==selected.origin).fold(Result.Unchanged) { attempt =>
          val key=attempt.key
          def anchor: Boolean = attempt.stage.exists(t => journal.replacement(key,attempt.binding.origin==Origin.PublishedFill,
            t.version,t.incarnation).exists(_.number==attempt.number))
          PiecesSweep.examine(attempt,journal.latest(key).get,index,archive.continuesPiecesAttempt(attempt),anchor) { (last,keepStage) =>
            journal.settle(attempt,last,keepStage)
            if(last && !keepStage) archive.retiredPiecesMarker(attempt)
          }
        }
      }
    }
  }.getOrElse(Result.Busy)
}
