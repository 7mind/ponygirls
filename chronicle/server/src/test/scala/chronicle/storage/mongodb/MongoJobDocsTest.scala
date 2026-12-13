package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.JobState
import io.circe.Json
import java.time.Instant
import java.util.UUID
import org.bson.{BsonDocument, BsonNull, BsonValue}
import ponygirls.mongodb.Doc
import scala.concurrent.duration.*

/** The documents of jobs on the MongoDB storage (JobDocs), over documents that the cases write themselves: what a
  * job's document holds, with the type of each field, and that one which was not written so cannot be read; the order
  * keys and the costs that every write derives; the writes (a queued job, a supersession counted before it is
  * written, the renewal of the claim order); the reads by id, by source, by state and by owner; and the two reads
  * that offer a claim its Queued candidates, each against the order and the conditions of the claim's rule over
  * generated jobs. What a claim does with what it is offered is MongoJobsTest's and MongoClaimRuleTest's. */
final class MongoJobDocsTest extends munit.FunSuite {
  override val munitTimeout: Duration = 2.minutes
  private val config = Fixtures.config()
  private val profile = IndexProfileCatalog.current(config).preferred.profile
  private def started(fixture: MongoFixture): MongoStorage = {
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    storage
  }
  private val at = Instant.parse("2026-03-04T05:06:07.123456Z")
  private def queuedJob(owner: String, source: UUID = UUID.randomUUID(), revision: Int = 1): StoredJob =
    StoredJob(UUID.randomUUID(), source, owner, revision, profile, JobState.Queued, 0L, UUID.randomUUID(), 0, None, None, None, 0, None, 0L, 0L, Some(at), Some(false), 0, 0L)
  private def put(storage: MongoStorage, jobs: StoredJob*): Unit = storage.writing(unit => jobs.foreach(JobDocs.put(unit, _)))
  private def kept(storage: MongoStorage, id: UUID): Option[StoredJob] = storage.reading(JobDocs.get(_, id))
  private def document(fixture: MongoFixture, id: UUID): BsonDocument =
    fixture.db.rows(JobDocs.collection.name).find(_.getString("_id").getValue == id.toString).getOrElse(fail(s"no document of the job $id"))
  private def head(storage: MongoStorage): Long = storage.reading(_.head)
  private def row(job: StoredJob): Long = ReadBudget.bytes(Json.obj("id" -> Json.fromString(job.id.toString), "session_id" -> Json.fromString(job.source.toString),
    "revision" -> Json.fromInt(job.revision), "state" -> Json.fromString(job.state.toString), "attempts" -> Json.fromInt(job.attempts), "error" -> job.error.fold(Json.Null)(Json.fromString),
    "failure_stage" -> job.failureStage.fold(Json.Null)(stage => Json.fromString(stage.toString)), "completed_windows" -> Json.fromInt(job.completed),
    "total_windows" -> job.total.fold(Json.Null)(Json.fromInt)))

  test("the collection of jobs has its four indexes: the key of a source's revision and profile, unique, the two orders of the queue, and an owner's jobs by their ids") { MongoFixture { fixture =>
    started(fixture)
    def keys(fields: String*): BsonDocument = Doc(fields.map(_ -> Doc.int(1))*)
    assertEquals(fixture.indexes("ch_jobs"), Set(("key", keys("source", "revision", "profile"), true), ("queue_today", keys("state", "profile", "owner", "source"), false),
      ("queue_waiting", keys("state", "profile", "sized", "bulk", "since", "source"), false), ("owner", keys("owner", "_id"), false)))
    assertEquals((JobDocs.collection.name, JobDocs.collection.entries), ("ch_jobs", 5))
    assert(Catalogue.all.contains(JobDocs.collection))
  }}

