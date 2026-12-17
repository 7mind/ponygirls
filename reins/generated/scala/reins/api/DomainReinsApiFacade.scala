import _root_.baboon.runtime.shared.{BaboonCodecsFacade, BaboonDomainVersion}

package reins.api {
  object DomainReinsApiFacade extends BaboonCodecsFacade {
    locally { register(BaboonDomainVersion("reins.api", "0.1.0"), _root_.reins.api.BaboonCodecsJson, _root_.reins.api.BaboonCodecsUeba); () }
  }
}