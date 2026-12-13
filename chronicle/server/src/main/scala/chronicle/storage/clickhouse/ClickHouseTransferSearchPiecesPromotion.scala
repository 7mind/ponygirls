package chronicle.storage.clickhouse

import chronicle.PiecesPreparationJournal as J
import chronicle.storage.transfer.Refusal
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import ponygirls.clickhouse.{EngineConfig, ReadView, WriteView}
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.{ClickHouseManifestReverse, ClickHouseRetrieval, StagedManifest}

private[clickhouse] final class ClickHouseTransferSearchPiecesPromotion(index: ClickHouseRetrieval, read: ClickHouseTransferSearchPiecesRead,
  config: EngineConfig) {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferSearchPiecesRows.*
  import ClickHouseTransferSearchPiecesPromotion.*
  import ClickHouseTransferSearchPiecesPolicy.exact
  import ClickHouseTransferSearchOmissions as Omissions

  private def offer(i: Record.IndexInstallation, anchor: Digest, mode: ManifestMode.Vectors, a: J.Attempt): RestoreSpec = {
    val id = i.id; val sid = id.session.toString
    val life = Incarnation(i.incarnation, true); val owners = i.owners.toSet
    val d = DescriptionToken(namespace, sid, life, a.request)
    val old = HeldPublication(namespace, sid, life, ManifestPin(id.version, id.version), owners, i.admissionOwner, i.rule, mode, i.pieceCount, i.projectionDigest.hex)
    RestoreSpec(StageSpec(sid, life, id.version, None, a.authority, i.rule, mode, i.pieceCount, d,
      owners, i.admissionOwner, None, i.projectionDigest.hex, None), old, anchor.hex)
  }
  private def verified(s: RestoreSpec, stage: StageView, i: Record.IndexInstallation): HeldProof =
    access => access == HeldAccess.Import(s) && exact(stage, key(i), key(i)) == i && s.checkpoint == stage.binding.hex
  private def begin(w: WriteView, target: ClickHouseRetrieval, i: Record.IndexInstallation, s: RestoreSpec, proof: HeldProof): RestoreToken = {
    val r = target.on(w); val t = s.target
    need(r.manifestHead(t.source).isEmpty && r.incarnation(t.source) == Incarnation.Initial, key(i), Refusal.TargetChanged)
    need(r.createIncarnation(t.source, Incarnation.Initial)(true) == t.incarnation, key(i), Refusal.ManifestMismatch)
    val d = r.beginDescription(DescriptionSpec(t.source, t.incarnation, DescriptionTarget.Install(t.version, None, t.owners),
      t.description.request, Header, i.description.pairCount))
    need(d == t.description, key(i), Refusal.ManifestMismatch)
    val ps = pairs(i.description, key(i))
    if (ps.nonEmpty) need(r.appendDescription(d, 0, ps) == ps.size, key(i), Refusal.ManifestMismatch)
    r.beginRestore(s)(Some(t.authority), proof)
  }
  def start(stage: StageView, i: Record.IndexInstallation, mode: ManifestMode.Vectors, a: J.Attempt): Promotion = {
    val s = offer(i, stage.binding, mode, a)
    Promotion(Vector.empty, (w, _) => { begin(w, index, i, s, verified(s, stage, i)); () },
      Some(if (i.pieceCount == 0) Seal else Append), Vector.empty)
  }
  def advance(v: ReadView, stage: StageView, i: Record.IndexInstallation, mode: ManifestMode.Vectors, a: J.Attempt,
    open: ClickHouseManifestReverse.OpenStage, position: Bytes, slots: => Vector[Record.IndexPiece]): Promotion = {
    val k = key(i); val s = offer(i, stage.binding, mode, a); val t = open.token
    val token = RestoreToken(t)
    need(t.namespace == namespace && t.source == s.target.source && t.incarnation == s.target.incarnation && t.version == s.target.version,
      k, Refusal.ManifestMismatch)
    val status = index.reads(v).stageStatus(t)
    val expected = StageProgress(i.pieceCount, i.projectionDigest.hex)
    val proof = verified(s, stage, i)
    val auth = Some(s.target.authority)
    position match {
      case Append =>
        need(i.pieceCount > 0 && status == StageStatus(StageProgress.Empty, None, None), k, Refusal.InvalidCursor)
        val offered = slots
        val append = StagedManifest.Append.Restore(token, RestorePart.Chunks(0, offered.map(restorePiece(_, mode))), proof)
        val plan = StagedManifest.planAppend(index, v, config.units, append)(auth)
        need(plan.progress == expected && plan.inserts.size == 2, k, Refusal.ManifestMismatch)
        val inserts = plan.inserts.map(p => ProductInsert(p.table, p.namespace, p.source, p.rows))
        Promotion(inserts, (w, stages) => {
          val got = StagedManifest.installAcknowledgedAppend(index, w, append, plan, stages.map(s =>
            StagedManifest.AcknowledgedAppend(s.table, s.namespace, s.source, s.id)))(auth)
          need(got == expected, k, Refusal.ManifestMismatch)
        }, Some(Seal), offered.map(key))
      case Seal =>
        need(status == StageStatus(expected, None, None), k, Refusal.InvalidCursor)
        Promotion(Vector.empty, (w, _) => need(index.on(w).sealRestore(token, expected, 0)(auth, proof) ==
          SealProgress(i.pieceCount, true), k, Refusal.ManifestMismatch), Some(Switch), Vector.empty)
      case Switch =>
        need(status == StageStatus(expected, Some(SealProgress(i.pieceCount, true)), None), k, Refusal.InvalidCursor)
        Promotion(Vector.empty, (w, _) => ClickHouseRetrieval.joint(w) { j =>
          val r = j.view(index)
          val pin = r.restore(token)(auth, proof)
          need(r.manifestHead(t.source).contains(ManifestHead(pin, open.descriptionRevision)), k, Refusal.ManifestMismatch)
          val settled = a.copy(description = Some(s.target.description), stage = Some(t), checked = i.pieceCount,
            receipt = Some(J.Receipt.Installed(pin)))
          ClickHousePiecesJournal.adopt(w, index, settled)
        }, None, Vector.empty)
      case _ => refuse(k, Refusal.InvalidCursor)
    }
  }
  def omission(v: ReadView, o: Record.IndexOmission): Promotion = {
    val at = key(o); val a = Omissions.attempt(o)
    val c = read.archive(v, o.session, o.candidate, at)
    read.binding(v, c, a, at)
    need(c.attempt.isEmpty, at, Refusal.TargetChanged)
    Promotion(Vector.empty, (w, _) => ClickHouseRetrieval.joint(w) { j =>
      val r = j.view(index)
      val source = o.session.toString
      need(r.manifestHead(source).isEmpty && r.incarnation(source) == Incarnation.Initial, at, Refusal.TargetChanged)
      o.receipt.detached match {
        case Some(d) =>
          val opened = r.createIncarnation(source, Incarnation.Initial)(true)
          need(opened == Omissions.native(d.life), at, Refusal.ManifestMismatch)
          r.purgeManifest(source, opened)
        case None if o.receipt.remaining.live => r.createIncarnation(source, Incarnation.Initial)(true)
        case _ => ()
      }
      ClickHousePiecesJournal.adopt(w, index, a)
    }, None, Vector.empty)
  }

  // Use the real codec on a side-effect-free view for the append envelope. The bound also reserves
  // per-owner preference fields and the separately committed seal's piece-ID rows.
  def price(stage: StageView, i: Record.IndexInstallation, m: ManifestMode.Vectors, a: J.Attempt,
    slots: Vector[Record.IndexPiece]): Cost = {
    val k = key(i)
    val exportBytes = slots.iterator.map(r => bits(r).size.toLong * 16L + utf8(r.id).size + 512L).sum + 256L
    need(exportBytes <= ponygirls.clickhouse.ReadLimits.of(config.maxAnswerBytes.min(8L * BlockBytes)).answerBytes, k, Refusal.Limit)
    val w = new ClickHouseTransferAuthority.Scratch(config.units, config.maxAnswerBytes, Vector.empty)
    val pricing = new ClickHouseRetrieval(namespace, None, 1, None, RetrievalLayout.Manifest)
    val s = offer(i, stage.binding, m, a)
    val proof = verified(s, stage, i)
    val token = begin(w, pricing, i, s, proof)
    val inserts = if (slots.isEmpty) Vector.empty else {
      val part = StagedManifest.Append.Restore(token, RestorePart.Chunks(0, slots.map(restorePiece(_, m))), proof)
      val plan = StagedManifest.planAppend(pricing, w, config.units, part)(Some(s.target.authority))
      plan.inserts.map { in =>
        val p = ProductInsert(in.table, in.namespace, in.source, in.rows)
        val (content, frames, chars) = ClickHouseTransferPromotion.evidence(p)
        InsertCost(in.table, in.namespace, in.source, in.rows.size, chars, content.length, frames.map(_.length).max, RangeReferenceBytes)
      }
    }
    val start = w.values
    val terminal = ClickHousePiecesJournalRows.row(a.copy(description = Some(s.target.description), stage = Some(token.stage),
      checked = i.pieceCount, receipt = Some(J.Receipt.Installed(ManifestPin(i.id.version, token.stage.id)))))
    val largest = (terminal +: start).map(RawFiles.maxControlLine).max + OwnerEnvelope
    need(largest <= config.units.rowJson && largest <= ControlEnvelope, k, Refusal.Limit)
    val writes = (slots.size + InstallRows).max(start.size)
    val releases = slots.flatMap { p =>
      import ClickHouseTransferRows.{Checked, Claim, Index, Named, Remaining}
      val locator = ClickHouseTransferStage.id(key(p))
      val claims = ClickHouseTransferSearchPiecesRows.stage(p).identities.map(i => Claim -> ClickHouseTransferAuthority.claim(i.kind, i.key))
      Vector(Index -> locator, Checked -> locator, Named -> LongestStageSlot, Remaining -> LongestStageSlot) ++ claims
    }
    val measured = (terminal +: start).map(Measure.of).sum + (slots.size + InstallRows).toLong * SealRowEnvelope +
      releases.map((kind, address) => Measure.deletion(kind, address)).sum
    Cost(writes.max(releases.size + InstallRows), measured, largest, inserts.map(_.rows.toLong).sum, inserts.map(_.characters).sum,
      inserts, 1, Set.empty, slots.size)
  }
}

