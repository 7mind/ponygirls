package chronicle.storage.clickhouse

import chronicle.{OwnerMutationsContract, StorageMaintenanceContract, UploadStoreContract}
import scala.concurrent.duration.*

final class FsUploadStoreClickHouseTest extends UploadStoreContract(ClickHouseFilesystemAdapter.Uploads) {
  // First complete leg on the takeover tree: NUL projection, start-time rule and visibility took 23.4, 20.4 and 20.1 s.
  override val munitTimeout = 55.seconds
}
final class FsStorageMaintenanceClickHouseTest extends StorageMaintenanceContract(ClickHouseFilesystemAdapter.Uploads) {
  // First owned leg on the takeover tree: the read-preservation pass, second pass and ended-upload pass took 53.0, 49.4 and 28.2 s.
  override val munitTimeout = 2.minutes // Keep the contract's own floor.
}
final class FsOwnerMutationsClickHouseTest extends OwnerMutationsContract(ClickHouseFilesystemAdapter.Uploads) {
  // First owned leg on the takeover tree: the group limit and two longest cases took 139.3, 18.9 and 13.1 s.
  override val munitTimeout = 4.minutes
}
