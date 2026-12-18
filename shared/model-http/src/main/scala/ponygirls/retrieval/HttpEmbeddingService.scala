package ponygirls.retrieval

import cats.effect.{IO,Ref,Resource}
import cats.effect.std.Queue
import cats.syntax.all.*
import distage.{Activation, ModuleDef}
import distage.StandardAxis.World
import org.http4s.{Headers,Uri}
import org.http4s.client.Client
import org.typelevel.ci.CIString
import ponygirls.runtime.{CatsIOInjector, CheckedIO}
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
    }).flatMap(_ => JsonHttp.client(transport.deadline.max(manifestDeadline))).flatMap { http =>
      val inputs = new ModuleDef {
        make[Watch].fromValue(Watch(manifestUrl, watchInterval, manifestDeadline))
        make[Client[IO]].fromValue(http)
        make[EmbeddingService].from[Reported]
      }
      CatsIOInjector().produceGet[EmbeddingService](reporting(transport, events, clock) ++ inputs, Activation(World -> World.Real)).toCats[IO]
    }

  /** A service of a declared identity: `endpoint` reaches the embedding operation and states its space. What it serves
    * is the manifest of that space without details; only a valid manifest of its id can be bound (else
    * `model-identity`). A binding's clients are [[EmbeddingClient.make]]'s for `endpoint`, and its guard is
    * [[EmbeddingGuard.none]]. `config` for an invalid endpoint, `model-identity` for a space outside a manifest's
    * bounds ([[EmbeddingManifest.validate]]). */
  def declared(endpoint: EmbeddingEndpoint): Resource[IO,EmbeddingService] = {
    val stated=EmbeddingManifest(endpoint.space,None)
    Resource.eval(IO { endpoint.validate(); stated.validate() }).flatMap(_ => JsonHttp.client(endpoint.deadline)).map { http =>
      EmbeddingService.declared(stated)((running,queued,telemetry) => EmbeddingClient.make(http,endpoint,running,queued,telemetry))
    }
  }

  private[retrieval] def reporting(transport: EmbeddingTransport, events: ManifestEvent => IO[Unit], clock: IO[Instant]): ModuleDef = new ModuleDef {
    include(ReportedIdentity.logic[CheckedIO])
    make[EmbeddingTransport].fromValue(transport)
    make[CheckedIO[Nothing, Instant]].fromValue(clock.map(Right(_)))
    make[ManifestEvent => CheckedIO[ModelLog.Lost.type, Unit]].fromValue { event =>
      IO.defer(events(event)).attempt.map(_.left.map(_ => ModelLog.Lost))
    }
    make[ReportedIdentity.Reports[CheckedIO]].tagged(World.Real).from[HttpReports]
    make[ReportedIdentity.Reports[CheckedIO]].tagged(World.Mock).from[MemoryReports]
  }

  private[retrieval] final case class Watch(url: String, interval: FiniteDuration, deadline: FiniteDuration) {
    override def toString: String = "Watch(<redacted>)"
  }
  private trait CheckedReports extends ReportedIdentity.Reports[CheckedIO] {
    protected final def withDetails(manifest: EmbeddingManifest): EmbeddingManifest = {
      RetrievalChecks(manifest.details.nonEmpty,"model-identity","the reported manifest has no details")
      manifest
    }
    final def observe(question: CheckedIO[RetrievalError, EmbeddingManifest]): CheckedIO[ReportedIdentity.Unanswered, EmbeddingManifest] =
      question.rethrow.attempt.map(_.left.map {
        case error: RetrievalError => ReportedIdentity.Unanswered(error.code)
        case _ => ReportedIdentity.Unanswered("internal")
      })
  }
  /** A mutable publication supplied only in the mock world. No report means the service is unreachable. */
  private final class MemoryReports(publication: Ref[IO, Option[EmbeddingManifest]]) extends CheckedReports {
    type Key = Unit
    def credential: CheckedIO[Nothing, Unit] = IO.pure(Right(()))
    def get(key: Unit): CheckedIO[RetrievalError, EmbeddingManifest] = publication.get.flatMap {
      case None => IO.pure(Left(RetrievalError("model-transport", "model transport failed")))
      case Some(manifest) => EmbeddingIO.checked(IO { manifest.validate(); withDetails(manifest) })
    }
  }
  private final class HttpReports(transport: EmbeddingTransport, watch: Watch, http: Client[IO]) extends CheckedReports {
    type Key = String
    def credential: CheckedIO[RetrievalError, Key] = EmbeddingIO.checked(JsonHttp.credential(transport.credentialFile))
    def get(key: Key): CheckedIO[RetrievalError, EmbeddingManifest] =
      EmbeddingIO.checked(JsonHttp.get(http,watch.url,key,watch.deadline,EmbeddingManifest.MaxBytes) { document =>
        withDetails(EmbeddingManifest.parse(document))
      })
  }

  private final class Reported(transport: EmbeddingTransport, watch: Watch, http: Client[IO], identity: ReportedIdentity[CheckedIO]) extends EmbeddingService {
    def source: ManifestSource = ManifestSource.Reported
    def current: IO[EmbeddingManifest] = identity.current.rethrow
    /** `model-identity` for a manifest outside its bounds ([[EmbeddingManifest.validate]]): nothing is bound and
      * nothing is watched. The endpoint its clients are made for, the manifest's space and the transport together,
      * is checked as well ([[EmbeddingEndpoint.validate]], `config`), so a binding can make its clients. A manifest
      * without details can be bound: the saved one of an identity that was declared before. */
    def bind(manifest: EmbeddingManifest,verified: Boolean): Resource[IO,BoundEmbedding] = for {
      binding <- Resource.eval(for {
        initial <- identity.initial(manifest, verified).rethrow
        state <- Ref.of[IO,IdentityState](initial)
        woken <- Queue.dropping[IO,Unit](PendingQuestions)
      } yield new Binding(manifest,state,woken))
      _ <- identity.watch(binding).rethrow.background
    } yield binding

    /** `held` is written by the watch alone; `woken` holds the requests to ask before the interval has passed. */
    private final class Binding(val manifest: EmbeddingManifest,held: Ref[IO,IdentityState],woken: Queue[IO,Unit])
      extends BoundEmbedding with ReportedIdentity.Binding[CheckedIO] {
      def source: ManifestSource = ManifestSource.Reported
      def state: IO[IdentityState] = held.get
      def read: CheckedIO[Nothing, IdentityState] = state.map(Right(_))
      def modify(change: IdentityState => (IdentityState, Option[ManifestEvent])): CheckedIO[Nothing, Option[ManifestEvent]] =
        held.modify(change).map(Right(_))
      def wake: CheckedIO[Nothing, Unit] = woken.tryOffer(()).as(Right(()))
      def await: CheckedIO[Nothing, Unit] = IO.race(IO.sleep(watch.interval), woken.take).as(Right(()))
      /** One guard for the binding's clients and for a caller that makes its request itself: the same hold, the same
        * stamp check, the same wake of the watch. */
      val guard: EmbeddingGuard = new EmbeddingGuard {
        def before: IO[Unit] = identity.before(Binding.this).rethrow
        def answer(headers: Headers): IO[Unit] =
          identity.answer(Binding.this, headers.headers.filter(_.name==SpaceHeader).map(_.value)).rethrow
      }
      def client(maxConcurrent: Int,maxQueued: Int,telemetry: EmbeddingTelemetry): IO[EmbeddingClient] =
        EmbeddingClient.guarded(http,transport.endpoint(manifest.space),maxConcurrent,maxQueued,telemetry,guard)
    }
  }
}
