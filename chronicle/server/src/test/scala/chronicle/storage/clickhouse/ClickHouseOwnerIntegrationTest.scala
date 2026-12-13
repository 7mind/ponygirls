package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import io.circe.parser.parse
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Clock
import java.util.UUID
import ponygirls.auth.AccountJson
import ponygirls.clickhouse.{Columns, Engines, Fault, FaultProxy, RecordingWire, Row, UnitLimits, WireRequest}

final class ClickHouseOwnerIntegrationTest extends munit.FunSuite {
  import ChronicleKinds.*
  import OwnerOperationChange.{Delete, Put}

  override val munitTimeout = ClickHouseAdapter.LegBound
  private val owner = "é/%\"\\\u0085😺" * 4
  private val login = "a"
  private val base = Fixtures.config()
  private val config = base.copy(users = base.users.map(user => if (user.login == login) user.copy(id = owner) else user))
  private val next = config.copy(annotation = config.annotation.copy(model = "owner-integration-next-model"))
  private val lease = 300

  private enum OperationKind { case Rebuild, MassRetry, Switch }
  private enum Axis { case Versions, Bytes, EscapedLine }
  private type Key = (String, String)
  private final case class Request(id: UUID, run: (Auth, Identity) => Result, stale: (Auth, Identity) => Result)

  private def auth(storage: ClickHouseStorage, deployed: Config): Auth = {
    val clock = Clock.systemUTC()
    Auth.over(storage.accounts, storage.mutations, deployed, new JobBudget(JobLimits.production, clock), clock)
  }
  private def start(storage: ClickHouseStorage, deployed: Config): Unit =
    storage.start(ArchiveDeclaration.of(deployed, IndexProfileCatalog.current(deployed)), _ => ())

  private def seed(storage: ClickHouseStorage, kind: OperationKind): IngestReceipt = {
    start(storage, config)
    val source = storage.ingest(owner, Fixtures.snapshot())
    def take(): Claim = storage.claim(storage.knownProfiles, ClaimScope.Owner(owner), lease).get
    val claim = take()
    assert(storage.publishProblems(claim, ProblemPublicationFixtures.oneProblem(claim)))
    if (kind != OperationKind.Rebuild) storage.mutations.mutate(owner)(_.retryJob(source.jobId))
    if (kind == OperationKind.MassRetry) storage.fail(take(), UnmatchedDecision.code, IndexingStage.Annotation)
    source
  }

  private def asked(kind: OperationKind, auth: Auth, as: Identity): Request = {
    val id = UUID.randomUUID()
    def envelope(operation: Operation): Request = Request(id,
      (auth, identity) => auth.mutate(identity, ClientEnvelope(id, operation)),
      (auth, identity) => auth.mutate(identity, ClientEnvelope(UUID.randomUUID(), operation)))
    kind match {
      case OperationKind.Rebuild =>
        val plan = auth.previewOwnerReindex(as)
        envelope(Operation.ApplyOwnerReindex(plan.targetProfile, plan.selectionHash, true))
      case OperationKind.MassRetry =>
        val plan = auth.previewMassRetry(as)
        envelope(Operation.ApplyMassRetry(plan.targetProfile, plan.selectionHash, true))
      case OperationKind.Switch =>
        val plan = auth.previewOwnerProfileSwitch(as)
        def apply(auth: Auth, as: Identity, request: UUID): Result = {
          auth.applyOwnerProfileSwitch(as, OwnerProfileSwitch.Apply(request, plan.targetProfile, plan.selectionHash), Vector(AccountJson.actor(as.user.id)))
          auth.receipt(as, request)
        }
        Request(id, (auth, as) => apply(auth, as, id), (auth, as) => apply(auth, as, UUID.randomUUID()))
    }
  }

  private def atBlock(wire: RecordingWire)(work: => Result): (Result, WireRequest) = {
    val offset = wire.commits.size
    val result = work
    val blocks = wire.commits.drop(offset)
    assertEquals(blocks.size, 1)
    result -> blocks.head
  }

