package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.time.Instant
import java.util.UUID
import ponygirls.mongodb.Doc
import scala.concurrent.duration.*

/** What a claim and the operations of a claimed job cost on the MongoDB storage: the statements that the server took
  * for each on the storage's collections and on the store's head, in their order, as the server's profiler kept them
  * (StatementLog); and how a claim's reads of its candidates read the queue: by its two indexes, in their order,
  * examining few more keys than they answer and pass by, whatever the queue holds. The lists are pinned: an operation
  * that came to read a document by a statement more, or to write where it only read, fails here. A unit's reading of
  * the store's clock, its commit and its end without one are commands of other namespaces and are not among the
  * statements: a unit that only reads has one statement more than is listed, a unit that wrote two. */
final class MongoJobCostsTest extends munit.FunSuite with MongoJobFixtures {
  override val munitTimeout: Duration = 3.minutes
  private val (users, targets, jobs, sources, revisions) = ("ch_users query", "ch_targets query", "ch_jobs query", "ch_sources query", "ch_revisions query")
  private val written = List("ch_jobs update", "ponygirls_store findAndModify")
  /** The authority of a claim: its job, its source, its owner's user, target and preference. */
  private val authority = "ponygirls_indexing_preferences query" :: List("ch_jobs aggregate", sources, users, targets)
  /** The owners that a claim asks: every user with its target, each collection read whole, or one owner's two documents. */
  private val preference = "ponygirls_indexing_preferences query"
  private val marker = "ch_purged_sources query"
  /** The read that asks whether an unfinished job in its run is a cohort member at its owner's target (Rebuilds.currentMember). */
  private val member = "ch_rebuild_members query"
  private val everyOwner = List(targets, users) ++ List.fill(Fixtures.config().users.size)(preference) :+ marker
  private val oneOwner = List(users, targets, preference, marker)
  private val today = "IXSCAN { state: 1, profile: 1, owner: 1, source: 1 }"
  private val waiting = "IXSCAN { state: 1, profile: 1, sized: 1, bulk: 1, since: 1, source: 1 }"
  private def owned(storage: MongoStorage, owner: String = "a"): Option[Claim] = storage.claim(profiles, ClaimScope.Owner(owner), 300)

