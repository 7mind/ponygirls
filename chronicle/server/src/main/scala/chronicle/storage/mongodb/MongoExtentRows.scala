package chronicle.storage.mongodb

import chronicle.{StorageFailure, StorageFailureClass}
import chronicle.storage.files.*
import com.mongodb.client.model.Filters
import java.io.{ByteArrayOutputStream, DataOutputStream}
import java.security.MessageDigest
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, Index, MongoFailure, MongoStore, Query, ReadUnit, Stored, WriteUnit}
import scala.collection.mutable

private[mongodb] object MongoExtentRows {
  val Slots = Collection("ch_extent_slots", Vector.empty)
  val Generations = Collection("ch_extent_generations", Vector.empty)
  private val bySource = Doc("source" -> Doc.int(1), "_id" -> Doc.int(1))
  val Tails = Collection("ch_extent_tails", Vector(Index("source_tails", bySource, unique = false)))
  val Epochs = Collection("ch_extent_epochs", Vector(Index("source_epochs", bySource, unique = false)))
  private val byFileStart = Doc("file" -> Doc.int(1), "start" -> Doc.int(1))
  val Segments = Collection("ch_extent_segments", Vector(Index("file_start", byFileStart, unique = true)))
  private val byTailStart = Doc("source" -> Doc.int(1), "tail" -> Doc.int(1), "start" -> Doc.int(1))
  val Objects = Collection("ch_extent_objects", Vector(Index("tail_start", byTailStart, unique = true)))
  val collections: Vector[Collection] = Vector(Slots, Generations, Tails, Epochs, Segments, Objects)

  final case class FileKey(source: UUID, epoch: UUID, file: Int) {
    if (file < 0) throw ByteFailure.Invalid("negative extent file index")
    def key: String = s"$source/$epoch/$file"
    def view(end: Long): LogicalView = LogicalView(source, epoch, file, end)
  }
  def file(view: LogicalView): FileKey = FileKey(view.source, view.epoch, view.fileIndex)
  def slot(owner: ExtentOwner): String = {
    if (owner.fileIndex < 0 || owner.identity.scope == OwnerScope.Epoch) throw ByteFailure.Invalid("invalid tail owner")
    s"${owner.identity.source}/${owner.identity.scope}/${owner.identity.scopeId}/${owner.fileIndex}"
  }
  def generation(owner: ExtentOwner, value: WriterGeneration): String = s"${slot(owner)}/${value.value}"

  enum TailState { case Private, Published, Retired }
  enum ObjectState { case Named, Claimed, Erased }
  final case class Tail(id: UUID, owner: ExtentOwner, epoch: UUID, base: Long, end: Long, clean: Long,
      generation: WriterGeneration, shard: Shard, state: TailState) {
    def file: FileKey = FileKey(owner.identity.source, epoch, owner.fileIndex)
  }
  final case class Epoch(file: FileKey, end: Long, published: Boolean, retired: Boolean)
  final case class Segment(file: FileKey, start: Long, end: Long, tail: UUID)
  final case class Held(id: ObjectId, source: UUID, tail: UUID, start: Long, length: Long, sha256: Sha256,
      proof: Array[Byte], generation: WriterGeneration, state: ObjectState, claim: Option[UUID]) {
    def end: Long = checkedEnd(start, length)
    def extent: FileExtent = FileExtent(start, length, id, 0L)
  }

  def invalid(detail: String): Nothing = throw ByteFailure.Invalid(detail)

  // Snapshot readers can outlive an erase. Authenticating the blocks that contain their window avoids both
  // trusting a newly installed file under the old ID and rereading/hashing the entire old object for a late seek.
  val ProofBlockBytes = 1024 * 1024
  private def proofBytes(length: Long): Int = {
    if (length <= 0 || length > ImmutableBytes.MaxObjectBytes) invalid("invalid extent object length")
    (((length - 1) / ProofBlockBytes + 1) * Sha256.Size).toInt
  }
  final class ObjectProof(length: Long) {
    private val hashes = new Array[Byte](proofBytes(length))
    private val digest = MessageDigest.getInstance("SHA-256")
    private var consumed = 0L
    private var nextHash = 0
    def block(input: Array[Byte]): Array[Byte] = {
      if (input.isEmpty || input.length > ImmutableBytes.MaxBlockBytes || input.length > length - consumed)
        invalid("invalid extent byte block")
      var offset = 0
      while (offset < input.length) {
        val step = math.min(input.length - offset, ProofBlockBytes - (consumed % ProofBlockBytes).toInt)
        digest.update(input, offset, step)
        offset += step
        consumed += step
        if (consumed == length || consumed % ProofBlockBytes == 0) {
          digest.digest(hashes, nextHash, Sha256.Size)
          nextHash += Sha256.Size
        }
      }
      input
    }
    def result(): Array[Byte] = {
      if (consumed != length || nextHash != hashes.length) invalid("incomplete extent object proof")
      hashes
    }
  }
  def checkedEnd(start: Long, length: Long): Long = {
    if (start < 0 || length < 0 || start > Long.MaxValue - length) invalid("invalid extent range")
    start + length
  }
  private def uuid(row: Stored, field: String, value: String): UUID = {
    def malformed: Nothing = throw MongoFailure.stored(row.collection, field)
    val id = try UUID.fromString(value) catch { case _: IllegalArgumentException => malformed }
    if (id.toString != value) malformed
    id
  }
  private def uuid(row: Stored, field: String): UUID = uuid(row, field, row.text(field))
  private def enumValue[A](row: Stored, field: String, choices: Array[A]): A =
    choices.find(_.toString == row.text(field)).getOrElse(throw MongoFailure.stored(row.collection, field))
  private def same[A](left: A, right: A, detail: String): Unit = if (left != right) invalid(detail)
  private def row(collection: Collection, root: RootBinding, raw: BsonDocument): Stored = {
    val stored = Stored(collection.name, raw)
    if (RootBinding.decode(stored.bytes("root")) != root) throw ByteFailure.Binding("extent belongs to another byte root")
    stored
  }
  private def doc(root: RootBinding, id: String, fields: (String, org.bson.BsonValue)*): BsonDocument =
    Doc((Seq("_id" -> Doc.text(id), "root" -> Doc.bytes(root.encode)) ++ fields)*)

  def pointer(root: RootBinding, owner: ExtentOwner, id: UUID): BsonDocument = doc(root, slot(owner), "tail" -> Doc.text(id.toString))
  def pointer(root: RootBinding, owner: ExtentOwner, raw: BsonDocument): UUID = {
    val stored = row(Slots, root, raw)
    same(stored.id, slot(owner), "wrong extent slot")
    uuid(stored, "tail")
  }
  def used(root: RootBinding, owner: ExtentOwner, value: WriterGeneration): BsonDocument = doc(root, generation(owner, value))
  def used(root: RootBinding, raw: BsonDocument): Unit = { row(Generations, root, raw); () }

  def tail(root: RootBinding, value: Tail): BsonDocument = doc(root, value.id.toString,
    "source" -> Doc.text(value.owner.identity.source.toString), "scope" -> Doc.text(value.owner.identity.scope.toString),
    "owner" -> Doc.text(value.owner.identity.scopeId.toString), "file" -> Doc.int(value.owner.fileIndex),
    "epoch" -> Doc.text(value.epoch.toString), "base" -> Doc.long(value.base), "end" -> Doc.long(value.end),
    "clean" -> Doc.long(value.clean), "generation" -> Doc.text(value.generation.value.toString), "shard" -> Doc.int(value.shard.value),
    "state" -> Doc.text(value.state.toString))
  def tail(root: RootBinding, raw: BsonDocument): Tail = {
    val s = row(Tails, root, raw)
    val owner = ExtentOwner(OwnerIdentity(uuid(s, "source"), enumValue(s, "scope", OwnerScope.values), uuid(s, "owner")), s.int("file"))
    slot(owner)
    val value = Tail(uuid(s, "_id"), owner, uuid(s, "epoch"), s.long("base"), s.long("end"), s.long("clean"),
      WriterGeneration(uuid(s, "generation")), Shard(s.int("shard")), enumValue(s, "state", TailState.values))
    if (value.base < 0 || value.clean < value.base || value.end < value.clean) invalid("invalid tail frontiers")
    value
  }

  def epoch(root: RootBinding, value: Epoch): BsonDocument = doc(root, value.file.key,
    "source" -> Doc.text(value.file.source.toString), "epoch" -> Doc.text(value.file.epoch.toString), "file" -> Doc.int(value.file.file),
    "end" -> Doc.long(value.end), "published" -> Doc.flag(value.published), "retired" -> Doc.flag(value.retired))
  def epoch(root: RootBinding, raw: BsonDocument): Epoch = {
    val s = row(Epochs, root, raw)
    val value = Epoch(FileKey(uuid(s, "source"), uuid(s, "epoch"), s.int("file")), s.long("end"), s.flag("published"), s.flag("retired"))
    same(value.file.key, s.id, "invalid extent epoch key")
    if (value.end < 0 || (!value.published && value.end != 0)) invalid("invalid committed frontier")
    value
  }

  def segmentKey(file: FileKey, at: Long): String = s"${file.key}/$at"
  def segment(root: RootBinding, value: Segment): BsonDocument = doc(root, segmentKey(value.file, value.start),
    "file" -> Doc.text(value.file.key), "start" -> Doc.long(value.start), "end" -> Doc.long(value.end), "tail" -> Doc.text(value.tail.toString))
  def segment(root: RootBinding, file: FileKey, raw: BsonDocument): Segment = {
    val s = row(Segments, root, raw)
    val value = Segment(file, s.long("start"), s.long("end"), uuid(s, "tail"))
    same(s.text("file"), file.key, "wrong extent segment file")
    same(s.id, segmentKey(file, value.start), "invalid segment key")
    if (value.start < 0 || value.end <= value.start) invalid("invalid committed segment range")
    value
  }

  /** The seal of an object row: SHA-256 over the byte root, the object it names, its tail and source, its start and
    * length and its proof, each field length-prefixed under a domain tag. It is computed whenever the row is
    * written, inside the unit that names (or rewrites) the object, from the fields written, and verified by
    * every reader of the row before a field of it is used. The row's state and claim are outside the seal: they
    * change in the claim and acknowledgement units, which reseal the row they rewrite.
    *
    * It detects a row whose position (tail, start, length, object) or proof was altered without its seal, and a
    * row copied or moved to another tail, start, object or root: a seek then refuses with
    * `ByteFailure.Invalid`, however consistent the remaining rows look. Each row is judged alone, so the cost is
    * the hash of the row's own fields (the proof is at most `MaxObjectBytes / ProofBlockBytes` hashes) and the
    * 32 bytes of the seal; nothing is read beyond the rows a seek reads anyway.
    *
    * What no read can detect: a store rewritten consistently, seals included (the seal is an unkeyed digest, not
    * authority); rows whose absence is not seen. Absent rows are not trusted: a gap, a missing anchor or a
    * predecessor that does not end where the anchor starts still refuses, and sealed rows of one tail cannot
    * overlap because naming appends at the tail's end. A state or claim rolled back with the row otherwise intact
    * is a different fault, checked against the tail's frontiers and the claim's ticket, not by this seal. */
  def seal(root: RootBinding, objectId: Array[Byte], source: String, tail: String, start: Long, length: Long,
      proof: Array[Byte]): Array[Byte] = {
    val out = new ByteArrayOutputStream
    val data = new DataOutputStream(out)
    def field(bytes: Array[Byte]): Unit = { data.writeInt(bytes.length); data.write(bytes) }
    field("chronicle/extent-row/1".getBytes(java.nio.charset.StandardCharsets.UTF_8))
    field(root.encode)
    field(objectId)
    field(source.getBytes(java.nio.charset.StandardCharsets.UTF_8))
    field(tail.getBytes(java.nio.charset.StandardCharsets.UTF_8))
    data.writeLong(start)
    data.writeLong(length)
    field(proof)
    data.flush()
    MessageDigest.getInstance("SHA-256").digest(out.toByteArray)
  }
  private def sealOf(root: RootBinding, s: Stored): Array[Byte] =
    seal(root, s.bytes("object"), s.text("source"), s.text("tail"), s.long("start"), s.long("length"), s.bytes("proof"))

  def obj(root: RootBinding, value: Held): BsonDocument = doc(root, value.id.hex,
    "object" -> Doc.bytes(value.id.bytes), "source" -> Doc.text(value.source.toString), "tail" -> Doc.text(value.tail.toString),
    "start" -> Doc.long(value.start), "length" -> Doc.long(value.length), "sha256" -> Doc.text(value.sha256.hex),
    "proof" -> Doc.bytes(value.proof),
    "seal" -> Doc.bytes(seal(root, value.id.bytes, value.source.toString, value.tail.toString, value.start, value.length, value.proof)),
    "generation" -> Doc.text(value.generation.value.toString), "state" -> Doc.text(value.state.toString),
    "claim" -> Doc.optional(value.claim)(id => Doc.text(id.toString)))
  def obj(root: RootBinding, raw: BsonDocument): Held = {
    val s = row(Objects, root, raw)
    if (!MessageDigest.isEqual(sealOf(root, s), s.bytes("seal"))) invalid("extent object position does not match its seal")
    val value = Held(ObjectId.fromBytes(s.bytes("object")), uuid(s, "source"), uuid(s, "tail"), s.long("start"), s.long("length"),
      Sha256(s.text("sha256")), s.bytes("proof"), WriterGeneration(uuid(s, "generation")), enumValue(s, "state", ObjectState.values),
      s.textOption("claim").map(uuid(s, "claim", _)))
    same(s.id, value.id.hex, "wrong extent object key")
    val bytes = proofBytes(value.length)
    if (value.proof.length != (if (value.state == ObjectState.Erased) 0 else bytes) ||
      (value.state == ObjectState.Named) != value.claim.isEmpty) invalid("invalid extent object metadata")
    value.end
    value
  }

  private val ascending = Doc("start" -> Doc.int(1))
  private val descending = Doc("start" -> Doc.int(-1))
  private def under(tail: Tail) = Filters.and(Filters.eq("source", tail.file.source.toString), Filters.eq("tail", tail.id.toString))
  def segmentAt(r: ReadUnit, root: RootBinding, file: FileKey, at: Long): Option[Segment] =
    Segments.in(r).first(Query(Filters.and(Filters.eq("file", file.key), Filters.lte("start", at)))
      .sorted(descending).hinted(byFileStart)).map(segment(root, file, _))
  /** The seek anchor and its immediate predecessor, newest first: at most two rows whatever the tail's length. Each
    * is decoded by `obj`, so its seal is verified before the seek reads a byte. The predecessor's adjacency
    * catches a missing or hidden row; the seals make the rows that are present the ones that were written, so a
    * row cannot be moved to make a neighbour agree while a covering extent goes unseen. */
  def objectAt(r: ReadUnit, root: RootBinding, tail: Tail, at: Long): Vector[Held] =
    Objects.in(r).all(Query(Filters.and(under(tail), Filters.lte("start", at)))
      .sorted(descending).hinted(byTailStart).limited(2)).map(obj(root, _))
  def objectPage(r: ReadUnit, root: RootBinding, tail: Tail, from: Long, until: Long, limit: Int): Vector[Held] =
    Objects.in(r).all(Query(Filters.and(under(tail), Filters.gte("start", from), Filters.lt("start", until)))
      .sorted(ascending).hinted(byTailStart).limited(limit)).map(obj(root, _))
  def sourcePage(r: ReadUnit, collection: Collection, source: UUID, after: Option[String], limit: Int): Vector[BsonDocument] = {
    val own = Filters.eq("source", source.toString)
    val filter = after.fold(own)(id => Filters.and(own, Filters.gt("_id", id)))
    collection.in(r).all(Query(filter).sorted(Doc("_id" -> Doc.int(1))).hinted(bySource).limited(limit))
  }

  final case class Cost(documents: Long, entries: Long, bytes: Long) {
    require(documents >= 0 && entries >= 0 && bytes >= 0)
    def +(other: Cost): Cost = try Cost(Math.addExact(documents, other.documents), Math.addExact(entries, other.entries), Math.addExact(bytes, other.bytes))
    catch { case _: ArithmeticException => tooLarge("extent write cost overflow") }
  }
  object Cost { val empty: Cost = Cost(0, 0, 0) }
  final case class Budget(unit: UnitBounds, bytes: Long) {
    require(bytes > 0 && unit.documents > 0 && unit.indexEntries > 0 &&
      unit.documents <= MongoStore.UnitDocuments && unit.indexEntries <= MongoStore.UnitIndexEntries)
    def admit(cost: Cost): Unit = {
      unit.admit(cost.documents, cost.entries)
      if (cost.bytes > bytes) tooLarge("extent write exceeds joined BSON budget")
    }
  }
  private def tooLarge(detail: String): Nothing = throw StorageFailure(StorageFailureClass.UnitTooLarge, Some(UnitBounds.State), new IllegalArgumentException(detail))

  /** A joined plan charges before its first write. Overlay point reads can see a plan's changes. Every replacement
    * conservatively charges both images and both sets of index entries, even for an unchanged index key. */
  final class Changes(w: WriteUnit, budget: Budget, joined: Cost) {
    private final case class Change(collection: Collection, doc: BsonDocument, insert: Boolean)
    private val pending = mutable.ArrayBuffer.empty[Change]
    private val latest = mutable.Map.empty[(Collection, String), BsonDocument]
    private var cost = joined
    private var refusal = Option.empty[StorageFailure]
    budget.admit(cost)
    def get(collection: Collection, id: String): Option[BsonDocument] = latest.get(collection -> id).orElse(collection.in(w).get(id))
    def put(collection: Collection, doc: BsonDocument): Unit = try {
      val id = doc.getString("_id").getValue
      val before = get(collection, id)
      def size(row: BsonDocument): Long = {
        val bytes = ContentRows.size(row)
        if (bytes > MongoStore.DocumentBytes) tooLarge("extent BSON document exceeds the MongoDB document bound")
        bytes
      }
      cost += Cost(1, collection.entries.toLong * (if (before.isEmpty) 1 else 2), size(doc) + before.fold(0L)(size))
      budget.admit(cost)
      pending += Change(collection, doc, before.isEmpty)
      latest.update(collection -> id, doc)
    } catch { case failed: StorageFailure => refusal = Some(failed); throw failed }
    def write(): Unit = {
      refusal.foreach(failed => throw failed)
      if (w.wrote) invalid("joined writes preceded extent admission")
      pending.foreach { change =>
        val writes = change.collection.in(w)
        if (change.insert) writes.insert(change.doc) else writes.put(change.doc)
      }
    }
  }
}
