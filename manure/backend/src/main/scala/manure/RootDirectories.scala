package manure

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import manure.storage.{ConfinedDirectory,ExistingFileAccess,PosixNative,RelativeName,RootLease,RootLeaseKind}
import scala.util.Using

final case class RootDirectories(payload: ConfinedDirectory,lease: RootLease,
  control: Option[ConfinedDirectory],controlLease: Option[RootLease])

object RootDirectories:
  /** The root directories with a lease of the payload root of the exclusive kind: the lease as it was before it had
    * kinds, under which one body runs at a time. For a caller that runs no unit of work of a store under the lease
    * beside another: the root-identity commands, which validate inside their units and hold nothing across them. */
  def resource(config: Config,rejectLegacySqlite: Boolean): Resource[IO,RootDirectories] = resource(config,rejectLegacySqlite,RootLeaseKind.Exclusive)
  /** Physical claims and leases precede JDBC, schema, recovery and HTTP.
    *
    * `kind` is the kind of the lease of the payload root, which the wiring names with the store it selected
    * (`StoreProcess.lease`): every unit of work of the service runs under that lease. The lease of the control
    * directory, under which no unit runs, is of the exclusive kind.
    */
  def resource(config: Config,rejectLegacySqlite: Boolean,kind: RootLeaseKind): Resource[IO,RootDirectories] = for
    _ <- Resource.eval(IO {
      config.validate()
      Require(config.files == ponygirls.storage.Files.Filesystem,"payload-directory-required")
    })
    _ <- Resource.eval(if config.rootBinding == RootBindingMode.Strict then IO.unit
      else IO(System.err.println("manure warning root-binding-mode="+config.rootBinding.label)))
    bridge <- Resource.eval(IO.blocking {
      config.nativeMode match
        case "shared" => PosixNative.shared(config.posixLibrary.get)
        case "linked" => PosixNative.linked()
        case _ => throw DomainError("config")
    })
    payload <- Resource.make(IO.blocking(ConfinedDirectory.open(config.dataDir,bridge)))(root => IO.blocking(root.close()))
    lease <- Resource.make(IO.blocking(payload.lease(kind)))(close)
    control <- config.migrationReceiptDir.traverse { path =>
      Resource.make(IO.blocking(ConfinedDirectory.open(path,bridge)))(root => IO.blocking(root.close()))
    }
    controlLease <- control.traverse { root => Resource.make(IO.blocking(root.lease()))(value => IO.blocking(value.close())) }
    _ <- Resource.eval(IO.blocking {
      if rejectLegacySqlite then
        val legacy=try
          Using.resource(payload.openExistingFile(RelativeName.parse("manure.db"),ExistingFileAccess.ReadOnly))(_ => true)
        catch case _: java.nio.file.NoSuchFileException => false
        Require(!legacy,"migration-required")
    })
  yield RootDirectories(payload,lease,control,controlLease)
  /** Closes a lease as its kind asks to be closed, outside every body and with no monitor held.
    *
    * The exclusive kind is closed on the calling thread, as it always was. The shared kind is closed from a thread of
    * class `java.lang.Thread` that is started for the close and that nothing else holds. A shared close waits on a
    * monitor, and on a native image the runtime's wait, when an interrupt reaches the waiting thread after the signal,
    * takes the monitor again and only then calls `interrupt` of that thread's own class (Substrate VM's
    * `JavaMonitorConditionObject.await`; HotSpot's wait calls nothing of the thread's). The lease's rule for callers
    * is therefore that the thread that asks for a shared close is not of a class whose `interrupt` or `isInterrupted`
    * waits or throws. A thread of the effect runtime is of whatever class that runtime gives it; this one is of the
    * JDK's own, and nobody can interrupt it. The caller waits for it holding nothing, and takes its failure.
    */
  private[manure] def close(lease: RootLease): IO[Unit] = lease.kind match
    case RootLeaseKind.Exclusive => IO.blocking(lease.close())
    case RootLeaseKind.Shared => IO.blocking {
      val failure = new java.util.concurrent.atomic.AtomicReference[Throwable](null)
      val work: Runnable = () => try lease.close() catch case error: Throwable => failure.set(error)
      val closer = new Thread(work,"manure-root-lease-close")
      closer.start()
      var interrupted = false
      var joined = false
      while !joined do
        try { closer.join(); joined = true }
        catch case _: InterruptedException => interrupted = true
      if interrupted then Thread.currentThread().interrupt()
      Option(failure.get).foreach(error => throw error)
    }

trait RootAuthorityProvider:
  def resource(path: java.nio.file.Path): Resource[IO,RootVolumeAuthority]

object RootAuthorityProvider:
  def kubernetes(settings: KubernetesRootConfig): RootAuthorityProvider = new RootAuthorityProvider:
    def resource(path: java.nio.file.Path): Resource[IO,RootVolumeAuthority] =
      KubernetesRootAuthority.resource(settings,path,new KernelRootMounts(java.nio.file.Path.of("/proc/self/mountinfo")))
        .map(identity[RootVolumeAuthority])
  def configured(config: Config): RootAuthorityProvider =
    kubernetes(config.rootAuthority.getOrElse(throw DomainError("authority-required")))
