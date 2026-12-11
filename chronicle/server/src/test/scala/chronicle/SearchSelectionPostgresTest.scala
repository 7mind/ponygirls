package chronicle

import cats.effect.{Deferred,IO}
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import chronicle.plugins.StoreModules
import distage.*
import io.circe.Json
import izumi.logstage.api.Log
import java.net.URI
import java.net.http.{HttpClient,HttpRequest,HttpResponse}
import java.time.Duration
import java.util.UUID
import scala.util.Using

private[chronicle] object SearchSelectionCases extends munit.Assertions {
  val deadlineMs = 30000
  val shared: Json = Json.obj("index"->Json.fromString("shared"),"indexDeadlineMs"->Json.fromInt(deadlineMs))
  val legacy: Json = shared.mapObject(_.add("index",Json.fromString("legacy")))
  def selected(config: Json,search: Json): Json = config.mapObject(_.add("search",search))

  def invoke(port: Int,token: String,tool: String,args: Json): Result = {
    val rpc=Json.obj("jsonrpc"->Json.fromString("2.0"),"id"->Json.fromInt(1),"method"->Json.fromString("tools/call"),
      "params"->Json.obj("name"->Json.fromString(tool),"arguments"->args))
    val request=HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/mcp")).timeout(Duration.ofSeconds(10))
      .header("Authorization",s"Bearer $token").header("Content-Type","application/json").header("Accept","application/json, text/event-stream")
      .POST(HttpRequest.BodyPublishers.ofString(rpc.noSpaces)).build()
    val reply=Using.resource(HttpClient.newHttpClient())(_.send(request,HttpResponse.BodyHandlers.ofString()))
    assertEquals(reply.statusCode(),200,reply.body())
    val result=Wire.parse(reply.body()).hcursor.downField("result")
    assertEquals(result.get[Boolean]("isError").toOption,Some(false),reply.body())
    val block=result.downField("content").downArray
    assertEquals(block.get[String]("type").toOption,Some("text"))
    Wire.decode(Result.codecJson,Wire.parse(block.get[String]("text").toOption.get))
  }
  def hits(port: Int,token: String,query: String): Set[UUID] =
    invoke(port,token,"search_sessions",Json.obj("query"->Json.fromString(query),"mode"->Json.fromString("lexical"))) match {
      case Result.Search(found) =>
        assertEquals(found.countScope,SearchCountScope.ExactMatches)
        assertEquals(found.total,found.hits.size)
        found.hits.map(_.session.id).toSet
      case other => fail(s"expected Search, got $other")
    }
  def values(port: Int,token: String,project: String,tag: String): Unit = {
    val listed=invoke(port,token,"list_facets",Json.obj("project"->Json.fromString(project)))
    listed match {
      case Result.Facets(found) =>
        assertEquals(found.projects,List(Facet(project,1)))
        assert(found.tags.contains(Facet(tag,1)))
      case other => fail(s"expected Facets, got $other")
    }
    assertEquals(invoke(port,token,"search_tags",Json.obj("query"->Json.fromString(tag))),Result.Facets(FacetsResult(Nil,Nil,List(Facet(tag,1)))))
  }
  def atFreePort(config: Config): Config = {
    val port=ModelsMountCases.freePort()
    config.copy(listenPort=port,allowedOrigin=s"http://127.0.0.1:$port")
  }
}

final class SearchSelectionPostgresTest extends munit.FunSuite {
  import SearchSelectionCases.*
  import ManifestSearchAdapter.{Piece,chunks,namedPieces}
  private def settings(config: Config): Json = IdentityCases.json(config,IdentityCases.declared(config))

  test("PostgreSQL switches the served search corpus without changing MCP result shapes") {
    val config=atFreePort(Fixtures.config())
    PostgresAdapter.database(config) { store =>
      val query="tungsten"
      val vector=ProblemPublicationFixtures.vector
      val project="search-selection"
      val tag="selection-tag"
      val snapshot=Fixtures.snapshot()
      val held=ManifestSearchAdapter.Postgres.publish(store,"a",snapshot.copy(metadata=snapshot.metadata.copy(project=Some(project))),List(Piece(query,List(tag),vector)))
      val omittedPieces=List(Piece(query,Nil,vector),Piece(s"second $query",Nil,vector))
      val omitted=store.archive.ingest("a",namedPieces(Fixtures.snapshot(),omittedPieces.map(_.text)))
      val claim=store.archive.claim(Set(store.config.profile),ClaimScope.Owner("a"),300).get
      assertEquals(claim.sessionId,omitted.sessionId)
      assert(ManifestSearchAdapter.Postgres.publishWithLimit(store,claim,chunks(claim,omittedPieces),1))
      val token=IdentityCases.readToken(store.db,config,"a")
      IdentityCases.standby(ConfigFile.parse(selected(settings(config),legacy))) { running =>
        assertEquals(hits(running.port,token,query),Set(held.sessionId,omitted.sessionId))
        values(running.port,token,project,tag)
      }
      IdentityCases.standby(ConfigFile.parse(selected(settings(config),shared))) { running =>
        assertEquals(hits(running.port,token,query),Set(held.sessionId))
        values(running.port,token,project,tag)
      }
    }
  }

  test("shared PostgreSQL does not listen with an incompatible pieces namespace and serves once restored") {
    val config=atFreePort(Fixtures.config())
    PostgresAdapter.database(config) { store =>
      val namespace=java.util.Base64.getUrlEncoder.withoutPadding().encodeToString(SessionProjection.piecesNamespace.getBytes(java.nio.charset.StandardCharsets.UTF_8))
      val old=store.db.transaction { c =>
        val previous=Sql.one(c,"SELECT name FROM pony_retrieval_lex_rules WHERE namespace=?",namespace)(_.getString(1)).get
        Sql.exec(c,"UPDATE pony_retrieval_lex_rules SET name=? WHERE namespace=?","incompatible-test-rule",namespace)
        previous
      }
      val content=selected(settings(config),shared)
      try {
        val result=Deferred[IO,Unit].flatMap { listening =>
          val logger=logstage.IzLogger(Log.Level.Info,List(new izumi.logstage.api.logger.LogSink {
            def flush(entry: Log.Entry): Unit =
              if(entry.message.template.parts.mkString.startsWith("chronicle listening address=")) listening.complete(()).void.unsafeRunSync()
          }))
          val graph=StoreModules.production.overriddenBy(new ModuleDef { make[logstage.IzLogger].fromValue(logger) })
          val serve=Main.served(ConfigFile.parse(content),false,EmbeddingIdentity.Watch.production,graph)
          IO.race(serve.attempt,listening.get)
        }.timeout(IdentityCases.bound).unsafeRunSync()
        val diagnostic=result match {
          case Left(Left(error)) => Main.failureLine(error)
          case Left(Right(code)) => fail(s"server succeeded unexpectedly: $code")
          case Right(()) => fail("server listened on an incompatible pieces namespace")
        }
        assert(diagnostic.contains("stage=migrate code=config"),diagnostic)
        assert(diagnostic.contains("lexical rule missing or incompatible in namespace chronicle-pieces"),diagnostic)
      } finally store.db.transaction(c => Sql.exec(c,"UPDATE pony_retrieval_lex_rules SET name=? WHERE namespace=?",old,namespace))
      val token=IdentityCases.readToken(store.db,config,"a")
      IdentityCases.standby(ConfigFile.parse(content)) { running =>
        assertEquals(hits(running.port,token,"tungsten"),Set.empty[UUID])
      }
    }
  }
}
