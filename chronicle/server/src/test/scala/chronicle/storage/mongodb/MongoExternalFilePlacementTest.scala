package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import chronicle.storage.files.{BoundedBlocks, ByteFailure, ImmutableBytes, ObjectId}
import chronicle.storage.files.ObservedImmutableBytes.Operation
import java.nio.charset.StandardCharsets.UTF_8

final class MongoExternalFilePlacementTest extends munit.FunSuite with MongoContentFixtures {
  import UploadFixtures.{declaration, part, send}
  private def using[A](work: MongoExternalContractStore => A): A = MongoExternalFileAdapter.using(config, Limits.production)(work)
  private def puts(s: MongoExternalContractStore): Vector[Long] = s.bytes.operations.collect { case Operation.Put(_, length) => length }
  private def erases(s: MongoExternalContractStore): Int = s.bytes.operations.count { case Operation.Erase(_) => true; case _ => false }
  private def unitLimit(s: MongoExternalContractStore, request: IngestRequest): Unit = {
    val refused = intercept[StorageFailure](s.archive.ingest("a", request))
    assertEquals((refused.failureClass, StorageFailure.state(refused)), (StorageFailureClass.UnitTooLarge, Some(UnitBounds.State)))
    assertEquals(puts(s), Vector.empty)
    assertEquals(s.fixture.db.rows(Revisions.collection.name), Vector.empty)
  }

  test("the actual joined edge refuses before a put and admits with exactly enough documents") {
    val request = revision(identity(), 0, Nil)
    val naming = 4 + 1 // revision, source, job, receipt and release of the ingest lease
    val file = 5 // object insert and tail advance, segment insert and publication of tail and epoch
    def limits(documents: Int): Limits = Limits.production.copy(unit = UnitBounds(documents, 100))
    MongoExternalFileAdapter.using(config, limits(naming + file - 1))(s => unitLimit(s, request))
    MongoExternalFileAdapter.using(config, limits(naming + file)) { s =>
      val made = s.archive.ingest("a", request)
      assertEquals(s.raw("a", made.sessionId, 1).files, request.files)
      assertEquals(puts(s), Vector(request.files.head.content.getBytes(UTF_8).length.toLong))
    }
  }

  test("the joined budget handles the maximum configured native fixture body and default file fanout") {
    // Bound the switch by the layout arithmetic, not the number of strides or transcript rows in the body.
    val objects = config.maxFiles + Config.maximumBodyBytes.toLong / ImmutableBytes.MaxObjectBytes
    val documents = 5L + 3L * config.maxFiles + 2L * objects
    val entries = 2L * 12 + 10L * config.maxFiles + 6L * objects
    val bound = Limits.production.unit
    assert(documents < bound.documents && entries < bound.indexEntries)
    using { s =>
      val files = (0 until config.maxFiles).map(index => file(s"$index.jsonl", List(header))).toList
      val request = revision(identity(), 0, Nil).copy(files = files, digest = Wire.hash(files.iterator.map(_.content).mkString))
      val made = s.archive.ingest("a", request)
      assertEquals(s.raw("a", made.sessionId, 1).files, files)
    }
  }

  test("production bounds refuse an over-budget file fanout before putting any bytes") {
    val files = 1 + (Limits.production.unit.documents - 5) / 5
    val requestFiles = (0 until files).map(index => file(s"$index.jsonl", List(header))).toList
    val request = revision(identity(), 0, Nil).copy(files = requestFiles, digest = Wire.hash(requestFiles.iterator.map(_.content).mkString))
    val deployed = config.copy(maxFiles = files)
    assert(Wire.encode(IngestRequest.codecJson, request).noSpaces.getBytes(UTF_8).length <= deployed.maxBodyBytes)
    MongoExternalFileAdapter.using(deployed, Limits.production)(s => unitLimit(s, request))
  }

