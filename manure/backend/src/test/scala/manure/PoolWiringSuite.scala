package manure

import cats.effect.IO
import cats.effect.std.Semaphore
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import distage.*
import manure.{api => wire}
import manure.plugins.{ManurePlugin,RuntimeServices}
import manure.storage.{ConfinedDirectory,RootLease}
import org.http4s.{Header,Method,Request,Status,Uri}
import org.typelevel.ci.CIString
import ponygirls.auth.CredentialGate
import ponygirls.retrieval.{BoundEmbedding,EmbeddingEndpoint,EmbeddingManifest,EmbeddingService,ManifestSource}
import ponygirls.runtime.{CatsIOInjector,JdbcDatabase,JdbcPoolSizing,RuntimeFailure}
import java.util.UUID
import java.util.concurrent.CountDownLatch
import scala.concurrent.duration.*
import munit.FunSuite

/** The server's pool (restart-robustness spec §5, §7 D8, D9-style), through the production plugin graph: the search
  * worker and the sweeper on the background admission, requests on the request admission, a request that finds the
  * database unavailable answered 503 with Retry-After 5. Every transaction of the graph runs under the root lease, one at
  * a time; the admissions are held directly on the pool. PostgreSQL only: the pool and its admissions are the subject. */
final class PoolWiringSuite extends FunSuite:
  /** `count` transactions of `transaction` held until the returned release runs. */
  private def held(count: Int)(transaction: (java.sql.Connection => Unit) => IO[Unit]): IO[IO[Unit]] = for
    entered <- IO(new CountDownLatch(count)); release <- IO(new CountDownLatch(1))
    fibers <- List.fill(count)(transaction(_ => { entered.countDown(); release.await() })).traverse(_.start)
    _ <- IO.blocking(entered.await())
  yield IO(release.countDown()) *> fibers.traverse_(_.joinWithNever)
  private val embedding: EmbeddingService = new EmbeddingService:
    def source: ManifestSource = ManifestSource.Declared
    def current: IO[EmbeddingManifest] = IO.raiseError(new AssertionError("no embedding"))
    def bind(manifest: EmbeddingManifest,verified: Boolean): cats.effect.Resource[IO,BoundEmbedding] =
      cats.effect.Resource.raiseError[IO,BoundEmbedding,Throwable](new AssertionError("no embedding"))

  test("D8 the search worker and the sweeper run on the background admission: saturated, the worker's claim fails admission-timeout and the sweep waits on it while a list is served; a saturated request admission answers 503 with Retry-After 5") {
    BackendFixture.resource(true).use { f =>
      // maxConnections 8, keys omitted: 3 request + 3 background connections (spec §5); a 1 s queue timeout; an embedding
      // the worker never reaches (its claim fails first).
      val limits = f.config.database.limits.copy(maxConnections=8,queueTimeout=1.second)
      val config = f.config.copy(apiOrigin=ApiOrigin.parse("http://127.0.0.1:47329"),port=47329,database=f.config.database.copy(limits=limits),
        databasePool=JdbcPoolSizing.partitioned(limits,None,None,0).toOption.get,
        embedding=Some(BackendFixture.declared(EmbeddingEndpoint("http://127.0.0.1:1/embeddings","fixture","immutable",3,false,"","","cosine","/nonexistent-unused",
          5.seconds,1024,1,1024,4096),1,1,1,30,1.second)))
      assertEquals((config.databasePool.request,config.databasePool.background),(3,3))
      val list = Request[IO](Method.POST,Uri.unsafeFromString("/api/current"))
        .withEntity(CurrentWire.encode(wire.ClientEnvelope.codecJson,wire.ClientEnvelope(UUID.randomUUID(),"1.0.0",
          wire.Command.ListArtifacts(wire.CatalogueQuery("",false,None,None,wire.CatalogueSort.Name,wire.SortDirection.Asc,20,None,Nil,None,None)))).noSpaces)
        .putHeaders(Header.Raw(CIString("Host"),"127.0.0.1:47329"),Header.Raw(CIString("Authorization"),"Bearer "+f.token),Header.Raw(CIString("Content-Type"),"application/json"))
      (JdbcDatabase.resource(config.database,config.databasePool),CredentialGate.resource,cats.effect.Resource.eval(Semaphore[IO](1L))).tupled.use { (pool,credentials,gate) =>
        CatsIOInjector().produceGet[RuntimeServices](new ModuleDef {
          include(ManurePlugin)
          make[Config].fromValue(config)
          make[ConfinedDirectory].fromValue(f.root)
          make[RootLease].fromValue(f.lease)
          make[JdbcDatabase].fromValue(pool)
          make[Option[EmbeddingService]].fromValue(Some(embedding))
          make[Semaphore[IO]].fromValue(gate)
          make[CredentialGate].fromValue(credentials)
          make[ponygirls.auth.sso.SignInProviders[ponygirls.runtime.CheckedIO]].fromValue(AccountFixture.noProviders)
        },ponygirls.storage.Store.activation(ponygirls.storage.Store.Postgres) ++ ponygirls.storage.Files.activation(ponygirls.storage.Files.Filesystem)).use { services => for
          // The graph without its start: the index is opened as a start of this configuration opens it.
          _ <- IO(services.postgresDiagnostics.get.search.open(BackendFixture.profile(config)))
          releaseBackground <- held(3)(f => pool.background.transaction(f))
          outcomes <- (services.worker.once().attempt,services.artifacts.sweep().attempt.timed,services.http.app.run(list)).tupled.guarantee(releaseBackground)
          (claimed,(sweptAfter,swept),served) = outcomes
          _ <- IO {
            assertEquals(claimed,Left(RuntimeFailure("admission-timeout")))
            assertEquals(swept,Left(RuntimeFailure("admission-timeout")))
            assert(sweptAfter>=limits.queueTimeout,sweptAfter.toString)
            assertEquals(served.status,Status.Ok)
          }
          releaseRequests <- held(3)(f => pool.transaction(f))
          refused <- services.http.app.run(list).flatMap(response => response.as[String].map((response,_))).guarantee(releaseRequests)
          _ <- IO {
            assertEquals((refused._1.status,refused._1.headers.get(CIString("Retry-After")).map(_.head.value)),(Status.ServiceUnavailable,Some("5")))
            assert(refused._2.toLowerCase.contains("unavailable"),refused._2)
          }
        yield () }
      }
    }.unsafeRunSync()
  }

  test("a saturated request admission answers a route of the account plane 503 with the plane's Retry-After: the account read and a sign-out of a live session, refused by the pool itself, and the session is live afterwards (owner decision Q373)") {
    BackendFixture.resource(true).use { f =>
      // The pool of the case above: 3 request connections, and a 1 s wait for one.
      val limits = f.config.database.limits.copy(maxConnections=8,queueTimeout=1.second)
      val origin = "http://127.0.0.1:47329"
      val config = f.config.copy(apiOrigin=ApiOrigin.parse(origin),port=47329,database=f.config.database.copy(limits=limits),
        databasePool=JdbcPoolSizing.partitioned(limits,None,None,0).toOption.get)
      def account(method: Method,path: String): Request[IO] = Request[IO](method,Uri.unsafeFromString("/api/account/v1" + path))
        .putHeaders(Header.Raw(CIString("Host"),"127.0.0.1:47329"))
      def json(r: Request[IO],body: String): Request[IO] =
        r.withEntity(body).putHeaders(Header.Raw(CIString("Content-Type"),"application/json"),Header.Raw(CIString("Origin"),origin))
      (JdbcDatabase.resource(config.database,config.databasePool),CredentialGate.resource,cats.effect.Resource.eval(Semaphore[IO](1L))).tupled.use { (pool,credentials,gate) =>
        CatsIOInjector().produceGet[RuntimeServices](new ModuleDef {
          include(ManurePlugin)
          make[Config].fromValue(config)
          make[ConfinedDirectory].fromValue(f.root)
          make[RootLease].fromValue(f.lease)
          make[JdbcDatabase].fromValue(pool)
          make[Option[EmbeddingService]].fromValue(None)
          make[Semaphore[IO]].fromValue(gate)
          make[CredentialGate].fromValue(credentials)
          make[ponygirls.auth.sso.SignInProviders[ponygirls.runtime.CheckedIO]].fromValue(AccountFixture.noProviders)
        },ponygirls.storage.Store.activation(ponygirls.storage.Store.Postgres) ++ ponygirls.storage.Files.activation(ponygirls.storage.Files.Filesystem)).use { services =>
          /** The status, the body and the Retry-After of an answer. */
          def answered(r: Request[IO]): IO[(Status,String,Option[String])] = services.http.app.run(r).flatMap(response =>
            response.as[String].map(body => (response.status,body,response.headers.get(CIString("Retry-After")).map(_.head.value))))
          for
            signedIn <- services.http.app.run(json(account(Method.POST,"/login"),"""{"login":"owner","password":"fixture-password"}"""))
            cookie = Header.Raw(CIString("Cookie"),signedIn.headers.get(CIString("Set-Cookie")).map(_.head.value.takeWhile(_ != ';')).getOrElse(""))
            read = account(Method.GET,"").putHeaders(cookie)
            out = json(account(Method.POST,"/logout"),"{}").putHeaders(cookie,Header.Raw(CIString("X-Account-Actor"),ponygirls.auth.AccountJson.actor(f.identity.userId)))
            releaseRequests <- held(3)(f => pool.transaction(f))
            refused <- (answered(read),answered(out)).tupled.guarantee(releaseRequests)
            after <- answered(read)
            _ <- IO {
              val unavailable = (Status.ServiceUnavailable,"""{"error":{"code":"unavailable","message":"unavailable"}}""",Some("5"))
              assertEquals(signedIn.status,Status.Ok)
              assertEquals(refused,(unavailable,unavailable))
              assertEquals(after._1,Status.Ok)
            }
          yield ()
        }
      }
    }.unsafeRunSync()
  }
