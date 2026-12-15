package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.api.{ContentView, SearchFilter, SearchMode, SearchQuery, SearchResult}
import chronicle.storage.mongodb.MongoOwnedRoleFixture.{Principal, Privilege}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport
import io.circe.Json
import java.io.{ByteArrayOutputStream, OutputStream, PrintStream}
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.mongodb.{MongoEndpoint, MongoLimits, MongoLogin, MongoStore}
import ponygirls.retrieval.EmbeddingManifest
import ponygirls.runtime.DatabaseWait
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The operator command of the store transfer, run through the shipped registry from a real owned PostgreSQL archive that
  * holds a published session into a database of a MongoDB server that ENFORCES access ([[MongoOwnedRoleFixture]]: a key
  * file and `--auth`, a private replica set this class owns; it refuses a client without a login before any case runs). The
  * command connects as the case's principal, a user of the deployment's `admin` database with a role the fixture's
  * administrator made, and as nobody stronger; the administrator arranges, changes a role between two commands and reads
  * back what the target holds.
  *
  * What is said about the source is read from PostgreSQL through fresh handles, what is said about the target through the
  * administrator or through the product's own reads as the principal, and the command's lines only tell which invocation ended
  * how. A refusal is told by its code. No password, user name or key is printed: a case compares booleans
  * ([[MongoOwnedRoleFixture.exposes]]) over what the command and the serving wrote.
  *
  * `Main.run migrate-store` is not run to its end here: its scratch check walks the ancestry from `/`, which the build sandbox
  * of this lane does not trust. */
final class PostgresToMongoLoginTargetTest extends munit.FunSuite {
  // Seven cases; the slowest, the documented principal's transfer of a published archive with its two servings, completed in
  // 92.7 s at a host load of 25 to 26 (the merged tree) and in 85.7 s at 54 to 28.5 (the unit's run), on 15 December 2026;
  // the others 1.0 to 90.2 s. Three times the largest, rounded up to 15 s (Q626). Set by the coordinator.
  override val munitTimeout = 285.seconds

