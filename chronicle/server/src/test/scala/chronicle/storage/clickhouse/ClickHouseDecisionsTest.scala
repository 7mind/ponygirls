package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** Native decision and publication read cases, including cross-process writer races and states that production
  * retargeting will expose. The full PublishedDecisionContract still needs a retargeting start. */
final class ClickHouseDecisionsTest extends munit.FunSuite with ClickHouseContentFixtures {
  import WindowReuseFixtures.{message, messages, request}
  override val munitTimeout: Duration = 3.minutes
  private val lease = 300
  /** The suite's configuration under another embedding space of its annotation identity, and under another annotation
    * identity on its embedding space: each declares one profile, as every configuration does. */
  private val spaced: Config = config.copy(embedding = config.embedding.copy(revision = "another-space"))
  private val annotated: Config = config.copy(annotation = config.annotation.copy(model = "another-annotation-model"))
  private def profile(of: Config): IndexProfile = IndexProfileCatalog.current(of).preferred
  /** The owner's one claimable job, claimed by the process of `storage` for the profile it executes. */
  private def claimed(storage: ClickHouseStorage, owner: String = "a"): Claim =
    storage.claim(storage.knownProfiles, ClaimScope.Owner(owner), lease).getOrElse(fail(s"no job of $owner to claim"))
  private def value(label: String): Json = Json.obj("accepted" -> Json.fromString(label))
  /** A window's input as a case writes one: its source and the passage carried into it, each as one text. */
  private def input(window: Int): Json = Json.arr(Json.fromString(s"source $window"), Json.fromString("carry"))
  /** The key of the claim's decision of `window`, for that window's input: with its content hash. */
  private def decision(claim: Claim, window: Int): CheckpointKey = IndexCheckpoints.annotation(claim, window, input(window))
  /** `count` messages of a content of its own: no message of it is a message of another content. */
  private def content(name: String, count: Int): List[Message] = List.tabulate(count)(position => message(s"$name$position", position, s"message $position of the $name content"))
  /** The class of the store's failure that `body` ends with, or its answer. */
  private def tried[A](body: => A): Either[StorageFailureClass, A] = try Right(body) catch { case error: Throwable if StorageFailure.classOf(error).nonEmpty => Left(StorageFailure.classOf(error).get) }
  private def register(storage: ClickHouseStorage, of: Config): Unit =
    storage.registerProfiles(IndexProfileCatalog.current(of).profiles)
  private def generationOf(storage: ClickHouseStorage, session: UUID, id: UUID): StoredGeneration =
    storage.reading(_.get(GenRow.kind.name, GenRow.key(session, id)).map(GenRow.value)).getOrElse(fail("missing generation"))
  private def append(storage: ClickHouseStorage, session: UUID, expected: Int, count: Int): IngestReceipt =
    storage.ingest("a", request(messages(0, count), Some(store(storage).headSnapshot("a", session).source), expected))
  private def changed(fixture: ClickHouseFixture, storage: ClickHouseStorage, previous: Claim, count: Int): (ClickHouseStorage, IngestReceipt) = {
    register(storage, spaced)
    store(storage).retarget("a", spaced.profile)
    val next = fixture.storage(fixture.engine(), spaced)
    next -> append(next, previous.sessionId, previous.revision, count)
  }
  private def unmatched(generation: UUID, version: Option[Int], held: UnmatchedDecision.Held, matched: UnmatchedDecision.Matched, keyed: Boolean): WindowDecision =
    WindowDecision.Unmatched(UnmatchedDecision(generation, version, held, matched, keyed))
  private def references(storage: ClickHouseStorage, job: UUID): Vector[StoredReference] = storage.reading(_.range(CkRefRow.kind.page(job)(None, 100)).map(CkRefRow.value))
  /** How many rows the store holds of the references and of the annotation ledger, of every job. */
  private def taken(fixture: ClickHouseFixture): Int = state(fixture).keysIterator.count((kind, _) => kind == ChronicleKinds.CkRef.name || kind == ChronicleKinds.Att.name)
  /** A session of owner `a` whose first revision's run accepted a decision for the input of each of its first three
    * windows, and the claim of its second revision's job: a read of the decision of one of those windows finds a
    * decision to take, and one of a later window finds none. */
  private final class Scene(val storage: ClickHouseStorage, nextLease: Int = lease, differentWinner: Boolean = false, owner: String = "a") {
    val view: ClickHouseStore = store(storage)
    val first: IngestReceipt = storage.ingest(owner, request(messages(0, 3)))
    val earlier: Claim = claimed(storage, owner)
    (0 to 2).foreach { window =>
      val key = decision(earlier, window)
      storage.checkpoint(earlier, if (differentWinner && window == 0) key.copy(part = 1) else key, value(s"earlier $window"))
    }
    if (differentWinner) storage.checkpoint(earlier, decision(earlier, 0).copy(window = 3), value("decision part"))
    view.advance((lease + 1).seconds)
    val second: IngestReceipt = storage.ingest(owner, request(messages(0, 5), Some(view.headSnapshot(owner, first.sessionId).source), 1))
    val next: Claim = storage.claim(storage.knownProfiles, ClaimScope.Owner(owner), nextLease).getOrElse(fail("no job of a to claim"))
    /** The reference of the next run to the earlier run's decision of `window`, as a read records it. */
    def reference(window: Int): StoredReference = StoredReference(next.jobId, next.runId, IndexingStage.Annotation, window, 0, decision(next, window).inputHash, first.jobId, earlier.runId,
      IndexingStage.Annotation, window, 0, IndexCheckpoints.hash(value(s"earlier $window")))
  }

