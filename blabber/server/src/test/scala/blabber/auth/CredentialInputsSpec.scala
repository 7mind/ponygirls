package blabber.auth

import blabber.domain.ConfigFault
import distage.StandardAxis.World
import ponygirls.auth.AccountSnapshot
import ponygirls.auth.boundary.{CredentialSnapshotContract, DeclaredUserConfig, DigestReader, ImperativeAccountsConfig}

abstract class CredentialInputsSpec extends CredentialSnapshotContract {
  protected def load(admin: DeclaredUserConfig, keyFile: String, reader: DigestReader): BlabberAuth = {
    val accounts = ImperativeAccountsConfig(true, Some(keyFile), false, true, 10, false, 600, Some("Test"), Vector.empty)
    BlabberAuth.withDigests(AuthConfig(Vector(admin), Vector.empty, true, Vector.empty, Vector.empty, Vector.empty, accounts), reader)
  }
  protected def refusePassword(reload: => AccountSnapshot[?]): Unit =
    assert(intercept[ConfigFault](reload).message.contains("auth.users.passwordHashFile"))
  protected def refuseKey(reload: => AccountSnapshot[?]): Unit =
    assert(intercept[ConfigFault](reload).message.contains("auth.accounts"))
}

final class CredentialInputsDummySpec extends CredentialInputsSpec { protected def world = World.Mock }
final class CredentialInputsFilesSpec extends CredentialInputsSpec { protected def world = World.Real }
