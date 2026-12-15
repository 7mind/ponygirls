package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.api.{ActivityClaimOrderJobsQuery, ActivityCollectorSort, ActivityJobScope, ActivityJobSort, ActivityJobsQuery, ActivityJobsResult, ActivityQuery,
  Chunk, ClientEnvelope, CollectorProgressAck, ContentView, IngestReceipt, IngestRequest, Operation, Result, Scope, SortDirection, SourceIdentity, Span, UploadOpen,
  UploadState, UserInfo}
import chronicle.plugins.StoreLaunch
import chronicle.storage.transfer.{Admission, Cancelling, Complete, Disabled, ExportView, FreezeId, Frozen, ImportUnit, JournalEntry, NegativeDecision,
  Progress, ReadbackWitness, Reservation, Retirement, RootHandoff, Sequence, SourceStanding, StoreImport, TargetStanding, TransferCommandTestInputs,
  TransferPairSupport, Verified}
import chronicle.storage.transfer.Manifest.{Bounds, Kind, SealedManifest}
import io.circe.Json
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import org.bson.{BsonArray, BsonDocument, BsonValue}
import ponygirls.auth.{AccountJson, AccountRequest, IndexingPolicy, Totp}
import ponygirls.mongodb.{MongoInventory, MongoLimits, Query, ServerSuite, TestDatabase}
import ponygirls.runtime.DatabaseWait
import scala.collection.mutable
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Success, Try, Using}
import scala.util.chaining.*

/** The rehearsals of a real PostgreSQL archive moved by the real, unsliced `migrate-store` command to an owned MongoDB and
  * then served by the dark selected launcher (`MongoSelectedFixture.serve`, never its `prepare`). Every door is asked of
  * PostgreSQL BEFORE the freeze, through the product's own ports, and of the served MongoDB afterwards through the same
  * function; what differs is a finding. One transfer is made for a class: its cases are the labelled sections of one test
  * (`Rehearsed.World.section`), each ending in a recorded failure rather than a stop, so that one history's observations are
  * all made. Nothing here is planted where a product writer exists, and no secret is ever printed: values that can carry one
  * are compared and reported by the first eight characters of their digest. The collection authority of a stopped store is
  * not used here (no provider ships). */
