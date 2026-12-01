package chronicle

import chronicle.api.*
import java.time.{Clock,Instant}
import java.time.temporal.ChronoUnit
import java.util.UUID

/** What the suites of Activity ask of a store beside its ports; both backends honour every member (ContractStore). */
trait ActivityHooks {
  /** An Activity index over the store, of a deployment that runs the claim order `view` and executes the profiles of the
    * store's catalog. Each read answers over the store as it then stands and is judged at `clock`'s instant, not at the
    * store's clock: a case fixes the instant its reads observe at. PostgreSQL: PostgresActivity on the store's database.
    * In memory: MemoryActivity over the store's archive and its collector reports. */
  def activity(view: ActivityClaimOrderView,clock: Clock): ActivityIndex
  /** `run` with `activity` as another deployment on this store has it: one that executes `catalog`'s profiles and not the
    * store's, so that an owner's retained target can be a profile it does not execute. PostgreSQL: a second Database of the
    * store's configuration with `catalog`, not started (it migrates and registers nothing), closed after `run`. In memory:
    * MemoryActivity with `catalog` over the same archive. */
  def activityOf(catalog: IndexProfileCatalog)(run: ((ActivityClaimOrderView,Clock) => ActivityIndex) => Unit): Unit
}

/** The in-memory archive as its Activity index reads it, in one reading (DummyArchive.activityReading): its queue, and what
  * the queue's snapshot leaves out and Activity lists: every job's row (the code of its last failure, its completed
  * windows), the stage of the jobs' last failures, every stored revision as it was ingested (a purged source has none) and
  * the revision each source has published. */
final case class ActivityReading(queue: QueueSnapshot,jobs: Map[UUID,QueueRow],stages: Map[UUID,IndexingStage],revisions: Map[(UUID,Int),IngestRequest],published: Map[UUID,Int])

/** Activity over the in-memory archive (ContractStore.activity): the reads of PostgresActivity over what DummyArchive
  * keeps, each over one reading of the archive and judged at the instant of `clock`, the index's own, as PostgresActivity
  * judges its reads by the clock it is given and not by the database's. `catalog` is the deployment's: the profiles it
  * executes; `view` its claim order.
  *
  * The ordinary reads are ActivityEvaluation's over the archive's rows (`corpus`: `heads` and `jobs` of
  * ActivityMetadataCorpus). The claim-order reads add MemoryActivityQueue's view of the queue to them, as
  * PostgresActivity adds ActivityQueueSql's.
  *
  * What PostgreSQL has and this index has not: the fence of the indexing revision around a read (IndexedRead; here one
  * reading is the whole read), and timestamptz, which keeps microseconds where the archive keeps the instants it was
  * given. */
