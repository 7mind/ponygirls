package ponygirls.clickhouse

/** A failure of the storage engine: a fixed code and, where the server named one, its exception code. It never holds
  * the server's text, a statement or a value. What a caller may assume after each kind is said at the kind.
  */
final case class ClickHouseFailure(kind: ClickHouseFailure.Kind, exception: Option[Int]) extends RuntimeException(kind.code) {
  def code: String = kind.code
}
object ClickHouseFailure {
  enum Kind(val code: String) {
    /** Another writer's commit holds the slot this unit needed (design 5.2 step 4, 5.4): the head moved after the unit
      * read it. Nothing of the unit exists; run again, it reads the new head. */
    case ConflictWithWriter extends Kind("conflict-with-writer")
    /** The commit was sent and the unit's deadline passed before the server said what became of it (5.2 step 6). The
      * unit is whole in the log or absent, and the caller cannot tell which; the engine goes on resolving it and starts
      * no other writing unit of this process until it knows. */
    case OutcomeUnknown extends Kind("outcome-unknown")
    /** The unit outlived the bound from its opening read: refused here before its block was sent, by the server's
      * `not_stale` constraint, or by the deadline every snapshot read carries. Nothing of the unit exists. */
    case UnitTooLong extends Kind("unit-too-long")
    /** The unit's block would exceed the rows or the bytes one block may have (5.2 step 3): refused before it was sent.
      * Nothing of the unit exists; large data belongs in a staged table. */
    case UnitTooLarge extends Kind("unit-too-large")
    /** A lease the unit relied on ended before its block landed: the server's `lease` constraint refused it. Nothing of
      * the unit exists. The retrieval adapter's `stale-claim`. */
    case LeaseEnded extends Kind("lease-ended")
    /** The server or the network failed while no commit of the unit was in doubt (an opening read, a snapshot read, a
      * registration, a staged `INSERT`), or the server restarted and the unit did not land before (its only attempt
      * was refused `registered`, or its commit in doubt ended in the restart exit with the slot not its own: 5.2 steps
      * 5 and 6). Nothing of the unit exists and none of its attempts can land any more; the same call can be made
      * again. A staged `INSERT` that ends so has an unknown outcome: its stage is abandoned and must not be recorded
      * (5.2 step 2). */
    case Unavailable extends Kind("store-unavailable")
    /** The log contradicts an invariant of the design (a broken chain of headers, a head that moved backwards, a slot
      * with two headers): never a state to continue from. Every later unit of this engine fails the same way; the
      * service must stop. */
    case Fault extends Kind("store-fault")
  }
  def apply(kind: Kind): ClickHouseFailure = ClickHouseFailure(kind, None)
}
