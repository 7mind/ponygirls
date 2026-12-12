package chronicle.storage.clickhouse

import chronicle.{Check, Claim, GenerationRows, ProblemRows, PublicationPieces, PublicationRules, SessionProjection, StagedPhase, Wire}
import java.util.UUID
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{ReadLimits, ReadView}
import ponygirls.retrieval.ManifestVectorForm

/** A borrow of a native snapshot, including the ReadView supplied by ClickHouseSearchUnits.readSnapshot.
  * The token holds only identities, not the view or its head. All data statements (including the floor checks)
  * use this one borrow. A subsequent borrow validates the same authority, not the entire engine sequence. */
private[clickhouse] final class ClickHousePublicationPieces(view: ReadView, policy: IndexingPolicy, profiles: Set[String]) extends PublicationPieces {
  import ChronicleKinds.{Gen, LVer, Pub, SGen, Space, Profile, Src}
  import ClickHousePublicationPiecesRows.*
  import PublicationPieces.*
  import ClickHousePublicationPieces.*
  private val lane = GenerationRows.Kind.Piece

  private def generation(source: UUID, id: UUID): Option[StoredGeneration] =
    point(view.get(Gen.name, GenRow.key(source, id))).map(r => decoded(GenRow.value(r)))
      .filter(g => g.source == source && g.id == id)

  private def live(source: StoredSource, id: UUID): StoredGeneration = {
    val pointer = current(source.published.filter(_.generation == id))
    val gen = current(generation(source.id, id).filter(g => g.published && g.revision <= source.head &&
      (g.flat || g.version.exists(_ >= 0)) && g.pointer == pointer))
    if (point(CohortRetirement.retired(view, gen))) stale()
    prove(gen.pieces >= 0)
    gen
  }
  private def version(gen: StoredGeneration): Unit = gen.version.foreach { v =>
    val key = LVer.key(gen.lineage, v)
    val found = point(view.get(LVer.name, key)).map(r => decoded(LVerRow.value(r)))
    prove(found.contains(StoredVersion(gen.lineage, v, gen.id, gen.publishingRun, gen.publishingJob)))
  }
  private def dimensions(profile: String): Int = {
    prove(Keys.fits(profile))
    val spec = point(view.get(Profile.name, Profile.key(profile))).map(r => decoded(ProfileRow.checked(r))).getOrElse(projection())
    val space = point(view.get(Space.name, Space.key(spec.space))).getOrElse(projection())
    decoded(SpaceRow.dimensions(space))
  }

  private def candidateState(claim: Claim, work: Work): Bound = {
    val key = SGenRow.key(claim.jobId, claim.runId)
    val (standing, rows, _) = point(Authority.read(view, claim, policy, profiles, Vector(SGen.name -> key)))
    val job = current(standing.current.map(_._1).filter(j => j.owner == claim.owner && j.retryEpoch == ClickHouseAttempt.epoch(claim)))
    val source = current(standing.source.filter(s => s.id == claim.sessionId && !s.published.exists(_.revision > claim.revision)))
    val staged = current(rows.head.map(r => decoded(SGenRow.value(r))).filter(s => s.job == job.id && s.run == job.run && s.source == source.id &&
      s.described && s.phase == StagedPhase.Pieces && !s.invalid && !s.abandoned && s.counts.exists(_.steps <= s.step)))
    val revision = current(ClickHousePublicationPiecesRows.revision(view, work, source.id, claim.revision).filter(_.binding == claim.revisionBinding.id))
    val g = current(generation(source.id, staged.generation).filter(g => g.current && !g.published && g.version.isEmpty && !g.retired &&
      g.retiredBy.isEmpty && g.publishedBy.isEmpty && g.publishingRun.contains(job.run) && g.publishingJob.contains(job.id) &&
      g.revision == claim.revision && g.profile == claim.profile && g.lineage == staged.lineage && g.parent == staged.parent &&
      staged.counts.exists(c => c.pieces == g.pieces && c.passages == g.passages)))
    val parent = staged.parent.map { id =>
      val p = live(source, id)
      if (!p.current || p.lineage != staged.lineage || p.version.isEmpty || p.profile != g.profile || p.cut.isEmpty) stale()
      val prior = current(ClickHousePublicationPiecesRows.revision(view, work, source.id, p.revision))
      if (prior.epoch != revision.epoch || prior.messages > revision.messages || cut(p, claim.runId).horizon != staged.horizon) stale()
      version(p)
      p
    }
    if (parent.isEmpty && staged.lineage != g.id) stale()
    prove(g.pieces >= 0)
    val basis = Basis(source.published.map(_.generation), Some(Wire.hash(SGenRow.row(staged).body)))
    Bound(Snapshot(source.owner, g, parent, basis, Some(revision.binding)), Some(staged))
  }

  private def publishedState(source: UUID, id: UUID, origins: Boolean): Bound = {
    val s = current(point(view.get(Src.name, Src.key(source))).map(r => decoded(SrcRow.value(r))).filter(s => s.id == source && !s.tombstone))
    val g = live(s, id)
    prove(g.current)
    version(g)
    val parent = if (!origins) None else g.parent.map { id =>
      val p = current(generation(source, id).filter(p => p.published && p.lineage == g.lineage && p.profile == g.profile &&
        g.version.exists(n => n > 0 && p.version.contains(n - 1))))
      p
    }
    Bound(Snapshot(s.owner, g, parent, Basis(Some(g.id), None), None), None)
  }
  private def bound(target: Target, work: Work): Bound = target match {
    case Target.Candidate(claim) => candidateState(claim, work)
    case Target.Published(source, id) => publishedState(source, id, origins = true)
    case Target.Fill(source, id) => publishedState(source, id, origins = false)
    case Target.Verify(source, id) => publishedState(source, id, origins = false)
  }
  private def checked(plan: Plan, work: Work): Bound = {
    val found = bound(plan.target, work)
    if (found.snapshot != plan.state || found.snapshot.basis != plan.basis || found.snapshot.generation.pieces != plan.count) stale()
    found
  }
  def recheck(plan: Plan): Unit = { checked(plan, new Work); () }
  def vectorForm(plan: Plan): ManifestVectorForm = { recheck(plan); ManifestVectorForm.Float32 }

  private def cut(g: StoredGeneration, run: UUID): ProblemRows.Cut =
    decoded(ProblemRows.Cut.decode(g.cut.getOrElse(projection()), g.source, run))
  private def ownRange(count: Int): Vector[Range] = cover(count, Iterator.single((0L, count.toLong)))
  private def lineage(g: StoredGeneration, v: Int): SessionProjection.LineagePin = SessionProjection.LineagePin(g.lineage, v)
  private def identity(g: StoredGeneration): Identity = Identity(g.id, g.revision, g.version.map(lineage(g, _)))

  def plan(target: Target): Plan = {
    val work = new Work
    val found = bound(target, work); val s = found.snapshot; val g = s.generation
    val (pin, ranges) = target match {
      case Target.Candidate(claim) =>
        val staged = current(found.staged)
        val ranges = s.parent.fold(ownRange(g.pieces)) { parent =>
          val resume = cut(parent, claim.runId)
          val written = staged.rewritten.toSet
          val windows = PublicationRules.rewriteWindows(resume)
          prove(written.size == staged.rewritten.size && written.subsetOf(windows.map(_._1).toSet))
          cover(g.pieces, stagedOwn(resume, windows.filter((lo, _) => written(lo)).toList))
        }
        val v = s.parent.fold(0)(p => Math.incrementExact(p.version.getOrElse(projection())))
        Identity(g.id, g.revision, Some(lineage(g, v))) -> ranges
      case _: Target.Fill =>
        pastEnd(view, work, Generations.Held.version(s.owner, g, lane), g.pieces)
        identity(g) -> ownRange(g.pieces)
      case _: Target.Verify => identity(g) -> ownRange(g.pieces)
      case _: Target.Published if g.flat => identity(g) -> ownRange(g.pieces)
      case _: Target.Published =>
        val segments = intervals(view, work, g, None, DirectoryRows + 1)
        if (segments.size > DirectoryRows) budget()
        var next = 0L
        segments.zipWithIndex.foreach { (interval, i) =>
          val seg = interval.segment
          density(seg.lo._2 == next && next <= g.pieces)
          if (seg.hi == Points.Open) { density(i == segments.size - 1); next = g.pieces.toLong }
          else { density(interval.end <= g.pieces); next = interval.end }
        }
        density(next == g.pieces && segments.lastOption.exists(_.segment.hi == Points.Open))
        val ranges = cover(g.pieces, segments.iterator.filter(_.segment.origin == g.id).map(i => i.segment.lo._2 -> i.end))
        identity(g) -> ranges
    }
    density(ranges.forall(r => r.kind == RangeKind.Fresh || s.parent.exists(_.pieces >= r.end)))
    Plan(target, pin, s.parent.map(identity), g.pieces, ranges, s.basis, s)
  }

  private def piecesIn(plan: Plan, found: Bound, first: Int, limit: Int, selection: Selection, work: Work): Vector[Piece] = {
    val end = until(first, limit, plan.count)
    val s = found.snapshot; val g = s.generation
    val windows = PublicationPieces.windows(plan, first, end, selection).toVector
    if (windows.isEmpty) Vector.empty else {
      pageSize(windows.iterator.map(_.count.toLong).sum + 1)
      val width = dimensions(g.profile)
      lazy val base = Generations.Held.version(s.owner, g, lane)
      if (g.flat) flatDirectory(view, work, base, plan.count)
      val published = if (found.staged.nonEmpty) s.parent else Some(g)
      val runs = published.filterNot(_.flat).toVector.flatMap { p =>
        point(view.get(Pub.name, PubRow.key(s.owner, g.source))).map(r => decoded(PubRow.value(r))).filter(pub =>
          pub.owner == s.owner && pub.source == p.source && pub.generation == p.id && pub.revision == p.revision &&
            pub.profile == p.profile && pub.lineage == p.lineage && p.version.contains(pub.version) && pub.current && !pub.retired).toVector.flatMap(_.runs)
      }
      prove(runs.forall(r => r.lo >= 0 && r.lo < r.hi && published.exists(_.pieces >= r.hi)) &&
        runs.iterator.zip(runs.iterator.drop(1)).forall((l, r) => l.hi <= r.lo))
      val result = windows.flatMap { range =>
        val held = found.staged match {
          case Some(staging) if range.kind == RangeKind.Fresh => Generations.Held.own(s.owner, staging, lane)
          case Some(_) => Generations.Held.version(s.owner, current(s.parent), lane)
          case None => base
        }
        ClickHousePublicationPiecesRows.pieces(view, work, held, width, range, found.staged.nonEmpty && range.kind == RangeKind.Fresh, runs)
      }
      density(result.map(_.id).distinct.size == result.size)
      // A stage is addressed by (owner, source, stage), but an origin claim must also be a generation
      // of this source/lineage. Not even a valid stage supplies that link by itself.
      val origins = result.iterator.map(_.value.pin.location.origin).toSet.excl(g.id)
      def originBound(o: StoredGeneration, id: UUID): Boolean =
        o.id == id && o.source == g.source && o.published && o.lineage == g.lineage && o.profile == g.profile && !o.retired &&
          o.version.exists(v => if (found.staged.nonEmpty) s.parent.flatMap(_.version).exists(v <= _) else g.version.exists(v < _))
      s.parent.filter(p => origins(p.id)).foreach(p => prove(originBound(p, p.id)))
      origins.iterator.filterNot(id => s.parent.exists(_.id == id)).grouped(ReadLimits.MaxKeys).foreach { group =>
        val found = point(Reads.all(view, group.map(id => Gen.name -> GenRow.key(g.source, id)).toVector)).rows
        group.iterator.zip(found).foreach { (id, row) => prove(row.exists(r => originBound(decoded(GenRow.value(r)), id))) }
      }
      result
    }
  }
  def pieces(plan: Plan, first: Int, limit: Int, selection: Selection): Vector[Piece] = {
    val work = new Work
    piecesIn(plan, checked(plan, work), first, limit, selection, work)
  }
  override def fillSegments(plan: Plan, after: Option[Long], limit: Int): Option[Vector[FillSegment]] = {
    Check(limit > 0 && after.forall(_ >= 0L), "invalid", "invalid interval page")
    val work = new Work
    val s = checked(plan, work).snapshot
    if (s.generation.flat) {
      flatDensity(view, work, Generations.Held.version(s.owner, s.generation, lane), plan.count)
      None
    } else Some(intervals(view, work, s.generation, after, limit).map(_.fill))
  }

  def tags(plan: Plan, after: Option[String], limit: Int): TagPage = {
    tagLimit(limit)
    val work = new Work
    val found = checked(plan, work); val s = found.snapshot; val g = s.generation
    // Historical flat generations don't have lineage counters. A missing counter prefix would not prove
    // that their generated tags are empty (some historical tags were written independently of pieces).
    if (g.flat) projection()
    val base = if (found.staged.nonEmpty) s.parent.map(p => p.lineage -> p.pieces) else Some(g.lineage -> g.pieces)
    ClickHousePublicationPiecesRows.tags(view, work, base, found.staged.map(_ => g.id -> s.parent.fold(0)(_.pieces)), g.pieces, after, limit)
  }

  def facts(plan: Plan): Facts = {
    val work = new Work
    val found = checked(plan, work)
    measure(Iterator.iterate(0L)(_ + FactsRows).takeWhile(_ < plan.count)
      .flatMap(first => piecesIn(plan, found, first.toInt, FactsRows, Selection.Whole, work)))
  }
}

private[clickhouse] object ClickHousePublicationPieces {
  private val DirectoryRows = ClickHousePublicationPiecesRows.MaxPageRows - 1
  private val FactsRows = 256
  private final case class Snapshot(owner: String, generation: StoredGeneration, parent: Option[StoredGeneration],
    basis: PublicationPieces.Basis, revision: Option[UUID]) extends PublicationPieces.State
  private final case class Bound(snapshot: Snapshot, staged: Option[StoredStaging])

  def read[A](view: ReadView, storage: StorageUnits)(work: PublicationPieces => A): A =
    work(new ClickHousePublicationPieces(view, storage.indexingPolicy, storage.knownProfiles))
}
