package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** What a job reads of its source's publication and phase W's read of a window's decision on the ClickHouse storage
  * (slice A3-3; `IndexCheckpoints.publishedContent` and `windowDecision`, `CheckpointPorts`): each answer of the first
  * from the rows this store keeps; the second as `windowWork` reads where one embedding space of the claim's
  * annotation identity is registered; and its refusal where a second one is, by the read and by the unit, with nothing
  * written. The contract of the two members across a change of the embedding space (PublishedDecisionContract,
  * EmbeddingSpaceJobContract) has no leg on this store until slice A3-4 builds the rule of that state: these cases
  * state what its cases of one space state, by this store's own rows where a case there needs a part this store
  * lacks (an owner's retry, slice A5; a process under another space, A3-4). What the two members cost is
  * ClickHouseJobCostsTest's and ClickHousePublicationCostsTest's. */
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
  /** What the refusal of a decision's read says where a second embedding space is registered. */
  private val notBuilt = "IndexCheckpoints.windowDecision where a second embedding space of the claim's annotation identity is registered is not built on ClickHouse yet (slice A3-4 of the design)"
  private def references(storage: ClickHouseStorage, job: UUID): Vector[StoredReference] = storage.reading(_.range(CkRefRow.kind.page(job)(None, 100)).map(CkRefRow.value))
  /** How many rows the store holds of the references and of the annotation ledger, of every job. */
  private def taken(fixture: ClickHouseFixture): Int = state(fixture).keysIterator.count((kind, _) => kind == ChronicleKinds.CkRef.name || kind == ChronicleKinds.Att.name)
  /** A session of owner `a` whose first revision's run accepted a decision for the input of each of its first three
    * windows, and the claim of its second revision's job: a read of the decision of one of those windows finds a
    * decision to take, and one of a later window finds none. */
  private final class Scene(val storage: ClickHouseStorage, nextLease: Int = lease) {
    val view: ClickHouseStore = store(storage)
    val first: IngestReceipt = storage.ingest("a", request(messages(0, 3)))
    val earlier: Claim = claimed(storage)
    (0 to 2).foreach(window => storage.checkpoint(earlier, decision(earlier, window), value(s"earlier $window")))
    view.advance((lease + 1).seconds)
    val second: IngestReceipt = storage.ingest("a", request(messages(0, 5), Some(view.headSnapshot("a", first.sessionId).source), 1))
    val next: Claim = storage.claim(storage.knownProfiles, ClaimScope.Owner("a"), nextLease).getOrElse(fail("no job of a to claim"))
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
        retired = false, published = true)))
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

  test("the published generation is a job's publication only where its profile and the claim's are registered profiles of one annotation identity: nothing for a claim of another annotation identity, and for a generation whose profile no start registered; the generation of a second profile of the identity on the claim's space, and of another embedding space of the identity, is answered as one of the claim's own profile, for a claim of either space; where that second space is registered the publication is answered as before and the read of a decision is refused") { ClickHouseFixture { fixture =>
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
    // A start under another embedding space of the annotation identity registers its profile: the publication is
    // answered as before, for the claim of the publication's own profile and for a claim of the other space, and a
    // decision's read is refused for both.
    val moved = started(fixture, fixture.engine(), spaced)
    assertEquals(storage.publishedContent(own), answer)
    assertEquals(intercept[NotBuilt](storage.windowDecision(own, decision(own, 0), true)).getMessage, notBuilt)
    val changed = next(moved, 9, 3)
    assertEquals((changed.profile == own.profile, moved.publishedContent(changed)), (false, answer))
    assertEquals(intercept[NotBuilt](moved.windowDecision(changed, decision(changed, 0), false)).getMessage, notBuilt)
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

  test("where a second embedding space of the claim's annotation identity is registered the read of a window's decision is refused as not built (slice A3-4), for a window with a decision to take and for one without, whatever the caller says of the window, and is never answered as with one space; nothing is written; a claim that is not current and a key that is no decision's are refused first, as with one space; the read of an embedding part answers as before") { ClickHouseFixture { fixture =>
    val scene = new Scene(started(fixture)); import scene.{storage, earlier, next}
    // A start under another embedding space registers its profile, and retargets nobody on this store.
    started(fixture, fixture.engine(), spaced)
    val before = (state(fixture), slots(fixture))
    for (published <- List(true, false); window <- List(0, 7))
      assertEquals(intercept[NotBuilt](storage.windowDecision(next, decision(next, window), published)).getMessage, notBuilt, s"window $window, published $published")
    assertEquals(code(storage.windowDecision(earlier, decision(earlier, 0), true))._1, "stale-claim")
    assertEquals(code(storage.windowDecision(next, decision(next, 0).copy(part = 1), true))._1, "internal")
    assertEquals(storage.publishedContent(next), None)
    assertEquals(storage.windowWork(next, IndexCheckpoints.key(next, IndexingStage.Embedding, 0, 0, "synthetic-space", input(0))), None)
    assertEquals((state(fixture), slots(fixture)), before)
    assertEquals(taken(fixture), 0)
  }}

  test("a start that registers a second embedding space after the read of a decision found a decision to take, and before the unit that records the reference: the unit decides again at its own head and is refused as not built; it leaves no row behind, no reference and no authorization, and the store holds what the start wrote and nothing else") { ClickHouseFixture { fixture =>
    val gate = new UnitGate
    val gated = fixture.storage(fixture.engine(), config, fixture.limits, gate); gated.start(declared(), _ => ())
    val scene = new Scene(gated); import scene.{storage, next}
    val (once, made) = (new AtomicBoolean(true), new java.util.concurrent.ConcurrentLinkedQueue[String])
    gate.before = name => { made.add(name); if (name == Units.WindowDecision && once.getAndSet(false)) { started(fixture, fixture.engine(), spaced); () } }
    val before = state(fixture)
    val refused = try intercept[NotBuilt](storage.windowDecision(next, decision(next, 0), true)) finally gate.before = _ => ()
    assertEquals((refused.getMessage, made.asScala.toList), (notBuilt, List(Units.WindowDecision)))
    val after = state(fixture)
    val registered = profile(spaced)
    assertEquals(after.keySet -- before.keySet, Set(ChronicleKinds.Space.name -> SpaceRow.kind.key(registered.embedding.id), ChronicleKinds.Profile.name -> ProfileRow.kind.key(registered.profile)))
    assertEquals(after.filter((key, _) => before.contains(key)), before)
    assertEquals((taken(fixture), references(storage, next.jobId)), (0, Vector.empty))
  }}

  test("a start that registers a second embedding space while the unit that records the reference is open: the unit, which read one space at its head, is refused for the other writer and nothing of it exists; made again, as a worker makes a unit that was refused so, the read is refused as not built") { ClickHouseFixture { fixture =>
    val gate = new UnitGate
    val gated = fixture.storage(fixture.engine(), config, fixture.limits, gate); gated.start(declared(), _ => ())
    val scene = new Scene(gated); import scene.{storage, next}
    gate.inside = name => if (name == Units.WindowDecision) { gate.inside = _ => (); started(fixture, fixture.engine(), spaced); () }
    assertEquals(tried(storage.windowDecision(next, decision(next, 0), true)), Left(StorageFailureClass.ConflictWithWriter))
    assertEquals((taken(fixture), references(storage, next.jobId)), (0, Vector.empty))
    assertEquals(intercept[NotBuilt](storage.windowDecision(next, decision(next, 0), true)).getMessage, notBuilt)
    assertEquals((taken(fixture), references(storage, next.jobId)), (0, Vector.empty))
  }}

  test("a second embedding space of another annotation identity is none of the claim's: where a profile of another annotation identity is registered on another embedding space, and that identity has two spaces, a claim of the suite's own profile reads a window's decision as windowWork reads it, and a claim of that other identity is refused") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    // Another annotation identity on the suite's embedding space and on another one: the start of each of its two
    // deployments registers its profile. The suite's own identity keeps its one space.
    val other = started(fixture, fixture.engine(), annotated)
    started(fixture, fixture.engine(), annotated.copy(embedding = annotated.embedding.copy(revision = "another-space")))
    val scene = new Scene(storage); import scene.{next, reference, view}
    assertEquals(storage.windowDecision(next, decision(next, 7), true), WindowDecision.Undecided)
    assertEquals(storage.windowDecision(next, decision(next, 0), false), WindowDecision.Reused(value("earlier 0")))
    assertEquals(references(storage, next.jobId), Vector(reference(0)))
    // A job of the other identity, on the suite's space: its identity has a second space.
    view.retarget("b", annotated.profile)
    val receipt = other.ingest("b", request(messages(0, 3)))
    val foreign = claimed(other, "b")
    assertEquals((foreign.jobId, foreign.profile), (receipt.jobId, annotated.profile))
    assertEquals(intercept[NotBuilt](other.windowDecision(foreign, decision(foreign, 0), true)).getMessage, notBuilt)
  }}

  test("the lease of a claim is judged by the server at the commit of the unit that records a decision's reference: a claim whose lease ends inside that unit is answered as one that is no longer current, its one block is sent and refused, and no reference exists; the same call afterwards is refused at its read and sends no block") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val gate = new UnitGate
    val gated = fixture.storage(engine, config, fixture.limits, gate); gated.start(declared(), _ => ())
    val scene = new Scene(gated, nextLease = 6); import scene.{storage, next, second, view}
    val leased = jobOf(storage, second.jobId)
    val entered = new AtomicBoolean(false)
    // The unit has read: the lease was valid at its stamp. It goes on once the store's clock has passed the lease's end.
    gate.inside = name => if (name == Units.WindowDecision && entered.compareAndSet(false, true)) while (!view.now.isAfter(java.time.Instant.ofEpochMilli(leased.until.get))) Thread.sleep(50)
    val blocks = slots(fixture)
    var answer = ""
    val statements = sent(wire) { answer = try storage.windowDecision(next, decision(next, 0), true).toString catch { case refused: DomainError => refused.code } finally gate.inside = _ => () }
    assert(entered.get, "the unit that records the reference ran")
    assertEquals((answer, statements.count(_ == "block"), slots(fixture), references(storage, next.jobId), taken(fixture)), ("stale-claim", 1, blocks, Vector.empty[StoredReference], 0), statements.toString)
    val late = sent(wire) { assertEquals(code(storage.windowDecision(next, decision(next, 0), true))._1, "stale-claim") }
    assert(!late.contains("block") && references(storage, next.jobId).isEmpty, late.toString)
  }}

  test("a worker's attempt of a job whose annotation identity has a second embedding space registered ends at the read of its first window's decision: the refusal reaches the worker as the storage raised it, no model is called, nothing is authorized and no reference recorded, and the attempt is recorded as the worker's own fault") { ClickHouseFixture { fixture =>
    val storage = started(fixture); val view = store(storage)
    val job = storage.ingest("a", request(messages(0, 3))).jobId
    started(fixture, fixture.engine(), spaced)
    val (annotator, vectors, log) = (new WindowReuseFixtures.Annotator("goal"), new WindowReuseFixtures.Vectors, new WorkerLog)
    val raised = new java.util.concurrent.ConcurrentLinkedQueue[Throwable]
    val observed = new ForwardingArchive(storage) {
      override def windowDecision(claim: Claim, key: CheckpointKey, published: Boolean): WindowDecision =
        try storage.windowDecision(claim, key, published) catch { case error: Throwable => raised.add(error); throw error }
    }
    assert(ModelFixtures.worker(observed, annotator, vectors, config, log.logger).once.unsafeRunSync(), "a job was claimed")
    assertEquals(raised.asScala.toList.map(error => (error.getClass.getName, error.getMessage)), List((classOf[NotBuilt].getName, notBuilt)))
    assertEquals((annotator.calls.get, vectors.calls.get), (0, 0))
    assertEquals((view.ledger(job, 0), view.references(job), view.acceptedParts(job, IndexingStage.Annotation), taken(fixture)), (Nil, Map.empty[(IndexingStage, Int, Int), (UUID, Int, Int)], 0, 0))
    val record = view.job(job)
    assertEquals((record.state, record.attempts, record.error, record.stage), (JobState.Queued, 1, Some("worker-fault"), None))
    assert(log.lines.exists(_.startsWith(s"job failed jobId=$job code=worker-fault exceptionClass=${classOf[NotBuilt].getName} ")), log.lines.toString)
  }}
}
