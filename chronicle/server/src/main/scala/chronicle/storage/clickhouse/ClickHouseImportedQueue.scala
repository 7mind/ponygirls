package chronicle.storage.clickhouse

import chronicle.{DomainError, IndexProfileCatalog}
import ponygirls.clickhouse.ReadView

/** The one writer of a checked serving of a completed import: the namespaces that the import left unbound are bound, and
  * the job queue is repaired as an ordinary archive's start repairs it ([[QueueStart.start]], the same code on the same
  * kind of view), in ONE unit, so that there is no state in which a namespace is bound and the queue is not yet repaired
  * and a later serving would take that for done. Nothing says "repaired": every serving looks at the queue it finds.
  *
  * What it repairs, as the ordinary start does: an unfinished job of a revision older than its source's head ends
  * superseded whatever its lease (Failed, a new fence, no lease, no queue row, its partial answers and chain markers
  * dropped), so its claim is rejected from then on; an unfinished job without its waiting time or its class is given them.
  * It does not retarget owners, install a declaration, reseed the claim order or touch a job that is in order.
  *
  * '''A quiet serving writes nothing.''' One snapshot confirms the completion (the caller's `confirm`), asks the two
  * bindings and reads the queue; both bound and nothing to repair send no writing unit. Otherwise ONE writing unit repeats
  * the confirmation and both readings on its own state, initializes only a namespace that is still unbound and proved
  * empty, and repairs the queue it reads there. A refusal of the unit (a completion that moved, a namespace with data and
  * no rule, a repair beyond one unit's rows or bytes) leaves nothing of it: the whole unit is refused.
  *
  * '''Reads''' (a key prefix bounds a read, not the rows wanted): the caller's `confirm`; the bindings
  * ([[ClickHouseImportedStoreEvidence.bindings]]); the queue as the ordinary start reads it ([[QueueStart.unfinished]]: the
  * queue's index under its empty prefix in pages bounded by `limits.rowBytes`, then the exact Job and Src keys, through
  * `LiveSources`' bounded census of at most `LiveSources.QueueKeys` sources, beyond which it refuses `read-budget`).
  * A repair's partial answers are read by job prefix, a missing class's cohort, member and target by point keys.
  *
  * '''An unknown outcome''' of the writing unit is the engine's: this returns no count and no handle then, resubmits
  * nothing and states nothing; only that unit's own receipt would prove it. A later serving acts on what it finds. */
private[clickhouse] object ClickHouseImportedQueue {
  /** What one writing unit did, as the unit's acknowledged commit (or its empty block) answered: the jobs it ended
    * superseded and the jobs it gave a missing waiting time or class. */
  final case class Repaired(ended: Int, filled: Int)

  private def superseded(queue: Vector[(StoredJob, StoredSource)]): Int = queue.count((job, source) => source.head > job.revision)
  private def unfinished(queue: Vector[(StoredJob, StoredSource)]): Boolean =
    queue.exists((job, source) => source.head > job.revision || job.waitingSince.isEmpty || job.bulk.isEmpty)

  /** The serving's writer for `native`, the joined handle of a completed import that its checked start lent. `confirm`
    * reads the completion in the view it is given and throws a typed refusal unless it is the one the start proved (it
    * writes nothing; `ClickHouseImportedStoreStart.Lent.confirm`, or the Files entrance's own comparison). Preconditions:
    * the handle's search units are bound ([[ClickHouseStorage.searchUnits]]) and nothing else has bound or repaired this
    * start. Blocking. */
  def serving(native: ClickHouseStorage, catalog: IndexProfileCatalog, confirm: ReadView => Unit): Repaired = {
    val units = native.searchUnits.getOrElse(throw DomainError("internal", "joined ClickHouse storage was not bound"))
    val bytes = native.limits.rowBytes
    val quiet = native.reading { view =>
      confirm(view)
      ClickHouseImportedStoreEvidence.bindings(view, catalog) && !unfinished(QueueStart.unfinished(view, bytes))
    }
    if (quiet) Repaired(0, 0) else native.writing { view =>
      confirm(view)
      if (!ClickHouseImportedStoreEvidence.bindings(view, catalog)) units.initialize(view)
      val queue = QueueStart.unfinished(view, bytes)
      Repaired(superseded(queue), QueueStart.start(view, queue))
    }
  }
}
