package chronicle.storage.mongodb

import chronicle.{ArchiveLifecycle, ClaimOrderReseed, IndexCheckpoints, JobClaims, SessionArchive}
import ponygirls.mongodb.{ReadUnit, WriteUnit}

/** Jobs (`StorePart.Jobs`): [[JobClaims]] and [[IndexCheckpoints]] whole, with the annotation ledger; of
  * [[SessionArchive]] the operations of a claimed job (`defer`, `renew`, `authorizeModelDispatch`, `progress`) and
  * the records of an attempt's failure (`fail`, `holdTransient`, `holdProvider`); of [[ArchiveLifecycle]] the renewal
  * of the claim order; and what a start does with jobs ([[startJobs]]). The other members of those ports are other
  * concerns': the ingest and the description of a session ([[ContentPorts]]), publications ([[PublicationPorts]]),
  * the start itself ([[LifecyclePorts]]).
  *
  * The unit of an operation that a case's store can be asked to fail runs under the operation's name
  * ([[StorageUnits.unit]], [[Units]]).
  *
  * The concern is built in two parts, each in files of its own. Here: the documents of jobs ([[JobDocs]]), the
  * claims ([[ClaimPorts]]), the operations of a claimed job ([[ClaimOperations]]), the records of a failure
  * ([[FailureRecords]]) and the queue's part of a start and of the renewal of the claim order ([[QueueStart]]). The
  * annotation ledger with the accepted work is [[CheckpointPorts]]. Both judge a claim by its authority
  * ([[Authority]], [[ClaimUnits]]). The rest of the storage names four things of the concern: this trait,
  * [[startJobs]] with [[JobStart]], [[JobPorts.collections]] and [[JobLimits]]. */
private[mongodb] trait JobPorts extends JobClaims with SessionArchive with ArchiveLifecycle with StorageUnits with ClaimUnits with ClaimPorts with ClaimOperations with FailureRecords
  with CheckpointPorts {
  /** The jobs' step of a start's first phase, inside the phase's unit (`ArchiveLifecycle`, ''The first phase''): the
    * unfinished jobs of revisions older than their source's head end superseded, whatever their lease; every
    * unfinished job that lacks a time since which it waits, or a class, is given the missing one, from the unit's one
    * time; the partial answers kept for the jobs that ended superseded are removed.
    *
    * The step is decided here, of the unit's state and before the phase has written anything, and it is written by
    * the phase, once the phase has admitted everything that its unit writes ([[UnitBounds.admit]]): it answers what
    * it would write, counted, the number of jobs whose claim-order values it fills, and its writes ([[JobStart]],
    * [[QueueStart.start]]). */
  private[mongodb] def startJobs(unit: ReadUnit): JobStart = QueueStart.start(unit, limits.jobs.checkpoints)

  /** One unit ([[QueueStart.reseed]]); beyond the bounds of a unit it is refused before it writes. */
  def reseedClaimOrder(): ClaimOrderReseed = writing(QueueStart.reseed(_, limits.unit))
}
private[mongodb] object JobPorts {
  /** The collections of the concern, which a start makes with their indexes ([[Catalogue]]): the jobs
    * ([[JobDocs.collection]]), and those of the ledger and of accepted work ([[CheckpointPorts.collections]]). */
  val collections: Vector[Collection] = JobDocs.collection +: CheckpointPorts.collections
}

/** What the jobs' step of a start decided ([[JobPorts.startJobs]]): the documents and the index entries that its
  * writes hold ([[UnitBounds]]), the number of jobs whose claim-order values it fills, and the writes themselves,
  * which the first phase runs in its unit once it has admitted the unit whole. */
private[mongodb] final case class JobStart(documents: Long, indexEntries: Long, filled: Int, write: WriteUnit => Unit)
private[mongodb] object JobStart {
  /** The step on a store without unfinished jobs. */
  val none: JobStart = JobStart(0L, 0L, 0, _ => ())
}

/** What a unit is about to write of jobs, decided of the unit's state before the unit's first write: the documents
  * and the index entries that the writes hold ([[UnitBounds]]), and the writes themselves. Whoever makes the unit
  * admits everything that the unit writes ([[UnitBounds.admit]]) and then runs them. */
private[mongodb] final case class JobWrites(documents: Long, indexEntries: Long, write: WriteUnit => Unit) {
  /** These writes and then `more`, counted together. */
  def and(more: JobWrites): JobWrites = JobWrites(documents + more.documents, indexEntries + more.indexEntries, unit => { write(unit); more.write(unit) })
}
private[mongodb] object JobWrites {
  /** Nothing to write. */
  val none: JobWrites = JobWrites(0L, 0L, _ => ())
}

/** The bounds that the units of jobs keep ([[Limits.jobs]]), given to the storage's constructor so that a suite can
  * make them small.
  *
  * @param checkpoints the bounds of the ledger and of accepted work ([[CheckpointLimits]])
  * @param running the most Running jobs of the owners it asks that one claim judges ([[Claims]]). Each of them
  *                decides what the claim's rule may take, so a claim that would not read them all takes nothing:
  *                it is refused, `internal`. They are the jobs in work, whose number the lanes of all processes
  *                bound, and a claim reads each whole
  * @param asked the most owners that one statement of a claim names; a claim that asks more reads them in groups
  *              of so many. It bounds a statement, not what a claim can ask */
final case class JobLimits(checkpoints: CheckpointLimits, running: Int, asked: Int) {
  require(running >= 1 && asked >= 1, "a claim judges a Running job and asks an owner")
}
object JobLimits {
  /** 4096 Running jobs, as the storage on ClickHouse bounds them: at about half a KiB a job a claim reads 2 MiB of
    * them at the most, and a unit of a claim that ended every one of them and took a job would write 4097 documents
    * and 20 485 index entries of jobs, and at most 4097 documents with as many index entries of what the ended jobs
    * kept for their windows ([[CheckpointLimits.superseded]]): together inside the bounds of a unit
    * ([[UnitBounds.production]]). */
  val Running = 4096
  /** 1000 owners a statement: an owner's id has at most 128 characters, so the names of a statement stay below a
    * MiB of the 16 MiB that a statement may hold. */
  val Asked = 1000
  val production: JobLimits = JobLimits(CheckpointLimits.production, Running, Asked)
}