private[mongodb] object Rehearsed extends munit.Assertions {
  def run[A](io: IO[A]): A = io.unsafeRunSync()
  def loadavg: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  def digest(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.getBytes("UTF-8")).take(4).map(b => f"${b & 0xff}%02x").mkString
  private val private0700 = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))

  /** An answer of a door: its refusal told by code, or its value. */
  type Answer = Either[String, Any]
  type Obs = Vector[(String, Answer)]
  def ans(work: => Any): Answer = try Right(work) catch { case e: DomainError => Left(e.code) }

  /** The two observations equal label by label; a mismatch names the label and, where the value can carry a secret
    * (`secret` is true for it), only the digest. */
  def sameObs(what: String, expected: Obs, actual: Obs, secret: String => Boolean = _ => false): Unit = {
    assertEquals(actual.map(_._1), expected.map(_._1), s"$what: labels")
    val bad = expected.zip(actual).collect { case ((label, e), (_, a)) if e != a => (label, e, a) }
    def shown(label: String, v: Answer): String = v match {
      case Left(code) => s"refused $code"
      case Right(value) if secret(label) => s"digest ${digest(value.toString)}"
      case Right(value) => value.toString.take(300)
    }
    assert(bad.isEmpty, s"$what differs: " + bad.map((l, e, a) => s"[$l] expected ${shown(l, e)}; got ${shown(l, a)}").mkString(" | "))
  }
  /** Lists of texts equal element by element; a mismatch names the element and the text around the first character that differs. */
  def sameText(what: String, expected: Vector[String], actual: Vector[String]): Unit = {
    assertEquals(actual.size, expected.size, s"$what: the number of elements")
    expected.zip(actual).zipWithIndex.foreach { case ((e, a), i) =>
      if (e != a) {
        val at = e.zip(a).indexWhere(_ != _) match { case -1 => math.min(e.length, a.length); case n => n }
        fail(s"$what: element $i differs at character $at: expected [${e.slice(math.max(0, at - 90), at + 110)}] got [${a.slice(math.max(0, at - 90), at + 110)}]")
      }
    }
  }
  def get(obs: Obs, label: String): Answer = obs.collectFirst { case (`label`, v) => v }.getOrElse(throw new AssertionError(s"no observation $label"))

  /** The sections of one test: a failure is recorded with its label and the next section goes on. */
  final class Sections {
    private val failed = ListBuffer.empty[String]
    def apply(name: String)(body: => Unit): Unit = {
      val before = loadavg; val started = System.nanoTime()
      Try(body) match {
        case Failure(e) => failed += s"$name: ${e.getClass.getSimpleName}: ${Option(e.getMessage).getOrElse("").take(1500)}"; println(s"  SECTION FAILED '$name': ${failed.last}")
        case Success(_) =>
      }
      println(f"  section '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $loadavg")
    }
    def done(): Unit = assert(failed.isEmpty, failed.mkString("\n"))
  }

  // ---- the command, with a read-only observer of its manifest ------------------------------------------------------

  /** The importer the opener observed, every method delegated; only the manifest that the preflight is given is kept. */
  final class Tap(base: StoreImport, sealed0: AtomicReference[Option[SealedManifest]], hook: JournalEntry => Unit) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = IO(sealed0.set(Some(manifest))) *> base.preflight(reservation, manifest, source)
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission)
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = base.commit(unit).flatTap(entry => IO(hook(entry)))
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] = base.fill(reservation, progress, bounds)
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] = base.verifyAt(reservation, witness)
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] = base.complete(verified, retirement, root)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  /** The configuration's blocks that the command's own test inputs do not carry: the accounts, the configured tokens and the
    * indexing policy (all three flags). */
  def extras(c: Config): List[(String, Json)] = {
    val accounts = c.accounts.map { a => "accounts" -> Json.obj("enabled" -> Json.fromBoolean(a.enabled),
      "keyFile" -> a.keyFile.fold(Json.Null)(Json.fromString),
      "signup" -> Json.obj("enabled" -> Json.fromBoolean(a.signup.enabled), "requireApproval" -> Json.fromBoolean(a.signup.requireApproval), "maxUsers" -> Json.fromInt(a.signup.maxUsers)),
      "enrollment" -> Json.obj("enabled" -> Json.fromBoolean(a.enrollment.enabled), "ttlSeconds" -> Json.fromInt(a.enrollment.ttlSeconds))).deepDropNullValues }
    val tokens = Option.when(c.staticTokens.nonEmpty)("staticTokens" -> Json.arr(c.staticTokens.map(t => Json.obj("id" -> Json.fromString(t.id.toString),
      "userId" -> Json.fromString(t.userId), "name" -> Json.fromString(t.name), "scopes" -> Json.arr(t.scopes.map(s => Json.fromString(s.toString))*),
      "tokenFile" -> Json.fromString(t.tokenFile)))*))
    accounts.toList ++ tokens.toList
  }
  private def policyJson(c: Config): Json = Json.obj("defaultEnabled" -> Json.fromBoolean(c.indexingPolicy.defaultEnabled),
    "allowOptIn" -> Json.fromBoolean(c.indexingPolicy.allowOptIn), "allowOptOut" -> Json.fromBoolean(c.indexingPolicy.allowOptOut))

  final case class Ran(code: Int, err: List[String]) {
    def refusal: Option[String] = err.find(_.contains(" refused code=")).toList.flatMap(_.split(" ").toList).find(_.startsWith("code=")).map(_.drop(5))
  }

  /** A PostgreSQL archive, its freeze and the real command that moves it to `mongo`. */
  final class World(val mongo: TestDatabase, val config: Config, val db: Database, val dir: Path) {
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), private0700)
    val archive: UUID = run(new PostgresTransferFence(db, TransferPairSupport.inputs(config, db).binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val stop = new AtomicBoolean(false)
    val sealedManifest = new AtomicReference[Option[SealedManifest]](None)
    val sections = new Sections
    @volatile var afterCommit: JournalEntry => Unit = _ => ()

    def json: Json = {
      val base = TransferCommandTestInputs.put(TransferCommandTestInputs.settings(config, archive, scratch), "mongodb",
        Json.obj("url" -> Json.fromString(mongo.endpoint.uri), "database" -> Json.fromString(mongo.endpoint.database)))
      (extras(config) :+ ("indexing" -> policyJson(config))).foldLeft(base)((json, member) => TransferCommandTestInputs.put(json, member._1, member._2))
    }
    private def spec(mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, id)), json)
    val authority: TransferCommandBindings.Authority = run(TransferCommandBindings.source(spec("run")).use(s => IO.pure(s.authority)))
    private val checkScratch: Path => Path = {
      val production = try { TransferCommandBindings.checkedScratch(scratch); true } catch { case TransferCommandConfig.Invalid(_) => false }
      if (production) TransferCommandBindings.checkedScratch else (p: Path) => TransferCommandBindings.checkedScratchWithin(dir, p)
    }
    /** The real command with only MongoDB's opener registered, as the shipped entrance stays closed. */
    private val release: Release = Release(Some(new Opener {
      def open(target: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
        MongoCommandEndpoint.opener.open(target, request).map(native => new Native(native.observed, new Tap(native.importer, sealedManifest, entry => afterCommit(entry))))
    }), None)

    def invoke(mode: String): Ran = {
      val path = dir.resolve("config.json")
      Files.writeString(path, json.noSpaces)
      val err = ListBuffer.empty[String]
      val started = System.nanoTime()
      val code = run(TransferCommand.execute(TransferCommandTestInputs.invocation(path.toString, mode, id), release, IO(stop.get()),
        _ => IO.unit, line => IO { err.synchronized { err += line }; () }, checkScratch)).code
      println(f"  command '$mode' exit $code in ${(System.nanoTime() - started) / 1e9}%.1f s (load $loadavg)")
      Ran(code, err.toList)
    }
    def sourceNow(): SourceStanding =
      Using.resource(new Database(config, IndexProfileCatalog.current(config)))(d => run(new PostgresTransferFence(d, authority.bindings).standing))
    def request(frozen: Option[Frozen]): NativeRequest = new NativeRequest(authority, archive, id, frozen, Bounds.Production)
    def targetNow(frozen: Option[Frozen]): TransferCommandBindings.ObservedTarget =
      run(MongoCommandEndpoint.inspect(mongo.endpoint, DatabaseWait.defaultBound, request(frozen)).use(IO.pure))
    def head: Long = mongo.store(ServerSuite.Limits).read(_.head)
    def inventory: MongoInventory.Database = MongoInventory.read(mongo.endpoint, MongoLimits.production)

    /** The decision as both databases hold it now, each read through a fresh handle: the source Retired and the target
      * Complete, naming one reservation, root and verification, with the heads in the order they were made. */
    def decision(): (Retirement, Complete) = {
      val SourceStanding.Retired(r) = sourceNow(): @unchecked
      val TargetStanding.Complete(c) = targetNow(Some(r.reservation.frozen)).standing: @unchecked
      assertEquals(c.retirement, r)
      assertEquals(c.verified, r.verified)
      assertEquals(c.handoff, None)
      assert(r.verified.readHead.generation < r.verified.verifiedHead.generation && r.verified.verifiedHead.generation < c.head.generation,
        "the read, verified and completion heads are not in the order they were made")
      (r, c)
    }
    /** The command to Complete: exit 0, the phases ran, the source Retired and the target Complete. */
    def migrate(): (Retirement, Complete) = {
      val done = invoke("run")
      assertEquals(done.code, 0, done.err.mkString("\n"))
      val result = decision()
      println(s"  sealed kinds: ${sealedManifest.get.map(m => m.kinds.filter(_.count > 0).map(k => s"${k.kind}=${k.count}").mkString(" ")).getOrElse("none")}")
      result
    }
    def sealedCount(kind: Kind): Long = sealedManifest.get.getOrElse(throw new AssertionError("no manifest was observed")).kinds.find(_.kind == kind).fold(0L)(_.count)
    def requireSealed(kinds: Kind*): Unit = kinds.foreach(k => assert(sealedCount(k) > 0, s"the sealed manifest holds no $k"))
    def sanitized(ran: Ran): Unit = assert(!ran.err.mkString.contains(Product.databasePassword) && !ran.err.mkString.contains(mongo.endpoint.uri), "the lines name a secret")
  }

  /** `earlier`, when given, is a start of the same archive under another configuration, with the work it does, before the
    * start under `tweak`'s. */
  def inWorld[A](mongo: TestDatabase, tweak: Config => Config = identity, earlier: Option[(Config => Config, (Config, Database) => Unit)] = None)(use: World => A): A =
    TransferPairSupport.postgres { base =>
      val port = ModelsMountCases.freePort()
      earlier.foreach((change, work) => { val c = change(base).copy(listenPort = port, allowedOrigin = s"http://127.0.0.1:$port"); TransferPairSupport.started(c)(db => work(c, db)) })
      val config = tweak(base).copy(listenPort = port, allowedOrigin = s"http://127.0.0.1:$port")
      TransferPairSupport.started(config) { db =>
        val parent = Files.createDirectories(TransferCommandTestInputs.path.resolve("rm1").resolve("scratch"))
        val dir = Files.createTempDirectory(parent, "rehearsal-", private0700)
        try use(new World(mongo, config, db, dir))
        finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
      }
    }

  // ---- the dark selected process ---------------------------------------------------------------------------------------

  private val jdbc = List("jdbcUrl", "databaseUser", "databasePasswordFile", "databaseLimits")
  /** The file of the dark process: the configuration of the transfer, the store MongoDB's, a shared search door. */
  def file(dir: Path, mongo: TestDatabase, config: Config): Path = {
    val port = ModelsMountCases.freePort()
    val c = config.copy(listenPort = port, allowedOrigin = s"http://127.0.0.1:$port")
    val base = IdentityCases.json(c.copy(accounts = None, staticTokens = Nil), IdentityCases.declared(c))
    val content = base.mapObject { fields =>
      val selected = jdbc.foldLeft(fields)((obj, name) => obj.remove(name))
        .add("storage", Json.fromString("mongodb"))
        .add("mongodb", Json.obj("url" -> Json.fromString(mongo.endpoint.uri), "database" -> Json.fromString(mongo.endpoint.database)))
        .add("search", Json.obj("index" -> Json.fromString("shared"), "indexDeadlineMs" -> Json.fromInt(5000)))
        .add("indexing", fields("indexing").getOrElse(Json.obj()).deepMerge(policyJson(c)))
      extras(c).foldLeft(selected)((obj, member) => obj.add(member._1, member._2))
    }
    val path = dir.resolve(s"store-${UUID.randomUUID()}.json")
    Files.writeString(path, content.noSpaces)
  }
  /** One serving of the completed import through the dark launcher, every port of `use` derived from that acquisition. */
  def serve[A](w: World, config: Config)(use: MongoSelectedFixture.Ports => A): A = serveOn(w.dir, w.mongo, config)(use)
  def serveOn[A](dir: Path, mongo: TestDatabase, config: Config)(use: MongoSelectedFixture.Ports => A): A =
    run(MongoSelectedFixture.serve(file(dir, mongo, config).toString).use(process => IO.blocking(use(process.root))))
  /** The same, on an ordinary native database of a fixture that no import ever touched, as its own launcher starts it. */
  def serveNative[A](w: World, fixture: MongoFixture, config: Config)(use: Doors => A): A =
    serveOn(w.dir, fixture.db, config)(p => use(mongoDoors(p, config)))

  /** The doors of a store as a client sees them. */
  final case class Doors(auth: Auth, archive: SessionArchive & SessionReads, epochs: AccessEpochs, raws: RawStore, uploads: UploadStore, config: Config,
      producer: (String, String, ReadBudget) => List[ProducerSession], activity: ActivityIndex, collectors: CollectorProgressStore, reindex: OwnerReindex)
  def pgDoors(db: Database, config: Config): Doors = {
    val pg = new PostgresArchive(db, config)
    val index = new PostgresArchiveIndex(db, pg, config)
    Doors(new Auth(db, config), pg, new PostgresEpochs(db), pg, new PostgresUploads(db, config, UploadPolicy.production), config, (r, p, b) => index.producerSessions(r, p, b),
      new PostgresActivity(db, java.time.Clock.systemUTC(), ActivityClaimOrderView.of(config)), new PostgresCollectorProgressStore(db), new PostgresOwnerReindex(db))
  }
  def mongoDoors(p: MongoSelectedFixture.Ports, config: Config): Doors = {
    val s = p.selected.storage
    val lookup = new ManifestArchiveMongoProducerLookup(s)
    Doors(p.auth, s, s, s.raws(RawStream.Policy.production.epochWindowBytes), s.uploads(config, UploadPolicy.production), config, (r, q, b) => lookup.read(r, q, b),
      s.activity(ActivityClaimOrderView.of(config), java.time.Clock.systemUTC()), p.collectors, s.reindex)
  }
  // ---- the stored rows, field by field ---------------------------------------------------------------------------------

  private val uuidText = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
  private val idShape = s"$uuidText|[0-9a-f]{32,}"
  private val uuidRx = uuidText.r
  private val instantRx = "\\d{4}-\\d\\d-\\d\\dT[0-9:.]+Z".r
  /** A field that holds a time as microseconds, or a time step. */
  private val timeish = ".*\\.(at|since|expires|until|received|created|totpLastStep|[a-z]+(At|Until|Since|Expires|Time))"
  /** The fields that carry a writer's own secret: only in the account library's collections; there a value is told by its type and length. */
  private val credentialPath = "(?i).*(hash|digest|secret|salt|totp|nonce|keyid|password).*"
  private def credential(collection: String, at: String): Boolean = collection.startsWith("ponygirls_") && at.matches(credentialPath)

  /** Every field path of a document with the types found there; the names of fields that are keys of a map (a UUID, a
    * digest) are told by one name, `<id>`. Arrays count as `[]`; a document is itself a type at its path. */
  private def shape(value: BsonValue, at: String, out: mutable.Map[String, mutable.Set[String]]): Unit = {
    def mark(kind: String): Unit = { out.getOrElseUpdate(at, mutable.Set.empty) += kind; () }
    value match {
      case d: BsonDocument => mark("document"); d.entrySet.asScala.foreach(e => shape(e.getValue, s"$at.${e.getKey.replaceAll(idShape, "<id>")}", out))
      case a: BsonArray => mark("array"); a.getValues.asScala.foreach(shape(_, s"$at[]", out))
      case other => mark(other.getBsonType.toString)
    }
  }
  /** The order of the documents of a collection: the text of each with identifiers and times told by their kind. It orders; it compares nothing. */
  private def masked(value: BsonValue): String = value match {
    case d: BsonDocument => d.entrySet.asScala.toVector.map(e => (e.getKey.replaceAll(idShape, "<id>"), e.getValue)).sortBy(_._1).map((k, v) => s"$k:${masked(v)}").mkString("{", ",", "}")
    case a: BsonArray => a.getValues.asScala.map(masked).mkString("[", ",", "]")
    case t: org.bson.BsonString => t.getValue.replaceAll(uuidText, "<uuid>").replaceAll("\\d{4}-\\d\\d-\\d\\dT[0-9:.]+Z", "<time>").replaceAll("[0-9a-f]{32,}", "<hex>")
    case _: org.bson.BsonDateTime => "<time>"
    case b: org.bson.BsonBinary => s"<binary:${b.getData.length}>"
    case other => other.toString
  }
  /** The identifiers of one image numbered by role: in the order the documents are read, each distinct UUID gets the next number,
    * in every collection alike, so that a reference from one row to another is part of what is compared. */
  private final class Roles {
    private val numbers = mutable.Map.empty[String, String]
    def of(id: String): String = numbers.getOrElseUpdate(id, s"u${numbers.size + 1}")
  }
  private def leafText(value: BsonValue, collection: String, at: String, roles: Roles): String = value match {
    case t: org.bson.BsonString =>
      val text = t.getValue
      if (credential(collection, at) && text.length > 8) s"<secret:${text.length}>"
      else {
        val canonical = if (text.startsWith("{") || text.startsWith("[")) io.circe.parser.parse(text).fold(_ => text, _.noSpacesSortKeys) else text
        instantRx.replaceAllIn(uuidRx.replaceAllIn(canonical, m => roles.of(m.matched)), "<time>")
      }
    case _: org.bson.BsonDateTime => "<time>"
    case _: org.bson.BsonInt64 if at.matches(timeish) => "<time>"
    case b: org.bson.BsonBinary =>
      if (credential(collection, at)) s"<binary:${b.getData.length}>" else s"bin:${b.getData.length}:${digest(new String(b.getData, java.nio.charset.StandardCharsets.ISO_8859_1))}"
    case other => other.toString
  }
  private def leaves(value: BsonValue, collection: String, at: String, roles: Roles, out: mutable.Map[String, mutable.Map[String, Int]]): Unit = {
    def add(path: String, text: String): Unit = { val seen = out.getOrElseUpdate(path, mutable.Map.empty); seen(text) = seen.getOrElse(text, 0) + 1 }
    value match {
      case d: BsonDocument => d.entrySet.asScala.toVector.sortBy(_.getKey).foreach { e =>
        val key = e.getKey
        if (key.matches(idShape)) { add(s"$at.<id>", uuidRx.replaceAllIn(key, m => roles.of(m.matched))); leaves(e.getValue, collection, s"$at.<id>", roles, out) }
        else leaves(e.getValue, collection, s"$at.$key", roles, out)
      }
      case a: BsonArray => a.getValues.asScala.foreach(leaves(_, collection, s"$at[]", roles, out))
      case other => add(at, leafText(other, collection, at, roles))
    }
  }
  /** `fields`: the paths and types; `leaves`: for each path the values found there, with the number of times, identifiers by role. */
  final case class Shapes(documents: Int, fields: Map[String, Set[String]], leaves: Map[String, Map[String, Int]])
  /** The collections of a database as `Shapes`, read by a client of the fixture's own: the product's collections that `kept` names. */
  def shapes(db: TestDatabase, kept: String => Boolean): Map[String, Shapes] = {
    val roles = new Roles
    MongoInventory.read(db.endpoint, MongoLimits.production).objects.map(_.name).filter(kept).sorted.map { name =>
      val rows = db.rows(name).sortBy(masked)
      val types = mutable.Map.empty[String, mutable.Set[String]]
      val values = mutable.Map.empty[String, mutable.Map[String, Int]]
      rows.foreach { row => shape(row, "", types); leaves(row, name, "", roles, values) }
      name -> Shapes(rows.size, types.view.mapValues(_.toSet).toMap, values.view.mapValues(_.toMap).toMap)
    }.filter(_._2.documents > 0).toMap
  }
  /** The product's collections that a comparison with a native writer concerns: the shared search library's namespace belongs to
    * the publication unit, and the transfer's own rows are the transfer's. */
  def product(name: String): Boolean = !name.startsWith("retrieval_") && !name.contains("transfer")
  /** What a comparison does NOT assert, told here and printed with each row: generated identifiers and the text that embeds them
    * (`_id`, `binding`, `envelope`, `result`, `epoch`) and counters that follow the order of generated ids (`fence`), in every
    * collection; and, where the rows of a collection are interchangeable, the references and declarations that carry such ids. Where
    * rows are interchangeable and the two images hold other documents, the numbering by role is not stable, so these fields are
    * listed as found and never compared. Every other field is compared, its identifiers by role. */
  private val unassertedPaths: Set[String] = Set("._id", ".binding", ".envelope", ".result", ".epoch", ".fence")
  private val unassertedIn: Map[String, Set[String]] = Map("ch_work" -> Set(".source"), "ch_uploads" -> Set(".declaration", ".ended", ".request", ".source"))
  private def unasserted(collection: String, path: String): Boolean =
    collection != SpaceChanges.collection.name && (unassertedPaths(path) || unassertedIn.getOrElse(collection, Set.empty)(path))
  /** The differences of two images, collection by collection, printed as a table and returned: the field paths only one side has,
    * the paths whose types differ, the document counts where they differ and the exact paths whose values differ (values are
    * compared as the multiset found at each path, identifiers by role). A collection only one holds is told by its count. */
  def differences(imported: Map[String, Shapes], native: Map[String, Shapes]): Map[String, String] = {
    val rows = (imported.keySet ++ native.keySet).toVector.sorted.map { name =>
      (imported.get(name), native.get(name)) match {
        case (Some(i), Some(n)) =>
          val both = i.fields.keySet.intersect(n.fields.keySet)
          val onlyImport = (i.fields.keySet -- n.fields.keySet).toVector.sorted
          val onlyNative = (n.fields.keySet -- i.fields.keySet).toVector.sorted
          val types = both.toVector.sorted.filter(f => i.fields(f) != n.fields(f)).map(f => s"$f ${i.fields(f).toVector.sorted.mkString("/")} vs ${n.fields(f).toVector.sorted.mkString("/")}")
          val shape = if (onlyImport.isEmpty && onlyNative.isEmpty && types.isEmpty) "" else s"import-only [${onlyImport.mkString(",")}] native-only [${onlyNative.mkString(",")}] types [${types.mkString(",")}]"
          val counts = if (i.documents == n.documents) "" else s"documents ${i.documents}/${n.documents}"
          val found = both.toVector.sorted.filter(f => i.leaves.getOrElse(f, Map.empty) != n.leaves.getOrElse(f, Map.empty))
          val paths = found.filterNot(unasserted(name, _))
          val values = if (paths.isEmpty) "" else s"values differ at [${paths.mkString(",")}]"
          if (found.size != paths.size) println(s"    (not asserted in $name: ${found.filter(unasserted(name, _)).mkString(",")})")
          val verdict = Vector(shape, counts, values).filter(_.nonEmpty).mkString(" ")
          println(f"    $name%-36s documents ${i.documents}%4d / ${n.documents}%4d, fields ${i.fields.size}%3d / ${n.fields.size}%3d: ${if (verdict.isEmpty) "same fields, same values by role" else verdict}")
          name -> verdict
        case (Some(i), None) => println(f"    $name%-36s documents ${i.documents}%4d / none: import only"); name -> "import only"
        case (None, Some(n)) => println(f"    $name%-36s documents none / ${n.documents}%4d: native only"); name -> "native only"
        case _ => name -> ""
      }
    }
    rows.filter(_._2.nonEmpty).toMap
  }
  /** What every comparison with a native writer finds, with the consumer that explains it. */
  val accountExclusion: (String, (String, String)) = "ch_account_exclusion" -> (("native only",
    "the exclusion document is made by the first account unit that takes it (MongoAccountUnits.scala:143-156); the imported rows were read before the served process ran one"))
  val epochIdentity: (String, (String, String)) = "ch_revisions" -> (("import-only [.epochIdentity] native-only [] types []",
    "epochIdentity is the portable identity of an origin from another store, on its base revision only (MongoContentRows.scala:219-237), read by the census and the import (MongoTransferArchiveCensus.scala:151-155)"))
  val headCounter: (String, (String, String)) = "ponygirls_store" -> (("values differ at [.n]",
    "the head's counter n counts committed units of work: the import commits hundreds, a native history a few dozen; the doors read its order, never its value"))
  val sourceKey: (String, (String, String)) = "ch_sources" -> (("values differ at [.key]",
    "the source key is the hash of the source identity (Uploads.sourceKey, Uploads.scala:75), which each history generates at random; the import carries PostgreSQL's"))
  val requestDigest: (String, (String, String)) = "ch_receipts" -> (("values differ at [.digest]",
    "the receipt's digest is the hash of the request, which carries the request id each history generates (`_id` is not asserted)"))
  /** What a comparison finds is exactly what the case explains: a difference not explained fails it, and so does an explanation
    * whose difference is gone. */
  def explained(found: Map[String, String], reasons: Map[String, (String, String)]): Unit = {
    found.toVector.sortBy(_._1).foreach((name, verdict) => println(s"    FOUND\t$name\t$verdict"))
    reasons.foreach((name, r) => println(s"    explained $name: ${r._1} -- ${r._2}"))
    assertEquals(found, reasons.view.mapValues(_._1).toMap)
  }
}