  test("what a claim and the operations of a claimed job cost: a poll that finds no job is a unit that only reads, the owners it asks and the queue by its index; a claim that takes a job is that read with the job's source and its revision, and one unit that reads the same again and writes the job; every operation of a claim reads its authority by five ids and writes the job's one document") { MongoFixture { fixture =>
    val storage = started(fixture); val log = new StatementLog(fixture)
    try {
      def cost(what: String, expected: List[String])(work: => Unit): Vector[Statement] = {
        val sent = log.during(work)
        println(s"chronicle-mongodb cost: $what: ${sent.size}: ${sent.mkString("; ")}")
        assertEquals(sent.map(_.named).toList, expected, what)
        // The users and their targets are read whole by a claim that asks all owners; every other read is by an index.
        assert(!sent.exists(statement => statement.scanned && !List(users, targets).contains(statement.named)), s"$what: no statement reads the queue, a source or a revision without an index")
        sent
      }
      // What a claim reads of the queue when it finds no job: the Running jobs of the owners it asks, and the
      // candidates of its order, of each step of a lane.
      val poll = List(jobs, jobs)
      cost("claim, a poll of all owners that finds no job", everyOwner ++ poll)(assertEquals(storage.claim(profiles, ClaimScope.AllOwners, 300), None))
      cost("claimInLane, a lane's poll that finds no job: its two steps", everyOwner ++ poll :+ jobs)(assertEquals(storage.claimInLane(profiles, ClaimScope.AllOwners, 300, ClaimLane.of(2, 1, 1)), ClaimOutcome.Idle))
      cost("claim, a poll of one owner that finds no job", oneOwner ++ poll)(assertEquals(owned(storage), None))
      val queued = ingested(storage, "a")
      var claim: Claim = null
      cost("claim, a job taken", everyOwner ++ poll ++ List(sources, revisions) ++ everyOwner ++ poll ++ List(sources) ++ written) { claim = storage.claim(profiles, ClaimScope.AllOwners, 300).get }
      assertEquals(claim.jobId, queued.job)
      cost("renew", authority ++ written)(assert(storage.renew(claim, 300)))
      cost("authorizeModelDispatch", authority)(storage.authorizeModelDispatch(claim))
      cost("progress", authority ++ written)(assert(storage.progress(claim, 1, 3)))
      cost("progress, the same counts again", authority)(assert(storage.progress(claim, 1, 3)))
      cost("holdTransient", authority ++ written)(assert(storage.holdTransient(claim, Some(IndexingStage.Annotation), Deadline.now + 30.seconds).isInstanceOf[TransientOutcome.Held]))
      cost("holdTransient, the record answered again", authority)(assert(storage.holdTransient(claim, Some(IndexingStage.Annotation), Deadline.now + 30.seconds).isInstanceOf[TransientOutcome.Held]))
      hooks(storage).advance(Jobs.transientBackoff.delay(1))
      claim = owned(storage).get
      cost("holdProvider", authority ++ written)(assert(storage.holdProvider(claim, ProviderFailure("model-http", IndexingStage.Annotation, ProviderFailureClass.Refunded, Some(1)), Deadline.now + 30.seconds).isInstanceOf[ProviderOutcome.Held]))
      hooks(storage).advance(Jobs.transientBackoff.delay(2))
      claim = owned(storage).get
      cost("fail, the job queued again", authority ++ written)(storage.fail(claim, "model-timeout", IndexingStage.Annotation))
      claim = owned(storage).get
      cost("defer", authority ++ written)(assert(storage.defer(claim, 150)))
      cost("renew, a claim that is no longer current", authority)(assert(!storage.renew(claim, 300)))
      // A newer revision while the older job is Running under a lease that then ends: the next claim ends the older job
      // superseded in a unit of its own and takes the head's. What the supersession reads and removes of the job's
      // windows is the ledger's, in collections of its own: the statements on the queue's collections are these.
      claim = owned(storage).get
      val next = revised(storage, queued)
      hooks(storage).advance(301.seconds)
      val queue = Set("ch_users", "ch_targets", "ch_jobs", "ch_sources", "ch_revisions", "ponygirls_store", "ponygirls_indexing_preferences", "ch_purged_sources")
      val superseding = log.during { claim = owned(storage).get }.filter(statement => queue(statement.collection))
      println(s"chronicle-mongodb cost: claim, an older revision's job ended superseded and the head's job taken: ${superseding.size}: ${superseding.mkString("; ")}")
      // The read finds the older job Running with its lease ended and reads its source, by which the rule ends it;
      // so its source's head job is offered, whose source is known. The unit that ends the older job reads the
      // same. Then the revision of the head's job is read, in a unit of its own that only reads: a claim that
      // fails there has ended the older job. The take's unit finds no job Running and takes the head's job.
      val judging = oneOwner ++ List(jobs, sources, jobs)
      assertEquals(superseding.map(_.named).toList, judging ++ judging ++ written ++ List(revisions) ++ oneOwner ++ poll ++ List(sources) ++ written)
      assertEquals((claim.jobId, jobOf(storage, queued.job).error), (next.job, Some(Jobs.supersededRevision)))
      // The layout, the count that is admitted, the jobs read whole, their sources with publication pointers, their owners' targets, for each job of its
      // owner's target profile whether it is a cohort member there, by the members' index of job and run, the two updates.
      val reseeded = cost("reseedClaimOrder", List("ch_layout query", marker, "ch_jobs aggregate", jobs, sources, targets, member, "ch_jobs update", "ponygirls_store findAndModify"))(assertEquals(storage.reseedClaimOrder(), ClaimOrderReseed(1, 0)))
      assertEquals((reseeded(6).plan, reseeded(6).keys, reseeded(6).answered), (Some("IXSCAN { job: 1, run: 1 }"), 0L, 0L))
    } finally log.close()
  }}

