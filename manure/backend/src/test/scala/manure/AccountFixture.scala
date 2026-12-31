package manure

import distage.{Module,ModuleDef,Tag}
import ponygirls.auth.{AttemptLimiter,CredentialGate,PasswordHasher}
import ponygirls.auth.sso.{IdentityProviders,MemoryHosts,SignInProviderRegistry,SignInProviders}
import ponygirls.runtime.{CatsIOInjector,CheckedIO,CheckedModule}

/** The fixture already owns the store and gate, so the production account module has only pure bindings to build. */
private[manure] object AccountFixture:
  private def inputs(metadata: Metadata,auth: Auth): ModuleDef = new ModuleDef {
    make[Metadata].fromValue(metadata)
    make[Auth].fromValue(auth)
  }
  /** What a command gives the dispatcher of the imperative accounts beside the store and the directory. */
  private def process(gate: CredentialGate,hasher: PasswordHasher,clock: DomainClock,attempts: Int,providers: SignInProviders[CheckedIO]): ModuleDef = new ModuleDef {
    make[CredentialGate].fromValue(gate)
    make[PasswordHasher].fromValue(hasher)
    make[DomainClock].fromValue(clock)
    make[LoginWindow].fromValue(LoginWindow(attempts))
    make[SignInProviders[CheckedIO]].fromValue(providers)
  }
  private def build[A: Tag](inputs: Module): A = CheckedModule.wire[A](AccountModule.overriddenBy(inputs))
  /** The gate of the account services that are built by themselves ([[accounts]]): nothing enters it. */
  private lazy val idle: CredentialGate =
    import cats.effect.unsafe.implicits.global
    CredentialGate.resource.use(cats.effect.IO.pure).unsafeRunSync()

  def accounts(metadata: Metadata,auth: Auth): Accounts = accounts(metadata,auth,LaterParts.classified)
  /** The account service of a store and a directory, by itself. Its start reconciles through the dispatcher of the
    * imperative accounts ([[AccountService.initialize]]), so its graph holds one: over a gate, a hasher, a sign-in
    * window and a registry of its own, of which a start uses none, and over the clock of a command, by which a start
    * that ends an account dates the row. A case that serves requests gives its own to [[plane]] and [[http]], and
    * one whose start is to end an account takes the service and the adapter of one graph ([[service]]). */
  def accounts(metadata: Metadata,auth: Auth,later: LaterParts): Accounts =
    build[Accounts](inputs(metadata,auth) ++ process(idle,PasswordHasher.Pbkdf2,SystemDomainClock,AttemptLimiter.SignInRequestsPerAddress,noProviders) ++ new ModuleDef {
      make[LaterParts].fromValue(later)
    })
  /** The registry of a service without a kind of identity providers: what the cases that are not about provider
    * sign-in give their graphs, whose configurations have no `sso` block. */
  val noProviders: SignInProviders[CheckedIO] = new SignInProviderRegistry[CheckedIO](Set.empty)
  /** A registry of a mock world while `body` runs: the kinds of a production command and the kind `dummy`, which asks
    * nobody, over a transport at which nobody answers. */
  def mockProviders[A](body: SignInProviders[CheckedIO] => A): A =
    import cats.effect.unsafe.implicits.global
    val graph = IdentityProviders.module ++ new ModuleDef { make[MemoryHosts].fromValue(MemoryHosts(Map.empty)) }
    val roots = distage.PlannerInput(graph,distage.Activation(distage.StandardAxis.World -> distage.StandardAxis.World.Mock),distage.DIKey[SignInProviders[CheckedIO]])
    val (registry,release) = CatsIOInjector().produce(roots).toCats[cats.effect.IO].map(_.get[SignInProviders[CheckedIO]]).allocated.unsafeRunSync()
    try body(registry) finally release.unsafeRunSync()
  private def admitted(metadata: Metadata,auth: Auth,accounts: Accounts,gate: CredentialGate,hasher: PasswordHasher,clock: DomainClock,attempts: Int,
    providers: SignInProviders[CheckedIO]): Module =
    inputs(metadata,auth) ++ process(gate,hasher,clock,attempts,providers) ++ new ModuleDef {
      make[AccountService[CheckedIO]].fromValue(accounts.service)
    }
  def plane(metadata: Metadata,auth: Auth,accounts: Accounts,gate: CredentialGate,hasher: PasswordHasher,clock: DomainClock,attempts: Int): AccountPlane =
    build[AccountPlane](admitted(metadata,auth,accounts,gate,hasher,clock,attempts,noProviders))

  /** What the production HTTP module is built over beside the accounts. */
  private def adapter(config: Config,artifacts: Artifacts,catalogue: Catalogue[CheckedIO],search: Search,models: ServingModels): Module = HttpModule ++ new ModuleDef {
    make[Config].fromValue(config)
    make[Artifacts].fromValue(artifacts)
    make[ArtifactService[CheckedIO]].fromValue(artifacts.checked)
    make[Catalogue[CheckedIO]].fromValue(catalogue)
    make[SearchService[CheckedIO]].fromValue(search.service)
    make[ServingModels].fromValue(models)
  }
  /** The production HTTP module over the exact services, gates and faulting stores the case owns. */
  def http(config: Config,artifacts: Artifacts,catalogue: Catalogue[CheckedIO],auth: Auth,clock: DomainClock,search: Search,
    accounts: Accounts,metadata: Metadata,gate: CredentialGate,hasher: PasswordHasher,models: ServingModels): Http =
    http(config,artifacts,catalogue,auth,clock,search,accounts,metadata,gate,hasher,models,noProviders)
  /** That module with `providers` as the registry of identity providers: the one `auth` was loaded over. */
  def http(config: Config,artifacts: Artifacts,catalogue: Catalogue[CheckedIO],auth: Auth,clock: DomainClock,search: Search,
    accounts: Accounts,metadata: Metadata,gate: CredentialGate,hasher: PasswordHasher,models: ServingModels,providers: SignInProviders[CheckedIO]): Http =
    build[Http](admitted(metadata,auth,accounts,gate,hasher,clock,config.loginRatePerMinutePerIp,providers) ++ adapter(config,artifacts,catalogue,search,models))
  /** The account service and the adapter of one graph, as a command has them: the start of the one and the requests
    * of the other go through one dispatcher, by one clock and over one registry. */
  final class Service(val accounts: Accounts,val http: Http)
  def service(config: Config,artifacts: Artifacts,catalogue: Catalogue[CheckedIO],auth: Auth,clock: DomainClock,search: Search,
    metadata: Metadata,gate: CredentialGate,hasher: PasswordHasher,models: ServingModels,providers: SignInProviders[CheckedIO]): Service =
    build[Service](inputs(metadata,auth) ++ process(gate,hasher,clock,config.loginRatePerMinutePerIp,providers) ++ adapter(config,artifacts,catalogue,search,models) ++ new ModuleDef {
      make[LaterParts].fromValue(LaterParts.classified)
      make[Service]
    })
