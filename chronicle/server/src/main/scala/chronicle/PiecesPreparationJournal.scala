package chronicle

import java.util.UUID
import ponygirls.retrieval.*

private[chronicle] object PiecesPreparationJournal {
  // Receipts and retired replacement anchors do not take a place in the open history.
  val AttemptsPerCandidate=16
  enum State { case Preparing, Sealed, NotIndexable, Abandoned }
  enum Reason { case Count, Piece, Vector, Profile }
  final case class Key(session: UUID,candidate: UUID)
  enum Origin {
    case Claimed(job: UUID,run: UUID,fence: Long,staged: String)
    case PublishedFill
  }
  final case class Binding(origin: Origin,owner: String,targetEpoch: Long,indexingEpoch: Long,
    profile: String,revision: Int,revisionBinding: UUID,pointer: Option[UUID],count: Int,indexed: Option[Indexed]) {
    def basis: PublicationPieces.Basis = PublicationPieces.Basis(pointer,origin match {
      case Origin.Claimed(_,_,_,staged) => Some(staged)
      case Origin.PublishedFill => None
    })
  }
  def claimed(claim: Claim,basis: PublicationPieces.Basis,count: Int,indexed: Option[Indexed]): Binding =
    Binding(Origin.Claimed(claim.jobId,claim.runId,claim.fence,basis.staged.get),claim.owner,claim.targetEpoch,
      claim.indexingEpoch,claim.profile,claim.revision,claim.revisionBinding.id,basis.pointer,count,indexed)
  final case class Indexed(incarnation: Incarnation,expected: Option[ManifestHead],form: ManifestVectorForm,
    digest: String,pairCount: Int,pairDigest: String,carryParent: Option[ManifestPin])
  enum Receipt {
    case Installed(pin: ManifestPin)
    // A detach can have no old pin; without a detach, the remaining incarnation can still be live and headless.
    case NotIndexed(detached: Option[Detached],remaining: Incarnation)
  }
  final case class Detached(incarnation: Incarnation,pin: Option[ManifestPin])
  final case class Attempt(key: Key,number: Int,binding: Binding,state: State,reason: Option[Reason],
    description: Option[DescriptionToken],stage: Option[StageToken],pairs: Int,appended: StageProgress,
    checked: Int,receipt: Option[Receipt]) {
    def authority: ManifestAuthority = {
      val proof=binding.origin match {
        case Origin.Claimed(job,run,fence,_) => s"$job/$run/$fence"
        case Origin.PublishedFill => s"published-fill/${key.session}/${key.candidate}/$number"
      }
      ManifestAuthority(s"chronicle-pieces/${binding.profile}/${binding.targetEpoch}/${binding.indexingEpoch}",Some(proof))
    }
    def version: Option[String] = binding.indexed.map(i => s"${key.candidate}.${i.digest}")
    def request: String = s"chronicle-pieces/${key.candidate}/$number"
    def open: Boolean = receipt.isEmpty && state!=State.Abandoned
    def retired(keepStage: Boolean): Attempt = copy(state=State.Abandoned,reason=None,description=None,stage=stage.filter(_ => keepStage))
    def notIndexable(reason: Reason): Attempt = copy(state=State.NotIndexable,reason=Some(reason))
  }
  def pending(key: Key,number: Int,binding: Binding): Attempt =
    Attempt(key,number,binding,State.Preparing,None,None,None,0,StageProgress.Empty,0,None)

  /** A caller view of the same unit as the pieces index. Only the owner of the recorded authority may append/update this history. */
  trait Journal {
    /** Non-inert rows and the latest row (even if inert) for the switch, carry and fill. */
    def history(key: Key): Vector[Attempt]
    def latest(key: Key): Option[Attempt]
    def openCount(key: Key): Int
    def replacement(key: Key,fill: Boolean,version: String,life: Incarnation): Option[Attempt]
    /** Before acquiring index write guards for an attempt that will need a new checkpoint row. */
    def beforeNewFill(key: Key): Unit = ()
    def record(attempt: Attempt,replaced: Option[Attempt]): Unit
    def switched(attempt: Attempt,receipt: Receipt): Unit
  }
}
