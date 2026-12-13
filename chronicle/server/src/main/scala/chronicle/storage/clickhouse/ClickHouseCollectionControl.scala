package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.{Config, NativeStoreSettings}
import chronicle.plugins.StoreLaunch
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.clickhouse.{ClickHouseFailure, Collected, CollectionInterrupted, CollectionNotPermitted}
import ponygirls.runtime.StartFailure
import scala.concurrent.duration.FiniteDuration

/** Physical collection is deliberately separate from the logical upkeep lanes. This control has no pass of its own. */
private[chronicle] object ClickHouseCollectionControl {
  import ClickHouseCollectionInventory.Snapshot

  val CommandName = "collect-store"

  enum Reason(val code: String, val text: String) {
    case Unavailable extends Reason("collection-unavailable", "no guarded ClickHouse collection capability is installed")
    case WrongStore extends Reason("config", "collect-store requires ClickHouse")
    case Arguments extends Reason("invalid", "collect-store takes no arguments")
    case Busy extends Reason("collection-busy", "the archive is owned by a serving or transfer process")
    case AlreadyScheduled extends Reason("collection-already-scheduled", "this owning handle already has a collection schedule")
    case GuardLost extends Reason("collection-guard-lost", "the pass lost its collection guard")
    case Incomplete extends Reason("collection-incomplete", "the pass did not finish and settle every deletion")
  }
  final case class Refused(reason: Reason) extends RuntimeException(reason.text)

  /** Implementations must verify the inventory under the owning authority and use a server-side guard for every
    * deletion. An ordinary result claims completion only once settled. Any uncertain submission, including a failed
    * one, must keep its durable settlement obligation and prevent unsafe reuse or handoff. The next turn must not
    * run another pass against an unresolved predecessor. A cancelled waiter is not evidence of settlement. */
  trait GuardedPass {
    def run(inventory: Snapshot): IO[Collected]
  }

  /** Construct only inside a resource holding the native database (and confirmed root for filesystem placement).
    * The serving plugin scopes the scheduler *inside* that resource, before releasing the owning handle. */
  final class Owner(val inventory: ClickHouseCollectionInventory, val pass: GuardedPass) {
    // Local scheduling only. Construct one Owner per owning handle; this gives no database authority.
    private val scheduled = new AtomicBoolean(false)
    private[ClickHouseCollectionControl] def schedule: Resource[IO, Unit] =
      Resource.make(IO { if (!scheduled.compareAndSet(false, true)) throw Refused(Reason.AlreadyScheduled) })(_ => IO(scheduled.set(false)))
  }

  trait Offline {
    /** Try exclusive authority for this database, shared with serve, writable standby and transfer. Never start or
      * repair the archive here; refusal must leave it as found. Hold authority through resolution and release. */
    def exclusive(config: Config): Resource[IO, Owner]
  }

  def admit(selected: Option[NativeStoreSettings], operation: StoreLaunch.Command, installed: Option[Offline]): IO[Unit] =
    IO.defer {
      if (operation.name != CommandName || operation.arguments.nonEmpty) IO.raiseError(Refused(Reason.Arguments))
      else selected match {
        case Some(_: NativeStoreSettings.ClickHouse) if installed.nonEmpty => IO.unit
        case Some(_: NativeStoreSettings.ClickHouse) => IO.raiseError(Refused(Reason.Unavailable))
        case _ => IO.raiseError(Refused(Reason.WrongStore))
      }
    }

  /** The strict action of StoreLaunch.Open. Admission is also safe to call before readiness and identity. */
  def command(config: Config, operation: StoreLaunch.Command, installed: Option[Offline], told: String => Unit): Resource[IO, IO[Boolean]] =
    Resource.eval(admit(config.nativeStore, operation, installed) *> IO.fromOption(installed)(Refused(Reason.Unavailable))).map { offline =>
      IO.defer(offline.exclusive(config).use(once)).flatMap { result =>
        resultReason(result) match {
          case Some(reason) => IO.raiseError(Refused(reason))
          case None => IO(told(summary(result))).as(true)
        }
      }
    }

  def serving(owner: Option[Owner], log: String => IO[Unit]): Resource[IO, Unit] = serving(owner, IO.sleep, log)

  private[clickhouse] def serving(owner: Option[Owner], delay: FiniteDuration => IO[Unit], log: String => IO[Unit]): Resource[IO, Unit] =
    Resource.eval(IO.fromOption(owner)(Refused(Reason.Unavailable))).flatMap { current =>
      val turn = IO.defer(delay(ClickHouseStorage.collectionInterval)) *> once(current).attempt.flatMap { answer =>
        // A sink failure is neither a pass result nor a reason to run the same turn again.
        IO.defer {
          val line = answer match {
            case Right(report) =>
              val code = resultReason(report).fold("ok")(_.code)
              s"Chronicle physical collection code=$code ${summary(report)}"
            case Left(error) => StartFailure.line("chronicle", CommandName, StartFailure.classify(error, known), None)
          }
          log(line)
        }.attempt.void
      }
      current.schedule *> Resource.make(turn.foreverM.start)(_.cancel).void
    }

  // Once the capability starts, keep its owning resource through the answer. Inventory and the acknowledgment
  // remain cancelable; a canceled wait for the next turn or inventory does not submit a pass.
  private def once(owner: Owner): IO[Collected] = owner.inventory.read.flatMap { snapshot =>
    IO.uncancelable(_ => IO.defer(owner.pass.run(snapshot)))
  }

  private def resultReason(report: Collected): Option[Reason] =
    if (report.guardLost) Some(Reason.GuardLost)
    else Option.when(report.ended.nonEmpty || report.unfinished.nonEmpty)(Reason.Incomplete)

  private def summary(report: Collected): String =
    s"head=${report.head} floor=${report.floorBefore}..${report.floorAfter} removed=${report.removed} " +
      s"ended=${report.ended.size} unfinished=${report.unfinished.size}"

  private def privileges(missing: List[String]): (String, String) =
    "collection-not-permitted" -> s"missing ${missing.mkString(", ")}"

  val known: StartFailure.Known = {
    case Refused(reason) => reason.code -> reason.text
    case ClickHouseCollectionInventory.Refused(reason) => reason.code -> reason.text
    case missing: ClickHouseCollectionInventory.MissingPrivileges => privileges(missing.missing)
    case missing: CollectionNotPermitted => privileges(missing.missing)
    case interrupted: CollectionInterrupted =>
      val reason = StartFailure.classify(interrupted.reason, known)
      val writes = interrupted.writes
      "collection-interrupted" -> s"floor=${writes.floor.label} mark=${writes.effect.label}; ${reason.code}: ${reason.message}"
    case failure: ClickHouseFailure => failure.code -> "ClickHouse did not prove the collection operation"
    case _: chronicle.storage.transfer.TransferFailure =>
      ClickHouseCollectionInventory.Reason.TransferStanding.code -> ClickHouseCollectionInventory.Reason.TransferStanding.text
  }
}
