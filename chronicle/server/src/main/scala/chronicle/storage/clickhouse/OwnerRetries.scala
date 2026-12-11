package chronicle.storage.clickhouse

import chronicle.{Check, DomainError, IndexProfileCatalog, OwnerTarget, RetryFailedJobs, Wire}
import chronicle.api.{JobState, RetryFailedCounts, RetryFailedPlan, RetryFailedResult}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.{HexFormat, UUID}
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{Parameter, ReadLimits, ReadView, Row, SnapshotQuery, SnapshotTable, WriteView}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

private[clickhouse] object OwnerRetries {
  import ChronicleKinds.{AccountFence, AccountFenceKey, Job, JobBy, Profile, Src, SrcBy, Target}
  private val HashVersion = "retry-current-failed-v1"
  private val PageRows = ReadLimits.MaxKeys
  // A page returns only two UUIDs and three integers per row, in JSONEachRow.
  private val SelectionRowBytes = 256
  private val JobVersions = 4L
  private val DirectVersions = 2L // unit header and account fence

  def maxBulkJobs(unitRows: Int, receipted: Boolean): Long =
    Math.floorDiv(unitRows.toLong - DirectVersions - (if (receipted) 1L else 0L), JobVersions)

  private final case class Selected(id: UUID, source: UUID, revision: Long, fence: Long, bodyBytes: Long) {
    def key: String = Job.key(id)
    def weight(ownerBytes: Long): Long = Math.addExact(Measure.deletion(Job.name, key),
      Math.addExact(bodyBytes, Math.addExact(ownerBytes, source.toString.length.toLong)))
  }
  private final class Selection(view: ReadView, owner: String, val profile: String, indexingEpoch: Long) {
    private val jobPrefix = JobBy.prefix(owner)
    private val pageRows = PageRows.toLong.min(view.maxAnswerBytes / SelectionRowBytes).max(1L)
    private val tables = List(SnapshotTable("jobs", JobBy.name, jobPrefix), SnapshotTable("heads", SrcBy.name, SrcBy.prefix(owner)))
    private val target = "JSONExtractString(j.body, 'profile') = {profile:String}"
    private val revision = "JSONExtractInt(j.body, 'revision') = h.n1"
    private val join = "FROM jobs AS j ALL INNER JOIN heads AS h ON j.s2 = substring(h.key, -36)"
    private val parameters = List("profile" -> Parameter.Text(profile))
    private def state(value: JobState): String = s"j.n1 = ${JobRows.state(value)}"

    def counts: RetryFailedCounts = {
      val failed = state(JobState.Failed)
      view.select(SnapshotQuery(s"""SELECT
        countIf($revision AND $target AND $failed) AS eligible,
        countIf(NOT ($revision) AND $target AND $failed) AS superseded,
        countIf($revision AND NOT ($target) AND $failed) AS obsolete,
        countIf(NOT ($revision) AND NOT ($target) AND $failed) AS both,
        countIf($revision AND $target AND ${state(JobState.Queued)}) AS queued,
        countIf($revision AND $target AND ${state(JobState.Running)}) AS running,
        countIf($revision AND $target AND ${state(JobState.Complete)}) AS complete
        $join""", tables, parameters))(row => RetryFailedCounts(row.whole("eligible"), row.whole("superseded"), row.whole("obsolete"),
        row.whole("both"), row.whole("queued"), row.whole("running"), row.whole("complete"))).head
    }

    private def page(after: String): Vector[Selected] = view.select(SnapshotQuery(s"""SELECT
      substring(j.key, -36) AS id, j.s2 AS source, h.n1 AS revision,
      JSONExtractInt(j.body, 'fence') AS fence, length(j.body) AS body_bytes
      $join WHERE j.key > {after:String} AND $revision AND $target AND ${state(JobState.Failed)}
      ORDER BY j.key LIMIT {size:UInt64}""", tables,
      parameters ++ List("after" -> Parameter.Text(after), "size" -> Parameter.Whole(pageRows)))) { row =>
      Selected(Stored.id(JobBy, row.text("id")), Stored.id(JobBy, row.text("source")), row.whole("revision"), row.whole("fence"), row.whole("body_bytes"))
    }

    def hash(expected: Long)(selected: Selected => Unit): String = {
      val digest = MessageDigest.getInstance("SHA-256")
      def append(value: String): Unit = digest.update(value.getBytes(UTF_8))
      def string(value: String): String = Wire.canonical(Json.fromString(value))
      val version = if (indexingEpoch == 0L) HashVersion else s"$HashVersion:indexing-epoch:$indexingEpoch"
      append(s"[${string(version)},${string(owner)},${string(profile)},[")
      var count = 0L
      var after = jobPrefix
      var more = true
      while (more) {
        val found = page(after)
        found.foreach { job =>
          val key = JobBy.key(owner, job.id)
          Check(key.compareTo(after) > 0, "internal", "bulk retry selection is not ordered")
          after = key
          if (count != 0L) append(",")
          append(s"[${string(job.id.toString)},${job.fence}]")
          count = Math.incrementExact(count)
          selected(job)
        }
        more = found.size.toLong == pageRows
      }
      Check(count == expected, "internal", "bulk retry populations and selection differ")
      append("]]")
      HexFormat.of().formatHex(digest.digest())
    }
  }

  private def selection(view: ReadView, owner: String, catalog: IndexProfileCatalog, policy: IndexingPolicy): Selection = {
    enabled(view, owner)
    val profile = target(view, owner).profile
    catalog.resolve(profile)
    Check(view.get(Profile.name, Profile.key(profile)).nonEmpty, "unavailable", "index profile has no verified descriptor")
    val indexing = OwnerAccess.indexing(view, owner, policy)
    Check(indexing.allowed, "forbidden", "indexing is disabled for this account")
    new Selection(view, owner, profile, indexing.epoch)
  }

  def plan(view: ReadView, owner: String, catalog: IndexProfileCatalog, policy: IndexingPolicy): RetryFailedPlan = {
    RetryFailedJobs.text(owner)
    val chosen = selection(view, owner, catalog, policy)
    val counts = chosen.counts
    RetryFailedPlan(chosen.profile, chosen.hash(counts.eligibleCurrentFailed)(_ => ()), counts)
  }

  private def tooLarge(): Nothing = throw StorageFailure(StorageFailureClass.UnitTooLarge, None)

  enum Overhead {
    case Direct, Engine
    case Receipted(row: RetryFailedResult => Row)
  }

  def bulk(view: WriteView, owner: String, request: UUID, askedProfile: String, askedHash: String, confirm: Boolean,
      catalog: IndexProfileCatalog, policy: IndexingPolicy, overhead: => Overhead): RetryFailedResult = {
    RetryFailedJobs.text(owner)
    RetryFailedJobs.text(askedProfile)
    Check(request != null && askedHash != null && askedHash.matches("[0-9a-f]{64}") && confirm,
      "invalid", "valid retry hash and explicit confirmation required")
    val chosen = selection(view, owner, catalog, policy)
    Check(chosen.profile == askedProfile, "conflict", "retry selection changed; preview again")
    val counts = chosen.counts
    val count = counts.eligibleCurrentFailed
    val cost = overhead
    val fitsRows = cost match {
      case Overhead.Direct => count <= maxBulkJobs(view.unitLimits.rows, receipted = false)
      case Overhead.Receipted(_) => count <= maxBulkJobs(view.unitLimits.rows, receipted = true)
      case Overhead.Engine => true
    }
    val jobs = Vector.newBuilder[Selected]
    val hash = chosen.hash(count)(job => if (fitsRows) { jobs += job; () })
    Check(hash == askedHash, "conflict", "retry selection changed; preview again")
    if (!fitsRows) tooLarge()

    val result = RetryFailedResult(request, chosen.profile, count, counts)
    val fence = Measure.deletion(AccountFence.name, AccountFenceKey)
    val base = Math.addExact(Measure.HeaderBytes, fence)
    var bytes = cost match {
      case Overhead.Receipted(make) => Math.addExact(base, Measure.of(make(result)))
      case _ => base
    }
    val rows = Vector.newBuilder[Row]
    def budget(): Unit = if (cost != Overhead.Engine && bytes > view.unitLimits.bytes) tooLarge()
    budget()
    val limits = ReadLimits.of(view.maxAnswerBytes)
    val ownerBytes = owner.getBytes(UTF_8).length.toLong
    val pending = jobs.result().iterator.buffered
    while (pending.hasNext) {
      val batch = Vector.newBuilder[Selected]
      var count = 0
      var weight = 0L
      while (pending.hasNext && count < limits.keys && pending.head.weight(ownerBytes) <= limits.answerBytes - weight) {
        val job = pending.next()
        weight = Math.addExact(weight, job.weight(ownerBytes))
        batch += job
        count += 1
      }
      // A single row can travel by point read even if the engine would refuse it in a getAll answer.
      val keys = if (count == 0) Vector(pending.next()) else batch.result()
      val loaded = if (count == 0) Vector(view.get(Job.name, keys.head.key)) else view.getAll(keys.map(job => Job.name -> job.key), Nil).rows
      keys.zip(loaded).foreach { (selected, row) =>
        val job = JobRows.value(Job, row.getOrElse(Stored.broken(Job)).body)
        Check(job.id == selected.id && job.owner == owner && job.source == selected.source && job.revision.toLong == selected.revision &&
          job.profile == chosen.profile && job.fence == selected.fence && job.state == JobState.Failed,
          "internal", "bulk retry job differs from its index")
        val queued = job.copy(state = JobState.Queued, attempts = 0, until = None, consecutive = 0,
          fence = Math.incrementExact(job.fence), retryEpoch = Math.incrementExact(job.retryEpoch), waitingSince = Some(view.stamp),
          bulk = Some(true), completed = 0, total = None)
        (JobRows.rows(queued) :+ JobRows.queue(queued)).foreach { row =>
          bytes = Math.addExact(bytes, Measure.of(row))
          budget()
          rows += row
        }
      }
    }
    rows.result().foreach(view.put)
    result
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
      fence = Math.incrementExact(cleared.fence), retryEpoch = Math.incrementExact(cleared.retryEpoch), waitingSince = Some(view.stamp), bulk = Some(false),
      run = if (complete) UUID.randomUUID() else cleared.run, error = if (complete) None else cleared.error, failureStage = if (complete) None else cleared.failureStage,
      completed = 0, total = None))
  }
}
