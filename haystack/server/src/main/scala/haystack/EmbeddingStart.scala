package haystack

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import distage.{ModuleDef,TagKK}
import haystack.application.{AdoptionFailure,ManifestAdoption,ManifestDecision,ManifestNotices,ReportedManifest,SavedManifest}
import haystack.domain.Fault
import ponygirls.retrieval.{AdoptedManifest,Adoption,BoundEmbedding,EmbeddingClient,EmbeddingEndpoint,EmbeddingManifest,EmbeddingService,EmbeddingTelemetry,HttpEmbeddingService,ManifestLedger,RetrievalError,RetrievalProfile}
import ponygirls.runtime.{CatsIOInjector,CheckedIO}
import ponygirls.storage.StorageFailure
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.duration.FiniteDuration

/** The embedding of a serving process: its embedding service bound to the manifest the index is built with, for the
  * life of the server, and the one client of that binding, which the indexing worker and the queries share under the
  * admission bounds of the configuration (`retrieval.maxConcurrent`, `retrieval.maxQueued`). `binding` is what a
  * status view reads: the manifest, its source and the state of the binding. No embedding call of a server passes
  * another client: what the client's telemetry is told is every call. */
final class ServingEmbedding(val binding:BoundEmbedding,val client:EmbeddingClient)

/** What a start decided of the embedding identity of a server whose configuration has the block
  * `retrieval.embedding`, before its index is opened ([[EmbeddingStart.apply]]): `adoption` is the decision, made on
  * the adoption the store had saved, and the index is opened under `profile`. Nothing is written or said yet. */
final class EmbeddingStart private(service:EmbeddingService,decision:ManifestDecision,retrieval:RetrievalConfig,start:ManifestAdoption[CheckedIO]) {
  val adoption:Adoption=decision.adoption
  def manifest:EmbeddingManifest=adoption.manifest
  /** The profile of the index: the space of the manifest under the corpus policy. */
  val profile:RetrievalProfile=RetrievalProfile(manifest.space,retrieval.policy.id)
  /** What [[record]] read of the ledger in the unit that ran it last; none before. */
  private val recorded=new AtomicReference(Option.empty[AdoptedManifest])
  /** The decision made durable (`Adoption.record`): what the storage that serves is given for the unit of work in
    * which it opens its index under `profile` (`IndexManifests.openIndex`). It fails `conflict` when the ledger no
    * longer holds the adoption the decision was made on: another start adopted while the service was asked, this one
    * writes nothing and fails, and the next start decides on what it finds. An adoption is written with the service's
    * source and the time the start read its clock at; a kept and an unverified manifest write nothing. The adoption
    * the ledger then holds as its last is read in the same unit, for [[adopted]]. */
  val record:ManifestLedger=>Unit=ledger=>{
    Adoption.record(ledger,decision.saved,adoption,service.source,decision.at)
    recorded.set(ledger.current)
  }
  /** The adoption of `manifest` the server runs under, as the ledger gave it in the unit that recorded the decision:
    * the one this start made, or the one it found and kept (verified or not). Its time is the ledger's, cut as the
    * ledger cuts it, so it is the key the readings of the index are kept under (`AdoptionKey.of`). Asked once that
    * unit has ended; before, there is none to tell, and the question is a fault of the caller. */
  def adopted:AdoptedManifest=recorded.get.getOrElse(throw new IllegalStateException("haystack invariant: the start's adoption is asked before the unit that records it"))
  /** Tells the decision, once the unit that recorded it has ended: the line of its event, and after an adoption that
    * replaced another manifest [[EmbeddingStart.EmbeddedAgain]]. */
  def opened:IO[Unit]=start.opened(adoption).rethrow
  /** The service bound to the manifest, verified unless the service could not be asked, and the client of the
    * binding. After the index was opened under `profile` and the projection at start has run. What the binding then
    * does while the server runs is `BoundEmbedding`'s: a reported identity is watched, an answer of another manifest
    * is refused, and the binding holds while the service reports another manifest; the server builds nothing on top
    * of it. `telemetry` is told the marks of every call of the client, a call the binding holds among them
    * (`EmbeddingTelemetry`); a server that measures nothing gives `EmbeddingTelemetry.noop`. */
  def bound(telemetry:EmbeddingTelemetry):Resource[IO,ServingEmbedding]=service.bind(manifest,adoption.verified)
    .evalMap(binding=>binding.client(retrieval.maxConcurrent,retrieval.maxQueued,telemetry).map(new ServingEmbedding(binding,_)))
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
  val EmbeddedAgain=ManifestAdoption.EmbeddedAgain

