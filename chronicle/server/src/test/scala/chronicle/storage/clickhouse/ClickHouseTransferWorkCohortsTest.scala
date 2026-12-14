package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import chronicle.{ArchiveDeclaration, Fixtures, IndexProfileCatalog, Wire}
import chronicle.api.{OwnerReindexResult, Result}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{Engines, RuntimeInventory as Physical}

final class ClickHouseTransferWorkCohortsTest extends ClickHouseTransferFixture {
  // Completed measurements of the suite's largest case ("the default entrance imports and independently rereads a
  // bounded product census, including late pages"), seconds: 262.64 and 299.578 in the unit's own runs; it timed
  // out at the inherited 5 minutes in the six-group ClickHouse lane at a host load of 60 to 90, and took 326.481
  // with this bound at a load of 82 to 72. About three times the largest completed time: 15 minutes (owner
  // decisions Q600 and Q604; set by the coordinator, not by the unit).
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(15, java.util.concurrent.TimeUnit.MINUTES)
  import ClickHouseTransferWorkCohorts.*
  private val base = profile.preferred
  private val owner = "owner"
  private val one = Bounds(1, batches.bytes)
  private val at = Instant.parse("2026-03-01T04:05:06.128101Z")
  private val registry = Vector(Record.Space(base.embedding.id, base.embedding.dimensions, Value.SemanticJson(base.embedding.json)),
    Record.Profile(base.profile, base.embedding.id, base.policy.toString, Value.SemanticJson(base.descriptor))) ++
    deployment.users.toVector.map(u => Record.OwnerTarget(u.id, base.profile, 7L))
  private def open(f: ClickHouseFixture, b: Bounds): Resource[IO, StoreImport] =
    ClickHouseTransferSliceOpen.resource(Engines.config(f.db, Engines.Units), deployment, Placement.Store, digest, digest, digest, b)
  private def native(f: ClickHouseFixture) = new Physical(f.db.direct, f.db.name, Engines.Units)
  private def targetId(f: ClickHouseFixture) = TargetId(native(f).identity(), f.db.name, Backend.ClickHouse)
  private def q(who: String, request: UUID, n: Long): Record.CohortRequest = Record.CohortRequest(who, request, base.profile, Wire.hash(request.toString),
    Value.SemanticJson(Wire.encode(OwnerReindexResult.codecJson, OwnerReindexResult(request, base.profile, n, n, 0L, if (n > 0) 1L else 0L))), at)
  private def member(q: Record.CohortRequest, session: UUID): Record.CohortMember =
    Record.CohortMember(q.owner, q.request, session, 1, Run(UUID.randomUUID(), UUID.randomUUID()), 7L, None, None, Some(UUID.randomUUID()))
  private def bad(f: ClickHouseFixture, work: Vector[Record], code: Refusal, k: Key): Unit = {
    val source = new FrozenMemory(targetId(f), authority ++ registry ++ work, one)
    run(open(f, one).use(t => IO.blocking {
      val before = run(t.standing())
      val e = refused(code, Some(k.kind))(source.admit(t))
      assertEquals(e.range, Some(rangeOf(k)))
      assertEquals(run(t.standing()), before)
    }))
  }

