package chronicle

import java.util.UUID

private[chronicle] object SearchFillWalk {
  enum HeadOutcome { case Installed,Replaced,Current,Detached,Unrepresentable }
  enum PieceDecision { case Current,Absent,Fill }

  /** A jobless walk over materialized, strictly advancing UUID seeks. No snapshot survives a call.
    * Preflight verifies the prepared layout and deployment identity; it never adopts or repairs either.
    * Repair rereads authoritative source, upload and target state under its write guards; a walked row
    * is not a warrant to install it. `headBusy` recognizes only a clean, rolled-back refusal.
    * The driver calls beforeWrite/beforePieces before each write attempt, outside its storage unit;
    * pacing follows a new pieces install, not a replay, hold or omission. */
  trait Lane {
    def preflight(): Unit
    def heads(after: Option[UUID],limit: Int): List[(SearchFill.Source,Boolean)]
    def repairHead(source: SearchFill.Source): HeadOutcome
    def headBusy(error: Throwable): Boolean
    def unsafeLineages(): Long
    def pieces(after: Option[UUID],limit: Int): List[(UUID,PieceDecision)]
    def piece(id: UUID): PieceDecision
    def installPieces(id: UUID): PiecesFill.Outcome
  }
}
