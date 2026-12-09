package chronicle

import chronicle.api.*
import java.sql.Connection
import java.util.UUID

/** The owner's mass retry of its failed indexing jobs: the operations `PreviewMassRetry` and `ApplyMassRetry`, the
  * plan and the unit member of the owner's mutations ([[OwnerMutations.massRetryPlan]], [[OwnerUnit.massRetry]]).
  * The model, the port's two members, their places in the logic and the entries of the PostgreSQL store below
  * exist; nothing of it is built yet, and every entry refuses by [[notBuilt]]. */
object MassRetry {
  /** The refusal of every entry of the mass retry until it is built: a fault of this tree, never a reply. */
  private[chronicle] def notBuilt: Nothing = throw new UnsupportedOperationException("the mass retry of failed indexing jobs is not built yet")
  /** The temporary table of an apply's transaction that holds its captured selection, and the statement that makes
    * it: each selected job with the fence under which it was captured and its treatment (`renewed`, or re-queued).
    * It ends with its transaction. */
  private[chronicle] val selection="ch_mass_retry_selection"
  private[chronicle] val capture=s"CREATE TEMP TABLE $selection(id uuid PRIMARY KEY,fence bigint NOT NULL,renewed boolean NOT NULL) ON COMMIT DROP"
  /** [[OwnerMutations.massRetryPlan]] on a connection whose transaction reads one state (REPEATABLE READ). */
  def preview(c: Connection,owner: String,defaultEnabled: Boolean): MassRetryPlan = notBuilt
  /** [[OwnerUnit.massRetry]] on the connection of the owner's unit. */
  def apply(c: Connection,owner: String,request: UUID,targetProfile: String,selectionHash: String,confirm: Boolean,defaultEnabled: Boolean): MassRetryResult = notBuilt
  /** The writes of an apply, over the captured selection of its transaction ([[selection]]): the one update of the
    * captured jobs, each under the fence it was captured with and still `Failed`; the check that the update wrote
    * as many jobs as the selection holds, of either treatment; and, where a job is renewed, the request's row and a
    * member's row for each renewed job that the update returned, at `target`. Returns the number of the members. A
    * selection of which the update wrote fewer jobs is the fault `internal`, and its caller's transaction keeps
    * nothing. */
  private[chronicle] def queue(c: Connection,owner: String,request: UUID,target: OwnerTarget,selectionHash: String): Long = notBuilt
}
