package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.{IndexingStage, OwnerReindexOutcome, OwnerTarget, PostgresLifecycle, UnmatchedDecision, Wire}
import chronicle.api.{ContentView, JobState, OwnerReindexResult}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import com.mongodb.ExplainVerbosity
import com.mongodb.client.MongoClients
import io.circe.Json
import java.time.Instant
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.auth.IndexingService
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Doc, Stored, WriteUnit}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

final class MongoTransferWorkCohortsTest extends munit.FunSuite with MongoPublicationFixtures {
  override val munitTimeout: Duration = 5.minutes
  private val atTime = Instant.parse("2026-03-04T05:06:07.123456Z")
  private val digest = Digest.hash(utf8("witness fixture"))
  private val hash = Wire.hash("the frozen selection")
  private val one = Bounds(1, Bounds.Production.bytes)

  private def measured[A](name: String)(run: => A): A = {
    def load = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    val start = System.nanoTime()
    val before = load
    try run finally println(f"WORK cohorts: $name ${(System.nanoTime() - start) / 1e6}%.1f ms load $before -> $load")
  }
  private def witness(storage: MongoStorage, fixture: MongoFixture): ExportWitness.Target = {
    val target = TargetId(UUID.randomUUID(), fixture.db.name, Backend.MongoDB)
    val request = FreezeRequest(FreezeId(UUID.randomUUID()), target, Placement.Store)
    val frozen = Frozen(request, Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(), request.id.value, atTime,
      Placement.Store, digest, digest, digest, digest))
    ExportWitness.Target(Reservation(frozen, digest), NativeHead(target, storage.reading(_.head), digest.bytes))
  }
  private def view(storage: MongoStorage, at: ExportWitness.Target): MongoTransferWorkCohorts =
    new MongoTransferWorkCohorts(storage.reading(MongoTransferWorkCohorts.prepareOrder(_, at)))
  private def request(owner: String, id: UUID, heads: Long, created: Instant = atTime): Record.CohortRequest =
    Record.CohortRequest(owner, id, profile, hash, Value.SemanticJson(json(OwnerReindexResult(id, profile, heads, heads, 0L, 0L))), created)
  private def json(receipt: OwnerReindexResult): Json = Wire.encode(OwnerReindexResult.codecJson, receipt)
  private def semantic(record: Record.CohortRequest): Json = record.result match {
    case Value.SemanticJson(json) => json
    case _ => fail("expected an inline result")
  }
  private def prepare(record: Record.CohortRequest): MongoTransferWorkCohortsRows.Request =
    MongoTransferWorkCohorts.prepareRequest(record, semantic(record))
  private def refused(code: Refusal, kind: Kind, k: Option[Key] = None)(run: => Any): TransferFailure = {
    val fail = intercept[TransferFailure](run)
    assertEquals((fail.code, fail.kind), (code, Some(kind)))
    k.foreach(k => assertEquals(fail.range, Some(rangeOf(k))))
    fail
  }
  private def readback(storage: MongoStorage, fixture: MongoFixture, reader: MongoTransferWorkCohorts, at: ExportWitness.Target, kind: Kind,
    expected: Vector[Record]): Unit = {
    val sorted = expected.sortBy(key)(using keyOrder)
    var after = Option.empty[Cursor]
    val reopened = beside(fixture)
    sorted.zipWithIndex.foreach { (row, n) =>
      val next = (if (n == 0) storage else reopened).reading(reader.page(_, at, kind, after, one))
      assertEquals(next.records.map(encode), Vector(encode(row)))
      after = Some(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(row))))
      assertEquals(next.next, after.filter(_ => n + 1 < sorted.size))
    }
    assertEquals(reopened.reading(reader.page(_, at, kind, after, one)), Page(Vector.empty, None))
  }
  private def capturedTime(fixture: MongoFixture, owner: String, id: UUID): Instant = {
    val row = fixture.db.rows(Rebuilds.requests.name).find(_.getString("_id").getValue == Rebuilds.requestKey(owner, id)).get
    val us = row.getInt64("created").getValue
    Instant.ofEpochSecond(Math.floorDiv(us, 1000000L), Math.floorMod(us, 1000000L) * 1000L)
  }

  test("a rebuild can select and replace a flat publication with no recorded publishing run") { measured("flat pin") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    val id = UUID.randomUUID()
    val point = PublishedGeneration.Flat(id, claim.revision)
    val format = chronicle.api.PassageFormat.ContextAwareProblems.toString
    val old = StoredGeneration(id, made.session, claim.profile, format, None, Some(claim.runId), None, claim.revision,
      0, 0, None, None, retired = false, Some(Runs.root(id)))
    storage.writing { unit =>
      GenerationDocs.insert(unit, old, None)
      Sources.publish(unit, made.session, Some(point))
      Published.put(unit, Published.of(claim, old, 0, old.holds, Nil))
      val job = JobDocs.get(unit, claim.jobId).get
      JobDocs.put(unit, job.copy(state = JobState.Complete, until = None))
    }
    val withRun = storage.reindex.preview(claim.owner)
    val job = storage.reading(JobDocs.get(_, claim.jobId)).get
    import Json.{arr, fromBoolean as flag, fromInt as int, fromLong as long, fromString as text}
    val selection = Vector(
      arr(text("finite-current-rebuild-v1"), text(claim.owner), text(claim.profile), long(claim.targetEpoch), text(withRun.targetProfile)),
      arr(text(made.session.toString), int(made.revision), text(claim.revisionBinding.id.toString),
        arr(text(id.toString), text(claim.profile), int(made.revision), flag(false), text(claim.runId.toString))),
      arr(text(claim.jobId.toString), text(made.session.toString), int(made.revision), text(claim.profile), text(JobState.Complete.toString),
        text(claim.runId.toString), long(job.fence), int(job.attempts), Json.Null, Json.Null, Json.Null, int(job.completed), Json.Null))
    assertEquals(withRun.selectionHash, Wire.hash(selection.map(_.noSpaces).mkString))
    storage.writing { unit =>
      GenerationDocs.collection.in(unit).put(GenerationDocs.document(old.copy(publishingRun = None), None))
    }
    val reopened = beside(fixture)
    assertEquals(publishedOf(reopened, made.session), Some(point))
    val plan = reopened.reindex.preview(claim.owner)
    assertNotEquals(plan.selectionHash, withRun.selectionHash)
    val request = UUID.randomUUID()
    assertEquals(code(reopened.reindex(claim.owner, request, withRun.targetProfile, withRun.selectionHash, confirm = true)), "conflict")
    reopened.reindex(claim.owner, request, plan.targetProfile, plan.selectionHash, confirm = true)
    val rebuilding = claimed(reopened)
    assert(reopened.publishProblems(rebuilding, rootRows(rebuilding, Outline.root(made.session, pieces = 0, perPassage = 1, perWindow = 1, "flat"))))
    assertEquals(reopened.reading(GenerationDocs.get(_, id, None)).map(g => (g.formatLabel, g.retired)), Some((Some(format), true)))
    val after = witness(reopened, fixture)
    val now = viewOf(reopened, made.session).generationId.get
    readback(reopened, fixture, view(reopened, after), after, Kind.CohortMember,
      Vector(Record.CohortMember(claim.owner, request, made.session, claim.revision, Run(rebuilding.jobId, rebuilding.runId),
        rebuilding.targetEpoch, Some(id), Some(now), Some(now))))
  } } }

  test("the ordinary rebuild receipt has a scalar inverse but an independent receipt profile and counts collide") { measured("ordinary receipt") { MongoFixture { fixture =>
    val storage = started(fixture)
    source(storage)
    claimed(storage)
    val plan = storage.reindex.preview("a")
    val id = UUID.randomUUID()
    val result = storage.reindex("a", id, plan.targetProfile, plan.selectionHash, confirm = true)
    val native = Stored(Rebuilds.requests.name, fixture.db.rows(Rebuilds.requests.name).head)
    val inverse = OwnerReindexOutcome(id, native.text("profile"), native.long("heads"), native.long("heads"), 0L, native.long("invalidated"))
    assertEquals(inverse, result)
    val actual = OwnerReindexResult(id, result.targetProfile, result.heads, result.queued, result.alreadyCurrent, result.invalidatedClaims)
    def canonical(receipt: OwnerReindexResult) = canonicalJson(Wire.encode(OwnerReindexResult.codecJson, receipt))
    val other = actual.copy(targetProfile = "a historical receipt profile", queued = Long.MaxValue, alreadyCurrent = 2L)
    assertNotEquals(canonical(actual), canonical(other))
    assertEquals(storage.reindex("a", id, plan.targetProfile, plan.selectionHash, confirm = true), result)
    val at = witness(storage, fixture)
    readback(storage, fixture, view(storage, at), at, Kind.CohortRequest, Vector(Record.CohortRequest("a", id, plan.targetProfile,
      plan.selectionHash, Value.SemanticJson(json(actual)), capturedTime(fixture, "a", id))))
  } } }

  test("a product-written rebuild preserves the prior and completing publication IDs independently") { measured("exact completion") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val first = claimed(storage)
    val shape = Outline.root(made.session, pieces = 0, perPassage = 1, perWindow = 1, "cohort")
    assert(storage.publishProblems(first, rootRows(first, shape)))
    val previous = viewOf(storage, made.session).generationId.get
    val plan = storage.reindex.preview("a")
    val request = UUID.randomUUID()
    storage.reindex("a", request, plan.targetProfile, plan.selectionHash, confirm = true)
    val second = claimed(storage)
    assert(storage.publishProblems(second, rootRows(second, shape)))
    val completed = viewOf(storage, made.session).generationId.get
    assertNotEquals(previous, completed)
    val at = witness(storage, fixture)
    readback(storage, fixture, view(storage, at), at, Kind.CohortMember,
      Vector(Record.CohortMember("a", request, made.session, made.revision, Run(second.jobId, second.runId), second.targetEpoch,
        Some(previous), Some(completed), Some(completed))))
  } } }
  test("a newer revision retires but cannot complete the captured run, and the next ordinary switch cannot retire again") { measured("retirement without completion") { MongoFixture { fixture =>
    val (storage, gate) = gated(fixture)
    val made = source(storage)
    val shape = Outline.root(made.session, pieces = 1, perPassage = 1, perWindow = 1, "cut")
    def publish(claim: chronicle.Claim): UUID = {
      assert(storage.publishProblems(claim, rootRows(claim, shape)))
      viewOf(storage, made.session).generationId.get
    }
    val previous = publish(claimed(storage))
    val plan = storage.reindex.preview("a")
    val id = UUID.randomUUID()
    storage.reindex("a", id, plan.targetProfile, plan.selectionHash, true)
    val captured = claimed(storage)
    class PausedSwitch extends RuntimeException
    gate.before = name => if (name == Units.PublishSwitch) throw new PausedSwitch
    intercept[PausedSwitch](publish(captured))
    gate.before = _ => ()
    val stage = stagedOf(storage, captured).get.generation
    val newer = appended(storage, made, 5)
    storage.fail(captured, "cohort-fixture-abandoned", IndexingStage.Publication)
    val claim = claimed(storage)
    assertEquals(claim.revision, newer.revision)
    val retirement = publish(claim)
    assertEquals(stagedOf(storage, captured).map(_.generation), Some(stage))
    assert(storage.reading(GenerationDocs.get(_, stage, None)).exists(g => !g.retired && !g.published))
    assertEquals(code(storage.passages("a", made.session, 0, 10, Some(ContentView(made.revision, Some(previous))))), "indexed-view-retired")
    storage.retire(claim)
    assertEquals(storage.reading(unit => PieceDocs.collection.in(unit).count(Keys.under(Keys.id(previous)), None)), 0L)
    appended(storage, newer, 7)
    val later = claimed(storage)
    publish(later)
    storage.retire(later)
    assertEquals(storage.passages("a", made.session, 0, 10, Some(ContentView(newer.revision, Some(retirement)))).view.generationId, Some(retirement))
    val at = witness(storage, fixture)
    readback(storage, fixture, view(storage, at), at, Kind.CohortMember,
      Vector(Record.CohortMember("a", id, made.session, made.revision, Run(captured.jobId, captured.runId), claim.targetEpoch,
        Some(previous), None, Some(retirement))))
    assertEquals(storage.reindex.status("a", id).superseded, 1L)
  } } }

  test("an unchanged-epoch mass renewal records the original pointer and the later switch's identity") { measured("mass renewal") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val first = claimed(storage)
    val shape = Outline.root(made.session, pieces = 1, perPassage = 1, perWindow = 1, "renewal")
    assert(storage.publishProblems(first, rootRows(first, shape)))
    val previous = viewOf(storage, made.session).generationId.get
    storage.writing { unit =>
      val old = JobDocs.get(unit, first.jobId).get
      JobDocs.put(unit, old.copy(state = JobState.Failed, error = Some(UnmatchedDecision.code), failureStage = Some(IndexingStage.Annotation)))
    }
    val plan = storage.mutations.massRetryPlan("a")(_ => ())
    val id = UUID.randomUUID()
    val result = storage.mutations.mutate("a")(_.massRetry(id, plan.targetProfile, plan.selectionHash, confirm = true))
    assertEquals(result.counts.renewed, 1L)
    val renewed = claimed(storage)
    assertNotEquals(renewed.runId, first.runId)
    assertEquals(renewed.targetEpoch, first.targetEpoch)
    assert(storage.publishProblems(renewed, rootRows(renewed, shape)))
    val next = viewOf(storage, made.session).generationId.get
    val at = witness(storage, fixture)
    val reader = view(storage, at)
    readback(storage, fixture, reader, at, Kind.CohortRequest,
      Vector(Record.CohortRequest("a", id, plan.targetProfile, plan.selectionHash,
        Value.SemanticJson(json(OwnerReindexResult(id, plan.targetProfile, 1L, 1L, 0L, 0L))), capturedTime(fixture, "a", id))))
    readback(storage, fixture, reader, at, Kind.CohortMember,
      Vector(Record.CohortMember("a", id, made.session, made.revision, Run(renewed.jobId, renewed.runId), renewed.targetEpoch,
        Some(previous), Some(next), Some(next))))
  } } }

  test("owner-qualified history reads in wire order and replays its own receipt after the target and indexing move") { measured("admitted identities and replay") { MongoFixture { fixture =>
    val storage = started(fixture)
    val same = UUID.fromString("f0000000-0000-0000-0000-000000000001")
    val lower = UUID.fromString("10000000-0000-0000-0000-000000000002")
    val owners = Vector("a", "a&", "a/", "a%2F", "a", "a🦄")
    val special = OwnerReindexResult(same, "original application profile", 1L, Long.MaxValue, 2L, Long.MaxValue - 1L)
    val rows = owners.map(request(_, same, 2L)) :+ request("a", lower, 1L)
    val selected = rows.head.copy(result = Value.SemanticJson(json(special)))
    val requests = selected +: rows.tail
    val members = requests.zipWithIndex.flatMap { (row, n) =>
      val first: Record.CohortMember = Record.CohortMember(row.owner, row.request, same, 42, Run(new UUID(0L, n), same), 0L,
        Some(UUID.randomUUID()), Option.when(n == 2)(UUID.randomUUID()), Some(UUID.randomUUID()))
      if (n == 1) Vector(first, first.copy(session = lower, run = Run(new UUID(1L, 0L), same), previous = None, completed = Some(UUID.randomUUID()), retirement = None))
      else Vector(first)
    }
    val admitted = new MongoTransferWorkCohorts.Admission
    val parents = requests.map(row => (row.owner -> row.request) -> prepare(row)).toMap
    parents.values.foreach(admitted.add)
    val productMembers = members.map { row =>
      val parent = parents(row.owner -> row.request)
      val native = MongoTransferWorkCohorts.prepareMember(row, parent)
      admitted.add(native, parent)
      native
    }
    storage.writing { unit =>
      val user = Users.get(unit, "a").get
      owners.tail.zipWithIndex.foreach { (owner, n) =>
        Users.insert(unit, user.copy(id = owner, login = s"cohort-fixture-$n"))
        Targets.insert(unit, owner, OwnerTarget(profile, 0L))
      }
      parents.values.foreach(row => Rebuilds.insertingRequest(row).write(unit))
      productMembers.foreach(row => Rebuilds.insertingMember(row).write(unit))
      Targets.put(unit, "a", OwnerTarget("latest selection profile", 4L))
      val preferences = MongoAccounts.preferenceDocuments(IndexingService.Chronicle, config.indexingPolicy)
      unit.in(preferences.collection).put(Doc("_id" -> Doc.text(preferences.prefix + preferences.key("a")), "choice" -> Doc.flag(false),
        "override" -> Doc.optional(Option.empty[Boolean])(Doc.flag), "epoch" -> Doc.long(1L)))
    }
    assertEquals(storage.reading(Sources.get(_, same)), None)
    assertEquals(storage.reading(JobDocs.get(_, members.head.run.job)), None)
    val saved = storage.reading(_.head)
    assertEquals(storage.reindex("a", same, special.targetProfile, hash, true),
      OwnerReindexOutcome(same, special.targetProfile, special.heads, special.queued, special.alreadyCurrent, special.invalidatedClaims))
    assertEquals(storage.reading(_.head), saved)
    assertEquals((code(storage.reindex("a", same, profile, hash, true)), code(storage.reindex("a", same, special.targetProfile, Wire.hash("other"), true))),
      ("conflict", "conflict"))
    assertEquals(storage.reindex.status("a", same).targetProfile, profile)
    assertEquals(storage.reindex.status("a", same).superseded, 1L)
    val completed = storage.reindex.status("a/", same)
    assertEquals((completed.total, completed.complete, completed.superseded, completed.failed, completed.pending, storage.reindex.completed("a/")),
      (1L, 1L, 0L, 0L, 0L, true))
    storage.writing(Users.enable(_, "a", enabled = false))
    assertEquals(code(storage.reindex("a", same, special.targetProfile, hash, true)), "unauthorized")
    val at = witness(storage, fixture)
    val reader = view(storage, at)
    readback(storage, fixture, reader, at, Kind.CohortRequest, requests)
    readback(storage, fixture, reader, at, Kind.CohortMember, members)
    val tail = Some(Cursor(Kind.CohortRequest, at.snapshot, CursorPosition.Keyset(key(requests.maxBy(key)(using keyOrder)))))
    assertEquals(storage.reading(reader.page(_, at, Kind.CohortRequest, tail, one)), Page(Vector.empty, None))
    refused(Refusal.TargetChanged, Kind.CohortRequest)(storage.reading(reader.page(_, at.copy(head = at.head.copy(token = utf8("wrong"))), Kind.CohortRequest, tail, one)))
    var current = storage.reading(reader.checkProducts(_, at, None, one))
    var steps = 1
    while (current.nonEmpty && steps < requests.size + members.size) {
      current = storage.reading(reader.checkProducts(_, at, current, one)); steps += 1
    }
    assertEquals(current, None)
  } } }

  test("purge reopens with fixed totals and original receipts while a neighbouring member survives") { measured("purge and reopen") { MongoFixture { fixture =>
    class PausedPurge extends RuntimeException
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
      def left(name: String): Unit = if (name == "deletePurged") throw new PausedPurge
      def part(part: StagedPart): Unit = ()
    }
    val storage = started(fixture, seam = seam)
    val a = source(storage)
    val b = source(storage)
    val plan = storage.reindex.preview("a")
    val id = UUID.randomUUID()
    val outcome = storage.reindex("a", id, plan.targetProfile, plan.selectionHash, true)
    val jobs = storage.reading(JobDocs.read(_, JobDocs.owned(Seq("a"))))
    val claim = claimed(storage)
    assert(storage.publishProblems(claim, rootRows(claim, Outline.root(claim.sessionId, 1, 1, 1, "purge"))))
    val other = if (a.session == claim.sessionId) b else a
    val job = jobs.find(_.source == other.session).get
    assert(storage.mutations.mutate("a")(_.purge(claim.sessionId)))
    assertEquals(code(storage.passages("a", claim.sessionId, 0, 10, None)), "not-found")
    intercept[PausedPurge](storage.maintenance.deletePurged.unsafeRunSync())
    val reopened = beside(fixture)
    val beforeDrain = reopened.reindex.status("a", id)
    reopened.maintenance.deletePurged.unsafeRunSync()
    assertEquals(reopened.reindex("a", id, plan.targetProfile, plan.selectionHash, true), outcome)
    val status = reopened.reindex.status("a", id)
    assertEquals(status, beforeDrain)
    assertEquals((status.total, status.complete, status.pending, status.superseded), (2L, 1L, 1L, 0L))
    val at = witness(reopened, fixture)
    readback(reopened, fixture, view(reopened, at), at, Kind.CohortMember,
      Vector(Record.CohortMember("a", id, other.session, other.revision, Run(job.id, job.run), claim.targetEpoch, None, None, None)))
  } } }
  private def admittedMember(parent: Record.CohortRequest, session: UUID = UUID.randomUUID(), run: Run = Run(UUID.randomUUID(), UUID.randomUUID())): Record.CohortMember =
    Record.CohortMember(parent.owner, parent.request, session, 1, run, 0L, None, None, None)

  test("the receipt codec refuses non-invertible values and sizes actual BSON and framed bytes before reading") { measured("whole receipt ceiling") { MongoFixture { fixture =>
    val storage = started(fixture)
    val row = request("a", UUID.randomUUID(), 1L)
    val k = key(row)
    def supplied(receipt: Json): Record.CohortRequest = row.copy(result = Value.SemanticJson(receipt))
    val lossy = semantic(row).mapObject(_.add("extra", Json.fromInt(1)))
    assertEquals(Wire.decode(OwnerReindexResult.codecJson, lossy), Wire.decode(OwnerReindexResult.codecJson, semantic(row)))
    refused(Refusal.UnrepresentableStaging, row.kind, Some(k))(prepare(supplied(lossy)))
    val mismatched = json(OwnerReindexResult(UUID.randomUUID(), profile, 1L, 1L, 0L, 0L))
    refused(Refusal.InvalidRecord, row.kind, Some(k))(prepare(supplied(mismatched)))
    refused(Refusal.InvalidRecord, row.kind, Some(k))(prepare(row.copy(createdAt = row.createdAt.plusNanos(1))))
    val blocked = row.copy(result = Value.Blocked(ValueForm.SemanticJson, ValueRef(BlockBytes + 1L, digest)))
    refused(Refusal.Limit, row.kind, Some(k))(MongoTransferWorkCohorts.prepareRequest(blocked, Json.Null))
    def wide(length: Int): Record.CohortRequest = supplied(json(OwnerReindexResult(row.request, "x" * length, 1L, 1L, 0L, 0L)))
    val max = MongoTransferWorkCohortsCodec.ReceiptBytes - canonicalJson(semantic(wide(0))).size
    val fit = wide(max)
    refused(Refusal.Limit, row.kind, Some(k))(prepare(wide(max + 1)))
    val plan = Rebuilds.insertingRequest(prepare(fit))
    storage.writing(plan.write)
    val at = witness(storage, fixture)
    val reader = view(storage, at)
    val exactFrame = encode(fit).size.toLong
    val (seen, allocated) = storage.reading { unit =>
      val measure = java.lang.management.ManagementFactory.getThreadMXBean.asInstanceOf[com.sun.management.ThreadMXBean]
      val before = measure.getCurrentThreadAllocatedBytes()
      val seen = reader.measuredPage(unit, at, row.kind, None, Bounds(1, exactFrame))
      seen -> (measure.getCurrentThreadAllocatedBytes() - before)
    }
    assertEquals(seen.page.records.map(encode), Vector(encode(fit)))
    assertEquals((seen.fetchedBson, seen.examinedBson), (plan.bsonBytes, plan.bsonBytes))
    val actual = new org.bson.RawBsonDocument(fixture.db.rows(Rebuilds.requests.name).head, new org.bson.codecs.BsonDocumentCodec())
    assertEquals(plan.bsonBytes, actual.getByteBuffer.remaining().toLong)
    assert(allocated <= seen.allocationCharge)
    refused(Refusal.Limit, row.kind, Some(k))(storage.reading(reader.page(_, at, row.kind, None, Bounds(1, exactFrame - 1L))))
    println(s"WORK cohorts receipt: ${canonicalJson(semantic(fit)).size} canonical, ${plan.bsonBytes} BSON, $exactFrame frame, $allocated allocated / ${seen.allocationCharge} charged")
  } } }

  test("both censuses reject malformed keys, orphans and owner substitutions independently of status or row counts") { measured("reverse coverage") { MongoFixture { fixture =>
    val storage = started(fixture)
    val row = request("a", UUID.randomUUID(), 1L)
    val other = request("b", row.request, 1L)
    val parent = prepare(row)
    val rival = prepare(other)
    val membership = admittedMember(row)
    val native = MongoTransferWorkCohorts.prepareMember(membership, parent)
    val alias = admittedMember(other, run = membership.run)
    val guard = new MongoTransferWorkCohorts.Admission
    guard.add(parent)
    guard.add(rival)
    guard.add(native, parent)
    refused(Refusal.Duplicate, Kind.CohortMember, Some(key(alias)))(guard.add(MongoTransferWorkCohorts.prepareMember(alias, rival), rival))
    refused(Refusal.MissingLink, Kind.CohortMember, Some(key(alias)))(MongoTransferWorkCohorts.prepareMember(alias, parent))
    val empty = witness(storage, fixture)
    val emptyFirst = view(storage, empty)
    val step = storage.reading(emptyFirst.checkProducts(_, empty, None, one))
    assert(step.nonEmpty)
    assertEquals(storage.reading(emptyFirst.checkProducts(_, empty, step, one)), None)
    storage.writing(Rebuilds.insertingMember(native).write)
    val orphan = witness(storage, fixture)
    refused(Refusal.MissingLink, Kind.CohortMember, Some(key(membership)))(view(storage, orphan))
    storage.writing { unit =>
      Rebuilds.insertingRequest(parent).write(unit)
      Rebuilds.insertingRequest(rival).write(unit)
    }
    val at = witness(storage, fixture)
    val reader = view(storage, at)
    val original = storage.reading(reader.page(_, at, Kind.CohortMember, None, one)).records.head
    val intact = fixture.db.rows(Rebuilds.members.name).head
    val wrong = intact.clone().append("requestKey", Doc.text(rival.id))
    storage.writing(Rebuilds.members.in(_).put(wrong))
    val corrupted = witness(storage, fixture)
    val brokenView = view(storage, corrupted)
    refused(Refusal.InvalidRecord, Kind.CohortMember, Some(key(membership)))(
      storage.reading(brokenView.page(_, corrupted, Kind.CohortMember, None, one)))
    val sameCount = membership.copy(previous = Some(UUID.randomUUID()))
    storage.writing { unit =>
      assert(Rebuilds.members.in(unit).delete(native.id))
      Rebuilds.insertingMember(MongoTransferWorkCohorts.prepareMember(sameCount, parent)).write(unit)
    }
    val substituted = witness(storage, fixture)
    val changed = view(storage, substituted)
    val observed = storage.reading(changed.page(_, substituted, Kind.CohortMember, None, one)).records.head
    def sealedRows(r: Record): SealedManifest = Manifest.seal(at.header, Kind.values.toVector.map { k =>
      val acc = new KindAccumulator(k)
      if (k == r.kind) acc.add(r)
      acc.finish()
    })
    val wanted = sealedRows(original)
    val actual = sealedRows(observed)
    assertEquals(wanted.kinds.map(_.count), actual.kinds.map(_.count))
    refused(Refusal.ManifestMismatch, Kind.CohortMember, Some(key(membership)))(wanted.requireSame(actual))
    val missingEvidence = intact.clone()
    missingEvidence.remove("previousGeneration")
    storage.writing(Rebuilds.members.in(_).put(missingEvidence))
    assertEquals(storage.reindex.status("a", row.request).superseded, 1L)
    val legacy = witness(storage, fixture)
    val legacyView = view(storage, legacy)
    refused(Refusal.UnrepresentableStaging, Kind.CohortMember, Some(key(membership)))(
      storage.reading(legacyView.page(_, legacy, Kind.CohortMember, None, one)))
    val malformed = intact.clone().append("_id", Doc.long(0L))
    storage.writing(Rebuilds.members.in(_).insert(malformed.append("run", Doc.text(UUID.randomUUID().toString))))
    refused(Refusal.InvalidRecord, Kind.CohortMember)(view(storage, witness(storage, fixture)))
  } } }

  private def durationMs(start: Long): Long = (System.nanoTime() - start) / 1000000L
  private def explainStats(plan: BsonDocument): (Int, Int) = {
    val stats = Option(plan.getDocument("executionStats", null)).getOrElse {
      plan.getArray("stages").getValues.asScala.iterator.map(_.asDocument()).find(_.containsKey("$cursor")).get.getDocument("$cursor").getDocument("executionStats")
    }
    assert(!stats.getDocument("executionStages").toJson.toUpperCase(java.util.Locale.ROOT).contains("\"SORT\""))
    (stats.getNumber("totalKeysExamined").intValue, stats.getNumber("totalDocsExamined").intValue)
  }
  private def explain(fixture: MongoFixture, collection: Collection, locator: String, candidates: Int): Unit = {
    val client = MongoClients.create(fixture.db.server.uri)
    try {
      val rows = client.getDatabase(fixture.db.name).getCollection(collection.name, classOf[BsonDocument])
      def aggregate(stages: Vector[org.bson.conversions.Bson]): (Int, Int) =
        explainStats(rows.aggregate(stages.asJava).explain(classOf[BsonDocument], ExplainVerbosity.EXECUTION_STATS))
      val survey = aggregate(MongoTransferWorkCohorts.census(sizesOnly = true))
      val census = aggregate(MongoTransferWorkCohorts.census(sizesOnly = false))
      val sizing = aggregate(MongoTransferWorkCohorts.sizing(locator))
      val query = MongoTransferWorkCohorts.pointRead(locator)
      val point = explainStats(rows.find(query.filter).hint(Doc("_id" -> Doc.int(1))).explain(classOf[BsonDocument], ExplainVerbosity.EXECUTION_STATS))
      assertEquals((survey, census, sizing._2, point._2), ((candidates, 0), (candidates, 0), 1, 1))
      println(s"WORK cohorts ${collection.name} EXPLAIN (keys/docs): sizes=$survey locators=$census sizing=$sizing lookup=$point")
    } finally client.close()
  }

  test("production-shaped and maximum request groups are bounded by the actual census and late and EOF reads") { measured("request groups and plans") { MongoFixture { fixture =>
    val storage = started(fixture)
    val limit = MongoTransferWorkCohortsCodec.LocatorRows
    val row = request("a", new UUID(0L, 1L), limit + 1L)
    val neighbour = request("a", new UUID(0L, 2L), 0L)
    val parent = prepare(row)
    val other = prepare(neighbour)
    val guard = new MongoTransferWorkCohorts.Admission
    guard.add(parent)
    guard.add(other)
    def member(n: Int): Record.CohortMember = admittedMember(row, new UUID(0L, n), Run(new UUID(1L, n), new UUID(2L, n)))
    def insert(from: Int, through: Int): Long = {
      val start = System.nanoTime()
      val plans = (from to through).map { n =>
        val native = MongoTransferWorkCohorts.prepareMember(member(n), parent)
        guard.add(native, parent)
        Rebuilds.insertingMember(native)
      }
      println(s"WORK cohorts preflight ${plans.size} members: ${durationMs(start)} ms; BSON=${plans.iterator.map(_.bsonBytes).sum}; index entries=${plans.iterator.map(_.indexEntries).sum}")
      plans.grouped(512).foreach(batch => storage.writing(unit => batch.foreach(_.write(unit))))
      plans.iterator.map(_.bsonBytes).sum
    }
    storage.writing { unit =>
      Rebuilds.insertingRequest(parent).write(unit)
      Rebuilds.insertingRequest(other).write(unit)
    }
    def seek(n: Int): Unit = {
      val at = witness(storage, fixture)
      val start = System.nanoTime()
      val order = storage.reading(MongoTransferWorkCohorts.prepareOrder(_, at))
      val elapsed = durationMs(start)
      val reader = new MongoTransferWorkCohorts(order)
      val reopened = beside(fixture)
      val statusStart = System.nanoTime()
      val status = reopened.reindex.status("a", row.request)
      val statusMs = durationMs(statusStart)
      assertEquals(status.superseded, n.toLong)
      val tail = Cursor(Kind.CohortMember, at.snapshot, CursorPosition.Keyset(key(member(n - 1))))
      val seen = reopened.reading(reader.measuredPage(_, at, Kind.CohortMember, Some(tail), one))
      assertEquals(seen.page.records.map(encode), Vector(encode(member(n))))
      assertEquals(seen.candidates, 2)
      val end = reopened.reading(reader.measuredPage(_, at, Kind.CohortMember, Some(tail.copy(position = CursorPosition.Keyset(key(member(n))))), one))
      assertEquals((end.page.records, end.candidates, end.fetchedBson), (Vector.empty[Record], 0, 0L))
      println(s"WORK cohorts $n members: directory ${order.charge} charged bytes, $elapsed ms; product status $statusMs ms; late ${seen.fetchedBson} BSON / ${seen.allocationCharge} decode charge / ${seen.framed} frame bytes; EOF probes=${end.candidates}")
      explain(fixture, Rebuilds.members, MongoTransferWorkCohorts.prepareMember(member(n), parent).id, n)
      explain(fixture, Rebuilds.requests, parent.id, 2)
    }
    val prod = insert(1, 1234)
    seek(1234)
    val rest = insert(1235, limit)
    seek(limit)
    println(s"WORK cohorts request group $limit rows: ${prod + rest} product BSON bytes; requests ${Rebuilds.insertingRequest(parent).bsonBytes}/${Rebuilds.insertingRequest(other).bsonBytes} bytes")
    val over = member(limit + 1)
    val native = MongoTransferWorkCohorts.prepareMember(over, parent)
    refused(Refusal.Limit, Kind.CohortMember, Some(key(over)))(guard.add(native, parent))
    // An outside write at a new head cannot turn over-limit product state into an empty tail.
    storage.writing(Rebuilds.insertingMember(native).write)
    refused(Refusal.Limit, Kind.CohortMember, Some(key(over)))(view(storage, witness(storage, fixture)))
  } } }

  test("source and epoch group ceiling is measured across request boundaries") { measured("source epoch group") { MongoFixture { fixture =>
    val storage = started(fixture)
    val guard = new MongoTransferWorkCohorts.Admission
    val made = source(storage)
    val limit = MongoTransferWorkCohortsCodec.LocatorRows
    def rows(n: Int) = {
      val r = request("a", new UUID(1L, n), 1L)
      val m = admittedMember(r, made.session, Run(new UUID(2L, n), new UUID(3L, n))).copy(retirement = Some(new UUID(4L, n)))
      val parent = prepare(r)
      (parent, MongoTransferWorkCohorts.prepareMember(m, parent), m)
    }
    val start = System.nanoTime()
    val admissions = (1 to limit).map { n =>
      val (request, member, _) = rows(n)
      guard.add(request)
      guard.add(member, request)
      Rebuilds.insertingRequest(request) -> Rebuilds.insertingMember(member)
    }
    val before = durationMs(start)
    admissions.grouped(512).foreach { batch => storage.writing { unit =>
      batch.foreach((request, member) => { request.write(unit); member.write(unit) })
    } }
    val at = witness(storage, fixture)
    val censusStart = System.nanoTime()
    val order = storage.reading(MongoTransferWorkCohorts.prepareOrder(_, at))
    val elapsed = durationMs(censusStart)
    val reader = new MongoTransferWorkCohorts(order)
    val last = rows(limit)._3
    val beforeLast = Cursor(last.kind, at.snapshot, CursorPosition.Keyset(key(rows(limit - 1)._3)))
    assertEquals(storage.reading(reader.page(_, at, last.kind, Some(beforeLast), one)).records.map(encode), Vector(encode(last)))
    val (extraRequest, _, _) = rows(limit + 1)
    // The global request limit is also reached (every member has its own request).
    refused(Refusal.Limit, Kind.CohortRequest)(guard.add(extraRequest))
    val claim = claimed(storage)
    val groupStart = System.nanoTime()
    assertEquals(storage.reading(Rebuilds.retirement(_, claim)), Rebuilds.Retirement(0L, 0L))
    println(s"WORK cohorts source/epoch group $limit: preflight $before ms, census $elapsed ms, product retirement check ${durationMs(groupStart)} ms, ${order.charge} charged bytes; ${admissions.iterator.map((r, m) => r.bsonBytes + m.bsonBytes).sum} product BSON")
  } } }
  test("the actual request and member BSON ceilings permit exact-fit product rows and refuse one byte over") { measured("whole BSON ceilings") { MongoFixture { fixture =>
    val storage = started(fixture)
    val row = request("a", UUID.randomUUID(), 1L)
    // The status projection is independent of the original receipt profile. Vary only the projection's byte length.
    val narrow: Record.CohortRequest = row.copy(targetProfile = "x")
    val requestBytes = MongoTransferWorkCohortsCodec.RequestBytes
    val fixed = Rebuilds.insertingRequest(prepare(narrow)).bsonBytes.toInt - 1
    def wideRequest(n: Int): Record.CohortRequest = narrow.copy(targetProfile = "x" * n)
    val requests = wideRequest(requestBytes - fixed)
    val requestPlan = Rebuilds.insertingRequest(prepare(requests))
    refused(Refusal.Limit, Kind.CohortRequest, Some(key(row)))(prepare(wideRequest(requestBytes - fixed + 1)))

    val memberRequest: Record.CohortRequest = narrow.copy(owner = "b", request = UUID.randomUUID())
    val portable: Record.CohortRequest = memberRequest.copy(result = request("b", memberRequest.request, 1L).result)
    val member = admittedMember(portable)
    def forMember(n: Int): Record.CohortRequest = portable.copy(targetProfile = "x" * n)
    def nativeMember(n: Int) = MongoTransferWorkCohorts.prepareMember(member, prepare(forMember(n)))
    val memberFixed = Rebuilds.insertingMember(nativeMember(1)).bsonBytes.toInt - 1
    val max = MongoTransferWorkCohortsCodec.MemberBytes - memberFixed
    val child = Rebuilds.insertingMember(nativeMember(max))
    refused(Refusal.Limit, Kind.CohortMember, Some(key(member)))(nativeMember(max + 1))
    storage.writing { unit =>
      requestPlan.write(unit)
      Rebuilds.insertingRequest(prepare(forMember(max))).write(unit)
      child.write(unit)
    }
    val at = witness(storage, fixture)
    val reader = view(storage, at)
    readback(storage, fixture, reader, at, Kind.CohortRequest, Vector(requests, forMember(max)))
    readback(storage, fixture, reader, at, Kind.CohortMember, Vector(member))
    val escaped = "/" * 1600 // The embedded request key escapes each slash a second time.
    val initial = request(escaped, UUID.randomUUID(), 1L)
    val carried = admittedMember(initial)
    def locatorBytes(r: Record.CohortMember): Long =
      ContentRows.size(Doc("_id" -> Doc.text(Rebuilds.memberKey(Rebuilds.requestKey(r.owner, r.request), r.session))))
    val fill = MongoTransferWorkCohortsCodec.LocatorBytes - locatorBytes(carried)
    def located(width: Long): (Record.CohortRequest, Record.CohortMember) = {
      val owner = escaped + "x" * width.toInt
      (initial.copy(owner = owner), carried.copy(owner = owner))
    }
    val (locator, exactMember) = located(fill)
    val (overLocator, overMember) = located(fill + 1L)
    val bound = prepare(locator)
    refused(Refusal.Limit, Kind.CohortMember, Some(key(overMember)))(MongoTransferWorkCohorts.prepareMember(overMember, prepare(overLocator)))
    storage.writing { unit =>
      val account = Users.get(unit, "a").get
      Users.insert(unit, account.copy(id = locator.owner, login = "cohort-long-escaped-id"))
      Rebuilds.insertingRequest(bound).write(unit)
      Rebuilds.insertingMember(MongoTransferWorkCohorts.prepareMember(exactMember, bound)).write(unit)
    }
    val longer = witness(storage, fixture)
    readback(storage, fixture, view(storage, longer), longer, Kind.CohortMember, Vector(exactMember, member))
    println(s"WORK cohorts actual BSON ceilings: ${requestPlan.bsonBytes} request / ${child.bsonBytes} member / ${locatorBytes(exactMember)} locator")
  } } }

  test("an oversized native locator names its owner range without loading the key") { MongoFixture { fixture =>
    val storage = started(fixture)
    val seed = request("a", UUID.randomUUID(), 1L)
    val longOwner = "a" * 8141
    val portableRequest: Record.CohortRequest = seed.copy(owner = longOwner)
    val nativeRequest = prepare(seed).copy(owner = longOwner)
    storage.writing(Rebuilds.insertingRequest(nativeRequest).write)
    val requestRefusal = refused(Refusal.Limit, Kind.CohortRequest)(view(storage, witness(storage, fixture)))

    // A slash as the first owner scalar is escaped twice in the member locator. Its parent fits.
    val memberOwner = "/" * 1600 + "x" * 102
    val parent: Record.CohortRequest = seed.copy(owner = memberOwner)
    val portableMember = admittedMember(parent)
    val binding = prepare(parent)
    val nativeMember = MongoTransferWorkCohortsRows.Member(memberOwner, parent.request, portableMember.session, portableMember.revision,
      portableMember.run.job, portableMember.run.run, portableMember.targetEpoch, binding.profile,
      MongoTransferWorkCohortsRows.PublicationId.Recorded(None), MongoTransferWorkCohortsRows.PublicationId.Recorded(None),
      MongoTransferWorkCohortsRows.PublicationId.Recorded(None))
    storage.writing { unit =>
      assert(Rebuilds.requests.in(unit).delete(nativeRequest.id))
      Rebuilds.insertingRequest(binding).write(unit)
      Rebuilds.insertingMember(nativeMember).write(unit)
    }
    val memberRefusal = refused(Refusal.Limit, Kind.CohortMember)(view(storage, witness(storage, fixture)))
    assertEquals((requestRefusal.range, memberRefusal.range), (Some(rangeOf(key(portableRequest))), Some(rangeOf(key(portableMember)))))
  } }

  test("a wide key census charges the retained order first and refuses the complete excess population") { measured("order byte ceiling") { MongoFixture { fixture =>
    val storage = started(fixture)
    val limit = MongoTransferWorkCohortsCodec.OrderBytes
    val total = 512
    val each = (limit / total - 256L) / 8L
    val id = UUID.randomUUID()
    def owner(width: Int): String = "x" * width
    val base = request(owner(1), id, total + 1L)
    val probe = admittedMember(base)
    def idBytes(m: Record.CohortMember): Long = ContentRows.size(Doc("_id" -> Doc.text(Rebuilds.memberKey(Rebuilds.requestKey(m.owner, m.request), m.session))))
    val row: Record.CohortRequest = base.copy(owner = owner((each - idBytes(probe) + 1L).toInt))
    val parent = prepare(row)
    val guard = new MongoTransferWorkCohorts.Admission
    guard.add(parent)
    def member(n: Int): Record.CohortMember = admittedMember(row, new UUID(0L, n), Run(new UUID(1L, n), new UUID(2L, n)))
    val plans = (1 to total).map { n =>
      val next = MongoTransferWorkCohorts.prepareMember(member(n), parent)
      guard.add(next, parent)
      Rebuilds.insertingMember(next)
    }
    storage.writing { unit =>
      val account = Users.get(unit, "a").get
      Users.insert(unit, account.copy(id = row.owner, login = "cohort-wide-keys"))
      Rebuilds.insertingRequest(parent).write(unit)
      plans.foreach(_.write(unit))
    }
    val at = witness(storage, fixture)
    val reader = view(storage, at)
    val tail = Cursor(Kind.CohortMember, at.snapshot, CursorPosition.Keyset(key(member(total - 1))))
    assertEquals(storage.reading(reader.page(_, at, Kind.CohortMember, Some(tail), one)).records.map(encode), Vector(encode(member(total))))
    val extra = member(total + 1)
    val next = MongoTransferWorkCohorts.prepareMember(extra, parent)
    refused(Refusal.Limit, extra.kind, Some(key(extra)))(guard.add(next, parent))
    storage.writing(Rebuilds.insertingMember(next).write)
    refused(Refusal.Limit, extra.kind, Some(key(extra)))(view(storage, witness(storage, fixture)))
    println(s"WORK cohorts wide order: $total keys at $each BSON locator bytes; ${plans.iterator.map(_.bsonBytes).sum} product BSON")
  } } }
}