  private val owned = new Fixture[MongoOwnedRoleFixture]("owned MongoDB with authentication enforced") {
    private var held: MongoOwnedRoleFixture = null
    def apply(): MongoOwnedRoleFixture = held
    override def beforeAll(): Unit = { held = MongoOwnedRoleFixture.start() }
    override def afterAll(): Unit = if (held != null) held.close()
  }
  override def munitFixtures = List(owned)
  private def server: MongoOwnedRoleFixture = owned()

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def same(obtained: Any, expected: Any, clue: => Any = ""): Unit = assertEquals[Any, Any](obtained, expected, clue)
  private def loadavg: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = loadavg; val started = System.nanoTime()
    try body finally println(f"login target case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $loadavg")
  }

  /** What the documented principal holds (the operator page): the built-in roles of the target database, and no privilege beside them. */
  private val documented = List("readWrite", "dbAdmin")
  /** The documented principal's privileges, as the server's own roles hold them, for the principal that a case reshapes. */
  private def documentedPrincipal(database: String): Principal = server.principal(database, documented, Nil)

  /** What a principal of case 2 holds: the actions that the import and the serving were seen to issue (`.local/mt1/STATEMENTS.md`,
    * mapped from the operations the server's own log showed), on every collection of the target database and no built-in role.
    * It is this case's input, never an assertion. */
  private val seenActions = List("find", "insert", "update", "remove", "createCollection", "createIndex", "listCollections", "listIndexes")
  /** What a principal that is refused in the middle of the import holds: the same, but `remove`. */
  private val withoutRemove = seenActions.filterNot(_ == "remove")
  /** A principal that can read and cannot write. */
  private val readOnlyActions = List("find", "listCollections", "listIndexes")

  private val Steps = List("Inspect", "Freeze", "Seal", "Preflight", "Reserve", "Copy", "Link", "Fill", "Readback", "Verify", "Retire", "Complete")

  private final case class Ran(code: Int, out: List[String], err: List[String]) {
    def text: String = (out ++ err).mkString("\n")
    private def refusedLine: List[String] = err.find(_.contains(" refused code=")).toList.flatMap(_.split(" ").toList)
    def refusal: Option[String] = refusedLine.find(_.startsWith("code=")).map(_.drop("code=".length))
    def unknown: Boolean = err.exists(_.contains("status=unknown"))
    def phase: Option[String] = err.flatMap(_.split(" phase=").lift(1)).lastOption.map(_.takeWhile(_ != '('))
  }
  private def phasesOf(ran: Ran): List[String] = ran.err.flatMap(_.split(" phase=").lift(1)).map(_.takeWhile(_ != '(')).foldRight(List.empty[String]) {
    (phase, rest) => if (rest.headOption.contains(phase)) rest else phase :: rest
  }

  private final case class Facts(users: Vector[(String, Option[String], Boolean, Option[String])], targets: Vector[(String, String, Long)],
    security: Long, indexing: Long)
  private final case class Hit(session: UUID, pieces: List[UUID])

  private val summary = "stems running run repeated"
  private val annotator: ScriptedAnnotator = new ScriptedAnnotator {
    def annotate(owner: String, window: ProblemPassages.Window, previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
      import ProblemPassages.*
      Decision(window.fragments.zipWithIndex.map { (f, i) => Part(Point(i, 0), Point(i + 1, 0), false, summary, List("running")) })
    }
  }
  private val embedder: Embedder = new Embedder {
    def documents(owner: String, text: List[String]): IO[List[List[Double]]] = IO(text.map(_ => List(1.0, 0.0, 0.0)))
    def query(owner: String, text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
  }
  private val east = List(1.0, 0.0, 0.0)
  private val unfiltered = SearchFilter(None, None, None, None, Nil)
  private def lexicalQuery(word: String): SearchQuery = SearchQuery(word, SearchMode.Lexical, unfiltered, 10, 0)
  private val semanticQuery: SearchQuery = SearchQuery("", SearchMode.Semantic, unfiltered, 10, 0)
  private def hitsOf(result: SearchResult): List[Hit] = result.hits.map(h => Hit(h.session.id, h.chunks.map(_.id)))
  /** What a search door answers `reader` to the three queries of the published history. */
  private def answers(index: SearchIndex, reader: String): Vector[List[Hit]] = Vector(
    hitsOf(index.search(reader, lexicalQuery("archive"), None)),
    hitsOf(index.search(reader, lexicalQuery("quartz"), None)),
    hitsOf(index.search(reader, semanticQuery, Some(east))))

  /** What the source held before the command, read through the product's own doors: a session that the worker published and two
    * that the case publishes with chosen vectors, so that the order of a semantic answer is decided by the vectors alone. */
  private final case class Source(session: UUID, revision: Int, info: Any, view: Option[ContentView], messages: Any, raw: Any, baseline: Vector[List[Hit]], expected: Facts)

  private final class Tee(first: OutputStream, second: OutputStream) extends OutputStream {
    def write(byte: Int): Unit = { first.write(byte); second.write(byte) }
    override def write(bytes: Array[Byte], from: Int, length: Int): Unit = { first.write(bytes, from, length); second.write(bytes, from, length) }
    override def flush(): Unit = { first.flush(); second.flush() }
  }
  /** `work` and what the process wrote to its standard output and error meanwhile (still passed on). */
  private def captured[A](work: => A): (A, String) = {
    val kept = new ByteArrayOutputStream
    val (out, err) = (System.out, System.err)
    System.setOut(new PrintStream(new Tee(out, kept), true))
    System.setErr(new PrintStream(new Tee(err, kept), true))
    try { val done = work; (done, kept.toString("UTF-8")) } finally { System.setOut(out); System.setErr(err) }
  }

  private final class World(val database: String, val login: MongoLogin, val config: Config, val db: Database, val dir: Path) {
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    val archive: UUID = run(new PostgresTransferFence(db, TransferPairSupport.inputs(config, db).binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val stop = new AtomicBoolean(false)

    /** Where the target is and who asks: the login of the case, in the member the command reads. */
    val endpoint: MongoEndpoint = MongoEndpoint(server.url, database, Some(login))
    private def target: Json = Json.obj("url" -> Json.fromString(server.url), "database" -> Json.fromString(database),
      "user" -> Json.fromString(login.user), "passwordFile" -> Json.fromString(login.passwordFile.toString), "authSource" -> Json.fromString(login.source))
    def json: Json = TransferCommandTestInputs.put(TransferCommandTestInputs.settings(config, archive, scratch), "mongodb", target)
    private def spec(mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, id)), json)
    val authority: TransferCommandBindings.Authority = run(TransferCommandBindings.source(spec("run")).use(s => IO.pure(s.authority)))
    /** The configuration exactly as the command resolved it from its file: the independent input of the start. */
    val resolved: Config = spec("run").source.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding), None))

    /** The production check of the scratch path from the filesystem root, where this fixture's ancestry passes it; where it does
      * not (an ancestor of the worktree that others can write), the private directory of this case is the pinned ancestor. */
    private val checkScratch: Path => Path = {
      val production = try { TransferCommandBindings.checkedScratch(scratch); true } catch { case TransferCommandConfig.Invalid(_) => false }
      if (production) TransferCommandBindings.checkedScratch else (p: Path) => TransferCommandBindings.checkedScratchWithin(dir, p)
    }

    def invoke(mode: String): Ran = {
      val path = dir.resolve("config.json")
      Files.writeString(path, json.noSpaces)
      val out, err = ListBuffer.empty[String]
      val started = System.nanoTime()
      val code = run(TransferCommand.execute(TransferCommandTestInputs.invocation(path.toString, mode, id), TransferCommand.shipped, IO(stop.get()),
        line => IO { out.synchronized { out += line }; () }, line => IO { err.synchronized { err += line }; () }, checkScratch))
      println(f"  command '$mode' exit ${code.code} in ${(System.nanoTime() - started) / 1e9}%.1f s (load $loadavg)")
      Ran(code.code, out.toList, err.toList)
    }

    private def fresh[A](read: PostgresTransferFence => IO[A]): A =
      Using.resource(new Database(config, IndexProfileCatalog.current(config)))(d => run(read(new PostgresTransferFence(d, authority.bindings))))
    def sourceNow(): SourceStanding = fresh(_.standing)

    def request(frozen: Option[Frozen]): TransferCommandBindings.NativeRequest =
      new TransferCommandBindings.NativeRequest(authority, archive, id, frozen, Bounds.Production)
    /** The target as the command's own observation tells it, through a handle opened as the principal after the command ended. */
    def targetNow(frozen: Option[Frozen]): TransferCommandBindings.ObservedTarget =
      run(MongoCommandEndpoint.inspect(endpoint, DatabaseWait.defaultBound, request(frozen)).use(IO.pure))
    def native[A](frozen: Option[Frozen])(use: StoreImport => IO[A]): A =
      run(MongoCommandEndpoint.open(endpoint, DatabaseWait.defaultBound, request(frozen)).use(n => use(n.importer)))

    private val owners: Vector[String] = config.users.map(_.id).sorted.toVector
    def pgFacts(): Facts = {
      val read = new PostgresAccountUnits(db).read(r => owners.map(u => (u, r.login(u), r.enabled(u), r.credential(u))))
      val targets = db.transaction(c => Sql.rows(c, "SELECT owner,profile,epoch FROM ch_owner_targets")(r => (r.getString(1), r.getString(2), r.getLong(3)))).toVector.sorted
      val epochs = new PostgresEpochs(db)
      Facts(read, targets, epochs.security(), epochs.indexing())
    }
    private def usersOf(storage: MongoStorage) = storage.accounts.read(r => owners.map(u => (u, r.login(u), r.enabled(u), r.credential(u))))
    /** What the target answers about users, owner targets and epochs, read as the principal through a handle of its own. */
    def mongoFacts(): Facts = Using.resource(MongoStore.open(endpoint, MongoLimits.production, "chronicle-test-login-target")) { store =>
      val ordinary = new MongoStorage(store, config, IndexProfileCatalog.current(config), Limits.production, UnitSeam.none)
      val targets = store.read(Targets.all).toVector.map((owner, t) => (owner, t.profile, t.epoch)).sorted
      Facts(usersOf(ordinary), targets, ordinary.security(), ordinary.indexing())
    }

    /** The terminal decision as the two databases hold it: the source's Retired and the target's Complete, which agree. */
    def decision(): (Retirement, Complete) = {
      val SourceStanding.Retired(r) = sourceNow(): @unchecked
      val TargetStanding.Complete(c) = targetNow(Some(r.reservation.frozen)).standing: @unchecked
      same(c.retirement, r)
      same(c.verified, r.verified)
      (r, c)
    }

    /** What the principal's own launcher serves: the selection carries the login, the product's launcher observes, resolves and
      * serves; `use` reads and writes through the handle, and the handle is released when it ends. */
    def serve[A](use: MongoStorage => A): A = {
      val selected = NativeStoreSettings.Mongo(endpoint, DatabaseWait.defaultBound, NativeStoreSettings.Placement.InStore)
      val observed = run(MongoSelectedStore.launch(selected).waited.use(identity))
      val resolution = EmbeddingResolution.declared(resolved, observed.saved)
      run(observed.resolve(resolution).serving(resolved, EmbeddingIdentity.declared(resolution, _ => ())).start.use(started =>
        IO.blocking(use(started.value.asInstanceOf[MongoSelectedStore].storage))))
    }

    /** The collections of the target and how many documents each holds, as the administrator sees them. */
    def held: List[(String, Long)] = server.collections(database).toList.sorted.map(c => c -> server.documents(database, c))

    /** No line names a secret of the fixture, a location or the target's address. */
    def sanitized(ran: Ran*): Unit = ran.foreach { r =>
      assert(!server.exposes(r.text) && !r.text.contains(scratch.toString) && !r.text.contains(server.url), "the lines name a secret or a location")
    }
  }

  private def inWorld[A](database: String, login: MongoLogin)(use: World => A): A =
    TransferPairSupport.postgres { config =>
      TransferPairSupport.started(config) { db =>
        val parent = Files.createDirectories(TransferCommandTestInputs.path.resolve("tr1").resolve("scratch"))
        val dir = Files.createTempDirectory(parent, "login-target-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        try use(new World(database, login, config, db, dir))
        finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
      }
    }
  private def loginOf(principal: Principal): MongoLogin = MongoLogin(principal.user, principal.passwordFile, principal.source)

  /** The source's history, through the product's own doors, with its published session. */
  private def published(w: World): Source = {
    val pg = new PostgresArchive(w.db, w.config)
    val receipt = pg.ingest("a", Product.snapshot())
    assert(ModelFixtures.worker(pg, annotator, embedder, w.config, logstage.IzLogger()).once.unsafeRunSync())
    val info = pg.session("a", receipt.sessionId)
    assert(info.indexedRevision.contains(receipt.revision), "the worker did not publish the revision")
    val view = Some(ContentView(receipt.revision, None))
    def publish(text: String, vector: List[Double]): UUID = {
      val ingested = pg.ingest("a", ManifestSearchAdapter.namedPieces(Product.snapshot(), List(text)))
      val taken = pg.claim(Set(w.config.profile), ClaimScope.Owner("a"), 300).getOrElse(throw new AssertionError("no claim for the session"))
      same(taken.sessionId, ingested.sessionId)
      assert(pg.publish(taken, ManifestSearchAdapter.chunks(taken, List(ManifestSearchAdapter.Piece(text, Nil, vector)))), "the publication did not install")
      ingested.sessionId
    }
    publish("quartz lantern", List(1.0, 1.0, 0.0))
    publish("marble harbour", List(1.0, 3.0, 0.0))
    val baseline = answers(new PostgresSearch(w.db, pg, w.config), "a")
    assert(baseline.forall(_.nonEmpty) && baseline.forall(_.forall(_.pieces.nonEmpty)), "the source's search answers hold no hit with a piece")
    Source(receipt.sessionId, receipt.revision, info, view, pg.messages("a", receipt.sessionId, 0, 100, view), pg.raw("a", receipt.sessionId, Some(receipt.revision)), baseline, w.pgFacts())
  }

  /** What a serving of the target must read of the source's history, through the started handle. */
  private def readsHistory(storage: MongoStorage, w: World, source: Source): Unit = {
    same(storage.session("a", source.session), source.info)
    same(storage.messages("a", source.session, 0, 100, source.view), source.messages)
    same(storage.raws(4096).raw("a", source.session, Some(source.revision)), source.raw)
    same(answers(storage, "a"), source.baseline)
    same(answers(storage, "b"), Vector.fill(3)(List.empty[Hit]))
    val owners = w.config.users.map(_.id).sorted.toVector
    same(storage.accounts.read(r => owners.map(u => (u, r.login(u), r.enabled(u), r.credential(u)))), source.expected.users)
    same((storage.security(), storage.indexing()), (source.expected.security, source.expected.indexing))
  }

  /** An undisturbed run that must complete: the phases in their order, the decision as both databases hold it, the target's own
    * scan reproducing the sealed root, and the facts that PostgreSQL answered before the freeze. */
  private def completedRun(w: World, source: Source): (Ran, Retirement) = {
    val done = w.invoke("run")
    same(done.code, 0, done.text)
    same(done.out.size, 1)
    same(phasesOf(done), Steps)
    val (r, _) = w.decision()
    assert(done.out.head.contains(r.reservation.root.hex))
    val scanned = w.native(Some(r.reservation.frozen))(_.exporting(Bounds.Production)(ExportView.scan(_, Bounds.Production)))
    same(scanned.root, r.reservation.root)
    println(s"  the target holds: ${scanned.kinds.filter(_.count > 0).map(k => s"${k.kind}=${k.count}").mkString(" ")}")
    same(w.mongoFacts(), source.expected)
    same(w.pgFacts(), source.expected)
    (done, r)
  }

  private val uploaded = UploadFixtures.source()
  private val first = UploadFixtures.header(1) ++ UploadFixtures.pi("first", "s", "user", "base α", 1)
  private val second = first ++ UploadFixtures.pi("second", "first", "assistant", "extension β", 2)

  /** Serves the completed import twice through the launcher, each time releasing it: what the source held is read, and a write is
    * made and read back through each handle (the second extends what the first wrote). */
  private def servesTwice(w: World, source: Source): Unit = {
    val (written, firstMessages) = w.serve { storage =>
      readsHistory(storage, w, source)
      val receipt = storage.ingest("a", UploadFixtures.request(uploaded, 0, first))
      val messages = storage.messages("a", receipt.sessionId, 0, 100, Some(ContentView(receipt.revision, None)))
      same(storage.raws(4096).raw("a", receipt.sessionId, None).files.map(_.content), List(first.raw))
      (receipt, messages)
    }
    // The first serving is released; the decision is as the transfer left it.
    val (r, _) = w.decision()
    same(w.sourceNow(), SourceStanding.Retired(r))
    w.serve { storage =>
      readsHistory(storage, w, source)
      same(storage.raws(4096).raw("a", written.sessionId, None).files.map(_.content), List(first.raw))
      same(storage.messages("a", written.sessionId, 0, 100, Some(ContentView(written.revision, None))), firstMessages)
      val extended = storage.ingest("a", UploadFixtures.request(uploaded, 1, second))
      same((extended.sessionId, extended.revision), (written.sessionId, written.revision + 1))
      assertNotEquals[Any, Any](storage.messages("a", written.sessionId, 0, 100, Some(ContentView(extended.revision, None))), firstMessages)
      same(storage.raws(4096).raw("a", written.sessionId, None).files.map(_.content), List(second.raw))
    }
  }

  test("the documented principal completes a published archive's transfer into a database that enforces access; the successor serves under the same login, is released and serves again") {
    timed("documented principal") {
      val database = server.newDatabase()
      val principal = documentedPrincipal(database)
      inWorld(database, loginOf(principal)) { w =>
        val source = published(w)
        assert(w.held.isEmpty, "the database of the case is not empty before the command")
        val (done, output) = captured {
          val (ran, _) = completedRun(w, source)
          servesTwice(w, source)
          ran
        }
        // The same decision is told again by resume as the principal.
        val again = w.invoke("resume")
        same((again.code, again.out.size), (0, 1))
        val (r, _) = w.decision()
        assert(again.out.head.contains(r.reservation.root.hex))
        w.sanitized(done, again)
        assert(!server.exposes(output), "the command or the serving printed a credential")
        assert(server.exposes(s"line ${principal.user} end"), "the check does not know the principal")
      }
    }
  }

  // -- Case 2: what the import used ------------------------------------------------------------------------------------

  test("a principal that holds exactly the actions the import and the serving were seen to issue, on the database and as no built-in role, completes the transfer and serves") {
    timed("exact principal") {
      val database = server.newDatabase()
      val principal = server.principal(database, Nil, List(Privilege("", seenActions)))
      inWorld(database, loginOf(principal)) { w =>
        val source = published(w)
        val (done, _) = completedRun(w, source)
        servesTwice(w, source)
        w.sanitized(done)
      }
    }
  }

  // -- Case 3: a missing privilege -------------------------------------------------------------------------------------

  /** The command's answer, printed after the check that no line holds a secret (the lines name the invocation and its code only). */
  private def printed(label: String, ran: Ran, w: World): Unit = {
    w.sanitized(ran)
    println(s"  $label: exit ${ran.code} refusal=${ran.refusal} unknown=${ran.unknown} phase=${ran.phase} out=${ran.out.size} lines:")
    (ran.out ++ ran.err).filterNot(line => line.contains(" phase=") || line.contains(" sealed ")).foreach(line => println(s"    $line"))
  }

  test("a principal that can read and cannot write: nothing is frozen or written, and after the grant a run with the same identifier completes") {
    timed("missing privilege: run again") {
      val database = server.newDatabase()
      val principal = server.principal(database, Nil, List(Privilege("", readOnlyActions)))
      inWorld(database, loginOf(principal)) { w =>
        val source = published(w)
        val denied = w.invoke("run")
        printed("run without the privilege to write", denied, w)
        same(denied.code, 1)
        same(w.sourceNow(), SourceStanding.Active(w.archive))
        assert(w.held.isEmpty, "the denied run left something in the target")
        println(s"  the target after the denial holds: ${w.held}")

        server.reshape(principal, documented, Nil)
        val done = w.invoke("run")
        printed("run after the grant", done, w)
        same(done.code, 0, done.text)
        val (r, _) = w.decision()
        assert(done.out.head.contains(r.reservation.root.hex))
        same(w.mongoFacts(), source.expected)
        w.sanitized(denied, done)
      }
    }
  }

  test("a principal that cannot remove is refused in the middle of the import: the source stays Frozen, the target Reserved, and after the grant the exact resume completes") {
    timed("missing privilege mid-run: resume") {
      val database = server.newDatabase()
      val principal = server.principal(database, Nil, List(Privilege("", withoutRemove)))
      inWorld(database, loginOf(principal)) { w =>
        val source = published(w)
        val denied = w.invoke("run")
        printed("run without the privilege to remove", denied, w)
        same(denied.code, 1)
        val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
        assert(w.targetNow(Some(frozen)).standing.isInstanceOf[TargetStanding.Reserved], "the target is not Reserved")
        println(s"  the target after the denial holds ${w.held.size} collections")

        server.reshape(principal, documented, Nil)
        val resumed = w.invoke("resume")
        printed("resume after the grant", resumed, w)
        same(resumed.code, 0, resumed.text)
        val (r, _) = w.decision()
        same(r.reservation.frozen, frozen)
        assert(resumed.out.head.contains(r.reservation.root.hex))
        same(w.mongoFacts(), source.expected)
        w.sanitized(denied, resumed)
      }
    }
  }

  test("a principal that cannot remove is refused in the middle of the import: after the grant a cancel returns the source to Active and disables the target") {
    timed("missing privilege mid-run: cancel") {
      val database = server.newDatabase()
      val principal = server.principal(database, Nil, List(Privilege("", withoutRemove)))
      inWorld(database, loginOf(principal)) { w =>
        published(w)
        val denied = w.invoke("run")
        printed("run without the privilege to remove", denied, w)
        same(denied.code, 1)
        val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
        server.reshape(principal, documented, Nil)
        val cancelled = w.invoke("cancel")
        printed("cancel after the grant", cancelled, w)
        same(cancelled.code, 0, cancelled.text)
        same(w.sourceNow(), SourceStanding.Active(w.archive))
        val standing = w.native(Some(frozen))(_.standing(Some(w.id)))
        assert(standing.isInstanceOf[TargetStanding.Disabled], "the target is not Disabled")
        w.sanitized(denied, cancelled)
      }
    }
  }

  test("a principal that can read and cannot write: a cancel after the denial is refused by code and leaves the source Active, with and without the grant") {
    timed("missing privilege: cancel") {
      val database = server.newDatabase()
      val principal = server.principal(database, Nil, List(Privilege("", readOnlyActions)))
      inWorld(database, loginOf(principal)) { w =>
        published(w)
        val denied = w.invoke("run")
        printed("run without the privilege to write", denied, w)
        val refused = w.invoke("cancel")
        printed("cancel without the privilege to write", refused, w)
        same(w.sourceNow(), SourceStanding.Active(w.archive))
        server.reshape(principal, documented, Nil)
        val cancelled = w.invoke("cancel")
        printed("cancel after the grant", cancelled, w)
        for (ran <- List(refused, cancelled)) {
          same(ran.code, 1)
          assert(ran.refusal.exists(code => Refusal.values.exists(_.toString == code)) && !ran.unknown, s"the answer is not told by a code")
        }
        same(w.sourceNow(), SourceStanding.Active(w.archive))
        assert(w.held.isEmpty, "a cancel left something in the target")
        w.sanitized(denied, refused, cancelled)
      }
    }
  }

  // -- Case 4: a wrong password ----------------------------------------------------------------------------------------

  test("a wrong password: the source stays Active, nothing is frozen, the target is untouched and no line names a secret") {
    timed("wrong password") {
      val database = server.newDatabase()
      val principal = documentedPrincipal(database)
      val wrong = loginOf(principal).copy(passwordFile = server.strangerPasswordFile())
      inWorld(database, wrong) { w =>
        published(w)
        val ran = w.invoke("run")
        printed("run with a wrong password", ran, w)
        same(ran.code, 1)
        same(w.sourceNow(), SourceStanding.Active(w.archive))
        assert(w.held.isEmpty, "the target holds something after a refused login")
        assert(server.exposes(s"line ${principal.user} end"), "the check does not know the user")
      }
    }
  }
}
