package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import io.circe.Json
import io.circe.parser.parse
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, Fault, FaultProxy, ReadLimits, RecordingWire, Row, UnitLimits, Wire, WireAnswer, WireRequest, WriteView}
import scala.jdk.CollectionConverters.*

final class ClickHouseProfileSwitchTest extends munit.FunSuite {
  import ChronicleKinds.{CohortMember as _, *}
  import OwnerOperationChange.{Delete, Put}

  override val munitTimeout = ClickHouseAdapter.LegBound
  private val old = Fixtures.config()
  private val next = old.copy(annotation = old.annotation.copy(model = "another annotation model"))
  private val oldCatalog = IndexProfileCatalog.current(old)
  private val nextCatalog = IndexProfileCatalog.current(next)
  private val switch = new ClickHouseProfileSwitch(nextCatalog)
  private val back = new ClickHouseProfileSwitch(oldCatalog)
  private val owner = "a"
  private val foreign = "b"
  private val lease = 300

  private def start(storage: ClickHouseStorage, config: Config): Unit =
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
  private def seed(fixture: ClickHouseFixture, engine: ClickHouseEngine): ClickHouseStorage = {
    val initial = fixture.storage(engine, old)
    start(initial, old)
    start(fixture.storage(engine, next), next)
    initial
  }
  private def asked(preview: OwnerProfileSwitch.Preview): OwnerProfileSwitch.Apply =
    OwnerProfileSwitch.Apply(UUID.randomUUID(), preview.targetProfile, preview.selectionHash)
  private def request(store: ClickHouseStorage, handler: ClickHouseProfileSwitch, who: String): OwnerProfileSwitch.Apply =
    asked(store.reading(handler.plan(_, who)))
  private def target(store: ClickHouseStorage, who: String): OwnerTarget = store.reading(view => TargetRow.value(view.get(Target.name, Target.key(who)).get)._2)
  private def job(store: ClickHouseStorage, id: UUID): StoredJob = store.reading(view => JobRows.value(Job, view.get(Job.name, Job.key(id)).get.body))
  private def receipt(store: ClickHouseStorage, who: String, request: OwnerProfileSwitch.Apply): Option[StoredMutation] =
    store.reading(MutationRow.get(_, who, request.requestId))
  private def direct(store: ClickHouseStorage, handler: ClickHouseProfileSwitch, who: String, request: OwnerProfileSwitch.Apply): Unit =
    store.writing(handler.apply(_, who, request))
  private def absence(store: ClickHouseStorage, kind: Kind, key: String): Unit = assertEquals(store.reading(_.get(kind.name, key)), None)
  private def domain(expected: String)(work: => Any): Unit = assertEquals(intercept[DomainError](work).code, expected)
  private def refusal(expected: StorageFailureClass)(work: => Any): Unit =
    assertEquals(StorageFailure.classOf(intercept[RuntimeException](work)), Some(expected))
  private def head(store: ClickHouseStorage): Long = store.reading(_.head)

  private val fenceRow = Row(AccountFence.name, AccountFenceKey, "", Columns.empty)
  private def success(request: OwnerProfileSwitch.Apply): Result = Result.Mutation(MutationReceipt(request.requestId, OwnerProfileSwitch.operation, None))
  private def mutation(who: String, request: OwnerProfileSwitch.Apply): Row =
    MutationRow.row(who, request.requestId, StoredMutation(request.digest, success(request), None))
  private def companions(who: String, request: OwnerProfileSwitch.Apply): Iterator[OwnerOperationChange] =
    Iterator(Put(fenceRow), Put(mutation(who, request)))

  // Native seam caller, not the browser Auth implementation. Use the actual joined view, mutex and receipt codec.
  private def joined(store: ClickHouseStorage, handler: ClickHouseProfileSwitch, who: String, request: OwnerProfileSwitch.Apply)
      (afterWrites: WriteView => Unit): Receipted = store.writing { raw =>
    store.accountUnits.joining(raw) { (view, unit) =>
      unit.mutex(who)
      Check(unit.enabled(who), "unauthorized", "owner disabled")
      MutationRow.get(view, who, request.requestId) match {
        case Some(prior) =>
          OwnerMutations.bound(prior.digest, request.digest)
          Receipted(prior.result, true, prior.token)
        case None =>
          handler.applyWithCompanions(view, who, request, companions(who, request))
          view.required(view.put(mutation(who, request)))
          afterWrites(view)
          Receipted(success(request), false, None)
      }
    }
  }