/** The accounts, tokens and authorization of a real PostgreSQL archive, read from the served MongoDB. */
final class PostgresToMongoRehearsedAuthorityTest extends ServerSuite {
  // The owner's rule for a new case of this campaign: three times its largest completed time, rounded up to 15 s; set by
  // the coordinator. Its one case completed in 81.1, 80.0 and 82.8 s (host load 44, 30 and 36), on 15 December 2026.
  override val munitTimeout: Duration = 255.seconds
  import Rehearsed.*

  private val password = AccountFixtures.imperativePassword
  private val totpSecret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"

  /** What the history leaves in hand: cookies, bearers and the request ids. Printed, it names nothing. */
  private final case class Keys(ca: String, cb: String, cc: String, cp: String, ce: String, cg: String, kept: String, revoked: String,
      configured: String, session: UUID, group: UUID, create: ClientEnvelope, mint: ClientEnvelope) {
    override def toString: String = "Keys(<redacted>)"
  }

  private def configured(token: StaticTokenConfig)(base: Config): Config = {
    val on = AccountFixtures.switchedOn(base)
    on.copy(users = on.users :+ UserConfig("d", "d", on.users.head.passwordHashFile, false, false), staticTokens = List(token),
      accounts = on.accounts.map(a => a.copy(signup = a.signup.copy(requireApproval = true), enrollment = EnrollmentConfig(true, AccountsConfig.defaultEnrollmentTtlSeconds))),
      indexingPolicy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true))
  }

  private def indexing(x: Doors, method: String, path: String, session: String, actor: String, body: Option[Json]): (Int, String) = {
    val reply = run(AccountPlane.resource(x.auth.accounts, x.auth.declared, x.auth.clock).use { plane =>
      plane.api.handleIndexing(x.config.indexingPolicy, plane.declared, x.auth.indexing(plane),
        AccountRequest(method, path, body, Vector(AccountJson.actor(actor)), x.auth.accountSession(session), Some(session), "192.0.2.251"))
    })
    (reply.status, digest(reply.body.noSpaces))
  }

  /** The history, made through the doors of `x` alone (PostgreSQL's before the freeze; the same function makes the native
    * control's): two declared sessions and an outsider, a kept, a revoked and a configured bearer, a group with a member and
    * a pending invitation, a session of the owner, an administrator's approval, rejection and enrollment of imperative
    * accounts, one of them disabled, and the choices of two users about indexing. */
  private def history(x: Doors, staticSecret: String): Keys = {
    val auth = x.auth
    val d = new AccountFixtures.Dispatcher(auth)
    val (ca, ia) = AccountFixtures.session(auth, "a")
    val (cb, ib) = AccountFixtures.session(auth, "b")
    val (cc, _) = AccountFixtures.session(auth, "c")
    def envelope(o: Operation): ClientEnvelope = ClientEnvelope(UUID.randomUUID(), o)
    def entity(i: Identity, o: Operation): UUID = auth.mutate(i, envelope(o)).asInstanceOf[Result.Mutation].receipt.entityId.get
    val mint = envelope(Operation.MintToken("kept", List(Scope.Read, Scope.Raw)))
    val kept = auth.mutate(ia, mint).asInstanceOf[Result.Token].result
    val spent = auth.mutate(ia, envelope(Operation.MintToken("revoked", List(Scope.Read)))).asInstanceOf[Result.Token].result
    auth.mutate(ia, envelope(Operation.RevokeToken(spent.token.id)))
    val session = x.archive.ingest("a", Product.snapshot()).sessionId
    val group = entity(ia, Operation.CreateGroup("rehearsed readers"))
    auth.mutate(ib, envelope(Operation.AcceptInvite(entity(ia, Operation.Invite(group, "b")), true)))
    entity(ia, Operation.Invite(group, "c"))
    val create = envelope(Operation.CreateGroup("replayed group"))
    auth.mutate(ia, create)

    def admin(path: String, body: Json) = d.request("POST", path, Some(body), Some(ca), Some("a"))
    Vector("pending1", "rejected1", "gone1").foreach(n => assertEquals(d.signUpReply(n).status, 202))
    Vector("pending1", "gone1").foreach(n => assertEquals(admin(s"/admin/users/$n/approve", Json.obj()).status, 200))
    assertEquals(admin("/admin/users/rejected1/reject", Json.obj()).status, 200)
    val cp = d.signIn("pending1", password)
    val cg = d.signIn("gone1", password)
    def enrollment(name: String): String = admin("/admin/enrollments", Json.obj("username" -> Json.fromString(name))).body.hcursor.get[String]("code").toOption.get
    val code = enrollment("enrolled1")
    enrollment("open1")
    val totp = Totp.code(Totp.decodeSecret(totpSecret).get, Totp.stepAt(auth.clock.instant()))
    assertEquals(d.request("POST", "/enrollments/redeem", Some(Json.obj("code" -> Json.fromString(code), "email" -> Json.fromString("enrolled1@example.test"),
      "password" -> Json.fromString(password), "totpSecret" -> Json.fromString(totpSecret), "totpCode" -> Json.fromString(totp), "requireTotp" -> Json.False)), None, None).status, 200)
    val ce = d.signIn("enrolled1", password)
    d.setEnabled("a", ca, "gone1", false)
    assertEquals(indexing(x, "POST", "/indexing", cb, "b", Some(Json.obj("choice" -> Json.fromString("disabled"))))._1, 200)
    assertEquals(indexing(x, "POST", "/admin/indexing", ca, "a", Some(Json.obj("userId" -> Json.fromString("c"), "override" -> Json.fromString("disabled"),
      "currentPassword" -> Json.fromString(AccountFixtures.password))))._1, 200)
    Keys(ca, cb, cc, cp, ce, cg, kept.secret.get, spent.secret.get, staticSecret, session, group, create, mint)
  }

  private val authorityReasons = Map(accountExclusion, epochIdentity, headCounter, sourceKey, requestDigest,
    "ch_mutations" -> (("values differ at [.digest]", "the digest of a stored request, which carries the request id each history generates")),
    "ch_users" -> (("values differ at [.credential]", "the three imperative users' credential comes from a salted password hash made at their sign-up; the four declared users' credentials are equal")))

  private def secretLabel(label: String): Boolean = label.startsWith("secret")

  /** Every observation of the authority doors, each told by its value or its refusal code. */
  private def observe(x: Doors, k: Keys): Obs = {
    val d = new AccountFixtures.Dispatcher(x.auth)
    val out = Vector.newBuilder[(String, Answer)]
    def put(label: String)(work: => Any): Unit = out += label -> ans(work)
    def who(i: Identity): Any = (i.user, i.browser, i.token)
    Vector("a" -> k.ca, "b" -> k.cb, "c" -> k.cc, "pending1" -> k.cp, "enrolled1" -> k.ce, "gone1" -> k.cg, "forged" -> Wire.secret())
      .foreach((n, c) => put(s"cookie $n")(who(x.auth.browser(c))))
    Vector("kept" -> k.kept, "revoked" -> k.revoked, "configured" -> k.configured, "forged" -> Wire.secret())
      .foreach((n, s) => put(s"bearer $n")(who(x.auth.bearer(s))))
    Vector("kept" -> k.kept, "revoked" -> k.revoked).foreach((n, secret) =>
      put(s"the owner's session read through the $n bearer")(x.archive.session(x.auth.bearer(secret).user.id, k.session)))
    put("sign-in d, declared disabled")({ AccountFixtures.signIn(x.auth, "d"); "in" })
    put("sign-in b, wrong password")({ AccountFixtures.signIn(x.auth, "b", "not the password"); "in" })
    Vector("pending1", "rejected1", "gone1").foreach(n => put(s"sign-in $n")(d.signInReply(n, password).status))
    put("tokens a")(x.auth.tokens(x.auth.browser(k.ca)))
    Vector("a" -> k.ca, "b" -> k.cb, "c" -> k.cc).foreach((n, c) => put(s"groups $n")(x.auth.groups(x.auth.browser(c))))
    put("secret mint replay")(x.auth.mutate(x.auth.browser(k.ca), k.mint))
    put("receipt of the mint")(x.auth.receipt(x.auth.browser(k.ca), k.mint.requestId))
    put("replay of the group")(x.auth.mutate(x.auth.browser(k.ca), k.create))
    put("conflicting reuse of the group's request id")(x.auth.mutate(x.auth.browser(k.ca), k.create.copy(operation = Operation.CreateGroup("another name"))))
    Vector("a", "b", "c").foreach { r =>
      put(s"session read by $r")(x.archive.session(r, k.session))
      put(s"messages read by $r")(x.archive.messages(r, k.session, 0, 100, None))
      put(s"job statuses of $r")(x.archive.statuses(r, 0, 100))
    }
    Vector("pending1" -> k.cp, "enrolled1" -> k.ce, "gone1" -> k.cg).foreach { (n, c) =>
      put(s"profile $n")(d.request("GET", "/profile", None, Some(c), Some(n)).pipe(r => (r.status, digest(r.body.noSpaces))))
    }
    put("profile a")(d.request("GET", "/profile", None, Some(k.ca), Some("a")).pipe(r => (r.status, digest(r.body.noSpaces))))
    put("administrator's users")(d.request("GET", "/admin/users", None, Some(k.ca), Some("a")).pipe(r => (r.status, digest(r.body.noSpaces))))
    Vector("a" -> k.ca, "b" -> k.cb, "c" -> k.cc).foreach((n, c) => put(s"indexing profile $n")(indexing(x, "GET", "/indexing", c, n, None)))
    put("administrator's indexing users")(indexing(x, "GET", "/admin/indexing", k.ca, "a", None))
    put("epochs")((x.epochs.security(), x.epochs.indexing()))
    out.result()
  }

  database.test("a real PostgreSQL archive's accounts, tokens and authorization are answered by the served MongoDB as PostgreSQL answered them") { mongo =>
    val (token, staticSecret) = AccountFixtures.configured("b", List(Scope.Read))
    inWorld(mongo, configured(token)) { w =>
      val pg = pgDoors(w.db, w.config)
      val keys = history(pg, staticSecret)
      val expected = observe(pg, keys)
      // The observations distinguish: the valid credentials answer, the revoked, forged and disabled ones are refused.
      Vector("cookie a", "cookie b", "cookie pending1", "cookie enrolled1", "bearer kept", "bearer configured", "session read by b", "groups c").foreach(l => assert(get(expected, l).isRight, s"PostgreSQL refused $l"))
      Vector("cookie gone1", "cookie forged", "bearer revoked", "bearer forged", "session read by c", "sign-in d, declared disabled").foreach(l => assert(get(expected, l).isLeft, s"PostgreSQL answered $l"))
      w.migrate()
      w.requireSealed(Kind.User, Kind.Group, Kind.Member, Kind.Invite, Kind.Mutation, Kind.Epochs, Kind.Fingerprint, Kind.BrowserSession,
        Kind.Token, Kind.ImperativeUser, Kind.Enrollment, Kind.Preference)

      var imported = Map.empty[String, Shapes]
      var written = Vector.empty[(String, Answer)]
      serve(w, w.config) { p =>
        val x = mongoDoors(p, w.config)
        imported = shapes(w.mongo, product)
        w.sections("the old cookies, bearers, groups, receipts and replays answer as PostgreSQL's did") {
          sameObs("first serving", expected, observe(x, keys), secretLabel)
        }
        w.sections("a business write through the served door: a mint, a removed member, a disabled account") {
          val ib = x.auth.browser(keys.cb)
          val minted = x.auth.mutate(ib, ClientEnvelope(UUID.randomUUID(), Operation.MintToken("later", List(Scope.Read)))).asInstanceOf[Result.Token].result
          assert(ans(x.auth.bearer(minted.secret.get)).isRight, "the new token is refused")
          x.auth.mutate(x.auth.browser(keys.ca), ClientEnvelope(UUID.randomUUID(), Operation.RemoveMember(keys.group, "b")))
          assertEquals(ans(x.archive.session("b", keys.session)).left.toOption, Some("not-found"))
          new AccountFixtures.Dispatcher(x.auth).setEnabled("a", keys.ca, "enrolled1", false)
          assertEquals(ans(x.auth.browser(keys.ce)).left.toOption, Some("unauthorized"))
        }
        written = observe(x, keys)
      }
      serve(w, w.config) { p =>
        w.sections("after a restart the old cookies and bearers, and what the first serving wrote, answer as they did") {
          sameObs("second serving", written, observe(mongoDoors(p, w.config), keys), secretLabel)
        }
      }
      MongoFixture { f =>
        var native = Map.empty[String, Shapes]
        serveNative(w, f, w.config) { control =>
          w.sections("a native ordinary start of the same declaration answers none of the imported credentials") {
            val seen = observe(control, keys)
            Vector("cookie a", "cookie b", "cookie pending1").foreach(l => assertEquals(get(seen, l).left.toOption, Some("unauthorized")))
            assertEquals(get(seen, "bearer kept").left.toOption, Some("unauthorized"))
          }
          w.sections("the same history through the native doors") { observe(control, history(control, staticSecret)) }
          native = shapes(f.db, product)
        }
        w.sections("the stored rows of the import are those the native writers store, field by field") {
          println("  stored rows of the authority kinds, imported / native:")
          explained(differences(imported, native), authorityReasons)
        }
      }
      w.sections.done()
    }
  }
}

