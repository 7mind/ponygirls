package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{ArchiveDeclaration, Config, IndexProfileCatalog, MessageChain, ResumableSha256, UploadFixtures, UploadValidation, Uploads, Wire}
import chronicle.api.{IngestRequest, Message}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F}
import java.time.Instant
import java.util.UUID
import ponygirls.mongodb.{ServerSuite, TestDatabase}

final class MongoTransferArchiveImportTest extends ServerSuite {
  import MongoTransferRegistryImportFixtures.{basic, config, frames, pages, preflight, refused, timed, until, Wide}
  import MongoTransferProtocolTest.open

  private def fixture(text: String, rawSuffix: List[String] = Nil): F.Seed = {
    val source = UploadFixtures.source()
    val session = UUID.randomUUID()
    val origin = ArchiveOrigin.Epoch(UUID.randomUUID())
    val a = UploadFixtures.Content(List("""{"id":"parent","uuid":"other"}"""), List(Message("m", Some("parent"), "user", text, None, 0)))
    val b = a ++ UploadFixtures.Content("""{"id":"child"}""" :: rawSuffix, List(Message("n", Some("m"), "assistant", "child text", Some("2040-01-02T03:04:05.123456789Z"), 1)))
    val file = FileId(origin, 0)
    def datum(v: io.circe.Json): Value = {
      val bytes = canonicalJson(v)
      if (bytes.size <= BlockBytes) Value.SemanticJson(v) else Value.Blocked(ValueForm.SemanticJson, F.ref(bytes))
    }
    def valueBlocks(row: Record, field: ValueField, v: io.circe.Json): Vector[Record] = datum(v) match {
      case _: Value.Blocked => canonicalJson(v).grouped(BlockBytes).zipWithIndex.map { (part, i) =>
        Record.ValueBlock(key(row), field, i.toLong * BlockBytes, part)
      }.toVector
      case _ => Vector.empty
    }
    val records = Vector(a, b).zipWithIndex.flatMap { (contents, index) =>
      val id = RevisionId(session, index + 1)
      val request = UploadFixtures.request(source, index, contents)
      val bytes = utf8(contents.raw)
      val messages = contents.messages
      val width = chronicle.EpochWriter.fragmentTextBytes.toLong
      val prefix = Prefix(messages.size, UploadValidation.recordLines(contents.raw).size, bytes.size.toLong,
        messages.map(m => utf8(Wire.encode(Message.codecJson, m).noSpaces).size.toLong).sum,
        messages.map(m => (utf8(m.text).size + width - 1L) / width).sum,
        ResumableSha256().update(bytes.toArray).state.toVector, Digest(MessageChain.extend(MessageChain.initial, messages).toVector),
        messages.flatMap(_.timestamp.map(Instant.parse)).maxOption)
      val json = Wire.encode(IngestRequest.codecJson, request).mapObject(_.remove("messages").remove("files"))
      val revision = Record.Revision(id, UUID.randomUUID(), origin, Some(request.digest), datum(json), Some(prefix), messages.size, 1)
      Vector(revision, Record.RevisionFile(id, 0, file, request.files.head.path, F.ref(bytes))) ++ valueBlocks(revision, ValueField.Envelope, json)
    }
    val messages = b.messages.zipWithIndex.flatMap { (m, i) =>
      val json = Wire.encode(Message.codecJson, m)
      val row = Record.Message(origin, i, m.id, datum(json))
      row +: valueBlocks(row, ValueField.Message, json)
    }
    val raw = utf8(b.raw)
    val base = basic(config)
    val legacy = UploadFixtures.request(UploadFixtures.source(), 0, UploadFixtures.Content(List("{}"), List(Message("old", None, "user", "legacy body", None, 0))))
    val legacyId = RevisionId(UUID.randomUUID(), 1)
    val old = ArchiveOrigin.Legacy(legacyId)
    val oldFile = FileId(old, 0)
    val oldBytes = utf8(legacy.files.head.content)
    val oldMessage = legacy.messages.head
    val archive = records ++ messages ++ Vector(
      Record.Source(session, "a", Uploads.sourceKey(source), 2, None, false),
      Record.Origin(origin, session, Some("session.jsonl"), b.messages.size, b.lines.size),
      Record.RecordKey(origin, 0, Digest.hash(utf8("parent"))), Record.RecordKey(origin, 0, Digest.hash(utf8("other"))),
      Record.RecordKey(origin, 1, Digest.hash(utf8("child"))), Record.File(file, F.ref(raw)),
      Record.Source(legacyId.session, "a", Uploads.sourceKey(legacy.source), 1, None, false),
      Record.Source(UUID.randomUUID(), "a", Uploads.sourceKey(UploadFixtures.source()), 4, None, true),
      Record.Origin(old, legacyId.session, None, 1, 0),
      Record.Revision(legacyId, UUID.randomUUID(), old, Some(legacy.digest), Value.SemanticJson(Wire.encode(IngestRequest.codecJson, legacy)
        .mapObject(_.remove("messages").remove("files"))), None, 1, 1),
      Record.Message(old, 0, oldMessage.id, Value.SemanticJson(Wire.encode(Message.codecJson, oldMessage))),
      Record.RevisionFile(legacyId, 0, oldFile, legacy.files.head.path, F.ref(oldBytes)), Record.File(oldFile, F.ref(oldBytes)),
      Record.FileBlock(oldFile, 0L, oldBytes)) ++ raw.grouped(BlockBytes).zipWithIndex.map { (bytes, i) =>
        Record.FileBlock(file, i.toLong * BlockBytes, bytes)
      }
    base.copy(records = base.records ++ archive)
  }

