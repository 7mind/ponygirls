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
  final class Raced(message: String) extends RuntimeException(message,null,false,false)
  def race(message: String): Nothing = throw new Raced(message)

  final case class IndexPoint(life: Incarnation,head: Option[ManifestHead])
  def point(index: RetrievalReads,source: String): IndexPoint = IndexPoint(index.incarnation(source),index.manifestHead(source))
  final case class Observation(attempt: Option[Attempt],job: Option[JobState],pointer: Option[UUID],index: IndexPoint)
  def observation(key: Key,attempt: Int,journal: Journal,job: Option[JobState],pointer: Option[UUID],index: RetrievalReads): Observation =
    Observation(journal.history(key).find(_.number==attempt),job,pointer,point(index,key.session.toString))

  /** A competing preparation can advance the ordinal without moving the publication, stage identity,
    * or installed pin. Finding the older attempt somewhere in history is not an exact rollback. */
  def switchObservation(key: Key,attempt: Int,journal: Journal,job: Option[JobState],pointer: Option[UUID],index: RetrievalReads,held: Boolean): Observation =
    if(held) Observation(journal.latest(key).filter(_.number==attempt),job,pointer,point(index,key.session.toString))
    else observation(key,attempt,journal,job,pointer,index)

  private[chronicle] def ownsDraft(a: Attempt,life: Incarnation): Boolean =
    a.binding.indexed.exists(i => i.incarnation==life && i.expected.isEmpty &&
      a.description.contains(DescriptionToken(SessionProjection.piecesNamespace,a.key.session.toString,i.incarnation,a.request)))

  private def withdrawal(a: Attempt,before: IndexPoint): Receipt.NotIndexed = {
    if(before.life.live && (before.head.nonEmpty || ownsDraft(a,before.life)))
      Receipt.NotIndexed(Some(Detached(before.life,before.head.map(_.pin))),Incarnation(Math.addExact(before.life.epoch,1L),false))
    else Receipt.NotIndexed(None,before.life)
  }

  def installSealed(a: Attempt,before: IndexPoint,index: RetrievalUnit)(probe: => Option[ManifestAuthority]): Receipt.Installed = {
    val source=a.key.session.toString
    val i=a.binding.indexed.getOrElse(throw DomainError("internal","sealed pieces lack an index binding"))
    val token=a.stage.getOrElse(throw DomainError("internal","sealed pieces lack a stage token"))
    val version=a.version.get
    val progress=StageProgress(a.binding.count,i.digest)
    Check(token.namespace==SessionProjection.piecesNamespace && token.source==source && token.incarnation==i.incarnation &&
      i.incarnation.live && token.version==version && a.description.contains(DescriptionToken(token.namespace,source,i.incarnation,a.request)) &&
      a.pairs==i.pairCount && a.appended==progress,"internal","inconsistent sealed pieces binding")
    if(before.life!=i.incarnation || before.head!=i.expected) race("pieces incarnation, pin or metadata changed after preparation")
    Check(index.stageStatus(token)==StageStatus(progress,Some(SealProgress(a.checked,true)),None),"internal","sealed pieces checkpoint changed")
    val pin=index.installStage(token)(probe)
    Check(pin.version==version && pin.id.nonEmpty,"internal","pieces install returned a different version")
    Receipt.Installed(pin)
  }

  private final case class Pending(attempt: Attempt,before: IndexPoint)
  final class Switch private[PiecesSwitch] () {
    private[PiecesSwitch] var pending=Option.empty[Pending]
    private[PiecesSwitch] var outcome=Option.empty[Receipt]
    private[PiecesSwitch] var restored=Option.empty[HeldRestoreJournal.Row]

    def install(claim: Claim,key: Key,basis: PublicationPieces.Basis,count: Int,prepared: Option[Attempt],
      journal: Journal,index: RetrievalUnit,held: => HeldOmissionReconcile.Reader)(live: => Boolean): Unit = {
      val ready=prepared.getOrElse(race("publication preparation lost its authority"))
      val a=journal.history(key).lastOption.getOrElse(throw DomainError("internal","terminal pieces preparation is missing"))
      if(a.number>ready.number) race("terminal pieces preparation was replaced")
      Check(a==ready && a.key==key && a.receipt.isEmpty,"internal","terminal pieces preparation binding changed")
      val b=a.binding
      if(b.basis!=basis) race("prepared publication stage or predecessor changed")
      Check(b==claimed(claim,basis,count,b.indexed),"internal","terminal pieces preparation does not bind this claim and count")
      val source=key.session.toString
      val before=point(index,source)
      pending=Some(Pending(a,before))
      // Do not hand the port the stored authority as authorization. The stable fields above are checked against
      // the locked claim, and the live predicate is evaluated only when the port invokes this by-name probe.
      var lost=false
      def probe: Option[ManifestAuthority] = {
        lost = !live
        Option.unless(lost)(a.authority)
      }
      val receipt=(a.state,a.reason) match {
        case (State.Sealed,None) =>
          try installSealed(a,before,index)(probe) catch {
            case failure: RetrievalError if failure.code=="stale-claim" && lost => race("publication authority expired at install")
          }
        case (State.NotIndexable,Some(reason)) =>
          Check((reason==Reason.Piece)==b.indexed.nonEmpty,"internal","not-indexable reason does not match its preparation binding")
          if(before.head.isEmpty) basis.pointer.foreach { g =>
            pending=None
            held.requireNoInstallation(Key(key.session,g))
            pending=Some(Pending(a,before))
          }
          before.head.foreach { head =>
            Check(before.life.live,"internal","detached pieces incarnation has a pin")
            val predecessor=basis.pointer.flatMap(generation => journal.history(Key(key.session,generation)).lastOption)
            predecessor.flatMap(_.receipt) match {
              case Some(Receipt.Installed(pin)) =>
                val i=predecessor.flatMap(_.binding.indexed).getOrElse(throw DomainError("internal","installed predecessor lacks an incarnation"))
                if(before.life!=i.incarnation || head.pin!=pin) race("pieces predecessor incarnation or pin changed before detach")
              case Some(_: Receipt.NotIndexed) => race("omitted predecessor has an unexpected head")
              case None =>
                val old=Key(key.session,basis.pointer.getOrElse(race("unbound predecessor head")))
                pending=None // recovery cannot certify the before-state until this witness is authenticated
                val reader=held
                // An idempotent creation replay takes the port's source guard. Its in-guard
                // predicate forbids opening an absent life; purge alone only compares the epoch.
                try index.createIncarnation(source,before.life.copy(live=false))(point(index,source)==before)
                catch { case e: RetrievalError if e.code=="stale-claim" || e.code=="conflict" => race("held index point moved") }
                restored=Some(reader.authenticate(old,before,index))
                if(b.indexed.exists(_.expected!=Some(head))) race("held metadata changed after omission preparation")
                pending=Some(Pending(a,before))
            }
            if(b.indexed.exists(i => i.incarnation!=before.life || !i.expected.exists(_.pin==head.pin)))
              race("prepared pieces incarnation or pin changed before detach")
          }
          if(!live) throw new Refused
          val recorded=withdrawal(a,before)
          // A foreign headless incarnation already serves nothing. Its drafts belong to the sweep.
          recorded.detached.foreach(old => index.purgeManifest(source,old.incarnation))
          recorded
        case _ => throw DomainError("internal","pieces preparation is not terminal")
      }
      outcome=Some(receipt)
      journal.switched(a,receipt)
    }
  }

  /** Recovery runs outside the rolled-back (or committed) scope and never calls its write callback again. */
  def run(write: Switch => Boolean)(observe: (Key,Int,Option[HeldRestoreJournal.Row]) => Observation): Boolean = {
    val switch=new Switch
    try write(switch) catch {
      case _: Refused => false
      case e: Raced => throw StorageFailure(StorageFailureClass.ConflictWithWriter,None,e)
      case e: RetrievalError => throw PiecesPreparation.storageFailure(e)
      case NonFatal(e) if switch.pending.nonEmpty && StorageFailure.classOf(e).exists(c =>
        c==StorageFailureClass.OutcomeUnknown || c==StorageFailureClass.Unavailable) =>
        val Pending(before,point)=switch.pending.get
        val seen=try observe(before.key,before.number,switch.restored) catch { case NonFatal(read) => if(read ne e) e.addSuppressed(read); throw e }
        val current=seen.attempt.filter(a => a.copy(receipt=None)==before).flatMap(_.receipt)
        val committed=current.exists {
          case Receipt.Installed(pin) => before.state==State.Sealed && before.version.contains(pin.version) &&
            before.binding.indexed.exists(_.incarnation==seen.index.life) && seen.index.head.exists(_.pin==pin)
          case receipt: Receipt.NotIndexed => before.state==State.NotIndexable && receipt==withdrawal(before,point) &&
            seen.index==IndexPoint(receipt.remaining,None)
        }
        if(committed && switch.outcome.forall(current.contains) && seen.job.contains(JobState.Complete) && seen.pointer.contains(before.key.candidate)) true
        else if(seen.attempt.contains(before) && seen.job.contains(JobState.Running) && seen.pointer==before.binding.basis.pointer && seen.index==point)
          throw StorageFailure(StorageFailureClass.ConflictWithWriter,None,e)
        else throw e // Mixed or already superseded: do not claim success or authorize another switch.
    }
  }
}
