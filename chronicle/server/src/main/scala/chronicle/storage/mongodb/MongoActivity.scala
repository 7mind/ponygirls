package chronicle.storage.mongodb

import chronicle.{ActivityClaimOrderView, ActivityEvaluation, ActivityOrder, ActivityPositionKind, ActivityQueueSql, ActivityRows, ArchiveProjection, Check, DomainError, IndexProfileCatalog,
  MemoryActivityQueue, QueueSnapshot}
import chronicle.api.*
import java.time.{Clock, Instant}
import java.time.temporal.ChronoUnit
import java.util.UUID
import ponygirls.mongodb.ReadUnit
import scala.concurrent.duration.FiniteDuration

/** `ActivityIndex` on the MongoDB storage. Activity keeps no document of its own: what it shows of a job is the job's
  * document ([[JobDocs]]), which every unit that changes the job writes; of a source its document ([[Sources]]), which
  * the ingest writes with the source's first revision, a head switch sets the head of and a publication's switch the
  * published generation; of a revision its document ([[Revisions]]), written once by its ingest; of a collector its
  * document ([[Collectors]]), written by the unit of a newer report. A read is one unit that only reads, so all it
  * shows is of one state, and it waits for no unit that writes.
  *
  * '''Evaluated in the process.''' The expression's predicates, the sorts with their keyset cursors, the collectors'
  * union and counts and the claim-order view are `ActivityEvaluation`'s and `MemoryActivityQueue`'s, the one
  * evaluation of the stores that have no SQL for them, over what this class reads out: the owner's collectors, its
  * sources that were not removed, every job of those sources, and the description of every revision that such a job or
  * a head is of. So every page reads all of its owner's documents. The statements are few and each goes by an index:
  * the owner's sources by the index of an owner's source keys, its jobs by the index of an owner's jobs, the revisions
  * by their keys, [[MongoActivity.IdsAStatement]] a statement, each answering its envelope and its latest time and
  * nothing else of the revision. A read's snapshot is subject to the store's unit time limit and fails
  * `DeadlineExceeded` if it outlives that limit. '''What a read holds has no bound:''' it keeps the corpus until it
  * answers; MongoDB cannot interrupt evaluation in the process. Statements that filter,
  * sort and page on the server, with a bound of what one read may hold, are not built, as on ClickHouse.
  *
  * The claim-order reads also read the queue in the same unit: every user with its target, every job that is Queued
  * or Running, of every owner, by the index that a claim reads ([[JobDocs.Unfinished]]), and the sources of the other
  * owners' such jobs by their ids.
  *
  * '''The viewer''' is an enabled user with a target; `unauthorized` otherwise. Where the read is Activity's own, its
  * target is a profile that the store has registered, which a start of some deployment did ([[Registry]]), read in
  * the read's unit; `unavailable` otherwise. Whether this deployment executes the profile is asked of `catalog` by the
  * job list and the summary, which are `unavailable` otherwise, and not by the claim-order reads, which show such an
  * owner's jobs as `ProfileNotRun` without a rank.
  *
  * A source's published revision is shown while its owner's indexing is on ([[StorageUnits.ownerIndexing]]). A
  * source that was removed is not shown, nor are its jobs; a job or a head whose revision the store does not hold is
  * left out, as on the other stores.
  *
  * `clock`: a read is judged at its instant (a lease, a hold, a report's age), not at the store's clock, as
  * PostgreSQL's index judges its reads by the clock it is given; a read never asks the store's clock. `catalog`: the
  * profiles the deployment executes; `order`: its claim order. The ranks of today's order are counted owner by owner
  * in the order in which this store's claim asks the owners ([[JobDocs.textOrder]]). */
