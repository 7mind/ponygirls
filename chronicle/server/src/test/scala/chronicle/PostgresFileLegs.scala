package chronicle

private final class PostgresFileAdapter(stated: Option[SpaceForm]) extends StoreAdapter {
  override def form(config: Config): SpaceForm = stated.getOrElse(PostgresAdapter.form(config))
  def store(config: Config)(run: ContractStore => Unit): Unit = PostgresAdapter.fileDatabase(config,stated)(run)
  def unstarted(config: Config)(run: (ArchiveLifecycle,AccessEpochs) => Unit): Unit = PostgresAdapter.unstarted(config)(run)
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = PostgresAdapter.activity(seed)(run)
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = PostgresAdapter.hints(seed)(run)
}

final class UploadStorePostgresBytesTest extends UploadStoreContract(new PostgresFileAdapter(None))
final class RawStorePostgresBytesTest extends RawStoreContract(new PostgresFileAdapter(None))
final class StorageMaintenancePostgresBytesTest extends StorageMaintenanceContract(new PostgresFileAdapter(None))
final class StorageMaintenancePostgresBytesPieceTest extends StorageMaintenanceContract(new PostgresFileAdapter(Some(SpaceForm.Piece)))
