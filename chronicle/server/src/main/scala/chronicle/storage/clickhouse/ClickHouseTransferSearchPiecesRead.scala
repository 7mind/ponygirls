package chronicle.storage.clickhouse

import chronicle.{ArchiveDeclaration, PiecesPreparationJournal as J, PublicationPieces, SessionProjection}
import chronicle.storage.transfer.{ExportWitness, Refusal}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.util.UUID
import ponygirls.auth.IndexingService
import ponygirls.auth.clickhouse.ClickHouseAccounts
import ponygirls.clickhouse.ReadView
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval

private[clickhouse] final class ClickHouseTransferSearchPiecesRead(declaration: ArchiveDeclaration, policy: ClickHouseTransferSearchPiecesPolicy,
  index: ClickHouseRetrieval, parents: Option[ClickHouseTransferArchiveParents]) {
  def this(declaration: ArchiveDeclaration, policy: ClickHouseTransferSearchPiecesPolicy, index: ClickHouseRetrieval) =
    this(declaration, policy, index, None)
  import ClickHouseTransferSearchPiecesRows.*
  import ClickHouseTransferSearchPiecesPolicy.{installationState, linked, projectedDescription}
  import ClickHouseTransferSearchOmissions as Omissions

  private def point[A](v: ReadView, codec: RowCodec[A], address: String, k: Key): A =
    codec.value(v.get(codec.kind.name, address).getOrElse(refuse(k, Refusal.MissingLink)))
  def archive(v: ReadView, session: UUID, candidate: UUID, k: Key): Current = {
    val s = point(v, SrcRow, SrcRow.kind.key(session), k)
    val n = ClickHouseTransferPublicationPiecesRead.parent(v, session, candidate, k)
    val g = n.g
    need(n.source == s && s.published.contains(g.pointer), k, Refusal.ManifestMismatch)
    ClickHouseTransferPublicationPiecesRead.scope(v, n, k).getOrElse(refuse(k, Refusal.MissingLink))
    val r = point(v, RevRow, RevRow.key(session, g.revision), k)
    val t = point(v, PubTagRow, PubTagRow.key(s.owner, s.id), k)
    val user = point(v, UserRow, UserRow.kind.key(s.owner), k)
    val target = v.get(TargetRow.kind.name, TargetRow.kind.key(s.owner)).map(TargetRow.checked(_)._2)
    val consent = ClickHouseAccounts.preference(v, IndexingService.Chronicle, s.owner).enabled(policy.consent)
    val desc = projectedDescription(g.id, g.revision, r.request.metadata, t.generated)
    Current(s, g, r.binding, desc, user.enabled && target.nonEmpty, consent, target.map(_.epoch),
      ClickHousePiecesJournal.read(v).latest(J.Key(session, candidate)))
  }
  /** The installed Archive row of a source that holds no publication, live or tombstoned, with the expectation's owner:
    * the authority an absent life stands on, read where the life is written. */
  def unpublished(v: ReadView, session: UUID, owner: Option[String], k: Key): Unit = {
    val dead = ChronicleKinds.Tombstone
    (v.get(SrcRow.kind.name, SrcRow.kind.key(session)), v.get(dead.name, dead.key(session))) match {
      case (Some(raw), None) =>
        val s = SrcRow.value(raw)
        need(s.id == session && !s.tombstone && s.published.isEmpty && owner.contains(s.owner), k, Refusal.ManifestMismatch)
      case (None, Some(raw)) =>
        need(raw == ClickHouseTransferSources.tombstone(session, raw.body) && owner.contains(raw.body), k, Refusal.ManifestMismatch)
      case (None, None) => refuse(k, Refusal.MissingLink)
      case _ => refuse(k, Refusal.InvalidRecord)
    }
  }
  def registry(v: ReadView, profile: String, form: HeldVectorForm, k: Key): ManifestMode.Vectors = {
    val p = ProfileRow.checked(v.get(ProfileRow.kind.name, ProfileRow.kind.key(profile)).getOrElse(refuse(k, Refusal.MissingLink)))
    val s = SpaceRow.checked(v.get(SpaceRow.kind.name, SpaceRow.kind.key(p.space)).getOrElse(refuse(k, Refusal.MissingLink)))
    need(p.profile == profile && declaration.profiles.find(profile).forall(q => q.embedding == s && q.descriptor == p.descriptor && q.policy.toString == p.policy),
      k, Refusal.ManifestMismatch)
    ManifestMode.Vectors(RetrievalProfile(s, SessionProjection.retrievalPolicy), ClickHouseTransferSearchPiecesRows.form(form))
  }
  def binding(v: ReadView, c: Current, a: J.Attempt, k: Key): Unit = {
    val b = a.binding; val g = c.g
    need(a.key == J.Key(c.s.id, g.id) && b.owner == c.s.owner && b.revision == g.revision && b.revisionBinding == c.revisionBinding &&
      b.profile == g.profile && b.count == g.pieces && b.targetEpoch >= 0L && c.targetEpoch.forall(_ >= b.targetEpoch) &&
      b.indexingEpoch >= 0L && b.indexingEpoch <= Epochs.indexing(v), k, Refusal.ManifestMismatch)
    b.origin match {
      case J.Origin.PublishedFill => need(b.pointer.contains(g.id), k, Refusal.ManifestMismatch)
      case J.Origin.Claimed(job, run, fence, stage) =>
        val j = v.get(JobRows.kind.name, JobRows.kind.key(job)).map(r => JobRows.value(JobRows.kind, r.body)).getOrElse(refuse(k, Refusal.MissingLink))
        need(g.publishingJob.contains(job) && g.publishingRun.contains(run) && j.revision == g.revision && j.source == g.source &&
          j.profile == g.profile && fence >= 0L && linked(j.run == run, fence, j.fence, j.state == chronicle.api.JobState.Complete) &&
          stage == g.id.toString, k, Refusal.ManifestMismatch)
    }
  }
  def checkInstall(v: ReadView, c: Current, i: Record.IndexInstallation, a: J.Attempt, fresh: Boolean): ManifestMode.Vectors = {
    val k = key(i); val b = i.binding.get
    val m = registry(v, c.g.profile, i.vectorForm.get, k)
    binding(v, c, a, k)
    need(i.profile.contains(m.profile.id) && i.space.contains(m.profile.space.id) && i.owners == Vector(c.s.owner) &&
      i.description == c.desc && i.pieceCount == c.g.pieces && b.revisionBinding == c.revisionBinding && b.revision.revision == c.g.revision &&
      i.state == installationState(c.decision), k, Refusal.ManifestMismatch)
    need(!fresh || c.attempt.isEmpty, k, Refusal.TargetChanged)
    m
  }
  private def sources(v: ReadView): Vector[StoredSource] = {
    // Src has no namespace key. This census uses the whole Src kind, not LIMIT as a physical scan bound.
    val rows = v.range(SrcRow.kind.page()(None, Population + 1))
    need(rows.size <= Population, First, Refusal.Limit)
    rows.map(SrcRow.value)
  }
  /** The whole tombstone kind (a purged source has no Src row): its life is read by point like any source's.
    * Live and tombstoned sources together are within one population: each costs a point read of its life. */
  private def tombstones(v: ReadView): Vector[(UUID, String)] = {
    val kind = ChronicleKinds.Tombstone
    val rows = v.range(kind.page()(None, Population + 1))
    need(rows.size <= Population, First, Refusal.Limit)
    rows.map { row =>
      val id = try UUID.fromString(row.key) catch { case _: IllegalArgumentException => refuse(First, Refusal.InvalidRecord) }
      need(kind.key(id) == row.key && row == ClickHouseTransferSources.tombstone(id, row.body), First, Refusal.InvalidRecord)
      id -> row.body
    }
  }
  def journals(v: ReadView): Vector[J.Attempt] = {
    // Whole journal kind: probing only current Archive candidates would miss extra attempts.
    val kind = ClickHousePiecesJournalRows.kind
    val rows = v.range(kind.page()(None, Population + 1))
    need(rows.size <= Population, First, Refusal.Limit)
    rows.map(ClickHousePiecesJournalRows.value)
  }
  def heads(v: ReadView): Vector[ManifestRecord] = {
    val hs = index.reads(v).manifestRecords(None, Population + 1).toVector // pieces namespace prefix
    need(hs.size <= Population, First, Refusal.Limit)
    hs
  }
  def expected(v: ReadView, h: Map[UUID, ManifestRecord]): Vector[Record.IndexExpectation] = {
    val reads = index.reads(v)
    val live = sources(v)
    val dead = tombstones(v)
    need(live.size + dead.size <= Population, First, Refusal.Limit)
    def absent(id: UUID, owner: String): Option[Record.IndexExpectation] = {
      val life = reads.incarnation(id.toString)
      need(!h.contains(id), expectation(id), Refusal.ManifestMismatch)
      Option.when(life != Incarnation.Initial)(new Record.IndexExpectation(namespace, id, life.epoch, life.live, Some(owner), None, None,
        IndexPolicy.Absent, None, None))
    }
    live.flatMap { s =>
      if (s.tombstone) Vector.empty
      else if (s.published.isEmpty) absent(s.id, s.owner).toVector
      else s.published.toVector.map { p =>
        val life = reads.incarnation(s.id.toString)
        val c = archive(v, s.id, p.generation, expectation(s.id))
        val installed = h.get(s.id).map(a => indexId(c, a))
        // A half mark of the pointed generation needs the half installation that `installed` below compares it with.
        need(c.g.pieceForm == ManifestVectorForm.Float32 || installed.nonEmpty, expectation(s.id), Refusal.ManifestMismatch)
        new Record.IndexExpectation(namespace, s.id, life.epoch, life.live, Some(s.owner), Some(p.generation), Some(c.g.profile), c.decision,
          installed, Option.unless(c.decision.isInstanceOf[IndexPolicy.MetadataOnly])(c.desc))
      }
    } ++ dead.flatMap((id, owner) => absent(id, owner).toVector)
  }
  def installed(v: ReadView, h: ManifestRecord): (Current, Record.IndexInstallation, HeldPublication) = {
    val session = UUID.fromString(h.source)
    val gid = publication(h.head.pin.version).getOrElse(refuse(expectation(session), Refusal.ManifestMismatch))
    val c = archive(v, session, gid, expectation(session)); val id = indexId(c, h); val at = installation(id)
    val a = c.attempt.getOrElse(refuse(at, Refusal.MissingLink))
    val i = a.binding.indexed.getOrElse(refuse(at, Refusal.MissingLink))
    val token = StageToken(namespace, h.source, h.incarnation, h.head.pin.version, h.head.pin.id)
    val reads = index.reads(v)
    val stage = reads.stageStatus(token)
    val d = description(h.description)
    val mode = h.mode match { case m: ManifestMode.Vectors => m; case _ => refuse(at, Refusal.ManifestMismatch) }
    val (run, fence) = Omissions.origin(a.binding.origin) match {
      case PreparationOrigin.Claimed(r, f) => Some(r) -> Some(f)
      case _ => None -> None
    }
    val expected = StageProgress(h.chunkCount, h.digest)
    need(h.incarnation == reads.incarnation(h.source) && h.incarnation == i.incarnation && h.head.pin.version == a.version.getOrElse("") &&
      stage == StageStatus(expected, Some(SealProgress(h.chunkCount, true)), Some(h.head.pin)) &&
      a.state == J.State.Sealed && a.receipt.contains(J.Receipt.Installed(h.head.pin)) && a.stage.contains(token) &&
      a.description.contains(DescriptionToken(namespace, h.source, h.incarnation, a.request)) && i.expected.isEmpty && i.carryParent.isEmpty &&
      h.owners == Set(c.s.owner) && i.form == mode.form && c.g.pieceForm == i.form && i.pairCount == a.pairs && a.pairs == d.pairCount &&
      i.pairDigest == pairDigest(pairs(d, at)) && i.digest == h.digest && a.appended == expected && a.checked == h.chunkCount, at, Refusal.ManifestMismatch)
    val row = new Record.IndexInstallation(id, h.incarnation.epoch, Some(mode.profile.id), Some(mode.profile.space.id), h.owners.toVector,
      h.admissionOwner, installationState(c.decision), h.chunkCount, Digest.parse(h.digest), d, Some(IndexBinding(
        RevisionId(session, a.binding.revision), a.binding.revisionBinding, a.binding.targetEpoch, a.binding.indexingEpoch,
        None, run, fence, a.appended.next, Some(Digest.parse(a.appended.digest)), a.checked)), ponygirls.retrieval.lexical.LexicalRule.id, Some(form(i.form)))
    admissible(row)
    need(checkInstall(v, c, row, a, fresh = false) == mode, at, Refusal.ManifestMismatch)
    (c, row, HeldPublication(namespace, h.source, h.incarnation, h.head.pin, h.owners, h.admissionOwner, row.rule, mode, h.chunkCount, h.digest))
  }
  private def indexId(c: Current, h: ManifestRecord): IndexId = {
    val id = ClickHouseTransferSearchPiecesRows.index(c.s.id, c.g.id, h.head.pin.version)
    candidate(id, expectation(c.s.id))
    id
  }
  def pieces(v: ReadView, c: Current, i: Record.IndexInstallation, held: HeldPublication): Vector[Record.IndexPiece] = {
    val k = key(i); val reads = index.reads(v)
    val part = reads.publishedVectors(held.source, held.pin, 0, held.chunkCount, ReadDeadline.StoreDefault)(
      access => access == HeldAccess.Export(held) && reads.manifestHead(held.source).exists(_.pin == held.pin))
    need(part.held == held && part.pieces.size == i.pieceCount, k, Refusal.ManifestMismatch)
    val sample = if (held.chunkCount == 0) Vector.empty else reads.manifestPieces(held.source, held.pin, 0, held.chunkCount)
    val adapter = new ClickHousePublicationPieces(v, policy.consent, declaration.profiles.knownProfiles)
    val plan = adapter.plan(PublicationPieces.Target.Published(c.s.id, c.g.id))
    val candidates = if (plan.count == 0) Vector.empty else adapter.pieces(plan, 0, held.chunkCount, PublicationPieces.Selection.Whole)
    need(plan.count == held.chunkCount && candidates.size == sample.size && sample.size == part.pieces.size, k, Refusal.InvalidDensity)
    val rows = candidates.zip(part.pieces).zip(sample).zipWithIndex.map { case (((a, bits), seen), slot) =>
      val p = a.value.pin.location
      val ch = SessionProjection.pieceChunk(a.value.chunk)
      need(a.slot == slot && bits.slot == slot && seen.ordinal == slot && bits.chunkId == ch.id && seen.chunkId == ch.id && seen.hasVector,
        k, Refusal.ManifestMismatch)
      piece(i.id, PieceId(p.origin, p.storageOrdinal, a.id), c.s.owner, ch, bits)
    }
    val candidateDigest = rows.foldLeft(StageProgress.Empty)((p, r) => HeldProgress.append(p, restorePiece(r, held.vectors)))
    val actualDigest = sample.foldLeft(StageProgress.Empty)((p, r) => StageProgress.combine(p, r.digest))
    need(candidateDigest == actualDigest && actualDigest == StageProgress(held.chunkCount, held.contentDigest), k, Refusal.ManifestMismatch)
    rows
  }
  def omitted(v: ReadView, a: J.Attempt): Record.IndexOmission = {
    val at = Key(Logical.IndexOmission, Omissions.candidatePrefix(a.key.session, a.key.candidate) :+ Part.Num(a.number))
    val c = archive(v, a.key.session, a.key.candidate, at)
    binding(v, c, a, at)
    val reads = index.reads(v)
    val r = Omissions.record(a, p => LogicalPin(p.version, publication(p.version).filter(g =>
      v.get(GenRow.kind.name, GenRow.key(a.key.session, g)).exists(r => GenRow.value(r).source == a.key.session)), None))
    need(c.attempt.contains(a) && reads.manifestHead(a.key.session.toString).isEmpty &&
      Omissions.logical(reads.incarnation(a.key.session.toString)) == r.receipt.remaining, at, Refusal.ManifestMismatch)
    admissible(r)
    r
  }
  def page(v: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page = {
    val k = Key(kind, prefix)
    ClickHouseTransferPublicationPiecesRead.fixed(v, at, k, parents)
    val tail = after.map { cur =>
      cur.check(kind, at.snapshot)
      cur.position match {
        case CursorPosition.Keyset(last) if last.parts.startsWith(prefix) => last
        case _ => refuse(k, Refusal.InvalidCursor)
      }
    }
    val records: Vector[Record] = kind match {
      case Logical.IndexExpectation => expected(v, heads(v).map(h => UUID.fromString(h.source) -> h).toMap)
      case Logical.IndexInstallation => heads(v).map(installed(v, _)._2)
      case Logical.IndexPiece => heads(v).flatMap { h => val (c, i, p) = installed(v, h); pieces(v, c, i, p) }
      case Logical.IndexOmission => journals(v).collect { case a if a.receipt.exists(_.isInstanceOf[J.Receipt.NotIndexed]) => omitted(v, a) }
      case _ => refuse(k, Refusal.InvalidRecord)
    }
    val remaining = records.sortBy(key)(using keyOrder).dropWhile(r => tail.exists(keyOrder.gteq(_, key(r))))
    var room = bounds.bytes
    val taken = remaining.iterator.take(bounds.records).takeWhile { r =>
      val n = encode(r).size
      need(n <= bounds.bytes, key(r), Refusal.Limit)
      room -= n
      room >= 0L
    }.toVector
    Page(taken, Option.when(taken.size < remaining.size)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(taken.last)))))
  }

  final case class Current(s: StoredSource, g: StoredGeneration, revisionBinding: UUID, desc: Description, enabled: Boolean,
    allowed: Boolean, targetEpoch: Option[Long], attempt: Option[J.Attempt]) {
    def decision: IndexPolicy = policy.decision(g.profile, g.current && !g.retired && g.version.nonEmpty, enabled, allowed, g.pieces,
      attempt.filter(_.receipt.exists(_.isInstanceOf[J.Receipt.NotIndexed])).flatMap(_.reason).map(r => Omission.valueOf(r.toString)))
  }
}
