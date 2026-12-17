package reins

import distage.{ModuleDef, TagKK}
import izumi.distage.plugins.PluginDef

object RelayPlugin extends PluginDef {
  include(bindings[zio.IO])

  def bindings[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[Relay[F]].fromResource[Relay.Live[F]]
  }
}
