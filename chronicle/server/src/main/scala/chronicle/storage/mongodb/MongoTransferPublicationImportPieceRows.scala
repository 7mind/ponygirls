package chronicle.storage.mongodb

import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import java.nio.ByteBuffer
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, Stored}

private[mongodb] object MongoTransferPublicationImportPieceRows {
  private val Scratch = "publication piece stage"
  private def bad(kind: Kind): Nothing = throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  private def id(value: UUID) = Doc.text(value.toString)
  private def id(in: Stored, field: String): UUID = UUID.fromString(in.text(field))
  private def digest(in: Stored): Digest = Digest(in.bytes("sha").toVector)
  private def vector(v: VectorBits): BsonDocument = v match {
    case VectorBits.Absent => Doc()
    case VectorBits.Present(width, bits) =>
      val bytes = ByteBuffer.allocate(Math.multiplyExact(bits.size, 4))
      bits.foreach(bytes.putInt)
      Doc("width" -> Doc.int(width), "bits" -> Doc.bytes(bytes.array()))
  }
  private def vector(in: Stored, kind: Kind): VectorBits = {
    if (!in.document.containsKey("width")) VectorBits.Absent
    else {
      val width = in.int("width")
      val bytes = ByteBuffer.wrap(in.bytes("bits"))
      if (bytes.remaining() % 4 != 0) bad(kind)
      VectorBits.Present(width, Vector.fill(bytes.remaining() / 4)(bytes.getInt()))
    }
  }
  private def payload(v: Value): BsonDocument = v match {
    case Value.SemanticJson(json) => Doc("json" -> Doc.text(json.noSpaces))
    case Value.Blocked(form, ref) => Doc("form" -> Doc.int(form.ordinal), "size" -> Doc.long(ref.length), "sha" -> Doc.bytes(ref.sha256.bytes.toArray))
    case _ => bad(Kind.Piece)
  }
  private def payload(in: Stored): Value = {
    if (in.document.containsKey("json")) {
      val text = in.text("json")
      chronicle.PostgresTransferFrozenBudget.preflight(Kind.Piece, text, window = false)
      Value.SemanticJson(io.circe.parser.parse(text).getOrElse(bad(Kind.Piece)))
    } else Value.Blocked(ValueForm.values.lift(in.int("form")).getOrElse(bad(Kind.Piece)), ValueRef(in.long("size"), digest(in)))
  }
  private def legacy(v: LegacySearch): BsonDocument = {
    val p = v.postings
    val subject = p.origin match {
      case IndexSubject.Publication(generation) => Doc("generation" -> id(generation))
      case IndexSubject.Head(revision) => Doc("revision" -> Doc.int(revision))
    }
    Doc("rank" -> Doc.optional(v.rank)(Doc.int), "vector" -> vector(v.vector), "owner" -> Doc.text(p.owner), "source" -> id(p.session), "subject" -> subject,
      "chunk" -> Doc.text(p.chunk), "terms" -> Doc.long(p.terms), "count" -> Doc.long(p.occurrences), "sha" -> Doc.bytes(p.digest.bytes.toArray))
  }
  private def legacy(in: Stored): LegacySearch = {
    val subject = in.nested("subject")
    val origin = if (subject.document.containsKey("generation")) IndexSubject.Publication(id(subject, "generation")) else IndexSubject.Head(subject.int("revision"))
    LegacySearch(in.intOption("rank"), vector(in.nested("vector"), Kind.Piece),
      PostingEvidence(in.text("owner"), id(in, "source"), origin, in.text("chunk"), in.long("terms"), in.long("count"), digest(in)))
  }
  def stage(row: Record): BsonDocument = row match {
    case r: Record.Piece => Doc("origin" -> id(r.id.origin), "id" -> id(r.id.id), "position" -> Doc.int(r.id.ordinal), "payload" -> payload(r.payload),
      "vector" -> vector(r.vector), "legacy" -> Doc.optional(r.legacySearch)(legacy))
    case r: Record.PieceLink => Doc("origin" -> id(r.origin), "id" -> id(r.id), "position" -> Doc.int(r.position), "passage" -> Doc.int(r.passageOrdinal))
    case _ => bad(row.kind)
  }
  def restore(kind: Kind, doc: BsonDocument): Record = {
    val in = Stored(Scratch, doc)
    try kind match {
      case Kind.Piece => Record.Piece(PieceId(id(in, "origin"), in.int("position"), id(in, "id")), payload(in.nested("payload")),
        vector(in.nested("vector"), kind), Option.unless(doc.get("legacy").isNull)(legacy(in.nested("legacy"))))
      case Kind.PieceLink => Record.PieceLink(id(in, "origin"), id(in, "id"), in.int("position"), in.int("passage"))
      case _ => bad(kind)
    } catch { case _: MongoFailure | _: IllegalArgumentException => bad(kind) }
  }
}
