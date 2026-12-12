package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.clickhouse.{Engines, Fault, FaultProxy, Wire, WireAnswer, WireLost, WireRequest}
import scala.jdk.CollectionConverters.*
import scala.concurrent.duration.*

final class ClickHouseUploadsTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound
  import UploadFixtures.{Content as Data, declaration, part as uploadPart, pi, request, send}
  private val owner = "a"
  private val question = UploadFixtures.header(3) ++ pi("q", "s", "user", "private question", 1)
  private val answer = pi("a", "q", "assistant", "private answer", 2)
  private val policy = UploadPolicy.production
  private val mebibyte = 1024 * 1024

  private def attempt(storage: ClickHouseStorage, upload: UUID): StoredUpload = storage.reading(ClickHouseUploadRows.required(_, upload))
  private def control(fixture: ClickHouseFixture): Long = fixture.db.rows("SELECT max(seq) AS slot FROM control WHERE kind = 'commit'").head.whole("slot")
  private def versionCount(fixture: ClickHouseFixture): Int = Math.toIntExact(fixture.db.rows(s"SELECT count() AS versions FROM control WHERE seq = ${control(fixture)}").head.whole("versions"))
  private def partNames(storage: ClickHouseStorage, upload: UUID): Set[String] = storage.reading { view =>
    ClickHouseUploadRows.partsOf(view, ClickHouseUploadRows.required(view, upload)).flatMap(_.segment.toVector.flatMap(_.stages)).filter(_.nonEmpty).toSet
  }
  private def append(uploads: UploadStore, upload: UUID, ordinal: Int, data: Data): UploadState = send(uploads, owner, upload, uploadPart(ordinal, data))

  test("an upload opened while a whole ingest stages an unborn source wins its owner/source key before either revision exists") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val uploads = storage.uploadStore(policy)
    val of = identity()
    val wanted = request(of, 0, question)
    var opening = Option.empty[UploadState]
    assertEquals(code(storage.ingest(owner, wanted, wanted, _ => opening = Some(uploads.open(owner, declaration(of, 0, question, None)))))._1, "upload-busy")
    assertEquals(storage.statuses(owner, 0, 100).total, 0)
    val id = opening.get.uploadId
    append(uploads, id, 0, question)
    val accepted = uploads.commit(owner, id)
    assertEquals(store(storage).raw(owner, accepted.sessionId, 1).files.map(_.content), List(question.raw))
    assertEquals(storage.statuses(owner, 0, 100).jobs.map(_.id), List(accepted.jobId))
  }}

  test("on two engines the losing part cannot renew or replace an accepted ordinal, and the losing promotion cannot switch a second head") { ClickHouseFixture { fixture =>
    val (engine, proxy) = fixture.proxied()
    val late = started(fixture, engine)
    val steady = started(fixture)
    val l = late.uploadStore(policy)
    val s = steady.uploadStore(policy)
    val open = declaration(identity(), 0, question, None)
    val id = s.open(owner, open).uploadId
    def lose[A](earlier: => Any)(winner: => A): A = {
      val parked = new CountDownLatch(1)
      val release = new CountDownLatch(1)
      proxy.arm(FaultProxy.commit, Fault.Pause(parked, release))
      val (_, result) = UploadHooks.started("lost-upload-unit")(failure(earlier))
      val won = try { Engines.await(parked); winner } finally release.countDown()
      assertEquals(UploadHooks.outcome(result), (Some(StorageFailureClass.ConflictWithWriter), Some("conflict-with-writer")))
      won
    }
    val losing = UploadFixtures.header(3) ++ pi("q", "s", "user", "losing content", 1)
    val stagedBefore = stages(fixture)
    val accepted = lose(append(l, id, 0, losing))(append(s, id, 0, question))
    val sealedNames = partNames(steady, id)
    assertEquals(accepted.receivedParts, 1)
    assert((stages(fixture) -- stagedBefore -- sealedNames).nonEmpty, "the loser staged under other, unnamed ids")
    assertEquals(code(append(l, id, 0, losing))._1, "conflict")
    val before = (control(fixture), attempt(steady, id).lease, stages(fixture))
    assertEquals(append(l, id, 0, question).lastPartSha256, accepted.lastPartSha256)
    assertEquals((control(fixture), attempt(steady, id).lease, stages(fixture)), before)

    val receipt = lose(l.commit(owner, id))(s.commit(owner, id))
    assertEquals(l.commit(owner, id), receipt)
    assertEquals(l.open(owner, open).receipt, Some(receipt))
    val offered = revisionOf(steady, receipt.sessionId, receipt.revision)
    assertEquals(segments(steady, receipt.sessionId, offered.epoch).flatMap(_.stages).filter(_.nonEmpty).toSet, sealedNames)
    assertEquals((steady.statuses(owner, 0, 100).jobs.map(_.id), store(steady).raw(owner, receipt.sessionId, 1).files.map(_.content)),
      (List(receipt.jobId), List(question.raw)))
  }}

  test("losing the reply after a part or promotion landed leaves its receipt, no second lease renewal, and one job") { ClickHouseFixture { fixture =>
    val steady = started(fixture)
    val armed = new AtomicBoolean(false)
    val disconnected = new AtomicBoolean(false)
    val (acceptedReplies, refusedReplies) = (new java.util.concurrent.atomic.AtomicInteger, new java.util.concurrent.atomic.AtomicInteger)
    val engine = fixture.over(inner => new Wire {
      def send(req: WireRequest): WireAnswer = {
        if (disconnected.get()) { refusedReplies.incrementAndGet(); throw WireLost(WireLost.Reason.Connection) }
        val response = inner.send(req)
        if (ClickHouseFixture.named(req) == "block" && armed.compareAndSet(true, false)) {
          assertEquals(response.status, 200)
          acceptedReplies.incrementAndGet()
          disconnected.set(true)
          throw WireLost(WireLost.Reason.Connection)
        }
        response
      }
    }, Engines.Units.copy(duration = 4.seconds))
    val lossy = started(fixture, engine).uploadStore(policy)
    val settled = steady.uploadStore(policy)
    val open = declaration(identity(), 0, question, None)
    val id = settled.open(owner, open).uploadId
    def lose(action: => Any): Unit = {
      val before = control(fixture)
      armed.set(true)
      try assertEquals(failure(action), (Some(StorageFailureClass.OutcomeUnknown), Some("outcome-unknown")))
      finally disconnected.set(false)
      assertEquals(control(fixture), before + 1L)
    }
    lose(append(lossy, id, 0, question))
    val received = attempt(steady, id)
    val accepted = (control(fixture), stages(fixture))
    assertEquals(append(settled, id, 0, question).lastPartSha256, Some(uploadPart(0, question).sha256))
    assertEquals((control(fixture), stages(fixture), attempt(steady, id).lease), (accepted._1, accepted._2, received.lease))
    lose(lossy.commit(owner, id))
    val published = (control(fixture), stages(fixture))
    val receipt = settled.commit(owner, id)
    assertEquals((settled.open(owner, open).receipt, steady.statuses(owner, 0, 100).jobs.map(_.id)), (Some(receipt), List(receipt.jobId)))
    assertEquals((control(fixture), stages(fixture)), published)
    assertEquals(acceptedReplies.get(), 2)
    assert(refusedReplies.get() > 0, "read-back was unavailable while the caller was waiting")
  }}

  test("an eligible collector retains all four private stages, then retains only the promoted names until purge") { ClickHouseFixture { fixture =>
    val horizon = 16.seconds
    val (engine, storageLimits) = fixture.configured(e => e.copy(units = e.units.copy(duration = horizon / 2),
      collection = e.collection.copy(horizon = horizon, stagingHorizon = horizon, buckets = 1)))
    val storage = fixture.storage(engine, config, storageLimits)
    storage.start(declared(), _ => ())
    val uploads = storage.uploadStore(policy)
    val fresh = declaration(identity(), 0, question, None)
    val kept = uploads.open(owner, fresh).uploadId
    val aborted = uploads.open(owner, declaration(identity(), 0, question, None)).uploadId
    val doomed = identity()
    val base = storage.ingest(owner, request(doomed, 0, question))
    val purged = uploads.open(owner, declaration(doomed, 1, question ++ answer, Some(question))).uploadId
    append(uploads, kept, 0, question)
    append(uploads, aborted, 0, question)
    append(uploads, purged, 0, answer)
    val (keptNames, abandonedNames, purgedNames) = (partNames(storage, kept), partNames(storage, aborted), partNames(storage, purged))
    List(keptNames, abandonedNames, purgedNames).foreach(names => assertEquals(names.size, ChronicleTables.SegmentTables.size))
    val quiet = logstage.IzLogger(izumi.logstage.api.Log.Level.Info, Nil)
    def pass() = storage.collect(quiet).unsafeRunSync()
    def time(): Long = storage.reading(_.stamp)
    def after(stamp: Long): Unit = {
      val remain = stamp - time()
      if (remain > 0) Thread.sleep(remain)
      assert(time() >= stamp)
    }
    after((keptNames ++ abandonedNames ++ purgedNames).map(_.takeWhile(_ != '-').toLong).max + (2 * horizon + 1.second).toMillis)
    val live = pass()
    assert((keptNames ++ abandonedNames ++ purgedNames).forall(_.takeWhile(_ != '-').toLong < live.stageFloor))
    assert((keptNames ++ abandonedNames ++ purgedNames).subsetOf(stages(fixture)))
    assertEquals(storage.statuses(owner, 0, 100).jobs.map(_.id), List(base.jobId))

    val promoted = uploads.commit(owner, kept)
    assertEquals(store(storage).raw(owner, promoted.sessionId, 1).files.map(_.content), List(question.raw))
    uploads.abort(owner, aborted)
    storage.maintenance.sweepUploads.unsafeRunSync()
    assert(storage.mutations.mutate(owner)(_.purge(base.sessionId)))
    storage.maintenance.deletePurged.unsafeRunSync()
    assertEquals(uploads.status(owner, purged).failure, Some(Uploads.purged))
    assertEquals((store(storage).stagedMessages(aborted), store(storage).stagedMessages(purged)), (0, 0))
    // The logical cleanup has removed the last private names. The old control versions have not aged out yet.
    assert((abandonedNames ++ purgedNames).subsetOf(stages(fixture)))
    after(time() + (horizon + 1.second).toMillis)
    pass()
    val left = stages(fixture)
    assert(keptNames.subsetOf(left))
    assertEquals(left intersect (abandonedNames ++ purgedNames), Set.empty[String])
    assertEquals(uploads.commit(owner, kept), promoted)
  }}

  private def limited(fixture: ClickHouseFixture, rows: Int): ClickHouseStorage = started(fixture, fixture.engine(Engines.Units.copy(rows = rows)))

  test("measured naming, promotion and sweep blocks fit at the version limit and leave the prior state one version beyond it") { ClickHouseFixture { fixture =>
    val wide = started(fixture)
    val uploads = wide.uploadStore(policy)
    def open(): UUID = uploads.open(owner, declaration(identity(), 0, question, None)).uploadId
    val sample = open()
    append(uploads, sample, 0, question)
    val partRows = versionCount(fixture)
    uploads.commit(owner, sample)
    val commitRows = versionCount(fixture)
    val other = open()
    val partTight = limited(fixture, partRows - 1).uploadStore(policy)
    val partFits = limited(fixture, partRows).uploadStore(policy)
    val beforePart = (control(fixture), stages(fixture))
    assertEquals(failure(append(partTight, other, 0, question)), (Some(StorageFailureClass.UnitTooLarge), Some("upload-part-block")))
    assertEquals((control(fixture), stages(fixture)), beforePart)
    assertEquals(append(partFits, other, 0, question).receivedParts, 1)

    val commitTight = limited(fixture, commitRows - 1).uploadStore(policy)
    val commitFits = limited(fixture, commitRows).uploadStore(policy)
    val before = (control(fixture), partNames(wide, other), wide.statuses(owner, 0, 100))
    assertEquals(failure(commitTight.commit(owner, other)), (Some(StorageFailureClass.UnitTooLarge), Some("unit-too-large")))
    assertEquals((control(fixture), partNames(wide, other), wide.statuses(owner, 0, 100)), before)
    assertEquals(commitFits.commit(owner, other).revision, 1)
    assertEquals(versionCount(fixture), commitRows)

    def abandon(): UUID = { val id = open(); append(uploads, id, 0, question); uploads.abort(owner, id); id }
    abandon()
    wide.maintenance.sweepUploads.unsafeRunSync()
    val sweepRows = versionCount(fixture)
    val pending = abandon()
    val previous = (control(fixture), partNames(wide, pending))
    val sweepTight = limited(fixture, sweepRows - 1)
    val sweepFits = limited(fixture, sweepRows)
    assertEquals(failure(sweepTight.maintenance.sweepUploads.unsafeRunSync()), (Some(StorageFailureClass.UnitTooLarge), Some("unit-too-large")))
    assertEquals((control(fixture), partNames(wide, pending)), previous)
    sweepFits.maintenance.sweepUploads.unsafeRunSync()
    assertEquals((versionCount(fixture), partNames(wide, pending)), (sweepRows, Set.empty[String]))
    assertEquals(uploads.status(owner, pending).phase, UploadPhase.Aborted)
    println(s"upload exact scaled blocks: part=$partRows versions, promotion=$commitRows, sweep=$sweepRows")
  }}

  private final case class Cost(name: String, requestBytes: Int, answerBytes: Int, inserted: Int, lookup: Option[(Long, Long)]) {
    def stage: Boolean = name.startsWith("staged ")
    def block: Boolean = name == "block"
  }
  private final class Meter(inner: Wire) extends Wire {
    private val seen = new java.util.concurrent.ConcurrentLinkedQueue[Cost]()
    def sample: Vector[Cost] = seen.iterator().asScala.toVector
    def clear(): Unit = seen.clear()
    def send(r: WireRequest): WireAnswer = {
      val answer = inner.send(r)
      val name = ClickHouseFixture.named(r)
      val rows = if (name.startsWith("staged ") || name == "block") r.body.count(_ == '\n'.toByte) else 0
      val lookup = Option.when(ClickHouseFixture.text(r).contains("SELECT DISTINCT matched FROM")) {
        val summary = answer.summary.flatMap(value => io.circe.parser.parse(value).toOption).getOrElse(fail("lookup has no query summary"))
        def measure(key: String) = summary.hcursor.get[String](key).toOption.flatMap(_.toLongOption).getOrElse(fail(s"lookup did not report $key"))
        measure("read_rows") -> measure("read_bytes")
      }
      seen.add(Cost(name, r.body.length, answer.body.length, rows, lookup))
      answer
    }
  }
  private def metered(fixture: ClickHouseFixture, cfg: Config): (ClickHouseStorage, Meter) = {
    var meter = Option.empty[Meter]
    val engine = fixture.over(inner => { val measuring = new Meter(inner); meter = Some(measuring); measuring })
    started(fixture, engine, cfg) -> meter.get
  }
  private def report(what: String, elapsed: Long, sent: Vector[Cost]): Unit = {
    val staged = sent.filter(_.stage)
    val blocks = sent.filter(_.block)
    val lookups = sent.filter(_.lookup.nonEmpty)
    val scanned = lookups.flatMap(_.lookup)
    def bytes(rows: Vector[Cost]): Long = rows.iterator.map(_.requestBytes.toLong).sum
    println(s"upload $what: $elapsed ms, ${sent.size} statements, ${staged.size} staged INSERTs / ${staged.map(_.inserted).sum} rows / ${bytes(staged)} encoded bytes; " +
      s"${blocks.size} blocks / ${blocks.map(_.inserted).sum} versions / ${bytes(blocks)} encoded bytes; " +
      s"${lookups.size} lookups / ${scanned.map(_._1).sum} read rows / ${scanned.map(_._2).sum} read bytes / ${lookups.map(_.answerBytes).sum} answer bytes, " +
      s"total ${bytes(sent)} request body / ${sent.map(_.answerBytes.toLong).sum} answer bytes")
  }
  private def rawRecord(bytes: Int): String = {
    val prefix = "{\"id\":\"r\",\"text\":\""
    val suffix = "\"}\n"
    prefix + "x" * (bytes - prefix.length - suffix.length) + suffix
  }
  private def rawPart(ordinal: Int, raw: String): UploadPart = UploadPart(ordinal, UploadValidation.partDigest(raw.getBytes(UTF_8), Nil), raw, Nil)
  private def sendRaw(uploads: UploadStore, id: UUID, part: UploadPart): UploadState = {
    val framing = chronicle.Wire.encode(UploadPart.codecJson, part.copy(raw = "")).noSpaces.length - 2
    uploads.appendPart(owner, id, part, framing + Measure.json(part.raw))
  }
  private def declaredRaw(raw: String, copies: Int): UploadOpen = {
    val bytes = raw.getBytes(UTF_8)
    val digest = MessageDigest.getInstance("SHA-256")
    (0 until copies).foreach(_ => digest.update(bytes))
    declaration(identity(), 0, Data(Nil, Nil), None).copy(digest = Content.hex(digest.digest()), rawBytes = bytes.length.toLong * copies)
  }

  test("the encoded stage budget takes a single large record at the byte boundary, and refuses one byte more before staging") { ClickHouseFixture { fixture =>
    val cap = 64 * mebibyte
    val cfg = config.copy(maxFileBytes = cap.toLong, maxRecordBytes = cap.toLong)
    val (storage, meter) = metered(fixture, cfg)
    val uploads = storage.uploadStore(policy)
    def produce(bytes: Int): (UUID, UploadPart) = {
      val record = rawRecord(bytes)
      val attempt = uploads.open(owner, declaredRaw(record, 1)).uploadId
      attempt -> rawPart(0, record)
    }
    val below = cap - 16 * 1024
    val baseWire = {
      val (id, part) = produce(below)
      meter.clear()
      sendRaw(uploads, id, part)
      val measured = meter.sample.filter(_.stage).map(_.requestBytes).sum
      uploads.abort(owner, id)
      measured
    }
    val at = below + (cap - baseWire)
    locally {
      val (id, part) = produce(at)
      meter.clear()
      val (accepted, elapsed) = timed(sendRaw(uploads, id, part))
      val counts = meter.sample
      assertEquals(accepted.receivedRawBytes, at.toLong)
      assertEquals(counts.filter(_.stage).map(_.requestBytes).sum, cap)
      report(s"part exact byte boundary ($at raw bytes)", elapsed, counts)
    }
    val (over, part) = produce(at + 1)
    val previous = control(fixture)
    meter.clear()
    assertEquals(failure(sendRaw(uploads, over, part)), (Some(StorageFailureClass.UnitTooLarge), Some("upload-part-stages")))
    assert(!meter.sample.exists(call => call.stage || call.block))
    assertEquals((uploads.status(owner, over).receivedParts, control(fixture)), (0, previous))
  }}

  test("the row budget counts structured rows and raw payload together before staging") { ClickHouseFixture { fixture =>
    val (storage, meter) = metered(fixture, config)
    val uploads = storage.uploadStore(policy)
    def take(records: Int): (UUID, UploadPart) = {
      val raw = "{\"id\":\"r\"}\n" * records
      uploads.open(owner, declaredRaw(raw, 1)).uploadId -> rawPart(0, raw)
    }
    // These records all fit in one physical raw row, with a record-key row each.
    val (id, part) = take(32767)
    meter.clear()
    val (accepted, elapsed) = timed(sendRaw(uploads, id, part))
    val measured = meter.sample
    assertEquals(measured.filter(_.stage).map(_.inserted).sum, 32768)
    assertEquals(accepted.receivedParts, 1)
    report("part exact staged row boundary", elapsed, measured)
    assertEquals(uploads.commit(owner, id).revision, 1)
    val (over, extra) = take(32768)
    meter.clear()
    assertEquals(failure(sendRaw(uploads, over, extra)), (Some(StorageFailureClass.UnitTooLarge), Some("upload-part-stages")))
    assert(!meter.sample.exists(call => call.stage || call.block))
    assertEquals(uploads.status(owner, over).receivedParts, 0)
  }}

  test("promotion at the offset boundary adopts eight large stages and a late range reads without restaging raw bytes") { ClickHouseFixture { fixture =>
    val piece = 32 * mebibyte
    val copies = 8
    val total = piece.toLong * copies
    val (storage, meter) = metered(fixture, config.copy(maxFileBytes = total + mebibyte, maxRecordBytes = piece.toLong))
    val uploads = storage.uploadStore(policy)
    val raw = rawRecord(piece)
    val empty = Data(Nil, Nil)
    val initial = declaration(identity(), 0, empty, None)
    val predecessor = uploads.commit(owner, uploads.open(owner, initial).uploadId)
    val open = declaredRaw(raw, copies).copy(source = initial.source, expectedRevision = 1, base = Some(empty.base))
    val id = uploads.open(owner, open).uploadId
    val first = rawPart(0, raw)
    (0 until copies).foreach(ordinal => sendRaw(uploads, id, first.copy(ordinal = ordinal)))
    val previous = (control(fixture), partNames(storage, id))
    assertEquals(failure(sendRaw(uploads, id, rawPart(copies, "\n"))), (Some(StorageFailureClass.UnitTooLarge), Some("upload-offsets")))
    assertEquals((control(fixture), partNames(storage, id)), previous)
    meter.clear()
    val (receipt, elapsed) = timed(uploads.commit(owner, id))
    val read = meter.sample
    val versions = block(fixture, control(fixture))
    val offsets = versions.getOrElse(ChronicleKinds.RawSpan.name, Nil)
    assertEquals((offsets.size, versions(ChronicleKinds.Seg.name).size), (4096, copies))
    assertEquals(read.filter(_.stage).map(_.name), Vector("staged ch_fragments"), "only head metadata was staged during promotion")
    val raws = storage.rawStore(64)
    val pin = raws.pin(owner, _ => (), receipt.sessionId, receipt.revision, 0)
    assertEquals(pin.file.bytes, total)
    assertEquals(raws.window(owner, _ => (), pin, total - 64L, total).toList, raw.takeRight(64).getBytes(UTF_8).toList)
    assertEquals(jobOf(storage, predecessor.jobId).state, JobState.Failed)
    assertEquals(jobOf(storage, receipt.jobId).state, JobState.Queued)
    report(s"promotion ($copies parts, ${offsets.size} offsets, $total raw bytes)", elapsed, read)
    println(s"upload promotion versions by kind: ${versions.toList.map((kind, keys) => s"$kind=${keys.size}").sorted.mkString(", ")}")
  }}

  test("an expired upload at the part limit is ended and swept whole and keeps its receipt history") { ClickHouseFixture { fixture =>
    val (storage, meter) = metered(fixture, config)
    val uploads = storage.uploadStore(policy)
    val parts = 128
    val data = Data(List("{\"id\":\"r\"}"), Nil)
    val open = declaredRaw(data.raw, parts)
    val id = uploads.open(owner, open).uploadId
    val p = uploadPart(0, data)
    (0 until parts).foreach(n => send(uploads, owner, id, p.copy(ordinal = n)))
    val named = partNames(storage, id)
    assertEquals(named.size, 2 * parts)
    assertEquals(failure(send(uploads, owner, id, p.copy(ordinal = parts))), (Some(StorageFailureClass.UnitTooLarge), Some("upload-parts")))
    store(storage).advance(policy.ttl)
    assertEquals(attempt(storage, id).phase, UploadPhase.Open)
    meter.clear()
    val (_, elapsed) = timed(storage.maintenance.sweepUploads.unsafeRunSync())
    val sweep = meter.sample
    assertEquals(partNames(storage, id), Set.empty[String])
    val ended = uploads.status(owner, id)
    assertEquals((ended.phase, ended.receivedParts, ended.lastPartSha256), (UploadPhase.Expired, parts, Some(p.sha256)))
    assertEquals(block(fixture, control(fixture))(ChronicleKinds.Part.name).size, parts)
    assertEquals(uploads.abort(owner, id), ended)
    report(s"sweep ($parts parts, ${named.size} detached stages)", elapsed, sweep)
  }}

  test("an at-bound lookup resolves raw parents from the base; key and unresolved-parent excess leave the ordinal unconsumed") { ClickHouseFixture { fixture =>
    val (storage, meter) = metered(fixture, config)
    val uploads = storage.uploadStore(policy)
    val count = 2048
    val base = question ++ Data(List.tabulate(count)(i => s"{\"id\":\"base-$i\"}"), Nil)
    val prior = identity()
    val first = storage.ingest(owner, request(prior, 0, base))
    def messages(key: String, start: Int): List[Message] = List.tabulate(count)(i => Message(s"msg-${i + start}", Some(s"$key-$i"), "user", "derived from the record", None, i + 2))
    val resolved = Data(Nil, messages("base", 0))
    val extra = Message("another", Some("base-0"), "user", "same parent", None, 2)
    val id = uploads.open(owner, declaration(prior, 1, base ++ resolved, Some(base))).uploadId
    assertEquals(failure(append(uploads, id, 0, resolved.copy(messages = extra :: resolved.messages))), (Some(StorageFailureClass.UnitTooLarge), Some("upload-lookup")))
    assertEquals(uploads.status(owner, id).receivedParts, 0)
    meter.clear()
    val (accepted, elapsed) = timed(append(uploads, id, 0, resolved))
    val measured = meter.sample
    assertEquals(accepted.receivedMessages, count)
    assertEquals(uploads.commit(owner, id).sessionId, first.sessionId)
    report(s"part key lookup (${2 * count} inputs, $count found parents)", elapsed, measured)

    val unresolved = uploads.open(owner, declaration(identity(), 0, question, None)).uploadId
    append(uploads, unresolved, 0, Data(Nil, messages("missing", 0)))
    append(uploads, unresolved, 1, Data(Nil, messages("also-missing", count)))
    val before = control(fixture)
    assertEquals(failure(append(uploads, unresolved, 2, Data(Nil, List(extra.copy(parentId = Some("one-too-many")))))),
      (Some(StorageFailureClass.UnitTooLarge), Some("upload-parents")))
    assertEquals((control(fixture), uploads.status(owner, unresolved).receivedParts), (before, 2))
    assertEquals(attempt(storage, unresolved).frontier.pending.size, 2 * count)
  }}

  test("terminal attempt history cannot retain a short raw record after commit and purge or abort and sweep") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val uploads = storage.uploadStore(policy)
    val data = Data(List("{\"private\":\"note\"}"), Nil)
    val literalTail = Content.hex(data.raw.getBytes(UTF_8))
    def containsTail(id: UUID): Boolean = storage.reading(_.get(ChronicleKinds.Upload.name, ChronicleKinds.Upload.key(id)).get.body.contains(literalTail))
    def open(): UUID = uploads.open(owner, declaration(identity(), 0, data, None)).uploadId
    val committed = open()
    append(uploads, committed, 0, data)
    assert(containsTail(committed), "the open attempt needs that tail to resume its digest")
    val receipt = uploads.commit(owner, committed)
    val afterCommit = containsTail(committed)
    assert(storage.mutations.mutate(owner)(_.purge(receipt.sessionId)))
    storage.maintenance.deletePurged.unsafeRunSync()
    val afterPurge = containsTail(committed)
    assertEquals(uploads.commit(owner, committed), receipt)
    val stopped = open()
    append(uploads, stopped, 0, data)
    val aborted = uploads.abort(owner, stopped)
    val afterAbort = containsTail(stopped)
    storage.maintenance.sweepUploads.unsafeRunSync()
    assertEquals(uploads.status(owner, stopped), aborted)
    assertEquals(List(afterCommit, afterPurge, afterAbort, containsTail(stopped)), List(false, false, false, false))
  }}

  test("a wide valid declaration can be replayed and cleaned on the same narrow-answer engine that accepted it") { ClickHouseFixture { fixture =>
    val wide = started(fixture)
    val (engine, limits) = fixture.configured(base => base.copy(maxAnswerBytes = 24 * 1024))
    val storage = fixture.storage(engine, config, limits)
    val uploads = storage.uploadStore(policy)
    val request = declaration(identity(), 0, question, None)
    val text = "?" * 4096
    val open = request.copy(metadata = request.metadata.copy(title = text, producer = text, project = Some(text), gitRemote = Some(text),
      gitBranch = Some(text), gitCommit = Some(text), model = Some(text)))
    val first = uploads.open(owner, open).uploadId
    assertEquals(uploads.status(owner, first).phase, UploadPhase.Open)
    assertEquals(uploads.open(owner, open).uploadId, first)
    assertEquals(append(uploads, first, 0, question).receivedParts, 1)
    assertEquals(failure(uploads.commit(owner, first)), (Some(StorageFailureClass.UnitTooLarge), Some("upload-revision-row")))
    assertEquals(uploads.status(owner, first).receivedParts, 1)
    store(wide).advance(policy.ttl)
    val successor = uploads.open(owner, open.copy(requestId = UUID.randomUUID())).uploadId
    assertEquals(uploads.status(owner, first).phase, UploadPhase.Expired)
    val aborted = uploads.abort(owner, successor)
    storage.maintenance.sweepUploads.unsafeRunSync()
    assertEquals(uploads.status(owner, successor), aborted)
    store(wide).advance(Uploads.retention + 1.minute)
    storage.maintenance.sweepUploads.unsafeRunSync()
    assertEquals(List(first, successor).map(id => code(uploads.status(owner, id))._1), List("not-found", "not-found"))
  }}

  test("purge alone detaches private stages of ended attempts opened before the source had a revision") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val uploads = storage.uploadStore(policy)
    val of = identity()
    val id = uploads.open(owner, declaration(of, 0, question, None)).uploadId
    append(uploads, id, 0, question)
    val aborted = uploads.abort(owner, id)
    assert(partNames(storage, id).nonEmpty)
    val first = storage.ingest(owner, request(of, 0, question))
    assertNotEquals(first.sessionId, attempt(storage, id).source)
    assert(storage.mutations.mutate(owner)(_.purge(first.sessionId)))
    storage.maintenance.deletePurged.unsafeRunSync()
    assertEquals(partNames(storage, id), Set.empty[String])
    assertEquals(uploads.status(owner, id), aborted)
  }}
}
