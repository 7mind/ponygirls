package manure.storage.clickhouse

import cats.effect.IO
import java.io.IOException
import manure.*
import manure.storage.{RootAlreadyClaimed,RootLocked,RootReplaced,TransferFailure,TransferRoot}
import ponygirls.auth.clickhouse.ClickHouseAccounts
import ponygirls.clickhouse.*
import ponygirls.retrieval.clickhouse.CollectionTables
import ponygirls.runtime.StartFailure
import ponygirls.storage.Files
import scala.concurrent.duration.*

private[manure] final class StoreCollection private (private[clickhouse] val once: IO[Collected]):
  import StoreCollection.*

  def run(delay: IO[Unit],log: String => IO[Unit]): IO[Nothing] =
    (delay *> IO.uncancelable { _ =>
      once.attempt.flatMap {
        case Right(report) =>
          val code = if report.guardLost then "code=collection-guard-lost " else ""
          log("manure collection " + code + report.line)
        case Left(failure) => log(failureLine(failure))
      }
    }).foreverM

private[manure] object StoreCollection:
  import ManureKinds.*

  val Interval: FiniteDuration = CollectionLimits.production.horizon
  val Stage = "collect-store"
  private val Current = "collect-store requires a current ClickHouse store; migrate it first"
  private val CurrentRoot = "collect-store requires the store's verified filesystem payload root"
  private val WrongPlacement = "collect-store requires the store's recorded payload placement"
  private final case class CollectionConfiguration(text: String) extends RuntimeException(text)
  private final case class PassPrivilege(missing: List[String]) extends RuntimeException
  private final case class SettlementPrivilege(missing: List[String]) extends RuntimeException
  private final class SettlementUnfinished extends RuntimeException
  private final class RestartRequired extends RuntimeException
  private final class GuardLost extends RuntimeException
  private final case class PartialPass(report: Collected) extends RuntimeException

  private val UnnamedFileAge = 7.days
  private[manure] def engineConfig(config: Config,endpoint: Endpoint): EngineConfig =
    val base = EngineConfig.production(endpoint)
    // The engine subtracts stagingHorizon + max(stagingHorizon, control's stale bound).
    if config.files == Files.InStore then base.copy(collection = base.collection.copy(stagingHorizon = UnnamedFileAge / 2))
    else base
  private def missingGrants(missing: List[String]): (String,String) =
    ("collection-not-permitted",s"missing ${missing.mkString(", ")}; deleted data stays until the missing privileges are granted")

  val known: StartFailure.Known =
    case refusal: CollectionNotPermitted => missingGrants(refusal.missing)
    case refusal: PassPrivilege => missingGrants(refusal.missing)
    case refusal: SettlementPrivilege =>
      ("collection-settle-not-permitted",s"unfinished collection may remain; grant ${refusal.missing.mkString(", ")} and start again")
    case _: SettlementUnfinished => ("collection-settle-unfinished","unfinished collection deletes; wait for them to end and start again")
    case _: RestartRequired => ("collection-restart-required","an earlier pass may still submit deletes; collection needs a fresh payload writer lease")
    case _: GuardLost => ("collection-guard-lost","the collection pass lost the payload writer lease")
    case DomainError(ClickHousePayloadLease.Busy,_) => (ClickHousePayloadLease.Busy,"the ClickHouse payload writer lease is held")
    case refusal: CollectionConfiguration => ("config",refusal.text)
    case partial: PartialPass => ("collection-partial",partial.report.line)
    case interruption: CollectionInterrupted =>
      val cause = StartFailure.classify(interruption.reason,known.orElse(ClickHouseStart.known))
      val writes = interruption.writes
      ("collection-interrupted",s"pass stopped after admission; floor=${writes.floor.label} mark=${writes.effect.label}; reason=${cause.code}: ${cause.message}")

  private def failureLine(failure: Throwable): String =
    StartFailure.line("manure",Stage,StartFailure.classify(failure,known.orElse(ClickHouseStart.known)),None)

  def filesystem(engine: ClickHouseEngine,config: Config,files: RootDirectories,provider: Option[RootAuthorityProvider]): StoreCollection =
    new StoreCollection(filesystemPass(engine,config,files,provider))

  private def filesystemPass(engine: ClickHouseEngine,config: Config,files: RootDirectories,provider: Option[RootAuthorityProvider]): IO[Collected] = for
    _ <- IO(requireVerification(config))
    found <- inventory(engine,files)
    (tables,observed) = found
    _ <- verifyRoot(config,files,observed,provider)
    report <- engine.collect(tables).adaptError { case e: ClickHouseFailure if e.code == "store-layout" => CollectionConfiguration(Current) }
  yield report

  def stored(session: ClickHousePayloadSession,config: Config): StoreCollection =
    val engine = session.engine
    val lease = session.lease
    val endpoint = config.store match
      case section: StoreConfig.ClickHouse => section.endpoint
      case _ => throw new IllegalStateException("missing ClickHouse collection configuration")
    new StoreCollection(noticeLoss(lease)(for
      found <- engine.read(view => (storedTables(view),lease.passMark(view).nonEmpty))
      (tables,marked) = found
      _ <- IO.raiseWhen(marked)(new RestartRequired)
      _ <- checkPassGrants(engineConfig(config,endpoint),tables)
      _ <- engine.verifyCollectionTables(tables)
      result <- storedPass(engine,lease,tables)
    yield result.report))

  private def storedTables(view: ReadView): List[StagedTable] =
    ClickHouseTransfer.requireServable(view)
    ClickHousePayloadLease.requireStore(view)
    val layout = view.getAll(List(Layout -> LayoutKey,Store -> IdentityKey),Nil).rows
    StoreLayout.payloadLaidOut(layout(0),throw CollectionConfiguration(Current))
    ManureRows.identity(layout(1).getOrElse(throw CollectionConfiguration(Current)))
    if !ClickHouseAccounts.current(view) then throw CollectionConfiguration(Current)
    indexTables(view) :+ ClickHousePayloads.Table

  private def indexTables(view: ReadView): List[StagedTable] =
    try CollectionTables.in(view,ClickHouseStorage.Namespace)
    catch case _: IllegalStateException => throw CollectionConfiguration(Current)

  private[clickhouse] def settleAtStart(session: ClickHousePayloadSession): IO[Unit] =
    session.reading(storedTables).flatMap(tables => settle(session.engine,session.lease,tables,clear = true))

  private def settle(engine: ClickHouseEngine,lease: ClickHousePayloadLease,tables: List[StagedTable],clear: Boolean): IO[Unit] =
    engine.read(lease.passMark).flatMap { mark =>
      // An unacknowledged submission may register after an empty check. Only a different guard makes it inert.
      val sameHolder = mark.exists(_.body == lease.guard.holder)
      val targets = (tables.map(_.name) ++ mark.toList.flatMap(_.columns.a1)).distinct
      IO.raiseWhen(sameHolder)(new RestartRequired) *>
        engine.settleNamedDeletes(targets).attempt.flatMap {
          case Right(true) => if clear then lease.clearPass else engine.read(lease.check)
          case Right(false) => IO.raiseError(new SettlementUnfinished)
          case Left(missing: CollectionNotPermitted) =>
            engine.read(lease.check) *> IO.raiseWhen(mark.nonEmpty)(SettlementPrivilege(missing.missing))
          case Left(error) => IO.raiseError(error)
        }
    }

  private def noticeLoss[A](lease: ClickHousePayloadLease)(work: IO[A]): IO[A] =
    work.recoverWith {
      case DomainError(ClickHousePayloadLease.Lost,_) => lease.reportLost *> IO.raiseError(new GuardLost)
      case CollectionInterrupted(writes,DomainError(ClickHousePayloadLease.Lost,_)) =>
        lease.reportLost *> IO.raiseError(CollectionInterrupted(writes,new GuardLost))
    }

  private def interrupted(writes: CollectionWrites,reason: Throwable): Throwable =
    if writes.began then CollectionInterrupted(writes,reason) else reason

  private def complete(report: Collected): Boolean = report.unfinished.isEmpty && report.ended.isEmpty

  private def storedPass(engine: ClickHouseEngine,lease: ClickHousePayloadLease,tables: List[StagedTable]): IO[CheckedCollection] =
    engine.collectChecked(tables,lease.guard,lease.beginPass(tables.map(_.name))).flatTap { result =>
      if result.report.guardLost then lease.reportLost
      else IO.whenA(complete(result.report))(lease.clearPass.adaptError { case reason => interrupted(result.writes,reason) })
    }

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
        if view.select(payloadTable)(_.whole("n")) != Vector(0L) then throw CollectionConfiguration(WrongPlacement)
        (indexTables(view),ClickHouseRootBinding.observed(view))
      }}
    }.adaptError(inventoryRefusal).adaptError { case _: RootReplaced => CollectionConfiguration(CurrentRoot) }

  private val inventoryRefusal: PartialFunction[Throwable,Throwable] =
    case failure: TransferFailure if failure.code == "store-importing" => CollectionConfiguration(failure.detail)
    case _: TransferFailure | _: StoreRefusal => CollectionConfiguration(Current)
    case DomainError("payload-placement-conflict",_) => CollectionConfiguration(WrongPlacement)
    case e: ClickHouseFailure if e.code == "store-layout" => CollectionConfiguration(Current)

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
        val settings = engineConfig(config,section.endpoint)
        if config.files == Files.InStore then ClickHouseEngine.resource(settings).use(engine => storedCommand(engine,settings))
        else IO(requireVerification(config)) *> RootDirectories.resource(config,true).use { files =>
          ClickHouseEngine.resource(settings).use { engine =>
            IO.uncancelable(_ => filesystemPass(engine,config,files,config.rootAuthority.map(RootAuthorityProvider.kubernetes)))
          }
        }.adaptError {
          case _: RootLocked | _: RootAlreadyClaimed => CollectionConfiguration("collect-store requires the payload root to be released")
          case _: DomainError | _: IOException => CollectionConfiguration(CurrentRoot)
        }
      case _ => IO.raiseError(CollectionConfiguration("collect-store requires storage: clickhouse"))
  }

  private def storedCommand(engine: ClickHouseEngine,settings: EngineConfig): IO[Collected] =
    StoreLayout.readable(engine).flatMap { exists =>
      IO.raiseUnless(exists)(CollectionConfiguration(Current)) *>
        ClickHousePayloadLease.maintenance(engine)(storedTables).use { (lease,tables) =>
          IO.uncancelable { _ => noticeLoss(lease)(for
            _ <- engine.verifyCollectionTables(tables)
            _ <- settle(engine,lease,tables,clear = false)
            _ <- checkPassGrants(settings,tables)
            result <- storedPass(engine,lease,tables)
            report = result.report
            _ <- IO.raiseWhen(report.guardLost)(interrupted(result.writes,new GuardLost))
            _ <- IO.raiseUnless(complete(report))(interrupted(result.writes,PartialPass(report)))
          yield report) }
        }
    }.adaptError(inventoryRefusal)

  // Early diagnostics; the engine's final admission also checks staged reads and unfiltered mutation visibility
  // before it can call the effect that arms the mark.
  private def checkPassGrants(settings: EngineConfig,tables: List[StagedTable]): IO[Unit] = IO.blocking {
    val endpoint = settings.endpoint
    val grants = ("control" :: tables.map(_.name)).distinct.map(table => s"ALTER DELETE ON ${endpoint.database}.$table") :+
      "SELECT ON system.mutations"
    scala.util.Using.resource(HttpWire(endpoint,settings.connectTimeout,settings.maxAnswerBytes)) { wire =>
      val client = new ClickHouseClient(wire,endpoint.database,settings.statements,() => java.util.UUID.randomUUID().toString)
      def holds(requested: List[String]): Boolean = client.rows(Statement("CHECK GRANT " + requested.mkString(", "),Nil,
        List("default_format" -> "JSONEachRow"),Payload.Alone))(_.whole("result")) match
        case Answer.Done(Vector(1L)) => true
        case Answer.Done(Vector(0L)) => false
        case Answer.Failed(_,exception) => throw ClickHouseFailure(ClickHouseFailure.Kind.Unavailable,exception)
        case _ => throw ClickHouseFailure(ClickHouseFailure.Kind.Unavailable)
      if !holds(grants) then
        val missing = grants.filterNot(grant => holds(List(grant)))
        if missing.nonEmpty then throw PassPrivilege(missing)
    }
  }
