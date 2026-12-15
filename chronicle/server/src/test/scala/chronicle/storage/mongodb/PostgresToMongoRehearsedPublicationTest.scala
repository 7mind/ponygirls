package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.api.*
import chronicle.plugins.StoreModules
import chronicle.plugins.StoreLaunch.Command
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport
import distage.{Module, ModuleDef}
import io.circe.Json
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.bson.BsonDocument
import ponygirls.mongodb.{OwnedMongo, ServerSuite, Stored, TestDatabase}
import ponygirls.retrieval.{Incarnation, RetrievalUnit}
import ponygirls.runtime.DatabaseWait
import ponygirls.retrieval.mongodb.{MongoManifestImportEvidence as Evidence, MongoRetrieval}
import ponygirls.retrieval.mongodb.MongoManifestReverse.{ByteBudget, PageRequest, RowLimit}
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** What the rehearsals of a completed PostgreSQL to MongoDB import share. A real archive with published sessions is written through
  * the PostgreSQL product; PostgreSQL's own doors answer a list of probes on it before the freeze; the unsliced `migrate-store`
  * command (`TransferCommand.execute`, a test release that registers MongoDB's opener) moves it to an owned MongoDB; and the
  * completed import is entered by file through the dark selected process (`DarkStoreProcess`, `StoreModules.production`), whose
  * graph gives the doors the probes are asked of again. A probe's answer is compared with what PostgreSQL answered: ids, order,
  * totals, evidence and typed codes, never a score and never a sentence. */
private[mongodb] object RehearsedSupport {
  private object Asserts extends munit.Assertions
  def run[A](io: IO[A]): A = io.unsafeRunSync()
  def same(obtained: Any, expected: Any, clue: => Any = ""): Unit = Asserts.assertEquals[Any, Any](obtained, expected, clue)
  def loadavg: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  def timed[A](name: String)(body: => A): A = {
    val before = loadavg; val started = System.nanoTime()
    try body finally println(f"rehearsed publication case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $loadavg")
  }
  def coded(read: => Any): Either[String, Any] = try Right(read) catch {
    case e: DomainError => Left(e.code)
    case e: Exception => Left("exception " + e.getClass.getName)
  }
  def clip(value: Any): String = value.toString.take(1500)
  private val privateDirectory = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))

  /** The manifest the command's preflight handed to the importer. */
  final class Seen { @volatile var manifest: Option[SealedManifest] = None }

  /** The very importer that the opener observed, delegating every method. */
  private final class Tap(base: StoreImport, seen: Seen) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] =
      IO(seen.manifest = Some(manifest)) *> base.preflight(reservation, manifest, source)
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission)
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = base.commit(unit)
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] = base.fill(reservation, progress, bounds)
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] = base.verifyAt(reservation, witness)
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] = base.complete(verified, retirement, root)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  final case class Ran(code: Int, out: List[String], err: List[String]) {
    def text: String = (out ++ err).mkString("\n")
    private def refusedLine: List[String] = err.find(_.contains(" refused code=")).toList.flatMap(_.split(" ").toList)
    private def token(name: String): Option[String] = refusedLine.find(_.startsWith(name + "=")).map(_.drop(name.length + 1))
    def refusal: Option[String] = token("code")
    def kind: Option[String] = token("kind")
    def range: Option[String] = token("range")
    def phase: Option[String] = token("phase")
  }
  val Steps = List("Inspect", "Freeze", "Seal", "Preflight", "Reserve", "Copy", "Link", "Fill", "Readback", "Verify", "Retire", "Complete")
  def phasesOf(ran: Ran): List[String] = ran.err.flatMap(_.split(" phase=").lift(1)).map(_.takeWhile(_ != '(')).foldRight(List.empty[String]) {
    (phase, rest) => if (rest.headOption.contains(phase)) rest else phase :: rest
  }

  /** The PostgreSQL archive of one case, the target database and the command that moves the one to the other. */
  final class World(val mongo: TestDatabase, val config: Config, val db: Database, val dir: Path) {
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), privateDirectory)
    val archive: UUID = run(new PostgresTransferFence(db, TransferPairSupport.inputs(config, db).binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val stop = new AtomicBoolean(false)
    val seen = new Seen
    val pg = new PostgresArchive(db, config)

    private def mongoJson: Json = Json.obj("url" -> Json.fromString(mongo.endpoint.uri), "database" -> Json.fromString(mongo.endpoint.database))
    def json: Json = TransferCommandTestInputs.put(TransferCommandTestInputs.settings(config, archive, scratch), "mongodb", mongoJson)
    /** The file of the selected process: the very settings the command resolved, with the MongoDB store and the shared search door. */
    def selectedJson(port: Int): Json = json.mapObject { o =>
      List("jdbcUrl", "databaseUser", "databasePasswordFile", "databaseLimits", "transfer").foldLeft(o)((obj, name) => obj.remove(name))
        .add("storage", Json.fromString("mongodb")).add("mongodb", mongoJson)
        .add("search", Json.obj("index" -> Json.fromString("shared"), "indexDeadlineMs" -> Json.fromLong(ManifestSearchAdapter.contractDeadline.toMillis)))
        .add("listenPort", Json.fromInt(port)).add("allowedOrigin", Json.fromString(s"http://127.0.0.1:$port"))
    }
    private def spec(mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, id)), json)
    val authority: TransferCommandBindings.Authority = run(TransferCommandBindings.source(spec("run")).use(s => IO.pure(s.authority)))

    private val checkScratch: Path => Path = {
      val production = try { TransferCommandBindings.checkedScratch(scratch); true } catch { case TransferCommandConfig.Invalid(_) => false }
      if (production) TransferCommandBindings.checkedScratch else (p: Path) => TransferCommandBindings.checkedScratchWithin(dir, p)
    }
    private val release: Release = Release(Some(new Opener {
      def open(target: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
        MongoCommandEndpoint.opener.open(target, request).map(native => new Native(native.observed, new Tap(native.importer, seen)))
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
      run(MongoCommandEndpoint.inspect(mongo.endpoint, DatabaseWait.defaultBound, request(frozen)).use(IO.pure))
    /** The terminal decision as the two databases hold it now: the source's Retired and the target's Complete, agreeing on
      * reservation, root and verification, with the heads in the order they were made and no root handed over. */
    def decision(): (Retirement, Complete) = {
      val SourceStanding.Retired(r) = sourceNow(): @unchecked
      val TargetStanding.Complete(c) = targetNow(Some(r.reservation.frozen)).standing: @unchecked
      same(c.retirement, r)
      same(c.verified, r.verified)
      same(c.handoff, None)
      same(r.reservation.frozen.request.id, id)
      assert(r.verified.readHead.generation < r.verified.verifiedHead.generation && r.verified.verifiedHead.generation < c.head.generation,
        "the read, verified and completion heads are not in the order they were made")
      (r, c)
    }
    def sanitized(ran: Ran*): Unit = ran.foreach { r =>
      assert(!r.text.contains(Product.databasePassword) && !r.text.contains(scratch.toString) && !r.text.contains(mongo.endpoint.uri), "the lines name a secret or a location")
    }
  }

  def published(config: Config): Config = config.copy(indexingPolicy = config.indexingPolicy.copy(defaultEnabled = true))

  /** The doors a probe is asked of: on PostgreSQL its own shared search, Archive door and session reads, on MongoDB the ones the selected
    * graph gives. */
  final case class Doors(search: SearchIndex, archive: ArchiveIndex, reads: SessionReads)
  final case class Probe(group: String, label: String, read: Doors => Any)
  def pgDoors(w: World): Doors = {
    val settings = SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline, SearchDoor.Scan.Exact)
    val clock = ManifestSearchAdapter.clock
    Doors(new PostgresManifestSearch(w.pg, settings, clock),
      new ManifestArchiveDoor(ManifestArchiveRanks.postgres(w.pg, w.config.indexingPolicy, settings, clock), new PostgresArchiveIndex(w.db, w.pg, w.config).producerSessions), w.pg)
  }

  /** The graph the dark process builds: the registered production modules and the doors a case reads, from the one handle. */
  final class SelectedRoot(val selected: MongoSelectedStore, val search: SearchIndex, val archive: ArchiveIndex, val reads: SessionReads,
      val sessions: SessionArchive, val maintenance: StorageMaintenance) {
    def doors: Doors = Doors(search, archive, reads)
  }
  val graph: Module = StoreModules.production ++ new ModuleDef { make[SelectedRoot] }
  def serve(path: String): Resource[IO, DarkStoreProcess.Running[SelectedRoot]] =
    DarkStoreProcess.serve[SelectedRoot](path, graph, workersEnabled = false, MongoSelectedFixture.watch, _ => IO.unit)

  /** A completed import and the selected process over it. The process may be released and served again; a strict command is run with
    * the service released. */
  final class Imported[H](val mongo: TestDatabase, val history: H, val config: Config, val path: String, val manifest: SealedManifest,
      val ran: Ran, val dir: Path) {
    private var live: Option[(DarkStoreProcess.Running[SelectedRoot], IO[Unit])] = None
    def start(): Unit = if (live.isEmpty) live = Some(run(serve(path).allocated))
    def stop(): Unit = { live.foreach((_, release) => run(release)); live = None }
    def root: SelectedRoot = live.getOrElse(throw new AssertionError("the process is released"))._1.root
    def doors: Doors = root.doors
    def command(operation: Command, report: String => Unit): Boolean = {
      stop()
      run(DarkStoreProcess.command(path, graph, operation, MongoSelectedFixture.watch, report))
    }
    def kinds: Vector[(Kind, Long)] = manifest.kinds.filter(_.count > 0).map(k => k.kind -> k.count)
    def count(kind: Kind): Long = manifest.kinds.find(_.kind == kind).map(_.count).getOrElse(0L)
    def close(): Unit = try stop() finally try mongo.close() finally
      Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
  }

  /** A PostgreSQL archive, an owned MongoDB and the command's world over them, for a case that runs the command itself. */
  def withWorld[A](tweak: Config => Config)(use: World => A): A = {
    val mongo = new TestDatabase(OwnedMongo.required)
    try TransferPairSupport.postgres { base =>
      val config = tweak(base)
      TransferPairSupport.started(config) { db =>
        val parent = Files.createDirectories(TransferCommandTestInputs.path.resolve("rm2").resolve("scratch"))
        val dir = Files.createTempDirectory(parent, "refused-", privateDirectory)
        try use(new World(mongo, config, db, dir))
        finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
      }
    } finally mongo.close()
  }

  /** One real transfer a class: `history` writes the archive through the PostgreSQL product and answers the probes on it (before the freeze);
    * the command runs once; the selected process serves the import. */
  def arrangement[H](name: String, tweak: Config => Config)(history: World => H): munit.Fixture[Imported[H]] = new munit.Fixture[Imported[H]](name) {
    private var state = Option.empty[Imported[H]]
    def apply(): Imported[H] = state.getOrElse(throw new AssertionError("the import was not arranged"))
    override def beforeAll(): Unit = {
      val started = System.nanoTime()
      val mongo = new TestDatabase(OwnedMongo.required)
      try TransferPairSupport.postgres { base =>
        val config = tweak(base)
        TransferPairSupport.started(config) { db =>
          val parent = Files.createDirectories(TransferCommandTestInputs.path.resolve("rm2").resolve("scratch"))
          val dir = Files.createTempDirectory(parent, "rehearsed-", privateDirectory)
          val owned = Files.createTempDirectory(Path.of(sys.env("PONYGIRLS_OWNED_MONGODB_ROOT")), "chronicle-rehearsed-", privateDirectory)
          try {
            val w = new World(mongo, config, db, dir)
            val made = history(w)
            val ran = w.invoke("run")
            same(ran.code, 0, ran.text)
            same(phasesOf(ran), Steps)
            w.decision()
            w.sanitized(ran)
            val manifest = w.seen.manifest.getOrElse(throw new AssertionError("the importer saw no sealed manifest"))
            println(s"  [$name] the command moved: ${manifest.kinds.filter(_.count > 0).map(k => s"${k.kind}=${k.count}").mkString(", ")}")
            val path = Files.writeString(owned.resolve("store.json"), w.selectedJson(ModelsMountCases.freePort()).noSpaces).toString
            val imported = new Imported(mongo, made, config, path, manifest, ran, owned)
            imported.start()
            state = Some(imported)
          } finally {
            Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
            if (state.isEmpty) Using.resource(Files.walk(owned))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
          }
        }
      } catch { case failure: Throwable => if (state.isEmpty) mongo.close(); throw failure }
      println(f"  [$name] arranged in ${(System.nanoTime() - started) / 1e9}%.1f s, load $loadavg")
    }
    override def afterAll(): Unit = state.foreach(_.close())
  }

  /** The probes of a group, asked of the selected doors: every difference from PostgreSQL's answer is kept, so that one run tells all. */
  def agree(group: String, probes: List[Probe], before: Map[String, Either[String, Any]], doors: Doors): Unit = {
    val chosen = probes.filter(_.group == group)
    assert(chosen.nonEmpty, s"no probe of the group $group")
    val problems = ListBuffer.empty[String]
    chosen.foreach { p =>
      val got = coded(p.read(doors))
      val want = before(p.label)
      if (got != want) problems += s"${p.label}:\n  PostgreSQL ${clip(want)}\n  MongoDB    ${clip(got)}"
    }
    println(s"  group $group: ${chosen.size} probes, ${problems.size} differ; PostgreSQL's refusals by code: ${chosen.filter(p => before(p.label).isLeft).map(p => s"${p.label} = ${before(p.label).left.toOption.get}").mkString("; ")}")
    assert(problems.isEmpty, problems.mkString("\n"))
  }
  def answers(probes: List[Probe], doors: Doors): Map[String, Either[String, Any]] = probes.map(p => p.label -> coded(p.read(doors))).toMap

  // ---- the PostgreSQL archive's sessions, written through the product ----------------------------------------------------------

  val east: List[Double] = List(1.0, 0.0, 0.0)
  def at(theta: Double): List[Double] = List(math.cos(theta), math.sin(theta), 0.0)
  val unfiltered: SearchFilter = SearchFilter(None, None, None, None, Nil)
  def lexicalQuery(text: String): SearchQuery = SearchQuery(text, SearchMode.Lexical, unfiltered, 10, 0)

  /** A head of one message a text, with the producer's session id and a time that is also its last timestamp. */
  def head(title: String, texts: List[String], project: String, time: String, producer: String): IngestRequest = {
    val base = Product.snapshot()
    val messages = texts.zipWithIndex.map((text, i) => Message(s"m$i", None, "user", text, Some(time), i))
    val raw = messages.map(m => Json.obj("id" -> Json.fromString(m.id), "text" -> Json.fromString(m.text)).noSpaces + "\n").mkString
    base.copy(source = base.source.copy(producerSessionId = producer), messages = messages, files = List(RawFile("session.jsonl", chronicle.Wire.hash(raw), raw)),
      digest = chronicle.Wire.hash(raw), metadata = base.metadata.copy(title = title, project = Some(project), startedAt = Some(time), endedAt = None, tags = Nil))
  }
  /** The owner's worker publishes the revision: one piece a message with the chosen vector, summary and tags (origin claimed). */
  def publish(pg: PostgresArchive, config: Config, owner: String, request: IngestRequest, vector: Int => List[Double], tags: Int => List[String]): UUID = {
    val out = pg.ingest(owner, request)
    val taken = pg.claim(Set(config.profile), ClaimScope.Owner(owner), 300).getOrElse(throw new AssertionError("no claim for the revision"))
    same(taken.sessionId, out.sessionId)
    val pieces = Fragments.split(request.messages)
    same(pieces.size, request.messages.size)
    assert(pg.publish(taken, pieces.zipWithIndex.map((chunk, i) => IndexedChunk(chunk.copy(sessionId = out.sessionId, summary = "a passage", tags = tags(i)), vector(i)))),
      "the publication did not install")
    out.sessionId
  }
  /** A session published as the preparation-only build left one, with no installation of its pieces: the product's own fill installs it
    * (origin published fill) where a case runs it. */
  def unprepared(w: World, owner: String, request: IngestRequest, vector: Int => List[Double]): UUID = {
    val bare = new PostgresArchive(w.db, w.config) {
      override protected def piecesPreparationLane(lane: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = PiecesFillFixture.noPreparation(lane)
      override protected def installPreparedPieces(work: => Unit): Unit = ()
    }
    publish(bare, w.config, owner, request, vector, _ => Nil)
  }
  def share(w: World, owner: String, reader: String): Unit = {
    val group = UUID.nameUUIDFromBytes(s"$owner/$reader".getBytes(java.nio.charset.StandardCharsets.UTF_8)); val invitation = UUID.randomUUID()
    val mutations = new PostgresOwnerMutations(new PostgresAccountUnits(w.db))
    mutations.mutate(owner) { unit => if (!unit.owns(group)) unit.created(group, "shared"); unit.invited(invitation, group, reader) }
    mutations.mutate(reader) { unit =>
      Check(unit.invitation(invitation).contains(group), "test", "sharing invitation missing")
      unit.accepted(invitation, group)
    }
  }
  def withDisabled(config: Config): Config = {
    val first = config.users.head
    config.copy(users = config.users :+ first.copy(id = "d", login = "d", enabled = false))
  }

  // ---- what the target holds, read through the fixture's own client ---------------------------------------------------------------

  def generations(mongo: TestDatabase): Map[UUID, BsonDocument] =
    mongo.rows(GenerationDocs.collection.name).map(d => UUID.fromString(d.getString("_id").getValue) -> d).toMap
  /** The bits of the legacy vector row of a generation's first piece, as the document holds them. */
  def storedBits(mongo: TestDatabase, generation: UUID): Vector[Int] = mongo.store(ServerSuite.Limits).read { unit =>
    val row = SearchDocs.vectors.in(unit).get(PieceDocs.key(generation, 0)).getOrElse(throw new AssertionError(s"no vector row of $generation"))
    Stored(SearchDocs.vectors.name, row).vector(SearchDocs.Embedding).iterator.map(java.lang.Float.floatToRawIntBits).toVector
  }
  def half(x: Double): Double = java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x.toFloat)).toDouble
  /** What the `text` space stores of a vector: scaled to unit length in 8-byte floats, each component rounded to half (`StoredVector.Text.unit`). */
  def unit(vector: List[Double]): List[Double] = { val norm = math.sqrt(vector.map(x => x * x).sum); vector.map(x => half(x / norm)) }
  def storedWords(vector: List[Double]): Vector[Int] = unit(vector).iterator.map(x => java.lang.Float.floatToRawIntBits(x.toFloat)).toVector
  def cosine(q: List[Double], v: List[Double]): Double = q.zip(v).map(_ * _).sum / (math.sqrt(q.map(x => x * x).sum) * math.sqrt(v.map(x => x * x).sum))
}

