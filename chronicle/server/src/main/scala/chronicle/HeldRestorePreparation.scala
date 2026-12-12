package chronicle

import java.util.UUID
import ponygirls.retrieval.RestoreToken

/** Internal, one session at a time. Opening resolves current Chronicle authority; advancing never
  * silently changes subjects. Each call ends its joint unit before returning. No outcome is a receipt. */
private[chronicle] trait HeldRestorePreparation {
  import HeldRestorePreparation.*
  def open(session: UUID): Outcome
  def advance(cursor: Cursor,rows: Int): Outcome
}

private[chronicle] object HeldRestorePreparation {
  enum Cursor {
    case Target(binding: HeldPiecesProof.Binding)
    case Proof(at: HeldPiecesJournal.Cursor)
    case Start(seal: HeldPiecesProof.Seal)
    case Preparing(at: HeldRestoreJournal.Cursor)
  }
  enum Outcome {
    case Absent, SameSpace, Occupied, Stale
    case Reconcile(key: PiecesPreparationJournal.Key)
    case Omitted(session: UUID,generation: UUID,reason: HeldPiecesProof.Reason)
    case More(cursor: Cursor)
    /** Exact journal binding and port-verified but uninstalled token. A subsequent switch must still
      * authenticate this whole record and live authority together on its OWN joined transaction. */
    case Prepared(row: HeldRestoreJournal.Row,token: RestoreToken)
  }
}
