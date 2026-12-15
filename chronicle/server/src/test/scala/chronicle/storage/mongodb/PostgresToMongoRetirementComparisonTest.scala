package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.{Fixtures as Product, *}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.api.{CollectorCounters, CollectorPhase, CollectorProgressUpdate}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport
import com.mongodb.client.MongoClients
import com.mongodb.client.model.Filters
import io.circe.Json
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import org.bson.{BsonDocument, BsonInt64}
import ponygirls.mongodb.{Doc, ServerSuite, TestDatabase}
import ponygirls.retrieval.ManifestVectorForm
import ponygirls.runtime.DatabaseWait
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}

/** Can the readback that precedes the retirement of a frozen PostgreSQL source be trusted? One real archive goes through the
  * operator command (`TransferCommand.execute` with a test release that registers MongoDB's opener, Store placement) to a real owned
  * MongoDB. The importer's last committed fill returns Ready and the command is held there, after the copy and before its own readback;
  * ONE promoted native row of the target is then damaged in the store's own stored form (a document of the product's own collection,
  * replaced through the fixture's own driver, which moves no head), read back independently on another connection with an untouched
  * neighbour beside it, and the real unsliced command goes on: it must refuse in its readback phase with a typed code, name
  * the kind and the range of the sealed source's record of the damaged subject, and leave the source Frozen and the target Reserved at
  * Ready. The row is then restored and read back again, and the exact resume (no second freeze, no second reservation) must complete.
  *
  * Twelve cases, at least one for each family of the import (Authority, Registry, Archive, Work, Publication, Search). A damage is either
  * refused by the target's own reads, which cannot read the subject any longer (a raw stride that no longer hashes to the file's
  * digest, a publishing job that is not the one the Job record names, a pointer, a mark), or it is a valid alternate record that
  * the target reads and only the comparison with the sealed manifest can tell (a group, an owner's target, a collector, a passage, an
  * ingest receipt); each case says which it saw. The location of a damage is never taken from the comparator it tests: it is the key
  * of a record that the frozen source sealed. The target's pages are also read independently of the comparator, record by record
  * against what the source sealed, to show that the plant changed that subject and no other and that the restored row reads clean.
  * Three cases (a profile's descriptor and policy, a message piece) pin a NAMED PROPERTY: the readback refuses, with every safety
  * assertion, but a reader refuses beside the comparison and the refusal names another place than the damaged row's own kind. */
