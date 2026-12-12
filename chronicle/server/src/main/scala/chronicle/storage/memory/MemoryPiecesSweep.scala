package chronicle.storage.memory

import chronicle.*
import chronicle.PiecesPreparationJournal.Origin

private[memory] final class MemoryPiecesSweep(archive: MemoryArchive) extends PiecesSweep.Lane {
  import PiecesSweep.*

  def seek(after: Option[Position],through: Option[Position],limit: Int): Option[Vector[Selected]] = archive.trySweep {
    archive.publicationSearchUnits.sweepJoined((_,journal) => journal.seek(after,through,limit))
  }

  def examine(selected: Selected): Result = archive.trySweep {
    archive.publicationSearchUnits.sweepJoined { (index,journal) =>
      journal.open(selected.position).filter(_.binding.origin==selected.origin).fold(Result.Unchanged) { attempt =>
        val key=attempt.key
        def anchor: Boolean = attempt.stage.exists(t => journal.replacement(key,attempt.binding.origin==Origin.PublishedFill,
          t.version,t.incarnation).exists(_.number==attempt.number))
        PiecesSweep.examine(attempt,journal.latest(key).get,index,archive.continuesPiecesAttempt(attempt),anchor)(
          (last,keepStage) => journal.settle(attempt,last,keepStage))
      }
    }
  }.getOrElse(Result.Busy)
}
