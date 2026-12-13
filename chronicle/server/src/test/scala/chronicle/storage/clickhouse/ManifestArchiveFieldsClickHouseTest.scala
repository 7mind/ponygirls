package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.ManifestArchiveInterfaces.Surface
import chronicle.api.*
import io.circe.parser.parse
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseEngine, RecordingWire, WireAnswer, WireRequest}
import scala.collection.mutable.ArrayBuffer

final class ManifestArchiveFieldsClickHouseTest extends munit.FunSuite with ClickHouseContentFixtures {
  // Limit from the suite's first measurements (owner decision Q600: a case newly registered on ClickHouse; set by the
  // coordinator, not by a unit). Largest completed case, of 29 completed case runs kept: 10.6 s on 13 December 07:32 UTC, host load about 29.
  // Three times that, rounded up to 15 s: 45 s (before: munit's 30 seconds).
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(45, java.util.concurrent.TimeUnit.SECONDS)
  private def check(work: ClickHouseFixture => Unit): Unit = {
    val before = load
    try ClickHouseFixture(work) finally println(s"Archive fields one-minute load: $before -> $load")
  }
  private def query(text: String = "", limit: Int = 10, sort: ArchiveSort = ArchiveSort.Title, direction: SortDirection = SortDirection.Asc): ArchiveQuery =
    ArchiveQuery(text, sort, direction, None, limit, false)
  private def read[A](engine: ClickHouseEngine, q: ArchiveQuery, reader: String = "a")(work: ManifestArchiveClickHouseFields => A): A =
    engine.read { view => work(new ManifestArchiveClickHouseFields(view, reader, ManifestArchiveRules.page(Surface.Table, reader, q), config.indexingPolicy, () => None)) }.unsafeRunSync()
  private def browse(engine: ClickHouseEngine, q: ArchiveQuery): ArchiveResult = read(engine, q)(_.browse())
  private def ids(result: ArchiveResult): List[UUID] = result.rows.map(_.head.id)
  private def request(title: String): IngestRequest = {
    val r = revision(identity(), 0, List("n1-zz-generated" -> "ordinary body"))
    r.copy(metadata = r.metadata.copy(title = title, tags = Nil, startedAt = None, endedAt = None))
  }
  private def share(storage: ClickHouseStorage, owner: String, reader: String): () => Unit = {
    val (group, invite) = (UUID.randomUUID(), UUID.randomUUID())
    storage.mutations.mutate(owner) { u => u.created(group, "Archive fields"); u.invited(invite, group, reader) }
    storage.mutations.mutate(reader)(_.accepted(invite, group))
    () => storage.mutations.mutate(owner)(_.removed(group, reader))
  }
  private def refuses(expected: String)(work: => Any): Unit = assertEquals(intercept[DomainError](work).code, expected)

  test("live direct sharing admits raw heads before counting, consent admits only current generated tags") { check { fixture =>
    val (engine, wire) = fixture.recorded()
    val storage = started(fixture, engine)
    val original = revision(identity(), 0, List("n1-zz-generated" -> "ordinary body", "n2-t33" -> "another finding"))
    val base = original.copy(metadata = original.metadata.copy(title = "before", tags = List("old-tag"), startedAt = None, endedAt = None))
    val shared = storage.ingest("b", base).sessionId
    val worker = ModelFixtures.worker(storage, new PublicationFixtures.Scripted, new PublicationFixtures.Vectors, config, new WorkerLog().logger)
    assert(worker.once.unsafeRunSync())
    val tags = List.tabulate(31)(i => f"t$i%02d")
    val updated = again(base, 1).copy(metadata = base.metadata.copy(title = "z-current", tags = "T00" :: tags.reverse))
    storage.ingest("b", updated)
    val mine = storage.ingest("a", request("a-mine")).sessionId
    val purged = storage.ingest("a", request("gone")).sessionId
    val hidden = storage.ingest("c", request("hidden")).sessionId
    assert(storage.mutations.mutate("a")(_.purge(purged)))
    val revoke = share(storage, "b", "a")
    share(storage, "c", "b") // Sharing is not transitive.
    val start = wire.requests.size
    val q = query(limit = 1)
    val first = browse(engine, q)
    assertEquals((ids(first), first.total), (List(mine), 2L))
    val next = q.copy(cursor = first.nextCursor)
    val tail = browse(engine, next)
    assertEquals((ids(tail), tail.total), (List(shared), 2L))
    assertEquals(tail.rows.head.head.metadata.title, "z-current")
    assertEquals(tail.rows.head.head.revision, 2)
    assertEquals(tail.rows.head.publishedView.map(_.revision), Some(1))
    assertEquals(tail.rows.head.tags, "T00" :: tags.take(31))
    assertEquals(ids(browse(engine, query("tag:ZZ-GENERATED AND tag:t33 AND NOT tag:old-tag"))), List(shared))
    val denied = browse(engine, query("user:B OR user:c"))
    assertEquals(denied.total, 0L)
    assert(!ids(browse(engine, query())).contains(hidden))
    store(storage).chooseIndexing("b", false)
    val off = browse(engine, query("tag:t30")).rows.head
    assertEquals((off.publishedView, off.head.indexedRevision, off.publishedFormat), (None, None, None))
    assertEquals(browse(engine, query("tag:zz-generated OR tag:t33")).total, 0L)
    revoke()
    assertEquals((ids(browse(engine, next)), browse(engine, next).total), (Nil, 1L))
    share(storage, "b", "a")
    store(storage).disable("b")
    assertEquals(browse(engine, query()).total, 1L)
    store(storage).disable("a")
    refuses("unauthorized")(browse(engine, query()))
    val reads = wire.requests.drop(start).filter(r => ClickHouseFixture.text(r).contains("field_admitted"))
    assert(reads.nonEmpty)
    reads.foreach { r =>
      val kinds = r.query.collect { case (k, v) if k.startsWith("param_snapshot_kind_") => v }
      assert(kinds.nonEmpty)
      assert(kinds.forall(k => Set(ChronicleKinds.Src, ChronicleKinds.SrcBy, ChronicleKinds.Rev, ChronicleKinds.Pub,
        ChronicleKinds.PubTag, ChronicleKinds.Target, ChronicleKinds.JobKey, ChronicleKinds.JobBy, ChronicleKinds.Member,
        ChronicleKinds.MemberOf, ChronicleKinds.User).exists(_.name == k) || k == OwnerAccess.preference("a")._1))
      assert(!ClickHouseFixture.text(r).matches("(?is).*\\b(?:FROM|JOIN)\\s+ch_\\w+.*"))
    }
  }}

