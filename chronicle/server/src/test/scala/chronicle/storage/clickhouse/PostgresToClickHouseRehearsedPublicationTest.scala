package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.*
import chronicle.ProblemPassages.{Decision, Part, Point}
import chronicle.api.*
import chronicle.plugins.{StoreLaunch, StoreModules}
import chronicle.storage.transfer.*
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import chronicle.storage.transfer.{TransferPairSupport as Pair}
import distage.{Module, ModuleDef}
import java.nio.charset.StandardCharsets.UTF_8
import org.http4s.{Header, Method, Request, Uri}
import org.http4s.ember.client.EmberClientBuilder
import org.typelevel.ci.CIString
import java.nio.file.{Files, Path}
import java.time.Clock
import java.util.UUID
import java.util.concurrent.{CompletableFuture, CountDownLatch, ExecutionException}
import io.circe.{Json, JsonObject}
import ponygirls.auth.{IndexingChoice, IndexingPreferenceSql, IndexingService}
import ponygirls.clickhouse.Endpoint
import ponygirls.retrieval.{ManifestVectorForm, RetrievalLayout}
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** A real archive with published sessions, written through the PostgreSQL product, moved by the real unsliced
  * `migrate-store` command to an owned ClickHouse, started by the dark selected launcher and read through the product's own
  * doors: the shared search, the Archive door, the publication reads and the maintenance of the installed import. The
  * archive's embedding space keeps its default `text` form, so every installed piece is a half-form one. Each answer
  * of ClickHouse is compared with what PostgreSQL's own doors answered for the same archive, reader and request before the
  * freeze. A refusal is told by its type or code, never by its text. One transfer is made for the class and shared by its cases,
  * which run in the order they are written (what changes the store comes last). */
