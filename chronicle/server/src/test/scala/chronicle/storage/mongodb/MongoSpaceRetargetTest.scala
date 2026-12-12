package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.{JobState, Scope}
import io.circe.Json
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{ServerSuite, WriteUnit}
import ponygirls.storage.{StorageFailure as CommonFailure, StorageFailureClass as CommonClass}
import scala.concurrent.duration.*

final class MongoSpaceRetargetTest extends munit.FunSuite {
  private def declaration(config: Config): ArchiveDeclaration = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
  private def token(label: String): ConfiguredToken = ConfiguredToken(UUID.randomUUID(), "a", label, List(Scope.Read), false, Wire.hash(label))
  private def withToken(declared: ArchiveDeclaration, token: ConfiguredToken): ArchiveDeclaration = new ArchiveDeclaration {
    def users: List[DeclaredUser] = declared.users
    def profiles: IndexProfileCatalog = declared.profiles
    def accountsEnabled: Boolean = declared.accountsEnabled
    def tokens: List[ConfiguredToken] = List(token)
  }
  private def started(fixture: MongoFixture, config: Config): MongoStorage = {
    val storage = fixture.storage(config)
    storage.start(declaration(config), _ => ())
    storage
  }
  private def claim(storage: MongoStorage, owner: String): Claim = storage.claim(storage.knownProfiles, ClaimScope.Owner(owner), 300).get
  private def state(fixture: MongoFixture, storage: MongoStorage): (Long, Map[String, Vector[BsonDocument]]) =
    storage.reading(_.head) -> fixture.collections.filterNot(_.startsWith("system.")).iterator.map(name => name -> fixture.db.rows(name)).toMap

  private def changedRows(before: Map[String, Vector[BsonDocument]], after: Map[String, Vector[BsonDocument]]): Int =
    after.iterator.map { (name, rows) =>
      val old = before(name).iterator.map(row => row.get("_id") -> row).toMap
      val current = rows.iterator.map(row => row.get("_id") -> row).toMap
      (old.keySet ++ current.keySet).count(id => old.get(id) != current.get(id))
    }.sum

  private trait InstallSeam extends UnitSeam {
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
    def left(name: String): Unit = ()
    def part(part: StagedPart): Unit = ()
  }

  private def process(fixture: MongoFixture, config: Config, bounds: UnitBounds, seam: UnitSeam): MongoStorage = {
    val runtime = ServerSuite.Limits.copy(unitDocuments = bounds.documents, unitIndexEntries = bounds.indexEntries)
    fixture.storage(fixture.db.store(runtime), config, Limits.production.copy(unit = bounds), seam)
  }

  test("a start of another space takes a running head's place with a new run, and its old process cannot renew it") { MongoFixture { fixture =>
    val first = Fixtures.config()
    val old = started(fixture, first)
    val receipt = old.ingest("a", Fixtures.snapshot())
    val donor = claim(old, "a")
    val input = Json.obj("source" -> Json.fromString("same input"), "carry" -> Json.fromString("the same prior decision"))
    val key = IndexCheckpoints.annotation(donor, 0, input).copy(contentHash = None)
    old.checkpoint(donor, key, Json.fromString("first answer"))
    val next = EmbeddingSpaceCases.space(first, "space-2")
    val moved = started(fixture, next)
    assert(!old.renew(donor, 300))
    assertEquals(intercept[DomainError](old.checkpoint(donor, key)).code, "stale-claim")
    val successor = claim(moved, "a")
    assertEquals((successor.sessionId, successor.profile), (receipt.sessionId, next.profile))
    assertEquals(moved.reading(JobDocs.get(_, donor.jobId)).map(_.state), Some(JobState.Failed))
    val third = started(fixture, EmbeddingSpaceCases.space(first, "space-3"))
    val taking = claim(third, "a")
    assertEquals(third.reading(ContinuedRuns.live), Map((taking.jobId, taking.runId) -> (successor.jobId, successor.runId),
      (successor.jobId, successor.runId) -> (donor.jobId, donor.runId)))
    // The test plants a damaged link at the far end. A failed look-up must terminate rather than revisit the claim.
    third.writing(ContinuedRuns.link(receipt.sessionId, donor.jobId -> donor.runId, taking.jobId -> taking.runId).write)
    val noKey = IndexCheckpoints.annotation(taking, 1, input).copy(contentHash = None)
    val before = third.reading(_.head)
    assertEquals(third.windowDecision(taking, noKey, false), WindowDecision.Undecided)
    assertEquals(third.reading(_.head), before)
    val takingKey = IndexCheckpoints.annotation(taking, 0, input).copy(contentHash = None)
    assertEquals(third.windowDecision(taking, takingKey, true), WindowDecision.Undecided)
    assertEquals(third.windowDecision(taking, takingKey, false), WindowDecision.Reused(Json.fromString("first answer")))
    assertEquals(third.windowDecision(taking, takingKey, false), WindowDecision.Accepted(Json.fromString("first answer")))
    assertEquals(third.reading(_.head), before + 1)
  }}

