package chronicle

import cats.effect.{Deferred,IO}
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import chronicle.plugins.StoreModules
import distage.*
import izumi.distage.model.plan.Roots
import izumi.logstage.api.Log
import org.http4s.{Header,HttpApp,Method,Request,Status,Uri}
import org.http4s.client.Client
import org.http4s.ember.client.EmberClientBuilder
import org.typelevel.ci.CIString
import ponygirls.storage.Store
import scala.util.Using

final class StoreProcessTest extends munit.FunSuite {
  private val graph=StoreModules.production ++ MemoryStoreModule

  test("the serving graph plans under each choice without producing either store") {
    val config=Fixtures.config()
    val input=Main.servingGraph(graph,config,Client.fromHttpApp[IO](HttpApp.notFound[IO]),ModelFixtures.declared(config))
    def planned(choice: Store.AxisChoiceDef): Set[DIKey] =
      ChronicleInjector().plan(PlannerInput(input,Roots(DIKey[RuntimeServices]),Store.activation(choice))).fold(problem => fail(problem.toString),_.keys.toSet)
    val database=DIKey[Database]
    val memory=DIKey[chronicle.storage.memory.MemoryStorage]
    val postgres=planned(Store.Postgres)
    val inMemory=planned(Store.Memory)
    assertEquals(postgres.intersect(Set(database,memory,DIKey[ServingModels])),Set(database,DIKey[ServingModels]))
    assertEquals(inMemory.intersect(Set(database,memory,DIKey[ServingModels])),Set(memory))
  }

  test("the memory process signs in a declared user over HTTP and answers the archive list") {
    val port=ModelsMountCases.freePort()
    val config=Fixtures.config().copy(listenPort=port,allowedOrigin=s"http://127.0.0.1:$port",jdbcUrl="jdbc:postgresql://127.0.0.1:1/unused")
    val file=IdentityCases.declaredFile(config)
    Deferred[IO,Unit].flatMap { listening =>
      val logger=logstage.IzLogger(Log.Level.Info,List(new izumi.logstage.api.logger.LogSink {
        def flush(entry: Log.Entry): Unit =
          if(entry.message.template.parts.mkString.startsWith("chronicle listening address=")) listening.complete(()).void.unsafeRunSync()
      }))
      val module=graph.overriddenBy(new ModuleDef { make[logstage.IzLogger].fromValue(logger) })
      val serve=Main.served(file,false,EmbeddingIdentity.Watch.production,module,Store.activation(Store.Memory))
      val requests=EmberClientBuilder.default[IO].build.use { client =>
        val login=Request[IO](Method.POST,Uri.unsafeFromString(config.allowedOrigin+"/api/login"))
          .withEntity(Wire.encode(LoginRequest.codecJson,LoginRequest("a","synthetic")).noSpaces)
          .putHeaders(Header.Raw(CIString("Origin"),config.allowedOrigin),Header.Raw(CIString("Content-Type"),"application/json"))
        client.run(login).use { response => IO {
          assertEquals(response.status,Status.Ok)
          val cookie=response.cookies.find(_.name==config.sessionCookieName).getOrElse(fail("the server did not issue a session cookie"))
          cookie.content
        }}.flatMap { cookie => IO.blocking {
          Using.resource(new ModelsMountCases.BrowserSocket(port,config,cookie)) { browser =>
            assert(browser.request(Operation.Hello(List(Wire.versions.current))).isInstanceOf[Result.Hello])
            val query=ArchiveQuery("mode:lexical",ArchiveSort.Title,SortDirection.Asc,None,10,false)
            browser.request(Operation.Archive(query)) match {
              case Result.Archive(page) => assertEquals(page.rows,Nil)
              case other => fail(s"expected an empty archive, got $other")
            }
          }
        }}
      }
      IO.race(serve,listening.get *> requests).flatMap {
        case Right(()) => IO.unit
        case Left(code) => IO.raiseError(new AssertionError(s"the process ended before answering: $code"))
      }
    }.unsafeToFuture()
  }
}