private[clickhouse] object Rehearsal {
  type Told = Either[String, Any]
  val NoFilter: SearchFilter = SearchFilter(None, None, None, None, Nil)
  def load: String = StoreCommand.load

  /** A refusal is told by its code; anything else is a failure of the case. */
  def told[A](work: => A): Told = try Right(work) catch {
    case e: DomainError => Left(s"domain:${e.code}")
    case e: StorageFailure => Left(s"storage:${e.failureClass}")
  }

  // ---- the models of the history: what a text means, and what the annotator says of a message ---------------------------------

  /** The vector of a text, as the model gives it (the quartz vector has a signed zero). A text `vec:x,y,z` is a vector of its own. The `text` space stores `half(unit(v))`. */
  object Model extends Embedder {
    def vector(text: String): List[Double] = {
      val t = text.toLowerCase
      if (t.startsWith("vec:")) t.drop(4).split(',').toList.map(_.toDouble)
      else if (t.contains("harbor")) List(0.9013, 0.2234, 0.0517)
      else if (t.contains("meadow")) List(0.0372, 0.8841, 0.3329)
      else if (t.contains("quartz")) List(-0.0, -0.4521, 0.8873)
      else List(0.4912, 0.5137, -0.5083)
    }
    def documents(owner: String, text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(vector))
    def query(owner: String, text: String): IO[List[Double]] = IO.pure(vector(text))
  }
  val embedder: Embedder = Model
  def half(x: Double): Double = java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x.toFloat)).toDouble
  /** What the source's `text` space stores of a vector: scaled to unit length in 8-byte floats, then each component rounded to half. */
  def stored(vector: List[Double]): List[Double] = { val norm = math.sqrt(vector.map(x => x * x).sum); vector.map(x => half(x / norm)) }
  def word(x: Double): Long = java.lang.Float.floatToRawIntBits(x.toFloat).toLong & 0xffffffffL

  /** A passage for each message `n<k>-<label>` (the label is its summary and its tag; none without one), Context for `c<k>`. */
  final class Notes extends ScriptedAnnotator {
    def annotate(owner: String, window: ProblemPassages.Window, previous: Option[ProblemPassages.Carry]): IO[Decision] = IO {
      var open = previous.nonEmpty
      val decision = Decision(window.fragments.zipWithIndex.map { (fragment, i) =>
        val (start, end) = (Point(i, 0), Point(i + 1, 0))
        val label = fragment.messageId.dropWhile(_ != '-').drop(1)
        fragment.messageId.head match {
          case 'c' => Part.context(start, end)
          case kind =>
            val continued = open && (kind != 'n' || fragment.byteStart > 0)
            open = true
            Part(start, end, continued, if (label.isEmpty) "observation" else label, if (label.isEmpty) Nil else List(label))
        }
      })
      ProblemPassages.validate(window, previous.nonEmpty, decision)
      decision
    }
  }

  // ---- the history, written through the PostgreSQL product ------------------------------------------------------------------------

  final case class Role(owner: String, id: UUID, producer: String)
  type Roles = Map[String, Role]

  /** The configuration of the rehearsal: five users, of which `z` is disabled. The default indexing choice is on while the history is
    * written and off at the freeze, at serving and for PostgreSQL's own answers, as in the pair of the dispatch. */
  def shaped(base: Config): Config = {
    val hash = base.users.head.passwordHashFile
    val users = List("a" -> true, "b" -> true, "c" -> true, "d" -> true, "z" -> false).map((id, on) => UserConfig(id, id, hash, on, false))
    val on = base.copy(users = users)
    on.copy(indexingPolicy = on.indexingPolicy.copy(defaultEnabled = true))
  }
  def off(config: Config): Config = config.copy(indexingPolicy = config.indexingPolicy.copy(defaultEnabled = false))

  def choose(db: Database, config: Config, user: String, choice: IndexingChoice): Unit =
    db.transaction(c => IndexingPreferenceSql.store(c, IndexingService.Chronicle, config.indexingPolicy).setChoice(user, choice))

  /** `reader` may read what `owner` shared: a group of the owner that the reader accepted. */
  def share(db: Database, owner: String, reader: String): Unit = {
    val mutations = new PostgresOwnerMutations(new PostgresAccountUnits(db))
    val id = UUID.nameUUIDFromBytes(s"$owner/$reader".getBytes(UTF_8)); val invitation = UUID.randomUUID()
    mutations.mutate(owner) { unit => if (!unit.owns(id)) unit.created(id, "shared"); unit.invited(invitation, id, reader) }
    mutations.mutate(reader) { unit => Check(unit.invitation(invitation).contains(id), "test", "sharing invitation missing"); unit.accepted(invitation, id) }
  }

  def ingest(archive: SessionArchive, owner: String, role: String, text: String, label: String, project: String, tags: List[String], context: Boolean = false): Role = {
    val id = if (context) "c0" else if (label.isEmpty) "n0" else s"n0-$label"
    val base = PublicationFixtures.request(List(PublicationFixtures.message(id, 0, text)))
    val request = base.copy(source = base.source.copy(producerSessionId = s"prod-$role"),
      metadata = base.metadata.copy(title = s"title $role", project = Some(project), tags = tags))
    Role(owner, archive.ingest(owner, request).sessionId, s"prod-$role")
  }
  def publish(worker: Worker): Unit = {
    var rounds = 0
    while (worker.once.unsafeRunSync()) { rounds += 1; assert(rounds < 64, "the worker did not settle") }
  }
  private def assert(ok: Boolean, clue: => String): Unit = munit.Assertions.assert(ok, clue)

  // ---- the doors: PostgreSQL's shared doors and the selected ClickHouse's, asked the same way ------------------------------------

  def queryVector(reader: String, text: String): IO[List[Double]] = IO.pure(Model.vector(text))

  private[clickhouse] final class Doors(val search: SearchIndex, val archive: ManifestArchiveDoor, val reads: SessionReads) {
    def hits(reader: String, q: SearchQuery, scope: SessionScope = SessionScope.none): SearchResult =
      search.search(reader, q, scope, if (q.mode == SearchMode.Lexical) None else Some(Model.vector(q.query)), ReadBudget.unrestricted)
    def facets(reader: String, f: SearchFilter, scope: SessionScope = SessionScope.none): FacetsResult = search.facets(reader, f, scope, ReadBudget.unrestricted)
    def tags(reader: String, q: TagSearchQuery): List[Facet] = search.tags(reader, q, ReadBudget.unrestricted)
    def table(reader: String, q: ArchiveQuery): ArchiveResult = { val plan = archive.planBrowse(reader, q); plan.execute(reader, TestApplication.embed(plan, queryVector).unsafeRunSync()) }
    def cards(reader: String, q: ArchiveQuery): ArchiveSearchResult = {
      val plan = archive.planSearch(reader, q, ReadBudget.unrestricted); plan.execute(reader, TestApplication.embed(plan, queryVector).unsafeRunSync())
    }
    def producer(reader: String, id: String): List[ProducerSession] = archive.producerSessions(reader, id, ReadBudget.unrestricted)
  }
  /** PostgreSQL's selected shared doors, built as its plugin builds them, over the default that the freeze and serving use. */
  private[clickhouse] def postgresDoors(db: Database, served: Config): Doors = {
    val archive = new PostgresArchive(db, served)
    val settings = SearchDoor.SharedIndex(ArchiveSearchPolicy.statementDeadlineMillis.millis, SearchDoor.Scan.Exact)
    new Doors(new PostgresManifestSearch(archive, settings, Clock.systemUTC()),
      new ManifestArchiveDoor(ManifestArchiveRanks.postgres(archive, served.indexingPolicy, settings, Clock.systemUTC()), new PostgresArchiveIndex(db, archive, served).producerSessions), archive)
  }

  /** The graph of the selected process with one more root, and the query model in place of the provider's embedder. */
  private[clickhouse] final class Root(val selected: ClickHouseSelectedStore, val auth: Auth, val archive: SessionArchive, val reads: SessionReads, val worker: WorkerArchive,
      val search: SearchIndex, val archiveIndex: ArchiveIndex, val app: Application, val maintenance: StorageMaintenance, val epochs: AccessEpochs) {
    def doors: Doors = new Doors(search, archiveIndex.asInstanceOf[ManifestArchiveDoor], reads)
    def identity(user: String): Identity = AccountFixtures.session(auth, user)._2
    def operation(user: String, operation: Operation): Result = app.operation(identity(user), ClientEnvelope(UUID.randomUUID(), operation)).unsafeRunSync()
  }
  val graph: Module = StoreModules.production.overriddenBy(new ModuleDef {
    make[Embedder].fromValue(embedder)
    make[Root]
  })
  private[clickhouse] def serve(path: String): cats.effect.Resource[IO, DarkStoreProcess.Running[Root]] =
    DarkStoreProcess.serve[Root](path, graph, false, EmbeddingIdentity.Watch.production, _ => IO.unit)
  /** The same process whose scheduled maintenance never takes a turn: for a case that reads what a publication left
    * behind and then drives the collection by hand, and that a scheduled pass in between would empty first. */
  private[clickhouse] def serveUnscheduled(path: String): cats.effect.Resource[IO, DarkStoreProcess.Running[Root]] =
    DarkStoreProcess.serve[Root](path, graph.overriddenBy(new ModuleDef {
      make[EpochMaintenance.Schedule].fromValue(EpochMaintenance.Schedule(EpochMaintenance.interval, _ => IO.never))
    }), false, EmbeddingIdentity.Watch.production, _ => IO.unit)

  // ---- one transfer for a class, held open on a thread of its own until the class ends -----------------------------------------------

  final class Hold[S](start: (S => Unit) => Unit) {
    private val ready = new CompletableFuture[S]
    private val done = new CountDownLatch(1)
    private val thread = new Thread(() => try start { state => ready.complete(state); done.await() } catch { case t: Throwable => ready.completeExceptionally(t); () }, "rehearsal")
    thread.start()
    def state: S = try ready.get() catch { case e: ExecutionException => throw e.getCause }
    def release(): Unit = { done.countDown(); thread.join() }
  }

  final case class Arranged[P](w: StoreCommand.World, f: ClickHouseFixture, path: String, planted: P, ran: StoreCommand.Ran,
      retirement: Retirement, complete: Complete, manifest: SealedManifest)

  /** The very importer that the command's adapter lent it, delegating every method; only the sealed manifest it is asked to admit is kept. */
  final class Capture(base: StoreImport, seen: java.util.concurrent.atomic.AtomicReference[SealedManifest]) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = IO(seen.set(manifest)) *> base.preflight(reservation, manifest, source)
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

  /** The PostgreSQL archive of `plant` (history and, before anything is frozen, PostgreSQL's answers); the real command moved it;
    * the selected launcher's configuration file for the same declaration; the target's own scan of what it holds. */
  def arrange[P](plant: (Config, Config, Database) => P)(publish: Arranged[P] => Unit): Unit = Pair.postgres { base =>
    val enabled = shaped(base); val served = off(enabled)
    Pair.started(served) { db =>
      val planted = plant(enabled, served, db)
      ClickHouseFixture { f => TransferCommandTestInputs.scratch { dir =>
        val w = new StoreCommand.World(served, db, f, dir)
        try configFile(ClickHouseSelectedFixture.settings(served), f.db.endpoint) { path =>
          val started = System.nanoTime()
          val seen = new java.util.concurrent.atomic.AtomicReference[SealedManifest]()
          val release = Release(None, Some(new Opener {
            def open(selected: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
              ClickHouseStoreCommandOpener.opener.open(selected, request).map(native => new Native(native.observed, new Capture(native.importer, seen)))
          }))
          val ran = w.invoke("run", via = release)
          if (ran.code != 0) diagnose(w, db)
          StoreCommand.same((ran.code, ran.out.size), (0, 1), ran.text)
          val (retirement, complete) = w.decision()
          w.sanitized(ran)
          val manifest = Option(seen.get()).getOrElse(throw new AssertionError("the command did not admit a sealed manifest"))
          println(f"  the unsliced command: ${(System.nanoTime() - started) / 1e9}%.1f s, load $load")
          publish(Arranged(w, f, path, planted, ran, retirement, complete, manifest))
        } finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).toVector).foreach(Files.delete)
      }}
    }
  }

  /** After a refusal of the command: what the frozen source holds of the search index, for the hand-over. */
  private def diagnose(w: StoreCommand.World, db: Database): Unit = w.sourceNow() match {
    case SourceStanding.Frozen(frozen) =>
      val fence = new PostgresTransferFence(db, w.inputs.binding)
      val folder = Files.createTempDirectory(w.dir, "diagnosis")
      PostgresTransferPreparation.open(fence, frozen, folder, db.profiles, false, None).use { r =>
        def drain(kind: Logical): IO[Vector[Record]] = {
          def loop(after: Option[Cursor], seen: Vector[Record]): IO[Vector[Record]] =
            r.page(kind, after, Pair.Wide).flatMap(p => p.next.fold(IO.pure(seen ++ p.records))(next => loop(Some(next), seen ++ p.records)))
          loop(None, Vector.empty)
        }
        r.prepareForSeal(Pair.Wide, Pair.Wide) *> List(Logical.IndexExpectation, Logical.IndexInstallation, Logical.IndexOmission).foldLeft(IO.unit) { (done, kind) =>
          done *> drain(kind).map(rows => rows.foreach(row => println(s"    diagnosis $kind: ${row.toString.take(600)}")))
        }
      }.unsafeRunSync()
    case _ => ()
  }

  /** The configuration file of the selected launcher for `config`, as the process reads it: the fixture's own rendering of the file, with the indexing default
    * that the import was made under (the rendering states none, and the launcher would read the deployment's default instead). */
  def configFile[A](config: Config, endpoint: Endpoint)(use: String => A): A = {
    val root = Iterator.iterate(Path.of("").toAbsolutePath)(_.getParent).takeWhile(_ != null).find(p => Files.isRegularFile(p.resolve("build.sbt"))).get.resolve(".local")
    Files.createDirectories(root)
    val dir = Files.createTempDirectory(root, "rc2-owned-")
    try {
      val section = Json.obj("url" -> Json.fromString(endpoint.uri.toString), "database" -> Json.fromString(endpoint.database), "user" -> Json.fromString(endpoint.user))
      val secret = endpoint.passwordFile.fold(section)(p => section.mapObject(_.add("passwordFile", Json.fromString(p.toString))))
      val shared = Json.obj("index" -> Json.fromString("shared"), "indexDeadlineMs" -> Json.fromLong(ArchiveSearchPolicy.statementDeadlineMillis))
      val input = IdentityCases.json(config, IdentityCases.declared(config)).mapObject { fields =>
        val indexing = fields("indexing").getOrElse(Json.obj()).deepMerge(Json.obj("defaultEnabled" -> Json.fromBoolean(config.indexingPolicy.defaultEnabled)))
        fields.add("indexing", indexing).add("storage", Json.fromString("clickhouse")).add("clickhouse", secret).add("search", shared)
      }
      use(Files.writeString(dir.resolve("chronicle.json"), input.noSpaces).toString)
    } finally Using.resource(Files.walk(dir))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  }

  def timed[A](name: String)(work: => A): A = {
    val before = load; val started = System.nanoTime()
    try work finally println(f"rehearsed case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }

  // ---- comparisons ---------------------------------------------------------------------------------------------------------------

  def plain(r: SearchResult): SearchResult = r.copy(hits = r.hits.map(h => h.copy(score = 0.0, chunks = h.chunks.map(_.copy(score = 0.0)))))
  /** What the two stores answer alike: a score and a cursor are each store's own (a cursor names its store's ranking and position). */
  def plainAny(answer: Any): Any = answer match {
    case r: SearchResult => plain(r)
    case r: ArchiveResult => r.copy(nextCursor = r.nextCursor.map(_ => "cursor"))
    case r: ArchiveSearchResult => r.copy(page = r.page.copy(nextCursor = r.page.nextCursor.map(_ => "cursor")))
    case r: SessionResult => r.copy(chunks = r.chunks.map(_.copy(score = 0.0)))
    case r: ChunksResult => r.copy(chunks = r.chunks.map(_.copy(score = 0.0)))
    case v: Vector[?] => v.map(plainAny)
    case l: List[?] => l.map(plainAny)
    case other => other
  }
  type Probes = Vector[(String, Doors => Any)]
  def on(ask: Doors => Any): Doors => Any = ask
  def observe(probes: Probes, doors: Doors): Vector[(String, Told)] = probes.map((label, ask) => label -> told(plainAny(ask(doors))))
  /** The probes of one group (by the prefix of their labels) asked of the selected import, compared with what PostgreSQL answered. */
  def compareGroup(names: Map[UUID, String], path: String, before: Vector[(String, Told)], probes: Probes, prefix: String): Unit = {
    val seen = serve(path).use(running => IO.blocking(observe(probes.filter(_._1.startsWith(prefix)), running.root.doors))).unsafeRunSync()
    requireSame(differences(names)(before.filter(_._1.startsWith(prefix)), seen))
  }
  def paged[A](read: Int => (List[A], Long)): List[A] = {
    val (first, total) = read(0)
    first ++ Iterator.iterate(100)(_ + 100).takeWhile(_ < total).flatMap(offset => read(offset)._1)
  }
  /** The reads of one session's publication: the view, the passages and their spans, the pieces, the messages, the position of a message and the context of the first piece. */
  def detail(id: UUID, label: String, reader: String, view: Option[ContentView], located: String = "n3-gamma"): Probes = {
    def read(d: Doors): ContentView = view.getOrElse(d.reads.session(reader, id).view)
    val passages: Doors => List[PassageInfo] = d => paged { offset => val x = d.reads.passages(reader, id, offset, 100, view); (x.passages, x.total) }
    Vector[(String, Doors => Any)](
      s"detail: session of $label, $reader" -> on(d => d.reads.readSession(reader, id, view)),
      s"detail: passages of $label, $reader" -> on(passages),
      s"detail: spans of the passages of $label, $reader" -> on(d => passages(d).map(p => paged { offset => val x = d.reads.passageSpans(reader, id, p.id, offset, 100, view); (x.spans, x.total) })),
      s"detail: pieces of $label, $reader" -> on(d => paged { offset => val x = d.reads.pageChunks(reader, id, offset, 100, view); (x.chunks, x.total.toLong) }),
      s"detail: messages of $label, $reader" -> on(d => paged { offset => val x = d.reads.messages(reader, id, offset, 100, view); (x.messages, x.total.toLong) }),
      s"detail: the position of $located in $label, $reader" -> on(d => d.reads.locateMessage(reader, id, read(d), located)),
      s"detail: the context of the first piece of $label, $reader" -> on(d => {
        val chunk = d.reads.pageChunks(reader, id, 0, 1, view).chunks.headOption.getOrElse(throw DomainError("test", "no piece"))
        d.reads.readMessageContext(reader, id, read(d), chunk.spans.head, 64, 64)
      }))
  }

  /** Every page of a read, from the first, by its own cursor. */
  def walk[A](first: ArchiveQuery, page: ArchiveQuery => A)(next: A => Option[String]): Vector[A] = {
    val out = Vector.newBuilder[A]; var q = first; var more = true; var n = 0
    while (more) {
      val r = page(q); out += r; n += 1
      munit.Assertions.assert(n < 16, "the cursor walk does not end")
      next(r) match { case Some(c) => q = q.copy(cursor = Some(c)); case None => more = false }
    }
    out.result()
  }
  def short(names: Map[UUID, String])(id: UUID): String = names.getOrElse(id, id.toString.take(8))
  def show(names: Map[UUID, String])(answer: Any): String = answer match {
    case r: SearchResult => s"hits ${r.hits.map(h => short(names)(h.session.id)).mkString("[", ",", "]")} total ${r.total} ${r.countScope} limit ${r.rankingLimit}"
    case r: FacetsResult => s"projects ${r.projects} branches ${r.branches} tags ${r.tags}"
    case other => other.toString.take(400)
  }
  /** The observations of both stores must be the same list of labels, and each answer equal; the differences are returned. */
  def differences(names: Map[UUID, String])(postgres: Vector[(String, Told)], clickhouse: Vector[(String, Told)]): Vector[String] = {
    munit.Assertions.assertEquals(clickhouse.map(_._1), postgres.map(_._1))
    postgres.zip(clickhouse).flatMap { case ((label, a), (_, b)) =>
      println(s"    $label: PostgreSQL ${a.fold(c => c, show(names))}; ClickHouse ${b.fold(c => c, show(names))}")
      Option.when(a != b)(s"$label\n      PostgreSQL: ${a.fold(c => c, show(names))}\n      ClickHouse: ${b.fold(c => c, show(names))}")
    }
  }
  def requireSame(found: Vector[String]): Unit = if (found.nonEmpty) munit.Assertions.fail(s"${found.size} answers differ from PostgreSQL's:\n" + found.mkString("\n"))
}

private[clickhouse] object RankingHistory {
  import Rehearsal.*

  /** The publication of a session without the preparation of its pieces, as a build before the preparation left it; the product's own
    * fill installs it afterwards (the attempt of that installation names the publication itself: its origin is the published fill). */
  def unprepared(db: Database, enabled: Config): PostgresArchive = new PostgresArchive(db, enabled) {
    override protected def piecesPreparationLane(lane: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = PiecesFillFixture.noPreparation(lane)
    override protected def installPreparedPieces(work: => Unit): Unit = ()
  }

  /** a1..a3 and m1 of `a`, b1 of `b`, c1 of `c` (held at the freeze: the owner has no choice and the default is off), d1 of `d`
    * (published without preparation and installed by the product's fill). m1 has a Context and no piece. a shares with b. */
  def plant(enabled: Config, served: Config, db: Database): (Roles, Vector[(String, Told)]) = {
    val archive = new PostgresArchive(db, enabled)
    val worker = ModelFixtures.worker(archive, new Notes, embedder, enabled, logstage.IzLogger())
    List("a", "b", "d").foreach(choose(db, enabled, _, IndexingChoice.Enable))
    val bare = unprepared(db, enabled)
    val d1 = ingest(bare, "d", "d1", "slate ember lantern", "", "gamma", List("red"))
    publish(ModelFixtures.worker(bare, new Notes, embedder, enabled, logstage.IzLogger()))
    val roles: Roles = Map("d1" -> d1,
      "a1" -> ingest(archive, "a", "a1", "harbor amber lantern", "harbor", "alpha", List("red")),
      "a2" -> ingest(archive, "a", "a2", "meadow amber lantern", "", "alpha", List("blue")),
      "a3" -> ingest(archive, "a", "a3", "quartz amber slate", "quartz", "beta", List("red", "blue")),
      "m1" -> ingest(archive, "a", "m1", "context amber", "", "beta", List("green"), context = true),
      "b1" -> ingest(archive, "b", "b1", "harbor meadow slate", "", "alpha", List("blue")),
      "c1" -> ingest(archive, "c", "c1", "harbor quartz lantern", "", "gamma", List("green")))
    publish(worker)
    val filled = archive.fillPieces(d1.id, 64)
    println(s"  the fill of d1: $filled")
    munit.Assertions.assertEquals(filled, PiecesFill.Outcome.Installed)
    share(db, "a", "b")
    val doors = postgresDoors(db, served)
    (roles, observe(roles, doors))
  }

  def lex(reader: String, text: String, scope: SessionScope = SessionScope.none, filter: SearchFilter = NoFilter, limit: Int = 10, offset: Int = 0): Doors => Any =
    _.hits(reader, SearchQuery(text, SearchMode.Lexical, filter, limit, offset), scope)
  def sem(reader: String, text: String, scope: SessionScope = SessionScope.none, filter: SearchFilter = NoFilter, limit: Int = 10, offset: Int = 0): Doors => Any =
    _.hits(reader, SearchQuery(text, SearchMode.Semantic, filter, limit, offset), scope)
  def hyb(reader: String, text: String, scope: SessionScope = SessionScope.none, filter: SearchFilter = NoFilter, limit: Int = 10, offset: Int = 0): Doors => Any =
    _.hits(reader, SearchQuery(text, SearchMode.Hybrid, filter, limit, offset), scope)
  def fac(reader: String, filter: SearchFilter = NoFilter, scope: SessionScope = SessionScope.none): Doors => Any = _.facets(reader, filter, scope)
  def tg(reader: String, query: String = "", after: Option[String] = None, scope: SessionScope = SessionScope.none): Doors => Any =
    _.tags(reader, TagSearchQuery(query, NoFilter, after, 100, scope))

  /** Every question that both stores answer, by the doors' own types. A score is not compared (the stores round and rank
    * their lexical and semantic legs by their own rule); ids, order, pieces, views, totals and scopes are. */
  def probes(r: Roles): Vector[(String, Doors => Any)] = {
    val ids = SessionScope(List(r("a2").id, r("a3").id), Nil)
    val producers = SessionScope(Nil, List(r("a3").producer, r("b1").producer))
    val unreadable = SessionScope(List(r("c1").id), Nil)
    Vector[(String, Doors => Any)](
      "lexical harbor, a" -> lex("a", "harbor"), "lexical harbor, b (shared)" -> lex("b", "harbor"), "lexical amber, b" -> lex("b", "amber"),
      "lexical empty text, b" -> lex("b", ""), "lexical harbor, c (held, no consent)" -> lex("c", "harbor"), "lexical slate, d (installed by the fill)" -> lex("d", "slate"),
      "lexical harbor, z (disabled)" -> lex("z", "harbor"),
      "semantic harbor, a" -> sem("a", "harbor"), "semantic harbor, b" -> sem("b", "harbor"), "semantic meadow, b" -> sem("b", "meadow"),
      "semantic quartz, b" -> sem("b", "quartz"), "semantic a rounding-sensitive vector, a" -> sem("a", "vec:0.3,0.1,0.95"), "semantic slate, d" -> sem("d", "slate"),
      "semantic harbor, c (held)" -> sem("c", "harbor"), "semantic harbor, z (disabled)" -> sem("z", "harbor"),
      "semantic harbor, b, page of two at 0" -> sem("b", "harbor", limit = 2), "semantic harbor, b, page of two at 2" -> sem("b", "harbor", limit = 2, offset = 2),
      "hybrid harbor lantern, b" -> hyb("b", "harbor lantern"), "hybrid amber, a" -> hyb("a", "amber"), "hybrid harbor, c (held)" -> hyb("c", "harbor"),
      "hybrid harbor, z (disabled)" -> hyb("z", "harbor"),
      "scope of two ids, lexical amber, b" -> lex("b", "amber", ids), "scope of two ids, semantic meadow, b" -> sem("b", "meadow", ids),
      "producer scope, hybrid harbor, b" -> hyb("b", "harbor", producers), "producer scope, semantic harbor, a (b1 is not a's)" -> sem("a", "harbor", producers),
      "scope naming an unreadable session, a" -> lex("a", "harbor", unreadable), "scope naming an unreadable session, semantic, a" -> sem("a", "harbor", unreadable),
      "project alpha, lexical amber, b" -> lex("b", "amber", filter = SearchFilter(Some("alpha"), None, None, None, Nil)),
      "tag red, semantic harbor, b" -> sem("b", "harbor", filter = SearchFilter(None, None, None, None, List("red"))),
      "tags red and blue, lexical amber, b" -> lex("b", "amber", filter = SearchFilter(None, None, None, None, List("red", "blue"))),
      "facets, a" -> fac("a"), "facets, b" -> fac("b"), "facets, c" -> fac("c"), "facets, d" -> fac("d"), "facets, z (disabled)" -> fac("z"),
      "facets of project alpha, b" -> fac("b", SearchFilter(Some("alpha"), None, None, None, Nil)), "facets within a scope, b" -> fac("b", NoFilter, ids),
      "tags, b" -> tg("b"), "tags matching 'ar', b" -> tg("b", "ar"), "tags after blue, b" -> tg("b", "", Some("blue")), "tags of a scope, b" -> tg("b", "", None, ids),
      "tags, a" -> tg("a"), "tags, z (disabled)" -> tg("z"))
  }
  def observe(r: Roles, doors: Doors): Vector[(String, Told)] =
    Rehearsal.observe(probes(r), doors)
}

/** One session whose second revision is omitted by a store that admits one piece (its pieces life is detached) and whose third extends it and is
  * published: an incremental child of the first publication, installed at an advanced life, which carries the first window's piece and replaces
  * the second window's. (A session whose second revision is published over the installed first one is refused by the importer: the hand-over
  * `1-republished-session-refused`.) Two neighbours with no piece, and a share from `a` to `b`. Four pieces and six links in all (the importer
  * admits six and seven). */
private[clickhouse] object LineageHistory {
  import Rehearsal.*
  import PublicationFixtures.message

  final case class Planted(roles: Roles, root: ContentView, child: ContentView, before: Vector[(String, Told)])

  def plant(enabled: Config, served: Config, db: Database): Planted = {
    val archive = new PostgresArchive(db, enabled)
    val small = new PostgresArchive(db, enabled) { override protected def piecesCountLimit: Int = 1 }
    val worker = ModelFixtures.worker(archive, new Notes, embedder, enabled, logstage.IzLogger())
    val limited = ModelFixtures.worker(small, new Notes, embedder, enabled, logstage.IzLogger())
    choose(db, enabled, "a", IndexingChoice.Enable); choose(db, enabled, "b", IndexingChoice.Enable)
    val padding = "\u0001" * (11 * ProblemPassages.maximumFragmentBytes)
    val first = List(message("n0-alpha", 0, "harbor alpha finding"), message("c1", 1, padding))
    val second = first :+ message("n2-beta", 2, "meadow beta finding")
    val third = second :+ message("n3-gamma", 3, "quartz gamma finding")
    val (id, source) = LivesHistory.put(archive, "a", "prod-l", first, None, "alpha", List("red"), Some("root title"))
    publish(worker)
    val root = archive.session("a", id).view
    LivesHistory.put(archive, "a", "prod-l", second, Some((id, source, 1)), "alpha", List("red"), Some("root title"))
    publish(limited)
    LivesHistory.put(archive, "a", "prod-l", third, Some((id, source, 2)), "alpha", List("red"), Some("child title"))
    publish(worker)
    val child = archive.session("a", id).view
    // A second ranked session of `a` (it answers a search for harbor beside the lineage session): the Cards cursors have a second row to continue to.
    val (ridge, _) = LivesHistory.put(archive, "a", "prod-r", List(message("r0-harbor", 0, "harbor ridge finding")), None, "alpha", List("red"))
    val roles: Roles = Map("l" -> Role("a", id, "prod-l"), "r" -> Role("a", ridge, "prod-r"),
      "n1" -> ingest(archive, "a", "n1", "alpha harbor note", "", "alpha", List("blue"), context = true),
      "n2" -> ingest(archive, "b", "n2", "meadow harbor slate", "", "beta", List("red"), context = true))
    publish(worker)
    share(db, "a", "b")
    // The child is a version of the root's lineage that carries some of its pieces and replaces the others.
    val later = archive.pageChunks("a", id, 0, 20, Some(child)).chunks.map(_.id).toSet
    val earlier = archive.pageChunks("a", id, 0, 20, Some(root)).chunks.map(_.id).toSet
    println(s"  pieces of the root ${earlier.size}, of the child ${later.size}, carried ${later.intersect(earlier).size}")
    munit.Assertions.assert(root.generationId.nonEmpty && child.generationId.nonEmpty && root != child && later.intersect(earlier).nonEmpty && later.intersect(earlier).size < later.size,
      "the history has no carried and replaced pieces")
    munit.Assertions.assertNotEquals(archive.readSession("a", id, Some(root)).session.metadata, archive.readSession("a", id, Some(child)).session.metadata)
    cursorsAreReal(postgresDoors(db, served))
    Planted(roles, root, child, observe(roles, root, child, postgresDoors(db, served)))
  }

  def aq(expression: String, sort: ArchiveSort = ArchiveSort.Title, direction: SortDirection = SortDirection.Asc, limit: Int = 10, relevance: Boolean = false,
      cursor: Option[String] = None): ArchiveQuery = ArchiveQuery(expression, sort, direction, cursor, limit, relevance)

  /** A request of the Archive: Table (the list) or Cards (the search with its evidence), by one reader. */
  final case class Shape(label: String, reader: String, query: ArchiveQuery, cards: Boolean) {
    def key: String = s"archive: ${if (cards) "cards" else "table"}, $label, $reader"
  }
  val hybrid = aq("mode:hybrid harbor", relevance = true)
  private val projects = aq("(project:alpha OR project:beta) mode:hybrid harbor", relevance = true)
  /** The Cards cursor that the refused-cursor probes borrow is a real one: the first one-row page of a ranked answer of two sessions or more carries a cursor, the
    * owner's own continuation is a second, different row, and the walk of the cursors has more than one page. Asked of PostgreSQL before the freeze and of the import. */
  def cursorsAreReal(d: Doors): Unit = {
    import munit.Assertions.*
    val one = hybrid.copy(limit = 1)
    val first = d.cards("a", one)
    assert(first.page.nextCursor.exists(_.nonEmpty), "the first Cards page of a ranked answer carries no cursor")
    val second = d.cards("a", one.copy(cursor = first.page.nextCursor))
    assertEquals(second.page.rows.size, 1)
    assertNotEquals(second.page.rows.head.head.id, first.page.rows.head.head.id)
    val pages = walk(one, q => d.cards("a", q))(_.page.nextCursor)
    assert(pages.size >= 2, s"the walk of the cursors has ${pages.size} page")
    assertEquals(pages.flatMap(_.page.rows.map(_.head.id)).distinct.size, pages.map(_.page.rows.size).sum, "a Cards row is repeated at a page boundary")
  }
  val shapes: Vector[Shape] = Vector(
    Shape("harbor, by title", "a", aq("harbor"), false), Shape("lexical harbor, newest first", "b", aq("mode:lexical harbor", ArchiveSort.LastTimestamp, SortDirection.Desc), false),
    Shape("hybrid harbor by relevance", "a", aq("mode:hybrid harbor", relevance = true), false), Shape("project:alpha tag:red", "a", aq("project:alpha tag:red"), false),
    Shape("tag:red OR tag:blue", "b", aq("tag:red OR tag:blue"), false), Shape("NOT tag:red", "b", aq("NOT tag:red"), false),
    Shape("harbor", "c", aq("harbor"), false), Shape("harbor", "z", aq("harbor"), false),
    Shape("lexical harbor (by statements)", "a", aq("mode:lexical harbor"), true), Shape("hybrid harbor, two ranked sessions", "a", hybrid, true),
    Shape("semantic harbor NOT meadow", "b", aq("mode:semantic harbor NOT meadow", relevance = true), true),
    Shape("(project:alpha OR project:beta) harbor", "b", projects, true),
    Shape("field-qualified alternatives", "a", aq("(tag:red OR tag:blue) mode:hybrid harbor", relevance = true), true),
    Shape("two words of one piece", "a", aq("mode:hybrid harbor alpha", relevance = true), true),
    Shape("the meaning of quartz", "a", aq("mode:semantic quartz", relevance = true), true),
    Shape("harbor", "c", aq("mode:hybrid harbor", relevance = true), true), Shape("harbor", "z", aq("mode:hybrid harbor", relevance = true), true))

  def probes(r: Roles, root: ContentView, child: ContentView): Probes = {
    val id = r("l").id
    def pages(label: String, reader: String, q: ArchiveQuery, cards: Boolean): Probes = Vector(s"archive: every page of ${if (cards) "cards" else "table"}, $label, $reader" ->
      on(d => if (cards) walk(q, p => d.cards(reader, p))(_.page.nextCursor) else walk(q, p => d.table(reader, p))(_.nextCursor)))
    Rehearsal.detail(id, "the root", "a", Some(root)) ++ Rehearsal.detail(id, "the child", "a", Some(child)) ++ Rehearsal.detail(id, "the current view", "a", None) ++
      Rehearsal.detail(id, "the child", "b", Some(child)) ++ Rehearsal.detail(id, "the child", "c", Some(child)) ++ Rehearsal.detail(id, "the child", "z", Some(child)) ++
      Vector[(String, Doors => Any)](
        "search: lexical harbor, a" -> RankingHistory.lex("a", "harbor"), "search: lexical harbor, b" -> RankingHistory.lex("b", "harbor"),
        "search: lexical beta, a (a replaced piece)" -> RankingHistory.lex("a", "beta"), "search: lexical alpha, a (a carried piece)" -> RankingHistory.lex("a", "alpha"),
        "search: lexical gamma, a (the child's own piece)" -> RankingHistory.lex("a", "gamma"),
        "search: semantic harbor, a" -> RankingHistory.sem("a", "harbor"), "search: semantic quartz, b" -> RankingHistory.sem("b", "quartz"),
        "search: hybrid harbor, b" -> RankingHistory.hyb("b", "harbor"), "search: hybrid meadow, a" -> RankingHistory.hyb("a", "meadow"),
        "search: hybrid harbor within the lineage session, b" -> RankingHistory.hyb("b", "harbor", SessionScope(List(id), Nil)),
        "search: semantic harbor within its producer id, b" -> RankingHistory.sem("b", "harbor", SessionScope(Nil, List("prod-l"))),
        "search: facets, a" -> RankingHistory.fac("a"), "search: facets, b" -> RankingHistory.fac("b"), "search: facets, c" -> RankingHistory.fac("c"),
        "search: facets of project alpha, b" -> RankingHistory.fac("b", SearchFilter(Some("alpha"), None, None, None, Nil)),
        "search: tags, a" -> RankingHistory.tg("a"), "search: tags, b" -> RankingHistory.tg("b"), "search: tags of the session, b" -> RankingHistory.tg("b", "", None, SessionScope(List(id), Nil)),
        "search: tags, z" -> RankingHistory.tg("z"),
        "archive: producer lookup, a" -> on(_.producer("a", "prod-l")), "archive: producer lookup, b (shared)" -> on(_.producer("b", "prod-l")),
        "archive: producer lookup, c (outsider)" -> on(_.producer("c", "prod-l")), "archive: producer lookup of an absent id, a" -> on(_.producer("a", "prod-absent"))) ++
      shapes.map(s => s.key -> on(d => if (s.cards) d.cards(s.reader, s.query) else d.table(s.reader, s.query))) ++
      pages("by title, one row a page", "a", aq("harbor", limit = 1), cards = false) ++ pages("hybrid harbor, one row a page", "b", hybrid.copy(limit = 1), cards = true) ++
      pages("project alternatives, one row a page", "b", projects.copy(limit = 1), cards = true) ++
      Vector[(String, Doors => Any)](
        "archive: a cursor of one expression used with another" -> on(d => d.cards("a", aq("mode:hybrid meadow", relevance = true, cursor = d.cards("a", hybrid.copy(limit = 1)).page.nextCursor))),
        "archive: a cursor of one reader used by another" -> on(d => d.cards("b", hybrid.copy(limit = 1, cursor = d.cards("a", hybrid.copy(limit = 1)).page.nextCursor))),
        "archive: a cursor of the clause route used by the table" -> on(d => d.table("a", aq("mode:hybrid harbor", relevance = true, limit = 1, cursor = d.cards("a", hybrid.copy(limit = 1)).page.nextCursor))))
  }
  def observe(r: Roles, root: ContentView, child: ContentView, doors: Doors): Vector[(String, Told)] = Rehearsal.observe(probes(r, root, child), doors)
}

final class PostgresToClickHouseRehearsedRankingTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time a run (the first case holds the transfer): 1,159.7 s, 887.7 s and 877.2 s
  // (host load 22 to 60). The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 3480.seconds
  import Rehearsal.*
  private type Planted = (Roles, Vector[(String, Told)])
  private var held: Hold[Arranged[Planted]] = null
  private def arranged: Arranged[Planted] = { assume(held != null, "the transfer case did not start"); held.state }
  override def afterAll(): Unit = try if (held != null) held.release() finally super.afterAll()
  private def names(a: Arranged[Planted]): Map[UUID, String] = a.planted._1.map((role, r) => r.id -> role)

  test("a PostgreSQL archive of published sessions in the text form moves by the unsliced command; the sealed manifest holds every kind of the history") {
    timed("transfer") {
      held = new Hold[Arranged[Planted]](publish => arrange(RankingHistory.plant)(publish))
      val a = held.state
      val counts = a.manifest.kinds.map(k => k.kind -> k.count).toMap
      println(s"  sealed kinds and counts: ${counts.filter(_._2 > 0).toList.sortBy(_._1.id).map((k, n) => s"${k.id} $k=$n").mkString(", ")}")
      assertEquals(a.manifest.root, a.retirement.reservation.root)
      assert(a.retirement.verified.readHead.generation < a.retirement.verified.verifiedHead.generation && a.retirement.verified.verifiedHead.generation < a.complete.head.generation)
      val wanted = List(Logical.User, Logical.Group, Logical.Member, Logical.Preference, Logical.Source, Logical.Revision, Logical.Message, Logical.Job,
        Logical.Generation, Logical.Passage, Logical.Span, Logical.Context, Logical.Piece, Logical.PieceLink, Logical.PublicationTag, Logical.LineageTag,
        Logical.IndexExpectation, Logical.IndexInstallation, Logical.IndexPiece, Logical.AdmissionAccount, Logical.AdmissionMember)
      assertEquals(wanted.filter(k => counts.getOrElse(k, 0L) == 0L), Nil)
    }
  }

  test("the text-form generations are marked as the importer writes them, and the stored half words are the source's, signed zero included") {
    timed("stored form") {
      val a = arranged
      val generations = a.f.engine().read(v => v.range(GenRow.kind.page()(None, 100)).map(GenRow.value)).unsafeRunSync()
      println(s"  generations: ${generations.map(g => s"${short(names(a))(g.source)}:${g.pieceForm}").sorted}")
      assert(generations.nonEmpty)
      val withPieces = generations.filter(_.pieces > 0)
      assertEquals(withPieces.map(_.pieceForm).distinct, Vector(ManifestVectorForm.Float16))
      val expected = List("harbor", "meadow", "quartz", "slate").map(t => stored(Model.vector(t)).map(word).toVector).toSet
      def storedIn(table: String): Vector[Vector[Long]] = a.f.db.rows(s"SELECT embedding FROM $table").map(_.wholes("embedding")).toVector
      val words = storedIn("retrieval_manifest_held_vectors")
      println(s"  stored vectors of the import: ${words.distinct.size} distinct of ${words.size}; the installed table holds ${storedIn("retrieval_manifest_vectors_3").size}")
      assert(words.size >= 5, "the import holds no stored vectors")
      assertEquals(words.filterNot(expected).distinct, Vector.empty[Vector[Long]])
      assertEquals(words.toSet, expected, "the stored words are not exactly those of the source's four vectors")
      assert(words.exists(_.contains(0x80000000L)), "the signed zero is not among the stored words")
    }
  }

  test("the shared search of the selected import answers what PostgreSQL's answered: lexical, semantic and hybrid, scopes, tags and facets, for the members, the outsider, the held owner and the disabled reader") {
    timed("search doors") {
      val a = arranged
      val seen = serve(a.path).use(running => IO.blocking(RankingHistory.observe(a.planted._1, running.root.doors))).unsafeRunSync()
      requireSame(differences(names(a))(a.planted._2, seen))
    }
  }

  test("the scores of a semantic answer are exact over the stored half values; the query is not rounded as PostgreSQL rounds it") {
    timed("exact scores") {
      val a = arranged
      def cosine(x: List[Double], y: List[Double]): Double = x.zip(y).map(_ * _).sum / (math.sqrt(x.map(v => v * v).sum) * math.sqrt(y.map(v => v * v).sum))
      val q = List(0.3, 0.1, 0.95)
      val unit = { val n = math.sqrt(q.map(v => v * v).sum); q.map(_ / n) }
      val result = serve(a.path).use(running => IO.blocking(running.root.doors.hits("b", SearchQuery("vec:0.3,0.1,0.95", SearchMode.Semantic, NoFilter, 10, 0)))).unsafeRunSync()
      assert(result.hits.nonEmpty)
      val differences = result.hits.map { h =>
        val values = stored(Model.vector(h.chunks.head.text))
        val exact = cosine(values, q.map(_.toFloat.toDouble))
        val rounded = cosine(values, unit.map(half))
        println(f"    ${short(names(a))(h.session.id)}: score ${h.score}%.12f, exact over the stored values $exact%.12f, with the query rounded as PostgreSQL rounds it $rounded%.12f")
        assertEqualsDouble(h.score, exact, 1e-9)
        math.abs(exact - rounded)
      }
      assert(differences.exists(_ > 1e-7), "the control does not tell the unrounded query from the rounded one")
    }
  }

  test("the MCP listener of the selected process answers search_sessions as PostgreSQL's door answered: lexical, semantic and hybrid, the same sessions in the same order, nothing of another reader's") {
    timed("mcp listener") {
      val a = arranged
      val ids = a.planted._1.map((role, r) => role -> r.id.toString)
      val before = a.planted._2.toMap
      val asked = Vector(("lexical harbor, b (shared)", "lexical", "harbor"), ("semantic meadow, b", "semantic", "meadow"), ("hybrid harbor lantern, b", "hybrid", "harbor lantern"))
      val seen = serve(a.path).use { running =>
        EmberClientBuilder.default[IO].build.use { client =>
          for {
            secret <- IO.blocking(running.root.auth.mutate(running.root.identity("b"), ClientEnvelope(UUID.randomUUID(), Operation.MintToken("rehearsal", List(Scope.Read)))) match {
              case Result.Token(token) => token.secret.get
              case other => fail(s"unexpected token response ${other.getClass.getName}")
            })
            answers <- asked.traverse { (label, mode, text) =>
              val body = io.circe.Json.obj("jsonrpc" -> io.circe.Json.fromString("2.0"), "id" -> io.circe.Json.fromInt(1), "method" -> io.circe.Json.fromString("tools/call"),
                "params" -> io.circe.Json.obj("name" -> io.circe.Json.fromString("search_sessions"), "arguments" -> io.circe.Json.obj("query" -> io.circe.Json.fromString(text), "mode" -> io.circe.Json.fromString(mode))))
              val headers = List("Origin" -> ClickHouseSelectedFixture.Origin, "Host" -> "127.0.0.1", "Content-Type" -> "application/json", "Accept" -> "application/json, text/event-stream",
                "Authorization" -> s"Bearer $secret", "Connection" -> "close")
              val request = Request[IO](Method.POST, Uri.unsafeFromString(s"http://127.0.0.1:${running.address.getPort}/mcp")).withEntity(body.noSpaces)
                .putHeaders(headers.map((key, value) => Header.Raw(CIString(key), value))*)
              client.run(request).use(response => response.as[String].map(text => (label, response.status.code, text)))
            }
          } yield answers
        }
      }.unsafeRunSync()
      seen.foreach { (label, status, text) =>
        val wanted = before(label).toOption.get.asInstanceOf[SearchResult].hits.map(h => h.session.id.toString)
        val positions = wanted.map(w => text.indexOf(w))
        println(s"    MCP $label: status $status; PostgreSQL's hits ${wanted.map(w => ids.find(_._2 == w).map(_._1).getOrElse(w))} found at $positions")
        assertEquals(status, 200, text.take(300))
        assert(positions.forall(_ >= 0) && positions == positions.sorted, s"the hits of PostgreSQL are not in the answer in its order: $positions")
        assertEquals(ids.values.filterNot(wanted.contains).filter(text.contains).toList, Nil)
      }
    }
  }
}

final class PostgresToClickHouseRehearsedLineageTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time a run (the first case holds the transfer): 854.5 s and 619.3 s
  // (host load 22 to 60). The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 2565.seconds
  import Rehearsal.*
  private type Planted = LineageHistory.Planted
  private var held: Hold[Arranged[Planted]] = null
  private def arranged: Arranged[Planted] = { assume(held != null, "the transfer case did not start"); held.state }
  override def afterAll(): Unit = try if (held != null) held.release() finally super.afterAll()
  private def names(a: Arranged[Planted]): Map[UUID, String] = a.planted.roles.map((role, r) => r.id -> role)
  private def probes(a: Arranged[Planted]): Probes = LineageHistory.probes(a.planted.roles, a.planted.root, a.planted.child)

  test("an archive with an incremental child moves by the unsliced command; the child's generation names its parent and the sealed manifest holds every kind of the history") {
    timed("transfer") {
      held = new Hold[Arranged[Planted]](publish => arrange(LineageHistory.plant)(publish))
      val a = held.state
      val counts = a.manifest.kinds.map(k => k.kind -> k.count).toMap
      println(s"  sealed kinds and counts: ${counts.filter(_._2 > 0).toList.sortBy(_._1.id).map((k, n) => s"${k.id} $k=$n").mkString(", ")}")
      assertEquals(a.manifest.root, a.retirement.reservation.root)
      val wanted = List(Logical.User, Logical.Group, Logical.Member, Logical.Preference, Logical.Source, Logical.Revision, Logical.Origin, Logical.Message, Logical.RecordKey,
        Logical.Job, Logical.Generation, Logical.Interval, Logical.Passage, Logical.Span, Logical.Context, Logical.Piece, Logical.PieceLink, Logical.PublicationTag,
        Logical.LineageTag, Logical.IndexExpectation, Logical.IndexInstallation, Logical.IndexPiece, Logical.AdmissionAccount, Logical.AdmissionMember)
      assertEquals(wanted.filter(k => counts.getOrElse(k, 0L) == 0L), Nil)
      assertEquals(List(Logical.TagDelta, Logical.StagedGeneration).map(k => counts.getOrElse(k, 0L)), List(0L, 0L))
      val id = a.planted.roles("l").id
      val generations = a.f.engine().read(v => v.range(GenRow.kind.page()(None, 100)).map(GenRow.value)).unsafeRunSync().filter(_.source == id).sortBy(_.revision)
      println(s"  generations of the lineage session: ${generations.map(g => (g.revision, g.version, g.parent.map(_.toString.take(8)), g.pieces, g.pieceForm))}")
      val byId = generations.map(g => g.id -> g).toMap
      val (rootGeneration, childGeneration) = (byId(a.planted.root.generationId.get), byId(a.planted.child.generationId.get))
      // The revisions chain: the second revision is the child of the root and the third the child of the second, one lineage throughout.
      val middle = generations.find(_.revision == rootGeneration.revision + 1).get
      assertEquals(middle.parent, Some(rootGeneration.id))
      assertEquals(childGeneration.parent, Some(middle.id))
      assertEquals(generations.map(_.lineage).distinct.size, 1)
    }
  }

  test("the publication reads of the selected import, pinned to the root, to the child and current, answer what PostgreSQL's answered: passages, spans, pieces, messages, a position and a context, for the owner, a member, an outsider and a disabled reader") {
    timed("publication detail") { val a = arranged; compareGroup(names(a), a.path, a.planted.before, probes(a), "detail: ") }
  }

  test("the shared search of the selected import over a lineage: carried and replaced pieces, scopes, tags and facets") {
    timed("search of a lineage") { val a = arranged; compareGroup(names(a), a.path, a.planted.before, probes(a), "search: ") }
  }

  test("the Archive door of the selected import: Table and Cards by statements and by clauses, field-qualified alternatives, one row a page by each store's own cursor, the cursors that are refused, a producer id, outsider and disabled readers") {
    timed("archive door") {
      val a = arranged
      serve(a.path).use(running => IO.blocking(LineageHistory.cursorsAreReal(running.root.doors))).unsafeRunSync()
      compareGroup(names(a), a.path, a.planted.before, probes(a), "archive: ")
    }
  }

  test("the operation boundary of the selected process answers what its door answers: Archive, ArchiveSearch, Search, ScopedSearch and Facets by browser identities; a disabled user has none") {
    timed("operation boundary") {
      val a = arranged
      val before = a.planted.before.toMap
      val id = a.planted.roles("l").id
      val query = SearchQuery("harbor", SearchMode.Lexical, NoFilter, 10, 0)
      val searches: Vector[(String, String, Operation)] = Vector(
        ("search: lexical harbor, b", "b", Operation.Search(query)),
        ("search: semantic harbor, a", "a", Operation.Search(query.copy(mode = SearchMode.Semantic))),
        ("search: hybrid harbor, b", "b", Operation.Search(query.copy(mode = SearchMode.Hybrid))),
        ("search: hybrid harbor within the lineage session, b", "b", Operation.ScopedSearch(query.copy(mode = SearchMode.Hybrid), SearchScope(List(id), Nil))),
        ("search: facets, b", "b", Operation.Facets(NoFilter)))
      val archives = LineageHistory.shapes.filter(_.reader != "z").map(s => (s.key, s.reader, if (s.cards) Operation.ArchiveSearch(s.query) else Operation.Archive(s.query)))
      val seen = serve(a.path).use(running => IO.blocking {
        val asked = (searches ++ archives).map { (key, reader, operation) =>
          key -> told(plainAny(running.root.operation(reader, operation) match {
            case Result.Search(r) => r
            case Result.Facets(r) => r
            case Result.Archive(r) => r
            case Result.ArchiveSearch(r) => r
            case other => fail(s"unexpected result ${other.getClass.getName}")
          }))
        }
        (asked, told(running.root.identity("z")))
      }).unsafeRunSync()
      val (asked, disabled) = seen
      requireSame(differences(names(a))(asked.map((key, _) => key -> before(key)), asked))
      assert(disabled.isLeft, "a disabled user has an identity")
    }
  }
}