/** The reads the rehearsals ask of a door, each projected to what is compared: ids, order, totals, evidence and views, never a score. */
private[mongodb] object RehearsedReads {
  import RehearsedSupport.*
  def vectorOf(text: String): List[Double] = if (text == "zinc") at(0.3) else if (text == "running") at(-0.3) else east
  def hitsOf(r: SearchResult, ordered: Boolean): Any = {
    val hits = r.hits.map(h => (h.session, h.chunks.map(c => (c.id, c.text, c.summary, c.tags, c.spans))))
    val shown: Any = if (ordered) hits else hits.map((s, cs) => (s, cs.toSet)).toSet
    (shown, r.total, r.countScope, r.rankingLimit)
  }
  def found(d: Doors, reader: String, q: SearchQuery, vector: Option[List[Double]], scope: SessionScope = SessionScope.none, ordered: Boolean = true): Any =
    hitsOf(d.search.search(reader, q, scope, vector, ReadBudget.unrestricted), ordered)
  def vectorsOf(parsed: ParsedArchiveExpression): List[ArchiveVector] =
    if (parsed.mode == SearchMode.Lexical) Nil else parsed.textOperands.map(t => ArchiveVector(t, vectorOf(t)))
  def rowKey(r: ArchiveRow): Any = (r.head, r.publishedView, r.matchedView, r.lastTimestamp, r.messageCount, r.tags, r.publishedFormat)
  def pageOf(p: ArchiveResult): Any = (p.rows.map(rowKey), p.total, p.relevanceOrdered, p.textScope, p.annChunkLimitPerOperand)
  def query(expression: String, cursor: Option[String], limit: Int): ArchiveQuery =
    ArchiveQuery(expression, ArchiveSort.LastTimestamp, SortDirection.Desc, cursor, limit, true)
  /** The Table: every page of the list, each with the door's own cursor. */
  def table(d: Doors, reader: String, expression: String, limit: Int): Any = {
    val parsed = ArchiveExpression.parse(expression)
    def loop(cursor: Option[String], seen: List[Any]): List[Any] = {
      val r = d.archive.browse(reader, query(expression, cursor, limit), parsed, vectorsOf(parsed))
      val all = seen :+ pageOf(r)
      r.nextCursor.fold(all)(next => loop(Some(next), all))
    }
    loop(None, Nil)
  }
  /** The Cards: every page of the search with its evidence, each with the door's own cursor. */
  def cards(d: Doors, reader: String, expression: String, limit: Int): Any = {
    val parsed = ArchiveExpression.parse(expression)
    def loop(cursor: Option[String], seen: List[Any]): List[Any] = {
      val q = query(expression, cursor, limit)
      val vectors = SearchTexts.of(q, parsed).map(t => ArchiveVector(t, vectorOf(t)))
      val r = d.archive.sourceSearch(reader, q, parsed, vectors, ReadBudget.unrestricted)
      val all = seen :+ ((pageOf(r.page), r.evidence.map(e => (e.sessionId, e.matches))))
      r.page.nextCursor.fold(all)(next => loop(Some(next), all))
    }
    loop(None, Nil)
  }
  /** The sessions a search answer names, in whichever form `found` projected them. */
  def sessionIds(answer: Either[String, Any]): Set[UUID] = answer match {
    case Right((shown, _, _, _)) => shown match {
      case hits: List[?] => hits.collect { case (s: SessionInfo, _) => s.id }.toSet
      case hits: Set[?] => hits.collect { case (s: SessionInfo, _) => s.id }.toSet
      case _ => Set.empty
    }
    case other => throw new AssertionError(s"not a search answer: $other")
  }
  def route(expression: String): ClauseRoute = { val parsed = ArchiveExpression.parse(expression); ArchiveClauses.route(query(expression, None, 10), parsed) }

}

/** The ranking history: sessions of three owners with a group between two of them and a disabled reader; a title that matches one head
  * and a text that matches another session's published revision; a head that is ahead of its published view; pieces published by the
  * worker's claim and by the product's fill with provable half-float words (a signed zero among them) and a rounding-sensitive query.
  * PostgreSQL's shared search and Archive door answer every probe before the freeze; the dark selected process answers them again. */
final class PostgresToMongoRehearsedRankingTest extends ServerSuite {
  // PROVISIONAL (ruling F, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 10.minutes
  import RehearsedSupport.*
  import RehearsedReads.*

  private final case class Ids(alloy: UUID, pipe: UUID, lone: UUID, titled: UUID, child: UUID, shared: UUID, hidden: UUID, worker: UUID, fill: UUID, bare: UUID)
  private final case class History(ids: Ids, generation: Map[UUID, UUID], probes: List[Probe], before: Map[String, Either[String, Any]], controls: Map[String, Set[UUID]])

  private val workerVector = List(0.3, 0.9, 0.1)
  /** A signed zero in the third component: its stored half word is the sign bit alone. */
  private val fillVector = List(0.9, 0.3, -0.0)
  private val sensitive = List(0.3404, 0.7348, 0.923)

  private val readers = List("a", "b", "c", "d")
  private val Expressions = List("mode:lexical copper", "mode:hybrid harbour", "mode:hybrid copper NOT zinc", "mode:semantic copper",
    "(project:x AND copper) OR (project:y AND zinc)", "copper OR zinc", "mode:semantic copper OR zinc", "tag:metal", "mode:lexical project:x copper")

