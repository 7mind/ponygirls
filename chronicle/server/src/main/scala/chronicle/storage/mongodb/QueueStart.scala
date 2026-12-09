package chronicle.storage.mongodb

import chronicle.ClaimOrderReseed
import ponygirls.mongodb.{ReadUnit, WriteUnit}

/** What a start and the operator's renewal of the claim order do to the queue (`ArchiveLifecycle`). */
private[mongodb] object QueueStart {
  /** Retries and jobs in the current rebuild are bulk. A rebuild whose target has since moved is no longer current. */
  private def rebuilds(unit: ReadUnit, jobs: Vector[StoredJob]): Set[java.util.UUID] = {
    val targets = jobs.iterator.map(_.owner).toSet.toVector.flatMap(owner => Targets.get(unit, owner).map(owner -> _)).toMap
    jobs.iterator.filter(job => targets.get(job.owner).exists(Rebuilds.currentMember(unit, _, job))).map(_.id).toSet
  }
  /** The jobs' step of a start's first phase (`ArchiveLifecycle`, ''The first phase''), decided of the unit's state
    * and before the phase writes ([[JobPorts.startJobs]]): the unfinished jobs of revisions older than their source's
    * head end superseded as every supersession of this store ends a job ([[JobDocs.superseding]]: whatever lease they
    * had, without the stage of a last failure, and without what the store kept for their windows, within
    * `checkpoints`); every other
    * unfinished job without a time since which it waits, or without a class, is given the missing one, the phase's
    * one time and the classification above. A value a job has is not changed.
    *
    * It reads every unfinished job of the store, whole, and the heads of their sources: one statement on a store
    * without unfinished jobs. It writes a document and [[Collection.entries]] index entries for each job it ends or
    * fills, and what the supersessions remove; the phase admits them with everything else of its unit, so a start
    * that would end or fill more jobs than a unit may write is refused, `UnitTooLarge`, before it writes. A process
    * that starts ends the jobs that the previous process had in work under an older revision, which are few, and
    * fills none on a store that this release wrote: every job is queued with both values. */
  def start(unit: ReadUnit, checkpoints: CheckpointLimits): JobStart = {
    val unfinished = JobDocs.read(unit, JobDocs.Unfinished)
    if (unfinished.isEmpty) JobStart.none else {
      val sources = Sources.all(unit, unfinished.map(_.source).distinct)
      val (older, current) = unfinished.filterNot(job => sources.get(job.source).exists(_.tombstone))
        .partition(job => sources.get(job.source).exists(_.head > job.revision))
      val ended = JobDocs.superseding(unit, older, checkpoints)
      val missing = current.filter(job => job.waitingSince.isEmpty || job.bulk.isEmpty)
      val cohort = rebuilds(unit, missing.filter(_.bulk.isEmpty))
      val at = unit.now
      JobStart(ended.documents + missing.size, ended.indexEntries + missing.size.toLong * JobDocs.collection.entries, missing.size, writing => {
        ended.write(writing)
        missing.foreach(job => JobDocs.put(writing, job.copy(waitingSince = job.waitingSince.orElse(Some(at)), bulk = job.bulk.orElse(Some(job.retryEpoch > 0L || cohort(job.id))))))
      })
    }
  }
  /** `reseedClaimOrder`, one unit: every unfinished job waits from the unit's reading of the store's clock and is
    * filed by the classification above; no state, fence, run or attempt changes, and a second call changes the time alone.
    * `migration-required` on a store that no start of this release laid out. The unit writes every unfinished job,
    * a document and [[Collection.entries]] index entries each: they are counted first, and a renewal beyond `bounds`
    * is refused, `UnitTooLarge`, before it reads or writes one: production's bounds admit the renewal of 20 000
    * unfinished jobs. The jobs it admitted are then read, whole (some half a KiB each): the writes are two uniform
    * updates that select by a job's fields, and a job whose document the storage did not write so would be passed
    * over by them, so such a document fails the unit, `stored-row`, before it writes. */
  def reseed(unit: WriteUnit, bounds: UnitBounds): ClaimOrderReseed = {
    Layout.require(unit)
    val jobs = JobDocs.count(unit, JobDocs.Unfinished)
    bounds.admit(jobs, jobs * JobDocs.collection.entries)
    val cohort = rebuilds(unit, JobDocs.read(unit, JobDocs.Unfinished)).toVector.map(_.toString).sorted
    val (written, bulk) = JobDocs.reseed(unit, unit.now, cohort)
    ClaimOrderReseed(Math.toIntExact(written), Math.toIntExact(bulk))
  }
}
