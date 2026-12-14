package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport
import io.circe.Json
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.mongodb.{MongoInventory, MongoLimits, ServerSuite, TestDatabase}
import ponygirls.retrieval.Incarnation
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
  // PROVISIONAL (ruling E, 14 Dec): replaced by the coordinator at the merge from the measured times.
  override val munitTimeout = 5.minutes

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
      frozen(source).flatMap { rows =>
        IO { observed.sealedRoot = Some(manifest.root); observed.expectations = rows.collect { case e: Record.IndexExpectation => e } }
      } *> base.preflight(reservation, manifest, source)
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
}
