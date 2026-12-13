package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.mongodb.{Doc, MongoStore, ReadUnit, WriteUnit}
import scala.collection.mutable

/** An upload's accepted parts have their own private keys. Preparing a commit copies their deltas into the unnamed
  * tail of ingest, one bounded transaction at a time. Nothing can read them there until the ingest naming unit,
  * which makes the revision, jobs and receipt visible and records Committed together. A repeat takes a new writer
  * token, removes only unnamed deltas, and starts the copy again. */
private[mongodb] final class UploadCommit(storage: MongoStorage, start: MongoUpload,
  target: (ReadUnit, String) => OwnerTarget, source: (ReadUnit, MongoUpload) => Option[StoredSource], head: (ReadUnit, MongoUpload) => Option[HeadLayout],
  known: (ReadUnit, String, UUID) => MongoUpload, payload: (ReadUnit, UUID, Int) => UploadPart) {
  import UploadRows.*
  import UploadCommit.PrepareUnit
  private val bounds = storage.limits.unit
  private val limits = storage.limits.content
  private val writer = UUID.randomUUID()
  private val owned = IngestOwner(start.id, start.source)
  private val (owner, key, id) = (start.owner, start.key, start.id)
  private val envelope = Uploads.envelope(start.declaration)
  private val ordinal = start.declaration.expectedRevision + 1

  private def check(unit: ReadUnit): Either[IngestReceipt, MongoUpload] = {
    val a = known(unit, owner, id)
    a.receipt.toLeft {
      Uploads.writable(a).foreach(error => throw error)
      if (a.parts != start.parts) throw Ingest.overtaken
      a
    }
  }
  private def readPart(index: Int): UploadPart = storage.reading { unit =>
    // While copying an earlier snapshot of the attempt, do not read payload that a concurrent end could have cleared.
    if (check(unit).isLeft) throw Ingest.overtaken
    payload(unit, id, index)
  }
  private def mismatch(): Option[DomainError] = Uploads.failing(start, 0L).orElse {
    val waiting = mutable.HashMap.empty[String, String]
    (0 until start.parts).foreach { index =>
      val part = readPart(index)
      part.messages.iterator.flatMap(_.parentId).foreach(parent => waiting.update(Uploads.key(parent), parent))
    }
    (0 until start.parts).iterator.takeWhile(_ => waiting.nonEmpty).foreach { index =>
      val part = readPart(index)
      part.messages.foreach(message => waiting.remove(Uploads.key(message.id)))
      if (waiting.nonEmpty) UploadValidation.records(part.raw)(ids => UploadValidation.parentKeys(ids).foreach(id => waiting.remove(Uploads.key(id))))
    }
    if (waiting.nonEmpty && start.declaration.base.nonEmpty) {
      val base = storage.reading { unit =>
        if (check(unit).isLeft) throw Ingest.overtaken
        head(unit, start).getOrElse(Reads.noView)
      }
      val messageIds = waiting.valuesIterator.filter(_.length <= MessageIdChars).toVector
      messageIds.grouped(LookupIds).foreach { batch =>
        val found = storage.reading { unit =>
          if (check(unit).isLeft) throw Ingest.overtaken
          baseMessages(unit, base.extent, batch.toList)
        }
        found.foreach(id => waiting.remove(Uploads.key(id)))
      }
      if (waiting.nonEmpty) storage.reading { unit =>
        if (check(unit).isLeft) throw Ingest.overtaken
        MongoUploads.rawRecords(unit, base, base.files.head.bytes, MongoFilePlacement.Native, None) { ids =>
          UploadValidation.parentKeys(ids).foreach(id => waiting.remove(Uploads.key(id)))
        }
      }
    }
    Uploads.failing(start, waiting.size.toLong)
  }

  private def cut(base: Option[HeadLayout]): CutRevision = {
    val epoch = base.fold(ContentEpoch(start.source, ordinal))(_.extent.epoch)
    val file = StoredFile(start.declaration.rawPath, start.declaration.digest, start.rawEnd)
    val revision = StoredRevision(start.source, ordinal, UUID.randomUUID(), epoch.base, start.messageEnd, List(file), start.chain.toVector, extendable = true,
      start.last.map(_.toString), Revisions.described(envelope), Revisions.envelope(envelope))
    val position = base.fold(0)(_.extent.messages)
    val from = base.fold(0L)(_.files.head.bytes)
    def documents(): Iterator[Written] = {
      var (messages, bytes) = (position, from)
      (0 until start.parts).iterator.flatMap { index =>
        val part = readPart(index)
        val rawBytes = part.raw.getBytes(UTF_8)
        val raw = MongoFilePlacement.Native.writes(epoch, 0, bytes, rawBytes, limits.rawBytes)
        val startAt = messages
        val rows = part.messages.iterator.zipWithIndex.flatMap { (message, index) =>
          UploadCommit.message(epoch, startAt + index, message, limits)
        }
        messages += part.messages.size
        bytes += rawBytes.length
        rows ++ raw
      }
    }
    CutRevision(revision, epoch, position, List(from), () => documents())
  }
  private def plan(unit: ReadUnit, selected: CutRevision, found: Option[StoredSource]): Naming =
    Ingest.naming(unit, storage.ownerIndexing(unit, owner, None), storage.limits.jobs.checkpoints,
      owner, key, envelope, start.digest, target(unit, owner), found, selected, joined = storage.namingSearchUnits.nonEmpty)

  def run(): IngestReceipt = {
    val refusal = mismatch()
    val prepared = storage.unit(PrepareUnit) { unit =>
      check(unit) match {
        case Left(receipt) => Right(Left(receipt))
        case Right(a) => refusal match {
          case Some(error) =>
            put(unit, a.end(unit.now, UploadPhase.Failed, Some(error.code)))
            Left(error)
          case None =>
            val found = source(unit, a)
            val previous = head(unit, a)
            val selected = cut(previous.filter(_ => a.declaration.base.nonEmpty))
            val naming = plan(unit, selected, found)
            bounds.admit(naming.documents + 2L, naming.indexEntries + attempts.entries + Ingests.collection.entries)
            val earlier = Ingests.lease(unit, owner, key)
            if (found.isEmpty && earlier.exists(_.owner.source != a.source)) throw Ingest.overtaken
            val tail = earlier.fold(Some(id): Option[UUID])(_.uploadTail)
            Ingests.put(unit, owner, key, IngestLease(owned, tail))
            put(unit, a.copy(writer = Some(writer)))
            Right(Right((selected, earlier.fold(Vector.empty)(_ => Ingest.unnamed(a.source, previous)))))
        }
      }
    }.fold(error => throw error, identity)
    prepared.fold(identity, (selected, clearing) => finish(selected, clearing))
  }

  private def finish(selected: CutRevision, clearing: Vector[(Collection, org.bson.conversions.Bson)]): IngestReceipt = {
    def writing[A](name: String)(work: (WriteUnit, MongoUpload, Option[StoredSource]) => A): Either[IngestReceipt, A] = storage.unit(name) { unit =>
      check(unit).map { a =>
        if (!a.writer.contains(writer) || !Ingests.get(unit, owner, key).contains(owned)) throw Ingest.overtaken
        work(unit, a, source(unit, a))
      }
    }
    var replay = Option.empty[IngestReceipt]
    var left = clearing
    while (left.nonEmpty && replay.isEmpty) writing(Ingest.ClearingUnit) { (unit, _, _) =>
      val remaining = Ingest.clear(unit, left, bounds.documents.toLong - 1, bounds.indexEntries.toLong - Ingests.collection.entries, limits)
      if (remaining.isEmpty) Ingests.put(unit, owner, key, IngestLease(owned, Some(id)))
      remaining
    }.fold(receipt => replay = Some(receipt), ranges => left = ranges)
    val content = selected.content().buffered
    while (replay.isEmpty && content.hasNext) {
      val rows = Ingest.batch(content, bounds.documents.toLong, bounds.indexEntries.toLong, limits.unitBytes)
      writing(Ingest.ContentUnit) { (unit, _, _) =>
        bounds.admit(rows.size.toLong, Ingest.entries(rows)); Ingest.insert(unit, rows, limits)
      }.left.foreach(found => replay = Some(found))
    }
    replay.getOrElse {
      // This unit names the revision. It deletes no piece, stride, head or name: it removes the ingest's ownership
      // document and the job checkpoints that the naming supersedes, documents of bounded size. The attempt's private
      // parts are removed afterwards, by the clearing that the sweep makes.
      val receipt = writing(MongoUploads.CommitUnit) { (unit, a, found) =>
        val named = plan(unit, selected, found)
        bounds.admit(named.documents + 2L, named.indexEntries + attempts.entries + Ingests.collection.entries)
        MongoHeadDualWrite.naming(storage, unit, selected.revision, owner)(
          (named.documents + 2L, named.indexEntries + EndedWrite + Ingests.collection.entries)) {
          named.write(unit)
          Ingests.delete(unit, owner, key)
          put(unit, a.end(unit.now, UploadPhase.Committed, None).copy(receipt = Some(named.receipt), cleaned = false, writer = None, partWriter = None))
          named.receipt
        }
      }.fold(identity, identity)
      // Once, and no more: what a failure of the clearing leaves is the sweep's, and the receipt is the caller's.
      try new UploadSweep(storage).settle(id) catch { case failed: Throwable if StorageFailure.classOf(failed).nonEmpty => () }
      receipt
    }
  }
}