/** The sessions, messages, raw files and uploads of a real PostgreSQL archive, read from the served MongoDB. */
final class PostgresToMongoRehearsedContentTest extends ServerSuite {
  // The owner's rule for a new case of this campaign: three times its largest completed time, rounded up to 15 s; set by
  // the coordinator. Its one case completed in 84.5, 87.3 and 90.8 s (host load 29, 30 and 38), on 15 December 2026.
  override val munitTimeout: Duration = 285.seconds
  import Rehearsed.*
  import UploadFixtures.Content

  private final case class Keys(src1: SourceIdentity, s1: UUID, a: IngestReceipt, b: IngestReceipt, requestB: IngestRequest, c1: Content, c2: Content,
      c3: Content, delta2: Content, src2: SourceIdentity, s2: UUID, declared: UploadOpen, committed: UploadState, abandoned: UploadOpen, aborted: UploadState,
      src4: SourceIdentity, s4: UUID, big: String) {
    override def toString: String = "Keys"
  }

  /** The history, made through the doors of `x`: two revisions of a session, an upload committed in two parts, an upload that
    * ended without a commit, and a session of one message above the block size of a transferred value. */
  private def history(x: Doors): Keys = {
    val src1 = UploadFixtures.source()
    val c1 = UploadFixtures.header(1) ++ UploadFixtures.pi("first", "s", "user", "base α", 1)
    val c2 = c1 ++ UploadFixtures.pi("second", "first", "assistant", "extension β", 2)
    val c3 = c2 ++ UploadFixtures.pi("third", "second", "user", "later γ", 3)
    val a = x.archive.ingest("a", UploadFixtures.request(src1, 0, c1))
    val requestB = UploadFixtures.request(src1, 1, c2)
    val b = x.archive.ingest("a", requestB)
    assertEquals(a.sessionId, b.sessionId)

    val src2 = UploadFixtures.source()
    val base2 = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "upload one", 1)
    val delta2 = UploadFixtures.pi("u2", "u1", "assistant", "upload two", 2)
    val declared = UploadFixtures.declaration(src2, 0, base2 ++ delta2, None)
    val opened = x.uploads.open("a", declared)
    UploadFixtures.send(x.uploads, "a", opened.uploadId, UploadFixtures.part(0, base2))
    UploadFixtures.send(x.uploads, "a", opened.uploadId, UploadFixtures.part(1, delta2))
    val receipt = x.uploads.commit("a", opened.uploadId)
    val committed = x.uploads.status("a", opened.uploadId)
    assertEquals(committed.receipt, Some(receipt))

    val c4 = UploadFixtures.header(1) ++ UploadFixtures.pi("x1", "s", "user", "abandoned", 1)
    val abandoned = UploadFixtures.declaration(UploadFixtures.source(), 0, c4, None)
    val attempt = x.uploads.open("a", abandoned)
    UploadFixtures.send(x.uploads, "a", attempt.uploadId, UploadFixtures.part(0, c4))
    val aborted = x.uploads.abort("a", attempt.uploadId)

