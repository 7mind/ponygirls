package manure.storage.clickhouse

import cats.effect.{Deferred,IO,Resource}
import manure.{DomainError,SecretCodec}
import ponygirls.clickhouse.{ClickHouseEngine,Columns,ReadView,Row,WriteView}
import scala.concurrent.duration.*

/** A lease on this database's Manure payload namespace, not on the host running Manure. Renewal, payloads and
  * metadata use the same commit queue. A writer must see its token and rely on the server-clock expiry at commit. */
private[manure] final class ClickHousePayloadLease private (engine: ClickHouseEngine,owner: String,stopped: Deferred[IO,Throwable]):
  import ClickHousePayloadLease.*

  private def held(view: ReadView): Row =
    view.get(Kind,Key).filter(row => row.body == owner && row.columns.n1 > view.stamp)
      .getOrElse(throw DomainError(Lost))
  def check(view: ReadView): Unit = { held(view); () }
  def fence(view: WriteView): Unit = view.relyOnLease(held(view).columns.n1)
  def failed: IO[Nothing] = stopped.get.flatMap(IO.raiseError)

  private def deadline(view: WriteView): Unit =
    view.put(Row(Kind,Key,owner,Columns.empty.copy(n1 = view.stamp + Lifetime.toMillis)))
  private def acquire: IO[Unit] = engine.writeHolding { view =>
    if view.get(Kind,Key).exists(_.columns.n1 > view.stamp) then throw DomainError(Busy)
    // Do not publish an already-expired claim, even with an engine of longer units.
    view.relyOnLease(view.stamp + Lifetime.toMillis)
    deadline(view)
  }
  private def renew: IO[Unit] = engine.writeHolding { view => fence(view); deadline(view) }
  private def heartbeat: IO[Unit] = (IO.sleep(RenewEvery) *> renew).foreverM.handleErrorWith(stopped.complete(_).void)
  private def release: IO[Unit] = engine.writeHolding { view =>
    if view.get(Kind,Key).exists(_.body == owner) then view.delete(Kind,Key)
  }

private[manure] object ClickHousePayloadLease:
  private[clickhouse] val Kind = "manure.payload.writer"
  private[clickhouse] val Key = "writer"
  private val Busy = "payload-writer-in-use"
  private val Lost = "payload-writer-lost"
  private val Lifetime = 5.minutes
  private val RenewEvery = 30.seconds

  def resource(engine: ClickHouseEngine): Resource[IO,ClickHousePayloadLease] = for
    // This repeatable physical preparation creates only the tables needed to claim the lease.
    _ <- Resource.eval(StoreLayout.readable(engine).flatMap(exists => IO.unlessA(exists)(engine.createTables(Nil))))
    stopped <- Resource.eval(IO.deferred[Throwable])
    lease <- Resource.eval(IO(new ClickHousePayloadLease(engine,SecretCodec.artifactId(),stopped)))
    _ <- Resource.make(lease.acquire)(_ => lease.release)
    _ <- lease.heartbeat.background
  yield lease
