package blabber

import blabber.application.StoreFailures
import blabber.domain.ConfigFault
import blabber.retrieval.{EmbeddingClients, MessageIndexer, MessageProjection, ProjectionPolicy, SearchIndex}
import blabber.storage.{BlabberStorage, ChatStore, StoreOpening}
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import ponygirls.retrieval.{AdoptedManifest, Adoption, BoundEmbedding, EmbeddingClient, EmbeddingManifest, EmbeddingService, EmbeddingTelemetry, HttpEmbeddingService,
  IndexingWorker, ManifestEvent, RetrievalError, RetrievalStore}
import scala.concurrent.duration.FiniteDuration

/** How a serving process asks an embedding service that reports its identity: `watchInterval`, after which the
  * server's binding asks again what the service serves, and `deadline`, the bound of one request for the manifest. */
final case class ManifestTiming(watchInterval: FiniteDuration, deadline: FiniteDuration)
object ManifestTiming {
  val Production: ManifestTiming = ManifestTiming(HttpEmbeddingService.WatchInterval, HttpEmbeddingService.ManifestDeadline)
}

/** The embedding of an open index. `binding`: the server's one binding of its embedding service to the manifest its
  * index is built with, for the life of the server; its manifest, its source and its state are what a status view
  * reads. `adoption`: what the start made of the manifest saved last and of the service's answer. `clients`: the
  * binding's two clients. `index`: the storage's index for the worker. `measured`: the same embedding as the Models
  * view takes it, where the start's storage keeps the models' readings; none where it keeps none, and then the
  * clients are told nothing of their calls. */
final class IndexEmbedding(val binding: BoundEmbedding, val adoption: Adoption, val clients: EmbeddingClients, val index: RetrievalStore,
  val measured: Option[MeasuredEmbedding]) {
  /** Whether the start adopted a manifest in place of another one: what the index holds under the earlier embedding
    * space is then embedded again. */
  def replaced: Boolean = adoption match {
    case Adoption.Adopted(_, Some(_)) => true
    case _ => false
  }
}

/** What a start opened: `storage`, laid out, whose index has the profile of the manifest the start goes on with (no
  * profile without an endpoint), and `embedding`, what embeds for it (none without an endpoint: nothing is embedded
  * and search is by words). */
final class Indexed(val storage: BlabberStorage, val embedding: Option[IndexEmbedding], retrieval: RetrievalConfig, notice: String => IO[Unit]) {
  /** The client of the queries; none without an endpoint. */
  def queries: Option[EmbeddingClient] = embedding.map(_.clients.queries)
  /** The library's worker on the storage's index, sending through the documents' client, whose admission is not the
    * queries'; `clock` is its retry clock, and its events are lines of the service's log. None without an endpoint. */
  def worker(clock: IO[Instant]): Option[IndexingWorker] = embedding.map { bound =>
    SearchIndex.worker(bound.index, bound.clients.documents, retrieval.batchSize, retrieval.leaseSeconds, retrieval.pollInterval, clock, event => notice(event.line))
  }
  /** The projection at start ([[IndexStart.reproject]]): every retained message under the current policy and
    * profile, which is what queues the work when the profile changed, and nothing else does. After an adoption that
    * replaced another manifest it is followed by the service's own line ([[IndexStart.embeddedAgain]]). */
  def project(reproject: IO[Long]): IO[Unit] =
    reproject.flatMap(sources => IO.whenA(embedding.exists(_.replaced))(notice(IndexStart.embeddedAgain(sources))))
}

