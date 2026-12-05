package ponygirls.retrieval

import cats.effect.{IO,Ref,Resource}
import cats.effect.std.Queue
import cats.syntax.all.*
import org.http4s.{Headers,Uri}
import org.http4s.client.Client
import org.typelevel.ci.CIString
import java.time.Instant
import scala.concurrent.duration.*

/** The two kinds of [[EmbeddingService]] over HTTP: [[reported]] for a service that publishes its manifest and stamps
  * its answers, [[declared]] for an endpoint whose identity the configuration states. Each owns one HTTP transport for
  * the life of its resource. */
object HttpEmbeddingService {
  /** The production interval at which a binding of a reported identity asks its service what it serves. */
  val WatchInterval: FiniteDuration = 30.seconds
  /** The production deadline of one request for the manifest. */
  val ManifestDeadline: FiniteDuration = 10.seconds
  /** The port of a URL that names none, by scheme. */
  private val DefaultPorts = Map("http"->80,"https"->443)
  private val SpaceHeader = CIString(EmbeddingService.SpaceHeader)
  /** The requests to ask before the interval has passed that a watch keeps: answers refused while one is pending ask
    * for no more than it does. */
  private val PendingQuestions = 1

  /** Scheme, host and port of a URL that [[JsonHttp.operationUri]] accepted; a URL without a port has its scheme's. */
  private def origin(uri: Uri): (String,Option[Uri.Host],Int) = {
    val scheme=uri.scheme.fold("")(_.value)
    (scheme,uri.host,uri.port.getOrElse(DefaultPorts(scheme)))
  }
  private def code(error: Throwable): String = error match {
    case e: RetrievalError => e.code
    case _ => "internal"
  }
  /** What a binding of `bound` in state `prior` knows once its service was asked at `now`, and what its log is told:
    * an event for a transition, none while the answer says what the state holds already.
    *
    * `Verified` is the answer's time at every answer of the bound manifest. `Unverified` keeps the time of the first
    * failure. `Changed` keeps the time at which the manifest it names was reported first: a service that goes on to
    * report a manifest of a third id is a transition of its own. A `Changed` binding whose service then cannot be asked
    * stays `Changed`: it holds until the service reports the bound manifest, and what was learned last is that it
    * serves another. */
  private def learned(bound: EmbeddingManifest,prior: IdentityState,answer: Either[Throwable,EmbeddingManifest],now: Instant): (IdentityState,Option[ManifestEvent]) = (prior,answer) match {
    case (IdentityState.Verified(_),Right(reported)) if reported.id==bound.id => (IdentityState.Verified(now),None)
    case (_,Right(reported)) if reported.id==bound.id => (IdentityState.Verified(now),Some(ManifestEvent.Restored(bound.id)))
    case (IdentityState.Changed(last,since),Right(reported)) if last.id==reported.id => (IdentityState.Changed(reported,since),None)
    case (_,Right(reported)) => (IdentityState.Changed(reported,now),Some(ManifestEvent.Changed(bound.id,reported)))
    case (IdentityState.Verified(_),Left(error)) => (IdentityState.Unverified(now),Some(ManifestEvent.Unverified(bound.id,code(error))))
    case (held,Left(_)) => (held,None)
  }

