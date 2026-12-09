package chronicle.storage.mongodb

import chronicle.{ClaimRule, IndexingStage, Jobs, ReadBudget}
import chronicle.api.{IndexingFailureStage, JobInfo, JobState}
import com.mongodb.client.model.{Aggregates, Filters}
import io.circe.Json
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.bson.{BsonBoolean, BsonDocument, BsonNull, BsonValue}
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Index, MongoFailure, Query, ReadUnit, Stored, WriteUnit}

/** A job as the store keeps it: queued by the head switch that made its revision the head, taken by a claim, changed
  * by the operations of its claims, ended by a failure's record, a newer revision or a publication.
  *
  * @param owner the owner of the job's source, which never changes
  * @param until the end of its lease while Running and of its hold while Queued, on the store's clock
  * @param error the code of its last recorded failure, [[JobDocs.ErrorChars]] characters at the most
  * @param failureStage the stage recorded with its last failure
  * @param waitingSince since when it waits, on the store's clock, and `bulk` its class (`JobClaims`); None only for a
  *                     job that a case planted without them, as an older release would have queued it
  * @param consecutive its failures in a row without progress
  * @param retryEpoch the budget epoch of its annotation ledger, by which the ledger and the kept parts of a window
  *                   are keyed. An owner's retry advances it */
private[mongodb] final case class StoredJob(id: UUID, source: UUID, owner: String, revision: Int, profile: String, state: JobState, fence: Long, run: UUID, attempts: Int,
  until: Option[Instant], error: Option[String], failureStage: Option[IndexingStage], completed: Int, total: Option[Int], indexingEpoch: Long, targetEpoch: Long,
  waitingSince: Option[Instant], bulk: Option[Boolean], consecutive: Int, retryEpoch: Long) {
  def unfinished: Boolean = state == JobState.Queued || state == JobState.Running
  /** The job as a status page shows a job that is kept as it is shown. */
  def info: JobInfo = JobInfo(id, source, revision, state, attempts, error, completed, total,
    failureStage.map(stage => IndexingFailureStage.parse(stage.toString).getOrElse(throw new IllegalStateException(s"a failure of the stage $stage has no stage of a status page"))))
  /** The job as a status page shows a Running job that its owner's indexing no longer admits
    * (`SessionReads.statuses`): as the record of its attempt will park it, Queued with the attempt given back and its
    * window counts cleared. */
  def parked: StoredJob = copy(state = JobState.Queued, attempts = math.max(attempts - 1, 0), completed = 0, total = None)
  /** Whether a status page shows the job parked under its owner's `indexing`: Running, and the indexing is off or
    * in another epoch than the job's attempt. */
  def parkedUnder(indexing: Indexing): Boolean = state == JobState.Running && (!indexing.allowed || indexingEpoch != indexing.epoch)
  /** The job as a status page shows it under its owner's `indexing`. */
  def shown(indexing: Indexing): JobInfo = (if (parkedUnder(indexing)) parked else this).info
  /** The job ended superseded (`Jobs.supersede`): Failed under a new fence, without a lease or a hold and without
    * the stage of a last failure. What is kept for its windows goes in the unit that ends it
    * ([[JobDocs.superseding]]). */
  def superseded: StoredJob = copy(state = JobState.Failed, error = Some(Jobs.supersededRevision), failureStage = None, fence = fence + 1, until = None)
  /** The job as the claim's rule reads it (`ClaimRule.Job`). */
  def ruled: ClaimRule.Job = ClaimRule.Job(id, source, revision, profile, state, attempts, until, indexingEpoch, total, waitingSince, bulk)
}

