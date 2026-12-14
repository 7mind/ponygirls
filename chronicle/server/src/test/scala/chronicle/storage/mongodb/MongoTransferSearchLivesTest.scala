package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{MessageChain, ResumableSha256, SearchPolicy, SessionProjection, UploadFixtures, UploadValidation, Uploads, Wire}
import chronicle.api.{IngestRequest, Message}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F, TransferPairSupport as Pair}
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, ServerSuite, TestDatabase}
import ponygirls.retrieval.{Incarnation, ManifestCollection, RetrievalError, RetrievalLayout}
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.retrieval.mongodb.{MongoManifestImportEvidence as Evidence, MongoRetrieval, RetrievalLimits}
import ponygirls.retrieval.mongodb.MongoManifestReverse.{ByteBudget, PageRequest, RowLimit}
import scala.collection.mutable.ListBuffer

/** A purged session beside a kept one: the importer carries the search-index lives that PostgreSQL's purge left, in
  * both namespaces, and the readback compares every stored life with the sealed record. The archive is the standard
  * one of the importer's native suites: one kept live source with its installed head, and tombstoned sources whose
  * sealed expectations are `Absent` with a dead life (a purge detaches each live life by one epoch). Every plant is
  * written in the store's own stored form and read back through the shared evidence reader before the importer is
  * asked. Imports of a real PostgreSQL archive are `PostgresToMongoPurgedLifeCommandTest`. */
final class MongoTransferSearchLivesTest extends ServerSuite {
  import MongoTransferRegistryImportFixtures.{basic, config, refused, One, Wide}

  private val Heads = SessionProjection.headsNamespace
  private val Pieces = SessionProjection.piecesNamespace
  private val Staged = MongoRetrieval.Staged
  private val Cap = MongoTransferSearchLives.MaxEpoch
  private val owner = "a"
  private val kept = F.id(801)
  private val Request = PageRequest(RowLimit(16), ByteBudget(2L * 1024 * 1024))
  private def namespace(name: String): MongoRetrieval =
    new MongoRetrieval(name, None, SearchPolicy.candidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest)
  private val headsIndex = namespace(Heads)
  private val piecesIndex = namespace(Pieces)
  private def dead(epoch: Long): Incarnation = Incarnation(epoch, false)

  private def loadavg: String = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(run: => A): A = {
    val start = System.nanoTime()
    val load = loadavg
    try run finally println(f"search lives $name%s completed in ${(System.nanoTime() - start) / 1e9}%.1f s, load $load%s -> $loadavg%s")
  }

  /** A tombstoned source and the life PostgreSQL's purge left in each namespace (none: no life). */
  private final case class Purged(id: UUID, heads: Option[Incarnation], pieces: Option[Incarnation])