  test("a job's document holds the job under its id, each value with the type the layout names, a time as microseconds and what a job lacks as null, beside the order keys and the costs that the write derives; read back it is the job") { MongoFixture { fixture =>
    val storage = started(fixture)
    val whole = StoredJob(UUID.randomUUID(), UUID.randomUUID(), "an/owner%", 7, profile, JobState.Running, 12L, UUID.randomUUID(), 3, Some(at.plusSeconds(300)), Some("model-timeout"),
      Some(IndexingStage.Embedding), 4, Some(9), 5L, 6L, Some(at.minusSeconds(60)), Some(true), 2, 1L)
    val bare = queuedJob("b").copy(waitingSince = None, bulk = None)
    put(storage, whole, bare)
    def micros(instant: Instant): Long = instant.getEpochSecond * 1000000L + instant.getNano / 1000
    assertEquals(document(fixture, whole.id), Doc("_id" -> Doc.text(whole.id.toString), "source" -> Doc.text(whole.source.toString), "owner" -> Doc.text("an/owner%"), "profile" -> Doc.text(profile),
      "run" -> Doc.text(whole.run.toString), "revision" -> Doc.int(7), "attempts" -> Doc.int(3), "completed" -> Doc.int(4), "consecutive" -> Doc.int(2), "state" -> Doc.text("Running"),
      "fence" -> Doc.long(12L), "indexingEpoch" -> Doc.long(5L), "targetEpoch" -> Doc.long(6L), "retryEpoch" -> Doc.long(1L), "until" -> Doc.long(micros(at) + 300000000L),
      "error" -> Doc.text("model-timeout"), "stage" -> Doc.text("Embedding"), "total" -> Doc.int(9), "waitingSince" -> Doc.long(micros(at) - 60000000L), "bulk" -> Doc.flag(true),
      "sized" -> Doc.flag(false), "since" -> Doc.long(micros(at) - 60000000L), "cost" -> Doc.long(row(whole)), "parkedCost" -> Doc.long(row(whole.copy(state = JobState.Queued, attempts = 2, completed = 0, total = None)))))
    val nothing: BsonValue = BsonNull.VALUE
    assertEquals(document(fixture, bare.id), Doc("_id" -> Doc.text(bare.id.toString), "source" -> Doc.text(bare.source.toString), "owner" -> Doc.text("b"), "profile" -> Doc.text(profile),
      "run" -> Doc.text(bare.run.toString), "revision" -> Doc.int(1), "attempts" -> Doc.int(0), "completed" -> Doc.int(0), "consecutive" -> Doc.int(0), "state" -> Doc.text("Queued"),
      "fence" -> Doc.long(0L), "indexingEpoch" -> Doc.long(0L), "targetEpoch" -> Doc.long(0L), "retryEpoch" -> Doc.long(0L), "until" -> nothing, "error" -> nothing, "stage" -> nothing,
      "total" -> nothing, "waitingSince" -> nothing, "bulk" -> nothing, "sized" -> Doc.flag(false), "since" -> Doc.long(Long.MaxValue), "cost" -> Doc.long(row(bare)), "parkedCost" -> Doc.long(row(bare))))
    assertEquals((kept(storage, whole.id), kept(storage, bare.id), kept(storage, UUID.randomUUID())), (Some(whole), Some(bare), None))
    // A time is kept to the microsecond: what is finer is cut.
    val fine = queuedJob("c").copy(until = Some(at.plusNanos(999L)), waitingSince = Some(at.plusNanos(1999L)))
    put(storage, fine)
    assertEquals(kept(storage, fine.id), Some(fine.copy(until = Some(at), waitingSince = Some(at.plusNanos(1000L)))))
    assertEquals(intercept[IllegalArgumentException](put(storage, bare.copy(error = Some("x" * (JobDocs.ErrorChars + 1))))).getMessage, "requirement failed: a job's error code has at most 64 characters")
    put(storage, bare.copy(error = Some("x" * JobDocs.ErrorChars)))
    assertEquals(kept(storage, bare.id).flatMap(_.error), Some("x" * 64))
  }}

