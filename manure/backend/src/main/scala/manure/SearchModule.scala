package manure

import cats.effect.IO
import cats.syntax.all.*
import distage.{ModuleDef,TagKK}
import izumi.functional.bio.{Applicative2,Error2}
import java.time.Instant
import manure.{api => wire}
import ponygirls.auth.AccountFailure
import ponygirls.retrieval.*
import ponygirls.runtime.CheckedIO
import ponygirls.storage.StorageFailure

/** The store axis supplies SearchStore (including the memory store); the serving graph supplies its already
  * acquired embedding service, either the HTTP provider or the shared in-process provider. No second client,
  * pool or worker is opened for a query. */
private[manure] object SearchModule extends ModuleDef:
  include(logic[CheckedIO])
  make[Applicative2[CheckedIO]].using[Error2[CheckedIO]]
  make[SearchAccess].from[LiveSearchAccess]
  make[SearchHits].using[SearchProjection]
  make[SearchUnits[CheckedIO]].from[StoreSearchUnits]
  make[SearchVectors[CheckedIO]].from[ClientVectors]
  make[SearchLedger[CheckedIO]].from[StoreSearchLedger]
  make[Option[ConfiguredModel]].from { (service: Option[EmbeddingService],settings: Option[EmbeddingSettings]) =>
    service.zip(settings).map(ConfiguredModel(_,_))
  }
  make[Option[SearchManifest[CheckedIO]]].using[Option[ConfiguredModel]]
  make[CheckedIO[Nothing,Instant]].fromValue(SearchEmbedding.clock.map(Right(_)))
  make[SearchQueue[CheckedIO]].from[RetrievalQueue]
  make[IndexingEvent => IO[Unit]].fromValue(event => IO(System.err.println("manure " + event.line)))
  make[SearchEmbedding]
  make[Search]
  make[SearchWorker]

  def logic[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[SearchService[F]].from[SearchService.Impl[F]]
    make[SearchAdoption[F]].from[SearchAdoption.Impl[F]]
    make[SearchClaims[F]].from[SearchClaims.Impl[F]]
  }

/** Cats-facing edges of the HTTP routes and the background supervisor. */
final class Search(service: SearchService[CheckedIO]):
  def modes: List[wire.SearchMode] = service.modes
  def query(identity: Identity,q: wire.SearchQuery,origin: ApiOrigin): IO[wire.SearchPage] = service.query(identity,q,origin).rethrow

final class SearchWorker(claims: SearchClaims[CheckedIO]):
  def once(): IO[Boolean] = claims.once().rethrow
  def run: IO[Nothing] = claims.run.rethrow

private final class LiveSearchAccess(auth: Auth) extends SearchAccess:
  def live(accounts: AuthReads,identity: Identity): Boolean = auth.live(accounts,identity)

/** Only declared refusals enter the checked channel, and only after the unit has ended. A callback throws
  * through the store so a failed reconciliation rolls back. Defects and cancellation stay on the same IO fiber. */
private object SearchEffects:
  def model[A](action: => IO[A]): CheckedIO[RetrievalError,A] =
    IO.defer(action).map[Either[RetrievalError,A]](Right(_)).recover { case refused: RetrievalError => Left(refused) }
  def index[A](action: => IO[A]): CheckedIO[SearchIndexFailure,A] =
    model(action).recover[Either[SearchIndexFailure,A]] {
      case refused: DomainError => Left(refused)
      case refused: StorageFailure => Left(refused)
    }
  def unit[A](action: => IO[A]): CheckedIO[SearchFailure,A] =
    index(action).recover[Either[SearchFailure,A]] { case refused: AccountFailure => Left(refused) }

private final class StoreSearchUnits(store: SearchStore) extends SearchUnits[CheckedIO]:
  def read[A](work: SearchReads => A): CheckedIO[SearchFailure | DirectoryChanged,A] =
    SearchEffects.unit(store.read(work)).recover { case changed: DirectoryChanged => Left(changed) }
  def reconcile[A](work: SearchReads => A): CheckedIO[SearchFailure,A] = SearchEffects.unit(store.transaction(work))

private final class ClientVectors(client: Option[EmbeddingClient]) extends SearchVectors[CheckedIO]:
  def configured: Boolean = client.nonEmpty
  def vector(mode: RetrievalMode,text: String): CheckedIO[RetrievalError,Option[List[Double]]] =
    SearchEffects.model(QueryVector(client,mode,text))

private final class StoreSearchLedger(store: SearchStore) extends SearchLedger[CheckedIO]:
  def adopted(): CheckedIO[SearchIndexFailure,Option[AdoptedManifest]] = SearchEffects.index(store.adopted())
  def opening(value: Option[IndexOpening]): CheckedIO[SearchIndexFailure,Unit] = SearchEffects.index(store.opening(value))

private[manure] final case class ConfiguredModel(service: EmbeddingService,settings: EmbeddingSettings) extends SearchManifest[CheckedIO]:
  def source: ManifestSource = service.source
  def current: CheckedIO[RetrievalError,EmbeddingManifest] = SearchEffects.model(service.current)

/** `index` is SearchStore.indexing, on the store's background admission. The library's loop, not a second poll
  * loop, owns the worker's failure events, pacing and release of a cancelled claim. */
private final class RetrievalQueue(index: RetrievalStore,client: Option[EmbeddingClient],clock: IO[Instant],events: IndexingEvent => IO[Unit]) extends SearchQueue[CheckedIO]:
  def worker(settings: EmbeddingSettings): Option[SearchQueue.Worker[CheckedIO]] = client.map { model =>
    val worker = new IndexingWorker(index,model,settings.batchSize,settings.leaseSeconds,settings.pollInterval,clock,events)
    SearchQueue.Worker[CheckedIO](SearchEffects.unit(worker.once),worker.run)
  }
  def idle: CheckedIO[Nothing,Nothing] = IO.never
