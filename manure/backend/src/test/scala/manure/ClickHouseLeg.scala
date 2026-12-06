package manure

import cats.effect.{IO,Resource}
import io.circe.Json
import java.nio.file.{Files,Path}
import manure.storage.clickhouse.{ClickHouseRootBinding,ClickHouseRootMigration}
import ponygirls.clickhouse.{ClickHouseEngine,Columns,EngineConfig,Engines,OwnedServer,Row,TestDatabase}
import ponygirls.retrieval.{AdoptedManifest,EmbeddingManifest,ManifestSource}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** What the ClickHouse leg does not have: a case that reaches it fails with this, which names the slice of the Manure
  * ClickHouse design's plan that builds it; none skips. */
final class NotOnClickHouseYet(message: String) extends RuntimeException(message)
object NotOnClickHouseYet:
  def apply(what: String,slice: String): NotOnClickHouseYet = new NotOnClickHouseYet(s"the ClickHouse leg has no $what yet: slice $slice builds it")

/** Manure's storage on ClickHouse (`manure.storage.clickhouse`) as the contract suites' third leg, as far as that
  * storage is built: the two root ports over a deployment's store, and nothing else. For each deployment a database
  * of its own on the ClickHouse server the runner owns (`nix/tests/with-owned-clickhouse.py`, started by
  * `manure/scripts/test-clickhouse.sh`), removed when the case ends; each port a case asks for gets an engine of
  * its own over it, a writer of its own as a process is, which makes no table. Without the runner's server a case
  * fails here: it never skips.
  *
  * It offers nothing of [[LegOffer]]: the fixture of a backend comes with `Metadata` on this store (slice S2-M2), a
  * start of the service with the search and the routes (S2-M3), and this store shows no connected client, so the
  * cases of the sample stay the other stores' and the fence's cases stand in their place (S2-M2, S2-M3).
  *
  * No bound of a case is declared for this leg: every case of the contract it runs ends within the bound the
  * suites have, munit's 30 s (the slowest, measured, is in `manure/backend/README.md`).
  */
object ClickHouseLeg extends StoreLeg:
  val name = "clickhouse"
  val memory = false
  val offers: Set[LegOffer] = Set.empty
  def resource: Resource[IO,BackendFixture] = Resource.eval(IO.raiseError(NotOnClickHouseYet("fixture of a backend","S2-M2")))
  def deployment: Resource[IO,Deployment] = owned.map(_._1)
  /** A deployment with its store as this leg makes it: what the suites of this store alone take, which look at the
    * database beside the ports. */
  def owned: Resource[IO,(Deployment,ClickHouseDeployment)] = for
    temp <- temporary
    ownerToken <- Resource.eval(IO(SecretCodec.token()))
    otherToken <- Resource.eval(IO(SecretCodec.token()))
    // The configuration of the in-memory leg: its `database` names no store of this leg.
    config <- Resource.eval(IO.blocking(BackendFixture.config(temp,"jdbc:postgresql://127.0.0.1:1/unused",ownerToken,otherToken,21474836480L)))
    database <- Resource.make(IO.blocking(new TestDatabase(OwnedServer.required)))(database => IO.blocking(database.close()))
    own <- engine(database)
    store = new ClickHouseDeployment(database,own)
  yield (Deployment(config,ownerToken,otherToken,store),store)
  /** Production's bounds of an engine, with the suites' short pause between the attempts of a commit in doubt. */
  def config(database: TestDatabase): EngineConfig = Engines.config(database,Engines.Units)
  /** An engine over the database: a writer of its own, as a process is. It makes no table. */
  def engine(database: TestDatabase): Resource[IO,ClickHouseEngine] = ClickHouseEngine.resource(config(database))
  private def temporary: Resource[IO,Path] = Resource.make(IO.blocking(Files.createTempDirectory("manure-backend-test-"))) { path => IO.blocking {
    Using.resource(Files.walk(path))(_.iterator().asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.deleteIfExists(_)))
  }}

/** The store of a deployment on ClickHouse beside its starts: `database` on the owned server, and `own`, the
  * fixture's engine over it, by which the fixture observes and arranges as another process would. The arrangements
  * are rows the fixture writes by hand, as the PostgreSQL leg's are SQL of the fixture: they are spelled here and not
  * taken from the storage's codec, so they also say what the storage's rows are.
  */
final class ClickHouseDeployment(val database: TestDatabase,val own: ClickHouseEngine) extends DeploymentStore:
  private def notYet[A](what: String,slice: String): IO[A] = IO.raiseError(NotOnClickHouseYet(what,slice))
  def start(config: Config,authority: Option[RootAuthorityProvider]): Resource[IO,Started] = Resource.eval(notYet("start of the service","S2-M3"))
  def watching(config: Config,watch: SearchEmbedding.Watch,lines: String => IO[Unit]): Resource[IO,Started] =
    Resource.eval(notYet("start of the service under a watch of its embedding service","S2-M3"))
  def startOver(config: Config,around: StartStores => StartStores,lines: String => IO[Unit]): Resource[IO,Started] =
    Resource.eval(notYet("start of the service over a case's ports","S2-M3"))
  def migrate(config: Config,authority: Option[RootAuthorityProvider]): IO[Unit] = notYet("`migrate CONFIG`","S2-M3")
  def binding(config: Config,files: RootDirectories): Resource[IO,RootBindingStore] =
    ClickHouseLeg.engine(database).map(engine => new ClickHouseRootBinding(engine,files.lease))
  def migration(config: Config): Resource[IO,RootMigrationStore] =
    ClickHouseLeg.engine(database).map(engine => new ClickHouseRootMigration(engine,database.endpoint))
  def observe: IO[RootOwnershipState] = ClickHouseRootBinding.observe(own,None)
  /** No table in the database: the engine's two are the store's schema, and nothing is stored without them. */
  def pristine: IO[Boolean] = IO.blocking(database.rows("SELECT count() AS tables FROM system.tables WHERE database = currentDatabase()").head.whole("tables") == 0)
  def contents: IO[AnyRef] = notYet("artifacts, receipts, grants, passwords or snapshots","S2-M2")
  def manifests: IO[List[AdoptedManifest]] = notYet("ledger of the index's manifests","S2-M3")
  def adopt(manifest: EmbeddingManifest,source: ManifestSource): IO[Unit] = notYet("ledger of the index's manifests","S2-M3")
  /** ClickHouse shows a service's user no client connected to the store: there is no second client to hold. */
  def client: Resource[IO,Unit] = Resource.eval(IO.raiseError(new NotOnClickHouseYet("ClickHouse shows a service's user no client connected to " +
    "the store, so this leg has no second client to hold: the cases of the sample stay the other stores', and the fence's cases stand in their place " +
    "(slices S2-M2 and S2-M3)")))
  def rebind(identity: Array[Byte]): IO[Unit] = own.write { view =>
    Require(view.get("manure.root","binding").nonEmpty,"fixture-unbound")
    view.put(Row("manure.root","binding",java.util.HexFormat.of().formatHex(identity),Columns.empty))
  }
  def unbind: IO[Unit] = own.write(_.delete("manure.root","binding"))
  def imported(record: ImportedDestination): IO[Unit] = own.write(_.put(Row("manure.root","destination",Json.obj("id" -> Json.fromString(record.id),
    "root" -> Json.fromString(record.root),"source" -> Json.fromString(record.source),"writesStarted" -> Json.fromBoolean(record.writesStarted)).noSpaces,Columns.empty)))

final class RootBindingClickHouseSuite extends RootBindingContract(ClickHouseLeg)
