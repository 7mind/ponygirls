package chronicle.storage.clickhouse

import chronicle.{AnnotationAttempts, AnnotationPartial, AnnotationPartials, AnnotationReservation, Check, CheckpointInputMismatch, CheckpointKey, Claim, DomainError, IndexCheckpoints,
  IndexingStage, PartialLoad, PrefixClaims, PrefixLease, PublishedContent, PublishedDecisions, StorageFailure, StorageFailureClass, StoredPartial, WindowDecision, WindowWork}
import io.circe.Json
import java.util.UUID
import ponygirls.clickhouse.{KeyRange, ReadView, Row, Stage, WriteView}

/** The accepted work of a claimed job's run and the ledger of its annotation calls (`IndexCheckpoints`), as units over
  * the rows of [[ChronicleKinds.Ckpt]], [[ChronicleKinds.CkHash]], [[ChronicleKinds.CkRef]], [[ChronicleKinds.Att]] and
  * [[ChronicleKinds.Partial]]. Each function is the work of one unit, after the claim's authority was read with the
  * rows it names ([[Authority]]): it decides on the rows of the unit's state and puts what the operation writes, so
  * that the claim's standing, the ledger's density and the immutability of accepted work are one serial step with
  * the write (I6). The rules are those of `AnnotationAttempts`, `AnnotationPartials` and `IndexCheckpoints` on
  * PostgreSQL, in their order; their refusals are the same `DomainError`s.
  *
  * '''What each kind's unit reads''' (the design's M7), beside the claim's authority:
  *  - `ch.att`: the window's rows of the run's budget epoch, one range. An authorization is the row after the last, so
  *    the numbers are dense and nothing is reserved twice; an answer's record is compared with the row it changes.
  *  - `ch.partial`: the window's row of the run's budget epoch, by its key; an acceptance, which removes the rows of
  *    the window of every run and budget epoch of the job, the job's rows, one range.
  *  - `ch.ckpt`: the row at the key's coordinates and the reference there (`ch.ckref`): accepted work is put if
  *    absent and compared if present, and never beside a reference.
  *  - `ch.ckhash`: nothing: its row is put and deleted with the checkpoint it names, by the unit that read that
  *    checkpoint's coordinates.
  *  - `ch.ckref`: the row at its coordinates and the checkpoint there, and the rows of `ch.ckhash` under the key's
  *    content hash, a bounded prefix walk: a reference is put only where the run has neither. */
