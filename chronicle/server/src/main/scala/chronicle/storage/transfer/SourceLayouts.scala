package chronicle.storage.transfer

/** STAND-IN of the red commit: today's equality of a header's layout with the build's current one. */
private[chronicle] object SourceLayouts {
  def admitted(layout: Int, completed: => Boolean, released: Int, current: Int): Boolean = layout == current
}
