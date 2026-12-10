package manure.storage

import cats.effect.{ExitCode,IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.{Files,Path}
import java.time.{Clock,Instant}
import manure.*
import manure.storage.postgres.PostgresTransfer
import io.circe.Json
import io.circe.syntax.*
import ponygirls.auth.{AccountSession,AttemptLimiter}
import ponygirls.retrieval.{EmbeddingManifest,EmbeddingSpace,ManifestSource}
import ponygirls.runtime.JdbcDatabase

private[manure] object TransferPostgresFixture:
  def resource: Resource[IO,(Config,String,String)] =
    if !sys.env.contains("PONYGIRLS_OWNED_FIXTURE_ROOT") then BackendFixture.configuration
    else for
      section <- Resource.eval(IO.blocking(descriptor))
      temp <- BackendFixture.temporary
      token <- Resource.eval(IO(SecretCodec.token()))
      other <- Resource.eval(IO(SecretCodec.token()))
      config <- Resource.eval(IO.blocking {
        val _ = BackendFixture.config(temp,section.hcursor.get[String]("jdbcUrl").toOption.get,token,other,21474836480L)
        val path = temp.resolve("config.json")
        val base = CurrentWire.parse(Files.readString(path))
        Files.writeString(path,base.mapObject(_.add("database",section)).noSpaces)
        Config.load(path)
      })
      db <- JdbcDatabase.resource(config.database)
      _ <- Resource.make(db.transaction(c => require(PostgresTransfer.tables(c).isEmpty,"transfer requires an empty owned source"))) { _ =>
        db.transaction { c =>
          val tables = PostgresTransfer.tables(c)
          require(tables.subsetOf(PostgresTransfer.guardedTables),"unexpected table in owned source")
          if tables.nonEmpty then Jdbc.exec(c,s"DROP TABLE ${tables.toVector.sorted.mkString(",")} CASCADE")
          Jdbc.exec(c,"DROP FUNCTION IF EXISTS manure.manure_store_retired() CASCADE; DROP FUNCTION IF EXISTS manure.manure_root_identity_immutable() CASCADE")
        }
      }
    yield (config,token,other)

  private def descriptor: Json =
    def refuse: Nothing = throw new IllegalStateException("transfer tests require the owned PostgreSQL fixture")
    val root = Path.of(sys.env.getOrElse("PONYGIRLS_OWNED_FIXTURE_ROOT",refuse))
    if !root.isAbsolute || root.toRealPath() != root || !root.getFileName.toString.startsWith("ponygirls-owned-pg-") ||
      Files.readString(root.resolve(".owned-test-only")) != "ponygirls-owned-test-v1\n" then refuse
    val policy = CurrentWire.parse(Files.readString(root.resolve("provider.json"))).hcursor
    val port = policy.get[Int]("port").getOrElse(refuse)
    val state = root.resolve("cluster")
    if !policy.get[String]("stateDirectory").contains(state.toString) then refuse
    val pid = Files.readAllLines(state.resolve("data/postmaster.pid"))
    if pid.size() < 4 || pid.get(3) != port.toString || !ProcessHandle.of(pid.get(0).toLong).isPresent then refuse
    val expected = policy.downField("databases").downField("manure")
    val name = expected.get[String]("name").getOrElse(refuse)
    val user = expected.get[String]("user").getOrElse(refuse)
    val password = expected.get[String]("passwordFile").getOrElse(refuse)
    val section = CurrentWire.parse(sys.env.getOrElse("PONYGIRLS_TEST_DATABASE_MANURE",refuse))
    val c = section.hcursor
    if !c.get[String]("jdbcUrl").contains(s"jdbc:postgresql://127.0.0.1:$port/$name") || !c.get[String]("user").contains(user) ||
      !c.get[String]("passwordFile").contains(password) || !Path.of(password).toRealPath().startsWith(root) then refuse
    section

private[manure] abstract class StoreTransferContract extends munit.FunSuite:
  private case object Interrupted extends RuntimeException("interrupted at checkpoint")
  private val targetId = "1" * 64
  private val path = "payload.txt"
  private val bytes = Exact.utf8("unchanged filesystem payload")
  private val sha = SecretCodec.sha256(bytes)
  private val one = SecretCodec.sha256("one-time-fixture")
  private val reusable = SecretCodec.sha256("reusable-fixture")
  private val adopted = EmbeddingManifest(EmbeddingSpace("transfer","1",4,false,"query:","doc:","cosine"),None)

  protected final case class Target(settings: StoreConfig,section: (String,Json),
    open: (Config,RootLease) => Resource[IO,StoreImport], bump: IO[Unit])
  protected def target: Resource[IO,Target]

  private def code(result: Either[Throwable,?]): String = result match
    case Left(error) =>
      val (cause,_) = Main.failureLine(error)
      cause match
        case f: TransferFailure => f.code
        case other => throw other
    case Right(_) => fail("expected a transfer refusal")

  private def run(source: Config,target: Target,at: TransferStep => IO[Unit],provider: Option[RootAuthorityProvider] = None): IO[Unit] =
    RootDirectories.resource(source,true).use { files =>
      val from = JdbcDatabase.resource(source.database).map(db => new PostgresTransfer(db,source))
      (from,target.open(source.copy(store=target.settings),files.lease)).tupled.use { (pg,to) =>
        new StoreMigration(pg,to,files,targetId,StoreCommands.verifyRoot(source,files,provider),at).run
      }
    }

  private def started(config: Config): IO[Either[Throwable,Unit]] = Main.resources(config).use(_ => IO.unit).attempt
  private def owner(config: Config): IO[Option[String]] = RootDirectories.resource(config,true).use(files => IO.blocking(TransferRoot.read(files.payload)))

  private final case class Seed(ready: String,upload: String,identity: Identity,password: String,session: AccountSession)
  private def seed(config: Config,token: String): IO[Seed] = Main.resources(config).use { service =>
    val request = InitUpload("transfer",ArtifactKind.File,Visibility.External,
      Vector(ManifestEntry(path,false,bytes.length,sha)),None,Vector("transfer"),Some("example.test"),Some("repo"))
    for
      identity <- service.accounts.bearer(token).map(_.getOrElse(fail("fixture bearer was refused")))
      external <- service.artifacts.init(identity,request)
      id = external.artifact.id
      _ <- service.artifacts.putChunk(identity,id,path,0,bytes,sha)
      _ <- service.artifacts.finish(identity,id)
      uploading <- service.artifacts.init(identity,request.copy(visibility=Visibility.Public,expiresInSeconds=Some(3600)))
      _ <- service.artifacts.putChunk(identity,uploading.artifact.id,path,0,bytes,sha)
      _ <- service.artifacts.setEditable(identity,id,true)
      _ <- service.artifacts.putValues(identity,id,ValueChange(Vector(ValueEntry("key","true")),Vector.empty))
      login <- new AttemptLimiter(10,10,Clock.systemUTC()).signIn("127.0.0.1")(
        service.accounts.login(_,"owner","fixture-password",None))(_ => true)
      (_,session) = login.toOption.getOrElse(fail("fixture sign in was not admitted"))
      _ <- service.metadata.transaction { tx =>
        val now = SystemDomainClock.now
        tx.putOneTime(OneTimeGrant(one,id,"transfer",now + 3600,false,None,None,None))
        tx.putContent(ContentGrant(reusable,id,now + 3600,now,None,None,None,None))
      }
      _ <- service.postgresDiagnostics.get.database.transaction(c =>
        PostgresSearch.ledger.on(c).adopt(adopted,ManifestSource.Declared,Instant.parse("2026-01-02T03:04:05Z")))
    yield Seed(id,uploading.artifact.id,identity,external.externalPassword.get,session)
  }

  test("every step resumes; the verified head completes once, and the same files, credentials and metadata still work") {
    (TransferPostgresFixture.resource,target).tupled.use { case ((config,token,_),to) =>
      val targetConfig = config.copy(store=to.settings)
      for
        seeded <- seed(config,token)
        _ <- Vector(TransferStep.Validated,TransferStep.Began,TransferStep.Retired,TransferStep.Piece,TransferStep.Verified,TransferStep.TransferredRoot,TransferStep.Completed).traverse_ { step =>
          run(config,to,found => if found == step then IO.raiseError(Interrupted) else IO.unit).attempt.flatMap { result =>
            IO(assert(result.left.toOption.contains(Interrupted))) *>
              owner(config).map(selected => assertEquals(selected.nonEmpty,step.ordinal >= TransferStep.TransferredRoot.ordinal)) *>
              IO.whenA(step.ordinal >= TransferStep.Began.ordinal && step != TransferStep.Completed)(started(targetConfig).map(r => assertEquals(code(r),"store-importing")))
          }
        }
        retired <- started(config)
        _ <- IO(assertEquals(code(retired),"store-retired"))
        _ <- run(config,to,_ => IO(fail("a completed migration must have no further step")))
        _ <- RootDirectories.resource(config,true).use { files =>
          val from = JdbcDatabase.resource(config.database).map(db => new PostgresTransfer(db,config))
          (from,to.open(targetConfig,files.lease)).tupled.use { (pg,imported) =>
            for
              source <- pg.exporting(view => TransferDigest.read(view,_ => ()))
              stored <- imported.exporting(view => TransferDigest.read(view,_ => ()))
              _ <- IO { assertEquals(stored,source); assert(source.forall(_.count > 0)) }
            yield ()
          }
        }
        _ <- Main.resources(targetConfig).use { service => for
          found <- service.search.query(seeded.identity,api.SearchQuery("transfer",api.SearchMode.Lexical,
            api.SearchFilter(None,None,None,Nil,None,None),10,None),targetConfig.apiOrigin)
          _ <- IO(assertEquals(found.hits.map(_.artifact.artifactId),List(seeded.ready)))
          fromCookie <- service.accounts.session(seeded.session.secret)
          _ <- IO(assert(fromCookie.exists(_.userId == seeded.session.credential.userId)))
          pw <- service.artifacts.externalPassword(seeded.identity,seeded.ready)
          _ <- IO(assert(pw.contains(seeded.password)))
          _ <- service.artifacts.openContent(seeded.ready,path,None,pw,None).use { (_,file) =>
            IO.blocking(assert(file.read(0,bytes.length).sameElements(bytes)))
          }
          progress <- service.artifacts.status(seeded.identity,seeded.upload)
          _ <- IO(assertEquals(progress.files.head.receivedBytes,bytes.length.toLong))
          _ <- service.artifacts.putChunk(seeded.identity,seeded.upload,path,0,bytes,sha)
          ready <- service.artifacts.finish(seeded.identity,seeded.upload)
          _ <- IO(assertEquals(ready.state,UploadState.Ready))
          _ <- service.metadata.read { tx =>
            assert(tx.oneTime(one).exists(_.artifactId == seeded.ready))
            assert(tx.content(reusable).exists(_.artifactId == seeded.ready))
            assertEquals(tx.values(seeded.ready),Vector(ValueEntry("key","true")))
            assertEquals(tx.edits(seeded.ready,None,1).map(_.revision),Vector(1L))
          }
        yield () }
      yield ()
    }.unsafeToFuture()
  }

  test("a write after verification cannot make an importing target servable") {
    (TransferPostgresFixture.resource,target).tupled.use { case ((config,_,_),to) =>
      for
        _ <- Main.resources(config).use(_ => IO.unit)
        attempted <- run(config,to,step => IO.whenA(step == TransferStep.Verified)(to.bump)).attempt
        _ <- IO(assertEquals(code(attempted),"transfer-changed"))
        pending <- started(config.copy(store=to.settings))
        _ <- IO(assertEquals(code(pending),"store-importing"))
        _ <- owner(config).map(value => assert(value.nonEmpty))
        _ <- run(config,to,_ => IO.unit)
        _ <- Main.resources(config.copy(store=to.settings)).use(_ => IO.unit)
      yield ()
    }.unsafeToFuture()
  }

  test("a retired source cannot authorize an empty replacement target") {
    (TransferPostgresFixture.resource,target,target).tupled.use { case ((config,_,_),reserved,replacement) =>
      for
        _ <- Main.resources(config).use(_ => IO.unit)
        stopped <- run(config,reserved,step => IO.whenA(step == TransferStep.Retired)(IO.raiseError(Interrupted))).attempt
        _ <- IO(assert(stopped.left.toOption.contains(Interrupted)))
        // Both adapters are offered with the same configured target name. Only the reserved one has its marker.
        refused <- run(config,replacement,_ => IO(fail("replacement reached a mutation checkpoint"))).attempt
        _ <- IO(assertEquals(code(refused),"target-occupied"))
        state <- replacement.open(config.copy(store=replacement.settings),RootLease.processLocal()).use(_.state)
        _ <- IO(assertEquals(state,ImportState.Empty))
        _ <- run(config,reserved,_ => IO.unit)
      yield ()
    }.unsafeToFuture()
  }

  test("the target holds the same portable binding and applied root-identity receipt") {
    (TransferPostgresFixture.resource,target).tupled.use { case ((config,_,_),to) =>
      val provider = new RootAuthorityProvider:
        def resource(path: Path): Resource[IO,RootVolumeAuthority] = Resource.pure(new RootVolumeAuthority:
          def observe(root: ConfinedDirectory): RootVolumeWitness =
            root.physicalIdentity
            RootVolumeWitness(RootVolume("storage.example.test","transfer-fixture"),
              RootAuthorityFixture.PodUid,RootAuthorityFixture.PvcUid,RootAuthorityFixture.PvUid,path))
      val pg = PostgresRootMigration.resource(config)
      for
        _ <- Main.resources(config).use(_ => IO.unit)
        plan <- RootIdentityMigration.prepare(config,pg,provider,"transfer fixture")
        _ <- RootIdentityMigration.applyPlan(config,pg,provider,plan,plan.sha256,RootMigrationCheckpoints.quiet)
        _ <- run(config,to,_ => IO.unit,Some(provider))
        _ <- Main.resourcesWithAuthority(config.copy(store=to.settings),provider).use(_.binding.observe().map { state =>
          assertEquals(state.binding,Some(plan.portable))
          assert(state.migration.exists(receipt => receipt.plan == plan && receipt.status == StoredRootMigration.Applied))
          assert(state.transferOwner.nonEmpty)
        })
      yield ()
    }.unsafeToFuture()
  }

  test("oversized uploads and store-backed payloads are refused before PostgreSQL retirement") {
    (TransferPostgresFixture.resource,target).tupled.use { case ((config,token,_),to) =>
      val capacity = to.settings match
        case _: StoreConfig.ClickHouse => UnitBound.Engine.receiptsPerArtifact
        case _: StoreConfig.Mongo => manure.storage.mongodb.MongoStorage.uploadReceiptCapacity
        case _ => fail("not a transfer target")
      for
        upload <- Main.resources(config).use { service => for
          identity <- service.accounts.bearer(token).map(_.get)
          result <- service.artifacts.init(identity,InitUpload("bounded",ArtifactKind.File,Visibility.Internal,
            Vector(ManifestEntry(path,false,bytes.length,sha)),None,Vector.empty,None,None))
        yield result.artifact.id }
        _ <- JdbcDatabase.resource(config.database).use(_.transaction(c => Jdbc.exec(c,
          """INSERT INTO manure.receipts(artifact_id,path,"offset",length,sha256)
             SELECT ?,?,n,1,? FROM generate_series(0::bigint,?) n""",Exact.utf8(upload),Exact.utf8(path),Exact.utf8(sha),capacity)))
        oversize <- run(config,to,_ => IO(fail("oversized upload reached a mutation checkpoint"))).attempt
        _ <- IO(assertEquals(code(oversize),"transfer-artifact-too-large"))
        _ <- JdbcDatabase.resource(config.database).use(_.transaction(PostgresTransfer.requireActive))
        state <- to.open(config.copy(store=to.settings),RootLease.processLocal()).use(_.state)
        _ <- IO(assertEquals(state,ImportState.Empty))
        cmd <- MainHttpFixture.configure(config,token)(_.mapObject { fields =>
          fields.remove("data_dir").remove("native_mode").remove("posix_library").add("files","store".asJson)
        })
        refused <- Main.run(List("migrate-store",cmd.path.toString))
        _ <- IO(assertEquals(refused,ExitCode.Error))
      yield ()
    }.unsafeToFuture()
  }

  test("Main selects the configured target and reports success after completing") {
    (TransferPostgresFixture.resource,target).tupled.use { case ((config,token,_),to) =>
      for
        _ <- Main.resources(config).use(_ => IO.unit)
        settings <- MainHttpFixture.configure(config,token)(_.mapObject { json =>
          val database = json("database").get.mapObject(_.add("user",config.database.user.asJson)
            .add("passwordFile",config.database.passwordFile.toString.asJson))
          json.add("database",database).add("storage",to.section._1.asJson).add(to.section._1,to.section._2)
        })
        first <- Main.run(List("migrate-store",settings.path.toString))
        second <- Main.run(List("migrate-store",settings.path.toString))
        _ <- IO(assertEquals((first,second),(ExitCode.Success,ExitCode.Success)))
        _ <- Main.resources(Config.load(settings.path)).use(_ => IO.unit)
      yield ()
    }.unsafeToFuture()
  }
