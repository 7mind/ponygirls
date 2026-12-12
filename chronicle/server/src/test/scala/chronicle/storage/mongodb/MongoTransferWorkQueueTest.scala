package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.{JobState as _, *}
import chronicle.storage.transfer.{Backend, ExportWitness, FreezeId, FreezeRequest, Frozen, NativeHead, Refusal, Reservation, TargetId, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.MongoClients
import com.mongodb.client.model.Filters
import com.mongodb.ExplainVerbosity
import io.circe.Json
import java.time.Instant
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoStore}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

final class MongoTransferWorkQueueTest extends munit.FunSuite {
  private val config = Fixtures.config()
  private val declaration = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
  private val profile = config.profile
  private val instant = Instant.parse("2026-03-04T05:06:07.123456Z")
  private val digest = Digest.hash(utf8("witness fixture"))
  private val scope = ClaimScope.Owner("a")
  private val orders = Vector(Claims.Order.Today(LargeJobs.Admitted), Claims.Order.Waiting(ClaimLane.of(1, 1, 0)))
  private val beforeLimit = Bounds(1, Bounds.Production.bytes)
  private val lease = 300

  private def open(fixture: MongoFixture, mongo: MongoStore): MongoStorage = fixture.storage(mongo, config, Limits.production, UnitSeam.none)
  private def start(fixture: MongoFixture, mongo: MongoStore): MongoStorage = {
    val out = open(fixture, mongo)
    out.start(declaration, _ => ())
    out
  }
  /** Here the control is deliberately dark. Only the fixture constructs the witness; reopens use the exact same one. */
  private def witness(mongo: MongoStore, fixture: MongoFixture): ExportWitness.Target = {
    val target = TargetId(UUID.randomUUID(), fixture.db.name, Backend.MongoDB)
    val request = FreezeRequest(FreezeId(UUID.randomUUID()), target, Placement.Store)
    val frozen = Frozen(request, Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(), request.id.value, instant,
      Placement.Store, digest, digest, digest, digest))
    ExportWitness.Target(Reservation(frozen, digest), NativeHead(target, mongo.read(_.head), digest.bytes))
  }
  private def page(mongo: MongoStore, at: ExportWitness.Target, kind: Kind, after: Option[Cursor] = None, bounds: Bounds = Bounds.Production): Page =
    mongo.read(MongoTransferWorkQueue.page(_, at, kind, after, bounds))
  private def refused(code: Refusal, kind: Kind)(work: => Any): TransferFailure = {
    val f = intercept[TransferFailure](work)
    assertEquals((f.code, f.kind), (code, Some(kind)))
    f
  }
  private def summary(kind: Kind, rows: Vector[Record]): KindSummary = {
    val acc = new KindAccumulator(kind)
    rows.foreach(acc.add)
    acc.finish()
  }
  private def load: String = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def measured(name: String)(body: => Unit): Unit = {
    val start = System.nanoTime()
    val before = load
    try body finally println(f"WORK queue: $name ${(System.nanoTime() - start) / 1e6}%.1f ms load $before -> $load")
  }

  private def nativeJob(fixture: MongoFixture, id: UUID): BsonDocument =
    fixture.db.rows("ch_jobs").find(_.getString("_id").getValue == id.toString).get

  /** Independent native observation of a serving write, without `JobDocs.job` or the transfer converter. The
    * on-wire range is not expected to be present in work written by MongoDB. */
  private def observed(fixture: MongoFixture, id: UUID): Record.Job = {
    val row = nativeJob(fixture, id)
    def micros(name: String): Option[Instant] = opt(name)(value => {
      val micro = value.asInt64().getValue
      Instant.ofEpochSecond(Math.floorDiv(micro, 1000000L), Math.floorMod(micro, 1000000L) * 1000L)
    })
    def int(name: String): Int = row.getInt32(name).getValue
    def long(name: String): Long = row.getInt64(name).getValue
    def text(name: String): String = row.getString(name).getValue
    def opt[A](name: String)(read: org.bson.BsonValue => A): Option[A] = Option(row.get(name)).filterNot(_.isNull).map(read)
    Record.Job(id, RevisionId(UUID.fromString(text("source")), int("revision")), text("profile"), UUID.fromString(text("run")),
      JobState.valueOf(text("state")), int("attempts"), long("fence"), micros("until"), opt("error")(_.asString().getValue),
      opt("stage")(_.asString().getValue), int("completed"), opt("total")(_.asInt32().getValue), long("retryEpoch"),
      int("consecutive"), None, long("indexingEpoch"), micros("waitingSince"), opt("bulk")(_.asBoolean().getValue))
  }

  test("real held, failed and complete work reads back after reopen; product retirement does not erase the finished job") { measured("worker hold/retirement") { MongoFixture { fixture =>
    val mongo = fixture.store()
    val storage = start(fixture, mongo)
    val held = storage.ingest("a", Fixtures.snapshot())
    val old = storage.claim(storage.knownProfiles, scope, lease).get
    refused(Refusal.LiveWork, Kind.Job)(page(mongo, witness(mongo, fixture), Kind.Job))
    val end = storage.holdTransient(old, Some(IndexingStage.Annotation), Deadline.now + 30.seconds) match {
      case TransientOutcome.Held(1, until) => until
      case other => fail(s"worker did not hold its job: $other")
    }
    val failed = storage.ingest("b", Fixtures.snapshot())
    val failedAttempt = storage.claim(storage.knownProfiles, ClaimScope.Owner("b"), lease).get
    storage.fail(failedAttempt, AnnotationAttempts.exhaustedCode, IndexingStage.Annotation)
    val completed = storage.ingest("b", PublicationFixtures.request(PublicationFixtures.dense(3)))
    val completeAttempt = storage.claim(storage.knownProfiles, ClaimScope.Owner("b"), lease).get
    assertEquals(completeAttempt.jobId, completed.jobId)
    val checkpoint = IndexCheckpoints.key(completeAttempt, IndexingStage.Embedding, 0, 0, "queue-retirement", Json.Null)
    val embedding = Json.arr(Json.fromInt(1), Json.fromInt(0), Json.fromInt(0))
    storage.checkpoint(completeAttempt, checkpoint, embedding)
    val coordinates = Coordinates.of(completeAttempt, checkpoint)
    def nativePart: (Boolean, Long) = mongo.read { unit =>
      Work.collection.in(unit).get(coordinates.key).nonEmpty -> Values.collection.in(unit).count(Values.ofWork(coordinates).all, None)
    }
    assertEquals(storage.checkpoint(completeAttempt, checkpoint), Some(embedding))
    assert(storage.publishProblems(completeAttempt, ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(completeAttempt))))
    val expected = Vector(held.jobId, failed.jobId, completed.jobId).map(observed(fixture, _)).sortBy(_.job.toString)
    assertEquals(expected.map(r => r.job -> r.state).toMap, Map(held.jobId -> JobState.Queued, failed.jobId -> JobState.Failed, completed.jobId -> JobState.Complete))
    assertEquals(expected.find(_.job == held.jobId).flatMap(_.holdUntil), Some(end))
    val beforeRetirement = nativePart
    assert(beforeRetirement._1 && beforeRetirement._2 > 0L)
    storage.retire(completeAttempt)
    storage.maintenance.retire.unsafeRunSync()
    assertEquals(nativePart, (false, 0L))
    val at = witness(mongo, fixture)
    val first = page(mongo, at, Kind.Job, bounds = beforeLimit)
    val reopened = fixture.store()
    assertEquals(first.records ++ page(reopened, at, Kind.Job, first.next).records, expected)
    assertEquals(open(fixture, reopened).claim(storage.knownProfiles, scope, lease), None)
    assert(!open(fixture, reopened).renew(old, lease), "the held job does not restore its last claim")
  }}}

  private def ingest(storage: MongoStorage, owner: String): (IngestReceipt, Record.Source) = {
    val request = Fixtures.snapshot()
    val receipt = storage.ingest(owner, request)
    val held = storage.reading(Sources.get(_, receipt.sessionId)).get
    receipt -> Record.Source(receipt.sessionId, owner, held.key, receipt.revision, None, tombstone = false)
  }
  private def carry(mongo: MongoStore, receipt: IngestReceipt, source: Record.Source, row: Record.Job): MongoTransferWorkQueueCodec.Insertion = {
    val insert = MongoTransferWorkQueueCodec.prepareJob(row, source)
    mongo.write { unit =>
      assert(JobDocs.collection.in(unit).delete(receipt.jobId.toString))
      unit.admit(insert.documents, insert.indexEntries)
      insert.write(unit)
    }
    insert
  }
  private def queued(receipt: IngestReceipt): Record.Job = Record.Job(receipt.jobId, RevisionId(receipt.sessionId, receipt.revision),
    profile, UUID.randomUUID(), JobState.Queued, 1, 42L, Some(instant), Some("model-http"), Some("Annotation"), 0,
    None, 12L, 3, None, 4L, Some(instant.minusSeconds(500L)), Some(false))

  test("admitted absolute microseconds, fences, nullable wait classes and retry facts survive insert and an unsigned UUID seek") { measured("admitted jobs/reopen") { MongoFixture { fixture =>
    val mongo = fixture.store()
    val storage = start(fixture, mongo)
    val (receipt, a) = ingest(storage, "a")
    val (other, b) = ingest(storage, "b")
    val first = queued(receipt).copy(job = UUID.fromString("7fffffff-0000-0000-0000-000000000001"))
    val second = queued(other).copy(job = UUID.fromString("80000000-0000-0000-0000-000000000000"), state = JobState.Failed,
      holdUntil = None, waitingSince = None, bulk = None, completedWindows = 2, totalWindows = Some(7))
    val firstCost = carry(mongo, receipt, a, first)
    val secondCost = carry(mongo, other, b, second)
    Vector(first -> firstCost, second -> secondCost).foreach { (record, plan) =>
      val native = fixture.db.rows("ch_jobs").find(_.getString("_id").getValue == record.job.toString).get
      assertEquals(plan.bsonBytes.toLong, ContentRows.size(native))
    }
    println(s"WORK queue admission BSON jobs bytes=${firstCost.bsonBytes}/${secondCost.bsonBytes} keys=${firstCost.indexEntries}")
    val at = witness(mongo, fixture)
    val tooShort = encode(first).size - 1L
    assertEquals(refused(Refusal.Limit, Kind.Job)(page(mongo, at, Kind.Job, bounds = Bounds(2, tooShort))).range, Some(rangeOf(key(first))))
    val exact = page(mongo, at, Kind.Job, bounds = Bounds(2, tooShort + 1L))
    assertEquals(exact.records, Vector(first))
    val reopened = fixture.store()
    val rest = page(reopened, at, Kind.Job, exact.next)
    assertEquals(rest.records, Vector(second))
    assertEquals(rest.next, None)
    mongo.write(unit => Targets.put(unit, a.owner, OwnerTarget(first.profile, 9L)))
    val current = open(fixture, reopened).claim(storage.knownProfiles, scope, lease).get
    assertEquals((current.jobId, current.runId, current.fence, MongoAttempt.epoch(current)), (first.job, first.run, first.fence + 1L, first.retryEpoch))
    assertEquals(current.targetEpoch, storage.reading(Targets.get(_, a.owner)).get.epoch)
    val running = nativeJob(fixture, first.job)
    assertEquals(running.getInt32("attempts").getValue, first.attempts + 1)
    assertEquals(running.getInt32("consecutive").getValue, first.transientFailures)
  }}}

  test("both claim orders take a hold ending one microsecond after the cached server tick; preflight refuses it and a present transient range") { measured("one microsecond hold") { MongoFixture { fixture =>
    val mongo = fixture.store()
    val storage = start(fixture, mongo)
    val (receipt, source) = ingest(storage, "a")
    val k = key(queued(receipt))
    def refuseAt(code: Refusal, row: Record.Job): Unit =
      assertEquals(refused(code, Kind.Job)(MongoTransferWorkQueueCodec.prepareJob(row, source)).range, Some(rangeOf(k)))
    val row = queued(receipt)
    refuseAt(Refusal.UnrepresentableStaging, row.copy(transientRange = Some(0)))
    refuseAt(Refusal.UnrepresentableStaging, row.copy(transientRange = Some(7)))
    refuseAt(Refusal.QueuePrecision, row.copy(waitingSince = Some(Doc.ofMicros(Long.MaxValue))))
    refuseAt(Refusal.QueuePrecision, row.copy(waitingSince = Some(Instant.MAX)))
    refuseAt(Refusal.QueuePrecision, row.copy(waitingSince = Some(Doc.ofMicros(Long.MinValue))))
    refuseAt(Refusal.QueuePrecision, row.copy(waitingSince = Some(instant.plusNanos(1L))))
    mongo.write { unit =>
      val tick = unit.now
      val previous = JobDocs.job(JobDocs.collection.in(unit).get(receipt.jobId.toString).get)
      def read(offset: Long): Vector[Option[UUID]] = {
        JobDocs.put(unit, previous.copy(until = Some(tick.plusNanos(offset * 1000L))))
        orders.map(order => Claims.read(unit, storage.knownProfiles, scope, order, owner => storage.ownerIndexing(unit, owner, None), storage.limits.jobs)
          .plan.taken.map(_.job.id))
      }
      assertEquals(read(2L), Vector(None, None))
      val early = tick.plusNanos(1000L)
      assert(early.isAfter(unit.now))
      assertEquals(read(1L), Vector.fill(2)(Some(receipt.jobId)))
      assertEquals(read(0L), Vector.fill(2)(Some(receipt.jobId)))
      refuseAt(Refusal.QueuePrecision, row.copy(holdUntil = Some(early)))
      // Neighbors of that residue still fit and keep their original absolute times.
      Vector(tick, tick.plusNanos(2000L), tick.minusNanos(1000L)).foreach(at =>
        MongoTransferWorkQueueCodec.prepareJob(row.copy(holdUntil = Some(at)), source))
    }
  }}}

  private val big = (1L << 53) + 1L
  private def update(id: String, sequence: Long): CollectorProgressUpdate =
    CollectorProgressUpdate(id, sequence, UUID.randomUUID(), CollectorPhase.Uploading, instant.toString,
      CollectorCounters(1, 1, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, big), big + 9L, big, Some(10L), None)
  private def report(owner: String, update: CollectorProgressUpdate, received: Instant = instant): Record.Collector =
    Record.Collector(owner, update.collectorId, update.sequence, Value.SemanticJson(chronicle.Wire.encode(CollectorProgressUpdate.codecJson, update)), received)

  test("latest collector reports cross native escaping, owner boundaries and UTF-8 order; disable and repeat keep the whole report") { measured("collector order/reopen") { MongoFixture { fixture =>
    val mongo = fixture.store()
    val storage = start(fixture, mongo)
    // In tuple order these are not in native escaped key order. Supplementary Unicode follows the BMP here.
    val author = Vector("a" -> "x", "a" -> "x&", "a" -> "x/", "a" -> "x/é", "a" -> "x\ue000", "a" -> "x🦄", "b" -> "x%2F")
    val written = author.zipWithIndex.map { case ((owner, id), i) => (owner, update(id, big + i), instant.plusNanos(i * 1000L)) }
    written.reverse.foreach { (owner, supplied, at) => assert(storage.collectors.update(owner, supplied, at).accepted) }
    val (owner, last, time) = written.last
    assertEquals(storage.collectors.update(owner, last.copy(uploadedBytes = 1L), time.plusSeconds(7)), CollectorProgressAck(last.sequence, false))
    assertEquals(storage.collectors.update(owner, last.copy(sequence = big), time.plusSeconds(9)), CollectorProgressAck(last.sequence, false))
    storage.writing(Users.enable(_, "b", false))
    assertEquals(intercept[DomainError](storage.collectors.update(owner, last.copy(sequence = last.sequence + 1), time)).code, "unauthorized")
    val expected = written.map { (owner, supplied, received) => report(owner, supplied, received) }
    val at = witness(mongo, fixture)
    val encoded = encode(expected.head).size.toLong
    refused(Refusal.Limit, Kind.Collector)(page(mongo, at, Kind.Collector, bounds = Bounds(2, encoded - 1L)))
    val first = page(mongo, at, Kind.Collector, bounds = Bounds(2, encoded))
    assertEquals(first.records, expected.take(1))
    val reopen = fixture.store()
    assertEquals(first.records ++ page(reopen, at, Kind.Collector, first.next).records, expected)
    assertEquals(open(fixture, reopen).collectors.status("b"), List(last -> time))
    val census = mongo.read(MongoTransferWorkQueue.checkProducts(_, at, None, beforeLimit))
    assertEquals(census, None)
  }}}

  test("collector insert keeps canonical bytes and time; an extra JSON member or blocked report is refused before writing") { measured("collector insert/refusals") { MongoFixture { fixture =>
    val mongo = fixture.store()
    val storage = start(fixture, mongo)
    val supplied = update("/actual%2F", big)
    val row = report("b", supplied)
    val json = row.report.asInstanceOf[Value.SemanticJson].json
    def reject(code: Refusal, value: Value): Unit =
      assertEquals(refused(code, Kind.Collector)(MongoTransferWorkQueueCodec.prepareCollector(row.copy(report = value))).range, Some(rangeOf(key(row))))
    reject(Refusal.UnrepresentableStaging, Value.SemanticJson(json.deepMerge(Json.obj("notProduct" -> Json.True))))
    val huge = report("b", supplied.copy(error = Some("x" * (BlockBytes + 1))))
    val bytes = canonicalJson(huge.report.asInstanceOf[Value.SemanticJson].json)
    reject(Refusal.Limit, Value.Blocked(ValueForm.SemanticJson, ValueRef(bytes.size.toLong, Digest.hash(bytes))))
    assertEquals(storage.collectors.status("b"), Nil)
    storage.writing(Users.enable(_, "b", false))
    val plan = MongoTransferWorkQueueCodec.prepareCollector(row)
    mongo.write { unit => unit.admit(plan.documents, plan.indexEntries); plan.write(unit) }
    val reopened = fixture.store()
    assertEquals(open(fixture, reopened).collectors.status("b"), List(supplied -> instant))
    assertEquals(page(reopened, witness(reopened, fixture), Kind.Collector).records.map(encode), Vector(encode(row)))
    assertEquals(plan.largestDocument, ContentRows.size(fixture.db.rows("ch_collectors").head))
    println(s"WORK queue admission BSON collector bytes=${plan.bsonBytes} keys=${plan.indexEntries}")
    val error = intercept[ponygirls.mongodb.MongoFailure](mongo.write(plan.write))
    assertEquals(error.server, Some(11000))
  }}}

  test("report admission refuses a full block before writing; the measured ceiling reads back exactly") { measured("whole report byte ceiling") { MongoFixture { fixture =>
    val mongo = fixture.store()
    val storage = start(fixture, mongo)
    val base = update("wide", big).copy(error = Some(""))
    val baseBytes = canonicalJson(report("a", base).report.asInstanceOf[Value.SemanticJson].json).size
    def sized(bytes: Int): CollectorProgressUpdate = base.copy(error = Some("x" * (bytes - baseBytes)))
    val fullBlock = report("a", sized(BlockBytes))
    val ceiling = MongoTransferWorkQueueCodec.ReportCanonicalBytes
    val fits = sized(ceiling)
    val expected = report("a", fits)
    val oneMore = report("a", sized(ceiling + 1))
    Vector(fullBlock, oneMore).foreach { tooLarge =>
      assertEquals(refused(Refusal.Limit, Kind.Collector)(MongoTransferWorkQueueCodec.prepareCollector(tooLarge)).range,
        Some(rangeOf(key(tooLarge))))
    }
    assertEquals(storage.collectors.status("a"), Nil)
    assert(storage.collectors.update("a", fits, instant).accepted)
    val cost = MongoTransferWorkQueueCodec.prepareCollector(expected)
    val at = witness(mongo, fixture)
    val bean = java.lang.management.ManagementFactory.getThreadMXBean.asInstanceOf[com.sun.management.ThreadMXBean]
    val (actual, allocated) = mongo.read { unit =>
      val thread = Thread.currentThread().threadId()
      val before = bean.getThreadAllocatedBytes(thread)
      val result = MongoTransferWorkQueue.page(unit, at, Kind.Collector, None, Bounds.Production)
      result -> (bean.getThreadAllocatedBytes(thread) - before)
    }
    assertEquals(actual.records, Vector(expected))
    val charge = MongoTransferWorkQueueCodec.decodeCharge(Kind.Collector, cost.bsonBytes)
    println(s"WORK queue report ceiling $ceiling canonical bytes, BSON=${cost.bsonBytes}, decode charge=$charge, on-thread allocated bytes=$allocated")
    val longer = fits.copy(sequence = big + 1L, error = fits.error.map(_ + "x"))
    assert(storage.collectors.update("a", longer, instant.plusNanos(1000L)).accepted)
    val changed = witness(mongo, fixture)
    assertEquals(refused(Refusal.Limit, Kind.Collector)(page(mongo, changed, Kind.Collector)).range,
      Some(rangeOf(key(expected))))
  }}}

  test("native census distinguishes purge from an extra live job, and an old witness cannot read a resumed page or EOF") { measured("purge/extra/stale") { MongoFixture { fixture =>
    val mongo = fixture.store()
    val storage = start(fixture, mongo)
    val (receipt, a) = ingest(storage, "a")
    val (other, b) = ingest(storage, "b")
    val first = queued(receipt).copy(job = new UUID(0L, 1L))
    val purged = queued(other).copy(job = new UUID(-1L, -1L))
    carry(mongo, receipt, a, first)
    carry(mongo, other, b, purged)
    assert(storage.mutations.mutate("b")(_.purge(b.session)))
    val at = witness(mongo, fixture)
    assertEquals(page(mongo, at, Kind.Job).records, Vector(first))
    val prefix = page(mongo, at, Kind.Job, bounds = beforeLimit)
    assert(prefix.next.nonEmpty)
    assertEquals(page(mongo, at, Kind.Job, prefix.next), Page(Vector.empty, None))
    val wrong = prefix.next.map(_.copy(snapshot = digest))
    refused(Refusal.InvalidCursor, Kind.Job)(page(mongo, at, Kind.Job, wrong))
    assertEquals(fixture.db.rows("ch_jobs").size, 2)
    val census = mongo.read(MongoTransferWorkQueue.checkProducts(_, at, None, beforeLimit))
    assert(census.nonEmpty)
    assertEquals(mongo.read(MongoTransferWorkQueue.checkProducts(_, at, census, beforeLimit)), None)
    storage.maintenance.deletePurged.unsafeRunSync()
    val reopened = fixture.store()
    assertEquals(intercept[TransferFailure](page(reopened, at, Kind.Job, prefix.next)).code, Refusal.TargetChanged)
    assertEquals(intercept[TransferFailure](page(reopened, at, Kind.ValueBlock)).code, Refusal.TargetChanged)
    assertEquals(page(reopened, witness(reopened, fixture), Kind.Job).records, Vector(first))
    val added = storage.ingest("a", Fixtures.snapshot())
    val live = observed(fixture, added.jobId)
    val later = witness(reopened, fixture)
    val rows = page(reopened, later, Kind.Job).records
    assertEquals(rows, Vector(first, live))
    assertNotEquals(summary(Kind.Job, rows), summary(Kind.Job, Vector(first)))
    mongo.write(unit => JobDocs.collection.in(unit).insert(Doc("_id" -> Doc.long(17L))))
    val malformed = witness(reopened, fixture)
    refused(Refusal.InvalidRecord, Kind.Job)(page(reopened, malformed, Kind.Job))
    refused(Refusal.InvalidRecord, Kind.Job)(reopened.read(MongoTransferWorkQueue.checkProducts(_, malformed, None, beforeLimit)))
  }}}

  test("same-count collector substitution does not pass readback") { measured("same-count substitution") { MongoFixture { fixture =>
    val mongo = fixture.store()
    val storage = start(fixture, mongo)
    val initial = update("peer", big)
    storage.collectors.update("a", initial, instant)
    val other = initial.copy(uploadedBytes = initial.uploadedBytes - 1L)
    val replacement = report("a", other)
    mongo.write { unit =>
      Collectors.collection.in(unit).delete(Collectors.id("a", initial.collectorId))
      MongoTransferWorkQueueCodec.prepareCollector(replacement).write(unit)
    }
    val found = page(mongo, witness(mongo, fixture), Kind.Collector).records
    val read = summary(Kind.Collector, found)
    val independent = summary(Kind.Collector, Vector(report("a", initial)))
    assertEquals(read.count, independent.count)
    assertNotEquals(read.digest, independent.digest)
    assertEquals(found, Vector(replacement))
  }}}

  test("a trailing native purge range reaches EOF only when every remaining locator fits the inspected window") { measured("purged tail ceiling") { MongoFixture { fixture =>
    val mongo = fixture.store()
    val storage = start(fixture, mongo)
    val (receipt, a) = ingest(storage, "a")
    val (other, b) = ingest(storage, "b")
    val live = queued(receipt).copy(job = new UUID(0L, 0L))
    val purged = queued(other).copy(job = new UUID(Long.MinValue, 0L))
    carry(mongo, receipt, a, live)
    carry(mongo, other, b, purged)
    assert(storage.mutations.mutate("b")(_.purge(b.session)))
    val parent = JobDocs.job(fixture.db.rows("ch_jobs").find(_.getString("_id").getValue == purged.job.toString).get)
    // Native maintenance can have erased the revision products while keeping job cursors under this tombstone.
    val tail = (1 until MongoTransferWorkQueue.InspectedJobs).map(i =>
      JobDocs.insertionDocument(parent.copy(id = new UUID(Long.MinValue, i.toLong), revision = parent.revision + i)))
    mongo.write(unit => JobDocs.collection.in(unit).insertAll(tail))
    val exact = witness(mongo, fixture)
    val first = page(mongo, exact, Kind.Job, bounds = beforeLimit)
    assertEquals(first.records, Vector(live))
    assert(first.next.nonEmpty)
    assertEquals(page(mongo, exact, Kind.Job, first.next), Page(Vector.empty, None))
    val extra = parent.copy(id = new UUID(-1L, -1L), revision = parent.revision + tail.size + 1)
    mongo.write(unit => JobDocs.collection.in(unit).insert(JobDocs.insertionDocument(extra)))
    val grown = witness(mongo, fixture)
    val prefix = page(mongo, grown, Kind.Job, bounds = beforeLimit)
    assertEquals(prefix.records, Vector(live))
    val limit = refused(Refusal.Limit, Kind.Job)(page(mongo, grown, Kind.Job, prefix.next))
    assertEquals(limit.range, Some(rangeOf(Key(Kind.Job, Vector(Part.Id(extra.id))))))
    println(s"WORK queue native trailing rows ${tail.size + 1} fit; ${tail.size + 2} refuse without emitting false EOF")
  }}}

  test("the measured collector key order fits exactly at the retained-byte ceiling; a longer key at equal count is refused as a whole") { measured("collector census ceiling") { MongoFixture { fixture =>
    val mongo = fixture.store()
    start(fixture, mongo)
    // 2,048 locators, 224 BSON bytes apiece: keys, decoded tuple and sort scratch fit in 4 MiB.
    val total = 2048
    val reports = Vector.tabulate(total) { i =>
      val owner = f"fleet-${i / 80}%02d"
      owner -> update(f"$i%04d-${"x" * 195}", big)
    }
    val records = reports.map((owner, value) => report(owner, value))
    val charge = records.foldLeft(MongoTransferWorkQueue.CollectorOrderCost())(_.add(_))
    val (lastOwner, last) = reports.last
    val longer = last.copy(collectorId = last.collectorId + "x")
    val longerRecord = report(lastOwner, longer)
    val entries = reports.map((owner, value) => Collectors.insertionDocument(owner, value, instant))
    mongo.write { unit =>
      reports.map(_._1).distinct.foreach(owner => Users.insert(unit, StoredUser(owner, owner, true, false, "fixture")))
      Collectors.collection.in(unit).insertAll(entries)
    }
    val at = witness(mongo, fixture)
    val started = System.nanoTime()
    val first = page(mongo, at, Kind.Collector, bounds = beforeLimit)
    val elapsed = (System.nanoTime() - started) / 1e6
    assertEquals(first.records, records.take(1))
    assert(first.next.nonEmpty)
    println(f"WORK queue collector order ${reports.size} locators, ${charge.bytes} charged bytes, first page $elapsed%.1f ms")
    val sameCount = records.init.foldLeft(MongoTransferWorkQueue.CollectorOrderCost())(_.add(_))
    refused(Refusal.Limit, Kind.Collector)(sameCount.add(longerRecord))
    mongo.write { unit =>
      val rows = Collectors.collection.in(unit)
      assert(rows.delete(Collectors.id(lastOwner, last.collectorId)))
      rows.insert(Collectors.insertionDocument(lastOwner, longer, instant))
    }
    val over = witness(mongo, fixture)
    assertEquals(refused(Refusal.Limit, Kind.Collector)(page(mongo, over, Kind.Collector, bounds = beforeLimit)).range,
      Some(rangeOf(key(longerRecord))))
  }}}

  test("an oversized census of long locators refuses before sending the locator order") { measured("oversized long-locator census") { MongoFixture { fixture =>
    val mongo = fixture.store()
    start(fixture, mongo)
    val total = 2049
    val reports = Vector.tabulate(total) { i =>
      val owner = f"fleet-${i / 80}%02d"
      owner -> update(f"$i%04d-${"x" * 3980}", big)
    }
    val entries = reports.map((owner, value) => Collectors.insertionDocument(owner, value, instant))
    mongo.write { unit =>
      reports.map(_._1).distinct.foreach(owner => Users.insert(unit, StoredUser(owner, owner, true, false, "fixture")))
      Collectors.collection.in(unit).insertAll(entries)
    }
    val at = witness(mongo, fixture)
    val log = new StatementLog(fixture)
    val bean = java.lang.management.ManagementFactory.getThreadMXBean.asInstanceOf[com.sun.management.ThreadMXBean]
    var allocated = 0L
    try log.during {
      mongo.read { unit =>
        val thread = Thread.currentThread().threadId()
        val before = bean.getThreadAllocatedBytes(thread)
        val result = refused(Refusal.Limit, Kind.Collector)(MongoTransferWorkQueue.page(unit, at, Kind.Collector, None, beforeLimit))
        allocated = bean.getThreadAllocatedBytes(thread) - before
        val (owner, supplied) = reports.head
        assertEquals(result.range, Some(rangeOf(key(report(owner, supplied)))))
      }
    } finally log.close()
    val client = MongoClients.create(fixture.db.server.uri)
    try {
      val observed = client.getDatabase(fixture.db.name).getCollection("system.profile", classOf[BsonDocument])
        .find(Filters.eq("ns", s"${fixture.db.name}.ch_collectors")).iterator()
      val (bytes, returned) = try observed.asScala.foldLeft(0L -> 0L) { case ((bytes, returned), statement) =>
        (bytes + statement.getNumber("responseLength").longValue, returned + statement.getNumber("nreturned").longValue)
      } finally observed.close()
      val uncharged = entries.iterator.map(row => ContentRows.size(Doc("_id" -> row.get("_id")))).sum
      assertEquals(returned, total + 1L, "the survey and one refusal locator, not a second census")
      assert(bytes < 64L * 1024, s"refusal returned $bytes BSON bytes")
      println(s"WORK queue refused $total locators, $uncharged locator BSON bytes in the fixture; $bytes profile response bytes; $allocated cumulative on-thread allocation")
    } finally client.close()
  }}}

  private def explainStats(plan: BsonDocument): BsonDocument = Option(plan.getDocument("executionStats", null)).getOrElse {
    plan.getArray("stages").getValues.asScala.iterator.map(_.asDocument()).find(_.containsKey("$cursor")).get.getDocument("$cursor").getDocument("executionStats")
  }

  /** A batch of independent ingest products with ordered job ids. Content, revision, source and receipt all use
    * the normal native writers so the large prefix is a genuine archive, not detached index entries. */
  private def precedingJobs(mongo: MongoStore, count: Int): Unit = {
    def digest[A](codec: _root_.baboon.runtime.shared.BaboonJsonCodec[A], value: A): String =
      chronicle.Wire.hash(chronicle.Wire.canonical(chronicle.Wire.encode(codec, value)))
    def stored(collection: Collection, document: BsonDocument): Written = Written(collection, document, ContentRows.size(document))
    val limits = Limits.production.content
    val rows = (1 to count).iterator.flatMap { i =>
      val request = Fixtures.snapshot()
      SnapshotValidation.validate(request, config)
      val id = new UUID(1L, i.toLong)
      val jobId = new UUID(0L, i.toLong)
      val storedSource = StoredSource(id, "a", digest(SourceIdentity.codecJson, request.source), 1, false,
        request.source.producerSessionId, request.source.subagentId, None)
      val cut = Cut.revision(id, 1, None, SnapshotProjection(request), limits)
      val job = StoredJob(jobId, id, "a", 1, profile, chronicle.api.JobState.Queued, 0L, UUID.randomUUID(), 0, None, None,
        None, 0, None, 0L, 0L, Some(instant), Some(false), 0, 0L)
      val receipt = StoredReceipt(digest(IngestRequest.codecJson, request), IngestReceipt(request.requestId, id, 1, jobId))
      cut.content() ++ Iterator(stored(Sources.collection, Sources.document(storedSource)),
        stored(Revisions.collection, Revisions.document(cut.revision)),
        stored(Receipts.collection, Receipts.document(receipt)),
        stored(JobDocs.collection, JobDocs.insertionDocument(job)))
    }.toVector
    val naming = Set(Sources.collection, Revisions.collection, Receipts.collection, JobDocs.collection)
    val (names, content) = rows.partition(row => naming(row.collection))
    mongo.write { unit =>
      unit.admit(rows.size, Ingest.entries(rows))
      Ingest.insert(unit, content, limits)
      names.groupBy(_.collection).foreach((collection, docs) => collection.in(unit).insertAll(docs.map(_.document)))
    }
  }

  test("the real readback seeks and point probes have bounded executor work after growing a product prefix") { measured("execution plans") { MongoFixture { fixture =>
    val mongo = fixture.store()
    val storage = start(fixture, mongo)
    val (receipt, a) = ingest(storage, "a")
    val fixed = queued(receipt).copy(job = new UUID(Long.MinValue, 0L))
    carry(mongo, receipt, a, fixed)
    val (priorReceipt, priorSource) = ingest(storage, "a")
    val anchor = queued(priorReceipt).copy(job = new UUID(Long.MaxValue, -1L))
    carry(mongo, priorReceipt, priorSource, anchor)
    val supplied = update("sample", big)
    storage.collectors.update("a", supplied, instant)
    val base = witness(mongo, fixture)
    val prefix = page(mongo, base, Kind.Job, bounds = beforeLimit)
    assertEquals(prefix.records, Vector(anchor))
    assertEquals(page(mongo, base, Kind.Job, prefix.next), Page(Vector(fixed), None))
    val client = MongoClients.create(fixture.db.server.uri)
    try {
      val db = client.getDatabase(fixture.db.name)
      val jobs = db.getCollection("ch_jobs", classOf[BsonDocument])
      val collectors = db.getCollection("ch_collectors", classOf[BsonDocument])
      val locator = Collectors.id("a", supplied.collectorId)
      def see(expectedCollectors: Int): Vector[(Int, Int)] = {
        def stats(plan: BsonDocument): (Int, Int) = {
          val run = explainStats(plan)
          assert(!run.getDocument("executionStages").toJson.toUpperCase(java.util.Locale.ROOT).contains("\"SORT\""))
          assert(Option(plan.getArray("stages", null)).forall(_.getValues.asScala.forall(stage => !stage.asDocument().containsKey("$sort"))))
          (run.getNumber("totalKeysExamined").intValue, run.getNumber("totalDocsExamined").intValue)
        }
        val seek = stats(jobs.aggregate(MongoTransferWorkQueue.jobSeek(Some(anchor.job.toString)).asJava).explain(classOf[BsonDocument], ExplainVerbosity.EXECUTION_STATS))
        val survey = stats(collectors.aggregate(MongoTransferWorkQueue.collectorCensus(sizesOnly = true).asJava).explain(classOf[BsonDocument], ExplainVerbosity.EXECUTION_STATS))
        val census = stats(collectors.aggregate(MongoTransferWorkQueue.collectorCensus(sizesOnly = false).asJava).explain(classOf[BsonDocument], ExplainVerbosity.EXECUTION_STATS))
        val size = stats(collectors.aggregate(MongoTransferWorkQueue.sizeAt(locator).asJava).explain(classOf[BsonDocument], ExplainVerbosity.EXECUTION_STATS))
        val point = stats(collectors.find(Doc("_id" -> Doc.text(locator))).hint(Doc("_id" -> Doc.int(1)))
          .explain(classOf[BsonDocument], ExplainVerbosity.EXECUTION_STATS))
        assertEquals((survey, census), ((expectedCollectors, 0), (expectedCollectors, 0)))
        assertEquals((size._2, point._2), (1, 1))
        Vector(seek, survey, census, size, point)
      }
      val before = see(1)
      precedingJobs(mongo, 512)
      (1 to 64).foreach(i => assert(storage.collectors.update("a", update(s"prefix-$i", big), instant).accepted))
      val grownAt = witness(mongo, fixture)
      assertEquals(page(mongo, grownAt, Kind.Job, bounds = beforeLimit).records.map(key), Vector(Key(Kind.Job, Vector(Part.Id(new UUID(0L, 1L))))))
      assertEquals(page(mongo, grownAt, Kind.Job, prefix.next.map(_.copy(snapshot = grownAt.snapshot))), Page(Vector(fixed), None))
      val grown = see(65)
      println(s"WORK queue actual limits 513/2049: job seek, collector survey/census, size, lookup (keys/docs): before=$before grown=$grown")
      assertEquals(before.head, (1, 1))
      assertEquals(grown.head, before.head)
    } finally client.close()
  }}}
}
