package chronicle.storage.mongodb

import chronicle.{Check, Claim, ClaimLane, ClaimOutcome, ClaimRule, ClaimScope, ClaimedMessages, DomainError, IndexLane, JobClaims, LargeJobs, OwnerTarget, RevisionBinding}
import chronicle.api.JobState
import java.util.UUID
import ponygirls.mongodb.{ReadUnit, WriteUnit}

/** The claims of the indexing queue in both orders (`JobClaims`): the claim's rule, `ClaimRule`, asked over what the
  * queue's indexes show of the queue in one state, and its answer applied. Nothing is decided here.
  *
  * '''What a claim reads''' ([[read]]), in one state: the owners it asks, from the users and their targets; then,
  * for each target profile and its asked owners, the Running jobs, whole ([[JobDocs.running]]), with the sources of
  * those that the rule can end or replace (a lease that is not valid, an attempt of another indexing epoch than its
  * owner's: a Running job under a valid lease in its owner's epoch only holds a head back, which needs no source);
  * and of the Queued jobs the first [[ClaimRule.maxProbes]] that match the stage, are due, have attempts left and are of no source
  * with a Running job of the profile that the rule leaves Running, in the order of the claim: today's order by
  * owner and source ([[JobDocs.today]]), the waiting order for each step of the lane by the time since which a job
  * waits and its source ([[JobDocs.waiting]]). Then the sources of the Queued jobs found. The rule is asked over
  * exactly these jobs and sources, at the unit's judging instant ([[JobDocs.judged]]): it takes a job only when the
  * job's own document and its source's in this state make it a candidate, so a read's selection decides which jobs
  * the rule looks at and never what a claim may take. A Queued job of a source that has a Running job of the
  * profile is not offered while the rule leaves that job Running: it waits for it, or is not its source's head
  * job. Where the rule ends the Running job superseded in this state, the Queued job that waited for it is offered
  * in the same read, so a unit that ends a job takes the job that the rule takes of the queue without it. The
  * store's own units leave no Queued job that is not its source's head job, so the first of those offered is the
  * rule's; a queue that a case planted otherwise can hold [[ClaimRule.maxProbes]] Queued jobs that are no
  * candidates in front of one that is, and a claim then takes none of them.
  *
  * '''A claim is a read and then units.''' The read ([[read]] in a unit that only reads) finds what the rule would
  * do; where that is nothing, the claim ends there and has written nothing: an idle lane's poll is a unit that only
  * reads. Otherwise a unit of its own ends superseded what the rule ends before it selects ([[supersede]]), where
  * the read found any, and those jobs stay ended whatever becomes of the rest of the claim; and one unit ([[take]])
  * ends the lease-exhausted jobs of the owners it asked and takes the job. Each unit reads the queue again and
  * decides in its own state: what the read found decides only whether a unit is made. So of two claims that read one state, in one process or in two, at most one takes a job: in a
  * process the second unit runs after the first and finds the job Running under the first's fence; between
  * processes the one that ends later is refused `conflict-with-writer`, has taken and ended nothing, and its caller
  * makes the claim again. No candidate is ever held by another unit, so none is passed and no claim ends
  * `Contended`.
  *
  * A job whose lease ends between a claim's units is found by the claim's last unit only: that unit ends it
  * superseded with its take, as the port allows (`JobClaims`, ''What it ends on its way''; the rule's plan of one
  * state is applied whole; a claim that then fails has ended nothing of it, and a later claim does).
  *
  * '''What a claim's unit writes.''' A document and [[Collection.entries]] index entries for each job it ends and
  * for the job it takes, and what the supersessions remove of the ended jobs' windows, which has a bound of its
  * own ([[CheckpointPorts.superseding]], [[CheckpointLimits.superseded]]). It ends at most the Running jobs it
  * read, [[JobLimits.running]] of them: 4097 documents and 20 485 index entries of jobs under production's bound,
  * and at most 4097 documents with as many index entries of what the ended jobs kept. Each unit counts what it is
  * about to write
  * and is refused beyond the bounds of a unit before its first write (`UnitTooLarge`), as the port lets a claim that
  * ends very many jobs be. */