  test("the default entrance imports and independently rereads a bounded product census, including late pages") { ClickHouseFixture { f =>
    val shared = UUID.randomUUID()
    val counts = Vector.fill(3)(RequestMembers) ++ Vector(4) ++ Vector.fill(OwnerRequests - 4)(1)
    val qs = counts.zipWithIndex.map((n, i) => q(owner, new UUID(0L, i.toLong), n.toLong))
    val ms = qs.zip(counts).flatMap { (r, n) =>
      member(r, shared) +: Vector.fill(n - 1)(member(r, UUID.randomUUID()))
    }
    val source = new FrozenMemory(targetId(f), authority ++ registry ++ qs ++ ms)
    def seconds(since: Long): Double = (System.nanoTime() - since) / 1e9
    def footprint: Long = f.db.rows("SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE active AND database = currentDatabase()").head.whole("bytes")
    val r = source.reservation
    val staged = run(open(f, batches).use { t => IO.blocking {
      val start = System.nanoTime()
      run(t.reserve(source.admit(t)))
      val admitted = seconds(start)
      val copyStart = System.nanoTime()
      val link = copyTo(t, source, !_.phase.isInstanceOf[Phase.Copy])
      println(f"cohorts: ${qs.size}%d requests, ${ms.size}%d members; preflight/reserve $admitted%.3f s; copy ${seconds(copyStart)}%.3f s; staged filesystem $footprint%d B")
      link
    }})
    run(open(f, batches).use { t => IO.blocking {
      val start = System.nanoTime()
      val linked = fill(t, source, staged)
      assertEquals(linked.phase, Phase.Ready)
      val installed = seconds(start)
      val readStart = System.nanoTime()
      val observed = run(t.exporting(batches)(ReadbackWitness.scan(source.manifest, _, batches)))
      println(f"cohorts: validation/coverage/promotion $installed%.3f s; readback ${seconds(readStart)}%.3f s; staged + product filesystem $footprint%d B")
      val verified = run(t.verifyAt(r, observed))
      run(t.complete(verified, retire(verified), None))
    }})
  }}

  test("an owner prefix above the measured request ceiling refuses even when pages hold one record") { ClickHouseFixture { f =>
    val qs = Vector.tabulate(OwnerRequests + 1)(i => q(owner, new UUID(0L, i.toLong), 0L))
    bad(f, qs, Refusal.Limit, key(qs.last))
  }}
  test("a request cannot declare a member set above the measured bound") { ClickHouseFixture { f =>
    val request = q(owner, UUID.randomUUID(), RequestMembers.toLong + 1)
    bad(f, Vector(request), Refusal.Limit, key(request))
  }}
  test("a whole member kind beyond admission refuses before any writes") { ClickHouseFixture { f =>
    val qs = Vector.tabulate(KindRows / RequestMembers + 1)(i => q(owner, new UUID(0L, i.toLong), RequestMembers.toLong))
    val ms = qs.flatMap { r => Vector.tabulate(RequestMembers)(i => member(r, new UUID(0L, i.toLong))) }.take(KindRows + 1)
    bad(f, qs ++ ms, Refusal.Limit, key(ms.last))
  }}
  test("the census refuses a request kind whose native bodies do not fit its byte budget") { ClickHouseFixture { f =>
    val large = "p" * Keys.MaxText
    val qs = Vector.tabulate(OwnerRequests)(i => q(owner, new UUID(0L, i.toLong), 0L).copy(targetProfile = large))
    val source = new FrozenMemory(targetId(f), authority ++ registry ++ qs, one)
    run(open(f, one).use(t => IO.blocking {
      val before = run(t.standing())
      val e = refused(Refusal.Limit, Some(Logical.CohortRequest))(source.admit(t))
      assert(e.range.exists(n => qs.exists(q => rangeOf(key(q)) == n)))
      assertEquals(run(t.standing()), before)
    }))
  }}
  test("an oversized blocked answer refuses without installing an opaque copy") { ClickHouseFixture { f =>
    val request = q(owner, UUID.randomUUID(), 0L)
    val bytes = canonicalJson(io.circe.Json.fromString("x" * BlockBytes))
    val blocked = request.copy(result = Value.Blocked(ValueForm.SemanticJson, ValueRef(bytes.size.toLong, Digest.hash(bytes))))
    val windows = bytes.grouped(BlockBytes).zipWithIndex.map { (chunk, i) => Record.ValueBlock(key(blocked), ValueField.Result, i.toLong * BlockBytes, chunk) }.toVector
    bad(f, Vector(blocked) ++ windows, Refusal.Limit, key(blocked))
  }}
  test("a request cannot be sealed with a missing member identity") { ClickHouseFixture { f =>
    val request = q(owner, UUID.randomUUID(), 1L)
    bad(f, Vector(request), Refusal.InvalidDensity, key(request))
  }}
  test("a retained result whose extra member is lost by the native codec refuses preflight") { ClickHouseFixture { f =>
    val request = q(owner, UUID.randomUUID(), 0L)
    val json = request.result.asInstanceOf[Value.SemanticJson].json.mapObject(_.add("extra", io.circe.Json.True))
    bad(f, Vector(request.copy(result = Value.SemanticJson(json))), Refusal.InvalidRecord, key(request))
  }}
  test("a same-shaped retry without an exact immutable operation binding is ambiguous") { ClickHouseFixture { f =>
    val request = q(owner, UUID.randomUUID(), 1L)
    val json = request.result.asInstanceOf[Value.SemanticJson].json.mapObject(_.add("invalidatedClaims", io.circe.Json.fromLong(0L)))
    val answer = Result.OwnerReindexed(Wire.decode(OwnerReindexResult.codecJson, json))
    val unrelated = Record.Mutation(request.owner, request.request, Wire.hash("another operation"),
      Value.SemanticJson(Wire.encode(Result.codecJson, answer)), None)
    bad(f, Vector(unrelated, request.copy(result = Value.SemanticJson(json)), member(request, UUID.randomUUID())), Refusal.InvalidRecord, key(request))
  }}