private[mongodb] object UploadCommit {
  val PrepareUnit = "uploadPrepare"
  val RestBytes = "restBytes"
  val RestPiece = "restPiece"
  private val RestPieceBytes = 64 * 1024
  /** The most bytes of a document that holds a piece of a head's rest. */
  val RestPieceDocument: Long = RestPieceBytes + ContentLimits.Frame

  /** Uploads can take one large record, including a message whose fields other than text do not fit in a head.
    * Such a head keeps the size of its JSON rest, whose bytes follow the text/fold pieces in the same key range. */
  def message(epoch: ContentEpoch, position: Int, message: Message, limits: ContentLimits): Iterator[Written] =
    storedMessage(epoch, position, message.copy(text = SnapshotProjection.text(message.text)), limits)

  /** The native message form for a value already in the stored display projection. */
  def storedMessage(epoch: ContentEpoch, position: Int, message: Message, limits: ContentLimits): Iterator[Written] = {
    def written(collection: Collection, row: org.bson.BsonDocument): Written = Written(collection, row, ContentRows.size(row))
    val (head, pieces) = Cut.message(position, message, limits)
    val row = written(Heads.collection, Heads.document(epoch, head))
    val text = pieces.iterator.map(piece => written(Pieces.collection, Pieces.document(epoch, piece)))
    if (row.bytes <= MongoStore.DocumentBytes) Iterator.single(row) ++ text else {
      val rest = head.rest.getBytes(UTF_8)
      val cut = Heads.measured(Heads.document(epoch, head.copy(rest = "")).append(RestBytes, Doc.int(rest.length)))
      val extra = (0 until rest.length by RestPieceBytes).iterator.zipWithIndex.map { (offset, number) =>
        val data = java.util.Arrays.copyOfRange(rest, offset, math.min(rest.length, offset + RestPieceBytes))
        val fragment = Pieces.document(epoch, StoredPiece(position, pieces.size + number, "", "", head.idCost)).append(RestPiece, Doc.bytes(data))
        written(Pieces.collection, fragment)
      }
      Iterator.single(written(Heads.collection, cut)) ++ text ++ extra
    }
  }
}