  test("a bulk retry's older window scope is cleared on retarget, and deferred and legacy work cannot remove the returned run's answer") { MongoFixture { fixture =>
    val first = Fixtures.config()
    val next = EmbeddingSpaceCases.space(first, "space-2")
    val checkpoints = CheckpointLimits.production.copy(valueChunks = 2, superseded = 3)
    val limits = Limits.production.copy(jobs = Limits.production.jobs.copy(checkpoints = checkpoints))
    def start(of: Config): MongoStorage = {
      val storage = fixture.storage(fixture.store(), of, limits, UnitSeam.none)
      storage.start(declaration(of), _ => ())
      storage
    }
    val old = start(first)
    val receipt = old.ingest("a", Fixtures.snapshot())
    old.writing { unit => JobDocs.put(unit, JobDocs.get(unit, receipt.jobId).get.copy(attempts = Jobs.attemptLimit - 1)) }
    val view = new MongoContractStore(first, fixture)
    val failed = claim(old, "a")
    EmbeddingSpaceCases.chain(view, failed)
    old.fail(failed, "model-http", IndexingStage.Annotation)
    assertEquals(view.retryFailed("a"), 1L)
    val retry = claim(old, "a")
    val key = IndexCheckpoints.annotation(retry, 0, Json.obj())
    assertEquals(old.loadPartial(retry, key), PartialLoad.Missing(0))
    val attempt = old.reserveAnnotation(retry, key, false) match {
      case AnnotationReservation.Reserved(value) => value
      case refused => fail(s"retry reservation: $refused")
    }
    val decision = ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(1, 0), false, "retry answer", Nil)))
    val partial = AnnotationPartial(decision, 2, 1, 1, Vector(1), UUID.randomUUID())
    old.continueAnnotation(retry, key, attempt, partial)
    assertEquals(view.partials(retry.jobId).size, 2)
    val annotations = fixture.db.rows(Attempts.collection.name)
    val moved = start(next)
    assertEquals(moved.reading(SpaceChanges.all).last.chainsDropped, 2)
    assertEquals(view.partials(retry.jobId).size, 1)
    assert(moved.reading(EndedWindows.present))
    // Models the old on-disk ticket, which has no run/epoch qualifier. While an exact drain still has work, it
    // must not be allowed to name the ID the return will activate.
    val ticket = StoredLeftover(retry.jobId, Vector(retry.jobId))
    moved.writing(WindowLeftovers.inserting(ticket).write)
    val returned = start(first)
    val taken = claim(returned, "a")
    assertEquals(taken.jobId, retry.jobId)
    assertNotEquals(taken.runId, retry.runId)
    val taking = IndexCheckpoints.annotation(taken, 0, Json.obj())
    assertEquals(returned.loadPartial(taken, taking), PartialLoad.Missing(0))
    val reservation = returned.reserveAnnotation(taken, taking, false) match {
      case AnnotationReservation.Reserved(value) => value
      case refused => fail(s"return reservation: $refused")
    }
    returned.continueAnnotation(taken, taking, reservation, partial)
    val resumed = returned.loadPartial(taken, taking)
    assert(resumed.isInstanceOf[PartialLoad.Found])
    while (returned.clearEnded()) {}
    assertEquals(returned.loadPartial(taken, taking), resumed)
    assertEquals(view.partials(taken.jobId).size, 1)
    assert(annotations.toSet.subsetOf(fixture.db.rows(Attempts.collection.name).toSet))
    assertEquals(fixture.db.rows(Values.collection.name).size, 1)
  }}

  test("the job matrix uses the old heads and refiles only matching earlier publications as bulk") { MongoFixture { fixture =>
    import ArchiveStateFixtures.{answered, question, revision, source}
    import EmbeddingSpaceCases.{ended, failed, headJob, kept, space, target}
    val first = Fixtures.config()
    val s = new MongoContractStore(first, fixture)
    s.lifecycle.start(s.declaration(first), _ => ())
    def queued(owner: String) = s.archive.ingest(owner, revision(source(), 0, question))
    def taken(owner: String) = s.archive.claim(Set(first.profile), ClaimScope.Owner(owner), 300).get
    val complete = queued("a")
    s.storePublication(taken("a"), Nil)
    val refailed = queued("a")
    s.storePublication(taken("a"), Nil)
    s.retry(refailed.jobId)
    failed(s, "a", refailed.jobId, "model-timeout")
    val olderIdentity = source()
    val older = s.archive.ingest("a", revision(olderIdentity, 0, question))
    failed(s, "a", older.jobId, "model-http")
    val aheadIdentity = source()
    val ahead = s.archive.ingest("a", revision(aheadIdentity, 0, question))
    s.storePublication(taken("a"), Nil)
    val nonheadIdentity = source()
    val nonhead = s.archive.ingest("a", revision(nonheadIdentity, 0, question))
    val nonheadLease = taken("a")
    assertEquals(nonheadLease.jobId, nonhead.jobId)
    val head = s.archive.ingest("a", revision(nonheadIdentity, 1, answered))
    val olderHead = s.archive.ingest("a", revision(olderIdentity, 1, answered))
    val aheadHead = s.archive.ingest("a", revision(aheadIdentity, 1, answered))
    val broken = queued("b")
    failed(s, "b", broken.jobId, "model-http")
    val held = queued("c")
    s.plant(held.jobId)(row => row.copy(until = Some(s.now.plusSeconds(600)), consecutive = 2, total = Some(150)))
    s.chooseIndexing("c", false)
    val endedJobs = List(nonhead, head, olderHead, aheadHead, held)
    val rows = endedJobs.map(job => job.jobId -> (s.queueRow(job.jobId), s.run(job.jobId))).toMap
    val untouched = List(complete, older, ahead).map(job => job.jobId -> kept(s, job.jobId)).toMap
    val brokenRun = s.run(broken.jobId)
    val oldFailure = s.job(broken.jobId)
    val next = space(first, "matrix-space").copy(users = first.users.map(user => if (user.id == "b") user.copy(enabled = false) else user))
    val changed = s.under(next)
    assertEquals(List("a", "b", "c").map(target(changed, _)), List.fill(3)(next.profile -> 1L))
    endedJobs.foreach { job => val (row, run) = rows(job.jobId); ended(changed, job.jobId, row, run) }
    assert(!s.archive.renew(nonheadLease, 300))
    assertEquals(untouched.keys.map(job => job -> kept(changed, job)).toMap, untouched)
    assertNotEquals(changed.run(broken.jobId), brokenRun)
    def successor(session: UUID): UUID = headJob(changed, session, next.profile).get
    val carried = successor(broken.sessionId)
    assertEquals(changed.job(carried), oldFailure)
    assertEquals(changed.continuations(carried -> changed.run(carried)), broken.jobId -> brokenRun)
    val completeJob = successor(complete.sessionId)
    val refailedJob = successor(refailed.sessionId)
    val aheadJob = successor(aheadHead.sessionId)
    assertEquals(List(completeJob, refailedJob, aheadJob).map(changed.queueRow(_).bulk), List(Some(true), Some(true), Some(false)))
    assert(!changed.continuations.contains(completeJob -> changed.run(completeJob)))
    assertEquals(changed.lifecycle.reseedClaimOrder(), ClaimOrderReseed(6, 3))
    assertEquals(changed.queueRow(aheadJob).bulk, Some(true))
    changed.plant(aheadJob)(_.copy(bulk = None))
    val repaired = changed.under(next)
    assertEquals(repaired.queueRow(aheadJob).bulk, Some(true))
    val record = repaired.spaceChanges.head
    assertEquals((record.jobsEnded, record.jobsQueued, record.failuresCarried, record.runsContinued), (5, 6, 1, 6))
    assertEquals(repaired.spaceChanges.size, 1)
  }}

  test("the Complete job of a head last published under an incompatible annotation identity gets no backfill") { MongoFixture { fixture =>
    import EmbeddingSpaceCases.{annotated, jobs, kept, space}
    val first = Fixtures.config()
    val s = new MongoContractStore(first, fixture)
    s.lifecycle.start(s.declaration(first), _ => ())
    val receipt = s.archive.ingest("a", Fixtures.snapshot())
    def publish(of: ContractStore): UUID = {
      val claim = of.archive.claim(Set(of.config.profile), ClaimScope.Owner("a"), 300).get
      of.storePublication(claim, Nil)
      claim.jobId
    }
    assertEquals(publish(s), receipt.jobId)
    val alien = s.under(annotated(first, "incompatible-annotation"))
    alien.rebuild("a")
    val published = publish(alien)
    s.retarget("a", first.profile)
    val before = List(receipt.jobId, published).map(kept(s, _))
    val next = s.under(space(first, "no-backfill"))
    assertEquals(jobs(next, receipt.sessionId).values.toSet, Set(receipt.jobId, published))
    assertEquals(List(receipt.jobId, published).map(kept(next, _)), before)
    assertEquals(next.archive.claim(Set(next.config.profile), ClaimScope.Owner("a"), 300), None)
    assertEquals(next.archive.session("a", receipt.sessionId).indexedRevision, Some(1))
  }}

  test("widths follow the vectors stored by real publications across a resize and return") { MongoFixture { fixture =>
    import EmbeddingSpaceCases.{headJob, space}
    val first = Fixtures.config()
    val old = new MongoContractStore(first, fixture)
    old.lifecycle.start(old.declaration(first), _ => ())
    val receipt = old.archive.ingest("a", Fixtures.snapshot())
    def publish(store: ContractStore, width: Int): Unit = {
      val taken = store.archive.claim(Set(store.config.profile), ClaimScope.Owner("a"), 300).get
      assertEquals(taken.sessionId, receipt.sessionId)
      val pieces = Fragments.split(taken.messages.decoded).map(chunk => IndexedChunk(chunk.copy(sessionId = taken.sessionId, summary = "stored answer"), List.fill(width)(1.0)))
      assert(pieces.nonEmpty)
      assert(store.archive.publish(taken, pieces))
      store.archive.retire(taken)
      assertEquals(store.vectorWidths(receipt.sessionId), Set(width))
    }
    publish(old, 3)
    val next = old.under(space(first, "space-width-4", 4))
    assertEquals(next.vectorWidths(receipt.sessionId), Set(3), "installation preserves the held vectors")
    publish(next, 4)
    val back = next.under(first)
    assertEquals(back.vectorWidths(receipt.sessionId), Set(4))
    assertEquals(headJob(back, receipt.sessionId, first.profile), Some(receipt.jobId))
    publish(back, 3)
  }}

  private def boundary(rotate: Boolean): Unit = MongoFixture { fixture =>
    val first = Fixtures.config()
    val managed = token("boundary-install")
    val old = started(fixture, first)
    if (rotate) old.start(withToken(declaration(first), managed.copy(hash = Wire.hash("previous secret"))), _ => ())
    val heads = List("a", "b").map(owner => old.ingest(owner, Fixtures.snapshot()))
    val a = claim(old, "a")
    EmbeddingSpaceCases.chain(new MongoContractStore(first, fixture), a)
    val unregistered = OwnerTarget("unknown-to-the-registry", 7L)
    old.writing(Targets.put(_, "c", unregistered))
    val next = EmbeddingSpaceCases.space(first, "space-2")
    val supplied = withToken(declaration(next), managed)
    // Two heads at (3,13), two targets, two registry rows, a record, a window and its chunk, and an indexed token.
    val fit = UnitBounds(14, if (rotate) 37 else 36)
    val before = state(fixture, old)
    List(fit.copy(documents = fit.documents - 1), fit.copy(indexEntries = fit.indexEntries - 1)).foreach { bounds =>
      val storage = process(fixture, next, bounds, UnitSeam.none)
      val refusal = intercept[CommonFailure](storage.start(supplied, _ => ()))
      assertEquals(refusal.failureClass, CommonClass.UnitTooLarge)
      assertEquals(state(fixture, old), before)
    }
    val storage = process(fixture, next, fit, UnitSeam.none)
    val log = new StatementLog(fixture)
    val start = System.nanoTime()
    val statements = try log.during(storage.start(supplied, _ => ())) finally log.close()
    val elapsed = (System.nanoTime() - start).nanos.toMillis
    val after = state(fixture, storage)
    assertEquals(after._1, before._1 + 1)
    val changed = changedRows(before._2, after._2)
    assertEquals(changed, fit.documents + 1, "the runtime also writes its own fence document")
    assertEquals(storage.reading(Targets.get(_, "c")), Some(unregistered))
    assertEquals(storage.reading(ContinuedRuns.live).values.map(_._1).toSet, heads.map(_.jobId).toSet)
    assertEquals(storage.reading(SpaceChanges.all).last.chainsDropped, 1)
    assertEquals(fixture.db.rows(Windows.collection.name), Vector.empty)
    assertEquals(fixture.db.rows(Values.collection.name), Vector.empty)
    assertEquals(fixture.db.rows("ponygirls_account_tokens").map(row => row.getString("_id").getValue -> row.getString("digest").getValue),
      Vector(managed.id.toString -> managed.hash))
    val profile = fixture.db.rows("system.profile")
    def recorded(field: String): Long = profile.iterator.flatMap(row => Option(row.get(field)).map(_.asNumber.longValue)).sum
    println(s"chronicle-mongodb retarget with account token (rotation=$rotate): $changed changed rows including the fence, ${fit.indexEntries} admitted index entries, $elapsed ms with profiling, ${recorded("keysInserted")} keys inserted and ${recorded("keysDeleted")} deleted")
    assertEquals(statements.count(statement => statement.collection == "ponygirls_store" && statement.operation == "findAndModify"), 1)
  }

  test("the two-owner install and a managed token fit together at the boundary, not one document or entry over it") {
    boundary(rotate = false)
  }

  test("rotating a managed token under the same ID spends one more index entry in the retarget unit") {
    boundary(rotate = true)
  }

  test("a retarget plan crosses read pages without splitting the install or omitting any head") { MongoFixture { fixture =>
    val first = Fixtures.config()
    val old = started(fixture, first)
    val next = EmbeddingSpaceCases.space(first, "paged-space")
    val count = 640
    val sample = Fixtures.snapshot()
    old.writing { unit =>
      List("b", "c").foreach(owner => Targets.put(unit, owner, OwnerTarget(s"unknown-$owner", 0L)))
      (0 until count).foreach { _ =>
        val id = UUID.randomUUID()
        MongoPlanting.source(unit, id, "a", 1, sample, tombstone = false, None)
        MongoPlanting.revision(unit, id, 1, sample, None)
        JobDocs.queued(unit, StoredJob(UUID.randomUUID(), id, "a", 1, first.profile, JobState.Queued, 0L, UUID.randomUUID(), 0, None, None,
          None, 0, None, 0L, 0L, Some(unit.now), Some(false), 0, 0L))
      }
    }
    val before = state(fixture, old)
    var began = 0L
    var elapsed = 0L
    val measure = new InstallSeam {
      override def archiveInstallation[A](work: WriteUnit => A): WriteUnit => A = unit => {
        began = System.nanoTime()
        work(unit)
      }
      override def archiveInstalled(): Unit = elapsed = (System.nanoTime() - began).nanos.toMillis
    }
    val storage = process(fixture, next, UnitBounds.production, measure)
    storage.start(declaration(next), _ => ())
    val after = state(fixture, storage)
    assertEquals(after._1, before._1 + 1)
    val changed = changedRows(before._2, after._2)
    assertEquals(changed, count * 3 + 4 + 1, "the runtime also writes its own fence document")
    val jobs = storage.reading(unit => JobDocs.read(unit, JobDocs.owned(Seq("a"))))
    assertEquals(jobs.count(job => job.state == JobState.Queued && job.profile == next.profile), count)
    assertEquals(jobs.count(job => job.state == JobState.Failed && job.profile == first.profile), count)
    assertEquals(fixture.db.rows(ContinuedRuns.collection.name).size, count)
    println(s"chronicle-mongodb retarget with $count queued heads: $changed changed rows including the fence, ${count * 13 + 4} calculated index entries, $elapsed ms through commit")
  }}

  test("the install can expire after its writes without publishing any of them") { MongoFixture { fixture =>
    val first = Fixtures.config()
    val old = started(fixture, first)
    old.ingest("a", Fixtures.snapshot())
    val next = EmbeddingSpaceCases.space(first, "deadline-space")
    val bound = 1.second
    var reached = false
    val seam = new InstallSeam {
      override def archiveInstallation[A](work: WriteUnit => A): WriteUnit => A = unit => {
        val result = work(unit)
        reached = true
        Thread.sleep(bound.toMillis)
        result
      }
    }
    val storage = fixture.storage(fixture.db.store(ServerSuite.Limits.copy(unit = bound)), next, Limits.production, seam)
    val before = state(fixture, old)
    val refused = intercept[StorageFailure](storage.start(declaration(next), _ => ()))
    assert(reached, "the deadline expired after the switch wrote and before commit")
    assertEquals(refused.failureClass, StorageFailureClass.DeadlineExceeded)
    assertEquals(state(fixture, old), before)
  }}

  test("a competing start, a refused commit, and a lost committed reply keep exactly the winning install") { MongoFixture { fixture =>
    val first = Fixtures.config()
    val old = started(fixture, first)
    old.ingest("a", Fixtures.snapshot())
    val second = EmbeddingSpaceCases.space(first, "space-2")
    val third = EmbeddingSpaceCases.space(first, "space-3")
    val supplied = withToken(declaration(third), token("switch-install"))
    var compete = false
    var refuse = false
    var lose = false
    val winner = fixture.storage(second)
    final class Refused extends RuntimeException
    val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new IllegalStateException("lost install reply"))
    val seam = new InstallSeam {
      override def archiveInstallation[A](work: WriteUnit => A): WriteUnit => A = unit => {
        if (compete) {
          val _ = unit.head
          winner.start(declaration(second), _ => ())
        }
        val result = work(unit)
        if (refuse) throw new Refused
        result
      }
      override def archiveInstalled(): Unit = if (lose) throw lost
    }
    val storage = process(fixture, third, UnitBounds.production, seam)
    val before = state(fixture, old)
    refuse = true
    intercept[Refused](storage.start(supplied, _ => ()))
    assertEquals(state(fixture, old), before)
    refuse = false
    compete = true
    assertEquals(intercept[CommonFailure](storage.start(supplied, _ => ())).failureClass, CommonClass.ConflictWithWriter)
    compete = false
    val winning = state(fixture, winner)
    assertEquals(winning._1, before._1 + 1)
    assertEquals(storage.reading(SpaceChanges.all).map(_.profile), List(second.profile))
    assertEquals(storage.reading(Registry.get(_, third.profile)), None)
    lose = true
    assertEquals(intercept[StorageFailure](storage.start(supplied, _ => ())), lost)
    lose = false
    val committed = state(fixture, storage)
    assertEquals(committed._1, winning._1 + 1)
    assertEquals(storage.reading(SpaceChanges.all).map(_.profile), List(second.profile, third.profile))
    assertEquals(storage.reading(ContinuedRuns.live).size, 2)
    assertEquals(fixture.db.rows("ponygirls_account_tokens").size, 1)
    storage.start(supplied, _ => ())
    assertEquals(state(fixture, storage), committed)
  }}
}
