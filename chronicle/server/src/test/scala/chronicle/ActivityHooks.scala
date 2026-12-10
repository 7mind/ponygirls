package chronicle

import chronicle.api.*
import java.time.{Clock,Instant}
import java.time.temporal.ChronoUnit
import java.util.UUID

/** What the suites of Activity ask of a store beside its ports; both backends honour every member (ContractStore). */
trait ActivityHooks {
  /** An Activity index over the store, of a deployment that runs the claim order `view` and executes the profiles of the
    * store's catalog. Each read answers over the store as it then stands and is judged at `clock`'s instant, not at the
    * store's clock: a case fixes the instant its reads observe at. PostgreSQL: PostgresActivity on the store's database.
    * In memory: MemoryActivity over the store's archive and its collector reports. */
  def activity(view: ActivityClaimOrderView,clock: Clock): ActivityIndex
  /** `run` with `activity` as another deployment on this store has it: one that executes `catalog`'s profiles and not the
    * store's, so that an owner's retained target can be a profile it does not execute. PostgreSQL: a second Database of the
    * store's configuration with `catalog`, not started (it migrates and registers nothing), closed after `run`. In memory:
    * MemoryActivity with `catalog` over the same archive. */
  def activityOf(catalog: IndexProfileCatalog)(run: ((ActivityClaimOrderView,Clock) => ActivityIndex) => Unit): Unit
}
