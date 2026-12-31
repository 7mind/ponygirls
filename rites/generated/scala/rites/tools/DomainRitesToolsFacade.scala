import _root_.baboon.runtime.shared.{BaboonCodecsFacade, BaboonDomainVersion}

package rites.tools {
  object DomainRitesToolsFacade extends BaboonCodecsFacade {
    locally { register(BaboonDomainVersion("rites.tools", "0.1.0"), _root_.rites.tools.BaboonCodecsJson, _root_.rites.tools.BaboonCodecsUeba); () }
  }
}