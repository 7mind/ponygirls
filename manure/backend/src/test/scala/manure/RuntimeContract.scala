package manure

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.Files
import manure.storage.{ConfinedDirectory,PosixNative}
import ponygirls.runtime.{JdbcDatabase,RuntimeFailure,StartFailure}
import munit.FunSuite

/** A deployment across starts, on either store and a real physical root: `Main.resources` on PostgreSQL (the
  * production distage graph and its lifecycle), the same root claims and `Main.startup` over one `MemoryStore` in
  * memory. What history or an administrator did to the store is arranged by the fixture.
  */
abstract class RuntimeContract(leg: StoreLeg) extends FunSuite:
  protected def run(body: Deployment => IO[Unit]): Unit = leg.deployment.use(body).unsafeRunSync()
  private def refused(deployment: Deployment,config: Config): IO[Option[String]] =
    deployment.start(config).use(_ => IO.unit).attempt.map(_.left.toOption.collect { case e: DomainError => e.code })

  test("a deployment starts, restarts over the same root and store, and releases its claim on the root") {
    run { deployment =>
      val config = deployment.config
      deployment.start(config).use(_ => IO.unit) *> deployment.start(config).use(_ => IO.unit) *> IO.blocking {
        val root = ConfinedDirectory.open(config.dataDir,PosixNative.shared(sys.env("MANURE_POSIX_LIBRARY")))
        root.close()
      } *> deployment.store.observe.map(state => assert(state.binding.nonEmpty))
    }
  }
  test("a migrate run is schema-only: it adopts no payload root, verifies the root as serve does, and leaves a binding as it is") {
    run { deployment => val config = deployment.config; for
      _ <- deployment.store.migrate(config,None) *> deployment.store.migrate(config,None)
      unbound <- deployment.store.observe
      untouched <- deployment.store.pristine
      _ <- IO { assertEquals(unbound,RootOwnershipState(None,None,true,None)); assert(!untouched) }
      _ <- deployment.start(config).use(_ => IO.unit)
      bound <- deployment.store.observe
      _ <- IO(assert(bound.binding.nonEmpty))
      replacement <- IO.blocking(Files.createDirectory(config.dataDir.getParent.resolve("replacement")))
      refusal <- deployment.store.migrate(config.copy(payloadDirectory=Some(replacement)),None).attempt
      _ <- IO(assertEquals(refusal.left.toOption.collect { case e: DomainError => e.code },Some("migration-required")))
      _ <- deployment.store.migrate(config,None)
      after <- deployment.store.observe
      _ <- IO(assertEquals(after,bound))
    yield () }
  }
  test("browser sessions and runtime tokens survive complete resource release/reacquisition until explicit revocation") {
    run { deployment => val (config,token) = (deployment.config,deployment.ownerToken); for
      created <- deployment.start(config).use { services => for
        (_,session) <- SignInAdmission.run(services.accounts.login(_,"owner","fixture-password",None))
        issued <- services.accounts.issue(session.secret,"restart",Vector(ponygirls.auth.AccountJson.actor(session.credential.userId)))
      yield (session,issued) }
      _ <- deployment.start(config).use { services => for
        browser <- services.accounts.browser(created._1.secret)
        bearer <- services.accounts.bearer(created._2.secret)
        _ <- IO { assert(browser.nonEmpty); assert(bearer.nonEmpty); assertEquals(browser.get.userId,config.users.head.id) }
        _ <- services.accounts.logout(created._1.secret)
        _ <- services.accounts.bearer(token).map(principal => assert(principal.nonEmpty))
      yield () }
      _ <- deployment.start(config).use { services => for
        replay <- services.accounts.browser(created._1.secret)
        bearer <- services.accounts.bearer(created._2.secret)
        _ <- IO { assertEquals(replay,None); assert(bearer.nonEmpty) }
      yield () }
    yield () }
  }
  test("already-bound empty metadata reopens after last-row deletion and recovers its orphan staging") {
    run { deployment => val config = deployment.config
      val identity = new Auth(config.users).authenticate(deployment.ownerToken).get
      for
        id <- deployment.start(config).use { services => for
          initialized <- services.artifacts.init(identity,InitUpload("last session",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
          // Exact crash/cancel window: authoritative deletion committed, next
          // filesystem cleanup has not run. The existing binding is untouched.
          _ <- services.metadata.transaction(_.delete(initialized.artifact.id))
        yield initialized.artifact.id }
        _ <- IO.blocking(assert(Files.exists(config.dataDir.resolve("staging/"+id))))
        _ <- deployment.start(config).use(_ => IO.unit)
        _ <- IO.blocking {
          assert(!Files.exists(config.dataDir.resolve("staging/"+id)))
          assert(!Files.exists(config.dataDir.resolve("staging/"+id+".json")))
        }
      yield ()
    }
  }
  test("legacy SQLite physical root with an empty store fails migration-required before any metadata mutation") {
    run { deployment => val config = deployment.config; for
      _ <- IO.blocking {
        Files.writeString(config.dataDir.resolve("manure.db"),"legacy SQLite preserved bytes")
        Files.createDirectories(config.dataDir.resolve("live/acknowledged"))
        Files.writeString(config.dataDir.resolve("live/acknowledged/file"),"acknowledged payload")
      }
      result <- refused(deployment,config)
      _ <- IO { assertEquals(result,Some("migration-required")) }
      _ <- deployment.store.pristine.map(untouched => assert(untouched))
      _ <- IO.blocking {
        assertEquals(Files.readString(config.dataDir.resolve("manure.db")),"legacy SQLite preserved bytes")
        assertEquals(Files.readString(config.dataDir.resolve("live/acknowledged/file")),"acknowledged payload")
        ConfinedDirectory.open(config.dataDir,PosixNative.shared(sys.env("MANURE_POSIX_LIBRARY"))).close()
      }
    yield () }
  }
  test("nonempty payload root with no import/metadata fails closed, no orphan sweep adoption") {
    run { deployment => val config = deployment.config; for
      _ <- IO.blocking { Files.createDirectories(config.dataDir.resolve("staging/owned/tree")); Files.writeString(config.dataDir.resolve("staging/owned/tree/file"),"preserve") }
      result <- refused(deployment,config)
      _ <- IO(assertEquals(result,Some("migration-required")))
      _ <- IO.blocking(assertEquals(Files.readString(config.dataDir.resolve("staging/owned/tree/file")),"preserve"))
    yield () }
  }
  test("legacy device renumbering refuses before metadata or payload effects") {
    run { deployment => val config = deployment.config; for
      _ <- deployment.start(config).use(_ => IO.unit)
      legacy <- deployment.store.observe.map(_.binding.get.bytes)
      priorNode = legacy.clone()
      _ <- IO {
        val bytes=java.nio.ByteBuffer.wrap(priorNode)
        bytes.putLong(0,bytes.getLong(0) ^ 16L)
      }
      _ <- deployment.store.rebind(priorNode)
      result <- refused(deployment,config)
      _ <- IO(assertEquals(result,Some("migration-required")))
      _ <- deployment.store.observe.map { state =>
        assert(java.util.Arrays.equals(state.binding.get.bytes,priorNode))
        assert(state.emptyArtifacts)
      }
    yield () }
  }
  test("wrong payload root cannot silently attach existing metadata") {
    run { deployment => val config = deployment.config; for
      _ <- deployment.start(config).use(_ => IO.unit)
      bound <- deployment.store.observe.map(_.binding)
      replacement <- IO.blocking(Files.createDirectory(config.dataDir.getParent.resolve("replacement")))
      result <- refused(deployment,config.copy(payloadDirectory=Some(replacement)))
      _ <- IO(assertEquals(result,Some("migration-required")))
      _ <- deployment.store.observe.map(state => assertEquals(state.binding,bound))
    yield () }
  }

  // ---- The store's own failures at a start (slice S2-PM, design 2.1). ----

  test("a start that meets a failure of the store ends with one line that names the stage and carries the failure's code, whatever the class and the stage; a start whose binding was stored behind a lost answer ends the same, and the next start finds it") {
    run { deployment =>
      val faults = new StoreFaults
      def failed(port: String,skip: Int,cause: Throwable,point: FaultPoint): IO[Option[String]] =
        faults.fail(port,cause,point,skip) *>
          deployment.store.startOver(deployment.config,s => StartStores(faults.metadata(s.metadata),faults.search(s.search),faults.binding(s.binding)),_ => IO.unit)
            .use(_ => IO.unit).attempt.map(_.left.toOption.map(error => Main.failureLine(error)._2))
      def line(stage: String,code: String): Option[String] = Some(s"""manure failure stage=$stage code=$code error=StorageFailure message="$code"""")
      /** Every class at each of these units of a start, each start refused its unit. */
      def refused(units: Vector[(String,Int,String)]): IO[Unit] = units.traverse_ { (port,skip,stage) =>
        ponygirls.storage.StorageFailureClass.values.toVector.traverse_ { failureClass =>
          failed(port,skip,ponygirls.storage.StorageFailure(failureClass,None),FaultPoint.Refused).map(assertEquals(_,line(stage,failureClass.code)))
        }
      }
      for
        // In a start's order: the observation, the schema and the unit of the binding, which no stage names.
        _ <- refused(Vector(("observe",0,"database"),("migrate",0,"schema"),("initialize",0,"start")))
        untouched <- deployment.store.observe
        _ <- IO(assertEquals(untouched.binding.map(_.bytes.toVector),None,"a refused unit of the binding left a binding"))
        lost <- failed("initialize",0,StoreFaults.unknown,FaultPoint.AfterCommit)
        bound <- deployment.store.observe
        _ <- IO { assertEquals(lost,line("start","outcome-unknown")); assert(bound.binding.nonEmpty,"the unit of the binding kept its work") }
        // Then the accounts' installation, recovery's first page and the reprojection.
        _ <- refused(Vector(("metadata",0,"auth"),("metadata",1,"reconcile"),("reproject",0,"projection")))
        _ <- deployment.start(deployment.config).use(_ => IO.unit)
        after <- deployment.store.observe
        _ <- IO(assertEquals(after.binding.map(_.bytes.toVector),bound.binding.map(_.bytes.toVector)))
      yield ()
    }
  }

  // ---- A start passes by an upload whose unit of work is too long (slice S2-PM, design 2.6). ----

  test("a start passes by an upload whose repair the store ends as too long: the start succeeds, one line says how many were left and with which code, and each upload is as it was and can be finished; any other class at that unit ends the start") {
    run { deployment =>
      val identity = new Auth(deployment.config.users).authenticate(deployment.ownerToken).get
      val content = Exact.utf8("resumable")
      val sha = SecretCodec.sha256(content)
      val request = InitUpload("too long to repair",ArtifactKind.File,Visibility.Internal,Vector(ManifestEntry("file.txt",false,content.length,sha)),None,Vector.empty,None,None)
      val faults = new StoreFaults
      val tooLong = ponygirls.storage.StorageFailure(ponygirls.storage.StorageFailureClass.UnitTooLong,None)
      /** A start over a store that fails the units armed before it: its failure's line, or the lines it wrote and
        * what `use` found in the started service. */
      def start[A](use: Started => IO[A]): IO[Either[String,(Vector[String],A)]] = cats.effect.Ref.of[IO,Vector[String]](Vector.empty).flatMap { written =>
        deployment.store.startOver(deployment.config,s => StartStores(faults.metadata(s.metadata),s.search,s.binding),line => written.update(_ :+ line))
          .use(use).attempt.flatMap(result => written.get.map(lines => result.left.map(error => Main.failureLine(error)._2).map(lines -> _)))
      }
      /** The uploads as the store and the root hold them: state, acknowledged bytes and receipts. */
      def held(services: Started,ids: Vector[String]): IO[Vector[(UploadState,Long,Int)]] = ids.traverse { id =>
        (services.artifacts.status(identity,id),services.metadata.read(_.receipts(id,"file.txt").size)).mapN((progress,receipts) => (progress.state,progress.files.map(_.receivedBytes).sum,receipts))
      }
      for
        // Two uploads with their bytes acknowledged, not finished: each start repairs each in a unit of its own.
        ids <- deployment.start(deployment.config).use { services => (1 to 2).toVector.traverse { _ =>
          services.artifacts.init(identity,request).flatMap(a => services.artifacts.putChunk(identity,a.artifact.id,"file.txt",0,content,sha).as(a.artifact.id))
        }}
        // A start's units of the metadata port: the accounts, recovery's page, then a repair for each upload.
        _ <- faults.fail("metadata",tooLong,FaultPoint.Refused,2) *> faults.fail("metadata",tooLong,FaultPoint.Refused,0)
        passed <- start(services => held(services,ids))
        _ <- IO(assertEquals(passed,Right((Vector("manure warning stage=reconcile left=2 code=unit-too-long"),Vector.fill(2)((UploadState.Uploading,content.length.toLong,1))))))
        // Every other class at that unit ends the start at its stage, with the class's code.
        _ <- StoreFaults.classes.filterNot(_ == tooLong).traverse_ { cause =>
          faults.fail("metadata",cause,FaultPoint.Refused,2) *> start(_ => IO.unit).map(assertEquals(_,Left(s"""manure failure stage=reconcile code=${cause.getMessage} error=StorageFailure message="${cause.getMessage}"""")))
        }
        // A start that repairs them writes no line, and an upload that was passed by is finished as any other.
        finished <- start(services => ids.traverse(id => services.artifacts.finish(identity,id).map(_.state)))
        _ <- IO(assertEquals(finished,Right((Vector.empty,Vector.fill(2)(UploadState.Ready)))))
      yield ()
    }
  }

final class RuntimeMemorySuite extends RuntimeContract(MemoryLeg)

/** PostgreSQL only, beyond the contract: the production plugin graph against the migration ledger, and rows and
  * columns of earlier schemas, which are written and read with SQL.
  */
final class RuntimePostgresSuite extends RuntimeContract(PostgresLeg):
  private def serviceLedger(db: JdbcDatabase) = db.transaction(c => Jdbc.rows(c,
    "SELECT version,name,checksum,applied_at FROM ponygirls_runtime_migrations WHERE namespace='manure' ORDER BY version")(
      r => (r.getInt(1),r.getString(2),r.getString(3),r.getTimestamp(4).toInstant)))

  test("a started predecessor keeps its payload and metadata after upgrade but cannot start again") {
    BackendFixture.deployment(true).use { deployment =>
      val config = deployment.config
      val identity = new Auth(config.users).authenticate(deployment.ownerToken).get
      def migrateOld = JdbcDatabase.resource(config.database).use(_.migrate("manure",PostgresRootBinding.preFenceMigrations))
      def oldStart = deployment.store.startOver(config,stores => stores.copy(binding = new RootBindingStore:
        def observe() = stores.binding.observe()
        def migrate() = migrateOld
        def initialize(work: RootBindingUnit => Unit) = stores.binding.initialize(work)
      ),_ => IO.unit)
      def ledger = JdbcDatabase.resource(config.database).use(serviceLedger)
      val path = "prior.txt"
      val bytes = Exact.utf8("unchanged by the service migration")
      val sha = SecretCodec.sha256(bytes)
      def read(artifacts: Artifacts,a: Artifact): IO[Unit] = for
        found <- artifacts.info(identity,a.id)
        _ = assertEquals(found,a)
        _ <- artifacts.openContent(a.id,path,None,None,None).use { (_,file) =>
          IO.blocking(assert(file.read(0,bytes.length).sameElements(bytes)))
        }
      yield ()
      for
        original <- oldStart.use { service => for
          upload <- service.artifacts.init(identity,InitUpload("prior",ArtifactKind.File,Visibility.Public,
            Vector(ManifestEntry(path,false,bytes.length,sha)),None,Vector.empty,None,None))
          _ <- service.artifacts.putChunk(identity,upload.artifact.id,path,0,bytes,sha)
          ready <- service.artifacts.finish(identity,upload.artifact.id)
        yield ready }
        _ <- oldStart.use(service => read(service.artifacts,original))
        old <- ledger
        content <- deployment.store.contents
        owner <- deployment.store.observe
        _ <- Main.resources(config).use(service => read(service.artifacts,original))
        fenced <- ledger
        denied <- oldStart.use(_ => IO.unit).attempt
        _ = assertEquals(denied.left.toOption.map(StartFailure.unstage(_)._3),Some(RuntimeFailure("migration-history-mismatch")))
        refused <- ledger
        _ = assertEquals(refused,fenced)
        _ = assertEquals(fenced.filter(row => old.exists(_._1 == row._1)),old)
        _ <- Main.resources(config).use(service => read(service.artifacts,original))
        repeated <- ledger
        _ = assertEquals(repeated,fenced)
        _ <- deployment.store.contents.map(after => assertEquals(after,content))
        _ <- deployment.store.observe.map(after => assertEquals(after,owner))
      yield ()
    }.unsafeRunSync()
  }

  test("production plugin graph acquires, migrates, reopens same physical root and releases claim") {
    BackendFixture.configuration.use { (config,token,_) =>
      def initialize = Main.resources(config).use(services => serviceLedger(services.postgresDiagnostics.get.database))
      for
        first <- initialize
        repeated <- initialize
        _ = assertEquals(repeated,first)
        _ <- IO.blocking {
          val root = ConfinedDirectory.open(config.dataDir,PosixNative.shared(sys.env("MANURE_POSIX_LIBRARY")))
          root.close()
        }
      yield ()
    }.unsafeRunSync()
  }
  test("a start of the service ends its answers before it releases the root: a file's answer that was made and never read holds its file until then and no longer, so the root closes and can be claimed again at once") {
    BackendFixture.configuration.use { (config,token,_) =>
      val identity = new Auth(config.users).authenticate(token).get
      val content = Exact.utf8("held by an answer")
      Main.resources(config).use { services => for
        a <- services.artifacts.init(identity,InitUpload("held",ArtifactKind.File,Visibility.Public,Vector(ManifestEntry("a.txt",false,content.length,SecretCodec.sha256(content))),None,Vector.empty,None,None))
        _ <- services.artifacts.putChunk(identity,a.artifact.id,"a.txt",0,content,SecretCodec.sha256(content))
        _ <- services.artifacts.finish(identity,a.artifact.id)
        // The answer of a file route, taken and dropped: its body is never read. The request's time is 30 s.
        dropped <- services.http.app.run(org.http4s.Request[IO](org.http4s.Method.GET,org.http4s.Uri.unsafeFromString(s"/api/current/artifacts/${a.artifact.id}/files/a.txt/content"))
          .putHeaders(org.http4s.Header.Raw(org.typelevel.ci.CIString("Host"),"127.0.0.1")))
        _ <- IO(assertEquals((dropped.status.code,config.requestTimeout.toSeconds),(200,30L)))
      yield () } *> IO.blocking {
        val root = ConfinedDirectory.open(config.dataDir,PosixNative.shared(sys.env("MANURE_POSIX_LIBRARY")))
        root.close()
      }
    }.unsafeRunSync()
  }
  test("cold migration5 preserves frozen ledger/old metadata and upgrades old pinned search snapshots") {
    BackendFixture.configuration.use { (config,token,_) =>
      val identity = new Auth(config.users).authenticate(token).get
      def ledger(c: java.sql.Connection) = Jdbc.rows(c,"SELECT version,name,checksum FROM ponygirls_runtime_migrations WHERE namespace='manure' AND version<5 ORDER BY version")(r => (r.getInt(1),r.getString(2),r.getString(3)))
      for
        original <- Main.resources(config).use { services => for
          initialized <- services.artifacts.init(identity,InitUpload("legacy metadata\u0000馬",ArtifactKind.Directory,Visibility.Public,Vector.empty,None,Vector.empty,None,None))
          ready <- services.artifacts.finish(identity,initialized.artifact.id)
          version=services.projection.version(ready)
          frozen <- services.postgresDiagnostics.get.database.transaction { c =>
            val frozen=ledger(c)
            val old=CurrentWire.encode(api.Artifact.codecJson,services.projection.snapshot(ready)).mapObject(obj => obj.remove("tags").remove("hostname").remove("projectPath"))
            Jdbc.exec(c,"UPDATE manure.search_versions SET metadata=?",Exact.utf8(old.noSpaces))
            Jdbc.exec(c,"DROP TABLE manure.artifact_tags")
            Jdbc.exec(c,"ALTER TABLE manure.artifacts DROP COLUMN tags_json,DROP COLUMN hostname,DROP COLUMN project_path,DROP COLUMN hostname_match,DROP COLUMN project_path_match")
            Jdbc.exec(c,"DROP TABLE manure.payload_orphan_scan, manure.payload_pieces, manure.payload_entries, manure.payload_versions")
            // The ledger as it was before migration 5: a ledger is a prefix of the migrations, so the later ones leave it too.
            Jdbc.exec(c,"DELETE FROM ponygirls_runtime_migrations WHERE namespace='manure' AND version>=5")
            frozen
          }
        yield (ready,version,frozen) }
        _ <- Main.resources(config).use { services => for
          current <- services.artifacts.info(identity,original._1.id)
          _ <- IO(assertEquals(current,original._1))
          historical <- services.postgresDiagnostics.get.database.migrate("manure",PostgresRootBinding.preFenceMigrations).attempt
          _ = assertEquals(historical,Left(RuntimeFailure("migration-history-mismatch")))
          _ <- services.postgresDiagnostics.get.database.transaction { c =>
            assertEquals(ledger(c),original._3)
            val pinned=services.postgresDiagnostics.get.search.pinned(c,current.id,original._2)
            assertEquals(pinned.tags,Nil);assertEquals(pinned.hostname,None);assertEquals(pinned.projectPath,None)
            val stored=Jdbc.rows(c,"SELECT metadata FROM manure.search_versions WHERE artifact_id=? AND version=?",Exact.utf8(current.id),Exact.utf8(original._2))(r => CurrentWire.parse(Exact.string(r.getBytes(1)))).head
            assertEquals(CurrentWire.decode(api.Artifact.codecJson,stored),pinned)
            val partial=stored.mapObject(_.remove("hostname"))
            assertEquals(intercept[DomainError](services.projection.storedSnapshot(partial)).code,"unavailable")
            assertEquals(intercept[DomainError](services.projection.storedSnapshot(stored.mapObject(_.add("tags",io.circe.Json.fromInt(1))))).code,"bad-envelope")
            Vector(pinned.copy(tags=List("x","x")),pinned.copy(tags=List.fill(33)("x")),pinned.copy(tags=List("𐀀"*129)),
              pinned.copy(hostname=Some("\ufeff")),pinned.copy(hostname=Some("𐀀"*254)),pinned.copy(projectPath=Some("x"*4097))).foreach { invalid =>
              val json=CurrentWire.encode(api.Artifact.codecJson,invalid)
              assertEquals(intercept[DomainError](services.projection.storedSnapshot(json)).code,"bad-envelope")
            }
          }
        yield () }
      yield ()
    }.unsafeRunSync()
  }
  test("legacy migration ledger upgrades hash-only records without recovering or rotating historical values") {
    BackendFixture.configuration.use { (config,token,_) =>
      val identity = new Auth(config.users).authenticate(token).get
      for
        old <- Main.resources(config).use { services =>
          services.artifacts.init(identity,InitUpload("legacy",ArtifactKind.Directory,Visibility.External,Vector.empty,None,Vector.empty,None,None))
        }
        _ <- JdbcDatabase.resource(config.database).use(_.transaction { c =>
          // Restore precisely the pre-feature schema/ledger. Migration1's SQL
          // checksum must remain identical even though the canonical mirror grew.
          Jdbc.exec(c,"DROP TABLE manure.external_passwords, manure.payload_orphan_scan, manure.payload_pieces, manure.payload_entries, manure.payload_versions")
          Jdbc.exec(c,"DELETE FROM ponygirls_runtime_migrations WHERE namespace='manure' AND version>=4")
        })
        _ <- Main.resources(config).use { services => for
          password <- services.artifacts.externalPassword(identity,old.artifact.id)
          current <- services.artifacts.info(identity,old.artifact.id)
          _ <- IO { assertEquals(password,None);assertEquals(current.externalPasswordHash,old.artifact.externalPasswordHash) }
          rotated <- services.artifacts.rotate(identity,old.artifact.id)
          copied <- services.artifacts.externalPassword(identity,old.artifact.id)
          _ <- IO(assertEquals(copied,Some(rotated)))
        yield () }
        _ <- Main.resources(config).use { services =>
          services.artifacts.externalPassword(identity,old.artifact.id).map(p => assert(p.nonEmpty))
        }
      yield ()
    }.unsafeRunSync()
  }
  test("production startup backfills ROOT-lower projection before the real bounded SQL catalogue query") {
    BackendFixture.configuration.use { (config,token,_) =>
      val identity = new Auth(config.users).authenticate(token).get
      for
        id <- Main.resources(config).use { services =>
          services.artifacts.init(identity,InitUpload("Straße\u0000馬",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None)).map(_.artifact.id)
        }
        _ <- JdbcDatabase.resource(config.database).use(_.transaction(c => Jdbc.exec(c,"UPDATE manure.artifacts SET name_match=NULL")))
        _ <- Main.resources(config).use { services =>
          val catalogue = new Catalogue(services.artifacts,config.limits,SystemDomainClock)
          val query = manure.api.CatalogueQuery("straße\u0000",true,None,None,manure.api.CatalogueSort.Name,manure.api.SortDirection.Asc,2,None,Nil,None,None)
          catalogue.list(identity,query).flatMap { (rows,cursor) => IO {
            assertEquals(rows.map(_.id),Vector(id));assertEquals(cursor,None)
          }}
        }
      yield ()
    }.unsafeRunSync()
  }