  private def products(db: TestDatabase): IO[Vector[(String, Int)]] = IO.blocking {
    Vector(Sources.collection, Revisions.collection, Heads.collection, Pieces.collection, RawStrides.collection)
      .map(c => c.name -> db.rows(c.name).size)
  }
  private def serving(db: TestDatabase, config: Config): MongoStorage =
    new MongoStorage(db.store(), config, IndexProfileCatalog.current(config), Limits.production, UnitSeam.none)

  database.test("archive promotion survives four reopens and only the complete content becomes serveable") { db =>
    timed("archive import recovery") {
      val seed = fixture("r" * BlockBytes)
      val expected = seed.records.filter(r => MongoTransferArchiveImport.kinds(r.kind) || r.kind == Kind.ValueBlock)
      F.memory(seed, F.Options()).use { pair =>
        val source = pair.source
        def reopenWith(archive: MongoTransferArchiveImport) = {
          val families = Vector(new MongoTransferRegistryImport(Wide), archive)
          MongoTransfer.open(db.endpoint, ServerSuite.Limits, MongoTransferProtocolTest.deployment(seed), Wide, families)
        }
        def reopen = reopenWith(new MongoTransferArchiveImport(Wide))
        val archive = new MongoTransferArchiveImport(Wide)
        def stopInProducts(t: MongoTransfer, r: Reservation, at: Progress): IO[JournalEntry] = t.fill(r, at, Wide).flatMap { receipt =>
          IO.blocking(db.rows(Heads.collection.name).nonEmpty).flatMap {
            case true => IO.pure(receipt)
            case false => IO.defer(stopInProducts(t, r, receipt.next))
          }
        }
        for {
          staged <- reopen.use { t => for {
            ready <- preflight(source, t, seed, Wide)
            (admission, manifest) = ready
            r = admission.reservation
            _ <- t.reserve(admission)
            p <- until(t, source, r, Wide, Progress.Initial)(_.phase.isInstanceOf[Phase.Link])
            _ <- products(db).map(rows => assert(rows.forall(_._2 == 0)))
          } yield (r, manifest, p) }
          (r, manifest, linked) = staged
          validated <- reopen.use { t => for {
            found <- t.journal(r)
            _ <- IO(assertEquals(found, linked))
            done <- until(t, source, r, Wide, found) { p => p.phase match {
              case Phase.Link(position) => MongoTransferControl.position(position).promoting
              case _ => false
            }}
            _ <- products(db).map(rows => assert(rows.forall(_._2 == 0)))
          } yield done }
          partial <- reopen.use { t => for {
            found <- t.journal(r)
            _ <- IO(assertEquals(found, validated))
            result <- stopInProducts(t, r, found)
          } yield result }
          _ <- IO.blocking {
            assert(db.rows(Heads.collection.name).nonEmpty)
            assertEquals(db.rows(RawStrides.collection.name).size, 0)
            val config = chronicle.Fixtures.config()
            val ordinary = serving(db, config)
            val error = intercept[chronicle.DomainError](ordinary.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ()))
            assertEquals(error.code, "transfer-reserved")
          }
          ready <- reopen.use { t => for {
            found <- t.journal(r)
            _ <- IO(assertEquals(found, partial.next))
            before <- products(db)
            replay <- t.fill(r, partial.expected, Wide)
            after <- products(db)
            _ <- IO {
              assertEquals(replay, partial)
              assertEquals(after, before)
              partial.evidence match {
                case CommitEvidence.Mongo(_, cost) => println(s"archive first message promotion: ${cost.documents} documents, ${cost.indexEntries} index entries, ${cost.bsonBytes} BSON bytes")
                case _ => fail("expected a native MongoDB receipt")
              }
            }
            done <- until(t, source, r, Wide, found)(_ => false)
          } yield done }
          _ <- reopenWith(archive).use { t => for {
            held <- t.journal(r)
            _ <- IO { assertEquals(held, ready); assertEquals(held.phase, Phase.Ready) }
            readback <- t.exporting(Wide) { view => for {
              _ <- IO.blocking {
                val at = view.witness.asInstanceOf[ExportWitness.Target]
                val store = db.store()
                def step(after: Option[Bytes]): Option[Bytes] = store.read(archive.checkProducts(_, at, after, Wide))
                val first = step(None)
                val second = step(None)
                assert(first.nonEmpty && second.nonEmpty)
                var left = first
                var right = second
                while (left.nonEmpty || right.nonEmpty) {
                  if (left.nonEmpty) left = step(left)
                  if (right.nonEmpty) right = step(right)
                }
              }
              _ <- view.requireUnchanged
              witness <- ReadbackWitness.scan(manifest, view, Wide)
              rows <- (MongoTransferArchiveImport.kinds + Kind.ValueBlock).toVector.traverse(pages(view, _)).map(_.flatten)
              _ <- IO(assertEquals(frames(rows), frames(expected)))
            } yield witness }
            verified <- t.verifyAt(r, readback)
            standing <- t.standing(Some(r.id))
            _ <- IO(assertEquals(standing, TargetStanding.Verified(verified)))
          } yield () }
        } yield ()
      }.unsafeRunSync()
    }
  }

  private def refuseBeforeReservation(db: TestDatabase, seed: F.Seed, focus: Key, reason: Refusal): Unit = {
    F.memory(seed, F.Options()).use { pair => open(db, seed, bounds = Wide).use { t => for {
      before <- t.standing()
      error <- refused(preflight(pair.source, t, seed, Wide), reason)
      after <- t.standing()
      _ <- IO {
        assertEquals(error, TransferFailure(reason, Some(focus.kind), Some(rangeOf(focus))))
        assert(before.isInstanceOf[TargetStanding.Empty])
        assertEquals(after, before)
        assertEquals(db.rows(MongoTransferStage.collection.name).size, 0)
      }
    } yield () }}.unsafeRunSync()
  }

  database.test("an unproved record key is refused before reservation") { db =>
    timed("unproved record key") {
      val seed = fixture("display")
      val original = seed.records.collectFirst { case r: Record.RecordKey => r }.get
      val bad = original.copy(digest = Digest.hash(utf8("foreign")))
      refuseBeforeReservation(db, seed.replace { case r if key(r) == key(original) => bad }, key(bad), Refusal.InvalidRecord)
    }
  }

  database.test("an origin cannot name an extra committed message position") { db =>
    val seed = fixture("display")
    val row = seed.records.collectFirst { case r: Record.Origin if r.id.isInstanceOf[ArchiveOrigin.Epoch] => r }.get
    val bad = row.copy(messageEnd = row.messageEnd + 1)
    refuseBeforeReservation(db, seed.replace { case r if key(r) == key(row) => bad }, key(bad), Refusal.InvalidDensity)
  }

  database.test("an empty file still needs a committed revision cut") { db =>
    val seed = fixture("display")
    val row = seed.records.collectFirst { case r: Record.Origin => r }.get
    val orphan = Record.File(FileId(row.id, 1), F.ref(Vector.empty))
    refuseBeforeReservation(db, seed.copy(records = seed.records :+ orphan), key(orphan), Refusal.MissingLink)
  }

  database.test("a tombstone and live source cannot own the same native key") { db =>
    val seed = fixture("display")
    val row = seed.records.collectFirst { case r: Record.Source if !r.tombstone => r }.get
    val duplicate = row.copy(session = new UUID(-1L, -1L), tombstone = true)
    refuseBeforeReservation(db, seed.copy(records = seed.records :+ duplicate), key(duplicate), Refusal.Duplicate)
  }

  database.test("a raw SHA midstate must describe the original committed cut") { db =>
    val seed = fixture("display")
    val row = seed.records.collectFirst { case r: Record.Revision if r.prefix.nonEmpty => r }.get
    val bad = row.copy(prefix = row.prefix.map(p => p.copy(rawState = p.rawState.updated(p.rawState.size - 1, (p.rawState.last ^ 1).toByte))))
    refuseBeforeReservation(db, seed.replace { case r if key(r) == key(row) => bad }, key(bad), Refusal.InvalidBytes)
  }

  database.test("an oversized epoch raw line is refused whole before reservation") { db =>
    timed("raw line limit") {
      val line = "\"" + ("x" * (MongoTransferArchiveNative.production.lineBytes - 2)) + "\""
      val seed = fixture("display", List(line))
      val file = seed.records.collectFirst { case r: Record.File if r.id.origin.isInstanceOf[ArchiveOrigin.Epoch] => r }.get
      refuseBeforeReservation(db, seed, key(file), Refusal.Limit)
      println(s"archive line refusal: ${utf8(line).size + 1} bytes, file ${file.length.length} bytes")
    }
  }

  private def publishedRoot(version: Int): (F.Seed, Record.Source, Record.Generation) = {
    val base = fixture("root publication")
    val source = base.records.collectFirst { case r: Record.Source if r.revision == 2 && !r.tombstone => r }.get
    val profile = base.records.collectFirst { case r: Record.Profile => r.id }.get
    val id = UUID.randomUUID()
    val pointer: Record.Source = source.copy(published = Some(id))
    val generation: Record.Generation = Record.Generation(GenerationId(pointer.session, id), pointer.revision, profile,
      Some(chronicle.api.PassageFormat.ContextAwareProblems.toString), 0L, false, None,
      Some(Lineage(id, version, None, None, None, 0L)))
    val lanes = SegmentKind.values.toVector.map(lane => Record.Interval(id, lane, Some(0), Some(id), Position(0, 0L), id,
      None, Position(chronicle.GenerationRows.openMajor, chronicle.GenerationRows.openEnd)))
    val seed = base.replace { case r if key(r) == key(source) => pointer }
    (seed.copy(records = seed.records ++ (generation +: lanes)), pointer, generation)
  }

  database.test("the archive publishes and re-emits a versioned root pointer at version zero") { db =>
    val (seed, pointer, generation) = publishedRoot(0)
    val families = Vector(new MongoTransferRegistryImport(Wide), new MongoTransferArchiveImport(Wide), new MongoTransferPublicationImport(Wide))
    val deployed = MongoTransferProtocolTest.deployment(seed)
    F.memory(seed, F.Options()).use { pair =>
      MongoTransfer.open(db.endpoint, ServerSuite.Limits, deployed, Wide, families).use { target => for {
        agreed <- preflight(pair.source, target, seed, Wide)
        (admission, manifest) = agreed
        _ <- target.reserve(admission)
        progress <- until(target, pair.source, admission.reservation, Wide, Progress.Initial)(_ => false)
        _ <- IO(assertEquals(progress.phase, Phase.Ready))
        _ <- IO.blocking(db.store().read { unit =>
          assertEquals(Sources.get(unit, pointer.session).flatMap(_.published),
            Some(PublishedGeneration.Lineage(generation.id.id, generation.revision, generation.lineage.get.id, generation.lineage.get.version)))
        })
        _ <- target.exporting(Wide) { view => for {
          _ <- ReadbackWitness.scan(manifest, view, Wide)
          sources <- pages(view, Kind.Source)
          generations <- pages(view, Kind.Generation)
          _ <- IO { assert(sources.contains(pointer)); assertEquals(generations, Vector(generation)) }
        } yield () }
      } yield () }
    }.unsafeRunSync()
  }

  database.test("a negative publication version is refused at the source pointer before reservation") { db =>
    val (seed, pointer, _) = publishedRoot(-1)
    refuseBeforeReservation(db, seed, key(pointer), Refusal.InvalidRecord)
  }

}
