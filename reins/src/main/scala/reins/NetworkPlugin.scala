package reins

import distage.StandardAxis.Repo
import distage.{ModuleDef, TagKK}
import izumi.distage.plugins.PluginDef

object NetworkPlugin extends PluginDef {
  include(bindings[zio.IO])

  def bindings[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[Tailnets[F]].from[Tailnets.Live[F]]
    // A demonstration account must never control a real tailnet node.
    make[Gateway[F]].tagged(Repo.Dummy).fromResource[Gateway.Dummy[F]]
    make[Gateway[F]].tagged(Repo.Prod).from[UnixGateway[F]]
  }
}