/** Search-index lives of the source, in two histories (the importer's pieces part admits six pieces and seven links, and an omitted
  * publication keeps its generation's pieces). `k` was published, then omitted by a store that admits one piece (its pieces life is
  * detached), then replaced by another content and published again (reinstalled at an advanced life); `p` was purged and cleaned up; `h` of
  * the owner `c` is held at the freeze; `m` has a Context and no piece. Five pieces and five links. */
private[clickhouse] object LivesHistory {
  import Rehearsal.*
  import PublicationFixtures.message

  val kFirst: List[Message] = List(message("n0-alpha", 0, "harbor kept one"))
  val kSecond: List[Message] = kFirst :+ message("n1-beta", 1, "meadow kept two")
  val kThird: List[Message] = List(message("n0-alpha", 0, "quartz kept three"))

  final case class Built(roles: Roles, first: ContentView)
  final case class Planted(built: Built, before: Vector[(String, Told)], unconsenting: Vector[(String, Either[String, List[String]])], consent: Vector[(String, Either[String, List[String]])])

  def put(archive: SessionArchive, owner: String, producer: String, messages: List[Message], previous: Option[(UUID, SourceIdentity, Int)], project: String,
      tags: List[String], title: Option[String] = None): (UUID, SourceIdentity) = {
    val base = PublicationFixtures.request(messages, previous.map(_._2), previous.fold(0)(_._3))
    val source = previous.fold(base.source.copy(producerSessionId = producer))(_._2)
    val request = base.copy(source = source, metadata = base.metadata.copy(title = title.getOrElse(s"title $producer"), project = Some(project), tags = tags))
    (archive.ingest(owner, request).sessionId, source)
  }
  def purge(db: Database, owner: String, session: UUID): Unit = {
    Check(new PostgresOwnerMutations(new PostgresAccountUnits(db)).mutate(owner)(_.purge(session)), "test", "the purge was refused")
    new PostgresMaintenance(db, logstage.IzLogger()).deletePurged.unsafeRunSync()
  }

  def build(enabled: Config, db: Database): Built = {
    val archive = new PostgresArchive(db, enabled)
    val small = new PostgresArchive(db, enabled) { override protected def piecesCountLimit: Int = 1 }
    val worker = ModelFixtures.worker(archive, new Notes, embedder, enabled, logstage.IzLogger())
    val limited = ModelFixtures.worker(small, new Notes, embedder, enabled, logstage.IzLogger())
    List("a", "b").foreach(choose(db, enabled, _, IndexingChoice.Enable))
    val (k, kSource) = put(archive, "a", "prod-k", kFirst, None, "alpha", List("kept"))
    val (p, _) = put(archive, "a", "prod-p", List(message("n0-alpha", 0, "harbor purged")), None, "gamma", List("purged"))
    val (h, _) = put(archive, "c", "prod-h", List(message("n0-alpha", 0, "harbor held")), None, "gamma", List("held"))
    val (m, _) = put(archive, "b", "prod-m", List(message("c0", 0, "context note")), None, "beta", List("plain"))
    publish(worker)
    val first = archive.session("a", k).view
    purge(db, "a", p)
    put(archive, "a", "prod-k", kSecond, Some((k, kSource, 1)), "alpha", List("kept"))
    publish(limited)
    put(archive, "a", "prod-k", kThird, Some((k, kSource, 2)), "alpha", List("kept"))
    publish(worker)
    share(db, "a", "b")
    Built(Map("k" -> Role("a", k, "prod-k"), "p" -> Role("a", p, "prod-p"), "h" -> Role("c", h, "prod-h"), "m" -> Role("b", m, "prod-m")), first)
  }

  def probes(built: Built): Probes = {
    val r = built.roles
    import LineageHistory.{aq, Shape}
    val shapes = Vector(Shape("harbor, by title", "a", aq("harbor"), false), Shape("tag:kept OR tag:plain", "b", aq("tag:kept OR tag:plain"), false),
      Shape("project:beta", "b", aq("project:beta"), false), Shape("harbor", "c", aq("harbor"), false),
      Shape("hybrid harbor", "a", aq("mode:hybrid harbor", relevance = true), true), Shape("hybrid quartz", "b", aq("mode:hybrid quartz", relevance = true), true),
      Shape("semantic quartz", "b", aq("mode:semantic quartz", relevance = true), true), Shape("hybrid meadow", "b", aq("mode:hybrid meadow", relevance = true), true),
      Shape("hybrid harbor", "c", aq("mode:hybrid harbor", relevance = true), true), Shape("lexical purged", "a", aq("mode:lexical purged"), true))
    detail(r("k").id, "the kept session, current", "a", None, "n0-alpha") ++ detail(r("k").id, "the kept session, its first generation", "a", Some(built.first), "n0-alpha") ++
      detail(r("p").id, "the purged session", "a", None, "n0-alpha") ++ detail(r("h").id, "the held session", "c", None, "n0-alpha") ++
      Vector[(String, Doors => Any)](
        "search: lexical kept, a" -> RankingHistory.lex("a", "kept"), "search: lexical harbor, a (the first content and the purged neighbour are absent)" -> RankingHistory.lex("a", "harbor"),
        "search: lexical quartz, b" -> RankingHistory.lex("b", "quartz"), "search: lexical meadow, b (the omitted revision)" -> RankingHistory.lex("b", "meadow"),
        "search: lexical purged, a" -> RankingHistory.lex("a", "purged"), "search: lexical harbor, c (held, no consent)" -> RankingHistory.lex("c", "harbor"),
        "search: semantic quartz, b" -> RankingHistory.sem("b", "quartz"), "search: semantic harbor, a" -> RankingHistory.sem("a", "harbor"),
        "search: semantic harbor, c (held)" -> RankingHistory.sem("c", "harbor"),
        "search: hybrid quartz, b" -> RankingHistory.hyb("b", "quartz"), "search: hybrid harbor, a" -> RankingHistory.hyb("a", "harbor"),
        "search: facets, a" -> RankingHistory.fac("a"), "search: facets, b" -> RankingHistory.fac("b"), "search: facets, c" -> RankingHistory.fac("c"),
        "search: tags, a" -> RankingHistory.tg("a"), "search: tags, b" -> RankingHistory.tg("b"),
        "archive: producer lookup of the kept session, a" -> on(_.producer("a", "prod-k")), "archive: producer lookup of the purged session, a" -> on(_.producer("a", "prod-p")),
        "archive: producer lookup of the held session, c" -> on(_.producer("c", "prod-h"))) ++
      shapes.map(s => s.key -> on(d => if (s.cards) d.cards(s.reader, s.query) else d.table(s.reader, s.query)))
  }
  /** Who is found by the reader `c`, by role. */
  def consentObservations(r: Roles, doors: Doors): Vector[(String, Either[String, List[String]])] = {
    val named = r.map((role, x) => x.id -> role)
    def found(mode: SearchMode): Either[String, List[String]] =
      told(doors.hits("c", SearchQuery("harbor", mode, NoFilter, 10, 0))).map { case result: SearchResult => result.hits.map(h => named(h.session.id)); case other => List(other.toString) }
    Vector("lexical harbor" -> found(SearchMode.Lexical), "semantic harbor" -> found(SearchMode.Semantic), "hybrid harbor" -> found(SearchMode.Hybrid))
  }

  def plant(enabled: Config, served: Config, db: Database): Planted = {
    val built = build(enabled, db)
    val before = Rehearsal.observe(probes(built), postgresDoors(db, served))
    val unconsenting = consentObservations(built.roles, postgresDoors(db, served))
    // An equivalent history in another database, in which the owner `c` consents: what PostgreSQL then answers `c`.
    val consent = Pair.postgres { base =>
      val equivalent = shaped(base); val serving = off(equivalent)
      Pair.started(serving) { second =>
        val twin = build(equivalent, second)
        choose(second, equivalent, "c", IndexingChoice.Enable)
        // PostgreSQL's own step after a consent: the worker serves the owner's job that was waiting (`fillPieces` answers Absent and `search-fill` examines it as
        // absent, neither of them installs it: measured on this history, 15 Dec).
        publish(ModelFixtures.worker(new PostgresArchive(second, serving), new Notes, embedder, serving, logstage.IzLogger()))
        consentObservations(twin.roles, postgresDoors(second, serving))
      }
    }
    Planted(built, before, unconsenting, consent)
  }
}

