package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{MessageChain, ResumableSha256, SessionProjection, UploadFixtures, UploadValidation, Uploads, Wire}
import chronicle.api.{IngestRequest, Message}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F, TransferPairSupport as Pair}
import com.mongodb.client.{MongoClient, MongoClients}
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.bson.{BsonDocument, BsonInt32}
import ponygirls.mongodb.{Doc, ReadUnit, ServerSuite, TestDatabase}
import ponygirls.retrieval.{Incarnation, ManifestRecord, RetrievalError, StageToken, UnavailableReason}
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.retrieval.mongodb.{MongoManifestImportEvidence as Evidence, MongoRetrieval}
import ponygirls.retrieval.mongodb.MongoManifestReverse.{ByteBudget, PageRequest, RowLimit, SlotCount}

/** The importer's target export reads the physical search evidence: a stray stored life, a range beyond a root's declared
  * tail and two swapped by-id addresses each defeat the readback of a real native import, which is otherwise accepted.
  * Every plant is written in the store's own stored form and read back through the shared evidence reader (and the
  * fixture's own client) before the importer is asked. The native fixture imports a live source with its installed head
  * and tombstoned sources, one with a stored sparse life and one that is initial by default; imports of a PostgreSQL
  * archive, with several roots and carried publications, are the pair suites. */
final class MongoTransferSearchPhysicalEvidenceTest extends ServerSuite {
  import MongoTransferRegistryImportFixtures.{basic, config, refused, One, Wide}

  private val Heads = SessionProjection.headsNamespace
  private val Staged = MongoRetrieval.Staged
  private val retrieval = MongoTransferSearchHeads.retrieval
  private val owner = "a"
  private val live = F.id(701)
  private val sparse = F.id(702)
  private val initialByDefault = F.id(703)
  private val stray = F.id(704)
  private val Request = PageRequest(RowLimit(16), ByteBudget(2L * 1024 * 1024))

  private def timed[A](name: String)(run: => A): A = {
    val start = System.nanoTime()
    val load = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    try run finally println(f"physical evidence $name%s ${(System.nanoTime() - start) / 1000000.0}%.1f ms at load $load%s")
  }

