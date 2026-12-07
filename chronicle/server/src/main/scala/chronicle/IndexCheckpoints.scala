package chronicle

import chronicle.api.*
import io.circe.Json
import java.sql.{Connection,ResultSet}
import java.util.UUID

/** Durable accepted work inside one run; a claim/cursor is never authority on its own. */
enum IndexingStage { case Annotation,Embedding,Publication }
/** The key of accepted work at coordinates of a run: the stage, the window and the part, with the hash of the input
  * the work is accepted for. `contentHash` keys the input without the run or revision (ingest-limits spec §5.4): work
  * accepted under it is reusable by another run of the same source and profile; None is never reused.
  *
  * `input` is the input the key was made from, kept for the one read that needs it beside its hash: the read of a
  * reference to a decision, which may have to show that the named decision was accepted for this input by computing
  * again the hash of the run that holds it (`IndexCheckpoints.checkpoint`;
  * docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R12). It is no part of what a key is: two
  * keys of equal coordinates and hashes are equal and hash alike whatever input each carries, a copy carries the
  * input of the key it was made from, and a key's text form holds nothing of it, so that no line of a log, no failure
  * and no assertion that names a key holds a window's text. */
final class CheckpointKey(val stage: IndexingStage,val window: Int,val part: Int,val inputHash: String,val contentHash: Option[String],val input: Json) {
  Check(stage!=IndexingStage.Publication && window>=0 && part>=0 && inputHash.matches("[0-9a-f]{64}") && contentHash.forall(_.matches("[0-9a-f]{64}")),"internal","invalid checkpoint key")
  def copy(stage: IndexingStage=stage,window: Int=window,part: Int=part,inputHash: String=inputHash,contentHash: Option[String]=contentHash): CheckpointKey =
    new CheckpointKey(stage,window,part,inputHash,contentHash,input)
  private def identity: (IndexingStage,Int,Int,String,Option[String]) = (stage,window,part,inputHash,contentHash)
  override def equals(other: Any): Boolean = other match {
    case key: CheckpointKey => key.identity==identity
    case _ => false
  }
  override def hashCode: Int = identity.hashCode
  override def toString: String = s"CheckpointKey($stage,$window,$part,$inputHash,$contentHash)"
}
/** What phase W finds for a key (ingest-limits spec §5.4): work the run accepted (its own checkpoint or its reference), or
  * work another run of the source and profile accepted for the key's content hash, which the read recorded as the run's
  * reference. */
enum WindowWork { case Accepted(value: Json); case Reused(value: Json) }
/** What phase W finds for a window's decision ([[IndexCheckpoints.windowDecision]]). */
enum WindowDecision {
  /** The run's accepted work at the window's coordinates: its own decision, or the one that its reference names. */
  case Accepted(value: Json)
  /** A decision that another run holds for the window's input, recorded as this run's reference at the window's
    * coordinates. */
  case Reused(value: Json)
  /** No decision, for a window that is not expected: the annotation model decides. */
  case Undecided
  /** No decision, for an expected window: the job fails, and `compared` is what stood in the decision's place. */
  case Unmatched(compared: UnmatchedDecision)
}
/** What the read of an expected window compared with the window's input and did not take
  * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R13): the source's published generation;
  * the version of that generation's chain that governs the window (None: the chain is not whole, so no stored row was
  * compared); what the run of the governing version holds at the window's coordinates; how far that was verified for
  * the input; and whether the decision that was compared, the run's own or the one that its reference names, carries a
  * content hash. */
final case class UnmatchedDecision(generation: UUID,governingVersion: Option[Int],stored: UnmatchedDecision.Held,verified: UnmatchedDecision.Matched,contentKey: Boolean)
object UnmatchedDecision {
  /** The code with which a job fails at an expected window that has no decision (the same specification, U7.R13).
    * The failure is of the window and not of the attempt: every attempt reads the same stored rows and fails at the
    * same window, so the code is terminal ([[FailureRecord.terminal]]). */
  val code="annotation-decision-unmatched"
  /** What a run holds at a window's coordinates: a decision of its own, a reference, or nothing. `word` names it in
    * the worker's line of an unmatched window. */
  enum Held(val word: String) {
    case Own extends Held("own")
    case Reference extends Held("reference")
    case Nothing extends Held("none")
  }
  /** How far what a run holds was verified for the input. `Nothing`: the stored input hash, of the run's own decision
    * or of its reference, is not the one computed for that run and the input. `Input`, of a reference: its own input
    * hash is that one, and what it names is no decision verified for the input. `Named`, of a reference: the decision
    * that it names is verified for the input as well, and does not hold the output that the reference recorded.
    * `word` names it in the worker's line of an unmatched window. */
  enum Matched(val word: String) {
    case Input extends Matched("input")
    case Named extends Matched("named")
    case Nothing extends Matched("none")
  }
}
/** What a job reads of its source's publication at the beginning of phase W ([[IndexCheckpoints.publishedContent]]):
  * the published generation, its revision, and the number of that revision's messages. A window of the claim's
  * revision is ''of published content'' when every fragment of it is of one of those messages (a message's position
  * is below `messages`). */
