package chronicle.storage.clickhouse

import chronicle.{Check, DomainError, IndexProfileCatalog, OwnerTarget, RetryFailedJobs, Wire}
import chronicle.api.{JobState, RetryFailedPlan, RetryFailedResult}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.{HexFormat, UUID}
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{ReadView, WriteView}

private[clickhouse] object OwnerRetries {
  import ChronicleKinds.{Job, Profile, Src, Target}
  private val HashVersion = "retry-current-failed-v1"
  private def hash(owner: String, profile: String, indexingEpoch: Long, jobs: Iterator[OwnerSelection.SelectedFailed])
      (selected: OwnerSelection.SelectedFailed => Unit): String = {
    val digest = MessageDigest.getInstance("SHA-256")
    def append(value: String): Unit = digest.update(value.getBytes(UTF_8))
    def string(value: String): String = Wire.canonical(Json.fromString(value))
    val version = if (indexingEpoch == 0L) HashVersion else s"$HashVersion:indexing-epoch:$indexingEpoch"
    append(s"[${string(version)},${string(owner)},${string(profile)},[")
    var first = true
    jobs.foreach { job =>
      if (!first) append(",")
      append(s"[${string(job.id.toString)},${job.fence}]")
      first = false
      selected(job)
    }
    append("]]")
    HexFormat.of().formatHex(digest.digest())
  }

  private def selection(view: ReadView, owner: String, catalog: IndexProfileCatalog, policy: IndexingPolicy): (OwnerSelection.Failed, Long) = {
    enabled(view, owner)
    val profile = target(view, owner).profile
    catalog.resolve(profile)
    Check(view.get(Profile.name, Profile.key(profile)).nonEmpty, "unavailable", "index profile has no verified descriptor")
    val indexing = OwnerAccess.indexing(view, owner, policy)
    Check(indexing.allowed, "forbidden", "indexing is disabled for this account")
    OwnerSelection.failed(view, owner, profile) -> indexing.epoch
  }

  def plan(view: ReadView, owner: String, catalog: IndexProfileCatalog, policy: IndexingPolicy): RetryFailedPlan = {
    RetryFailedJobs.text(owner)
    val (chosen, epoch) = selection(view, owner, catalog, policy)
    val counts = chosen.counts
    RetryFailedPlan(chosen.profile, hash(owner, chosen.profile, epoch, chosen.selected(counts.eligibleCurrentFailed))(_ => ()), counts)
  }

  def bulk(view: WriteView, owner: String, request: UUID, askedProfile: String, askedHash: String, confirm: Boolean,
      catalog: IndexProfileCatalog, policy: IndexingPolicy): RetryFailedResult = {
    RetryFailedJobs.text(owner)
    RetryFailedJobs.text(askedProfile)
    Check(request != null && askedHash != null && askedHash.matches("[0-9a-f]{64}") && confirm,
      "invalid", "valid retry hash and explicit confirmation required")
    val (chosen, epoch) = selection(view, owner, catalog, policy)
    Check(chosen.profile == askedProfile, "conflict", "retry selection changed; preview again")
    val counts = chosen.counts
    val count = counts.eligibleCurrentFailed
    val jobs = Vector.newBuilder[OwnerSelection.SelectedFailed]
    val actualHash = hash(owner, chosen.profile, epoch, chosen.selected(count))(job => { jobs += job; () })
    Check(actualHash == askedHash, "conflict", "retry selection changed; preview again")

    // The engine sizes the final block before sending it, including any receipt the caller actually returns.
    // These are only buffered writes; no batch is committed on its own.
    chosen.load(jobs.result().iterator) { (_, job) => JobRows.put(view, OwnerSelection.reset(job, view.stamp)) }
    RetryFailedResult(request, chosen.profile, count, counts)
  }
  private def enabled(view: ReadView, owner: String): Unit = Check(Users.get(view, owner).exists(_.enabled), "unauthorized", "owner disabled")
  private def target(view: ReadView, owner: String): OwnerTarget = view.get(Target.name, Target.key(owner)).map(TargetRow.value(_)._2)
    .getOrElse(throw DomainError("unavailable", "index profile has no verified descriptor"))
  def one(view: WriteView, owner: String, id: UUID, catalog: IndexProfileCatalog, policy: IndexingPolicy): Unit = {
    enabled(view, owner)
    val profile = target(view, owner).profile
    catalog.resolve(profile)
    Check(OwnerAccess.indexing(view, owner, policy).allowed, "forbidden", "indexing is disabled for this account")
    val job = view.get(Job.name, Job.key(id)).map(row => JobRows.value(Job, row.body)).filter(_.owner == owner)
      .getOrElse(throw DomainError("not-found", "job not found"))
    val source = view.get(Src.name, Src.key(job.source)).map(SrcRow.value).filter(source => source.owner == owner && !source.tombstone)
      .getOrElse(throw DomainError("not-found", "job not found"))
    Check(job.revision == source.head, "conflict", "job superseded by a newer archive revision")
    Check(job.profile == profile, "conflict", "job superseded by the target model profile")
    val cleared = Partials.dropped(view, Vector(job)).head
    val complete = cleared.state == JobState.Complete
    JobRows.put(view, cleared.copy(state = JobState.Queued, attempts = 0, until = None, consecutive = 0,
      fence = Math.incrementExact(cleared.fence), retryEpoch = Math.incrementExact(cleared.retryEpoch), waitingSince = Some(JobWait.fromMillis(view.stamp)), bulk = Some(false),
      run = if (complete) UUID.randomUUID() else cleared.run, error = if (complete) None else cleared.error, failureStage = if (complete) None else cleared.failureStage,
      completed = 0, total = None, route = None, prefix = None))
  }
}
