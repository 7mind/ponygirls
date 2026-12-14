package chronicle.storage.mongodb

import chronicle.{Check, ClaimRule, DomainError, IndexProfileCatalog, Jobs, OwnerTarget, StorageFailure, StorageFailureClass}
import chronicle.api.{IngestReceipt, IngestRequest, JobState}
import com.mongodb.client.model.Filters
import java.util.UUID
import org.bson.conversions.Bson
import ponygirls.mongodb.{MongoStore, Query, ReadUnit, Stored, WriteUnit}
import scala.collection.mutable

/** What an ingest finds of its request in one state of the store. */
private[mongodb] enum Ingested {
  /** The request id is bound to this receipt, of this very request: the answer of every repeat. */
  case Replayed(receipt: IngestReceipt)
  /** The request may become the next revision of its source: the owner's target, and the source as the state holds it
    * (None: the request is the source's first revision). */
  case Admitted(target: OwnerTarget, source: Option[StoredSource], expiring: Option[MongoUpload])
}

/** What naming a revision writes, decided of its unit's state before the unit's first write: the receipt it answers,
  * the documents, the index entries and the bytes that the writes hold, and the writes themselves. */
private[mongodb] final case class Naming(receipt: IngestReceipt, documents: Long, indexEntries: Long, bytes: Long, write: WriteUnit => Unit)

/** The units of an ingest (`SessionArchive.ingest`).
  *
  * '''The decision''' ([[decide]]) is one function of a unit's state, in PostgreSQL's order: `unauthorized` an owner
  * that is no enabled user; under a request id that the source holds a receipt for, that receipt, or `conflict` when
  * it was given for another payload, even after purge; `gone` a purged source without a matching request id;
  * `unavailable` a target profile that this deployment does not execute, while the
  * owner's indexing is on; `conflict` a head that is not the request's expected
  * revision; `too-large` a source at the last revision a source can have. A unit that only reads decides first, so
  * that a request that is refused or repeated enters no writers' queue, and so that the content is cut for the head
  * that is there. Its answer decides nothing: every unit that may write decides again at its own state, by the same
  * function and before its first write, and ends the ingest as the function says: a head that moved meanwhile is no
  * longer the expected revision, so the ingest is then a `conflict`, or the receipt that a racing repeat of the
  * request left. The head's own document is immutable and is not read again.
  *
  * '''One unit, or several.''' An ingest whose writes fit one unit ([[UnitBounds]], [[ContentLimits.unitBytes]]) is
  * one unit: the content, the revision, the source with its head, the jobs and the receipt take effect together, by
  * inserts alone. One that does not fit writes its content first, in units of its own, each within those bounds,
  * and then names it in one unit ([[naming]]): the revision, the source with its new head, the jobs and the receipt.
  * So an ingest is bounded by its request and the configuration alone, and a reader finds the new revision whole or
  * not at all: a read of a revision reads its epoch below the revision's counts ([[Content]]), and until the naming
  * unit no revision's counts reach what the content units wrote.
  *
  * '''The content that no revision holds, and its owner.''' A source holds content that no committed revision holds
  * (in its head's epoch from the head's counts on, or in the epoch of its next revision; for a source that does not
  * exist yet, under the id that the ownership document stores) only while its ownership document exists
  * ([[Ingests]], under the owner and the source key).
  *  - Every ingest reads that document in its first unit that may write. None there: no content of the source is
  *    unnamed, so the ingest that fits one unit is that unit, and a larger one creates the document with its first
  *    content, under an attempt id of its own, and has nothing to clear.
  *  - One there, of an attempt in flight or of an abandoned one, which nothing tells apart: the ingest, small or
  *    large, takes the ownership over in its first unit, which writes nothing else, under an attempt id of its own
  *    (and with the stored source id of a source that does not exist yet, so that every attempt writes the same
  *    keys); then deletes, in units of deletes alone, each within the bounds of a unit, everything of the source
  *    that no revision holds, in both places ([[unnamed]], [[clear]]); then writes its content by inserts alone,
  *    in units within those bounds; then names it.
  *  - Every unit of an attempt after its first requires that the attempt is still the owner. Another attempt took
  *    the ownership over otherwise, and the unit fails before it writes, a storage failure of the class
  *    `ConflictWithWriter` (state [[OwnerState]]): the caller makes the ingest again from its first read.
  *  - The naming unit deletes the ownership document. Everything below the new counts was then written by this
  *    attempt, after it became the owner and with no other attempt's write between: an attempt takes the ownership
  *    in its first unit alone, so an attempt that is the owner at its naming has been the owner since.
  *
  * So no insert meets a key, every delete is bounded, and after a naming unit nothing of its source is unnamed. What
  * an abandoned attempt leaves (a process that ended, a unit that failed) is read by nobody and lasts until the next
  * ingest of that source or its purge, which removes the ownership and schedules deletion.
  *
  * '''Two ingests at once.''' The units of two processes that are open at once meet as any two units do: the one
  * that ends later fails `conflict-with-writer` and leaves nothing, and its caller makes the ingest again, which then
  * reads the head, the receipt or the ownership that the other left. Two attempts for one source, of one process or
  * of two, where one of them is larger than a unit or meets unnamed content, take the ownership from each other,
  * each in its first unit: the one that lost it fails at its next unit and is made again, and takes it back. That
  * ends when one of them names its revision between two units of the other, which then ends as the decision says of
  * the new head, or when a caller has made its ingest again as often as it does (`StoreUnits`) and gives the refusal
  * up as the failure of a store that cannot take the unit now.
  *
  * '''Jobs''' ([[naming]], `Jobs.switched`): the unfinished jobs of older revisions end superseded, but a Running one
  * whose lease has not ended at the unit's judging instant ([[JobDocs.judged]]); the new head's job is queued, and
  * waits since, and in the class of, the predecessor that `Jobs.successorOrder` names. The unfinished jobs are read
  * by the queue's index of the jobs' states ([[JobDocs.unfinished]]), so a head switch reads none of the finished
  * jobs of its source's history. */
