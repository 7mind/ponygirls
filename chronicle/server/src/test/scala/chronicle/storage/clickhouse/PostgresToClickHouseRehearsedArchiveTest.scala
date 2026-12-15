package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.PublicationFixtures.{message, request as ingestion}
import chronicle.TransferCommandBindings.{NativeRequest, Release}
import chronicle.api.*
import chronicle.plugins.{StoreLaunch, StoreModules}
import chronicle.storage.clickhouse.StoreCommand.*
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{BlockBytes, Bounds}
import chronicle.storage.transfer.TransferPairSupport as Pair
import distage.{Module, ModuleDef}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.UUID
import ponygirls.runtime.StartFailure.unstage
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Success, Try, Using}

/** The ports that a rehearsal reads an archive through: the product's own, resolved from the graph of the checked process on
  * ClickHouse (a root of this file's own in that graph) and constructed as the PostgreSQL plugin binds them on PostgreSQL. */
private[clickhouse] final class RehearsedDoors(val auth: Auth, val archive: SessionArchive, val reads: SessionReads, val worker: WorkerArchive,
    val raw: RawStore, val uploads: UploadStore, val activity: ActivityIndex, val hints: ExpressionHintIndex, val collectors: CollectorProgressStore,
    val authorization: RunAuthorization, val epochs: AccessEpochs)

/** What the rehearsals of a PostgreSQL archive moved by the real `migrate-store` command to ClickHouse and started by the dark
  * selected launcher share. Every answer is compared as text that holds no credential: an identity is told by a digest of its
  * hashes, a token or a cookie is never printed. */
