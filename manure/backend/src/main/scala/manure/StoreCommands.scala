package manure

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import com.mongodb.ConnectionString
import distage.Activation
import manure.plugins.StoreModules
import manure.storage.*
import manure.storage.postgres.PostgresTransfer
import ponygirls.runtime.{DatabaseWait,JdbcDatabase}
import ponygirls.runtime.StartFailure.stage
import ponygirls.storage.Files
import scala.jdk.CollectionConverters.*

private[manure] object StoreCommands:
  // Only the endpoint topology and database name identify the target; never retain or print credentials.
  private def destination(config: Config): Either[TransferFailure | DomainError,String] =
    if !Config.hasPostgres(config) then Left(TransferFailure.Configuration)
    else if config.rootBinding == RootBindingMode.UnsafeOff then Left(DomainError("root-binding-policy"))
    else config.store match
      case StoreConfig.ClickHouse(endpoint,_) =>
        val uri = endpoint.uri
        Right(s"${uri.getScheme}://${uri.getHost}:${uri.getPort}/${endpoint.database}")
      case StoreConfig.Mongo(endpoint,_) =>
        val uri = new ConnectionString(endpoint.uri)
        val scheme = if uri.isSrvProtocol then "mongodb+srv" else "mongodb"
        val replica = Option(uri.getRequiredReplicaSetName).getOrElse("")
        Right(s"$scheme://${uri.getHosts.asScala.sorted.mkString(",")}/${endpoint.database}?replicaSet=$replica")
      case _ => Left(TransferFailure.Configuration)

  def migrate(config: Config,selected: Activation): IO[Unit] = IO {
    if config.files == Files.InStore then config.validate()
    destination(config)
  }.flatMap(IO.fromEither).flatMap { address =>
    val wait = IO.interruptibleMany(DatabaseWait.await(config.database,config.databaseStartWait,_ => ()))
    val source = JdbcDatabase.resource(config.database).map(db => new PostgresTransfer(db,config))
    def run(lease: RootLease)(migrate: (PostgresTransfer,StoreImport) => IO[Unit]): IO[Unit] = for
      process <- StoreModules.process(config,false,selected)
      _ <- stage("database-wait",wait *> process.await)
      _ <- (source,StoreModules.transfer(config,selected,lease)).tupled.use(migrate.tupled)
    yield ()
    if config.files == Files.InStore then
      // A store transfer can resume only with the same placement and serving admission policy.
      val target = SecretCodec.sha256(Exact.utf8(s"store-v1\n$address\n${config.limits}"))
      Resource.make(IO(RootLease.processLocal()))(RootDirectories.close).use { lease =>
        run(lease) { (from,to) => to match
          case payload: PayloadStoreImport => new StorePayloadMigration(from,payload,target,_ => IO.unit).run
          case _ => IO.raiseError(TransferFailure.Configuration)
        }
      }
    else
      val target = SecretCodec.sha256(Exact.utf8(address))
      val provider = config.rootAuthority.map(RootAuthorityProvider.kubernetes)
      RootDirectories.resource(config,true).use { files =>
        run(files.lease)((from,to) => new StoreMigration(from,to,files,target,verifyRoot(config,files,provider),_ => IO.unit).run)
      }
  }

  private[manure] def verifyRoot(config: Config,files: RootDirectories,provider: Option[RootAuthorityProvider])
    (row: TransferRow.Root): IO[Unit] =
    val state = RootOwnershipState(row.destination,Some(row.binding),false,row.receipt)
    RootOwnership.verify(config,files,state,provider).flatMap { ownership => IO.blocking {
      ownership.revalidate(files.payload)
      row.destination.foreach(record => ImportReceipt.validate(config,files.payload,
        files.control.getOrElse(throw TransferFailure.WrongRoot),record,false,true,ownership.imported))
    }}
