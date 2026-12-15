package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, Release}
import chronicle.api.{Chunk, ClientEnvelope, Message, Operation, Scope, SourceIdentity}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport
import io.circe.Json
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.UUID
import ponygirls.auth.{AccountJson, AccountRequest, IndexingChoice, IndexingPolicy, IndexingService, Totp}
import ponygirls.mongodb.{ServerSuite, TestDatabase}
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The census of what the MongoDB importer admits: an ordinary history of the PostgreSQL product, written only through the
  * product's own doors, commands and in-process workers, then the REAL unsliced `migrate-store run` as far as the importer's
  * preflight. The release's opener hands the command MongoDB's real importer behind a wrapper that changes one thing: its
  * `preflight` is the real importer's, and when that has ANSWERED the wrapper ends the command (`Refusal.Interrupted`). So:
  * a command that ended `interrupted status=unknown` after the real preflight answered means ADMITTED; a
  * `refused code=… kind=… range=… phase=…` line means REFUSED, and the wrapper records whether the importer's own preflight
  * raised it (the target's importer) or not (the source's exporter, in an earlier phase). Nothing is reserved, copied or
  * retired; the source stays frozen and is dropped with its database.
  *
  * One line a history is printed to the log, `CENSUS<TAB>label<TAB>…`: the sealed record count and the verdict. A history
  * that the importer admits asserts that; a refusal that a decision or a stated limit names asserts its exact code, kind
  * and phase with the citation in a comment. A refusal that nothing names is not pinned: it is handed over. */
private[mongodb] object CensusRun extends munit.Assertions {
  private val private0700 = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def loadavg: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')

  /** One stage of a history: the configuration it starts the PostgreSQL product under (a function of the history's one
    * configuration, so that the key files of the accounts stay the same) and what is done through the product then. The last
    * stage's start is the one the command freezes. */
  final case class HistoryStage(config: Config => Config, work: (Config, Database) => Unit)
  def stage(work: (Config, Database) => Unit): HistoryStage = HistoryStage(c => c, work)

  /** What the command and the wrapper told: the sealed count, the verdict (`admitted`, or `refused code=… kind=…`), the phase of
    * the last report or of the refusal, and whether the importer's own preflight raised the refusal. */
  final case class Verdict(records: Option[Long], text: String, phase: Option[String], byImporter: Boolean, range: Option[String])

  /** What the wrapper saw of the importer's preflight. */
  final class Seen {
    @volatile var answered = false
    @volatile var refusal: Option[(String, Option[String], Option[String])] = None
    @volatile var fault: Option[String] = None
  }

  /** The importer that the opener observed, every method delegated. Only `preflight` is wrapped: the real importer's answer is
    * awaited; when it is an admission the command is ended (nothing is reserved), when it is a refusal it is raised unchanged. */
  private final class AfterPreflight(base: StoreImport, seen: Seen) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] =
      base.preflight(reservation, manifest, source).onError {
        case failure: TransferFailure => IO { seen.refusal = Some((failure.code.toString, failure.kind.map(_.toString), failure.range.map(_.toString))) }
        case other => IO { seen.fault = Some(other.getClass.getSimpleName) }
      }.flatTap(_ => IO { seen.answered = true } *> IO.raiseError[Unit](TransferFailure(Refusal.Interrupted)))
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

  private def policyJson(c: Config): Json = Json.obj("defaultEnabled" -> Json.fromBoolean(c.indexingPolicy.defaultEnabled),
    "allowOptIn" -> Json.fromBoolean(c.indexingPolicy.allowOptIn), "allowOptOut" -> Json.fromBoolean(c.indexingPolicy.allowOptOut))

  /** The real command over a started PostgreSQL archive and an empty MongoDB database, ended after the importer's preflight. */
  private def command(mongo: TestDatabase, config: Config, db: Database): Verdict = {
    val parent = Files.createDirectories(TransferCommandTestInputs.path.resolve("hm1").resolve("scratch"))
    val dir = Files.createTempDirectory(parent, "census-", private0700)
    try {
      val scratch = Files.createDirectory(dir.resolve("transfer"), private0700)
      val archive: UUID = run(new PostgresTransferFence(db, TransferPairSupport.inputs(config, db).binding).standing) match {
        case SourceStanding.Active(a) => a
        case other => throw new AssertionError(s"the fresh archive is not Active: $other")
      }
      val id = FreezeId(UUID.randomUUID())
      val seen = new Seen
      val json: Json = {
        val base = TransferCommandTestInputs.put(TransferCommandTestInputs.settings(config, archive, scratch), "mongodb",
          Json.obj("url" -> Json.fromString(mongo.endpoint.uri), "database" -> Json.fromString(mongo.endpoint.database)))
        (Rehearsed.extras(config) :+ ("indexing" -> policyJson(config))).foldLeft(base)((json, member) => TransferCommandTestInputs.put(json, member._1, member._2))
      }
      val checkScratch: Path => Path = {
        val production = try { TransferCommandBindings.checkedScratch(scratch); true } catch { case TransferCommandConfig.Invalid(_) => false }
        if (production) TransferCommandBindings.checkedScratch else (p: Path) => TransferCommandBindings.checkedScratchWithin(dir, p)
      }
      val release: Release = Release(Some(new Opener {
        def open(target: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] =
          MongoCommandEndpoint.opener.open(target, request).map(native => new Native(native.observed, new AfterPreflight(native.importer, seen)))
      }), None)
      val path = dir.resolve("config.json")
      Files.writeString(path, json.noSpaces)
      val out, err = ListBuffer.empty[String]
      val code = run(TransferCommand.execute(TransferCommandTestInputs.invocation(path.toString, "run", id), release, IO.pure(false),
        line => IO { out.synchronized { out += line }; () }, line => IO { err.synchronized { err += line }; () }, checkScratch)).code
      val text = (out ++ err).mkString("\n")
      assert(!text.contains(Product.databasePassword) && !text.contains(scratch.toString) && !text.contains(mongo.endpoint.uri), "the lines name a secret or a location")
      val lines = err.toList
      val records = lines.collectFirst { case l if l.contains(" sealed records=") => l.split(" sealed records=")(1).takeWhile(_.isDigit).toLong }
      val phases = lines.flatMap(_.split(" phase=").lift(1)).map(_.takeWhile(_ != ' '))
      val refusedLine = lines.find(_.contains(" refused code=")).toList.flatMap(_.split(" ").toList)
      def token(name: String): Option[String] = refusedLine.find(_.startsWith(name + "=")).map(_.drop(name.length + 1))
      if (seen.answered) {
        // The command ended after the real preflight answered: only the wrapper's own interruption, told as an unknown outcome.
        assertEquals(code, 1)
        assert(lines.exists(_.contains(" interrupted status=unknown")) && refusedLine.isEmpty, s"the command did not end by the wrapper's interruption: ${lines.lastOption}")
        Verdict(records, "admitted", phases.lastOption, false, None)
      } else if (refusedLine.nonEmpty) {
        Verdict(records, s"refused code=${token("code").getOrElse("?")} kind=${token("kind").getOrElse("none")}", token("phase"), seen.refusal.nonEmpty, token("range"))
      } else {
        Verdict(records, s"unclassified exit=$code fault=${seen.fault.getOrElse("none")} last=${lines.lastOption.getOrElse("")}", phases.lastOption, false, None)
      }
    } finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
  }

  /** One history: the stages through the product, then the command; the verdict is printed as one `CENSUS` line. */
  def attempt(mongo: TestDatabase, label: String, tweak: Config => Config, stages: List[HistoryStage]): Verdict = {
    val before = loadavg; val started = System.nanoTime()
    val verdict = TransferPairSupport.postgres { base =>
      val port = ModelsMountCases.freePort()
      val common = tweak(base).copy(listenPort = port, allowedOrigin = s"http://127.0.0.1:$port")
      def go(rest: List[HistoryStage]): Verdict = rest match {
        case last :: Nil =>
          val c = last.config(common)
          TransferPairSupport.started(c) { db => last.work(c, db); command(mongo, c, db) }
        case head :: tail =>
          val c = head.config(common)
          TransferPairSupport.started(c)(db => head.work(c, db))
          go(tail)
        case Nil => throw new AssertionError("a history has no stage")
      }
      go(stages)
    }
    println(f"CENSUS\t$label\trecords=${verdict.records.fold("none")(_.toString)}\t${verdict.text}\trange=${verdict.range.getOrElse("none")}\tphase=${verdict.phase.getOrElse("none")}\t" +
      f"importer=${verdict.byImporter}\t${(System.nanoTime() - started) / 1e9}%.1f s\tload $before -> $loadavg")
    verdict
  }
}

