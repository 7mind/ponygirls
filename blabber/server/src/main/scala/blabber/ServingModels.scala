package blabber

import blabber.retrieval.SearchIndex
import blabber.storage.ModelMeasurements
import cats.effect.IO
import java.time.Instant
import ponygirls.retrieval.{AdoptedManifest, AdoptionKey, BoundEmbedding, MemoryModelReadings, ModelReadingsStore, ModelReadingsWriter, ModelRecorder, ModelsBinding, ModelsPlane,
  ModelsPlaneSettings, MonotonicNanos}
import scala.concurrent.duration.FiniteDuration

/** What a serving process that measures its embedding calls has before its embedding service is bound: the recorder
  * its two embedding clients are given (`recorder.embedding`), and the id under which the process writes what the
  * recorder held. A start draws both once, before it makes its clients; a restart is another writer. */
final class ModelsRecording private (val recorder: ModelRecorder, val writer: String)
object ModelsRecording {
  /** A recorder on the system's monotonic clock and a drawn writer id (`ModelReadingsWriter.drawWriter`). */
  val draw: IO[ModelsRecording] = ModelReadingsWriter.drawWriter.map(new ModelsRecording(new ModelRecorder(MonotonicNanos.system), _))
}

/** The embedding of a serving process as its measurements take it: the binding, the adoption of the bound manifest
  * as the store's record gave it in the unit of work that recorded the start's decision (the one the start made, or
  * the one it found and kept, verified or not), and the recording the binding's clients were made with. `adoption`
  * is that adoption's key, made here once: the loop writes the index's readings under it and the plane answers the
  * index under it, so the two are given one key and cannot differ. */
final class MeasuredEmbedding(val binding: BoundEmbedding, adopted: AdoptedManifest, val recording: ModelsRecording) {
  val adoption: AdoptionKey = AdoptionKey.of(adopted)
}

/** The Models view of a serving process on a store that keeps the models' readings ([[ModelMeasurements]]): the loop
  * that writes the readings and the plane that answers `/api/models/v1`, composed here for `Main` and for the suite
  * that holds the composition. `embedding`: the measured embedding of a server with an embedding endpoint; none
  * without one. `clock` names the minutes of the readings and gives the time of an answer; `sleep` is how the loop
  * waits (the service's clock in a server); `say` is the service's log, told the loop's lines: fixed texts, numbers
  * and codes.
  *
  * A server without an endpoint measures nothing and shows nothing: it has no loop, and its plane is given readings
  * that hold nothing in place of the store's, so neither its summary nor a history reads the store or answers what
  * a server with an endpoint wrote there before it. Those rows stay in the store as they are.
  *
  * Whose figures these are: the whole service's. Nothing here takes an account, a room, a message's text, an address
  * or a credential, and none is in a series, a stored value, a line of the loop or an answer. */
final class ServingModels(measurements: ModelMeasurements, embedding: Option[MeasuredEmbedding], clock: IO[Instant], sleep: FiniteDuration => IO[Unit],
  say: String => IO[Unit]) {
  /** The loop a serving process starts once, beside its other loops, and cancels with them while its store is open
    * (`ModelReadingsWriter.run`): each minute what the recorder held and the index's state, under the process's
    * writer id and the adoption of its bound manifest. None for a server without an endpoint: it calls no model, so
    * it records nothing and writes nothing, and rows of an earlier time with an endpoint stay as they are until a
    * server with one expires them. */
  val loop: Option[IO[Nothing]] = embedding.map(measured => new ModelReadingsWriter(measured.recording.recorder, measurements.recording, measured.recording.writer,
    Some(measured.adoption), measurements.probe(clock), clock, sleep, say).run)
  /** The plane behind the routes' own admission (`settings`). Its binding is the live one: the state of the identity
    * is read at each answer. The index it answers is the last reading under the adoption this process is bound
    * under, which is the key its loop writes under ([[MeasuredEmbedding.adoption]]): none until the loop has written
    * one, whatever an earlier process read under another adoption. `rebuilding` is a constant false: what Blabber
    * embeds again after a change of manifest is seen in the index's counts. Blabber calls no annotation model. A
    * server without an endpoint answers `embedding: null`, and its histories nothing: the plane reads a history of
    * whatever store it is given, so it is given [[ServingModels.NothingRead]], and it asks the record of manifests
    * nothing without a binding. */
  def plane(settings: ModelsPlaneSettings): ModelsPlane =
    new ModelsPlane(embedding.fold(ServingModels.NothingRead)(_ => measurements.readings),
      embedding.map(measured => ModelsBinding.of(measured.binding, measured.adoption, ServingModels.NotRebuilding)), measurements.adoptions, None, clock, settings)
}
object ServingModels {
  private val NotRebuilding: IO[Boolean] = IO.pure(false)
  /** The rows one expiry of [[NothingRead]] takes at the most, the least a store may be given: none is ever there. */
  private val ExpiryPart = 1
  /** Readings that hold nothing, for the plane of a server without an endpoint: the shared in-memory readings over
    * rows that nothing ever writes (such a server has no loop, and a plane only reads). Every range a history asks
    * of them is checked as a store checks it and answers no point. */
  private val NothingRead: ModelReadingsStore = ModelReadingsStore.memory(new MemoryModelReadings(SearchIndex.Namespace, new MemoryModelReadings.Rows, ExpiryPart))
}
