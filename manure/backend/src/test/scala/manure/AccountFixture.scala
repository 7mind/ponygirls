package manure

import distage.{Module,ModuleDef,Tag}
import ponygirls.auth.{CredentialGate,PasswordHasher}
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
  private def admitted(metadata: Metadata,auth: Auth,accounts: Accounts,gate: CredentialGate,hasher: PasswordHasher,clock: DomainClock,attempts: Int): Module =
    inputs(metadata,auth) ++ new ModuleDef {
      make[AccountService[CheckedIO]].fromValue(accounts.service)
      make[CredentialGate].fromValue(gate)
      make[PasswordHasher].fromValue(hasher)
      make[DomainClock].fromValue(clock)
      make[LoginWindow].fromValue(LoginWindow(attempts))
    }
  def plane(metadata: Metadata,auth: Auth,accounts: Accounts,gate: CredentialGate,hasher: PasswordHasher,clock: DomainClock,attempts: Int): AccountPlane =
    build[AccountPlane](admitted(metadata,auth,accounts,gate,hasher,clock,attempts))

  /** The production HTTP module over the exact services, gates and faulting stores the case owns. */
  def http(config: Config,artifacts: Artifacts,catalogue: Catalogue[CheckedIO],auth: Auth,clock: DomainClock,search: Search,
    accounts: Accounts,metadata: Metadata,gate: CredentialGate,hasher: PasswordHasher,models: ServingModels): Http =
    build[Http](admitted(metadata,auth,accounts,gate,hasher,clock,config.loginRatePerMinutePerIp) ++ HttpModule ++ new ModuleDef {
      make[Config].fromValue(config)
      make[Artifacts].fromValue(artifacts)
      make[ArtifactService[CheckedIO]].fromValue(artifacts.checked)
      make[Catalogue[CheckedIO]].fromValue(catalogue)
      make[SearchService[CheckedIO]].fromValue(search.service)
      make[ServingModels].fromValue(models)
    })
