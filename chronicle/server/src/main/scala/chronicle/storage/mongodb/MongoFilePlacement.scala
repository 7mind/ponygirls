package chronicle.storage.mongodb

import chronicle.{DomainError, StorageFailure, StorageFailureClass}
import chronicle.storage.files.{Candidate as _, *}
import java.util.UUID
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored, WriteUnit}
import ponygirls.retrieval.mongodb.MongoRetrieval
import MongoExtentRows.*

private[mongodb] sealed trait MongoFilePlacement {
  def read(r: ReadUnit, epoch: ContentEpoch, file: Int, end: Long, from: Long, until: Long)(each: (Array[Byte], Int, Int) => Unit): Unit
  def window(r: ReadUnit, epoch: ContentEpoch, file: Int, end: Long, from: Long, until: Long): Array[Byte] = {
    val out = new Array[Byte](Math.toIntExact(until - from))
    var at = 0
    read(r, epoch, file, end, from, until) { (block, start, count) =>
      System.arraycopy(block, start, out, at, count)
      at += count
    }
    if (at != out.length) throw DomainError("internal", "incomplete Mongo raw file range")
    out
  }
}

private[mongodb] object MongoFilePlacement {
  final case class NativeWrite(install: (Long, Array[Byte]) => Unit, release: () => Unit)
  case object Native extends MongoFilePlacement with ExtentPlacement[ReadUnit, NativeWrite] {
    type Prepared = Array[Byte]
    type Extent = String
    def prepare(token: WriterToken, blocks: BoundedBlocks): Prepared = {
      val made = blocks.blocks.flatten.toArray
      if (made.length.toLong != blocks.length || blocks.expectedSha256.exists(_.hex != Sha256.fromBytes(java.security.MessageDigest.getInstance("SHA-256").digest(made)).hex))
        invalid("inconsistent native Mongo byte preparation")
      made
    }
    def name(w: NativeWrite, owner: ExtentOwner, logicalOffset: Long, prepared: Prepared): Unit = w.install(logicalOffset, prepared)
    def retire(w: NativeWrite, owner: ExtentOwner): Unit = w.release()
    def window(r: ReadUnit, extent: Extent, from: Long, until: Long): Array[Byte] = MongoFileBytes.archive.window(r, extent, from, until)
    override def window(r: ReadUnit, epoch: ContentEpoch, file: Int, end: Long, from: Long, until: Long): Array[Byte] =
      window(r, MongoFileBytes.raw(epoch, file), from, until)
    def read(r: ReadUnit, epoch: ContentEpoch, file: Int, end: Long, from: Long, until: Long)(each: (Array[Byte], Int, Int) => Unit): Unit =
      MongoFileBytes.archive.read(r, MongoFileBytes.raw(epoch, file), from, until)(each)
    private def staged(codec: FileBytes, key: String, owner: ExtentOwner, at: Long, data: Array[Byte], stride: Int): Iterator[Written] = {
      var writes = Iterator.empty[Written]
      name(NativeWrite((offset, bytes) => writes = codec.writes(key, offset, bytes, stride), () => ()), owner, at, data)
      writes
    }
    def writes(epoch: ContentEpoch, file: Int, at: Long, data: Array[Byte], stride: Int): Iterator[Written] =
      staged(MongoFileBytes.archive, MongoFileBytes.raw(epoch, file), ExtentOwner(identity(epoch, OwnerScope.Epoch, epochId(epoch)), file), at, data, stride)
    def partWrites(upload: UUID, ordinal: Int, writer: UUID, data: Array[Byte], stride: Int): Iterator[Written] =
      staged(UploadRows.bytes, UploadRows.blob(upload, ordinal, writer), ExtentOwner(OwnerIdentity(upload, OwnerScope.Attempt, writer), ordinal), 0L, data, stride)
    def partWindow(r: ReadUnit, upload: UUID, ordinal: Int, marker: UploadRows.Part): Array[Byte] =
      UploadRows.bytes.window(r, UploadRows.blob(upload, ordinal, marker.writer), 0L, marker.bytes.toLong)
    def delete[A](identity: OwnerIdentity)(work: => A): A = {
      var answer = Option.empty[A]
      retire(NativeWrite((_, _) => (), () => answer = Some(work)), ExtentOwner(identity, 0))
      answer.getOrElse(invalid("native file removal did not run"))
    }
  }

  // The key of a Mongo epoch is (source, positive revision base). UUID's low word preserves that Int injectively
  // within the source; it is not an object ID or a namespace shared between sources.
  def epochId(epoch: ContentEpoch): UUID = {
    if (epoch.base < 1) invalid("invalid Mongo file epoch base")
    new UUID(0L, epoch.base.toLong)
  }
  def view(epoch: ContentEpoch, file: Int, end: Long): LogicalView = LogicalView(epoch.source, epochId(epoch), file, end)
  def identity(epoch: ContentEpoch, scope: OwnerScope, id: UUID): OwnerIdentity = OwnerIdentity(epoch.source, scope, id)
  def token(owner: OwnerIdentity, generation: UUID): WriterToken =
    WriterToken(owner, WriterGeneration(generation), Shard((generation.getMostSignificantBits >>> 56).toInt))
  def fresh(owner: OwnerIdentity): WriterToken = token(owner, UUID.randomUUID())
  private val Window = ImmutableBytes.MaxReadBytes
  private val Page = 128
  val bindingRows = Collection("ch_extent_binding", Vector.empty)
  private val BindingKey = "archive"
  def bindingRow(root: RootBinding): org.bson.BsonDocument = Doc("_id" -> Doc.text(BindingKey), "binding" -> Doc.bytes(root.encode))
  private def bound(r: ReadUnit): RootBinding = RootBinding.decode(Stored(bindingRows.name, bindingRows.in(r).get(BindingKey)
    .getOrElse(throw ByteFailure.Binding("Mongo file archive has no binding"))).bytes("binding"))

  def binding(unit: ReadUnit): Option[RootBinding] = bindingRows.in(unit).get(BindingKey)
    .map(row => RootBinding.decode(Stored(bindingRows.name, row).bytes("binding")))

  def rootOf(placement: MongoFilePlacement): Option[RootBinding] = placement match {
    case Native => None
    case external: External => Some(external.root)
  }

  private lazy val NativeBytes = Vector(RawStrides.collection, UploadRows.bytes.collection)
  private lazy val ExistingArchive = ContentPorts.collections ++ UploadRows.collections ++ PublicationPorts.collections ++
    JobPorts.collections ++ MongoExternalFileRows.collections ++ Vector(MutationReceipts.collection, PurgedSources.queue,
      MongoPiecesJournalDocs.collection, MongoPiecesSweepNotices.collection)
  private def populated(unit: ReadUnit, collections: Vector[Collection]): Boolean =
    collections.exists(_.in(unit).first(Query.all.projected(ContentRows.only("_id"))).nonEmpty)

  def invalidSelection(): Nothing =
    throw DomainError("file-placement", "the selected MongoDB file placement does not match the archive")

  def requireSelection(valid: Boolean): Unit = if (!valid) invalidSelection()

  def requirePlacement(unit: ReadUnit, root: Option[RootBinding]): Unit = root match {
    case None => requireSelection(!populated(unit, MongoExternalFileRows.collections))
    case Some(expected) =>
      requireSelection(binding(unit).contains(expected))
      requireSelection(!populated(unit, NativeBytes :+ MongoTransferJournal.control))
  }

  /** An IMPORTED archive whose bytes lie in the directory the transfer inherited: the binding row is the selection's, and no
    * database-placed bytes were left beside it. The transfer's own control, which an ordinary placement refuses, is the evidence
    * of the import here, and is judged by the caller (`MongoImportedStoreEvidence`), not by this check. A pure read. */
  def requireImported(unit: ReadUnit, root: RootBinding): Unit = {
    requireSelection(binding(unit).contains(root))
    requireSelection(!populated(unit, NativeBytes))
  }

  def requireFreshDisk(unit: ReadUnit, reserved: Boolean): Unit = {
    val archive = if (reserved) ExistingArchive.filterNot(_ == bindingRows) else ExistingArchive
    requireSelection(!populated(unit, archive :+ MongoTransferJournal.control) && !MongoRetrieval.hasData(unit))
  }

  def boundary[A](work: => A): A = try work catch {
    case busy: ByteFailure.Busy => throw StorageFailure(StorageFailureClass.ConflictWithWriter, Some(Ingest.OwnerState), busy)
    case broken: ByteFailure.Invalid => throw DomainError("internal", broken.getMessage)
    case missing: ByteFailure.Missing => throw DomainError("internal", missing.getMessage)
    case short: ByteFailure.Short => throw DomainError("internal", short.getMessage)
    case failed: ByteFailure => throw StorageFailure(StorageFailureClass.Fault, Some("file-bytes"), failed)
  }

  final class External(val root: RootBinding, bytes: ImmutableBytes, limits: Limits) extends MongoFilePlacement {
    val budget: Budget = Budget(limits.unit, limits.content.unitBytes)
    // Each caller joins its archive authority (permission, receipt/ordinal, source, lease or tombstone) in this
    // exact writer before issuing the placement decision. G3a separately rechecks the owner and generation fence.
    private val authorized = new ThreadLocal[WriteUnit]
    val extent = new MongoExtentPlacement(root, bytes, budget, Page, Window, bound,
      (r, _) => if (authorized.get() ne r) invalid("extent decision without joined archive authority"))
    def joined[A](w: WriteUnit, cost: Cost)(work: => A): A = boundary {
      if (authorized.get() != null) invalid("nested Mongo file naming")
      authorized.set(w)
      try extent.joined(w, cost)(work) finally authorized.remove()
    }
    def selected(r: ReadUnit, owner: ExtentOwner): Option[Tail] = {
      if (bound(r) != root) throw ByteFailure.Binding("Mongo file archive binding changed")
      Slots.in(r).get(slot(owner)).map { raw =>
        val id = pointer(root, owner, raw)
        val found = Tails.in(r).get(id.toString).map(tail(root, _)).getOrElse(invalid("missing selected extent tail"))
        if (found.id != id || found.owner != owner) invalid("foreign extent tail")
        found
      }
    }
    def privateWindow(r: ReadUnit, held: Tail, from: Long, until: Long): Array[Byte] = boundary {
      val writer = WriterToken(held.owner.identity, held.generation, held.shard)
      extent.window(r, MongoExtentPlacement.View.Private(held.owner, writer, held.id, held.end), from, until)
    }
    def read(r: ReadUnit, epoch: ContentEpoch, file: Int, end: Long, from: Long, until: Long)(each: (Array[Byte], Int, Int) => Unit): Unit = boundary {
      val selected = MongoExtentPlacement.View.Committed(view(epoch, file, end))
      if (from == until) extent.window(r, selected, from, until)
      var at = from
      while (at < until) {
        val next = at + math.min(Window.toLong, until - at)
        val out = extent.window(r, selected, at, next)
        each(out, 0, out.length)
        at = next
      }
    }
    def blocks(bytes: Array[Byte], from: Int, until: Int): BoundedBlocks = BoundedBlocks(until.toLong - from, None,
      Iterator.iterate(from)(at => at + math.min(ImmutableBytes.MaxBlockBytes, until - at)).takeWhile(_ < until)
        .map(at => java.util.Arrays.copyOfRange(bytes, at, at + math.min(ImmutableBytes.MaxBlockBytes, until - at))))

    /** The companion carries precisely the native naming plan's documents, entries and revision BSON, plus any
      * companion rows encoded by this path. Opaque native job BSON and deletes are not counted as inserted BSON;
      * the store runtime still enforces its bounds. For F files with D named objects and P nonempty deltas, the
      * extent switch adds 2F+P+2D document writes and 8F+2P+6D index entries (old and new replacement entries).
      * If already named (upload), D is zero at publication, independent of part count. With one new object
      * per nonempty file and no pre-existing companion work, a first ingest writes 5 + 5F documents (four
      * archive writes and release of its lease). The production bound 5 + 5F <= 25,000 admits 4,999 such
      * files; other companion costs can lower the bound. */
    def publicationCost(naming: Naming, companion: Cost): Cost = Cost(naming.documents, naming.indexEntries, naming.bytes) + companion

    private def bsonSize(row: org.bson.BsonDocument): Long = {
      val size = new org.bson.RawBsonDocument(row, new org.bson.codecs.BsonDocumentCodec()).getByteBuffer.remaining()
      if (size > ponygirls.mongodb.MongoStore.DocumentBytes)
        throw StorageFailure(StorageFailureClass.UnitTooLarge, Some(UnitBounds.State), new IllegalArgumentException("file companion BSON document is too large"))
      size.toLong
    }
    def insertCost(c: Collection, row: org.bson.BsonDocument): Cost = Cost(1L, c.entries.toLong, bsonSize(row))
    def replaceCost(c: Collection, previous: org.bson.BsonDocument, next: org.bson.BsonDocument): Cost =
      Cost(1L, 2L * c.entries, bsonSize(previous) + bsonSize(next))
    def deleteCost(c: Collection): Cost = Cost(1L, c.entries.toLong, 0L)

    private val placeholderId = ObjectId(0L, 0L)
    // These identities are used only to size BSON. G3a allocates the real tail ID inside its reserve unit.
    def plannedTail(owner: ExtentOwner, token: WriterToken, prefix: LogicalView): Tail =
      Tail(new UUID(0L, 0L), owner, prefix.epoch, prefix.committedEnd, prefix.committedEnd, prefix.committedEnd,
        token.generation, token.shard, TailState.Private)
    private val placeholderHash = Sha256("0" * (2 * Sha256.Size))
    /** Shape of the actual changes, including proof width. Object ID, hash, and UUID values have fixed widths. */
    def plannedName(held: Tail, size: Long): Cost = {
      val proof = new Array[Byte](Math.toIntExact(((size - 1) / ProofBlockBytes + 1) * Sha256.Size))
      val row = obj(root, Held(placeholderId, held.file.source, held.id, held.end, size, placeholderHash, proof, held.generation, ObjectState.Named, None))
      insertCost(Objects, row) + replaceCost(Tails, tail(root, held), tail(root, held.copy(end = checkedEnd(held.end, size))))
    }
    private def currentEpoch(r: ReadUnit, key: FileKey): Option[Epoch] = Epochs.in(r).get(key.key).map { raw =>
      val current = epoch(root, raw)
      if (current.file != key) invalid("wrong epoch before publication")
      current
    }
    def plannedInitialPublish(r: ReadUnit, held: Tail): Cost = {
      val before = currentEpoch(r, held.file).getOrElse {
        if (held.base != 0L) invalid("missing extent prefix before publication")
        Epoch(held.file, 0L, published = false, retired = false)
      }
      plannedPublish(held, before)
    }
    def plannedPublish(r: ReadUnit, held: Tail): Cost =
      plannedPublish(held, currentEpoch(r, held.file).getOrElse(invalid("missing epoch before publication")))
    private def plannedPublish(held: Tail, current: Epoch): Cost = {
      val segmentCost = if (held.end == held.base) Cost.empty else insertCost(Segments, segment(root, Segment(held.file, held.base, held.end, held.id)))
      segmentCost + replaceCost(Tails, tail(root, held), tail(root, held.copy(state = TailState.Published))) +
        replaceCost(Epochs, epoch(root, current), epoch(root, current.copy(end = held.end, published = true)))
    }
  }
}
