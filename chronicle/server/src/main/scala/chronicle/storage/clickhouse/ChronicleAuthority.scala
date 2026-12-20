package chronicle.storage.clickhouse

import chronicle.{Check, Claim, DomainError, IndexLane, OwnerTarget, PrefixLease, SessionArchive}
import chronicle.api.JobState
import ponygirls.clickhouse.{ClickHouseFailure, KeyRange, ReadView, Row, WriteView}

/** What a unit knows of a claim at its head: the rows a claim's standing is judged by, as the unit read them
  * ([[Authority]]), and `stamp`, the store's clock of the unit.
  *
  * The revision's own row is not among them. A revision's row is put once and never changed, and it goes only with
  * its source, in the unit that writes the source's tombstone (the owner's purge): a source that lives with a head not
  * older than the claim's revision has that revision, with the binding the claim was handed. So the source's row
  * stands for the revision's, which can measure megabytes (`StorageLimits.rowBytes`) and would travel with every
  * renewal. That the claim itself is of that revision is its binding's own comparison.
  *
  * @param indexing the owner's effective indexing choice and epoch as the unit finds them
  * @param executed whether this deployment executes the claim's profile */
private[clickhouse] final case class Standing(claim: Claim, job: Option[StoredJob], source: Option[StoredSource], user: Option[StoredUser], target: Option[OwnerTarget],
  indexing: Ingest.Indexing, executed: Boolean, stamp: Long) {
  /** The claim's owner is enabled and has the claim's target, whatever its indexing. */
  def targeted: Boolean = user.exists(_.enabled) && target.contains(OwnerTarget(claim.profile, claim.targetEpoch)) && executed
  /** The owner's indexing admits the claim: on, in the claim's indexing epoch. */
  def admitted: Boolean = indexing.allowed && indexing.epoch == claim.indexingEpoch
  /** The head revision of the claim's live source, while it is not older than the claim's revision. */
  def head: Option[Int] = source.filter(stored => stored.owner == claim.owner && stored.head >= claim.revision && !stored.tombstone).map(_.head)
  /** The claim's job as it stands under the claim's fence and run, whatever its state: where a record of the claim's
    * attempt left it. */
  def standing: Option[StoredJob] = job.filter(stored => claim.fence >= 0L && head.nonEmpty && stored.id == claim.jobId && stored.source == claim.sessionId && stored.revision == claim.revision &&
    stored.profile == claim.profile && stored.fence == claim.fence && stored.run == claim.runId && stored.indexingEpoch == claim.indexingEpoch)
  /** The job while it is Running under the claim's fence and run, whatever its lease. */
  def held: Option[StoredJob] = standing.filter(_.state == JobState.Running)
  /** The job while the claim's lease has not ended, by the store's clock of this unit. */
  def leased: Option[StoredJob] = held.filter(_.until.exists(_ > ClickHouseJobTimes.fromMillis(stamp)))
  /** The claim is current and its owner's indexing admits it (`SessionArchive`, ''Claims and the store's clock''):
    * its job, and the head revision of its source. */
  def current: Option[(StoredJob, Int)] = if (!(targeted && admitted && claim.revisionBinding.matches(claim))) None else for { head <- head; job <- leased } yield (job, head)
}

/** The claim's authority at this view: the reads a fenced unit makes of a claim, in one statement, with whatever else
  * the unit compares before it writes (the design's M3 and M7). Every operation of a claim asks here and nowhere
  * else, so each is decided on the same four rows of one state: the job (`ch.job`), its source (`ch.src`), the owner's
  * user row (`ch.user`) and the owner's target (`ch.target`).
  *
  * A unit that writes on the strength of a claim that is current also relies on the claim's lease
  * ([[rely]]): the server refuses its block once the lease has ended, so the lease is judged by the store's clock
  * twice, at the unit's opening read and at its commit, and a lease that ends inside the unit leaves nothing of it. */
private[clickhouse] object Authority {
  import ChronicleKinds.*
  def stale: Nothing = throw DomainError("stale-claim", "indexing claim is no longer current")
  /** The keys of the rows a claim's standing is judged by; none of an owner whose id no key of this store holds. */
  def keys(claim: Claim): Vector[(String, String)] = Vector(Job.name -> Job.key(claim.jobId), Src.name -> Src.key(claim.sessionId)) ++
    (if (Keys.fits(claim.owner)) Vector(User.name -> User.key(claim.owner), Target.name -> Target.key(claim.owner), OwnerAccess.preference(claim.owner)) else Vector.empty)
  /** The claim's standing at the unit's head, with the rows under `more` and `ranges`, all read in one statement. */
  def read(view: ReadView, claim: Claim, policy: ponygirls.auth.IndexingPolicy, executed: Set[String], more: Vector[(String, String)] = Vector.empty,
    ranges: Vector[KeyRange] = Vector.empty): (Standing, Vector[Option[Row]], Vector[Vector[Row]]) = {
    val own = keys(claim)
    val found = Reads.all(view, own ++ more, ranges)
    def row(kind: Kind): Option[Row] = own.indexWhere(_._1 == kind.name) match { case -1 => None; case index => found.rows(index) }
    (Standing(claim, row(Job).map(stored => JobRows.value(Job, stored.body)), row(Src).map(SrcRow.value), row(User).map(UserRow.value), row(Target).map(TargetRow.value(_)._2),
      OwnerAccess.indexing(Option.when(own.size > 2)(found.rows(4)).flatten, policy), executed(claim.profile), view.stamp), found.rows.drop(own.size), found.ranges)
  }
  /** The unit relies on the lease of `job`, a job whose lease the unit found valid. */
  def rely(view: WriteView, job: StoredJob): Unit = view.relyOnLease(ClickHouseJobTimes.leaseMillis(job.until.getOrElse(throw DomainError("internal", "a leased job has a lease"))))
}