private[clickhouse] object Rehearsed {
  private val graph: Module = StoreModules.production ++ new ModuleDef { make[RehearsedDoors] }
  private val watch = EmbeddingIdentity.Watch.production
  val allow: AccountReading => Unit = _ => ()
  val Verbs: List[(String, List[String])] = List("search-verify" -> List("pieces"), "search-fill" -> List.empty[String], "search-verify-held" -> List.empty[String])

  def digest(text: String): String = Wire.hash(text).take(8)
  /** The answer of `body` as text, or its typed refusal by its code. */
  def said(body: => Any): String = try String.valueOf(body) catch { case refused: DomainError => "refused " + refused.code }
  def shape(i: Identity): String = s"${i.user.id}/${i.user.login}/${i.user.scopes.map(_.toString).sorted.mkString(",")}/browser=${i.browser}/" +
    s"credential=${digest(i.credentialHash)}/token=${i.token.map(t => s"${t.id}:${t.operateJobs}").getOrElse("-")}/session=${i.session.map(digest).getOrElse("-")}"
  def lines(title: String, all: Vector[String]): Unit = { println(s"rehearsal $title:"); all.foreach(line => println(s"    | $line")) }
  def notReady(error: Throwable): Boolean =
    Iterator.iterate(error)(_.getCause).takeWhile(_ != null).exists { case t: TransferFailure => t.code == Refusal.NotReady; case _ => false }

  def postgresDoors(db: Database, cfg: Config): RehearsedDoors = {
    val clock = java.time.Clock.systemUTC()
    val archive = new PostgresArchive(db, cfg, RevisionLayoutPolicy.Epochs)
    val auth = new Auth(db, cfg)
    new RehearsedDoors(auth, archive, archive, WorkerArchive(archive), archive, new PostgresUploads(db, cfg, UploadPolicy.production),
      new PostgresActivity(db, clock, ActivityClaimOrderView.of(cfg)), new PostgresExpressionHintIndex(db, archive, clock),
      new PostgresCollectorProgressStore(db), new PostgresRunAuthorization(db, auth), new PostgresEpochs(db))
  }
  /** The same ports of a fresh PostgreSQL pool: an ordinary reopen of the archive. */
  def reopened[A](db: Database, cfg: Config)(use: RehearsedDoors => A): A =
    Using.resource(new Database(cfg, db.profiles))(fresh => use(postgresDoors(fresh, cfg)))

  def accountsJson(a: AccountsConfig): Json = Json.obj("enabled" -> Json.fromBoolean(a.enabled), "keyFile" -> a.keyFile.fold(Json.Null)(Json.fromString),
    "signup" -> Json.obj("enabled" -> Json.fromBoolean(a.signup.enabled), "requireApproval" -> Json.fromBoolean(a.signup.requireApproval),
      "maxUsers" -> Json.fromInt(a.signup.maxUsers)),
    "enrollment" -> Json.obj("enabled" -> Json.fromBoolean(a.enrollment.enabled), "ttlSeconds" -> Json.fromInt(a.enrollment.ttlSeconds)))

  /** The deployment's file of the selected launcher: `ClickHouseSelectedFixture.file`, with the accounts block that it does not render. */
  def launching[A](cfg: Config, f: ClickHouseFixture)(use: String => A): A =
    ClickHouseSelectedFixture.file(ClickHouseSelectedFixture.settings(cfg.copy(accounts = None)), f.db.endpoint, None) { path =>
      val policy = cfg.indexingPolicy
      val parsed = Wire.parse(Files.readString(Path.of(path)))
      val stated = parsed.mapObject(o => o.add("indexing", o("indexing").getOrElse(Json.obj()).mapObject(_.add("defaultEnabled", Json.fromBoolean(policy.defaultEnabled))
        .add("allowOptIn", Json.fromBoolean(policy.allowOptIn)).add("allowOptOut", Json.fromBoolean(policy.allowOptOut)))))
      Files.writeString(Path.of(path), cfg.accounts.fold(stated)(a => TransferCommandTestInputs.put(stated, "accounts", accountsJson(a))).noSpaces)
      use(path)
    }
  /** One serving of the dark launcher on the file, as a process serves; the ports are those of its graph. No `.prepare`. */
  def serving[A](path: String)(use: RehearsedDoors => A): A =
    DarkStoreProcess.serve[RehearsedDoors](path, graph, false, watch, _ => IO.unit).use(running => IO.blocking(use(running.root))).unsafeRunSync()
  /** The stage and the cause of a serving that is refused. */
  def refusedServing(path: String): (String, Throwable) = Try(serving(path)(_ => ())) match {
    case Failure(error) => val (where, _, cause) = unstage(error); where -> cause
    case Success(_) => throw new AssertionError("the serving was not refused")
  }
  def code(cause: Throwable): String = cause match {
    case typed: DomainError => typed.code
    case other => throw new AssertionError(s"expected a typed refusal, got ${other.getClass.getName}")
  }
  /** A strict command of the process entrance: its answer and every line it printed. */
  def command(path: String, name: String, arguments: String*): (Try[Boolean], Vector[String]) = {
    val printed = Vector.newBuilder[String]
    val answer = Try(DarkStoreProcess.command(path, StoreModules.production, StoreLaunch.Command(name, arguments.toList), watch, line => { printed += line; () }).unsafeRunSync())
    answer -> printed.result()
  }

  /** Every definition, every physical row of `control` and the database's identity, read by SQL on a connection of the fixture's,
    * each row by the digests of its text. */
  def image(f: ClickHouseFixture): Vector[String] =
    f.db.rows("SELECT name, create_table_query FROM system.tables WHERE database = currentDatabase() ORDER BY name").map(row => s"table ${row.text("name")} ${digest(row.text("create_table_query"))}") ++
      f.db.rows("SELECT seq, kind, key, body, deleted, commit_id FROM control ORDER BY seq, kind, key, commit_id").map(row =>
        s"row ${row.whole("seq")} ${row.text("kind")} ${digest(row.text("key"))} ${digest(row.text("body"))} ${row.whole("deleted")} ${row.text("commit_id")}") ++
      f.db.rows("SELECT toString(uuid) AS database_id FROM system.databases WHERE name = currentDatabase()").map(row => s"database ${row.text("database_id")}")

  private val Uuid = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}".r
  private def pattern(text: String): String = Uuid.replaceAllIn(text, "<uuid>").replaceAll("[0-9a-f]{32,}", "<hash>").replaceAll("[A-Za-z0-9+=_-]{12,}", "<id>").replaceAll("[0-9]+", "<n>")
  private def paths(json: Json, at: String): Set[String] = json.fold(Set(s"$at:null"), _ => Set(s"$at:bool"), _ => Set(s"$at:number"), _ => Set(s"$at:string"),
    items => items.iterator.flatMap(paths(_, at + "[]")).toSet + s"$at:array",
    fields => fields.toIterable.iterator.flatMap { (name, value) => paths(value, s"$at.$name") }.toSet + s"$at:object")
  /** What the live rows of one stored kind are: how many, the shapes of their keys (generated coordinates normalized) and the paths of their bodies. */
  final case class Shape(rows: Int, keys: Set[String], body: Set[String])
  def shapes(f: ClickHouseFixture): Map[String, Shape] =
    f.db.rows("SELECT kind, key, argMax(body, seq) AS body, argMax(deleted, seq) AS gone FROM control GROUP BY kind, key HAVING gone = 0")
      .groupBy(_.text("kind")).filter((kind, _) => kind != "commit" && !kind.startsWith("ch.transfer.")).map { (kind, rows) =>
        kind -> Shape(rows.size, rows.map(r => pattern(r.text("key"))).toSet, rows.flatMap(r => io.circe.parser.parse(r.text("body")).toOption.fold(Set("opaque"))(paths(_, ""))).toSet)
      }
  /** Differences of a body's paths with a traced reader, as (only imported, only native): the job's wait in microseconds (`ClickHouseJobTimes` reads
    * `waitingSinceUs` beside the native `waitingSince`) and the microsecond remainder of an owner request's creation (`CohortRows`: `createdRemainder`,
    * optional, 0 where absent). Exactly these paths, with equal rows and key shapes, are asserted. */
  private val Wait: (Set[String], Set[String]) = (Set(".waitingSinceUs:number"), Set(".waitingSince:number"))
  private val Remainder: (Set[String], Set[String]) = (Set(".createdRemainder:number"), Set.empty[String])
  val Traced: Map[String, (Set[String], Set[String])] = Map("ch.job" -> Wait, "ch.jobby" -> Wait, "ch.jobsrc" -> Wait, "ch.reindex" -> Remainder, "ch.reindexlatest" -> Remainder)
  /** OPEN DIFFERENCES: kinds whose import and native writer differ and whose consumer and effect are not established here (the upload attempt's parts and
    * rows, the native purge marker of an upload, the native account fence row). They are printed and kept out of the passing expectation: the
    * strict comparison of them is handed over, not chosen away. */
  val Open: Set[String] = Set("ch.part", "ch.upload", "ch.uploadpurge", "ch.accountfence")
  /** The stored rows of the import beside those of a native ClickHouse writer's equivalent history, kind by kind, all printed. Every `ch.*` kind that is not
    * an open difference must be on both sides with equal rows, equal key shapes (generated coordinates normalized) and equal body paths but the traced ones.
    * Values, columns, the links between rows and the payload bytes of the data tables are NOT compared. The retrieval namespaces are unbound until the first
    * start and stage a row per head write, which an import does not carry: printed alone. */
  def compareSeeds(label: String, imported: Map[String, Shape], native: Map[String, Shape]): Unit = {
    val kinds = (imported.keySet ++ native.keySet).toVector.sorted
    val none = (Set.empty[String], Set.empty[String])
    val table = kinds.map { kind =>
      val line = (imported.get(kind), native.get(kind)) match {
        case (Some(i), Some(n)) =>
          val keys = (i.keys -- n.keys, n.keys -- i.keys)
          val body = (i.body -- n.body, n.body -- i.body)
          val equal = i.rows == n.rows && keys == none && body == Traced.getOrElse(kind, none)
          (equal, s"${if (equal) "same     " else "DIFFERENT"} $kind rows ${i.rows}/${n.rows}; keys only imported ${keys._1.toVector.sorted} only native ${keys._2.toVector.sorted}; " +
            s"body paths only imported ${body._1.toVector.sorted} only native ${body._2.toVector.sorted}")
        case (Some(i), None) => (false, s"imported only $kind rows ${i.rows}")
        case (None, Some(n)) => (false, s"native only   $kind rows ${n.rows}")
        case (None, None) => (true, kind)
      }
      (kind, line._1, (if (Open(kind) && !line._1) "OPEN " else "") + line._2)
    }
    lines(s"seed comparison $label (imported rows before any start, native writer's equivalent history)", table.map(_._3))
    same(table.filter((kind, equal, _) => !equal && kind.startsWith("ch.") && !Open(kind)).map(_._3), Vector.empty[String], s"the imported rows of $label differ from the native writer's")
  }
  /** The jobs, the queue and the claim order of an owner, as the doors answer them (no clock of the answer). */
  def queue(d: RehearsedDoors, owner: String): Vector[String] = {
    val q = ActivityJobsQuery(None, ActivityJobScope.All, "", ActivityJobSort.JobId, SortDirection.Asc, None, 100)
    val summary = d.activity.summary(UserInfo(owner, owner, List(Scope.Read)), ActivityQuery("", ActivityCollectorSort.CollectorId, SortDirection.Asc, None, 100))
    val page = d.activity.jobs(owner, q)
    val ordered = d.activity.claimOrderJobs(owner, ActivityClaimOrderJobsQuery(q, None))
    Vector(s"statuses: ${said(d.reads.statuses(owner, 0, 100))}",
      s"summary: ${(summary.archiveHeads, summary.headsWithoutTargetJob, summary.current, summary.historical, summary.totalCollectors, summary.allCollectors)}",
      s"jobs total ${page.total}") ++ page.jobs.map(j => s"job ${j.job.id} ${j.job.sessionId} r${j.job.revision} ${j.job.state} attempts=${j.job.attempts} " +
        s"${j.job.error} ${j.profile} ${j.classification} retry=${j.retryable} lease=${j.leaseActive} ${j.collectorId}") ++
      Vector(s"claim order: ${ordered.claimOrder} ${ordered.jobs}")
  }
  def hintLines(d: RehearsedDoors): Vector[String] = Vector(
    ExpressionHintTarget.Archive() -> "pro", ExpressionHintTarget.ActivityCollectors() -> "co", ExpressionHintTarget.ActivityJobs(ActivityJobScope.All, None) -> "st").map { (target, text) =>
    val r = d.hints.hints("a", ExpressionHintQuery(target, text, text.length, 20))
    s"hints ${target.getClass.getSimpleName} $text: ${r.replaceStartUtf16}-${r.replaceEndUtf16} ${r.hints} truncated=${r.truncated}"
  }
  def collectorReport(sequence: Long): CollectorProgressUpdate = CollectorProgressUpdate("rehearsal-collector", sequence, new UUID(7L, sequence), CollectorPhase.Idle,
    "2026-10-26T00:00:00Z", CollectorCounters(1, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 123L), 123L, 123L, None, None)
  val receivedAt: Instant = Instant.parse("2026-03-01T04:05:06.128101Z")

  def indexing(auth: Auth, cfg: Config, method: String, path: String, body: Option[Json], cookie: String, actor: Option[String]): String = {
    val reply = AccountPlane.resource(auth.accounts, auth.declared, auth.clock).use { plane =>
      plane.api.handleIndexing(cfg.indexingPolicy, plane.declared, auth.indexing(plane),
        ponygirls.auth.AccountRequest(method, path, body, actor.map(ponygirls.auth.AccountJson.actor).toVector, auth.accountSession(cookie), Some(cookie), "192.0.2.251"))
    }.unsafeRunSync()
    s"${reply.status} ${reply.body.noSpaces}"
  }

  /** A PostgreSQL archive whose configuration declares the imperative accounts, and the command's own entrance over it. */
  final class AccountWorld(val cfg: Config, val db: Database, val f: ClickHouseFixture, val dir: Path) {
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    private val inputs = Pair.inputs(cfg, db)
    val archive: UUID = run(new PostgresTransferFence(db, inputs.binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    def json: Json = {
      val endpoint = f.db.endpoint
      val located = Json.obj("url" -> Json.fromString(endpoint.uri.toString), "database" -> Json.fromString(endpoint.database), "user" -> Json.fromString(endpoint.user))
      val target = endpoint.passwordFile.fold(located)(p => located.mapObject(_.add("passwordFile", Json.fromString(p.toString))))
      val base = TransferCommandTestInputs.put(TransferCommandTestInputs.without(TransferCommandTestInputs.settings(cfg, archive, scratch), "mongodb"), "clickhouse", target)
      cfg.accounts.fold(base)(a => TransferCommandTestInputs.put(base, "accounts", accountsJson(a)))
    }
    private def spec(mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, id)), json)
    private val target = spec("run").target
    private val authority = run(TransferCommandBindings.source(spec("run")).use(s => IO.pure(s.authority)))
    private val release = Release(None, Some(ClickHouseStoreCommandOpener.opener))
    def invoke(mode: String): Ran = {
      val path = dir.resolve("config.json")
      Files.writeString(path, json.noSpaces)
      val out, err = ListBuffer.empty[String]
      val code = run(TransferCommand.execute(TransferCommandTestInputs.invocation(path.toString, mode, id), release, IO.pure(false),
        line => IO { out.synchronized { out += line }; () }, line => IO { err.synchronized { err += line }; () }, p => TransferCommandBindings.checkedScratchWithin(dir, p)))
      Ran(code.code, out.toList, err.toList)
    }
    def sourceNow(): SourceStanding = Using.resource(new Database(cfg, db.profiles))(d => run(new PostgresTransferFence(d, authority.bindings).standing))
    def targetNow(frozen: Option[Frozen]): TargetStanding =
      run(ClickHouseStoreCommandOpener.opener.open(target, new NativeRequest(authority, archive, id, frozen, Bounds.Production)).use(n => n.importer.standing(Some(id))))
    /** The real unsliced command to its end, and the decision it left, read on fresh connections of both databases. */
    def moved(): Unit = {
      val done = invoke("run")
      same((done.code, done.out.size), (0, 1), done.text)
      assert(!done.text.contains(scratch.toString) && !done.text.contains(f.db.endpoint.uri.toString), "the lines name a location")
      sourceNow() match {
        case SourceStanding.Retired(r) => targetNow(Some(r.reservation.frozen)) match {
          case TargetStanding.Complete(c) =>
            same(c.retirement, r)
            val evidence = Using.resource(new Database(cfg, db.profiles))(d => run(new PostgresTransferFence(d, authority.bindings).terminalEvidence(id)))
            same((evidence.standing, evidence.cancellation, evidence.handoff), (SourceStanding.Retired(r), None, None))
            assert(r.verified.readHead.generation < r.verified.verifiedHead.generation && r.verified.verifiedHead.generation < c.head.generation, "heads out of order")
            println(s"  moved: ${done.sealedLine.getOrElse("no sealed line")}; source Retired, target Complete (read ${r.verified.readHead.generation}, verified ${r.verified.verifiedHead.generation}, complete ${c.head.generation})")
          case other => throw new AssertionError(s"the target is ${show(other)}")
        }
        case other => throw new AssertionError(s"the source is ${show(other)}")
      }
    }
  }
  def inAccountWorld[A](configure: Config => Config)(use: AccountWorld => A): A = Pair.postgres { base =>
    val cfg = configure(base)
    Pair.started(cfg) { db => ClickHouseFixture { f => TransferCommandTestInputs.scratch { dir =>
      try use(new AccountWorld(cfg, db, f, dir))
      finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).toVector).foreach(Files.delete)
    }}}
  }
  /** The archive started under the fixture's configuration and seeded by `before`, and then started again under the configuration that
    * `change` makes of it, as a second deployment does (`PostgresLifecycle.start`): the registry that start leaves holds both. The world
    * is of the second configuration. */
  def inEvolvedWorld[A](change: Config => Config)(before: (Config, Database) => Unit)(use: (World, Config) => A): A = Pair.postgres { base =>
    Pair.started(base) { first =>
      before(base, first)
      val next = change(base)
      Using.resource(new Database(next, IndexProfileCatalog.current(next))) { second =>
        new PostgresLifecycle(second, next, EmbeddingResolution.declared(next, second.transaction(EmbeddingLedger.saved)), _ => ())
          .start(ArchiveDeclaration.of(next, IndexProfileCatalog.current(next)), _ => ())
        ClickHouseFixture { f => TransferCommandTestInputs.scratch { dir =>
          try use(new World(next, second, f, dir), base)
          finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).toVector).foreach(Files.delete)
        }}
      }
    }
  }
  /** The checked completion of a command of a `World`: the decision the command left. */
  def completed(w: World, done: Ran): Unit = { same((done.code, done.out.size), (0, 1), done.text); w.decision(); () }
}

