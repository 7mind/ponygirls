package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.{AccessEpochs, ActivityIndex, ActivityTestData, ArchiveDeclaration, ArchiveLifecycle, Config, ContractStore, HintFixture,
  HintTestData, IndexProfileCatalog, StoreAdapter, StorePart}
import chronicle.storage.files.{ClickHouseDiskFixture, DiskByteFixture}
import ponygirls.clickhouse.ClickHouseEngine
import scala.concurrent.duration.Duration
import scala.util.Using

private[clickhouse] object ClickHouseFilesystemAdapter extends StoreAdapter {
  object Uploads extends StoreAdapter {
    override val parts: Set[StorePart] = ClickHouseAdapter.parts
    override val lastPhase: Boolean = ClickHouseAdapter.lastPhase
    override def caseBound(own: Duration): Duration = ClickHouseAdapter.caseBound(own)
    def store(config: Config)(run: ContractStore => Unit): Unit = ClickHouseAdapter.withFilesystemUploads(config)(run)
    def unstarted(config: Config)(run: (ArchiveLifecycle, AccessEpochs) => Unit): Unit = ClickHouseFilesystemAdapter.unstarted(config)(run)
    def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = ClickHouseFilesystemAdapter.activity(seed)(run)
    def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = ClickHouseFilesystemAdapter.hints(seed)(run)
  }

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
  def headSnapshot(storage: ClickHouseStorage, reader: String, id: java.util.UUID): chronicle.api.IngestRequest = storage.reading { view =>
    import chronicle.api.{RawFile, RawFileInfo}
    val (source, _, _) = Reads.source(view, reader, id, storage.indexingPolicy)
    val rev = Reads.revision(view, id, source.head)
    val held = Content.Held(source.owner, rev)
    val messages = (0 until rev.messages by 1000).toList.flatMap(from =>
      Content.values(view, held, Content.sizes(view, held, from, math.min(rev.messages, from + 1000))).map(Content.message))
    val placement = storage.filePlacement.get
    val root = RevRow.rawEncoding(rev.rawState)._1
    ClickHouseFileRows.checkPlacement(ClickHouseFileRows.archiveRoot(view), Some(placement.binding))
    val files = rev.files.zipWithIndex.map((file, index) => RawFileInfo(index, file.path, file.sha256, file.bytes))
    val manifest = RawFiles.Manifest(id, rev.revision, rev.binding, rev.epoch, rev.segments, files, root)
    rev.request.copy(messages = messages, files = files.map { file =>
      val data = new java.io.ByteArrayOutputStream(Math.toIntExact(file.bytes))
      val cap = RawFiles.windowBytes(view.maxAnswerBytes).toLong
      var from = 0L
      while (from < file.bytes) {
        val until = from + (file.bytes - from).min(cap)
        data.write(placement.window(view, manifest, file.index, from, until))
        from = until
      }
      RawFile(file.path, file.sha256, data.toString(java.nio.charset.StandardCharsets.UTF_8))
    })
  }
  def diskSelection(root: DiskByteFixture.Root): ClickHouseFilePlacement.Selection =
    ClickHouseDiskFixture.selection(root) { (reserve, adopt, open) =>
      ClickHouseFilePlacement.diskWith(reserve, root.checkAdoptable, adopt, open)
    }
  def withDirectory[A](work: DiskByteFixture.Root => A): A = DiskByteFixture.unbound { root =>
    // java.io.tmpdir may be relative, but the ancestry base must be absolute.
    work(DiskByteFixture.Root(root.base.toAbsolutePath, root.path.toAbsolutePath))
  }
  def withDisk[A](work: (ClickHouseFixture, DiskByteFixture.Root) => A): A = withDirectory(root => ClickHouseFixture(work(_, root)))
}
