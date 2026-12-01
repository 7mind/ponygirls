package chronicle

/** The archive's two counters of the changes after which an answer given earlier may no longer be given: the port by
  * which a caller that keeps an answer, or acts on one later, learns that it has to ask again. A caller reads a
  * counter, reads the archive, and reads the counter again: when the two readings are equal, no change the counter
  * counts took effect between them. Whatever the backend:
  *
  *  - '''They only grow.''' Of two readings of one counter, of any process, the one that began after the other had
  *    returned is not the smaller. A counter never returns to a value it had before a change: undoing a change (sharing
  *    restored after it was revoked) is another change.
  *  - '''A counter advances in the atomic unit of the change it counts.''' The change and the advance take effect
  *    together or not at all, for every reader at once: a reading that began after the change's unit of work ended is
  *    greater than every reading that returned before that unit began, and no reading is greater for a change that did
  *    not take effect. By how much a change advances a counter is the store's (PostgreSQL: one for each row changed).
  *  - '''The security epoch''' ([[security]]) advances with each of these, whoever makes it and through whichever port:
  *    a member is added to a group, changed or removed from it (sharing and its revocation); a user changes (its
  *    login, whether it is enabled, its credential), by a start of the archive too; a browser session is deleted, or
  *    its credential or its owner changes, or an end is set for it, or its end is moved earlier, or it is changed
  *    after its end; a source changes its owner, is purged or is deleted; a revision is deleted; a generation is
  *    deleted, a staged one that no reader could select among them; an owner's indexing is switched on or off.
  *  - '''The indexing epoch''' ([[indexing]]) advances when an owner's indexing is switched on or off, any owner's,
  *    and with nothing else. A choice that leaves the owner's indexing as it was (on again while it is on, another
  *    service's choice) advances neither counter.
  *  - '''What advances neither.''' A read of the archive's content: the reads of a session ([[SessionReads]]), the
  *    raw files of a revision, and a reading of these counters. New content: an ingest (a new source, a new
  *    revision), a claim, the work accepted under it, the parts of a publication, its switch and the retirement after
  *    it. A caller that holds a reading therefore keeps it across new content of the sources it read.
  *  - '''What advances the security epoch although no reader could tell the change.''' The removal of a staged
  *    generation, which is the deletion of a generation: by the start of a publication, for the staged generations
  *    that other runs of its job left, and by the store's maintenance ([[StorageMaintenance.sweepStaged]]), for those
  *    no run continues. A start of the archive ([[ArchiveLifecycle]]): it writes its users again and may advance the
  *    epoch though the declaration changed none of them. A caller that holds a reading across one of these asks again.
  *
  * Each call is a unit of work of its own that only reads: it answers the counter as it stands when the call runs.
  * Where the store can, it waits for no unit of work that writes. PostgreSQL makes it wait for the first phase of a
  * start of another process, which holds the counters' table to its end, and fails it as the store fails when that
  * wait outlasts the store's bound for one. A failure of the store itself is a [[StorageFailure]]. */
trait AccessEpochs {
  /** The security epoch, from 0. On a store that no start has prepared the reading fails as the store fails, a
    * [[StorageFailure]]; `security-state` when a prepared store holds no counter (an inconsistency of what it holds). */
  def security(): Long
  /** The indexing epoch, from 0. Its failures are those of [[security]]. */
  def indexing(): Long
  /** Refuses `unavailable` unless the indexing epoch is still `observed`: the last step of a read of indexed content
    * that began by reading it ([[SessionReads]], ''Indexing choices''). */
  final def requireIndexing(observed: Long): Unit = Check(indexing()==observed,"unavailable",AccessEpochs.indexingChanged)
}
object AccessEpochs {
  /** What a read answers when an owner's indexing was switched on or off while it ran. */
  val indexingChanged = "indexing policy changed during read; retry the request"
}