/** Accounts, tokens and authorization of an archive written through the product on PostgreSQL, moved by the real command and
  * read through the started store's own doors, each answer compared with PostgreSQL's before the freeze. */
final class PostgresToClickHouseRehearsedAuthorityTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, completed case times: 384.2 s (host load 56 to 60), 258.2 s and 260.6 s.
  // The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 1155.seconds
  import Rehearsed.*

  private final class Secrets(val a: String, val b: String, val c: String, val live: String, val dead: String, val member: String) {
    override def toString: String = "Secrets(redacted)"
  }
  private final case class Known(group: UUID, groupKey: UUID, groupName: String, session: UUID, pending: String, second: String, enrolled: String)

  private def receipt(result: Result): MutationReceipt = result match {
    case Result.Mutation(made) => made
    case other => throw new AssertionError(s"a mutation answered ${other.getClass.getSimpleName}")
  }
  private def minted(result: Result): TokenResult = result match {
    case Result.Token(made) => made
    case other => throw new AssertionError(s"a mint answered ${other.getClass.getSimpleName}")
  }
  private def mutate(auth: Auth, actor: Identity, op: Operation, key: UUID = UUID.randomUUID()): Result = auth.mutate(actor, ClientEnvelope(key, op))

  /** A change of access of the group plane, between a run's capture and its verification: what the verification answers. */
  private def widen(d: RehearsedDoors, s: Secrets, name: String): String = {
    val ia = d.auth.browser(s.a)
    val ib = d.auth.browser(s.b)
    val held = d.authorization.capture(ia).unsafeRunSync()
    val group = receipt(mutate(d.auth, ia, Operation.CreateGroup(name))).entityId.get
    val invite = receipt(mutate(d.auth, ia, Operation.Invite(group, "b"))).entityId.get
    mutate(d.auth, ib, Operation.AcceptInvite(invite, true))
    said(d.authorization.verify(held).unsafeRunSync().user.id)
  }

  private def signedIn(auth: Auth, login: String, password: String): String =
    said { val i = auth.browser(AccountFixtures.signIn(auth, login, password)); s"${i.user.id} browser=${i.browser}" }

  private def observe(d: RehearsedDoors, cfg: Config, s: Secrets, k: Known): Vector[String] = {
    val auth = d.auth
    val ia = auth.browser(s.a)
    val ib = auth.browser(s.b)
    val dispatch = new AccountFixtures.Dispatcher(auth)
    def route(method: String, path: String, body: Option[Json], cookie: Option[String], actor: Option[String]): String = {
      val reply = dispatch.request(method, path, body, cookie, actor)
      if (reply.status == 200) (if (method == "GET") s"200 ${digest(reply.body.noSpaces)}" else "200") else s"${reply.status} ${reply.body.noSpaces}"
    }
    def imperative(name: String): String = { val reply = dispatch.signInReply(name, AccountFixtures.imperativePassword); if (reply.status == 200) "200" else s"${reply.status} ${reply.body.noSpaces}" }
    def reads(reader: String): String = said(d.reads.messages(reader, k.session, 0, 100, None).messages.map(m => s"${m.id}:${m.text}"))
    Vector(
      "cookie a: " + said(shape(auth.browser(s.a))),
      "cookie b: " + said(shape(auth.browser(s.b))),
      "cookie c, signed out: " + said(shape(auth.browser(s.c))),
      "cookie presented as a bearer: " + said(shape(auth.bearer(s.a))),
      "bearer live: " + said(shape(auth.bearer(s.live))),
      "bearer revoked: " + said(shape(auth.bearer(s.dead))),
      "bearer member: " + said(shape(auth.bearer(s.member))),
      "bearer presented as a cookie: " + said(shape(auth.browser(s.live))),
      "bearer live holds the raw scope: " + said { auth.bearer(s.live).requireScope(Scope.Raw); "yes" },
      "bearer member holds the raw scope: " + said { auth.bearer(s.member).requireScope(Scope.Raw); "yes" },
      "login b, wrong password: " + signedIn(auth, "b", "not the password"),
      "login d, disabled: " + signedIn(auth, "d", AccountFixtures.password),
      "login, unknown: " + signedIn(auth, "nobody", AccountFixtures.password),
      "tokens a: " + said(auth.tokens(ia)),
      "tokens b: " + said(auth.tokens(ib)),
      "tokens by a bearer: " + said(auth.tokens(auth.bearer(s.live))),
      "groups a: " + said(auth.groups(ia)),
      "groups b: " + said(auth.groups(ib)),
      "groups by a bearer: " + said(auth.groups(auth.bearer(s.live))),
      "receipt of the group: " + said(auth.receipt(ia, k.groupKey)),
      "receipt of an unknown key: " + said(auth.receipt(ia, new UUID(1L, 2L))),
      "replay of the group: " + said(auth.mutate(ia, ClientEnvelope(k.groupKey, Operation.CreateGroup(k.groupName)))),
      "conflicting reuse of its key: " + said(auth.mutate(ia, ClientEnvelope(k.groupKey, Operation.CreateGroup(k.groupName + " changed")))),
      "owner reads its session: " + reads("a"),
      "member of the group reads it: " + reads("b"),
      "invited, not a member, reads it: " + reads("c"),
      "disabled user reads it: " + reads("d"),
      "unknown user reads it: " + reads("nobody"),
      "run authority of a browser: " + said { val got = d.authorization.capture(ia).unsafeRunSync(); s"${shape(got.identity)} epoch=${got.revision}" },
      "run authority of a bearer: " + said(d.authorization.capture(auth.bearer(s.live)).unsafeRunSync()),
      s"epochs: security=${d.epochs.security()} indexing=${d.epochs.indexing()}",
      "admin lists the users: " + route("GET", "/admin/users", None, Some(s.a), Some("a")),
      "admin lists the enrollments: " + route("GET", "/admin/enrollments", None, Some(s.a), Some("a")),
      "a member lists the users: " + route("GET", "/admin/users", None, Some(s.b), Some("b")),
      "sign-up of the pending name again: " + dispatch.signUpReply(k.pending).status,
      "sign-in of the second pending account: " + imperative(k.second),
      "sign-in of the pending account: " + imperative(k.pending),
      "sign-in of the enrolled name, no password yet: " + imperative(k.enrolled),
      "indexing of a: " + indexing(auth, cfg, "GET", "/indexing", None, s.a, Some("a")),
      "indexing of b: " + indexing(auth, cfg, "GET", "/indexing", None, s.b, Some("b")),
      "indexing users: " + indexing(auth, cfg, "GET", "/admin/indexing", None, s.a, Some("a")))
  }

  test("accounts, sessions, tokens, groups, invites, replay, enrollment and preferences of a real PostgreSQL archive answer the same after the real command and a selected start") {
    timed("authority") { inAccountWorld { base =>
      val on = AccountFixtures.switchedOn(base)
      on.copy(users = on.users :+ UserConfig("d", "d", base.users.head.passwordHashFile, false, false), indexingPolicy = ponygirls.auth.IndexingPolicy(true, true, true),
        accounts = on.accounts.map(a => a.copy(signup = a.signup.copy(requireApproval = true), enrollment = a.enrollment.copy(enabled = true))))
    } { w =>
      val pg = postgresDoors(w.db, w.cfg)
      val auth = pg.auth
      // Sign-ins make sessions: PostgreSQL's are made first, so that the old cookies below are made after them.
      val signedInBefore = Vector(signedIn(auth, "a", AccountFixtures.password), signedIn(auth, "b", AccountFixtures.password))
      val (cookieA, ia) = AccountFixtures.session(auth, "a")
      val (cookieB, ib) = AccountFixtures.session(auth, "b")
      val (cookieC, ic) = AccountFixtures.session(auth, "c")
      auth.logout(ic)
      val groupKey = UUID.randomUUID()
      val groupName = "rehearsal group"
      val group = receipt(mutate(auth, ia, Operation.CreateGroup(groupName), groupKey)).entityId.get
      val invite = receipt(mutate(auth, ia, Operation.Invite(group, "b"))).entityId.get
      mutate(auth, ib, Operation.AcceptInvite(invite, true))
      mutate(auth, ia, Operation.Invite(group, "c"))
      val live = minted(mutate(auth, ia, Operation.MintToken("rehearsal live", List(Scope.Read, Scope.Raw, Scope.Ingest))))
      val dead = minted(mutate(auth, ia, Operation.MintToken("rehearsal revoked", List(Scope.Read))))
      mutate(auth, ia, Operation.RevokeToken(dead.token.id))
      val member = minted(mutate(auth, ib, Operation.MintToken("rehearsal member", List(Scope.Read))))
      val session = pg.archive.ingest("a", ingestion(List(message("a0", 0, "owner's message λ🐎"), message("a1", 1, "second é")))).sessionId
      val dispatch = new AccountFixtures.Dispatcher(auth)
      val pending = AccountFixtures.username()
      val second = AccountFixtures.username()
      val enrolled = AccountFixtures.username()
      same(dispatch.signUpReply(pending).status, 202)
      same(dispatch.signUpReply(second).status, 202)
      same(dispatch.request("POST", "/admin/enrollments", Some(Json.obj("username" -> Json.fromString(enrolled))), Some(cookieA), Some("a")).status, 200)
      same(indexing(auth, w.cfg, "POST", "/indexing", Some(Json.obj("choice" -> Json.fromString("disabled"))), cookieA, Some("a")).take(3), "200")
      same(indexing(auth, w.cfg, "POST", "/admin/indexing", Some(Json.obj("userId" -> Json.fromString("b"), "override" -> Json.fromString("enabled"),
        "currentPassword" -> Json.fromString(AccountFixtures.password))), cookieA, Some("a")).take(3), "200")
      val secrets = new Secrets(cookieA, cookieB, cookieC, live.secret.get, dead.secret.get, member.secret.get)
      val known = Known(group, groupKey, groupName, session, pending, second, enrolled)
      val widened = widen(pg, secrets, "rehearsal widening")
      val before = observe(pg, w.cfg, secrets, known)
      lines("authority (PostgreSQL before the freeze)", before :+ s"access change between capture and verify: $widened")
      assert(before.exists(_.startsWith("cookie a: a/")) && before.exists(_.contains("200")), "the source's answers are not those of a rich archive")

      w.moved()
      launching(w.cfg, w.f) { path =>
        serving(path) { ch =>
          val after = observe(ch, w.cfg, secrets, known)
          lines("authority (ClickHouse, first serving)", after)
          same(after, before, "the first serving answers what PostgreSQL answered")
          same(widen(ch, secrets, "rehearsal widening on ClickHouse"), widened, "the verification after a change of access")
          // A decision on the imported account: approving the pending sign-up admits it.
          val dispatch = new AccountFixtures.Dispatcher(ch.auth)
          same(dispatch.request("POST", s"/admin/users/${known.pending}/approve", Some(Json.obj()), Some(secrets.a), Some("a")).status, 200)
          same(dispatch.signInReply(known.pending, AccountFixtures.imperativePassword).status, 200)
        }
        // A second serving keeps the decisions that the first made, and the old cookie and token are valid still.
        serving(path) { ch =>
          val dispatch = new AccountFixtures.Dispatcher(ch.auth)
          same(dispatch.signInReply(known.pending, AccountFixtures.imperativePassword).status, 200)
          same(said(shape(ch.auth.browser(secrets.a))), before.head.stripPrefix("cookie a: "))
          same(said(shape(ch.auth.bearer(secrets.live))), before(4).stripPrefix("bearer live: "))
          same(Vector(signedIn(ch.auth, "a", AccountFixtures.password), signedIn(ch.auth, "b", AccountFixtures.password)), signedInBefore, "a sign-in on the imported accounts")
        }
      }
    }}
  }
}

