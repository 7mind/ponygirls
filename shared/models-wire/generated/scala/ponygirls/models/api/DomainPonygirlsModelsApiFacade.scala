import _root_.baboon.runtime.shared.{BaboonCodecsFacade, BaboonDomainVersion}

package ponygirls.models.api {
  object DomainPonygirlsModelsApiFacade extends BaboonCodecsFacade {
    locally { register(BaboonDomainVersion("ponygirls.models.api", "1.0.0"), _root_.ponygirls.models.api.BaboonCodecsJson, _root_.ponygirls.models.api.BaboonCodecsUeba); () }
  }
}