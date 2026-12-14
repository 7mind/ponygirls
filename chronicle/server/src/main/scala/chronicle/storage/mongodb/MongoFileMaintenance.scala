package chronicle.storage.mongodb

import chronicle.{Check, StorageFailure, StorageFailureClass, Uploads}
import chronicle.api.UploadPhase
import chronicle.storage.files.{OwnerIdentity, OwnerScope}
import java.util.UUID
import org.bson.conversions.Bson
import ponygirls.mongodb.{Query, WriteUnit}

/** Purge joins the owner's transaction, then its bounded physical deletion. Receipts and ended attempt states stay.
  *
  * '''From the purge's commit nothing is readable.''' The unit of the purge tombstones the source and ends its open
  * attempt `Aborted` ([[abortUploads]]). A raw byte is read through `Sources.readable`, which refuses a tombstoned
  * source, and an upload's staged byte only by a commit, which reads the attempt (an ended one is not writable) and
  * its source (a tombstoned one is `gone`) in the same unit as it writes. Writing units are serial across processes
  * ([[PurgedSources]], the store's head), so a unit of an upload that was open before the purge committed fails
  * `conflict-with-writer` and one that begins after it meets the tombstone and the ended attempt: no unit brings
  * bytes back. The maintenance of the purge removes them afterwards, in units of [[deleteContent]]. */
private[mongodb] object MongoFilePurge {
  /** Invoke in the unit that tombstones the source, counting one attempt document and its index entries if present. */
  def abortUploads(unit: WriteUnit, source: StoredSource, bounds: UnitBounds): Unit =
    UploadRows.open(unit, source.owner, source.key).foreach { a =>
      Check(a.source == source.id, "internal", "upload source identity does not match the source being purged")
      bounds.admit(1, UploadRows.EndedWrite)
      UploadRows.put(unit, a.end(unit.now, UploadPhase.Aborted, Some(Uploads.purged)))
    }

  /** A step of the purge's maintenance after the tombstone, which removes the source's revision rows, message pieces,
    * heads and raw strides, and the staged parts, bytes and names of the first attempt of its key that is not cleaned,
    * all by one call of the clean-up of uploads ([[Ingest.clear]]): so one budget of documents, index entries and bytes
    * (`limits.unitBytes`) holds for the whole unit, whatever it takes from which collection. Where there is such an
    * attempt, the unit writes one more document, its mark `cleaned` ([[UploadRows.CleanedWrite]] index entries), once its
    * staging is gone, and the deletions leave room for it; where there is none, nothing is held back. Answers whether the
    * unit wrote anything: a step that did ends there, the batch that took the last of the files included, and the steps
    * that follow do the rest. One that wrote nothing found nothing of the files: `false` means that no row of the
    * source's files is left, and the caller may go on, and only that. A unit whose bounds take nothing of what is left
    * fails, a fault of the configuration, and the purge stays queued. Each step that wrote removed a document or marked
    * an attempt, so the steps end. */
  def deleteContent(unit: WriteUnit, source: UUID, known: Option[StoredSource], bounds: UnitBounds, limits: ContentLimits): Boolean = {
    Check(known.forall(_.tombstone), "internal", "content purge requires a tombstoned source")
    Check(!unit.wrote, "internal", "the removal of a purged source's files is the first work of its unit")
    val staged = known.flatMap(found => UploadRows.uncleaned(unit, found.owner, found.key))
    val ranges = Vector(Revisions.collection, Pieces.collection, Heads.collection, RawStrides.collection).map(_ -> MongoFileBytes.source(source)) ++
      staged.fold(Vector.empty[(Collection, Bson)])(a => UploadRows.staged(a.id))
    val (heldDocuments, heldEntries) = staged.fold((0L, 0L))(_ => (1L, UploadRows.CleanedWrite))
    val left = MongoFilePlacement.Native.delete(OwnerIdentity(source, OwnerScope.Epoch, source)) {
      Ingest.clear(unit, ranges, bounds.documents.toLong - heldDocuments, bounds.indexEntries.toLong - heldEntries, limits)
    }
    def unfit: StorageFailure = StorageFailure(StorageFailureClass.Fault, Some(UnitBounds.State), new IllegalStateException(
      s"a unit of this store may write ${bounds.documents} documents and ${bounds.indexEntries} index entries, and cannot take one row of the files of a purged source or the mark of its attempt"))
    // Where the unit wrote nothing and ranges are left, `clear` may have stopped before it probed them: the ranges that hold no row are done.
    val pending = if (left.isEmpty || unit.wrote) left else left.filter((collection, range) => collection.in(unit).first(Query(range).projected(ContentRows.keyAlone)).nonEmpty)
    if (pending.nonEmpty && !unit.wrote) throw unfit
    if (pending.isEmpty) staged.foreach { a =>
      if (bounds.documents < heldDocuments || bounds.indexEntries < heldEntries) throw unfit
      bounds.admit(heldDocuments, heldEntries)
      UploadRows.put(unit, a.copy(cleaned = true, writer = None))
    }
    unit.wrote
  }
}

