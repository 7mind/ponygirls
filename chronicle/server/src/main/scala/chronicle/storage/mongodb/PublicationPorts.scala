package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.{Check, Claim, DomainError, IndexPolicy, PassageStorage, ProblemRows, PublicationParent, PublicationRules, ReadBudget, SessionArchive, SessionReads, StagedPhase, StorageMaintenance}
import chronicle.api.{Chunk, ContentView, PassageFormat, PassageSpansResult, PassagesResult}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.mongodb.{ReadUnit, WriteUnit}
import scala.collection.mutable
import scala.concurrent.duration.FiniteDuration

/** Publications (`StorePart.Publications`): of [[SessionArchive]] the publication of a claim's revision, its parent
  * and the retirement after a switch; of [[SessionReads]] the passages and the spans of a view's generation; and the
  * store's upkeep of what publications leave ([[maintenance]]). The other members of the two ports are other
  * concerns' ([[ContentPorts]], [[FindPorts]], [[JobPorts]]); the page of a view's chunks is content's, over
  * [[PublicationPorts.forView]] and [[PublicationPorts.chunkPage]].
  *
  * A publication is units of work ([[Publication]]): its start, the parts of its passages and of its pieces that the
  * run has not recorded yet, and its switch, each a unit of its own under the name of [[Units]] that a case can
  * stand around. The unit that records a part tells the storage the part before it writes anything of it
  * ([[StorageUnits.refusing]]). A publication has no last phase on this store: a piece is written with what makes it
  * searchable, and a search finds it once a published generation holds it.
  *
  * The rest of the storage names three things of the concern: this trait, [[PublicationPorts.collections]] and
  * [[PublicationLimits]]. */
