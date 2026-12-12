package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import chronicle.storage.files.{ByteFailure, ImmutableBytes}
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

}