  private def lines(block: WireRequest): Vector[String] = new String(block.body, UTF_8).linesIterator.toVector
  private def changes(block: WireRequest): Vector[(Key, OwnerOperationChange)] = lines(block).tail.map { line =>
    val row = parse(line).toOption.get.hcursor
    def text(field: String): String = row.get[String](field).toOption.get
    def array(field: String): Vector[String] = row.get[Vector[String]](field).toOption.get
    val kind = text("kind"); val key = text("key")
    val change = if (row.get[Int]("deleted").toOption.get == 1) Delete(kind, key)
      else Put(Row(kind, key, text("body"), Columns.empty.copy(s1 = text("s1"), s2 = text("s2"), a1 = array("a1"), a2 = array("a2"))))
    (kind -> key) -> change
  }
  private def escapedWidth(block: WireRequest): Int = lines(block).tail.map { line =>
    val slot = parse(line).toOption.get.hcursor.get[Long]("seq").toOption.get
    line.getBytes(UTF_8).length - slot.toString.length
  }.max

  private def refusal(expected: ponygirls.storage.StorageFailureClass)(work: => Any): Unit = {
    val failure = intercept[RuntimeException](work)
    assertEquals(StorageFailure.classOf(failure).flatMap(_.common), Some(expected))
  }
  private def unpublished(wire: RecordingWire, before: Int): Unit = {
    val inserted = wire.requests.drop(before).map(ClickHouseFixture.named).filter(name => name == "block" || name.startsWith("staged "))
    assertEquals(inserted, Nil)
  }
  private def recorded(fixture: ClickHouseFixture, deployed: Config, units: UnitLimits): (ClickHouseStorage, RecordingWire) = {
    val wire = new RecordingWire(fixture.db.wire())
    val limits = StorageLimits.of(Engines.config(fixture.db, units))
    fixture.storage(fixture.over(_ => wire, units), deployed, limits) -> wire
  }