  private def history(w: World): History = {
    val (pg, cfg) = (w.pg, w.config)
    assert(PostgresAdapter.stored(w.db, cfg).isInstanceOf[StoredVector.Text], "a fresh space is not in the form text")
    def pub(owner: String, request: IngestRequest, vector: Int => List[Double], tags: Int => List[String] = _ => Nil): UUID = publish(pg, cfg, owner, request, vector, tags)
    val alloy = pub("a", head("alloy notes", List("copper and zinc alloy", "an iron gate"), "x", "2026-01-05T00:00:00Z", "prod-metal"), i => at(List(0.1, 0.9)(i)), i => List(List("metal", "alloy"), List("metal"))(i))
    val pipe = pub("a", head("pipe notes", List("copper pipe", "zinc plate"), "y", "2026-01-04T00:00:00Z", "prod-metal"), i => at(List(0.2, 0.3)(i)), i => if (i == 0) List("metal", "pipe") else Nil)
    val lone = pub("a", head("lone notes", List("copper alone"), "y", "2026-01-03T00:00:00Z", "prod-lone"), _ => at(0.4), _ => List("copper-tag"))
    val titled = pub("a", head("harbour survey", List("iron gate"), "x", "2026-01-02T00:00:00Z", "prod-titled"), _ => at(0.45))
    val first = head("ledger notes", List("a harbour chart"), "x", "2026-01-01T00:00:00Z", "prod-child")
    val child = pub("a", first, _ => at(0.6))
    val shared = pub("b", head("shared notes", List("copper bridge"), "x", "2026-01-06T00:00:00Z", "prod-shared"), _ => at(0.15), _ => List("metal"))
    val hidden = pub("c", head("secret notes", List("copper secret"), "x", "2026-01-07T00:00:00Z", "prod-hidden"), _ => at(0.12))
    val worker = pub("a", head("quartz notes", List("quartz lantern"), "z", "2026-01-08T00:00:00Z", "prod-worker"), _ => workerVector)
    val fill = unprepared(w, "a", head("amber notes", List("amber meadow"), "z", "2026-01-09T00:00:00Z", "prod-fill"), _ => fillVector)
    same(pg.fillPieces(fill, RetrievalUnit.MaxManifestPieces), PiecesFill.Outcome.Installed)
    val bare = unprepared(w, "a", head("ridge notes", List("basalt ridge"), "z", "2026-01-10T00:00:00Z", "prod-bare"), _ => List(0.5, 0.5, 0.5))
    share(w, "b", "a")
    // The child's head is ahead of its published view: the next revision is ingested last and never published.
    pg.ingest("a", head("tin ledger", List("a harbour chart", "tin ledger entries"), "x", "2026-01-11T00:00:00Z", "prod-child").copy(source = first.source, expectedRevision = 1))
    val ids = Ids(alloy, pipe, lone, titled, child, shared, hidden, worker, fill, bare)
    val generation = List(worker, fill).map(id => id -> pg.session("a", id).view.generationId.get).toMap

    val search = ListBuffer.empty[Probe]
    def probe(group: String, label: String)(read: Doors => Any): Unit = search += Probe(group, label, read)
    for (reader <- readers) {
      Vector("copper", "harbour", "quartz", "copper -zinc", "\"copper pipe\"", "copper OR zinc").foreach(text =>
        probe("search", s"lexical '$text' as $reader")(found(_, reader, lexicalQuery(text), None)))
      probe("search", s"semantic east as $reader")(found(_, reader, SearchQuery("", SearchMode.Semantic, unfiltered, 10, 0), Some(east)))
      probe("search", s"semantic sensitive as $reader")(found(_, reader, SearchQuery("", SearchMode.Semantic, unfiltered, 10, 0), Some(sensitive)))
      probe("search", s"hybrid copper as $reader")(found(_, reader, SearchQuery("copper", SearchMode.Hybrid, unfiltered, 10, 0), Some(east)))
      probe("facets", s"facets as $reader")(_.search.facets(reader, unfiltered, SessionScope.none, ReadBudget.unrestricted))
      probe("facets", s"tags as $reader")(_.search.tags(reader, TagSearchQuery("", unfiltered, None, 10, SessionScope.none), ReadBudget.unrestricted))
      Expressions.foreach { expression =>
        probe("table", s"table '$expression' as $reader")(table(_, reader, expression, 2))
        probe("cards", s"cards '$expression' as $reader")(cards(_, reader, expression, 2))
      }
    }
    probe("scope", "sessions scope")(found(_, "a", lexicalQuery("copper"), None, SessionScope(List(alloy, pipe), Nil)))
    probe("scope", "producer scope")(found(_, "a", lexicalQuery("copper"), None, SessionScope(Nil, List("prod-metal"))))
    probe("scope", "both scopes")(found(_, "a", lexicalQuery("copper"), None, SessionScope(List(lone), List("prod-metal"))))
    probe("scope", "a session of the shared owner")(found(_, "a", lexicalQuery("copper"), None, SessionScope(List(shared), Nil)))
    probe("scope", "a session another reader owns")(found(_, "a", lexicalQuery("copper"), None, SessionScope(List(hidden), Nil)))
    probe("scope", "facets of a scope")(_.search.facets("a", unfiltered, SessionScope(Nil, List("prod-metal")), ReadBudget.unrestricted))
    probe("scope", "facets of a project")(_.search.facets("a", unfiltered.copy(project = Some("x")), SessionScope.none, ReadBudget.unrestricted))
    probe("scope", "tags of a tag filter")(_.search.tags("a", TagSearchQuery("", unfiltered.copy(tags = List("metal")), None, 10, SessionScope.none), ReadBudget.unrestricted))
    probe("scope", "search filtered by tag")(found(_, "a", SearchQuery("copper", SearchMode.Lexical, unfiltered.copy(tags = List("metal")), 10, 0), None))
    probe("scope", "producer lookup")(_.archive.producerSessions("a", "prod-metal", ReadBudget.unrestricted).map(p => p.id -> p.owner).toSet)
    probe("job", "the head's job")(_.archive.browse("a", query("mode:lexical copper", None, 10), ArchiveExpression.parse("mode:lexical copper"), Nil).rows
      .map(r => r.head.id -> r.headJob.map(j => (j.state, j.attempts, j.error, j.completedWindows, j.totalWindows, j.failureStage))).toSet)
    probe("refusal", "a Table cursor of the reader's, used by another reader") { d =>
      val parsed = ArchiveExpression.parse("mode:lexical copper")
      val page = d.archive.browse("a", query("mode:lexical copper", None, 1), parsed, Nil)
      d.archive.browse("b", query("mode:lexical copper", page.nextCursor, 1), parsed, Nil)
    }
    probe("refusal", "a Table cursor of the expression's, used by another expression") { d =>
      val page = d.archive.browse("a", query("mode:lexical copper", None, 1), ArchiveExpression.parse("mode:lexical copper"), Nil)
      d.archive.browse("a", query("mode:lexical zinc", page.nextCursor, 1), ArchiveExpression.parse("mode:lexical zinc"), Nil)
    }
    probe("refusal", "a Cards cursor of the reader's, used by another reader") { d =>
      val parsed = ArchiveExpression.parse("mode:hybrid copper")
      val vectors = List(ArchiveVector("copper", east))
      val page = d.archive.sourceSearch("a", query("mode:hybrid copper", None, 1), parsed, vectors, ReadBudget.unrestricted)
      d.archive.sourceSearch("b", query("mode:hybrid copper", page.page.nextCursor, 1), parsed, vectors, ReadBudget.unrestricted)
    }
    probe("refusal", "a Table cursor used by the Cards") { d =>
      val parsed = ArchiveExpression.parse("mode:hybrid copper")
      val page = d.archive.browse("a", query("mode:hybrid copper", None, 1), parsed, vectorsOf(parsed))
      d.archive.sourceSearch("a", query("mode:hybrid copper", page.nextCursor, 1), parsed, List(ArchiveVector("copper", east)), ReadBudget.unrestricted)
    }
    val probes = search.toList
    val pgd = pgDoors(w)
    val before = answers(probes, pgd)
    def sessionsOf(label: String): Set[UUID] = sessionIds(before(label))
    val controls = Map(
      "copper as a" -> sessionsOf("lexical 'copper' as a"), "copper as b" -> sessionsOf("lexical 'copper' as b"), "copper as c" -> sessionsOf("lexical 'copper' as c"),
      "quartz as a" -> sessionsOf("lexical 'quartz' as a"))
    History(ids, generation, probes, before, controls)
  }

  private val arranged = arrangement("ranking", w => withDisabled(published(w)))(history)
  override def munitFixtures = List(arranged)
  private def imported = arranged()
  private def checked(group: String): Unit = agree(group, imported.history.probes, imported.history.before, imported.doors)

  test("the command moved every kind this archive seeds, and PostgreSQL's own answers are the positive controls") {
    timed("kinds and controls") {
      val i = imported
      println(s"  kinds with rows: ${i.kinds.map((k, n) => s"$k=$n").mkString(", ")}")
      Vector(Kind.User, Kind.Group, Kind.Member, Kind.Source, Kind.Revision, Kind.Message, Kind.Job, Kind.Generation, Kind.Piece, Kind.IndexExpectation,
        Kind.IndexInstallation, Kind.IndexPiece, Kind.AdmissionAccount, Kind.AdmissionMember).foreach(k => assert(i.count(k) > 0, s"the command moved no row of $k"))
      val ids = i.history.ids
      same(i.history.controls("copper as a"), Set(ids.alloy, ids.pipe, ids.lone, ids.shared))
      same(i.history.controls("copper as b"), Set(ids.alloy, ids.pipe, ids.lone, ids.shared))
      same(i.history.controls("copper as c"), Set(ids.hidden))
      same(i.history.controls("quartz as a"), Set(ids.worker))
      assert(sessionIds(i.history.before("lexical 'copper' as d")).isEmpty, s"the disabled reader is served by the source: ${clip(i.history.before("lexical 'copper' as d"))}")
      assert(i.history.before("table 'copper OR zinc' as a").isRight && i.history.before("cards 'copper OR zinc' as a").isRight, "the multi-clause request is refused by the source")
      assert(route("mode:lexical copper") == ClauseRoute.Statements, "the statement request is answered by clauses")
      assert(route("copper OR zinc").isInstanceOf[ClauseRoute.Clauses] && route("(project:x AND copper) OR (project:y AND zinc)").isInstanceOf[ClauseRoute.Clauses],
        "the multi-clause request is not answered by clauses")
    }
  }

  test("the stored words of the worker's and the fill's pieces are the source's half floats, a signed zero among them, and a query's score is exact over them") {
    timed("stored words and scores") {
      val i = imported; val ids = i.history.ids
      same(storedBits(i.mongo, i.history.generation(ids.worker)), storedWords(workerVector))
      same(storedBits(i.mongo, i.history.generation(ids.fill)), storedWords(fillVector))
      assert(storedWords(fillVector).contains(java.lang.Float.floatToRawIntBits(-0.0f)), "the fill's words hold no signed zero")
      val got = i.doors.search.search("a", SearchQuery("", SearchMode.Semantic, unfiltered, 10, 0), SessionScope.none, Some(sensitive), ReadBudget.unrestricted)
        .hits.map(h => h.session.id -> h.score).toMap
      val expected = Map(ids.worker -> cosine(sensitive, unit(workerVector)), ids.fill -> cosine(sensitive, unit(fillVector)))
      expected.foreach((id, score) => assertEqualsDouble(got(id), score, 5e-6, s"the score of $id"))
      val rounded = Map(ids.worker -> cosine(unit(sensitive), unit(workerVector)), ids.fill -> cosine(unit(sensitive), unit(fillVector)))
      assert(rounded.exists((id, score) => math.abs(score - expected(id)) > 1e-4), "the rounding of the query moves no score by 1e-4")
    }
  }

  test("the shared search answers lexical, semantic and hybrid queries to the owner, the shared reader, the outsider and the disabled reader as PostgreSQL did") {
    timed("shared search")(checked("search"))
  }
  test("scopes by session and by producer, the producer lookup, facets and tags answer as PostgreSQL did") {
    timed("scopes, facets, tags") { checked("scope"); checked("facets") }
  }
  test("the Archive's Table pages the statement and multi-clause requests with its own cursors as PostgreSQL's door did") {
    timed("Table")(checked("table"))
  }
  test("the Archive's Cards answer the statement route and the clauses route with their places and cursors as PostgreSQL's door did") {
    timed("Cards")(checked("cards"))
  }
  test("a cursor used by another reader, another expression or the other door is refused by code as on PostgreSQL, and the head's job reads alike") {
    timed("refusals and job") { checked("refusal"); checked("job") }
  }
}

/** The lineage history: a source published by the product's own worker as a root and two incremental versions (carried windows and
  * windows that the child replaced, passages that carry tags, Context fragments), a second source whose second revision replaces its
  * first, and a head that is ahead of its published view. The versions are pinned as on PostgreSQL, and every read of a pinned view, of
  * the published view and of the head is compared with PostgreSQL's answer before the freeze. */
final class PostgresToMongoRehearsedLineageTest extends ServerSuite {
  // PROVISIONAL (ruling F, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 10.minutes
  import RehearsedSupport.*
  import RehearsedReads.*

  private final case class History(lineage: UUID, swap: UUID, plain: UUID, views: Vector[ContentView], swapViews: Vector[ContentView], probes: List[Probe],
      before: Map[String, Either[String, Any]])

