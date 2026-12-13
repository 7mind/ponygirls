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
  final case class Reader(journal: HeldRestoreJournal.Reader,publication: () => Option[Publication]) {
    def authenticate(key: Key,point: IndexPoint,index: RetrievalReads): HeldRestoreJournal.Row = {
      val r=journal.current.filter(_.receipt.nonEmpty).getOrElse(PiecesSwitch.race("no installation receipt for the pieces predecessor"))
      val v=r.receipt.get; val t=v.token.stage; val b=v.binding; val fresh=r.seal.request; val target=fresh.target
      val bound=r.cursor.session==key.session && b.source.session==key.session && b.source.generation==key.candidate &&
        r.phase==HeldRestoreJournal.Phase.Sealed && r.cursor.attempt==r.seal.attempt && r.stage.contains(v.token) && v==r.installed(v.life,v.head) &&
        t.source==key.session.toString && t.namespace==SessionProjection.piecesNamespace && t.incarnation==v.life && v.life.live &&
        t.version==v.head.pin.version && v.life==point.life && point.head.contains(v.head) && r.verification.exists(_.sealedVersion) &&
        fresh.checkpoint==r.cursor.attempt.toString && target.source==t.source && target.incarnation==t.incarnation && target.version==t.version &&
        r.description.contains(target.description) && r.pairs==r.seal.pairs && r.effective==fresh.copy(target=target.copy(replaces=r.effective.target.replaces)) &&
        v.content==StageProgress(b.count,fresh.held.contentDigest) && target.chunkCount==b.count && target.contentDigest==v.content.digest &&
        target.mode==ManifestMode.Vectors(SearchUnits.profile(b.profile),b.form) && target.owners==Set(b.source.owner) &&
        journal.anchor(t.incarnation,t.version).contains(t) && publication().exists(_.binds(b))
      if(!bound) PiecesSwitch.race("held installation receipt conflicts with the current publication or index point")
      val status=try index.stageStatus(t) catch { case e: RetrievalError if Set("conflict","stale-claim","invalid")(e.code) => PiecesSwitch.race("held stage moved") }
      if(status!=StageStatus(v.content,r.verification,Some(v.head.pin))) PiecesSwitch.race("held installation commitment changed")
      r
    }

    /** Called on a fresh snapshot after the writer ended. A changed receipt is not a confirmation,
      * even when a scan of the legacy pointer and the headless life alone would look conclusive. */
    def confirm(expected: HeldRestoreJournal.Row,seen: Observation,index: RetrievalReads)(stillValid: => Boolean): Unit = {
      val b=expected.seal.binding; val s=b.source
      if(!journal.current.contains(expected)) PublicationPieces.stale()
      if(seen.pointer.contains(s.generation)) {
        if(!stillValid || authenticate(Key(s.session,s.generation),seen.index,index)!=expected) PublicationPieces.stale()
      } else if(!seen.attempt.exists(a => publication().exists(p => p.source.firstRevision==s.firstRevision && p.binds(a)))) PublicationPieces.stale()
    }
  }

  enum Outcome {
    case Settled(key: Key,reason: Reason,predecessor: Option[UUID],receipt: Receipt.NotIndexed)
    case StalePublication, ConflictingPoint
  }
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
