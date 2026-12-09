package chronicle.storage.mongodb

import chronicle.{Check, Uploads}
import chronicle.api.UploadPhase
import java.util.UUID
import org.bson.conversions.Bson
import ponygirls.mongodb.WriteUnit

/** Purge joins the owner's transaction, then its bounded physical deletion. Receipts and ended attempt states stay.
  *
  * '''From the purge's commit nothing is readable.''' The unit of the purge tombstones the source and ends its open
  * attempt `Aborted` ([[abortUploads]]). A raw byte is read through `Sources.readable`, which refuses a tombstoned
  * source, and an upload's staged byte only by a commit, which reads the attempt (an ended one is not writable) and
  * its source (a tombstoned one is `gone`) in the same unit as it writes. Writing units are serial across processes
  * ([[PurgedSources]], the store's head), so a unit of an upload that was open before the purge committed fails
  * `conflict-with-writer` and one that begins after it meets the tombstone and the ended attempt: no unit brings
  * bytes back. The maintenance of the purge removes them afterwards, in units of [[deleteRaw]] and [[deleteStaging]]. */
private[mongodb] object MongoFilePurge {
  /** Invoke in the unit that tombstones the source, counting one attempt document and its index entries if present. */
  def abortUploads(unit: WriteUnit, source: StoredSource, bounds: UnitBounds): Unit =
    UploadRows.open(unit, source.owner, source.key).foreach { a =>
      Check(a.source == source.id, "internal", "upload source identity does not match the source being purged")
      bounds.admit(1, UploadRows.attempts.entries)
      UploadRows.put(unit, a.end(unit.now, UploadPhase.Aborted, Some(Uploads.purged)))
    }

  /** A deletion step after the tombstone: raw files (including any unnamed raw tail). True if more pages remain.
    * The upload sweep removes the attempt's private copies; it cannot remove another attempt's or a revision's bytes. */
  def deleteRaw(unit: WriteUnit, source: UUID, documents: Long, entries: Long, limits: ContentLimits): Boolean = {
    Check(Sources.get(unit, source).exists(_.tombstone), "internal", "raw purge requires a tombstoned source")
    Ingest.clear(unit, Vector(RawStrides.collection -> MongoFileBytes.source(source)), documents, entries, limits).nonEmpty
  }

  /** A deletion step after the tombstone: the staged parts, bytes and names of the first attempt of the purged source
    * that is not cleaned, then the attempt's mark `cleaned`. One attempt document is written by a step, which the
    * deletions leave room for. True while a step may find more to do; each step that answers true removed a document
    * or marked an attempt, so the steps end. */
  def deleteStaging(unit: WriteUnit, source: StoredSource, bounds: UnitBounds, limits: ContentLimits): Boolean = {
    Check(source.tombstone, "internal", "upload staging purge requires a tombstoned source")
    UploadRows.uncleaned(unit, source.owner, source.key).exists { a =>
      val left = UploadSweep.cleanParts(unit, a.id, bounds.documents.toLong - 1, bounds.indexEntries.toLong - UploadRows.attempts.entries, limits)
      if (left.isEmpty) {
        bounds.admit(1, UploadRows.attempts.entries)
        UploadRows.put(unit, a.copy(cleaned = true, writer = None))
      }
      true
    }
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
        if (a.phase != UploadPhase.Committed && a.ended.exists(_.isBefore(unit.now.minusMillis(Uploads.retention.toMillis)))) attempts.in(unit).delete(id.toString)
        else if (!a.cleaned) put(unit, a.copy(cleaned = true, writer = None))
        false
      }
    }
  }
  /** The steps of one attempt, until none is left. */
  def settle(id: UUID): Unit = while (step(id)) {}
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
    Ingest.clear(unit, UploadRows.staged(id), documents, entries, limits)
}