/** `o` was published and then omitted after a detach (its second revision has two pieces and the store admits one), `i` is installed beside
  * it, `m` has a Context and no piece. Four pieces and four links. */
private[clickhouse] object OmittedHistory {
  import Rehearsal.*
  import PublicationFixtures.message
  import LivesHistory.put

  val oFirst: List[Message] = List(message("n0-alpha", 0, "meadow omitted one"))
  val oSecond: List[Message] = oFirst :+ message("n1-beta", 1, "quartz omitted two")
  final case class Planted(roles: Roles, before: Vector[(String, Told)])

  def plant(enabled: Config, served: Config, db: Database): Planted = {
    val archive = new PostgresArchive(db, enabled)
    val small = new PostgresArchive(db, enabled) { override protected def piecesCountLimit: Int = 1 }
    val worker = ModelFixtures.worker(archive, new Notes, embedder, enabled, logstage.IzLogger())
    val limited = ModelFixtures.worker(small, new Notes, embedder, enabled, logstage.IzLogger())
    List("a", "b").foreach(choose(db, enabled, _, IndexingChoice.Enable))
    val (o, oSource) = put(archive, "b", "prod-o", oFirst, None, "beta", List("omitted"))
    val (i, _) = put(archive, "a", "prod-i", List(message("n0-alpha", 0, "harbor installed")), None, "alpha", List("installed"))
    val (m, _) = put(archive, "b", "prod-m", List(message("c0", 0, "context note")), None, "beta", List("plain"))
    publish(worker)
    put(archive, "b", "prod-o", oSecond, Some((o, oSource, 1)), "beta", List("omitted"))
    publish(limited)
    share(db, "a", "b")
    val roles: Roles = Map("o" -> Role("b", o, "prod-o"), "i" -> Role("a", i, "prod-i"), "m" -> Role("b", m, "prod-m"))
    Planted(roles, Rehearsal.observe(probes(roles), postgresDoors(db, served)))
  }

  def probes(r: Roles): Probes = {
    import LineageHistory.{aq, Shape}
    val shapes = Vector(Shape("tag:omitted OR tag:installed", "b", aq("tag:omitted OR tag:installed"), false), Shape("project:beta", "b", aq("project:beta"), false),
      Shape("hybrid meadow", "b", aq("mode:hybrid meadow", relevance = true), true), Shape("hybrid quartz", "b", aq("mode:hybrid quartz", relevance = true), true),
      Shape("hybrid harbor", "b", aq("mode:hybrid harbor", relevance = true), true), Shape("lexical omitted", "b", aq("mode:lexical omitted"), true))
    detail(r("o").id, "the omitted session, current", "b", None, "n1-beta") ++ detail(r("i").id, "the installed session", "a", None, "n0-alpha") ++
      Vector[(String, Doors => Any)](
        "search: lexical meadow, b (the first revision's content)" -> RankingHistory.lex("b", "meadow"), "search: lexical quartz, b (the omitted revision's)" -> RankingHistory.lex("b", "quartz"),
        "search: lexical omitted, b" -> RankingHistory.lex("b", "omitted"), "search: lexical harbor, b" -> RankingHistory.lex("b", "harbor"),
        "search: semantic meadow, b" -> RankingHistory.sem("b", "meadow"), "search: semantic quartz, b" -> RankingHistory.sem("b", "quartz"), "search: semantic harbor, b" -> RankingHistory.sem("b", "harbor"),
        "search: hybrid meadow, b" -> RankingHistory.hyb("b", "meadow"), "search: hybrid harbor, a" -> RankingHistory.hyb("a", "harbor"),
        "search: facets, a" -> RankingHistory.fac("a"), "search: facets, b" -> RankingHistory.fac("b"), "search: tags, b" -> RankingHistory.tg("b"),
        "archive: producer lookup of the omitted session, b" -> on(_.producer("b", "prod-o"))) ++
      shapes.map(s => s.key -> on(d => if (s.cards) d.cards(s.reader, s.query) else d.table(s.reader, s.query)))
  }
}

final class PostgresToClickHouseRehearsedLivesTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time a run (the first case holds the transfer): 572.2 s, 530.3 s and 514.1 s
  // (host load 22 to 60). The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 1725.seconds
  import Rehearsal.*
  private type Planted = LivesHistory.Planted
  private var held: Hold[Arranged[Planted]] = null
  private def arranged: Arranged[Planted] = { assume(held != null, "the transfer case did not start"); held.state }
  override def afterAll(): Unit = try if (held != null) held.release() finally super.afterAll()
  private def roles(a: Arranged[Planted]): Roles = a.planted.built.roles
  private def names(a: Arranged[Planted]): Map[UUID, String] = roles(a).map((role, r) => r.id -> role)
  private def probes(a: Arranged[Planted]): Probes = LivesHistory.probes(a.planted.built)
  private val pieces = new ClickHouseRetrieval(SessionProjection.piecesNamespace, None, 1, None, RetrievalLayout.Manifest)
  private def life(a: Arranged[Planted], id: UUID) = a.f.engine().read(v => pieces.reads(v).incarnation(id.toString)).unsafeRunSync()

  test("a session reinstalled at an advanced pieces life, a purged neighbour and a held one move by the unsliced command; the target's lives are the source's cycles") {
    timed("transfer") {
      held = new Hold[Arranged[Planted]](publish => arrange(LivesHistory.plant)(publish))
      val a = held.state
      val counts = a.manifest.kinds.map(k => k.kind -> k.count).toMap
      println(s"  sealed kinds and counts: ${counts.filter(_._2 > 0).toList.sortBy(_._1.id).map((k, n) => s"${k.id} $k=$n").mkString(", ")}")
      assertEquals(a.manifest.root, a.retirement.reservation.root)
      assertEquals(List(Logical.Source, Logical.Revision, Logical.Generation, Logical.Piece, Logical.IndexExpectation, Logical.IndexInstallation, Logical.IndexPiece)
        .filter(k => counts.getOrElse(k, 0L) == 0L), Nil)
      val lives = roles(a).map((role, r) => role -> life(a, r.id))
      println(s"  the pieces lives on the target: $lives")
      assert(lives("k").live && lives("k").epoch >= 1L, s"the kept session's life is not advanced: ${lives("k")}")
      assert(!lives("p").live && lives("p").epoch >= 1L, s"the purged session's life: ${lives("p")}")
    }
  }

  test("the doors of the selected import answer what PostgreSQL's answered for the kept, the purged and the held session: content, not-found and denial") {
    timed("doors") { val a = arranged; compareGroup(names(a), a.path, a.planted.before, probes(a), "") }
  }

  test("serve, release, serve again: the second start of a bound import writes nothing and answers the same") {
    timed("restart") {
      val a = arranged
      compareGroup(names(a), a.path, a.planted.before, probes(a), "")
      val settled = a.w.head()
      compareGroup(names(a), a.path, a.planted.before, probes(a), "")
      assertEquals(a.w.head(), settled, "a start of a bound store wrote")
    }
  }

  test("a session whose owner had not consented is served after the owner consents: the worker over the handle serves the waiting job and ClickHouse answers `c` as PostgreSQL answered the equivalent history") {
    timed("consent") {
      val a = arranged
      val served = a.w.cfg
      val (denied, regained) = serve(a.path).use(running => IO.blocking {
        val denied = LivesHistory.consentObservations(roles(a), running.root.doors)
        running.root.selected.native.accounts.write { unit =>
          unit.accounts.indexing(IndexingService.Chronicle, served.indexingPolicy).setChoice("c", IndexingChoice.Enable); ()
        }
        val unserved = LivesHistory.consentObservations(roles(a), running.root.doors)
        publish(ModelFixtures.worker(running.root.worker.archive, new Notes, embedder, served, logstage.IzLogger()))
        (denied, unserved -> LivesHistory.consentObservations(roles(a), running.root.doors))
      }).unsafeRunSync()
      println(s"  c before consent: ClickHouse $denied, PostgreSQL ${a.planted.unconsenting}; after the choice and before the worker: ClickHouse ${regained._1}; after the worker: ClickHouse ${regained._2}, the PostgreSQL twin ${a.planted.consent}")
      // The proof and its control differ: PostgreSQL's twin answers the held session after the consent and did not before.
      assert(a.planted.consent.forall(_._2.exists(_.contains("h"))), s"PostgreSQL's twin does not answer the session after the consent: ${a.planted.consent}")
      assert(a.planted.unconsenting.forall(_._2 == Right(Nil)), s"PostgreSQL answered the session before the consent: ${a.planted.unconsenting}")
      assertEquals(denied, a.planted.unconsenting)
      assertEquals(regained._1, a.planted.unconsenting, "the choice alone served the session")
      assertEquals(regained._2, a.planted.consent)
    }
  }

  test("a write through the selected handle: a replacement of the kept session is published by a worker over the handle and read by the doors; the original completion survives a later head") {
    timed("handle two") {
      val a = arranged
      val served = a.w.cfg
      val k = roles(a)("k").id
      val completed = a.complete.head.generation
      val found = serve(a.path).use(running => IO.blocking {
        val root = running.root
        val head = root.reads.session("a", k)
        assertEquals(head.revision, 3)
        val request = PublicationFixtures.request(List(PublicationFixtures.message("n0-alpha", 0, "zebra kept four")), Some(head.source), head.revision)
        root.archive.ingest("a", request.copy(metadata = request.metadata.copy(title = "title prod-k", project = Some("alpha"), tags = List("kept"))))
        publish(ModelFixtures.worker(root.worker.archive, new Notes, embedder, served, logstage.IzLogger()))
        val doors = root.doors
        (doors.hits("a", SearchQuery("zebra", SearchMode.Lexical, NoFilter, 10, 0)), doors.hits("a", SearchQuery("quartz", SearchMode.Lexical, NoFilter, 10, 0)),
          doors.table("a", LineageHistory.aq("tag:kept")), root.reads.session("a", k))
      }).unsafeRunSync()
      val (zebra, quartz, table, session) = found
      assertEquals(zebra.hits.map(_.session.id), List(k))
      assertEquals(zebra.hits.head.session.revision, 4)
      assertEquals(quartz.hits.map(_.session.id), Nil)
      assertEquals(table.rows.map(_.head.id), List(k))
      assertEquals(session.revision, 4)
      assertEquals(a.w.decision(), (a.retirement, a.complete))
      assert(a.w.head() > completed, "the write did not move the head")
      assertEquals(a.w.targetNow(Some(a.retirement.reservation.frozen)), TargetStanding.Complete(a.complete))
    }
  }
}

