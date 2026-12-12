package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.{AccessEpochs, ActivityIndex, ActivityTestData, ArchiveDeclaration, ArchiveLifecycle, Config, ContractStore, HintFixture,
  HintTestData, IndexProfileCatalog, StoreAdapter, StorePart}
import chronicle.storage.files.{ClickHouseDiskFixture, DiskByteFixture}
import ponygirls.clickhouse.ClickHouseEngine
import scala.concurrent.duration.Duration
import scala.util.Using

private[clickhouse] object ClickHouseFilesystemAdapter extends StoreAdapter {
  override val parts: Set[StorePart] = Set(StorePart.Raw, StorePart.Accounts)
  override def caseBound(own: Duration): Duration = ClickHouseAdapter.caseBound(own)
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = throw new NotBuilt("filesystem adapter Activity fixtures", "Raw only")
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = throw new NotBuilt("filesystem adapter hint fixtures", "Raw only")

  def store(config: Config)(run: ContractStore => Unit): Unit = ClickHouseAdapter.withFilesystem(config)(run)
  def unstarted(config: Config)(run: (ArchiveLifecycle, AccessEpochs) => Unit): Unit = withDisk { (fixture, root) =>
    Using.resource(diskSelection(root)) { selection =>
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
  def diskSelection(root: DiskByteFixture.Root): ClickHouseFilePlacement.Selection =
    ClickHouseDiskFixture.selection(root)(ClickHouseFilePlacement.diskWith)
  def withDirectory[A](work: DiskByteFixture.Root => A): A = DiskByteFixture.unbound { root =>
    // java.io.tmpdir may be relative, but the ancestry base must be absolute.
    work(DiskByteFixture.Root(root.base.toAbsolutePath, root.path.toAbsolutePath))
  }
  def withDisk[A](work: (ClickHouseFixture, DiskByteFixture.Root) => A): A = withDirectory(root => ClickHouseFixture(work(_, root)))
}
