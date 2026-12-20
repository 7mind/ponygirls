package chronicle.storage.mongodb

import chronicle.{ClaimRule, IndexLane, IndexingStage, Jobs, PrefixLease, ReadBudget}
import chronicle.api.{IndexingFailureStage, JobInfo, JobState}
import com.mongodb.client.model.{Aggregates, Filters}
import io.circe.Json
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.bson.{BsonBoolean, BsonDocument, BsonNull, BsonValue}
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Index, MongoFailure, Query, ReadUnit, Stored, WriteUnit}
import scala.concurrent.duration.FiniteDuration

/** A prefix belongs to the job's run, retry budget and target/indexing epochs. `until` ends the grant, or
  * the cooldown when there is no grant. A later offer can extend `ready` without extending a grant. */
private[mongodb] final case class PrefixState(first: Int, ready: Int, completed: Int, until: Option[Instant], grant: Option[PrefixGrant])
private[mongodb] final case class PrefixGrant(token: UUID, ready: Int, security: Long)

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
  *                   are keyed. An owner's retry advances it
  * @param lane the routing hint, not evidence of accepted work
  * @param prefix the independently leased range offered by the annotation worker */
private[mongodb] final case class StoredJob(id: UUID, source: UUID, owner: String, revision: Int, profile: String, state: JobState, fence: Long, run: UUID, attempts: Int,
  until: Option[Instant], error: Option[String], failureStage: Option[IndexingStage], completed: Int, total: Option[Int], indexingEpoch: Long, targetEpoch: Long,
  waitingSince: Option[Instant], bulk: Option[Boolean], consecutive: Int, retryEpoch: Long, lane: Option[IndexLane] = None, prefix: Option[PrefixState] = None) {
  def unfinished: Boolean = state == JobState.Queued || state == JobState.Running
  def permitsPrefix(judged: Instant): Boolean = unfinished && lane.contains(IndexLane.Annotation) &&
    !(state == JobState.Queued && error.contains(Jobs.transientCode) && until.exists(_.isAfter(judged)))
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
  * switch and the start all change a job through [[put]], [[putLeased]], [[queued]], [[superseded]], [[reseed]], [[grantPrefix]] and [[updatePrefix]],
  * and through nothing else, so that a job's order keys and its costs always say what the job says.
  *
  * '''The document.''' Except for `lane` and `prefix`, every field is always there (None is BSON's null); a time is microseconds since the epoch.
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
  * | `lane` | text if present | `Annotation` or `Embedding`; absent for unrouted jobs, including those from older releases |
  * | `prefix` | document if present | the offered range, consumed end and separate grant or cooldown; never transferred |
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
  private val Lane = "lane"
  private val Prefix = "prefix"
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

  /** A replacement accounts for the union of old and new index keys, just as an owner's journaled attempt does.
    * The job identity, source, owner, revision and profile do not change in these replacements. */
  def changeEntries(before: StoredJob, after: StoredJob): Int = {
    val stateChanged = before.state != after.state
    val waitingChanged = stateChanged || sized(before) != sized(after) || before.bulk != after.bulk || since(before) != since(after)
    collection.entries + (if (stateChanged) 1 else 0) + (if (waitingChanged) 1 else 0)
  }
  private def prefixDocument(prefix: PrefixState): BsonDocument = Doc("first" -> Doc.int(prefix.first), "ready" -> Doc.int(prefix.ready),
    Completed -> Doc.int(prefix.completed), Until -> Doc.optional(prefix.until)(Doc.instant), "grant" -> Doc.optional(prefix.grant)(grant =>
      Doc("token" -> Doc.text(grant.token.toString), "ready" -> Doc.int(grant.ready), "security" -> Doc.long(grant.security))))

  private def readPrefix(stored: Stored): PrefixState = {
    val row = stored.nested(Prefix)
    val grant = row.document.get("grant") match {
      case _: BsonNull => None
      case _ =>
        val held = row.nested("grant")
        Some(PrefixGrant(StoredKeys.id(collection, Prefix, held.text("token")), held.int("ready"), held.long("security")))
    }
    val p = PrefixState(row.int("first"), row.int("ready"), row.int(Completed), row.instantOption(Until), grant)
    if (p.first < 0 || p.ready <= p.first || p.completed < p.first || p.completed > p.ready ||
      grant.exists(g => p.until.isEmpty || g.security < 0 || g.ready <= p.completed || g.ready > p.ready)) StoredKeys.broken(collection, Prefix)
    p
  }

  private def document(job: StoredJob): BsonDocument = {
    require(job.error.forall(_.length <= ErrorChars), s"a job's error code has at most $ErrorChars characters")
    val doc = Doc(Id -> Doc.text(job.id.toString), Source -> Doc.text(job.source.toString), Owned -> Doc.text(job.owner), Profile -> Doc.text(job.profile), Run -> Doc.text(job.run.toString),
      Revision -> Doc.int(job.revision), Attempts -> Doc.int(job.attempts), Completed -> Doc.int(job.completed), Consecutive -> Doc.int(job.consecutive), State -> state(job.state),
      Fence -> Doc.long(job.fence), IndexingEpoch -> Doc.long(job.indexingEpoch), TargetEpoch -> Doc.long(job.targetEpoch), RetryEpoch -> Doc.long(job.retryEpoch),
      Until -> Doc.optional(job.until)(Doc.instant), Error -> Doc.optional(job.error)(Doc.text), Stage -> Doc.optional(job.failureStage)(stage => Doc.text(stage.toString)),
      Total -> Doc.optional(job.total)(Doc.int), WaitingSince -> Doc.optional(job.waitingSince)(Doc.instant), Bulk -> Doc.optional(job.bulk)(Doc.flag),
      Sized -> Doc.flag(sized(job)), Since -> Doc.long(since(job)),
      Cost -> Doc.long(cost(job)), ParkedCost -> Doc.long(cost(job.parked)))
    job.lane.foreach(lane => doc.append(Lane, Doc.text(lane.toString)))
    job.prefix.foreach(prefix => doc.append(Prefix, prefixDocument(prefix)))
    doc
  }
  /** Shared with transfer admission: the live codec derives the index keys and both costs before the insert. */
  private[mongodb] def insertionDocument(job: StoredJob): BsonDocument = document(job)

  /** The job of a document of the collection. A document that [[put]] did not write so is `stored-row`: one without a
    * required field or with a field of another type, and one whose order keys are not those of its job, which the queue's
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
    val lane = Option.when(document.containsKey(Lane))(stored.text(Lane)).map(text => IndexLane.values.find(_.toString == text).getOrElse(broken(Lane)))
    val prefix = Option.when(document.containsKey(Prefix))(readPrefix(stored))
    if (prefix.nonEmpty && !lane.contains(IndexLane.Annotation)) broken(Prefix)
    val job = StoredJob(id(Id), id(Source), stored.text(Owned), stored.int(Revision), stored.text(Profile), JobState.parse(stored.text(State)).getOrElse(broken(State)), stored.long(Fence), id(Run),
      stored.int(Attempts), stored.instantOption(Until), stored.textOption(Error), stage, stored.int(Completed), stored.intOption(Total), stored.long(IndexingEpoch), stored.long(TargetEpoch),
      stored.instantOption(WaitingSince), bulk, stored.int(Consecutive), stored.long(RetryEpoch), lane, prefix)
    if (stored.flag(Sized) != sized(job)) broken(Sized)
    if (stored.long(Since) != since(job)) broken(Since)
    stored.long(Cost)
    stored.long(ParkedCost)
    job
  }

  /** Writes `job` whole in the place of the document of its id, with its order keys and its costs derived from it:
    * how every unit changes a job selected by the live relation. A rebuild may also write a new job, of a live
    * source it admitted in the same unit. One document and [[Collection.entries]] index entries of its unit. */
  def put(unit: WriteUnit, job: StoredJob): Unit = collection.in(unit).put(document(job))
  private def unended(field: String): Bson = Filters.expr(Doc("$gt" -> Doc.array(List(Doc.text("$" + field),
    Doc("$multiply" -> Doc.array(List(Doc("$toLong" -> Doc.text("$$NOW")), Doc.long(1000L))))))))
  private def liveLease(leased: StoredJob): Bson =
    Filters.and(Filters.eq(Id, leased.id.toString), Filters.eq(State, state(JobState.Running)), Filters.eq(Fence, Doc.long(leased.fence)),
      Filters.eq(Run, leased.run.toString), unended(Until))
  /** The same live lease predicate as [[putLeased]], without changing the job or consulting the cached unit clock. */
  def stillLeased(unit: ReadUnit, leased: StoredJob): Boolean =
    collection.in(unit).first(Query(liveLease(leased)).projected(ContentRows.only(Id))).nonEmpty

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
    val update = Doc("$set" -> fields)
    val removed = Doc()
    if (leased.lane.nonEmpty && job.lane.isEmpty) removed.append(Lane, Doc.int(1))
    if (leased.prefix.nonEmpty && job.prefix.isEmpty) removed.append(Prefix, Doc.int(1))
    if (!removed.isEmpty) update.append("$unset", removed)
    collection.in(unit).update(liveLease(leased), update)
  }

  /** A grant and its release touch only the prefix. As for an ordinary take, the ordered writer grants
    * from its own snapshot; a concurrent writer cannot commit a second grant over the same state. */
  private def prefixUpdate(prefix: PrefixState): Bson = Doc("$set" -> Doc(Prefix -> prefixDocument(prefix)))
  def grantPrefix(unit: WriteUnit, job: StoredJob, prefix: PrefixState): Unit =
    if (!collection.in(unit).update(Filters.and(Filters.eq(Id, job.id.toString), Filters.eq(Run, job.run.toString)), prefixUpdate(prefix))) Authority.stale
  private def livePrefix(ticket: PrefixLease): Bson = Filters.and(Filters.eq(Id, ticket.claim.jobId.toString), Filters.eq(Run, ticket.claim.runId.toString),
    Filters.eq("prefix.grant.token", ticket.token.toString), unended("prefix.until"))
  def stillPrefixLeased(unit: ReadUnit, ticket: PrefixLease): Boolean =
    collection.in(unit).first(Query(livePrefix(ticket)).projected(ContentRows.only(Id))).nonEmpty
  def updatePrefix(unit: WriteUnit, ticket: PrefixLease, prefix: PrefixState): Boolean =
    collection.in(unit).update(livePrefix(ticket), prefixUpdate(prefix))

  /** A job that a head switch queues, inserted. The ingest admitted the source in this unit and read that its
    * revision has no job of the profile ([[unfinished]] and the head it switches from). A second one would fail
    * the unit at the unique index. */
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
  def superseding(unit: ReadUnit, jobs: Seq[StoredJob], bounds: CheckpointLimits): JobWrites = superseding(unit, jobs, bounds.superseded)

  def superseding(unit: ReadUnit, jobs: Seq[StoredJob], cleanup: Int): JobWrites = if (jobs.isEmpty) JobWrites.none else
    JobWrites(jobs.size.toLong, jobs.size.toLong * collection.entries, writing => jobs.foreach(job => put(writing, job.superseded))).and(Windows.superseding(unit, jobs.map(_.id), cleanup))
  /** Ends `jobs` superseded ([[superseding]]) in a unit that is bounded otherwise: the few unfinished jobs of one
    * source, or the job of one claim. */
  def superseded(unit: WriteUnit, jobs: Seq[StoredJob], bounds: CheckpointLimits): Unit = superseding(unit, jobs, bounds).write(unit)
  /** Reseed only the jobs the unit selected and admitted through the live predicate. MongoDB cannot join in an
    * update, so the two classes are written by id, in batches bounded independently of the purge queue. */
  def reseed(unit: WriteUnit, at: Instant, jobs: Vector[StoredJob], rebuilds: Set[UUID]): (Long, Long) = {
    val (bulk, fresh) = jobs.partition(job => job.retryEpoch > 0L || rebuilds(job.id))
    def file(jobs: Vector[StoredJob], bulk: Boolean): Long = jobs.grouped(IdsAsked).map { batch =>
      val written = collection.in(unit).updateAll(Filters.in(Id, batch.map(_.id.toString)*),
        Doc("$set" -> Doc(WaitingSince -> Doc.instant(at), Since -> Doc.long(Doc.micros(at)), Bulk -> Doc.flag(bulk))))
      if (written != batch.size) throw MongoFailure.stored(collection.name, Id)
      written
    }.sum
    val writtenBulk = file(bulk, true)
    (writtenBulk + file(fresh, false), writtenBulk)
  }

  /** The one logical job relation: anti-join the purge queue by its `_id`, in the caller's snapshot. It costs
    * one indexed marker probe per job candidate examined, not a read of unrelated purge markers. Sort can use
    * the job index before the join, but skip, limit, count and projection must see only survivors. Cleanup keeps
    * the marker until its last job is deleted. Writers use the ids selected by this relation in their own unit;
    * a racing purge changes the store head and prevents a stale unit from committing. */
  private def live(query: Query): Vector[Bson] =
    Vector(Aggregates.`match`(query.filter)) ++ query.sort.map(Aggregates.sort) ++ PurgedSources.excludingMarked(Source)
  private def joined(unit: ReadUnit, query: Query): Vector[BsonDocument] = {
    val page = Option.when(query.skip > 0)(Aggregates.skip(query.skip)).toVector ++ query.limit.map(Aggregates.limit)
    collection.in(unit).aggregate(live(query) ++ page ++ query.projection.map(Aggregates.project), query.within)
  }

  /** A batch of job reads before any writes in the unit. When there are no markers, the live relation is just
    * its candidates: use the hinted cursor (and the index-only count) without the aggregation's read-ahead.
    * The shortcut reads at most one marker key, once for the batch, in the same snapshot as the jobs. */
  final class View(unit: ReadUnit, within: Option[FiniteDuration]) {
    private lazy val noMarkers = PurgedSources.queue.in(unit).first(ContentRows.bounded(
      Query(Filters.gte(Id, "")).hinted(ascending(Id)).projected(ContentRows.only(Id)), within)).isEmpty

    private def selected(query: Query): Vector[BsonDocument] = if (noMarkers) collection.in(unit).all(query) else joined(unit, query)
    def read(query: Query): Vector[StoredJob] = selected(query).map(job)
    def count(query: Query): Long = if (noMarkers) collection.in(unit).count(query.filter, query.within) else {
      val total = "total"
      collection.in(unit).aggregate(live(query.copy(sort = None)) :+ Aggregates.count(total), query.within)
        .headOption.fold(0L)(_.getNumber(total).longValue())
    }
    /** Project only the fields needed to charge what the page shows, before fetching the jobs. */
    def costs(query: Query, policy: String => Indexing): Vector[Long] =
      selected(query.projected(Doc(Owned -> Doc.int(1), State -> Doc.int(1), IndexingEpoch -> Doc.int(1), Cost -> Doc.int(1), ParkedCost -> Doc.int(1)))).map { document =>
        val stored = Stored(collection.name, document)
        val indexing = policy(stored.text(Owned))
        val parked = stored.text(State) == JobState.Running.toString && (!indexing.allowed || stored.long(IndexingEpoch) != indexing.epoch)
        stored.long(if (parked) ParkedCost else Cost)
      }
  }

  def get(unit: ReadUnit, id: UUID): Option[StoredJob] = joined(unit, Query.id(id.toString).limited(1)).headOption.map(job)
  /** The live jobs of these ids, in no order: [[IdsAsked]] ids a statement. */
  def all(unit: ReadUnit, ids: Seq[UUID]): Vector[StoredJob] =
    ids.distinct.grouped(IdsAsked).toVector.flatMap(group => joined(unit, Query(Filters.in(Id, group.map(_.toString)*))).map(job))
  def read(unit: ReadUnit, query: Query): Vector[StoredJob] = new View(unit, query.within).read(query)
  def count(unit: ReadUnit, query: Query): Long = new View(unit, query.within).count(query)
  def costs(unit: ReadUnit, query: Query, policy: String => Indexing): Vector[Long] = new View(unit, query.within).costs(query, policy)
  private val unfinishedStates: Bson = Filters.in(State, JobState.Queued.toString, JobState.Running.toString)
  /** Every unfinished job of the store, Queued or Running, of every owner: through [[QueueToday]]. */
  val Unfinished: Query = Query(unfinishedStates).hinted(QueueToday.keys)
  /** A fixed-size range of keys: neither a long tail of finished jobs nor a purge backlog can grow the scan of
    * one batch. Only unfinished, unpurged jobs within that range need to be decoded. */
  def repairPage(unit: ReadUnit, after: Option[UUID], limit: Int): (Option[UUID], Vector[StoredJob]) = {
    val index = ascending(Id)
    val range = after.fold(Filters.gte(Id, ""))(id => Filters.gt(Id, id.toString))
    val keys = collection.in(unit).all(Query(range).sorted(index).hinted(index).projected(ContentRows.only(Id)).limited(limit))
      .map(row => StoredKeys.id(collection, Id, Stored(collection.name, row).id))
    val jobs = if (keys.isEmpty) Vector.empty else
      joined(unit, Query(Filters.and(unfinishedStates, Filters.in(Id, keys.map(_.toString)*)))).map(job)
    (keys.lastOption, jobs)
  }
  /** The jobs of the sources of `owners`, of every state, in the order of their ids. */
  def owned(owners: Seq[String]): Query = Query(Filters.in(Owned, owners*)).sorted(ascending(Id)).hinted(Owner.keys)
  /** The unfinished jobs of the source `source`, whose owner is `owner`, of every revision and profile, even a
    * profile that is no longer registered. The cursor on [[QueueToday]] skips finished history by state. */
  def unfinished(unit: ReadUnit, source: UUID, owner: String): Vector[StoredJob] =
    read(unit, Query(Filters.and(unfinishedStates, Filters.eq(Owned, owner), Filters.eq(Source, source.toString))).hinted(QueueToday.keys))

  /** The first due offer of a bounded group of owners of one profile. The purge anti-join and live head
    * match precede the limit. Security changes revoke a grant immediately, but do not erase a cooldown. */
  def prefixCandidate(unit: ReadUnit, profile: String, pairs: List[ClaimRule.Pair], security: Long): Option[(StoredJob, PrefixState)] = {
    def compare(op: String, left: String, right: String): Bson = Filters.expr(Doc(op -> Doc.array(List(Doc.text("$" + left), Doc.text("$" + right)))))
    val now = judged(unit)
    val eligible = Filters.or(pairs.map(pair => Filters.and(Filters.eq(Owned, pair.owner), Filters.eq(IndexingEpoch, Doc.long(pair.indexingEpoch)),
      Filters.eq(TargetEpoch, Doc.long(pair.targetEpoch))))*)
    val due = Filters.or(Filters.eq("prefix.until", BsonNull.VALUE), Filters.lte("prefix.until", Doc.instant(now)),
      Filters.and(Filters.exists("prefix.grant.token"), Filters.ne("prefix.grant.security", Doc.long(security))))
    val databaseHold = Filters.and(Filters.eq(State, JobState.Queued.toString), Filters.eq(Error, Jobs.transientCode), Filters.gt(Until, Doc.instant(now)))
    val query = Query(Filters.and(unfinishedStates, Filters.eq(Profile, profile), eligible, Filters.eq(Lane, IndexLane.Annotation.toString),
      Filters.exists(Prefix), compare("$lt", "prefix.completed", "prefix.ready"), due, Filters.nor(databaseHold))).sorted(QueueToday.keys)
    val head = Filters.and(Filters.eq("liveSource.tombstone", false), compare("$eq", Owned, "liveSource.owner"), compare("$eq", Revision, "liveSource.head"))
    val pipeline = live(query) ++ Vector(Aggregates.lookup(Sources.collection.name, Source, Id, "liveSource"), Aggregates.unwind("$liveSource"),
      Aggregates.`match`(head), Aggregates.limit(1))
    collection.in(unit).aggregate(pipeline, None).headOption.map { row =>
      val current = job(row)
      val source = Sources.source(row.getDocument("liveSource"))
      if (!current.permitsPrefix(now) || source.id != current.source || source.owner != current.owner || source.head != current.revision || source.tombstone)
        StoredKeys.broken(collection, Prefix)
      current -> current.prefix.getOrElse(StoredKeys.broken(collection, Prefix))
    }
  }

  /** The Running jobs of `profile` of the sources of `owners`, whole, at most `limit`: through [[QueueToday]]. */
  def running(view: View, profile: String, owners: Seq[String], limit: Int): Vector[StoredJob] =
    view.read(Query(Filters.and(Filters.eq(State, JobState.Running.toString), Filters.eq(Profile, profile), Filters.in(Owned, owners*))).hinted(QueueToday.keys).limited(limit))

  /** What a Queued job of `profile` must be for a claim that asks `owners` to be offered it, as far as its own
    * document tells: of one of the owners, with attempts left, not held at `judged` (no hold, or one whose end
    * `judged` has reached), and of none of the sources `blocked` (those with a Running job of the profile, for which
    * it waits or which the claim ends first). A stage claim admits only unrouted jobs and jobs routed to that
    * stage, before either order's limit. */
  private def candidates(profile: String, owners: Seq[String], judged: Instant, blocked: Seq[UUID], stage: Option[IndexLane]): List[Bson] = List(Filters.eq(State, JobState.Queued.toString),
    Filters.eq(Profile, profile), Filters.in(Owned, owners*), Filters.lt(Attempts, Doc.int(Jobs.attemptLimit)), Filters.not(Filters.gt(Until, Doc.instant(judged))),
    Filters.nin(Source, blocked.map(_.toString)*)) ++ stage.map(lane => Filters.or(Filters.exists(Lane, false), Filters.eq(Lane, lane.toString)))
  /** The first `limit` Queued candidates of `profile` in today's order, by owner and source: through
    * [[QueueToday]], whose order that is. `sized`: whether a job with a window count is offered (a claim without the
    * large-job permit passes such a job by, `ClaimRule.permitOnly`). */
  def today(view: View, profile: String, owners: Seq[String], judged: Instant, blocked: Seq[UUID], sized: Boolean, limit: Int, stage: Option[IndexLane] = None): Vector[StoredJob] = {
    val permitted = if (sized) Nil else List(Filters.eq(Sized, Doc.flag(false)))
    view.read(Query(Filters.and((candidates(profile, owners, judged, blocked, stage) ++ permitted)*)).sorted(ascending(Owned, Source)).hinted(QueueToday.keys).limited(limit))
  }
  /** The first `limit` Queued candidates of `profile` that `step` admits, in the waiting order, by the time since
    * which each waits and its source: through [[QueueWaiting]]. A step names its class and its size as equalities,
    * or as each of the values there are (a class: bulk, fresh, none), so that the server merges at most six ranges
    * of the index, each in the waiting order, and sorts nothing. */
  def waiting(view: View, profile: String, owners: Seq[String], judged: Instant, blocked: Seq[UUID], step: ClaimRule.Step, limit: Int, stage: Option[IndexLane] = None): Vector[StoredJob] = {
    val sized = step.sized.fold(Filters.in(Sized, Doc.flag(true), Doc.flag(false)))(value => Filters.eq(Sized, Doc.flag(value)))
    val bulk = step.bulk.fold(Filters.in(Bulk, Doc.flag(true), Doc.flag(false), BsonNull.VALUE))(value => Filters.eq(Bulk, Doc.flag(value)))
    view.read(Query(Filters.and((candidates(profile, owners, judged, blocked, stage) ++ List(sized, bulk))*)).sorted(ascending(Since, Source)).hinted(QueueWaiting.keys).limited(limit))
  }
}
