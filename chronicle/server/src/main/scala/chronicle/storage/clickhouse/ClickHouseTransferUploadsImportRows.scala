package chronicle.storage.clickhouse

import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.{Codec, Decoder, Encoder, Json}
import java.time.Instant
import java.util.{HexFormat, UUID}

/** Scratch frames only. Product rows go through the checked upload codecs. */
private[clickhouse] object ClickHouseTransferUploadsImportRows {
  import ClickHouseTransferKindSeam.{NativeIdentity, NativeRow}
  import ClickHouseTransferUploadsChecks as check

  private given Codec[Digest] = Codec.from(Decoder.decodeString.map(Digest.parse), Encoder.encodeString.contramap(_.hex))
  private given Codec[Bytes] = Codec.from(Decoder.decodeString.map(s => HexFormat.of().parseHex(s).toVector),
    Encoder.encodeString.contramap(b => Content.hex(b.toArray)))
  private given Codec[Terminal] = Codec.from(Decoder.decodeString.map(Terminal.valueOf), Encoder.encodeString.contramap(_.toString))
  private given Codec[UploadBase] = Codec.forProduct5("messages", "raw", "records", "messageBytes", "fragments")(UploadBase.apply)(b =>
    (b.messageCount, b.rawBytes, b.recordCount, b.messageBytes, b.fragmentCount))
  private given Codec[Prefix] = Codec.forProduct8("messages", "records", "raw", "messageBytes", "fragments", "state", "chain", "time")(Prefix.apply)(p =>
    (p.messageCount, p.recordCount, p.rawBytes, p.messageBytes, p.fragmentCount, p.rawState, p.messageChain, p.messageTime))

  private val header = Codec.forProduct19("id", "owner", "source", "request", "serial", "session", "epoch", "append", "declaration",
    "digest", "base", "end", "parts", "maxRecord", "terminal", "receipt", "failure", "expires", "ended")(
    (id: UUID, owner: String, source: String, request: UUID, serial: Int, session: UUID, epoch: UUID, append: Boolean, declaration: Json,
      digest: String, base: UploadBase, end: Prefix, parts: Int, maxRecord: Int, terminal: Terminal, receipt: Option[Json], failure: Option[String],
      expires: Instant, ended: Instant) => new Record.TerminalUpload(id, owner, source, request, serial, session, epoch, append,
      Value.SemanticJson(declaration), digest, base, end, parts, maxRecord, terminal, receipt.map(Value.SemanticJson(_)), failure, expires, ended)) { r =>
    val v = values(r)
    (r.upload, r.owner, r.sourceKey, r.request, r.attempt, r.session, r.epoch, r.append, v.declaration, r.declarationDigest,
      r.base, r.end, r.parts, r.maxRecordIndex, r.terminal, v.receipt, r.failure, r.expiresAt, r.terminalAt)
  }
  private val marker = Codec.forProduct6("upload", "ordinal", "digest", "messages", "raw", "records")(new Record.UploadPart(_, _, _, _, _, _))(p =>
    (p.upload, p.position, p.sha256, p.messageEnd, p.rawEnd, p.recordEnd))

  def values(r: Record.TerminalUpload): check.Values = {
    check.charge(r)
    def inlineBody(v: Value): Json = v match {
      case Value.SemanticJson(j) => j
      case _ => check.refuse(key(r), Refusal.InvalidRecord)
    }
    check.Values(inlineBody(r.declaration), r.receipt.map(inlineBody))
  }

  def stage(row: Record): NativeRow = row match {
    case r: Record.TerminalUpload =>
      val at = key(r)
      check.need(r.attempt > 0 && Keys.fits(r.owner) && check.digest(r.sourceKey), at)
      val intent = ChronicleKinds.Intent
      NativeRow(header(r), Vector(NativeIdentity(ChronicleKinds.Upload.name, ChronicleKinds.Upload.key(r.upload)),
        NativeIdentity(intent.name, intent.key(r.owner, r.sourceKey, r.request, r.attempt))))
    case p: Record.UploadPart =>
      check.need(p.position >= 0 && check.digest(p.sha256), key(p))
      NativeRow(marker(p), Vector(NativeIdentity(ChronicleKinds.Part.name, ChronicleKinds.Part.key(p.upload, p.position))))
    case _ => check.refuse(key(row), Refusal.InvalidRecord)
  }

  def restore(kind: Logical, native: Json): Record = {
    val codec: Decoder[Record] = kind match {
      case Logical.TerminalUpload => header.map(r => r: Record)
      case Logical.UploadPart => marker.map(r => r: Record)
      case _ => check.refuse(Key(kind, Vector.empty), Refusal.InvalidRecord)
    }
    check.checked(Key(kind, Vector.empty), Refusal.InvalidRecord)(codec.decodeJson(native)
      .getOrElse(check.refuse(Key(kind, Vector.empty), Refusal.InvalidRecord)))
  }
}
