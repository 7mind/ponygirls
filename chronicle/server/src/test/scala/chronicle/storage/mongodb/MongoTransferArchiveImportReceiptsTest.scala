package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Uploads, UploadFixtures, Wire}
import chronicle.api.{IngestReceipt, UploadOpen}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F, TransferPairSupport as Pair}
import ponygirls.mongodb.{Doc, ServerSuite, TestDatabase}

final class MongoTransferArchiveImportReceiptsTest extends ServerSuite {
  import MongoTransferArchiveReceiptsCases.{additional, empty, first, marker, terminal, wire}
  import MongoTransferRegistryImportFixtures.{basic, config, frames, pages, preflight, refused, One, Wide}
  import MongoTransferProtocolTest.open

  private val base = basic(config)
  private def seed(rows: Record*): F.Seed = base.copy(records = base.records ++ rows)
  private def abandoned(declaration: UploadOpen, data: UploadFixtures.Content, parts: Int): (Record.TerminalUpload, Vector[Record.ValueBlock]) = {
    val (row, supplied) = terminal(declaration, empty, data, Terminal.Aborted, parts)
    val blocks: Vector[Record.ValueBlock] = row.declaration match {
      case _: Value.Blocked => canonicalJson(supplied.declaration).grouped(BlockBytes).zipWithIndex.map[Record.ValueBlock] { (bytes, i) =>
        Record.ValueBlock(key(row), ValueField.Declaration, i.toLong * BlockBytes, bytes)
      }.toVector
      case _ => Vector.empty
    }
    row -> blocks
  }
  private def refuseBeforeReservation(db: TestDatabase, seed: F.Seed, focus: Record, code: Refusal, bounds: Bounds): Unit = {
    F.memory(seed, F.Options()).use { pair => open(db, seed, bounds = bounds).use { target => for {
      before <- target.standing()
      error <- refused(preflight(pair.source, target, seed, bounds), code)
      after <- target.standing()
      _ <- IO {
        assertEquals(error, TransferFailure(code, Some(focus.kind), Some(rangeOf(key(focus)))))
        assert(before.isInstanceOf[TargetStanding.Empty])
        assertEquals(after, before)
        assert(db.rows(MongoTransferStage.collection.name).isEmpty)
      }
    } yield () }}.unsafeRunSync()
  }

  database.test("the default entrance imports a tombstone receipt, a blocked terminal and sparse surviving markers") { db =>
    val source = UploadFixtures.source()
    val request = UploadFixtures.request(source, 0, first)
    val session = F.id(519)
    val result = IngestReceipt(request.requestId, session, 1, F.id(520))
    val sourceKey = Uploads.sourceKey(source)
    val receipt = Record.IngestReceipt("a", sourceKey, request.requestId,
      Wire.hash(Wire.canonical(Wire.encode(chronicle.api.IngestRequest.codecJson, request))), wire(Wire.encode(IngestReceipt.codecJson, result)))
    val declaration = UploadFixtures.declaration(source, 0, first ++ additional, None, request.requestId)
    // Historical uploads could carry a model string longer than today's product-write limit.
    val historical = declaration.copy(metadata = declaration.metadata.copy(model = Some("\u0001" * (BlockBytes / 6 + 8))))
    val (older, blocks) = abandoned(historical, first ++ additional, 4)
    val (later, moreBlocks) = abandoned(historical, empty, 0)
    val newerWithSmallerUuid: Record.TerminalUpload = later.copy(upload = F.id(521), attempt = older.attempt + 1)
    val olderWithLargerUuid: Record.TerminalUpload = older.copy(upload = F.id(522))
    def move(blocks: Vector[Record.ValueBlock], parent: Record.TerminalUpload) = blocks.map(_.copy(parent = key(parent)))
    val retained: Vector[Record.UploadPart] = Vector(marker(olderWithLargerUuid.upload, 0, first, first), marker(olderWithLargerUuid.upload, 3, additional, first ++ additional))
    val rows = Vector(Record.Source(session, "a", sourceKey, 1, None, true), receipt, olderWithLargerUuid, newerWithSmallerUuid) ++
      move(blocks, olderWithLargerUuid) ++ move(moreBlocks, newerWithSmallerUuid) ++ retained
    val input = seed(rows*)
    F.memory(input, F.Options()).use { pair => open(db, input, bounds = Wide).use { target => for {
      prepared <- MongoTransferProtocolTest.prepare(pair.source, target, input)
      (reservation, manifest) = prepared
      slice = Pair.Slice(pair.source, manifest, reservation, rows.groupBy(_.kind))
      staged <- Pair.copy(target, slice, Wide)
      _ <- Pair.fill(target, reservation, Wide, staged)
      _ <- target.exporting(One) { view => for {
        _ <- ReadbackWitness.scan(manifest, view, One)
        kinds = rows.groupBy(_.kind)
        _ <- kinds.toVector.foldLeft(IO.unit) { case (work, (kind, expected)) =>
          work *> pages(view, kind).map(actual => assertEquals(frames(actual), frames(expected)))
        }
      } yield () }
      _ <- IO.blocking {
        val last = retained.last
        db.store().write { unit =>
          val key = UploadRows.partKey(last.upload, last.position)
          val native = UploadRows.parts.in(unit).get(key).get
          UploadRows.parts.in(unit).put(native.append("digest", Doc.text(Digest.hash(utf8("different accepted part")).hex)))
        }
      }
      mismatch <- refused(target.exporting(One)(ReadbackWitness.scan(manifest, _, One)), Refusal.ManifestMismatch)
      _ <- IO(assertEquals(mismatch.kind, Some(Kind.UploadPart)))
    } yield () }}.unsafeRunSync()
  }

