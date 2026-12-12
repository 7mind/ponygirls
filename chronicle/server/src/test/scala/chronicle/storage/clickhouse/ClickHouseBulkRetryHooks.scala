package chronicle.storage.clickhouse

import java.util.UUID

trait ClickHouseBulkRetryHooks extends ClickHouseUnbuiltHooks { self: ClickHouseStore =>
  override def retryFailed(owner: String): Long = {
    val plan = mutations.retryFailedPlan(owner)
    mutations.mutate(owner)(_.retryFailed(UUID.randomUUID(), plan.targetProfile, plan.selectionHash, true)).retried
  }
}
