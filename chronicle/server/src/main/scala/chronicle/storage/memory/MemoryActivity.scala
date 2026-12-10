package chronicle.storage.memory

import chronicle.*

import chronicle.api.*
import java.time.{Clock,Instant}
import java.time.temporal.ChronoUnit
import java.util.UUID

private[memory] final case class ActivityJobReading(error: Option[String],completed: Int,stage: Option[IndexingStage])
private[memory] final case class ActivityReading(queue: QueueSnapshot,viewer: QueueSnapshot.Owner,heads: Map[UUID,String],
    jobs: Map[UUID,ActivityJobReading],revisions: Map[(UUID,Int),IngestRequest],published: Map[UUID,Int],reports: List[(CollectorProgressUpdate,Instant)])

/** Activity over the in-memory archive: the reads of PostgresActivity over what MemoryArchive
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
private[memory] final class MemoryActivity(archive: MemoryArchive,catalog: IndexProfileCatalog,view: ActivityClaimOrderView,clock: Clock) extends ActivityEvaluation(clock) {
  /** `heads` and `jobs` of ActivityMetadataCorpus with what PostgresActivity.jobPage joins to them: the viewer's live
    * sources, each under the collector of its head revision's namespace, and every job of theirs, of whatever revision and
    * profile, with its own revision's envelope and its read-side state (IndexedJobRead.effective: a Running attempt that
    * its owner's indexing no longer admits, off or in another indexing epoch, reads as parked: Queued, its charge
    * refunded, without its lease and its window counts). A source's published revision shows only while its owner's
    * indexing is on. */
  private def corpus(read: ActivityReading,now: Instant): ActivityRows = {
    val viewer=read.viewer
    val jobs=read.queue.rows.filter(row => row.owner==viewer.id && !row.tombstone).map { row =>
      val job=row.job
      val request=read.revisions((job.source,job.revision))
      val stored=read.jobs(job.id)
      val stage=stored.stage.map(value => IndexingFailureStage.parse(value.toString).getOrElse(throw DomainError("internal","invalid persisted failure stage")))
      val parked=job.state==JobState.Running && (!viewer.allowed || ClaimRule.invalidated(job,viewer.indexingEpoch))
      val info=if(parked) JobInfo(job.id,job.source,job.revision,JobState.Queued,math.max(job.attempts-1,0),stored.error,0,None,stage)
        else JobInfo(job.id,job.source,job.revision,job.state,job.attempts,stored.error,stored.completed,job.total,stage)
      val session=SessionInfo(ContentView(job.revision,None),job.source,viewer.id,row.head,read.published.get(job.source).filter(_ => viewer.allowed),request.metadata,request.source,request.completion,request.redacted)
      listed(info,job.profile,job.revision==row.head,job.profile==viewer.profile,if(parked) None else job.until,now,read.heads(job.source),session,ArchiveProjection.latest(request.metadata,request.messages.iterator).map(_.toString))
    }
    ActivityRows(read.heads.toList,jobs,read.reports)
  }
  /** The ordinary reads also require a deployment that executes the stored target (PostgresActivity.reading). */
  protected def rows(owner: String,now: Instant): ActivityRows =
    corpus(archive.activityReading(owner,Some(catalog.knownProfiles)),now)
  /** The claim-order reads (PostgresActivity.claimReading): the owner's authority only (a retained target that this
    * deployment does not execute is no failure of the read), and an observation instant of microseconds, at which the
    * lease flags, the reasons, the candidates and the ranks are all judged. */
  private def claimReading(owner: String): (ActivityReading,MemoryActivityQueue,Instant) = {
    val read=archive.activityReading(owner,None); val now=clock.instant().truncatedTo(ChronoUnit.MICROS)
    (read,new MemoryActivityQueue(read.queue,read.viewer,catalog.knownProfiles,view,now),now)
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
    val page=jobPage(owner,q,expression,now,corpus(read,now).jobs,Some(query.order),ordered)
    ActivityClaimOrderJobsResult(page,ActivityQueueSql.claimOrder(view.mode),page.jobs.map(row => queue.claimOrder(row.job.id)))
  }
}
