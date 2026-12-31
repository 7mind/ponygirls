package chronicle
import chronicle.api.*
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import distage.*
import org.http4s.{Http as _,Message as _,*}
import org.http4s.ember.client.EmberClientBuilder
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import java.util.UUID
import ponygirls.wire.Ueba

class CollectorProgressHttpTest extends munit.FunSuite {
  test("BG GoodCommunication: production routes enforce ingest bearer, separate 64KiB cap and owner-filtered Read status") {
    if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped") }
    val c=Fixtures.config().copy(maxBodyBytes=256*1024*1024)
    EmberClientBuilder.default[IO].build.use { client =>
      val module=new ModuleDef { include(PostgresTestGraph.module); make[Config].fromValue(c); make[EmbeddingIdentity].fromValue(ModelFixtures.declared(c)); make[org.http4s.client.Client[IO]].fromValue(client) }
      PostgresTestGraph.produce[PostgresTestServices](module).use { s => for {
        _ <- IO.blocking { s.database.initialize(); s.database.transaction(x => { Sql.exec(x,"TRUNCATE ch_collector_progress,ponygirls_account_tokens,ch_mutations CASCADE"); Sql.exec(x,"UPDATE ch_owner_targets SET profile=?,epoch=0",c.profile); () }) }
        ws <- WebSocketBuilder2[IO]
        _ <- s.http.accountPlane.use(plane => IO.defer {
          val auth=new Auth(s.database,c)
          val (_,cookie)=Fixtures.signIn(auth,LoginRequest("a","synthetic")); val owner=auth.browser(cookie)
          def token(scopes: List[Scope]): String=auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.MintToken("test",scopes))).asInstanceOf[Result.Token].result.secret.get
          val ingest=token(List(Scope.Ingest)); val read=token(List(Scope.Read))
          val report=CollectorProgressUpdate("test-collector",1,UUID.randomUUID(),CollectorPhase.Idle,"2026-10-26T00:00:00Z",CollectorCounters(1,1,0,0,0,0,1,0,0,0,0,0,123L),123L,123L,None,None)
          val payload=Ueba.encode(CollectorProgressUpdate.codecUeba,report)
          // Compact DTOs have no padding. Reach the transport cap with a validly framed, overlong domain field.
          def sized(n: Int): Array[Byte] = {
            def frame(id: Int) = Ueba.encode(CollectorProgressUpdate.codecUeba,report.copy(collectorId="a"*id))
            val result=frame(n-(frame(32768).length-32768))
            assertEquals(result.length,n)
            result
          }
          val app=s.http.routes(ws,plane).orNotFound
          def request(secret: String,body: Array[Byte]): Request[IO]=Request[IO](Method.POST,Uri.unsafeFromString("/api/collector/progress")).withEntity(body).putHeaders(UebaClient.accept,UebaClient.content,Header.Raw(CIString("Authorization"),s"Bearer $secret"))
          def expect(req: Request[IO],status: Status): IO[Unit]=app(req).flatMap(r => r.body.compile.drain.map(_ => assertEquals(r.status,status)))
          for {
            ok <- app(request(ingest,payload))
            ack <- ok.body.compile.to(Array)
            _ <- IO { assertEquals(ok.status,Status.Ok); assertEquals(UebaClient.decode(CollectorProgressAck.codecUeba,ack),CollectorProgressAck(1,true)) }
            login=Ueba.encode(LoginRequest.codecUeba,LoginRequest("a","synthetic"))
            loginRequest=Request[IO](Method.POST,Uri.unsafeFromString("/api/login")).withEntity(login.padTo(16385,0.toByte)).putHeaders(UebaClient.accept,UebaClient.content,Header.Raw(CIString("Origin"),c.allowedOrigin))
            _ <- expect(loginRequest,Status.PayloadTooLarge)
            _ <- expect(loginRequest.withBodyStream(fs2.Stream.emits(Array.fill[Byte](16385)(32)).covary[IO]),Status.PayloadTooLarge)
            loginNoRead=loginRequest.withBodyStream(fs2.Stream.raiseError[IO](new Exception("body must not be read"))).putHeaders(Header.Raw(CIString("Content-Length"),"16385"))
            _ <- expect(loginNoRead,Status.PayloadTooLarge)
            rpc="""{"jsonrpc":"2.0","id":1,"method":"ping"}"""
            mcpRequest=Request[IO](Method.POST,Uri.unsafeFromString("/mcp")).withEntity(" "*(65537-rpc.length)+rpc).putHeaders(Header.Raw(CIString("Authorization"),s"Bearer $read"),Header.Raw(CIString("Accept"),"application/json, text/event-stream"),Header.Raw(CIString("Content-Type"),"application/json"))
            _ <- expect(mcpRequest,Status.PayloadTooLarge)
            _ <- expect(mcpRequest.withBodyStream(fs2.Stream.emits(Array.fill[Byte](65537)(32)).covary[IO]),Status.PayloadTooLarge)
            original=Fixtures.snapshot()
            snapshot=Ueba.encode(IngestRequest.codecUeba,original.copy(messages=original.messages.map(_.copy(text="x"*(9*1024*1024)))))
            ingestRequest=request(ingest,snapshot).withUri(Uri.unsafeFromString("/api/ingest"))
            _ <- expect(ingestRequest,Status.Ok)
            _ <- expect(request(read,payload),Status.Forbidden)
            _ <- expect(request(read,payload).withBodyStream(fs2.Stream.raiseError[IO](new Exception("body must not be read"))),Status.Forbidden)
            _ <- expect(request(ingest,payload).putHeaders(Header.Raw(CIString("Cookie"),s"chronicle_session=$cookie")),Status.Forbidden)
            _ <- expect(request(ingest,payload).withUri(Uri.unsafeFromString("/api/collector/progress?token=forbidden")),Status.BadRequest)
            _ <- expect(request(ingest,payload).putHeaders(Header.Raw(CIString("Origin"),"https://wrong.invalid")),Status.Forbidden)
            boundary <- app(request(ingest,sized(65536)))
            rejected <- boundary.body.compile.to(Array)
            _ = assertEquals((boundary.status,UebaClient.decode(Failure.codecUeba,rejected).code),(Status.BadRequest,"invalid"))
            _ <- expect(request(ingest,sized(65537)),Status.PayloadTooLarge)
            streamed=request(ingest,Array.emptyByteArray).withBodyStream(fs2.Stream.emits(Array.fill[Byte](65537)(32)).covary[IO])
            _ <- expect(streamed,Status.PayloadTooLarge)
            reader <- IO.blocking(auth.bearer(read))
            own <- s.collectors.status(reader).rethrow
            other <- s.collectors.status(owner.copy(user=owner.user.copy(id="b"))).rethrow
            _ = assertEquals(own.collectors.head.report,report)
            _ = assertEquals(other.collectors,Nil)
          } yield ()
        })
      } yield () }
    }.unsafeRunSync()
  }
}
