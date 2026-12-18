package manure

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import org.http4s.{Header,Method,Request,Uri}
import org.typelevel.ci.CIString
import manure.{api => wire}
import ponygirls.auth.{CredentialGate,FastPasswordHasher}
import java.util.UUID
import munit.FunSuite

/** The values of an artifact and their edits over the actual http4s adapter and a real payload root, on either store:
  * the management commands, and the content commands with their origin rule and their limit per client, in both
  * hosting modes. What the service states of values without a request is [[ValuesContract]]'s.
  */
abstract class ValuesHttpContract(leg: StoreLeg) extends FunSuite:
  private val authority = "127.0.0.1:47329"
  private val api = "http://" + authority
  private val gate = CredentialGate.resource.use(IO.pure).unsafeRunSync()
  private def app(f: BackendFixture,adjust: Config => Config = c => c): Http =
    val config = adjust(f.config.copy(apiOrigin=ApiOrigin.parse(api),port=47329))
    val auth = new Auth(config.users,config.accounts)
    val search = SearchFixture.query(f.backend.stores(config).search,f.lease,config,auth,f.clock,new SearchProjection(config),None)
    val accounts = AccountFixture.accounts(f.metadata,auth)
    new Http(config,f.artifacts,BackendFixture.catalogue(f.artifacts,config.limits,f.clock),auth,f.clock,search,accounts,
      AccountFixture.plane(f.metadata,auth,accounts,gate,FastPasswordHasher,f.clock,config.loginRatePerMinutePerIp),BackendFixture.unmeasured)
  private def run(body: (BackendFixture,Http) => IO[Unit]): Unit = leg.resource.use(f => body(f,app(f))).unsafeRunSync()
  private val requestId = UUID.fromString("01234567-89ab-4def-8123-456789abcdef")
  private def post(path: String,host: String,body: io.circe.Json,headers: (String,String)*): Request[IO] =
    Request[IO](Method.POST,Uri.unsafeFromString(path)).withEntity(body.noSpaces)
      .putHeaders(Header.Raw(CIString("Host"),host),Header.Raw(CIString("Content-Type"),"application/json"))
      .putHeaders(headers.map((name,value) => Header.Raw(CIString(name),value))*)
  private def management(command: wire.Command,token: String,headers: (String,String)*): Request[IO] =
    post("/api/current",authority,CurrentWire.encode(wire.ClientEnvelope.codecJson,wire.ClientEnvelope(requestId,"1.0.0",command)),
      (("Authorization","Bearer " + token) +: headers)*)
  private def envelope(command: wire.ContentCommand): io.circe.Json =
    CurrentWire.encode(wire.ContentEnvelope.codecJson,wire.ContentEnvelope(requestId,"1.0.0",command))
  /** A content command in path mode, where the content of every artifact has the origin of the API. */
  private def content(id: String,command: wire.ContentCommand,headers: (String,String)*): Request[IO] =
    post(s"/view/$id/__manure/current",authority,envelope(command),headers*)
  private def send(h: Http,request: Request[IO]): IO[(Int,wire.Result)] = h.app.run(request).flatMap { response =>
    response.as[String].map { text =>
      val answer = CurrentWire.decode(wire.ServerEnvelope.codecJson,CurrentWire.parse(text))
      assertEquals(answer.requestId,requestId)
      (response.status.code,answer.result)
    }
  }
  /** The status of a request and the error code it answers, if it answers one. */
  private def refusal(h: Http,request: Request[IO]): IO[(Int,Option[wire.ErrorCode])] = send(h,request).map {
    case (status,wire.Result.Error(failure)) => (status,Some(failure.code))
    case (status,_) => (status,None)
  }
  private def values(h: Http,request: Request[IO]): IO[wire.ArtifactValues] = send(h,request).map {
    case (200,wire.Result.ValuesInfo(values)) => values
    case other => fail("expected values, got " + other)
  }
  private def change(entries: (String,String)*): wire.ValueChange = wire.ValueChange(entries.map(wire.ValueEntry.apply).toList,Nil)
  private def put(entries: (String,String)*): wire.ContentCommand = wire.ContentCommand.PutValues(change(entries*))
  /** A ready artifact of the given access that is open for editing, with the password of an external one. */
  private def open(f: BackendFixture,visibility: Visibility): IO[(String,Option[String])] = for
    created <- f.artifacts.init(f.identity,InitUpload("form",ArtifactKind.Directory,visibility,Vector.empty,None,Vector.empty,None,None))
    _ <- f.artifacts.finish(f.identity,created.artifact.id)
    _ <- f.artifacts.setEditable(f.identity,created.artifact.id,true)
  yield (created.artifact.id,created.externalPassword)
  private val refusedOrigin = (403,Some(wire.ErrorCode.Forbidden))

  test("the management commands: a manager opens an artifact, edits and reads its values and lists its edits; values travel as the text that was sent; a write names no foreign origin") { run { (f,h) =>
    val time = Exact.displayTime(f.clock.now)
    val big = "{\"n\":12345678901234567890,\"s\":\"é\\ud801\\udc00\"}"
    for
      created <- f.artifacts.init(f.identity,InitUpload("form",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
      id = created.artifact.id
      unopened <- values(h,management(wire.Command.GetValues(id),f.token))
      // Its owner opens an upload before it is published; nothing is written until it is ready.
      armed <- values(h,management(wire.Command.SetEditable(id,true),f.token))
      uploading <- refusal(h,management(wire.Command.PutValues(id,change("k" -> "1")),f.token))
      _ <- f.artifacts.finish(f.identity,id)
      shut <- values(h,management(wire.Command.SetEditable(id,false),f.token))
      closed <- refusal(h,management(wire.Command.PutValues(id,change("k" -> "1")),f.token))
      opened <- values(h,management(wire.Command.SetEditable(id,true),f.token))
      first <- values(h,management(wire.Command.PutValues(id,change("b" -> " 1.0 ","a" -> big)),f.token))
      second <- values(h,management(wire.Command.PutValues(id,wire.ValueChange(List(wire.ValueEntry("c","null")),List("b"))),f.token))
      read <- values(h,management(wire.Command.GetValues(id),f.token))
      history <- send(h,management(wire.Command.ListEdits(id,None,1),f.token))
      older <- send(h,management(wire.Command.ListEdits(id,Some(2L),50),f.token))
      _ <- IO {
        assertEquals(unopened,wire.ArtifactValues(id,false,0L,None,Nil))
        assertEquals(armed,wire.ArtifactValues(id,true,0L,None,Nil))
        assertEquals(uploading,(409,Some(wire.ErrorCode.StateConflict)))
        assertEquals(shut,unopened)
        assertEquals(closed,(409,Some(wire.ErrorCode.NotEditable)))
        assertEquals(opened,armed)
        assertEquals(first,wire.ArtifactValues(id,true,1L,Some(time),List(wire.ValueEntry("a",big),wire.ValueEntry("b"," 1.0 "))))
        assertEquals(second,wire.ArtifactValues(id,true,2L,Some(time),List(wire.ValueEntry("a",big),wire.ValueEntry("c","null"))))
        assertEquals(read,second)
        assertEquals(history,(200,wire.Result.EditHistory(wire.EditPage(
          List(wire.Edit(2L,time,Some(f.identity.userId),wire.ValueChange(List(wire.ValueEntry("c","null")),List("b")))),Some(2L)))))
        assertEquals(older,(200,wire.Result.EditHistory(wire.EditPage(
          List(wire.Edit(1L,time,Some(f.identity.userId),change("b" -> " 1.0 ","a" -> big))),None))))
      }
      // A write is a mutation of the management API: a bearer may omit the origin and may not name another one.
      foreign = "Origin" -> "http://attacker.test"
      writes <- Vector(wire.Command.PutValues(id,change("k" -> "2")),wire.Command.SetEditable(id,false)).traverse(c => refusal(h,management(c,f.token,foreign)))
      reads <- Vector(wire.Command.GetValues(id),wire.Command.ListEdits(id,None,10)).traverse(c => refusal(h,management(c,f.token,foreign)))
      anonymous <- Vector[wire.Command](wire.Command.GetValues(id),wire.Command.PutValues(id,change("k" -> "2")),wire.Command.SetEditable(id,false),wire.Command.ListEdits(id,None,10))
        .traverse(c => refusal(h,post("/api/current",authority,CurrentWire.encode(wire.ClientEnvelope.codecJson,wire.ClientEnvelope(requestId,"1.0.0",c)))))
      after <- values(h,management(wire.Command.GetValues(id),f.token))
      _ <- IO {
        assertEquals(writes,Vector(refusedOrigin,refusedOrigin))
        assertEquals(reads,Vector((200,None),(200,None)))
        assertEquals(anonymous,Vector.fill(4)((401,Some(wire.ErrorCode.Unauthorized))))
        assertEquals(after,second)
      }
      malformed <- refusal(h,management(wire.Command.PutValues(id,change("k" -> "{")),f.token))
      oversized <- refusal(h,management(wire.Command.PutValues(id,change("k" -> ("\"" + "x"*f.config.limits.maxValueBytes + "\""))),f.token))
      unknown <- refusal(h,management(wire.Command.GetValues("f"*32),f.token))
      badPage <- refusal(h,management(wire.Command.ListEdits(id,None,0),f.token))
      _ <- IO(assertEquals(Vector(malformed,oversized,unknown,badPage),Vector((400,Some(wire.ErrorCode.BadEnvelope)),(413,Some(wire.ErrorCode.TooLarge)),
        (404,Some(wire.ErrorCode.NotFound)),(400,Some(wire.ErrorCode.BadEnvelope)))))
    yield ()
  }}

  test("the content commands in path mode: a reader of the content reads and writes its values with what reads the content, a write must name the origin of its page, and management credentials are nothing here") { run { (f,h) =>
    val own = "Origin" -> api
    for
      (public,_) <- open(f,Visibility.Public)
      (external,password) <- open(f,Visibility.External)
      (internal,_) <- open(f,Visibility.Internal)
      // Reading needs no origin; a write without one, with another one or with the null origin is refused before anything is read.
      empty <- values(h,content(public,wire.ContentCommand.GetValues()))
      noOrigin <- refusal(h,content(public,put("k" -> "1")))
      wrongOrigin <- refusal(h,content(public,put("k" -> "1"),"Origin" -> "http://attacker.test"))
      nullOrigin <- refusal(h,content(public,put("k" -> "1"),"Origin" -> "null"))
      written <- values(h,content(public,put("k" -> "1"),own))
      _ <- IO {
        assertEquals(empty,wire.ArtifactValues(public,true,0L,None,Nil))
        assertEquals(Vector(noOrigin,wrongOrigin,nullOrigin),Vector.fill(3)(refusedOrigin))
        assertEquals((written.revision,written.entries),(1L,List(wire.ValueEntry("k","1"))))
      }
      locked <- refusal(h,content(external,put("k" -> "1"),own))
      lockedRead <- refusal(h,content(external,wire.ContentCommand.GetValues()))
      byPassword <- values(h,content(external,put("k" -> "1"),own,"X-Manure-Password" -> password.get))
      (unlocked,_) <- f.artifacts.unlock(external,password.get)
      externalCookie = "Cookie" -> (Cookies.grantName(true,true,external,true) + "=" + unlocked)
      byGrant <- values(h,content(external,wire.ContentCommand.GetValues(),externalCookie))
      _ <- IO {
        assertEquals(Vector(locked,lockedRead),Vector.fill(2)((401,Some(wire.ErrorCode.PasswordRequired))))
        assertEquals(byGrant,byPassword)
      }
      // A bearer and a dashboard session read no content, so they write no values through it.
      bearer <- refusal(h,content(internal,put("k" -> "1"),own,"Authorization" -> ("Bearer " + f.token)))
      foreignGrant <- refusal(h,content(internal,put("k" -> "1"),own,"Cookie" -> (Cookies.grantName(true,true,internal,true) + "=" + unlocked)))
      oneTime <- f.artifacts.createGrant(f.other,internal)
      (signedIn,_) <- f.artifacts.redeem(internal,oneTime)
      internalCookie = "Cookie" -> (Cookies.grantName(true,true,internal,true) + "=" + signedIn)
      signed <- values(h,content(internal,put("k" -> "1"),own,internalCookie))
      (edits,_) <- f.artifacts.edits(f.identity,internal,None,10)
      _ <- IO {
        assertEquals(Vector(bearer,foreignGrant),Vector.fill(2)((401,Some(wire.ErrorCode.GrantRequired))))
        assertEquals(signed.revision,1L)
        assertEquals(edits.map(_.author),Vector(Some(f.other.userId)))
      }
      _ <- f.artifacts.setEditable(f.identity,public,false)
      closed <- refusal(h,content(public,put("k" -> "2"),own))
      kept <- values(h,content(public,wire.ContentCommand.GetValues()))
      malformed <- refusal(h,content(public,put("k" -> "{"),own))
      _ <- IO {
        assertEquals(closed,(409,Some(wire.ErrorCode.NotEditable)))
        assertEquals((kept.editable,kept.revision,kept.entries),(false,1L,List(wire.ValueEntry("k","1"))))
        assertEquals(malformed,(400,Some(wire.ErrorCode.BadEnvelope)))
      }
    yield ()
  }}

  test("the content commands in subdomain mode: an artifact's values are written from its own origin only, not from the API's and not from another artifact's") { run { (f,_) =>
    val h = app(f,_.copy(contentMode="subdomain",contentSuffix="localhost"))
    def host(id: String): String = id + ".localhost:47329"
    def at(id: String,command: wire.ContentCommand,headers: (String,String)*): Request[IO] = post("/__manure/current",host(id),envelope(command),headers*)
    for
      (first,_) <- open(f,Visibility.Public)
      (second,_) <- open(f,Visibility.Public)
      own <- values(h,at(first,put("k" -> "1"),"Origin" -> ("http://" + host(first))))
      fromApi <- refusal(h,at(first,put("k" -> "2"),"Origin" -> api))
      fromSibling <- refusal(h,at(first,put("k" -> "2"),"Origin" -> ("http://" + host(second))))
      read <- values(h,at(first,wire.ContentCommand.GetValues()))
      other <- values(h,at(second,wire.ContentCommand.GetValues()))
      // The mounted address of path mode is no content address here.
      mounted <- h.app.run(post(s"/view/$first/__manure/current",authority,envelope(wire.ContentCommand.GetValues()))).map(_.status.code)
      _ <- IO {
        assertEquals((own.revision,own.entries),(1L,List(wire.ValueEntry("k","1"))))
        assertEquals(Vector(fromApi,fromSibling),Vector.fill(2)(refusedOrigin))
        assertEquals(read,own)
        assertEquals((other.revision,other.entries),(0L,Nil))
        assertEquals(mounted,404)
      }
    yield ()
  }}

  test("writes from content pages are limited per artifact and client in a minute: a client that spent its writes leaves another client and another artifact unaffected, reads uncounted, and writes again a minute later") { run { (f,h) =>
    val limit = 60
    val proxy = com.comcast.ip4s.SocketAddress(com.comcast.ip4s.IpAddress.fromString("127.0.0.1").get,com.comcast.ip4s.Port.fromInt(50000).get)
    val local = com.comcast.ip4s.SocketAddress(com.comcast.ip4s.IpAddress.fromString("127.0.0.1").get,com.comcast.ip4s.Port.fromInt(47329).get)
    /** A content command from `client`, which the trusted proxy names. */
    def from(client: String,id: String,command: wire.ContentCommand): Request[IO] =
      content(id,command,"Origin" -> api,"X-Forwarded-For" -> client).withAttribute(Request.Keys.ConnectionInfo,Request.Connection(local,proxy,false))
    def write(id: String,client: String,n: Int): IO[Int] =
      h.app.run(from(client,id,put("k" -> n.toString))).flatMap(response => response.body.compile.drain.as(response.status.code))
    for
      (first,_) <- open(f,Visibility.Public)
      (second,_) <- open(f,Visibility.Public)
      spent <- (1 to limit).toVector.traverse(n => write(first,"192.0.2.1",n))
      refused <- h.app.run(from("192.0.2.1",first,put("k" -> "0")))
      otherClient <- write(first,"192.0.2.2",1000)
      otherArtifact <- write(second,"192.0.2.1",1)
      read <- values(h,from("192.0.2.1",first,wire.ContentCommand.GetValues()))
      _ <- IO {
        assertEquals(spent,Vector.fill(limit)(200))
        assertEquals(refused.status.code,429)
        assertEquals(refused.headers.headers.find(_.name == CIString("Retry-After")).map(_.value),Some("5"))
        assertEquals((otherClient,otherArtifact),(200,200))
        assertEquals((read.revision,read.entries),((limit + 1).toLong,List(wire.ValueEntry("k","1000"))))
        f.clock.now += 61
      }
      later <- write(first,"192.0.2.1",2000)
      _ <- IO(assertEquals(later,200))
    yield ()
  }}

  test("a request with the new commands is bounded in bytes as every request is, at either address") { run { (f,_) =>
    val h = app(f,c => c.copy(limits=c.limits.copy(maxRequestBodyBytes=2048)))
    val large = change("k" -> ("\"" + "x"*4096 + "\""))
    /** The status and the error code of an answer whose request was refused before its envelope was read. */
    def refused(request: Request[IO]): IO[(Int,Option[wire.ErrorCode])] = h.app.run(request).flatMap { response =>
      response.as[String].map { text =>
        val result = CurrentWire.decode(wire.ServerEnvelope.codecJson,CurrentWire.parse(text)).result
        (response.status.code,Some(result).collect { case wire.Result.Error(failure) => failure.code })
      }
    }
    for
      (id,_) <- open(f,Visibility.Public)
      byManager <- refused(management(wire.Command.PutValues(id,large),f.token))
      byReader <- refused(content(id,wire.ContentCommand.PutValues(large),"Origin" -> api))
      fits <- values(h,content(id,put("k" -> "1"),"Origin" -> api))
      _ <- IO {
        assertEquals(Vector(byManager,byReader),Vector.fill(2)((413,Some(wire.ErrorCode.TooLarge))))
        assertEquals((fits.revision,fits.entries),(1L,List(wire.ValueEntry("k","1"))))
      }
    yield ()
  }}

  test("a manager's writes of values and of the flag count as management mutations of that manager; reads do not") { run { (f,_) =>
    val allowed = 3
    val h = app(f,_.copy(rateLimitPerMinute=allowed))
    for
      (id,_) <- open(f,Visibility.Internal)
      writes <- Vector[wire.Command](wire.Command.PutValues(id,change("k" -> "1")),wire.Command.SetEditable(id,true),wire.Command.PutValues(id,change("k" -> "2")),
        wire.Command.PutValues(id,change("k" -> "3")),wire.Command.SetEditable(id,false)).traverse(c => h.app.run(management(c,f.token)))
      reads <- Vector[wire.Command](wire.Command.GetValues(id),wire.Command.ListEdits(id,None,10)).traverse(c => refusal(h,management(c,f.token)))
      held <- values(h,management(wire.Command.GetValues(id),f.token))
      _ <- IO {
        assertEquals(writes.map(_.status.code),Vector(200,200,200,429,429))
        assertEquals(writes.drop(allowed).map(_.headers.headers.find(_.name == CIString("Retry-After")).map(_.value)),Vector.fill(2)(Some("5")))
        assertEquals(reads,Vector((200,None),(200,None)))
        assertEquals((held.editable,held.revision,held.entries),(true,2L,List(wire.ValueEntry("k","2"))))
        f.clock.now += 61
      }
      later <- values(h,management(wire.Command.PutValues(id,change("k" -> "3")),f.token))
      _ <- IO(assertEquals(later.revision,3L))
    yield ()
  }}

  test("the script for the pages of an editable artifact is served from the viewer directory at one address under the artifact, to whoever reads the artifact, and is absent where viewers are disabled") { run { (f,_) =>
    val script = "export const load = () => fetch(new URL('./current', import.meta.url));\n"
    val directory = java.nio.file.Files.createDirectory(f.rootPath.resolveSibling("viewer-with-script"))
    java.nio.file.Files.writeString(directory.resolve("editable.js"),script)
    val h = app(f,_.copy(viewerDir=Some(directory)))
    def get(path: String,host: String,headers: (String,String)*): Request[IO] =
      Request[IO](Method.GET,Uri.unsafeFromString(path)).putHeaders(Header.Raw(CIString("Host"),host)).putHeaders(headers.map((name,value) => Header.Raw(CIString(name),value))*)
    def header(response: org.http4s.Response[IO],name: String): Option[String] = response.headers.headers.find(_.name == CIString(name)).map(_.value)
    for
      (public,_) <- open(f,Visibility.Public)
      (external,password) <- open(f,Visibility.External)
      served <- h.app.run(get(s"/view/$public/__manure/editable.js",authority))
      text <- served.as[String]
      locked <- h.app.run(get(s"/view/$external/__manure/editable.js",authority))
      unlocked <- h.app.run(get(s"/view/$external/__manure/editable.js",authority,"X-Manure-Password" -> password.get))
      // An artifact that is not open for editing has the script too: its pages read values that were entered.
      _ <- f.artifacts.setEditable(f.identity,public,false)
      closed <- h.app.run(get(s"/view/$public/__manure/editable.js",authority))
      nested <- h.app.run(get(s"/view/$public/__manure/editable.js/",authority))
      posted <- h.app.run(Request[IO](Method.POST,Uri.unsafeFromString(s"/view/$public/__manure/editable.js")).putHeaders(Header.Raw(CIString("Host"),authority)))
      unknown <- h.app.run(get(s"/view/${"f"*32}/__manure/editable.js",authority))
      disabled <- app(f,_.copy(viewerDir=None)).app.run(get(s"/view/$public/__manure/editable.js",authority))
      missing <- app(f,_.copy(viewerDir=Some(directory.resolve("absent")))).app.run(get(s"/view/$public/__manure/editable.js",authority))
      subdomain <- app(f,_.copy(viewerDir=Some(directory),contentMode="subdomain",contentSuffix="localhost")).app.run(get("/__manure/editable.js",public + ".localhost:47329"))
      _ <- IO {
        assertEquals((served.status.code,text),(200,script))
        assertEquals(header(served,"Content-Type"),Some("application/javascript; charset=utf-8"))
        assertEquals(header(served,"X-Content-Type-Options"),Some("nosniff"))
        assertEquals((locked.status.code,unlocked.status.code,closed.status.code),(401,200,200))
        assertEquals(Vector(nested,posted,unknown,disabled,missing).map(_.status.code),Vector.fill(5)(404))
        assertEquals(subdomain.status.code,200)
      }
    yield ()
  }}

final class ValuesHttpMemorySuite extends ValuesHttpContract(MemoryLeg)
final class ValuesHttpPostgresSuite extends ValuesHttpContract(PostgresLeg)