/** The part of a start that opens the search index: the layout of the store, the identity of what the embedding
  * endpoint serves, and the index under the profile of that identity.
  *
  * First the store is laid out without a profile ([[layout]]): a store of a layout this binary does not know is
  * refused before anything else is written. The laid-out store is then opened ([[LaidOut.opened]]). Without an
  * endpoint (`retrieval.embedding` null) the storage that was laid out is the server's: its index has no profile, and
  * nothing is asked, adopted or embedded. With an endpoint, of either kind ([[EmbeddingConfig]]), in this order:
  *
  *  1. The adoption made last is read from the store's record of manifests (`opening.saved`, one unit of work).
  *  1. The embedding service is asked what it serves (`EmbeddingService.current`), with no unit of work of the store
  *     open; the service's own deadline bounds the wait, and a declared identity answers without a call.
  *  1. `Adoption.decide` of the two: the manifest is kept, adopted, or, where the service could not be asked and a
  *     manifest is saved, goes on unverified. Every failure of the question is given to the decision as its code, an
  *     answer that is no valid manifest included; only a configuration that cannot be used (`config`: an unreadable
  *     credential) fails the start itself. With nothing saved and no answer the start fails
  *     `model-identity-unknown`: the server does not come up, and it does not come up without semantic search instead.
  *  1. For a reported identity the manifest the start goes on with is held against the settings as a declared one is
  *     where the configuration is read ([[Config.fits]]): the same rule and the same failure.
  *  1. The storage whose index has the profile of the manifest's space and the projection's policy is built and laid
  *     out, and the decision is made durable in the unit of work in which that storage initialises its index under
  *     the profile (`opening.profiled` with `Adoption.record`, the service's source and the time of `clock`): an
  *     adoption is written there, a kept and an unverified manifest write nothing. A start that is refused or fails
  *     in that unit leaves the record as it was. Where the record no longer holds the adoption the decision was made
  *     on (another start adopted while the service was asked) the start fails `conflict` and writes nothing; made
  *     again, it decides on what it finds. The adoption the record then holds as its last is read in the same unit:
  *     the one this start made, or the one it found and kept. Then the decision is one line of the log
  *     (`ManifestEvent`).
  *  1. Where the storage keeps the models' readings (`BlabberStorage.models`), the start draws the recorder of its
  *     embedding calls and its writer id ([[ModelsRecording]]).
  *  1. The service is bound to the manifest for the life of the resource, verified unless the start goes on
  *     unverified, and the two clients are the binding's, both told the marks of their calls by that one recorder,
  *     or by none. The binding's transitions are lines of the log.
  *
  * The projection at start follows once the services stand ([[Indexed.project]]).
  *
  * `opening`: the selected store as a start opens its index: its storages, laid out, and its record of adopted
  * manifests. `timing`: how a reported service is asked ([[ManifestTiming.Production]] in a serving process).
  * `clock`: the service's clock. `notice`: a line of the service's log. `staged`: names the step of the start a
  * failure arose in (`Main`'s stages): [[IndexStart.MigrateStage]] for a layout, [[IndexStart.ManifestStage]] for
  * the identity, to which the refusal of a record that changed belongs although the layout's unit raises it. */
