package haystack.application

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import distage.ModuleDef
import haystack.{EmbeddingVectors, HttpModule, ItemApi, RetrievalApi, ServingModels, SharedIndex, SharedSessions}
import haystack.auth.{AccountService, Auth, RequestAccess}
import haystack.http.{Http, LiveHub, Mcp}
import haystack.query.FindBounds
import haystack.retrieval.HaystackRetrieval
import java.nio.file.Path
import ponygirls.retrieval.{RetrievalMode, RetrievalPage}
import ponygirls.runtime.{CatsIOInjector, CheckedIO, CheckedIOError}

/** Direct fixtures like TestItems: the suite owns the already-open store, client, sessions and clock. */
final class TestQueries(binding: HaystackRetrieval) {
  private given CheckedIOError = new CheckedIOError
  private val settings = HttpModule.settings(binding)
  private val vectors = new EmbeddingVectors(binding)
  private val now = IO.realTimeInstant.map(Right(_))
  val retrieval: RetrievalApi = new RetrievalService.Impl[CheckedIO](settings, new SharedIndex(binding), vectors, now)

  def search(text: String, mode: RetrievalMode, project: Option[String], includeArchived: Boolean, offset: Int, limit: Int): IO[RetrievalPage] =
    retrieval.search(text, Some(mode), project, includeArchived, offset, limit).rethrow.map(_.page)

  def http(auth: () => Auth, items: ItemApi, hub: LiveHub, webRoot: Option[Path], accounts: AccountService, models: Option[ServingModels]): Http = {
    val finder = new FindService.Impl[CheckedIO](items, settings, vectors, FindBounds.Production, now)
    val access = new RequestAccess.Impl[CheckedIO](new SharedSessions(accounts))
    new Http(auth, items, hub, webRoot, retrieval, accounts, models, finder, access, new Mcp(items, retrieval))
  }
}
object TestQueries {
  /** Keep the production HTTP graph open alongside the store for the surface contracts. */
  def serving(binding: HaystackRetrieval, auth: () => Auth, items: ItemApi, hub: LiveHub, accounts: AccountService): Resource[IO, Http] = {
    val graph = new ModuleDef {
      include(new HttpModule(auth, None, accounts, None))
      make[ItemApi].fromValue(items)
      make[LiveHub].fromValue(hub)
      make[HaystackRetrieval].fromValue(binding)
      make[CheckedIO[Nothing, java.time.Instant]].fromValue(IO.realTimeInstant.map(Right(_)))
    }
    CatsIOInjector().produceGet[Http](graph).toCats[IO]
  }
}