  /** One kept live source with its installed head (the importer's own projection of the archived revision), the
    * tombstoned sources with their sealed `Absent` expectations, and a sealed pieces life of the kept source, if asked. */
  private def seed(purged: Vector[Purged], keptPieces: Option[Incarnation] = None): F.Seed = {
    val source = UploadFixtures.source()
    val content = UploadFixtures.Content(List("""{"id":"parent","uuid":"other"}"""), List(Message("m", Some("parent"), "user", "alpha beta", None, 0)))
    val plain = UploadFixtures.request(source, 0, content)
    val request: IngestRequest = plain.copy(metadata = plain.metadata.copy(title = "needle", tags = List.tabulate(3)(i => s"t$i")))
    val origin = ArchiveOrigin.Epoch(UUID.randomUUID())
    val id = RevisionId(kept, 1)
    val bytes = utf8(content.raw)
    val width = chronicle.EpochWriter.fragmentTextBytes.toLong
    val messages = content.messages
    val prefix = Prefix(messages.size, UploadValidation.recordLines(content.raw).size, bytes.size.toLong,
      messages.map(m => utf8(Wire.encode(Message.codecJson, m).noSpaces).size.toLong).sum,
      messages.map(m => (utf8(m.text).size + width - 1L) / width).sum,
      ResumableSha256().update(bytes.toArray).state.toVector, Digest(MessageChain.extend(MessageChain.initial, messages).toVector),
      messages.flatMap(_.timestamp.map(Instant.parse)).maxOption)
    val json = Wire.encode(IngestRequest.codecJson, request).mapObject(_.remove("messages").remove("files"))
    val file = FileId(origin, 0)
    val archive: Vector[Record] = Vector(
      Record.Revision(id, UUID.randomUUID(), origin, Some(request.digest), Value.SemanticJson(json), Some(prefix), messages.size, 1),
      Record.RevisionFile(id, 0, file, request.files.head.path, F.ref(bytes)),
      Record.Source(kept, owner, Uploads.sourceKey(source), 1, None, false),
      Record.Origin(origin, kept, Some("session.jsonl"), messages.size, content.lines.size),
      Record.RecordKey(origin, 0, Digest.hash(utf8("parent"))), Record.RecordKey(origin, 0, Digest.hash(utf8("other"))),
      Record.File(file, F.ref(bytes))) ++
      purged.map(p => Record.Source(p.id, owner, Uploads.sourceKey(UploadFixtures.source()), 4, None, true)) ++
      messages.zipWithIndex.map((m, i) => Record.Message(origin, i, m.id, Value.SemanticJson(Wire.encode(Message.codecJson, m)))) ++
      bytes.grouped(BlockBytes).zipWithIndex.map((part, i) => Record.FileBlock(file, i.toLong * BlockBytes, part))
    val projected = MongoTransferSearchHeadsRows.projection(kept, 1, owner, request, prefix.messageTime)
    val named = MongoTransferSearchHeadsRows.index(kept, 1)
    val described = MongoTransferSearchHeadsRows.description(projected)
    def absent(ns: String, session: UUID, life: Incarnation): Record =
      Record.IndexExpectation(ns, session, life.epoch, life.live, Some(owner), None, None, IndexPolicy.Absent, None, None)
    val search: Vector[Record] = Vector(
      Record.IndexExpectation(Heads, kept, 0L, true, Some(owner), None, None, IndexPolicy.Install, Some(named), Some(described)),
      Record.IndexInstallation(named, 0L, None, None, projected.owners.toVector, projected.admissionOwner, InstallationState.Installed,
        projected.chunks.size, Digest.parse(MongoTransferSearchHeadsRows.progress(projected).digest), described, None, LexicalRule.id, None)) ++
      projected.chunks.zipWithIndex.map((c, slot) => MongoTransferSearchHeadsRows.piece(named, slot, c, owner)) ++
      keptPieces.map(absent(Pieces, kept, _)).toVector ++
      purged.flatMap(p => p.heads.map(absent(Heads, p.id, _)).toVector ++ p.pieces.map(absent(Pieces, p.id, _)).toVector)
    val base = basic(config)
    base.copy(records = base.records ++ archive ++ search)
  }

  /** One unit of the fill as the server saw it, with its evidence. */
  private final case class Measure(millis: Double, documents: Long, keys: Long, bytes: Long, statements: Long)
  private val commands = Vector("find", "aggregate", "getMore", "insert", "update", "delete", "findAndModify")
  private def statements(db: TestDatabase): Long = commands.map(db.ran).sum

  private final class Imported(val target: MongoTransfer, val slice: Pair.Slice, val units: Vector[Measure]) {
    def readback(bounds: Bounds = One): IO[ReadbackWitness] = target.exporting(bounds)(ReadbackWitness.scan(slice.manifest, _, bounds))
    def verify: IO[Verified] = for {
      read <- readback()
      verified <- target.verifyAt(slice.reservation, read)
      standing <- target.standing(Some(slice.reservation.id))
      _ <- IO(assertEquals(standing, TargetStanding.Verified(verified)))
    } yield verified
    /** The target stands Reserved at Ready: nothing has verified it. */
    def unverified: IO[Unit] = target.standing(Some(slice.reservation.id)).map {
      case TargetStanding.Reserved(_, progress) => assertEquals(progress.phase, Phase.Ready)
      case other => fail(s"the target stands as $other")
    }
  }

  private def filling(db: TestDatabase, target: MongoTransfer, r: Reservation, progress: Progress, into: ListBuffer[Measure]): IO[Unit] = progress.phase match {
    case Phase.Ready => IO.unit
    case _ => for {
      before <- IO.blocking(statements(db))
      start <- IO.monotonic
      entry <- target.fill(r, progress, Wide)
      end <- IO.monotonic
      after <- IO.blocking(statements(db))
      _ <- IO(entry.evidence match {
        case CommitEvidence.Mongo(_, cost) => into += Measure((end - start).toNanos / 1e6, cost.documents, cost.indexEntries, cost.bsonBytes, after - before)
        case _ => fail("not Mongo")
      })
      _ <- IO.defer(filling(db, target, r, entry.next, into))
    } yield ()
  }