final class MemoryActivity(archive: DummyArchive,collectors: CollectorProgressStore,catalog: IndexProfileCatalog,view: ActivityClaimOrderView,clock: Clock) extends ActivityEvaluation(clock) {
  /** One reading of the archive with the viewing owner in it: the owner's authority (OwnerTargets.read), `unauthorized`
    * unless the owner exists and is enabled, `unavailable` when its target is no profile the store has registered (the
    * profiles of the archive's own catalog: the store's deployment registered them at its start). */
  private def reading(owner: String): (ActivityReading,QueueSnapshot.Owner) = {
    val read=archive.activityReading
    val viewer=read.queue.owners.get(owner).filter(_.enabled).getOrElse(throw DomainError("unauthorized","owner disabled"))
    Check(archive.knownProfiles(viewer.profile),"unavailable","index profile has no verified descriptor")
    (read,viewer)
  }
  /** `heads` and `jobs` of ActivityMetadataCorpus with what PostgresActivity.jobPage joins to them: the viewer's live
    * sources, each under the collector of its head revision's namespace, and every job of theirs, of whatever revision and
    * profile, with its own revision's envelope and its read-side state (IndexedJobRead.effective: a Running attempt that
    * its owner's indexing no longer admits, off or in another indexing epoch, reads as parked: Queued, its charge
    * refunded, without its lease and its window counts). A source's published revision shows only while its owner's
    * indexing is on. */
  private def corpus(read: ActivityReading,viewer: QueueSnapshot.Owner,now: Instant): ActivityRows = {
    val reports=collectors.status(viewer.id)
    val live=read.queue.rows.filter(row => row.owner==viewer.id && !row.tombstone)
    val heads=live.map(row => row.job.source -> row.head).distinct.flatMap((source,head) => read.revisions.get((source,head)).map(request => source -> collector(request.source.collectorNamespace,reports))).toMap
    val jobs=live.flatMap { row =>
      val job=row.job
      for(collectorId <- heads.get(job.source); request <- read.revisions.get((job.source,job.revision))) yield {
        val stored=read.jobs(job.id)
        val stage=read.stages.get(job.id).map(value => IndexingFailureStage.parse(value.toString).getOrElse(throw DomainError("internal","invalid persisted failure stage")))
        val parked=job.state==JobState.Running && (!viewer.allowed || ClaimRule.invalidated(job,viewer.indexingEpoch))
        val info=if(parked) JobInfo(job.id,job.source,job.revision,JobState.Queued,math.max(job.attempts-1,0),stored.error,0,None,stage)
          else JobInfo(job.id,job.source,job.revision,job.state,job.attempts,stored.error,stored.completed,job.total,stage)
        val session=SessionInfo(ContentView(job.revision,None),job.source,viewer.id,row.head,read.published.get(job.source).filter(_ => viewer.allowed),request.metadata,request.source,request.completion,request.redacted)
        listed(info,job.profile,job.revision==row.head,job.profile==viewer.profile,if(parked) None else job.until,now,collectorId,session,ArchiveProjection.latest(request.metadata,request.messages.iterator).map(_.toString))
      }
    }
    ActivityRows(heads.toList,jobs,reports)
  }
  /** The ordinary reads (PostgresActivity.reading): only of an owner whose target profile this deployment executes. */
  protected def rows(owner: String,now: Instant): ActivityRows = {
    val (read,viewer)=reading(owner)
    catalog.resolve(viewer.profile)
    corpus(read,viewer,now)
  }
  /** The claim-order reads (PostgresActivity.claimReading): the owner's authority only (a retained target that this
    * deployment does not execute is no failure of the read), and an observation instant of microseconds, at which the
    * lease flags, the reasons, the candidates and the ranks are all judged. */
  private def claimReading(owner: String): (ActivityReading,MemoryActivityQueue,Instant) = {
    val (read,viewer)=reading(owner); val now=clock.instant().truncatedTo(ChronoUnit.MICROS)
    (read,new MemoryActivityQueue(read.queue,viewer,catalog.knownProfiles,view,now),now)
  }
  def claimOrderSummary(user: UserInfo): ActivityClaimOrderSummaryResult = {
    val (_,queue,now)=claimReading(user.id)
    ActivityClaimOrderSummaryResult(now.toString,queue.summary)
  }
  def claimOrderJobs(owner: String,query: ActivityClaimOrderJobsQuery): ActivityClaimOrderJobsResult = {
    val q=query.jobs; val expression=parsed(q)
    val (read,queue,now)=claimReading(owner)
    // PostgresActivity.claimOrderColumn: a claim-order column's sort key of a row, and the kind of its cursor positions.
    // The age is the seconds of the instant the archive keeps, where EXTRACT(epoch ...) has microseconds: one order.
    val ordered=query.order.map[(ActivityOrder,ActivityJob => Option[Value])] {
      case ActivityClaimOrderSort.WaitingSince => (ActivityOrder("",ActivityPositionKind.Time,true),row => time(queue.entry(row.job.id).job.waitingSince.map(_.toString)))
      case ActivityClaimOrderSort.JobClass => (ActivityOrder("",ActivityPositionKind.Text,true),row => queue.entry(row.job.id).job.bulk.flatMap(bulk => text(if(bulk) "bulk" else "fresh")))
      case ActivityClaimOrderSort.WaitingReason => (ActivityOrder("",ActivityPositionKind.Count,true),row => queue.entry(row.job.id).waiting.flatMap(reason => number(ActivityQueueSql.reasonOrder.indexOf(reason)+1L)))
    }
    val page=jobPage(owner,q,expression,now,corpus(read,queue.viewer,now).jobs,Some(query.order),ordered)
    ActivityClaimOrderJobsResult(page,ActivityQueueSql.claimOrder(view.mode),page.jobs.map(row => queue.claimOrder(row.job.id)))
  }
}