  /** What [[reported]] refuses of a configuration, without acquiring anything, for a service's check of its
    * configuration where it reads it: `config` when `transport` is outside its own bounds
    * ([[EmbeddingTransport.validate]]), or the manifest URL is no full HTTP URL or differs from the operation's in
    * origin (scheme, host and port). */
  def check(transport: EmbeddingTransport,manifestUrl: String): Unit = {
    transport.validate()
    RetrievalChecks(origin(JsonHttp.operationUri(manifestUrl))==origin(JsonHttp.operationUri(transport.operationUrl)),"config","the manifest URL is not of the embedding operation's origin")
  }
  /** A service of a reported identity.
    *
    * `transport` reaches the embedding operation. `manifestUrl` is where the service publishes its manifest: it has
    * the scheme, host and port of the operation URL, because the credential of the operation is sent to it. A request
    * for the manifest is bounded by `manifestDeadline` and by [[EmbeddingManifest.MaxBytes]]; only a status of 200 to
    * 299 is an answer, and a redirect is not followed. A binding asks every `watchInterval` after its last question
    * was answered ([[WatchInterval]] and [[ManifestDeadline]] in production). `clock` gives the times of a binding's
    * states. The operation and the manifest share the HTTP transport, whose own timeout is the longer of their two
    * deadlines; each request is bounded by its own.
    *
    * `events` is told every transition of a binding once: `Unverified` when a verified binding's service cannot be
    * asked (an answer that is no valid manifest is such a failure, `model-identity`), `Changed` when the service reports
    * a manifest of another id than the bound one, and again when it goes on to report one of a third id, `Restored`
    * when it reports the bound manifest after either. It is told nothing of the state a binding starts in, and nothing
    * while a question confirms the state. A sink that fails loses that event: the state is kept, and the watch goes on.
    * The state changes before its event is told, and a binding released in between has told nothing of that transition.
    *
    * `config` when `transport` is outside its own bounds ([[EmbeddingTransport.validate]]), the manifest URL is no
    * full HTTP URL or differs from the operation's in origin, or the interval or the deadline is not positive: a
    * service refuses its configuration before anything is bound. */
  def reported(transport: EmbeddingTransport,manifestUrl: String,watchInterval: FiniteDuration,manifestDeadline: FiniteDuration,events: ManifestEvent => IO[Unit],clock: IO[Instant]): Resource[IO,EmbeddingService] =
    Resource.eval(IO {
      RetrievalChecks(watchInterval>Duration.Zero && manifestDeadline>Duration.Zero,"config","invalid manifest watch interval/deadline")
      check(transport,manifestUrl)
    }).flatMap(_ => JsonHttp.client(transport.deadline.max(manifestDeadline))).map(http => new Reported(transport,manifestUrl,watchInterval,manifestDeadline,events,clock,http))

  /** A service of a declared identity: `endpoint` reaches the embedding operation and states its space. What it serves
    * is the manifest of that space without details; only a valid manifest of its id can be bound (else
    * `model-identity`). A binding's clients are [[EmbeddingClient.make]]'s for `endpoint`, and its guard is
    * [[EmbeddingGuard.none]]. `config` for an invalid endpoint, `model-identity` for a space outside a manifest's
    * bounds ([[EmbeddingManifest.validate]]). */
  def declared(endpoint: EmbeddingEndpoint): Resource[IO,EmbeddingService] = {
    val stated=EmbeddingManifest(endpoint.space,None)
    Resource.eval(IO { endpoint.validate(); stated.validate() }).flatMap(_ => JsonHttp.client(endpoint.deadline)).map { http => new EmbeddingService {
      def source: ManifestSource = ManifestSource.Declared
      def current: IO[EmbeddingManifest] = IO.pure(stated)
      def bind(manifest: EmbeddingManifest,verified: Boolean): Resource[IO,BoundEmbedding] = Resource.eval(IO {
        manifest.validate()
        RetrievalChecks(manifest.id==stated.id,"model-identity","the manifest is not the one the configuration declares")
        val bound=manifest
        new BoundEmbedding {
          def manifest: EmbeddingManifest = bound
          def source: ManifestSource = ManifestSource.Declared
          def state: IO[IdentityState] = IO.pure(IdentityState.Declared)
          def guard: EmbeddingGuard = EmbeddingGuard.none
          def client(maxConcurrent: Int,maxQueued: Int,telemetry: EmbeddingTelemetry): IO[EmbeddingClient] = EmbeddingClient.make(http,endpoint,maxConcurrent,maxQueued,telemetry)
        }
      })
    } }
  }