  test("a claim's reads of its candidates read the queue's two indexes in their order and sort nothing: they examine no more keys than they answer and pass by, the Queued jobs in front that are held, without attempts left, of an owner that is not asked or of a source with a job in work, and a key more for each range of the index; so whatever the queue holds behind") { MongoFixture { fixture =>
    val storage = started(fixture); val view = hooks(storage); val log = new StatementLog(fixture)
    try {
      val at = now(storage)
      /** `count` Queued jobs of `owner`, each of a source of its own, as `planted` makes each of its row. */
      def queue(owner: String, count: Int)(planted: (Int, QueueRow) => QueueRow): List[UUID] = (0 until count).toList.map { index =>
        val job = ingested(storage, owner).job
        view.plant(job)(planted(index, _))
        job
      }
      def since(seconds: Int): Option[Instant] = Some(at.minusSeconds(3600L).plusSeconds(seconds.toLong))
      // Owner a: jobs of every kind a candidate read passes by or answers. Owner b is not asked by a claim of a's scope.
      queue("a", 60) { (index, row) =>
        val ordered = row.copy(waitingSince = since(index % 7), bulk = Some(index % 3 == 0))
        index % 6 match {
          case 0 => ordered.copy(until = Some(at.plusSeconds(3600)), error = Some(Jobs.transientCode))
          case 1 => ordered.copy(attempts = Jobs.attemptLimit)
          case 2 => ordered.copy(total = Some(150))
          case _ => ordered
        }
      }
      queue("b", 30)((index, row) => row.copy(waitingSince = since(index % 7)))
      val scope = ClaimScope.Owner("a")
      /** The statements on the queue of a poll: a claim that takes nothing because its lease would be refused is no
        * poll, so the queue is read as a claim reads it, by the storage's own read. */
      def candidates(order: Claims.Order): Vector[Statement] =
        log.during { storage.reading(unit => Claims.read(unit, profiles, scope, order, storage.ownerIndexing(unit, _, None), storage.limits.jobs)); () }.filter(_.named == jobs)
      /** The Queued jobs that the index of an order holds in front of the last one a read answers, in that order,
        * and that the read passes by: every job of `kept`, the jobs of the store, that the index names there and
        * that is no candidate. */
      def passed(kept: Vector[StoredJob], read: Vector[StoredJob], indexed: StoredJob => Boolean, order: Ordering[StoredJob]): Int = read.lastOption.fold(0) { last =>
        kept.count(job => indexed(job) && order.lteq(job, last) && !read.exists(_.id == job.id))
      }
      val judged = storage.reading(JobDocs.judged)
      val bySource = Ordering.by[StoredJob, UUID](_.source)(using ClaimRule.sourceOrder)
      val byWaiting = Ordering.by[StoredJob, ClaimRule.Job](_.ruled)(using ClaimRule.waitingOrder)
      def queuedOf(owner: String)(job: StoredJob): Boolean = job.state == JobState.Queued && job.owner == owner
      def check(what: String, statement: Statement, plan: String, ranges: Int, answered: Vector[StoredJob], passedBy: Int): Unit = {
        assertEquals(statement.plan.map(_.split(", (?=IXSCAN)").toList), Some(List.fill(ranges)(plan)), s"$what: the plan")
        assertEquals(statement.answered, answered.size.toLong, s"$what: answered")
        assert(statement.keys <= answered.size + passedBy + ranges && statement.documents <= statement.keys, s"$what: $statement examines more than it answers (${answered.size}), passes by ($passedBy) and a key for each of its $ranges ranges")
      }
      /** `inWork`: how many jobs of the asked owner are Running, the sources of which a candidate read names. */
      def run(round: String, inWork: Int): Unit = {
        val kept = storage.reading(JobDocs.read(_, JobDocs.owned(List("a", "b", "c"))))
        val working = storage.reading(unit => JobDocs.running(new JobDocs.View(unit, None), profile, List("a"), storage.limits.jobs.running))
        assertEquals(working.size, inWork, round)
        val blocked = working.map(_.source).distinct
        // Today's order, with the large-job permit and without it: the Running jobs, then the candidates.
        for (large <- List(LargeJobs.Admitted, LargeJobs.Skipped)) {
          val Vector(running, queued) = candidates(Claims.Order.Today(large)): @unchecked
          val read = storage.reading(unit => JobDocs.today(new JobDocs.View(unit, None), profile, List("a"), judged, blocked, large == LargeJobs.Admitted, ClaimRule.maxProbes))
          assertEquals(read.size, ClaimRule.maxProbes)
          check(s"$round: today's order, the Running jobs ($large)", running, today, 1, working, 0)
          check(s"$round: today's order ($large)", queued, today, 1, read, passed(kept, read, queuedOf("a"), bySource))
        }
        // The waiting order: a class lane's two steps, each one range, and lane 0's, three and six.
        for ((lane, ranges) <- List(ClaimLane.of(1, 1, 1) -> List(1, 1), ClaimLane.of(2, 1, 1) -> List(1, 1), ClaimLane.of(0, 1, 1) -> List(3, 6))) {
          val found = candidates(Claims.Order.Waiting(lane))
          assertEquals(found.size, 3, s"the Running jobs and the lane's two steps: $found")
          ClaimRule.steps(lane).zip(found.tail).zip(ranges).foreach { case ((step, statement), merged) =>
            val read = storage.reading(unit => JobDocs.waiting(new JobDocs.View(unit, None), profile, List("a"), judged, blocked, step, ClaimRule.maxProbes))
            // The index of the waiting order holds the Queued jobs of every owner that the step admits.
            check(s"$round: lane ${lane.index}, step ${step.kind}", statement, waiting, merged, read, passed(kept, read, job => job.state == JobState.Queued && step.admits(job.ruled), byWaiting))
          }
        }
      }
      run("60 and 30 jobs", inWork = 0)
      // Twice the queue behind: the same reads examine what they examined.
      queue("a", 60)((index, row) => row.copy(waitingSince = Some(at.plusSeconds(index.toLong))))
      queue("c", 60)((index, row) => row.copy(waitingSince = Some(at.plusSeconds(index.toLong))))
      run("120, 30 and 60 jobs", inWork = 0)
      // Jobs in work, each with its source's next revision queued behind it, the heads' jobs of every class and size
      // in front of the waiting order: a candidate read names the sources of the jobs in work and passes their
      // heads' jobs by, in the index, as it passes a held job by.
      (0 until 12).foreach { index =>
        val older = ingested(storage, "a")
        view.plant(older.job)(_.copy(state = JobState.Running, attempts = 1, until = Some(at.plusSeconds(3600))))
        view.plant(revised(storage, older).job)(_.copy(waitingSince = since(-60 - index), bulk = Some(index % 2 == 0), total = Option.when(index % 3 == 0)(150)))
      }
      run("12 jobs in work, their heads' jobs in front", inWork = 12)
    } finally log.close()
  }}

