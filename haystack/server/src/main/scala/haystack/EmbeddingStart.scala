package haystack

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import haystack.storage.IndexManifests
import ponygirls.retrieval.{Adoption,BoundEmbedding,EmbeddingClient,EmbeddingManifest,EmbeddingService,EmbeddingTelemetry,HttpEmbeddingService,ManifestEvent,RetrievalError,RetrievalProfile}
import java.time.Instant
import scala.concurrent.duration.FiniteDuration

/** The embedding of a serving process: its embedding service bound to the manifest the index is built with, for the
  * life of the server, and the one client of that binding, which the indexing worker and the queries share under the
  * admission bounds of the configuration (`retrieval.maxConcurrent`, `retrieval.maxQueued`). `binding` is what a
  * status view reads: the manifest, its source and the state of the binding. */
final class ServingEmbedding(val binding:BoundEmbedding,val client:EmbeddingClient)

/** What a start made of the embedding identity of a server whose configuration has the block `retrieval.embedding`,
  * before its index is opened ([[EmbeddingStart.apply]]): `adoption` is the decision, and the index is opened under
  * `profile`. */
final class EmbeddingStart private(service:EmbeddingService,val adoption:Adoption,retrieval:RetrievalConfig) {
  def manifest:EmbeddingManifest=adoption.manifest
  /** The profile of the index: the space of the manifest under the corpus policy. */
  val profile:RetrievalProfile=RetrievalProfile(manifest.space,retrieval.policy.id)
  /** The service bound to the manifest, verified unless the service could not be asked, and the client of the
    * binding. After the index was opened under `profile` and the projection at start has run. What the binding then
    * does while the server runs is `BoundEmbedding`'s: a reported identity is watched, an answer of another manifest
    * is refused, and the binding holds while the service reports another manifest; the server builds nothing on top
    * of it. */
  def bound:Resource[IO,ServingEmbedding]=service.bind(manifest,adoption.verified)
    .evalMap(binding=>binding.client(retrieval.maxConcurrent,retrieval.maxQueued,EmbeddingTelemetry.noop).map(new ServingEmbedding(binding,_)))
}
object EmbeddingStart {
  /** How a reported identity is asked: the interval of a binding's watch and the deadline of one request for the manifest. */
  final case class Timing(watchInterval:FiniteDuration,manifestDeadline:FiniteDuration)
  object Timing {
    /** A server's: the shared production values. */
    val production:Timing=Timing(HttpEmbeddingService.WatchInterval,HttpEmbeddingService.ManifestDeadline)
  }
  /** The line a start adds to the shared line of an adoption that replaced another manifest: the two manifests are of
    * different embedding spaces, so the projection at start gives every source the index holds a job under the new
    * profile. The start does not learn how many: the projection answers no count. */
  val EmbeddedAgain="embedding manifest replaced: what the index holds under the earlier embedding space is embedded again"
  /** The code of a configuration that cannot be used: the one failure of `EmbeddingService.current` that is not the
    * service's answer but the start's own. */
  private val ConfigCode="config"

  /** The embedding service the block describes, of its kind. `say` is told every transition of a binding of a
    * reported identity, by the line of its event; `clock` gives the times of a binding's states. Constructing it asks
    * nothing of the service, and refuses a block the service cannot be made of with the shared code's own codes, as
    * `Config.load` refused it before. */
  private def service(block:EmbeddingConfig,timing:Timing,clock:IO[Instant],say:String=>IO[Unit]):Resource[IO,EmbeddingService]=block match {
    case EmbeddingConfig.Declared(endpoint)=>HttpEmbeddingService.declared(endpoint)
    case EmbeddingConfig.Reported(transport,manifestUrl)=>
      HttpEmbeddingService.reported(transport,manifestUrl,timing.watchInterval,timing.manifestDeadline,event=>say(event.line),clock)
  }

  /** The start of a server with the configuration `retrieval`, after `migrate` and before the index is opened; none
    * without the block `retrieval.embedding` (a lexical-only server, whose index has no profile and whose start asks
    * nothing). With the block, in this order:
    *
    *  1. `manifests.saved`: the index's own tables are brought up to date and the adoption made last is read, in one
    *     unit of work.
    *  1. The embedding service is asked what it serves, while no unit of work is open; a declared service answers
    *     without a call, and the wait for a reported one is bounded by `timing.manifestDeadline`.
    *  1. `Adoption.decide` of the two: the manifest is kept, adopted, or stays bound unverified. Every failure of the
    *     service's answer is given to the decision as its code, an answer that is no valid manifest included. With
    *     nothing saved and no answer the start fails `model-identity-unknown`: the server does not come up, with or
    *     without semantic search. A configuration that cannot be used (`config`: an unreadable credential) and a
    *     failure that is no refusal of the embedding service's code fail the start as they are.
    *  1. The manifest is checked against the rest of the configuration (`RetrievalConfig.fits`), as a declared space
    *     is where the configuration is read: the same rule and the same fault, before anything is written.
    *  1. An adoption is recorded (`manifests.adopt`, with the service's source and the time of `clock`); a kept or
    *     unverified manifest writes nothing.
    *  1. `say` is told the decision by the line of its event, and after an adoption that replaced another manifest
    *     [[EmbeddedAgain]].
    *
    * A declared identity goes through the same steps, and its adoption is recorded too. The resource holds the
    * service's HTTP transport: it lasts as long as the server. */
  def apply(retrieval:RetrievalConfig,manifests:IndexManifests,timing:Timing,clock:IO[Instant],say:String=>IO[Unit]):Resource[IO,Option[EmbeddingStart]]=
    retrieval.embedding.traverse(block=>service(block,timing,clock,say).evalMap { service=>for {
      saved<-manifests.saved
      answer<-service.current.attempt.flatMap[Either[String,EmbeddingManifest]] {
        case Right(manifest)=>IO.pure(Right(manifest))
        case Left(refused:RetrievalError) if refused.code!=ConfigCode=>IO.pure(Left(refused.code))
        case Left(other)=>IO.raiseError(other)
      }
      adoption<-IO(Adoption.decide(saved,answer))
      _<-IO(retrieval.fits(adoption.manifest.space,block match {
        case EmbeddingConfig.Declared(endpoint)=>endpoint.maxInputBytes
        case EmbeddingConfig.Reported(transport,_)=>transport.maxInputBytes
      }))
      event<-adoption match {
        case Adoption.Kept(manifest)=>IO.pure(ManifestEvent.Kept(manifest.id))
        case Adoption.Adopted(manifest,replaced)=>clock.flatMap(manifests.adopt(manifest,service.source,_)).as(ManifestEvent.Adopted(replaced.map(_.id),manifest))
        case Adoption.Unverified(manifest,code)=>IO.pure(ManifestEvent.Unverified(manifest.id,code))
      }
      _<-say(event.line)
      _<-adoption match {
        case Adoption.Adopted(_,Some(_))=>say(EmbeddedAgain)
        case _=>IO.unit
      }
    } yield new EmbeddingStart(service,adoption,retrieval) })
}
