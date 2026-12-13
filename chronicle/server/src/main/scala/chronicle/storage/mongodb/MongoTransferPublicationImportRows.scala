package chronicle.storage.mongodb

import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, Stored}

/** The stage holds typed coordinates and values (or block references), never product documents. */
private[mongodb] object MongoTransferPublicationImportRows {
  private val Scratch = "publication stage"
  private def bad(kind: Kind): Nothing = throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  private def id(value: UUID) = Doc.text(value.toString)
  private def id(in: Stored, field: String): UUID = UUID.fromString(in.text(field))
  private def idOption(in: Stored, field: String): Option[UUID] = in.textOption(field).map(UUID.fromString)
  private def value(v: Value): BsonDocument = v match {
    case Value.Opaque(raw) => Doc("raw" -> Doc.bytes(raw.toArray))
    case Value.SemanticJson(json) => Doc("json" -> Doc.text(json.noSpaces))
    case Value.Blocked(form, ref) => Doc("form" -> Doc.int(form.ordinal), "size" -> Doc.long(ref.length), "sha" -> Doc.bytes(ref.sha256.bytes.toArray))
  }
  private def value(v: Stored, kind: Kind): Value = {
    if (v.document.containsKey("raw")) Value.Opaque(v.bytes("raw").toVector)
    else if (v.document.containsKey("json")) {
      val text = v.text("json")
      chronicle.PostgresTransferFrozenBudget.preflight(kind, text, window = false)
      Value.SemanticJson(io.circe.parser.parse(text).getOrElse(bad(kind)))
    } else Value.Blocked(ValueForm.values.lift(v.int("form")).getOrElse(bad(kind)), ValueRef(v.long("size"), Digest(v.bytes("sha").toVector)))
  }
  private def lineage(l: Lineage): BsonDocument = Doc("id" -> id(l.id), "v" -> Doc.int(l.version), "parent" -> Doc.optional(l.parent)(id),
    "window" -> Doc.optional(l.lastWindow)(Doc.int), "cut" -> Doc.optional(l.cut)(value), "pieces" -> Doc.long(l.pieces))
  private def lineage(l: Stored, kind: Kind): Lineage = Lineage(id(l, "id"), l.int("v"), idOption(l, "parent"), l.intOption("window"),
    Option.unless(l.document.get("cut").isNull)(value(l.nested("cut"), kind)), l.long("pieces"))
  private def point(p: Position): BsonDocument = Doc("major" -> Doc.int(p.major), "minor" -> Doc.long(p.minor))
  private def point(p: Stored): Position = Position(p.int("major"), p.long("minor"))
  private def span(p: SpanBytes): BsonDocument = Doc("msg" -> Doc.text(p.messageId), "position" -> Doc.int(p.position), "start" -> Doc.int(p.start), "end" -> Doc.int(p.end))
  private def span(p: Stored): SpanBytes = SpanBytes(p.text("msg"), p.int("position"), p.int("start"), p.int("end"))

  def stage(row: Record): BsonDocument = row match {
    case r: Record.Generation => Doc("source" -> id(r.id.session), "gen" -> id(r.id.id), "revision" -> Doc.int(r.revision), "profile" -> Doc.text(r.profile),
      "format" -> Doc.optional(r.format)(Doc.text), "passages" -> Doc.long(r.passageCount), "retired" -> Doc.flag(r.retired),
      "run" -> Doc.optional(r.run)(id), "lineage" -> Doc.optional(r.lineage)(lineage))
    case r: Record.Interval => Doc("lineage" -> id(r.lineage), "segment" -> Doc.int(r.segment.ordinal), "since" -> Doc.optional(r.since)(Doc.int),
      "stage" -> Doc.optional(r.stagedBy)(id), "lo" -> point(r.lo), "origin" -> id(r.origin), "until" -> Doc.optional(r.until)(Doc.int), "hi" -> point(r.hi))
    case r: Record.Passage => Doc("origin" -> id(r.origin), "position" -> Doc.int(r.position), "id" -> id(r.id),
      "summary" -> value(r.initialSummary), "payload" -> value(r.payload), "spans" -> Doc.long(r.spanCount))
    case r: Record.Span => Doc("origin" -> id(r.origin), "passage" -> id(r.passage), "position" -> Doc.long(r.position), "span" -> span(r.bytes))
    case r: Record.Context => Doc("origin" -> id(r.origin), "position" -> Doc.long(r.position), "span" -> span(r.bytes))
    case r: Record.PublicationTag => Doc("generation" -> id(r.generation), "tag" -> Doc.text(r.tag))
    case r: Record.LineageTag => Doc("lineage" -> id(r.lineage), "tag" -> Doc.text(r.tag), "pieces" -> Doc.long(r.pieces))
    case other => throw TransferFailure(Refusal.UnrepresentableStaging, Some(other.kind), Some(rangeOf(key(other))))
  }
  def restore(kind: Kind, document: BsonDocument): Record = {
    val in = Stored(Scratch, document)
    try kind match {
      case Kind.Generation => Record.Generation(GenerationId(id(in, "source"), id(in, "gen")), in.int("revision"), in.text("profile"), in.textOption("format"),
        in.long("passages"), in.flag("retired"), idOption(in, "run"), Option.unless(document.get("lineage").isNull)(lineage(in.nested("lineage"), kind)))
      case Kind.Interval => Record.Interval(id(in, "lineage"), SegmentKind.values.lift(in.int("segment")).getOrElse(bad(kind)), in.intOption("since"),
        idOption(in, "stage"), point(in.nested("lo")), id(in, "origin"), in.intOption("until"), point(in.nested("hi")))
      case Kind.Passage => Record.Passage(id(in, "origin"), in.int("position"), id(in, "id"), value(in.nested("summary"), kind), value(in.nested("payload"), kind), in.long("spans"))
      case Kind.Span => Record.Span(id(in, "origin"), id(in, "passage"), in.long("position"), span(in.nested("span")))
      case Kind.Context => Record.Context(id(in, "origin"), in.long("position"), span(in.nested("span")))
      case Kind.PublicationTag => Record.PublicationTag(id(in, "generation"), in.text("tag"))
      case Kind.LineageTag => Record.LineageTag(id(in, "lineage"), in.text("tag"), in.long("pieces"))
      case _ => bad(kind)
    } catch { case _: MongoFailure | _: IllegalArgumentException => bad(kind) }
  }
}
