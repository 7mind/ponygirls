package chronicle.storage.clickhouse

import chronicle.PiecesPreparationJournal.*
import chronicle.SessionProjection
import io.circe.{Json, JsonObject}
import ponygirls.clickhouse.{Columns, Row}
import ponygirls.retrieval.*

private[clickhouse] object ClickHousePiecesJournalRows extends RowCodec[Attempt] {
  import Json.{fromBoolean as flag, fromInt as num, fromLong as whole, fromString as text, obj}
  import Stored.{broken, fields, maybe, parts, id}

  val kind: Kind = ChronicleKinds.PiecesPrep
  val seek: Kind = ChronicleKinds.PiecesPrepOpen
  val Open = "open"
  def replacement(fill: Boolean, version: String, life: Incarnation): String = s"replace/$fill/${life.epoch}/${life.live}/$version"
  def key(k: Key, number: Int): String = kind.key(k.session, k.candidate, number)
  def lookup(a: Attempt): Set[String] = {
    val open = Option.when(a.open)(Open)
    val anchor = a.stage.filter(_ => a.receipt.isEmpty).map(t => replacement(a.binding.origin == Origin.PublishedFill, t.version, t.incarnation))
    (open.toSet ++ anchor).map(seek.key(a.key.session, a.key.candidate, _, a.number))
  }
  def pointer(lookup: String, a: Attempt): Row = Row(seek.name, lookup, key(a.key, a.number), Columns.empty)

  private def optional[A](value: Option[A])(encode: A => Json): Json = value.fold(Json.Null)(encode)
  private def life(i: Incarnation): Json = obj("epoch" -> whole(i.epoch), "live" -> flag(i.live))
  private def pin(p: ManifestPin): Json = obj("version" -> text(p.version), "id" -> text(p.id))
  private def head(h: ManifestHead): Json = obj("pin" -> pin(h.pin), "metadata" -> text(h.metadataRevision))
  private def indexed(i: Indexed): Json = obj("life" -> life(i.incarnation), "expected" -> optional(i.expected)(head),
    "form" -> text(i.form.toString), "digest" -> text(i.digest), "pairCount" -> num(i.pairCount), "pairDigest" -> text(i.pairDigest),
    "carryParent" -> optional(i.carryParent)(pin))
  private def origin(o: Origin): Json = o match {
    case Origin.Claimed(job, run, fence, staged) =>
      obj("kind" -> text("claim"), "job" -> text(job.toString), "run" -> text(run.toString), "fence" -> whole(fence), "staged" -> text(staged))
    case Origin.PublishedFill => obj("kind" -> text("fill"))
  }
  private def binding(b: Binding): Json = obj("origin" -> origin(b.origin), "owner" -> text(b.owner), "target" -> whole(b.targetEpoch),
    "indexing" -> whole(b.indexingEpoch), "profile" -> text(b.profile), "revision" -> num(b.revision), "binding" -> text(b.revisionBinding.toString),
    "pointer" -> maybe(b.pointer.map(_.toString)), "count" -> num(b.count), "indexed" -> optional(b.indexed)(indexed))
  private def receipt(r: Receipt): Json = r match {
    case Receipt.Installed(p) => obj("kind" -> text("installed"), "pin" -> pin(p))
    case Receipt.NotIndexed(detached, remaining) => obj("kind" -> text("omitted"), "remaining" -> life(remaining),
      "detached" -> optional(detached)(d => obj("life" -> life(d.incarnation), "pin" -> optional(d.pin)(pin))))
  }
  def row(a: Attempt): Row = Row(kind.name, key(a.key, a.number), obj("binding" -> binding(a.binding), "state" -> text(a.state.toString),
    "reason" -> maybe(a.reason.map(_.toString)), "description" -> maybe(a.description.map(_.request)), "stage" -> maybe(a.stage.map(_.id)),
    "pairs" -> num(a.pairs), "appended" -> num(a.appended.next), "appendDigest" -> text(a.appended.digest), "checked" -> num(a.checked),
    "receipt" -> optional(a.receipt)(receipt)).noSpaces, Columns.empty)

  private def nested(r: JsonObject, name: String): JsonObject = r(name).flatMap(_.asObject).getOrElse(broken(kind))
  private def nestedOption(r: JsonObject, name: String): Option[JsonObject] =
    Option.unless(r(name).getOrElse(broken(kind)).isNull)(nested(r, name))
  private def enumeration[A](parse: String => A)(value: String): A =
    try parse(value) catch { case _: IllegalArgumentException => broken(kind) }
  private object Decode {
    import Stored.*
    def life(r: JsonObject): Incarnation = Incarnation(r.whole(kind, "epoch"), r.flag(kind, "live"))
    def pin(r: JsonObject): ManifestPin = ManifestPin(r.text(kind, "version"), r.text(kind, "id"))
    def head(r: JsonObject): ManifestHead = ManifestHead(pin(nested(r, "pin")), r.text(kind, "metadata"))
    def indexed(r: JsonObject): Indexed = Indexed(life(nested(r, "life")), nestedOption(r, "expected").map(head),
      enumeration(ManifestVectorForm.valueOf)(r.text(kind, "form")), r.text(kind, "digest"), r.number(kind, "pairCount"), r.text(kind, "pairDigest"),
      nestedOption(r, "carryParent").map(pin))
    def origin(r: JsonObject): Origin = r.text(kind, "kind") match {
      case "claim" => Origin.Claimed(r.id(kind, "job"), r.id(kind, "run"), r.whole(kind, "fence"), r.text(kind, "staged"))
      case "fill" => Origin.PublishedFill
      case _ => broken(kind)
    }
    def binding(r: JsonObject): Binding = Binding(origin(nested(r, "origin")), r.text(kind, "owner"), r.whole(kind, "target"),
      r.whole(kind, "indexing"), r.text(kind, "profile"), r.number(kind, "revision"), r.id(kind, "binding"), r.maybeText(kind, "pointer").map(id(kind, _)),
      r.number(kind, "count"), nestedOption(r, "indexed").map(indexed))
    def receipt(r: JsonObject): Receipt = r.text(kind, "kind") match {
      case "installed" => Receipt.Installed(pin(nested(r, "pin")))
      case "omitted" => Receipt.NotIndexed(nestedOption(r, "detached").map(d => Detached(life(nested(d, "life")), nestedOption(d, "pin").map(pin))), life(nested(r, "remaining")))
      case _ => broken(kind)
    }
    def attempt(row: Row): Attempt = {
      val p = parts(kind, row.key)
      val k = Key(id(kind, p(0)), id(kind, p(1)))
      val r = fields(kind, row.body)
      val b = binding(nested(r, "binding"))
      val ns = SessionProjection.piecesNamespace
      def incarnation: Incarnation = b.indexed.map(_.incarnation).getOrElse(broken(kind))
      val a = Attempt(k, p(2).toIntOption.filter(_ > 0).getOrElse(broken(kind)), b, enumeration(State.valueOf)(r.text(kind, "state")),
        r.maybeText(kind, "reason").map(enumeration(Reason.valueOf)), r.maybeText(kind, "description").map(DescriptionToken(ns, k.session.toString, incarnation, _)),
        None, r.number(kind, "pairs"), StageProgress(r.number(kind, "appended"), r.text(kind, "appendDigest")), r.number(kind, "checked"),
        nestedOption(r, "receipt").map(receipt))
      if (key(k, a.number) != row.key) broken(kind)
      a.copy(stage = r.maybeText(kind, "stage").map(StageToken(ns, k.session.toString, incarnation, a.version.getOrElse(broken(kind)), _)))
    }
  }
  def value(row: Row): Attempt = Decode.attempt(row)
}