  /** The target and the sealed slice of a seed, before anything is reserved. */
  private def fixture(db: TestDatabase, input: F.Seed, seam: MongoTransfer.Seam = MongoTransfer.Seam.none)(
      work: (MongoTransfer, Pair.Slice) => IO[Unit]): Unit =
    MongoTransferProtocolTest.open(db, input, seam = seam, bounds = Wide).use { target => for {
      id <- target.targetId
      frozen = Frozen(FreezeRequest(FreezeId(input.header.freeze), id, Placement.Store), input.header)
      rows = input.records.groupBy(_.kind).view.mapValues(_.sortBy(key)(using keyOrder)).toMap
      read = F.frozenSlice(frozen, rows, (kind, after, bounds) => IO {
        val rest = rows(kind).dropWhile(r => after.exists(_.position match {
          case CursorPosition.Keyset(k) => keyOrder.lteq(key(r), k)
          case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
        }))
        val taken = rest.take(bounds.records)
        Page(taken, Option.when(rest.size > taken.size)(Cursor(kind, ExportWitness.Source(frozen).snapshot, CursorPosition.Keyset(key(taken.last)))))
      }, IO.unit)
      manifest <- read.exporting(Wide)(ExportView.scan(_, Wide))
      _ <- work(target, Pair.Slice(read, manifest, Reservation(frozen, manifest.root), rows))
    } yield () }.unsafeRunSync()

  /** Imports the seed through the importer's own preflight, copy and fill, to Ready. */
  private def imported(db: TestDatabase, input: F.Seed)(work: Imported => IO[Unit]): Unit =
    fixture(db, input) { (target, slice) =>
      val units = ListBuffer.empty[Measure]
      for {
        copied <- Pair.copy(target, slice, Wide)
        _ <- filling(db, target, slice.reservation, copied, units)
        _ <- work(new Imported(target, slice, units.toVector))
      } yield ()
    }

  /** The stored life rows of a namespace, read through the shared evidence reader on a store opened afresh; none where the
    * namespace has no rule yet. */
  private def livesNow(db: TestDatabase, index: MongoRetrieval): Map[UUID, Incarnation] =
    try db.store().read(Evidence.reader.lives(_, index, None, Request)).map(l => UUID.fromString(l.source) -> l.incarnation).toMap
    catch { case _: RetrievalError => Map.empty }
  private def backlog(db: TestDatabase, index: MongoRetrieval): Long = db.store().read(unit => index.reads(unit).collectionBacklog.items)
  private def checkpoint(db: TestDatabase, index: MongoRetrieval): Long = db.store().read(unit => index.reads(unit).collectionCheckpoint)
  private def head(db: TestDatabase, index: MongoRetrieval, source: UUID) = db.store().read(unit => index.reads(unit).manifestHead(source.toString))

  private def b64(text: String): String = java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(text.getBytes(java.nio.charset.StandardCharsets.UTF_8))
  /** The stored life row of a source in a namespace, as the server holds it. */
  private def lifeRow(db: TestDatabase, ns: String, source: UUID): BsonDocument = {
    val found = db.rows(Staged).filter(d => d.getString("_id").getValue == s"l/${b64(ns)}/${b64(source.toString)}")
    assertEquals(found.size, 1)
    found.head
  }
  private def put(db: TestDatabase, row: BsonDocument): Unit = db.store().write(unit => { unit.in(Staged).put(row); () })

  private def expectationKey(ns: String, id: UUID): Key = Key(Kind.IndexExpectation, Vector(Part.Text(ns), Part.Id(id)))

  database.test("a purged session beside a kept one is imported with its dead heads life, in both namespaces") { db =>
    timed("purged beside kept") {
      val both = F.id(802); val headsOnly = F.id(804)
      imported(db, seed(Vector(Purged(both, Some(dead(1)), Some(dead(1))), Purged(headsOnly, Some(dead(1)), None)))) { in => for {
        _ <- in.verify
        before <- IO(head(db, headsIndex, kept))
        _ <- IO {
          assertEquals(livesNow(db, headsIndex), Map(kept -> Incarnation(0L, true), both -> dead(1), headsOnly -> dead(1)))
          // The never-created pieces life of the second purged session stays uncreated.
          assertEquals(livesNow(db, piecesIndex), Map(both -> dead(1)))
          // What a native history leaves: the work of each detach was collected in its own unit and the checkpoint rose by one for each.
          assertEquals((backlog(db, headsIndex), checkpoint(db, headsIndex)), (0L, 2L))
          assertEquals((backlog(db, piecesIndex), checkpoint(db, piecesIndex)), (0L, 1L))
          assert(before.nonEmpty)
        }
        // The dead fence survives collection on a store opened afresh, and the kept session stays intact.
        _ <- IO.blocking {
          Vector(headsIndex, piecesIndex).foreach { index =>
            val next = checkpoint(db, index)
            assertEquals(db.store().write(unit => index.on(unit).collectManifest(next)), ManifestCollection(next, false, 0))
          }
          assertEquals(livesNow(db, headsIndex), Map(kept -> Incarnation(0L, true), both -> dead(1), headsOnly -> dead(1)))
          assertEquals(livesNow(db, piecesIndex), Map(both -> dead(1)))
          assertEquals(head(db, headsIndex, kept), before)
          assertEquals(head(db, headsIndex, both), None)
        }
      } yield () }
    }
  }

