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
  def plane(metadata: Metadata,auth: Auth,accounts: Accounts,gate: CredentialGate,hasher: PasswordHasher,clock: DomainClock,attempts: Int): AccountPlane =
    build[AccountPlane](inputs(metadata,auth) ++ new ModuleDef {
      make[AccountService[CheckedIO]].fromValue(accounts.service)
      make[CredentialGate].fromValue(gate)
      make[PasswordHasher].fromValue(hasher)
      make[DomainClock].fromValue(clock)
      make[LoginWindow].fromValue(LoginWindow(attempts))
    })
