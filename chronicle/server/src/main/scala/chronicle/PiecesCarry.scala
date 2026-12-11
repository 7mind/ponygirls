package chronicle

import ponygirls.retrieval.*
import PublicationPieces.{Plan,Range,RangeKind,Selection}
import PiecesPreparationJournal.{Key,Receipt,State}

private[chronicle] object PiecesCarry {
  val WorkingSlots=128
  private val PieceDigest="[0-9a-f]{64}".r

  final case class Proven(pin: ManifestPin,progress: StageProgress)
  final case class ProofRefusal(source: String,life: Incarnation,pin: ManifestPin,error: RetrievalError) extends RuntimeException(error)

  def proven(scope: PiecesPreparation.Scope,key: Key,plan: Plan,life: Incarnation,head: Option[ManifestHead],
    owner: String,form: ManifestVectorForm): Option[Proven] = {
    val inherited=plan.ranges.filter(_.kind==RangeKind.Inherited)
    if(inherited.isEmpty || !life.live || head.isEmpty) None else for {
      parent <- plan.parent
      attempt <- scope.journal.history(Key(key.session,parent.generation)).lastOption
      pin <- attempt.receipt.collect { case Receipt.Installed(pin) => pin }
      if head.exists(_.pin==pin)
      indexed=attempt.binding.indexed.getOrElse(throw DomainError("internal","installed parent has no pieces binding"))
      if indexed.incarnation==life
      proof=checkpoint(scope,key,plan,parent,attempt,indexed,life,pin)
      // Ordinary Chronicle installs use the namespace's executable lexical rule and the sole owner as both
      // attributions. The executable Chronicle profile identity includes the immutable embedding space ID.
      if attempt.binding.owner==owner && attempt.binding.profile==scope.profile.policy && indexed.form==form
      if inherited.forall(_.end<=proof.progress.next)
    } yield proof
  }

  private def checkpoint(scope: PiecesPreparation.Scope,key: Key,plan: Plan,parent: PublicationPieces.Identity,
    attempt: PiecesPreparationJournal.Attempt,indexed: PiecesPreparationJournal.Indexed,life: Incarnation,pin: ManifestPin): Proven = {
    val source=key.session.toString
    val progress=StageProgress(attempt.binding.count,indexed.digest)
    Check(plan.basis.pointer.contains(parent.generation) && attempt.state==State.Sealed && attempt.version.contains(pin.version) &&
      progress.next>=0 && PieceDigest.matches(progress.digest) && attempt.appended==progress && attempt.checked==progress.next,
      "internal","inconsistent installed parent binding")
    val token=attempt.stage.getOrElse(throw DomainError("internal","installed parent has no pieces token"))
    Check(token.namespace==SessionProjection.piecesNamespace && token.source==source && token.incarnation==life &&
      token.version==pin.version,"internal","installed parent has a different stage identity")
    val status=try scope.index.stageStatus(token) catch {
      case e: RetrievalError if e.code=="stale-claim" => throw ProofRefusal(source,life,pin,e)
    }
    if(status!=StageStatus(progress,Some(SealProgress(progress.next,true)),Some(pin)))
      throw ProofRefusal(source,life,pin,RetrievalError("incomplete-generation","installed parent checkpoint disagrees with its receipt"))
    Proven(pin,progress)
  }

  def range(plan: Plan,first: Int,parent: Option[ManifestPin]): Range =
    if(parent.isEmpty) Range(first,plan.count-first,RangeKind.Fresh) else
      PublicationPieces.windows(plan,first,plan.count,Selection.Whole).nextOption()
        .filter(_.first==first).getOrElse(throw DomainError("internal","publication plan does not cover its logical slots"))

  def sample(index: RetrievalReads,source: String,pin: ManifestPin,first: Int,count: Int): Vector[ManifestPiece] = {
    val page=try index.manifestPieces(source,pin,first,count) catch {
      // For a valid bounded read of this exact pin, conflict means the installed pin no longer answers.
      case e: RetrievalError if e.code=="conflict" => PublicationPieces.stale()
    }
    if(page.size!=count || page.iterator.zipWithIndex.exists { (p,n) =>
      p.ordinal!=first+n || !p.hasVector || !PieceDigest.matches(p.digest)
    }) throw RetrievalError.unavailable(UnavailableReason.Incomplete)
    page
  }
}
