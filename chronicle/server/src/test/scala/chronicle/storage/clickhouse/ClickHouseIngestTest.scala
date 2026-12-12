package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.CountDownLatch
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, Engines, Fault, FaultProxy, Record, RecordingWire, StagedRow, StagedValue, UnitLimits}
import scala.concurrent.duration.*

/** What a case of the ClickHouse storage's content arranges and reads beside the ports: requests whose raw file is a
  * header and a record for each message, and the store's rows as `control` and the staged tables hold them. */
private[clickhouse] trait ClickHouseContentFixtures { self: munit.FunSuite =>
  protected val config: Config = Fixtures.config()
  protected def declared(of: Config = config): ArchiveDeclaration = ArchiveDeclaration.of(of, IndexProfileCatalog.current(of))
  /** A storage over `engine`, on a store that a start of it prepared (a second start of a store puts nothing). */
  protected def started(fixture: ClickHouseFixture, engine: ClickHouseEngine, of: Config = config): ClickHouseStorage = {
    val storage = fixture.storage(engine, of)
    storage.start(declared(of), _ => ())
    storage
  }
  protected def started(fixture: ClickHouseFixture): ClickHouseStorage = started(fixture, fixture.engine())
  /** A started storage whose statements are recorded: every statement of the start is sent before this returns. */
  protected def recorded(fixture: ClickHouseFixture): (ClickHouseStorage, RecordingWire) = { val (engine, wire) = fixture.recorded(); started(fixture, engine) -> wire }
  /** The statements `work` sent through the recorded engine, in their order. */
  protected def sent(wire: RecordingWire)(work: => Unit): List[String] = { val before = wire.requests.size; work; wire.requests.drop(before).map(ClickHouseFixture.named) }
  /** The contract suites' view of the storage, for what a case reads of a revision as it is stored. */
  protected def store(storage: ClickHouseStorage): ClickHouseStore = new ClickHouseStore(config, storage, () => storage)

  protected def identity(): SourceIdentity = SourceIdentity(UUID.randomUUID().toString, "native", SourceFormat.Pi, "session", None)
  protected val header = """{"type":"session","id":"s","version":3}"""
  protected def line(id: String, text: String): String = Json.obj("type" -> Json.fromString("message"), "id" -> Json.fromString(id), "text" -> Json.fromString(text)).noSpaces
  protected def file(path: String, lines: List[String], ended: Boolean = true): RawFile = { val raw = lines.mkString("\n") + (if (ended && lines.nonEmpty) "\n" else ""); RawFile(path, Wire.hash(raw), raw) }
  /** The revision after `expected` of the source `source`: the messages `(id, text)` in their order, and one raw file
    * of the header and a record for each. */
  protected def revision(source: SourceIdentity, expected: Int, messages: List[(String, String)]): IngestRequest = {
    val raw = file("session.jsonl", header :: messages.map((id, text) => line(id, text)))
    Fixtures.snapshot().copy(source = source, expectedRevision = expected, digest = raw.sha256, files = List(raw),
      messages = messages.zipWithIndex.map { case ((id, text), index) => Message(id, None, if (index % 2 == 0) "user" else "assistant", text, None, index + 1) })
  }
  /** The same request under another request id, as the revision after `expected`. */
  protected def again(request: IngestRequest, expected: Int): IngestRequest = request.copy(requestId = UUID.randomUUID(), expectedRevision = expected)

  /** The newest version of every row of Chronicle's kinds that is not deleted: its body and the slot that wrote it. */
  protected def state(fixture: ClickHouseFixture): Map[(String, String), (String, Long)] = versions(fixture).filter(_._2._3 == 0L).map((key, row) => key -> (row._1, row._2))
  private def versions(fixture: ClickHouseFixture): Map[(String, String), (String, Long, Long)] = fixture.db.rows(
    "SELECT kind, key, argMax(body, seq) AS text, max(seq) AS slot, argMax(deleted, seq) AS gone FROM control WHERE kind != 'commit' GROUP BY kind, key")
    .map(row => (row.text("kind"), row.text("key")) -> (row.text("text"), row.whole("slot"), row.whole("gone"))).toMap
  /** The keys whose newest version is a delete. */
  protected def deleted(fixture: ClickHouseFixture): Set[(String, String)] = versions(fixture).filter(_._2._3 == 1L).keySet
  /** The slots of the log: one for each unit that committed a block. */
  protected def slots(fixture: ClickHouseFixture): Long = fixture.db.rows("SELECT count() AS slots FROM control WHERE kind = 'commit'").head.whole("slots")
  /** The rows of one slot, by kind: what one unit's block wrote. */
  protected def block(fixture: ClickHouseFixture, slot: Long): Map[String, List[String]] =
    fixture.db.rows(s"SELECT kind, key FROM control WHERE seq = $slot AND kind != 'commit' ORDER BY kind, key").map(row => row.text("kind") -> row.text("key")).toList.groupMap(_._1)(_._2)
  /** The rows of a staged table under a stage, in the order of their ordinals. */
  protected def staged(fixture: ClickHouseFixture, table: String, stage: String): Vector[Record] =
    fixture.db.rows(s"SELECT * FROM $table WHERE stage = '${stage.ensuring(_.forall(char => char.isLetterOrDigit || char == '-'))}' ORDER BY ordinal")
  protected def count(fixture: ClickHouseFixture, table: String): Long = fixture.db.rows(s"SELECT count() AS rows FROM $table").head.whole("rows")
  /** Every stage that a row of `control` names, by any version of it: the segments' and the head descriptions'. */
  protected def named(fixture: ClickHouseFixture): Set[String] =
    fixture.db.rows("SELECT arrayJoin(arrayConcat(a1, [s1])) AS stage FROM control WHERE kind IN ('ch.seg', 'ch.srcby') AND deleted = 0").map(_.text("stage")).filter(_.nonEmpty).toSet
  /** The stages that hold a row of a segment's tables. */
  protected def stages(fixture: ClickHouseFixture): Set[String] =
    ChronicleTables.SegmentTables.flatMap(table => fixture.db.rows(s"SELECT DISTINCT stage FROM ${table.name}").map(_.text("stage"))).toSet
  protected def source(storage: ClickHouseStorage, id: UUID): StoredSource = storage.reading(view => SrcRow.value(view.get(SrcRow.kind.name, SrcRow.kind.key(id)).get))
  protected def revisionOf(storage: ClickHouseStorage, id: UUID, number: Int): StoredRevision = storage.reading(view => Reads.revision(view, id, number))
  protected def jobOf(storage: ClickHouseStorage, id: UUID): StoredJob = storage.reading(view => JobRows.value(JobRows.kind, view.get(JobRows.kind.name, JobRows.kind.key(id)).get.body))
  protected def segments(storage: ClickHouseStorage, id: UUID, epoch: UUID): Vector[StoredSegment] = storage.reading(_.range(SegRow.kind.page(id, epoch)(None, 1000)).map(SegRow.value))
  protected def code(body: => Any): (String, String) = { val refused = intercept[DomainError](body); (refused.code, refused.detail) }
  /** The class of a failure of the store, as every caller of the ports takes it (`StorageFailure.classOf`), and its
    * code: the state the storage classified it with, or the code of a class of the stores' common vocabulary. */
  protected def failure(body: => Any): (Option[StorageFailureClass], Option[String]) = raised(body) match { case error => (StorageFailure.classOf(error), StorageFailure.state(error).orElse(StorageFailure.code(error))) }
  /** The failure of the store that `body` ends with. */
  protected def raised(body: => Any): Throwable = try { body; fail("the store did not fail") } catch { case error: Throwable if StorageFailure.classOf(error).nonEmpty => error }
  protected def load: String = scala.util.Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.split(' ').head)
  /** `work`, with the milliseconds it took. */
  protected def timed[A](work: => A): (A, Long) = { val from = System.nanoTime(); val value = work; (value, (System.nanoTime() - from) / 1000000L) }
}

/** `ingest` on the ClickHouse storage (slice A1 of the design; `Ingest`, `Content`): the one block of a revision and
  * what is staged for it, what an append stages, the refusals and the replay, the jobs of a head switch, what a second
  * writer and a fault in the middle leave, and what the unit costs. What every store has of an ingest is
  * ArchiveContract's, whose ClickHouse leg runs the cases this storage has the parts for. */
