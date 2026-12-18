package ponygirls.retrieval

import distage.{ModuleDef, TagKK}
import izumi.functional.bio.{Error2, F}
import java.time.Instant

/** One reported service, with a separate watch and guard for each binding. */
private[retrieval] trait ReportedIdentity[F[+_, +_]] {
  import ReportedIdentity.Binding
  def current: F[RetrievalError, EmbeddingManifest]
  def initial(manifest: EmbeddingManifest, verified: Boolean): F[RetrievalError, IdentityState]
  def before(binding: Binding[F]): F[RetrievalError, Unit]
  def answer(binding: Binding[F], stamps: List[String]): F[RetrievalError, Unit]
  def watch(binding: Binding[F]): F[Nothing, Nothing]
}
private[retrieval] object ReportedIdentity {
  final case class Unanswered(code: String)
  trait Reports[F[+_, +_]] {
    type Key
    def credential: F[RetrievalError, Key]
    def get(key: Key): F[RetrievalError, EmbeddingManifest]
    /** Only the watch observes every failed question, including an unclassified failure, by its safe code. */
    def observe(question: F[RetrievalError, EmbeddingManifest]): F[Unanswered, EmbeddingManifest]
  }
  trait Binding[F[+_, +_]] {
    def manifest: EmbeddingManifest
    def read: F[Nothing, IdentityState]
    def modify(change: IdentityState => (IdentityState, Option[ManifestEvent])): F[Nothing, Option[ManifestEvent]]
    def wake: F[Nothing, Unit]
    def await: F[Nothing, Unit]
  }

  def logic[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[ReportedIdentity[F]].from[Impl[F]]
  }

  final class Impl[F[+_, +_]: Error2](transport: EmbeddingTransport, reports: Reports[F], clock: F[Nothing, Instant],
    events: ManifestEvent => F[ModelLog.Lost.type, Unit]) extends ReportedIdentity[F] {
    /** An answer that is no JSON is no valid manifest: the transport's `model-json` is `model-identity` here. */
    def current: F[RetrievalError, EmbeddingManifest] = reports.credential.flatMap(reports.get).leftMap {
      case RetrievalError("model-json", _, _) => RetrievalError("model-identity", "the manifest is no JSON")
      case other => other
    }

    def initial(manifest: EmbeddingManifest, verified: Boolean): F[RetrievalError, IdentityState] =
      F.fromEither {
        try {
          manifest.validate()
          transport.endpoint(manifest.space).validate()
          Right(())
        } catch { case refused: RetrievalError => Left(refused) }
      } *> clock.map(now => if (verified) IdentityState.Verified(now) else IdentityState.Unverified(now))

    def before(binding: Binding[F]): F[RetrievalError, Unit] = binding.read.flatMap {
      case _: IdentityState.Changed => F.fail(RetrievalError("model-identity", "the embedding service reports another manifest than the bound one: embedding is held"))
      case _ => F.unit
    }
    /** Exactly one stamp, and it is the bound manifest's id; nothing of a refused answer is told. */
    def answer(binding: Binding[F], stamps: List[String]): F[RetrievalError, Unit] =
      if (stamps == List(binding.manifest.id)) F.unit
      else binding.wake *> F.fail(RetrievalError("model-identity", "the embedding answer does not carry the stamp of the bound manifest"))

    /** Asks when the interval has passed since the last answer, and at once when an answer was refused for its stamp. */
    def watch(binding: Binding[F]): F[Nothing, Nothing] = (for {
      _ <- binding.await
      answer <- reports.observe(current).attempt
      now <- clock
      event <- binding.modify(prior => learned(binding.manifest, prior, answer, now))
      _ <- F.traverse_(event)(e => events(e).catchAll(_ => F.unit))
    } yield ()).forever
  }

  /** What a binding of `bound` in state `prior` knows once its service was asked at `now`, and what its log is told:
    * an event for a transition, none while the answer says what the state holds already.
    *
    * `Verified` is the answer's time at every answer of the bound manifest. `Unverified` keeps the time of the first
    * failure. `Changed` keeps the time at which the manifest it names was reported first: a service that goes on to
    * report a manifest of a third id is a transition of its own. A `Changed` binding whose service then cannot be asked
    * stays `Changed`: it holds until the service reports the bound manifest, and what was learned last is that it
    * serves another. */
  private def learned(bound: EmbeddingManifest, prior: IdentityState, answer: Either[Unanswered, EmbeddingManifest], now: Instant): (IdentityState, Option[ManifestEvent]) = (prior, answer) match {
    case (IdentityState.Verified(_), Right(reported)) if reported.id == bound.id => (IdentityState.Verified(now), None)
    case (_, Right(reported)) if reported.id == bound.id => (IdentityState.Verified(now), Some(ManifestEvent.Restored(bound.id)))
    case (IdentityState.Changed(last, since), Right(reported)) if last.id == reported.id => (IdentityState.Changed(reported, since), None)
    case (_, Right(reported)) => (IdentityState.Changed(reported, now), Some(ManifestEvent.Changed(bound.id, reported)))
    case (IdentityState.Verified(_), Left(error)) => (IdentityState.Unverified(now), Some(ManifestEvent.Unverified(bound.id, error.code)))
    case (held, Left(_)) => (held, None)
  }
}
