package chronicle.storage.mongodb

import chronicle.{Check, Uploads}
import chronicle.api.UploadPhase
import java.util.UUID
import ponygirls.mongodb.{Doc, ReadUnit, Stored, WriteUnit}
import MongoFilePlacement.{External, boundary}
import MongoExtentRows.Cost
import MongoExtentPlacement.{EraseUnit, EraseUnits, ReclaimResult}
import MongoExternalFileRows.{extentOwner, purges}
import chronicle.storage.files.{ExtentOwner, LogicalView, OwnerIdentity, OwnerScope}

private[mongodb] final class MongoExternalFileCleanup(storage: StorageUnits, external: External) {
  import MongoExternalFileCleanup.*
  private val limits = storage.limits
  private val bounds = limits.unit
  private val eraseUnits = new EraseUnits {
    def read[A](work: ReadUnit => A): A = storage.reading(work)
    def write[A](step: EraseUnit)(work: WriteUnit => A): A = storage.unit(step match {
      case EraseUnit.Claim => ClaimUnit
      case EraseUnit.Acknowledge => AckUnit
    })(work)
  }
  private def drain(id: UUID): Boolean = {
    var next = storage.reading(r => external.extent.next(r, id))
    while (next.nonEmpty) {
      val entry = next.get
      external.extent.reclaim(eraseUnits, entry.id, Some(entry.generation)) match {
        case ReclaimResult.Busy => return false
        case ReclaimResult.Erased | ReclaimResult.Skipped =>
          val following = storage.reading(r => external.extent.next(r, id))
          if (following.contains(entry)) return false
          next = following
      }
    }
    true
  }

  /** A stopped purge resumes at the same epoch or tail, and each object's cursor is advanced only by erase ack. */
  def purge(source: UUID): Boolean = boundary(purgeSource(source))
  private def purgeSource(source: UUID): Boolean = {
    var cursor = storage.reading(purgeCursor(_, source))
    while (!cursor.done) {
      val before = cursor
      if (!before.epochsDone) storage.unit(PurgeExtentUnit) { w =>
        if (purgeCursor(w, source) == before) {
          tombstone(w, source)
          external.extent.epochs(w, source, before.epoch).headOption match {
            case Some(next) =>
              val progress = before.copy(epoch = Some(next))
              external.joined(w, cursorCost(w, source, progress)) {
                external.extent.retire(w, ExtentOwner(OwnerIdentity(source, OwnerScope.Epoch, next.epoch), next.fileIndex))
              }
              save(w, source, progress)
            case None => save(w, source, before.copy(epochsDone = true))
          }
        }
      } else {
        val next = storage.reading(r => external.extent.tails(r, source, before.tail).headOption)
        if (next.exists(id => !drain(id))) return false
        storage.unit(PurgeExtentUnit) { w =>
          if (purgeCursor(w, source) == before) {
            tombstone(w, source)
            Check(next.forall(id => external.extent.next(w, id).isEmpty), "internal", "purge cannot advance a pending extent tail")
            save(w, source, before.copy(tail = next.orElse(before.tail), done = next.isEmpty))
          }
        }
      }
      cursor = storage.reading(purgeCursor(_, source))
    }
    var attempt = uncleaned(source)
    while (attempt.nonEmpty) {
      if (!settle(attempt.get.id)) return false
      attempt = uncleaned(source)
    }
    true
  }
  private def uncleaned(source: UUID): Option[MongoUpload] = storage.reading(r =>
    Sources.get(r, source).flatMap(found => UploadRows.uncleaned(r, found.owner, found.key)))
  private def tombstone(r: ReadUnit, source: UUID): Unit =
    Check(Sources.get(r, source).exists(_.tombstone), "internal", "extent purge has no source tombstone")
  private def cursorCost(w: WriteUnit, source: UUID, value: Cursor): Cost = {
    val next = value.document(source)
    purges.in(w).get(source.toString).fold(external.insertCost(purges, next))(old => external.replaceCost(purges, old, next))
  }
  private def save(w: WriteUnit, source: UUID, value: Cursor): Unit = purges.in(w).put(value.document(source))

  def settle(id: UUID): Boolean = boundary {
    val a = storage.unit(UploadSweep.Unit) { w => UploadRows.get(w, id).map { found =>
      if (found.phase == UploadPhase.Open && !found.live(w.now)) bounds.admit(1L, UploadRows.EndedWrite)
      UploadRows.expire(w, found)
    }}
    a.forall { snapshot =>
      if (snapshot.phase == UploadPhase.Open) false
      else {
        val retired = storage.unit(RetireUploadUnit) { w => UploadRows.get(w, id).flatMap { held =>
          if (held.phase == UploadPhase.Open) None else external.selected(w, extentOwner(held)).flatMap { t =>
            if (held.phase == UploadPhase.Committed) None
            else {
              external.joined(w, Cost.empty) { external.extent.retire(w, t.owner) }
              Some(t.id)
            }
          }
        }}
        if (retired.exists(t => !drain(t))) false else {
          var more = true
          while (more) more = storage.unit(UploadSweep.Unit) { w => UploadRows.get(w, id).exists { held =>
            if (held.phase == UploadPhase.Open) false else {
              val debt = Ingests.lease(w, held.owner, held.key).filter(lease => lease.owner.attempt == held.id || lease.uploadTail.contains(held.id))
              val (docs, entries) = (bounds.documents.toLong - 1L, bounds.indexEntries.toLong - UploadRows.CleanedWrite)
              debt match {
                case Some(lease) =>
                  val known = Sources.keyed(w, held.owner, held.key)
                  val previous = known.filterNot(_.tombstone).map(s => Content.layout(w, s.id, s.head).getOrElse(Reads.noView))
                  val clearing = if (known.exists(_.tombstone)) Vector.empty else Ingest.unnamed(held.source, previous, raw = false)
                  if (Ingest.clear(w, clearing, docs, entries, limits.content).isEmpty) {
                    if (lease.owner.attempt == held.id) Ingests.delete(w, held.owner, held.key)
                    else Ingests.put(w, held.owner, held.key, lease.owner)
                  } else Check(w.wrote, "internal", "external upload transcript cleanup made no progress")
                  true
                case None =>
                  if (!held.cleaned) bounds.admit(1L, UploadRows.CleanedWrite)
                  val leftover = if (held.cleaned) Vector.empty else Ingest.clear(w, MongoExternalFileRows.staged(id), docs, entries, limits.content)
                  if (leftover.nonEmpty) {
                    Check(w.wrote, "internal", "external upload staging cleanup made no progress")
                    true
                  } else {
                    if (held.phase != UploadPhase.Committed && held.ended.exists(_.isBefore(w.now.minusMillis(Uploads.retention.toMillis))))
                      UploadRows.attempts.in(w).delete(id.toString)
                    else if (!held.cleaned) UploadRows.put(w, held.copy(cleaned = true, writer = None, partWriter = None))
                    false
                  }
              }
            }
          }}
          true
        }
      }
    }
  }
}
private[mongodb] object MongoExternalFileCleanup {
  val ClaimUnit = "fileExtentClaim"
  val AckUnit = "fileExtentAck"
  val PurgeExtentUnit = "fileExtentPurge"
  val RetireUploadUnit = "uploadExtentRetire"
  private final case class Cursor(epoch: Option[LogicalView], tail: Option[UUID], epochsDone: Boolean, done: Boolean) {
    def document(source: UUID): org.bson.BsonDocument = Doc("_id" -> Doc.text(source.toString),
      "epoch" -> Doc.optional(epoch)(v => Doc.text(v.epoch.toString)), "file" -> Doc.optional(epoch)(v => Doc.int(v.fileIndex)),
      "tail" -> Doc.optional(tail)(v => Doc.text(v.toString)), "epochsDone" -> Doc.flag(epochsDone), "done" -> Doc.flag(done))
  }
  private def purgeCursor(r: ReadUnit, source: UUID): Cursor = purges.in(r).get(source.toString).fold(Cursor(None, None, false, false)) { doc =>
    val row = Stored(purges.name, doc)
    Cursor(row.textOption("epoch").map(e => LogicalView(source, ContentRows.uuid(purges, "epoch", e), row.int("file"), 0L)),
      row.textOption("tail").map(ContentRows.uuid(purges, "tail", _)), row.flag("epochsDone"), row.flag("done"))
  }
}