  test("the other reads of jobs go by their indexes too: an owner's jobs by the index of owners in the order of their ids, a page examining the keys it skips and answers whatever the owner holds behind, also where it reads what the jobs cost a status page; the count of an owner's jobs; every unfinished job; a source's unfinished jobs by the key of its revisions") { MongoFixture { fixture =>
    val storage = started(fixture); val log = new StatementLog(fixture)
    try {
      val ofA = (0 until 40).map(_ => ingested(storage, "a")).toList
      (0 until 10).foreach(_ => ingested(storage, "b"))
      val ended = ofA.take(5).map(queued => jobOf(storage, queued.job))
      storage.writing(JobDocs.superseded(_, ended, storage.limits.jobs.checkpoints))
      def one(what: String)(work: => Any): Statement = log.during { work; () } match {
        case Vector(probe, statement) if probe.named == marker && probe.answered == 0L => println(s"chronicle-mongodb cost: $what: $statement"); statement
        case other => fail(s"$what: one statement, not $other")
      }
      val byOwner = Some("IXSCAN { owner: 1, _id: 1 }")
      val page = JobDocs.owned(List("a")).skipping(10).limited(5)
      val read = one("a page of an owner's jobs")(storage.reading(JobDocs.read(_, page)))
      assertEquals((read.named, read.plan, read.answered, read.keys, read.documents), (jobs, byOwner, 5L, 15L, 5L))
      val indexing = storage.reading(storage.ownerIndexing(_, "a", None))
      val costs = one("what a page of an owner's jobs costs")(storage.reading(JobDocs.costs(_, page, _ => indexing)))
      assertEquals((costs.named, costs.plan, costs.answered, costs.keys, costs.documents), (jobs, byOwner, 5L, 15L, 5L))
      val count = one("the count of an owner's jobs")(assertEquals(storage.reading(JobDocs.count(_, JobDocs.owned(List("a")))), 40L))
      assertEquals((count.named, count.scanned, count.documents), ("ch_jobs aggregate", false, 0L), "counted from the index's keys")
      val unfinished = one("every unfinished job")(assertEquals(storage.reading(JobDocs.read(_, JobDocs.Unfinished)).size, 45))
      assertEquals((unfinished.plan, unfinished.answered, unfinished.documents), (Some("IXSCAN { state: 1, profile: 1, owner: 1, source: 1 }"), 45L, 45L))
      // A source's unfinished jobs, by the queue's index of the states with the source's owner.
      val ofSource = one("a source's unfinished jobs")(assertEquals(storage.reading(JobDocs.unfinished(_, ofA.last.source, "a")).map(_.id), Vector(ofA.last.job)))
      assertEquals((ofSource.plan, ofSource.answered, ofSource.documents), (Some("IXSCAN { state: 1, profile: 1, owner: 1, source: 1 }"), 1L, 1L))
      assert(ofSource.keys <= 4, s"a few keys of the queue's index, whatever the queue holds: $ofSource")
      assertEquals(storage.reading(unit => (JobDocs.unfinished(unit, ended.head.source, "a"), JobDocs.unfinished(unit, ofA.last.source, "b"))), (Vector.empty[StoredJob], Vector.empty[StoredJob]),
        "a source whose jobs are finished, and a source asked of another owner")
    } finally log.close()
  }}

