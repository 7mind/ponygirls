package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import chronicle.{Config, EmbeddingResolution}
import chronicle.storage.files.{ReservedObjectBytes, RootBinding}
import chronicle.storage.files.DiskImmutableBytes.Location
import chronicle.storage.transfer.Manifest.Bounds
import ponygirls.clickhouse.EngineConfig
import ponygirls.retrieval.AdoptedManifest

/** The behavioural red of unit c20a: the entrance a launcher would use for a completed import on an inherited directory,
  * as the code stood before it existed. The only entrances are the Store's, which refuse a Files import. */
private[chronicle] object ClickHouseImportedFilesStart {
  final class Probe private[clickhouse] (private[clickhouse] val store: ClickHouseImportedStoreStart.Probe) {
    def adoption: AdoptedManifest = store.adoption
    def occurrence: ClickHouseImportedStoreStart.Occurrence = store.occurrence
  }
  def probe(settings: EngineConfig): IO[Probe] = ClickHouseImportedStoreStart.probe(settings).map(new Probe(_))
  def start(settings: EngineConfig, config: Config, resolution: EmbeddingResolution, probed: Probe, bounds: Bounds, selected: RootBinding,
      location: Location): Resource[IO, ClickHouseDeclaredBootstrap.Ready] =
    ClickHouseImportedStoreStart.start(settings, config, resolution, probed.store, bounds)
  /** No guard: the placement's bytes as they are. */
  private[clickhouse] def sealedBytes(inner: ReservedObjectBytes): ReservedObjectBytes = inner
}
