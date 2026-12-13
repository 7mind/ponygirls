package chronicle
import chronicle.api.*
import java.time.{Clock,Instant}
import java.util.UUID

/** What a double of Activity reads of one enabled owner at one instant: the owner's live heads, each with its id and the
  * collector its namespace maps to (ActivityEvaluation.collector); every job of those heads as the job list shows it
  * (ActivityEvaluation.listed); the owner's collector reports, each with the time it was received. */
private[chronicle] final case class ActivityRows(heads: List[(UUID,String)],jobs: List[ActivityJob],reports: List[(CollectorProgressUpdate,Instant)])
/** Activity's reads evaluated in Scala over rows that a double read out of its store (`rows`): the collector union and its
  * counts, the expression filters, every sort with its keyset cursor (ActivityCursor, the production one). A double says
  * where its rows come from, and answers the claim-order view if its store keeps a queue: [[DummyActivity]] over a
  * planted seed, MemoryActivity over the in-memory archive. */
private[chronicle] abstract class ActivityEvaluation(clock: Clock) extends ActivityIndex {
  protected enum Value { case Text(value: String); case Number(value: BigDecimal) }
  /** The owner's rows at `now`; `unauthorized` unless the owner exists and is enabled. */
  protected def rows(owner: String,now: Instant): ActivityRows
  protected def evaluateRows[A](owner: String, now: Instant)(evaluate: ActivityRows => A): A = evaluate(rows(owner, now))
  /** The collector a head's namespace maps to (`heads` of ActivityMetadataCorpus): the longest of the owner's reported
    * collectors that is the namespace or a prefix of it at a '/', else the namespace itself. */
  protected def collector(namespace: String,reports: List[(CollectorProgressUpdate,Instant)]): String =
    reports.map(_._1.collectorId).filter(id => namespace==id || namespace.startsWith(id+"/")).maxByOption(_.length).getOrElse(namespace)
  /** A row of the job list as PostgresActivity.jobPage makes it of a job, its lease and its revision's envelope: classified
    * by both axes, its lease active while it is Running before the lease's end at `now`, retryable when it is current and Failed. */
  protected def listed(job: JobInfo,profile: String,revisionCurrent: Boolean,profileCurrent: Boolean,lease: Option[Instant],now: Instant,collectorId: String,session: SessionInfo,lastTimestamp: Option[String]): ActivityJob = {
    val classification=(revisionCurrent,profileCurrent) match {
      case (true,true) => ActivityJobClass.Current
      case (false,true) => ActivityJobClass.SupersededRevision
      case (true,false) => ActivityJobClass.ObsoleteProfile
      case (false,false) => ActivityJobClass.SupersededRevisionAndProfile
    }
    ActivityJob(job,profile,classification,lease.map(_.toString),job.state==JobState.Running && lease.exists(_.isAfter(now)),classification==ActivityJobClass.Current && job.state==JobState.Failed,collectorId,session,lastTimestamp)
  }
  private def counts(rows: List[ActivityJob]): JobCounts = {
    def state(s: JobState): Long = rows.count(_.job.state==s).toLong
    val running=rows.filter(_.job.state==JobState.Running)
    JobCounts(rows.size.toLong,state(JobState.Queued),state(JobState.Running),state(JobState.Failed),state(JobState.Complete),running.count(_.leaseActive).toLong,running.count(j => j.leaseExpiresAt.nonEmpty && !j.leaseActive).toLong,running.count(_.leaseExpiresAt.isEmpty).toLong)
  }
  private def fold(value: String): String = TextFold.fold(value)
  private def equal(value: Option[String],expected: String): Boolean = value.exists(v => fold(v)==fold(expected))
  private def substring(values: List[String],expected: String): Boolean = values.exists(v => fold(v).contains(fold(expected)))
  private def lease(j: ActivityJob): String = if(j.leaseExpiresAt.isEmpty) "unleased" else if(j.job.state!=JobState.Running) "inactive" else if(j.leaseActive) "active" else "expired"
  private def freshness(c: ActivityCollector): String = c.status.fold("unknown")(s => if(s.stale) "stale" else "recent")
  private def jobPredicate(j: ActivityJob,p: ActivityJobPredicate): Boolean = p match {
    case ActivityJobPredicate.Source(p) => p match {
      case ArchivePredicate.User(v) => j.session.ownerId==v
      case ArchivePredicate.Tag(v) => j.session.metadata.tags.exists(t => equal(Some(t),v))
      case ArchivePredicate.Project(v) => equal(j.session.metadata.project,v)
      case ArchivePredicate.Branch(v) => equal(j.session.metadata.gitBranch,v)
      case ArchivePredicate.Producer(v) => equal(Some(j.session.metadata.producer),v)
      case ArchivePredicate.Model(v) => equal(j.session.metadata.model,v)
      case ArchivePredicate.YoloProfile(v) => RecordedYoloProfile.fromRootId(j.session.source.discoveryRootId).contains(v)
      case ArchivePredicate.Format(v) => j.session.source.format==v
      case ArchivePredicate.Agent(v) => AgentKind.classify(j.session.source)==v
      case ArchivePredicate.Status(v) => j.job.state.toString==v.toString
      case ArchivePredicate.After(v) => j.lastTimestamp.exists(t => !Instant.parse(t).isBefore(v))
      case ArchivePredicate.Before(v) => j.lastTimestamp.exists(t => Instant.parse(t).isBefore(v))
    }
    case ActivityJobPredicate.Collector(v) => j.collectorId==v
    case ActivityJobPredicate.Profile(v) => j.profile==v
    case ActivityJobPredicate.Classification(v) => j.classification==v
    case ActivityJobPredicate.Reason(v) => equal(j.job.error,v)
    case ActivityJobPredicate.Lease(v) => lease(j)==fold(v.toString)
  }
  private def collectorPredicate(c: ActivityCollector,p: ActivityCollectorPredicate): Boolean = p match {
    case ActivityCollectorPredicate.Collector(v) => c.collectorId==v
    case ActivityCollectorPredicate.Phase(v) => c.status.exists(_.report.phase==v)
    case ActivityCollectorPredicate.Freshness(v) => freshness(c)==fold(v.toString)
    case ActivityCollectorPredicate.After(v) => c.status.exists(s => !Instant.parse(s.receivedAt).isBefore(v))
    case ActivityCollectorPredicate.Before(v) => c.status.exists(s => Instant.parse(s.receivedAt).isBefore(v))
  }
  private def jobText(j: ActivityJob,value: String): Boolean = substring(List(j.job.id.toString,j.job.sessionId.toString,j.collectorId,j.job.state.toString,j.job.revision.toString,j.profile,j.job.attempts.toString,j.job.completedWindows.toString,j.classification.toString,lease(j),j.session.metadata.title,j.session.metadata.producer,j.session.source.format.toString)++j.job.totalWindows.map(_.toString)++j.job.error++j.lastTimestamp++j.session.metadata.project++j.session.metadata.gitBranch++j.session.metadata.model++j.session.metadata.tags,value)
  private def collectorText(c: ActivityCollector,value: String): Boolean = substring(List(c.collectorId,freshness(c))++c.status.map(_.report.phase.toString)++c.status.flatMap(_.report.error),value)
  protected def text(value: String): Option[Value] = Some(Value.Text(value))
  protected def number(value: Long): Option[Value] = Some(Value.Number(BigDecimal(value)))
  protected def time(value: Option[String]): Option[Value] = value.map(t => Value.Number(BigDecimal(ArchiveProjection.timestampOrder(Instant.parse(t)))))
  private def jobKey(j: ActivityJob,sort: ActivityJobSort): Option[Value] = sort match {
    case ActivityJobSort.LastTimestamp => time(j.lastTimestamp)
    case ActivityJobSort.Title => text(fold(j.session.metadata.title))
    case ActivityJobSort.Collector => text(j.collectorId)
    case ActivityJobSort.State => text(fold(j.job.state.toString))
    case ActivityJobSort.Revision => number(j.job.revision)
    case ActivityJobSort.Profile => text(j.profile)
    case ActivityJobSort.Attempts => number(j.job.attempts)
    case ActivityJobSort.CompletedWindows => number(j.job.completedWindows)
    case ActivityJobSort.TotalWindows => j.job.totalWindows.flatMap(v => number(v))
    case ActivityJobSort.LeaseExpiresAt => time(j.leaseExpiresAt)
    case ActivityJobSort.LeaseState => text(lease(j))
    case ActivityJobSort.Reason => j.job.error.flatMap(v => text(fold(v)))
    case ActivityJobSort.Classification => text(fold(j.classification.toString))
    case ActivityJobSort.JobId => text(j.job.id.toString)
    case ActivityJobSort.SessionId => text(j.job.sessionId.toString)
  }
  private def collectorKey(c: ActivityCollector,sort: ActivityCollectorSort): Option[Value] = sort match {
    case ActivityCollectorSort.CollectorId => text(c.collectorId)
    case ActivityCollectorSort.Phase => c.status.flatMap(s => text(fold(s.report.phase.toString)))
    case ActivityCollectorSort.Freshness => text(freshness(c))
    case ActivityCollectorSort.ReceivedAt => time(c.status.map(_.receivedAt))
    case ActivityCollectorSort.ArchiveHeads => number(c.archiveHeads)
    case ActivityCollectorSort.HeadsWithoutTargetJob => number(c.headsWithoutTargetJob)
    case ActivityCollectorSort.CurrentTotal => number(c.current.total)
    case ActivityCollectorSort.CurrentQueued => number(c.current.queued)
    case ActivityCollectorSort.CurrentRunning => number(c.current.running)
    case ActivityCollectorSort.CurrentFailed => number(c.current.failed)
    case ActivityCollectorSort.CurrentComplete => number(c.current.complete)
    case ActivityCollectorSort.CurrentActiveRunning => number(c.current.activeRunning)
    case ActivityCollectorSort.CurrentExpiredRunning => number(c.current.expiredRunning)
    case ActivityCollectorSort.CurrentUnleasedRunning => number(c.current.unleasedRunning)
    case ActivityCollectorSort.HistoricalTotal => number(c.historical.total)
    case ActivityCollectorSort.HistoricalQueued => number(c.historical.queued)
    case ActivityCollectorSort.HistoricalRunning => number(c.historical.running)
    case ActivityCollectorSort.HistoricalFailed => number(c.historical.failed)
    case ActivityCollectorSort.HistoricalComplete => number(c.historical.complete)
    case ActivityCollectorSort.HistoricalActiveRunning => number(c.historical.activeRunning)
    case ActivityCollectorSort.HistoricalExpiredRunning => number(c.historical.expiredRunning)
    case ActivityCollectorSort.HistoricalUnleasedRunning => number(c.historical.unleasedRunning)
  }
  /** The order of two texts of a sort key, and of two collector ids: by code point, the port's one text order. */
  private def compareText(left: String,right: String): Int = TextOrder.codePoints.compare(left,right)
  private def compare(left: Option[Value],right: Option[Value],direction: SortDirection): Int = (left,right) match {
    case (None,None) => 0
    case (None,_) => 1
    case (_,None) => -1
    case (Some(a),Some(b)) =>
      val result=(a,b) match {
        case (Value.Text(a),Value.Text(b)) => compareText(a,b)
        case (Value.Number(a),Value.Number(b)) => a.compare(b)
        case _ => throw new AssertionError("mixed cursor key domains")
      }
      if(direction==SortDirection.Asc) result else -result
  }
  private def wire(value: Option[Value]): Option[String] = value.map { case Value.Text(v) => v; case Value.Number(v) => v.bigDecimal.toPlainString }
  private def position(value: ActivityPosition,kind: ActivityPositionKind): Option[Value] = value.value.map { v => if(kind==ActivityPositionKind.Count || kind==ActivityPositionKind.Time) Value.Number(BigDecimal(v)) else Value.Text(v) }
  private def jobOrder(sort: ActivityJobSort): ActivityOrder = sort match {
    case ActivityJobSort.LastTimestamp | ActivityJobSort.LeaseExpiresAt => ActivityOrder("",ActivityPositionKind.Time,true)
    case ActivityJobSort.TotalWindows => ActivityOrder("",ActivityPositionKind.Count,true)
    case ActivityJobSort.Revision | ActivityJobSort.Attempts | ActivityJobSort.CompletedWindows => ActivityOrder("",ActivityPositionKind.Count,false)
    case ActivityJobSort.State => ActivityOrder("",ActivityPositionKind.State,false)
    case ActivityJobSort.LeaseState => ActivityOrder("",ActivityPositionKind.Lease,false)
    case ActivityJobSort.Classification => ActivityOrder("",ActivityPositionKind.Classification,false)
    case ActivityJobSort.JobId | ActivityJobSort.SessionId => ActivityOrder("",ActivityPositionKind.Uuid,false)
    case ActivityJobSort.Reason => ActivityOrder("",ActivityPositionKind.Text,true)
    case ActivityJobSort.Title => ActivityOrder("",ActivityPositionKind.RevisionText,false)
    case _ => ActivityOrder("",ActivityPositionKind.Text,false)
  }
  private def collectorOrder(sort: ActivityCollectorSort): ActivityOrder = sort match {
    case ActivityCollectorSort.CollectorId => ActivityOrder("",ActivityPositionKind.Text,false)
    case ActivityCollectorSort.Phase => ActivityOrder("",ActivityPositionKind.Phase,true)
    case ActivityCollectorSort.Freshness => ActivityOrder("",ActivityPositionKind.Freshness,false)
    case ActivityCollectorSort.ReceivedAt => ActivityOrder("",ActivityPositionKind.Time,true)
    case _ => ActivityOrder("",ActivityPositionKind.Count,false)
  }
  def summary(user: UserInfo,q: ActivityQuery): ActivityResult = {
    ActivityCursor.page(q.limit)
    val expression=ActivityExpression.collectors(q.expression); val order=collectorOrder(q.sort)
    val after=ActivityCursor.collector(q,user.id,order)
    val now = clock.instant()
    evaluateRows(user.id, now) { read =>
      val heads=read.heads; val jobs=read.jobs; val reports=read.reports
      val current=jobs.filter(_.classification==ActivityJobClass.Current); val historical=jobs.filterNot(_.classification==ActivityJobClass.Current)
      val names=(heads.map(_._2)++reports.map(_._1.collectorId)).distinct
      val collectors=names.map { name =>
        val ownHeads=heads.filter(_._2==name); val ownJobs=jobs.filter(_.collectorId==name)
        ActivityCollector(name,reports.find(_._1.collectorId==name).map((value,received) => CollectorStatus(value,received.toString,now.isAfter(received.plusSeconds(CollectorProgress.staleSeconds)))),ownHeads.size.toLong,ownHeads.count(h => !current.exists(_.job.sessionId==h._1)).toLong,counts(ownJobs.filter(_.classification==ActivityJobClass.Current)),counts(ownJobs.filterNot(_.classification==ActivityJobClass.Current)))
      }.filter(c => expression.evaluate(value => collectorText(c,value),p => collectorPredicate(c,p))).sortWith { (a,b) =>
        val compared=compare(collectorKey(a,q.sort),collectorKey(b,q.sort),q.direction)
        compared<0 || (compared==0 && compareText(a.collectorId,b.collectorId)<0)
      }
      val remaining=collectors.filter(c => after.forall { p => val compared=compare(collectorKey(c,q.sort),position(p,order.kind),q.direction); compared>0 || (compared==0 && compareText(c.collectorId,p.id)>0) })
      val selected=remaining.take(q.limit)
      val next=if(remaining.size>q.limit) Some(ActivityCursor.encodeCollector(q,user.id,order,ActivityPosition(wire(collectorKey(selected.last,q.sort)),selected.last.collectorId))) else None
      ActivityResult(now.toString,user,heads.size.toLong,heads.count(h => !current.exists(_.job.sessionId==h._1)).toLong,counts(current),counts(historical),selected,collectors.size.toLong,names.size.toLong,next)
    }
  }
  /** A job query's checks before its owner is read (PostgresActivity.jobs, claimOrderJobs): its bounds, its collector and
    * its expression. */
  protected def parsed(q: ActivityJobsQuery): BooleanExpression[ActivityJobPredicate] = {
    ActivityCursor.page(q.limit); q.collectorId.foreach(ActivityCursor.collectorId)
    ActivityExpression.jobs(q.expression)
  }
  // As PostgresActivity.jobs: the owner is read (its authority) before the cursor is.
  def jobs(owner: String,q: ActivityJobsQuery): ActivityJobsResult = {
    val expression=parsed(q); val now=clock.instant()
    evaluateRows(owner, now)(read => jobPage(owner,q,expression,now,read.jobs,None,None))
  }
  /** One page of `all`, the owner's jobs as the job list shows them at `now` (PostgresActivity.jobPage): those of the
    * query's scope, collector and expression, in the query's sort with ascending job-id ties, after the query's cursor.
    * `claim`: None for the job list; for the claim-order read, whose cursors are of a kind of their own, its order if it
    * has one. Then `ordered` is that order's sort key of a row with the kind of its cursor positions, in place of the
    * query's sort. */
  protected def jobPage(owner: String,q: ActivityJobsQuery,expression: BooleanExpression[ActivityJobPredicate],now: Instant,all: List[ActivityJob],claim: Option[Option[ActivityClaimOrderSort]],ordered: Option[(ActivityOrder,ActivityJob => Option[Value])]): ActivityJobsResult = {
    val (order,key)=ordered.getOrElse((jobOrder(q.sort),(j: ActivityJob) => jobKey(j,q.sort)))
    val after=ActivityCursor.job(q,owner,order,claim,(id,anchor) => all.find(j => j.job.id==id && j.job.revision==anchor.revision)
      .map(j => Some(fold(j.session.metadata.title)))
      .getOrElse(throw DomainError("conflict","sort cursor anchor unavailable; restart query")))
    val filtered=all.filter { j => q.collectorId.forall(_==j.collectorId) && (q.scope match {
      case ActivityJobScope.All => true
      case ActivityJobScope.Current => j.classification==ActivityJobClass.Current
      case ActivityJobScope.Historical => j.classification!=ActivityJobClass.Current
    }) && expression.evaluate(value => jobText(j,value),p => jobPredicate(j,p)) }.sortWith { (a,b) =>
      val compared=compare(key(a),key(b),q.direction)
      compared<0 || (compared==0 && a.job.id.toString<b.job.id.toString)
    }
    val remaining=filtered.filter(j => after.forall { p => val compared=compare(key(j),position(p,order.kind),q.direction); compared>0 || (compared==0 && j.job.id.toString>p.id) })
    val selected=remaining.take(q.limit)
    val next=if(remaining.size>q.limit) Some(ActivityCursor.encodeJob(q,owner,order,claim,ActivityPosition(wire(key(selected.last)),selected.last.job.id.toString),selected.last.job.revision)) else None
    ActivityJobsResult(now.toString,selected,filtered.size.toLong,next)
  }
}
