package chronicle.storage.clickhouse

import chronicle.DomainError
import chronicle.storage.files.{ByteFailure, ObjectId, RootBinding, Sha256, Shard, WriterGeneration}
import io.circe.Json
import java.util.{HexFormat, UUID}
import ponygirls.clickhouse.{Columns, ReadView, Row}

private[clickhouse] object ClickHouseFileRows {
  import ChronicleKinds.*
  import Stored.*

  def bindingFailure(): Nothing = throw ByteFailure.Binding("ClickHouse raw file placement or root does not match the archive")
  def invalid(): Nothing = throw DomainError("internal", "inconsistent filesystem raw coverage")
  def check(ok: Boolean): Unit = if (!ok) invalid()

  def rootText(binding: RootBinding): String = HexFormat.of().formatHex(binding.encode)
  def rootValue(text: String): RootBinding = {
    if (text.length != RootBinding.EncodedBytes * 2) bindingFailure()
    val bytes = try HexFormat.of().parseHex(text) catch { case _: IllegalArgumentException => bindingFailure() }
    val root = RootBinding.decode(bytes)
    if (rootText(root) != text) bindingFailure()
    root
  }
  final case class Root(binding: RootBinding, ready: Boolean)
  val RootKey: String = FileRoot.key("raw")
  def rootRow(value: Root): Row = Row(FileRoot.name, RootKey,
    Json.obj("binding" -> Json.fromString(rootText(value.binding)), "ready" -> Json.fromBoolean(value.ready)).noSpaces, Columns.empty)
  def root(row: Row): Root = {
    if (row.key != RootKey) bindingFailure()
    val body = fields(FileRoot, row.body)
    Root(rootValue(body.text(FileRoot, "binding")), body.flag(FileRoot, "ready"))
  }
  def archiveRoot(view: ReadView): Option[Root] = view.get(FileRoot.name, RootKey).map(root)
  def checkRoot(view: ReadView, binding: RootBinding): Unit =
    if (!archiveRoot(view).contains(Root(binding, ready = true))) bindingFailure()
  /** A revision is staged and named only in the placement its archive is bound to: the archive's root as an ingest's
    * own read found it against the root of the handle's selection (None for a native handle). */
  def checkPlacement(archive: Option[Root], selected: Option[RootBinding]): Unit =
    if (archive != selected.map(Root(_, ready = true))) bindingFailure()

  // UUID is just the fixed-width control key encoding. Only ObjectId can reach the filesystem.
  def keyId(id: ObjectId): UUID = new UUID(id.high, id.low)
  def objectId(text: String): ObjectId = {
    val parsed = try UUID.fromString(text) catch { case _: IllegalArgumentException => invalid() }
    check(parsed.toString == text)
    ObjectId(parsed.getMostSignificantBits, parsed.getLeastSignificantBits)
  }

  enum Disposition { case Pending, Failed, Named, OrphanClaim, PurgeClaim, Erased, UploadNamed, UploadClaim }
  final case class UploadOwner(id: UUID, ordinal: Int)
  final case class Owner(source: UUID, epoch: UUID, segment: Int, file: Int, start: Long, length: Long, sha: Sha256, generation: WriterGeneration) {
    def end: Long = start + length
  }
  final case class Entry(id: ObjectId, disposition: Disposition, owner: Option[Owner], ticket: Option[UUID], lease: Option[Long] = None,
    upload: Option[UploadOwner] = None)
  private def ownerJson(o: Owner): Json = Json.obj("source" -> Json.fromString(o.source.toString), "epoch" -> Json.fromString(o.epoch.toString),
    "segment" -> Json.fromInt(o.segment), "file" -> Json.fromInt(o.file), "start" -> Json.fromLong(o.start), "length" -> Json.fromLong(o.length),
    "sha" -> Json.fromString(o.sha.hex), "generation" -> Json.fromString(o.generation.value.toString))

  def objectRow(binding: RootBinding, e: Entry): Row = {
    val body = Json.obj("binding" -> Json.fromString(rootText(binding)), "state" -> Json.fromString(e.disposition.toString),
      "owner" -> e.owner.fold(Json.Null)(ownerJson),
      "ticket" -> maybe(e.ticket.map(_.toString)), "lease" -> e.lease.fold(Json.Null)(Json.fromLong))
    val placed = e.upload.fold(body)(u => body.mapObject(_.add("upload", Json.obj(
      "id" -> Json.fromString(u.id.toString), "ordinal" -> Json.fromInt(u.ordinal)))))
    Row(FileObject.name, FileObject.key(keyId(e.id)), placed.noSpaces, Columns.empty)
  }
  def entry(binding: RootBinding, r: Row): Entry = {
    import Disposition.*
    val body = fields(FileObject, r.body)
    if (body.text(FileObject, "binding") != rootText(binding)) bindingFailure()
    val state = Disposition.values.find(_.toString == body.text(FileObject, "state")).getOrElse(invalid())
    val owner = body(FileOwnerField).filterNot(_.isNull).map { raw =>
      val o = raw.asObject.getOrElse(invalid())
      val start = o.whole(FileObject, "start")
      val length = o.whole(FileObject, "length")
      val segment = o.number(FileObject, "segment")
      val file = o.number(FileObject, "file")
      check(start >= 0 && length > 0 && length <= RawFiles.MaxIngestBytes && start <= Long.MaxValue - length && segment >= 0 && file >= 0)
      val sha = try Sha256(o.text(FileObject, "sha")) catch { case _: ByteFailure.Invalid => invalid() }
      Owner(o.id(FileObject, "source"), o.id(FileObject, "epoch"), segment, file, start, length, sha, WriterGeneration(o.id(FileObject, "generation")))
    }
    val ticket = body.maybeText(FileObject, "ticket").map(Stored.id(FileObject, _))
    val lease = body.maybeWhole(FileObject, "lease")
    val upload = body("upload").map { value =>
      val u = value.asObject.getOrElse(invalid())
      val ordinal = u.number(FileObject, "ordinal")
      check(ordinal >= 0)
      UploadOwner(u.id(FileObject, "id"), ordinal)
    }
    check(ticket.isDefined == (state == OrphanClaim || state == PurgeClaim || state == UploadClaim) && lease.isDefined == (state == Pending))
    state match {
      case Pending | Failed => check(owner.nonEmpty)
      case Named | PurgeClaim => check(owner.nonEmpty && upload.isEmpty)
      case UploadNamed | UploadClaim => check(owner.exists(_.file == 0) && upload.nonEmpty)
      case OrphanClaim => check(upload.isEmpty || owner.exists(_.file == 0))
      case Erased => check(owner.isEmpty && upload.isEmpty)
    }
    Entry(objectId(r.key), state, owner, ticket, lease, upload)
  }
  private val FileOwnerField = "owner"
  def get(view: ReadView, binding: RootBinding, id: ObjectId): Option[Entry] =
    view.get(FileObject.name, FileObject.key(keyId(id))).map { r =>
      val found = entry(binding, r)
      check(found.id == id)
      found
    }

  def observation(binding: RootBinding, id: ObjectId, at: Long): Row =
    Row(FileObserved.name, FileObserved.key(keyId(id)), rootText(binding), Columns.empty.copy(t1 = at))
  def observed(view: ReadView, binding: RootBinding, id: ObjectId): Option[Long] =
    view.get(FileObserved.name, FileObserved.key(keyId(id))).map { row =>
      if (row.body != rootText(binding)) bindingFailure()
      check(row.key == FileObserved.key(keyId(id)) && row.columns.t1 >= 0L && row.columns.t1 <= view.stamp)
      row.columns.t1
    }

  def orphanKey(shard: Shard): String = FileOrphan.key(shard.value)
  def orphanRow(binding: RootBinding, id: ObjectId): Row = Row(FileOrphan.name, orphanKey(id.shard), rootText(binding),
    Columns.empty.copy(s1 = keyId(id).toString))
  def orphan(view: ReadView, binding: RootBinding, shard: Shard): Option[ObjectId] =
    view.get(FileOrphan.name, orphanKey(shard)).map { row =>
      if (row.body != rootText(binding)) bindingFailure()
      val id = objectId(row.columns.s1)
      check(id.shard == shard && row == orphanRow(binding, id))
      id
    }

  def owned(source: UUID, id: ObjectId): Row = Row(FileOwned.name, FileOwned.key(source, keyId(id)), "", Columns.empty)
  def ownedId(source: UUID, row: Row): ObjectId = {
    val key = parts(FileOwned, row.key)
    val id = objectId(key(1))
    check(row == owned(source, id))
    id
  }

  val ProofBytes: Long = RawFiles.BucketBytes
  final case class SliceProof(id: ObjectId, from: Long, length: Long, sha: Sha256) { def until: Long = from + length }
  def privateProof(p: SliceProof): Row = Row(UploadFileProof.name, UploadFileProof.key(keyId(p.id), p.from), p.sha.hex,
    Columns.empty.copy(n1 = p.length))
  def privateProof(id: ObjectId, row: Row): SliceProof = {
    val from = parts(UploadFileProof, row.key).last.toLongOption.getOrElse(invalid())
    val p = SliceProof(id, from, row.columns.n1, try Sha256(row.body) catch { case _: ByteFailure.Invalid => invalid() })
    check(from >= 0L && p.length > 0L && p.length <= ProofBytes - from % ProofBytes && from <= Long.MaxValue - p.length)
    check(row == privateProof(p))
    p
  }
  def span(source: UUID, epoch: UUID, file: Int, proof: SliceProof): Row =
    Row(FileSpan.name, FileSpan.key(source, epoch, file, proof.from / ProofBytes, proof.from), proof.sha.hex,
      Columns.empty.copy(s1 = keyId(proof.id).toString, n1 = proof.length))

  def sliceProof(source: UUID, epoch: UUID, file: Int, key: String, rawId: String, length: Long, sha: String): SliceProof = {
    val parts = Stored.parts(FileSpan, key)
    val from = parts.last.toLongOption.filter(_ >= 0).getOrElse(invalid())
    check(length > 0 && length <= ProofBytes - from % ProofBytes && from <= Long.MaxValue - length)
    check(key == FileSpan.key(source, epoch, file, from / ProofBytes, from))
    SliceProof(objectId(rawId), from, length, try Sha256(sha) catch { case _: ByteFailure.Invalid => invalid() })
  }
}
