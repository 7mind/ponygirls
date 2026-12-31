package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import ponygirls.auth.{AccountEvent,AccountEventKind,ReconciledAction}
import ponygirls.auth.boundary.{ProviderConfig,RuleConfig}
import ponygirls.auth.sso.SignInProviders
import ponygirls.runtime.CheckedIO
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** Provider sign-in over Chronicle's account units, on every store that has the accounts: what differs in Chronicle
  * from the shared account library's own cases (its contract suites hold the operation and the rows on the four
  * stores). The projection row of an account that a provider sign-in made, by which every route of the archive takes
  * its session; a projection row as a name that no new account takes; the projection row's gate on such an account's
  * token; and a start under a configuration that assigns identities to declared users, which ends what those
  * identities signed in to before (the accounts' part of a start, Auth.reconcile), and what it leaves of their
  * projection rows. Through the sign-in dispatcher of a process's account plane (SignInFixtures.signIn), with the `dummy` kind
  * of a mock world. The routes themselves, a session's end and the start as `Main` makes it are ProviderSignInHttpTest's. */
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

  // ---- a start under a configuration that assigns identities to declared users ----

  /** The persons of these cases: each has an identity of the provider `corp` and a declared user of its name. */
  private val persons=List("alice","bob","carol")
  private def code(person: String): String = s"code-of-$person"
  private def subject(person: String): String = s"subject-of-$person"
  /** Another person of `corp`, who reports bob's name and whose identity no configuration assigns. */
  private val namesake=person("code-of-another-bob","subject-of-another-bob","bob")
  /** A process on a store, and the events that the writer of its start was given, in their order. */
  private final class Started(val auth: Auth,val ended: Vector[AccountEvent])
  /** A start of a process that declares `declared`, as `Main` makes one before it listens: the archive's start, then
    * the accounts' part of it (Auth.reconcile) with a writer that keeps what it is given, where `Http` gives the
    * writer of its line. The process's `Auth` is the one the routes judge by. */
  private def started(s: ContractStore,declared: Config,registry: SignInProviders[CheckedIO],clock: java.time.Clock): Started = {
    s.lifecycle.start(s.declaration(declared),_ => ())
    val auth=Auth.over(s.accounts,s.mutations,declared,new JobBudget(JobLimits.production,clock),clock,PasswordHashes.Files,registry)
    val written=new java.util.concurrent.ConcurrentLinkedQueue[AccountEvent]
    AccountPlane.resource(auth).use(plane => auth.reconcile(plane.api,event => IO { written.add(event); () })).unsafeRunSync()
    new Started(auth,written.asScala.toVector)
  }
  /** The event of an account that a start ended for the declared user `by`, whom configuration assigns its identity to. */
  private def ended(account: String,action: ReconciledAction,by: String): AccountEvent =
    AccountEvent(AccountEventKind.SsoSuperseded,None,Some(account),Some(action.text),AccountEvent.Installation,Some("corp"),Some(by))
  /** A store as a process left it whose configuration declares the persons' users and assigns no identity, and sends
    * everybody of `corp` to an administrator: alice applied, and `alice-2` waits; bob applied and was approved, and
    * nobody signed in to `bob-2`; carol applied, was approved and signed in to `carol-2` at a later instant, and
    * `used` is what she did with that session. `run` is given the store, the start of a process whose configuration
    * assigns each identity to the declared user of its person's name, carol's session and what `used` answered. */
  private def assigned[A](used: (ContractStore,Auth,String) => A)(run: (ContractStore,() => Started,String,A) => Unit): Unit =
    adapter.store(Fixtures.config()) { s =>
      SignInFixtures.providers.use { registry => IO.blocking {
        val clock=new StoreClock(java.time.Instant.now())
        val own=switchedOn(s.config)
        def declaring(identities: String => Vector[UserIdentityConfig]): Config = SignInFixtures.withSignIn(
          own.copy(users=own.users++persons.map(person => UserConfig(person,person,own.users.head.passwordHashFile,true,false,identities(person)))),
          Vector(provider("corp",(persons.map(person => SignInFixtures.person(code(person),subject(person),person)):+namesake)*)),Vector(everyone("corp","review")))
        val before=started(s,declaring(_ => Vector.empty),registry,clock)
        assertEquals(before.ended,Vector.empty,"a start without an assigned identity")
        val applied=persons.map(person => SignInFixtures.signIn(before.auth,"corp",code(person)))
        assertEquals(applied.map(answer => (SignInFixtures.outcome(answer),SignInFixtures.user(answer))),persons.map(person => ("pending",Some(s"$person-2"))))
        val dispatcher=new Dispatcher(before.auth)
        val administrator=dispatcher.signIn("a",password)
        // Each name had to avoid a declared user's: the administrator confirms that the applicant is another person.
        List("bob","carol").foreach { person =>
          assertEquals(dispatcher.request("POST",s"/admin/users/$person-2/approve",Some(Json.obj("distinctFrom"->Json.fromString(person))),Some(administrator),Some("a")).status,200,person)
        }
        // Carol's second exchange with the provider is at another instant than her application.
        clock.advance(1.minute)
        val session=SignInFixtures.session(SignInFixtures.signIn(before.auth,"corp",code("carol")))
        assertEquals(before.auth.browser(session).user.id,"carol-2")
        val held=used(s,before.auth,session)
        run(s,() => started(s,declaring(person => Vector(UserIdentityConfig("corp",None,subject(person)))),registry,clock),session,held)
      }}.unsafeRunSync()
    }

  on(StorePart.Accounts)("a start under a configuration that assigns identities to declared users ends what those identities signed in to before, before any request: an application and an approved account that nobody signed in to are deleted, an account that was signed in to is disabled, and neither its session nor its token is taken; the writer is given the three events, and the users list has the third account alone, superseded") {
    assigned { (s,auth,session) =>
      val token=s.mint(auth,auth.browser(session),"agent",List(Scope.Read)).secret.get
      assertEquals(auth.bearer(token).user.id,"carol-2")
      token
    } { (_,start,session,token) =>
      val process=start()
      val auth=process.auth
      assertEquals(refusal(auth.browser(session)),sessionRefused,"the session of the account that was signed in to")
      assertEquals(refusal(auth.bearer(token)),bearerRefused,"its token")
      assertEquals(process.ended,Vector(ended("alice-2",ReconciledAction.Deleted,"alice"),ended("bob-2",ReconciledAction.Deleted,"bob"),ended("carol-2",ReconciledAction.Disabled,"carol")))
      // The first request of an administrator: its list finds nothing left to end.
      val dispatcher=new Dispatcher(auth)
      val listed=dispatcher.request("GET","/admin/users",None,Some(dispatcher.signIn("a",password)),None)
      assertEquals((listed.status,listed.events),(200,Vector.empty))
      val imperative=listed.body.hcursor.downField("users").values.toVector.flatten.map(_.hcursor).filter(_.get[String]("source").contains("imperative"))
      assertEquals(imperative.map(user => (user.get[String]("id").toOption,user.get[String]("status").toOption,user.downField("superseded").get[String]("by").toOption)),
        Vector((Some("carol-2"),Some("disabled"),Some("carol"))))
      // The identity signs in the declared user, and nothing else.
      val declared=SignInFixtures.signIn(auth,"corp",code("carol"))
      assertEquals((SignInFixtures.outcome(declared),SignInFixtures.user(declared)),("ok",Some("carol")))
      assertEquals(auth.browser(SignInFixtures.session(declared)).user.id,"carol")
    }
  }
  // Chronicle retains every name that was active (ChronicleSessions.retained): of an account that was active, only
  // one that its identity's row shows nobody signed in to is deleted, whatever it holds.
  on(StorePart.Accounts)("the projection row of an account that a start deleted and of one that it superseded is disabled and stays, its name retained, and the next start enables neither and ends nothing more; an approved account that nobody signed in to is deleted, and one that was signed in to is kept, disabled, also when it holds nothing any more, and no administrator deletes it; the name of the deleted account is given to no other person") {
    assigned((_,auth,session) => auth.logout(auth.browser(session))) { (s,start,_,_) =>
      def rows: List[Option[Boolean]] = List("alice-2","bob-2","carol-2").map(account => s.queue.owners.get(account).map(_.enabled))
      assertEquals(rows,List(None,Some(true),Some(true)),"before the start: an application has no projection row")
      val process=start()
      assertEquals(process.ended,Vector(ended("alice-2",ReconciledAction.Deleted,"alice"),ended("bob-2",ReconciledAction.Deleted,"bob"),ended("carol-2",ReconciledAction.Disabled,"carol")))
      assertEquals(rows,List(None,Some(false),Some(false)))
      assertEquals(s.accounts.write(unit => List("alice-2","bob-2","carol-2").map(unit.retained)),List(false,true,true))
      // Nor does an administrator delete the account that was signed in to: its name is retained.
      val dispatcher=new Dispatcher(process.auth)
      val administrator=dispatcher.signIn("a",password)
      val listed=dispatcher.request("GET","/admin/users",None,Some(administrator),None).body.hcursor.downField("users").values.toVector.flatten.map(_.hcursor)
      assertEquals(listed.filter(_.get[String]("id").contains("carol-2")).map(_.get[Boolean]("deletable").toOption),Vector(Some(false)))
      assertEquals(dispatcher.request("POST","/admin/users/carol-2/delete",Some(Json.obj()),Some(administrator),Some("a")).status,403)
      // The name of the deleted account is given to nobody else: another person of that reported name gets the next.
      val another=SignInFixtures.signIn(process.auth,"corp","code-of-another-bob")
      assertEquals((SignInFixtures.outcome(another),SignInFixtures.user(another)),("pending",Some("bob-3")))
      assertEquals(start().ended,Vector.empty,"the next start")
      assertEquals(rows,List(None,Some(false),Some(false)),"after the next start")
    }
  }
}
final class ProviderSignInDummyTest extends ProviderSignInContract(MemoryAdapter)
final class ProviderSignInPostgresTest extends ProviderSignInContract(PostgresAdapter)