private[mongodb] trait PublicationPorts extends SessionArchive with SessionReads with StorageUnits with ClaimUnits {
  /** What the units of the upkeep and of a retirement do ([[Retiring]]). */
  private[mongodb] lazy val retiring: Retiring = new Retiring(this)
  private lazy val partRetiring = new PartRetiring(this)
  /** One bounded step of the removal of what ended jobs kept for their windows, and whether anything is left after
    * it: the jobs' concern (`CheckpointPorts.clearEnded`), which the upkeep calls. */
  private[mongodb] def clearEnded(): Boolean
  private[mongodb] def purgedSources: PurgedSources
  private[mongodb] def joinedPublication: Option[(MongoPiecesPreparation, MongoPiecesSwitch)] = None
  protected def indexUpkeep: IO[Unit]
  /** [[StorageMaintenance]] on this store. */
  lazy val maintenance: StorageMaintenance =
    new MongoMaintenance(retiring, partRetiring, purgedSources, () => clearEnded(), new UploadSweep(this), indexUpkeep)

  /** The start, the parts of the passages and of the pieces that the run has not recorded yet, and the switch: each
    * a unit of its own, the rows of a part written by the unit that records it ([[Publication]]). A failure of the
    * store inside a part leaves the parts before it recorded: the publication made again, by this claim or by a
    * later one of the job's run, continues after them. */
  def publishProblems(claim: Claim, rows: ProblemRows): Boolean = try {
    // A recorded part is progress of the claim's attempt, which this storage handed out with the claim: a claim that
    // carries another attempt was not made here, and is refused before any unit (`internal`).
    val attempt = MongoAttempt.of(claim)
    start(claim, rows.parent) match {
      case None => false
      case Some((staging, deleted)) =>
        // What the start deleted of the job's earlier staged generations: their rows, in bounded units.
        if (deleted > 0) retiring.left(claim.sessionId, Retiring.staged)
        val written = if (staging.phase == StagedPhase.Passages) writePassages(claim, attempt, staging, rows) else staging
        val counts = written.counts.getOrElse(throw DomainError("internal", "staged generation without its counts"))
        val valid = if (written.invalid) rewritePieces(claim, written) else written
        // Where a read of the parent stopped the parts (Publication.Replaced), `whole` is the staged generation as
        // the last recorded part left it, and the switch decides as for any publication. It cannot publish such a
        // one: a generation is published once, so the source's pointer never returns to the parent and the rule
        // answers abandoned, superseded or refused; and the step of the pieces is below the publication's steps,
        // which a completed switch refuses before it writes.
        val whole = if (valid.step < counts.steps) writePieces(claim, attempt, valid, counts, rows) else valid
        joinedPublication match {
          case Some((prepare, switch)) =>
            val prepared = Option.when(MongoPublicationPieces.ready(whole))(prepare.prepare(claim, whole)).flatten
            switch(claim, whole, rows.parent, prepared)((unit, job) => { supersedeLeased(unit, job, job); () })
          case None => unit(Units.PublishSwitch) { unit =>
            Publication.switch(unit, standing(unit, claim), StagedDocs.get(unit, claim.jobId, claim.runId), whole, rows.parent, limits.publications, limits.unit,
              job => { supersedeLeased(unit, job, job); () })
          }
        }
    }
  } catch { case _: Publication.Stale | _: Publication.Lapsed => false }

  private def start(claim: Claim, parent: Option[PublicationParent]): Option[(StoredStaging, Int)] = unit(Units.PublishStart) { unit =>
    val found = standing(unit, claim)
    if (found.current.nonEmpty) {
      Check(executable.resolve(claim.profile).policy == IndexPolicy.ContextAwareProblemsV1, "invalid", "publication payload does not match profile policy")
      if (parent.isEmpty) Publication.admitRetirement(unit, claim, limits.publications, limits.unit)
    }
    val staged = StagedDocs.ofJob(unit, claim.jobId)
    Check(staged.size <= StagedDocs.OfJob, "internal", "a job with more staged generations than a start reads")
    Publication.start(unit, found, staged, parent, deployment.indexing.metadataHorizonWindows, limits.unit)
  }

  /** A unit of the call that holds the staged generation as `call`: the claim's authority and the run's staged
    * generation in its state, which must be that document ([[Publication.held]]), then `write`. What it answers is
    * the staged generation as the unit leaves it: the one that the call holds from then on. */
  private def part(claim: Claim, call: StoredStaging, name: String)(write: (WriteUnit, StoredStaging) => StoredStaging): StoredStaging = unit(name) { unit =>
    write(unit, Publication.held(standing(unit, claim), StagedDocs.get(unit, claim.jobId, claim.runId), call))
  }
  /** A read of a part's rows: a unit that only reads, under what a part is written under. `work` is given the
    * source's published generation of the read's own state (the claim's authority reads the source with it). */
  private def reads[A](claim: Claim, generation: UUID)(work: (ReadUnit, Option[PublishedGeneration]) => A): A = reading { unit =>
    val found = standing(unit, claim)
    Publication.owned(found, StagedDocs.get(unit, claim.jobId, claim.runId), generation)
    work(unit, found.source.flatMap(_.published))
  }

  private def writePassages(claim: Claim, attempt: MongoAttempt, start: StoredStaging, rows: ProblemRows): StoredStaging = {
    var current = start
    // Open passages, and closures in the step at hand, can supply spans' ordinals without another lookup.
    val known = mutable.Map.from(start.open)
    val closedAt = mutable.Map.empty[UUID, Int]
    // The ordinal of each span's passage, found when the span is given and kept until its part is recorded: a part
    // is recorded in a later step than the one that closed the passages of its first spans.
    val placed = mutable.Map.empty[(UUID, Long), Int]
    def record(batch: Vector[ProblemRows.Passages], step: Int, last: Option[(ProblemRows.Counts, Option[ProblemRows.Cut])]): Unit = {
      val open = known.iterator.filterNot((id, _) => closedAt.contains(id)).toVector.sortBy(_._2)
      val told = StagedPart.Passages(batch.flatMap(row => (row.opened ++ row.closed).map(_.ordinal)).toSet)
      val cut = last.map((counts, cut) => counts -> cut.map(ProblemRows.Cut.json(_).noSpaces))
      cut.flatMap(_._2).map(_.getBytes(UTF_8).length.toLong).filter(_ > limits.publications.cutBytes).foreach(bytes =>
        Publication.tooLarge(Publication.Beyond.CutBytes, s"the cut of a generation would measure $bytes bytes, and a generation of this store holds at most ${limits.publications.cutBytes}"))
      current = part(claim, current, Units.PublishPassages) { (unit, staging) =>
        refusing(told)
        val closed = batch.flatMap(_.closed)
        val ordinals = mutable.Map.from(closed.iterator.map(p => p.id -> p.ordinal))
        val spans = batch.flatMap(_.spans).map { span =>
          val ordinal = placed.remove((span.passageId, span.ordinal)).getOrElse(ordinals.getOrElseUpdate(span.passageId,
            Generations.stagedPassageOrdinal(unit, staging.generation, span.passageId)
              .getOrElse(throw DomainError("internal", "a publication's span without its passage"))))
          ordinal -> span
        }
        Publication.passages(unit, claim, staging, Publication.PassagePart(step, closed, spans, open, cut, batch.flatMap(_.opened), batch.flatMap(_.context)), limits.unit)
      }
      attempt.advance()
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
        known.get(span.passageId).foreach(ordinal => placed((span.passageId, span.ordinal)) = ordinal)
        batches.add(step, ProblemRows.Passages(Vector.empty, Vector.empty, Vector(span), Vector.empty))
      }
      value.context.foreach(span => batches.add(step, ProblemRows.Passages(Vector.empty, Vector.empty, Vector.empty, Vector(span))))
    }
    record(batches.drain(), 0, Some((replayed.counts, replayed.cut)))
    current
  }

  /** Discarded embedding parts: the pieces that the staged generation wrote are removed, a bounded number a unit,
    * and the pieces are then written again from the first step. */
  private def rewritePieces(claim: Claim, start: StoredStaging): StoredStaging = {
    var current = start
    while (current.invalid) current = part(claim, current, Units.PublishRewrite)((unit, staging) => Publication.rewrite(unit, staging, limits.publications.maintenanceRows, limits.unit))
    current
  }

  /** The parts of the pieces from the step of `start` on; the staged generation as the last of them leaves it. */
  private def writePieces(claim: Claim, attempt: MongoAttempt, start: StoredStaging, counts: ProblemRows.Counts, rows: ProblemRows): StoredStaging = {
    var current = start
    val dimensions = executable.resolve(claim.profile).embedding.dimensions
    def parentOf(unit: ReadUnit, parent: PublicationParent): StoredGeneration =
      GenerationDocs.get(unit, parent.generation, None).filter(found => found.source == claim.sessionId && found.lineage == parent.lineage && found.version.contains(parent.version))
        .getOrElse(throw DomainError("internal", "a publication's parent is not the version of its lineage that the publication names"))
    val stored = new ProblemRows.Stored {
      private var finals = (0, Vector.empty[ProblemRows.Final])
      // A passage's pieces are consecutive: one batch of final passages read at a time.
      def passage(ordinal: Int): ProblemRows.Final = {
        if (ordinal < finals._1 || ordinal >= finals._1 + finals._2.size)
          finals = (ordinal, reads(claim, start.generation)((unit, _) => Generations.finals(unit, start.generation, ordinal, PassageStorage.rowsPerBatch)))
        finals._2.lift(ordinal - finals._1).getOrElse(throw DomainError("internal", "staged passage missing"))
      }
      private def parent: PublicationParent = rows.parent.getOrElse(throw DomainError("internal", "a root publication has no parent's pieces"))
      /** The parent, which must hold its rows as its lineage's latest version (`stale-claim` otherwise, the port's
        * sentence) and as the source's published generation `published`, of the same state: where it is not, the
        * parts stop and the switch decides ([[Publication.Replaced]]). */
      private def held(unit: ReadUnit, published: Option[PublishedGeneration]): StoredGeneration = {
        Check(GenerationDocs.latest(unit, parent.lineage).exists(version => version.generation == parent.generation && version.version == parent.version), "stale-claim",
          "the parent is no longer its lineage's latest version")
        if (!published.exists(_.generation == parent.generation)) throw new Publication.Replaced
        parentOf(unit, parent)
      }
      def carried(ordinals: Vector[Long]): Vector[ProblemRows.Final] = if (ordinals.isEmpty) Vector.empty else reads(claim, start.generation) { (unit, published) =>
        val found = Generations.carried(unit, held(unit, published), ordinals)
        ordinals.map(ordinal => found.get(ordinal).map(chunk => ProblemRows.Final(chunk.summary, chunk.tags)).getOrElse(throw DomainError("internal", "the parent's piece is not its member")))
      }
      def members(from: Long, until: Long): Vector[ProblemRows.Piece] = reads(claim, start.generation)((unit, published) => Generations.members(unit, held(unit, published), from, until))
    }
    def record(batch: Vector[(Int, ProblemRows.Piece)], step: Int): Unit = {
      Check(batch.forall(_._2.vector.exists(_.size == dimensions)), "invalid", "publication embedding")
      // A unit writes as many of the part's pieces as its bounds admit, and the next goes on above them.
      var recorded = false
      while (!recorded) {
        current = part(claim, current, Units.PublishPieces) { (unit, staging) =>
          Publication.pieces(unit, claim.owner, staging, Publication.PiecePart(step, batch), rows.parent.map(parent => parentOf(unit, parent) -> parent.cut), limits.unit, refusing)
        }
        attempt.advance()
        recorded = batch.forall(_._2.ordinal <= current.last.piece)
      }
    }
    val batches = new PublicationRules.Batches[(Int, ProblemRows.Piece)]((_, piece) => PublicationRules.pieceBytes(piece), (batch, step) => record(batch, step))
    // A read of the parent that finds it replaced ends the parts here: what was recorded stays recorded for the
    // staged generation, the part in hand is not recorded, and the switch decides what becomes of both.
    try {
      rows.pieces(start.step, stored) { (step, pieces) => pieces.foreach(piece => batches.add(step, step -> piece)) }
      record(batches.drain(), counts.steps)
    } catch { case _: Publication.Replaced => () }
    current
  }

  /** A read of one unit: the source and what it has published, the published generation's document, the extents of
    * that generation's revision and of the claim's, and the generation's cut. Some when the port's conditions hold:
    * the published generation is a version of a lineage with a cut under the configured horizon, of the claim's
    * profile, not retired and in a current format; its revision is not above the claim's, both are revisions of one
    * epoch and the claim's holds at least its messages. Rebuild runs and publications fulfilling a rebuild's pending
    * retirement must start a root. */
  def publicationParent(claim: Claim): Option[PublicationParent] = if (!deployment.indexing.incrementalPublication) None else reading { unit =>
    for {
      source <- Sources.get(unit, claim.sessionId) if !source.tombstone && !Rebuilds.requiresRoot(unit, claim)
      published <- source.published.collect { case point: PublishedGeneration.Lineage => point }
      generation <- GenerationDocs.get(unit, published.id, None)
      version <- generation.version if generation.source == claim.sessionId && generation.published && version == published.lineageVersion && generation.lineageId.contains(published.lineageId)
      if generation.profile == claim.profile && !generation.retired && generation.current && generation.revision == published.contentRevision && generation.revision <= claim.revision
      extents = Content.extents(unit, source.id, List(generation.revision, claim.revision).distinct)
      of <- extents.get(generation.revision)
      claimed <- extents.get(claim.revision)
      if claimed.continues(of)
      cut <- GenerationDocs.cut(unit, generation.id)
      restored = GenerationDocs.restored(cut, claim.sessionId, claim.runId)
      if restored.horizon == deployment.indexing.metadataHorizonWindows
    } yield PublicationParent(generation.id, generation.lineage, version, restored)
  }

  /** What the switches of the claim's source left without a reader, in bounded units ([[Retiring]]): the search
    * entries and the tag counts of the lineages that a root's switch replaced, and the search entries of the pieces
    * that a version put pieces of its own in the place of. It may fail at any unit and be repeated; the maintenance
    * completes what it leaves. Accepted embedding parts are retired separately and only for this claim's ended run. */
  def retire(claim: Claim): Unit = {
    retiring.left(claim.sessionId, Retiring.switched)
    partRetiring.claim(claim)
  }

  /** A page of the passages of the view's generation, by their ordinals, with the count of the generation's
    * passages; a view without a generation has none. The frame of a session read ([[Reads]]): who may read, the
    * view, the view's revision, and the port's last step for a read that can return indexed content. It takes no
    * budget (`PassageReader`): nothing is charged, and its statements, each of which is given the read's bound
    * ([[PublicationPorts.unbudgeted]]), run under the store's bound of a statement. */
  def passages(reader: String, id: UUID, offset: Int, limit: Int, selector: Option[ContentView]): PassagesResult = {
    Check.contentPage(offset, limit)
    val within = PublicationPorts.unbudgeted(this)
    Reads.answered(this, selector.forall(_.generationId.nonEmpty), within) { unit =>
      val (_, selected, generation, _) = Reads.paged(unit, ownerIndexing(unit, _, within), reader, id, selector, ReadBudget.unrestricted, within)
      generation.fold(PassagesResult(selected, PassageFormat.Unindexed, Nil, 0L, offset)) { held =>
        PassagesResult(selected, PassageFormat.ContextAwareProblems, Generations.passages(unit, held, offset, limit, within).toList, held.passages.toLong, offset)
      }
    }
  }
  /** A page of the spans of the passage of the id `passageId` that the view's generation holds, by their ordinals,
    * with the count of the passage's spans: `invalid` for a view without a generation, `not-found`, "passage not
    * found", for an id that names no passage of the generation. As [[passages]], it takes no budget. */
  def passageSpans(reader: String, id: UUID, passageId: UUID, offset: Int, limit: Int, selector: Option[ContentView]): PassageSpansResult = {
    Check.contentPage(offset, limit)
    val within = PublicationPorts.unbudgeted(this)
    Reads.answered(this, selector.forall(_.generationId.nonEmpty), within) { unit =>
      val (_, selected, generation, _) = Reads.paged(unit, ownerIndexing(unit, _, within), reader, id, selector, ReadBudget.unrestricted, within)
      val held = generation.getOrElse(throw DomainError("invalid", "passage spans require an indexed content view"))
      val passage = Generations.passage(unit, held, passageId, within).getOrElse(throw DomainError("not-found", "passage not found"))
      PassageSpansResult(selected, passageId, Generations.spans(unit, held, passage, offset, limit, within).toList, passage.spanCount, offset)
    }
  }
}
private[mongodb] object PublicationPorts {
  /** The collections of the concern, which a start makes with their indexes ([[Catalogue]]): the staged generations
    * and the generations; the passages, the spans and the pieces that generations wrote; the tags' counts; what is
    * left to remove; and what a search reads of what is published, the words and the vectors of the pieces and the
    * scope documents of the sources. */
  val collections: Vector[Collection] = Vector(StagedDocs.collection, GenerationDocs.collection, PassageDocs.collection, SpanDocs.collection, PieceDocs.collection,
    TagCounts.deltas.collection, TagCounts.counts.collection, Leftovers.collection, SearchDocs.words, SearchDocs.vectors, Published.collection)
  /** The published generation `generation` of the source `source` as a view of the revision `revision` names it, in
    * the unit's state. It refuses, in the port's order (`SessionReads`, ''Views''): `not-found`, "content view not
    * found", a generation that is not a published generation of this source and this revision (one still staged is
    * none); `indexed-view-retired` one that an explicit rebuild retired; `unavailable` one that is not in a current
    * passage format. That the owner's indexing is on is the caller's to require afterwards. One statement, the
    * generation's document by its id: `within` is its time bound, the bound of the statements of the read that asks
    * (`Reads.bound`). */
  def forView(unit: ReadUnit, source: UUID, generation: UUID, revision: Int, within: Option[FiniteDuration]): ViewedGeneration = Generations.forView(unit, source, generation, revision, within)
  /** The bound of the statements of a read of this concern that takes no budget (`PassageReader`): the bound of an
    * unrestricted read, which has none of its own (`ReadBudget`, ''The deadline class''). */
  def unbudgeted(storage: StorageUnits): Option[FiniteDuration] = Reads.bound(storage, ReadBudget.unrestricted)
  /** The page of the chunks of `generation` at the ordinals from `offset`, at most `limit` and no further than its
    * chunks: what the page charges a read (the stored costs of its chunks and the derived `{"count"}`), the count of
    * the generation's chunks, and the fetch of the page, which a read runs once it has charged. `bound` is the time
    * bound of each statement of a read under a budget; without one the read is charged nothing, and the costs are not
    * asked for. A page that does not hold exactly its ordinals is `projection`. */
  def chunkPage(unit: ReadUnit, generation: ViewedGeneration, offset: Int, limit: Int, bound: Option[FiniteDuration]): (Long, Int, () => List[Chunk]) =
    Generations.chunkPage(unit, generation, offset, limit, bound)
}

