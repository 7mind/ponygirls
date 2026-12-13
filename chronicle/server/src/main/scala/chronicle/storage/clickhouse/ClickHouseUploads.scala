package chronicle.storage.clickhouse

import chronicle.{Check, Config, DomainError, EpochWriter, IndexProfileCatalog, MessageChain, OwnerTarget, ResumableSha256, UploadPolicy, UploadStore, UploadValidation, Uploads}
import chronicle.api.{IngestReceipt, UploadLimits, UploadOpen, UploadPart, UploadPhase, UploadState}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{AnswerTooLarge, ClickHouseFailure, Parameter, ReadView, Row, SnapshotQuery, SnapshotTable, StagedRow, StagedTable, StagedValue, WriteView}
import scala.concurrent.duration.FiniteDuration

/** A part is prepared on the writer's turn (using only that unit's snapshot), then named with its ordinal, frontiers
  * and lease. A held commit and an arriving operation on this engine are ordered by the engine's queue; on another
  * engine the block's predecessor fences the entire decision. No unit that lost its block is made again here. */
private[clickhouse] final class ClickHouseUploads(storage: ClickHouseStorage, config: Config, catalog: IndexProfileCatalog, policy: UploadPolicy,
  decided: String => Unit) extends UploadStore {
  import ChronicleKinds.*
  import ClickHouseUploadRows.*
  import ClickHouseUploads.*

  val limits: UploadLimits = UploadPolicy.limits(config)
  private def state(view: ReadView, a: StoredUpload): UploadState = {
    val last = if (a.phase == UploadPhase.Open) a.lastPart
    else Option.when(a.parts > 0)(Part.key(a.id, a.parts - 1)).flatMap(view.get(Part.name, _)).map(part(_).digest)
    Uploads.state(a, limits).copy(lastPartSha256 = last)
  }
  private def enabled(view: ReadView, owner: String): Unit =
    Check(Keys.fits(owner) && Users.get(view, owner).exists(_.enabled), "unauthorized", "owner disabled")
  private def owned(view: ReadView, owner: String, id: UUID): StoredUpload = {
    enabled(view, owner)
    get(view, id).filter(_.owner == owner).getOrElse(throw DomainError("not-found", "upload not found"))
  }
  private def openPointer(view: ReadView, owner: String, key: String, p: Pointer): StoredUpload = {
    val a = required(view, p.id)
    if (a.owner != owner || a.key != key || a.phase != UploadPhase.Open || a.lease != p.lease) Stored.broken(UploadSrc)
    a
  }
  private def authority(view: ReadView, a: StoredUpload): Unit = {
    val pointer = active(view, a.owner, a.key).getOrElse(Stored.broken(UploadSrc))
    if (pointer.id != a.id || pointer.lease != a.lease) Stored.broken(UploadSrc)
  }
  private def current(view: WriteView, owner: String, id: UUID): StoredUpload = {
    val a = owned(view, owner, id)
    if (a.phase != UploadPhase.Open) a
    else {
      authority(view, a)
      if (a.lease > view.stamp) a else end(view, a, UploadPhase.Expired, None, None)
    }
  }
  private def settled[A](name: String)(work: WriteView => Either[DomainError, A]): A =
    storage.unit(name)(work).fold(error => throw error, identity)

  private def mapped(view: ReadView, owner: String, key: String): Option[UUID] = view.get(Source.name, SourceRow.key(owner, key)).map(SourceRow.source)
  private def source(view: ReadView, owner: String, key: String, mapped: Option[UUID]): Option[StoredSource] = mapped.map { id =>
    val s = view.get(Src.name, Src.key(id)).map(SrcRow.value).getOrElse {
      Uploads.unpurged(view.get(Tombstone.name, Tombstone.key(id)).nonEmpty)
      Stored.broken(Src)
    }
    Uploads.unpurged(s.tombstone)
    if (s.owner != owner || s.key != key) Stored.broken(Src)
    s
  }
  private def sameSource(view: ReadView, a: StoredUpload): Option[StoredSource] = {
    val s = source(view, a.owner, a.key, mapped(view, a.owner, a.key))
    Uploads.unmoved(s.fold(0)(_.head), s.forall(_.id == a.source), a.declaration)
    s
  }
  private def target(view: ReadView, owner: String): (OwnerTarget, Ingest.Indexing) = {
    val rows = Reads.all(view, Vector(Target.name -> Target.key(owner), OwnerAccess.preference(owner))).rows
    val target = rows(0).map(TargetRow.value(_)._2).getOrElse(Stored.broken(Target))
    val indexing = OwnerAccess.indexing(rows(1), storage.indexingPolicy)
    if (!catalog.knownProfiles(target.profile)) {
      if (indexing.allowed) catalog.resolve(target.profile)
      Check(Keys.fits(target.profile) && view.get(Profile.name, Profile.key(target.profile)).nonEmpty, "unavailable", "index profile is not registered")
    }
    target -> indexing
  }
  private def revision(view: ReadView, id: UUID, number: Int): StoredRevision =
    view.get(Rev.name, RevRow.key(id, number)).map(RevRow.value).getOrElse(Stored.broken(Rev))
  private def lease(view: ReadView): Long = Math.addExact(view.stamp, policy.ttl.toMillis)
  private def selected = storage.filePlacement.map(_.binding)
  private def baseOf(view: ReadView, a: StoredUpload): Option[StoredRevision] = a.declaration.base.map { _ =>
    val base = revision(view, a.source, a.declaration.expectedRevision)
    ClickHouseUploadFiles.checkBase(base, a.root)
    base
  }

  def open(owner: String, declaration: UploadOpen): UploadState = {
    Uploads.declared(declaration, config)
    val open = Uploads.stored(declaration)
    val key = Uploads.sourceKey(open.source)
    val digest = Uploads.declarationDigest(open)
    storage.unit(OpenUnit) { view =>
      enabled(view, owner)
      val mappedSource = mapped(view, owner, key)
      val binding = latest(view, owner, key, open.requestId)
      mappedSource.flatMap(id => view.get(Receipt.name, ReceiptRow.key(id, open.requestId))).map(ReceiptRow.value) match {
        case Some((bound, receipt)) =>
          Uploads.committedAs(bound, receiptDigest(digest))
          val b = binding.getOrElse(throw Uploads.committedElsewhere)
          val a = required(view, b.upload)
          if (a.phase != UploadPhase.Committed || a.owner != owner || a.key != key || a.requestId != open.requestId ||
            !mappedSource.contains(a.source) || b != intended(a) || b.digest != digest || !a.receipt.contains(receipt)) Stored.broken(Intent)
          state(view, a)
        case None =>
          binding.foreach(b => Uploads.boundTo(b.digest, digest))
          val previous = active(view, owner, key)
          previous.filter(_.live(view)) match {
            case Some(p) =>
              val a = openPointer(view, owner, key, p)
              if (a.requestId != open.requestId) throw Uploads.sourceBusy
              if (!binding.exists(_.upload == a.id)) Stored.broken(Intent)
              ClickHouseUploadFiles.checkAttempt(view, a, selected)
              state(view, a)
            case None =>
              target(view, owner)
              val known = source(view, owner, key, mappedSource)
              val head = known.fold(0)(_.head)
              Uploads.startable(head, open)
              val id = known.fold(UUID.randomUUID())(_.id)
              val root = selected
              ClickHouseFileRows.checkPlacement(ClickHouseFileRows.archiveRoot(view), root)
              val base = open.base.map { declared =>
                val rev = revision(view, id, head)
                ClickHouseUploadFiles.checkBase(rev, root)
                if (RevRow.rawEncoding(rev.rawState)._2.isEmpty || rev.files.size != 1 ||
                  !Uploads.continues(open, declared, rev.files.head.path, rev.files.head.sha256, rev.files.head.bytes, rev.messages, Content.unhex(rev.chain)))
                  throw Uploads.baseMismatch
                rev
              }
              Uploads.withinOwnerBound(liveCount(view, owner), policy)
              val initial = UploadFrontier(0, 0, 0L, base.fold(0)(_.messages), base.fold(0L)(_.files.head.bytes), base.fold(0)(_.records),
                base.fold(0L)(_.messageBytes), base.fold(0L)(_.fragments), base.fold(0)(_.segments), 0L,
                Some(base.flatMap(rev => RevRow.rawEncoding(rev.rawState)._2).getOrElse(Content.hex(ResumableSha256().state))), base.fold(Content.hex(MessageChain.initial))(_.chain), -1, None,
                base.flatMap(_.messageTime), Set.empty)
              val a = StoredUpload(UUID.randomUUID(), owner, key, id, base.fold(UUID.randomUUID())(_.epoch), binding.fold(1)(b => Math.incrementExact(b.serial)),
                open, UploadPhase.Open, initial, lease(view), None, cleaned = false, None, None, view.stamp, None, root)
              previous.foreach(p => end(view, openPointer(view, owner, key, p), UploadPhase.Expired, None, None))
              begin(view, a, digest)
              decided(OpenUnit)
              state(view, a)
          }
      }
    }
  }

  def status(owner: String, id: UUID): UploadState = storage.unit(StatusUnit)(view => state(view, current(view, owner, id)))
  def abort(owner: String, id: UUID): UploadState = storage.unit(AbortUnit) { view =>
    val a = current(view, owner, id)
    state(view, if (a.phase == UploadPhase.Open) end(view, a, UploadPhase.Aborted, None, None) else a)
  }

  private def replay(view: ReadView, a: StoredUpload, sent: UploadPart): Option[UploadState] = Option.when(sent.ordinal < a.parts) {
    val marker = view.get(Part.name, Part.key(a.id, sent.ordinal)).map(part).getOrElse(Stored.broken(Part))
    Uploads.replayed(marker.digest, sent)
    state(view, a)
  }

  private final case class Planned(before: StoredUpload, updated: StoredUpload, part: StoredUploadPart, layout: PartPlan)
  private def plan(view: WriteView, a: StoredUpload, sent: UploadPart, received: Uploads.Received, raw: Array[Byte]): Planned = {
    Uploads.admitted(config, a, sent, received)
    if (a.parts >= MaxParts) oversized("upload-parts", s"the upload cannot keep more than $MaxParts parts in one promotion and sweep")
    val base = baseOf(view, a)
    val pending = parents(view, storage.limits.statement, a, base, received)
    val layout = PartPlan.build(storage.limits, a, sent, received)
    val hash = storage.filePlacement.fold(ResumableSha256.resume(a.rawState))(ClickHouseUploadFiles.resume(view, a, base, _)).update(raw)
    val rawState = if (a.root.nonEmpty) ClickHouseFilePlacement.midstate(hash) else Content.hex(hash.state)
    val f = a.frontier
    val advanced = UploadFrontier(a.parts + 1, a.messages + received.messages.size, a.rawBytes + received.rawBytes,
      a.messageEnd + received.messages.size, a.rawEnd + received.rawBytes, f.recordEnd + received.records, f.messageBytes + layout.messageBytes,
      f.fragments + layout.fragmentBound, f.segments + layout.segment.size, f.indexRows + layout.indexRows,
      Some(rawState), Content.hex(MessageChain.extend(a.chain, received.messages)), math.max(a.maxRecordIndex, received.maxRecordIndex.getOrElse(-1)),
      Some(sent.sha256), (f.messageTime.map(Instant.parse).toList ++ received.messageTime).maxOption.map(_.toString), pending)
    val updated = a.copy(frontier = advanced, lease = lease(view))
    val prepared = StoredUploadPart(a.id, sent.ordinal, sent.sha256, layout.segment, layout.raw.toVector.flatMap(_.plan.lengths),
      Some(ClickHouseTransferUploadsChecks.ends(updated)), layout.file.map(_ => ClickHouseUploadFiles.DummyId))
    preflight(view, storage.limits, updated, prepared, layout.file)
    Planned(a, updated, prepared, layout)
  }

  private def accept(view: WriteView, ready: Planned, file: Option[ClickHouseUploadFiles.Installed]): UploadState = {
    val updated = ready.updated.copy(observed = view.stamp, lease = lease(view))
    val named = ready.part.copy(segment = ready.layout.stage(view, ready.before), file = file.map(_.reservation.id))
    file.foreach(ClickHouseUploadFiles.name(view, ready.before, named, _))
    view.relyOnLease(ready.before.lease)
    putOpen(view, updated)
    view.put(partRow(named))
    decided(PartUnit)
    state(view, updated)
  }

  private final class ReplayedPart(val answer: UploadState) extends RuntimeException
  def appendPart(owner: String, id: UUID, sent: UploadPart, bodyBytes: Long): UploadState = {
    val received = Uploads.received(sent, bodyBytes, config)
    lazy val raw = sent.raw.getBytes(UTF_8)
    def enter[A](view: WriteView)(fresh: StoredUpload => A): Either[DomainError, Either[UploadState, A]] = {
      val a = current(view, owner, id)
      Uploads.writable(a).toLeft {
        ClickHouseUploadFiles.checkAttempt(view, a, selected)
        sameSource(view, a)
        replay(view, a, sent).toLeft(fresh(a))
      }
    }
    def prepare(view: WriteView, a: StoredUpload): Planned = plan(view, a, sent, received, raw)
    try {
      if (!storage.filesystemUploads || received.rawBytes == 0L) settled(PartUnit)(view => enter(view)(a => accept(view, prepare(view, a), None)).map(_.merge))
      else settled(PreparePartUnit)(view => enter(view)(prepare(view, _))) match {
        case Left(answer) => answer
        case Right(ready) =>
          val placement = storage.filePlacement.getOrElse(ClickHouseFileRows.bindingFailure())
          def recheck(view: WriteView): Option[UploadState] = {
            val a = owned(view, owner, id)
            Uploads.writable(a).foreach(error => throw error)
            authority(view, a)
            if (a.lease <= view.stamp) throw Uploads.expired
            ClickHouseUploadFiles.checkAttempt(view, a, Some(placement.binding))
            sameSource(view, a)
            baseOf(view, a)
            replay(view, a, sent).orElse {
              Check(a.copy(observed = ready.before.observed) == ready.before, "conflict", "the upload frontier changed before acceptance")
              None
            }
          }
          ClickHouseUploadFiles.install(storage, placement, ready.layout.file.getOrElse(Stored.broken(Part)), raw) { view =>
            recheck(view).foreach(answer => throw new ReplayedPart(answer))
            view.relyOnLease(ready.before.lease)
          } { installed =>
            storage.publishUploadFile { view =>
              recheck(view) match {
                case Some(answer) => answer -> false
                case None => accept(view, ready, Some(installed)) -> true
              }
            }
          }
      }
    } catch {
      case replay: ReplayedPart => replay.answer
      case refused: ClickHouseFailure if refused.kind == ClickHouseFailure.Kind.LeaseEnded => throw Uploads.expired
    }
  }

  def commit(owner: String, id: UUID): IngestReceipt = try settled(CommitUnit) { view =>
    val a = current(view, owner, id)
    a.receipt.fold[Either[DomainError, IngestReceipt]] {
      Uploads.writable(a) match {
        case Some(refusal) => Left(refusal)
        case None =>
          val placement = storage.filePlacement
          ClickHouseUploadFiles.checkAttempt(view, a, placement.map(_.binding))
          val base = baseOf(view, a)
          val transient = placement.fold(a) { fs =>
            val state = ClickHouseUploadFiles.resume(view, a, base, fs).state
            a.copy(frontier = a.frontier.copy(rawState = Some(Content.hex(state))))
          }
          Uploads.failing(transient, a.frontier.pending.size.toLong) match {
            case Some(refusal) =>
              end(view, a, UploadPhase.Failed, Some(refusal.code), None)
              Left(refusal)
            case None =>
              val known = sameSource(view, a)
              val (admitted, indexing) = target(view, owner)
              decided(CommitUnit)
              Right(ClickHouseUploadCommit.publish(view, storage.limits, a, known, base, admitted, indexing)(storage.nameHead))
          }
      }
    }(Right(_))
  } catch { case excess: AnswerTooLarge => oversized("upload-promotion-answer", s"the promotion needs an answer of ${excess.measured} measured bytes; at most ${excess.most}") }
}

