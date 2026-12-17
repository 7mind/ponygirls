package blabber

import blabber.application.{SearchFailure, SearchService, SearchSettings, SearchUnits, SearchVectors, TimeSource}
import blabber.domain.Fault
import blabber.storage.{ChatReads, ChatStore}
import distage.{ModuleDef, TagKK}
import java.time.Instant
import ponygirls.retrieval.{EmbeddingClient, QueryVector, RetrievalError, RetrievalMode, UnavailableReason}
import ponygirls.runtime.CheckedIO
import ponygirls.storage.StorageFailure

type SearchApi = SearchService[CheckedIO]

/** The store and the query client are already open under the selected storage and embedding profile. Neither is
  * the background admission used by the projection and worker. */
final class SearchModule(store: ChatStore, queries: Option[EmbeddingClient], time: TimeSource, settings: SearchSettings) extends ModuleDef {
  include(SearchModule.logic[CheckedIO])
  make[ChatStore].fromValue(store)
  make[Option[EmbeddingClient]].fromValue(queries)
  make[CheckedIO[Nothing, Instant]].fromValue(time.now.map(Right(_)))
  make[SearchSettings].fromValue(settings)
  make[SearchUnits[CheckedIO]].from[ChatSearchUnits]
  make[SearchVectors[CheckedIO]].from[QueryVectors]
}
object SearchModule {
  def logic[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[SearchService[F]].from[SearchService.Impl[F]]
  }
}

/** Fail the synchronous callback on a refusal so the store sees a failed unit, not a successful read of a Left.
  * Lift only the declared failures after that unit ends; unclassified failures and cancellation stay on the fiber. */
final class ChatSearchUnits(store: ChatStore) extends SearchUnits[CheckedIO] {
  def read[A](work: ChatReads => Either[Fault, A]): CheckedIO[SearchFailure, A] =
    store.read(view => work(view).fold(throw _, identity)).map[Either[SearchFailure, A]](Right(_)).recover {
      case refused: Fault => Left(refused)
      case failed: StorageFailure => Left(failed)
      case failed: RetrievalError => Left(failed)
    }
}

final class QueryVectors(queries: Option[EmbeddingClient]) extends SearchVectors[CheckedIO] {
  def configured: Boolean = queries.nonEmpty
  def vector(mode: RetrievalMode, query: String): CheckedIO[UnavailableReason, Option[List[Double]]] =
    QueryVector(queries, mode, query).map[Either[UnavailableReason, Option[List[Double]]]](Right(_)).recover {
      case RetrievalError(_, _, Some(reason)) => Left(reason)
    }
}
