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
import ponygirls.retrieval.postgres.{ManifestAnnFixture,ManifestAnnIndex,ManifestVectorIndex,PostgresCandidatePolicy}
import ponygirls.runtime.StartFailure.StageFailure
import scala.util.Using

private[chronicle] object SearchSelectionCases extends munit.Assertions {
  val deadlineMs = 30000
  val shared: Json = Json.obj("index"->Json.fromString("shared"),"indexDeadlineMs"->Json.fromInt(deadlineMs))
  val legacy: Json = shared.mapObject(_.add("index",Json.fromString("legacy")))
  def selected(config: Json,search: Json): Json = config.mapObject(_.add("search",search))
  def withScan(search: Json,scan: String): Json = search.mapObject(_.add("indexScan",Json.fromString(scan)))

  def invoke(port: Int,token: String,tool: String,args: Json): Result =
    call(port,token,tool,args).fold(failure => fail(s"$tool refused: $failure"),identity)

  def call(port: Int,token: String,tool: String,args: Json): Either[Failure,Result] = {
    val rpc=Json.obj("jsonrpc"->Json.fromString("2.0"),"id"->Json.fromInt(1),"method"->Json.fromString("tools/call"),
      "params"->Json.obj("name"->Json.fromString(tool),"arguments"->args))
    val request=HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/mcp")).timeout(Duration.ofSeconds(10))
      .header("Authorization",s"Bearer $token").header("Content-Type","application/json").header("Accept","application/json, text/event-stream")
      .POST(HttpRequest.BodyPublishers.ofString(rpc.noSpaces)).build()
    val reply=Using.resource(HttpClient.newHttpClient())(_.send(request,HttpResponse.BodyHandlers.ofString()))
    assertEquals(reply.statusCode(),200,reply.body())
    val result=Wire.parse(reply.body()).hcursor.downField("result")
    val block=result.downField("content").downArray
    assertEquals(block.get[String]("type").toOption,Some("text"))
    val payload=Wire.parse(block.get[String]("text").toOption.get)
    if(result.get[Boolean]("isError").toOption.get) Left(Wire.decode(Failure.codecJson,payload))
    else Right(Wire.decode(Result.codecJson,payload))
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
  private def run(config: Config,search: Json): ConfigFile = ConfigFile.parse(selected(settings(config),search))
  private val exact=withScan(shared,"exact")
  private val approximate=withScan(shared,"approximate")

  private def startupRefusal(file: ConfigFile,workers: Boolean): StageFailure = {
    val result=Deferred[IO,Unit].flatMap { listening =>
      val logger=logstage.IzLogger(Log.Level.Info,List(new izumi.logstage.api.logger.LogSink {
        def flush(entry: Log.Entry): Unit =
          if(entry.message.template.parts.mkString.startsWith("chronicle listening address=")) listening.complete(()).void.unsafeRunSync()
      }))
      val graph=StoreModules.production.overriddenBy(new ModuleDef { make[logstage.IzLogger].fromValue(logger) })
      IO.race(Main.served(file,workers,EmbeddingIdentity.Watch.production,graph).attempt,listening.get)
    }.timeout(IdentityCases.bound).unsafeRunSync()
    result match {
      case Left(Left(error: StageFailure)) => error
      case Left(Left(error)) => fail(s"unclassified startup failure: $error")
      case Left(Right(code)) => fail(s"server succeeded unexpectedly: $code")
      case Right(()) => fail("server listened before rejecting the index")
    }
  }

  private def build(store: PostgresStore): Unit = store.db.transaction { c =>
    // Use the fixture's transaction; the production DDL has the same definition but runs concurrently.
    Sql.exec(c,ManifestAnnIndex.buildSql(store.config.embedding.dimensions).replace(" CONCURRENTLY",""))
    Sql.exec(c,ManifestAnnIndex.analyzeSql)
  }
  private def drop(store: PostgresStore): Unit = store.db.transaction { c =>
    Sql.exec(c,ManifestAnnIndex.dropSql(c,store.config.embedding.dimensions).replace(" CONCURRENTLY",""))
  }

  private def buildOld(store: PostgresStore): Unit = store.db.transaction { c =>
    Sql.exec(c,ManifestVectorIndex.createSql(store.config.embedding.dimensions))
  }

  private def dropOld(store: PostgresStore): Unit = store.db.transaction { c =>
    val index=ManifestVectorIndex.name(store.config.embedding.dimensions)
    Sql.one(c,"""SELECT pg_catalog.format('%I.%I',n.nspname,idx.relname) FROM pg_catalog.pg_index i
      JOIN pg_catalog.pg_class idx ON idx.oid=i.indexrelid
      JOIN pg_catalog.pg_namespace n ON n.oid=idx.relnamespace
      WHERE i.indrelid=pg_catalog.to_regclass('pony_retrieval_mf_pieces') AND idx.relname=?""",index)(_.getString(1))
      .foreach(qualified => Sql.exec(c,s"DROP INDEX IF EXISTS $qualified"))
  }

  private def pad(store: PostgresStore,session: UUID): Unit = {
    val ns=java.util.Base64.getUrlEncoder.withoutPadding().encodeToString(SessionProjection.piecesNamespace.getBytes(java.nio.charset.StandardCharsets.UTF_8))
    val pin=store.db.searchUnits.read((_,pieces,_) => pieces.manifestHead(session.toString).get.pin.id)
    val count=PostgresCandidatePolicy.exactScanChunks+1
    // One distant entry fans out across the padding; keep the real piece threshold without a second vector corpus.
    store.db.transaction { c =>
      val part=Sql.one(c,"SELECT part FROM pony_retrieval_mf_ranges WHERE namespace=? AND token=?",ns,pin)(_.getString(1)).get
      assertEquals(Sql.exec(c,s"""INSERT INTO pony_retrieval_mf_pieces(${ManifestAnnFixture.pieceColumns})
        SELECT namespace,part,i,rtrim(encode(convert_to('padding-'||i,'UTF8'),'base64'),'='),body,provenance,
          embedding,
          offered,segments,terms,frequencies,lex_keys,plain_starts,plain_places,parts_starts,parts_places
        FROM pony_retrieval_mf_pieces CROSS JOIN generate_series(1,?) i
        WHERE namespace=? AND part=? AND slot=0""",count-1,ns,part),count-1)
      ManifestAnnFixture.link(c,ns,pin,part,1,count-1,repeated=true)
      assertEquals(Sql.exec(c,"UPDATE pony_retrieval_mf_parts SET count=? WHERE namespace=? AND part=?",count,ns,part),1)
      assertEquals(Sql.exec(c,"UPDATE pony_retrieval_mf_ranges SET count=? WHERE namespace=? AND token=?",count,ns,pin),1)
      assertEquals(Sql.exec(c,"UPDATE pony_retrieval_mf_heads SET chunk_count=? WHERE namespace=? AND token=?",count,ns,pin),1)
      Sql.exec(c,ManifestAnnIndex.analyzeSql)
    }
  }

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

  for (workers <- List(true,false)) {
    val mode=if(workers) "serve" else "serve-standby"
    test(s"$mode requires the vector index only for approximate shared search") {
      val config=atFreePort(Fixtures.config())
      PostgresAdapter.database(config) { store =>
        def served(file: ConfigFile)(use: IdentityCases.Running => Unit): Unit =
          if(workers) IdentityCases.serving(file)(use) else IdentityCases.standby(file)(use)
        val token=IdentityCases.readToken(store.db,config,"a")
        buildOld(store)
        try {
          val refused=startupRefusal(run(config,approximate),workers)
          assertEquals(refused.stage,"search-index")
          val cause=refused.error.asInstanceOf[DomainError]
          assertEquals(cause.code,"config")
          assertEquals(cause.getCause,ManifestAnnIndex.NotReady(ManifestAnnIndex.State.Absent))
          List(exact,withScan(legacy,"exact"),withScan(legacy,"approximate")).foreach { selection =>
            served(run(config,selection))(server => assertEquals(hits(server.port,token,"tungsten"),Set.empty[UUID]))
          }
          build(store)
          try served(run(config,approximate))(server => assertEquals(hits(server.port,token,"tungsten"),Set.empty[UUID]))
          finally drop(store)
        } finally dropOld(store)
      }
    }
  }

  private val query="tungsten"
  private val smallProject="small-corpus"

  private final class SearchCorpus(val store: PostgresStore,val small: UUID,val padding: UUID,val privateNearest: UUID,token: String) {
    def standby[A](selection: Json)(use: IdentityCases.Running => A): A =
      IdentityCases.standby(run(store.config,selection))(use)

    private def search(server: IdentityCases.Running,mode: String,extra: (String,Json)*): Either[Failure,Result] =
      call(server.port,token,"search_sessions",Json.obj((List("query"->Json.fromString(query),"mode"->Json.fromString(mode))++extra)*))
    def answer(result: Either[Failure,Result]): SearchResult = result match {
      case Right(Result.Search(found)) => found
      case other => fail(s"expected Search, got $other")
    }
    // Never hydrate the padding: the Semantic page starts past the admitted sessions; Hybrid's independent
    // word leg gives the real matching publication both lexical and vector credit even if ANN misses it.
    def broadSemantic(server: IdentityCases.Running): Either[Failure,Result] = search(server,"semantic","offset"->Json.fromInt(2))
    def broadHybrid(server: IdentityCases.Running): Either[Failure,Result] = search(server,"hybrid","limit"->Json.fromInt(1))
    def broadAnswers(server: IdentityCases.Running): Int = {
      assertEquals(answer(broadSemantic(server)).hits,Nil)
      val hybrid=answer(broadHybrid(server))
      assertEquals(hybrid.hits.map(_.session.id),List(small))
      hybrid.total
    }
    def exactReads(server: IdentityCases.Running): List[SearchResult] = List(
      answer(search(server,"lexical")),
      answer(search(server,"semantic","sessionIds"->Json.arr(Json.fromString(small.toString),Json.fromString(padding.toString)),
        "limit"->Json.fromInt(1))),
      answer(search(server,"semantic","project"->Json.fromString(smallProject))))
  }

  private def withSearchCorpus(use: SearchCorpus => Unit): Unit =
    ProviderStub.resource.use { stub => IO.blocking {
      val config=atFreePort(stub.configure(Fixtures.config()))
      PostgresAdapter.database(config) { store =>
        def publish(owner: String,text: String,vector: List[Double],project: String): UUID = {
          val snapshot=Fixtures.snapshot()
          ManifestSearchAdapter.Postgres.publish(store,owner,snapshot.copy(metadata=snapshot.metadata.copy(project=Some(project))),
            List(Piece(text,Nil,vector))).sessionId
        }
        val small=publish("a",query,List(0d,1d,0d),smallProject)
        val padding=publish("a","distant",List(-1d,0d,0d),"padding")
        val privateNearest=publish("b",s"$query $query $query",ProblemPublicationFixtures.vector,"private")
        val token=IdentityCases.readToken(store.db,config,"a")
        use(new SearchCorpus(store,small,padding,privateNearest,token))
      }
    }}.unsafeRunSync()

  test("approximate shared search gates broad vector reads as the live corpus crosses the threshold") {
    withSearchCorpus { corpus =>
      import corpus.*
      val baseline=standby(exact) { server => broadAnswers(server); exactReads(server) }
      baseline.foreach(result => assertEquals(result.hits.map(_.session.id),List(small)))
      build(store)
      try standby(approximate) { server =>
        broadAnswers(server)
        // Cross the threshold on the same server. Bulk-build HNSW instead of maintaining it on each insert.
        drop(store)
        pad(store,padding)
        buildOld(store)
        build(store)
        val deniedTotal=broadAnswers(server)
        // Both real pieces enter via the word leg when admitted, regardless of ANN recall. Check the distinct
        // session total too: a leak from the vector leg alone could otherwise be hidden by the one-hit page.
        ManifestSearchAdapter.share(store,"b","a")
        val granted=try answer(broadHybrid(server)) finally ManifestSearchAdapter.revoke(store,"b","a")
        assertEquals(granted.hits.map(_.session.id),List(privateNearest))
        assertEquals(granted.total,deniedTotal+1)
        assertEquals(broadAnswers(server),deniedTotal)
        drop(store)
        val generic=Mcp.failure(new IllegalStateException("synthetic internal fault"))
        List(broadSemantic(server),broadHybrid(server)).foreach {
          case Left(failure) =>
            assertEquals(failure.code,"unavailable")
            assertNotEquals(failure,generic)
          case other => fail(s"a broad read without the required vector index answered $other")
        }
        assertEquals(exactReads(server),baseline)
      } finally {
        drop(store)
        dropOld(store)
      }
    }
  }

  test("exact shared search answers broad vector reads above the threshold without the index") {
    withSearchCorpus { corpus =>
      pad(corpus.store,corpus.padding)
      corpus.standby(exact) { server => corpus.broadAnswers(server); () }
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
        val refused=startupRefusal(ConfigFile.parse(content),false)
        assertEquals(refused.stage,"migrate")
        val cause=refused.error.asInstanceOf[DomainError]
        assertEquals(cause.code,"config")
        assert(!cause.getCause.isInstanceOf[ManifestAnnIndex.NotReady])
      } finally store.db.transaction(c => Sql.exec(c,"UPDATE pony_retrieval_lex_rules SET name=? WHERE namespace=?",old,namespace))
      val token=IdentityCases.readToken(store.db,config,"a")
      IdentityCases.standby(ConfigFile.parse(content)) { running =>
        assertEquals(hits(running.port,token,"tungsten"),Set.empty[UUID])
      }
    }
  }
}
