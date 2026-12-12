package ponygirls.retrieval.mongodb

import java.nio.charset.StandardCharsets.UTF_8
import java.util.HexFormat
import org.bson.{BsonDocument, BsonNull, BsonString, BsonValue}
import ponygirls.mongodb.{Doc, MongoFailure, Query, Stored}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.RuleId

/** All keys below are ordered, delimited tuples. Origin keys are independent of the manifest
  * range receiving them. Only stage/description/identity discovery is scoped by incarnation. */
private[mongodb] object StagedKeys {
  def hex(text: String): String = HexFormat.of().formatHex(text.getBytes(UTF_8))
  private val OrdinalWidth = Long.MaxValue.toString.length
  def number(n: Long): String = {
    val digits = n.toString
    "0" * (OrdinalWidth - digits.length) + digits
  }
  def prefixCondition(key: String): BsonDocument = Doc("_id" -> Doc("$gte" -> Doc.text(key), "$lt" -> Doc.text(key + "~")))
  def prefix(key: String): Query = Query(prefixCondition(key))
  val ascending: BsonDocument = Doc("_id" -> Doc.int(1))
  def predecessor(prefix: String, at: String): Query =
    Query(Doc("_id" -> Doc("$gte" -> Doc.text(prefix), "$lte" -> Doc.text(at)))).sorted(Doc("_id" -> Doc.int(-1))).limited(1)
  def scan(key: String): Query = prefix(key).sorted(ascending)
  def seek(key: String, after: String): Query = Query(Doc("_id" -> Doc("$gt" -> Doc.text(after), "$lt" -> Doc.text(key + "~")))).sorted(ascending)
}

private[mongodb] final class StagedKeys(ns: String) {
  import StagedKeys.*
  val headPrefix = s"h/$ns/"
  val workPrefix = s"w/$ns/"
  val checkpoint = s"c/$ns"
  // Check all staged key families when there is no namespace binding, including a queue or checkpoint alone.
  def occupancy: Query = {
    val prefixes = Vector("a", "b", "d", "h", "i", "l", "p", "r", "s", "u", "w")
    val keys = Doc("_id" -> Doc.text(checkpoint)) +: prefixes.map(kind => prefixCondition(s"$kind/$ns/"))
    Query(Doc("$or" -> Doc.array(keys))).projected(Doc("_id" -> Doc.int(1)))
  }
  def head(source: String): String = headPrefix + hex(source)
  def life(source: String): String = s"l/$ns/${Keys.base64(source)}"
  private def subject(source: String, incarnation: Incarnation): String = s"$ns/${Keys.base64(source)}/${number(incarnation.epoch)}/"
  def stages(source: String, incarnation: Incarnation): String = "s/" + subject(source, incarnation)
  def stage(token: StageToken): String = stages(token.source, token.incarnation) + Keys.base64(token.id)
  def identities(source: String, incarnation: Incarnation): String = "i/" + subject(source, incarnation)
  def version(token: StageToken): String = version(token.source, token.incarnation, token.version)
  def version(source: String, incarnation: Incarnation, version: String): String = identities(source, incarnation) + Keys.base64(version)
  def descriptions(source: String, incarnation: Incarnation): String = "d/" + subject(source, incarnation)
  def description(token: DescriptionToken): String = descriptions(token.source, token.incarnation) + Keys.base64(token.request)
  def ranges(root: String): String = s"r/$ns/$root/"
  def range(root: String, first: Int): String = ranges(root) + number(first)
  def part(origin: String): String = s"p/$ns/$origin"
  def pieces(origin: String): String = s"b/$ns/$origin/"
  def piece(origin: String, slot: Int): String = pieces(origin) + number(slot)
  def seen(root: String): String = s"u/$ns/$root/"
  def seen(root: String, id: String): String = seen(root) + Keys.base64(id)
  val pairPrefix = s"a/$ns/"
  def pages(root: String): String = pairPrefix + root + "/"
  def page(root: String, first: Int): String = pages(root) + number(first)
  def stageWork(root: String): String = workPrefix + s"0/$root"
  def descriptionWork(root: String): String = workPrefix + s"1/$root"
  def detachWork(source: String, incarnation: Incarnation): String = workPrefix + "2/" + subject(source, incarnation)
}

private[mongodb] final case class WorkOrigin(at: java.time.Instant, purge: Boolean)

private[mongodb] object WorkOrigin {
  val Time = "originMillis"
  val Purge = "fromPurge"
  def of(row: Stored): WorkOrigin = WorkOrigin(java.time.Instant.ofEpochMilli(row.long(Time)), row.flag(Purge))
}

