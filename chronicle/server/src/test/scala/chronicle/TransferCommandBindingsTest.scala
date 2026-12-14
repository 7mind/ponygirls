package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, *}
import chronicle.storage.transfer.Manifest.*
import io.circe.{Json, JsonObject}
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import scala.util.Using

private[chronicle] object TransferCommandTestInputs {
  def archive(): UUID = UUID.randomUUID()
  def invocation(file: String, mode: String, freeze: FreezeId): List[String] = List("migrate-store", file, mode, freeze.value.toString)
  def mongo: Json = Json.obj("url" -> Json.fromString("mongodb://127.0.0.1:1/?replicaSet=fixture"), "database" -> Json.fromString("fixture"))
  def clickhouse: Json = Json.obj("url" -> Json.fromString("http://127.0.0.1:1"), "database" -> Json.fromString("fixture"), "user" -> Json.fromString("default"))
  def path: Path = Iterator.iterate(Path.of("").toAbsolutePath)(_.getParent).takeWhile(_ != null)
    .find(p => Files.isRegularFile(p.resolve("build.sbt"))).get.resolve(".local")
  def scratch[A](use: Path => A): A = {
    val root = Files.createTempDirectory(Files.createDirectories(path), "command-test-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    try use(root) finally Files.delete(root)
  }
  def put(value: Json, name: String, element: Json): Json = value.mapObject(_.add(name, element))
  def without(value: Json, name: String): Json = value.mapObject(_.remove(name))

  def settings(c: Config, archive: UUID, scratch: Path): Json = {
    def texts(values: (String, String)*): JsonObject = JsonObject.fromIterable(values.map((k, v) => k -> Json.fromString(v)))
    def nums(values: (String, Long)*): List[(String, Json)] = values.toList.map((k, v) => k -> Json.fromLong(v))
    def transport(endpoint: String, credential: String, timeout: Int, bytes: Int): JsonObject =
      JsonObject.fromIterable(texts("endpoint" -> endpoint, "credentialFile" -> credential).toIterable ++
        nums("timeoutSeconds" -> timeout.toLong, "maxResponseBytes" -> bytes.toLong))
    val a = c.annotation
    val e = c.embedding
    val d = c.databaseLimits
    val annotation = transport(a.endpoint, a.credentialFile, a.timeoutSeconds, a.maxResponseBytes)
      .add("model", Json.fromString(a.model)).add("revision", Json.fromString(a.revision))
      .add("requestPolicy", Json.obj("identity" -> Json.fromString(a.requestPolicy.identity),
        "responseTokens" -> Json.fromInt(a.requestPolicy.responseTokens), "body" -> a.requestPolicy.body))
    val embedding = JsonObject.fromIterable(transport(e.endpoint, e.credentialFile, e.timeoutSeconds, e.maxResponseBytes).toIterable ++
      texts("model" -> e.model, "revision" -> e.revision, "queryPrefix" -> e.queryPrefix, "documentPrefix" -> e.documentPrefix).toIterable)
      .add("dimensions", Json.fromInt(e.dimensions)).add("sendDimensions", Json.fromBoolean(e.sendDimensions))
    val users = c.users.map(u => Json.fromJsonObject(texts("id" -> u.id, "login" -> u.login, "passwordHashFile" -> u.passwordHashFile)
      .add("enabled", Json.fromBoolean(u.enabled)).add("admin", Json.fromBoolean(u.admin))))
    Json.fromFields(texts("listenHost" -> c.listenHost, "allowedOrigin" -> c.allowedOrigin, "jdbcUrl" -> c.jdbcUrl,
      "databaseUser" -> c.databaseUser, "databasePasswordFile" -> c.databasePasswordFile).toIterable ++
      nums("listenPort" -> c.listenPort.toLong, "maxBodyBytes" -> c.maxBodyBytes.toLong, "maxFiles" -> c.maxFiles.toLong,
        "maxFileBytes" -> c.maxFileBytes, "maxMessages" -> c.maxMessages.toLong, "sessionTtlSeconds" -> c.sessionTtlSeconds.toLong) ++
      List("secureCookies" -> Json.fromBoolean(c.secureCookies), "users" -> Json.arr(users*),
        "annotation" -> Json.fromJsonObject(annotation), "embedding" -> Json.fromJsonObject(embedding),
        "indexing" -> Json.obj("defaultEnabled" -> Json.fromBoolean(c.indexingPolicy.defaultEnabled)),
        "databaseLimits" -> Json.fromFields(nums("maxConnections" -> d.maxConnections.toLong, "maxQueued" -> d.maxQueued.toLong,
          "queueTimeoutMs" -> d.queueTimeout.toMillis, "connectTimeoutMs" -> d.connectTimeout.toMillis,
          "statementTimeoutMs" -> d.statementTimeout.toMillis, "lockTimeoutMs" -> d.lockTimeout.toMillis,
          "idleTransactionTimeoutMs" -> d.idleTransactionTimeout.toMillis, "socketTimeoutMs" -> d.socketTimeout.toMillis)),
        "transfer" -> Json.fromJsonObject(texts("sourceArchive" -> archive.toString, "scratchDirectory" -> scratch.toString)), "mongodb" -> mongo))
  }
}

final class TransferCommandBindingsTest extends munit.FunSuite {
  import TransferCommandTestInputs.*
  import TransferCommandBindings.*
  import TransferCommandConfig.{Invalid, Spec, Target}
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def spec(json: Json, freeze: FreezeId, mode: String): Spec =
    TransferCommandConfig.parse(TransferCommandConfig.arguments(invocation("config.json", mode, freeze)), json)
  private def refusal(expected: Refusal)(io: IO[?]): Unit = assertEquals(intercept[TransferFailure](run(io)).code, expected)
  private def read(inputs: Spec): IO[Source] = source(inputs).use(IO.pure)

  test("reject ambiguous placement and duplicate command input before acquisition") {
    val id = FreezeId(archive())
    val absent = path.resolve(s"absent-${archive()}")
    val base = settings(PgFixtures.config(), archive(), absent)
    val two = put(base, "clickhouse", clickhouse)
    List(put(base, "storage", Json.fromString("memory")), put(base, "files", Json.fromString("external")), two,
      without(base, "mongodb"), put(without(base, "mongodb"), "storage", Json.fromString("mongodb"))).foreach { bad =>
      intercept[Invalid](spec(bad, id, "run"))
    }
    val explicit = spec(put(two, "storage", Json.fromString("clickhouse")), id, "run")
    assert(explicit.target.isInstanceOf[Target.ClickHouse])
    val args = invocation(absent.toString, "resume", id)
    assertEquals(intercept[Invalid](run(TransferCommandConfig.load(args :+ id.value.toString))).member, "arguments")
    assertEquals(intercept[Invalid](run(TransferCommandConfig.load(args :+ "cancel"))).member, "arguments")
    assertEquals(intercept[Invalid](run(TransferCommandConfig.load(args.updated(3, "1-1-1-1-1")))).member, "freeze-id")
    assert(!Files.exists(absent))
    scratch { dir =>
      val file = dir.resolve("config.json")
      Files.writeString(file, two.noSpaces.dropRight(1) + ",\"storage\":\"mongodb\",\"storage\":\"clickhouse\"}")
      try intercept[Invalid](run(TransferCommandConfig.load(invocation(file.toString, "run", id))))
      finally Files.delete(file)
    }
  }

  test("MongoDB readiness reobserves an unavailable primary, not a permanent refusal") {
    import chronicle.storage.mongodb.MongoCommandEndpoint
    import ponygirls.mongodb.{MongoFailure, MongoLimits}
    import scala.concurrent.duration.*
    val waited = scala.collection.mutable.ListBuffer.empty[MongoFailure.Kind]
    val ready = run(MongoCommandEndpoint.awaitInventory(3.seconds, MongoLimits.production)(_ => IO {
      if (waited.isEmpty) {
        waited += MongoFailure.Kind.Unavailable
        throw MongoFailure(MongoFailure.Kind.Unavailable)
      }
      "primary"
    }))
    assertEquals(ready, "primary")
    var attempts = 0
    val fault = run(MongoCommandEndpoint.awaitInventory(3.seconds, MongoLimits.production)(_ => IO {
      attempts += 1
      throw MongoFailure(MongoFailure.Kind.Fault)
    }).attempt)
    assert(fault.swap.exists { case e: MongoFailure => e.kind == MongoFailure.Kind.Fault; case _ => false })
    assertEquals(attempts, 1)
  }

  test("reject misspelled indexing policy before acquisition but accept provider extensions") {
    val id = FreezeId(archive())
    val raw = settings(PgFixtures.config(), archive(), path.resolve("absent"))
    val annotation = raw.hcursor.downField("annotation").focus.get
    val policy = annotation.hcursor.downField("requestPolicy").focus.get
    val body = Json.obj("provider_specific" -> Json.obj("custom" -> Json.True))
    val flexible = put(raw, "annotation", put(annotation, "requestPolicy", put(policy, "body", body)))
    spec(flexible, id, "run")
    intercept[Invalid](spec(put(flexible, "indexing", Json.obj("defaultEnabld" -> Json.False)), id, "run"))
  }

  test("a FIFO cannot deliver a transfer configuration") {
    scratch { dir =>
      val fifo = dir.resolve("config.pipe")
      val input = dir.resolve("input.json")
      val id = FreezeId(archive())
      Files.writeString(input, settings(PgFixtures.config(), archive(), dir).noSpaces)
      try {
        assertEquals(new ProcessBuilder("mkfifo", fifo.toString).start().waitFor(), 0)
        // If the reader opens the FIFO it receives valid JSON rather than a parse failure.
        // Redirect in the child, rather than blocking ProcessBuilder's caller while opening the pipe.
        val child = new ProcessBuilder("bash", "-c", "exec cat -- \"$1\" > \"$2\"", "fifo-writer", input.toString, fifo.toString).start()
        try assertEquals(intercept[Invalid](run(TransferCommandConfig.load(invocation(fifo.toString, "run", id)))).member, "CONFIG.json")
        finally { child.destroyForcibly(); child.waitFor() }
      } finally { Files.deleteIfExists(fifo); Files.delete(input) }
    }
  }

  test("reject scratch mode bits invisible to the POSIX permissions view") {
    scratch { dir =>
      // The sticky bit: like set-group-id it is invisible to the POSIX permissions view, and a build sandbox allows it
      // (the Nix sandbox refuses a chmod that sets set-user-id or set-group-id).
      Files.setAttribute(dir, "unix:mode", Integer.parseInt("1700", 8))
      intercept[Invalid](checkedScratchWithin(dir, dir))
    }
  }

  test("refuse a validated scratch leaf that no longer grants write access") {
    scratch { dir =>
      checkedScratchWithin(dir, dir)
      val original = Files.getPosixFilePermissions(dir)
      try {
        Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("r-x------"))
        assert(!Files.isWritable(dir))
        // Model write access being revoked after the descriptor walk has checked the mode.
        intercept[Invalid](checkScratchLeafAccess(dir))
      } finally Files.setPosixFilePermissions(dir, original)
    }
  }

  test("reject a scratch directory with a replaceable name") {
    scratch { dir =>
      val parent = Files.createDirectory(dir.resolve("shared"))
      val leaf = Files.createDirectory(parent.resolve("scratch"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
      try {
        Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("rwxrwxrwx"))
        intercept[Invalid](checkedScratchWithin(dir, leaf))
        intercept[Invalid](checkedScratch(leaf))
      } finally { Files.delete(leaf); Files.delete(parent) }
    }
  }

  test("a scratch path is checked without creating it or following a symlink") {
    scratch { dir =>
      val link = dir.resolve("alias")
      Files.createSymbolicLink(link, dir)
      try {
        assertEquals(checkedScratchWithin(dir, dir), dir)
        intercept[Invalid](checkedScratchWithin(dir, link))
        val missing = dir.resolve("missing")
        intercept[Invalid](checkedScratchWithin(dir, missing))
        assert(!Files.exists(missing))
        assert(Files.isSymbolicLink(link))
      } finally Files.delete(link)
    }
  }

  test("reopening a frozen store rechecks policy, adoption, and declaration without a serving write") {
    PostgresTransferFenceFixture.owned { f => scratch { dir =>
      f.db.initialize()
      val standing = run(new PostgresTransferFence(f.db, PostgresTransferFenceFixture.stored).standing)
      val SourceStanding.Active(archiveId) = standing: @unchecked
      val id = FreezeId(archive())
      val raw = settings(f.config, archiveId, dir)
      val request = FreezeRequest(id, TargetId(archive(), "fixture", Backend.MongoDB), Placement.Store)
      def footprint = f.db.transaction(c => (EmbeddingLedger.saved(c), Sql.one(c,
        "SELECT (SELECT count(*) FROM ch_jobs), (SELECT count(*) FROM ch_users), (SELECT count(*) FROM ch_index_profiles)")
        (r => (r.getLong(1), r.getLong(2), r.getLong(3)))))
      val initial = footprint
      run(source(spec(raw, id, "run")).use { before => for {
        frozen <- new PostgresTransferFence(f.db, before.authority.bindings).freeze(request)
        _ <- before.recheckFrozen(frozen, request)
        reopened <- read(spec(Json.fromFields(raw.asObject.get.toIterable.toList.reverse), id, "resume"))
        _ <- IO(assert(reopened.observed == SourceStanding.Frozen(frozen)))
        _ <- IO {
          val disabled = put(raw, "indexing", Json.obj("defaultEnabled" -> Json.False))
          refusal(Refusal.Deployment)(read(spec(disabled, id, "resume")))
          val users = raw.hcursor.downField("users").focus.get.asArray.get
          val promoted = put(users.head, "admin", Json.True) +: users.tail
          val roleChanged = put(raw, "users", Json.arr(promoted*))
          refusal(Refusal.Deployment)(read(spec(roleChanged, id, "resume")))
          val keyFile = Files.createFile(dir.resolve("totp-key"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
          try {
            Files.writeString(keyFile, ponygirls.auth.Secrets.generate())
            val withKey = put(roleChanged, "accounts", Json.obj("enabled" -> Json.True, "keyFile" -> Json.fromString(keyFile.toString)))
            refusal(Refusal.AccountKey)(read(spec(withKey, id, "resume")))
          } finally Files.delete(keyFile)
          val embedding = raw.hcursor.downField("embedding").focus.get
          refusal(Refusal.Deployment)(read(spec(put(raw, "embedding", put(embedding, "revision", Json.fromString("other"))), id, "resume")))
          refusal(Refusal.SourceChanged)(read(spec(raw, FreezeId(archive()), "resume")))
          assertEquals(footprint, initial)
          Using.resource(Files.list(dir))(entries => assertEquals(entries.count(), 0L))
        }
      } yield () })
    } }
  }

  test("frozen recheck refuses an adoption that changed after the offline observation") {
    PostgresTransferFenceFixture.owned { f => scratch { dir =>
      f.db.initialize()
      val SourceStanding.Active(archiveId) = run(new PostgresTransferFence(f.db, PostgresTransferFenceFixture.stored).standing): @unchecked
      val id = FreezeId(archive())
      val request = FreezeRequest(id, TargetId(archive(), "fixture", Backend.MongoDB), Placement.Store)
      val parsed = spec(settings(f.config, archiveId, dir), id, "run")
      run(source(parsed).use { opened =>
        val ledger = new ponygirls.retrieval.postgres.PostgresManifestLedger(EmbeddingLedger.table, EmbeddingLedger.namespace)
        val other = ponygirls.retrieval.EmbeddingManifest(EmbeddingSpaceDescriptor.from(f.config.embedding.copy(revision = "after-open")), None)
        for {
          changed <- IO.blocking(f.db.transaction(c => ledger.on(c).adopt(other,
            ponygirls.retrieval.ManifestSource.Declared, java.time.Instant.now())))
          frozen <- new PostgresTransferFence(f.db, opened.authority.bindings).freeze(request)
          result <- opened.recheckFrozen(frozen, request).attempt
          _ <- IO {
            assert(result.swap.exists { case e: TransferFailure => e.code == Refusal.Deployment; case _ => false })
            assert(f.db.transaction(EmbeddingLedger.saved).contains(changed))
          }
        } yield ()
      })
    } }
  }

  test("an Active source will not lend another archive its cancellation or reuse a closed freeze id") {
    PostgresTransferFenceFixture.owned { f => scratch { dir =>
      f.db.initialize()
      val SourceStanding.Active(archiveId) = run(new PostgresTransferFence(f.db, PostgresTransferFenceFixture.stored).standing): @unchecked
      val id = FreezeId(archive())
      val raw = settings(f.config, archiveId, dir)
      val first = spec(raw, id, "run")
      val req = FreezeRequest(id, TargetId(archive(), "fixture", Backend.MongoDB), Placement.Store)
      run(source(first).use { opened =>
        val fence = new PostgresTransferFence(f.db, opened.authority.bindings)
        for {
          _ <- fence.freeze(req)
          c <- fence.beginCancel(id)
          d = Disabled(id, req.successor, archive())
          _ <- fence.thaw(c, d, None)
        } yield ()
      })
      val used = run(read(first).attempt)
      val unrelated = run(read(spec(raw, FreezeId(archive()), "cancel")).attempt)
      assert(used.swap.exists { case e: TransferFailure => e.code == Refusal.SourceChanged; case _ => false })
      assert(unrelated.swap.exists { case e: TransferFailure => e.code == Refusal.WrongReservation; case _ => false })
      // A closed row alone certifies nothing: the evidence it holds is bound to this archive, this request and the
      // configured target before any native store is opened, and D alone compares it with the target's negative.
      val replay = run(read(spec(raw, id, "cancel")))
      assertEquals(replay.observed, SourceStanding.Active(archiveId): SourceStanding)
      assertEquals(replay.closed.map(_.request), Some(req))
      val replaced = put(raw, "mongodb", put(mongo, "database", Json.fromString("replacement")))
      refusal(Refusal.TargetChanged)(read(spec(replaced, id, "cancel")))
    } }
  }

  test("offline source reader does not lend a view for another freeze request") {
    PostgresTransferFenceFixture.owned { f => scratch { dir =>
      f.db.initialize()
      val SourceStanding.Active(archiveId) = run(new PostgresTransferFence(f.db, PostgresTransferFenceFixture.stored).standing): @unchecked
      val first = FreezeRequest(FreezeId(archive()), TargetId(archive(), "fixture", Backend.MongoDB), Placement.Store)
      val second = first.copy(id = FreezeId(archive()), successor = TargetId(archive(), "fixture", Backend.MongoDB))
      run(source(spec(settings(f.config, archiveId, dir), first.id, "run")).use { opened =>
        val reader = opened.reader(dir, Bounds.Production, first)
        val fence = new PostgresTransferFence(f.db, opened.authority.bindings)
        for {
          _ <- fence.freeze(first)
          c <- fence.beginCancel(first.id)
          _ <- fence.thaw(c, Disabled(first.id, first.successor, archive()), None)
          _ <- fence.freeze(second)
          result <- reader.exporting(Bounds.Production)(v => IO.pure(v.witness)).attempt
          _ <- IO(assert(result.swap.exists { case e: TransferFailure => e.code == Refusal.WrongReservation; case _ => false }))
        } yield ()
      })
    } }
  }

  test("a fresh binding refuses a changed order of managed token scopes") {
    PostgresTransferFenceFixture.owned { f => scratch { dir =>
      val secret = Files.createFile(dir.resolve("managed"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
      try {
        Files.writeString(secret, ponygirls.auth.Secrets.generate())
        val tokenId = archive()
        val owner = f.config.users.head.id
        val token = StaticTokenConfig(tokenId, owner, "managed", List(chronicle.api.Scope.Read, chronicle.api.Scope.Raw), secret.toString)
        val cfg = f.config.copy(staticTokens = List(token))
        Using.resource(new Database(cfg, IndexProfileCatalog.current(cfg)))(_.initialize())
        val SourceStanding.Active(archiveId) = run(new PostgresTransferFence(f.db, PostgresTransferFenceFixture.stored).standing): @unchecked
        val raw = settings(cfg, archiveId, dir)
        def withScopes(scopes: List[chronicle.api.Scope]): Json = put(raw, "staticTokens", Json.arr(Json.obj(
          "id" -> Json.fromString(tokenId.toString), "name" -> Json.fromString(token.name), "userId" -> Json.fromString(owner),
          "tokenFile" -> Json.fromString(secret.toString), "scopes" -> Json.arr(scopes.map(s => Json.fromString(s.toString))*))))
        val id = FreezeId(archive())
        run(read(spec(withScopes(token.scopes), id, "run")))
        refusal(Refusal.Deployment)(read(spec(withScopes(token.scopes.reverse), id, "run")))
      } finally Files.delete(secret)
    } }
  }

  test("refuse an uninstalled or different PostgreSQL archive without laying it out") {
    PostgresTransferFenceFixture.owned { f => scratch { dir =>
      val id = FreezeId(archive())
      val raw = settings(f.config, archive(), dir)
      refusal(Refusal.SourceLayout)(read(spec(raw, id, "run")))
      val uninstalled = f.db.transaction(c => Sql.one(c,
        "SELECT pg_catalog.to_regclass('ch_transfer_control') IS NULL AND pg_catalog.to_regclass('ch_users') IS NULL")(_.getBoolean(1)))
      assert(uninstalled.contains(true))
      f.db.initialize()
      refusal(Refusal.SourceChanged)(read(spec(raw, id, "run")))
    } }
  }
}