/** The histories, each a function of the configuration and the started PostgreSQL archive, made through the product. */
private[mongodb] object CensusHistories extends munit.Assertions {
  import CensusRun.{HistoryStage, stage}
  type Work = (Config, Database) => Unit
  val owner = "a"
  private val password = AccountFixtures.imperativePassword
  private val totpSecret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
  private def same(obtained: Any, expected: Any, clue: => Any = ""): Unit = assertEquals[Any, Any](obtained, expected, clue)

  // ---- configurations ----------------------------------------------------------------------------------------------

  /** The imperative accounts on, with sign-up that needs approval or not, and the enrollment on or off. */
  def accountsOn(approval: Boolean, enrollment: Boolean)(base: Config): Config = {
    val on = AccountFixtures.switchedOn(base)
    on.copy(accounts = on.accounts.map(a => a.copy(signup = a.signup.copy(requireApproval = approval), enrollment = a.enrollment.copy(enabled = enrollment))))
  }
  /** Indexing on by the deployment's default, an owner free to choose either way. */
  def indexed(c: Config): Config = c.copy(indexingPolicy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true))
  def indexedWithAccounts(approval: Boolean, enrollment: Boolean)(c: Config): Config = indexed(accountsOn(approval, enrollment)(c))
  /** Indexing off by the deployment's default. */
  def unindexed(c: Config): Config = c.copy(indexingPolicy = IndexingPolicy(defaultEnabled = false, allowOptIn = true, allowOptOut = true))
  private def declaredUser(c: Config, enabled: Boolean): Config = c.copy(users = c.users :+ UserConfig("d", "d", c.users.head.passwordHashFile, enabled, false))

  // ---- accounts and authority -----------------------------------------------------------------------------------------

  val control: Work = (_, _) => ()
  val pendingSignUp: Work = (c, db) => {
    val d = new AccountFixtures.Dispatcher(new Auth(db, c))
    same(d.signUpReply(AccountFixtures.username()).status, 202)
  }
  private def decided(path: String): Work = (c, db) => {
    val auth = new Auth(db, c)
    val d = new AccountFixtures.Dispatcher(auth)
    val (cookie, _) = AccountFixtures.session(auth, "a")
    val name = AccountFixtures.username()
    same(d.signUpReply(name).status, 202)
    same(d.request("POST", s"/admin/users/$name/$path", Some(Json.obj()), Some(cookie), Some("a")).status, 200)
  }
  val approvedSignUp: Work = decided("approve")
  val rejectedSignUp: Work = decided("reject")
  val openSignUp: Work = (c, db) => { new AccountFixtures.Dispatcher(new Auth(db, c)).signUp(AccountFixtures.username()); () }
  val declaredDisabled: Config => Config = declaredUser(_, false)
  /** A user who owns a session is removed from the configuration by a restart of the product. */
  val removedOwner: List[HistoryStage] = List(
    HistoryStage(declaredUser(_, true), (c, db) => { new PostgresArchive(db, c).ingest("d", Product.snapshot()); () }),
    stage((_, _) => ()))
  private def envelope(o: Operation): ClientEnvelope = ClientEnvelope(UUID.randomUUID(), o)
  val mintedAndRevoked: Work = (c, db) => {
    val auth = new Auth(db, c)
    val ia = AccountFixtures.session(auth, "a")._2
    auth.mutate(ia, envelope(Operation.MintToken("kept", List(Scope.Read, Scope.Raw))))
    val spent = auth.mutate(ia, envelope(Operation.MintToken("revoked", List(Scope.Read)))).asInstanceOf[chronicle.api.Result.Token].result
    auth.mutate(ia, envelope(Operation.RevokeToken(spent.token.id)))
    ()
  }
  val configuredToken: Config => Config = c => c.copy(staticTokens = List(AccountFixtures.configured("b", List(Scope.Read))._1))
  private def pastClock: java.time.Clock = java.time.Clock.offset(java.time.Clock.systemUTC(), java.time.Duration.ofDays(-2))
  private def pastAuth(db: Database, c: Config): Auth = {
    val clock = pastClock
    new Auth(db, c, new chronicle.JobBudget(chronicle.JobLimits.production, clock), clock)
  }
  private def expired(db: Database, table: String): Long =
    db.transaction(cn => Sql.one(cn, s"SELECT count(*) FROM $table WHERE expires_at < now()")(_.getLong(1))).getOrElse(0L)
  /** A browser session that was made two days ago under a clock two days back, so that it has expired. */
  val expiredSession: Work = (c, db) => {
    AccountFixtures.session(pastAuth(db, c), "a")
    assert(expired(db, "ponygirls_account_sessions") > 0, "the session has not expired")
  }
  val expiredEnrollment: Work = (c, db) => {
    val auth = pastAuth(db, c)
    val (cookie, _) = AccountFixtures.session(auth, "a")
    val reply = new AccountFixtures.Dispatcher(auth).request("POST", "/admin/enrollments", Some(Json.obj("username" -> Json.fromString("expired1"))), Some(cookie), Some("a"))
    assert(reply.body.hcursor.get[String]("code").isRight, "no enrollment was made")
    assert(expired(db, "ponygirls_imperative_enrollments") > 0, "the enrollment has not expired")
  }
  private def entity(auth: Auth, i: Identity, o: Operation): UUID = auth.mutate(i, envelope(o)).asInstanceOf[chronicle.api.Result.Mutation].receipt.entityId.get
  /** A group of the owner `a` with a member (b accepted) and a pending invitation (c). */
  val groupWithMember: Work = (c, db) => {
    val auth = new Auth(db, c)
    val ia = AccountFixtures.session(auth, "a")._2
    val ib = AccountFixtures.session(auth, "b")._2
    val group = entity(auth, ia, Operation.CreateGroup("census readers"))
    auth.mutate(ib, envelope(Operation.AcceptInvite(entity(auth, ia, Operation.Invite(group, "b")), true)))
    entity(auth, ia, Operation.Invite(group, "c"))
    ()
  }
  val memberRemoved: Work = (c, db) => {
    val auth = new Auth(db, c)
    val ia = AccountFixtures.session(auth, "a")._2
    val ib = AccountFixtures.session(auth, "b")._2
    val group = entity(auth, ia, Operation.CreateGroup("census readers"))
    auth.mutate(ib, envelope(Operation.AcceptInvite(entity(auth, ia, Operation.Invite(group, "b")), true)))
    auth.mutate(ia, envelope(Operation.RemoveMember(group, "b")))
    ()
  }
  private def indexingRoute(auth: Auth, c: Config, method: String, path: String, session: String, actor: String, body: Option[Json]): Int =
    AccountPlane.resource(auth.accounts, auth.declared, auth.clock).use { plane =>
      plane.api.handleIndexing(c.indexingPolicy, plane.declared, auth.indexing(plane),
        AccountRequest(method, path, body, Vector(AccountJson.actor(actor)), auth.accountSession(session), Some(session), "192.0.2.251"))
    }.unsafeRunSync().status
  /** The owner's own choice about indexing, through the account route: off, then on again. */
  val indexingOffAndOn: Work = (c, db) => {
    val auth = new Auth(db, c)
    val cookie = AccountFixtures.session(auth, "b")._1
    def choose(value: String): Unit = same(indexingRoute(auth, c, "POST", "/indexing", cookie, "b", Some(Json.obj("choice" -> Json.fromString(value)))), 200)
    choose("disabled"); choose("enabled")
  }
  /** An enrollment that an administrator made and its holder used. */
  val enrollmentUsed: Work = (c, db) => {
    val auth = new Auth(db, c)
    val d = new AccountFixtures.Dispatcher(auth)
    val (cookie, _) = AccountFixtures.session(auth, "a")
    val reply = d.request("POST", "/admin/enrollments", Some(Json.obj("username" -> Json.fromString("enrolled1"))), Some(cookie), Some("a"))
    val code = reply.body.hcursor.get[String]("code").toOption.getOrElse(throw new AssertionError("no enrollment was made"))
    val totp = Totp.code(Totp.decodeSecret(totpSecret).get, Totp.stepAt(auth.clock.instant()))
    same(d.request("POST", "/enrollments/redeem", Some(Json.obj("code" -> Json.fromString(code), "email" -> Json.fromString("enrolled1@example.test"),
      "password" -> Json.fromString(password), "totpSecret" -> Json.fromString(totpSecret), "totpCode" -> Json.fromString(totp), "requireTotp" -> Json.False)), None, None).status, 200)
  }

  // ---- content ------------------------------------------------------------------------------------------------------

  private def archive(c: Config, db: Database): PostgresArchive = new PostgresArchive(db, c)
  private val c1 = UploadFixtures.header(1) ++ UploadFixtures.pi("m1", "s", "user", "first message", 1)
  private val c2 = c1 ++ UploadFixtures.pi("m2", "m1", "assistant", "second message", 2)
  val oneSession: Work = (c, db) => { archive(c, db).ingest(owner, Product.snapshot()); () }
  val appended: Work = (c, db) => {
    val a = archive(c, db); val src = UploadFixtures.source()
    a.ingest(owner, UploadFixtures.request(src, 0, c1)); a.ingest(owner, UploadFixtures.request(src, 1, c2)); ()
  }
  val replaced: Work = (c, db) => {
    val a = archive(c, db); val src = UploadFixtures.source()
    a.ingest(owner, UploadFixtures.request(src, 0, c1))
    a.ingest(owner, UploadFixtures.request(src, 1, UploadFixtures.header(1) ++ UploadFixtures.pi("r1", "s", "user", "a rewritten start", 1))); ()
  }
  private def purge(c: Config, db: Database, id: UUID*): Unit = {
    val auth = new Auth(db, c)
    val ia = AccountFixtures.session(auth, owner)._2
    id.foreach(i => auth.mutate(ia, envelope(Operation.Purge(i))))
  }
  private def sweep(db: Database): Unit = new PostgresMaintenance(db.maintenance, logstage.IzLogger()).deletePurged.unsafeRunSync()
  val purgedNotSwept: Work = (c, db) => { purge(c, db, archive(c, db).ingest(owner, Product.snapshot()).sessionId) }
  val purgedAndSwept: Work = (c, db) => { purge(c, db, archive(c, db).ingest(owner, Product.snapshot()).sessionId); sweep(db) }
  val purgedAndIngestedAgain: Work = (c, db) => {
    val a = archive(c, db); val src = UploadFixtures.source()
    purge(c, db, a.ingest(owner, UploadFixtures.request(src, 0, c1)).sessionId); sweep(db)
    a.ingest(owner, UploadFixtures.request(src, 0, c1)); ()
  }
  /** Three revisions of one session, each message of 1.2 million characters: the raw file grows to 3.6 MB. */
  val rawLarge: Work = (c, db) => {
    val a = archive(c, db); val src = UploadFixtures.source()
    val big = "k" * 1200000
    val r1 = UploadFixtures.header(1) ++ UploadFixtures.pi("b1", "s", "user", big, 1)
    val r2 = r1 ++ UploadFixtures.pi("b2", "b1", "assistant", big, 2)
    val r3 = r2 ++ UploadFixtures.pi("b3", "b2", "user", big, 3)
    a.ingest(owner, UploadFixtures.request(src, 0, r1)); a.ingest(owner, UploadFixtures.request(src, 1, r2)); a.ingest(owner, UploadFixtures.request(src, 2, r3)); ()
  }
  private val base2 = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "upload one", 1)
  private val delta2 = UploadFixtures.pi("u2", "u1", "assistant", "upload two", 2)
  private def opened(x: Rehearsed.Doors): UUID = x.uploads.open(owner, UploadFixtures.declaration(UploadFixtures.source(), 0, base2 ++ delta2, None)).uploadId
  private def parts(x: Rehearsed.Doors, id: UUID): Unit = {
    UploadFixtures.send(x.uploads, owner, id, UploadFixtures.part(0, base2)); UploadFixtures.send(x.uploads, owner, id, UploadFixtures.part(1, delta2)); ()
  }
  val uploadCommitted: Work = (c, db) => { val x = Rehearsed.pgDoors(db, c); val id = opened(x); parts(x, id); x.uploads.commit(owner, id); () }
  val uploadAborted: Work = (c, db) => { val x = Rehearsed.pgDoors(db, c); val id = opened(x); parts(x, id); x.uploads.abort(owner, id); () }
  val uploadInProgress: Work = (c, db) => {
    val x = Rehearsed.pgDoors(db, c); val id = opened(x)
    UploadFixtures.send(x.uploads, owner, id, UploadFixtures.part(0, base2)); ()
  }
  val uploadCommittedThenPurged: Work = (c, db) => {
    val x = Rehearsed.pgDoors(db, c); val id = opened(x); parts(x, id)
    purge(c, db, x.uploads.commit(owner, id).sessionId); sweep(db)
  }

  // ---- work ---------------------------------------------------------------------------------------------------------

  private def claimNow(a: SessionArchive): Claim = a.claim(a.knownProfiles, ClaimScope.Owner(owner), 300).getOrElse(throw new AssertionError("no job could be claimed"))
  private def reserve(a: SessionArchive, claim: Claim, key: CheckpointKey): Int = a.reserveAnnotation(claim, key) match {
    case AnnotationReservation.Reserved(attempt) => attempt
    case other => throw new AssertionError(s"the window was not authorized: $other")
  }
  val queuedJob: Work = oneSession
  val claimedInFlight: Work = (c, db) => { val a = archive(c, db); a.ingest(owner, Product.snapshot()); claimNow(a); () }
  val failedJob: Work = (c, db) => { val a = archive(c, db); a.ingest(owner, Product.snapshot()); a.fail(claimNow(a), UnmatchedDecision.code, IndexingStage.Annotation); () }
  val retriedJob: Work = (c, db) => {
    val a = archive(c, db); val auth = new Auth(db, c)
    val job = a.ingest(owner, Product.snapshot()).jobId
    a.fail(claimNow(a), UnmatchedDecision.code, IndexingStage.Annotation)
    auth.mutate(AccountFixtures.session(auth, owner)._2, envelope(Operation.RetryJob(job))); ()
  }
  val massRetried: Work = (c, db) => {
    val a = archive(c, db); val auth = new Auth(db, c)
    val ia = AccountFixtures.session(auth, owner)._2
    a.ingest(owner, Product.snapshot())
    a.fail(claimNow(a), UnmatchedDecision.code, IndexingStage.Annotation)
    val plan = auth.previewMassRetry(ia)
    auth.mutate(ia, envelope(Operation.ApplyMassRetry(plan.targetProfile, plan.selectionHash, true))); ()
  }
  /** A rebuild of the owner's index while a claim is in flight (the product ends that claim and queues the run again). */
  val rebuildRequested: Work = (c, db) => {
    val x = Rehearsed.pgDoors(db, c)
    x.archive.ingest(owner, Product.snapshot())
    claimNow(x.archive)
    val plan = x.reindex.preview(owner)
    x.reindex(owner, UUID.randomUUID(), plan.targetProfile, plan.selectionHash, true); ()
  }
  /** The same rebuild, and its queued job then worked to the end by the in-process worker. */
  val rebuildCompleted: Work = (c, db) => {
    val x = Rehearsed.pgDoors(db, c)
    val request = PublicationFixtures.request(first)
    x.archive.ingest(owner, request)
    claimNow(x.archive)
    val plan = x.reindex.preview(owner)
    val id = UUID.randomUUID()
    x.reindex(owner, id, plan.targetProfile, plan.selectionHash, true)
    publishOnce(x.archive, c, "the rebuilt job")
    x.reindex.status(owner, id); ()
  }
  val collectorCheckpoints: Work = (c, db) => {
    val x = Rehearsed.pgDoors(db, c)
    val report = MongoTransferWorkImportFixtures.report
    assert(x.collectors.update(owner, report, Instant.now()).accepted)
    assert(x.collectors.update(owner, report.copy(sequence = report.sequence + 1), Instant.now()).accepted)
  }
  private val keptDecision = ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(1, 0), false, "kept goal", List("synthetic"))))
  /** A run that accepted a window, stored the embedding of it, kept a window's partial answer and was deferred. */
  val deferredRun: Work = (c, db) => {
    import MongoTransferWorkImportFixtures.{Accepted, Input}
    val a = archive(c, db)
    val c3 = UploadFixtures.header(1) ++ UploadFixtures.pi("m1", "s", "user", "first window of the deferred run", 1) ++ UploadFixtures.pi("m2", "m1", "assistant", "second window", 2)
    val r1 = a.ingest(owner, UploadFixtures.request(UploadFixtures.source(), 0, c3))
    val claim = claimNow(a)
    same(claim.jobId, r1.jobId)
    val space = EmbeddingSpaceDescriptor.from(c.embedding).id
    val k0 = IndexCheckpoints.annotation(claim, 0, Input)
    a.acceptAnnotation(claim, k0, reserve(a, claim, k0), 0, Accepted)
    val chunk = Chunk(UUID.randomUUID(), r1.sessionId, "first window", "a summary", Nil, Nil, 0.0)
    a.checkpoint(claim, IndexCheckpoints.embedding(claim, 0, 0, space, List(chunk)), CheckpointJson.vectors(List(List(1.0, 0.0, 0.0))))
    val k1 = IndexCheckpoints.annotation(claim, 1, Input)
    a.continueAnnotation(claim, k1, reserve(a, claim, k1), AnnotationPartial(keptDecision, 2, 1, 1, Vector(1), UUID.randomUUID()))
    assert(a.defer(claim, 2), "the deferred run was not returned to the queue"); ()
  }

  // ---- publication and search -------------------------------------------------------------------------------------

  val first: List[Message] = List(PublicationFixtures.message("n0-alpha", 0, "harbor alpha finding"), PublicationFixtures.message("n1-beta", 1, "meadow beta finding"))
  private def padded: List[Message] = first ++ List(PublicationFixtures.message("c2", 2, "\u0001" * (11 * ProblemPassages.maximumFragmentBytes)),
    PublicationFixtures.message("n3-gamma", 3, "quartz gamma finding"))
  /** A revision of the session `previous` (its source and revision) or a new session; the session's id and its source. */
  private def put(a: SessionArchive, values: List[Message], previous: Option[(SourceIdentity, Int)], tags: List[String]): (UUID, SourceIdentity) = {
    val base = PublicationFixtures.request(values, previous.map(_._1), previous.fold(0)(_._2))
    val request = base.copy(metadata = base.metadata.copy(tags = tags))
    (a.ingest(owner, request).sessionId, request.source)
  }
  /** One job worked by the in-process worker: a scripted annotator and an embedder of the deployment's width, as the contracts use. */
  def publishOnce(a: SessionArchive, c: Config, what: String = "the job"): Unit =
    assert(ModelFixtures.worker(a, new PublicationFixtures.Scripted, new PublicationFixtures.Vectors, c, logstage.IzLogger()).once.unsafeRunSync(), s"the worker published nothing: $what")
  val publishedOnce: Work = (c, db) => { val a = archive(c, db); put(a, first, None, List("red")); publishOnce(a, c) }
  private def twice(firstValues: List[Message], next: List[Message], tags: List[String]): Work = (c, db) => {
    val a = archive(c, db)
    val (_, src) = put(a, firstValues, None, List("red")); publishOnce(a, c, "the first revision")
    put(a, next, Some((src, 1)), tags); publishOnce(a, c, "the second revision")
  }
  val publishedTwiceAppend: Work = twice(first, first :+ PublicationFixtures.message("n2-delta", 2, "harbor delta finding"), List("red"))
  val publishedTwiceReplacement: Work = twice(first, List(PublicationFixtures.message("n0-alpha", 0, "a replacement text")), List("red"))
  val publishedTwiceTags: Work = twice(first, first :+ PublicationFixtures.message("n2-delta", 2, "harbor delta finding"), List("blue"))
  val publishedTwiceCarried: Work = twice(padded, padded :+ PublicationFixtures.message("n4-delta", 4, "harbor delta finding"), List("red"))
  private def consent(c: Config, db: Database, on: Boolean): Unit = new PostgresAccountUnits(db).write { unit =>
    unit.accounts.indexing(IndexingService.Chronicle, c.indexingPolicy).setChoice(owner, if (on) IndexingChoice.Enable else IndexingChoice.Disable); ()
  }
  val publishedThenOffThenOn: Work = (c, db) => {
    val a = archive(c, db); put(a, first, None, List("red")); publishOnce(a, c)
    consent(c, db, false); consent(c, db, true)
  }
  val publishedOffRevisedOn: Work = (c, db) => {
    val a = archive(c, db); val (_, src) = put(a, first, None, List("red")); publishOnce(a, c)
    consent(c, db, false)
    put(a, first :+ PublicationFixtures.message("n2-delta", 2, "harbor delta finding"), Some((src, 1)), List("red"))
    consent(c, db, true)
  }

  /** One session by its revisions in turn: `true` a revision whose publication installs its pieces, `false` one whose publication is
    * refused its index by a count limit of zero (the omission). The first revision installs. Each is the worker's claim and the
    * archive's own publication of rows the contracts use. */
  private def lives(steps: List[Boolean]): Work = (c, db) => {
    val installing = new PostgresArchive(db, c)
    val omitting = new PostgresArchive(db, c) { override protected def piecesCountLimit: Int = 0 }
    val opening = PiecesPreparationContract.request(1, None, 0)
    steps.zipWithIndex.foreach { (installs, n) =>
      val by = if (installs) installing else omitting
      by.ingest(PiecesPreparationContract.Owner, if (n == 0) opening else PiecesPreparationContract.request(1, Some(opening.source), n))
      val claim = by.claim(Set(c.profile), ClaimScope.Owner(PiecesPreparationContract.Owner), Worker.Leases.production.lease.toSeconds.toInt)
        .getOrElse(throw new AssertionError(s"no claim for revision ${n + 1}"))
      assert(by.publishProblems(claim, PiecesPreparationContract.rows(claim, 2, List(-0.0, -0.5, 0.875))), s"revision ${n + 1} did not complete")
    }
  }
  val omittedAfterInstall: Work = lives(List(true, false))
  val omittedThenPublishedAgain: Work = lives(List(true, false, true))
  /** A session installed again after as many detaches as the importer's cap of lives carries, and after one more. */
  val installedAtTheCap: Work = lives(true :: List.fill(MongoTransferSearchLives.MaxEpoch.toInt)(List(false, true)).flatten)
  val installedOverTheCap: Work = lives(true :: List.fill(MongoTransferSearchLives.MaxEpoch.toInt + 1)(List(false, true)).flatten)
  /** One publication whose generated tags are more than a thousand and a half, as five of production's generations carry. */
  val manyGeneratedTags: Work = (c, db) => {
    val a = archive(c, db)
    put(a, (0 until 1600).map(p => PublicationFixtures.message(s"n$p-t$p", p, s"finding $p")).toList, None, List("red"))
    publishOnce(a, c)
  }
  val publishedThenPurged: Work = (c, db) => {
    val a = archive(c, db); val (id, _) = put(a, first, None, List("red")); publishOnce(a, c)
    purge(c, db, id); sweep(db)
  }
  val twoPurgedTogether: Work = (c, db) => {
    val a = archive(c, db)
    val (one, _) = put(a, first, None, List("red")); publishOnce(a, c)
    val (two, _) = put(a, first, None, List("blue")); publishOnce(a, c)
    purge(c, db, one, two); sweep(db)
  }
  /** The owner switches the product to another profile (another annotation model, the same embedding space): the old claim is
    * fenced, a later revision is queued and published under the new profile. */
  val profileSwitched: List[HistoryStage] = {
    var held = Option.empty[SourceIdentity]
    List(
      stage((c, db) => { val a = archive(c, db); held = Some(put(a, first, None, List("red"))._2); publishOnce(a, c, "under the first profile") }),
      HistoryStage(c => c.copy(annotation = c.annotation.copy(model = "census-next-annotator")), (c, db) => {
        val auth = new Auth(db, c); val ia = AccountFixtures.session(auth, owner)._2
        val plan = auth.previewOwnerProfileSwitch(ia)
        auth.applyOwnerProfileSwitch(ia, OwnerProfileSwitch.Apply(UUID.randomUUID(), plan.targetProfile, plan.selectionHash), Vector(AccountJson.actor(owner)))
        val a = archive(c, db)
        put(a, first :+ PublicationFixtures.message("n2-delta", 2, "harbor delta finding"), Some((held.getOrElse(throw new AssertionError("no first stage")), 1)), List("red"))
        publishOnce(a, c, "under the new profile")
      }))
  }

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
  /** A publication under an earlier width of the embedding space, kept when the product is started with the current width. */
  val earlierSpaceRetained: List[HistoryStage] = List(
    HistoryStage(earlier, (c, db) => {
      val a = new PostgresArchive(db, c)
      a.ingest(owner, Product.snapshot())
      assert(ModelFixtures.worker(a, annotator, embedder(earlierWidth), c, logstage.IzLogger()).once.unsafeRunSync(), "the worker of the earlier width did not run")
    }),
    stage((_, _) => ()))
  /** The same, and a rebuild to the current profile requested and not yet worked (the space change in progress). */
  val spaceChangeInProgress: List[HistoryStage] = List(earlierSpaceRetained.head,
    stage((c, db) => {
      val x = Rehearsed.pgDoors(db, c)
      val plan = x.reindex.preview(owner)
      x.reindex(owner, UUID.randomUUID(), plan.targetProfile, plan.selectionHash, true); ()
    }))

  /** The embedding space in the form `piece`, in place of the form `text` in which a start registers a fresh space: the space's row
    * as the release before the form wrote it, where nothing has been written yet, then the start that follows builds what that form
    * has (as PostgresToMongoTransferCommandTest does). */
  private def pieceSpace(c: Config, db: Database): Unit = {
    val space = EmbeddingSpaceDescriptor.from(c.embedding)
    db.transaction { cn =>
      TextVectorInvariant.registered(cn).filter(_.space == space.id).foreach { text =>
        Sql.exec(cn, s"DROP TABLE IF EXISTS ${text.pieces}")
        Sql.exec(cn, s"DROP TABLE IF EXISTS ${text.vectors}")
      }
      Sql.exec(cn, "DELETE FROM ch_index_profiles WHERE embedding_space=?", space.id)
      Sql.exec(cn, "DELETE FROM ch_embedding_spaces WHERE id=?", space.id)
      Sql.exec(cn, "INSERT INTO ch_embedding_spaces(id,descriptor) VALUES(?,?::jsonb)", space.id, space.json.noSpaces)
    }
    db.initialize()
  }
  val pieceFormPublished: Work = (c, db) => { pieceSpace(c, db); publishedOnce(c, db) }
  val ownerOffByDefault: Work = (c, db) => { val a = archive(c, db); put(a, first, None, List("red")); put(a, first, None, List("blue")); () }
}

