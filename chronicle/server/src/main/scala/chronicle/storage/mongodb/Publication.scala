package chronicle.storage.mongodb

import chronicle.{Check, Claim, DomainError, GenerationRows, ProblemPassages, ProblemRows, PublicationParent, PublicationRules, StagedPhase, StorageFailure, StorageFailureClass}
import chronicle.api.{JobState, PassageFormat}
import java.util.UUID
import ponygirls.mongodb.{ReadUnit, WriteUnit}

/** A publication as units of work (`SessionArchive.publishProblems`): what each unit decides of its own state and
  * writes. Every unit decides all its refusals, and counts what it is about to write against the bounds of a unit,
  * before its first write; a unit that refuses or finds nothing to do writes nothing.
  *
  * | Unit | Reads in its state | Writes |
  * |---|---|---|
  * | [[start]] | the claim's authority, the job's staged generations | the run's staged generation, unless one continues; every other staged generation of the job deleted ([[deleted]]), each a step of the security epoch |
  * | [[passages]], a part | the claim's authority, the run's staged generation | the closed passages and the final spans above the last points that a recorded part added; the staged generation (its step, the last points, the open passages); with the last part the generation's document, staged |
  * | [[pieces]], a part | the same; the staged generation's changes of the tags it changes; for a version the parent's document and the tags of the parent's pieces at the ordinals it adds | the pieces above the last piece that a recorded part added, as many as the unit's bounds admit, each with its words and its vector; the changes of the tag counts; the staged generation (its step, the last piece, the windows it wrote again) |
  * | [[rewrite]] | the same; the first keys of the generation's pieces and tag changes | those removed; once none is left the step of the pieces back at 0 |
  * | [[switch]] | the claim's authority (with it the source and what it has published), the run's staged generation, the generation's document, its changes of the tag counts; for a version the parent's document, the lineage's latest version, the counts that change, the tags of the parent's pieces beyond the version's last one and the source's scope document | the generation with its version and what it holds, the source's published generation, the scope document, the lineage's tag counts with the staged changes deleted, what is left to remove, the staged generation deleted, the job Complete |
  *
  * '''Invisible before the switch.''' A view names a generation by its document, which has no version until its
  * switch ([[Generations.forView]]); the default view is the source's published generation; a search selects by the
  * runs of the scope document. All three are written by the switch's one unit and by nothing before it.
  *
  * '''A part is whole, with the step at which a repeat starts, or not at all.''' Its rows and the staged
  * generation's document are one unit. A repeat is asked for its rows from the recorded step, and its first part
  * holds points that a recorded part added: a unit writes the points above the last one recorded and no other, so no
  * row is written twice and none is compared. Points rise within a kind through a publication: closed passages by
  * their ordinals, final spans by their passages and ordinals, pieces by their ordinals, a version's rewritten
  * windows before its tail. A passage's row is written when it closes; while it is open the staged generation's
  * document keeps its id and ordinal, by which the spans that later steps release of it are placed.
  *
  * '''The staged generation as the call holds it.''' A call forms a part between two units. Every unit of the call
  * takes the staged generation's document in its own state and goes on only while it names the generation and the
  * revision that the call holds and is not abandoned ([[held]]): any other document is another call of the claim,
  * discarded embedding parts, or a staged generation that its run no longer owns, and the call stops having written
  * nothing ([[Stale]]).
  *
  * '''Authority.''' The start and the switch need a claim that is current and that its owner's indexing admits
  * (`Standing.current`). A part's record, and each read of a part's rows, needs what the port asks of a part: the
  * owner's indexing admits the claim, and the job is Running under the claim's fence and run with its lease not
  * ended at the unit's judging instant ([[owned]]). No other unit takes effect between a unit's reads and its
  * writes, so the job that a unit judged is the job as its writes find it; only the clock moves. The start and a
  * part judge the lease once, at that instant: the port asks that a part is ''begun'' under a lease that has not
  * ended, and lets a store write a part that was in flight when the lease ended, which a later claim of the run
  * would write alike. So no attempt that lost its job begins a part, and this storage never raises
  * `LeftoverStaging`. The switch judges the lease a second time, at its last statement ([[switch]]).
  *
  * '''The parent's rows.''' An incremental publication reads rows of its parent between its units. A root that
  * replaces the parent meanwhile leaves the parent's lineage to a retirement, which removes the vectors of that
  * lineage's pieces ([[Retiring]]) only in a unit that reads the source's published generation off the lineage: a
  * state that shows the vectors gone shows the moved pointer, and a read of the parent asks the pointer in its own
  * state before it reads a row. Where the parent is no longer published the read stops the parts ([[Replaced]]) and
  * the switch decides, as it does for every publication: nothing is published and the staged generation is
  * abandoned, or the job ends superseded under a newer revision. */
