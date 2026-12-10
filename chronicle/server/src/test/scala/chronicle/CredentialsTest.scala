package chronicle

import chronicle.api.*
import chronicle.storage.memory.MemoryAccountUnits
import ponygirls.auth.{AccountFailure,AccountJson,AccountOrigin}

/** Chronicle's credentials and the account units beneath them, on every store that has the accounts ([[Credentials]],
  * [[AccountUnits]]; slice C3a of the storage ports): a session and a token resolve, each by the shared account
  * library's answer and by its user's projection row; a user whose row any writer disabled is refused at once, at a
  * resolution, at a re-check and at a renewal, and accepted again once the row is enabled; a sign-out ends its
  * session and no other; a unit that is refused leaves nothing, of the library's rows, of the projection or of the
  * security epoch, and an activation that is refused ends its unit whether or not the work catches the refusal; the
  * token list's order and cut; a process whose declaration is older than the last start's is fenced by the projection
  * row (design amendment A4, at a resolution); and of the units themselves, the view of a unit that only reads, which
  * cannot write whatever its work tests it for, and the shared projection row and the mutation mutex, each stated as
  * its effect. The cases go through a process's `Auth` (ContractStore.auth) and, for the units, through the port
  * (ContractStore.accounts). The in-memory leg has three cases of its own, of a unit begun inside an open unit and of
  * a view used after its unit has ended, both of which that store refuses (CredentialsDummyTest). An issued token is
  * arranged by a hook of the store (ContractStore.mint, revoke): the mint and the revocation themselves, with every
  * other mutation of an owner, have their cases in OwnerMutationsContract. Not here, PostgreSQL's alone:
  * a session's end set, moved or passed (no port writes one; PersistentBrowserSessionTest, RunAuthorizationTest), the
  * waits behind a row or a table that a case holds (AccountHttpTest, PersistentBrowserSessionTest), the indexing
  * dispatcher (the in-memory store keeps the owners' indexing choices itself) and the replies of the routes
  * (AccountHttpCharacterisationTest). */