  test("Unicode field parity and exact owner and root; nanosecond order and parked head job") { check { fixture =>
    val engine = fixture.engine()
    val storage = started(fixture, engine)
    val first = "2026-03-01T00:00:00.000000001Z"
    val next = "2026-03-01T00:00:00.000000002Z"
    val base = request("first")
    val title = "ΟΣ İ K 𐐀 ſ ΣΣ ΑʰΣ ΑΣʰ αΣ’Α"
    val req = base.copy(source = base.source.copy(discoveryRootId = "yolo:Lab", subagentId = Some("child")),
      metadata = base.metadata.copy(project = Some("ΟΣ"), gitBranch = Some("İ"), producer = title, model = Some("K𐐀"), endedAt = Some(next)),
      messages = base.messages.map(_.copy(timestamp = Some(first))))
    val a = storage.ingest("a", req).sessionId
    val bReq = request("end")
    val b = storage.ingest("a", bReq.copy(metadata = bReq.metadata.copy(endedAt = Some(next)))).sessionId
    val c = storage.ingest("a", request("absent")).sessionId
    val unicode = query(s"project:ος branch:i̇ producer:\"${TextFold.fold(title)}\" model:k𐐨 agent:subagent format:pi user:a yolo-profile:Lab")
    assertEquals(ids(browse(engine, unicode)), List(a))
    for (mismatch <- List("project:οσ", "branch:i", "user:A", "yolo-profile:lab")) assertEquals(browse(engine, query(mismatch)).total, 0L)
    assertEquals(ids(browse(engine, query(s"after:$first before:$next"))), List(a))
    assertEquals(ids(browse(engine, query(s"after:$next"))), List(b))
    val q = query(sort = ArchiveSort.LastTimestamp, direction = SortDirection.Desc)
    assertEquals(ids(browse(engine, q)), List(b, a, c))
    val wide = request("far")
    val extreme = storage.ingest("a", wide.copy(metadata = wide.metadata.copy(endedAt = Some(Instant.MAX.toString)))).sessionId
    val old = request("early")
    val earliest = storage.ingest("a", old.copy(metadata = old.metadata.copy(endedAt = Some(Instant.MIN.toString)))).sessionId
    assertEquals(ids(browse(engine, q)), List(extreme, b, a, earliest, c))
    val claim = storage.claim(storage.knownProfiles, ClaimScope.Owner("a"), 300).get
    assertEquals(ids(browse(engine, query("status:running"))), List(claim.sessionId))
    store(storage).chooseIndexing("a", false)
    store(storage).chooseIndexing("a", true)
    assertEquals(browse(engine, query("status:running")).total, 0L)
    val job = browse(engine, query("status:queued")).rows.find(_.head.id == claim.sessionId).flatMap(_.headJob).get
    assertEquals((job.state, job.attempts, job.completedWindows, job.totalWindows), (JobState.Queued, 0, 0, None))
    store(storage).retarget("a", "another-profile")
    assertEquals(browse(engine, query("status:unscheduled")).total, 5L)
  }}