    val src4 = UploadFixtures.source()
    val big = "k" * 1300000
    val s4 = x.archive.ingest("a", UploadFixtures.request(src4, 0, UploadFixtures.header(1) ++ UploadFixtures.pi("big", "s", "user", big, 1))).sessionId
    Keys(src1, a.sessionId, a, b, requestB, c1, c2, c3, delta2, src2, receipt.sessionId, declared, committed, abandoned, aborted, src4, s4, big)
  }

  private val bytesOf = (b: Array[Byte]) => digest(new String(b, java.nio.charset.StandardCharsets.ISO_8859_1))

  /** Every observation of the content doors, each told by its value or its refusal code. */
  private def observe(x: Doors, k: Keys): Obs = {
    val out = Vector.newBuilder[(String, Answer)]
    def put(label: String)(work: => Any): Unit = out += label -> ans(work)
    val rev1 = ContentView(1, None); val rev2 = ContentView(2, None)
    Vector("a", "b").foreach { r =>
      put(s"session $r")(x.archive.session(r, k.s1))
      put(s"readSession $r head")(x.archive.readSession(r, k.s1, None))
      put(s"readSession $r pinned 1")(x.archive.readSession(r, k.s1, Some(rev1)))
      put(s"readSession $r pinned 2")(x.archive.readSession(r, k.s1, Some(rev2)))
      put(s"messages $r head")(x.archive.messages(r, k.s1, 0, 100, None))
      put(s"messages $r pinned 1")(x.archive.messages(r, k.s1, 0, 100, Some(rev1)))
      put(s"messages $r pinned 2")(x.archive.messages(r, k.s1, 0, 100, Some(rev2)))
      put(s"producer lookup $r")(x.producer(r, k.src1.producerSessionId, ReadBudget.unrestricted))
    }
    put("messages across the page boundary")((x.archive.messages("a", k.s1, 1, 1, Some(rev2)), x.archive.messages("a", k.s1, 2, 5, Some(rev2))))
    put("locate the old anchor in revision 1")(x.archive.locateMessage("a", k.s1, rev1, "first"))
    put("locate a later message in revision 1")(x.archive.locateMessage("a", k.s1, rev1, "second"))
    put("locate a later message in revision 2")(x.archive.locateMessage("a", k.s1, rev2, "second"))
    Vector("extension", "base", "nothing like it").foreach { w =>
      put(s"find '$w' in revision 1")(x.archive.searchSessionMessages("a", k.s1, rev1, w, None, 10, ReadBudget.unrestricted))
      put(s"find '$w' in revision 2")(x.archive.searchSessionMessages("a", k.s1, rev2, w, None, 10, ReadBudget.unrestricted))
    }
    put("context at an anchor")(x.archive.readMessageContext("a", k.s1, rev2, Span("second", 0, 4), 64, 64))
    put("context at the old anchor")(x.archive.readMessageContext("a", k.s1, rev1, Span("first", 0, 4), 64, 64))
    put("job statuses")(x.archive.statuses("a", 0, 100))
    put("raw head")(x.raws.raw("a", k.s1, None))
    put("raw revision 1")(x.raws.raw("a", k.s1, Some(1)))
    put("raw revision 2")(x.raws.raw("a", k.s1, Some(2)))
    put("raw denied")(x.raws.raw("b", k.s1, Some(1)))
    put("raw manifest 1")(x.raws.manifest("a", _ => (), k.s1, Some(1)))
    put("raw manifest 2")(x.raws.manifest("a", _ => (), k.s1, Some(2)))
    // A window across the point where the first revision's bytes end, read from the first and from the second revision.
    val edge = k.c1.raw.getBytes("UTF-8").length.toLong
    Vector(1, 2).foreach { r =>
      put(s"download of revision $r across the append boundary") {
        val pin = x.raws.pin("a", _ => (), k.s1, r, x.raws.manifest("a", _ => (), k.s1, Some(r)).files.head.index)
        x.raws.window("a", _ => (), pin, edge - 6, math.min(edge + 6, pin.file.bytes)).pipe(bytesOf)
      }
    }
    // The whole bytes of the second session (an upload of two parts), and of the session whose one message is above the block size.
    put("upload session, whole")(x.raws.raw("a", k.s2, None))
    put("upload session, messages")(x.archive.messages("a", k.s2, 0, 100, None))
    put("big session, message in full")(x.archive.messages("a", k.s4, 0, 1, None).pipe(m => (m.total, digest(m.messages.map(_.text).mkString))))
    put("big session, whole raw")(x.raws.raw("a", k.s4, None).pipe(r => digest(r.files.map(_.content).mkString)))
    put("download across the block boundary of the big file") {
      val pin = x.raws.pin("a", _ => (), k.s4, 1, x.raws.manifest("a", _ => (), k.s4, Some(1)).files.head.index)
      val block = 1024L * 1024
      x.raws.window("a", _ => (), pin, block - 8, block + 8).pipe(bytesOf)
    }
    // The uploads: the committed attempt, its replay, a reused id under a changed declaration, the aborted attempt and a stranger.
    put("committed upload status")(x.uploads.status("a", k.committed.uploadId))
    put("committed upload replayed open")(x.uploads.open("a", k.declared))
    put("committed upload replayed commit")(x.uploads.commit("a", k.committed.uploadId))
    put("committed upload, redaction changed under the id")(x.uploads.open("a", k.declared.copy(redacted = !k.declared.redacted)))
    put("a part replayed on the committed upload")(UploadFixtures.send(x.uploads, "a", k.committed.uploadId, UploadFixtures.part(1, k.delta2)))
    put("aborted upload status")(x.uploads.status("a", k.aborted.uploadId))
    put("stranger's status of the committed upload")(x.uploads.status("b", k.committed.uploadId))
    put("stranger's commit of the committed upload")(x.uploads.commit("b", k.committed.uploadId))
    put("ingest replay of revision 2")(x.archive.ingest("a", k.requestB))
    put("ingest replay under a changed expectation")(x.archive.ingest("a", k.requestB.copy(expectedRevision = 1 + k.requestB.expectedRevision)))
    put("ingest replay by a stranger")(x.archive.ingest("b", k.requestB))
    out.result()
  }

  private val contentReasons = Map(epochIdentity, headCounter, sourceKey, requestDigest,
    "ch_raw" -> (("documents 4/6 values differ at [.bytes]", "the import writes the byte grid of a revision's file (Manifest.scala, kind FileBlock: a byte grid, not the native line segments); the raw doors answer the same bytes, whole and by window (the sections above)")),
    "ch_upload_parts" -> (("import-only [.ends,.ends.messages,.ends.raw,.ends.records] native-only [.size,.writer] types [] documents 3/1 values differ at [.digest]",
      "an imported part is a retained terminal part receipt with its cut (MongoUploadRows.scala:221, MongoUploads.terminalState); the native part is the live staging of the aborted attempt (size, writer); the digest is of the part's bytes, which carry generated ids")),
    "ch_uploads" -> (("import-only [.terminalCut,.terminalCut.baseMessages,.terminalCut.baseRecords,.terminalCut.endMessages,.terminalCut.endMessages.bytes,.terminalCut.endMessages.fragments,.terminalCut.epoch,.terminalCut.expiryRemainder] native-only [] types [.lastPart NULL vs STRING] values differ at [.cleaned,.digest,.key,.lastPart,.sha]",
      "a retained terminal attempt keeps its cut in terminalCut, is cleaned and has no lastPart, which MongoUploads.terminalState derives from the terminal part (MongoUploadRows.scala:34-60 checkedTerminal); the native aborted attempt is not cleaned until the sweep and keeps its lastPart and resumable state; key and digests carry generated ids")),
    "ch_upload_bytes" -> (("native only", "staging bytes of the native aborted attempt, which stays until the sweep; the import carries it as a cleaned terminal attempt (Manifest.scala, kind TerminalUpload: cleaned, tail and parents are scratch, not receipt data)")),
    "ch_upload_message_ids" -> (("native only", "staging of the native aborted attempt, as above")))

  private val sealedKinds = Vector(Kind.Source, Kind.Revision, Kind.Origin, Kind.Message, Kind.RecordKey, Kind.RevisionFile, Kind.File, Kind.FileBlock,
    Kind.IngestReceipt, Kind.TerminalUpload, Kind.UploadPart, Kind.ValueBlock)

  database.test("a real PostgreSQL archive's sessions, messages, raw files and uploads are answered by the served MongoDB as PostgreSQL answered them") { mongo =>
    inWorld(mongo) { w =>
      val pg = pgDoors(w.db, w.config)
      val keys = history(pg)
      val expected = observe(pg, keys)
      Vector("session a", "messages a pinned 1", "locate the old anchor in revision 1", "context at an anchor", "download of revision 1 across the append boundary",
        "committed upload status", "ingest replay of revision 2", "producer lookup a").foreach(l => assert(get(expected, l).isRight, s"PostgreSQL refused $l"))
      Vector("session b", "locate a later message in revision 1", "committed upload, redaction changed under the id", "stranger's status of the committed upload",
        "ingest replay under a changed expectation").foreach(l => assert(get(expected, l).isLeft, s"PostgreSQL answered $l"))
      w.migrate()
      w.sections("the sealed manifest holds every assigned kind of the archive family")(w.requireSealed(sealedKinds*))

      var imported = Map.empty[String, Shapes]
      serve(w, w.config) { p =>
        val x = mongoDoors(p, w.config)
        imported = shapes(w.mongo, product)
        w.sections("the first serving answers every content door as PostgreSQL did")(sameObs("first serving", expected, observe(x, keys)))
      }
      serve(w, w.config) { p =>
        val x = mongoDoors(p, w.config)
        w.sections("after a restart the same")(sameObs("second serving", expected, observe(x, keys)))
        w.sections("an append through the second handle keeps the old bytes, messages and receipt") {
          val third = x.archive.ingest("a", UploadFixtures.request(keys.src1, 2, keys.c3))
          assertEquals((third.sessionId, third.revision), (keys.s1, 3))
          assertEquals(x.archive.ingest("a", keys.requestB), keys.b)
          val after = observe(x, keys)
          val kept = Vector("messages a pinned 1", "messages a pinned 2", "raw revision 1", "raw revision 2", "locate the old anchor in revision 1", "context at the old anchor",
            "download of revision 1 across the append boundary", "download of revision 2 across the append boundary", "committed upload status", "ingest replay of revision 2")
          sameObs("old views after the append", expected.filter(o => kept.contains(o._1)), after.filter(o => kept.contains(o._1)))
          assertEquals(x.raws.raw("a", keys.s1, None).files.map(_.content), List(keys.c3.raw))
          assertEquals(x.archive.messages("a", keys.s1, 0, 100, None).total, 3)
        }
      }
      MongoFixture { f =>
        var native = Map.empty[String, Shapes]
        serveNative(w, f, w.config) { control => w.sections("the same history through the native doors")(history(control)); native = shapes(f.db, product) }
        w.sections("the stored rows of the import are those the native writers store, field by field") {
          println("  stored rows of the archive kinds, imported / native:")
          explained(differences(imported, native), contentReasons)
        }
      }
      w.sections.done()
    }
  }
}