  for (kind <- OperationKind.values; axis <- Axis.values) {
    val boundary = axis match {
      case Axis.EscapedLine => "checks the handler-and-fence escaped-line ceiling before sending a block"
      case _ => s"charges the actual final $axis with its receipt and sends no insert on overflow"
    }
    test(s"$kind through Auth $boundary") {
      ClickHouseFixture { fixture =>
        val (engine, sampleWire) = fixture.recorded()
        val seedStore = fixture.storage(engine, config)
        val source = seed(seedStore, kind)
        val deployed = if (kind == OperationKind.Switch) next else config
        val observer = fixture.storage(engine, deployed)
        if (deployed != config) start(observer, deployed)
        val originalAuth = auth(observer, deployed)
        val identity = originalAuth.browser(Fixtures.signIn(originalAuth, LoginRequest(login, "synthetic"))._2)
        val request = asked(kind, originalAuth, identity)
        val old = observer.reading { view =>
          val kinds = List(AccountFence, Target, Job, JobBy, JobSrc, JobQ, JobKey, Partial, Mutation, Reindex, ReindexLatest, CohortMember, CohortRun, CohortSource)
          kinds.flatMap(kind => view.range(kind.page()(None, 20))).map(row => (row.kind -> row.key) -> row).toMap
        }
        val (result, sample) = atBlock(sampleWire)(request.run(originalAuth, identity))
        val written = changes(sample)
        val receiptKey = Mutation.name -> Mutation.key(owner, request.id)
        assert(written.exists(_._1 == receiptKey))
        val withReceipt = OwnerOperationBudget.measure(written.iterator.map(_._2))
        val known = OwnerOperationBudget.measure(written.iterator.filterNot(_._1 == receiptKey).map(_._2))
        // Restore only the final keys that the calibration actually changed; the source and its pin were never rewritten.
        observer.writing { view => written.foreach { (key, _) =>
          old.get(key) match {
            case Some(row) => view.put(row)
            case None => view.delete(key._1, key._2)
          }
        }}
        val raw = Engines.Units
        val fit = axis match {
          case Axis.Versions => raw.copy(rows = withReceipt.rows.toInt)
          case Axis.Bytes => raw.copy(bytes = withReceipt.bytes)
          case Axis.EscapedLine => raw.copy(rowJson = known.rowJsonBytes.toInt)
        }
        val short = axis match {
          case Axis.Versions => fit.copy(rows = fit.rows - 1)
          case Axis.Bytes => fit.copy(bytes = fit.bytes - 1L)
          case Axis.EscapedLine => fit.copy(rowJson = fit.rowJson - 1)
        }
        def open(limits: UnitLimits): (Auth, RecordingWire) = {
          val (storage, wire) = recorded(fixture, deployed, limits)
          // Prove the serving layout on this handle before observing the apply's wire.
          storage.accounts.write(_.mutex(owner))
          auth(storage, deployed) -> wire
        }
        val pinned = observer.session(owner, source.sessionId).view
        def state() = (observer.reading { view =>
          val points = written.map(_._1) ++ Vector(Pub.name -> Pub.key(owner, source.sessionId), PubTag.name -> PubTag.key(owner, source.sessionId))
          val staging = view.range(SGen.page(source.jobId)(None, 10))
          (view.head, view.getAll(points, Nil).rows, staging)
        }, observer.pageChunks(owner, source.sessionId, 0, 10, Some(pinned)))
        val (small, smallWire) = open(short)
        val (enough, wire) = open(fit)
        val before = state()
        val offset = smallWire.requests.size
        axis match {
          case Axis.Versions | Axis.Bytes =>
            // The common engine failure proves that the handler's preflight passed without the receipt.
            val failed = intercept[ponygirls.storage.StorageFailure](request.run(small, identity))
            assertEquals(failed.failureClass, ponygirls.storage.StorageFailureClass.UnitTooLarge)
          case Axis.EscapedLine =>
            refusal(ponygirls.storage.StorageFailureClass.UnitTooLarge)(request.run(small, identity))
        }
        unpublished(smallWire, offset)
        assertEquals(state(), before)
        assertEquals(intercept[DomainError](originalAuth.receipt(identity, request.id)).code, "not-found")
        val (fitted, block) = atBlock(wire)(request.run(enough, identity))
        assertEquals(fitted, result)
        assertEquals(enough.receipt(identity, request.id), result)
        val charge = OwnerOperationBudget.measure(changes(block).iterator.map(_._2))
        assertEquals(charge, withReceipt)
        assertEquals(observer.pageChunks(owner, source.sessionId, 0, 10, Some(pinned)), before._2)
        println(s"ClickHouse Auth $kind $axis edge: ${charge.rows} versions / ${charge.bytes} measured bytes / ${escapedWidth(block)} actual escaped JSON bytes; ${known.rowJsonBytes} handler+fence ceiling; engine limits $fit")
      }
    }
  }

  for (kind <- List(OperationKind.Rebuild, OperationKind.MassRetry)) {
    test(s"$kind accepts two members and publishes a tagged replacement on the retirement fixture's engine") {
      ClickHouseFixture { fixture =>
        val origin = fixture.storage(fixture.engine(), config)
        val sources = Vector.fill(2)(seed(origin, kind))
        val pins = sources.map(source => source.sessionId -> origin.session(owner, source.sessionId).view).toMap
        val units = Engines.Units.copy(rows = ClickHouseAdapter.retirementUnitRows)
        val (executing, wire) = recorded(fixture, config, units)
        val signed = auth(executing, config)
        val identity = signed.browser(Fixtures.signIn(signed, LoginRequest(login, "synthetic"))._2)
        val request = asked(kind, signed, identity)
        val (_, accepted) = atBlock(wire)(request.run(signed, identity))
        assertEquals(signed.reindexStatus(identity, request.id).pending, 2L)
        val claim = origin.claim(origin.knownProfiles, ClaimScope.Owner(owner), lease).get
        val from = wire.commits.size
        assert(executing.publishProblems(claim, ProblemPublicationFixtures.oneProblem(claim)))
        assertEquals(signed.reindexStatus(identity, request.id).complete, 1L)
        assertEquals(intercept[DomainError](executing.pageChunks(owner, claim.sessionId, 0, 10, Some(pins(claim.sessionId)))).code, "indexed-view-retired")
        val peer = sources.map(_.sessionId).find(_ != claim.sessionId).get
        assert(executing.pageChunks(owner, peer, 0, 10, Some(pins(peer))).chunks.nonEmpty)
        val publication = Pub.name -> Pub.key(owner, claim.sessionId)
        val switches = wire.commits.drop(from).filter(block => changes(block).exists {
          case (key, Put(_)) => key == publication
          case _ => false
        })
        assertEquals(switches.size, 1)
        println(s"ClickHouse $kind retirement fixture (${units.rows} versions): two-member acceptance ${lines(accepted).size} versions, tagged switch ${lines(switches.head).size} versions")
      }
    }
  }

