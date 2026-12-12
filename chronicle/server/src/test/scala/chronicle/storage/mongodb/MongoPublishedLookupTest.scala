package chronicle.storage.mongodb

import chronicle.*
import io.circe.Json
import java.time.Instant
import java.util.UUID
import ponygirls.mongodb.{Doc, WriteUnit}

/** Native decision proofs over stored revision bindings and published-generation metadata. Changing the owner's
  * target in a fixture is not a test of automatic retargeting. */
final class MongoPublishedLookupTest extends MongoCheckpointCases {
  import UnmatchedDecision.{Held as Evidence, Matched}

  private val spaced = config.copy(embedding = config.embedding.copy(revision = "another-space"))
  private def catalog(of: Config): IndexProfileCatalog = IndexProfileCatalog.current(of)
  private def input(label: String, carry: String): Json = Json.obj("source" -> Json.fromString(label), "carry" -> Json.fromString(carry))
  private def ask(claim: Claim, window: Int, in: Json): CheckpointKey = IndexCheckpoints.annotation(claim, window, in)
  private def missed(id: UUID, version: Option[Int], held: Evidence, matched: Matched, keyed: Boolean): WindowDecision =
    WindowDecision.Unmatched(UnmatchedDecision(id, version, held, matched, keyed))
  private def take(storage: MongoStorage): Claim = storage.claim(storage.knownProfiles, ClaimScope.Owner("a"), lease).getOrElse(fail("no job to claim"))

  private final class Scene(fixture: MongoFixture, limits: Limits) {
    val old = started(fixture, limits, UnitSeam.none)
    val next = fixture.storage(fixture.store(), spaced, limits, UnitSeam.none)
    Registry.register(next, catalog(spaced).profiles)
    val source = planted(old)

    def bound(held: Held): Held = old.reading { unit =>
      val stored = Content.revision(unit, held.job.source, held.job.revision).get
      val request = stored.request
      val claim = held.claim
      held.copy(claim = claim.copy(snapshot = request, revisionBinding = RevisionBinding.captured(stored.binding, stored.source, stored.revision, request, claim.messages)))
    }
    private def revised(unit: WriteUnit, revision: Int, of: String): Held = {
      if (revision > Sources.get(unit, source).get.head) {
        MongoPlanting.revision(unit, source, revision, ProblemPublicationFixtures.request(List(s"revision $revision")), None)
        Sources.advance(unit, source, revision)
      }
      claimed(unit, source, revision, of)
    }
    def original(revision: Int): Held = bound(old.writing(revised(_, revision, profile)))
    def under(of: Config, revision: Int): Held = bound(old.writing { unit =>
      val destination = catalog(of).preferred.profile
      Targets.put(unit, "a", OwnerTarget(destination, 0L))
      revised(unit, revision, destination)
    })
    def reader(revision: Int): Held = under(spaced, revision)
    def publication(job: StoredJob, version: Option[Int], precedes: Option[(UUID, UUID)], last: Option[Int], pointed: Boolean): UUID = old.writing { unit =>
      val id = UUID.randomUUID()
      val lineage = precedes.fold(id)(_._1)
      val cut = last.map { at =>
        val state = ProblemPassages.State.start(source, job.run)
        ProblemRows.Cut.json(ProblemRows.Cut(at, 1, state, 0L, new ProblemRows.Validation(source).snapshot, Vector(0L))).noSpaces
      }
      GenerationDocs.insert(unit, StoredGeneration(id, source, job.profile, GenerationRows.formats.head, Some(lineage), Some(job.run), version.map(_ => job.id), job.revision, 0, 0,
        version, precedes.map(_._2), retired = false, Some(Runs.root(id))), cut)
      if (pointed) Sources.publish(unit, source, Some(PublishedGeneration(id, job.revision, lineage, version.getOrElse(0))))
      id
    }
    def name(holder: Claim, key: CheckpointKey, donor: Claim, named: CheckpointKey, output: Json): Unit =
      old.writing(Work.inserting(StoredReference(Coordinates.of(holder, key), key.inputHash, IndexCheckpoints.hash(output), source,
        holder.profile, holder.revision, Coordinates.of(donor, named))).write)
  }

