package chronicle

import java.util.UUID
import scala.util.control.NonFatal
import ponygirls.retrieval.*
import HeldRestoreJournal.{Receipt,Row}
import HeldRestorePreparation.Outcome.Prepared
import HeldPiecesWork.Subject

private[chronicle] object HeldRestoreSwitch {
  final case class Read(index: RetrievalReads,source: HeldPiecesWork.View,journal: HeldRestoreJournal.Reader,
    ordinary: PiecesPreparationJournal.Key => Vector[PiecesPreparationJournal.Attempt],sameSpaceIdentity: HeldPiecesProof.Binding => Boolean)
  trait Lane {
    def preparation: HeldRestoreWork.Lane
    def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A
    /** In recovery the snapshot must also exclude a still-in-flight writer, not merely its changes. */
    def read[A](id: UUID,ended: Option[String])(work: Read => A): A
  }
  private final case class Witness(subject: Subject,proof: Option[HeldPiecesWork.Row],row: Option[Row],anchor: Option[StageToken],
    ordinary: Vector[PiecesPreparationJournal.Attempt],life: Incarnation,head: Option[ManifestHead],status: StageStatus) {
    def prepared(h: Prepared): Boolean = {
      val r=h.row; val t=h.token.stage
      row.contains(r) && anchor.contains(t) && life==t.incarnation && life.live && head==r.effective.target.expected &&
        status==StageStatus(r.appended,r.verification,None) && !ordinary.exists(_.receipt.exists(_.isInstanceOf[PiecesPreparationJournal.Receipt.NotIndexed])) && (subject match {
          case Subject.Ready(b,meta,layout) if b==r.seal.binding => proof.exists(p => p.done && p.omission.isEmpty &&
            p.basis==HeldPiecesWork.fingerprint(b,meta)+layout && HeldPiecesWork.seal(b,p)==r.seal)
          case _ => false
        })
    }
    def installed(receipt: Receipt): Witness = {
      val next=subject match {
        case Subject.Ready(b,meta,layout) => Subject.Ready(b.copy(fence=b.fence.copy(expected=Some(receipt.head))),meta,layout)
        case _ => PublicationPieces.stale()
      }
      copy(subject=next,row=row.map(_.copy(receipt=Some(receipt))),head=Some(receipt.head),status=status.copy(installed=Some(receipt.head.pin)))
    }
  }
  private def inspect(index: RetrievalReads,source: HeldPiecesWork.View,journal: HeldRestoreJournal.Reader,
    ordinary: PiecesPreparationJournal.Key => Vector[PiecesPreparationJournal.Attempt],h: Prepared): Witness = {
    val t=h.token.stage; val b=h.row.seal.binding
    Witness(source.subject(),source.checkpoint(),journal.current,journal.anchor(t.incarnation,t.version),
      ordinary(PiecesPreparationJournal.Key(b.source.session,b.source.generation)),index.incarnation(t.source),index.manifestHead(t.source),index.stageStatus(t))
  }
  private def check(ok: Boolean): Unit = Check(ok,"conflict","held installation does not match the sealed attempt")
}

/** An uninstalled handoff or a replay of that very handoff; neither is serving authority. */
private[chronicle] final class HeldRestoreSwitch(lane: HeldRestoreSwitch.Lane) {
  import HeldRestoreSwitch.*
  private def authenticate(stored: Row,h: Prepared): Unit = {
    if(stored.cursor.attempt!=h.row.cursor.attempt) PublicationPieces.stale()
    check(stored.copy(receipt=None)==h.row && stored.stage.contains(h.token))
  }
  private def replay(v: Read,h: Prepared,r: Row): Receipt = {
    val receipt=r.receipt.get; val t=h.token.stage; val b=h.row.seal.binding
    authenticate(r,h); check(receipt==r.installed(t.incarnation,receipt.head))
    val current=v.source.subject() match {
      case Subject.Ready(now,_,_) => now.copy(fence=b.fence)==b
      case Subject.SameSpace => v.sameSpaceIdentity(b)
      case _ => false
    }
    if(!current || v.index.incarnation(t.source)!=receipt.life || !v.index.manifestHead(t.source).contains(receipt.head)) PublicationPieces.stale()
    check(receipt.head.pin.version==t.version && v.journal.anchor(t.incarnation,t.version).contains(t) &&
      v.index.stageStatus(t)==StageStatus(r.appended,r.verification,Some(receipt.head.pin)))
    receipt
  }
  def install(h: Prepared): Receipt = {
    val r=h.row; val t=h.token.stage; val id=r.cursor.session
    check(r.cursor.attempt==r.seal.attempt && id==r.seal.binding.source.session && t.source==id.toString)
    check(r.receipt.isEmpty && r.phase==HeldRestoreJournal.Phase.Sealed && r.stage.contains(h.token) && r.verification.exists(_.sealedVersion) &&
      r.appended==StageProgress(r.seal.binding.count,r.seal.request.held.contentDigest))
    def recorded=lane.read(id,None)(v => v.journal.current.filter(_.receipt.nonEmpty).map(replay(v,h,_)))
    recorded.getOrElse {
      var before=Option.empty[Witness]; var intended=Option.empty[(Witness,Receipt)]; var transaction=Option.empty[String]
      try {
        val written=lane.write(id) { (s,xid) =>
          val stored=s.journal.current.getOrElse(PublicationPieces.stale()); authenticate(stored,h)
          if(stored.receipt.nonEmpty) None // a peer installed between the read and admission
          else Some(new HeldRestoreWriter(lane.preparation).withPrepared(s,h) { (proof,authority) =>
            val prior=inspect(s.index,s.source,s.journal,s.ordinary,h)
            if(!prior.prepared(h)) PublicationPieces.stale()
            transaction=xid; before=Some(prior)
            var failed=Option.empty[Throwable]
            val guarded=new HeldProof { def verify(a: HeldAccess): Boolean = try proof.verify(a) catch { case NonFatal(e) => failed=Some(e); throw e } }
            // requireProof translates verifier exceptions to stale-claim. I/O is not a negative proof.
            val pin=try s.index.restore(h.token)(authority(),guarded) catch { case NonFatal(_) if failed.nonEmpty => throw failed.get }
            val head=s.index.manifestHead(t.source).filter(_.pin==pin).getOrElse(throw DomainError("conflict","restored pin is not current"))
            val receipt=r.installed(t.incarnation,head)
            check(pin.version==t.version && s.index.incarnation(t.source)==t.incarnation && s.index.stageStatus(t)==StageStatus(r.appended,r.verification,Some(pin)))
            intended=Some(prior.installed(receipt) -> receipt)
            s.journal.save(r.copy(receipt=Some(receipt))); receipt
          })
        }
        written.orElse(recorded).getOrElse(PublicationPieces.stale())
      } catch { case NonFatal(e) if before.nonEmpty && StorageFailure.classOf(e).exists(k => k==StorageFailureClass.OutcomeUnknown || k==StorageFailureClass.Unavailable) =>
        val seen=try lane.read(id,transaction)(v => inspect(v.index,v.source,v.journal,v.ordinary,h)) catch {
          case NonFatal(read) => if(read ne e) e.addSuppressed(read); throw e
        }
        intended.collect { case (`seen`,receipt) => receipt }.getOrElse {
          if(before.contains(seen)) throw StorageFailure(StorageFailureClass.ConflictWithWriter,None,e)
          throw e
        }
      }
    }
  }
}
