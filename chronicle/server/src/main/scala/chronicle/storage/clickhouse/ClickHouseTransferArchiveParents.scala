package chronicle.storage.clickhouse

import chronicle.storage.transfer.Manifest.{Placement, Record, RevisionId}
import ponygirls.clickhouse.ReadView

/** What the families that come after the Archive family may ask of it about a revision: the dependent families
  * (Work, Publication, Uploads, Search lives) name revisions as parents, and each must see the same native cut that
  * the Archive family installed and that its own readback exports, whichever placement the archive has.
  *
  * An instance is scoped to ONE selected placement and ONE reservation of the transfer; the controller builds it
  * and a family never builds, widens or caches one. It holds no `ReadView`, no engine, no PostgreSQL session and no
  * promotion state between calls. `revision` enters no engine and sends no statement of its own: it reads through
  * the `unit` it is given and, where the placement is a directory, through the bound physical reader of the same
  * held root (a disk read, never a database query).
  *
  * The caller supplies a snapshot it has already checked. Two snapshots occur and both are valid: a promotion's
  * own writing unit, in which the Archive family's revisions are already installed by an earlier block, and the
  * independent committed readback. Neither changes the answer; an uncommitted overlay of the same unit is not a
  * committed state and the caller, not this interface, decides which it holds. */
private[clickhouse] trait ClickHouseTransferArchiveParents {
  /** The placement of the reservation this instance serves. */
  def placement: Placement

  /** The portable revision at `id`, with its files in index order, exactly as the importer's readback exports it:
    * the native cut as installed (origin decoded from the stored raw encoding, the envelope as a semantic value
    * or its blocked reference, the prefix of an epoch revision with its resumable raw state rebuilt, for a directory
    * from the authenticated bytes at the cut, never from a literal tail stored in a native row).
    *
    * `None` is absence only: no revision row at `id`, or a revision of a source that carries a tombstone, which the
    * readback does not export. Damage is never `None`: a row that does not decode or does not match its own address,
    * a foreign binding, a missing or altered object, tail or window is a `TransferFailure`. */
  def revision(unit: ReadView, id: RevisionId): Option[(Record.Revision, Vector[Record.RevisionFile])]
}