/** Registers one history a test of its own, on a MongoDB database of its own. */
abstract class PreflightCensusSuite extends ServerSuite {
  import CensusRun.{HistoryStage, stage}
  /** An ordinary history that the importer admits. */
  private[mongodb] def admitted(label: String, tweak: Config => Config = c => c)(work: CensusHistories.Work): Unit = admittedIn(label, tweak)(List(stage(work)))
  private[mongodb] def admittedIn(label: String, tweak: Config => Config = c => c)(stages: List[HistoryStage]): Unit =
    database.test(label) { mongo => assertEquals(CensusRun.attempt(mongo, label, tweak, stages).text, "admitted") }
  /** An ordinary history that the importer refuses under a decision or a stated limit that `named` cites: the exact code, kind and
    * phase. */
  private[mongodb] def refusedUnder(label: String, code: Refusal, kind: Kind, phase: String, named: String, tweak: Config => Config = c => c)(stages: List[HistoryStage]): Unit =
    database.test(label) { mongo =>
      val verdict = CensusRun.attempt(mongo, label, tweak, stages)
      assertEquals((verdict.text, verdict.phase), (s"refused code=$code kind=$kind", Some(phase)), named)
    }
}

/** The two histories that the ClickHouse importer refuses at its preflight (an approved sign-up account; every session
  * published twice) and the control, first. */
