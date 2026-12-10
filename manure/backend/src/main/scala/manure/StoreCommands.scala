package manure

import cats.effect.IO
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
  def migrate(config: Config,selected: Activation): IO[Unit] = IO.defer {
    if config.files != Files.Filesystem then throw TransferFailure.Filesystem
    if !Config.hasPostgres(config) then throw TransferFailure.Configuration
    Require(config.rootBinding != RootBindingMode.UnsafeOff,"root-binding-policy")
    // Only the endpoint topology and database name identify the target; never retain or print credentials.
    val address = config.store match
      case StoreConfig.ClickHouse(endpoint,_) =>
        val uri = endpoint.uri
        s"${uri.getScheme}://${uri.getHost}:${uri.getPort}/${endpoint.database}"
      case StoreConfig.Mongo(endpoint,_) =>
        val uri = new ConnectionString(endpoint.uri)
        val scheme = if uri.isSrvProtocol then "mongodb+srv" else "mongodb"
        val replica = Option(uri.getRequiredReplicaSetName).getOrElse("")
        s"$scheme://${uri.getHosts.asScala.sorted.mkString(",")}/${endpoint.database}?replicaSet=$replica"
      case _ => throw TransferFailure.Configuration
    val target = SecretCodec.sha256(Exact.utf8(address))
    val provider = config.rootAuthority.map(RootAuthorityProvider.kubernetes)
    RootDirectories.resource(config,true).use { files =>
      val wait = IO.interruptibleMany(DatabaseWait.await(config.database,config.databaseStartWait,_ => ()))
      val source = JdbcDatabase.resource(config.database).map(db => new PostgresTransfer(db,config))
      for
        process <- StoreModules.process(config,false,selected)
        _ <- stage("database-wait",wait *> process.await)
        _ <- (source,StoreModules.transfer(config,selected,files.lease)).tupled.use { (from,to) =>
          new StoreMigration(from,to,files,target,verifyRoot(config,files,provider),_ => IO.unit).run
        }
      yield ()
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