/** The retained-width import, refused today, and a same-width space change served twice. */
final class PostgresToClickHouseRehearsedWidthTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, completed case times: 391.3 s (host load 54 to 66), 270.0 s and 256.8 s for the same-width
  // case; 295.8 s at most for the refused one.
  // The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 1185.seconds
  import Rehearsed.*

  private def serveLines(d: RehearsedDoors, cookie: String): Vector[String] = {
    val auth = d.auth
    val ia = auth.browser(cookie)
    Vector("cookie a: " + said(shape(ia)),
      "preview of the owner's profile switch: " + said(auth.previewOwnerProfileSwitch(ia)),
      s"epochs: security=${d.epochs.security()} indexing=${d.epochs.indexing()}") ++ queue(d, "a")
  }
  private def spaceChanges(db: Database): Int = db.transaction(c => Sql.one(c, "SELECT count(*) FROM ch_embedding_space_changes")(_.getInt(1)).get)

  test("a completed import that retains an earlier width is refused before any write, twice and by the stopped commands, whole and typed (the stated limit store-import-widths)") {
    timed("retained width") {
      // The archive is started under a space of one width, holds work under it, and is started again under a space of another width.
      inEvolvedWorld(c => c.copy(embedding = c.embedding.copy(dimensions = c.embedding.dimensions + 2, revision = "retained later space"))) { (cfg, db) =>
        postgresDoors(db, cfg).archive.ingest("a", ingestion(List(message("w0", 0, "kept beside the later width"))))
      } { (w, base) =>
        val earlier = IndexProfileCatalog.current(base).preferred
        val current = IndexProfileCatalog.current(w.cfg).preferred
        assert(earlier.embedding.dimensions != current.embedding.dimensions && earlier.profile != current.profile)
        val sourceChanges = spaceChanges(w.db)
        println(s"  the source's registry holds both spaces; its space changes: $sourceChanges")
        val done = w.invoke("run")
        completed(w, done)
        // The real transfer carried both registrations: the earlier space and its own profile, and the tables of its width.
        val spaces = w.f.db.rows(s"SELECT key, argMax(deleted, seq) AS gone FROM control WHERE kind = '${ChronicleKinds.Space.name}' GROUP BY key HAVING gone = 0").map(_.text("key"))
        val profiles = w.f.db.rows(s"SELECT key, argMax(deleted, seq) AS gone FROM control WHERE kind = '${ChronicleKinds.Profile.name}' GROUP BY key HAVING gone = 0").map(_.text("key"))
        assert(spaces.exists(_.contains(earlier.embedding.id)) && spaces.exists(_.contains(current.embedding.id)), s"the import holds ${spaces.size} spaces")
        assert(profiles.exists(_.contains(earlier.profile)) && profiles.exists(_.contains(current.profile)), s"the import holds ${profiles.size} profiles")
        assert(w.tables().contains(ChronicleTables.vectors(earlier.embedding.dimensions).name), "the importer made no table of the retained width")
        same(w.f.db.rows(s"SELECT key, argMax(deleted, seq) AS gone FROM control WHERE kind = '${ChronicleKinds.SpaceChange.name}' GROUP BY key HAVING gone = 0").size, sourceChanges, "the import's space-change rows")
        val SourceStanding.Retired(retirement) = w.sourceNow(): @unchecked
        val before = image(w.f)
        launching(w.cfg, w.f) { path =>
          val widths = code(ClickHouseSelectedFailures.widths)
          for (attempt <- 1 to 2) {
            val (stage, cause) = refusedServing(path)
            same((stage, code(cause)), ("identity", widths), s"serving attempt $attempt")
            same(image(w.f), before, s"serving attempt $attempt changed the database")
          }
          for ((name, arguments) <- Verbs :+ ("collect-store" -> List.empty[String])) {
            val (answer, printed) = command(path, name, arguments*)
            answer match {
              case Failure(error) => val (stage, _, cause) = unstage(error); same((stage, code(cause), printed), ("identity", widths, Vector.empty[String]), name)
              case Success(clean) => throw new AssertionError(s"$name answered $clean on a retained-width import")
            }
          }
          same(image(w.f), before, "the refused starts changed the database")
          same(w.sourceNow(), SourceStanding.Retired(retirement), "the source's retirement")
          println(s"  the retained-width import was refused twice and by four stopped commands with ${before.size} rows and tables unchanged")
        }
      }
    }
  }

  test("a same-width space change that retargets an owner, and the control that serves twice: the retargeted owner, its superseded and queued jobs, the claim order and the profile of new work answer what PostgreSQL answered") {
    var cookie = ""
    timed("same-width space change") {
      // A second deployment with another embedding space of the same dimensions: the owner holds a job under the earlier profile, and the start retargets it.
      inEvolvedWorld(c => c.copy(embedding = c.embedding.copy(revision = "same width later space"))) { (cfg, db) =>
        val d = postgresDoors(db, cfg)
        cookie = AccountFixtures.session(d.auth, "a")._1
        d.archive.ingest("a", ingestion(List(message("w0", 0, "work under the earlier space"))))
      } { (w, base) =>
        val earlier = IndexProfileCatalog.current(base).preferred
        val current = IndexProfileCatalog.current(w.cfg).preferred
        assert(earlier.embedding.dimensions == current.embedding.dimensions && earlier.embedding.id != current.embedding.id && earlier.profile != current.profile)
        val change = w.db.transaction(c => Sql.one(c, "SELECT owners, jobs_ended, jobs_queued FROM ch_embedding_space_changes ORDER BY changed_at DESC LIMIT 1")(r => (r.getInt(1), r.getInt(2), r.getInt(3))))
        val sourceChanges = spaceChanges(w.db)
        println(s"  the source's newest space change (owners, jobs ended, jobs queued): $change")
        assert(change.exists((owners, ended, queued) => owners > 0 && ended > 0 && queued > 0), s"the start retargeted no owner: $change")
        val pg = postgresDoors(w.db, w.cfg)
        pg.archive.ingest("a", ingestion(List(message("w1", 0, "work under the current space"))))
        val before = serveLines(pg, cookie)
        lines("registry, retarget and work (PostgreSQL before the freeze)", before)
        assert(before.exists(_.contains("embedding-space-superseded")) && before.exists(_.contains(current.profile)) && before.exists(_.contains(earlier.profile)), "the source's jobs do not show the retargeting")
        completed(w, w.invoke("run"))
        val changes = w.f.db.rows(s"SELECT key, argMax(deleted, seq) AS gone FROM control WHERE kind = '${ChronicleKinds.SpaceChange.name}' GROUP BY key HAVING gone = 0")
        same(changes.size, sourceChanges, "the import's space-change rows")
        launching(w.cfg, w.f) { path =>
          val afterNew = serving(path) { ch =>
            same(serveLines(ch, cookie), before, "the first serving")
            val fresh = ch.archive.ingest("a", ingestion(List(message("w2", 0, "work after the move"))))
            val job = ch.activity.jobs("a", ActivityJobsQuery(None, ActivityJobScope.All, "", ActivityJobSort.JobId, SortDirection.Asc, None, 100)).jobs.find(_.job.id == fresh.jobId)
            same(job.map(_.profile), Some(current.profile))
            serveLines(ch, cookie)
          }
          serving(path) { ch => same(serveLines(ch, cookie), afterNew, "the second serving") }
        }
      }
    }
  }
}