/** A published generation as a view of its source's session names it ([[PublicationPorts.forView]]): what a read of
  * the session holds of it between the choice of its view and the pages of the view's rows. */
private[mongodb] trait ViewedGeneration {
  def id: UUID
  /** Its counts of passages and of pieces: of everything that it holds. */
  def passages: Int
  def pieces: Int
  /** What it holds ([[Held]]): the runs by which a page of its rows is read. */
  def holds: Held
}

/** The bounds that the units of publications and of the upkeep of what they leave keep ([[Limits.publications]]),
  * given to the storage's constructor so that a suite can make them small. A publication beyond `runs`, `tags`,
  * `tagBytes` or `cutBytes` is refused, a storage failure of the class `UnitTooLarge`, before the unit that would
  * write beyond it, each time it is made: such a generation is never published.
  *
  * @param maintenanceRows the most keys that one unit of a removal takes: of the rows of a deleted staged generation,
  *                        of the search entries of a replaced lineage or of superseded pieces, of the pieces of
  *                        discarded embedding parts. Production: 500, as a part of a publication holds. The search
  *                        entries of 500 pieces were deleted in 0.2 s, of 2 000 in 0.8 s; a unit also takes no more
  *                        than the bounds of every unit admit ([[UnitBounds]])
  * @param runs the most runs that a generation holds over its kinds of rows ([[Held]]). Production: 16 384, as the
  *             storage on ClickHouse bounds a lineage's segments: at some 250 bytes a run a generation's document
  *             stays under a third of what a document may hold
  * @param tags the most tags whose counts one switch changes. Production: 12 000. A changed tag is two documents of
  *             the switch's unit, its change deleted and its count written, so 12 000 tags are 24 000 of the 25 000
  *             documents that a unit may write, and the rest holds the switch's own documents and what it leaves to
  *             remove. Measured at the bound, on the suites' server at a load of 45 (`MongoPublicationCostsTest`): a
  *             root's switch is one unit of 24 005 documents and took 0.41 s; a version's, which removes 6 000
  *             counts and inserts 6 000, is one of 24 006 documents and took 0.49 s
  * @param tagBytes the most bytes that the tag arrays of a scope document measure together ([[Published.tagBytes]]).
  *                 Production: 8 MiB, half of what a document may hold
  * @param cutBytes the most bytes of a generation's cut as its JSON text. Production: 4 MiB, a quarter of what a
  *                 document may hold */
final case class PublicationLimits(maintenanceRows: Int, runs: Int, tags: Int, tagBytes: Long, cutBytes: Long) {
  require(maintenanceRows >= 1, "a unit of a removal takes at least one key")
  require(runs >= PublicationLimits.RootRuns, "a root holds a run of each kind")
  require(tags >= 0 && tagBytes >= 0 && cutBytes >= 0, "a bound of a publication is not negative")
}
object PublicationLimits {
  /** The runs that a root holds: one of each kind of row. */
  private val RootRuns = Points.kinds.size
  val production: PublicationLimits = PublicationLimits(maintenanceRows = 500, runs = 16384, tags = 12000, tagBytes = 8L * 1024 * 1024, cutBytes = 4L * 1024 * 1024)
}