  test("a pointed singleton without a lineage uses its historical run's hashless decision, independent of the published flag") { MongoFixture { fixture =>
    val scene = new Scene(fixture, Limits.production); import scene.{old, next, source}
    val writer = scene.original(1)
    val in = input("body", "open passage")
    (0 to 1).foreach(window => old.checkpoint(writer.claim, ask(writer.claim, window, in).copy(contentHash = None), value(s"published $window")))
    val published = scene.publication(writer.job, None, None, None, pointed = true)
    replanted(old, writer.job)(job => job.copy(run = UUID.randomUUID(), fence = job.fence + 1))
    val reader = scene.reader(1).claim
    assertEquals(next.publishedContent(reader), Some(PublishedContent(published, 1, reader.messages.count)))
    for ((flag, window) <- List(true, false).zipWithIndex) {
      val key = ask(reader, window, in)
      assertEquals(next.windowDecision(reader, key, flag), WindowDecision.Reused(value(s"published $window")))
      val before = (kept(fixture), head(next))
      assertEquals(next.checkpoint(reader, key.copy(contentHash = None)), Some(value(s"published $window")))
      assertEquals(next.windowDecision(reader, key, !flag), WindowDecision.Accepted(value(s"published $window")))
      assertEquals((kept(fixture), head(next)), before)
    }
    assertEquals(hooks(next).references(reader.jobId, reader.runId), (0 to 1).map(window => (IndexingStage.Annotation, window, 0) -> (writer.job.id, window, 0)).toMap)
    // Logical purge wins even though both accepted and reusable work are still present physically.
    assert(next.mutations.mutate("a")(_.purge(source)))
    val purged = (kept(fixture), head(next))
    assert(purged._1.nonEmpty)
    val key = ask(reader, 0, in)
    assertEquals(List(code(next.checkpoint(reader, key)), code(next.windowWork(reader, key)), code(next.publishedContent(reader)),
      code(next.windowDecision(reader, key, true)), code(next.windowDecision(reader, key, false))), List.fill(5)("stale-claim"))
    assertEquals((kept(fixture), head(next)), purged)
  }}

  test("a published donor whose value changes before the reuse writer opens is corrupt and leaves no reference") { MongoFixture { fixture =>
    val scene = new Scene(fixture, Limits.production)
    val publishing = scene.original(1)
    val stored = decision(publishing.claim, 0).copy(contentHash = None)
    scene.old.checkpoint(publishing.claim, stored, value("published"))
    scene.publication(publishing.job, None, None, None, pointed = true)
    val reader = scene.reader(1).claim
    val gate = new UnitGate
    val process = fixture.storage(fixture.store(), spaced, Limits.production, gate)
    val chunk = Values.ofWork(Coordinates.of(publishing.claim, stored)).key(0)
    val before = (kept(fixture), head(process))
    val corrupted = Doc("_id" -> Doc.text(chunk), "text" -> Doc.text(value("altered").noSpaces))
    gate.before = name => if (name == Units.WindowDecision) {
      scene.old.writing(unit => Values.collection.in(unit).put(corrupted))
    }
    assertEquals(code(process.windowDecision(reader, decision(reader, 0), true)), "internal")
    assertEquals((kept(fixture), head(process)), (before._1.updated((Values.collection.name, chunk), corrupted), before._2 + 1))
  }}