  private val annotator: ScriptedAnnotator = new ScriptedAnnotator {
    def annotate(owner: String, window: ProblemPassages.Window, previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
      import ProblemPassages.*
      Decision(window.fragments.zipWithIndex.map { (f, i) =>
        val lo = Point(i, 0); val hi = Point(i + 1, 0)
        if (f.text.startsWith("context ")) Part.context(lo, hi) else Part(lo, hi, false, "stems running run repeated", List("running", s"w${f.messagePosition / 32}"))
      })
    }
  }
  /** One direction for each message, by its number: the pieces stand at well separated angles, so that a query's order is not the rounding's. */
  private val embedder: Embedder = new Embedder {
    private def angle(text: String): Double =
      ("[0-9]+".r.findAllIn(text).toList.lastOption.map(_.toInt).getOrElse(0) + (if (text.contains("tail")) 80 else 0)) * 0.0175
    def documents(owner: String, text: List[String]): IO[List[List[Double]]] = IO(text.map(t => at(angle(t))))
    def query(owner: String, text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
  }
  private def requestFor(texts: Vector[String], source: SourceIdentity, revision: Int): IngestRequest = {
    val messages = texts.zipWithIndex.map((t, i) => Message(s"m$i", None, "user", t, None, i)).toList
    val raw = messages.map(m => Json.obj("id" -> Json.fromString(m.id), "text" -> Json.fromString(m.text)).noSpaces + "\n").mkString
    Product.snapshot().copy(source = source, expectedRevision = revision, digest = chronicle.Wire.hash(raw), messages = messages, files = List(RawFile("session.jsonl", chronicle.Wire.hash(raw), raw)))
  }
  private def chunkKey(c: Chunk): Any = (c.id, c.sessionId, c.text, c.summary, c.tags, c.spans)
  private def chunkPages(reads: SessionReads, id: UUID, selector: Option[ContentView]): Any = {
    def loop(offset: Int, seen: List[Any]): List[Any] = {
      val r = reads.pageChunks("a", id, offset, 20, selector)
      val all = seen :+ ((r.chunks.map(chunkKey), r.total, r.offset, r.view))
      if (offset + 20 >= r.total) all else loop(offset + 20, all)
    }
    loop(0, Nil)
  }

  private val contents = Vector.tabulate(76)(i => if (i % 2 == 1) s"context $i" else s"the running $i")
  private def tail(v: Int): Vector[String] = Vector.tabulate(v * 2)(i => if (i % 2 == 0) s"the running tail $i" else s"context tail $i")
  private def swapped(word: String, n: Int): Vector[String] = Vector.tabulate(n)(i => if (i % 2 == 1) s"context $i" else s"the swapping $word $i")
  /** The workers of one world: the ordinary archive installs the pieces of what it publishes, the archive whose count limit is zero is
    * refused the index of every publication (the omission, which detaches a live life). */
  private def workers(w: World): (Worker, Worker) = {
    val omitting = new PostgresArchive(w.db, w.config) { override protected def piecesCountLimit: Int = 0 }
    (ModelFixtures.worker(new PostgresArchive(w.db, w.config), annotator, embedder, w.config, logstage.IzLogger()),
      ModelFixtures.worker(omitting, annotator, embedder, w.config, logstage.IzLogger()))
  }

  private def history(w: World): History = {
    val pg = w.pg
    val (installing, omitting) = workers(w)
    val source = Product.snapshot().source
    // The root installs its pieces; its incremental children are published with the index refused (the omission that follows a detach).
    val root = pg.ingest("a", requestFor(contents, source, 0)); assert(run(installing.once))
    val views = ListBuffer(pg.session("a", root.sessionId).view)
    (1 to 2).foreach { v =>
      pg.ingest("a", requestFor(contents ++ tail(v), source, v)); assert(run(omitting.once))
      views += pg.session("a", root.sessionId).view
    }
    // A second source whose second revision replaces its first, and a third that stays installed beside them.
    val other = Product.snapshot().source
    val swap = pg.ingest("a", requestFor(swapped("alpha", 10), other, 0)); assert(run(installing.once))
    val swapViews = ListBuffer(pg.session("a", swap.sessionId).view)
    pg.ingest("a", requestFor(swapped("beta", 12), other, 1)); assert(run(omitting.once))
    swapViews += pg.session("a", swap.sessionId).view
    val plain = pg.ingest("a", requestFor(Vector.tabulate(20)(i => if (i % 2 == 1) s"context $i" else s"the plain running $i"), Product.snapshot().source, 0)); assert(run(installing.once))
    // The head is ahead of the published view: the third version is ingested and never published.
    pg.ingest("a", requestFor(contents ++ tail(3), source, 3))
    val (lineage, version) = (root.sessionId, views.toVector)
    assert(version.map(_.generationId).distinct.size == 3 && version.forall(_.generationId.nonEmpty), s"the versions are not three generations: $version")

    val found = ListBuffer.empty[Probe]
    def probe(group: String, label: String)(read: Doors => Any): Unit = found += Probe(group, label, read)
    def pin(id: UUID, name: String, selector: Option[ContentView]): Unit = {
      probe("pins", s"session $name")(d => { val r = d.reads.readSession("a", id, selector); (r.session, r.chunks.map(chunkKey)) })
      probe("pins", s"chunk pages $name")(d => chunkPages(d.reads, id, selector))
      probe("pins", s"passages $name")(_.reads.passages("a", id, 0, 100, selector))
      probe("pins", s"spans of the first passages $name")(d => d.reads.passages("a", id, 0, 100, selector).passages.take(3).map(p => d.reads.passageSpans("a", id, p.id, 0, 50, selector)))
      probe("pins", s"messages $name")(_.reads.messages("a", id, 0, 100, selector))
      probe("pins", s"denied $name")(_.reads.readSession("b", id, selector))
    }
    def around(id: UUID, name: String, view: ContentView): Unit = {
      Vector("m10", "m11", "m76").foreach { message =>
        probe("context", s"context of $message $name")(_.reads.readMessageContext("a", id, view, Span(message, 0, 3), 60, 60))
        probe("context", s"place of $message $name")(_.reads.locateMessage("a", id, view, message))
      }
      probe("context", s"Find in the session $name")(_.reads.searchSessionMessages("a", id, view, "running 10", None, 10, ReadBudget.unrestricted))
    }
    views.zipWithIndex.foreach { (view, n) => pin(lineage, s"of version $n", Some(view)); around(lineage, s"of version $n", view) }
    pin(lineage, "of the published view", None)
    pin(lineage, "of the head", Some(ContentView(4, None)))
    swapViews.zipWithIndex.foreach { (view, n) => pin(swap.sessionId, s"of the swap's revision $n", Some(view)); around(swap.sessionId, s"of the swap's revision $n", view) }
    probe("pins", "the head and the published view")(d => (d.reads.session("a", lineage), d.reads.session("a", swap.sessionId)))

    def hits(d: Doors, text: String, vector: Option[List[Double]], mode: SearchMode, ordered: Boolean): Any =
      hitsOf(d.search.search("a", SearchQuery(text, mode, unfiltered, 10, 0), SessionScope(List(lineage), Nil), vector, ReadBudget.unrestricted), ordered)
    probe("search", "a unique word of the root")(hits(_, "running 10", None, SearchMode.Lexical, true))
    probe("search", "a unique word of the tail")(hits(_, "tail 4", None, SearchMode.Lexical, true))
    probe("search", "an installed session's unique word")(hits(_, "plain running 4", None, SearchMode.Lexical, true))
    probe("search", "a word of every piece")(d => { val r = d.search.search("a", lexicalQuery("running"), SessionScope.none, None, ReadBudget.unrestricted); (r.total, r.countScope, r.hits.size, r.hits.map(_.session.id).toSet) })
    probe("search", "the nearest pieces")(hits(_, "", Some(at(-0.3)), SearchMode.Semantic, true))
    probe("search", "hybrid")(hits(_, "running 10", Some(at(-0.3)), SearchMode.Hybrid, true))
    probe("search", "facets")(_.search.facets("a", unfiltered, SessionScope.none, ReadBudget.unrestricted))
    probe("search", "facets of the lineage")(_.search.facets("a", unfiltered, SessionScope(List(lineage), Nil), ReadBudget.unrestricted))
    probe("search", "tags")(_.search.tags("a", TagSearchQuery("", unfiltered, None, 10, SessionScope.none), ReadBudget.unrestricted))
    probe("search", "tags of a prefix")(_.search.tags("a", TagSearchQuery("w", unfiltered, None, 10, SessionScope.none), ReadBudget.unrestricted))
    probe("search", "denied")(d => hitsOf(d.search.search("b", lexicalQuery("running 10"), SessionScope(List(lineage), Nil), None, ReadBudget.unrestricted), true))
    Vector("mode:lexical running 10", "mode:semantic running", "mode:hybrid running 10", "tag:w1").foreach { expression =>
      probe("archive", s"table '$expression'")(table(_, "a", expression, 1))
      probe("archive", s"cards '$expression'")(cards(_, "a", expression, 1))
      probe("archive", s"table '$expression' as b")(table(_, "b", expression, 10))
    }
    val probes = found.toList
    History(lineage, swap.sessionId, plain.sessionId, version, swapViews.toVector, probes, answers(probes, pgDoors(w)))
  }

  private val arranged = arrangement("lineage", published)(history)
  override def munitFixtures = List(arranged)
  private def imported = arranged()
  private def checked(group: String): Unit = agree(group, imported.history.probes, imported.history.before, imported.doors)

  test("the command moved the publication kinds, and the versions of the source are told apart by PostgreSQL's own answers") {
    timed("kinds and controls") {
      val i = imported
      println(s"  kinds with rows: ${i.kinds.map((k, n) => s"$k=$n").mkString(", ")}")
      Vector(Kind.Generation, Kind.Interval, Kind.Passage, Kind.Span, Kind.Context, Kind.Piece, Kind.PieceLink, Kind.PublicationTag, Kind.LineageTag,
        Kind.IndexExpectation, Kind.IndexInstallation, Kind.IndexPiece, Kind.IndexOmission).foreach(k => assert(i.count(k) > 0, s"the command moved no row of $k"))
      def passages(name: String): PassagesResult = i.history.before(s"passages $name").toOption.get.asInstanceOf[PassagesResult]
      val totals = (0 to 2).map(n => passages(s"of version $n").total)
      assert(totals.sorted == totals && totals.distinct.size == 3, s"the versions have no growing passage counts: $totals")
      val chunks = (0 to 2).map(n => i.history.before(s"chunk pages of version $n"))
      assert(chunks.distinct.size == 3, "two versions answer the same chunk pages")
      assert(i.history.before("chunk pages of the published view") == i.history.before("chunk pages of version 2"), "the published view is not the last version")
      assert(i.history.before("session of the published view") == i.history.before("session of version 2"), "the published view's session is not the last version's")
      assert(i.history.before("passages of the head").isLeft || i.history.before("passages of the head") != i.history.before("passages of version 2"))
      val swapped = (0 to 1).map(n => i.history.before(s"chunk pages of the swap's revision $n"))
      assert(swapped.distinct.size == 2, "the swap's revisions answer the same chunk pages")
      same(i.history.before("denied of version 1").isLeft, true)
    }
  }
  test("each pinned version, the published view and the head are read as on PostgreSQL: session, chunks, passages, spans, messages, denied reader") {
    timed("pins")(checked("pins"))
  }
  test("the Context of anchors in carried, replaced and tail content, the places of messages and Find in a pinned view are read as on PostgreSQL") {
    timed("context")(checked("context"))
  }
  // The children of the lineage and of the swap are published with the index refused: only the plain session is served by content. Search and
  // Archive content over an incremental child's pieces is NOT REACHED (an installed child over an installed parent is refused by the next case).
  test("the shared search over the plain session and the metadata-only lineage and swap, its facets and tag counts answer as PostgreSQL did") {
    timed("search")(checked("search"))
  }
  test("the Archive's Table and Cards over the lineage page as PostgreSQL's door did") {
    timed("archive")(checked("archive"))
  }

  /** STORE'S OWN ANSWER (DONE-m14b, "still refused"): an installation that replaces a head. The product's own worker installs the pieces of
    * each version of an incremental lineage, so the child's installation replaces the parent's installed head. */
  test("an incremental lineage whose child installs over its parent's installed head is refused at preflight by type, the source stays frozen and the target unreserved") {
    timed("refused lineage") {
      withWorld(published) { w =>
        val (installing, _) = workers(w)
        val source = Product.snapshot().source
        w.pg.ingest("a", requestFor(contents, source, 0)); assert(run(installing.once))
        w.pg.ingest("a", requestFor(contents ++ tail(1), source, 1)); assert(run(installing.once))
        val ran = w.invoke("run")
        println(s"  the command: exit ${ran.code}, refusal ${ran.refusal}, kind ${ran.kind}, range ${ran.range}, phase ${ran.phase}")
        same(ran.code, 1, ran.text)
        same((ran.refusal, ran.kind, ran.range, ran.phase), (Some("UnrepresentableStaging"), Some("IndexInstallation"), Some("99"), Some("Preflight")))
        val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
        w.targetNow(Some(frozen)).standing match {
          case TargetStanding.Empty(_) => ()
          case other => fail(s"the target stands as $other")
        }
        w.sanitized(ran)
      }
    }
  }
}

/** The lives history: sessions whose pieces lives a detach advanced (one installed again, one omitted after a detach, one whose omission
  * detached nothing), an unrelated installed neighbour, a session published and then purged, and a second owner whose indexing is turned
  * off. Every revision is the product's own: an installing publication, and a publication that a count limit of zero refuses its index.
  * PostgreSQL answers before the freeze, with the second owner's indexing on and off; the selected process answers the off state. */
final class PostgresToMongoRehearsedLivesTest extends ServerSuite {
  // PROVISIONAL (ruling F, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 10.minutes
  import RehearsedSupport.*
  import RehearsedReads.*