  test("a stored document of a job that the storage did not write so is a fault of the store, stored-row, never a default: a field that is missing or of another type, an id that is not in its canonical form, a state or a stage that is none, an order key that is not its job's") { MongoFixture { fixture =>
    val storage = started(fixture)
    val job = queuedJob("a").copy(failureStage = Some(IndexingStage.Annotation), error = Some("model-timeout"))
    put(storage, job)
    val written = document(fixture, job.id)
    def broken(change: BsonDocument => Unit): Unit = {
      val other = written.clone(); change(other)
      storage.writing(_.in("ch_jobs").put(other))
      val failure = intercept[StorageFailure](kept(storage, job.id))
      assertEquals((failure.failureClass, failure.state), (StorageFailureClass.Fault, Some("stored-row")), other.toJson)
    }
    List("source", "owner", "profile", "run", "revision", "attempts", "completed", "consecutive", "state", "fence", "indexingEpoch", "targetEpoch", "retryEpoch", "until", "error", "stage", "total",
      "waitingSince", "bulk", "sized", "since", "cost", "parkedCost").foreach(field => broken { other => other.remove(field); () })
    // The order keys are the job's own: the queue's indexes would show a claim another job than the document holds.
    broken { other => other.put("sized", Doc.flag(true)); () }
    broken { other => other.put("since", Doc.long(Doc.micros(at) + 1)); () }
    broken { other => other.put("since", Doc.long(Long.MaxValue)); () }
    broken { other => other.put("cost", Doc.int(1)); () }
    broken { other => other.put("revision", Doc.long(1L)); () }
    broken { other => other.put("fence", Doc.int(0)); () }
    broken { other => other.put("until", Doc.text("2026-01-01T00:00:00Z")); () }
    broken { other => other.put("bulk", Doc.int(0)); () }
    broken { other => other.put("source", Doc.text(job.source.toString.toUpperCase)); () }
    broken { other => other.put("run", Doc.text("not an id")); () }
    broken { other => other.put("state", Doc.text("Paused")); () }
    broken { other => other.put("stage", Doc.text("Indexing")); () }
    storage.writing(_.in("ch_jobs").put(written))
    assertEquals(kept(storage, job.id), Some(job))
  }}

  test("every write derives a job's order keys and its costs from the job: a job is sized exactly while it is Queued with a window count, it orders by the time since which it waits and last without one, and it costs a status page what its row measures, as it is kept and as it is shown parked") { MongoFixture { fixture =>
    val storage = started(fixture)
    val job = queuedJob("a")
    def keys(of: StoredJob): (Boolean, Long, Long, Long) = { put(storage, of); val stored = document(fixture, of.id); (stored.getBoolean("sized").getValue, stored.getInt64("since").getValue, stored.getInt64("cost").getValue, stored.getInt64("parkedCost").getValue) }
    val since = Doc.micros(at)
    assertEquals(keys(job), (false, since, row(job), row(job)))
    val deferred = job.copy(total = Some(150), fence = 2L)
    assertEquals(keys(deferred), (true, since, row(deferred), row(deferred.copy(total = None))))
    val running = deferred.copy(state = JobState.Running, attempts = 1, completed = 12, until = Some(at.plusSeconds(300)))
    assertEquals(keys(running), (false, since, row(running), row(running.copy(state = JobState.Queued, attempts = 0, completed = 0, total = None))))
    assert(row(running) != row(running.parked), "a parked row costs another number than the kept one")
    val failed = running.copy(state = JobState.Failed, error = Some("annotation-attempts-exhausted"), failureStage = Some(IndexingStage.Annotation), until = None, waitingSince = None)
    assertEquals(keys(failed), (false, Long.MaxValue, row(failed), row(failed.copy(state = JobState.Queued, attempts = 0, completed = 0, total = None))))
    assertEquals((job.parked, running.parked.state, running.parked.attempts, queuedJob("a").copy(state = JobState.Running, attempts = 0).parked.attempts), (job, JobState.Queued, 0, 0))
    // How a status page shows a job under its owner's indexing: parked only while it is Running and not admitted.
    val (on, off, moved) = (Indexing(true, 0L), Indexing(false, 0L), Indexing(true, 1L))
    assertEquals(List(on, off, moved).map(running.parkedUnder), List(false, true, true))
    assertEquals(List(on, off, moved).map(job.parkedUnder) ++ List(on, off, moved).map(failed.parkedUnder), List.fill(6)(false))
    assertEquals((running.shown(on), running.shown(off), failed.shown(off)), (running.info, running.parked.info, failed.info))
    assertEquals(failed.info.failureStage.map(_.toString), Some("Annotation"))
  }}