  test("what a job reads of its source's publication: nothing before a publication; the published generation, with its revision's count of messages, for a claim of that revision and for a claim of a later revision of its epoch that holds more messages; nothing for a claim of a revision of the epoch that holds fewer messages than the published one, and nothing for a claim of a revision of another epoch, with fewer messages, with as many and with more; under the claim's authority, and it writes nothing") { ClickHouseFixture { fixture =>
    val storage = started(fixture); val view = store(storage)
    /** The read, which writes no block. */
    def read(claim: Claim): Option[PublishedContent] = { val blocks = slots(fixture); val answer = storage.publishedContent(claim); assertEquals(slots(fixture), blocks, "the read wrote a block"); answer }
    val first = storage.ingest("a", request(messages(0, 3)))
    def appended(values: List[Message], revision: Int): IngestReceipt = storage.ingest("a", request(values, Some(view.headSnapshot("a", first.sessionId).source), revision))
    val unpublished = claimed(storage)
    assertEquals(read(unpublished), None)
    view.storePublication(unpublished, Nil)
    val generation = source(storage, first.sessionId).published.map(_.generation).getOrElse(fail("the session is published"))
    assertEquals(code(storage.publishedContent(unpublished))._1, "stale-claim")
    // The same revision. The Complete job is queued again under another run and another budget epoch, as an owner's
    // retry leaves it (OwnerMutations, slice A5): no port of this storage gives the job of a published revision a
    // claim yet.
    val complete = jobOf(storage, first.jobId)
    storage.writing(JobRows.put(_, complete.copy(state = JobState.Queued, run = UUID.randomUUID(), fence = complete.fence + 1, attempts = 0, retryEpoch = complete.retryEpoch + 1)))
    val same = claimed(storage)
    assertEquals((same.jobId, same.revision, same.runId == unpublished.runId, same.messages.count), (first.jobId, 1, false, 3))
    assertEquals(read(same), Some(PublishedContent(generation, 1, 3)))
    // A later revision of the epoch, which holds more messages.
    view.advance((lease + 1).seconds)
    appended(messages(0, 5), 1)
    val later = claimed(storage)
    assertEquals((later.revision, later.messages.count), (2, 5))
    assertEquals(read(later), Some(PublishedContent(generation, 1, 3)))
    // A revision of the epoch that holds fewer messages than the published one. The state is planted: the head moves
    // on while the claim holds its job, and the source's pointer is put on a generation of that newer revision, which
    // no port of this storage does beside a current claim of an older one (the job of a newer revision is claimed
    // once the older one has ended).
    appended(messages(0, 7), 2)
    val held = source(storage, first.sessionId)
    val newer = UUID.randomUUID()
    storage.writing { unit =>
      unit.put(GenRow.row(StoredGeneration(held.id, newer, 3, later.profile, PassageFormat.ContextAwareProblems.toString, newer, Some(0), UUID.randomUUID(), UUID.randomUUID(), None, 0, 0, None,
        retired = false, published = true, pieceForm = ponygirls.retrieval.ManifestVectorForm.Float32)))
      unit.put(SrcRow.row(held.copy(published = Some(PublishedGeneration(newer, 3, newer, 0)))))
    }
    assertEquals((held.head, held.published.map(_.generation), read(later)), (3, Some(generation), None))
    storage.writing(_.put(SrcRow.row(held)))
    assertEquals(read(later), Some(PublishedContent(generation, 1, 3)))
    // A revision of another epoch: the session's content replaced, by fewer messages than the published revision holds.
    view.advance((lease + 1).seconds)
    appended(List(message("z0", 0, "another session")), 3)
    val replaced = claimed(storage)
    assertEquals((replaced.revision, replaced.messages.count, read(replaced)), (4, 1, None))
    // And by as many messages and by more: a count is of its epoch's messages, and no message of another epoch is
    // a published one.
    val published = content("published", 1)
    val heads = List("b" -> content("equal", published.size), "c" -> content("longer", published.size + 1)).map { (owner, replacement) =>
      val made = storage.ingest(owner, request(published))
      view.storePublication(claimed(storage, owner), Nil)
      storage.ingest(owner, request(replacement, Some(view.headSnapshot(owner, made.sessionId).source), 1))
      val head = claimed(storage, owner)
      assertEquals((head.sessionId, head.revision, head.messages.count, source(storage, made.sessionId).published.map(_.revision)), (made.sessionId, 2, replacement.size, Some(1)), owner)
      read(head)
    }
    assertEquals(heads, List(None, None))
  }}

