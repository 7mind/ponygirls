import _root_.baboon.runtime.shared.{BaboonCodecsFacade, BaboonDomainVersion}

package blabber.api {
  object DomainBlabberApiFacade extends BaboonCodecsFacade {
    locally { register(BaboonDomainVersion("blabber.api", "0.2.0"), _root_.blabber.api.BaboonCodecsJson, _root_.blabber.api.BaboonCodecsUeba); () }
  }
}