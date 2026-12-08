package chronicle.storage.mongodb

import chronicle.StagedPhase
import java.util.UUID
import ponygirls.mongodb.WriteUnit

/** A publication as units of work (`SessionArchive.publishProblems`): what each unit decides of its own state and
  * writes. */
private[mongodb] object Publication {
  /** What discarded embedding parts undo of the staged generation of the run `run` of the job `job`, in the unit
    * that discards them: where its pieces are being staged, they are written again from the first step, and the
    * document's revision advances, each time (also where the pieces are invalid already: a call that removes the
    * discarded pieces meanwhile does not go on to write pieces that it formed before this). While the passages are
    * being staged no piece is, and nothing is undone; an abandoned staged generation is no run's to continue. The
    * unit writes one document and one index entry at the most. */
  def invalidate(unit: WriteUnit, job: UUID, run: UUID): Unit = StagedDocs.get(unit, job, run).filter(staging => staging.phase == StagedPhase.Pieces && !staging.abandoned)
    .foreach { staging => StagedDocs.advance(unit, staging.copy(step = 0, invalid = true)); () }
}
