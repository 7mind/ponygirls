package chronicle.storage.memory

import chronicle.*
import chronicle.PiecesPreparationJournal.Origin

private[memory] final class MemoryPiecesSweep(archive: MemoryArchive) extends PiecesSweep.AnchorLane {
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
      val (result,canAcknowledge)=archive.publicationSearchUnits.sweepJoined { (_,journal) =>
        val result=journal.prune(key,after)
        (result,result==PruneResult.Unchanged && journal.nextAnchor(key.session,None).isEmpty)
      }
      if(canAcknowledge) archive.acknowledgePiecesPrune(key)
      result
    }
  }.getOrElse(PruneResult.Busy(None))

  def pruneAnchor(key: PruneKey,after: Option[AnchorWalk]): AnchorStep = archive.trySweep {
    if(!archive.canPrunePieces(key)) AnchorStep.End
    else archive.withPruneNoticeUndo {
      archive.publicationSearchUnits.sweepJoined { (index,journal) =>
        val life=index.incarnation(key.session.toString)
        val prior=after.filter(_.at(life))
        val moved=after.nonEmpty && prior.isEmpty
        journal.nextAnchor(key.session,prior.map(_.after)) match {
          case Some((row,a)) =>
            val pruned=detached(a,life)
            if(pruned) {
              val keepOrdinal=key.candidate.nonEmpty && !key.candidate.contains(a.key.candidate) &&
                !archive.searchVerifySource(key.session).exists(_.tombstone) && journal.latest(a.key).exists(_.number==a.number)
              journal.removeAnchor(row,a,keepOrdinal)
              if(keepOrdinal) archive.retiredPiecesMarker(a)
            }
            AnchorStep.Next(AnchorWalk(row,life.epoch,false),pruned,false,moved)
          case None =>
            if(!journal.pendingPrune(key)) archive.acknowledgePiecesPrune(key)
            AnchorStep.End
        }
      }
    }
  }.getOrElse(AnchorStep.Busy)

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
