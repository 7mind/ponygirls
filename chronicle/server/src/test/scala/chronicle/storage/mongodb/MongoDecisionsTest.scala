package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, WriteUnit}

/** Native cases of the registry-activated decision rule, including states not reachable through MongoDB start yet.
  * PublishedDecisionContract remains unregistered until start can retarget owners. */
final class MongoDecisionsTest extends MongoCheckpointCases {
  /** The suite's configuration under another embedding space of its annotation identity, and under another
    * annotation identity on its embedding space: each declares one profile, as every configuration does. */
  private val spaced: Config = config.copy(embedding = config.embedding.copy(revision = "another-space"))
  private val annotated: Config = config.copy(annotation = config.annotation.copy(model = "another-annotation-model"))
  private def profileOf(of: Config): IndexProfile = IndexProfileCatalog.current(of).preferred
  /** A storage of a process of `of` on the fixture's database, started: its start registers its profile and its
    * embedding space, and retargets nobody on this store. */
  private def deployed(fixture: MongoFixture, of: Config): MongoStorage = {
    val storage = fixture.storage(fixture.store(), of, Limits.production, UnitSeam.none)
    storage.start(declared(of), _ => ())
    storage
  }
  private val noDecision = DomainError("internal", "a window's decision is read by a decision's key")
  private def unmatched(generation: UUID, version: Option[Int], held: UnmatchedDecision.Held, matched: UnmatchedDecision.Matched, keyed: Boolean): WindowDecision =
    WindowDecision.Unmatched(UnmatchedDecision(generation, version, held, matched, keyed))
  private def register(storage: MongoStorage, of: Config): Unit = Registry.register(storage, IndexProfileCatalog.current(of).profiles)
  private def references(storage: MongoStorage, job: UUID): Vector[StoredReference] =
    storage.reading(unit => Work.collection.in(unit).all(Work.ofJob(job)).map(Work.work).collect { case reference: StoredReference => reference })
  private def registered(of: IndexProfile, name: String): BsonDocument =
    Doc("_id" -> Doc.text(name), "space" -> Doc.text(of.embedding.id), "policy" -> Doc.text(of.policy.toString), "descriptor" -> Doc.text(of.descriptor.noSpaces))
  /** A published generation of `source` as its switch leaves it, as far as a job reads it: of the profile `of` and
    * the revision `revision`, the version `version` of `lineage` (None: a lineage of its own), published by the run
    * `run` of `job`, holding nothing; `pointed`: the source names it as its published generation. */
  private def generation(unit: WriteUnit, source: UUID, of: String, revision: Int, lineage: Option[UUID], version: Int, job: StoredJob, pointed: Boolean): UUID = {
    val id = UUID.randomUUID()
    GenerationDocs.insert(unit, StoredGeneration(id, source, of, GenerationRows.formats.head, lineage.getOrElse(id), job.run, job.id, revision, 0, 0, None, None, retired = false, None), None)
    GenerationDocs.publish(unit, id, version, Runs.root(id))
    if (pointed) Sources.publish(unit, source, Some(PublishedGeneration(id, revision, lineage.getOrElse(id), version)))
    id
  }
  /** A session of owner a whose first revision's run accepted a decision for the input of each of its first three
    * windows, and the claim of its second revision's job: a read of the decision of one of those windows finds a
    * decision to take, and one of a later window finds none. */
  private final class Scene(val storage: MongoStorage) {
    val first: Held = claimed(storage)
    val source: UUID = first.job.source
    (0 to 2).foreach(window => storage.checkpoint(first.claim, decision(first.claim, window), value(s"earlier $window")))
    val next: Held = claimed(storage, source, 2)
    /** The reference of the next run to the earlier run's decision of `window`, as a read records it. */
    def reference(window: Int): StoredReference = StoredReference(Coordinates.of(next.claim, decision(next.claim, window)), decision(next.claim, window).inputHash,
      IndexCheckpoints.hash(value(s"earlier $window")), source, profile, 2, Coordinates.of(first.claim, decision(first.claim, window)))
  }