/** The job queue, the collectors and the workers of a real PostgreSQL archive, worked from the served MongoDB. */
final class PostgresToMongoRehearsedWorkTest extends ServerSuite {
  // The owner's rule for a new case of this campaign: three times its largest completed time, rounded up to 15 s; set by
  // the coordinator. Its one case completed in 76.6, 74.5 and 73.8 s, and in 78.2 s with the native restart control (host load 29 to 38), on 15 December 2026.
  override val munitTimeout: Duration = 240.seconds
  import Rehearsed.*
  import MongoTransferWorkImportFixtures.{Accepted, Input, report}
  import UploadFixtures.Content

  private val owner = "a"
  private val kept = ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(1, 0), false, "kept goal", List("synthetic"))))

  private final case class Keys(s1: UUID, src1: SourceIdentity, space: String, chunk: Chunk, massEnvelope: ClientEnvelope, rebuildId: UUID, plan: OwnerReindexPreview,
      receipt: OwnerReindexOutcome, newAck: CollectorProgressAck, sequence: Long) {
    override def toString: String = "Keys"
  }

  private def reserve(a: SessionArchive, claim: Claim, key: CheckpointKey): Int = a.reserveAnnotation(claim, key) match {
    case AnnotationReservation.Reserved(attempt) => attempt
    case other => throw new AssertionError(s"the window was not authorized: $other")
  }
  private def claimNow(a: SessionArchive): Claim = a.claim(a.knownProfiles, ClaimScope.Owner(owner), 300).getOrElse(throw new AssertionError("no job could be claimed"))
  /** The claims of the owner's queue, taken in the order the store gives them. */
  private def claimAll(a: SessionArchive): Vector[Claim] =
    Iterator.continually(a.claim(a.knownProfiles, ClaimScope.Owner(owner), 300)).take(16).takeWhile(_.nonEmpty).map(_.get).toVector
  /** The claim of the session's job, the others given back to the queue. */
  private def claimFor(a: SessionArchive, session: UUID): Claim = {
    val held = ListBuffer.empty[Claim]
    val found = Iterator.continually(a.claim(a.knownProfiles, ClaimScope.Owner(owner), 300)).take(16).takeWhile(_.nonEmpty).map(_.get).find { c => held += c; c.sessionId == session }
    held.toVector.filterNot(c => found.exists(_ eq c)).foreach(c => assert(a.defer(c, 2), "a claim was not returned"))
    found.getOrElse(throw new AssertionError(s"the session's job was not claimed; claimed ${held.map(c => (c.revision, c.targetEpoch)).mkString(",")}"))
  }

  /** The history, made through the doors of `x`: a run that accepted a window, stored the embedding of it and kept a window's
    * partial answer and was deferred; a second session; a rebuild; a failure; a mass retry; a failure; two reports of a collector. */
  private def history(x: Doors, ia: Identity): Keys = {
    val a = x.archive
    val src1 = UploadFixtures.source()
    val c1 = UploadFixtures.header(1) ++ UploadFixtures.pi("m1", "s", "user", "first window of the deferred run", 1) ++ UploadFixtures.pi("m2", "m1", "assistant", "second window", 2)
    val r1 = a.ingest(owner, UploadFixtures.request(src1, 0, c1))
    val claim = claimNow(a)
    assertEquals(claim.jobId, r1.jobId)
    val space = EmbeddingSpaceDescriptor.from(x.config.embedding).id
    val k0 = IndexCheckpoints.annotation(claim, 0, Input)
    a.acceptAnnotation(claim, k0, reserve(a, claim, k0), 0, Accepted)
    val chunk = Chunk(UUID.randomUUID(), r1.sessionId, "first window", "a summary", Nil, Nil, 0.0)
    a.checkpoint(claim, IndexCheckpoints.embedding(claim, 0, 0, space, List(chunk)), CheckpointJson.vectors(List(List(1.0, 0.0, 0.0))))
    val k1 = IndexCheckpoints.annotation(claim, 1, Input)
    a.continueAnnotation(claim, k1, reserve(a, claim, k1), AnnotationPartial(kept, 2, 1, 1, Vector(1), UUID.randomUUID()))
    assert(a.defer(claim, 2), "the deferred run was not returned to the queue")
    a.ingest(owner, UploadFixtures.request(UploadFixtures.source(), 0, UploadFixtures.header(1) ++ UploadFixtures.pi("n1", "s", "user", "another session", 1)))
    val plan = x.reindex.preview(owner)
    val rebuildId = UUID.randomUUID()
    val receipt = x.reindex(owner, rebuildId, plan.targetProfile, plan.selectionHash, true)
    a.fail(claimNow(a), UnmatchedDecision.code, IndexingStage.Annotation)
    val mass = x.auth.previewMassRetry(ia)
    val massEnvelope = ClientEnvelope(UUID.randomUUID(), Operation.ApplyMassRetry(mass.targetProfile, mass.selectionHash, true))
    x.auth.mutate(ia, massEnvelope)
    a.fail(claimNow(a), "model-http", IndexingStage.Embedding)
    a.claim(a.knownProfiles, ClaimScope.Owner(owner), 300).foreach { last =>
      val key = IndexCheckpoints.annotation(last, 0, Input)
      a.continueAnnotation(last, key, reserve(a, last, key), AnnotationPartial(kept, 2, 1, 1, Vector(1), UUID.randomUUID()))
      assert(a.defer(last, 2), "the last run was not returned to the queue")
    }
    assert(x.collectors.update(owner, report, Instant.now()).accepted)
    val newAck = x.collectors.update(owner, report.copy(sequence = report.sequence + 1), Instant.now())
    assert(newAck.accepted)
    Keys(r1.sessionId, src1, space, chunk, massEnvelope, rebuildId, plan, receipt, newAck, report.sequence + 1)
  }

  /** A stored partial with its kept parts as the product parses them (a store writes the column in its own spacing). */
  private def settled(answer: Answer): Answer = answer.map {
    case PartialLoad.Found(row, ledger, chain) => PartialLoad.Found(row.copy(kept = row.kept.map(t => io.circe.parser.parse(t).fold(_ => t, _.noSpacesSortKeys))), ledger, chain)
    case other => other
  }
  /** What the owner's claims find: their order and, for each, the worker's decisions about the windows of the deferred run. The
    * claims are given back, so that nothing runs at a freeze. */
  private def claims(x: Doors, k: Keys): Vector[(UUID, String)] = {
    val a = x.archive
    val taken = claimAll(a)
    val seen = taken.map { claim =>
      val k0 = IndexCheckpoints.annotation(claim, 0, Input)
      val k1 = IndexCheckpoints.annotation(claim, 1, Input)
      (claim.sessionId, (claim.sessionId, claim.revision, claim.profile, claim.targetEpoch, ans(a.windowWork(claim, k0)), ans(a.windowDecision(claim, k0, false)), settled(ans(a.loadPartial(claim, k0))), settled(ans(a.loadPartial(claim, k1))),
        ans(a.checkpoint(claim, k0)), ans(a.checkpoint(claim, IndexCheckpoints.embedding(claim, 0, 0, k.space, List(k.chunk))))).toString)
    }
    taken.foreach(c => assert(a.defer(c, 2), "a claim was not returned to the queue"))
    seen
  }

  private def observe(x: Doors, k: Keys): Obs = {
    val out = Vector.newBuilder[(String, Answer)]
    def put(label: String)(work: => Any): Unit = out += label -> ans(work)
    val user = UserInfo(owner, "owner", List(Scope.Read))
    val ia = AccountFixtures.session(x.auth, owner)._2
    def jobs(r: ActivityJobsResult): ActivityJobsResult = r.copy(observedAt = "", jobs = r.jobs.map(_.copy(leaseExpiresAt = None, leaseActive = false)))
    def page(scope: ActivityJobScope) = ActivityJobsQuery(None, scope, "", ActivityJobSort.JobId, SortDirection.Asc, None, 50)
    Vector("a", "b", "c").foreach(r => put(s"statuses $r")(x.archive.statuses(r, 0, 100)))
    put("activity summary")(x.activity.summary(user, ActivityQuery("", ActivityCollectorSort.CollectorId, SortDirection.Asc, None, 50)).copy(observedAt = ""))
    Vector(ActivityJobScope.Current, ActivityJobScope.Historical, ActivityJobScope.All).foreach(scope => put(s"activity jobs $scope")(jobs(x.activity.jobs(owner, page(scope)))))
    put("claim order summary")(x.activity.claimOrderSummary(user).copy(observedAt = ""))
    put("claim order jobs")(x.activity.claimOrderJobs(owner, ActivityClaimOrderJobsQuery(page(ActivityJobScope.All), None)).pipe(r => (jobs(r.page), r.claimOrder, r.jobs.map(j => (j.jobId, j.bulk, j.ahead)))))
    put("collector status")(x.collectors.status(owner).map(_._1))
    put("collector stale acknowledgment")(x.collectors.update(owner, report.copy(sequence = k.sequence - 1), Instant.now()))
    put("collector repeated sequence")(x.collectors.update(owner, report.copy(sequence = k.sequence), Instant.now()))
    put("rebuild status")(x.reindex.status(owner, k.rebuildId))
    put("rebuild replay")(x.reindex(owner, k.rebuildId, k.plan.targetProfile, k.plan.selectionHash, true))
    put("rebuild under another selection")(x.reindex(owner, k.rebuildId, k.plan.targetProfile, Wire.hash("another selection"), true))
    put("mass retry replay")(x.auth.mutate(ia, k.massEnvelope))
    out.result()
  }

  /** What a session's jobs are, by revision, once a serving has ended. */
  private def jobsOf(x: Doors, session: UUID): Vector[(Int, Any, Int)] =
    x.archive.statuses(owner, 0, 100).jobs.filter(_.sessionId == session).map(j => (j.revision, j.state, j.attempts)).sortBy(_._1).toVector

  private val sealedKinds = Vector(Kind.Job, Kind.Collector, Kind.CohortRequest, Kind.CohortMember, Kind.Checkpoint, Kind.Attempt, Kind.Partial, Kind.ActiveChain)

  database.test("a real PostgreSQL job queue, its collectors and its deferred run are answered and worked by the served MongoDB") { mongo =>
    inWorld(mongo, c => c.copy(indexingPolicy = c.indexingPolicy.copy(allowOptIn = true, allowOptOut = true))) { w =>
      val pg = pgDoors(w.db, w.config)
      val ia = AccountFixtures.session(pg.auth, owner)._2
      val keys = history(pg, ia)
      val before = observe(pg, keys)
      val first = claims(pg, keys)
      val second = claims(pg, keys)
      assert(first.nonEmpty, "PostgreSQL claimed nothing")
      assertEquals(second.map(_._2), first.map(_._2), "PostgreSQL's claim order moved between two claims that were given back")
      val expected = observe(pg, keys)
      w.migrate()
      w.sections("the sealed manifest holds the kinds of work")(w.requireSealed(sealedKinds*))
      var imported = Map.empty[String, Shapes]
      var inflight: Option[(UUID, Claim, UUID)] = None
      var firstHandle = Option.empty[Doors]
      var restarted = Vector.empty[(Int, Any, Int)]
      var stale = Vector.empty[Answer]
      serve(w, w.config) { p =>
        val x = mongoDoors(p, w.config)
        firstHandle = Some(x)
        imported = shapes(w.mongo, product)
        w.sections("jobs, activity, claim order, collectors, rebuild and mass-retry membership answer as PostgreSQL's did")(sameObs("first serving", expected, observe(x, keys)))
        w.sections("the owner's claims come in PostgreSQL's order with its decisions about the deferred run")(sameText("claims", second.map(_._2), claims(x, keys).map(_._2)))
        w.sections("a new report of a collector is accepted and a stale one is not") {
          assertEquals(x.collectors.update(owner, report.copy(sequence = keys.sequence + 1), Instant.now()).accepted, keys.newAck.accepted)
          assertEquals(x.collectors.update(owner, report.copy(sequence = keys.sequence + 1), Instant.now()).accepted, false)
        }
        // Work in flight: a session's job claimed and left, then superseded by a newer revision.
        w.sections("a claim is left in flight beside a newer revision") {
          val fresh = UploadFixtures.source()
          val c1 = UploadFixtures.header(1) ++ UploadFixtures.pi("f1", "s", "user", "in flight", 1)
          val r1 = x.archive.ingest(owner, UploadFixtures.request(fresh, 0, c1))
          val claim = claimFor(x.archive, r1.sessionId)
          val r2 = x.archive.ingest(owner, UploadFixtures.request(fresh, 1, c1 ++ UploadFixtures.pi("f2", "f1", "assistant", "superseding", 2)))
          inflight = Some((r1.sessionId, claim, r2.jobId))
        }
      }
      serve(w, w.config) { p =>
        val x = mongoDoors(p, w.config)
        val (session, claim, next) = inflight.getOrElse(throw new AssertionError("no claim was left in flight"))
        w.sections("after a restart: a real write through the second handle only") {
          val before = jobsOf(x, session)
          val total = x.archive.statuses(owner, 0, 100).total
          println(s"  imported, after the restart: ${before.mkString(", ")}")
          restarted = before
          stale = Vector(ans(x.archive.progress(claim, 1, 2)), ans(x.archive.renew(claim, 300)), ans(x.archive.defer(claim, 2)))
          println(s"  imported, the old claim: ${stale.mkString(", ")}")
          val late = Try(firstHandle.get.archive.ingest(owner, UploadFixtures.request(UploadFixtures.source(), 0, UploadFixtures.header(1) ++ UploadFixtures.pi("late", "s", "user", "through the released handle", 1))))
          println(s"  a write through the released first handle: ${late.fold(e => e.getClass.getSimpleName, _ => "took effect")}")
          assert(late.failed.toOption.exists(_.isInstanceOf[StorageFailure]), s"a write through the released first handle was not refused as a store failure: $late")
          assertEquals(jobsOf(x, session), before)
          assertEquals(x.archive.statuses(owner, 0, 100).total, total)
          val order = x.activity.claimOrderJobs(owner, ActivityClaimOrderJobsQuery(ActivityJobsQuery(None, ActivityJobScope.All, "", ActivityJobSort.JobId, SortDirection.Asc, None, 50), None)).jobs
          println(s"  imported, the superseding job of the session waits: ${order.filter(_.jobId == next).map(_.waiting).mkString}")
          // The imported deferred run, claimed on this acquisition: order, target epoch, window work and decision, the stored partial
          // and the accepted checkpoint are PostgreSQL's, as taken before the freeze (the claim's run and fence are this claim's own).
          val pgSessions = second.map(_._1).toSet
          sameText("claims on the second handle", second.map(_._2), claims(x, keys).filter(t => pgSessions(t._1)).map(_._2))
          val handle = p.worker.archive
          val current = claimFor(handle, keys.s1)
          assert(handle.publish(current, ManifestSearchAdapter.chunks(current, List(ManifestSearchAdapter.Piece("deferred run text", Nil, List(1.0, 0.0, 0.0))))), "the publication did not install")
          assertEquals(x.archive.session(owner, keys.s1).indexedRevision, Some(1))
        }
      }
      MongoFixture { f =>
        var control = (Vector.empty[(Int, Any, Int)], Vector.empty[Answer])
        var native = Map.empty[String, Shapes]
        var session = Option.empty[UUID]; var held = Option.empty[Claim]
        serveNative(w, f, w.config) { c =>
          w.sections("the same history through the native doors") {
            val own = history(c, AccountFixtures.session(c.auth, owner)._2)
            observe(c, own); claims(c, own); claims(c, own); observe(c, own)
          }
          native = shapes(f.db, product)
          w.sections("a claim left in flight beside a newer revision, through the native doors") {
            val fresh = UploadFixtures.source()
            val c1 = UploadFixtures.header(1) ++ UploadFixtures.pi("f1", "s", "user", "in flight", 1)
            val r1 = c.archive.ingest(owner, UploadFixtures.request(fresh, 0, c1))
            held = Some(claimFor(c.archive, r1.sessionId)); session = Some(r1.sessionId)
            c.archive.ingest(owner, UploadFixtures.request(fresh, 1, c1 ++ UploadFixtures.pi("f2", "f1", "assistant", "superseding", 2)))
          }
        }
        serveNative(w, f, w.config) { c =>
          w.sections("a native ordinary restart leaves the queue as the imported serving's restart did") {
            val claim = held.get
            control = (jobsOf(c, session.get), Vector(ans(c.archive.progress(claim, 1, 2)), ans(c.archive.renew(claim, 300)), ans(c.archive.defer(claim, 2))))
            println(s"  native, after the restart: ${control._1.mkString(", ")}; the old claim: ${control._2.mkString(", ")}")
            assertEquals(restarted, control._1)
            assertEquals(stale, control._2)
          }
        }
        w.sections("the stored rows of the import are those the native writers store, field by field") {
          println("  stored rows of the work kinds, imported / native:")
          explained(differences(imported, native), workReasons)
        }
      }
      w.sections.done()
    }
  }
  private val workReasons = Map(accountExclusion, epochIdentity, headCounter, sourceKey, requestDigest,
    "ch_jobs" -> (("values differ at [.targetEpoch]", "a native rebuild stamps a Queued job with the owner's new target epoch, PostgreSQL leaves it at the epoch of the queuing and the import carries PostgreSQL's; a claim stamps its own epoch from the owner's target (Claims.scala:148-149), and the claims above carry PostgreSQL's epochs")),
    "ch_ledger" -> (("values differ at [.input]", "an input hash binds the run and the revision binding, which each history generates (IndexCheckpoints.key, IndexCheckpoints.scala:262-265)")),
    "ch_work" -> (("values differ at [.input]", "an input hash binds the run and the revision binding, as above")),
    "ch_windows" -> (("values differ at [.partial.input]", "the partial's input hash binds the run and the revision binding, as above")),
    "ch_mutations" -> (("values differ at [.digest]", "the digest of a stored request, which carries the request id each history generates")),
    "ch_rebuilds" -> (("values differ at [.hash]", "the selection hash is over the owner's heads, which carry generated session ids")))
}