final class PostgresToMongoPreflightCensusFirstTest extends PreflightCensusSuite {
  // PROVISIONAL (ruling E, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 20.minutes
  import CensusHistories.*

  admitted("H03 an approved sign-up account", accountsOn(approval = true, enrollment = false))(approvedSignUp)
  admitted("H18a a session published twice: an append", indexed)(publishedTwiceAppend)
  admitted("H01 declared users only, the control")(control)
}

/** Accounts and authority: sign-ups, declared users, bearer tokens, groups, the indexing choice, enrollments. */
final class PostgresToMongoPreflightCensusAccountsTest extends PreflightCensusSuite {
  // PROVISIONAL (ruling E, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 20.minutes
  import CensusHistories.*

  admitted("H02 a pending sign-up", accountsOn(approval = true, enrollment = false))(pendingSignUp)
  admitted("H04 a rejected sign-up", accountsOn(approval = true, enrollment = false))(rejectedSignUp)
  admitted("H04b a sign-up without approval", accountsOn(approval = false, enrollment = false))(openSignUp)
  admitted("H05 a declared user disabled in the configuration", declaredDisabled)(control)
  admittedIn("H06 a user who owns a session, removed from the configuration by a restart")(removedOwner)
  admitted("H07 bearer tokens: one minted, one minted and revoked")(mintedAndRevoked)
  admitted("H07c a configured bearer token", configuredToken)(control)
  admitted("H07d a browser session that has expired")(expiredSession)
  admitted("H08a a group with a member and a pending invitation")(groupWithMember)
  admitted("H08b a group whose member was removed")(memberRemoved)
  admitted("H09a the owner's indexing choice switched off and on again", indexedWithAccounts(approval = false, enrollment = false))(indexingOffAndOn)
  admitted("H09b an enrollment, used", accountsOn(approval = false, enrollment = true))(enrollmentUsed)
  admitted("H09c an enrollment that expired unused", accountsOn(approval = false, enrollment = true))(expiredEnrollment)
}

