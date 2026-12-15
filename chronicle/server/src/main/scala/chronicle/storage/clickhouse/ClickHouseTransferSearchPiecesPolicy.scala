package chronicle.storage.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import chronicle.{ArchiveDeclaration, GenerationRows, PiecesPreparation, SearchUnits, SessionProjection, Wire, api}
import chronicle.storage.transfer.{ExportView, Refusal}
import chronicle.storage.transfer.Manifest.{Kind as Logical, Run as WireRun, *}
import java.time.Clock
import java.util.UUID
import ponygirls.auth.{IndexingPolicy as Consent, IndexingService, MemoryAccountStorage}
import ponygirls.retrieval.*
import scala.math.Ordering.Implicits.*

private[clickhouse] final class ClickHouseTransferSearchPiecesPolicy(declaration: ArchiveDeclaration, indexingDefault: Boolean) {
  import ClickHouseTransferKindSeam.StageView
  import ClickHouseTransferSearchPiecesRows.*
  import ClickHouseTransferSearchPiecesPolicy.*
  import ClickHouseTransferSearchOmissions as Omissions

  val consent = Consent(indexingDefault, false, false)
  private val active = SearchUnits.profile(declaration.profiles.preferred)
  def decision(profile: String, current: Boolean, enabled: Boolean, allowed: Boolean, count: Long, reason: Option[Omission]): IndexPolicy =
    if (!PiecesPreparation.matchesSpace(declaration.profiles, active, profile)) IndexPolicy.Held(Hold.EmbeddingSpace)
    else if (!current) IndexPolicy.Held(Hold.StoredForm)
    else if (!enabled) IndexPolicy.Held(Hold.OwnerDisabled)
    else if (!allowed) IndexPolicy.Held(Hold.IndexingDisabled)
    else reason.orElse(Option.when(count > RetrievalUnit.MaxManifestPieces)(Omission.Count)).fold(IndexPolicy.Install)(IndexPolicy.MetadataOnly.apply)

  private def scope(view: StageView, session: UUID, id: UUID, at: Key): Scope = {
    val s = exact(view, source(session), at).asInstanceOf[Record.Source]
    need(!s.tombstone && s.published.contains(id), at, Refusal.MissingLink)
    val g = exact(view, generation(session, id), at).asInstanceOf[Record.Generation]
    val r = exact(view, revision(session, g.revision), at).asInstanceOf[Record.Revision]
    val u = exact(view, Key(Logical.User, Vector(Part.Text(s.owner))), at).asInstanceOf[Record.User]
    val t = view.get(Link.Exact(Key(Logical.OwnerTarget, Vector(Part.Text(s.owner))))).map(_.asInstanceOf[Record.OwnerTarget])
    Scope(s, g, r, u, t)
  }
  private def projected(view: StageView, s: Scope, at: Key): Description = {
    val request = Wire.decode(api.IngestRequest.codecJson, json(view, s.revision, ValueField.Envelope, s.revision.envelope, at)
      .deepMerge(io.circe.Json.obj("messages" -> io.circe.Json.arr(), "files" -> io.circe.Json.arr())))
    val tags = s.g.lineage match {
      case Some(l) => all(view, Logical.LineageTag, Vector(Part.Id(l.id)), at).map(_.asInstanceOf[Record.LineageTag].tag)
      case None => all(view, Logical.PublicationTag, Vector(Part.Id(s.g.id.id)), at).map(_.asInstanceOf[Record.PublicationTag].tag)
    }
    projectedDescription(s.g.id.id, s.g.revision, request.metadata, tags)
  }
  private def terminal(view: StageView, sid: UUID, g: UUID, at: Key): Option[Record.IndexOmission] =
    all(view, Logical.IndexOmission, Omissions.candidatePrefix(sid, g), at).map(_.asInstanceOf[Record.IndexOmission]) match {
      case Vector(a) => Some(a)
      case Vector() => None
      case _ => refuse(at, Refusal.Duplicate)
    }
  private def origin(view: StageView, s: Scope, o: PreparationOrigin, at: Key): Unit = o match {
    case PreparationOrigin.PublishedFill => ()
    case PreparationOrigin.Claimed(run, fence) =>
      val j = exact(view, Key(Logical.Job, Vector(Part.Id(run.job))), at).asInstanceOf[Record.Job]
      need(s.g.run.contains(run.run) && j.revision == s.revision.id && j.profile == s.g.profile && fence >= 0L &&
        linked(j.run == run.run, fence, j.fence, j.state == JobState.Complete), at, Refusal.ManifestMismatch)
  }
  private def epochs(view: StageView, s: Scope, target: Long, indexing: Long, at: Key): Unit = {
    val e = exact(view, Key(Logical.Epochs, Vector.empty), at).asInstanceOf[Record.Epochs]
    need(target >= 0L && indexing >= 0L && s.target.forall(_.epoch >= target) && e.indexing >= indexing, at, Refusal.ManifestMismatch)
  }
  def mode(view: StageView, i: Record.IndexInstallation): ManifestMode.Vectors = {
    val at = key(i)
    val g = exact(view, generation(i.id.session, candidate(i.id, at)), at).asInstanceOf[Record.Generation]
    val p = exact(view, Key(Logical.Profile, Vector(Part.Text(g.profile))), at).asInstanceOf[Record.Profile]
    val s = exact(view, Key(Logical.Space, Vector(Part.Text(p.space))), at).asInstanceOf[Record.Space]
    val embedding = EmbeddingSpace.verified(s.id, json(view, s, ValueField.Descriptor, s.descriptor, at))
    val m: ManifestMode.Vectors = ManifestMode.Vectors(RetrievalProfile(embedding, SessionProjection.retrievalPolicy), form(i.vectorForm.get))
    need(i.profile.contains(m.profile.id) && i.space.contains(embedding.id) && s.width == embedding.dimensions, at, Refusal.ManifestMismatch)
    m
  }
  def slots(view: StageView, i: Record.IndexInstallation): Vector[Record.IndexPiece] = {
    val at = key(i)
    val found = all(view, Logical.IndexPiece, at.parts, at).map(_.asInstanceOf[Record.IndexPiece])
    need(found.size == i.pieceCount && found.zipWithIndex.forall((p, n) => p.slot == n) && found.map(_.id).distinct.size == found.size,
      at, Refusal.InvalidDensity)
    found
  }
  def complete(view: StageView, s: Record.Source): Unit = if (!s.tombstone) s.published.foreach { _ =>
    val at = expectation(s.session)
    exact(view, at, at)
  }
  def prove(view: StageView, r: Record): Unit = located(key(r)) {
    val at = key(r)
    admissible(r)
    r match {
      case e: Record.IndexExpectation if e.policy == IndexPolicy.Absent =>
        // The source's own row and nothing else: its owner, no publication. A tombstone's life is dead because the
        // purge detached it; a live source's, because an omission did and no publication has followed.
        val s = exact(view, source(e.session), at).asInstanceOf[Record.Source]
        need(e.owner.contains(s.owner) && s.published.isEmpty, at, Refusal.ManifestMismatch)
      case e: Record.IndexExpectation =>
        val s = scope(view, e.session, e.publication.get, at)
        val omitted = terminal(view, e.session, s.g.id.id, at)
        val i = e.installation.map(i => exact(view, installation(i), at).asInstanceOf[Record.IndexInstallation])
        need(e.owner.contains(s.source.owner) && e.profile.contains(s.g.profile) &&
          i.forall(i => e.live && e.incarnation == i.incarnation) && omitted.forall(o => i.isEmpty && o.receipt.remaining == IndexLife(e.incarnation, e.live)),
          at, Refusal.ManifestMismatch)
        need(Incarnation(e.incarnation, e.live) == Incarnation.Initial || i.nonEmpty || omitted.nonEmpty, at, Refusal.UnrepresentableStaging)
        val prefs = new MemoryAccountStorage(Clock.systemUTC())
        all(view, Logical.Preference, Vector.empty, at).foreach(a => prefs.imported(Vector(a.asInstanceOf[Record.Account].account)))
        val enabled = s.user.enabled && s.target.nonEmpty
        val allowed = prefs.preference(IndexingService.Chronicle, s.source.owner).enabled(consent)
        val policy = decision(s.g.profile, s.current, enabled, allowed, s.count, omitted.map(_.reason))
        e.policy match {
          case IndexPolicy.MetadataOnly(_) if omitted.isEmpty && policy != e.policy && policy == IndexPolicy.Install =>
            // Some PostgreSQL decisions have no terminal receipt. A guessed reason cannot reproduce one.
            refuse(at, Refusal.UnrepresentableStaging)
          case _ => need(e.policy == policy, at, Refusal.ManifestMismatch)
        }
        val expected = Option.unless(policy.isInstanceOf[IndexPolicy.MetadataOnly])(projected(view, s, at))
        need(e.description == expected, at, Refusal.ManifestMismatch)
      case i: Record.IndexInstallation =>
        val s = scope(view, i.id.session, candidate(i.id, at), at)
        val b = i.binding.get
        val e = exact(view, expectation(s.source.session), at).asInstanceOf[Record.IndexExpectation]
        need(e.installation.contains(i.id) && e.live && e.incarnation == i.incarnation &&
          i.owners == Vector(s.source.owner) && i.pieceCount == s.count && b.revision == s.revision.id && b.revisionBinding == s.revision.binding &&
          i.state == installationState(e.policy), at, Refusal.ManifestMismatch)
        need(e.description.contains(i.description) && i.description == projected(view, s, at), at, Refusal.UnrepresentableStaging)
        epochs(view, s, b.targetEpoch, b.indexingEpoch, at)
        origin(view, s, b.resumed.fold[PreparationOrigin](PreparationOrigin.PublishedFill)(r => PreparationOrigin.Claimed(r, b.fence.get)), at)
        val m = mode(view, i)
        val progress = slots(view, i).foldLeft(StageProgress.Empty)((p, r) => HeldProgress.append(p, restorePiece(r, m)))
        need(progress == StageProgress(i.pieceCount, i.projectionDigest.hex), at, Refusal.ManifestMismatch)
      case p: Record.IndexPiece =>
        val id = p.installation
        val i = exact(view, installation(id), at).asInstanceOf[Record.IndexInstallation]
        val s = scope(view, id.session, candidate(id, at), at)
        need(p.slot < i.pieceCount && s.source.owner == p.postings.owner, at, Refusal.ManifestMismatch)
        val ref = p.piece.get
        val l = s.g.lineage.getOrElse(refuse(at, Refusal.UnrepresentableStaging))
        val members = all(view, Logical.Interval, Vector(Part.Id(l.id), Part.Num(SegmentKind.Piece.ordinal)), at).collect {
          case x: Record.Interval if x.since.exists(_ <= l.version) && x.until.forall(_ > l.version) &&
            x.lo <= Position(0, p.slot.toLong) && x.hi > Position(0, p.slot.toLong) => x.origin
        }
        need(members == Vector(ref.origin), at, Refusal.InvalidInterval)
        val a = exact(view, Key(Logical.Piece, Vector(Part.Id(ref.origin), Part.Num(ref.ordinal), Part.Id(ref.id))), at).asInstanceOf[Record.Piece]
        val c = ClickHouseTransferPublicationPiecesRows.chunk(at, ref.id, id.session, json(view, a, ValueField.Payload, a.payload, at))
        need(chunk(p) == SessionProjection.pieceChunk(c), at, Refusal.ManifestMismatch)
      case o: Record.IndexOmission =>
        val s = scope(view, o.session, o.candidate, at)
        val b = o.binding
        val e = exact(view, expectation(o.session), at).asInstanceOf[Record.IndexExpectation]
        need(terminal(view, o.session, o.candidate, at).contains(o) && e.installation.isEmpty &&
          o.receipt.remaining == IndexLife(e.incarnation, e.live) && b.owner == s.source.owner && b.revision == s.revision.id &&
          b.revisionBinding == s.revision.binding && b.profile == s.g.profile && b.pieceCount == s.count, at, Refusal.ManifestMismatch)
        epochs(view, s, b.targetEpoch, b.indexingEpoch, at)
        origin(view, s, b.origin, at)
        b.origin match {
          case PreparationOrigin.PublishedFill => need(b.previousPublication.contains(o.candidate), at, Refusal.ManifestMismatch)
          case _ => b.previousPublication.foreach(g => exact(view, generation(o.session, g), at))
        }
        b.indexed.foreach { i =>
          val ps = pairs(projected(view, s, at), at)
          need(i.pairCount == ps.size && i.pairDigest.hex == pairDigest(ps), at, Refusal.ManifestMismatch)
        }
        Omissions.historicalPins(o).foreach(p => need(p.publication == publication(p.version).filter(g =>
          view.get(Link.Exact(generation(o.session, g))).nonEmpty), at, Refusal.ManifestMismatch))
      case _ => refuse(at, Refusal.InvalidRecord)
    }
  }
}

