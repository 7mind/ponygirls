package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.model.Filters
import java.time.Instant
import java.util.UUID
import ponygirls.mongodb.{Query, ReadUnit, Stored}
import ponygirls.retrieval.*

/** A verification-only view. Expectations come from current archive revisions and actual life/pins. Installed
  * records come from the adapter's independent head seek, including heads outside all read admission. */
private[mongodb] final class MongoTransferSearchHeadsRead {
  import MongoTransferSearchHeadsRows.*
  import MongoTransferSearchHeadsRead.*
  import MongoTransferSearchHeads.retrieval

  private final case class Prepared(snapshot: Digest, after: Option[Cursor], source: Option[UUID])
  private var expectationPage = Option.empty[Prepared]

  /** A long run of initial absent tombstones must not monopolize one read snapshot or emit an empty advancing
    * page. Keep only the next visible source key, tied to this exact witness and page, not its payload. */
  def prepare(at: ExportWitness.Target, after: Option[Cursor])(held: (ReadUnit => Boolean) => IO[Boolean]): IO[Unit] = {
    var from = previous(at, Kind.IndexExpectation, after).map(sourceId)
    var result = Option.empty[UUID]
    def walk: IO[Unit] = held { unit =>
      val query = Query(from.fold(Filters.empty())(id => Filters.gt("_id", id.toString))).sorted(StoredKeys.ascending)
        .projected(ContentRows.only("tombstone")).limited(SeekRows)
      val rows = Sources.collection.in(unit).all(query).map(Stored(Sources.collection.name, _))
      val reads = retrieval.reads(unit)
      result = rows.find { s =>
        val id = uuid(s.id, Kind.IndexExpectation)
        !s.flag("tombstone") || located(expectationKey(id))(reads.incarnation(s.id) != Incarnation.Initial)
      }.map(s => uuid(s.id, Kind.IndexExpectation))
      from = rows.lastOption.map(s => uuid(s.id, Kind.IndexExpectation))
      result.nonEmpty || rows.size < SeekRows
    }.flatMap { done =>
      if (done) IO(synchronized { expectationPage = Some(Prepared(at.snapshot, after, result)) }) else IO.defer(walk)
    }
    walk
  }

  def page(unit: ReadUnit, at: ExportWitness.Target, kind: Kind, after: Option[Cursor], bounds: Bounds): Page = {
    val last = previous(at, kind, after)
    val reads = retrieval.reads(unit)
    def finish(records: Vector[Record]): Page = Page(records, records.lastOption.map(r => Cursor(kind, at.snapshot, CursorPosition.Keyset(key(r)))))
    kind match {
      case Kind.IndexExpectation =>
        val src = synchronized {
          expectationPage.filter(p => p.snapshot == at.snapshot && p.after == after).map(_.source)
            .getOrElse(fail(Key(kind, Vector(Part.Text(namespace))), Refusal.InvalidCursor))
        }
        finish(src.toVector.map(id => expected(unit, reads, id)))
      case Kind.IndexInstallation => finish(nextHead(reads, last.map(sourceId), kind).map(head => installed(unit, reads, head)._1).toVector)
      case Kind.IndexPiece =>
        val resumed = last.flatMap { k =>
          val (id, slot) = k.parts match {
            case Vector(Part.Text(`namespace`), Part.Id(src), Part.Subject(IndexSubject.Head(revision)), Part.Text(version), Part.Num(slot), Part.Text(chunk))
                if revision > 0 && version == revision.toString && slot >= 0 && slot < Int.MaxValue && chunk == slot.toString =>
              (index(src, revision), slot.toInt)
            case _ => fail(k, Refusal.InvalidCursor)
          }
          val head = nextHead(reads, previousSource(id.session), kind).filter(_.source == id.session.toString).getOrElse(fail(k, Refusal.InvalidCursor))
          need(head.head.pin.version == id.version && slot < head.chunkCount, k, Refusal.InvalidCursor)
          Option.when(slot + 1 < head.chunkCount)((head, slot + 1))
        }
        val pair = resumed.orElse(nextHead(reads, last.map(sourceId), kind).map(_ -> 0))
        finish(pair.toVector.flatMap { (head, first) =>
          val (r, p) = installed(unit, reads, head)
          val at = slotKey(r.id, first, first.toString)
          // Dense payload and analysis, not the serving lookup's chunk-ID address map.
          val samples = located(at, Refusal.InvalidPosting) {
            reads.manifestPieces(head.source, head.head.pin, first, math.min(bounds.records, r.pieceCount - first))
          }
          val count = math.min(bounds.records, r.pieceCount - first)
          need(samples.size == count, at, Refusal.InvalidDensity)
          val all = p.chunks.toVector
          var remaining = bounds.bytes
          samples.zipWithIndex.iterator.map { (actual, offset) =>
            val slot = first + offset
            val c = all(slot)
            val k = slotKey(r.id, slot, c.id)
            need(actual.ordinal == slot && actual.chunkId == c.id, k, Refusal.InvalidDensity)
            need(!actual.hasVector && actual.digest == StageProgress.pieceDigest(c, None), k, Refusal.ManifestMismatch)
            piece(r.id, slot, c, r.admissionOwner.get)
          }.takeWhile { row =>
            val bytes = encode(row).size.toLong
            if (remaining == bounds.bytes) need(bytes <= remaining, key(row), Refusal.Limit)
            remaining -= bytes
            remaining >= 0
          }.toVector
        })
      case _ => fail(Key(kind, Vector(Part.Text(namespace))), Refusal.UnrepresentableStaging)
    }
  }

  /** The importer's own expectation of the installed root of `actual`, for the physical evidence: the archive's version and
    * declared count, the head as the adapter reports it, and the ids of the chunks `first` until `first + count`. */
  def rootExpectation(unit: ReadUnit, actual: ManifestRecord, first: Int, count: Int): MongoTransferSearchPhysicalEvidence.Expected = {
    val (row, p) = installed(unit, retrieval.reads(unit), actual)
    val named = row.id
    val slots = p.chunks.slice(first, first + count).zipWithIndex.map((c, i) => slotKey(named, first + i, c.id) -> c.id)
    MongoTransferSearchPhysicalEvidence.Expected(StageToken(namespace, actual.source, actual.incarnation, named.version, actual.head.pin.id),
      actual.head, row.pieceCount, installationKey(named), slots.toVector)
  }
}

