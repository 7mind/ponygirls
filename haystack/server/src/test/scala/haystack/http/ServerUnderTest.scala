package haystack.http

import cats.effect.IO
import haystack.ItemApi
import haystack.application.{TestItems, TestQueries}
import haystack.auth.{AccountService, Auth, ImperativeRuntime}
import haystack.retrieval.{HaystackRetrieval, ProjectionPolicy}
import haystack.storage.{HaystackStorage, StoreUnderTest, TestSupport}
import java.nio.file.Path
import ponygirls.auth.{AccountEvent, IndexingPolicy}

/** A lexical-only server over one storage, with the parts a case reaches for: the application and the routes know the
  * storage's ports only, so the same wiring serves every backend. */
final class ServerUnderTest(val storage: HaystackStorage, val accounts: AccountService, val hub: LiveHub, getAuth: () => Auth, webRoot: Option[Path]) {
  val retrieval: HaystackRetrieval = ServerUnderTest.retrieval(storage)
  val service: ItemApi = TestItems(storage.items)
  val http: Http = routes(service, retrieval)
  /** The routes over another application service or retrieval of the same storage (one that a case holds or delays). */
  def routes(service: ItemApi, retrieval: HaystackRetrieval): Http = TestQueries(retrieval).http(getAuth, service, hub, webRoot, accounts, None)
}
object ServerUnderTest {
  /** The corpus of the suites that state none: title, description and tags. */
  val Policy: ProjectionPolicy = ProjectionPolicy("server-under-test", true, Vector.empty, 4096)
  def retrieval(storage: HaystackStorage): HaystackRetrieval = new HaystackRetrieval(Policy, None, storage.index, storage.background, None, 4)
  /** `Main`'s start-up over a fresh storage of `store`, in its order: the store's own, the accounts with `initial`
    * installed, the projection; then the routes, which read the configuration through `getAuth`. */
  def start(store: StoreUnderTest, initial: Auth, getAuth: () => Auth, runtime: ImperativeRuntime, indexing: IndexingPolicy, webRoot: Option[Path]): IO[ServerUnderTest] =
    start(store, initial, getAuth, runtime, indexing, webRoot, AccountService.audit)
  /** `audit`: what the server's account events are given to, in place of the line `Main`'s server writes. */
  def start(store: StoreUnderTest, initial: Auth, getAuth: () => Auth, runtime: ImperativeRuntime, indexing: IndexingPolicy, webRoot: Option[Path],
      audit: AccountEvent => IO[Unit]): IO[ServerUnderTest] = {
    val storage = store.open(Policy, None, indexing)
    for {
      _ <- storage.migrate(TestSupport.Activity)
      accounts = new AccountService(ponygirls.auth.UnitsOpen.counted(storage.accounts), getAuth, runtime, indexing, audit)
      _ <- accounts.install(initial)
      hub <- LiveHub.create
      _ <- storage.initializeProjection
    } yield new ServerUnderTest(storage, accounts, hub, getAuth, webRoot)
  }
  /** With the configuration `auth` throughout, the default indexing policy and no web root. */
  def start(store: StoreUnderTest, auth: Auth, runtime: ImperativeRuntime): IO[ServerUnderTest] = start(store, auth, () => auth, runtime, IndexingPolicy.defaults, None)
}