  database.test("a purged session whose only life is a pieces life is imported: pieces is tested, not inferred from heads") { db =>
    timed("pieces only") {
      imported(db, seed(Vector(Purged(F.id(803), None, Some(dead(1)))))) { in => for {
        _ <- in.verify
        _ <- IO {
          assertEquals(livesNow(db, headsIndex), Map(kept -> Incarnation(0L, true)))
          assertEquals(livesNow(db, piecesIndex), Map(F.id(803) -> dead(1)))
        }
      } yield () }
    }
  }

  database.test("the largest life of the cap is imported after earlier lives, in one unit that is measured; every unit of the import is bounded") { db =>
    timed("cap") {
      val lives = Vector(Purged(F.id(810), Some(dead(1)), Some(dead(2))), Purged(F.id(811), Some(dead(1)), Some(dead(Cap))), Purged(F.id(812), Some(dead(1)), Some(dead(Cap))))
      imported(db, seed(lives)) { in => for {
        _ <- in.verify
        _ <- IO {
          assertEquals(livesNow(db, piecesIndex), Map(F.id(810) -> dead(2), F.id(811) -> dead(Cap), F.id(812) -> dead(Cap)))
          assertEquals(livesNow(db, headsIndex).get(F.id(812)), Some(dead(1)))
          assertEquals((backlog(db, piecesIndex), checkpoint(db, piecesIndex)), (0L, 2L + 2L * Cap))
          val longest = in.units.maxBy(_.millis)
          val widest = in.units.maxBy(_.documents)
          println(f"search lives cap $Cap%d: ${in.units.size}%d units, longest ${longest.millis}%.1f ms (${longest.statements}%d statements, ${longest.documents}%d documents), " +
            f"widest ${widest.documents}%d documents, ${widest.keys}%d keys, ${widest.bytes}%d BSON bytes in ${widest.millis}%.1f ms and ${widest.statements}%d statements, load $loadavg%s")
          assert(in.units.forall(_.millis < 22500.0), "a unit of the import took longer than 22.5 s")
        }
      } yield () }
    }
  }

  database.test("a pieces life above the cap is refused whole at the preflight, with the target untouched") { db =>
    timed("above the cap") {
      val over = F.id(820)
      fixture(db, seed(Vector(Purged(over, None, Some(dead(Cap + 1L)))))) { (target, slice) => for {
        before <- Pair.pristine(target)
        error <- refused(slice.source.exporting(Wide)(target.preflight(slice.reservation, slice.manifest, _)), Refusal.Limit)
        after <- Pair.pristine(target)
        _ <- IO {
          assertEquals(error.kind, Some(Kind.IndexExpectation))
          assertEquals(error.range, Some(rangeOf(expectationKey(Pieces, over))))
          assertEquals(after, before)
        }
      } yield () }
    }
  }

  private val refusals = Vector(
    ("an advanced live heads life", seed(Vector(Purged(F.id(850), Some(Incarnation(1L, true)), None))), expectationKey(Heads, F.id(850))),
    ("a heads life two epochs above the initial one", seed(Vector(Purged(F.id(851), Some(dead(2)), None))), expectationKey(Heads, F.id(851))),
    ("an advanced live pieces life of a tombstoned source", seed(Vector(Purged(F.id(852), None, Some(Incarnation(1L, true))))), expectationKey(Pieces, F.id(852))),
    ("a dead pieces life of a source that is not tombstoned", seed(Vector.empty, Some(dead(1L))), expectationKey(Pieces, kept)),
    ("a live headless pieces life of a source that is not tombstoned", seed(Vector.empty, Some(Incarnation(0L, true))), expectationKey(Pieces, kept)))
  database.test("every other advanced life stays refused by type, before anything is reserved") { db =>
    timed("refusals") {
      refusals.foreach { (label, input, wrong) =>
        fixture(db, input) { (target, slice) => for {
          before <- Pair.pristine(target)
          error <- refused(slice.source.exporting(Wide)(target.preflight(slice.reservation, slice.manifest, _)), Refusal.UnrepresentableStaging)
          after <- Pair.pristine(target)
          _ <- IO {
            assertEquals((error.kind, error.range), (Some(Kind.IndexExpectation), Some(rangeOf(wrong))), label)
            assertEquals(after, before, label)
          }
        } yield () }
      }
    }
  }

