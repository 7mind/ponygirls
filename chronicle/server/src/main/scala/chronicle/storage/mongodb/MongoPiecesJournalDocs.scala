package chronicle.storage.mongodb

import chronicle.PiecesPreparationJournal.*
import java.util.UUID
import org.bson.{BsonDocument, BsonNull, BsonValue}
import ponygirls.mongodb.{Doc, Index, Stored}
import ponygirls.retrieval.*

private[mongodb] object MongoPiecesJournalDocs {
  val Open = "open"
  val Visible = "visible"
  val Replacement = "replacement"
  val ByOpen = Index("openAttempt", Doc(Open -> Doc.int(1), "_id" -> Doc.int(1)), unique = false)
  val ByVisible = Index("visibleAttempt", Doc(Visible -> Doc.int(1), "_id" -> Doc.int(1)), unique = false)
  val ByReplacement = Index("replacementAttempt", Doc(Replacement -> Doc.int(1), "_id" -> Doc.int(1)), unique = false)
  val collection = Collection("ch_pieces_preparation", Vector(ByOpen, ByVisible, ByReplacement))
  def id(key: Key, number: Int): String = Keys.of(Keys.id(key.session), Keys.id(key.candidate), Keys.number(number))
  def replacementKey(fill: Boolean, version: String, life: Incarnation): String =
    Keys.of(Keys.text(if (fill) "fill" else "claim"), Keys.text(version), Keys.text(life.epoch.toString), Keys.text(life.live.toString))

  private def uuid(value: UUID): BsonValue = Doc.text(value.toString)
  private def life(i: Incarnation): BsonDocument = Doc("epoch" -> Doc.long(i.epoch), "live" -> Doc.flag(i.live))
  private def pin(p: ManifestPin): BsonDocument = Doc("version" -> Doc.text(p.version), "id" -> Doc.text(p.id))
  private def head(h: ManifestHead): BsonDocument = Doc("pin" -> pin(h.pin), "metadata" -> Doc.text(h.metadataRevision))
  private def indexed(i: Indexed): BsonDocument = Doc("life" -> life(i.incarnation), "expected" -> Doc.optional(i.expected)(head),
    "form" -> Doc.text(i.form.toString), "digest" -> Doc.text(i.digest), "pairCount" -> Doc.int(i.pairCount),
    "pairDigest" -> Doc.text(i.pairDigest), "carryParent" -> Doc.optional(i.carryParent)(pin))
  private def origin(o: Origin): BsonDocument = o match {
    case Origin.Claimed(job, run, fence, staged) =>
      Doc("kind" -> Doc.text("claim"), "job" -> uuid(job), "run" -> uuid(run), "fence" -> Doc.long(fence), "staged" -> Doc.text(staged))
    case Origin.PublishedFill => Doc("kind" -> Doc.text("fill"))
  }
  private def binding(b: Binding): BsonDocument = Doc("origin" -> origin(b.origin), "owner" -> Doc.text(b.owner), "target" -> Doc.long(b.targetEpoch),
    "indexing" -> Doc.long(b.indexingEpoch), "profile" -> Doc.text(b.profile), "revision" -> Doc.int(b.revision), "binding" -> uuid(b.revisionBinding),
    "pointer" -> Doc.optional(b.pointer)(uuid), "count" -> Doc.int(b.count), "indexed" -> Doc.optional(b.indexed)(indexed))
  private def receipt(r: Receipt): BsonDocument = r match {
    case Receipt.Installed(p) => Doc("kind" -> Doc.text("installed"), "pin" -> pin(p))
    case Receipt.NotIndexed(detached, remaining) => Doc("kind" -> Doc.text("omitted"), "remaining" -> life(remaining),
      "detached" -> Doc.optional(detached)(d => Doc("life" -> life(d.incarnation), "pin" -> Doc.optional(d.pin)(pin))))
  }
  def document(a: Attempt): BsonDocument = {
    // Receipt rows are witnesses, never replacement anchors. An abandoned draft may still own a stage.
    val replace = Option.when(a.receipt.isEmpty)(a.stage).flatten.map(t => replacementKey(a.binding.origin == Origin.PublishedFill, t.version, t.incarnation))
    Doc("_id" -> Doc.text(id(a.key, a.number)), Open -> Doc.flag(a.open), Visible -> Doc.flag(a.state != State.Abandoned),
      Replacement -> Doc.optional(replace)(Doc.text), "binding" -> binding(a.binding), "state" -> Doc.text(a.state.toString),
      "reason" -> Doc.optional(a.reason)(r => Doc.text(r.toString)), "description" -> Doc.optional(a.description)(d => Doc.text(d.request)),
      "stage" -> Doc.optional(a.stage)(s => Doc.text(s.id)), "pairs" -> Doc.int(a.pairs), "appended" -> Doc.int(a.appended.next),
      "appendDigest" -> Doc.text(a.appended.digest), "checked" -> Doc.int(a.checked), "receipt" -> Doc.optional(a.receipt)(receipt))
  }

  private def broken(field: String): Nothing = ContentRows.broken(collection, field)
  private def uuid(field: String, text: String): UUID = ContentRows.uuid(collection, field, text)
  private def nested(r: Stored, field: String): Option[Stored] = r.document.get(field) match {
    case _: BsonNull => None
    case _ => Some(r.nested(field))
  }
  private def enumeration[A](field: String, parse: String => A)(value: String): A =
    try parse(value) catch { case _: IllegalArgumentException => broken(field) }
  private def life(r: Stored): Incarnation = Incarnation(r.long("epoch"), r.flag("live"))
  private def pin(r: Stored): ManifestPin = ManifestPin(r.text("version"), r.text("id"))
  private def head(r: Stored): ManifestHead = ManifestHead(pin(r.nested("pin")), r.text("metadata"))
  private def indexed(r: Stored): Indexed = Indexed(life(r.nested("life")), nested(r, "expected").map(head),
    enumeration("form", ManifestVectorForm.valueOf)(r.text("form")), r.text("digest"), r.int("pairCount"), r.text("pairDigest"),
    nested(r, "carryParent").map(pin))
  private def origin(r: Stored): Origin = r.text("kind") match {
    case "claim" => Origin.Claimed(uuid("job", r.text("job")), uuid("run", r.text("run")), r.long("fence"), r.text("staged"))
    case "fill" => Origin.PublishedFill
    case _ => broken("origin.kind")
  }
  private def binding(r: Stored): Binding = Binding(origin(r.nested("origin")), r.text("owner"), r.long("target"), r.long("indexing"), r.text("profile"),
    r.int("revision"), uuid("binding", r.text("binding")), r.textOption("pointer").map(uuid("pointer", _)), r.int("count"), nested(r, "indexed").map(indexed))
  private def receipt(r: Stored): Receipt = r.text("kind") match {
    case "installed" => Receipt.Installed(pin(r.nested("pin")))
    case "omitted" => Receipt.NotIndexed(nested(r, "detached").map(d => Detached(life(d.nested("life")), nested(d, "pin").map(pin))), life(r.nested("remaining")))
    case _ => broken("receipt.kind")
  }
  def attempt(doc: BsonDocument): Attempt = {
    val r = Stored(collection.name, doc)
    val parts = ContentRows.parts(collection, r.id, 3)
    val key = Key(uuid("_id", parts(0)), uuid("_id", parts(1)))
    val b = binding(r.nested("binding"))
    val state = enumeration("state", State.valueOf)(r.text("state"))
    val a = Attempt(key, ContentRows.int(collection, parts(2)), b, state, r.textOption("reason").map(enumeration("reason", Reason.valueOf)),
      None, None, r.int("pairs"), StageProgress(r.int("appended"), r.text("appendDigest")), r.int("checked"), nested(r, "receipt").map(receipt))
    val ns = chronicle.SessionProjection.piecesNamespace
    def incarnation(field: String): Incarnation = b.indexed.map(_.incarnation).getOrElse(broken(field))
    a.copy(description = r.textOption("description").map(request => DescriptionToken(ns, key.session.toString, incarnation("description"), request)),
      stage = r.textOption("stage").map(id => StageToken(ns, key.session.toString, incarnation("stage"), a.version.getOrElse(broken("stage")), id)))
  }
}
