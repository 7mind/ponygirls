package chronicle.storage.mongodb

import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import java.time.Instant
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, Stored}

/** Typed scratch; the common envelope commits the wire frame and owns the key, links and block payloads. */
private[mongodb] object MongoTransferRegistryImportRows {
  private val Scratch = "registry stage"
  private def bad(kind: Kind): Nothing = throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  private def instant(t: Instant): BsonDocument = Doc("seconds" -> Doc.long(t.getEpochSecond), "nanos" -> Doc.int(t.getNano))
  private def instant(row: Stored): Instant = {
    val in = row.nested("at")
    val nanos = in.int("nanos")
    if (nanos < 0 || nanos >= 1000000000) throw MongoFailure.stored(Scratch, "at")
    Instant.ofEpochSecond(in.long("seconds"), nanos.toLong)
  }
  private def datum(v: Value): BsonDocument = v match {
    case Value.Opaque(bytes) => Doc("opaque" -> Doc.bytes(bytes.toArray))
    case Value.SemanticJson(json) => Doc("json" -> Doc.text(json.noSpaces))
    case Value.Blocked(form, ref) => Doc("form" -> Doc.int(form.ordinal), "length" -> Doc.long(ref.length), "sha" -> Doc.bytes(ref.sha256.bytes.toArray))
  }
  private def datum(in: Stored, kind: Kind): Value = {
    val v = in.nested("datum")
    if (v.document.containsKey("opaque")) Value.Opaque(v.bytes("opaque").toVector)
    else if (v.document.containsKey("json")) {
      val text = v.text("json")
      chronicle.PostgresTransferFrozenBudget.preflight(kind, text, window = false)
      Value.SemanticJson(io.circe.parser.parse(text).getOrElse(bad(kind)))
    } else {
      val form = ValueForm.values.lift(v.int("form")).getOrElse(bad(kind))
      Value.Blocked(form, ValueRef(v.long("length"), Digest(v.bytes("sha").toVector)))
    }
  }
  def stage(row: Record): BsonDocument = row match {
    case r: Record.Adoption => Doc("namespace" -> Doc.text(r.namespace), "position" -> Doc.long(r.position), "id" -> Doc.text(r.id),
      "datum" -> datum(r.document), "reported" -> Doc.flag(r.reported), "at" -> instant(r.adoptedAt))
    case r: Record.Space => Doc("id" -> Doc.text(r.id), "width" -> Doc.int(r.width), "datum" -> datum(r.descriptor))
    case r: Record.Profile => Doc("id" -> Doc.text(r.id), "space" -> Doc.text(r.space), "policy" -> Doc.text(r.policy), "datum" -> datum(r.descriptor))
    case r: Record.OwnerTarget => Doc("owner" -> Doc.text(r.owner), "profile" -> Doc.text(r.profile), "epoch" -> Doc.long(r.epoch))
    case r: Record.SpaceChange => Doc("id" -> Doc.long(r.id), "at" -> instant(r.changedAt), "profile" -> Doc.text(r.profile), "space" -> Doc.text(r.space),
      "earlierProfiles" -> Doc.int(r.earlierProfiles), "owners" -> Doc.int(r.owners), "jobsEnded" -> Doc.int(r.jobsEnded), "jobsQueued" -> Doc.int(r.jobsQueued),
      "failuresCarried" -> Doc.int(r.failuresCarried), "runsContinued" -> Doc.int(r.runsContinued), "chainsDropped" -> Doc.int(r.chainsDropped))
    case _ => bad(row.kind)
  }
  def restore(kind: Kind, document: BsonDocument): Record = {
    val in = Stored(Scratch, document)
    try kind match {
      case Kind.Adoption => Record.Adoption(in.text("namespace"), in.long("position"), in.text("id"), datum(in, kind), in.flag("reported"), instant(in))
      case Kind.Space => Record.Space(in.text("id"), in.int("width"), datum(in, kind))
      case Kind.Profile => Record.Profile(in.text("id"), in.text("space"), in.text("policy"), datum(in, kind))
      case Kind.OwnerTarget => Record.OwnerTarget(in.text("owner"), in.text("profile"), in.long("epoch"))
      case Kind.SpaceChange => Record.SpaceChange(in.long("id"), instant(in), in.text("profile"), in.text("space"), in.int("earlierProfiles"), in.int("owners"),
        in.int("jobsEnded"), in.int("jobsQueued"), in.int("failuresCarried"), in.int("runsContinued"), in.int("chainsDropped"))
      case _ => bad(kind)
    } catch { case _: MongoFailure | _: java.time.DateTimeException => bad(kind) }
  }
}
