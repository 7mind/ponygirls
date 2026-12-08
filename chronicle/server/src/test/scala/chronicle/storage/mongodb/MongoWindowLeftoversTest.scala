package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.Doc

/** What a superseded job kept for its windows, and the bound under which the MongoDB storage removes it
  * (CheckpointLimits.superseded; Windows.superseding, Windows.clearing, WindowLeftovers, CheckpointPorts.clearEnded):
  * within the bound the unit that ends the jobs removes all that they kept and lists nothing; beyond it the unit
  * removes the jobs before the first that does not fit, lists that one and every job after it in one document, and
  * writes no more than the bound and that document; what a listed job kept stays, as the hooks show, and no port
  * reads it; a call of clearEnded with no list reads and answers false, and with one it is a bounded unit that
  * removes windows in the order of their keys and takes off the list the jobs that have none left, until no list is
  * left. The jobs are ended in a unit of the suite's own, by the function that every ending unit of the storage
  * asks, under the bounds of the case, and by an ingest of the next revision of a source whose job a claim took and
  * kept answers for, within the storage's bound and beyond it. */
final class MongoWindowLeftoversTest extends MongoCheckpointCases {
  private val leftovers = WindowLeftovers.collection
  /** Bounds under which a value has at most three chunks and one unit removes `superseded` documents of ended jobs. */
  private def checkpoints(superseded: Int): CheckpointLimits = CheckpointLimits(chunkChars = 1024, valueChunks = 3, windowParts = 10, candidates = 10, superseded = superseded)
  /** What the store keeps of the window `number` of a run of `job`: a partial answer whose kept parts are `chunks`
    * chunks with its chain marker, or, without a chunk, the document that a discarded partial answer leaves. */
  private def window(job: UUID, run: UUID, number: Int, chunks: Int): StoredWindow = {
    val chain = UUID.randomUUID()
    StoredWindow(job, run, 0L, number, Option.when(chunks > 0)(KeptPartial(profile, "content", "input", 1, 8, 2 + number, 1, Vector(2 + number), chain, AnnotationPartials.format, "hash", chunks)),
      Option.when(chunks > 0)(chain))
  }
  /** The windows written as the storage's units write them: each document, and the chunks of its kept parts. */
  private def plant(storage: MongoStorage, windows: Seq[StoredWindow]): Unit = storage.writing { unit =>
    windows.foreach(stored => Windows.putting(stored).and(Values.writing(stored.place, Vector.tabulate(stored.chunks)(number => s"c$number"))).write(unit))
  }
  /** The keys of what the store keeps of `windows`: their documents and the chunks of their kept parts. */
  private def held(windows: Seq[StoredWindow]): Set[(String, String)] =
    windows.flatMap(stored => (Windows.collection.name -> stored.key) +: (0 until stored.chunks).map(number => Values.collection.name -> stored.place.key(number))).toSet
  /** One unit that ends `jobs` superseded as the units of the storage end them: the jobs' documents, and what
    * [[CheckpointPorts.superseding]] decides under `bounds`. Answers what that function counted. */
  private def end(storage: MongoStorage, jobs: Seq[StoredJob], bounds: CheckpointLimits): (Long, Long) = storage.writing { unit =>
    val writes = CheckpointPorts.superseding(unit, jobs.map(_.id), bounds)
    jobs.foreach(job => JobDocs.put(unit, job.superseded))
    writes.write(unit)
    writes.documents -> writes.indexEntries
  }
  /** The same for jobs of which the store holds nothing but what a case planted for their windows. */
  private def ended(storage: MongoStorage, jobs: Seq[UUID], bounds: CheckpointLimits): (Long, Long) = storage.writing { unit =>
    val writes = CheckpointPorts.superseding(unit, jobs, bounds)
    writes.write(unit)
    writes.documents -> writes.indexEntries
  }
  /** The storage's failure for a stored document that cannot be read. */
  private val unreadable = (StorageFailureClass.Fault, Some("stored-row"))
  private def list(first: UUID, jobs: Seq[UUID]): BsonDocument = Doc("_id" -> Doc.text(first.toString), "jobs" -> Doc.texts(jobs.map(_.toString)))
  /** Ids in the order of their keys. */
  private def ordered(count: Int): Vector[UUID] = Vector.fill(count)(UUID.randomUUID()).sortBy(_.toString)
  /** Jobs that are Running under a claim, in the order of their keys. */
  private def running(storage: MongoStorage, count: Int): Vector[Held] = Vector.fill(count)(claimed(storage)).sortBy(_.job.id.toString)
  /** One call of `clearEnded`: its answer, and how many writing units the store committed for it. */
  private def step(storage: MongoStorage): (Boolean, Long) = { val before = head(storage); val left = storage.clearEnded(); left -> (head(storage) - before) }