  test("part and commit replace payload with extents, preserve the old pin, and replay with no puts") { using { s =>
    val id = identity()
    val first = ArchiveStateFixtures.question
    val second = ArchiveStateFixtures.answered
    val delta = UploadFixtures.Content(second.lines.drop(first.lines.size), second.messages.drop(first.messages.size))
    val open = declaration(id, 1, second, Some(first))
    val prior = s.archive.ingest("a", UploadFixtures.request(id, 0, first))
    val raw = s.raws(4096)
    val pinned = raw.pin("a", _ => (), prior.sessionId, 1, 0)
    val upload = s.uploads(config, UploadPolicy.production)
    val attempt = upload.open("a", open).uploadId
    val sent = part(0, delta)
    send(upload, "a", attempt, sent)
    val writes = puts(s)
    assertEquals(writes, Vector(first.raw, delta.raw).map(_.getBytes(UTF_8).length.toLong))
    val sha = s.fixture.db.rows(UploadRows.attempts.name).head.getBinary("sha").getData
    assertEquals(sha.length, 8 * Integer.BYTES + java.lang.Long.BYTES)
    assertEquals(s.fixture.db.rows(UploadRows.bytes.collection.name), Vector.empty)
    assertEquals(s.fixture.db.rows(RawStrides.collection.name), Vector.empty)
    send(upload, "a", attempt, sent)
    val committed = upload.commit("a", attempt)
    assertEquals(upload.commit("a", attempt), committed)
    assertEquals(puts(s), writes)
    val finish = first.raw.getBytes(UTF_8).length
    assertEquals(new String(raw.window("a", _ => (), pinned, 0L, finish.toLong), UTF_8), first.raw)
    val latest = raw.pin("a", _ => (), prior.sessionId, 2, 0)
    val total = second.raw.getBytes(UTF_8)
    assertEquals(raw.window("a", _ => (), latest, finish - 2L, finish + 2L).toVector, total.slice(finish - 2, finish + 2).toVector)
    assertEquals(new String(total, UTF_8), s.reopen().raw("a", prior.sessionId, 2).files.head.content)
  }}

  test("part accept and publication rollbacks do not name bytes; committed lost replies have one receipt") { using { s =>
    val raw = ArchiveStateFixtures.question
    val open = declaration(identity(), 0, raw, None)
    val upload = s.uploads(config, UploadPolicy.production)
    val attempt = upload.open("a", open).uploadId
    val sent = part(0, raw)
    s.faults.arm(MongoUploads.PartAcceptUnit, afterCommit = false)
    assertEquals(intercept[StorageFailure](send(upload, "a", attempt, sent)).failureClass, StorageFailureClass.DeadlineExceeded)
    assertEquals(upload.status("a", attempt).receivedParts, 0)
    assertEquals(s.fixture.db.rows(MongoExtentRows.Objects.name), Vector.empty)
    s.faults.arm(MongoUploads.PartAcceptUnit, afterCommit = true)
    assertEquals(send(upload, "a", attempt, sent).receivedParts, 1)
    assertEquals(s.fixture.db.rows(MongoExtentRows.Objects.name).size, 1)
    s.faults.arm(MongoUploads.CommitUnit, afterCommit = false)
    assertEquals(intercept[StorageFailure](upload.commit("a", attempt)).failureClass, StorageFailureClass.DeadlineExceeded)
    assertEquals(s.fixture.db.rows(Revisions.collection.name), Vector.empty)
    assertEquals(s.fixture.db.rows(JobDocs.collection.name), Vector.empty)
    val writes = puts(s)
    s.faults.arm(MongoUploads.CommitUnit, afterCommit = true)
    val result = upload.commit("a", attempt)
    assertEquals(s.reopen().uploads(config, UploadPolicy.production).commit("a", attempt), result)
    assertEquals(puts(s), writes)
    assertEquals(s.raw("a", result.sessionId, result.revision).files.head.content, raw.raw)
  }}

