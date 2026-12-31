import _root_.baboon.runtime.shared.{BaboonCodecsFacade, BaboonDomainVersion}

package ponygirls.accounts.api {
  object DomainPonygirlsAccountsApiFacade extends BaboonCodecsFacade {
    locally { register(BaboonDomainVersion("ponygirls.accounts.api", "1.0.0"), _root_.ponygirls.accounts.api.BaboonCodecsJson, _root_.ponygirls.accounts.api.BaboonCodecsUeba); () }
  }
}