  test("a queued job is inserted, and only an unfinished one; a second job of a source's revision and profile fails its unit at the unique key, a fault of the store, and nothing of that unit exists") { MongoFixture { fixture =>
    val storage = started(fixture)
    val job = queuedJob("a")
    storage.writing(JobDocs.queued(_, job))
    assertEquals(kept(storage, job.id), Some(job))
    intercept[IllegalArgumentException](storage.writing(JobDocs.queued(_, queuedJob("a").copy(state = JobState.Failed))))
    val before = head(storage)
    val other = queuedJob("b")
    val failure = intercept[StorageFailure](storage.writing { unit => JobDocs.queued(unit, other); JobDocs.queued(unit, queuedJob("a", job.source)) })
    assertEquals((failure.failureClass, failure.state), (StorageFailureClass.Fault, Some("store-fault")))
    assertEquals((kept(storage, other.id), head(storage), fixture.db.rows("ch_jobs").size), (None, before, 1))
    // Another revision or another profile of the source is another key.
    storage.writing { unit => JobDocs.queued(unit, queuedJob("a", job.source, revision = 2)); JobDocs.queued(unit, queuedJob("a", job.source).copy(profile = "another-profile")) }
    assertEquals(storage.reading(JobDocs.unfinished(_, job.source, "a")).map(found => (found.revision, found.profile)).toSet, Set((1, profile), (2, profile), (1, "another-profile")))
  }}

  test("a supersession is decided and counted before it is written: each job a document and the collection's index entries; written, each job is Failed superseded-revision under a new fence, without a lease, a hold or the stage of a last failure, and everything else of it is as it was") { MongoFixture { fixture =>
    val storage = started(fixture)
    val running = queuedJob("a").copy(state = JobState.Running, attempts = 2, fence = 4L, until = Some(at.plusSeconds(300)), error = Some("model-timeout"), failureStage = Some(IndexingStage.Embedding),
      completed = 2, total = Some(5), consecutive = 1)
    val held = queuedJob("a").copy(until = Some(at.plusSeconds(60)), error = Some(Jobs.transientCode), consecutive = 3, attempts = 1, fence = 2L)
    val untouched = queuedJob("b")
    put(storage, running, held, untouched)
    val before = head(storage)
    val writes = storage.reading(JobDocs.superseding(_, List(running, held), storage.limits.jobs.checkpoints))
    assertEquals((writes.documents, writes.indexEntries), (2L, 10L))
    assertEquals((kept(storage, running.id), kept(storage, held.id), head(storage)), (Some(running), Some(held), before), "nothing is written by the decision")
    assertEquals(storage.reading(JobDocs.superseding(_, Nil, storage.limits.jobs.checkpoints)).documents, 0L)
    storage.writing(writes.write)
    def ended(job: StoredJob): StoredJob = job.copy(state = JobState.Failed, error = Some(Jobs.supersededRevision), failureStage = None, fence = job.fence + 1, until = None)
    assertEquals((kept(storage, running.id), kept(storage, held.id), kept(storage, untouched.id), head(storage)), (Some(ended(running)), Some(ended(held)), Some(untouched), before + 1))
    assertEquals(storage.reading(JobDocs.read(_, JobDocs.Unfinished)).map(_.id), Vector(untouched.id), "an ended job is no longer of the queue")
    storage.writing(JobDocs.superseded(_, List(untouched), storage.limits.jobs.checkpoints))
    assertEquals(kept(storage, untouched.id), Some(ended(untouched)))
    val composed = JobWrites(1L, 5L, _ => ()).and(JobWrites(2L, 2L, _ => ()))
    assertEquals((composed.documents, composed.indexEntries, JobWrites.none.documents, JobWrites.none.indexEntries), (3L, 7L, 0L, 0L))
  }}

