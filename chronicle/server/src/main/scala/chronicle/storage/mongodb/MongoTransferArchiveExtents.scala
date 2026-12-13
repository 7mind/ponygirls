package chronicle.storage.mongodb

import chronicle.ResumableSha256
import chronicle.storage.files.{ByteFailure, ObjectId, RootBinding, Sha256, WriterGeneration}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.model.Filters
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.{Arrays, UUID}
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoStore, Query, ReadUnit, Stored}
import scala.collection.mutable

/** Dark readback of named, zero-physical-offset extents. Neither a transfer family nor a source of authority. */
private[mongodb] object MongoTransferArchiveExtents {
  import MongoExtentRows.*
  import MongoTransferArchiveNative.{Limits as ReadLimits, Meter, archiveKey, checked, point, revision, source}

  /** The offline caller resolves its archive identity/phase and native head in the SAME snapshot as each call.
    * It vouches for the revision selections and, for local epochs without a portable identity, their origin IDs.
    * A revision binding or a database generation on its own does not authorize an offline read.
    * `files` is the exact file cut of the revision as the caller authorizes it (length and digest of every file,
    * in file order), taken from the archive's own records and not from the native revision row: the binding
    * survives a rewritten descriptor, so a descriptor that differs from this cut is refused before any of its
    * frontiers is used. */
  final case class Witness(archive: Digest, head: Long, root: RootBinding)
  final case class RevisionCut(id: RevisionId, owner: String, binding: UUID, origin: ArchiveOrigin, files: Vector[ValueRef])

  /** Caller-lifetime borrow with a live authority check even when there is no object to read. The caller must
    * hold the root offline against mutation/reclaim; callbacks must use that held root, not reopen a pathname. */
  trait RootBorrow {
    def binding: RootBinding
    def requireUnchanged(): Unit
    def read(id: ObjectId, offset: Long, count: Int): Array[Byte]
  }

  // There is no deployed default. Reuse the archive's BSON/row/plan accounting, and independently cap the
  // length hashed/read in a page (not the size of its FileExtent frames). No partial object is verified.
  final case class Budget(rows: ReadLimits, byteWork: Long) { require(byteWork > 0) }
  final case class Work(rows: Int, bsonBytes: Long, planBytes: Long, physicalBytes: Long)
  final case class Batch(records: Vector[Record.FileExtent], next: Option[Progress], work: Work)

  /** In-process only. In addition to the last key it carries the fixed-size SHA state for the revision cuts
    * (including at most one partial SHA block). No database unit, object row or borrowed root escapes. */
  final class Progress private[MongoTransferArchiveExtents] (val last: Key,
      private[MongoTransferArchiveExtents] val snapshot: Digest,
      private[MongoTransferArchiveExtents] val end: Long,
      private[MongoTransferArchiveExtents] val state: Bytes)

  private final class Locator(val native: FileKey) {
    val cuts = mutable.Map.empty[Long, Digest]
    var end = 0L
  }
  private final case class FileSlot(id: FileId, native: FileKey, cuts: Map[Long, Digest], end: Long, tails: Vector[Tail]) {
    def key: Key = position(id, 0L)
  }
  private def position(id: FileId, offset: Long): Key = archiveKey(Kind.FileExtent, id.origin, Part.Num(id.file), Part.Num(offset))
  private val focus = Key(Kind.FileExtent, Vector.empty)
  private def refuse(code: Refusal): Nothing = throw TransferFailure(code, Some(Kind.FileExtent))
  private def ok(good: Boolean, code: Refusal): Unit = if (!good) refuse(code)
  private def bytesChecked[A](code: Refusal)(body: => A): A = try body catch {
    case _: ByteFailure.Binding => refuse(Refusal.RootAuthority)
    case _: ByteFailure => refuse(code)
  }
  private def rootCheck(borrow: RootBorrow, at: Witness): Unit = bytesChecked(Refusal.RootAuthority) {
    ok(borrow.binding == at.root, Refusal.RootAuthority)
    borrow.requireUnchanged()
  }
  private def guard(r: ReadUnit, expected: Witness, observed: Witness, authority: Option[RootBorrow], meter: Meter): RootBorrow = {
    ok(expected == observed && r.head == expected.head, Refusal.TargetChanged)
    val borrow = authority.getOrElse(refuse(Refusal.RootAuthority))
    rootCheck(borrow, expected)
    val collection = MongoFilePlacement.bindingRows
    val raw = collection.in(r).get("archive").getOrElse(refuse(Refusal.RootAuthority))
    meter.read(ContentRows.size(raw))
    ok(bytesChecked(Refusal.RootAuthority) { RootBinding.decode(Stored(collection.name, raw).bytes("binding")) } == expected.root,
      Refusal.RootAuthority)
    borrow
  }

  private val starts = Doc("start" -> Doc.int(1))
  private def next(r: ReadUnit, c: Collection, own: org.bson.conversions.Bson, after: Option[Long], meter: Meter): Option[BsonDocument] = {
    val filter = after.fold(own)(at => Filters.and(own, Filters.gt("start", at)))
    c.in(r).first(Query(filter).sorted(starts).hinted(c.indexes.head.keys)).map { row =>
      meter.read(ContentRows.size(row)); row
    }
  }
  private def nextObject(r: ReadUnit, t: Tail, after: Option[Long], meter: Meter): Option[BsonDocument] =
    next(r, Objects, Filters.and(Filters.eq("source", t.file.source.toString), Filters.eq("tail", t.id.toString)), after, meter)
  private def fence(r: ReadUnit, at: Witness, t: Tail, generationValue: WriterGeneration, meter: Meter): Unit = {
    val raw = point(r, Generations, generation(t.owner, generationValue), meter)
    bytesChecked(Refusal.InvalidRecord)(used(at.root, raw))
  }

  /** Bounded locator census over the caller's authorized cuts. One source-index seek per tail row plus EOF,
    * including private/deferred work in the scan cost; one (file,start) seek per segment plus EOF. The other
    * reads are points. No object inventory/sort and no unbounded sort by a portable ID in MongoDB. Only the
    * small, priced directory is sorted, since Mongo orders by native source/base, not by transfer FileId. */
  def prepare(store: MongoStore, observe: ReadUnit => Witness, authority: Option[RootBorrow],
      selected: Vector[RevisionCut], budget: Budget): Prepared = store.read { r =>
    val meter = new Meter(focus, budget.rows)
    checked(meter, Refusal.InvalidRecord) {
      val at = observe(r)
      val borrow = guard(r, at, at, authority, meter)
      var planBytes = 0L
      def charge(size: Long): Unit = {
        ok(size <= budget.rows.planBytes - planBytes, Refusal.Limit)
        planBytes += size
      }
      // A conservative per-locator accounting charge, not the JVM heap or a production capacity estimate.
      ok(selected.size.toLong <= budget.rows.planBytes / 192L && selected.size <= budget.rows.unitRows, Refusal.Limit)
      val locators = mutable.Map.empty[FileId, Locator]
      val identities = mutable.Map.empty[ContentEpoch, ArchiveOrigin]
      val origins = mutable.Map.empty[ArchiveOrigin, ContentEpoch]
      val revisions = mutable.Set.empty[RevisionId]
      val sourceIds = mutable.Set.empty[UUID]
      val baseRevisions = mutable.Map.empty[ContentEpoch, (Option[UUID], Digest, Long)]
      val digest = MessageDigest.getInstance("SHA-256")
      digest.update(utf8("chronicle/mongo/archive-extents").toArray)
      digest.update(at.archive.bytes.toArray)
      digest.update(ByteBuffer.allocate(java.lang.Long.BYTES).putLong(at.head).array())
      digest.update(at.root.encode)
      selected.sortBy(cut => MongoTransferArchiveNative.revisionKey(Kind.Revision, cut.id))(using keyOrder).foreach { cut =>
        charge(192)
        ok(revisions.add(cut.id), Refusal.Duplicate)
        val owner = source(r, cut.id.session, meter)
        ok(!owner.tombstone && owner.owner == cut.owner && cut.id.revision > 0 && cut.id.revision <= owner.head, Refusal.MissingLink)
        sourceIds += owner.id
        val native = revision(r, cut.id, meter)
        ok(native.binding == cut.binding, Refusal.TargetChanged)
        ok(native.files.size == cut.files.size && native.files.iterator.zip(cut.files.iterator).forall { (file, authorized) =>
          file.bytes == authorized.length && Digest.parse(file.sha256) == authorized.sha256
        }, Refusal.TargetChanged)
        val epochId = native.extent.epoch
        cut.origin match {
          case ArchiveOrigin.Legacy(id) => ok(id == cut.id && !native.extendable && native.base == native.revision, Refusal.MissingLink)
          case ArchiveOrigin.Epoch(id) =>
            ok(native.extendable && native.files.size == 1, Refusal.MissingLink)
            val (portable, path, length) = baseRevisions.getOrElseUpdate(epochId, {
              val base = if (native.base == native.revision) native else revision(r, RevisionId(native.source, native.base), meter)
              ok(base.extendable && base.base == native.base && base.files.size == 1, Refusal.MissingLink)
              (base.epochIdentity, Digest.hash(utf8(base.files.head.path)), base.files.head.bytes)
            })
            ok(portable.forall(_ == id) && path == Digest.hash(utf8(native.files.head.path)) && length <= native.files.head.bytes,
              Refusal.MissingLink)
        }
        ok(identities.getOrElseUpdate(epochId, cut.origin) == cut.origin && origins.getOrElseUpdate(cut.origin, epochId) == epochId,
          Refusal.Duplicate)
        digest.update(utf8(s"${cut.id.session}/${cut.id.revision}/${cut.binding};").toArray)
        native.files.iterator.zipWithIndex.foreach { (file, index) =>
          charge(192)
          val id = FileId(cut.origin, index)
          val key = MongoExtentRows.file(MongoFilePlacement.view(epochId, index, file.bytes))
          val locator = locators.getOrElseUpdate(id, new Locator(key))
          val sha = Digest.parse(file.sha256)
          ok(locator.native == key && file.bytes >= locator.end && locator.cuts.getOrElseUpdate(file.bytes, sha) == sha,
            Refusal.InvalidBytes)
          locator.end = file.bytes
          digest.update(encode(Record.File(id, ValueRef(file.bytes, sha))).toArray)
        }
      }
      val wanted = locators.valuesIterator.map(_.native).toSet
      val tails = mutable.Map.empty[FileKey, mutable.ArrayBuffer[Tail]]
      sourceIds.toVector.sortBy(_.toString).foreach { sourceId =>
        var after = Option.empty[String]
        var done = false
        while (!done) sourcePage(r, Tails, sourceId, after, 1).headOption match {
          case None => done = true
          case Some(raw) =>
            meter.read(ContentRows.size(raw))
            val t = bytesChecked(Refusal.InvalidRecord)(tail(at.root, raw))
            ok(t.file.source == sourceId, Refusal.MissingLink)
            if (t.state == TailState.Published && wanted(t.file)) {
              charge(256)
              tails.getOrElseUpdate(t.file, mutable.ArrayBuffer.empty) += t
            }
            after = Some(t.id.toString)
        }
      }
      val order = locators.iterator.toVector.sortBy((id, _) => position(id, 0L))(using keyOrder).map { (id, locator) =>
        val native = locator.native
        val cuts = locator.cuts
        val epochRow = point(r, Epochs, native.key, meter)
        val e = bytesChecked(Refusal.InvalidRecord)(epoch(at.root, epochRow))
        ok(e.file == native && e.published, Refusal.MissingLink)
        ok(!e.retired, Refusal.RetiredFileRange)
        val end = locator.end
        val owned = tails.getOrElse(native, mutable.ArrayBuffer.empty).toVector
        ok(owned.nonEmpty && end <= e.end, Refusal.InvalidDensity)
        val nonempty = owned.filter(t => t.end > t.base).sortBy(_.base)
        val ends = nonempty.iterator.map(_.end).toSet + 0L
        ok(cuts.keysIterator.forall(ends), Refusal.InvalidDensity)
        val empty = Digest.hash(Vector.empty)
        if (cuts.contains(0L)) {
          ok(cuts(0L) == empty, Refusal.InvalidBytes)
          ok(owned.exists(t => t.base == 0L && t.end == 0L), Refusal.MissingLink)
        }
        owned.foreach { t =>
          ok(t.clean == t.base && t.end <= e.end && ends(t.base), Refusal.InvalidDensity)
          // Tail, segment and object rows name each other and share one writer token for every file of an ingest,
          // so none of them proves which file a tail belongs to. The owner's slot was written by the reservation
          // of this very file and still selects the tail it published: a tail moved to another ordinal is not it.
          ok(bytesChecked(Refusal.InvalidRecord)(pointer(at.root, t.owner, point(r, Slots, slot(t.owner), meter))) == t.id,
            Refusal.MissingLink)
          fence(r, at, t, t.generation, meter)
          if (t.end == t.base && t.end <= end) ok(nextObject(r, t, None, meter).isEmpty, Refusal.InvalidDensity)
        }
        val prefix = Filters.eq("file", native.key)
        var prior = Option.empty[Long]
        var frontier = 0L
        nonempty.foreach { t =>
          val raw = next(r, Segments, prefix, prior, meter).getOrElse(refuse(Refusal.MissingLink))
          val segment = bytesChecked(Refusal.InvalidRecord)(MongoExtentRows.segment(at.root, native, raw))
          ok(segment.start == frontier && segment.start == t.base && segment.end == t.end && segment.tail == t.id, Refusal.InvalidDensity)
          prior = Some(segment.start)
          frontier = segment.end
        }
        ok(frontier == e.end && next(r, Segments, prefix, prior, meter).isEmpty, Refusal.InvalidDensity)
        FileSlot(id, native, cuts.toMap, end, nonempty.takeWhile(_.end <= end))
      }
      rootCheck(borrow, at)
      new Prepared(at, Digest(digest.digest().toVector), order, budget, Work(meter.rows, meter.nativeBytes, planBytes, 0L))
    }
  }

  final class Prepared private[MongoTransferArchiveExtents] (at: Witness, snapshot: Digest,
      files: Vector[FileSlot], budget: Budget, val census: Work) {
    // Empty files were checked in the census; they contribute no key, not even a synthetic extent.
    private val emitting = files.filter(_.end > 0L)
    private def find[A](rows: Vector[A])(before: A => Boolean): Int = {
      var lo = 0
      var hi = rows.size
      while (lo < hi) {
        val mid = lo + (hi - lo) / 2
        if (before(rows(mid))) lo = mid + 1 else hi = mid
      }
      lo
    }

    def page(store: MongoStore, observe: ReadUnit => Witness, authority: Option[RootBorrow],
        after: Option[Progress], bounds: Bounds): Batch = store.read { r =>
      val meter = new Meter(focus, budget.rows)
      checked(meter, Refusal.InvalidRecord) {
        val borrow = guard(r, at, observe(r), authority, meter)
        var fileIndex = 0
        var start = 0L
        var previous = Option.empty[Long]
        var sha = ResumableSha256()
        after.foreach { p =>
          ok(p.snapshot == snapshot, Refusal.InvalidCursor)
          val (id, offset) = p.last.parts match {
            case Vector(Part.Archive(origin), Part.Num(file), Part.Num(offset)) => FileId(origin, file.toInt) -> offset
            case _ => refuse(Refusal.InvalidCursor)
          }
          fileIndex = find(emitting)(s => keyOrder.lt(s.key, position(id, 0L)))
          val slot = emitting.lift(fileIndex).filter(_.id == id).getOrElse(refuse(Refusal.InvalidCursor))
          ok(offset >= 0L && offset < p.end && p.end <= slot.end, Refusal.InvalidCursor)
          if (p.end == slot.end) fileIndex += 1
          else {
            start = p.end
            previous = Some(offset)
            sha = ResumableSha256.resume(p.state.toArray)
          }
        }
        val out = Vector.newBuilder[Record.FileExtent]
        var count = 0
        var physical = 0L
        var remaining = bounds.bytes
        var progress = after
        var stopped = false
        while (!stopped && count < bounds.records && fileIndex < emitting.size) {
          val slot = emitting(fileIndex)
          val t = slot.tails.lift(find(slot.tails)(_.end <= start)).getOrElse(refuse(Refusal.InvalidDensity))
          val raw = nextObject(r, t, previous.filter(_ >= t.base), meter).getOrElse(refuse(Refusal.InvalidDensity))
          val o = bytesChecked(Refusal.InvalidRecord)(obj(at.root, raw))
          // The native codec predates slices and ignores fields it does not recognize. Do not silently
          // rebind a row from an extended representation (e.g. with a physical offset) to offset zero.
          ok(raw.keySet() == obj(at.root, o).keySet(), Refusal.Placement)
          ok(o.source == slot.native.source && o.tail == t.id && o.state == ObjectState.Named &&
            (o.generation != t.generation || o.id.shard == t.shard), Refusal.MissingLink)
          ok(o.start == start && o.end <= t.end, Refusal.InvalidDensity)
          val e = o.extent
          val record: Record.FileExtent =
            Record.FileExtent(slot.id, e.offset, e.objectId, e.objectOffset, e.length, Digest.parse(o.sha256.hex), at.root)
          val frame = encode(record).size.toLong
          ok(frame <= bounds.bytes && o.length <= budget.byteWork, Refusal.Limit)
          if (frame > remaining || o.length > budget.byteWork - physical) stopped = true
          else {
            fence(r, at, t, o.generation, meter)
            verify(borrow, o, sha)
            slot.cuts.get(o.end).foreach(expected => ok(Digest(sha.digest.toVector) == expected, Refusal.InvalidBytes))
            if (o.end == t.end) ok(nextObject(r, t, Some(o.start), meter).isEmpty, Refusal.InvalidDensity)
            val last = key(record)
            ok(progress.forall(p => keyOrder.lt(p.last, last)), Refusal.InvalidCursor)
            progress = Some(new Progress(last, snapshot, o.end, sha.state.toVector))
            out += record
            count += 1
            remaining -= frame
            physical += o.length
            previous = Some(o.start)
            start = o.end
            if (start == slot.end) { fileIndex += 1; start = 0L; previous = None; sha = ResumableSha256() }
          }
        }
        rootCheck(borrow, at)
        Batch(out.result(), progress.filter(_ => fileIndex < emitting.size), Work(meter.rows, meter.nativeBytes, 0L, physical))
      }
    }

    private def verify(borrow: RootBorrow, o: Held, fileHash: ResumableSha256): Unit = bytesChecked(Refusal.InvalidBytes) {
      val blockHash = MessageDigest.getInstance("SHA-256")
      val whole = MessageDigest.getInstance("SHA-256")
      var offset = 0L
      var proof = 0
      while (offset < o.length) {
        rootCheck(borrow, at)
        val size = math.min(ProofBlockBytes.toLong, o.length - offset).toInt
        val got = borrow.read(o.id, offset, size)
        ok(got.length == size, Refusal.InvalidBytes)
        val hash = blockHash.digest(got)
        ok(Arrays.equals(hash, 0, Sha256.Size, o.proof, proof, proof + Sha256.Size), Refusal.InvalidBytes)
        whole.update(got)
        fileHash.update(got)
        proof += Sha256.Size
        offset += size
      }
      ok(Sha256.fromBytes(whole.digest()) == o.sha256, Refusal.InvalidBytes)
    }
  }
}
