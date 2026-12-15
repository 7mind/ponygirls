package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.PublicationFixtures.{message, request as ingestion}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.api.{ClientEnvelope, ContentView, IngestReceipt, IngestRequest, Operation, Result, Scope}
import chronicle.storage.clickhouse.StoreCommand.{Hooks, Measure, Ran, Tap, load, same, show, timed}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, Wire as _, *}
import chronicle.storage.transfer.TransferPairSupport as Pair
import io.circe.{Json, JsonObject}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.time.Instant
import java.util.{Base64, UUID}
import java.util.concurrent.atomic.AtomicInteger
import org.http4s.client.Client
import org.http4s.ember.client.EmberClientBuilder
import ponygirls.auth.{AccountJson, AccountReply, AccountRequest, IndexingPolicy}
import ponygirls.clickhouse.Endpoint
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.control.NonFatal

/** What PostgreSQL answers for one imperative account that an administrator approved (a sign-up, then an approval), taken
  * through the product's doors before the freeze. */
private[clickhouse] final case class ApprovedStory(name: String, disabled: String, pending: String, cookie: String, bearer: String,
    receipt: IngestReceipt, request: IngestRequest, rawContent: String, answers: Vector[(String, Any)],
    users: Vector[(String, String, Boolean, String)])

/** The cases' own world: `StoreCommand.World`, with the imperative accounts switched on in the configuration the command
  * and the served file both declare (`World` renders a configuration without accounts). Nothing is sliced: the command is
  * `TransferCommand.execute` with the actual adapter, as `StoreCommand` registers it. */
