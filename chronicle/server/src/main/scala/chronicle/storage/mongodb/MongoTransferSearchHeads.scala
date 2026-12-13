package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.{ArchiveProjection, SearchPolicy}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.nio.ByteBuffer
import java.time.Instant
import java.util.UUID
import ponygirls.mongodb.WriteUnit
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.retrieval.mongodb.{MongoRetrieval, RetrievalLimits}

/** Validate the frozen logical projection; the native installer never consumes wire rows as physical stages. */
private[mongodb] final class MongoTransferSearchHeads(bounds: Bounds) {
  import MongoTransferKindSeam.*
  import MongoTransferSearchHeadsRows.*
  import MongoTransferSearchHeads.*
  import MongoTransferArchiveNative.{revisionKey, sourceKey}

  private def exact(view: StageView, target: Key): Record = view.get(Link.Exact(target)).getOrElse(fail(target, Refusal.MissingLink))
  private def stagedSource(view: StageView, id: UUID): Record.Source = exact(view, sourceKey(id)).asInstanceOf[Record.Source]
  private def stagedRevision(view: StageView, id: RevisionId): Record.Revision = exact(view, revisionKey(Kind.Revision, id)).asInstanceOf[Record.Revision]
  private def request(revision: Record.Revision, at: Key): chronicle.api.IngestRequest = revision.envelope match {
    case Value.SemanticJson(json) => Revisions.request(new String(canonicalJson(json).toArray, java.nio.charset.StandardCharsets.UTF_8))
    case Value.Blocked(ValueForm.SemanticJson, _) => fail(at, Refusal.UnrepresentableStaging)
    case _ => fail(at, Refusal.InvalidBytes)
  }
  private def current(s: Record.Source, id: IndexId, at: Key): RevisionId = {
    need(!s.tombstone && id.session == s.session && number(id, at) == s.revision, at, Refusal.MissingLink)
    RevisionId(s.session, s.revision)
  }
  private def projected(s: Record.Source, r: Record.Revision, at: Key, stamp: Option[Instant]): SourceProjection = {
    val in = request(r, at)
    need(chronicle.Uploads.sourceKey(in.source) == s.sourceKey, at, Refusal.InvalidRecord)
    val p = projection(s.session, r.id.revision, s.owner, in, stamp)
    need(p.chunks.size <= PageRows && p.attributes.size <= PageRows, at, Refusal.Limit)
    p
  }
  private def proof(s: Record.Source, r: Record.Revision, at: Key): SourceProjection = projected(s, r, at, r.prefix.flatMap(_.messageTime))
  private def matches(d: Description, p: SourceProjection, at: Key, exactTime: Boolean): Unit = {
    val observed = attributes(d, at)
    val expected = p.attributes
    def withoutTime(values: Vector[ProjectionAttribute]) = values.filterNot(_.key == chronicle.SessionProjection.Keys.time)
    need(if (exactTime) observed == expected else withoutTime(observed) == withoutTime(expected), at, Refusal.ManifestMismatch)
  }
  private def matchesInstall(r: Record.IndexInstallation, p: SourceProjection): Unit = {
    val at = key(r)
    need(r.admissionOwner == p.admissionOwner && r.owners.toSet == p.owners, at, Refusal.MissingLink)
    need(r.pieceCount == p.chunks.size, at, Refusal.InvalidDensity)
    need(r.projectionDigest.hex == progress(p).digest, at, Refusal.ManifestMismatch)
  }
  private def frozenExact(view: ExportView, target: Key, predecessor: Option[Key], at: Key): IO[Record] = {
    val cursor = predecessor.map(p => Cursor(p.kind, view.witness.snapshot, CursorPosition.Keyset(p)))
    view.page(target.kind, cursor).map { pg =>
      pg.check(target.kind, cursor, view.witness.snapshot, bounds)
      pg.records.headOption.filter(key(_) == target).getOrElse(fail(at, Refusal.MissingLink))
    }
  }
  private def frozenSource(view: ExportView, id: UUID, at: Key): IO[Record.Source] =
    frozenExact(view, sourceKey(id), previousSource(id).map(sourceKey), at).map(_.asInstanceOf[Record.Source])
  private def frozenRevision(view: ExportView, id: RevisionId, at: Key): IO[Record.Revision] =
    frozenExact(view, revisionKey(Kind.Revision, id), Some(revisionKey(Kind.Revision, id.copy(revision = id.revision - 1))), at)
      .map(_.asInstanceOf[Record.Revision])

  def cost(row: Record, input: FrozenRecord): IO[Cost] = IO.defer {
    admissible(row)
    val at = key(row)
    val source = input.source
    row match {
      case r: Record.IndexExpectation => frozenSource(source, r.session, at).flatMap { s =>
        need(r.owner.contains(s.owner) && s.tombstone == (r.policy == IndexPolicy.Absent), at, Refusal.MissingLink)
        r.installation.foreach(current(s, _, at))
        val docs = if (r.live && r.installation.isEmpty) LifeWrites else 0L
        val charge = Cost(docs, docs, docs * HeaderBytes, HeaderBytes, continuationBytes = CursorBytes)
        r.description.fold(IO.pure(charge)) { d =>
          frozenRevision(source, RevisionId(s.session, s.revision), at).map { rev => located(at) {
            matches(d, proof(s, rev, at), at, rev.prefix.nonEmpty || rev.messages == 0)
            charge
          }}
        }
      }
      case r: Record.IndexInstallation => frozenSource(source, r.id.session, at).flatMap { s =>
        frozenRevision(source, current(s, r.id, at), at).map { rev => located(at) {
          val p = proof(s, rev, at)
          matchesInstall(r, p)
          matches(r.description, p, at, rev.prefix.nonEmpty || rev.messages == 0)
          installCost(r, p, rev)
        }}
      }
      case _: Record.IndexPiece => IO.pure(Cost(0, 0, 0, 0))
      case _ => IO.raiseError(TransferFailure(Refusal.UnrepresentableStaging, Some(row.kind)))
    }
  }

  private def legacyTime(view: StageView, r: Record.Revision, at: Key, position: Option[Bytes]): Either[Bytes, Option[Instant]] = {
    val (next, latest) = position.fold((0, Option.empty[Instant])) { bytes =>
      need(bytes.size == CursorBytes || bytes.size == Integer.BYTES, at, Refusal.InvalidCursor)
      val buf = ByteBuffer.wrap(bytes.toArray)
      val n = buf.getInt()
      need(n > 0 && n <= r.messages, at, Refusal.InvalidCursor)
      n -> Option.when(buf.hasRemaining)(Instant.ofEpochSecond(buf.getLong(), buf.getInt().toLong))
    }
    if (next == r.messages) Right(latest)
    else {
      val k = MongoTransferArchiveNative.archiveKey(Kind.Message, r.origin, Part.Num(next))
      val message = exact(view, k).asInstanceOf[Record.Message]
      val reader = MongoTransferArchiveImportValues
      val bytes = reader.canonical(message, ValueField.Message, message.message)(reader.reference(message.message, message).iterator
        .flatMap(reader.offsets).map(view.block(k, ValueField.Message, _)))
      val stamp = (latest ++ ArchiveProjection.parsedTime(reader.message(message, bytes).timestamp)).maxOption
      val buf = ByteBuffer.allocate(stamp.fold(Integer.BYTES)(_ => CursorBytes)).putInt(next + 1)
      stamp.foreach(t => { buf.putLong(t.getEpochSecond).putInt(t.getNano); () })
      Left(buf.array().toVector)
    }
  }

  def validate(view: StageView, row: Record, position: Option[Bytes]): Option[Bytes] = located(key(row)) {
    val at = key(row)
    row match {
      case r: Record.IndexExpectation =>
        val s = stagedSource(view, r.session)
        need(r.owner.contains(s.owner) && s.tombstone == (r.policy == IndexPolicy.Absent), at, Refusal.MissingLink)
        r.installation.foreach { id =>
          current(s, id, at)
          exact(view, installationKey(id))
        }
        r.description match {
          case None => need(position.isEmpty, at, Refusal.InvalidCursor); None
          case Some(d) =>
            val rev = stagedRevision(view, RevisionId(s.session, s.revision))
            val latest = rev.prefix.fold(legacyTime(view, rev, at, position)) { p =>
              need(position.isEmpty, at, Refusal.InvalidCursor)
              Right(p.messageTime)
            }
            latest match {
              case Left(next) => Some(next)
              case Right(time) => matches(d, projected(s, rev, at, time), at, exactTime = true); None
            }
        }
      case r: Record.IndexInstallation =>
        need(position.isEmpty, at, Refusal.InvalidCursor)
        val e = exact(view, expectationKey(r.id.session)).asInstanceOf[Record.IndexExpectation]
        need(e.installation.contains(r.id) && e.live && e.incarnation == r.incarnation, at, Refusal.MissingLink)
        need(e.description.contains(r.description), at, Refusal.ManifestMismatch)
        val s = stagedSource(view, r.id.session)
        val p = proof(s, stagedRevision(view, current(s, r.id, at)), at)
        matchesInstall(r, p)
        p.chunks.zipWithIndex.foreach { (c, slot) =>
          val k = slotKey(r.id, slot, c.id)
          need(view.get(Link.Exact(k)).nonEmpty, k, Refusal.InvalidDensity)
        }
        None
      case r: Record.IndexPiece =>
        need(position.isEmpty, at, Refusal.InvalidCursor)
        val i = exact(view, installationKey(r.installation)).asInstanceOf[Record.IndexInstallation]
        val s = stagedSource(view, r.installation.session)
        val p = proof(s, stagedRevision(view, current(s, r.installation, at)), at)
        need(r.slot < i.pieceCount && r.slot < p.chunks.size && p.chunks(r.slot).id == r.id, at, Refusal.InvalidDensity)
        val c = p.chunks(r.slot)
        need(chunk(r) == c, at, Refusal.ManifestMismatch)
        need(r.postings == piece(r.installation, r.slot, c, s.owner).postings, at, Refusal.InvalidPosting)
        None
      case _ => fail(at, Refusal.UnrepresentableStaging)
    }
  }

  /** A missing whole expectation kind is not evidence that the archive has no current revisions. */
  def coverage(view: StageView, last: Option[Key]): Option[Bytes] =
    view.next(Kind.Source, Vector.empty, last).map { record =>
      val s = record.asInstanceOf[Record.Source]
      val k = expectationKey(s.session)
      if (!s.tombstone) need(view.get(Link.Exact(k)).nonEmpty, k, Refusal.MissingLink)
      utf8(encodeCursor(Cursor(Kind.Source, view.binding, CursorPosition.Keyset(key(s)))))
    }

  def promote(unit: WriteUnit, row: Record, position: Option[Bytes]): Promotion = located(key(row)) {
    val at = key(row)
    need(position.isEmpty, at, Refusal.InvalidCursor)
    row match {
      case r: Record.IndexExpectation if r.live && r.installation.isEmpty =>
        val reads = retrieval.on(unit)
        need(reads.incarnation(r.session.toString) == Incarnation.Initial && reads.manifestHead(r.session.toString).isEmpty,
          at, Refusal.TargetChanged)
        val made = reads.createIncarnation(r.session.toString, Incarnation.Initial)(true)
        need(made == Incarnation(r.incarnation, r.live), at, Refusal.ManifestMismatch)
      case r: Record.IndexInstallation =>
        val (s, rev, p) = MongoTransferSearchHeadsRead.projected(unit, r.id.session, at)
        need(s.head == number(r.id, at), at, Refusal.MissingLink)
        matchesInstall(r, p)
        matches(r.description, p, at, exactTime = true)
        val heads = retrieval.on(unit)
        need(heads.incarnation(p.id) == Incarnation.Initial && heads.manifestHead(p.id).isEmpty, at, Refusal.TargetChanged)
        MongoHeadDualWrite.install(heads, p, rev.request.requestId.toString)
        need(heads.incarnation(p.id) == Incarnation(r.incarnation, true) && heads.manifestHead(p.id).exists(_.pin.version == r.id.version),
          at, Refusal.ManifestMismatch)
      case _: Record.IndexExpectation | _: Record.IndexPiece => ()
      case _ => fail(at, Refusal.UnrepresentableStaging)
    }
    Promotion(None, Vector.empty)
  }
}

