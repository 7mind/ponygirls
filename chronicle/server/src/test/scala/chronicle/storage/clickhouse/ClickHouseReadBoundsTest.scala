package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.time.{Clock, Instant, ZoneOffset}
import java.util.UUID
import ponygirls.clickhouse.{Wire, WireAnswer, WireRequest}
import scala.jdk.CollectionConverters.*

/** An owned-server measurement, not a lane case. Rows are installed by the store's writers; no pieces are needed. */
object ActivityReadBoundsMeasurement {
  private val Sources = 24000
  private val PageSize = 50
  private val PerUnit = 250
  private val CollectorsPerOwner = 151
  private val now = Instant.parse("2026-12-12T12:00:00Z")
  private def uuid(n: Long): UUID = new UUID(0L, n)
  private def jobId(n: Int, r: Int): UUID = uuid(4L * n + r)
  private def collector(index: Int): String = f"collector-$index%04d/host"
  private def revisions(n: Int): Int = if (n % 100 == 0) 3 else if (n % 4 == 0) 2 else 1
  private def load: String = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')

  private final class Meter(inner: Wire) extends Wire {
    private val wire = new CostedWire(inner)
    private val server = new java.util.concurrent.CopyOnWriteArrayList[(String, Long, Long)]
    private val directory = new java.util.concurrent.CopyOnWriteArrayList[String]
    @volatile var active = false
    def send(request: WireRequest): WireAnswer = if (!active) inner.send(request) else {
      val answer = wire.send(request)
      if (answer.status >= 400) println(s"activity-bounds statement refused: ${new String(answer.body, java.nio.charset.StandardCharsets.UTF_8).take(1000)}")
      val values = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
      def counter(key: String): Long = values.flatMap(_.get[String](key).toOption).flatMap(_.toLongOption).getOrElse(0L)
      // JSONEachRow may omit result_rows in the HTTP summary; physical newlines delimit its framed rows.
      val name = ActivityReadWire.named(request)
      server.add((name, counter("read_bytes"), answer.body.count(_ == '\n').toLong))
      if (name == ActivityReadWire.Directory && answer.status == 200)
        directory.add(new String(answer.body, java.nio.charset.StandardCharsets.UTF_8).trim)
      answer
    }
    def measure[A](name: String)(read: => A): Unit = {
      wire.sent.clear(); wire.took.clear(); server.clear(); directory.clear()
      val at = load
      val started = System.nanoTime()
      active = true
      val outcome = try { read; "answered" } catch { case scala.util.control.NonFatal(error) => s"failed ${StorageFailure.classOf(error)} ${error.toString.take(180)}" }
      active = false
      val millis = (System.nanoTime() - started) / 1000000L
      val spent = wire.sent.asScala.toVector
      val bytesRows = server.asScala.toVector
      println(s"activity-bounds: $name $outcome; ${spent.size} statements, ${spent.map(_._2).sum} rows ${bytesRows.map(_._2).sum} bytes examined, ${bytesRows.map(_._3).sum} rows ${spent.map(_._3).sum} bytes returned; $millis ms; load $at")
      if (!directory.isEmpty) println(s"  directory: ${directory.asScala.mkString(", ")}")
      bytesRows.zipWithIndex.filter(_._1._1 == ActivityReadWire.Published).foreach { case ((_, bytes, returned), index) =>
        println(s"  generated tags only: 1 statement, ${spent(index)._2} rows $bytes bytes examined, $returned rows ${spent(index)._3} bytes returned; ${wire.took.get(index)} ms")
      }
      if (outcome != "answered") println(s"  statements: ${spent.groupBy(_._1).view.mapValues(_.size).toMap}")
    }
  }