  test("descending seek uses historical revision, UUID ties and absent-last, refusing changed, missing and revoked anchors") { check { fixture =>
    val engine = fixture.engine()
    val storage = started(fixture, engine)
    val req = request("foreign")
    val foreign = req.copy(metadata = req.metadata.copy(project = Some("Ζ")))
    val a = storage.ingest("b", foreign).sessionId
    val tied = request("local")
    val b = storage.ingest("a", tied.copy(metadata = tied.metadata.copy(project = Some("ζ")))).sessionId
    val no = request("none")
    val c = storage.ingest("a", no.copy(metadata = no.metadata.copy(project = None))).sessionId
    val revoke = share(storage, "b", "a")
    val q = query(limit = 1, sort = ArchiveSort.Project, direction = SortDirection.Desc)
    val expected = List(a, b).sortBy(_.toString) :+ c
    var token: Option[String] = None
    var saved: Option[String] = None
    expected.foreach { id =>
      val r = browse(engine, q.copy(cursor = token))
      assertEquals((ids(r), r.total), (List(id), 3L))
      token = r.nextCursor
      if (id == a) saved = token
    }
    assertEquals(token, None)
    val historical = saved.get
    storage.ingest("b", again(foreign, 1).copy(metadata = foreign.metadata.copy(project = Some("Ω"))))
    val following = if (a.toString < b.toString) b else c
    assertEquals(ids(browse(engine, q.copy(cursor = Some(historical)))), List(following))
    for ((key, rev) <- List("wrong" -> 1, "ζ" -> 99)) {
      val invalid = ArchivePaging.cursor(q, "a", Some(key), a, rev)
      refuses("conflict")(browse(engine, q.copy(cursor = Some(invalid))))
    }
    revoke()
    refuses("conflict")(browse(engine, q.copy(cursor = Some(historical))))
  }}

  test("complete replayable restrictions beyond wire scope and one whole native preflight refusal") { check { fixture =>
    val metrics = ArrayBuffer.empty[(Long, Long)]
    val engine = fixture.over(inner => new ponygirls.clickhouse.Wire {
      def send(req: WireRequest): WireAnswer = {
        val ans = inner.send(req)
        if (ClickHouseFixture.text(req).contains("field_heads"))
          for (s <- ans.summary; j <- parse(s).toOption; r <- j.hcursor.get[String]("read_rows").toOption; b <- j.hcursor.get[String]("read_bytes").toOption)
            metrics.synchronized { metrics += r.toLong -> b.toLong }
        ans
      }
    })
    val storage = started(fixture, engine)
    val r = request("seed")
    val seed = storage.ingest("a", r.copy(metadata = r.metadata.copy(project = Some("ΟΣ")))).sessionId
    val template = revisionOf(storage, seed, 1)
    def plant(v: ponygirls.clickhouse.WriteView, id: UUID): Unit = {
      v.put(SrcRow.row(StoredSource(id, "a", Wire.hash(id.toString), 1, template.epoch, None, tombstone = false)))
      v.put(RevRow.row(template.copy(source = id)))
      v.put(SrcByRow.row(HeadDescription("a", id, 1, template.messages, None, "")))
    }
    val n = ManifestArchiveClickHouseFields.HeadKeys.toInt
    val more = Vector.fill(n - 1)(UUID.randomUUID())
    more.grouped(128).foreach(batch => storage.writing(v => batch.foreach(id => plant(v, id))))
    val q = query("project:ος AND NOT tag:absent", limit = 2, sort = ArchiveSort.Title)
    val expr = ArchiveExpression.parse(q.expression).expression
    val ((result, restricted, absent), millis) = timed {
      read(engine, q) { fields =>
        val page = fields.browse()
        val found = fields.qualifyingIds(expr)
        val none = fields.qualifyingIds(ArchiveExpression.parse("project:missing").expression)
        (page, found, none)
      }
    }
    assertEquals(result.total, n.toLong)
    assertEquals(ids(result), (seed +: more).sortBy(_.toString).take(q.limit).toList)
    assertEquals(restricted, (seed +: more).map(_.toString).sorted)
    assertEquals(absent, Vector.empty[String])
    val observed = metrics.synchronized(metrics.toVector)
    println(s"Archive field envelope: $n heads, $millis ms, ${observed.size} reads, max physical rows ${observed.map(_._1).maxOption}, max physical bytes ${observed.map(_._2).maxOption}")
    storage.writing(v => plant(v, UUID.randomUUID()))
    refuses("read-budget")(browse(engine, q))
    refuses("read-budget")(read(engine, q)(_.qualifyingIds(expr)))
  }}
}
