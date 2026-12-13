package chronicle

import cats.effect.{Deferred,ExitCode,IO,Outcome,Resource}
import cats.syntax.all.*
import chronicle.plugins.{StoreLaunch,StoreModules}
import distage.{DIKey,Module,Tag}
import io.circe.{Decoder,DecodingFailure,HCursor}
import java.net.InetSocketAddress
import java.nio.file.{Files,Path}
import ponygirls.runtime.StartFailure.stage
import ponygirls.storage.Store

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

private[chronicle] object DarkStoreProcess extends DarkStoreProcess {
  final class Running[A](val address: InetSocketAddress,val root: A,val ended: IO[Outcome[IO,Throwable,ExitCode]])

  def read(path: String): ConfigFile = ConfigFile.parseWith(Wire.parse(Files.readString(Path.of(path))),admit)

  private def admit(cursor: HCursor): Decoder.Result[Store.AxisChoiceDef] = {
    val key=cursor.downField("storage")
    key.focus.flatMap(_.asString).flatMap(Store.choice).collect {
      case Store.Mongo => Store.Mongo
      case Store.ClickHouse => Store.ClickHouse
    }.toRight(DecodingFailure(StorageSelection.invalid,key.history))
  }

  def serve[A: Tag](path: String,plugins: Module,workersEnabled: Boolean,watch: EmbeddingIdentity.Watch,
      inspect: Set[DIKey] => IO[Unit]): Resource[IO,Running[A]] =
    observe[A](path,plugins,workersEnabled,watch,inspect,_ => IO.unit)

  def observe[A: Tag](path: String,plugins: Module,workersEnabled: Boolean,watch: EmbeddingIdentity.Watch,
      inspect: Set[DIKey] => IO[Unit],admitted: InetSocketAddress => IO[Unit]): Resource[IO,Running[A]] = for {
    file <- Resource.eval(stage("config",IO.blocking(read(path))))
    ready <- Resource.eval(Deferred[IO,Running[A]])
    ended <- Resource.eval(Deferred[IO,Outcome[IO,Throwable,ExitCode]])
    serve = Main.servedOwned[A](file,workersEnabled,watch,StoreModules.production ++ plugins,inspect,
      (address,root) => admitted(address) *> ready.complete(new Running(address,root,ended.get)).void)
      .redeem[Outcome[IO,Throwable,ExitCode]](error => Outcome.errored(error),code => Outcome.succeeded(IO.pure(code)))
      .flatMap(ended.complete(_).void).onCancel(ended.complete(Outcome.canceled).void)
    _ <- Resource.make(serve.start)(_.cancel)
    running <- Resource.eval(IO.race(ready.get,ended.get).flatMap {
      case Left(answer) => IO.pure(answer)
      case Right(Outcome.Errored(error)) => IO.raiseError(error)
      case Right(_) => IO.raiseError(DomainError("internal","the process ended before its listener opened"))
    })
  } yield running

  def command(path: String,plugins: Module,operation: StoreLaunch.Command,watch: EmbeddingIdentity.Watch,
      report: String => Unit): IO[Boolean] =
    stage("config",IO.blocking(read(path))).flatMap(file => Main.strict(file,StoreModules.production ++ plugins,operation,watch,report))
}
