package reins

import distage.StandardAxis.Repo
import distage.config.ConfigModuleDef
import distage.plugins.PluginConfig
import distage.{Lifecycle, ModuleDef, TagKK}
import izumi.distage.plugins.PluginDef
import izumi.distage.roles.RoleAppMain
import izumi.distage.roles.bundled.BundledRolesModule
import izumi.distage.roles.model.definition.RoleModuleDef
import izumi.fundamentals.platform.versions.Version
import logstage.LogIO2
import reins.accounts.{Accounts, AccountsConfig}
import reins.http.{Boundary, HttpPlugin, ListenConfig, Listener, Pages, Routes}

object Launcher extends RoleAppMain.LauncherBIO[zio.IO] {
  override protected def pluginConfig: PluginConfig = PluginConfig.const(List(ServerPlugin, RelayPlugin, NetworkPlugin, HttpPlugin))
}

object ServerPlugin extends PluginDef {
  include(roles[zio.IO])
  include(bindings[zio.IO])
  include(new ConfigModuleDef {
    makeConfig[AccountsConfig]("auth")
    makeConfig[GatewayConfig]("gateway")
    makeConfig[ListenConfig]("listen")
  })

  def roles[F[+_, +_]: TagKK]: RoleModuleDef = new RoleModuleDef {
    makeRole[ServerRole[F]]
    include(BundledRolesModule[F[Throwable, _]](version = Version.parse(Wire.Version)))
  }
  def bindings[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[Accounts].tagged(Repo.Dummy).fromResource[AccountsMemory[F]]
    make[Accounts].tagged(Repo.Prod).fromResource[AccountsPostgres[F]]
    make[Pages].from[Pages.Packaged]
    make[Routes].from[Routes.Live[F]]
    make[Listener].fromResource[Listener.Loopback[F]]
  }

  final class AccountsMemory[F[+_, +_]](config: AccountsConfig, boundary: Boundary[F], log: LogIO2[F])
    extends Lifecycle.Of[F[Throwable, _], Accounts](boundary.manage(Accounts.memory(config, event => boundary.serve(log.info(s"Account $event")))))
  final class AccountsPostgres[F[+_, +_]](config: AccountsConfig, boundary: Boundary[F], log: LogIO2[F])
    extends Lifecycle.Of[F[Throwable, _], Accounts](boundary.manage(Accounts.postgres(config, event => boundary.serve(log.info(s"Account $event")))))
}
