package chronicle.storage.clickhouse

import chronicle.SessionProjection
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, Run as WireRun, *}
import io.circe.{Codec, Decoder, Encoder, Json}
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Base64, UUID}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.util.Try

private[clickhouse] object ClickHouseTransferSearchPiecesRows {
  import ClickHouseTransferKindSeam.{NativeIdentity, NativeRow}
  val namespace = SessionProjection.piecesNamespace
  val prefix = Vector(Part.Text(namespace))
  val kinds = Set(Logical.IndexExpectation, Logical.IndexInstallation, Logical.IndexPiece, Logical.IndexOmission)
  // One indivisible append and one seal page per publication, not a serving corpus limit.
  val PieceLimit = Bounds.Production.records - 1
  val PairLimit = 256
  // The census of sources and of journal attempts is one engine unit and reads each source's incarnation (about 0.2 s
  // a source on the test host). Measured: 256 of each took 56.4 s once and 60.8 s beside other checks, past the
  // engine's 60 s unit bound (13 December); 64 leaves about four times that bound's room. A stated limit (Q599).
  val Population = 64
  val First = Key(Logical.IndexExpectation, prefix)
  def refuse(k: Key, reason: Refusal): Nothing = throw TransferFailure(reason, Some(k.kind), Some(rangeOf(k)))
  def need(ok: Boolean, k: Key, reason: Refusal): Unit = if (!ok) refuse(k, reason)
  def located[A](k: Key)(body: => A): A = try body catch {
    case e: TransferFailure => throw e
    case e: RetrievalError if e.code == "unavailable" && e.reason.contains(UnavailableReason.CapacityExceeded) => refuse(k, Refusal.Limit)
    case _: RetrievalError => refuse(k, Refusal.ManifestMismatch)
    case _: ponygirls.clickhouse.AnswerTooLarge => refuse(k, Refusal.Limit)
    case _: IllegalArgumentException => refuse(k, Refusal.InvalidRecord)
  }
  /** A life above the measured cap is refused whole at preflight: an epoch never decreases, so no action of the
    * operator makes such an archive transferable. */
  def lifeCap(epoch: Long, at: Key): Unit = {
    need(epoch >= Incarnation.Initial.epoch, at, Refusal.InvalidRecord)
    need(epoch <= ClickHouseTransferSearchLives.Cap.toLong, at, Refusal.Limit)
  }
  def expectation(session: UUID): Key = Key(Logical.IndexExpectation, prefix :+ Part.Id(session))
  def index(session: UUID, candidate: UUID, version: String): IndexId = IndexId(namespace, session, IndexSubject.Publication(candidate), version)
  def installation(id: IndexId): Key = Key(Logical.IndexInstallation,
    Vector(Part.Text(id.namespace), Part.Id(id.session), Part.Subject(id.subject), Part.Text(id.version)))
  def publication(v: String): Option[UUID] = v.split("\\.", -1) match {
    case Array(a, b) if b.matches("[0-9a-f]{64}") => Try(UUID.fromString(a)).toOption.filter(_.toString == a)
    case _ => None
  }
  def candidate(id: IndexId, at: Key): UUID = id.subject match {
    case IndexSubject.Publication(g) if id.namespace == namespace && publication(id.version).contains(g) => g
    case _ => refuse(at, Refusal.InvalidRecord)
  }
  def form(f: HeldVectorForm): ManifestVectorForm = ManifestVectorForm.valueOf(f.toString)
  def form(f: ManifestVectorForm): HeldVectorForm = HeldVectorForm.valueOf(f.toString)
  val Header = ManifestDescription(Vector.empty, Set.empty, true, false, None)
  private val provenance = ChunkProvenance("piece", None, None, None)
  private val nativeProvenance = Value.SemanticJson(Json.obj("field" -> Json.fromString(provenance.field),
    "pointer" -> Json.Null, "start" -> Json.Null, "end" -> Json.Null))
  def semantic(v: Value, at: Key): Json = v match {
    case Value.SemanticJson(j) => j
    case _: Value.Blocked => refuse(at, Refusal.UnrepresentableStaging)
    case _ => refuse(at, Refusal.InvalidBytes)
  }
  def description(d: ManifestDescription): Description = {
    val json = Json.fromValues(d.attributes.map(p => Json.arr(Json.fromString(p.key.value), Json.fromString(p.value.value))))
    Description(d.eligible, d.archived, d.expiresAt.map(_.value), d.audience.toVector.sorted(using textOrder),
      d.attributes.size, Value.SemanticJson(json), Digest.hash(canonicalJson(json)))
  }
  def pairs(d: Description, at: Key): Vector[ProjectionAttribute] = {
    val json = semantic(d.attributes, at)
    val xs = json.asArray.getOrElse(refuse(at, Refusal.InvalidRecord))
    need(xs.size <= PairLimit, at, Refusal.Limit)
    val result = xs.map(_.asArray match {
      case Some(Vector(k, v)) => ProjectionAttribute(AttributeKey.parse(k.asString.getOrElse(refuse(at, Refusal.InvalidRecord))),
        AttributeValue(v.asString.getOrElse(refuse(at, Refusal.InvalidRecord))))
      case _ => refuse(at, Refusal.InvalidRecord)
    })
    need(d == description(Header.copy(attributes = result)) && result == result.distinct.sorted(using ProjectionAttribute.ordering), at, Refusal.ManifestMismatch)
    result
  }
  def pairDigest(pairs: Vector[ProjectionAttribute]): String = {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    pairs.foreach { pair =>
      Vector(pair.key.value, pair.value.value).foreach { text =>
        val bytes = text.getBytes(UTF_8)
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array())
        digest.update(bytes)
      }
    }
    java.util.HexFormat.of().formatHex(digest.digest())
  }
  def chunk(r: Record.IndexPiece): InputChunk = {
    val at = key(r)
    val body = r.body match {
      case Value.Opaque(raw) => Try(UTF_8.newDecoder().decode(ByteBuffer.wrap(raw.toArray)).toString).getOrElse(refuse(at, Refusal.InvalidBytes))
      case _ => refuse(at, Refusal.InvalidBytes)
    }
    val segments = semantic(r.segments, at).asArray.getOrElse(refuse(at, Refusal.InvalidRecord)).map(j =>
      j.asString.filter(UTF_8.newEncoder().canEncode).getOrElse(refuse(at, Refusal.InvalidBytes)))
    need(r.provenance == nativeProvenance && segments.size == 3 && segments.head == body, at, Refusal.ManifestMismatch)
    InputChunk.withSegments(r.id, body, provenance, segments)
  }
  def postings(ref: PieceId, session: UUID, owner: String, c: InputChunk): PostingEvidence =
    PostingEvidence.fromWords(owner, session, IndexSubject.Publication(ref.origin), c.id,
      LexicalRule.analyze(c.segments).postings.map(t => CountedWord(t.term.text, t.frequency)))
  def bits(r: Record.IndexPiece): Vector[Int] = r.vector match {
    case VectorBits.Present(width, words) if width > 0 && width <= Vectors.maxDimensions && width == words.size => words
    case _ => refuse(key(r), Refusal.InvalidRecord)
  }
  def restorePiece(r: Record.IndexPiece, m: ManifestMode.Vectors): RestorePiece = {
    val at = key(r)
    val xs = bits(r).map(java.lang.Float.intBitsToFloat)
    need(xs.size == m.profile.space.dimensions && xs.forall(_.isFinite) && xs.exists(_ != 0f), at, Refusal.InvalidBytes)
    if (m.form == ManifestVectorForm.Float16) need(xs.forall(x => java.lang.Float.floatToRawIntBits(x) ==
      java.lang.Float.floatToRawIntBits(java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x)))), at, Refusal.InvalidBytes)
    RestorePiece(chunk(r), if (r.legacyTie) HeldOrdinal.Legacy(r.rank) else HeldOrdinal.Dense, Some(xs.iterator.map(_.toDouble).toList))
  }
  def piece(id: IndexId, ref: PieceId, owner: String, c: InputChunk, native: PublishedVector): Record.IndexPiece = {
    val (legacy, rank) = native.ordinal match {
      case HeldOrdinal.Dense => false -> None
      case HeldOrdinal.Legacy(rank) => true -> rank
    }
    val raw = native.components.iterator.map(x => java.lang.Float.floatToRawIntBits(x.toFloat)).toVector
    Record.IndexPiece(id, native.slot, c.id, Some(ref), rank, legacy, VectorBits.Present(raw.size, raw), Value.Opaque(utf8(c.text)),
      nativeProvenance, Value.SemanticJson(Json.fromValues(c.segments.map(Json.fromString))), postings(ref, id.session, owner, c))
  }
  def admissible(r: Record): Unit = located(key(r)) {
    val at = key(r)
    need(kinds(r.kind) && at.parts.startsWith(prefix), at, Refusal.InvalidRecord)
    values(r).foreach { (_, v) => v match {
      case _: Value.Blocked => refuse(at, Refusal.UnrepresentableStaging)
      case Value.Opaque(raw) => need(raw.size <= BlockBytes, at, Refusal.InvalidBytes)
      case Value.SemanticJson(j) => need(canonicalJson(j).size <= BlockBytes, at, Refusal.InvalidBytes)
    }}
    r match {
      case e: Record.IndexExpectation if e.policy == IndexPolicy.Absent =>
        // A source without a publication and a dead life: a purge's, or a failed first preparation's detached draft.
        // A live headless life is a draft nothing owns: retry or purge before the freeze.
        need(e.owner.nonEmpty && e.publication.isEmpty && e.profile.isEmpty && e.installation.isEmpty && e.description.isEmpty, at, Refusal.InvalidRecord)
        need(!e.live, at, Refusal.UnrepresentableStaging)
        lifeCap(e.incarnation, at)
        need(e.incarnation > Incarnation.Initial.epoch, at, Refusal.InvalidRecord)
      case e: Record.IndexExpectation =>
        lifeCap(e.incarnation, at)
        need(e.owner.nonEmpty && e.publication.nonEmpty && e.profile.nonEmpty, at, Refusal.UnrepresentableStaging)
        e.installation.foreach(i => need(i.session == e.session && e.publication.contains(candidate(i, at)), at, Refusal.ManifestMismatch))
        e.description.foreach(pairs(_, at))
      case i: Record.IndexInstallation =>
        val g = candidate(i.id, at)
        lifeCap(i.incarnation, at)
        need(Set(InstallationState.Installed, InstallationState.Held)(i.state), at, Refusal.UnrepresentableStaging)
        need(i.pieceCount >= 0 && i.pieceCount <= PieceLimit, at, Refusal.Limit)
        need(i.rule == LexicalRule.id && i.id.version == s"$g.${i.projectionDigest.hex}" && i.profile.nonEmpty && i.space.nonEmpty && i.vectorForm.nonEmpty &&
          i.owners.size == 1 && i.admissionOwner == i.owners.headOption, at, Refusal.ManifestMismatch)
        val b = i.binding.getOrElse(refuse(at, Refusal.MissingLink))
        need(b.previous.isEmpty, at, Refusal.UnrepresentableStaging)
        need(b.revision.session == i.id.session && b.resumed.nonEmpty == b.fence.nonEmpty && b.appended == i.pieceCount &&
          b.appendedDigest.contains(i.projectionDigest) && b.checked == i.pieceCount, at, Refusal.ManifestMismatch)
        pairs(i.description, at)
      case p: Record.IndexPiece =>
        candidate(p.installation, at)
        val ref = p.piece.getOrElse(refuse(at, Refusal.MissingLink))
        need(p.slot >= 0 && p.slot < PieceLimit, at, Refusal.Limit)
        need(ref.id.toString == p.id && ref.ordinal == p.slot && p.rank.forall(_ >= 0) && (p.legacyTie || p.rank.isEmpty), at, Refusal.InvalidDensity)
        bits(p)
        need(p.postings == postings(ref, p.installation.session, p.postings.owner, chunk(p)), at, Refusal.InvalidPosting)
      case o: Record.IndexOmission => ClickHouseTransferSearchOmissions.attempt(o)
      case _ => refuse(at, Refusal.InvalidRecord)
    }
  }

  // Scratch schema only. A frame's restored canonical hash and typed relationships are checked by control.
  private def textCodec[A](read: String => A, write: A => String): Codec[A] = Codec.from(
    Decoder.decodeString.emapTry(s => Try(read(s))), Encoder.encodeString.contramap(write))
  private given Codec[Digest] = textCodec(Digest.parse, _.hex)
  private given Codec[Hold] = textCodec(Hold.valueOf, _.toString)
  private given Codec[Omission] = textCodec(Omission.valueOf, _.toString)
  private given Codec[InstallationState] = textCodec(InstallationState.valueOf, _.toString)
  private given Codec[HeldVectorForm] = textCodec(HeldVectorForm.valueOf, _.toString)
  private given Codec[IndexSubject] = Codec.from(Decoder.decodeUUID.map(IndexSubject.Publication.apply), Encoder.encodeUUID.contramap {
    case IndexSubject.Publication(id) => id
    case _ => throw TransferFailure(Refusal.InvalidRecord)
  })
  private given Codec[IndexId] = Codec.forProduct4("ns", "session", "subject", "version")(IndexId.apply)(i => (i.namespace, i.session, i.subject, i.version))
  private given Codec[RevisionId] = Codec.forProduct2("session", "revision")(RevisionId.apply)(r => (r.session, r.revision))
  private given Codec[PieceId] = Codec.forProduct3("origin", "slot", "id")(PieceId.apply)(p => (p.origin, p.ordinal, p.id))
  private given Codec[WireRun] = Codec.forProduct2("job", "run")(WireRun.apply)(r => (r.job, r.run))
  private given Codec[IndexPolicy] = Codec.from(Decoder.instance(c => c.get[String]("kind").flatMap {
    case "install" => Right(IndexPolicy.Install)
    case "absent" => Right(IndexPolicy.Absent)
    case "held" => c.get[Hold]("reason").map(IndexPolicy.Held.apply)
    case "metadata" => c.get[Omission]("reason").map(IndexPolicy.MetadataOnly.apply)
    case _ => Left(io.circe.DecodingFailure("policy", c.history))
  }), Encoder.instance {
    case IndexPolicy.Install => Json.obj("kind" -> Json.fromString("install"))
    case IndexPolicy.Absent => Json.obj("kind" -> Json.fromString("absent"))
    case IndexPolicy.Held(r) => Json.obj("kind" -> Json.fromString("held"), "reason" -> summon[Codec[Hold]].apply(r))
    case IndexPolicy.MetadataOnly(r) => Json.obj("kind" -> Json.fromString("metadata"), "reason" -> summon[Codec[Omission]].apply(r))
    case _ => throw TransferFailure(Refusal.InvalidRecord, Some(Logical.IndexExpectation))
  })
  private given Codec[Value] = Codec.from(Decoder.instance { c =>
    if (c.downField("json").succeeded) c.get[Json]("json").map(Value.SemanticJson.apply)
    else c.get[String]("bytes").flatMap(s => Try(Base64.getDecoder.decode(s).toVector).toEither.left.map(_ => io.circe.DecodingFailure("bytes", c.history))).map(Value.Opaque.apply)
  }, Encoder.instance {
    case Value.SemanticJson(j) => Json.obj("json" -> j)
    case Value.Opaque(b) => Json.obj("bytes" -> Json.fromString(Base64.getEncoder.encodeToString(b.toArray)))
    case _ => throw TransferFailure(Refusal.UnrepresentableStaging)
  })
  private given Codec[VectorBits] = Codec.from(Decoder.decodeVector[Int].map(v => VectorBits.Present(v.size, v)), Encoder.encodeVector[Int].contramap {
    case VectorBits.Present(_, v) => v
    case _ => throw TransferFailure(Refusal.InvalidRecord)
  })
  private given Codec[PostingEvidence] = Codec.forProduct7("owner", "session", "origin", "chunk", "terms", "occurrences", "digest")(
    PostingEvidence.apply)(p => (p.owner, p.session, p.origin, p.chunk, p.terms, p.occurrences, p.digest))
  private given Codec[Description] = Codec.forProduct7("eligible", "archived", "expires", "audience", "count", "pairs", "digest")(
    Description.apply)(d => (d.eligible, d.archived, d.expiresAt, d.audience, d.pairCount, d.attributes, d.digest))
  private given Codec[IndexBinding] = Codec.forProduct10("revision", "binding", "target", "indexing", "previous", "run", "fence", "count", "digest", "checked")(
    IndexBinding.apply)(b => (b.revision, b.revisionBinding, b.targetEpoch, b.indexingEpoch, b.previous, b.resumed, b.fence, b.appended, b.appendedDigest, b.checked))
  private val expectCodec = Codec.forProduct10("ns", "session", "epoch", "live", "owner", "publication", "profile", "policy", "install", "desc")(
    new Record.IndexExpectation(_, _, _, _, _, _, _, _, _, _))(
    e => (e.namespace, e.session, e.incarnation, e.live, e.owner, e.publication, e.profile, e.policy, e.installation, e.description))
  private val installCodec = Codec.forProduct12("id", "epoch", "profile", "space", "owners", "owner", "state", "count", "digest", "description", "binding", "form")(
    new Record.IndexInstallation(_, _, _, _, _, _, _, _, _, _, _, LexicalRule.id, _))(
    i => (i.id, i.incarnation, i.profile, i.space, i.owners, i.admissionOwner, i.state, i.pieceCount, i.projectionDigest, i.description, i.binding, i.vectorForm))
  private val pieceCodec = Codec.forProduct10("install", "slot", "id", "piece", "rank", "legacy", "bits", "body", "segments", "postings")(
    new Record.IndexPiece(_, _, _, _, _, _, _, _, nativeProvenance, _, _))(
    p => (p.installation, p.slot, p.id, p.piece, p.rank, p.legacyTie, p.vector, p.body, p.segments, p.postings))
  def stage(row: Record): NativeRow = {
    admissible(row)
    val (doc, ids) = row match {
      case r: Record.IndexExpectation => expectCodec(r) -> Vector.empty
      case r: Record.IndexInstallation => installCodec(r) ->
        Vector(NativeIdentity("pieces-import-head", r.id.session.toString))
      case r: Record.IndexPiece => pieceCodec(r) -> Vector(NativeIdentity("pieces-import-slot", s"${ClickHouseTransferStage.id(installation(r.installation))}/${r.slot}"))
      case r: Record.IndexOmission => ClickHouseTransferSearchOmissions.stage(r) -> Vector(NativeIdentity("pieces-import-head", r.session.toString))
      case _ => refuse(key(row), Refusal.InvalidRecord)
    }
    NativeRow(doc, ids)
  }
  def restore(kind: Logical, native: Json): Record = {
    val k = Key(kind, prefix)
    def read[A](r: Decoder.Result[A]): A = r.getOrElse(refuse(k, Refusal.InvalidBytes))
    val row = kind match {
      case Logical.IndexExpectation => read(expectCodec.decodeJson(native))
      case Logical.IndexInstallation => read(installCodec.decodeJson(native))
      case Logical.IndexPiece => read(pieceCodec.decodeJson(native))
      case Logical.IndexOmission => ClickHouseTransferSearchOmissions.restore(native)
      case _ => refuse(k, Refusal.InvalidRecord)
    }
    need(stage(row).document == native, key(row), Refusal.InvalidBytes)
    row
  }
}