private[mongodb] object Claims {
  /** The order of a claim: today's, with or without the large-job permit, or the waiting order for a lane. */
  enum Order {
    case Today(large: LargeJobs)
    case Waiting(lane: ClaimLane)
  }
  /** What a claim found in one state: the owners it asks, the jobs its reads selected, and the rule's plan over
    * them. */
  final case class Reading(pairs: List[ClaimRule.Pair], jobs: Map[UUID, StoredJob], plan: ClaimRule.Plan) {
    /** The rule would change nothing: no job to end and none to take. */
    def idle: Boolean = plan.superseded.isEmpty && plan.exhausted.isEmpty && plan.taken.isEmpty
  }
  /** The code of a job whose Running attempt's lease ended and was its last (`ClaimRule.leaseExhausted`). */
  val LeaseExhausted = "lease-exhausted"
  /** The owners a claim asks (`JobClaims`, ''Whom a claim asks''), in the store's order of their ids
    * ([[JobDocs.textOrder]]): enabled, indexing on, the target profile one of `profiles`. Two reads by id for one
    * owner, the users and the targets for all. */
  def pairs(unit: ReadUnit, profiles: Set[String], scope: ClaimScope, indexing: String => Indexing): List[ClaimRule.Pair] = {
    val owners: Vector[(StoredUser, OwnerTarget)] = scope match {
      case ClaimScope.Owner(owner) => Users.get(unit, owner).zip(Targets.get(unit, owner)).toVector
      case ClaimScope.AllOwners | ClaimScope.ForStage(_) =>
        val targets = Targets.all(unit)
        Users.all(unit).flatMap(user => targets.get(user.id).map(user -> _))
    }
    owners.filter((user, target) => user.enabled && profiles(target.profile)).flatMap { (user, target) =>
      val policy = indexing(user.id)
      Option.when(policy.allowed)(ClaimRule.Pair(user.id, target.profile, target.epoch, policy.epoch))
    }
      .sortBy(_.owner)(using JobDocs.textOrder).toList
  }

  /** What a claim of `order` finds in the unit's state ([[Claims]]). `limits`: how many owners one statement names,
    * and how many Running jobs a claim judges: with more of them Running the claim is refused, `internal`, because
    * each decides what the rule may take. */
  def read(unit: ReadUnit, profiles: Set[String], scope: ClaimScope, order: Order, indexing: String => Indexing, limits: JobLimits): Reading = {
    val asking = pairs(unit, profiles, scope, indexing)
    if (asking.isEmpty) Reading(Nil, Map.empty, ClaimRule.Plan(Nil, Nil, None, false)) else {
      val stage = scope match {
        case ClaimScope.ForStage(stage) => Some(stage)
        case _ => None
      }
      val jobs = new JobDocs.View(unit, None)
      val judged = JobDocs.judged(unit)
      val epochs = asking.map(pair => pair.owner -> pair.indexingEpoch).toMap
      val groups = asking.groupBy(_.profile).toVector.sortBy(_._1)(using JobDocs.textOrder).flatMap((profile, of) => of.map(_.owner).grouped(limits.asked).map(profile -> _))
      def sourcesOf(jobs: Vector[StoredJob], known: Map[UUID, ClaimRule.Source]): Map[UUID, ClaimRule.Source] =
        known ++ Sources.all(unit, jobs.map(_.source).distinct.filterNot(known.contains)).map((id, source) => id -> ClaimRule.Source(id, source.owner, source.head, !source.tombstone))
      val (_, selected, judgedRunning) = groups.foldLeft((0, Vector.empty[StoredJob], Map.empty[UUID, ClaimRule.Source])) { case ((judging, found, known), (profile, owners)) =>
        val running = JobDocs.running(jobs, profile, owners, limits.running - judging + 1)
        Check(judging + running.size <= limits.running, "internal", s"more than ${limits.running} jobs of the asked owners are Running")
        // A Running job under a valid lease in its owner's indexing epoch is no candidate and is ended in no way: the
        // rule reads no source for it.
        val sources = sourcesOf(running.filter(job => !ClaimRule.leased(job.ruled, judged) || !epochs.get(job.owner).contains(job.indexingEpoch)), known)
        // A Running job that the rule ends superseded in this state holds no head back in it.
        val ended = ClaimRule.superseded(ClaimRule.Queue(sources, running.map(_.ruled).toList, judged), asking).map(_.id).toSet
        val blocked = running.filterNot(job => ended(job.id)).map(_.source).distinct
        val queued = order match {
          case Order.Today(large) => JobDocs.today(jobs, profile, owners, judged, blocked, large == LargeJobs.Admitted, ClaimRule.maxProbes, stage)
          case Order.Waiting(lane) => ClaimRule.steps(lane).toVector.flatMap(step => JobDocs.waiting(jobs, profile, owners, judged, blocked, step, ClaimRule.maxProbes, stage))
        }
        // A Running head may itself be reclaimed. Exclude only claimable heads routed elsewhere, never
        // predecessors or exhausted attempts: the rule still needs those for blocking and cleanup.
        val forRule = running.filterNot(job => stage.exists(wanted => job.lane.exists(_ != wanted)) &&
          sources.get(job.source).exists(_.head == job.revision) && ClaimRule.claimable(job.ruled, epochs(job.owner), judged))
        (judging + running.size, found ++ forRule ++ queued, sources)
      }
      // A step of a lane that admits any job offers again what its sized step offered.
      val offered = selected.distinctBy(_.id)
      val sources = sourcesOf(offered.filter(_.state == JobState.Queued), judgedRunning)
      val queue = ClaimRule.Queue(sources, offered.map(_.ruled).toList, judged)
      Reading(asking, offered.map(job => job.id -> job).toMap, order match {
        case Order.Today(large) => ClaimRule.today(queue, asking, large, _ => true)
        case Order.Waiting(lane) => ClaimRule.waiting(queue, asking, lane, _ => true)
      })
    }
  }
  /** A claim's unit of its own before it selects: the Running jobs of older revisions that the rule ends superseded
    * in this unit's state, counted and admitted under the bounds of a unit (`limits`) before the first write. */
  def supersede(unit: WriteUnit, reading: Reading, limits: Limits): Unit = {
    val ended = JobDocs.superseding(unit, reading.plan.superseded.map(job => reading.jobs(job.id)), limits.jobs.checkpoints)
    limits.unit.admit(ended.documents, ended.indexEntries)
    ended.write(unit)
  }
  /** A claim's take, one unit: the rule's plan of this unit's state applied whole, the jobs it ends superseded, the
    * jobs it ends `lease-exhausted` (Failed under a new fence, without a lease or the stage of a last failure) and
    * the job it takes, Running under a new fence in its owner's epochs, leased from the unit's reading of the
    * store's clock, its window counts cleared, the attempts the rule charges added; its last failure and its count
    * of consecutive failures stay. Everything is counted and admitted under the bounds of a unit (`limits`), and
    * the claimed revision is read and its envelope decoded, before the first write: a claim of a revision that is
    * not there, or whose envelope cannot be read, is refused and has sent no write.
    * `revision`: the claimed revision's document, read where the caller says (a revision's document never changes,
    * so one that was read before the unit is the document of this state as long as the source lives, which the rule
    * has judged). `messages`: the reader of the claimed revision's messages ([[Content.claimed]]), which reads
    * nothing here: each of its reads is a unit of its own, after the claim. */
  def take(unit: WriteUnit, reading: Reading, scope: ClaimScope, leaseSeconds: Int, revision: (UUID, Int) => StoredRevision, messages: StoredRevision => ClaimedMessages, limits: Limits): Option[Claim] = {
    val ended = JobDocs.superseding(unit, reading.plan.superseded.map(job => reading.jobs(job.id)), limits.jobs.checkpoints)
    val exhausted = reading.plan.exhausted.map(job => reading.jobs(job.id))
    val taking = reading.plan.taken.map(taken => (taken, reading.jobs(taken.job.id)))
    val own = (exhausted.size + taking.size).toLong
    limits.unit.admit(ended.documents + own, ended.indexEntries + own * JobDocs.collection.entries)
    val claimed = taking.map { (taken, job) => val stored = revision(job.source, job.revision); (taken, job, stored, stored.request) }
    ended.write(unit)
    exhausted.foreach(job => JobDocs.put(unit, job.copy(state = JobState.Failed, error = Some(LeaseExhausted), failureStage = None, until = None, fence = job.fence + 1)))
    claimed.map { (taken, job, stored, snapshot) =>
      val running = job.copy(state = JobState.Running, attempts = job.attempts + taken.charge, fence = job.fence + 1, indexingEpoch = taken.pair.indexingEpoch,
        targetEpoch = taken.pair.targetEpoch, until = Some(unit.now.plusSeconds(leaseSeconds.toLong)), completed = 0, total = None,
        prefix = job.prefix.filter(_ => scope == ClaimScope.ForStage(IndexLane.Annotation) && taken.pair.targetEpoch == job.targetEpoch && taken.pair.indexingEpoch == job.indexingEpoch))
      JobDocs.put(unit, running)
      val reader = messages(stored)
      Claim(running.id, running.source, running.revision, running.fence, running.profile, snapshot, taken.pair.owner, taken.pair.targetEpoch, running.run,
        RevisionBinding.captured(stored.binding, running.source, running.revision, snapshot, reader), reader, new MongoAttempt(running.retryEpoch), taken.pair.indexingEpoch, taken.facts)
    }
  }
  /** The document of a claimed revision; a claim of a revision that is not there has nothing to index. */
  def revision(unit: ReadUnit, source: UUID, revision: Int): StoredRevision =
    Content.revision(unit, source, revision).getOrElse(throw DomainError("stale-claim", "archive revision no longer exists"))
}

