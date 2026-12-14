package chronicle.storage.clickhouse

import chronicle.{Check, DomainError}
import chronicle.api.JobState
import ponygirls.clickhouse.{Parameter, ReadLimits, ReadView, Row, SnapshotQuery, SnapshotTable, WriteView}

/** A job on a status page as the store's statement finds it: what its row costs the page as the page shows it and,
  * where the statement fetched it, the job as it is kept. */
private[clickhouse] final case class ListedJob(id: String, cost: Long, job: Option[StoredJob])

/** The status page of the jobs of some owners' sources (`SessionReads.statuses`), over the jobs' rows by owner
  * (`ch.jobby`).
  *
  * A job is shown as it is kept, but for a Running job that its owner's indexing no longer admits (indexing off, or
  * in another indexing epoch than the job's attempt): that one is shown parked, as the record of its attempt will
  * leave it ([[StoredJob.parked]]). A page charges what it shows, before it fetches a job: the row of each job holds
  * what the job costs as it is kept and what it costs parked, and its attempt's indexing epoch, in typed columns,
  * and the statement takes the one or the other by the owner's indexing. */
private[clickhouse] object Statuses {
  import ChronicleKinds.JobBy
  /** Whether a status page shows `job` parked under its owner's `indexing`. */
  def parked(job: StoredJob, indexing: Ingest.Indexing): Boolean = job.state == JobState.Running && (!indexing.allowed || job.indexingEpoch != indexing.epoch)
  def shown(job: StoredJob, indexing: Ingest.Indexing): chronicle.api.JobInfo = (if (parked(job, indexing)) job.parked else job).info
  /** A page of the jobs of `owners`' sources, every owner's indexing `indexing`: their count and the jobs from the
    * `offset`-th on, at most `limit`, in the order of their ids' texts, each with what its row costs as it is shown;
    * with the jobs themselves where `fetched`. One statement, so the count and the page are of one reading of the
    * owners' jobs. `bound`: its own time bound. */
  def page(view: ReadView, access: OwnerAccess.Relation, offset: Int, limit: Int, fetched: Boolean, bound: Option[scala.concurrent.duration.FiniteDuration]): (Int, Vector[ListedJob]) = {
    val table = access.table("jobs", JobBy)
    val where = access.admission("key", indexed = false)
    val parked = if (!access.shared) "{allowed:UInt8} = 0 OR toInt64OrZero(a1[2]) != {epoch:Int64}" else
      s"NOT (${access.admission("key", indexed = true)}) OR toInt64OrZero(a1[2]) != 0 AND ${access.preferenceEpoch("key")} NOT IN (SELECT key FROM acl_preferences) OR (${access.preferenceEpoch("key")}, toInt64OrZero(a1[2])) NOT IN (SELECT key, n1 FROM acl_preferences) AND ${access.preferenceEpoch("key")} IN (SELECT key FROM acl_preferences)"
    val cost = s"if(n1 = ${JobRows.state(JobState.Running)} AND ($parked), toInt64OrZero(a1[1]), n2)"
    val parameters = if (access.shared) access.parameters else List("allowed" -> Parameter.Whole(if (access.own.allowed) 1L else 0L), "epoch" -> Parameter.Whole(access.own.epoch))
    // A job's id is the last component of its key, 36 characters.
    val page = s"SELECT key, ${if (fetched) "body" else "''"} AS body, $cost AS cost FROM jobs WHERE $where ORDER BY substring(key, -36) ASC LIMIT {limit:UInt64} OFFSET {offset:UInt64}"
    val rows = view.select(SnapshotQuery(s"SELECT toUInt8(0) AS part, '' AS id, '' AS body, toInt64(count()) AS number FROM jobs WHERE $where UNION ALL " +
      s"SELECT toUInt8(1) AS part, substring(key, -36) AS id, body, cost AS number FROM ($page)", table :: access.tables(indexed = true),
      List("limit" -> Parameter.Whole(limit.toLong), "offset" -> Parameter.Whole(offset.toLong)) ++ parameters, bound)) { record =>
      (record.whole("part"), record.text("id"), record.whole("number"), Option.when(fetched && record.whole("part") == 1L)(JobRows.value(JobBy, record.text("body"))))
    }
    val total = rows.collect { case (0L, _, number, _) => number } match {
      case Vector(count) if count.isValidInt => count.toInt
      case _ => throw DomainError("projection", "job projection missing")
    }
    total -> rows.collect { case (1L, id, cost, job) => ListedJob(id, cost, job) }.sortBy(_.id)
  }
}