  test("a job is written under a claim's lease only while its document stands Running under the fence and the run it was read with and its lease has not ended by the server's clock at the write: then it is written whole, as every write writes a job; a job whose lease has ended, that another fence or run holds, or that is not Running is as it was, and the write says so") { MongoFixture { fixture =>
    val storage = started(fixture)
    val now = storage.reading(_.now)
    val leased = queuedJob("a").copy(state = JobState.Running, attempts = 1, fence = 3L, until = Some(now.plusSeconds(300)), completed = 2, total = Some(7))
    val recorded = leased.copy(state = JobState.Queued, attempts = 0, until = Some(now.plusSeconds(60)), error = Some(Jobs.transientCode), failureStage = Some(IndexingStage.Annotation), consecutive = 1,
      completed = 0, total = None)
    put(storage, leased)
    val before = head(storage)
    assert(storage.writing(JobDocs.putLeased(_, leased, recorded)))
    assertEquals((kept(storage, leased.id), head(storage)), (Some(recorded), before + 1))
    val written = document(fixture, leased.id)
    put(storage, recorded)
    assertEquals(document(fixture, leased.id), written, "the document that a write of the job whole leaves")
    def refused(stands: StoredJob, read: StoredJob): Unit = {
      put(storage, stands)
      assert(!storage.writing(JobDocs.putLeased(_, read, recorded)), s"$stands read as $read")
      assertEquals(kept(storage, leased.id), Some(stands))
    }
    refused(leased.copy(until = Some(now.minusSeconds(1))), leased.copy(until = Some(now.minusSeconds(1))))
    refused(leased.copy(until = Some(now)), leased.copy(until = Some(now)))
    refused(leased.copy(until = None), leased.copy(until = None))
    refused(leased.copy(fence = 4L), leased)
    refused(leased.copy(run = UUID.randomUUID()), leased)
    refused(leased.copy(state = JobState.Queued), leased)
    assertEquals(intercept[IllegalArgumentException](storage.writing(JobDocs.putLeased(_, leased, recorded.copy(id = UUID.randomUUID())))).getMessage, "requirement failed: a job is written in the place of its own document")
  }}

  test("the renewal of the claim order writes every unfinished job, and only its time and its class: it waits from the one time given, as bulk work when it was retried and as fresh work otherwise; a finished job is as it was; made again it changes the time alone") { MongoFixture { fixture =>
    val storage = started(fixture)
    val fresh = queuedJob("a").copy(waitingSince = None, bulk = None)
    val retried = queuedJob("a").copy(retryEpoch = 2L, bulk = Some(false), state = JobState.Running, attempts = 1, fence = 1L, until = Some(at.plusSeconds(300)))
    val marked = queuedJob("b").copy(bulk = Some(true))
    val complete = queuedJob("b").copy(state = JobState.Complete, bulk = Some(true), retryEpoch = 1L)
    val failed = queuedJob("c").copy(state = JobState.Failed, error = Some("synthetic-failure"), waitingSince = None, bulk = None)
    put(storage, fresh, retried, marked, complete, failed)
    assertEquals(storage.reading(JobDocs.count(_, JobDocs.Unfinished)), 3L)
    val first = at.plusSeconds(3600)
    def reseed(at: Instant): (Long, Long) = storage.writing(unit => JobDocs.reseed(unit, at, JobDocs.read(unit, JobDocs.Unfinished), Set.empty))
    assertEquals(reseed(first), (3L, 1L))
    def seeded(job: StoredJob, time: Instant, bulk: Boolean): Option[StoredJob] = Some(job.copy(waitingSince = Some(time), bulk = Some(bulk)))
    assertEquals(List(fresh, retried, marked, complete, failed).map(job => kept(storage, job.id)), List(seeded(fresh, first, false), seeded(retried, first, true), seeded(marked, first, false), Some(complete), Some(failed)))
    assertEquals(List(fresh, retried).map(job => document(fixture, job.id).getInt64("since").getValue), List.fill(2)(Doc.micros(first)), "the order key follows")
    val second = first.plusSeconds(1)
    assertEquals(reseed(second), (3L, 1L))
    assertEquals(List(fresh, retried, marked, complete, failed).map(job => kept(storage, job.id)), List(seeded(fresh, second, false), seeded(retried, second, true), seeded(marked, second, false), Some(complete), Some(failed)))
  }}

