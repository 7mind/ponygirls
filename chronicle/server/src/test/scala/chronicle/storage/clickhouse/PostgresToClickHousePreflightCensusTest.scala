package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.PublicationFixtures as Fix
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.api.{Chunk, ClientEnvelope, CollectorCounters, CollectorPhase, CollectorProgressUpdate, IngestRequest, Message, Operation, Result, Scope}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.{Bounds, SealedManifest}
import chronicle.storage.transfer.{TransferPairSupport as Pair}
import io.circe.Json
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.auth.{AccountJson, AccountRequest, IndexingPolicy, Totp}
import ponygirls.clickhouse.Endpoint
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** A census of what the ClickHouse importer admits at its preflight. Every history is written to an owned PostgreSQL
  * database through the product's own doors, commands and in-process workers (an account dispatcher, `Auth`, the archive
  * port, the upload store, the owner's reindex, the collector store, the worker over scripted models, the held fill walk);
  * then the REAL unsliced `migrate-store run` is run against an owned ClickHouse database with a release whose opener
  * hands the command the store's real importer behind a wrapper that changes one thing: `preflight` delegates to the real
  * importer and, when that has ANSWERED, ends the command (`Refusal.Interrupted`). "Admitted" is that interruption, after
  * the wrapper saw the real answer; "refused" is the command's own line with its code, kind and phase (the phase tells the
  * source's exporter, `Seal`, from the target's importer, `Preflight`). Nothing is reserved, copied or retired; the source
  * is dropped with its database. A refusal is told by its code and kind, never by a sentence. */
