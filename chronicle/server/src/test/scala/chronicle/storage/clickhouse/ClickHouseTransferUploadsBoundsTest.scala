package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.{EpochWriter, MessageChain, PostgresLifecycle, ResumableSha256, UploadFixtures, UploadPolicy, Uploads, Wire}
import chronicle.api.{Message, UploadOpen}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.lang.management.ManagementFactory
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{Engines, RuntimeInventory}

final class ClickHouseTransferUploadsBoundsTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound
  import ClickHouseTransferUploadsChecks as check
  import ClickHouseUploadRows.{required, terminalPartRow, terminalRows}
  import UploadFixtures.{Content as Data, declaration, part as uploadPart, pi, request, send}

  private val owner = "a"
  private val empty = Data(Nil, Nil)
  private val when = Instant.parse("2026-03-04T05:06:07.123456Z")
  private val noLinks = check.Dependencies(None, None, None)

  private def proof(data: Data): Prefix = {
    val bytes = data.raw.getBytes(UTF_8)
    val messageBytes = data.messages.iterator.map(m => Wire.encode(Message.codecJson, m).noSpaces.getBytes(UTF_8).length.toLong).sum
    val fragments = data.messages.iterator.map(m => Math.ceilDiv(m.text.getBytes(UTF_8).length.toLong, EpochWriter.fragmentTextBytes.toLong)).sum
    Prefix(data.messages.size, data.lines.size, bytes.length.toLong, messageBytes, fragments, ResumableSha256().update(bytes).state.toVector,
      Digest(MessageChain.extend(MessageChain.initial, data.messages).toVector), data.messages.flatMap(_.timestamp.map(Instant.parse)).maxOption)
  }
  private def emptyBase: UploadBase = UploadBase(0, 0L, 0, 0L, 0L)
  private def refusal(t: TransferFailure) = (t.code, t.kind, t.range)
  private def expected(code: Refusal, at: Key) = (code, Some(at.kind), Some(rangeOf(at)))

  test("an append with accepted work needs no zero base measures after purge") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val uploads = storage.uploadStore(UploadPolicy.production)
    val source = identity()
    val base = storage.ingest(owner, request(source, 0, empty))
    val accepted = UploadFixtures.header(3) ++ pi("q", "s", "user", "a question", 1)
    val open = declaration(source, base.revision, accepted, Some(empty))
    val id = uploads.open(owner, open).uploadId
    val submitted = uploadPart(0, accepted)
    send(uploads, owner, id, submitted)
    val observed = uploads.abort(owner, id)
    assert(storage.mutations.mutate(owner)(_.purge(base.sessionId)))
    storage.maintenance.deletePurged.unsafeRunSync()
    assert(storage.reading(_.get(ChronicleKinds.Rev.name, ChronicleKinds.Rev.key(base.sessionId, base.revision))).isEmpty)

    val saved = storage.reading(required(_, id))
    val declarationJson = Wire.encode(UploadOpen.codecJson, Uploads.stored(open))
    val values = check.Values(declarationJson, None)
    val end = proof(accepted)
    val record: Record.TerminalUpload = Record.TerminalUpload(id, owner, Uploads.sourceKey(source), open.requestId, saved.serial, base.sessionId,
      saved.epoch, true, Value.SemanticJson(declarationJson), Uploads.declarationDigest(Uploads.stored(open)), emptyBase, end, observed.receivedParts,
      accepted.messages.map(_.recordIndex).max, Terminal.Aborted, None, observed.failure, when.minusSeconds(1L), when)
    val at = key(record)
    val signals = Vector(emptyBase.copy(recordCount = 1), emptyBase.copy(messageBytes = 1L), emptyBase.copy(fragmentCount = 1L)).map { bad =>
      try { terminalRows(record.copy(base = bad), values, noLinks); false }
      catch { case t: TransferFailure => refusal(t) == expected(Refusal.InvalidRecord, at) }
    }
    val marker: Record.UploadPart = Record.UploadPart(id, 0, submitted.sha256, end.messageCount, end.rawBytes, end.recordCount)
    storage.writing { view =>
      terminalRows(record, values, noLinks).foreach(view.put)
      view.put(terminalPartRow(record, marker))
    }
    val reopened = started(fixture)
    val retained = reopened.reading(required(_, id)).history.exists(_.base.nonEmpty)
    assertEquals((retained, signals), (false, Vector(true, true, true)), "derived zeroes must not be stored or contradicted")
    val inventory = new RuntimeInventory(fixture.db.direct, fixture.db.name, Engines.Units)
    val target = TargetId(inventory.identity(), fixture.db.name, Backend.ClickHouse)
    val freeze = FreezeId(UUID.randomUUID())
    val digest = Digest.hash(utf8("bounds witness"))
    val frozen = Frozen(FreezeRequest(freeze, target, Placement.Store), Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(),
      freeze.value, when, Placement.Store, digest, digest, digest, digest))
    val commit = inventory.current().get
    val witness: ExportWitness.Target = ExportWitness.Target(Reservation(frozen, digest), NativeHead(target, commit.sequence, utf8(commit.id)))
    val result = reopened.reading(ClickHouseTransferUploads.page(_, witness, Kind.TerminalUpload, None, Bounds.Production))
    val exact = result.records.map(encode) == Vector(encode(record))
    assert(exact && result.next.isEmpty, "reopened record differs from the accepted part and empty base")
    assertEquals(reopened.uploadStore(UploadPolicy.production).status(owner, id), observed)
  }}

  test("wide decimal significands are refused before arbitrary-precision allocation") {
    val bean = ManagementFactory.getThreadMXBean.asInstanceOf[com.sun.management.ThreadMXBean]
    assert(bean.isThreadAllocatedMemoryEnabled, "the pinned JVM must report thread allocations")
    val thread = Thread.currentThread().threadId()
    val id = UUID.randomUUID()
    val ordinary: Record.TerminalUpload = Record.TerminalUpload(id, owner, "unused", id, 1, id, id, false,
      Value.SemanticJson(io.circe.Json.Null), "unused", emptyBase, proof(empty), 0, -1, Terminal.Aborted, None, None, when, when)
    val at = key(ordinary)
    def parsed(literal: String): Record.TerminalUpload =
      ordinary.copy(declaration = Value.SemanticJson(io.circe.parser.parse(literal).toOption.get))
    def reject(record: Record.TerminalUpload): TransferFailure = try {
      check.charge(record)
      fail("oversized numeric declaration accepted")
    } catch { case refused: TransferFailure => refused }
    // Initialize the refusal and counters outside the measured path; parsing is also outside it.
    val warm = parsed("""{"n":1e100000}""")
    assertEquals(refusal(reject(warm)), expected(Refusal.Limit, at))
    def exercise(digits: Int): Unit = {
      val wire = "{\"n\":" + ("7" * digits) + "}"
      val allocated = Vector.tabulate(3) { _ =>
        // Each parsed number has its own lazy numeric conversion; a cached conversion would hide the allocation.
        val input = parsed(wire)
        val before = bean.getThreadAllocatedBytes(thread)
        val rejected = reject(input)
        val bytes = bean.getThreadAllocatedBytes(thread) - before
        assertEquals(refusal(rejected), expected(Refusal.Limit, at))
        bytes
      }
      val cap = 2L * wire.length // ASCII: twice the literal's wire bytes, with parsing excluded.
      println(s"wide numeric declaration ($digits digits), refusal allocations: ${allocated.mkString(",")}")
      assert(allocated.forall(n => n >= 0L && n <= cap), s"numeric refusal allocated ${allocated.max} bytes (cap $cap)")
    }
    exercise(100000)
    exercise(BlockBytes - 6)
    // Near the inline limit: only the declaration's other bytes (six for this object) and the number itself count.
    val room = check.MaxRenderBytes - 6
    val near = Vector(room + 1, check.MaxRenderBytes, check.MaxRenderBytes + 1).map { digits =>
      refusal(reject(parsed("{\"n\":" + ("7" * digits) + "}")))
    }
    assertEquals(near.distinct, Vector(expected(Refusal.Limit, at)))
    check.charge(parsed("{\"n\":" + ("7" * room) + "}")) // exactly the budget is not refused
  }
}