  private val Pieces = SessionProjection.piecesNamespace
  private final case class Ids(unrelated: UUID, again: UUID, later: UUID, retained: UUID, gone: UUID, held: UUID)
  private final case class History(ids: Ids, lives: Map[UUID, Incarnation], probes: List[Probe], on: Map[String, Either[String, Any]], off: Map[String, Either[String, Any]],
      generation: Map[UUID, UUID])

  /** One session by its revisions in turn: `true` installs its pieces, `false` is refused its index (the omission). */
  private def keptLife(steps: List[Boolean])(step: (Boolean, IngestRequest) => UUID): UUID = {
    require(steps.headOption.contains(true), "a session starts with a publication that installs")
    val first = PiecesPreparationContract.request(1, None, 0)
    steps.zipWithIndex.map { (installs, n) => step(installs, if (n == 0) first else PiecesPreparationContract.request(1, Some(first.source), n)) }.distinct match {
      case List(id) => id
      case other => throw new AssertionError(s"the revisions of one session named $other")
    }
  }
  private def keptSteps(w: World, vector: List[Double]): (Boolean, IngestRequest) => UUID = {
    val installing = new PostgresArchive(w.db, w.config)
    val omitting = new PostgresArchive(w.db, w.config) { override protected def piecesCountLimit: Int = 0 }
    (installs, request) => {
      val by = if (installs) installing else omitting
      val id = by.ingest(PiecesPreparationContract.Owner, request).sessionId
      val claim = by.claim(Set(w.config.profile), ClaimScope.Owner(PiecesPreparationContract.Owner), Worker.Leases.production.lease.toSeconds.toInt)
        .getOrElse(throw new AssertionError(s"no claim for revision ${request.expectedRevision + 1}"))
      assert(by.publishProblems(claim, PiecesPreparationContract.rows(claim, 2, vector)), s"revision ${request.expectedRevision + 1} did not complete")
      id
    }
  }
  private def lifeOf(w: World, id: UUID): Incarnation = w.db.searchUnits.readJoined((_, _, pieces, _) => pieces.incarnation(id.toString))
  private def namespace(name: String): MongoRetrieval =
    new MongoRetrieval(name, None, SearchPolicy.candidatesPerLeg, None, ponygirls.retrieval.mongodb.RetrievalLimits.production, ponygirls.retrieval.RetrievalLayout.Manifest)
  private def livesOf(mongo: TestDatabase): Map[UUID, Incarnation] =
    mongo.store(ServerSuite.Limits).read(Evidence.reader.lives(_, namespace(Pieces), None, PageRequest(RowLimit(16), ByteBudget(2L * 1024 * 1024))))
      .map(l => UUID.fromString(l.source) -> l.incarnation).toMap

  private def history(w: World): History = {
    val (pg, cfg, owner) = (w.pg, w.config, PiecesPreparationContract.Owner)
    val unrelated = keptLife(List(true))(keptSteps(w, List(0.6, 0.6, 0.0)))
    val again = keptLife(List(true, false, true))(keptSteps(w, List(1.0, 0.2, 0.0)))
    val later = keptLife(List(true, false, true, false))(keptSteps(w, List(0.3, 0.9, 0.0)))
    val retained = keptLife(List(true, false, false))(keptSteps(w, List(0.2, 1.0, 0.0)))
    // A session published, then purged by its owner, beside the kept ones.
    val gone = publish(pg, cfg, owner, head("purged notes", List("original finding of the purged"), "x", "2026-02-01T00:00:00Z", "prod-gone"), _ => at(0.2), _ => Nil)
    assert(new PostgresOwnerMutations(new PostgresAccountUnits(w.db)).mutate(owner)(_.purge(gone)))
    new PostgresMaintenance(w.db.maintenance, logstage.IzLogger()).deletePurged.unsafeRunSync()
    // The second owner's session, installed while its owner's indexing is on.
    val held = publish(pg, cfg, "b", head("held notes", List("original finding of the held owner"), "x", "2026-02-02T00:00:00Z", "prod-held"), _ => at(0.25), _ => Nil)
    val ids = Ids(unrelated, again, later, retained, gone, held)
    val lives = Map(unrelated -> lifeOf(w, unrelated), again -> lifeOf(w, again), later -> lifeOf(w, later), retained -> lifeOf(w, retained))
    same(lives, Map(unrelated -> Incarnation(0L, true), again -> Incarnation(1L, true), later -> Incarnation(2L, false), retained -> Incarnation(1L, false)))
    val generation = Vector(unrelated, again, later, retained, held).map(id => id -> pg.session(if (id == held) "b" else owner, id).view.generationId.get).toMap

    val collected = ListBuffer.empty[Probe]
    def probe(group: String, label: String)(read: Doors => Any): Unit = collected += Probe(group, label, read)
    for (reader <- List("a", "b", "c")) {
      probe("search", s"lexical finding as $reader")(found(_, reader, lexicalQuery("finding"), None))
      probe("search", s"lexical purged as $reader")(found(_, reader, lexicalQuery("purged"), None))
      probe("search", s"lexical title word of the held owner's session as $reader")(found(_, reader, lexicalQuery("held"), None))
      probe("search", s"semantic as $reader")(found(_, reader, SearchQuery("", SearchMode.Semantic, unfiltered, 10, 0), Some(at(-0.3))))
      probe("search", s"hybrid as $reader")(found(_, reader, SearchQuery("finding", SearchMode.Hybrid, unfiltered, 10, 0), Some(at(-0.3))))
      probe("search", s"facets as $reader")(_.search.facets(reader, unfiltered, SessionScope.none, ReadBudget.unrestricted))
      probe("search", s"tags as $reader")(_.search.tags(reader, TagSearchQuery("", unfiltered, None, 10, SessionScope.none), ReadBudget.unrestricted))
      Vector("mode:lexical finding", "mode:hybrid finding", "mode:semantic finding", "mode:hybrid held", "mode:lexical held").foreach { expression =>
        probe("archive", s"table '$expression' as $reader")(table(_, reader, expression, 2))
        probe("archive", s"cards '$expression' as $reader")(cards(_, reader, expression, 2))
      }
    }
    probe("search", "scoped to an omitted session")(found(_, "a", lexicalQuery("finding"), None, SessionScope(List(later, retained), Nil)))
    Vector("unrelated" -> unrelated, "again" -> again, "later" -> later, "retained" -> retained, "purged" -> gone, "held" -> held).foreach { (name, id) =>
      val reader = if (id == held) "b" else "a"
      probe("reads", s"session $name")(_.reads.session(reader, id))
      probe("reads", s"chunks of $name")(_.reads.pageChunks(reader, id, 0, 20, None).chunks.map(c => (c.id, c.text, c.summary, c.tags, c.spans)))
      probe("reads", s"passages of $name")(_.reads.passages(reader, id, 0, 20, None))
      probe("reads", s"$name read by the other owner")(_.reads.session(if (id == held) "a" else "b", id))
    }
    val probes = collected.toList
    val pgd = pgDoors(w)
    val on = answers(probes, pgd)
    w.db.transaction { c =>
      ponygirls.auth.IndexingPreferenceSql.store(c, ponygirls.auth.IndexingService.Chronicle, cfg.indexingPolicy).setChoice("b", ponygirls.auth.IndexingChoice.Disable); ()
    }
    History(ids, lives, probes, on, answers(probes, pgd), generation)
  }

  private val arranged = arrangement("lives", published)(history)
  override def munitFixtures = List(arranged)
  private def imported = arranged()
  private def checked(group: String): Unit = agree(group, imported.history.probes, imported.history.off, imported.doors)

  test("the command moved the lives, the omissions and the held owner's installation, and the stored lives are the source's") {
    timed("kinds and lives") {
      val i = imported; val h = i.history
      println(s"  kinds with rows: ${i.kinds.map((k, n) => s"$k=$n").mkString(", ")}")
      Vector(Kind.Generation, Kind.IndexExpectation, Kind.IndexInstallation, Kind.IndexPiece, Kind.IndexOmission, Kind.AdmissionAccount)
        .foreach(k => assert(i.count(k) > 0, s"the command moved no row of $k"))
      val stored = livesOf(i.mongo)
      same(stored.view.filterKeys(h.lives.contains).toMap, h.lives)
      same(stored.get(h.ids.gone), Some(Incarnation(1L, false)))
      // The preconditions that tell the probes apart: the held owner is served before its indexing is off and metadata-only after, and a purged session reads nowhere.
      assert(h.on("lexical finding as b") != h.off("lexical finding as b"), "turning the owner's indexing off changed no answer of the source")
      Vector("lexical title word of the held owner's session as b", "table 'mode:hybrid held' as b", "table 'mode:lexical held' as b").foreach(label =>
        println(s"  the held owner, indexing on:  $label -> ${clip(h.on(label)).take(260)}\n  the held owner, indexing off: $label -> ${clip(h.off(label)).take(260)}"))
      assert(h.off("lexical finding as a").isRight && h.off("lexical purged as a") != h.off("lexical finding as a"))
      assert(h.off("session purged").isLeft && h.off("session later").isRight, s"purged ${clip(h.off("session purged"))}")
    }
  }
  test("the shared search serves the installed sessions by content, the omitted, purged and held ones not, as PostgreSQL did") {
    timed("shared search") { checked("search") }
  }
  test("the Archive's Table and Cards list every readable head and place content only where a piece is installed, as PostgreSQL's door did") {
    timed("Archive") { checked("archive") }
  }
  test("session, chunk and passage reads of kept, omitted, purged and held sessions answer as PostgreSQL did, a purged session by code") {
    timed("reads") { checked("reads") }
  }
  test("the answers are the source's after the service is released and served again, a write through the second handle is read, and the completion is not rebased") {
    timed("serve, release, serve again, write") {
      val i = imported; val h = i.history
      val control = i.mongo.rows(MongoTransferJournal.control.name)
      val first = answers(h.probes, i.doors)
      same(first, h.off)
      i.stop(); i.start()
      same(answers(h.probes, i.doors), h.off)
      same(i.mongo.rows(MongoTransferJournal.control.name), control)
      // A new publication and a new ingest through the second handle only.
      val two = i.root
      val request = PiecesPreparationContract.request(2, None, 0)
      val made = two.sessions.ingest("a", request).sessionId
      val claim = two.sessions.claim(Set(i.config.profile), ClaimScope.Owner("a"), 300).getOrElse(throw new AssertionError("no claim on the second handle"))
      same(claim.sessionId, made)
      assert(two.sessions.publishProblems(claim, PiecesPreparationContract.rows(claim, 2, at(0.05))), "the second handle's publication did not install")
      def sessionsOf(reader: String, word: String): Set[UUID] = two.search.search(reader, lexicalQuery(word), None).hits.map(_.session.id).toSet
      val now = sessionsOf("a", "finding")
      assert(now.contains(made), "the new publication is not found")
      same(now - made, sessionIds(h.off("lexical finding as a")))
      assert(!now.contains(h.ids.gone) && !now.contains(h.ids.later) && !now.contains(h.ids.retained), s"a purged or omitted session is found: $now")
      same(livesOf(i.mongo).get(made), Some(Incarnation(0L, true)))
      same(livesOf(i.mongo).view.filterKeys(h.lives.contains).toMap, h.lives)
      same(i.mongo.rows(MongoTransferJournal.control.name), control)
    }
  }
}

/** The maintenance history, on an installed and nonempty import served by the selected process and then released: a published session that
  * no installation of pieces follows (the fill's real work) beside a twin that PostgreSQL's own fill installed, a second owner whose
  * indexing is off (the held walk's work, restored by turning it on), sessions whose pieces lives a detach advanced (the sweep's eligible
  * work) and an installed survivor. PostgreSQL's own ordinary verification runs on the pre-state before the freeze. The collection
  * authority of a stopped store is a FIXTURE: no shipping provider exists, and nothing here shows a deployed exclusion. */
final class PostgresToMongoRehearsedMaintenanceTest extends ServerSuite {
  // PROVISIONAL (ruling F, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 10.minutes
  import RehearsedSupport.*
  import RehearsedReads.*