final case class PublishedContent(generation: UUID,revision: Int,messages: Int) {
  /** Whether `window`, a window of the claim's revision, is of published content. */
  def covers(window: ProblemPassages.Window): Boolean = window.fragments.forall(_.messagePosition<messages)
}
/** The slot of a key holds accepted work for another input, e.g. an embedding part grouped under another batch size. */
final class CheckpointInputMismatch extends DomainError("internal","checkpoint identity mismatch")
/** The accepted work of a claimed job's run and the ledger of its annotation calls. Each operation that writes is
  * one atomic unit of work ([[SessionArchive]], ''Units of work, and the store's failures''): it takes effect whole or
  * not at all.
  *
  * '''Failures of the store.''' A failure of the store itself is a [[StorageFailure]]. After one of the class
  * [[StorageFailureClass.ConflictWithWriter]] (another writer committed first), [[StorageFailureClass.DeadlineExceeded]]
  * (the unit ran longer than the store lets one last) or [[StorageFailureClass.UnitTooLarge]] (an accepted value
  * larger than the store lets one unit change) nothing of the operation exists: no authorization was reserved (the
  * ledger's numbers stay dense), no answer recorded, no work stored or removed. An operation refused for another
  * writer is made again by its caller as it is, with the answer it holds, and then does what it would have done: no
  * model is called again for it. After any other failure the operation may have taken effect: its caller does not
  * make it again in place, and the job's next attempt reads what was written (accepted work is immutable and is
  * found by `windowWork` and `windowDecision`; a reservation that was made stays spent).
  *
  * '''What is kept.''' A decision (the stage Annotation) is kept as long as its job. An embedding part is kept while
  * its run can present a claim, and a store may remove it once the run has ''ended'': its job was given another run (a
  * Complete job's retry, a confirmed owner rebuild), or is Complete (the run's generation was published), or is Failed
  * at a revision below its source's head (superseded, or failed before its source moved on: no claim and no retry takes
  * such a job). A run whose job is Queued or Running under it, or Failed at its source's head (a retry keeps the run),
  * has not ended; a run that has ended stays ended. A reference is kept as long as the run that holds it has not ended,
  * and with it the checkpoint it names: an embedding part that such a reference names is not removed, and a reference
  * to an embedding part goes only with that part. A reference to a decision is kept as long as its job, as a decision
  * is: `windowDecision` reads what runs that have ended hold, their own decisions and their references. A store
  * removes what may go in its retirement
  * ([[SessionArchive.retire]], [[StorageMaintenance.retire]]), and a run reads nothing of it afterwards: every read
  * here is under a current claim, which an ended run never has again. */