final class PostgresToMongoRetirementComparisonTest extends ServerSuite {
  // Measured on 15 Dec 2026, largest completed case time of four runs: 129.2 s, 118.1 s, 110.8 s and 109.7 s (host load
  // 25 to 50). The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 390.seconds

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def same(obtained: Any, expected: Any, clue: => Any = ""): Unit = assertEquals[Any, Any](obtained, expected, clue)
  private def loadavg: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = loadavg; val started = System.nanoTime()
    try body finally println(f"retirement comparison case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $loadavg")
  }
  private def lap[A](what: String)(body: => A): A = {
    val started = System.nanoTime()
    try body finally println(f"  $what took ${(System.nanoTime() - started) / 1e9}%.1f s (load $loadavg)")
  }

  // ---- what the command's seam hands over -------------------------------------------------------------------------------------

  private def drain(view: ExportView, kind: Kind): IO[Vector[Record]] = {
    def loop(after: Option[Cursor], found: Vector[Record]): IO[Vector[Record]] = view.page(kind, after).flatMap { page =>
      val all = found ++ page.records
      page.next.fold(IO.pure(all))(next => IO.defer(loop(Some(next), all)))
    }
    loop(None, Vector.empty)
  }
  private def nonEmpty(manifest: SealedManifest): Vector[Kind] = manifest.kinds.filter(_.count > 0).map(_.kind)

  /** What the command's preflight handed to the importer: the sealed manifest and every record of it that the frozen source holds (read
    * from the very source view of the command, before anything is copied), and where a case acts: when the import stands at Ready, before
    * the readback, with the very importer that holds the reservation. */
  private final class Observed {
    @volatile var manifest: Option[SealedManifest] = None
    @volatile var sources: Map[Kind, Vector[Record]] = Map.empty
    @volatile var atReady: StoreImport => Unit = _ => ()
  }

  /** The very importer that the opener observed, delegating every method. */
  private final class Tap(base: StoreImport, observed: Observed) extends StoreImport {
    private def frozenRecords(manifest: SealedManifest, source: ExportView): IO[Map[Kind, Vector[Record]]] =
      nonEmpty(manifest).traverse(kind => drain(source, kind).map(kind -> _)).map(_.toMap)
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] =
      frozenRecords(manifest, source).flatMap(found => IO { observed.manifest = Some(manifest); observed.sources = found }) *> base.preflight(reservation, manifest, source)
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
    def range: Option[String] = token("range")
    def phase: Option[String] = token("phase")
  }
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
      run(MongoCommandEndpoint.inspect(mongo.endpoint, DatabaseWait.defaultBound, request(frozen)).use(IO.pure))
    /** A freshly opened importer of the target, as the command opens it, for the reads a case makes of it. */
    def native[A](frozen: Option[Frozen])(use: StoreImport => IO[A]): A =
      run(MongoCommandEndpoint.open(mongo.endpoint, DatabaseWait.defaultBound, request(frozen)).use(n => use(n.importer)))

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
        val parent = Files.createDirectories(TransferCommandTestInputs.path.resolve("m16d").resolve("scratch"))
        val dir = Files.createTempDirectory(parent, "retire-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        try use(new World(mongo, config, db, dir))
        finally {
          Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
        }
      }
    }

  private def published(config: Config): Config = config.copy(indexingPolicy = config.indexingPolicy.copy(defaultEnabled = true))

  // ---- the archive that the source holds ---------------------------------------------------------------------------------------

  private val owner = PiecesPreparationContract.Owner
  private val workerVector = List(0.3, 0.9, 0.1)
  private val fillVector = List(0.9, 0.3, 0.1)

  /** The subjects of the history: two groups, two collectors, a session that the owner's worker published, a session that the product's
    * own fill installed and a session of another owner that nothing published. Each family of the import has more than one subject, so
    * that a damage has an untouched neighbour of its own family. */
  private final case class Subjects(profile: String, readers: UUID, writers: UUID, alpha: String, beta: String,
    worker: UUID, fill: UUID, foreign: UUID, generation: Map[UUID, UUID])

  private def collectorReport(collector: String): CollectorProgressUpdate = CollectorProgressUpdate(collector, 1L, UUID.randomUUID(), CollectorPhase.Uploading,
    Instant.parse("2026-10-26T00:00:00Z").toString, CollectorCounters(1, 1, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 9007199254740993L), 10000000000L, 9000000000L, Some(1000000000L), None)

  private def publish(w: World, pg: PostgresArchive, text: String, vector: List[Double]): UUID = {
    val ingested = pg.ingest(owner, ManifestSearchAdapter.namedPieces(Product.snapshot(), List(text)))
    val taken = pg.claim(Set(w.config.profile), ClaimScope.Owner(owner), 300).getOrElse(throw new AssertionError("no claim for the session"))
    same(taken.sessionId, ingested.sessionId)
    assert(pg.publish(taken, ManifestSearchAdapter.chunks(taken, List(ManifestSearchAdapter.Piece(text, Nil, vector)))), "the publication did not install")
    ingested.sessionId
  }
  /** A session published without preparation, as the preparation-only build left one, and then installed by the product's own fill. */
  private def filled(w: World, pg: PostgresArchive, text: String, vector: List[Double]): UUID = {
    val bare = new PostgresArchive(w.db, w.config) {
      override protected def piecesPreparationLane(lane: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = PiecesFillFixture.noPreparation(lane)
      override protected def installPreparedPieces(work: => Unit): Unit = ()
    }
    val id = publish(w, bare, text, vector)
    same(pg.fillPieces(id, ponygirls.retrieval.RetrievalUnit.MaxManifestPieces), PiecesFill.Outcome.Installed)
    id
  }

  private def history(w: World): Subjects = {
    val pg = new PostgresArchive(w.db, w.config)
    val (readers, writers) = (UUID.randomUUID(), UUID.randomUUID())
    new PostgresOwnerMutations(new PostgresAccountUnits(w.db)).mutate(owner) { unit => unit.created(readers, "readers"); unit.created(writers, "writers") }
    val received = Instant.now().truncatedTo(ChronoUnit.MICROS)
    val reports = new PostgresCollectorProgressStore(w.db)
    Vector("alpha", "beta").zipWithIndex.foreach { (collector, n) => assert(reports.update(owner, collectorReport(collector), received.plusSeconds(n.toLong)).accepted, "a report was refused") }
    val worker = publish(w, pg, "quartz lantern", workerVector)
    val fill = filled(w, pg, "amber meadow", fillVector)
    val foreign = pg.ingest("b", Product.snapshot()).sessionId
    val generation = Vector(worker, fill).map(id => id -> pg.session(owner, id).view.generationId.getOrElse(throw new AssertionError(s"no generation of $id"))).toMap
    Subjects(w.config.profile, readers, writers, "alpha", "beta", worker, fill, foreign, generation)
  }

  // ---- what the target holds, read through the fixture's own client and written through its own driver --------------------------

  private final case class Row(collection: String, document: BsonDocument) {
    def ids: Vector[String] = document.get("_id") match {
      case text: org.bson.BsonString => Vector(text.getValue)
      case _ => Vector.empty
    }
  }
  private def rowsWhere(mongo: TestDatabase, collection: String)(chosen: BsonDocument => Boolean): Vector[BsonDocument] = mongo.rows(collection).filter(chosen)
  private def first(mongo: TestDatabase, collection: String)(chosen: BsonDocument => Boolean): Row =
    Row(collection, rowsWhere(mongo, collection)(chosen).headOption.getOrElse(throw new AssertionError(s"no row of $collection is chosen")))
  private def only(mongo: TestDatabase, collection: String)(chosen: BsonDocument => Boolean): Row = rowsWhere(mongo, collection)(chosen) match {
    case Vector(one) => Row(collection, one)
    case other => throw new AssertionError(s"${other.size} rows of $collection are chosen, not one")
  }
  private def named(text: String)(document: BsonDocument): Boolean = document.get("_id") match {
    case id: org.bson.BsonString => id.getValue == text
    case _ => false
  }
  private def under(session: UUID)(document: BsonDocument): Boolean = document.get("_id") match {
    case id: org.bson.BsonString => id.getValue.startsWith(session.toString + "/")
    case _ => false
  }
  private def attemptOf(session: UUID)(document: BsonDocument): Boolean = MongoPiecesJournalDocs.attempt(document).key.session == session

  /** A stored row put in the place of the one it has, by a client of the fixture's own: no head moves, as a unit of the store would move it. */
  private def replace(mongo: TestDatabase, collection: String, row: BsonDocument): Unit =
    Using.resource(MongoClients.create(mongo.server.uri)) { client =>
      val rows = client.getDatabase(mongo.name).getCollection(collection, classOf[BsonDocument])
      same(rows.replaceOne(Filters.eq("_id", row.get("_id")), row).getMatchedCount, 1L)
    }
  private def held(rows: Vector[BsonDocument], row: Row): BsonDocument = rows.filter(d => d.get("_id") == row.document.get("_id")) match {
    case Vector(one) => one
    case other => throw new AssertionError(s"${other.size} rows of ${row.collection} have the identity of the row")
  }
  private def fields(before: BsonDocument, after: BsonDocument): Set[String] =
    (before.keySet.asScala.toSet ++ after.keySet.asScala.toSet).filter(name => before.get(name) != after.get(name))

  // ---- what a view of the target carries, against what the frozen source sealed -------------------------------------------------

  /** A typed refusal of a read, or a read that raised something that is no refusal (kept apart, never told as one). */
  private def typed[A](attempt: IO[A]): IO[Either[Either[Throwable, TransferFailure], A]] = attempt.attempt.map {
    case Right(value) => Right(value)
    case Left(failure: TransferFailure) => Left(Right(failure))
    case Left(other) => Left(Left(other))
  }

  /** The closure check of a view and every nonempty kind of the sealed manifest as the view pages it, each kind refused or read. */
  private final case class Observation(closure: Option[Either[Throwable, TransferFailure]], pages: Vector[(Kind, Either[Either[Throwable, TransferFailure], Vector[Record]])]) {
    private def failures: Vector[Either[Throwable, TransferFailure]] = closure.toVector ++ pages.collect { case (_, Left(failure)) => failure }
    def refusals: Vector[TransferFailure] = failures.collect { case Right(failure) => failure }
    /** The reads that raised something that is no refusal. */
    def crashes: Vector[Throwable] = failures.collect { case Left(error) => error }
    /** The keys, in the order of the kinds, whose record is carried by one side only or in another frame. */
    def differing(source: Map[Kind, Vector[Record]]): Vector[Manifest.Key] = pages.collect { case (kind, Right(found)) =>
      def frames(rows: Vector[Record]): Map[Manifest.Key, Bytes] = rows.map(r => Manifest.key(r) -> Manifest.encode(r)).toMap
      val expected = frames(source(kind))
      val actual = frames(found)
      (expected.keySet ++ actual.keySet).filter(k => expected.get(k) != actual.get(k)).toVector.sortBy(Manifest.rangeOf)
    }.flatten
  }
  private def observe(importer: StoreImport, kinds: Vector[Kind]): Observation = run(importer.exporting(Bounds.Production) { view =>
    for {
      closure <- typed(view.validateClosure)
      pages <- kinds.traverse(kind => typed(drain(view, kind)).map(kind -> _))
    } yield Observation(closure.left.toOption, pages)
  })

  /** What the command must name: the kind (none: no kind) and the ranges it may name (`None`: no range), and the code. */
  private final case class Expected(kind: Option[Kind], range: Set[Option[Int]], code: Refusal)
  private def sealedKey(source: Map[Kind, Vector[Record]], kind: Kind)(chosen: PartialFunction[Record, Boolean]): Manifest.Key =
    source.getOrElse(kind, Vector.empty).filter(r => chosen.applyOrElse(r, (_: Record) => false)) match {
      case Vector(one) => Manifest.key(one)
      case other => throw new AssertionError(s"the sealed source holds ${other.size} records of $kind for the subject, not one")
    }
  /** Where the readback of the damaged target must refuse, told from the sealed source's record of the damaged subject (`focus`). Either
    * the target's own reads refuse the subject (`refusal` is the code), and the first refusal of a scan, which is the one the command
    * reports, names the subject's kind and range; or they read it, and the first record whose frame differs from the sealed one is the
    * subject's, alone of its kind, with no record of another family differing. */
  /** NAMED PROPERTY: a refusal that a reader makes beside the comparison, naming a place that is not the damaged row's own. The first
    * refusal of the target's reads is the one that the command reports; the damaged subject's own sealed record is shown to be the one
    * record that differs (where the target's pages could be read), so that the plant is known to be that subject's alone. */
  private def namedProperty(observation: Observation, source: Map[Kind, Vector[Record]], code: Refusal, kind: Option[Kind], ranges: Set[Option[Int]]): Expected = {
    val refused = observation.refusals.map(f => (f.code, f.kind, f.range))
    println(s"  the pages differ at ${observation.differing(source).map(k => k.kind -> Manifest.rangeOf(k))}; the reads were refused as $refused; ${observation.crashes.size} reads raised no refusal")
    if (observation.crashes.isEmpty) assert(refused.headOption.exists((c, k, r) => c == code && k == kind && ranges.contains(r)), s"the first refusal of the target's reads is not the named one: $refused")
    else assert(kind.isEmpty && ranges == Set(None), "a read raised no refusal, and the command is then to name no place")
    Expected(kind, ranges, code)
  }
  private def located(observation: Observation, source: Map[Kind, Vector[Record]], focus: Manifest.Key, refusal: Option[Refusal] = None): Expected = {
    val (kind, range) = (focus.kind, Manifest.rangeOf(focus))
    val differing = observation.differing(source).map(k => k.kind -> Manifest.rangeOf(k))
    val refused = observation.refusals.map(f => (f.code, f.kind, f.range))
    println(s"  the sealed subject is ${kind -> range}; the pages differ at $differing; the reads were refused as $refused")
    refusal match {
      case Some(code) => assert(refused.headOption == Some((code, Some(kind), Some(range))), s"the first refusal of the target's reads is not the subject's: $refused, the sealed subject is ${kind -> range}")
      case None => assert(refused.isEmpty && differing.headOption == Some(kind -> range) && differing.count(_._1 == kind) == 1 && differing.forall(_._1.family == kind.family),
        s"the plant is not one change of the subject: the pages differ at $differing, the reads were refused as $refused, the sealed subject is ${kind -> range}")
    }
    println(s"  the damage is read as ${if (refusal.isEmpty) "a record that differs (the comparison)" else "a record that cannot be read (a structural refusal)"} at kind $kind, range $range")
    Expected(Some(kind), Set(Some(range)), refusal.getOrElse(Refusal.ManifestMismatch))
  }

  // ---- the six plants ----------------------------------------------------------------------------------------------------------

  /** A damage of one promoted row: which row and which neighbour of its own family (the target's rows as they stand at Ready), what the
    * stored row becomes, the field read back, and where the sealed source's record of the subject says the refusal must name. */
  private final case class Plan(name: String, family: Family,
    select: (TestDatabase, Subjects) => (Row, Row),
    change: (TestDatabase, BsonDocument, Subjects) => BsonDocument,
    read: BsonDocument => Any,
    expect: (Subjects, Map[Kind, Vector[Record]], Observation) => Expected)

  private def flipped(text: String): String = text.init + (if (text.last == 'z') 'y' else 'z')

  private val plans: Vector[Plan] = Vector(
    // Authority: the name of a real group, in the group's own document; the other group is the neighbour.
    Plan("Authority: a stored group name", Family.Authority,
      (m, s) => only(m, Sharing.groups.name)(named(s.readers.toString)) -> only(m, Sharing.groups.name)(named(s.writers.toString)),
      (_, d, _) => d.clone().append("name", Doc.text(flipped(d.getString("name").getValue))),
      _.getString("name").getValue,
      (s, source, observation) => located(observation, source, sealedKey(source, Kind.Group) { case g: Record.Group => g.id == s.readers })),
    // Registry: the target of an owner who has no publication (its epoch, one more); the other owner's target is the neighbour.
    Plan("Registry: a stored owner target", Family.Registry,
      (m, _) => only(m, Targets.collection.name)(named("b")) -> only(m, Targets.collection.name)(named(owner)),
      (_, d, _) => d.clone().append("epoch", new BsonInt64(d.getInt64("epoch").getValue + 1L)),
      _.getInt64("epoch").getValue,
      (_, source, observation) => located(observation, source, sealedKey(source, Kind.OwnerTarget) { case t: Record.OwnerTarget => t.owner == "b" })),
    // Archive: one byte of one stride of the raw file of a session, the length unchanged and the text still JSON; the raw file of another session is the neighbour.
    Plan("Archive: a stored byte of a raw stride", Family.Archive,
      (m, s) => first(m, RawStrides.collection.name)(under(s.worker)) -> first(m, RawStrides.collection.name)(under(s.fill)),
      (_, d, _) => {
        // A letter of a message's text in the raw JSON line: the line stays valid JSON, of the same length, with the same ids.
        val bytes = d.getBinary("bytes").getData.clone()
        val at = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1).indexOf("quartz")
        assert(at >= 0, "the stride holds the text that the plant changes")
        bytes(at) = 'Q'.toByte
        d.clone().append("bytes", Doc.bytes(bytes))
      },
      _.getBinary("bytes").getData.toVector,
      (_, source, observation) => {
        // The stride belongs to the file whose sealed block holds the text; the file's own record is the subject.
        val blocks = source.getOrElse(Kind.FileBlock, Vector.empty).collect { case b: Record.FileBlock if new String(b.bytes.toArray, java.nio.charset.StandardCharsets.ISO_8859_1).contains("quartz") => b }
        same(blocks.size, 1, "the sealed blocks that hold the text")
        located(observation, source, sealedKey(source, Kind.File) { case f: Record.File => f.id == blocks.head.file }, Some(Refusal.InvalidBytes))
      }),
    // Work: when a collector's last report was received, in the native microseconds, the report and its sequence unchanged.
    Plan("Work: a stored collector's time of receipt", Family.Work,
      (m, s) => only(m, Collectors.collection.name)(named(Collectors.id(owner, s.alpha))) -> only(m, Collectors.collection.name)(named(Collectors.id(owner, s.beta))),
      (_, d, _) => d.clone().append("received", new BsonInt64(d.getInt64("received").getValue + 1L)),
      _.getInt64("received").getValue,
      (s, source, observation) => located(observation, source, sealedKey(source, Kind.Collector) { case c: Record.Collector => c.owner == owner && c.collector == s.alpha })),
    // Publication: the publishing job that a claimed generation's document names, another job (of a session of another owner) in its place.
    Plan("Publication: a stored publishing job of a claimed generation", Family.Publication,
      (m, s) => only(m, GenerationDocs.collection.name)(named(s.generation(s.worker).toString)) -> only(m, GenerationDocs.collection.name)(named(s.generation(s.fill).toString)),
      (m, d, s) => {
        val other = rowsWhere(m, JobDocs.collection.name)(_.getString("source").getValue == s.foreign.toString).map(_.getString("_id").getValue)
        same(other.size, 1, "the job of the other owner's session")
        d.clone().append("job", Doc.text(other.head))
      },
      _.get("job"),
      (s, source, observation) => located(observation, source, sealedKey(source, Kind.Generation) { case g: Record.Generation => g.id.id == s.generation(s.worker) },
        Some(Refusal.ManifestMismatch))),
    // Search: the pointer of the attempt that a fill installed names the publication itself; here another id, as the attempt of a worker
    // names its parent publication. The attempt of the worker's session is the neighbour.
    Plan("Search: a stored pointer of a fill's attempt", Family.Search,
      (m, s) => only(m, MongoPiecesJournalDocs.collection.name)(attemptOf(s.fill)) -> only(m, MongoPiecesJournalDocs.collection.name)(attemptOf(s.worker)),
      (_, d, _) => {
        val changed = d.clone()
        changed.getDocument("binding").append("pointer", Doc.text(UUID.randomUUID().toString))
        changed
      },
      _.getDocument("binding").get("pointer"),
      (s, source, observation) => located(observation, source, sealedKey(source, Kind.IndexInstallation) {
        case i: Record.IndexInstallation => i.id.session == s.fill && i.id.namespace == SessionProjection.piecesNamespace
      }, Some(Refusal.ManifestMismatch))),
    // Search: the mark of the half form on the generation that the worker's installation stands on, absent where the installation has it.
    Plan("Search: a missing mark of the half form on an installed generation", Family.Search,
      (m, s) => only(m, GenerationDocs.collection.name)(named(s.generation(s.worker).toString)) -> only(m, GenerationDocs.collection.name)(named(s.generation(s.fill).toString)),
      (_, d, _) => GenerationDocs.withPieceForm(d, ManifestVectorForm.Float32),
      d => Option(d.get(GenerationDocs.PieceForm)),
      (s, source, observation) => located(observation, source, sealedKey(source, Kind.IndexInstallation) {
        case i: Record.IndexInstallation => i.id.session == s.worker && i.id.namespace == SessionProjection.piecesNamespace
      }, Some(Refusal.ManifestMismatch))),
    // Publication: the summary of a passage in the passage's own document, the passage's initial summary and its ids unchanged.
    Plan("Publication: a stored passage's summary", Family.Publication,
      (m, s) => first(m, PassageDocs.collection.name)(under(s.generation(s.worker))) -> first(m, PassageDocs.collection.name)(under(s.generation(s.fill))),
      (_, d, _) => {
        val text = d.getString("value").getValue
        val changed = text.replace("synthetic", "Synthetic")
        assert(changed != text, "the passage's value holds the text that the plant changes")
        d.clone().append("value", Doc.text(changed))
      },
      _.getString("value").getValue,
      (s, source, observation) => located(observation, source, sealedKey(source, Kind.Passage) { case p: Record.Passage => p.origin == s.generation(s.worker) })),
    // Archive: a letter of a message's text in the stored piece of the message; the fold beside it and the heads are unchanged.
    Plan("Archive: a stored message piece's text", Family.Archive,
      (m, s) => first(m, Pieces.collection.name)(under(s.worker)) -> first(m, Pieces.collection.name)(under(s.fill)),
      (_, d, _) => {
        val text = d.getString("octets").getValue
        val changed = text.replace("quartz", "Quartz")
        assert(changed != text, "the piece holds the text that the plant changes")
        d.clone().append("octets", Doc.text(changed))
      },
      _.getString("octets").getValue,
      (s, source, observation) => {
        same(observation.differing(source), Vector.empty, "the pages of the target cannot be read past the refusal")
        // NAMED PROPERTY: refused before or beside the comparison; the refusal names the session's Revision (InvalidRecord), not the damaged row's own kind (Message).
        val revision = sealedKey(source, Kind.Revision) { case r: Record.Revision => r.id.session == s.worker }
        namedProperty(observation, source, Refusal.InvalidRecord, Some(Kind.Revision), Set(Some(Manifest.rangeOf(revision))))
      }),
    // Archive: the digest of the request that an ingest receipt answers, in the receipt's own document, one hexadecimal digit changed.
    Plan("Archive: a stored ingest receipt's request digest", Family.Archive,
      (m, s) => first(m, Receipts.collection.name)(under(s.worker)) -> first(m, Receipts.collection.name)(under(s.fill)),
      (_, d, _) => {
        val text = d.getString("digest").getValue
        d.clone().append("digest", Doc.text(text.init + (if (text.last == '0') '1' else '0')))
      },
      _.getString("digest").getValue,
      (s, source, observation) => located(observation, source, sealedKey(source, Kind.IngestReceipt) {
        case r: Record.IngestReceipt => r.result match {
          case Value.SemanticJson(json) => json.noSpaces.contains(s.worker.toString)
          case _ => false
        }
      })),
    // Registry: the registered profile document under its own key; a registered space is the neighbour.
    Plan("Registry: a stored registered profile's descriptor", Family.Registry,
      (m, s) => only(m, Registry.profiles.name)(named(s.profile)) -> first(m, Registry.spaces.name)(_ => true),
      (_, d, _) => {
        val text = d.getString("descriptor").getValue
        val changed = text.replace("descriptor-v2", "descriptor-v3")
        assert(changed != text && changed.length == text.length, "the descriptor names the version that the plant changes")
        d.clone().append("descriptor", Doc.text(changed))
      },
      _.getString("descriptor").getValue,
      (s, source, observation) => {
        // The profile's own record is the one that differs; the readers of the Search family refuse before the comparison reaches it.
        same(observation.differing(source), Vector(sealedKey(source, Kind.Profile) { case p: Record.Profile => p.id == s.profile }))
        // NAMED PROPERTY: refused before or beside the comparison; the refusal names an installation (ManifestMismatch), not the damaged row's own kind (Profile).
        namedProperty(observation, source, Refusal.ManifestMismatch, Some(Kind.IndexInstallation),
          source(Kind.IndexInstallation).map(r => Some(Manifest.rangeOf(Manifest.key(r)))).toSet)
      }),
    Plan("Registry: a stored registered profile's policy", Family.Registry,
      (m, s) => only(m, Registry.profiles.name)(named(s.profile)) -> first(m, Registry.spaces.name)(_ => true),
      (_, d, _) => d.clone().append("policy", Doc.text(flipped(d.getString("policy").getValue))),
      _.getString("policy").getValue,
      // NAMED PROPERTY: refused before or beside the comparison; the refusal (InvalidRecord) names no kind and no range, not the damaged row's own kind (Profile).
      // A read of the target's pages raises no refusal at all: the stored name is no policy.
      (_, source, observation) => namedProperty(observation, source, Refusal.InvalidRecord, None, Set(None)))
  )

  /** What the hook of a case saw and did when the import stood at Ready, before the command's own readback. */
  private final case class Damage(source: SourceStanding, target: TargetStanding, row: Row, neighbour: Row, before: Vector[BsonDocument],
    neighbours: Vector[BsonDocument], changed: BsonDocument, after: Vector[BsonDocument], neighboursAfter: Vector[BsonDocument], observation: Observation)

  private def damage(w: World, mongo: TestDatabase, plan: Plan, subjects: Subjects, importer: StoreImport): Damage = {
    val kinds = nonEmpty(w.observed.manifest.getOrElse(throw new AssertionError("the importer saw no sealed manifest")))
    val source = w.sourceNow()
    val target = run(importer.standing(Some(w.id)))
    val (row, neighbour) = plan.select(mongo, subjects)
    val before = mongo.rows(row.collection)
    val neighbours = mongo.rows(neighbour.collection)
    val changed = plan.change(mongo, row.document, subjects)
    replace(mongo, row.collection, changed)
    val after = mongo.rows(row.collection)
    Damage(source, target, row, neighbour, before, neighbours, changed, after, mongo.rows(neighbour.collection), lap("the observation of the damaged target")(observe(importer, kinds)))
  }

  private def challenge(mongo: TestDatabase, plan: Plan): Unit = inWorld(mongo, published) { w =>
    val subjects = lap("the history")(history(w))
    val seen = new AtomicReference[Option[Try[Damage]]](None)
    w.observed.atReady = importer => seen.set(Some(Try(damage(w, mongo, plan, subjects, importer))))
    val ran = w.invoke("run")
    println(s"  the command's last line: ${ran.err.lastOption.map(_.replaceAll(" id=[0-9a-f-]+", "")).getOrElse("(none)")}")
    val made = seen.get.getOrElse(throw new AssertionError(s"the import never stood at Ready:\n${ran.text}")).get
    w.observed.atReady = _ => ()
    val sealedKinds = w.observed.manifest.get.kinds.filter(_.count > 0)
    println(s"  records of the nonempty kinds by family: ${sealedKinds.groupBy(_.kind.family).toList.sortBy(_._1.ordinal).map((f, ks) => s"$f ${ks.map(_.count).sum}").mkString(", ")}")

    // The target stood Reserved at Ready and the source Frozen when the damage was made: not after a verification, not in a staging frame.
    val SourceStanding.Frozen(frozen) = made.source: @unchecked
    val TargetStanding.Reserved(reservation, progress) = made.target: @unchecked
    same(progress.phase, Phase.Ready)
    same(reservation.frozen, frozen)
    // The plant: the promoted row changed in one field of its own and in no other, read back through the fixture's own client; its neighbour
    // and every other row of its collection are as they were.
    same(held(made.after, made.row), made.changed)
    assertNotEquals[Any, Any](plan.read(made.row.document), plan.read(made.changed))
    same(fields(made.row.document, made.changed).size, 1, "one field of the row changed")
    same(made.after.filterNot(_.get("_id") == made.row.document.get("_id")), made.before.filterNot(_.get("_id") == made.row.document.get("_id")))
    def planted(rows: Vector[BsonDocument]): Vector[BsonDocument] = rows.filterNot(_.get("_id") == made.row.document.get("_id"))
    same(planted(made.neighboursAfter), planted(made.neighbours))
    same(held(made.neighboursAfter, made.neighbour), made.neighbour.document)
    println(s"  the command: exit ${ran.code}, code ${ran.refusal}, kind ${ran.kind}, range ${ran.range}, phase ${ran.phase}, phases ${phasesOf(ran)}")
    println(s"  the pages of the damaged target: differing ${made.observation.differing(w.observed.sources).map(k => k.kind -> Manifest.rangeOf(k))}, " +
      s"refused ${made.observation.refusals.map(f => (f.code, f.kind, f.range))}")
    val Expected(kind, ranges, code) = plan.expect(subjects, w.observed.sources, made.observation)

    // The real command refuses in its readback, with the code, kind and range that the plan names.
    same(ran.code, 1, ran.text)
    same(ran.refusal, Some(code.toString))
    same((ran.kind, ran.phase), (kind.map(_.toString), Some("Readback")))
    assert(ranges.contains(ran.range.map(_.toInt)), s"the range type the command names is ${ran.range.map(_ => "a range").getOrElse("none")}, not the expected")
    val phases = phasesOf(ran)
    same(phases.lastOption, Some("Readback"))
    assert(!phases.exists(Set("Verify", "Retire", "Complete")), s"the command went beyond its readback: $phases")
    (made.row.ids ++ made.neighbour.ids ++ Vector(plan.read(made.row.document), plan.read(made.changed)).collect { case text: String => text }).foreach { secret =>
      assert(secret.length < 4 || !ran.text.contains(secret), "the refusal names a stored key or value")
    }
    w.sanitized(ran)
    // Both stores read afresh: the source is the same Frozen, the target the same reservation at Ready; nothing is verified, retired or completed.
    same(w.sourceNow(), SourceStanding.Frozen(frozen))
    same(w.targetNow(Some(frozen)).standing, TargetStanding.Reserved(reservation, progress))

    // The row is restored, exactly, and read back; the same world without the damage reads clean through a freshly opened importer.
    replace(mongo, made.row.collection, made.row.document)
    same(mongo.rows(made.row.collection), made.before)
    same(mongo.rows(made.neighbour.collection).filter(_.get("_id") == made.neighbour.document.get("_id")), Vector(made.neighbour.document))
    val clean = lap("the observation of the restored target")(w.native(Some(frozen))(importer => IO.blocking(observe(importer, sealedKinds.map(_.kind)))))
    same(clean.refusals.map(f => (f.code, f.kind, f.range)), Vector.empty)
    same(clean.differing(w.observed.sources), Vector.empty)
    same(w.sourceNow(), SourceStanding.Frozen(frozen))
    same(w.targetNow(Some(frozen)).standing, TargetStanding.Reserved(reservation, progress))

    // The exact resume: the same freeze and the same reservation go on to Complete.
    val done = w.invoke("resume")
    same(done.code, 0, done.text)
    val (retired, complete) = w.decision()
    same(retired.reservation, reservation)
    same(complete.retirement.reservation.frozen, frozen)
    w.sanitized(done)
  }

  plans.foreach { plan =>
    database.test(s"${plan.name}, damaged when the import stands at Ready, is refused by the real command's readback, nothing is verified or retired, and the restored row resumes to Complete") { mongo =>
      timed(plan.name)(challenge(mongo, plan))
    }
  }
}