  private def ended(before: StoredJob): StoredJob = before.copy(state = JobState.Failed, fence = before.fence + 1L,
    error = Some(OwnerProfileSwitch.superseded), until = None, failureStage = None, kept = false)
  private def finalJob(before: StoredJob): Vector[OwnerOperationChange] =
    JobRows.rows(ended(before)).map(Put.apply).toVector :+ Delete(JobQ.name, JobQ.key(before.id))

  private def slot(fixture: ClickHouseFixture, at: Long): Set[(String, String, Long)] = {
    require(at > 0)
    fixture.db.rows(s"SELECT kind, key, deleted FROM control WHERE seq = $at").map(row =>
      (row.text("kind"), row.text("key"), row.whole("deleted"))).toSet
  }
  private def changedKeys(changes: Iterable[OwnerOperationChange]): Set[(String, String, Long)] = changes.iterator.map {
    case Put(row) => (row.kind, row.key, 0L)
    case Delete(kind, key) => (kind, key, 1L)
  }.toSet

  test("only the caller's live unfinished obsolete profiles end, including an older lease, a hold and work arriving after preview") {
    ClickHouseFixture { fixture =>
      val engine = fixture.engine()
      val oldStore = seed(fixture, engine)
      val deployed = fixture.storage(engine, next)
      val published = oldStore.ingest(owner, Fixtures.snapshot())
      def claim() = oldStore.claim(oldCatalog.knownProfiles, ClaimScope.Owner(owner), lease, LargeJobs.Admitted).get
      val done = claim()
      assert(oldStore.publishProblems(done, CurrentIndexDatabase.publication(done, false)))
      val pin = oldStore.session(owner, published.sessionId).view
      val pinned = oldStore.pageChunks(owner, published.sessionId, 0, 100, Some(pin))
      assert(pinned.chunks.nonEmpty)

      val original = Fixtures.snapshot()
      val running = oldStore.ingest(owner, original)
      val active = claim()
      assertEquals(active.jobId, running.jobId)
      val accepted = IndexCheckpoints.key(active, IndexingStage.Embedding, 0, 0, "accepted", Json.obj())
      val value = Json.fromString("accepted output")
      oldStore.checkpoint(active, accepted, value)
      val partialKey = IndexCheckpoints.annotation(active, 1, Json.fromString("partial input"))
      val part = ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(2, 0), false, "kept", Nil)
      val partial = AnnotationPartial(ProblemPassages.Decision(Vector(part)), 8, 2, 1, Vector(2), UUID.randomUUID())
      assertEquals(oldStore.reserveAnnotation(active, partialKey, false), AnnotationReservation.Reserved(1))
      assertEquals(oldStore.continueAnnotation(active, partialKey, 1, partial), 1)
      assert(oldStore.progress(active, 1, 3))
      assertEquals(oldStore.checkpoint(active, accepted), Some(value))
      val marker = PartialRow.row(StoredWindow(active.jobId, UUID.randomUUID(), 2L, 3, None, Some(UUID.randomUUID())))
      val older = oldStore.ingest(owner, original.copy(requestId = UUID.randomUUID(), expectedRevision = 1))
      val heldId = oldStore.ingest(owner, Fixtures.snapshot()).jobId
      val gone = oldStore.ingest(owner, Fixtures.snapshot())
      val other = oldStore.ingest(foreign, Fixtures.snapshot())
      val third = old.copy(annotation = old.annotation.copy(model = "still earlier annotation model"))
      val thirdProfile = IndexProfileCatalog.current(third).preferred
      val inherited = job(oldStore, heldId)
      val destination = inherited.copy(id = UUID.randomUUID(), run = UUID.randomUUID(), profile = next.profile)
      val obsolete = inherited.copy(id = UUID.randomUUID(), run = UUID.randomUUID(), profile = third.profile)
      val complete = job(oldStore, published.jobId)
      val ref = MemberRef(owner, UUID.randomUUID(), published.sessionId)
      val member = CohortMember(ref, published.revision, complete.profile, 0L, complete.id, complete.run,
        pin.generationId, MemberWitness.empty, MemberWitness.empty)
      val cohort = CohortRequest(owner, ref.request, RequestFamily.Rebuild, complete.profile, chronicle.Wire.hash("selection"), 1L, 0L, 0L, 0L, 0L)
      oldStore.writing { view =>
        view.put(ProfileRow.row(thirdProfile))
        view.put(marker)
        JobRows.put(view, inherited.copy(until = Some(ClickHouseJobTimes.fromMillis(view.stamp + lease * 1000L)), failureStage = Some(IndexingStage.Annotation.toString)))
        JobRows.queued(view, destination)
        JobRows.queued(view, obsolete)
        view.put(CohortRequestRow.row(cohort))
        CohortRows.memberRows(member).foreach(view.put)
      }
      assert(oldStore.mutations.mutate(owner)(_.purge(gone.sessionId)))
      ClickHouseAccountHooks.sharing(oldStore, foreign, owner, enabled = true)
      assertEquals(oldStore.session(owner, other.sessionId).ownerId, foreign)
      val startHead = head(oldStore)
      val preview = deployed.reading(switch.plan(_, owner))
      assertEquals(head(oldStore), startHead)
      val chosen = asked(preview)
      val alien = request(deployed, switch, foreign)
      domain("conflict")(direct(deployed, switch, owner, alien))
      assertEquals(head(oldStore), startHead)
      val late = oldStore.ingest(owner, Fixtures.snapshot()).jobId
      assertEquals(deployed.reading(switch.plan(_, owner)), preview)

      val ending = Vector(running.jobId, older.jobId, heldId, obsolete.id, late).map(job(oldStore, _))
      val untouched = Vector(complete.id, gone.jobId, other.jobId, destination.id).map(job(oldStore, _))
      val partialRows = oldStore.reading(_.range(PartialRow.ofJob(active.jobId)))
      assertEquals(partialRows.size, 2)
      def workRows = oldStore.reading(view => List(Ckpt, Att).flatMap(kind => view.range(kind.page(active.jobId)(None, 10))))
      val work = workRows
      assertEquals(work.map(_.kind).toSet, Set(Ckpt.name, Att.name))
      val nextTarget = TargetRow.row(owner -> OwnerTarget(next.profile, 1L))
      val wanted = changedKeys(ending.flatMap(finalJob) ++ partialRows.map(row => Delete(row.kind, row.key)) ++ companions(owner, chosen) :+ Put(nextTarget))
      assertEquals(joined(deployed, switch, owner, chosen)(_ => ()), Receipted(success(chosen), false, None))
      assertEquals(slot(fixture, head(oldStore)).filterNot(_._1 == "commit"), wanted)
      assertEquals(target(oldStore, owner), OwnerTarget(next.profile, 1L))
      assertEquals(target(oldStore, foreign), OwnerTarget(old.profile, 0L))
      ending.foreach { before =>
        assertEquals(job(oldStore, before.id), ended(before))
        absence(oldStore, JobQ, JobQ.key(before.id))
      }
      untouched.foreach(before => assertEquals(job(oldStore, before.id), before))
      assertEquals(oldStore.reading(_.range(PartialRow.ofJob(active.jobId))), Vector.empty)
      assertEquals(workRows, work)
      assertEquals(oldStore.pageChunks(owner, published.sessionId, 0, 100, Some(pin)), pinned)
      assertEquals(oldStore.session(owner, published.sessionId).view, pin)
      val beforeStale = head(oldStore)
      assert(!oldStore.renew(active, lease))
      assert(!oldStore.progress(active, 2, 3))
      assert(!oldStore.publishProblems(active, CurrentIndexDatabase.publication(active, false)))
      oldStore.fail(active, "not the recorded failure", IndexingStage.Annotation)
      assertEquals(head(oldStore), beforeStale)
      assertEquals(receipt(deployed, foreign, chosen), None)
      assertEquals(joined(deployed, switch, owner, chosen)(_ => fail("replayed the transition")), Receipted(success(chosen), true, None))
      domain("conflict")(direct(deployed, switch, owner, chosen))
      domain("conflict")(direct(deployed, switch, owner, request(deployed, switch, owner)))
      val fresh = deployed.ingest(owner, original.copy(requestId = UUID.randomUUID(), expectedRevision = 2))
      assertEquals(job(deployed, fresh.jobId).profile, next.profile)
    }
  }

  test("ABA changes the preview's epoch but not a recorded outcome; incompatibility, missing registrations and overflows do not write") {
    ClickHouseFixture { fixture =>
      val engine = fixture.engine()
      val initial = seed(fixture, engine)
      val deployed = fixture.storage(engine, next)
      val chosen = request(deployed, switch, owner)
      val beforeAba = request(deployed, switch, owner)
      deployed.accounts.write { unit =>
        import ponygirls.auth.{IndexingChoice, IndexingService}
        unit.accounts.indexing(IndexingService.Chronicle, next.indexingPolicy).setChoice(owner, IndexingChoice.Disable)
        ()
      }
      assertEquals(deployed.reading(switch.plan(_, owner)).selectionHash, chosen.selectionHash)
      joined(deployed, switch, owner, chosen)(_ => ())
      direct(initial, back, owner, request(initial, back, owner))
      val afterAba = head(initial)
      domain("conflict")(direct(deployed, switch, owner, beforeAba))
      domain("conflict")(joined(deployed, switch, owner, chosen.copy(selectionHash = beforeAba.selectionHash.reverse))(_ => ()))
      assertEquals(head(initial), afterAba)
      assert(joined(deployed, switch, owner, chosen)(_ => fail("executed a historical receipt")).replayed)
      assertEquals(target(initial, owner), OwnerTarget(old.profile, 2L))

      val incompatible = old.copy(embedding = old.embedding.copy(model = "another space at the same dimension"))
      val newSpace = IndexProfileCatalog.current(incompatible).preferred
      val cross = new ClickHouseProfileSwitch(IndexProfileCatalog.current(incompatible))
      def unwritten(code: String)(work: => Any): Unit = { val before = head(initial); domain(code)(work); assertEquals(head(initial), before) }
      unwritten("unavailable")(initial.reading(cross.plan(_, owner)))
      initial.writing(_.put(ProfileRow.row(newSpace)))
      unwritten("unavailable")(initial.reading(cross.plan(_, owner)))
      initial.writing(_.put(SpaceRow.row(newSpace).copy(body = oldCatalog.preferred.embedding.json.noSpaces)))
      unwritten("unavailable")(initial.reading(cross.plan(_, owner)))
      initial.writing(_.put(SpaceRow.row(newSpace)))
      unwritten("unavailable")(initial.reading(cross.plan(_, owner)))
      unwritten("unavailable")(direct(initial, cross, owner, chosen))
      initial.writing(_.delete(Target.name, Target.key(owner)))
      unwritten("internal")(deployed.reading(switch.plan(_, owner)))
      unwritten("unavailable")(direct(deployed, switch, owner, chosen))
      initial.writing(_.put(TargetRow.row(owner -> OwnerTarget(old.profile, Long.MaxValue))))
      unwritten("unavailable")(direct(deployed, switch, owner, request(deployed, switch, owner)))
      initial.writing(Users.enable(_, owner, false))
      unwritten("unauthorized")(joined(deployed, switch, owner, chosen)(_ => ()))
      unwritten("unauthorized")(deployed.reading(switch.plan(_, owner)))
    }
  }

  test("a switch with no jobs fits on an engine with narrow read answers and normal write limits") {
    ClickHouseFixture { fixture =>
      val observer = seed(fixture, fixture.engine())
      val (engine, limits) = fixture.configured(_.copy(maxAnswerBytes = 4096L))
      val narrow = fixture.storage(engine, next, limits)
      val before = head(observer)
      val chosen = request(narrow, switch, owner)
      assertEquals(head(observer), before)
      direct(narrow, switch, owner, chosen)
      val changed = head(observer)
      assertEquals(changed, before + 1L)
      assertEquals(slot(fixture, changed).filterNot(_._1 == "commit"), Set((Target.name, Target.key(owner), 0L)))
      assertEquals(target(observer, owner), OwnerTarget(next.profile, 1L))
      assertEquals(receipt(observer, owner, chosen), None)
    }
  }

  private def id(n: Long): UUID = new UUID(0L, n)
  private def plant(store: ClickHouseStorage, who: String, from: Int, count: Int): Vector[StoredJob] = {
    val jobs = Vector.tabulate(count) { index =>
      val n = index.toLong + from
      StoredJob(id(n), id(100000L + n), who, 1, old.profile, JobState.Queued, 0L, id(200000L + n), 0,
        None, None, None, 0, None, 0L, 0L, Some(JobWait.fromMillis(1)), Some(false), 0)
    }
    store.writing { view => jobs.foreach { job =>
      view.put(SrcRow.row(StoredSource(job.source, who, job.source.toString, 1, id(300000L), None, false)))
      view.put(SrcByRow.row(HeadDescription(who, job.source, 1, 1, None, "")))
      JobRows.queued(view, job)
    }}
    jobs
  }

  test("a fence overflow after earlier eligible jobs leaves nothing buffered even if the caller catches the fault") {
    ClickHouseFixture { fixture =>
      val seedStore = seed(fixture, fixture.engine())
      val jobs = plant(seedStore, owner, 1, 2)
      seedStore.writing(view => JobRows.put(view, jobs.last.copy(fence = Long.MaxValue)))
      val chosen = request(seedStore, switch, owner)
      val before = head(seedStore)
      seedStore.writing { view => refusal(StorageFailureClass.Fault)(switch.apply(view, owner, chosen)) }
      assertEquals(head(seedStore), before)
      assertEquals(job(seedStore, jobs.head.id), jobs.head)
      assertEquals(job(seedStore, jobs.last.id).fence, Long.MaxValue)
      assertEquals(receipt(seedStore, owner, chosen), None)
    }
  }

  private final case class Statement(request: WireRequest, replyBytes: Long, readRows: Option[Long])
  private final class Meter(inner: Wire) extends Wire {
    private val rows = new CopyOnWriteArrayList[Statement]
    def seen: Vector[Statement] = rows.asScala.toVector
    def send(request: WireRequest): WireAnswer = {
      val answer = inner.send(request)
      val read = answer.summary.flatMap(parse(_).toOption).flatMap(_.hcursor.downField("read_rows").focus)
        .flatMap(field => field.asNumber.flatMap(_.toLong).orElse(field.asString.flatMap(_.toLongOption)))
      rows.add(Statement(request, answer.body.length.toLong, read))
      answer
    }
  }
  private def load(): String = {
    val source = scala.io.Source.fromFile("/proc/loadavg")
    try source.mkString.takeWhile(_ != ' ') finally source.close()
  }
  private def storedBytes(block: WireRequest): Long = Measure.HeaderBytes + new String(block.body, UTF_8).linesIterator.drop(1).map { line =>
    val row = parse(line).toOption.get.hcursor
    def text(field: String): String = row.get[String](field).toOption.get
    def array(field: String): Vector[String] = row.get[Vector[String]](field).toOption.get
    Measure.of(Row(text("kind"), text("key"), text("body"), Columns.empty.copy(s1 = text("s1"), s2 = text("s2"), a1 = array("a1"), a2 = array("a2"))))
  }.sum

  private enum Edge { case Rows, Bytes, JsonLine }
  private def bound(edge: Edge): Unit = ClickHouseFixture { fixture =>
    val initial = seed(fixture, fixture.engine())
    val who = "é/%\"\\\u0085😺" * 12
    initial.writing { view =>
      view.put(UserRow.row(StoredUser(who, who, true, false, "fixture")))
      view.put(TargetRow.row(who -> OwnerTarget(old.profile, 0L)))
    }
    val size = if (edge == Edge.Rows) ReadLimits.MaxKeys + 1 else 3
    val jobs = plant(initial, who, 1, size)
    val withPartial = jobs.head.copy(kept = true)
    val partial = PartialRow.row(StoredWindow(withPartial.id, withPartial.run, 0L, 1, None, Some(id(8000L))))
    initial.writing { view => view.put(partial); JobRows.put(view, withPartial) }
    val chosen = request(initial, switch, who)
    val expected = jobs.flatMap(finalJob) ++ companions(who, chosen) ++ Vector(Put(TargetRow.row(who -> OwnerTarget(next.profile, 1L))), Delete(partial.kind, partial.key))
    val cost = OwnerOperationBudget.measure(expected.iterator)
    val (fit, short) = edge match {
      case Edge.Rows => (Engines.Units.copy(rows = cost.rows.toInt), Engines.Units.copy(rows = cost.rows.toInt - 1))
      case Edge.Bytes => (Engines.Units.copy(bytes = cost.bytes), Engines.Units.copy(bytes = cost.bytes - 1L))
      case Edge.JsonLine => (Engines.Units.copy(rowJson = cost.rowJsonBytes.toInt), Engines.Units.copy(rowJson = cost.rowJsonBytes.toInt - 1))
    }
    val smallWire = new RecordingWire(fixture.db.wire())
    val small = fixture.storage(fixture.over(_ => smallWire, short), next)
    val wire = new Meter(fixture.db.wire())
    val bounded = fixture.storage(fixture.over(_ => wire, fit), next)
    val before = head(initial)
    refusal(StorageFailureClass.UnitTooLarge)(joined(small, switch, who, chosen)(_ => fail("wrote receipt after refusal")))
    assertEquals(head(initial), before)
    assertEquals(smallWire.commits.size, 0)
    assertEquals(receipt(initial, who, chosen), None)
    assertEquals(jobs.map(row => job(initial, row.id)), withPartial +: jobs.tail)
    assertEquals(initial.reading(_.get(partial.kind, partial.key)), Some(partial))
    // Even if a joined caller rescues the error and commits, the sole added version is its prebuffered fence.
    small.writing { raw => small.accountUnits.joining(raw) { (view, unit) =>
      unit.mutex(who)
      refusal(StorageFailureClass.UnitTooLarge)(switch.applyWithCompanions(view, who, chosen, companions(who, chosen)))
    }}
    assertEquals(slot(fixture, head(initial)).filterNot(_._1 == "commit"), Set((fenceRow.kind, fenceRow.key, 0L)))

    if (edge != Edge.JsonLine) {
      val extra = plant(initial, who, size + 1, 1).head
      val prior = head(initial)
      refusal(StorageFailureClass.UnitTooLarge)(joined(bounded, switch, who, chosen)(_ => fail("wrote receipt after refusal")))
      assertEquals(head(initial), prior)
      assertEquals(job(initial, extra.id), extra)
      assertEquals(receipt(initial, who, chosen), None)
      initial.writing(JobRows.put(_, extra.copy(state = JobState.Complete)))
    }
    val offset = wire.seen.size
    val beforeLoad = load()
    val now = System.nanoTime()
    assertEquals(joined(bounded, switch, who, chosen)(_ => ()), Receipted(success(chosen), false, None))
    val elapsed = (System.nanoTime() - now) / 1000000.0
    val trace = wire.seen.drop(offset)
    val Vector(block) = trace.map(_.request).filter(ClickHouseFixture.named(_) == "block"): @unchecked
    val expectedRows = 4 + 4 * jobs.size + 1
    assertEquals(new String(block.body, UTF_8).linesIterator.size, expectedRows)
    assertEquals(slot(fixture, head(initial)).filterNot(_._1 == "commit"), changedKeys(expected))
    assertEquals(storedBytes(block), cost.bytes)
    assertEquals(target(initial, who), OwnerTarget(next.profile, 1L))
    assertEquals(jobs.map(row => job(initial, row.id)), jobs.map(ended))
    absence(initial, Partial, partial.key)
    assertEquals(receipt(initial, who, chosen).map(_.result), Some(success(chosen)))
    val projection = trace.count(entry => ClickHouseFixture.text(entry.request).contains("AS body_bytes"))
    val responseBytes = trace.map(_.replyBytes).sum
    val readRows = trace.flatMap(_.readRows)
    if (edge == Edge.Rows) assertEquals(projection, 2)
    println(f"ClickHouse switch $edge: $size%d jobs, $expectedRows%d versions, ${cost.bytes}%d measured bytes, ${cost.rowJsonBytes}%d JSON ceiling, " +
      f"${block.body.length}%d block wire bytes, ${trace.size}%d statements ($projection%d job pages), $responseBytes%d reply bytes, " +
      f"${readRows.sum}%d server read rows from ${readRows.size}%d summaries, $elapsed%.1f ms; load $beforeLoad to ${load()}")
  }

  test("the row edge fits in one block across pages; one short and an additional job are refused whole") { bound(Edge.Rows) }
  test("the byte edge fits exactly; one byte short and an additional job are refused whole") { bound(Edge.Bytes) }
  test("the escaped JSON ceiling fits on the executing engine and one byte short refuses before buffering") { bound(Edge.JsonLine) }

  test("abort with a buffered receipt leaves no change; across two engines only the winning switch takes effect") {
    ClickHouseFixture { fixture =>
      val first = seed(fixture, fixture.engine())
      val second = fixture.storage(fixture.engine(), next)
      val before = plant(first, owner, 1, 1).head
      val partial = PartialRow.row(StoredWindow(before.id, before.run, 0L, 0, None, Some(id(12))))
      first.writing { view => view.put(partial); JobRows.put(view, before.copy(kept = true)) }
      val chosen = request(first, switch, owner)
      val winner = request(second, switch, owner)
      val opened = head(second)
      def buffered(view: WriteView): Unit = {
        assert(MutationRow.get(view, owner, chosen.requestId).nonEmpty)
        assertEquals(view.get(partial.kind, partial.key), None)
        assertEquals(view.get(Target.name, Target.key(owner)).map(TargetRow.value(_)._2), Some(OwnerTarget(next.profile, 1L)))
        assertEquals(head(second), opened)
        assertEquals(job(second, before.id), before.copy(kept = true))
        assertEquals(receipt(second, owner, chosen), None)
      }
      intercept[OwnerMutationsContract.Abandoned] {
        joined(first, switch, owner, chosen) { view => buffered(view); throw new OwnerMutationsContract.Abandoned }
      }
      assertEquals(head(second), opened)
      refusal(StorageFailureClass.ConflictWithWriter) {
        joined(first, switch, owner, chosen) { view =>
          buffered(view)
          assertEquals(joined(second, switch, owner, winner)(_ => ()).result, success(winner))
        }
      }
      assertEquals(head(second), opened + 1L)
      assertEquals(job(second, before.id), ended(before))
      absence(second, Partial, partial.key)
      assertEquals(receipt(second, owner, chosen), None)
      assertEquals(receipt(first, owner, winner).map(_.result), Some(success(winner)))
      domain("conflict")(joined(first, switch, owner, chosen)(_ => ()))
    }
  }

  test("a proven commit with a lost reply is recovered only by the owner and same payload, without executing again") {
    ClickHouseFixture { fixture =>
      val observer = seed(fixture, fixture.engine())
      val before = plant(observer, owner, 1, 1).head
      val (engine, proxy) = fixture.proxied()
      val caller = fixture.storage(engine, next)
      val chosen = request(caller, switch, owner)
      val opened = head(observer)
      // Cut the client's connection after the owned server answers, and keep the server down until the writer
      // reports uncertainty so it cannot settle this loss by reading the slot back within its deadline.
      proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => fixture.db.server.kill()))
      refusal(StorageFailureClass.OutcomeUnknown)(joined(caller, switch, owner, chosen)(_ => ()))
      fixture.db.server.start()
      assertEquals(head(observer), opened + 1L)
      assertEquals(receipt(observer, owner, chosen).map(_.result), Some(success(chosen)))
      assertEquals(job(observer, before.id), ended(before))
      assertEquals(receipt(observer, foreign, chosen), None)
      domain("conflict")(joined(observer, switch, foreign, chosen)(_ => ()))
      domain("conflict")(joined(observer, switch, owner, chosen.copy(targetProfile = old.profile))(_ => ()))
      assertEquals(joined(caller, switch, owner, chosen)(_ => fail("ran the switch again")), Receipted(success(chosen), true, None))
      assertEquals(target(observer, owner), OwnerTarget(next.profile, 1L))
      assertEquals(job(observer, before.id), ended(before))
    }
  }
}
