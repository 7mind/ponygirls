package chronicle

import cats.effect.{IO,Resource}
import chronicle.plugins.StoreLaunch
import distage.{DIKey,Module,Tag}
import java.net.InetSocketAddress

/** An owned test fixture supplies its store module, never an activation. The configuration path chooses the
  * store and settings. The test owns the backing server, and the Resource owns the graph and listener. */
private[chronicle] trait DarkStoreProcess {
  def read(path: String): ConfigFile

  /** Inspect the exact serving plan before its resources are produced. Root `A` is read from the serving
    * graph itself; it may be used for contracts only while the resource is held. */
  def serve[A: Tag](path: String,plugins: Module,workersEnabled: Boolean,watch: EmbeddingIdentity.Watch,
      inspect: Set[DIKey] => IO[Unit]): Resource[IO,DarkStoreProcess.Running[A]]

  def command(path: String,plugins: Module,operation: StoreLaunch.Command,watch: EmbeddingIdentity.Watch,
      report: String => Unit): IO[Boolean]
}

private[chronicle] object DarkStoreProcess {
  final class Running[A](val address: InetSocketAddress,val root: A)
}
