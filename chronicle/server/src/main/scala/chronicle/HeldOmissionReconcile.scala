package chronicle

import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import PiecesPreparationJournal.{Attempt,Key,Origin,Reason,Receipt,State}
import PiecesSwitch.{IndexPoint,Observation}

private[chronicle] object HeldOmissionReconcile {
  /** All fields come from the publication selected by the source pointer, never from a journal. */
  final case class Publication(source: HeldPiecesProof.Source,profile: IndexProfile,form: ManifestVectorForm,count: Int) {
    def binds(b: HeldPiecesProof.Binding): Boolean = b.source==source && b.profile==profile && b.form==form && b.count==count && b.rule==LexicalRule.id
    def binds(a: Attempt): Boolean = source.session==a.key.session && source.generation==a.key.candidate && source.owner==a.binding.owner &&
      source.revision==a.binding.revision && source.revisionBinding==a.binding.revisionBinding && profile.profile==a.binding.profile && count==a.binding.count
  }
  enum ReceiptProblem { case Missing, Conflicting }
  final class Refusal(val problem: ReceiptProblem) extends RuntimeException(problem.toString,null,false,false)
  private[chronicle] def refuse(problem: ReceiptProblem): Nothing = throw StorageFailure(StorageFailureClass.ConflictWithWriter,None,new Refusal(problem))

  /** Check the immutable input mapping without borrowing import authority or requiring that the old
    * source-proof checkpoint still exists. Consent and the deployment may have changed since install. */
  private def maps(r: HeldRestoreJournal.Row,v: HeldRestoreJournal.Receipt): Boolean = {
    import io.circe.Json
    val b=v.binding; val s=b.source; val life=v.life; val attempt=r.cursor.attempt.toString; val id=s.session.toString
    val owners=Set(s.owner); val mode: ManifestMode.Vectors=ManifestMode.Vectors(SearchUnits.profile(b.profile),b.form)
    val originId=Wire.hash(Json.arr(Vector(s.generation.toString,s.revisionBinding.toString,s.lineage.toString,b.profile.profile).map(Json.fromString)*).noSpaces)
    val origin=HeldPublication("chronicle-legacy-publications",s"$id/${s.firstRevision}",Incarnation.Initial.copy(live=true),
      ManifestPin(s.generation.toString,originId),owners,Some(s.owner),b.rule,mode,b.count,v.content.digest)
    val description=DescriptionToken(SessionProjection.piecesNamespace,id,life,s"held/$attempt/${r.pairs.digest}")
    val target=StageSpec(id,life,s"${s.generation}.${v.content.digest}",b.fence.expected,ManifestAuthority(s"held/$attempt",None),b.rule,mode,b.count,
      description,owners,Some(s.owner),None,v.content.digest,None)
    val spec=RestoreSpec(target,origin,attempt)
    b.fence.incarnation==life && r.seal.request==spec && r.effective==spec.copy(target=target.copy(replaces=r.effective.target.replaces)) &&
      r.description.contains(description) && r.pairs==r.seal.pairs && r.appended.next==b.count
  }
  final class Reader(journal: HeldRestoreJournal.Reader,publication: () => Option[Publication],checkpointGuard: () => Unit) {
    // The source is already locked: no restore can install across this negative check. An ADH
    // reader holding only its proof checkpoint must not veto an ordinary headless omission.
    def requireNoInstallation(key: Key): Unit = {
      if(journal.current.exists(r => r.receipt.exists(v => r.seal.binding.source.generation==key.candidate || v.binding.source.generation==key.candidate)))
        refuse(ReceiptProblem.Conflicting)
    }
    def forDetach(key: Key,before: IndexPoint,index: RetrievalUnit): HeldRestoreJournal.Row = {
      checkpointGuard()
      val source=key.session.toString
      // An idempotent creation replay takes the port's source guard. Its in-guard predicate
      // forbids opening an absent life; purge alone only compares the epoch.
      try index.createIncarnation(source,before.life.copy(live=false))(PiecesSwitch.point(index,source)==before)
      catch { case e: RetrievalError if e.code=="stale-claim" || e.code=="conflict" => PiecesSwitch.race("held index point moved") }
      authenticate(key,before,index)
    }
    private def authenticate(key: Key,point: IndexPoint,index: RetrievalReads): HeldRestoreJournal.Row = {
      val r=journal.current.filter(_.receipt.nonEmpty).getOrElse(refuse(ReceiptProblem.Missing))
      val v=r.receipt.get; val t=v.token.stage; val b=v.binding
      val bound=r.cursor.session==key.session && b.source.session==key.session && b.source.generation==key.candidate &&
        r.phase==HeldRestoreJournal.Phase.Sealed && r.cursor.attempt==r.seal.attempt && r.stage.contains(v.token) && v==r.installed(v.life,v.head) &&
        t.source==key.session.toString && t.namespace==SessionProjection.piecesNamespace && t.incarnation==v.life && v.life.live &&
        t.version==v.head.pin.version && t.version==r.effective.target.version && v.life==point.life && point.head.contains(v.head) &&
        r.verification.exists(_.sealedVersion) && maps(r,v) && journal.anchor(t.incarnation,t.version).contains(t) && publication().exists(_.binds(b))
      if(!bound) refuse(ReceiptProblem.Conflicting)
      val status=try index.stageStatus(t) catch { case e: RetrievalError if Set("conflict","stale-claim","invalid")(e.code) => refuse(ReceiptProblem.Conflicting) }
      if(status!=StageStatus(v.content,r.verification,Some(v.head.pin))) refuse(ReceiptProblem.Conflicting)
      r
    }

    /** Called on a fresh snapshot after the writer ended. A changed receipt is not a confirmation,
      * even when a scan of the legacy pointer and the headless life alone would look conclusive. */
    def confirm(expected: HeldRestoreJournal.Row,seen: Observation,index: RetrievalReads)(stillValid: => Boolean): Unit = {
      checkpointGuard()
      val b=expected.seal.binding; val s=b.source
      if(!journal.current.contains(expected)) PublicationPieces.stale()
      if(seen.pointer.contains(s.generation)) {
        if(!stillValid || authenticate(Key(s.session,s.generation),seen.index,index)!=expected) PublicationPieces.stale()
      } else {
        val t=expected.receipt.get.token.stage
        if(!journal.anchor(t.incarnation,t.version).contains(t) || !seen.attempt.exists(a => publication().exists(p => p.source.firstRevision==s.firstRevision && p.binds(a))))
          PublicationPieces.stale()
      }
    }
  }

  enum Outcome {
    case Settled(key: Key,reason: Reason,predecessor: Option[UUID],receipt: Receipt.NotIndexed)
    case StalePublication, ConflictingPoint
  }
  /** For a store without held restorations: no installation can exist, and a predecessor head without a journal
    * receipt is the internal inconsistency it was before held restorations existed; no index call is made. */
  def absent: Reader = new Reader(new HeldRestoreJournal.Reader {
    def current: Option[HeldRestoreJournal.Row] = None
    def anchor(life: Incarnation,version: String): Option[StageToken] = None
  },() => None,() => throw DomainError("internal","pieces predecessor has no journal binding for the current pin"))
  trait Lane { def settle(key: Key): Outcome }

  /** A committed detach already advanced the life. An old pin in the *record* is evidence of
    * what was removed, not permission to remove anything that now happens to occupy the source. */
  def settled(key: Key,publication: Option[Publication],latest: Option[Attempt],point: IndexPoint): Outcome = {
    if(!publication.exists(p => p.source.session==key.session && p.source.generation==key.candidate)) return Outcome.StalePublication
    (latest,publication) match {
      case (Some(a),Some(p)) if a.key==key && p.binds(a) && a.state==State.NotIndexable => (a.reason,a.receipt) match {
        case (Some(why),Some(r: Receipt.NotIndexed)) =>
          val b=a.binding
          val predecessor=b.origin match {
            case Origin.PublishedFill => b.pointer.contains(key.candidate) && r.detached.isEmpty
            case _: Origin.Claimed => !b.pointer.contains(key.candidate)
          }
          val witness=r.detached.fold(b.origin==Origin.PublishedFill || !PiecesSwitch.ownsDraft(a,r.remaining)) { d =>
            d.incarnation.live && d.incarnation.epoch<Long.MaxValue && r.remaining==Incarnation(d.incarnation.epoch+1,false) && (d.pin match {
              case Some(pin) => b.pointer.nonEmpty && b.indexed.forall(i => i.incarnation==d.incarnation && i.expected.exists(_.pin==pin))
              case None => PiecesSwitch.ownsDraft(a,d.incarnation)
            })
          }
          if(predecessor && witness && (why==Reason.Piece)==b.indexed.nonEmpty && point==IndexPoint(r.remaining,None)) Outcome.Settled(key,why,b.pointer,r)
          else Outcome.ConflictingPoint
        case _ => Outcome.ConflictingPoint
      }
      case _ => Outcome.ConflictingPoint
    }
  }
}
