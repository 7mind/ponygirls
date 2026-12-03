package chronicle
import chronicle.api.*
import java.nio.file.{Files,Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.time.Instant

class TokenVisibilityTest extends munit.FunSuite {
  def configured(id: UUID): StaticTokenConfig = {
    val file=Files.createTempFile("chronicle-token-visibility-",".secret")
    Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-------"))
    Files.writeString(file,Wire.secret())
    StaticTokenConfig(id,"a","managed",List(Scope.Ingest),file.toString)
  }
  def database(f: (Config,Database,Auth,Identity) => Unit): Unit = {
    if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped") }
    val c=Fixtures.config(); val db=new Database(c,IndexProfileCatalog.current(c)); db.initialize()
    db.transaction(x => { Sql.exec(x,"TRUNCATE ch_tokens,ch_mutations,ponygirls_account_sessions CASCADE"); () })
    val auth=new Auth(db,c); val (_,cookie)=Fixtures.signIn(auth,LoginRequest("a","synthetic"))
    try f(c,db,auth,auth.browser(cookie)) finally db.close()
  }
  def issued(db: Database,n: Int,revoked: Boolean): Unit = db.transaction { c =>
    val info=TokenInfo(new UUID(0,n.toLong),s"issued-$n",List(Scope.Read),Instant.now().toString,revoked)
    Sql.exec(c,"INSERT INTO ch_tokens(id,owner,hash,info,revoked) VALUES(?,?,?,?::jsonb,?)",info.id,"a",Wire.hash(s"synthetic-issued-$n"),Wire.encode(TokenInfo.codecJson,info).noSpaces,revoked)
    ()
  }
  test("regression: revoked history must not hide active issued or configured token metadata") { database { (c,db,auth,owner) =>
    (1 to 100).foreach(n => issued(db,n,true))
    val static=configured(UUID.fromString("7fffffff-ffff-4fff-bfff-ffffffffffff"))
    Fixtures.initialize(c.copy(staticTokens=List(static)))
    val active=TokenInfo(UUID.fromString("7fffffff-ffff-4fff-bfff-fffffffffffe"),"active",List(Scope.Read),Instant.now().toString,false)
    db.transaction(x => Sql.exec(x,"INSERT INTO ch_tokens(id,owner,hash,info) VALUES(?,?,?,?::jsonb)",active.id,"a",Wire.hash("synthetic-active"),Wire.encode(TokenInfo.codecJson,active).noSpaces))
    val listed=auth.tokens(owner).tokens
    assert(listed.exists(t => t.info.id==static.id && t.source==TokenSource.StaticConfig),"actual Auth.tokens omitted configured token behind revoked history")
    assert(listed.exists(t => t.info.id==active.id && !t.info.revoked),"actual Auth.tokens omitted active issued token behind revoked history")
    assertEquals(listed.size,100)
    assertEquals(listed.count(_.info.revoked),98)
  }}
  test("specified: configuration rejects more than 100 static tokens per owner") {
    val c=Fixtures.config(); val t=configured(UUID.randomUUID())
    val tokens=(1 to 101).map(n => t.copy(id=new UUID(0,n.toLong))).toList
    assertEquals(intercept[DomainError](c.copy(staticTokens=tokens).validate()).code,"config")
    c.copy(staticTokens=tokens.take(100)).validate()
  }
  test("specified: reconciliation rejects configured plus active issued token overflow transactionally") { database { (c,db,auth,owner) =>
    (1 to 99).foreach(n => issued(db,n,false))
    val first=configured(UUID.randomUUID()); val second=configured(UUID.randomUUID())
    assertEquals(intercept[DomainError](Fixtures.initialize(c.copy(staticTokens=List(first,second)))).code,"config")
    assertEquals(auth.tokens(owner).tokens.size,99)
    Fixtures.initialize(c.copy(staticTokens=List(first)))
    assertEquals(auth.tokens(owner).tokens.count(t => !t.info.revoked),100)
    assertEquals(intercept[DomainError](auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.MintToken("overflow",List(Scope.Read))))).code,"invalid")
  }}
  // Pinned before the credential store's move (slice C1): a mint is refused, `invalid`, when its owner has
  // TokenPolicy.maximumPerOwner tokens that are not revoked, issued and configured together (Auth.mintToken: `SELECT count(*)
  // FROM ch_tokens WHERE owner=? AND NOT revoked`). A revoked token counts for nothing, however many there are, and none is
  // removed: no statement deletes an issued token.
  test("a mint counts the owner's tokens that are not revoked, issued and configured, and no revoked one: beside a hundred revoked the hundredth active token is minted, the next is refused, and a revocation makes room for one") { database { (c,db,auth,owner) =>
    (1 to 100).foreach(n => issued(db,n,true))
    (101 to 198).foreach(n => issued(db,n,false))
    Fixtures.initialize(c.copy(staticTokens=List(configured(UUID.randomUUID()))))
    def mint(name: String): TokenResult = auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.MintToken(name,List(Scope.Read)))).asInstanceOf[Result.Token].result
    /** The owner's rows: not revoked, revoked. */
    def rows: (Int,Int) = db.transaction(x => Sql.one(x,"SELECT count(*) FILTER (WHERE NOT revoked),count(*) FILTER (WHERE revoked) FROM ch_tokens WHERE owner='a'")(r => (r.getInt(1),r.getInt(2))).get)
    assertEquals(rows,(99,100))
    val hundredth=mint("hundredth")
    assertEquals(auth.bearer(hundredth.secret.get).token.map(_.id),Some(hundredth.token.id))
    assertEquals(intercept[DomainError](mint("overflow")),DomainError("invalid","token limit"))
    assertEquals(rows,(100,100))
    auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.RevokeToken(hundredth.token.id)))
    val next=mint("after a revocation")
    assertEquals(auth.bearer(next.secret.get).token.map(_.id),Some(next.token.id))
    assertEquals(intercept[DomainError](mint("overflow again")),DomainError("invalid","token limit"))
    assertEquals(rows,(100,101))
  }}
}