  test("within the bound the unit that ends jobs removes all that the store kept for their windows, to the last document that the bound holds, and lists nothing: the hooks show no partial answer and no chain marker of them, and a call of clearEnded reads, writes nothing and answers false") { MongoFixture { fixture =>
    val bounds = checkpoints(8)
    val storage = started(fixture, bounded(bounds))
    val Vector(one, two, plain, other) = running(storage, 4)
    // A partial answer of three chunks and a discarded one, five documents; a partial answer of two chunks, three.
    val (first, second) = (Vector(window(one.job.id, one.job.run, 0, 3), window(one.job.id, one.job.run, 1, 0)), Vector(window(two.job.id, two.job.run, 4, 2)))
    val stays = Vector(window(other.job.id, other.job.run, 0, 1))
    plant(storage, first ++ second ++ stays)
    assertEquals(storage.reserveAnnotation(one.claim, decision(one.claim, 0)), AnnotationReservation.Reserved(1))
    val before = kept(fixture)
    assertEquals(hooks(storage).partials(one.job.id).map(_.window) -> hooks(storage).chainMarkers(one.job.id).map(_.nonEmpty), List(0) -> List(true, false))
    val state = head(storage)
    assertEquals(end(storage, Vector(two.job, plain.job, one.job), bounds), (8L, 8L), "the bound's eight documents, and no list")
    assertEquals(head(storage), state + 1)
    assertEquals((before.keySet -- kept(fixture).keySet, kept(fixture)), (held(first ++ second), before -- held(first ++ second)), "their ledgers and another job's window stay")
    assertEquals(rows(fixture, leftovers), Vector.empty)
    List(one, two, plain).foreach { job =>
      assertEquals((hooks(storage).partials(job.job.id), hooks(storage).chainMarkers(job.job.id)), (Nil, Nil))
      assertEquals(storage.reading(JobDocs.get(_, job.job.id)), Some(job.job.superseded))
    }
    assertEquals(hooks(storage).partials(other.job.id).map(_.window), List(0))
    assertEquals(step(storage), (false, 0L))
    assertEquals(kept(fixture), before -- held(first ++ second))
  }}