  test("what a job reads of its source's publication: nothing before a publication; the published generation, with its revision's count of messages, for a claim of that revision and for a claim of a later revision of its epoch that holds more messages; nothing for a claim of a revision of the epoch that holds fewer messages than the published one, and nothing for a claim of a revision of another epoch, with fewer messages, with as many and with more; under the claim's authority, and it writes nothing") { MongoFixture { fixture =>
    val storage = started(fixture)
    val source = UUID.randomUUID()
    /** The revision `revision` of the source as its head, in the epoch that the revision `base` began and with
      * `messages` messages, and its job, claimed with a reader of as many. */
    def revised(revision: Int, base: Int, messages: Int): Held = storage.writing { unit =>
      val request = Fixtures.snapshot().copy(messages = Nil, files = Nil)
      Revisions.insert(unit, StoredRevision(source, revision, UUID.randomUUID(), base, messages, Nil, MessageChain.initial.toVector, extendable = false, None, Revisions.described(request),
        Revisions.envelope(request)))
      if (revision == 1) MongoPlanting.source(unit, source, "a", 1, request, tombstone = false, None) else Sources.advance(unit, source, revision)
      val job = claimed(unit, source, revision, profile).job
      Held(job, claimOf(job, messages))
    }
    val first = revised(1, 1, 3)
    assertEquals((first.claim.messages.count, storage.publishedContent(first.claim)), (3, None))
    val published = storage.writing(generation(_, source, profile, 1, None, 0, first.job, pointed = true))
    val before = (fixture.db.rows("ch_generations"), kept(fixture), head(storage))
    assertEquals(storage.publishedContent(first.claim), Some(PublishedContent(published, 1, 3)))
    // A later revision of the epoch, which holds more messages.
    val later = revised(2, 1, 5)
    assertEquals(storage.publishedContent(later.claim), Some(PublishedContent(published, 1, 3)))
    // A revision of the epoch that holds fewer messages than the published one: the source's pointer is put on a
    // generation of a newer revision of the epoch while the claim of the older one is current.
    val newer = revised(3, 1, 7)
    val ahead = storage.writing(generation(_, source, profile, 3, None, 0, newer.job, pointed = true))
    assertEquals((storage.publishedContent(later.claim), storage.publishedContent(newer.claim)), (None, Some(PublishedContent(ahead, 3, 7))))
    storage.writing(Sources.publish(_, source, Some(PublishedGeneration(published, 1, published, 0))))
    assertEquals(storage.publishedContent(later.claim), Some(PublishedContent(published, 1, 3)))
    // Revisions of other epochs: the session's content replaced, by fewer messages than the published revision
    // holds, by as many and by more. A count is of its epoch's messages, and no message of another epoch is a
    // published one.
    val replaced = List(revised(4, 4, 1), revised(5, 5, 3), revised(6, 6, 9))
    assertEquals(replaced.map(held => storage.publishedContent(held.claim)), List(None, None, None))
    // A claim that is not current reads nothing.
    val earlier = first.claim.copy(fence = first.claim.fence + 1)
    assertEquals(refusal(storage.publishedContent(earlier)), stale)
    val read = (fixture.db.rows("ch_generations").size, kept(fixture), head(storage))
    assertEquals(read, (before._1.size + 1, before._2, before._3 + 7), "the reads wrote nothing: the head moved by the units that planted")
  }}