private[clickhouse] object PreflightCensus extends munit.Assertions {
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private val private0700 = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))

  /** What the command said of a history. */
  sealed trait Verdict
  final case class Admitted(sealedAs: String) extends Verdict
  final case class Refused(code: String, kind: String, range: String, phase: String, sealedAs: String) extends Verdict
  final case class Unclassified(exit: Int, lines: List[String]) extends Verdict

  /** What a history is expected to be. A refusal is only expected where a document names it. */
  sealed trait Expect
  case object Admit extends Expect
  final case class Refuse(code: String, kind: String, phase: String) extends Expect

  def judge(name: String, expected: Expect, got: Verdict): Unit = (expected, got) match {
    case (Admit, _: Admitted) => ()
    case (Refuse(code, kind, phase), r: Refused) => assertEquals((r.code, r.kind, r.phase), (code, kind, phase), name)
    case _ => fail(s"$name: expected $expected, the command said $got")
  }

  /** The importer the opener lent the command, every method delegated; only `preflight` ends the command, after the real
    * importer answered (an answer or its refusal: a refusal passes untouched and the command prints it). */
  final class Abort(base: StoreImport, answered: AtomicBoolean) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] =
      base.preflight(reservation, manifest, source).flatTap(_ => IO(answered.set(true)).flatMap(_ => IO.raiseError[Unit](TransferFailure(Refusal.Interrupted))))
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

  /** The configuration's blocks that the command's own test inputs do not carry: the accounts, the configured tokens and the
    * indexing policy (all three flags). */
  private def extras(c: Config): List[(String, Json)] = {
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

  /** One history's archive, its freeze and the real command, with the wrapper's release. */
  final class CensusRun(cfg: Config, db: Database, f: ClickHouseFixture, dir: Path) {
    private val scratch: Path = Files.createDirectory(dir.resolve("transfer"), private0700)
    private val archive: UUID = run(new PostgresTransferFence(db, Pair.inputs(cfg, db).binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    private val id: FreezeId = FreezeId(UUID.randomUUID())
    val answered = new AtomicBoolean(false)

    private def clickhouse(endpoint: Endpoint): Json = {
      val target = Json.obj("url" -> Json.fromString(endpoint.uri.toString), "database" -> Json.fromString(endpoint.database), "user" -> Json.fromString(endpoint.user))
      endpoint.passwordFile.fold(target)(p => target.mapObject(_.add("passwordFile", Json.fromString(p.toString))))
    }
    private def json: Json = {
      val base = TransferCommandTestInputs.put(TransferCommandTestInputs.without(TransferCommandTestInputs.settings(cfg, archive, scratch), "mongodb"),
        "clickhouse", clickhouse(f.db.endpoint))
      (extras(cfg) :+ ("indexing" -> policyJson(cfg))).foldLeft(base)((file, member) => TransferCommandTestInputs.put(file, member._1, member._2))
    }
    private val checkScratch: Path => Path = p => TransferCommandBindings.checkedScratchWithin(dir, p)
    private val release: Release = Release(None, Some(new Opener {
      def open(selected: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
        ClickHouseStoreCommandOpener.opener.open(selected, request).map(native => new Native(native.observed, new Abort(native.importer, answered)))
    }))

    def invoke(): StoreCommand.Ran = {
      val path = dir.resolve("config.json")
      Files.writeString(path, json.noSpaces)
      val out, err = ListBuffer.empty[String]
      val started = System.nanoTime()
      val code = run(TransferCommand.execute(TransferCommandTestInputs.invocation(path.toString, "run", id), release, IO.pure(false),
        line => IO { out.synchronized { out += line }; () },
        line => IO { err.synchronized { err += line }; () }, checkScratch))
      println(f"  command 'run' exit ${code.code} in ${(System.nanoTime() - started) / 1e9}%.1f s (load ${StoreCommand.load})")
      (out.toList ++ err.toList).foreach(line => println(s"    | $line"))
      StoreCommand.Ran(code.code, out.toList, err.toList)
    }
  }

  /** A stage of a history that runs before the last: the configuration of that start and the work done under it. */
  type Stage = (Config => Config, (Config, Database) => Unit)

  /** The history written by `write` (after the `earlier` starts, in order) under the configuration `shape` made of the
    * fixtures' own; the command's verdict. */
  def attempt(name: String, shape: Config => Config, earlier: List[Stage])(write: (Config, Database) => Unit): Verdict =
    Pair.postgres { base =>
      earlier.foreach { (change, work) => val c = change(base); Pair.started(c)(db => work(c, db)) }
      val cfg = shape(base)
      Pair.started(cfg) { db =>
        write(cfg, db)
        ClickHouseFixture { f => TransferCommandTestInputs.scratch { dir =>
          try {
            val census = new CensusRun(cfg, db, f, dir)
            val ran = census.invoke()
            assert(!ran.text.contains(Product.databasePassword) && !ran.text.contains(f.db.endpoint.uri.toString) && !ran.text.contains(f.db.name),
              "the lines name a secret or a location")
            val sealedAs = ran.sealedLine.getOrElse("not sealed")
            val verdict = ran.refusal match {
              case Some(code) => Refused(code, ran.kind.getOrElse("-"), ran.range.getOrElse("-"), ran.phaseAtRefusal.getOrElse("-"), sealedAs)
              case None if ran.code == 1 && ran.unknown && census.answered.get => Admitted(sealedAs)
              case None => Unclassified(ran.code, ran.err.takeRight(3))
            }
            println(s"CENSUS | $name | $verdict")
            verdict
          } finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).toVector).foreach(Files.delete)
        }}
      }
    }
}

/** The histories: each a function of the configuration and the database it is written to, through the product alone. */
private[clickhouse] object CensusHistories extends munit.Assertions {
  import PreflightCensus.Stage

  val owner = "a"
  private val password = AccountFixtures.imperativePassword
  private val totpSecret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
  private val client = "192.0.2.251"

  // ---- configurations ---------------------------------------------------------------------------------------------------
  /** The imperative accounts on, sign-up with approval and enrollments on, and the owner's choice about indexing open. */
  def approval(base: Config): Config = {
    val on = AccountFixtures.switchedOn(base)
    on.copy(accounts = on.accounts.map(a => a.copy(signup = a.signup.copy(requireApproval = true), enrollment = a.enrollment.copy(enabled = true))),
      indexingPolicy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true))
  }
  /** The imperative accounts on with sign-up open and no approval. */
  def openSignup(base: Config): Config = {
    val on = AccountFixtures.switchedOn(base)
    on.copy(indexingPolicy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true))
  }
  /** Indexing is off by the deployment's default; an owner may choose. */
  def off(base: Config): Config = base.copy(indexingPolicy = IndexingPolicy(defaultEnabled = false, allowOptIn = true, allowOptOut = true))
  def choosable(base: Config): Config = base.copy(indexingPolicy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true))
  def earlierWidth(base: Config): Config = base.copy(embedding = base.embedding.copy(revision = "earlier width", dimensions = 4))

  // ---- doors ------------------------------------------------------------------------------------------------------------
  def archive(db: Database, cfg: Config): PostgresArchive = new PostgresArchive(db, cfg)
  def envelope(o: Operation): ClientEnvelope = ClientEnvelope(UUID.randomUUID(), o)
  def entity(auth: Auth, i: Identity, o: Operation): UUID = auth.mutate(i, envelope(o)).asInstanceOf[Result.Mutation].receipt.entityId.get
  def purge(auth: Auth, session: UUID): Unit = {
    val (_, ia) = AccountFixtures.session(auth, owner)
    auth.mutate(ia, envelope(Operation.Purge(session)))
    ()
  }
  def embedder(width: Int): Embedder = new Embedder {
    def documents(owner: String, text: List[String]): IO[List[List[Double]]] = IO(text.map(_ => List.tabulate(width)(i => if (i == 0) 1.0 else 0.0)))
    def query(owner: String, text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
  }
  def worker(a: SessionArchive, cfg: Config): Worker = ModelFixtures.worker(a, new Fix.Scripted, new Fix.Vectors, cfg, logstage.IzLogger())
  /** The worker runs the queue until it finds no job it can process; the number of jobs it processed. */
  def drain(w: Worker): Int = {
    var n = 0
    while (n < 12 && w.once.unsafeRunSync()) n += 1
    n
  }
  /** The session's published revision, as the product answers. */
  def published(a: PostgresArchive, session: UUID, revision: Int): Unit =
    assert(a.session(owner, session).indexedRevision.contains(revision), s"the session is not published at revision $revision")
  def indexingDoor(auth: Auth, cfg: Config, cookie: String, actor: String, choice: String): Unit = {
    val reply = run(AccountPlane.resource(auth.accounts, auth.declared, auth.clock).use { plane =>
      plane.api.handleIndexing(cfg.indexingPolicy, plane.declared, auth.indexing(plane),
        AccountRequest("POST", "/indexing", Some(Json.obj("choice" -> Json.fromString(choice))), Vector(AccountJson.actor(actor)), auth.accountSession(cookie), Some(cookie), client))
    })
    assertEquals(reply.status, 200)
  }
  private def run[A](io: IO[A]): A = io.unsafeRunSync()

  // ---- accounts and authority ---------------------------------------------------------------------------------------------
  def signedUp(cfg: Config, db: Database): Unit = {
    val d = new AccountFixtures.Dispatcher(new Auth(db, cfg))
    assertEquals(d.signUpReply(AccountFixtures.username()).status, 202)
  }
  def approved(cfg: Config, db: Database): Unit = {
    val auth = new Auth(db, cfg)
    val d = new AccountFixtures.Dispatcher(auth)
    val (cookie, _) = AccountFixtures.session(auth, owner)
    val name = AccountFixtures.username()
    assertEquals(d.signUpReply(name).status, 202)
    assertEquals(d.request("POST", s"/admin/users/$name/approve", Some(Json.obj()), Some(cookie), Some(owner)).status, 200)
  }
  def rejected(cfg: Config, db: Database): Unit = {
    val auth = new Auth(db, cfg)
    val d = new AccountFixtures.Dispatcher(auth)
    val (cookie, _) = AccountFixtures.session(auth, owner)
    val name = AccountFixtures.username()
    assertEquals(d.signUpReply(name).status, 202)
    assertEquals(d.request("POST", s"/admin/users/$name/reject", Some(Json.obj()), Some(cookie), Some(owner)).status, 200)
  }
  def signedUpOpen(cfg: Config, db: Database): Unit = { new AccountFixtures.Dispatcher(new Auth(db, cfg)).signUp(AccountFixtures.username()); () }
  def disabledAccount(cfg: Config, db: Database): Unit = {
    val auth = new Auth(db, cfg)
    val d = new AccountFixtures.Dispatcher(auth)
    val (cookie, _) = AccountFixtures.session(auth, owner)
    val name = AccountFixtures.username()
    d.signUp(name)
    d.setEnabled(owner, cookie, name, false)
  }
  def tokens(cfg: Config, db: Database): Unit = {
    val auth = new Auth(db, cfg)
    val (_, ia) = AccountFixtures.session(auth, owner)
    auth.mutate(ia, envelope(Operation.MintToken("kept", List(Scope.Read, Scope.Raw))))
    val spent = auth.mutate(ia, envelope(Operation.MintToken("revoked", List(Scope.Read)))).asInstanceOf[Result.Token].result
    auth.mutate(ia, envelope(Operation.RevokeToken(spent.token.id)))
    ()
  }
  def pastAuth(db: Database, cfg: Config): Auth = {
    val clock = java.time.Clock.offset(java.time.Clock.systemUTC(), java.time.Duration.ofDays(-2))
    new Auth(db, cfg, new JobBudget(JobLimits.production, clock), clock)
  }
  def expiredSession(cfg: Config, db: Database): Unit = { AccountFixtures.session(pastAuth(db, cfg), owner); () }
  def groups(cfg: Config, db: Database): (Auth, Identity, UUID) = {
    val auth = new Auth(db, cfg)
    val (_, ia) = AccountFixtures.session(auth, owner)
    val (_, ib) = AccountFixtures.session(auth, "b")
    val group = entity(auth, ia, Operation.CreateGroup("census readers"))
    auth.mutate(ib, envelope(Operation.AcceptInvite(entity(auth, ia, Operation.Invite(group, "b")), true)))
    entity(auth, ia, Operation.Invite(group, "c"))
    (auth, ia, group)
  }
  def groupsRemoved(cfg: Config, db: Database): Unit = {
    val (auth, ia, group) = groups(cfg, db)
    auth.mutate(ia, envelope(Operation.RemoveMember(group, "b")))
    ()
  }
  def indexingChoices(cfg: Config, db: Database): Unit = {
    val auth = new Auth(db, cfg)
    val (cb, _) = AccountFixtures.session(auth, "b")
    indexingDoor(auth, cfg, cb, "b", "disabled")
    indexingDoor(auth, cfg, cb, "b", "enabled")
  }
  /** An administrator's enrollment of a new account, redeemed by it. */
  def enrolled(cfg: Config, db: Database): Unit = {
    val auth = new Auth(db, cfg)
    val d = new AccountFixtures.Dispatcher(auth)
    val (cookie, _) = AccountFixtures.session(auth, owner)
    val code = d.request("POST", "/admin/enrollments", Some(Json.obj("username" -> Json.fromString("enrolled1"))), Some(cookie), Some(owner))
      .body.hcursor.get[String]("code").toOption.get
    val totp = Totp.code(Totp.decodeSecret(totpSecret).get, Totp.stepAt(auth.clock.instant()))
    assertEquals(d.request("POST", "/enrollments/redeem", Some(Json.obj("code" -> Json.fromString(code), "email" -> Json.fromString("enrolled1@example.test"),
      "password" -> Json.fromString(password), "totpSecret" -> Json.fromString(totpSecret), "totpCode" -> Json.fromString(totp), "requireTotp" -> Json.False)), None, None).status, 200)
  }
  def enrollmentIssued(cfg: Config, db: Database): Unit = {
    val auth = new Auth(db, cfg)
    val d = new AccountFixtures.Dispatcher(auth)
    val (cookie, _) = AccountFixtures.session(auth, owner)
    assertEquals(d.request("POST", "/admin/enrollments", Some(Json.obj("username" -> Json.fromString("open1"))), Some(cookie), Some(owner)).status, 200)
  }
  def enrollmentExpired(cfg: Config, db: Database): Unit = {
    val auth = pastAuth(db, cfg)
    val d = new AccountFixtures.Dispatcher(auth)
    val (cookie, _) = AccountFixtures.session(auth, owner)
    assertEquals(d.request("POST", "/admin/enrollments", Some(Json.obj("username" -> Json.fromString("late1"))), Some(cookie), Some(owner)).status, 200)
  }
  val ownsASession: Stage = (c => c, (cfg, db) => { archive(db, cfg).ingest("c", Fix.request(Fix.passages(1))); () })

  // ---- content ----------------------------------------------------------------------------------------------------------
  def oneSession(cfg: Config, db: Database): Unit = { archive(db, cfg).ingest(owner, Fix.request(Fix.passages(2))); () }
  def appended(cfg: Config, db: Database): Unit = {
    val pg = archive(db, cfg)
    val first = Fix.request(Fix.passages(2))
    pg.ingest(owner, first)
    pg.ingest(owner, Fix.request(Fix.passages(3), Some(first.source), 1))
    ()
  }
  def replaced(cfg: Config, db: Database): Unit = {
    val pg = archive(db, cfg)
    val first = Fix.request(Fix.passages(2))
    pg.ingest(owner, first)
    pg.ingest(owner, Fix.request(List(Fix.message("n0-alpha", 0, "a replacement text")), Some(first.source), 1))
    ()
  }
  def purged(cfg: Config, db: Database): Unit = {
    val pg = archive(db, cfg)
    purge(new Auth(db, cfg), pg.ingest(owner, Fix.request(Fix.passages(2))).sessionId)
  }
  /** A purged source is refused `gone` by an ingest of the same source; the product's way back is a new collector namespace. */
  def purgedThenIngestedAgain(cfg: Config, db: Database): Unit = {
    val pg = archive(db, cfg)
    val first = Fix.request(Fix.passages(2))
    purge(new Auth(db, cfg), pg.ingest(owner, first).sessionId)
    val refused = intercept[DomainError](pg.ingest(owner, Fix.request(Fix.passages(2), Some(first.source), 0)))
    assertEquals(refused.code, "gone")
    pg.ingest(owner, Fix.request(Fix.passages(2), Some(first.source.copy(collectorNamespace = UUID.randomUUID().toString)), 0))
    ()
  }
  /** One raw file above the block size made of one long record that is no message: several windows of the file. */
  def longRawFile(cfg: Config, db: Database): Unit = {
    val pg = archive(db, cfg)
    val long = """{"type":"model_change","id":"meta","parentId":null,"modelId":"""" + ("k" * 1300000) + """"}"""
    val content = UploadFixtures.header(1) ++ UploadFixtures.Content(List(long), Nil) ++ UploadFixtures.pi("u1", "s", "user", "after the long record", 1)
    pg.ingest(owner, UploadFixtures.request(UploadFixtures.source(), 0, content))
    ()
  }
  /** One message above the block size. */
  def longMessage(cfg: Config, db: Database): Unit = {
    val pg = archive(db, cfg)
    pg.ingest(owner, UploadFixtures.request(UploadFixtures.source(), 0, UploadFixtures.header(1) ++ UploadFixtures.pi("big", "s", "user", "k" * 1300000, 1)))
    ()
  }
  private def uploadContent: UploadFixtures.Content = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "upload one", 1)
  def uploadCommitted(cfg: Config, db: Database): UUID = {
    val uploads = new PostgresUploads(db, cfg, UploadPolicy.production)
    val opened = uploads.open(owner, UploadFixtures.declaration(UploadFixtures.source(), 0, uploadContent, None))
    UploadFixtures.send(uploads, owner, opened.uploadId, UploadFixtures.part(0, uploadContent))
    uploads.commit(owner, opened.uploadId).sessionId
  }
  def uploadAborted(cfg: Config, db: Database): Unit = {
    val uploads = new PostgresUploads(db, cfg, UploadPolicy.production)
    val opened = uploads.open(owner, UploadFixtures.declaration(UploadFixtures.source(), 0, uploadContent, None))
    UploadFixtures.send(uploads, owner, opened.uploadId, UploadFixtures.part(0, uploadContent))
    uploads.abort(owner, opened.uploadId)
    ()
  }
  def uploadOpen(cfg: Config, db: Database): Unit = {
    val uploads = new PostgresUploads(db, cfg, UploadPolicy.production)
    val opened = uploads.open(owner, UploadFixtures.declaration(UploadFixtures.source(), 0, uploadContent, None))
    UploadFixtures.send(uploads, owner, opened.uploadId, UploadFixtures.part(0, uploadContent))
    ()
  }
  def uploadCommittedThenPurged(cfg: Config, db: Database): Unit = purge(new Auth(db, cfg), uploadCommitted(cfg, db))

  // ---- work -------------------------------------------------------------------------------------------------------------
  private def claimNow(a: SessionArchive): Claim =
    a.claim(a.knownProfiles, ClaimScope.Owner(owner), 300).getOrElse(throw new AssertionError("no job could be claimed"))
  def claimed(cfg: Config, db: Database): Unit = {
    val a = archive(db, cfg)
    a.ingest(owner, Fix.request(Fix.passages(1)))
    claimNow(a)
    ()
  }
  def failed(cfg: Config, db: Database): Unit = {
    val a = archive(db, cfg)
    a.ingest(owner, Fix.request(Fix.passages(1)))
    a.fail(claimNow(a), UnmatchedDecision.code, IndexingStage.Annotation)
  }
  def retried(cfg: Config, db: Database): Unit = {
    val a = archive(db, cfg)
    val auth = new Auth(db, cfg)
    val (_, ia) = AccountFixtures.session(auth, owner)
    a.ingest(owner, Fix.request(Fix.passages(1)))
    val claim = claimNow(a)
    a.fail(claim, UnmatchedDecision.code, IndexingStage.Annotation)
    auth.mutate(ia, envelope(Operation.RetryJob(claim.jobId)))
    ()
  }
  def massRetried(cfg: Config, db: Database): Unit = {
    val a = archive(db, cfg)
    val auth = new Auth(db, cfg)
    val (_, ia) = AccountFixtures.session(auth, owner)
    a.ingest(owner, Fix.request(Fix.passages(1)))
    a.fail(claimNow(a), UnmatchedDecision.code, IndexingStage.Annotation)
    val plan = auth.previewMassRetry(ia)
    auth.mutate(ia, envelope(Operation.ApplyMassRetry(plan.targetProfile, plan.selectionHash, true)))
    ()
  }
  /** The owner's rebuild through the product's door: the operation's receipt is committed with the jobs and the cohort. (The
    * port object alone writes no receipt, and the importer refuses a positive cohort without one: README, "Work cohorts".) */
  private def rebuild(cfg: Config, db: Database): Unit = {
    val auth = new Auth(db, cfg)
    val (_, ia) = AccountFixtures.session(auth, owner)
    val plan = auth.previewOwnerReindex(ia)
    auth.mutate(ia, envelope(Operation.ApplyOwnerReindex(plan.targetProfile, plan.selectionHash, true)))
    ()
  }
  def rebuildRequested(cfg: Config, db: Database): Unit = {
    val a = archive(db, cfg)
    val w = worker(a, cfg)
    val id = a.ingest(owner, Fix.request(Fix.passages(2))).sessionId
    drain(w)
    published(a, id, 1)
    rebuild(cfg, db)
  }
  def rebuildCompleted(cfg: Config, db: Database): Unit = {
    val a = archive(db, cfg)
    val w = worker(a, cfg)
    val reindex = new PostgresOwnerReindex(db)
    val id = a.ingest(owner, Fix.request(Fix.passages(2))).sessionId
    drain(w)
    rebuild(cfg, db)
    drain(w)
    published(a, id, 1)
    assert(reindex.completed(owner), "the rebuild's cohort is not complete")
  }
  def collectorReports(cfg: Config, db: Database): Unit = {
    val store = new PostgresCollectorProgressStore(db)
    def report(n: Long) = CollectorProgressUpdate("collector", n, UUID.randomUUID(), CollectorPhase.Uploading, Instant.now().toString,
      CollectorCounters(1, 1, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, n), 100L, 90L, Some(10L), None)
    assert(store.update(owner, report(1L), Instant.now()).accepted)
    assert(store.update(owner, report(2L), Instant.now()).accepted)
  }
  private val kept = ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(1, 0), false, "kept goal", List("synthetic"))))
  private val accepted = CheckpointJson.decision(ProblemPassages.Decision(Vector.empty))
  private val input = Json.obj("window" -> Json.fromString("same input"))
  private def reserve(a: SessionArchive, claim: Claim, key: CheckpointKey): Int = a.reserveAnnotation(claim, key) match {
    case AnnotationReservation.Reserved(attempt) => attempt
    case other => throw new AssertionError(s"the window was not authorized: $other")
  }
  /** A run that accepted a window, stored the embedding of it, kept a window's partial answer and was deferred. */
  def deferredRun(cfg: Config, db: Database): Unit = {
    val a = archive(db, cfg)
    val content = UploadFixtures.header(1) ++ UploadFixtures.pi("m1", "s", "user", "first window of the deferred run", 1) ++ UploadFixtures.pi("m2", "m1", "assistant", "second window", 2)
    val receipt = a.ingest(owner, UploadFixtures.request(UploadFixtures.source(), 0, content))
    val claim = claimNow(a)
    assertEquals(claim.jobId, receipt.jobId)
    val space = EmbeddingSpaceDescriptor.from(cfg.embedding).id
    val k0 = IndexCheckpoints.annotation(claim, 0, input)
    a.acceptAnnotation(claim, k0, reserve(a, claim, k0), 0, accepted)
    val chunk = Chunk(UUID.randomUUID(), receipt.sessionId, "first window", "a summary", Nil, Nil, 0.0)
    a.checkpoint(claim, IndexCheckpoints.embedding(claim, 0, 0, space, List(chunk)), CheckpointJson.vectors(List(List(1.0, 0.0, 0.0))))
    val k1 = IndexCheckpoints.annotation(claim, 1, input)
    a.continueAnnotation(claim, k1, reserve(a, claim, k1), AnnotationPartial(kept, 2, 1, 1, Vector(1), UUID.randomUUID()))
    assert(a.defer(claim, 2), "the deferred run was not returned to the queue")
  }

  // ---- publication and search ---------------------------------------------------------------------------------------------
  def publishedOnce(cfg: Config, db: Database): Unit = {
    val a = archive(db, cfg)
    val id = a.ingest(owner, Fix.request(Fix.passages(2))).sessionId
    drain(worker(a, cfg))
    published(a, id, 1)
  }
  /** Two revisions of one session, each published; `second` makes the second request from the first. */
  def republished(first: List[Message])(second: IngestRequest => IngestRequest)(cfg: Config, db: Database): Unit = {
    val a = archive(db, cfg)
    val w = worker(a, cfg)
    val one = Fix.request(first)
    val id = a.ingest(owner, one).sessionId
    drain(w)
    published(a, id, 1)
    a.ingest(owner, second(one))
    drain(w)
    published(a, id, 2)
  }
  val appendOf: IngestRequest => IngestRequest = one => Fix.request(Fix.passages(3), Some(one.source), 1)
  val retaggedAppendOf: IngestRequest => IngestRequest = one => { val r = appendOf(one); r.copy(metadata = r.metadata.copy(tags = List("blue"))) }
  val replacementOf: IngestRequest => IngestRequest = one => Fix.request(List(Fix.message("n0-alpha", 0, "a replacement text")), Some(one.source), 1)
  /** A first window that is full: its Context message makes it carry (the incremental child carries the first window's pieces). */
  val fullFirstWindow: List[Message] = List(Fix.message("n0-alpha", 0, "harbor alpha finding"), Fix.message("n1-beta", 1, "meadow beta finding"),
    Fix.message("c2", 2, "\u0001" * (11 * ProblemPassages.maximumFragmentBytes)), Fix.message("n3-gamma", 3, "quartz gamma finding"))
  val carriedAppendOf: IngestRequest => IngestRequest = one => Fix.request(fullFirstWindow :+ Fix.message("n4-delta", 4, "harbor delta finding"), Some(one.source), 1)
  /** An append that is ingested and not published yet. */
  def appendedNotPublished(cfg: Config, db: Database): Unit = {
    val a = archive(db, cfg)
    val one = Fix.request(Fix.passages(2))
    val id = a.ingest(owner, one).sessionId
    drain(worker(a, cfg))
    published(a, id, 1)
    a.ingest(owner, appendOf(one))
    ()
  }
  /** Published, then the owner's indexing is switched off (the owner's publication is held), and, when `again`, on. */
  def switchedOffOn(again: Boolean)(cfg: Config, db: Database): Unit = {
    val a = archive(db, cfg)
    val w = worker(a, cfg)
    val auth = new Auth(db, cfg)
    val (cookie, _) = AccountFixtures.session(auth, owner)
    val id = a.ingest(owner, Fix.request(Fix.passages(2))).sessionId
    drain(w)
    published(a, id, 1)
    indexingDoor(auth, cfg, cookie, owner, "disabled")
    drain(w)
    if (again) {
      indexingDoor(auth, cfg, cookie, owner, "enabled")
      drain(w)
    }
  }
  /** A publication that the count limit of one omits from the index; when `again`, an append is then published within the limit. */
  def omittedByCount(again: Boolean)(cfg: Config, db: Database): Unit = {
    val small = new PostgresArchive(db, cfg) { override protected def piecesCountLimit: Int = 1 }
    val one = Fix.request(Fix.passages(2))
    small.ingest(owner, one)
    drain(worker(small, cfg))
    if (again) {
      val a = archive(db, cfg)
      val id = a.ingest(owner, appendOf(one)).sessionId
      drain(worker(a, cfg))
      published(a, id, 2)
    }
  }
  def publishedThenPurged(sessions: Int)(cfg: Config, db: Database): Unit = {
    val a = archive(db, cfg)
    val auth = new Auth(db, cfg)
    val ids = Vector.fill(sessions)(a.ingest(owner, Fix.request(Fix.passages(2))).sessionId)
    drain(worker(a, cfg))
    ids.foreach(published(a, _, 1))
    ids.foreach(purge(auth, _))
  }
  /** The first start of two: the archive's embedding space is of width four and one session is published in it. */
  val publishedInEarlierWidth: Stage = (earlierWidth, (cfg, db) => {
    val a = archive(db, cfg)
    val id = a.ingest(owner, Fix.request(Fix.passages(2))).sessionId
    drain(ModelFixtures.worker(a, new Fix.Scripted, embedder(4), cfg, logstage.IzLogger()))
    published(a, id, 1)
  })
  /** The deployment is back in the earlier space: a start in the other width, then the width the session was published in. */
  val publishedThenSpaceLeft: Stage = (c => c, (cfg, db) => {
    val a = archive(db, cfg)
    val id = a.ingest(owner, Fix.request(Fix.passages(2))).sessionId
    drain(worker(a, cfg))
    published(a, id, 1)
  })
  /** Published in the deployment's space, then the owner's indexing switched off (the stage runs under `choosable`). */
  val publishedThenOff: Stage = (choosable, (cfg, db) => {
    val a = archive(db, cfg)
    val auth = new Auth(db, cfg)
    val (cookie, _) = AccountFixtures.session(auth, owner)
    val id = a.ingest(owner, Fix.request(Fix.passages(2))).sessionId
    drain(worker(a, cfg))
    published(a, id, 1)
    indexingDoor(auth, cfg, cookie, owner, "disabled")
  })
  val spaceChangedChoosable: Stage = (c => earlierWidth(choosable(c)), (_, _) => ())
  val spaceChanged: Stage = (earlierWidth, (_, _) => ())
  def spaceChangeCompleted(cfg: Config, db: Database): Unit = { drain(worker(archive(db, cfg), cfg)); () }
  def heldWalk(cfg: Config, db: Database): Unit = {
    val seen = ListBuffer.empty[HeldFillWalk.Result]
    HeldFillWalk.run(new PostgresHeldFillWalk(db), 1, 128, 1)((_, r) => { seen += r; () }).unsafeRunSync()
    println(s"  held fill walk: ${seen.toList}")
  }
  def deferredByDefault(cfg: Config, db: Database): Unit = {
    val a = archive(db, cfg)
    a.ingest(owner, Fix.request(Fix.passages(2)))
    drain(worker(a, cfg))
  }
  def optedInAgainstDefault(cfg: Config, db: Database): Unit = {
    val a = archive(db, cfg)
    val auth = new Auth(db, cfg)
    val (cookie, _) = AccountFixtures.session(auth, owner)
    indexingDoor(auth, cfg, cookie, owner, "enabled")
    val id = a.ingest(owner, Fix.request(Fix.passages(2))).sessionId
    drain(worker(a, cfg))
    published(a, id, 1)
  }
}