abstract class CredentialsContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  import AccountFixtures.*
  private def store(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  private def started(s: ContractStore,declared: Config): Unit = s.lifecycle.start(s.declaration(declared),_ => ())
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  private def user(id: String,scopes: List[Scope]=everyScope): UserInfo = UserInfo(id,id,scopes)

  on(StorePart.Accounts)("a session resolves to its user with every scope and a configured token to its owner with the token's scopes; a secret that no session and no token has, and a secret of the other kind, are refused") { store { s =>
    val (token,tokenSecret)=configured("b",List(Scope.Read,Scope.Raw))
    val declared=s.config.copy(staticTokens=List(token))
    started(s,declared)
    val auth=s.auth(declared)
    val cookie=signIn(auth,"a")
    val session=auth.browser(cookie)
    assertEquals((session.user,session.browser,session.token),(user("a"),true,None))
    assert(session.session.nonEmpty,"a resolved session names its session")
    assertEquals(auth.accountSession(cookie).map(credential => (credential.userId,credential.browser,credential.tokenId)),Some(("a",true,session.session.get)))
    val bearer=auth.bearer(tokenSecret)
    assertEquals((bearer.user,bearer.browser,bearer.token,bearer.session),(user("b",List(Scope.Read,Scope.Raw)),false,Some(TokenAuthority(token.id,false)),None))
    // A second resolution answers the same identity; a re-check and a renewal accept it.
    assertEquals(auth.browser(cookie),session)
    assertEquals(auth.refreshBrowser(cookie),user("a"))
    assertEquals(auth.tokens(session).tokens,Nil)
    assertEquals(auth.tokens(auth.browser(signIn(auth,"b"))).tokens.map(listed => (listed.info.id,listed.source)),List((token.id,TokenSource.StaticConfig)))
    // A secret that nothing has, a value that is no secret, and each kind presented as the other.
    List(Wire.secret(),"","not a secret",tokenSecret).foreach(presented => assertEquals(refusal(auth.browser(presented)),sessionRefused,s"a session of ${presented.length} characters"))
    List(Wire.secret(),"","not a secret",cookie).foreach(presented => assertEquals(refusal(auth.bearer(presented)),bearerRefused,s"a bearer of ${presented.length} characters"))
    assertEquals(List(Wire.secret(),"",tokenSecret).map(auth.accountSession),List(None,None,None))
    assertEquals(refusal(auth.refreshBrowser(tokenSecret)),sessionRefused)
    // A wrong password and an unknown login are one refusal, by the legacy route's sign-in and by the account route's.
    List("a" -> "another synthetic","nobody" -> password).foreach { (login,offered) =>
      assertEquals(refusal(signIn(auth,login,offered)),Some(DomainError("unauthorized","invalid credentials")),login)
      assertEquals(refusal(routeSignIn(auth,login,offered)),Some(DomainError("unauthorized","invalid credentials")),login)
    }
    // The account route's sign-in establishes a session of its own beside the first.
    val (answered,routed)=routeSignIn(auth,"a")
    assertEquals((answered.id,answered.login,auth.browser(routed).user,auth.browser(cookie)),("a",Some("a"),user("a"),session))
    assert(auth.browser(routed).session!=session.session)
  }}
  on(StorePart.Accounts)("a user whose projection row any writer disabled is refused at once, its session and its token, at a resolution, at a re-check, at a renewal, at a sign-out and at a sign-in, and nothing of the user is ended: once the row is enabled each is accepted as it was; another user is not touched") { store { s =>
    val (token,tokenSecret)=configured("a")
    val declared=s.config.copy(staticTokens=List(token))
    started(s,declared)
    val auth=s.auth(declared)
    val (cookie,identity)=session(auth,"a"); val (other,otherIdentity)=session(auth,"b")
    val bearer=auth.bearer(tokenSecret); val listed=auth.tokens(identity)
    s.disable("a")
    assertEquals(refusal(auth.browser(cookie)),sessionRefused,"a resolution")
    assertEquals(auth.accountSession(cookie),None,"the account plane's resolution")
    assertEquals(refusal(auth.tokens(identity)),sessionRefused,"the re-check of the token list")
    assertEquals(refusal(auth.account(identity,false)),sessionRefused,"the re-check of the account view")
    assertEquals(refusal(auth.refreshBrowser(cookie)),sessionRefused,"a renewal")
    assertEquals(refusal(auth.bearer(tokenSecret)),bearerRefused,"a token's resolution")
    assertEquals(refusal(auth.logout(identity)),Some(DomainError("unauthorized","session revoked")),"a sign-out")
    assertEquals(refusal(signIn(auth,"a")),Some(DomainError("unauthorized","invalid credentials")),"a sign-in")
    assertEquals((auth.browser(other),auth.tokens(otherIdentity).tokens),(otherIdentity,Nil),"another user")
    s.enable("a")
    assertEquals(auth.browser(cookie),identity)
    assertEquals(auth.accountSession(cookie).map(_.userId),Some("a"))
    assertEquals((auth.tokens(identity),auth.refreshBrowser(cookie),auth.bearer(tokenSecret)),(listed,user("a"),bearer))
    assertEquals(auth.account(identity,false)._2.map(_.id),Vector(token.id.toString))
    assertEquals(auth.browser(signIn(auth,"a")).user,user("a"))
  }}
  on(StorePart.Accounts)("a sign-out ends its session and no other: the identity is refused at a resolution, at a re-check, at a renewal and at a second sign-out, and the user's other session and another user's stay as they were") { store { s =>
    val auth=s.auth(s.config)
    val (first,ended)=session(auth,"a"); val (second,kept)=session(auth,"a"); val (other,another)=session(auth,"b")
    assert(ended.session!=kept.session && ended.credentialHash!=kept.credentialHash)
    auth.logout(ended)
    assertEquals(refusal(auth.browser(first)),sessionRefused,"a resolution")
    assertEquals(auth.accountSession(first),None)
    assertEquals(refusal(auth.tokens(ended)),sessionRefused,"the re-check of the token list")
    assertEquals(refusal(auth.account(ended,false)),sessionRefused,"the re-check of the account view")
    assertEquals(refusal(auth.refreshBrowser(first)),sessionRefused,"a renewal")
    assertEquals(refusal(auth.logout(ended)),sessionRefused,"a second sign-out")
    assertEquals(refusal(auth.accountLogout(ended,Vector(AccountJson.actor("b")))),sessionRefused,"an account sign-out: the session is judged before the actor")
    assertEquals((auth.browser(second),auth.tokens(kept).tokens,auth.refreshBrowser(second)),(kept,Nil,user("a")))
    assertEquals(auth.browser(other),another)
    // The account route's sign-out, with its actor: the same end.
    auth.accountLogout(kept,Vector(AccountJson.actor("a")))
    assertEquals(refusal(auth.browser(second)),sessionRefused)
    assertEquals(auth.browser(other),another)
    // A bearer's identity signs nothing out.
    assertEquals(refusal(auth.logout(another.copy(browser=false))),Some(DomainError("forbidden","browser session required")))
    assertEquals(auth.browser(other),another)
  }}
  on(StorePart.Accounts)("an account sign-out that is refused for its actor leaves the session live and the security epoch as it was, whichever actor it names and with none; with its own actor it ends the session and advances the epoch") { store { s =>
    val auth=s.auth(s.config)
    val (cookie,identity)=session(auth,"a")
    val security=s.epochs.security()
    List(Vector(AccountJson.actor("b")) -> "conflict",Vector.empty[String] -> "invalid",Vector(AccountJson.actor("a"),AccountJson.actor("a")) -> "invalid").foreach { (actors,code) =>
      assertEquals(intercept[AccountFailure](auth.accountLogout(identity,actors)).code,code)
      assertEquals(s.epochs.security(),security,s"the security epoch after a sign-out refused $code")
      assertEquals((auth.browser(cookie),auth.tokens(identity).tokens,auth.refreshBrowser(cookie)),(identity,Nil,user("a")),s"the session after a sign-out refused $code")
    }
    auth.accountLogout(identity,Vector(AccountJson.actor("a")))
    assert(s.epochs.security()>security,"a sign-out advances the security epoch")
    assertEquals(refusal(auth.browser(cookie)),sessionRefused)
  }}
  on(StorePart.Accounts)("the token list is the owner's alone: those that are not revoked first, among them the configured before the issued, then by id; it is cut at the owner's limit; the account view lists the same tokens for the same user") { store { s =>
    val (first,_)=configured("a"); val (second,_)=configured("a",List(Scope.Ingest)); val (foreign,_)=configured("b")
    val declared=s.config.copy(staticTokens=List(first,second,foreign))
    started(s,declared)
    val auth=s.auth(declared)
    val (_,owner)=session(auth,"a"); val (_,stranger)=session(auth,"b")
    val issued=List("one","two","three").map(name => s.mint(auth,owner,name,List(Scope.Read)).token.id)
    s.mint(auth,stranger,"foreign",List(Scope.Read))
    s.revoke(auth,owner,issued(1))
    // What the case arranged, in the list's order: (id, configured, revoked).
    def ordered(tokens: List[(java.util.UUID,Boolean,Boolean)]): List[(java.util.UUID,Boolean,Boolean)] = tokens.sortBy((id,configured,revoked) => (revoked,!configured,id.toString))
    def shown: List[(java.util.UUID,Boolean,Boolean)] = auth.tokens(owner).tokens.map(listed => (listed.info.id,listed.source==TokenSource.StaticConfig,listed.info.revoked))
    val arranged=List((first.id,true,false),(second.id,true,false))++issued.map(id => (id,false,id==issued(1)))
    assertEquals(shown,ordered(arranged))
    assertEquals(shown.map(_._3),List(false,false,false,false,true))
    assertEquals(auth.tokens(owner).tokens.map(_.info.scopes).take(2).toSet,Set[List[Scope]](List(Scope.Read),List(Scope.Ingest)))
    val (viewed,tokens)=auth.account(owner,false)
    assertEquals((viewed.id,viewed.login,viewed.enabled,viewed.origin),("a",Some("a"),true,AccountOrigin.Declarative))
    assert(viewed.passwordHash.contains(java.nio.file.Files.readString(java.nio.file.Path.of(declared.users.find(_.id=="a").get.passwordHashFile))),"the account view's user has the credential the user was declared with")
    assertEquals(tokens.map(token => (token.id,token.source,token.revoked)).toList,shown.map((id,configured,revoked) => (id.toString,if(configured) "configured" else "issued",revoked)))
    assertEquals(auth.tokens(stranger).tokens.map(_.source),List(TokenSource.StaticConfig,TokenSource.Issued))
    // To the limit of tokens that are not revoked: the revoked one is beyond the cut.
    val more=List.tabulate(TokenPolicy.maximumPerOwner-4)(n => (s.mint(auth,owner,s"more $n",List(Scope.Read)).token.id,false,false))
    val all=ordered(arranged++more)
    assertEquals(all.size,TokenPolicy.maximumPerOwner+1)
    assertEquals(shown,all.take(TokenPolicy.maximumPerOwner))
    assert(shown.forall(!_._3),"the revoked token is cut")
    assertEquals(auth.account(owner,false)._2.size,TokenPolicy.maximumPerOwner)
  }}
  // Design amendment A4 of the credential store's move, at a resolution. Nothing revokes a token for its owner's state
  // (OwnerTokens.Gated), and the shared account library judges a token's owner by the directory of the process that
  // checks, without the owner's fingerprint: a process whose declaration is older than the last start's, and still has
  // the owner enabled, is not fenced by the library. The owner's projection row fences it: the installing start
  // writes it for every process and every resolution reads it. (At a job mutation: OwnerMutationsContract, and
  // JobOperationsHttpTest on PostgreSQL through the routes.)
  on(StorePart.Accounts)("after a start with another declaration disabled the owner, a process that still declares the owner enabled refuses the owner's tokens at their resolution, configured and issued, and nothing is revoked or removed: after a start that declares the owner enabled again the same tokens resolve") { store { s =>
    val (token,tokenSecret)=configured("a")
    val declared=s.config.copy(staticTokens=List(token))
    started(s,declared)
    val auth=s.auth(declared)
    val issued=s.mint(auth,session(auth,"a")._2,"issued",List(Scope.Read,Scope.Raw))
    def bearers: List[Either[Option[DomainError],(String,Option[java.util.UUID],List[Scope])]] = List(tokenSecret,issued.secret.get).map { secret =>
      try { val identity=auth.bearer(secret); Right((identity.user.id,identity.token.map(_.id),identity.user.scopes)) } catch { case refused: DomainError => Left(Some(refused)) }
    }
    val working=List(Right(("a",Some(token.id),List(Scope.Read))),Right(("a",Some(issued.token.id),List(Scope.Read,Scope.Raw))))
    assertEquals(bearers,working)
    // Another process's start, whose declaration has `a` disabled. `auth` keeps the declaration it began with.
    started(s,declared.copy(users=declared.users.map(user => if(user.id=="a") user.copy(enabled=false) else user)))
    assert(auth.declared.user("a").exists(_.enabled),"the process still declares the owner enabled")
    assertEquals(bearers,List(Left(bearerRefused),Left(bearerRefused)))
    started(s,declared)
    assertEquals(bearers,working)
  }}
  on(StorePart.Accounts)("an imperative account that a sign-up made resolves by its session, with a projection row and a target of its own; a sign-up may not take the id or the login of a user that is no longer declared, whatever its case, nor a name that an account holds") { store { s =>
    val base=switchedOn(s.config)
    // A user that an earlier start declared and this deployment no longer has: its row is kept, disabled. Its id and
    // its login have upper-case letters and a sign-up's name has none: only a comparison without ASCII case finds them.
    val former=base.users.head.copy(id="Former-User",login="Former-Login",admin=false)
    started(s,base.copy(users=base.users:+former))
    started(s,base)
    val auth=s.auth(base); val accounts=new Dispatcher(auth)
    val name=username()
    val cookie=accounts.signUp(name)
    val identity=auth.browser(cookie)
    assertEquals((identity.user,identity.browser),(user(name),true))
    assertEquals(s.queue.owners(name),QueueSnapshot.Owner(name,true,s.catalog.preferred.profile,0L,base.indexingPolicy.defaultEnabled,0L))
    assertEquals(auth.account(identity,false)._1.origin,AccountOrigin.Imperative)
    assertEquals(auth.browser(signIn(auth,name,imperativePassword)).user,user(name))
    // The dispatcher's sign-in, the account route's while the accounts are on: a configured login is handed back to
    // the configured sign-in, any other is the imperative core's; a wrong password is one refusal for both.
    assertEquals(List("a" -> password,name -> imperativePassword).map((login,offered) => auth.browser(accounts.signIn(login,offered)).user),List(user("a"),user(name)))
    assertEquals(List("a",name,"nobody").map(login => accounts.signInReply(login,"another synthetic password").status),List(401,401,401))
    assertEquals(auth.browser(cookie),identity)
    List(name,"former-user","former-login").foreach { taken =>
      val reply=accounts.signUpReply(taken)
      assertEquals((reply.status,reply.body.hcursor.downField("error").get[String]("code").toOption),(409,Some("username-unavailable")),taken)
    }
    // The projection's own answer for each name (AccountUnit.retained). At a sign-up the id is also answered by the
    // library's history of fingerprints, the login by the projection alone.
    assertEquals(s.accounts.write(unit => List("former-user","former-login",name,"former").map(unit.retained)),List(true,true,true,false))
    assert(s.queue.owners.get("Former-User").exists(!_.enabled),"the user that is no longer declared keeps its row, disabled")
  }}
  on(StorePart.Accounts)("the projection row of a user is answered as it stands: its login and its credential while it is enabled, neither once it is disabled, and nothing of a user the store does not know") { store { s =>
    def row(id: String): (Boolean,Option[String],Boolean) = s.accounts.read(unit => (unit.enabled(id),unit.login(id),unit.credential(id).nonEmpty))
    assertEquals(List("a","b","nobody").map(row),List((true,Some("a"),true),(true,Some("b"),true),(false,None,false)))
    s.disable("b")
    assertEquals(List("a","b").map(row),List((true,Some("a"),true),(false,None,false)))
    assertEquals(s.accounts.write(unit => (unit.shared("a"),unit.shared("b"),unit.shared("nobody"),unit.taken("b").nonEmpty,unit.taken("nobody"))),(true,false,false,true,None))
    s.enable("b")
    assertEquals(row("b"),(true,Some("b"),true))
  }}
  on(StorePart.Accounts)("a unit that only reads is given a view that cannot write: the view is no unit that may write and its reads of the library are no store, whatever its work tests them for; it answers the projection row and the library's reads as a unit that may write answers them") { store { s =>
    val auth=s.auth(s.config)
    val (cookie,identity)=session(auth,"a")
    def answers(unit: AccountReading)=(unit.enabled("a"),unit.login("a"),unit.credential("a").nonEmpty,unit.enabled("nobody"),
      unit.accounts.browser(unit.accounts.directory(None,auth.declared),cookie).map(session => (session.userId,session.tokenId)),unit.accounts.tokens("a"))
    val read=s.accounts.read { view =>
      // What the work of a unit that only reads could reach by testing what it is given.
      view match {
        case unit: AccountUnit => fail(s"the view of a unit that only reads is a unit that may write: ${unit.getClass.getName}")
        case _ => ()
      }
      view.accounts match {
        case store: ponygirls.auth.AccountStore => fail(s"the library's reads of a unit that only reads are a store that writes: ${store.getClass.getName}")
        case _ => ()
      }
      answers(view)
    }
    assertEquals(read,(true,Some("a"),true,false,Some(("a",identity.session.get)),Vector.empty))
    assertEquals(s.accounts.write(answers),read)
  }}
  on(StorePart.Accounts)("a unit that may write is atomic: of work that disabled a user's row, ended a session and then threw, nothing exists, the row, the session and the security epoch are as they were; of the same work that returned, all of it exists") { store { s =>
    val auth=s.auth(s.config)
    val (cookie,identity)=session(auth,"b"); val (other,another)=session(auth,"a")
    val security=s.epochs.security()
    final class Abandoned extends RuntimeException("the unit's work gives up")
    def work(unit: AccountUnit): Unit = {
      val credential=unit.taken("b").getOrElse(fail("the user has a projection row"))
      assert(unit.updated("b",credential,false))
      val users=unit.accounts.directory(None,auth.declared)
      unit.accounts.endSession(users,Credentials.credential(identity))
      // The unit reads what it wrote, of the projection and of the library's rows.
      assertEquals((unit.enabled("b"),unit.login("b"),unit.accounts.browser(users,cookie)),(false,None,None))
    }
    intercept[Abandoned](s.accounts.write { unit => work(unit); throw new Abandoned })
    assertEquals(s.epochs.security(),security,"the security epoch after a unit that threw")
    assertEquals((auth.browser(cookie),s.queue.owners("b").enabled,auth.browser(other)),(identity,true,another))
    s.accounts.write(work)
    assert(s.epochs.security()>security)
    assertEquals((refusal(auth.browser(cookie)),s.queue.owners("b").enabled,auth.browser(other)),(sessionRefused,false,another))
    // The row enabled again does not bring the session back: it was ended, not gated.
    s.enable("b")
    assertEquals(refusal(auth.browser(cookie)),sessionRefused)
  }}
  // Each use the work makes of its unit after the refusal reaches the store: only such a use is promised to fail.
  on(StorePart.Accounts)("an activation that is refused for an id or a login that a projection row holds ends its unit, whether or not the work catches the refusal: a later use of the unit by that work fails, also of the library's store and sessions that the unit gave it before, the unit's call raises the store's failure where the work caught the refusal and returned, and nothing of the unit exists, not the row it disabled before, not an advance of the security epoch, not a row of the offered id; an activation of a free id and login takes effect with its unit") { store { s =>
    val security=s.epochs.security()
    val (fresh,another,taken)=(username(),username(),username())
    def refused(id: String,login: String): Unit = {
      // What the work saw before it returned: the unit's call raises, and answers nothing of it.
      var seen=Option.empty[String]
      val raised=intercept[StorageFailure](s.accounts.write { unit =>
        val credential=unit.taken("b").getOrElse(fail("the user has a projection row"))
        assert(unit.updated("b",credential,false))
        // What the unit gave the work before the refusal: the library's store, and the library's sessions over it.
        val borrowed=unit.accounts
        val sessions=borrowed.sessions(() => Vector.empty)
        assertEquals((borrowed.tokens("a"),sessions.sessionOwner(Wire.secret())),(Vector.empty,None))
        // The work catches the refusal, uses its unit again, catches that failure too (the store's own), and returns.
        val code=intercept[AccountFailure](unit.activated(id,login,credential)).code
        val later=List[() => Any](() => unit.enabled("a"),() => unit.updated("c",credential,false),() => unit.accounts.tokens("a"),() => borrowed.tokens("a"),
          () => sessions.sessionOwner(Wire.secret())).map(use => scala.util.Try(use()).isFailure)
        seen=Some(s"the work went on after $code; its later uses of the unit failed: ${later.mkString(", ")}")
      })
      assertEquals(seen,Some("the work went on after username-unavailable; its later uses of the unit failed: true, true, true, true, true"),s"an activation of $id with the login $login")
      assertEquals(raised.failureClass,StorageFailureClass.Fault,s"the unit's call after a refused activation of $id with the login $login")
      assertEquals((s.accounts.read(unit => (unit.enabled("b"),unit.enabled("c"),unit.login(fresh),unit.login(another))),s.queue.owners("b").enabled,s.epochs.security()),((true,true,None,None),true,security),
        s"after the unit of a refused activation of $id with the login $login")
    }
    refused("a",fresh)
    refused(another,"a")
    // A free id and login: the row exists with what the unit wrote before it.
    s.accounts.write { unit =>
      val credential=unit.taken("b").getOrElse(fail("the user has a projection row"))
      assert(unit.updated("b",credential,false))
      unit.activated(taken,taken,credential)
    }
    assertEquals((s.accounts.read(unit => (unit.enabled("b"),unit.login(taken))),s.queue.owners(taken).enabled),((false,Some(taken)),true))
    assert(s.epochs.security()>security)
  }}
  on(StorePart.Accounts)("a unit that shares a user's projection row lets no disabling of the user take effect before it ends: the disabling waits for the unit, which reads the row enabled to its end, and has taken effect once the unit has ended") { store { s =>
    var disabling=Option.empty[Arrival[Unit]]
    s.accounts.write { unit =>
      assert(unit.shared("a"))
      disabling=Some(s.arriving(s.disable("a")))
      assert(unit.enabled("a") && unit.login("a").contains("a"),"the row is as the unit shared it while the unit lasts")
    }
    disabling.get.outcome
    assert(!s.accounts.read(_.enabled("a")),"the disabling took effect after the unit")
    assert(!s.queue.owners("a").enabled)
  }}
  on(StorePart.Accounts)("two units that take the mutation mutex of one owner never overlap: the second takes it once the first has ended, and finds what the first left") { store { s =>
    val order=new java.util.concurrent.ConcurrentLinkedQueue[String]()
    var second=Option.empty[Arrival[Boolean]]
    s.accounts.write { unit =>
      unit.mutex("a")
      second=Some(s.arriving(s.accounts.write { other => other.mutex("a"); order.add("the second unit holds the mutex"); other.enabled("b") }))
      val credential=unit.taken("b").getOrElse(fail("the user has a projection row"))
      assert(unit.updated("b",credential,false))
      order.add("the first unit ends")
    }
    assertEquals(second.get.outcome,false,"the second unit reads what the first left")
    assertEquals(order.toArray.toList,List[AnyRef]("the first unit ends","the second unit holds the mutex"))
  }}
}
/** The in-memory leg, and what only the in-memory store has of its units (MemoryAccountUnits): it runs one unit at a
  * time and keeps no state of before an open unit, so a unit that the work of an open unit begins is refused, whichever
  * the two are, where PostgreSQL runs it as a transaction of its own that reads what ended units wrote; and it refuses
  * a use of a unit's view after the unit has ended, which the port forbids and no store need notice. */
