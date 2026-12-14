package chronicle.storage.clickhouse

import chronicle.storage.files.{ObjectId, RootBinding}
import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.{Codec, Decoder, Encoder, Json}
import java.time.Instant
import java.util.{Base64, HexFormat, UUID}
import scala.util.Try

private[clickhouse] object ClickHouseTransferArchiveImportFrames {
  import ClickHouseTransferArchiveValues.*
  import ClickHouseTransferKindSeam.{NativeIdentity, NativeRow}

  private given Codec[Digest] = Codec.from(Decoder.decodeString.map(Digest.parse), Encoder.encodeString.contramap(_.hex))
  private given Codec[Bytes] = Codec.from(Decoder.decodeString.map(s => Base64.getDecoder.decode(s).toVector),
    Encoder.encodeString.contramap(b => Base64.getEncoder.encodeToString(b.toArray)))
  private given Codec[RevisionId] = Codec.forProduct2("session", "revision")(RevisionId.apply)(r => (r.session, r.revision))
  private given Codec[ArchiveOrigin] = Codec.from(
    Decoder.instance(c => c.get[Option[UUID]]("epoch").flatMap {
      case Some(id) => Right(ArchiveOrigin.Epoch(id))
      case None => c.get[RevisionId]("legacy").map(ArchiveOrigin.Legacy.apply)
    }), Encoder.instance {
      case ArchiveOrigin.Epoch(id) => Json.obj("epoch" -> Json.fromString(id.toString))
      case ArchiveOrigin.Legacy(revision) => Json.obj("legacy" -> summon[Codec[RevisionId]].apply(revision))
    })
  private given Codec[FileId] = Codec.forProduct2("origin", "file")(FileId.apply)(f => (f.origin, f.file))
  private given Codec[ValueRef] = Codec.forProduct2("length", "sha256")(ValueRef.apply)(v => (v.length, v.sha256))
  // A physical extent frame keeps every coordinate: the object, its offset inside the object, and the whole root binding.
  private given Codec[ObjectId] = Codec.from(Decoder.decodeString.emapTry(s => Try(ObjectId.fromHex(s))), Encoder.encodeString.contramap(_.hex))
  private given Codec[RootBinding] = Codec.from(Decoder.decodeString.emapTry(s => Try(RootBinding.decode(HexFormat.of().parseHex(s)))),
    Encoder.encodeString.contramap(r => HexFormat.of().formatHex(r.encode)))
  private given Codec[Prefix] = Codec.forProduct8("messages", "records", "rawBytes", "messageBytes", "fragments", "state", "chain", "time")(Prefix.apply)(p =>
    (p.messageCount, p.recordCount, p.rawBytes, p.messageBytes, p.fragmentCount, p.rawState, p.messageChain, p.messageTime))
  private given Codec[Value] = Codec.from(Decoder.instance { c =>
    if (c.downField("inline").succeeded) c.get[Json]("inline").map(Value.SemanticJson.apply)
    else c.get[ValueRef]("blocked").map(Value.Blocked(ValueForm.SemanticJson, _))
  }, Encoder.instance {
    case Value.SemanticJson(body) => Json.obj("inline" -> body)
    case Value.Blocked(ValueForm.SemanticJson, ref) => Json.obj("blocked" -> summon[Codec[ValueRef]].apply(ref))
    case _ => refuse(Key(Logical.ValueBlock, Vector.empty), Refusal.InvalidRecord)
  })

  private val sources = Codec.forProduct6("session", "owner", "sourceKey", "revision", "published", "tombstone")(new Record.Source(_, _, _, _, _, _))(r =>
    (r.session, r.owner, r.sourceKey, r.revision, r.published, r.tombstone))
  private val revisions = Codec.forProduct8("id", "binding", "origin", "digest", "envelope", "prefix", "messages", "files")(new Record.Revision(_, _, _, _, _, _, _, _))(r =>
    (r.id, r.binding, r.origin, r.digest, r.envelope, r.prefix, r.messages, r.files))
  private val origins = Codec.forProduct5("id", "session", "path", "messageEnd", "recordEnd")(new Record.Origin(_, _, _, _, _))(r =>
    (r.id, r.session, r.rawPath, r.messageEnd, r.recordEnd))
  private val messages = Codec.forProduct4("origin", "ordinal", "id", "message")(new Record.Message(_, _, _, _))(r =>
    (r.origin, r.position, r.id, r.message))
  private val keys = Codec.forProduct3("origin", "index", "digest")(new Record.RecordKey(_, _, _))(r => (r.origin, r.index, r.digest))
  private val cuts = Codec.forProduct5("revision", "file", "origin", "path", "prefix")(new Record.RevisionFile(_, _, _, _, _))(r =>
    (r.revision, r.file, r.origin, r.path, r.prefix))
  private val files = Codec.forProduct2("id", "length")(new Record.File(_, _))(r => (r.id, r.length))
  private val windows = Codec.forProduct3("file", "offset", "bytes")(new Record.FileBlock(_, _, _))(r => (r.file, r.offset, r.bytes))
  private val extents = Codec.forProduct7("file", "offset", "object", "objectOffset", "length", "sha256", "root")(new Record.FileExtent(_, _, _, _, _, _, _))(r =>
    (r.file, r.offset, r.objectId, r.objectOffset, r.length, r.sha256, r.root))
  private val receipts = Codec.forProduct5("owner", "sourceKey", "request", "digest", "result")(new Record.IngestReceipt(_, _, _, _, _))(r =>
    (r.owner, r.sourceKey, r.request, r.digest, r.result))

  def stage(row: Record): NativeRow = row match {
    case r: Record.Source =>
      val state = if (r.tombstone) ChronicleKinds.Tombstone else ChronicleKinds.Src
      NativeRow(sources(r), Vector(NativeIdentity(ChronicleKinds.Source.name, SourceRow.key(r.owner, r.sourceKey)),
        NativeIdentity(state.name, state.key(r.session))))
    case r: Record.Revision => NativeRow(revisions(r), Vector(NativeIdentity(ChronicleKinds.Rev.name, RevRow.key(r.id.session, r.id.revision))))
    // Legacy has no portable epoch; the private assignment competes for the same coordinates as a real epoch.
    case r: Record.Origin => NativeRow(origins(r), Vector(NativeIdentity(ChronicleKinds.Seg.name, ClickHouseTransferArchiveImportPlan.epoch(r.id).toString)))
    case r: Record.Message => NativeRow(messages(r), Vector.empty)
    case r: Record.RecordKey => NativeRow(keys(r), Vector.empty)
    case r: Record.RevisionFile => NativeRow(cuts(r), Vector.empty)
    case r: Record.File => NativeRow(files(r), Vector.empty)
    case r: Record.FileBlock => NativeRow(windows(r), Vector.empty)
    case r: Record.FileExtent => NativeRow(extents(r), Vector.empty)
    case r: Record.IngestReceipt => NativeRow(receipts(r), Vector.empty)
    case _ => refuse(key(row), Refusal.InvalidRecord)
  }
  def restore(kind: Logical, native: Json): Record = {
    val decoder: Decoder[Record] = kind match {
      case Logical.Source => sources.map(r => r: Record)
      case Logical.Revision => revisions.map(r => r: Record)
      case Logical.Origin => origins.map(r => r: Record)
      case Logical.Message => messages.map(r => r: Record)
      case Logical.RecordKey => keys.map(r => r: Record)
      case Logical.RevisionFile => cuts.map(r => r: Record)
      case Logical.File => files.map(r => r: Record)
      case Logical.FileBlock => windows.map(r => r: Record)
      case Logical.FileExtent => extents.map(r => r: Record)
      case Logical.IngestReceipt => receipts.map(r => r: Record)
      case _ => refuse(Key(kind, Vector.empty), Refusal.InvalidRecord)
    }
    decoder.decodeJson(native).getOrElse(refuse(Key(kind, Vector.empty), Refusal.InvalidBytes))
  }

  // ---- The Files entrance ----

  /** The compact continuation of the hash of a directory cut: the eight chaining words and the count of bytes hashed, the
    * first 40 bytes of `ResumableSha256.state`. The up to 63 bytes after them are the unfinished block, which are bytes of
    * a file that lies in a directory; a transfer into a store never persists those, so a Files frame never holds them. */
  final case class HashContinuation(chaining: Bytes, hashed: Long) {
    /** Whether `state`, a whole resumable state, continues from exactly this: same words, same count, and exactly the
      * pending bytes of that count after them. It is no statement about what those bytes are. */
    def continuedBy(state: Bytes): Boolean = HashContinuation.of(state).contains(this)
  }
  object HashContinuation {
    private val Words = 32
    private val Block = 64L
    private val Compact = Words + java.lang.Long.BYTES
    /** The compact part of a whole resumable state; None for anything that is not one. */
    def of(state: Bytes): Option[HashContinuation] =
      Option.when(state.size >= Compact && state.size < Compact + Block) {
        HashContinuation(state.take(Words), java.nio.ByteBuffer.wrap(state.slice(Words, Compact).toArray).getLong)
      }.filter(c => c.hashed >= 0L && state.size == Compact + (c.hashed % Block).toInt)
    given Codec[HashContinuation] = Codec.forProduct2("chaining", "hashed")(HashContinuation.apply)(c => (c.chaining, c.hashed))
  }

  /** The Files form of a frame: every kind as the Store entrance writes it, but a revision's prefix names its continuation
    * instead of holding the state. `state` is the whole resumable state of each planned revision as the caller's plan has
    * authenticated it from the directory (None for a legacy cut): a frame whose revision does not carry exactly that is
    * refused, and the Store frame, which holds the tail, is not this form. */
  def stageFiles(row: Record, state: RevisionId => Option[Bytes]): NativeRow = row match {
    case r: Record.Revision =>
      val k = key(row)
      check(k, state(r.id) == r.prefix.map(_.rawState), Refusal.InvalidBytes)
      val native = stage(row)
      r.prefix.fold(native) { p =>
        val compact = HashContinuation.of(p.rawState).getOrElse(refuse(k, Refusal.InvalidBytes))
        check(k, compact.hashed == p.rawBytes, Refusal.InvalidBytes)
        val shorter = native.document.mapObject { o =>
          o.add("prefix", o("prefix").getOrElse(Json.Null).mapObject(_.remove("state").add("continuation", Encoder[HashContinuation].apply(compact))))
        }
        NativeRow(shorter, native.identities)
      }
    case other => stage(other)
  }
  /** The record of a Files frame. A revision's whole state is taken from `state` (the plan's, read from the directory),
    * after the frame's continuation is found to be exactly the one that state continues from and the state's digest is
    * the revision's. A frame of the Store form, or one with anything else in its prefix, is not read. */
  def restoreFiles(kind: Logical, native: Json, state: RevisionId => Option[Bytes]): Record = {
    val bad = Key(kind, Vector.empty)
    if (kind != Logical.Revision) restore(kind, native)
    else {
      val id = native.hcursor.get[RevisionId]("id").getOrElse(refuse(bad, Refusal.InvalidBytes))
      val prefix = native.hcursor.downField("prefix").focus.getOrElse(refuse(bad, Refusal.InvalidBytes))
      val held = state(id)
      val whole = prefix.asObject match {
        case None =>
          check(bad, prefix.isNull && held.isEmpty, Refusal.InvalidBytes)
          native
        case Some(fields) =>
          check(bad, !fields.contains("state") && held.nonEmpty, Refusal.InvalidBytes)
          val continuation = fields("continuation").flatMap(_.as[HashContinuation].toOption).getOrElse(refuse(bad, Refusal.InvalidBytes))
          val bytes = held.get
          check(bad, continuation.continuedBy(bytes), Refusal.InvalidBytes)
          native.mapObject(_.add("prefix", Json.fromJsonObject(fields.remove("continuation").add("state", Encoder[Bytes].apply(bytes)))))
      }
      val record = restore(kind, whole).asInstanceOf[Record.Revision]
      record.prefix.foreach { p =>
        val sha = checked(bad, Refusal.InvalidBytes)(chronicle.ResumableSha256.resume(p.rawState.toArray))
        check(bad, sha.length == p.rawBytes && record.digest.contains(java.util.HexFormat.of().formatHex(sha.digest)), Refusal.InvalidBytes)
      }
      record
    }
  }
}
