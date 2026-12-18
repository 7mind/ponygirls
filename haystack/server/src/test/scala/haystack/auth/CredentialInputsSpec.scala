package haystack.auth

import distage.StandardAxis.World
import haystack.domain.Fault
import ponygirls.auth.{AccountFailure, AccountSnapshot}
import ponygirls.auth.boundary.{CredentialSnapshotContract, DeclaredUserConfig, DigestReader}

abstract class CredentialInputsSpec extends CredentialSnapshotContract {
  protected def load(admin: DeclaredUserConfig, keyFile: String, reader: DigestReader): Auth = {
    val user = UserConfig(admin.id, admin.userType, admin.displayName, admin.tokens.map(t => TokenConfig(t.id, t.hashFile)),
      admin.login, admin.passwordHashFile, admin.enabled, admin.admin)
    val accounts = AccountsConfig(true, Some(keyFile), SignupConfig(false, true, 10), EnrollmentConfig(false, 600), Some("Test"), Vector.empty)
    Auth.withDigests(AuthConfig("test", Vector(user), accounts = Some(accounts)), reader)
  }
  protected def refusePassword(reload: => AccountSnapshot[?]): Unit = assertEquals(intercept[Fault](reload).code, "config")
  protected def refuseKey(reload: => AccountSnapshot[?]): Unit = assertEquals(intercept[AccountFailure](reload).code, "config")
}

final class CredentialInputsDummySpec extends CredentialInputsSpec { protected def world = World.Mock }
final class CredentialInputsFilesSpec extends CredentialInputsSpec { protected def world = World.Real }