  database.test("an upload result substituted under another request is refused before reservation") { db =>
    val identity = UploadFixtures.source()
    val declaration = UploadFixtures.declaration(identity, 0, first, None)
    val committed = IngestReceipt(declaration.requestId, F.id(310), 1, F.id(311))
    val other = committed.copy(requestId = F.id(312))
    val (attempt, _) = terminal(declaration, empty, first, Terminal.Committed, 1, session = committed.sessionId, result = Some(other))
    val receipt = Record.IngestReceipt("a", attempt.sourceKey, committed.requestId, attempt.declarationDigest,
      wire(Wire.encode(IngestReceipt.codecJson, committed)))
    val tombstone = Record.Source(committed.sessionId, "a", attempt.sourceKey, committed.revision, None, true)
    refuseBeforeReservation(db, seed(receipt, tombstone, attempt), attempt, Refusal.MissingLink, One)
  }

  database.test("a retained append cannot point its base at a different source after purge") { db =>
    val identity = UploadFixtures.source()
    val declaration = UploadFixtures.declaration(identity, 1, first, Some(first))
    val (append, _) = terminal(declaration, first, empty, Terminal.Aborted, 0, session = F.id(821))
    val purged = Record.Source(F.id(822), "a", append.sourceKey, 1, None, true)
    refuseBeforeReservation(db, seed(purged, append), append, Refusal.MissingLink, One)
  }

  database.test("a sparse marker cannot advance records at an unchanged raw offset across source pages") { db =>
    val tail = additional.copy(messages = additional.messages.map(_.copy(id = "m2", recordIndex = 2)))
    val whole = first ++ additional ++ tail
    val declaration = UploadFixtures.declaration(UploadFixtures.source(), 0, whole, None)
    val (parent, _) = abandoned(declaration, whole, 4)
    val previous = marker(parent.upload, 0, first, first)
    val next = marker(parent.upload, 2, additional, first ++ additional).copy(rawEnd = previous.rawEnd)
    refuseBeforeReservation(db, seed(parent, previous, next), next, Refusal.InvalidRecord, One)
  }

  database.test("a whole blocked terminal that cannot fit product and scratch cleanup is refused before reservation") { db =>
    val original = UploadFixtures.declaration(UploadFixtures.source(), 0, empty, None)
    val historical = original.copy(metadata = original.metadata.copy(model = Some("x" * (Wide.bytes.toInt / 2))))
    val (row, blocks) = abandoned(historical, empty, 0)
    refuseBeforeReservation(db, seed((row +: blocks)*), row, Refusal.Limit, Wide)
    println(s"archive terminal import refusal: ${blocks.map(_.bytes.size.toLong).sum} declaration bytes against a ${Wide.bytes}-byte unit")
  }
}