  test("a lease that ends after the reuse writer reads its clock prevents a reference or head advance") { MongoFixture { fixture =>
    val scene = new Scene(fixture, Limits.production)
    val publishing = scene.original(1)
    scene.old.checkpoint(publishing.claim, decision(publishing.claim, 0), value("published"))
    scene.publication(publishing.job, Some(0), None, None, pointed = true)
    val reader = scene.reader(1)
    val gate = new UnitGate
    val process = fixture.storage(fixture.store(), spaced, Limits.production, gate)
    var ends = Option.empty[Instant]
    var judged = Option.empty[Instant]
    val before = (kept(fixture), head(process))
    gate.before = name => if (name == Units.WindowDecision) {
      ends = Some(scene.old.writing { unit =>
        val end = unit.now.plusSeconds(3)
        JobDocs.put(unit, reader.job.copy(until = Some(end)))
        end
      })
    }
    gate.timed = Some((name, now) => if (name == Units.WindowDecision) {
      judged = Some(now)
      while (!scene.old.reading(_.now).isAfter(ends.get)) Thread.sleep(50)
    })
    assertEquals(code(process.windowDecision(reader.claim, decision(reader.claim, 0), true)), "stale-claim")
    assert(judged.exists(_.isBefore(ends.get)), "the writer judged the claim before the lease ended")
    assertEquals((kept(fixture), head(process)), (before._1, before._2 + 1), "only shortening the lease advanced the head")
  }}

  test("a child governs from its parent's last window and names its ultimate donor; an incomplete chain governs nothing") { MongoFixture { fixture =>
    val scene = new Scene(fixture, Limits.production); import scene.{old, next}
    val root = scene.original(1)
    val in = input("body", "carry")
    val other = input("other body", "carry")
    old.checkpoint(root.claim, ask(root.claim, 0, in).copy(contentHash = None), value("root"))
    old.checkpoint(root.claim, ask(root.claim, 1, other), value("root at boundary"))
    old.checkpoint(root.claim, ask(root.claim, 2, in), value("named"))
    val rootId = scene.publication(root.job, Some(0), None, Some(1), pointed = true)
    val child = scene.original(2)
    old.checkpoint(child.claim, ask(child.claim, 0, in), value("child before cut"))
    scene.name(child.claim, ask(child.claim, 1, in), root.claim, ask(root.claim, 2, in), value("named"))
    old.checkpoint(child.claim, ask(child.claim, 3, in), value("child beyond cut"))
    val childId = scene.publication(child.job, Some(1), Some(rootId -> rootId), None, pointed = true)
    val reader = scene.reader(2).claim
    assertEquals(next.windowDecision(reader, ask(reader, 0, in), true), WindowDecision.Reused(value("root")))
    assertEquals(next.windowDecision(reader, ask(reader, 1, in), false), WindowDecision.Reused(value("named")))
    assertEquals(hooks(next).references(reader.jobId), Map((IndexingStage.Annotation, 0, 0) -> (root.job.id, 0, 0), (IndexingStage.Annotation, 1, 0) -> (root.job.id, 2, 0)))
    old.writing(GenerationDocs.delete(_, rootId))
    val before = (kept(fixture), head(next))
    assertEquals(next.windowDecision(reader, ask(reader, 3, in), true), missed(childId, None, Evidence.Nothing, Matched.Nothing, false))
    assertEquals((kept(fixture), head(next)), before)
  }}

