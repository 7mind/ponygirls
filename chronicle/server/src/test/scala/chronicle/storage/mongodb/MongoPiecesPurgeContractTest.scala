package chronicle.storage.mongodb

import java.lang.management.ManagementFactory

final class MongoPiecesPurgeContractTest extends MongoPiecesPurgeContractFixture {
  private def load: Double = ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage

  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"MongoDB purge contract start (load $load%.2f): ${context.test.name}")
  }

  override def afterEach(context: AfterEach): Unit = try {
    println(f"MongoDB purge contract end (load $load%.2f): ${context.test.name}")
  } finally super.afterEach(context)
}
