package ponygirls.clickhouse

import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** A failure of the storage engine that the stores' common vocabulary has no class for: a fixed code and, where the
  * server named one, its exception code. It never holds the server's text, a statement or a value.
  *
  * What a unit of the engine fails with, and where each failure is stated:
  *  - what its `work` threw: such a unit commits nothing;
  *  - a `ponygirls.storage.StorageFailure` of one of the four classes every storage port names, with the guarantee of its
  *    class: `outcome-unknown`, `conflict-with-writer`, `unit-too-long`, `unit-too-large` ([[ClickHouseFailure.common]]
  *    says when the engine raises each). A caller and a port's adapter read them by `StorageFailure.classOf`; they pass
  *    through an adapter unchanged;
  *  - a [[ClickHouseFailure]], the engine's own: `lease-ended`, `store-unavailable`, `store-fault` ([[Kind]]). After each
  *    of them nothing of the unit exists. `store-layout` is a start's, a pass's, a writer's that found the log's
  *    beginning moved, a unit's that records a stage whose age passes, or every unit's of a writer whose commit met
  *    a floor row it
  *    cannot read, and names its causes and its tellers where it is defined ([[Kind.Layout]]): nothing of the unit
  *    that is told so was written. An adapter turns them into what its port says: `lease-ended` into the port's
  *    refusal of a stale claim, `store-unavailable` into the port's class for a store that may take the unit later;
  *  - the runtime's `RuntimeFailure`, from the writers' queue and the readers' admission: `admission-full`,
  *    `admission-timeout`, `runtime-closed`. The unit did not start.
  */
final case class ClickHouseFailure(kind: ClickHouseFailure.Kind, exception: Option[Int]) extends RuntimeException(kind.code) {
  def code: String = kind.code
}
object ClickHouseFailure {
  enum Kind(val code: String) {
    /** A lease the unit relied on ended before its block landed: the server's `lease` constraint refused it. Nothing of
      * the unit exists or will exist. The retrieval adapter's `stale-claim`: a refusal by the port's own rules, not a
      * failure of the store. */
    case LeaseEnded extends Kind("lease-ended")
    /** The server or the network failed while no commit of the unit was in doubt (an opening read, a snapshot read, a
      * registration, a staged `INSERT`), or the server restarted and the unit did not land before (its only attempt
      * was refused `registered`, or its commit in doubt ended in the restart exit with the slot not its own: 5.2 steps
      * 5 and 6). Nothing of the unit exists and none of its attempts can land any more; the same call can be made
      * again, later. A staged `INSERT` that ends so has an unknown outcome: its stage is abandoned and must not be
      * recorded (5.2 step 2). */
    case Unavailable extends Kind("store-unavailable")
    /** The log contradicts an invariant of the design (a broken chain of headers, a head that moved backwards, a slot
      * with two headers): never a state to continue from. A unit fails so before its block is sent, and nothing of it
      * exists (a unit that meets the fault after its block was sent is told `outcome-unknown`). Every later unit of this
      * engine fails the same way; the service must stop. */
    case Fault extends Kind("store-fault")
    /** The store is not one this engine starts on, or is collected under rules it cannot keep.
      *
      * Its tables: `control`, `incarnation` or a staged table declared to the engine is not the table the engine's own
      * statement makes ([[TableCheck]]): its definition differs, or is longer than the engine allows the answer that
      * holds it. Told by `createTables`; by the first unit of an engine whose `createTables` was not called, before
      * any unit runs; and by a collection pass, for a staged table it would delete from, before it records a floor.
      *
      * Its collection: the layout its floor row names is not the engine's ([[Floor.Layout]]), or the row is longer
      * than this layout writes one, or the horizon recorded there is shorter than twice the engine's unit duration,
      * so that a unit of this engine could outlive what a collection pass keeps for it. Told by `createTables`, by a
      * collection pass, and by a writer that found the log's beginning moved. A floor row of another layout, or
      * longer than this layout's, is told by two more, both in a service that is running: a unit that records a
      * stage whose age passes, which reads the stage floor in that row at its head ([[WriteView.record]] throws
      * `store-layout` and the unit sends no block, also where its `work` catches that; its caller is told what
      * escapes `work`, else the first failure that a read of the unit kept; a stage refused for its age
      * is spent, nothing is read for it, and its unit is not failed); and every unit of a writer after its commit met
      * such a row beside a slot it found empty (that unit's caller was told `outcome-unknown`; the writer refuses
      * every unit after it before anything of it is sent).
      *
      * A pass's horizon: the horizon a pass would collect with, the longer of the store's and its own, is shorter
      * than twice the stale bound of the `control` the engine verified where it started, so that a block could land
      * in a slot the pass has collected ([[Collector]]). Told by the pass, before it records a floor.
      *
      * Nothing was written by the unit that is told so. Waiting does not change it: the store, the release or the
      * configuration is the wrong one, and a start that meets it ends. A running service that meets it is not
      * stopped by the engine: [[ClickHouseEngine.faulted]] does not end and its reads go on, while its writes of
      * the two kinds above are refused, until the release that keeps the store's layout replaces it. */
    case Layout extends Kind("store-layout")
  }
  def apply(kind: Kind): ClickHouseFailure = ClickHouseFailure(kind, None)

  /** A failure of one of the classes every storage port names, as the engine raises it: no failure of the backend's is
    * behind it. The guarantee is the class's (`ponygirls.storage.StorageFailureClass`); the engine raises
    *  - `OutcomeUnknown` when the unit's block was sent and the unit's deadline passed before the server said what
    *    became of it (design 5.2 step 6), when the engine closes while a commit is in doubt, and when anything else
    *    goes wrong after the block was sent. The unit is whole in the log or absent; while the engine lives it goes on
    *    resolving it and starts no other writing unit of this process until it knows. Also when a unit finds its slot
    *    empty beside a recorded floor above it: a collection pass may have removed the unit's header, nothing is left
    *    to resolve the unit by, and it ends so ([[Writer]]);
    *  - `ConflictWithWriter` when another commit follows the head the unit read (5.2 step 4, 5.4): the server's
    *    check of the head refused the unit's block, or another commit holds the slot the unit needed. Run again,
    *    it reads the new head;
    *  - `UnitTooLong` when the unit outlived the bound from its opening read: refused here before its block was sent,
    *    by the server's `not_stale` constraint (after a commit in doubt: once the slot is decided against it), or by
    *    the deadline every snapshot read carries; and when a collection pass recorded a floor above the unit's head,
    *    which every read that the store answers checks;
    *  - `UnitTooLarge` when the unit's block would exceed the rows or the bytes one block may have (5.2 step 3), or
    *    the JSON form of one of its rows the bound of a row ([[UnitLimits.rowJson]]): refused before it was sent, and
    *    for a row already at a read beside which the unit's own rows would travel. Large data belongs in a staged
    *    table. */
  private[clickhouse] def common(failureClass: StorageFailureClass): StorageFailure = StorageFailure(failureClass, None)
}
