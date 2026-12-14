package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.api.{ArchiveQuery, ArchiveSort, ContentView, SearchFilter, SearchMode, SearchQuery, SearchResult, SortDirection}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport
import io.circe.Json
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.bson.BsonDocument
import ponygirls.mongodb.{ServerSuite, Stored, TestDatabase}
import ponygirls.retrieval.ManifestVectorForm
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** A `text`-form publication of a real PostgreSQL, through the operator command (`TransferCommand.execute`, a test release
  * that registers MongoDB's opener) to a real MongoDB. The importer installs it in the half form and writes the generation's
  * mark when it promotes the generation; MongoDB's shared search door and its Archive door then serve it, and the readback
  * refuses a missing, an extra or a misplaced mark before anything is verified.
  *
  * Every plant is written in the store's own stored form through a typed operation and read back through the fixture's own
  * client before the product is asked; a refusal is told by its type. */
final class PostgresToMongoGenerationVectorFormTest extends ServerSuite {
  // Two cases; the slower, the rehearsal through both doors, completed in 89.1 s at a host load of 46 to 30 and in 86.0 s
  // at 31 to 23 on 14 December 2026 (the damage case 69.1 s and 63.5 s). Three times the largest, rounded up to 15 s
  // (Q626). Set by the coordinator.
  override val munitTimeout = 270.seconds

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def same(obtained: Any, expected: Any, clue: => Any = ""): Unit = assertEquals[Any, Any](obtained, expected, clue)
  private def loadavg: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = loadavg; val started = System.nanoTime()
    try body finally println(f"generation form PostgreSQL+MongoDB case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $loadavg")
  }

  /** What the command's preflight handed to the importer, and where a case acts: when the import stands at Ready, before the readback, with the
  * very importer that holds the reservation (a freshly opened one refuses a target that was changed outside it, as it must). */
  private final class Observed {
    @volatile var manifest: Option[SealedManifest] = None
    @volatile var atReady: StoreImport => Unit = _ => ()
  }

  /** The very importer that the opener observed, delegating every method. */
  private final class Tap(base: StoreImport, observed: Observed) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] =
      IO(observed.manifest = Some(manifest)) *> base.preflight(reservation, manifest, source)
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission)
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = base.commit(unit)
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] =
      base.fill(reservation, progress, bounds).flatTap(entry => IO.blocking(if (entry.next.phase == Phase.Ready) observed.atReady(base)))
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] = base.verifyAt(reservation, witness)
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] = base.complete(verified, retirement, root)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  private final case class Ran(code: Int, out: List[String], err: List[String]) {
    def text: String = (out ++ err).mkString("\n")
    private def refusedLine: List[String] = err.find(_.contains(" refused code=")).toList.flatMap(_.split(" ").toList)
    private def token(name: String): Option[String] = refusedLine.find(_.startsWith(name + "=")).map(_.drop(name.length + 1))
    def refusal: Option[String] = token("code")
    def kind: Option[String] = token("kind")
    def phase: Option[String] = token("phase")
  }
  private val Steps = List("Inspect", "Freeze", "Seal", "Preflight", "Reserve", "Copy", "Link", "Fill", "Readback", "Verify", "Retire", "Complete")
  private def phasesOf(ran: Ran): List[String] = ran.err.flatMap(_.split(" phase=").lift(1)).map(_.takeWhile(_ != '(')).foldRight(List.empty[String]) {
    (phase, rest) => if (rest.headOption.contains(phase)) rest else phase :: rest
  }

  private final class World(val mongo: TestDatabase, val config: Config, val db: Database, val dir: Path) {
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    val archive: UUID = run(new PostgresTransferFence(db, TransferPairSupport.inputs(config, db).binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val stop = new AtomicBoolean(false)
    val observed = new Observed

    def mongoJson(database: String): Json = Json.obj("url" -> Json.fromString(mongo.endpoint.uri), "database" -> Json.fromString(database))
    def json: Json = TransferCommandTestInputs.put(TransferCommandTestInputs.settings(config, archive, scratch), "mongodb", mongoJson(mongo.endpoint.database))
    def spec(file: Json, freeze: FreezeId, mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, freeze)), file)
    val authority: TransferCommandBindings.Authority = run(TransferCommandBindings.source(spec(json, id, "run")).use(s => IO.pure(s.authority)))

    /** The production check of the scratch path from the filesystem root, where this fixture's ancestry passes it; where it does not,
      * the private directory of this case is the pinned ancestor and the check descends from it. */
    val checkScratch: Path => Path = {
      val production = try { TransferCommandBindings.checkedScratch(scratch); true } catch { case TransferCommandConfig.Invalid(_) => false }
      if (production) TransferCommandBindings.checkedScratch else (p: Path) => TransferCommandBindings.checkedScratchWithin(dir, p)
    }

    val release: Release = Release(Some(new Opener {
      def open(target: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
        MongoCommandEndpoint.opener.open(target, request).map(native => new Native(native.observed, new Tap(native.importer, observed)))
    }), None)

    def invoke(mode: String): Ran = {
      val path = dir.resolve("config.json")
      Files.writeString(path, json.noSpaces)
      val out, err = ListBuffer.empty[String]
      val started = System.nanoTime()
      val code = run(TransferCommand.execute(TransferCommandTestInputs.invocation(path.toString, mode, id), release, IO(stop.get()),
        line => IO { out.synchronized { out += line }; () }, line => IO { err.synchronized { err += line }; () }, checkScratch))
      println(f"  command '$mode' exit ${code.code} in ${(System.nanoTime() - started) / 1e9}%.1f s (load $loadavg)")
      Ran(code.code, out.toList, err.toList)
    }

    private def fresh[A](read: PostgresTransferFence => IO[A]): A =
      Using.resource(new Database(config, IndexProfileCatalog.current(config)))(d => run(read(new PostgresTransferFence(d, authority.bindings))))
    def sourceNow(): SourceStanding = fresh(_.standing)

    def request(frozen: Option[Frozen]): NativeRequest = new NativeRequest(authority, archive, id, frozen, Bounds.Production)
    def targetNow(frozen: Option[Frozen]): TransferCommandBindings.ObservedTarget =
      run(MongoCommandEndpoint.inspect(mongo.endpoint, 3.seconds, request(frozen)).use(IO.pure))
    /** A freshly opened importer of the target, as the command opens it, for the reads a case makes of it. */
    def native[A](frozen: Option[Frozen])(use: StoreImport => IO[A]): A =
      run(MongoCommandEndpoint.open(mongo.endpoint, 3.seconds, request(frozen)).use(n => use(n.importer)))
    def frozen(): Frozen = sourceNow() match {
      case SourceStanding.Frozen(f) => f
      case other => throw new AssertionError(s"the source stands as $other")
    }
    def storage(): MongoStorage = new MongoStorage(mongo.store(ServerSuite.Limits), config, IndexProfileCatalog.current(config), Limits.production, UnitSeam.none)
    def start(ordinary: MongoStorage): Unit = ordinary.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    /** MongoDB's two ordinary doors over the target, as the product opens them: the shared search door and the Archive door over a
      * storage that the joined startup started after the bare start. */
    def doors[A](use: (SearchIndex, ArchiveIndex) => A): A = Using.Manager { manager =>
      val startup = manager(MongoSearchStartup.open(mongo.endpoint, config, ServerSuite.Limits))
      val saved = startup.saved()
      val _ = startup.start(saved.resolve(EmbeddingResolution.declared(config, saved.adoption)), _ => ())
      use(startup.storage.manifestSearch(ManifestSearchAdapter.contractDeadline, ManifestSearchAdapter.clock),
        ManifestArchiveMongoDoorAdapter.door(startup.storage, config, IndexProfileCatalog.current(config).preferred))
    }.get

    def sanitized(ran: Ran*): Unit = ran.foreach { r =>
      assert(!r.text.contains(Product.databasePassword) && !r.text.contains(scratch.toString) && !r.text.contains(mongo.endpoint.uri), "the lines name a secret or a location")
    }

    /** The terminal decision as the two databases hold it now: the source's Retired and the target's Complete, agreeing on
      * reservation, root and verification, with the heads in the order they were made. */
    def decision(): (Retirement, Complete) = {
      val SourceStanding.Retired(r) = sourceNow(): @unchecked
      val TargetStanding.Complete(c) = targetNow(Some(r.reservation.frozen)).standing: @unchecked
      same(c.retirement, r)
      same(c.verified, r.verified)
      same(r.reservation.frozen.request.id, id)
      assert(r.verified.readHead.generation < r.verified.verifiedHead.generation && r.verified.verifiedHead.generation < c.head.generation,
        "the read, verified and completion heads are not in the order they were made")
      (r, c)
    }
  }

  private def inWorld[A](mongo: TestDatabase, tweak: Config => Config = identity)(use: World => A): A =
    TransferPairSupport.postgres { base =>
      val config = tweak(base)
      TransferPairSupport.started(config) { db =>
        val parent = Files.createDirectories(TransferCommandTestInputs.path.resolve("f3").resolve("scratch"))
        val dir = Files.createTempDirectory(parent, "form-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        try use(new World(mongo, config, db, dir))
        finally {
          Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
        }
      }
    }

  private def published(config: Config): Config = config.copy(indexingPolicy = config.indexingPolicy.copy(defaultEnabled = true))
  private def coded[A](read: => A): Either[String, A] = try Right(read) catch { case e: DomainError => Left(e.code) }

  // ---- the publications, as the source holds them ------------------------------------------------------------------------

  private val owner = PiecesPreparationContract.Owner
  private val stranger = "b"
  private val unfiltered = SearchFilter(None, None, None, None, Nil)
  private def lexicalQuery(word: String): SearchQuery = SearchQuery(word, SearchMode.Lexical, unfiltered, 10, 0)
  private val semanticQuery: SearchQuery = SearchQuery("", SearchMode.Semantic, unfiltered, 10, 0)
  private def archiveQuery(word: String): ArchiveQuery =
    ArchiveQuery(s"mode:lexical $word", ArchiveSort.LastTimestamp, SortDirection.Desc, None, ArchiveSearchPolicy.maximumPageSize, true)

  /** The vectors that the sessions are published with. Components that are no halves once scaled, so that the source's own
    * conversion is a change of the value that the target must carry unchanged. */
  private val workerVector = List(0.3, 0.9, 0.1)
  private val fillVector = List(0.9, 0.3, 0.1)
  /** A query that is sensitive to the rounding of the query to half: each component is rounded to another number, and the
    * score of each session moves by more than a ten-thousandth when it is (checked in the case, not assumed). */
  private val sensitive = List(0.3404, 0.7348, 0.923)

  private def half(x: Double): Double = java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x.toFloat)).toDouble
  /** What the source's `text` space stores of a vector, and what a query is converted to there: the vector scaled to unit length
    * in 8-byte floats, then each component rounded to half (`StoredVector.Text.unit`). */
  private def unit(vector: List[Double]): List[Double] = { val norm = math.sqrt(vector.map(x => x * x).sum); vector.map(x => half(x / norm)) }
  private def cosine(q: List[Double], v: List[Double]): Double = q.zip(v).map(_ * _).sum / (math.sqrt(q.map(x => x * x).sum) * math.sqrt(v.map(x => x * x).sum))

  /** A session that the owner's worker published with a chosen vector: the attempt that installs it is the claimed one. */
  private def publish(w: World, pg: PostgresArchive, text: String, vector: List[Double]): UUID = {
    val ingested = pg.ingest(owner, ManifestSearchAdapter.namedPieces(Product.snapshot(), List(text)))
    val taken = pg.claim(Set(w.config.profile), ClaimScope.Owner(owner), 300).getOrElse(throw new AssertionError("no claim for the session"))
    same(taken.sessionId, ingested.sessionId)
    assert(pg.publish(taken, ManifestSearchAdapter.chunks(taken, List(ManifestSearchAdapter.Piece(text, Nil, vector)))), "the publication did not install")
    ingested.sessionId
  }
  /** A session published without preparation, as the preparation-only build left one, and then installed by the product's own fill
    * (origin published fill: the attempt names the publication itself as its pointer). */
  private def filled(w: World, pg: PostgresArchive, text: String, vector: List[Double]): UUID = {
    val id = unprepared(w, text, vector)
    same(pg.fillPieces(id, ponygirls.retrieval.RetrievalUnit.MaxManifestPieces), PiecesFill.Outcome.Installed)
    id
  }
  /** A session published without preparation and never filled: an archive-only slice, with no installation in the sealed record. */
  private def unprepared(w: World, text: String, vector: List[Double]): UUID = {
    val bare = new PostgresArchive(w.db, w.config) {
      override protected def piecesPreparationLane(lane: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = PiecesFillFixture.noPreparation(lane)
      override protected def installPreparedPieces(work: => Unit): Unit = ()
    }
    publish(w, bare, text, vector)
  }

  // ---- what the target holds, read through the fixture's own client -------------------------------------------------------

  private def generations(mongo: TestDatabase): Map[UUID, BsonDocument] =
    mongo.rows(GenerationDocs.collection.name).map(d => UUID.fromString(d.getString("_id").getValue) -> d).toMap
  /** The stored mark of each generation as its document holds it: the text of the field, absent for none. */
  private def marks(mongo: TestDatabase): Map[UUID, Option[String]] =
    generations(mongo).view.mapValues(d => Option.when(d.containsKey(GenerationDocs.PieceForm))(d.getString(GenerationDocs.PieceForm).getValue)).toMap
  private def put(mongo: TestDatabase, document: BsonDocument): Unit =
    mongo.store(ServerSuite.Limits).write(unit => { unit.in(GenerationDocs.collection.name).put(document); () })
  private def marked(document: BsonDocument): BsonDocument = GenerationDocs.withPieceForm(document, ManifestVectorForm.Float16)
  private def unmarked(document: BsonDocument): BsonDocument = GenerationDocs.withPieceForm(document, ManifestVectorForm.Float32)
  private def attempts(mongo: TestDatabase): Map[UUID, PiecesPreparationJournal.Attempt] =
    mongo.rows(MongoPiecesJournalDocs.collection.name).map(MongoPiecesJournalDocs.attempt).map(a => a.key.session -> a).toMap
  /** The bits of the legacy vector row of a generation's first piece, as the document holds them. */
  private def storedBits(mongo: TestDatabase, generation: UUID): Vector[Int] = mongo.store(ServerSuite.Limits).read { unit =>
    val row = SearchDocs.vectors.in(unit).get(PieceDocs.key(generation, 0)).getOrElse(throw new AssertionError(s"no vector row of $generation"))
    Stored(SearchDocs.vectors.name, row).vector(SearchDocs.Embedding).iterator.map(java.lang.Float.floatToRawIntBits).toVector
  }
  private def storedWords(vector: List[Double]): Vector[Int] = unit(vector).iterator.map(x => java.lang.Float.floatToRawIntBits(x.toFloat)).toVector

  private final case class Hit(session: UUID, pieces: List[UUID])
  private def hitsOf(result: SearchResult): List[Hit] = result.hits.map(h => Hit(h.session.id, h.chunks.map(_.id)))
  /** What a search door answers a reader to the lexical queries of the sessions' words and to a semantic query toward `at`. */
  private def answers(index: SearchIndex, reader: String, at: List[Double]): Vector[Either[String, List[Hit]]] =
    Vector("quartz", "amber", "marble").map(word => coded(hitsOf(index.search(reader, lexicalQuery(word), None)))) :+
      coded(hitsOf(index.search(reader, semanticQuery, Some(at))))
  private def scores(index: SearchIndex, reader: String, at: List[Double]): Map[UUID, Double] =
    index.search(reader, semanticQuery, Some(at)).hits.map(h => h.session.id -> h.score).toMap
  private def archived(index: ArchiveIndex, reader: String, word: String): Either[String, List[(UUID, Option[ContentView])]] =
    coded { val q = archiveQuery(word); index.browse(reader, q, ArchiveExpression.parse(q.expression), Nil).rows.map(r => r.head.id -> r.matchedView) }

  database.test("a text-form publication is marked as it is promoted, read back in both directions, and served by MongoDB's two doors as by the source's") { mongo =>
    timed("rehearsal") { inWorld(mongo, published) { w =>
      val stored = PostgresAdapter.stored(w.db, w.config)
      assert(stored.isInstanceOf[StoredVector.Text], s"a fresh space is not in the form text: $stored")
      val pg = new PostgresArchive(w.db, w.config)
      val worker = publish(w, pg, "quartz lantern", workerVector)
      val fill = filled(w, pg, "amber meadow", fillVector)
      val control = unprepared(w, "marble harbour", List(0.5, 0.5, 0.5))
      val view = Vector(worker, fill, control).map(id => id -> pg.session(owner, id).view).toMap
      val generation = view.view.mapValues(_.generationId.get).toMap
      val shared = new PostgresManifestSearch(pg, SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline, SearchDoor.Scan.Exact), ManifestSearchAdapter.clock)
      // The source's shared door before the freeze: each indexed session by its word and by the vector; the unindexed one by neither.
      val baseline = answers(shared, owner, sensitive)
      same(baseline.map(_.map(_.map(_.session))), Vector(Right(List(worker)), Right(List(fill)), Right(List.empty), Right(List(worker, fill))))
      val denied = answers(shared, stranger, sensitive)
      val sourceScores = scores(shared, owner, sensitive)

      val done = w.invoke("run")
      same(done.code, 0, done.text)
      same(phasesOf(done), Steps)
      val (r, _) = w.decision()
      // The target's own scan, through a freshly opened importer, reproduces the root that the source sealed.
      same(w.native(Some(r.reservation.frozen))(_.exporting(Bounds.Production)(ExportView.scan(_, Bounds.Production))).root, r.reservation.root)

      // The mark, as the generation documents hold it: on exactly the two generations that have a half-form installation of the
      // sealed record, whichever origin the attempt has, and on no other.
      same(marks(mongo), Map(generation(worker) -> Some("Float16"), generation(fill) -> Some("Float16"), generation(control) -> None))
      val journal = attempts(mongo)
      assert(journal(worker).binding.origin.isInstanceOf[PiecesPreparationJournal.Origin.Claimed], "the worker's attempt is not a claimed one")
      same(journal.get(fill).map(_.binding.origin), Some(PiecesPreparationJournal.Origin.PublishedFill))
      same(journal.get(control), None)
      same(Vector(worker, fill).map(id => journal(id).binding.indexed.map(_.form)), Vector.fill(2)(Some(ManifestVectorForm.Float16)))
      // No bits are converted: the stored words are the half values that the source holds (the unit vector, rounded to half), exactly.
      same(storedBits(mongo, generation(worker)), storedWords(workerVector))
      same(storedBits(mongo, generation(fill)), storedWords(fillVector))
      // The publishing job: the job that the transfer's own Job record names for the session, as a native writer stores it.
      val jobs = mongo.rows(JobDocs.collection.name).map(d => UUID.fromString(d.getString("source").getValue) -> d.getString("_id").getValue).toMap
      Vector(worker, fill, control).foreach(id => same(generations(mongo)(generation(id)).get("job").asString().getValue, jobs(id), s"the job of $id"))
      // The field names of what the import stored for one worker-published publication and one fill, once; absent or null ones marked.
      def names(d: BsonDocument, depth: Int = 0): String = d.keySet.asScala.toList.sorted.map { k =>
        d.get(k) match {
          case v if v.isNull => s"$k=null"
          case n: BsonDocument if depth < 1 => s"$k{${names(n, depth + 1)}}"
          case _ => k
        }
      }.mkString(",")
      val everyField = Set("_id", "source", "profile", "format", "lineage", "run", "job", "revision", "passages", "pieces", "version", "parent", "cut", "retired", "held", "pieceForm", "lastWindow", "closedIntervals")
      Vector("worker" -> worker, "fill" -> fill).foreach { (label, id) =>
        println(s"  generation of the $label: ${names(generations(mongo)(generation(id)))}; absent: ${everyField.diff(generations(mongo)(generation(id)).keySet.asScala.toSet).toList.sorted.mkString(",")}")
        mongo.rows(MongoPiecesJournalDocs.collection.name).filter(d => MongoPiecesJournalDocs.attempt(d).key.session == id).foreach(d => println(s"  attempt of the $label: ${names(d)}"))
        val b = java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(id.toString.getBytes(java.nio.charset.StandardCharsets.UTF_8))
        mongo.rows(ponygirls.retrieval.mongodb.MongoRetrieval.Staged).filter(_.getString("_id").getValue.contains(b)).groupBy(_.getString("_id").getValue.takeWhile(_ != '/'))
          .toList.sortBy(_._1).foreach((kind, rows) => println(s"  stored row '$kind/' of the $label (${rows.size}): ${rows.map(names(_)).distinct.mkString(" | ")}"))
      }
      // What the mark adds to a stored generation, measured once.
      val added = marks(mongo).collect { case (id, Some(_)) => id }.map { id =>
        val d = generations(mongo)(id); ContentRows.size(d) - ContentRows.size(unmarked(d))
      }.toVector
      println(s"  the mark adds $added BSON bytes to each marked generation")

      // An ordinary start of the target, then MongoDB's doors.
      w.start(w.storage())
      w.doors { (search, archive) =>
        val target = answers(search, owner, sensitive)
        println(s"  source: $baseline\n  target: $target")
        same(target, baseline)
        same(answers(search, stranger, sensitive), denied)
        // The scores: separated, and the target's are exact over the stored half values; the source rounds the query as well.
        val got = scores(search, owner, sensitive)
        val expected = Map(worker -> cosine(sensitive, unit(workerVector)), fill -> cosine(sensitive, unit(fillVector)))
        same(got.keySet, expected.keySet)
        expected.foreach((id, score) => assertEqualsDouble(got(id), score, 5e-6, s"the target's score of $id"))
        assert(math.abs(expected(worker) - expected(fill)) > 1e-2, "the two scores are not separated")
        // The query is sensitive to the rounding that the source applies: the score that the rounded query would give is another number.
        val rounded = Map(worker -> cosine(unit(sensitive), unit(workerVector)), fill -> cosine(unit(sensitive), unit(fillVector)))
        rounded.foreach((id, score) => assert(math.abs(score - expected(id)) > 1e-4, s"the rounding of the query moves the score of $id by less than 1e-4"))
        println(s"  semantic scores: source $sourceScores, target $got, exact over the stored values $expected")
        // The Archive door: the publication-backed page, with the view of the publication that the source serves; the denied reader nothing.
        same(archived(archive, owner, "quartz"), Right(List(worker -> Some(view(worker)))))
        same(archived(archive, owner, "amber"), Right(List(fill -> Some(view(fill)))))
        same(archived(archive, owner, "marble").map(_.map(_._1).filter(_ == control)), Right(List.empty))
        same(archived(archive, stranger, "quartz"), Right(List.empty))
      }
      w.sanitized(done)
    } }
  }

  database.test("a missing, an extra or a misplaced mark is refused by the readback by type; nothing is verified or retired; the restored marks verify") { mongo =>
    timed("damage") { inWorld(mongo, published) { w =>
      val pg = new PostgresArchive(w.db, w.config)
      val worker = publish(w, pg, "quartz lantern", workerVector)
      val control = unprepared(w, "marble harbour", List(0.5, 0.5, 0.5))
      val (installed, headless) = (pg.session(owner, worker).view.generationId.get, pg.session(owner, control).view.generationId.get)
      val marked16 = Some("Float16")
      /** What one plant left, read back through the fixture's own client, and how the importer's readback and its standing answered. */
      final case class Outcome(label: String, marks: Map[UUID, Option[String]], answer: Either[(Refusal, Option[Kind]), Unit], atReady: Boolean)
      val outcomes = ListBuffer.empty[Outcome]
      // The plants are made when the import stands at Ready, before its own readback, and asked of the importer that holds the reservation.
      w.observed.atReady = importer => {
        val manifest = w.observed.manifest.getOrElse(throw new AssertionError("the importer saw no sealed manifest"))
        val good = generations(mongo)
        def read(label: String): Unit = {
          val planted = marks(mongo)
          val answer = try Right(run(importer.exporting(Bounds.Production)(view => ReadbackWitness.scan(manifest, view, Bounds.Production).void)))
            catch { case e: TransferFailure => Left((e.code, e.kind)) }
          val standing = run(importer.standing(Some(w.id)))
          outcomes += Outcome(label, planted, answer, standing match {
            case TargetStanding.Reserved(_, progress) => progress.phase == Phase.Ready && w.sourceNow().isInstanceOf[SourceStanding.Frozen]
            case _ => false
          })
        }
        read("clean")
        put(mongo, unmarked(good(installed))); read("missing")
        put(mongo, marked(good(installed))); put(mongo, marked(good(headless))); read("extra")
        put(mongo, unmarked(good(installed))); read("misplaced")
        put(mongo, marked(good(installed))); put(mongo, good(headless)); read("restored")
      }
      val done = w.invoke("run")
      same(done.code, 0, done.text)
      w.decision()
      same(outcomes.map(_.label).toList, List("clean", "missing", "extra", "misplaced", "restored"))
      same(outcomes.map(_.marks).toList, List(Map(installed -> marked16, headless -> None), Map(installed -> None, headless -> None),
        Map(installed -> marked16, headless -> marked16), Map(installed -> None, headless -> marked16), Map(installed -> marked16, headless -> None)))
      same(outcomes.map(_.answer.left.map(_._1)).toList, List(Right(()), Left(Refusal.ManifestMismatch), Left(Refusal.ManifestMismatch), Left(Refusal.ManifestMismatch), Right(())))
      // A missing mark is found at the installation, an extra one at the expectation of the session that has none; every refusal leaves the target Reserved at Ready and the source only frozen.
      same(outcomes(1).answer.left.map(_._2), Left(Some(Kind.IndexInstallation)))
      same(outcomes(2).answer.left.map(_._2), Left(Some(Kind.IndexExpectation)))
      assert(outcomes.forall(_.atReady), s"a target did not stand Reserved at Ready: $outcomes")
      w.sanitized(done)
    } }
  }
}