/** What a suite of the census shares: one test a history, each judged on its own. */
private[clickhouse] abstract class PreflightCensusSuite extends munit.FunSuite {
  import PreflightCensus.*
  protected def census(name: String, expect: Expect = Admit, shape: Config => Config = c => c, earlier: List[Stage] = Nil)(write: (Config, Database) => Unit): Unit =
    test(name) { StoreCommand.timed(name) { judge(name, expect, attempt(name, shape, earlier)(write)) } }
}

/** Histories of accounts and authority. */
final class PostgresToClickHousePreflightCensusAccountsTest extends PreflightCensusSuite {
  // Measured on 15 Dec 2026, largest completed case time: 25.0 s (host load 17 to 65; every case starts its own PostgreSQL database). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 75.seconds
  import CensusHistories.*
  import PreflightCensus.Refuse

  census("A1 declared users only (the control)")((_, _) => ())
  census("A2 a pending sign-up", shape = approval)(signedUp)
  census("A3 an approved sign-up", shape = approval)(approved)
  census("A3b a sign-up that needs no approval, active at once", shape = openSignup)(signedUpOpen)
  census("A4 a rejected sign-up", shape = approval)(rejected)
  census("A5 a declared user disabled in the configuration",
    shape = c => c.copy(users = c.users :+ UserConfig("d", "d", c.users.head.passwordHashFile, false, false)))((_, _) => ())
  census("A6 a user who owns a session, removed from the configuration at a restart", earlier = List(ownsASession),
    shape = c => c.copy(users = c.users.filterNot(_.id == "c")))((_, _) => ())
  census("A6b a user who owns a session, disabled in the configuration at a restart", earlier = List(ownsASession),
    shape = c => c.copy(users = c.users.map(u => if (u.id == "c") u.copy(enabled = false) else u)))((_, _) => ())
  census("A7 bearer tokens: one kept, one revoked")(tokens)
  census("A7b a configured bearer token", shape = c => c.copy(staticTokens = List(AccountFixtures.configured(owner)._1)))((_, _) => ())
  census("A7c a browser session expired by the product's clock")(expiredSession)
  census("A8 a group, an accepted invite, a pending invite")((cfg, db) => { groups(cfg, db); () })
  census("A8b a member removed from the group")(groupsRemoved)
  census("A9 the indexing preference switched off and on again", shape = choosable)(indexingChoices)
  census("A9b an enrollment issued and not used", shape = approval)(enrollmentIssued)
  census("A9c an enrollment used", shape = approval)(enrolled)
  census("A9d an enrollment issued and expired by the product's clock", shape = approval)(enrollmentExpired)
}

