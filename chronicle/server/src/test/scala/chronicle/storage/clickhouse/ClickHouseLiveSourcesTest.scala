package chronicle.storage.clickhouse

import chronicle.{ClaimScope, DomainError, Fixtures, Jobs}
import chronicle.api.JobState
import ponygirls.clickhouse.{SnapshotQuery, SnapshotTable, Wire, WireAnswer, WireRequest}
import scala.concurrent.duration.*

private[clickhouse] object QueueGuardTrace {
  val Census = "statement: JobQ census"
  val Heads = "statement: JobQ heads"
  private val floor = ClickHouseFixture.Floor
  val Empty = List(Census, floor)
  val WithHeads = Empty ++ List(Heads, floor)

  def name(wireName: String): String =
    if (wireName.startsWith("statement: SELECT /* JobQ census */")) Census
    else if (wireName.startsWith("statement: SELECT /* JobQ heads */")) Heads
    else wireName
  def heads(request: WireRequest): Boolean = ClickHouseFixture.text(request).contains("/* JobQ heads */")
  def sourcePrefixes(request: WireRequest): List[String] = {
    val params = request.query.toMap
    params.iterator.collect { case (field, ChronicleKinds.SrcBy.name) if field.startsWith("param_snapshot_kind_") =>
      val index = field.stripPrefix("param_snapshot_kind_")
      val prefix = s"param_snapshot_prefix_$index"
      params.iterator.collect { case (field, value) if field == prefix || field.startsWith(prefix + "_") => value }
    }.flatten.toList
  }
  def isPreflight(line: ActivityReadWire.Sent): Boolean = Set(Census, Heads)(name(line.name))
  def business(lines: List[ActivityReadWire.Sent]): List[ActivityReadWire.Sent] = lines match {
    case first :: after :: rest if isPreflight(first) && after.name == floor => business(rest)
    case first :: rest => first :: business(rest)
    case Nil => Nil
  }
}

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
    val preflightTimes = Vector.newBuilder[Long]
    val engine = fixture.over { inner =>
      wire = new ActivityReadWire(new Wire {
        private var censusing = 0L
        def send(request: WireRequest): WireAnswer = {
          val name = QueueGuardTrace.name(ActivityReadWire.named(request))
          if (name == QueueGuardTrace.Census) censusing = System.nanoTime()
          if (name == "statement: candidates" && censusing != 0L) {
            preflightTimes += (System.nanoTime() - censusing) / 1000000L
            censusing = 0L
          }
          val answer = inner.send(request)
          if (answer.status != 200 && Set(QueueGuardTrace.Census, QueueGuardTrace.Heads)(name))
            println(s"chronicle-clickhouse queue preflight: $name refused with exception code ${answer.exceptionCode}; physical summary ${answer.summary}")
          answer
        }
      })
      wire
    }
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
      val guard = sent.filter(QueueGuardTrace.isPreflight)
      println(s"chronicle-clickhouse queue preflight $phase: ${guard.size} statements, ${guard.map(_.examined).sum} rows / ${guard.map(_.readBytes).sum} bytes examined; " +
        s"max per statement ${guard.map(_.examined).max} rows / ${guard.map(_.readBytes).max} bytes examined")
      result -> sent
    }
    ClaimPopulation.plant(storage, request, (1 to size).map(job).toVector)
    val (taken, fit) = measure("fit")(claim())
    assertEquals(taken.map(_.jobId), Some(job(size).id))
    println(s"chronicle-clickhouse queue census to candidate selection (reader, writer): ${preflightTimes.result().mkString(" / ")} ms")
    assertEquals(fit.filter(line => QueueGuardTrace.name(line.name) == QueueGuardTrace.Census).map(_.answers), List(size.toLong, size.toLong))
    assertEquals(fit.filter(line => QueueGuardTrace.name(line.name) == QueueGuardTrace.Heads).map(_.answers).sum, 2L * size)
    val spent = job(size + 1).copy(state = JobState.Running, attempts = Jobs.attemptLimit, until = Some(now - 1L))
    ClaimPopulation.plant(storage, request, Vector(spent))
    val before = slots(fixture)
    val (refusal, sent) = measure("one over")(intercept[DomainError](claim()))
    assertEquals(refusal.code, "read-budget")
    assertEquals(sent.map(line => QueueGuardTrace.name(line.name)), List("opening read", "several reads") ++ QueueGuardTrace.Empty)
    assertEquals(sent.filter(QueueGuardTrace.isPreflight).map(_.answers), List(1L))
    assertEquals(slots(fixture), before)
    assertEquals(jobOf(storage, spent.id), spent)
  }}
}
