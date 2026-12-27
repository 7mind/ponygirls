package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import ponygirls.auth.boundary.{ProviderConfig,RuleConfig}

/** Provider sign-in over Chronicle's account units, on every store that has the accounts: what differs in Chronicle
  * from the shared account library's own cases (its contract suites hold the operation and the rows on the four
  * stores). The projection row of an account that a provider sign-in made, by which every route of the archive takes
  * its session; a projection row as a name that no new account takes; the projection row's gate on such an account's
  * token. Through the sign-in dispatcher of a process's account plane (SignInFixtures.signIn), with the `dummy` kind
  * of a mock world. The routes themselves, and a session's end, are ProviderSignInHttpTest's. */
abstract class ProviderSignInContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  import AccountFixtures.*
  import SignInFixtures.{everyone,person,provider}
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  /** A store started under a declaration with provider sign-in, and the `Auth` of a process that serves it with the
    * mock world's providers, over the store's account units. `declare` changes the declaration's users. */
  private def served(providers: Vector[ProviderConfig],rules: Vector[RuleConfig],declare: Config => Config = identity)(run: (ContractStore,Config,Auth) => Unit): Unit =
    adapter.store(Fixtures.config()) { s =>
      val declared=SignInFixtures.withSignIn(declare(switchedOn(s.config)),providers,rules)
      s.lifecycle.start(s.declaration(declared),_ => ())
      SignInFixtures.providers.use { registry => IO.blocking {
        val clock=java.time.Clock.systemUTC()
        run(s,declared,Auth.over(s.accounts,s.mutations,declared,new JobBudget(JobLimits.production,clock),clock,PasswordHashes.Files,registry))
      }}.unsafeRunSync()
    }

  on(StorePart.Accounts)("a first provider sign-in that a rule admits makes the account with its projection row, and the archive takes its session as a configured user's; the next sign-in finds the same account") {
    served(Vector(provider("acme",person("first","subject-1","dana"))),Vector(everyone("acme","admit"))) { (s,_,auth) =>
      val first=SignInFixtures.signIn(auth,"acme","first")
      assertEquals((SignInFixtures.outcome(first),SignInFixtures.user(first)),("ok",Some("dana")))
      val secret=SignInFixtures.session(first)
      val identity=auth.browser(secret)
      assertEquals((identity.user,identity.browser),(UserInfo("dana","dana",everyScope),true))
      assertEquals(auth.refreshBrowser(secret),UserInfo("dana","dana",everyScope))
      assertEquals(auth.tokens(identity).tokens,Nil)
      assert(s.accounts.read(_.enabled("dana")),"the projection row")
      val again=SignInFixtures.signIn(auth,"acme","first")
      assertEquals((SignInFixtures.outcome(again),SignInFixtures.user(again)),("ok",Some("dana")))
      assertEquals(auth.browser(SignInFixtures.session(again)).user.id,"dana")
    }
  }
  on(StorePart.Accounts)("an application that a rule leaves to an administrator has no projection row and no session until it is approved; then its sign-in is taken and the row is there") {
    served(Vector(provider("acme",person("first","subject-2","erin"))),Vector(everyone("acme","review"))) { (s,_,auth) =>
      val applied=SignInFixtures.signIn(auth,"acme","first")
      assertEquals((SignInFixtures.outcome(applied),applied.session),("pending",ponygirls.auth.CookieEffect.Keep))
      assert(!s.accounts.read(_.enabled("erin")),"no projection row for an application")
      val dispatcher=new Dispatcher(auth)
      val administrator=dispatcher.signIn("a",password)
      assertEquals(dispatcher.request("POST","/admin/users/erin/approve",Some(io.circe.Json.obj()),Some(administrator),Some("a")).status,200)
      val admitted=SignInFixtures.signIn(auth,"acme","first")
      assertEquals(SignInFixtures.outcome(admitted),"ok")
      assertEquals(auth.browser(SignInFixtures.session(admitted)).user,UserInfo("erin","erin",everyScope))
      assert(s.accounts.read(_.enabled("erin")),"the projection row of the approved account")
    }
  }
  on(StorePart.Accounts)("a provider's person whose name a projection row holds, of a user that is declared no longer, gets another name") {
    val retired=UserConfig("retired","retired",Fixtures.config().users.head.passwordHashFile,true,false)
    served(Vector(provider("acme",person("namesake","subject-3","retired"))),Vector(everyone("acme","admit")),config => config.copy(users=config.users:+retired)) { (s,declared,_) =>
      // The process that serves declares `retired` no longer: the projection row stays.
      val later=declared.copy(users=declared.users.filterNot(_.id=="retired"))
      s.lifecycle.start(s.declaration(later),_ => ())
      SignInFixtures.providers.use { registry => IO.blocking {
        val clock=java.time.Clock.systemUTC()
        val auth=Auth.over(s.accounts,s.mutations,later,new JobBudget(JobLimits.production,clock),clock,PasswordHashes.Files,registry)
        val namesake=SignInFixtures.signIn(auth,"acme","namesake")
        assertEquals(SignInFixtures.outcome(namesake),"ok")
        val taken=SignInFixtures.user(namesake).get
        assert(taken!="retired" && taken.startsWith("retired"),taken)
        assertEquals(auth.browser(SignInFixtures.session(namesake)).user.id,taken)
      }}.unsafeRunSync()
    }
  }
  on(StorePart.Accounts)("an administrator's disabling of an account that a provider sign-in made refuses the account's scoped token and its session at once, and nothing of them is ended: enabled again, the token is taken") {
    served(Vector(provider("acme",person("first","subject-4","frank"))),Vector(everyone("acme","admit"))) { (s,_,auth) =>
      val secret=SignInFixtures.session(SignInFixtures.signIn(auth,"acme","first"))
      val minted=s.mint(auth,auth.browser(secret),"agent",List(Scope.Read))
      val bearer=minted.secret.get
      assertEquals(auth.bearer(bearer).user,UserInfo("frank","frank",List(Scope.Read)))
      val dispatcher=new Dispatcher(auth)
      val administrator=dispatcher.signIn("a",password)
      dispatcher.setEnabled("a",administrator,"frank",false)
      assertEquals(refusal(auth.bearer(bearer)),bearerRefused)
      assertEquals(refusal(auth.browser(secret)),sessionRefused)
      assertEquals(SignInFixtures.outcome(SignInFixtures.signIn(auth,"acme","first")),"refused")
      dispatcher.setEnabled("a",administrator,"frank",true)
      assertEquals(auth.bearer(bearer).user,UserInfo("frank","frank",List(Scope.Read)))
    }
  }
}
final class ProviderSignInDummyTest extends ProviderSignInContract(MemoryAdapter)
final class ProviderSignInPostgresTest extends ProviderSignInContract(PostgresAdapter)