/** Histories of content: sessions, raw files and uploads. */
final class PostgresToClickHousePreflightCensusContentTest extends PreflightCensusSuite {
  // Measured on 15 Dec 2026, largest completed case time: 30.5 s (host load 17 to 65). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 105.seconds
  import CensusHistories.*
  import PreflightCensus.Refuse

  census("C10 one session (a queued job)")(oneSession)
  census("C11 an append")(appended)
  census("C12 a replacement of the content")(replaced)
  census("C13 a purged session")(purged)
  census("C13b a session purged and ingested again from the same source")(purgedThenIngestedAgain)
  census("C14 a raw file of several windows")(longRawFile)
  // NAMED: HARDENING-OWED.md, "The ClickHouse archive importer's receiving envelope" (ruling L; a stated limit under owner decision Q599):
  // one value at most 1 MiB + 1 KiB (`measuredPopulation`), a message of 1,300,000 characters is refused `Limit` at the message.
  census("C14b one message above the block size", expect = Refuse("Limit", "Message", "Preflight"))(longMessage)
  census("C15 an upload committed")((cfg, db) => { uploadCommitted(cfg, db); () })
  census("C15b an upload aborted")(uploadAborted)
  // NAMED: chronicle/README.md, "Before `run`": "Finish or abort uploads and wait for jobs: live work is refused as `LiveWork`" (ruling K).
  census("C15c an upload in progress", expect = Refuse("LiveWork", "-", "Freeze"))(uploadOpen)
  census("C15d a committed upload whose revision was purged")(uploadCommittedThenPurged)
}

