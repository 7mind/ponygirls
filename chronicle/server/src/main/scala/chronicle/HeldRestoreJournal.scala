package chronicle

import java.util.UUID
import ponygirls.retrieval.*

/** Separate from both the ordinary publication history and the held-source checkpoint. No piece,
  * component vector or callable proof is recorded. A stage anchor is for one exact life and version. */
private[chronicle] object HeldRestoreJournal {
  final case class Cursor(session: UUID,attempt: UUID,sequence: Long)
  enum Phase { case Description, Pairs, Begin, Append, Verify, Sealed, Abandoned }
  final case class Row(cursor: Cursor,seal: HeldPiecesProof.Seal,effective: RestoreSpec,phase: Phase,
    description: Option[DescriptionToken],pairs: HeldPiecesProof.Pairs,seek: Option[ProjectionAttribute],
    stage: Option[RestoreToken],appended: StageProgress,verification: Option[SealProgress])
  trait Journal {
    def current: Option[Row]
    def anchor(life: Incarnation,version: String): Option[StageToken]
    def save(row: Row): Unit
  }
}
