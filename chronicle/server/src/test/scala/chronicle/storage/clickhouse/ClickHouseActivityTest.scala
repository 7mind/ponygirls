package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.time.{Clock, Instant, ZoneOffset}
import java.util.UUID
import ponygirls.clickhouse.{SnapshotTable, Wire, WireAnswer, WireRequest}
import scala.concurrent.duration.*

/** Rows of an owner as an ingest of every revision and a start leave them, written without content: what a case of
  * Activity at a size plants, and what ActivityMeasurement measures over. */
private[clickhouse] object ActivityPlanting {
  /** `sources` sources of `owner`, each with `revisions` revisions and a job of `profile` for every one of them: the
    * head's Queued, the older ones' ended superseded. In units of about `perUnit` jobs. Returns the jobs' ids. */
  def plant(storage: ClickHouseStorage, owner: String, profile: String, sources: Int, revisions: Int, perUnit: Int): Vector[UUID] = {
    withSources(storage, owner, profile, sources, revisions, perUnit).flatMap(_._2)
  }
  def withSources(storage: ClickHouseStorage, owner: String, profile: String, sources: Int, revisions: Int, perUnit: Int): Vector[(UUID, Vector[UUID])] = {
    val base = Fixtures.snapshot()
    val planted = Vector.newBuilder[(UUID, Vector[UUID])]
    (0 until sources).grouped(math.max(1, perUnit / revisions)).foreach(group => storage.writing { view =>
      group.foreach { number =>
        val (source, epoch) = (UUID.randomUUID(), UUID.randomUUID())
        val jobs = (1 to revisions).map { revision =>
          val request = base.copy(source = SourceIdentity(s"collector-${number % 7}/host", "native", SourceFormat.Pi, source.toString, None),
            metadata = base.metadata.copy(title = f"session $number%06d revision $revision"), messages = Nil, files = Nil)
          view.put(RevRow.row(StoredRevision(source, revision, UUID.randomUUID(), epoch, 0, 0, 0, 0L, 0L, Nil, "0" * 64, None, None, RevRow.described(request), chronicle.Wire.parse(EpochWriter.envelope(request)))))
          val (job, head) = (UUID.randomUUID(), revision == revisions)
          JobRows.put(view, StoredJob(job, source, owner, revision, profile, if (head) JobState.Queued else JobState.Failed, if (head) 1L else 2L, UUID.randomUUID(), 0, None,
            if (head) None else Some(Jobs.supersededRevision), None, 0, None, 0L, 0L, if (head) Some(JobWait.fromMillis(view.stamp)) else None, if (head) Some(false) else None, 0))
          job
        }.toVector
        planted += source -> jobs
        view.put(SrcRow.row(StoredSource(source, owner, s"planted-$source", revisions, epoch, None, false)))
        view.put(SrcByRow.row(HeadDescription(owner, source, revisions, 0, None, "")))
      }
    })
    planted.result()
  }
}

/** The Activity index on the ClickHouse storage (slice A4a of the design; `ClickHouseActivity`): what the contracts
  * cannot arrange on this store. A read whose rows are more than one statement answers; what Activity shows of a job
  * and the job's change in one unit; a read's one state while an ingest lands; what the reads cost. What every store
  * has of Activity is ActivityContract's and ActivityClaimOrderContract's, whose ClickHouse legs run the cases this
  * storage has the parts for. */