private[clickhouse] object ClickHouseUploads {
  import ChronicleKinds.*
  val OpenUnit = "openUpload"
  val PartUnit = "appendUploadPart"
  val CommitUnit = "commitUpload"
  val PreparePartUnit = "prepareUploadPart"
  val AbortUnit = "abortUpload"
  val StatusUnit = "uploadStatus"

  private val MaxParts = 128
  private val MaxOffsetRows = 4096L
  private val MaxStagedRows = 32768L
  private val MaxStagedBytes = 64L * 1024 * 1024
  private val MaxLookupKeys = 4096
  private val LookupBatch = 512L
  private val LookupAnswerRowBytes = 96L

  private def oversized(state: String, why: String): Nothing = RawFiles.oversized(state, why)
  def liveCount(view: ReadView, owner: String): Int = Math.toIntExact(view.select(SnapshotQuery(
    "SELECT count() AS live FROM owner_attempts WHERE t1 > {now:Int64}", List(SnapshotTable("owner_attempts", UploadBy.name, UploadBy.prefix(owner))),
    List("now" -> Parameter.Whole(ClickHouseUploadRows.micros(view.stamp)))))(_.whole("live")).head)

  /** A batch asks only which digests it supplied exist; no transcript or record contents cross the wire. The stage
    * names are the base revision's and this attempt's alone, never the source's other epochs or attempts. */
  private def found(view: ReadView, within: FiniteDuration, a: StoredUpload, base: Option[StoredRevision], candidates: Set[String], table: StagedTable,
    expression: String): Set[String] = {
    val slot = ChronicleTables.SegmentTables.indexOf(table) + 1
    val held = base.map(Content.Held(a.owner, _))
    val privateStage = s"stage IN (SELECT a1[$slot] FROM accepted)"
    val named = s"(namespace = {owner:String} AND source = {source:String} AND $privateStage${held.fold("")(h => s" OR (${h.rows(slot)})")})"
    val params = held.fold(List("owner" -> Parameter.Text(a.owner), "source" -> Parameter.Text(a.source.toString)))(_.parameters)
    val tables = SnapshotTable("accepted", Part.name, Part.prefix(a.id)) :: held.map(_.table).toList
    val width = (view.maxAnswerBytes / LookupAnswerRowBytes).max(1L).min(LookupBatch).toInt
    candidates.toVector.sorted.grouped(width).flatMap { keys =>
      view.select(SnapshotQuery(s"SELECT DISTINCT matched FROM (SELECT $expression AS matched FROM ${table.name} WHERE $named) " +
        "WHERE matched IN (SELECT arrayJoin(JSONExtract({keys:String}, 'Array(String)')))", tables,
        params :+ ("keys" -> Parameter.Text(Json.fromValues(keys.map(Json.fromString)).noSpaces)), Some(within)))(_.text("matched"))
    }.toSet
  }

  private def parents(view: ReadView, within: FiniteDuration, a: StoredUpload, base: Option[StoredRevision], content: Uploads.Received): Set[String] = {
    val messageIds = content.messages.iterator.map(m => Uploads.key(m.id)).toSet
    val parents = content.parents.iterator.map(_._2).toSet
    val requested = messageIds ++ parents
    if (requested.size > MaxLookupKeys) oversized("upload-lookup", s"a part asks about ${requested.size} keys; at most $MaxLookupKeys can be checked")
    val messages = if (a.messageEnd == 0) Set.empty[String] else found(view, within, a, base, requested, ChronicleTables.Messages, "lower(hex(SHA256(message_id)))")
    if ((messages intersect messageIds).nonEmpty) throw Uploads.duplicateIds
    val unresolved = parents -- messages
    val records = if (a.recordEnd == 0) Set.empty[String] else found(view, within, a, base, unresolved, ChronicleTables.Records, "arrayJoin(splitByChar(' ', keys))")
    val pending = (a.frontier.pending -- content.keys) ++ (unresolved -- records)
    if (pending.size > MaxLookupKeys) oversized("upload-parents", s"a part leaves ${pending.size} pending parents; an upload can keep $MaxLookupKeys")
    pending
  }

  private def preflight(view: WriteView, limits: StorageLimits, a: StoredUpload, p: StoredUploadPart, file: Option[ClickHouseUploadFiles.ObjectPlan]): Unit = {
    val attempt = ClickHouseUploadRows.attemptRow(a)
    val part = ClickHouseUploadRows.partRow(p)
    if (Measure.of(part) > ClickHouseUploadRows.PartRowBytes || Measure.of(part) > limits.rowBytes)
      oversized("upload-part-row", "the part's ordinal row would no longer fit one bounded answer")
    val byOwner = Row(UploadBy.name, UploadBy.key(a.owner, a.id), "", ponygirls.clickhouse.Columns.empty)
    val bySource = Row(UploadSrc.name, UploadSrc.key(a.owner, a.key), a.id.toString, ponygirls.clickhouse.Columns.empty)
    file.foreach { f =>
      List(f.reserveRow, f.claimRow).foreach { row =>
        if (view.unitLimits.rows < 2 || Measure.HeaderBytes + Measure.of(row) > view.unitLimits.bytes ||
          RawFiles.maxControlLine(row) > view.unitLimits.rowJson)
          oversized("upload-file-reservation", "the upload's reservation or erase ticket does not fit its block")
      }
    }
    val rows = List(attempt, part, byOwner, bySource) ++ file.toList.flatMap(_.acceptRows)
    val bytes = Measure.HeaderBytes + rows.iterator.map(Measure.of).sum
    if (rows.size + 1 > view.unitLimits.rows || bytes > view.unitLimits.bytes || rows.exists(RawFiles.maxControlLine(_) > view.unitLimits.rowJson))
      oversized("upload-part-block", s"the part needs ${rows.size + 1} versions and $bytes measured bytes in its naming block")
  }

  private def encoded(owner: String, a: StoredUpload, table: StagedTable, row: StagedRow): Long = {
    val fields = List("namespace", "source", "stage", "ordinal") ++ table.columns.map(_.name)
    val framing = fields.iterator.map(_.length.toLong + 3L).sum + fields.size + 2L
    framing + Measure.json(owner) + Measure.json(a.source.toString) + Measure.json(RawFiles.StageWidthPlaceholder) + row.ordinal.toString.length +
      row.values.iterator.map { case StagedValue.Text(value) => Measure.json(value); case _ => Stored.broken(Part) }.sum
  }

  private final case class PartPlan(segment: Option[StoredSegment], raw: Option[RawFiles.AtFile], file: Option[ClickHouseUploadFiles.ObjectPlan], body: Vector[(StagedRow, Long)],
    messages: Vector[StagedRow], records: Vector[StagedRow], fragments: Vector[StagedRow], messageBytes: Long, fragmentBound: Long, indexRows: Long) {
    def stage(view: WriteView, a: StoredUpload): Option[StoredSegment] = segment.map { s =>
      val staging = view.staging
      val stages = Vector(Content.insert(staging, ChronicleTables.Messages, a.owner, a.source, messages.iterator),
        RawFiles.stage(staging, a.owner, a.source, body), Content.insert(staging, ChronicleTables.Records, a.owner, a.source, records.iterator),
        Content.insert(staging, ChronicleTables.Fragments, a.owner, a.source, fragments.iterator))
      s.copy(stages = stages.map(_.fold("")(view.record)))
    }
  }
  private object PartPlan {
    def build(limits: StorageLimits, a: StoredUpload, sent: UploadPart, content: Uploads.Received): PartPlan = {
      if (a.root.isEmpty && content.rawBytes > MaxStagedBytes) oversized("upload-part-stages", s"one part stages at most $MaxStagedBytes encoded bytes")
      if (a.root.nonEmpty && content.rawBytes > RawFiles.MaxIngestBytes)
        oversized("upload-file-bytes", s"one filesystem part can keep at most ${RawFiles.MaxIngestBytes} bytes")
      val f = a.frontier
      val token = RawFiles.token(a.source, a.epoch, a.id)
      val file = a.root.filter(_ => content.rawBytes != 0L).map(root => ClickHouseUploadFiles.ObjectPlan(root, a.source, a.epoch, f.segments, a.rawEnd,
        content.rawBytes, ClickHouseFileRows.UploadOwner(a.id, sent.ordinal)))
      val raw = Option.when(content.rawBytes != 0L && file.isEmpty)(RawFiles.AtFile(0, a.rawEnd, 0L, RawFiles.Native.prepare(token, RawFiles.blocks(sent.raw, 0, content.rawBytes))))
      val payload = RawFiles.payload(a.owner, a.source, raw.toList, limits.stagedRowBytes)
      val ranges = raw.toList.map(file => RawRange(file.file, file.offset, file.plan.length)) ++ file.toList.map(d => RawRange(0, d.from, d.length))
      val indexRows = file.fold(RawFiles.size(raw.toList, f.segments, limits.rawUnitRowJson)._1)(f => f.proofs(ClickHouseUploadFiles.DummyId).size.toLong)
      if (f.indexRows + indexRows > MaxOffsetRows) oversized("upload-offsets", s"one upload can promote $MaxOffsetRows raw offsets")
      var (messageBytes, fragmentBound) = (0L, 0L)
      val messages = content.messages.iterator.zipWithIndex.map { (m, ordinal) =>
        val (value, cost) = Content.encodeMessage(m, limits.stagedRowBytes - Measure.json(a.owner))
        val bytes = value.getBytes(UTF_8).length.toLong
        messageBytes += bytes
        fragmentBound += Math.ceilDiv(m.text.getBytes(UTF_8).length.toLong, EpochWriter.fragmentTextBytes.toLong)
        Content.messageRow(a.messageEnd.toLong + ordinal, m, value, cost, bytes)
      }.toVector
      val records = UploadValidation.recordLines(sent.raw).zipWithIndex.flatMap { (record, ordinal) =>
        val json = io.circe.parser.parse(record).getOrElse(Stored.broken(Part))
        val keys = UploadValidation.parentKeys(List("id", "uuid").flatMap(field => json.hcursor.get[String](field).toOption).distinct).map(Uploads.key)
        Option.when(keys.nonEmpty)(StagedRow(a.recordEnd + ordinal, List(StagedValue.Text(keys.mkString(" ")))))
      }.toVector
      val fragments = content.messages.iterator.flatMap(Content.messageFragments).zipWithIndex.map { (fragment, ordinal) => Content.fragmentRow(ordinal.toLong, fragment) }.toVector
      val staged = Vector(messages, payload.map(_._1), records, fragments)
      val rows = staged.iterator.map(_.size.toLong).sum
      val bytes = ChronicleTables.SegmentTables.zip(staged).iterator.map { (table, data) => data.iterator.map { row =>
        val bytes = encoded(a.owner, a, table, row)
        if (bytes > limits.stagedRowBytes) oversized("staged-row", s"a row of ${table.name} needs $bytes bytes")
        bytes
      }.sum }.sum
      if (rows > MaxStagedRows || bytes > MaxStagedBytes) oversized("upload-part-stages", s"the part needs $rows staged rows and $bytes encoded bytes; at most $MaxStagedRows and $MaxStagedBytes")
      val segment = Option.when(ranges.nonEmpty || staged.exists(_.nonEmpty))(StoredSegment(a.source, a.epoch, f.segments, a.messageEnd, content.messages.size,
        ranges, f.recordEnd, content.records, fragments.size, staged.map(rows => if (rows.nonEmpty) RawFiles.StageWidthPlaceholder else "")))
      PartPlan(segment, raw, file, payload, messages, records, fragments, messageBytes, fragmentBound, indexRows)
    }
  }
}
