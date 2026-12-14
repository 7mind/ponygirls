package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.api.UploadOpen
import chronicle.storage.transfer.{ExportView, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import scala.collection.mutable

private[clickhouse] object ClickHouseTransferUploadsImportProof {
  import ClickHouseTransferArchiveProducts.{CommittedUpload, receiptKey, revisionKey}
  import ClickHouseTransferKindSeam.StageView
  import ClickHouseTransferUploadsChecks as check
  import ClickHouseTransferUploadsImportRows.values

  // Kind 27 reads the still-intact kind-28 prefix on each receipt focus. An HTTP LIMIT is not a work bound.
  val MaxAttempts = 8
  private val Kinds = Vector(Logical.TerminalUpload, Logical.UploadPart)
  def headerKey(id: java.util.UUID): Key = Key(Logical.TerminalUpload, Vector(Part.Id(id)))
  def admit(manifest: SealedManifest): Unit = {
    ClickHouseTransferArchiveProducts.placement(manifest.header.placement)
    admitKinds(manifest)
  }
  /** The Files entrance: a directory reservation, and the parents built for exactly it. */
  def admit(manifest: SealedManifest, parents: ClickHouseTransferArchiveParents): Unit = {
    check.filesScope(manifest.header.placement, parents, Some(Logical.FileExtent), None)
    admitKinds(manifest)
  }
  private def admitKinds(manifest: SealedManifest): Unit = {
    Kinds.foreach { kind =>
      val ranges = manifest.kinds(kind.ordinal).ranges
      check.census(kind, ranges)
      var left = if (kind == Logical.TerminalUpload) MaxAttempts.toLong else MaxAttempts.toLong * check.MaxMarkers
      ranges.foreach { r =>
        if (r.count > left) throw TransferFailure(Refusal.Limit, Some(kind), Some(r.range))
        left -= r.count
      }
    }
  }

  def ordered(proofs: Vector[check.IntentProof]): Unit = proofs.groupBy(p => (p.owner, p.sourceKey, p.request)).values.foreach { same =>
    val sorted = same.sortBy(_.serial)
    sorted.zip(sorted.drop(1)).foreach(check.intentOrder)
  }

  final class Census private[ClickHouseTransferUploadsImportProof] (committed: Map[Key, CommittedUpload], val frameBytes: Long) {
    def forReceipt(key: Key): Vector[CommittedUpload] = committed.get(key).toVector
  }
  def census(attempts: Vector[Record.TerminalUpload], binding: Digest, bounds: Bounds): Census = {
    val seen = mutable.HashSet.empty[Key]
    val answers = mutable.Map.empty[Key, CommittedUpload]
    var bytes = 0L
    attempts.zipWithIndex.foreach { (r, index) =>
      val at = key(r)
      check.need(index < MaxAttempts, at, Refusal.Limit)
      check.need(seen.add(at), at, Refusal.Duplicate)
      val v = values(r)
      val d = check.declaration(r, v.declaration)
      check.binding(r.owner, r.sourceKey, r.request, r.declarationDigest, d, at)
      check.need(r.attempt > 0 && v.receipt.isDefined == (r.terminal == Terminal.Committed), at)
      v.receipt.foreach { j =>
        val result = check.result(r, j)
        check.receipt(r, d, result, at)
        val address = receiptKey(r.owner, r.sourceKey, r.request)
        check.need(answers.put(address, CommittedUpload(r.upload, r.owner, r.sourceKey, r.request, r.session, r.declarationDigest, j)).isEmpty,
          at, Refusal.Duplicate)
      }
      bytes += frameBytes(r, binding)
      check.need(bytes <= bounds.bytes, at, Refusal.Limit)
    }
    ordered(attempts.map(check.intentProof))
    new Census(answers.toMap, bytes)
  }

  // Exact restored-frame charge; the digest and binding are fixed width, not dependency payloads in the journal.
  def frameBytes(r: Record, binding: Digest): Long = {
    import ClickHouseTransferStage.{Frame, given}
    val native = if (Kinds.contains(r.kind)) ClickHouseTransferUploadsImportRows.stage(r) else ClickHouseTransferArchiveImportFrames.stage(r)
    utf8(ClickHouseTransferRows.pack(Frame(binding.hex, Digest.hash(encode(r)).hex, native.document))).size.toLong
  }
  def staged(stage: StageView): Census = {
    val rows = Vector.newBuilder[Record.TerminalUpload]
    var last = Option.empty[Key]
    var count = 0
    var next = stage.next(Logical.TerminalUpload, Vector.empty, last)
    while (next.nonEmpty) {
      val r = next.get.asInstanceOf[Record.TerminalUpload]
      check.need(count < MaxAttempts, key(r), Refusal.Limit)
      rows += r
      count += 1
      last = Some(key(r))
      next = stage.next(Logical.TerminalUpload, Vector.empty, last)
    }
    census(rows.result(), stage.binding, stage.bounds)
  }

  def scan(view: ExportView, kind: Logical, bounds: Bounds)(retain: Record => Unit): IO[Unit] = {
    def at(after: Option[Cursor]): IO[Unit] = view.page(kind, after).flatMap { page =>
      IO { page.check(kind, after, view.witness.snapshot, bounds); page.records.foreach(retain) } *>
        page.next.fold(IO.unit)(position => IO.defer(at(Some(position))))
    }
    at(None)
  }
  def frozen(view: ExportView, manifest: SealedManifest, bounds: Bounds): IO[Vector[Record.TerminalUpload]] = IO.defer {
    admit(manifest)
    scanTerminals(view, manifest, bounds)
  }
  def frozen(view: ExportView, manifest: SealedManifest, bounds: Bounds, parents: ClickHouseTransferArchiveParents): IO[Vector[Record.TerminalUpload]] = IO.defer {
    admit(manifest, parents)
    scanTerminals(view, manifest, bounds)
  }
  private def scanTerminals(view: ExportView, manifest: SealedManifest, bounds: Bounds): IO[Vector[Record.TerminalUpload]] = {
    val summary = manifest.kinds(Logical.TerminalUpload.ordinal)
    val rows = Vector.newBuilder[Record.TerminalUpload]
    val proof = new KindAccumulator(Logical.TerminalUpload)
    var count = 0
    val read = if (summary.count == 0L) IO.unit else scan(view, Logical.TerminalUpload, bounds) {
      case r: Record.TerminalUpload =>
        check.need(count.toLong < summary.count, key(r), Refusal.ManifestMismatch)
        check.charge(r)
        rows += r
        proof.add(r)
        count += 1
      case other => check.refuse(key(other), Refusal.InvalidRecord)
    }
    read *> IO {
      if (proof.finish() != summary) throw TransferFailure(Refusal.ManifestMismatch, Some(Logical.TerminalUpload))
      rows.result()
    }
  }

  type Find = Key => Option[Record]
  def cutKeys(r: Record.TerminalUpload, d: UploadOpen, result: Option[chronicle.api.IngestReceipt]): Vector[RevisionId] =
    Option.when(d.base.nonEmpty)(RevisionId(r.session, d.expectedRevision)).toVector ++ result.map(a => RevisionId(r.session, a.revision))

  def dependencies(r: Record.TerminalUpload, v: check.Values, find: Find): check.Dependencies = {
    val at = key(r)
    val d = check.declaration(r, v.declaration)
    val result = v.receipt.map(check.result(r, _))
    val src = find(ClickHouseTransferArchiveImportPlan.sourceKey(r.session)).map(_.asInstanceOf[Record.Source])
    src.foreach(s => check.need(s.owner == r.owner && s.sourceKey == r.sourceKey, at, Refusal.MissingLink))
    def cut(n: Int): Option[check.Cut] = {
      val source = src.getOrElse(check.refuse(at, Refusal.MissingLink))
      val id = RevisionId(r.session, n)
      check.need(n > 0 && n <= source.revision, at, Refusal.MissingLink)
      val k = revisionKey(id)
      val line = find(k).map(_.asInstanceOf[Record.Revision])
      check.need(line.isDefined != source.tombstone, at, Refusal.MissingLink)
      line.map { rev =>
        val file = find(k.copy(kind = Logical.RevisionFile, parts = k.parts :+ Part.Num(0))).map(_.asInstanceOf[Record.RevisionFile])
          .getOrElse(check.refuse(at, Refusal.MissingLink))
        val end = rev.prefix.getOrElse(check.refuse(at, Refusal.MissingLink))
        check.need(rev.id == id && rev.origin == ArchiveOrigin.Epoch(r.epoch) && rev.files == 1 && file.revision == id && file.file == 0 &&
          file.origin == FileId(rev.origin, 0) && file.prefix.length == end.rawBytes && rev.digest.contains(file.prefix.sha256.hex) &&
          end.messageCount == rev.messages, at, Refusal.MissingLink)
        check.Cut(source.owner, source.sourceKey, id, r.epoch, file.path, file.prefix.sha256.hex, end)
      }
    }
    val ingest = result.map { expected =>
      val k = receiptKey(r.owner, r.sourceKey, r.request)
      val receipt = find(k).map(_.asInstanceOf[Record.IngestReceipt]).getOrElse(check.refuse(at, Refusal.MissingLink))
      val body = receipt.result match {
        case Value.SemanticJson(j) => j
        case _ => check.refuse(k, Refusal.InvalidRecord)
      }
      ClickHouseTransferArchiveProducts.receiptBinding(receipt, r.session, body,
        Vector(CommittedUpload(r.upload, r.owner, r.sourceKey, r.request, r.session, r.declarationDigest, v.receipt.get)), check.MaxRenderBytes)
      check.ReceiptBinding(receipt.owner, receipt.sourceKey, receipt.request, receipt.digest, expected)
    }
    check.Dependencies(d.base.flatMap(_ => cut(d.expectedRevision)), result.flatMap(a => cut(a.revision)), ingest)
  }
}
