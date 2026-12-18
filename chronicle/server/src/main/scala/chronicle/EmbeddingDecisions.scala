package chronicle

import izumi.functional.bio.{Error2,F,Functor2,Monad2}
import ponygirls.retrieval.{AdoptedManifest,Adoption,EmbeddingManifest,IdentityState,ManifestSource,RetrievalError}

/** At startup the provider must not be queried until the ledger read has released its resources. Once bound,
  * it is the live state, not the startup decision, that determines whether embedding is held. */
private[chronicle] object EmbeddingDecisions {
  def asked[F[+_,+_]: Error2](current: F[RetrievalError,EmbeddingManifest]): F[DomainError,Either[String,EmbeddingManifest]] =
    current.redeem({
      case RetrievalError("config",detail,_) => F.fail(DomainError("config",detail))
      case failure => F.pure(Left(failure.code))
    },manifest => F.pure(Right(manifest)))

  def resolve[F[+_,+_]: Error2](file: ConfigFile,read: F[StoreUnits.Failure,Option[AdoptedManifest]],
      current: => F[RetrievalError,EmbeddingManifest]): F[StoreUnits.Failure | DomainError,EmbeddingIdentity.Resolved] = for {
    saved <- read
    answer <- asked(current)
    adoption <- F.fromEither {
      try Right(Adoption.decide(saved,answer)) catch { case error: RetrievalError => Left(DomainError(error.code,error.detail)) }
    }
    config <- F.fromEither {
      try Right(file.resolved(adoption.manifest)) catch { case error: DomainError => Left(error) }
    }
  } yield EmbeddingIdentity.Resolved(config,EmbeddingResolution(saved,adoption,ManifestSource.Reported),adoption.verified)

  def held[F[+_,+_]: Functor2](state: F[Nothing,IdentityState]): F[Nothing,Boolean] = state.map {
    case _: IdentityState.Changed => true
    case _ => false
  }

  def rebuilding[F[+_,+_]: Monad2](onHold: F[Nothing,Boolean],read: F[StoreUnits.Failure,Boolean]): F[StoreUnits.Failure,Boolean] =
    onHold.flatMap(held => if(held) F.pure(false) else read)
}
