package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, Stored}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.RuleId

/** Persist the inputs of the neutral seal mapping once, not editable copies of that mapping. */
private[mongodb] object MongoHeldRestoreRows {
  import HeldPiecesProof.{Binding, Fence, Pairs, Source}
  import HeldRestoreJournal.*

  private val collection = MongoHeldRestoreJournal.collection
  private def uuid(id: UUID) = Doc.text(id.toString)
  private def life(v: Incarnation) = Doc("epoch" -> Doc.long(v.epoch), "live" -> Doc.flag(v.live))
  private def head(v: ManifestHead) = Doc("version" -> Doc.text(v.pin.version), "pin" -> Doc.text(v.pin.id), "description" -> Doc.text(v.metadataRevision))
  private def pairs(v: Pairs) = Doc("size" -> Doc.int(v.count), "digest" -> Doc.text(v.digest))
  private def progress(v: StageProgress) = Doc("next" -> Doc.int(v.next), "digest" -> Doc.text(v.digest))
  private def binding(v: Binding): BsonDocument = {
    val s = v.source; val f = v.fence; val p = v.profile
    Doc("source" -> uuid(s.session), "birth" -> uuid(s.firstRevision), "owner" -> Doc.text(s.owner), "generation" -> uuid(s.generation),
      "revision" -> Doc.int(s.revision), "binding" -> uuid(s.revisionBinding),
      "lineage" -> Doc.optional(s.lineage)(l => Doc("id" -> uuid(l.id), "version" -> Doc.int(l.version))),
      "profile" -> Doc.text(p.profile), "policy" -> Doc.text(p.policy.toString), "space" -> Doc.text(p.embedding.id),
      "descriptor" -> Doc.text(p.embedding.json.noSpaces), "annotation" -> Doc.text(p.descriptor.noSpaces),
      "form" -> Doc.text(v.form.toString), "count" -> Doc.int(v.count), "rule" -> Doc.text(v.rule.name),
      "ruleRevision" -> Doc.int(v.rule.revision), "ruleHash" -> Doc.text(v.rule.specSha256),
      "enabled" -> Doc.flag(f.enabled), "target" -> Doc.optional(f.target)(t => Doc("profile" -> Doc.text(t.profile), "epoch" -> Doc.long(t.epoch))),
      "allowed" -> Doc.flag(f.consent.enabled), "consent" -> Doc.long(f.consent.epoch), "deployment" -> Doc.text(f.deployment),
      "life" -> life(f.incarnation), "head" -> Doc.optional(f.expected)(head))
  }
  private def rebuild(at: UUID, b: Binding, attrs: Pairs, digest: String): HeldPiecesProof.Seal =
    HeldPiecesWork.seal(b, HeldPiecesWork.Row(HeldPiecesJournal.Cursor(b.source.session, at, 0L, HeldPiecesJournal.Phase.Seal),
      b.source.generation, "", 0L, StageProgress(b.count, digest), attrs, "", 0, true, None))
  def document(id: String, r: Row): BsonDocument = {
    val seal = r.seal; val s = seal.request.target
    def token(t: StageToken): Boolean = t == StageToken(SessionProjection.piecesNamespace, s.source, s.incarnation, s.version, t.id)
    Check(seal == rebuild(seal.attempt, seal.binding, seal.pairs, seal.request.held.contentDigest) &&
      r.effective == seal.request.copy(target = s.copy(replaces = r.effective.target.replaces)) &&
      r.cursor.attempt == seal.attempt && r.cursor.session == seal.binding.source.session && r.description.forall(_ == s.description) &&
      r.stage.forall(x => token(x.stage)) && r.effective.target.replaces.forall(token) && r.receipt.forall(v => v == r.installed(v.life, v.head)),
      "conflict", "invalid held restore identity")
    Doc("_id" -> Doc.text(id), "attempt" -> uuid(r.cursor.attempt), "sequence" -> Doc.long(r.cursor.sequence), "phase" -> Doc.text(r.phase.toString),
      "binding" -> binding(seal.binding), "attributes" -> pairs(seal.pairs), "digest" -> Doc.text(seal.request.held.contentDigest),
      "replaces" -> Doc.optional(r.effective.target.replaces)(v => Doc.text(v.id)), "described" -> Doc.flag(r.description.nonEmpty),
      "pairs" -> pairs(r.pairs), "seek" -> Doc.optional(r.seek)(v => Doc("fixed" -> Doc.optional(v.fixed)(Doc.int), "tag" -> Doc.text(v.tag), "digest" -> Doc.text(v.digest))),
      "stage" -> Doc.optional(r.stage)(v => Doc.text(v.stage.id)), "append" -> progress(r.appended),
      "verification" -> Doc.optional(r.verification)(v => Doc("checked" -> Doc.int(v.checked), "sealed" -> Doc.flag(v.sealedVersion))),
      "receipt" -> Doc.optional(r.receipt)(v => Doc("life" -> life(v.life), "head" -> head(v.head))))
  }
  extension (r: Stored) {
    private def idAt(field: String): UUID = ContentRows.uuid(collection, field, r.text(field))
    private def opt[A](field: String)(decode: Stored => A): Option[A] =
      PublicationRows.nullable(collection, r, field) { case v: BsonDocument => decode(Stored(collection.name, v)); case _ => PublicationRows.broken(collection, field) }
  }
  private def readLife(r: Stored) = Incarnation(r.long("epoch"), r.flag("live"))
  private def readHead(r: Stored) = ManifestHead(ManifestPin(r.text("version"), r.text("pin")), r.text("description"))
  private def readPairs(r: Stored) = Pairs(r.int("size"), r.text("digest"))
  private def readBinding(r: Stored): Binding = {
    val s = Source(r.idAt("source"), r.idAt("birth"), r.text("owner"), r.idAt("generation"), r.int("revision"), r.idAt("binding"),
      r.opt("lineage")(l => SessionProjection.LineagePin(l.idAt("id"), l.int("version"))))
    val p = HeldPiecesWork.profile(r.text("profile"), r.text("space"), Wire.parse(r.text("descriptor")), r.text("policy"), Wire.parse(r.text("annotation")))
    val f = Fence(r.flag("enabled"), r.opt("target")(t => OwnerTarget(t.text("profile"), t.long("epoch"))),
      ChronicleIndexing.Eligibility(r.flag("allowed"), r.long("consent")), r.text("deployment"), readLife(r.nested("life")), r.opt("head")(readHead))
    Binding(s, p, ManifestVectorForm.valueOf(r.text("form")), RuleId(r.text("rule"), r.int("ruleRevision"), r.text("ruleHash")), r.int("count"), f)
  }
  def read(doc: BsonDocument): Row = {
    val r = Stored(collection.name, doc)
    val b = readBinding(r.nested("binding"))
    val seal = rebuild(r.idAt("attempt"), b, readPairs(r.nested("attributes")), r.text("digest"))
    val t = seal.request.target
    def token(id: String) = StageToken(SessionProjection.piecesNamespace, t.source, t.incarnation, t.version, id)
    val append = r.nested("append")
    val row = Row(Cursor(b.source.session, seal.attempt, r.long("sequence")), seal,
      seal.request.copy(target = t.copy(replaces = r.textOption("replaces").map(token))), Phase.valueOf(r.text("phase")),
      Option.when(r.flag("described"))(t.description), readPairs(r.nested("pairs")),
      r.opt("seek")(v => Seek(v.intOption("fixed"), v.text("tag"), v.text("digest"))), r.textOption("stage").map(id => RestoreToken(token(id))),
      StageProgress(append.int("next"), append.text("digest")), r.opt("verification")(v => SealProgress(v.int("checked"), v.flag("sealed"))), None)
    row.copy(receipt = r.opt("receipt")(v => row.installed(readLife(v.nested("life")), readHead(v.nested("head")))))
  }
}
