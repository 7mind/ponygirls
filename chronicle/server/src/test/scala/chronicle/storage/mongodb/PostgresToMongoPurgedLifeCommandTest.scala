package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.api.{SearchFilter, SearchMode, SearchQuery, SearchResult}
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
import ponygirls.mongodb.{Doc, MongoInventory, MongoLimits, ServerSuite, TestDatabase}
import ponygirls.retrieval.{Incarnation, RetrievalUnit}
import ponygirls.retrieval.mongodb.{MongoManifestImportEvidence as Evidence, MongoRetrieval}
import ponygirls.retrieval.mongodb.MongoManifestReverse.{ByteBudget, PageRequest, RowLimit}
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** A session purged beside a kept one, through the operator command from a real owned PostgreSQL to a real owned
  * MongoDB (`TransferCommand.execute` with a test release that registers MongoDB's opener). The purged session was
  * published before its owner purged it, so that its pieces life is advanced as well as its heads life. Every positive
  * claim is read back through the target's product reads on handles opened after the command ended. */
final class PostgresToMongoPurgedLifeCommandTest extends ServerSuite {
  // Five cases; the slowest, the kept sessions read through MongoDB's shared search door, completed in 80.8 s at a host
  // load of about 40 and in 71.1 s on 14 December 2026 (purged beside kept 70.8 s; the three readback plants 43 to 48 s).
  // Three times the largest, rounded up to 15 s (Q626). Set by the coordinator.
  // Since 15 December the class also holds the kept sessions' advanced lives: that case completed in 112.2 s,
  // 114.3 s and 123.4 s (host load 20, 18 and 35); the limit follows it.
  override val munitTimeout = 375.seconds

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def same(obtained: Any, expected: Any, clue: => Any = ""): Unit = assertEquals[Any, Any](obtained, expected, clue)
  private def loadavg: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = loadavg; val started = System.nanoTime()
    try body finally println(f"command PostgreSQL+MongoDB case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $loadavg")
  }

  /** What the command's preflight saw: the frozen search-index expectations, and the root the source sealed. */
  private final class Observed {
    @volatile var expectations: Vector[Record.IndexExpectation] = Vector.empty
    @volatile var sealedRoot: Option[Digest] = None
    /** Run by the importer's fill when the last unit has been committed and the target stands at Ready, before the readback. */
    @volatile var atReady: () => Unit = () => ()
    /** The importer that holds the reservation, and the manifest the source sealed: the readback a case asks of it at Ready. */
    @volatile var importer: Option[StoreImport] = None
    @volatile var manifest: Option[SealedManifest] = None
  }

  /** The very importer that the opener observed, delegating every method; the frozen expectations are read before the preflight. */
  private final class Tap(base: StoreImport, observed: Observed) extends StoreImport {
    private def frozen(source: ExportView): IO[Vector[Record]] = {
      def loop(after: Option[Cursor], found: Vector[Record]): IO[Vector[Record]] = source.page(Kind.IndexExpectation, after).flatMap { page =>
        val all = found ++ page.records
        page.next.fold(IO.pure(all))(next => IO.defer(loop(Some(next), all)))
      }
      loop(None, Vector.empty)
    }
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] =
      observed.manifest = Some(manifest)
      frozen(source).flatMap { rows =>
        IO { observed.sealedRoot = Some(manifest.root); observed.expectations = rows.collect { case e: Record.IndexExpectation => e } }
      } *> base.preflight(reservation, manifest, source)
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission)
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = base.commit(unit)
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] =
      observed.importer = Some(base)
      base.fill(reservation, progress, bounds).flatTap(entry => IO(if (entry.next.phase == Phase.Ready) observed.atReady()))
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
    def range: Option[String] = token("range")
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

    /** The production check of the scratch path from the filesystem root, where this fixture's ancestry passes it; where
      * it does not (an ancestor of the worktree that others can write), the private directory of this case is the pinned
      * ancestor and the check descends from it. */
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

    def inventory: MongoInventory.Database = MongoInventory.read(mongo.endpoint, MongoLimits.production)
    def start(ordinary: MongoStorage): Unit = ordinary.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    /** MongoDB's ordinary search door over the target, as the product opens it: the shared door over a storage that the joined
      * startup started after the bare start. Closed when `use` ends. */
    def mongoSearch[A](use: SearchIndex => A): A = Using.Manager { manager =>
      val startup = manager(MongoSearchStartup.open(mongo.endpoint, config, ServerSuite.Limits))
      val saved = startup.saved()
      val _ = startup.start(saved.resolve(EmbeddingResolution.declared(config, saved.adoption)), _ => ())
      use(startup.storage.manifestSearch(ManifestSearchAdapter.contractDeadline, ManifestSearchAdapter.clock))
    }.get
    def storage(): MongoStorage = new MongoStorage(mongo.store(ServerSuite.Limits), config, IndexProfileCatalog.current(config), Limits.production, UnitSeam.none)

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
        val parent = Files.createDirectories(TransferCommandTestInputs.path.resolve("lv2").resolve("scratch"))
        val dir = Files.createTempDirectory(parent, "purged-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        try use(new World(mongo, config, db, dir))
        finally {
          Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
        }
      }
    }

  private def namespace(name: String): MongoRetrieval =
    new MongoRetrieval(name, None, SearchPolicy.candidatesPerLeg, None, ponygirls.retrieval.mongodb.RetrievalLimits.production, ponygirls.retrieval.RetrievalLayout.Manifest)
  private def lives(w: World, name: String): Map[UUID, Incarnation] =
    w.mongo.store(ServerSuite.Limits).read(Evidence.reader.lives(_, namespace(name), None, PageRequest(RowLimit(16), ByteBudget(2L * 1024 * 1024))))
      .map(l => UUID.fromString(l.source) -> l.incarnation).toMap
  private def code(read: => Any): Option[String] = try { read; None } catch { case e: DomainError => Some(e.code) }

  private def published(config: Config): Config = config.copy(indexingPolicy = config.indexingPolicy.copy(defaultEnabled = true))

  database.test("a session published and then purged, beside a kept one, moves through the command to Complete with its dead lives") { mongo =>
    timed("purged beside kept") { inWorld(mongo, published) { w =>
      val owner = PiecesPreparationContract.Owner
      val pg = new PostgresArchive(w.db, w.config)
      // The session that is published (its pieces life is opened and installed), then purged by its owner.
      val gone = pg.ingest(owner, PiecesPreparationContract.request(3, None, 0))
      val claim = pg.claim(Set(w.config.profile), ClaimScope.Owner(owner), Worker.Leases.production.lease.toSeconds.toInt).get
      assert(pg.publishProblems(claim, PiecesPreparationContract.rows(claim, 2, List(-0.0, -0.5, 0.875))))
      val keep = pg.ingest(owner, Product.snapshot())
      assert(new PostgresOwnerMutations(new PostgresAccountUnits(w.db)).mutate(owner)(_.purge(gone.sessionId)))
      new PostgresMaintenance(w.db.maintenance, logstage.IzLogger()).deletePurged.unsafeRunSync()
      val info = pg.session(owner, keep.sessionId)
      val sourceCode = code(pg.session(owner, gone.sessionId))

      val done = w.invoke("run")
      // What PostgreSQL froze, before the target's preflight: the purged session's dead life in each namespace.
      val frozen = w.observed.expectations.filter(_.session == gone.sessionId).map(e => e.namespace -> (e.incarnation, e.live, e.policy)).toMap
      same(frozen, Map(SessionProjection.headsNamespace -> (1L, false, Manifest.IndexPolicy.Absent),
        SessionProjection.piecesNamespace -> (1L, false, Manifest.IndexPolicy.Absent)))
      same(done.code, 0, done.text)
      same(done.out.size, 1)
      same(phasesOf(done), Steps)
      val (r, _) = w.decision()
      assert(done.out.head.contains(r.reservation.root.hex))
      same(w.observed.sealedRoot, Some(r.reservation.root))
      // The target's own scan, through a freshly opened importer, reproduces the root that the source sealed.
      val scanned = w.native(Some(r.reservation.frozen))(_.exporting(Bounds.Production)(ExportView.scan(_, Bounds.Production)))
      same(scanned.root, r.reservation.root)
      // The dead life of the purged session, read from the stored rows, in both namespaces.
      same(lives(w, SessionProjection.headsNamespace).get(gone.sessionId), Some(Incarnation(1L, false)))
      same(lives(w, SessionProjection.piecesNamespace).get(gone.sessionId), Some(Incarnation(1L, false)))
      // The kept session is served by the target as it was by the source; the purged one is not served by either.
      same(w.storage().session(owner, keep.sessionId), info)
      val targetCode = code(w.storage().session(owner, gone.sessionId))
      println(s"  purged session: the target answers $targetCode, the source answered $sourceCode")
      assert(targetCode.nonEmpty && sourceCode.nonEmpty, "the purged session is served")
      w.sanitized(done)
    } }
  }

  /** One hit of a search: the session and the pieces that the answer names, in the order of the answer. */
  private final case class Hit(session: UUID, pieces: List[UUID])
  private val east = List(1.0, 0.0, 0.0)
  private val unfiltered = SearchFilter(None, None, None, None, Nil)
  private def lexicalQuery(word: String): SearchQuery = SearchQuery(word, SearchMode.Lexical, unfiltered, 10, 0)
  private val semanticQuery: SearchQuery = SearchQuery("", SearchMode.Semantic, unfiltered, 10, 0)
  private def hitsOf(result: SearchResult): List[Hit] = result.hits.map(h => Hit(h.session.id, h.chunks.map(_.id)))
  /** What a search door answers the owner to four queries, each in its own list of hits: the lexical query of a word of each of
    * the three sessions' texts and the semantic query toward the first axis. */
  private def answers(index: SearchIndex): Vector[List[Hit]] = Vector("quartz", "amber", "marble").map(word =>
    hitsOf(index.search(PiecesPreparationContract.Owner, lexicalQuery(word), None))) :+
    hitsOf(index.search(PiecesPreparationContract.Owner, semanticQuery, Some(east)))

  /** A session that the owner's worker published with a chosen vector, as the search-index contract's legs publish theirs:
    * the attempt that installs it is the claimed one (origin claimed, the pointer is the parent publication, none here). */
  private def publish(w: World, pg: PostgresArchive, text: String, vector: List[Double]): UUID = {
    val ingested = pg.ingest(PiecesPreparationContract.Owner, ManifestSearchAdapter.namedPieces(Product.snapshot(), List(text)))
    val taken = pg.claim(Set(w.config.profile), ClaimScope.Owner(PiecesPreparationContract.Owner), 300).getOrElse(throw new AssertionError("no claim for the session"))
    same(taken.sessionId, ingested.sessionId)
    assert(pg.publish(taken, ManifestSearchAdapter.chunks(taken, List(ManifestSearchAdapter.Piece(text, Nil, vector)))), "the publication did not install")
    ingested.sessionId
  }
  /** A session published without preparation, as the preparation-only build left one, and then installed by the fill, as the
    * product's own walk does (origin published fill: the attempt names the publication itself as its pointer). */
  private def filled(w: World, pg: PostgresArchive, text: String, vector: List[Double]): UUID = {
    val bare = new PostgresArchive(w.db, w.config) {
      override protected def piecesPreparationLane(lane: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = PiecesFillFixture.noPreparation(lane)
      override protected def installPreparedPieces(work: => Unit): Unit = ()
    }
    val id = publish(w, bare, text, vector)
    same(pg.fillPieces(id, RetrievalUnit.MaxManifestPieces), PiecesFill.Outcome.Installed)
    id
  }

  database.test("kept sessions that the source published, by the worker and by the fill, are found through MongoDB's shared search door as through the source's, the purged one by neither") { mongo =>
    timed("shared door") { inWorld(mongo, published) { w =>
      val owner = PiecesPreparationContract.Owner
      val stored = PostgresAdapter.stored(w.db, w.config)
      assert(stored.isInstanceOf[StoredVector.Text], s"a fresh space is not in the form text: $stored")
      println(s"  the source's embedding space is of the form ${stored.form}")
      val pg = new PostgresArchive(w.db, w.config)
      val worker = publish(w, pg, "quartz lantern", List(1.0, 1.0, 0.0))
      val fill = filled(w, pg, "amber meadow", List(1.0, 2.0, 0.0))
      val gone = publish(w, pg, "marble harbour", List(1.0, 3.0, 0.0))
      val shared = new PostgresManifestSearch(pg, SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline, SearchDoor.Scan.Exact), ManifestSearchAdapter.clock)
      same(answers(shared).last.map(_.session), List(worker, fill, gone))
      assert(new PostgresOwnerMutations(new PostgresAccountUnits(w.db)).mutate(owner)(_.purge(gone)))
      new PostgresMaintenance(w.db.maintenance, logstage.IzLogger()).deletePurged.unsafeRunSync()
      // The source's shared door before the freeze: each kept session by its word and by the vector, the purged one by neither.
      val baseline = answers(shared)
      same(baseline.map(_.map(_.session)), Vector(List(worker), List(fill), List.empty, List(worker, fill)))
      assert(baseline.forall(_.forall(_.pieces.nonEmpty)), "a hit names no piece")

      val done = w.invoke("run")
      same(done.code, 0, done.text)
      w.decision()
      // An ordinary start of the target, then MongoDB's shared search door: the same hits in the same order.
      w.start(w.storage())
      same(w.mongoSearch(answers), baseline)
      w.sanitized(done)
    } }
  }

  /** The import of one published session, whose stored preparation attempt is changed in the store's own stored form when the
    * import stands at Ready, before the readback, and read back through the fixture's own client: the readback refuses it by
    * type, nothing is verified or retired, and the target stands Reserved at Ready. */
  private def planted(name: String, jobless: Boolean, code: Refusal)(change: (BsonDocument, UUID) => Unit)(read: BsonDocument => Any): Unit =
    database.test(name) { mongo =>
      timed(name) { inWorld(mongo, published) { w =>
        val pg = new PostgresArchive(w.db, w.config)
        val keep = if (jobless) filled(w, pg, "quartz lantern", List(1.0, 1.0, 0.0)) else publish(w, pg, "quartz lantern", List(1.0, 1.0, 0.0))
        val journal = MongoPiecesJournalDocs.collection.name
        val seen = new java.util.concurrent.atomic.AtomicReference(Option.empty[(Any, Any)])
        def attempts = mongo.rows(journal).filter(d => MongoPiecesJournalDocs.attempt(d).key.session == keep)
        w.observed.atReady = () => {
          val found = attempts
          same(found.size, 1)
          val before = read(found.head.getDocument("binding"))
          val changed = found.head.clone()
          change(changed.getDocument("binding"), MongoPiecesJournalDocs.attempt(found.head).key.candidate)
          mongo.store(ServerSuite.Limits).write(unit => { unit.in(journal).put(changed); () })
          seen.set(Some(before -> attempts.map(d => read(d.getDocument("binding"))).head))
        }
        val ran = w.invoke("run")
        assert(seen.get.nonEmpty && seen.get.get._1 != seen.get.get._2, s"the plant was not read back as a change: ${seen.get}")
        same(ran.code, 1, ran.text)
        same(ran.refusal, Some(code.toString))
        same((ran.kind, ran.phase), (Some(Kind.IndexInstallation.toString), Some("Readback")))
        val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
        val standing = run(MongoTransfer.open(mongo.endpoint, ServerSuite.Limits, MongoCommandEndpoint.deployment(w.request(Some(frozen))), Bounds.Production)
          .use(_.standing(Some(w.id))))
        assert(standing.isInstanceOf[TargetStanding.Reserved] && standing.asInstanceOf[TargetStanding.Reserved].progress.phase == Phase.Ready, s"the target stands as $standing")
        w.sanitized(ran)
      } }
    }

  private val Planted = "a profile that is not the generation's"
  planted("a stored attempt with another profile than its generation's is refused by the target's readback, which then verifies nothing",
    false, Refusal.ManifestMismatch)((b, _) => { b.append("profile", Doc.text(Planted)); () })(_.getString("profile").getValue)
  // A claimed attempt names its parent publication, none here; one that names its own publication contradicts its origin.
  planted("a stored claimed attempt whose pointer is its own publication is refused by the readback",
    false, Refusal.ManifestMismatch)((b, generation) => { b.append("pointer", Doc.text(generation.toString)); () })(_.get("pointer"))
  // A jobless fill's attempt names its own publication; one without a pointer contradicts its origin.
  planted("a stored attempt of a jobless fill without its publication as pointer is refused by the readback",
    true, Refusal.ManifestMismatch)((b, _) => { b.append("pointer", org.bson.BsonNull.VALUE); () })(_.get("pointer"))

  // ---------------------------------------------------------------------------------------------------------------------
  // Kept sessions whose pieces lives a detach advanced (unit m14b): a publication installed again after a detach (epoch one or
  // more, live) and an omission that follows one. Every history is made by the product's own publications on the owned
  // PostgreSQL: an installing publication, and a publication that a count limit of zero refuses its index (the omission, which
  // detaches the live life). Nothing here sets an epoch.

  private val KeptPieces = SessionProjection.piecesNamespace
  private val KeptStaged = MongoRetrieval.Staged
  private def keptB64(text: String): String = java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(text.getBytes(java.nio.charset.StandardCharsets.UTF_8))

  /** One session by its revisions in turn: `true` is a revision whose publication installs its pieces, `false` one whose
    * publication is refused its index (the omission). The first revision installs. */
  private def keptLife(steps: List[Boolean])(step: (Boolean, chronicle.api.IngestRequest) => UUID): UUID = {
    require(steps.headOption.contains(true), "a session starts with a publication that installs")
    val first = PiecesPreparationContract.request(1, None, 0)
    steps.zipWithIndex.map { (installs, n) =>
      step(installs, if (n == 0) first else PiecesPreparationContract.request(1, Some(first.source), n))
    }.distinct match {
      case List(id) => id
      case other => throw new AssertionError(s"the revisions of one session named $other")
    }
  }
  /** The product's own revision and publication on the PostgreSQL of the world: the worker's claim, publishing `vector` for each piece. */
  private def keptSteps(w: World, vector: List[Double]): (Boolean, chronicle.api.IngestRequest) => UUID = {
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

  /** What the source holds of one session, read by the case from the PostgreSQL itself: its life and retrieval point in the pieces
    * namespace, the attempt of its pointed generation, and that generation. */
  private final case class KeptFact(life: Incarnation, head: Option[ponygirls.retrieval.ManifestHead], attempt: Option[PiecesPreparationJournal.Attempt], generation: UUID)
  private def keptFact(w: World, id: UUID): KeptFact = {
    val generation = new PostgresArchive(w.db, w.config).session(PiecesPreparationContract.Owner, id).view.generationId.get
    w.db.searchUnits.readJoined { (c, _, pieces, _) =>
      KeptFact(pieces.incarnation(id.toString), pieces.manifestHead(id.toString),
        new PostgresPiecesPreparation(c).latest(PiecesPreparationJournal.Key(id, generation)), generation)
    }
  }
  /** An attempt as the wire carries it: a retired pin is its version, the metadata revision of an expected head is not named, and
    * neither is the staged identity of a claimed origin (the source holds a position of its staging, such as `1214/(0,24)`; the
    * importer records the candidate's id: a named gap of the import, which no reader of a retired receipt looks at). */
  private def keptNormal(a: PiecesPreparationJournal.Attempt): PiecesPreparationJournal.Attempt = {
    def pinned(p: ponygirls.retrieval.ManifestPin) = ponygirls.retrieval.ManifestPin(p.version, "")
    val origin = a.binding.origin match {
      case PiecesPreparationJournal.Origin.Claimed(job, run, fence, _) => PiecesPreparationJournal.Origin.Claimed(job, run, fence, "")
      case other => other
    }
    a.copy(binding = a.binding.copy(origin = origin, indexed = a.binding.indexed.map(i => i.copy(
        expected = i.expected.map(h => ponygirls.retrieval.ManifestHead(pinned(h.pin), "")), carryParent = i.carryParent.map(pinned)))),
      description = None, stage = None, receipt = a.receipt.map {
        case PiecesPreparationJournal.Receipt.Installed(p) => PiecesPreparationJournal.Receipt.Installed(pinned(p))
        case PiecesPreparationJournal.Receipt.NotIndexed(d, r) => PiecesPreparationJournal.Receipt.NotIndexed(d.map(x => x.copy(pin = x.pin.map(pinned))), r)
      })
  }
  /** The hits of a reader's two queries as sets: the order of equal or near scores is the door's, and `shared door` above compares it. */
  private def keptAnswers(index: SearchIndex, reader: String): (Set[Hit], Set[Hit]) =
    (hitsOf(index.search(reader, lexicalQuery("finding"), None)).toSet, hitsOf(index.search(reader, semanticQuery, Some(east))).toSet)

  /** The retrieval documents of one session in the pieces namespace of a database: its life, its retrieval point and its stage,
    * identity and description rows. */
  private def keptDocs(db: TestDatabase, session: UUID): Vector[BsonDocument] = {
    val ns = keptB64(KeptPieces)
    val id = keptB64(session.toString)
    val hex = java.util.HexFormat.of().formatHex(session.toString.getBytes(java.nio.charset.StandardCharsets.UTF_8))
    val prefixes = Vector(s"h/$ns/$hex", s"l/$ns/$id", s"s/$ns/$id/", s"i/$ns/$id/", s"d/$ns/$id/")
    db.rows(KeptStaged).filter { d =>
      val key = d.getString("_id").getValue
      prefixes.exists(prefix => key.startsWith(prefix))
    }
  }
  private def keptMask(text: String): String =
    if (text.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) "<uuid>"
    else if (text.matches("[0-9a-f]{32,}")) "<hex>"
    else if (text.matches("[A-Za-z0-9_=-]{24,}")) "<token>"
    else text
  private def keptFields(value: org.bson.BsonValue, path: String = ""): Map[String, String] = value match {
    case d: BsonDocument => d.asScala.toMap.flatMap { (k, v) => keptFields(v, if (path.isEmpty) k else s"$path.$k") }
    case s: org.bson.BsonString => Map(path -> keptMask(s.getValue))
    case other => Map(path -> other.toString)
  }
  /** A stored row by its family and the epoch in its key, without the session and the tokens. */
  private def keptKey(id: String): String = {
    val parts = id.split("/")
    parts.head + "/" + parts.drop(3).map(p => if (p.matches("[0-9]{19}")) p else "*").mkString("/")
  }
  private def keptRoles(docs: Vector[BsonDocument]): Map[String, Map[String, String]] = docs.map { d =>
    val rest = d.clone()
    rest.remove("_id")
    keptKey(d.getString("_id").getValue) -> keptFields(rest)
  }.toMap
  private def keptWhole(role: String, d: Option[BsonDocument]): Map[String, Map[String, String]] = d.fold(Map.empty[String, Map[String, String]]) { doc =>
    val rest = doc.clone()
    rest.remove("_id")
    Map(role -> keptFields(rest))
  }
  /** The fields that one side holds and the other does not, and those whose values differ once ids and digests are masked. */
  private def keptDiff(label: String, imported: Map[String, Map[String, String]], native: Map[String, Map[String, String]]): Vector[String] =
    (imported.keySet ++ native.keySet).toVector.sorted.flatMap { role =>
      (imported.get(role), native.get(role)) match {
        case (Some(a), Some(b)) => (a.keySet ++ b.keySet).toVector.sorted.flatMap { path =>
          (a.get(path), b.get(path)) match {
            case (Some(x), Some(y)) if x == y => Vector.empty[String]
            case (x, y) => Vector(s"$label $role $path: imported ${x.getOrElse("(absent)")} | native ${y.getOrElse("(absent)")}")
          }
        }
        case (a, b) => Vector(s"$label $role: imported ${a.fold("absent")(_ => "present")} | native ${b.fold("absent")(_ => "present")}")
      }
    }

  database.test("kept sessions whose pieces lives a detach advanced (installed again, and omitted after a detach) move through the command to Complete with those lives and are served as the source served them") { mongo =>
    timed("kept advanced lives") { inWorld(mongo, published) { w =>
      val owner = PiecesPreparationContract.Owner
      val pg = new PostgresArchive(w.db, w.config)
      // Each session has a vector of its own; the hits are compared as sets, the door's order of near scores being the door's (the case `shared door` compares it).
      val unrelated = keptLife(List(true))(keptSteps(w, List(0.6, 0.6, 0.0)))
      val again = keptLife(List(true, false, true))(keptSteps(w, List(1.0, 0.2, 0.0)))
      val later = keptLife(List(true, false, true, false))(keptSteps(w, List(0.3, 0.9, 0.0)))
      val retained = keptLife(List(true, false, false))(keptSteps(w, List(0.2, 1.0, 0.0)))
      // What the source holds, read from the PostgreSQL itself before the command: lives, retrieval points and receipts.
      val facts = Map(unrelated -> keptFact(w, unrelated), again -> keptFact(w, again), later -> keptFact(w, later), retained -> keptFact(w, retained))
      def omitted(f: KeptFact) = f.attempt.flatMap(_.receipt).collect {
        case PiecesPreparationJournal.Receipt.NotIndexed(d, r) => (d.map(x => (x.incarnation, x.pin.nonEmpty)), r)
      }
      same(facts(unrelated).life, Incarnation(0L, true))
      same((facts(again).life, facts(again).head.nonEmpty), (Incarnation(1L, true), true))
      same(facts(again).attempt.flatMap(_.receipt).map(_.isInstanceOf[PiecesPreparationJournal.Receipt.Installed]), Some(true))
      same((facts(later).life, facts(later).head), (Incarnation(2L, false), None))
      same(omitted(facts(later)), Some((Some((Incarnation(1L, true), true)), Incarnation(2L, false))))
      same((facts(retained).life, facts(retained).head), (Incarnation(1L, false), None))
      same(omitted(facts(retained)), Some((None, Incarnation(1L, false))))
      // The source's shared door: the two installed sessions by their word and by the vector, the omitted ones by neither.
      val shared = new PostgresManifestSearch(pg, SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline, SearchDoor.Scan.Exact), ManifestSearchAdapter.clock)
      val stranger = w.config.users.find(u => u.id != owner && u.enabled).get.id
      val baseline = (keptAnswers(shared, owner), keptAnswers(shared, stranger))
      val infos = Map(later -> pg.session(owner, later), retained -> pg.session(owner, retained))

      val done = w.invoke("run")
      println(s"  the command: exit ${done.code}, refusal ${done.refusal}, kind ${done.kind}, range ${done.range}, phase ${done.phase}")
      w.sourceNow() match {
        case SourceStanding.Frozen(frozen) => println(s"  the source stands Frozen, the target ${w.targetNow(Some(frozen)).standing}")
        case other => println(s"  the source stands as $other")
      }
      same(done.code, 0, done.text)
      same(phasesOf(done), Steps)
      // What PostgreSQL froze for these sessions, before the target's preflight.
      val frozen = w.observed.expectations.filter(_.namespace == KeptPieces).map(e => e.session -> ((e.incarnation, e.live, e.installation.nonEmpty, e.policy))).toMap
      same(frozen.get(unrelated), Some((0L, true, true, Manifest.IndexPolicy.Install)))
      same(frozen.get(again), Some((1L, true, true, Manifest.IndexPolicy.Install)))
      same(frozen.get(later), Some((2L, false, false, Manifest.IndexPolicy.MetadataOnly(Manifest.Omission.Count))))
      same(frozen.get(retained), Some((1L, false, false, Manifest.IndexPolicy.MetadataOnly(Manifest.Omission.Count))))
      w.decision()
      // Each of the checks below is made and its problem kept, so that one run tells every difference.
      val problems = ListBuffer.empty[String]
      def check(label: String)(body: => Unit): Unit = try body catch { case e: AssertionError => problems += s"$label: ${e.getMessage.take(3000)}" }
      check("the source's answers before the command") {
        same(baseline._1._1.map(_.session), Set(unrelated, again))
        same(baseline._1._2.map(_.session), Set(unrelated, again))
        same(baseline._2, (Set.empty[Hit], Set.empty[Hit]))
      }
      // The lives and the receipts as the target stores them, read through fresh readers after the command.
      check("the lives") {
        same(lives(w, KeptPieces), Map(unrelated -> Incarnation(0L, true), again -> Incarnation(1L, true), later -> Incarnation(2L, false), retained -> Incarnation(1L, false)))
      }
      val journal = MongoPiecesJournalDocs.collection.name
      def attemptsOf(db: TestDatabase, id: UUID, generation: UUID): Vector[PiecesPreparationJournal.Attempt] =
        db.rows(journal).map(MongoPiecesJournalDocs.attempt).filter(_.key == PiecesPreparationJournal.Key(id, generation))
      Vector(later, retained).foreach { id =>
        check(s"the omission of $id") {
          same(attemptsOf(mongo, id, facts(id).generation).map(keptNormal), facts(id).attempt.toVector.map(keptNormal))
        }
      }
      check("the installation attempt") {
        val installed = attemptsOf(mongo, again, facts(again).generation).map(keptNormal)
        same(installed.size, 1)
        println(s"  installation attempt, imported: ${installed.head}\n  installation attempt, source:   ${facts(again).attempt.map(keptNormal).get}")
        same(installed.head.binding.indexed, facts(again).attempt.map(keptNormal).get.binding.indexed)
        same(installed.head.receipt, facts(again).attempt.map(keptNormal).get.receipt)
      }
      // Served as the source served them: the installed sessions found, the denied reader and the omitted content not; the
      // metadata of an omitted session remains.
      check("the search door") {
        w.start(w.storage())
        same(w.mongoSearch(index => (keptAnswers(index, owner), keptAnswers(index, stranger))), baseline)
      }
      check("the metadata of the omitted sessions") {
        infos.foreach((id, info) => same(w.storage().session(owner, id), info))
      }

      // The same histories by the store's own writers on a native MongoDB store: the documents of one session of each shape.
      check("the comparison with a native store") { MongoFixture { fixture =>
        val native = new MongoPiecesFixture.Case(fixture, w.config, IndexProfileCatalog.current(w.config))
        def nativeSteps(vector: List[Double]): (Boolean, chronicle.api.IngestRequest) => UUID = (installs, request) => {
          val id = native.archive.ingest(owner, request).sessionId
          val claim = native.archive.claim(Set(w.config.profile), ClaimScope.Owner(owner), 300).getOrElse(throw new AssertionError("no claim on the native store"))
          val rows = PiecesPreparationContract.rows(claim, 2, vector)
          assert(if (installs) native.archive.publishProblems(claim, rows) else native.limitCount(0)(native.archive.publishProblems(claim, rows)),
            "the native publication did not complete")
          id
        }
        val nativeAgain = keptLife(List(true, false, true))(nativeSteps(List(1.0, 0.2, 0.0)))
        val nativeLater = keptLife(List(true, false, true, false))(nativeSteps(List(0.3, 0.9, 0.0)))
        def roles(db: TestDatabase, id: UUID, generation: UUID): Map[String, Map[String, String]] = keptRoles(keptDocs(db, id)) ++
          keptWhole("attempt", db.rows(journal).filter(d => MongoPiecesJournalDocs.attempt(d).key == PiecesPreparationJournal.Key(id, generation)).lastOption) ++
          keptWhole("generation", db.rows(GenerationDocs.collection.name).find(_.getString("_id").getValue == generation.toString))
        Vector("installed again after a detach" -> ((again, nativeAgain)), "omitted after a detach" -> ((later, nativeLater))).foreach { (label, ids) =>
          val (imported, made) = ids
          val left = roles(mongo, imported, facts(imported).generation)
          val right = roles(fixture.db, made, native.archive.session(owner, made).view.generationId.get)
          println(s"  native comparison, $label: imported documents ${left.keySet.toVector.sorted}, native ${right.keySet.toVector.sorted}")
          keptDiff(label, left, right).foreach(line => println(s"  native comparison $line"))
          assert(left.contains("l/") && right.contains("l/") && left.contains("attempt") && right.contains("attempt"), s"a document of the comparison is missing: $label")
        }
      } }
      w.sanitized(done)
      assert(problems.isEmpty, problems.mkString("\n"))
    } }
  }

  database.test("a contradictory pieces life or receipt of a kept session, planted in the store's own form, is refused by the readback by type with nothing verified or retired; the restored rows verify and complete") { mongo =>
    timed("kept damage") { inWorld(mongo, published) { w =>
      val again = keptLife(List(true, false, true))(keptSteps(w, List(1.0, 1.0, 0.0)))
      val later = keptLife(List(true, false, true, false))(keptSteps(w, List(1.0, 3.0, 0.0)))
      val journal = MongoPiecesJournalDocs.collection.name
      def lifeRow(id: UUID): BsonDocument = {
        val found = mongo.rows(KeptStaged).filter(_.getString("_id").getValue == s"l/${keptB64(KeptPieces)}/${keptB64(id.toString)}")
        same(found.size, 1)
        found.head
      }
      def attemptRow(id: UUID): BsonDocument = {
        val found = mongo.rows(journal).filter(d => MongoPiecesJournalDocs.attempt(d).key.session == id)
        same(found.size, 1)
        found.head
      }
      final case class Outcome(label: String, planted: Any, answer: Either[(String, Option[Kind]), Unit], atReady: Boolean)
      val outcomes = ListBuffer.empty[Outcome]
      // Each plant is made when the import stands at Ready, before its own readback, read back through the fixture's own client,
      // and then asked of the importer that holds the reservation.
      w.observed.atReady = () => scala.concurrent.blocking {
        val importer = w.observed.importer.getOrElse(throw new AssertionError("the command observed no importer"))
        val manifest = w.observed.manifest.getOrElse(throw new AssertionError("the command observed no sealed manifest"))
        val (lifeAgain, lifeLater, attemptAgain, attemptLater) = (lifeRow(again), lifeRow(later), attemptRow(again), attemptRow(later))
        def put(collection: String, row: BsonDocument): Unit = mongo.store(ServerSuite.Limits).write(unit => { unit.in(collection).put(row); () })
        def lifeOf(id: UUID) = lives(w, KeptPieces).get(id)
        def read(label: String, planted: => Any): Unit = {
          val seen = planted
          val answer: Either[(String, Option[Kind]), Unit] =
            try Right(run(importer.exporting(Bounds.Production)(view => ReadbackWitness.scan(manifest, view, Bounds.Production).void)))
            catch {
              case e: TransferFailure => Left((e.code.toString, e.kind))
              case e: Exception => Left((e.getClass.getName, None))
            }
          val standing = run(importer.standing(Some(w.id)))
          outcomes += Outcome(label, seen, answer, standing match {
            case TargetStanding.Reserved(_, progress) => progress.phase == Phase.Ready && w.sourceNow().isInstanceOf[SourceStanding.Frozen]
            case _ => false
          })
        }
        read("clean", ())
        put(KeptStaged, lifeAgain.clone().append("epoch", Doc.long(3L)))
        read("the life of the installed session is another epoch", lifeOf(again))
        put(KeptStaged, lifeAgain)
        put(KeptStaged, lifeLater.clone().append("epoch", Doc.long(3L)))
        read("the dead life of the omitted session is another epoch", lifeOf(later))
        put(KeptStaged, lifeLater)
        val receipt = attemptLater.clone()
        receipt.getDocument("receipt").getDocument("remaining").append("epoch", Doc.long(1L))
        put(journal, receipt)
        read("the receipt of the omission names another life than the stored one", attemptRow(later).getDocument("receipt").getDocument("remaining").getNumber("epoch").longValue)
        put(journal, attemptLater)
        val prepared = attemptAgain.clone()
        prepared.getDocument("binding").getDocument("indexed").getDocument("life").append("epoch", Doc.long(0L))
        put(journal, prepared)
        read("the installed attempt names the life before its detach", attemptRow(again).getDocument("binding").getDocument("indexed").getDocument("life").getNumber("epoch").longValue)
        put(journal, attemptAgain)
        read("restored", (lifeOf(again), lifeOf(later)))
      }
      val done = w.invoke("run")
      same(done.code, 0, done.text)
      w.decision()
      same(outcomes.map(_.label).toList.size, 6)
      same(outcomes.map(_.planted).toList, List((), Some(Incarnation(3L, true)), Some(Incarnation(3L, false)), 1L, 0L, (Some(Incarnation(1L, true)), Some(Incarnation(2L, false)))))
      same(outcomes.map(_.answer.left.map(_._1)).toList, List(Right(()), Left("ManifestMismatch"), Left("ManifestMismatch"), Left("ManifestMismatch"), Left("ManifestMismatch"), Right(())))
      same(outcomes.map(_.answer.left.map(_._2)).toList,
        List(Right(()), Left(Some(Kind.IndexInstallation)), Left(Some(Kind.IndexOmission)), Left(Some(Kind.IndexOmission)), Left(Some(Kind.IndexInstallation)), Right(())))
      assert(outcomes.forall(_.atReady), s"a target did not stand Reserved at Ready with the source Frozen: $outcomes")
      same(lives(w, KeptPieces), Map(again -> Incarnation(1L, true), later -> Incarnation(2L, false)))
      w.sanitized(done)
    } }
  }

  /** The importer that the command opened, decorated: each unit of the fill is timed, its server statements counted and its native cost recorded. */
  private final class KeptMeasuring(base: StoreImport, mongo: TestDatabase, into: ListBuffer[(Double, Long, Long, Long, Long)]) extends StoreImport {
    private def statements: Long = Vector("find", "aggregate", "getMore", "insert", "update", "delete", "findAndModify").map(mongo.ran).sum
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = base.preflight(reservation, manifest, source)
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission)
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = base.commit(unit)
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] = for {
      before <- IO.blocking(statements)
      start <- IO.monotonic
      entry <- base.fill(reservation, progress, bounds)
      end <- IO.monotonic
      after <- IO.blocking(statements)
      _ <- IO(entry.evidence match {
        case CommitEvidence.Mongo(_, cost) => into.synchronized { into += (((end - start).toNanos / 1e6, after - before, cost.documents, cost.indexEntries, cost.bsonBytes)); () }
        case _ => ()
      })
    } yield entry
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] = base.verifyAt(reservation, witness)
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] = base.complete(verified, retirement, root)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  database.test("the joined shape of a kept session at the cap, installed again after four detaches, is imported unit by unit and measured") { mongo =>
    timed("kept cap") { inWorld(mongo, published) { w =>
      val cap = MongoTransferSearchLives.MaxEpoch
      val deep = keptLife(true :: List.fill(cap.toInt)(List(false, true)).flatten)(keptSteps(w, List(1.0, 1.0, 0.0)))
      same(keptFact(w, deep).life, Incarnation(cap, true))
      val units = ListBuffer.empty[(Double, Long, Long, Long, Long)]
      val release = Release(Some(new Opener {
        def open(target: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
          MongoCommandEndpoint.opener.open(target, request).map(native => new Native(native.observed, new KeptMeasuring(new Tap(native.importer, w.observed), mongo, units)))
      }), None)
      val path = w.dir.resolve("config.json")
      Files.writeString(path, w.json.noSpaces)
      val out, err = ListBuffer.empty[String]
      val code = run(TransferCommand.execute(TransferCommandTestInputs.invocation(path.toString, "run", w.id), release, IO(w.stop.get()),
        line => IO { out.synchronized { out += line }; () }, line => IO { err.synchronized { err += line }; () }, w.checkScratch))
      val done = Ran(code.code, out.toList, err.toList)
      same(done.code, 0, done.text)
      w.decision()
      same(lives(w, KeptPieces), Map(deep -> Incarnation(cap, true)))
      val longest = units.maxBy(_._1)
      val widest = units.maxBy(_._3)
      println(f"  kept cap $cap%d: ${units.size}%d units, ${units.map(_._2).sum}%d statements, ${units.map(_._3).sum}%d documents, ${units.map(_._4).sum}%d keys, ${units.map(_._5).sum}%d BSON bytes; " +
        f"longest unit ${longest._1}%.1f ms (${longest._2}%d statements); widest unit ${widest._3}%d documents, ${widest._4}%d keys, ${widest._5}%d BSON bytes in ${widest._1}%.1f ms and ${widest._2}%d statements; load $loadavg")
      assert(units.nonEmpty && units.forall(_._1 < 22500.0), "a unit of the import took longer than half of the unit deadline")
      w.sanitized(done)
    } }
  }

  database.test("a kept life above the cap is refused whole by the preflight with Limit under its expectation's key; the target is pristine") { mongo =>
    timed("kept over the cap") { inWorld(mongo, published) { w =>
      val over = MongoTransferSearchLives.MaxEpoch + 1L
      keptLife(List(true))(keptSteps(w, List(1.0, 2.0, 0.0)))
      val deep = keptLife(true :: List.fill(over.toInt)(List(false, true)).flatten)(keptSteps(w, List(1.0, 1.0, 0.0)))
      same(keptFact(w, deep).life, Incarnation(over, true))
      val done = w.invoke("run")
      same(done.code, 1, done.text)
      same(done.refusal, Some(Refusal.Limit.toString))
      same((done.kind, done.range, done.phase),
        (Some(Kind.IndexExpectation.toString), Some(rangeOf(MongoTransferSearchPiecesRows.expectation(deep)).toString), Some("Preflight")))
      val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
      val standing = w.targetNow(Some(frozen)).standing
      assert(standing.isInstanceOf[TargetStanding.Empty], s"the target stands as $standing")
      println(s"  the target's retrieval rows after the refusal: ${mongo.rows(KeptStaged).size}")
      w.sanitized(done)
    } }
  }
}