  test("the reads of jobs: by id and by more ids than a statement asks for, a source's unfinished jobs, every unfinished job, an owner's jobs in the order of their ids with their count, and what each costs a status page under its owner's indexing without a job being fetched") { MongoFixture { fixture =>
    val storage = started(fixture)
    val source = UUID.randomUUID()
    val older = queuedJob("a", source).copy(state = JobState.Running, attempts = 1, fence = 1L, until = Some(at.plusSeconds(300)), completed = 2, total = Some(7))
    val headJob = queuedJob("a", source, revision = 2)
    val ended = queuedJob("a", source, revision = 3).copy(state = JobState.Failed, error = Some(Jobs.supersededRevision))
    val others = (0 until 9).map(index => queuedJob(if (index % 2 == 0) "a" else "b").copy(state = if (index % 3 == 0) JobState.Complete else JobState.Queued)).toList
    val all = older :: headJob :: ended :: others
    put(storage, all*)
    def ids(jobs: Seq[StoredJob]): List[String] = jobs.map(_.id.toString).toList
    assertEquals(storage.reading(JobDocs.all(_, all.map(_.id) ++ List(UUID.randomUUID(), older.id))).sortBy(_.id.toString), all.sortBy(_.id.toString).toVector)
    assertEquals(storage.reading(JobDocs.all(_, Nil)), Vector.empty[StoredJob])
    assertEquals(storage.reading(JobDocs.unfinished(_, source, "a")).sortBy(_.revision), Vector(older, headJob))
    assertEquals(storage.reading(JobDocs.unfinished(_, UUID.randomUUID(), "a")), Vector.empty[StoredJob])
    assertEquals(ids(storage.reading(JobDocs.read(_, JobDocs.Unfinished))).sorted, ids(all.filter(_.unfinished)).sorted)
    val owned = all.filter(_.owner == "a").sortBy(_.id.toString)
    assertEquals(storage.reading(JobDocs.read(_, JobDocs.owned(List("a")))), owned.toVector, "an owner's jobs, of every state, by their ids")
    assertEquals(storage.reading(JobDocs.read(_, JobDocs.owned(List("a")).skipping(2).limited(3))), owned.slice(2, 5).toVector)
    assertEquals(ids(storage.reading(JobDocs.read(_, JobDocs.owned(List("a", "b"))))), ids(all).sorted)
    assertEquals(storage.reading(unit => (JobDocs.count(unit, JobDocs.owned(List("a"))), JobDocs.count(unit, JobDocs.owned(List("b", "nobody"))), JobDocs.count(unit, JobDocs.owned(List("nobody"))))),
      (owned.size.toLong, all.count(_.owner == "b").toLong, 0L))
    // The costs of a page, by a projection: a Running job that its owner's indexing no longer admits costs what it
    // costs parked.
    def costs(indexing: Indexing): Vector[Long] = storage.reading(JobDocs.costs(_, JobDocs.owned(List("a")), _ => indexing))
    assertEquals(costs(Indexing(true, 0L)), owned.map(row).toVector)
    val parked = owned.map(job => row(if (job.id == older.id) job.copy(state = JobState.Queued, attempts = 0, completed = 0, total = None) else job)).toVector
    assertEquals((costs(Indexing(false, 0L)), costs(Indexing(true, 3L))), (parked, parked))
    assert(parked != owned.map(row).toVector)
    // More ids than one statement asks for.
    val many = (0 until JobDocs.IdsAsked + 20).map(_ => queuedJob("c")).toList
    many.grouped(500).foreach(group => put(storage, group*))
    assertEquals(ids(storage.reading(JobDocs.all(_, many.map(_.id)))).sorted, ids(many).sorted)
  }}