/** What stops a business write at a target that is not Complete, and what lets it pass at one that is. */
final class PostgresToMongoRehearsedGuardTest extends ServerSuite {
  // The owner's rule for a new case of this campaign: three times its largest completed time, rounded up to 15 s; set by
  // the coordinator. Its slower case (the Complete control) completed in 54.9, 56.4 and 52.8 s (host load 36, 30 and 32), on 15 December 2026.
  override val munitTimeout: Duration = 180.seconds
  import Rehearsed.*
  import MongoTransferWorkImportFixtures.report

  private val owner = "a"
  private type Image = (Vector[org.bson.BsonDocument], Vector[(String, String, org.bson.BsonDocument, Vector[org.bson.BsonDocument], Option[UUID], Vector[org.bson.BsonDocument])])
  /** The complete physical image of the database: catalogue, indexes, identities and every document. */
  private def image(db: TestDatabase): Image = {
    val observed = MongoInventory.read(db.endpoint, MongoLimits.production)
    (observed.headRows, observed.objects.map(o => (o.name, o.kind, o.options, o.indexes, o.uuid, db.rows(o.name))).sortBy(_._1))
  }
  private def codeOf(t: Throwable): Option[String] = Iterator.iterate(t)(_.getCause).takeWhile(_ != null).collectFirst { case d: DomainError => d.code }
  private def ordinary(w: World): MongoStorage =
    new MongoStorage(w.mongo.store(ServerSuite.Limits), w.config, IndexProfileCatalog.current(w.config), Limits.production, UnitSeam.none)

  /** A collector's report is a valid business write: its unit is entered before the owner is read, so that an early
    * `unauthorized` cannot be taken for the guard. At a target that is not Complete it is refused `transfer-reserved`, and the
    * target's head, catalogue, data and journal, and the source's standing, are as they were. */
  private def refused(w: World, label: String, standing: SourceStanding): Unit = {
    val before = image(w.mongo); val head = w.head
    assertEquals(intercept[DomainError](ordinary(w).collectors.update(owner, report, Instant.now())).code, "transfer-reserved", s"$label: the report")
    assertEquals(intercept[DomainError](ordinary(w).start(ArchiveDeclaration.of(w.config, IndexProfileCatalog.current(w.config)), _ => ())).code, "transfer-reserved", s"$label: the start")
    assert(image(w.mongo) == before && w.head == head, s"$label: the target moved")
    assertEquals(w.sourceNow(), standing)
    val served = Try(serve(w, w.config)(_ => ()))
    println(s"  $label: the dark launcher ${served.fold(e => s"refused, code ${codeOf(e)}", _ => "served")}")
    assert(served.isFailure, s"$label: the dark launcher served the target")
    assertEquals(served.failed.toOption.flatMap(codeOf), Some("transfer-reserved"), s"$label: the launcher's refusal")
    assert(image(w.mongo) == before && w.head == head, s"$label: the target moved after the launcher")
  }

  database.test("a business write at a Reserved target and at a Disabled one is refused transfer-reserved and moves nothing") { mongo =>
    inWorld(mongo) { w =>
      new PostgresArchive(w.db, w.config).ingest(owner, Product.snapshot())
      w.afterCommit = entry => if (entry.next.sequence.value >= 1) w.stop.set(true)
      val stopped = w.invoke("run")
      assertEquals(stopped.code, 1)
      w.stop.set(false); w.afterCommit = _ => ()
      val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
      assert(w.targetNow(Some(frozen)).standing.isInstanceOf[TargetStanding.Reserved], "the target is not Reserved")
      w.sections("Reserved")(refused(w, "reserved", SourceStanding.Frozen(frozen)))
      w.sections("cancelled to Disabled") {
        assertEquals(w.invoke("cancel").code, 0)
        assertEquals(w.sourceNow(), SourceStanding.Active(w.archive))
        assert(w.targetNow(Some(frozen)).standing.isInstanceOf[TargetStanding.Disabled], "the target is not Disabled")
        refused(w, "disabled", SourceStanding.Active(w.archive))
      }
      w.sections("the source admits a business write again") {
        val written = new PostgresArchive(w.db, w.config).ingest(owner, Product.snapshot())
        assertEquals(new PostgresArchive(w.db, w.config).session(owner, written.sessionId).id, written.sessionId)
      }
      w.sections.done()
    }
  }