  test("a claim's take decides before its first write: a claim of a revision whose envelope cannot be read fails, a fault of the store, and its unit has sent no write") { MongoFixture { fixture =>
    val storage = started(fixture); val log = new StatementLog(fixture)
    try {
      val queued = ingested(storage, "a")
      storage.writing { unit =>
        val revisions = Revisions.collection.in(unit)
        val document = revisions.get(Revisions.key(queued.source, queued.revision)).getOrElse(fail("the revision's document"))
        document.put("envelope", Doc.text("{"))
        revisions.put(document)
      }
      var refused = Option.empty[StorageFailure]
      val sent = log.during { refused = Some(intercept[StorageFailure](storage.claim(profiles, ClaimScope.Owner("a"), 300))) }
      println(s"chronicle-mongodb cost: claim, a revision whose envelope cannot be read: ${sent.size}: ${sent.mkString("; ")}")
      assertEquals(refused.map(failure => (failure.failureClass, failure.state)), Some((StorageFailureClass.Fault, Some("stored-row"))))
      assertEquals(sent.map(_.named).filterNot(name => name.endsWith(" query") || name == "ch_jobs aggregate"), Vector.empty, "the unit read, and wrote nothing")
      assertEquals(jobOf(storage, queued.job).state, JobState.Queued)
    } finally log.close()
  }}
}
