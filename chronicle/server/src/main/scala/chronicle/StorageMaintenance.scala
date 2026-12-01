package chronicle

import cats.effect.IO

/** The upkeep of what the archive's writers leave behind for later: the steps that [[EpochMaintenance]] runs one after
  * another, a pass an interval. A write of the archive is complete when it returns; what it no longer needs (a replaced
  * head's search aids, a purged source's stored content, an ended upload's staging, a staged generation without a run,
  * what made a replaced generation searchable) stays until a step removes it, because removing it there would make the
  * write as long as its leftovers are large. Every step guarantees, whatever its backend:
  *
  *  - '''Invisible to readers.''' No read of any port answers otherwise because a step ran, runs or did not run: a step
  *    removes or rewrites only what no reader can select any more, or what readers never select. Reads and search
  *    never depend on a pass (they select by the source's head and by its published generation).
  *  - '''It never removes committed content.''' What a revision that still exists holds (its messages, its raw files,
  *    its records) and what a generation that a view can still name holds stay, whatever state the step finds beside
  *    them (an ended upload of the same source, a staged generation of the same job).
  *  - '''Bounded.''' A step is a sequence of units of work, each atomic and each bounded by the store (PostgreSQL: a
  *    statement touches at most a fixed number of rows, in a transaction of its own): no unit holds what a writer or a
  *    reader needs for longer than its bound, however much the step has to do.
  *  - '''Idempotent and resumable.''' A step that finds nothing to do changes nothing. A step may fail, or be
  *    cancelled, between any two of its units: the units before stay, and a later call of the step does the rest. Two
  *    calls of a step, in one process or in two, at once or one after the other, leave what one leaves.
  *  - '''Safe beside writers.''' A step holds nothing a writer needs for longer than a unit's bound, and by itself
  *    makes no writer fail: a writer that fails beside a step fails by the rule that made the step's work (a purge, a
  *    lease that passed). What a writer is at work on when the step reaches it (a source under an ingest or an upload,
  *    a row another unit holds) is left as it is for a later pass. Where a step and a writer decide over the same
  *    thing, one takes effect after
  *    the other: a staged generation that a step found without a run and a retry that makes that run current again end
  *    with the generation removed and the run staging anew, or with the run current and the generation kept; never
  *    with a run continuing a generation that is being removed.
  *
  * A step is an effect: nothing happens until it runs. A failure of the store itself fails the step with a
  * [[StorageFailure]] and ends the pass it belongs to; the next pass runs every step again. */
trait StorageMaintenance {
  /** The literal-search aids of revisions that are no longer a source's head: after a head moves to content that does
    * not continue it, what let the archive index find the old head's text by its fragments is switched off, then the
    * old content is marked done. The content itself stays (a pinned view of the old revision reads it). */
  def pruneCandidates: IO[Unit]
  /** What a purge left: the stored content of purged sources (their messages, raw files, records and fragments). The
    * purge itself already removed every revision, generation and job of the source and made it unreadable; the
    * source stays purged (its tombstone stays, and its identity takes no new revision). Content that an ingest or an
    * upload is still writing when the step reaches it is left for a later pass (that writer fails at its commit). */
  def deletePurged: IO[Unit]
  /** Part uploads: an attempt whose lease has passed by the store's clock ends Expired, at the step and not before;
    * of an attempt that ended, whichever way, what it staged and no revision holds is removed while the attempt still
    * owns it, never the content its source's revisions hold; an ended attempt that was not committed is forgotten once
    * it is older than the retention, with the receipts of its parts. */
  def sweepUploads: IO[Unit]
  /** What only this backend has to do, and what no port observes at all: a store without such work does nothing.
    * PostgreSQL merges the pending list of the fragments' trigram index, which every literal search otherwise scans. */
  def tune: IO[Unit]
  /** Staged generations that no run will continue ([[SessionArchive]], ''A claim that is no longer current publishes
    * nothing''): one whose job ended (Complete, Failed), was queued again as another run, or is gone, and one that a
    * publication abandoned, are removed with everything staged under them. A staged generation whose job is Queued or
    * Running with the run that staged it stays, and that run continues it. */
  def sweepStaged: IO[Unit]
  /** Completes the retirement that the switches of all sources left ([[SessionArchive]], ''Retirement''): what a worker
    * that stopped after its switch did not remove, as [[SessionArchive.retire]] removes it for one source. */
  def retire: IO[Unit]
}
