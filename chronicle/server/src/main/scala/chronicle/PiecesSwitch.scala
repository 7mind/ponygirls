package chronicle

import chronicle.api.JobState
import java.util.UUID
import ponygirls.retrieval.*
import scala.util.control.NonFatal

/** The Chronicle half of T4's joint switch. Call only in the positive legacy branch, with the source,
  * job and staged write already guarded. This path reads headers and the bounded journal, not payload. */
private[chronicle] object PiecesSwitch {
  import PiecesPreparationJournal.*

  final class Refused extends RuntimeException("publication did not complete its switch",null,false,false)
  private final class Raced(message: String) extends RuntimeException(message,null,false,false)
  def race(message: String): Nothing = throw new Raced(message)

  final case class IndexPoint(life: Incarnation,head: Option[ManifestHead])
  private def point(index: RetrievalReads,source: String): IndexPoint = IndexPoint(index.incarnation(source),index.manifestHead(source))
  final case class Observation(attempt: Option[Attempt],job: Option[JobState],pointer: Option[UUID],index: IndexPoint)
  def observation(key: Key,attempt: Int,journal: Journal,job: Option[JobState],pointer: Option[UUID],index: RetrievalReads): Observation =
    Observation(journal.history(key).find(_.number==attempt),job,pointer,point(index,key.session.toString))

  private final case class Pending(attempt: Attempt,before: IndexPoint)
  final class Switch private[PiecesSwitch] () {
    private[PiecesSwitch] var pending=Option.empty[Pending]
    private[PiecesSwitch] var outcome=Option.empty[Receipt]

    def install(claim: Claim,key: Key,basis: PublicationPieces.Basis,count: Int,prepared: Option[Attempt],
      journal: Journal,index: RetrievalUnit)(live: => Boolean): Unit = {
      val ready=prepared.getOrElse(race("publication preparation lost its authority"))
      val a=journal.history(key).lastOption.getOrElse(throw DomainError("internal","terminal pieces preparation is missing"))
      if(a.number>ready.number) race("terminal pieces preparation was replaced")
      Check(a==ready && a.key==key && a.receipt.isEmpty,"internal","terminal pieces preparation binding changed")
      val b=a.binding
      if(b.basis!=basis) race("prepared publication stage or predecessor changed")
      Check(b==Binding(claim.jobId,claim.runId,claim.fence,claim.owner,claim.targetEpoch,claim.indexingEpoch,
        claim.profile,claim.revision,claim.revisionBinding.id,basis,count,b.indexed),"internal","terminal pieces preparation does not bind this claim and count")
      val source=key.session.toString
      val before=point(index,source)
      pending=Some(Pending(a,before))
      // Do not hand the port the stored authority as authorization. The stable fields above are checked against
      // the locked claim, and the live predicate is evaluated only when the port invokes this by-name probe.
      var lost=false
      def probe: Option[ManifestAuthority] = {
        lost = !live
        Option.unless(lost)(ManifestAuthority(s"chronicle-pieces/${claim.profile}/${claim.targetEpoch}/${claim.indexingEpoch}",
          Some(s"${claim.jobId}/${claim.runId}/${claim.fence}")))
      }
      val receipt=(a.state,a.reason) match {
        case (State.Sealed,None) =>
          val i=b.indexed.getOrElse(throw DomainError("internal","sealed pieces lack an index binding"))
          val token=a.stage.getOrElse(throw DomainError("internal","sealed pieces lack a stage token"))
          val version=a.version.get
          val progress=StageProgress(count,i.digest)
          Check(token.namespace==SessionProjection.piecesNamespace && token.source==source && token.incarnation==i.incarnation &&
            i.incarnation.live && token.version==version && a.description.contains(DescriptionToken(token.namespace,source,i.incarnation,a.request)) &&
            a.pairs==i.pairCount && a.appended==progress && a.checked==count,"internal","inconsistent sealed pieces binding")
          if(before.life!=i.incarnation || before.head!=i.expected) race("pieces incarnation, pin or metadata changed after preparation")
          Check(index.stageStatus(token)==StageStatus(progress,Some(SealProgress(count,true)),None),"internal","sealed pieces checkpoint changed")
          val pin=try index.installStage(token)(probe) catch {
            case failure: RetrievalError if failure.code=="stale-claim" && lost => race("publication authority expired at install")
          }
          Check(pin.version==version && pin.id.nonEmpty,"internal","pieces install returned a different version")
          Receipt.Installed(pin)
        case (State.NotIndexable,Some(reason)) =>
          Check((reason==Reason.Piece)==b.indexed.nonEmpty,"internal","not-indexable reason does not match its preparation binding")
          if(before.life.live) {
            val predecessor=basis.pointer.flatMap(generation => journal.history(Key(key.session,generation)).lastOption)
            val installed=predecessor.flatMap(_.receipt.collect { case Receipt.Installed(pin) => pin })
            // A successor can be open without a head. The predecessor's receipt fences its incarnation even then.
            // Without a predecessor pin, only this preparation's own live draft can authorize a detach.
            installed match {
              case Some(pin) =>
                val held=predecessor.flatMap(_.binding.indexed).getOrElse(throw DomainError("internal","installed predecessor lacks an incarnation"))
                if(before.life!=held.incarnation || !before.head.exists(_.pin==pin)) race("pieces predecessor incarnation or pin changed before detach")
              case None =>
                Check(before.head.isEmpty,"internal","pieces predecessor has no journal binding for the current pin")
                if(!b.indexed.exists(i => i.incarnation==before.life && i.expected.isEmpty &&
                  a.description.contains(DescriptionToken(SessionProjection.piecesNamespace,source,i.incarnation,a.request))))
                  race("headless pieces incarnation is not bound to this preparation")
            }
            if(b.indexed.exists(i => i.incarnation!=before.life || i.expected.map(_.pin)!=before.head.map(_.pin)))
              race("prepared pieces incarnation or pin changed before detach")
          } else Check(before.head.isEmpty,"internal","detached pieces incarnation has a pin")
          if(!live) throw new Refused
          if(before.life.live) {
            index.purgeManifest(source,before.life)
            Receipt.NotIndexed(Some(Detached(before.life,before.head.map(_.pin))),Incarnation(Math.addExact(before.life.epoch,1L),false))
          } else Receipt.NotIndexed(None,before.life)
        case _ => throw DomainError("internal","pieces preparation is not terminal")
      }
      outcome=Some(receipt)
      journal.switched(a,receipt)
    }
  }

  /** Recovery runs outside the rolled-back (or committed) scope and never calls its write callback again. */
  def run(write: Switch => Boolean)(observe: (Key,Int) => Observation): Boolean = {
    val switch=new Switch
    try write(switch) catch {
      case _: Refused => false
      case e: Raced => throw StorageFailure(StorageFailureClass.ConflictWithWriter,None,e)
      case e: RetrievalError => throw PiecesPreparation.storageFailure(e)
      case NonFatal(e) if switch.pending.nonEmpty && StorageFailure.classOf(e).exists(c =>
        c==StorageFailureClass.OutcomeUnknown || c==StorageFailureClass.Unavailable) =>
        val Pending(before,point)=switch.pending.get
        val seen=try observe(before.key,before.number) catch { case NonFatal(read) => if(read ne e) e.addSuppressed(read); throw e }
        val current=seen.attempt.filter(a => a.copy(receipt=None)==before).flatMap(_.receipt)
        val committed=current.exists {
          case Receipt.Installed(pin) => before.state==State.Sealed && before.version.contains(pin.version) &&
            before.binding.indexed.exists(_.incarnation==seen.index.life) && seen.index.head.exists(_.pin==pin)
          case Receipt.NotIndexed(detached,remaining) => before.state==State.NotIndexable &&
            detached==Option.when(point.life.live)(Detached(point.life,point.head.map(_.pin))) &&
            remaining==Incarnation(if(point.life.live) Math.addExact(point.life.epoch,1L) else point.life.epoch,false) &&
            seen.index==IndexPoint(remaining,None)
        }
        if(committed && switch.outcome.forall(current.contains) && seen.job.contains(JobState.Complete) && seen.pointer.contains(before.key.candidate)) true
        else if(seen.attempt.contains(before) && seen.job.contains(JobState.Running) && seen.pointer==before.binding.basis.pointer && seen.index==point)
          throw StorageFailure(StorageFailureClass.ConflictWithWriter,None,e)
        else throw e // Mixed or already superseded: do not claim success or authorize another switch.
    }
  }
}
