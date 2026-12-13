package chronicle.storage.mongodb

import chronicle.PiecesSweepContract
import java.lang.management.ManagementFactory

final class MongoPiecesSweepContractTest extends PiecesSweepContract(MongoSweepContractFixture) {
  private def load: Double = ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage

  override def beforeEach(context: munit.BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"MongoDB sweep contract start (load $load%.2f): ${context.test.name}")
  }

  override def afterEach(context: munit.AfterEach): Unit = try {
    println(f"MongoDB sweep contract end (load $load%.2f): ${context.test.name}")
  } finally super.afterEach(context)
}
