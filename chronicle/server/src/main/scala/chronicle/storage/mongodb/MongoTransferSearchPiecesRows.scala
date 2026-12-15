package chronicle.storage.mongodb

import chronicle.{PiecesPreparationJournal, SessionProjection, Wire}
import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.{Run as WireRun, *}
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, Stored}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import io.circe.Json

private[mongodb] object MongoTransferSearchPiecesRows {
  import MongoTransferSearchHeadsRows.{attributes, fail, located, need}
  val namespace = SessionProjection.piecesNamespace
  val Namespace = "namespace"
  val kinds = MongoTransferSearchHeadsRows.kinds
  val Initial = Incarnation.Initial.epoch
  private val scratch = "search pieces stage"
  private val provenance = ChunkProvenance("piece", None, None, None)
  private val provenanceValue = Value.SemanticJson(Json.obj("field" -> Json.fromString(provenance.field),
    "pointer" -> Json.Null, "start" -> Json.Null, "end" -> Json.Null))
  val NoProduct = MongoTransferKindSeam.Cost(0L, 0L, 0L, 0L)

  def owns(r: Record): Boolean = kinds(r.kind) && key(r).parts.head == Part.Text(namespace)
  def expectation(session: UUID): Key = Key(Kind.IndexExpectation, Vector(Part.Text(namespace), Part.Id(session)))
  def index(session: UUID, candidate: UUID, version: String): IndexId = IndexId(namespace, session, IndexSubject.Publication(candidate), version)
  def installation(id: IndexId): Key = MongoTransferSearchHeadsRows.installationKey(id)
  def candidate(id: IndexId, at: Key): UUID = id.subject match {
    case IndexSubject.Publication(g) if id.namespace == namespace && id.version.startsWith(s"$g.") &&
        id.version.stripPrefix(s"$g.").matches("[0-9a-f]{64}") => g
    case _ => fail(at, Refusal.InvalidRecord)
  }
  def form(value: HeldVectorForm): ManifestVectorForm = value match {
    case HeldVectorForm.Float32 => ManifestVectorForm.Float32
    case HeldVectorForm.Float16 => ManifestVectorForm.Float16
  }
  def form(value: ManifestVectorForm): HeldVectorForm = value match {
    case ManifestVectorForm.Float32 => HeldVectorForm.Float32
    case ManifestVectorForm.Float16 => HeldVectorForm.Float16
  }
  def omit(value: Omission): PiecesPreparationJournal.Reason = PiecesPreparationJournal.Reason.valueOf(value.toString)
  def permitInline(r: Record): Unit = {
    val at = key(r)
    values(r).foreach { (f, v) =>
      v match {
        case Value.Blocked(_, _) => fail(at, Refusal.Limit)
        case Value.Opaque(raw) => need(valueForm(r.kind, f) == ValueForm.Opaque && raw.size <= BlockBytes, at, Refusal.InvalidBytes)
        case Value.SemanticJson(json) => need(valueForm(r.kind, f) == ValueForm.SemanticJson && canonicalJson(json).size <= BlockBytes, at, Refusal.InvalidBytes)
      }
    }
  }
  def pairs(d: Description, at: Key): Vector[ProjectionAttribute] = {
    val ps = attributes(d, at)
    need(ps.sorted(using ProjectionAttribute.ordering) == ps, at, Refusal.ManifestMismatch)
    ps
  }
  def chunk(r: Record.IndexPiece): InputChunk = {
    val at = key(r)
    val body = r.body match {
      case Value.Opaque(raw) =>
        try UTF_8.newDecoder().decode(ByteBuffer.wrap(raw.toArray)).toString
        catch { case _: java.nio.charset.CharacterCodingException => fail(at, Refusal.InvalidBytes) }
      case _ => fail(at, Refusal.InvalidBytes)
    }
    need(r.provenance == provenanceValue, at, Refusal.ManifestMismatch)
    val segments = r.segments match {
      case Value.SemanticJson(json) => json.asArray.getOrElse(fail(at, Refusal.InvalidRecord)).map { j =>
        j.asString.filter(UTF_8.newEncoder().canEncode).getOrElse(fail(at, Refusal.InvalidBytes))
      }
      case _ => fail(at, Refusal.InvalidBytes)
    }
    need(segments.size == 3 && segments.head == body, at, Refusal.ManifestMismatch)
    InputChunk.withSegments(r.id, body, provenance, segments)
  }
  def ordinal(r: Record.IndexPiece): HeldOrdinal = if (r.legacyTie) HeldOrdinal.Legacy(r.rank) else HeldOrdinal.Dense
  def vector(r: Record.IndexPiece): Vector[Int] = r.vector match {
    case VectorBits.Present(width, bits) if width == bits.size && width > 0 && width <= Vectors.maxDimensions => bits
    case _ => fail(key(r), Refusal.InvalidRecord)
  }
  def restorePiece(r: Record.IndexPiece, mode: ManifestMode.Vectors): RestorePiece = {
    val at = key(r)
    val xs = vector(r).map(java.lang.Float.intBitsToFloat)
    need(xs.size == mode.profile.space.dimensions && xs.forall(_.isFinite) && xs.exists(_ != 0f), at, Refusal.InvalidRecord)
    if (mode.form == ManifestVectorForm.Float16) need(xs.forall(x => java.lang.Float.floatToRawIntBits(x) ==
      java.lang.Float.floatToRawIntBits(java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x)))), at, Refusal.InvalidRecord)
    RestorePiece(chunk(r), ordinal(r), Some(xs.iterator.map(_.toDouble).toList))
  }
  def posting(id: IndexId, piece: PieceId, owner: String, c: InputChunk): PostingEvidence =
    PostingEvidence.fromWords(owner, id.session, IndexSubject.Publication(piece.origin), c.id,
      LexicalRule.analyze(c.segments).postings.map(t => CountedWord(t.term.text, t.frequency)))
  def piece(id: IndexId, slot: Int, ref: PieceId, owner: String, c: InputChunk, ordinal: HeldOrdinal, vector: Vector[Int]): Record.IndexPiece = {
    val (legacy, rank) = ordinal match {
      case HeldOrdinal.Dense => false -> None
      case HeldOrdinal.Legacy(n) => true -> n
    }
    Record.IndexPiece(id, slot, c.id, Some(ref), rank, legacy, VectorBits.Present(vector.size, vector), Value.Opaque(utf8(c.text)),
      provenanceValue, Value.SemanticJson(Json.fromValues(c.segments.map(Json.fromString))), posting(id, ref, owner, c))
  }
  def admissible(row: Record): Unit = located(key(row)) {
    val at = key(row)
    val limit = RetrievalUnit.MaxManifestPieces
    permitInline(row)
    row match {
      case r: Record.IndexExpectation =>
        need(r.incarnation >= Initial, at, Refusal.InvalidRecord)
        // An epoch never decreases: a life above the measured cap cannot be carried by any action of an operator.
        need(r.incarnation <= MongoTransferSearchLives.MaxEpoch, at, Refusal.Limit)
        need(r.owner.exists(o => o.nonEmpty && RetrievalChecks.idWithinBound(o)), at, Refusal.InvalidRecord)
        r.installation.foreach(i => need(r.live && i.session == r.session && r.publication.contains(candidate(i, at)), at, Refusal.InvalidRecord))
        r.description.foreach(pairs(_, at))
      case r: Record.IndexInstallation =>
        val gen = candidate(r.id, at)
        need(r.incarnation >= Initial, at, Refusal.InvalidRecord)
        // The installation's life is its expectation's (the frozen census and the staged validation bind them), so it is capped as that is.
        need(r.incarnation <= MongoTransferSearchLives.MaxEpoch, at, Refusal.Limit)
        need(Set(InstallationState.Installed, InstallationState.Held)(r.state), at, Refusal.UnrepresentableStaging)
        need(r.rule == LexicalRule.id && r.id.version == s"$gen.${r.projectionDigest.hex}", at, Refusal.ManifestMismatch)
        need(r.owners.size == 1 && r.admissionOwner == r.owners.headOption && r.profile.nonEmpty && r.space.nonEmpty && r.vectorForm.nonEmpty, at, Refusal.InvalidRecord)
        need(r.pieceCount >= 0 && r.pieceCount <= limit, at, Refusal.Limit)
        val b = r.binding.getOrElse(fail(at, Refusal.InvalidRecord))
        need(b.previous.isEmpty, at, Refusal.UnrepresentableStaging)
        need(b.revision.session == r.id.session && b.revision.revision > 0 && b.resumed.nonEmpty == b.fence.nonEmpty &&
          b.appended == r.pieceCount && b.checked == r.pieceCount && b.appendedDigest.contains(r.projectionDigest), at, Refusal.ManifestMismatch)
        pairs(r.description, at)
      case r: Record.IndexPiece =>
        candidate(r.installation, at)
        val ref = r.piece.getOrElse(fail(at, Refusal.MissingLink))
        need(r.slot >= 0 && r.slot < limit && ref.id.toString == r.id && ref.ordinal >= 0 && r.rank.forall(_ >= 0) &&
          (r.legacyTie || r.rank.isEmpty), at, Refusal.InvalidDensity)
        vector(r)
        need(posting(r.installation, ref, r.postings.owner, chunk(r)) == r.postings, at, Refusal.InvalidPosting)
      case _ => fail(at, Refusal.UnrepresentableStaging)
    }
  }

  def opt[A](in: Stored, f: String)(read: Stored => A): Option[A] = Option.unless(in.document.get(f).isNull)(read(in.nested(f)))
  def id(value: UUID) = Doc.text(value.toString)
  def id(in: Stored, f: String): UUID = UUID.fromString(in.text(f))
  def optId(in: Stored, f: String): Option[UUID] = in.textOption(f).map(UUID.fromString)
  def sha(value: Digest) = Doc.bytes(value.bytes.toArray)
  def sha(in: Stored, f: String): Digest = Digest(in.bytes(f).toVector)
  def name(i: IndexId): BsonDocument = Doc("session" -> id(i.session), "candidate" -> id(candidate(i, installation(i))), "version" -> Doc.text(i.version))
  def name(in: Stored): IndexId = index(id(in, "session"), id(in, "candidate"), in.text("version"))
  private def desc(d: Description): BsonDocument = Doc("pairs" -> json(d.attributes), "count" -> Doc.int(d.pairCount), "digest" -> sha(d.digest))
  private def desc(in: Stored): Description = Description(true, false, None, Vector.empty, in.int("count"), json(in, "pairs"), sha(in, "digest"))
  private def json(v: Value) = Doc.text(v.asInstanceOf[Value.SemanticJson].json.noSpaces)
  private def json(in: Stored, f: String): Value = Value.SemanticJson(Wire.parse(in.text(f)))
  def run(r: WireRun): BsonDocument = Doc("job" -> id(r.job), "run" -> id(r.run))
  def run(in: Stored): WireRun = WireRun(id(in, "job"), id(in, "run"))
  private def binding(b: IndexBinding): BsonDocument = Doc("revision" -> Doc.int(b.revision.revision), "binding" -> id(b.revisionBinding),
    "target" -> Doc.long(b.targetEpoch), "indexing" -> Doc.long(b.indexingEpoch), "run" -> Doc.optional(b.resumed)(run),
    "fence" -> Doc.optional(b.fence)(Doc.long), "appended" -> Doc.int(b.appended), "digest" -> sha(b.appendedDigest.get), "checked" -> Doc.int(b.checked))
  private def binding(in: Stored, source: UUID): IndexBinding = IndexBinding(RevisionId(source, in.int("revision")), id(in, "binding"), in.long("target"),
    in.long("indexing"), None, opt(in, "run")(run), in.longOption("fence"), in.int("appended"), Some(sha(in, "digest")), in.int("checked"))
  private def policy(p: IndexPolicy): BsonDocument = p match {
    case IndexPolicy.Absent => Doc("kind" -> Doc.text("absent"))
    case IndexPolicy.Install => Doc("kind" -> Doc.text("install"))
    case IndexPolicy.Held(v) => Doc("kind" -> Doc.text("held"), "reason" -> Doc.text(v.toString))
    case IndexPolicy.MetadataOnly(v) => Doc("kind" -> Doc.text("omitted"), "reason" -> Doc.text(v.toString))
  }
  private def policy(in: Stored, at: Key): IndexPolicy = in.text("kind") match {
    case "absent" => IndexPolicy.Absent
    case "install" => IndexPolicy.Install
    case "held" => IndexPolicy.Held(Hold.valueOf(in.text("reason")))
    case "omitted" => IndexPolicy.MetadataOnly(Omission.valueOf(in.text("reason")))
    case _ => fail(at, Refusal.InvalidRecord)
  }
  def stage(row: Record): BsonDocument = located(key(row)) {
    admissible(row)
    val doc = row match {
      case r: Record.IndexExpectation => Doc("session" -> id(r.session), "epoch" -> Doc.long(r.incarnation), "live" -> Doc.flag(r.live),
        "owner" -> Doc.text(r.owner.get), "candidate" -> Doc.optional(r.publication)(id), "profile" -> Doc.optional(r.profile)(Doc.text),
        "policy" -> policy(r.policy), "install" -> Doc.optional(r.installation)(name), "description" -> Doc.optional(r.description)(desc))
      case r: Record.IndexInstallation => Doc("name" -> name(r.id), "owner" -> Doc.text(r.owners.head), "epoch" -> Doc.long(r.incarnation),
        "profile" -> Doc.text(r.profile.get), "space" -> Doc.text(r.space.get), "state" -> Doc.text(r.state.toString), "count" -> Doc.int(r.pieceCount),
        "digest" -> sha(r.projectionDigest), "description" -> desc(r.description), "binding" -> binding(r.binding.get), "form" -> Doc.text(r.vectorForm.get.toString))
      case r: Record.IndexPiece =>
        val ref = r.piece.get
        val bits = vector(r)
        val bytes = ByteBuffer.allocate(bits.size * Integer.BYTES)
        bits.foreach(bytes.putInt)
        Doc("name" -> name(r.installation), "slot" -> Doc.int(r.slot), "chunk" -> id(ref.id), "origin" -> id(ref.origin), "ordinal" -> Doc.int(ref.ordinal),
          "rank" -> Doc.optional(r.rank)(Doc.int), "tie" -> Doc.flag(r.legacyTie), "vector" -> Doc.bytes(bytes.array()),
          "body" -> Doc.bytes(r.body.asInstanceOf[Value.Opaque].bytes.toArray), "segments" -> json(r.segments),
          "owner" -> Doc.text(r.postings.owner), "terms" -> Doc.long(r.postings.terms), "occurrences" -> Doc.long(r.postings.occurrences), "postings" -> sha(r.postings.digest))
      case _ => fail(key(row), Refusal.UnrepresentableStaging)
    }
    doc.append(Namespace, Doc.text(namespace))
  }
  def restore(kind: Kind, doc: BsonDocument): Record = {
    val at = Key(kind, Vector(Part.Text(namespace)))
    located(at) {
      val in = Stored(scratch, doc)
      val row = kind match {
        case Kind.IndexExpectation => Record.IndexExpectation(namespace, id(in, "session"), in.long("epoch"), in.flag("live"), Some(in.text("owner")),
          optId(in, "candidate"), in.textOption("profile"), policy(in.nested("policy"), at), opt(in, "install")(name), opt(in, "description")(desc))
        case Kind.IndexInstallation =>
          val i = name(in.nested("name")); val owner = in.text("owner")
          Record.IndexInstallation(i, in.long("epoch"), Some(in.text("profile")), Some(in.text("space")), Vector(owner), Some(owner),
            InstallationState.valueOf(in.text("state")), in.int("count"), sha(in, "digest"), desc(in.nested("description")),
            Some(binding(in.nested("binding"), i.session)), LexicalRule.id, Some(HeldVectorForm.valueOf(in.text("form"))))
        case Kind.IndexPiece =>
          val i = name(in.nested("name")); val ref = PieceId(id(in, "origin"), in.int("ordinal"), id(in, "chunk"))
          val body = in.bytes("body").toVector; val bytes = ByteBuffer.wrap(in.bytes("vector"))
          need(bytes.remaining() % Integer.BYTES == 0, at, Refusal.InvalidBytes)
          val bits = Vector.fill(bytes.remaining() / Integer.BYTES)(bytes.getInt())
          Record.IndexPiece(i, in.int("slot"), ref.id.toString, Some(ref), in.intOption("rank"), in.flag("tie"), VectorBits.Present(bits.size, bits),
            Value.Opaque(body), provenanceValue, json(in, "segments"), PostingEvidence(in.text("owner"), i.session, IndexSubject.Publication(ref.origin),
              ref.id.toString, in.long("terms"), in.long("occurrences"), sha(in, "postings")))
        case _ => fail(at, Refusal.UnrepresentableStaging)
      }
      admissible(row)
      row
    }
  }
}
