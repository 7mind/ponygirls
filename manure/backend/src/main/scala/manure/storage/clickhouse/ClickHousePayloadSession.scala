package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import cats.effect.std.Dispatcher
import manure.DomainError
import ponygirls.clickhouse.{ClickHouseEngine,ReadView,StageTooOld,WriteView}

/** An instance-local bridge to the synchronous, thread-confined metadata view. No view or pending stage is
  * carried across requests: the mutations naming a staged INSERT live in the enclosing engine unit itself. */
private[manure] final class ClickHousePayloadSession private (
  val engine: ClickHouseEngine,lease: ClickHousePayloadLease,dispatcher: Dispatcher[IO]
):
  private[clickhouse] final class Scope(val view: ReadView,val writer: Option[WriteView]):
    private var later = Option.empty[IO[Unit]]
    def afterCommit(work: IO[Unit]): Unit =
      require(writer.isDefined && later.isEmpty,"one post-commit payload cleanup per writing unit")
      later = Some(work)
    def cleanup: IO[Unit] = later.getOrElse(IO.unit)

  private val current = new ThreadLocal[Scope]
  private[clickhouse] def scope: Option[Scope] = Option(current.get())
  private def within[A](candidate: Scope)(work: => A): A =
    require(scope.isEmpty,"nested metadata view")
    current.set(candidate)
    try work finally current.remove()

  private[clickhouse] def run[A](effect: IO[A]): A = dispatcher.unsafeRunSync(effect)
  // A repeated PUT may check one receipt in the metadata writer. An empty getAll checks that writer's
  // deadline before opening the committed snapshot for the receipt.
  private[clickhouse] def checkDeadline(): Unit = scope.foreach(held => { held.view.getAll(Nil,Nil); () })
  private[clickhouse] def check(view: ReadView): Unit = lease.check(view)
  private[clickhouse] def fence(view: WriteView): Unit = lease.fence(view)
  def failed: IO[Nothing] = lease.failed

  private[clickhouse] def writing[A](work: WriteView => A): IO[A] = engine.writeHolding { view =>
    fence(view)
    val candidate = new Scope(view,Some(view))
    (within(candidate)(work(view)),candidate.cleanup)
  }.adaptError { case _: StageTooOld => DomainError("unavailable") }
    .flatMap((value,cleanup) => cleanup.as(value))

  private[clickhouse] def reading[A](work: ReadView => A): IO[A] = engine.read { view =>
    lease.check(view)
    within(new Scope(view,None))(work(view))
  }

  private[clickhouse] def modify[A](work: WriteView => A): A = scope match
    case Some(held) => work(held.writer.getOrElse(throw new IllegalStateException("payload mutation within a read")))
    case None => run(writing(work))
  private[clickhouse] def inspect[A](work: ReadView => A): A = scope match
    case Some(held) => work(held.view)
    case None => run(reading(work))

private[manure] object ClickHousePayloadSession:
  def resource(engine: ClickHouseEngine): Resource[IO,ClickHousePayloadSession] = for
    bridge <- Dispatcher.parallel[IO](await = true)
    lease <- ClickHousePayloadLease.resource(engine)
  yield new ClickHousePayloadSession(engine,lease,bridge)