  test("the published generation is a job's publication only where its profile and the claim's are registered profiles of one annotation identity: nothing for a claim of another annotation identity, and for a generation whose profile no start registered; the generation of a second profile of the identity on the claim's space, and of another embedding space of the identity, is answered as one of the claim's own profile, for a claim of either space; an expected other-space window with no decision reports what the current publication holds") { ClickHouseFixture { fixture =>
    val storage = started(fixture); val view = store(storage)
    val first = storage.ingest("a", request(messages(0, 3)))
    view.storePublication(claimed(storage), Nil)
    val generation = source(storage, first.sessionId).published.map(_.generation).getOrElse(fail("the session is published"))
    val answer = Some(PublishedContent(generation, 1, 3))
    /** The session's next revision, an append, as a job of the profile that `of` executes: the owner's target moved to
      * that profile, the leases of the earlier claims ended, the revision ingested and its job claimed by `of`. */
    def next(of: ClickHouseStorage, until: Int, revision: Int): Claim = {
      view.retarget("a", of.knownProfiles.head); view.advance((lease + 1).seconds)
      val receipt = of.ingest("a", request(messages(0, until), Some(view.headSnapshot("a", first.sessionId).source), revision))
      val taken = claimed(of)
      assertEquals((taken.jobId, taken.revision, taken.profile), (receipt.jobId, revision + 1, of.knownProfiles.head))
      taken
    }
    /** The published generation's row under another profile: a state that a retargeting leaves, or that is planted. */
    def relabel(profile: String): Unit = {
      val row = storage.reading(_.get(GenRow.kind.name, GenRow.key(first.sessionId, generation)).map(GenRow.value)).getOrElse(fail("the published generation has its row"))
      storage.writing(_.put(GenRow.row(row.copy(profile = profile))))
    }
    // Another annotation identity on the same embedding space: its deployment's start registers its profile.
    val other = started(fixture, fixture.engine(), annotated)
    val foreign = next(other, 5, 1)
    assertEquals(other.publishedContent(foreign), None)
    assertEquals(other.windowDecision(foreign, decision(foreign, 0), true), WindowDecision.Undecided)
    // Under the publication's own profile again.
    val own = next(storage, 7, 2)
    assertEquals(storage.publishedContent(own), answer)
    // A generation of a profile that no start registered is of no annotation identity.
    relabel("a-profile-that-no-start-registered")
    assertEquals(storage.publishedContent(own), None)
    // A second profile of the claim's annotation identity on the claim's own space, which no writer makes: its
    // generation is the claim's publication, and it is no second space.
    storage.writing(_.put(ProfileRow.row(profile(config).copy(profile = "a-second-profile-of-the-space"))))
    relabel("a-second-profile-of-the-space")
    assertEquals(storage.publishedContent(own), answer)
    assertEquals(storage.windowDecision(own, decision(own, 0), true), WindowDecision.Undecided)
    relabel(config.profile)
    // The existing handle still sees its content after registration; a handle on the other space can read it too.
    register(storage, spaced)
    val moved = fixture.storage(fixture.engine(), spaced)
    assertEquals(storage.publishedContent(own), answer)
    assertEquals(storage.windowDecision(own, decision(own, 0), true), WindowDecision.Undecided)
    val changed = next(moved, 9, 3)
    assertEquals((changed.profile == own.profile, moved.publishedContent(changed)), (false, answer))
    assertEquals(moved.windowDecision(changed, decision(changed, 0), false), WindowDecision.Undecided)
    assertEquals(moved.windowDecision(changed, decision(changed, 0), true),
      unmatched(generation, Some(0), UnmatchedDecision.Held.Nothing, UnmatchedDecision.Matched.Nothing, false))
  }}

