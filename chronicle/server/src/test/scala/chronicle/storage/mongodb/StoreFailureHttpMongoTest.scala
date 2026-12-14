package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.UploadPhase
import chronicle.plugins.StoreModules
import distage.{Module, ModuleDef}
import java.util.UUID
import ponygirls.mongodb.Query

/** The HTTP failure contract over the registered MongoDB store: the routes' ports are the ones the admitted serving
  * graph gives (authentication, run authorization, archive, uploads, raw, search and the collectors' store: no
  * PostgreSQL), and what the case reads of the store is read from the same storage beside the failure decorators. */
private[mongodb] object StoreFailureHttpMongo extends StoreFailureHttpFixture {
  /** The ports of the serving graph that the contract's routes are assembled over. */
  private[mongodb] final class Root(val config: Config, val selected: MongoSelectedStore, val auth: Auth, val archive: SessionArchive, val reads: SessionReads,
      val raw: RawStore, val uploads: UploadStore, val collectors: CollectorProgressStore, val search: SearchIndex, val archiveIndex: ArchiveIndex,
      val epochs: AccessEpochs, val activity: ActivityIndex, val hints: ExpressionHintIndex, val runs: RunAuthorization)

  private val graph: Module = StoreModules.production ++ new ModuleDef { make[Root] }

  private def ports(root: Root): StoreFailureHttpPorts = {
    val storage = root.selected.storage
    val observed = new StoreFailureObservations {
      def jobs(): Int = storage.reading(unit => JobDocs.read(unit, Query.all).size)
      def liveUploads(owner: String): Int = storage.reading(UploadRows.live(_, owner))
      def uploadPhase(upload: UUID): Option[UploadPhase] = storage.reading(unit => UploadRows.get(unit, upload).map(_.phase))
    }
    new StoreFailureHttpPorts(root.config, root.auth, storage.accounts, storage.mutations, root.archive, () => root.uploads, root.collectors, observed,
      root.reads, root.raw, root.search, root.epochs, root.archiveIndex, root.activity, root.hints, root.runs)
  }

  def scoped(run: StoreFailureHttpPorts => Unit): Unit = MongoFixture { fixture => MongoSelectedFixture.directory { dir =>
    val config = MongoSelectedFixture.config()
    MongoSelectedFixture.prepare(fixture, config)
    val path = MongoSelectedFixture.file(dir.resolve("store.json"), fixture, config, None)
    DarkStoreProcess.serve[Root](path, graph, workersEnabled = false, MongoSelectedFixture.watch, _ => IO.unit)
      .use(running => IO.blocking(run(ports(running.root)))).unsafeRunSync()
  }}
}

final class StoreFailureHttpMongoTest extends StoreFailureHttpContract(StoreFailureHttpMongo)
