package chronicle

import cats.effect.IO

/** The upkeep of what the archive's writers leave behind for later: the steps that [[EpochMaintenance]] runs one after
  * another, a pass an interval. A write of the archive is complete when it returns; what it no longer needs (a replaced
  * head's search aids, a purged source's stored content, a staged generation without a run, what made a replaced
  * generation searchable) stays until a step removes it, because removing it there would make the write as long as its
  * leftovers are large. What an ended upload staged goes at a step at the latest and may go earlier
  * ([[sweepUploads]]; [[UploadStore]], ''What is kept''). Every step guarantees, whatever its backend:
  *
  *  - '''Invisible to the readers of the archive's content.''' No read of a session answers otherwise because a step
  *    ran, runs or did not run ([[SessionReads]]: its description, messages, chunks, passages, Find, the context of a
  *    message, the statuses of its jobs), nor does the read of a revision's raw files. A step removes or rewrites only
  *    what none of these can select any more, or what they never select, and none of them depends on a pass (they
  *    select by the source's head and by its published generation).
  *  - '''Search: a pass changes no hit; a semantic search may be refused until its leftovers are gone.''' A step
  *    changes no hit that a search can answer: what it removes can no longer be a hit when it removes it (the entries
  *    of staged generations, which never were, and of replaced or retired ones, which no longer are), and it changes
  *    no entry that can be. Whether a semantic search is answered at all is another matter where the store bounds how many
  *    entries a scan examines. On PostgreSQL a semantic search's scan spends its budget on the entries it rejects
  *    ([[SemanticLegBudget]]), among them the entries of staged and of replaced generations that a pass has not yet
  *    removed, and those a pass removed that the store has not yet reclaimed. While such entries fill the budget
  *    before the scan reaches the nearest matching ones, the search is refused `unavailable`, never answered in part.
  *    So a semantic search that is refused before a pass may be answered only after it, and only once the store has
  *    reclaimed what the pass removed. A store whose semantic search examines every entry it may answer has no such
  *    budget and no such refusal.
  *  - '''The security epoch tells of one step.''' `sweepStaged` deletes generations: staged ones, which no reader
  *    could select. A deleted generation is of the security epoch's list ([[AccessEpochs]]), so the epoch advances in
  *    the unit that removes one. A caller that holds a reading of that epoch across a pass that removed a staged
  *    generation therefore finds it advanced and has to ask again, though no content it could read changed (a context
  *    read that straddles the pass is refused `authorization-changed`, and an authority captured before it is no
  *    longer verified). No other step advances an epoch; a step that removes no generation advances none; no step
  *    advances the indexing epoch.
  *  - '''It never removes committed content.''' What a revision that still exists holds (its messages, its raw files,
  *    its records) and what a view of a generation still reads (of a published one, and of a replaced one that no
  *    rebuild retired) stay, whatever state the step finds beside them (an ended upload of the same source, a staged
  *    generation of the same job).
  *  - '''Bounded.''' A step is a sequence of units of work, each atomic and each bounded by the store (PostgreSQL: a
  *    statement touches at most a fixed number of rows, in a transaction of its own; the merge of `tune` is bounded
  *    by the store's time limit for a statement alone): no unit holds what a writer or a reader needs for longer than
  *    its bound, however much the step has to do.
  *  - '''Idempotent and resumable.''' A step that finds nothing to do changes nothing, no epoch either. A step may
  *    fail, or be cancelled, between any two of its units: the units before stay, and a later call of the step does
  *    the rest. Two calls of a step, in one process or in two, at once or one after the other, leave what one leaves;
  *    on a store that cannot make the later of two units wait, one of two calls made at once in two processes may
  *    fail for the other ([[StorageFailureClass.ConflictWithWriter]]), with the units it ended in effect, and a later
  *    call does the rest.
  *  - '''Safe beside writers.''' A step holds nothing a writer needs for longer than a unit's bound, and by itself
  *    makes no writer of its own process fail: a writer that fails beside a step fails by the rule that made the
  *    step's work (a purge, a lease that passed). Between processes the same holds on a store that makes the later
  *    of two units wait (PostgreSQL); on one that cannot, a unit of a step and a unit of a writer in another process
  *    are refused one for the other as any two units are ([[StorageFailureClass.ConflictWithWriter]]): nothing of the
  *    refused unit exists, and its caller makes it again. What a writer is at work on when the step reaches it (a
  *    source under an ingest or an upload, a row another unit holds) is left as it is for a later pass. Where a step
  *    and a writer decide over the same
  *    thing, one takes effect after the other: a staged generation that a step found without a run and a retry that
  *    makes that run current again end with the generation removed and the run staging anew, or with the run current
  *    and the generation kept; never with a run continuing a generation that is being removed.
  *
  * A step is an effect: nothing happens until it runs. A failure of the store itself fails the step with a
  * [[StorageFailure]] and ends the pass it belongs to, whatever its class: a step that the store refused because
  * another writer committed first is not made again within the pass, and a unit that the store ended at its bound on
  * a unit's duration or size ([[StorageFailureClass.DeadlineExceeded]], [[StorageFailureClass.UnitTooLarge]]; a step's
  * units are bounded so that none reaches either) left nothing. The next pass runs every step again. One failure of
  * the store fails no step: that of PostgreSQL's marking of superseded revisions, which `tune` says. */