  test("purge rollback leaves reads and an open attempt intact; erase and ack failures resume and preserve neighbors") { using { s =>
    val id = identity()
    val raw = ArchiveStateFixtures.question
    val first = s.archive.ingest("a", UploadFixtures.request(id, 0, raw))
    val neighbor = s.archive.ingest("a", UploadFixtures.request(identity(), 0, raw))
    val up = s.uploads(config, UploadPolicy.production)
    val delta = UploadFixtures.pi("a2", "u1", "assistant", "later", 2)
    val pending = up.open("a", declaration(id, 1, raw ++ delta, Some(raw))).uploadId
    send(up, "a", pending, part(0, delta))
    class Rollback extends RuntimeException
    intercept[Rollback] { s.mutations.mutate("a") { u => assert(u.purge(first.sessionId)); throw new Rollback } }
    assertEquals(s.raw("a", first.sessionId, 1).files.head.content, raw.raw)
    assertEquals(up.status("a", pending).phase, UploadPhase.Open)
    s.maintenance.deletePurged.unsafeRunSync()
    assertEquals(erases(s), 0)
    s.purge(first.sessionId)
    assertEquals(up.status("a", pending).phase, UploadPhase.Aborted)
    s.faults.arm(MongoExternalFileCleanup.ClaimUnit, afterCommit = false)
    intercept[StorageFailure](s.maintenance.deletePurged.unsafeRunSync())
    assertEquals(erases(s), 0)
    s.bytes.before = {
      case Operation.Erase(_) => throw ByteFailure.Io("erase", new Rollback)
      case _ => ()
    }
    assertEquals(intercept[StorageFailure](s.maintenance.deletePurged.unsafeRunSync()).failureClass, StorageFailureClass.Fault)
    assert(!s.uploadRecord(pending).get.cleaned)
    s.bytes.before = _ => ()
    s.faults.arm(MongoExternalFileCleanup.AckUnit, afterCommit = false)
    intercept[StorageFailure](s.maintenance.deletePurged.unsafeRunSync())
    assert(!s.uploadRecord(pending).get.cleaned)
    val resumed = s.reopen()
    resumed.maintenance.deletePurged.unsafeRunSync()
    assertEquals(resumed.leftBehind(first.sessionId), 0)
    assert(resumed.uploadRecord(pending).get.cleaned)
    assertEquals(resumed.raw("a", neighbor.sessionId, 1).files.head.content, raw.raw)
    assertEquals(resumed.fixture.db.rows(PurgedSources.queue.name), Vector.empty)
  }}

  test("a revoked or oversized raw read reaches no bytes; a corrupt physical block cannot fill a window") {
    val deployed = config.copy(maxRawReadBytes = 1L)
    MongoExternalFileAdapter.using(deployed, Limits.production) { s =>
      val request = revision(identity(), 0, Nil)
      val stored = s.archive.ingest("a", request)
      s.share("a", "b")
      val raw = s.raws(4096)
      val reads = s.bytes.operations
      raw.manifest("b", _ => (), stored.sessionId, Some(1))
      val pinned = raw.pin("b", _ => (), stored.sessionId, 1, 0)
      assertEquals(intercept[DomainError](raw.raw("b", stored.sessionId, Some(1))).code, "too-large")
      s.revokeSharing("a", "b")
      assertEquals(intercept[DomainError](raw.window("b", _ => (), pinned, 0L, 1L)).code, "not-found")
      assertEquals(s.bytes.operations, reads)
      val ownerPin = raw.pin("a", _ => (), stored.sessionId, 1, 0)
      s.bytes.before = {
        case Operation.Read(id, _, _) => throw ByteFailure.Short(id)
        case _ => ()
      }
      assertEquals(intercept[DomainError](raw.window("a", _ => (), ownerPin, 0L, 1L)).code, "internal")
      s.bytes.before = _ => ()
      val objectId = ObjectId.fromBytes(s.fixture.db.rows(MongoExtentRows.Objects.name).head.getBinary("object").getData)
      val (writer, length) = reads.collectFirst { case Operation.Put(token, count) => (token, count) }.get
      // Corrupt the physical store under the same ID without changing Mongo's proof or declared length.
      assertEquals(s.bytes.tryReclaim(objectId.shard) { s.bytes.erase(objectId) }, Some(()))
      s.bytes.chooseId = _ => Some(objectId)
      s.bytes.withStaging(writer) {
        val wrong = Array.fill[Byte](Math.toIntExact(length))(0)
        s.bytes.put(writer, BoundedBlocks(length, None, Iterator.single(wrong)))
      }
      assertEquals(intercept[DomainError](raw.window("a", _ => (), ownerPin, 0L, 1L)).code, "internal")
    }
  }

