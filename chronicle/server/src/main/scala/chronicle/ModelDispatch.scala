package chronicle

import distage.{ModuleDef,TagKK}
import io.circe.Json
import izumi.functional.bio.{Error2,F}
import ponygirls.retrieval.RetrievalError

private[chronicle] trait ModelDispatch[F[+_,+_]] {
  import ModelDispatch.*
  def post[A](context: ModelCallContext,marks: Marks[F],before: Option[() => F[RetrievalError,Unit]],grant: F[Failure,Unit])(
      prepare: F[Nothing,Exchange[F,A]]): F[DomainError,A]
}

private[chronicle] object ModelDispatch {
  type Failure = DomainError | RetrievalError

  trait Marks[F[+_,+_]] {
    def queued: F[Nothing,Unit]
    def started: F[Nothing,Unit]
    def left: F[Nothing,Unit]
    def answered(usage: ProviderUsage): F[Nothing,Unit]
  }
  trait Scopes[F[+_,+_]] {
    def slot[A](purpose: ModelWorkload)(work: => F[DomainError,A])(leave: => F[Nothing,Unit]): F[DomainError,A]
    def ticket[A](context: ModelCallContext)(work: (ProviderUsage => F[Nothing,Unit]) => F[DomainError,A]): F[DomainError,A]
  }
  /** Resolving the credential yields the bound operation, never the secret. Its callback runs inside
    * response ownership, before the client's decoder can reject the answer. */
  type Send[F[+_,+_],A] = (Json => F[Nothing,Unit]) => F[Failure,A]
  final class Exchange[F[+_,+_],A](val credential: F[RetrievalError,Send[F,A]],val status: F[Nothing,Option[Int]])

  def logic[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[ModelDispatch[F]].from[Impl[F]]
  }

  private final class Impl[F[+_,+_]: Error2](scopes: Scopes[F]) extends ModelDispatch[F] {
    def post[A](context: ModelCallContext,marks: Marks[F],before: Option[() => F[RetrievalError,Unit]],grant: F[Failure,Unit])(
        prepare: F[Nothing,Exchange[F,A]]): F[DomainError,A] = {
      def check: F[DomainError,Unit] = before match {
        case None => F.unit
        case Some(guard) => guard().leftMap(error => new EmbeddingHeld(error.code,error.detail))
      }
      def observed(exchange: Exchange[F,A]): F[DomainError,A] = scopes.ticket(context) { capture =>
        def credentialFailure(error: RetrievalError): Failure =
          if(error.code=="config") new ModelCredentialFailure(error.detail) else error
        val result: F[Failure,A] = exchange.credential.leftMap(credentialFailure).flatMap { send =>
          // Admission and credential I/O can wait. Recheck here, without keeping JDBC resources across dispatch.
          // This is the authorization point, not a guarantee of recall once dispatch is authorized.
          check *> grant *> send { json =>
            val reported=ProviderUsage.parse(json,context.purpose)
            capture(reported) *> marks.answered(reported)
          }
        }
        result.catchAll(error => refusal(error,exchange.status))
      }
      check.flatMap { _ =>
        marks.queued *> scopes.slot(context.purpose) {
          // The call is in flight from here until it gives the slot back: `left` is told before the slot is free.
          marks.started *> prepare.flatMap(observed)
        }(marks.left)
      }
    }

    private def refusal(error: Failure,status: F[Nothing,Option[Int]]): F[DomainError,Nothing] = error match {
      case original: DomainError => F.fail(original)
      case failure: RetrievalError => failure.code match {
        case "model-response-bound" => F.fail(ModelRejection.from(ModelRejectionReason.ResponseByteBound))
        case "model-json" => F.fail(ModelRejection.from(ModelRejectionReason.ModelJsonInvalid))
        case "model-http" => status.flatMap(observed => F.fail(observed.fold(DomainError(failure.code,failure.detail))(new ModelHttpStatus(_,failure.detail))))
        case _ => F.fail(DomainError(failure.code,failure.detail))
      }
    }
  }
}
