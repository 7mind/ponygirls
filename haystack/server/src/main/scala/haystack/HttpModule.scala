package haystack

import cats.effect.IO
import distage.{ModuleDef, TagKK}
import haystack.application.*
import haystack.auth.{AccessFailure, AccountService, Auth, Authenticated, RequestAccess, RequestHeaders, SessionCalls}
import haystack.domain.Fault
import haystack.http.{Http, Mcp}
import haystack.query.FindBounds
import haystack.retrieval.HaystackRetrieval
import java.nio.file.Path
import ponygirls.auth.AccountFailure
import ponygirls.retrieval.{QueryVector, RetrievalError, RetrievalMode, RetrievalReads, UnavailableReason}
import ponygirls.runtime.CheckedIO
import ponygirls.storage.StorageFailure

type RetrievalApi = RetrievalService[CheckedIO]

/** The already-open store, account plane and embedding binding are owned by the serving process. */
final class HttpModule(getAuth: () => Auth, webRoot: Option[Path], accounts: AccountService, models: Option[ServingModels]) extends ModuleDef {
  include(HttpModule.logic[CheckedIO])
  make[() => Auth].fromValue(getAuth)
  make[Option[Path]].fromValue(webRoot)
  make[AccountService].fromValue(accounts)
  make[Option[ServingModels]].fromValue(models)
  make[FindBounds].fromValue(FindBounds.Production)
  make[RetrievalSettings].from((binding: HaystackRetrieval) => HttpModule.settings(binding))
  make[QueryVectors[CheckedIO]].from[EmbeddingVectors]
  make[RetrievalUnits[CheckedIO]].from[SharedIndex]
  make[SessionCalls[CheckedIO]].from[SharedSessions]
  make[Mcp]
  make[Http]
}
object HttpModule {
  def logic[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[FindService[F]].from[FindService.Impl[F]]
    make[RetrievalService[F]].from[RetrievalService.Impl[F]]
    make[RequestAccess[F]].from[RequestAccess.Impl[F]]
  }
  def settings(binding: HaystackRetrieval): RetrievalSettings = RetrievalSettings(binding.policy, binding.profile, binding.embedding.nonEmpty)
}

final class EmbeddingVectors(binding: HaystackRetrieval) extends QueryVectors[CheckedIO] {
  def vector(mode: RetrievalMode, text: String): CheckedIO[UnavailableReason, Option[List[Double]]] =
    IO.defer(QueryVector(binding.embedding, mode, text)).map[Either[UnavailableReason, Option[List[Double]]]](Right(_)).recover {
      case RetrievalError(_, _, Some(reason)) => Left(reason)
    }
}

/** Leave the callback synchronous: the store sees a failed read before its refusal becomes a value. */
final class SharedIndex(binding: HaystackRetrieval) extends RetrievalUnits[CheckedIO] {
  def read[A](work: RetrievalReads => A): CheckedIO[RetrievalFailure, A] =
    binding.index.read(work).map[Either[RetrievalFailure, A]](Right(_)).recover {
      case refused: RetrievalError => Left(refused)
      case failed: StorageFailure => Left(failed)
    }
}

final class SharedSessions(accounts: AccountService) extends SessionCalls[CheckedIO] {
  def resolve(headers: RequestHeaders, mutate: Boolean): CheckedIO[AccessFailure, Authenticated] = SharedSessions.checked(accounts.resolve(headers, mutate))
  def logout(captured: Authenticated): CheckedIO[AccessFailure, Unit] = SharedSessions.checked(accounts.logoutLegacy(captured))
}
object SharedSessions {
  def checked[A](call: IO[A]): CheckedIO[AccessFailure, A] = call.map[Either[AccessFailure, A]](Right(_)).recover {
    case refused: Fault => Left(refused)
    case refused: AccountFailure => Left(refused)
    case failed: StorageFailure => Left(failed)
  }
}