final class IndexStart(opening: StoreOpening, retrieval: RetrievalConfig, timing: ManifestTiming, clock: IO[Instant], notice: String => IO[Unit],
  staged: String => PartialFunction[Throwable, Throwable]) {
  import IndexStart.*

  private val identity: PartialFunction[Throwable, Throwable] = staged(ManifestStage)

  /** The layout of the store without an index profile: the chat data, the accounts and the index's own tables, or
    * their verification; a layout this binary does not know is refused. The whole of the command `migrate`, and the
    * first step of a serving start. It needs no identity: no embedding service is asked and nothing is adopted. */
  def layout: IO[LaidOut] = opening.unprofiled.adaptError(staged(MigrateStage)).map(new LaidOut(_))

  /** The store after [[layout]]; `unprofiled`: the storage without a profile that was laid out. */
  final class LaidOut private[IndexStart] (unprofiled: BlabberStorage) {
    /** The open index of a serving process, as [[IndexStart]] says. */
    def opened: Resource[IO, Indexed] = retrieval.embedding match {
      case None => Resource.pure(new Indexed(unprofiled, None, retrieval, notice))
      case Some(configured) => open(configured, IndexStart.service(configured, timing, event => notice(event.line), clock))
    }

    /** A host may supply the declared provider in process. Never substitute it for a reported identity. */
    private[blabber] def openedDeclared(provider: Resource[IO, EmbeddingService]): Resource[IO, Indexed] = retrieval.embedding match {
      case Some(configured: EmbeddingConfig.Declared) => open(configured, provider)
      case _ => Resource.eval(IO.raiseError(ConfigFault("retrieval.embedding: a declared identity is required")))
    }

    private def open(configured: EmbeddingConfig, provider: Resource[IO, EmbeddingService]): Resource[IO, Indexed] =
      for {
        service <- provider.adaptError(unusable).adaptError(identity)
        (saved, adoption) <- Resource.eval(decided(configured, service).adaptError(identity))
        (built, adopted) <- Resource.eval(profiled(saved, adoption, service))
        index <- Resource.eval(IO.fromOption(built.index)(new IllegalStateException("start invariant: a storage with an embedding profile has no index for the worker")))
        recording <- Resource.eval(built.models.traverse(_ => ModelsRecording.draw))
        binding <- service.bind(adoption.manifest, adoption.verified).adaptError(unusable).adaptError(identity)
        clients <- Resource.eval(SearchIndex.clients(binding, retrieval.maxConcurrent, retrieval.maxQueued, recording.fold(EmbeddingTelemetry.noop)(_.recorder.embedding))
          .adaptError(unusable).adaptError(identity))
      } yield new Indexed(built, Some(new IndexEmbedding(binding, adoption, clients, index, recording.map(new MeasuredEmbedding(binding, adopted, _)))), retrieval, notice)
  }

  /** Steps 1 to 4: the adoption the record holds, and what the start makes of it and of the service's answer. */
  private def decided(configured: EmbeddingConfig, service: EmbeddingService): IO[(Option[AdoptedManifest], Adoption)] = for {
    saved <- opening.saved
    reported <- service.current.attempt.flatMap[Either[String, EmbeddingManifest]] {
      case Right(manifest) => IO.pure(Right(manifest))
      case Left(RetrievalError(code, _, _)) if code != Unusable => IO.pure(Left(code))
      case Left(error) => IO.raiseError(unusable.applyOrElse(error, (other: Throwable) => other))
    }
    adoption <- IO(Adoption.decide(saved, reported))
    _ <- configured match {
      case EmbeddingConfig.Reported(transport, _) => IO(Config.fits(transport.endpoint(adoption.manifest.space), retrieval.policy, retrieval.batchSize))
      // Asked where the configuration was read: the manifest of a declared identity is the configuration's.
      case _: EmbeddingConfig.Declared => IO.unit
    }
  } yield (saved, adoption)

  /** Step 5: the storage under the decided manifest's profile, laid out, with the decision made durable in the unit
    * that initialises its index, and the adoption of the manifest the record holds as its last when that unit has
    * recorded the decision; then the decision's line. The adoption's time is the record's, cut as the record cuts
    * it, so it is the key the readings of the index are kept under (`AdoptionKey.of`). The refusal of a record that
    * changed is the identity's; every other failure is the layout's. */
  private def profiled(saved: Option[AdoptedManifest], adoption: Adoption, service: EmbeddingService): IO[(BlabberStorage, AdoptedManifest)] = clock.flatMap { at =>
    val recorded = new AtomicReference(Option.empty[AdoptedManifest])
    opening.profiled(adoption.manifest.space, ledger => {
      Adoption.record(ledger, saved, adoption, service.source, at)
      recorded.set(ledger.current)
    }).flatMap(built => IO.fromOption(recorded.get)(new IllegalStateException("start invariant: the record of manifests holds no adoption after the unit that recorded the start's decision"))
      .map(built -> _))
  }.adaptError { case changed @ RetrievalError(RecordChanged, _, _) => identity.applyOrElse(changed, (other: Throwable) => other) }
    .adaptError(staged(MigrateStage)) <* notice(event(adoption).line)
}

object IndexStart {
  /** The stages of a start that this part names: a layout of the store, and the identity of the embedding service
    * (the record's read, the question, the decision, the refusal of a record that changed since, the binding). */
  val MigrateStage = "migrate"
  val ManifestStage = "manifest"
  /** The shared layer's code of a configuration that cannot be used; and its codes of the two refusals of a start by
    * the identity: no manifest is saved and none was reported, and the record of manifests changed while the
    * service was asked (the start is made again). */
  private val Unusable = "config"
  val IdentityUnknown = "model-identity-unknown"
  val RecordChanged = "conflict"
  val Refusals: Set[String] = Set(IdentityUnknown, RecordChanged)
  /** A configuration of the embedding endpoint that cannot be used, named as a fault of the configuration with the
    * shared layer's fixed text, which holds no value. */
  private val unusable: PartialFunction[Throwable, Throwable] = { case RetrievalError(Unusable, detail, _) => ConfigFault("retrieval.embedding: " + detail) }