  /** Jobs of every kind that a claim's reads tell apart, each of a source of its own: of four owners, one of them
    * never asked, in two profiles; Queued ones free, held until before, at and after `at`, at the attempt limit and
    * sized; Running, Failed and Complete ones; with a time since which they wait among few, so that many are equal,
    * or without one; of each class and of none. */
  private def generated(random: scala.util.Random, count: Int): Vector[StoredJob] = {
    // Two ids that the order of UTF-16 code units and the order of UTF-8 bytes place differently, and one that is empty.
    val owners = Vector("a", "\uE000", "\uD800\uDC00", "")
    Vector.fill(count) {
      val base = queuedJob(owners(random.nextInt(owners.size)), new UUID(random.nextLong(), random.nextLong())).copy(profile = if (random.nextInt(8) == 0) "another-profile" else profile,
        waitingSince = Option.when(random.nextInt(6) != 0)(at.minusSeconds(random.nextInt(4) * 10L)), bulk = random.nextInt(5) match { case 0 => None; case 1 | 2 => Some(true); case _ => Some(false) })
      random.nextInt(12) match {
        case 0 => base.copy(until = Some(at.minusNanos(1000L)), error = Some(Jobs.transientCode))
        case 1 => base.copy(until = Some(at), error = Some(Jobs.transientCode))
        case 2 => base.copy(until = Some(at.plusNanos(1000L)), error = Some(Jobs.transientCode))
        case 3 => base.copy(attempts = Jobs.attemptLimit)
        case 4 => base.copy(attempts = Jobs.attemptLimit - 1, total = Some(40))
        case 5 => base.copy(total = Some(150))
        case 6 => base.copy(state = JobState.Running, attempts = 1, fence = 1L, until = Some(at.plusSeconds(random.nextInt(3) - 1L)))
        case 7 => base.copy(state = if (random.nextBoolean()) JobState.Failed else JobState.Complete)
        case _ => base
      }
    }
  }
  /** What the claim's rule says of a Queued job that a claim may be offered, as far as the job's own document tells. */
  private def offered(job: StoredJob, asked: Seq[String], blocked: Set[UUID]): Boolean = job.state == JobState.Queued && job.profile == profile && asked.contains(job.owner) &&
    job.attempts < Jobs.attemptLimit && job.until.forall(!_.isAfter(at)) && !blocked(job.source)

  test("the Queued candidates of today's order are the first of the claim's rule: of the asked owners in the store's order of their ids, which is that of their UTF-8 bytes, and within an owner in the order of their sources' ids; a job that is held, without attempts left, of a blocked source, of another profile or of an owner that is not asked is not offered, nor a sized one without the permit") { MongoFixture { fixture =>
    val storage = started(fixture)
    val random = new scala.util.Random(20261208L)
    val jobs = generated(random, 400)
    jobs.grouped(100).foreach(group => put(storage, group*))
    val order = Ordering.by[StoredJob, String](_.owner)(using JobDocs.textOrder).orElse(Ordering.by[StoredJob, UUID](_.source)(using ClaimRule.sourceOrder))
    assert(JobDocs.textOrder.lt("\uE000", "\uD800\uDC00") && Ordering.String.gt("\uE000", "\uD800\uDC00"), "the two orders of text differ on these ids")
    var compared = 0
    for (asked <- List(List("a", "\uE000", "\uD800\uDC00"), List("\uD800\uDC00", "a"), List(""), List("nobody")); sized <- List(true, false); limit <- List(1, ClaimRule.maxProbes, 500)) {
      val running = storage.reading(unit => JobDocs.running(new JobDocs.View(unit, None), profile, asked, 1000))
      assertEquals(running.map(_.id).toSet, jobs.filter(job => job.state == JobState.Running && job.profile == profile && asked.contains(job.owner)).map(_.id).toSet)
      // Every other source is blocked as well, as those with a Running job are for a claim.
      val blocked = (running.map(_.source) ++ jobs.filter(_ => random.nextInt(10) == 0).map(_.source)).toSet
      val expected = jobs.filter(job => offered(job, asked, blocked) && (sized || job.total.isEmpty)).sorted(using order).take(limit)
      assertEquals(storage.reading(unit => JobDocs.today(new JobDocs.View(unit, None), profile, asked, at, blocked.toSeq, sized, limit)), expected, s"asked $asked, sized $sized, limit $limit")
      compared += expected.size
    }
    assert(compared > 300, s"the generated jobs exercised the read: $compared")
    assertEquals(storage.reading(unit => JobDocs.running(new JobDocs.View(unit, None), profile, List("a"), 2)).size, 2, "no more Running jobs than asked for")
  }}

