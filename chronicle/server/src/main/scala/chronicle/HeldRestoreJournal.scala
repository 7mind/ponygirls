package chronicle

import java.util.UUID
import ponygirls.retrieval.*

/** Separate from both the ordinary publication history and the held-source checkpoint. No piece,
  * component vector or callable proof is recorded. A stage anchor is for one exact life and version.
  * appended is the persisted fold accepted by the port, not proof of each prefix. Source changes
  * between proof and append are detected at seal. ContentChanged loses this work and requires reproof. */
private[chronicle] object HeldRestoreJournal {
  final case class Cursor(session: UUID,attempt: UUID,sequence: Long)
  enum Phase { case Description, Pairs, Begin, Append, Verify, Sealed, ContentChanged, Retired }
  enum Refusal(val code: String) { case ContentChanged extends Refusal("held-content-changed") }
  /** Fixed published revision pair index or a physical generated-tag locator, authenticated by digest. */
  final case class Seek(fixed: Option[Int],tag: String,digest: String)
  /** Stored in the exact sealed row: its cursor/attempt, stage, source binding, descriptor and
    * appended commitment are part of this receipt. Only the installed index point is new data. */
  final case class Receipt(at: Cursor,token: RestoreToken,binding: HeldPiecesProof.Binding,content: StageProgress,life: Incarnation,head: ManifestHead)
  final case class Row(cursor: Cursor,seal: HeldPiecesProof.Seal,effective: RestoreSpec,phase: Phase,
    description: Option[DescriptionToken],pairs: HeldPiecesProof.Pairs,seek: Option[Seek],
    stage: Option[RestoreToken],appended: StageProgress,verification: Option[SealProgress],receipt: Option[Receipt]) {
    def ended: Boolean=phase==Phase.ContentChanged || phase==Phase.Retired
    def installed(life: Incarnation,head: ManifestHead): Receipt = Receipt(cursor,stage.get,seal.binding,appended,life,head)
  }
  trait Reader {
    def current: Option[Row]
    def anchor(life: Incarnation,version: String): Option[StageToken]
  }
  trait Journal extends Reader {
    def save(row: Row): Unit
  }
}
