package chronicle.storage.clickhouse

import java.lang.management.ManagementFactory

sealed abstract class ClickHousePiecesPurgeContractTest(prefixes: Option[List[String]]) extends ClickHousePiecesPurgeContractFixture {
  import ClickHousePiecesPurgeContractTest.*

  final override def munitTests() = super.munitTests().filter { test =>
    def matches(group: List[String]) = group.exists(test.name.startsWith)
    prefixes.fold(!matches(Atomicity ++ Ordering))(matches)
  }

  private val os = ManagementFactory.getOperatingSystemMXBean
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"ClickHouse purge contract start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"ClickHouse purge contract end (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  } finally super.afterEach(context)
}

final class ClickHousePiecesPurgeContractAtomicityTest extends ClickHousePiecesPurgeContractTest(Some(ClickHousePiecesPurgeContractTest.Atomicity))
final class ClickHousePiecesPurgeContractOrderingTest extends ClickHousePiecesPurgeContractTest(Some(ClickHousePiecesPurgeContractTest.Ordering))
final class ClickHousePiecesPurgeContractLifecycleTest extends ClickHousePiecesPurgeContractTest(None)

private object ClickHousePiecesPurgeContractTest {
  val Atomicity = List("bare purge", "receipted purge", "purge detaches", "step rollback")
  val Ordering = List("purge wins", "committed publication", "in-flight")
}
