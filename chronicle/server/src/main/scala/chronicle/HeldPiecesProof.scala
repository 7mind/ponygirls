package chronicle

import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.RuleId

/** Internal, jobless maintenance of one Chronicle publication. Nothing here creates a target incarnation,
  * stages or installs an index version, or grants consent. A seal is data, never a capability. */
private[chronicle] trait HeldPiecesProof {
  import HeldPiecesProof.*
  /** Open from live authority, resume the one matching attempt, or replace its stale checkpoint atomically. */
  def open(session: UUID): Outcome
  /** One bounded transaction, conditional on exactly the supplied checkpoint. A stale worker cannot replace it. */
  def advance(cursor: HeldPiecesJournal.Cursor,rows: Int): Outcome
  /** Read-only borrow. A later writer must borrow on its own guarded transaction, not carry this borrow over. */
  def withSeal[A](seal: Seal)(work: Reading => A): A
}

private[chronicle] object HeldPiecesProof {
  /** The legacy namespace identifies a Chronicle source lifetime, not a pieces-index creation. firstRevision
    * is the immutable binding of revision one. The published revision may be older than the head. */
  final case class Source(session: UUID,firstRevision: UUID,owner: String,generation: UUID,revision: Int,
    revisionBinding: UUID,lineage: Option[SessionProjection.LineagePin])
  /** Keep a retained target (including its epoch) distinct from enablement. None means no stored target,
    * not a made-up epoch. The expected ManifestHead binds the metadata revision as well as the version pin. */
  final case class Fence(enabled: Boolean,target: Option[OwnerTarget],consent: ChronicleIndexing.Eligibility,
    deployment: String,incarnation: Incarnation,expected: Option[ManifestHead])
  /** The registered Chronicle profile includes the original policy, annotation descriptor and verified space.
    * Its retrieval projection uses Chronicle's projection policy, not the current model or annotation policy. */
  final case class Binding(source: Source,profile: IndexProfile,form: ManifestVectorForm,rule: RuleId,count: Int,fence: Fence)
  final case class Pairs(count: Int,digest: String)
  /** The exact E13 mapping and canonical pair commitment. Restoring must first materialize those pairs, not
    * infer description authority from a token. Neither the checkpoint identity nor this value is live proof. */
  final case class Seal(attempt: UUID,binding: Binding,pairs: Pairs,request: RestoreSpec)

  enum Reason { case Profile, Form, Revision, Lineage, Coverage, Posting, Identity, Vector, Count, Piece, Attributes }
  enum Outcome {
    case Absent, SameSpace, Stale
    case More(cursor: HeldPiecesJournal.Cursor)
    case Omitted(session: UUID,generation: UUID,reason: Reason)
    case Proven(seal: Seal)
  }
  /** A borrow is valid only on its callback thread and until return. Import validation re-reads the sealed
    * checkpoint and live fence when invoked. Export is not supported. Pages are immutable values; never
    * retain a database cursor or an executable proof to use in another transaction. */
  trait Reading extends HeldProof {
    def pieces(first: Int,rows: Int): Vector[RestorePiece]
    /** Strictly after a canonical pair (None starts at the beginning); empty means exhaustion. */
    def attributes(after: Option[ProjectionAttribute],rows: Int): Vector[ProjectionAttribute]
  }
}
