package chronicle

/** The owner's mass retry of its failed indexing jobs: the operations `PreviewMassRetry` and `ApplyMassRetry`, the
  * plan and the unit member of the owner's mutations ([[OwnerMutations.massRetryPlan]], [[OwnerUnit.massRetry]]).
  * The model, the port's two members and their places in the logic exist; nothing of it is built yet, and every
  * entry refuses by [[notBuilt]]. */
object MassRetry {
  /** The refusal of every entry of the mass retry until it is built: a fault of this tree, never a reply. */
  private[chronicle] def notBuilt: Nothing = throw new UnsupportedOperationException("the mass retry of failed indexing jobs is not built yet")
}
