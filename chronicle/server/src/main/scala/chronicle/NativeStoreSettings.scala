package chronicle

import java.nio.file.Path
import ponygirls.clickhouse.Endpoint
import ponygirls.mongodb.MongoEndpoint
import scala.concurrent.duration.FiniteDuration

/** Only the selected native endpoint, after decoding and without having opened a client or a file root. */
private[chronicle] enum NativeStoreSettings {
  case Mongo(endpoint: MongoEndpoint, startWait: FiniteDuration, placement: NativeStoreSettings.Placement)
  case ClickHouse(endpoint: Endpoint, startWait: FiniteDuration, placement: NativeStoreSettings.Placement)
}

private[chronicle] object NativeStoreSettings {
  enum Placement {
    case InStore
    case OnDisk(root: Path)
  }
}