  test("a writer stopped after putting raw bytes cannot name after another writer accepts its ordinal") { using { s =>
    import java.util.concurrent.{CountDownLatch, TimeUnit}
    import java.util.concurrent.atomic.AtomicBoolean
    val raw = ArchiveStateFixtures.question
    val open = declaration(identity(), 0, raw, None)
    val upload = s.uploads(config, UploadPolicy.production)
    val attempt = upload.open("a", open).uploadId
    val loser = ArchiveStateFixtures.rewritten
    val reached = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val first = new AtomicBoolean(true)
    s.bytes.afterPrepare = _ => if (first.getAndSet(false)) {
      reached.countDown()
      assert(release.await(UploadHooks.patience.toMillis, TimeUnit.MILLISECONDS))
    }
    val (_, trying) = UploadHooks.started("mongo-stopped-after-part-put")(send(upload, "a", attempt, part(0, loser)))
    try {
      assert(reached.await(UploadHooks.patience.toMillis, TimeUnit.MILLISECONDS))
      val beside = s.reopen().uploads(config, UploadPolicy.production)
      val chosen = send(beside, "a", attempt, part(0, raw))
      assertEquals(chosen.receivedParts, 1)
    } finally release.countDown()
    assertEquals(intercept[DomainError](UploadHooks.outcome(trying)).code, "conflict")
    assertEquals(s.fixture.db.rows(MongoExtentRows.Objects.name).size, 1)
    assertEquals(puts(s).size, 2)
    val receipt = upload.commit("a", attempt)
    assertEquals(s.raw("a", receipt.sessionId, 1).files.head.content, raw.raw)
  }}

  test("whole ingest rollback hides the prepared object and a committed lost reply replays without a put") { using { s =>
    val request = revision(identity(), 0, Nil)
    s.faults.arm(Ingest.NamingUnit, afterCommit = false)
    assertEquals(intercept[StorageFailure](s.archive.ingest("a", request)).failureClass, StorageFailureClass.DeadlineExceeded)
    assertEquals(s.fixture.db.rows(MongoExtentRows.Objects.name), Vector.empty)
    assertEquals(s.fixture.db.rows(Revisions.collection.name), Vector.empty)
    assertEquals(puts(s).size, 1)
    s.faults.arm(Ingest.NamingUnit, afterCommit = true)
    val receipt = s.archive.ingest("a", request)
    val before = s.bytes.operations
    assertEquals(s.reopen().archive.ingest("a", request), receipt)
    assertEquals(s.bytes.operations, before)
    assertEquals(s.raw("a", receipt.sessionId, 1).files, request.files)
  }}


  test("sweep clears an interrupted upload's transcript debt without dropping the new ingest lease") { using { s =>
    val key = identity()
    val content = ArchiveStateFixtures.question
    val uploads = s.uploads(config, UploadPolicy.production)
    val id = uploads.open("a", declaration(key, 0, content, None)).uploadId
    send(uploads, "a", id, part(0, content))
    s.faults.arm(Ingest.ContentUnit, afterCommit = true)
    assertEquals(intercept[StorageFailure](uploads.commit("a", id)).failureClass, StorageFailureClass.OutcomeUnknown)
    uploads.abort("a", id)
    val request = UploadFixtures.request(key, 0, content)
    s.faults.arm(Ingest.FirstUnit, afterCommit = true)
    assertEquals(intercept[StorageFailure](s.archive.ingest("a", request)).failureClass, StorageFailureClass.OutcomeUnknown)
    val lease = s.fixture.db.rows(Ingests.collection.name).head.getString("attempt")
    assert(s.fixture.db.rows(Heads.collection.name).nonEmpty)
    assert(s.fixture.db.rows(Pieces.collection.name).nonEmpty)
    s.reopen().maintenance.sweepUploads.unsafeRunSync()
    assertEquals(s.fixture.db.rows(Heads.collection.name), Vector.empty)
    assertEquals(s.fixture.db.rows(Pieces.collection.name), Vector.empty)
    assert(s.uploadRecord(id).exists(_.cleaned))
    assertEquals(s.fixture.db.rows(Ingests.collection.name).map(_.getString("attempt")), Vector(lease))
    assert(!s.fixture.db.rows(Ingests.collection.name).head.containsKey("uploadTail"))
    val receipt = s.archive.ingest("a", request)
    assertEquals(s.raw("a", receipt.sessionId, 1).files.head.content, content.raw)
  }}