/** The jobs of the store, a document each under the job's id (`ch_jobs`), and the one object that writes them: the
  * ingest's head switch, the claims, the operations of a claimed job, the records of a failure, a publication's
  * switch and the start all change a job through [[put]], [[putLeased]], [[queued]], [[superseded]] and [[reseed]],
  * and through nothing else, so that a job's order keys and its costs always say what the job says.
  *
  * '''The document.''' Every field is always there (None is BSON's null); a time is microseconds since the epoch.
  *
  * | Field | Type | Holds |
  * |---|---|---|
  * | `_id` | text | the job's id |
  * | `source`, `owner`, `profile`, `run` | text | the source, its owner, the profile, the run |
  * | `revision`, `attempts`, `completed`, `consecutive` | int | the revision, the attempts charged, the completed windows, the failures in a row |
  * | `state` | text | `Queued`, `Running`, `Failed`, `Complete` |
  * | `fence`, `indexingEpoch`, `targetEpoch`, `retryEpoch` | long | the fence, the epochs of the last take, the budget epoch of the ledger |
  * | `until` | long or null | the end of the lease while Running, of the hold while Queued |
  * | `error`, `stage` | text or null | the code and the stage of the last recorded failure |
  * | `total` | int or null | the recorded window count |
  * | `waitingSince`, `bulk` | long or null, flag or null | since when it waits, and its class |
  * | `sized` | flag | an order key: Queued with a window count (`ClaimRule.sized`) |
  * | `since` | long | an order key: `waitingSince`, or the largest long for a job without one, which so orders last (`ClaimRule.waitingOrder`) |
  * | `cost`, `parkedCost` | long | what the job costs a status page as it is kept and as it is shown parked (`ReadBudget.bytes`) |
  *
  * '''The indexes.''' The store has no partial index, so each holds every job; a claim reads the ranges of the
  * Queued and the Running ones alone. A renewal and a progress report change no key of any.
  *  - [[Key]] (`source`, `revision`, `profile`; unique): one job for a source's revision and a profile, and a
  *    source's jobs ([[unfinished]]).
  *  - [[QueueToday]] (`state`, `profile`, `owner`, `source`): the Running jobs of the owners that a claim asks
  *    ([[running]]), the Queued candidates in today's order ([[today]]), and every unfinished job ([[Unfinished]]).
  *  - [[QueueWaiting]] (`state`, `profile`, `sized`, `bulk`, `since`, `source`): the Queued candidates of a step in
  *    the waiting order ([[waiting]]).
  *  - [[Owner]] (`owner`, `_id`): an owner's jobs in the order of their ids ([[owned]]), for a status page and for
  *    Activity.
  *
  * Text orders by its UTF-8 bytes on the server, which is the order of the canonical text of a source's id
  * (`ClaimRule.sourceOrder`) and the store's order of owners' ids ([[textOrder]]). */