/** Content: sessions, appends, replacements, purges, raw files, uploads. */
final class PostgresToMongoPreflightCensusContentTest extends PreflightCensusSuite {
  // PROVISIONAL (ruling E, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 20.minutes
  import CensusHistories.*

  admitted("H10 one session")(oneSession)
  admitted("H11 an append")(appended)
  admitted("H12 a replacement of the content")(replaced)
  admitted("H13a a purged session, not yet swept")(purgedNotSwept)
  admitted("H13b a purged session, swept")(purgedAndSwept)
  admitted("H13c a session purged and ingested again from the same source")(purgedAndIngestedAgain)
  admitted("H14 a raw file of 3.6 MB over three revisions")(rawLarge)
  admitted("H15a an upload, committed")(uploadCommitted)
  admitted("H15b an upload, aborted")(uploadAborted)
  admitted("H15c an upload in progress: a part uploaded, nothing committed")(uploadInProgress)
  admitted("H15d a committed upload whose session was purged")(uploadCommittedThenPurged)
}

/** Work: queued, claimed, failed, retried, mass retry, rebuilds, a collector, a deferred run. */
final class PostgresToMongoPreflightCensusWorkTest extends PreflightCensusSuite {
  // PROVISIONAL (ruling E, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 20.minutes
  import CensusHistories.*