private[clickhouse] object Ledger {
  import ChronicleKinds.*
  private def internal(detail: String): Nothing = throw DomainError("internal", detail)
  /** The rows of a window's ledger as the unit read them, checked as `AnnotationAttempts.ledger` checks them: dense
    * from 1, within the reservation limit and, without continuations, all for the key's input. With continuations a
    * ledger reserved for another input is the job's terminal `annotation-input-changed`. */
  def rows(found: Vector[Row], key: CheckpointKey, continuations: Boolean): Vector[StoredAttempt] = {
    val previous = found.map(AttRow.value)
    val inputs = previous.forall(_.input == key.inputHash)
    Check(previous.size <= AnnotationAttempts.reservationLimit && previous.map(_.attempt) == (1 to previous.size).toVector && (continuations || inputs), "internal",
      "annotation attempt input identity mismatch")
    if (!inputs) throw DomainError(AnnotationAttempts.inputChangedCode, "annotation window input changed")
    val rejected = previous.flatMap(_.reason)
    rejected.foreach(AnnotationAttempts.validateReason)
    Check(rejected.size <= AnnotationAttempts.rejectionLimit, "internal", "invalid annotation rejection count")
    previous
  }
  private def exhaustion(previous: Vector[StoredAttempt]): Option[(String, Int)] = {
    val rejected = previous.flatMap(_.reason)
    if (rejected.size == AnnotationAttempts.rejectionLimit) Some((rejected.last, previous.size))
    else if (previous.size >= AnnotationAttempts.reservationLimit) Some((AnnotationAttempts.callLimitReason, previous.size))
    else None
  }
  /** `reserveAnnotation`: the window's next authorization, or its exhaustion. With continuations and a request for
    * the whole window (`prefix` false), a reservation ends the window's earlier chain: its marker, if the window has
    * a row, names no chain from then on. `window`: the window's row of [[ChronicleKinds.Partial]] in the unit's state. */
  def reserve(view: WriteView, claim: Claim, job: StoredJob, key: CheckpointKey, found: Vector[Row], window: Option[Row], continuations: Boolean, prefix: Boolean): AnnotationReservation = {
    AnnotationAttempts.validate(key)
    val previous = rows(found, key, continuations)
    exhaustion(previous) match {
      case Some((reason, attempts)) => AnnotationReservation.Exhausted(reason, attempts)
      case None =>
        val attempt = previous.size + 1
        view.put(AttRow.row(StoredAttempt(claim.jobId, claim.runId, job.retryEpoch, key.window, attempt, key.inputHash, claim.fence, None, None, None, None)))
        if (continuations && !prefix) window.map(PartialRow.value).filter(_.active.nonEmpty).foreach(row => view.put(PartialRow.row(row.copy(active = None))))
        AnnotationReservation.Reserved(attempt)
    }
  }
  /** The row of the reservation `attempt` as the unit read it, for the record of its answer: reserved for the key's
    * input under the claim's fence, or `mismatch`. */
  private def reserved(claim: Claim, key: CheckpointKey, found: Vector[Row], attempt: Int, mismatch: String): (Vector[StoredAttempt], StoredAttempt) = {
    val previous = found.map(AttRow.value)
    val stored = previous.find(_.attempt == attempt).filter(row => row.input == key.inputHash && row.fence == claim.fence).getOrElse(internal(mismatch))
    previous -> stored
  }
  /** The window's rows with a reason, once `changed` is written in the place of its row. */
  private def rejected(previous: Vector[StoredAttempt], changed: StoredAttempt): Int = {
    val count = previous.count(row => (if (row.attempt == changed.attempt) changed else row).reason.nonEmpty)
    Check(count <= AnnotationAttempts.rejectionLimit, "internal", "invalid annotation rejection count")
    count
  }
  /** `rejectAnnotation`: the reservation's answer recorded as rejected for `reason`, once, repeatable with the same
    * reason; the window's rejections. */
  def reject(view: WriteView, claim: Claim, key: CheckpointKey, found: Vector[Row], attempt: Int, reason: String): Int = {
    AnnotationAttempts.validate(key); AnnotationAttempts.validateReason(reason)
    Check(attempt >= 1 && attempt <= AnnotationAttempts.reservationLimit, "internal", "invalid annotation reservation")
    val mismatch = "annotation rejection reservation mismatch"
    val (previous, stored) = reserved(claim, key, found, attempt, mismatch)
    if (!stored.reason.forall(_ == reason)) internal(mismatch)
    val changed = stored.copy(reason = Some(reason))
    if (changed != stored) view.put(AttRow.row(changed))
    rejected(previous, changed)
  }
  /** `continueAnnotation`: the reservation's answer recorded as kept, and the window's kept parts stored as the next
    * state of its chain, their value under `kept`, the stage this unit records (and how many rows it holds); the
    * window's rows with a reason. The first row a job keeps under [[ChronicleKinds.Partial]] marks the job
    * ([[StoredJob.kept]]), which is then written too. */
  def continue(view: WriteView, claim: Claim, job: StoredJob, key: CheckpointKey, found: Vector[Row], window: Option[Row], attempt: Int, partial: AnnotationPartial,
    kept: => (String, Int)): Int = {
    AnnotationAttempts.validate(key)
    Check(attempt >= 1 && attempt <= AnnotationAttempts.reservationLimit, "internal", "invalid annotation reservation")
    val mismatch = "annotation continuation reservation mismatch"
    val (previous, stored) = reserved(claim, key, found, attempt, mismatch)
    val changed = stored.copy(reason = Some(AnnotationAttempts.continuedReason), kept = Some(partial.keptHash), chain = Some(partial.chain))
    if (!(stored.reason.isEmpty || stored == changed)) internal(mismatch)
    val content = key.contentHash.getOrElse(internal("annotation partial requires a content hash"))
    val before = window.map(PartialRow.value)
    Check(before.flatMap(_.partial).forall(held => held.covered < partial.covered && held.continuations == partial.continuations - 1), "internal",
      "annotation partial does not extend its chain")
    if (changed != stored) view.put(AttRow.row(changed))
    val (stage, rows) = kept
    view.put(PartialRow.row(StoredWindow(claim.jobId, claim.runId, job.retryEpoch, key.window, Some(KeptPartial(claim.profile, content, key.inputHash, attempt, partial.windowFragments,
      partial.covered, partial.continuations, partial.stops, partial.chain, AnnotationPartials.format, partial.keptHash, stage, rows)), Some(partial.chain))))
    if (!job.kept) JobRows.put(view, job.copy(kept = true))
    rejected(previous, changed)
  }
  /** `acceptAnnotation`'s record in the ledger: the reservation accepted after `continuations` kept answers, once,
    * repeatable with the same number. */
  def accept(view: WriteView, claim: Claim, key: CheckpointKey, found: Vector[Row], attempt: Int, continuations: Int): Unit = {
    AnnotationAttempts.validate(key)
    Check(attempt >= 1 && attempt <= AnnotationAttempts.reservationLimit && continuations >= 0 && continuations <= AnnotationAttempts.continuationLimit, "internal",
      "invalid annotation acceptance")
    val mismatch = "annotation acceptance reservation mismatch"
    val (_, stored) = reserved(claim, key, found, attempt, mismatch)
    if (!(stored.reason.isEmpty && stored.accepted.forall(_ == continuations))) internal(mismatch)
    if (!stored.accepted.contains(continuations)) view.put(AttRow.row(stored.copy(accepted = Some(continuations))))
  }
  /** The window accepted: the rows of the window of every run and budget epoch of the job go
    * (`AnnotationPartials.accepted`). `rows`: the first page of the job's rows of [[ChronicleKinds.Partial]]. */
  def accepted(view: WriteView, job: UUID, window: Int, rows: Vector[Row]): Unit =
    Partials.rest(view, job, rows).filter(row => PartialRow.value(row).window == window).foreach(row => view.delete(Partial.name, row.key))
  /** `discardPartial`: the window's partial answer removed and its chain marker cleared; the window's row stays
    * while it has one. */
  def discard(view: WriteView, key: CheckpointKey, window: Option[Row]): Unit = {
    AnnotationAttempts.validate(key)
    window.map(PartialRow.value).filter(row => row.partial.nonEmpty || row.active.nonEmpty).foreach(row => view.put(PartialRow.row(row.copy(partial = None, active = None))))
  }
  /** `loadPartial`, once the claim is current: the ledger's exhaustion, else the window's partial with what validates
    * it, else none. `prefix`: refuses a claim that may not read the window's kept parts (its revision is no longer the
    * head), asked only where a partial is found. `kept`: reads the staged kept parts of a partial. */
  def load(key: CheckpointKey, found: Vector[Row], window: Option[Row], prefix: () => Unit, kept: KeptPartial => String): PartialLoad = {
    AnnotationAttempts.validate(key)
    val previous = rows(found, key, continuations = true)
    exhaustion(previous) match {
      case Some((reason, attempts)) => PartialLoad.Exhausted(reason, attempts)
      case None => window.map(PartialRow.value).flatMap(row => row.partial.map(row -> _)) match {
        case None => PartialLoad.Missing(previous.count(_.reason.nonEmpty))
        case Some((row, partial)) =>
          prefix()
          PartialLoad.Found(StoredPartial(Some(partial.format), Some(partial.profile), Some(partial.content), Some(partial.input), Some(partial.attempt.toString),
            Some(partial.windowFragments.toString), Some(partial.covered.toString), Some(partial.continuations.toString), Some(partial.stops.mkString("{", ",", "}")),
            Some(partial.chain.toString), Some(kept(partial)), Some(partial.keptHash)), previous.map(_.ledger), row.active)
      }
    }
  }
}

