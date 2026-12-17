package reins.http

import cats.effect.unsafe.IORuntime
import distage.{ModuleDef, TagKK}
import izumi.distage.plugins.PluginDef

object HttpPlugin extends PluginDef {
  include(bindings[zio.IO])

  def bindings[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[IORuntime].fromResource[Boundary.Runtime[F]]
    make[Boundary[F]].from[Boundary.Live[F]]
    make[Sockets].from[Sockets.Live[F]]
  }
}
