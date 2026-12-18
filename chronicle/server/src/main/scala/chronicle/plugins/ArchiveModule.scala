package chronicle.plugins

import chronicle.*
import distage.{ModuleDef,TagKK}
import ponygirls.runtime.CheckedIO

/** The same lifts cover the storage axis (including memory) and the model client selected by the launcher. */
private[chronicle] object ArchiveModule extends ModuleDef {
  include(logic[CheckedIO])
  make[ArchiveSources[CheckedIO]].from[BlockingArchiveSources]
  make[ArchiveAccounts[CheckedIO]].from[BlockingArchiveAccounts]
  make[ArchiveModels[CheckedIO]].from[ArchiveModelCalls]
  make[Application]

  private def logic[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[ArchiveApplication[F]].from[ArchiveApplication.Impl[F]]
  }
}

private[chronicle] object BrowserModule extends ModuleDef {
  include(logic[CheckedIO])
  make[BrowserTests[CheckedIO]].from[BrowserRunRegistry]
  make[BrowserRpc]

  private def logic[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[BrowserDispatch[F]].from[BrowserDispatch.Impl[F]]
  }
}