  test("beyond the bound the ending unit removes what the jobs before the first that does not fit kept, lists that job and every job after it in one document, in the order of their keys, and writes no more than the bound and the list; what the listed jobs kept stays as it was and the hooks show it, but no port reads it: their claims are refused as claims that are no longer current; clearEnded then removes it in one unit and deletes the list, and the next call answers false and writes nothing") { MongoFixture { fixture =>
    val bounds = checkpoints(8)
    val storage = started(fixture, bounded(bounds))
    val Vector(one, two, three, four) = running(storage, 4)
    val (first, second) = (Vector(window(one.job.id, one.job.run, 0, 3), window(one.job.id, one.job.run, 1, 0)), Vector(window(two.job.id, two.job.run, 4, 2)))
    val third = Vector(window(three.job.id, three.job.run, 0, 1))
    plant(storage, first ++ second ++ third)
    val before = kept(fixture)
    assertEquals(end(storage, Vector(four.job, three.job, two.job, one.job), bounds), (9L, 9L), "eight documents of the first two jobs, and the list")
    val listed = (leftovers.name -> three.job.id.toString) -> list(three.job.id, Vector(three.job.id, four.job.id))
    assertEquals(kept(fixture), before -- held(first ++ second) + listed, "the third job kept two documents more than the bound holds, and the fourth was not judged")
    List(one, two, three, four).foreach(job => assertEquals(storage.reading(JobDocs.get(_, job.job.id)), Some(job.job.superseded)))
    // The hooks answer what is stored.
    val view = hooks(storage)
    assertEquals((view.partials(one.job.id), view.chainMarkers(one.job.id), view.partials(two.job.id), view.chainMarkers(two.job.id)), (Nil, Nil, Nil, Nil))
    assertEquals(view.partials(three.job.id), third.flatMap(stored => stored.partial.map(partial => PartialRecord(0, partial.covered, 1, partial.stops.toList, partial.chain, 1))).toList)
    assertEquals(view.chainMarkers(three.job.id), List(third.head.active))
    // No port reads it: every read and write of a window is under a current claim of its job.
    val key = decision(three.claim, 0)
    val state = (kept(fixture), head(storage))
    assertEquals(refusal(storage.loadPartial(three.claim, key)), stale)
    assertEquals(refusal(storage.reserveAnnotation(three.claim, key, true)), stale)
    assertEquals(refusal(storage.discardPartial(three.claim, key)), stale)
    assertEquals(refusal(storage.continueAnnotation(three.claim, key, 1, AnnotationPartial(ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(3, 0), false, "goal", Nil))), 8, 3, 2,
      Vector(2, 3), third.head.active.get))), stale)
    assertEquals(refusal(storage.acceptAnnotation(three.claim, key, 1, 1, value("decision"))), stale)
    assertEquals((kept(fixture), head(storage)), state)
    // One unit removes the third job's window with its chunk and, both jobs having nothing left, the list.
    assertEquals(step(storage), (false, 1L))
    assertEquals(kept(fixture), before -- held(first ++ second ++ third))
    assertEquals((view.partials(three.job.id), view.chainMarkers(three.job.id)), (Nil, Nil))
    assertEquals(step(storage), (false, 0L))
  }}

  test("a job that kept more than the bound loses nothing in the unit that ends it, which writes the list alone; each call of clearEnded then is one unit that removes the next windows in the order of their keys, as many as the bound holds with the chunks of their kept parts, and answers true while a window is left; the unit that removes the last deletes the list, and no unit writes more than the bound and the list") { MongoFixture { fixture =>
    val bounds = checkpoints(4)
    val storage = started(fixture, bounded(bounds))
    val job = claimed(storage).job
    // Four documents, one, three, two and four.
    val windows = Vector(3, 0, 2, 1, 3).zipWithIndex.map((chunks, number) => window(job.id, job.run, number, chunks))
    plant(storage, windows)
    val before = kept(fixture)
    assertEquals(end(storage, Vector(job), bounds), (1L, 1L))
    val listed = (leftovers.name -> job.id.toString) -> list(job.id, Vector(job.id))
    assertEquals(kept(fixture), before + listed)
    // A storage whose units hold the bound and the list, and, for the last window, storages whose units hold a
    // document or an index entry less than that window and the list are.
    def under(unit: UnitBounds): MongoStorage = fixture.storage(fixture.store(), config, bounded(bounds).copy(unit = unit), UnitSeam.none)
    val exact = under(UnitBounds(5, 5))
    assertEquals(step(exact), (true, 1L))
    assertEquals(kept(fixture), before -- held(windows.take(1)) + listed)
    assertEquals(step(exact), (true, 1L))
    assertEquals(kept(fixture), before -- held(windows.take(3)) + listed, "a discarded window's document and a window of three documents")
    assertEquals(step(exact), (true, 1L))
    assertEquals(kept(fixture), before -- held(windows.take(4)) + listed, "the next window alone: the one after it is beyond the bound")
    List(UnitBounds(4, 5), UnitBounds(5, 4)).foreach { narrow =>
      val state = (kept(fixture), head(storage))
      assertEquals(failed(under(narrow).clearEnded()), (StorageFailureClass.UnitTooLarge, Some("unit-bounds")), "a window of four documents, which no unit of such bounds wrote, and the list are five")
      assertEquals((kept(fixture), head(storage)), state)
    }
    assertEquals(step(exact), (false, 1L))
    assertEquals(kept(fixture), before -- held(windows))
    assertEquals(step(exact), (false, 0L))
  }}

  test("a step counts everything that it writes, the list's document with the windows, and takes no more windows than its unit holds: under bounds of a unit that are no more than the storage's bound of what a unit removes of ended jobs, every call removes a window and is within the bounds, the last one with the list, and the calls end with false and nothing left") { MongoFixture { fixture =>
    val bounds = checkpoints(4)
    val storage = started(fixture, bounded(bounds))
    val Vector(one, two) = ordered(2)
    val run = UUID.randomUUID()
    // Four windows of a document and a chunk each, and a job that kept nothing.
    val windows = Vector.tabulate(4)(number => window(one, run, number, 1))
    plant(storage, windows)
    val before = kept(fixture)
    assertEquals(ended(storage, Vector(one, two), bounds), (1L, 1L))
    val listed = (leftovers.name -> one.toString) -> list(one, Vector(one, two))
    // A unit of four documents: three of windows beside the list's, so a window a step.
    val narrow = fixture.storage(fixture.store(), config, bounded(bounds).copy(unit = UnitBounds(4, 100)), UnitSeam.none)
    (1 to 3).foreach { removed =>
      assertEquals(step(narrow), (true, 1L))
      assertEquals(kept(fixture), before -- held(windows.take(removed)) + listed)
    }
    assertEquals(step(narrow), (false, 1L))
    assertEquals(kept(fixture), before -- held(windows))
    assertEquals(step(narrow), (false, 0L))
    // The same where the index entries of a unit are the fewer.
    plant(storage, windows)
    assertEquals(ended(storage, Vector(one), bounds), (1L, 1L))
    val fewer = fixture.storage(fixture.store(), config, bounded(bounds).copy(unit = UnitBounds(100, 3)), UnitSeam.none)
    assertEquals(Iterator.continually(step(fewer)).take(5).toList, List.fill(3)((true, 1L)) ++ List((false, 1L), (false, 0L)))
    assertEquals(kept(fixture), before -- held(windows))
  }}

  test("a statement of the ending unit that answers its limit read the windows of its last job in part: that job and the jobs after it are listed, with those that kept nothing, and the jobs before it lose what they kept; the step that reaches a job without a window takes it off the list") { MongoFixture { fixture =>
    val bounds = checkpoints(4)
    val storage = started(fixture, bounded(bounds))
    val Vector(one, two, three) = ordered(3)
    val (first, second) = (Vector.tabulate(3)(number => window(one, UUID.randomUUID(), number, 0)), { val run = UUID.randomUUID(); Vector.tabulate(3)(number => window(two, run, number, 0)) })
    plant(storage, first ++ second)
    val before = kept(fixture)
    // Five windows are read of the six: the first job's three and two of the second's.
    assertEquals(ended(storage, Vector(three, one, two, one), bounds), (4L, 4L))
    val listed = (leftovers.name -> two.toString) -> list(two, Vector(two, three))
    assertEquals(kept(fixture), before -- held(first) + listed)
    assertEquals(step(storage), (false, 1L))
    assertEquals(kept(fixture), before -- held(first ++ second))
    // Jobs that keep the bound's documents exactly, and one window more of the job after them: the statement asks
    // for one window more than the bound holds, and finds it.
    val Vector(four, five, six) = ordered(3)
    val (whole, more) = (Vector.tabulate(4)(number => window(four, UUID.randomUUID(), number, 0)), Vector(window(five, UUID.randomUUID(), 0, 0)))
    plant(storage, whole ++ more)
    assertEquals(ended(storage, Vector(four, five, six), bounds), (5L, 5L))
    assertEquals(kept(fixture), before -- held(first ++ second) ++ held(more).map(key => key -> Windows.document(more.head)) + ((leftovers.name -> five.toString) -> list(five, Vector(five, six))))
    assertEquals(step(storage), (false, 1L))
    assertEquals(kept(fixture), before -- held(first ++ second))
  }}

  test("a list of more jobs than one statement asks for is cleared a hundred jobs a step: a step reads the windows of the first hundred jobs of the list, and the jobs that it finds without a window leave the list with those whose windows it removed") { MongoFixture { fixture =>
    val bounds = checkpoints(4)
    val storage = started(fixture, bounded(bounds))
    val jobs = ordered(2 * Windows.JobsAsked + 50)
    val keeping = Vector(0, Windows.JobsAsked - 1, Windows.JobsAsked, jobs.size - 1).map(index => window(jobs(index), UUID.randomUUID(), 0, 1))
    plant(storage, keeping)
    val before = kept(fixture)
    // The first hundred jobs keep four documents, the bound; the next statement finds a window beyond it.
    assertEquals(ended(storage, scala.util.Random.shuffle(jobs), bounds), (5L, 5L))
    val rest = jobs.drop(Windows.JobsAsked)
    assertEquals(kept(fixture), before -- held(keeping.take(2)) + ((leftovers.name -> rest.head.toString) -> list(rest.head, rest)))
    assertEquals(step(storage), (true, 1L))
    assertEquals(kept(fixture), before -- held(keeping.take(3)) + ((leftovers.name -> rest.head.toString) -> list(rest.head, rest.drop(Windows.JobsAsked))),
      "the list keeps its key, and names the jobs that no step has asked for")
    assertEquals(step(storage), (false, 1L))
    assertEquals(kept(fixture), before -- held(keeping))
  }}

  test("a window whose kept parts alone are more than the bound, written under other bounds, is removed whole by the step that reaches it: every step removes something; and of two lists the steps clear the one of the lower key first and answer true while the other is left") { MongoFixture { fixture =>
    val bounds = checkpoints(4)
    val storage = started(fixture, bounded(bounds))
    val Vector(one, two) = ordered(2)
    val large = Vector(window(one, UUID.randomUUID(), 0, 9), window(one, UUID.randomUUID(), 1, 1))
    val small = { val run = UUID.randomUUID(); Vector.tabulate(5)(number => window(two, run, number, 0)) }
    plant(storage, large ++ small)
    val before = kept(fixture)
    // Each job is ended by a unit of its own, the one of the higher key first.
    assertEquals(ended(storage, Vector(two), bounds), (1L, 1L))
    assertEquals(ended(storage, Vector(one), bounds), (1L, 1L))
    val lists = Map((leftovers.name -> one.toString) -> list(one, Vector(one)), (leftovers.name -> two.toString) -> list(two, Vector(two)))
    assertEquals(kept(fixture), before ++ lists)
    val byKey = large.sortBy(_.key)
    assertEquals(step(storage), (true, 1L))
    assertEquals(kept(fixture), before -- held(byKey.take(1)) ++ lists, "the first window in the order of the keys, whatever it measures")
    assertEquals(step(storage), (true, 1L))
    assertEquals(kept(fixture), before -- held(large) ++ lists - (leftovers.name -> one.toString), "the first list is gone, and the second is left")
    assertEquals(step(storage), (true, 1L))
    assertEquals(kept(fixture), before -- held(large) -- held(small.take(4)) ++ lists - (leftovers.name -> one.toString))
    assertEquals(step(storage), (false, 1L))
    assertEquals(kept(fixture), before -- held(large ++ small))
  }}

  test("a list is a document of its first job's id and the ids of its jobs as text, in the order of their keys; one that was not written so is no list: without a job, with a job twice or out of order, with a job that is no id, under a key that is no id, or without its jobs, it is a stored row that cannot be read, and clearEnded removes nothing by it") { MongoFixture { fixture =>
    val bounds = checkpoints(4)
    val storage = started(fixture, bounded(bounds))
    val Vector(one, two) = ordered(2)
    plant(storage, Vector.tabulate(5)(number => window(one, UUID.randomUUID(), number, 0)))
    assertEquals(ended(storage, Vector(two, one), bounds), (1L, 1L))
    assertEquals(rows(fixture, leftovers), Vector(list(one, Vector(one, two))))
    assertEquals(storage.reading(WindowLeftovers.first(_, 2)), Vector(StoredLeftover(one, Vector(one, two))))
    assertEquals(fixture.indexes(leftovers.name), Set.empty)
    val state = kept(fixture)
    def broken(document: BsonDocument)(using munit.Location): Unit = {
      storage.writing(_.in(leftovers.name).put(document))
      assertEquals(failed(storage.clearEnded()), unreadable)
      assertEquals(kept(fixture) - (leftovers.name -> one.toString), state - (leftovers.name -> one.toString))
    }
    broken(Doc("_id" -> Doc.text(one.toString), "jobs" -> Doc.texts(Nil)))
    broken(list(one, Vector(one, one)))
    broken(list(one, Vector(two, one)))
    broken(Doc("_id" -> Doc.text(one.toString), "jobs" -> Doc.texts(List(one.toString, "no id"))))
    broken(Doc("_id" -> Doc.text(one.toString), "jobs" -> Doc.array(List(Doc.text(one.toString), Doc.int(7)))))
    broken(Doc("_id" -> Doc.text(one.toString), "jobs" -> Doc.text(one.toString)))
    broken(Doc("_id" -> Doc.text(one.toString)))
    storage.writing(_.in(leftovers.name).delete(one.toString))
    storage.writing(_.in(leftovers.name).put(Doc("_id" -> Doc.text("no id"), "jobs" -> Doc.texts(List(one.toString)))))
    assertEquals(failed(storage.clearEnded()), unreadable)
    storage.writing(_.in(leftovers.name).delete("no id"))
    storage.writing(_.in(leftovers.name).put(list(one, Vector(one, two))))
    assertEquals(step(storage), (true, 1L))
    assertEquals(step(storage), (false, 1L))
    assertEquals(kept(fixture), Map.empty)
  }}

  /** A source of owner a whose first revision's job a claim took and kept the answers of `windows` windows for, and
    * which a failure of the attempt queued again: the first request, the job and the claim that held it. */
  private def kept(storage: MongoStorage, windows: Int): (chronicle.api.IngestRequest, UUID, Claim) = {
    val first = Fixtures.snapshot()
    val job = storage.ingest("a", first).jobId
    val claim = storage.claim(IndexProfileCatalog.current(config).knownProfiles, ClaimScope.Owner("a"), lease).getOrElse(fail("the job is claimed"))
    assertEquals(claim.jobId, job)
    (0 until windows).foreach { number =>
      val key = decision(claim, number)
      assertEquals(storage.reserveAnnotation(claim, key, false), AnnotationReservation.Reserved(1))
      storage.continueAnnotation(claim, key, 1, AnnotationPartial(ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(2, 0), false, "goal", Nil))), 8, 2, 1,
        Vector(2), UUID.randomUUID()))
    }
    storage.fail(claim, "synthetic-failure")
    assertEquals(storage.reading(JobDocs.get(_, job)).map(_.state), Some(chronicle.api.JobState.Queued))
    (first, job, claim)
  }

  test("an ingest that ends its source's job superseded removes what the job kept for its windows in the unit that names the revision: the hooks show no partial answer and no chain marker of the job, nothing is listed, and its ledger stays") { MongoFixture { fixture =>
    val storage = started(fixture)
    val (first, job, claim) = kept(storage, 3)
    val view = hooks(storage)
    assertEquals((view.partials(job).map(_.window), view.chainMarkers(job).map(_.nonEmpty), view.ledger(job, 0).map(_.reason)), (List(0, 1, 2), List(true, true, true), List(Some(AnnotationAttempts.continuedReason))))
    val before = head(storage)
    assertEquals(storage.ingest("a", first.copy(requestId = UUID.randomUUID(), expectedRevision = 1)).revision, 2)
    assertEquals(head(storage), before + 1, "one unit names the revision and ends the job with what it kept")
    assertEquals(storage.reading(JobDocs.get(_, job)).map(stored => stored.state -> stored.error), Some(chronicle.api.JobState.Failed -> Some(Jobs.supersededRevision)))
    assertEquals((view.partials(job), view.chainMarkers(job), view.ledger(job, 0).map(_.reason)), (Nil, Nil, List(Some(AnnotationAttempts.continuedReason))))
    assertEquals((rows(fixture, Windows.collection), rows(fixture, Values.collection), rows(fixture, leftovers)), (Vector.empty, Vector.empty, Vector.empty))
    assertEquals(refusal(storage.loadPartial(claim, decision(claim, 0))), stale)
    assertEquals(step(storage), (false, 0L))
  }}

  test("an ingest whose naming unit ends a job that kept more than the storage's bound holds names its revision all the same, in one unit: the unit lists the job beside the revision and removes nothing of what the job kept, which the hooks show and no port reads; the next revision's job is claimed and served meanwhile; clearEnded then removes what was kept, a bounded unit a call, and the job's ledger stays") { MongoFixture { fixture =>
    val storage = started(fixture, bounded(checkpoints(4)))
    // Three windows, a document and a chunk each: six documents, two more than a unit removes.
    val (first, job, claim) = kept(storage, 3)
    val view = hooks(storage)
    val partials = view.partials(job)
    val markers = view.chainMarkers(job)
    assertEquals((partials.map(_.window), markers.map(_.nonEmpty), rows(fixture, Values.collection).size), (List(0, 1, 2), List(true, true, true), 3))
    val windows = (rows(fixture, Windows.collection), rows(fixture, Values.collection))
    val before = head(storage)
    val receipt = storage.ingest("a", first.copy(requestId = UUID.randomUUID(), expectedRevision = 1))
    assertEquals((receipt.revision, head(storage)), (2, before + 1), "one unit names the revision, ends the job and lists it")
    assertEquals(storage.reading(JobDocs.get(_, job)).map(stored => stored.state -> stored.error), Some(chronicle.api.JobState.Failed -> Some(Jobs.supersededRevision)))
    assertEquals(rows(fixture, leftovers), Vector(list(job, Vector(job))))
    assertEquals((rows(fixture, Windows.collection), rows(fixture, Values.collection)), windows, "nothing of what the job kept is removed")
    assertEquals((view.partials(job), view.chainMarkers(job)), (partials, markers))
    assertEquals(refusal(storage.loadPartial(claim, decision(claim, 0))), stale)
    assertEquals(refusal(storage.discardPartial(claim, decision(claim, 0))), stale)
    // The head's job is taken and served beside what the ended job left.
    val next = storage.claim(IndexProfileCatalog.current(config).knownProfiles, ClaimScope.Owner("a"), lease).getOrElse(fail("the head's job is claimed"))
    assertEquals((next.jobId, next.revision), (receipt.jobId, 2))
    assertEquals(storage.loadPartial(next, decision(next, 0)), PartialLoad.Missing(0))
    assertEquals(storage.reserveAnnotation(next, decision(next, 0), false), AnnotationReservation.Reserved(1))
    // Two windows are the bound's four documents; the third goes with the list.
    assertEquals(step(storage), (true, 1L))
    assertEquals((view.partials(job), view.chainMarkers(job).size, rows(fixture, Values.collection).size, rows(fixture, leftovers)), (partials.drop(2), 1, 1, Vector(list(job, Vector(job)))))
    assertEquals(step(storage), (false, 1L))
    assertEquals((view.partials(job), view.chainMarkers(job), rows(fixture, Windows.collection), rows(fixture, Values.collection), rows(fixture, leftovers)), (Nil, Nil, Vector.empty, Vector.empty, Vector.empty))
    assertEquals(step(storage), (false, 0L))
    assertEquals((0 to 2).map(window => view.ledger(job, window).map(_.reason)).toList, List.fill(3)(List(Some(AnnotationAttempts.continuedReason))))
    assertEquals(view.ledger(next.jobId, 0).map(_.reason), List(None))
  }}

  test("two processes that clear at once leave what one leaves: a step whose unit took its state before another process's step committed is refused for the other writer where it writes, and nothing of it exists; made again it removes what is left; and a step that read a list which another process cleared before its unit finds none there, writes nothing and answers false") { MongoFixture { fixture =>
    val bounds = checkpoints(4)
    val seam = new Around
    val storage = started(fixture, bounded(bounds), seam)
    val other = fixture.storage(fixture.store(), config, bounded(bounds), UnitSeam.none)
    val job = UUID.randomUUID()
    val run = UUID.randomUUID()
    val windows = Vector.tabulate(10)(number => window(job, run, number, 0))
    plant(storage, windows)
    val before = kept(fixture)
    assertEquals(ended(storage, Vector(job), bounds), (1L, 1L))
    val listed = (leftovers.name -> job.toString) -> list(job, Vector(job))
    // The other process removes the first four windows after this unit's state was taken and before its work.
    seam.before = name => if (name == CheckpointPorts.ClearEnded) { seam.before = _ => (); assertEquals(other.clearEnded(), true) }
    val state = head(storage)
    assertEquals(failed(storage.clearEnded())._1, StorageFailureClass.ConflictWithWriter)
    assertEquals((kept(fixture), head(storage)), (before -- held(windows.take(4)) + listed, state + 1), "the other process's unit, and nothing of this one")
    assertEquals(step(storage), (true, 1L))
    assertEquals(kept(fixture), before -- held(windows.take(8)) + listed)
    // The other process removes the rest and the list between this call's read and its unit.
    seam.asked = name => if (name == CheckpointPorts.ClearEnded) { seam.asked = _ => (); assertEquals(other.clearEnded(), false) }
    val cleared = head(storage)
    assertEquals(storage.clearEnded(), false)
    assertEquals((kept(fixture), head(storage)), (before -- held(windows), cleared + 1), "the other process's unit alone")
  }}
}