final class MongoActivity private[mongodb] (storage: StorageUnits, catalog: IndexProfileCatalog, order: ActivityClaimOrderView, clock: Clock) extends ActivityEvaluation(clock) {
  /** The viewing owner: `unauthorized` unless it is an enabled user with a target; where `registered`, `unavailable`
    * when its target is no profile that the store has registered. Two reads by the owner's id and one by the
    * profile's name, each under `within` as the read's other statements are. */
  private def viewer(unit: ReadUnit, owner: String, registered: Boolean, within: () => Option[FiniteDuration]): QueueSnapshot.Owner = {
    val target = Users.get(unit, owner, within()).filter(_.enabled).flatMap(_ => Targets.get(unit, owner, within())).getOrElse(throw DomainError("unauthorized", "owner disabled"))
    Check(!registered || Registry.get(unit, target.profile, within()).nonEmpty, "unavailable", "index profile has no verified descriptor")
    val indexing = storage.ownerIndexing(unit, owner, within())
    QueueSnapshot.Owner(owner, true, target.profile, target.epoch, indexing.allowed, indexing.epoch)
  }
  /** What a read found of the viewer: its collectors' reports, its sources that were not removed, the jobs of those
    * sources, and the descriptions of the revisions that the jobs and the heads are of. */
  private final case class Found(viewer: QueueSnapshot.Owner, reports: List[(CollectorProgressUpdate, Instant)], heads: Map[UUID, StoredSource], jobs: Vector[StoredJob],
    revisions: Map[(UUID, Int), DescribedRevision])
  /** `within` asks for the bound afresh at each read step, including each batch of revision descriptions.
    * `check` is also called between materialization steps; Activity's own reads use the runtime's limits. */
  private def found(unit: ReadUnit, owner: String, registered: Boolean, within: () => Option[FiniteDuration], check: () => Unit): Found = {
    val of = viewer(unit, owner, registered, within)
    val reports = Collectors.of(unit, owner, within())
    val sources = Sources.owned(unit, owner, within())
    check()
    val heads = sources.iterator.map(source => source.id -> source).toMap
    val storedJobs = JobDocs.read(unit, ContentRows.bounded(JobDocs.owned(Vector(owner)), within()))
    check()
    val jobs = storedJobs.filter(job => heads.contains(job.source))
    check()
    val wanted = (jobs.map(job => job.source -> job.revision) ++ heads.valuesIterator.map(source => source.id -> source.head)).distinct
    val revisions = wanted.grouped(MongoActivity.IdsAStatement).flatMap(keys => Content.descriptions(unit, keys, within())).toMap
    check()
    Found(of, reports, heads, jobs, revisions)
  }
  private def found(unit: ReadUnit, owner: String): Found = found(unit, owner, registered = true, () => None, () => ())
  /** `heads` and `jobs` of PostgreSQL's corpus with what its job page joins to them: the viewer's sources, each under
    * the collector of its head revision's namespace, and every job of theirs, of whatever revision and profile, with
    * its own revision's description and its read-side state (a Running attempt that its owner's indexing no longer
    * admits reads as parked, without its lease: [[StoredJob.shown]]). The latest time of a job's revision is its
    * messages' where they have one, before the end and the start of its description. */
  private def corpus(read: Found, now: Instant, check: () => Unit): ActivityRows = {
    val collectors = read.heads.valuesIterator.flatMap { source =>
      check()
      read.revisions.get((source.id, source.head)).map(revision => source.id -> collector(revision.request.source.collectorNamespace, read.reports))
    }.toMap
    val indexing = Indexing(read.viewer.allowed, read.viewer.indexingEpoch)
    val jobs = read.jobs.iterator.flatMap { job =>
      check()
      for (collectorId <- collectors.get(job.source); described <- read.revisions.get((job.source, job.revision))) yield {
        val request = described.request
        val source = read.heads(job.source)
        val last = described.last.orElse(ArchiveProjection.parsedTime(request.metadata.endedAt).map(_.toString)).orElse(ArchiveProjection.parsedTime(request.metadata.startedAt).map(_.toString))
        val session = SessionInfo(ContentView(job.revision, None), job.source, read.viewer.id, source.head, source.published.map(_.revision).filter(_ => read.viewer.allowed), request.metadata,
          request.source, request.completion, request.redacted)
        listed(job.shown(indexing), job.profile, job.revision == source.head, job.profile == read.viewer.profile, if (job.parkedUnder(indexing)) None else job.until, now, collectorId, session, last)
      }
    }.toList
    ActivityRows(collectors.toList, jobs, read.reports)
  }
  /** What the job list and collectors' union are made of for hints: of an enabled owner whatever its target
    * profile, as PostgreSQL's hints read their corpus. This read uses the caller's remaining allowance. */
  private[mongodb] def read(owner: String, now: Instant, deadline: MongoHintDeadline): ActivityRows = deadline.step {
    storage.reading(unit => corpus(found(unit, owner, registered = false, () => deadline.within, () => deadline.check()), now, () => deadline.check()))
  }
  /** The ordinary reads: only of an owner whose target profile this deployment executes. Activity's own statements
    * have no bound of their own, as PostgreSQL's Activity gives its statements none: the store's bound of a statement
    * ends one, and its bound of a unit the read. */
  protected def rows(owner: String, now: Instant): ActivityRows = storage.reading(ordinary(_, owner, now))
  override protected def evaluateRows[A](owner: String, now: Instant)(evaluate: ActivityRows => A): A =
    Reads.answered(storage, indexed = true)(unit => evaluate(ordinary(unit, owner, now)))

