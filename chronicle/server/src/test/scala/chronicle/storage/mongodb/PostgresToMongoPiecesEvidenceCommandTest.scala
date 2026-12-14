package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.api.{ContentView, SearchFilter, SearchMode, SearchQuery}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F, TransferPairSupport}
import com.mongodb.client.MongoClients
import io.circe.Json
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoLimits, ServerSuite, TestDatabase}
import ponygirls.retrieval.{EpochSeconds, HeldAccess, ReadDeadline, RetrievalMode, RetrievalQuery, SourceAdmission, SourceIds, StageToken}
import ponygirls.retrieval.mongodb.{MongoManifestImportEvidence as Evidence, MongoRetrieval}
import ponygirls.retrieval.mongodb.MongoManifestReverse.{ByteBudget, FirstSlot, PageRequest, RowLimit, SlotCount}
import ponygirls.runtime.DatabaseWait
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The operator command of the store transfer (`TransferCommand.execute`, a test release that names MongoDB's real
  * opener; the shipped entrance stays closed) from a real owned PostgreSQL to a real owned MongoDB, over the whole
  * frozen source and unsliced, with one small PostgreSQL-written publication in the stored vector form `piece`:
  *
  *  - a clean transfer, observed at Verified (before the command retires the source) and then at Retired and Complete
  *    through fresh handles on both databases, with the installed pieces read through the importer's own product reads;
  *  - the same archive with one native range planted at the declared end of the PIECES index root, at the moment the
  *    target is Ready and before its first readback: the command refuses it at the target's readback, verifies,
  *    retires and completes nothing.
  *
  * The observer decorates the very importer that the opener returned and delegates every call; nothing is injected in
  * place of the source, the seal, the progress or the terminal decision. This does not certify held or omitted pieces,
  * flat pins, tag deltas, caps, advanced lives, the stored form `text`, Files placement or signal delivery.
  *
  * MongoDB's shared search door refuses every hit of an imported publication on this base (`projection`: the importer
  * seeds another profile id than the generation's); it is neither asserted nor worked around here. */