/** Histories of work: the queue, the owner's operations, the collector, a deferred run. */
final class PostgresToClickHousePreflightCensusWorkTest extends PreflightCensusSuite {
  // Measured on 15 Dec 2026, largest completed case time: 34.9 s (host load 17 to 65). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 105.seconds
  import CensusHistories.*
  import PreflightCensus.Refuse

  // NAMED: chronicle/README.md, "Before `run`": "wait for jobs: live work is refused as `LiveWork`" (ruling K).
  census("W16 a job claimed and left in flight", expect = Refuse("LiveWork", "-", "Freeze"))(claimed)
  census("W16b a failed job")(failed)
  census("W16c a failed job retried")(retried)
  census("W16d a mass retry")(massRetried)
  census("W16e a rebuild requested (a cohort)")(rebuildRequested)
  census("W16f a rebuild completed (a generation retired)")(rebuildCompleted)
  census("W16g a collector with two reports")(collectorReports)
  census("W16h a deferred run with an accepted window and a stored partial")(deferredRun)
}

/** Histories of publication and search. */
final class PostgresToClickHousePreflightCensusPublicationTest extends PreflightCensusSuite {
  // Measured on 15 Dec 2026, largest completed case time: 43.1 s (host load 33 to 37). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 135.seconds
  import CensusHistories.*
  import PreflightCensus.Refuse