  test("a replaced publication does not govern; expected miss evidence separates holder, named input and recorded output; selected values must hash to the output") { MongoFixture { fixture =>
    val scene = new Scene(fixture, Limits.production); import scene.{old, next}
    val a = scene.original(1)
    val in = input("body", "carry")
    val changed = input("body", "changed carry")
    val heldValue = value("earlier")
    (0 to 3).foreach(window => old.checkpoint(a.claim, ask(a.claim, window, if (window == 1) changed else in), heldValue))
    scene.publication(a.job, None, None, None, pointed = true)
    val b = scene.original(2)
    scene.name(b.claim, ask(b.claim, 0, changed), a.claim, ask(a.claim, 0, in), heldValue)
    scene.name(b.claim, ask(b.claim, 1, in), a.claim, ask(a.claim, 1, changed), heldValue)
    scene.name(b.claim, ask(b.claim, 2, in), a.claim, ask(a.claim, 2, in), value("forged output"))
    val corruptInput = input("body with corrupt output", "carry")
    val direct = ask(b.claim, 4, corruptInput)
    old.checkpoint(b.claim, direct, value("published"))
    old.checkpoint(b.claim, ask(b.claim, 5, changed), value("changed carry"))
    val elsewhere = scene.bound(claimed(old)).claim
    val unrelated = ask(elsewhere, 6, in)
    old.checkpoint(elsewhere, unrelated, heldValue)
    scene.name(b.claim, ask(b.claim, 6, in), elsewhere, unrelated, heldValue)
    val current = scene.publication(b.job, Some(0), None, None, pointed = true)
    val reader = scene.reader(3).claim // The revision is a replacement, not a continuation of b's epoch.
    assertEquals(next.publishedContent(reader), None)
    val before = (kept(fixture), head(next))
    val evidence = List((Evidence.Reference, Matched.Nothing, true), (Evidence.Reference, Matched.Input, true), (Evidence.Reference, Matched.Named, true),
      (Evidence.Nothing, Matched.Nothing, false))
    assertEquals(evidence.zipWithIndex.map { case ((held, matched, keyed), window) => next.windowDecision(reader, ask(reader, window, in), true) },
      evidence.map((held, matched, keyed) => missed(current, Some(0), held, matched, keyed)))
    assertEquals(next.windowDecision(reader, ask(reader, 5, in), true), missed(current, Some(0), Evidence.Own, Matched.Nothing, true))
    assertEquals(next.windowDecision(reader, ask(reader, 6, in), true), missed(current, Some(0), Evidence.Reference, Matched.Input, true))
    assertEquals((kept(fixture), head(next)), before)
    assertEquals(next.windowDecision(reader, ask(reader, 3, in), false), WindowDecision.Reused(heldValue))
    old.writing(unit => Values.collection.in(unit).put(Doc("_id" -> Doc.text(Values.ofWork(Coordinates.of(b.claim, direct)).key(0)), "text" -> Doc.text(value("altered").noSpaces))))
    val corrupt = (kept(fixture), head(next))
    assertEquals(code(next.windowDecision(reader, ask(reader, 4, corruptInput), true)), "internal")
    assertEquals((kept(fixture), head(next)), corrupt)
  }}

  test("fallback passes the first content page, skips part one and unverifiable foreign input, and keeps published-lineage rank over newer donors") { MongoFixture { fixture =>
    val production = Limits.production
    val limits = production.copy(jobs = production.jobs.copy(checkpoints = production.jobs.checkpoints.copy(candidates = 2)))
    val scene = new Scene(fixture, limits); import scene.{old, next}
    val prior = scene.original(1)
    val in = input("body", "carry")
    val wrong = input("body", "wrong carry")
    val content = Some(IndexCheckpoints.content(prior.claim.profile, in))
    old.checkpoint(prior.claim, ask(prior.claim, 0, in).copy(part = 1), value("not a decision"))
    old.checkpoint(prior.claim, ask(prior.claim, 1, wrong).copy(contentHash = content), value("forged"))
    old.checkpoint(prior.claim, ask(prior.claim, 2, in), value("published donor"))
    scene.publication(prior.job, Some(0), None, None, pointed = true)
    val later = scene.reader(2).claim
    next.checkpoint(later, ask(later, 0, in), value("later donor"))
    val reader = scene.reader(3).claim
    val key = ask(reader, 9, in)
    assertEquals(next.windowDecision(reader, key, false), WindowDecision.Reused(value("published donor")))
    assertEquals(hooks(next).references(reader.jobId, reader.runId), Map((IndexingStage.Annotation, 9, 0) -> (prior.job.id, 2, 0)))
  }}