  private def ordinary(unit: ReadUnit, owner: String, now: Instant): ActivityRows = {
    val read = found(unit, owner)
    catalog.resolve(read.viewer.profile)
    corpus(read, now, () => ())
  }
  /** The queue as the claim-order view reads it, with the viewer's documents: every user that has a target as an
    * owner; the viewer's jobs, of whatever state; and every other job that is Queued or Running, each with its
    * source's owner, head and removal. A job that is neither Queued nor Running is no candidate of a claim and holds
    * up none, so the view of the viewer's jobs is the same without the other owners' finished ones. A job whose
    * source the store does not hold is left out. The order of the owners' ids is the store's own
    * ([[JobDocs.textOrder]]), in which its claim asks them, so the ranks of today's order (`ahead`, `largeAhead`),
    * which are counted owner by owner, are the ranks of this store's claims. */
  private def queue(unit: ReadUnit, read: Found, at: Instant): QueueSnapshot = {
    val targets = Targets.all(unit)
    val owners = Users.all(unit).flatMap(user => targets.get(user.id).map { target =>
      val indexing = storage.ownerIndexing(unit, user.id, None)
      user.id -> QueueSnapshot.Owner(user.id, user.enabled, target.profile, target.epoch, indexing.allowed, indexing.epoch)
    }).toMap
    val own = read.jobs.map(_.id).toSet
    val others = JobDocs.read(unit, JobDocs.Unfinished).filterNot(job => own(job.id))
    val sources = others.map(_.source).distinct.grouped(MongoActivity.IdsAStatement).flatMap(Sources.all(unit, _)).toMap
    QueueSnapshot(at, read.jobs.toList.map(job => QueueSnapshot.Row(job.ruled, read.viewer.id, read.heads(job.source).head, false)) ++
      others.toList.flatMap(job => sources.get(job.source).map(source => QueueSnapshot.Row(job.ruled, source.owner, source.head, source.tombstone))), owners, JobDocs.textOrder)
  }
  /** The claim-order reads: the owner's authority only (a retained target that this deployment does not execute is
    * no failure of the read), in one unit with the queue, and an observation instant of microseconds at which the
    * lease flags, the reasons, the candidates and the ranks are all judged. */
  private def claimReading[A](owner: String)(evaluate: (Found, MemoryActivityQueue, Instant) => A): A = {
    val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
    Reads.answered(storage, indexed = true) { unit =>
      val read = found(unit, owner)
      evaluate(read, new MemoryActivityQueue(queue(unit, read, now), read.viewer, catalog.knownProfiles, order, now), now)
    }
  }
  def claimOrderSummary(user: UserInfo): ActivityClaimOrderSummaryResult = claimReading(user.id) { (_, queue, now) =>
    ActivityClaimOrderSummaryResult(now.toString, queue.summary)
  }
  def claimOrderJobs(owner: String, query: ActivityClaimOrderJobsQuery): ActivityClaimOrderJobsResult = {
    val q = query.jobs
    val expression = parsed(q)
    claimReading(owner) { (read, queue, now) =>
      // A claim-order column's sort key of a row, and the kind of its cursor positions (PostgresActivity.claimOrderColumn).
      val ordered = query.order.map[(ActivityOrder, ActivityJob => Option[Value])] {
        case ActivityClaimOrderSort.WaitingSince => (ActivityOrder("", ActivityPositionKind.Time, true), row => time(queue.entry(row.job.id).job.waitingSince.map(_.toString)))
        case ActivityClaimOrderSort.JobClass => (ActivityOrder("", ActivityPositionKind.Text, true), row => queue.entry(row.job.id).job.bulk.flatMap(bulk => text(if (bulk) "bulk" else "fresh")))
        case ActivityClaimOrderSort.WaitingReason => (ActivityOrder("", ActivityPositionKind.Count, true), row => queue.entry(row.job.id).waiting.flatMap(reason => number(ActivityQueueSql.reasonOrder.indexOf(reason) + 1L)))
      }
      val page = jobPage(owner, q, expression, now, corpus(read, now, () => ()).jobs, Some(query.order), ordered)
      ActivityClaimOrderJobsResult(page, ActivityQueueSql.claimOrder(order.mode), page.jobs.map(row => queue.claimOrder(row.job.id)))
    }
  }
}
object MongoActivity {
  /** The ids that one statement of a read names: the keys of the revisions whose descriptions it answers, and the ids
    * of the sources of the other owners' unfinished jobs. A statement of a thousand keys is a request of some 50 KiB,
    * and the descriptions of 100 000 revisions came in 0.58 s by a thousand a statement and in 0.46 s by ten thousand
    * (the design's measurement 02): the smaller statement costs a fifth more and stays far from every bound of a
    * request. */
  val IdsAStatement = 1000
}
