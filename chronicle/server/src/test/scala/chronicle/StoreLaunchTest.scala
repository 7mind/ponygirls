package chronicle

import cats.effect.{Deferred,IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.api.LoginRequest
import chronicle.plugins.StoreLaunch
import chronicle.storage.memory.{MemoryManifestSearch,MemoryStorage}
import distage.*
import io.circe.Json
import java.net.{InetAddress,ServerSocket,URI}
import java.net.http.{HttpClient,HttpRequest,HttpResponse}
import java.time.{Clock,Duration,Instant}
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.retrieval.{AdoptedManifest,ManifestSource}
import ponygirls.runtime.StartFailure.unstage
import ponygirls.storage.Store

final class StoreLaunchTest extends munit.FunSuite {
  import IdentityCases.{declared,json,reported,written}
  private val watch = EmbeddingIdentity.Watch.production
  private val jdbc = List("jdbcUrl","databaseUser","databasePasswordFile","databaseLimits")
  private val mongo = Json.obj("url" -> Json.fromString("mongodb://127.0.0.1:1/?replicaSet=owned"),"database" -> Json.fromString("archive"))
  private val clickHouse = Json.obj("url" -> Json.fromString("http://127.0.0.1:1"),"database" -> Json.fromString("archive"),"user" -> Json.fromString("fixture"))
  private val exact = Json.obj("index" -> Json.fromString("shared"),"indexDeadlineMs" -> Json.fromInt(250))
  private val config = Fixtures.config().copy(listenPort=0,allowedOrigin="http://127.0.0.1")
  private val strict = StoreLaunch.Command("fixture-read",List("operand"))
  private val currentManifest = IdentityCases.manifest(config)
  private val savedManifest = AdoptedManifest(currentManifest,ManifestSource.Reported,Instant.EPOCH)

  private def native(settings: Config,embedding: Json,choice: Store.AxisChoiceDef,section: Json): Json =
    json(settings,embedding).mapObject { fields =>
      val key=Store.word(choice)
      jdbc.foldLeft(fields)((obj,name) => obj.remove(name)).add("storage",Json.fromString(key)).add(key,section).add("search",exact)
    }
  private def mongoFile(settings: Config = config,embedding: Json = declared(config)): Json = native(settings,embedding,Store.Mongo,mongo)

  private def cause(error: Throwable,stage: String,code: String): Unit = {
    val (name,_,reason)=unstage(error)
    assertEquals(name,stage)
    assertEquals(reason.asInstanceOf[DomainError].code,code)
  }
  private def refused[A](result: Either[Throwable,A],stage: String,code: String): Unit = result match {
    case Left(error) => cause(error,stage,code)
    case Right(_) => fail(s"expected $code at $stage, but the operation completed")
  }

  test("the shipped serving modes and migrate refuse native choices before contacting a provider") {
    ProviderStub.resource.use { stub => IO.blocking {
      val cfg=stub.configure(config)
      List(Store.Mongo -> mongo,Store.ClickHouse -> clickHouse).foreach { (choice,section) =>
        val inputs=List(Json.obj("storage" -> Json.fromString(Store.word(choice))),native(cfg,reported(cfg,stub.manifestUrl),choice,section))
        inputs.foreach { input => written(input) { path =>
          List("serve","serve-standby","migrate").foreach { operation =>
            val (code,_,lines)=IdentityCases.command(operation,path)
            assertEquals(code,1)
            assertEquals(lines.map(_.split(' ').slice(2,5).toList),List(List("stage=config","code=config","error=DomainError")))
          }
          assertEquals(intercept[DomainError](Config.load(path)).code,"config")
        }}
      }
      assertEquals(stub.manifestCalls.get,0)
    }}.unsafeRunSync()
  }

  test("the native file keeps its exact endpoint and placement across embedding resolution without JDBC") {
    import NativeStoreSettings.*
    val withCredentials=mongo.mapObject(_.add("user",Json.fromString("fixture")).add("authSource",Json.fromString("admin"))
      .add("passwordFile",Json.fromString("/not-read/fixture-password")).add("startWaitMs",Json.fromInt(1400)))
    val disk=native(config,declared(config),Store.Mongo,withCredentials).mapObject(_.add("files",Json.fromString("filesystem"))
      .add("data_dir",Json.fromString("/not-opened/owned-root")).add("jdbcUrl",Json.Null).add("clickhouse",Json.Null))
    val stored=native(config,declared(config),Store.ClickHouse,clickHouse.mapObject(_.add("startWaitMs",Json.fromInt(2000))))
      .mapObject(_.add("files",Json.fromString("store")))
    written(disk) { path =>
      val file=DarkStoreProcess.read(path)
      val resolved=file.resolved(currentManifest)
      file.nativeStore match {
        case Some(Mongo(endpoint,wait,Placement.OnDisk(root))) =>
          assertEquals(endpoint.database,"archive")
          assertEquals(endpoint.login.map(_.source),Some("admin"))
          assertEquals(wait.toMillis,1400L)
          assertEquals(root.toString,"/not-opened/owned-root")
        case other => fail(s"unexpected settings: $other")
      }
      assertEquals(resolved.nativeStore,file.nativeStore)
      assertEquals(intercept[DomainError](file.jdbcConfig).code,"config")
      assertEquals(intercept[DomainError](resolved.jdbcConfig).code,"config")
      // A fresh resolved-settings construction cannot drop the endpoint and turn its inert fields into JDBC settings.
      assert(compileErrors("""
        new Config(resolved.listenHost,resolved.listenPort,resolved.allowedOrigin,resolved.secureCookies,
          resolved.jdbcUrl,resolved.databaseUser,resolved.databasePasswordFile,resolved.users,resolved.maxBodyBytes,
          resolved.maxFiles,resolved.maxFileBytes,resolved.maxMessages,resolved.sessionTtlSeconds,resolved.annotation,
          resolved.embedding,resolved.allowInsecureHttp,resolved.staticTokens,resolved.indexing,resolved.databaseLimits,
          resolved.accounts,resolved.maxRawReadBytes,resolved.maxIndexingBudgetBytes,resolved.maxSmallJobBudgetBytes,
          resolved.maxRecordBytes,resolved.databaseStartWaitMs,resolved.databaseRequestConnections,
          resolved.databaseBackgroundConnections,resolved.indexingPolicy,resolved.search)
      """).nonEmpty)
    }
    written(stored) { path =>
      val file=DarkStoreProcess.read(path)
      file.nativeStore match {
        case Some(ClickHouse(endpoint,wait,Placement.InStore)) =>
          assertEquals(endpoint.uri.getPort,1)
          assertEquals(wait.toMillis,2000L)
        case other => fail(s"unexpected settings: $other")
      }
      assertEquals(file.resolved(currentManifest).nativeStore,file.nativeStore)
    }
  }

  test("mis-selected or invalid native input cannot reach readiness or an embedding provider") {
    ProviderStub.resource.use { stub => IO.blocking {
      val cfg=stub.configure(config)
      val base=mongoFile(cfg,reported(cfg,stub.manifestUrl))
      val unsupported=List(base.mapObject(_.remove("storage")),base.mapObject(_.add("storage",Json.Null)),
        base.mapObject(_.add("storage",Json.fromString("memory"))),base.mapObject(_.add("storage",Json.fromString("postgresql"))),
        base.mapObject(_.add("storage",Json.fromString("clickhouse"))),base.mapObject(_.remove("search")),
        base.mapObject(_.add("search",Json.obj("index" -> Json.fromString("legacy")))),
        base.mapObject(_.add("search",exact.mapObject(_.add("indexScan",Json.fromString("approximate"))))),
        base.mapObject(_.add("files",Json.fromString("filesystem"))),base.mapObject(_.add("files",Json.Null)),
        base.mapObject(_.add("files",Json.fromString("filesystem")).add("data_dir",Json.fromString("relative"))))
      val invalidEndpoints=List(mongo.mapObject(_.remove("url")),mongo.mapObject(_.add("user",Json.fromString("incomplete"))),
        mongo.mapObject(_.add("passwordFIle",Json.fromString("misspelled"))),
        mongo.mapObject(_.add("url",Json.fromString("mongodb://127.0.0.1:1/"))),mongo.mapObject(_.add("startWaitMs",Json.fromInt(10))))
      val fixture=new Fixture(Store.Mongo)
      (unsupported ++ invalidEndpoints.map(section => base.mapObject(_.add("mongodb",section)))).foreach { input =>
        written(input) { path =>
          val result=DarkStoreProcess.command(path,fixture.module,strict,watch,_ => ()).attempt.unsafeRunSync()
          refused(result,"config","config")
        }
      }
      assertEquals(fixture.reads.get,0)
      assertEquals(stub.manifestCalls.get,0)
    }}.unsafeRunSync()
  }

  test("a command refuses unsupported operations before the probe, while an admitted command strictly opens once") {
    ProviderStub.resource.use { stub => IO.blocking {
      val cfg=stub.configure(config)
      stub.serve(currentManifest)
      val fixture=new Fixture(Store.Mongo)
      written(mongoFile(cfg,reported(cfg,stub.manifestUrl))) { path =>
        val bad=StoreLaunch.Command("migrate",Nil)
        val run=DarkStoreProcess.command(path,fixture.module,bad,watch,_ => ())
        refused(run.attempt.unsafeRunSync(),bad.name,"unavailable")
        assertEquals(stub.manifestCalls.get,0)
        assertEquals(fixture.reads.get,0)
        val report=List.newBuilder[String]
        val completed=DarkStoreProcess.command(path,fixture.module,strict,watch,text => { report += text; () }).unsafeRunSync()
        assert(completed)
        assertEquals(report.result(),strict.arguments)
        assertEquals((fixture.reads.get,stub.manifestCalls.get,fixture.strictOpens.get,fixture.starts.get),(1,1,1,0))
        assertEquals((fixture.probes.get,fixture.owners.get),(0,0))
      }
    }}.unsafeRunSync()
  }

  test("the serving and strict continuations reject an A-to-B-to-A occurrence even after the probe has closed") {
    ProviderStub.resource.use { stub => IO.blocking {
      val cfg=stub.configure(config)
      stub.serve(currentManifest)
      val fixture=new Fixture(Store.Mongo)
      val unopened=new AtomicInteger(0)
      val intervening=savedManifest.copy(manifest=IdentityCases.manifest(IdentityCases.revised(cfg,"intervening")))
      stub.beforeManifest = _ => {
        assertEquals(fixture.probes.get,0)
        // B then an equal adoption A. Only the occurrence, not any field of A, has changed by the time we open.
        fixture.ledger.set(2 -> Some(intervening))
        fixture.ledger.set(3 -> Some(savedManifest))
      }
      written(mongoFile(cfg,reported(cfg,stub.manifestUrl))) { path =>
        val check=(which: Int) => {
          fixture.ledger.set(1 -> Some(savedManifest))
          val result=if(which==0) DarkStoreProcess.serve[Roots](path,fixture.module,false,watch,_ => IO.unit)
            .use(_ => IO(unopened.incrementAndGet()).as(true)).attempt.unsafeRunSync()
          else DarkStoreProcess.command(path,fixture.module,strict,watch,_ => ()).attempt.unsafeRunSync()
          refused(result,if(which==0) "migrate" else strict.name,"conflict")
          assertEquals(fixture.owners.get,0)
        }
        check(0)
        check(1)
        assertEquals((fixture.reads.get,fixture.starts.get,fixture.strictOpens.get,unopened.get),(2,0,0,0))
      }
    }}.unsafeRunSync()
  }

  test("one selected plan owns its ports and answers HTTP; concurrent graphs retain independent observations") {
    val left=new Fixture(Store.Mongo)
    val right=new Fixture(Store.ClickHouse)
    left.ledger.set(7 -> Some(savedManifest))
    right.ledger.set(13 -> Some(savedManifest))
    val keys: Set[DIKey]=Set(DIKey[StoreLaunch],DIKey[Ready],DIKey[SessionArchive],DIKey[SessionReads],DIKey[WorkerArchive],DIKey[RawStore],
      DIKey[UploadStore],DIKey[SearchIndex],DIKey[ArchiveIndex],DIKey[ActivityIndex],DIKey[ExpressionHintIndex],DIKey[CollectorProgressStore],
      DIKey[AccessEpochs],DIKey[Auth],DIKey[RunAuthorization],DIKey[StorageMaintenance],DIKey[ModelsMount],DIKey[EpochMaintenance])
    def start(path: String,fixture: Fixture,unselected: Fixture) =
      DarkStoreProcess.serve[Roots](path,fixture.module ++ unselected.module,false,watch,found => IO {
        assertEquals(fixture.owners.get,0)
        assertEquals(keys.diff(found),Set.empty[DIKey])
        assertEquals(found.intersect(Set[DIKey](DIKey[Database],DIKey[MemoryStorage],DIKey[ServingModels])),Set.empty[DIKey])
      })
    written(mongoFile()) { one => written(native(config,declared(config),Store.ClickHouse,clickHouse)) { two =>
      (start(one,left,right),start(two,right,left)).parTupled.use { (a,b) => IO.blocking {
        assertEquals((a.root.ready.occurrence,b.root.ready.occurrence),(7,13))
        assert(a.root.archive eq a.root.ready.storage.archive)
        assert(b.root.archive eq b.root.ready.storage.archive)
        assert(!(a.root.archive eq b.root.archive))
        assertEquals((left.owners.get,right.owners.get,left.starts.get,right.starts.get),(1,1,1,1))
        assertEquals((login(a.address.getPort),login(b.address.getPort)),(200,200))
      }}.unsafeRunSync()
    }}
    assertEquals((left.owners.get,right.owners.get,left.reads.get,right.reads.get),(0,0,1,1))
  }

  test("cancellation while waiting or planning releases ownership, and a failed listener bind leaves no owner") {
    written(mongoFile()) { path =>
      val fixture=new Fixture(Store.Mongo)
      def start(inspect: Set[DIKey] => IO[Unit])=DarkStoreProcess.serve[Roots](path,fixture.module,false,watch,inspect)
      val noInspect: Set[DIKey] => IO[Unit] = _ => IO.unit
      val occupied=Resource.fromAutoCloseable(IO.blocking(new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))))
      (for {
        waiting <- Deferred[IO,Unit]
        _ <- IO { fixture.onWait=waiting.complete(()).void *> IO.never }
        _ <- IO.race(start(noInspect).use(_ => IO.never[Unit]),waiting.get).void
        _ <- IO { fixture.onWait=IO.unit; assertEquals(fixture.probes.get,0) }
        planning <- Deferred[IO,Unit]
        _ <- IO.race(start(_ => planning.complete(()).void *> IO.never).use(_ => IO.never[Unit]),planning.get).void
        _ <- IO { assertEquals(fixture.owners.get,0); assertEquals(fixture.starts.get,0) }
        opening <- Deferred[IO,Unit]
        _ <- IO { fixture.onOpen=opening.complete(()).void *> IO.never }
        _ <- IO.race(start(noInspect).use(_ => IO.never[Unit]),opening.get).void
        _ <- IO { fixture.onOpen=IO.unit; assertEquals(fixture.owners.get,0); assertEquals(fixture.starts.get,0) }
        _ <- occupied.use { socket => IO.blocking {
          val at=config.copy(listenPort=socket.getLocalPort)
          written(mongoFile(at)) { stuck =>
            val failed=DarkStoreProcess.serve[Roots](stuck,fixture.module,false,watch,noInspect).use(_ => IO.unit).attempt.unsafeRunSync()
            failed match {
              case Left(error) => assertEquals(unstage(error)._1,"bind"); assert(unstage(error)._3.isInstanceOf[java.net.BindException])
              case Right(_) => fail("the already-owned address admitted a second listener")
            }
          }
        }}
        _ <- IO { assertEquals((fixture.owners.get,fixture.starts.get),(0,1)) }
        _ <- start(noInspect).use(r => IO.blocking(assertEquals(login(r.address.getPort),200)))
        _ <- IO { assertEquals((fixture.owners.get,fixture.starts.get),(0,2)) }
      } yield ()).unsafeRunSync()
    }
  }

  private def login(port: Int): Int = scala.util.Using.resource(HttpClient.newHttpClient()) { client =>
    val request=HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/api/login")).timeout(Duration.ofSeconds(10))
      .header("Origin",config.allowedOrigin).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(Wire.encode(LoginRequest.codecJson,LoginRequest("a","synthetic")).noSpaces)).build()
    client.send(request,HttpResponse.BodyHandlers.discarding()).statusCode()
  }

  private final class Ready(val storage: MemoryStorage,val occurrence: Int) {
    val lifecycle: ArchiveLifecycle = new ArchiveLifecycle {
      def start(declaration: ArchiveDeclaration,report: String => Unit): Unit = fail("an already started archive was started again")
      def reseedClaimOrder(): ClaimOrderReseed = storage.lifecycle.reseedClaimOrder()
      def activeImperativeAccounts(): Int = storage.lifecycle.activeImperativeAccounts()
      def imperativeAccountsSealedByAnotherKey(keyId: String): Int = storage.lifecycle.imperativeAccountsSealedByAnotherKey(keyId)
    }
  }
  private final class Roots(val archive: SessionArchive,val ready: Ready,val process: StoreLaunch)

  /** A deterministic store for the entrance tests. Native adapters separately prove their resource on owned servers. */
  private final class Fixture(choice: Store.AxisChoiceDef) {
    val ledger=new java.util.concurrent.atomic.AtomicReference[(Int,Option[AdoptedManifest])](0 -> None)
    val probes=new AtomicInteger(0)
    val owners=new AtomicInteger(0)
    val reads=new AtomicInteger(0)
    val starts=new AtomicInteger(0)
    val strictOpens=new AtomicInteger(0)
    @volatile var onWait: IO[Unit]=IO.unit
    @volatile var onOpen: IO[Unit]=IO.unit

    private def count(counter: AtomicInteger): Resource[IO,Unit] =
      Resource.make(IO(counter.incrementAndGet()).void)(_ => IO(counter.decrementAndGet()).void)
    private def current(observed: Int): IO[Unit] = IO {
      Check(ledger.get._1==observed,"conflict","the observed occurrence was replaced")
    }
    private val clock=Clock.systemUTC()
    private def launch(settings: NativeStoreSettings): StoreLaunch = {
      assert((choice,settings) match {
        case (Store.Mongo, _: NativeStoreSettings.Mongo) | (Store.ClickHouse, _: NativeStoreSettings.ClickHouse) => true
        case _ => false
      })
      val waited=count(probes).evalTap(_ => IO.defer(onWait)).as(IO {
        reads.incrementAndGet()
        val (ordinal,saved)=ledger.get
        new StoreLaunch.Observation(saved,resolution => {
          assertEquals(resolution.saved,saved)
          assert(resolution.decision.verified)
          new StoreLaunch.Open((selected,identity) => {
            assert(identity.resolution eq resolution)
            assertEquals(selected.nativeStore,Some(settings))
            new StoreLaunch.Serving(count(owners).evalMap { _ => IO.defer(onOpen) *> current(ordinal) *> IO.blocking {
              val catalog=IndexProfileCatalog.current(selected)
              val storage=new MemoryStorage(selected,catalog,clock,UploadPolicy.production,RawStream.Policy.production.epochWindowBytes,new JobBudget(JobLimits.production,clock))
              val lines=List.newBuilder[String]
              storage.lifecycle.start(ArchiveDeclaration.of(selected,catalog),line => { lines += line; () })
              starts.incrementAndGet()
              // The deterministic store has no fatal fault signal.
              new StoreLaunch.Started(new Ready(storage,ordinal),lines.result(),IO.never)
            }})
          },(selected,request,report) => count(owners).evalMap { _ => current(ordinal) *> IO {
            assertEquals(selected.nativeStore,Some(settings))
            strictOpens.incrementAndGet()
            IO(request.arguments.foreach(report)).as(true)
          }})
        })
      })
      new StoreLaunch(waited,request => IO(Check(request.name==strict.name,"unavailable","operation not supported")))
    }
    val module: Module = new ModuleDef {
      tag(choice)
      make[StoreLaunch].from((settings: NativeStoreSettings) => launch(settings))
      make[Roots].from { (archive: SessionArchive,ready: Ready,process: StoreLaunch) => new Roots(archive,ready,process) }
      make[ArchiveLifecycle].from((ready: Ready) => ready.lifecycle)
      make[SessionArchive].from((ready: Ready) => ready.storage.archive: SessionArchive)
      make[SessionReads].from((ready: Ready) => ready.storage.sessionReads)
      make[WorkerArchive].from((ready: Ready) => ready.storage.workerArchive)
      make[RawStore].from((ready: Ready) => ready.storage.raws)
      make[UploadStore].from((ready: Ready) => ready.storage.uploads)
      make[SearchIndex].from { (ready: Ready,settings: SearchDoor.SharedIndex,clock: Clock) =>
        new MemoryManifestSearch(ready.storage,settings.within,clock): SearchIndex
      }.tagged(SearchDoor.Shared)
      make[ArchiveIndex].from((ready: Ready) => ready.storage.archiveIndex)
      make[AccessEpochs].from((ready: Ready) => ready.storage.epochs)
      make[Auth].from((ready: Ready) => ready.storage.auth)
      make[RunAuthorization].from((ready: Ready) => ready.storage.runAuthorization)
      make[ActivityIndex].from((ready: Ready) => ready.storage.activity)
      make[CollectorProgressStore].from((ready: Ready) => ready.storage.collectors)
      make[StorageMaintenance].from((ready: Ready) => ready.storage.maintenance)
      make[ModelsMount].from((_: Ready) => ModelsMount.Absent("fixture"): ModelsMount)
      make[ExpressionHintIndex].from((ready: Ready) => ready.storage.hints)
    }
  }
}