trait StorageMaintenance {
  /** The literal-search aids of revisions that are no longer a source's head: after a head moves to content that does
    * not continue it, what let the archive index find the old head's text by its fragments is switched off, then the
    * old content is marked done. The content itself stays (a pinned view of the old revision reads it). */
  def pruneCandidates: IO[Unit]
  /** What a purge left. The purge itself, in its one unit, made the source unreadable and removed its revisions,
    * generations and jobs for every reader and every claim at once; what else the store kept of them it may remove
    * afterwards, and this step removes it: the stored content of purged sources (their messages, raw files, records
    * and fragments), and, on a store that bounds what one unit changes, whatever of the source's the purge's unit did
    * not hold (what its jobs had accepted and its generations were made of), in bounded units. Nothing of it can be
    * selected by any port once the purge took effect. The source stays purged (its tombstone stays, and its identity
    * takes no new revision). Content that an ingest or an upload is still writing when the step reaches it is left
    * for a later pass (that writer fails at its commit).
    *
    * And the vectors of a `text` space to which no reference is left, on a store that keeps an embedding space's
    * vectors in that form, one for each distinct text of an owner
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R19, SV.R20): an owner's vector of a text
    * that no piece of that owner refers to any more, whichever statement removed the last reference. No port
    * returns such a vector from the commit that removed that reference on (SV.R17), so the step changes no answer;
    * nothing is promised of when it reaches one. Where that erasure fails, the step still makes its removal of the
    * purged sources' stored content, as after an erasure that succeeded, and then fails with the erasure's failure;
    * where the removal fails itself, the step fails with that failure instead, which is then what the pass reports,
    * and purged content can remain for a later pass (the specification's section 17, A18). */
  def deletePurged: IO[Unit]
  /** Part uploads: an attempt whose lease has passed by the store's clock, and which no operation of its own has
    * found so yet, ends Expired at the step; one whose lease has not passed is left as it is. Of an attempt that
    * ended, whichever way, what it staged and no revision holds is removed while the attempt still owns it, never the
    * content its source's revisions hold; an ended attempt that was not committed is forgotten once it is older than
    * the retention, with the receipts of its parts. The step is the latest moment at which what an ended attempt
    * staged goes, and no guarantee that it is there until then: a store may remove it earlier ([[UploadStore]],
    * ''What is kept''), and what the port answers of the attempt is the same either way. */
  def sweepUploads: IO[Unit]
  /** What only this backend has to do: it changes no answer of any port, only what reads cost the store, and a store
    * without such work does nothing. PostgreSQL merges the pending list of the fragments' trigram index, which every
    * literal search otherwise scans (a search that the store bounds in time can be refused `deadline` for that cost
    * as for any other). And it marks the rows of the revisions that a later publication of their session has
    * superseded and that no worker marked right after its switch ([[SupersededRevisions]]; migration 045), a
    * bounded number of them a call: a mark takes its row out of the index of the rows that are not marked, through
    * which a search under a filter reaches the revisions' rows; no port exposes the mark, and no answer of a port
    * depends on it (PostgreSQL's search reads it in its own statements under a filter). A failure of that
    * marking does not fail the step, the store's own failure included: it is logged and the step ends normally,
    * because a mark that is late changes no answer, and the steps after this one (below) are those that
    * ''Search'' depends on. A failure of the merge fails the step as any other. */
  def tune: IO[Unit]
  /** Staged generations that no run will continue ([[SessionArchive]], ''A claim that is no longer current publishes
    * nothing''): one whose job ended (Complete, Failed) or was queued again as another run, and one that a
    * publication abandoned, are removed with everything staged under them. A staged generation whose job is Queued or
    * Running with the run that staged it stays, and that run continues it. Each removal is the deletion of a
    * generation and advances the security epoch in its unit (above, and [[AccessEpochs]]); a call that removes none
    * advances nothing. */
  def sweepStaged: IO[Unit]
  /** Completes the retirement that the switches of all sources left ([[SessionArchive]], ''Retirement''): what a worker
    * that stopped after its switch did not remove, as [[SessionArchive.retire]] removes it for one source. It deletes
    * no generation and advances no epoch. What it removes made replaced generations searchable: no hit of a search,
    * and on PostgreSQL entries that cost a semantic search's scan its budget until the store has reclaimed them
    * (above). It also removes the embedding parts of ended runs, of every source and whichever way the run ended
    * ([[IndexCheckpoints]], ''What is kept''), with the references that name them: never a decision, never a part of
    * a run that has not ended or one that a reference of such a run names. Of those parts a store may remove a
    * bounded amount a call, where one is large; later calls remove the rest.
    *
    * And the vectors of a `text` space to which no reference is left, as [[deletePurged]] says of them: the
    * retirements that this step completes remove such references. */
  def retire: IO[Unit]
  /** Reclaims retired or detached shared-index storage, without changing any live answer. Each namespace gets a
    * bounded sequence of collector units; idle or failure ends that namespace's work, not the other's. Later
    * passes continue from the store's checkpoints. */
  def collectIndex: IO[Unit]
}