private[mongodb] object JobDocs {
  /** The most characters of a job's error code: what the other stores keep of a failure's code (`code.take(64)`).
    * So a job's document is bounded by its owner's id and its profile's name. */
  val ErrorChars = 64
  /** The ids that one statement asks for ([[all]]). */
  val IdsAsked = 1000
  private val Id = "_id"
  private val Source = "source"
  private val Owned = "owner"
  private val Profile = "profile"
  private val Run = "run"
  private val Revision = "revision"
  private val Attempts = "attempts"
  private val Completed = "completed"
  private val Consecutive = "consecutive"
  private val State = "state"
  private val Fence = "fence"
  private val IndexingEpoch = "indexingEpoch"
  private val TargetEpoch = "targetEpoch"
  private val RetryEpoch = "retryEpoch"
  private val Until = "until"
  private val Error = "error"
  private val Stage = "stage"
  private val Total = "total"
  private val WaitingSince = "waitingSince"
  private val Bulk = "bulk"
  private val Sized = "sized"
  private val Since = "since"
  private val Cost = "cost"
  private val ParkedCost = "parkedCost"
  private def ascending(fields: String*): BsonDocument = Doc(fields.map(_ -> Doc.int(1))*)

  val Key: Index = Index("key", ascending(Source, Revision, Profile), unique = true)
  val QueueToday: Index = Index("queue_today", ascending(State, Profile, Owned, Source), unique = false)
  val QueueWaiting: Index = Index("queue_waiting", ascending(State, Profile, Sized, Bulk, Since, Source), unique = false)
  val Owner: Index = Index("owner", ascending(Owned, Id), unique = false)
  val collection: Collection = Collection("ch_jobs", Vector(Key, QueueToday, QueueWaiting, Owner))

  /** The store's order of text, in which a claim of today's order asks the owners by their ids
    * (`QueueSnapshot.ownerOrder`): the server's, by UTF-8 bytes. */
  val textOrder: Ordering[String] = Keys.textOrder

  /** The instant by which a unit judges the ends of leases and holds: just after the store's clock as the unit read
    * it. The clock has whole milliseconds, and so has every stored end (a unit's clock and whole seconds or a
    * delay), so a unit runs at some instant from its clock's reading to the next millisecond, and an end that equals
    * the reading is reached, and passed at every instant of that millisecond but its first. Judged a microsecond
    * after the reading, a hold whose end is the reading has ended and a lease whose end is the reading has too: a
    * lease of no seconds has ended for the next unit, while the clock stands, as in the in-memory archive. Every
    * unit of the storage that judges a lease or a hold judges it by this instant (the claim's rule takes it as its
    * `now`), and counts a new end from the clock's reading itself. */
  def judged(unit: ReadUnit): Instant = unit.now.plus(1L, ChronoUnit.MICROS)

  private def state(of: JobState): BsonValue = Doc.text(of.toString)
  private def text(value: Option[String]): Json = value.fold(Json.Null)(Json.fromString)
  /** What a job costs a status page (`SessionReads.statuses`), of the job as it is given: the read budget's measure
    * of the row that the page shows of it. */
  def cost(job: StoredJob): Long = {
    val shown = job.info
    ReadBudget.bytes(Json.obj("id" -> Json.fromString(shown.id.toString), "session_id" -> Json.fromString(shown.sessionId.toString), "revision" -> Json.fromInt(shown.revision),
      "state" -> Json.fromString(shown.state.toString), "attempts" -> Json.fromInt(shown.attempts), "error" -> text(shown.error), "failure_stage" -> text(shown.failureStage.map(_.toString)),
      "completed_windows" -> Json.fromInt(shown.completedWindows), "total_windows" -> shown.totalWindows.fold(Json.Null)(Json.fromInt)))
  }
  /** The order keys of a job: whether it is sized (`ClaimRule.sized`), and the time since which it waits, the largest
    * number for a job without one. */
  private def sized(job: StoredJob): Boolean = ClaimRule.sized(job.ruled)
  private def since(job: StoredJob): Long = job.waitingSince.fold(Long.MaxValue)(Doc.micros)
  private def document(job: StoredJob): BsonDocument = {
    require(job.error.forall(_.length <= ErrorChars), s"a job's error code has at most $ErrorChars characters")
    Doc(Id -> Doc.text(job.id.toString), Source -> Doc.text(job.source.toString), Owned -> Doc.text(job.owner), Profile -> Doc.text(job.profile), Run -> Doc.text(job.run.toString),
      Revision -> Doc.int(job.revision), Attempts -> Doc.int(job.attempts), Completed -> Doc.int(job.completed), Consecutive -> Doc.int(job.consecutive), State -> state(job.state),
      Fence -> Doc.long(job.fence), IndexingEpoch -> Doc.long(job.indexingEpoch), TargetEpoch -> Doc.long(job.targetEpoch), RetryEpoch -> Doc.long(job.retryEpoch),
      Until -> Doc.optional(job.until)(Doc.instant), Error -> Doc.optional(job.error)(Doc.text), Stage -> Doc.optional(job.failureStage)(stage => Doc.text(stage.toString)),
      Total -> Doc.optional(job.total)(Doc.int), WaitingSince -> Doc.optional(job.waitingSince)(Doc.instant), Bulk -> Doc.optional(job.bulk)(Doc.flag),
      Sized -> Doc.flag(sized(job)), Since -> Doc.long(since(job)),
      Cost -> Doc.long(cost(job)), ParkedCost -> Doc.long(cost(job.parked)))
  }
  /** The job of a document of the collection. A document that [[put]] did not write so is `stored-row`: one without a
    * field or with a field of another type, and one whose order keys are not those of its job, which the queue's
    * indexes would show a claim as another job than the document holds (the costs are held to their type: a status
    * page charges what the document says). */
  def job(document: BsonDocument): StoredJob = {
    val stored = Stored(collection.name, document)
    def broken(field: String): Nothing = throw MongoFailure.stored(collection.name, field)
    def id(field: String): UUID = {
      val text = stored.text(field)
      try UUID.fromString(text) match { case parsed if parsed.toString == text => parsed; case _ => broken(field) } catch { case _: IllegalArgumentException => broken(field) }
    }
    val bulk = document.get(Bulk) match {
      case flag: BsonBoolean => Some(flag.getValue)
      case _: BsonNull => None
      case _ => broken(Bulk)
    }
    val stage = stored.textOption(Stage).map(text => IndexingStage.values.find(_.toString == text).getOrElse(broken(Stage)))
    val job = StoredJob(id(Id), id(Source), stored.text(Owned), stored.int(Revision), stored.text(Profile), JobState.parse(stored.text(State)).getOrElse(broken(State)), stored.long(Fence), id(Run),
      stored.int(Attempts), stored.instantOption(Until), stored.textOption(Error), stage, stored.int(Completed), stored.intOption(Total), stored.long(IndexingEpoch), stored.long(TargetEpoch),
      stored.instantOption(WaitingSince), bulk, stored.int(Consecutive), stored.long(RetryEpoch))
    if (stored.flag(Sized) != sized(job)) broken(Sized)
    if (stored.long(Since) != since(job)) broken(Since)
    stored.long(Cost)
    stored.long(ParkedCost)
    job
  }

  /** Writes `job` whole in the place of the document of its id, with its order keys and its costs derived from it:
    * how every unit changes a job that it read. One document and [[Collection.entries]] index entries of its unit. */
  def put(unit: WriteUnit, job: StoredJob): Unit = collection.in(unit).put(document(job))
  /** Writes `job`, as [[put]] writes it, in the place of the document that its unit read as `leased`, only while
    * that document stands Running under the fence and the run it was read with and its lease has not ended by the
    * server's clock at this statement; whether it was written. That clock is the server's `$$NOW`, which moves on
    * while a unit runs, where the unit's own reading of it stays ([[judged]]); a lease is judged by it as `judged`
    * judges one by the reading: a lease whose end the clock has reached has ended. So a failure's record is written
    * (`SessionArchive`, ''Failure records''): only while the claim's job is Running under the claim's fence and run
    * with its lease not ended at the write itself. A statement that changed nothing is still a write that its unit
    * sent: the unit ends as one that wrote. One document and [[Collection.entries]] index entries of its unit at
    * the most. */
  def putLeased(unit: WriteUnit, leased: StoredJob, job: StoredJob): Boolean = {
    require(leased.id == job.id, "a job is written in the place of its own document")
    val fields = document(job)
    fields.remove(Id)
    val unended = Doc("$gt" -> Doc.array(List(Doc.text("$" + Until), Doc("$multiply" -> Doc.array(List(Doc("$toLong" -> Doc.text("$$NOW")), Doc.long(1000L)))))))
    collection.in(unit).update(Filters.and(Filters.eq(Id, leased.id.toString), Filters.eq(State, state(JobState.Running)), Filters.eq(Fence, Doc.long(leased.fence)),
      Filters.eq(Run, leased.run.toString), Filters.expr(unended)), Doc("$set" -> fields))
  }
  /** A job that a head switch queues, inserted. Its unit has read that its source's revision has no job of the
    * profile ([[unfinished]] and the head it switches from): a second one would fail the unit at the unique index. */
  def queued(unit: WriteUnit, job: StoredJob): Unit = {
    require(job.unfinished, "a queued job is unfinished")
    collection.in(unit).insert(document(job))
  }
  /** What ending `jobs` superseded writes, decided of the unit's state before the unit's first write: each job
    * Failed `superseded-revision` under a new fence, without a lease, a hold or the stage of a last failure
    * ([[StoredJob.superseded]]), and what the store keeps for its windows removed, within `bounds`
    * ([[CheckpointPorts.superseding]], [[CheckpointLimits.superseded]]). A document and [[Collection.entries]] index
    * entries for each job, and what the removal counts. A unit that can end many jobs admits these with everything
    * else it writes ([[UnitBounds.admit]]) and then runs them. */
  def superseding(unit: ReadUnit, jobs: Seq[StoredJob], bounds: CheckpointLimits): JobWrites = if (jobs.isEmpty) JobWrites.none else
    JobWrites(jobs.size.toLong, jobs.size.toLong * collection.entries, writing => jobs.foreach(job => put(writing, job.superseded))).and(CheckpointPorts.superseding(unit, jobs.map(_.id), bounds))
  /** Ends `jobs` superseded ([[superseding]]) in a unit that is bounded otherwise: the few unfinished jobs of one
    * source, or the job of one claim. */
  def superseded(unit: WriteUnit, jobs: Seq[StoredJob], bounds: CheckpointLimits): Unit = superseding(unit, jobs, bounds).write(unit)
  /** `reseedClaimOrder`'s writes: every unfinished job waits from `at` and is filed as bulk work when it was retried
    * (its ledger's budget epoch is above 0) or is a member of its owner's current rebuild, else as fresh work. Two uniform
    * updates, which change nothing else of a job; returns how many jobs were written and how many of them were
    * filed bulk. Its unit has counted the unfinished jobs, admitted them and read each ([[Unfinished]], [[count]],
    * [[QueueStart.reseed]]): the updates select by a job's fields, and would pass over a job without them. */
  def reseed(unit: WriteUnit, at: Instant, rebuilds: Vector[String]): (Long, Long) = {
    val retried = Filters.gt(RetryEpoch, Doc.long(0L))
    val fresh = Filters.lte(RetryEpoch, Doc.long(0L))
    val bulkWork = if (rebuilds.isEmpty) retried else Filters.or(retried, Filters.in(Id, rebuilds*))
    val freshWork = if (rebuilds.isEmpty) fresh else Filters.and(fresh, Filters.nin(Id, rebuilds*))
    def filed(bulk: Boolean): Long = collection.in(unit).updateAll(
      Filters.and(Unfinished.filter, if (bulk) bulkWork else freshWork),
      Doc("$set" -> Doc(WaitingSince -> Doc.instant(at), Since -> Doc.long(Doc.micros(at)), Bulk -> Doc.flag(bulk))))
    val bulk = filed(true)
    (bulk + filed(false), bulk)
  }

  def get(unit: ReadUnit, id: UUID): Option[StoredJob] = collection.in(unit).get(id.toString).map(job)
  /** The jobs of these ids that the store holds, in no order: [[IdsAsked]] ids a statement. */
  def all(unit: ReadUnit, ids: Seq[UUID]): Vector[StoredJob] =
    ids.distinct.grouped(IdsAsked).toVector.flatMap(group => read(unit, Query(Filters.in(Id, group.map(_.toString)*))))
  /** The jobs that `query` selects, in its order. */
  def read(unit: ReadUnit, query: Query): Vector[StoredJob] = collection.in(unit).all(query).map(job)
  /** How many jobs `query` selects, within its own bound of time. */
  def count(unit: ReadUnit, query: Query): Long = collection.in(unit).count(query.filter, query.within)
  /** What each job of `query` costs a status page under its owner's `indexing`, in the query's order: `parkedCost`
    * of a job that the page shows parked ([[StoredJob.parkedUnder]]), `cost` of every other. A projection: no job
    * is fetched, so a page charges what it shows before it fetches. */
  def costs(unit: ReadUnit, query: Query, policy: String => Indexing): Vector[Long] =
    collection.in(unit).all(query.projected(Doc(Owned -> Doc.int(1), State -> Doc.int(1), IndexingEpoch -> Doc.int(1), Cost -> Doc.int(1), ParkedCost -> Doc.int(1)))).map { document =>
      val stored = Stored(collection.name, document)
      val indexing = policy(stored.text(Owned))
      val parked = stored.text(State) == JobState.Running.toString && (!indexing.allowed || stored.long(IndexingEpoch) != indexing.epoch)
      stored.long(if (parked) ParkedCost else Cost)
    }
  private val unfinishedStates: Bson = Filters.in(State, JobState.Queued.toString, JobState.Running.toString)
  /** Every unfinished job of the store, Queued or Running, of every owner: through [[QueueToday]]. */
  val Unfinished: Query = Query(unfinishedStates).hinted(QueueToday.keys)
  /** The jobs of the sources of `owners`, of every state, in the order of their ids: through [[Owner]]. */
  def owned(owners: Seq[String]): Query = Query(Filters.in(Owned, owners*)).sorted(ascending(Id)).hinted(Owner.keys)
  def readable(owners: Vector[String], purged: Vector[String]): Query = {
    val query = owned(owners)
    if (purged.isEmpty) query else query.copy(filter = Filters.and(query.filter, Filters.nin(Source, purged*)))
  }
  /** The unfinished jobs of the source `source`, whose owner is `owner`, of every revision and profile: through
    * [[QueueToday]], the index that leads with a job's state, by the two unfinished states, the owner and the
    * source. So the read examines none of the source's finished jobs, however long the source's history is. A job
    * states its source's owner, and a source's owner does not change. No profile is named, so that a job of a
    * profile that is no longer registered is answered too: the server passes from the keys of one profile to those
    * of the next, and examines a few keys for each state and profile that an unfinished job of the store has. A
    * source has few unfinished jobs. */
  def unfinished(unit: ReadUnit, source: UUID, owner: String): Vector[StoredJob] =
    read(unit, Query(Filters.and(unfinishedStates, Filters.eq(Owned, owner), Filters.eq(Source, source.toString))).hinted(QueueToday.keys))

  /** The Running jobs of `profile` of the sources of `owners`, whole, at most `limit`: through [[QueueToday]]. */
  def running(unit: ReadUnit, profile: String, owners: Seq[String], purged: Boolean, limit: Int): Vector[StoredJob] =
    queue(unit, Query(Filters.and(Filters.eq(State, JobState.Running.toString), Filters.eq(Profile, profile), Filters.in(Owned, owners*))).hinted(QueueToday.keys), purged, limit)

  // Apply the server-side anti-join before the probe limit, without materializing a potentially large purge backlog.
  private def queue(unit: ReadUnit, query: Query, purged: Boolean, limit: Int): Vector[StoredJob] = if (!purged) read(unit, query.limited(limit)) else {
    val removed = "purgeMarker"
    val pipeline = Vector(Aggregates.`match`(query.filter)) ++ query.sort.map(Aggregates.sort) ++ Vector(
      Aggregates.lookup(PurgedSources.queue.name, Source, Id, removed), Aggregates.`match`(Filters.exists(s"$removed.0", false)),
      Aggregates.limit(limit), Aggregates.unset(removed))
    collection.in(unit).aggregate(pipeline, None).map(job)
  }
  /** What a Queued job of `profile` must be for a claim that asks `owners` to be offered it, as far as its own
    * document tells: of one of the owners, with attempts left, not held at `judged` (no hold, or one whose end
    * `judged` has reached), and of none of the sources `blocked` (those with a Running job of the profile, for which
    * it waits or which the claim ends first). */
  private def candidates(profile: String, owners: Seq[String], judged: Instant, blocked: Seq[UUID]): List[Bson] = List(Filters.eq(State, JobState.Queued.toString),
    Filters.eq(Profile, profile), Filters.in(Owned, owners*), Filters.lt(Attempts, Doc.int(Jobs.attemptLimit)), Filters.not(Filters.gt(Until, Doc.instant(judged))),
    Filters.nin(Source, blocked.map(_.toString)*))
  /** The first `limit` Queued candidates of `profile` in today's order, by owner and source: through
    * [[QueueToday]], whose order that is. `sized`: whether a job with a window count is offered (a claim without the
    * large-job permit passes such a job by, `ClaimRule.permitOnly`). */
  def today(unit: ReadUnit, profile: String, owners: Seq[String], judged: Instant, blocked: Seq[UUID], purged: Boolean, sized: Boolean, limit: Int): Vector[StoredJob] = {
    val permitted = if (sized) Nil else List(Filters.eq(Sized, Doc.flag(false)))
    queue(unit, Query(Filters.and((candidates(profile, owners, judged, blocked) ++ permitted)*)).sorted(ascending(Owned, Source)).hinted(QueueToday.keys), purged, limit)
  }
  /** The first `limit` Queued candidates of `profile` that `step` admits, in the waiting order, by the time since
    * which each waits and its source: through [[QueueWaiting]]. A step names its class and its size as equalities,
    * or as each of the values there are (a class: bulk, fresh, none), so that the server merges at most six ranges
    * of the index, each in the waiting order, and sorts nothing. */
  def waiting(unit: ReadUnit, profile: String, owners: Seq[String], judged: Instant, blocked: Seq[UUID], purged: Boolean, step: ClaimRule.Step, limit: Int): Vector[StoredJob] = {
    val sized = step.sized.fold(Filters.in(Sized, Doc.flag(true), Doc.flag(false)))(value => Filters.eq(Sized, Doc.flag(value)))
    val bulk = step.bulk.fold(Filters.in(Bulk, Doc.flag(true), Doc.flag(false), BsonNull.VALUE))(value => Filters.eq(Bulk, Doc.flag(value)))
    queue(unit, Query(Filters.and((candidates(profile, owners, judged, blocked) ++ List(sized, bulk))*)).sorted(ascending(Since, Source)).hinted(QueueWaiting.keys), purged, limit)
  }
}
