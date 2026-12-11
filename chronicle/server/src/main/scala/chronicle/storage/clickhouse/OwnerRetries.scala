package chronicle.storage.clickhouse

import chronicle.{Check, DomainError, IndexProfileCatalog, OwnerTarget}
import chronicle.api.JobState
import java.util.UUID
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{ReadView, WriteView}

private[clickhouse] object OwnerRetries {
  import ChronicleKinds.{Job, Src, Target}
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
      fence = Math.incrementExact(cleared.fence), retryEpoch = Math.incrementExact(cleared.retryEpoch), waitingSince = Some(view.stamp), bulk = Some(false),
      run = if (complete) UUID.randomUUID() else cleared.run, error = if (complete) None else cleared.error, failureStage = if (complete) None else cleared.failureStage,
      completed = 0, total = None))
  }
}