  database.test("the same business write on a Complete import is accepted through the served launcher") { mongo =>
    inWorld(mongo) { w =>
      new PostgresArchive(w.db, w.config).ingest(owner, Product.snapshot())
      w.migrate()
      serve(w, w.config) { p =>
        w.sections("a report is accepted, its repeat is stale, a later one is accepted") {
          assert(p.collectors.update(owner, report, Instant.now()).accepted, "the report was refused")
          assertEquals(p.collectors.status(owner).map(_._1.collectorId), List(report.collectorId))
          assertEquals(p.collectors.update(owner, report, Instant.now()), CollectorProgressAck(report.sequence, false))
          assert(p.collectors.update(owner, report.copy(sequence = report.sequence + 1), Instant.now()).accepted)
        }
      }
      w.sections.done()
    }
  }
}

/** A completed import that retains an earlier width of the embedding space, served twice. */
final class PostgresToMongoRehearsedWidthTest extends ServerSuite {
  // The owner's rule for a new case of this campaign: three times its largest completed time, rounded up to 15 s; set by
  // the coordinator. Its one case completed in 73.3, 71.5 and 69.5 s (host load 30, 30 and 26), on 15 December 2026.
  override val munitTimeout: Duration = 225.seconds
  import Rehearsed.*

  private val owner = "a"
  private val earlierWidth = 4
  private def earlier(base: Config): Config = base.copy(embedding = base.embedding.copy(revision = "earlier width", dimensions = earlierWidth))

  private val annotator: ScriptedAnnotator = new ScriptedAnnotator {
    def annotate(owner: String, window: ProblemPassages.Window, previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
      import ProblemPassages.*
      Decision(window.fragments.zipWithIndex.map { (f, i) => Part(Point(i, 0), Point(i + 1, 0), false, "stems running run repeated", List("running")) })
    }
  }
  private def embedder(width: Int): Embedder = new Embedder {
    def documents(owner: String, text: List[String]): IO[List[List[Double]]] = IO(text.map(_ => List.tabulate(width)(i => if (i == 0) 1.0 else 0.0)))
    def query(owner: String, text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
  }

  /** What the registry holds: the latest change with the earlier profiles it keeps, the owners' targets, and how many spaces and
    * profiles are registered. */
  private final case class Registry(latest: Option[EmbeddingSpaceChange.Record], targets: Vector[(String, String, Long)], spaces: Int, profiles: Int)
  private def pgRegistry(db: Database): Registry = db.transaction { c =>
    Registry(EmbeddingSpaceChange.latest(c), Sql.rows(c, "SELECT owner,profile,epoch FROM ch_owner_targets")(r => (r.getString(1), r.getString(2), r.getLong(3))).toVector.sorted,
      Sql.rows(c, "SELECT id FROM ch_embedding_spaces")(_.getString(1)).size, Sql.rows(c, "SELECT profile FROM ch_index_profiles")(_.getString(1)).size)
  }
  private def mongoRegistry(m: TestDatabase): Registry = {
    val store = m.store(ServerSuite.Limits)
    val changes = store.read(unit => SpaceChanges.collection.in(unit).all(Query.all.sorted(StoredKeys.ascending)).map(SpaceChanges.decode))
    Registry(changes.lastOption.map(_._2), store.read(Targets.all).toVector.map((o, t) => (o, t.profile, t.epoch)).sorted, m.rows("ch_spaces").size, m.rows("ch_profiles").size)
  }

  /** The current selection as a door tells it: what the owner's claims find, each with the profile and target epoch it is stamped
    * with, given back. */
  private def selection(x: Doors): Vector[(UUID, Int, String, Long)] = {
    val a = x.archive
    val taken = Iterator.continually(a.claim(a.knownProfiles, ClaimScope.Owner(owner), 300)).take(8).takeWhile(_.nonEmpty).map(_.get).toVector
    taken.foreach(c => a.defer(c, 1))
    taken.map(c => (c.sessionId, c.revision, c.profile, c.targetEpoch))
  }

  private final case class Keys(session: UUID, view: ContentView)
  private def observe(x: Doors, k: Keys): Obs = {
    val out = Vector.newBuilder[(String, Answer)]
    def put(label: String)(work: => Any): Unit = out += label -> ans(work)
    Vector("a", "b").foreach { r =>
      put(s"session $r")(x.archive.session(r, k.session))
      put(s"readSession $r, default view")(x.archive.readSession(r, k.session, None))
      put(s"readSession $r, the earlier view")(x.archive.readSession(r, k.session, Some(k.view)))
      put(s"chunks $r, the earlier view")(x.archive.pageChunks(r, k.session, 0, 100, Some(k.view)))
      put(s"messages $r, the earlier view")(x.archive.messages(r, k.session, 0, 100, Some(k.view)))
    }
    put("raw")(x.raws.raw("a", k.session, None))
    put("job statuses")(x.archive.statuses("a", 0, 100))
    put("epochs")((x.epochs.security(), x.epochs.indexing()))
    out.result()
  }

  private def image(db: TestDatabase) = {
    val observed = MongoInventory.read(db.endpoint, MongoLimits.production)
    (observed.headRows, observed.objects.map(o => (o.name, o.kind, o.options, o.indexes, o.uuid, db.rows(o.name))).sortBy(_._1))
  }
  private def codeOf(t: Throwable): Option[String] = Iterator.iterate(t)(_.getCause).takeWhile(_ != null).collectFirst { case d: DomainError => d.code }

  database.test("a completed import that retains an earlier width of the embedding space is served twice, and its earlier content, registry and permitted earlier view are read as PostgreSQL read them") { mongo =>
    var first = Option.empty[(UUID, ContentView)]
    val prior: (Config => Config, (Config, Database) => Unit) = (earlier, (c, db) => {
      val pg = new PostgresArchive(db, c)
      val receipt = pg.ingest(owner, Product.snapshot())
      assert(ModelFixtures.worker(pg, annotator, embedder(earlierWidth), c, logstage.IzLogger()).once.unsafeRunSync(), "the worker of the earlier width did not run")
      val info = pg.session(owner, receipt.sessionId)
      assert(info.indexedRevision.contains(receipt.revision), "the earlier width published nothing")
      first = Some((receipt.sessionId, info.view))
    })
    inWorld(mongo, identity, Some(prior)) { w =>
      val (session, view) = first.getOrElse(throw new AssertionError("no earlier content"))
      assert(view.generationId.nonEmpty, "the earlier view names no generation")
      val keys = Keys(session, view)
      val pg = pgDoors(w.db, w.config)
      val currentProfile = IndexProfileCatalog.current(w.config).preferred.profile
      val earlierProfile = IndexProfileCatalog.current(earlier(w.config)).preferred.profile
      val chosen = selection(pg)
      val expected = observe(pg, keys)
      assert(chosen.nonEmpty && chosen.forall(_._3 == currentProfile) && currentProfile != earlierProfile, s"PostgreSQL's current selection is not the current profile: $chosen")
      val registry = pgRegistry(w.db)
      assert(registry.latest.exists(_.earlierProfiles > 0), "PostgreSQL retained no earlier profile")
      assert(registry.spaces == 2 && registry.profiles >= 2, s"PostgreSQL registered ${registry.spaces} spaces and ${registry.profiles} profiles")
      Vector("session a", "readSession a, the earlier view").foreach(l => println(s"  PostgreSQL answered '$l': ${get(expected, l).fold(c => s"refused $c", _ => "a value")}"))
      w.migrate()
      w.requireSealed(Kind.Adoption, Kind.Space, Kind.Profile, Kind.OwnerTarget, Kind.SpaceChange)
      var written = Vector.empty[(String, Answer)]
      var imported = Map.empty[String, Shapes]
      serve(w, w.config) { p =>
        val x = mongoDoors(p, w.config)
        imported = shapes(w.mongo, registryRows)
        w.sections("the registry, the owner targets and the retained earlier profile are PostgreSQL's")(assertEquals(mongoRegistry(w.mongo), registry))
        w.sections("current selection, earlier content and the permitted earlier view are read as PostgreSQL read them")(sameObs("first serving", expected, observe(x, keys)))
        w.sections("the current selection, told by the owner's claims, is PostgreSQL's profile and target epoch")(assertEquals(selection(x), chosen))
        written = observe(x, keys)
      }
      w.sections("a declaration of another width does not retarget the import") {
        val before = image(w.mongo)
        val wrong = w.config.copy(embedding = w.config.embedding.copy(revision = "a wrong declaration", dimensions = earlierWidth + 1))
        val refusal = Try(serve(w, wrong)(_ => ()))
        assert(refusal.isFailure, "a wrong declaration was served")
        assertEquals(refusal.failed.toOption.flatMap(codeOf), Some("config"))
        assert(image(w.mongo) == before, "a wrong declaration moved the import")
        assertEquals(mongoRegistry(w.mongo), registry)
      }
      serve(w, w.config) { p =>
        val x = mongoDoors(p, w.config)
        w.sections("the same declaration, after every resource closed, answers as before") {
          assertEquals(mongoRegistry(w.mongo), registry)
          sameObs("second serving", written, observe(x, keys))
        }
        w.sections("a write through the second handle queues work for the current profile and keeps the earlier view") {
          val info = x.archive.session(owner, session)
          val appended = x.archive.ingest(owner, UploadFixtures.request(info.source, info.revision, UploadFixtures.header(1) ++ UploadFixtures.pi("w1", "s", "user", "appended under the current width", 1)))
          assert(appended.revision > keys.view.revision, "no revision was appended")
          val later = selection(x)
          assert(later.exists(_._2 == appended.revision), s"the appended revision queued no claimable job: $later")
          assert(later.forall(t => t._3 == currentProfile && t._4 == chosen.head._4), s"a job is queued under another profile or target epoch: $later")
          assertEquals(ans(x.archive.messages(owner, session, 0, 100, Some(keys.view))), get(expected, "messages a, the earlier view"))
          assertEquals(mongoRegistry(w.mongo).latest, registry.latest)
        }
      }
      MongoFixture { f =>
        var native = Map.empty[String, Shapes]
        serveNative(w, f, earlier(w.config)) { c =>
          c.archive.ingest(owner, Product.snapshot())
          assert(ModelFixtures.worker(c.archive, annotator, embedder(earlierWidth), earlier(w.config), logstage.IzLogger()).once.unsafeRunSync(), "the worker of the earlier width did not run")
        }
        serveNative(w, f, w.config)(_ => native = shapes(f.db, registryRows))
        w.sections("the registry rows of the import are those two native starts of the same widths store, field by field") {
          println("  stored rows of the registry kinds, imported / native:")
          explained(differences(imported, native), widthReasons)
        }
      }
      w.sections.done()
    }
  }
  private val registryRows: String => Boolean = Set("ch_spaces", "ch_profiles", "ch_targets", SpaceChanges.collection.name)
  private val widthReasons = Map(SpaceChanges.collection.name -> (("values differ at [._id]",
    "the native id of a change is max(write head, highest id)+1 (SpaceChangeDocs.append, SpaceChangeDocs.scala:72-79), the import keeps PostgreSQL's change id; both are read as an order")))
}