private[mongodb] object StagedDocuments {
  def row(key: String, fields: (String, BsonValue)*): BsonDocument = Doc(("_id" -> Doc.text(key)) +: fields*)
  def changed(value: Stored, fields: (String, BsonValue)*): BsonDocument = {
    val next = value.document.clone()
    fields.foreach((key, field) => next.put(key, field))
    next
  }
  def life(value: Incarnation): BsonDocument = Doc("epoch" -> Doc.long(value.epoch), "live" -> Doc.flag(value.live))
  def life(value: Stored): Incarnation = Incarnation(value.long("epoch"), value.flag("live"))
  def pin(value: ManifestPin): BsonDocument = Doc("version" -> Doc.text(value.version), "id" -> Doc.text(value.id))
  def pin(value: Stored): ManifestPin = ManifestPin(value.text("version"), value.text("id"))
  def head(value: ManifestHead): BsonDocument = Doc("pin" -> pin(value.pin), "revision" -> Doc.text(value.metadataRevision))
  def head(value: Stored): ManifestHead = ManifestHead(pin(value.nested("pin")), value.text("revision"))
  def authority(value: ManifestAuthority): BsonDocument = Doc("build" -> Doc.text(value.build), "claim" -> Doc.optional(value.claim)(Doc.text))
  def authority(value: Stored): ManifestAuthority = ManifestAuthority(value.text("build"), value.textOption("claim"))
  def rule(value: RuleId): BsonDocument = Doc("name" -> Doc.text(value.name), "revision" -> Doc.int(value.revision), "digest" -> Doc.text(value.specSha256))
  def rule(value: Stored): RuleId = RuleId(value.text("name"), value.int("revision"), value.text("digest"))
  def mode(value: ManifestMode): BsonValue = value match {
    case ManifestMode.WordsOnly => Doc.text("words")
    case ManifestMode.Vectors(profile, form) =>
      val s = profile.space
      Doc("form" -> Doc.text(form.toString), "policy" -> Doc.text(profile.policy), "model" -> Doc.text(s.model),
        "revision" -> Doc.text(s.revision), "dimensions" -> Doc.int(s.dimensions), "send" -> Doc.flag(s.sendDimensions),
        "query" -> Doc.text(s.queryPrefix), "document" -> Doc.text(s.documentPrefix), "normalization" -> Doc.text(s.normalization))
  }
  def mode(value: Stored, field: String): ManifestMode = value.document.get(field) match {
    case text: BsonString if text.getValue == "words" => ManifestMode.WordsOnly
    case d: BsonDocument =>
      val s = Stored(value.collection, d)
      val space = EmbeddingSpace(s.text("model"), s.text("revision"), s.int("dimensions"), s.flag("send"), s.text("query"),
        s.text("document"), s.text("normalization"))
      val form = ManifestVectorForm.values.find(_.toString == s.text("form")).getOrElse(throw MongoFailure.stored(value.collection, "form"))
      ManifestMode.Vectors(RetrievalProfile(space, s.text("policy")), form)
    case _ => throw MongoFailure.stored(value.collection, field)
  }
  def descriptionToken(value: DescriptionToken): BsonDocument = Doc("namespace" -> Doc.text(value.namespace), "source" -> Doc.text(value.source),
    "incarnation" -> life(value.incarnation), "request" -> Doc.text(value.request))
  def descriptionToken(s: Stored): DescriptionToken = DescriptionToken(s.text("namespace"), s.text("source"), life(s.nested("incarnation")), s.text("request"))
  def stageToken(value: StageToken): BsonDocument = Doc("namespace" -> Doc.text(value.namespace), "source" -> Doc.text(value.source),
    "incarnation" -> life(value.incarnation), "version" -> Doc.text(value.version), "id" -> Doc.text(value.id))
  def stageToken(s: Stored): StageToken = StageToken(s.text("namespace"), s.text("source"), life(s.nested("incarnation")), s.text("version"), s.text("id"))
  def vectors(identity: Stored): Option[ManifestMode.Vectors] = {
    val bound = if (identity.document.containsKey("held")) mode(identity.nested("held"), "vectors") else mode(identity, "mode")
    bound match {
      case v: ManifestMode.Vectors => Some(v)
      case ManifestMode.WordsOnly => None
    }
  }
  def held(value: HeldPublication): BsonDocument = Doc("namespace" -> Doc.text(value.namespace), "source" -> Doc.text(value.source),
    "incarnation" -> life(value.incarnation), "pin" -> pin(value.pin), "owners" -> Doc.texts(value.owners.toVector.sorted),
    "admissionOwner" -> Doc.optional(value.admissionOwner)(Doc.text), "rule" -> rule(value.rule), "vectors" -> mode(value.vectors),
    "count" -> Doc.int(value.chunkCount), "digest" -> Doc.text(value.contentDigest))
  def held(value: Stored): HeldPublication = {
    val binding = mode(value, "vectors") match {
      case v: ManifestMode.Vectors => v
      case _ => throw MongoFailure.stored(value.collection, "vectors")
    }
    HeldPublication(value.text("namespace"), value.text("source"), life(value.nested("incarnation")), pin(value.nested("pin")),
      value.texts("owners").toSet, value.textOption("admissionOwner"), rule(value.nested("rule")), binding, value.int("count"), value.text("digest"))
  }
  def restoreSpec(token: StageToken, stage: Stored): Option[RestoreSpec] = {
    val identity = stage.nested("identity")
    Option.when(identity.document.containsKey("held")) {
      val attempt = stage.nested("attempt")
      val target = StageSpec(token.source, token.incarnation, token.version, Fields.nested(attempt, "expected").map(head),
        authority(attempt.nested("authority")), rule(identity.nested("rule")), mode(identity, "mode"), identity.int("count"),
        descriptionToken(attempt.nested("description")), identity.texts("owners").toSet, identity.textOption("admissionOwner"),
        Option.when(attempt.document.containsKey("parent"))(pin(attempt.nested("parent"))), identity.text("digest"),
        Fields.nested(attempt, "replaces").map(stageToken))
      RestoreSpec(target, held(identity.nested("held")), attempt.text("checkpoint"))
    }
  }
  def immutable(s: StageSpec, publication: Option[HeldPublication]): BsonDocument = {
    val doc = Doc("rule" -> rule(s.rule), "mode" -> mode(s.mode), "count" -> Doc.int(s.chunkCount),
      "owners" -> Doc.texts(s.owners.toVector.sorted), "admissionOwner" -> Doc.optional(s.admissionOwner)(Doc.text), "digest" -> Doc.text(s.contentDigest))
    publication.foreach(p => doc.append("held", held(p)))
    doc
  }
  def attempt(s: StageSpec, checkpoint: Option[String]): BsonDocument = {
    val doc = Doc("expected" -> Doc.optional(s.expected)(head), "authority" -> authority(s.authority),
      "description" -> descriptionToken(s.description), "replaces" -> Doc.optional(s.replaces)(stageToken))
    s.parent.foreach(p => doc.append("parent", pin(p)))
    checkpoint.foreach(p => doc.append("checkpoint", Doc.text(p)))
    doc
  }
  def ordinal(piece: Stored): HeldOrdinal = Option(piece.document.get("legacyOrdinal")) match {
    case None => HeldOrdinal.Dense
    case Some(_: BsonNull) => HeldOrdinal.Legacy(None)
    case Some(n) if n.isInt32 && n.asInt32().getValue >= 0 => HeldOrdinal.Legacy(Some(n.asInt32().getValue))
    case _ => throw MongoFailure.stored(piece.collection, "legacyOrdinal")
  }
  def progress(p: StageProgress): BsonDocument = Doc("next" -> Doc.int(p.next), "digest" -> Doc.text(p.digest))
  def progress(s: Stored): StageProgress = StageProgress(s.int("next"), s.text("digest"))
  def attrs(pairs: Vector[ProjectionAttribute]): BsonValue = Doc.array(pairs.map(p => Doc("k" -> Doc.text(p.key.value), "v" -> Doc.text(p.value.value))))
  def measuredAttrs(pairs: Vector[ProjectionAttribute]): BsonValue = Doc.array(pairs.map(SourceDoc.attributeDocument))
  def attrs(s: Stored, name: String): Vector[ProjectionAttribute] = Fields.documents(s, name).map(p => ProjectionAttribute(AttributeKey.parse(p.text("k")), AttributeValue(p.text("v"))))
  def header(value: ManifestDescription): BsonDocument = Doc("audience" -> Doc.texts(value.audience.toVector.sorted),
    "eligible" -> Doc.flag(value.eligible), "archived" -> Doc.flag(value.archived), "expires" -> Doc.optional(value.expiresAt)(s => Doc.text(s.value.bigDecimal.stripTrailingZeros.toPlainString)))
  def header(s: Stored): ManifestDescription = ManifestDescription(Vector.empty, s.texts("audience").toSet, s.flag("eligible"), s.flag("archived"),
    s.textOption("expires").map(x => EpochSeconds(BigDecimal(x))))
  def target(value: DescriptionTarget): BsonDocument = value match {
    case DescriptionTarget.Refresh(expected) => Doc("expected" -> head(expected))
    case DescriptionTarget.Install(version, expected, owners) =>
      Doc("version" -> Doc.text(version), "expected" -> Doc.optional(expected)(head), "owners" -> Doc.texts(owners.toVector.sorted))
  }
  def chunk(s: Stored): InputChunk = {
    val body = s.text("body")
    val p = s.nested("provenance")
    val segments = if (s.flag("defaultSegments")) Vector(body) else s.texts("segments")
    InputChunk(s.text("chunk"), body, ChunkProvenance(p.text("field"), p.textOption("pointer"), p.intOption("start"), p.intOption("end")), segments)
  }
  def payload(c: InputChunk): Vector[(String, BsonValue)] = {
    val p = c.provenance
    val default = c.segments == Vector(c.text)
    Vector("chunk" -> Doc.text(c.id), "body" -> Doc.text(c.text), "defaultSegments" -> Doc.flag(default),
      "segments" -> Doc.texts(if (default) Vector.empty else c.segments),
      "provenance" -> Doc("field" -> Doc.text(p.field), "pointer" -> Doc.optional(p.pointer)(Doc.text), "start" -> Doc.optional(p.start)(Doc.int),
        "end" -> Doc.optional(p.end)(Doc.int)))
  }
}