  test("where one embedding space of the claim's annotation identity is registered a window's decision is read as windowWork reads it, whatever the caller says of the window: nothing undecided, a decision of another run of the claim's source and profile for the key's content Reused and recorded as the run's reference, the row that windowWork records, and from then on, as the run's own decision, Accepted; a profile of another annotation identity and a second profile of the identity on the same space are no second space; by a decision's key alone, and under the claim's authority first") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    // A profile of another annotation identity, registered by a start of its deployment, and a second profile of the
    // claim's annotation identity on the claim's own space, which no writer makes.
    started(fixture, fixture.engine(), annotated)
    storage.writing(_.put(ProfileRow.row(profile(config).copy(profile = "a-second-profile-of-the-space"))))
    val scene = new Scene(storage); import scene.{earlier, next, reference}
    // Nothing for the key's content: undecided, and nothing recorded.
    for (published <- List(true, false)) assertEquals(storage.windowDecision(next, decision(next, 7), published), WindowDecision.Undecided, s"published $published")
    assertEquals(references(storage, next.jobId), Vector.empty)
    // Another run's decision is taken and recorded, whatever the caller says, as windowWork takes and records one.
    assertEquals(storage.windowDecision(next, decision(next, 0), true), WindowDecision.Reused(value("earlier 0")))
    assertEquals(storage.windowDecision(next, decision(next, 1), false), WindowDecision.Reused(value("earlier 1")))
    assertEquals(storage.windowWork(next, decision(next, 2)), Some(WindowWork.Reused(value("earlier 2"))))
    assertEquals(references(storage, next.jobId), Vector(reference(0), reference(1), reference(2)))
    // The run's accepted work from then on: its references, and a decision of its own.
    storage.checkpoint(next, decision(next, 3), value("own"))
    for (published <- List(true, false); window <- 0 to 3)
      assertEquals(storage.windowDecision(next, decision(next, window), published), WindowDecision.Accepted(value(if (window == 3) "own" else s"earlier $window")), s"window $window, published $published")
    assertEquals((0 to 3).map(window => storage.windowWork(next, decision(next, window))).toList, List("earlier 0", "earlier 1", "earlier 2", "own").map(label => Some(WindowWork.Accepted(value(label)))))
    assertEquals(references(storage, next.jobId), Vector(reference(0), reference(1), reference(2)))
    // A key that is no decision's is a fault of the caller, and a claim that is not current is refused before it.
    val others = List(decision(next, 0).copy(part = 1), IndexCheckpoints.key(next, IndexingStage.Embedding, 0, 0, "synthetic-space", input(0)))
    others.foreach(key => assertEquals(code(storage.windowDecision(next, key, false))._1, "internal", key.toString))
    assertEquals(List(decision(earlier, 0), decision(earlier, 0).copy(part = 1)).map(key => code(storage.windowDecision(earlier, key, true))._1), List("stale-claim", "stale-claim"))
  }}

  test("annotation and legacy embedding work with the same hash and coordinates keep independent hash postings") { ClickHouseFixture { fixture =>
    val storage = started(fixture); val view = store(storage)
    val first = storage.ingest("a", request(messages(0, 3)))
    val earlier = claimed(storage)
    val windows = List(0, 1)
    def embedding(of: Claim, window: Int): CheckpointKey =
      IndexCheckpoints.key(of, IndexingStage.Embedding, window, 0, "synthetic-space", input(window)).copy(contentHash = decision(of, window).contentHash)
    windows.foreach { window =>
      storage.checkpoint(earlier, decision(earlier, window), value(s"annotation $window"))
      storage.checkpoint(earlier, embedding(earlier, window), value(s"embedding $window"))
    }
    def postings: Set[(IndexingStage, Int)] = storage.reading(_.range(CkHashRow.kind.page(first.sessionId)(None, 10))
      .map(CkHashRow.value).map(row => row.stage -> row.window).toSet)
    val before = postings
    assertEquals(storage.discardCheckpoints(earlier, IndexingStage.Embedding, 1), 1)
    view.advance((lease + 1).seconds)
    storage.ingest("a", request(messages(0, 5), Some(view.headSnapshot("a", first.sessionId).source), 1))
    val next = claimed(storage)
    windows.foreach { window =>
      assertEquals(storage.windowDecision(next, decision(next, window), false), WindowDecision.Reused(value(s"annotation $window")))
    }
    assertEquals(before, windows.flatMap(window => List(IndexingStage.Annotation -> window, IndexingStage.Embedding -> window)).toSet)
    assertEquals(postings, before - (IndexingStage.Embedding -> 1))
  }}

  test("registration is observed by an existing claim: exact work still wins and a miss never reuses embedding parts") { ClickHouseFixture { fixture =>
    val scene = new Scene(started(fixture)); import scene.{storage, earlier, next, reference}
    register(fixture.storage(fixture.engine(), config), spaced)
    val key = decision(next, 0)
    assertEquals(storage.windowDecision(next, key, true), WindowDecision.Reused(value("earlier 0")))
    assertEquals(references(storage, next.jobId), Vector(reference(0)))
    val embedded = IndexCheckpoints.key(next, IndexingStage.Embedding, 0, 0, "synthetic-space", input(0))
    val hashed = embedded.copy(contentHash = key.contentHash)
    assertEquals(code(storage.windowWork(next, hashed))._1, "internal")
    assertEquals(storage.windowWork(next, embedded), None)
    storage.checkpoint(next, hashed, value("exact embedding"))
    assertEquals(storage.windowWork(next, hashed), Some(WindowWork.Accepted(value("exact embedding"))))
    val before = (state(fixture), slots(fixture))
    for (published <- List(true, false)) {
      assertEquals(storage.windowDecision(next, key, published), WindowDecision.Accepted(value("earlier 0")))
      assertEquals(storage.windowDecision(next, decision(next, 7), published), WindowDecision.Undecided)
    }
    intercept[CheckpointInputMismatch](storage.windowDecision(next, IndexCheckpoints.annotation(next, 0, input(7)), true))
    assertEquals(code(storage.windowDecision(earlier, decision(earlier, 0), true))._1, "stale-claim")
    assertEquals(code(storage.windowDecision(next, key.copy(part = 1), true))._1, "internal")
    assertEquals(storage.publishedContent(next), None)
    assertEquals((state(fixture), slots(fixture)), before)
  }}

  test("a registration between the read and writer changes which candidate the writer records") { ClickHouseFixture { fixture =>
    val gate = new UnitGate
    val gated = fixture.storage(fixture.engine(), config, fixture.limits, gate); gated.start(declared(), _ => ())
    val scene = new Scene(gated, differentWinner = true); import scene.{storage, next}
    val registrar = fixture.storage(fixture.engine(), config)
    assertEquals(storage.windowDecision(next, decision(next, 0).copy(window = 9), true), WindowDecision.Reused(value("earlier 0")))
    val before = state(fixture)
    gate.before = name => if (name == Units.WindowDecision) { gate.before = _ => (); register(registrar, spaced) }
    try assertEquals(storage.windowDecision(next, decision(next, 0), true), WindowDecision.Reused(value("decision part")))
    finally gate.before = _ => ()
    val after = state(fixture)
    val registered = profile(spaced)
    val ref = CkRefRow.kind.name -> CkRefRow.key(next.jobId, next.runId, IndexingStage.Annotation, 0, 0)
    assertEquals(after.keySet -- before.keySet, Set(ChronicleKinds.Space.name -> SpaceRow.kind.key(registered.embedding.id),
      ChronicleKinds.Profile.name -> ProfileRow.kind.key(registered.profile), ref))
    assertEquals(after.filter((key, _) => before.contains(key)), before)
    assertEquals(references(storage, next.jobId).find(_.window == 0).map(ref => ref.sourceWindow -> ref.sourcePart), Some(3 -> 0))
  }}

  test("registration after the writer opens conflicts rather than committing its stale reference") { ClickHouseFixture { fixture =>
    val gate = new UnitGate
    val gated = fixture.storage(fixture.engine(), config, fixture.limits, gate); gated.start(declared(), _ => ())
    val scene = new Scene(gated, differentWinner = true); import scene.{storage, next}
    val registrar = fixture.storage(fixture.engine(), config)
    gate.inside = name => if (name == Units.WindowDecision) { gate.inside = _ => (); register(registrar, spaced) }
    assertEquals(tried(storage.windowDecision(next, decision(next, 0), true)), Left(StorageFailureClass.ConflictWithWriter))
    assertEquals((taken(fixture), references(storage, next.jobId)), (0, Vector.empty))
    assertEquals(storage.windowDecision(next, decision(next, 0), true), WindowDecision.Reused(value("decision part")))
    assertEquals(references(storage, next.jobId).map(_.sourceWindow), Vector(3))
  }}

  test("a second embedding space distinguishes only the claims of its own annotation identity") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val other = started(fixture, fixture.engine(), annotated)
    store(storage).retarget("b", annotated.profile)
    val foreign = new Scene(other, differentWinner = true, owner = "b")
    val own = new Scene(storage, differentWinner = true)
    // The second scene advanced the server clock. Reacquire the expired foreign claim with the same run.
    val again = claimed(other, "b")
    assertEquals(again.runId, foreign.next.runId)
    register(storage, annotated.copy(embedding = annotated.embedding.copy(revision = "another-space")))
    assertEquals(storage.windowDecision(own.next, decision(own.next, 7), true), WindowDecision.Undecided)
    assertEquals(storage.windowDecision(own.next, decision(own.next, 0), false), WindowDecision.Reused(value("earlier 0")))
    assertEquals(references(storage, own.next.jobId), Vector(own.reference(0).copy(sourcePart = 1)))
    assertEquals(other.windowDecision(again, decision(again, 0), true), WindowDecision.Reused(value("decision part")))
  }}

  test("an unnameable claim profile is stale with or without a content hash") { ClickHouseFixture { fixture =>
    val scene = new Scene(started(fixture)); import scene.{storage, next}
    val forged = next.copy(profile = "x" * 200000)
    val key = decision(next, 0)
    def refused(key: CheckpointKey): List[String] = List(
      code(storage.windowWork(forged, key))._1, code(storage.windowDecision(forged, key, true))._1)
    assertEquals(refused(key.copy(contentHash = None)), List("stale-claim", "stale-claim"))
    assertEquals(refused(key), List("stale-claim", "stale-claim"))
    assertEquals(references(storage, next.jobId), Vector.empty)
  }}

  test("an exact reference checks its holder input before refusing an invalid named coordinate") { ClickHouseFixture { fixture =>
    val scene = new Scene(started(fixture)); import scene.{storage, next, reference}
    storage.writing(_.put(CkRefRow.row(reference(0).copy(sourceWindow = -1))))
    val key = decision(next, 0)
    val other = decision(next, 7).copy(window = key.window)
    intercept[CheckpointInputMismatch](storage.checkpoint(next, other))
    val before = slots(fixture)
    assertEquals(code(storage.checkpoint(next, key))._1, "internal")
    assertEquals(code(storage.windowWork(next, key))._1, "internal")
    assertEquals(code(storage.windowDecision(next, key, true))._1, "internal")
    assertEquals(slots(fixture), before)
  }}

  test("the lease of a claim is judged by the server at the commit of the unit that records a decision's reference: a claim whose lease ends inside that unit is answered as one that is no longer current, its one block is sent and refused, and no reference exists; the same call afterwards is refused at its read and sends no block") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val gate = new UnitGate
    val gated = fixture.storage(engine, config, fixture.limits, gate); gated.start(declared(), _ => ())
    val scene = new Scene(gated, nextLease = 6); import scene.{storage, next, second, view}
    val leased = jobOf(storage, second.jobId)
    val entered = new AtomicBoolean(false)
    // The unit has read: the lease was valid at its stamp. It goes on once the store's clock has passed the lease's end.
    gate.inside = name => if (name == Units.WindowDecision && entered.compareAndSet(false, true)) while (!view.now.isAfter(ClickHouseJobTimes.instant(leased.until.get))) Thread.sleep(50)
    val blocks = slots(fixture)
    var answer = ""
    val statements = sent(wire) { answer = try storage.windowDecision(next, decision(next, 0), true).toString catch { case refused: DomainError => refused.code } finally gate.inside = _ => () }
    assert(entered.get, "the unit that records the reference ran")
    assertEquals((answer, statements.count(_ == "block"), slots(fixture), references(storage, next.jobId), taken(fixture)), ("stale-claim", 1, blocks, Vector.empty[StoredReference], 0), statements.toString)
    val late = sent(wire) { assertEquals(code(storage.windowDecision(next, decision(next, 0), true))._1, "stale-claim") }
    assert(!late.contains("block") && references(storage, next.jobId).isEmpty, late.toString)
  }}

  test("a real incremental chain uses the recorded run and the parent's cut, and a broken chain gives no donor") { ClickHouseFixture { fixture =>
    val old = started(fixture)
    val made = PublishedDecisionCases.lineage(store(old))
    register(old, spaced)
    store(old).retarget("a", spaced.profile)
    val storage = fixture.storage(fixture.engine(), spaced)
    append(storage, made.session, 3, 202)
    val next = claimed(storage)
    val published = source(old, made.session).published.get
    val keys = made.inputs.zipWithIndex.map { case ((_, input), window) => IndexCheckpoints.annotation(next, window, input) }
    val key = ChronicleKinds.LVer.key(published.lineage, 1)
    val row = old.reading(_.get(ChronicleKinds.LVer.name, key)).get
    // A plausible root decision cannot supply a donor when any intervening version is absent.
    old.writing(_.delete(row.kind, row.key))
    val before = slots(fixture)
    assertEquals(storage.windowDecision(next, keys.head, true),
      unmatched(published.generation, None, UnmatchedDecision.Held.Nothing, UnmatchedDecision.Matched.Nothing, false))
    assertEquals(slots(fixture), before)
    old.writing(_.put(row))
    val child = generationOf(old, made.session, published.generation)
    old.writing(_.put(GenRow.row(child.copy(parent = Some(published.lineage)))))
    assertEquals(storage.windowDecision(next, keys.head, true),
      unmatched(published.generation, None, UnmatchedDecision.Held.Nothing, UnmatchedDecision.Matched.Nothing, false))
    old.writing(_.put(GenRow.row(child)))
    val oldest = jobOf(old, made.jobs.head)
    old.writing(JobRows.put(_, oldest.copy(run = UUID.randomUUID())))
    val got = keys.zipWithIndex.map { (key, window) =>
      storage.windowDecision(next, key, published = window != 1) match {
        case WindowDecision.Reused(output) => PublishedDecisionCases.summary(made.inputs(window)._1, window > 0, output)
        case other => fail(s"no published decision at $window: $other")
      }
    }
    assertEquals(got, Vector("goal s0", "goal s64", "goal s128", "goal s192"))
    val refs = references(storage, next.jobId)
    assertEquals(refs.map(_.sourceJob), Vector(made.jobs(0), made.jobs(0), made.jobs(2), made.jobs(2)))
    assertEquals(refs.take(2).map(_.sourceRun), Vector(oldest.run, oldest.run))
  }}

  test("an unversioned publication verifies holder input, named input and output, including carry, without hash fallback on an expected miss") { ClickHouseFixture { fixture =>
    import UnmatchedDecision.{Held, Matched}
    val old = started(fixture)
    val first = old.ingest("a", request(messages(0, 3)))
    val donor = claimed(old)
    (0 to 4).foreach(window => old.checkpoint(donor, decision(donor, window), value(s"donor $window")))
    old.checkpoint(donor, decision(donor, 6).copy(part = 1), value("not a decision"))
    old.ingest("b", request(messages(0, 3)))
    val other = claimed(old, "b")
    old.checkpoint(other, decision(other, 8), value("another source"))
    store(old).advance((lease + 1).seconds)
    append(old, first.sessionId, 1, 4)
    val published = claimed(old)
    val output = (window: Int) => IndexCheckpoints.hash(value(s"donor $window"))
    (0 to 4).foreach { window =>
      val key = decision(published, window)
      val holder = if (window == 1) IndexCheckpoints.annotation(published, window, Json.arr(input(window), Json.fromString("forged carry"))).inputHash else key.inputHash
      val namedWindow = if (window == 2) 3 else window
      val digest = if (window == 3) output(4) else output(namedWindow)
      old.writing(_.put(CkRefRow.row(StoredReference(published.jobId, published.runId, key.stage, window, 0, holder, donor.jobId, donor.runId, key.stage, namedWindow, 0, digest))))
    }
    val part = decision(published, 6)
    val foreign = decision(published, 8)
    old.writing { view =>
      view.put(CkRefRow.row(StoredReference(published.jobId, published.runId, part.stage, 6, 0, part.inputHash,
        donor.jobId, donor.runId, part.stage, 6, 1, IndexCheckpoints.hash(value("not a decision")))))
      view.put(CkRefRow.row(StoredReference(published.jobId, published.runId, foreign.stage, 8, 0, foreign.inputHash,
        other.jobId, other.runId, foreign.stage, 8, 0, IndexCheckpoints.hash(value("another source")))))
    }
    old.checkpoint(published, decision(published, 5).copy(contentHash = None), value("original"))
    val falseCandidate = IndexCheckpoints.annotation(published, 9, input(99)).copy(contentHash = decision(published, 1).contentHash)
    old.checkpoint(published, falseCandidate, value("higher-ranked but unverified"))
    store(old).storePublication(published, Nil)
    val id = source(old, first.sessionId).published.get.generation
    val generation = generationOf(old, first.sessionId, id)
    old.writing { view =>
      view.delete(ChronicleKinds.LVer.name, ChronicleKinds.LVer.key(generation.lineage, 0))
      Points.kinds.foreach(lane => view.delete(ChronicleKinds.LSeg.name, LSegRow.key(Segment(id, lane, 0, (0, 0L), Points.Open, id, Segment.Open))))
      val source = SrcRow.value(view.get(SrcRow.kind.name, SrcRow.kind.key(first.sessionId)).get)
      view.put(SrcRow.row(source.copy(published = Some(PublishedGeneration.Flat(id, generation.revision)))))
      view.put(GenRow.row(generation.copy(version = None)))
      val checkpointKey = CkptRow.key(published.jobId, published.runId, IndexingStage.Annotation, 5, 0)
      val checkpoint = view.get(CkptRow.kind.name, checkpointKey).map(CkptRow.value).get
      view.put(CkptRow.row(checkpoint.copy(output = IndexCheckpoints.hash(value("corrupt")))))
    }
    val (storage, _) = changed(fixture, old, published, 5)
    val replaced = claimed(storage)
    storage.checkpoint(replaced, decision(replaced, 7), value("tempting same-profile hash"))
    store(storage).advance((lease + 1).seconds)
    append(storage, first.sessionId, replaced.revision, 6)
    val next = claimed(storage)
    def ask(window: Int, expected: Boolean = true): WindowDecision = storage.windowDecision(next, decision(next, window), expected)
    assertEquals(ask(0, false), WindowDecision.Reused(value("donor 0")))
    assertEquals(storage.checkpoint(next, decision(next, 0).copy(contentHash = None)), Some(value("donor 0")))
    val before = (state(fixture), slots(fixture))
    assertEquals(ask(1), unmatched(id, Some(0), Held.Reference, Matched.Nothing, true))
    assertEquals(ask(2), unmatched(id, Some(0), Held.Reference, Matched.Input, true))
    assertEquals(ask(3), unmatched(id, Some(0), Held.Reference, Matched.Named, true))
    assertEquals(code(ask(5))._1, "internal")
    assertEquals(ask(6), unmatched(id, Some(0), Held.Reference, Matched.Input, true))
    assertEquals(ask(7), unmatched(id, Some(0), Held.Nothing, Matched.Nothing, false))
    assertEquals(ask(8), unmatched(id, Some(0), Held.Reference, Matched.Input, true))
    assertEquals((state(fixture), slots(fixture)), before)
    assertEquals(ask(1, false), WindowDecision.Reused(value("donor 1")))
    assertEquals(ask(7, false), WindowDecision.Reused(value("tempting same-profile hash")))
  }}

  test("the pointed retired other-space generation still makes a window expected even with a matching hash candidate") { ClickHouseFixture { fixture =>
    val old = started(fixture)
    val first = old.ingest("a", request(messages(0, 3)))
    val donor = claimed(old)
    old.checkpoint(donor, decision(donor, 0), value("older matching hash"))
    store(old).advance((lease + 1).seconds)
    append(old, first.sessionId, 1, 4)
    val root = claimed(old)
    store(old).storePublication(root, Nil)
    val id = source(old, first.sessionId).published.get.generation
    val generation = generationOf(old, first.sessionId, id)
    old.writing(_.put(GenRow.row(generation.copy(retired = true))))
    val (storage, _) = changed(fixture, old, root, 5)
    val next = claimed(storage)
    assertEquals(storage.publishedContent(next), Some(PublishedContent(id, root.revision, 4)))
    val before = slots(fixture)
    assertEquals(storage.windowDecision(next, decision(next, 0), true),
      unmatched(id, None, UnmatchedDecision.Held.Nothing, UnmatchedDecision.Matched.Nothing, false))
    assertEquals((slots(fixture), references(storage, next.jobId)), (before, Vector.empty))
    assertEquals(storage.windowDecision(next, decision(next, 0), false), WindowDecision.Reused(value("older matching hash")))
  }}

  test("a mismatched lineage version cannot grant priority to its job or that job's references") { ClickHouseFixture { fixture =>
    val old = started(fixture)
    val first = old.ingest("a", request(messages(0, 3)))
    val root = claimed(old)
    store(old).storePublication(root, Nil)
    val id = source(old, first.sessionId).published.get.generation
    def donor(expected: Int, label: String): Claim = {
      append(old, first.sessionId, expected, expected + 3)
      val next = claimed(old)
      (0 to 1).foreach(window => old.checkpoint(next, decision(next, window), value(label)))
      next
    }
    val older = donor(1, "older")
    store(old).advance((lease + 1).seconds)
    val newer = donor(2, "newer")
    val (storage, _) = changed(fixture, old, newer, 6)
    val next = claimed(storage)
    old.writing(_.put(LVerRow.row(StoredVersion(id, 0, id, older.runId, older.jobId))))
    val byRun = storage.windowDecision(next, decision(next, 0), false)
    // Next point the version index at a run with no hash posting but with a reference to the older work.
    val bogus = UUID.randomUUID()
    old.writing { view =>
      view.put(LVerRow.row(StoredVersion(id, 0, id, bogus, older.jobId)))
      val key = decision(older, 1)
      view.put(CkRefRow.row(StoredReference(older.jobId, bogus, key.stage, 1, 0, key.inputHash, older.jobId, older.runId,
        key.stage, 1, 0, IndexCheckpoints.hash(value("older")))))
    }
    val byReference = storage.windowDecision(next, decision(next, 1), false)
    assertEquals(List(byRun, byReference), List.fill(2)(WindowDecision.Reused(value("newer"))))
    assertEquals(references(storage, next.jobId).map(ref => ref.sourceJob -> ref.sourceRun), Vector.fill(2)(newer.jobId -> newer.runId))
  }}

  test("the published root's own work keeps priority when its version-index row is missing") { ClickHouseFixture { fixture =>
    val old = started(fixture)
    val worker = ModelFixtures.worker(old, new WindowReuseFixtures.Annotator("goal"), new WindowReuseFixtures.Vectors, config, new WorkerLog().logger)
    val original = messages(0, 128)
    val first = old.ingest("a", request(original))
    assert(worker.once.unsafeRunSync())
    val root = source(old, first.sessionId).published.get
    val publishedRoot = generationOf(old, first.sessionId, root.generation)
    append(old, first.sessionId, first.revision, 138)
    assert(worker.once.unsafeRunSync())
    val child = source(old, first.sessionId).published.get
    assertEquals(generationOf(old, first.sessionId, child.generation).parent, Some(root.generation))

    append(old, first.sessionId, child.revision, 139)
    val newer = claimed(old)
    val (window, actual) = PublishedDecisionCases.inputs(original, "goal").head
    old.checkpoint(newer, IndexCheckpoints.annotation(newer, 0, actual), value("newer unpublished decision"))
    val (storage, _) = changed(fixture, old, newer, 140)
    val next = claimed(storage)
    val key = IndexCheckpoints.annotation(next, 0, actual)
    old.writing(_.delete(ChronicleKinds.LVer.name, ChronicleKinds.LVer.key(root.lineage, root.version)))
    assertEquals(storage.windowDecision(next, key, true),
      unmatched(child.generation, None, UnmatchedDecision.Held.Nothing, UnmatchedDecision.Matched.Nothing, false))
    val reused = storage.windowDecision(next, key, false)
    val observer = fixture.storage(fixture.engine(), spaced)
    assertEquals(references(observer, next.jobId).map(ref => (ref.sourceJob, ref.sourceRun, ref.sourceWindow)),
      Vector((publishedRoot.job, publishedRoot.run, key.window)))
    assertEquals(reused, WindowDecision.Reused(PublishedDecisionCases.decisionOf(window, "goal")))
  }}

  test("a root's exact referenced coordinates outrank an earlier page of hash postings") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val first = storage.ingest("a", request(messages(0, 3)))
    val donor = claimed(storage)
    val key = decision(donor, 0)
    val beyond = Checkpoints.Candidates
    storage.checkpoint(donor, key, value("first page"))
    storage.checkpoint(donor, key.copy(window = beyond), value("root referenced"))
    storage.writing { view =>
      val body = view.get(CkptRow.kind.name, CkptRow.key(donor.jobId, donor.runId, key.stage, 0, 0)).map(CkptRow.value).get
      (1 until beyond).foreach { window =>
        val checkpoint = body.copy(window = window)
        view.put(CkptRow.row(checkpoint))
        view.put(CkHashRow.row(CkHashRow.of(donor.sessionId, donor.profile, donor.revision, checkpoint, key.contentHash.get)))
      }
    }
    store(storage).advance((lease + 1).seconds)
    append(storage, first.sessionId, 1, 4)
    val root = claimed(storage)
    val rootKey = decision(root, 0)
    storage.writing(_.put(CkRefRow.row(StoredReference(root.jobId, root.runId, rootKey.stage, 0, 0, rootKey.inputHash,
      donor.jobId, donor.runId, key.stage, beyond, 0, IndexCheckpoints.hash(value("root referenced"))))))
    store(storage).storePublication(root, Nil)
    append(storage, first.sessionId, 2, 5)
    val next = claimed(storage)
    register(storage, spaced)
    val start = System.nanoTime()
    assertEquals(storage.windowDecision(next, decision(next, 0), true), WindowDecision.Reused(value("root referenced")))
    println(s"chronicle-clickhouse decision fallback ${beyond + 1} postings in ${(System.nanoTime() - start).nanos.toMillis} ms")
    assertEquals(references(storage, next.jobId).map(ref => ref.sourceJob -> ref.sourceWindow), Vector(donor.jobId -> beyond))
  }}

  test("a mass retry's exact renewed run keeps own work, then isolates misses; a later run of the same job does not") { ClickHouseFixture { fixture =>
    val old = started(fixture)
    old.ingest("a", request(messages(0, 3)))
    val published = claimed(old)
    old.checkpoint(published, decision(published, 0), value("published"))
    store(old).storePublication(published, Nil)
    val (storage, receipt) = changed(fixture, old, published, 4)
    val failed = claimed(storage)
    storage.fail(failed, UnmatchedDecision.code, IndexingStage.Annotation)
    val retries = new ClickHouseMassRetry(IndexProfileCatalog.current(spaced), storage.indexingPolicy, CohortRetirement)
    val plan = storage.reading(retries.plan(_, "a"))
    assertEquals(storage.writing(retries(_, "a", UUID.randomUUID(), plan.targetProfile, plan.selectionHash, true)).counts.renewed, 1L)
    val isolated = claimed(storage)
    assertNotEquals(isolated.runId, failed.runId)
    storage.checkpoint(isolated, decision(isolated, 1), value("own"))
    val before = slots(fixture)
    for (flag <- List(true, false)) {
      assertEquals(storage.windowDecision(isolated, decision(isolated, 1), flag), WindowDecision.Accepted(value("own")))
      assertEquals(storage.windowDecision(isolated, decision(isolated, 0), flag), WindowDecision.Undecided)
    }
    assertEquals(storage.publishedContent(isolated), None)
    assertEquals(slots(fixture), before)
    val earlier = jobOf(storage, receipt.jobId)
    storage.writing(JobRows.put(_, earlier.copy(state = JobState.Queued, run = UUID.randomUUID(), until = None)))
    val later = claimed(storage)
    assertEquals(later.jobId, isolated.jobId)
    assertEquals(storage.windowDecision(later, decision(later, 0), false), WindowDecision.Reused(value("published")))
  }}

  test("a lost reference commit response and replay keep one reference; all decision reads lose authority at logical purge") { ClickHouseFixture { fixture =>
    import ponygirls.clickhouse.{Fault, FaultProxy}
    val (engine, wire) = fixture.proxied()
    val storage = started(fixture, engine)
    val scene = new Scene(storage); import scene.{next, second}
    register(storage, spaced)
    val before = slots(fixture)
    val lost = new AtomicBoolean(false)
    wire.arm(FaultProxy.commit, Fault.DropAnswer(() => lost.set(true)))
    val key = decision(next, 0)
    assertEquals(storage.windowDecision(next, key, true), WindowDecision.Reused(value("earlier 0")))
    assert(lost.get())
    val other = fixture.storage(fixture.engine(), config)
    assertEquals(other.windowDecision(next, key, false), WindowDecision.Accepted(value("earlier 0")))
    assertEquals((references(other, next.jobId).size, slots(fixture)), (1, before + 1L))
    assert(other.mutations.mutate("a")(_.purge(second.sessionId)))
    val erased = (state(fixture), slots(fixture))
    assert(erased._1.contains(CkRefRow.kind.name -> CkRefRow.key(next.jobId, next.runId, key.stage, key.window, key.part)))
    assertEquals(List(code(storage.checkpoint(next, key))._1, code(storage.windowWork(next, key))._1,
      code(storage.windowDecision(next, key, true))._1, code(storage.windowDecision(next, key, false))._1,
      code(storage.publishedContent(next))._1), List.fill(5)("stale-claim"))
    assertEquals((state(fixture), slots(fixture)), erased)
  }}

  test("an expected miss is terminal at annotation without authorization, a model call or a publication switch") { ClickHouseFixture { fixture =>
    val old = started(fixture)
    val first = old.ingest("a", request(messages(0, 3)))
    val published = claimed(old)
    store(old).storePublication(published, Nil)
    val pin = old.session("a", first.sessionId).view
    val (storage, receipt) = changed(fixture, old, published, 3)
    val (annotator, vectors, log) = (new WindowReuseFixtures.Annotator("goal"), new WindowReuseFixtures.Vectors, new WorkerLog)
    assert(ModelFixtures.worker(storage, annotator, vectors, spaced, log.logger).once.unsafeRunSync())
    val record = store(storage).job(receipt.jobId)
    assertEquals((record.state, record.attempts, record.error, record.stage), (JobState.Failed, 1, Some(UnmatchedDecision.code), Some(IndexingStage.Annotation)))
    assertEquals((annotator.calls.get, vectors.calls.get, taken(fixture)), (0, 0, 0))
    assertEquals(storage.session("a", first.sessionId).view.generationId, pin.generationId)
  }}
}
