package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.JobState
import io.circe.Json
import java.util.UUID
import java.util.concurrent.CountDownLatch
import ponygirls.clickhouse.{Engines, Fault, FaultProxy, ReadView, RecordingWire, Row as PonyRow, UnitLimits}
import scala.concurrent.duration.*

final class ClickHouseCohortRetirementTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ChronicleKinds.{Gen, PinRetirement}
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  private val profiles = IndexProfileCatalog.current(config).knownProfiles
  private val owner = "a"

  private def claimed(storage: ClickHouseStorage, of: String = owner): Claim = storage.claim(profiles, ClaimScope.Owner(of), 300).get
  private def rows(claim: Claim): SyntheticRows = new SyntheticRows(claim, 1, 1, 3)
  private def head(storage: ClickHouseStorage, of: Claim): UUID = source(storage, of.sessionId).published.get.generation
  private def reload(storage: ClickHouseStorage, of: Claim): Claim = {
    val job = jobOf(storage, of.jobId)
    storage.writing(JobRows.put(_, job.copy(state = JobState.Queued, run = UUID.randomUUID(), fence = job.fence + 1, until = None)))
    claimed(storage, of.owner)
  }
  private def prospective(of: Claim, prior: Option[UUID]): CohortMember =
    CohortMember(MemberRef(of.owner, UUID.randomUUID(), of.sessionId), of.revision, of.profile, of.targetEpoch,
      of.jobId, of.runId, prior, MemberWitness.empty, MemberWitness.empty)
  private def enroll(storage: ClickHouseStorage, member: CohortMember): CohortMember = {
    storage.writing { view =>
      view.put(CohortRequestRow.row(CohortRequest(member.ref.owner, member.ref.request, RequestFamily.Rebuild, member.profile,
        OwnerOperationRows.digest("selection"), 1, 0, view.stamp, 0, 0)))
      CohortRows.memberRows(member).foreach(view.put)
    }
    member
  }
  private def enrolled(storage: ClickHouseStorage, of: Claim, prior: UUID): CohortMember = enroll(storage, prospective(of, Some(prior)))

  test("a replacement root publishes the very ticket that retires its previous pin") { ClickHouseFixture { fixture =>
    val storage = fixture.storage()
    storage.start(declared(), _ => ())
    storage.ingest(owner, Fixtures.snapshot())
    val first = claimed(storage)
    val stale = first.copy(targetEpoch = -1L)
    val before = slots(fixture)
    assert(!storage.publishProblems(stale, rows(stale)))
    assertEquals(slots(fixture), before)
    assert(storage.publishProblems(first, rows(first)))
    val prior = head(storage, first)
    val replacement = reload(storage, first)
    val member = enrolled(storage, replacement, prior)
    assert(storage.publishProblems(replacement, rows(replacement)))
    val root = head(storage, replacement)
    storage.reading { view =>
      val current = GenRow.value(view.get(Gen.name, GenRow.key(first.sessionId, root)).get)
      val marker = view.get(PinRetirement.name, PinRetirement.key(first.sessionId, prior)).map(PinRetirementRow.value)
      assert(marker.exists(pin => current.activates(pin.witness)))
      assertEquals(CohortRows.member(view, member.ref).flatMap(_.completion.conditional), marker.map(_.witness))
    }
    val ordinary = reload(storage, replacement)
    assert(storage.publishProblems(ordinary, rows(ordinary)))
    assert(!retired(storage, first, root))
    assert(retired(storage, first, prior))
    assertEquals(tickets(storage, first).size, 1)
    assertEquals(effects(storage, member), (Some(root), Some(root)))
  }}

  test("an exact member of the first publication needs only its switch and leaves no ticket") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    storage.ingest(owner, Fixtures.snapshot())
    val claim = claimed(storage)
    val member = enroll(storage, prospective(claim, None))
    val before = slots(fixture)
    assert(storage.publishProblems(claim, rows(claim)))
    val root = head(storage, claim)
    assertEquals(slots(fixture) - before, 4L)
    assertEquals(effects(storage, member), (Some(root), Some(root)))
    assertEquals((tickets(storage, claim), guard(storage, claim)), (Vector.empty, None))
    assertEquals(gen(storage, claim, root).publishedBy, None)
  }}

  private def gen(storage: ClickHouseStorage, of: Claim, id: UUID): StoredGeneration =
    storage.reading(view => CohortRetirement.generation(view, of.sessionId, id).get)
  private def pin(view: ReadView, of: Claim, id: UUID): StoredGeneration = {
    val generation = CohortRetirement.generation(view, of.sessionId, id).filter(_.published).get
    Check(!CohortRetirement.retired(view, generation), "indexed-view-retired", "indexed content view was retired")
    generation
  }
  private def retired(storage: ClickHouseStorage, of: Claim, id: UUID): Boolean =
    storage.reading(view => CohortRetirement.retired(view, CohortRetirement.generation(view, of.sessionId, id).get))
  private def tickets(storage: ClickHouseStorage, of: Claim): Vector[RetirementTicket] =
    storage.reading(view => OwnerOperationRows.rows(view, ChronicleKinds.RetirementTicket, ChronicleKinds.RetirementTicket.prefix(of.sessionId)).map(RetirementTicketRow.value).toVector)
  private def guard(storage: ClickHouseStorage, of: Claim): Option[PrepareBinding] = storage.reading { view =>
    val kind = RetirementGuardRow.kind
    view.get(kind.name, kind.key(of.sessionId)).map(RetirementGuardRow.value).map(_.binding)
  }
  private def effects(storage: ClickHouseStorage, member: CohortMember): (Option[UUID], Option[UUID]) = storage.reading { view =>
    val current = CohortRows.member(view, member.ref).get
    CohortRetirement.effective(view, member.ref.source, current.completion) -> CohortRetirement.effective(view, member.ref.source, current.retirement)
  }
  private def fails(kind: StorageFailureClass)(work: => Any): Unit =
    assertEquals(StorageFailure.classOf(intercept[RuntimeException](work)), Some(kind))
  private def failedUnit(kind: StorageFailureClass): StorageFailure = StorageFailure(kind, None, new java.io.IOException("test stop"))
  private def beforeSwitch(gate: UnitGate)(stop: => Unit): Unit = gate.before = name => if (name == Units.PublishSwitch) stop
  private def initial(fixture: ClickHouseFixture): (ClickHouseStorage, Claim, UUID) = {
    val storage = started(fixture)
    storage.ingest(owner, Fixtures.snapshot())
    val first = claimed(storage)
    assert(storage.publishProblems(first, rows(first)))
    (storage, first, head(storage, first))
  }
  private def stoppedReplacement(fixture: ClickHouseFixture, storage: ClickHouseStorage, first: Claim, prior: UUID): (Claim, CohortMember, RetirementTicket) = {
    val (replacement, gate) = reload(storage, first) -> new UnitGate
    val member = enrolled(storage, replacement, prior)
    val stopping = fixture.storage(fixture.engine(), config, fixture.limits, gate)
    beforeSwitch(gate)(throw failedUnit(StorageFailureClass.Unavailable))
    fails(StorageFailureClass.Unavailable)(stopping.publishProblems(replacement, rows(replacement)))
    assertEquals(head(storage, first), prior)
    assert(!retired(storage, first, prior))
    assertEquals(effects(storage, member), (None, None))
    (replacement, member, tickets(storage, first).last)
  }

  test("an abandoned preparation is dormant; restart sweeps its guard, marks and ticket, but not the original pin or its raw revision") { ClickHouseFixture { fixture =>
    val (storage, first, prior) = initial(fixture)
    val (replacement, member, ticket) = stoppedReplacement(fixture, storage, first, prior)
    assertEquals(guard(storage, first), Some(ticket.binding))
    val raw = storage.reading(view => Reads.revision(view, first.sessionId, first.revision))
    val job = jobOf(storage, first.jobId)
    storage.writing(JobRows.put(_, job.copy(state = JobState.Failed, until = None)))
    val reopened = fixture.storage()
    reopened.maintenance.sweepStaged.unsafeRunSync()
    assertEquals((guard(reopened, first), tickets(reopened, first), effects(reopened, member)), (None, Vector.empty, (None, None)))
    assertEquals((head(reopened, first), retired(reopened, first, prior), reopened.reading(view => Reads.revision(view, first.sessionId, first.revision))), (prior, false, raw))
    assert(!reopened.publishProblems(replacement, rows(replacement)))
  }}

  test("repeating a publication binds a fresh ticket to the same staged root; a stale cleanup step cannot clear its replacement") { ClickHouseFixture { fixture =>
    val (storage, first, prior) = initial(fixture)
    val (replacement, member, old) = stoppedReplacement(fixture, storage, first, prior)
    val (gate, newer) = (new UnitGate, new java.util.concurrent.atomic.AtomicReference[RetirementTicket])
    val publishing = fixture.storage(fixture.engine(), config, fixture.limits, gate)
    beforeSwitch(gate) {
      val current = guard(storage, first).get
      assertNotEquals(current.witness.ticket, old.binding.witness.ticket)
      assertEquals(current.witness.root, old.binding.witness.root)
      newer.set(tickets(storage, first).find(_.binding == current).get)
      while (storage.writing(RetirementCleanup.step(_, old, 1))) {}
      assertEquals(guard(storage, first), Some(current))
      assert(!retired(storage, first, prior))
    }
    assert(publishing.publishProblems(replacement, rows(replacement)))
    val root = head(storage, first)
    assertEquals(effects(storage, member), (Some(root), Some(root)))
    assertEquals(tickets(storage, first), Vector(newer.get()))
    assert(gen(storage, first, root).activates(newer.get().binding.witness))
    assert(!gen(storage, first, root).activates(old.binding.witness))
    assert(retired(storage, first, prior))
    val before = slots(fixture)
    assert(!fixture.storage().publishProblems(replacement, rows(replacement)))
    assertEquals(slots(fixture), before)
  }}

  test("a later revision switches on its original ticket after the sweeper clears the earlier run's completion field") { ClickHouseFixture { fixture =>
    val (storage, first, prior) = initial(fixture)
    val (_, member, old) = stoppedReplacement(fixture, storage, first, prior)
    val later = successor(storage, member)
    val gate = new UnitGate
    val publishing = fixture.storage(fixture.engine(), config, fixture.limits, gate)
    var prepared = Option.empty[TicketWitness]
    def stored: CohortMember = storage.reading(view => CohortRows.member(view, member.ref).get)
    beforeSwitch(gate) {
      val current = guard(storage, first).get
      prepared = Some(current.witness)
      assertEquals((stored.completion.conditional, stored.retirement.conditional), (Some(old.binding.witness), prepared))
      while (storage.writing(RetirementCleanup.step(_, old, 1))) {}
      assertEquals(guard(storage, first), Some(current))
      assertEquals((stored.completion.conditional, stored.retirement.conditional), (None, prepared))
      assert(!retired(storage, first, prior))
    }
    val published = publishing.publishProblems(later, rows(later))
    assert(published)
    val root = head(storage, later)
    assert(prepared.exists(gen(storage, later, root).activates))
    assertEquals(tickets(storage, first).map(_.binding.witness), prepared.toVector)
    assert(retired(storage, first, prior))
    assertEquals(effects(storage, member), (None, Some(root)))
  }}

  test("pin cleanup does not point-read a source's unrelated member history to find no match") { ClickHouseFixture { fixture =>
    val (storage, first, prior) = initial(fixture)
    val replacement = reload(storage, first)
    val current = enrolled(storage, replacement, prior)
    val history = (1L to 64L).map(epoch => prospective(replacement.copy(targetEpoch = epoch, runId = UUID.randomUUID()), Some(prior)))
    storage.writing { view => history.foreach { member =>
      view.put(CohortRequestRow.row(CohortRequest(member.ref.owner, member.ref.request, RequestFamily.Rebuild, member.profile,
        OwnerOperationRows.digest("selection"), 1, 0, view.stamp, 0, 0)))
      CohortRows.memberRows(member).foreach(view.put)
    }}
    assert(storage.publishProblems(replacement, rows(replacement)))
    val entry = tickets(storage, first).head
    val (engine, wire) = fixture.recorded()
    val cleanup = fixture.storage(engine)
    assert(cleanup.writing(RetirementCleanup.step(_, entry, 1))) // release the guard
    val memberPoint = s"key of ${CohortMemberRow.kind.name}"
    val matched = sent(wire) { assert(cleanup.writing(RetirementCleanup.step(_, entry, 1))) }
    assertEquals(matched.count(_ == memberPoint), 1)
    val materialized = storage.reading(view => CohortRows.member(view, current.ref).get)
    assertEquals(materialized.retirement, MemberWitness(Some(head(storage, first)), None))
    val trace = sent(wire) { assert(cleanup.writing(RetirementCleanup.step(_, entry, 1))) }
    assertEquals(trace.count(_ == memberPoint), 0)
    assert(gen(storage, first, prior).retired)
    println(s"chronicle-clickhouse retirement cleanup: ${history.size} historical members, ${trace.size} statements in the no-match pin step")
  }}

  test("purge between prepare and switch leaves no active root; a raw reopening folds the superseded member and drains every conditional row") { ClickHouseFixture { fixture =>
    val (storage, first, prior) = initial(fixture)
    val replacement = reload(storage, first)
    val member = enrolled(storage, replacement, prior)
    val gate = new UnitGate
    val publishing = fixture.storage(fixture.engine(), config, fixture.limits, gate)
    beforeSwitch(gate) {
      assert(guard(storage, first).nonEmpty)
      assert(storage.mutations.mutate(owner)(_.purge(first.sessionId)))
    }
    assert(!publishing.publishProblems(replacement, rows(replacement)))
    assertEquals(effects(storage, member), (None, None))
    val short = fixture.engine(Engines.Units.copy(rows = 4))
    val before = slots(fixture)
    fails(StorageFailureClass.UnitTooLarge)(short.write(RetirementCleanup.purgeStep(_, owner, first.sessionId)).unsafeRunSync())
    assertEquals(slots(fixture), before)
    val fit = fixture.engine(Engines.Units.copy(rows = 5))
    assert(fit.write(RetirementCleanup.purgeStep(_, owner, first.sessionId)).unsafeRunSync())
    assertEquals(slots(fixture), before + 1)
    assertEquals(fixture.db.rows(s"SELECT count() AS n FROM control WHERE seq = ${before + 1}").head.whole("n"), 5L)
    val reopened = fixture.engine()
    while (reopened.write(RetirementCleanup.purgeStep(_, owner, first.sessionId)).unsafeRunSync()) {}
    reopened.read { view =>
      val result = CohortRows.request(view, owner, member.ref.request).get
      assertEquals((result.purgedComplete, result.purgedSuperseded), (0L, 1L))
      assert(CohortRows.byRun(view, owner, member.job, member.run).isEmpty)
      assert(CohortRows.bySource(view, owner, first.sessionId).isEmpty)
      assert(CohortRows.member(view, member.ref).isEmpty)
      assert(OwnerOperationRows.rows(view, PinRetirement, PinRetirement.prefix(first.sessionId)).isEmpty)
      assert(view.get(ChronicleKinds.PurgeQ.name, ChronicleKinds.PurgeQ.key(first.sessionId)).nonEmpty)
    }.unsafeRunSync()
    assertEquals((tickets(storage, first), guard(storage, first)), (Vector.empty, None))
    storage.maintenance.deletePurged.unsafeRunSync()
  }}

  test("compacting the middle root of two retirements preserves its original activation through cleanup and restart") { ClickHouseFixture { fixture =>
    val (storage, first, firstRoot) = initial(fixture)
    val second = reload(storage, first)
    val a = enrolled(storage, second, firstRoot)
    assert(storage.publishProblems(second, rows(second)))
    val (secondRoot, ticketA) = (head(storage, first), tickets(storage, first).head)
    val third = reload(storage, second)
    val b = enrolled(storage, third, secondRoot)
    assert(storage.publishProblems(third, rows(third)))
    val thirdRoot = head(storage, first)
    val ticketB = tickets(storage, first).find(_ != ticketA).get
    assertEquals(effects(storage, a), (Some(secondRoot), Some(secondRoot)))
    assertEquals(effects(storage, b), (Some(thirdRoot), Some(thirdRoot)))
    val work = fixture.storage()
    while (!gen(work, first, secondRoot).retired) assert(work.writing(RetirementCleanup.step(_, ticketB, 1)))
    assert(gen(work, first, secondRoot).activates(ticketA.binding.witness))
    assertEquals(gen(work, first, secondRoot).retiredBy, Some(ticketB.binding.witness.ticket))
    assert(!gen(work, first, firstRoot).retired)
    val reopened = fixture.storage()
    assertEquals(intercept[DomainError](reopened.reading(pin(_, first, firstRoot))).code, "indexed-view-retired")
    assertEquals(effects(reopened, a), (Some(secondRoot), Some(secondRoot)))
    reopened.maintenance.retire.unsafeRunSync()
    assertEquals((tickets(reopened, first), guard(reopened, first)), (Vector.empty, None))
    assertEquals(effects(reopened, a), (Some(secondRoot), Some(secondRoot)))
    assert(retired(reopened, first, firstRoot))
    assert(retired(reopened, first, secondRoot))
    assert(!retired(reopened, first, thirdRoot))
    assertEquals(reopened.pageChunks(owner, first.sessionId, 0, 100, None).total, 1)
  }}

  for (phase <- List(Publication.PrepareUnit, Units.PublishSwitch); landed <- List(false, true)) {
    test(s"a lost $phase reply (landed: $landed) is recovered from the log without activating the wrong ticket") { ClickHouseFixture { fixture =>
      val (storage, first, prior) = initial(fixture)
      val replacement = reload(storage, first)
      val member = enrolled(storage, replacement, prior)
      val (engine, proxy) = fixture.proxied(Engines.Units.copy(duration = 2.seconds))
      val gate = new UnitGate
      val publishing = fixture.storage(engine, config, fixture.limits, gate)
      val (parked, release) = (new CountDownLatch(1), new CountDownLatch(1))
      gate.before = name => if (name == phase) {
        if (landed) proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { fixture.db.server.kill(); parked.countDown() }))
        else proxy.arm(FaultProxy.commit, Fault.Pause(parked, release))
      }
      val (_, pending) = UploadHooks.started("retirement-unknown") {
        fails(StorageFailureClass.OutcomeUnknown)(publishing.publishProblems(replacement, rows(replacement)))
      }
      try {
        Engines.await(parked)
        if (!landed) fixture.db.server.kill()
      } finally release.countDown()
      UploadHooks.outcome(pending)
      fixture.db.server.start()
      val reopened = fixture.storage()
      val didSwitch = phase == Units.PublishSwitch && landed
      val old = tickets(reopened, first)
      assertEquals(old.size, if (landed || phase == Units.PublishSwitch) 1 else 0)
      assertEquals(retired(reopened, first, prior), didSwitch)
      assertEquals(effects(reopened, member)._1.nonEmpty, didSwitch)
      val before = slots(fixture)
      assertEquals(reopened.publishProblems(replacement, rows(replacement)), !didSwitch)
      if (didSwitch) assertEquals(slots(fixture), before)
      val root = head(reopened, first)
      assertNotEquals(root, prior)
      assertEquals(effects(reopened, member), (Some(root), Some(root)))
      assertEquals(tickets(reopened, first).filter(ticket => gen(reopened, first, root).activates(ticket.binding.witness)).size, 1)
      if (!didSwitch) assert(old.forall(ticket => !gen(reopened, first, root).activates(ticket.binding.witness)))
      reopened.maintenance.retire.unsafeRunSync()
      assertEquals(tickets(reopened, first), Vector.empty)
      assert(retired(reopened, first, prior))
    }}
  }

  test("a tag-rich switch that refuses leaves its preparation dormant and does not poison a small publication") { ClickHouseFixture { fixture =>
    val (storage, first, prior) = initial(fixture)
    val replacement = reload(storage, first)
    val member = enrolled(storage, replacement, prior)
    val (engine, limits) = fixture.configured(c => c.copy(units = c.units.copy(rows = 32)))
    val limited = fixture.storage(engine, config, limits)
    val plain = rows(replacement)
    val tagged = new ProblemRows {
      def parent: Option[PublicationParent] = None
      def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = plain.passages(from)(write)
      def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit =
        plain.pieces(from, stored)((step, pieces) => write(step, pieces.map(piece => piece.copy(chunk = piece.chunk.copy(tags = List.tabulate(12)(n => s"distinct-$n"))))))
    }
    fails(StorageFailureClass.UnitTooLarge)(limited.publishProblems(replacement, tagged))
    assertEquals(tickets(storage, first).size, 1)
    assertEquals((head(storage, first), effects(storage, member), retired(storage, first, prior)), (prior, (None, None), false))
    assertEquals(jobOf(storage, first.jobId).state, JobState.Running)
    // The failed switch did not consume its recorded parts. A different small source can publish immediately.
    storage.ingest(owner, Fixtures.snapshot())
    val small = claimed(limited)
    assertNotEquals(small.sessionId, first.sessionId)
    assert(limited.publishProblems(small, rows(small)))
    limited.maintenance.retire.unsafeRunSync()
    assert(!retired(storage, first, prior))
  }}

  private def addPins(storage: ClickHouseStorage, first: Claim, prior: UUID, count: Int): Set[UUID] = {
    val root = gen(storage, first, prior)
    val ids = Vector.fill(count)(UUID.randomUUID()).toSet
    storage.writing { view => ids.foreach { id =>
      view.put(GenRow.row(root.copy(id = id, lineage = id, passages = 0, pieces = 0, cut = None)))
      view.put(LVerRow.row(StoredVersion(id, 0, id, first.runId, first.jobId)))
    }}
    ids
  }
  private def reserve(storage: ClickHouseStorage, limits: UnitLimits, members: CohortMember*): Unit =
    storage.reading(view => CohortRetirement.reserve(view, limits, members.iterator))

  test("32 versions admit 28 pins and one member or 27 pins and two members; one more pin refuses the entire draft before staging") { ClickHouseFixture { fixture =>
    val (storage, first, prior) = initial(fixture)
    val replacement = reload(storage, first)
    val prospectiveMember = prospective(replacement, Some(prior))
    val other = initialSource(storage)
    val small = prospective(reload(storage, other._1), Some(other._2))
    assertEquals(small.ref.source, other._1.sessionId)
    assertNotEquals(small.ref.source, first.sessionId)
    val shortPin = addPins(storage, first, prior, 1).head
    val average = addPins(storage, first, prior, 27)
    val limits = Engines.Units.copy(rows = 32)
    val before = slots(fixture)
    fails(StorageFailureClass.UnitTooLarge)(reserve(storage, limits, small, prospectiveMember))
    assertEquals(slots(fixture), before)
    assert(!retired(storage, first, prior))
    storage.writing { view =>
      view.delete(Gen.name, Gen.key(first.sessionId, shortPin))
      view.delete(ChronicleKinds.LVer.name, ChronicleKinds.LVer.key(shortPin, 0))
    }
    reserve(storage, limits, small, prospectiveMember)
    val recorded = enroll(storage, prospectiveMember)
    val gate = new UnitGate
    val steady = fixture.storage(fixture.engine(), config, fixture.limits, gate)
    beforeSwitch(gate)(throw failedUnit(StorageFailureClass.Unavailable))
    fails(StorageFailureClass.Unavailable)(steady.publishProblems(replacement, rows(replacement)))
    val ready = tickets(storage, first).head
    val old = storage.reading(_.get(SGenRow.kind.name, SGenRow.key(replacement.jobId, replacement.runId))).get
    val wire = new RecordingWire(fixture.db.wire())
    val tinyConfig = config.copy(indexing = config.indexing.copy(metadataHorizonWindows = config.indexing.metadataHorizonWindows - 1))
    val tiny = fixture.storage(fixture.over(_ => wire, limits.copy(rows = limits.rows - 1)), tinyConfig, fixture.limits)
    val startAt = wire.requests.size
    fails(StorageFailureClass.UnitTooLarge)(tiny.publishProblems(replacement, rows(replacement)))
    assert(!wire.requests.drop(startAt).map(ClickHouseFixture.named).exists(name => name == "block" || name.startsWith("staged ")))
    assertEquals(storage.reading(_.get(SGenRow.kind.name, SGenRow.key(replacement.jobId, replacement.runId))), Some(old))
    assertEquals(guard(storage, first), Some(ready.binding))
    val fit = fixture.storage(fixture.engine(limits))
    val fitAt = slots(fixture)
    assert(fit.publishProblems(replacement, rows(replacement)))
    assertEquals(slots(fixture), fitAt + 2)
    assertEquals(block(fixture, fitAt + 1).valuesIterator.map(_.size).sum, 31)
    assertEquals(block(fixture, fitAt + 2).valuesIterator.map(_.size).sum, 19)
    assert((average + prior).forall(retired(fit, first, _)))
    assertEquals(effects(fit, recorded)._1, Some(head(fit, first)))
    assert(!fit.publishProblems(other._1, rows(other._1))) // old claimant is not reactivated
    // Independent two-member draft at the same target: 27 pins + two updates + guard/ticket/header.
    val job = successor(fit, small)
    val next = prospective(job, small.previousGeneration)
    val priorSmall = small.previousGeneration.get
    addPins(storage, other._1, priorSmall, 26)
    enroll(fit, small)
    reserve(fit, limits, next)
    val actual = enroll(fit, next)
    val nextStart = slots(fixture)
    assert(fit.publishProblems(job, rows(job)))
    val preparation = (nextStart + 1 to slots(fixture)).map(block(fixture, _)).find(_.contains(RetirementTicketRow.kind.name)).get
    assertEquals(preparation.valuesIterator.map(_.size).sum, 31)
    assertEquals(effects(fit, small), (None, Some(head(fit, job))))
    assertEquals(effects(fit, actual), (Some(head(fit, job)), Some(head(fit, job))))
  }}

  private def initialSource(storage: ClickHouseStorage): (Claim, UUID) = {
    storage.ingest(owner, Fixtures.snapshot())
    val claim = claimed(storage)
    assert(storage.publishProblems(claim, rows(claim)))
    (claim, head(storage, claim))
  }
  private def successor(storage: ClickHouseStorage, pending: CohortMember): Claim = {
    val job = jobOf(storage, pending.job)
    storage.writing(JobRows.put(_, job.copy(state = JobState.Failed, until = None)))
    val snapshot = store(storage).headSnapshot(owner, pending.ref.source)
    storage.ingest(owner, again(snapshot, pending.revision))
    val later = claimed(storage)
    assertEquals(later.revision, pending.revision + 1)
    later
  }

  for (json <- List(false, true)) {
    test(s"start refuses one short of the ${if (json) "escaped-line" else "measured-byte"} ceiling, before staging, and exactly fits with Unicode keys") { ClickHouseFixture { fixture =>
      val unicode = "owné/🦄%\"\\"
      val configured = config.copy(users = config.users :+ config.users.head.copy(id = unicode, login = "retirement-unicode"))
      val storage = started(fixture, fixture.engine(), configured)
      storage.ingest(unicode, Fixtures.snapshot())
      val first = claimed(storage, unicode)
      assert(storage.publishProblems(first, rows(first)))
      val root = head(storage, first)
      val pins = addPins(storage, first, root, 27) + root
      val current = jobOf(storage, first.jobId)
      val queued = current.copy(state = JobState.Queued, fence = 9L, run = UUID.randomUUID(), until = None)
      val member = prospective(first.copy(fence = queued.fence, runId = queued.run), Some(root))
      val draft = PrepareDraft(first.sessionId, PrepareBinding.sizing, pins, Vector(MemberObligation(member, complete = true, retire = true)))
      val measured = PrepareBudget.measure(draft)
      val fits = if (json) Engines.Units.copy(rowJson = measured.rowJsonBytes.toInt) else Engines.Units.copy(bytes = measured.bytes)
      val short = if (json) fits.copy(rowJson = fits.rowJson - 1) else fits.copy(bytes = fits.bytes - 1)
      val from = load
      val (_, reservationMs) = timed {
        fails(StorageFailureClass.UnitTooLarge)(reserve(storage, short, member))
        reserve(storage, fits, member)
      }
      val fixed = PrepareBudget.measure(draft.copy(pins = Set.empty))
      val each = (measured.bytes - fixed.bytes) / pins.size
      val sampleMax = (UnitLimits.production.bytes - fixed.bytes) / each
      println(s"chronicle-clickhouse retirement ceiling: ${pins.size} pins, ${measured.rows} versions, ${measured.bytes} bytes, ${measured.rowJsonBytes} escaped line; fixed ${fixed.bytes} bytes plus $each per pin; sample production ceiling $sampleMax pins before timing; reservations $reservationMs ms (load $from to $load)")
      storage.writing(JobRows.put(_, queued))
      enroll(storage, member)
      val replacement = claimed(storage, unicode)
      assertEquals((replacement.fence, replacement.runId), (10L, queued.run))
      val wire = new RecordingWire(fixture.db.wire())
      val undersized = fixture.storage(fixture.over(_ => wire, short), configured, fixture.limits)
      val until = wire.requests.size
      val before = slots(fixture)
      fails(StorageFailureClass.UnitTooLarge)(undersized.publishProblems(replacement, rows(replacement)))
      assert(!wire.requests.drop(until).map(ClickHouseFixture.named).exists(name => name == "block" || name.startsWith("staged ")))
      assertEquals((slots(fixture), head(storage, first), tickets(storage, first)), (before, root, Vector.empty))
      val limited = fixture.storage(fixture.engine(fits), configured)
      assert(limited.publishProblems(replacement, rows(replacement)))
      assert(pins.forall(retired(limited, first, _)))
      assertEquals(effects(limited, member)._1, Some(head(limited, replacement)))
    }}
  }

  test("a failed exact run after a target round trip resumes its own checkpoints, takes no donor and does not finish its old member") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    storage.ingest(owner, Fixtures.snapshot())
    val donor = claimed(storage)
    val value = Json.obj("accepted" -> Json.fromString("mine"))
    def key(claim: Claim, stage: IndexingStage, window: Int): CheckpointKey = IndexCheckpoints.key(claim, stage, window, 0, "synthetic-policy", Json.fromInt(window))
      .copy(contentHash = Some(IndexCheckpoints.hash(Json.fromInt(window))))
    storage.checkpoint(donor, key(donor, IndexingStage.Annotation, 0), value)
    assert(storage.publishProblems(donor, rows(donor)))
    val root = head(storage, donor)
    val memberRun = reload(storage, donor)
    val member = enrolled(storage, memberRun, root)
    assertEquals(memberRun.targetEpoch, 0L)
    assertEquals(storage.windowWork(memberRun, key(memberRun, IndexingStage.Annotation, 0)), None)
    storage.checkpoint(memberRun, key(memberRun, IndexingStage.Embedding, 1), value)
    val job = jobOf(storage, memberRun.jobId)
    storage.writing { view =>
      JobRows.put(view, job.copy(state = JobState.Failed, until = None))
      view.put(TargetRow.row(owner -> OwnerTarget("profile-switched-away", 1L)))
    }
    storage.writing { view =>
      JobRows.put(view, job.copy(state = JobState.Queued, until = None))
      view.put(TargetRow.row(owner -> OwnerTarget(memberRun.profile, 2L)))
    }
    val retry = claimed(storage)
    assertEquals((retry.runId, retry.targetEpoch), (memberRun.runId, 2L))
    assertEquals(storage.windowWork(retry, key(retry, IndexingStage.Annotation, 0)), None)
    assertEquals(storage.windowWork(retry, key(retry, IndexingStage.Embedding, 1)), Some(WindowWork.Accepted(value)))
    assertEquals(storage.publishedContent(retry), None)
    assert(storage.publishProblems(retry, rows(retry)))
    assertEquals(effects(storage, member), (None, None))
    assert(!retired(storage, donor, root))
    val ordinary = reload(storage, retry)
    assertEquals(storage.windowWork(ordinary, key(ordinary, IndexingStage.Annotation, 0)), Some(WindowWork.Reused(value)))
    assert(storage.publishedContent(ordinary).nonEmpty)
  }}

  test("a newly added obligation or a rewritten part between prepare and switch cannot activate the old ticket") { ClickHouseFixture { fixture =>
    val (storage, first, prior) = initial(fixture)
    val replacement = reload(storage, first)
    val original = enrolled(storage, replacement, prior)
    val gate = new UnitGate
    val publishing = fixture.storage(fixture.engine(), config, fixture.limits, gate)
    val waiting = prospective(replacement.copy(runId = UUID.randomUUID()), Some(prior))
    beforeSwitch(gate) { enroll(storage, waiting); () }
    assert(!publishing.publishProblems(replacement, rows(replacement)))
    assertEquals((head(storage, first), effects(storage, original), effects(storage, waiting)), (prior, (None, None), (None, None)))
    val abandoned = tickets(storage, first).head
    beforeSwitch(gate) { storage.discardCheckpoints(replacement, IndexingStage.Embedding, 0); () }
    assert(!publishing.publishProblems(replacement, rows(replacement)))
    assertEquals((head(storage, first), effects(storage, original), effects(storage, waiting)), (prior, (None, None), (None, None)))
    assert(!retired(storage, first, prior))
    gate.before = _ => ()
    assert(publishing.publishProblems(replacement, rows(replacement)))
    val root = head(storage, first)
    assert(!gen(storage, first, root).activates(abandoned.binding.witness))
    assertEquals(effects(storage, original), (Some(root), Some(root)))
    assertEquals(effects(storage, waiting), (None, Some(root)))
  }}

  test("a reader already on its pin retains its whole page across activation and cleanup; a foreign pin and raw ranges stay") { ClickHouseFixture { fixture =>
    val (storage, first, prior) = initial(fixture)
    storage.ingest("b", Fixtures.snapshot())
    val unrelated = claimed(storage, "b")
    assert(storage.publishProblems(unrelated, rows(unrelated)))
    val foreign = head(storage, unrelated)
    val replacement = reload(storage, first)
    enrolled(storage, replacement, prior)
    val raw = revisionOf(storage, first.sessionId, first.revision)
    val rawSegments = segments(storage, first.sessionId, raw.epoch)
    val before = storage.pageChunks(owner, first.sessionId, 0, 100, None).chunks.toVector
    val (started, release) = (new CountDownLatch(1), new CountDownLatch(1))
    val (_, pending) = UploadHooks.started("old-pin") { storage.reading { view =>
      val pinned = pin(view, first, prior)
      val held = Generations.Held.version(owner, pinned, GenerationRows.Kind.Piece)
      started.countDown()
      Engines.await(release)
      Generations.chunks(view, held, 0, pinned.pieces.toLong, None)
    }}
    try {
      Engines.await(started)
      assert(storage.publishProblems(replacement, rows(replacement)))
      storage.retire(replacement)
    } finally release.countDown()
    assertEquals(UploadHooks.outcome(pending), before)
    assertEquals(intercept[DomainError](storage.reading(pin(_, first, prior))).code, "indexed-view-retired")
    assert(!retired(storage, unrelated, foreign))
    assertEquals(revisionOf(storage, first.sessionId, first.revision), raw)
    assertEquals(segments(storage, first.sessionId, raw.epoch), rawSegments)
    assertEquals(storage.pageChunks("b", unrelated.sessionId, 0, 100, None).total, 1)
  }}

  for (changed <- List("lease", "pin marker", "member marker")) {
    test(s"a preparation does not activate if its $changed is gone at the switch") { ClickHouseFixture { fixture =>
      val (storage, first, prior) = initial(fixture)
      val replacement = reload(storage, first)
      val member = enrolled(storage, replacement, prior)
      val gate = new UnitGate
      val publishing = fixture.storage(fixture.engine(), config, fixture.limits, gate)
      beforeSwitch(gate) {
        assert(guard(storage, first).nonEmpty)
        storage.writing { view =>
          changed match {
            case "lease" =>
              val job = JobRows.value(JobRows.kind, view.get(JobRows.kind.name, JobRows.kind.key(first.jobId)).get.body)
              JobRows.put(view, job.copy(until = Some(ClickHouseJobTimes.fromMillis(view.stamp))))
            case "pin marker" => view.delete(PinRetirement.name, PinRetirement.key(first.sessionId, prior))
            case _ =>
              val stored = CohortRows.member(view, member.ref).get
              view.put(CohortMemberRow.row(stored.copy(completion = MemberWitness.empty)))
          }
        }
      }
      assert(!publishing.publishProblems(replacement, rows(replacement)))
      val witness = tickets(storage, first).head.binding.witness
      assert(!gen(storage, first, witness.root).published)
      assertEquals((head(storage, first), effects(storage, member), retired(storage, first, prior)), (prior, (None, None), false))
      val reopened = fixture.storage()
      val job = jobOf(reopened, first.jobId)
      reopened.writing(JobRows.put(_, job.copy(state = JobState.Failed, until = None)))
      reopened.maintenance.sweepStaged.unsafeRunSync()
      assertEquals(tickets(reopened, first), Vector.empty)
      assert(!retired(reopened, first, prior))
    }}
  }

  test("raw purge erasure folds a conditional completion exactly once even without the live source") { ClickHouseFixture { fixture =>
    val (storage, first, prior) = initial(fixture)
    val replacement = reload(storage, first)
    val exact = enrolled(storage, replacement, prior)
    val obsolete = enrolled(storage, replacement.copy(runId = UUID.randomUUID()), prior)
    assert(storage.publishProblems(replacement, rows(replacement)))
    val root = head(storage, first)
    assertEquals(effects(storage, exact), (Some(root), Some(root)))
    assertEquals(effects(storage, obsolete), (None, Some(root)))
    assert(storage.mutations.mutate(owner)(_.purge(first.sessionId)))
    val firstStep = fixture.engine()
    assert(firstStep.write(RetirementCleanup.purgeStep(_, owner, first.sessionId)).unsafeRunSync())
    val reopened = fixture.engine()
    while (reopened.write(RetirementCleanup.purgeStep(_, owner, first.sessionId)).unsafeRunSync()) {}
    def counts(member: CohortMember): (Long, Long) = reopened.read { view =>
      val result = CohortRows.request(view, owner, member.ref.request).get
      assert(CohortRows.byRun(view, owner, member.job, member.run).isEmpty)
      (result.purgedComplete, result.purgedSuperseded)
    }.unsafeRunSync()
    assertEquals((counts(exact), counts(obsolete)), ((1L, 0L), (0L, 1L)))
    assertEquals((tickets(storage, first), guard(storage, first)), (Vector.empty, None))
    assert(gen(storage, first, root).published)
    storage.maintenance.deletePurged.unsafeRunSync()
    assertEquals((counts(exact), counts(obsolete)), ((1L, 0L), (0L, 1L)))
  }}

  test("an incremental parent cannot bypass retirement at start or after a qualifying member arrives at its switch") { ClickHouseFixture { fixture =>
    import PublicationFixtures.*
    val storage = started(fixture)
    val worker = (archive: SessionArchive) => ModelFixtures.worker(archive, new Scripted, new Vectors, config, new WorkerLog().logger)
    val receipt = storage.ingest(owner, request(long(150)))
    assert(worker(storage).once.unsafeRunSync())
    val initial = store(storage).headSnapshot(owner, receipt.sessionId)
    storage.ingest(owner, request(long(260), Some(initial.source), 1))
    val gate = new UnitGate
    val publishing = fixture.storage(fixture.engine(), config, fixture.limits, gate)
    val tested = new ForwardingArchive(storage) {
      override def publishProblems(claim: Claim, payload: ProblemRows): Boolean = {
        val parent = payload.parent.getOrElse(ClickHouseCohortRetirementTest.this.fail("the worker has a valid incremental parent"))
        val member = prospective(claim, Some(parent.generation))
        beforeSwitch(gate) { enroll(storage, member); () }
        assertEquals(intercept[DomainError](publishing.publishProblems(claim, payload)).code, "stale-claim")
        val after = slots(fixture)
        assertEquals(intercept[DomainError](publishing.publishProblems(claim, payload)).code, "stale-claim")
        assertEquals(slots(fixture), after)
        assertEquals(storage.publicationParent(claim), None)
        assert(!retired(storage, claim, parent.generation))
        assertEquals(effects(storage, member), (None, None))
        gate.before = _ => ()
        assert(publishing.publishProblems(claim, rows(claim)))
        assert(retired(storage, claim, parent.generation))
        true
      }
    }
    val published = worker(tested).once.unsafeRunSync()
    assert(published)
  }}

  test("bounded cleanup preserves a carried origin until the last version of its lineage is unlinked") { ClickHouseFixture { fixture =>
    import PublicationFixtures.*
    val storage = started(fixture)
    val worker = ModelFixtures.worker(storage, new Scripted, new Vectors, config, new WorkerLog().logger)
    val receipt = storage.ingest(owner, request(long(150)))
    assert(worker.once.unsafeRunSync())
    val first = source(storage, receipt.sessionId).published.get
    val snapshot = store(storage).headSnapshot(owner, receipt.sessionId)
    storage.ingest(owner, request(long(260), Some(snapshot.source), 1))
    assert(worker.once.unsafeRunSync())
    val second = source(storage, receipt.sessionId).published.get
    assertEquals((second.lineage, second.version), (first.lineage, 1))
    storage.ingest(owner, request(long(270), Some(snapshot.source), 2))
    val claim = claimed(storage)
    enrolled(storage, claim, second.generation)
    assert(storage.publishProblems(claim, rows(claim)))
    assert(retired(storage, claim, first.generation))
    assert(retired(storage, claim, second.generation))
    val ticket = tickets(storage, claim).head
    def versionsIn(store: ClickHouseStorage): Vector[PonyRow] = store.reading(_.range(LVerRow.kind.page(first.lineage)(None, 3)))
    val kind = BatchRow.kind
    def partsIn(store: ClickHouseStorage): Vector[PonyRow] = store.reading(_.range(kind.page(first.lineage)(None, 256)))
    val heldBatches = partsIn(storage)
    assert(heldBatches.exists(row => BatchRow.value(row).origin == first.generation))
    while (versionsIn(storage).size == 2) assert(storage.writing(RetirementCleanup.step(_, ticket, 1)))
    assertEquals(versionsIn(storage).size, 1)
    assertEquals(partsIn(storage), heldBatches)
    val reopened = fixture.storage()
    reopened.retire(claim)
    assert(versionsIn(reopened).isEmpty)
    assert(partsIn(reopened).isEmpty)
    assertEquals(reopened.pageChunks(owner, claim.sessionId, 0, 100, None).total, 1)
  }}
}