  test("Auth keeps stale rebuild and mass refusals with no cohort, and never keeps a stale switch") {
    for (kind <- OperationKind.values) ClickHouseFixture { fixture =>
      val (engine, wire) = fixture.recorded()
      val original = fixture.storage(engine, config)
      seed(original, kind)
      val deployed = if (kind == OperationKind.Switch) next else config
      val store = fixture.storage(engine, deployed)
      if (deployed != config) start(store, deployed)
      val signed = auth(store, deployed)
      val identity = signed.browser(Fixtures.signIn(signed, LoginRequest(login, "synthetic"))._2)
      val request = asked(kind, signed, identity)
      request.run(signed, identity)
      if (kind == OperationKind.Switch) {
        val count = wire.commits.size
        assertEquals(intercept[DomainError](request.stale(signed, identity)).code, "conflict")
        assertEquals(wire.commits.size, count)
      } else {
        val (result, block) = atBlock(wire)(request.stale(signed, identity))
        assertEquals(result.asInstanceOf[Result.Error].failure.code, "conflict")
        val rows = changes(block)
        val receipt = rows.collectFirst { case ((kind, key), _) if kind == Mutation.name => Stored.id(Mutation, Stored.parts(Mutation, key).last) }.get
        assertEquals(rows.map(_._1._1).toSet, Set(Mutation.name, AccountFence.name))
        assertEquals(signed.receipt(identity, receipt), result)
        assertEquals(intercept[DomainError](signed.reindexStatus(identity, receipt)).code, "not-found")
      }
    }
  }

  test("a direct rebuild's occupied id refuses a fresh browser selection without keeping a stale receipt") {
    ClickHouseFixture { fixture =>
      val (engine, wire) = fixture.recorded()
      val store = fixture.storage(engine, config)
      val source = seed(store, OperationKind.Rebuild)
      val signed = auth(store, config)
      val identity = signed.browser(Fixtures.signIn(signed, LoginRequest(login, "synthetic"))._2)
      val chosen = store.reindex.preview(owner)
      val request = UUID.randomUUID()
      val accepted = store.reindex(owner, request, chosen.targetProfile, chosen.selectionHash, true)
      val current = signed.previewOwnerReindex(identity)
      assertNotEquals(current.selectionHash, chosen.selectionHash)
      val target = Target.name -> Target.key(owner)
      val job = Job.name -> Job.key(source.jobId)
      def state() = (store.reading(_.getAll(List(target, job), Nil).rows), signed.reindexStatus(identity, request))
      val original = Operation.ApplyOwnerReindex(chosen.targetProfile, chosen.selectionHash, true)
      val collision = ClientEnvelope(request, Operation.ApplyOwnerReindex(current.targetProfile, current.selectionHash, true))
      val before = state()
      val offset = wire.requests.size
      assertEquals(intercept[DomainError](signed.mutate(identity, collision)).code, "conflict")
      unpublished(wire, offset)
      assertEquals(intercept[DomainError](signed.receipt(identity, request)).code, "not-found")
      assertEquals(state(), before)

      val stale = ClientEnvelope(UUID.randomUUID(), original)
      val refusal = signed.mutate(identity, stale).asInstanceOf[Result.Error]
      assertEquals(refusal.failure.code, "conflict")
      assertEquals(signed.receipt(identity, stale.requestId), refusal)
      assertEquals(intercept[DomainError](signed.reindexStatus(identity, stale.requestId)).code, "not-found")

      val recovered = signed.mutate(identity, ClientEnvelope(request, original)).asInstanceOf[Result.OwnerReindexed].result
      assertEquals((recovered.requestId, recovered.targetProfile, recovered.queued), (accepted.requestId, accepted.targetProfile, accepted.queued))
      assertEquals(state(), before)
    }
  }