  private val Journal = MongoPiecesJournalDocs.collection.name
  private val Staged = MongoRetrieval.Staged
  private final case class Ids(installed: UUID, again: UUID, later: UUID, bare: UUID, twin: UUID, held: UUID, gone: UUID)
  private final case class Verdict(pieces: Boolean, ok: Boolean, lines: List[String])
  private final case class History(ids: Ids, generation: Map[UUID, UUID], probes: List[Probe], on: Map[String, Either[String, Any]], off: Map[String, Either[String, Any]],
      walks: List[Verdict])

  private def keptLife(steps: List[Boolean])(step: (Boolean, IngestRequest) => UUID): UUID = {
    val first = PiecesPreparationContract.request(1, None, 0)
    steps.zipWithIndex.map { (installs, n) => step(installs, if (n == 0) first else PiecesPreparationContract.request(1, Some(first.source), n)) }.distinct match {
      case List(id) => id
      case other => throw new AssertionError(s"the revisions of one session named $other")
    }
  }
  private def keptSteps(w: World, vector: List[Double]): (Boolean, IngestRequest) => UUID = {
    val installing = new PostgresArchive(w.db, w.config)
    val omitting = new PostgresArchive(w.db, w.config) { override protected def piecesCountLimit: Int = 0 }
    (installs, request) => {
      val by = if (installs) installing else omitting
      val id = by.ingest(PiecesPreparationContract.Owner, request).sessionId
      val claim = by.claim(Set(w.config.profile), ClaimScope.Owner(PiecesPreparationContract.Owner), 300).getOrElse(throw new AssertionError("no claim"))
      assert(by.publishProblems(claim, PiecesPreparationContract.rows(claim, 2, vector)), "the revision did not complete")
      id
    }
  }
  /** PostgreSQL's own ordinary verification of its pre-state, through the command's archive: the verdict and how many lines it printed. */
  private def sourceWalk(w: World, pieces: Boolean): Verdict = {
    val saved = w.db.transaction(EmbeddingLedger.saved)
    val command = PostgresLifecycle.command(w.config, EmbeddingResolution.declared(w.config, saved), _ => ())
    try {
      val lines = ListBuffer.empty[String]
      val ok = run(SearchVerify.reporting(line => { lines += line; () })(command.verify.run(pieces, _)))
      Verdict(pieces, ok, lines.toList)
    } finally command.close()
  }
  private def shapes(answer: Either[String, Any]): Map[UUID, List[(String, String, List[String], List[Span])]] = answer match {
    case Right((hits: List[?], _, _, _)) => hits.collect { case (s: SessionInfo, cs: List[?]) =>
      s.id -> cs.collect { case (_, text: String, summary: String, tags: List[?], spans: List[?]) => (text, summary, tags.map(_.toString), spans.collect { case sp: Span => sp }) }
    }.toMap
    case other => throw new AssertionError(s"not an ordered search answer: $other")
  }

  private def history(w: World): History = {
    val (pg, cfg) = (w.pg, w.config)
    val installed = publish(pg, cfg, "a", head("quartz notes", List("quartz lantern"), "x", "2026-03-01T00:00:00Z", "prod-quartz"), _ => at(0.3), _ => List("metal"))
    val again = keptLife(List(true, false, true))(keptSteps(w, List(1.0, 0.2, 0.0)))
    val later = keptLife(List(true, false, true, false))(keptSteps(w, List(0.3, 0.9, 0.0)))
    val bare = unprepared(w, "a", head("ridge notes", List("basalt ridge"), "y", "2026-03-02T00:00:00Z", "prod-bare"), _ => at(0.5))
    val twin = unprepared(w, "a", head("ridge twin", List("basalt ridge"), "y", "2026-03-03T00:00:00Z", "prod-twin"), _ => at(0.5))
    same(pg.fillPieces(twin, RetrievalUnit.MaxManifestPieces), PiecesFill.Outcome.Installed)
    val held = publish(pg, cfg, "b", head("held notes", List("original finding of the held owner"), "x", "2026-03-04T00:00:00Z", "prod-held"), _ => at(0.25), _ => Nil)
    // A session published and then purged by its owner: the sweep's purge denial.
    val gone = publish(pg, cfg, "a", head("purged notes", List("original purged finding"), "x", "2026-03-05T00:00:00Z", "prod-gone"), _ => at(0.2), _ => Nil)
    assert(new PostgresOwnerMutations(new PostgresAccountUnits(w.db)).mutate("a")(_.purge(gone)))
    new PostgresMaintenance(w.db.maintenance, logstage.IzLogger()).deletePurged.unsafeRunSync()
    val ids = Ids(installed, again, later, bare, twin, held, gone)
    val generation = Vector(installed, again, later, bare, twin).map(id => id -> pg.session("a", id).view.generationId.get).toMap + (held -> pg.session("b", held).view.generationId.get)

    val collected = ListBuffer.empty[Probe]
    def probe(group: String, label: String)(read: Doors => Any): Unit = collected += Probe(group, label, read)
    for (reader <- List("a", "b")) {
      Vector("quartz", "basalt", "finding", "held").foreach(word => probe("search", s"lexical $word as $reader")(found(_, reader, lexicalQuery(word), None)))
      probe("search", s"semantic as $reader")(found(_, reader, SearchQuery("", SearchMode.Semantic, unfiltered, 10, 0), Some(at(-0.3))))
      Vector("mode:hybrid basalt", "mode:hybrid finding", "mode:lexical quartz", "mode:hybrid held").foreach { expression =>
        probe("archive", s"table '$expression' as $reader")(table(_, reader, expression, 2))
        probe("archive", s"cards '$expression' as $reader")(cards(_, reader, expression, 2))
      }
    }
    probe("reads", "session purged")(_.reads.session("a", gone))
    probe("search", "lexical purged as a")(found(_, "a", lexicalQuery("purged"), None))
    Vector("bare" -> bare, "twin" -> twin, "later" -> later).foreach { (name, id) =>
      probe("reads", s"session $name")(_.reads.session("a", id))
      probe("reads", s"chunks of $name")(_.reads.pageChunks("a", id, 0, 20, None).chunks.map(c => (c.text, c.summary, c.tags, c.spans)))
    }
    val probes = collected.toList
    val pgd = pgDoors(w)
    val on = answers(probes, pgd)
    w.db.transaction { c =>
      ponygirls.auth.IndexingPreferenceSql.store(c, ponygirls.auth.IndexingService.Chronicle, cfg.indexingPolicy).setChoice("b", ponygirls.auth.IndexingChoice.Disable); ()
    }
    val off = answers(probes, pgd)
    History(ids, generation, probes, on, off, List(sourceWalk(w, false), sourceWalk(w, true)))
  }

  private val arranged = arrangement("maintenance", published)(history)
  override def munitFixtures = List(arranged)
  private def imported = arranged()
  private def reasonOf(error: Throwable): Option[MongoCollectionControl.Reason] =
    Iterator.iterate[Throwable](error)(_.getCause).takeWhile(_ != null).collectFirst { case refused: MongoCollectionControl.Refused => refused.reason }
  private def walk(i: Imported[History], operation: Command): (Either[String, Boolean], List[String]) = {
    val lines = ListBuffer.empty[String]
    val verdict = try Right(i.command(operation, line => { lines.synchronized { lines += line }; () })) catch {
      case e: DomainError => Left(e.code)
      case e: Exception => Left("exception " + e.getClass.getName)
    }
    (verdict, lines.toList)
  }
  private def named(ids: Ids, line: String): String =
    Vector("installed" -> ids.installed, "again" -> ids.again, "later" -> ids.later, "bare" -> ids.bare, "twin" -> ids.twin, "held" -> ids.held, "purged" -> ids.gone)
      .foldLeft(line.take(220))((text, entry) => text.replace(entry._2.toString, entry._1))
  private val Ordinary = Command("search-verify", Nil)
  private val Pieces = Command("search-verify", List("pieces"))
  private val Held = Command("search-verify-held", Nil)
  private val Fill = Command("search-fill", Nil)

  test("the command moved a nonempty import, and the selected process serves what PostgreSQL's pre-freeze doors answered") {
    timed("served import") {
      val i = imported; val h = i.history
      println(s"  kinds with rows: ${i.kinds.map((k, n) => s"$k=$n").mkString(", ")}")
      Vector(Kind.Generation, Kind.Piece, Kind.Job, Kind.IndexExpectation, Kind.IndexInstallation, Kind.IndexPiece, Kind.IndexOmission, Kind.AdmissionAccount)
        .foreach(k => assert(i.count(k) > 0, s"the command moved no row of $k"))
      agree("search", h.probes, h.off, i.doors); agree("archive", h.probes, h.off, i.doors); agree("reads", h.probes, h.off, i.doors)
      // The work that the walks find: the bare session is no hit before the fill, and the held owner's content is no hit while its indexing is off.
      assert(!sessionIds(h.off("lexical basalt as a")).contains(h.ids.bare) && sessionIds(h.off("lexical basalt as a")).contains(h.ids.twin))
      assert(h.on("lexical finding as b") != h.off("lexical finding as b"), "the held owner's answers do not tell on from off")
    }
  }

  test("search-verify, search-verify pieces and search-verify-held run on the installed import with the service released, and the ordinary verdicts are PostgreSQL's") {
    timed("verify walks") {
      val i = imported; val h = i.history
      val ordinary = walk(i, Ordinary); val pieces = walk(i, Pieces); val held = walk(i, Held)
      println(s"  verdicts: ordinary ${ordinary._1} (${ordinary._2.size} lines), pieces ${pieces._1} (${pieces._2.size} lines), held ${held._1} (${held._2.size} lines)")
      println(s"  PostgreSQL's walks on the pre-state: ${h.walks}")
      held._2.foreach(line => println("  held: " + named(h.ids, line)))
      // The findings by session, not only the verdict: the lines that name a session, with the sessions told by their roles.
      def findings(lines: List[String]): Set[String] = lines.map(named(h.ids, _)).filter(_.contains("session=")).toSet
      h.walks.foreach(w => println(s"  PostgreSQL's walk (pieces=${w.pieces}): ${w.lines.map(named(h.ids, _))}"))
      println(s"  MongoDB's walks: ordinary ${ordinary._2.map(named(h.ids, _))}; pieces ${pieces._2.map(named(h.ids, _))}")
      same(findings(ordinary._2), findings(h.walks.head.lines))
      same(findings(pieces._2), findings(h.walks(1).lines))
      same(ordinary._1, Right(h.walks.head.ok))
      same(pieces._1, Right(h.walks(1).ok))
      assert(held._1.isRight, s"the held verification is refused: ${held._1}")
    }
  }

  test("search-fill gives the bare session its installation by both acquisitions, and the held owner stays held while its indexing is off") {
    timed("fill") {
      val i = imported; val h = i.history
      val (verdict, lines) = walk(i, Fill)
      println(s"  fill: $verdict, ${lines.size} lines")
      lines.foreach(line => println("  fill line: " + named(h.ids, line)))
      same(verdict, Right(true))
      i.start()
      val basalt = i.doors.search.search("a", lexicalQuery("basalt"), None).hits
      val shape = shapes(coded(found(i.doors, "a", lexicalQuery("basalt"), None)))
      same(basalt.map(_.session.id).toSet, Set(h.ids.bare, h.ids.twin))
      same(shape(h.ids.bare), shape(h.ids.twin))
      same(shapes(h.off("lexical basalt as a"))(h.ids.twin), shape(h.ids.twin))
      same(coded(found(i.doors, "b", lexicalQuery("finding"), None)), h.off("lexical finding as b"))
    }
  }

