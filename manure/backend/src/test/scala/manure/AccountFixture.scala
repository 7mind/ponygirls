package manure

import distage.{Module,ModuleDef,Tag}
import ponygirls.auth.{CredentialGate,PasswordHasher}
import ponygirls.auth.sso.{SignInProviderRegistry,SignInProviders}
import ponygirls.runtime.{CheckedIO,CheckedModule}

/** The fixture already owns the store and gate, so the production account module has only pure bindings to build. */
private[manure] object AccountFixture:
  private def inputs(metadata: Metadata,auth: Auth): ModuleDef = new ModuleDef {
    make[Metadata].fromValue(metadata)
    make[Auth].fromValue(auth)
  }
  private def build[A: Tag](inputs: Module): A = CheckedModule.wire[A](AccountModule.overriddenBy(inputs))

  def accounts(metadata: Metadata,auth: Auth): Accounts = accounts(metadata,auth,LaterParts.classified)
  def accounts(metadata: Metadata,auth: Auth,later: LaterParts): Accounts = build[Accounts](inputs(metadata,auth) ++ new ModuleDef {
    make[LaterParts].fromValue(later)
  })
  /** The registry of a service without a kind of identity providers: what the cases that are not about provider
    * sign-in give their graphs, whose configurations have no `sso` block. */
  val noProviders: SignInProviders[CheckedIO] = new SignInProviderRegistry[CheckedIO](Set.empty)
  private def admitted(metadata: Metadata,auth: Auth,accounts: Accounts,gate: CredentialGate,hasher: PasswordHasher,clock: DomainClock,attempts: Int,
    providers: SignInProviders[CheckedIO]): Module =
    inputs(metadata,auth) ++ new ModuleDef {
      make[AccountService[CheckedIO]].fromValue(accounts.service)
      make[CredentialGate].fromValue(gate)
      make[PasswordHasher].fromValue(hasher)
      make[DomainClock].fromValue(clock)
      make[LoginWindow].fromValue(LoginWindow(attempts))
      make[SignInProviders[CheckedIO]].fromValue(providers)
    }
  def plane(metadata: Metadata,auth: Auth,accounts: Accounts,gate: CredentialGate,hasher: PasswordHasher,clock: DomainClock,attempts: Int): AccountPlane =
    build[AccountPlane](admitted(metadata,auth,accounts,gate,hasher,clock,attempts,noProviders))

  /** The production HTTP module over the exact services, gates and faulting stores the case owns. */
  def http(config: Config,artifacts: Artifacts,catalogue: Catalogue[CheckedIO],auth: Auth,clock: DomainClock,search: Search,
    accounts: Accounts,metadata: Metadata,gate: CredentialGate,hasher: PasswordHasher,models: ServingModels): Http =
    http(config,artifacts,catalogue,auth,clock,search,accounts,metadata,gate,hasher,models,noProviders)
  /** That module with `providers` as the registry of identity providers: the one `auth` was loaded over. */
  def http(config: Config,artifacts: Artifacts,catalogue: Catalogue[CheckedIO],auth: Auth,clock: DomainClock,search: Search,
    accounts: Accounts,metadata: Metadata,gate: CredentialGate,hasher: PasswordHasher,models: ServingModels,providers: SignInProviders[CheckedIO]): Http =
    build[Http](admitted(metadata,auth,accounts,gate,hasher,clock,config.loginRatePerMinutePerIp,providers) ++ HttpModule ++ new ModuleDef {
      make[Config].fromValue(config)
      make[Artifacts].fromValue(artifacts)
      make[ArtifactService[CheckedIO]].fromValue(artifacts.checked)
      make[Catalogue[CheckedIO]].fromValue(catalogue)
      make[SearchService[CheckedIO]].fromValue(search.service)
      make[ServingModels].fromValue(models)
    })