  for (enclosingAttempt <- List(true, false)) {
    val behavior = if (enclosingAttempt) "an enclosing attempt keeps the preceding group" else "a handled collision leaves the writer able to keep a second receipt"
    test(s"an occupied rebuild receipt rolls back only its step: $behavior") {
      ClickHouseFixture { fixture =>
        val store = fixture.storage(fixture.engine(), config)
        seed(store, OperationKind.Rebuild)
        val chosen = store.reindex.preview(owner)
        val occupied = UUID.randomUUID()
        store.reindex(owner, occupied, chosen.targetProfile, chosen.selectionHash, true)
        val current = store.reindex.preview(owner)
        val before = store.reindex.status(owner, occupied)
        val kept = UUID.randomUUID()
        val abandoned = UUID.randomUUID()
        val followingGroup = UUID.randomUUID()
        val free = UUID.randomUUID()
        val response = Result.Mutation(MutationReceipt(free, "CreateGroup", Some(followingGroup)))

        store.mutations.mutate(owner) { unit =>
          unit.created(kept, "before the receipt")
          var collision = Option.empty[DomainError]
          def step(): Receipted = unit.receipted(occupied, current.selectionHash, None) {
            unit.created(abandoned, "inside the refused receipt")
            unit.attempt[Result] {
              unit.reindex(occupied, current.targetProfile, current.selectionHash, true)
              fail("an occupied rebuild id was accepted")
            } { case refusal: DomainError if refusal.code == "conflict" =>
              collision = Some(refusal)
              Result.Error(Failure(refusal.code, "handled inside the receipt"))
            }
          }
          if (enclosingAttempt) {
            val caught = unit.attempt[DomainError] { step(); fail("the conflicting receipt returned") } {
              case refusal: DomainError if refusal.code == "conflict" => refusal
            }
            assert(collision.exists(_ eq caught))
          } else {
            val caught = intercept[DomainError](step())
            assert(collision.exists(_ eq caught))
            assertEquals(unit.receipted(free, "another action", None) {
              unit.created(followingGroup, "after the refused receipt")
              response
            }, Receipted(response, false, None))
          }
        }
        val keptGroups = if (enclosingAttempt) Set(kept) else Set(kept, followingGroup)
        assertEquals(store.mutations.groups(owner).groups.map(_.id).toSet, keptGroups)
        assertEquals(intercept[DomainError](store.mutations.receipt(owner, occupied)).code, "not-found")
        assertEquals(store.reindex.status(owner, occupied), before)
        if (!enclosingAttempt) assertEquals(store.mutations.receipt(owner, free), response)
      }
    }
  }

  test("the real Auth call recovers a landed switch receipt after losing the commit reply") {
    ClickHouseFixture { fixture =>
      val original = fixture.storage(fixture.engine(), config)
      val source = seed(original, OperationKind.Switch)
      val observer = fixture.storage(fixture.engine(), next)
      start(observer, next)
      val observerAuth = auth(observer, next)
      val identity = observerAuth.browser(Fixtures.signIn(observerAuth, LoginRequest(login, "synthetic"))._2)
      val request = asked(OperationKind.Switch, observerAuth, identity)
      val (engine, proxy) = fixture.proxied()
      val calling = fixture.storage(engine, next)
      calling.accounts.write(_.mutex(owner))
      val caller = auth(calling, next)
      val head = observer.reading(_.head)
      proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => fixture.db.server.kill()))
      refusal(ponygirls.storage.StorageFailureClass.OutcomeUnknown)(request.run(caller, identity))
      fixture.db.server.start()
      assertEquals(observer.reading(_.head), head + 1L)
      val completed = observerAuth.receipt(identity, request.id)
      def job = observer.reading(view => JobRows.value(Job, view.get(Job.name, Job.key(source.jobId)).get.body))
      val ended = job
      assertEquals(ended.state, JobState.Failed)
      assertEquals(request.run(caller, identity), completed)
      assertEquals(job, ended)
      assertEquals(observer.reading(view => TargetRow.value(view.get(Target.name, Target.key(owner)).get)._2), OwnerTarget(next.profile, 1L))
    }
  }
}
