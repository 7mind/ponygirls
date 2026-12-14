package chronicle.storage.clickhouse

import chronicle.{Check, Claim, Config, DomainError, GenerationRows, IndexPolicy, IndexProfileCatalog, PassageStorage, PiecesSwitch, ProblemPassages, ProblemRows, PublicationParent, PublicationRules,
  SessionArchive, StagedPhase, StorageFailure, StorageFailureClass}
import chronicle.api.{JobState, PassageFormat}
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseFailure, Columns, KeyRange, Parameter, ReadView, Row, SnapshotQuery, SnapshotTable, Stage, WriteView}
import scala.collection.mutable

/** A part of a publication, as a case's place around its record is told it ([[UnitSeam.part]]): the ordinals of the
  * passages it stages (as they open or as they close), or of its pieces. */
enum StagedPart {
  case Passages(ordinals: Set[Int])
  case Pieces(ordinals: Set[Int])
}

/** A publication as units of work (`SessionArchive.publishProblems`; the design's 2.4, Publication). What each unit
  * decides from, it reads at its own head: the engine orders units and validates nothing that a unit read before it
  * opened.
  *
  * | Unit | Reads at its head | Writes |
  * |---|---|---|
  * | start | the claim's authority, the job's staged generations, the security epoch | the run's staged generation; every other staged generation of the job deleted, each a step of the security epoch |
  * | a part's record | the claim's authority, the run's staged generation; of a part of pieces the staged generation's counts of the tags it changes and, for a version, the tags of the parent's pieces it replaces | a `ch.batch` row for each kind of row the part adds, the staged generation (its step, the last points added); with the last part of the passages the generation's row, staged; of a part of pieces the staged generation's changes of its lineage's tag counts (`ch.gcount`) |
  * | discarded pieces | the same, and the recorded parts of the pieces, a bounded number | those parts deleted; with the last of them the step of the pieces back at 0 |
  * | switch | the claim's authority (with it the source and what it has published), the run's staged generation, the generation's row, the staged generation's tag counts; for a version the lineage's latest version, its open segments from this version's ranges on and its tag counts; the runs of pieces the published version holds, where it has pieces | the generation published, its segments and its version, the source's published generation, the job Complete, the staged generation deleted; the staged generation's tag counts folded into its lineage's (`ch.ltag`) and deleted, and what a search reads of the source (`ch.pub`, `ch.pubtag`: [[PublishedRows.publish]]); for a root the replaced lineage's retirement |
  *
  * '''The staged generation as the call holds it.''' The engine orders units; it does not order what a call
  * computes between two of them. A call holds the staged generation's row as its start read it and as each of its
  * own units left it; it forms a part from that row, stages the part, and the unit that records it (a part of the
  * passages, a part of the pieces, a removal of discarded pieces) writes only while the row at its head is that row,
  * whole ([[held]]): a difference is another call of the claim or discarded embedding parts in between, and the
  * unit stops before it has recorded a stage or put a row, as for a staged generation its run no longer owns
  * ([[Stale]]). The switch takes the staged generation by the same comparison. Discarded embedding parts advance
  * the row's `invalidations` ([[invalidate]]), so that the removal of the discarded pieces cannot leave the very row
  * that a call held before them: where it finds no recorded part to remove, nothing else of the row would tell.
  * No caller makes two calls of one claim at once (a worker makes one, and a repeat follows the call that failed);
  * the comparison is what the units themselves keep of it.
  *
  * '''The parent's rows.''' An incremental publication reads rows of its parent between its units (the summary and
  * tags its pieces carry, the pieces it writes again with their vectors). A root that replaces the parent meanwhile
  * leaves the parent's lineage to a retirement, which takes the names of that lineage's vectors away
  * ([[Retiring.step]]). The two agree by the source's pointer: a retirement clears a lineage's names only in a unit
  * that reads the source's published generation off that lineage, so a snapshot that shows cleared names shows the
  * moved pointer too; and a read of the parent checks, in its own snapshot and before it reads a name, that the parent
  * is still the source's published generation. Where it is not, the read stops the parts ([[Replaced]]) and the
  * publication goes to its switch, which decides again at its own head as it does for every publication: the parent
  * is no longer published, so nothing is published and the staged generation is abandoned (or the job ends
  * superseded under a newer revision), and the call answers false.
  *
  * '''Authority.''' The start and the switch need a claim that is current and that its owner's indexing admits
  * ([[Standing.current]]). A part's record, and each read of a part's rows, needs what the port asks of a part: the
  * owner's indexing admits the claim, the job is Running under the claim's fence and run with its lease not ended by
  * the unit's stamp, and the run owns the staged generation ([[owned]]). Every unit that writes relies on the lease:
  * the server refuses its block once the lease has ended, and nothing of it exists then.
  *
  * '''Staged rows.''' A part's rows are staged before its record, outside every unit and outside the writers' queue,
  * each kind under a stage of its own. They are a generation's rows only through the `ch.batch` row that names their
  * stage, which the record's unit puts; and a reader finds that row only through a segment of a published version
  * (`Generations`). So a part whose record fails, is refused or is never made leaves rows that nothing names: they
  * are visible to nobody, the next attempt stages the part again under new stages, and the unnamed stages are what
  * the engine's collection removes. A stage is recorded by one unit at the most, whatever becomes of that unit: a
  * record that is refused spends its stages.
  *
  * '''A repeat.''' A part records, for each kind of row, the range of points it adds: those above the last point that
  * a recorded part of the run added, which the staged generation's row holds and the unit reads at its head. A
  * repeat stages its first step's rows again; where an earlier part added them, they lie below the range of the
  * repeat's part and belong to nothing. A passage's row is staged when it closes; while it is open the staged
  * generation's row keeps its id and ordinal, by which the spans that later steps release of it are placed. */
