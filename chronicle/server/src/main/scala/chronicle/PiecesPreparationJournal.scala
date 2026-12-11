package chronicle

import java.util.UUID
import ponygirls.retrieval.*

private[chronicle] object PiecesPreparationJournal {
  // A confirmed same-version replacement compacts its predecessor. Never discard an independent draft or
  // open (possibly sealed) stage to make room. K4g can reclaim ended ones later.
  val AttemptsPerCandidate=16
  enum State { case Preparing, Sealed, NotIndexable, Abandoned }
  enum Reason { case Count, Piece, Vector, Profile }
  final case class Key(session: UUID,candidate: UUID)
  final case class Binding(job: UUID,run: UUID,fence: Long,owner: String,targetEpoch: Long,indexingEpoch: Long,
    profile: String,revision: Int,revisionBinding: UUID,basis: PublicationPieces.Basis,
    count: Int,indexed: Option[Indexed]) {
    def authority: ManifestAuthority = ManifestAuthority(s"chronicle-pieces/$profile/$targetEpoch/$indexingEpoch",Some(s"$job/$run/$fence"))
  }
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
    def version: Option[String] = binding.indexed.map(i => s"${key.candidate}.${i.digest}")
    def request: String = s"chronicle-pieces/${key.candidate}/$number"
    def notIndexable(reason: Reason): Attempt = copy(state=State.NotIndexable,reason=Some(reason))
  }
  def pending(key: Key,number: Int,binding: Binding): Attempt =
    Attempt(key,number,binding,State.Preparing,None,None,None,0,StageProgress.Empty,0,None)

  /** A caller view of the same unit as the pieces index. Only the staged-row owner may append/update this history. */
  trait Journal {
    def history(key: Key): Vector[Attempt]
    def record(attempt: Attempt,replaced: Option[Attempt]): Unit
    def switched(attempt: Attempt,receipt: Receipt): Unit
  }
}
