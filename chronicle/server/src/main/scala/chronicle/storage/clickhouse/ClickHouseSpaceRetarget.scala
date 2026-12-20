package chronicle.storage.clickhouse

import chronicle.{Check, EmbeddingSpaceChange, OwnerTarget, StorageFailure, StorageFailureClass}
import chronicle.api.JobState
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{Columns, ReadView, Row, WriteView}
import scala.collection.mutable

/** Plans over the writer's before-image of live sources and jobs. Nothing in the plan is sent separately from the
  * registry and account writes. Pages bound the reads, not which owners or jobs take part. */
private[clickhouse] object ClickHouseSpaceRetarget {
  import ChronicleKinds.*
  import OwnerOperationChange.*

  final class Profiles(view: ReadView) {
    private val cache = mutable.Map.empty[String, Option[StoredProfile]]
    def get(profile: String): Option[StoredProfile] = cache.getOrElseUpdate(profile,
      view.get(Profile.name, Profile.key(profile)).map(ProfileRow.value))
  }

  /** The profile and revision the pointer names. A pointed generation that is retired is still the one the source was
    * published under (PostgreSQL's `publishedAtHead` does not look at the mark); the held walk classifies it, and this
    * does not refuse a start for it. */
  def publication(view: ReadView, source: StoredSource): Option[(String, Int)] = source.published.map { pointer =>
    val generation = view.get(Gen.name, GenRow.key(source.id, pointer.generation)).map(GenRow.value).getOrElse(Stored.broken(Gen))
    if (generation.source != source.id || generation.id != pointer.generation || generation.revision != pointer.revision ||
      !generation.published) Stored.broken(Gen)
    generation.profile -> generation.revision
  }

  final case class Plan(writes: Vector[OwnerOperationChange], jobs: Set[UUID], latest: Option[EmbeddingSpaceChange.Record]) {
    def install(view: WriteView): Unit = writes.foreach {
      case Put(row) => view.put(row)
      case Delete(kind, key) => view.delete(kind, key)
    }
  }

  def plan(view: WriteView, profile: String, targets: Map[String, OwnerTarget], previous: Option[(Long, EmbeddingSpaceChange.Record)]): Plan = {
    val other = targets.toVector.filter(_._2.profile != profile)
    if (other.isEmpty) return Plan(Vector.empty, Set.empty, previous.map(_._2))
    val profiles = new Profiles(view)
    val destination = profiles.get(profile).getOrElse(Stored.broken(Profile))
    val moved = other.filter { (_, target) =>
      profiles.get(target.profile).exists(earlier => earlier.space != destination.space && earlier.identifies(destination))
    }.sortBy(_._1)
    if (moved.isEmpty) return Plan(Vector.empty, Set.empty, previous.map(_._2))

    val writes = Vector.newBuilder[OwnerOperationChange]
    val changed = Set.newBuilder[UUID]
    var rows = 1L // commit header
    var bytes = Measure.HeaderBytes
    var ended = 0
    var queued = 0
    var carried = 0
    var continued = 0
    var dropped = 0
    def add(change: OwnerOperationChange): Unit = {
      rows += 1L
      bytes += (change match {
        case Put(row) => Measure.of(row)
        case Delete(kind, key) => Measure.deletion(kind, key)
      })
      // These are distinct keys. This lower bound limits the size of the draft; the runtime admits the
      // combined block with the actual encoding, installation writes and queue repair.
      if (rows > view.unitLimits.rows || bytes > view.unitLimits.bytes)
        throw StorageFailure(StorageFailureClass.UnitTooLarge, Some("space-retarget-budget"), new IllegalStateException("retarget draft exceeds the unit budget"))
      writes += change
    }
    def jobRows(job: StoredJob): Unit = {
      changed += job.id
      JobRows.rows(job).foreach(row => add(Put(row)))
    }
    def end(job: StoredJob): Unit = {
      if (job.kept) OwnerOperationRows.rows(view, Partial, Partial.prefix(job.id)).foreach { row =>
        if (PartialRow.value(row).partial.nonEmpty) dropped += 1
        add(Delete(Partial.name, row.key))
      }
      jobRows(job.copy(state = JobState.Failed, run = UUID.randomUUID(), fence = Math.incrementExact(job.fence), until = None,
        error = Some(EmbeddingSpaceChange.superseded), failureStage = None, kept = false, route = None, prefix = None))
      add(Delete(JobQ.name, JobQ.key(job.id)))
      ended += 1
    }
    def successor(source: StoredSource, epoch: Long, earlier: StoredJob, existing: Option[StoredJob]): Unit = {
      val publishedAtHead = publication(view, source).filter(_._2 == source.head).map(_._1)
      val compatible = publishedAtHead.exists(of => profiles.get(of).exists(_.identifies(destination)))
      if (!publishedAtHead.contains(profile) && (earlier.state != JobState.Complete || compatible)) {
        val key = JobKey.key(source.id, source.head, profile)
        if (view.get(JobKey.name, key).map(row => Stored.id(JobKey, row.body)) != existing.map(_.id)) Stored.broken(JobKey)
        val fails = earlier.state == JobState.Failed && !compatible
        val job = StoredJob(existing.fold(UUID.randomUUID())(_.id), source.id, source.owner, source.head, profile,
          if (fails) JobState.Failed else JobState.Queued, existing.fold(0L)(old => Math.incrementExact(old.fence)), UUID.randomUUID(),
          if (fails) earlier.attempts else 0, None, if (fails) earlier.error else None, if (fails) earlier.failureStage else None,
          0, None, 0L, epoch, Some(if (earlier.unfinished) earlier.waitingSince.getOrElse(JobWait.fromMillis(view.stamp)) else JobWait.fromMillis(view.stamp)),
          Some(if (earlier.unfinished) earlier.bulk.getOrElse(false) else true), 0, retryEpoch = 0L, kept = existing.exists(_.kept))
        if (existing.isEmpty) add(Put(Row(JobKey.name, key, Job.key(job.id), Columns.empty)))
        jobRows(job)
        if (job.unfinished) { add(Put(JobRows.queue(job))); queued += 1 }
        else {
          if (existing.exists(_.unfinished)) add(Delete(JobQ.name, JobQ.key(job.id)))
          carried += 1
        }
        if (earlier.state != JobState.Complete) {
          add(Put(ContinuedRunRow.row(ContinuedRun(source.id, job.id -> job.run, earlier.id -> earlier.run))))
          continued += 1
        }
      }
    }

    moved.foreach { (owner, target) =>
      val epoch = Math.incrementExact(target.epoch)
      add(Put(TargetRow.row(owner -> OwnerTarget(profile, epoch))))
      OwnerOperationRows.rows(view, SrcBy, SrcBy.prefix(owner)).map(SrcByRow.value).foreach { described =>
        val source = view.get(Src.name, Src.key(described.source)).map(SrcRow.value).getOrElse(Stored.broken(SrcBy))
        if (source.owner != owner || source.tombstone || source.head != described.revision) Stored.broken(SrcBy)
        var earlier = Option.empty[StoredJob]
        var existing = Option.empty[StoredJob]
        OwnerOperationRows.rows(view, JobSrc, JobSrc.prefix(source.id)).foreach { row =>
          val job = JobRows.value(JobSrc, row.body)
          if (job.source != source.id || job.owner != owner || row.key != JobSrc.key(source.id, job.id)) Stored.broken(JobSrc)
          val head = job.revision == source.head
          if (head && job.profile == target.profile) {
            if (earlier.nonEmpty) Stored.broken(JobKey)
            earlier = Some(job)
          }
          if (job.profile != profile) {
            if (job.unfinished) end(job)
            else if (head && job.state == JobState.Failed) jobRows(job.copy(run = UUID.randomUUID(), route = None, prefix = None))
          } else if (head) {
            if (existing.nonEmpty) Stored.broken(JobKey)
            existing = Some(job)
          }
        }
        earlier.foreach(successor(source, epoch, _, existing))
      }
    }
    val record = EmbeddingSpaceChange.Record(Instant.ofEpochMilli(view.stamp), profile, destination.space,
      moved.iterator.map(_._2.profile).toSet.size, moved.size, ended, queued, carried, continued, dropped)
    add(Put(SpaceChangeRow.row(Math.incrementExact(previous.fold(0L)(_._1)) -> record)))
    Plan(writes.result(), changed.result(), Some(record))
  }
}