  test("the published generation is a job's publication only where its profile and the claim's are registered profiles of one annotation identity: nothing for a claim of another annotation identity, and for a generation whose profile no start registered; the generation of a second profile of the identity on the claim's space, and of another embedding space of the identity, is answered as one of the claim's own profile, for a claim of either space; where that second space is registered a missing published decision is unmatched only on the other space and for expected content") { MongoFixture { fixture =>
    val storage = started(fixture)
    val source = planted(storage)
    val own = claimed(storage, source, 1)
    /** The source's pointer on a published generation of the profile `of`. */
    def published(of: String): UUID = storage.writing(generation(_, source, of, 1, None, 0, own.job, pointed = true))
    val first = published(profile)
    assertEquals(storage.publishedContent(own.claim), Some(PublishedContent(first, 1, 0)))
    /** A job of the source's first revision under the profile that `of` executes, another than the suite's,
      * claimed, with the owner's target on that profile; `meanwhile` runs under it, and the target returns to the
      * suite's profile. */
    def under[A](of: MongoStorage)(meanwhile: Claim => A): A = {
      val target = of.knownProfiles.head
      val held = storage.writing { unit => Targets.put(unit, "a", OwnerTarget(target, 0L)); claimed(unit, source, 1, target) }
      try meanwhile(held.claim) finally storage.writing(Targets.put(_, "a", OwnerTarget(profile, 0L)))
    }
    // Another annotation identity on the same embedding space: its deployment's start registers its profile.
    val other = deployed(fixture, annotated)
    assertEquals(under(other)(claim => (claim.profile == profile, other.publishedContent(claim), other.windowDecision(claim, decision(claim, 0), true))), (false, None, WindowDecision.Undecided))
    assertEquals(storage.publishedContent(own.claim), Some(PublishedContent(first, 1, 0)))
    // A generation of a profile that no start registered is of no annotation identity.
    published("a-profile-that-no-start-registered")
    assertEquals(storage.publishedContent(own.claim), None)
    // A second profile of the claim's annotation identity on the claim's own space, which no writer makes: its
    // generation is the claim's publication, and it is no second space.
    storage.writing(_.in("ch_profiles").put(registered(profileOf(config), "a-second-profile-of-the-space")))
    val second = published("a-second-profile-of-the-space")
    assertEquals((storage.publishedContent(own.claim), storage.windowDecision(own.claim, decision(own.claim, 0), true)), (Some(PublishedContent(second, 1, 0)), WindowDecision.Undecided))
    // A start under another embedding space of the annotation identity registers its profile: the publication is
    // answered as before, for the claim of the publication's own profile and for a claim of the other space, and a
    // missing published decision matters only to a reader on the other space, for expected content.
    val moved = deployed(fixture, spaced)
    val third = published(profile)
    assertEquals(storage.publishedContent(own.claim), Some(PublishedContent(third, 1, 0)))
    assertEquals(storage.windowDecision(own.claim, decision(own.claim, 0), true), WindowDecision.Undecided)
    under(moved) { claim =>
      assertEquals((claim.profile, moved.publishedContent(claim)), (profileOf(spaced).profile, Some(PublishedContent(third, 1, 0))))
      assertEquals(moved.windowDecision(claim, decision(claim, 0), false), WindowDecision.Undecided)
      assertEquals(moved.windowDecision(claim, decision(claim, 0), true), unmatched(third, Some(0), UnmatchedDecision.Held.Nothing, UnmatchedDecision.Matched.Nothing, false))
    }
    // The generation of that other space is the publication of a claim of the suite's own.
    val fourth = published(profileOf(spaced).profile)
    assertEquals(storage.publishedContent(own.claim), Some(PublishedContent(fourth, 1, 0)))
  }}