private[clickhouse] final class ApprovedWorld(val cfg: Config, val db: Database, val f: ClickHouseFixture, val dir: Path) {
  import ApprovedWorld.*
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  val scratch: Path = Files.createDirectory(dir.resolve("transfer"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
  val inputs: Pair.Inputs = Pair.inputs(cfg, db)
  val archive: UUID = run(new PostgresTransferFence(db, inputs.binding).standing) match {
    case SourceStanding.Active(a) => a
    case other => throw new AssertionError(s"the fresh archive is not Active: $other")
  }
  val id: FreezeId = FreezeId(UUID.randomUUID())
  val opened = new AtomicInteger(0)
  val hooks = new Hooks
  val measure = new Measure
  /** What the commits of the User kind cost (the unit(s) that import the accounts), and the time of the command's phase for it. */
  val userUnits = ListBuffer.empty[NativeCost.ClickHouse]
  private val marks = ListBuffer.empty[(String, Long)]
  def span(phase: String): Double = marks.synchronized {
    val all = marks.toList
    all.zip(all.drop(1).map(_._2)).collectFirst { case ((p, at), next) if p == phase => (next - at) / 1e9 }.getOrElse(0.0)
  }

  def json: Json = commandJson(cfg, archive, scratch, f.db.endpoint)
  def spec(file: Json, freeze: FreezeId, mode: String): TransferCommandConfig.Spec =
    TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, freeze)), file)
  val target: TransferCommandConfig.Target = spec(json, id, "run").target
  val authority: TransferCommandBindings.Authority = run(TransferCommandBindings.source(spec(json, id, "run")).use(s => IO.pure(s.authority)))
  val checkScratch: Path => Path = p => TransferCommandBindings.checkedScratchWithin(dir, p)

  val release: Release = Release(None, Some(new Opener {
    def open(selected: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
      ClickHouseStoreCommandOpener.opener.open(selected, request).map { native =>
        opened.incrementAndGet()
        new Native(native.observed, new Tap(native.importer, hooks, measure))
      }
  }))

  def invoke(mode: String): Ran = {
    val path = dir.resolve("config.json")
    Files.writeString(path, json.noSpaces)
    val out, err = ListBuffer.empty[String]
    val started = System.nanoTime()
    val code = run(TransferCommand.execute(TransferCommandTestInputs.invocation(path.toString, mode, id), release, IO.pure(false),
      line => IO { out.synchronized { out += line }; () }, line => IO {
        err.synchronized { err += line }
        line.split(" phase=").lift(1).foreach(p => marks.synchronized { marks += (p -> System.nanoTime()) })
      }, checkScratch))
    println(f"  command '$mode' exit ${code.code} in ${(System.nanoTime() - started) / 1e9}%.1f s (load $load)")
    (out.toList ++ err.toList).foreach(line => println(s"    | $line"))
    Ran(code.code, out.toList, err.toList)
  }

  private def fresh[A](read: PostgresTransferFence => IO[A]): A =
    Using.resource(new Database(cfg, db.profiles))(d => run(read(new PostgresTransferFence(d, authority.bindings))))
  def sourceNow(): SourceStanding = fresh(_.standing)
  def request(frozen: Option[Frozen]): NativeRequest = new NativeRequest(authority, archive, id, frozen, Bounds.Production)
  def native[A](frozen: Option[Frozen])(use: StoreImport => IO[A]): A =
    run(ClickHouseStoreCommandOpener.opener.open(target, request(frozen)).use(n => use(n.importer)))
  def targetNow(frozen: Option[Frozen]): TargetStanding = native(frozen)(_.standing(Some(id)))

  def tables(): Vector[String] =
    f.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase() ORDER BY name").map(_.text("name")).toVector
  def head(): Long = if (!tables().contains("control")) 0L else f.db.rows("SELECT max(seq) AS head FROM control WHERE kind = 'commit'").head.whole("head")
  def ledger(): Map[String, Long] = if (!tables().contains("control")) Map.empty else {
    val kinds = StoreCommand.Receipts.map(k => s"'$k'").mkString(", ")
    f.db.rows(s"SELECT kind, count() AS n FROM (SELECT kind, key, argMax(deleted, seq) AS gone FROM control WHERE kind IN ($kinds) GROUP BY kind, key HAVING gone = 0) GROUP BY kind")
      .map(row => row.text("kind") -> row.whole("n")).toMap
  }
  def footprint(): (Long, Long) = {
    val row = f.db.rows("SELECT sum(rows) AS rows, sum(bytes_on_disk) AS bytes FROM system.parts WHERE active AND database = currentDatabase()").head
    row.whole("rows") -> row.whole("bytes")
  }
  def sourceWriteRefused(): Unit = {
    val error = try { new PostgresArchive(db, cfg).ingest("a", Product.snapshot()); None } catch { case e: Throwable => Some(e) }
    val chain = error.toList.flatMap(e => Iterator.iterate[Throwable](e)(_.getCause).takeWhile(_ != null).toList)
    assert(chain.exists {
      case e: StorageFailure => e.state.contains(PostgresTransferFence.GuardState)
      case s: java.sql.SQLException => s.getSQLState == PostgresTransferFence.GuardState
      case _ => false
    }, s"expected the fence's refusal of a source write, got ${error.map(_.getClass.getName)}")
  }
  def sanitized(ran: Ran*): Unit = ran.foreach { r =>
    assert(!r.text.contains(Product.databasePassword) && !r.text.contains(scratch.toString) && !r.text.contains(f.db.endpoint.uri.toString) &&
      !r.text.contains(f.db.name), "the lines name a secret or a location")
  }
  def refused(ran: Ran, code: Refusal): Unit = { same(ran.code, 1, ran.text); same(ran.refusal, Some(code.toString), ran.text); sanitized(ran) }

  /** The command ran to its end: the source Retired and the target Complete, as two fresh connections read them. */
  def moved(): Ran = {
    hooks.afterCommit = (unit, entry) => unit.expected.phase match {
      case Phase.Copy(Logical.User, _) => entry.evidence match {
        case CommitEvidence.ClickHouse(_, cost, _) => userUnits.synchronized { userUnits += cost; () }
        case _ => ()
      }
      case _ => ()
    }
    val done = invoke("run")
    same((done.code, done.out.size), (0, 1), done.text)
    val SourceStanding.Retired(r) = sourceNow(): @unchecked
    val TargetStanding.Complete(c) = targetNow(Some(r.reservation.frozen)): @unchecked
    same(c.retirement, r)
    same(c.verified, r.verified)
    sanitized(done)
    println(s"  the commits of the User kind: ${userUnits.size}, elapsed in phase Copy(User) ${span("Copy(User)")} s; rowVersions=${userUnits.map(_.rowVersions).sum} " +
      s"chargedBytes=${userUnits.map(_.chargedBytes).sum} stagedRows=${userUnits.map(_.stagedRows).sum} statementCharacters=${userUnits.map(_.statementCharacters).sum}")
    println(s"  decision: source Retired, target Complete; sealed ${done.sealedLine.getOrElse("none")}; physical rows/bytes (active parts): ${footprint()}; native units:\n    ${measure.summary}")
    done
  }

  // The target's own stored form of a user, read and planted by an independent engine.
  def stored(user: String): Option[StoredUser] = run(f.engine().read(_.get(UserRow.kind.name, UserRow.kind.key(user)))).map(UserRow.value)
  def storedLogin(login: String): Option[(String, String)] = run(f.engine().read(_.get(ChronicleKinds.Login.name, ChronicleKinds.Login.key(login)))).map(LoginRow.value)
  def plant(user: StoredUser): Unit = run(f.engine().write(_.put(UserRow.row(user))))
  /** A user row with its login row, the login of `before` (if any) released. */
  def plantWhole(user: StoredUser, before: Option[String]): Unit = run(f.engine().write { view =>
    before.foreach(login => view.delete(ChronicleKinds.Login.name, ChronicleKinds.Login.key(login)))
    view.put(UserRow.row(user))
    view.put(LoginRow.row(user.login -> user.id))
  })
  def targetOf(user: String): Option[OwnerTarget] =
    run(f.engine().read(_.get(ChronicleKinds.Target.name, ChronicleKinds.Target.key(user)))).map(row => TargetRow.value(row)._2)
  def plantTarget(user: String, target: OwnerTarget): Unit = run(f.engine().write(_.put(TargetRow.row(user -> target))))
  def removeTarget(user: String): Unit = run(f.engine().write(_.delete(ChronicleKinds.Target.name, ChronicleKinds.Target.key(user))))
  def remove(user: StoredUser): Unit = run(f.engine().write { view =>
    view.delete(UserRow.kind.name, UserRow.kind.key(user.id))
    view.delete(ChronicleKinds.Login.name, ChronicleKinds.Login.key(user.login))
  })

  /** The history of the approved accounts, written through the PostgreSQL product's own doors; every answer PostgreSQL gives
    * for the account is taken here, before the freeze. */
  def story(): ApprovedStory = {
    val auth = new Auth(db, cfg)
    val dispatch = new AccountFixtures.Dispatcher(auth)
    val (cookieA, administrator) = AccountFixtures.session(auth, "a")
    val (_, member) = AccountFixtures.session(auth, "b")
    def mutate(actor: chronicle.Identity, op: Operation): Result = auth.mutate(actor, ClientEnvelope(UUID.randomUUID(), op))
    def entity(result: Result): UUID = result match {
      case m: Result.Mutation => m.receipt.entityId.getOrElse(throw new AssertionError("the receipt names no entity"))
      case other => throw new AssertionError(s"unexpected result ${other.getClass.getName}")
    }
    def approve(name: String): Unit = {
      same(dispatch.signUpReply(name).status, 202)
      same(dispatch.request("POST", s"/admin/users/$name/approve", Some(Json.obj()), Some(cookieA), Some("a")).status, 200)
    }
    val name = AccountFixtures.username()
    val disabled = AccountFixtures.username()
    val pending = AccountFixtures.username()
    same(dispatch.signUpReply(pending).status, 202)
    approve(disabled)
    dispatch.setEnabled("a", cookieA, disabled, false)
    approve(name)
    // AS the approved account: a login, a bearer token it mints, a preference, group memberships (as a member and as an owner).
    val cookie = dispatch.signIn(name, AccountFixtures.imperativePassword)
    val self = auth.browser(cookie)
    val owner = self.user.id
    val minted = mutate(self, Operation.MintToken("approved account", List(Scope.Ingest, Scope.Read, Scope.Raw))) match {
      case Result.Token(token) => token.secret.getOrElse(throw new AssertionError("the minted token has no secret"))
      case other => throw new AssertionError(s"unexpected result ${other.getClass.getName}")
    }
    same(indexing(auth, cfg, "POST", "/indexing", Some(Json.obj("choice" -> Json.fromString("enabled"))), cookie, name).status, 200)
    val shared = entity(mutate(administrator, Operation.CreateGroup("approved member group")))
    val invite = entity(mutate(administrator, Operation.Invite(shared, owner)))
    mutate(self, Operation.AcceptInvite(invite, true))
    val own = entity(mutate(self, Operation.CreateGroup("approved owner group")))
    val offered = entity(mutate(self, Operation.Invite(own, "b")))
    mutate(member, Operation.AcceptInvite(offered, true))
    // A session it ingests and reads.
    val pg = new PostgresArchive(db, cfg, RevisionLayoutPolicy.Epochs)
    val texts = List.tabulate(4)(i => message(s"m$i", i, if (i % 2 == 0) s"question $i λ🐎" else s"answer $i é"))
    val request = ingestion(texts)
    val receipt = pg.ingest(owner, request)
    val read = pg.messages(owner, receipt.sessionId, 0, 100, Some(ContentView(receipt.revision, None))).messages
    assert(read.nonEmpty, "the source holds no archive data of the account")
    val raw = pg.raw(owner, receipt.sessionId, Some(receipt.revision)).files
    val partial = ApprovedStory(name, disabled, pending, cookie, minted, receipt, request, raw.head.content, Vector.empty, Vector.empty)
    val users = db.transaction(c => Sql.rows(c, "SELECT id, login, enabled, credential FROM ch_users ORDER BY id")(r =>
      (r.getString(1), r.getString(2), r.getBoolean(3), r.getString(4)))).toVector
    val answered = ApprovedWorld.answers(auth, cfg, pg, partial)
    val denied = answered.collect { case (label, (status: Int, _)) if label.startsWith("administrator-only") || label.startsWith("sign-in") => label -> status }
    println(s"  PostgreSQL's refusals: ${denied.map((label, status) => s"$label $status").mkString("; ")}")
    assert(denied.size == 3 && denied.forall(_._2 >= 400), "an operation that PostgreSQL refuses the account was not refused")
    assert(users.exists(_._1 == owner) && users.exists(u => u._1 == disabled && !u._3) && !users.exists(_._1 == pending), "the source's users are not as the story made them")
    println(s"  PostgreSQL: ${users.size} rows in ch_users for ${cfg.users.size} declared users; the approved account is enabled and not an administrator; one approved account disabled, one sign-up pending")
    partial.copy(answers = answered, users = users)
  }

  /** The approved account's imperative row as PostgreSQL holds it, field by field (secrets by their digests). */
  def pgImperative(user: String): Map[String, String] = db.transaction(c => Sql.rows(c,
    """SELECT id, status, email, password_hash, totp_key_id, totp_nonce, totp_secret, totp_last_step, totp_required, admin,
      |password_failures, password_failed_at, totp_failures, totp_failed_at, recovery_failures, recovery_failed_at,
      |created_at, created_via, created_by, approved_by, approved_at, credentials_at, updated_at
      |FROM ponygirls_imperative_users WHERE id = ?""".stripMargin, user) { r =>
    def text(column: String): String = Option(r.getString(column)).getOrElse("null")
    def instant(column: String): String = Option(r.getTimestamp(column)).fold("null")(_.toInstant.toString)
    Map("id" -> text("id"), "status" -> text("status"), "email" -> text("email"), "passwordHash" -> digest(text("password_hash")),
      "totp.keyId" -> text("totp_key_id"), "totp.nonce" -> digest(r.getBytes("totp_nonce")), "totp.secret" -> digest(r.getBytes("totp_secret")),
      "totpLastStep" -> r.getLong("totp_last_step").toString, "totpRequired" -> r.getBoolean("totp_required").toString, "admin" -> r.getBoolean("admin").toString,
      "passwordFailures.failures" -> r.getInt("password_failures").toString, "passwordFailures.failedAt" -> instant("password_failed_at"),
      "totpFailures.failures" -> r.getInt("totp_failures").toString, "totpFailures.failedAt" -> instant("totp_failed_at"),
      "recoveryFailures.failures" -> r.getInt("recovery_failures").toString, "recoveryFailures.failedAt" -> instant("recovery_failed_at"),
      "createdAt" -> instant("created_at"), "createdVia" -> text("created_via"), "createdBy" -> text("created_by"), "approvedBy" -> text("approved_by"),
      "approvedAt" -> instant("approved_at"), "credentialsAt" -> instant("credentials_at"), "updatedAt" -> instant("updated_at"))
  }).head
}

