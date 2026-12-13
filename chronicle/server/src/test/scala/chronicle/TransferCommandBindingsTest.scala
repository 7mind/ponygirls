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
    val root = Files.createTempDirectory(path, "command-test-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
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

  test("a scratch path is checked without creating it or following a symlink") {
    scratch { dir =>
      val link = dir.resolve("alias")
      Files.createSymbolicLink(link, dir)
      try {
        assertEquals(checkedScratch(dir), dir)
        intercept[Invalid](checkedScratch(link))
        val missing = dir.resolve("missing")
        intercept[Invalid](checkedScratch(missing))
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