  // The fill's held acquisition finds no held (earlier-space or off-owner) work to restore here: the owner's access comes back by consent at serving.
  test("an owner whose indexing is turned on again is served as before the indexing was off, at serving and after a fill") {
    timed("restoration") {
      val i = imported; val h = i.history
      i.start()
      val config = i.config
      i.root.selected.storage.accounts.write { unit =>
        unit.accounts.indexing(ponygirls.auth.IndexingService.Chronicle, config.indexingPolicy).setChoice("b", ponygirls.auth.IndexingChoice.Enable); ()
      }
      // Between the choice and the fill: the access is already the source's answer from before the indexing was off.
      same(coded(found(i.doors, "b", lexicalQuery("finding"), None)), h.on("lexical finding as b"))
      val (verdict, lines) = walk(i, Fill)
      println(s"  fill after the owner's choice: $verdict, ${lines.size} lines")
      lines.foreach(line => println("  fill line: " + named(h.ids, line)))
      val after = List(Ordinary, Pieces, Held).map(c => walk(i, c))
      println(s"  verdicts after the restoration: ${after.map(_._1)}")
      after.last._2.foreach(line => println("  held after the restoration: " + named(h.ids, line)))
      same(verdict, Right(true))
      same(after.map(_._1), List(Right(true), Right(true), Right(false)))
      i.start()
      val again = coded(found(i.doors, "b", lexicalQuery("finding"), None))
      same(sessionIds(again), sessionIds(h.on("lexical finding as b")))
      same(shapes(again), shapes(h.on("lexical finding as b")))
      same(coded(table(i.doors, "b", "mode:lexical quartz", 2)), h.on("table 'mode:lexical quartz' as b"))
    }
  }

  test("the logical sweep of the selected maintenance, with a replaced revision to collect, leaves every answer as it was and a purged session denied by code") {
    timed("sweep") {
      val i = imported; val h = i.history
      i.stop(); i.start()
      // Eligible work for the sweep: a later revision of the installed session is published through the second handle and replaces the
      // installed head, so that the pieces of the first revision are left for the collector.
      val two = i.root
      val info = two.reads.session("a", h.ids.installed)
      val next = head("tourmaline notes", List("tourmaline beacon"), "x", "2026-03-10T00:00:00Z", info.source.producerSessionId).copy(source = info.source, expectedRevision = info.revision)
      two.sessions.ingest("a", next)
      val claim = two.sessions.claim(Set(i.config.profile), ClaimScope.Owner("a"), 300).getOrElse(throw new AssertionError("no claim for the later revision"))
      same(claim.sessionId, h.ids.installed)
      assert(two.sessions.publishProblems(claim, PiecesPreparationContract.rows(claim, 2, at(0.7))), "the later revision did not install")
      def sessionsOf(word: String): Set[UUID] = two.search.search("a", lexicalQuery(word), None).hits.map(_.session.id).toSet
      same((sessionsOf("tourmaline"), sessionsOf("quartz")), (Set(h.ids.installed), Set.empty[UUID]))
      val before = answers(h.probes, i.doors)
      i.root.maintenance.collectIndex.unsafeRunSync()
      same(answers(h.probes, i.doors), before)
      i.root.maintenance.collectIndex.unsafeRunSync()
      same(answers(h.probes, i.doors), before)
      same((sessionsOf("tourmaline"), sessionsOf("quartz")), (Set(h.ids.installed), Set.empty[UUID]))
      assert(h.off("session purged").isLeft, "the source serves the purged session")
      same(coded(i.doors.reads.session("a", h.ids.gone)), h.off("session purged"))
      same(coded(found(i.doors, "a", lexicalQuery("purged"), None)), h.off("lexical purged as a"))
    }
  }

  /** A fixture authority: it proves nothing about a deployment. */
  private final class Authority(val covers: MongoCollectionControl.Target) extends MongoCollectionControl.Offline {
    val acquired = new java.util.concurrent.atomic.AtomicInteger
    val released = new java.util.concurrent.atomic.AtomicInteger
    def exclusive(wanted: MongoCollectionControl.Target): Resource[IO, MongoCollectionControl.Stopped] =
      Resource.make(IO { acquired.incrementAndGet(); () })(_ => IO { released.incrementAndGet(); () }).map { _ =>
        new MongoCollectionControl.Stopped {
          def target: MongoCollectionControl.Target = covers
          def proof: IO[Unit] = IO.unit
        }
      }
  }

  test("collect-store is unavailable on the launch without authority, and a pass under an explicit fixture authority is bounded and reported") {
    timed("collection") {
      val i = imported
      i.start()
      val before = answers(i.history.probes, i.doors)
      i.stop()
      val unaugmented = try { i.command(Command(MongoCollectionControl.CommandName, Nil), _ => ()); None } catch { case e: Throwable => reasonOf(e) }
      same(unaugmented, Some(MongoCollectionControl.Reason.Unavailable))
      val file = DarkStoreProcess.read(i.path)
      val selected = file.nativeStore.getOrElse(throw new AssertionError("the file selects no native store"))
      val configured = file.resolved(ponygirls.retrieval.EmbeddingManifest(EmbeddingSpaceDescriptor.from(i.config.embedding), None)).copy(nativeStore = file.nativeStore)
      val authority = new Authority(MongoCollectionControl.Target.of(MongoSearchReady.Settings(i.mongo.endpoint, configured, ServerSuite.Limits, Limits.production, MongoSearchReady.Placement.Native)))
      val observed = run(MongoSelectedStore.launchCollecting(selected, authority).waited.use(identity))
      val told = ListBuffer.empty[String]
      val verdict = run(observed.resolve(EmbeddingResolution.declared(configured, observed.saved)).strict(configured, Command(MongoCollectionControl.CommandName, Nil),
        line => { told += line; () }).use(identity))
      println(s"  collection under the fixture authority: $verdict, ${told.size} lines; authority taken ${authority.acquired.get} and given back ${authority.released.get}")
      assert(verdict && told.nonEmpty)
      assert(authority.acquired.get > 0 && authority.acquired.get == authority.released.get)
      assert(told.forall(line => !line.contains(i.mongo.endpoint.uri) && !line.contains(Product.databasePassword)), "a line names a location or a secret")
      i.start()
      same(answers(i.history.probes, i.doors), before)
    }
  }

  // ---- the imported rows beside the native writer's ---------------------------------------------------------------------------------

  private def b64(text: String): String = java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(text.getBytes(java.nio.charset.StandardCharsets.UTF_8))
  /** The retrieval documents of one session in the pieces namespace: its life, its retrieval point and its stage, identity and description rows. */
  private def docsOf(db: TestDatabase, session: UUID): Vector[BsonDocument] = {
    val ns = b64(SessionProjection.piecesNamespace); val id = b64(session.toString)
    val hex = java.util.HexFormat.of().formatHex(session.toString.getBytes(java.nio.charset.StandardCharsets.UTF_8))
    val prefixes = Vector(s"h/$ns/$hex", s"l/$ns/$id", s"s/$ns/$id/", s"i/$ns/$id/", s"d/$ns/$id/")
    db.rows(Staged).filter(d => prefixes.exists(prefix => d.getString("_id").getValue.startsWith(prefix)))
  }
  private val UuidText = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
  private val EpochOf = "/([0-9]{19})".r

  /** The pieces-namespace rows of one session on one side, the attempt and the generation document, with the identities that the history
    * itself names (the session, its candidate generation, its earlier generations, its job and run) mapped to their roles. */
  private final case class Side(raw: Map[String, Map[String, String]], epoch: Long, labels: Vector[(String, String)])
  private def bsonFields(value: org.bson.BsonValue, path: String = ""): Map[String, String] = value match {
    case d: BsonDocument => d.asScala.toMap.flatMap { (k, v) => bsonFields(v, if (path.isEmpty) k else s"$path.$k") }
    case s: org.bson.BsonString => Map(path -> s.getValue)
    case other => Map(path -> other.toString)
  }
  private def side(db: TestDatabase, session: UUID, candidate: UUID): Side = {
    val generations = db.rows(GenerationDocs.collection.name).filter(d => d.containsKey("source") && d.get("source").isString && d.getString("source").getValue == session.toString)
    def revision(d: BsonDocument): Int = d.getNumber("revision").intValue
    val own = generations.find(_.getString("_id").getValue == candidate.toString).getOrElse(throw new AssertionError(s"no generation $candidate"))
    val earlier = generations.filter(revision(_) < revision(own)).sortBy(revision)
    def text(name: String): Vector[String] = Option(own.get(name)).filter(_.isString).map(_.asString.getValue).toVector
    val labels = Vector(session.toString -> "<session>", candidate.toString -> "<candidate>") ++
      earlier.zipWithIndex.map((d, n) => d.getString("_id").getValue -> s"<earlier ${n + 1}>") ++ text("job").map(_ -> "<job>") ++ text("run").map(_ -> "<run>")
    def strip(d: BsonDocument): BsonDocument = { val rest = d.clone(); rest.remove("_id"); rest }
    def keyOf(id: String): String = { val parts = id.split("/"); parts.head + "/" + parts.drop(3).map(p => if (p.matches("[0-9]{19}")) p else "*").mkString("/") }
    val rows = docsOf(db, session).groupBy(d => keyOf(d.getString("_id").getValue)).toVector.flatMap { (key, docs) =>
      docs.sortBy(_.getString("_id").getValue).zipWithIndex.map((d, n) => s"$key#$n" -> bsonFields(strip(d)))
    }
    val life = docsOf(db, session).filter(_.getString("_id").getValue.startsWith("l/")).map(_.getNumber("epoch").longValue)
    same(life.size, 1)
    Side((rows :+ ("attempt#0" -> bsonFields(strip(attemptOf(db, session)))) :+ ("generation#0" -> bsonFields(strip(own)))).toMap, life.head, labels)
  }
  private def olderLife(side: Side, role: String): Boolean = EpochOf.findFirstMatchIn(role).exists(_.group(1).toLong < side.epoch)
  /** The side's current rows with every identity named by relation: a mapped id by its role, any other id or digest by the order in which
    * the current rows first name it. The known differences are listed apart (`Known`) and do not take part in the numbering. */
  private def named(side: Side): Map[String, Map[String, String]] = {
    val seen = scala.collection.mutable.LinkedHashMap.empty[String, String]
    def decoded(value: String): String = if (value.contains("/")) value.split("/").map(part =>
      if (part.matches("[A-Za-z0-9_-]{16,}")) scala.util.Try(new String(java.util.Base64.getUrlDecoder.decode(part), java.nio.charset.StandardCharsets.UTF_8)).getOrElse(part) else part).mkString("/") else value
    def canon(path: String, value: String): String = {
      val readable = if (path == "meta") decoded(value) else if (value.matches("[A-Za-z0-9_-]{20,}") && !value.matches("[0-9a-f]+"))
        scala.util.Try(new String(java.util.Base64.getUrlDecoder.decode(value), java.nio.charset.StandardCharsets.UTF_8)).toOption.filter(_.matches("[ -~]+")).getOrElse(value) else value
      val mapped = side.labels.foldLeft(readable)((text, entry) => text.replace(entry._1, entry._2))
      val tokens = s"$UuidText|[0-9a-f]{32,}".r
      if (Known.exists(_(path))) tokens.replaceAllIn(mapped, "<id>")
      else tokens.replaceAllIn(mapped, m => java.util.regex.Matcher.quoteReplacement(seen.getOrElseUpdate(m.matched, s"<id ${seen.size + 1}>")))
    }
    side.raw.toVector.filterNot((role, _) => olderLife(side, role)).sortBy(_._1).map((role, fs) => role -> fs.toVector.sortBy(_._1).map((path, v) => path -> canon(path, v)).toMap).toMap
  }
  /** The paths of the four known differences (and the stage's restoration authority) on the rows that carry them. */
  private val Known: List[String => Boolean] = List(_ == "binding.origin.staged", _ == "binding.pointer", _.startsWith("receipt.detached."), _.startsWith("identity.held."),
    p => p == "attempt.authority.build" || p == "attempt.authority.claim" || p == "attempt.checkpoint")
  private def diffs(label: String, imported: Side, native: Side): Vector[(String, String, Option[String], Option[String])] = {
    val (left, right) = (named(imported), named(native))
    // The rows that only one side holds, by role: a current-life role missing on either side, or another count of a role, is a difference.
    (left.keySet ++ right.keySet).toVector.sorted.flatMap { role =>
      (left.get(role), right.get(role)) match {
        case (Some(a), Some(b)) => (a.keySet ++ b.keySet).toVector.sorted.collect { case path if a.get(path) != b.get(path) => (role, path, a.get(path), b.get(path)) }
        case (a, b) => Vector((role, "(row)", a.map(_ => "present"), b.map(_ => "present")))
      }
    }
  }
  /** What a difference is, by exact role and path: one of the four known ones, the form that follows the source's text space (DONE-m14b;
    * the native fixture's space is the piece form), or nothing. */
  private def explained(role: String, path: String, imported: Option[String], native: Option[String]): Option[String] = {
    val kind = role.takeWhile(_ != '#')
    def heldFamily = kind.startsWith("h/") || kind.startsWith("i/") || kind.startsWith("s/")
    if (kind == "attempt" && path == "binding.origin.staged") Option.when(imported.contains("<candidate>") && native.exists(_ != "<candidate>"))("origin.staged")
    else if (kind == "attempt" && path == "binding.pointer") Option.when(imported.contains("BsonNull") && native.exists(_.startsWith("<earlier")))("pointer")
    else if (kind == "attempt" && path == "receipt.detached.pin.id") Option.when(imported.contains("") && native.exists(_.nonEmpty))("detached pin id")
    else if (heldFamily && path.startsWith("identity.held.")) Option.when(imported.nonEmpty && native.isEmpty)("identity.held")
    else if (kind.startsWith("s/") && Set("attempt.authority.build", "attempt.authority.claim", "attempt.checkpoint")(path)) Option.when(imported.nonEmpty)("restoration authority")
    else if ((path == "binding.indexed.form" || path == "identity.mode.form") && imported.contains("Float16") && native.contains("Float32")) Some("form")
    else if (kind == "generation" && path == "pieceForm" && imported.contains("Float16") && native.isEmpty) Some("mark")
    else None
  }
  private def attemptOf(db: TestDatabase, id: UUID): BsonDocument = {
    val found = db.rows(Journal).filter(d => MongoPiecesJournalDocs.attempt(d).key.session == id)
    assert(found.nonEmpty, s"no attempt of $id")
    found.maxBy(_.getDocument("binding").getInt32("revision").getValue)
  }