  admitted("H16a a queued job", indexed)(queuedJob)
  admitted("H16b a job claimed and left in flight", indexed)(claimedInFlight)
  admitted("H16c a failed job", indexed)(failedJob)
  admitted("H16d a failed job, retried", indexed)(retriedJob)
  admitted("H16e a mass retry", indexed)(massRetried)
  admitted("H16f a rebuild requested", indexed)(rebuildRequested)
  admitted("H16g a rebuild completed", indexed)(rebuildCompleted)
  admitted("H16h a collector with checkpoints", indexed)(collectorCheckpoints)
  admitted("H16i a deferred run with an accepted window and a stored partial", indexed)(deferredRun)
}

/** Publication and search: one publication and the histories of a session published again, switched off and on, omitted. */
final class PostgresToMongoPreflightCensusPublicationTest extends PreflightCensusSuite {
  // PROVISIONAL (ruling E, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 20.minutes
  import CensusHistories.*

  admitted("H17 a session published once", indexed)(publishedOnce)
  admitted("H18b a session published twice: a replacement", indexed)(publishedTwiceReplacement)
  admitted("H18c a session published twice: the tags changed", indexed)(publishedTwiceTags)
  admitted("H18d a session published twice: a full first window that the child carries", indexed)(publishedTwiceCarried)
  admitted("H19a published, then the owner's indexing switched off and on", indexed)(publishedThenOffThenOn)
  admitted("H19b published, switched off, a revision ingested, switched on", indexed)(publishedOffRevisedOn)
  admitted("H20a a publication omitted by the count limit", indexed)(omittedAfterInstall)
  admitted("H20b a publication omitted by the count limit, then published again", indexed)(omittedThenPublishedAgain)
}

