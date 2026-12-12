package chronicle

import chronicle.api.JobState
import java.util.UUID

/** Embedding-change progress from Chronicle's authority, not the retrieval index. A known publication is
  * embedded if it is in the deployed embedding space (regardless of profile identity). Otherwise it is pending
  * only if it publishes the head revision, the owner targets the deployed profile, and that head's job under
  * the target is Queued or Running and has not been retried since its row was last queued by a start or rebuild.
  * Other known publications wait. Each read decides its answer within one store snapshot. */
trait EmbeddingStanding {
  /** All readable, indexing-on heads, without a filter or scope. Unknown targets (including absent ones) and
    * unknown publications set `unknown` without refusing the counts. Unpublished heads contribute no count.
    * An inactive reader is unauthorized. This read has no content-byte charge. */
  def visible(reader: String): EmbeddingStanding.Visible
  /** Counts of live, enabled, consenting owners' known publications and their full published piece counts. */
  def archive: EmbeddingStanding.Archive
  /** Whether the archive has any pending sessions, without counting pieces. */
  def rebuilding: Boolean
  /** The effective state of the readable head's job under its owner's live target, even with indexing off.
    * An absent or unreadable head is not found. */
  def status(reader: String,session: UUID): ArchiveStatus
}

object EmbeddingStanding {
  final case class Visible(unknown: Boolean,sessions: EmbeddingProgress)
  final case class Archive(sessions: EmbeddingProgress,pieces: EmbeddingProgress)

  /** A parked Running job reads Queued without any write. Other stored states keep their identity. */
  private[chronicle] def effective(job: Option[(JobState,Long)],allowed: Boolean,ownerEpoch: Long): ArchiveStatus = job match {
    case None => ArchiveStatus.Unscheduled
    case Some((JobState.Running,epoch)) if !allowed || epoch!=ownerEpoch => ArchiveStatus.Queued
    case Some((JobState.Running,_)) => ArchiveStatus.Running
    case Some((JobState.Queued,_)) => ArchiveStatus.Queued
    case Some((JobState.Failed,_)) => ArchiveStatus.Failed
    case Some((JobState.Complete,_)) => ArchiveStatus.Complete
  }
}