  /** The embedding service of a configuration, of the kind the configuration names; neither stands in for the other.
    * A reported one tells `events` the transitions of its binding and reads the times of its states from `clock`. */
  def service(configured: EmbeddingConfig, timing: ManifestTiming, events: ManifestEvent => IO[Unit], clock: IO[Instant]): Resource[IO, EmbeddingService] = configured match {
    case EmbeddingConfig.Declared(endpoint) => HttpEmbeddingService.declared(endpoint)
    case EmbeddingConfig.Reported(transport, manifestUrl) => HttpEmbeddingService.reported(transport, manifestUrl, timing.watchInterval, timing.deadline, events, clock)
  }
  /** What the log is told of a start's decision. */
  private def event(adoption: Adoption): ManifestEvent = adoption match {
    case Adoption.Kept(manifest) => ManifestEvent.Kept(manifest.id)
    case Adoption.Adopted(manifest, replaced) => ManifestEvent.Adopted(replaced.map(_.id), manifest)
    case Adoption.Unverified(manifest, code) => ManifestEvent.Unverified(manifest.id, code)
  }
  /** How many messages one unit of work of the projection at start projects again. A constant of the service: a store
    * that bounds how long a unit lasts has to hold a batch of this size within its bound. */
  val ProjectionBatch = 256

  /** F10: the smallest body that could need more chunks than the library accepts, by [[MessageProjection.maxChunks]]. */
  private object ProjectionLimit {
    def smallestRefusable(maxChunkBytes: Int): Int = {
      // maxChunks(b) = 2 * (b / (maxChunkBytes + 1)) + 1 exceeds the bound from this many bytes on.
      val groups = (MessageProjection.MaxSourceChunks - 1) / 2 + 1
      math.min(Int.MaxValue.toLong, groups.toLong * (maxChunkBytes + 1)).toInt
    }
  }

  /** Projects every retained message again, room by room under each room's exclusion, in units of work of at most
    * [[ProjectionBatch]] messages: at start, so that a changed policy, a changed profile or a changed answer reaches
    * every message. First it refuses, as a configuration fault naming the
    * limit and the size found, a retained message the library could not accept under the configured chunk size (F10).
    * A batch gives the store its projections in one call ([[blabber.storage.ChatTransaction.indexSources]]), or in
    * one call for each part of a batch that is beyond a bound the indexer was built with: of the bytes of its bodies
    * (a server's: [[MessageIndexer.PartBodyBytes]]) or of the chunks of its projections (a server's:
    * [[MessageIndexer.PartChunks]]), as [[MessageIndexer.reproject]] says.
    * No client makes a unit of it again, and each is the same when it is made twice (a batch stores the projections
    * its messages have under the policy of this start): one that the store refused for another writer is made again
    * at once ([[StoreFailures.repeated]]). A store that goes on refusing, and any other failure of the store, ends
    * the start with that failure. Answers how many sources it gave the index, one for each retained Chat message:
    * under a profile that none of them was projected for before, each of them is queued to be embedded. */
  def reproject(background: ChatStore, indexer: MessageIndexer, policy: ProjectionPolicy): IO[Long] = StoreFailures.repeated(background.read { transaction =>
    transaction.chatMessagesOf(ProjectionLimit.smallestRefusable(policy.maxChunkBytes)).iterator.map(m => MessageProjection.chunkCount(m.body, policy.maxChunkBytes))
      .find(_ > MessageProjection.MaxSourceChunks).foreach { chunks =>
        throw ConfigFault(s"retrieval.maxChunkBytes: a retained message needs $chunks chunks, at most ${MessageProjection.MaxSourceChunks}")
      }
  }) *> StoreFailures.repeated(background.read(_.roomIds)).flatMap(_.foldLeftM(0L) { (before, id) =>
    def batch(after: Int, projected: Long): IO[Long] = StoreFailures.repeated(background.transaction { transaction =>
      transaction.lockRoom(id).flatMap { room =>
        val messages = transaction.chatMessages(room.id, None, after, ProjectionBatch)
        val sources = indexer.reproject(transaction, room, messages)
        messages.lastOption.map(last => (last.seq, sources))
      }
    }).flatMap(_.fold(IO.pure(projected))((last, sources) => batch(last, projected + sources)))
    batch(0, before)
  })

  /** The service's own line after an adoption that replaced another manifest, once the projection at start has
    * queued the work: `sources` is how many sources the projection gave the index, one for each retained Chat
    * message, each of which is embedded again under the adopted manifest. */
  def embeddedAgain(sources: Long): String =
    s"embedding manifest replaced: what the index holds under the earlier embedding space is embedded again sources=$sources"
}
