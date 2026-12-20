package chronicle

import chronicle.api.JobState
import java.time.Instant
import java.util.UUID

/** The claim's rule, stated once for every archive ([[JobClaims]]; indexing-claim-order spec §2 and §5.3): which jobs a
  * claim may take, in which order, and which it ends on its way, as pure functions of what a store keeps of its queue.
  * A store that reads its queue out (an in-memory archive) asks here and applies the answer. PostgresArchive and
  * ClaimOrder state the same rule inside the statements of their claims, where no row is read out to be judged
  * (Jobs.claimable, Jobs.leased, Jobs.invalidated, Jobs.sized, the predicates and the ORDER BY of the candidate
  * statements, the loops of their probes): there this object is the rule's other statement, and the cases that run on
  * both stores hold the two together. */
object ClaimRule {
  /** The candidates of one owner that a claim of today's order may pass, and the probes of a claim of the waiting order
    * that may fail, before the claim gives up: on the owner, or as `Contended`. */
  val maxProbes = 8
  /** An owner a claim asks, as the claim found it: its target profile, its target epoch and its indexing epoch. Only an
    * enabled owner whose indexing is on makes one. */
  final case class Pair(owner: String,profile: String,targetEpoch: Long,indexingEpoch: Long)
  /** A job as a queue keeps it. `until`: the end of its lease while it is Running, of its hold while it is Queued (None:
    * neither); `total`: its recorded window count; `waitingSince` and `bulk`: since when it waits and its class (None
    * only for a job that an older release queued). */
  final case class Job(id: UUID,source: UUID,revision: Int,profile: String,state: JobState,attempts: Int,until: Option[Instant],indexingEpoch: Long,total: Option[Int],waitingSince: Option[Instant],bulk: Option[Boolean])
  /** A source: its owner, its head revision and whether it lives (not purged). */
  final case class Source(id: UUID,owner: String,head: Int,live: Boolean)
  /** A queue at the instant `now` of its store's clock. */
  final case class Queue(sources: Map[UUID,Source],jobs: List[Job],now: Instant,excluded: Set[UUID]=Set.empty) {
    /** The Running jobs of each source and profile. */
    private lazy val running: Map[(UUID,String),List[Job]] = jobs.filter(_.state==JobState.Running).groupBy(job => (job.source,job.profile))
    /** Whether a job of an older revision of the job's source and profile is Running, whatever its lease: the job waits
      * for it. */
    def blocked(job: Job): Boolean = running.getOrElse((job.source,job.profile),Nil).exists(_.revision<job.revision)
    /** The job of `pair`'s profile for the head revision of a live source of `pair`'s owner. */
    def head(job: Job,pair: Pair): Boolean = job.profile==pair.profile && sources.get(job.source).exists(source => source.live && source.owner==pair.owner && source.head==job.revision)
    /** The queue once `ended` are ended (superseded, or Failed): an ended job neither holds up a head nor is taken. */
    def without(ended: List[Job]): Queue = { val ids=ended.map(_.id).toSet; copy(jobs=jobs.filterNot(job => ids(job.id))) }
  }

  /** A valid lease (Jobs.leased): Running, and the clock is before the lease's end. At the end itself the lease is no
    * longer valid, and it has ended (`claimable`) only once the clock is past it. */
  def leased(state: JobState,until: Option[Instant],now: Instant): Boolean = state==JobState.Running && until.exists(_.isAfter(now))
  def leased(job: Job,now: Instant): Boolean = leased(job.state,job.until,now)
  /** A Running attempt made in another indexing epoch than `epoch`, its owner's current one (Jobs.invalidated). */
  def invalidated(state: JobState,indexingEpoch: Long,epoch: Long): Boolean = state==JobState.Running && indexingEpoch!=epoch
  def invalidated(job: Job,epoch: Long): Boolean = invalidated(job.state,job.indexingEpoch,epoch)
  /** A job a claim may take (Jobs.claimable): an invalidated Running attempt, whatever its lease and its attempts; else,
    * with fewer than Jobs.attemptLimit attempts charged, a Queued job that is not held (it has no hold, or the clock has
    * reached the hold's end) or a Running one whose lease has ended (the clock is past its end). */
  def claimable(job: Job,epoch: Long,now: Instant): Boolean =
    invalidated(job,epoch) || (job.attempts<Jobs.attemptLimit &&
      ((job.state==JobState.Queued && job.until.forall(!_.isAfter(now))) || (job.state==JobState.Running && job.until.exists(_.isBefore(now)))))
  /** A job deferred to the large-job lanes (Jobs.sized): Queued with a window count. */
  def sized(job: Job): Boolean = job.state==JobState.Queued && job.total.nonEmpty
  /** A job that a claim of today's order without the large-job permit passes by: sized, or with a window count above
    * LargeJobs.windows in whatever state. */
  def permitOnly(job: Job): Boolean = job.total.exists(_>LargeJobs.windows) || sized(job)
  /** A Running job of a revision older than its source's `head` that can never write again: its lease is not valid, or
    * its indexing epoch is older than `epoch`, its owner's. A claim ends it superseded. */
  def endedOlder(job: Job,head: Int,epoch: Long,now: Instant): Boolean =
    job.revision<head && job.state==JobState.Running && (!job.until.exists(_.isAfter(now)) || job.indexingEpoch<epoch)
  /** A Running attempt of `epoch` whose lease has ended and that was the job's last: a claim ends the job Failed
    * `lease-exhausted`. */
  def leaseExhausted(job: Job,epoch: Long,now: Instant): Boolean =
    job.state==JobState.Running && job.indexingEpoch==epoch && job.until.exists(_.isBefore(now)) && job.attempts>=Jobs.attemptLimit

