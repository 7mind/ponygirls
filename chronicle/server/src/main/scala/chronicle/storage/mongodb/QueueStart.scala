package chronicle.storage.mongodb

import chronicle.ClaimOrderReseed
import ponygirls.mongodb.{ReadUnit, WriteUnit}

/** What a start and the operator's renewal of the claim order do to the queue (`ArchiveLifecycle`). */
private[mongodb] object QueueStart {
  /** A job is bulk work when it was retried: the budget epoch of its ledger is above 0 ([[JobDocs.reseed]] states the
    * same as a filter). A member of its owner's current rebuild is bulk work too, and so is a job whose source has an
    * earlier publication under another embedding space: retries and rebuilds are the account plane's and a second
    * registered space is not built on this storage, so no job is either, and both would be told here. */
  def bulkWork(job: StoredJob): Boolean = job.retryEpoch > 0
  /** The jobs' step of a start's first phase (`ArchiveLifecycle`, ''The first phase''), decided of the unit's state
    * and before the phase writes ([[JobPorts.startJobs]]): the unfinished jobs of revisions older than their source's
    * head end superseded as every supersession of this store ends a job ([[JobDocs.superseding]]: whatever lease they
    * had, without the stage of a last failure, and without what the store kept for their windows, within
    * `checkpoints`); every other
    * unfinished job without a time since which it waits, or without a class, is given the missing one, the phase's
    * one time and [[bulkWork]]. A value a job has is not changed.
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
      val heads = Sources.all(unit, unfinished.map(_.source).distinct).map((id, source) => id -> source.head)
      val (older, current) = unfinished.partition(job => heads.get(job.source).exists(_ > job.revision))
      val ended = JobDocs.superseding(unit, older, checkpoints)
      val missing = current.filter(job => job.waitingSince.isEmpty || job.bulk.isEmpty)
      val at = unit.now
      JobStart(ended.documents + missing.size, ended.indexEntries + missing.size.toLong * JobDocs.collection.entries, missing.size, writing => {
        ended.write(writing)
        missing.foreach(job => JobDocs.put(writing, job.copy(waitingSince = job.waitingSince.orElse(Some(at)), bulk = job.bulk.orElse(Some(bulkWork(job))))))
      })
    }
  }
  /** `reseedClaimOrder`, one unit: every unfinished job waits from the unit's reading of the store's clock and is
    * filed by [[bulkWork]]; no state, fence, run or attempt changes, and a second call changes the time alone.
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
    JobDocs.read(unit, JobDocs.Unfinished)
    val (written, bulk) = JobDocs.reseed(unit, unit.now)
    ClaimOrderReseed(Math.toIntExact(written), Math.toIntExact(bulk))
  }
}
