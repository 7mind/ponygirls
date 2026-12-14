package chronicle.plugins

import cats.effect.{IO,Resource}
import chronicle.*
import distage.*
import ponygirls.retrieval.AdoptedManifest
import scala.concurrent.duration.FiniteDuration

/** Acquiring `waited` answers the readiness probe; its result is a synchronous read of the last saved adoption.
  * The process runs the read in the identity stage's blocking step and releases the resource before asking the
  * service or building anything. `command` opens a separate archive with the resolved configuration and identity. */
private[chronicle] final class StoreProcess(val waited: Resource[IO,() => Option[AdoptedManifest]],
    val command: Option[(Config,EmbeddingResolution,String => Unit) => Resource[IO,CommandArchive]])

private[chronicle] final class CommandArchive(val lifecycle: ArchiveLifecycle,val declaration: ArchiveDeclaration,
    val count: (List[String],String => Unit) => IO[Boolean],val fill: (FiniteDuration,String => Unit) => IO[Boolean],
    val verify: (Boolean,SearchVerify.Reporting) => IO[Boolean])

private[chronicle] object CommandArchive {
  /** The candidates of the command's arguments: each a profile id of 64 lower-case hexadecimal digits, and none
    * given twice; `invalid` otherwise. Nothing is read to tell: the command judges its arguments before it reads
    * its configuration or the database. */
  def candidates(arguments: List[String]): List[String] = {
    Check(arguments.forall(_.matches("[0-9a-f]{64}")),"invalid","a candidate is a profile id of 64 lower-case hexadecimal digits")
    Check(arguments.distinct.size==arguments.size,"invalid","a candidate is given once")
    arguments
  }
}

private[chronicle] object StoreModules {
  // Explicit registration for native executables. The same choice supplies the start and the serving graph.
  val production: Module = new ModuleDef {
    include(ChroniclePlugin)
    include(PostgresStore)
    include(MemoryStore)
    include(MongoStore)
    include(ClickHouseStore)
  }

  def launch(file: ConfigFile,graph: Module,activation: Activation): Resource[IO,StoreLaunch] =
    Resource.eval(IO.fromOption(file.nativeStore)(DomainError("config","a native storage choice is required"))).flatMap { selected =>
      ChronicleInjector().produceGet[StoreLaunch](launchInputs(file,selected,graph),activation).toCats[IO]
    }

  private def launchInputs(file: ConfigFile,selected: NativeStoreSettings,graph: Module): Module = graph ++ new ModuleDef {
    make[ConfigFile].fromValue(file)
    make[NativeStoreSettings].fromValue(selected)
  }

  def process(file: ConfigFile,graph: Module,activation: Activation): Resource[IO,StoreProcess] =
    ChronicleInjector().produceGet[StoreProcess](graph ++ new ModuleDef {
      make[ConfigFile].fromValue(file)
    },activation).toCats[IO]
}
