package chronicle.storage.mongodb

import chronicle.MessageChain
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.model.Filters
import java.time.Instant
import java.util.UUID
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored}
import scala.collection.mutable

/** An independent walk of the native source/revision names and each committed cut. Units only retain bounded
  * coordinates, counts and hash words, never a row, message, raw tail, collection handle or read unit. */
private[mongodb] object MongoTransferArchiveCensus {
  import MongoTransferArchiveNative.*

  final case class FileSlot(id: FileId, epoch: ContentEpoch, revision: RevisionId, length: Long) {
    def key: Key = archiveKey(Kind.File, id.origin, Part.Num(id.file))
  }
  final case class OriginSlot(id: ArchiveOrigin, extent: RevisionExtent, records: Int) {
    def key: Key = archiveKey(Kind.Origin, id)
  }
  val RecordRangeBytes = 112L
  val RecordRangeSpan = BlockBytes / 16
  val RecordRangeKeys = 128
  final case class RawRange(origin: ArchiveOrigin, from: Long, until: Long, first: Int, end: Int) {
    def key: Key = archiveKey(Kind.RecordKey, origin, Part.Num(end - 1), Part.Hash(LastDigest))
  }
  val LastDigest: Digest = Digest(Vector.fill(32)(0xff.toByte))
  final case class BlockSlot(parent: Key, field: ValueField, length: Long, hash: Digest) {
    def key: Key = Key(Kind.ValueBlock, Vector(Part.Parent(parent), Part.Num(field.ordinal), Part.Num(length - 1)))
  }
  final case class CutProof(origin: ArchiveOrigin, records: Int, messageBytes: Long, fragments: Long, rawState: Bytes)
  final case class RevisionSlot(id: RevisionId, fileCount: Int, proof: CutProof) {
    def key: Key = revisionKey(Kind.Revision, id)
  }
  final class Prepared private[MongoTransferArchiveCensus] (val snapshot: Digest, val limits: Limits, val revisions: Vector[RevisionSlot],
    val origins: Vector[OriginSlot], val files: Vector[FileSlot], val recordRanges: Vector[RawRange], val blocks: Vector[BlockSlot], val examined: Work,
    val placement: Option[MongoTransferArchiveFiles.Placement] = None) {
    val revisionsWithFiles: Vector[RevisionSlot] = revisions.filter(_.fileCount != 0)
  }
  /** Archive-query results (not server keys examined or runtime/control reads), and separate value work. */
  final case class Work(rows: Long = 0, bsonBytes: Long = 0, renderedBytes: Long = 0, productBytes: Long = 0,
    planBytes: Long = 0, steps: Long = 0) {
    def include(meter: Meter): Work = copy(rows = rows + meter.rows, bsonBytes = bsonBytes + meter.nativeBytes,
      renderedBytes = renderedBytes + meter.logicalBytes, productBytes = productBytes + meter.productBytes)
  }

  private final case class Frontier(messages: Int, messageBytes: Long, fragments: Long, chain: Bytes, time: Option[Instant],
    rawLength: Long, rawState: Bytes, records: Int)
  private def empty = Frontier(0, 0, 0, MessageChain.initial.toVector, None, 0, initRaw, 0)

  /** A builder is private to one preparation. The control checks the actual native witness and catalogue before
    * entering each short unit. On failure discard the builder; it never exposes a partially prepared plan. */
  final class Builder(at: ExportWitness.Target, limits: Limits = production, placement: Option[MongoTransferArchiveFiles.Placement] = None) {
    private final class Active(val id: RevisionId, val origin: ArchiveOrigin, val extent: RevisionExtent, val files: Int, var end: Frontier) {
      var file = 0
    }
    private val references = mutable.HashMap.empty[UUID, (Int, Boolean)]
    private val revisionIds = mutable.ArrayBuffer.empty[RevisionSlot]
    private val originSlots = mutable.HashMap.empty[ArchiveOrigin, OriginSlot]
    private val sourceOfEpoch = mutable.HashMap.empty[ArchiveOrigin, ContentEpoch]
    private val originOfEpoch = mutable.HashMap.empty[ContentEpoch, ArchiveOrigin]
    private val heads = mutable.HashMap.empty[UUID, OriginSlot]
    private val leases = mutable.HashSet.empty[UUID]
    private val fileSlots = mutable.HashMap.empty[FileId, FileSlot]
    private val ranges = mutable.ArrayBuffer.empty[RawRange]
    private val blocks = mutable.ArrayBuffer.empty[BlockSlot]
    private var frontier: Option[(ArchiveOrigin, RevisionId, Frontier)] = None
    private var previousRevision: Option[RevisionId] = None
    private var active = Option.empty[Active]
    private var previousSource = Option.empty[String]
    private var nativeAfter = Option.empty[String]
    private var reverseAfter = Option.empty[String]
    private var rawBefore = Option.empty[(FileId, Long)]
    private var phase = 0
    private var unusable = false
    private var work = Work()

    private def charge(key: Key, bytes: Long): Unit = {
      if (bytes > limits.planBytes - work.planBytes) refuse(key, Refusal.Limit)
      work = work.copy(planBytes = work.planBytes + bytes)
    }
    private def metered[A](key: Key)(body: Meter => A): A = {
      val meter = new Meter(key, limits, placement)
      val result = checked(meter, Refusal.InvalidRecord)(body(meter))
      work = work.include(meter)
      result
    }
    private def after(collection: Collection, unit: ReadUnit, previous: Option[String]): Option[(String, Long)] = {
      val range = previous.fold(Query.all)(pos => Query(Filters.gt("_id", pos)))
      collection.in(unit).first(range.sorted(ContentRows.ascending).projected(ContentRows.keyAlone))
        .map(row => Stored(collection.name, row).id -> ContentRows.size(row))
    }

    /** Advances by one charge: one source, a revision's metadata, a bounded message batch or a bounded raw window.
      * True means the census still has a step to run. No unit lasts across a call. */
    def step(unit: ReadUnit, observed: ExportWitness.Target): Boolean = {
      guard(unit, observed, at.snapshot, placement)
      if (unusable) throw TransferFailure(Refusal.TargetChanged)
      try {
        work = work.copy(steps = work.steps + 1)
        phase match {
          case 0 => seekSource(unit)
          case 1 => active.fold(seekRevision(unit))(readCut(unit, _))
          case 2 => reverse(unit, Ingests.collection)
          case 3 => reverse(unit, Heads.collection)
          case 4 => reverse(unit, Pieces.collection)
          case 5 => reverse(unit, RawStrides.collection)
          case _ => ()
        }
        phase != 6
      } catch {
        case scala.util.control.NonFatal(error) => unusable = true; throw error
      }
    }

    private def seekSource(unit: ReadUnit): Unit = after(Sources.collection, unit, previousSource) match {
      case None => phase = 1
      case Some((key, bson)) =>
        val id = ContentRows.uuid(Sources.collection, "_id", key)
        metered(sourceKey(id)) { meter =>
          meter.read(bson)
          val native = source(unit, id, meter)
          sourceRecord(unit, native, meter)
          charge(meter.focus, 144)
          if (references.put(id, native.head -> native.tombstone).nonEmpty) meter.fail(Refusal.Duplicate)
          previousSource = Some(key)
        }
    }

    private def closedSource(): Unit = previousRevision.foreach { prior =>
      metered(sourceKey(prior.session))(_.require(references(prior.session)._1 == prior.revision, Refusal.InvalidDensity))
    }

    private def seekRevision(unit: ReadUnit): Unit = after(Revisions.collection, unit, nativeAfter) match {
      case None => closedSource(); phase = 2
      case Some((key, bson)) =>
        val (id, number) = Revisions.named(key)
        val revisionId = RevisionId(id, number)
        metered(revisionKey(Kind.Revision, revisionId)) { meter =>
          meter.read(bson)
          val (head, tombstone) = references.getOrElse(id, meter.fail(Refusal.MissingLink))
          if (tombstone) nativeAfter = Some(key) // Deferred purge rows are no longer committed content.
          else {
            meter.require(number > 0 && number <= head, Refusal.InvalidDensity)
            if (!previousRevision.exists(_.session == id)) closedSource()
            meter.require(number == previousRevision.filter(_.session == id).fold(1)(prior => Math.incrementExact(prior.revision)), Refusal.InvalidDensity)
            val native = revision(unit, revisionId, meter)
            val origin = if (!native.extendable) {
              meter.require(native.base == number && native.epochIdentity.isEmpty, Refusal.InvalidRecord)
              ArchiveOrigin.Legacy(revisionId)
            } else {
              meter.require(native.files.size == 1, Refusal.InvalidRecord)
              if (native.base == number) ArchiveOrigin.Epoch(native.epochIdentity.getOrElse(meter.fail(Refusal.UnrepresentableStaging)))
              else {
                val previous = frontier.filter(f => f._1.isInstanceOf[ArchiveOrigin.Epoch] && originSlots(f._1).extent.epoch == native.extent.epoch)
                  .getOrElse(meter.fail(Refusal.MissingLink))
                meter.require(native.epochIdentity.isEmpty, Refusal.Duplicate)
                previous._1
              }
            }
            sourceOfEpoch.get(origin) match {
              case Some(bound) => meter.require(bound == native.extent.epoch && frontier.exists(_._1 == origin), Refusal.Duplicate)
              case None =>
                charge(meter.focus, 240)
                sourceOfEpoch.put(origin, native.extent.epoch)
                if (originOfEpoch.put(native.extent.epoch, origin).nonEmpty) meter.fail(Refusal.Duplicate)
            }
            val old = frontier.filter(_._1 == origin)
            old.foreach { (_, previous, end) =>
              val prior = revision(unit, previous, meter).files.head
              meter.require(native.messages >= end.messages && native.files.head.bytes >= end.rawLength && prior.path == native.files.head.path, Refusal.InvalidRecord)
            }
            val contents = envelope(native, meter)
            if (native.extendable) meter.require(digest(contents, meter).contains(native.files.head.sha256), Refusal.InvalidBytes)
            register(revisionKey(Kind.Revision, revisionId), ValueField.Envelope, contents)
            active = Some(new Active(revisionId, origin, native.extent, native.files.size, old.fold(empty)(_._3)))
            nativeAfter = Some(key)
          }
        }
    }

    private def register(key: Key, field: ValueField, semantic: Semantic): Unit = semantic.value match {
      case Value.Blocked(_, ref) => charge(key, 192); blocks += BlockSlot(key, field, ref.length, ref.sha256)
      case _ => ()
    }

    private def readCut(unit: ReadUnit, of: Active): Unit = {
      if (of.end.messages < of.extent.messages) readMessages(unit, of)
      else if (of.file < of.files) readFile(unit, of)
      else metered(revisionKey(Kind.Revision, of.id)) { meter =>
        val native = revision(unit, of.id, meter)
        meter.require(native.chain == of.end.chain && native.last == of.end.time.map(_.toString), Refusal.InvalidRecord)
        charge(meter.focus, 304)
        revisionIds += RevisionSlot(of.id, of.files, CutProof(of.origin, of.end.records, of.end.messageBytes, of.end.fragments, of.end.rawState))
        val slot = OriginSlot(of.origin, of.extent, of.end.records)
        originSlots.put(of.origin, slot)
        if (references(of.id.session)._1 == of.id.revision) heads.put(of.id.session, slot)
        frontier = Some((of.origin, of.id, of.end))
        previousRevision = Some(of.id)
        active = None
      }
    }

    private def readMessages(unit: ReadUnit, of: Active): Unit = {
      metered(archiveKey(Kind.Message, of.origin, Part.Num(of.end.messages))) { meter =>
        val from = of.end.messages
        val sizes = messageSizes(unit, of.extent, from, from + math.min(128, of.extent.messages - from), meter)
        // Compact message JSON can grow to six times the framed product charge (escaped controls).
        // Bound both stages of a batch, but allow a singleton to use its separately measured ceiling.
        val budget = math.min(limits.unitBytes / 8L, limits.valueBytes.toLong)
        var charged = 0L
        val selected = sizes.takeWhile { size =>
          val take = charged == 0 || size.cost <= budget - charged
          if (take) charged += size.cost
          take
        }
        val values = messages(unit, of.extent, selected, meter)
        selected.zip(values).foreach { (size, value) =>
          val semantic = messageValue(value, size, meter)
          register(archiveKey(Kind.Message, of.origin, Part.Num(size.position)), ValueField.Message, semantic)
          val (bytes, fragments, when) = measures(value, size)
          val before = of.end
          of.end = before.copy(messages = before.messages + 1, messageBytes = Math.addExact(before.messageBytes, bytes),
            fragments = Math.addExact(before.fragments, fragments), chain = MessageChain.extend(before.chain.toArray, Iterator.single(value)).toVector,
            time = (before.time ++ when).maxOption)
        }
      }
    }

    private def rawWindow(unit: ReadUnit, of: Active, end: Long, from: Long, meter: Meter): (Array[Byte], Int) = {
      val count = math.min(end - from, BlockBytes.toLong).toInt
      val bytes = raw(unit, of.extent.epoch, of.file, end, from, count, meter)
      if (of.origin.isInstanceOf[ArchiveOrigin.Legacy]) bytes -> count
      else {
        def aligned(input: Array[Byte]): Int = input.lastIndexOf('\n'.toByte) + 1
        val taken = aligned(bytes)
        if (taken > 0) bytes -> taken
        else if (end - from <= count) meter.fail(Refusal.InvalidBytes)
        else {
          val longer = math.min(end - from, limits.lineBytes.toLong).toInt
          if (longer <= count) meter.fail(Refusal.Limit)
          val extended = raw(unit, of.extent.epoch, of.file, end, from, longer, meter)
          val found = aligned(extended)
          if (found == 0) meter.fail(if (longer == end - from) Refusal.InvalidBytes else Refusal.Limit)
          extended -> found
        }
      }
    }

    private def readFile(unit: ReadUnit, of: Active): Unit = {
      val fileId = FileId(of.origin, of.file)
      metered(archiveKey(Kind.File, of.origin, Part.Num(of.file))) { meter =>
        val file = revision(unit, of.id, meter).files(of.file)
        val before = of.end
        val from = before.rawLength
        val state = rawState(unit, of.extent.epoch, of.file, file.bytes, from, before.rawState, meter)
        if (from < file.bytes) {
          val (bytes, taken) = rawWindow(unit, of, file.bytes, from, meter)
          var records = before.records
          of.origin match {
            case _: ArchiveOrigin.Epoch =>
              var pending = Option.empty[RawRange]
              var keys = 0
              def flush(): Unit = {
                pending.foreach { span => charge(meter.focus, RecordRangeBytes); ranges += span }
                pending = None
                keys = 0
              }
              records = rawLines(bytes, taken, before.records, meter) { (start, stop, record, next, lineKeys) =>
                if (lineKeys > 0) {
                  if (pending.exists(span => from + stop - span.from > RecordRangeSpan || keys.toLong + lineKeys > RecordRangeKeys)) flush()
                  pending = Some(pending.fold(RawRange(of.origin, from + start, from + stop, record, next))(
                    span => span.copy(until = from + stop, end = next)))
                  keys += lineKeys
                }
              }((_, _) => ())
              flush()
            case _: ArchiveOrigin.Legacy => ()
          }
          state.update(bytes, 0, taken)
          of.end = before.copy(rawLength = state.length, rawState = compact(state), records = records)
        }
        if (state.length == file.bytes) {
          meter.require(Digest(state.digest.toVector) == Digest.parse(file.sha256), Refusal.InvalidBytes)
          if (!fileSlots.contains(fileId)) charge(meter.focus, 128)
          fileSlots.put(fileId, FileSlot(fileId, of.extent.epoch, of.id, file.bytes))
          of.file += 1
          of.origin match {
            case _: ArchiveOrigin.Legacy => of.end = of.end.copy(rawLength = 0, rawState = initRaw)
            case _: ArchiveOrigin.Epoch => ()
          }
        }
      }
    }

    /** Scan native rows independently of the records reachable from a cut. Unnamed content only belongs to
      * a tombstone's sweep or to the exact next write of a source that still has its ownership document. */
    private def reverse(unit: ReadUnit, collection: Collection): Unit = {
      val count = math.min(256, limits.unitRows)
      val minimum = reverseAfter.fold(Query.all)(position => Query(Filters.gt("_id", position)))
      val rows = if (collection == RawStrides.collection) {
        val matchKey = reverseAfter.fold(Doc())(position => Doc("_id" -> Doc("$gt" -> Doc.text(position))))
        collection.in(unit).aggregate(Seq(Doc("$match" -> matchKey), Doc("$sort" -> ContentRows.ascending.toBsonDocument),
          Doc("$limit" -> Doc.int(count)), Doc("$project" -> Doc("length" -> Doc("$binarySize" -> Doc.text("$bytes"))))), None)
      } else {
        val fields = if (collection == Ingests.collection) ContentRows.only("source", "attempt") else ContentRows.keyAlone
        collection.in(unit).all(minimum.sorted(ContentRows.ascending).projected(fields).limited(count))
      }
      // Native bytes beside a directory-placed archive are not its own: the archive's bytes are extents only.
      if (collection == RawStrides.collection && placement.nonEmpty && rows.nonEmpty) refuse(Key(Kind.FileExtent, Vector.empty), Refusal.Placement)
      if (rows.isEmpty) {
        phase += 1
        reverseAfter = None
      } else rows.foreach { row =>
        val stored = Stored(collection.name, row)
        if (collection == Ingests.collection) {
          val session = ContentRows.uuid(collection, "source", stored.text("source"))
          metered(sourceKey(session)) { meter =>
            meter.read(ContentRows.size(row))
            ContentRows.uuid(collection, "attempt", stored.text("attempt"))
            if (references.get(session).exists(!_._2)) {
              val native = source(unit, session, meter)
              meter.require(stored.id == Ingests.key(native.owner, native.key), Refusal.MissingLink)
            }
            charge(meter.focus, 64)
            meter.require(leases.add(session), Refusal.Duplicate)
          }
        } else {
          val parts = ContentRows.parts(collection, stored.id, if (collection == Heads.collection) 3 else 4)
          val session = ContentRows.uuid(collection, "_id", parts(0))
          val base = ContentRows.int(collection, parts(1))
          val epoch = ContentEpoch(session, base)
          metered(sourceKey(session)) { meter =>
            meter.read(ContentRows.size(row))
            val commit = originOfEpoch.get(epoch).map(originSlots)
            val owned = leases.contains(session)
            val retired = references.get(session).exists(_._2)
            val unnamedBase = owned && !retired && base.toLong == references.get(session).fold(1L)(_._1.toLong + 1L)
            val unnamedExtension = owned && commit.exists(slot => heads.get(session).contains(slot) && slot.id.isInstanceOf[ArchiveOrigin.Epoch])
            val slot = ContentRows.int(collection, parts(2))
            if (!retired && !unnamedBase) {
              if (collection != RawStrides.collection) {
                meter.require(commit.exists(cut => slot >= 0 && slot < cut.extent.messages) || unnamedExtension, Refusal.MissingLink)
              } else {
                val offset = ContentRows.long(collection, parts(3))
                val file = commit.flatMap(cut => fileSlots.get(FileId(cut.id, slot)))
                file match {
                  case Some(held) if offset < held.length =>
                    val expected = rawBefore.filter(_._1 == held.id).fold(0L)(_._2)
                    val length = stored.int("length")
                    val focus = archiveKey(Kind.FileBlock, held.id.origin, Part.Num(held.id.file), Part.Num(offset))
                    if (offset != expected || length <= 0 || length.toLong > held.length - offset) refuse(focus, Refusal.InvalidBytes)
                    rawBefore = Some(held.id -> (offset + length))
                  case _ => meter.require(unnamedExtension && slot == 0 && file.exists(f => offset >= f.length), Refusal.MissingLink)
                }
              }
            }
          }
        }
        reverseAfter = Some(stored.id)
      }
    }

    def finish(): Prepared = {
      if (phase != 6 || unusable) throw TransferFailure(Refusal.NotReady)
      def ordered[A](rows: Iterable[A])(at: A => Key): Vector[A] = rows.iterator.toVector.sortBy(at)(using keyOrder)
      new Prepared(at.snapshot, limits, revisionIds.toVector, ordered(originSlots.values)(_.key),
        ordered(fileSlots.values)(_.key), ordered(ranges)(_.key), ordered(blocks)(_.key), work, placement)
    }
  }
}
