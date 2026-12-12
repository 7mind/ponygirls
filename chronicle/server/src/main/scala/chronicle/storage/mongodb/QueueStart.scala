package chronicle.storage.mongodb

import chronicle.ClaimOrderReseed
import java.time.Instant
import java.util.UUID
import ponygirls.mongodb.{ReadUnit, WriteUnit}

/** What a start and the operator's renewal of the claim order do to the queue (`ArchiveLifecycle`). */
private[mongodb] object QueueStart {
  /** Retries and jobs in the current rebuild are bulk. A rebuild whose target has since moved is no longer current. */
  private def rebuilds(unit: ReadUnit, jobs: Vector[StoredJob]): Set[UUID] = {
    val targets = jobs.iterator.map(_.owner).toSet.toVector.flatMap(owner => Targets.get(unit, owner).map(owner -> _)).toMap
    jobs.iterator.filter(job => targets.get(job.owner).exists(Rebuilds.currentMember(unit, _, job))).map(_.id).toSet
  }
  private val Page = 500

  /** Each batch owns its decisions. A subsequent start begins the scan again: jobs repaired by previous
    * batches are no longer unfinished or have both values, so it leaves them alone. */
  def start(storage: StorageUnits, at: Instant): Int = {
    var after = Option.empty[UUID]
    var more = true
    var filled = 0
    while (more) {
      val (last, repaired) = storage.writing(repair(_, after, at, storage.limits))
      after = last
      more = last.nonEmpty
      filled = Math.addExact(filled, repaired)
    }
    filled
  }

  private def repair(unit: WriteUnit, after: Option[UUID], at: Instant, limits: Limits): (Option[UUID], Int) = {
    val bounds = limits.unit
    val entries = JobDocs.collection.entries
    // Reserve room for the durable cleanup list; excess window cleanup is not part of startup.
    val room = math.min(bounds.documents - 1, (bounds.indexEntries - WindowLeftovers.collection.entries) / entries)
    val (last, jobs) = JobDocs.repairPage(unit, after, math.max(1, math.min(Page, room)))
    val sources = Sources.all(unit, jobs.map(_.source).distinct)
    val (older, current) = jobs.partition(job => sources.get(job.source).exists(_.head > job.revision))
    val missing = current.filter(job => job.waitingSince.isEmpty || job.bulk.isEmpty)
    val unclassified = missing.filter(_.bulk.isEmpty)
    val bulk = rebuilds(unit, unclassified) ++ EmbeddingSpaceRetarget.matchingPublication(unit, unclassified, sources)
    val changed = older.size + missing.size
    val cleanup = math.min(bounds.documents - changed - 1, bounds.indexEntries - changed * entries - WindowLeftovers.collection.entries)
    val ended = JobDocs.superseding(unit, older, math.max(0, math.min(limits.jobs.checkpoints.superseded, cleanup)))
    bounds.admit(ended.documents + missing.size, ended.indexEntries + missing.size.toLong * entries)
    ended.write(unit)
    missing.foreach(job => JobDocs.put(unit, job.copy(waitingSince = job.waitingSince.orElse(Some(at)), bulk = job.bulk.orElse(Some(job.retryEpoch > 0L || bulk(job.id))))))
    (last, missing.size)
  }
  /** `reseedClaimOrder`, one unit: every unfinished job waits from the unit's reading of the store's clock and is
    * filed by the classification above; no state, fence, run or attempt changes, and a second call changes the time alone.
    * `migration-required` on a store that no start of this release laid out. The unit writes every unfinished job,
    * a document and [[Collection.entries]] index entries each: they are counted first, and a renewal beyond `bounds`
    * is refused, `UnitTooLarge`, before it reads or writes one: production's bounds admit the renewal of 20 000
    * live unfinished jobs. The jobs it admitted are then read, whole (some half a KiB each), for classification
    * and to select the writes by id without re-reading the purge queue in an update. */
  def reseed(unit: WriteUnit, bounds: UnitBounds): ClaimOrderReseed = {
    Layout.require(unit)
    val view = new JobDocs.View(unit, None)
    val jobs = view.count(JobDocs.Unfinished)
    bounds.admit(jobs, jobs * JobDocs.collection.entries)
    val selected = view.read(JobDocs.Unfinished)
    val previousSpace = selected.grouped(Page).flatMap { page =>
      EmbeddingSpaceRetarget.matchingPublication(unit, page, Sources.all(unit, page.map(_.source)))
    }.toSet
    val (written, bulk) = JobDocs.reseed(unit, unit.now, selected, rebuilds(unit, selected) ++ previousSpace)
    ClaimOrderReseed(Math.toIntExact(written), Math.toIntExact(bulk))
  }
}
