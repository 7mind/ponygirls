package chronicle

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import java.time.Instant
import ponygirls.runtime.{CheckedIO,CheckedIOError}
import ponygirls.retrieval.{AdoptedManifest,AdoptionKey,AnnotationModel,ModelReadingsWriter,ModelRecorder,ModelsBinding,ModelsPlane,ModelsPlaneSettings}
import scala.concurrent.duration.FiniteDuration

/** The time of a serving process's Models view: `clock` names the minutes of the readings and gives the time of an
  * answer; `sleep` is how the loop that writes the readings waits; `probeDeadline` is how long the statement of the
  * index's probe may run, and `readDeadline` a statement of an answer's reads of the ledger and of the archive
  * ([[ModelMeasurements]]). A process is wired with [[ModelsTiming.production]]. */
final case class ModelsTiming(clock: IO[Instant],sleep: FiniteDuration => IO[Unit],probeDeadline: FiniteDuration,readDeadline: FiniteDuration)
object ModelsTiming {
  /** The system's clock, real waits, for the probe's statement the time the loop itself waits for a probe
    * (`ModelReadingsWriter.ProbeDeadline`: a statement that the loop has given up is ended by PostgreSQL no later),
    * and for an answer's own reads the deadline the plane gives its reads of the readings
    * (`ModelsPlane.ReadDeadline`). */
  val production: ModelsTiming = ModelsTiming(IO.realTimeInstant,IO.sleep,ModelReadingsWriter.ProbeDeadline,ModelsPlane.ReadDeadline)
}

/** The dashboard's Models view of a serving process on a storage that keeps the models' readings
  * ([[ModelMeasurements]]): the loop that writes the readings and the plane that answers `/api/models/v1`
  * (docs/drafts/20261205-0030-embedding-models/v1-models-measurements-design.md, sections 3.3, 5 and 6), composed here
  * for `Main` and `Http` and for the suites that hold the composition.
  *
  * `recorder`: the process's one recorder, which its model clients tell ([[ModelMarks]]). `identity`: the embedding
  * identity the process is bound to; its state is read at each answer. `annotation`: the annotation model the
  * configuration declares. `adopted`: the adoption of the ledger that the archive's start of this process is bound
  * under, once that start has succeeded ([[PostgresLifecycle.adopted]]). `say`: the service's log, told the loop's
  * lines: fixed texts, numbers and codes.
  *
  * '''One key.''' The loop writes the index's readings under the key of that adoption and the plane answers the
  * index under it; both ask [[adoption]], so the two cannot differ. Both are for the time after the archive's start:
  * before it has succeeded there is no adoption to ask for, and either fails `internal`. `Main` acquires the loop
  * after the start and before the listener, so no request finds a plane without its key.
  *
  * Whose figures these are: the whole deployment's. Nothing here takes an owner, a session, a text, an address or a
  * credential, and none is in a series, a stored value, a line of the loop or an answer. */
final class ServingModels(measurements: ModelMeasurements,recorder: ModelRecorder,identity: EmbeddingIdentity,annotation: AnnotationModel,adopted: () => Option[AdoptedManifest],timing: ModelsTiming,
  say: String => IO[Unit]) {
  /** The key of the adoption that this process is bound under. */
  private def adoption: AdoptionKey = adopted() match {
    case Some(under) if under.manifest.id==identity.manifest.id => AdoptionKey.of(under)
    case Some(_) => throw DomainError("internal","the adoption of the archive's start is not of the manifest that the process is bound to")
    case None => throw DomainError("internal","the Models view is asked for before the archive's start of this process has succeeded")
  }
  /** The loop that writes the readings, for as long as the resource is held (`ModelReadingsWriter.run`): each minute
    * what the recorder held and the index's state ([[ModelMeasurements.probe]]), under a writer id drawn here (a
    * restart is another writer) and the adoption this process is bound under. Its release cancels the loop and
    * returns when the loop has ended: the loop then writes what waits and the minute in progress, within
    * `ModelReadingsWriter.StopDeadline`, so the store must still be open. */
  val recording: Resource[IO,Unit] = for {
    under <- Resource.eval(IO(adoption))
    writer <- Resource.eval(ModelReadingsWriter.drawWriter)
    loop = new ModelReadingsWriter(recorder,measurements.recording,writer,Some(under),measurements.probe,timing.clock,timing.sleep,say)
    _ <- Resource.make(loop.run.start)(_.cancel)
  } yield ()
  /** Whether the view says that the archive is being embedded again, decided anew each time it is asked: never
    * while the identity is held ([[EmbeddingIdentity.held]]: the embedding service reports another manifest than the
    * bound one, this process embeds nothing, and the view shows the hold), whatever is pending under the process's
    * profile, and the store is not asked then; otherwise what the store answers ([[ModelMeasurements.rebuilding]]).
    * The identity's state is read here a second time, after the plane read it for the same summary: a summary made
    * while the state changes can have the state of the one moment and this answer of the next. */
  private val rebuilding: IO[Boolean] =
    EmbeddingDecisions.rebuilding[CheckedIO](identity.onHold,StoreUnits.checked(measurements.rebuilding))(using new CheckedIOError).rethrow
  /** The plane behind the routes' own admission (`settings`). The index it answers is the last reading under the
    * adoption this process is bound under: none until the loop has written one, whatever an earlier process read
    * under another adoption, which the plane answers among the earlier models. `rebuilding` is decided at each
    * summary ([[rebuilding]]). */
  def plane(settings: ModelsPlaneSettings): ModelsPlane =
    new ModelsPlane(measurements.readings,Some(ModelsBinding(identity.manifest,identity.source,adoption,identity.state,rebuilding)),measurements.adoptions,Some(annotation),timing.clock,settings)
}

/** The Models view of a serving process as its wiring has it: mounted, on a storage that keeps the models' readings,
  * or absent, with the reason. The wiring that chooses the storage says which (PostgreSQL: mounted; a storage
  * without the readings' store and without a ledger of adopted manifests: absent). An absent view is no route, no
  * loop and no page: a request under `/api/models/` is answered as any path the server does not have. */
enum ModelsMount {
  case Mounted(models: ServingModels)
  /** `reason`: a fixed text for the start's log. */
  case Absent(reason: String)
  /** What a serving process holds from its archive's start to its listener's end: of a mounted view the loop
    * ([[ServingModels.recording]]); of an absent one nothing, and `told` is given one line with the reason. */
  def recording(told: String => IO[Unit]): Resource[IO,Unit] = this match {
    case Mounted(models) => models.recording
    case Absent(reason) => Resource.eval(told(s"models view absent: $reason"))
  }
}