final class PostgresToClickHouseRehearsedOmittedTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time a run (the first case holds the transfer): 628.7 s, 541.1 s and 521.3 s
  // (host load 22 to 60). The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 1890.seconds
  import Rehearsal.*
  private type Planted = OmittedHistory.Planted
  private var held: Hold[Arranged[Planted]] = null
  private def arranged: Arranged[Planted] = { assume(held != null, "the transfer case did not start"); held.state }
  override def afterAll(): Unit = try if (held != null) held.release() finally super.afterAll()
  private def names(a: Arranged[Planted]): Map[UUID, String] = a.planted.roles.map((role, r) => r.id -> role)
  private val pieces = new ClickHouseRetrieval(SessionProjection.piecesNamespace, None, 1, None, RetrievalLayout.Manifest)

  test("a session omitted after a detach beside an installed one moves by the unsliced command; the omission and its life are the source's") {
    timed("transfer") {
      held = new Hold[Arranged[Planted]](publish => arrange(OmittedHistory.plant)(publish))
      val a = held.state
      val counts = a.manifest.kinds.map(k => k.kind -> k.count).toMap
      println(s"  sealed kinds and counts: ${counts.filter(_._2 > 0).toList.sortBy(_._1.id).map((k, n) => s"${k.id} $k=$n").mkString(", ")}")
      assertEquals(a.manifest.root, a.retirement.reservation.root)
      assertEquals(List(Logical.Source, Logical.Revision, Logical.Generation, Logical.Piece, Logical.IndexExpectation, Logical.IndexInstallation, Logical.IndexPiece, Logical.IndexOmission)
        .filter(k => counts.getOrElse(k, 0L) == 0L), Nil)
      val life = a.f.engine().read(v => pieces.reads(v).incarnation(a.planted.roles("o").id.toString)).unsafeRunSync()
      println(s"  the pieces life of the omitted session on the target: $life")
      assert(life.epoch >= 1L, s"the omitted session's life is not advanced: $life")
    }
  }

  test("the doors of the selected import answer what PostgreSQL's answered for the omitted session: its metadata is found, its content is not") {
    timed("doors") { val a = arranged; compareGroup(names(a), a.path, a.planted.before, OmittedHistory.probes(a.planted.roles), "") }
  }

  test("serve, release, serve again: the same answers and no write") {
    timed("restart") {
      val a = arranged
      compareGroup(names(a), a.path, a.planted.before, OmittedHistory.probes(a.planted.roles), "")
      val settled = a.w.head()
      compareGroup(names(a), a.path, a.planted.before, OmittedHistory.probes(a.planted.roles), "")
      assertEquals(a.w.head(), settled, "a start of a bound store wrote")
    }
  }
}
/** The maintenance of an installed import. Six pieces and six links in all (the importer's limit): `d1` published without preparation and
  * installed by the fill, `b1` omitted at its first publication by a store that admits one piece (two pieces), `a1`, `a3` installed by
  * their worker, `c1` held at the freeze; `m1` has a Context and no piece; `p` was published and purged. */
