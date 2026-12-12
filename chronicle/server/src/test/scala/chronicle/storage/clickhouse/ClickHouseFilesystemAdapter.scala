package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.{AccessEpochs, ActivityIndex, ActivityTestData, ArchiveDeclaration, ArchiveLifecycle, Config, ContractStore, HintFixture,
  HintTestData, IndexProfileCatalog, StoreAdapter, StorePart}
import java.nio.file.{Files, Path}
import ponygirls.clickhouse.ClickHouseEngine
import scala.concurrent.duration.Duration
import scala.jdk.CollectionConverters.*
import scala.util.Using

private[clickhouse] object ClickHouseFilesystemAdapter extends StoreAdapter {
  override val parts: Set[StorePart] = Set(StorePart.Raw, StorePart.Accounts)
  override def caseBound(own: Duration): Duration = ClickHouseAdapter.caseBound(own)
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = throw new NotBuilt("filesystem adapter Activity fixtures", "Raw only")
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = throw new NotBuilt("filesystem adapter hint fixtures", "Raw only")

  def store(config: Config)(run: ContractStore => Unit): Unit = ClickHouseAdapter.withFilesystem(config)(run)
  def unstarted(config: Config)(run: (ArchiveLifecycle, AccessEpochs) => Unit): Unit = withDisk { (fixture, path) =>
    Using.resource(ClickHouseFilePlacement.disk(path)) { selection =>
      val storage = unopened(fixture.engine(), fixture.limits, config, selection, UnitSeam.none)
      run(storage, storage)
    }
  }
  def unopened(engine: ClickHouseEngine, limits: StorageLimits, config: Config,
      selection: ClickHouseFilePlacement.Selection, seam: UnitSeam): ClickHouseStorage =
    new ClickHouseStorage(engine, config, IndexProfileCatalog.current(config), global, limits, seam, Some(selection))
  def open(engine: ClickHouseEngine, limits: StorageLimits, config: Config,
      selection: ClickHouseFilePlacement.Selection, seam: UnitSeam): ClickHouseStorage = {
    val storage = unopened(engine, limits, config, selection, seam)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    selection.activate(storage)
    storage
  }
  def withDirectory[A](work: Path => A): A = {
    val path = Files.createTempDirectory("chronicle-clickhouse-raw-")
    try work(path)
    finally Using.resource(Files.walk(path))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  }
  def withDisk[A](work: (ClickHouseFixture, Path) => A): A = withDirectory(path => ClickHouseFixture(work(_, path)))
}
