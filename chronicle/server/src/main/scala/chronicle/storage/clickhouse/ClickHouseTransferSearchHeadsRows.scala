package chronicle.storage.clickhouse

import chronicle.{ArchiveProjection, DomainError, SessionProjection, Uploads}
import chronicle.api.{ContentView, IngestRequest, SessionInfo}
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.{HCursor, Json}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{DateTimeException, Instant}
import java.util.UUID
import ponygirls.clickhouse.AnswerTooLarge
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.storage.{StorageFailure, StorageFailureClass}

private[clickhouse] object ClickHouseTransferSearchHeadsRows {
  val namespace: String = SessionProjection.headsNamespace
  val kinds: Set[Logical] = Set(Logical.IndexExpectation, Logical.IndexInstallation, Logical.IndexPiece)
  // One metadata part and one description page; the adapter's own wire checks still apply.
  val PartSlots = 32
  val PairSlots = PartSlots
  val LegacyMessages = 32
  val SourceRows = 32
  val OwnerBytes = 256
  val PairRowBytes = 128L * 1024

  def refuse(k: Key, code: Refusal): Nothing = throw TransferFailure(code, Some(k.kind), Some(rangeOf(k)))
  def need(k: Key, ok: Boolean, code: Refusal): Unit = if (!ok) refuse(k, code)
  def checked[A](k: Key, incomplete: Refusal = Refusal.InvalidRecord)(work: => A): A = try work catch {
    case e: TransferFailure if e.range.isEmpty => refuse(k, e.code)
    case _: AnswerTooLarge => refuse(k, Refusal.Limit)
    case e: StorageFailure if e.failureClass == StorageFailureClass.UnitTooLarge => refuse(k, Refusal.Limit)
    case e: RetrievalError if e.reason.contains(UnavailableReason.CapacityExceeded) => refuse(k, Refusal.Limit)
    case e: RetrievalError if e.reason.contains(UnavailableReason.Incomplete) => refuse(k, incomplete)
    case e: RetrievalError if e.code == "conflict" || e.code == "stale-claim" => refuse(k, Refusal.TargetChanged)
    case _: RetrievalError | _: IllegalArgumentException | _: DateTimeException | _: DomainError => refuse(k, Refusal.InvalidRecord)
  }
  def focus(kind: Logical): Key = Key(kind, Vector(Part.Text(namespace)))
  def expectationKey(id: UUID): Key = Key(Logical.IndexExpectation, focus(Logical.IndexExpectation).parts :+ Part.Id(id))
  def index(id: UUID, revision: Int): IndexId = IndexId(namespace, id, IndexSubject.Head(revision), revision.toString)
  def installationKey(id: IndexId): Key = Key(Logical.IndexInstallation,
    Vector(Part.Text(id.namespace), Part.Id(id.session), Part.Subject(id.subject), Part.Text(id.version)))
  def slotKey(id: IndexId, slot: Int, chunk: String): Key =
    Key(Logical.IndexPiece, installationKey(id).parts ++ Vector(Part.Num(slot), Part.Text(chunk)))
  def sourceKey(id: UUID): Key = ClickHouseTransferSources.sourceKey(id)
  def revisionKey(id: RevisionId): Key = ClickHouseTransferArchiveProducts.revisionKey(id)
  def messageKey(origin: ArchiveOrigin, i: Int): Key = Key(Logical.Message, Vector(Part.Archive(origin), Part.Num(i)))
  def revision(id: IndexId, k: Key): Int = {
    need(k, id.namespace == namespace, Refusal.UnrepresentableStaging)
    id.subject match {
      case IndexSubject.Head(n) if n > 0 && id.version == n.toString => n
      case _ => refuse(k, Refusal.InvalidRecord)
    }
  }
  def uuid(s: String, k: Key): UUID = checked(k) {
    val id = UUID.fromString(s)
    need(k, id.toString == s, Refusal.InvalidRecord)
    id
  }
  def semantic(v: Value, k: Key): Json = v match {
    case Value.SemanticJson(json) => json
    case _: Value.Blocked => refuse(k, Refusal.UnrepresentableStaging)
    case _ => refuse(k, Refusal.InvalidBytes)
  }
  private def text(v: Json, k: Key): String = v.asString.filter(UTF_8.newEncoder().canEncode).getOrElse(refuse(k, Refusal.InvalidRecord))
  private def owner(o: Option[String], k: Key): String = {
    val id = o.filter(s => s.nonEmpty && UTF_8.newEncoder().canEncode(s)).getOrElse(refuse(k, Refusal.InvalidRecord))
    need(k, utf8(id).size <= OwnerBytes, Refusal.Limit)
    id
  }
  private def life(epoch: Long, k: Key): Unit = {
    need(k, epoch >= Incarnation.Initial.epoch, Refusal.InvalidRecord)
    need(k, epoch == Incarnation.Initial.epoch, Refusal.UnrepresentableStaging)
  }
  // PostgreSQL detaches a heads life only under a tombstone: the one advanced shape is a dead life, one above the initial.
  private def purged(r: Record.IndexExpectation, k: Key): Unit = {
    need(k, r.incarnation >= Incarnation.Initial.epoch && !r.live, Refusal.InvalidRecord)
    need(k, r.incarnation == Incarnation.Initial.epoch + 1L, Refusal.UnrepresentableStaging)
  }
  def attrs(d: Description, k: Key): Vector[ProjectionAttribute] = {
    val json = semantic(d.attributes, k)
    need(k, d.eligible && !d.archived && d.expiresAt.isEmpty && d.audience.isEmpty, Refusal.ManifestMismatch)
    val pairs = json.asArray.getOrElse(refuse(k, Refusal.InvalidRecord))
    need(k, pairs.size <= PairSlots, Refusal.Limit)
    need(k, pairs.size == d.pairCount, Refusal.InvalidDensity)
    val ordered = pairs.map { pair => pair.asArray match {
      case Some(Vector(a, b)) => ProjectionAttribute(AttributeKey.parse(text(a, k)), AttributeValue(text(b, k)))
      case _ => refuse(k, Refusal.InvalidRecord)
    }}
    need(k, ordered.distinct == ordered, Refusal.InvalidDensity)
    need(k, Digest.hash(canonicalJson(json)) == d.digest, Refusal.ManifestMismatch)
    ordered
  }
  private def desc(header: ManifestDescription): Description = {
    val json = Json.fromValues(header.attributes.map(p => Json.arr(Json.fromString(p.key.value), Json.fromString(p.value.value))))
    val bytes = canonicalJson(json)
    val digest = Digest.hash(bytes)
    val value = if (bytes.size <= BlockBytes) Value.SemanticJson(json) else Value.Blocked(ValueForm.SemanticJson, ValueRef(bytes.size, digest))
    Description(header.eligible, header.archived, header.expiresAt.map(_.value), header.audience.toVector.sorted(using textOrder),
      header.attributes.size, value, digest)
  }
  def description(p: SourceProjection): Description = desc(ManifestDescription(p.attributes, p.audience, p.eligible, p.archived, p.expiresAt))
  def actualDescription(d: ManifestDescription, p: SourceProjection, k: Key): Description = {
    need(k, d.attributes == p.attributes.sorted(using ProjectionAttribute.ordering), Refusal.ManifestMismatch)
    val inverse = desc(d.copy(attributes = p.attributes))
    need(k, inverse == description(p), Refusal.ManifestMismatch)
    inverse
  }
  def projected(session: UUID, revision: Int, owner: String, sourceKey: String, request: IngestRequest, messageTime: Option[Instant], k: Key): SourceProjection = checked(k) {
    need(k, Uploads.sourceKey(request.source) == sourceKey, Refusal.MissingLink)
    val info = SessionInfo(ContentView(revision, None), session, owner, revision, None, request.metadata, request.source, request.completion, request.redacted)
    val last = messageTime.orElse(ArchiveProjection.latest(info.metadata, Iterator.empty))
    val p = SessionProjection.liveHead(info, last)
    need(k, p.chunks.size <= PartSlots && p.attributes.size <= PairSlots, Refusal.Limit)
    p
  }
  def progress(p: SourceProjection): StageProgress = p.chunks.foldLeft(StageProgress.Empty)((held, c) => StageProgress.append(held, c, None))
  private val provenance = ChunkProvenance("metadata", None, None, None)
  private val provenanceJson: Value.SemanticJson = Value.SemanticJson(Json.obj("field" -> Json.fromString(provenance.field),
    "pointer" -> Json.Null, "start" -> Json.Null, "end" -> Json.Null))
  def piece(id: IndexId, slot: Int, c: InputChunk, owner: String): Record.IndexPiece = {
    val words = LexicalRule.analyze(c.segments).postings.map(t => CountedWord(t.term.text, t.frequency))
    Record.IndexPiece(id, slot, c.id, None, None, false, VectorBits.Absent, Value.Opaque(utf8(c.text)), provenanceJson,
      Value.SemanticJson(Json.fromValues(c.segments.map(Json.fromString))), PostingEvidence.fromWords(owner, id.session, id.subject, c.id, words))
  }
  private def chunk(r: Record.IndexPiece, k: Key): InputChunk = {
    r.body match {
      case Value.Opaque(bytes) => need(k, bytes.isEmpty, Refusal.ManifestMismatch)
      case _: Value.Blocked => refuse(k, Refusal.UnrepresentableStaging)
      case _ => refuse(k, Refusal.InvalidBytes)
    }
    need(k, semantic(r.provenance, k) == provenanceJson.json, Refusal.ManifestMismatch)
    val segments = semantic(r.segments, k).asArray.getOrElse(refuse(k, Refusal.InvalidRecord)).map(text(_, k))
    need(k, segments.size == 1, Refusal.ManifestMismatch)
    InputChunk.withSegments(r.id, "", provenance, segments)
  }
  def admissible(row: Record): Unit = checked(key(row)) {
    val k = key(row)
    row match {
      case r: Record.IndexExpectation =>
        need(k, r.namespace == namespace, Refusal.UnrepresentableStaging)
        if (r.policy == IndexPolicy.Absent) purged(r, k) else life(r.incarnation, k)
        owner(r.owner, k)
        need(k, r.publication.isEmpty && r.profile.isEmpty, Refusal.UnrepresentableStaging)
        r.policy match {
          case IndexPolicy.Absent => need(k, r.installation.isEmpty && r.description.isEmpty, Refusal.InvalidRecord)
          case IndexPolicy.Install =>
            r.installation.foreach { id =>
              revision(id, k)
              need(k, r.live && id.session == r.session, Refusal.MissingLink)
            }
            attrs(r.description.getOrElse(refuse(k, Refusal.InvalidRecord)), k)
          case _ => refuse(k, Refusal.ManifestMismatch)
        }
      case r: Record.IndexInstallation =>
        revision(r.id, k); life(r.incarnation, k)
        need(k, r.profile.isEmpty && r.space.isEmpty && r.binding.isEmpty && r.vectorForm.isEmpty && r.state == InstallationState.Installed,
          Refusal.UnrepresentableStaging)
        need(k, r.owners == Vector(owner(r.admissionOwner, k)) && r.rule == LexicalRule.id, Refusal.ManifestMismatch)
        need(k, r.pieceCount > 0, Refusal.InvalidDensity)
        need(k, r.pieceCount <= PartSlots, Refusal.Limit)
        attrs(r.description, k)
      case r: Record.IndexPiece =>
        revision(r.installation, k)
        need(k, r.piece.isEmpty && r.rank.isEmpty && !r.legacyTie && r.vector == VectorBits.Absent, Refusal.UnrepresentableStaging)
        need(k, r.slot >= 0 && r.id == r.slot.toString, Refusal.InvalidDensity)
        need(k, r.slot < PartSlots, Refusal.Limit)
        need(k, piece(r.installation, r.slot, chunk(r, k), owner(Some(r.postings.owner), k)).postings == r.postings, Refusal.InvalidPosting)
      case _ => refuse(k, Refusal.UnrepresentableStaging)
    }
  }
  def expect(session: UUID, owner: String, p: Option[SourceProjection], life: Incarnation, installed: Option[IndexId]): Option[Record.IndexExpectation] = {
    val k = expectationKey(session)
    need(k, installed.forall(id => life.live && p.exists(proj => id == index(session, proj.version.toInt))), Refusal.MissingLink)
    Option.when(p.isDefined || life != Incarnation.Initial) {
      val r: Record.IndexExpectation = Record.IndexExpectation(namespace, session, life.epoch, life.live, Some(owner), None, None,
        if (p.isDefined) IndexPolicy.Install else IndexPolicy.Absent, installed, p.map(description))
      admissible(r)
      r
    }
  }
  def proveInstallation(r: Record.IndexInstallation, p: SourceProjection): Unit = {
    val k = key(r)
    need(k, r.id.session.toString == p.id && r.id.version == p.version && r.owners.toSet == p.owners && r.admissionOwner == p.admissionOwner, Refusal.MissingLink)
    need(k, r.pieceCount == p.chunks.size, Refusal.InvalidDensity)
    need(k, r.description == description(p) && r.projectionDigest.hex == progress(p).digest, Refusal.ManifestMismatch)
  }
  def provePiece(r: Record.IndexPiece, i: Record.IndexInstallation, p: SourceProjection): Unit = {
    val k = key(r)
    need(k, r.installation == i.id, Refusal.MissingLink)
    val c = p.chunks.lift(r.slot).filter(_.id == r.id).getOrElse(refuse(k, Refusal.InvalidDensity))
    val expected = piece(i.id, r.slot, c, i.admissionOwner.getOrElse(refuse(k, Refusal.MissingLink)))
    need(k, r.postings == expected.postings, Refusal.InvalidPosting)
    need(k, r == expected, Refusal.ManifestMismatch)
  }

  // The omitted variants were refused, not collapsed. Scratch retains the original ordered pairs and posting proof.
  private def name(id: IndexId): Json = Json.obj("source" -> Json.fromString(id.session.toString), "revision" -> Json.fromInt(revision(id, installationKey(id))))
  private def descriptionDoc(d: Description, k: Key): Json = Json.obj("pairs" -> semantic(d.attributes, k),
    "count" -> Json.fromInt(d.pairCount), "digest" -> Json.fromString(d.digest.hex))
  def stage(row: Record): ClickHouseTransferKindSeam.NativeRow = {
    admissible(row)
    val k = key(row)
    def txt(s: String): Json = Json.fromString(s)
    val native = row match {
      case r: Record.IndexExpectation => Json.obj("source" -> txt(r.session.toString), "epoch" -> Json.fromLong(r.incarnation),
        "live" -> Json.fromBoolean(r.live), "owner" -> txt(r.owner.get),
        "install" -> r.installation.fold(Json.Null)(name), "description" -> r.description.fold(Json.Null)(descriptionDoc(_, k)))
      case r: Record.IndexInstallation => Json.obj("name" -> name(r.id), "owner" -> txt(r.admissionOwner.get), "count" -> Json.fromInt(r.pieceCount),
        "digest" -> txt(r.projectionDigest.hex), "description" -> descriptionDoc(r.description, k))
      case r: Record.IndexPiece => Json.obj("name" -> name(r.installation), "slot" -> Json.fromInt(r.slot), "chunk" -> txt(r.id),
        "segments" -> semantic(r.segments, k), "owner" -> txt(r.postings.owner), "terms" -> Json.fromLong(r.postings.terms),
        "occurrences" -> Json.fromLong(r.postings.occurrences), "postings" -> txt(r.postings.digest.hex))
      case _ => refuse(k, Refusal.UnrepresentableStaging)
    }
    ClickHouseTransferKindSeam.NativeRow(native, Vector.empty)
  }
  def restore(kind: Logical, native: Json): Record = checked(focus(kind)) {
    val at = focus(kind)
    def get[A: io.circe.Decoder](c: HCursor, field: String): A = c.get[A](field).getOrElse(refuse(at, Refusal.InvalidRecord))
    def readName(j: Json): IndexId = index(uuid(get[String](j.hcursor, "source"), at), get[Int](j.hcursor, "revision"))
    def readDesc(j: Json): Description = Description(true, false, None, Vector.empty, get[Int](j.hcursor, "count"),
      Value.SemanticJson(get[Json](j.hcursor, "pairs")), Digest.parse(get[String](j.hcursor, "digest")))
    val c = native.hcursor
    val who = get[String](c, "owner")
    val row = kind match {
      case Logical.IndexExpectation =>
        val d = get[Option[Json]](c, "description").map(readDesc)
        Record.IndexExpectation(namespace, uuid(get[String](c, "source"), at), get[Long](c, "epoch"), get[Boolean](c, "live"), Some(who),
          None, None, if (d.nonEmpty) IndexPolicy.Install else IndexPolicy.Absent, get[Option[Json]](c, "install").map(readName), d)
      case Logical.IndexInstallation =>
        Record.IndexInstallation(readName(get[Json](c, "name")), Incarnation.Initial.epoch, None, None, Vector(who), Some(who), InstallationState.Installed,
          get[Int](c, "count"), Digest.parse(get[String](c, "digest")), readDesc(get[Json](c, "description")), None, LexicalRule.id, None)
      case Logical.IndexPiece =>
        val id = readName(get[Json](c, "name")); val chunk = get[String](c, "chunk")
        Record.IndexPiece(id, get[Int](c, "slot"), chunk, None, None, false, VectorBits.Absent, Value.Opaque(Vector.empty), provenanceJson,
          Value.SemanticJson(get[Json](c, "segments")), PostingEvidence(who, id.session, id.subject, chunk, get[Long](c, "terms"),
            get[Long](c, "occurrences"), Digest.parse(get[String](c, "postings"))))
      case _ => refuse(at, Refusal.UnrepresentableStaging)
    }
    need(key(row), stage(row).document == native, Refusal.InvalidRecord)
    row
  }
}