  test("the Queued candidates of a step of the waiting order are the first of the claim's rule: those the step admits by class and by size, in the order of the time since which each waits, a job without one last, and within one time in the order of the sources' ids; a job that is held, without attempts left, of a blocked source, of another profile or of an owner that is not asked is not offered") { MongoFixture { fixture =>
    val storage = started(fixture)
    val random = new scala.util.Random(20261209L)
    val jobs = generated(random, 400)
    jobs.grouped(100).foreach(group => put(storage, group*))
    val order = Ordering.by[StoredJob, ClaimRule.Job](_.ruled)(using ClaimRule.waitingOrder)
    val steps = (0 to 3).flatMap(lane => ClaimRule.steps(ClaimLane.of(lane, 1, 1))).distinct.toList
    assertEquals(steps.map(step => (step.bulk, step.sized)).toSet, Set[(Option[Boolean], Option[Boolean])]((None, Some(true)), (None, None), (Some(true), Some(false)), (Some(false), Some(false))))
    var compared = 0
    for (asked <- List(List("a", "\uE000", "\uD800\uDC00"), List("", "a"), List("nobody")); step <- steps; limit <- List(1, ClaimRule.maxProbes, 500)) {
      val blocked = jobs.filter(_ => random.nextInt(10) == 0).map(_.source).toSet
      val expected = jobs.filter(job => offered(job, asked, blocked) && step.admits(job.ruled)).sorted(using order).take(limit)
      assertEquals(storage.reading(unit => JobDocs.waiting(new JobDocs.View(unit, None), profile, asked, at, blocked.toSeq, step, limit)), expected, s"asked $asked, step $step, limit $limit")
      compared += expected.size
    }
    assert(compared > 300, s"the generated jobs exercised the read: $compared")
  }}

  test("a unit judges leases and holds a microsecond after its reading of the store's clock, which has whole milliseconds: an end that equals the reading has been reached and passed") { MongoFixture { fixture =>
    val storage = started(fixture)
    val (now, judged) = storage.reading(unit => (unit.now, JobDocs.judged(unit)))
    assertEquals((now.getNano % 1000000, java.time.Duration.between(now, judged)), (0, java.time.Duration.ofNanos(1000L)))
    // A hold whose end is the reading no longer holds, and a lease whose end is the reading has ended and is not valid.
    val held = queuedJob("a").copy(until = Some(now)).ruled
    val leased = held.copy(state = JobState.Running, attempts = 1)
    assert(ClaimRule.claimable(held, 0L, judged) && ClaimRule.claimable(leased, 0L, judged) && !ClaimRule.leased(leased, judged))
    val later = Some(now.plusMillis(1))
    assert(!ClaimRule.claimable(held.copy(until = later), 0L, judged) && !ClaimRule.claimable(leased.copy(until = later), 0L, judged) && ClaimRule.leased(leased.copy(until = later), judged))
  }}
}