/** A run's accepted work (`IndexCheckpoints.checkpoint`, `windowWork`, `discardCheckpoints`). */
private[clickhouse] object Checkpoints {
  import ChronicleKinds.*
  /** The value of a checkpoint, read from its stage and held to the hash it was accepted with. */
  def verified(view: ReadView, owner: String, source: UUID, checkpoint: StoredCheckpoint): Json = {
    val text = try Work.value(view, Ckpt, owner, source, checkpoint.value, checkpoint.rows) catch {
      case StorageFailure(StorageFailureClass.Fault, Some("stored-row"), _) => throw DomainError("internal", "missing or invalid checkpoint payload")
    }
    verified(checkpoint, text)
  }
  def verified(checkpoint: StoredCheckpoint, text: String): Json = {
    val value = io.circe.parser.parse(text).getOrElse(throw DomainError("internal", "invalid checkpoint payload"))
    Check(checkpoint.output == IndexCheckpoints.hash(value), "internal", "corrupt checkpoint output")
    value
  }
  /** The run's own checkpoint at the key's coordinates, for the key's input (`IndexCheckpoints.read`, its first half):
    * accepted work for another input there is a mismatch of the checkpoint's identity. */
  def own(row: Option[Row], key: CheckpointKey): Option[StoredCheckpoint] = row.map(decode).map { stored =>
    if (stored.input != key.inputHash) throw new CheckpointInputMismatch
    stored
  }
  /** The run's reference at the key's coordinates, for the key's input (`IndexCheckpoints.referenced`). */
  def reference(row: Option[Row], key: CheckpointKey): Option[StoredReference] = row.map(row => checkpointRow(CkRefRow.value(row))).map { stored =>
    if (stored.input != key.inputHash) throw new CheckpointInputMismatch
    stored
  }
  private def checkpointRow[A](read: => A): A = try read catch {
    case StorageFailure(StorageFailureClass.Fault, Some("stored-row"), _) => throw DomainError("internal", "invalid stored checkpoint row")
  }
  def decode(row: Row): StoredCheckpoint = checkpointRow(CkptRow.value(row))
  def posted(view: ReadView, candidate: StoredContent): StoredCheckpoint = {
    val key = CkptRow.key(candidate.job, candidate.run, candidate.stage, candidate.window, candidate.part)
    val checkpoint = view.get(Ckpt.name, key).map(decode).getOrElse(throw DomainError("internal", "a hash posting names no checkpoint"))
    Check(checkpoint.content.contains(candidate.content) && checkpoint.output == candidate.output, "internal", "a hash posting names different accepted work")
    checkpoint
  }
  /** `checkpoint` (write): the value accepted at the key's coordinates, put if absent and compared if present
    * (`IndexCheckpoints.write`). `staged`: the stage of the value, which this unit records only when it keeps it, and
    * its rows. */
  def write(view: WriteView, claim: Claim, key: CheckpointKey, value: Json, own: Option[Row], reference: Option[Row], staged: (Stage, Int)): Unit = {
    Check(reference.isEmpty, "internal", "checkpoint coordinates hold a reference")
    val output = IndexCheckpoints.hash(value)
    own.map(CkptRow.value) match {
      case Some(stored) => Check(stored.input == key.inputHash && stored.output == output, "internal", "immutable checkpoint output mismatch")
      case None =>
        val stored = StoredCheckpoint(claim.jobId, claim.runId, key.stage, key.window, key.part, key.inputHash, output, key.contentHash, view.record(staged._1), staged._2)
        view.put(CkptRow.row(stored))
        key.contentHash.foreach(content => view.put(CkHashRow.row(CkHashRow.of(claim.sessionId, claim.profile, claim.revision, stored, content))))
    }
  }
  val Candidates = 256
  val ReuseRows = 4096
  def candidates(claim: Claim, stage: IndexingStage, content: String): KeyRange = CkHash.page(claim.sessionId, claim.profile, content, stage.toString)(None, Candidates)

  private final class ReuseBudget {
    private var remaining = ReuseRows
    def take(rows: Int): Unit = {
      Check(rows <= remaining, "read-budget", "ordinary checkpoint reuse exceeds its posting and publication-proof budget")
      remaining -= rows
    }
  }
  private def rows(view: ReadView, range: KeyRange, first: Vector[Row]): Iterator[Row] =
    Iterator.iterate(first) { page =>
      if (page.size < range.limit) Vector.empty else view.range(range.copy(beyond = Some(page.last.key)))
    }.takeWhile(_.nonEmpty).flatten

  private type Run = (UUID, UUID)
  private type Named = (String, String)
  private final case class Priority(runs: Set[Run], references: Set[Named]) {
    def contains(row: StoredContent): Boolean = runs(row.job -> row.run) ||
      references((CkptRow.key(row.job, row.run, row.stage, row.window, row.part), row.output))
  }
  private def priority(view: ReadView, claim: Claim, stage: IndexingStage, pointer: PublishedGeneration, budget: ReuseBudget): Option[Priority] = {
    def generation(id: UUID): Option[StoredGeneration] = view.get(Gen.name, GenRow.key(claim.sessionId, id)).map(GenRow.value)
    def live(g: StoredGeneration): Boolean = g.published && !CohortRetirement.retired(view, g)
    generation(pointer.generation).filter(g => g.published && (g.version.nonEmpty || g.flat) && g.pointer == pointer && live(g)).map { end =>
      def work(g: StoredGeneration): Option[Run] = GenRow.publishingWork(view, claim.owner, g)
      def versioned(g: StoredGeneration, lineage: PublishedGeneration.Lineage, version: Int): Boolean =
        g.lineage == lineage.lineage && g.version.contains(version) && g.profile == end.profile && live(g)
      val root = pointer match {
        case _: PublishedGeneration.Flat => Some(end)
        case p: PublishedGeneration.Lineage =>
          val at = if (p.generation == p.lineage) Some(end) else generation(p.lineage)
          at.filter(g => versioned(g, p, 0) && g.parent.isEmpty)
      }
      val endRun = work(end)
      val rootRun = root.flatMap(g => if (g.id == end.id) endRun else work(g))
      val historical = Set.newBuilder[Run]
      historical ++= endRun
      historical ++= rootRun
      pointer match {
        case p: PublishedGeneration.Lineage if p.version > 1 =>
          // Root and end were proved by their pins. An intermediate locator is not itself proof of a publishing run.
          val range = LVer.page(p.lineage)(Some(LVer.key(p.lineage, 0)), Candidates)
          val prior = rows(view, range, view.range(range)).map(LVerRow.value).takeWhile(_.version < p.version)
          prior.grouped(Candidates).foreach { page =>
            budget.take(page.size)
            val found = Reads.all(view, page.map(v => Gen.name -> GenRow.key(claim.sessionId, v.generation)).toVector).rows
            page.zip(found).foreach { (v, located) =>
              located.map(GenRow.value).filter(g => versioned(g, p, v.version) &&
                g.publishingRun == v.publishingRun && g.publishingJob == v.publishingJob).flatMap(work).foreach(historical += _)
            }
          }
        case _ => ()
      }
      val references = rootRun.iterator.flatMap { (j, r) =>
        val range = CkRef.page(j, r, stage.toString)(None, Candidates)
        rows(view, range, view.range(range)).map { row =>
          budget.take(1)
          CkRefRow.value(row)
        }.filter(_.sourceStage == stage).map(ref => ref.named -> ref.output)
      }.toSet
      Priority(historical.result(), references)
    }
  }
  /** One ranked fold at this head: published work through the selected version (or the flat itself), including only
    * the exact donor coordinates named by the root, then the ordinary revision and coordinate ties. A full page is
    * not a complete prefix. Exceeding the combined budget refuses the lookup, even if a winner has already been seen. */
  def reusable(view: ReadView, source: Option[StoredSource], claim: Claim, key: CheckpointKey, range: KeyRange, first: Vector[Row]): Option[StoredContent] = {
    if (first.isEmpty) return None
    val budget = new ReuseBudget
    lazy val published = source.flatMap(_.published).flatMap(priority(view, claim, key.stage, _, budget))
    type Rank = (Boolean, Int, String, String, Int, Int)
    val order = summon[Ordering[Rank]]
    rows(view, range, first).foldLeft(Option.empty[(Rank, StoredContent)]) { (best, row) =>
      budget.take(1)
      val candidate = CkHashRow.value(row)
      if ((candidate.job, candidate.run) == (claim.jobId, claim.runId)) best
      else {
        val rank = (!published.exists(_.contains(candidate)), -candidate.revision, candidate.job.toString, candidate.run.toString, candidate.window, candidate.part)
        if (best.exists((prior, _) => order.lteq(prior, rank))) best else Some(rank -> candidate)
      }
    }.map(_._2)
  }
  /** `discardCheckpoints`: the run's own checkpoints and references of one window and stage removed, with the rows of
    * [[ChronicleKinds.CkHash]] that name the checkpoints; how many parts went. Every checkpoint's value was read and
    * held to its hash first (`verified`): a corrupt part is a fault and keeps all. */
  def discard(view: WriteView, claim: Claim, own: Vector[Row], references: Vector[Row]): Int = {
    own.map(CkptRow.value).foreach { stored =>
      view.delete(Ckpt.name, CkptRow.key(stored.job, stored.run, stored.stage, stored.window, stored.part))
      stored.content.foreach(content => view.delete(CkHash.name, CkHashRow.key(claim.sessionId, claim.profile, stored, content)))
    }
    references.foreach(row => view.delete(CkRef.name, row.key))
    own.size + references.size
  }
  /** The parts of one window and stage that a run can hold: an annotation window has one, an embedding window one for
    * each batch of its pieces. */
  val WindowParts = 10000
}

