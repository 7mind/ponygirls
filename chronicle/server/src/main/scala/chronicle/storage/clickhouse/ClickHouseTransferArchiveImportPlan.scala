package chronicle.storage.clickhouse

import chronicle.{ResumableSha256, Uploads, Wire}
import chronicle.api.IngestReceipt
import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import io.circe.Json
import java.security.MessageDigest
import java.util.UUID
import ponygirls.clickhouse.{Row, StagedRow, StagedValue}

private[clickhouse] object ClickHouseTransferArchiveImportPlan {
  import ClickHouseTransferArchiveFiles.fileKey
  import ClickHouseTransferArchiveProducts.*
  import ClickHouseTransferArchiveValues.*
  import ClickHouseTransferKindSeam.*

  val limits = ClickHouseTransferSources.measured
  private val population = measuredPopulation
  private val NoPlan = Plan(Vector.empty, _ => Vector.empty)

  trait Input {
    def get(key: Key): Option[Record]
    def group(kind: Logical, prefix: Vector[Part]): Vector[Record]
    def block(parent: Key, field: ValueField, offset: Long): Record.ValueBlock
    final def need(key: Key): Record = get(key).getOrElse(refuse(key, Refusal.MissingLink))
  }
  final case class Plan(inserts: Vector[ProductInsert], control: Vector[Acknowledged] => Vector[Row]) {
    def cost(key: Key, storage: StorageLimits, additionalConsumed: Int): Cost = {
      val placeholder = inserts.map(i => Acknowledged(i.table, i.namespace, i.source, ClickHouseTransferRows.SizedStage))
      charge(key, control(placeholder), inserts, storage, Bounds.Production.bytes).seam(0, Set.empty, additionalConsumed)
    }
  }
  final case class Cut(row: Row, plan: Plan)
  private def hold(rows: Vector[Row]): Plan = Plan(Vector.empty, _ => rows)
  private def id(session: UUID): Vector[Part] = Vector(Part.Id(session))
  def originKey(kind: Logical, origin: ArchiveOrigin): Key = Key(kind, Vector(Part.Archive(origin)))
  def sourceKey(session: UUID): Key = ClickHouseTransferSources.sourceKey(session)
  def revision(in: Input, rev: RevisionId): Record.Revision = in.need(revisionKey(rev)).asInstanceOf[Record.Revision]
  def source(in: Input, session: UUID): Record.Source = in.need(sourceKey(session)).asInstanceOf[Record.Source]
  def revisions(in: Input, session: UUID): Vector[Record.Revision] = in.group(Logical.Revision, id(session)).map(_.asInstanceOf[Record.Revision])
  def origin(in: Input, id: ArchiveOrigin): Record.Origin = in.need(originKey(Logical.Origin, id)).asInstanceOf[Record.Origin]

  def epoch(id: ArchiveOrigin): UUID = id match {
    case ArchiveOrigin.Epoch(epoch) => epoch
    case ArchiveOrigin.Legacy(rev) => UUID.nameUUIDFromBytes(encodeKey(revisionKey(rev)).toArray)
  }

  def body(in: Input, row: Record, field: ValueField, value: Value, limit: Long): Json = {
    val k = key(row)
    val n = admitValue(k, value, limit)
    value match {
      case Value.SemanticJson(json) => json
      case Value.Blocked(_, ref) => checked(k, Refusal.InvalidBytes) {
        val proof = new ByteCheck(ref)
        val bytes = Vector.newBuilder[Byte]
        while (proof.offset < n) {
          val at = proof.offset
          val part = in.block(k, field, at)
          check(k, part.parent == k && part.field == field && part.offset == at, Refusal.InvalidBytes)
          proof.block(at, part.bytes)
          bytes ++= part.bytes
        }
        proof.finish()
        val actual = json(k, bytes.result())
        restored(k, value, actual, limit)
        actual
      }
      case _ => refuse(k, Refusal.InvalidRecord)
    }
  }

  /** A verified complete file, kept as wire windows so a native cut does not assume UTF-8 grid boundaries. */
  private case class FileBytes(file: Record.File, windows: Vector[Record.FileBlock]) {
    def take(from: Long, until: Long): Iterator[Bytes] = windows.iterator.filter { b =>
      b.offset < until && b.offset + b.bytes.size > from
    }.map { b => b.bytes.slice((from - b.offset).max(0L).toInt, (until - b.offset).min(b.bytes.size.toLong).toInt) }
  }
  private def fileBytes(in: Input, file: Record.File): FileBytes = {
    val k = key(file)
    check(k, file.length.length >= 0L && file.length.length <= population.originRawBytes, Refusal.Limit)
    val windows = in.group(Logical.FileBlock, k.parts).map(_.asInstanceOf[Record.FileBlock])
    checked(k, Refusal.InvalidBytes) {
      val proof = new ByteCheck(file.length)
      windows.foreach { block =>
        check(key(block), block.file == file.id, Refusal.MissingLink)
        proof.block(block.offset, block.bytes)
      }
      proof.finish()
    }
    FileBytes(file, windows)
  }

  private def revisionFiles(in: Input, row: Record.Revision): Vector[Record.RevisionFile] = {
    val k = key(row)
    val files = in.group(Logical.RevisionFile, k.parts).map(_.asInstanceOf[Record.RevisionFile])
    check(k, files.size == row.files && files.zipWithIndex.forall { (f, i) =>
      f.revision == row.id && f.file == i && f.origin == FileId(row.origin, i)
    }, Refusal.InvalidDensity)
    files
  }

  /** Shared logical file addresses only; Files placement gets bytes from the held immutable objects. */
  private[clickhouse] def filesMetadata(in: Input, row: Record.Revision): (Vector[Record.RevisionFile], Vector[Record.File]) = {
    val files = revisionFiles(in, row)
    val finalFiles = in.group(Logical.File, originKey(Logical.Origin, row.origin).parts).map(_.asInstanceOf[Record.File])
    check(key(row), finalFiles.size == files.size && finalFiles.zipWithIndex.forall((f, i) => f.id == FileId(row.origin, i)), Refusal.InvalidDensity)
    files -> finalFiles
  }

  /** Build one revision delta. Older prefixes are rehashed from the wire bytes, but only the new
    * content goes into product INSERTs. A complete plan fitting memory is never authority to name a stage. */
  def cut(in: Input, src: Record.Source, row: Record.Revision, previous: Option[StoredRevision], storage: StorageLimits): Cut = {
    val k = key(row)
    val o = origin(in, row.origin)
    val envelope = body(in, row, ValueField.Envelope, row.envelope, limits.envelopeBytes)
    check(k, row.id.session == src.session && !src.tombstone && row.id.revision > 0 && row.id.revision <= src.revision && o.session == src.session, Refusal.MissingLink)
    check(k, Uploads.sourceKey(ClickHouseTransferArchiveProducts.envelope(k, envelope).source) == src.sourceKey, Refusal.MissingLink)
    val legacy = row.origin.isInstanceOf[ArchiveOrigin.Legacy]
    val prior = previous.filter(p => ClickHouseTransferArchiveProducts.origin(p) == row.origin)
    check(k, !legacy || prior.isEmpty)
    val ordinal = prior.fold(0)(_.segments)
    val first = prior.fold(0)(_.messages)
    val firstRecord = prior.fold(0)(_.records)
    val files = revisionFiles(in, row)
    val originFiles = in.group(Logical.File, key(o).parts).map(_.asInstanceOf[Record.File])
    val heldMessages = in.group(Logical.Message, key(o).parts).map(_.asInstanceOf[Record.Message])
    check(k, heldMessages.size == o.messageEnd && row.messages >= first && row.messages <= o.messageEnd &&
      o.messageEnd <= population.originMessages && heldMessages.map(_.id).distinct.size == heldMessages.size, Refusal.InvalidDensity)
    check(k, originFiles.size == row.files && originFiles.zipWithIndex.forall((f, index) => f.id == FileId(row.origin, index)), Refusal.InvalidDensity)
    if (legacy) check(k, o.rawPath.isEmpty && o.recordEnd == 0 && o.messageEnd == row.messages)
    else check(k, files.size == 1 && o.rawPath.contains(files.head.path) && row.prefix.nonEmpty)
    prior.foreach { old =>
      check(k, files.map(_.path) == old.files.map(_.path).toVector && files.zip(old.files).forall((f, p) => f.prefix.length >= p.bytes), Refusal.InvalidDensity)
    }

    var messages = MessageCut.empty
    var fragmentOrdinal = 0L
    val stagedMessages = Vector.newBuilder[StagedRow]
    val stagedFragments = Vector.newBuilder[StagedRow]
    val room = storage.stagedRowBytes - Measure.json(src.owner)
    heldMessages.iterator.take(row.messages).zipWithIndex.foreach { (m, i) =>
      check(key(m), m.position == i && m.origin == row.origin, Refusal.InvalidDensity)
      val product = messageRow(m, body(in, m, ValueField.Message, m.message, population.valueBytes), room, population.valueBytes)
      check(key(m), product.bytes <= population.originMessageBytes - messages.bytes, Refusal.Limit)
      // The independent readback returns this row's value and companions on one answer line, under the same room.
      val wire = product.row.values.iterator.collect { case StagedValue.Text(text) => utf8(text).size.toLong }.sum
      check(key(m), product.bytes <= nativeRowRoom(storage.answerBytes) && wire <= nativeRowRoom(storage.answerBytes), Refusal.Limit)
      messages = messages.append(product.message, product.bytes)
      if (i >= first) {
        stagedMessages += product.row
        product.fragments(fragmentOrdinal).foreach { fragment => stagedFragments += fragment; fragmentOrdinal += 1 }
      }
    }

    val nativeEpoch = epoch(row.origin)
    val hash = MessageDigest.getInstance("SHA-256")
    val resumable = Option.unless(legacy)(ResumableSha256())
    val digestRows = in.group(Logical.RecordKey, key(o).parts).map(_.asInstanceOf[Record.RecordKey]).iterator.buffered
    val stagedKeys = Vector.newBuilder[StagedRow]
    val rawPlans = Vector.newBuilder[RawFiles.AtFile]
    var rawOrdinal = 0L
    var consumed = 0L
    var records = 0
    files.zip(originFiles).foreach { (f, actual) =>
      val fk = key(f)
      val end = f.prefix.length
      val start = prior.fold(0L)(_.files(f.file).bytes)
      check(fk, end >= start && end <= actual.length.length, Refusal.InvalidDensity)
      check(fk, actual.length.length <= population.originRawBytes - consumed, Refusal.Limit)
      consumed += actual.length.length
      val data = fileBytes(in, actual)
      checked(fk, Refusal.InvalidBytes) {
        val proof = new ByteCheck(f.prefix)
        var lf = end == 0L
        val parts = data.take(0L, end).map { part =>
          proof.block(proof.offset, part)
          val bytes = part.toArray
          hash.update(bytes); resumable.foreach(_.update(bytes))
          lf = bytes.last == '\n'.toByte
          part
        }
        ClickHouseTransferArchiveFiles.recordDigests(fk, parts, population.originRawBytes.toInt).foreach { digests =>
          check(fk, records < population.originRecords, Refusal.Limit)
          if (!legacy) {
            digests.foreach { d =>
              check(fk, digestRows.hasNext && digestRows.next() == Record.RecordKey(row.origin, records, d), Refusal.InvalidDensity)
            }
            if (records >= firstRecord) keyRow(row.origin, records, digests).foreach(stagedKeys += _)
          }
          records += 1
        }
        proof.finish()
        check(fk, legacy || lf, Refusal.InvalidBytes)
      }
      if (end > start) {
        val planned = ClickHouseTransferArchiveFiles.prepare(f.origin, src.session, nativeEpoch, row.binding, start, rawOrdinal,
          (end - start).toInt, data.take(start, end), population.originRawBytes.toInt)
        rawOrdinal += planned.plan.lengths.size
        rawPlans += planned
      }
    }
    check(k, records >= firstRecord && (legacy || records <= o.recordEnd) &&
      (!digestRows.hasNext || (!legacy && digestRows.head.index >= records)), Refusal.InvalidDensity)
    val raw = rawPlans.result()
    val msg = stagedMessages.result()
    val fragment = stagedFragments.result()
    val keys = stagedKeys.result()
    val columns = Vector(msg, raw.flatMap(_.rows), keys, fragment)
    val inserts = ChronicleTables.SegmentTables.zip(columns).collect { case (table, data) if data.nonEmpty =>
      ProductInsert(table, src.owner, src.session.toString, data)
    }.toVector
    val assigned = revisionRow(row, envelope, Option.when(legacy)(nativeEpoch), ordinal + (if (inserts.isEmpty) 0 else 1), files,
      messages, RawCut(records, Digest(hash.digest().toVector), resumable.map(_.state.toVector)), limits.envelopeBytes)
    val coordinate = segmentCoordinate(row, assigned)
    Cut(assigned, Plan(inserts, acknowledgements => {
      check(k, acknowledgements.size == inserts.size, Refusal.MissingLink)
      if (inserts.isEmpty) Vector(assigned)
      else {
        val stages = ChronicleTables.SegmentTables.map(table => acknowledgements.find(_.table == table).fold("")(_.id)).toVector
        val segment = StoredSegment(src.session, nativeEpoch, ordinal, first, msg.size,
          raw.map(f => RawRange(f.file, f.offset, f.plan.length)).toList, firstRecord, records - firstRecord, fragment.size, stages)
        val named = segmentRow(row, segment, acknowledgements, src.owner, coordinate, (ordinal, first, firstRecord))
        Vector(assigned, named) ++ raw.flatMap(_.index(ordinal, stages(1)))
      }
    }))
  }

  def validateOrigin(in: Input, row: Record.Origin, current: Vector[Record.Revision]): Unit = {
    val k = key(row)
    val cuts = current.filter(_.origin == row.id)
    check(k, cuts.nonEmpty, Refusal.MissingLink)
    check(k, current.dropWhile(_.origin != row.id).takeWhile(_.origin == row.id) == cuts, Refusal.InvalidDensity)
    val latest = cuts.last
    val files = revisionFiles(in, latest)
    val actual = in.group(Logical.File, k.parts)
    check(k, latest.messages == row.messageEnd && latest.prefix.fold(0)(_.recordCount) == row.recordEnd &&
      actual == files.map(f => Record.File(f.origin, f.prefix)), Refusal.InvalidDensity)
    val keys = in.group(Logical.RecordKey, k.parts).map(_.asInstanceOf[Record.RecordKey])
    check(k, keys.forall(r => r.index >= 0 && r.index < row.recordEnd), Refusal.InvalidDensity)
  }

  def receipt(in: Input, row: Record.IngestReceipt, src: Record.Source, committed: Vector[CommittedUpload]): (Json, IngestReceipt, Plan) = {
    val k = key(row)
    val value = body(in, row, ValueField.Result, row.result, limits.envelopeBytes)
    val result = checked(k, Refusal.InvalidRecord)(Wire.decode(IngestReceipt.codecJson, value))
    check(k, row.owner == src.owner && row.sourceKey == src.sourceKey && result.sessionId == src.session && (src.tombstone || result.revision <= src.revision), Refusal.MissingLink)
    (value, result, hold(Vector(receiptRow(row, src.session, value, committed, limits.envelopeBytes))))
  }
  def tombstone(in: Input, src: Record.Source): (ClickHouseTransferSources.Receipts, Plan) = {
    val proof = ClickHouseTransferSources.receipts(src, limits)
    in.group(Logical.IngestReceipt, Vector(Part.Text(src.owner), Part.Text(src.sourceKey))).foreach { line =>
      val r = line.asInstanceOf[Record.IngestReceipt]
      val (value, _, _) = receipt(in, r, src, Vector.empty)
      proof.add(r, value, Vector.empty)
    }
    proof -> hold(ClickHouseTransferSources.tombstoneRows(src, proof))
  }
  def live(in: Input, src: Record.Source, first: Row, head: Row, assigned: RevisionId => Row,
    root: Option[chronicle.storage.files.RootBinding] = None): ClickHouseTransferSources.LivePlan = {
    val publication = src.published.map { id =>
      val g = in.need(ClickHouseTransferPublicationCoreValues.generationKey(src.session, id)).asInstanceOf[Record.Generation]
      ClickHouseTransferPublicationCoreValues.frozenHead(g.id, g.retired)
      val rev = RevisionId(g.id.session, g.revision)
      val selection = revision(in, rev)
      ClickHouseTransferSources.publication(src, g, ClickHouseTransferSources.assigned(src, selection, assigned(rev), limits, root))
    }
    val base = revision(in, RevisionId(src.session, 1))
    val current = revision(in, RevisionId(src.session, src.revision))
    ClickHouseTransferSources.livePlan(src, ClickHouseTransferSources.assigned(src, base, first, limits, root),
      ClickHouseTransferSources.assigned(src, current, head, limits, root), publication, limits, root)
  }
  def sourcePlan(in: Input, src: Record.Source, storage: StorageLimits): Plan = {
    if (src.tombstone) tombstone(in, src)._2
    else {
      val all = revisions(in, src.session)
      check(key(src), all.size == src.revision && all.indices.forall(i => all(i).id.revision == i + 1), Refusal.InvalidDensity)
      // Only the first request and the head's cumulative metadata are used here. Segment addresses
      // are assigned separately by each revision's promotion against its already installed predecessor.
      def at(index: Int): Row = cut(in, src, all(index), None, storage).row
      val first = at(0)
      val head = if (all.size == 1) first else at(all.size - 1)
      val plan = live(in, src, first, head, rev => rev.revision match {
        case 1 => first
        case n if n == src.revision => head
        case n => at(n - 1)
      })
      Plan(plan.inserts, plan.control)
    }
  }
  def empty: Plan = NoPlan
}
