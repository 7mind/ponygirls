package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID

/** What the operations of the annotation ledger and of accepted work cost on the MongoDB storage: the statements
  * that the server took for each on the storage's collections and on the store's head, in their order, as the
  * server's profiler kept them (StatementLog), and that each of them reads by an index: the key's own, or the index
  * of content hashes for the candidates of a reuse, which examines no more keys than it answers. The lists are
  * pinned: an operation that came to read a document by a statement more, or to write where it only read, fails
  * here. A unit's reading of the store's clock, its commit and its end without one are commands of other namespaces
  * and are not among the statements: a unit that only reads has one statement more than is listed, a unit that wrote
  * two. */
final class MongoCheckpointCostsTest extends MongoCheckpointCases {
  private val (ledger, windows, work, values, registry, staged, jobs) = ("ch_ledger", "ch_windows", "ch_work", "ch_values", "ch_profiles", "ch_staged", "ch_jobs")
  private def read(collection: String): String = s"$collection query"
  private def put(collection: String): String = s"$collection update"
  private def insert(collection: String): String = s"$collection insert"
  private def remove(collection: String): String = s"$collection remove"
  /** The authority of a claim: its job, its source, its owner's user and target, each by its id. */
  private val authority = List(read(jobs), read("ch_sources"), read("ch_users"), read("ch_targets"))
  private val head = "ponygirls_store findAndModify"
  private val candidates = "IXSCAN { content: 1, source: 1, _id: 1 }"
  private def partial(stops: Vector[Int], chain: UUID): AnnotationPartial =
    AnnotationPartial(ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(stops.last, 0), false, "synthetic goal", Nil))), 8, stops.last, stops.size, stops, chain)

  test("what the operations of the ledger and of accepted work cost: each reads the claim's authority by four ids and then what its rule compares, by the keys of the window's ledger, of the window, of the run's coordinates and of a value's chunks, and writes the documents it changes with the store's head; an operation that finds nothing to change writes nothing; no statement reads the ledger, a window, accepted work or a value without an index") { MongoFixture { fixture =>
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
      val miss = cost("windowWork, a content hash that nothing was accepted for", authority ++ List(read(work), read(work)))(assertEquals(storage.windowWork(next, decision(next, 7)), None))
      assertEquals((miss.last.plan, miss.last.documents, miss.last.answered), (Some(candidates), 0L, 0L))
      val reuse = cost("windowWork, another run's decision taken", authority ++ List(read(work), read(work), read(values)) ++ authority ++ List(read(work), read(work), insert(work), head))(
        assertEquals(storage.windowWork(next, decision(next, 0)), Some(WindowWork.Reused(value("decision 0")))))
      List(reuse(5), reuse(12)).foreach(found => assertEquals((found.plan, found.keys, found.documents, found.answered), (Some(candidates), 1L, 1L, 1L), found.toString))
      cost("windowWork, the run's reference read", authority ++ List(read(work), read(work), read(values)))(assertEquals(storage.windowWork(next, decision(next, 0)), Some(WindowWork.Accepted(value("decision 0")))))
      cost("checkpoint, the run's reference read", authority ++ List(read(work), read(work), read(values)))(assertEquals(storage.checkpoint(next, decision(next, 0)), Some(value("decision 0"))))
      cost("windowDecision, nothing to take", authority ++ List(read(registry), read(work), read(work)))(assertEquals(storage.windowDecision(next, decision(next, 7), true), WindowDecision.Undecided))
      cost("windowDecision, another run's decision taken", authority ++ List(read(registry), read(work), read(work), read(values)) ++ authority ++ List(read(registry), read(work), read(work), insert(work), head))(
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
}
