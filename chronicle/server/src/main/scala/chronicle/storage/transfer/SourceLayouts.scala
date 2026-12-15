package chronicle.storage.transfer

/** Which source layout a transfer's header may carry: the number of the last PostgreSQL migration its frozen source ended at.
  * It is the one rule of every store's start and handle checks; its two bounds are arguments of the caller, never defaults:
  * the layout at which the transfer was released and the layout of the running build.
  *  - A COMPLETED transfer is admitted from the release layout up to the current one, both included: its content does not
  *    depend on the layout, and a later build serves what an earlier one imported. A layout above the current one is a build's
  *    that this one is not; one below the release layout is of a build that never released the transfer.
  *  - A transfer IN FLIGHT is admitted only at the current layout: a run is finished or cancelled by a build of the layout that began it.
  * `completed` is read only where it decides (a layout strictly between the bounds). */
private[chronicle] object SourceLayouts {
  def admitted(layout: Int, completed: => Boolean, released: Int, current: Int): Boolean = {
    require(released <= current, "the release layout is not above the current one")
    layout == current || (released <= layout && layout < current && completed)
  }
}