private[clickhouse] object ClickHouseTransferSearchPiecesPromotion {
  import ClickHouseTransferKindSeam.Cost
  import ClickHouseTransferSearchPiecesRows.*
  import ClickHouseTransferSearchOmissions as Omissions
  private val OwnerEnvelope = 1024L
  private val ControlEnvelope = 128L * 1024L
  private val SealRowEnvelope = 2048L
  private val InstallRows = 8
  private val RangeReferenceBytes = 512
  private val LongestStageSlot = {
    val last = ClickHouseTransferRows.slot(chronicle.storage.transfer.Sequence(Long.MaxValue - 1L))
    s"$last/$last"
  }
  val Append = Vector(1.toByte)
  val Seal = Vector(2.toByte)
  val Switch = Vector(3.toByte)
  val NoProduct = Cost(0, 0, 0, 0, 0, Vector.empty, 0, Set.empty, 0)
  def priceOmission(a: J.Attempt): Cost = {
    val row = ClickHousePiecesJournalRows.row(a)
    NoProduct.copy(versions = InstallRows, bytes = Measure.of(row) + InstallRows * SealRowEnvelope,
      largestRow = RawFiles.maxControlLine(row).max(SealRowEnvelope))
  }
  def seeded(i: Record.IndexInstallation, g: UUID, profile: String, prior: Option[UUID]): J.Attempt = {
    val b = i.binding.get
    val origin = b.resumed.fold[J.Origin](J.Origin.PublishedFill)(r => Omissions.origin(PreparationOrigin.Claimed(r, b.fence.get), g))
    val indexed = J.Indexed(Incarnation(i.incarnation, true), None, form(i.vectorForm.get), i.projectionDigest.hex,
      i.description.pairCount, pairDigest(pairs(i.description, key(i))), None)
    val predecessor = if (origin == J.Origin.PublishedFill) Some(g) else prior
    val binding = J.Binding(origin, i.owners.head, b.targetEpoch, b.indexingEpoch, profile, b.revision.revision,
      b.revisionBinding, predecessor, i.pieceCount, Some(indexed))
    val first = J.pending(J.Key(i.id.session, g), 1, binding)
    first.copy(state = J.State.Sealed, pairs = i.description.pairCount, appended = StageProgress(i.pieceCount, i.projectionDigest.hex))
  }
}
