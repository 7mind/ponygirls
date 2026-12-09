package chronicle.storage.mongodb

import chronicle.{AnnotationPartial, AnnotationReservation, Check, CheckpointKey, Claim, DomainError, IndexCheckpoints, IndexingStage, PartialLoad, PublishedContent, WindowDecision, WindowWork}
import io.circe.Json
import java.util.UUID
import ponygirls.mongodb.{ReadUnit, WriteUnit}

/** The annotation ledger and the accepted work of a claimed job: [[IndexCheckpoints]] whole, a part of jobs
  * (`StorePart.Jobs`, [[JobPorts]]) in files of its own: the values ([[Values]]), the ledger and the windows'
  * partial answers ([[Attempts]], [[Windows]], [[Ledger]]) and the accepted work ([[Work]]). The rest of the storage
  * names five things of it: this trait, [[CheckpointPorts.collections]], [[CheckpointPorts.superseding]],
  * [[clearEnded]] and [[CheckpointLimits]].
  *
  * '''Units.''' An operation that only reads is one unit that only reads. An operation that writes is one unit,
  * under the operation's name ([[StorageUnits.unit]], [[Units]]), so that a case's store can be asked to fail it.
  * Every unit judges the claim's authority first, of its own state ([[ClaimUnits.authorized]]: `stale-claim` unless
  * the claim is current), then reads what its rule compares and decides every refusal, and writes last. So the
  * claim's standing, the ledger's density, the immutability of accepted work and the write are one serial step, and
  * a unit that is refused, or that finds nothing to change, has written nothing and moves no head.
  *
  * '''Values.''' An accepted answer, a part's vectors and a window's kept parts are written by the unit that names
  * them, as chunks beside the naming document, and deleted by the unit that removes the name ([[Values]]): nothing
  * is written outside a unit, so no value exists that no document names. A value is cut before its unit, and one
  * beyond what a value may measure is refused there, a storage failure of the class `UnitTooLarge`
  * ([[Values.admitted]]), before the claim is judged: nothing of the operation exists.
  *
  * '''What a unit writes''' is counted before its first write and admitted under the bounds of a unit
  * ([[UnitBounds.admit]]); a unit beyond them is refused `UnitTooLarge` and has written nothing. A reservation, a
  * rejection's record and a reference are one or two documents. The largest are those that write or remove values:
  *  - an acceptance (`acceptAnnotation`, `checkpoint`) writes the checkpoint with the chunks of its value, at most
  *    1 + [[CheckpointLimits.valueChunks]] documents (17 in production) and one index entry more, the ledger's
  *    document, and removes what the store keeps of the window for every run and budget epoch of the job, a
  *    document with the chunks of its kept parts each;
  *  - `continueAnnotation` writes the ledger's and the window's document and the chunks of the kept parts, and
  *    removes the chunks of the earlier ones: at most 2 + 2 × [[CheckpointLimits.valueChunks]] documents;
  *  - `discardCheckpoints` removes the parts of one window and stage of the run with the chunks of their values: at
  *    most [[CheckpointLimits.windowParts]] parts, each a document with two index entries and its chunks, and for
  *    embedding parts it writes the document of the run's staged generation. In production that is 20 001 documents
  *    and 30 001 index entries where each value is one chunk; a window whose parts and chunks are more than a unit
  *    holds is refused `UnitTooLarge`, and stays as it is.
  *
  * '''What an ended job leaves.''' A unit that ends jobs superseded removes with them what the store keeps for
  * their windows, within [[CheckpointLimits.superseded]] documents ([[CheckpointPorts.superseding]]): every job that
  * a worker drove ends so, with nothing left. What is beyond that bound the unit lists in one document and leaves,
  * read by no port, and [[clearEnded]] removes it afterwards, a bounded unit a call.
  *
  * '''Progress.''' A kept answer, an accepted answer and an accepted part are progress of the claim's attempt
  * ([[MongoAttempt.advance]]), told once their unit has ended. */