  def logic[F[+_,+_]:TagKK]:ModuleDef=new ModuleDef {
    make[ManifestAdoption[F]].from[ManifestAdoption.Impl[F]]
  }
  /** This graph precedes the HTTP graph: the latter cannot open its index until the start has decided the profile. */
  private def module(saved:IO[Option[AdoptedManifest]],service:EmbeddingService,clock:IO[Instant],say:String=>IO[Unit]):ModuleDef=new ModuleDef {
    include(logic[CheckedIO])
    make[CheckedIO[Nothing,Instant]].fromValue(clock.map(Right(_)))
    private val last:SavedManifest[CheckedIO]=()=>saved.map[Either[AdoptionFailure,Option[AdoptedManifest]]](Right(_)).recover {
      case refused:RetrievalError=>Left(refused)
      case failed:StorageFailure=>Left(failed)
      case fault:Fault=>Left(fault)
    }
    private val reported:ReportedManifest[CheckedIO]=()=>IO.defer(service.current).map[Either[RetrievalError,EmbeddingManifest]](Right(_)).recover {
      case refused:RetrievalError=>Left(refused)
    }
    make[SavedManifest[CheckedIO]].fromValue(last)
    make[ReportedManifest[CheckedIO]].fromValue(reported)
    make[ManifestNotices[CheckedIO]].fromValue(line=>say(line).map(Right(_)))
  }

  /** The embedding service the block describes, of its kind. `say` is told every transition of a binding of a
    * reported identity, by the line of its event; `clock` gives the times of a binding's states. Constructing it asks
    * nothing of the service, and refuses a block the service cannot be made of with the shared code's own codes, as
    * `Config.load` refused it before. */
  private def service(block:EmbeddingConfig,timing:Timing,clock:IO[Instant],say:String=>IO[Unit],
    declared:EmbeddingEndpoint=>Resource[IO,EmbeddingService]):Resource[IO,EmbeddingService]=block match {
    case EmbeddingConfig.Declared(endpoint)=>declared(endpoint)
    case EmbeddingConfig.Reported(transport,manifestUrl)=>
      HttpEmbeddingService.reported(transport,manifestUrl,timing.watchInterval,timing.manifestDeadline,event=>say(event.line),clock)
  }

  /** The decision of a start of a server with the configuration `retrieval`, after `migrate` and before the index is
    * opened; none without the block `retrieval.embedding` (a lexical-only server, whose index has no profile and whose
    * start asks nothing). With the block, in this order:
    *
    *  1. `saved`, the storage's: the index's own tables are brought up to date and the adoption made last is read, in
    *     one unit of work.
    *  1. The embedding service is asked what it serves, while no unit of work is open; a declared service answers
    *     without a call, and the wait for a reported one is bounded by `timing.manifestDeadline`.
    *  1. `Adoption.decide` of the two: the manifest is kept, adopted, or stays bound unverified. Every failure of the
    *     service's answer is given to the decision as its code, an answer that is no valid manifest included. With
    *     nothing saved and no answer the start fails `model-identity-unknown`: the server does not come up, with or
    *     without semantic search. A configuration that cannot be used (`config`: an unreadable credential) and a
    *     failure that is no refusal of the embedding service's code fail the start as they are.
    *  1. The manifest is checked against the rest of the configuration (`RetrievalConfig.fits`), as a declared space
    *     is where the configuration is read: the same rule and the same fault.
    *
    * What follows is the caller's, with what this answers: the storage of [[EmbeddingStart.profile]] opens its index
    * and records the decision in the same unit of work ([[EmbeddingStart.record]]); then the decision is told
    * ([[EmbeddingStart.opened]]), `say` being where its lines and those of the binding's transitions go; the
    * projection at start runs; the service is bound ([[EmbeddingStart.bound]]). `clock` gives the time of an
    * adoption and of the binding's states.
    *
    * A declared identity goes through the same steps, and its adoption is recorded too. `declared` acquires that
    * service for the lifetime of the server; a reported identity always uses its own HTTP transport and watch. */
  def apply(retrieval:RetrievalConfig,saved:IO[Option[AdoptedManifest]],timing:Timing,clock:IO[Instant],say:String=>IO[Unit],
    declared:EmbeddingEndpoint=>Resource[IO,EmbeddingService]):Resource[IO,Option[EmbeddingStart]]=
    retrieval.embedding.traverse(block=>service(block,timing,clock,say,declared).flatMap { service=>
      CatsIOInjector().produceGet[ManifestAdoption[CheckedIO]](module(saved,service,clock,say)).toCats[IO].evalMap { start=>
        start.decide(retrieval,block).rethrow.map(decision=>new EmbeddingStart(service,decision,retrieval,start))
      }
    })
}