private[mongodb] object MongoTransferSearchHeads {
  import MongoTransferKindSeam.*
  import MongoTransferSearchHeadsRows.*

  val retrieval = new MongoRetrieval(namespace, None, SearchPolicy.candidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest)
  val collections = Vector(MongoRetrieval.Staged).map(n => Collection(n, MongoRetrieval.Collections.toMap.apply(n).toVector))
  private val CursorBytes = Integer.BYTES + java.lang.Long.BYTES + Integer.BYTES
  // Adapter's HeaderBytes, also used to reserve the seven-image switch. Charge all available
  // fixed images at that ceiling: life/rule 2, describe 2+3, begin 4, append 4, seal 2+2, switch 7.
  private val HeaderBytes = BlockBytes / 4L
  private val LifeWrites = 2L
  private val FixedWrites = 26L
  private val SlotFraming = 1024L
  private val PairFraming = 128L
  private def installCost(r: Record.IndexInstallation, p: SourceProjection, rev: Record.Revision): Cost = {
    val at = key(r)
    val sizes = p.chunks.map { c =>
      // Byte lengths of the adapter's lexical input and postings. Each encoded varint is at
      // most ten bytes, including position deltas; the bound includes both position streams.
      val analysis = LexicalRule.analyze(c.segments).postings
      val posting = 10L + analysis.iterator.map(w => utf8(w.term.text).size + 50L + 20L * (w.plain.size.toLong + w.parts.size)).sum
      SlotFraming + utf8(c.id).size + c.segments.iterator.map(s => utf8(s).size.toLong).sum + posting
    }
    val attrs = attributes(r.description, at)
    val pairs = SlotFraming + attrs.iterator.map(a => PairFraming + utf8(a.key.value).size + utf8(a.value.value).size).sum
    // Reserve workspace for the stage children and current envelope in the same bound as the native writes.
    val scratch = encode(rev).size.toLong + sizes.sum + attrs.iterator.map(a => PairFraming + utf8(a.value.value).size).sum
    val bytes = FixedWrites * HeaderBytes + sizes.sum + pairs + sizes.size * SlotFraming + scratch
    val documents = FixedWrites + 2L * sizes.size
    Cost(documents, documents, bytes, (sizes :+ pairs :+ HeaderBytes).max)
  }
}
