package chronicle.storage.clickhouse

import chronicle.{ArchiveProjection, Uploads, Wire}
import chronicle.api.{IngestReceipt, UploadOpen, UploadPhase}
import chronicle.storage.files.RootBinding
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.util.UUID
import scala.collection.mutable
import ponygirls.clickhouse.{Columns, Row}

/** Kind 18 plans. These build product rows, not migration rows. The caller owns all units and INSERTs. */
private[clickhouse] object ClickHouseTransferSources {
  import ClickHouseTransferArchiveProducts.{CommittedUpload, ProductCharge, charge, envelope, origin, receiptRow}
  import ClickHouseTransferArchiveValues.*
  import ClickHouseTransferKindSeam.{Acknowledged, ProductInsert}

  final case class Limits(sources: Int, byOwner: Int, byReceipt: Int, receiptBytes: Long, locatorBytes: Long, envelopeBytes: Long,
    fragmentRows: Int, fragmentBytes: Long, insertBytes: Long) {
    require(sources > 0 && byOwner > 0 && byReceipt > 0 && receiptBytes > 0 && locatorBytes > 0 && envelopeBytes > 0 &&
      fragmentRows > 0 && fragmentBytes > 0 && insertBytes > 0)
  }
  val measured: Limits = Limits(64, 32, 8, 8192, 131072, 16384, 32, 65536, 131072)
  def sourceKey(id: UUID): Key = Key(Kind.Source, Vector(Part.Id(id)))
  private val family = Key(Kind.Source, Vector.empty)
  private val StageClockWidth = RawFiles.StageWidthPlaceholder.length - 37
  def stageName(id: String): Boolean = id.length == RawFiles.StageWidthPlaceholder.length &&
    id.take(StageClockWidth).forall(c => c >= '0' && c <= '9') && id.charAt(StageClockWidth) == '-' &&
    scala.util.Try(UUID.fromString(id.drop(StageClockWidth + 1))).toOption.exists(_.toString == id.drop(StageClockWidth + 1))
  private def atSource[A](key: Key)(work: => A): A = try work catch { case e: TransferFailure => refuse(key, e.code) }
  def supported(limits: Limits): Unit = check(family, limits.sources <= measured.sources && limits.byOwner <= measured.byOwner &&
    limits.byReceipt <= measured.byReceipt && limits.receiptBytes <= measured.receiptBytes && limits.locatorBytes <= measured.locatorBytes && limits.envelopeBytes <= measured.envelopeBytes &&
    limits.fragmentRows <= measured.fragmentRows && limits.fragmentBytes <= measured.fragmentBytes && limits.insertBytes <= measured.insertBytes, Refusal.Limit)

  private[clickhouse] val AnswerFrame = 256L
  private[clickhouse] val PointRow = 81920L
  private val EscapeRoom = 8L
  private def frames(cap: Int): Long = (cap.toLong + 1L) * AnswerFrame
  private[clickhouse] def answerRoom(answerBytes: Long, cap: Int, bytes: Long): Long =
    ((answerBytes - frames(cap)) / EscapeRoom).min(bytes)
  // Hold a complete maximum-sized projection on any admitted handle. This also covers the refusal framing at EOF.
  def minimumAnswerBytes(limits: Limits): Long = {
    supported(limits)
    Vector(limits.sources -> limits.locatorBytes, limits.byOwner -> limits.locatorBytes, limits.byReceipt -> limits.receiptBytes,
      limits.fragmentRows -> limits.fragmentBytes, 1 -> PointRow).iterator.map { (cap, bytes) => frames(cap) + EscapeRoom * bytes }.max
  }
  private[clickhouse] def checkAnswer(limits: Limits, answerBytes: Long): Unit =
    check(family, answerBytes >= minimumAnswerBytes(limits), Refusal.Limit)

  def store(placement: Placement): Unit = check(family, placement == Placement.Store, Refusal.Placement)
  def shape(source: Record.Source): Unit = {
    val key = sourceKey(source.session)
    check(key, source.revision > 0 && !(source.tombstone && source.published.nonEmpty))
    identity(key, source.owner, source.sourceKey)
  }
  def identity(key: Key, owner: String, sourceDigest: String): Unit = {
    check(key, owner.nonEmpty)
    check(key, Keys.fits(owner), Refusal.AccountKey)
    check(key, digest(key, sourceDigest).hex == sourceDigest)
  }

  /** A receipt maximum is meaningful only in the permanent mapping's owner/key/result-session group. */
  final class Receipts private[ClickHouseTransferSources] (val source: Record.Source, val limits: Limits) {
    private val key = sourceKey(source.session)
    private val requests = mutable.HashSet.empty[UUID]
    private var largest = Option.empty[Int]
    private var room = limits.receiptBytes
    private var sealedGroup = false
    /** Kind 28 supplies the checked, planned header of the latest attempt for this receipt identity,
      * if present. Its declaration and enclosing native row must fit the same projection as readback. */
    def add(receipt: Record.IngestReceipt, result: Json, latestAttempts: Vector[Row]): Unit = atSource(key) {
      checked(key, Refusal.InvalidRecord) {
        check(key, !sealedGroup)
        check(key, (receipt.owner, receipt.sourceKey) == ((source.owner, source.sourceKey)), Refusal.MissingLink)
        check(key, !requests(receipt.request), Refusal.Duplicate)
        check(key, requests.size < limits.byReceipt, Refusal.Limit)
        check(key, latestAttempts.size <= 1, Refusal.Duplicate)
        val committed = latestAttempts.flatMap { row =>
          val upload = checkedUpload(key, row, 0L, limits)
          val attempt = upload.attempt
          check(key, (attempt.owner, attempt.key, attempt.requestId) == ((source.owner, source.sourceKey, receipt.request)), Refusal.MissingLink)
          upload.committed
        }
        // Retain only the request identity and maximum, never a receipt or upload payload.
        val native = receiptRow(receipt, source.session, result, committed, limits.envelopeBytes)
        val weight = projectionBytes(native)
        check(key, weight <= room, Refusal.Limit)
        checkSelected(key, result, limits.envelopeBytes)
        room -= weight
        requests += receipt.request
        val next = Wire.decode(IngestReceipt.codecJson, result).revision
        largest = Some(largest.fold(next)(_.max(next)))
      }
    }
    private[ClickHouseTransferSources] def seal(): Unit = { sealedGroup = true }
    def maximum: Int = largest.getOrElse(refuse(key, Refusal.MissingLink))
  }
  def receipts(source: Record.Source, limits: Limits): Receipts = {
    supported(limits)
    shape(source)
    check(sourceKey(source.session), source.tombstone)
    new Receipts(source, limits)
  }
  def tombstoneRows(source: Record.Source, evidence: Receipts): Vector[Row] = {
    shape(source)
    val key = sourceKey(source.session)
    check(key, source.tombstone && evidence.source == source)
    check(key, evidence.maximum == source.revision, Refusal.ManifestMismatch)
    Vector(SourceRow.row(source.owner, source.sourceKey, source.session), tombstone(source.session, source.owner))
  }
  def tombstone(id: UUID, owner: String): Row =
    Row(ChronicleKinds.Tombstone.name, ChronicleKinds.Tombstone.key(id), owner, Columns.empty)

  private[clickhouse] def projectionBytes(row: Row): Long = {
    def size(text: String): Long = text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong
    size(row.key) + size(row.body) + size(row.columns.s1) + size(row.columns.s2)
  }
  private[clickhouse] def checkSelected(key: Key, value: Json, bytes: Long): Unit = {
    canonicalSize(key, value, bytes)
    check(key, value.noSpaces.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong <= bytes, Refusal.Limit)
  }

  private[clickhouse] def uploadFields(limits: Limits): Vector[(String, Long)] =
    Vector("declaration" -> limits.envelopeBytes, "receipt" -> limits.envelopeBytes)

  private[clickhouse] final case class CheckedUpload(attempt: StoredUpload, result: Json) {
    val digest: String = Uploads.declarationDigest(attempt.declaration)
    def committed: Option[CommittedUpload] = Option.when(attempt.phase == UploadPhase.Committed)(
      CommittedUpload(attempt.id, attempt.owner, attempt.key, attempt.requestId, attempt.source, digest, result))
  }
  private[clickhouse] def checkedUpload(key: Key, native: Row, stamp: Long, limits: Limits): CheckedUpload = {
    import Stored.*
    val kind = ChronicleKinds.Upload
    check(key, native.kind == kind.name && native.columns.a1.isEmpty && native.columns.a2.isEmpty)
    check(key, native.key.length.toLong + native.body.length + native.columns.s1.length + native.columns.s2.length <= PointRow &&
      projectionBytes(native) <= PointRow, Refusal.Limit)
    val fields = Stored.fields(kind, native.body)
    val selected = uploadFields(limits).map { (name, bytes) =>
      val value = fields.json(kind, name)
      checkSelected(key, value, bytes)
      value
    }
    val attempt = ClickHouseUploadRows.attempt(native, stamp)
    same(key, selected.head, Wire.encode(UploadOpen.codecJson, attempt.declaration))
    CheckedUpload(attempt, selected(1))
  }

  /** Later B obtains these cuts from the checked kind-19 assignment, including its private legacy epoch.
    * Compare the restored semantic envelope before letting it supply names, text or timestamps. */
  def assigned(source: Record.Source, portable: Record.Revision, native: Row, limits: Limits, root: Option[RootBinding] = None): StoredRevision = {
    val key = sourceKey(source.session)
    check(key, native.body.length.toLong + native.key.length + native.columns.s1.length + native.columns.s2.length <= PointRow,
      Refusal.Limit)
    check(key, projectionBytes(native) <= PointRow, Refusal.Limit)
    checked(key, Refusal.InvalidRecord) {
      val cut = RevRow.value(native)
      check(key, native.kind == RevRow.kind.name && native.key == RevRow.key(portable.id.session, portable.id.revision) &&
        cut.source == source.session && cut.binding == portable.binding && cut.messages == portable.messages &&
        cut.files.size == portable.files && atSource(key)(origin(cut, root)) == portable.origin && native.columns.n2 == cut.described &&
        RevRow.extent(native.key, native.columns.s1, native.columns.s2, native.columns.n1) == cut.extent, Refusal.MissingLink)
      restored(key, portable.envelope, cut.envelope, limits.envelopeBytes)
      check(key, portable.digest.contains(request(source.session, source.sourceKey, cut, limits, root).digest), Refusal.InvalidBytes)
      cut
    }
  }

  /** A checked pointer to the generation's own assigned revision, which may be older than the live head. */
  final class Publication private[ClickHouseTransferSources] (val source: Record.Source, val pointer: PublishedGeneration)
  def publication(source: Record.Source, generation: Record.Generation, revision: StoredRevision): Publication = {
    val key = sourceKey(source.session)
    check(key, !source.tombstone && source.published.contains(generation.id.id) && generation.id.session == source.session &&
      revision.source == source.session && revision.revision == generation.revision && !generation.retired &&
      generation.revision > 0 && generation.revision <= source.revision, Refusal.MissingLink)
    val pointer = generation.lineage match {
      case Some(lineage) =>
        check(key, lineage.version >= 0)
        PublishedGeneration.Lineage(generation.id.id, generation.revision, lineage.id, lineage.version)
      case None => PublishedGeneration.Flat(generation.id.id, generation.revision)
    }
    new Publication(source, pointer)
  }

  private[clickhouse] def request(id: UUID, sourceDigest: String, cut: StoredRevision, limits: Limits,
    root: Option[RootBinding] = None): chronicle.api.IngestRequest = {
    val key = sourceKey(id)
    check(key, cut.source == id && cut.revision > 0 && cut.messages >= 0, Refusal.MissingLink)
    atSource(key)(origin(cut, root))
    checkSelected(key, cut.envelope, limits.envelopeBytes)
    val value = envelope(key, cut.envelope)
    check(key, value.expectedRevision == cut.revision - 1 && Uploads.sourceKey(value.source) == sourceDigest, Refusal.MissingLink)
    digest(key, value.digest)
    value
  }

  final case class Cost(product: ProductCharge, largestControlLine: Long)
  private def price(key: Key, rows: Vector[Row], inserts: Vector[ProductInsert], storage: StorageLimits, limits: Limits): Cost =
    Cost(charge(key, rows, inserts, storage, limits.insertBytes), rows.iterator.map(RawFiles.maxControlLine).maxOption.getOrElse(0L))

  final class LivePlan private[ClickHouseTransferSources] (val source: Record.Source, val inserts: Vector[ProductInsert],
    val limit: Limits, held: StoredSource, producer: Row, description: HeadDescription) {
    private def rows(stage: String): Vector[Row] = Vector(SourceRow.row(source.owner, source.sourceKey, source.session),
      SrcRow.row(held), producer, SrcByRow.row(description.copy(metadataStage = stage)))
    def control(acknowledged: Vector[Acknowledged]): Vector[Row] = {
      val key = sourceKey(source.session)
      check(key, acknowledged.size == inserts.size, Refusal.MissingLink)
      val stage = inserts.zip(acknowledged).headOption.fold("") { (insert, ack) =>
        check(key, ack.table == insert.table && ack.namespace == insert.namespace && ack.source == insert.source &&
          stageName(ack.id), Refusal.MissingLink)
        ack.id
      }
      rows(stage)
    }
    def cost(storage: StorageLimits): Cost = price(sourceKey(source.session),
      rows(if (inserts.isEmpty) "" else RawFiles.StageWidthPlaceholder), inserts, storage, limit)
  }

  def livePlan(source: Record.Source, first: StoredRevision, head: StoredRevision, publication: Option[Publication], limits: Limits,
    root: Option[RootBinding] = None): LivePlan = {
    supported(limits)
    shape(source)
    val pointer = publication.map(_.pointer)
    val key = sourceKey(source.session)
    check(key, !source.tombstone && first.revision == 1 && head.revision == source.revision &&
      publication.forall(_.source == source) && pointer.map(_.generation) == source.published && pointer.forall(p => p.revision > 0 && p.revision <= head.revision), Refusal.MissingLink)
    val producer = ProducerRow.row(source.owner, source.session, request(source.session, source.sourceKey, first, limits, root).source)
    val payload = request(source.session, source.sourceKey, head, limits, root)
    val last = head.messageTime.orElse(ArchiveProjection.parsedTime(payload.metadata.endedAt).map(_.toString))
      .orElse(ArchiveProjection.parsedTime(payload.metadata.startedAt).map(_.toString))
    val description = HeadDescription(source.owner, source.session, head.revision, head.messages, last, "")
    val parts = metadata(key, payload, limits)
    val inserts = Option.when(parts.nonEmpty)(ProductInsert(ChronicleTables.Fragments, source.owner, source.session.toString,
      parts.zipWithIndex.map((value, i) => Content.fragmentRow(i.toLong, value)))).toVector
    new LivePlan(source, inserts, limits, StoredSource(source.session, source.owner, source.sourceKey, head.revision, head.epoch, pointer, false), producer, description)
  }

  def metadata(key: Key, payload: chronicle.api.IngestRequest, limits: Limits): Vector[String] = {
    val rows = Vector.newBuilder[String]
    var count = 0
    var bytes = 0L
    ArchiveProjection.metadataValues(payload.metadata, payload.source).iterator
      .flatMap(value => ArchiveProjection.fragments(chronicle.TextFold.fold(value))).foreach { value =>
        bytes += Measure.json(value)
        count += 1
        check(key, count <= limits.fragmentRows && bytes <= limits.fragmentBytes, Refusal.Limit)
        rows += value
      }
    rows.result()
  }

  def cost(source: Record.Source, proof: Receipts, storage: StorageLimits, limits: Limits): Cost = {
    check(sourceKey(source.session), proof.limits == limits, Refusal.Limit)
    price(sourceKey(source.session), tombstoneRows(source, proof), Vector.empty, storage, limits)
  }

  /** Frozen-stream caller: read kind 18 first; join other kinds by bounded passes over the frozen view.
    * A positive proof is recorded only after the actual ready-to-install plan has passed its cost check. */
  final class Census private[ClickHouseTransferSources] (val limits: Limits, answerBytes: Long) {
    private val bySession = mutable.LinkedHashMap.empty[UUID, Record.Source]
    private val mapping = mutable.Map.empty[(String, String), UUID]
    private val owners = mutable.Map.empty[String, (Int, Boolean)]
    private val verified = mutable.HashSet.empty[UUID]
    private var remaining = limits.locatorBytes
    def source(session: UUID): Option[Record.Source] = bySession.get(session)
    def source(owner: String, key: String): Option[Record.Source] = mapping.get(owner -> key).flatMap(bySession.get)
    def owner(id: String): Unit = owners.get(id).foreach((count, _) => owners(id) = count -> true)
    private[ClickHouseTransferSources] def add(row: Record.Source): Unit = {
      val key = sourceKey(row.session)
      shape(row)
      check(key, !bySession.contains(row.session) && !mapping.contains(row.owner -> row.sourceKey), Refusal.Duplicate)
      val (count, _) = owners.getOrElse(row.owner, 0 -> false)
      val bytes = locatorCost(row.owner, row.sourceKey)
      check(key, bySession.size < limits.sources && count < limits.byOwner && bytes <= remaining, Refusal.Limit)
      remaining -= bytes
      bySession(row.session) = row
      mapping(row.owner -> row.sourceKey) = row.session
      owners(row.owner) = (count + 1) -> false
    }
    private def prove(row: Record.Source): Unit = {
      val key = sourceKey(row.session)
      check(key, source(row.session).contains(row), Refusal.MissingLink)
      check(key, verified.add(row.session), Refusal.Duplicate)
    }
    def live(plan: LivePlan, storage: StorageLimits): Unit = {
      check(sourceKey(plan.source.session), plan.limit == limits, Refusal.Limit)
      check(sourceKey(plan.source.session), storage.answerBytes == answerBytes, Refusal.Limit)
      plan.cost(storage)
      prove(plan.source)
    }
    def dead(proof: Receipts, storage: StorageLimits): Unit = {
      check(sourceKey(proof.source.session), storage.answerBytes == answerBytes, Refusal.Limit)
      cost(proof.source, proof, storage, limits)
      prove(proof.source)
      proof.seal()
    }
    private[ClickHouseTransferSources] def complete(): Unit = bySession.valuesIterator.foreach { row =>
      check(sourceKey(row.session), owners(row.owner)._2 && verified(row.session), Refusal.MissingLink)
    }
  }
  /** Budget the reverse producer locator too. Frozen and native census charge the same address footprint. */
  def locatorCost(owner: String, key: String): Long = 512L + 8L * (owner.length + key.length) +
    4L * (Keys.text(owner).length + key.length + 36 + 2)
  def startCensus(placement: Placement, limits: Limits, answerBytes: Long): Census = {
    store(placement)
    checkAnswer(limits, answerBytes)
    new Census(limits, answerBytes)
  }
  /** The census of a directory archive's sources: the same, for the placement whose root is `root`. */
  def startCensusFiles(root: RootBinding, limits: Limits, answerBytes: Long): Census = {
    checkAnswer(limits, answerBytes)
    new Census(limits, answerBytes)
  }
  def admitSource(census: Census, row: Record.Source): Unit = census.add(row)
  def finishCensus(census: Census): Unit = census.complete()
}