  test("a second upload taking over a stopped commit carries its transcript debt until cleared") { using { s =>
    val key = identity()
    val content = ArchiveStateFixtures.question
    val uploads = s.uploads(config, UploadPolicy.production)
    def start(): java.util.UUID = {
      val id = uploads.open("a", declaration(key, 0, content, None)).uploadId
      send(uploads, "a", id, part(0, content))
      id
    }
    val first = start()
    s.faults.arm(Ingest.ContentUnit, afterCommit = true)
    intercept[StorageFailure](uploads.commit("a", first))
    uploads.abort("a", first)
    val next = start()
    s.faults.arm(UploadCommit.PrepareUnit, afterCommit = true)
    intercept[StorageFailure](uploads.commit("a", next))
    assert(s.fixture.db.rows(Heads.collection.name).nonEmpty)
    s.reopen().maintenance.sweepUploads.unsafeRunSync()
    assertEquals(s.fixture.db.rows(Heads.collection.name), Vector.empty)
    assertEquals(s.fixture.db.rows(Ingests.collection.name).map(_.getString("attempt").getValue), Vector(next.toString))
    assertEquals(uploads.status("a", next).phase, UploadPhase.Open)
    val receipt = uploads.commit("a", next)
    assertEquals(s.raw("a", receipt.sessionId, 1).files.head.content, content.raw)
  }}

  test("a part refused by its acceptance budget does not change the writer or accumulate fences") { using { s =>
    val limited = s.reopen(Limits.production.copy(unit = UnitBounds(64, 16)))
    val uploads = limited.uploads(config, UploadPolicy.production)
    val content = ArchiveStateFixtures.question
    val id = uploads.open("a", declaration(identity(), 0, content, None)).uploadId
    val rows = Vector(UploadRows.attempts, MongoExtentRows.Slots, MongoExtentRows.Generations, MongoExternalFileRows.structured.collection)
    def state = rows.map(c => s.fixture.db.rows(c.name))
    val before = state
    (1 to 2).foreach { _ =>
      val refused = intercept[StorageFailure](send(uploads, "a", id, part(0, content)))
      assertEquals((refused.failureClass, StorageFailure.state(refused)), (StorageFailureClass.UnitTooLarge, Some(UnitBounds.State)))
    }
    assertEquals(state, before)
    assertEquals(puts(s), Vector.empty)
  }}

  test("a whole ingest refused by joined BSON leaves no lease, transcript, slot, or generation") { using { s =>
    val limited = s.reopen(Limits.production.copy(content = Limits.production.content.copy(unitBytes = 2000L)))
    val request = revision(identity(), 0, List("m1" -> "text"))
    (1 to 2).foreach { _ =>
      val refused = intercept[StorageFailure](limited.archive.ingest("a", request))
      assertEquals((refused.failureClass, StorageFailure.state(refused)), (StorageFailureClass.UnitTooLarge, Some(UnitBounds.State)))
    }
    Vector(Ingests.collection, Heads.collection, Pieces.collection, MongoExtentRows.Slots, MongoExtentRows.Generations).foreach { c =>
      assertEquals(s.fixture.db.rows(c.name), Vector.empty, c.name)
    }
    assertEquals(puts(s), Vector.empty)
  }}

  test("an earlier purge marker appearing after a drain does not break or redirect the pass") { using { s =>
    val sources = Vector.fill(2)(s.archive.ingest("a", revision(identity(), 0, List("m1" -> "text"))).sessionId).sortBy(_.toString)
    val (earlier, drained) = (sources.head, sources.last)
    s.purge(drained)
    s.faults.before("deletePurged") { s.reopen().purge(earlier) }
    s.maintenance.deletePurged.unsafeRunSync()
    assertEquals(sources.map(s.leftBehind), Vector(0, 0))
    assertEquals(s.fixture.db.rows(PurgedSources.queue.name), Vector.empty)
  }}

  test("an external continuation open over its write budget refuses before reading the base") { using { s =>
    import scala.concurrent.duration.*
    val key = identity()
    val base = ArchiveStateFixtures.question
    s.archive.ingest("a", UploadFixtures.request(key, 0, base))
    val content = ArchiveStateFixtures.answered
    val uploads = s.uploads(config, UploadPolicy.production)
    uploads.open("a", declaration(key, 1, content, Some(base)))
    s.advance(2.hours)
    val limited = s.reopen(Limits.production.copy(unit = UnitBounds(1, 100)))
    val before = s.bytes.operations
    val refused = intercept[StorageFailure](limited.uploads(config, UploadPolicy.production).open("a", declaration(key, 1, content, Some(base))))
    assertEquals((refused.failureClass, StorageFailure.state(refused)), (StorageFailureClass.UnitTooLarge, Some(UnitBounds.State)))
    assertEquals(s.bytes.operations, before)
  }}

}
