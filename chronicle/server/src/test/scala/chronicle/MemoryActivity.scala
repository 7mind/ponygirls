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
