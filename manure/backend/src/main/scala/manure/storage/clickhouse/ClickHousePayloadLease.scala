package manure.storage.clickhouse

import cats.effect.{Deferred,IO,Resource}
import manure.{DomainError,SecretCodec}
import ponygirls.clickhouse.{ClickHouseEngine,Columns,PassGuard,ReadView,Row,WriteView}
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

  private[clickhouse] val guard: PassGuard = PassGuard(Kind,Key,owner)
  private[clickhouse] def passMark(view: ReadView): Option[Row] =
    check(view)
    view.get(Collection,Key)
  private[clickhouse] def beginPass(tables: List[String]): IO[Option[Row]] = engine.writeHolding { view =>
    fence(view)
    val prior = view.get(Collection,Key)
    val mark = Row(Collection,Key,owner,Columns.empty.copy(a1 = tables.toVector))
    if !prior.contains(mark) then view.put(mark)
    prior
  }
  private[clickhouse] def restorePass(prior: Option[Row]): IO[Unit] = engine.writeHolding { view =>
    fence(view)
    if view.get(Collection,Key) != prior then prior match
      case Some(mark) => view.put(mark)
      case None => view.delete(Collection,Key)
  }
  private[clickhouse] def reportLost: IO[Unit] = stopped.complete(DomainError(Lost)).void

  private def deadline(view: WriteView): Unit =
    view.put(Row(Kind,Key,owner,Columns.empty.copy(n1 = view.stamp + Lifetime.toMillis)))
  private def acquire[A](prepare: WriteView => A): IO[A] = engine.writeHolding { view =>
    if view.get(Kind,Key).exists(_.columns.n1 > view.stamp) then throw DomainError(Busy)
    // Do not publish an already-expired claim, even with an engine of longer units.
    view.relyOnLease(view.stamp + Lifetime.toMillis)
    val ready = prepare(view)
    deadline(view)
    ready
  }
  private def renew: IO[Unit] = engine.writeHolding { view => fence(view); deadline(view) }
  private def heartbeat: IO[Unit] = (IO.sleep(RenewEvery) *> renew).foreverM.handleErrorWith(stopped.complete(_).void)
  private def release: IO[Unit] = engine.writeHolding { view =>
    if view.get(Kind,Key).exists(_.body == owner) then view.delete(Kind,Key)
  }

private[manure] object ClickHousePayloadLease:
  private[clickhouse] val Kind = "manure.payload.writer"
  private[clickhouse] val Key = "writer"
  private[clickhouse] val Busy = "payload-writer-in-use"
  private[clickhouse] val Lost = "payload-writer-lost"
  // An older binary can transiently acquire and release the lease before its layout refusal. It must not erase the mark.
  private val Collection = "manure.payload.collection"
  private val Lifetime = 5.minutes
  private val RenewEvery = 30.seconds
  private val Placement = "manure.payload.placement"
  private val StoreValue = "store"
  private val Conflict = "payload-placement-conflict"

  private[clickhouse] def placement(view: ReadView): Option[Row] = view.getAll(Vector(Placement -> Key),Nil).rows.head
  private[clickhouse] def requireFilesystem(view: ReadView): Unit =
    if placement(view).nonEmpty then throw DomainError(Conflict)
  private[clickhouse] def requireStore(view: ReadView): Unit =
    if !placement(view).exists(_.body == StoreValue) then throw DomainError(Conflict)

  private def chooseStore(view: WriteView): Unit =
    ClickHouseTransfer.requireServable(view)
    import ManureKinds.*
    placement(view) match
      case Some(row) => require(row.body == StoreValue,"unknown ClickHouse payload placement")
      case None =>
        // A filesystem start writes StartKey even when its configuration disables filesystem binding.
        // The commit that chooses store placement and a concurrent filesystem start cannot both follow one head.
        val filesystem = view.getAll(Vector(Store -> StartKey,Root -> BindingKey,Root -> DestinationKey,Root -> ReceiptKey),Nil)
        if filesystem.rows.exists(_.nonEmpty) then throw DomainError(Conflict)
        if view.range(ponygirls.clickhouse.KeyRange(Artifact,"",None,1,false)).nonEmpty then throw DomainError(Conflict)
        markStore(view)

  private[clickhouse] def markStore(view: WriteView): Unit = view.put(Row(Placement,Key,StoreValue,Columns.empty))

  def resource(engine: ClickHouseEngine): Resource[IO,ClickHousePayloadLease] = for
    // This repeatable physical preparation creates only the tables needed to claim the lease.
    _ <- Resource.eval(StoreLayout.readable(engine).flatMap(exists => IO.unlessA(exists)(engine.createTables(Nil))))
    claimed <- claim(engine) { view =>
      chooseStore(view)
      StoreLayout.settlePayload(view)
    }
  yield claimed._1

  // Maintenance only claims an already validated store. No table creation or placement selection here.
  private[clickhouse] def maintenance[A](engine: ClickHouseEngine)(validate: ReadView => A): Resource[IO,(ClickHousePayloadLease,A)] =
    claim(engine)(validate)

  private def claim[A](engine: ClickHouseEngine)(prepare: WriteView => A): Resource[IO,(ClickHousePayloadLease,A)] = for
    stopped <- Resource.eval(IO.deferred[Throwable])
    lease <- Resource.eval(IO(new ClickHousePayloadLease(engine,SecretCodec.artifactId(),stopped)))
    ready <- Resource.make(lease.acquire(prepare))(_ => lease.release)
    _ <- lease.heartbeat.background
  yield (lease,ready)
