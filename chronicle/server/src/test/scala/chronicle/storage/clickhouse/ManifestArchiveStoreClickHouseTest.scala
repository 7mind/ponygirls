package chronicle.storage.clickhouse

import chronicle.*
import java.lang.management.ManagementFactory
import java.util.UUID
import scala.concurrent.duration.*
import ManifestArchiveClickHouseMeasurement.{publish, query, request}

final class ManifestArchiveStoreClickHouseTest extends ManifestArchiveStoreContract {
  private val RestrictionCase = "distinct per-window restrictions are replayable complete ids, including present-empty and more than a thousand"
  @volatile private var restrictionProbe = false
  // Q600, coordinator ruling C: 652.899 s at one-minute load 65.94 -> 65.65, 48,636 native statements.
  // Ingest dominated: lexical-marker point reads 10,070 / 152.565 s; multi-key reads 3,107 / 91.983 s;
  // staged fragment inserts 2,006 / 74.642 s (summed wire times). Keep the real 1,001-ID replay.
  private val RestrictionBound = 1965.seconds
  override def munitTimeout: Duration = if (restrictionProbe) RestrictionBound else ClickHouseAdapter.LegBound
  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("the ClickHouse restriction measurement allowance", test =>
      test.withBody(() => {
        restrictionProbe = test.name == RestrictionCase
        test.body()
      }))
  private val os = ManagementFactory.getOperatingSystemMXBean
  private var beforeLoad = 0d
  override def beforeEach(context: munit.BeforeEach): Unit = {
    super.beforeEach(context)
    restrictionProbe = context.test.name == RestrictionCase
    beforeLoad = os.getSystemLoadAverage
  }
  override def afterEach(context: munit.AfterEach): Unit = try {
    println(f"ClickHouse Archive '${context.test.name}': load $beforeLoad%.2f -> ${os.getSystemLoadAverage}%.2f (1 min)")
  } finally {
    restrictionProbe = false
    super.afterEach(context)
  }

  protected def withFixture(config: Config)(work: ManifestArchiveStoreContract.Fixture => Unit): Unit =
    ManifestArchiveClickHouseFixture(config) { f =>
      work(f)
      if (restrictionProbe) {
        // The large contract case just ingested 1,000 normal heads for a and one rare head for a.
        // They all carry PublicationFixtures' producer id. No separate set of fake head rows.
        val producer = Fixtures.snapshot().source.producerSessionId
        assertEquals(f.door.producerSessions("c", producer, ReadBudget.unrestricted).map(_.owner), List("c"))
        assertEquals(intercept[DomainError](f.door.producerSessions("a", producer, ReadBudget.unrestricted)).code, "invalid")
      }
    }

  private def share(store: ContractStore, owner: String, reader: String): () => Unit = {
    val group = UUID.randomUUID()
    val invite = UUID.randomUUID()
    store.mutations.mutate(owner) { unit => unit.created(group, "Readers"); unit.invited(invite, group, reader) }
    store.mutations.mutate(reader)(_.accepted(invite, group))
    () => store.mutations.mutate(owner)(_.removed(group, reader))
  }

  test("revoking a real sharing edge during caller admission delivers the snapshot card and witness, but not on the next read") {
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
      val delivered = f.door.planSearch("b", q, caller).execute("b", Nil)
      assert(charged)
      assertEquals(delivered, visible)
      val fetched = f.fetchedPieces
      val next = f.door.planSearch("b", q, ReadBudget.unrestricted).execute("b", Nil)
      assertEquals(next.page.total, 0L)
      assertEquals(next.page.rows, Nil)
      assertEquals(next.evidence, Nil)
      assertEquals(f.fetchedPieces, fetched)
    }
  }

  test("producer lookup returns readable unpublished heads in UUID order and shadows shared matches") {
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
      val own = ingest("a", None)
      assertEquals(f.door.producerSessions("a", producer, budget), List(own))
      f.store.purge(own.id)
      assertEquals(f.door.producerSessions("a", producer, budget), shared)
      assertEquals(intercept[DomainError](f.door.producerSessions("a", "\u0000", budget)).code, "invalid")
    }
  }
}
