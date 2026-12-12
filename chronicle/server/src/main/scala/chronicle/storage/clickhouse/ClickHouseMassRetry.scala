package chronicle.storage.clickhouse

import chronicle.{Check, DomainError, IndexProfileCatalog, OwnerTarget, RetryFailedJobs, StorageFailure, StorageFailureClass, UnmatchedDecision, Wire}
import chronicle.api.{MassRetryCounts, MassRetryPlan, MassRetryResult}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.{HexFormat, UUID}
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{ReadLimits, ReadView, Row, WriteView}

private[clickhouse] final class ClickHouseMassRetry(catalog: IndexProfileCatalog, policy: IndexingPolicy,
    retirement: RetirementReservation) extends MassRetryHandler {
  import ChronicleKinds.{Profile, Src, Target}
  private val HashVersion = "mass-retry-current-failed-v1"

  private def target(view: ReadView, owner: String): OwnerTarget = {
    Check(owner != null && Users.get(view, owner).exists(_.enabled), "unauthorized", "owner disabled")
    val target = view.get(Target.name, Target.key(owner)).map(TargetRow.value(_)._2)
      .getOrElse(throw DomainError("unavailable", "index profile has no verified descriptor"))
    catalog.resolve(target.profile)
    Check(view.get(Profile.name, Profile.key(target.profile)).nonEmpty, "unavailable", "index profile has no verified descriptor")
    target
  }

  private def indexingEpoch(view: ReadView, owner: String): Long = {
    val indexing = OwnerAccess.indexing(view, owner, policy)
    Check(indexing.allowed, "forbidden", "indexing is disabled for this account")
    indexing.epoch
  }

  private def renew(job: StoredJob): Boolean = job.error.contains(UnmatchedDecision.code)

  private def summarize(chosen: OwnerSelection.Failed, owner: String, target: OwnerTarget, epoch: Long): MassRetryPlan = {
    val populations = chosen.counts
    val digest = MessageDigest.getInstance("SHA-256")
    def append(text: String): Unit = digest.update(text.getBytes(UTF_8))
    val prefix = Json.arr(Json.fromString(HashVersion), Json.fromString(owner), Json.fromString(target.profile),
      Json.fromLong(target.epoch), Json.fromLong(epoch))
    append(Wire.canonical(prefix).dropRight(1) + ",[")
    var renewed = 0L
    var requeued = 0L
    var knownWindows = 0L
    var unknownWindows = 0L
    chosen.load(chosen.selected(populations.eligibleCurrentFailed)) { (_, job) =>
      val renews = renew(job)
      if (renewed != 0L || requeued != 0L) append(",")
      append(Wire.canonical(Json.arr(Json.fromString(job.id.toString), Json.fromLong(job.fence), Json.fromBoolean(renews))))
      if (renews) {
        renewed = Math.incrementExact(renewed)
        job.total match {
          case Some(count) => knownWindows = Math.addExact(knownWindows, count.toLong)
          case None => unknownWindows = Math.incrementExact(unknownWindows)
        }
      } else requeued = Math.incrementExact(requeued)
    }
    append("]]")
    MassRetryPlan(target.profile, HexFormat.of().formatHex(digest.digest()), MassRetryCounts(requeued, renewed, knownWindows, unknownWindows, populations))
  }

  def plan(view: ReadView, owner: String): MassRetryPlan = {
    RetryFailedJobs.text(owner)
    val current = target(view, owner)
    summarize(OwnerSelection.failed(view, owner, current.profile), owner, current, indexingEpoch(view, owner))
  }

  def apply(view: WriteView, owner: String, request: UUID, profile: String, selectionHash: String, confirm: Boolean): MassRetryResult =
    applyWithCompanions(view, owner, request, profile, selectionHash, confirm, Iterator.empty)

  private[clickhouse] def applyWithCompanions(view: WriteView, owner: String, request: UUID, profile: String, selectionHash: String,
      confirm: Boolean, companions: Iterator[OwnerOperationChange]): MassRetryResult = {
    val current = target(view, owner)
    RetryFailedJobs.text(owner)
    RetryFailedJobs.text(profile)
    Check(request != null && selectionHash != null && OwnerOperationRows.isDigest(selectionHash) && confirm,
      "invalid", "valid retry hash and explicit confirmation required")
    val epoch = indexingEpoch(view, owner)
    val chosen = OwnerSelection.failed(view, owner, current.profile)
    val actual = summarize(chosen, owner, current, epoch)
    Check(current.profile == profile && actual.selectionHash == selectionHash, "conflict", "mass retry selection changed; preview again")

    val counts = actual.counts
    val cohort = if (counts.renewed == 0L) None else {
      if (CohortRows.request(view, owner, request).nonEmpty)
        throw StorageFailure(StorageFailureClass.Fault, Some("cohort-request-held"), new IllegalStateException("owner's cohort request id already stands"))
      Some(CohortRequest(owner, request, RequestFamily.MassRetry, profile, selectionHash, counts.renewed, 0L, view.stamp, 0L, 0L))
    }
    val latest = cohort.map(row => LatestRequest(row.created, row.request)).filter(candidate => CohortRows.latest(view, owner).forall(candidate.after))
    val fixed = cohort.iterator.map(CohortRequestRow.row)
    val data = Vector.newBuilder[Row]
    val members = Vector.newBuilder[CohortMember]
    // Revisit the same snapshot after matching the full hash. Keep at most a unit of encoded rows plus one read
    // batch, and don't let a size refusal replace a stale-selection refusal.
    val changes = fixed ++ chosen.selected(counts.retry.eligibleCurrentFailed).grouped(ReadLimits.MaxKeys).flatMap { selected =>
      val jobs = Vector.newBuilder[(StoredJob, Boolean)]
      chosen.load(selected.iterator) { (_, job) => jobs += OwnerSelection.reset(job, view.stamp) -> renew(job); () }
      val queued = jobs.result()
      val sources = queued.collect { case (job, true) => job.source }.distinct
      val heads = if (sources.isEmpty) Map.empty[UUID, StoredSource] else {
        val keys = sources.map(id => Src.name -> Src.key(id))
        sources.zip(Reads.all(view, keys).rows.map(row => SrcRow.value(row.getOrElse(Stored.broken(Src))))).toMap
      }
      queued.iterator.flatMap { (job, renews) =>
        def rows(queued: StoredJob): Iterator[Row] = JobRows.rows(queued).iterator ++ Iterator.single(JobRows.queue(queued))
        if (!renews) rows(job)
        else {
          val source = heads(job.source)
          if (source.id != job.source || source.owner != owner || source.tombstone || source.head != job.revision) Stored.broken(Src)
          val renewed = job.copy(run = UUID.randomUUID(), error = None, failureStage = None)
          val member = CohortMember(MemberRef(owner, request, job.source), job.revision, profile, current.epoch, job.id, renewed.run,
            source.published.map(_.generation), MemberWitness.empty, MemberWitness.empty)
          members += member
          rows(renewed) ++ CohortRows.memberRows(member).iterator
        }
      }
    }
    val limits = view.unitLimits
    val draft = changes.map { row => data += row; OwnerOperationChange.Put(row) }
    val latestChange = latest.iterator.map(candidate => OwnerOperationChange.Put(LatestRequestRow.row(owner -> candidate)))
    OwnerOperationBudget.requireFits(limits, companions ++ latestChange ++ draft)
    if (cohort.nonEmpty) retirement.reserve(view, limits, members.result().iterator)

    // Latest's pointer and its request land together; no job, member or other mass change preceded either check.
    latest.foreach(CohortRows.putLatest(view, owner, _))
    data.result().foreach(view.put)
    MassRetryResult(request, profile, counts)
  }
}