  test("a publication of another annotation identity supplies neither expected windows nor fallback candidates") { MongoFixture { fixture =>
    val scene = new Scene(fixture, Limits.production); import scene.{old, next}
    val alienConfig = config.copy(annotation = config.annotation.copy(revision = "another-annotation"))
    val alien = fixture.storage(alienConfig)
    Registry.register(alien, catalog(alienConfig).profiles)
    val foreign = scene.under(alienConfig, 1)
    val in = input("body", "carry")
    val hash = IndexCheckpoints.content(catalog(spaced).preferred.profile, in)
    alien.checkpoint(foreign.claim, ask(foreign.claim, 0, in).copy(contentHash = Some(hash)), value("foreign"))
    scene.publication(foreign.job, None, None, None, pointed = true)
    val reader = scene.reader(1).claim
    val before = (kept(fixture), head(old))
    assertEquals(next.publishedContent(reader), None)
    for (flag <- List(true, false)) assertEquals(next.windowDecision(reader, ask(reader, 0, in), flag), WindowDecision.Undecided)
    assertEquals((kept(fixture), head(old)), before)
  }}

  test("a same-space publication is not expected even with the published flag; its root's reference ranks first by content") { MongoFixture { fixture =>
    val scene = new Scene(fixture, Limits.production); import scene.old
    val publisher = scene.original(1)
    val earlier = scene.original(2)
    val newer = scene.original(3)
    val in = input("body", "carry")
    val selected = ask(earlier.claim, 0, in)
    old.checkpoint(earlier.claim, selected, value("root-referred"))
    old.checkpoint(newer.claim, ask(newer.claim, 0, in), value("newer"))
    scene.name(publisher.claim, ask(publisher.claim, 0, in), earlier.claim, selected, value("root-referred"))
    scene.publication(publisher.job, None, None, None, pointed = true)
    val reader = scene.original(4).claim
    val request = ask(reader, 0, in)
    assertEquals(old.windowDecision(reader, request.copy(contentHash = None), true), WindowDecision.Undecided)
    assertEquals(old.windowDecision(reader, request, true), WindowDecision.Reused(value("root-referred")))
    assertEquals(hooks(old).references(reader.jobId, reader.runId), Map((IndexingStage.Annotation, 0, 0) -> (earlier.job.id, 0, 0)))
  }}

  for (mass <- List(false, true)) test(s"own work precedes ${if (mass) "mass-retry" else "rebuild"} isolation of its exact cohort run, not later runs of its job") { MongoFixture { fixture =>
    val storage = started(fixture)
    Registry.register(fixture.storage(spaced), catalog(spaced).profiles)
    val publication = new MongoPublicationHooks { protected def storage: MongoStorage = fixture.storage(config) }
    val receipt = storage.ingest("a", Fixtures.snapshot())
    val first = take(storage)
    storage.checkpoint(first, decision(first, 0), value("before cohort"))
    publication.storePublication(first, Nil)
    if (mass) {
      storage.mutations.mutate("a")(_.retryJob(receipt.jobId))
      storage.fail(take(storage), UnmatchedDecision.code, IndexingStage.Annotation)
      val plan = storage.mutations.massRetryPlan("a")(_ => ())
      val result = storage.mutations.mutate("a")(_.massRetry(UUID.randomUUID(), plan.targetProfile, plan.selectionHash, true))
      assertEquals(result.counts.renewed, 1L)
    } else {
      val plan = storage.reindex.preview("a")
      storage.reindex("a", UUID.randomUUID(), plan.targetProfile, plan.selectionHash, true)
    }
    val member = take(storage)
    val before = (kept(fixture), head(storage))
    for (flag <- List(true, false)) assertEquals(storage.windowDecision(member, decision(member, 0), flag), WindowDecision.Undecided)
    assertEquals(storage.publishedContent(member), None)
    assertEquals((kept(fixture), head(storage)), before)
    storage.checkpoint(member, decision(member, 0), value("own in cohort"))
    for (flag <- List(true, false)) assertEquals(storage.windowDecision(member, decision(member, 0), flag), WindowDecision.Accepted(value("own in cohort")))
    publication.storePublication(member, Nil)
    storage.mutations.mutate("a")(_.retryJob(receipt.jobId))
    val later = take(storage)
    assertEquals(later.jobId, member.jobId)
    assertNotEquals(later.runId, member.runId)
    assertEquals(storage.windowDecision(later, decision(later, 0), true), WindowDecision.Reused(value("own in cohort")))
    assert(storage.publishedContent(later).nonEmpty)
  }}
}