/** What a start and the operator's renewal of the claim order do to the queue (`ArchiveLifecycle`). */
private[clickhouse] object QueueStart {
  import ChronicleKinds.*
  /** Retried jobs need no cohort lookup. Otherwise resolve the owner-qualified exact run, including at epoch zero,
    * then judge the member's source, revision and target. An earlier publication on another space of the same
    * annotation identity is bulk too; a publication of this space or another identity is not. */
  private def bulkWork(view: ReadView, jobs: Vector[(StoredJob, StoredSource)]): Set[java.util.UUID] = {
    val (retried, ordinary) = jobs.map(_._1).partition(_.retryEpoch > 0L)
    val linked = ordinary.grouped(ReadLimits.MaxKeys).flatMap { group =>
      val keys = group.map(job => CohortRun.name -> CohortRun.key(job.owner, job.id, job.run))
      group.zip(Reads.all(view, keys).rows).flatMap { (job, row) => row.map { held =>
        val link = RunMemberLinkRow.value(held)
        if (link.ref.owner != job.owner || link.job != job.id || link.run != job.run) Stored.broken(CohortRun)
        job -> link.ref
      }}
    }.toVector
    val members = linked.grouped(ReadLimits.MaxKeys).flatMap { group =>
      val keys = group.map((_, ref) => CohortMember.name -> CohortMemberRow.key(ref))
      group.zip(Reads.all(view, keys).rows).flatMap { case ((job, ref), row) =>
        val member = row.map(CohortMemberRow.value).getOrElse(Stored.broken(CohortRun))
        if (member.ref != ref || member.job != job.id || member.run != job.run) Stored.broken(CohortRun)
        Option.when(member.ref.source == job.source && member.revision == job.revision && member.profile == job.profile)(member)
      }
    }.toVector
    val targets = members.map(_.ref.owner).distinct.grouped(ReadLimits.MaxKeys).flatMap { owners =>
      Reads.all(view, owners.map(owner => Target.name -> Target.key(owner))).rows.flatten.map(TargetRow.value)
    }.toMap
    val alreadyBulk = retried.iterator.map(_.id).toSet ++ members.iterator.filter(member =>
      targets.get(member.ref.owner).contains(chronicle.OwnerTarget(member.profile, member.targetEpoch))).map(_.job)
    val profiles = new ClickHouseSpaceRetarget.Profiles(view)
    val publications = scala.collection.mutable.Map.empty[java.util.UUID, Option[(String, Int)]]
    alreadyBulk ++ jobs.iterator.collect { case (job, source) if !alreadyBulk(job.id) && source.published.nonEmpty && (for {
      pointed <- publications.getOrElseUpdate(source.id, ClickHouseSpaceRetarget.publication(view, source))
      if pointed._1 != job.profile
      earlier <- profiles.get(pointed._1)
      target <- profiles.get(job.profile)
    } yield earlier.space != target.space && earlier.identifies(target)).contains(true) => job.id }
  }
  /** Page the admitted queue, not the underlying index (which may still hold jobs of purged sources). */
  def unfinished(view: ReadView, bytes: Long): Vector[(StoredJob, StoredSource)] = {
    val ids = Paged.all(view, SnapshotTable("queue", JobQ.name, ""), "n1", bytes, None)(row => Stored.id(JobQ, row.text("key")))
    val jobs = ids.grouped(ReadLimits.MaxKeys).toVector.flatMap(group => Reads.all(view, group.map(id => Job.name -> Job.key(id))).rows.flatten).map(row => JobRows.value(Job, row.body))
    Check(jobs.size == ids.size && jobs.forall(_.unfinished), "internal", "the queue's index names a job that is not in the queue")
    val heads = jobs.map(_.source).distinct.grouped(ReadLimits.MaxKeys).toVector.flatMap(group => Reads.all(view, group.map(source => Src.name -> Src.key(source))).rows.flatten)
      .map(SrcRow.value).map(source => source.id -> source).toMap
    jobs.map { job =>
      val source = heads.getOrElse(job.source, Stored.broken(JobQ))
      if (source.tombstone || source.owner != job.owner) Stored.broken(JobQ)
      job -> source
    }
  }
  /** The first phase's work on jobs, in the port's order: the unfinished jobs of revisions older than their source's
    * head end superseded as every supersession of this store ends a job (`StoredJob.superseded`: whatever lease they
    * had, and without the stage of a last failure, as PostgreSQL's start leaves them), with the partial answers kept
    * for them; then every unfinished job without a time since which it waits, or without a class, is given the
    * missing one, the phase's one time and `bulkWork`. Returns how many jobs were so filled. No job that ended
    * superseded before this start has a partial answer left: every unit that ends one removes them ([[Partials]]). */
  def start(view: WriteView, jobs: Vector[(StoredJob, StoredSource)]): Int = {
    val (older, heads) = jobs.partition((job, source) => source.head > job.revision)
    Partials.superseded(view, older.map(_._1))
    val missing = heads.filter((job, _) => job.waitingSince.isEmpty || job.bulk.isEmpty)
    val bulk = bulkWork(view, missing.filter(_._1.bulk.isEmpty))
    missing.foreach((job, _) => JobRows.put(view, job.copy(waitingSince = job.waitingSince.orElse(Some(JobWait.fromMillis(view.stamp))), bulk = job.bulk.orElse(Some(bulk(job.id))))))
    missing.size
  }
  /** `reseedClaimOrder`: every unfinished job waits from the unit's one time and is filed by `bulkWork`. */
  def reseed(view: WriteView, bytes: Long): chronicle.ClaimOrderReseed = {
    val jobs = unfinished(view, bytes)
    val bulk = bulkWork(view, jobs)
    jobs.foreach((job, _) => JobRows.put(view, job.copy(waitingSince = Some(JobWait.fromMillis(view.stamp)), bulk = Some(bulk(job.id)))))
    chronicle.ClaimOrderReseed(jobs.size, bulk.size)
  }
}
