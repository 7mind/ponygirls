package chronicle.storage.mongodb

import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.model.Filters
import ponygirls.mongodb.{Query, ReadUnit, Stored}

/** Private readback of committed content. There is deliberately no transfer registration or native write path.
  * The caller owns a read unit checked for reservation, native head and catalogue. Reopening that unit needs
  * only this witness-bound metadata plan and a contract cursor, not a cursor or payload retained from MongoDB. */
private[mongodb] final class MongoTransferArchiveContent(val prepared: MongoTransferArchiveCensus.Prepared) {
  import MongoTransferArchiveCensus.*
  import MongoTransferArchiveNative.*

  private val limits = prepared.limits
  private val byOrigin = prepared.origins.iterator.map(slot => slot.id -> slot).toMap
  private val byFile = prepared.files.iterator.map(slot => slot.id -> slot).toMap
  private val byRevision = prepared.revisions.iterator.map(slot => slot.id -> slot).toMap
  private val messageOrigins = prepared.origins.filter(_.extent.messages != 0)
  private val blockFiles = prepared.files.filter(_.length != 0)
  private val byValue = prepared.blocks.iterator.map(slot => (slot.parent -> slot.field) -> slot).toMap

  private def check(unit: ReadUnit, at: ExportWitness.Target): Unit = guard(unit, at, prepared.snapshot, prepared.placement)
  private def rev(unit: ReadUnit, slot: RevisionSlot, meter: Meter): StoredRevision = {
    val native = revision(unit, slot.id, meter)
    meter.require(native.files.size == slot.fileCount, Refusal.TargetChanged)
    native
  }
  private def fileRef(file: StoredFile, meter: Meter): ValueRef = checked(meter, Refusal.InvalidBytes) {
    ValueRef(file.bytes, Digest.parse(file.sha256))
  }
  private def fileFor(unit: ReadUnit, slot: FileSlot, meter: Meter): StoredFile = {
    val planned = byRevision.getOrElse(slot.revision, meter.fail(Refusal.MissingLink))
    val file = files(unit, slot.revision, slot.id.file, 1, Some(planned.fileCount), Some(slot.epoch.base), meter).head
    meter.require(file.bytes == slot.length, Refusal.TargetChanged)
    file
  }
  private def message(unit: ReadUnit, slot: OriginSlot, position: Int, meter: Meter): (String, Semantic) = {
    meter.require(position >= 0 && position < slot.extent.messages, Refusal.MissingLink)
    val sizes = messageSizes(unit, slot.extent, position, position + 1, meter)
    val value = messages(unit, slot.extent, sizes, meter).head
    (value.id, messageValue(value, sizes.head, meter))
  }
  private def revisionRecord(unit: ReadUnit, slot: RevisionSlot, meter: Meter): Record.Revision = {
    val native = rev(unit, slot, meter)
    val value = envelope(native, meter)
    val proof = slot.proof
    val prefix = proof.origin match {
      case _: ArchiveOrigin.Legacy => None
      case _: ArchiveOrigin.Epoch =>
        val file = native.files.head
        val bytes = rawState(unit, native.extent.epoch, 0, file.bytes, file.bytes, proof.rawState, meter).state.toVector
        Some(Prefix(native.messages, proof.records, file.bytes, proof.messageBytes, proof.fragments, bytes,
          Digest(native.chain), native.last.map(java.time.Instant.parse)))
    }
    Record.Revision(slot.id, native.binding, proof.origin, digest(value, meter), value.value, prefix, native.messages, slot.fileCount)
  }

  private final class ReadWork {
    private var counted = Work()
    def result: Work = counted
    def spend[A](focus: Key)(body: Meter => A): A = {
      val meter = new Meter(focus, limits, prepared.placement)
      val result = checked(meter, Refusal.InvalidRecord)(body(meter))
      counted = counted.include(meter).copy(steps = counted.steps + 1)
      result
    }
    // Stop before opening another bounded native selection, independently of the size of its encoded frame.
    def room: Boolean = counted.bsonBytes < limits.unitBytes / 2 && counted.renderedBytes + counted.productBytes < limits.unitBytes / 2 &&
      counted.rows < limits.unitRows / 2
  }
  private def seek[A](rows: Vector[A], prior: Option[Key], inclusive: Boolean = false)(at: A => Key): Iterator[A] = {
    var low = 0
    var high = rows.size
    prior.foreach { key =>
      while (low < high) {
        val mid = low + (high - low) / 2
        val order = keyOrder.compare(at(rows(mid)), key)
        if (order < 0 || (!inclusive && order == 0)) low = mid + 1 else high = mid
      }
    }
    (low until rows.size).iterator.map(rows)
  }
  private def cursor(kind: Kind, prior: Option[Cursor], at: ExportWitness.Target): Option[Key] = prior.map { value =>
    value.check(kind, at.snapshot)
    value.position match {
      case CursorPosition.Keyset(key) => key
      case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
    }
  }
  private def originOf(part: Part): ArchiveOrigin = part.asInstanceOf[Part.Archive].value
  private def numberOf(part: Part): Long = part.asInstanceOf[Part.Num].value
  private def idOf(part: Part): java.util.UUID = part.asInstanceOf[Part.Id].value

  private def candidates(unit: ReadUnit, kind: Kind, from: Option[Key], bounds: Bounds, work: ReadWork): Iterator[Record] = {
    import Kind.*
    kind match {
      case Source =>
        val range = from.fold(Query.all)(prior => Query(Filters.gt("_id", idOf(prior.parts.head).toString)))
        val selected = work.spend(from.getOrElse(Key(Source, Vector.empty))) { meter =>
          val rows = Sources.collection.in(unit).all(range.sorted(ContentRows.ascending).projected(ContentRows.keyAlone).limited(bounds.records))
          rows.foreach(row => meter.read(ContentRows.size(row)))
          rows
        }
        selected.iterator.map { row =>
          val id = ContentRows.uuid(Sources.collection, "_id", Stored(Sources.collection.name, row).id)
          work.spend(sourceKey(id))(meter => sourceRecord(unit, source(unit, id, meter), meter))
        }
      case Revision => seek(prepared.revisions, from)(_.key).map { row =>
        work.spend(row.key)(revisionRecord(unit, row, _))
      }
      case Origin => seek(prepared.origins, from)(_.key).map { slot =>
        val rawPath = slot.id match {
          case _: ArchiveOrigin.Legacy => None
          case _: ArchiveOrigin.Epoch =>
            val file = byFile(FileId(slot.id, 0))
            Some(work.spend(slot.key)(fileFor(unit, file, _).path))
        }
        Record.Origin(slot.id, slot.extent.source, rawPath, slot.extent.messages, slot.records)
      }
      case Message => seek(messageOrigins, from)(slot => archiveKey(Message, slot.id, Part.Num(slot.extent.messages - 1))).flatMap { row =>
        val start = from.filter(f => originOf(f.parts.head) == row.id).fold(0L)(f => math.max(0L, numberOf(f.parts(1)) + 1L))
        (start.toInt until row.extent.messages).iterator.map { position =>
          work.spend(archiveKey(Message, row.id, Part.Num(position))) { meter =>
            val (id, value) = message(unit, row, position, meter)
            Record.Message(row.id, position, id, value.value)
          }
        }
      }
      case RecordKey => seek(prepared.recordRanges, from, inclusive = true)(_.key).flatMap { range =>
        val file = byFile(FileId(range.origin, 0))
        work.spend(range.key) { meter =>
          val bytes = raw(unit, file.epoch, file.id.file, file.length, range.from, Math.toIntExact(range.until - range.from), meter)
          val found = Vector.newBuilder[Record]
          var retained = 0
          val end = rawRecords(bytes, bytes.length, range.first, meter) { (position, ids) =>
            if (retained <= bounds.records) {
              ids.map(id => Record.RecordKey(range.origin, position, Digest.hash(utf8(id)))).sortBy(key)(using keyOrder).foreach { record =>
                if (retained <= bounds.records && from.forall(keyOrder.lt(_, key(record)))) { found += record; retained += 1 }
              }
            }
          }
          meter.require(end == range.end, Refusal.TargetChanged)
          found.result().iterator
        }
      }
      case RevisionFile =>
        val emitting = prepared.revisionsWithFiles
        def last(slot: RevisionSlot): Key = revisionKey(RevisionFile, slot.id, Part.Num(slot.fileCount - 1))
        seek(emitting, from)(last).flatMap { slot =>
          val start = from.filter(k => idOf(k.parts.head) == slot.id.session && numberOf(k.parts(1)) == slot.id.revision)
            .fold(0)(k => math.max(0L, numberOf(k.parts(2)) + 1).toInt)
          (start until slot.fileCount by bounds.records).iterator.flatMap { first =>
            work.spend(revisionKey(RevisionFile, slot.id, Part.Num(first))) { meter =>
              val selected = files(unit, slot.id, first, math.min(bounds.records, slot.fileCount - first), Some(slot.fileCount), None, meter)
              selected.zipWithIndex.map { (file, index) =>
                val number = first + index
                Record.RevisionFile(slot.id, number, FileId(slot.proof.origin, number), file.path, fileRef(file, meter))
              }.iterator
            }
          }
        }
      case File => seek(prepared.files, from)(_.key).map { slot =>
        work.spend(slot.key)(meter => Record.File(slot.id, fileRef(fileFor(unit, slot, meter), meter)))
      }
      case FileBlock =>
        def last(slot: FileSlot): Key = archiveKey(FileBlock, slot.id.origin, Part.Num(slot.id.file), Part.Num(grid(slot.length - 1)))
        seek(blockFiles, from)(last).flatMap { slot =>
          val start = from.filter(k => originOf(k.parts.head) == slot.id.origin && numberOf(k.parts(1)) == slot.id.file)
            .fold(0L)(k => if (numberOf(k.parts(2)) < 0) 0L else grid(numberOf(k.parts(2))) + BlockBytes)
          (start until slot.length by BlockBytes.toLong).iterator.map { offset =>
            val focus = archiveKey(FileBlock, slot.id.origin, Part.Num(slot.id.file), Part.Num(offset))
            work.spend(focus) { meter =>
              val length = math.min(BlockBytes.toLong, slot.length - offset).toInt
              Record.FileBlock(slot.id, offset, raw(unit, slot.epoch, slot.id.file, slot.length, offset, length, meter).toVector)
            }
          }
        }
      case ValueBlock =>
        def last(slot: BlockSlot): Key = Key(ValueBlock, slot.key.parts.take(2) :+ Part.Num(grid(slot.length - 1)))
        seek(prepared.blocks, from)(last).flatMap { slot =>
          val start = from.filter(_.parts.take(2) == slot.key.parts.take(2))
            .fold(0L)(k => if (numberOf(k.parts(2)) < 0) 0L else grid(numberOf(k.parts(2))) + BlockBytes)
          (start until slot.length by BlockBytes.toLong).iterator.map { offset =>
            work.spend(slot.parent)(valueBlockAt(unit, slot, offset, _))
          }
        }
      case _ => throw TransferFailure(Refusal.InvalidRecord, Some(kind))
    }
  }

  private def grid(offset: Long): Long = offset / BlockBytes * BlockBytes

  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page =
    pageMeasured(unit, at, kind, after, bounds)._1

  def pageMeasured(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): (Page, Work) = {
    check(unit, at)
    val from = cursor(kind, after, at)
    val work = new ReadWork
    val rows = candidates(unit, kind, from, bounds, work)
    val answer = Vector.newBuilder[Record]
    var count = 0
    var bytes = 0L
    var last = Option.empty[Key]
    var more = true
    var stopped = false
    while (!stopped && count < bounds.records && (count == 0 || work.room)) {
      if (!rows.hasNext) { more = false; stopped = true }
      else {
        val row = rows.next()
        val focus = key(row)
        val size = encode(row).size.toLong
        if (size > bounds.bytes - bytes) {
          if (count == 0) refuse(focus, Refusal.Limit)
          stopped = true
        } else {
          answer += row
          last = Some(focus)
          count += 1
          bytes += size
        }
      }
    }
    val page = Page(answer.result(), Option.when(more)(last).flatten.map(key => Cursor(kind, at.snapshot, CursorPosition.Keyset(key))))
    page.check(kind, after, at.snapshot, bounds)
    page -> work.result
  }

  def fileWindow(unit: ReadUnit, at: ExportWitness.Target, id: FileId, offset: Long, length: Int): Bytes =
    fileWindowMeasured(unit, at, id, offset, length)._1

  def fileWindowMeasured(unit: ReadUnit, at: ExportWitness.Target, id: FileId, offset: Long, length: Int): (Bytes, Work) = {
    check(unit, at)
    val focus = archiveKey(Kind.FileBlock, id.origin, Part.Num(id.file), Part.Num(offset))
    val work = new ReadWork
    val bytes = work.spend(focus) { meter =>
      val file = byFile.getOrElse(id, meter.fail(Refusal.MissingLink))
      meter.require(length <= BlockBytes, Refusal.Limit)
      raw(unit, file.epoch, id.file, file.length, offset, length, meter).toVector
    }
    bytes -> work.result
  }

  private def valueBlockAt(unit: ReadUnit, slot: BlockSlot, offset: Long, meter: Meter): Record.ValueBlock = {
    val semantic = (slot.parent.kind, slot.field, slot.parent.parts) match {
      case (Kind.Revision, ValueField.Envelope, Vector(Part.Id(session), Part.Num(revision))) =>
        val row = byRevision.getOrElse(RevisionId(session, revision.toInt), meter.fail(Refusal.MissingLink))
        envelope(rev(unit, row, meter), meter)
      case (Kind.Message, ValueField.Message, Vector(Part.Archive(origin), Part.Num(position))) =>
        message(unit, byOrigin.getOrElse(origin, meter.fail(Refusal.MissingLink)), position.toInt, meter)._2
      case _ => meter.fail(Refusal.MissingLink)
    }
    meter.require(offset >= 0 && offset < slot.length && offset % BlockBytes == 0 &&
      semantic.bytes.size.toLong == slot.length && Digest.hash(semantic.bytes) == slot.hash, Refusal.InvalidBytes)
    val length = math.min(BlockBytes.toLong, slot.length - offset).toInt
    Record.ValueBlock(slot.parent, slot.field, offset, semantic.bytes.slice(offset.toInt, offset.toInt + length))
  }
  def valueBlock(unit: ReadUnit, at: ExportWitness.Target, parent: Key, field: ValueField, offset: Long): Record.ValueBlock = {
    check(unit, at)
    val meter = new Meter(parent, limits, prepared.placement)
    val slot = byValue.getOrElse(parent -> field, meter.fail(Refusal.MissingLink))
    valueBlockAt(unit, slot, offset, meter)
  }
}