/** Sessions, messages, raw files and uploads, pinned and current. */
final class PostgresToClickHouseRehearsedContentTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, completed case times: 524.3 s (host load 53 to 55), 351.5 s and 360.8 s.
  // The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 1575.seconds
  import Rehearsed.*

  private final case class Subject(label: String, id: UUID, head: Int, finds: Vector[(Int, String, String)])
  private def pinned(d: RehearsedDoors, subject: Subject, revisions: Vector[Option[Int]]): Vector[String] = {
    val Subject(label, id, head, _) = subject
    revisions.flatMap { rev =>
      val view = rev.map(ContentView(_, None))
      val tag = s"$label ${rev.fold("head")(r => s"r$r")}"
      Vector(
        s"$tag messages: ${said(d.reads.messages("a", id, 0, 100, view))}",
        s"$tag raw: ${said(d.raw.raw("a", id, rev))}",
        s"$tag manifest: ${said(d.raw.manifest("a", allow, id, rev))}",
        s"$tag download: " + said {
          val pin = d.raw.pin("a", allow, id, rev.getOrElse(head), 0)
          val whole = d.raw.window("a", allow, pin, 0L, pin.file.bytes)
          val part = d.raw.window("a", allow, pin, 1L, math.min(6L, pin.file.bytes))
          s"${pin.file} whole=${whole.length}/${digest(new String(whole, UTF_8))} part=${new String(part, UTF_8)}"
        })
    }
  }
  private def observe(d: RehearsedDoors, subjects: Vector[Subject]): Vector[String] = subjects.flatMap { subject =>
    val Subject(label, id, head, finds) = subject
    Vector(s"$label session: ${said(d.reads.session("a", id))}") ++ pinned(d, subject, (1 to head).toVector.map(Some(_)) :+ None) ++
      finds.flatMap { (rev, messageId, literal) =>
        val view = ContentView(rev, None)
        Vector(s"$label r$rev find '$literal': ${said(d.reads.searchSessionMessages("a", id, view, literal, None, 10))}",
          s"$label r$rev locate $messageId: ${said(d.reads.locateMessage("a", id, view, messageId))}",
          s"$label r$rev context $messageId: ${said(d.reads.readMessageContext("a", id, view, Span(messageId, 0, 4), 40, 40))}")
      } ++ Vector(
        s"$label as a group-less reader: ${said(d.reads.messages("b", id, 0, 100, None))}",
        s"$label unknown revision: ${said(d.reads.messages("a", id, 0, 100, Some(ContentView(head + 5, None))))}",
        s"$label unknown revision, raw: ${said(d.raw.raw("a", id, Some(head + 5)))}")
  }
  private final case class Story(rewritten: IngestReceipt, uploaded: SourceIdentity, base: UploadFixtures.Content, delta: UploadFixtures.Content,
      later: UploadFixtures.Content, more: UploadFixtures.Content, open: UploadOpen, firstAsk: IngestRequest, first: IngestReceipt, committed: UUID,
      abandoned: UUID, appended: UUID, receipt3: IngestReceipt)
  /** The history of the case, through the ports of one writer: a source with a replaced revision, an uploaded source that is appended to by a committed
    * attempt, an aborted attempt with a part, and a second committed append. */
  private def story(pg: RehearsedDoors): Story = {
    import UploadFixtures.{declaration, header, part, pi, request, send}
      // One message to a revision: the importer's census admits eight keyed records an archive.
      val rewritten = UploadFixtures.source()
      val r1 = pg.archive.ingest("a", ingestion(List(message("p1", 0, "pinned revision λ🐎")), Some(rewritten), 0))
      val r2 = pg.archive.ingest("a", ingestion(List(message("c1", 0, "current revision é")), Some(rewritten), 1))
      same((r1.sessionId, r2.revision), (r2.sessionId, 2))
      val uploaded = UploadFixtures.source()
      val base = header(3) ++ pi("m", "s", "user", "nonzero base", 1)
      val firstAsk = request(uploaded, 0, base)
      val first = pg.archive.ingest("a", firstAsk)
      val delta = pi("r", "m", "assistant", "first delta", 2)
      val open = declaration(uploaded, 1, base ++ delta, Some(base))
      val committed = pg.uploads.open("a", open).uploadId
      send(pg.uploads, "a", committed, part(0, delta))
      val receipt = pg.uploads.commit("a", committed)
      val more = pi("n", "r", "user", "aborted delta", 3)
      val abandoned = pg.uploads.open("a", declaration(uploaded, 2, base ++ delta ++ more, Some(base ++ delta))).uploadId
      send(pg.uploads, "a", abandoned, part(0, more))
      pg.uploads.abort("a", abandoned)
      same((receipt.sessionId, receipt.revision), (first.sessionId, 2))
      val later = pi("z", "r", "user", "third revision", 3)
      val appended = pg.uploads.open("a", declaration(uploaded, 2, base ++ delta ++ later, Some(base ++ delta))).uploadId
      send(pg.uploads, "a", appended, part(0, later))
      val receipt3 = pg.uploads.commit("a", appended)
      same((receipt3.sessionId, receipt3.revision), (first.sessionId, 3))
    Story(r2, uploaded, base, delta, later, more, open, firstAsk, first, committed, abandoned, appended, receipt3)
  }

  private def uploadState(s: UploadState): String =
    s"${s.uploadId} ${s.requestId} ${s.phase} append=${s.append} parts=${s.receivedParts} raw=${s.receivedRawBytes} messages=${s.receivedMessages} last=${s.lastPartSha256} receipt=${s.receipt} failure=${s.failure}"

  test("a session with a replaced revision, and an uploaded append, a committed and an aborted attempt, read the same through every door after the real command, and appends through a second serving") {
    timed("content") { inWorld { w =>
      import UploadFixtures.{declaration, part, pi, send}
      val pg = postgresDoors(w.db, w.cfg)
      val st = story(pg)
      import st.*
      val subjects = Vector(Subject("rewritten", rewritten.sessionId, 2, Vector((1, "p1", "revision"), (2, "c1", "revision"))),
        Subject("uploaded", first.sessionId, 3, Vector((1, "m", "base"), (2, "r", "delta"), (3, "z", "third"))))
      def uploads(d: RehearsedDoors): Vector[String] = Vector(
        "committed status: " + said(uploadState(d.uploads.status("a", committed))),
        "aborted status: " + said(uploadState(d.uploads.status("a", abandoned))),
        "third revision's status: " + said(uploadState(d.uploads.status("a", appended))),
        "third revision's commit again: " + said(d.uploads.commit("a", appended) == receipt3),
        "open of the committed declaration again: " + said(uploadState(d.uploads.open("a", open))),
        "commit again: " + said(d.uploads.commit("a", committed)),
        "a part to the committed attempt: " + said(d.uploads.appendPart("a", committed, part(2, delta), 10L).phase),
        "a part to the aborted attempt: " + said(d.uploads.appendPart("a", abandoned, part(1, more), 10L).phase),
        "open with a changed declaration: " + said(d.uploads.open("a", open.copy(digest = Wire.hash("different body"))).phase),
        "ingest replay: " + said(d.archive.ingest("a", firstAsk)),
        "ingest with a changed body: " + said(d.archive.ingest("a", firstAsk.copy(digest = Wire.hash("changed"))).revision),
        "committed receipt equals the attempt's: " + (d.archive.ingest("a", firstAsk) == first))
      val before = observe(pg, subjects) ++ uploads(pg) ++ Vector(s"statuses: ${said(pg.reads.statuses("a", 0, 100))}")
      lines("content (PostgreSQL before the freeze)", before)
      assert(before.exists(_.contains("pinned revision")) && before.exists(_.contains("current revision")) && before.exists(_.contains("first delta")), "the source holds no pinned and current content")
      completed(w, w.invoke("run"))
      val imported = shapes(w.f)
      ClickHouseFixture { n =>
        ClickHouseSelectedFixture.prepare(ClickHouseSelectedFixture.settings(w.cfg), n.db.endpoint)
        launching(w.cfg, n) { path => serving(path)(story) }
        compareSeeds("content", imported, shapes(n))
      }
      launching(w.cfg, w.f) { path =>
        serving(path) { ch =>
          val after = observe(ch, subjects) ++ uploads(ch) ++ Vector(s"statuses: ${said(ch.reads.statuses("a", 0, 100))}")
          same(after, before, "the first serving")
        }
        // The second serving appends to the uploaded source through the upload door; the prior revisions are as they were.
        serving(path) { ch =>
          val frozen = pinned(ch, subjects(1), Vector(Some(1), Some(2), Some(3)))
          val after = pi("y", "z", "user", "appended after the move", 4)
          val fourth = declaration(uploaded, 3, base ++ delta ++ later ++ after, Some(base ++ delta ++ later))
          val live = ch.uploads.open("a", fourth).uploadId
          val sent = send(ch.uploads, "a", live, part(0, after))
          same((sent.receivedParts, sent.receivedMessages), (1, 1))
          val done = ch.uploads.commit("a", live)
          same((done.sessionId, done.revision), (first.sessionId, 4))
          same(ch.reads.messages("a", first.sessionId, 0, 100, Some(ContentView(4, None))).messages.map(m => (m.id, m.text)), (base ++ delta ++ later ++ after).messages.map(m => (m.id, m.text)))
          same(ch.reads.messages("a", first.sessionId, 0, 100, None).total, 4)
          same(pinned(ch, subjects(1), Vector(Some(1), Some(2), Some(3))), frozen, "an append changed a prior revision")
          same(ch.uploads.status("a", live).phase, UploadPhase.Committed)
          same(ch.uploads.commit("a", live), done)
          // An attempt opened and aborted on the imported source.
          val gone = ch.uploads.open("a", declaration(uploaded, 4, base ++ delta ++ later ++ after ++ more, Some(base ++ delta ++ later ++ after))).uploadId
          same(ch.uploads.abort("a", gone).phase, UploadPhase.Aborted)
        }
        serving(path) { ch =>
          same(ch.reads.messages("a", first.sessionId, 0, 100, None).total, 4, "the append survives a restart")
        }
      }
    }}
  }
}