private[clickhouse] object MaintenanceHistory {
  import Rehearsal.*
  import PublicationFixtures.message

  final case class Built(roles: Roles)
  /** One command of PostgreSQL's own, run on the equivalent history: its label, exit code and every line it printed. */
  final case class Twin(label: String, exit: Int, lines: List[String])
  final case class Planted(built: Built, before: Vector[(String, Told)], twins: Vector[Twin])

  val a1Messages: List[Message] = List(message("n0-harbor", 0, "harbor amber lantern"))

  /** A member path or column in which the import's rows differ from the ordinary writer's, with the types of each side and what explains it. */
  final case class SeedRelation(kind: String, path: String, imported: Set[String], native: Set[String], because: String)
  /** Kinds that only the import holds, and what of the source history puts them there (the equivalent ordinary-writer history has none of it). */
  val importOnlyKinds: List[(String, String)] = List(
    "account.indexing-preference" -> "the source's owners chose indexing; the ordinary history chose nothing",
    "ch.group" -> "the share from a to b", "ch.invite" -> "the share from a to b", "ch.invitegroup" -> "the share from a to b", "ch.inviteuser" -> "the share from a to b",
    "ch.member" -> "the share from a to b", "ch.memberof" -> "the share from a to b",
    "ch.tombstone" -> "the purged session p",
    "ch.jobq" -> "UNTRACED", "retrieval.admission-membership" -> "UNTRACED", "retrieval.stage-checkpoint" -> "UNTRACED")
  private val time = "REPRESENTATION: the importer stores the source's microsecond instant as `waitingSinceUs`; the writer stores `waitingSince` when the instant is whole milliseconds (`ClickHouseJobTimes.field`), and the reader takes either (`ClickHouseJobTimes`, `JobWait` read)"
  private val queued = "HISTORY: the source has jobs that were queued at the freeze, owner c's, whose total is not known yet (null); the ordinary history processed every job"
  private val epoch = "HISTORY: these counters count the source's account changes (the purge, the owners' choices) that the ordinary history lacks"
  private val form = "REPRESENTATION: the generation's piece form mark `pieceForm`; the importer marks the generation the source's head points at, when its installation is half-form (DONE-f4, `ClickHouseTransferGenerationVectorForm.decide`); the ordinary writer's row is unmarked, full form; read by `ClickHouseRestoredPublicationRead.authenticate` and `ClickHouseHeldInstallRead.publication` (DONE-f2)"
  private val prep = "HISTORY: the source has a published-fill attempt (d1), an omission (b1) and a purged session; the ordinary history has none of them, so their attempt shapes (a binding with no installation, a reason, a detached receipt, no stage) have no native counterpart"
  private val staged = "UNTRACED GAP: a claimed attempt names its stage by a uuid in the import and by a 64-hex digest in the ordinary writer's row; the verifiers and the doors accept the import's (`search-verify` is clean), the consumer that decides is not traced"
  private val src = "HISTORY: the purged session's source row (`published` null, tombstoned) exists only in the import"
  private val policy = "UNTRACED GAP: the stage rows' `policy` member has other single-letter members (c, d) in the import than the ordinary writer's (a, b); the doors and the verifiers accept them, the consumer is not traced"
  private val held = "REPRESENTATION: the importer stores each piece's half-form vector as a held vector and the stage rows carry the held authority (`held`, `heldVectors`, `exportCheckpoint`, `restored`); the ordinary writer stores per-piece vectors in the installed table and has none; read by `ClickHouseHeldReading`, `ClickHouseRestoredPublicationRead`, `ClickHouseHeldInstallRead`"
  val seedRelations: List[SeedRelation] = List(
    SeedRelation("ch.epoch", "#n1", Set("set", "zero"), Set("zero"), epoch),
    SeedRelation("ch.gen", ".pieceForm", Set("string"), Set.empty[String], form),
    SeedRelation("ch.job", ".total", Set("null", "number"), Set("number"), queued),
    SeedRelation("ch.job", ".waitingSince", Set.empty[String], Set("number"), time),
    SeedRelation("ch.job", ".waitingSinceUs", Set("number"), Set.empty[String], time),
    SeedRelation("ch.jobby", "#n1", Set("set", "zero"), Set("set"), queued),
    SeedRelation("ch.jobby", ".total", Set("null", "number"), Set("number"), queued),
    SeedRelation("ch.jobby", ".waitingSince", Set.empty[String], Set("number"), time),
    SeedRelation("ch.jobby", ".waitingSinceUs", Set("number"), Set.empty[String], time),
    SeedRelation("ch.jobsrc", "#n1", Set("set", "zero"), Set("set"), queued),
    SeedRelation("ch.jobsrc", ".total", Set("null", "number"), Set("number"), queued),
    SeedRelation("ch.jobsrc", ".waitingSince", Set.empty[String], Set("number"), time),
    SeedRelation("ch.jobsrc", ".waitingSinceUs", Set("number"), Set.empty[String], time),
    SeedRelation("ch.piecesprep", ".binding.indexed", Set("null"), Set.empty[String], prep),
    SeedRelation("ch.piecesprep", ".binding.origin.staged", Set("uuid"), Set("hex64"), staged),
    SeedRelation("ch.piecesprep", ".binding.pointer", Set("null", "uuid"), Set("null"), prep),
    SeedRelation("ch.piecesprep", ".description", Set("null", "string"), Set("string"), prep),
    SeedRelation("ch.piecesprep", ".reason", Set("null", "string"), Set("null"), prep),
    SeedRelation("ch.piecesprep", ".receipt.detached", Set("null"), Set.empty[String], prep),
    SeedRelation("ch.piecesprep", ".receipt.remaining.epoch", Set("number"), Set.empty[String], prep),
    SeedRelation("ch.piecesprep", ".receipt.remaining.live", Set("boolean"), Set.empty[String], prep),
    SeedRelation("ch.piecesprep", ".stage", Set("null", "uuid"), Set("uuid"), prep),
    SeedRelation("ch.src", ".published", Set("null"), Set.empty[String], src),
    SeedRelation("retrieval.stage-attempt", ".exportCheckpoint", Set("hex64"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.admissionOwner", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.count", Set("number"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.digest", Set("hex64"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.incarnation.epoch", Set("number"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.incarnation.live", Set("boolean"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.namespace", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.owners[]", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.pin.id", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.pin.version", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.rule.digest", Set("hex64"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.rule.name", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.rule.revision", Set("number"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.source", Set("uuid"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.vectors.form", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.vectors.profile.policy", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.vectors.profile.space.dimensions", Set("number"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.vectors.profile.space.document", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.vectors.profile.space.model", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.vectors.profile.space.normalization", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.vectors.profile.space.query", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.vectors.profile.space.revision", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".held.vectors.profile.space.send", Set("boolean"), Set.empty[String], held),
    SeedRelation("retrieval.stage-attempt", ".policy.c", Set("number"), Set.empty[String], policy),
    SeedRelation("retrieval.stage-attempt", ".policy.d", Set("number"), Set.empty[String], policy),
    SeedRelation("retrieval.stage-description", ".policy.c", Set("number"), Set.empty[String], policy),
    SeedRelation("retrieval.stage-description", ".policy.d", Set("number"), Set.empty[String], policy),
    SeedRelation("retrieval.stage-head", ".restored", Set("boolean"), Set.empty[String], held),
    SeedRelation("retrieval.stage-life", "#n1", Set("set", "zero"), Set("zero"), epoch),
    SeedRelation("retrieval.stage-life", "#n2", Set("set", "zero"), Set("set"), epoch),
    SeedRelation("retrieval.stage-range", ".heldVectors", Set("boolean"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.admissionOwner", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.count", Set("number"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.digest", Set("hex64"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.incarnation.epoch", Set("number"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.incarnation.live", Set("boolean"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.namespace", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.owners[]", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.pin.id", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.pin.version", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.rule.digest", Set("hex64"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.rule.name", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.rule.revision", Set("number"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.source", Set("uuid"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.vectors.form", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.vectors.profile.policy", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.vectors.profile.space.dimensions", Set("number"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.vectors.profile.space.document", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.vectors.profile.space.model", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.vectors.profile.space.normalization", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.vectors.profile.space.query", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.vectors.profile.space.revision", Set("string"), Set.empty[String], held),
    SeedRelation("retrieval.stage-version", ".binding.held.vectors.profile.space.send", Set("boolean"), Set.empty[String], held))

  def build(enabled: Config, db: Database): Built = {
    val archive = new PostgresArchive(db, enabled)
    val small = new PostgresArchive(db, enabled) { override protected def piecesCountLimit: Int = 1 }
    def worker(of: PostgresArchive): Worker = ModelFixtures.worker(of, new Notes, embedder, enabled, logstage.IzLogger())
    List("a", "b", "d").foreach(choose(db, enabled, _, IndexingChoice.Enable))
    val bare = RankingHistory.unprepared(db, enabled)
    val (d1, _) = LivesHistory.put(bare, "d", "prod-d1", List(message("n0-alpha", 0, "slate ember lantern")), None, "gamma", List("red"))
    publish(worker(bare))
    val (b1, _) = LivesHistory.put(small, "b", "prod-b1", List(message("n0-alpha", 0, "meadow omitted one"), message("n1-beta", 1, "slate omitted two")), None, "beta", List("omitted"))
    publish(worker(small))
    val (a1, _) = LivesHistory.put(archive, "a", "prod-a1", a1Messages, None, "alpha", List("red"))
    val (a3, _) = LivesHistory.put(archive, "a", "prod-a3", List(message("n0-quartz", 0, "quartz amber slate")), None, "beta", List("blue"))
    val (c1, _) = LivesHistory.put(archive, "c", "prod-c1", List(message("n0-alpha", 0, "harbor quartz lantern")), None, "gamma", List("green"))
    val (m1, _) = LivesHistory.put(archive, "a", "prod-m1", List(message("c0", 0, "context amber")), None, "beta", List("plain"))
    val (p, _) = LivesHistory.put(archive, "a", "prod-p", List(message("n0-alpha", 0, "harbor purged")), None, "gamma", List("purged"))
    publish(worker(archive))
    munit.Assertions.assertEquals(archive.fillPieces(d1, 64), PiecesFill.Outcome.Installed)
    Check(new PostgresOwnerMutations(new PostgresAccountUnits(db)).mutate("a")(_.purge(p)), "test", "the purge was refused")
    new PostgresMaintenance(db, logstage.IzLogger()).deletePurged.unsafeRunSync()
    share(db, "a", "b")
    Built(Map("d1" -> Role("d", d1, "prod-d1"), "b1" -> Role("b", b1, "prod-b1"), "a1" -> Role("a", a1, "prod-a1"), "a3" -> Role("a", a3, "prod-a3"),
      "c1" -> Role("c", c1, "prod-c1"), "m1" -> Role("a", m1, "prod-m1"), "p" -> Role("a", p, "prod-p")))
  }

  def probes(r: Roles): Probes = {
    import LineageHistory.{aq, Shape}
    val shapes = Vector(Shape("harbor, by title", "a", aq("harbor"), false), Shape("tag:omitted", "b", aq("tag:omitted"), false), Shape("harbor", "c", aq("harbor"), false),
      Shape("hybrid slate", "d", aq("mode:hybrid slate", relevance = true), true), Shape("hybrid meadow", "b", aq("mode:hybrid meadow", relevance = true), true),
      Shape("hybrid harbor", "a", aq("mode:hybrid harbor", relevance = true), true), Shape("lexical purged", "a", aq("mode:lexical purged"), true))
    Vector[(String, Doors => Any)](
      "search: lexical harbor, a" -> RankingHistory.lex("a", "harbor"), "search: lexical purged, a" -> RankingHistory.lex("a", "purged"),
      "search: lexical slate, d (installed by the fill)" -> RankingHistory.lex("d", "slate"), "search: lexical omitted, b" -> RankingHistory.lex("b", "omitted"),
      "search: lexical harbor, c (held)" -> RankingHistory.lex("c", "harbor"),
      "search: semantic quartz, b" -> RankingHistory.sem("b", "quartz"), "search: semantic harbor, a" -> RankingHistory.sem("a", "harbor"),
      "search: hybrid harbor, b" -> RankingHistory.hyb("b", "harbor"), "search: hybrid meadow, b (omitted)" -> RankingHistory.hyb("b", "meadow"),
      "search: facets, a" -> RankingHistory.fac("a"), "search: facets, b" -> RankingHistory.fac("b"), "search: tags, b" -> RankingHistory.tg("b"),
      "archive: producer lookup of the purged session, a" -> on(_.producer("a", "prod-p"))) ++
      shapes.map(s => s.key -> on(d => if (s.cards) d.cards(s.reader, s.query) else d.table(s.reader, s.query)))
  }

  /** PostgreSQL's own commands on an equivalent history of its own database (not the one that is frozen). */
  def twins(served: Config): Vector[Twin] = {
    val json = IdentityCases.json(served, IdentityCases.declared(served))
    Vector("search-fill" -> List.empty[String], "search-verify" -> List("pieces"), "search-verify" -> List.empty[String], "search-verify-held" -> List.empty[String]).map { (name, extra) =>
      val (exit, out, err) = IdentityCases.written(json)(path => IdentityCases.command((name :: path :: extra)*))
      Twin((name :: extra).mkString(" "), exit, out.linesIterator.toList ++ err)
    }
  }

  def plant(enabled: Config, served: Config, db: Database): Planted = {
    val built = build(enabled, db)
    val before = Rehearsal.observe(probes(built.roles), postgresDoors(db, served))
    val second = Pair.postgres { base =>
      val equivalent = shaped(base); val serving = off(equivalent)
      Pair.started(serving) { other => build(equivalent, other); twins(serving) }
    }
    Planted(built, before, second)
  }
}

final class PostgresToClickHouseRehearsedMaintenanceTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time a run (the first case holds the transfer): 1,158.3 s, 875.8 s, 809.8 s, 776.0 s and 762.2 s
  // (host load 22 to 60). The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 3480.seconds
  import Rehearsal.*
  private type Planted = MaintenanceHistory.Planted
  private var held: Hold[Arranged[Planted]] = null
  private def arranged: Arranged[Planted] = { assume(held != null, "the transfer case did not start"); held.state }
  override def afterAll(): Unit = try if (held != null) held.release() finally super.afterAll()
  private def roles(a: Arranged[Planted]): Roles = a.planted.built.roles
  private def names(a: Arranged[Planted]): Map[UUID, String] = roles(a).map((role, r) => r.id -> role)
  private val heads = new ClickHouseRetrieval(SessionProjection.headsNamespace, None, 1, None, RetrievalLayout.Manifest)
  private val pieces = new ClickHouseRetrieval(SessionProjection.piecesNamespace, None, 1, None, RetrievalLayout.Manifest)
  private def backlog(a: Arranged[Planted], index: ClickHouseRetrieval): Long = a.f.engine().read(v => index.reads(v).collectionBacklog.items).unsafeRunSync()
  private type Image = Vector[(Long, String, String, String, Long, String)]
  /** Every physical row of `control`, read back independently of the product. */
  private def image(f: ClickHouseFixture): Image =
    f.db.rows("SELECT seq, kind, key, body, deleted, commit_id FROM control ORDER BY seq, kind, key, commit_id").map(r => (r.whole("seq"), r.text("kind"), r.text("key"), r.text("body"), r.whole("deleted"), r.text("commit_id")))

  /** One command through the process entrance: its answer and every line it printed. */
  private def command(path: String, name: String, arguments: String*): (scala.util.Try[Boolean], Vector[String]) = {
    val printed = Vector.newBuilder[String]
    val answer = scala.util.Try(DarkStoreProcess.command(path, StoreModules.production, StoreLaunch.Command(name, arguments.toList), EmbeddingIdentity.Watch.production,
      line => { printed += line; () }).unsafeRunSync())
    val lines = printed.result()
    val outcome = answer.fold(error => { val (stage, _, cause) = ponygirls.runtime.StartFailure.unstage(error)
      s"failed at stage $stage with ${cause.getClass.getName}${cause match { case e: DomainError => s" code=${e.code}"; case e: TransferFailure => s" code=${e.code}"; case _ => "" }}" }, done => s"answered $done")
    println(s"  command $name ${arguments.toList} on the selected import: $outcome; printed ${lines.size} lines:\n${lines.map(l => s"      | $l").mkString("\n")}")
    answer -> lines
  }

  // ---- what the store holds, as fields: member paths and their types, never a value -----------------------------------------------------
  private def classify(s: String): String =
    if (s.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) "uuid" else if (s.matches("[0-9a-f]{64}")) "hex64" else if (s.isEmpty) "empty" else "string"
  /** Every member path of a body with the type of its value; an array contributes the paths of its elements under `[]`. */
  private def paths(j: io.circe.Json, at: String): List[(String, String)] =
    j.fold(List(at -> "null"), _ => List(at -> "boolean"), _ => List(at -> "number"), x => List(at -> classify(x)),
      a => if (a.isEmpty) List(at + "[]" -> "none") else a.toList.flatMap(paths(_, at + "[]")),
      o => if (o.isEmpty) List(at -> "{}") else o.toList.flatMap((k, v) => paths(v, s"$at.$k")))
  /** The newest live row of each key of `control`, but the headers and the transfer's own receipts: its kind -> each member path and column with the set of types it takes. */
  private def fields(f: ClickHouseFixture): Map[String, Map[String, Set[String]]] = {
    val rows = f.db.rows("SELECT kind, argMax(body, seq) AS body, argMax(deleted, seq) AS gone, if(argMax(s1, seq) = '', 'empty', 'set') AS s1, if(argMax(s2, seq) = '', 'empty', 'set') AS s2, " +
      "if(argMax(n1, seq) = 0, 'zero', 'set') AS n1, if(argMax(n2, seq) = 0, 'zero', 'set') AS n2, length(argMax(a1, seq)) AS la1, length(argMax(a2, seq)) AS la2 " +
      "FROM control WHERE kind != 'commit' AND kind NOT LIKE 'ch.transfer.%' GROUP BY kind, key HAVING gone = 0")
    rows.groupMap(_.text("kind"))(r => (io.circe.parser.parse(r.text("body")).fold(_ => List("(text)" -> "text"), paths(_, "")) ++
      List("#s1" -> r.text("s1"), "#s2" -> r.text("s2"), "#n1" -> r.text("n1"), "#n2" -> r.text("n2"), "#a1" -> (if (r.whole("la1") == 0) "none" else "some"), "#a2" -> (if (r.whole("la2") == 0) "none" else "some"))))
      .view.mapValues(_.flatten.groupMap(_._1)(_._2).view.mapValues(_.toSet).toMap).toMap
  }
  /** What the importer writes of a member path or column against what the ordinary writer writes of it: the kind, the path, the types of the import, the types of the writer. */
  private def gaps(imported: Map[String, Map[String, Set[String]]], native: Map[String, Map[String, Set[String]]]): Map[(String, String), (Set[String], Set[String])] =
    (imported.keySet intersect native.keySet).toList.flatMap { kind =>
      (imported(kind).keySet ++ native(kind).keySet).toList.flatMap { path =>
        val (i, n) = (imported(kind).getOrElse(path, Set.empty[String]), native(kind).getOrElse(path, Set.empty[String]))
        Option.when(i != n)((kind, path) -> (i, n))
      }
    }.toMap

  test("an archive with installed, held, omitted, filled and purged sessions moves by the unsliced command") {
    timed("transfer") {
      held = new Hold[Arranged[Planted]](publish => arrange(MaintenanceHistory.plant)(publish))
      val a = held.state
      val counts = a.manifest.kinds.map(k => k.kind -> k.count).toMap
      println(s"  sealed kinds and counts: ${counts.filter(_._2 > 0).toList.sortBy(_._1.id).map((k, n) => s"${k.id} $k=$n").mkString(", ")}")
      assertEquals(a.manifest.root, a.retirement.reservation.root)
      assertEquals(List(Logical.Generation, Logical.Piece, Logical.PieceLink, Logical.IndexExpectation, Logical.IndexInstallation, Logical.IndexPiece, Logical.IndexOmission,
        Logical.AdmissionAccount, Logical.AdmissionMember).filter(k => counts.getOrElse(k, 0L) == 0L), Nil)
    }
  }

  test("the stored rows of the import beside those an ordinary ClickHouse writer stores for an equivalent history: kinds, members, types, absent and null, before any maintenance") {
    timed("seed comparison") {
      val a = arranged
      // The first serving binds the namespaces of the import; nothing else is written before the rows are read.
      serve(a.path).use(_ => IO.unit).unsafeRunSync()
      val imported = fields(a.f)
      val native = ClickHouseFixture { nf =>
        val equivalent = shaped(chronicle.Fixtures.config())
        configFile(ClickHouseSelectedFixture.settings(equivalent), nf.db.endpoint) { path =>
          serve(path).use { running => IO.blocking {
            val root = running.root
            val worker = ModelFixtures.worker(root.worker.archive, new Notes, embedder, equivalent, logstage.IzLogger())
            import LivesHistory.put
            import PublicationFixtures.message
            put(root.archive, "a", "prod-a1", MaintenanceHistory.a1Messages, None, "alpha", List("red"))
            put(root.archive, "a", "prod-a3", List(message("n0-quartz", 0, "quartz amber slate")), None, "beta", List("blue"))
            put(root.archive, "b", "prod-b1", List(message("n0-alpha", 0, "meadow omitted one"), message("n1-beta", 1, "slate omitted two")), None, "beta", List("omitted"))
            put(root.archive, "a", "prod-m1", List(message("c0", 0, "context amber")), None, "beta", List("plain"))
            publish(worker)
          }}.unsafeRunSync()
          fields(nf)
        }
      }
      val onlyImported = imported.keySet -- native.keySet; val onlyNative = native.keySet -- imported.keySet
      println(s"  kinds of the import only: ${onlyImported.toList.sorted}\n  kinds of the ordinary writer only: ${onlyNative.toList.sorted}")
      val found = gaps(imported, native)
      println(s"  ${(imported.keySet intersect native.keySet).size} kinds in both; ${found.size} member paths or columns differ:")
      found.toList.sortBy(_._1).foreach { case ((kind, path), (i, n)) => println(f"    $kind%-30s $path%-48s import ${i.toList.sorted.mkString("{", ",", "}")}%-26s writer ${n.toList.sorted.mkString("{", ",", "}")}") }
      assertEquals(onlyNative.toList.sorted, List.empty[String], "a kind of the ordinary writer is missing from the import")
      // Every difference is one that is named and explained in `MaintenanceHistory.seedRelations`; a new, a missing or a changed one fails the case.
      val expected = MaintenanceHistory.seedRelations.map(r => (r.kind, r.path) -> (r.imported, r.native)).toMap
      assertEquals(onlyImported.toList.sorted, MaintenanceHistory.importOnlyKinds.map(_._1).sorted, "the kinds that only the import has")
      assertEquals(found.keySet.toList.sorted.map(k => k -> found(k)), expected.keySet.toList.sorted.map(k => k -> expected(k)),
        "the differences between the import's rows and the ordinary writer's")
      // The imported rows refer to one another as the native ones do: each generation names the job and the run of a stored job, and so does each claimed attempt.
      val rows = "SELECT kind, argMax(body, seq) AS body, argMax(deleted, seq) AS gone FROM control WHERE kind IN ('ch.gen', 'ch.job', 'ch.piecesprep') GROUP BY kind, key HAVING gone = 0"
      val bodies = a.f.db.rows(rows).map(r => r.text("kind") -> io.circe.parser.parse(r.text("body")).toOption.get.hcursor).groupMap(_._1)(_._2)
      val jobs = bodies("ch.job").map(c => (c.get[String]("id").toOption.get, c.get[String]("run").toOption.get)).toSet
      val generated = bodies("ch.gen").flatMap(c => c.get[String]("job").toOption.map(job => (job, c.get[String]("run").toOption.get)))
      val claimed = bodies("ch.piecesprep").flatMap(c => c.downField("binding").downField("origin").as[Option[Map[String, io.circe.Json]]].toOption.flatten
        .filter(_.get("kind").flatMap(_.asString).contains("claim")).map(o => (o("job").asString.get, o("run").asString.get)))
      println(s"  jobs ${jobs.size}; generations naming a job ${generated.size}; claimed attempts ${claimed.size}")
      assert(generated.nonEmpty && claimed.nonEmpty && generated.forall(jobs) && claimed.forall(jobs), "a generation or an attempt names a job and a run that no stored job has")
    }
  }

  test("the stopped verbs on the started import: the ordinary and the held fill walks, both verifiers and the verify of pieces; their verdicts are PostgreSQL's on an equivalent history") {
    timed("stopped verbs") {
      val a = arranged
      val before = image(a.f)
      val answers = Vector("search-fill" -> Nil, "search-verify" -> List("pieces"), "search-verify" -> Nil, "search-verify-held" -> Nil).map { (name, extra) =>
        val (answer, lines) = command(a.path, name, extra*)
        (name :: extra).mkString(" ") -> (answer, lines)
      }
      a.planted.twins.foreach(t => println(s"  PostgreSQL ${t.label}: exit ${t.exit}; ${t.lines.size} lines:\n${t.lines.map(l => s"      | $l").mkString("\n")}"))
      // PostgreSQL has no `search-verify-held`; the other three are compared by their verdict and by every count that both print.
      def counts(lines: Seq[String], prefix: String): Map[String, String] =
        lines.reverseIterator.find(_.startsWith(prefix)).fold(Map.empty[String, String])(l => "(\\S+?)=(\\S+)".r.findAllMatchIn(l).map(m => m.group(1) -> m.group(2)).toMap)
      val postgres = a.planted.twins.map(t => t.label -> t).toMap
      // Each verb is judged on its own: a verb that disagrees does not hide the verdicts of the others.
      val disagreements = answers.filter(x => x._1 != "search-verify-held" && postgres.contains(x._1)).flatMap { (label, outcome) =>
        val twin = postgres(label)
        scala.util.Try {
          assertEquals(outcome._1.toOption.contains(true), twin.exit == 0, s"the verdict of $label")
          val prefix = if (label == "search-fill") "search-fill examined=" else "search-verify final"
          val (mine, theirs) = (counts(outcome._2, prefix), counts(twin.lines, prefix))
          val shared = mine.keySet intersect theirs.keySet
          println(s"  $label: ${shared.size} counts are printed by both of ${theirs.size} of PostgreSQL's and ${mine.size} of ClickHouse's")
          assert(theirs.nonEmpty && shared.nonEmpty, s"the final line of $label is not told by both stores")
          assertEquals(mine.filter(kv => shared(kv._1)), theirs.filter(kv => shared(kv._1)), s"the counts of $label")
        }.failed.toOption.map(e => s"$label: ${e.getMessage.linesIterator.take(3).mkString(" / ")}")
      }
      assertEquals(image(a.f).takeWhile(_._1 <= before.last._1), before, "a stopped verb rewrote a committed row")
      assertEquals(disagreements, Vector.empty[String])
    }
  }

  test("the logical sweep beside a live installation: the import answers what PostgreSQL answered before and after the sweep for what the append did not touch, the ended work is collected by the port until the backlog is zero, and the gross bytes of the active parts are not the backlog") {
    timed("logical sweep") {
      val a = arranged
      val served = a.w.cfg
      val a1 = roles(a)("a1")
      val probes = MaintenanceHistory.probes(roles(a)).filter(!_._1.startsWith("archive: producer"))
      // What an append to a1 does not change: the answers about the filled, the omitted, the held and the purged session.
      val untouched = Set("search: lexical purged, a", "search: lexical slate, d (installed by the fill)", "search: lexical omitted, b", "search: lexical harbor, c (held)")
      val (grossBefore, grossAfter, queued, drained, started, before, after, passes) = serveUnscheduled(a.path).use(running => IO.blocking {
        val root = running.root
        val started = observe(probes, root.doors)
        val head = root.reads.session("a", a1.id)
        val request = PublicationFixtures.request(MaintenanceHistory.a1Messages :+ PublicationFixtures.message("n1-zeta", 1, "zebra amber note"), Some(head.source), head.revision)
        root.archive.ingest("a", request.copy(metadata = request.metadata.copy(title = "title prod-a1", project = Some("alpha"), tags = List("red"))))
        publish(ModelFixtures.worker(root.worker.archive, new Notes, embedder, served, logstage.IzLogger()))
        // This process runs no scheduled pass: what the publication left is read here, and the port is called by hand until nothing is left.
        val left = (backlog(a, pieces), backlog(a, heads))
        val gross = a.w.footprint()
        val answered = observe(probes, root.doors)
        var passes = 0
        root.maintenance.collectIndex.unsafeRunSync(); passes += 1
        while (backlog(a, pieces) + backlog(a, heads) > 0 && passes < 24) { root.maintenance.collectIndex.unsafeRunSync(); passes += 1 }
        (gross, a.w.footprint(), left, (backlog(a, pieces), backlog(a, heads)), started, answered, observe(probes, root.doors), passes)
      }).unsafeRunSync()
      println(s"  logical backlog (pieces, heads) as the append left it $queued, after $passes explicit passes of the port $drained; gross active parts (rows, bytes) before $grossBefore, after $grossAfter")
      // The started import against PostgreSQL's own answers of the history before the freeze, then the untouched answers again after the sweep.
      requireSame(differences(names(a))(a.planted.before.filter(x => probes.exists(_._1 == x._1)), started))
      requireSame(differences(names(a))(a.planted.before.filter(x => untouched(x._1)), after.filter(x => untouched(x._1))))
      assert(queued._1 + queued._2 > 0, "the append left no ended work for the sweep to collect")
      assertEquals(drained, (0L, 0L))
      requireSame(differences(names(a))(before, after))
      assert(grossAfter._1 >= grossBefore._1, "the sweep physically deleted rows")
      assertEquals(after.find(_._1 == "search: lexical purged, a").get._2.map(_.asInstanceOf[SearchResult].hits), Right(List.empty[SearchHit]): Either[String, List[SearchHit]])
    }
  }

  test("the stopped store-collection report on the installed import: one real inventory, then collection-deletion-disabled, and no new version") {
    timed("collection report") {
      val a = arranged
      val before = image(a.f)
      val (answer, lines) = command(a.path, "collect-store")
      answer match {
        case scala.util.Failure(error) => scala.util.Try(ponygirls.runtime.StartFailure.unstage(error)._3).getOrElse(error) match {
          case ClickHouseCollectionReport.Refused(reason) => assertEquals(reason, ClickHouseCollectionReport.Reason.DeletionDisabled)
          case other => fail(s"expected the refusal of deletion, got $other")
        }
        case scala.util.Success(done) => fail(s"the report answered $done instead of refusing")
      }
      assertEquals(lines.size, 1, "one inventory, and nothing else")
      assert(lines.head.contains("placement=store") && lines.head.contains("imported=true"), lines.head)
      assert(lines.head.contains("control(rows=") && lines.head.contains("retrieval_manifest_chunks_v3(rows="), "the report is not an inventory of the imported store's tables")
      assertEquals(image(a.f), before, "the report wrote or deleted")
    }
  }
}