/** `IndexCheckpoints` of the storage: the annotation ledger and the accepted work of a run ([[Ledger]],
  * [[Checkpoints]]). A value is staged before the unit that keeps it, outside the writers' queue, and named by the
  * row that the unit puts; an operation that only reads is a unit that only reads. */
private[clickhouse] trait CheckpointPorts extends IndexCheckpoints with PrefixClaims with ClaimUnits {
  /** The window's row of kept parts and the window's ledger, in the budget epoch the claim was handed. */
  private def windowKey(claim: Claim, key: CheckpointKey): (String, String) = ChronicleKinds.Partial.name -> PartialRow.key(claim.jobId, claim.runId, ClickHouseAttempt.epoch(claim), key.window)
  private def windowLedger(claim: Claim, key: CheckpointKey): KeyRange = AttRow.window(claim.jobId, claim.runId, ClickHouseAttempt.epoch(claim), key.window)
  /** The run's checkpoint and its reference at the key's coordinates. */
  private def coordinates(claim: Claim, key: CheckpointKey): Vector[(String, String)] =
    Vector(ChronicleKinds.Ckpt.name -> CkptRow.key(claim.jobId, claim.runId, key.stage, key.window, key.part), ChronicleKinds.CkRef.name -> CkRefRow.key(claim.jobId, claim.runId, key.stage, key.window, key.part))
  /** A value staged for a claim's source before the unit that keeps it, outside the writers' queue. */
  private def staged(claim: Claim, text: String): (Stage, Int) = staging(Work.stage(_, claim.owner, claim.sessionId, text))
  def reserveAnnotation(claim: Claim, key: CheckpointKey): AnnotationReservation = reserved(claim, key, continuations = false, prefix = false)
  def reserveAnnotation(claim: Claim, key: CheckpointKey, prefix: Boolean): AnnotationReservation = reserved(claim, key, continuations = true, prefix)
  private def reserved(claim: Claim, key: CheckpointKey, continuations: Boolean, prefix: Boolean): AnnotationReservation = leased(Authority.stale)(unit(Units.ReserveAnnotation) { view =>
    val (found, rows, ranges) = standing(view, claim, Vector(windowKey(claim, key)), Vector(windowLedger(claim, key)))
    val job = authorized(found, prefix)
    Authority.rely(view, job)
    Ledger.reserve(view, claim, job, key, ranges(0), rows(0), continuations, prefix)
  })
  def rejectAnnotation(claim: Claim, key: CheckpointKey, attempt: Int, reason: String): Int = rejected(claim, key, attempt, reason, prefix = false)
  def rejectAnnotation(claim: Claim, key: CheckpointKey, attempt: Int, reason: String, prefix: Boolean): Int = rejected(claim, key, attempt, reason, prefix)
  private def rejected(claim: Claim, key: CheckpointKey, attempt: Int, reason: String, prefix: Boolean): Int = leased(Authority.stale)(unit(Units.RejectAnnotation) { view =>
    val (found, _, ranges) = standing(view, claim, Vector.empty, Vector(windowLedger(claim, key)))
    Authority.rely(view, authorized(found, prefix))
    Ledger.reject(view, claim, key, ranges(0), attempt, reason)
  })
  /** A read: the claim's authority, the window's ledger and its row of kept parts at one head, and then the kept
    * parts of a partial that is found. */
  def loadPartial(claim: Claim, key: CheckpointKey): PartialLoad = reading { view =>
    val (found, rows, ranges) = standing(view, claim, Vector(windowKey(claim, key)), Vector(windowLedger(claim, key)))
    authorized(found, prefix = false)
    Ledger.load(key, ranges(0), rows(0), () => { authorized(found, prefix = true); () }, kept => Work.value(view, ChronicleKinds.Partial, claim.owner, claim.sessionId, kept.value, kept.rows))
  }
  def discardPartial(claim: Claim, key: CheckpointKey): Unit = leased(Authority.stale)(unit(Units.DiscardPartial) { view =>
    val (found, rows, _) = standing(view, claim, Vector(windowKey(claim, key)))
    Authority.rely(view, authorized(found, prefix = true))
    Ledger.discard(view, key, rows(0))
  })
  /** The kept parts are staged first; the unit records their stage in the window's row. Committed, it is progress of
    * the attempt. */
  def continueAnnotation(claim: Claim, key: CheckpointKey, attempt: Int, partial: AnnotationPartial): Int = {
    val kept = staged(claim, partial.keptJson.noSpaces)
    val rejections = leased(Authority.stale)(unit(Units.ContinueAnnotation) { view =>
      val (found, rows, ranges) = standing(view, claim, Vector(windowKey(claim, key)), Vector(windowLedger(claim, key)))
      val job = authorized(found, prefix = true)
      Authority.rely(view, job)
      Ledger.continue(view, claim, job, key, ranges(0), rows(0), attempt, partial, (view.record(kept._1), kept._2))
    })
    ClickHouseAttempt.of(claim).advance()
    rejections
  }
  /** The decision is staged first; one unit keeps it as the window's checkpoint, records the acceptance in the ledger
    * and removes the window's partial answers. Committed, it is progress of the attempt. */
  def acceptAnnotation(claim: Claim, key: CheckpointKey, attempt: Int, continuations: Int, value: Json): Unit = {
    val accepted = staged(claim, value.noSpaces)
    leased(Authority.stale)(unit(Units.AcceptAnnotation) { view =>
      val (found, rows, ranges) = standing(view, claim, coordinates(claim, key), Vector(windowLedger(claim, key), PartialRow.ofJob(claim.jobId)))
      Authority.rely(view, authorized(found, prefix = continuations > 0))
      Checkpoints.write(view, claim, key, value, rows(0), rows(1), accepted)
      Ledger.accept(view, claim, key, ranges(0), attempt, continuations)
      Ledger.accepted(view, claim.jobId, key.window, ranges(1))
    })
    ClickHouseAttempt.of(claim).advance()
  }
  /** The run's accepted work at the key's coordinates in the unit's state: its own checkpoint, or the checkpoint its
    * reference names, each read from its stage and held to its hash. */
  private def accepted(view: ReadView, claim: Claim, key: CheckpointKey, own: Option[Row], reference: Option[Row], registry: => Registry): Option[Json] =
    Checkpoints.own(own, key) match {
      case Some(stored) => Some(Checkpoints.verified(view, claim.owner, claim.sessionId, stored))
      case None => Checkpoints.reference(reference, key).map { stored =>
        Check(stored.sourceStage == key.stage && stored.sourceWindow >= 0 && stored.sourcePart >= 0, "internal", "invalid named checkpoint coordinates")
        val checkpoint = view.get(ChronicleKinds.Ckpt.name, stored.named).map(Checkpoints.decode).getOrElse(throw DomainError("internal", "checkpoint reference names no checkpoint"))
        lazy val registered = registry
        Check(stored.stage == checkpoint.stage && stored.output == checkpoint.output &&
          PublishedDecisions.names(key, checkpoint.content, registered.secondSpace(claim.profile), new ChronicleDecisionReads(view, claim, registered).verifies(checkpoint, key.input)),
          "internal", "checkpoint reference does not name its accepted output")
        Checkpoints.verified(view, claim.owner, claim.sessionId, checkpoint)
      }
    }
  /** A read: the claim's authority and the run's work at the key's coordinates at one head. */
  def checkpoint(claim: Claim, key: CheckpointKey): Option[Json] = reading { view =>
    val (found, rows, _) = standing(view, claim, coordinates(claim, key))
    authorized(found, prefix = false)
    accepted(view, claim, key, rows(0), rows(1), Registry.read(view, view.range(Registry.page)))
  }
  /** A prefix can read existing decisions and their references, but never choose a donor or create a reference. */
  def prefixCheckpoint(ticket: PrefixLease, key: CheckpointKey): Option[Json] = {
    ticket.requireRead(key)
    val claim = ticket.claim
    reading { view =>
      val (held, rows) = prefixStanding(view, ticket, coordinates(claim, key))
      if (held.isEmpty) Authority.stale
      accepted(view, claim, key, rows(0), rows(1), Registry.read(view, view.range(Registry.page)))
    }
  }
  /** Like an ordinary checkpoint, only the committing unit can make the staged value visible. It relies on
    * the independent prefix deadline and records no progress on the annotation attempt. */
  def savePrefix(ticket: PrefixLease, key: CheckpointKey, value: Json): Unit = {
    ticket.requireWrite(key)
    authorizePrefix(ticket) // Don't stage for a ticket already stale; the committing unit checks it again.
    val claim = ticket.claim
    val kept = staged(claim, value.noSpaces)
    leased(Authority.stale)(unit(Units.SavePrefix) { view =>
      val (held, rows) = prefixStanding(view, ticket, coordinates(claim, key))
      held.getOrElse(Authority.stale)._2.rely(view)
      Checkpoints.write(view, claim, key, value, rows(0), rows(1), kept)
    })
  }
  /** The value is staged first; one unit keeps it if the coordinates hold none and compares it if they hold one. An
    * annotation window's also removes the window's partial answers. Committed, it is progress of the attempt. */
  def checkpoint(claim: Claim, key: CheckpointKey, value: Json): Unit = {
    val kept = staged(claim, value.noSpaces)
    val annotation = key.stage == IndexingStage.Annotation
    leased(Authority.stale)(unit(Units.Checkpoint) { view =>
      val (found, rows, ranges) = standing(view, claim, coordinates(claim, key), if (annotation) Vector(PartialRow.ofJob(claim.jobId)) else Vector.empty)
      Authority.rely(view, authorized(found, prefix = false))
      Checkpoints.write(view, claim, key, value, rows(0), rows(1), kept)
      if (annotation) Ledger.accepted(view, claim.jobId, key.window, ranges(0))
    })
    ClickHouseAttempt.of(claim).advance()
  }
  /** The first pass finds an exact answer, a miss, or a candidate. The same selection runs at the writer head,
    * since a publication, registration or acceptance can land between the two units. */
  private def taken(claim: Claim, key: CheckpointKey, asDecision: Boolean, published: Boolean): WindowDecision = {
    def choose(view: ReadView): (StoredJob, Either[WindowDecision, StoredCheckpoint]) = {
      val profilePage = if (asDecision) Vector(Registry.page) else Vector.empty
      // Keep the batched legacy page for the one-space rule. The two-space chooser never consumes it.
      val candidates = key.contentHash.filter(_ => key.stage != IndexingStage.Embedding && knownProfiles(claim.profile) && Keys.fits(claim.profile))
        .map(content => Checkpoints.candidates(claim, key.stage, content)).toVector
      val coordinatesAtKey = coordinates(claim, key)
      val (found, rows, ranges) = standing(view, claim, coordinatesAtKey ++ CohortRetirement.runKeys(claim), profilePage ++ candidates)
      val job = authorized(found, prefix = false)
      if (asDecision) Check(key.stage == IndexingStage.Annotation && key.part == 0, "internal", "a window's decision is read by a decision's key")
      lazy val registered = Registry.read(view, if (asDecision) ranges.head else view.range(Registry.page))
      val selected = accepted(view, claim, key, rows(0), rows(1), registered) match {
        case Some(value) => Left(WindowDecision.Accepted(value))
        case None =>
          Check(key.stage != IndexingStage.Embedding || key.contentHash.isEmpty, "internal", "an embedding part is never taken from another run")
          if (CohortRetirement.isolated(view, claim, rows.lift(coordinatesAtKey.size).flatten)) Left(WindowDecision.Undecided)
          else if (asDecision && registered.secondSpace(claim.profile)) {
            val source = found.source.getOrElse(Stored.broken(ChronicleKinds.Src))
            new ChronicleDecisionReads(view, claim, registered).choose(source, key, published)
          } else candidates.headOption.zip(ranges.drop(profilePage.size).headOption)
            .flatMap((range, first) => Checkpoints.reusable(view, found.source, claim, key, range, first))
            .map(Checkpoints.posted(view, _)).toRight(WindowDecision.Undecided)
      }
      job -> selected
    }
    def payload(view: ReadView, winner: StoredCheckpoint): Json = Checkpoints.verified(view, claim.owner, claim.sessionId, winner)
    val first = reading(view => choose(view)._2.map(winner => winner -> payload(view, winner)))
    first match {
      case Left(answer) => answer
      case Right((read, value)) => leased(Authority.stale)(unit(if (asDecision) Units.WindowDecision else Units.WindowWork) { view =>
        val (job, selected) = choose(view)
        selected match {
          case Left(answer) => answer
          case Right(winner) =>
            val reused = if (winner == read) value else payload(view, winner)
            Authority.rely(view, job)
            view.put(CkRefRow.row(StoredReference(claim.jobId, claim.runId, key.stage, key.window, key.part, key.inputHash, winner.job, winner.run, winner.stage, winner.window,
              winner.part, winner.output)))
            WindowDecision.Reused(reused)
        }
      })
    }
  }
  def windowWork(claim: Claim, key: CheckpointKey): Option[WindowWork] = taken(claim, key, asDecision = false, published = false) match {
    case WindowDecision.Accepted(value) => Some(WindowWork.Accepted(value))
    case WindowDecision.Reused(value) => Some(WindowWork.Reused(value))
    case WindowDecision.Undecided => None
    case WindowDecision.Unmatched(_) => Stored.broken(ChronicleKinds.CkRef)
  }
  def windowDecision(claim: Claim, key: CheckpointKey, published: Boolean): WindowDecision = taken(claim, key, asDecision = true, published)
  /** A read of one unit, under the claim's authority; it writes nothing. The statement that reads the claim's
    * authority gives the source's row, which names the published generation and its revision, and the row of the
    * claim's profile, by its key. None where the source has published nothing, or the claim's profile is not
    * registered. Else the generation's row, by its key, gives its profile: None unless that profile and the claim's
    * are registered profiles of one annotation identity ([[StoredProfile.identifies]]). The two profiles that the
    * rule names are compared and no other is read: the generation's own, by its key, where it is another than the
    * claim's (a statement more, which no job of this store meets before a retargeting exists), and no page of the
    * registry, so what the read costs is the same for a registry of any size. A generation of the claim's revision
    * is answered with the claim's count of messages. For one of another revision the extents of the two revisions are
    * read by one statement over the typed columns of their rows, which fetches no envelope ([[Reads.extents]]): the
    * generation is answered with its revision's count of messages when the two revisions are of one epoch and the
    * published one holds no more messages than the claim's, and not otherwise. PostgreSQL's reading of the port's
    * sentence is the reference (`PublishedDecisions.published`); a revision of this store always has an epoch.
    *
    * It answers the same where a second embedding space of the claim's annotation identity is registered: every
    * row of the rule is kept in that state too, and the rule does not ask on which space the generation's profile
    * is. An exact rebuild or renewal run resumes its own work only and answers None at any target epoch. */
  def publishedContent(claim: Claim): Option[PublishedContent] = reading { view =>
    // No key of this store holds a profile's name beyond its bound: such a claim is of no registered profile.
    val profile = if (Keys.fits(claim.profile)) Vector(ChronicleKinds.Profile.name -> ProfileRow.kind.key(claim.profile)) else Vector.empty
    val (found, rows, _) = standing(view, claim, profile ++ CohortRetirement.runKeys(claim))
    authorized(found, prefix = false)
    for {
      published <- found.source.flatMap(_.published)
      claimed <- rows.take(profile.size).headOption.flatten.map(ProfileRow.value)
      if !CohortRetirement.isolated(view, claim, rows.lift(profile.size).flatten)
      generation <- view.get(ChronicleKinds.Gen.name, GenRow.key(claim.sessionId, published.generation)).map(GenRow.value)
      held <- if (generation.profile == claim.profile) Some(claimed) else view.get(ChronicleKinds.Profile.name, ProfileRow.kind.key(generation.profile)).map(ProfileRow.value)
      if claimed.identifies(held)
      messages <- if (published.revision == claim.revision) Some(claim.messages.count) else {
        val extents = Reads.extents(view, claim.sessionId, List(published.revision, claim.revision))
        for { of <- extents.get(published.revision); claimed <- extents.get(claim.revision) if of.epoch == claimed.epoch && of.messages <= claimed.messages } yield of.messages
      }
    } yield PublishedContent(published.generation, published.revision, messages)
  }
  /** A read first holds every part's value to its hash, outside the writers' queue; one unit then removes the parts
    * of its own head, having read the value of any part that the read did not hold. Discarded embedding parts may be
    * what the run's staged pieces were written from: the same unit reads the run's staged generation and, where its
    * pieces are being staged, has them written again from the first step ([[Publication.invalidate]]). */
  def discardCheckpoints(claim: Claim, stage: IndexingStage, window: Int): Int = {
    if (stage == IndexingStage.Publication || window < 0) {
      reading { view => authorized(standing(view, claim)._1, prefix = false); () }
      throw DomainError("internal", "invalid checkpoint window")
    }
    val parts = Vector(KeyRange(ChronicleKinds.Ckpt.name, CkptRow.window(claim.jobId, claim.runId, stage, window), None, Checkpoints.WindowParts + 1, reverse = false),
      KeyRange(ChronicleKinds.CkRef.name, CkRefRow.window(claim.jobId, claim.runId, stage, window), None, Checkpoints.WindowParts + 1, reverse = false))
    val staged = if (stage == IndexingStage.Embedding) Vector(ChronicleKinds.SGen.name -> SGenRow.key(claim.jobId, claim.runId)) else Vector.empty
    def read(view: ReadView): (StoredJob, Vector[Row], Vector[Row], Option[Row]) = {
      val (found, rows, ranges) = standing(view, claim, staged, parts)
      val job = authorized(found, prefix = false)
      Check(ranges.forall(_.size <= Checkpoints.WindowParts), "internal", s"a window holds more than ${Checkpoints.WindowParts} parts of a stage")
      (job, ranges(0), ranges(1), rows.headOption.flatten)
    }
    def verify(view: ReadView, rows: Vector[Row], held: Set[String]): Set[String] = rows.map(CkptRow.value).filterNot(stored => held(stored.value)).map { stored =>
      Checkpoints.verified(view, claim.owner, claim.sessionId, stored)
      stored.value
    }.toSet
    val held = reading { view => verify(view, read(view)._2, Set.empty) }
    leased(Authority.stale)(unit(Units.DiscardCheckpoints) { view =>
      val (job, own, references, staging) = read(view)
      verify(view, own, held)
      Authority.rely(view, job)
      Publication.invalidate(view, staging)
      Checkpoints.discard(view, claim, own, references)
    })
  }
}