/** Publication and search: purges, a profile switch, earlier embedding spaces, the form `piece`, a deployment default. */
final class PostgresToMongoPreflightCensusSpacesTest extends PreflightCensusSuite {
  // PROVISIONAL (ruling E, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 20.minutes
  import CensusHistories.*

  admitted("H21a a session published and then purged", indexed)(publishedThenPurged)
  admitted("H21b two published sessions purged together", indexed)(twoPurgedTogether)
  admittedIn("H22 a generation retired by an owner's profile switch", indexed)(profileSwitched)
  admittedIn("H23a an earlier embedding space retained: the width changed, the old publication kept", indexed)(earlierSpaceRetained)
  admittedIn("H23b the same, and a rebuild to the current profile requested", indexed)(spaceChangeInProgress)
  admitted("H24b a publication in a space of the form piece", indexed)(pieceFormPublished)
  admitted("H26 an owner whose indexing is off by the deployment's default", unindexed)(ownerOffByDefault)
}

/** Publication and search: the lives of a session whose publications were omitted and made again, and a publication with very many tags. */
final class PostgresToMongoPreflightCensusLivesTest extends PreflightCensusSuite {
  // PROVISIONAL (ruling E, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 20.minutes
  import CensusHistories.*

  admitted("H20c a publication installed again after four detaches (the cap of lives)", indexed)(installedAtTheCap)
  admitted("H20d a publication installed again after five detaches (over the cap of lives)", indexed)(installedOverTheCap)
  admitted("H27 a publication with 1,600 generated tags", indexed)(manyGeneratedTags)
}
