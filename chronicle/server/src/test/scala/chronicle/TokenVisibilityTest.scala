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
    db.transaction(x => { Sql.exec(x,"TRUNCATE ponygirls_account_tokens,ch_mutations,ponygirls_account_sessions CASCADE"); () })
    val auth=new Auth(db,c); val (_,cookie)=Fixtures.signIn(auth,LoginRequest("a","synthetic"))
    try f(c,db,auth,auth.browser(cookie)) finally db.close()
  }
  def issued(db: Database,n: Int,revoked: Boolean): Unit = db.transaction { c =>
    val info=TokenInfo(new UUID(0,n.toLong),s"issued-$n",List(Scope.Read),Instant.now().toString,revoked)
    Fixtures.plantToken(c,info,"a",Wire.hash(s"synthetic-issued-$n"))
  }
  test("regression: revoked history must not hide active issued or configured token metadata") { database { (c,db,auth,owner) =>
    (1 to 100).foreach(n => issued(db,n,true))
    val static=configured(UUID.fromString("7fffffff-ffff-4fff-bfff-ffffffffffff"))
    Fixtures.initialize(c.copy(staticTokens=List(static)))
    val active=TokenInfo(UUID.fromString("7fffffff-ffff-4fff-bfff-fffffffffffe"),"active",List(Scope.Read),Instant.now().toString,false)
    db.transaction(x => Fixtures.plantToken(x,active,"a",Wire.hash("synthetic-active")))
    val listed=auth.tokens(owner).tokens
    assert(listed.exists(t => t.info.id==static.id && t.source==TokenSource.StaticConfig),"actual Auth.tokens omitted configured token behind revoked history")
    assert(listed.exists(t => t.info.id==active.id && !t.info.revoked),"actual Auth.tokens omitted active issued token behind revoked history")
    assertEquals(listed.size,100)
    assertEquals(listed.count(_.info.revoked),98)
  }}
  // The order of an owner's list (row 14 of section 3 of the design of the credential store's move): the tokens that are
  // not revoked first; among them, and among the revoked, a configured token before the issued ones; then by id. It is
  // not the order in which the tokens were made. Before the move it was the statement's (`ORDER BY revoked,static_config
  // DESC,id`); since the move Chronicle orders and cuts the shared account library's list, which comes by time of creation.
  test("the list is ordered: the tokens that are not revoked first, a configured one before the issued ones, then by id, whatever the order in which they were made") { database { (c,db,auth,owner) =>
    // Issued tokens made in another order than that of their ids, and a configured token, of the last id, made last.
    List(3->false,2->false,5->true,1->true,4->true).foreach((n,revoked) => issued(db,n,revoked))
    val static=configured(UUID.fromString("ffffffff-ffff-4fff-bfff-ffffffffffff"))
    Fixtures.initialize(c.copy(staticTokens=List(static)))
    assertEquals(auth.tokens(owner).tokens.map(token => (token.info.id,token.source,token.info.revoked)),List(
      (static.id,TokenSource.StaticConfig,false),(new UUID(0,2),TokenSource.Issued,false),(new UUID(0,3),TokenSource.Issued,false),
      (new UUID(0,1),TokenSource.Issued,true),(new UUID(0,4),TokenSource.Issued,true),(new UUID(0,5),TokenSource.Issued,true)))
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
  // TokenPolicy.maximumPerOwner tokens that are not revoked, issued and configured together (since the tokens moved, the
  // count of the shared account library's `issue`, whose refusal Auth.issueHeld answers "token limit"). A revoked token
  // counts for nothing, however many there are. Since the tokens moved, the library keeps of an owner's revoked issued
  // tokens the hundred newest, by their time of creation and then their id (row 22 of section 3 of the move's design,
  // owner decision Q281): the revocation that makes a hundred and one removes the oldest of them. Before the move none
  // was removed: no statement deleted an issued token, and the last line below read (100,101).
  test("a mint counts the owner's tokens that are not revoked, issued and configured, and no revoked one: beside a hundred revoked the hundredth active token is minted, the next is refused, and a revocation makes room for one") { database { (c,db,auth,owner) =>
    (1 to 100).foreach(n => issued(db,n,true))
    (101 to 198).foreach(n => issued(db,n,false))
    Fixtures.initialize(c.copy(staticTokens=List(configured(UUID.randomUUID()))))
    def mint(name: String): TokenResult = auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.MintToken(name,List(Scope.Read)))).asInstanceOf[Result.Token].result
    /** The owner's rows: not revoked, revoked. */
    def rows: (Int,Int) = db.transaction(x => Sql.one(x,"SELECT count(*) FILTER (WHERE NOT revoked),count(*) FILTER (WHERE revoked) FROM ponygirls_account_tokens WHERE owner='a'")(r => (r.getInt(1),r.getInt(2))).get)
    assertEquals(rows,(99,100))
    val hundredth=mint("hundredth")
    assertEquals(auth.bearer(hundredth.secret.get).token.map(_.id),Some(hundredth.token.id))
    assertEquals(intercept[DomainError](mint("overflow")),DomainError("invalid","token limit"))
    assertEquals(rows,(100,100))
    auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.RevokeToken(hundredth.token.id)))
    val next=mint("after a revocation")
    assertEquals(auth.bearer(next.secret.get).token.map(_.id),Some(next.token.id))
    assertEquals(intercept[DomainError](mint("overflow again")),DomainError("invalid","token limit"))
    assertEquals(rows,(100,100))
  }}
}