private[mongodb] object MongoTransferSearchHeadsRead {
  import MongoTransferArchiveNative.{Meter, production, revision, source}
  import MongoTransferSearchHeadsRows.*
  private val SeekRows = 16
  private def uuid(raw: String, kind: Kind): UUID = located(Key(kind, Vector(Part.Text(namespace)))) {
    val id = UUID.fromString(raw)
    need(id.toString == raw, Key(kind, Vector(Part.Text(namespace))), Refusal.InvalidRecord)
    id
  }
  private def previous(at: ExportWitness.Target, kind: Kind, after: Option[Cursor]): Option[Key] = after.map { c =>
    c.check(kind, at.snapshot)
    c.position match {
      case CursorPosition.Keyset(k) if k.parts.headOption.contains(Part.Text(namespace)) => k
      case _ => fail(Key(kind, Vector(Part.Text(namespace))), Refusal.InvalidCursor)
    }
  }
  private def sourceId(k: Key): UUID = k.parts.lift(1) match {
    case Some(Part.Id(id)) => id
    case _ => fail(k, Refusal.InvalidCursor)
  }
  def projected(unit: ReadUnit, id: UUID, at: Key): (StoredSource, StoredRevision, SourceProjection) = {
    val meter = new Meter(at, production)
    val s = source(unit, id, meter)
    val (r, p) = liveProjection(unit, s, meter)
    (s, r, p)
  }
  private def liveProjection(unit: ReadUnit, s: StoredSource, meter: Meter): (StoredRevision, SourceProjection) = {
    val at = meter.focus
    need(!s.tombstone, at, Refusal.MissingLink)
    val r = revision(unit, RevisionId(s.id, s.head), meter)
    val request = r.request
    need(chronicle.Uploads.sourceKey(request.source) == s.key, at, Refusal.InvalidRecord)
    val p = projection(s.id, s.head, s.owner, request, r.last.map(Instant.parse))
    need(p.chunks.size <= PageRows && p.attributes.size <= PageRows, at, Refusal.Limit)
    r -> p
  }
  private def nextHead(reads: RetrievalReads, after: Option[UUID], kind: Kind): Option[ManifestRecord] =
    located(Key(kind, Vector(Part.Text(namespace))))(reads.manifestRecords(after.map(_.toString), 1).headOption)
  private def expected(unit: ReadUnit, reads: RetrievalReads, id: UUID): Record.IndexExpectation = {
    val at = expectationKey(id)
    located(at) {
      val meter = new Meter(at, production)
      val s = source(unit, id, meter)
      val life = reads.incarnation(id.toString)
      val desc = Option.unless(s.tombstone)(description(liveProjection(unit, s, meter)._2))
      val installation = reads.manifestHead(id.toString).map { h =>
        need(desc.nonEmpty && life.live && h.pin.version == s.head.toString, at, Refusal.MissingLink)
        index(id, s.head)
      }
      need(desc.nonEmpty || life != Incarnation.Initial, at, Refusal.TargetChanged)
      val r: Record.IndexExpectation = Record.IndexExpectation(namespace, id, life.epoch, life.live, Some(s.owner), None, None,
        if (desc.nonEmpty) IndexPolicy.Install else IndexPolicy.Absent, installation, desc)
      admissible(r)
      r
    }
  }
  private def installed(unit: ReadUnit, reads: RetrievalReads, actual: ManifestRecord): (Record.IndexInstallation, SourceProjection) = {
    val id = uuid(actual.source, Kind.IndexInstallation)
    val prefix = Key(Kind.IndexInstallation, Vector(Part.Text(namespace), Part.Id(id)))
    located(prefix) {
      val (s, _, p) = projected(unit, id, prefix)
      val named = index(id, s.head)
      val at = installationKey(named)
      need(actual.head.pin.version == named.version && reads.manifestHead(actual.source).contains(actual.head), at, Refusal.ManifestMismatch)
      need(actual.incarnation.live && reads.incarnation(actual.source) == actual.incarnation, at, Refusal.MissingLink)
      need(actual.mode == ManifestMode.WordsOnly && actual.owners == p.owners && actual.admissionOwner == p.admissionOwner,
        at, Refusal.ManifestMismatch)
      // Like the PostgreSQL exporter, prove the actual ordered native pairs, then frame them
      // in SessionProjection's order (the two orders are not the same).
      val ordered = p.attributes.sorted(using ProjectionAttribute.ordering)
      need(actual.description.attributes == ordered, at, Refusal.ManifestMismatch)
      val d = description(actual.description.copy(attributes = p.attributes))
      need(d == description(p), at, Refusal.ManifestMismatch)
      need(actual.chunkCount == p.chunks.size && actual.chunkCount > 0, at, Refusal.InvalidDensity)
      need(actual.digest == progress(p).digest, at, Refusal.ManifestMismatch)
      val row: Record.IndexInstallation = Record.IndexInstallation(named, actual.incarnation.epoch, None, None, actual.owners.toVector, actual.admissionOwner,
        InstallationState.Installed, actual.chunkCount, Digest.parse(actual.digest), d, None, ponygirls.retrieval.lexical.LexicalRule.id, None)
      admissible(row)
      row -> p
    }
  }
}