final class ClickHouseActivityTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ActivityReadWire.{Collectors as SelectedCollectors, Directory, Hints as SelectedHints, Jobs as SelectedJobs, Published, Queue as QueueCounts}
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  private val catalog = IndexProfileCatalog.current(config)
  private val user = UserInfo("a", "a", List(Scope.Read))
  private def activity(storage: ClickHouseStorage, clock: Clock = Clock.systemUTC()): ClickHouseActivity = new ClickHouseActivity(storage, catalog, ActivityClaimOrderView.of(config), clock)
  private def jobs(limit: Int, cursor: Option[String] = None, sort: ActivityJobSort = ActivityJobSort.JobId): ActivityJobsQuery = ActivityJobsQuery(None, ActivityJobScope.All, "", sort, SortDirection.Asc, cursor, limit)
  private val collectors = ActivityQuery("", ActivityCollectorSort.CollectorId, SortDirection.Asc, None, 100)
  private def measured(fixture: ClickHouseFixture, limits: StorageLimits): (ClickHouseStorage, ActivityReadWire) = {
    var wire: ActivityReadWire = null
    val storage = fixture.storage(fixture.over(inner => { wire = new ActivityReadWire(inner); wire }), config, limits)
    storage.start(declared(), _ => ())
    storage -> wire
  }
  private def statements(wire: ActivityReadWire)(read: => Any): List[ActivityReadWire.Sent] = { val before = wire.sent.size; read; wire.sent.drop(before) }
  /** The engine's statement after each statement of the storage's own: the recorded floor against the unit's head. */
  private val floor = ClickHouseFixture.Floor
  private def tried[A](body: => A): Either[StorageFailureClass, A] = try Right(body) catch { case error: Throwable if StorageFailure.classOf(error).nonEmpty => Left(StorageFailure.classOf(error).get) }

  test("a page of 100 jobs keeps exact totals and keysets across all 300 jobs without returning archive rows for the unselected jobs") { ClickHouseFixture { fixture =>
    val limits = fixture.limits.copy(answerBytes = 120000)
    assert(limits.rowBytes > 15000 && limits.rowBytes <= 20000, s"a page's bytes: ${limits.rowBytes}")
    val (storage, wire) = measured(fixture, limits)
    val planted = ActivityPlanting.plant(storage, "a", config.profile, 150, 2, 100)
    val index = activity(storage)
    var first: ActivityJobsResult = null
    val sent = statements(wire) { first = index.jobs("a", jobs(100)) }
    assertEquals((first.total, first.jobs.size, first.jobs.map(_.job.id), first.nextCursor.nonEmpty), (300L, 100, planted.sortBy(_.toString).take(100).toList, true))
    val selected = sent.filter(_.name == SelectedJobs)
    assertEquals(selected.map(_.answers), List(101L), "one key for each result and its lookahead, no envelopes")
    assert(selected.forall(_.answered <= 3 * limits.rowBytes), s"the key selection: ${selected.map(_.answered)}")
    assertEquals(sent.map(_.name).filterNot(name => name == "several reads" || name.startsWith("key of ch.") && name != "key of ch.profile"),
      List("opening read", "key of ch.profile", Directory, floor, "range of ch.collector", SelectedJobs, floor, "opening read"))
    // An engine that answers 600 KiB at the most: the 256 revisions' rows of one statement measure more than a sixth
    // of that, so they are read one by one, and no statement of the read is beyond what the engine answers.
    val (small, bounds) = fixture.configured(_.copy(maxAnswerBytes = 600L * 1024))
    assert(bounds.rowBytes < 256L * 512, s"a sixth of the small engine's answer: ${bounds.rowBytes}")
    assertEquals(activity(fixture.storage(small, config, bounds)).jobs("a", jobs(100)).copy(observedAt = ""), first.copy(observedAt = ""), "the same page over the engine that answers little")
    // Every page of the list by its cursor: each job once.
    var (seen, cursor, count) = (first.jobs.map(_.job.id), first.nextCursor, 1)
    while (cursor.nonEmpty) { val page = index.jobs("a", jobs(100, cursor)); seen ++= page.jobs.map(_.job.id); cursor = page.nextCursor; count += 1; assert(count <= 4) }
    assertEquals((seen, count), (planted.sortBy(_.toString).toList, 3))
    val counts = index.summary(user, collectors).collectors.map(collector => collector.collectorId -> (collector.current.total + collector.historical.total, collector.current.queued, collector.historical.failed))
    assertEquals(counts.map(_._1), (0 until 7).map(number => s"collector-$number/host").toList)
    assertEquals(counts.map(_._2).reduce((one, other) => (one._1 + other._1, one._2 + other._2, one._3 + other._3)), (300L, 150L, 150L))
    // By title, the fold of each job's own revision's: the last page ends with the last session's head.
    val titled = index.jobs("a", ActivityJobsQuery(None, ActivityJobScope.Current, "", ActivityJobSort.Title, SortDirection.Desc, None, 3))
    assertEquals((titled.total, titled.jobs.map(_.session.metadata.title)), (150L, List(149, 148, 147).map(number => f"session $number%06d revision 2")))
  }}

  test("what Activity shows of a job is the job's row under its owner, written in the unit that changes the job: a claim whose unit is refused leaves what Activity showed, the claim that takes the job shows it Running under its lease, and a failure's record shows its code and stage; the block of each holds the job's row and its row under its owner") { ClickHouseFixture { fixture =>
    val gate = new UnitGate
    val storage = fixture.storage(fixture.engine(), config, fixture.limits, gate)
    storage.start(declared(), _ => ())
    val other = started(fixture)
    val base = Fixtures.snapshot()
    val receipt = storage.ingest("a", base.copy(messages = base.messages.map(_.copy(timestamp = Some("2026-01-02T03:04:05Z")))))
    val index = activity(storage)
    def shown: (JobState, Int, Option[String], Boolean, Option[String], Option[IndexingFailureStage]) = {
      val listed = index.jobs("a", jobs(10)).jobs
      assertEquals(listed.map(_.job.id), List(receipt.jobId))
      // The latest time of the job's revision is its messages' where they have one, before its description's.
      assertEquals((listed.head.lastTimestamp, listed.head.session.metadata.title, listed.head.session.revision), (Some("2026-01-02T03:04:05Z"), base.metadata.title, 1))
      (listed.head.job.state, listed.head.job.attempts, listed.head.leaseExpiresAt, listed.head.leaseActive, listed.head.job.error, listed.head.job.failureStage)
    }
    val queued = (JobState.Queued, 0, Option.empty[String], false, Option.empty[String], Option.empty[IndexingFailureStage])
    assertEquals(shown, queued)
    // The claim's unit is overtaken by another engine's block after its opening read: nothing of it exists.
    gate.inside = name => if (name == Units.Claim) { gate.inside = _ => (); other.ingest("b", Fixtures.snapshot()); () }
    val profiles = catalog.knownProfiles
    assertEquals(tried(storage.claim(profiles, ClaimScope.Owner("a"), 300)), Left(StorageFailureClass.ConflictWithWriter))
    assertEquals(shown, queued)
    val blocks = slots(fixture)
    val claim = storage.claim(profiles, ClaimScope.Owner("a"), 300).get
    val running = shown
    assertEquals((running._1, running._2, running._4, running._3.nonEmpty), (JobState.Running, 1, true, true))
    def kinds(slot: Long): Set[String] = fixture.db.rows(s"SELECT kind FROM control WHERE seq = $slot AND kind != 'commit'").map(_.text("kind")).toSet
    assertEquals(slots(fixture), blocks + 1)
    assert(Set("ch.job", "ch.jobby").subsetOf(kinds(slots(fixture))), s"the claim's block: ${kinds(slots(fixture))}")
    // A Running attempt of another indexing epoch than its owner's is listed parked, as a status page shows it.
    store(storage).plant(receipt.jobId)(_.copy(indexingEpoch = 1L))
    assertEquals(shown, queued)
    store(storage).plant(receipt.jobId)(_.copy(indexingEpoch = 0L))
    assertEquals(shown, running)
    storage.fail(claim, "model-timeout", IndexingStage.Embedding)
    assertEquals(shown, (JobState.Queued, 1, None, false, Some("model-timeout"), Some(IndexingFailureStage.Embedding)))
    assert(Set("ch.job", "ch.jobby").subsetOf(kinds(slots(fixture))))
  }}

  test("an Activity read answers of the one state of its unit while a revision of another source lands between its statements: the list and its total are of the state the read began in; the next read has the new job") { ClickHouseFixture { fixture =>
    val other = started(fixture)
    @volatile var meanwhile: () => Unit = () => ()
    val engine = fixture.over(inner => new Wire {
      def send(request: WireRequest): WireAnswer = { if (ActivityReadWire.named(request) == SelectedJobs) { val work = meanwhile; meanwhile = () => (); work() }; inner.send(request) }
    })
    val storage = started(fixture, engine)
    val first = storage.ingest("a", Fixtures.snapshot())
    val index = activity(storage)
    var second = Option.empty[IngestReceipt]
    meanwhile = () => second = Some(other.ingest("a", Fixtures.snapshot()))
    val during = index.jobs("a", jobs(10))
    assert(second.nonEmpty, "the other engine's ingest landed inside the read")
    assertEquals((during.total, during.jobs.map(_.job.id)), (1L, List(first.jobId)))
    val after = index.jobs("a", jobs(10))
    assertEquals((after.total, after.jobs.map(_.job.id).toSet), (2L, Set(first.jobId, second.get.jobId)))
  }}

  test("the hints of an expression are read with the rows that Activity reads, each read one unit: the archive's of the reader's heads, the collectors' of its reports and of its heads, the jobs' of the job list in its scope and under its collector; a candidate's fold begins with the prefix's, and only an enabled user is answered") { ClickHouseFixture { fixture =>
    val (storage, wire) = measured(fixture, fixture.limits)
    val at = Instant.parse("2026-10-26T12:00:00Z")
    val clock = Clock.fixed(at, ZoneOffset.UTC)
    val hints = new ClickHouseExpressionHints(storage, activity(storage, clock), clock)
    def of(project: String, namespace: String): IngestRequest = { val request = Fixtures.snapshot(); request.copy(source = request.source.copy(collectorNamespace = namespace, producerSessionId = s"session of $project"), metadata = request.metadata.copy(project = Some(project))) }
    // a: a source of two revisions (the older one's job ended superseded) and a source of one; b: a source of its own.
    val first = of("Alpha", "host/one")
    storage.ingest("a", first)
    storage.ingest("a", again(first, 1).copy(metadata = first.metadata.copy(project = Some("alpine"))))
    storage.ingest("a", of("beta", "host/two"))
    storage.ingest("a", of("Zulu", "host/two"))
    storage.ingest("b", of("private", "host/b"))
    storage.fail(storage.claim(catalog.knownProfiles, ClaimScope.Owner("a"), 300).get, "model-timeout", IndexingStage.Embedding)
    val (archive, collectors) = (ExpressionHintTarget.Archive(), ExpressionHintTarget.ActivityCollectors())
    def jobs(scope: ActivityJobScope, collector: Option[String] = None): ExpressionHintTarget = ExpressionHintTarget.ActivityJobs(scope, collector)
    def values(reader: String, target: ExpressionHintTarget, field: HintField, prefix: String = ""): List[String] = { val read = hints.read(reader, target, Some(field), prefix, 20); assertEquals((read.observedAt, read.truncated), (at, false)); read.values }
    // The archive offers what the heads hold: not an older revision's project, not another owner's.
    assertEquals((values("a", archive, HintField.Project), values("a", archive, HintField.Project, "AL"), values("a", archive, HintField.User), values("b", archive, HintField.Project)), (List("alpine", "beta", "Zulu"), List("alpine"), List("a"), List("private")))
    // The job list offers every job's own revision's, in its scope and under its collector.
    assertEquals(values("a", jobs(ActivityJobScope.All), HintField.Project), List("Alpha", "alpine", "beta", "Zulu"))
    assertEquals((values("a", jobs(ActivityJobScope.Current), HintField.Project), values("a", jobs(ActivityJobScope.Historical), HintField.Project), values("a", jobs(ActivityJobScope.All, Some("host/two")), HintField.Project)),
      (List("alpine", "beta", "Zulu"), List("Alpha"), List("beta", "Zulu")))
    assertEquals((values("a", jobs(ActivityJobScope.Current), HintField.Reason), values("a", jobs(ActivityJobScope.Historical), HintField.Reason), values("a", jobs(ActivityJobScope.All), HintField.Reason, "MODEL")),
      (List("model-timeout"), List(Jobs.supersededRevision), List("model-timeout")))
    assertEquals((values("a", jobs(ActivityJobScope.All), HintField.Profile), values("a", jobs(ActivityJobScope.All), HintField.Collector)), (List(config.profile), List("host/one", "host/two")))
    // The collectors: the heads' namespaces until a report names a collector they are under; its time in microseconds.
    assertEquals(values("a", collectors, HintField.Collector), List("host/one", "host/two"))
    new ClickHouseCollectorProgress(storage).update("a", CollectorProgressUpdate("host", 1, UUID.randomUUID(), CollectorPhase.Uploading, at.toString, CollectorCounters(1, 1, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 7L), 100L, 90L, Some(10L), None), at.minusSeconds(60))
    assertEquals((values("a", collectors, HintField.Collector), values("a", collectors, HintField.After), values("a", jobs(ActivityJobScope.All, Some("host")), HintField.Project)), (List("host"), List("2026-10-26T11:59:00.000000Z"), List("Alpha", "alpine", "beta", "Zulu")))
    // Each read is one unit: the reader's row and the rows of its values in one state.
    def cost(what: String, expected: List[String])(read: => Any): Unit = {
      val sent = statements(wire)(read)
      val started = System.nanoTime(); read; val millis = (System.nanoTime() - started) / 1000000
      println(s"chronicle-clickhouse cost: $what: ${sent.size}: ${sent.map(_.name).mkString(", ")}; answered ${sent.map(_.answered).sum} bytes; $millis ms (one run; load ${java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')})")
      assertEquals(sent.map(_.name), expected, what)
    }
    cost("ExpressionHintStore.read, the archive's projects", List("opening read", "several reads", SelectedHints, floor))(values("a", archive, HintField.Project))
    cost("ExpressionHintStore.read, the job list's reasons", List("opening read", "several reads", Directory, floor, "range of ch.collector", SelectedHints, floor))(values("a", jobs(ActivityJobScope.All), HintField.Reason))
    cost("ExpressionHintStore.read, no field", List("opening read", "key of ch.user"))(assertEquals(hints.read("a", archive, None, "", 20), HintValues(at, Nil, false)))
    // A value too long to be offered is left out, and the read tells that it left one out.
    val long = of("gamma", "host/two")
    storage.ingest("a", long.copy(metadata = long.metadata.copy(gitBranch = Some("b" * 600))))
    assertEquals(hints.read("a", archive, Some(HintField.Branch), "", 20), HintValues(at, List("main"), true))
    assertEquals(hints.read("a", archive, Some(HintField.Branch), "m", 20), HintValues(at, List("main"), false))
    // Only an enabled user is answered, whatever is asked.
    store(storage).disable("b")
    List[() => Any](() => hints.read("b", archive, Some(HintField.Project), "", 20), () => hints.read("b", archive, None, "", 20), () => hints.read("b", collectors, Some(HintField.Collector), "", 20),
      () => hints.read("nobody", jobs(ActivityJobScope.All), Some(HintField.Reason), "", 20)).foreach(read => assertEquals(intercept[DomainError](read()).code, "unauthorized"))
  }}

  test("Activity metadata hints survive an unrelated indexing change; indexed Activity and archive tags do not") { ClickHouseFixture { fixture =>
    import ponygirls.auth.{IndexingChoice, IndexingService}
    val writer = started(fixture)
    @volatile var changeAt = Option.empty[String]
    var enabled = true
    val engine = fixture.over(inner => new Wire {
      def send(request: WireRequest): WireAnswer = {
        if (changeAt.contains(ActivityReadWire.named(request))) {
          changeAt = None
          enabled = !enabled
          writer.accounts.write(_.accounts.indexing(IndexingService.Chronicle, config.indexingPolicy).setChoice("b",
            if (enabled) IndexingChoice.Enable else IndexingChoice.Disable))
        }
        inner.send(request)
      }
    })
    val storage = fixture.storage(engine, config)
    val clock = Clock.systemUTC()
    val index = activity(storage, clock)
    val hints = new ClickHouseExpressionHints(storage, index, clock)
    writer.ingest("a", Fixtures.snapshot())
    val collectorHints = ExpressionHintTarget.ActivityCollectors()
    val jobHints = ExpressionHintTarget.ActivityJobs(ActivityJobScope.All, None)
    def hint(target: ExpressionHintTarget, field: HintField) = hints.read("a", target, Some(field), "", 20).values
    val collectorIds = hint(collectorHints, HintField.Collector)
    assert(collectorIds.nonEmpty)
    changeAt = Some(SelectedHints)
    assertEquals(hint(collectorHints, HintField.Collector), collectorIds)
    changeAt = Some(SelectedHints)
    assertEquals(hint(jobHints, HintField.Profile), List(config.profile))
    changeAt = Some(SelectedJobs)
    assertEquals(intercept[DomainError](index.jobs("a", jobs(10))).code, "unavailable")
    changeAt = Some(Published)
    assertEquals(intercept[DomainError](hint(ExpressionHintTarget.Archive(), HintField.Tag)).code, "unavailable")
    assertEquals(changeAt, None)
  }}

  test("time bounds apply to hint-owned SQL, while runtime-owned reads and ordinary Activity retain the engine deadline and failure class") { ClickHouseFixture { fixture =>
    val (storage, wire) = measured(fixture, fixture.limits)
    val clock = Clock.fixed(Instant.parse("2026-10-26T12:00:00Z"), ZoneOffset.UTC)
    val index = activity(storage, clock)
    val hints = new ClickHouseExpressionHints(storage, index, clock)
    (0 until 2).foreach(_ => storage.ingest("a", Fixtures.snapshot()))
    val engineBound = BigDecimal(20)
    val steps = List(Directory, SelectedHints)
    val archive: () => Any = () => hints.read("a", ExpressionHintTarget.Archive(), Some(HintField.Project), "", 20)
    val listed: () => Any = () => hints.read("a", ExpressionHintTarget.ActivityJobs(ActivityJobScope.All, None), Some(HintField.Reason), "", 20)
    val reported: () => Any = () => hints.read("a", ExpressionHintTarget.ActivityCollectors(), Some(HintField.Collector), "", 20)
    val list: () => Any = () => index.jobs("a", jobs(10))
    List(archive, listed, reported).foreach { read =>
      val sent = statements(wire)(read())
      assert(sent.exists(_.name == SelectedHints))
      assert(sent.filter(s => steps.contains(s.name)).forall(s => s.bound > 0 && s.bound <= 5 && s.bound < engineBound))
      assert(sent.filterNot(s => steps.contains(s.name)).forall(_.bound == engineBound))
      wire.ending = Some(SelectedHints)
      assertEquals((tried(read()), wire.ending), (Left(StorageFailureClass.DeadlineExceeded), None))
    }
    val ordinary = statements(wire)(list())
    assert(ordinary.exists(_.name == SelectedJobs) && ordinary.forall(_.bound == engineBound))
    wire.ending = Some(SelectedJobs)
    assertEquals((tried(list()), wire.ending), (Left(StorageFailureClass.Unavailable), None))
  }}

  test("the claim-order reads answer for an owner whose target is a profile that the store has registered and this deployment does not execute: over a storage of a rotated configuration on the same database, which no start of its own prepared, the owner's jobs read ProfileNotRun without a rank and the queue counts them, and the job list and the summary are refused `unavailable`; a target whose profile no start registered is `unavailable` to every read") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val planted = Set(storage.ingest("a", Fixtures.snapshot()).jobId, storage.ingest("a", Fixtures.snapshot()).jobId)
    val rotated = config.copy(annotation = config.annotation.copy(revision = "synthetic-rotation"))
    val executed = IndexProfileCatalog.current(rotated)
    assert(!executed.knownProfiles(config.profile))
    // Another deployment on the same store: it executes the rotated catalog's profile, not the owners' target.
    val index = new ClickHouseActivity(fixture.storage(fixture.engine(), rotated, fixture.limits), executed, ActivityClaimOrderView.of(rotated), Clock.systemUTC())
    val listed = index.claimOrderJobs("a", ActivityClaimOrderJobsQuery(jobs(50), None))
    assertEquals(listed.page.jobs.map(_.job.id).toSet, planted)
    assertEquals(listed.jobs.map(job => (job.waiting, job.ahead)), List.fill(2)((Option[ActivityJobWaiting](ActivityJobWaiting.ProfileNotRun()), Option.empty[Long])))
    val queue = index.claimOrderSummary(user).queue
    assertEquals((queue.fresh.queued, queue.fresh.claimable, queue.awaitingLarge), (2L, 0L, 0L))
    assertEquals(intercept[DomainError](index.jobs("a", jobs(50))).code, "unavailable", "the job list of a deployment that does not execute the owner's target")
    assertEquals(intercept[DomainError](index.summary(user, collectors)).code, "unavailable")
    // The deployment whose start registered the profile reads all four.
    val own = activity(storage)
    assertEquals((own.jobs("a", jobs(50)).total, own.summary(user, collectors).current.total, own.claimOrderSummary(user).queue.fresh.claimable), (2L, 2L, 2L))
    // A target whose profile no start registered: unavailable to every read, of either deployment.
    storage.writing(_.put(TargetRow.row("b" -> OwnerTarget("a-profile-no-start-registered", 1L))))
    val other = UserInfo("b", "b", List(Scope.Read))
    List(own, index).foreach { of =>
      List[() => Any](() => of.claimOrderSummary(other), () => of.claimOrderJobs("b", ActivityClaimOrderJobsQuery(jobs(50), None)), () => of.jobs("b", jobs(50)), () => of.summary(other, collectors))
        .foreach(read => assertEquals(intercept[DomainError](read()).code, "unavailable"))
    }
  }}

  test("the ranks of the claim-order reads are counted in the order in which this store's claim asks the owners, the bytes of their ids: of two owners whose ids order one way by UTF-16 code units and the other way by UTF-8 bytes, under today's order with one lane, successive real claims take the jobs in the order of their ranks, and an owner's `largeAhead` is the place of its sized job among those claims") { ClickHouseFixture { fixture =>
    // U+1F600 is two UTF-16 units of which the first is D83D, below U+FF21's one unit; its UTF-8 bytes begin F0, above U+FF21's EF.
    val (astral, wide) = ("\uD83D\uDE00 owner", "\uFF21 owner")
    assert(astral < wide && Claims.textOrder.lt(wide, astral), "the two ids order differently by UTF-16 code units and by UTF-8 bytes")
    val declaring = config.copy(users = config.users ++ List(astral -> "astral", wide -> "wide").map((id, login) => config.users.head.copy(id = id, login = login)))
    val storage = started(fixture, fixture.engine(), declaring)
    val planted = List("b" -> 1, astral -> 3, wide -> 3).flatMap((owner, count) => List.fill(count)(owner -> storage.ingest(owner, Fixtures.snapshot()).jobId))
    // One job of each of the two owners is sized: it awaits the large-job permit, which every claim of a single lane has.
    val sized = List(astral, wide).map(owner => owner -> planted.filter(_._1 == owner).last._2).toMap
    sized.values.foreach(job => store(storage).plant(job)(_.copy(total = Some(150))))
    val index = new ClickHouseActivity(storage, catalog, ActivityClaimOrderView(ClaimOrderMode.SourceId, 1), Clock.systemUTC())
    val advertised = List("b", astral, wide).flatMap(owner => index.claimOrderJobs(owner, ActivityClaimOrderJobsQuery(jobs(50), None)).jobs.flatMap(job => job.ahead.map(job.jobId -> _))).sortBy(_._2)
    val large = sized.map((owner, _) => owner -> index.claimOrderSummary(UserInfo(owner, owner, List(Scope.Read))).queue.largeAhead)
    assertEquals(advertised.map(_._2), (0L until 7L).toList, "every candidate has a rank, 0 to 6 without gaps across the owners")
    val profiles = catalog.knownProfiles
    val claimed = advertised.map(_ => storage.claim(profiles, ClaimScope.AllOwners, 300, LargeJobs.Admitted).map(_.jobId))
    assertEquals(storage.claim(profiles, ClaimScope.AllOwners, 300, LargeJobs.Admitted), None, "no candidate was left unranked")
    // The claims asked the owners by the bytes of their ids: b, then the owner whose id begins with U+FF21, then the other.
    assertEquals(claimed.flatten.map(job => planted.find(_._2 == job).get._1), List("b") ++ List.fill(3)(wide) ++ List.fill(3)(astral), "the owners in the order of the real claims")
    assertEquals(claimed, advertised.map(rank => Option(rank._1)), "successive real claims take the jobs in the order of their ranks")
    assertEquals(large, sized.map((owner, job) => owner -> Option(claimed.indexOf(Some(job)).toLong)), "an owner's largeAhead is the place of its sized job among the claims")
    // The suites' own reading of this store's queue (the fixture's snapshot, over which ClickHouseClaimRuleTest asks the
    // rule what a claim will do) has the owners as the store's claim asks them.
    assertEquals(store(storage).queue.pairs(profiles, ClaimScope.AllOwners), storage.reading(Claims.pairs(_, profiles, ClaimScope.AllOwners, storage.indexingPolicy)), "the owners of the fixture's snapshot, in the claim's order")
  }}

  test("Activity transfers compact counts and at most one page of keys; claims read admitted directories and project only the viewer's ranks") { ClickHouseFixture { fixture =>
    val (storage, wire) = measured(fixture, fixture.limits)
    (0 until 5).foreach(_ => storage.ingest("a", Fixtures.snapshot())); (0 until 3).foreach(_ => storage.ingest("b", Fixtures.snapshot()))
    new ClickHouseCollectorProgress(storage).update("a", CollectorProgressUpdate("collector", 1, UUID.randomUUID(), CollectorPhase.Uploading, Instant.now().toString, CollectorCounters(1, 1, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 7L), 100L, 90L, Some(10L), None), Instant.now())
    val index = activity(storage)
    val viewer = List("opening read", "several reads", "key of ch.profile")
    val reports = List(Directory, floor, "range of ch.collector")
    def cost(expected: List[String])(read: => Any): Unit = assertEquals(statements(wire)(read).map(line => QueueGuardTrace.name(line.name)), expected)
    cost(viewer ++ reports ++ List(SelectedJobs, floor, "several reads", "opening read"))(assertEquals(index.jobs("a", jobs(50)).total, 5L))
    cost(viewer ++ reports ++ List(SelectedCollectors, floor, "opening read"))(assertEquals(index.summary(user, collectors).collectors.map(_.current.total).sum, 5L))
    cost(viewer ++ List(Directory, floor) ++ QueueGuardTrace.WithHeads ++ List(QueueCounts, floor, "opening read"))(assertEquals(index.claimOrderSummary(user).queue.fresh.claimable, 5L))
    cost(viewer ++ reports ++ QueueGuardTrace.WithHeads ++ List(SelectedJobs, floor, "several reads", "opening read"))(assertEquals(index.claimOrderJobs("a", ActivityClaimOrderJobsQuery(jobs(50), None)).jobs.size, 5))
  }}

  test("a directory at its data-byte threshold serves the whole claim read and one byte over refuses before selection") { ClickHouseFixture { fixture =>
    val (writer, _) = measured(fixture, fixture.limits)
    val planted = ActivityPlanting.plant(writer, "a", config.profile, 3, 1, 3)
    val extra = StoredUser("large-directory-user", "directory", enabled = true, admin = false, credential = "q" * 2048)
    writer.writing { view => view.put(UserRow.row(extra)); view.put(TargetRow.row(extra.id -> OwnerTarget(config.profile, 1L))) }
    import ChronicleKinds.{Collector, Target, User}
    val charged = writer.reading { view =>
      val rows = view.getAll(Nil, Vector(User.page()(None, 10), Target.page()(None, 10), OwnerAccess.preferenceRows(None), Collector.page("a")(None, 10))).ranges
      rows.flatten.iterator.map(Measure.of).sum
    }
    val limits = fixture.limits.copy(answerBytes = 6L * (charged + 1L) + Measure.HeaderBytes)
    var wire: ActivityReadWire = null
    val read = fixture.storage(fixture.over(inner => { wire = new ActivityReadWire(inner); wire }), config, limits)
    val listed = activity(read)
    val q = ActivityClaimOrderJobsQuery(jobs(3), None)
    def ids = listed.claimOrderJobs("a", q).jobs.map(_.jobId).toSet
    assertEquals(ids, planted.toSet) // below by one byte
    writer.writing(_.put(UserRow.row(extra.copy(credential = extra.credential + "q"))))
    assertEquals(ids, planted.toSet) // exactly at the budget
    writer.writing(_.put(UserRow.row(extra.copy(credential = extra.credential + "qq"))))
    val sent = statements(wire)(assertEquals(intercept[DomainError](ids).code, "read-budget"))
    assertEquals(sent.map(_.name).takeRight(2), List(Directory, floor))
    assert(!sent.exists(_.name == SelectedJobs))
  }}

  test("ordinary and claim-order pages keep exact totals and ranks while returning only one bounded selection over thousands of archive rows") { ClickHouseFixture { fixture =>
    val (storage, wire) = measured(fixture, fixture.limits)
    val bySource = ActivityPlanting.withSources(storage, "a", config.profile, 2400, 2, 300)
    val planted = bySource.flatMap(_._2)
    // Owner a precedes b; with one lane, every queued head is ranked by its source's UUID, not its job id.
    val inClaimOrder = bySource.sortBy(_._1.toString).map(_._2.last)
    val ranksByJob = inClaimOrder.zipWithIndex.toMap
    ActivityPlanting.plant(storage, "b", config.profile, 10, 2, 100)
    val index = new ClickHouseActivity(storage, catalog, ActivityClaimOrderView(ClaimOrderMode.SourceId, 1), Clock.systemUTC())
    def checkCost(expectedKeys: Int)(run: => Any): Unit = {
      val all = statements(wire)(run)
      val selected = all.filter(_.name == SelectedJobs)
      assertEquals(selected.map(_.answers), List(11L))
      assert(selected.forall(s => s.examined > planted.size && s.examined < 150000L), selected.toString)

      val batches = (0 until expectedKeys).grouped(SnapshotTable.MaxPrefixes).map(_.size.toLong).toList
      val steps = if (batches.isEmpty) Nil else QueueGuardTrace.Census :: batches.map(_ => QueueGuardTrace.Heads)
      val expected = steps.flatMap(name => List(name, floor))
      val (before, fromGuard) = all.splitAt(all.indexOf(selected.head) - expected.size)
      val (guard, page) = fromGuard.splitAt(expected.size)
      assertEquals(guard.map(line => QueueGuardTrace.name(line.name)), expected)
      val rows = if (batches.isEmpty) Nil else (expectedKeys.toLong :: batches).flatMap(n => List(n, 1L))
      assertEquals(guard.map(_.answers), rows)
      // Compact JSON replies: owner and UUID in the census, full key and revision in probes, one keep flag per floor.
      val preflightBytes = expectedKeys * (96L + 80L) + steps.size * 64L
      assert(guard.map(_.answered).sum <= preflightBytes, s"oversized queue preflight: $guard")

      val sent = before ++ page
      assert(!sent.exists(QueueGuardTrace.isPreflight), s"extra queue preflight outside the expected trace: $sent")
      assert(sent.size <= 12 && sent.map(_.answered).sum < 32L * 1024L)
    }
    checkCost(0) {
      val page = index.jobs("a", jobs(10))
      assertEquals((page.total, page.jobs.map(_.job.id)), (planted.size.toLong, planted.sortBy(_.toString).take(10).toList))
    }
    checkCost(bySource.size + 10) {
      val page = index.claimOrderJobs("a", ActivityClaimOrderJobsQuery(jobs(10).copy(scope = ActivityJobScope.Current), None))
      val expected = inClaimOrder.sortBy(_.toString).take(10).toList
      assertEquals(page.page.total, inClaimOrder.size.toLong)
      assertEquals(page.page.jobs.map(_.job.id), expected)
      assertEquals(page.jobs.map(job => job.jobId -> job.ahead), expected.map(job => job -> Some(ranksByJob(job).toLong)))
    }
  }}

  test("another owner's completed archive leaves claim-order answers and exact queue-head probes unchanged") { ClickHouseFixture { fixture =>
    import ChronicleKinds.SrcBy
    var wire: ActivityReadWire = null
    @volatile var observe: WireRequest => Unit = _ => ()
    val engine = fixture.over { inner =>
      wire = new ActivityReadWire(new Wire {
        def send(request: WireRequest): WireAnswer = { observe(request); inner.send(request) }
      })
      wire
    }
    val storage = started(fixture, engine)
    val receipt = storage.ingest("a", Fixtures.snapshot())
    val beforeClock = Clock.fixed(Instant.now(), ZoneOffset.UTC)
    val index = new ClickHouseActivity(storage, catalog, ActivityClaimOrderView(ClaimOrderMode.SourceId, 1), beforeClock)
    def measure[A](phase: String, kind: String)(read: => A): A = {
      val (before, at) = (wire.sent.size, load)
      val heads = Vector.newBuilder[String]
      val other = Vector.newBuilder[String]
      observe = request => {
        val prefixes = QueueGuardTrace.sourcePrefixes(request)
        if (QueueGuardTrace.heads(request)) heads ++= prefixes else other ++= prefixes
        ()
      }
      val (answer, elapsed) = try timed(read) finally { observe = _ => () }
      val sent = wire.sent.drop(before)
      val preflight = sent.filter(QueueGuardTrace.isPreflight)
      assertEquals(preflight.map(_.answers), List(1L, 1L))
      assertEquals(heads.result(), Vector(SrcBy.key("a", receipt.sessionId)))
      assert(other.result().forall(_ == SrcBy.prefix("a")), "only the ordinary owner-scoped projections may still read SrcBy")
      val product = sent.find(_.name == kind).get
      assert(preflight.forall(line => line.examined > 0L && line.readBytes > 0L), preflight.toString)
      println(s"chronicle-clickhouse completed-history isolation: $phase $kind: $elapsed ms at load $at–$load; " +
        s"census and exact head probe $preflight; business projection $product")
      answer
    }
    def answers(phase: String): (ActivityClaimOrderSummaryResult, ActivityClaimOrderJobsResult) = {
      val summary = measure(phase, QueueCounts)(index.claimOrderSummary(user))
      val page = measure(phase, SelectedJobs)(index.claimOrderJobs("a", ActivityClaimOrderJobsQuery(jobs(10), None)))
      assertEquals(summary.queue.fresh.claimable, 1L)
      assertEquals(page.page.jobs.map(_.job.id), List(receipt.jobId))
      assertEquals(page.jobs.map(job => job.jobId -> job.ahead), List(receipt.jobId -> Some(0L)))
      summary -> page
    }
    val before = answers("no extra heads")
    val base = Fixtures.snapshot()
    def addCompleted(from: Int, through: Int): Unit = (from to through).grouped(300).foreach { batch => storage.writing { view => batch.foreach { n =>
      val source = new UUID(6L, n.toLong)
      val job = new UUID(7L, n.toLong)
      val request = base.copy(source = base.source.copy(producerSessionId = source.toString), messages = Nil, files = Nil)
      view.put(RevRow.row(StoredRevision(source, 1, new UUID(8L, n.toLong), source, 0, 0, 0, 0L, 0L, Nil,
        "0" * 64, None, None, RevRow.described(request), chronicle.Wire.parse(EpochWriter.envelope(request)))))
      view.put(SrcRow.row(StoredSource(source, "b", source.toString, 1, source, None, false)))
      view.put(SrcByRow.row(HeadDescription("b", source, 1, 0, None, "")))
      // Install an already-completed job: no queue row or obsolete queue version is planted.
      JobRows.rows(StoredJob(job, source, "b", 1, config.profile, JobState.Complete, 1L, job,
        1, None, None, None, 0, None, 0L, 0L, None, None, 0)).foreach(view.put)
    }}}
    val counts = List(12000, 24000)
    addCompleted(1, counts.head)
    val middle = answers(s"${counts.head} extra heads")
    addCompleted(counts.head + 1, counts.last)
    val after = answers(s"${counts.last} extra heads")
    assertEquals(middle, before)
    assertEquals(after, before)
  }}
}

