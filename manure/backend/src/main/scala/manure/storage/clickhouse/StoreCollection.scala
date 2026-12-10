package manure.storage.clickhouse

import cats.effect.IO
import java.io.IOException
import manure.*
import manure.storage.{RootAlreadyClaimed,RootLocked,RootReplaced,TransferFailure,TransferRoot}
import ponygirls.auth.clickhouse.ClickHouseAccounts
import ponygirls.clickhouse.{ClickHouseEngine,ClickHouseFailure,ClickHouseStart,Collected,CollectionLimits,CollectionNotPermitted,EngineConfig,Parameter,SnapshotQuery,SnapshotTable,StagedTable}
import ponygirls.retrieval.clickhouse.CollectionTables
import ponygirls.runtime.StartFailure
import ponygirls.storage.Files
import scala.concurrent.duration.FiniteDuration

private[manure] final class StoreCollection(engine: ClickHouseEngine,config: Config,files: RootDirectories,provider: Option[RootAuthorityProvider]):
  import StoreCollection.*

  // Only the floor joins this process's writer queue. Neither inventory nor removal holds the artifact gate.
  def once: IO[Collected] = for
    _ <- IO(requireVerification(config))
    found <- inventory(engine,files)
    (tables,observed) = found
    _ <- verifyRoot(config,files,observed,provider)
    report <- engine.collect(tables).adaptError { case e: ClickHouseFailure if e.code == "store-layout" => CollectionConfiguration(Current) }
  yield report

  def run(delay: IO[Unit],log: String => IO[Unit]): IO[Nothing] =
    (delay *> IO.uncancelable { _ =>
      once.attempt.flatMap {
        case Right(report) => log("manure collection " + report.line)
        case Left(failure) => log(failureLine(failure))
      }
    }).foreverM

private[manure] object StoreCollection:
  import ManureKinds.*

  val Interval: FiniteDuration = CollectionLimits.production.horizon
  val Stage = "collect-store"
  private val Current = "collect-store requires a current ClickHouse store; migrate it first"
  private val CurrentRoot = "collect-store requires the store's verified filesystem payload root"
  private final class PayloadBytesInStore extends RuntimeException("collection disabled: payload bytes are kept in the store")
  private final case class CollectionConfiguration(text: String) extends RuntimeException(text)
  val known: StartFailure.Known =
    case refusal: CollectionNotPermitted =>
      ("collection-not-permitted",s"missing ${refusal.missing.mkString(", ")}; deleted data stays until the missing privileges are granted")
    case refusal: PayloadBytesInStore => ("collection-store-payloads",refusal.getMessage)
    case refusal: CollectionConfiguration => ("config",refusal.text)

  private def failureLine(failure: Throwable): String =
    StartFailure.line("manure",Stage,StartFailure.classify(failure,known.orElse(ClickHouseStart.known)),None)
  val disabledLine: String = failureLine(new PayloadBytesInStore)

  private def requireVerification(config: Config): Unit =
    if config.rootBinding == RootBindingMode.UnsafeOff then throw CollectionConfiguration(CurrentRoot)

  private def inventory(engine: ClickHouseEngine,files: RootDirectories): IO[(List[StagedTable],RootOwnershipState)] =
    StoreLayout.readable(engine).flatMap {
      case false => IO.raiseError(CollectionConfiguration(Current))
      case true => engine.read { view => files.lease.run {
        ClickHouseTransfer.requireServable(view)
        ClickHousePayloadLease.requireFilesystem(view)
        val layout = view.getAll(List(Layout -> LayoutKey,Store -> IdentityKey),Nil).rows
        StoreLayout.laidOut(layout(0),throw CollectionConfiguration(Current))
        ManureRows.identity(layout(1).getOrElse(throw CollectionConfiguration(Current)))
        if !ClickHouseAccounts.current(view) then throw CollectionConfiguration(Current)
        // Placement is permanent; also fail closed if a payload table exists without its placement row.
        val payloadTable = SnapshotQuery("SELECT count() AS n FROM system.tables WHERE database = currentDatabase() " +
          "AND name = {table:String} AND exists(SELECT 1 FROM store_layout)",List(SnapshotTable("store_layout",Layout,LayoutKey)),
          List("table" -> Parameter.Text(ClickHousePayloads.Table.name)))
        if view.select(payloadTable)(_.whole("n")) != Vector(0L) then throw new PayloadBytesInStore
        val index = try CollectionTables.in(view,ClickHouseStorage.Namespace)
          catch case _: IllegalStateException => throw CollectionConfiguration(Current)
        (index,ClickHouseRootBinding.observed(view))
      }}
    }.adaptError {
      case failure: TransferFailure if failure.code == "store-importing" => CollectionConfiguration(failure.detail)
      case _: TransferFailure | _: StoreRefusal => CollectionConfiguration(Current)
      case _: RootReplaced => CollectionConfiguration(CurrentRoot)
      case DomainError("payload-placement-conflict",_) => new PayloadBytesInStore
      case e: ClickHouseFailure if e.code == "store-layout" => CollectionConfiguration(Current)
    }

  private def verifyRoot(config: Config,files: RootDirectories,observed: RootOwnershipState,provider: Option[RootAuthorityProvider]): IO[Unit] =
    RootOwnership.verify(config,files,observed,provider).flatMap { ownership => IO.blocking {
      TransferRoot.requireOwner(files.payload,observed.transferOwner)
      ownership.revalidate(files.payload)
      Require(observed.binding.contains(ownership.observed),"migration-required")
      observed.destination.foreach(record => ImportReceipt.validate(config,files.payload,
        files.control.getOrElse(throw TransferFailure.WrongRoot),record,false,true,ownership.imported))
      files.lease.validate()
    }}.adaptError { case _: DomainError | _: TransferFailure | _: IOException => CollectionConfiguration(CurrentRoot) }

  // Do not go through serving startup: it could create tables, recover payloads, and claim a fresh store.
  def command(config: Config): IO[Collected] = IO.defer {
    config.store match
      case section: StoreConfig.ClickHouse =>
        if config.files == Files.InStore then IO.raiseError(new PayloadBytesInStore)
        else IO(requireVerification(config)) *> RootDirectories.resource(config,true).use { files =>
          ClickHouseEngine.resource(EngineConfig.production(section.endpoint)).use { engine =>
            val collector = new StoreCollection(engine,config,files,config.rootAuthority.map(RootAuthorityProvider.kubernetes))
            IO.uncancelable(_ => collector.once)
          }
        }.adaptError {
          case _: RootLocked | _: RootAlreadyClaimed => CollectionConfiguration("collect-store requires the payload root to be released")
          case _: DomainError | _: IOException => CollectionConfiguration(CurrentRoot)
        }
      case _ => IO.raiseError(CollectionConfiguration("collect-store requires storage: clickhouse"))
  }