private[clickhouse] object ClickHouseTransferSearchPiecesPolicy {
  import ClickHouseTransferKindSeam.StageView
  import ClickHouseTransferSearchPiecesRows.*
  /** The rule of both sites (the preflight's `origin`, the readback's `binding`) for the job that an installed or omitted publication's
    * claimed origin names, given whether the job still carries the origin's run, its fence against the origin's, and whether it is Complete.
    * A job that still carries the run is as the publication left it: Complete, its fence not before the origin's. A job that carries
    * ANOTHER run was written again after the publication (an owner's rebuild, `ReindexCohort`, or the retry of a Complete job, `Jobs.retry`):
    * its fence is strictly later (every such write and every later claim, park or retry raises it) and it is unfinished or failed: a job
    * that completed under that run would have published and replaced this publication. (A Running job refuses the freeze.) */
  def linked(carries: Boolean, fence: Long, jobFence: Long, complete: Boolean): Boolean =
    if (carries) fence <= jobFence && complete else fence < jobFence && !complete
  def source(session: UUID): Key = Key(Logical.Source, Vector(Part.Id(session)))
  def generation(session: UUID, id: UUID): Key = Key(Logical.Generation, Vector(Part.Id(session), Part.Id(id)))
  def revision(session: UUID, rev: Int): Key = Key(Logical.Revision, Vector(Part.Id(session), Part.Num(rev)))
  final case class Scope(source: Record.Source, g: Record.Generation, revision: Record.Revision, user: Record.User, target: Option[Record.OwnerTarget]) {
    def current: Boolean = !g.retired && g.lineage.nonEmpty && g.format.exists(GenerationRows.formats.contains)
    def count: Long = g.lineage.fold(0L)(_.pieces)
  }
  def installationState(p: IndexPolicy): InstallationState = p match {
    case IndexPolicy.Held(_) => InstallationState.Held
    case _ => InstallationState.Installed
  }
  def projectedDescription(id: UUID, rev: Int, metadata: api.Metadata, tags: Iterable[String]): Description = description(Header.copy(
    attributes = SessionProjection.publishedAttributes(SessionProjection.Publication(id, rev, None, metadata, tags.toList)).sorted(using ProjectionAttribute.ordering)))
  def exact(view: StageView, k: Key, at: Key): Record = view.get(Link.Exact(k)).filter(r => key(r) == k).getOrElse(refuse(at, Refusal.MissingLink))
  def all(view: StageView, kind: Logical, prefix: Vector[Part], at: Key): Vector[Record] = {
    var result = Vector.empty[Record]
    var last = Option.empty[Key]
    var next = view.next(kind, prefix, last)
    while (next.nonEmpty) {
      val r = next.get; val k = key(r)
      need(last.forall(keyOrder.lt(_, k)) && k.kind == kind && k.parts.startsWith(prefix), at, Refusal.InvalidCursor)
      need(result.size < Population, at, Refusal.Limit)
      result :+= r
      last = Some(k)
      next = view.next(kind, prefix, last)
    }
    result
  }
  private def json(view: StageView, r: Record, field: ValueField, v: Value, at: Key): io.circe.Json = v match {
    case Value.Blocked(ValueForm.SemanticJson, ref) =>
      need(ref.length <= view.bounds.bytes / 4L, at, Refusal.Limit)
      val check = new ByteCheck(ref)
      val data = Vector.newBuilder[Byte]
      var offset = 0L
      while (offset < ref.length) {
        val b = view.block(key(r), field, offset)
        check.block(b.offset, b.bytes)
        data ++= b.bytes
        offset += b.bytes.size
      }
      check.finish()
      ClickHouseTransferArchiveValues.json(at, data.result())
    case _ => semantic(v, at)
  }

  private val parents = Vector(Logical.User, Logical.Epochs, Logical.Preference, Logical.OwnerTarget, Logical.Profile, Logical.Space,
    Logical.Source, Logical.Revision, Logical.Job, Logical.Generation, Logical.Interval, Logical.Piece, Logical.LineageTag, Logical.PublicationTag)
  def census(source: ExportView, manifest: SealedManifest, bounds: Bounds,
    dispatch: Option[ClickHouseTransferSearchDispatch.Census])(observe: StageView => Unit): IO[Map[Key, Record]] = IO.defer {
    val selected = scala.collection.mutable.LinkedHashMap.empty[Key, Record]
    var bytes = 0L
    def collect(kind: Logical, keep: Record => Boolean): IO[Unit] = {
      val checked = new KindAccumulator(kind)
      var kept = 0
      def read(after: Option[Cursor]): IO[Unit] = source.page(kind, after).flatMap { page => IO {
        page.check(kind, after, source.witness.snapshot, bounds)
        page.records.foreach { r =>
          checked.add(r)
          if (keep(r)) {
            val k = key(r)
            if (kinds(kind)) admissible(r)
            kept += 1
            if (kinds(kind) || Set(Logical.Source, Logical.Preference)(kind)) need(kept <= Population, k, Refusal.Limit)
            val size = encode(r).size.toLong + Measure.HeaderBytes
            bytes += size
            need(bytes <= bounds.bytes / 2L && selected.size < Population * 8, k, Refusal.Limit)
            dispatch.foreach(_.charge(k, size))
            need(selected.put(k, r).isEmpty, k, Refusal.Duplicate)
          }
        }
        if (page.next.isEmpty) need(checked.finish() == manifest.kinds(kind.ordinal), Key(kind, Vector.empty), Refusal.ManifestMismatch)
      } *> page.next.fold(IO.unit)(next => IO.defer(read(Some(next)))) }
      read(None)
    }
    parents.traverse_(kind => collect(kind, _ => true)) *>
      kinds.toVector.sortBy(_.id).traverse_(kind => collect(kind, r => dispatch.forall(_.keeps(r)))) *> collect(Logical.ValueBlock, {
      case row: Record.ValueBlock => selected.contains(row.parent)
      case _ => false
    }) *> source.requireUnchanged *> IO {
      val records = selected.toMap
      val ordered = records.values.toVector.groupBy(_.kind).view.mapValues(_.sortBy(key)(using keyOrder)).toMap
      val domain = bounds
      val view = new StageView {
        val binding = source.witness.snapshot
        val bounds = domain
        def get(target: Link): Option[Record] = target match {
          case Link.Exact(k) => records.get(k)
          case _ => refuse(First, Refusal.InvalidRecord)
        }
        def next(kind: Logical, prefix: Vector[Part], after: Option[Key]): Option[Record] =
          ordered.getOrElse(kind, Vector.empty).find(r => key(r).parts.startsWith(prefix) && after.forall(keyOrder.lt(_, key(r))))
        def group(kind: Logical, prefix: Vector[Part]): Vector[Record] = refuse(Key(kind, prefix), Refusal.InvalidRecord)
        def block(k: Key, field: ValueField, offset: Long): Record.ValueBlock =
          exact(this, ClickHouseTransferStage.blockKey(k, field, offset), k).asInstanceOf[Record.ValueBlock]
      }
      observe(view)
      records
    }
  }
}