  /** Source ids in the order of their bytes: the order of their canonical text, and PostgreSQL's of uuid values (not
    * java.util.UUID's own, which compares signed halves). */
  val sourceOrder: Ordering[UUID] = (left,right) => {
    val high=java.lang.Long.compareUnsigned(left.getMostSignificantBits,right.getMostSignificantBits)
    if(high!=0) high else java.lang.Long.compareUnsigned(left.getLeastSignificantBits,right.getLeastSignificantBits)
  }
  /** The waiting order: by `waitingSince`, a job without one after every job with one, then by source id. */
  val waitingOrder: Ordering[Job] =
    Ordering.by[Job,(Boolean,Instant)](job => (job.waitingSince.isEmpty,job.waitingSince.getOrElse(Instant.MIN))).orElse(Ordering.by[Job,UUID](_.source)(using sourceOrder))

  /** What a claim that asks `pairs` ends superseded before it selects: the jobs of older revisions of their sources, of
    * their profiles, that are `endedOlder`. */
  def superseded(queue: Queue,pairs: List[Pair]): List[Job] = pairs.flatMap { pair =>
    queue.jobs.filter(job => job.profile==pair.profile && queue.sources.get(job.source).exists(source => source.live && source.owner==pair.owner && endedOlder(job,source.head,pair.indexingEpoch,queue.now)))
  }
  /** What a claim ends `lease-exhausted` when it asks `pair`: the head jobs of the pair that are `leaseExhausted`, and
    * with each the jobs of its source and profile that are so too. */
  def exhausted(queue: Queue,pair: Pair): List[Job] = {
    val sources=queue.jobs.filter(job => queue.head(job,pair) && leaseExhausted(job,pair.indexingEpoch,queue.now)).map(_.source).toSet
    queue.jobs.filter(job => sources(job.source) && job.profile==pair.profile && leaseExhausted(job,pair.indexingEpoch,queue.now))
  }
  /** A candidate of `pair`: its head job of a live source, claimable, with no older revision's job Running. */
  def candidate(queue: Queue,job: Job,pair: Pair): Boolean = !queue.excluded(job.id) && queue.head(job,pair) && claimable(job,pair.indexingEpoch,queue.now) && !queue.blocked(job)
  /** Today's order within one owner: the candidates of `pair` in the order of their sources' ids; without the
    * large-job permit (`large` Skipped) the ones that are `permitOnly` left out. */
  def headCandidates(queue: Queue,pair: Pair,large: LargeJobs): List[Job] =
    queue.jobs.filter(job => candidate(queue,job,pair) && (large==LargeJobs.Admitted || !permitOnly(job))).sortBy(_.source)(using sourceOrder)

  /** A step of a lane of the waiting order: the candidates it admits by class (`bulk`; None: any, also a job without a
    * class) and by size (`sized`; None: any), and what a claim taken by it records. */
  final case class Step(bulk: Option[Boolean],sized: Option[Boolean],kind: ClaimStep) {
    def admits(job: Job): Boolean = bulk.forall(job.bulk.contains) && sized.forall(_==ClaimRule.sized(job))
  }
  /** The steps of `lane`, in order: a large lane the sized jobs, then any; a class lane the unsized jobs of its class, then
    * those of the other one, never a sized job (it defers one it sizes above LargeJobs.windows). */
  def steps(lane: ClaimLane): List[Step] = lane.kind match {
    case ClaimLane.Kind.Large => List(Step(None,Some(true),ClaimStep.Preferred),Step(None,None,ClaimStep.Borrowed))
    case ClaimLane.Kind.Bulk => List(Step(Some(true),Some(false),ClaimStep.Preferred),Step(Some(false),Some(false),ClaimStep.Borrowed))
    case ClaimLane.Kind.Fresh => List(Step(Some(false),Some(false),ClaimStep.Preferred),Step(Some(true),Some(false),ClaimStep.Borrowed))
  }
  /** The waiting order of one step: the candidates of every pair that the step admits, in `waitingOrder`, each with
    * its pair. */
  def laneCandidates(queue: Queue,pairs: List[Pair],step: Step): List[(Job,Pair)] = {
    val byOwner=pairs.map(pair => pair.owner -> pair).toMap
    queue.jobs.filter(step.admits).flatMap { job =>
      queue.sources.get(job.source).flatMap(source => byOwner.get(source.owner)).filter(pair => candidate(queue,job,pair)).map(job -> _)
    }.sortBy(_._1)(using waitingOrder)
  }

