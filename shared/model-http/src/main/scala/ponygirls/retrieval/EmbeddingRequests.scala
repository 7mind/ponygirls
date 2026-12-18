package ponygirls.retrieval

import distage.{ModuleDef, TagKK}
import izumi.functional.bio.{Error2, F, Monad2}
import java.nio.charset.StandardCharsets.UTF_8
import scala.concurrent.duration.FiniteDuration

/** Admission and accounting shared by a binding's HTTP and in-memory clients. */
private[retrieval] trait EmbeddingRequests[F[+_, +_]] {
  def call(purpose: EmbeddingPurpose, text: List[String], admit: F[RetrievalError, Unit]): F[RetrievalError, List[List[Double]]]
}
private[retrieval] object EmbeddingRequests {
  import EmbeddingClient.Batch
  type Result = (List[List[Double]], EmbeddingCallEnd)

  trait Provider[F[+_, +_]] {
    def send(batch: Batch, admit: F[RetrievalError, Unit]): F[RetrievalError, Result]
  }
  trait Transport[F[+_, +_]] {
    type Key
    def credential: F[RetrievalError, Key]
    def post(key: Key, batch: Batch): F[RetrievalError, Result]
  }
  /** Recheck a reported identity after both waits (slot and credential), before the caller's final grant. */
  final class Guarded[F[+_, +_]: Monad2](transport: Transport[F], before: F[RetrievalError, Unit]) extends Provider[F] {
    def send(batch: Batch, admit: F[RetrievalError, Unit]): F[RetrievalError, Result] =
      transport.credential.flatMap(key => before *> admit *> transport.post(key, batch))
  }

  trait Capacity[F[+_, +_]] {
    def within[A](deadline: FiniteDuration, expired: => RetrievalError)(work: F[RetrievalError, A]): F[RetrievalError, A]
    def admitted[A](full: => RetrievalError)(work: => F[RetrievalError, A]): F[RetrievalError, A]
    def running[A](work: => F[RetrievalError, A]): F[RetrievalError, A]
  }
  trait Marks[F[+_, +_]] {
    def queued: F[Nothing, Unit]
    def started: F[Nothing, Unit]
    def left: F[Nothing, Unit]
  }
  trait Accounting[F[+_, +_]] {
    /** Acquire best-effort marks and tell the actual outcome once, including cancellation and unclassified failures. */
    def observed(purpose: EmbeddingPurpose)(work: Marks[F] => F[RetrievalError, Result]): F[RetrievalError, List[List[Double]]]
  }

  def logic[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[EmbeddingRequests[F]].from[Impl[F]]
  }
  def guarded[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[Provider[F]].from[Guarded[F]]
  }

  final class Impl[F[+_, +_]: Error2](space: EmbeddingSpace, limits: EmbeddingRequestLimits, before: F[RetrievalError, Unit],
    capacity: Capacity[F], accounting: Accounting[F], provider: Provider[F]) extends EmbeddingRequests[F] {

    private def batch(purpose: EmbeddingPurpose, text: List[String]): Either[RetrievalError, Batch] = try {
      val prefix = if (purpose == EmbeddingPurpose.Query) space.queryPrefix else space.documentPrefix
      val inputs = text.map(prefix + _)
      RetrievalChecks(inputs.nonEmpty && inputs.size <= limits.maxBatch, "invalid", "embedding batch bound")
      // The bound check encodes every input: the bytes of the request's inputs are what it measured, added.
      val bytes = inputs.foldLeft(0L) { (sum, input) =>
        RetrievalChecks(UTF_8.newEncoder().canEncode(input), "invalid", "embedding input bound including prefix")
        val length = input.getBytes(UTF_8).length
        RetrievalChecks(length <= limits.maxInputBytes, "invalid", "embedding input bound including prefix")
        sum + length
      }
      val payload = EmbeddingCodec.payload(space.model, inputs, space.dimensions, space.sendDimensions)
      RetrievalChecks(payload.noSpaces.getBytes(UTF_8).length <= limits.maxRequestBytes, "invalid", "embedding request byte bound")
      Right(new Batch(inputs, payload, bytes))
    } catch { case refused: RetrievalError => Left(refused) }

    /** The hold and validation precede the deadline. The deadline covers both permits but is inside the
      * observation, so an expiry is reported as a failure. Return the running slot only after `left`. */
    def call(purpose: EmbeddingPurpose, text: List[String], admit: F[RetrievalError, Unit]): F[RetrievalError, List[List[Double]]] =
      accounting.observed(purpose) { seen =>
        (before *> F.fromEither(batch(purpose, text))).flatMap { request =>
          capacity.within(limits.deadline, RetrievalError("model-timeout", "model deadline exceeded")) {
            capacity.admitted(RetrievalError("model-busy", "model admission queue full")) {
              seen.queued *> capacity.running {
                F.guarantee(seen.started *> provider.send(request, admit), seen.left)
              }
            }
          }
        }
      }
  }
}
