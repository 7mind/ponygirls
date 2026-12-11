package chronicle.storage.clickhouse

import chronicle.*
import java.util.UUID

trait ClickHouseAccountHooks { self: ClickHouseStore =>
  // The account plane and the owner's mutations (A5).
  def share(owner: String, reader: String): Unit = later("groups and their members", "A5")
  def revokeSharing(owner: String, reader: String): Unit = later("groups and their members", "A5")
  def indexing(owner: String, allowed: Boolean, epoch: Long): Unit = later("the owners' indexing preferences", "A5")
  def chooseIndexing(owner: String, on: Boolean): Unit = later("the owners' indexing preferences", "A5")
  def retry(job: UUID): Unit = later("OwnerMutations", "A5")
  def purge(id: UUID): Unit = later("OwnerMutations", "A5")
  def accounts: AccountUnits = later("the account units", "A5")
  def auth(declared: Config): Auth = later("the account units", "A5")
  def auth(declared: Config, jobs: JobBudget): Auth = later("the account units", "A5")
  def mutations: OwnerMutations = later("OwnerMutations", "A5")
  def receipts(owner: String): Int = later("OwnerMutations", "A5")
  def endInvitation(invitation: UUID): Unit = later("OwnerMutations", "A5")
  def leftBehind(source: UUID): Int = later("the owner's purge", "A5")
  def arriving[A](unit: => A): Arrival[A] = later("UploadStore", "A6")
}