/** ActivityQueueSql for a store without SQL: Activity's claim-order view of a queue that a store read out (QueueSnapshot),
  * as `viewer` sees it in a deployment that executes the profiles `claimed` and runs the claim order `view`, every lease
  * and hold judged at `at`, the read's observation instant (ActivityQueueSql.observed), whatever the store's clock said
  * when the queue was read.
  *
  * The scheduler's predicates and orders are the claim's own, from ClaimRule, where ActivityQueueSql takes them from Jobs
  * and ClaimOrder: claimable, leased, invalidated, sized, permitOnly, what a claim's first phase ends, a candidate, the
  * lanes' preferred steps and both orders. Stated here is only what exists nowhere but in ActivityQueueSql: the reasons in
  * their precedence (`reason`), the ranks (`ranks`) and the counts (`summary`).
  *
  * Where SQL's three-valued logic decides in ActivityQueueSql, its outcome is stated: a Running job without a lease makes
  * `lease_until>at` and `lease_until<at` unknown, so it is neither leased nor claimable (RunningWithoutLease, no
  * candidate), as ClaimRule's Option.exists answers; a Queued job without a hold is not held; `min` and the class of a
  * job skip an absent `waiting_since` and name an absent `bulk` unclassified. */
private[chronicle] final class MemoryActivityQueue(snapshot: QueueSnapshot,val viewer: QueueSnapshot.Owner,claimed: Set[String],view: ActivityClaimOrderView,at: Instant) {
  private val queue=snapshot.rule.copy(now=at)
  /** `eligible`: the owners a claim visits (enabled, indexing on, their target profile among the claimed ones) with their
    * epochs, in the order in which the store's claim of today's order asks them (QueueSnapshot.pairs: their ids as Scala
    * orders strings, where ActivityQueueSql's `ORDER BY owner` is the database's collation). */
  private val pairs=snapshot.pairs(claimed,ClaimScope.AllOwners)
  /** The queue as a claim selects from it: once its first phase (ClaimRule.superseded; `supersedeEndedLeases`) ended the
    * Running jobs of older revisions that cannot write again, which therefore hold up no head. */
  private val relieved=queue.without(ClaimRule.superseded(queue,pairs))
  /** `claim_queue`: the candidates of every eligible owner, the set a claim chooses from (ActivityQueueSql.candidate is
    * ClaimRule.candidate after that first phase). */
  private val candidates: Set[UUID]=pairs.flatMap(pair => relieved.jobs.filter(job => ClaimRule.candidate(relieved,job,pair))).map(_.id).toSet
  /** `ranked` (ActivityQueueSql.rank): how many candidates of all eligible owners the order in force takes before a
    * candidate, where that order gives it one rank.
    *  - Waiting: a candidate's rank among those that the preferred step of one lane kind admits (`step_group`: lane 0's
    *    the sized ones, a bulk lane's the unsized bulk ones, a fresh lane's the unsized fresh ones), in the waiting order
    *    (ClaimRule.laneCandidates); an unclassified unsized candidate, which only lane 0's second step takes, has none.
    *  - SourceId: the rank in today's order over all candidates, owner by owner and within an owner by source id
    *    (ClaimRule.headCandidates with the permit); with more than one lane only of a candidate that needs the permit
    *    (ClaimRule.permitOnly), since the other lanes take the others in another order. */
  private val ranks: Map[UUID,Long]=(view.mode match {
    case ClaimOrderMode.Waiting(_) =>
      List(ClaimLane.Kind.Large,ClaimLane.Kind.Bulk,ClaimLane.Kind.Fresh).flatMap(kind => ClaimRule.laneCandidates(relieved,pairs,ClaimRule.steps(ClaimLane(0,kind)).head).map(_._1).zipWithIndex)
    case ClaimOrderMode.SourceId =>
      pairs.flatMap(pair => ClaimRule.headCandidates(relieved,pair,LargeJobs.Admitted)).zipWithIndex.filter((job,_) => view.lanes<=1 || ClaimRule.permitOnly(job))
  }).map((job,rank) => job.id -> rank.toLong).toMap
  /** `blocker`: the Running jobs of older revisions of `job`'s source and profile that a claim's first phase does not end
    * (ClaimRule.endedOlder ends one whose lease is not valid or whose indexing epoch is behind the owner's). */
  private def blockers(job: ClaimRule.Job): List[ClaimRule.Job] =
    queue.jobs.filter(older => older.state==JobState.Running && older.source==job.source && older.profile==job.profile && older.revision<job.revision && !ClaimRule.endedOlder(older,job.revision,viewer.indexingEpoch,at))
  private val large=view.mode match { case ClaimOrderMode.SourceId => "AwaitingLargePermit"; case ClaimOrderMode.Waiting(_) => "AwaitingLargeLane" }
  /** ActivityQueueSql.reason: why the job is not running, the first of the CASE's branches that holds, by its name there
    * (ActivityQueueSql.waiting makes the reply's value of it). None: a job that is not current (an older revision, another
    * profile than its owner's target), a finished one, one running under a valid lease, and a Queued one that no claim
    * takes because its attempts are spent. */
  private def reason(job: ClaimRule.Job,current: Boolean,older: Option[Int]): Option[String] =
    if(!current || !Set(JobState.Queued,JobState.Running)(job.state)) None
    else if(!viewer.allowed) Some("IndexingOff")
    else if(!claimed(job.profile)) Some("ProfileNotRun")
    else if(ClaimRule.invalidated(job,viewer.indexingEpoch)) Some("AwaitingReclaim")
    else if(ClaimRule.leased(job,at)) None
    else if(job.state==JobState.Running) Some(if(job.until.isEmpty) "RunningWithoutLease" else if(job.attempts>=Jobs.attemptLimit) "LeaseExhaustedPending" else "LeaseExpiredAwaitingReclaim")
    else if(job.until.exists(_.isAfter(at))) Some("Held")
    else if(older.nonEmpty) Some("BlockedByOlderRevision")
    else if(ClaimRule.sized(job)) Some(large)
    else if(ClaimRule.claimable(job,viewer.indexingEpoch,at)) Some("Queued")
    else None
  /** A row of `queue`: one of the viewer's jobs as the queue keeps it, whether it is current (the job of the owner's
    * target profile for its source's head revision), its reason, the newest older revision that holds it up, and whether
    * a claim may take it now (it is in `claim_queue`: the viewer is enabled, so its current jobs are candidates exactly
    * when its indexing is on, its profile is executed and the claim's predicates hold). */
  final case class Entry(job: ClaimRule.Job,current: Boolean,waiting: Option[String],older: Option[Int],candidate: Boolean)
  /** `queue`: every job of the viewer's live sources, of whatever revision and profile. */
  private val entries: Map[UUID,Entry]=snapshot.rows.filter(row => row.owner==viewer.id && !row.tombstone).map { row =>
    val job=row.job; val current=job.revision==row.head && job.profile==viewer.profile; val older=blockers(job).map(_.revision).maxOption
    job.id -> Entry(job,current,reason(job,current,older),older,candidates(job.id))
  }.toMap
  def entry(job: UUID): Entry = entries(job)
  /** A job's claim-order entry (the columns PostgresActivity.jobPage reads of `queue` and `ranked`): `ahead` only of a job
    * a claim may take now, the hold's end only of a Queued job. */
  def claimOrder(id: UUID): ActivityJobClaimOrder = {
    val row=entries(id); val job=row.job
    ActivityJobClaimOrder(id,job.waitingSince.map(_.toString),job.bulk,ActivityQueueSql.waiting(row.waiting,job.until.filter(_ => job.state==JobState.Queued),row.older),ranks.get(id).filter(_ => row.candidate))
  }
  /** ActivityQueueSql.classes and largeLane as PostgresActivity.queue reads them: per class of the viewer's jobs (bulk,
    * fresh, or unclassified without a class) those with a reason, the candidates, the held ones, the ones awaiting reclaim
    * and the oldest wait of those with a reason; the jobs awaiting the large-job lane or permit and the least rank of the
    * candidates among them; and the current Running jobs without a reason. */
  def summary: ActivityQueue = {
    val all=entries.values.toList
    def of(bulk: Option[Boolean]): ActivityClassQueue = {
      val rows=all.filter(_.job.bulk==bulk); val waiting=rows.filter(_.waiting.nonEmpty)
      ActivityClassQueue(waiting.size.toLong,rows.count(_.candidate).toLong,waiting.count(_.waiting.contains("Held")).toLong,
        waiting.count(_.waiting.exists(Set("AwaitingReclaim","LeaseExpiredAwaitingReclaim"))).toLong,waiting.flatMap(_.job.waitingSince).minOption.map(_.toString))
    }
    val awaiting=all.filter(_.waiting.exists(ActivityQueueSql.large.contains))
    ActivityQueue(ActivityQueueSql.claimOrder(view.mode),of(Some(false)),of(Some(true)),of(None),awaiting.size.toLong,awaiting.filter(_.candidate).flatMap(row => ranks.get(row.job.id)).minOption,
      all.count(row => row.current && row.job.state==JobState.Running && row.waiting.isEmpty).toLong)
  }
}
