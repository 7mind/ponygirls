package chronicle
import chronicle.api.*
import java.util.UUID
class CoreTest extends munit.FunSuite {
  test("BA: private HTTP is denied by default and explicitly permitted without relaxing HTTPS or loopback rules") {
    val local=Fixtures.config()
    local.validate()
    val remote=local.copy(listenHost="0.0.0.0",allowedOrigin="http://192.168.50.10:47330")
    assertEquals(intercept[DomainError](remote.validate()).code,"config")
    remote.copy(allowInsecureHttp=true).validate()
    assertEquals(intercept[DomainError](remote.copy(allowInsecureHttp=true,secureCookies=true).validate()).code,"config")
    remote.copy(allowedOrigin="https://chronicle.example.net",secureCookies=true).validate()
    assertEquals(intercept[DomainError](remote.copy(allowedOrigin="https://chronicle.example.net",allowInsecureHttp=true).validate()).code,"config")
    assertEquals(intercept[DomainError](local.copy(listenHost="0.0.0.0").validate()).code,"config")
    List("http://192.168.50.10/path","http://user@192.168.50.10","http://192.168.50.10?x=1","http://192.168.50.10#x","http:///missing","ftp://192.168.50.10").foreach { origin =>
      assertEquals(intercept[DomainError](remote.copy(allowedOrigin=origin,allowInsecureHttp=true).validate()).code,"config")
    }
  }
  test("the declared directory's rule at validation: ids and logins distinct, an id of 1 to 128 characters without U+0000, a login of 1 to 128 characters without control characters; the refusal is config and names no value") {
    val base=Fixtures.config(); base.validate()
    def added(id: String,login: String): Config = base.copy(users=base.users:+base.users.head.copy(id=id,login=login))
    val long="x"*DeclaredDirectoryRule.maximumLength
    assertEquals(DeclaredDirectoryRule.maximumLength,128)
    List(
      "an empty id" -> added("","synthetic-empty-owner"),
      "an id over the bound" -> added(long+"x","e"),
      "an id with U+0000" -> added("e\u0000","e"),
      "an empty login" -> added("e",""),
      "a login over the bound" -> added("e",long+"x"),
      "a login with a control character" -> added("e","e\u0007"),
      "a login with U+0000" -> added("e","e\u0000"),
      "a login with a line break" -> added("e","e\n")
    ).foreach { (what,config) =>
      val refusal=intercept[DomainError](config.validate())
      assertEquals(refusal.code,"config",what)
      assertEquals(refusal.detail,"invalid user: an id is 1 to 128 characters without U+0000, a login 1 to 128 characters without control characters",what)
    }
    // Two users with one id or one login: the refusal of before, with its text.
    List(base.copy(users=base.users:+base.users.head.copy(login="another")),base.copy(users=base.users:+base.users.head.copy(id="another"))).foreach { config =>
      val refusal=intercept[DomainError](config.validate())
      assertEquals((refusal.code,refusal.detail),("config","duplicate users"))
    }
    // At the bounds, and what the rule does not refuse: a control character in an id that is not U+0000, a space, non-ASCII text.
    added(long,long.replace('x','y')).validate()
    added("e\u0007","e").validate()
    added("an id","a login ü").validate()
  }
  test("BG: runtime JSON defaults insecure HTTP opt-in to false and requires an explicit boolean") {
    val example=Wire.parse(java.nio.file.Files.readString(java.nio.file.Path.of("config.example.json"))).asObject.get.remove("allowInsecureHttp")
    val omitted=io.circe.Json.fromJsonObject(example).as[Config].toOption.get
    assert(!omitted.allowInsecureHttp)
    val remote=example.add("allowedOrigin",io.circe.Json.fromString("http://192.168.50.10:47330"))
    assertEquals(intercept[DomainError](io.circe.Json.fromJsonObject(remote).as[Config].toOption.get.validate()).code,"config")
    io.circe.Json.fromJsonObject(remote.add("allowInsecureHttp",io.circe.Json.True)).as[Config].toOption.get.validate()
    List(io.circe.Json.Null,io.circe.Json.fromString("true"),io.circe.Json.fromInt(1)).foreach { value =>
      assert(io.circe.Json.fromJsonObject(remote.add("allowInsecureHttp",value)).as[Config].isLeft)
    }
  }
  test("D10: databaseLimits pool keys: omitted, 8 connections give 6 = 3 requests + 3 background; set, background keeps the publication gate and the control reserve") {
    val example=Wire.parse(java.nio.file.Files.readString(java.nio.file.Path.of("config.example.json"))).asObject.get
    def pool(keys: (String,Int)*): Config = {
      val limits=example("databaseLimits").get.asObject.get
      io.circe.Json.fromJsonObject(example.add("databaseLimits",io.circe.Json.fromJsonObject(keys.foldLeft(limits)((l,k) => l.add(k._1,io.circe.Json.fromInt(k._2)))))).as[Config].toOption.get
    }
    val omitted=pool().databasePool
    assertEquals((omitted.request,omitted.background,omitted.fixed),(3,3,true))
    val set=pool("requestConnections"->2,"backgroundConnections"->4); set.validate()
    assertEquals((set.databasePool.request,set.databasePool.background),(2,4))
    assertEquals(intercept[DomainError](pool("requestConnections"->4,"backgroundConnections"->2).validate()).detail,"databaseLimits.backgroundConnections must be at least 3")
    assertEquals(intercept[DomainError](pool("backgroundConnections"->3).validate()).detail,"databaseLimits.requestConnections and backgroundConnections must be set together")
  }
  test("BA: credential-file relocation does not change model profile identity") {
    val c=Fixtures.config(); assertEquals(c.profile,c.copy(annotation=c.annotation.copy(credentialFile="/relocated",timeoutSeconds=99),embedding=c.embedding.copy(credentialFile="/relocated",timeoutSeconds=99)).profile)
  }
  test("BA: model profile separates revisions dimensions and prefixes, not transports") {
    val c=Fixtures.config()
    List(c.copy(annotation=c.annotation.copy(revision="v2")),c.copy(embedding=c.embedding.copy(revision="v2")),c.copy(embedding=c.embedding.copy(dimensions=4)),c.copy(embedding=c.embedding.copy(queryPrefix="different"))).foreach(n => assert(n.profile!=c.profile))
    assertEquals(c.copy(annotation=c.annotation.copy(endpoint="http://different/chat"),embedding=c.embedding.copy(endpoint="http://different/embedding")).profile,c.profile)
  }
  test("BA: password helper verifies only the original password") {
    val h = Password.hash("synthetic password".toCharArray)
    assert(Password.verify("synthetic password".toCharArray,h)); assert(!Password.verify("wrong".toCharArray,h))
  }
  test("BA: generated ADT codec round trips Unicode and optionals") {
    val e = ClientEnvelope(UUID.randomUUID(), Operation.Search(SearchQuery("λ🐎", SearchMode.Lexical, SearchFilter(None,None,None,None,Nil),20,0)))
    assertEquals(Wire.decode(ClientEnvelope.codecJson, Wire.encode(ClientEnvelope.codecJson,e)),e)
  }
  test("BA: split spans exhaust UTF8 messages without overlap") {
    val m = Message("m",None,"user",("λ🐎" * 2000),None,0)
    val chunks = Fragments.split(List(m))
    assertEquals(chunks.map(_.text).mkString,m.text)
    assertEquals(chunks.head.spans.head.start,0)
    assertEquals(chunks.last.spans.head.end,m.text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
    assert(chunks.sliding(2).forall(p => p.size < 2 || p.head.spans.head.end == p.last.spans.head.start))
  }
  test("BA regression: large observed imports need the explicit 512MiB maximum, default remains 8MiB") {
    val c=Fixtures.config(); assertEquals(c.maxBodyBytes,8*1024*1024)
    c.copy(maxBodyBytes=512*1024*1024).validate()
    assertEquals(intercept[DomainError](c.copy(maxBodyBytes=512*1024*1024+1).validate()).code,"config")
    c.copy(maxBodyBytes=256*1024*1024,maxFileBytes=256*1024*1024,maxMessages=100000).validate()
  }
  test("Whitebox Atomic regression: standby does not even construct a background worker action") {
    Main.background(false,throw new AssertionError("standby constructed indexing workers"))
    var constructed=false
    Main.background(true,{ constructed=true; cats.effect.IO.unit })
    assert(constructed)
  }
}
