package chronicle.storage.mongodb

import chronicle.storage.files.{ByteFailure, ObjectId, RootBinding}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.time.Instant
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, Stored}

/** Typed archive scratch. The control owns reservation binding, keys, links and frame commitments. */
private[mongodb] object MongoTransferArchiveImportRows {
  private val Scratch = "archive stage"
  private def uuid(id: UUID) = Doc.text(id.toString)
  private def uuid(in: Stored, field: String): UUID = UUID.fromString(in.text(field))
  private def revision(id: RevisionId): BsonDocument = Doc("source" -> uuid(id.session), "number" -> Doc.int(id.revision))
  private def revision(in: Stored): RevisionId = RevisionId(uuid(in, "source"), in.int("number"))
  private def origin(id: ArchiveOrigin): BsonDocument = id match {
    case ArchiveOrigin.Epoch(id) => Doc("epoch" -> uuid(id))
    case ArchiveOrigin.Legacy(id) => Doc("legacy" -> revision(id))
  }
  private def origin(in: Stored): ArchiveOrigin =
    if (in.document.containsKey("epoch")) ArchiveOrigin.Epoch(uuid(in, "epoch"))
    else ArchiveOrigin.Legacy(revision(in.nested("legacy")))
  private def file(id: FileId): BsonDocument = Doc("origin" -> origin(id.origin), "number" -> Doc.int(id.file))
  private def file(in: Stored): FileId = FileId(origin(in.nested("origin")), in.int("number"))
  private def hash(d: Digest) = Doc.bytes(d.bytes.toArray)
  private def hash(in: Stored, field: String): Digest = Digest(in.bytes(field).toVector)
  private def ref(r: ValueRef): BsonDocument = Doc("length" -> Doc.long(r.length), "sha" -> hash(r.sha256))
  private def ref(in: Stored): ValueRef = ValueRef(in.long("length"), hash(in, "sha"))
  private def datum(v: Value): BsonDocument = v match {
    case Value.SemanticJson(json) => Doc("json" -> Doc.text(json.noSpaces))
    case Value.Opaque(bytes) => Doc("opaque" -> Doc.bytes(bytes.toArray))
    case Value.Blocked(form, r) => Doc("form" -> Doc.int(form.ordinal), "ref" -> ref(r))
  }
  private def datum(in: Stored, kind: Kind): Value = {
    if (in.document.containsKey("opaque")) Value.Opaque(in.bytes("opaque").toVector)
    else if (in.document.containsKey("json")) {
      val text = in.text("json")
      chronicle.PostgresTransferFrozenBudget.preflight(kind, text, window = false)
      Value.SemanticJson(io.circe.parser.parse(text).getOrElse(bad(kind)))
    } else Value.Blocked(ValueForm.values.lift(in.int("form")).getOrElse(bad(kind)), ref(in.nested("ref")))
  }
  private def prefix(p: Prefix): BsonDocument = Doc("messages" -> Doc.int(p.messageCount), "records" -> Doc.int(p.recordCount),
    "rawBytes" -> Doc.long(p.rawBytes), "messageBytes" -> Doc.long(p.messageBytes), "fragments" -> Doc.long(p.fragmentCount),
    "rawState" -> Doc.bytes(p.rawState.toArray), "chain" -> hash(p.messageChain), "time" -> Doc.optional(p.messageTime)(t => Doc.text(t.toString)))
  private def prefix(in: Stored): Prefix = Prefix(in.int("messages"), in.int("records"), in.long("rawBytes"), in.long("messageBytes"),
    in.long("fragments"), in.bytes("rawState").toVector, hash(in, "chain"), in.textOption("time").map(Instant.parse))
  private def optionalPrefix(in: Stored): Option[Prefix] = Option(in.document.get("prefix")) match {
    case Some(value) if value.isNull => None
    case Some(_) => Some(prefix(in.nested("prefix")))
    case None => throw MongoFailure.stored(Scratch, "prefix")
  }
  private def base(b: UploadBase): BsonDocument = Doc("messages" -> Doc.int(b.messageCount), "raw" -> Doc.long(b.rawBytes),
    "records" -> Doc.int(b.recordCount), "bytes" -> Doc.long(b.messageBytes), "fragments" -> Doc.long(b.fragmentCount))
  private def base(in: Stored): UploadBase = UploadBase(in.int("messages"), in.long("raw"), in.int("records"), in.long("bytes"), in.long("fragments"))
  private def bad(kind: Kind): Nothing = throw TransferFailure(Refusal.InvalidRecord, Some(kind))

  def stage(row: Record): BsonDocument = row match {
    case r: Record.Source => Doc("source" -> uuid(r.session), "owner" -> Doc.text(r.owner), "key" -> Doc.text(r.sourceKey),
      "revision" -> Doc.int(r.revision), "generation" -> Doc.optional(r.published)(uuid), "tombstone" -> Doc.flag(r.tombstone))
    case r: Record.Revision => Doc("revision" -> revision(r.id), "binding" -> uuid(r.binding), "origin" -> origin(r.origin),
      "digest" -> Doc.optional(r.digest)(Doc.text), "envelope" -> datum(r.envelope), "prefix" -> Doc.optional(r.prefix)(prefix),
      "messages" -> Doc.int(r.messages), "files" -> Doc.int(r.files))
    case r: Record.Origin => Doc("origin" -> origin(r.id), "source" -> uuid(r.session), "rawPath" -> Doc.optional(r.rawPath)(Doc.text),
      "messages" -> Doc.int(r.messageEnd), "records" -> Doc.int(r.recordEnd))
    case r: Record.Message => Doc("origin" -> origin(r.origin), "position" -> Doc.int(r.position), "id" -> Doc.text(r.id), "message" -> datum(r.message))
    case r: Record.RecordKey => Doc("origin" -> origin(r.origin), "index" -> Doc.int(r.index), "digest" -> hash(r.digest))
    case r: Record.RevisionFile => Doc("revision" -> revision(r.revision), "file" -> Doc.int(r.file), "originFile" -> file(r.origin),
      "path" -> Doc.text(r.path), "prefix" -> ref(r.prefix))
    case r: Record.File => Doc("file" -> file(r.id), "length" -> ref(r.length))
    case r: Record.FileBlock => Doc("file" -> file(r.file), "offset" -> Doc.long(r.offset), "bytes" -> Doc.bytes(r.bytes.toArray))
    case r: Record.FileExtent => Doc("file" -> file(r.file), "offset" -> Doc.long(r.offset), "object" -> Doc.bytes(r.objectId.bytes),
      "objectOffset" -> Doc.long(r.objectOffset), "length" -> Doc.long(r.length), "sha" -> hash(r.sha256), "root" -> Doc.bytes(r.root.encode))
    case r: Record.IngestReceipt => Doc("owner" -> Doc.text(r.owner), "sourceKey" -> Doc.text(r.sourceKey), "request" -> uuid(r.request),
      "digest" -> Doc.text(r.digest), "result" -> datum(r.result))
    case r: Record.TerminalUpload => Doc("upload" -> uuid(r.upload), "owner" -> Doc.text(r.owner), "sourceKey" -> Doc.text(r.sourceKey),
      "request" -> uuid(r.request), "attempt" -> Doc.int(r.attempt), "source" -> uuid(r.session), "epoch" -> uuid(r.epoch), "append" -> Doc.flag(r.append),
      "declaration" -> datum(r.declaration), "digest" -> Doc.text(r.declarationDigest), "base" -> base(r.base), "end" -> prefix(r.end),
      "parts" -> Doc.int(r.parts), "max" -> Doc.int(r.maxRecordIndex), "terminal" -> Doc.int(r.terminal.ordinal), "receipt" -> Doc.optional(r.receipt)(datum),
      "failure" -> Doc.optional(r.failure)(Doc.text), "expires" -> Doc.text(r.expiresAt.toString), "ended" -> Doc.text(r.terminalAt.toString))
    case r: Record.UploadPart => Doc("upload" -> uuid(r.upload), "position" -> Doc.int(r.position), "digest" -> Doc.text(r.sha256),
      "messages" -> Doc.int(r.messageEnd), "raw" -> Doc.long(r.rawEnd), "records" -> Doc.int(r.recordEnd))
    case _ => bad(row.kind)
  }
  def restore(kind: Kind, document: BsonDocument): Record = {
    val in = Stored(Scratch, document)
    try kind match {
      case Kind.Source => Record.Source(uuid(in, "source"), in.text("owner"), in.text("key"), in.int("revision"),
        in.textOption("generation").map(UUID.fromString), in.flag("tombstone"))
      case Kind.Revision => Record.Revision(revision(in.nested("revision")), uuid(in, "binding"), origin(in.nested("origin")),
        in.textOption("digest"), datum(in.nested("envelope"), kind), optionalPrefix(in), in.int("messages"), in.int("files"))
      case Kind.Origin => Record.Origin(origin(in.nested("origin")), uuid(in, "source"), in.textOption("rawPath"), in.int("messages"), in.int("records"))
      case Kind.Message => Record.Message(origin(in.nested("origin")), in.int("position"), in.text("id"), datum(in.nested("message"), kind))
      case Kind.RecordKey => Record.RecordKey(origin(in.nested("origin")), in.int("index"), hash(in, "digest"))
      case Kind.RevisionFile => Record.RevisionFile(revision(in.nested("revision")), in.int("file"), file(in.nested("originFile")),
        in.text("path"), ref(in.nested("prefix")))
      case Kind.File => Record.File(file(in.nested("file")), ref(in.nested("length")))
      case Kind.FileBlock => Record.FileBlock(file(in.nested("file")), in.long("offset"), in.bytes("bytes").toVector)
      case Kind.FileExtent => Record.FileExtent(file(in.nested("file")), in.long("offset"), ObjectId.fromBytes(in.bytes("object")), in.long("objectOffset"),
        in.long("length"), hash(in, "sha"), RootBinding.decode(in.bytes("root")))
      case Kind.IngestReceipt => Record.IngestReceipt(in.text("owner"), in.text("sourceKey"), uuid(in, "request"), in.text("digest"), datum(in.nested("result"), kind))
      case Kind.TerminalUpload => Record.TerminalUpload(uuid(in, "upload"), in.text("owner"), in.text("sourceKey"), uuid(in, "request"), in.int("attempt"),
        uuid(in, "source"), uuid(in, "epoch"), in.flag("append"), datum(in.nested("declaration"), kind), in.text("digest"), base(in.nested("base")), prefix(in.nested("end")),
        in.int("parts"), in.int("max"), Terminal.values.lift(in.int("terminal")).getOrElse(bad(kind)),
        Option(in.document.get("receipt")).map(v => if (v.isNull) None else Some(datum(in.nested("receipt"), kind))).getOrElse(bad(kind)),
        in.textOption("failure"), Instant.parse(in.text("expires")), Instant.parse(in.text("ended")))
      case Kind.UploadPart => Record.UploadPart(uuid(in, "upload"), in.int("position"), in.text("digest"), in.int("messages"), in.long("raw"), in.int("records"))
      case _ => bad(kind)
    } catch { case _: MongoFailure | _: IllegalArgumentException | _: java.time.DateTimeException | _: ByteFailure => bad(kind) }
  }
}