  private final class Reported(transport: EmbeddingTransport,manifestUrl: String,watchInterval: FiniteDuration,manifestDeadline: FiniteDuration,events: ManifestEvent => IO[Unit],clock: IO[Instant],http: Client[IO]) extends EmbeddingService {
    def source: ManifestSource = ManifestSource.Reported
    /** An answer that is no JSON is no valid manifest: the transport's `model-json` is `model-identity` here. */
    def current: IO[EmbeddingManifest] = JsonHttp.credential(transport.credentialFile).flatMap { key =>
      JsonHttp.get(http,manifestUrl,key,manifestDeadline,EmbeddingManifest.MaxBytes) { document =>
        val manifest=EmbeddingManifest.parse(document)
        RetrievalChecks(manifest.details.nonEmpty,"model-identity","the reported manifest has no details")
        manifest
      }
    }.adaptError { case RetrievalError("model-json",_,_) => RetrievalError("model-identity","the manifest is no JSON") }
    /** `model-identity` for a manifest outside its bounds ([[EmbeddingManifest.validate]]): nothing is bound and
      * nothing is watched. The endpoint its clients are made for, the manifest's space and the transport together,
      * is checked as well ([[EmbeddingEndpoint.validate]], `config`), so a binding can make its clients. A manifest
      * without details can be bound: the saved one of an identity that was declared before. */
    def bind(manifest: EmbeddingManifest,verified: Boolean): Resource[IO,BoundEmbedding] = for {
      binding <- Resource.eval(for {
        _ <- IO { manifest.validate(); transport.endpoint(manifest.space).validate() }
        now <- clock
        state <- Ref.of[IO,IdentityState](if(verified) IdentityState.Verified(now) else IdentityState.Unverified(now))
        woken <- Queue.dropping[IO,Unit](PendingQuestions)
      } yield new Binding(manifest,state,woken))
      _ <- binding.watch.background
    } yield binding

    /** `held` is written by the watch alone; `woken` holds the requests to ask before the interval has passed. */
    private final class Binding(val manifest: EmbeddingManifest,held: Ref[IO,IdentityState],woken: Queue[IO,Unit]) extends BoundEmbedding {
      def source: ManifestSource = ManifestSource.Reported
      def state: IO[IdentityState] = held.get
      /** One guard for the binding's clients and for a caller that makes its request itself: the same hold, the same
        * stamp check, the same wake of the watch. */
      val guard: EmbeddingGuard = new EmbeddingGuard {
        def before: IO[Unit] = held.get.flatMap {
          case _: IdentityState.Changed => IO.raiseError(RetrievalError("model-identity","the embedding service reports another manifest than the bound one: embedding is held"))
          case _ => IO.unit
        }
        /** Exactly one stamp, and it is the bound manifest's id; nothing of a refused answer is told. */
        def answer(headers: Headers): IO[Unit] =
          if(headers.headers.filter(_.name==SpaceHeader).map(_.value)==List(manifest.id)) IO.unit
          else woken.tryOffer(()) *> IO.raiseError(RetrievalError("model-identity","the embedding answer does not carry the stamp of the bound manifest"))
      }
      def client(maxConcurrent: Int,maxQueued: Int,telemetry: EmbeddingTelemetry): IO[EmbeddingClient] =
        EmbeddingClient.guarded(http,transport.endpoint(manifest.space),maxConcurrent,maxQueued,telemetry,guard)
      private def ask: IO[Unit] = current.attempt.flatMap(answer => clock.flatMap(now => held.modify(prior => learned(manifest,prior,answer,now))))
        .flatMap(_.traverse_(event => IO.defer(events(event)).handleError(_ => ())))
      /** Asks when the interval has passed since the last answer, and at once when an answer was refused for its stamp. */
      def watch: IO[Nothing] = (IO.race(IO.sleep(watchInterval),woken.take) *> ask).foreverM
    }
  }
}
