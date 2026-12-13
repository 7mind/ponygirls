package chronicle.storage.clickhouse

import chronicle.*
import java.lang.management.ManagementFactory
import java.util.UUID
import ManifestArchiveClickHouseMeasurement.{publish, query, request}

final class ManifestArchiveStoreClickHouseTest extends ManifestArchiveStoreContract {
  override val munitTimeout: scala.concurrent.duration.Duration = ClickHouseAdapter.LegBound
  private val os = ManagementFactory.getOperatingSystemMXBean
  private var beforeLoad = 0d
  override def beforeEach(context: munit.BeforeEach): Unit = {
    super.beforeEach(context)
    beforeLoad = os.getSystemLoadAverage
  }
  override def afterEach(context: munit.AfterEach): Unit = try {
    println(f"ClickHouse Archive '${context.test.name}': load $beforeLoad%.2f -> ${os.getSystemLoadAverage}%.2f (1 min)")
  } finally super.afterEach(context)

  protected def withFixture(config: Config)(work: ManifestArchiveStoreContract.Fixture => Unit): Unit =
    ManifestArchiveClickHouseFixture(config)(work)

  private def share(store: ContractStore, owner: String, reader: String): () => Unit = {
    val group = UUID.randomUUID()
    val invite = UUID.randomUUID()
    store.mutations.mutate(owner) { unit => unit.created(group, "Readers"); unit.invited(invite, group, reader) }
    store.mutations.mutate(reader)(_.accepted(invite, group))
    () => store.mutations.mutate(owner)(_.removed(group, reader))
  }

  test("revoking a real sharing edge during caller admission withholds the card and its witness") {
    ManifestArchiveClickHouseFixture(Fixtures.config()) { f =>
      val (id, chunks) = publish(f, "a", request("shared", "copper latch"))
      val revoke = share(f.store, "a", "b")
      val q = query("mode:lexical copper", 1)
      val visible = f.door.planSearch("b", q, ReadBudget.unrestricted).execute("b", Nil)
      assertEquals(visible.page.rows.map(_.head.id), List(id))
      assertEquals(visible.evidence.flatMap(_.matches.map(_.view)), List(f.store.archive.session("a", id).view))
      assertEquals(f.fetchedPieces, chunks.map(_.id).toVector)
      var charged = false
      val caller = ReadBudget.admitted(new ReadAdmission {
        def consume(bytes: Long): Unit = { assert(bytes > 0L); revoke(); charged = true }
      })
      assertEquals(intercept[DomainError](f.door.planSearch("b", q, caller).execute("b", Nil)).code, "authorization-changed")
      assert(charged)
      assertEquals(f.door.planSearch("b", q, ReadBudget.unrestricted).execute("b", Nil).evidence, Nil)
    }
  }

  test("producer lookup returns readable unpublished heads in UUID order, shadows before counting and refuses lookup overflow") {
    ManifestArchiveClickHouseFixture(Fixtures.config()) { f =>
      val producer = "producer/one%"
      val absent = "producer/absent%"
      val budget = ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = fail("lookup charged") })
      def ingest(owner: String, child: Option[String]): ProducerSession = {
        val r = request("title", "unindexed")
        val written = f.store.archive.ingest(owner, r.copy(source = r.source.copy(producerSessionId = producer, subagentId = child)))
        ProducerSession(written.sessionId, owner, child)
      }
      val shared = List(ingest("b", None), ingest("b", Some("branch"))).sortBy(_.id.toString)
      assertEquals(f.door.producerSessions("a", producer, budget), f.door.producerSessions("a", absent, budget))
      assertEquals(f.door.producerSessions("a", absent, budget), Nil)
      share(f.store, "b", "a")
      assertEquals(f.door.producerSessions("a", producer, budget), shared)
      val extra = SessionScopePolicy.resolutionRows - shared.size
      f.lookupBackground("b", Fixtures.snapshot().source.copy(producerSessionId = producer), extra)
      assertEquals(intercept[DomainError](f.door.producerSessions("a", producer, budget)).code, "invalid")
      val own = ingest("a", None)
      assertEquals(f.door.producerSessions("a", producer, budget), List(own))
      f.store.purge(own.id)
      assertEquals(intercept[DomainError](f.door.producerSessions("a", producer, budget)).code, "invalid")
      assertEquals(intercept[DomainError](f.door.producerSessions("a", "\u0000", budget)).code, "invalid")
    }
  }
}