private[clickhouse] object ApprovedWorld {
  private val client = "192.0.2.251"
  def digest(bytes: Array[Byte]): String = MessageDigest.getInstance("SHA-256").digest(bytes).map(b => f"${b & 0xff}%02x").mkString
  def digest(text: String): String = digest(text.getBytes(UTF_8))

  /** `base` with the imperative accounts switched on, sign-ups held for approval, and an indexing policy that lets an
    * account state its choice. */
  def configured(base: Config): Config = {
    val on = AccountFixtures.switchedOn(base)
    on.copy(accounts = on.accounts.map(a => a.copy(signup = a.signup.copy(requireApproval = true))),
      indexingPolicy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = false))
  }
  private def accountsJson(a: AccountsConfig): Json = Json.obj(
    "enabled" -> Json.fromBoolean(a.enabled), "keyFile" -> Json.fromString(a.keyFile.getOrElse(throw new AssertionError("no key file"))),
    "signup" -> Json.obj("enabled" -> Json.fromBoolean(a.signup.enabled), "requireApproval" -> Json.fromBoolean(a.signup.requireApproval),
      "maxUsers" -> Json.fromInt(a.signup.maxUsers)),
    "enrollment" -> Json.obj("enabled" -> Json.fromBoolean(a.enrollment.enabled), "ttlSeconds" -> Json.fromInt(a.enrollment.ttlSeconds)))
  private def policyJson(p: IndexingPolicy, into: JsonObject): Json = Json.fromJsonObject(into.add("defaultEnabled", Json.fromBoolean(p.defaultEnabled))
    .add("allowOptIn", Json.fromBoolean(p.allowOptIn)).add("allowOptOut", Json.fromBoolean(p.allowOptOut)))
  private def clickhouseSection(endpoint: Endpoint): Json = {
    val section = Json.obj("url" -> Json.fromString(endpoint.uri.toString), "database" -> Json.fromString(endpoint.database), "user" -> Json.fromString(endpoint.user))
    endpoint.passwordFile.fold(section)(p => section.mapObject(_.add("passwordFile", Json.fromString(p.toString))))
  }
  /** The command's file: the transfer command's own rendering of the configuration, with its accounts and its indexing policy. */
  def commandJson(cfg: Config, archive: UUID, scratch: Path, endpoint: Endpoint): Json = {
    val base = TransferCommandTestInputs.put(TransferCommandTestInputs.without(TransferCommandTestInputs.settings(cfg, archive, scratch), "mongodb"),
      "clickhouse", clickhouseSection(endpoint))
    base.mapObject(_.add("accounts", accountsJson(cfg.accounts.getOrElse(throw new AssertionError("no accounts")))).add("indexing", policyJson(cfg.indexingPolicy, JsonObject.empty)))
  }
  /** The launcher's file for the same declaration: the fixture's rendering, which has no accounts, with them. */
  def serveJson(cfg: Config, endpoint: Endpoint): Json = {
    val deployed = ClickHouseSelectedFixture.settings(cfg.copy(accounts = None))
    val shared = Json.obj("index" -> Json.fromString("shared"), "indexDeadlineMs" -> Json.fromLong(ArchiveSearchPolicy.statementDeadlineMillis))
    IdentityCases.json(deployed, IdentityCases.declared(deployed)).mapObject { fields =>
      val indexing = fields("indexing").flatMap(_.asObject).getOrElse(JsonObject.empty)
      fields.add("storage", Json.fromString("clickhouse")).add("clickhouse", clickhouseSection(endpoint)).add("search", shared)
        .add("accounts", accountsJson(cfg.accounts.getOrElse(throw new AssertionError("no accounts")))).add("indexing", policyJson(cfg.indexingPolicy, indexing))
    }
  }
  def served[A](cfg: Config, endpoint: Endpoint)(use: String => A): A = TransferCommandTestInputs.scratch { dir =>
    val path = dir.resolve("chronicle.json")
    Files.writeString(path, serveJson(cfg, endpoint).noSpaces)
    try use(path.toString) finally Files.delete(path)
  }

  /** One request of the indexing routes of the account plane, as the contract suites make it. */
  def indexing(auth: Auth, cfg: Config, method: String, path: String, body: Option[Json], session: String, actor: String): AccountReply =
    AccountPlane.resource(auth.accounts, auth.declared, auth.clock).use { plane =>
      plane.api.handleIndexing(cfg.indexingPolicy, plane.declared, auth.indexing(plane),
        AccountRequest(method, path, body, Vector(AccountJson.actor(actor)), auth.accountSession(session), Some(session), client))
    }.unsafeRunSync()

  /** What a store answers for the approved account, by the same calls on either store; each value compares with `==`. */
  def answers(auth: Auth, cfg: Config, reads: SessionReads, s: ApprovedStory): Vector[(String, Any)] = {
    val dispatch = new AccountFixtures.Dispatcher(auth)
    val browser = auth.browser(s.cookie)
    val agent = auth.bearer(s.bearer)
    def told(reply: AccountReply): (Int, Json) = (reply.status, reply.body)
    val groups = auth.groups(browser)
    Vector(
      "browser user" -> browser.user,
      "bearer user" -> agent.user,
      "tokens" -> auth.tokens(browser).tokens.map(t => (t.info.id, t.info.name, t.info.scopes, t.info.revoked, t.source)),
      "groups" -> groups.groups.map(g => (g.id, g.name, g.ownerId, g.members.sorted)).sortBy(_.toString),
      "invitations" -> groups.invitations.map(_.toString).sorted,
      "messages" -> reads.messages(s.name, s.receipt.sessionId, 0, 100, Some(ContentView(s.receipt.revision, None))).messages,
      "own indexing profile" -> told(indexing(auth, cfg, "GET", "/indexing", None, s.cookie, s.name)),
      "administrator-only indexing" -> told(indexing(auth, cfg, "GET", "/admin/indexing", None, s.cookie, s.name)),
      "administrator-only approval" -> told(dispatch.request("POST", "/admin/users/nobody/approve", Some(Json.obj()), Some(s.cookie), Some(s.name))),
      "sign-in of the disabled account" -> told(dispatch.signInReply(s.disabled, AccountFixtures.imperativePassword)))
  }
  /** The labels of the answers that differ. A value is never printed. */
  def unequal(expected: Vector[(String, Any)], observed: Vector[(String, Any)]): Vector[String] =
    expected.zip(observed).collect { case ((label, a), (other, b)) if label != other || a != b => label } ++
      Option.when(expected.size != observed.size)("number of answers")

  // ---- the seed comparison ----
  final case class Eff(kind: String, key: String, body: String, s1: String, s2: String, n1: Long, n2: Long)
  /** Every row that names `id` (in its key, in its owner key, or in its body), the newest version of each, of a database's `control`. */
  def effective(of: ClickHouseFixture, id: String): Vector[Eff] = {
    val owner = digest(id)
    of.db.rows(
      s"""SELECT kind, key, argMax(body, seq) AS v_body, argMax(s1, seq) AS v_s1, argMax(s2, seq) AS v_s2, argMax(n1, seq) AS v_n1, argMax(n2, seq) AS v_n2,
         |argMax(deleted, seq) AS gone FROM control
         |WHERE (position(key, '$id') > 0 OR position(key, '$owner') > 0 OR position(body, '$id') > 0) AND kind NOT LIKE 'ch.transfer.%'
         |GROUP BY kind, key HAVING gone = 0 ORDER BY kind, key""".stripMargin)
      .map(r => Eff(r.text("kind"), r.text("key"), r.text("v_body"), r.text("v_s1"), r.text("v_s2"), r.whole("v_n1"), r.whole("v_n2"))).toVector
  }
  private def leaves(json: Json, path: String = ""): Map[String, Json] = json.asObject match {
    case Some(o) => o.toMap.flatMap((k, v) => leaves(v, if (path.isEmpty) k else s"$path.$k"))
    case None => Map(path -> json)
  }
  private def fieldsOf(e: Eff): Map[String, Json] = {
    val body = io.circe.parser.parse(e.body).toOption.filter(_.isObject).fold(Map("<body>" -> Json.fromString(e.body)))(j => leaves(j))
    body ++ Map("<s1>" -> Json.fromString(e.s1), "<s2>" -> Json.fromString(e.s2), "<n1>" -> Json.fromLong(e.n1), "<n2>" -> Json.fromLong(e.n2))
  }
  /** Fields that a store gives its own value on each sign-up (a salt, a nonce, the clock, the step of a code): compared by their shape. */
  private val salted = Set("credential", "passwordHash", "totp.nonce", "totp.secret")
  private val clocked = Set("createdAt", "approvedAt", "credentialsAt", "updatedAt", "totpLastStep")
  private def shape(text: String): String = text.map(c => if ("$:=,;".contains(c)) c else 'x')
  private def isClock(json: Json): Boolean = json.asNumber.nonEmpty || json.asString.exists(s => scala.util.Try(Instant.parse(s)).isSuccess)
  /** The fields in which two stored rows of one key differ, by name; a salted or clocked field by its shape. */
  def differences(imported: Eff, native: Eff): Vector[String] = {
    val (a, b) = (fieldsOf(imported), fieldsOf(native))
    (a.keySet ++ b.keySet).toVector.sorted.filter { path =>
      (a.get(path), b.get(path)) match {
        case (Some(x), Some(y)) if salted(path) => shape(x.asString.getOrElse("<not text>")) != shape(y.asString.getOrElse("<not text>"))
        case (Some(x), Some(y)) if clocked(path) => !(isClock(x) && isClock(y))
        case (x, y) => x != y
      }
    }
  }
  /** How each field of a row is compared. */
  def compared(imported: Eff, native: Eff): Vector[(String, String)] =
    (fieldsOf(imported).keySet ++ fieldsOf(native).keySet).toVector.sorted.map(path => path -> (if (salted(path)) "shape" else if (clocked(path)) "clock" else "exact"))
  /** The imported row with the text field `path` of its body replaced by another text of the same length (and the same shape). */
  def replaced(row: Eff, path: String): Eff = {
    val json = io.circe.parser.parse(row.body).toOption.getOrElse(throw new AssertionError("a row without a body to change"))
    val old = leaves(json)(path).asString.getOrElse(throw new AssertionError("not a text field"))
    val other = old.map(c => if (c.isLetterOrDigit) (if (c == 'a') 'b' else 'a') else c)
    val steps = path.split('.').toList
    val changed = steps.foldLeft(json.hcursor: io.circe.ACursor)((cursor, step) => cursor.downField(step)).withFocus(_ => Json.fromString(other)).top.getOrElse(json)
    row.copy(body = changed.noSpaces)
  }
  /** The fields of the imperative row as the CH body states them: the same names and normal forms as `pgImperative`. */
  def canonical(body: String): Map[String, String] = leaves(io.circe.parser.parse(body).getOrElse(throw new AssertionError("an unreadable imperative row"))).map { (path, v) =>
    val text = if (v.isNull) "null" else v.asString.getOrElse(v.noSpaces)
    path -> (path match {
      case "passwordHash" => digest(text)
      case "totp.nonce" | "totp.secret" => digest(Base64.getDecoder.decode(text))
      case p if clocked(p) && p != "totpLastStep" || p.endsWith("failedAt") => if (text == "null") text else Instant.parse(text).toString
      case _ => text
    })
  }
  def unequalFields(expected: Map[String, String], observed: Map[String, String]): Vector[String] =
    (expected.keySet ++ observed.keySet).toVector.sorted.filter(k => expected.get(k) != observed.get(k))
}