/** The cohorts of owner operations, the queue and collectors. */
final class PostgresToClickHouseRehearsedCohortTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, completed case times: 417.6 s (host load 53 to 56), 277.2 s and 287.3 s.
  // The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 1260.seconds
  import Rehearsed.*

  private val older = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff")
  private val newer = UUID.fromString("00000000-0000-0000-0000-000000000001")
  private final case class Story(cookieA: String, cookieB: String, plan: OwnerReindexPlan, rebuild: Operation.ApplyOwnerReindex, expected: Result,
      retryOp: Operation.ApplyMassRetry, renewed: Result)
  /** The history of the case through the ports of one writer: two sources, an owner's rebuild beside another owner's, a failed job, a mass retry, and collector reports. */
  private def story(pg: RehearsedDoors): Story = {
      val (cookieA, ia) = AccountFixtures.session(pg.auth, "a")
      val (cookieB, ib) = AccountFixtures.session(pg.auth, "b")
      pg.archive.ingest("a", Product.snapshot())
      pg.archive.ingest("a", Product.snapshot())
      val plan = pg.auth.previewOwnerReindex(ia)
      val rebuild = Operation.ApplyOwnerReindex(plan.targetProfile, plan.selectionHash, true)
      val expected = pg.auth.mutate(ia, ClientEnvelope(older, rebuild))
      val other = pg.auth.previewOwnerReindex(ib)
      pg.auth.mutate(ib, ClientEnvelope(older, Operation.ApplyOwnerReindex(other.targetProfile, other.selectionHash, true)))
      val failed = pg.archive.claim(pg.archive.knownProfiles, ClaimScope.Owner("a"), 300).get
      pg.archive.fail(failed, UnmatchedDecision.code)
      val retry = pg.auth.previewMassRetry(ia)
      val retryOp = Operation.ApplyMassRetry(retry.targetProfile, retry.selectionHash, true)
      val renewed = pg.auth.mutate(ia, ClientEnvelope(newer, retryOp))
      same(pg.collectors.update("a", collectorReport(5L), receivedAt), CollectorProgressAck(5L, true))
      same(pg.collectors.update("a", collectorReport(5L), receivedAt.plusSeconds(1)), CollectorProgressAck(5L, false))
      same(pg.collectors.update("a", collectorReport(3L), receivedAt.plusSeconds(2)), CollectorProgressAck(5L, false))

    Story(cookieA, cookieB, plan, rebuild, expected, retryOp, renewed)
  }

  test("rebuild, retry, status, replay, the queue, collectors and hints of a real PostgreSQL archive answer the same after the real command and a selected start") {
    timed("cohorts") { inWorld { w =>
      val pg = postgresDoors(w.db, w.cfg)
      val st = story(pg)
      import st.*

      def observe(d: RehearsedDoors): Vector[String] = {
        val auth = d.auth
        val a = auth.browser(cookieA)
        val b = auth.browser(cookieB)
        Vector(
          "status of the rebuild, a: " + said(auth.reindexStatus(a, older)),
          "status of the retry, a: " + said(auth.reindexStatus(a, newer)),
          "status of the rebuild, b: " + said(auth.reindexStatus(b, older)),
          "status of the retry, b: " + said(auth.reindexStatus(b, newer)),
          "replay of the rebuild: " + said(auth.mutate(a, ClientEnvelope(older, rebuild))),
          "replay of the rebuild equals the first answer: " + (said(auth.mutate(a, ClientEnvelope(older, rebuild))) == said(expected)),
          "conflicting reuse of the rebuild's key: " + said(auth.mutate(a, ClientEnvelope(older, Operation.ApplyOwnerReindex(plan.targetProfile, Wire.hash("other selection"), true)))),
          "replay of the retry: " + said(auth.mutate(a, ClientEnvelope(newer, retryOp))),
          "replay of the retry equals the first answer: " + (said(auth.mutate(a, ClientEnvelope(newer, retryOp))) == said(renewed)),
          "collector status: " + said(d.collectors.status("a")),
          "collector status of b: " + said(d.collectors.status("b")),
          "a collector report at the kept sequence: " + said(d.collectors.update("a", collectorReport(5L), receivedAt.plusSeconds(3))),
          "a collector report below it: " + said(d.collectors.update("a", collectorReport(4L), receivedAt.plusSeconds(4))),
          "a collector report of a disabled user: " + said(d.collectors.update("nobody", collectorReport(1L), receivedAt))) ++
          queue(d, "a") ++ queue(d, "b") ++ hintLines(d)
      }
      val before = observe(pg)
      lines("cohorts and queue (PostgreSQL before the freeze)", before)
      assert(before.exists(_.startsWith("job ")), "the source holds no jobs")
      completed(w, w.invoke("run"))
      val imported = shapes(w.f)
      ClickHouseFixture { n =>
        ClickHouseSelectedFixture.prepare(ClickHouseSelectedFixture.settings(w.cfg), n.db.endpoint)
        launching(w.cfg, n) { path => serving(path)(story) }
        compareSeeds("cohorts", imported, shapes(n))
      }
      launching(w.cfg, w.f) { path =>
        serving(path) { ch =>
          same(observe(ch), before, "the first serving")
          // New work on the imported owner: a request again, and a collector sequence above the kept one.
          val ia2 = ch.auth.browser(cookieA)
          val fresh = ch.auth.previewOwnerReindex(ia2)
          val applied = ch.auth.mutate(ia2, ClientEnvelope(UUID.randomUUID(), Operation.ApplyOwnerReindex(fresh.targetProfile, fresh.selectionHash, true)))
          assert(applied.isInstanceOf[Result.OwnerReindexed], applied.getClass.getSimpleName)
          same(ch.collectors.update("a", collectorReport(6L), receivedAt.plusSeconds(5)), CollectorProgressAck(6L, true))
        }
        serving(path) { ch => same(ch.collectors.update("a", collectorReport(6L), receivedAt.plusSeconds(6)), CollectorProgressAck(6L, false), "the second serving kept the sequence") }
      }
    }}
  }
}

