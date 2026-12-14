package chronicle.storage.clickhouse

import chronicle.SearchPolicy
import chronicle.api.IngestRequest
import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.*
import java.time.Instant
import java.util.UUID
import ponygirls.auth.IndexingService
import ponygirls.auth.clickhouse.IndexingPreferenceLayout
import ponygirls.clickhouse.{EngineConfig, ReadView, Row, StagedRow, StagedTable, WriteView}
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.{ClickHouseManifestReverse, ClickHouseRetrieval, PreferenceRows, StagedManifest}
import ponygirls.retrieval.lexical.LexicalRule

private[clickhouse] final class ClickHouseTransferSearchHeadsPromotion(config: EngineConfig, defaultIndexing: Boolean) {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferSearchHeadsRows.*
  import StagedManifest.{AcknowledgedAppend, Append, AppendPlan}

  // Metadata is installed even when the owner cannot publish vectors. The bound preference wiring
  // nevertheless participates in the ordinary adapter's claim and produces its native owner terms.
  private val preferences = PreferenceRows(IndexingPreferenceLayout.Kind, IndexingPreferenceLayout.prefix(IndexingService.Chronicle),
    IndexingPreferenceLayout.key, IndexingPreferenceLayout.Enabled, IndexingPreferenceLayout.Epoch, defaultIndexing)
  val adapter = new ClickHouseRetrieval(namespace, None, SearchPolicy.candidatesPerLeg, Some(preferences), RetrievalLayout.Manifest)
  val tables: Vector[StagedTable] = adapter.tables.toVector
  private val authority = Some(ManifestAuthority("chronicle-head-ingest", None))
  private val AppendStep: Bytes = utf8("append")
  private val SealStep: Bytes = utf8("seal")
  private val SwitchStep: Bytes = utf8("switch")
  private val PositionBytes = Vector(AppendStep, SealStep, SwitchStep).map(_.size).max
  private val none: (WriteView, Vector[Acknowledged]) => Unit = (_, _) => ()
  val noChange: Promotion = Promotion(Vector.empty, none, None, Vector.empty)

  /** Installation requires the life its expectation established: it neither opens nor purges. */
  private def requireLife(u: RetrievalUnit, id: String, life: Incarnation, k: Key): Unit = {
    need(k, u.manifestHead(id).isEmpty, Refusal.TargetChanged)
    need(k, u.incarnation(id) == life, Refusal.TargetChanged)
  }
  /** The only writer of a life. Absent (a tombstone's dead life) is the one advanced shape; see `Lives`. */
  def establish(r: Record.IndexExpectation): Promotion = {
    val k = key(r)
    val life = Incarnation(r.incarnation, r.live)
    if (life == Incarnation.Initial) noChange
    else Promotion(Vector.empty, (w, _) => checked(k)(ClickHouseTransferSearchLives.install(adapter, w, r.session.toString, life, k)), None, Vector.empty)
  }
  def cost(r: Record.IndexExpectation): Cost = checked(key(r)) {
    val life = Incarnation(r.incarnation, r.live)
    val priced = if (life == Incarnation.Initial) Cost(0, 0, 0, 0L, 0L, Vector.empty, PositionBytes, Set.empty, 0)
      else ClickHouseTransferSearchLives.price(adapter, config, r.session.toString, life, key(r))
    priced.copy(continuationBytes = PositionBytes)
  }

  private def begin(u: RetrievalUnit, r: Record.IndexInstallation, p: SourceProjection, request: IngestRequest): StageToken = {
    val k = key(r)
    val id = Incarnation(r.incarnation, true)
    requireLife(u, p.id, id, k)
    val header = ManifestDescription(Vector.empty, p.audience, p.eligible, p.archived, p.expiresAt)
    val description = u.beginDescription(DescriptionSpec(p.id, id, DescriptionTarget.Install(p.version, None, p.owners),
      request.requestId.toString, header, p.attributes.size))
    val pairs = u.appendDescription(description, 0, p.attributes)
    need(k, pairs == p.attributes.size, Refusal.InvalidDensity)
    u.beginStage(StageSpec(p.id, id, p.version, None, authority.get, LexicalRule.id, ManifestMode.WordsOnly, p.chunks.size,
      description, p.owners, p.admissionOwner, None, progress(p).digest, None))(authority)
  }
  private def offer(token: StageToken, p: SourceProjection): Append =
    Append.Ordinary(token, StagePart.Chunks(0, p.chunks.toVector, Vector.fill(p.chunks.size)(None)))
  private def inserts(plan: AppendPlan): Vector[ProductInsert] = plan.inserts.map(i => ProductInsert(i.table, i.namespace, i.source, i.rows))
  private def append(index: ClickHouseRetrieval, w: WriteView, work: Append, planned: AppendPlan, ack: Vector[Acknowledged],
    p: SourceProjection, k: Key): Unit = {
    val names = ack.map(a => AcknowledgedAppend(a.table, a.namespace, a.source, a.id))
    val observed = StagedManifest.installAcknowledgedAppend(index, w, work, planned, names)(authority)
    need(k, observed == progress(p), Refusal.ManifestMismatch)
  }
  private def seal(u: RetrievalUnit, token: StageToken, p: SourceProjection, k: Key): Unit =
    need(k, u.sealStage(token, progress(p), 0)(authority) == SealProgress(p.chunks.size, true), Refusal.InvalidDensity)

  def promote(view: ReadView, r: Record.IndexInstallation, p: SourceProjection, request: IngestRequest,
    after: Option[Bytes]): Promotion = checked(key(r)) {
    val k = key(r)
    val life = Incarnation(r.incarnation, true)
    def resumed = ClickHouseManifestReverse.openStage(view, adapter, p.id, life, p.version).getOrElse(refuse(k, Refusal.MissingLink))
    def status(t: StageToken): StageStatus = adapter.reads(view).stageStatus(t)
    after match {
      case None =>
        Promotion(Vector.empty, (w, _) => checked(k) { begin(adapter.on(w), r, p, request); () }, Some(AppendStep), Vector.empty)
      case Some(AppendStep) =>
        val open = resumed
        need(k, status(open.token) == StageStatus(StageProgress.Empty, None, None), Refusal.ManifestMismatch)
        val work = offer(open.token, p)
        val planned = StagedManifest.planAppend(adapter, view, config.units, work)(authority)
        need(k, planned.inserts.size == 1, Refusal.InvalidDensity)
        Promotion(inserts(planned), (w, ack) => checked(k)(append(adapter, w, work, planned, ack, p, k)), Some(SealStep), Vector.empty)
      case Some(SealStep) =>
        val open = resumed
        need(k, status(open.token) == StageStatus(progress(p), None, None), Refusal.ManifestMismatch)
        Promotion(Vector.empty, (w, _) => checked(k, Refusal.InvalidPosting)(seal(adapter.on(w), open.token, p, k)), Some(SwitchStep), Vector.empty)
      case Some(SwitchStep) =>
        val open = resumed
        need(k, status(open.token) == StageStatus(progress(p), Some(SealProgress(r.pieceCount, true)), None), Refusal.ManifestMismatch)
        Promotion(Vector.empty, (w, _) => checked(k) {
          val pin = ClickHouseRetrieval.joint(w)(_.view(adapter).installStage(open.token)(authority))
          need(k, adapter.reads(w).manifestHead(p.id).contains(ManifestHead(pin, open.descriptionRevision)), Refusal.ManifestMismatch)
        }, None, Vector.empty)
      case _ => refuse(k, Refusal.InvalidCursor)
    }
  }

  /** Use the installed Archive parents: their transfer locators may already have been erased. */
  def archive(view: ReadView, session: UUID, k: Key): Either[String, StoredSource] = checked(k) {
    val live = view.get(SrcRow.kind.name, SrcRow.kind.key(session))
    val dead = ChronicleKinds.Tombstone
    val tombstone = view.get(dead.name, dead.key(session))
    (live, tombstone) match {
      case (Some(raw), None) =>
        val s = SrcRow.value(raw)
        need(k, s.id == session && !s.tombstone && SrcRow.row(s) == raw, Refusal.InvalidRecord)
        need(k, view.get(SourceRow.kind.name, SourceRow.key(s.owner, s.key)).contains(SourceRow.row(s.owner, s.key, s.id)), Refusal.MissingLink)
        Right(s)
      case (None, Some(raw)) =>
        need(k, raw == ClickHouseTransferSources.tombstone(session, raw.body), Refusal.InvalidRecord)
        Left(raw.body)
      case (None, None) => refuse(k, Refusal.MissingLink)
      case _ => refuse(k, Refusal.InvalidRecord)
    }
  }
  def liveArchive(view: ReadView, source: UUID, k: Key): StoredSource =
    archive(view, source, k).toOption.getOrElse(refuse(k, Refusal.MissingLink))
  def projection(view: ReadView, s: StoredSource, k: Key): (IngestRequest, SourceProjection) = checked(k) {
    need(k, !s.tombstone, Refusal.MissingLink)
    val at = RevRow.key(s.id, s.head)
    val raw = view.get(RevRow.kind.name, at).getOrElse(refuse(k, Refusal.MissingLink))
    val rev = RevRow.value(raw)
    need(k, rev.source == s.id && rev.revision == s.head && rev.epoch == s.epoch, Refusal.MissingLink)
    val req = rev.request
    req -> projected(s.id, s.head, s.owner, s.key, req, rev.messageTime.map(Instant.parse), k)
  }

  /** Price the actual native encoders without server authority. An empty preference read costs the same
    * except for the epoch's width; reserve a maximum signed Long for that one owner on each changed row.
    * There is no live stage, and no pricing address is held across preflight. */
  def cost(r: Record.IndexInstallation, p: SourceProjection, req: IngestRequest, bounds: Bounds): Cost = checked(key(r)) {
    val k = key(r)
    val scratch = new ClickHouseTransferAuthority.Scratch(config.units, config.maxAnswerBytes, Vector.empty)
    var planned = Vector.empty[ProductInsert]
    val address = ClickHouseTransferRows.SizedStage
    val priced = new WriteView {
      export scratch.{maxAnswerBytes, unitLimits, get, getAll, range, put, delete, attempt, relyOnLease, record, staging}
      def select[A](q: ponygirls.clickhouse.SnapshotQuery)(decode: ponygirls.clickhouse.Record => A): Vector[A] = {
        need(k, q.tables == List(ponygirls.clickhouse.SnapshotTable("policy", preferences.kind, preferences.prefix)), Refusal.InvalidRecord)
        Vector.empty
      }
      def head: Long = 0L
      def stamp: Long = 0L
      def staged(table: StagedTable, namespace: String, source: String, id: String, from: Long, limit: Int): Vector[StagedRow] = {
        need(k, id == address, Refusal.InvalidRecord)
        planned.find(i => i.table == table && i.namespace == namespace && i.source == source)
          .getOrElse(refuse(k, Refusal.InvalidRecord)).rows.iterator.dropWhile(_.ordinal < from).take(limit).toVector
      }
    }
    var previous = Set.empty[Row]
    var versions = 0L
    var bytes = 0L
    var largest = 0L
    val epochRoom = Long.MinValue.toString.length.toLong
    def block(): Vector[Row] = {
      val now = scratch.values.toSet
      val delta = (now -- previous).toVector
      previous = now
      val rowBytes = delta.map(RawFiles.maxControlLine).maxOption.getOrElse(0L)
      val padding = epochRoom * delta.size
      val charge = delta.iterator.map(Measure.of).sum + padding
      versions = versions.max(delta.size)
      bytes = bytes.max(charge)
      largest = largest.max(rowBytes + epochRoom)
      need(k, charge + Measure.HeaderBytes <= config.units.bytes.min(bounds.bytes) && delta.size + 1 <= config.units.rows &&
        rowBytes + epochRoom <= config.units.rowJson, Refusal.Limit)
      delta
    }
    val u = adapter.on(priced)
    // The expectation established the life before this installation; the projection starts from it.
    u.createIncarnation(p.id, Incarnation.Initial)(true)
    val token = begin(u, r, p, req)
    block()
    val work = offer(token, p)
    val plan = StagedManifest.planAppend(adapter, priced, config.units, work)(authority)
    planned = inserts(plan)
    need(k, planned.size == 1, Refusal.UnrepresentableStaging)
    append(adapter, priced, work, plan, planned.map(i => Acknowledged(i.table, i.namespace, i.source, address)), p, k)
    val announced = block()
    seal(u, token, p, k)
    block()
    ClickHouseRetrieval.joint(priced)(_.view(adapter).installStage(token)(authority))
    block()
    val costs = planned.map { i =>
      val (content, frames, chars) = ClickHouseTransferPromotion.evidence(i)
      val named = announced.filter(row => row.columns.s1 == address && i.table.named.exists(_.kind == row.kind))
      need(k, named.size == 1, Refusal.UnrepresentableStaging)
      val ref = utf8(named.head.kind + ":" + named.head.key).size
      InsertCost(i.table, i.namespace, i.source, i.rows.size, chars, content.length, frames.map(_.length).max, ref)
    }
    Cost(versions, bytes, largest, costs.map(_.rows.toLong).sum, costs.map(_.characters).sum, costs, PositionBytes, Set.empty, 0)
  }
}