  test("where one embedding space of the claim's annotation identity is registered a window's decision is read as windowWork reads it, whatever the caller says of the window: nothing is Undecided, a decision of another run of the claim's source and profile for the key's content is Reused and recorded as the run's reference, the document that windowWork records, and from then on, as the run's accepted work, Accepted; a profile of another annotation identity and a second profile of the identity on the same space are no second space; by a decision's key alone, and under the claim's authority first") { MongoFixture { fixture =>
    val storage = started(fixture)
    deployed(fixture, annotated)
    storage.writing(_.in("ch_profiles").put(registered(profileOf(config), "a-second-profile-of-the-space")))
    val scene = new Scene(storage); import scene.{first, next, reference}
    for (published <- List(true, false)) assertEquals(storage.windowDecision(next.claim, decision(next.claim, 7), published), WindowDecision.Undecided, s"published $published")
    assertEquals(references(storage, next.job.id), Vector.empty)
    assertEquals(storage.windowDecision(next.claim, decision(next.claim, 0), true), WindowDecision.Reused(value("earlier 0")))
    assertEquals(storage.windowDecision(next.claim, decision(next.claim, 1), false), WindowDecision.Reused(value("earlier 1")))
    assertEquals(storage.windowWork(next.claim, decision(next.claim, 2)), Some(WindowWork.Reused(value("earlier 2"))))
    assertEquals(references(storage, next.job.id), Vector(reference(0), reference(1), reference(2)))
    // The run's accepted work from then on: its references, and a decision of its own.
    storage.checkpoint(next.claim, decision(next.claim, 3), value("own"))
    for (published <- List(true, false); window <- 0 to 3)
      assertEquals(storage.windowDecision(next.claim, decision(next.claim, window), published), WindowDecision.Accepted(value(if (window == 3) "own" else s"earlier $window")), s"window $window, published $published")
    assertEquals((0 to 3).map(window => storage.windowWork(next.claim, decision(next.claim, window))).toList, List("earlier 0", "earlier 1", "earlier 2", "own").map(label => Some(WindowWork.Accepted(value(label)))))
    assertEquals(references(storage, next.job.id), Vector(reference(0), reference(1), reference(2)))
    // A key that is no decision's is a fault of the caller, and a claim that is not current is refused before it.
    List(decision(next.claim, 0).copy(part = 1), part(next.claim, 0, 0)).foreach(key => assertEquals(refusal(storage.windowDecision(next.claim, key, false)), noDecision, key.toString))
    val gone = first.claim.copy(fence = first.claim.fence + 1)
    assertEquals(List(decision(gone, 0), decision(gone, 0).copy(part = 1)).map(key => refusal(storage.windowDecision(gone, key, true))), List(stale, stale))
  }}

  test("a second space activates part-zero filtering for a decision, not for generic Annotation work; own work still wins under the same authority and key checks") { MongoFixture { fixture =>
    val scene = new Scene(started(fixture)); import scene.{storage, first, next, reference}
    storage.checkpoint(first.claim, decision(first.claim, 7).copy(part = 1), value("not a decision"))
    deployed(fixture, spaced)
    val before = (kept(fixture), head(storage))
    for (published <- List(true, false)) assertEquals(storage.windowDecision(next.claim, decision(next.claim, 7), published), WindowDecision.Undecided)
    val gone = first.claim.copy(fence = first.claim.fence + 1)
    assertEquals(refusal(storage.windowDecision(gone, decision(gone, 0), true)).code, "stale-claim")
    assertEquals(refusal(storage.windowDecision(next.claim, decision(next.claim, 0).copy(part = 1), true)).code, "internal")
    assertEquals((storage.publishedContent(next.claim), storage.windowWork(next.claim, part(next.claim, 0, 0))), (None, None))
    assertEquals((kept(fixture), head(storage)), before)
    assertEquals(storage.windowWork(next.claim, decision(next.claim, 0)), Some(WindowWork.Reused(value("earlier 0"))))
    assertEquals(references(storage, next.job.id), Vector(reference(0)))
    assertEquals(storage.windowDecision(next.claim, decision(next.claim, 0), true), WindowDecision.Accepted(value("earlier 0")))
    assertEquals(storage.checkpoint(next.claim, decision(next.claim, 0)), Some(value("earlier 0")))
    assertEquals(storage.windowWork(next.claim, decision(next.claim, 7)), Some(WindowWork.Reused(value("not a decision"))))
  }}

