package chronicle
import chronicle.api.*
import java.nio.file.Files
import java.util.UUID

class StaticTokenTest extends munit.FunSuite {
  def token(owner: String,secret: String): StaticTokenConfig = {
    val file=Files.createTempFile("chronicle-static-",".secret")
    Files.setPosixFilePermissions(file,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
    Files.writeString(file,secret)
    StaticTokenConfig(UUID.randomUUID(),owner,"configured",List(Scope.Ingest),file.toString)
  }
  test("BA specified: static config rejects unknown owners, empty/duplicate scopes and duplicate IDs") {
    val c=Fixtures.config(); val t=token("a",Wire.secret())
    List(List(t.copy(userId="unknown")),List(t.copy(scopes=Nil)),List(t.copy(scopes=List(Scope.Read,Scope.Read))),List(t,t)).foreach { entries =>
      assertEquals(intercept[DomainError](c.copy(staticTokens=entries).validate()).code,"config")
    }
    c.copy(staticTokens=List(t)).validate()
  }
  test("BA specified: omitted external static token list stays compatible, explicit null is rejected") {
    val source=Wire.parse(Files.readString(java.nio.file.Path.of("config.example.json")))
    val old=source.mapObject(_.remove("staticTokens")).as[Config](using Config.given_Decoder_Config).toOption.get
    assertEquals(old.staticTokens,Nil)
    assert(source.mapObject(_.add("staticTokens",io.circe.Json.Null)).as[Config](using Config.given_Decoder_Config).isLeft)
  }
  test("BG GoodCommunication: reconciliation rotates without changing creation, forbids revoke, removes mappings and protects issued collisions") {
    if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped") }
    val c=Fixtures.config(); val db=new Database(c,IndexProfileCatalog.current(c)); db.initialize()
    db.transaction(x => { Sql.exec(x,"TRUNCATE ponygirls_account_tokens,ch_mutations,ponygirls_account_sessions CASCADE"); () })
    val old=Wire.secret(); val t=token("a",old); val managed=c.copy(staticTokens=List(t)); managed.validate()
    Fixtures.initialize(managed); val auth=new Auth(db,managed)
    assertEquals(auth.bearer(old).user.scopes,List(Scope.Ingest))
    val (_,cookie)=Fixtures.signIn(auth,LoginRequest("a","synthetic")); val owner=auth.browser(cookie)
    val duplicate=managed.copy(staticTokens=List(t,t.copy(id=UUID.randomUUID())))
    assertEquals(intercept[DomainError](Fixtures.initialize(duplicate)).code,"config")
    val publicToken=token("a",Wire.secret())
    Files.setPosixFilePermissions(java.nio.file.Path.of(publicToken.tokenFile),java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"))
    assertEquals(intercept[DomainError](Fixtures.initialize(c.copy(staticTokens=List(publicToken)))).code,"config")
    val weak=token("a","weak")
    assertEquals(intercept[DomainError](Fixtures.initialize(c.copy(staticTokens=List(weak)))).code,"config")
    assert(!Wire.encode(TokensResult.codecJson,auth.tokens(owner)).noSpaces.contains(old))
    val before=auth.tokens(owner).tokens.find(_.info.id==t.id).get
    assertEquals(before.source,TokenSource.StaticConfig)
    assertEquals(intercept[DomainError](auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.RevokeToken(t.id)))).code,"forbidden")
    val next=Wire.secret(); Files.writeString(java.nio.file.Path.of(t.tokenFile),next)
    Fixtures.initialize(managed)
    assertEquals(intercept[DomainError](auth.bearer(old)).code,"unauthorized")
    assertEquals(auth.bearer(next).user.id,"a")
    assertEquals(auth.tokens(owner).tokens.find(_.info.id==t.id).get.info.createdAt,before.info.createdAt)
    val disabled=managed.copy(users=managed.users.map(u => if(u.id=="a") u.copy(enabled=false) else u))
    Fixtures.initialize(disabled)
    assertEquals(intercept[DomainError](auth.bearer(next)).code,"unauthorized")
    Fixtures.initialize(managed)
    val wrongOwner=managed.copy(staticTokens=List(t.copy(userId="b")))
    assertEquals(intercept[DomainError](Fixtures.initialize(wrongOwner)).code,"config")
    Fixtures.initialize(c); assertEquals(intercept[DomainError](auth.bearer(next)).code,"unauthorized")
    assertEquals(intercept[DomainError](auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.MintToken("stale",List(Scope.Read))))).code,"unauthorized")
    val freshOwner=auth.browser(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2)
    val issued=auth.mutate(freshOwner,ClientEnvelope(UUID.randomUUID(),Operation.MintToken("issued",List(Scope.Read)))).asInstanceOf[Result.Token].result
    val collision=c.copy(staticTokens=List(t.copy(id=issued.token.id)))
    assertEquals(intercept[DomainError](Fixtures.initialize(collision)).code,"config")
    assertEquals(auth.bearer(issued.secret.get).user.id,"a")
    val valueCollision=token("a",issued.secret.get)
    assertEquals(intercept[DomainError](Fixtures.initialize(c.copy(staticTokens=List(valueCollision)))).code,"config")
    assertEquals(auth.bearer(issued.secret.get).user.id,"a")
    db.close()
  }
  /** The runner's database started with the fixture's configuration and without sessions, tokens and receipts, for one case;
    * started with that configuration again afterwards, whatever the case declared. */
  private def started(run: (Config,Database) => Unit): Unit = {
    if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped") }
    val c=Fixtures.config(); val db=new Database(c,IndexProfileCatalog.current(c)); db.initialize()
    try { db.transaction(x => { Sql.exec(x,"TRUNCATE ponygirls_account_tokens,ch_mutations,ponygirls_account_sessions CASCADE"); () }); run(c,db) } finally { try db.initialize() finally db.close() }
  }
  // Pinned before the credential store's move (slice C1; row 3 of section 3 of its design). A token is judged by whether it
  // is revoked and whether its owner is enabled (Auth.bearer: since the tokens moved, the shared account library's answer
  // under OwnerTokens.Gated and the owner's enabled row in ch_users; before, `NOT t.revoked AND u.enabled`) and by nothing
  // else, and a start touches no token of a user it disables (PostgresLifecycle.start: `UPDATE ch_users SET enabled=false`,
  // then each declared user written with its declared state; the installation writes the configured rows whatever their
  // owner's state). So a token is kept, refused while its owner's row is disabled, and works again once a start declares the
  // owner enabled. A changed password hash, which ends the owner's sessions (PersistentBrowserSessionTest), ends no token.
  test("a configured owner's tokens, issued and configured, are refused while a start has the owner disabled or no longer declared, and work again as they were after a start that declares the owner enabled; a changed password hash keeps them") { started { (c,db) =>
    val configuredSecret=Wire.secret(); val t=token("b",configuredSecret); val managed=c.copy(staticTokens=List(t)); managed.validate()
    Fixtures.initialize(managed); val auth=new Auth(db,managed)
    def session(): Identity = auth.browser(Fixtures.signIn(auth,LoginRequest("b","synthetic"))._2)
    val issued=auth.mutate(session(),ClientEnvelope(UUID.randomUUID(),Operation.MintToken("issued",List(Scope.Read,Scope.Raw)))).asInstanceOf[Result.Token].result
    /** What the issued and the configured secret authenticate as (the owner, the token's id, its scopes), or the refusal's code. */
    def bearers: List[Either[String,(String,Option[UUID],List[Scope])]] = List(issued.secret.get,configuredSecret).map { secret =>
      try { val identity=auth.bearer(secret); Right((identity.user.id,identity.token.map(_.id),identity.user.scopes)) } catch { case refusal: DomainError => Left(refusal.code) }
    }
    def listed: List[ListedToken] = auth.tokens(session()).tokens
    val working=List(Right(("b",Some(issued.token.id),List(Scope.Read,Scope.Raw))),Right(("b",Some(t.id),List(Scope.Ingest))))
    val refused=List(Left("unauthorized"),Left("unauthorized"))
    assertEquals(bearers,working)
    val before=listed
    assertEquals(before.map(token => (token.info.id,token.source,token.info.revoked)),List((t.id,TokenSource.StaticConfig,false),(issued.token.id,TokenSource.Issued,false)))
    def declared(change: UserConfig => UserConfig): Config = managed.copy(users=managed.users.map(user => if(user.id=="b") change(user) else user))
    // Declared disabled: both are refused. Declared enabled again: both are as they were, in the list too.
    Fixtures.initialize(declared(_.copy(enabled=false)))
    assertEquals(bearers,refused)
    Fixtures.initialize(managed)
    assertEquals(bearers,working); assertEquals(listed,before)
    // No longer declared (a configured token cannot name such an owner, so that declaration has none and the start removes
    // the configured row): the issued token is refused, and is as it was once the owner is declared again.
    Fixtures.initialize(c.copy(users=c.users.filterNot(_.id=="b")))
    assertEquals(bearers,refused)
    Fixtures.initialize(managed)
    assertEquals(bearers,working); assertEquals(listed.filter(_.source==TokenSource.Issued),before.filter(_.source==TokenSource.Issued))
    // Another password hash for the owner: the tokens stay.
    val changed=Files.createTempFile("chronicle-static-",".hash"); Files.writeString(changed,Password.hash("another synthetic".toCharArray))
    Fixtures.initialize(declared(_.copy(passwordHashFile=changed.toString)))
    assertEquals(bearers,working)
  }}
  // Pinned before the credential store's move (slice C1). No operation of the server revokes a configured token (the case
  // above: `forbidden`), so only a row written by other means is marked so. A start writes such a row again as active, with
  // the creation time it had (since the tokens moved, the shared account library's installation of the configured tokens:
  // a row that is not as the declaration has it is written again with its digest, name and scopes, and is active; before,
  // StaticTokens.reconcile's `INSERT INTO ch_tokens(...) ... ON CONFLICT(id) DO UPDATE SET ... revoked=false ...`).
  test("a configured token whose row is marked revoked is refused and listed revoked, and is active again after a start, with its id, source and creation time") { started { (c,db) =>
    val secret=Wire.secret(); val t=token("a",secret); val managed=c.copy(staticTokens=List(t)); managed.validate()
    Fixtures.initialize(managed); val auth=new Auth(db,managed)
    val owner=auth.browser(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2)
    def listed: ListedToken = auth.tokens(owner).tokens match { case List(token) => token; case other => fail(s"one token was to be listed, not ${other.size}") }
    val before=listed
    assertEquals((before.info.id,before.source,before.info.revoked,auth.bearer(secret).token.map(_.id)),(t.id,TokenSource.StaticConfig,false,Some(t.id)))
    assertEquals(db.transaction(x => Sql.exec(x,"UPDATE ponygirls_account_tokens SET revoked=true WHERE id=?",t.id.toString)),1)
    assertEquals(intercept[DomainError](auth.bearer(secret)).code,"unauthorized")
    assertEquals(listed,before.copy(info=before.info.copy(revoked=true)))
    Fixtures.initialize(managed)
    assertEquals(auth.bearer(secret).token.map(_.id),Some(t.id))
    assertEquals(listed,before)
  }}
  // The refusals of a start's installation of the configured tokens are the shared account library's since the tokens
  // moved (slice C2b). The library answers each of them, and a declared id or login that an imperative account has taken,
  // with one code and names no cause, so the start's refusal has one text for all of them
  // (PostgresLifecycle.installationRefused; owner decision Q341), pinned by this case and by no other. Before
  // the move the reconciliation named its cause: "static token ID collision", "static token value collision", "active
  // issued and configured token owner limit". What is refused is as before: here, a configured secret that a stored
  // configured token of another id holds (StaticTokens.reconcile asked `SELECT id FROM ch_tokens WHERE hash=? AND
  // id<>?` before it removed or wrote a row), so a secret moves between two configured ids in two starts.
  test("a configured secret given to another configured id while the row that holds it stands, and two configured secrets swapped, refuse the start, config, with the installation's one text, and change nothing; the secret is moved by two starts") { started { (c,db) =>
    val (firstSecret,secondSecret)=(Wire.secret(),Wire.secret())
    val first=token("a",firstSecret); val second=token("a",secondSecret)
    val both=c.copy(staticTokens=List(first,second)); both.validate()
    Fixtures.initialize(both); val auth=new Auth(db,both)
    def authenticated: List[Option[UUID]] = List(firstSecret,secondSecret).map(secret => scala.util.Try(auth.bearer(secret)).toOption.flatMap(_.token.map(_.id)))
    def stored: List[String] = db.transaction(x => Sql.rows(x,"SELECT id||' '||owner||' '||created_at::text||' '||xmin::text FROM ponygirls_account_tokens ORDER BY id")(_.getString(1)))
    val before=stored
    assertEquals((authenticated,before.size),(List(Some(first.id),Some(second.id)),2))
    // The first token's secret under a new id, the first id no longer configured.
    val moved=first.copy(id=UUID.randomUUID())
    assertEquals(intercept[DomainError](Fixtures.initialize(c.copy(staticTokens=List(moved,second)))),
      DomainError("config","configured users or tokens conflict with stored accounts or tokens (an id, a login or a token's secret already held, or more than 100 tokens of one owner) or with the account schema"))
    assertEquals((authenticated,stored),(List(Some(first.id),Some(second.id)),before))
    // The two secrets swapped between their ids.
    Files.writeString(java.nio.file.Path.of(first.tokenFile),secondSecret); Files.writeString(java.nio.file.Path.of(second.tokenFile),firstSecret)
    assertEquals(intercept[DomainError](Fixtures.initialize(both)).code,"config")
    Files.writeString(java.nio.file.Path.of(first.tokenFile),firstSecret); Files.writeString(java.nio.file.Path.of(second.tokenFile),secondSecret)
    assertEquals((authenticated,stored),(List(Some(first.id),Some(second.id)),before))
    // In two starts: the id that held the secret is removed, then the secret is configured under the new id.
    Fixtures.initialize(c.copy(staticTokens=List(second)))
    assertEquals(authenticated,List(None,Some(second.id)))
    Fixtures.initialize(c.copy(staticTokens=List(moved,second)))
    assertEquals(authenticated,List(Some(moved.id),Some(second.id)))
  }}
  // A configured token's secret is what its token file holds: 43 to 1024 characters of letters, digits and `_+/.=-`
  // (StaticTokens), which need not be of the form of the secrets the server makes (43 characters of base64url). A
  // presented value of either form is looked up; since the tokens moved, by the shared account library under the form
  // Chronicle states for it (ChronicleAccounts.rules, design amendment A7), and a value of neither form is refused
  // without a lookup, with the answer of a secret that no token has.
  test("a configured token whose secret has the token files' form and not the form of the server's own secrets authenticates, a start keeps it, and values of neither form are refused as an unknown secret is") { started { (c,db) =>
    val secret="synthetic.configured+secret/of=the-token-files_form-0123456789abcdefghijk"
    assert(!ponygirls.auth.Secrets.canonical(secret))
    val t=token("a",secret); val managed=c.copy(staticTokens=List(t)); managed.validate()
    Fixtures.initialize(managed); val auth=new Auth(db,managed)
    assertEquals(auth.bearer(secret).token.map(_.id),Some(t.id))
    Fixtures.initialize(managed)
    assertEquals(auth.bearer(secret).token.map(_.id),Some(t.id))
    List("",secret.take(42),secret+" ",secret.replace('.','!'),"s"*1025,Wire.secret()).foreach { presented =>
      assertEquals(intercept[DomainError](auth.bearer(presented)),DomainError("unauthorized","invalid agent credential"),s"a value of ${presented.length} characters")
    }
  }}
  test("R-f S10: configured OperateJobs passes one scope parser, and configuration alone grants and clears it") {
    def configured(scopes: String): Option[StaticTokenConfig] =
      Wire.parse(s"""{"id":"${UUID.randomUUID()}","userId":"a","name":"operator","scopes":$scopes,"tokenFile":"/run/token"}""").as[StaticTokenConfig](using Config.given_Decoder_StaticTokenConfig).toOption
    List("""["OperateJobs"]""","""["Read","OperateJobs","OperateJobs"]""","""["Read","Read","OperateJobs"]""").foreach(scopes => assertEquals(configured(scopes),None,scopes))
    val granted=configured("""["OperateJobs","Read"]""").get
    assertEquals(granted.scopes,List(Scope.Read))
    if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped") }
    val c=Fixtures.config(); val db=new Database(c,IndexProfileCatalog.current(c)); db.initialize()
    db.transaction(x => { Sql.exec(x,"TRUNCATE ponygirls_account_tokens,ch_mutations,ponygirls_account_sessions CASCADE"); () })
    val secret=Wire.secret(); val file=token("a",secret).tokenFile
    def start(t: StaticTokenConfig): (Boolean,String) = {
      val managed=c.copy(staticTokens=List(t)); val started=new Database(managed,IndexProfileCatalog.current(managed))
      try started.initialize() finally started.close()
      db.transaction(x => Sql.one(x,"SELECT 'OperateJobs'=ANY(scopes),created_at::text FROM ponygirls_account_tokens WHERE id=?",t.id.toString)(r => (r.getBoolean(1),r.getString(2))).get)
    }
    val (operating,created)=start(granted.copy(tokenFile=file))
    assert(operating); new Auth(db,c).bearer(secret).requireJobOperator()
    assertEquals(start(configured("""["Read"]""").get.copy(id=granted.id,tokenFile=file)),(false,created))
    assertEquals(intercept[DomainError](new Auth(db,c).bearer(secret).requireJobOperator()),DomainError("forbidden","browser session required"))
    db.close()
  }
}