private[mongodb] object Ingest {
  /** The last revision a source can have: a revision is an `Int`. */
  val MaxRevision: Int = Int.MaxValue
  val RevisionLimit: String = s"a source has at most $MaxRevision revisions"
  /** The names of an ingest's units, as a case's seam is told them ([[UnitSeam]]): the first unit that may write,
    * which is the whole ingest where it fits one unit; a unit of deletes after a take-over; a unit of content; and
    * the unit that names the revision. */
  val FirstUnit = "ingest"
  val ClearingUnit = "ingestClear"
  val ContentUnit = "ingestContent"
  val NamingUnit = "ingestName"
  /** The state of the storage's refusal of a unit whose attempt is no longer the owner of its source's unnamed
    * content, or whose content was cut under another id than the one that content is kept under. */
  val OwnerState = "ingest-owner"
  def overtaken: StorageFailure = StorageFailure(StorageFailureClass.ConflictWithWriter, Some(OwnerState),
    new IllegalStateException("another attempt of an ingest owns the content of this source that no revision holds"))

  /** What `request`, whose canonical payload has the digest `digest`, meets in the unit's state as `owner`'s ingest
    * under the source key `key`: the port's refusals in their order, the receipt of a repeat, or the admission. Three
    * statements, four with a source: the owner's user, the source of the key, the receipt, the owner's target. */
  def decide(unit: ReadUnit, catalog: IndexProfileCatalog, indexing: => Indexing, owner: String, key: String, request: IngestRequest, digest: String): Ingested = {
    Check(Users.get(unit, owner).exists(_.enabled), "unauthorized", "owner disabled")
    val source = Sources.keyed(unit, owner, key)
    source.flatMap(known => Receipts.get(unit, known.id, request.requestId)) match {
      case Some(bound) =>
        Check(bound.digest == digest, "conflict", "request ID bound to different payload")
        Ingested.Replayed(bound.receipt)
      case None =>
        val expiring = UploadRows.open(unit, owner, key)
        if (expiring.exists(_.live(unit.now))) throw chronicle.Uploads.ingestBusy
        source.foreach(known => Check(!known.tombstone, "gone", "source purged; use a new collector namespace to restore"))
        // The owner's target, admitted as `Database.ingestTarget` admits it: a profile that this deployment does not
        // execute refuses the ingest while the owner's indexing is on.
        val target = Targets.get(unit, owner).getOrElse(throw DomainError("internal", "missing owner target profile"))
        if (!catalog.knownProfiles(target.profile) && indexing.allowed) catalog.resolve(target.profile)
        val head = source.fold(0)(_.head)
        Check(head == request.expectedRevision, "conflict", s"expected revision mismatch; current=$head")
        Check(head < MaxRevision, "too-large", RevisionLimit)
        Ingested.Admitted(target, source, expiring)
    }
  }

  /** The places of the content of `source` that no committed revision holds, as ranges of keys: in the epoch of its
    * head `head`, where a revision may extend that head, the heads and the pieces from the head's count of messages
    * on and the strides of its raw file from that file's size on; and everything of the epoch that its next revision
    * would begin. For a source without a revision, the whole epoch of its first. The epoch of a head that no
    * revision may extend ([[HeadLayout.extendable]]) has no such place, and nothing is asked of it: an ingest writes
    * into its head's epoch only where its request extends the head ([[Cut.extendedFrom]]), and a head that may be
    * extended has one raw file. So a take-over asks of six ranges at the most, whatever its head holds. */
  def unnamed(source: UUID, head: Option[HeadLayout]): Vector[(Collection, Bson)] = unnamed(source, head, raw = true)
  def unnamed(source: UUID, head: Option[HeadLayout], raw: Boolean): Vector[(Collection, Bson)] = {
    val beyond = head.toVector.filter(_.extendable).flatMap { known =>
      val (epoch, count) = (known.extent.epoch, known.extent.messages)
      Vector(Heads.collection -> Heads.from(epoch, count), Pieces.collection -> Pieces.from(epoch, count)) ++
        Option.when(raw)(known.files.zipWithIndex.map((file, index) => RawStrides.collection -> RawStrides.from(epoch, index, file.bytes))).toVector.flatten
    }
    val next = ContentEpoch(source, head.fold(0)(_.extent.revision) + 1)
    beyond ++ (Vector(Heads.collection, Pieces.collection) ++ Option.when(raw)(RawStrides.collection)).map(_ -> next.all)
  }
  /** The most bytes of one document of `collection` where the writer bounds it by the limits (a head carries its own size
    * in its index entry instead). A collection that no clean-up knows is refused. */
  private def largest(collection: Collection, limits: ContentLimits): Option[Long] = collection match {
    case Heads.collection => None
    case Pieces.collection => Some(math.max(limits.pieceDocument, UploadCommit.RestPieceDocument))
    case RawStrides.collection | UploadRows.bytes.collection | MongoExternalFileRows.structured.collection => Some(limits.strideDocument)
    case UploadRows.parts | UploadRows.messageIds => Some(UploadRows.NameBytes)
    case Revisions.collection => Some(MongoStore.DocumentBytes.toLong)
    case other => throw new IllegalArgumentException(s"no bound of a document of ${other.name}")
  }
  /** The keys of the first `count` documents of `range`, each with its size, which no document is read for: the key
    * from the collection's own index, the size from the maximum of its kind or, for a head, from the index `sizes`. At
    * most `count` index entries are read. */
  private def sized(unit: WriteUnit, collection: Collection, range: Bson, count: Int, fixed: Option[Long]): Vector[(String, Long)] = {
    val query = Query(range).sorted(ContentRows.ascending).limited(count)
    fixed match {
      case Some(size) => collection.in(unit).all(query.projected(ContentRows.keyAlone)).map(row => Stored(collection.name, row).id -> size)
      case None => collection.in(unit).all(query.hinted(Heads.Sizes.keys).projected(ContentRows.only(Heads.Bytes))).map { row =>
        val head = Stored(collection.name, row)
        head.id -> head.long(Heads.Bytes)
      }
    }
  }
  /** Deletes the first documents of `ranges`, in their order, that fit `documents` documents, `indexEntries` index
    * entries and the unit's bytes together, and returns the ranges that are left. The bytes are the sum of the sizes
    * that the selection counted ([[sized]]), so a unit holds no more; as for an insert, a document beyond the bound is
    * selected alone, and only as the unit's first. One statement of a probe reads at most as many index entries as the
    * unit may delete documents, one more (production: 25 001). */
  def clear(unit: WriteUnit, ranges: Vector[(Collection, Bson)], documents: Long, indexEntries: Long, limits: ContentLimits): Vector[(Collection, Bson)] = {
    var (allowed, entries, remaining, left, full) = (documents, indexEntries, limits.unitBytes, ranges, false)
    while (!full && left.nonEmpty) {
      val (collection, range) = left.head
      val most = math.min(allowed, entries / collection.entries)
      if (most < 1) full = true else {
        val fixed = largest(collection, limits)
        val reach = fixed.fold(most)(size => math.min(most, math.max(1L, remaining / size)))
        val asked = sized(unit, collection, range, Math.toIntExact(reach + 1), fixed)
        val prefix = asked.iterator.take(Math.toIntExact(reach)).takeWhile { (_, size) =>
          if (size <= remaining || allowed == documents) { allowed -= 1; remaining -= size; true } else false
        }.size
        val beyond = asked.lift(prefix).map(_._1)
        if (prefix > 0) {
          val deleted = collection.in(unit).deleteAll(beyond.fold(range)(key => Filters.and(range, Filters.lt("_id", key))))
          Check(deleted == prefix, "internal", "unnamed content changed within its deletion unit")
          entries -= deleted * collection.entries
        }
        if (beyond.isEmpty) left = left.tail else full = true
      }
    }
    left
  }

  /** The next documents of `content` that one unit inserts: as many as stay within `documents` documents,
    * `indexEntries` index entries and `bytes` bytes together, and at least one while there is one. */
  def batch(content: BufferedIterator[Written], documents: Long, indexEntries: Long, bytes: Long): Vector[Written] = {
    val taken = Vector.newBuilder[Written]
    var (count, entries, held) = (0L, 0L, 0L)
    while (content.hasNext && (count == 0L || (count + 1 <= documents && entries + content.head.collection.entries <= indexEntries && held + content.head.bytes <= bytes))) {
      val next = content.next()
      taken += next
      count += 1; entries += next.collection.entries; held += next.bytes
    }
    taken.result()
  }
  def entries(documents: Vector[Written]): Long = documents.iterator.map(_.collection.entries.toLong).sum
  def bytes(documents: Vector[Written]): Long = documents.iterator.map(_.bytes).sum
  /** Inserts `documents`, those of each collection in their order, in statements within the limits' bounds of one
    * statement of inserts. */
  def insert(unit: WriteUnit, documents: Vector[Written], limits: ContentLimits): Unit = {
    val waiting = mutable.LinkedHashMap.empty[Collection, (mutable.ArrayBuffer[Written], Long)]
    def flush(collection: Collection): Unit = waiting.remove(collection).foreach((held, _) => collection.in(unit).insertAll(held.toSeq.map(_.document)))
    documents.foreach { document =>
      Check(largest(document.collection, limits).forall(document.bytes <= _), "internal", s"a document of ${document.collection.name} is larger than a clean-up counts it")
      val (held, size) = waiting.getOrElse(document.collection, (mutable.ArrayBuffer.empty[Written], 0L))
      if (held.nonEmpty && (held.size >= limits.insertDocuments || size + document.bytes > limits.insertBytes)) {
        flush(document.collection)
        waiting(document.collection) = (mutable.ArrayBuffer(document), document.bytes)
      } else { held += document; waiting(document.collection) = (held, size + document.bytes) }
    }
    waiting.keys.toList.foreach(flush)
  }

  /** What naming the revision `cut` writes in the unit's state, which admitted the request with `target` and `source`
    * ([[decide]]): the revision's document; the source, inserted with its first revision or its head set; the
    * unfinished jobs of older revisions ended superseded, but a Running one whose lease has not ended; the new head's
    * job, Queued; and the receipt. It reads the source's unfinished jobs and the unit's clock, and writes nothing.
    * What ending a job removes of what the job kept for its windows is bounded by `checkpoints`
    * ([[CheckpointPorts.superseding]]), so the writes fit one unit whatever the jobs kept. */
  def naming(unit: ReadUnit, indexing: Indexing, checkpoints: CheckpointLimits, owner: String, key: String, request: IngestRequest, digest: String, target: OwnerTarget, source: Option[StoredSource],
    cut: CutRevision, joined: Boolean): Naming = {
    val (id, next) = (cut.revision.source, cut.revision.revision)
    Check(source.forall(_.id == id) && source.fold(0)(_.head) + 1 == next, "internal", "an ingest's content was cut for another head")
    val judged = JobDocs.judged(unit)
    val unfinished = source.fold(Vector.empty[StoredJob])(known => JobDocs.unfinished(unit, known.id, known.owner)).filter(_.revision < next)
    val (kept, ended) = unfinished.partition(job => ClaimRule.leased(job.ruled, judged))
    val superseding = JobDocs.superseding(unit, ended, checkpoints)
    // The legacy plan already counts each job's document and base index entries.
    // The joint debit also accounts for the old keys that the replacement moves.
    val changedQueueEntries = if (joined)
      ended.iterator.map(job => JobDocs.changeEntries(job, job.superseded).toLong - JobDocs.collection.entries).sum
    else 0L
    def predecessors(of: Vector[StoredJob]): List[Jobs.Predecessor] =
      of.toList.map(job => Jobs.Predecessor(job.id, job.revision, job.state == JobState.Queued, ClaimRule.invalidated(job.ruled, indexing.epoch)))
    val inherited = Jobs.successorOrder(predecessors(ended), predecessors(kept)).flatMap(of => unfinished.find(_.id == of))
    // A predecessor without a time or a class (a case planted it so) gives none: the new job waits from now, as fresh work.
    val job = StoredJob(UUID.randomUUID(), id, owner, next, target.profile, JobState.Queued, 0L, UUID.randomUUID(), 0, None, None, None, 0, None, 0L, target.epoch,
      Some(inherited.flatMap(_.waitingSince).getOrElse(unit.now)), Some(inherited.flatMap(_.bulk).getOrElse(false)), 0, 0L)
    val receipt = IngestReceipt(request.requestId, id, next, job.id)
    val stored = Revisions.document(cut.revision)
    Naming(receipt, 4L + superseding.documents,
      Revisions.collection.entries + Sources.collection.entries + JobDocs.collection.entries + Receipts.collection.entries + superseding.indexEntries + changedQueueEntries,
      ContentRows.size(stored), { writing =>
        Revisions.collection.in(writing).insert(stored)
        if (source.isEmpty) Sources.insert(writing, StoredSource(id, owner, key, next, tombstone = false, request.source.producerSessionId, request.source.subagentId, None))
        else Sources.advance(writing, id, next)
        superseding.write(writing)
        JobDocs.queued(writing, job)
        Receipts.insert(writing, StoredReceipt(digest, receipt))
      })
  }
}