final class PostgresToMongoPiecesEvidenceCommandTest extends ServerSuite {
  // Two cases; the slower, the clean transfer, completed in 75.4 s at a host load of 39.8 to 36.4 on 14 December 2026
  // (the damaged one in 55.2 s). Three times the largest, rounded up to 15 s (Q626). Set by the coordinator.
  override val munitTimeout = 240.seconds

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def same(obtained: Any, expected: Any, clue: => Any = ""): Unit = assertEquals[Any, Any](obtained, expected, clue)
  private def loadavg: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = loadavg; val started = System.nanoTime()
    try body finally println(f"pieces evidence command case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $loadavg")
  }
  private def names(dir: Path): Set[String] = Using.resource(Files.list(dir))(_.iterator().asScala.map(_.getFileName.toString).toSet)

  private val Pieces = SessionProjection.piecesNamespace
  private val owner = "a"

  /** What the target's native units cost, by phase: the evidence each committed unit returned. */
  private final class Measure {
    private val rows = ListBuffer.empty[(String, Double, NativeCost.Mongo)]
    def add(label: String, seconds: Double, cost: NativeCost.Mongo): Unit = synchronized { rows += ((label, seconds, cost)); () }
    def summary: String = synchronized {
      val limits = MongoLimits.production
      rows.toList.groupBy(_._1).toList.sortBy(_._1).map { (label, all) =>
        val costs = all.map(_._3)
        f"$label: units=${all.size} total=${all.map(_._2).sum}%.1f s longest=${all.map(_._2).max}%.2f s documents=${costs.map(_.documents).sum} (largest unit ${costs.map(_.documents).max} of ${limits.unitDocuments}) " +
          f"indexEntries=${costs.map(_.indexEntries).sum} (largest unit ${costs.map(_.indexEntries).max} of ${limits.unitIndexEntries}) bson=${costs.map(_.bsonBytes).sum} (largest unit ${costs.map(_.bsonBytes).max})"
      }.mkString("\n    ")
    }
  }

  /** What the observer saw and where a case watches: the hooks run after the real native call returned, and a failure
    * of one (the command would only report an unknown outcome) is kept here for the case to raise. */
  private final class Seen {
    @volatile var installations: Vector[Record.IndexInstallation] = Vector.empty
    @volatile var slots: Vector[Record.IndexPiece] = Vector.empty
    @volatile var sealedManifest: Option[SealedManifest] = None
    @volatile var phase: Option[String] = None
    @volatile var verified: Option[Verified] = None
    @volatile var failure: Option[Throwable] = None
    @volatile var afterFill: (StoreImport, Reservation, JournalEntry) => Unit = (_, _, _) => ()
    @volatile var afterVerify: (Reservation, ReadbackWitness, Verified) => Unit = (_, _, _) => ()
    def guarded[A](work: => A): A = try work catch {
      case e: Throwable => synchronized { if (failure.isEmpty) failure = Some(e) }; throw e
    }
    def raise(): Unit = failure.foreach(e => throw e)
  }

  /** The very importer that the opener observed, delegating every method; the hooks, the reading of the source's own
    * pieces at the preflight and the measurement are added. */
  private final class Tap(base: StoreImport, seen: Seen, measure: Measure) extends StoreImport {
    private def measured(label: String)(work: IO[JournalEntry]): IO[JournalEntry] = work.timed.map { (took, entry) =>
      entry.evidence match {
        case CommitEvidence.Mongo(_, cost) => measure.add(label, took.toNanos / 1e9, cost)
        case _ => ()
      }
      entry
    }
    private def all(source: ExportView, kind: Kind): IO[Vector[Record]] = {
      def loop(after: Option[Cursor], acc: Vector[Record]): IO[Vector[Record]] = source.page(kind, after).flatMap { page =>
        val next = acc ++ page.records
        page.next.fold(IO.pure(next))(c => loop(Some(c), next))
      }
      loop(None, Vector.empty)
    }
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    /** The source's own index rows are read from the frozen view that the command hands to the preflight (a read of the
      * very source, before anything is written to the target), then the importer is asked as it was. */
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = for {
      installations <- all(source, Kind.IndexInstallation)
      slots <- all(source, Kind.IndexPiece)
      _ <- IO {
        seen.installations = installations.collect { case r: Record.IndexInstallation => r }
        seen.slots = slots.collect { case r: Record.IndexPiece => r }
        seen.sealedManifest = Some(manifest)
      }
      admitted <- base.preflight(reservation, manifest, source)
    } yield admitted
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission)
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = measured("Copy")(base.commit(unit))
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] =
      measured(progress.phase match { case _: Phase.Link => "Link"; case _ => "Fill" })(base.fill(reservation, progress, bounds))
        .flatTap(entry => IO.blocking(seen.guarded(seen.afterFill(base, reservation, entry))))
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] =
      base.verifyAt(reservation, witness).flatTap(v => IO.blocking(seen.guarded(seen.afterVerify(reservation, witness, v))))
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] = base.complete(verified, retirement, root)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  private final case class Ran(code: Int, out: List[String], err: List[String], timings: String, seconds: Double) {
    def text: String = (out ++ err).mkString("\n")
    private def refusedLine: List[String] = err.find(_.contains(" refused code=")).toList.flatMap(_.split(" ").toList)
    private def token(name: String): Option[String] = refusedLine.find(_.startsWith(name + "=")).map(_.drop(name.length + 1))
    def refusal: Option[String] = token("code")
    def kind: Option[String] = token("kind")
    def range: Option[String] = token("range")
    def phase: Option[String] = token("phase")
    def sealedLine: Option[String] = err.find(_.contains(" sealed records="))
  }
  private val Steps = List("Inspect", "Freeze", "Seal", "Preflight", "Reserve", "Copy", "Link", "Fill", "Readback", "Verify", "Retire", "Complete")
  private def phasesOf(ran: Ran): List[String] = ran.err.flatMap(_.split(" phase=").lift(1)).map(_.takeWhile(_ != '(')).foldRight(List.empty[String]) {
    (phase, rest) => if (rest.headOption.contains(phase)) rest else phase :: rest
  }
  /** The seconds from each reported phase to the next, summed by phase name, in the order of first appearance. */
  private def timings(marks: List[(String, Long)], end: Long): String = {
    val spans = marks.zip(marks.drop(1).map(_._2) :+ end).map { case ((phase, at), next) => phase.takeWhile(_ != '(') -> (next - at) / 1e9 }
    val totals = spans.groupMapReduce(_._1)(_._2)(_ + _)
    spans.map(_._1).distinct.map(phase => f"$phase ${totals(phase)}%.1f").mkString(", ")
  }

  private final class World(val mongo: TestDatabase, val config: Config, val db: Database, val dir: Path) {
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    val archive: UUID = run(new PostgresTransferFence(db, TransferPairSupport.inputs(config, db).binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val stop = new AtomicBoolean(false)
    val opened = new AtomicInteger(0)
    val seen = new Seen
    val measure = new Measure

    def mongoJson(database: String): Json = Json.obj("url" -> Json.fromString(mongo.endpoint.uri), "database" -> Json.fromString(database))
    def json: Json = TransferCommandTestInputs.put(TransferCommandTestInputs.settings(config, archive, scratch), "mongodb", mongoJson(mongo.endpoint.database))
    def spec(file: Json, freeze: FreezeId, mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, freeze)), file)
    val authority: TransferCommandBindings.Authority = run(TransferCommandBindings.source(spec(json, id, "run")).use(s => IO.pure(s.authority)))

    /** The production check of the scratch path from the filesystem root, where this fixture's ancestry passes it; where
      * it does not (an ancestor of the worktree that others can write), the private directory of this case is the pinned
      * ancestor and the check descends from it. */
    val checkScratch: Path => Path = {
      val production = try { TransferCommandBindings.checkedScratch(scratch); true } catch { case TransferCommandConfig.Invalid(_) => false }
      println(if (production) "scratch: the production check from the filesystem root passed"
        else "scratch: the production check from the filesystem root refused this ancestry; pinned at the private fixture directory of the case")
      if (production) TransferCommandBindings.checkedScratch else (p: Path) => TransferCommandBindings.checkedScratchWithin(dir, p)
    }

    val release: Release = Release(Some(new Opener {
      def open(target: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
        MongoCommandEndpoint.opener.open(target, request).map { native =>
          opened.incrementAndGet()
          new Native(native.observed, new Tap(native.importer, seen, measure))
        }
    }), None)

    def invoke(mode: String): Ran = {
      val path = dir.resolve("config.json")
      Files.writeString(path, json.noSpaces)
      val out, err = ListBuffer.empty[String]
      val marks = ListBuffer.empty[(String, Long)]
      val started = System.nanoTime()
      val code = run(TransferCommand.execute(TransferCommandTestInputs.invocation(path.toString, mode, id), release, IO(stop.get()),
        line => IO { out.synchronized { out += line }; () },
        line => IO {
          err.synchronized { err += line }
          line.split(" phase=").lift(1).foreach { p => marks.synchronized { marks += (p -> System.nanoTime()) }; seen.phase = Some(p.takeWhile(_ != '(')) }
          ()
        }, checkScratch))
      val total = (System.nanoTime() - started) / 1e9
      val spans = timings(marks.toList, System.nanoTime())
      println(f"  command '$mode' exit ${code.code} in $total%.1f s (load $loadavg): $spans")
      Ran(code.code, out.toList, err.toList, spans, total)
    }

    private def fresh[A](read: PostgresTransferFence => IO[A]): A =
      Using.resource(new Database(config, IndexProfileCatalog.current(config)))(d => run(read(new PostgresTransferFence(d, authority.bindings))))
    def sourceNow(): SourceStanding = fresh(_.standing)
    def evidenceNow(freeze: FreezeId = id): SourceTerminalEvidence = fresh(_.terminalEvidence(freeze))

    def request(frozen: Option[Frozen]): NativeRequest = new NativeRequest(authority, archive, id, frozen, Bounds.Production)
    def targetNow(frozen: Option[Frozen]): TransferCommandBindings.ObservedTarget =
      run(MongoCommandEndpoint.inspect(mongo.endpoint, DatabaseWait.defaultBound, request(frozen)).use(IO.pure))
    /** The target's standing, read through a freshly opened importer, without the command's own check of a saved standing
      * (which refuses a target that a foreign write has moved). */
    def standingNow(): TargetStanding =
      run(MongoTransfer.open(mongo.endpoint, MongoLimits.production, MongoCommandEndpoint.deployment(request(None)), Bounds.Production).use(_.standing(Some(id))))
    /** The answer of the command's opener (the saved standing's own check) to the target as it is now. */
    def openAnswer(frozen: Frozen): String =
      try { targetNow(Some(frozen)); "accepted" } catch { case e: TransferFailure => e.code.toString }
    /** A freshly opened importer of the target, as the command opens it, for the reads a case makes of it. */
    def native[A](frozen: Option[Frozen])(use: StoreImport => IO[A]): A =
      run(MongoCommandEndpoint.open(mongo.endpoint, DatabaseWait.defaultBound, request(frozen)).use(n => use(n.importer)))

    /** The pieces namespace of the importer, as the command's own deployment builds it. */
    val retrieval: MongoRetrieval = new MongoTransferSearchPieces(MongoCommandEndpoint.deployment(request(None)), Bounds.Production).retrieval
    def head: Long = mongo.store(ServerSuite.Limits).read(_.head)
    def storage(): MongoStorage = new MongoStorage(mongo.store(ServerSuite.Limits), config, IndexProfileCatalog.current(config), Limits.production, UnitSeam.none)

    def sanitized(ran: Ran*): Unit = ran.foreach { r =>
      assert(!r.text.contains(Product.databasePassword) && !r.text.contains(scratch.toString) && !r.text.contains(mongo.endpoint.uri), "the lines name a secret or a location")
    }

    /** The terminal decision as the two databases hold it now: the source's Retired and the target's Complete, read
      * through fresh handles, agreeing on reservation, root and verification, with the heads in the order they were made. */
    def decision(): (Retirement, Complete) = {
      val SourceStanding.Retired(r) = sourceNow(): @unchecked
      val evidence = evidenceNow()
      val TargetStanding.Complete(c) = targetNow(Some(r.reservation.frozen)).standing: @unchecked
      same(evidence.standing, SourceStanding.Retired(r))
      same((evidence.cancellation, evidence.handoff), (None, None))
      same(c.retirement, r)
      same(c.verified, r.verified)
      same(c.handoff, None)
      same(r.reservation.frozen.request.id, id)
      assert(r.verified.readHead.generation < r.verified.verifiedHead.generation && r.verified.verifiedHead.generation < c.head.generation,
        "the read, verified and completion heads are not in the order they were made")
      (r, c)
    }
  }

  /** The embedding space of `config` in the form `piece`, in place of the form `text` in which a start registers a fresh
    * space: the space's row as the release before the form wrote it (it names no form, so that the column's default
    * `piece` stands), where nothing has been written yet, then the start that follows builds what that form has (the index
    * over the search rows). `PostgresAdapter.formed` does the same for the runner's own database, which the owned fence
    * database of this fixture is not (its marker names only the runner's). */
  private def pieceSpace(db: Database, config: Config): Unit = {
    val space = EmbeddingSpaceDescriptor.from(config.embedding)
    db.transaction { c =>
      TextVectorInvariant.registered(c).filter(_.space == space.id).foreach { text =>
        Sql.exec(c, s"DROP TABLE IF EXISTS ${text.pieces}")
        Sql.exec(c, s"DROP TABLE IF EXISTS ${text.vectors}")
      }
      Sql.exec(c, "DELETE FROM ch_index_profiles WHERE embedding_space=?", space.id)
      Sql.exec(c, "DELETE FROM ch_embedding_spaces WHERE id=?", space.id)
      Sql.exec(c, "INSERT INTO ch_embedding_spaces(id,descriptor) VALUES(?,?::jsonb)", space.id, space.json.noSpaces)
    }
    db.initialize()
  }

  /** The source's embedding space is established to be of the form `piece` before anything is written: what a start
    * registers by default is the form `text`, which this case replaces (nothing was written yet), and the form is
    * read back from the space's own row. */
  private def inWorld[A](mongo: TestDatabase)(use: World => A): A =
    TransferPairSupport.postgres { config =>
      TransferPairSupport.started(config) { db =>
        val registered = PostgresAdapter.stored(db, config)
        assert(registered.isInstanceOf[StoredVector.Text], s"a fresh space is not in the form text: $registered")
        pieceSpace(db, config)
        val stored = PostgresAdapter.stored(db, config)
        same(stored, StoredVector.Piece)
        println(s"  the source's embedding space: registered by a start as '${registered.form}' (the default, which this case replaces before any write), " +
          s"stored as '${stored.form}' in this case; its pieces are installed as ${PublicationPieces.vectorForm(stored)}")
        assert(config.indexingPolicy.defaultEnabled, "the fixture's default does not index")
        val parent = Files.createDirectories(TransferCommandTestInputs.path.resolve("m12d").resolve("scratch"))
        val dir = Files.createTempDirectory(parent, "pieces-evidence-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        try use(new World(mongo, config, db, dir))
        finally {
          Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
        }
      }
    }

  private val unfiltered = SearchFilter(None, None, None, None, Nil)
  private def lexicalQuery(word: String): SearchQuery = SearchQuery(word, SearchMode.Lexical, unfiltered, 10, 0)

  /** What the source holds, recorded from PostgreSQL itself before the freeze. */
  private final case class Published(session: UUID, generation: UUID, texts: Vector[String], chunks: Vector[UUID], vectors: Vector[VectorBits],
    info: Any, messages: MongoStorage => Any, raw: MongoStorage => Any, visible: Vector[List[UUID]])
  private val Texts = Vector("quartz lantern", "marble harbour", "copper meadow", "velvet canyon")
  private val Vectors = Vector(List(1.0, 0.0, 0.0), List(0.0, 1.0, 0.0), List(0.0, 0.0, 1.0), List(1.0, 1.0, 0.0))
  private val Word = "marble"
  private def bitsOf(text: String): VectorBits = {
    val parts = text.stripPrefix("[").stripSuffix("]").split(",").toVector.map(_.trim.toFloat)
    VectorBits.Present(parts.size, parts.map(java.lang.Float.floatToRawIntBits))
  }

  /** One session of the owner `a`, ingested with its raw file and published by the product's own claim and publication
    * (a pointed generation with four pieces of distinct texts and vectors), in the space of the form `piece`. */
  private def publish(w: World): Published = {
    val pg = new PostgresArchive(w.db, w.config)
    val receipt = pg.ingest(owner, ManifestSearchAdapter.namedPieces(Product.snapshot(), Texts.toList))
    val taken = pg.claim(Set(w.config.profile), ClaimScope.Owner(owner), 300).getOrElse(throw new AssertionError("no claim for the session"))
    same(taken.sessionId, receipt.sessionId)
    assert(pg.publish(taken, ManifestSearchAdapter.chunks(taken, Texts.zip(Vectors).map((t, v) => ManifestSearchAdapter.Piece(t, Nil, v)).toList)), "the publication did not install")
    val info = pg.session(owner, receipt.sessionId)
    assert(info.indexedRevision.contains(receipt.revision), "the product did not publish the revision")
    val generation = info.view.generationId.getOrElse(throw new AssertionError("the session has no published generation"))
    val view = Some(ContentView(receipt.revision, None))
    // The slots as PostgreSQL's own rows hold them: identity, text and stored vector of each, in the order of the slots.
    val rows = w.db.transaction(c => Sql.rows(c, "SELECT ch.id::text, ch.value->>'text', ch.embedding::text FROM ch_chunks ch WHERE ch.generation=? ORDER BY ch.ordinal,ch.id", generation)(
      r => (UUID.fromString(r.getString(1)), r.getString(2), r.getString(3)))).toVector
    assert(rows.map(_._2).zip(Texts).forall((stored, text) => stored.contains(text)), s"the slots do not hold the published texts: ${rows.map(_._2)}")
    assert(rows.map(_._1).distinct.size == Texts.size, "the slots are not distinguishable")
    val vectors = rows.map(r => bitsOf(r._3))
    assert(vectors.distinct.size == Texts.size, "the slots' vectors are not distinguishable")
    // What the source answers to its readers: the owner finds the session by a word of one piece, another reader nothing.
    val legacy = new PostgresSearch(w.db, pg, w.config)
    val visible = Vector("a", "b").map(reader => legacy.search(reader, lexicalQuery(Word), None).hits.map(_.session.id))
    same(visible, Vector(List(receipt.sessionId), Nil))
    println(s"  source: session ${receipt.sessionId} revision ${receipt.revision} generation $generation, ${rows.size} slots, ${vectors.head} ...; the legacy door answers $visible")
    val messages = pg.messages(owner, receipt.sessionId, 0, 100, view)
    val raw = pg.raw(owner, receipt.sessionId, Some(receipt.revision))
    Published(receipt.sessionId, generation, Texts, rows.map(_._1), vectors, info,
      target => { same(target.messages(owner, receipt.sessionId, 0, 100, view), messages); messages },
      target => { same(target.raws(4096).raw(owner, receipt.sessionId, Some(receipt.revision)), raw); raw }, visible)
  }

  /** The installation of the pieces root and its slots, as the frozen source offered them to the preflight, checked against
    * what PostgreSQL itself holds: the key whose range a refusal at this root reports (the range is the namespace partition,
    * which both index namespaces share), and the vector words that were transferred. */
  private def sourceRoot(w: World, p: Published): (Record.IndexInstallation, Vector[Record.IndexPiece]) = {
    val installation = w.seen.installations.filter(i => i.id.namespace == Pieces && i.id.session == p.session) match {
      case Vector(one) => one
      case other => fail(s"the frozen source offers ${other.size} installations of the pieces root of the session")
    }
    assert(installation.id.version.startsWith(s"${p.generation}."), s"the installation's version does not name the generation: ${installation.id.version}")
    same(installation.pieceCount, p.chunks.size)
    same(installation.owners, Vector(owner))
    val slots = w.seen.slots.filter(_.installation == installation.id).sortBy(_.slot)
    same(slots.map(_.slot), Vector.range(0, p.chunks.size))
    same(slots.map(s => UUID.fromString(s.id)), p.chunks)
    same(slots.map(_.vector), p.vectors)
    (installation, slots)
  }

  private def stagedRows(mongo: TestDatabase): Vector[BsonDocument] = Using.resource(MongoClients.create(mongo.endpoint.uri)) { client =>
    client.getDatabase(mongo.name).getCollection(MongoRetrieval.Staged, classOf[BsonDocument]).find().into(new java.util.ArrayList[BsonDocument]()).asScala.toVector
  }.sortBy(_.getString("_id").getValue)
  private def idOf(row: BsonDocument): String = row.getString("_id").getValue

  /** The installed pieces of the session as the importer's own product reads answer, for the reader `a` and another. */
  private def installedPieces(w: World, p: Published, installation: Record.IndexInstallation, slots: Vector[Record.IndexPiece]): Unit = {
    val sid = p.session.toString
    w.mongo.store().read { unit =>
      val reads = w.retrieval.reads(unit)
      val record = reads.manifestRecords(None, 10) match {
        case List(one) => one
        case other => fail(s"the pieces namespace holds ${other.size} roots")
      }
      val pin = record.head.pin
      same(record.source, sid)
      same(pin.version, installation.id.version)
      same(record.chunkCount, p.chunks.size)
      same(record.owners, Set(owner))
      same(reads.incarnation(sid).live, true)
      val samples = reads.manifestPieces(sid, pin, 0, record.chunkCount)
      same(samples.map(s => UUID.fromString(s.chunkId)), p.chunks)
      assert(samples.forall(_.hasVector))
      val published = reads.publishedVectors(sid, pin, 0, record.chunkCount, ReadDeadline.StoreDefault) {
        case HeldAccess.Export(h) => h.pin == pin && h.source == sid && h.owners == Set(owner)
        case _ => false
      }
      same(published.pieces.map(_.chunkId), samples.map(_.chunkId))
      same(published.pieces.map(v => VectorBits.Present(v.components.size, v.components.toVector.map(x => java.lang.Float.floatToRawIntBits(x.toFloat)))), p.vectors)
      def ask(reader: String) = RetrievalQuery(SourceAdmission.Reader(reader), Word, RetrievalMode.Lexical, Vector.empty, false, 0, 10,
        EpochSeconds.fromInstant(F.now), None, Some(SourceIds.of(Set(sid))))
      val seenByOwner = reads.search(ask(owner), None).hits
      assert(seenByOwner.exists(h => h.id == sid && h.generation == pin.id), s"the owner does not find the installed pieces: $seenByOwner")
      same(reads.search(ask("b"), None).hits, Nil)
      println(s"  installed pieces: pin version ${pin.version.take(8)}..., ${samples.size} slots in the source's order, vectors equal to the source's words; the owner finds the session, another reader nothing")
    }
  }

  database.test("a clean unsliced transfer of one PostgreSQL-written publication in the form piece is verified at the read head, then retired on PostgreSQL and complete on MongoDB") { mongo =>
    timed("clean") { inWorld(mongo) { w =>
      val p = publish(w)
      var verifiedAt: Option[(Long, Long, Long)] = None
      w.seen.afterVerify = (reservation, witness, v) => {
        val frozen = reservation.frozen
        // The command has reported Verify and not yet Retire: the source is still Frozen, the target is Verified at the head it read.
        same(w.seen.phase, Some("Verify"))
        same(w.sourceNow(), SourceStanding.Frozen(frozen))
        val evidence = w.evidenceNow()
        same((evidence.standing, evidence.cancellation, evidence.handoff), (SourceStanding.Frozen(frozen), None, None))
        same(w.targetNow(Some(frozen)).standing, TargetStanding.Verified(v))
        same(v.reservation, reservation)
        same(v.readHead, witness.readHead)
        assert(v.readHead.generation < v.verifiedHead.generation, "the verified head does not follow the read head")
        same(w.head, v.verifiedHead.generation)
        w.seen.verified = Some(v)
        verifiedAt = Some((v.readHead.generation, v.verifiedHead.generation, w.head))
      }
      val done = w.invoke("run")
      w.seen.raise()
      same(done.code, 0, done.text)
      same(done.out.size, 1)
      same(phasesOf(done), Steps)
      val (r, c) = w.decision()
      val v = w.seen.verified.getOrElse(fail("the command never reached Verified"))
      val manifest = w.seen.sealedManifest.getOrElse(fail("the preflight was not observed"))
      // The same reservation, sealed root and verification from the freeze to the terminal decision.
      same(r.verified, v)
      same(c.verified, v)
      same(r.reservation.root, manifest.root)
      assert(done.out.head.contains(r.reservation.root.hex))
      w.sanitized(done)
      val (installation, slots) = sourceRoot(w, p)
      println(s"  sealed root ${r.reservation.root.hex.take(16)}... ${done.sealedLine.fold("")(_.split(" sealed ").last)}; pieces root key ${key(installation)} with ${slots.size} slots")
      println(s"  Verified: read head ${verifiedAt.get._1}, verified head ${verifiedAt.get._2}, store head ${verifiedAt.get._3}; Complete head ${c.head.generation}")
      println(s"  native units:\n    ${w.measure.summary}")

      // The target's own scan, through a freshly opened importer, reproduces the root that the source sealed.
      val scanned = w.native(Some(r.reservation.frozen))(_.exporting(Bounds.Production)(ExportView.scan(_, Bounds.Production)))
      same(scanned.root, r.reservation.root)
      println(s"  the target holds: ${scanned.kinds.filter(_.count > 0).map(k => s"${k.kind}=${k.count}").mkString(" ")}")
      // The source value, the raw file and the installed pieces, through the target's product reads.
      val reader = w.storage()
      same(reader.session(owner, p.session), p.info)
      p.messages(reader)
      p.raw(reader)
      installedPieces(w, p, installation, slots)
      same(w.decision(), (r, c))
      assert(names(w.scratch).subsetOf(Set("lock")))
    } }
  }

  /** What the plant at Ready did, as read back. */
  private final case class Planted(reservation: Reservation, progress: Progress, root: String, planted: String, before: Vector[BsonDocument],
    after: Vector[BsonDocument], storeHeads: (Long, Long))

  /** At the moment the target is Ready, before any readback of it: one native range at the declared end of the pieces root of
    * the session, written in the store's own stored form and read back on separate connections (the rows themselves and the
    * shared evidence reader) before the command goes on. The legitimate prefix of the root, its pin and head, the other
    * namespace and every other stored row are shown unchanged, and the first page that meets the declared count is shown
    * open while the next one shows the surplus. The plant goes through the store's own write unit, which also advances the
    * store's runtime head: both values are kept in [[Planted.storeHeads]] and printed, not asserted. */
  private def plant(w: World, p: Published, base: StoreImport, reservation: Reservation, entry: JournalEntry): Planted = {
    val sid = p.session.toString
    val progress = entry.next
    same(run(base.standing(Some(w.id))), TargetStanding.Reserved(reservation, progress))
    same(w.sourceNow(), SourceStanding.Frozen(reservation.frozen))
    val before = stagedRows(w.mongo)
    val headBefore = w.head
    val (binding, record, samples) = w.mongo.store().read { unit =>
      val reads = w.retrieval.reads(unit)
      val record = reads.manifestRecords(None, 10).filter(_.source == sid) match {
        case List(one) => one
        case other => fail(s"the target holds ${other.size} roots of the session in the pieces namespace")
      }
      assert(record.head.pin.version.startsWith(s"${p.generation}."), s"the stored root does not name the generation: ${record.head.pin}")
      same(record.chunkCount, p.chunks.size)
      val token = StageToken(w.retrieval.namespace, record.source, record.incarnation, record.head.pin.version, record.head.pin.id)
      (Evidence.RangeBinding(token, record.head, SlotCount(record.chunkCount)), record, reads.manifestPieces(sid, record.head.pin, 0, record.chunkCount))
    }
    same(samples.map(s => UUID.fromString(s.chunkId)), p.chunks)
    val declared = binding.declared.value
    // The root's own ranges, selected by its stored identity (the pin's root id inside the pieces namespace's keys).
    val mark = "/" + binding.token.id + "/"
    def rangesOf(rows: Vector[BsonDocument]): Vector[BsonDocument] =
      rows.filter(r => idOf(r).startsWith("r/") && idOf(r).contains(mark)).sortBy(_.getInt32("first").getValue)
    val legitimate = rangesOf(before)
    val tiles = legitimate.map(r => (r.getInt32("first").getValue, r.getInt32("count").getValue))
    same(tiles.map(_._1), tiles.scanLeft(0)((end, t) => end + t._2).init)
    same(tiles.map(_._2).sum, declared)
    val namespaces = before.filter(r => idOf(r).startsWith("r/")).map(r => idOf(r).split('/')(1)).distinct
    println(s"  Ready: pieces root ${binding.token.id.take(12)}... declares $declared slots in ${legitimate.size} stored ranges; range namespaces holding rows: ${namespaces.size}")

    // The shared evidence reader walks the root: the page that meets the declared count is open, the empty page after it exact.
    def walk(limit: Int): Vector[Evidence.RangePage] = {
      val store = w.mongo.store()
      val request = PageRequest(RowLimit(limit), ByteBudget(2L * 1024 * 1024))
      @annotation.tailrec def loop(after: Option[Evidence.RangeCursor], pages: Vector[Evidence.RangePage]): Vector[Evidence.RangePage] = {
        val page = store.read(Evidence.reader.ranges(_, w.retrieval, binding, after, request))
        val next = pages :+ page
        val faulted = page.coverage match { case _: Evidence.Coverage.Faulted => true; case _ => false }
        assert(next.size <= 6, "the walk of the ranges does not end")
        if (page.exhausted || faulted) next else loop(page.cursor, next)
      }
      loop(None, Vector.empty)
    }
    val facts = tiles.map((first, count) => Evidence.RangeFact(FirstSlot(first), SlotCount(count)))
    val clean = walk(legitimate.size)
    same(clean.map(_.ranges), Vector(facts, Vector.empty))
    same(clean.map(_.coverage), Vector(Evidence.Coverage.Open(SlotCount(declared)), Evidence.Coverage.Exact))

    // The plant: the last range of the root again, one slot beyond the declared end.
    val last = legitimate.last
    val lastId = idOf(last)
    val plantedId = lastId.substring(0, lastId.lastIndexOf('/') + 1) + "%019d".format(declared)
    val row = last.clone().append("_id", Doc.text(plantedId)).append("first", Doc.int(declared))
    w.mongo.store().write { unit => unit.in(MongoRetrieval.Staged).put(row); () }

    // Read back independently, on separate connections, before the command goes on.
    val after = stagedRows(w.mongo)
    same(after.size, before.size + 1)
    same(after.find(r => idOf(r) == plantedId), Some(row))
    same(after.filterNot(r => idOf(r) == plantedId), before)
    same(rangesOf(after).dropRight(1), legitimate)
    same(rangesOf(after).size, legitimate.size + 1)
    val lastCount = tiles.last._2
    val damaged = walk(legitimate.size)
    same(damaged.map(_.ranges), Vector(facts, Vector(Evidence.RangeFact(FirstSlot(declared), SlotCount(lastCount)))))
    same(damaged.map(_.coverage), Vector(Evidence.Coverage.Open(SlotCount(declared)),
      Evidence.Coverage.Faulted(Evidence.Fault.Surplus(FirstSlot(declared), SlotCount(lastCount)))))
    same(damaged.map(_.exhausted), Vector(false, false))
    // The pin, the head, the pieces of the legitimate prefix and the standing are as they were.
    w.mongo.store().read { unit =>
      val reads = w.retrieval.reads(unit)
      same(reads.manifestRecords(None, 10).filter(_.source == sid), List(record))
      same(reads.manifestPieces(sid, record.head.pin, 0, record.chunkCount), samples)
    }
    same(run(base.standing(Some(w.id))), TargetStanding.Reserved(reservation, progress))
    same(w.sourceNow(), SourceStanding.Frozen(reservation.frozen))
    val headAfter = w.head
    println(s"  planted native range '${plantedId.split('/').last}' (first=$declared count=$lastCount) at the declared end; read back: ${after.size} stored rows (${before.size} before, only the plant is new), " +
      s"the page that meets the declared count Open($declared), the next Faulted(Surplus($declared, $lastCount)); store head $headBefore -> $headAfter")
    Planted(reservation, progress, binding.token.id, plantedId, before, after, (headBefore, headAfter))
  }

  database.test("a native range planted at the declared end of the pieces root at Ready is refused by the command's own readback: InvalidDensity at the index installation, nothing verified, retired or completed") { mongo =>
    timed("planted range at the declared end") { inWorld(mongo) { w =>
      val p = publish(w)
      var planted: Option[Planted] = None
      w.seen.afterFill = (base, reservation, entry) =>
        if (entry.next.phase == Phase.Ready && planted.isEmpty) planted = Some(plant(w, p, base, reservation, entry))
      w.seen.afterVerify = (_, _, v) => w.seen.verified = Some(v)
      val ran = w.invoke("run")
      w.seen.raise()
      val damage = planted.getOrElse(fail("the target never reached Ready"))
      val (installation, slots) = sourceRoot(w, p)
      val manifest = w.seen.sealedManifest.getOrElse(fail("the preflight was not observed"))
      same(damage.reservation.root, manifest.root)

      // The first refusal is a density refusal of an index installation at the readback, told by code, kind and range. The
      // range is the namespace partition that both index namespaces share: that the refused root is the PIECES root is
      // shown by the plant's readback (only that root's walk is faulted, every other staged row is equal) and by the
      // clean case, not by this line.
      same(ran.code, 1)
      same(ran.refusal, Some(Refusal.InvalidDensity.toString))
      same(ran.kind, Some(Kind.IndexInstallation.toString))
      same(ran.range, Some(rangeOf(key(installation)).toString))
      same(ran.phase, Some("Readback"))
      same(phasesOf(ran), Steps.take(9))
      assert(ran.out.isEmpty, ran.text)
      w.sanitized(ran)
      println(f"  refused: code=${ran.refusal.get} kind=${ran.kind.get} range=${ran.range.get} at phase ${ran.phase.get}; sealed root ${damage.reservation.root.hex.take(16)}..., " +
        f"the pieces root's installation ${key(installation)} (${slots.size} slots); the command took ${ran.seconds}%.1f s: ${ran.timings}")
      println(s"  native units:\n    ${w.measure.summary}")

      // Nothing was verified, retired or completed: PostgreSQL stays Frozen, MongoDB Reserved at Ready, and the plant is still there.
      assert(w.seen.verified.isEmpty, "the target was verified")
      val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
      same(frozen, damage.reservation.frozen)
      val evidence = w.evidenceNow()
      same((evidence.standing, evidence.cancellation, evidence.handoff), (SourceStanding.Frozen(frozen), None, None))
      same(w.standingNow(), TargetStanding.Reserved(damage.reservation, damage.progress))
      same(damage.progress.phase, Phase.Ready)
      println(s"  afterwards: PostgreSQL Frozen, MongoDB Reserved at Ready (fresh handle); the opener's own check of the saved standing now answers ${w.openAnswer(frozen)}")
      same(stagedRows(w.mongo), damage.after)
      // A refused, resumable source keeps what its next run starts from: the scratch is reported, not asserted.
      println(s"  the command's scratch directory after the refusal holds: ${names(w.scratch).toList.sorted.mkString(", ")}")
    } }
  }
}