/** An Activity page over an owner of many jobs, measured: run by hand on the suites' owned server,
  * `chronicleServer/Test/runMain chronicle.storage.clickhouse.ActivityMeasurement 1000 10000 100000` under
  * `nix/tests/with-owned-clickhouse.py`. For each number of jobs (ten revisions a source, a job a revision): a store
  * of its own, the rows planted ([[ActivityPlanting]]), then each read once, with its statements, the bytes the
  * server answered, the time and the host's load. No case of a lane: it holds nothing and takes minutes. */
object ActivityMeasurement {
  def main(arguments: Array[String]): Unit = arguments.toList.map(_.toInt).foreach(size => ClickHouseFixture { fixture =>
    val config = Fixtures.config()
    val catalog = IndexProfileCatalog.current(config)
    var wire: ActivityReadWire = null
    val storage = fixture.storage(fixture.over(inner => { wire = new ActivityReadWire(inner); wire }), config, fixture.limits)
    storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    def load: String = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    val planting = System.nanoTime()
    ActivityPlanting.plant(storage, "a", config.profile, size / 10, 10, 2000)
    println(s"chronicle-clickhouse activity: $size jobs of ${size / 10} sources planted in ${(System.nanoTime() - planting) / 1000000} ms; load $load")
    val index = new ClickHouseActivity(storage, catalog, ActivityClaimOrderView.of(config), Clock.systemUTC())
    val user = UserInfo("a", "a", List(Scope.Read))
    def measured(what: String)(read: => Any): Unit = {
      val (before, at, started) = (wire.sent.size, load, System.nanoTime())
      val outcome = try { read; "answered" } catch { case error: Throwable => StorageFailure.classOf(error).fold(error.toString.take(160))(failed => s"failed $failed") }
      val millis = (System.nanoTime() - started) / 1000000
      val sent = wire.sent.drop(before)
      println(s"chronicle-clickhouse activity: $size jobs: $what: $outcome in $millis ms; ${sent.size} statements (${sent.groupBy(_.name).map((name, of) => s"${of.size} $name").mkString(", ")}), " +
        s"${sent.map(_.answered).sum} bytes answered, the largest answer ${sent.map(_.answered).maxOption.getOrElse(0L)}; load $at")
    }
    val page = ActivityJobsQuery(None, ActivityJobScope.All, "", ActivityJobSort.JobId, SortDirection.Asc, None, 50)
    measured("jobs, a page of 50 by job id")(index.jobs("a", page))
    measured("jobs, a page of 50 by job id, again")(index.jobs("a", page))
    measured("jobs, the current ones by title")(index.jobs("a", page.copy(scope = ActivityJobScope.Current, sort = ActivityJobSort.Title)))
    measured("summary")(index.summary(user, ActivityQuery("", ActivityCollectorSort.CollectorId, SortDirection.Asc, None, 50)))
    measured("claimOrderSummary")(index.claimOrderSummary(user))
  })
}
