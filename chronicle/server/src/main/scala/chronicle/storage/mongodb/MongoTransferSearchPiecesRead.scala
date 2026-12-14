package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.{PiecesPreparationJournal as J, SessionProjection}
import chronicle.storage.transfer.{ExportWitness, Refusal}
import chronicle.storage.transfer.Manifest.{Run as WireRun, *}
import com.mongodb.client.model.Filters
import java.util.UUID
import ponygirls.mongodb.{Query, ReadUnit, Stored}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

private[mongodb] final class MongoTransferSearchPiecesRead(pieces: MongoTransferSearchPieces) {
  import MongoTransferSearchHeadsRows.{fail, located, need, previousSource}
  import MongoTransferSearchPiecesRows.*
  import MongoTransferSearchPiecesPolicy.{Current, hasDescription}
  import MongoTransferSearchPiecesRead.*

  private final case class Prepared(at: Digest, kind: Kind, after: Option[Cursor], selected: Option[Address])
  private var pending = Option.empty[Prepared]
  private val retrieval = pieces.retrieval

  private def previous(at: ExportWitness.Target, kind: Kind, after: Option[Cursor]): Option[Key] = after.map { c =>
    c.check(kind, at.snapshot)
    c.position match {
      case CursorPosition.Keyset(k) if k.parts.headOption.contains(Part.Text(namespace)) => k
      case _ => fail(Key(kind, Vector(Part.Text(namespace))), Refusal.InvalidCursor)
    }
  }
  private def id(k: Key): UUID = k.parts.lift(1) match {
    case Some(Part.Id(x)) => x
    case _ => fail(k, Refusal.InvalidCursor)
  }
  private def installed(unit: ReadUnit, reads: RetrievalReads, h: ManifestRecord, sid: UUID, kind: Kind): (Record.IndexInstallation, Current, ManifestMode.Vectors) = {
    val at = Key(kind, Vector(Part.Text(namespace), Part.Id(sid)))
    val c = pieces.policy.current(unit, sid, at).getOrElse(fail(at, Refusal.MissingLink))
    val a = c.attempt.getOrElse(fail(at, Refusal.MissingLink))
    val t = a.stage.getOrElse(fail(at, Refusal.MissingLink))
    val b = a.binding; val g = c.generation; val i = b.indexed.getOrElse(fail(at, Refusal.MissingLink))
    val named = index(sid, g.id, h.head.pin.version)
    val m = pieces.mode(unit, g, at, form(i.form))
    need(a.receipt.contains(J.Receipt.Installed(h.head.pin)) && a.state == J.State.Sealed && a.version.contains(named.version) &&
      h.head.pin == ManifestPin(t.version, t.id) && reads.manifestHead(h.source).contains(h.head) && h.incarnation == i.incarnation &&
      reads.incarnation(h.source) == i.incarnation && h.incarnation.live && i.form == g.pieceForm && h.owners == Set(c.source.owner) &&
      h.admissionOwner.contains(c.source.owner) && h.mode == m && b.owner == c.source.owner && b.revision == g.revision &&
      b.revisionBinding == c.revision.binding && b.profile == g.profile && (b.origin == J.Origin.PublishedFill) == b.pointer.contains(g.id) && h.digest == i.digest && b.count == h.chunkCount && b.count == g.pieces,
      at, Refusal.ManifestMismatch)
    val actual = MongoTransferSearchHeadsRows.description(h.description)
    need(actual == c.desc && i.pairDigest == MongoTransferSearchPieces.pairDigest(h.description.attributes) && a.appended == StageProgress(h.chunkCount, h.digest) && a.pairs == actual.pairCount &&
      reads.stageStatus(t) == StageStatus(a.appended, Some(SealProgress(a.checked, true)), Some(h.head.pin)), at, Refusal.ManifestMismatch)
    val (run, fence) = b.origin match {
      case J.Origin.Claimed(job, run, fence, _) => Some(WireRun(job, run)) -> Some(fence)
      case J.Origin.PublishedFill => None -> None
    }
    // The target seal cursor counts calls, not pieces. Only the verified dense count is wire evidence.
    val binding = IndexBinding(RevisionId(sid, b.revision), b.revisionBinding, b.targetEpoch, b.indexingEpoch, None, run, fence,
      h.chunkCount, Some(Digest.parse(h.digest)), h.chunkCount)
    val state = if (c.policy.isInstanceOf[IndexPolicy.Held]) InstallationState.Held else InstallationState.Installed
    val row: Record.IndexInstallation = Record.IndexInstallation(named, h.incarnation.epoch, Some(m.profile.id), Some(m.profile.space.id), h.owners.toVector, h.admissionOwner,
      state, h.chunkCount, Digest.parse(h.digest), actual, Some(binding), LexicalRule.id, Some(form(i.form)))
    admissible(row)
    (row, c, m)
  }
  private def expectationRow(unit: ReadUnit, reads: RetrievalReads, sid: UUID): Record.IndexExpectation = {
    val at = expectation(sid)
    val life = reads.incarnation(sid.toString)
    val h = reads.manifestHead(sid.toString)
    val c = pieces.policy.current(unit, sid, at)
    val source = c.map(_.source).getOrElse(MongoTransferArchiveNative.source(unit, sid,
      new MongoTransferArchiveNative.Meter(at, MongoTransferArchiveNative.production)))
    val owner = source.owner
    val pin = h.map { head =>
      val current = c.getOrElse(fail(at, Refusal.MissingLink))
      val journal = current.attempt.getOrElse(fail(at, Refusal.MissingLink))
      need(life.live && journal.receipt.contains(J.Receipt.Installed(head.pin)) && journal.version.contains(head.pin.version), at, Refusal.ManifestMismatch)
      index(sid, current.generation.id, head.pin.version)
    }
    val omitted = c.flatMap(_.attempt).exists(_.receipt.exists(_.isInstanceOf[J.Receipt.NotIndexed]))
    // A purged session: the tombstoned source has no publication, and its life is the dead one that the purge left.
    val purged = c.isEmpty && source.tombstone && !life.live && life.epoch > Incarnation.Initial.epoch
    need(life == Incarnation.Initial || pin.nonEmpty || omitted || purged, at, Refusal.ManifestMismatch)
    // The mark stands on a pointed generation that has an installation of its form (`installed` compares it with the attempt's): a headless one is never marked.
    need(pin.nonEmpty || c.forall(_.generation.pieceForm == ManifestVectorForm.Float32), at, Refusal.ManifestMismatch)
    val p = c.fold(IndexPolicy.Absent)(_.policy)
    val d = c.filter(_ => hasDescription(p)).map(_.desc)
    val r: Record.IndexExpectation = Record.IndexExpectation(namespace, sid, life.epoch, life.live, Some(owner), c.map(_.generation.id), c.map(_.generation.profile), p, pin, d)
    admissible(r); r
  }
  private def lookup(reads: RetrievalReads, sid: UUID, at: Key): ManifestRecord =
    reads.manifestRecords(previousSource(sid).map(_.toString), 1).headOption.filter(_.source == sid.toString).getOrElse(fail(at, Refusal.MissingLink))
  private def omissionRow(unit: ReadUnit, reads: RetrievalReads, a: J.Attempt): Record.IndexOmission = {
    val row = MongoTransferSearchOmissions.product(unit, a)
    val at = key(row)
    val c = pieces.policy.current(unit, row.session, at).getOrElse(fail(at, Refusal.MissingLink))
    val b = row.binding
    need(c.generation.id == row.candidate && c.attempt.contains(a) && b.owner == c.source.owner && b.profile == c.generation.profile &&
      b.revision.revision == c.generation.revision && b.revisionBinding == c.revision.binding && b.pieceCount == c.generation.pieces &&
      reads.manifestHead(row.session.toString).isEmpty && reads.incarnation(row.session.toString) == MongoTransferSearchOmissions.life(row.receipt.remaining),
      at, Refusal.ManifestMismatch)
    row
  }
  private def pieceRow(unit: ReadUnit, reads: RetrievalReads, h: ManifestRecord, sid: UUID, slot: Int): Record.IndexPiece = {
    val (r, c, m) = installed(unit, reads, h, sid, Kind.IndexPiece)
    val at = Key(Kind.IndexPiece, installation(r.id).parts :+ Part.Num(slot))
    val g = c.generation
    need(slot >= 0 && slot < r.pieceCount, at, Refusal.InvalidDensity)
    val runs = Runs.ordinals(g.holds.piece, slot.toLong, slot.toLong + 1)
    need(runs.size == 1, at, Refusal.InvalidDensity)
    val origin = runs.head.origin
    val meter = new MongoTransferArchiveNative.Meter(at, MongoTransferArchiveNative.production)
    val row = MongoTransferArchiveNative.point(unit, PieceDocs.collection, PieceDocs.key(origin, slot), meter)
    val chunk = PieceDocs.chunk(Stored(PieceDocs.collection.name, row))
    need(chunk.sessionId == sid, at, Refusal.ManifestMismatch)
    val input = SessionProjection.pieceChunk(chunk)
    val ref = PieceId(origin, slot, chunk.id)
    val pin = h.head.pin
    val exact = HeldPublication(namespace, sid.toString, h.incarnation, pin, h.owners, h.admissionOwner, LexicalRule.id, m, h.chunkCount, h.digest)
    val vectors = reads.publishedVectors(sid.toString, pin, slot, 1, ReadDeadline.StoreDefault)(_ == HeldAccess.Export(exact))
    val v = vectors.pieces match {
      case Vector(v) if vectors.held == exact && v.slot == slot && v.chunkId == input.id => v
      case _ => fail(at, Refusal.ManifestMismatch)
    }
    val sample = located(at, Refusal.InvalidPosting)(reads.manifestPieces(sid.toString, pin, slot, 1))
    val expected = HeldProgress.append(StageProgress.Empty, RestorePiece(input, v.ordinal, Some(v.components)))
    need(sample.size == 1 && sample.head.ordinal == slot && sample.head.chunkId == input.id && sample.head.hasVector &&
      StageProgress.combine(StageProgress.Empty, sample.head.digest) == expected, at, Refusal.ManifestMismatch)
    val p = piece(r.id, slot, ref, c.source.owner, input, v.ordinal, v.components.toVector.map(x => java.lang.Float.floatToRawIntBits(x.toFloat)))
    admissible(p); p
  }

  /** The importer's own expectation of the installed root of `h`, for the physical evidence: the stage token the journal
    * names, the head as the adapter reports it, the archive's piece count, and for each slot `first` until `first + count`
    * the chunk id of the archived piece that the generation's runs place there. */
  def rootExpectation(unit: ReadUnit, h: ManifestRecord, first: Int, count: Int): MongoTransferSearchPhysicalEvidence.Expected = {
    val (r, c, _) = installed(unit, retrieval.reads(unit), h, UUID.fromString(h.source), Kind.IndexInstallation)
    val at = installation(r.id)
    val stage = c.attempt.flatMap(_.stage).getOrElse(fail(at, Refusal.MissingLink))
    val slots = (first until first + count).toVector.map { slot =>
      val k = Key(Kind.IndexPiece, at.parts :+ Part.Num(slot))
      val runs = Runs.ordinals(c.generation.holds.piece, slot.toLong, slot.toLong + 1)
      need(runs.size == 1, k, Refusal.InvalidDensity)
      val meter = new MongoTransferArchiveNative.Meter(k, MongoTransferArchiveNative.production)
      val row = MongoTransferArchiveNative.point(unit, PieceDocs.collection, PieceDocs.key(runs.head.origin, slot), meter)
      k -> SessionProjection.pieceChunk(PieceDocs.chunk(Stored(PieceDocs.collection.name, row))).id
    }
    MongoTransferSearchPhysicalEvidence.Expected(stage, h.head, r.pieceCount, at, slots)
  }

  def prepare(at: ExportWitness.Target, kind: Kind, after: Option[Cursor])(held: (ReadUnit => Boolean) => IO[Boolean]): IO[Unit] = {
    val start = previous(at, kind, after)
    var from = start.map(id)
    var receipt = start.filter(_ => kind == Kind.IndexOmission).map(omissionAddress)
    var chosen = Option.empty[Address]
    var resume = start.filter(_ => kind == Kind.IndexPiece)
    def walk: IO[Unit] = held { unit =>
      val reads = retrieval.reads(unit)
      val atKind = Key(kind, Vector(Part.Text(namespace)))
      located(atKind) { kind match {
        case Kind.IndexExpectation =>
          val query = Query(from.fold(Filters.empty())(u => Filters.gt("_id", u.toString))).sorted(StoredKeys.ascending)
            .projected(ContentRows.only("published")).limited(SeekRows)
          val rows = Sources.collection.in(unit).all(query).map(Stored(Sources.collection.name, _))
          chosen = rows.find(s => !s.document.get("published").isNull || reads.incarnation(s.id) != Incarnation.Initial)
            .map(s => Address.Source(UUID.fromString(s.id)))
          from = rows.lastOption.map(s => UUID.fromString(s.id))
          chosen.nonEmpty || rows.size < SeekRows
        case Kind.IndexInstallation | Kind.IndexPiece =>
          val continuing = resume.flatMap { last =>
            val sid = id(last); val h = lookup(reads, sid, atKind)
            last.parts.takeRight(2) match {
              case Vector(Part.Num(slot), Part.Text(_)) if slot >= 0 && slot < h.chunkCount =>
                Option.when(slot + 1 < h.chunkCount)(Address.Piece(sid, slot.toInt + 1))
              case _ => fail(last, Refusal.InvalidCursor)
            }
          }
          resume = None
          if (continuing.nonEmpty) { chosen = continuing; true }
          else {
            val h = reads.manifestRecords(from.map(_.toString), 1).headOption
            chosen = h.flatMap { r =>
              val sid = UUID.fromString(r.source)
              if (kind == Kind.IndexInstallation) Some(Address.Source(sid)) else Option.when(r.chunkCount > 0)(Address.Piece(sid, 0))
            }
            from = h.map(r => UUID.fromString(r.source))
            chosen.nonEmpty || h.isEmpty
          }
        case Kind.IndexOmission =>
          val a = MongoPiecesJournal.next(unit, receipt)
          chosen = a.flatMap { row => row.receipt match {
            case Some(_: J.Receipt.NotIndexed) => Some(Address.Omission(row.key, row.number))
            case Some(_: J.Receipt.Installed) =>
              val (_, c, _) = installed(unit, reads, lookup(reads, row.key.session, atKind), row.key.session, kind)
              need(c.attempt.contains(row), atKind, Refusal.ManifestMismatch)
              None
            case _ => fail(atKind, Refusal.ManifestMismatch)
          }}
          receipt = a.map(x => x.key -> x.number)
          chosen.nonEmpty || a.isEmpty
        case _ => fail(atKind, Refusal.InvalidCursor)
      }}
    }.flatMap { done =>
      if (done) IO(synchronized { pending = Some(Prepared(at.snapshot, kind, after, chosen)) }) else IO.defer(walk)
    }
    walk
  }

  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], limits: Bounds): Page = {
    val atKind = Key(kind, Vector(Part.Text(namespace)))
    val found = synchronized(pending.filter(p => p.at == at.snapshot && p.kind == kind && p.after == after)
      .getOrElse(fail(atKind, Refusal.InvalidCursor)).selected)
    val reads = retrieval.reads(unit)
    val out = found.toVector.map {
      case Address.Source(sid) if kind == Kind.IndexExpectation => expectationRow(unit, reads, sid)
      case Address.Source(sid) => installed(unit, reads, lookup(reads, sid, atKind), sid, kind)._1
      case Address.Piece(sid, n) => pieceRow(unit, reads, lookup(reads, sid, atKind), sid, n)
      case Address.Omission(k, n) =>
        val row = SearchNative.reading(unit)(MongoPiecesJournal.read(_).latest(k)).filter(_.number == n).getOrElse(fail(atKind, Refusal.MissingLink))
        omissionRow(unit, reads, row)
    }
    out.foreach(r => need(encode(r).size.toLong <= limits.bytes, key(r), Refusal.Limit))
    Page(out, out.lastOption.map(r => Cursor(kind, at.snapshot, CursorPosition.Keyset(key(r)))))
  }
}

private[mongodb] object MongoTransferSearchPiecesRead {
  private val SeekRows = 16
  private enum Address {
    case Source(id: UUID)
    case Piece(id: UUID, slot: Int)
    case Omission(key: J.Key, attempt: Int)
  }
  private def omissionAddress(k: Key): (J.Key, Int) = k.parts match {
    case Vector(Part.Text(_), Part.Id(s), Part.Id(c), Part.Num(n)) if n > 0 && n <= Int.MaxValue => J.Key(s, c) -> n.toInt
    case _ => MongoTransferSearchHeadsRows.fail(k, Refusal.InvalidCursor)
  }
}
