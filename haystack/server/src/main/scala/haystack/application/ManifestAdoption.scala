package haystack.application

import haystack.{EmbeddingConfig, RetrievalConfig}
import haystack.domain.Fault
import izumi.functional.bio.{Error2, F}
import java.time.Instant
import ponygirls.retrieval.{AdoptedManifest, Adoption, EmbeddingManifest, ManifestEvent, RetrievalError}
import ponygirls.storage.StorageFailure

type AdoptionFailure = Fault | RetrievalError | StorageFailure
final case class ManifestDecision(saved: Option[AdoptedManifest], adoption: Adoption, at: Instant)

trait SavedManifest[F[+_, +_]] {
  def read(): F[AdoptionFailure, Option[AdoptedManifest]]
}
trait ReportedManifest[F[+_, +_]] {
  def current(): F[RetrievalError, EmbeddingManifest]
}
trait ManifestNotices[F[+_, +_]] {
  def tell(line: String): F[Nothing, Unit]
}

/** A start decides outside the store. Its decision is recorded later in the index-opening transaction, and only
  * after that transaction succeeds may it be announced. */
trait ManifestAdoption[F[+_, +_]] {
  def decide(config: RetrievalConfig, block: EmbeddingConfig): F[AdoptionFailure, ManifestDecision]
  def opened(adoption: Adoption): F[Nothing, Unit]
}
object ManifestAdoption {
  val EmbeddedAgain = "embedding manifest replaced: what the index holds under the earlier embedding space is embedded again"

  final class Impl[F[+_, +_]: Error2](ledger: SavedManifest[F], endpoint: ReportedManifest[F], clock: F[Nothing, Instant], notices: ManifestNotices[F])
    extends ManifestAdoption[F] {
    /** A configuration error cannot be repaired by binding a saved manifest. Other endpoint refusals are reported
      * to the shared adoption rule by code only. Neither failures of the ledger nor defects take that path. */
    private def reported: F[RetrievalError, Either[String, EmbeddingManifest]] = endpoint.current().attempt.flatMap {
      case Left(refused) if refused.code == "config" => F.fail(refused)
      case response => F.pure(response.left.map(_.code))
    }

    def decide(config: RetrievalConfig, block: EmbeddingConfig): F[AdoptionFailure, ManifestDecision] = for {
      saved <- ledger.read()
      answer <- reported
      adoption <- F.fromEither[Fault | RetrievalError, Adoption] {
        try {
          val choice = Adoption.decide(saved, answer)
          config.fits(choice.manifest.space, block match {
            case EmbeddingConfig.Declared(endpoint) => endpoint.maxInputBytes
            case EmbeddingConfig.Reported(transport, _) => transport.maxInputBytes
          })
          Right(choice)
        } catch {
          case refused: RetrievalError => Left(refused)
          case fault: Fault => Left(fault)
        }
      }
      at <- clock
    } yield ManifestDecision(saved, adoption, at)

    def opened(adoption: Adoption): F[Nothing, Unit] = {
      val event = adoption match {
        case Adoption.Kept(manifest) => ManifestEvent.Kept(manifest.id)
        case Adoption.Adopted(manifest, replaced) => ManifestEvent.Adopted(replaced.map(_.id), manifest)
        case Adoption.Unverified(manifest, code) => ManifestEvent.Unverified(manifest.id, code)
      }
      notices.tell(event.line) *> (adoption match {
        case Adoption.Adopted(_, Some(_)) => notices.tell(EmbeddedAgain)
        case _ => F.unit
      })
    }
  }
}
