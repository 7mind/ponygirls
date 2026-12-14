package chronicle.storage.mongodb

import chronicle.{ArchiveProjection, DomainError, SessionProjection}
import chronicle.api.{ContentView, IngestRequest, SessionInfo}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{DateTimeException, Instant}
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoFailure, Stored}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.storage.{StorageFailure, StorageFailureClass}

private[mongodb] object MongoTransferSearchHeadsRows {
  val namespace = SessionProjection.headsNamespace
  val kinds: Set[Kind] = Set(Kind.IndexExpectation, Kind.IndexInstallation, Kind.IndexPiece)
  private val Scratch = "search heads stage"
  // The adapter's single description/part page bound. This importer does not split a switch.
  val PageRows = 1024

  // UUID is ordered by its unsigned bytes in the manifest and by canonical hex in the native seek.
  def previousSource(id: UUID): Option[UUID] = {
    val hi = id.getMostSignificantBits; val lo = id.getLeastSignificantBits
    if (lo != 0L) Some(new UUID(hi, lo - 1L)) else Option.when(hi != 0L)(new UUID(hi - 1L, -1L))
  }
  def expectationKey(source: UUID): Key = Key(Kind.IndexExpectation, Vector(Part.Text(namespace), Part.Id(source)))
  def index(source: UUID, revision: Int): IndexId = IndexId(namespace, source, IndexSubject.Head(revision), revision.toString)
  def installationKey(id: IndexId): Key = Key(Kind.IndexInstallation,
    Vector(Part.Text(id.namespace), Part.Id(id.session), Part.Subject(id.subject), Part.Text(id.version)))
  def slotKey(id: IndexId, slot: Int, chunk: String): Key =
    Key(Kind.IndexPiece, installationKey(id).parts ++ Vector(Part.Num(slot), Part.Text(chunk)))
  def fail(at: Key, code: Refusal): Nothing = throw TransferFailure(code, Some(at.kind), Some(rangeOf(at)))
  def need(ok: Boolean, at: Key, code: Refusal): Unit = if (!ok) fail(at, code)
  def located[A](at: Key, incomplete: Refusal = Refusal.InvalidRecord)(work: => A): A = try work catch {
    case e: TransferFailure if e.range.isEmpty => fail(at, e.code)
    case e: RetrievalError if e.reason.contains(UnavailableReason.CapacityExceeded) => fail(at, Refusal.Limit)
    case e: RetrievalError if e.reason.contains(UnavailableReason.Incomplete) => fail(at, incomplete)
    case e: StorageFailure if e.failureClass == StorageFailureClass.UnitTooLarge => fail(at, Refusal.Limit)
    case e: MongoFailure if e.kind == MongoFailure.Kind.StoredRow => fail(at, Refusal.InvalidRecord)
    case _: RetrievalError | _: IllegalArgumentException | _: DateTimeException | _: DomainError => fail(at, Refusal.InvalidRecord)
  }
  def number(id: IndexId, at: Key): Int = {
    need(id.namespace == namespace, at, Refusal.UnrepresentableStaging)
    id.subject match {
      case IndexSubject.Head(n) if n > 0 && id.version == n.toString => n
      case _ => fail(at, Refusal.InvalidRecord)
    }
  }
  private def owner(value: Option[String], at: Key): String = {
    val key = value.getOrElse(fail(at, Refusal.InvalidRecord))
    need(key.nonEmpty && RetrievalChecks.idWithinBound(key) && UTF_8.newEncoder().canEncode(key), at, Refusal.InvalidRecord)
    key
  }
  def attained(life: Incarnation, at: Key): Unit = {
    need(life.epoch >= Incarnation.Initial.epoch, at, Refusal.InvalidRecord)
    need(life.epoch == Incarnation.Initial.epoch, at, Refusal.UnrepresentableStaging)
  }
  /** The lives an expectation of the heads namespace may carry. PostgreSQL detaches a heads life only under a tombstone, so
    * a heads life is the initial one or live, or the one advanced life: the dead successor of an absent source. Every other
    * advanced life is a state this importer cannot have reached and refuses; there is no cap to raise. */
  def advanced(r: Record.IndexExpectation, at: Key): Unit = {
    need(r.incarnation >= Incarnation.Initial.epoch, at, Refusal.InvalidRecord)
    need(r.incarnation == Incarnation.Initial.epoch || r.policy == IndexPolicy.Absent && !r.live && r.incarnation == Incarnation.Initial.epoch + 1L,
      at, Refusal.UnrepresentableStaging)
  }
  private def semantic(v: Value, at: Key): Json = v match {
    case Value.SemanticJson(json) => json
    case Value.Blocked(ValueForm.SemanticJson, _) => fail(at, Refusal.UnrepresentableStaging)
    case _ => fail(at, Refusal.InvalidBytes)
  }
  private val provenance = ChunkProvenance("metadata", None, None, None)
  private val provenanceValue: Value.SemanticJson = Value.SemanticJson(Json.obj("field" -> Json.fromString(provenance.field),
    "pointer" -> Json.Null, "start" -> Json.Null, "end" -> Json.Null))
  def attributes(d: Description, at: Key): Vector[ProjectionAttribute] = {
    need(d.eligible && !d.archived && d.expiresAt.isEmpty && d.audience.isEmpty, at, Refusal.ManifestMismatch)
    val json = semantic(d.attributes, at)
    val pairs = json.asArray.getOrElse(fail(at, Refusal.InvalidRecord))
    need(pairs.size <= PageRows, at, Refusal.Limit)
    need(pairs.size == d.pairCount, at, Refusal.InvalidDensity)
    val ordered = pairs.map { pair => pair.asArray match {
      case Some(Vector(k, v)) =>
        val text = v.asString.filter(UTF_8.newEncoder().canEncode).getOrElse(fail(at, Refusal.InvalidRecord))
        ProjectionAttribute(AttributeKey.parse(k.asString.getOrElse(fail(at, Refusal.InvalidRecord))), AttributeValue(text))
      case _ => fail(at, Refusal.InvalidRecord)
    }}
    need(ordered.distinct == ordered, at, Refusal.InvalidDensity)
    need(Digest.hash(canonicalJson(json)) == d.digest, at, Refusal.ManifestMismatch)
    ordered
  }
  def description(value: ManifestDescription): Description = {
    val json = Json.fromValues(value.attributes.map(p => Json.arr(Json.fromString(p.key.value), Json.fromString(p.value.value))))
    val bytes = canonicalJson(json)
    val attrs = if (bytes.size <= BlockBytes) Value.SemanticJson(json)
      else Value.Blocked(ValueForm.SemanticJson, ValueRef(bytes.size.toLong, Digest.hash(bytes)))
    Description(value.eligible, value.archived, value.expiresAt.map(_.value), value.audience.toVector.sorted(using textOrder),
      value.attributes.size, attrs, Digest.hash(bytes))
  }
  def description(p: SourceProjection): Description = description(ManifestDescription(
    p.attributes, p.audience, p.eligible, p.archived, p.expiresAt))
  def projection(id: UUID, revision: Int, owner: String, request: IngestRequest, messageTime: Option[Instant]): SourceProjection = {
    val info = SessionInfo(ContentView(revision, None), id, owner, revision, None,
      request.metadata, request.source, request.completion, request.redacted)
    SessionProjection.liveHead(info, messageTime.orElse(ArchiveProjection.latest(info.metadata, Iterator.empty)))
  }
  def progress(p: SourceProjection): StageProgress = p.chunks.foldLeft(StageProgress.Empty)((a, c) => StageProgress.append(a, c, None))
  def piece(id: IndexId, slot: Int, c: InputChunk, owner: String): Record.IndexPiece = {
    val terms = LexicalRule.analyze(c.segments).postings.map(t => CountedWord(t.term.text, t.frequency))
    Record.IndexPiece(id, slot, c.id, None, None, false, VectorBits.Absent, Value.Opaque(utf8(c.text)), provenanceValue,
      Value.SemanticJson(Json.fromValues(c.segments.map(Json.fromString))), PostingEvidence.fromWords(owner, id.session, id.subject, c.id, terms))
  }
  def chunk(row: Record.IndexPiece): InputChunk = {
    val at = key(row)
    val body = row.body match {
      case Value.Opaque(bytes) => bytes
      case Value.Blocked(ValueForm.Opaque, _) => fail(at, Refusal.UnrepresentableStaging)
      case _ => fail(at, Refusal.InvalidBytes)
    }
    need(body.isEmpty && semantic(row.provenance, at) == provenanceValue.json, at, Refusal.ManifestMismatch)
    val segments = semantic(row.segments, at).asArray.getOrElse(fail(at, Refusal.InvalidRecord)).map { j =>
      j.asString.filter(UTF_8.newEncoder().canEncode).getOrElse(fail(at, Refusal.InvalidRecord))
    }
    need(segments.size == 1, at, Refusal.InvalidRecord)
    InputChunk.withSegments(row.id, "", provenance, segments)
  }
  def admissible(row: Record): Unit = located(key(row)) {
    val at = key(row)
    row match {
      case r: Record.IndexExpectation =>
        need(r.namespace == namespace, at, Refusal.UnrepresentableStaging)
        advanced(r, at)
        owner(r.owner, at)
        need(r.publication.isEmpty && r.profile.isEmpty, at, Refusal.UnrepresentableStaging)
        r.policy match {
          case IndexPolicy.Absent =>
            need((r.live || r.incarnation > Incarnation.Initial.epoch) && r.installation.isEmpty && r.description.isEmpty, at, Refusal.InvalidRecord)
          case IndexPolicy.Install =>
            r.installation.foreach { id =>
              number(id, at)
              need(r.live && id.session == r.session, at, Refusal.MissingLink)
            }
            attributes(r.description.getOrElse(fail(at, Refusal.InvalidRecord)), at)
          case _ => fail(at, Refusal.UnrepresentableStaging)
        }
      case r: Record.IndexInstallation =>
        number(r.id, at)
        attained(Incarnation(r.incarnation, true), at)
        need(r.profile.isEmpty && r.space.isEmpty && r.binding.isEmpty && r.vectorForm.isEmpty && r.state == InstallationState.Installed,
          at, Refusal.UnrepresentableStaging)
        need(r.owners == Vector(owner(r.admissionOwner, at)) && r.rule == LexicalRule.id, at, Refusal.ManifestMismatch)
        need(r.pieceCount > 0, at, Refusal.InvalidDensity)
        need(r.pieceCount <= PageRows, at, Refusal.Limit)
        attributes(r.description, at)
      case r: Record.IndexPiece =>
        number(r.installation, at)
        need(r.piece.isEmpty && r.rank.isEmpty && !r.legacyTie && r.vector == VectorBits.Absent, at, Refusal.UnrepresentableStaging)
        need(r.slot >= 0 && r.id == r.slot.toString, at, Refusal.InvalidDensity)
        val c = chunk(r)
        owner(Some(r.postings.owner), at)
        need(piece(r.installation, r.slot, c, r.postings.owner).postings == r.postings, at, Refusal.InvalidPosting)
      case _ => fail(at, Refusal.UnrepresentableStaging)
    }
  }

  // Store only the supported typed fields; the omitted variants were refused, not collapsed.
  private def opt[A](in: Stored, field: String)(read: Stored => A): Option[A] =
    Option.when(!Option(in.document.get(field)).getOrElse(throw MongoFailure.stored(Scratch, field)).isNull)(read(in.nested(field)))
  private def name(id: IndexId): BsonDocument = Doc("source" -> Doc.text(id.session.toString), "version" -> Doc.text(id.version))
  private def name(in: Stored): IndexId = {
    val text = in.text("version")
    val rev = text.toIntOption.filter(n => n > 0 && n.toString == text).getOrElse(throw MongoFailure.stored(Scratch, "version"))
    index(UUID.fromString(in.text("source")), rev)
  }
  private def sha(in: Stored, field: String): Digest = Digest(in.bytes(field).toVector)
  private def desc(d: Description): BsonDocument = Doc("pairs" -> Doc.text(d.attributes.asInstanceOf[Value.SemanticJson].json.noSpaces),
    "count" -> Doc.int(d.pairCount), "digest" -> Doc.bytes(d.digest.bytes.toArray))
  private def desc(in: Stored): Description = Description(true, false, None, Vector.empty, in.int("count"),
    Value.SemanticJson(chronicle.Wire.parse(in.text("pairs"))), sha(in, "digest"))
  def stage(row: Record): BsonDocument = {
    admissible(row)
    row match {
      case r: Record.IndexExpectation => Doc("source" -> Doc.text(r.session.toString), "epoch" -> Doc.long(r.incarnation), "live" -> Doc.flag(r.live), "owner" -> Doc.text(r.owner.get),
        "install" -> Doc.optional(r.installation)(name), "description" -> Doc.optional(r.description)(desc))
      case r: Record.IndexInstallation => Doc("name" -> name(r.id), "owner" -> Doc.text(r.admissionOwner.get),
        "count" -> Doc.int(r.pieceCount), "digest" -> Doc.bytes(r.projectionDigest.bytes.toArray), "description" -> desc(r.description))
      case r: Record.IndexPiece => Doc("name" -> name(r.installation), "slot" -> Doc.int(r.slot), "chunk" -> Doc.text(r.id),
        "segments" -> Doc.texts(chunk(r).segments), "owner" -> Doc.text(r.postings.owner), "terms" -> Doc.long(r.postings.terms),
        "occurrences" -> Doc.long(r.postings.occurrences), "postings" -> Doc.bytes(r.postings.digest.bytes.toArray))
      case _ => fail(key(row), Refusal.UnrepresentableStaging)
    }
  }
  def restore(kind: Kind, doc: BsonDocument): Record = located(Key(kind, Vector(Part.Text(namespace)))) {
    val in = Stored(Scratch, doc)
    val row = kind match {
      case Kind.IndexExpectation =>
        val d = opt(in, "description")(desc)
        Record.IndexExpectation(namespace, UUID.fromString(in.text("source")), in.long("epoch"), in.flag("live"), Some(in.text("owner")),
          None, None, if (d.nonEmpty) IndexPolicy.Install else IndexPolicy.Absent, opt(in, "install")(name), d)
      case Kind.IndexInstallation =>
        val owner = in.text("owner")
        Record.IndexInstallation(name(in.nested("name")), Incarnation.Initial.epoch, None, None, Vector(owner), Some(owner), InstallationState.Installed,
          in.int("count"), sha(in, "digest"), desc(in.nested("description")), None, LexicalRule.id, None)
      case Kind.IndexPiece =>
        val id = name(in.nested("name")); val c = in.text("chunk")
        Record.IndexPiece(id, in.int("slot"), c, None, None, false, VectorBits.Absent, Value.Opaque(Vector.empty), provenanceValue,
          Value.SemanticJson(Json.fromValues(in.texts("segments").map(Json.fromString))),
          PostingEvidence(in.text("owner"), id.session, id.subject, c, in.long("terms"), in.long("occurrences"), sha(in, "postings")))
      case _ => throw TransferFailure(Refusal.UnrepresentableStaging, Some(kind))
    }
    admissible(row)
    row
  }
}
