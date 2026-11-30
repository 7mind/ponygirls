package haystack.auth

import cats.effect.IO
import cats.syntax.all.*
import com.comcast.ip4s.{IpAddress,Port,SocketAddress}
import haystack.application.ItemService
import haystack.http.{Http,LiveHub}
import haystack.retrieval.{HaystackRetrieval,ProjectionPolicy}
import haystack.storage.{ContractSuite,TestSupport}
import haystack.storage.postgres.{Migrations,PostgresItemRepository,PostgresStorage}
import java.lang.reflect.{InvocationTargetException,Method as JavaMethod,Proxy}
import java.sql.{Connection,Driver,DriverManager}
import java.time.{Clock,Duration,Instant,ZoneId,ZoneOffset}
import java.util.Properties
import java.util.concurrent.atomic.AtomicInteger
import org.http4s.{Header,Method,Request,Response,Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import ponygirls.auth.{PasswordHasher,Secrets}
import ponygirls.retrieval.postgres.PostgresRetrieval
import scala.jdk.CollectionConverters.*

/** Communication through the production routes, their request log included, and an owned PostgreSQL: the per-client
  * window of password sign-in attempts with accounts from the configuration only, on a controlled clock. A JDBC driver
  * registered ahead of PostgreSQL's for the test observes what the pool's connections do: how many connections it
  * opens, the transactions begun (`setAutoCommit(false)`), committed and rolled back, and every call made on a
  * connection. It observes the database, not the password verifier: that a refused attempt verifies no password is
  * the shared plane's case, which counts verifications. */
class LoginAttemptsHttpTest extends ContractSuite {
  import AuthFixtures.*

  private final class MovableClock(var now:Instant) extends Clock {
    def getZone:ZoneId=ZoneOffset.UTC
    override def withZone(zone:ZoneId):Clock=this
    def instant():Instant=now
    def advance(by:Duration):Unit=now=now.plus(by)
  }
  /** Counts what the connections it opens do. */
  private final class JdbcCounter extends Driver {
    private val postgres=new org.postgresql.Driver
    val connections=new AtomicInteger
    val calls=new AtomicInteger
    val begun=new AtomicInteger
    val commits=new AtomicInteger
    val rollbacks=new AtomicInteger
    private def counted(connection:Connection):Connection=classOf[Connection].cast(Proxy.newProxyInstance(getClass.getClassLoader,
      Array[Class[?]](classOf[Connection]),(_,method:JavaMethod,args:Array[AnyRef])=>{
        calls.incrementAndGet()
        val none=args==null || args.isEmpty
        method.getName match {
          case "setAutoCommit" if !none && args(0)==java.lang.Boolean.FALSE=>begun.incrementAndGet()
          case "commit" if none=>commits.incrementAndGet()
          case "rollback" if none=>rollbacks.incrementAndGet()
          case _=>()
        }
        try method.invoke(connection,(if(none)Array.empty[AnyRef] else args)*) catch { case failure:InvocationTargetException=>throw failure.getCause }
      }))
    /** Everything counted so far. */
    def snapshot:Vector[Int]=Vector(connections.get,calls.get,begun.get,commits.get,rollbacks.get)
    def connect(url:String,info:Properties):Connection=Option(postgres.connect(url,info)).map { opened=>connections.incrementAndGet(); counted(opened) }.orNull
    def acceptsURL(url:String):Boolean=postgres.acceptsURL(url)
    def getPropertyInfo(url:String,info:Properties):Array[java.sql.DriverPropertyInfo]=postgres.getPropertyInfo(url,info)
    def getMajorVersion:Int=postgres.getMajorVersion
    def getMinorVersion:Int=postgres.getMinorVersion
    def jdbcCompliant:Boolean=postgres.jdbcCompliant
    def getParentLogger:java.util.logging.Logger=postgres.getParentLogger
  }
  private def counting[A](body:JdbcCounter=>A):A={
    val counter=new JdbcCounter
    val registered=DriverManager.getDrivers.asScala.toVector.filter(_.isInstanceOf[org.postgresql.Driver])
    registered.foreach(DriverManager.deregisterDriver)
    DriverManager.registerDriver(counter)
    registered.foreach(DriverManager.registerDriver)
    try body(counter) finally DriverManager.deregisterDriver(counter)
  }
  /** The local reverse proxy: a loopback peer that names its client as the right-most `X-Forwarded-For` element. */
  private val Proxied=Request.Connection(SocketAddress(IpAddress.fromString("127.0.0.1").get,Port.fromInt(8445).get),
    SocketAddress(IpAddress.fromString("127.0.0.1").get,Port.fromInt(50000).get),secure=false)
  private def signIn(client:String,password:String):Request[IO]=signIn("/api/account/v1/login",client,password)
  private def signIn(path:String,client:String,password:String):Request[IO]=
    Request[IO](Method.POST,Uri.unsafeFromString(path)).withEntity(s"""{"login":"alice","password":"$password"}""")
      .putHeaders(Header.Raw(CIString("Host"),"ts.test:8445"),Header.Raw(CIString("Origin"),Secure),Header.Raw(CIString("Content-Type"),"application/json"),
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

  test("with accounts from the configuration only, a client's ten wrong passwords in a minute each run one sign-in transaction that rolls back; "+
      "the eleventh, with a stale session cookie, is 429 with Retry-After and makes no database call, its request log line included, "+
      "also under a percent-encoded spelling of the path; another client behind the same proxy is admitted, and its later failed "+
      "sign-in with its session is logged with its account; the first client again after the window") { directory { dir=>
    val auth=Auth.load(passwordConfig(dir))
    val clock=new MovableClock(Instant.parse("2026-11-27T12:00:00Z"))
    counting { counter=>
      run(TestSupport.emptyDatabase.use { db=>ImperativeRuntime.resource(clock,PasswordHasher.Pbkdf2).use { runtime=>for{
        _<-Migrations.initialize(db,TestSupport.Activity)
        accounts=new AccountService(PostgresStorage.accounts(db),()=>auth,runtime)
        _<-accounts.install(auth)
        hub<-LiveHub.create
        corpus=ProjectionPolicy("attempts-test",true,Vector.empty,4096)
        storage=new PostgresStorage(db,corpus,new PostgresRetrieval("attempts-test",None),None)
        retrieval=new HaystackRetrieval(corpus,None,storage.index,storage.background,None,4)
        http=new Http(()=>auth,new ItemService(new PostgresItemRepository(db),(_,_)=>IO.unit),hub,None,retrieval,accounts)
        ws<-WebSocketBuilder2[IO]
        send=(request:Request[IO])=>http.routes(ws).orNotFound(request).flatMap(response=>response.bodyText.compile.string.as(response))
        wrong<-(1 to 10).toVector.traverse(_=>IO(counter.snapshot).flatMap(before=>
          send(signIn("198.51.100.7",WrongPassword)).map(response=>(response.status.code,counter.snapshot.zip(before).map(_-_).drop(2)))))
        _=assertEquals(wrong.distinct,Vector((401,Vector(1,0,1))))
        _=clock.advance(Duration.ofSeconds(20))
        before=counter.snapshot
        refused<-send(withStaleSession(signIn("198.51.100.7",WrongPassword)))
        _=assertEquals((refused.status.code,retryAfter(refused),counter.snapshot),(429,Some("40"),before))
        encoded<-send(withStaleSession(signIn("/api/account/v1/%6Cogin","198.51.100.7",WrongPassword)))
        _=assertEquals((encoded.status.code,retryAfter(encoded),counter.snapshot),(429,Some("40"),before))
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
    }
  }}
}