  def main(args: Array[String]): Unit = ClickHouseFixture { fixture =>
    val config = Fixtures.config()
    val catalog = IndexProfileCatalog.current(config)
    var meter: Meter = null
    val storage = fixture.storage(fixture.over(inner => { meter = new Meter(inner); meter }), config, fixture.limits)
    storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    val totalSources = args.headOption.fold(Sources)(_.toInt)
    val ownerSources = totalSources - 100
    val start = System.nanoTime()
    val base = Fixtures.snapshot()
    val heldJobs = Vector.newBuilder[(UUID, Int)]
    (1 to totalSources).grouped(PerUnit).foreach { batch => storage.writing { view =>
      batch.foreach { n =>
        val owner = if (n <= ownerSources) "a" else "b"
        val id = uuid(n)
        val epoch = uuid(100000L + n)
        val head = revisions(n)
        val generation = uuid(200000L + n)
        val publish = n % 5 == 0
        (1 to head).foreach { r =>
          val waiting = r == head && n % 3 != 0
          val jid = jobId(n, r)
          val request = base.copy(source = SourceIdentity(collector(n % CollectorsPerOwner), "native", SourceFormat.Pi, id.toString, None),
            metadata = base.metadata.copy(title = f"session $n%06d revision $r", project = Some(if (n == ownerSources) "zz-tail" else s"group-${n % 31}"),
              gitBranch = Some(if (n % 100 == 0) "b" * 600 else "main"), tags = List(s"meta-${n % 73}")), messages = Nil, files = Nil)
          val desc = RevRow.described(request)
          view.put(RevRow.row(StoredRevision(id, r, uuid(300000L + 4L * n + r), epoch, 0, 0, 0, 0L, 0L, Nil, "0" * 64, None, None, desc, chronicle.Wire.parse(EpochWriter.envelope(request)))))
          JobRows.put(view, StoredJob(jid, id, owner, r, config.profile, if (waiting) JobState.Queued else if (r != head) JobState.Failed else JobState.Complete,
            1L, uuid(500000L + 4L * n + r), 0, None, Option.when(r != head)(Jobs.supersededRevision), None, 0, None, 0L, 0L,
            Option.when(waiting)(JobWait.fromMicros(ClickHouseJobTimes.micros(now.minusSeconds(n % 97)))), Option.when(waiting)(n % 11 == 0), 0))
          if (owner == "a") heldJobs += jid -> r
          if (r == head && publish) {
            view.put(PubRow.row(PublishedScope(owner, id, generation, r, generation, 0, config.profile, current = true, retired = false,
              desc, SearchPolicy.microsecond(now.toString), request.metadata.project, request.metadata.gitBranch, Vector.empty)))
            view.put(PubTagRow.row(PubTagRow.of(owner, id, List.tabulate(n % 13 + 1)(t => s"made-$n-$t"), request.metadata.tags)))
          }
        }
        view.put(SrcRow.row(StoredSource(id, owner, s"planted-$id", head, epoch, Option.when(publish)(PublishedGeneration(generation, head, generation, 0)), tombstone = false)))
        view.put(SrcByRow.row(HeadDescription(owner, id, head, 0, None, "")))
      }
    }}
    val all = heldJobs.result()
    val report = CollectorProgressUpdate("collector-0000", 1, uuid(620000L), CollectorPhase.Uploading, now.toString,
      CollectorCounters(1, 1, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 7L), 100L, 90L, Some(10L), None)
    new ClickHouseCollectorProgress(storage).update("a", report, now)
    val clock = Clock.fixed(now, ZoneOffset.UTC)
    val index = new ClickHouseActivity(storage, catalog, ActivityClaimOrderView.of(config), clock)
    val hints = new ClickHouseExpressionHints(storage, index, clock)
    val user = UserInfo("a", "a", List(Scope.Read))
    val jobs = ActivityJobsQuery(None, ActivityJobScope.All, "", ActivityJobSort.JobId, SortDirection.Asc, None, PageSize)
    val collectors = ActivityQuery("", ActivityCollectorSort.CollectorId, SortDirection.Asc, None, PageSize)
    println(s"activity-bounds planted: ${totalSources} sources (${all.size} jobs of a), $CollectorsPerOwner inferred collectors, planted in ${(System.nanoTime() - start) / 1000000L} ms, load $load")
    val jobOrder = ActivityOrder("", ActivityPositionKind.Uuid, false)
    val collectorOrder = ActivityOrder("", ActivityPositionKind.Text, false)
    val last = (all.size - 1) / PageSize * PageSize
    for ((label, offset) <- List("first" -> 0, "middle" -> ((all.size / PageSize / 2) * PageSize), "last" -> last)) {
      def cursor(claim: Option[Option[ActivityClaimOrderSort]]): Option[String] = Option.when(offset > 0) {
        val (id, r) = all(offset - 1)
        ActivityCursor.encodeJob(jobs, "a", jobOrder, claim, ActivityPosition(Some(id.toString), id.toString), r)
      }
      meter.measure(s"jobs $label")(index.jobs("a", jobs.copy(cursor = cursor(None))))
      meter.measure(s"claim jobs $label")(index.claimOrderJobs("a", ActivityClaimOrderJobsQuery(jobs.copy(cursor = cursor(Some(None))), None)))
    }
    val names = (0 until CollectorsPerOwner).map(n => if (n == 0) report.collectorId else collector(n))
    for ((label, offset) <- List("first" -> 0, "middle" -> 50, "last" -> 150)) {
      val cursor = Option.when(offset > 0)(ActivityCursor.encodeCollector(collectors, "a", collectorOrder, ActivityPosition(Some(names(offset - 1)), names(offset - 1))))
      meter.measure(s"summary $label")(index.summary(user, collectors.copy(cursor = cursor)))
    }
    meter.measure("claim summary initial directory")(index.claimOrderSummary(user))
    for ((lower, upper) <- List(0 -> 64, 64 -> 512, 512 -> 2048, 2048 -> 3068, 3068 -> 3069, 3069 -> 3070)) {
      (lower until upper).grouped(PerUnit).foreach(batch => storage.writing { view => batch.foreach { i =>
        val owner = s"directory-$i"
        view.put(UserRow.row(StoredUser(owner, owner, enabled = true, admin = false, credential = "")))
        view.put(TargetRow.row(owner -> OwnerTarget(config.profile, 1L)))
      }})
      meter.measure(s"claim summary with $upper additional accounts and targets")(index.claimOrderSummary(user))
    }
    val archive = ExpressionHintTarget.Archive()
    val hintsJobs = ExpressionHintTarget.ActivityJobs(ActivityJobScope.All, None)
    val hintsCollectors = ExpressionHintTarget.ActivityCollectors()
    for ((name, target, field, prefix) <- List(
      ("archive fixed", archive, None, ""),
      ("archive project common", archive, Some(HintField.Project), "group-"),
      ("archive project absent", archive, Some(HintField.Project), "absent"),
      ("archive project last", archive, Some(HintField.Project), "zz-tail"),
      ("archive oversized branch", archive, Some(HintField.Branch), "b"),
      ("archive generated tags", archive, Some(HintField.Tag), "made-"),
      ("archive dates", archive, Some(HintField.After), "2026-"),
      ("job hints", hintsJobs, Some(HintField.Reason), ""),
      ("job hints last", hintsJobs, Some(HintField.Project), "zz-tail"),
      ("job date hints", hintsJobs, Some(HintField.After), "2026-"),
      ("collector hints", hintsCollectors, Some(HintField.Collector), ""),
      ("collector report times", hintsCollectors, Some(HintField.After), ""))) {
      meter.measure(name)(hints.read("a", target, field, prefix, 20))
    }
  }
}

final class ClickHouseReadBoundsTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ActivityReadWire.{Directory, Hints as Values, Published}
  import scala.concurrent.duration.*
  override val munitTimeout = ClickHouseAdapter.LegBound
  private val at = Instant.parse("2026-12-12T12:00:00Z")
  private val clock = Clock.fixed(at, ZoneOffset.UTC)
  private val catalog = IndexProfileCatalog.current(config)
  private val archive = ExpressionHintTarget.Archive()
  private val jobs = ExpressionHintTarget.ActivityJobs(ActivityJobScope.All, None)
  private val collectors = ExpressionHintTarget.ActivityCollectors()
  private def reading(fixture: ClickHouseFixture, monotonic: () => Long): (ClickHouseStorage, ClickHouseExpressionHints, ActivityReadWire) = {
    var wire: ActivityReadWire = null
    val storage = fixture.storage(fixture.over(inner => { wire = new ActivityReadWire(inner); wire }), config, fixture.limits)
    storage.start(declared(), _ => ())
    val index = new ClickHouseActivity(storage, catalog, ActivityClaimOrderView.of(config), clock)
    (storage, new ClickHouseExpressionHints(storage, index, clock, monotonic), wire)
  }

  test("no-hit and last-hit hints transfer only candidate values and omission evidence, not the revision envelopes that were considered") { ClickHouseFixture { fixture =>
    val (storage, hints, wire) = reading(fixture, () => System.nanoTime())
    val base = Fixtures.snapshot()
    val count = 1400
    val oversize = "λ" * 400
    (1 to count).grouped(175).foreach { batch => storage.writing { view => batch.foreach { n =>
      val source = new UUID(0L, n.toLong)
      val epoch = new UUID(1L, n.toLong)
      val padding = "z" * 8192
      val extended = if (n == count) base.metadata.copy(title = padding, workdir = Some(padding), model = Some(padding), gitCommit = Some(padding), gitRemote = Some(padding)) else base.metadata
      val req = base.copy(source = SourceIdentity(if (n < count) "host/first" else "host/last", "native", SourceFormat.Pi, source.toString, None),
        metadata = extended.copy(project = Some(if (n < count - 1) "ordinary" else if (n == count - 1) "late-one" else "late-two"),
          gitBranch = Some(if (n == count) oversize else "main"), tags = if (n == count) List.fill(32)("z" * 128) else Nil), files = Nil, messages = Nil)
      view.put(RevRow.row(StoredRevision(source, 1, new UUID(2L,n.toLong), epoch, 0, 0, 0, 0L, 0L, Nil,
        "0" * 64, None, None, RevRow.described(req), chronicle.Wire.parse(EpochWriter.envelope(req)))))
      view.put(SrcRow.row(StoredSource(source, "a", source.toString, 1, epoch, None, false)))
      view.put(SrcByRow.row(HeadDescription("a", source, 1, 0, None, "")))
      JobRows.put(view, StoredJob(new UUID(3L,n.toLong), source, "a", 1, config.profile, JobState.Queued, 1L, new UUID(4L,n.toLong),
        0, None, None, None, 0, None, 0L, 0L, Some(JobWait.fromMicros(ClickHouseJobTimes.micros(at))), Some(false), 0))
    }}}
    def probe(target: ExpressionHintTarget, field: HintField, prefix: String, expected: List[String], truncated: Boolean): Unit = {
      val before = wire.sent.size
      assertEquals(hints.read("a", target, Some(field), prefix, 20), HintValues(at, expected, truncated))
      val sent = wire.sent.drop(before)
      val projection = sent.filter(_.name == Values)
      assertEquals(projection.map(_.answers), List(expected.size.toLong + (if (truncated) 1L else 0L)))
      assert(projection.forall(s => s.examined >= count && s.examined < 70000L), s"$target/$field/$prefix: $projection")
      assert(sent.size <= 7 && sent.map(_.answered).sum < 4096L)
    }
    probe(archive, HintField.Project, "absent", Nil, false)
    probe(archive, HintField.Project, "late-", List("late-one", "late-two"), false)
    probe(archive, HintField.Project, "late-two", List("late-two"), false)
    probe(archive, HintField.Branch, "λ", Nil, true)
    probe(jobs, HintField.Project, "late-two", List("late-two"), false)
    probe(collectors, HintField.Collector, "host/last", List("host/last"), false)
  }}

  test("tag and head hints use one authority snapshot while sharing and a head change; subsequent calls recheck authorization") { ClickHouseFixture { fixture =>
    val (storage, hints, wire) = reading(fixture, () => System.nanoTime())
    val writer = started(fixture)
    val s = store(writer)
    val request0 = Fixtures.snapshot()
    val request = request0.copy(metadata = request0.metadata.copy(tags = List("shared-old")))
    val source = storage.ingest("b", request).sessionId
    s.storePublication(writer.claim(catalog.knownProfiles, ClaimScope.Owner("b"), 300).get,
      List(IndexedChunk(Chunk(UUID.randomUUID(), source, "shared body", "summary", List("shared-made"), Nil, 0.0), List(1.0, 0.0, 0.0))))
    ClickHouseAccountHooks.sharing(writer, "b", "a", enabled = true)
    var moved = false
    wire.after = name => if (name == Published && !moved) {
      moved = true
      ClickHouseAccountHooks.sharing(writer, "b", "a", enabled = false)
      writer.ingest("b", again(request, 1).copy(metadata = request.metadata.copy(tags = List("shared-new"))))
    }
    assertEquals(hints.read("a", archive, Some(HintField.Tag), "shared-", 20).values, List("shared-made", "shared-old"))
    assert(moved)
    assertEquals(hints.read("a", archive, Some(HintField.Tag), "shared-", 20).values, Nil)
    assertEquals(hints.read("b", archive, Some(HintField.Tag), "shared-", 20).values, List("shared-made", "shared-new"))
  }}

  test("a longer statement allowance does not buy a hint more than five seconds") { ClickHouseFixture { fixture =>
    val elapsed = new java.util.concurrent.atomic.AtomicLong(0L)
    val (insertion, _, _) = reading(fixture, () => elapsed.get())
    insertion.ingest("a", Fixtures.snapshot())
    var wire: ActivityReadWire = null
    val read = fixture.storage(fixture.over(inner => { wire = new ActivityReadWire(inner); wire }), config,
      fixture.limits.copy(admittedStatement = 10.seconds))
    val index = new ClickHouseActivity(read, catalog, ActivityClaimOrderView.of(config), clock)
    val hints = new ClickHouseExpressionHints(read, index, clock, () => elapsed.get())
    wire.after = name => if (name == "several reads") elapsed.set(6.seconds.toNanos)
    val before = wire.sent.size
    assertEquals(intercept[StorageFailure](hints.read("a", archive, Some(HintField.Project), "", 20)).failureClass, StorageFailureClass.DeadlineExceeded)
    assertEquals(wire.sent.drop(before).map(_.name), List("opening read", "several reads"))

    var shortWire: ActivityReadWire = null
    val shortRead = fixture.storage(fixture.over(inner => { shortWire = new ActivityReadWire(inner); shortWire }), config,
      fixture.limits.copy(admittedStatement = 2.seconds))
    val shortIndex = new ClickHouseActivity(shortRead, catalog, ActivityClaimOrderView.of(config), clock)
    val shortHints = new ClickHouseExpressionHints(shortRead, shortIndex, clock, () => elapsed.get())
    elapsed.set(0L)
    shortWire.after = name => if (name == "several reads") elapsed.set(1.seconds.toNanos)
    assert(shortHints.read("a", archive, Some(HintField.Project), "", 20).values.nonEmpty)
    assertEquals(shortWire.sent.filter(_.name == Values).map(_.bound), List(BigDecimal(2)))
  }}

  test("directory and value statements consume one budget; an expired preflight never starts report or value fetch") { ClickHouseFixture { fixture =>
    val elapsed = new java.util.concurrent.atomic.AtomicLong(0L)
    val (storage, hints, wire) = reading(fixture, () => elapsed.get())
    storage.ingest("a", Fixtures.snapshot())
    wire.after = name => name match {
      case "opening read" => elapsed.set(1.seconds.toNanos)
      case Directory => elapsed.set(3.seconds.toNanos)
      case Values => elapsed.set(5.seconds.toNanos - 1L)
      case _ => ()
    }
    val before = wire.sent.size
    assert(hints.read("a", collectors, Some(HintField.Collector), "", 20).values.nonEmpty)
    assertEquals(wire.sent.drop(before).filter(statement => Set(Directory, Values)(statement.name)).map(_.bound), List(BigDecimal(4), BigDecimal(2)))
    elapsed.set(0L)
    wire.after = name => if (name == Directory) elapsed.set(5.seconds.toNanos)
    val start = wire.sent.size
    val refusal = intercept[StorageFailure](hints.read("a", collectors, Some(HintField.Collector), "", 20))
    assertEquals(refusal.failureClass, StorageFailureClass.DeadlineExceeded)
    assertEquals(wire.sent.drop(start).map(_.name), List("opening read", "several reads", Directory, ClickHouseFixture.Floor))
  }}

  test("date hints keep the normalized Java Instant spelling of revision timestamps, including extended years and offsets") { ClickHouseFixture { fixture =>
    val (storage, hints, _) = reading(fixture, () => System.nanoTime())
    val trials = List("2026-12-12t10:31:29.000001-01:30", "2026-12-11T24:00:00Z", "2016-12-31T23:59:60Z", "-0001-01-02T00:01:00Z", "+10000-01-01T04:30:00+05:00")
    val fallback = "2025-01-02T00:00:00Z"
    val base = Fixtures.snapshot()
    trials.zipWithIndex.foreach { (raw, i) =>
      val request = base.copy(source = base.source.copy(producerSessionId = s"dates-$i"),
        metadata = base.metadata.copy(endedAt = Some(raw), startedAt = Some(fallback)))
      storage.ingest("a", request)
    }
    val expected = trials.map(raw => scala.util.Try(Instant.parse(raw)).toOption.map(_.toString).getOrElse(fallback)).distinct.sorted
    List(archive, jobs).foreach(target => assertEquals(hints.read("a", target, Some(HintField.After), "", 20).values, expected))
  }}

  test("offsets can move an extended local year into the range of Java Instant") { ClickHouseFixture { fixture =>
    val (storage, hints, _) = reading(fixture, () => System.nanoTime())
    val base = Fixtures.snapshot()
    val raw = "+1000000001-01-01T00:00:00+01:00"
    val expected = Instant.parse(raw).toString
    def plant(id: String, end: String): UUID = storage.ingest("a", base.copy(source = base.source.copy(producerSessionId = id),
      metadata = base.metadata.copy(startedAt = None, endedAt = Some(end)))).jobId
    val boundary = plant("normalized-boundary", raw)
    val ordinary = plant("earlier", at.toString)
    val index = new ClickHouseActivity(storage, catalog, ActivityClaimOrderView.of(config), clock)
    val query = ActivityJobsQuery(None, ActivityJobScope.All, "", ActivityJobSort.LastTimestamp, SortDirection.Desc, None, 10)
    assertEquals(index.jobs("a", query).jobs.map(row => row.job.id -> row.lastTimestamp), List(boundary -> Some(expected), ordinary -> Some(at.toString)))
    assertEquals(index.jobs("a", query.copy(expression = s"after:$expected")).jobs.map(_.job.id), List(boundary))
    List(archive, jobs).foreach(target => assertEquals(hints.read("a", target, Some(HintField.After), "+1000000000", 20).values, List(expected)))
  }}
}