private[clickhouse] object Publication {
  import ChronicleKinds.*
  import GenerationRows.Kind as RowKind
  import Points.Point
  val PrepareUnit = "publishPrepareRetirement"
  enum Preparation {
    case Unneeded, Refused
    case Ticket(value: CohortRetirement.Prepared)
  }
  /** The claim's run no longer owns the staged generation, or its job is no longer Running under the claim with a
    * lease that has not ended, or the staged generation is no longer the row that the call holds: the publication
    * stops at the part and answers false. */
  final class Stale extends RuntimeException("stale staged generation", null, false, false)
  /** A read of the publication's parent found, in its own snapshot, that the parent is no longer the source's
    * published generation: no further part is formed or recorded, and the switch decides. */
  final class Replaced extends RuntimeException("the publication's parent is no longer published", null, false, false)

  /** What a part's rows are read under: the claim's job and the run's staged generation `generation`. */
  def owned(standing: Standing, staged: Option[Row], generation: UUID): (StoredJob, StoredStaging) =
    (for { job <- standing.leased if standing.admitted; staging <- staged.map(SGenRow.value) if staging.generation == generation && !staging.abandoned } yield (job, staging))
      .getOrElse(throw new Stale)
  /** What a unit of a call writes under: the claim's job, and the run's staged generation while the row at the
    * unit's head is `call`, the row that the call holds, whole. */
  def held(standing: Standing, staged: Option[Row], call: StoredStaging): (StoredJob, StoredStaging) =
    (for { job <- standing.leased if standing.admitted; staging <- staged.map(SGenRow.value) if !staging.abandoned && SGenRow.same(staging, call) } yield (job, staging))
      .getOrElse(throw new Stale)

  /** The deletion of a staged generation: its row, its generation's row if that is written, and, where it has
    * recorded parts, the entry by which their rows are removed in bounded units ([[Retiring]]). The caller advances
    * the security epoch by one for each. */
  def deleted(view: WriteView, staging: StoredStaging): Unit = {
    view.delete(SGen.name, SGenRow.key(staging.job, staging.run))
    if (staging.described) view.delete(Gen.name, GenRow.key(staging.source, staging.generation))
    if (staging.parts > 0) view.put(RetireRow.row(Retirement(staging.source, RetireRow.Staged, staging.generation, staging.lineage)))
  }
  def secured(view: WriteView, security: Option[Row], deleted: Int): Unit =
    if (deleted > 0) Epochs.secure(view, security.map(EpochRow.value).getOrElse(throw DomainError("security-state", Epochs.SecurityUnavailable)), deleted)

  /** The start, for a claim that is current: the run's staged generation that this publication continues
    * (`PublicationRules.continues`), or a new one, a root or the next version of the parent's lineage; every other
    * staged generation of the job (of its other runs, an abandoned one, the run's own over another parent or under
    * another horizon) is deleted. Returns the staged generation and how many it deleted; None for a claim that is
    * no longer current. */
  def start(view: WriteView, standing: Standing, staged: Vector[Row], security: Option[Row], parent: Option[PublicationParent], horizon: Int,
    run: Option[Row], hasTarget: Boolean): Option[(StoredStaging, Int, Boolean)] =
    standing.current.map { (job, _) =>
      val claim = standing.claim
      val retirement = CohortRetirement.plan(view, claim, run, hasTarget)
      retirement.requireRoot(parent.nonEmpty)
      retirement.requireFits(view.unitLimits)
      val all = staged.map(SGenRow.value)
      val continued = all.find(staging => staging.run == claim.runId && !staging.abandoned && PublicationRules.continues(staging.point, parent, horizon))
      val gone = all.filterNot(continued.contains)
      gone.foreach(deleted(view, _))
      secured(view, security, gone.size)
      val staging = continued.getOrElse {
        val generation = UUID.randomUUID()
        val created = StoredStaging(claim.jobId, claim.runId, generation, claim.sessionId, parent.fold(generation)(_.lineage), parent.map(_.generation), horizon, StagedPhase.Passages, 0, None,
          invalid = false, Map.empty, parent.toVector.flatMap(_.cut.state.open.map(open => open.passage.id -> open.passage.ordinal)), Vector.empty, 0, described = false, abandoned = false,
          invalidations = 0)
        view.put(SGenRow.row(created))
        created
      }
      if (gone.nonEmpty || continued.isEmpty) Authority.rely(view, job)
      (staging, gone.size, retirement.needsPrepare)
    }

  /** The stages of a part of the passages: of the closed passages, of the spans and of the Context spans, each
    * where the part has rows of the kind. */
  final case class PassageStages(passages: Option[Stage], spans: Option[Stage], context: Option[Stage])
  /** The record of a part of the passages. `last`: with the last part, the publication's counts and its cut. */
  def passages(view: WriteView, claim: Claim, staging: StoredStaging, step: Int, closed: Vector[Point], spans: Vector[Point], context: Vector[Point], stages: PassageStages,
    open: Vector[(UUID, Int)], last: Option[(ProblemRows.Counts, Option[ProblemRows.Cut])]): StoredStaging = {
    Check(staging.phase == StagedPhase.Passages, "internal", "staged generation resume point not recorded")
    import scala.math.Ordering.Implicits.*
    var parts = staging.parts
    var added = staging.last
    def batch(kind: RowKind, stage: Option[Stage], points: Vector[Point]): Unit = for (of <- stage; top <- points.maxOption if top > staging.added(kind)) {
      view.put(BatchRow.row(StoredBatch(staging.lineage, kind, staging.generation, parts, view.record(of), "", Points.after(staging.added(kind)), Points.after(top), step, of.rows)))
      parts += 1
      added = added.updated(kind, top)
    }
    batch(RowKind.Passage, stages.passages, closed)
    batch(RowKind.Span, stages.spans, spans)
    batch(RowKind.Context, stages.context, context)
    val next = last match {
      case None => staging.copy(step = step, last = added, open = open, parts = parts)
      case Some((counts, cut)) =>
        view.put(GenRow.row(StoredGeneration(staging.source, staging.generation, claim.revision, claim.profile,
          if (staging.parent.isEmpty) PassageFormat.ContextAwareProblems.toString else GenerationRows.lineageFormat, staging.lineage, None, claim.runId, claim.jobId, staging.parent,
          counts.passages, counts.pieces, cut.map(ProblemRows.Cut.json), retired = false, published = false, pieceForm = ponygirls.retrieval.ManifestVectorForm.Float32)))
        staging.copy(phase = StagedPhase.Pieces, step = 0, counts = Some(counts), last = added, open = Vector.empty, parts = parts, described = true)
    }
    if (next != staging) view.put(SGenRow.row(next))
    next
  }
  /** The record of a part of the pieces: the pieces of `ordinals` staged under the first stage of `stages`, their
    * vectors under the second. Of the windows before the parent's cut, those whose first piece the part adds are
    * windows this run wrote again. */
  def pieces(view: WriteView, owner: String, staging: StoredStaging, step: Int, tagged: Vector[(Long, List[String])], stages: Option[(Stage, Stage)], parent: Option[PublicationParent]): StoredStaging = {
    Check(staging.phase == StagedPhase.Pieces && !staging.invalid, "internal", "staged generation resume point not recorded")
    val last = staging.added(RowKind.Piece)._2
    val ordinals = tagged.map(_._1)
    val fresh = ordinals.filter(_ > last).toSet
    var next = staging.copy(step = step)
    for ((staged, vectors) <- stages if fresh.nonEmpty) {
      // The tags are counted of the pieces the part adds, once: a repeat's copies lie at or below `last`. A version's
      // pieces replace its parent's at their ordinals, whose tags are read before this unit puts a row.
      val replaced = parent.toVector.flatMap(value => Generations.tags(view, Generations.Held.version(owner, staging.source, value.lineage, value.version, RowKind.Piece), fresh.min, fresh.max + 1L)
        .collect { case (ordinal, tags) if fresh(ordinal) => tags })
      TagCounts.change(view, staging.generation, tagged.collect { case (ordinal, tags) if fresh(ordinal) => tags }, replaced)
      view.put(BatchRow.row(StoredBatch(staging.lineage, RowKind.Piece, staging.generation, staging.parts, view.record(staged), view.record(vectors), (0, last + 1), (0, fresh.max + 1), step,
        staged.rows)))
      val windows = parent.toVector.flatMap(value => PublicationRules.rewriteWindows(value.cut).map(_._1)).filter(fresh)
      next = next.copy(last = staging.last.updated(RowKind.Piece, (0, fresh.max)), parts = staging.parts + 1, rewritten = staging.rewritten ++ windows)
    }
    if (next != staging) view.put(SGenRow.row(next))
    next
  }
  /** Discarded embedding parts (`rewritePieces`): a bounded number of the recorded parts of the pieces deleted, whose
    * stages thereby lose their names; with the last of them the pieces are written again from the first step. */
  def rewrite(view: WriteView, staging: StoredStaging, bound: Int): StoredStaging = {
    // With the parts go the tag counts of their pieces: the pieces are counted again as they are written again.
    val found = view.getAll(Nil, Vector(KeyRange(Batch.name, BatchRow.of(staging.lineage, RowKind.Piece, staging.generation), None, bound, reverse = false),
      GCount.page(staging.generation)(None, bound))).ranges
    val rows = found.flatMap(range => range.map(row => row.kind -> row.key)).take(bound)
    rows.foreach((kind, key) => view.delete(kind, key))
    if (found.map(_.size).sum > rows.size || found.exists(_.size == bound)) staging else {
      val next = staging.copy(step = 0, invalid = false, last = staging.last - RowKind.Piece, rewritten = Vector.empty)
      view.put(SGenRow.row(next))
      next
    }
  }
  /** What discarded embedding parts undo of the run's staged generation (`PassageStorage.invalidatePieces`): where
    * its pieces are being staged, they are written again from the first step, and the revision of their staging
    * advances, each time (also where they are invalid already: a call that removes the discarded pieces meanwhile
    * does not go on to write pieces it formed before this). While the passages are being staged no piece is, and
    * nothing is undone. */
  def invalidate(view: WriteView, staged: Option[Row]): Unit = staged.map(SGenRow.value).filter(staging => staging.phase == StagedPhase.Pieces && !staging.abandoned)
    .foreach(staging => view.put(SGenRow.row(staging.copy(step = 0, invalid = true, invalidations = staging.invalidations + 1))))

  /** The newest version of `lineage` in the unit's state. */
  def latest(view: ReadView, lineage: UUID): Option[StoredVersion] = view.range(LVerRow.latest(lineage)).headOption.map(LVerRow.value)
  /** The segments of `lineage` that its latest version holds and that end after `starts`, a point for each kind: the
    * rows a version's own ranges can meet (`PassageStorage.tailSegments`), by one statement; at most `most`, beyond
    * which the switch is refused `unit-too-large` before it has put a row ([[StorageLimits.lineageSegments]]). */
  def openSegments(view: ReadView, lineage: UUID, starts: List[(RowKind, Point)], most: Int): Vector[Segment] = {
    val conditions = starts.zipWithIndex.map { case (_, index) => s"(startsWith(key, {p$index:String}) AND (toInt64(a1[3]), toInt64(a1[4])) > ({m$index:Int64}, {o$index:Int64}))" }
    val parameters = starts.zipWithIndex.flatMap { case ((kind, start), index) =>
      List(s"p$index" -> Parameter.Text(LSeg.prefix(lineage, kind.sql)), s"m$index" -> Parameter.Whole(start._1.toLong), s"o$index" -> Parameter.Whole(start._2))
    }
    val found = view.select(SnapshotQuery(s"SELECT key, s1, n1, n2, a1 FROM segs WHERE n2 = {open:Int64} AND (${conditions.mkString(" OR ")}) ORDER BY key ASC LIMIT {most:UInt64}",
      List(SnapshotTable("segs", LSeg.name, LSeg.prefix(lineage))), parameters ++ List("open" -> Parameter.Whole(Segment.Open), "most" -> Parameter.Whole(most.toLong + 1L)))) { record =>
      LSegRow.value(Row(LSeg.name, record.text("key"), "", Columns.empty.copy(s1 = record.text("s1"), n1 = record.whole("n1"), n2 = record.whole("n2"), a1 = record.texts("a1"))))
    }
    if (found.size > most) throw StorageFailure(StorageFailureClass.UnitTooLarge, Some("lineage-segments"),
      new IllegalStateException(s"a version would meet more than $most open segments of its lineage"))
    found
  }
  /** The switch of the next version of the parent's lineage (`PassageStorage.switchIncremental`): for each kind its
    * own ranges replace what the parent's version held there. Each open segment that meets them is closed at this
    * version and its parts outside them are put again with their origin, held from this version on; its own ranges
    * are held from this version on. */
  def incremental(view: WriteView, staging: StoredStaging, parent: PublicationParent, next: Int, segments: Int): Unit = {
    import scala.math.Ordering.Implicits.*
    Check(latest(view, parent.lineage).exists(version => version.generation == parent.generation && version.version == parent.version), "internal",
      "an incremental publication's parent is not its lineage's latest version")
    val written = staging.rewritten.toSet
    val own = PublicationRules.ownRanges(parent.cut, PublicationRules.rewriteWindows(parent.cut).filter((lo, _) => written(lo)).toList)
    val open = openSegments(view, parent.lineage, own.map((kind, ranges) => kind -> ranges.head._1), segments)
    own.foreach { (kind, ranges) =>
      open.filter(_.kind == kind).foreach { segment =>
        val overlapping = ranges.filter((from, until) => from < segment.hi && segment.lo < until)
        if (overlapping.nonEmpty) {
          view.put(LSegRow.row(segment.copy(until = next.toLong)))
          // The parts of the segment outside this version's own ranges stay held.
          val (kept, last) = overlapping.foldLeft((List.empty[(Point, Point)], segment.lo)) { case ((parts, from), (ownFrom, ownUntil)) =>
            (if (from < ownFrom) (from, ownFrom) :: parts else parts, if (ownUntil > from) ownUntil else from)
          }
          (if (last < segment.hi) (last, segment.hi) :: kept else kept).foreach((from, until) => view.put(LSegRow.row(Segment(parent.lineage, kind, next, from, until, segment.origin, Segment.Open))))
        }
      }
      ranges.foreach((from, until) => view.put(LSegRow.row(Segment(parent.lineage, kind, next, from, until, staging.generation, Segment.Open))))
    }
  }
  def whole(staging: StoredStaging): Boolean =
    staging.phase == StagedPhase.Pieces && !staging.invalid && staging.counts.exists(_.steps <= staging.step)

  /** The preparation is disposable until the switch writes publishedBy, and only the switch holding this
    * exact preparation can do so. The prior source pointer is retained by the call, never reconstructed
    * after it has lost the result of a unit. */
  def prepare(view: WriteView, standing: Standing, staged: Option[StoredStaging], described: Option[StoredGeneration], call: StoredStaging,
    run: Option[Row], hasTarget: Boolean): Preparation = {
    val claim = standing.claim
    val published = standing.source.flatMap(_.published)
    (for {
      (job, _) <- standing.current if !published.exists(_.revision > claim.revision)
      staging <- staged if SGenRow.same(staging, call) && !staging.abandoned && whole(staging)
      row <- described if !row.published
    } yield {
      Check(staging.parent.isEmpty && staging.lineage == staging.generation && row.parent.isEmpty && row.lineage == staging.generation &&
        row.source == claim.sessionId && row.id == staging.generation && row.revision == claim.revision && row.profile == claim.profile &&
        row.job == claim.jobId && row.run == claim.runId && row.version.isEmpty && !row.retired && row.retiredBy.isEmpty && row.publishedBy.isEmpty,
        "internal", "a retirement requires the recorded staged root")
      val plan = CohortRetirement.plan(view, claim, run, hasTarget)
      if (!plan.needsPrepare) Preparation.Refused else {
        Authority.rely(view, job)
        Preparation.Ticket(CohortRetirement.prepare(view, claim, staging, row, published, plan))
      }
    }).getOrElse(Preparation.Refused)
  }

  /** What an accepted Complete hands to an entry that takes up an index change in the same unit
    * ([[ClickHousePiecesSwitch]]), all read at the unit's head: the claim, the staged generation and its generation's
    * row as the switch holds them, the source's published generation, the parent, and whether the claim's standing at
    * that head still holds. */
  final case class Landing(claim: Claim, staging: StoredStaging, described: StoredGeneration, pointer: Option[UUID], parent: Option[PublicationParent], live: () => Boolean)
  /** What an accepted Complete does before it writes; a terminal preparation also binds the call's staged row. */
  final case class Completion(consume: (WriteView, Landing) => Unit, prepared: Boolean)
  val Ordinary: Completion = Completion((_, _) => (), prepared = false)

  private val LeaseScanRows = 65536L
  private val LeaseScanBytes = 32L * 1024 * 1024
  private val LeaseMemoryBytes = 64L * 1024 * 1024
  private val LeaseLimitCodes = Set(158, 241, 307)

  /** The writer's fixed head binds the job; the server's clock is sampled when the install calls its by-name probe.
    * This is not the final lease fence: the block still relies on the same lease at commit. */
  private def liveLease(view: WriteView, job: StoredJob): Boolean = job.until.exists { until =>
    val key = Job.key(job.id)
    val statement = SnapshotQuery("SELECT toUnixTimestamp64Milli(now64(3)) AS stamp FROM held_job " +
      "WHERE key = {held_key:String} AND t1 = {held_until:Int64} LIMIT 1 " +
      s"SETTINGS max_threads=1, max_rows_to_read=$LeaseScanRows, max_bytes_to_read=$LeaseScanBytes, max_memory_usage=$LeaseMemoryBytes, read_overflow_mode='throw'",
      List(SnapshotTable("held_job", Job.name, key)), List("held_key" -> Parameter.Text(key), "held_until" -> Parameter.Whole(until)))
    try view.select(statement)(_.whole("stamp")).exists(stamp => until > ClickHouseJobTimes.fromMillis(stamp))
    catch { case failure: ClickHouseFailure if failure.exception.exists(LeaseLimitCodes) =>
      throw DomainError("read-budget", "publication lease probe exceeds its native read envelope")
    }
  }

  def priorKeys(source: UUID, id: UUID): Vector[(String, String)] =
    Vector(Gen.name -> GenRow.key(source, id), PinRetirement.name -> PinRetirement.key(source, id))

  /** The switch: what `PublicationRules.switch` says of the claim's authority, the source's published generation and
    * the publication's parent, all read at the unit's head. `staged`: the run's staged generation at the unit's
    * head; `call`: the row of it that the call holds; `described`: the row of its generation. The staged generation
    * is the call's to switch to, or to abandon, only while `staged` is `call`, whole: any other row is as one its
    * run no longer owns, and nothing is published. (A job that a published generation of a newer revision
    * supersedes ends so whatever is staged: that is the claim's and the source's to decide, and no part's.) A
    * completed switch writes the generation published, as version 0 of its own lineage or as the next version of
    * its parent's, the source's published generation, the job Complete, and deletes the staged generation; a root
    * that replaces a published generation of another lineage leaves that lineage's retirement. */
  def switch(view: WriteView, standing: Standing, staged: Option[StoredStaging], described: Option[StoredGeneration], call: StoredStaging, parent: Option[PublicationParent],
    run: Option[Row], hasTarget: Boolean, preparation: Preparation, segments: Int, counts: => Vector[(String, String, Long)],
    parentRows: Vector[Option[Row]], completion: Completion): Boolean = {
    val claim = standing.claim
    val current = standing.current
    val published = standing.source.flatMap(_.published)
    val generation = call.generation
    val own = staged.filter(staging => !staging.abandoned && SGenRow.same(staging, call))
    // The old row can prove what would have passed the cohort gate, but never names a writable candidate.
    def completionCandidate: Option[(StoredStaging, Boolean)] = own.map(_ -> false).orElse {
      val rewritten = completion.prepared && preparation != Preparation.Refused && whole(call) && staged.exists { now =>
        !now.abandoned && now.generation == generation && now.job == call.job && now.run == call.run && now.source == call.source && now.parent == call.parent
      }
      Option.when(rewritten)(call -> true)
    }
    // A prior pointer confers authority over its batch namespace, so bind it at THIS head.
    // Retirement ends pin/parent authority, not the source's ability to replace that exact pin
    // with a root. Only a proposed parent needs its conditional retirement marker checked.
    if (current.nonEmpty) published.foreach { p =>
      val source = claim.sessionId
      val continuing = parent.filter(_.generation == p.generation)
      val previous = if (continuing.nonEmpty) parentRows(0) else view.get(Gen.name, GenRow.key(source, p.generation))
      val gen = previous.map(GenRow.value).filter(g => g.published && g.source == source && g.pointer == p).getOrElse(Stored.broken(Gen))
      continuing.foreach { expected =>
        if (!gen.current || gen.retired || !gen.version.contains(expected.version) || gen.lineage != expected.lineage) Stored.broken(Gen)
        if (parentRows(1).map(PinRetirementRow.value).exists(mark => CohortRetirement.active(view, source, mark.witness))) Stored.broken(Gen)
      }
    }
    PublicationRules.switch(current.nonEmpty, current.nonEmpty && published.exists(_.revision > claim.revision), published.map(_.generation), parent) match {
      case PublicationRules.Switch.Refused => false
      case PublicationRules.Switch.Superseded =>
        current.foreach { (job, _) => Authority.rely(view, job); Partials.superseded(view, Seq(job)) }
        false
      case PublicationRules.Switch.Abandoned =>
        // The call's own stage, though a part rewrote it after the call read it: the stored row, by generation and parent.
        val abandoning = own.orElse(staged.filter(now => !now.abandoned && now.generation == generation && now.job == call.job && now.run == call.run &&
          now.source == call.source && now.parent == call.parent))
        for ((job, _) <- current; staging <- abandoning) { Authority.rely(view, job); view.put(SGenRow.row(staging.copy(abandoned = true))) }
        false
      case PublicationRules.Switch.Complete => (for {
        (job, _) <- current; (staging, rewritten) <- completionCandidate; row <- described if !row.published; source <- standing.source
      } yield (job, staging, rewritten, row, source)).exists { (job, staging, rewritten, row, source) =>
        Check(whole(staging), "internal", "a switch to a generation whose parts are not all recorded")
        val retirement = CohortRetirement.plan(view, claim, run, hasTarget)
        if (!rewritten) retirement.requireRoot(parent.nonEmpty)
        val accepted: Option[Option[UUID]] = preparation match {
          case _ if rewritten && parent.nonEmpty && retirement.rootRequired => None
          case Preparation.Unneeded if !retirement.needsPrepare =>
            Some(None)
          case Preparation.Ticket(held) if CohortRetirement.installed(view, claim, staging, row, published, retirement, held) =>
            Some(Some(held.binding.witness.ticket))
          case _ => None
        }
        accepted.foreach { publishingTicket =>
          if (rewritten) PiecesSwitch.race("prepared publication stage changed before completion")
          // Before any legacy write: an index change that this unit takes up observes the state the switch decided from.
          completion.consume(view, Landing(claim, staging, row, published.map(_.generation), parent, () => liveLease(view, job)))
          if (publishingTicket.isEmpty) retirement.inline(view, generation)
          val version = parent.fold(0)(_.version + 1)
          parent match {
            case None =>
              Points.kinds.foreach(kind => view.put(LSegRow.row(Segment(generation, kind, 0, (0, 0L), Points.Open, generation, Segment.Open))))
              // The existing vector-name retirement works on a private flat namespace too. Content
              // batches stay named and the replaced flat therefore remains pinnable.
              source.published.collect { case f: PublishedGeneration.Flat => f }.foreach { flat =>
                view.put(RetireRow.row(Retirement(source.id, RetireRow.Lineage, flat.generation, flat.generation)))
              }
              val published = source.published.collect { case p: PublishedGeneration.Lineage => p }
              published.filter(_.lineage != generation).foreach(previous => view.put(RetireRow.row(Retirement(source.id, RetireRow.Lineage, previous.lineage, previous.lineage))))
            case Some(value) => incremental(view, staging, value, version, segments)
          }
          view.put(LVerRow.row(StoredVersion(staging.lineage, version, generation, claim.runId, claim.jobId)))
          val switched = row.copy(version = Some(version), published = true, publishedBy = publishingTicket)
          PublishedRows.publish(view, claim, switched, TagCounts.fold(view, staging.lineage, version, counts), segments)
          view.put(GenRow.row(switched))
          view.put(SrcRow.row(source.copy(published = Some(PublishedGeneration(generation, claim.revision, staging.lineage, version)))))
          view.delete(SGen.name, SGenRow.key(staging.job, staging.run))
          JobRows.put(view, job.copy(state = JobState.Complete, error = None, failureStage = None, until = None))
          Authority.rely(view, job)
        }
        accepted.nonEmpty
      }
    }
  }
}

