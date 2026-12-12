package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID

/** What the operations of the annotation ledger and of accepted work cost on the MongoDB storage: the statements
  * that the server took for each on the storage's collections and on the store's head, in their order, as the
  * server's profiler kept them (StatementLog), and that each of them reads by an index: the key's own, the index
  * of content hashes for the candidates of a reuse, which examines no more keys than it answers, or the index of a
  * cohort's members by job and run, by which a read that found nothing of its run asks whether the run is a
  * member's before it looks for another run's work. The lists are
  * pinned: an operation that came to read a document by a statement more, or to write where it only read, fails
  * here. A unit's reading of the store's clock, its commit and its end without one are commands of other namespaces
  * and are not among the statements: a unit that only reads has one statement more than is listed, a unit that wrote
  * two. */
final class MongoCheckpointCostsTest extends MongoCheckpointCases {
  private val (ledger, windows, work, values, registry, staged, jobs, members) = ("ch_ledger", "ch_windows", "ch_work", "ch_values", "ch_profiles", "ch_staged", "ch_jobs", "ch_rebuild_members")
  private def read(collection: String): String = s"$collection query"
  private def put(collection: String): String = s"$collection update"
  private def insert(collection: String): String = s"$collection insert"
  private def remove(collection: String): String = s"$collection remove"
  /** The authority of a claim: its job, its source, its owner's user, target and preference, each by its id. */
  private val authority = "ponygirls_indexing_preferences query" :: List("ch_jobs aggregate", read("ch_sources"), read("ch_users"), read("ch_targets"))
  private val head = "ponygirls_store findAndModify"
  private val candidates = "IXSCAN { content: 1, source: 1, _id: 1 }"
  /** The read that asks whether a claim's run is a cohort member's (Rebuilds.exact). */
  private val memberRun = "IXSCAN { job: 1, run: 1 }"
  private def partial(stops: Vector[Int], chain: UUID): AnnotationPartial =
    AnnotationPartial(ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(stops.last, 0), false, "synthetic goal", Nil))), 8, stops.last, stops.size, stops, chain)

  test("what the operations of the ledger and of accepted work cost: each reads the claim's authority by five ids and then what its rule compares, by the keys of the window's ledger, of the window, of the run's coordinates and of a value's chunks, and writes the documents it changes with the store's head; an operation that finds nothing to change writes nothing; no statement reads the ledger, a window, accepted work or a value without an index") { MongoFixture { fixture =>
    val storage = started(fixture); val log = new StatementLog(fixture)
    try {
      def cost(what: String, expected: List[String])(work: => Unit): Vector[Statement] = {
        val sent = log.during(work)
        println(s"chronicle-mongodb cost: $what: ${sent.size}: ${sent.mkString("; ")}")
        assertEquals(sent.map(_.named).toList, expected, what)
        // The registry of profiles is read whole by the read of a decision; every other read is by an index.
        assert(!sent.exists(statement => statement.scanned && statement.named != read(registry)), s"$what: no statement reads the ledger, a window, accepted work or a value without an index")
        sent
      }
      val first = claimed(storage)
      val claim = first.claim
      val key = decision(claim, 0)
      val chain = UUID.randomUUID()
      val reason = "annotation-partition-incomplete"
      // The ledger of a run without continuations.
      cost("reserveAnnotation", authority ++ List(read(ledger), put(ledger), head))(assertEquals(storage.reserveAnnotation(claim, key), AnnotationReservation.Reserved(1)))
      cost("rejectAnnotation", authority ++ List(read(ledger), put(ledger), head))(assertEquals(storage.rejectAnnotation(claim, key, 1, reason), 1))
      cost("rejectAnnotation, the same reason again", authority :+ read(ledger))(assertEquals(storage.rejectAnnotation(claim, key, 1, reason), 1))
      // The ledger and the window of a run with continuations.
      cost("loadPartial, a window without a partial answer", authority ++ List(read(ledger), read(windows)))(assertEquals(storage.loadPartial(claim, key), PartialLoad.Missing(1)))
      cost("reserveAnnotation, the whole window of a run with continuations", authority ++ List(read(ledger), read(windows), put(ledger), head))(
        assertEquals(storage.reserveAnnotation(claim, key, false), AnnotationReservation.Reserved(2)))
      cost("continueAnnotation, a window's first kept answer", authority ++ List(read(ledger), read(windows), put(ledger), insert(values), put(windows), head))(
        assertEquals(storage.continueAnnotation(claim, key, 2, partial(Vector(2), chain)), 2))
      cost("loadPartial, a partial answer with its kept parts", authority ++ List(read(ledger), read(windows), read(values)))(assert(storage.loadPartial(claim, key).isInstanceOf[PartialLoad.Found]))
      cost("reserveAnnotation, the rest of the window", authority ++ List(read(ledger), put(ledger), head))(assertEquals(storage.reserveAnnotation(claim, key, true), AnnotationReservation.Reserved(3)))
      cost("continueAnnotation, the chain's next kept answer", authority ++ List(read(ledger), read(windows), put(ledger), remove(values), insert(values), put(windows), head))(
        assertEquals(storage.continueAnnotation(claim, key, 3, partial(Vector(2, 5), chain)), 3))
      cost("reserveAnnotation, the whole window of a window with a chain", authority ++ List(read(ledger), read(windows), put(ledger), put(windows), head))(
        assertEquals(storage.reserveAnnotation(claim, key, false), AnnotationReservation.Reserved(4)))
      cost("discardPartial", authority ++ List(read(windows), put(windows), remove(values), head))(storage.discardPartial(claim, key))
      cost("discardPartial, a window without a partial answer", authority :+ read(windows))(storage.discardPartial(claim, key))
      cost("acceptAnnotation, with the window's document removed", authority ++ List(read(work), read(ledger), read(windows), insert(work), insert(values), put(ledger), remove(windows), head))(
        storage.acceptAnnotation(claim, key, 4, 0, value("decision 0")))
      cost("acceptAnnotation, the same again", authority ++ List(read(work), read(ledger), read(windows)))(storage.acceptAnnotation(claim, key, 4, 0, value("decision 0")))
      // Accepted work.
      cost("checkpoint, the run's own work read", authority ++ List(read(work), read(values)))(assertEquals(storage.checkpoint(claim, key), Some(value("decision 0"))))
      cost("checkpoint, nothing at the coordinates", authority :+ read(work))(assertEquals(storage.checkpoint(claim, part(claim, 0, 0)), None))
      cost("checkpoint, an embedding part accepted", authority ++ List(read(work), insert(work), insert(values), head))(storage.checkpoint(claim, part(claim, 0, 0), value("vectors")))
      cost("checkpoint, the same part again", authority :+ read(work))(storage.checkpoint(claim, part(claim, 0, 0), value("vectors")))
      cost("checkpoint, a decision accepted without continuations", authority ++ List(read(work), read(windows), insert(work), insert(values), head))(
        storage.checkpoint(claim, decision(claim, 1), value("decision 1")))
      cost("publishedContent, a source that has published nothing", authority)(assertEquals(storage.publishedContent(claim), None))
      storage.checkpoint(claim, part(claim, 0, 1), value("vectors"))
      cost("discardCheckpoints, two embedding parts", authority ++ List(read(work), read(values), read(values)) ++ authority ++ List(read(work), read(staged), remove(work), remove(values), head))(
        assertEquals(storage.discardCheckpoints(claim, IndexingStage.Embedding, 0), 2))
      cost("discardCheckpoints, a window without parts", authority ++ List(read(work)) ++ authority ++ List(read(work), read(staged)))(
        assertEquals(storage.discardCheckpoints(claim, IndexingStage.Embedding, 0), 0))
      // The next revision's run takes the first run's decisions.
      val next = claimed(storage, first.job.source, 2).claim
      cost("windowWork, a key without a content hash", authority :+ read(work))(assertEquals(storage.windowWork(next, part(next, 0, 0)), None))
      val miss = cost("windowWork, a content hash that nothing was accepted for", authority ++ List(read(work), read(members), read(work)))(assertEquals(storage.windowWork(next, decision(next, 7)), None))
      assertEquals((miss.last.plan, miss.last.documents, miss.last.answered), (Some(candidates), 0L, 0L))
      assertEquals((miss(authority.size + 1).plan, miss(authority.size + 1).keys, miss(authority.size + 1).answered), (Some(memberRun), 0L, 0L), "the run is no member's: asked by the members' index of job and run")
      val reuse = cost("windowWork, another run's decision taken", authority ++ List(read(work), read(members), read(work)) ++ authority ++ List(read(work), read(members), read(work), read(values), insert(work), read(jobs), head))(
        assertEquals(storage.windowWork(next, decision(next, 0)), Some(WindowWork.Reused(value("decision 0")))))
      List(reuse(authority.size + 2), reuse(2 * authority.size + 5)).foreach(found => assertEquals((found.plan, found.keys, found.documents, found.answered), (Some(candidates), 1L, 1L, 1L), found.toString))
      cost("windowWork, the run's reference read", authority ++ List(read(work), read(work), read(values)))(assertEquals(storage.windowWork(next, decision(next, 0)), Some(WindowWork.Accepted(value("decision 0")))))
      cost("checkpoint, the run's reference read", authority ++ List(read(work), read(work), read(values)))(assertEquals(storage.checkpoint(next, decision(next, 0)), Some(value("decision 0"))))
      cost("windowDecision, nothing to take", authority ++ List(read(registry), read(work), read(members), read(work)))(assertEquals(storage.windowDecision(next, decision(next, 7), true), WindowDecision.Undecided))
      cost("windowDecision, another run's decision taken", authority ++ List(read(registry), read(work), read(members), read(work)) ++ authority ++ List(read(registry), read(work), read(members), read(work), read(values), insert(work), read(jobs), head))(
        assertEquals(storage.windowDecision(next, decision(next, 1), false), WindowDecision.Reused(value("decision 1"))))
      cost("discardCheckpoints, a decision's reference", authority ++ List(read(work)) ++ authority ++ List(read(work), remove(work), head))(
        assertEquals(storage.discardCheckpoints(next, IndexingStage.Annotation, 1), 1))
      // A job that ends superseded: the windows of the job are read by one statement, and removed with the job's write.
      storage.reserveAnnotation(next, decision(next, 3), false)
      storage.continueAnnotation(next, decision(next, 3), 1, partial(Vector(2), UUID.randomUUID()))
      val ended = storage.reading(JobDocs.get(_, next.jobId)).getOrElse(fail("the job is kept"))
      cost("a supersession of a job that kept parts", List(read(windows), put(jobs), remove(windows), remove(values), head))(storage.writing(storage.supersede(_, List(ended))))
      cost("a supersession of a job that kept none", List(read(windows), put(jobs), head))(storage.writing(storage.supersede(_, List(first.job))))
    } finally log.close()
  }}

  test("what the removal of what ended jobs kept costs: the ending unit reads the windows of its jobs by one statement for every hundred jobs, each job's by the key's index and all in the keys' order, and examines no more keys than its bound, one more, and one for each job asked; beyond the bound it inserts the list and removes nothing; a call of clearEnded with no list checks both cleanup collections, and with one a unit that reads two lists and the windows of the list's jobs the same way and deletes the windows it removes and the chunks of their kept parts by their keys") { MongoFixture { fixture =>
    val bounds = CheckpointLimits(chunkChars = 1024, valueChunks = 3, windowParts = 10, candidates = 10, superseded = 4)
    val storage = started(fixture, bounded(bounds)); val log = new StatementLog(fixture)
    val leftovers = "ch_window_leftovers"
    val byKey = "IXSCAN { _id: 1 }"
    /** Whether a statement read by the key's index alone, a range of it for each job it asked. */
    def keyed(statement: Statement, ranges: Int): Boolean = statement.plan.contains(List.fill(ranges)(byKey).mkString(", "))
    try {
      def cost(what: String, expected: List[String])(work: => Unit): Vector[Statement] = {
        val sent = log.during(work)
        println(s"chronicle-mongodb cost: $what: ${sent.size}: ${sent.map(statement => s"${statement.named} (keys ${statement.keys}, documents ${statement.documents}, answered ${statement.answered})").mkString("; ")}")
        assertEquals(sent.map(_.named).toList, expected, what)
        assert(!sent.exists(_.scanned), s"$what: no statement reads without an index")
        sent
      }
      def window(job: UUID, run: UUID, number: Int, chunks: Int): StoredWindow =
        StoredWindow(job, run, 0L, number, Option.when(chunks > 0)(KeptPartial(profile, "content", "input", 1, 8, 2, 1, Vector(2), UUID.randomUUID(), AnnotationPartials.format, "hash", chunks)), None)
      def plant(windows: Seq[StoredWindow]): Unit =
        storage.writing(unit => windows.foreach(stored => Windows.putting(stored).and(Values.writing(stored.place, Vector.tabulate(stored.chunks)(number => s"c$number"))).write(unit)))
      def end(of: Seq[UUID]): Unit = storage.writing { unit => CheckpointPorts.superseding(unit, of, bounds).write(unit) }
      val jobs = Vector.fill(Windows.JobsAsked + 2)(UUID.randomUUID()).sortBy(_.toString)
      val run = UUID.randomUUID()
      // The first job keeps six windows, one of them with two chunks; the last, which a second statement asks for, one.
      plant(Vector.tabulate(6)(number => window(jobs.head, run, number, if (number == 1) 2 else 0)) :+ window(jobs.last, run, 0, 0))
      val none = cost("clearEnded, nothing left", List(read(leftovers), read("ch_ended_windows")))(assertEquals(storage.clearEnded(), false))
      assert(keyed(none.head, 1), none.head.toString)
      val within = cost("an ending unit within its bound, of more jobs than a statement asks for", List(read(windows), read(windows), remove(windows), head))(end(jobs.tail))
      assert(keyed(within(0), Windows.JobsAsked) && keyed(within(1), 1), within.take(2).toString)
      assertEquals(within.take(2).map(read => read.documents -> read.answered), Vector(0L -> 0L, 1L -> 1L))
      val beyond = cost("an ending unit beyond its bound", List(read(windows), insert(leftovers), head))(end(jobs.take(1)))
      assert(keyed(beyond.head, 1), beyond.head.toString)
      assertEquals((beyond.head.keys, beyond.head.documents, beyond.head.answered), (5L, 5L, 5L), "five of the six windows: the bound and one")
      // A step reads the lists' first document, and in its unit two lists and the windows; it removes the first two
      // windows, three documents with the second's chunks.
      val step = cost("clearEnded, a step that leaves the list as it is", List(read(leftovers), read(leftovers), read(windows), remove(windows), remove(windows), remove(values), head))(
        assertEquals(storage.clearEnded(), true))
      assert(step.take(3).forall(keyed(_, 1)), step.take(3).toString)
      assertEquals(step.take(3).map(_.answered), Vector(1L, 1L, 5L), "the list twice, and of the job's six windows the bound and one")
      cost("clearEnded, a step that removes the last windows and the list", List(read(leftovers), read(leftovers), read(windows)) ++ List.fill(4)(remove(windows)) ++ List(remove(leftovers), read("ch_ended_windows"), head))(
        assertEquals(storage.clearEnded(), false))
      assertEquals(this.kept(fixture), Map.empty)
      // Three jobs of seven windows each: the statement is cut at its limit, and reads no job to its end for that.
      val three = jobs.slice(1, 4)
      plant(three.flatMap(job => Vector.tabulate(7)(number => window(job, run, number, 0))))
      val cut = cost("an ending unit beyond its bound, of several jobs", List(read(windows), insert(leftovers), head))(end(three))
      assert(keyed(cut.head, 3), cut.head.toString)
      assertEquals(cut.head.answered, 5L)
      assert(cut.head.keys <= 5L + 3L && cut.head.documents <= 5L + 3L, s"${cut.head}: of twenty-one windows")
    } finally log.close()
  }}
}
