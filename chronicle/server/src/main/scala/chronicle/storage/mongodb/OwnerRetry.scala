package chronicle.storage.mongodb

import chronicle.{Check, DomainError, IndexProfileCatalog, OwnerTarget, StorageFailure, StorageFailureClass, UnmatchedDecision, Wire}
import chronicle.api.{JobState, MassRetryCounts, MassRetryPlan, MassRetryResult, RetryFailedCounts, RetryFailedPlan, RetryFailedResult}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.mongodb.{Query, ReadUnit, Stored, WriteUnit}

private[mongodb] final class OwnerRetry(storage: StorageUnits, profiles: IndexProfileCatalog) {
  private val HashVersion = "retry-current-failed-v1"

  private def authorized(view: ReadUnit, owner: String): (OwnerTarget, Indexing) = {
    Check(Users.get(view, owner).exists(_.enabled), "unauthorized", "owner disabled")
    val target = Targets.get(view, owner).getOrElse(throw DomainError("internal", "owner target is unavailable"))
    profiles.resolve(target.profile)
    val indexing = storage.ownerIndexing(view, owner, None)
    Check(indexing.allowed, "forbidden", "indexing is disabled for this account")
    (target, indexing)
  }
  private def text(value: String): Unit =
    Check(value != null && value.nonEmpty && !value.contains('\u0000') && UTF_8.newEncoder().canEncode(value), "invalid", "invalid retry identifier")

  private def selection(view: ReadUnit, owner: String): (RetryFailedPlan, Vector[StoredJob]) = {
    val (target, indexing) = authorized(view, owner)
    val heads = Sources.owned(view, owner, None).filterNot(_.tombstone).map(source => source.id -> source.head).toMap
    val jobs = JobDocs.read(view, JobDocs.owned(Seq(owner))).filter(job => heads.contains(job.source))
    val failed = jobs.filter(_.state == JobState.Failed)
    def revision(job: StoredJob): Boolean = heads(job.source) == job.revision
    def profile(job: StoredJob): Boolean = target.profile == job.profile
    val eligible = failed.filter(job => revision(job) && profile(job))
    val current = jobs.filter(job => revision(job) && profile(job))
    val counts = RetryFailedCounts(eligible.size.toLong,
      failed.count(job => !revision(job) && profile(job)).toLong,
      failed.count(job => revision(job) && !profile(job)).toLong,
      failed.count(job => !revision(job) && !profile(job)).toLong,
      current.count(_.state == JobState.Queued).toLong, current.count(_.state == JobState.Running).toLong,
      current.count(_.state == JobState.Complete).toLong)
    val version = if (indexing.epoch == 0L) HashVersion else s"$HashVersion:indexing-epoch:${indexing.epoch}"
    val input = Json.arr(Json.fromString(version), Json.fromString(owner), Json.fromString(target.profile),
      Json.fromValues(eligible.map(job => Json.arr(Json.fromString(job.id.toString), Json.fromLong(job.fence)))))
    (RetryFailedPlan(target.profile, Wire.hash(Wire.canonical(input)), counts), eligible)
  }
  def plan(view: ReadUnit, owner: String): RetryFailedPlan = {
    text(owner)
    selection(view, owner)._1
  }
  def failed(view: WriteUnit, changes: AccountWrites, owner: String, request: UUID, profile: String, hash: String, confirm: Boolean): RetryFailedResult = {
    text(owner)
    text(profile)
    Check(request != null && hash != null && hash.matches("[0-9a-f]{64}") && confirm, "invalid", "valid retry hash and explicit confirmation required")
    val (plan, jobs) = selection(view, owner)
    Check(plan.targetProfile == profile && plan.selectionHash == hash, "conflict", "retry selection changed; preview again")
    val queued = jobs.map(job => job -> reset(view, job, bulk = true))
    changes.admit(queued.size, queued.iterator.map((before, after) => JobDocs.changeEntries(before, after).toLong).sum)
    queued.foreach((_, job) => JobDocs.put(view, job))
    RetryFailedResult(request, profile, jobs.size.toLong, plan.counts)
  }
  def one(view: WriteUnit, changes: AccountWrites, owner: String, id: UUID): Unit = {
    val (target, _) = authorized(view, owner)
    val current = for {
      job <- JobDocs.get(view, id)
      source <- Sources.get(view, job.source) if source.owner == owner && !source.tombstone
    } yield (job, source)
    val (job, source) = current.getOrElse(throw DomainError("not-found", "job not found"))
    Check(job.revision == source.head, "conflict", "job superseded by a newer archive revision")
    Check(job.profile == target.profile, "conflict", "job superseded by the target model profile")
    val windows = ids(view, Windows.collection, Windows.ofJob(job.id))
    val values = ids(view, Values.collection, Query(Values.keptOf(job.id)))
    val queued = reset(view, job, bulk = false)
    changes.admit(1L + windows.size + values.size,
      JobDocs.changeEntries(job, queued) + windows.size.toLong * Windows.collection.entries + values.size.toLong * Values.collection.entries)
    JobDocs.put(view, queued)
    windows.foreach(Windows.collection.in(view).delete)
    values.foreach(Values.collection.in(view).delete)
  }

  // ---- The owner's mass retry (OwnerMutations.massRetryPlan, OwnerUnit.massRetry) ----

  private val MassHashVersion = "mass-retry-current-failed-v1"
  /** The first two judgements of [[authorized]], with its texts, and the owner's target: an owner that is not
    * enabled is `unauthorized`, and a target profile that this deployment does not execute `unavailable`. */
  private def targeted(view: ReadUnit, owner: String): OwnerTarget = {
    Check(Users.get(view, owner).exists(_.enabled), "unauthorized", "owner disabled")
    val target = Targets.get(view, owner).getOrElse(throw DomainError("internal", "owner target is unavailable"))
    profiles.resolve(target.profile)
    target
  }
  /** The selection of a mass retry at `target`, the owner's target as [[targeted]] read it in this state: the bulk
    * retry's ([[selection]], which judges the owner's indexing), each of its jobs with its treatment, renewed where
    * its recorded failure is the code of a decision that does not verify and re-queued for every other; the plan's
    * counts; and the hash that binds an apply. The hash is the contract's formula (CONTRACT.md, "Mass retry of
    * failed indexing jobs"; PostgreSQL's is MassRetry.selectionHash): the SHA-256 of the canonical JSON of the
    * version, the owner, the target's profile and epoch, the owner's indexing epoch, and each selected job with its
    * fence and its treatment, the jobs in the order of their ids' canonical texts.
    *
    * [[selection]] is called as it is, so the owner's row and its target are read a second time in the unit's one
    * state, and the indexing preference is read once more here for its epoch: three reads by id are the price of
    * leaving the bulk retry's functions as they are. */
  private def massSelection(view: ReadUnit, owner: String, target: OwnerTarget): (MassRetryPlan, Vector[(StoredJob, Boolean)]) = {
    val (retry, jobs) = selection(view, owner)
    val indexing = storage.ownerIndexing(view, owner, None)
    val treated = jobs.sortBy(_.id.toString).map(job => job -> job.error.contains(UnmatchedDecision.code))
    val renewed = treated.collect { case (job, true) => job }
    val input = Json.arr(Json.fromString(MassHashVersion), Json.fromString(owner), Json.fromString(target.profile), Json.fromLong(target.epoch), Json.fromLong(indexing.epoch),
      Json.fromValues(treated.map((job, renews) => Json.arr(Json.fromString(job.id.toString), Json.fromLong(job.fence), Json.fromBoolean(renews)))))
    val counts = MassRetryCounts((treated.size - renewed.size).toLong, renewed.size.toLong, renewed.flatMap(_.total).map(_.toLong).sum, renewed.count(_.total.isEmpty).toLong, retry.counts)
    (MassRetryPlan(target.profile, Wire.hash(Wire.canonical(input)), counts), treated)
  }
  /** The plan of a mass retry. Refused as [[plan]] is, for the same causes in the same order. One state, no write. */
  def massPlan(view: ReadUnit, owner: String): MassRetryPlan = {
    text(owner)
    massSelection(view, owner, targeted(view, owner))._1
  }
  /** The apply of a mass retry, in the owner's unit. Refused in the port's order (OwnerUnit.massRetry), which is not
    * [[failed]]'s: the owner and its target are judged first (`unauthorized`, `unavailable`), then the request
    * (`invalid`), then the owner's indexing (`forbidden`, by [[selection]]), then the selection against the plan's
    * (`conflict`). A request id under which a cohort's request of the owner stands, where the selection renews a
    * job, is the store's own failure, of the class `Fault` ([[Rebuilds.RequestHeld]]), as the key of the request is
    * on the other stores; where nothing is renewed no request is written and the id is not asked.
    *
    * Everything is decided, counted and admitted before the first write. The unit writes every selected job, each
    * queued again as [[reset]] queues it as bulk work, a renewed one under another run and without its recorded
    * failure, and, where a job is renewed, the request and a member for each renewed job ([[Rebuilds.renewed]]): a
    * document and [[JobDocs.changeEntries]] index entries a job, a document and the collection's entries a member
    * and the request. Beyond the bounds of a unit it is refused `unit-too-large` and writes nothing; so it is where
    * the reservation for a renewed job's first publication is beyond them ([[Rebuilds.admitRenewals]]): one is made
    * where that publication retires an earlier publication of the job's source or writes a member of the source
    * beside the job's own, and none where it does neither. Answers the counts that the selection had before the
    * writes. */
  def mass(view: WriteUnit, changes: AccountWrites, owner: String, request: UUID, profile: String, hash: String, confirm: Boolean): MassRetryResult = {
    val target = targeted(view, owner)
    text(owner)
    text(profile)
    Check(request != null && hash != null && hash.matches("[0-9a-f]{64}") && confirm, "invalid", "valid retry hash and explicit confirmation required")
    val (plan, jobs) = massSelection(view, owner, target)
    Check(plan.targetProfile == profile && plan.selectionHash == hash, "conflict", "mass retry selection changed; preview again")
    val queued = jobs.map { (job, renews) =>
      val again = reset(view, job, bulk = true)
      (job, if (renews) again.copy(run = UUID.randomUUID(), error = None, failureStage = None) else again, renews)
    }
    val renewed = queued.collect { case (_, job, true) => job }
    if (renewed.nonEmpty && Rebuilds.requests.in(view).get(Rebuilds.requestKey(owner, request)).nonEmpty)
      throw StorageFailure(StorageFailureClass.Fault, Some(Rebuilds.RequestHeld), new IllegalStateException("a cohort's request of the owner stands under the request's id"))
    val cohort = if (renewed.isEmpty) 0L else 1L
    changes.admit(queued.size + renewed.size + cohort, queued.iterator.map((before, after, _) => JobDocs.changeEntries(before, after).toLong).sum +
      renewed.size.toLong * Rebuilds.members.entries + cohort * Rebuilds.requests.entries)
    Rebuilds.admitRenewals(view, renewed.map(_.source), target, storage.limits.publications, storage.limits.unit)
    queued.foreach((_, job, _) => JobDocs.put(view, job))
    if (renewed.nonEmpty) Rebuilds.renewed(view, owner, request, target, hash, renewed)
    MassRetryResult(request, profile, plan.counts)
  }

  private def ids(view: ReadUnit, collection: Collection, query: Query): Vector[String] =
    collection.in(view).all(query.limited(storage.limits.unit.documents).projected(ContentRows.only("_id"))).map(Stored(collection.name, _).id)

  private def reset(view: ReadUnit, job: StoredJob, bulk: Boolean): StoredJob = {
    val complete = job.state == JobState.Complete
    job.copy(state = JobState.Queued, attempts = 0, until = None, consecutive = 0, fence = job.fence + 1,
      retryEpoch = job.retryEpoch + 1, completed = 0, total = None, waitingSince = Some(view.now), bulk = Some(bulk),
      run = if (complete) UUID.randomUUID() else job.run, error = if (complete) None else job.error,
      failureStage = if (complete) None else job.failureStage, lane = None, prefix = None)
  }
}