  /** Today's order within one owner, over its `candidates` in order: the first that is `free`. One that is not (another
    * claim took its job meanwhile, or another unit of work holds the job) is passed; after `maxProbes` passed ones the
    * owner yields nothing, although a later candidate may be free. */
  def firstFree[A](candidates: List[A])(free: A => Boolean): Option[A] = candidates.take(maxProbes).find(free)
  /** What a claim of the waiting order selects. */
  enum Selected[+A] {
    case Taken(candidate: A,step: Step)
    case Idle
    case Contended
  }
  /** The waiting order over a lane's `steps`: of each step in turn the first of its `candidates` (in order) that is
    * `free`; one that is not is passed for the step's next one, and a step's next step is asked only when it has no
    * candidate left that was not passed. `Contended` once `maxProbes` candidates were passed, `Idle` when no step has
    * one. (A store with concurrent claims also counts, against the same bound, a candidate that changed under its
    * probe, and asks the same step again.) */
  def select[A](steps: List[Step],candidates: Step => List[A])(free: A => Boolean): Selected[A] = {
    var passed=Set.empty[A]
    @scala.annotation.tailrec def step(remaining: List[Step]): Selected[A] = remaining match {
      case Nil => Selected.Idle
      case current::rest =>
        if(passed.size>=maxProbes) Selected.Contended
        else candidates(current).find(candidate => !passed(candidate)) match {
          case None => step(rest)
          case Some(candidate) if free(candidate) => Selected.Taken(candidate,current)
          case Some(candidate) => passed+=candidate; step(remaining)
        }
    }
    step(steps)
  }

  /** The attempts a take charges: one, or none when it replaces an invalidated Running attempt (it takes that attempt's
    * place, and its charge). */
  def charge(job: Job,pair: Pair): Int = if(invalidated(job,pair.indexingEpoch)) 0 else 1
  /** What a claim of the waiting order records of the job it takes, as the job was before the take (ClaimFacts). */
  def facts(lane: ClaimLane,step: Step,job: Job,pair: Pair): ClaimFacts =
    ClaimFacts(lane.index,step.kind,job.state.toString,job.until,job.waitingSince,job.bulk,invalidated(job,pair.indexingEpoch))

  /** The take of a claim: the job as it was, the pair whose epochs it is taken under, the attempts charged, and what a
    * claim of the waiting order records of it. */
  final case class Take(job: Job,pair: Pair,charge: Int,facts: Option[ClaimFacts])
  /** What one claim does to a queue: the jobs it ends superseded first, as a unit of its own; then, as one unit, the jobs
    * it ends `lease-exhausted` and the job it takes. `contended`: the claim took nothing because it passed
    * `maxProbes` candidates. */
  final case class Plan(superseded: List[Job],exhausted: List[Job],taken: Option[Take],contended: Boolean)
  /** A claim of today's order that asks `pairs` (the owners in the order of their ids): each owner in turn is relieved
    * of its lease-exhausted jobs and asked for its first free candidate; the owners after the one whose job is taken
    * are not reached. `free`: whether a candidate can be taken (always, where nothing else holds jobs). */
  def today(queue: Queue,pairs: List[Pair],large: LargeJobs,free: Job => Boolean): Plan = {
    val first=superseded(queue,pairs)
    @scala.annotation.tailrec def ask(current: Queue,remaining: List[Pair],exhausted: List[Job]): Plan = remaining match {
      case Nil => Plan(first,exhausted,None,false)
      case pair::rest =>
        val gone=ClaimRule.exhausted(current,pair); val relieved=current.without(gone)
        firstFree(headCandidates(relieved,pair,large))(free) match {
          case Some(job) => Plan(first,exhausted++gone,Some(Take(job,pair,charge(job,pair),None)),false)
          case None => ask(relieved,rest,exhausted++gone)
        }
    }
    ask(queue.without(first),pairs,Nil)
  }
  /** A claim of the waiting order for `lane` that asks `pairs`: every owner is relieved of its lease-exhausted jobs,
    * then the lane's steps are asked over the candidates of all of them. `free` as in `today`. */
  def waiting(queue: Queue,pairs: List[Pair],lane: ClaimLane,free: Job => Boolean): Plan = {
    val first=superseded(queue,pairs)
    val (relieved,gone)=pairs.foldLeft((queue.without(first),List.empty[Job])) { case ((current,exhausted),pair) =>
      val ended=ClaimRule.exhausted(current,pair); (current.without(ended),exhausted++ended)
    }
    if(pairs.isEmpty) Plan(first,Nil,None,false) else select(steps(lane),step => laneCandidates(relieved,pairs,step))(candidate => free(candidate._1)) match {
      case Selected.Taken((job,pair),step) => Plan(first,gone,Some(Take(job,pair,charge(job,pair),Some(facts(lane,step,job,pair)))),false)
      case Selected.Idle => Plan(first,gone,None,false)
      case Selected.Contended => Plan(first,gone,None,true)
    }
  }
}