  test("the imported rows of a kept session installed again and of one omitted after a detach are compared with the native writer's by identity relation, role and path") {
    timed("seed comparison") {
      val i = imported; val h = i.history; val owner = PiecesPreparationContract.Owner
      i.stop()
      val found = ListBuffer.empty[(String, String, Option[String], Option[String])]
      val lines = ListBuffer.empty[String]
      MongoFixture { fixture =>
        val native = new MongoPiecesFixture.Case(fixture, i.config, IndexProfileCatalog.current(i.config))
        def nativeSteps(vector: List[Double]): (Boolean, IngestRequest) => UUID = (installs, request) => {
          val id = native.archive.ingest(owner, request).sessionId
          val claim = native.archive.claim(Set(i.config.profile), ClaimScope.Owner(owner), 300).getOrElse(throw new AssertionError("no claim on the native store"))
          val rows = PiecesPreparationContract.rows(claim, 2, vector)
          assert(if (installs) native.archive.publishProblems(claim, rows) else native.limitCount(0)(native.archive.publishProblems(claim, rows)), "the native publication did not complete")
          id
        }
        val nativeAgain = keptLife(List(true, false, true))(nativeSteps(List(1.0, 0.2, 0.0)))
        val nativeLater = keptLife(List(true, false, true, false))(nativeSteps(List(0.3, 0.9, 0.0)))
        Vector("again" -> ((h.ids.again, nativeAgain)), "later" -> ((h.ids.later, nativeLater))).foreach { (label, ids) =>
          val (mine, made) = ids
          val left = side(i.mongo, mine, h.generation(mine))
          val right = side(fixture.db, made, native.archive.session(owner, made).view.generationId.get)
          same(left.epoch, right.epoch, s"the live epoch of $label")
          // Older lives: only the native writer keeps their rows, and only of the three retrieval families; the import holds none.
          val olderLeft = left.raw.keys.filter(olderLife(left, _)).toVector
          val olderRight = right.raw.keys.filter(olderLife(right, _)).toVector
          same(olderLeft, Vector.empty[String], s"older-life rows of the import of $label")
          assert(olderRight.forall(role => Set("d/", "i/", "s/").exists(role.startsWith)), s"older-life roles of the native $label: $olderRight")
          println(s"  seed $label: current roles ${named(left).keys.toVector.sorted.mkString(",")}; native older-life roles ${olderRight.sorted.mkString(",")}")
          same(named(left).keySet, named(right).keySet, s"current roles and row counts of $label")
          // The identities by relation, on the import's own rows.
          val raw = left.raw
          val candidate = h.generation(mine).toString
          def field(role: String, path: String): String = raw(role)(path)
          if (label == "again") {
            val digest = field("h/#0", "identity.digest")
            same(field("h/#0", "head.pin.version"), s"$candidate.$digest", "the head's pin is its candidate and digest")
            same(field("attempt#0", "receipt.pin.version"), s"$candidate.$digest", "the receipt's pin")
            same(field("attempt#0", "binding.indexed.digest"), digest, "the attempt's digest")
            same(field("h/#0", "identity.held.pin.version"), field("h/#0", "head.pin.version"), "the held identity's pin")
            same(field("h/#0", "identity.held.digest"), digest, "the held identity's digest")
            same(field("h/#0", "identity.held.source"), mine.toString, "the held identity's source")
            same(field("h/#0", "identity.held.incarnation.epoch"), s"BsonInt64{value=${left.epoch}}", "the held identity's life")
          }
          same(field("attempt#0", "binding.origin.staged"), candidate, "origin.staged is the attempt's own candidate")
          val these = diffs(label, left, right)
          these.foreach { (role, path, a, b) => lines += s"$label ${explained(role, path, a, b).getOrElse("UNEXPLAINED")}: $role $path imported ${a.getOrElse("(absent)")} | native ${b.getOrElse("(absent)")}" }
          found ++= these.map((role, path, a, b) => (label + " " + explained(role, path, a, b).getOrElse("UNEXPLAINED"), role + " " + path, a, b))
        }
      }
      val (leaves, rest) = lines.partition(_.contains("identity.held:"))
      rest.foreach(line => println("  seed " + line))
      println(s"  seed: ${leaves.size} leaf differences under identity.held, each present on the import and absent on the native row")
      val unexplained = found.filter(_._1.endsWith("UNEXPLAINED"))
      assert(unexplained.isEmpty, unexplained.mkString("\n"))
      val kinds = found.map(_._1).toSet
      Vector("again origin.staged", "later origin.staged", "again pointer", "later detached pin id", "again identity.held", "again restoration authority").foreach(k => assert(kinds(k), s"the known difference $k was not found: $kinds"))
      i.start()
    }
  }

  // ---- what reads the four fields: each is changed in the store's own form, read back, and the doors are asked again ------------------

  private type Observed = Either[String, (Map[String, Either[String, Any]], List[Either[String, Boolean]], Map[String, Either[String, Any]])]
  private def observe(i: Imported[History]): Observed = try {
    i.start()
    val served = answers(i.history.probes, i.doors)
    val verdicts = List(Ordinary, Pieces, Held, Fill).map(c => walk(i, c)._1)
    i.start()
    i.root.maintenance.collectIndex.unsafeRunSync()
    Right((served, verdicts, answers(i.history.probes, i.doors)))
  } catch {
    case e: DomainError => i.stop(); Left(e.code)
    case e: Exception => i.stop(); Left("exception " + e.getClass.getName)
  }
  /** The settled answers: the first observation's walks and sweep change the store once, the second is what a later observation is compared with. */
  private lazy val base: Observed = { observe(imported); observe(imported) }
  private def write(collection: String, document: BsonDocument): Unit = imported.mongo.store(ServerSuite.Limits).write(unit => { unit.in(collection).put(document); () })
  /** Changes one stored row, reads it back, asks the doors again and restores the row. */
  private def planted(collection: String, row: BsonDocument)(change: BsonDocument => Unit)(read: BsonDocument => Any, again: () => BsonDocument): (Observed, Any, Any) = {
    val before = read(row)
    val changed = row.clone()
    change(changed)
    write(collection, changed)
    try {
      val after = read(again())
      assert(before != after, "the plant was not read back as a change")
      (observe(imported), before, after)
    } finally { imported.stop(); write(collection, row) }
  }
  private def sentence(name: String, base: Observed, got: Observed): Unit = {
    val verdict = if (base == got) "unchanged: no product path read it in these doors" else "CHANGED: a door read it"
    println(s"  FIELD $name -> $verdict")
  }

  test("a field that the doors do read changes their answer when it is changed: the control that makes the four findings below mean something") {
    timed("control field") {
      val i = imported; val id = i.history.ids.later
      val untouched = base
      val (got, before, after) = planted(Journal, attemptOf(i.mongo, id)) { d => d.getDocument("receipt").getDocument("remaining").append("epoch", org.bson.BsonInt64(5L)); () }(
        d => d.getDocument("receipt").getDocument("remaining").getNumber("epoch").longValue, () => attemptOf(i.mongo, id))
      println(s"  control: the omission's remaining epoch $before -> $after")
      assert(untouched != got, "the doors answered alike with a changed life receipt: the control does not discriminate")
    }
  }
  test("origin.staged of a claimed attempt: no product path reads it, or a door answers differently") {
    timed("origin.staged") {
      val i = imported; val id = i.history.ids.again
      val (got, before, after) = planted(Journal, attemptOf(i.mongo, id)) { d => d.getDocument("binding").getDocument("origin").append("staged", org.bson.BsonString("planted")); () }(
        d => d.getDocument("binding").getDocument("origin").get("staged"), () => attemptOf(i.mongo, id))
      println(s"  origin.staged: $before -> $after")
      sentence("origin.staged", base, got); assertEquals(got, base)
    }
  }
  test("the installation attempt's pointer: no product path reads it, or a door answers differently") {
    timed("pointer") {
      val i = imported; val id = i.history.ids.again
      val (got, before, after) = planted(Journal, attemptOf(i.mongo, id)) { d => d.getDocument("binding").append("pointer", org.bson.BsonString(UUID.randomUUID().toString)); () }(
        d => d.getDocument("binding").get("pointer").getBsonType.toString, () => attemptOf(i.mongo, id))
      println(s"  binding.pointer: $before -> $after")
      sentence("binding.pointer", base, got); assertEquals(got, base)
      val (own, _, _) = planted(Journal, attemptOf(i.mongo, id)) { d => d.getDocument("binding").append("pointer", org.bson.BsonString(i.history.generation(id).toString)); () }(
        d => d.getDocument("binding").get("pointer").getBsonType.toString, () => attemptOf(i.mongo, id))
      println(s"  binding.pointer set to the attempt's own candidate: ${if (own == base) "unchanged" else "CHANGED"}")
      assert(own != base, "a pointer that names the attempt's own candidate changed no answer: the control does not discriminate")
    }
  }
  // NOT REACHED: HeldOmissionReconcile.settled compares the whole detached pin, but only for an omission whose binding carries an index (reason Piece);
  // this history's only omissions are of reason Count, whose indexed binding is empty, so this plant cannot reach that reader.
  test("the detached pin's id of a Count omission: unchanged (the reader of Piece omissions is not reached by this history)") {
    timed("detached pin") {
      val i = imported; val id = i.history.ids.later
      def pin(d: BsonDocument): BsonDocument = d.getDocument("receipt").getDocument("detached").getDocument("pin")
      val (got, before, after) = planted(Journal, attemptOf(i.mongo, id)) { d => pin(d).append("id", org.bson.BsonString("planted")); () }(d => pin(d).get("id"), () => attemptOf(i.mongo, id))
      println(s"  receipt.detached.pin.id: $before -> $after")
      sentence("receipt.detached.pin.id", base, got); assertEquals(got, base)
    }
  }
  test("the restore's held identity on head and stage rows: no product path reads it, or a door answers differently") {
    timed("identity.held") {
      val i = imported
      val rows = Vector(i.history.ids.installed, i.history.ids.again, i.history.ids.later, i.history.ids.held).flatMap(id => docsOf(i.mongo, id))
        .filter(d => d.containsKey("identity") && d.get("identity").isDocument && d.getDocument("identity").containsKey("held"))
      println(s"  rows of the kept and installed sessions whose identity carries held: ${rows.size}; by family ${rows.groupBy(_.getString("_id").getValue.takeWhile(_ != '/')).view.mapValues(_.size).toMap}")
      if (rows.nonEmpty) {
        // Every such row is made as the native writer makes it, without the held identity, and read back before the doors are asked.
        def carrying(): Int = Vector(i.history.ids.installed, i.history.ids.again, i.history.ids.later, i.history.ids.held).flatMap(id => docsOf(i.mongo, id))
          .count(d => d.containsKey("identity") && d.get("identity").isDocument && d.getDocument("identity").containsKey("held"))
        rows.foreach { row => val changed = row.clone(); changed.getDocument("identity").remove("held"); write(Staged, changed) }
        try {
          same(carrying(), 0)
          val got = observe(imported)
          println(s"  identity.held removed from ${rows.size} rows")
          sentence("identity.held", base, got); assertEquals(got, base)
        } finally { imported.stop(); rows.foreach(write(Staged, _)); same(carrying(), rows.size) }
      } else println("  FIELD identity.held -> no imported row of these sessions carries it")
    }
  }
}