/** What the operations of a claim ask of the storage beside its units: the claim's authority at a unit's view, and
  * what a unit that relied on the claim's lease answers when the lease ended at its commit. */
private[clickhouse] trait ClaimUnits extends StorageUnits {
  protected def standing(view: ReadView, claim: Claim, more: Vector[(String, String)] = Vector.empty, ranges: Vector[KeyRange] = Vector.empty): (Standing, Vector[Option[Row]], Vector[Vector[Row]]) =
    Authority.read(view, claim, indexingPolicy, knownProfiles, more, ranges)
  /** A prefix is fenced by its own token and clock, not the current annotation attempt. Read the security epoch
    * with the same authority rows so a disable followed by a reactivation cannot resurrect an old token. */
  protected def prefixStanding(view: ReadView, ticket: PrefixLease, more: Vector[(String, String)] = Vector.empty):
      (Option[(StoredJob, StoredPrefix)], Vector[Option[Row]]) = {
    val claim = ticket.claim
    val (found, rows, _) = standing(view, claim, (ChronicleKinds.Epoch.name -> ChronicleKinds.SecurityKey) +: more)
    val security = rows.head.map(EpochRow.value).getOrElse(Epochs.security(view))
    val current = for {
      job <- found.job if claim.fence == -1L && found.targeted && found.admitted && found.head.contains(claim.revision) &&
        claim.revisionBinding.matches(claim) && job.prefixAllowed(view.stamp) && job.id == claim.jobId && job.source == claim.sessionId &&
        job.revision == claim.revision && job.run == claim.runId && job.owner == claim.owner && job.profile == claim.profile &&
        job.targetEpoch == claim.targetEpoch && job.indexingEpoch == claim.indexingEpoch && job.retryEpoch == ClickHouseAttempt.epoch(claim)
      prefix <- job.prefix if prefix.first == ticket.first && ticket.ready <= prefix.ready && prefix.until.exists(_ > view.stamp) &&
        prefix.grant.contains(StoredPrefix.Grant(ticket.token, ticket.ready, security))
    } yield job -> prefix
    current -> rows.tail
  }
  /** A unit that relied on a claim's lease and whose block the server refused because that lease had ended: nothing of
    * it exists, and its operation answers `ended`, what it answers a claim that is no longer current. */
  protected def leased[A](ended: => A)(operation: => A): A =
    try operation catch { case failure: ClickHouseFailure if failure.kind == ClickHouseFailure.Kind.LeaseEnded => ended }
  /** The job of a claim that may write the ledger or accepted work: the claim is current and, with `prefix` (the
    * window has committed kept parts), its revision is its source's head; `stale-claim` otherwise. */
  protected def authorized(standing: Standing, prefix: Boolean): StoredJob = {
    val job = standing.current.filter((_, head) => !prefix || head == standing.claim.revision).map(_._1).getOrElse(Authority.stale)
    Check(job.retryEpoch == ClickHouseAttempt.epoch(standing.claim), "internal", "the claim's attempt was not handed out by this archive")
    job
  }
}

/** What `renew`, `progress`, `defer` and `handoff` write of a claim's job, each the work of one unit after the claim's authority
  * was read ([[Authority]]). A lease's end is counted from the unit's stamp, the store's clock, and never from this
  * process's. */
