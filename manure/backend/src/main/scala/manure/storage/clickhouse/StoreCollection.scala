package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import manure.*
import manure.storage.{RootAlreadyClaimed,RootLease,RootLocked,TransferFailure,TransferRoot}
import ponygirls.auth.clickhouse.ClickHouseAccounts
import ponygirls.clickhouse.{ClickHouseEngine,ClickHouseFailure,ClickHouseStart,Collected,CollectionLimits,CollectionNotPermitted,EngineConfig,ReadView,StagedTable}
import ponygirls.retrieval.clickhouse.CollectionTables
import ponygirls.runtime.StartFailure
import ponygirls.storage.Files
import scala.concurrent.duration.FiniteDuration

private[manure] final class StoreCollection(engine: ClickHouseEngine,root: RootLease,session: Option[ClickHousePayloadSession]):
  import StoreCollection.*

  // Only the floor joins this process's writer queue. Neither inventory nor removal holds the artifact gate.
  def once: IO[Collected] = inventory(engine,session.isDefined,view => root.run(session.foreach(_.check(view))))
    .flatMap(pass(engine,_))

  def run(delay: IO[Unit],log: String => IO[Unit]): IO[Nothing] =
    (delay *> IO.uncancelable { _ =>
      once.attempt.flatMap {
        case Right(report) => log("manure collection " + report.line)
        case Left(failure) => log(StartFailure.line("manure",Stage,StartFailure.classify(failure,known.orElse(ClickHouseStart.known)),None))
      }
    }).foreverM

private[manure] object StoreCollection:
  import ManureKinds.*

  val Interval: FiniteDuration = CollectionLimits.production.horizon
  val Stage = "collect-store"
  private val Current = "collect-store requires a current ClickHouse store; migrate it first"
  private val Busy = "collect-store requires the payload writer to be stopped"
  private final case class CollectionConfiguration(text: String) extends RuntimeException(text)
  private[manure] val known: StartFailure.Known =
    case refusal: CollectionNotPermitted =>
      ("collection-not-permitted",s"missing ${refusal.missing.mkString(", ")}; deleted data stays until the missing privileges are granted")
    case refusal: CollectionConfiguration => ("config",refusal.text)

  private def inventory(engine: ClickHouseEngine,inStore: Boolean,check: ReadView => Unit): IO[List[StagedTable]] =
    StoreLayout.readable(engine).flatMap {
      case false => IO.raiseError(CollectionConfiguration(Current))
      case true => engine.read { view =>
        ClickHouseTransfer.requireServable(view)
        val layout = view.getAll(List(Layout -> LayoutKey,Store -> IdentityKey),Nil).rows
        StoreLayout.laidOut(layout(0),throw CollectionConfiguration(Current))
        ManureRows.identity(layout(1).getOrElse(throw CollectionConfiguration(Current)))
        if !ClickHouseAccounts.current(view) then throw CollectionConfiguration(Current)
        ClickHousePayloadLease.requirePlacement(view,inStore)
        check(view)
        val index = try CollectionTables.in(view,ClickHouseStorage.Namespace)
          catch case _: IllegalStateException => throw CollectionConfiguration(Current)
        // Placement is durable and immutable. The engine verifies the definitions of all declared staged tables
        // before moving either floor; an absent payload table in store mode must fail, not disappear from inventory.
        if inStore then index :+ ClickHousePayloads.Table else index
      }
    }.adaptError {
      case failure: TransferFailure if failure.code == "store-importing" => CollectionConfiguration(failure.detail)
      case _: TransferFailure | _: StoreRefusal => CollectionConfiguration(Current)
      case DomainError("payload-placement-conflict",_) => CollectionConfiguration("collect-store requires the store's configured payload placement")
      case e: ClickHouseFailure if e.code == "store-layout" => CollectionConfiguration(Current)
    }

  private def pass(engine: ClickHouseEngine,tables: List[StagedTable]): IO[Collected] = engine.collect(tables).adaptError {
    case e: ClickHouseFailure if e.code == "store-layout" => CollectionConfiguration(Current)
  }

  // Do not go through serving startup: it could create tables, recover payloads, and claim a fresh store.
  def command(config: Config): IO[Collected] = IO.defer {
    config.store match
      case section: StoreConfig.ClickHouse =>
        val engine = ClickHouseEngine.resource(EngineConfig.production(section.endpoint))
        config.files match
          case Files.Filesystem => filesystem(config,engine)
          case Files.InStore => engine.use { db =>
            inventory(db,true,ClickHousePayloadLease.requireIdle).flatMap { tables =>
              ClickHousePayloadLease.existing(db).use { lease =>
                lease.failed.race(IO.uncancelable(_ => pass(db,tables))).map(_.merge)
              }
            }.adaptError { case DomainError("payload-writer-in-use",_) => CollectionConfiguration(Busy) }
          }
      case _ => IO.raiseError(CollectionConfiguration("collect-store requires storage: clickhouse"))
  }

  private def filesystem(config: Config,engine: Resource[IO,ClickHouseEngine]): IO[Collected] =
    RootDirectories.resource(config,true).use { files => engine.use { db =>
      for
        tables <- inventory(db,false,_ => ())
        observed <- ClickHouseRootBinding.observe(db,Some(files.lease))
        ownership <- RootOwnership.verify(config,files,observed,config.rootAuthority.map(RootAuthorityProvider.kubernetes))
        _ <- IO.blocking {
          TransferRoot.requireOwner(files.payload,observed.transferOwner)
          ownership.revalidate(files.payload)
          Require(ownership.binding.forall(observed.binding.contains),"migration-required")
          observed.destination.foreach(record => ImportReceipt.validate(config,files.payload,
            files.control.getOrElse(throw TransferFailure.WrongRoot),record,false,true,ownership.imported))
          files.lease.validate()
        }
        report <- IO.uncancelable(_ => pass(db,tables))
      yield report
    }}.adaptError {
      case _: RootLocked | _: RootAlreadyClaimed => CollectionConfiguration("collect-store requires the payload root to be released")
      case _: DomainError | _: TransferFailure => CollectionConfiguration("collect-store requires the store's current payload root")
    }
