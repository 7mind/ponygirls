package chronicle

import ponygirls.retrieval.*
import PublicationPieces.{Plan,Range,RangeKind,Selection}
import PiecesPreparationJournal.{Key,Receipt,State}

private[chronicle] object PiecesCarry {
  val WorkingSlots=128
  private val PieceDigest="[0-9a-f]{64}".r

  def proven(scope: PiecesPreparation.Scope,key: Key,plan: Plan,life: Incarnation,head: Option[ManifestHead],
    owner: String,form: ManifestVectorForm): Option[ManifestPin] = {
    val inherited=plan.ranges.filter(_.kind==RangeKind.Inherited)
    if(inherited.isEmpty || !life.live || head.isEmpty) None else for {
      parent <- plan.parent
      attempt <- scope.journal.history(Key(key.session,parent.generation)).lastOption
      pin <- attempt.receipt.collect { case Receipt.Installed(pin) => pin }
      if head.exists(_.pin==pin)
      indexed=attempt.binding.indexed.getOrElse(throw DomainError("internal","installed parent has no pieces binding"))
      if indexed.incarnation==life
      // Ordinary Chronicle installs use the namespace's executable lexical rule and the sole owner as both
      // attributions. The executable Chronicle profile identity includes the immutable embedding space ID.
      if attempt.binding.owner==owner && attempt.binding.profile==scope.profile.policy && indexed.form==form
      if inherited.forall(_.end<=attempt.binding.count)
    } yield {
      val progress=StageProgress(attempt.binding.count,indexed.digest)
      Check(plan.basis.pointer.contains(parent.generation) && attempt.state==State.Sealed && attempt.version.contains(pin.version) &&
        attempt.appended==progress && attempt.checked==progress.next,"internal","inconsistent installed parent binding")
      val token=attempt.stage.getOrElse(throw DomainError("internal","installed parent has no pieces token"))
      Check(token.namespace==SessionProjection.piecesNamespace && token.source==key.session.toString &&
        token.incarnation==life && token.version==pin.version,"internal","installed parent has a different stage identity")
      Check(scope.index.stageStatus(token)==StageStatus(progress,Some(SealProgress(progress.next,true)),Some(pin)),
        "internal","installed parent checkpoint disagrees with its receipt")
      pin
    }
  }

  def range(plan: Plan,first: Int,parent: Option[ManifestPin]): Range =
    if(parent.isEmpty) Range(first,plan.count-first,RangeKind.Fresh) else
      PublicationPieces.windows(plan,first,plan.count,Selection.Whole).nextOption()
        .filter(_.first==first).getOrElse(throw DomainError("internal","publication plan does not cover its logical slots"))

  def digest(index: RetrievalReads,source: String,pin: ManifestPin,prior: StageProgress,count: Int): StageProgress = {
    val page=try index.manifestPieces(source,pin,prior.next,count) catch {
      // For a valid bounded read of this exact pin, conflict means the installed pin no longer answers.
      case e: RetrievalError if e.code=="conflict" => PublicationPieces.stale()
    }
    if(page.size!=count || page.iterator.zipWithIndex.exists { (p,n) =>
      p.ordinal!=prior.next+n || !p.hasVector || !PieceDigest.matches(p.digest)
    }) throw RetrievalError.unavailable(UnavailableReason.Incomplete)
    page.foldLeft(prior)((state,piece) => StageProgress.combine(state,piece.digest))
  }
}