private[clickhouse] object Fenced {
  private def seconds(stamp: Long, seconds: Long): Long = Math.addExact(stamp, Math.multiplyExact(seconds, 1000L))
  def renew(view: WriteView, standing: Standing, leaseSeconds: Int, progressed: Boolean): Boolean = standing.current match {
    case None => false
    case Some((job, _)) =>
      Authority.rely(view, job)
      JobRows.put(view, job.copy(until = Some(ClickHouseJobTimes.fromMillis(seconds(view.stamp, leaseSeconds.toLong))), consecutive = if (progressed) 0 else job.consecutive))
      true
  }
  def progress(view: WriteView, standing: Standing, completed: Int, total: Int): Boolean = standing.current.exists { (job, _) =>
    job.completed <= completed && job.total.forall(_ == total) && {
      if (job.completed != completed || !job.total.contains(total)) {
        Authority.rely(view, job)
        JobRows.put(view, job.copy(completed = completed, total = Some(total)))
      }
      true
    }
  }
  /** A deferral records a size without changing the route. A handoff changes the route and clears the size. */
  def requeue(view: WriteView, standing: Standing, total: Option[Int], next: Option[IndexLane]): Boolean = standing.current match {
    case None => false
    case Some((job, head)) =>
      Authority.rely(view, job)
      // A job of an older revision is never queued again: it ends superseded instead.
      if (head > standing.claim.revision) { Partials.superseded(view, Seq(job.copy(total = total.orElse(job.total)))); false }
      else {
        JobRows.put(view, job.copy(state = JobState.Queued, attempts = job.attempts - 1, until = None, fence = job.fence + 1,
          completed = 0, total = total, route = next.orElse(job.route), prefix = job.prefix.filterNot(_ => next.contains(IndexLane.Embedding))))
        true
      }
  }
}

/** `renew`, `progress`, `defer`, `handoff` and `authorizeModelDispatch` of `SessionArchive`: each one unit that reads the claim's
  * authority and, where the claim is current, writes the job; the authorization a unit that only reads. A renewal
  * that lost its claim says so: it answers false, at its read or when the server refused its block because the lease
  * had ended meanwhile. */
private[clickhouse] trait ClaimOperations extends SessionArchive with ClaimUnits {
  def renew(claim: Claim, leaseSeconds: Int): Boolean = {
    Check(leaseSeconds > 0, "invalid", "invalid claim lease")
    leased(false)(unit(Units.Renew)(view => Fenced.renew(view, standing(view, claim)._1, leaseSeconds, ClickHouseAttempt.of(claim).progressed)))
  }
  /** A read: the claim's authority at one head. */
  def authorizeModelDispatch(claim: Claim): Unit = reading { view => authorized(standing(view, claim)._1, prefix = false); () }
  def progress(claim: Claim, completedWindows: Int, totalWindows: Int): Boolean = {
    Check(completedWindows >= 0 && totalWindows >= completedWindows, "invalid", "invalid indexing progress")
    leased(false)(unit(Units.Progress)(view => Fenced.progress(view, standing(view, claim)._1, completedWindows, totalWindows)))
  }
  def defer(claim: Claim, totalWindows: Int): Boolean = {
    Check(totalWindows >= 0, "invalid", "invalid indexing progress")
    leased(false)(unit(Units.Defer)(view => Fenced.requeue(view, standing(view, claim)._1, Some(totalWindows), None)))
  }
  def handoff(claim: Claim, next: IndexLane): Boolean =
    leased(false)(unit(Units.Handoff)(view => Fenced.requeue(view, standing(view, claim)._1, None, Some(next))))

  def offerPrefix(claim: Claim, first: Int, ready: Int): Unit = {
    Check(first >= 0 && ready > first, "invalid", "invalid accepted prefix")
    leased(Authority.stale)(unit(Units.OfferPrefix) { view =>
      val job = standing(view, claim)._1.current.collect {
        case (job, head) if head == claim.revision && job.owner == claim.owner && job.targetEpoch == claim.targetEpoch &&
          job.retryEpoch == ClickHouseAttempt.epoch(claim) => job
      }.getOrElse(Authority.stale)
      Authority.rely(view, job)
      val next = job.prefix.filter(_.first == first).fold(StoredPrefix(first, ready, first, None, None))(p => p.copy(ready = p.ready.max(ready)))
      JobRows.put(view, job.copy(route = Some(IndexLane.Annotation), prefix = Some(next)))
    })
  }
  def authorizePrefix(ticket: PrefixLease): Unit = reading { view =>
    if (prefixStanding(view, ticket)._1.isEmpty) Authority.stale
  }
  def renewPrefix(ticket: PrefixLease, leaseSeconds: Int): Boolean = {
    Check(leaseSeconds > 0, "invalid", "invalid prefix lease")
    leased(false)(unit(Units.RenewPrefix) { view =>
      prefixStanding(view, ticket)._1.exists { (job, prefix) =>
        prefix.rely(view)
        val until = Math.addExact(view.stamp, Math.multiplyExact(leaseSeconds.toLong, 1000L))
        JobRows.put(view, job.copy(prefix = Some(prefix.copy(until = Some(until)))))
        true
      }
    })
  }
  def finishPrefix(ticket: PrefixLease, completed: Boolean, delaySeconds: Int): Boolean = leased(false)(unit(Units.FinishPrefix) { view =>
    Check(delaySeconds >= 0, "invalid", "invalid prefix delay")
    prefixStanding(view, ticket)._1.exists { (job, prefix) =>
      prefix.rely(view)
      val until = Option.when(delaySeconds > 0)(Math.addExact(view.stamp, Math.multiplyExact(delaySeconds.toLong, 1000L)))
      val next = prefix.copy(completed = if (completed) ticket.ready else prefix.completed, grant = None, until = until)
      JobRows.put(view, job.copy(prefix = Some(next)))
      true
    }
  })
}