  database.test("a substituted or deleted stored life prevents the verification, whichever namespace and whichever life; the restored rows verify") { db =>
    timed("damage") {
      val id = F.id(840)
      imported(db, seed(Vector(Purged(id, Some(dead(1)), Some(dead(2)))))) { in =>
        val heads = lifeRow(db, Heads, id)
        val pieces = lifeRow(db, Pieces, id)
        def stored(ns: String, index: MongoRetrieval): Option[Incarnation] = livesNow(db, index).get(id)
        def refusedAs(code: Refusal): IO[Unit] = for {
          error <- refused(in.readback(), code)
          _ <- IO(assertEquals(error.kind, Some(Kind.IndexExpectation)))
          _ <- in.unverified
        } yield ()
        for {
          _ <- in.readback()
          // The heads life is deleted: the target holds no life for a source whose sealed record carries one.
          _ <- IO.blocking(db.store().write(unit => { unit.in(Staged).delete(heads.getString("_id").getValue); () }))
          _ <- IO(assertEquals(stored(Heads, headsIndex), None))
          _ <- refusedAs(Refusal.ManifestMismatch)
          _ <- IO.blocking(put(db, heads))
          // The pieces life is another epoch than the sealed one, still a life the cap admits.
          _ <- IO.blocking(put(db, pieces.clone().append("epoch", Doc.long(3L))))
          _ <- IO(assertEquals(stored(Pieces, piecesIndex), Some(dead(3))))
          _ <- refusedAs(Refusal.ManifestMismatch)
          _ <- IO.blocking(put(db, pieces))
          // The heads life is live again at the epoch of its death: a state that no history reaches.
          _ <- IO.blocking(put(db, heads.clone().append("live", Doc.flag(true))))
          _ <- IO(assertEquals(stored(Heads, headsIndex), Some(Incarnation(1L, true))))
          _ <- refusedAs(Refusal.UnrepresentableStaging)
          _ <- IO.blocking(put(db, heads))
          // A stored row equal to the initial life is none that the product writes, and the forward walks export no record for it.
          _ <- IO.blocking(put(db, pieces.clone().append("epoch", Doc.long(0L))))
          _ <- IO(assertEquals(stored(Pieces, piecesIndex), Some(Incarnation.Initial)))
          _ <- refusedAs(Refusal.ManifestMismatch)
          _ <- IO.blocking(put(db, pieces))
          _ <- IO(assertEquals((stored(Heads, headsIndex), stored(Pieces, piecesIndex)), (Some(dead(1)), Some(dead(2)))))
          _ <- in.verify
        } yield ()
      }
    }
  }

  database.test("a stored initial life of a source whose sealed record has no pieces expectation prevents the verification; the restored store verifies") { db =>
    timed("stray initial life") {
      val other = F.id(805)
      imported(db, seed(Vector(Purged(other, None, Some(dead(1)))))) { in =>
        // The other source's life binds the pieces namespace; the kept source's sealed record has no expectation in it, and no head.
        val stray = lifeRow(db, Pieces, other).clone()
        stray.put("_id", Doc.text(s"l/${b64(Pieces)}/${b64(kept.toString)}"))
        stray.put("epoch", Doc.long(0L))
        stray.put("live", Doc.flag(false))
        stray.put("guard", Doc.text("planted"))
        for {
          _ <- in.readback()
          _ <- IO.blocking(put(db, stray))
          // Read back through the shared evidence reader, before the importer is asked.
          _ <- IO(assertEquals(livesNow(db, piecesIndex).get(kept), Some(Incarnation.Initial)))
          _ <- refused(in.readback(), Refusal.ManifestMismatch)
          _ <- in.unverified
          _ <- IO.blocking(db.store().write(unit => { unit.in(Staged).delete(stray.getString("_id").getValue); () }))
          _ <- IO(assertEquals(livesNow(db, piecesIndex).get(kept), None))
          _ <- in.verify
        } yield ()
      }
    }
  }