/** Failures of the checks of one case, told at its end: a failing check does not hide the checks after it. */
private[clickhouse] final class Checks {
  private val failures = ListBuffer.empty[String]
  def apply(label: String)(body: => Unit): Unit =
    try body catch { case NonFatal(e) => failures.synchronized { failures += s"$label: ${e.getClass.getSimpleName}: ${Option(e.getMessage).getOrElse("").take(400)}" }; () }
  def finish(): Unit = if (failures.nonEmpty) throw new AssertionError(s"${failures.size} check(s) failed:\n${failures.mkString("\n")}")
}

/** An imperative account that an administrator approved is part of the archive that the real command moves to ClickHouse: the
  * importer stores it as it is recorded and never as an administrator, as a natively approved account is stored; the served
  * import answers for it as PostgreSQL did, across a restart; the readback still refuses a changed record. */
final class PostgresToClickHouseApprovedAccountTest extends munit.FunSuite {
  import ApprovedWorld.*
  import ClickHouseSelectedFixture.*
  // Measured on 15 Dec 2026, completed case times: the readback case 485.6 s, 476.7 s and 449.4 s, the moved account
  // 415.1 s and 380.9 s (host load 45 to 75). The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 1470.seconds

  private def inWorld[A](use: ApprovedWorld => A): A = Pair.postgres { base =>
    val cfg = configured(base)
    Pair.started(cfg) { db => ClickHouseFixture { f => TransferCommandTestInputs.scratch { dir =>
      try use(new ApprovedWorld(cfg, db, f, dir))
      finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).toVector).foreach(Files.delete)
    }}}
  }

  /** One serving of the imported database, released at the end: what the old credentials and the old answers do on it. */
  private def serving(w: ApprovedWorld, story: ApprovedStory, path: String, client: Client[IO], second: Boolean, checks: Checks): Unit = {
    val handle = if (second) "second handle" else "first handle"
    serve(path).use { running => IO.blocking {
      val auth = running.root.auth
      val http = new Listener(running, client)
      val cookie = s"${w.cfg.sessionCookieName}=${story.cookie}"
      checks(s"$handle: the old cookie and the old bearer, the account's own answers, the administrator-only refusals") {
        val observed = answers(auth, w.cfg, running.root.reads, story)
        same(unequal(story.answers, observed), Vector.empty[String], "answers that differ from PostgreSQL's")
        same(auth.browser(story.cookie).user.id, story.name)
      }
      checks(s"$handle: the raw file of its session, read over HTTP with the old cookie") {
        same(http.raw(story.receipt, cookie).unsafeRunSync(), story.rawContent)
      }
      if (!second) checks(s"$handle: a new sign-in of the approved account, and of the disabled one") {
        val dispatch = new AccountFixtures.Dispatcher(auth)
        val fresh = dispatch.signIn(story.name, AccountFixtures.imperativePassword)
        same(auth.browser(fresh).user.id, story.name)
      } else checks(s"$handle: a new revision ingested with the old bearer, read back") {
        val extended = story.request.messages :+ message("m4", 4, "an answer after the restart")
        val next = ingestion(extended, Some(story.request.source), story.receipt.revision)
        val json = http.post("/api/ingest", Some(Wire.encode(IngestRequest.codecJson, next)), story.bearer).unsafeRunSync()
        val receipt = Wire.decode(IngestReceipt.codecJson, json)
        same((receipt.sessionId, receipt.revision), (story.receipt.sessionId, story.receipt.revision + 1))
        same(running.root.reads.messages(story.name, receipt.sessionId, 0, 100, Some(ContentView(receipt.revision, None))).messages.map(_.id), extended.map(_.id))
        same(http.raw(receipt, cookie).unsafeRunSync().nonEmpty, true)
      }
      println(s"  $handle: served and checked")
    }}.unsafeRunSync()
  }

  test("an approved imperative account moves with its archive, is stored as a natively approved one is, and is served with its old credentials across a restart") {
    timed("approved account moved") { inWorld { w =>
      val story = w.story()
      val done = w.moved()
      val checks = new Checks
      val owner = story.name

      // The importer's rows for every user of the source equal PostgreSQL's: no administrator, none enabled that PostgreSQL has disabled.
      checks("every user of ch_users is stored as the source holds it") {
        story.users.foreach { (id, login, enabled, credential) =>
          val user = w.stored(id).getOrElse(throw new AssertionError(s"no stored user for a row of ch_users ($id)"))
          val declared = w.cfg.users.find(_.id == id)
          same((user.login, user.enabled, user.admin, digest(user.credential)), (login, enabled, declared.exists(_.admin), digest(credential)), s"user ${if (declared.isEmpty) "undeclared" else "declared"}")
          same(w.storedLogin(login), Some(login -> id))
        }
      }
      // The approved account's imperative row, field by field against the source's row.
      val imported = effective(w.f, owner)
      def importedRow(kind: String): Eff = imported.find(r => r.kind == kind && r.key == owner).getOrElse(throw new AssertionError(s"no imported row $kind for the account"))
      checks("the imperative row equals the source's, field by field") {
        val source = w.pgImperative(owner)
        same(unequalFields(source, canonical(importedRow("account.imperative-user").body)), Vector.empty[String])
        println(s"  the imperative row equals PostgreSQL's in every one of its ${source.size} fields (secrets by digest): ${source.keys.toVector.sorted.mkString(", ")}")
      }
      checks("the comparison fails on the one field replaced, and prints no value") {
        val row = importedRow("account.imperative-user")
        val source = w.pgImperative(owner)
        List("email", "passwordHash", "createdVia").foreach { path =>
          val changed = replaced(row, path)
          val found = unequalFields(source, canonical(changed.body))
          same(found, Vector(path))
          assert(!found.mkString.contains(row.body) && !found.mkString.contains(changed.body))
        }
      }
      // The seed comparison: the same sign-up and approval on a native ClickHouse store, in a database of its own.
      checks("the rows of the natively approved account, field by field") {
        val native = ClickHouseFixture { n =>
          served(w.cfg, n.db.endpoint) { path =>
            serve(path).use { running => IO.blocking {
              val auth = running.root.auth
              val dispatch = new AccountFixtures.Dispatcher(auth)
              val (cookieA, _) = AccountFixtures.session(auth, "a")
              same(dispatch.signUpReply(owner).status, 202)
              same(dispatch.request("POST", s"/admin/users/$owner/approve", Some(Json.obj()), Some(cookieA), Some("a")).status, 200)
            }}.unsafeRunSync()
          }
          effective(n, owner)
        }
        println(s"  seed comparison: the native store holds ${native.size} rows of the account: ${native.map(_.kind).mkString(", ")}; the import holds ${imported.size}: ${imported.map(_.kind).mkString(", ")}")
        val (userKind, loginKind, targetKind, accountKind) = (ChronicleKinds.User.name, ChronicleKinds.Login.name, ChronicleKinds.Target.name, "account.imperative-user")
        same(native.map(_.kind).toSet, Set(userKind, loginKind, targetKind, accountKind), "the kinds of the rows that the native store holds for the account")
        native.foreach { row => checks(s"the native ${row.kind} row, field by field") {
          val held = imported.find(r => r.kind == row.kind && r.key == row.key).getOrElse(throw new AssertionError(s"the import holds no ${row.kind} row that the native store holds"))
          val found = differences(held, row)
          println(s"    ${row.kind}: ${if (found.isEmpty) "equal" else "differs in " + found.mkString(", ")}; fields ${compared(held, row).map((name, how) => s"$name($how)").mkString(" ")}")
          same(found, Vector.empty[String], s"the ${row.kind} row differs")
        }}
        // A field replaced by another value of its shape fails the comparison on that field, by name, with no value printed.
        val userRow = native.find(_.kind == userKind).get
        val held = imported.find(r => r.kind == userKind && r.key == userRow.key).get
        same(differences(replaced(held, "login"), userRow), Vector("login"))
        same(differences(held.copy(s1 = held.s1.map(c => if (c == 'a') 'b' else 'a')), userRow), Vector("<s1>"))
        val account = native.find(_.kind == accountKind).get
        val heldAccount = imported.find(r => r.kind == account.kind && r.key == account.key).get
        same(differences(replaced(heldAccount, "email"), account), Vector("email"))
        same(differences(replaced(heldAccount, "approvedBy"), account), Vector("approvedBy"))
      }

      // The dark selected launcher on the imported database: served, released, served again.
      checks("the launcher serves the import twice") {
        served(w.cfg, w.f.db.endpoint) { path =>
          EmberClientBuilder.default[IO].build.use { client => IO.blocking {
            serving(w, story, path, client, second = false, checks)
            serving(w, story, path, client, second = true, checks)
          }}.unsafeRunSync()
        }
      }
      w.sanitized(done)
      checks.finish()
    }}
  }

  test("the readback refuses a changed login, flag or credential identity of the approved account, and a user the manifest does not hold") {
    timed("approved account readback") { inWorld { w =>
      val story = w.story()
      w.hooks.afterFill = entry => if (entry.next.phase == Phase.Ready) throw TransferFailure(Refusal.Interrupted)
      val first = w.invoke("run")
      same((first.code, first.unknown, first.refusal), (1, true, None), first.text)
      w.hooks.afterFill = _ => ()
      val SourceStanding.Frozen(frozen) = w.sourceNow(): @unchecked
      val TargetStanding.Reserved(reservation, progress) = w.targetNow(Some(frozen)): @unchecked
      same(progress.phase, Phase.Ready)
      val original = w.stored(story.name).getOrElse(throw new AssertionError("the target holds no row of the approved account"))
      same((original.enabled, original.admin), (true, false))
      val checks = new Checks

      def refusedAndUnmoved(label: String, code: Refusal, kind: Logical): Unit = {
        val planted = w.head()
        val receipts = w.ledger()
        val ran = w.invoke("resume")
        println(s"  $label: the readback refused with code ${ran.refusal}, kind ${ran.kind}, phase ${ran.phaseAtRefusal}")
        same((ran.code, ran.refusal, ran.kind, ran.phaseAtRefusal), (1, Some(code.toString), Some(kind.toString), Some("Readback")), ran.text)
        same(w.sourceNow(), SourceStanding.Frozen(frozen))
        same(w.targetNow(Some(frozen)), TargetStanding.Reserved(reservation, progress))
        same(w.head(), planted)
        same(w.ledger(), receipts)
        assert(!w.ledger().contains("ch.transfer.verified") && !w.ledger().contains("ch.transfer.complete"))
        w.sanitized(ran)
      }
      def planted(label: String, change: => Unit, readBack: => Unit, restore: => Unit, code: Refusal, kind: Logical): Unit = checks(label) {
        change
        try { readBack; refusedAndUnmoved(label, code, kind) } finally restore
        // The credential identity of an imperative account is its password hash: a failure prints digests, never the value.
        same(w.stored(story.name).map(r => r.copy(credential = ApprovedWorld.digest(r.credential))), Some(original.copy(credential = ApprovedWorld.digest(original.credential))))
      }
      planted("a changed credential identity", w.plant(original.copy(credential = original.credential + "-changed")),
        same(w.stored(story.name).map(r => ApprovedWorld.digest(r.credential)), Some(ApprovedWorld.digest(original.credential + "-changed"))), w.plant(original),
        Refusal.ManifestMismatch, Logical.User)
      planted("a flipped enabled flag", w.plant(original.copy(enabled = false)),
        same(w.stored(story.name).map(_.enabled), Some(false)), w.plant(original), Refusal.MissingLink, Logical.AdmissionAccount)
      val relogin = original.login + "x"
      planted("a changed login, its login row with it", w.plantWhole(original.copy(login = relogin), Some(original.login)),
        { same(w.stored(story.name).map(_.login), Some(relogin)); same(w.storedLogin(relogin), Some(relogin -> story.name)); same(w.storedLogin(original.login), None) },
        w.plantWhole(original, Some(relogin)), Refusal.ManifestMismatch, Logical.User)
      val intruder = StoredUser("zz-not-in-the-manifest", "zz-not-in-the-manifest", false, false, "intruder-credential")
      planted("a user row for an id the manifest does not hold", w.plantWhole(intruder, None),
        { same(w.stored(intruder.id), Some(intruder)); same(w.storedLogin(intruder.login), Some(intruder.login -> intruder.id)) },
        w.remove(intruder), Refusal.MissingLink, Logical.OwnerTarget)
      // The same row with the owner's target that the approved account holds: nothing links it, and only the census can tell it.
      val target = w.targetOf(story.name).getOrElse(throw new AssertionError("the approved account has no target"))
      planted("a user row for an id the manifest does not hold, with its login and its target", { w.plantWhole(intruder, None); w.plantTarget(intruder.id, target) },
        { same(w.stored(intruder.id), Some(intruder)); same(w.targetOf(intruder.id), Some(target)) },
        { w.remove(intruder); w.removeTarget(intruder.id) }, Refusal.ManifestMismatch, Logical.User)
      checks("the source stays Frozen and nothing is retired") {
        same(w.stored(intruder.id), None)
        same(w.sourceNow(), SourceStanding.Frozen(frozen))
        w.sourceWriteRefused()
      }
      w.sanitized(first)
      checks.finish()
    }}
  }
}
