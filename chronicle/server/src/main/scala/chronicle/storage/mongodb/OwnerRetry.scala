package chronicle.storage.mongodb

import chronicle.{Check, DomainError, IndexProfileCatalog, OwnerTarget, Wire}
import chronicle.api.{JobState, RetryFailedCounts, RetryFailedPlan, RetryFailedResult}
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
  private def ids(view: ReadUnit, collection: Collection, query: Query): Vector[String] =
    collection.in(view).all(query.limited(storage.limits.unit.documents).projected(ContentRows.only("_id"))).map(Stored(collection.name, _).id)

  private def reset(view: ReadUnit, job: StoredJob, bulk: Boolean): StoredJob = {
    val complete = job.state == JobState.Complete
    job.copy(state = JobState.Queued, attempts = 0, until = None, consecutive = 0, fence = job.fence + 1,
      retryEpoch = job.retryEpoch + 1, completed = 0, total = None, waitingSince = Some(view.now), bulk = Some(bulk),
      run = if (complete) UUID.randomUUID() else job.run, error = if (complete) None else job.error,
      failureStage = if (complete) None else job.failureStage)
  }
}