  /** One live source with its installed head (the importer's own projection of the archived revision), a tombstoned source
    * with a stored sparse life and a tombstoned source that has no row at all. */
  private def seed(tags: Int): F.Seed = {
    val source = UploadFixtures.source()
    val content = UploadFixtures.Content(List("""{"id":"parent","uuid":"other"}"""), List(Message("m", Some("parent"), "user", "alpha beta", None, 0)))
    val plain = UploadFixtures.request(source, 0, content)
    val request: IngestRequest = plain.copy(metadata = plain.metadata.copy(title = "needle", tags = List.tabulate(tags)(i => s"t$i")))
    val origin = ArchiveOrigin.Epoch(UUID.randomUUID())
    val id = RevisionId(live, 1)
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
      Record.Source(live, owner, Uploads.sourceKey(source), 1, None, false),
      Record.Origin(origin, live, Some("session.jsonl"), messages.size, content.lines.size),
      Record.RecordKey(origin, 0, Digest.hash(utf8("parent"))), Record.RecordKey(origin, 0, Digest.hash(utf8("other"))),
      Record.File(file, F.ref(bytes)),
      Record.Source(sparse, owner, Uploads.sourceKey(UploadFixtures.source()), 4, None, true),
      Record.Source(initialByDefault, owner, Uploads.sourceKey(UploadFixtures.source()), 4, None, true)) ++
      messages.zipWithIndex.map((m, i) => Record.Message(origin, i, m.id, Value.SemanticJson(Wire.encode(Message.codecJson, m)))) ++
      bytes.grouped(BlockBytes).zipWithIndex.map((part, i) => Record.FileBlock(file, i.toLong * BlockBytes, part))
    val projected = MongoTransferSearchHeadsRows.projection(live, 1, owner, request, prefix.messageTime)
    val named = MongoTransferSearchHeadsRows.index(live, 1)
    val described = MongoTransferSearchHeadsRows.description(projected)
    val search: Vector[Record] = Vector(
      Record.IndexExpectation(Heads, live, 0L, true, Some(owner), None, None, IndexPolicy.Install, Some(named), Some(described)),
      Record.IndexExpectation(Heads, sparse, 0L, true, Some(owner), None, None, IndexPolicy.Absent, None, None),
      Record.IndexInstallation(named, 0L, None, None, projected.owners.toVector, projected.admissionOwner, InstallationState.Installed,
        projected.chunks.size, Digest.parse(MongoTransferSearchHeadsRows.progress(projected).digest), described, None, LexicalRule.id, None)) ++
      projected.chunks.zipWithIndex.map((c, slot) => MongoTransferSearchHeadsRows.piece(named, slot, c, owner))
    val base = basic(config)
    base.copy(records = base.records ++ archive ++ search)
  }

  private final class Imported(val target: MongoTransfer, val slice: Pair.Slice) {
    val installation: Record.IndexInstallation = slice.rows(Kind.IndexInstallation).head.asInstanceOf[Record.IndexInstallation]
    val slots: Vector[Record.IndexPiece] = slice.rows(Kind.IndexPiece).collect { case p: Record.IndexPiece => p }.sortBy(_.slot)
    def witness: IO[ExportWitness.Target] = target.exporting(One)(view => IO(view.witness.asInstanceOf[ExportWitness.Target]))
    def readback(bounds: Bounds = One): IO[ReadbackWitness] = target.exporting(bounds)(ReadbackWitness.scan(slice.manifest, _, bounds))
    /** The readback with the number of pages it read before it ended. */
    def counted(bounds: Bounds = One): IO[(Either[Throwable, ReadbackWitness], Int)] = {
      val pages = new AtomicInteger
      target.exporting(bounds) { view =>
        val watching = new ExportView {
          def witness = view.witness
          def requireUnchanged = view.requireUnchanged
          def validateClosure = view.validateClosure
          def page(kind: Kind, after: Option[Cursor]) = IO(pages.incrementAndGet()) *> view.page(kind, after)
          def fileWindow(file: FileId, offset: Long, length: Int) = view.fileWindow(file, offset, length)
        }
        ReadbackWitness.scan(slice.manifest, watching, bounds).attempt
      }.map(result => result -> pages.get)
    }
  }

  private def fill(target: MongoTransfer, r: Reservation, progress: Progress): IO[Unit] = progress.phase match {
    case Phase.Ready => IO.unit
    case _ => target.fill(r, progress, Wide).flatMap(entry => IO.defer(fill(target, r, entry.next)))
  }

  /** Imports the seed through the importer's own copy and fill, to Ready. */
  private def imported(db: TestDatabase, tags: Int = 3)(work: Imported => IO[Unit]): Unit = {
    val input = seed(tags)
    MongoTransferProtocolTest.open(db, input, bounds = Wide).use { target => for {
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
      slice = Pair.Slice(read, manifest, Reservation(frozen, manifest.root), rows)
      copied <- Pair.copy(target, slice, Wide)
      _ <- fill(target, slice.reservation, copied)
      _ <- work(new Imported(target, slice))
    } yield () }.unsafeRunSync()
  }

  private def stored(db: TestDatabase, prefix: String) = db.rows(Staged).filter(_.getString("_id").getValue.startsWith(prefix))
  private def lives(db: TestDatabase): Vector[Evidence.StoredLife] = db.store().read(Evidence.reader.lives(_, retrieval, None, Request))
  /** What the importer expects of the installed root, taken from the adapter's own forward reads. */
  private def binding(db: TestDatabase): Evidence.RangeBinding = db.store().read { unit =>
    val r: ManifestRecord = retrieval.reads(unit).manifestRecords(None, 1).head
    Evidence.RangeBinding(StageToken(retrieval.namespace, r.source, r.incarnation, r.head.pin.version, r.head.pin.id), r.head, SlotCount(r.chunkCount))
  }
  private def addresses(db: TestDatabase, count: Int): Vector[Evidence.ChunkAddress] = {
    val bound = binding(db)
    db.store().read(Evidence.reader.addresses(_, retrieval, bound, Evidence.AddressWindow(Evidence.LogicalSlot(0), SlotCount(count)), Request))
  }
  private def forwardPieces(db: TestDatabase) = db.store().read { unit =>
    val reads = retrieval.reads(unit)
    val r = reads.manifestRecords(None, 1).head
    reads.manifestPieces(r.source, r.head.pin, 0, r.chunkCount)
  }
  private def plant(db: TestDatabase)(rows: org.bson.BsonDocument*): Unit = db.store().write(unit => rows.foreach(unit.in(Staged).put))

  private def unverified(db: TestDatabase, in: Imported): IO[Unit] = in.target.standing(Some(in.slice.reservation.id)).map {
    case TargetStanding.Reserved(_, progress) => assertEquals(progress.phase, Phase.Ready)
    case other => fail(s"the target stands as $other")
  }

  database.test("a clean import with a sparse life, an initial default and an installed head reaches Verified") { db =>
    timed("clean") {
      imported(db) { in => for {
        _ <- IO {
          assert(in.slots.size >= 3, "the fixture needs several chunks")
          assertEquals(lives(db).map(_.source).toSet, Set(live.toString, sparse.toString))
          assertEquals(db.store().read(unit => retrieval.reads(unit).incarnation(initialByDefault.toString)), Incarnation.Initial)
        }
        wide <- in.readback(Wide)
        one <- in.readback(One)
        verified <- in.target.verifyAt(in.slice.reservation, one)
        standing <- in.target.standing(Some(in.slice.reservation.id))
        _ <- IO { assertEquals(standing, TargetStanding.Verified(verified)); assertEquals(wide.readHead, one.readHead) }
      } yield () }
    }
  }

  database.test("a stored life of a source that is not in the archive defeats the readback; a known source initial by default does not") { db =>
    timed("stray life") {
      imported(db) { in => for {
        clean <- in.counted()
        _ <- IO(assert(clean._1.isRight && clean._2 > 0))
        _ <- IO.blocking(db.store().write(unit => retrieval.on(unit).createIncarnation(stray.toString, Incarnation.Initial)(true)))
        _ <- IO {
          // Read back before the importer is asked: the shared reader sees the row, the forward readers' enumeration does not.
          assertEquals(lives(db).map(_.source).toSet, Set(live.toString, sparse.toString, stray.toString))
          assertEquals(db.store().read(unit => retrieval.reads(unit).manifestRecords(None, 10)).map(_.source), List(live.toString))
        }
        found <- in.counted()
        _ <- IO {
          val refusal = found._1.left.toOption.collect { case e: TransferFailure => e }.getOrElse(fail("the readback was accepted"))
          assertEquals(refusal.code, Refusal.MissingLink)
          assertEquals(refusal.kind, Some(Kind.IndexExpectation))
          assertEquals(refusal.range, Some(rangeOf(Key(Kind.IndexExpectation, Vector(Part.Text(Heads), Part.Id(stray))))))
          assertEquals(found._2, 0)
        }
        _ <- unverified(db, in)
      } yield () }
    }
  }

  database.test("a range beyond the declared tail defeats the readback, also behind a page that satisfied the declared count") { db =>
    timed("range beyond the tail") {
      imported(db) { in => for {
        clean <- in.counted()
        _ <- IO(assert(clean._1.isRight && clean._2 > 0))
        declared = in.installation.pieceCount
        _ <- IO.blocking {
          val range = stored(db, "r/").head
          val id = range.getString("_id").getValue
          plant(db)(range.clone().append("_id", Doc.text(id.substring(0, id.lastIndexOf('/') + 1) + "%019d".format(declared))).append("first", Doc.int(declared)))
        }
        _ <- IO {
          assertEquals(stored(db, "r/").map(_.getInt32("first").getValue), Vector(0, declared))
          val bound = binding(db)
          // A page of one range satisfies the declared count and is no end; the next page shows what is beyond it.
          val one = Request.copy(rows = RowLimit(1))
          val first = db.store().read(Evidence.reader.ranges(_, retrieval, bound, None, one))
          assertEquals((first.ranges.map(r => (r.first.value, r.count.value)), first.exhausted, first.coverage), (Vector((0, declared)), false, Evidence.Coverage.Open(SlotCount(declared))))
          val second = db.store().read(Evidence.reader.ranges(_, retrieval, bound, first.cursor, one))
          assert(second.coverage match { case Evidence.Coverage.Faulted(_: Evidence.Fault.Surplus) => true; case _ => false })
        }
        found <- in.counted()
        _ <- IO {
          val refusal = found._1.left.toOption.collect { case e: TransferFailure => e }.getOrElse(fail("the readback was accepted"))
          assertEquals(refusal.code, Refusal.InvalidDensity)
          assertEquals(refusal.kind, Some(Kind.IndexInstallation))
          assertEquals(refusal.range, Some(rangeOf(key(in.installation))))
          assertEquals(found._2, 0)
        }
        _ <- unverified(db, in)
      } yield () }
    }
  }

  database.test("two swapped by-id addresses with unchanged dense samples defeat the readback") { db =>
    timed("swapped addresses") {
      imported(db) { in => for {
        clean <- in.counted()
        _ <- IO(assert(clean._1.isRight && clean._2 > 0))
        before <- IO(forwardPieces(db))
        _ <- IO.blocking {
          val Vector(zero, one) = Vector("/MA", "/MQ").map(tail => stored(db, "u/").find(_.getString("_id").getValue.endsWith(tail)).get): @unchecked
          assertEquals((zero.getInt32("slot").getValue, one.getInt32("slot").getValue), (0, 1))
          plant(db)(zero.clone().append("slot", Doc.int(1)), one.clone().append("slot", Doc.int(0)))
        }
        _ <- IO {
          val Vector(zero, one) = Vector("/MA", "/MQ").map(tail => stored(db, "u/").find(_.getString("_id").getValue.endsWith(tail)).get): @unchecked
          assertEquals((zero.getInt32("slot").getValue, one.getInt32("slot").getValue), (1, 0))
          assertEquals(forwardPieces(db), before)
          val read = addresses(db, in.slots.size)
          assertEquals(read.map(_.chunk), in.slots.map(_.id))
          assertEquals(read.map(_.agrees).take(2), Vector(false, false))
          assert(read.drop(2).forall(_.agrees))
        }
        found <- in.counted()
        _ <- IO {
          val refusal = found._1.left.toOption.collect { case e: TransferFailure => e }.getOrElse(fail("the readback was accepted"))
          assertEquals(refusal.code, Refusal.InvalidDensity)
          assertEquals(refusal.kind, Some(Kind.IndexPiece))
          assertEquals(refusal.range, Some(rangeOf(key(in.slots.head))))
          assertEquals(found._2, 0)
        }
        _ <- unverified(db, in)
      } yield () }
    }
  }

  // ---------------------------------------------------------------------------------------------------------------
  // The sweep itself, driven step by step on the import above.

  private val headsSpace = MongoTransferSearchPhysicalEvidence.Space(retrieval, new MongoTransferSearchHeadsRead().rootExpectation)

  /** One unit of the sweep as the server saw it. */
  private final case class Measure(millis: Double, keys: Long, documents: Long, returned: Long, statements: Long)
  private def number(document: BsonDocument, name: String): Long = Option(document.get(name)).filter(_.isNumber).fold(-1L)(_.asNumber.longValue)
  private def served(client: MongoClient): (Long, Long, Long) = {
    val metrics = client.getDatabase("admin").runCommand(new BsonDocument("serverStatus", new BsonInt32(1)), classOf[BsonDocument]).getDocument("metrics")
    def section(name: String): BsonDocument = Option(metrics.get(name)).filter(_.isDocument).fold(new BsonDocument())(_.asDocument)
    (number(section("queryExecutor"), "scanned"), number(section("queryExecutor"), "scannedObjects"), number(section("document"), "returned"))
  }
  private def statements(db: TestDatabase): Long = Vector("find", "aggregate", "getMore").map(db.ran).sum

  /** Runs the sweep to its end or its refusal, each step in a unit of its own as the export borrows them. */
  private def sweep(db: TestDatabase, evidence: MongoTransferSearchPhysicalEvidence, at: ExportWitness.Target, limits: Bounds): (Vector[Measure], Option[Throwable]) = {
    val store = db.store()
    val client = MongoClients.create(db.server.uri)
    try {
      val done = Vector.newBuilder[Measure]
      @annotation.tailrec def loop(after: Option[String], steps: Int): Option[Throwable] = {
        assert(steps < 2000, "the sweep does not end")
        val (keysBefore, documentsBefore, returnedBefore) = served(client)
        val statementsBefore = statements(db)
        val start = System.nanoTime()
        val step: Either[Throwable, Option[String]] = try Right(store.read(evidence.step(_, at, after, limits))) catch { case e: Throwable => Left(e) }
        val millis = (System.nanoTime() - start) / 1e6
        val (keys, documents, returned) = served(client)
        done += Measure(millis, keys - keysBefore, documents - documentsBefore, returned - returnedBefore, statements(db) - statementsBefore)
        step match {
          case Right(Some(next)) => loop(Some(next), steps + 1)
          case Right(None) => None
          case Left(error) => Some(error)
        }
      }
      val ended = loop(None, 0)
      done.result() -> ended
    } finally client.close()
  }
  private def report(label: String, units: Vector[Measure]): Unit = {
    val load = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    val longest = units.maxBy(_.millis)
    println(f"physical evidence $label%s: ${units.size}%d units, ${units.map(_.millis).sum}%.1f ms in all, longest unit ${longest.millis}%.1f ms " +
      s"(${units.indexOf(longest)}), most documents examined ${units.map(_.documents).max}, most keys examined ${units.map(_.keys).max}, " +
      s"most statements ${units.map(_.statements).max}, in all ${units.map(_.documents).sum} documents, ${units.map(_.keys).sum} keys, " +
      s"${units.map(_.returned).sum} returned, ${units.map(_.statements).sum} statements, load $load")
  }

  private def reading(onPage: Evidence.RangePage => Evidence.RangePage = identity,
      onWindow: Vector[Evidence.ChunkAddress] => Vector[Evidence.ChunkAddress] = identity,
      denyIf: Evidence.RangePage => Boolean = _ => false): Evidence.Reader = new Evidence.Reader {
    private val real = Evidence.reader
    def life(unit: ReadUnit, namespace: MongoRetrieval, source: String, bound: Evidence.Bound) = real.life(unit, namespace, source, bound)
    def lives(unit: ReadUnit, namespace: MongoRetrieval, after: Option[Evidence.LifePosition], request: PageRequest) =
      real.lives(unit, namespace, after, request)
    def ranges(unit: ReadUnit, namespace: MongoRetrieval, binding: Evidence.RangeBinding, after: Option[Evidence.RangeCursor], request: PageRequest) = {
      val page = real.ranges(unit, namespace, binding, after, request)
      if (denyIf(page)) throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
      onPage(page)
    }
    def addresses(unit: ReadUnit, namespace: MongoRetrieval, binding: Evidence.RangeBinding, window: Evidence.AddressWindow, request: PageRequest) =
      onWindow(real.addresses(unit, namespace, binding, window, request))
  }

  database.test("a sweep ends only after the empty read of the last root, and the reader's evidence is never completed by the importer") { db =>
    timed("denied and altered reads") {
      imported(db) { in => for {
        at <- in.witness
        _ <- IO.blocking {
          val clean = sweep(db, new MongoTransferSearchPhysicalEvidence(Vector(headsSpace)), at, One)
          assertEquals(clean._2, None)
          // The empty page after the last range is a read of its own: with that read denied there is no end.
          val denied = sweep(db, new MongoTransferSearchPhysicalEvidence(Vector(headsSpace), reading(denyIf = _.exhausted)), at, One)
          assertEquals(denied._2.collect { case e: RetrievalError => e.reason }, Some(Some(UnavailableReason.DeadlineExceeded)))
          // A page that returned rows is no end, whatever coverage the reader's answer claims.
          val claimed = sweep(db, new MongoTransferSearchPhysicalEvidence(Vector(headsSpace),
            reading(onPage = page => if (page.exhausted) page else page.copy(coverage = Evidence.Coverage.Exact))), at, One)
          assertEquals(claimed._2.collect { case e: TransferFailure => (e.code, e.kind, e.range) },
            Some((Refusal.InvalidDensity, Some(Kind.IndexInstallation), Some(rangeOf(key(in.installation))))))
          // A window that is short of its slots is refused at the first slot it lacks.
          val short = sweep(db, new MongoTransferSearchPhysicalEvidence(Vector(headsSpace), reading(onWindow = _.dropRight(1))), at, One)
          assertEquals(short._2.collect { case e: TransferFailure => (e.code, e.kind, e.range) },
            Some((Refusal.InvalidDensity, Some(Kind.IndexPiece), Some(rangeOf(key(in.slots.head))))))
        }
      } yield () }
    }
  }

  database.test("a continuation belongs to its witness snapshot: a moved head cannot continue it, nor can the view that made it go on") { db =>
    timed("moved head") {
      imported(db) { in =>
        val evidence = new MongoTransferSearchPhysicalEvidence(Vector(headsSpace))
        for {
          first <- in.target.exporting(One) { view => for {
            at <- IO(view.witness.asInstanceOf[ExportWitness.Target])
            token <- IO.blocking(db.store().read(evidence.step(_, at, None, One)))
            _ <- IO(assert(token.nonEmpty))
            // The same life row put again: the store's head moves and nothing else does.
            _ <- IO.blocking(plant(db)(stored(db, "l/").head))
            _ <- refused(view.validateClosure, Refusal.TargetChanged)
          } yield at -> token }
          second <- in.witness
          _ <- IO.blocking {
            assertNotEquals(second.snapshot, first._1.snapshot)
            val error = intercept[TransferFailure](db.store().read(evidence.step(_, second, first._2, One)))
            assertEquals(error.code, Refusal.InvalidCursor)
            assert(db.store().read(evidence.step(_, second, None, One)).nonEmpty)
          }
        } yield ()
      }
    }
  }

  test("the address check follows a carried range's offset across repaged windows and refuses a slot that leaves its range") {
    def at(slot: Int, origin: String, physical: Int, marker: Evidence.Marker = Evidence.Marker.Agrees) =
      Evidence.ChunkAddress(Evidence.LogicalSlot(slot), slot.toString, Evidence.OriginId(origin), Evidence.PhysicalSlot(physical), marker)
    // Three ranges: [0,3) of origin a from 0, [3,6) of origin b from a nonzero offset, [6,8) of origin a again from 3.
    val placed = Vector(at(0, "a", 0), at(1, "a", 1), at(2, "a", 2), at(3, "b", 5), at(4, "b", 6), at(5, "b", 7), at(6, "a", 3), at(7, "a", 4))
    val starts = Set(0, 3, 6)
    val chunks = placed.map(_.chunk)
    def check(from: Int, until: Int, found: Vector[Evidence.ChunkAddress] = placed, expected: Vector[String] = chunks) =
      MongoTransferSearchPhysicalEvidence.discrepancy(found.slice(from, until), from, expected.slice(from, until), starts, Option.when(from > 0)(found(from - 1)))
    assertEquals(check(0, 8), None)
    assertEquals(Vector((0, 2), (2, 5), (5, 8)).map((from, until) => check(from, until)), Vector(None, None, None))
    assertEquals(check(0, 8, placed.updated(4, at(4, "b", 8))), Some(4))
    assertEquals(check(0, 8, placed.updated(4, at(4, "a", 6))), Some(4))
    assertEquals(check(0, 8, placed.updated(1, at(1, "a", 3))), Some(1))
    // A slot that starts a range may begin anywhere, also where the range before it left off.
    assertEquals(check(0, 8, placed.updated(6, at(6, "b", 8)).updated(7, at(7, "b", 9))), None)
    assertEquals(check(0, 8, placed.updated(6, at(6, "b", 8))), Some(7))
    assertEquals(check(0, 8, placed.updated(5, at(5, "b", 7, Evidence.Marker.Elsewhere(Evidence.OriginId("b"), Evidence.PhysicalSlot(6))))), Some(5))
    assertEquals(check(0, 8, placed.updated(2, at(2, "a", 2, Evidence.Marker.Missing))), Some(2))
    assertEquals(check(0, 8, placed, chunks.updated(7, "other")), Some(7))
    assertEquals(MongoTransferSearchPhysicalEvidence.discrepancy(placed.take(3), 0, chunks.take(4), starts, None), Some(3))
    assertEquals(MongoTransferSearchPhysicalEvidence.discrepancy(placed.take(4), 0, chunks.take(3), starts, None), Some(3))
  }

  database.test("measure the combined sweep over one large root, a bounded window and one whole refusal") { db =>
    timed("measured sweep") {
      imported(db, tags = 1000) { in => for {
        _ <- IO(assert(in.slots.size > 256, "the root needs more than one full window"))
        at <- in.witness
        _ <- IO.blocking {
          val clean = sweep(db, new MongoTransferSearchPhysicalEvidence(Vector(headsSpace)), at, Wide)
          assertEquals(clean._2, None)
          report(s"clean sweep of ${in.slots.size} slots in windows of ${Wide.records}", clean._1)
        }
        _ <- IO.blocking {
          val ids = Vector(in.slots.size - 2, in.slots.size - 1).map { slot =>
            val tail = "/" + java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(slot.toString.getBytes(java.nio.charset.StandardCharsets.UTF_8))
            stored(db, "u/").find(_.getString("_id").getValue.endsWith(tail)).get
          }
          plant(db)(ids.head.clone().append("slot", ids.last.get("slot")), ids.last.clone().append("slot", ids.head.get("slot")))
        }
        again <- in.witness
        _ <- IO.blocking {
          val whole = sweep(db, new MongoTransferSearchPhysicalEvidence(Vector(headsSpace)), again, Wide)
          assertEquals(whole._2.collect { case e: TransferFailure => (e.code, e.kind) }, Some((Refusal.InvalidDensity, Some(Kind.IndexPiece))))
          report("whole refusal at the last two slots", whole._1)
        }
        _ <- unverified(db, in)
      } yield () }
    }
  }
}