final class CredentialsDummyTest extends CredentialsContract(MemoryAdapter) {
  private def memory(run: ContractStore => Unit): Unit = MemoryAdapter.store(Fixtures.config())(run)
  /** `unit` was begun inside an open unit: the store's refusal of it. */
  private def refusedInside(unit: => Any)(using munit.Location): Unit = assertEquals(intercept[IllegalStateException](unit).getMessage,MemoryAccountUnits.nested)
  private final class Abandoned extends RuntimeException("the unit's work gives up")

  test("in memory a unit begun inside an open unit is refused and answers nothing: a read, a write and the count of the imperative accounts inside a write, a write and a read inside a read; the open unit goes on as it was, and units run again once it has ended, also one that threw") { memory { s =>
    val security=s.epochs.security()
    // The work lets the refusal end it: nothing of the unit exists. (PostgreSQL would answer this read true, the row
    // as ended units left it; the in-memory store has only the unfinished unit's row to answer from.)
    refusedInside(s.accounts.write { unit =>
      assert(unit.updated("b",unit.taken("b").getOrElse(fail("the user has a projection row")),false))
      s.accounts.read(_.enabled("b"))
    })
    assertEquals((s.accounts.read(_.enabled("b")),s.epochs.security()),(true,security))
    // The work goes on after each refusal: the unit is still the open one, and takes effect when its work returns.
    s.accounts.write { unit =>
      assert(unit.updated("b",unit.taken("b").getOrElse(fail("the user has a projection row")),false))
      refusedInside(s.accounts.read(_.enabled("b")))
      refusedInside(s.accounts.write(_.enabled("b")))
      refusedInside(s.lifecycle.activeImperativeAccounts())
      assert(!unit.enabled("b") && unit.enabled("a"),"the open unit reads what it wrote")
    }
    assert(!s.accounts.read(_.enabled("b")) && s.epochs.security()>security,"the unit took effect once its work returned")
    s.accounts.read { view =>
      refusedInside(s.accounts.write(_.mutex("a")))
      refusedInside(s.accounts.read(_.enabled("a")))
      assert(view.enabled("a") && !view.enabled("b"))
    }
    // A unit that threw is no longer open.
    intercept[Abandoned](s.accounts.read(_ => throw new Abandoned))
    intercept[Abandoned](s.accounts.write(_ => throw new Abandoned))
    assertEquals((s.accounts.write(_.enabled("a")),s.accounts.read(_.enabled("a")),s.lifecycle.activeImperativeAccounts()),(true,true,0))
  }}
  test("in memory a use of a unit's view after its unit has ended is refused and changes nothing: of a unit that only reads and of one that may write, whether its work returned or threw, every member of the view, also from the work of a later unit") { memory { s =>
    def afterItsUnit(use: => Any)(using munit.Location): Unit = assertEquals(intercept[IllegalStateException](use).getMessage,MemoryAccountUnits.ended)
    val security=s.epochs.security()
    val reading=s.accounts.read(view => view)
    val returned=s.accounts.write(unit => unit)
    var thrown=Option.empty[AccountUnit]
    intercept[Abandoned](s.accounts.write { unit => thrown=Some(unit); throw new Abandoned })
    List[() => Any](() => reading.enabled("a"),() => reading.login("a"),() => reading.credential("a"),() => reading.accounts).foreach(use => afterItsUnit(use()))
    List(returned,thrown.getOrElse(fail("the unit's work ran"))).foreach { unit =>
      List[() => Any](() => unit.enabled("a"),() => unit.login("a"),() => unit.credential("a"),() => unit.accounts,() => unit.shared("a"),() => unit.sharedActor("a"),() => unit.mutex("a"),
        () => unit.taken("a"),() => unit.retained("a"),() => unit.updated("b","no hash",false),() => unit.activated("nobody-yet","nobody-yet","no hash")).foreach(use => afterItsUnit(use()))
    }
    // Inside a later unit the earlier one's view is as dead: it does not write into the open unit.
    s.accounts.read(_ => afterItsUnit(returned.updated("b","no hash",false)))
    s.accounts.write(_ => afterItsUnit(returned.updated("b","no hash",false)))
    assertEquals((s.accounts.read(view => (view.enabled("a"),view.enabled("b"),view.credential("b").exists(_!="no hash"),view.login("nobody-yet"))),s.epochs.security()),((true,true,true,None),security))
  }}
  test("in memory a start begun inside an open unit is refused and leaves nothing: no job ended superseded, no user's row, no epoch; nor does anything exist of the open unit when its work then throws; the same start is taken once no unit is open") { memory { s =>
    import ArchiveStateFixtures.*
    val archive=s.archive
    // A job of an older revision, Running under its lease, which a start ends superseded; a declaration that disables
    // a user, whose row and whose epoch a start writes.
    val identity=source(); val older=archive.ingest("a",revision(identity,0,question))
    val attempt=claim(s,"a")
    archive.ingest("a",revision(identity,1,answered))
    val disabling=s.config.copy(users=s.config.users.map(user => if(user.id=="c") user.copy(enabled=false) else user))
    def state()=(s.queueRow(older.jobId),s.job(older.jobId),List("a","b","c").map(s.queue.owners(_).enabled),s.epochs.security(),s.epochs.indexing())
    val before=state()
    assertEquals((before._2.state,before._3),(JobState.Running,List(true,true,true)))
    var refusal=Option.empty[Throwable]
    intercept[Abandoned](s.accounts.write { unit =>
      assert(unit.updated("b",unit.taken("b").getOrElse(fail("the user has a projection row")),false))
      refusal=scala.util.Try(s.lifecycle.start(s.declaration(disabling),line => fail(s"a refused start reported $line"))).failed.toOption
      throw new Abandoned
    })
    assertEquals(state(),before,"nothing exists of the start, nor of the unit whose work threw")
    assert(archive.renew(attempt,300),"the claim of the older revision's job is still current")
    assertEquals(refusal.map(failure => (failure.getClass.getName,failure.getMessage)),Some((classOf[IllegalStateException].getName,MemoryAccountUnits.nested)))
    s.lifecycle.start(s.declaration(disabling),_ => ())
    assertEquals((s.job(older.jobId).state,s.job(older.jobId).error,List("a","b","c").map(s.queue.owners(_).enabled)),(JobState.Failed,Some(Jobs.supersededRevision),List(true,true,false)))
    assert(!archive.renew(attempt,300) && s.epochs.security()>before._4)
  }}
}
final class CredentialsPostgresTest extends CredentialsContract(PostgresAdapter)