trait IndexCheckpoints {
  /** An authorization for one annotation call of the whole window (`indexing.annotationContinuations` off): a ledger
    * reserved for another input is an internal fault. */
  def reserveAnnotation(claim: Claim,key: CheckpointKey): AnnotationReservation
  def rejectAnnotation(claim: Claim,key: CheckpointKey,attempt: Int,reason: String): Int
  /** An authorization for one annotation call of the window with continuations on (ANNOT2): a ledger reserved for another
    * input fails `annotation-input-changed`; `prefix`: the window has committed kept parts, so the claim's revision must be
    * the head. A request for the whole window ends any earlier chain of it. */
  def reserveAnnotation(claim: Claim,key: CheckpointKey,prefix: Boolean): AnnotationReservation
  def rejectAnnotation(claim: Claim,key: CheckpointKey,attempt: Int,reason: String,prefix: Boolean): Int
  /** Before a window's first authorization (ANNOT2): the ledger's exhaustion, else the window's partial with what
    * validates it, else none. A ledger reserved for another input fails `annotation-input-changed`. */
  def loadPartial(claim: Claim,key: CheckpointKey): PartialLoad
  /** Deletes the window's partial and clears its active chain. */
  def discardPartial(claim: Claim,key: CheckpointKey): Unit
  /** Records the reservation's answer as kept and stores the window's kept parts; returns the epoch's non-final answers.
    * Committed, it is progress of the attempt. */
  def continueAnnotation(claim: Claim,key: CheckpointKey,attempt: Int,partial: AnnotationPartial): Int
  /** Stores the window's complete decision with the accepting reservation's continuations and deletes the window's
    * partials. Committed, it is progress of the attempt. */
  def acceptAnnotation(claim: Claim,key: CheckpointKey,attempt: Int,continuations: Int,value: Json): Unit
  /** The run's accepted work at the key's coordinates: its own checkpoint, or the checkpoint its reference names. A
    * reference is read when it was recorded for the key's input, the checkpoint it names holds the output it
    * recorded, and that checkpoint is accepted work for the key's input. The last is shown by the key's content hash,
    * when the key carries one and the named checkpoint's is equal. Else, for a decision in a store where a second
    * embedding space of the claim's annotation identity (its profile's policy and descriptor) is registered, it is
    * shown when the named checkpoint is a decision (accepted work of the stage Annotation at part 0) that is verified
    * for the key's input, which the key carries: its job is of the claim's session and of a registered profile of the
    * claim's annotation identity, and its stored input hash is the one computed again for the run that holds it
    * ([[PublishedDecisions]]). A reference recorded for another input is a [[CheckpointInputMismatch]]; one that
    * fails either of the other two checks is an `internal` fault. Where no second embedding space is registered the
    * content hash's check is the only one, and a key without a content hash reads whatever its reference names. So it
    * is in the store on ClickHouse in either state. That store records a reference by the key's content hash alone,
    * to work of a job of the claim's own profile ([[windowWork]]), and it has not built the reads of the state with
    * a second embedding space (slice A3-4 of its design): there its read of a window's decision is refused
    * ([[windowDecision]]), so no job's run comes to record a reference to a decision in that state. A reference
    * that a run recorded before the second space was registered, or that [[windowWork]] records there for a caller
    * of its own, is read by its content hash as before, and by a key without a content hash whatever it names,
    * where the two other stores verify the named decision. */
  def checkpoint(claim: Claim,key: CheckpointKey): Option[Json]
  /** Stores accepted work; an annotation window's (continuations off) also deletes the job's partials and chain markers of
    * that window, which a run with continuations on may have left. Committed, it is progress of the attempt. */
  def checkpoint(claim: Claim,key: CheckpointKey,value: Json): Unit
  /** Phase W's read: the run's accepted work at the key's coordinates, else (ingest-limits spec §5.4) the output another
    * run of the claim's source and profile accepted for the key's content hash, the published generation's run first,
    * recorded as this run's reference at the key's coordinates; a confirmed owner rebuild's run takes no other run's work.
    * The publication never reads this way.
    *
    * Reuse: work that another run accepted is taken instead of a model call when its input is the same content, by the
    * key's content hash; a key without a content hash is never reused. A decision's key carries one
    * (`IndexCheckpoints.annotation`: the profile, the window's source fragments with their message positions and the
    * passage carried into the window). An embedding part's key carries none (`IndexCheckpoints.embedding`), so a run
    * takes another run's decision and never its embedding part: a run embeds what it publishes, and its parts go once it
    * has ended (''What is kept''). PostgreSQL refuses the lookup for an embedding key that carries a content hash
    * (`internal`). Among several the published generation's is taken first (one
    * accepted by the run of a version of the published lineage up to the published one, or one that the run of that
    * lineage's root took by reference), then the newest revision's. The reference names the exact checkpoint and the
    * output it held when it was taken; every later read of the run at these coordinates (`checkpoint`: a resumed job's,
    * the publication's) answers that output, and one that no longer finds it there is an `internal` fault, never another
    * lookup or a model call.
    *
    * It is the same for every key and in every store. A window's decision has a read of its own, [[windowDecision]],
    * which is this one where no second embedding space of the claim's annotation identity is registered. */
  def windowWork(claim: Claim,key: CheckpointKey): Option[WindowWork]
  /** Phase W's read of a window's decision (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md,
    * U7.R10, U7.R11): `key` is the decision's key (`IndexCheckpoints.annotation`: the window's index, and the input
    * that it was made from), and `published` is the caller's word that the window is of published content
    * ([[publishedContent]]), which the store does not examine. One unit of work under the claim's authority. A key
    * that is no decision's is an `internal` fault.
    *
    * The claim's ''annotation identity'' is its profile's policy and descriptor: registered profiles of one annotation
    * identity differ in the embedding space alone. '''Where no profile of the claim's annotation identity is
    * registered on another embedding space than the claim's, this read is [[windowWork]] and nothing else''', whatever
    * `published` says and whatever rows are stored: `Accepted`, `Reused` or `Undecided`.
    *
    * Where one is registered, the first of these that holds a decision answers.
    *  1. ''The run's accepted work'' at the window's coordinates ([[checkpoint]]): `Accepted`. A confirmed owner
    *     rebuild's run is asked nothing else: it takes no other run's work.
    *  2. ''The published decision'', for a job ''of another space'' and for no other: the source's published
    *     generation is of a registered profile of the claim's annotation identity on another embedding space than
    *     the claim's. The ''chain'' of that generation is the generation itself when it has no lineage version, and
    *     otherwise the versions of its lineage up to it; a version's run holds the decisions of the windows from its
    *     parent's last window on (a root's, and a generation's without a lineage, from window 0), and the version
    *     that ''governs'' a window is the greatest of those that begin at or before it. The published decision is
    *     the one that the run of the governing version holds for the input at the window. It exists only for a chain
    *     that is ''whole'': versions 0 to the published one without a gap, each of the published generation's source
    *     and profile with its run, its job and its revision's binding and digest, each above 0 with the version below
    *     as its parent, and beginning no earlier than that one.
    *  3. For a window that is not of published content: the decision that ''a run which this run continues'' holds
    *     for the input at the window, the nearest such run first. A run continues the run that a start's retargeting
    *     recorded for it ([[ArchiveLifecycle.start]]), and the runs which that one continues; none is asked twice.
    *  4. For a window that is not ''expected'' (expected: of published content, of a job of another space): ''by
    *     content hash'', when the key carries one. A candidate is a decision (accepted work of the stage Annotation
    *     at part 0), other than the run's own, of a job of the claim's source under a registered profile of the
    *     claim's annotation identity, whose content hash is the key's for a job of the claim's profile, and for a job
    *     of another profile the one of the key's input under that job's profile. The candidates are asked in
    *     [[windowWork]]'s order. One of the claim's own profile is taken as `windowWork` takes it; one of another
    *     profile is taken only when it is verified for the input, and is passed over for the next one otherwise.
    *
    * A decision taken at 2 to 4 is recorded as the run's reference at the window's coordinates, as `windowWork`
    * records one, and answered `Reused`: the reference names the decision itself, never a reference through which it
    * was reached. With no decision an expected window answers `Unmatched`, with what the published generation's chain
    * held in its place, and any other window `Undecided`.
    *
    * A run ''holds a decision for an input at a window'' in one of two ways. Its own decision there, when that is
    * ''verified'' for the input: its job is of the claim's source and of a registered profile of the claim's
    * annotation identity, and its stored input hash is the one computed again for the run that holds it, from that
    * run, its job's profile, its job's revision and the input ([[checkpoint]]). Or, when it has no decision of its
    * own there, its reference there: the reference's input hash is the one computed for the holding run and the
    * input, and what it names is a decision that holds the output which the reference recorded and that is verified
    * for the input; the decision held is the named one. In every other case the run holds none there: a decision of
    * its own that is not verified is never passed over for a reference. No content hash is read for it, so a decision
    * that has none is held like one that has.
    *
    * So published content keeps its published decisions: for an expected window nothing but the run's own accepted
    * work and the published decision is taken, and a run that the job continues and the content hash give a decision
    * only where the publication has none to give.
    *
    * The store on ClickHouse has the read of the state with one embedding space and nothing of the rule for a second
    * one: where a profile of the claim's annotation identity is registered on another embedding space than the
    * claim's it refuses the read (`chronicle.storage.clickhouse.NotBuilt`, slice A3-4 of its design), in the unit
    * that would record a reference too, and writes nothing. It never answers there as with one space. A claim that
    * is not current, and then a key that is no decision's, are refused first, as in every store. */
  def windowDecision(claim: Claim,key: CheckpointKey,published: Boolean): WindowDecision
  /** What a job reads of its source's publication at the beginning of phase W (the same specification, U7.R13): the
    * published generation of the claim's source, when it is of a registered profile of the claim's annotation
    * identity and the claim's revision ''continues'' its revision, which is the same revision, or revisions of one
    * epoch of which the published one holds no more messages. None otherwise, and for a confirmed owner rebuild's
    * run, which takes nothing of a publication. A generation of the claim's own profile is answered like one of
    * another embedding space: whether the claim's job is of another space is the store's to tell
    * ([[windowDecision]]). One unit of work under the claim's authority; it writes nothing. Every store answers it
    * whatever spaces are registered: the one on ClickHouse too, where no run is a confirmed owner rebuild's yet
    * (slice A5 of its design). */
  def publishedContent(claim: Claim): Option[PublishedContent]
  /** Removes the accepted work (own checkpoints and references) of one window and stage of the claimed run while the claim is current; a corrupt part is an internal fault and keeps all. Returns the number of parts removed. */
  def discardCheckpoints(claim: Claim,stage: IndexingStage,window: Int): Int
}
object IndexCheckpoints {
  val identity="accepted-index-work-v2"
  /** The identity of a decision's content hash: by its profile and input. */
  val windowReuse="window-reuse-v1"
  def hash(value: Json): String = Wire.hash(value.noSpacesSortKeys)
  /** The key of accepted work for `input` at coordinates of the run `run` of a job of `profile` whose revision has the
    * binding id `binding` and the snapshot digest `digest`: its input hash binds the run, the profile, the revision,
    * the algorithm's identity and the input. By values, so that one function computes the key of a claim's own work
    * and the input hash that a stored run of any job computed for an input, if that run ever met it
    * ([[PublishedDecisions.verified]]). */
  def key(run: UUID,profile: String,binding: UUID,digest: String,stage: IndexingStage,window: Int,part: Int,algorithm: String,input: Json): CheckpointKey =
    new CheckpointKey(stage,window,part,hash(Json.arr(Json.fromString(identity),Json.fromString(run.toString),Json.fromString(profile),
      Json.fromString(binding.toString),Json.fromString(digest),Json.fromString(algorithm),input)),None,input)
  /** The key of the claim's own work: of its run, its profile and its revision. */
  def key(claim: Claim,stage: IndexingStage,window: Int,part: Int,algorithm: String,input: Json): CheckpointKey =
    key(claim.runId,claim.profile,claim.revisionBinding.id,claim.snapshot.digest,stage,window,part,algorithm,input)
  /** A window's decision for `input` (its source and carry): equal inputs carry equal positions and texts. */
  def annotation(claim: Claim,window: Int,input: Json): CheckpointKey =
    key(claim,IndexingStage.Annotation,window,0,ProblemPassages.identity,input).copy(contentHash=Some(content(claim.profile,input)))
  /** The content hash of a decision for `input` under `profile`: what a job of that profile stores a decision for
    * this input with. */
  def content(profile: String,input: Json): String = hash(Json.arr(Json.fromString(windowReuse),Json.fromString(profile),input))
  /** An embedding part of a window's pieces: the embedder sees the space's document prefix and the texts only. Its key
    * carries no content hash: no run takes another run's embedding part, so a part has no reader but its own run. */
  def embedding(claim: Claim,window: Int,part: Int,space: String,batch: List[Chunk]): CheckpointKey =
    key(claim,IndexingStage.Embedding,window,part,space,CheckpointJson.chunks(batch))
  private[chronicle] def verified(row: ResultSet): Json = {
    val value=Sql.json(row,"value")
    Check(row.getString("output_hash")==hash(value),"internal","corrupt checkpoint output")
    value
  }
  private def stored(c: Connection,claim: Claim,key: CheckpointKey): Option[(String,Json)] =
    Sql.one(c,"SELECT input_hash,output_hash,value FROM ch_index_checkpoints WHERE job_id=? AND run_id=? AND stage=? AND window_ordinal=? AND part=?",coordinates(claim,key)*)(row => (row.getString("input_hash"),verified(row)))
  private def coordinates(claim: Claim,key: CheckpointKey): List[Sql.Param] = List(claim.jobId,claim.runId,key.stage.toString,key.window,key.part)
  /** The checkpoint the run's reference at the key's coordinates names by its full key, with the output it accepted.
    * Three checks: the reference was recorded for the key's input (otherwise the window's input has changed); the
    * named checkpoint holds the output that the reference recorded; and the named checkpoint is accepted work for the
    * key's input ([[PublishedDecisions.names]]): by the key's content hash, or, for a decision where a second
    * embedding space of the claim's annotation identity is registered, because it is a decision (accepted work of
    * stage Annotation at part 0: [[PublishedDecisions.decision]]) that is verified for the key's input
    * ([[PublishedDecisions.verified]]). A reference that passes neither of the last two is an `internal` fault. */
  private def referenced(c: Connection,claim: Claim,key: CheckpointKey): Option[Json] =
    Sql.one(c,"""SELECT r.input_hash,r.output_hash AS accepted,r.source_job,r.source_run,r.source_stage,r.source_window,r.source_part,k.input_hash AS named_input,k.output_hash,k.content_hash,k.value FROM ch_index_checkpoint_refs r
      LEFT JOIN ch_index_checkpoints k ON k.job_id=r.source_job AND k.run_id=r.source_run AND k.stage=r.source_stage AND k.window_ordinal=r.source_window AND k.part=r.source_part
      WHERE r.job_id=? AND r.run_id=? AND r.stage=? AND r.window_ordinal=? AND r.part=?""",coordinates(claim,key)*) { row =>
      if(row.getString("input_hash")!=key.inputHash) throw new CheckpointInputMismatch
      def named: Option[PublishedDecisions.Stored] = PublishedDecisions.decision(row.getObject("source_job",classOf[UUID]),row.getObject("source_run",classOf[UUID]),row.getString("source_stage"),
        row.getInt("source_window"),row.getInt("source_part"),row.getString("named_input"))
      Check(Option(row.getString("output_hash")).contains(row.getString("accepted")) &&
        PublishedDecisions.names(key,Option(row.getString("content_hash")),PublishedDecisions.secondSpace(c,claim.profile),
          named.exists(PublishedDecisions.verified(PublishedDecisions.asking(c),claim.sessionId,claim.profile,PublishedDecisions.noCandidates,_,key.input))),
        "internal","checkpoint reference does not name its accepted output")
      verified(row)
    }
  private[chronicle] def read(c: Connection,claim: Claim,key: CheckpointKey): Option[Json] = stored(c,claim,key) match {
    case Some((input,value)) =>
      if(input!=key.inputHash) throw new CheckpointInputMismatch
      Some(value)
    case None => referenced(c,claim,key)
  }
  private[chronicle] def write(c: Connection,claim: Claim,key: CheckpointKey,value: Json): Unit = {
    Check(Sql.one(c,"SELECT 1 FROM ch_index_checkpoint_refs WHERE job_id=? AND run_id=? AND stage=? AND window_ordinal=? AND part=?",coordinates(claim,key)*)(_ => ()).isEmpty,"internal","checkpoint coordinates hold a reference")
    // NULLIF: no content hash (work keyed by `key` alone) is stored as NULL, never reused.
    Sql.exec(c,"INSERT INTO ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part,input_hash,output_hash,value,content_hash) VALUES(?,?,?,?,?,?,?,?,NULLIF(?,'')) ON CONFLICT DO NOTHING",
      (coordinates(claim,key)++List[Sql.Param](key.inputHash,hash(value),value.noSpaces,key.contentHash.getOrElse("")))*)
    Check(stored(c,claim,key).exists((input,stored) => input==key.inputHash && hash(stored)==hash(value)),"internal","immutable checkpoint output mismatch")
  }
  /** An own checkpoint another run accepted, by its full key. */
  private[chronicle] final case class Reusable(job: UUID,run: UUID,stage: IndexingStage,window: Int,part: Int,outputHash: String,value: Json)
  /** The own checkpoint of the source's jobs of `profile` under `content` and `stage` that a run other than `excluded`
    * accepted: first one the published lineage accepted (ingest-limits spec §5.6.3) — its own run is a version of the
    * published lineage, or the lineage's root (the published generation itself when it has no version) referenced it —,
    * then the newest revision's. An incremental version's windows before its cut were accepted by the lineage's earlier
    * runs, so a later run (a full republication too) keeps the published content even after a rebuild accepted other work
    * for the same input. A version's reference needs no check of its own: it took a checkpoint the lineage had accepted
    * by then (own run or root), or the first of an unchanged candidate set in this order. Each candidate costs two index
    * probes (`ch_generations_run`, `ch_index_checkpoint_refs_referrer`), never its referrers or the lineage's length.
    * Never a reference itself, never the run's own (`discard` deletes those). */
  private[chronicle] def reusable(c: Connection,sessionId: UUID,profile: String,excluded: (UUID,UUID),stage: IndexingStage,content: String): Option[Reusable] = {
    val query=reusableQuery(sessionId,profile,excluded,stage,content)
    Sql.one(c,query.sql,query.args*) { row =>
      Reusable(row.getObject("job_id",classOf[UUID]),row.getObject("run_id",classOf[UUID]),stage,row.getInt("window_ordinal"),row.getInt("part"),row.getString("output_hash"),verified(row))
    }
  }
  /** `reusable`'s statement. */
  private[chronicle] def reusableQuery(sessionId: UUID,profile: String,excluded: (UUID,UUID),stage: IndexingStage,content: String): ReadSources.Query =
    ReadSources.Query("""WITH published AS (SELECT p.id,p.lineage,p.lineage_version,root.run_id AS root_run FROM ch_sources s JOIN ch_generations p ON p.id=s.published
        JOIN ch_generations root ON root.id=CASE WHEN p.lineage_version IS NULL THEN p.id ELSE p.lineage END WHERE s.id=?)
      SELECT k.job_id,k.run_id,k.window_ordinal,k.part,k.output_hash,k.value FROM ch_index_checkpoints k JOIN ch_jobs j ON j.id=k.job_id
      WHERE k.content_hash=? AND k.stage=? AND j.session_id=? AND j.profile=? AND (k.job_id,k.run_id)<>(?,?)
      ORDER BY (EXISTS(SELECT 1 FROM published p JOIN ch_generations g ON g.run_id=k.run_id AND (g.id=p.id OR (p.lineage_version IS NOT NULL AND g.lineage=p.lineage AND g.lineage_version<=p.lineage_version)))
        OR EXISTS(SELECT 1 FROM published p JOIN ch_index_checkpoint_refs r ON r.run_id=p.root_run AND r.source_job=k.job_id AND r.source_run=k.run_id AND r.source_stage=k.stage
          AND r.source_window=k.window_ordinal AND r.source_part=k.part)) DESC,
        j.revision DESC,k.job_id,k.run_id,k.window_ordinal,k.part LIMIT 1""",
      List(sessionId,content,stage.toString,sessionId,profile,excluded._1,excluded._2))
  /** A run of a confirmed owner rebuild (a member of its cohort): the operator asked for the selected revisions to be
    * annotated and embedded again, so it never takes another run's accepted work (it resumes from its own). */
  private[chronicle] def rebuilding(c: Connection,claim: Claim): Boolean =
    Sql.one(c,"SELECT 1 FROM ch_reindex_members WHERE job_id=? AND run_id=? LIMIT 1",claim.jobId,claim.runId)(_ => true).nonEmpty
  /** Phase W on a miss (the caller found neither an own checkpoint nor a reference at the key's coordinates in the same
    * transaction): the reusable work for the key's content hash, recorded as the run's reference there; nothing for a
    * rebuild's run. An embedding key that carries a content hash is an internal fault: a reference recorded for it could
    * name a part that a removal has selected, and `removeEnded` rests on no new reference to an embedding part. */
  private[chronicle] def reuse(c: Connection,claim: Claim,key: CheckpointKey): Option[Json] = {
    Check(key.stage!=IndexingStage.Embedding || key.contentHash.isEmpty,"internal","an embedding part is never taken from another run")
    key.contentHash.filterNot(_ => rebuilding(c,claim)).flatMap(reusable(c,claim.sessionId,claim.profile,(claim.jobId,claim.runId),key.stage,_)).map { found =>
      Sql.exec(c,"INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
        (coordinates(claim,key)++List[Sql.Param](key.inputHash,found.job,found.run,found.stage.toString,found.window,found.part,found.outputHash))*)
      found.value
    }
  }
  /** The read of a window's decision (the port's `windowDecision`), in the caller's transaction and under its
    * authority. Where no second embedding space of the claim's annotation identity is registered it is `read` and
    * `reuse`, the two calls of `windowWork`, and of [[PublishedDecisions]] that one question alone is asked: nothing
    * of a publication, of a run that the run continues or of another profile is read, and nothing is written that
    * `windowWork` would not write in the same state. Where one is registered the read is that module's. */
  private[chronicle] def decision(c: Connection,claim: Claim,key: CheckpointKey,published: Boolean): WindowDecision = {
    Check(key.stage==IndexingStage.Annotation && key.part==0,"internal","a window's decision is read by a decision's key")
    if(PublishedDecisions.secondSpace(c,claim.profile)) PublishedDecisions.read(c,claim,key,published,PublishedDecisions.noCandidates)
    else read(c,claim,key).map(WindowDecision.Accepted(_)).orElse(reuse(c,claim,key).map(WindowDecision.Reused(_))).getOrElse(WindowDecision.Undecided)
  }
  /** A corrupt part is a fault, never discarded with the rest. */
  private[chronicle] def discard(c: Connection,claim: Claim,stage: IndexingStage,window: Int): Int = {
    Check(stage!=IndexingStage.Publication && window>=0,"internal","invalid checkpoint window")
    Sql.rows(c,"SELECT output_hash,value FROM ch_index_checkpoints WHERE job_id=? AND run_id=? AND stage=? AND window_ordinal=? FOR UPDATE",claim.jobId,claim.runId,stage.toString,window)(verified)
    Sql.exec(c,"DELETE FROM ch_index_checkpoint_refs WHERE job_id=? AND run_id=? AND stage=? AND window_ordinal=?",claim.jobId,claim.runId,stage.toString,window)+
      Sql.exec(c,"DELETE FROM ch_index_checkpoints WHERE job_id=? AND run_id=? AND stage=? AND window_ordinal=?",claim.jobId,claim.runId,stage.toString,window)
  }
  /** What one removal unit did: the embedding parts it removed, the references to them it removed, and the parts it
    * selected and passed over because another transaction held a reference that names them. */
  private[chronicle] final case class Removed(parts: Int,references: Int,passedOver: Int)
  /** A run has ended (the port's ''What is kept''), of the stored rows: `job` names a row of ch_jobs, `source` the row
    * of ch_sources joined to it, `run` the run of the row in question. Once true it is never false again: no statement
    * writes an earlier run into a job, a Complete job leaves that state only with a new run, and a source's head only
    * grows while nothing changes a Failed job below it. So a statement that finds a run ended on its snapshot acts on
    * that without a lock on the job or the source, and no claim reads the run's embedding parts meanwhile or
    * afterwards. Its decisions a claim of another run does read, by reference, and they are kept as long as the job. */
  private def ended(job: String,source: String,run: String): String =
    s"($job.run_id<>$run OR $job.state='Complete' OR ($job.state='Failed' AND $job.revision<$source.revision))"
  /** The statement of a removal unit; `scope` narrows the parts it selects. `parts`: at most the bound (the parameter)
    * of embedding parts of ended runs that no reference of a run that has not ended names, in the order of the index
    * ch_index_checkpoints_embedding. What cannot be decided counts as not ended: the part of a job without its source
    * row is not selected (the inner joins), and a reference whose job has no source row keeps the part it names
    * (`rs.id IS NOT NULL` under `IS NOT TRUE`, over the outer joins). `refs`: the references that name those parts.
    * Both lock their rows and pass by a row that another transaction holds (SKIP LOCKED), so the statement waits for no
    * row lock: not for a purge inside its cascade, whose order is PostgreSQL's. `doomed`: the parts every reference to
    * which is in `refs`; a part with a reference that could not be locked is passed over with all its references. The
    * two deletions remove the doomed parts and exactly the references that name them. The foreign key from a reference
    * to its part is checked at the statement's end, after both: it finds a row only where a reference was committed
    * after the statement's snapshot (a process of an earlier release records one), and the statement then fails whole.
    * The three numbers are [[Removed]]'s. */
  private def removal(scope: String): String = s"""WITH parts AS MATERIALIZED (
      SELECT k.job_id,k.run_id,k.window_ordinal,k.part
      FROM ch_index_checkpoints k JOIN ch_jobs j ON j.id=k.job_id JOIN ch_sources s ON s.id=j.session_id
      WHERE k.stage='Embedding'$scope
        AND ${ended("j","s","k.run_id")}
        AND NOT EXISTS(SELECT 1 FROM ch_index_checkpoint_refs r LEFT JOIN ch_jobs rj ON rj.id=r.job_id
            LEFT JOIN ch_sources rs ON rs.id=rj.session_id
          WHERE r.source_job=k.job_id AND r.source_run=k.run_id AND r.source_stage=k.stage
            AND r.source_window=k.window_ordinal AND r.source_part=k.part
            AND (rs.id IS NOT NULL AND ${ended("rj","rs","r.run_id")}) IS NOT TRUE)
      ORDER BY k.job_id,k.run_id,k.window_ordinal,k.part LIMIT ? FOR UPDATE OF k SKIP LOCKED),
    refs AS MATERIALIZED (
      SELECT r.job_id,r.run_id,r.window_ordinal,r.part,r.source_job,r.source_run,r.source_window,r.source_part
      FROM ch_index_checkpoint_refs r JOIN parts d ON r.source_job=d.job_id AND r.source_run=d.run_id
        AND r.source_window=d.window_ordinal AND r.source_part=d.part
      WHERE r.source_stage='Embedding' FOR UPDATE OF r SKIP LOCKED),
    doomed AS MATERIALIZED (
      SELECT d.* FROM parts d WHERE NOT EXISTS(SELECT 1 FROM ch_index_checkpoint_refs r
        WHERE r.source_job=d.job_id AND r.source_run=d.run_id AND r.source_stage='Embedding'
          AND r.source_window=d.window_ordinal AND r.source_part=d.part
          AND NOT EXISTS(SELECT 1 FROM refs x WHERE x.job_id=r.job_id AND x.run_id=r.run_id
            AND x.window_ordinal=r.window_ordinal AND x.part=r.part))),
    unnamed AS (DELETE FROM ch_index_checkpoint_refs r USING refs x, doomed d
      WHERE r.job_id=x.job_id AND r.run_id=x.run_id AND r.stage='Embedding'
        AND r.window_ordinal=x.window_ordinal AND r.part=x.part
        AND x.source_job=d.job_id AND x.source_run=d.run_id
        AND x.source_window=d.window_ordinal AND x.source_part=d.part RETURNING 1),
    removed AS (DELETE FROM ch_index_checkpoints k USING doomed d
      WHERE k.job_id=d.job_id AND k.run_id=d.run_id AND k.stage='Embedding'
        AND k.window_ordinal=d.window_ordinal AND k.part=d.part RETURNING 1)
    SELECT (SELECT count(*) FROM removed),(SELECT count(*) FROM unnamed),
      (SELECT count(*) FROM parts)-(SELECT count(*) FROM doomed)"""
  private val removalOfEveryRun=removal("")
  private val removalOfOneRun=removal(" AND k.job_id=? AND k.run_id=?")
  /** `removeEnded`'s statement. */
  private[chronicle] def removalQuery(run: Option[(UUID,UUID)],bound: Int): ReadSources.Query = run match {
    case None => ReadSources.Query(removalOfEveryRun,List(bound))
    case Some((job,of)) => ReadSources.Query(removalOfOneRun,List(job,of,bound))
  }
  /** One removal unit, the only statement of its transaction (the caller's, on `Database.maintenance`): at most `bound`
    * embedding parts of ended runs with the references that name them, of every job or of the `run` (job, run) alone.
    * A unit that removes fewer parts than `bound` found no more or passed some over: its caller makes no further unit
    * then, and a later call takes what is left. A unit that fails has changed nothing. */
  private[chronicle] def removeEnded(c: Connection,run: Option[(UUID,UUID)],bound: Int): Removed = {
    val query=removalQuery(run,bound)
    Sql.one(c,query.sql,query.args*)(row => Removed(row.getInt(1),row.getInt(2),row.getInt(3))).get
  }
}
private[chronicle] object CheckpointJson {
  def chunks(values: List[Chunk]): Json = Json.arr(values.map(Wire.encode(Chunk.codecJson,_))*)
  def decision(value: ProblemPassages.Decision): Json = {
    def point(p: ProblemPassages.Point): Json = Json.obj("fragmentIndex"->Json.fromInt(p.fragmentIndex),"scalarOffset"->Json.fromInt(p.scalarOffset))
    Json.obj("parts"->Json.arr(value.parts.map { part =>
      val range=Json.obj("kind"->Json.fromString(part.kind.toString),"start"->point(part.start),"end"->point(part.end))
      if(part.kind==ProblemPassages.Kind.Context) range else range.deepMerge(Json.obj("continuePrevious"->Json.fromBoolean(part.continuePrevious),"summary"->Json.fromString(part.summary),"tags"->Json.arr(part.tags.map(Json.fromString)*)))
    }*))
  }
  def vectors(values: List[List[Double]]): Json = Json.arr(values.map(vector => Json.arr(vector.map(Json.fromDoubleOrNull)*))*)
  def vectors(value: Json): List[List[Double]] = value.as[List[List[Double]]].getOrElse(throw DomainError("internal","invalid embedding checkpoint"))
  def validateVectors(values: List[List[Double]],size: Int,dimensions: Int): Unit =
    Check(values.size==size && values.forall(v => v.size==dimensions && v.forall(_.isFinite) && v.exists(_!=0.0)),"model-output","invalid accepted embedding batch")
}