private[mongodb] trait CheckpointPorts extends IndexCheckpoints with StorageUnits with ClaimUnits {
  private def bounds: CheckpointLimits = limits.jobs.checkpoints
  /** Runs `writes` as everything that the unit writes: admitted under the bounds of a unit before the first write. */
  private def written(unit: WriteUnit, writes: JobWrites): Unit = {
    limits.unit.admit(writes.documents, writes.indexEntries)
    writes.write(unit)
  }
  /** The window's ledger in the budget epoch of the claim's job, and what the store keeps of the window there. */
  private def ledger(unit: ReadUnit, job: StoredJob, key: CheckpointKey): Vector[StoredAttempt] = Attempts.window(unit, job.id, job.run, job.retryEpoch, key.window)
  private def window(unit: ReadUnit, job: StoredJob, key: CheckpointKey): Option[StoredWindow] = Windows.get(unit, job.id, job.run, job.retryEpoch, key.window)

  def reserveAnnotation(claim: Claim, key: CheckpointKey): AnnotationReservation = reserved(claim, key, continuations = false, prefix = false)
  def reserveAnnotation(claim: Claim, key: CheckpointKey, prefix: Boolean): AnnotationReservation = reserved(claim, key, continuations = true, prefix)
  /** One unit: the claim's authority, the window's ledger and, for a request for the whole window under
    * continuations, the window; then the next authorization's document, and the window's where its marker is
    * cleared. An exhausted ledger writes nothing. */
  private def reserved(claim: Claim, key: CheckpointKey, continuations: Boolean, prefix: Boolean): AnnotationReservation = unit(Units.ReserveAnnotation) { unit =>
    val job = authorized(standing(unit, claim), prefix)
    val (reservation, writes) = Ledger.reserve(claim, job.retryEpoch, key, ledger(unit, job, key), window(unit, job, key), continuations, prefix)
    written(unit, writes)
    reservation
  }
  def rejectAnnotation(claim: Claim, key: CheckpointKey, attempt: Int, reason: String): Int = rejected(claim, key, attempt, reason, prefix = false)
  def rejectAnnotation(claim: Claim, key: CheckpointKey, attempt: Int, reason: String, prefix: Boolean): Int = rejected(claim, key, attempt, reason, prefix)
  /** One unit: the claim's authority and the window's ledger; then the reservation's document, where the reason is
    * new. */
  private def rejected(claim: Claim, key: CheckpointKey, attempt: Int, reason: String, prefix: Boolean): Int = unit(Units.RejectAnnotation) { unit =>
    val job = authorized(standing(unit, claim), prefix)
    val (rejections, writes) = Ledger.reject(claim, key, ledger(unit, job, key), attempt, reason)
    written(unit, writes)
    rejections
  }
  /** A read: the claim's authority, the window's ledger and the window of one state, and then the kept parts of a
    * partial answer that is found. */
  def loadPartial(claim: Claim, key: CheckpointKey): PartialLoad = reading { unit =>
    val found = standing(unit, claim)
    val job = authorized(found, prefix = false)
    Ledger.load(key, ledger(unit, job, key), window(unit, job, key), () => { authorized(found, prefix = true); () }, stored => Values.read(unit, stored.place, stored.chunks))
  }
  /** One unit: the claim's authority and the window; then the window without its partial answer and its marker,
    * and the chunks of the kept parts deleted. A window that has neither writes nothing. */
  def discardPartial(claim: Claim, key: CheckpointKey): Unit = unit(Units.DiscardPartial) { unit =>
    val job = authorized(standing(unit, claim), prefix = true)
    written(unit, Ledger.discard(key, window(unit, job, key)))
  }
  /** One unit: the claim's authority, the window's ledger and the window; then the reservation's document, the
    * window's with the chunks of the kept parts, and the chunks of the earlier kept parts deleted. Committed, it is
    * progress of the attempt. */
  def continueAnnotation(claim: Claim, key: CheckpointKey, attempt: Int, partial: AnnotationPartial): Int = {
    val kept = Values.admitted(partial.keptJson.noSpaces, bounds)
    val rejections = unit(Units.ContinueAnnotation) { unit =>
      val job = authorized(standing(unit, claim), prefix = true)
      val (count, writes) = Ledger.continue(claim, job.retryEpoch, key, ledger(unit, job, key), window(unit, job, key), attempt, partial, kept)
      written(unit, writes)
      count
    }
    MongoAttempt.of(claim).advance()
    rejections
  }
  /** What an acceptance of the window `window` of a job removes: what the store keeps of that window for every run
    * and budget epoch of the job (`AnnotationPartials.accepted`). */
  private def acceptedWindow(unit: ReadUnit, job: UUID, window: Int): JobWrites = Windows.removing(Windows.ofWindow(unit, job, window))
  /** One unit keeps the decision as the window's checkpoint, with the chunks of its value, records the acceptance
    * in the ledger and removes what the store keeps of the window. Committed, it is progress of the attempt. */
  def acceptAnnotation(claim: Claim, key: CheckpointKey, attempt: Int, continuations: Int, value: Json): Unit = {
    val chunks = Values.admitted(value.noSpaces, bounds)
    unit(Units.AcceptAnnotation) { unit =>
      val job = authorized(standing(unit, claim), prefix = continuations > 0)
      val at = Coordinates.of(claim, key)
      val work = Work.accepting(job, at, key, value, chunks, Work.get(unit, at))
      val record = Ledger.accept(claim, key, ledger(unit, job, key), attempt, continuations)
      written(unit, work.and(record).and(acceptedWindow(unit, job.id, key.window)))
    }
    MongoAttempt.of(claim).advance()
  }
  /** A read: the claim's authority and what the run holds at the key's coordinates, of one state, and the value of
    * the run's own checkpoint or of the checkpoint that its reference names. */
  def checkpoint(claim: Claim, key: CheckpointKey): Option[Json] = reading { unit =>
    authorized(standing(unit, claim), prefix = false)
    Work.accepted(unit, key, Work.get(unit, Coordinates.of(claim, key)))
  }
  /** One unit keeps the value if the coordinates hold none and compares it if they hold one. An annotation window's
    * also removes what the store keeps of the window. Committed, it is progress of the attempt. */
  def checkpoint(claim: Claim, key: CheckpointKey, value: Json): Unit = {
    val chunks = Values.admitted(value.noSpaces, bounds)
    unit(Units.Checkpoint) { unit =>
      val job = authorized(standing(unit, claim), prefix = false)
      val at = Coordinates.of(claim, key)
      val work = Work.accepting(job, at, key, value, chunks, Work.get(unit, at))
      written(unit, if (key.stage == IndexingStage.Annotation) work.and(acceptedWindow(unit, job.id, key.window)) else work)
    }
    MongoAttempt.of(claim).advance()
  }

  /** What a unit of [[taken]] finds for a window: the claim's job, and the run's accepted work at the key's
    * coordinates (`Accepted`), or nothing to take (None), or the checkpoint of another run to take. A claim that is
    * not current is refused before anything else is judged. Then, for a decision: a key that is no decision's is an
    * `internal` fault, and where a profile of the claim's annotation identity is registered on another embedding
    * space than the claim's the read is refused, [[NotBuilt]]: this storage does not have the rule of that state,
    * and the answer of the state with one space would be a wrong answer there. A unit that refuses has written
    * nothing. The candidates are read for a key with a content hash alone, and the published lineage is asked only
    * between several candidates. */
  private def finding(unit: ReadUnit, claim: Claim, key: CheckpointKey, decision: Boolean): (StoredJob, Either[Option[WindowWork], StoredCheckpoint]) = {
    val claimed = standing(unit, claim)
    val job = authorized(claimed, prefix = false)
    if (decision) {
      Check(key.stage == IndexingStage.Annotation && key.part == 0, "internal", "a window's decision is read by a decision's key")
      if (CheckpointPorts.secondSpace(Registry.all(unit), claim.profile))
        throw new NotBuilt("IndexCheckpoints.windowDecision where a second embedding space of the claim's annotation identity is registered", None)
    }
    job -> (Work.accepted(unit, key, Work.get(unit, Coordinates.of(claim, key))) match {
      case Some(value) => Left(Some(WindowWork.Accepted(value)))
      case None => key.contentHash.filterNot(_ => Rebuilds.exact(unit, claim)).flatMap(content => Work.reusable(claim, key, Work.candidates(unit, job.source, job.profile, content, key.stage, claim.jobId -> claim.runId, bounds.candidates),
        CheckpointPorts.lineage(unit, claimed.source, key.stage))).toRight(None)
    })
  }
  /** The two reads of a window's work, `windowWork` and, with `decision`, `windowDecision`, which differ in what
    * [[finding]] reads and refuses and in the name of the unit, and in nothing else.
    *
    * A read first: the run's own work, or a miss, is answered from one state and writes nothing. Where the read
    * finds another run's work for the key's content hash, one unit decides again in its own state and records the
    * run's reference to it, one document; the value it answers was read before the unit when the checkpoint that
    * the unit names is the one the read found (a checkpoint's value is the value of its output's hash), and inside
    * it otherwise. So every answer is of one unit's state: the read's, where nothing is written, and else the
    * unit's, with what it wrote. */
  private def taken(claim: Claim, key: CheckpointKey, decision: Boolean): Option[WindowWork] =
    reading(unit => finding(unit, claim, key, decision)._2.map(candidate => candidate -> Work.value(unit, candidate))) match {
      case Left(answer) => answer
      case Right((read, value)) => unit(if (decision) Units.WindowDecision else Units.WindowWork) { unit =>
        val (job, again) = finding(unit, claim, key, decision)
        again match {
          case Left(answer) => answer
          case Right(candidate) =>
            val reused = if (candidate == read) value else Work.value(unit, candidate)
            written(unit, Work.inserting(StoredReference(Coordinates.of(claim, key), key.inputHash, candidate.output, job.source, job.profile, job.revision, candidate.at)))
            Some(WindowWork.Reused(reused))
        }
      }
    }
  /** A read, and a unit where the read finds another run's work ([[taken]]). */
  def windowWork(claim: Claim, key: CheckpointKey): Option[WindowWork] = taken(claim, key, decision = false)
  /** The port's read of a window's decision, as far as this storage has it: the state in which no profile of the
    * claim's annotation identity is registered on another embedding space than the claim's. There it is `windowWork`
    * and nothing else, whatever `published` says, which is not read: the same documents read and the same reference
    * recorded, in a unit of its own name ([[Units.WindowDecision]]). Beside them one question is asked, whether a
    * second space is registered, of the registry's documents, one statement.
    *
    * '''Where a second space is registered the read is refused''', [[NotBuilt]], as on ClickHouse: by the read, and
    * by the unit in its own state when a start registered the space between the two; nothing is written. A key that
    * is no decision's is an `internal` fault in either state, and a claim that is not current is refused before
    * both. */
  def windowDecision(claim: Claim, key: CheckpointKey, published: Boolean): WindowDecision = taken(claim, key, decision = true) match {
    case Some(WindowWork.Accepted(value)) => WindowDecision.Accepted(value)
    case Some(WindowWork.Reused(value)) => WindowDecision.Reused(value)
    case None => WindowDecision.Undecided
  }
  /** A read of one unit, under the claim's authority; it writes nothing. The claim's source names its published
    * generation with that generation's revision; None where it has published nothing, or the claim's profile is not
    * registered. Else the generation's document gives its profile: None unless that profile and the claim's are
    * registered profiles of one annotation identity. The two profiles that the rule names are read by their names
    * and no other, so the read costs the same for a registry of any size. A generation of the claim's revision is
    * answered with the claim's count of messages. For one of another revision the extents of the two revisions are
    * read by one statement, which fetches no envelope: the generation is answered with its revision's count of
    * messages when the claim's revision continues that one (both of one epoch, the published one with no more
    * messages), and not otherwise.
    *
    * It answers the same where a second embedding space of the claim's annotation identity is registered: the rule
    * does not ask on which space the generation's profile is. A confirmed rebuild's own run sees no prior publication. */
  def publishedContent(claim: Claim): Option[PublishedContent] = reading { unit =>
    val claimed = standing(unit, claim)
    authorized(claimed, prefix = false)
    for {
      published <- claimed.source.flatMap(_.published) if !Rebuilds.exact(unit, claim)
      own <- Registry.get(unit, claim.profile)
      generation <- Generations.get(unit, published.generation)
      held <- if (generation.profile == claim.profile) Some(own) else Registry.get(unit, generation.profile)
      if CheckpointPorts.identifies(own, held)
      messages <- if (published.revision == claim.revision) Some(claim.messages.count) else {
        val extents = Content.extents(unit, claim.sessionId, List(published.revision, claim.revision))
        for { of <- extents.get(published.revision); mine <- extents.get(claim.revision) if mine.continues(of) } yield of.messages
      }
    } yield PublishedContent(published.generation, published.revision, messages)
  }
  /** A read first holds the value of every part to its hash, outside the writers' order; one unit then removes the
    * parts of its own state, the run's checkpoints and references of the window and stage with the chunks of the
    * values, having read the value of any part that the read did not hold: a corrupt part is a fault and keeps all.
    * Discarded embedding parts may be what the run's staged pieces were written from: the same unit has the staged
    * generation of the run write its pieces again from the first step ([[Publication.invalidate]]). A window of more
    * than [[CheckpointLimits.windowParts]] parts is `internal`. The stage of a publication and a window before the
    * first are `internal` too, once the claim was judged. */
  def discardCheckpoints(claim: Claim, stage: IndexingStage, window: Int): Int = {
    if (stage == IndexingStage.Publication || window < 0) {
      reading { unit => authorized(standing(unit, claim), prefix = false); () }
      throw DomainError("internal", "invalid checkpoint window")
    }
    def parts(unit: ReadUnit): Vector[StoredWork] = {
      authorized(standing(unit, claim), prefix = false)
      val held = Work.parts(unit, claim.jobId, claim.runId, stage, window, bounds.windowParts + 1)
      Check(held.size <= bounds.windowParts, "internal", s"a window holds more than ${bounds.windowParts} parts of a stage")
      held
    }
    def verified(unit: ReadUnit, held: Vector[StoredWork], before: Set[StoredCheckpoint]): Set[StoredCheckpoint] =
      held.collect { case own: StoredCheckpoint if !before(own) => Work.value(unit, own); own }.toSet
    val before = reading(unit => verified(unit, parts(unit), Set.empty))
    unit(Units.DiscardCheckpoints) { unit =>
      val held = parts(unit)
      verified(unit, held, before)
      val staged = if (stage == IndexingStage.Embedding) CheckpointPorts.invalidating(claim.jobId, claim.runId) else JobWrites.none
      written(unit, staged.and(Work.discarding(claim.jobId, claim.runId, stage, window, held)))
      held.size
    }
  }

  /** One step of the removal of what ended jobs kept for their windows and the units that ended them left
    * ([[CheckpointPorts.superseding]]); answers whether anything is left to remove after it. The maintenance calls
    * it until it answers false.
    *
    * A read first: on a store where nothing is left, which is every store whose jobs a worker drove, the call is
    * that one read of one document, writes nothing, moves no head and answers false. Otherwise one unit
    * ([[CheckpointPorts.ClearEnded]]) decides again in its own state, removes windows with the chunks of their kept
    * parts and writes the list they were of ([[Windows.clearing]]). Everything that the unit writes is counted
    * before it is taken: the windows are at most [[CheckpointLimits.superseded]] documents, and no more than a unit
    * holds beside the list's write. So the unit is within the bounds of a unit, whatever they are, for everything
    * that units of those bounds kept, and writes at most 4097 documents and as many index entries in production.
    * Every such unit removes a window or takes a job off its list, so the calls end. Nothing that a port reads
    * changes by it: no claim reads what a superseded job kept.
    *
    * A call that fails left what its unit left: nothing. Of two calls at once in two processes one may be refused
    * `conflict-with-writer`; the call made again does what is left. */
  private[mongodb] def clearEnded(): Boolean =
    if (reading(unit => WindowLeftovers.first(unit, 1).nonEmpty)) unit(CheckpointPorts.ClearEnded) { unit =>
      val (writes, left) = Windows.clearing(unit, cleared)
      written(unit, writes)
      left || EndedWindows.present(unit)
    }
    else if (reading(EndedWindows.present)) unit(CheckpointPorts.ClearEnded)(EndedWindows.step(_, cleared, limits.unit))
    else false
  /** The documents of windows that one step of [[clearEnded]] removes at the most: the storage's bound of what a
    * unit removes of ended jobs, and no more than the documents and the index entries of a unit less the one of the
    * list's write, a window's document and each chunk being a document and an index entry. */
  private def cleared: Int = math.min(bounds.superseded, math.min(limits.unit.documents, limits.unit.indexEntries) - 1)
}
private[mongodb] object CheckpointPorts {
  /** The collections of the ledger, of the windows' partial answers and of accepted work with its values, and the
    * lists of what ended jobs left, which a start makes with their indexes ([[Catalogue]], through
    * [[JobPorts.collections]]). */
  val collections: Vector[Collection] = Vector(Attempts.collection, Windows.collection, Work.collection, Values.collection, WindowLeftovers.collection, EndedWindows.collection)
  /** The name of the unit of [[CheckpointPorts.clearEnded]], as a case's seam is told it ([[UnitSeam]]). */
  val ClearEnded = "clearEnded"
  /** What a unit that ends `jobs` superseded does with what the store keeps for their windows, the partial answers
    * and the chain markers with the values of the kept parts, which no claim reads again (`Jobs.supersede`;
    * `ArchiveLifecycle`, ''The first phase''). Their ledgers and their accepted work stay.
    *
    * It is decided here, of the unit's state and before the unit writes: the documents and the index entries that
    * the unit writes for it, counted, and the writes themselves, which the unit runs once it has admitted everything
    * that it writes ([[JobWrites]]). Within `bounds.superseded` documents the unit removes all that the jobs kept;
    * beyond it the unit lists the jobs it removed nothing of in one document, and [[CheckpointPorts.clearEnded]]
    * removes what they kept afterwards ([[Windows.superseding]]). So what a unit writes here is at most
    * `bounds.superseded` + 1 documents and as many index entries, however many jobs it ends and whatever they kept:
    * 4097 of each in production. Every unit that ends a job superseded asks here, through [[JobDocs.superseding]]. */
  def superseding(unit: ReadUnit, jobs: Seq[UUID], bounds: CheckpointLimits): JobWrites = Windows.superseding(unit, jobs, bounds.superseded)
  /** Whether two registered profiles are of one annotation identity: of one policy and one descriptor, the
    * descriptors compared as JSON values, as a registration compares them. */
  def identifies(one: StoredProfile, other: StoredProfile): Boolean = one.policy == other.policy && one.descriptor == other.descriptor
  /** Whether a profile of `profile`'s annotation identity is among `registered` on another embedding space than
    * `profile`'s. A second profile of the identity on the same space is none, and a profile that is not registered
    * has none. */
  def secondSpace(registered: Vector[StoredProfile], profile: String): Boolean =
    registered.find(_.profile == profile).exists(own => registered.exists(other => identifies(own, other) && other.space != own.space))
  /** Which of the candidates of a reuse the published lineage of `source` accepted (`IndexCheckpoints.windowWork`):
    * one that the run of a version of the lineage accepted, of the versions up to the published one, or one that
    * the run of the lineage's root took by reference: the candidate at the coordinates that a reference of the
    * root's run names. It is asked only where the source has published and there is more than one candidate, also
    * where all are of one run, of whose decisions the root may have taken one: then one statement reads the
    * lineage's versions with their runs, and one the root run's references of the stage that name a candidate, a
    * range of that run's work. */
  def lineage(unit: ReadUnit, source: Option[StoredSource], stage: IndexingStage)(candidates: Vector[StoredCheckpoint]): StoredCheckpoint => Boolean =
    source.flatMap(_.published).filter(_ => candidates.size > 1) match {
      case None => _ => false
      case Some(published) =>
        val versions = Generations.versions(unit, published.lineage, published.version)
        val runs = versions.map(_.run).toSet
        val taken = versions.headOption.filter(_.version == 0).fold(Set.empty[Coordinates])(root => Work.naming(unit, root.job, root.run, stage, candidates.map(_.at)).map(_.named).toSet)
        candidate => runs(candidate.at.run) || taken(candidate.at)
    }
  /** What discarded embedding parts undo of the staged generation of a run, in the unit that discards them
    * ([[Publication.invalidate]]): one document and one index entry at the most. */
  def invalidating(job: UUID, run: UUID): JobWrites = JobWrites(1L, 1L, unit => Publication.invalidate(unit, job, run))
}

