package chronicle.storage.clickhouse

import chronicle.{ClaimScope, DomainError, Fixtures, Jobs}
import chronicle.api.JobState
import ponygirls.clickhouse.{SnapshotQuery, SnapshotTable}
import scala.concurrent.duration.*

final class ClickHouseLiveSourcesTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  import ChronicleKinds.{JobQ, SrcBy}

  test("the queue admits only the exact owner and source, including escaped and empty owners, in the writer overlay") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val escaped = "owner/%2F\\\t"
    val first = ClaimPopulation.job(1, 1, escaped, config.profile, 0L)
    val second = ClaimPopulation.job(2, 2, "", config.profile, 0L)
    val foreign = ClaimPopulation.job(3, 1, "owner%2F/%", config.profile, 0L)
    val query = SnapshotQuery("SELECT key FROM jobs ORDER BY key", List(SnapshotTable("jobs", JobQ.name, "")), Nil)
    val at = load
    val (_, elapsed) = timed {
      storage.writing { view =>
        List(first, second, foreign).foreach(job => view.put(JobRows.queue(job)))
        List(first, second).foreach(job => view.put(SrcByRow.row(HeadDescription(job.owner, job.source, 1, 0, None, ""))))
        assertEquals(view.select(query)(_.text("key")), Vector(JobQ.key(first.id), JobQ.key(second.id)))
        view.delete(SrcBy.name, SrcBy.key(first.owner, first.source))
        assertEquals(view.select(query)(_.text("key")), Vector(JobQ.key(second.id)))
      }
      assertEquals(storage.reading(_.select(query)(_.text("key"))), Vector(JobQ.key(second.id)))
    }
    println(s"chronicle-clickhouse queue exact keys and overlay: $elapsed ms at load $at–$load")
  }}

  test("the measured queue census fits at 10,000 source keys and refuses one over before candidate selection or repair") { ClickHouseFixture { fixture =>
    var wire: ActivityReadWire = null
    val engine = fixture.over(inner => { wire = new ActivityReadWire(inner); wire })
    val storage = started(fixture, engine)
    val profiles = storage.knownProfiles
    val request = Fixtures.snapshot().copy(messages = Nil, files = Nil)
    val now = ClickHouseJobTimes.micros(store(storage).now)
    val size = 10000
    def job(n: Int): StoredJob = ClaimPopulation.job(n, n, "a", config.profile, now)
      .copy(until = Option.when(n < size)(now + 1.hour.toMicros))
    def claim() = storage.claim(profiles, ClaimScope.Owner("a"), 300)
    def measure[A](phase: String)(work: => A): (A, List[ActivityReadWire.Sent]) = {
      val (before, at) = (wire.sent.size, load)
      val (result, elapsed) = timed(work)
      val sent = wire.sent.drop(before)
      println(s"chronicle-clickhouse queue census $phase: $elapsed ms at load $at–$load; ${sent.size} statements, " +
        s"${sent.map(_.examined).sum} rows / ${sent.map(_.readBytes).sum} bytes examined; ${sent.map(_.answered).sum} bytes answered")
      result -> sent
    }
    ClaimPopulation.plant(storage, request, (1 to size).map(job).toVector)
    val (taken, _) = measure("fit")(claim())
    assertEquals(taken.map(_.jobId), Some(job(size).id))
    val spent = job(size + 1).copy(state = JobState.Running, attempts = Jobs.attemptLimit, until = Some(now - 1L))
    ClaimPopulation.plant(storage, request, Vector(spent))
    val before = slots(fixture)
    val (refusal, sent) = measure("one over")(intercept[DomainError](claim()))
    assertEquals(refusal.code, "read-budget")
    assert(!sent.exists(line => Set("statement: candidates", "statement: claim repairs", "block")(line.name)), sent.toString)
    assertEquals(slots(fixture), before)
    assertEquals(jobOf(storage, spent.id), spent)
  }}
}