/** One attempt of an ingest that a unit that only reads admitted: the units that may write ([[Ingest]]). `decide` is
  * the decision at a unit's state, and `cut` the revision with its content, cut for the head that the reading unit
  * found, `head`. Each unit runs under its name ([[Ingest.FirstUnit]] and the others), so that a case can stand
  * between two of them.
  *
  * The largest unit of an attempt holds the documents and the index entries of [[UnitBounds]] and, of content, the
  * bytes of [[ContentLimits.unitBytes]]: a unit of content is cut there and a unit of deletes ends there. The naming
  * unit holds five documents and eleven index entries and what ending the source's unfinished jobs writes: a
  * document and its index entries a job, and of what the jobs kept for their windows no more than the checkpoints'
  * bound of a supersession ([[CheckpointLimits]]). An ingest whose naming unit would still be beyond the bounds of
  * a unit, under bounds that a suite made small, is refused, `UnitTooLarge`, in its first unit, before anything of
  * it is written. */
private[mongodb] final class IngestAttempt(storage: StorageUnits, decide: ReadUnit => Ingested, owner: String, key: String, request: IngestRequest, digest: String, head: Option[HeadLayout],
  cut: CutRevision) {
  private val attempt = UUID.randomUUID()
  private val (bounds, limits) = (storage.limits.unit, storage.limits.content)
  private val content = cut.content().buffered
  private val owned = IngestOwner(attempt, cut.revision.source)
  /** The next documents of the content that one unit inserts. A unit of content holds one document and one index
    * entry fewer than a unit may: the first one of an attempt holds the ownership document beside them. */
  private def batch(): Vector[Written] = Ingest.batch(content, math.max(bounds.documents - 1L, 1L), math.max(bounds.indexEntries - Ingests.collection.entries.toLong, 1L), limits.unitBytes)
  private def named(unit: ReadUnit, target: OwnerTarget, source: Option[StoredSource], expiring: Option[MongoUpload]): Naming = {
    val naming = Ingest.naming(unit, storage.ownerIndexing(unit, owner, None), storage.limits.jobs.checkpoints,
      owner, key, request, digest, target, source, cut, joined = storage.namingSearchUnits.nonEmpty)
    expiring.fold(naming) { upload =>
      Naming(naming.receipt, naming.documents + 1, naming.indexEntries + UploadRows.attempts.entries, naming.bytes, { writing =>
        UploadRows.expire(writing, upload)
        naming.write(writing)
      })
    }
  }

  private def expiryEntries(expiring: Option[MongoUpload]): Long =
    expiring.size * (UploadRows.EndedWrite - UploadRows.attempts.entries)

  /** What an attempt's first unit left to do. */
  private enum Begun {
    /** The ingest has its answer: its one unit took effect, or a repeat's receipt was found. */
    case Answered(receipt: IngestReceipt)
    /** The attempt is the owner of the source's unnamed content: `clearing` is where an earlier attempt's is to be
      * deleted, and `written` whether the first documents of this attempt's content are in the store. */
    case Owning(clearing: Vector[(Collection, Bson)], written: Boolean)
  }

  /** Refuses an ingest of several units whose naming unit would not be within the bounds of a unit: the four documents
    * that name a revision, the ownership document that the unit deletes, and what ending the source's unfinished jobs
    * writes. Asked in the attempt's first unit, before anything of the ingest is written, and again where it names. */
  private def admitted(naming: Naming): Naming = { bounds.admit(naming.documents + 1L, naming.indexEntries + Ingests.collection.entries); naming }

  def run(): IngestReceipt = {
    val first = batch()
    val begun = storage.unit(Ingest.FirstUnit) { unit =>
      decide(unit) match {
        case Ingested.Replayed(receipt) => Begun.Answered(receipt)
        case Ingested.Admitted(target, source, expiring) =>
          val earlier = Ingests.lease(unit, owner, key)
          val naming = named(unit, target, source, expiring)
          earlier match {
            case None =>
              // The whole ingest is this unit where the content and what names it fit one unit together.
              val whole = !content.hasNext && first.size + naming.documents <= bounds.documents && Ingest.entries(first) + naming.indexEntries <= bounds.indexEntries &&
                (first.isEmpty || Ingest.bytes(first) + naming.bytes <= limits.unitBytes)
              if (whole) {
                MongoHeadDualWrite.naming(storage, unit, cut.revision, owner)(
                  (first.size + naming.documents, Ingest.entries(first) + naming.indexEntries + expiryEntries(expiring))) {
                  Ingest.insert(unit, first, limits)
                  naming.write(unit)
                  Begun.Answered(naming.receipt)
                }
              } else {
                admitted(naming)
                bounds.admit(first.size + 1L, Ingest.entries(first) + Ingests.collection.entries)
                Ingests.put(unit, owner, key, owned)
                Ingest.insert(unit, first, limits)
                Begun.Owning(Vector.empty, written = true)
              }
            case Some(found) =>
              // The content of a source that does not exist yet is kept under the id that the document stores: a
              // request that was cut under another id is made again, and reads that id first.
              if (source.isEmpty && found.owner.source != owned.source) throw Ingest.overtaken
              admitted(naming)
              Ingests.put(unit, owner, key, IngestLease(owned, found.uploadTail))
              Begun.Owning(Ingest.unnamed(owned.source, head), written = false)
          }
      }
    }
    begun match {
      case Begun.Answered(receipt) => receipt
      case Begun.Owning(clearing, written) =>
        var answer = Option.empty[IngestReceipt]
        /** A unit of the attempt after its first: the decision again, and that the attempt is still the owner. None
          * once the ingest has its answer, which is then the receipt that a repeat of the request left. */
        def owning[A](name: String)(work: (WriteUnit, OwnerTarget, Option[StoredSource], Option[MongoUpload], IngestLease) => A): Option[A] = if (answer.nonEmpty) None else storage.unit(name) { unit =>
          decide(unit) match {
            case Ingested.Replayed(receipt) => Left(receipt)
            case Ingested.Admitted(target, source, expiring) =>
              val lease = Ingests.lease(unit, owner, key).filter(_.owner == owned).getOrElse(throw Ingest.overtaken)
              Right(work(unit, target, source, expiring, lease))
          }
        } match {
          case Left(receipt) => answer = Some(receipt); None
          case Right(value) => Some(value)
        }
        var left = clearing
        while (left.nonEmpty && answer.isEmpty) owning(Ingest.ClearingUnit) { (unit, _, _, _, lease) =>
          val note = lease.uploadTail.size
          val remaining = Ingest.clear(unit, left, bounds.documents.toLong - note, bounds.indexEntries.toLong - note * Ingests.collection.entries, limits)
          if (remaining.isEmpty && lease.uploadTail.nonEmpty) Ingests.put(unit, owner, key, owned)
          remaining
        }.foreach(left = _)
        var documents = if (written) batch() else first
        while (documents.nonEmpty && answer.isEmpty) {
          owning(Ingest.ContentUnit) { (unit, _, _, _, _) =>
            bounds.admit(documents.size.toLong, Ingest.entries(documents))
            Ingest.insert(unit, documents, limits)
          }
          documents = batch()
        }
        owning(Ingest.NamingUnit) { (unit, target, source, expiring, _) =>
          val naming = admitted(named(unit, target, source, expiring))
          MongoHeadDualWrite.naming(storage, unit, cut.revision, owner)(
            (naming.documents + 1L, naming.indexEntries + Ingests.collection.entries + expiryEntries(expiring))) {
            naming.write(unit)
            Ingests.delete(unit, owner, key)
            naming.receipt
          }
        }.foreach(receipt => answer = Some(receipt))
        answer.getOrElse(throw DomainError("internal", "an ingest ended without an answer"))
    }
  }
}