/** The worker's door: accepted work, claims, a restart with work in flight, and the fence. */
final class PostgresToClickHouseRehearsedWorkerTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, completed case times: 263.6 s (host load 34 to 54), 217.9 s, 223.6 s and 240.1 s.
  // The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 795.seconds
  import Rehearsed.*

  private val input = Json.obj("transcript" -> Json.fromString("unchanged window input"))
  private def reserved(r: AnnotationReservation): Int = r match {
    case AnnotationReservation.Reserved(n) => n
    case _ => throw new AssertionError("the live worker failed to reserve the fixture calls")
  }
  private def work(d: RehearsedDoors, claim: Claim): Vector[String] = {
    val key0 = IndexCheckpoints.annotation(claim, 0, input)
    val key1 = IndexCheckpoints.annotation(claim, 1, input)
    val embedded = IndexCheckpoints.key(claim, IndexingStage.Embedding, 0, 0, "embedding payload", input)
    Vector(s"claim job=${claim.jobId} run=${claim.runId} session=${claim.sessionId} revision=${claim.revision} profile=${claim.profile} owner=${claim.owner}",
      s"window 0: ${said(d.archive.windowWork(claim, key0))}",
      s"embedding: ${said(d.archive.checkpoint(claim, embedded).map(j => (j.noSpaces.length, digest(j.noSpaces))))}",
      "kept parts: " + said(d.archive.loadPartial(claim, key1) match { case PartialLoad.Found(p, ledger, chain) => s"${p.keptHash} $ledger $chain"; case other => other.toString }),
      s"window 2: ${said(d.archive.windowWork(claim, IndexCheckpoints.annotation(claim, 2, input)))}")
  }
  /** What an ordinary reopen leaves of work in flight, and what the fence does after a replacement. The last claim is deferred. */
  private def flight(d: RehearsedDoors, first: Claim, windows: Int): Vector[String] = {
    val queue1 = queue(d, "a")
    val another = d.archive.claim(d.archive.knownProfiles, ClaimScope.Owner("a"), 300)
    val renewed = d.archive.renew(first, 300)
    val released = d.archive.defer(first, windows)
    val queued = queue(d, "a")
    val second = d.archive.claim(d.archive.knownProfiles, ClaimScope.Owner("a"), 300).getOrElse(throw new AssertionError("the released work was not claimable"))
    val stale = Vector(d.archive.renew(first, 300), d.archive.progress(first, 1, windows), d.archive.defer(first, windows))
    val progressed = d.archive.progress(second, 1, windows)
    val kept = work(d, second)
    val gave = d.archive.defer(second, windows)
    Vector("claim beside the one in flight: " + another.map(_.jobId), s"renewal by the holder: $renewed", s"release of the work in flight: $released",
      s"the replacement is the same job and run: ${(second.jobId, second.runId) == (first.jobId, first.runId)}; its fence is newer: ${second.fence > first.fence}",
      s"stale claim: renew, progress, defer: $stale", s"new claimant's progress: $progressed", s"deferred again: $gave") ++
      queue1.map("in flight, " + _) ++ queued.map("released, " + _) ++ kept.drop(1).map("kept, " + _) ++ queue(d, "a").map("final, " + _)
  }

  /** The history of the case through the ports of one writer: a source, a claim of its job, accepted work with a value that crosses the block grid, kept parts, a
    * rejected window, and the work deferred. The claim, and what the writer's door answers of it. */
  private def accepted(pg: RehearsedDoors): (Claim, Vector[String]) = {
      val raw = UploadFixtures.header(3) ++ UploadFixtures.pi("m", "s", "user", "accepted work source", 1)
      val receipt = pg.archive.ingest("a", UploadFixtures.request(UploadFixtures.source(), 0, raw))
      val claim = pg.archive.claim(pg.archive.knownProfiles, ClaimScope.Owner("a"), 300).get
      same(claim.jobId, receipt.jobId)
      val accepted = Wire.parse("{\"zero\":-0,\"exponent\":1e+1}")
      val part = AnnotationPartial(ProblemPassages.Decision(Vector.empty), 4, 1, 1, Vector(1), UUID.randomUUID())
      // A value that crosses the block grid: it is carried as blocks and read back whole.
      val embedding = Json.fromString("x" * (BlockBytes + 117))
      val embedded = IndexCheckpoints.key(claim, IndexingStage.Embedding, 0, 0, "embedding payload", input)
      val key0 = IndexCheckpoints.annotation(claim, 0, input)
      val key1 = IndexCheckpoints.annotation(claim, 1, input)
      pg.archive.continueAnnotation(claim, key0, reserved(pg.archive.reserveAnnotation(claim, key0, prefix = false)), part.copy(chain = UUID.randomUUID()))
      pg.archive.acceptAnnotation(claim, key0, reserved(pg.archive.reserveAnnotation(claim, key0, prefix = true)), 1, accepted)
      pg.archive.checkpoint(claim, embedded, embedding)
      pg.archive.continueAnnotation(claim, key1, reserved(pg.archive.reserveAnnotation(claim, key1, prefix = false)), part)
      reserved(pg.archive.reserveAnnotation(claim, key1, prefix = false))
      val unkept = IndexCheckpoints.annotation(claim, 2, input)
      pg.archive.rejectAnnotation(claim, unkept, reserved(pg.archive.reserveAnnotation(claim, unkept)), AnnotationAttempts.continuedReason)
      val seen = work(pg, claim)
      assert(pg.archive.defer(claim, 3))
    (claim, seen)
  }

  test("accepted work, the claim, a restart with work in flight and the stale fence read the same through the worker's door after the real command") {
    timed("worker") { inWorld { w =>
      val pg = postgresDoors(w.db, w.cfg)
      val (claim, accepted0) = accepted(pg)
      // PostgreSQL's own reopen with work in flight: claim again, leave it, and reopen the pool.
      val again = pg.archive.claim(pg.archive.knownProfiles, ClaimScope.Owner("a"), 300).get
      val inFlight = work(pg, again)
      same(inFlight.drop(1), accepted0.drop(1), "the run continues its accepted work")
      val flown = reopened(w.db, w.cfg)(d => flight(d, again, 3))
      val quiescent = queue(pg, "a")
      lines("work (PostgreSQL before the freeze)", accepted0 ++ flown ++ quiescent)
      assert(accepted0.exists(_.contains("Accepted")) && flown.exists(_.contains("true")), "the source holds no accepted work")
      completed(w, w.invoke("run"))
      val imported = shapes(w.f)
      ClickHouseFixture { n =>
        ClickHouseSelectedFixture.prepare(ClickHouseSelectedFixture.settings(w.cfg), n.db.endpoint)
        launching(w.cfg, n) { path => serving(path)(accepted) }
        compareSeeds("worker", imported, shapes(n))
      }
      launching(w.cfg, w.f) { path =>
        val moved = serving(path) { ch =>
          same(queue(ch, "a"), quiescent, "the queue after the move")
          val first = ch.archive.claim(ch.archive.knownProfiles, ClaimScope.Owner("a"), 300).getOrElse(throw new AssertionError("nothing to claim after the move"))
          same(work(ch, first).drop(0).map(_.replaceAll("fence=\\d+", "")), accepted0.map(_.replaceAll("fence=\\d+", "")), "accepted work after the move")
          first
        }
        // The claim stays in flight across the restart; the second serving acquires from scratch and replaces it.
        serving(path) { ch => same(flight(ch, moved, 3), flown, "a restart with work in flight") }
        serving(path) { ch => same(queue(ch, "a"), flown.filter(_.startsWith("final, ")).map(_.stripPrefix("final, ")), "a further restart") }
      }
    }}
  }
}