private[mongodb] object Publication {
  /** The claim's run no longer owns the staged generation, or its job is no longer Running under the claim with a
    * lease that has not ended, or the staged generation is no longer the document that the call holds: the
    * publication stops at the part and answers false. */
  final class Stale extends RuntimeException("stale staged generation", null, false, false)
  /** A read of the publication's parent found, in its own state, that the parent is no longer the source's
    * published generation: no further part is formed or recorded, and the switch decides. */
  final class Replaced extends RuntimeException("the publication's parent is no longer published", null, false, false)
  /** The lease of the claim's job ended inside the switch's unit, after the unit had judged it valid: the unit is
    * given up with everything it wrote, and the publication answers false ([[switch]], ''The lease at the write''). */
  final class Lapsed extends RuntimeException("the claim's lease ended inside the switch", null, false, false)

  /** The states of the storage's refusals of a publication beyond a bound of `PublicationLimits`: more runs than a
    * generation holds, more changed tags than a switch changes, tag arrays beyond what a scope document holds, and a
    * cut beyond what a generation's document holds. */
  object Beyond {
    val Runs = "generation-runs"
    val Tags = "generation-tags"
    val TagBytes = "published-tags"
    val CutBytes = "generation-cut"
  }
  /** Refuses a publication beyond a bound, before the unit that would write beyond it: nothing of that unit
    * exists, and the same publication made again is refused again. */
  def tooLarge(state: String, what: String): Nothing = throw StorageFailure(StorageFailureClass.UnitTooLarge, Some(state), new IllegalStateException(what))

  /** What a part's rows are read under: the run's staged generation `generation`, while the claim is current and the staged generation is
    * not abandoned. */
  def owned(standing: Standing, staged: Option[StoredStaging], generation: UUID): StoredStaging =
    (for { _ <- standing.current; staging <- staged if staging.generation == generation && !staging.abandoned } yield staging).getOrElse(throw new Stale)
  /** What a unit of a call writes under: [[owned]], while the document in the unit's state is the one that the call
    * holds, `call`, by its generation and its revision. */
  def held(standing: Standing, staged: Option[StoredStaging], call: StoredStaging): StoredStaging = {
    val staging = owned(standing, staged, call.generation)
    if (staging.rev != call.rev) throw new Stale
    staging
  }

  /** The deletion of a staged generation: its document, its generation's document if that is written, and, where a
    * part wrote a row, the entry by which its rows are removed in bounded units ([[Leftover.Staged]]): three
    * documents and five index entries at the most. The caller advances the security epoch by one for each. */
  def deleted(unit: WriteUnit, staging: StoredStaging): Unit = {
    StagedDocs.delete(unit, staging)
    if (staging.described) GenerationDocs.delete(unit, staging.generation)
    if (staging.rows) Leftovers.put(unit, Leftover.Staged(staging.source, staging.generation))
  }
  /** The most documents and index entries that [[deleted]] writes. */
  val DeletedDocuments = 3L
  val DeletedEntries: Long = (StagedDocs.collection.entries + GenerationDocs.collection.entries + Leftovers.collection.entries).toLong

  private val SwitchDocuments = 5L
  private def switchEntries: Long = GenerationDocs.collection.entries.toLong + Sources.collection.entries + Published.collection.entries +
    StagedDocs.collection.entries + JobDocs.collection.entries

  /** A rebuilding switch is a root. Account for all its known retirements and reserve room for its ordinary writes,
    * including the maximum tag changes, before accepting the rebuild. The worker checks the same budget before it
    * can create a stage or remove an old one (which would advance the security epoch). */
  def admitRetirement(unit: ReadUnit, claim: Claim, limits: PublicationLimits, bounds: UnitBounds): Unit = {
    val retirement = Rebuilds.retirement(unit, claim)
    admitRetirement(retirement.publications, retirement.members, limits, bounds)
  }

  /** The reservation for a root's switch that retires `older` earlier publications of its source and writes
    * `members` members of the source's cohorts: each member one document, where a rebuild's source has one and a
    * source that an owner's mass retry renewed again can have several that wait for one publication. One member
    * and no earlier publication is an ordinary root's switch with a document more, and reserves nothing. */
  def admitRetirement(older: Long, members: Long, limits: PublicationLimits, bounds: UnitBounds): Unit = {
    if (older > 0 || members > 1) {
      val rootEntries = switchEntries + members * Rebuilds.members.entries + Leftovers.collection.entries
      val tagEntries = limits.tags.toLong * (TagCounts.counts.collection.entries + TagCounts.deltas.collection.entries)
      bounds.admit(SwitchDocuments + 1L + members + 2L * limits.tags + 2L * older, rootEntries + tagEntries + older * Rebuilds.retirementEntries)
    }
  }

  /** The start, for a claim that is current: the run's staged generation that this publication continues
    * (`PublicationRules.continues`), or a new one, a root or the next version of the parent's lineage; every other
    * staged generation of the job (of its other runs, an abandoned one, the run's own over another parent or under
    * another horizon) is deleted. Answers the staged generation and how many it deleted; None for a claim that is no
    * longer current. `staged`: the job's staged generations, [[StagedDocs.OfJob]] at the most, so the unit writes
    * 194 documents at the most. */
  def start(unit: WriteUnit, standing: Standing, staged: Vector[StoredStaging], parent: Option[PublicationParent], horizon: Int, bounds: UnitBounds): Option[(StoredStaging, Int)] =
    standing.current.map { _ =>
      val claim = standing.claim
      Check(parent.isEmpty || !Rebuilds.requiresRoot(unit, claim), "stale-claim", "an explicit rebuild requires a root publication")
      val continued = staged.find(staging => staging.run == claim.runId && !staging.abandoned && PublicationRules.continues(staging.point, parent, horizon))
      val gone = staged.filterNot(continued.contains)
      val created = Option.when(continued.isEmpty) {
        val generation = UUID.randomUUID()
        StoredStaging(claim.jobId, claim.runId, generation, claim.sessionId, parent.fold(generation)(_.lineage), parent.map(_.generation), horizon, StagedPhase.Passages, 0, None, invalid = false,
          Last.none, parent.toVector.flatMap(_.cut.state.open.map(open => open.passage.id -> open.passage.ordinal)), Vector.empty, rows = false, described = false, abandoned = false, 0L)
      }
      val counter = if (gone.isEmpty) 0L else 1L
      bounds.admit(gone.size * DeletedDocuments + counter + created.size, gone.size * DeletedEntries + counter * Epochs.collection.entries + created.size.toLong * StagedDocs.collection.entries)
      gone.foreach(deleted(unit, _))
      Epochs.secure(unit, gone.size)
      created.foreach(StagedDocs.insert(unit, _))
      (continued.orElse(created).getOrElse(throw DomainError("internal", "a publication's start without a staged generation")), gone.size)
    }

  /** A part of the passages as its unit is given it: `step`, the step at which a repeat starts once the part is
    * recorded; the passages that the part closes; the spans that it makes final, each with the ordinal of its
    * passage; the passages that are open after it, each with its ordinal; and with the last part the publication's
    * counts and its cut as JSON text. */
  final case class PassagePart(step: Int, closed: Vector[ProblemPassages.Passage], spans: Vector[(Int, ProblemPassages.SpanUpdate)], open: Vector[(UUID, Int)],
    last: Option[(ProblemRows.Counts, Option[String])], opened: Vector[ProblemPassages.Passage] = Vector.empty,
    context: Vector[(Long, ProblemPassages.SourceSpan)] = Vector.empty)
  /** The record of a part of the passages: the closed passages and the final spans above the last points that a
    * recorded part added are inserted, and the staged generation moves on; with the last part the generation's
    * document is written, staged, and the phase of the pieces begins. A part is 500 rows at the most (the port's
    * part), so the unit writes 502 documents and 1 003 index entries at the most; under smaller bounds a larger part
    * is refused. */
  def passages(unit: WriteUnit, claim: Claim, staging: StoredStaging, part: PassagePart, bounds: UnitBounds): StoredStaging = {
    import scala.math.Ordering.Implicits.*
    Check(staging.phase == StagedPhase.Passages, "internal", "staged generation resume point not recorded")
    val closed = part.closed.filter(_.ordinal > staging.last.passage)
    val opened = part.opened.filter(_.ordinal > staging.last.passage)
    val spans = part.spans.filter((passage, span) => (passage, span.ordinal) > staging.last.spanPoint)
    val context = part.context.filter(_._1 > staging.last.context)
    val reached = spans.map((passage, span) => (passage, span.ordinal)).maxOption.getOrElse(staging.last.spanPoint)
    val last = staging.last.copy(passage = closed.map(_.ordinal.toLong).maxOption.getOrElse(staging.last.passage), spanMajor = reached._1, span = reached._2,
      context = context.map(_._1).maxOption.getOrElse(staging.last.context))
    val rows = staging.rows || closed.nonEmpty || spans.nonEmpty || context.nonEmpty
    val originals = scala.collection.mutable.Map.from(staging.openings.map(p => p.ordinal -> p))
    opened.foreach { p =>
      val before = originals.getOrElseUpdate(p.ordinal, PassageDocs.opening(p))
      Check(before.id == p.id, "internal", "a replay changed the identity of an open passage")
    }
    val finalPassages = closed.map { p =>
      val original = originals.remove(p.ordinal).fold(p.initialSummary) { before =>
        Check(before.id == p.id, "internal", "a closed passage differs from its opening")
        before.initial
      }
      PassageDocs.document(staging.generation, p.copy(initialSummary = original))
    }
    val openings = originals.valuesIterator.toVector.sortBy(_.ordinal)
    val described = part.last.map { (counts, cut) =>
      StoredGeneration(staging.generation, staging.source, claim.profile, if (staging.parent.isEmpty) PassageFormat.ContextAwareProblems.toString else GenerationRows.lineageFormat, staging.lineage,
        claim.runId, claim.jobId, claim.revision, counts.passages, counts.pieces, None, staging.parent, retired = false, None) -> cut
    }
    val next = part.last match {
      case None => staging.copy(step = part.step, last = last, open = part.open, rows = rows, openings = openings)
      case Some((counts, _)) =>
        Check(openings.isEmpty, "internal", "a finished publication still has an open passage")
        staging.copy(phase = StagedPhase.Pieces, step = 0, counts = Some(counts), last = last, open = Vector.empty, rows = rows, described = true, openings = Vector.empty)
    }
    if (next == staging) staging else {
      val sourceSpans = spans.size.toLong + context.size
      bounds.admit(closed.size.toLong + sourceSpans + described.size + 1L, closed.size.toLong * PassageDocs.collection.entries + sourceSpans * SpanDocs.collection.entries +
        described.size.toLong * GenerationDocs.collection.entries + StagedDocs.collection.entries)
      if (next.openings.nonEmpty && ContentRows.size(StagedDocs.document(next)) > ponygirls.mongodb.MongoStore.DocumentBytes)
        tooLarge(Beyond.CutBytes, "the open passages do not fit their staged generation's document")
      PassageDocs.collection.in(unit).insertAll(finalPassages)
      SpanDocs.collection.in(unit).insertAll(spans.map((passage, span) => SpanDocs.document(staging.generation, passage, span)) ++
        context.map((ordinal, span) => SpanDocs.contextDocument(staging.generation, ordinal, span)))
      described.foreach((generation, cut) => GenerationDocs.insert(unit, generation, cut))
      StagedDocs.advance(unit, next)
    }
  }

  /** A part of the pieces as its unit is given it: the pieces of consecutive steps, each with its step, in the
    * order of their ordinals, and `step`, the step at which a repeat starts once all of them are recorded. */
  final case class PiecePart(step: Int, pieces: Vector[(Int, ProblemRows.Piece)])
  /** The record of a part of the pieces: of the part's pieces above the last one that a recorded part added, the
    * first that the bounds of a unit admit are inserted, each with its words and its vector, and the staged
    * generation records the last of them: the point above which the next unit writes. Where the unit writes all of
    * them it records the part's step, otherwise the step of the last piece it wrote, so a repeat after any unit
    * resumes there. Answers the staged generation as the unit leaves it; a caller makes the unit again while the
    * part has pieces above the recorded one.
    *
    * '''What the unit writes.''' Three documents a piece, with the index entries of [[PieceWrite]]; a document for
    * each tag whose count the pieces change ([[TagCounts]]); and the staged generation's document. The tags are
    * counted of the pieces that the unit writes, once: of a version also the tags of the parent's pieces at their
    * ordinals, which the version's pieces take the place of, taken from the counts. Of its parent the unit reads
    * those pieces and no other, by their keys ([[Generations.tagsAt]]): a version's pieces before its parent's cut
    * and its pieces from the cut on can lie any number of ordinals apart, and what the unit reads is as large as
    * what it writes. In production a unit holds 500
    * pieces of ordinary size (the port's part) and some 58 of the largest size that the profile admits; a single
    * piece that the bounds do not admit is refused, `UnitTooLarge`, before the unit writes.
    *
    * `owner`: the owner of the claim's source. `parent`: for a version the parent's document, read in this unit,
    * with the parent's cut. `told`: the part that the unit is about to write, told once its authority is decided and
    * before its first write (`StorageUnits.refusing`). */
  def pieces(unit: WriteUnit, owner: String, staging: StoredStaging, part: PiecePart, parent: Option[(StoredGeneration, ProblemRows.Cut)], bounds: UnitBounds, told: StagedPart => Unit): StoredStaging = {
    Check(staging.phase == StagedPhase.Pieces && !staging.invalid, "internal", "staged generation resume point not recorded")
    val fresh = part.pieces.filter((_, piece) => piece.ordinal > staging.last.piece).map((step, piece) => step -> PieceWrite.of(owner, staging.source, staging.generation, piece))
    if (fresh.isEmpty) {
      told(StagedPart.Pieces(Set.empty))
      if (staging.step == part.step) staging else { bounds.admit(1L, StagedDocs.collection.entries); StagedDocs.advance(unit, staging.copy(step = part.step)) }
    } else {
      // What the unit writes of the first pieces of the part, without the changes of the tag counts.
      val own = fresh.scanLeft((1L, StagedDocs.collection.entries.toLong)) { case ((documents, entries), (_, piece)) => (documents + PieceWrite.Documents, entries + piece.indexEntries) }.tail
      val admitted = fresh.take(math.max(1, own.count((documents, entries) => documents <= bounds.documents && entries <= bounds.indexEntries)))
      val taken = parent.fold(Map.empty[Long, List[String]])((of, _) => Generations.tagsAt(unit, of, admitted.map(_._2.ordinal.toLong)))
      def changed(count: Int): Map[String, Long] = TagCounts.change(admitted.take(count).map(_._2.tags), admitted.take(count).flatMap((_, piece) => taken.get(piece.ordinal.toLong)))
      val counted = TagCounts.deltas.of(unit, staging.generation, admitted.flatMap(_._2.tags) ++ taken.values.flatten)
      def tags(count: Int): TagCounts.TagWrites = TagCounts.TagWrites(TagCounts.deltas, staging.generation, changed(count), counted)
      def fits(count: Int): Boolean = own(count - 1)._1 + tags(count).documents <= bounds.documents && own(count - 1)._2 + tags(count).indexEntries <= bounds.indexEntries
      val count = (admitted.size to 1 by -1).find(fits).getOrElse(1)
      val (written, changes) = (admitted.take(count), tags(count))
      bounds.admit(own(count - 1)._1 + changes.documents, own(count - 1)._2 + changes.indexEntries)
      told(StagedPart.Pieces(written.map(_._2.ordinal).toSet))
      PieceWrite.insert(unit, written.map(_._2))
      changes.write(unit)
      val ordinals = written.map(_._2.ordinal.toLong).toSet
      val windows = parent.toVector.flatMap((_, cut) => PublicationRules.rewriteWindows(cut).map(_._1)).filter(ordinals)
      StagedDocs.advance(unit, staging.copy(step = if (count == fresh.size) part.step else written.last._1, last = staging.last.copy(piece = written.last._2.ordinal.toLong),
        rewritten = staging.rewritten ++ windows, rows = true))
    }
  }

  /** Discarded embedding parts: `keys` of the pieces that the staged generation wrote are removed at the most, with
    * what makes them searchable, and of its changes of its lineage's tag counts, within the bounds of a unit
    * ([[Removal]]); once none is left the pieces are written again from the first step. Answers the staged
    * generation as the unit leaves it: the same while something is left to remove. */
  def rewrite(unit: WriteUnit, staging: StoredStaging, keys: Int, bounds: UnitBounds): StoredStaging = {
    val removal = new Removal(unit, keys, bounds, 1L, StagedDocs.collection.entries.toLong)
    val under = Keys.under(Keys.id(staging.generation))
    removal.pieces(under, whole = true)
    List(SearchDocs.vectors, PieceDocs.collection, TagCounts.deltas.collection).foreach(removal.rows(_, under))
    if (removal.more) staging else StagedDocs.advance(unit, staging.copy(step = 0, invalid = false, last = staging.last.copy(piece = Last.none.piece), rewritten = Vector.empty))
  }

  /** What discarded embedding parts undo of the staged generation of the run `run` of the job `job`, in the unit
    * that discards them: where its pieces are being staged, they are written again from the first step, and the
    * document's revision advances, each time (also where the pieces are invalid already: a call that removes the
    * discarded pieces meanwhile does not go on to write pieces that it formed before this). While the passages are
    * being staged no piece is, and nothing is undone; an abandoned staged generation is no run's to continue. The
    * unit writes one document and one index entry at the most. */
  def invalidate(unit: WriteUnit, job: UUID, run: UUID): Unit = StagedDocs.get(unit, job, run).filter(staging => staging.phase == StagedPhase.Pieces && !staging.abandoned)
    .foreach { staging => StagedDocs.advance(unit, staging.copy(step = 0, invalid = true)); () }

  /** The switch: what `PublicationRules.switch` says of the claim's authority, the source's published generation and
    * the publication's parent, all of the unit's state. `staged`: the run's staged generation in the unit's state;
    * `call`: the one that the call holds. The staged generation is the call's to switch to, or to abandon, only
    * while `staged` is `call` ([[held]]'s comparison): any other is as one that its run no longer owns, and nothing
    * is published. A job that a published generation of a newer revision supersedes ends so whatever is staged
    * (`superseded`: how the unit ends it, `ClaimUnits.supersedeLeased`), and its staged generation is left to the
    * sweep. A version whose parent is no longer the source's published generation is marked abandoned. A completed
    * switch is [[complete]]. Answers whether this unit published the generation.
    *
    * '''The lease at the write.''' "The claim must be current when the unit ends: a lease that ends inside it leaves
    * nothing of it" (`SessionArchive`, ''The switch is all or nothing''). The unit decides for a claim that is
    * current at its judging instant, and what it writes of the job it writes by a statement that judges the lease
    * again, by the server's clock at that statement (`JobDocs.putLeased`). The job's completion is the last
    * statement of a completed switch: where it finds the lease ended it writes nothing, and the unit is given up
    * with everything it wrote ([[Lapsed]]). A supersession is its unit's one write, and writes nothing then. Either
    * way the publication answers false, and the job, its staged generation and the source are as before the unit:
    * the job's next claim, of the same run, switches to that generation.
    *
    * After that statement the unit only changes the store's head and commits. A lease that ends between the
    * statement and the commit changes nothing: on this store no unit of another claim can commit in between, since
    * it would change the head and write the job's document, which this unit has written, and of two such units one
    * is refused `conflict-with-writer` with nothing of it left. So the judgement at the last statement holds in the
    * store's order of units, as PostgreSQL's holds from its statement to its commit under the job's row lock. */
  def switch(unit: WriteUnit, standing: Standing, staged: Option[StoredStaging], call: StoredStaging, parent: Option[PublicationParent], limits: PublicationLimits, bounds: UnitBounds,
    superseded: StoredJob => Unit, installPieces: Option[(StoredSource, StoredGeneration) => Unit] = None,
    beforeComplete: () => Unit = () => ()): Boolean = {
    val claim = standing.claim
    val current = standing.current
    val published = standing.source.flatMap(_.published)
    val own = staged.filter(staging => !staging.abandoned && staging.generation == call.generation && staging.rev == call.rev)
    PublicationRules.switch(current.nonEmpty, current.nonEmpty && published.exists(_.revision > claim.revision), published.map(_.generation), parent) match {
      case PublicationRules.Switch.Refused => false
      case PublicationRules.Switch.Superseded =>
        current.foreach((job, _) => superseded(job))
        false
      case PublicationRules.Switch.Abandoned =>
        // A later W of the same fenced claim cannot make this generation's vanished parent current again.
        // Discard only that generation; a replacement generation or a different parent's stage is untouched.
        val abandoned = if (installPieces.isEmpty) own else staged.filter(s => !s.abandoned && s.generation == call.generation && s.parent == call.parent)
        if (current.nonEmpty) abandoned.foreach { staging =>
          bounds.admit(1L, StagedDocs.collection.entries)
          if (installPieces.nonEmpty) unit.admit(1L, StagedDocs.collection.entries)
          StagedDocs.advance(unit, staging.copy(abandoned = true))
        }
        false
      case PublicationRules.Switch.Complete =>
        if (installPieces.nonEmpty && MongoPublicationPieces.ready(call) && own.isEmpty) chronicle.PiecesSwitch.race("publication stage changed after preparation")
        (for { (job, _) <- current; staging <- own; source <- standing.source } yield
          complete(unit, claim, job, source, staging, parent, limits, bounds, installPieces, beforeComplete)).nonEmpty
    }
  }

  /** A completed switch: the staged generation, every part of which is recorded (`internal` otherwise), becomes the
    * published generation of the claim's source, as version 0 of a lineage of its own or as the next version of its
    * parent's, and its job Complete.
    *
    *  1. '''What it holds.''' A root holds one open run of itself for each kind; a version what its parent holds
    *     outside its own ranges and its own rows inside them ([[Runs.next]]). The parent must be its lineage's
    *     latest version (`internal`). Beyond `PublicationLimits.runs` runs the switch is refused
    *     ([[Beyond.Runs]]).
    *  2. '''The tags.''' The staged generation's changes are folded into its lineage's counts: the count of each
    *     changed tag is the lineage's (none for a root) and the change, for a version whose pieces end below its
    *     parent's also less the tags of the parent's pieces beyond its last one, which nothing takes the place of. A
    *     count below 0 is `stored-row`. The session's generated tags are those of the parent's scope document less
    *     the tags that come to 0 and with the new ones. Beyond `PublicationLimits.tags` changed tags, or
    *     `PublicationLimits.tagBytes` of the scope document's tag arrays, the switch is refused ([[Beyond.Tags]],
    *     [[Beyond.TagBytes]]).
    *  3. '''What it leaves.''' A root that replaces a published generation of another lineage leaves that lineage
    *     ([[Leftover.Lineage]]); a version each run of pieces of its parent that its own pieces take the place of,
    *     as far as the parent has pieces ([[Leftover.Range]]).
    *
    * '''What the unit writes.''' Five documents of its own (the generation, the source, the scope document, the
    * staged generation deleted, the job); for each changed tag its count and the staged change deleted, two
    * documents, so 24 000 at production's bound of the tags; and entries for what it leaves. A rebuild can also
    * mark earlier generations retired and record their removals. All of it is decided,
    * counted and admitted under the bounds of a unit before the first write. The job is written last, and only
    * while its lease has not ended at that statement ([[switch]], ''The lease at the write''). */
  private def complete(unit: WriteUnit, claim: Claim, job: StoredJob, source: StoredSource, staging: StoredStaging, parent: Option[PublicationParent], limits: PublicationLimits,
    bounds: UnitBounds, installPieces: Option[(StoredSource, StoredGeneration) => Unit], beforeComplete: () => Unit): Unit = {
    Check(staging.phase == StagedPhase.Pieces && !staging.invalid && staging.counts.exists(_.steps <= staging.step), "internal", "a switch to a generation whose parts are not all recorded")
    val base = GenerationDocs.preparingSwitch(unit, staging.generation).getOrElse(throw DomainError("internal", "a switch without a generation"))
    val generation = GenerationDocs.generation(base)
    Check(!generation.published && generation.version.isEmpty, "internal", "a switch to a generation that is not staged")
    val version = parent.fold(0)(_.version + 1)
    val before = parent.map { of =>
      Check(GenerationDocs.latest(unit, of.lineage).exists(latest => latest.generation == of.generation && latest.version == of.version), "internal",
        "an incremental publication's parent is not its lineage's latest version")
      val (stored, exact) = GenerationDocs.forSwitch(unit, of.generation).getOrElse(throw DomainError("internal", "an incremental publication's parent is not in the store"))
      val written = staging.rewritten.toSet
      (stored, PublicationRules.ownRanges(of.cut, PublicationRules.rewriteWindows(of.cut).filter((lo, _) => written(lo)).toList), exact)
    }
    // Bind the retiring pointer in the switch's snapshot; the pointer alone does not authorize cleanup.
    val replaced = source.published.map { point =>
      val previous = before.map(_._1).orElse(GenerationDocs.get(unit, point.generation, None)).filter { stored =>
        stored.published && stored.source == source.id && stored.id == point.generation && stored.revision == point.revision && (point match {
          case PublishedGeneration.Lineage(_, _, lineage, version) => stored.lineageId.contains(lineage) && stored.version.contains(version)
          case _: PublishedGeneration.Flat => stored.flat && stored.lineageId.isEmpty
        })
      }.getOrElse(PublicationRows.broken(Sources.collection, "published"))
      point -> previous
    }
    val membership = before match {
      case None => Some(PublicationMembership.root(generation.id))
      case Some((_, own, active)) => active.map(PublicationMembership.next(_, own, generation.id, version))
    }
    val held = membership.map(_.held).getOrElse(before.fold(Runs.root(generation.id))((of, own, _) => Runs.next(of.holds, own, generation.id)))
    if (held.size > limits.runs) tooLarge(Beyond.Runs, s"a generation would hold ${held.size} runs, and one generation of this store holds at most ${limits.runs}")

    val staged = TagCounts.deltas.under(unit, generation.id, limits.tags + 1)
    def manyTags: Nothing = tooLarge(Beyond.Tags, s"a switch would change the counts of more than ${limits.tags} tags, the most that one switch of this store changes")
    if (staged.size > limits.tags) manyTags
    // The parent's pieces beyond the version's last one, which nothing takes the place of.
    val beyond = before.toVector.flatMap { (of, _, _) =>
      (generation.pieces.toLong until of.pieces.toLong by limits.maintenanceRows.toLong).flatMap(from => Generations.tags(unit, of, from, math.min(of.pieces.toLong, from + limits.maintenanceRows)).values)
    }
    val by = (staged ++ TagCounts.counted(beyond).toVector.map((tag, count) => tag -> -count)).groupMapReduce(_._1)(_._2)(_ + _).filter(_._2 != 0L)
    if (by.size > limits.tags) manyTags
    val counts = if (before.isEmpty) TagCounts.TagWrites(TagCounts.counts, staging.lineage, by, Map.empty) else TagCounts.counts.changing(unit, staging.lineage, by)
    if (counts.left.exists(_._2 < 0L)) PublicationRows.broken(TagCounts.counts.collection, TagCounts.counts.field)
    val carried = counts.left.collect { case (tag, count) if count > 0L => tag }
    val generated = parent.fold(carried.toSet) { of =>
      val scope = Published.get(unit, source.id).filter(_.generation == of.generation).getOrElse(throw DomainError("internal", "a published generation without its scope document"))
      scope.generated.toSet -- counts.left.collect { case (tag, 0L) => tag } ++ carried
    }
    val scope = Published.of(claim, generation, version, held, generated)
    val measured = Published.tagBytes(scope)
    if (measured > limits.tagBytes) tooLarge(Beyond.TagBytes, s"the tags of a published generation would measure $measured bytes, and a scope document of this store holds at most ${limits.tagBytes}")

    val left: Vector[Leftover] = before match {
      case Some((of, own, _)) =>
        val pieces = own.collectFirst { case (GenerationRows.Kind.Piece, ranges) => ranges }.getOrElse(throw DomainError("internal", "a version without its ranges of pieces"))
        Runs.superseded(of.holds.piece, pieces, of.pieces).map((origin, lo, hi) => Leftover.Range(source.id, origin, lo, lo, hi))
      case None => replaced.toVector.flatMap {
        case (PublishedGeneration.Lineage(_, _, lineage, _), _) if lineage != staging.lineage => Vector(Leftover.Lineage(source.id, lineage, 0))
        case (PublishedGeneration.Flat(id, _), previous) =>
          Option.when(previous.pieces > 0)(Leftover.Range(source.id, id, 0L, 0L, previous.pieces.toLong)).toVector
        case _ => Vector.empty
      }
    }
    val rebuilt = Rebuilds.published(unit, claim, parent.isEmpty, generation.id, replaced.map(_._2))
    val completed = job.copy(state = JobState.Complete, error = None, failureStage = None, until = None)
    val documents = SwitchDocuments + counts.documents + staged.size + left.size + rebuilt.documents
    val entries = switchEntries + counts.indexEntries + staged.size.toLong * TagCounts.deltas.collection.entries +
      left.size.toLong * Leftovers.collection.entries + rebuilt.indexEntries
    bounds.admit(documents, entries)
    installPieces.foreach { install =>
      // Besides the job's two changed queue keys, the generation replaces its staged lineage key
      // (with a null version) with that of the installed version.
      unit.admit(documents, entries + 1L + JobDocs.changeEntries(job, completed) - JobDocs.collection.entries)
      install(source, generation)
    }

    GenerationDocs.writeSwitch(unit, base, version, held, membership)
    Sources.publish(unit, source.id, Some(PublishedGeneration(generation.id, claim.revision, staging.lineage, version)))
    Published.put(unit, scope)
    counts.write(unit)
    if (staged.nonEmpty) TagCounts.deltas.collection.in(unit).deleteAll(Keys.under(Keys.id(generation.id)))
    left.foreach(Leftovers.put(unit, _))
    StagedDocs.delete(unit, staging)
    rebuilt.write(unit)
    beforeComplete()
    if (!JobDocs.putLeased(unit, job, completed)) throw new Lapsed
  }
}