/** `JobClaims` of the storage: a claim of either order as a read and then units ([[Claims]]). */
private[mongodb] trait ClaimPorts extends JobClaims with StorageUnits {
  def claim(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int, large: LargeJobs): Option[Claim] = claimed(profiles, scope, leaseSeconds, Claims.Order.Today(large))
  /** No claim of this storage ends `Contended`: no unit holds a job against another, so no candidate is passed. */
  def claimInLane(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int, lane: ClaimLane): ClaimOutcome =
    claimed(profiles, scope, leaseSeconds, Claims.Order.Waiting(lane)).fold(ClaimOutcome.Idle)(ClaimOutcome.Claimed(_))
  /** A claim: a unit that only reads, and units that write only where that read found work ([[Claims]]). A claim
    * that finds nothing to end and nothing to take has written nothing.
    *
    * The document of the revision that the claim would take is read outside the order of the units that write: a
    * revision's document never changes, and the unit that takes the job has judged in its own state that the
    * revision's source lives. Where the claim ends no job before it selects, the opening read fetches it. Where it
    * does, a unit of its own that only reads fetches it once those jobs are ended: a job that is endable when the
    * claim begins is ended whatever becomes of the rest of the claim (`JobClaims`, ''What it ends on its way''),
    * also where that read fails. */
  private def claimed(profiles: Set[String], scope: ClaimScope, leaseSeconds: Int, order: Claims.Order): Option[Claim] = {
    Check(profiles.nonEmpty && leaseSeconds >= 0, "invalid", "invalid claim profiles or lease")
    Check(profiles.subsetOf(executable.knownProfiles), "unavailable", "index policy is not executable; explicit rebuild required")
    def found(unit: ReadUnit): Claims.Reading = Claims.read(unit, profiles, scope, order, ownerIndexing(unit, _, None), limits.jobs)
    val (idle, superseding, taking, opened) = reading { unit =>
      val first = found(unit)
      val taking = first.plan.taken.map(taken => taken.job.source -> taken.job.revision)
      val superseding = first.plan.superseded.nonEmpty
      (first.idle, superseding, taking, if (superseding) None else taking.map((source, revision) => Claims.revision(unit, source, revision)))
    }
    if (idle) None else {
      val read = if (!superseding) opened else {
        unit(Units.Supersede)(unit => Claims.supersede(unit, found(unit), limits))
        taking.map((source, revision) => reading(Claims.revision(_, source, revision)))
      }
      unit(Units.Claim) { unit =>
        Claims.take(unit, found(unit), scope, leaseSeconds, (source, revision) => read.filter(stored => stored.source == source && stored.revision == revision).getOrElse(Claims.revision(unit, source, revision)),
          stored => Content.claimed(this, stored.extent), limits)
      }
    }
  }
}