  test("registering a second space after the reuse snapshot but before its writer makes that writer reselect a decision rather than Annotation part one") { MongoFixture { fixture =>
    val seam = new Around
    val scene = new Scene(started(fixture, Limits.production, seam)); import scene.{storage, first, next}
    val reader = decision(next.claim, 7)
    storage.checkpoint(first.claim, decision(first.claim, 7).copy(part = 1), value("not a decision"))
    val beside = fixture.storage(spaced)
    val before = (kept(fixture), head(storage), fixture.db.rows("ch_profiles").size, fixture.db.rows("ch_spaces").size)
    seam.asked = name => if (name == Units.WindowDecision) register(beside, spaced)
    try assertEquals(storage.windowDecision(next.claim, reader, true), WindowDecision.Undecided) finally seam.asked = _ => ()
    assertEquals((kept(fixture), head(storage), fixture.db.rows("ch_profiles").size, fixture.db.rows("ch_spaces").size), (before._1, before._2 + 1, before._3 + 1, before._4 + 1))
    assertEquals(references(storage, next.job.id), Vector.empty)
  }}

  test("registering a second space while the reuse writer is open aborts stale writes; a lost reply after reuse commits leaves one direct reference for replay") { MongoFixture { fixture =>
    val beside = fixture.storage(spaced)
    var registerDuring = true
    var loseReply = false
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = unit => {
        unit.head
        if (name == Units.WindowDecision && registerDuring) { registerDuring = false; register(beside, spaced) }
        work(unit)
      }
      def left(name: String): Unit = if (name == Units.WindowDecision && loseReply) throw StorageFailure(StorageFailureClass.OutcomeUnknown, None, new IllegalStateException("lost reply"))
      def part(part: StagedPart): Unit = ()
    }
    val scene = new Scene(started(fixture, Limits.production, seam)); import scene.{storage, next, reference}
    val key = decision(next.claim, 0)
    val before = (kept(fixture), head(storage))
    assertEquals(failed(storage.windowDecision(next.claim, key, true))._1, StorageFailureClass.ConflictWithWriter)
    assertEquals((kept(fixture), head(storage), references(storage, next.job.id)), (before._1, before._2 + 1, Vector.empty))
    loseReply = true
    try assertEquals(failed(storage.windowDecision(next.claim, key, true))._1, StorageFailureClass.OutcomeUnknown) finally loseReply = false
    val committed = (kept(fixture), head(storage))
    assertEquals(committed._1 -- before._1.keySet, Map((Work.collection.name, reference(0).at.key) -> Work.document(reference(0))))
    assertEquals(committed._2, before._2 + 2)
    assertEquals(storage.windowDecision(next.claim, key, true), WindowDecision.Accepted(value("earlier 0")))
    assertEquals((kept(fixture), head(storage)), committed)
  }}

  test("a second embedding space of another annotation identity is none of the claim's: where a profile of another annotation identity is registered on another embedding space, and that identity has two spaces, a claim of the suite's own profile reads a window's decision as windowWork reads it, and a claim of that other identity uses decision filtering") { MongoFixture { fixture =>
    val storage = started(fixture)
    // Another annotation identity on the suite's embedding space and on another one: the start of each of its two
    // deployments registers its profile. The suite's own identity keeps its one space.
    val other = deployed(fixture, annotated)
    deployed(fixture, annotated.copy(embedding = annotated.embedding.copy(revision = "another-space")))
    val scene = new Scene(storage); import scene.{next, reference}
    assertEquals(storage.windowDecision(next.claim, decision(next.claim, 7), true), WindowDecision.Undecided)
    assertEquals(storage.windowDecision(next.claim, decision(next.claim, 0), false), WindowDecision.Reused(value("earlier 0")))
    assertEquals(references(storage, next.job.id), Vector(reference(0)))
    // A job of the other identity, on the suite's space: its identity has a second space.
    val (donor, foreign) = storage.writing { unit =>
      val foreignProfile = profileOf(annotated).profile
      Targets.put(unit, "b", OwnerTarget(foreignProfile, 0L))
      val source = UUID.randomUUID()
      MongoPlanting.revision(unit, source, 1, Fixtures.snapshot(), None)
      MongoPlanting.source(unit, source, "b", 1, Fixtures.snapshot(), tombstone = false, None)
      (claimed(unit, source, 1, foreignProfile).claim, claimed(unit, source, 2, foreignProfile).claim)
    }
    other.checkpoint(donor, decision(donor, 0).copy(part = 1), value("foreign part"))
    assertEquals(other.windowDecision(foreign, decision(foreign, 0), true), WindowDecision.Undecided)
    assertEquals(other.windowWork(foreign, decision(foreign, 0)), Some(WindowWork.Reused(value("foreign part"))))
  }}

  test("the order of reusable work under a published lineage: what the run of a version of the lineage accepted, of the versions up to the published one, is taken before a newer revision's, and so is what the run of the lineage's root took by reference; among those the newest revision's; without a publication, and of the runs of later versions, the newest revision's alone decides") { MongoFixture { fixture =>
    val storage = started(fixture)
    val source = planted(storage)
    val List(a, b, c, reader, e) = (1 to 5).toList.map(revision => claimed(storage, source, revision)): @unchecked
    def accept(held: Held, window: Int, label: String): Unit = storage.checkpoint(held.claim, decision(held.claim, window), value(label))
    def taken(window: Int): (Option[WindowWork], Option[UUID]) = {
      val work = storage.windowWork(reader.claim, decision(reader.claim, window))
      work -> references(storage, reader.job.id).find(_.at.window == window).map(_.named.job)
    }
    def reused(label: String, of: Held): (Option[WindowWork], Option[UUID]) = (Some(WindowWork.Reused(value(label))), Some(of.job.id))
    // Before a publication the newest revision's is taken.
    accept(a, 1, "a 1"); accept(c, 1, "c 1")
    assertEquals(taken(1), reused("c 1", c))
    // The lineage's root is published, by the run of the first revision's job: what that run accepted comes first.
    val root = storage.writing(generation(_, source, profile, 1, None, 0, a.job, pointed = true))
    accept(a, 0, "a 0"); accept(c, 0, "c 0")
    assertEquals(taken(0), reused("a 0", a))
    // What the root's run took by reference is the lineage's too, whichever run accepted it and although no version
    // of the lineage is that run's: here the root's run holds a reference to the third revision's decision.
    accept(c, 5, "c 5")
    assertEquals(storage.windowWork(a.claim, decision(a.claim, 5)), Some(WindowWork.Reused(value("c 5"))))
    accept(e, 5, "e 5")
    assertEquals(taken(5), reused("c 5", c))
    // A reference of another run than the root's makes nothing the lineage's: the newest revision's is taken.
    accept(c, 6, "c 6")
    assertEquals(storage.windowWork(b.claim, decision(b.claim, 6)), Some(WindowWork.Reused(value("c 6"))))
    accept(e, 6, "e 6")
    assertEquals(taken(6), reused("e 6", e))
    // The lineage has three versions and the source has published the second: the runs of the versions up to that
    // one count, the newest revision's of theirs is taken, and the run of the later version is as any other run.
    storage.writing { unit =>
      generation(unit, source, profile, 2, Some(root), 1, b.job, pointed = true)
      generation(unit, source, profile, 3, Some(root), 2, c.job, pointed = false)
    }
    List(a -> "a 2", b -> "b 2", c -> "c 2").foreach((held, label) => accept(held, 2, label))
    assertEquals(taken(2), reused("b 2", b))
    accept(c, 3, "c 3"); accept(e, 3, "e 3")
    assertEquals(taken(3), reused("e 3", e))
    // Candidates of one run are that run's, whatever the lineage: the lineage is not asked.
    accept(e, 4, "e 4")
    assertEquals(taken(4), reused("e 4", e))
  }}
}