final class ClickHouseIngestTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout: Duration = 2.minutes
  private def text(record: Record, column: String): String = record.text(column)
  private def messageRow(message: Message, position: Int): (Long, String, String, String, String, String) = {
    val encoded = Wire.encode(Message.codecJson, message)
    (position.toLong, message.id, encoded.noSpaces, TextFold.fold(message.text), ReadBudget.bytes(Json.obj("value" -> encoded)).toString, encoded.noSpaces.getBytes(UTF_8).length.toString)
  }
  private def messageRows(fixture: ClickHouseFixture, stage: String): Vector[(Long, String, String, String, String, String)] = staged(fixture, "ch_messages", stage)
    .map(row => (row.whole("ordinal"), text(row, "message_id"), text(row, "value"), text(row, "fold"), text(row, "cost"), text(row, "size")))
  private def fragments(texts: List[String]): Vector[String] = texts.flatMap(value => ArchiveProjection.fragments(TextFold.fold(value))).toVector
  private def sha256(value: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)).map(byte => f"${byte & 255}%02x").mkString

  test("a source's first revision is one block: the revision, the segment that names its staged rows, the source with its head, the head's description, the receipt and the job with its index rows; the staged rows are the messages with their folds, costs and sizes, the raw lines, the records' keys and the lexical projection") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val before = slots(fixture)
    val request = revision(identity(), 0, List("u1" -> "First QUESTION Σ", "a1" -> "an answer\twith a tab"))
    val receipt = storage.ingest("a", request)
    assertEquals((receipt.requestId, receipt.revision), (request.requestId, 1))
    val id = receipt.sessionId
    val stored = source(storage, id)
    val head = revisionOf(storage, id, 1)
    val profile = declared().profiles.preferred.profile
    // One slot, one block, and exactly these rows.
    assertEquals(slots(fixture), before + 1)
    assertEquals(fixture.db.rows(s"SELECT count() AS rows, uniqExact(_block_number) AS blocks FROM control WHERE seq = ${before + 1}").map(row => (row.whole("rows"), row.whole("blocks"))), Vector((14L, 1L)))
    assertEquals(block(fixture, before + 1), Map(
      "ch.source" -> List(s"a/${stored.key}"), "ch.producer" -> List(s"a/${Wire.hash(request.source.producerSessionId)}/$id"), "ch.src" -> List(id.toString), "ch.rev" -> List(s"$id/0000000001"), "ch.seg" -> List(s"$id/${head.epoch}/0000000000"),
      "ch.srcby" -> List(s"a/$id"), "ch.receipt" -> List(s"$id/${request.requestId}"), "ch.job" -> List(receipt.jobId.toString), "ch.jobkey" -> List(s"$id/0000000001/$profile"),
      "ch.jobq" -> List(receipt.jobId.toString), "ch.jobby" -> List(s"a/${receipt.jobId}"), "ch.jobsrc" -> List(s"$id/${receipt.jobId}"),
      ChronicleKinds.RawSpan.name -> List(ChronicleKinds.RawSpan.key(id, head.epoch, 0, 0L, 0L))))
    assertEquals(stored, StoredSource(id, "a", Wire.hash(Wire.canonical(Wire.encode(SourceIdentity.codecJson, request.source))), 1, head.epoch, None, tombstone = false))
    assertEquals(state(fixture)("ch.source" -> s"a/${stored.key}")._1, id.toString)
    // The revision: its counts, its file, its chain and digest state, and the envelope without messages and files.
    val raw = request.files.head
    assertEquals((head.segments, head.messages, head.records, head.files, head.chain, head.rawState, head.messageTime),
      (1, 2, 3, List(StoredFile(raw.path, raw.sha256, raw.content.getBytes(UTF_8).length.toLong)), Content.hex(MessageChain.extend(MessageChain.initial, request.messages)),
        Some(Content.hex(ResumableSha256().update(raw.content.getBytes(UTF_8)).state)), None))
    assertEquals(head.messageBytes, request.messages.map(message => Wire.encode(Message.codecJson, message).noSpaces.getBytes(UTF_8).length.toLong).sum)
    assertEquals(head.fragments, request.messages.map(message => (message.text.getBytes(UTF_8).length + EpochWriter.fragmentTextBytes - 1L) / EpochWriter.fragmentTextBytes).sum)
    assertEquals(head.request, request.copy(messages = Nil, files = Nil))
    assertEquals(head.described, ReadBudget.bytes(Json.obj("metadata" -> Wire.encode(Metadata.codecJson, request.metadata), "source" -> Wire.encode(SourceIdentity.codecJson, request.source),
      "completion" -> Json.fromString("Quiescent"), "redacted" -> Json.False)))
    // The segment and what its stages hold.
    val segment = segments(storage, id, head.epoch) match { case Vector(only) => only; case other => fail(s"one segment: $other") }
    assertEquals((segment.number, segment.first, segment.messages, segment.raw, segment.firstRecord, segment.records, segment.fragments),
      (0, 0, 2, List(RawRange(0, 0L, head.files.head.bytes)), 0, 3, 2))
    assert(segment.stages.forall(_.nonEmpty) && segment.stages.distinct.size == 4, segment.stages.toString)
    assertEquals(messageRows(fixture, segment.stages(0)), request.messages.zipWithIndex.map((message, position) => messageRow(message, position)).toVector)
    assertEquals(staged(fixture, "ch_raw", segment.stages(1)).map(row => (row.whole("ordinal"), text(row, "file"), text(row, "byte_offset"), text(row, "content"))), Vector((0L, "0", "0", raw.content)))
    assertEquals(staged(fixture, "ch_records", segment.stages(2)).map(row => row.whole("ordinal") -> text(row, "keys")), Vector(0L -> sha256("s"), 1L -> sha256("u1"), 2L -> sha256("a1")))
    assertEquals(staged(fixture, "ch_fragments", segment.stages(3)).map(text(_, "value")), fragments(request.messages.map(_.text)))
    // The head's description names the fragments of the metadata values, a stage of its own.
    val described = storage.reading(view => SrcByRow.value(view.get(SrcByRow.kind.name, SrcByRow.kind.key("a", id)).get))
    assertEquals((described.revision, described.messages, described.last), (1, 2, Some("2026-01-01T00:00:00Z")))
    assert(described.metadataStage.nonEmpty && !segment.stages.contains(described.metadataStage))
    assertEquals(staged(fixture, "ch_fragments", described.metadataStage).map(text(_, "value")), fragments(ArchiveProjection.metadataValues(request.metadata, request.source)))
    assertEquals(named(fixture), stages(fixture), "every staged row is under a stage that a row names, and every named stage holds rows")
    // The job: Queued, of the owner's target, with the row a claim selects by.
    val job = jobOf(storage, receipt.jobId)
    assertEquals(job.copy(run = id, waitingSince = Some(JobWait.fromMillis(0))), StoredJob(receipt.jobId, id, "a", 1, profile, JobState.Queued, 0L, id, 0, None, None, None, 0, None, 0L, 0L, Some(JobWait.fromMillis(0)), bulk = Some(false), 0))
    assertEquals(state(fixture)("ch.jobkey" -> s"$id/0000000001/$profile")._1, receipt.jobId.toString)
    assertEquals(List("ch.jobby" -> s"a/${receipt.jobId}", "ch.jobsrc" -> s"$id/${receipt.jobId}").map(state(fixture)(_)._1).distinct, List(JobRows.body(job)))
    assertEquals(state(fixture)("ch.receipt" -> s"$id/${request.requestId}")._1, Json.obj("digest" -> Json.fromString(Wire.hash(Wire.canonical(Wire.encode(IngestRequest.codecJson, request)))),
      "receipt" -> Wire.encode(IngestReceipt.codecJson, receipt)).noSpaces)
    // Neither epoch of AccessEpochs moves for new content.
    assertEquals((storage.security(), storage.indexing()), (0L, 0L))
  }}

  test("a revision that extends its head stages what it adds, into the head's epoch, and the head reads on as it did; an equal revision stages nothing; a revision that does not extend its head begins an epoch and is staged whole: other first messages, another path, several files, a file without a last line break") { ClickHouseFixture { fixture =>
    val storage = started(fixture); val reads = store(storage)
    val of = identity()
    val first = revision(of, 0, List("u1" -> "first question"))
    val id = storage.ingest("a", first).sessionId
    def tables: List[Long] = List("ch_messages", "ch_raw", "ch_records", "ch_fragments").map(count(fixture, _))
    val one = tables
    assertEquals(one, List(1L, 1L, 2L, 1L + fragments(ArchiveProjection.metadataValues(first.metadata, first.source)).size))
    // Two lines of 700,000 bytes cannot share a segment of 1 MiB; the last small line joins the second.
    val added = List("a1" -> ("x" * 700000), "u2" -> ("y" * 700000), "a2" -> "Unicode Σ answer")
    val second = revision(of, 1, ("u1" -> "first question") :: added)
    assertEquals(storage.ingest("a", second).revision, 2)
    val (r1, r2) = (revisionOf(storage, id, 1), revisionOf(storage, id, 2))
    assertEquals((r2.epoch, r1.segments, r2.segments), (r1.epoch, 1, 2))
    val appended = segments(storage, id, r1.epoch)(1)
    val firstBytes = first.files.head.content.getBytes(UTF_8).length.toLong
    val lineBytes = added.map((id, text) => line(id, text).getBytes(UTF_8).length + 1L)
    assertEquals((appended.number, appended.first, appended.messages, appended.raw, appended.firstRecord, appended.records), (1, 1, 3, List(RawRange(0, firstBytes, lineBytes.sum)), 2, 3))
    assertEquals(tables.zip(one).map(_ - _), List(3L, 2L, 3L, fragments(added.map(_._2)).size.toLong), "the delta, and no fragment of metadata values that are the head's")
    assertEquals(staged(fixture, "ch_raw", appended.stages(1)).map(row => (row.text("byte_offset").toLong, row.text("content").getBytes(UTF_8).length.toLong)),
      Vector((firstBytes, lineBytes(0)), (firstBytes + lineBytes(0), lineBytes(1) + lineBytes(2))))
    assertEquals(staged(fixture, "ch_messages", appended.stages(0)).map(row => row.whole("ordinal") -> row.text("message_id")), Vector(1L -> "a1", 2L -> "u2", 3L -> "a2"))
    assertEquals(staged(fixture, "ch_records", appended.stages(2)).map(row => row.whole("ordinal") -> row.text("keys")), Vector(2L -> sha256("a1"), 3L -> sha256("u2"), 4L -> sha256("a2")))
    assertEquals((r2.messages, r2.records, r2.files.head.bytes, r2.rawState), (4, 5, second.files.head.content.getBytes(UTF_8).length.toLong,
      Some(Content.hex(ResumableSha256().update(second.files.head.content.getBytes(UTF_8)).state))))
    assertEquals((reads.headSnapshot("a", id), reads.raw("a", id, 1).files, storage.messages("a", id, 0, 100, Some(ContentView(1, None))).messages), (second, first.files, first.messages))
    // The same content as a third revision: no segment, no staged row, the second's segments.
    val two = tables
    assertEquals(storage.ingest("a", again(second, 2)).revision, 3)
    val r3 = revisionOf(storage, id, 3)
    assertEquals((r3.epoch, r3.segments, tables, segments(storage, id, r1.epoch).size), (r1.epoch, 2, two, 2))
    assertEquals(reads.headSnapshot("a", id).copy(requestId = second.requestId, expectedRevision = 1), second)
    // Revisions that do not extend their head: each begins an epoch and stages all it holds.
    val changed = revision(of, 3, List("u1" -> "another first question", "a1" -> "short"))
    val renamed = changed.copy(requestId = UUID.randomUUID(), expectedRevision = 4, files = changed.files.map(_.copy(path = "renamed.jsonl")))
    val two1 = file("one.jsonl", List(header, line("u1", "another first question")))
    val two2 = file("sub/two.jsonl", List(line("a1", "short"), line("extra", "a record that is no message")), ended = false)
    val several = changed.copy(requestId = UUID.randomUUID(), expectedRevision = 5, files = List(two1, two2), digest = Wire.hash(two1.content + two2.content),
      messages = changed.messages.zip(List(1, 2)).map((message, record) => message.copy(recordIndex = record)))
    val open = file("session.jsonl", header :: changed.messages.map(message => line(message.id, message.text)), ended = false)
    val unended = changed.copy(requestId = UUID.randomUUID(), expectedRevision = 6, files = List(open), digest = open.sha256)
    val afterOpen = unended.copy(requestId = UUID.randomUUID(), expectedRevision = 7, files = changed.files, digest = changed.digest)
    val epochs = List(changed, renamed, several, unended, afterOpen).map { request =>
      val before = tables
      val receipt = storage.ingest("a", request)
      val stored = revisionOf(storage, id, receipt.revision)
      assertEquals((stored.segments, segments(storage, id, stored.epoch).map(_.first)), (1, Vector(0)), s"revision ${receipt.revision} is its epoch's one segment")
      assertEquals(tables.zip(before).map(_ - _).take(3), List(2L, request.files.size.toLong, 3L + (if (request eq several) 1L else 0L)), s"revision ${receipt.revision} is staged whole")
      assertEquals(reads.headSnapshot("a", id), request, s"revision ${receipt.revision}")
      assertEquals(stored.rawState.nonEmpty, request.files.size == 1 && request.files.head.content.endsWith("\n"), "only one file that ends with a line break can be extended")
      stored.epoch
    }
    assertEquals((r1.epoch :: epochs).distinct.size, 6)
    val files = revisionOf(storage, id, 6).files
    assertEquals(files, List(StoredFile("one.jsonl", two1.sha256, two1.content.length.toLong), StoredFile("sub/two.jsonl", two2.sha256, two2.content.length.toLong)))
    assertEquals(segments(storage, id, epochs(2)).head.raw, List(RawRange(0, 0L, files(0).bytes), RawRange(1, 0L, files(1).bytes)))
    // Every earlier revision is still read as it was stored.
    assertEquals(List(1, 2, 3, 4, 6).map(number => reads.raw("a", id, number).files), List(first.files, second.files, second.files, changed.files, several.files))
    assertEquals(named(fixture), stages(fixture))
  }}

  test("an epoch of twelve segments is read in the order of its segments, the tenth before the eleventh: its messages by their positions and its raw by its offsets") { ClickHouseFixture { fixture =>
    val storage = started(fixture); val reads = store(storage)
    val of = identity()
    val all = (0 until 12).map(index => s"m$index" -> s"text of message $index").toList
    val requests = (1 to 12).map(count => revision(of, count - 1, all.take(count)))
    val ids = requests.map(request => storage.ingest("a", request).sessionId).toList.distinct
    assertEquals(ids.size, 1)
    val id = ids.head
    val head = revisionOf(storage, id, 12)
    assertEquals((head.segments, segments(storage, id, head.epoch).map(segment => (segment.number, segment.first, segment.messages))), (12, (0 until 12).map(index => (index, index, 1)).toVector))
    assertEquals(storage.messages("a", id, 0, 100, None).messages.map(_.id), all.map(_._1))
    assertEquals(storage.messages("a", id, 8, 4, Some(ContentView(12, None))).messages.map(_.id), List("m8", "m9", "m10", "m11"))
    assertEquals(reads.headSnapshot("a", id), requests.last)
    (1 to 12).foreach(number => assertEquals(storage.messages("a", id, 0, 100, Some(ContentView(number, None))).messages.map(_.id), all.take(number).map(_._1), s"revision $number"))
    assertEquals(storage.locateMessage("a", id, ContentView(12, None), "m10"), MessageLocation(ContentView(12, None), 10, 12))
  }}

  test("an ingest is refused as the port states it and then puts nothing: an owner that is no enabled user, a head that is not the expected revision, a request id bound to another payload, a target this deployment does not execute, a purged source, a source at its last revision; a repeat of a request answers its first receipt, whatever the head has become, and stages nothing") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    // Every owner's indexing is the configuration's default: on for one storage, off for another over the same engine.
    def indexing(on: Boolean): Config = config.copy(indexingPolicy = config.indexingPolicy.copy(defaultEnabled = on))
    val storage = started(fixture, engine, indexing(true))
    val request = revision(identity(), 0, List("u1" -> "first question"))
    val receipt = storage.ingest("a", request)
    val id = receipt.sessionId
    def unchanged(what: String)(refusal: => Any): Unit = { val before = (state(fixture), slots(fixture), stages(fixture)); refusal; assertEquals((state(fixture), slots(fixture), stages(fixture)), before, what) }
    unchanged("refusals") {
      assertEquals(code(storage.ingest("unknown-user", revision(identity(), 0, Nil))), ("unauthorized", "owner disabled"))
      assertEquals(code(storage.ingest("x" * (Keys.MaxText + 1), revision(identity(), 0, Nil))), ("unauthorized", "owner disabled"))
      assertEquals(code(storage.ingest("a", revision(identity(), 1, Nil))), ("conflict", "expected revision mismatch; current=0"))
      assertEquals(code(storage.ingest("a", again(request, 0))), ("conflict", "expected revision mismatch; current=1"))
      assertEquals(code(storage.ingest("a", again(request, 2))), ("conflict", "expected revision mismatch; current=1"))
      assertEquals(code(storage.ingest("a", request.copy(metadata = request.metadata.copy(title = "changed replay")))), ("conflict", "request ID bound to different payload"))
      assertEquals(code(storage.ingest("a", request.copy(messages = Nil, files = Nil))), ("invalid", "snapshot limits"))
      // The same source key under another owner is another source.
      assertEquals(code(storage.ingest("b", again(request, 1))), ("conflict", "expected revision mismatch; current=0"))
    }
    // A repeat answers the first receipt; it reads and neither stages nor writes.
    assertEquals(sent(wire)(assertEquals(storage.ingest("a", request), receipt)), List("opening read", "several reads", "several reads"))
    val second = storage.ingest("a", again(request, 1))
    assertEquals((second.sessionId, second.revision), (id, 2)); assertNotEquals(second.jobId, receipt.jobId)
    unchanged("a repeat under a newer head")(assertEquals(storage.ingest("a", request), receipt))
    // A disabled owner; then a target that this deployment's catalog does not execute.
    storage.writing(Users.enable(_, "a", false))
    unchanged("a disabled owner")(assertEquals(code(storage.ingest("a", again(request, 2))), ("unauthorized", "owner disabled")))
    storage.writing(Users.enable(_, "a", true))
    val target = storage.reading(view => view.get(TargetRow.kind.name, TargetRow.kind.key("a")).get)
    storage.writing(_.put(TargetRow.row("a" -> OwnerTarget("a-profile-of-another-deployment", 1L))))
    unchanged("an obsolete target") {
      assertEquals(code(storage.ingest("a", again(request, 2))), ("unavailable", "retained target profile is not executable by this deployment"))
      assertEquals(storage.ingest("a", request), receipt, "a repeat is answered before the target is asked")
    }
    assertEquals(fixture.storage(engine, indexing(false)).ingest("a", again(request, 2)).revision, 3, "while the owner's indexing is off its target is not asked")
    storage.writing(_.put(target))
    // A purged source, as the owner's purge leaves its row (slice A5); then a source at the last revision it can have.
    val live = source(storage, id)
    storage.writing(_.put(SrcRow.row(live.copy(tombstone = true))))
    unchanged("a purged source") {
      assertEquals(code(storage.ingest("a", again(request, 2))), ("gone", "source purged; use a new collector namespace to restore"))
      assertEquals(code(storage.ingest("a", again(request, 5))), ("gone", "source purged; use a new collector namespace to restore"))
    }
    storage.writing { view => view.put(SrcRow.row(live.copy(head = Int.MaxValue))); view.put(RevRow.row(revisionOf(storage, id, 2).copy(revision = Int.MaxValue))) }
    unchanged("the last revision")(assertEquals(code(storage.ingest("a", again(request, Int.MaxValue))), ("too-large", "a source has at most 2147483647 revisions")))
  }}

  test("a head switch ends the unfinished jobs of older revisions superseded, under a new fence and out of the queue, but a Running one whose lease has not ended; Failed and Complete ones are not written; the new head's job waits since, and in the class of, the superseded Queued job before it") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val request = revision(identity(), 0, List("u1" -> "first question"))
    val first = storage.ingest("a", request); val id = first.sessionId
    val queued = jobOf(storage, first.jobId)
    // The first job waits since long ago, as bulk work.
    storage.writing(JobRows.queued(_, queued.copy(waitingSince = Some(JobWait.fromMillis(1000)), bulk = Some(true))))
    val second = storage.ingest("a", again(request, 1))
    val superseded = jobOf(storage, first.jobId)
    assertEquals(superseded, queued.copy(waitingSince = Some(JobWait.fromMillis(1000)), bulk = Some(true), state = JobState.Failed, error = Some(Jobs.supersededRevision), fence = queued.fence + 1))
    assert(deleted(fixture)("ch.jobq" -> first.jobId.toString) && state(fixture).contains("ch.jobq" -> second.jobId.toString))
    assertEquals(List("ch.job" -> first.jobId.toString, "ch.jobby" -> s"a/${first.jobId}", "ch.jobsrc" -> s"$id/${first.jobId}").map(state(fixture)(_)._1).distinct, List(JobRows.body(superseded)))
    val next = jobOf(storage, second.jobId)
    assertEquals((next.revision, next.state, next.waitingSince, next.bulk, next.fence), (2, JobState.Queued, Some(JobWait.fromMillis(1000)), Some(true), 0L))
    // Running under a lease that has not ended, as a claim leaves a job (slice A2): kept; its successor waits from now, as fresh work.
    val now = storage.reading(_.stamp)
    val leased = next.copy(state = JobState.Running, fence = 1L, attempts = 1, until = Some(ClickHouseJobTimes.fromMillis(now + 300000L)))
    storage.writing { view => JobRows.rows(leased).foreach(view.put); view.put(JobRows.queue(leased)) }
    val third = storage.ingest("a", again(request, 2))
    assertEquals(jobOf(storage, second.jobId), leased)
    val fresh = jobOf(storage, third.jobId)
    assert(fresh.waitingSince.exists(_ >= JobWait.fromMillis(now)) && fresh.bulk.contains(false), fresh.toString)
    // The lease ended: superseded by the next head; and the Queued third with it, whose place in the order the fourth takes.
    storage.writing { view => val ended = leased.copy(until = Some(ClickHouseJobTimes.fromMillis(now - 1L))); JobRows.rows(ended).foreach(view.put); view.put(JobRows.queue(ended)) }
    val untouched = (jobOf(storage, first.jobId), state(fixture)("ch.job" -> first.jobId.toString)._2)
    val fourth = storage.ingest("a", again(request, 3))
    assertEquals(List(second, third).map(receipt => { val job = jobOf(storage, receipt.jobId); (job.state, job.error, job.until) }), List.fill(2)((JobState.Failed, Some(Jobs.supersededRevision), Option.empty[Long])))
    assertEquals(jobOf(storage, second.jobId).fence, 2L)
    assertEquals(jobOf(storage, fourth.jobId).waitingSince, fresh.waitingSince)
    assertEquals((jobOf(storage, first.jobId), state(fixture)("ch.job" -> first.jobId.toString)._2), untouched, "a finished job is not written again")
    assertEquals(store(storage).queue.rows.map(row => (row.job.revision, row.job.state, row.head)).sortBy(_._1), List((1, JobState.Failed, 4), (2, JobState.Failed, 4), (3, JobState.Failed, 4), (4, JobState.Queued, 4)))
  }}

  test("the head switches in the block of its revision: every slot that holds a revision holds the source with that head, its description, the receipt and the job, and no other slot holds any of them; the stages a unit named take no more rows") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val of = identity()
    var taken = List.empty[StagedRevision]
    val requests = List(revision(of, 0, List("u1" -> "one")), revision(of, 1, List("u1" -> "one", "a1" -> "two")), revision(of, 2, List("u1" -> "changed")))
    val receipts = requests.map(request => storage.ingest("a", request, request, staged => taken = staged :: taken))
    val id = receipts.head.sessionId
    val rows = fixture.db.rows("SELECT seq, kind, key, n1 FROM control WHERE kind IN ('ch.rev', 'ch.src', 'ch.srcby', 'ch.receipt', 'ch.seg', 'ch.jobkey', 'ch.rawspan') ORDER BY seq, kind, key")
      .map(row => (row.whole("seq"), row.text("kind"), row.text("key"), row.whole("n1"))).groupBy(_._1).toList.sortBy(_._1).map(_._2)
    assertEquals(rows.size, 3, "three slots hold the rows of the three revisions")
    rows.zip(receipts).foreach { (slot, receipt) =>
      val number = f"${receipt.revision}%010d"
      assertEquals(slot.collect { case (_, "ch.rev", key, _) => key }, Vector(s"$id/$number"))
      assertEquals(slot.collect { case (_, "ch.src", key, head) => key -> head }, Vector(id.toString -> receipt.revision.toLong), "the head is switched in the revision's block")
      assertEquals(slot.collect { case (_, "ch.srcby", key, head) => key -> head }, Vector(s"a/$id" -> receipt.revision.toLong))
      assertEquals(slot.collect { case (_, "ch.receipt", key, _) => key }, Vector(s"$id/${receipt.requestId}"))
      assertEquals(slot.count(_._2 == ChronicleKinds.RawSpan.name), 1)
      assertEquals(slot.count(_._2 == "ch.seg"), 1); assertEquals(slot.count(_._2 == "ch.jobkey"), 1)
    }
    // A stage that a unit recorded is spent: no row can be added under a name that a committed row holds.
    assertEquals(taken.size, 3)
    val recordedStages = taken.flatMap(_.stages)
    assertEquals(recordedStages.map(_.id).toSet, named(fixture))
    recordedStages.foreach { stage =>
      val refused = intercept[IllegalArgumentException](stage.insert(Vector(StagedRow(99L, stage.table.columns.map(_ => StagedValue.Text("late"))))))
      assert(refused.getMessage.contains("the stage takes no more rows"), refused.getMessage)
    }
    assertEquals(stages(fixture), named(fixture))
  }}

  test("two engines on one database: an ingest whose unit read its head before another writer committed fails with the store's conflict-with-writer and leaves nothing, no source, no revision, no job, no row that names what it staged, no epoch moved; made again it is the source's first revision") { ClickHouseFixture { fixture =>
    val (engine, proxy) = fixture.proxied()
    val storage = started(fixture, engine)
    val other = started(fixture)
    val request = revision(identity(), 0, List("u1" -> "first question"))
    val before = (state(fixture), slots(fixture), storage.security(), storage.indexing())
    val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
    proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate))
    val (_, pending) = UploadHooks.started("ingest-beside-a-writer")(raised(storage.ingest("a", request)))
    // The block waits in the proxy: the unit has read its head and recorded its stages. Another writer commits meanwhile.
    Engines.await(parked)
    val foreign = other.ingest("b", revision(identity(), 0, List("o1" -> "another owner's session")))
    gate.countDown()
    // The refusal is the engine's own, the stores' common type: the class every caller makes a unit again for.
    val refusal = UploadHooks.outcome(pending)
    assert(refusal.isInstanceOf[ponygirls.storage.StorageFailure] && StoreUnits.refused(refusal), refusal.toString)
    assertEquals((StorageFailure.classOf(refusal), StorageFailure.code(refusal)), (Some(StorageFailureClass.ConflictWithWriter), Some("conflict-with-writer")))
    val left = state(fixture)
    assertEquals(left.keySet.filter((kind, key) => !before._1.contains(kind -> key)).map(_._1), Set("ch.source", "ch.producer", "ch.src", "ch.rev", "ch.seg", "ch.srcby", "ch.receipt", "ch.job", "ch.jobkey", "ch.jobq", "ch.jobby", "ch.jobsrc", ChronicleKinds.RawSpan.name))
    val fresh = left.keySet -- before._1.keySet
    assert(fresh.filter(_._1 == ChronicleKinds.RawSpan.name).forall(_._2.startsWith(ChronicleKinds.RawSpan.prefix(foreign.sessionId))))
    assert(!fresh.exists((kind, key) => Set("ch.source", "ch.srcby", "ch.jobby")(kind) && key.startsWith("a/")), "no new row is owner a's")
    assertEquals(fresh.collect { case ("ch.src", key) => key }, Set(foreign.sessionId.toString), "the one new source is the other writer's")
    assertEquals((slots(fixture), storage.security(), storage.indexing()), (before._2 + 1, before._3, before._4))
    assertEquals(storage.statuses("a", 0, 100), StatusResult(Nil, 0))
    // What the lost unit staged is in the tables, under stages that no row names.
    val unnamed = stages(fixture) -- named(fixture)
    assertEquals(unnamed.size, 5, "its messages, raw, records, fragments and metadata fragments")
    val receipt = storage.ingest("a", request)
    assertEquals((receipt.revision, proxy.unused), (1, 0))
    assertEquals(store(storage).headSnapshot("a", receipt.sessionId), request)
    assertEquals(stages(fixture) -- named(fixture), unnamed, "the ingest made again staged its rows anew")
    // The same loss under the repeat that a route makes of a refused unit (Http.written; StoreUnits): the request's unit
    // is made again from its first read, once, and the caller is answered the receipt as if nothing had been refused.
    val next = revision(identity(), 0, List("u1" -> "a session that a route would take"))
    val (parkedAgain, gateAgain) = (new CountDownLatch(1), new CountDownLatch(1))
    proxy.arm(FaultProxy.commit, Fault.Pause(parkedAgain, gateAgain))
    val repeats = new java.util.concurrent.atomic.AtomicInteger(0)
    val (_, routed) = UploadHooks.started("ingest-as-a-route-makes-it") {
      import cats.effect.unsafe.implicits.global
      StoreUnits.unrefused(StoreUnits.Repeats.production, _ => cats.effect.IO { repeats.incrementAndGet(); () })(cats.effect.IO.blocking(storage.ingest("a", next))).unsafeRunSync()
    }
    Engines.await(parkedAgain)
    other.ingest("b", revision(identity(), 0, List("o2" -> "the other writer again")))
    gateAgain.countDown()
    val answered = UploadHooks.outcome(routed)
    assertEquals((answered.revision, repeats.get, proxy.unused), (1, 1, 0))
    assertEquals(store(storage).headSnapshot("a", answered.sessionId), next)
    assertEquals((stages(fixture) -- named(fixture)).size, 10, "the refused try's five stages stay unnamed beside the first loss's")
  }}

  // Real time: the unit's duration of the one engine whose commit goes into doubt, given short through that engine's
  // configuration, while the server is away.
  test("an ingest whose block landed while its answer was lost, the server away beyond the unit's deadline, is told an unknown outcome; once the server is back the head is the new revision, whole, and the request made again answers the receipt of the first") { ClickHouseFixture { fixture =>
    val steady = started(fixture)
    val (engine, proxy) = fixture.proxied(Engines.Units.copy(duration = 2.seconds))
    val storage = started(fixture, engine)
    val request = revision(identity(), 0, List("u1" -> "first question", "a1" -> "its answer"))
    val before = slots(fixture)
    val killed = new CountDownLatch(1)
    proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { fixture.db.server.kill(); killed.countDown() }))
    val (_, pending) = UploadHooks.started("ingest-in-doubt")(failure(storage.ingest("a", request)))
    Engines.await(killed)
    assertEquals(UploadHooks.outcome(pending), (Some(StorageFailureClass.OutcomeUnknown), Some("outcome-unknown")))
    fixture.db.server.start()
    val receipt = storage.ingest("a", request)
    assertEquals((receipt.revision, slots(fixture), proxy.unused), (1, before + 1, 0))
    assertEquals(store(steady).headSnapshot("a", receipt.sessionId), request)
    assertEquals(steady.statuses("a", 0, 100).jobs.map(job => (job.id, job.revision, job.state)), List((receipt.jobId, 1, JobState.Queued)))
    assertEquals(named(fixture), stages(fixture))
  }}

  test("the server is killed after an ingest's rows were staged and before its block reaches it: the store is unavailable to the ingest and nothing of it exists but staged rows that no row names; the next read sees no source, and the request made again is the first revision, whole") { ClickHouseFixture { fixture =>
    val (engine, proxy) = fixture.proxied()
    val storage = started(fixture, engine)
    val request = revision(identity(), 0, List("u1" -> "first question"))
    val before = (state(fixture), slots(fixture))
    val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
    proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate))
    val (_, pending) = UploadHooks.started("ingest-before-its-block")(failure(storage.ingest("a", request)))
    // The block waits in the proxy: every staged INSERT was acknowledged before it was sent.
    Engines.await(parked); fixture.db.server.kill(); gate.countDown(); fixture.db.server.start()
    assertEquals(UploadHooks.outcome(pending), (Some(StorageFailureClass.Unavailable), Some("store-unavailable")))
    assertEquals((state(fixture), slots(fixture), named(fixture)), (before._1, before._2, Set.empty[String]))
    assertEquals(stages(fixture).size, 5, "the staged rows are in their tables")
    assertEquals(storage.statuses("a", 0, 100), StatusResult(Nil, 0))
    val receipt = storage.ingest("a", request)
    assertEquals((receipt.revision, slots(fixture), proxy.unused), (1, before._2 + 1, 0))
    assertEquals(store(storage).headSnapshot("a", receipt.sessionId), request)
    assertEquals(storage.ingest("a", request), receipt)
  }}

  test("a unit is one block within the engine's bound: an ingest whose envelope does not fit it fails with the store's unit-too-large and leaves nothing, whatever its messages and raw files hold; the same content under short metadata is stored") { ClickHouseFixture { fixture =>
    started(fixture)
    // A second writer whose blocks hold 24,000 bytes by the engine's measure; production's hold 256 MiB.
    val storage = started(fixture, fixture.engine(Engines.Units.copy(bytes = 24000L)))
    val content = revision(identity(), 0, (0 until 200).map(index => s"m$index" -> ("text " * 400)).toList)
    val before = (state(fixture), slots(fixture))
    // Four legal 8 KiB values are enough to exceed the 24,000-byte block without a single oversized title.
    val metadataBytes = 8192
    val wide = content.metadata.copy(title = "t" * metadataBytes, project = Some("p" * metadataBytes),
      model = Some("m" * metadataBytes), gitBranch = Some("b" * metadataBytes))
    assertEquals(failure(storage.ingest("a", content.copy(metadata = wide))), (Some(StorageFailureClass.UnitTooLarge), Some("unit-too-large")))
    assertEquals((state(fixture), slots(fixture), named(fixture)), (before._1, before._2, Set.empty[String]))
    val receipt = storage.ingest("a", content)
    assertEquals(store(storage).headSnapshot("a", receipt.sessionId), content, "400 KiB of messages and as much raw are no part of the block")
  }}

  test("what an ingest costs: admission, the staged statements, the block and its read-back; job reads follow admission and a repeat needs none") { ClickHouseFixture { fixture =>
    val (storage, wire) = recorded(fixture)
    val of = identity()
    val first = revision(of, 0, List("u1" -> "first question"))
    val large = { val base = revision(identity(), 0, (0 until 10000).map(index => s"m$index" -> (s"message $index " + "lorem ipsum " * 27)).toList); base }
    // The unit that writes records the revision's stages: the first time it does, it reads the stage floor of its head,
    // the engine's own row. And the stages are opened outside a unit, in one staging call: the engine reads the
    // server's clock once, for the ids of all of them, where the call opens its first.
    val opens = List("opening read", "several reads")
    // The fixture calls the bounded job projection (unlike the old SELECT body) “costs of jobs”.
    val jobs = List("statement: costs of jobs", ClickHouseFixture.Floor)
    val publish = List("key of engine.floor", "block", "read-back")
    val unit = opens ++ publish
    val content = List(ClickHouseFixture.Clock, "staged ch_messages", "staged ch_raw", "staged ch_records", "staged ch_fragments")
    val costs = List(
      "ingest, a source's first revision" -> (() => { storage.ingest("a", first); () }, List("opening read", "several reads") ++ content ++ List("staged ch_fragments") ++ unit),
      "ingest, a revision that extends its head" -> (() => { storage.ingest("a", revision(of, 1, List("u1" -> "first question", "a1" -> "an answer"))); () }, List("opening read", "several reads", "several reads") ++ jobs ++ content ++ opens ++ jobs ++ publish),
      "ingest, a revision that replaces its head, other metadata" -> (() => { val next = revision(of, 2, List("u1" -> "another question")); storage.ingest("a", next.copy(metadata = next.metadata.copy(title = "another title"))); () },
        List("opening read", "several reads", "several reads") ++ jobs ++ content ++ List("staged ch_fragments") ++ opens ++ jobs ++ publish),
      "ingest, a repeat" -> (() => { storage.ingest("a", first); () }, List("opening read", "several reads", "several reads")),
      "ingest, 10,000 messages and 4 MiB of raw in a request of 8 MiB" -> (() => { storage.ingest("b", large); () },
        List("opening read", "several reads", ClickHouseFixture.Clock, "staged ch_messages", "staged ch_messages", "staged ch_raw", "staged ch_records", "staged ch_fragments", "staged ch_fragments") ++ unit))
    costs.foreach { case (what, (work, expected)) =>
      val at = load
      val (statements, milliseconds) = timed(sent(wire)(work()))
      println(s"chronicle-clickhouse cost: $what: ${statements.size}: ${statements.mkString(", ")}")
      println(s"chronicle-clickhouse time: $what: $milliseconds ms (one run; load $at)")
      assertEquals(statements, expected, what)
    }
    val request = Wire.encode(IngestRequest.codecJson, large).noSpaces.getBytes(UTF_8).length
    assert(large.files.head.content.getBytes(UTF_8).length <= config.maxFileBytes && request <= config.maxBodyBytes && request > 7 * 1024 * 1024, s"the large request is of $request bytes")
  }}

  test("the store keeps no revision that its reads could not return: a request whose revision's row would measure more than a sixth of the engine's answer bound is refused whole, as a unit too large, before anything is staged; one at the bound is stored, and its reads, the next revision, a stale expectation and a repeat answer as the port says, the row read by itself where it is too large to come with others") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val storage = started(fixture, engine, config.copy(maxBodyBytes = 32 * 1024 * 1024))
    val limit = fixture.limits.rowBytes
    assertEquals(limit, (64L * 1024 * 1024 - 512) / 6); assertEquals(limit, 11184725L)
    // With short file paths, metadata can no longer put this row over the store's bound.
    // Saturate all eight fields, the tags and every source identity string. Display NULs take seven JSON bytes
    // after projection and escaping; workdir, tags and identity use other controls for six JSON bytes per unit.
    val metadataBytes = 8192
    val display = "\u0000" * metadataBytes
    val workdir = "\u0001" * metadataBytes
    val (identityUnits, tagCount, tagUnits) = (256, 32, 128)
    val identityText = "\u0001" * identityUnits
    val of = SourceIdentity(identityText, identityText, SourceFormat.Historian, identityText, Some(identityText))
    val metadata = Metadata(title = display, project = Some(display), workdir = Some(workdir), gitRemote = Some(display),
      gitBranch = Some(display), gitCommit = Some(display), producer = display, model = Some(display),
      startedAt = Some("2026-01-01T00:00:00.123456789+00:00:01"), endedAt = Some("+1000000000-01-01T00:00:00.123456789+00:00:01"),
      tags = List.fill(tagCount)("\u0001" * tagUnits))
    val saturated = revision(of, 0, List("u1" -> "first question")).copy(metadata = metadata)
    val projected = SnapshotProjection(saturated)
    val largestRowBytes = Measure.of(RevRow.row(RevRow.largest(projected)))
    assertEquals(largestRowBytes, 483345L)
    assert(largestRowBytes < limit)
    val saturatedId = storage.ingest("a", saturated).sessionId
    assert(Measure.of(RevRow.row(revisionOf(storage, saturatedId, 1))) <= largestRowBytes)
    val base = revision(identity(), 0, List("u1" -> "first question"))
    def withPath(request: IngestRequest, bytes: Int): IngestRequest =
      request.copy(files = request.files.map(_.copy(path = "x" * bytes)))
    // A legal ASCII file path can still fill the row: each character adds exactly one byte to its JSON body.
    val room = (limit - Measure.of(RevRow.row(RevRow.largest(withPath(base, 0))))).toInt
    val (largest, beyond) = (withPath(base, room), withPath(base, room + 1))
    assertEquals(Measure.of(RevRow.row(RevRow.largest(largest))), limit)
    val before = (state(fixture), slots(fixture), stages(fixture))
    val refusal = sent(wire) {
      val refused = raised(storage.ingest("a", beyond))
      assertEquals((StorageFailure.classOf(refused), StorageFailure.state(refused), StorageFailure.code(refused)), (Some(StorageFailureClass.UnitTooLarge), Some("revision-row"), Some("unit-too-large")))
    }
    assertEquals(refusal, List("opening read", "several reads"), "decided in the unit that reads, before any staged INSERT")
    assertEquals((state(fixture), slots(fixture), stages(fixture)), before)
    val at = load
    val (receipt, stored) = timed(storage.ingest("a", largest))
    println(s"chronicle-clickhouse time: ingest, a revision's row at the store's bound of $limit bytes: $stored ms (one run; load $at)")
    val id = receipt.sessionId; val pinned = ContentView(1, None)
    val storedRevision = revisionOf(storage, id, 1)
    assert(storedRevision.files.head.path == largest.files.head.path)
    val row = RevRow.row(storedRevision)
    assert(Measure.of(row) <= limit && Measure.of(row) > limit - 1024, s"the stored row measures ${Measure.of(row)}")
    // The row is too large to come with the source's rows in one statement: the engine says so, and it is read by itself.
    val refused = storage.reading { view =>
      try { view.getAll(Vector(row.kind -> row.key, SrcRow.kind.name -> SrcRow.kind.key(id)), Nil); fail("the engine answered rows beyond its bound") }
      catch { case large: ponygirls.clickhouse.AnswerTooLarge => (large.measured, large.most) }
    }
    assertEquals(refused, (Measure.of(row) + Measure.of(SrcRow.row(source(storage, id))), limit), "the engine's measure of the rows is this storage's")
    val (statements, read) = timed(sent(wire) { assertEquals(storage.readSession("a", id, Some(pinned)).session.metadata, largest.metadata); () })
    println(s"chronicle-clickhouse time: readSession, a pinned view of that revision: $read ms (one run; load $at)")
    assertEquals(statements, List("opening read", "several reads", "key of ch.rev", "opening read"))
    assertEquals(storage.session("a", id).metadata, largest.metadata)
    assertEquals(storage.readSession("a", id, None, ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = () })).session.metadata, storage.session("a", id).metadata)
    assertEquals(storage.messages("a", id, 0, 100, Some(pinned)).messages, largest.messages)
    assertEquals(storage.locateMessage("a", id, pinned, "u1"), MessageLocation(pinned, 0, 1))
    assertEquals(storage.pageChunks("a", id, 0, 100, Some(pinned)), ChunksResult(Nil, 0, 0, pinned))
    // A reader who may not read the source is told so, whatever the revision's size.
    List("b", "unknown-user").foreach(reader => assertEquals(code(storage.readSession(reader, id, Some(pinned))), ("not-found", "session not found")))
    // The next revision extends it; a stale expectation is a conflict; a repeat answers its first receipt.
    val next = withPath(revision(base.source, 1, List("u1" -> "first question", "a1" -> "an answer")), room)
    val second = storage.ingest("a", next)
    assertEquals((second.sessionId, second.revision, revisionOf(storage, id, 2).epoch), (id, 2, revisionOf(storage, id, 1).epoch))
    assertEquals(code(storage.ingest("a", again(largest, 1))), ("conflict", "expected revision mismatch; current=2"))
    assertEquals((storage.ingest("a", largest), storage.ingest("a", next)), (receipt, second))
    assertEquals(store(storage).headSnapshot("a", id), next)
    assertEquals(named(fixture), stages(fixture))
  }}

  test("a row that the server would not take as one staged row refuses its request whole, as a unit too large, before any row is staged: a message by its value and its fold as they travel, a raw line by its content") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    started(fixture, engine)
    assertEquals(fixture.limits.stagedRowBytes, 536870912L - 4096L, "the server's bound of a JSON object, less the room of a row's own columns")
    // A storage whose staged rows travel in 100,000 bytes at the most.
    val storage = fixture.storage(engine, config, fixture.limits.copy(stagedRowBytes = 100000L))
    val before = (state(fixture), slots(fixture), stages(fixture))
    def tooLarge(request: IngestRequest, what: String): Unit = {
      val refused = raised(storage.ingest("a", request))
      assertEquals((StorageFailure.classOf(refused), StorageFailure.state(refused)), (Some(StorageFailureClass.UnitTooLarge), Some("staged-row")), what)
      assertEquals((state(fixture), slots(fixture), stages(fixture)), before, what)
    }
    def texts(values: String*): IngestRequest = Fixtures.snapshot().copy(messages = values.toList.zipWithIndex.map((text, index) => Message(s"m$index", None, "user", text, None, 2)))
    // A control character travels in seven bytes in a message's value and in six in its fold; a letter in one in each.
    tooLarge(texts("short", "\u0001" * 8000), "8,000 control characters are 104,000 bytes of a row")
    tooLarge(texts("x" * 50001), "50,001 letters are 100,002 bytes and more of a row")
    // A message is measured by its stored value, whichever of its fields is long: no rule of a request bounds a timestamp.
    def stamped(timestamp: String): IngestRequest = { val short = texts("short"); short.copy(messages = short.messages.map(_.copy(timestamp = Some(timestamp)))) }
    tooLarge(stamped("9" * 100001), "a short text under a timestamp of 100,001 digits is more than 100,000 bytes of a row")
    tooLarge(stamped("\u0001" * 15000), "a timestamp of 15,000 control characters travels in 105,000 bytes")
    assertEquals(storage.messages("a", storage.ingest("a", texts("short", "\u0001" * 7000, "x" * 49000)).sessionId, 0, 100, None).messages.map(_.text.length), List(5, 7000, 49000))
    assertEquals(storage.messages("a", storage.ingest("a", stamped("9" * 99000)).sessionId, 0, 100, None).messages.map(_.timestamp.map(_.length)), List(Some(99000)))
    // A raw record of 30,000 escaped quotes, which is no message, travels in four bytes for each of them.
    val short = revision(identity(), 0, List("q" -> "short"))
    val long = file("session.jsonl", List(header, line("q", "short"), line("extra", "\"" * 30000)))
    val quoted = short.copy(files = List(long), digest = long.sha256)
    assert(quoted.files.head.content.length < 70000 && Measure.json(quoted.files.head.content) > 120000)
    val after = (state(fixture), slots(fixture), stages(fixture))
    val refused = raised(storage.ingest("a", quoted))
    assertEquals((StorageFailure.classOf(refused), StorageFailure.state(refused), state(fixture), slots(fixture), stages(fixture)), (Some(StorageFailureClass.UnitTooLarge), Some("staged-row"), after._1, after._2, after._3))
    // The bytes a text travels in, as the engine's JSON writes it.
    List("" -> 2L, "plain" -> 7L, "\"\\" -> 6L, "\b\t\n\f\r" -> 12L, "\u0001\u001f" -> 14L, "\u007f\u0085" -> 14L, "é\u07ff" -> 6L, "\u0800界" -> 8L, "😀" -> 6L)
      .foreach((text, bytes) => assertEquals((Measure.json(text), io.circe.Json.fromString(text).noSpaces.getBytes(UTF_8).length.toLong), (bytes, bytes), text.map(_.toInt).mkString(" ")))
  }}

  test("a storage's limits are its engine's, stated from the configuration the engine was opened with: on an engine whose client accepts smaller answers a request is refused by that engine's bound of a row, and one at the bound is stored, read and extended; a storage given the limits of another engine keeps a revision that its own engine cannot return") { ClickHouseFixture { fixture =>
    // Production's: the engine's answer bound and its bound of a statement, the 5 seconds of an admitted read's
    // statement and the server's bound of a staged row. The suites' engines have production's two.
    val production = StorageLimits.of(EngineConfig.production(fixture.db.endpoint))
    assertEquals(production, StorageLimits(64L * 1024 * 1024, 20.seconds, 5.seconds, 536870912L - 4096L, UnitLimits.MaxRows, UnitLimits.MaxBytes))
    assertEquals(fixture.limits, production)
    // On an engine of 64 KiB answers, a legal envelope can still meet the row bound or exceed it by a byte.
    val answerBytes = 64L * 1024
    val (engine, limits) = fixture.configured(_.copy(maxAnswerBytes = answerBytes))
    assertEquals((limits.answerBytes, limits.rowBytes, limits.copy(answerBytes = production.answerBytes)), (answerBytes, 10837L, production))
    val storage = fixture.storage(engine, config, limits)
    storage.start(declared(), _ => ())
    val metadataBytes = 8192
    def filled(request: IngestRequest, characters: Int): IngestRequest =
      request.copy(metadata = request.metadata.copy(title = "t" * metadataBytes, project = Some("p" * characters)))
    val base = revision(identity(), 0, List("u1" -> "first question"))
    val room = (limits.rowBytes - Measure.of(RevRow.row(RevRow.largest(filled(base, 0))))).toInt
    val before = (state(fixture), slots(fixture), stages(fixture))
    assertEquals(failure(storage.ingest("a", filled(base, room + 1))), (Some(StorageFailureClass.UnitTooLarge), Some("revision-row")))
    assertEquals((state(fixture), slots(fixture), stages(fixture)), before)
    val id = storage.ingest("a", filled(base, room)).sessionId
    assertEquals(storage.readSession("a", id, None).session.metadata.project, Some("p" * room))
    val next = filled(revision(base.source, 1, List("u1" -> "first question", "a1" -> "an answer")), room)
    assertEquals((storage.ingest("a", next).revision, store(storage).headSnapshot("a", id)), (2, next))
    // With production's limits wired to this smaller engine, two legal 8 KiB fields that escape to 96 KiB
    // are kept but exceed even the client's answer bound. Under this engine's own limits they are refused.
    val mistaken = fixture.storage(engine, config, production)
    val other = revision(identity(), 0, List("u1" -> "first question"))
    val escaped = "\u0001" * metadataBytes
    val large = other.copy(metadata = other.metadata.copy(title = escaped, project = Some(escaped)))
    val kept = mistaken.ingest("a", large)
    val away = (Some(StorageFailureClass.Unavailable), Some("store-unavailable"))
    assertEquals((failure(mistaken.readSession("a", kept.sessionId, None)), failure(storage.readSession("a", kept.sessionId, None)), failure(mistaken.ingest("a", again(large, 1)))), (away, away, away))
    assertEquals(failure(storage.ingest("a", large.copy(requestId = UUID.randomUUID(), source = identity()))), (Some(StorageFailureClass.UnitTooLarge), Some("revision-row")))
  }}

  test("two ingests of one source that read one head, from two engines: the one whose block comes second is refused for the other writer and, made again as a route makes a request's unit, answers as the port says of the head that is there: a conflict for another request, the first receipt for the same one; so for a source's first revision, staged under two ids") { ClickHouseFixture { fixture =>
    val (engine, proxy) = fixture.proxied()
    val storage = started(fixture, engine)
    val other = started(fixture)
    /** `mine`, through the engine behind the proxy and under the route's repeat, its first block held while `theirs`
      * commits through the other engine: what `mine` answers in the end, and how often it was made again. */
    def racing(mine: => IngestReceipt)(theirs: => Any): (Either[(String, String), IngestReceipt], Int) = {
      import cats.effect.unsafe.implicits.global
      val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
      proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate))
      val repeats = new java.util.concurrent.atomic.AtomicInteger(0)
      val (_, pending) = UploadHooks.started("racing-ingest") {
        try Right(StoreUnits.unrefused(StoreUnits.Repeats.production, _ => cats.effect.IO { repeats.incrementAndGet(); () })(cats.effect.IO.blocking(mine)).unsafeRunSync())
        catch { case refused: DomainError => Left(refused.code -> refused.detail) }
      }
      Engines.await(parked); theirs; gate.countDown()
      (UploadHooks.outcome(pending), repeats.get)
    }
    val of = identity()
    // A source's first revision by two requests: each staged its rows under an id of its own; one source is there.
    val first = revision(of, 0, List("u1" -> "one"))
    val rival = again(first, 0)
    var won = Option.empty[IngestReceipt]
    assertEquals(racing(storage.ingest("a", first)) { won = Some(other.ingest("a", rival)) }, (Left("conflict" -> "expected revision mismatch; current=1"), 1))
    val id = won.get.sessionId
    assertEquals((won.get.revision, state(fixture).keySet.count(_._1 == "ch.source"), state(fixture).keySet.count(_._1 == "ch.src")), (1, 1, 1))
    // The same request from both: the second answers the first's receipt, and the revision is there once.
    val second = revision(of, 1, List("u1" -> "one", "a1" -> "two"))
    var theirs = Option.empty[IngestReceipt]
    val repeated = racing(storage.ingest("a", second)) { theirs = Some(other.ingest("a", second)) }
    assertEquals(repeated, (Right(theirs.get), 1))
    assertEquals((theirs.get.revision, state(fixture).keySet.count(_._1 == "ch.rev"), storage.statuses("a", 0, 100).total), (2, 2, 2))
    // Two requests for the revision after the same head: one is the head, the other a conflict.
    val third = revision(of, 2, List("u1" -> "one", "a1" -> "two", "u2" -> "three"))
    assertEquals(racing(storage.ingest("a", again(second, 2))) { other.ingest("a", third); () }, (Left("conflict" -> "expected revision mismatch; current=3"), 1))
    assertEquals((store(storage).headSnapshot("a", id), state(fixture).keySet.count(_._1 == "ch.rev"), proxy.unused), (third, 3, 0))
    // What the three refused units staged is under stages that no row names; every named stage holds rows.
    assert(named(fixture).subsetOf(stages(fixture)) && (stages(fixture) -- named(fixture)).nonEmpty)
  }}

  test("a head switch of a source with a long history reads the jobs it changes, not every job the source ever had: beyond a page of the source's jobs the unit asks for the unfinished ones by their state") { ClickHouseFixture { fixture =>
    val (storage, wire) = recorded(fixture)
    val request = revision(identity(), 0, List("u1" -> "first question"))
    val first = storage.ingest("a", request); val id = first.sessionId
    val queued = jobOf(storage, first.jobId)
    // Seventy finished jobs of the source, as seventy earlier revisions leave them, and one that a claim still holds.
    val finished = (1 to 70).map(number => queued.copy(id = UUID.randomUUID(), state = if (number % 2 == 0) JobState.Complete else JobState.Failed, error = Option.when(number % 2 != 0)("model-http")))
    val leased = queued.copy(id = UUID.randomUUID(), state = JobState.Running, fence = 3L, attempts = 1, until = Some(ClickHouseJobTimes.fromMillis(storage.reading(_.stamp) + 300000L)))
    storage.writing { view => finished.foreach(job => JobRows.rows(job).foreach(view.put)); JobRows.rows(leased).foreach(view.put); view.put(JobRows.queue(leased)) }
    assert(finished.size + 2 > Ingest.JobPage)
    val before = slots(fixture)
    var second = Option.empty[IngestReceipt]
    // The same content as the next revision stages nothing: the statements are the two units'.
    assertEquals(sent(wire) { second = Some(storage.ingest("a", again(request, 1))) },
      List("opening read", "several reads", "several reads", "opening read", "several reads", "statement: costs of jobs", ClickHouseFixture.Floor, "block", "read-back"))
    assertEquals((jobOf(storage, first.jobId).state, jobOf(storage, first.jobId).error, jobOf(storage, leased.id), jobOf(storage, second.get.jobId).state),
      (JobState.Failed, Some(Jobs.supersededRevision), leased, JobState.Queued))
    assertEquals(block(fixture, before + 1).view.mapValues(_.size).toMap, Map("ch.rev" -> 1, "ch.src" -> 1, "ch.srcby" -> 1, "ch.receipt" -> 1, "ch.job" -> 2, "ch.jobby" -> 2, "ch.jobsrc" -> 2,
      "ch.jobkey" -> 1, "ch.jobq" -> 2), "the new job, the superseded one, and no finished job")
    assertEquals(finished.map(job => jobOf(storage, job.id)), finished)
  }}

  // The unit's second decision, on one engine. An ingest reads in a first unit and stages outside any unit; in one
  // process the engine orders the units of two ingests of a source and refuses neither. So what the first unit read
  // decides nothing: these cases change the state between an ingest's staging and its unit, through the hook that
  // `ClickHouseStorage.ingest` calls there, and hold what the unit then answers at its own head.
  /** An ingest that was overtaken: what it answered, what it had staged, the state and the log as the other left them,
    * and the statements of its unit. */
  private final case class Overtaken(answer: Either[(String, String), IngestReceipt], staged: StagedRevision, left: (Map[(String, String), (String, Long)], Long), unit: List[String])
  /** `owner`'s ingest of `request`, with `meanwhile` run between its staging and its unit, in the one process. */
  private def overtaken(fixture: ClickHouseFixture, storage: ClickHouseStorage, wire: RecordingWire, owner: String, request: IngestRequest)(meanwhile: => Unit): Overtaken = {
    var staged = Option.empty[StagedRevision]
    var left = Option.empty[(Map[(String, String), (String, Long)], Long)]
    var before = 0
    val answer = try Right(storage.ingest(owner, request, request, { rows => staged = Some(rows); meanwhile; left = Some((state(fixture), slots(fixture))); before = wire.requests.size }))
      catch { case refused: DomainError => Left(refused.code -> refused.detail) }
    Overtaken(answer, staged.get, left.get, wire.requests.drop(before).map(ClickHouseFixture.named))
  }
  /** What an overtaken ingest leaves: the state and the log as the other left them, and what it staged under stages that
    * hold its rows and that no row names. Its unit read at its own head and sent no block. */
  private def asTheOtherLeftIt(fixture: ClickHouseFixture, lost: Overtaken, unit: List[String] = List("opening read", "several reads")): Unit = {
    assertEquals((state(fixture), slots(fixture)), lost.left, "the state and the log are as the other left them")
    val own = lost.staged.stages.map(_.id).toSet
    assert(own.nonEmpty && own.subsetOf(stages(fixture)), s"the overtaken ingest staged rows under $own")
    assertEquals(own.intersect(named(fixture)), Set.empty[String], "no row names what the overtaken ingest staged")
    assertEquals(lost.unit, unit, "the unit read at its own head and sent no block")
  }
  /** How many rows of `kind` the state holds. */
  private def rowsOf(fixture: ClickHouseFixture, kind: String): Int = state(fixture).keySet.count(_._1 == kind)

  test("an ingest whose request another ingest stored between its staging and its unit, in one process, answers that ingest's receipt: the unit decides again at its own head, and the revision is there once") { ClickHouseFixture { fixture =>
    val (storage, wire) = recorded(fixture)
    val of = identity()
    val id = storage.ingest("a", revision(of, 0, List("u1" -> "one"))).sessionId
    val next = revision(of, 1, List("u1" -> "one", "a1" -> "two"))
    var won = Option.empty[IngestReceipt]
    val lost = overtaken(fixture, storage, wire, "a", next) { won = Some(storage.ingest("a", next)) }
    assertEquals((won.get.sessionId, won.get.revision), (id, 2))
    assertEquals(lost.answer, Right(won.get), "the receipt of the ingest that stored the request, not one of its own")
    asTheOtherLeftIt(fixture, lost)
    assertEquals((rowsOf(fixture, "ch.rev"), rowsOf(fixture, "ch.receipt"), storage.statuses("a", 0, 100).total), (2, 2, 2))
    assertEquals(store(storage).headSnapshot("a", id), next)
    assertEquals(storage.ingest("a", next), won.get, "and so answers every later repeat")
  }}

  test("an ingest whose source another request advanced between its staging and its unit, in one process, is a conflict that names the new head, and the head is the other request's revision") { ClickHouseFixture { fixture =>
    val (storage, wire) = recorded(fixture)
    val of = identity()
    val id = storage.ingest("a", revision(of, 0, List("u1" -> "one"))).sessionId
    val next = revision(of, 1, List("u1" -> "one", "a1" -> "two"))
    val rival = revision(of, 1, List("u1" -> "one", "a1" -> "another answer"))
    var won = Option.empty[IngestReceipt]
    val lost = overtaken(fixture, storage, wire, "a", next) { won = Some(storage.ingest("a", rival)) }
    assertEquals((won.get.sessionId, won.get.revision), (id, 2))
    assertEquals(lost.answer, Left("conflict" -> "expected revision mismatch; current=2"))
    asTheOtherLeftIt(fixture, lost)
    assertEquals((rowsOf(fixture, "ch.rev"), rowsOf(fixture, "ch.receipt"), storage.statuses("a", 0, 100).total), (2, 2, 2))
    assertEquals(store(storage).headSnapshot("a", id), rival)
    // The same content under another request id is no repeat either: a conflict, as for any request after a head that moved.
    val third = revision(of, 2, List("u1" -> "one", "a1" -> "another answer", "u2" -> "three"))
    val relabelled = overtaken(fixture, storage, wire, "a", third) { storage.ingest("a", again(third, 2)); () }
    assertEquals(relabelled.answer, Left("conflict" -> "expected revision mismatch; current=3"))
    asTheOtherLeftIt(fixture, relabelled)
    assertEquals(rowsOf(fixture, "ch.rev"), 3)
  }}

  test("a source's first revision by two requests, the second stored between the first's staging and its unit, in one process: the source key names one source, the other's, and the overtaken request is a conflict; the same request from both answers the one receipt") { ClickHouseFixture { fixture =>
    val (storage, wire) = recorded(fixture)
    val of = identity()
    val mine = revision(of, 0, List("u1" -> "one"))
    val rival = revision(of, 0, List("u1" -> "another first message"))
    var won = Option.empty[IngestReceipt]
    val lost = overtaken(fixture, storage, wire, "a", mine) { won = Some(storage.ingest("a", rival)) }
    // The unit asked for the rows of the source it had staged under, found the key naming another, and read that one's.
    val unit = List("opening read", "several reads", "several reads")
    assertEquals(lost.answer, Left("conflict" -> "expected revision mismatch; current=1"))
    asTheOtherLeftIt(fixture, lost, unit)
    assertNotEquals(lost.staged.source, won.get.sessionId, "each staged its rows under an id of its own")
    assertEquals((rowsOf(fixture, "ch.source"), rowsOf(fixture, "ch.src"), rowsOf(fixture, "ch.rev"), rowsOf(fixture, "ch.receipt")), (1, 1, 1, 1))
    assertEquals(state(fixture).collect { case (("ch.source", _), (body, _)) => body }.toList, List(won.get.sessionId.toString), "the source key names the source that was stored")
    assertEquals((source(storage, won.get.sessionId).head, store(storage).headSnapshot("a", won.get.sessionId)), (1, rival))
    // The same request from both: the one whose unit comes second answers the first's receipt.
    val same = revision(identity(), 0, List("u1" -> "one"))
    var first = Option.empty[IngestReceipt]
    val repeated = overtaken(fixture, storage, wire, "a", same) { first = Some(storage.ingest("a", same)) }
    assertEquals(repeated.answer, Right(first.get))
    asTheOtherLeftIt(fixture, repeated, unit)
    assertEquals((rowsOf(fixture, "ch.source"), rowsOf(fixture, "ch.src"), rowsOf(fixture, "ch.rev"), rowsOf(fixture, "ch.receipt")), (2, 2, 2, 2))
  }}

  test("an ingest whose owner was disabled between its staging and its unit is unauthorized and puts nothing; with the owner enabled the request made again is the next revision") { ClickHouseFixture { fixture =>
    val (storage, wire) = recorded(fixture)
    val of = identity()
    val id = storage.ingest("a", revision(of, 0, List("u1" -> "one"))).sessionId
    val next = revision(of, 1, List("u1" -> "one", "a1" -> "two"))
    val epoch = storage.security()
    val lost = overtaken(fixture, storage, wire, "a", next) { storage.writing(Users.enable(_, "a", false)) }
    assertEquals(lost.answer, Left("unauthorized" -> "owner disabled"))
    asTheOtherLeftIt(fixture, lost)
    assertEquals((source(storage, id).head, rowsOf(fixture, "ch.rev"), storage.security()), (1, 1, epoch + 1))
    // So for a source's first revision.
    val fresh = overtaken(fixture, storage, wire, "b", revision(identity(), 0, List("u1" -> "one"))) { storage.writing(Users.enable(_, "b", false)) }
    assertEquals(fresh.answer, Left("unauthorized" -> "owner disabled"))
    asTheOtherLeftIt(fixture, fresh)
    assertEquals((rowsOf(fixture, "ch.source"), rowsOf(fixture, "ch.src")), (1, 1))
    storage.writing(Users.enable(_, "a", true))
    val receipt = storage.ingest("a", next)
    assertEquals((receipt.sessionId, receipt.revision, store(storage).headSnapshot("a", id)), (id, 2, next))
  }}

  test("an ingest whose source was purged between its staging and its unit is gone and puts nothing: the source stays purged, at the head it had") { ClickHouseFixture { fixture =>
    val (storage, wire) = recorded(fixture)
    val of = identity()
    val id = storage.ingest("a", revision(of, 0, List("u1" -> "one"))).sessionId
    val next = revision(of, 1, List("u1" -> "one", "a1" -> "two"))
    // A purged source, as the owner's purge leaves its row (slice A5).
    val live = source(storage, id)
    val lost = overtaken(fixture, storage, wire, "a", next) { storage.writing(_.put(SrcRow.row(live.copy(tombstone = true)))) }
    assertEquals(lost.answer, Left("gone" -> "source purged; use a new collector namespace to restore"))
    asTheOtherLeftIt(fixture, lost)
    assertEquals((source(storage, id), rowsOf(fixture, "ch.rev"), rowsOf(fixture, "ch.receipt")), (live.copy(tombstone = true), 1, 1))
  }}
}