  census("P17 published once")(publishedOnce)
  census("P18 published twice: an append")(republished(Fix.passages(2))(appendOf))
  census("P18b published twice: an append with changed tags")(republished(Fix.passages(2))(retaggedAppendOf))
  census("P18c published twice: a replacement")(republished(Fix.passages(2))(replacementOf))
  census("P18d published twice: an append over a full first window")(republished(fullFirstWindow)(carriedAppendOf))
  census("P18e an append ingested and not published")(appendedNotPublished)
  census("P19 published, then the owner's indexing switched off", shape = choosable)(switchedOffOn(false))
  census("P19b published, switched off, then on again", shape = choosable)(switchedOffOn(true))
  census("P20 a publication omitted by the count limit")(omittedByCount(false))
  census("P20b omitted by the count limit, then published again")(omittedByCount(true))
  census("P21 a session published and then purged")(publishedThenPurged(1))
  census("P21b two sessions published and then purged")(publishedThenPurged(2))
}

/** Histories of embedding spaces, held publications and the deployment's default of indexing. */
final class PostgresToClickHousePreflightCensusSpacesTest extends PreflightCensusSuite {
  // Measured on 15 Dec 2026, largest completed case time: 36.6 s (host load 17 to 65). The limit is three times the largest,
  // rounded up to 15 s.
  override val munitTimeout: Duration = 120.seconds
  import CensusHistories.*
  import PreflightCensus.Refuse

  // NAMED: chronicle/README.md, transfer search section: "a valid retained width not declared for INSERT refuses `Deployment`"
  // (see also HARDENING-OWED.md, c19a `store-import-widths`: the importer knows the configured width only).
  census("S23 an earlier embedding space retained: the width changed, the old publication kept", earlier = List(publishedInEarlierWidth),
    expect = Refuse("Deployment", "Piece", "Preflight"))((_, _) => ())
  census("S23b the width changed and the session published again in the new space", earlier = List(publishedInEarlierWidth))(spaceChangeCompleted)
  // The walk answers `OrdinaryCurrent` here: nothing was held, so no held restore was produced by these two histories.
  census("S25 the held fill walk after the deployment left a space and came back (nothing is held)",
    earlier = List(publishedThenSpaceLeft, spaceChanged))(heldWalk)
  census("S25c the fill walk with the owner's indexing off, after the deployment left a space and came back", shape = choosable,
    earlier = List(publishedThenOff, spaceChangedChoosable))(heldWalk)
  census("S26 an owner whose indexing is off by the deployment's default", shape = off)(deferredByDefault)
  census("S26b an owner who chose indexing on against the default off", shape = off)(optedInAgainstDefault)
}