/** The bounds that the units of the ledger and of accepted work keep ([[JobLimits.checkpoints]]), given to the
  * storage's constructor so that a suite can make them small.
  *
  * @param chunkChars the most UTF-16 units of one chunk of a value ([[Values]]). Production: 2^20, the row of a
  *                   value on ClickHouse: a chunk's document is 1 MiB where the value is ASCII, as most of a JSON
  *                   value is, and 3 MiB at the most, three bytes a unit
  * @param valueChunks the most chunks of one value; a larger value is refused before its unit, `UnitTooLarge`.
  *                    Production: 16, a value of 16 MiB of ASCII, four times what the example configuration lets a
  *                    model answer (`maxResponseBytes`, 4 MiB), and of 48 MiB at the most. A unit that kept a value
  *                    of 16 MiB took 77 ms and one of 48 MiB 251 ms, and both committed, with a cache of 1 GiB
  *                    (the design's measurements of jobs, `02_units`)
  * @param windowParts the most parts of one window and stage that `discardCheckpoints` removes; a window with more
  *                    is `internal`. Production: 10 000, as on ClickHouse: an annotation window has one part, and
  *                    an embedding window one for each batch of its pieces
  * @param candidates the most checkpoints of one content hash that a reuse reads: of those that the claim's run
  *                   may take (of the key's stage, of another run), the first in the order of their keys.
  *                   Production: 256, as on ClickHouse: a source has one for each run that annotated that content
  *                   itself, and a run that finds one takes it by reference
  * @param superseded the most documents, windows with the chunks of their kept parts, that one unit removes of
  *                   what ended jobs kept for their windows: the unit that ends the jobs
  *                   ([[CheckpointPorts.superseding]]) and each later step ([[CheckpointPorts.clearEnded]]). At
  *                   least what one window keeps, its document and the chunks of a value. An ending unit writes
  *                   them and its list beside what ends the jobs, and is refused as any unit where all of that is
  *                   more than a unit holds, so this bound is to leave a unit that room; a step is its own unit
  *                   and takes no more than a unit holds. Production: 4096, a
  *                   sixth of the documents and a twenty-fourth of the index entries that a unit may write, so
  *                   that it fits a unit beside what ends the jobs: the naming of a revision, or the documents of
  *                   the jobs that a claim or a start ends (a claim's are 4097 at the most). A job that a worker
  *                   drove keeps one window, 17 documents at the most, so a unit that ends up to 240 such jobs
  *                   removes all that they kept, and one that ends more does where the kept parts are a chunk
  *                   each, up to 2048 jobs */
final case class CheckpointLimits(chunkChars: Int, valueChunks: Int, windowParts: Int, candidates: Int, superseded: Int) {
  require(chunkChars >= CheckpointLimits.LeastChunkChars, "a chunk holds a character whole")
  require(CheckpointLimits.UnitBytes * chunkChars <= CheckpointLimits.ChunkBytes, "a chunk's document is at most 8 MiB")
  require(valueChunks >= 1 && windowParts >= 1 && candidates >= 1, "a value has a chunk, a window a part and a reuse a candidate")
  require(superseded > valueChunks && superseded < Int.MaxValue, "what one unit removes of ended jobs holds a window with its kept parts")
}
object CheckpointLimits {
  /** The UTF-16 units of the longest character, which a chunk holds whole. */
  val LeastChunkChars = 2
  /** The most bytes of one UTF-16 unit in UTF-8. */
  private val UnitBytes = 3L
  /** What the text of one chunk may measure in UTF-8, so that its document, with its key, stays below 8 MiB. */
  private val ChunkBytes = 8L * 1024 * 1024 - 4096
  val production: CheckpointLimits = CheckpointLimits(chunkChars = 1 << 20, valueChunks = 16, windowParts = 10000, candidates = 256, superseded = 4096)
}