  test("a live source retains the original cohort run, and a substituted posting fails native readback") { ClickHouseFixture { f =>
    val cfg = ClickHouseFixture.config
    val catalog = IndexProfileCatalog.current(cfg)
    val store = f.storage()
    store.start(ArchiveDeclaration.of(cfg, catalog), _ => ())
    val rebuild = new ClickHouseOwnerReindex(catalog, cfg.indexingPolicy, (_, _, _) => ())
    val a = store.ingest("a", Fixtures.snapshot())
    store.claim(catalog.knownProfiles, chronicle.ClaimScope.Owner("a"), 300).get
    val preview = store.reading(rebuild.plan(_, "a"))
    val id = UUID.randomUUID()
    store.writing(rebuild.apply(_, "a", id, preview.targetProfile, preview.selectionHash, true))
    val ref = MemberRef("a", id, a.sessionId)
    val first = store.reading(CohortRows.member(_, ref)).get
    val portable = store.reading(ClickHouseTransferWorkCohortsProducts.project(_, first))
    store.claim(catalog.knownProfiles, chronicle.ClaimScope.Owner("a"), 300).get
    val next = store.reading(rebuild.plan(_, "a"))
    val later = UUID.randomUUID()
    store.writing(rebuild.apply(_, "a", later, next.targetProfile, next.selectionHash, true))
    val replaced = store.reading(CohortRows.member(_, ref.copy(request = later))).get
    assertEquals(replaced.job, first.job)
    assertNotEquals(replaced.run, first.run)
    val source = new FrozenMemory(targetId(f), authority)
    val seam = new ClickHouseTransferWorkCohorts(deployment, Engines.config(f.db, Engines.Units), batches)
    def reinstall(record: Record): Unit = {
      val restored = seam.restore(record.kind, seam.stage(record).document)
      store.writing { v =>
        CohortRows.memberRows(CohortRows.member(v, ref).get).foreach(r => v.delete(r.kind, r.key))
        val stage = new ClickHouseTransferClosure(v, source.reservation.binding, batches, _ => seam,
          (_, _, _, _) => fail("member promotion tried to recover a discarded stage"))
        seam.promote(v, stage, restored, None).install(v, Vector.empty)
      }
    }
    reinstall(portable)
    assertEquals(store.reading(CohortRows.byRun(_, "a", first.job, first.run)).map(_.ref), Some(ref))
    assertEquals(store.reading(CohortRows.byRun(_, "a", replaced.job, replaced.run)).map(_.ref), Some(replaced.ref))
    def check(): Unit = {
      val h = native(f).current().get
      store.reading(ClickHouseTransferWorkCohortsRead.check(_, ExportWitness.Target(source.reservation, NativeHead(targetId(f), h.sequence, utf8(h.id)))))
    }
    check()
    val b = store.ingest("a", Fixtures.snapshot())
    val jobB = store.reading(v => JobRows.value(JobRows.kind, v.get(JobRows.kind.name, JobRows.kind.key(b.jobId)).get.body))
    val substituted = Record.CohortMember(portable.owner, portable.request, portable.session, portable.revision, Run(jobB.id, jobB.run),
      portable.targetEpoch, portable.previous, portable.completed, portable.retirement)
    def bindingRefused(work: => Any): Unit = {
      val error = refused(Refusal.MissingLink, Some(Logical.CohortMember))(work)
      assertEquals(error.range, Some(rangeOf(key(substituted))))
    }

    // Exercise the sole Work part's frozen pass: this branch does not register Job or its archive parents.
    val requestRow = store.reading(v => ClickHouseTransferWorkCohortsProducts.project(CohortRows.request(v, "a", id).get))
    val job = Record.Job(jobB.id, RevisionId(b.sessionId, b.revision), jobB.profile, jobB.run, JobState.Queued, jobB.attempts,
      jobB.fence, jobB.until.map(ClickHouseJobTimes.instant), jobB.error, jobB.failureStage, jobB.completed, jobB.total,
      jobB.retryEpoch, jobB.consecutive, None, jobB.indexingEpoch, jobB.waitingSince.map(_.instant), jobB.bulk)
    val sources = Vector(a, b).map { ingest => store.reading { view =>
      val kind = SrcRow.kind
      val row = SrcRow.value(view.get(kind.name, kind.key(ingest.sessionId)).get)
      Record.Source(row.id, row.owner, row.key, row.head, row.published.map(_.generation), row.tombstone)
    }}
    val records = sources ++ Vector(requestRow, substituted, job)
    val frozen = new FrozenMemory(targetId(f), records)
    val sealedKinds = Logical.values.toVector.map { k =>
      val acc = new KindAccumulator(k)
      records.filter(_.kind == k).sortBy(key)(using keyOrder).foreach(acc.add)
      acc.finish()
    }
    val admitting = run(seam.admitFrozen(frozen, seal(frozen.frozen.header, sealedKinds)))
    val input = new ClickHouseTransferKindSeam.FrozenRecord {
      val source = frozen
      def block(field: ValueField, offset: Long): IO[Record.ValueBlock] = IO(fail("inline records have no windows"))
    }
    run(admitting.cost(requestRow, input))
    bindingRefused(run(admitting.cost(substituted, input)))

    val unchanged = head(f)
    bindingRefused(reinstall(substituted))
    assertEquals(head(f), unchanged)
    assertEquals(store.reading(CohortRows.byRun(_, "a", jobB.id, jobB.run)), None)
    // Substitute both the canonical member and the posting: comparing projections alone is not enough.
    store.writing { v =>
      CohortRows.memberRows(first).foreach(r => v.delete(r.kind, r.key))
      CohortRows.memberRows(first.copy(job = jobB.id, run = jobB.run)).foreach(v.put)
    }
    bindingRefused(check())
    reinstall(portable)
    check()
    store.writing { v =>
      val m = CohortRows.member(v, ref).get
      val old = SourceMemberLinkRow.row(SourceMemberLink(ref, Wire.hash(m.profile), m.targetEpoch))
      val bad = SourceMemberLinkRow.row(SourceMemberLink(ref.copy(source = UUID.randomUUID()), Wire.hash(m.profile), m.targetEpoch))
      v.delete(old.kind, old.key)
      v.put(bad)
    }
    refused(Refusal.InvalidPosting, Some(Logical.CohortMember))(check())
  }}
}
