package haystack.auth

import cats.effect.IO
import haystack.api
import haystack.http.{ServerUnderTest,Wire}
import haystack.storage.{ContractSuite,ClickHouseStorageAdapter,MemoryStorageAdapter,PostgresStorageAdapter,StorageAdapter}
import org.http4s.{Header,Method,Request,Status,Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString

/** Actual current generated request/response through HTTP routes, over each
  * storage. Boundary failures must not acquire suggestions.
  */
abstract class QueryRequestHttpContract(adapter:StorageAdapter) extends ContractSuite {
  import AuthFixtures.*
  private def check(name:String)(body: =>Any)(implicit location:munit.Location):Unit=test(name+" ["+adapter.label+"]")(body)
  private def request(query:String,caret:Int,path:String="complete",expected:Status,code:Option[String]=None):Unit=directory { dir=>
    val auth=Auth.load(config(dir));run(adapter.store.use { store=>for{
      server<-ServerUnderTest.start(store,auth,imperative)
      http=server.http
      ws<-WebSocketBuilder2[IO]
      route=if(path=="complete")"/api/v1/complete"else"/api/v1/query/analyze"
      input=Request[IO](Method.POST,Uri.unsafeFromString(route)).withEntity(Wire.encode(api.QueryRequest.codecJson,api.QueryRequest(query,caret)).noSpaces).putHeaders(Header.Raw(CIString("Host"),"ts.test:8445"),Header.Raw(CIString("Authorization"),"Bearer "+AliceToken),Header.Raw(CIString("Content-Type"),"application/json"))
      response<-http.routes(ws).orNotFound(input)
      body<-response.as[String]
      _=assertEquals(response.status,expected)
      _=code.foreach { category=>val failure=Wire.decode(api.Failure.codecJson,Wire.parse(body.getBytes(java.nio.charset.StandardCharsets.UTF_8)));assertEquals(failure.code,category) }
    }yield()})
  }
  check("completion rejects4097 UTF16 query units even when caret only requests its short prefix") { request("sta"+" "*4094,3,expected=Status.BadRequest,code=Some("invalid-query")) }
  check("completion rejects UTF16 caret between a supplementary scalar's surrogate halves") { request("a😀b",2,expected=Status.BadRequest,code=Some("bad-envelope")) }
  check("completion accepts exactly4096 UTF16 units") { request(" "*4093+"sta",4096,expected=Status.Ok) }
  check("completion accepts scalar-safe caret before a supplementary scalar") { request("sta 😀",4,expected=Status.Ok) }
  check("completion accepts scalar-safe caret after a supplementary scalar") { request("😀 sta",6,expected=Status.Ok) }
}
class MemoryQueryRequestHttpTest extends QueryRequestHttpContract(MemoryStorageAdapter)
class PostgresQueryRequestHttpTest extends QueryRequestHttpContract(PostgresStorageAdapter)
class ClickHouseQueryRequestHttpTest extends QueryRequestHttpContract(ClickHouseStorageAdapter)
