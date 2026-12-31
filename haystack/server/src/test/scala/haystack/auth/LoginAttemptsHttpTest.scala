package haystack.auth

import cats.effect.IO
import cats.syntax.all.*
import com.comcast.ip4s.{IpAddress,Port,SocketAddress}
import haystack.http.{ApiClient,ServerUnderTest}
import ponygirls.auth.http4s.AccountFrames
import haystack.storage.{ContractSuite,ClickHouseStorageAdapter,MemoryStorageAdapter,PostgresStorageAdapter,StorageAdapter}
import java.time.{Clock,Duration,Instant,ZoneId,ZoneOffset}
import org.http4s.{Header,Method,Request,Response,Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import ponygirls.auth.{IndexingPolicy,PasswordHasher,Secrets}

/** Communication through the production routes, their request log included, over each storage: the per-client
  * window of password sign-in attempts with accounts from the configuration only, on a controlled clock. The store is
  * a counted one (`StorageAdapter.counted`): the transactions begun, committed and rolled back, and every call the
  * backend can count below the ports (in PostgreSQL the connections opened and every call made on one). It observes
  * the store, not the password verifier: that a refused attempt verifies no password is the shared plane's case,
  * which counts verifications. */
abstract class LoginAttemptsHttpContract(adapter:StorageAdapter) extends ContractSuite {
  import AuthFixtures.*

  private final class MovableClock(var now:Instant) extends Clock {
    def getZone:ZoneId=ZoneOffset.UTC
    override def withZone(zone:ZoneId):Clock=this
    def instant():Instant=now
    def advance(by:Duration):Unit=now=now.plus(by)
  }
  /** The local reverse proxy: a loopback peer that names its client as the right-most `X-Forwarded-For` element. */
  private val Proxied=Request.Connection(SocketAddress(IpAddress.fromString("127.0.0.1").get,Port.fromInt(8445).get),
    SocketAddress(IpAddress.fromString("127.0.0.1").get,Port.fromInt(50000).get),secure=false)
  private def signIn(client:String,password:String):Request[IO]=signIn("/api/account/v1/login",client,password)
  private def signIn(path:String,client:String,password:String):Request[IO]=
    Request[IO](Method.POST,Uri.unsafeFromString(path)).withEntity(AccountFrames.bytes("POST","/api/account/v1/login",s"""{"login":"alice","password":"$password"}"""))
      .putHeaders(Header.Raw(CIString("Host"),"ts.test:8445"),Header.Raw(CIString("Origin"),Secure),ApiClient.accept,ApiClient.contentType,
        Header.Raw(CIString("X-Forwarded-For"),s"203.0.113.250, $client")).withAttribute(Request.Keys.ConnectionInfo,Proxied)
  /** With a well-formed session cookie that names no session. */
  private def withStaleSession(request:Request[IO]):Request[IO]=request.putHeaders(Header.Raw(CIString("Cookie"),"__Host-haystack="+Secrets.generate()))
  /** What `io` printed to standard output, the request log's lines among it. */
  private def printed[A](io:IO[A]):IO[(A,Vector[String])]=IO.defer {
    val buffer=new java.io.ByteArrayOutputStream
    val previous=System.out
    IO(System.setOut(new java.io.PrintStream(buffer,true,"UTF-8"))) *> io.guarantee(IO(System.setOut(previous)))
      .map(_->buffer.toString("UTF-8").linesIterator.toVector)
  }
  private def retryAfter(response:Response[IO]):Option[String]=response.headers.get(CIString("Retry-After")).map(_.head.value)
  private val WrongPassword="synthetic-wrong-password"

  test("with accounts from the configuration only, a client's ten wrong passwords in a minute each run two sign-in transactions that roll back; "+
      "the eleventh, with a stale session cookie, is 429 with Retry-After and makes no call of the store, its request log line included, "+
      "also under a percent-encoded spelling of the path; another client behind the same proxy is admitted, and its later failed "+
      "sign-in with its session is logged with its account; the first client again after the window ["+adapter.label+"]") { directory { dir=>
    val auth=Auth.load(passwordConfig(dir))
    val clock=new MovableClock(Instant.parse("2026-11-27T12:00:00Z"))
    run(adapter.counted.use { (store,counted)=>ImperativeRuntime.resource(clock,PasswordHasher.Pbkdf2).use { runtime=>for{
        server<-ServerUnderTest.start(store,auth,()=>auth,runtime,IndexingPolicy.defaults,None)
        http=server.http
        ws<-WebSocketBuilder2[IO]
        send=(request:Request[IO])=>http.routes(ws).orNotFound(request).flatMap(response=>AccountFrames.result(request,response).as(response))
        wrong<-(1 to 10).toVector.traverse(_=>counted.flatMap(before=>
          send(signIn("198.51.100.7",WrongPassword)).flatMap(response=>counted.map(after=>(response.status.code,after.zip(before).map(_-_).takeRight(3))))))
        // A sign-in is two transactions (owner decision Q266: no password is verified while one is open): the one that
        // ends for want of the password's verification, and the one that finds it made and refuses. Neither commits.
        _=assertEquals(wrong.distinct,Vector((401,Vector(2,0,2))))
        _=clock.advance(Duration.ofSeconds(20))
        before<-counted
        refused<-send(withStaleSession(signIn("198.51.100.7",WrongPassword)))
        afterRefused<-counted
        _=assertEquals((refused.status.code,retryAfter(refused),afterRefused),(429,Some("40"),before))
        encoded<-send(withStaleSession(signIn("/api/account/v1/%6Cogin","198.51.100.7",WrongPassword)))
        afterEncoded<-counted
        _=assertEquals((encoded.status.code,retryAfter(encoded),afterEncoded),(429,Some("40"),before))
        other<-send(signIn("198.51.100.8",AlicePassword))
        _=assertEquals(other.status.code,200)
        session=other.headers.get(CIString("Set-Cookie")).map(_.head.value).getOrElse(fail("session cookie expected")).takeWhile(_!=';')
        (failed,lines)<-printed(send(signIn("198.51.100.9",WrongPassword).putHeaders(Header.Raw(CIString("Cookie"),session))))
        logged=lines.flatMap(line=>io.circe.parser.parse(line).toOption).filter(_.hcursor.get[String]("requestId").isRight)
          .map(json=>(json.hcursor.get[Int]("status").toOption,json.hcursor.get[String]("userId").toOption,json.hcursor.get[String]("tokenId").toOption.exists(_.nonEmpty)))
        _=assertEquals((failed.status.code,logged),(401,Vector((Some(401),Some("alice"),true))))
        stillRefused<-send(signIn("198.51.100.7",AlicePassword))
        _=assertEquals((stillRefused.status.code,retryAfter(stillRefused)),(429,Some("40")))
        _=clock.advance(Duration.ofSeconds(40))
        again<-send(signIn("198.51.100.7",AlicePassword))
      }yield assertEquals(again.status.code,200)}})
  }}
}
class MemoryLoginAttemptsHttpTest extends LoginAttemptsHttpContract(MemoryStorageAdapter)
class PostgresLoginAttemptsHttpTest extends LoginAttemptsHttpContract(PostgresStorageAdapter)
class ClickHouseLoginAttemptsHttpTest extends LoginAttemptsHttpContract(ClickHouseStorageAdapter)