  database.test("an interrupted promotion stores nothing of its unit; a reopened importer goes on from the saved progress") { db =>
    timed("interrupted") {
      val (first, second) = (F.id(830), F.id(831))
      val input = seed(Vector(Purged(first, None, Some(dead(2))), Purged(second, None, Some(dead(3)))))
      val abort = new AtomicBoolean(false)
      val seam = new MongoTransfer.Seam {
        override def after(step: MongoTransfer.Step): Unit =
          if (step == MongoTransfer.Step.Products && abort.compareAndSet(true, false)) throw TransferFailure(Refusal.Interrupted)
      }
      fixture(db, input, seam) { (target, slice) =>
        val r = slice.reservation
        def untilFirst(at: Progress): IO[Progress] =
          IO.blocking(livesNow(db, piecesIndex).size).flatMap(n => if (n == 1) IO.pure(at) else target.fill(r, at, Wide).flatMap(e => IO.defer(untilFirst(e.next))))
        for {
          copied <- Pair.copy(target, slice, Wide)
          one <- untilFirst(copied)
          _ <- IO(assertEquals(livesNow(db, piecesIndex), Map(first -> dead(2))))
          // The next unit is the second life's: interrupted after its writes, it stores none of them.
          _ <- IO(abort.set(true))
          _ <- refused(target.fill(r, one, Wide), Refusal.Interrupted)
          _ <- IO {
            assertEquals(livesNow(db, piecesIndex), Map(first -> dead(2)))
            assertEquals((backlog(db, piecesIndex), checkpoint(db, piecesIndex)), (0L, 2L))
          }
          saved <- target.journal(r)
          _ <- IO(assertEquals(saved, one))
          // A reopened importer continues from the saved progress to a verified import.
          _ <- MongoTransferProtocolTest.open(db, input, bounds = Wide).use { fresh =>
            val units = ListBuffer.empty[Measure]
            for {
              _ <- filling(db, fresh, r, one, units)
              _ <- new Imported(fresh, slice, units.toVector).verify
            } yield ()
          }
          _ <- IO {
            assertEquals(livesNow(db, piecesIndex), Map(first -> dead(2), second -> dead(3)))
            assertEquals((backlog(db, piecesIndex), checkpoint(db, piecesIndex)), (0L, 5L))
          }
        } yield ()
      }
    }
  }

  database.test("foreign queued work refuses the establishment of a life, and an occupied slot is no replay; neither stores anything of its unit") { db =>
    timed("foreign work") {
      val (foreign, owned) = (F.id(899), F.id(898))
      val store = db.store()
      MongoRetrieval.prepare(store)
      // Another user of the namespace purged a life and left its work queued.
      store.write(unit => MongoRetrieval.joint(unit, Vector(piecesIndex)) { views =>
        val open = views.head.createIncarnation(foreign.toString, Incarnation.Initial)(true)
        views.head.purgeManifest(foreign.toString, open)
      })
      assertEquals((livesNow(db, piecesIndex), backlog(db, piecesIndex), checkpoint(db, piecesIndex)), (Map(foreign -> dead(1)), 1L, 0L))
      def establish(life: Incarnation): Unit =
        db.store().write(unit => MongoTransferSearchLives.establish(unit, piecesIndex, owned, life, expectationKey(Pieces, owned)))
      assertEquals(intercept[TransferFailure](establish(dead(2))).code, Refusal.TargetChanged)
      assertEquals((livesNow(db, piecesIndex), backlog(db, piecesIndex), checkpoint(db, piecesIndex)), (Map(foreign -> dead(1)), 1L, 0L))
      // The owner of that work takes it; now the life is established, with the settling of each of its two cycles.
      assertEquals(db.store().write(unit => piecesIndex.on(unit).collectManifest(0L)), ManifestCollection(1L, true, 0))
      establish(dead(2))
      assertEquals((livesNow(db, piecesIndex), backlog(db, piecesIndex), checkpoint(db, piecesIndex)), (Map(foreign -> dead(1), owned -> dead(2)), 0L, 3L))
      // The slot is occupied: the same life again is refused, not taken for a replay.
      assertEquals(intercept[TransferFailure](establish(dead(2))).code, Refusal.TargetChanged)
      assertEquals((livesNow(db, piecesIndex), backlog(db, piecesIndex), checkpoint(db, piecesIndex)), (Map(foreign -> dead(1), owned -> dead(2)), 0L, 3L))
    }
  }
}
