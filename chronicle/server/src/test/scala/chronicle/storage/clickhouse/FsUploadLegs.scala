package chronicle.storage.clickhouse

import chronicle.{OwnerMutationsContract, StorageMaintenanceContract, UploadStoreContract}
import scala.concurrent.duration.*

final class FsUploadStoreClickHouseTest extends UploadStoreContract(ClickHouseFilesystemAdapter.Uploads) {
  // First complete leg: visibility, head switch and NUL projection took 16.545, 13.407 and 12.339 s.
  override val munitTimeout = 55.seconds
}
final class FsStorageMaintenanceClickHouseTest extends StorageMaintenanceContract(ClickHouseFilesystemAdapter.Uploads) {
  // First owned leg: the read-preservation pass, second pass and ended-upload pass took 25.095, 23.168 and 19.767 s.
  override val munitTimeout = 2.minutes // Keep the contract's own floor.
}
final class FsOwnerMutationsClickHouseTest extends OwnerMutationsContract(ClickHouseFilesystemAdapter.Uploads) {
  // First owned leg: the group limit and two longest mass retry cases took 78.950, 11.072 and 8.858 s.
  override val munitTimeout = 4.minutes
}
