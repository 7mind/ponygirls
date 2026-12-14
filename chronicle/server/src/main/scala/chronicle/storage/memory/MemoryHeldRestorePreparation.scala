package chronicle.storage.memory

import chronicle.*
import java.util.UUID

/** A worker owns no durable state. Reopening on the same archive uses its current deployment handle. */
private[chronicle] final class MemoryHeldRestorePreparation(archive: MemoryArchive) extends HeldRestoreWork.Lane {
  def writer: HeldRestorePreparation = new HeldRestoreWriter(this)
  def unit[A](id: UUID,proofWrite: Boolean)(work: HeldRestoreWork.Scope => A): A = archive.admitHeldProof {
    archive.publicationSearchUnits.heldRestoreUnit(id) { (pieces,history,held,restore) =>
      new MemoryHeldPiecesProof(archive).joinedRestoreView(id,pieces,held,proofWrite) { v =>
        val seeks=new HeldRestoreWork.TagSeek {
          def counts(b: HeldPiecesProof.Binding)={ pieces.layout; archive.heldTagCounts(b.source.lineage.get.id).getOrElse(PublicationPieces.stale()) }
          def locate(b: HeldPiecesProof.Binding,tag: String): String = {
            val m=counts(b); if(!m.contains(tag)) PublicationPieces.stale(); m.rangeUntil(tag).size.toString
          }
          def read(b: HeldPiecesProof.Binding,locator: String)=counts(b).drop(locator.toInt).headOption.map(_._1)
        }
        work(new HeldRestoreWork.Scope { def hasSourceLock=true; def tags=seeks; def index=pieces; def source=v; def ordinary=k => { pieces.layout; history.history(k) }; def journal=restore
          def forgetEndedProof(r: HeldRestoreJournal.Row): Unit=HeldRestoreWork.forgetEnded(r,v,restore)(held.erase())
        })
      }
    }
  }
}