/** `publishProblems`, `publicationParent` and `retire` of `SessionArchive` ([[Publication]]). */
private[clickhouse] trait PublicationPorts extends SessionArchive with ClaimUnits {
  import ChronicleKinds.*
  import GenerationRows.Kind as RowKind
  protected def deployment: Config
  protected def executable: IndexProfileCatalog
  protected def storageLimits: StorageLimits
  /** A case's place in a part's record, inside its unit and before anything of it is written ([[UnitSeam.part]]). */
  private[clickhouse] def refusing(part: StagedPart): Unit
  /** What the units of the maintenance and of a retirement do ([[Retiring]]). */
  private[clickhouse] def retiring: Retiring

  private def staged(claim: Claim): (String, String) = SGen.name -> SGenRow.key(claim.jobId, claim.runId)

  /** The start, the parts of the passages and of the pieces that the run has not recorded yet, and the switch: each
    * a unit of its own, the rows of a part staged before its unit ([[Publication]]). This store has no last phase:
    * a piece is found by a search when a published generation holds it, and its resume hint names nothing. */
  def publishProblems(claim: Claim, rows: ProblemRows): Boolean = publishWith(claim, rows, Publication.Ordinary)

  /** `publishProblems` whose accepted Complete also runs its completion in the switch's unit, before the legacy writes. */
  private[clickhouse] def publishWith(claim: Claim, rows: ProblemRows, completion: Publication.Completion): Boolean =
    publishContinuing(claim, rows)((_, finish) => finish(completion))

  /** With the legacy parts recorded, hand the caller a synchronous, switch-only continuation. Partial or refused
    * work has no candidate to prepare but still goes to the same switch to classify the publication. */
  private[clickhouse] def publishContinuing(claim: Claim, rows: ProblemRows)(
    continue: (Option[StoredStaging], Publication.Completion => Boolean) => Boolean): Boolean = try {
    start(claim, rows.parent) match {
      case None => false
      case Some((staging, deleted, needsPrepare)) =>
        // What the start deleted of the job's earlier staged generations: their recorded parts, in bounded units.
        if (deleted > 0) retiring.left(claim.sessionId, RetireRow.Staged)
        val written = if (staging.phase == StagedPhase.Passages) writePassages(claim, staging, rows) else staging
        val counts = written.counts.getOrElse(throw DomainError("internal", "staged generation without its counts"))
        val valid = if (written.invalid) rewritePieces(claim, written) else written
        // Where a read of the parent stopped the parts (Publication.Replaced), `whole` is the staged generation as
        // the last recorded part left it, and the switch below decides as for any publication. It cannot publish
        // such a one: a generation is published once, under an id of its own, so the source's pointer never returns
        // to the parent and the rule answers abandoned, superseded or refused; and the step of the pieces is below
        // the publication's steps (the last part, which alone sets it there, is never recorded after the stop),
        // which a completed switch refuses (`internal`) before it puts a row.
        val whole = if (valid.step < counts.steps) writePieces(claim, valid, counts, rows) else valid
        val selected = Vector(staged(claim), Gen.name -> GenRow.key(claim.sessionId, whole.generation)) ++ CohortRetirement.runKeys(claim)
        val target = CohortRetirement.targetProbe(claim)
        val preparation = if (!needsPrepare) Publication.Preparation.Unneeded else leased[Publication.Preparation](Publication.Preparation.Refused)(unit(Publication.PrepareUnit) { view =>
          val (found, read, ranges) = standing(view, claim, selected, target)
          Publication.prepare(view, found, read(0).map(SGenRow.value), read(1).map(GenRow.value), whole, read.lift(2).flatten, ranges.exists(_.nonEmpty))
        })
        continue(Option.when(Publication.whole(whole) && preparation != Publication.Preparation.Refused)(whole), completion =>
          leased(false)(unit(Units.PublishSwitch) { view =>
            val prior = rows.parent.toVector.flatMap(p => Publication.priorKeys(claim.sessionId, p.generation))
            val spans = (Vector(TagCounts.page(GCount, whole.generation)) ++ target) :+ ClickHousePiecesSweepNotices.historyProbe(claim.sessionId)
            val (found, read, ranges) = standing(view, claim, selected ++ prior, spans)
            val switched = Publication.switch(view, found, read(0).map(SGenRow.value), read(1).map(GenRow.value), whole, rows.parent, read.take(selected.size).lift(2).flatten,
              ranges.slice(1, spans.size - 1).exists(_.nonEmpty), preparation, storageLimits.lineageSegments, TagCounts.rest(view, GCount, whole.generation, ranges(0)), read.drop(selected.size), completion)
            if (switched && ranges.last.nonEmpty) found.source.flatMap(_.published).foreach { previous =>
              ClickHousePiecesSweepNotices.replaced(view, chronicle.PiecesPreparationJournal.Key(claim.sessionId, previous.generation))
            }
            switched
          }))
    }
  } catch { case _: Publication.Stale => false }

  private def start(claim: Claim, parent: Option[PublicationParent]): Option[(StoredStaging, Int, Boolean)] = leased(Option.empty[(StoredStaging, Int, Boolean)])(unit(Units.PublishStart) { view =>
    val (found, read, ranges) = standing(view, claim, Vector(Epoch.name -> SecurityKey) ++ CohortRetirement.runKeys(claim),
      Vector(SGenRow.ofJob(claim.jobId)) ++ CohortRetirement.targetProbe(claim))
    if (found.current.nonEmpty) Check(executable.resolve(claim.profile).policy == IndexPolicy.ContextAwareProblemsV1, "invalid", "publication payload does not match profile policy")
    Check(ranges(0).size < SGenRow.OfJob, "internal", "a job with more staged generations than a start reads")
    Publication.start(view, found, ranges(0), read(0), parent, deployment.indexing.metadataHorizonWindows, read.lift(1).flatten, ranges.drop(1).exists(_.nonEmpty))
  })

  /** A unit of the call that holds the staged generation as `call`: the claim's authority and the run's staged
    * generation at its head, which must be that row, whole ([[Publication.held]]), then `write`. What it answers is
    * the row as the unit leaves it: the row that the call holds from then on. */
  private def part(claim: Claim, call: StoredStaging, name: String, told: Option[StagedPart])(write: (WriteView, StoredStaging) => StoredStaging): StoredStaging =
    leased[StoredStaging](throw new Publication.Stale)(unit(name) { view =>
      val (found, read, _) = standing(view, claim, Vector(staged(claim)))
      val (job, staging) = Publication.held(found, read(0), call)
      told.foreach(refusing)
      Authority.rely(view, job)
      write(view, staging)
    })
  /** A read of a part's rows: a unit that only reads, under what a part is written under. `work` is given the
    * run's staged generation and the source's published generation, both of the read's own snapshot (the claim's
    * authority reads the source's row with it: no statement more). */
  private def reads[A](claim: Claim, generation: UUID)(work: (ReadView, StoredStaging, Option[PublishedGeneration]) => A): A = reading { view =>
    val (found, read, _) = standing(view, claim, Vector(staged(claim)))
    work(view, Publication.owned(found, read(0), generation)._2, found.source.flatMap(_.published))
  }

  private def writePassages(claim: Claim, start: StoredStaging, rows: ProblemRows): StoredStaging = {
    var current = start
    // The passages this publication may still be given spans of: those open, and those that closed in the step at hand.
    val known = mutable.Map.from(start.open)
    val closedAt = mutable.Map.empty[UUID, Int]
    // The ordinal of each span's passage, found when the span is given and kept until its part is recorded: a part
    // is recorded in a later step than the one that closed the passages of its first spans.
    val placed = mutable.Map.empty[(UUID, Long), Int]
    def record(batch: Vector[ProblemRows.Passages], step: Int, last: Option[(ProblemRows.Counts, Option[ProblemRows.Cut])]): Unit = {
      val closed = batch.flatMap(_.closed)
      val spans = batch.flatMap(_.spans).map(span => placed.remove((span.passageId, span.ordinal)).getOrElse(throw DomainError("internal", "a publication's span without its passage")) -> span)
      val context = batch.flatMap(_.context)
      val source = claim.sessionId.toString
      val stages = staging { staging =>
        def stage(table: ponygirls.clickhouse.StagedTable, staged: Vector[ponygirls.clickhouse.StagedRow]): Option[Stage] = Option.when(staged.nonEmpty) {
          val opened = staging.open(table, claim.owner, source)
          opened.insert(staged)
          opened
        }
        Publication.PassageStages(stage(ChronicleTables.Passages, closed.map(Generations.passageRow)),
          stage(ChronicleTables.Spans, spans.zipWithIndex.map { case ((passage, span), index) => Generations.spanRow(index, passage, span) }),
          stage(ChronicleTables.Context, context.map(Generations.contextRow)))
      }
      val open = known.iterator.filterNot((id, _) => closedAt.contains(id)).toVector.sortBy(_._2)
      current = part(claim, current, Units.PublishPassages, Some(StagedPart.Passages(batch.flatMap(row => (row.opened ++ row.closed).map(_.ordinal)).toSet))) { (view, staging) =>
        Publication.passages(view, claim, staging, step, closed.map(passage => (0, passage.ordinal.toLong)), spans.map((passage, span) => (passage, span.ordinal)),
          context.map((ordinal, _) => (0, ordinal)), stages, open, last)
      }
      ClickHouseAttempt.of(claim).advance()
    }
    val batches = new PublicationRules.Batches[ProblemRows.Passages](PublicationRules.passageBytes, (batch, step) => record(batch, step, None))
    val replayed = rows.passages(start.step) { (step, value) =>
      closedAt.filterInPlace { (id, at) => if (at < step) known.remove(id); at >= step }
      value.opened.foreach { passage => known(passage.id) = passage.ordinal; batches.add(step, ProblemRows.Passages(Vector(passage), Vector.empty, Vector.empty, Vector.empty)) }
      value.closed.foreach { passage =>
        known(passage.id) = passage.ordinal; closedAt(passage.id) = step
        batches.add(step, ProblemRows.Passages(Vector.empty, Vector(passage), Vector.empty, Vector.empty))
      }
      value.spans.foreach { span =>
        placed((span.passageId, span.ordinal)) = known.getOrElse(span.passageId, throw DomainError("internal", "a publication's span without its passage"))
        batches.add(step, ProblemRows.Passages(Vector.empty, Vector.empty, Vector(span), Vector.empty))
      }
      value.context.foreach(span => batches.add(step, ProblemRows.Passages(Vector.empty, Vector.empty, Vector.empty, Vector(span))))
    }
    record(batches.drain(), 0, Some((replayed.counts, replayed.cut)))
    current
  }

  /** Discarded embedding parts: the recorded parts of the pieces are deleted, a bounded number a unit, and the
    * pieces are then written again from the first step. */
  private def rewritePieces(claim: Claim, start: StoredStaging): StoredStaging = {
    var current = start
    while (current.invalid) current = part(claim, current, Units.PublishRewrite, None)((view, staging) => Publication.rewrite(view, staging, storageLimits.maintenanceRows))
    current
  }

  /** The parts of the pieces from the step of `start` on; the staged generation as the last of them leaves it. */
  private def writePieces(claim: Claim, start: StoredStaging, counts: ProblemRows.Counts, rows: ProblemRows): StoredStaging = {
    var current = start
    val dimensions = deployment.embedding.dimensions
    val stored = new ProblemRows.Stored {
      private var finals = (0, Vector.empty[ProblemRows.Final])
      // A passage's pieces are consecutive: one batch of final passages read at a time.
      def passage(ordinal: Int): ProblemRows.Final = {
        if (ordinal < finals._1 || ordinal >= finals._1 + finals._2.size)
          finals = (ordinal, reads(claim, start.generation)((view, staging, _) => Generations.finals(view, Generations.Held.own(claim.owner, staging, RowKind.Passage), ordinal, PassageStorage.rowsPerBatch)))
        finals._2.lift(ordinal - finals._1).getOrElse(throw DomainError("internal", "staged passage missing"))
      }
      private def parent: PublicationParent = rows.parent.getOrElse(throw DomainError("internal", "a root publication has no parent's pieces"))
      /** The parent's pieces, which it must hold as its lineage's latest version (`stale-claim` otherwise, the
        * port's sentence) and as the source's published generation `published`, read in the same snapshot: a parent
        * that a root replaced may have lost the names of its vectors to a retirement, which clears them only where
        * the source's pointer is off the lineage, so the pointer is asked before a name is read
        * ([[Publication.Replaced]]: the parts stop and the switch decides). */
      private def held(view: ReadView, published: Option[PublishedGeneration]): Generations.Held = {
        Check(Publication.latest(view, parent.lineage).exists(version => version.generation == parent.generation && version.version == parent.version), "stale-claim",
          "the parent is no longer its lineage's latest version")
        if (!published.exists(_.generation == parent.generation)) throw new Publication.Replaced
        Generations.Held.version(claim.owner, claim.sessionId, parent.lineage, parent.version, RowKind.Piece)
      }
      def carried(ordinals: Vector[Long]): Vector[ProblemRows.Final] = if (ordinals.isEmpty) Vector.empty else reads(claim, start.generation) { (view, _, published) =>
        val found = Generations.carried(view, held(view, published), ordinals)
        ordinals.map(ordinal => found.get(ordinal).map(chunk => ProblemRows.Final(chunk.summary, chunk.tags)).getOrElse(throw DomainError("internal", "the parent's piece is not its member")))
      }
      def members(from: Long, until: Long): Vector[ProblemRows.Piece] =
        reads(claim, start.generation)((view, _, published) => Generations.members(view, held(view, published), ChronicleTables.vectors(dimensions), from, until))
    }
    def record(batch: Vector[ProblemRows.Piece], step: Int): Unit = {
      Check(batch.forall(_.vector.exists(_.size == dimensions)), "invalid", "publication embedding")
      val stages = Option.when(batch.nonEmpty)(staging { staging =>
        val source = claim.sessionId.toString
        val pieces = staging.open(ChronicleTables.Pieces, claim.owner, source)
        pieces.insert(batch.map(Generations.pieceRow))
        val vectors = staging.open(ChronicleTables.vectors(dimensions), claim.owner, source)
        vectors.insert(batch.map(Generations.vectorRow))
        (pieces, vectors)
      })
      current = part(claim, current, Units.PublishPieces, Some(StagedPart.Pieces(batch.map(_.ordinal).toSet)))((view, staging) =>
        Publication.pieces(view, claim.owner, staging, step, batch.map(piece => piece.ordinal.toLong -> piece.chunk.tags), stages, rows.parent))
      ClickHouseAttempt.of(claim).advance()
    }
    val batches = new PublicationRules.Batches[ProblemRows.Piece](PublicationRules.pieceBytes, (batch, step) => record(batch, step))
    // A read of the parent that finds it replaced ends the parts here: what was recorded stays recorded for the
    // staged generation, the part in hand is not recorded, and the switch decides what becomes of both.
    try {
      rows.pieces(start.step, stored) { (step, pieces) => pieces.foreach(batches.add(step, _)) }
      record(batches.drain(), counts.steps)
    } catch { case _: Publication.Replaced => () }
    current
  }

  /** A read of one unit: the source and what it has published, the published generation's row, and the extents of
    * that generation's revision and of the claim's. Some when the port's conditions hold (`PostgresArchive.
    * publicationParent`): the published generation is a version of a lineage with a cut under the configured
    * horizon, of the claim's profile, not retired and in a current format; its revision is not above the claim's,
    * both are revisions of one epoch and the claim's holds at least its messages. An exact rebuild/renewal run or
    * a qualifying unfulfilled retirement must publish a root. */
  def publicationParent(claim: Claim): Option[PublicationParent] = if (!deployment.indexing.incrementalPublication) None else reading { view =>
    val read = Reads.all(view, Vector(Src.name -> Src.key(claim.sessionId)) ++ CohortRetirement.runKeys(claim), CohortRetirement.targetProbe(claim))
    for {
      source <- read.rows.head.map(SrcRow.value) if !source.tombstone
      published <- source.published
      if !CohortRetirement.requiresRoot(view, claim, read.rows.lift(1).flatten, read.ranges.exists(_.nonEmpty))
      generation <- view.get(Gen.name, GenRow.key(source.id, published.generation)).map(GenRow.value)
      if generation.published && generation.pointer == published
      cut <- generation.cut
      version <- generation.version
      if !CohortRetirement.retired(view, generation)
      if generation.published && generation.profile == claim.profile && !generation.retired && generation.current && generation.revision <= claim.revision
      extents = Reads.extents(view, source.id, List(generation.revision, claim.revision).distinct)
      of <- extents.get(generation.revision)
      claimed <- extents.get(claim.revision)
      if of.epoch == claimed.epoch && of.messages <= claimed.messages
      restored = ProblemRows.Cut.decode(cut, claim.sessionId, claim.runId)
      if restored.horizon == deployment.indexing.metadataHorizonWindows
    } yield PublicationParent(generation.id, generation.lineage, version, restored)
  }

  /** What the switches of the claim's source left without a reader, in bounded units ([[Retiring]]): the names of the
    * vectors' stages of the lineages that a root's switch replaced. It may fail at any unit and be repeated; the
    * maintenance completes what it leaves. */
  def retire(claim: Claim): Unit = {
    retiring.left(claim.sessionId, RetireRow.Lineage)
    retiring.cohorts(Some(claim.sessionId))
    retiring.embeddingParts(Some(claim))
  }
}
