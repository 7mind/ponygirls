package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.UploadPhase
import chronicle.plugins.StoreModules
import distage.{Module, ModuleDef}
import java.util.UUID

/** The HTTP failure contract over the registered ClickHouse store: the routes' ports are the ones the admitted serving
  * graph gives (authentication, run authorization, archive, uploads, raw, search and the collectors' store: no
  * PostgreSQL), and what the case reads of the store is read from the same storage beside the failure decorators. */
private[clickhouse] object StoreFailureHttpClickHouse extends StoreFailureHttpFixture {
  /** The ports of the serving graph that the contract's routes are assembled over. */
  private[clickhouse] final class Root(val config: Config, val selected: ClickHouseSelectedStore, val auth: Auth, val archive: SessionArchive, val reads: SessionReads,
      val raw: RawStore, val uploads: UploadStore, val collectors: CollectorProgressStore, val search: SearchIndex, val archiveIndex: ArchiveIndex,
      val epochs: AccessEpochs, val activity: ActivityIndex, val hints: ExpressionHintIndex, val runs: RunAuthorization)

  private val graph: Module = StoreModules.production ++ new ModuleDef { make[Root] }

  private def ports(root: Root): StoreFailureHttpPorts = {
    val native = root.selected.native
    // The store's own hooks over the storage that serves, for what no port of it answers.
    val store = new ClickHouseStore(root.config, native, () => native)
    val observed = new StoreFailureObservations {
      def jobs(): Int = store.queue.rows.size
      def liveUploads(owner: String): Int = store.liveUploads(owner)
      def uploadPhase(upload: UUID): Option[UploadPhase] = store.uploadRecord(upload).map(_.phase)
    }
    new StoreFailureHttpPorts(root.config, root.auth, native.accounts, native.mutations, root.archive, () => root.uploads, root.collectors, observed,
      root.reads, root.raw, root.search, root.epochs, root.archiveIndex, root.activity, root.hints, root.runs)
  }

  def scoped(run: StoreFailureHttpPorts => Unit): Unit = ClickHouseFixture { fixture =>
    val deployed = ClickHouseSelectedFixture.settings(Fixtures.config())
    ClickHouseSelectedFixture.prepare(deployed, fixture.db.endpoint)
    ClickHouseSelectedFixture.file(deployed, fixture.db.endpoint, None) { path =>
      DarkStoreProcess.serve[Root](path, graph, workersEnabled = false, EmbeddingIdentity.Watch.production, _ => IO.unit)
        .use(running => IO.blocking(run(ports(running.root)))).unsafeRunSync()
    }
  }
}

final class StoreFailureHttpClickHouseTest extends StoreFailureHttpContract(StoreFailureHttpClickHouse) {
  override val munitTimeout = ClickHouseAdapter.LegBound
}
