package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.time.{Clock, Instant}
import java.util.UUID

trait ClickHouseActivityHooks { self: ClickHouseStore =>
  def activity(view: ActivityClaimOrderView, clock: Clock): ActivityIndex = new ClickHouseActivity(storage, catalog, view, clock)
  def activityOf(executed: IndexProfileCatalog)(run: ((ActivityClaimOrderView, Clock) => ActivityIndex) => Unit): Unit = {
    val other = deployment(executed)
    run((view, clock) => new ClickHouseActivity(other, executed, view, clock))
  }
}

trait ClickHouseActivitySeed { self: StoreAdapter =>
  /** Activity over a store that holds what `seed` plants: its heads, each a source with a row for every revision up
    * to its head (a tombstoned one is not listed under its owner, as a purge leaves it), its jobs as their rows keep
    * them, its collectors' reports; the users of the configuration, the seed's disabled ones disabled. The index
    * observes at the seed's instant. */
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = ClickHouseFixture { fixture =>
    val config = Fixtures.config()
    val catalog = IndexProfileCatalog.current(config)
    val storage = fixture.storage(fixture.engine(), config, fixture.limits)
    storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    seed.disabled.foreach(user => storage.writing(Users.enable(_, user, false)))
    storage.writing { view =>
      seed.heads.foreach { head =>
        val epoch = UUID.randomUUID()
        (1 to head.revision).foreach { revision =>
          val request = Fixtures.snapshot().copy(source = ActivityTestData.source(head, revision), metadata = ActivityTestData.metadata(head, revision), completion = Completion.Quiescent, redacted = false,
            messages = Nil, files = Nil)
          view.put(RevRow.row(StoredRevision(head.id, revision, UUID.randomUUID(), epoch, 0, 0, 0, 0L, 0L, Nil, "0" * 64, None, None, RevRow.described(request), chronicle.Wire.parse(EpochWriter.envelope(request)))))
        }
        view.put(SrcRow.row(StoredSource(head.id, head.owner, s"seed-${head.id}", head.revision, epoch, None, head.tombstone)))
        if (!head.tombstone) view.put(SrcByRow.row(HeadDescription(head.owner, head.id, head.revision, 0, ActivityTestData.activity(head, head.revision).map(_.toString), "")))
      }
    }
    seed.jobs.grouped(200).foreach(jobs => storage.writing { view =>
      jobs.foreach(job => seed.heads.find(_.id == job.info.sessionId).foreach { head =>
        JobRows.put(view, StoredJob(job.info.id, job.info.sessionId, head.owner, job.info.revision, job.profile, job.info.state, 1L, UUID.randomUUID(), job.info.attempts, job.lease.map(ClickHouseJobTimes.micros),
          job.info.error, job.info.failureStage.map(_.toString), job.info.completedWindows, job.info.totalWindows, 0L, 0L, None, None, 0))
      })
    })
    storage.writing(view => seed.reports.foreach(report => view.put(CollectorRow.row(StoredReport(report.owner, report.value, report.received)))))
    run(new ClickHouseActivity(storage, catalog, ActivityClaimOrderView.of(config), Clock.fixed(seed.observedAt, java.time.ZoneOffset.UTC)))
  }
}

/** Counts actual work in a Chronicle Activity read on the owned server, with optional pauses at the transport
  * boundary to interleave a second writer or advance a controlled monotonic clock. */
private[clickhouse] object ActivityReadWire {
  val Jobs = "statement: Activity jobs"
  val Collectors = "statement: Activity collectors"
  val Queue = "statement: Activity queue"
  val Directory = "statement: Activity directory preflight"
  val Hints = "statement: expression hint candidates"
  val Published = "statement: published tags"
  def named(request: ponygirls.clickhouse.WireRequest): String = {
    val text = ClickHouseFixture.text(request)
    if (text.contains("/* Activity job selection */")) Jobs
    else if (text.contains("/* Activity collector selection */")) Collectors
    else if (text.contains("/* Activity queue counts */")) Queue
    else if (text.contains("AS `activity directory preflight`")) Directory
    else if (text.contains("/* Expression hint candidates */")) Hints
    else if (text.contains("AS `published tags`")) Published
    else ClickHouseFixture.named(request)
  }
  final case class Sent(name: String, answers: Long, answered: Long, examined: Long, readBytes: Long, bound: BigDecimal, millis: Long)
}
private[clickhouse] final class ActivityReadWire(inner: ponygirls.clickhouse.Wire) extends ponygirls.clickhouse.Wire {
  import ActivityReadWire.*
  import ponygirls.clickhouse.{WireAnswer, WireRequest}
  import java.nio.charset.StandardCharsets.UTF_8
  import scala.jdk.CollectionConverters.*
  private val record = new java.util.concurrent.ConcurrentLinkedQueue[Sent]
  @volatile var ending: Option[String] = None
  @volatile var after: String => Unit = _ => ()
  def sent: List[Sent] = record.iterator.asScala.toList
  def send(request: WireRequest): WireAnswer = {
    val name = named(request)
    val started = System.nanoTime()
    val answer = if (ending.contains(name)) {
      ending = None
      WireAnswer(500, Some("159"), None, request.query.toMap.get("query_id"), "Code: 159. DB::Exception: Timeout exceeded. (TIMEOUT_EXCEEDED)".getBytes(UTF_8))
    } else inner.send(request)
    val stats = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
    def number(key: String): Long = stats.flatMap(_.get[String](key).toOption).flatMap(_.toLongOption).getOrElse(0L)
    record.add(Sent(name, answer.body.count(_ == '\n').toLong, answer.body.length.toLong, number("read_rows"), number("read_bytes"),
      request.query.toMap.get("max_execution_time").fold(BigDecimal(0))(BigDecimal(_)), (System.nanoTime() - started) / 1000000L))
    after(name)
    answer
  }
}