private[mongodb] final class UploadSweep(storage: StorageUnits) {
  import UploadRows.*
  private val bounds = storage.limits.unit
  private val docs = bounds.documents.toLong - 2
  private val limits = storage.limits.content
  private val entries = bounds.indexEntries.toLong - attempts.entries - Ingests.collection.entries

  private def step(id: UUID): Boolean = storage.unit(UploadSweep.Unit) { unit =>
    get(unit, id).map(expire(unit, _)).filter(_.phase != UploadPhase.Open).exists { a =>
      bounds.admit(3, attempts.entries + Ingests.collection.entries + Heads.collection.entries)
      val tail = Ingests.lease(unit, a.owner, a.key).filter(lease => lease.owner.attempt == a.id || lease.uploadTail.contains(a.id))
      if (tail.nonEmpty) {
        val known = Sources.keyed(unit, a.owner, a.key)
        // A purged source may already have lost its revisions: its full content is the purge's to remove.
        val head = known.filterNot(_.tombstone).map(source => Content.layout(unit, source.id, source.head).getOrElse(Reads.noView))
        val clearing = if (known.exists(_.tombstone)) Vector.empty else Ingest.unnamed(a.source, head)
        if (Ingest.clear(unit, clearing, docs, entries, limits).isEmpty) tail.foreach { lease =>
          if (lease.owner.attempt == a.id) Ingests.delete(unit, a.owner, a.key)
          else Ingests.put(unit, a.owner, a.key, lease.owner)
        }
        true
      } else if (!a.cleaned && UploadSweep.cleanParts(unit, id, docs, entries, limits).nonEmpty) true
      else {
        val old = a.phase != UploadPhase.Committed && a.ended.exists(_.isBefore(unit.now.minusMillis(Uploads.retention.toMillis)))
        if (old && a.retained.nonEmpty) {
          // These markers are receipts, not staged bytes. Purge leaves them alone. Only this old
          // attempt can retire its prefix, and the header stays until a unit sees it already empty.
          val left = Ingest.clear(unit, Vector(parts -> Keys.under(Keys.id(id))), docs, entries, limits)
          if (left.nonEmpty || unit.wrote) true
          else { attempts.in(unit).delete(id.toString); false }
        } else {
          if (old) attempts.in(unit).delete(id.toString)
          else if (!a.cleaned) put(unit, a.copy(cleaned = true, writer = None))
          false
        }
      }
    }
  }
  /** The steps of one attempt, until none is left. */
  def settle(id: UUID): Unit = storage.files match {
    case MongoFilePlacement.Native => while (step(id)) {}
    case external: MongoFilePlacement.External => new MongoExternalFileCleanup(storage, external).settle(id); ()
  }
  def run(): Unit = {
    var after = Option.empty[String]
    var page = storage.reading(sweepPage(_, after))
    while (page.nonEmpty) {
      page.foreach(settle)
      after = page.lastOption.map(_.toString)
      page = storage.reading(sweepPage(_, after))
    }
  }
}
private[mongodb] object UploadSweep {
  val Unit = "uploadSweep"
  def cleanParts(unit: WriteUnit, id: UUID, documents: Long, entries: Long, limits: ContentLimits): Vector[(Collection, Bson)] =
    MongoFilePlacement.Native.delete(OwnerIdentity(id, OwnerScope.Attempt, id)) {
      Ingest.clear(unit, UploadRows.staged(id), documents, entries, limits)
    }
}