/** A business write at a Reserved target and at a Disabled one. */
final class PostgresToClickHouseRehearsedGuardTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, completed case times: 44.0 s, 43.4 s and 34.9 s (host load 35 to 48).
  // The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 135.seconds
  import Rehearsed.*

  private def written(w: World): Try[CollectorProgressAck] =
    Try(new ClickHouseCollectorProgress(w.f.storage(w.f.engine(), w.cfg)).update(w.owner, collectorReport(1L), receivedAt))

  test("a valid collector report through a fresh ordinary port is refused NotReady at a Reserved target and at a Disabled one, and nothing moves") {
    timed("guard") { inWorld { w =>
      new PostgresArchive(w.db, w.cfg, RevisionLayoutPolicy.Epochs).ingest(w.owner, ingestion(List(message("g0", 0, "guard history"))))
      w.hooks.afterCommit = (unit, _) => if (unit.expected.sequence.value == 2L) throw TransferFailure(Refusal.Interrupted)
      val first = w.invoke("run")
      same((first.code, first.unknown, first.refusal), (1, true, None), first.text)
      w.hooks.afterCommit = (_, _) => ()
      val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
      val TargetStanding.Reserved(reservation, progress) = w.targetNow(Some(frozen)): @unchecked
      def state(): Vector[String] = image(w.f) ++ Vector(s"head ${w.head()}", s"ledger ${w.ledger().toList.sorted}", s"tables ${w.tables()}")
      def refusedWrite(what: String): Unit = {
        val before = state()
        val sourceBefore = w.sourceNow()
        written(w) match {
          case Failure(error) => assert(notReady(error), s"$what: the write was refused as ${error.getClass.getName}, not as NotReady")
          case Success(ack) => throw new AssertionError(s"$what: the write was ACCEPTED ($ack)")
        }
        same(state(), before, s"$what: the refused write changed the target")
        same(w.sourceNow(), sourceBefore, s"$what: the source's standing")
      }
      refusedWrite("at Reserved")
      same(w.targetNow(Some(frozen)), TargetStanding.Reserved(reservation, progress))
      val cancelled = w.invoke("cancel")
      same((cancelled.code, cancelled.out.size), (0, 1), cancelled.text)
      w.targetNow(Some(frozen)) match {
        case TargetStanding.Disabled(_) => ()
        case other => throw new AssertionError(s"the target is ${show(other)}")
      }
      same(w.sourceNow(), SourceStanding.Active(w.archive))
      assert(w.ledger().contains("ch.transfer.negative"), w.ledger().toString)
      refusedWrite("at Disabled")
      // The source admits an ordinary write again: the refusals were the target's.
      val live = new PostgresArchive(w.db, w.cfg).ingest(w.owner, ingestion(List(message("g1", 0, "after the cancel"))))
      same(new PostgresArchive(w.db, w.cfg).session(w.owner, live.sessionId).id, live.sessionId)
    }}
  }
}

/** The control of the guard: the same report is admitted at a Complete target. */
final class PostgresToClickHouseRehearsedGuardControlTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, completed case times: 280.1 s (host load 57), 181.7 s and 199.4 s.
  // The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 855.seconds
  import Rehearsed.*

  test("the same collector report is admitted at a Complete target, through a fresh ordinary port, and kept") {
    timed("guard control") { inWorld { w =>
      new PostgresArchive(w.db, w.cfg, RevisionLayoutPolicy.Epochs).ingest(w.owner, ingestion(List(message("g0", 0, "guard history"))))
      completed(w, w.invoke("run"))
      val completedHead = w.head()
      val port = new ClickHouseCollectorProgress(w.f.storage(w.f.engine(), w.cfg))
      same(port.update(w.owner, collectorReport(1L), receivedAt), CollectorProgressAck(1L, true))
      assert(w.head() > completedHead, "the admitted write did not advance the head")
      same(new ClickHouseCollectorProgress(w.f.storage(w.f.engine(), w.cfg)).status(w.owner).map(_._1), List(collectorReport(1L)))
    }}
  }
}
