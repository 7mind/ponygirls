package haystack

import cats.effect.IO
import haystack.storage.{HaystackStorage,ModelMeasurements}
import ponygirls.retrieval.{AdoptedManifest,AdoptionKey,BoundEmbedding,MemoryModelReadings,ModelReadingsStore,ModelReadingsWriter,ModelRecorder,ModelsBinding,ModelsPlane,ModelsPlaneSettings,MonotonicNanos}
import java.time.Instant
import scala.concurrent.duration.FiniteDuration

/** What a serving process that measures its embedding calls has before its embedding service is bound: the recorder
  * its one embedding client is given (`recorder.embedding`), and the id under which the process writes what the
  * recorder held. A process draws both once, where it wires its client; a restart is another writer. */
final class ModelsRecording private(val recorder:ModelRecorder,val writer:String)
object ModelsRecording {
  /** A recorder on the system's monotonic clock and a drawn writer id (`ModelReadingsWriter.drawWriter`). */
  val draw:IO[ModelsRecording]=ModelReadingsWriter.drawWriter.map(new ModelsRecording(new ModelRecorder(MonotonicNanos.system),_))
}

/** The embedding of a serving process as its measurements take it: the binding, the adoption of the bound manifest
  * as the ledger gave it to the start ([[EmbeddingStart.adopted]]), and the recording the binding's client was made
  * with. `adoption` is that adoption's key, made here once: the loop writes the index's readings under it and the
  * plane answers the index under it, so the two are given one key and cannot differ. */
final class MeasuredEmbedding(val binding:BoundEmbedding,adopted:AdoptedManifest,val recording:ModelsRecording) {
  val adoption:AdoptionKey=AdoptionKey.of(adopted)
}

/** The Models view of a serving process on a store that keeps the models' readings ([[ModelMeasurements]]): the
  * loop that writes the readings and the plane that answers `/api/models/v1`, composed here for `Main` and for the
  * suite that holds the composition. `embedding`: the measured embedding of a server whose configuration has the
  * block `retrieval.embedding`; none for a lexical-only server. `clock` names the minutes of the readings and gives
  * the time of an answer; `sleep` is how the loop waits (`IO.sleep` in a server); `say` is the server's log, told
  * the loop's lines: fixed texts, numbers and codes.
  *
  * A lexical-only server measures nothing and shows nothing: it has no loop, and its plane is given readings that
  * hold nothing in place of the store's, so neither its summary nor a history reads the store or answers what a
  * server with the block wrote there before it. Those rows stay in the store as they are.
  *
  * Whose figures these are: the whole server's. Nothing here takes an account, a request's text, an address or a
  * credential, and none is in a series, a stored value, a line of the loop or an answer. */
final class ServingModels(measurements:ModelMeasurements,embedding:Option[MeasuredEmbedding],clock:IO[Instant],sleep:FiniteDuration=>IO[Unit],say:String=>IO[Unit]) {
  /** The loop a serving process starts once, beside its other loops, and cancels with them while its store is open
    * (`ModelReadingsWriter.run`): each minute what the recorder held and the index's state, under the process's
    * writer id and the adoption of its bound manifest. None for a lexical-only server: it calls no model, so it
    * records nothing and writes nothing, and rows of an earlier time with the block stay as they are until a server
    * with the block expires them. */
  val loop:Option[IO[Nothing]]=embedding.map(measured=>new ModelReadingsWriter(measured.recording.recorder,measurements.recording,measured.recording.writer,
    Some(measured.adoption),measurements.probe(clock),clock,sleep,say).run)
  /** The plane behind the routes' own admission (`settings`). Its binding is the live one: the state of the
    * identity is read at each answer. The index it answers is the last reading under the adoption this process is
    * bound under, which is the key its loop writes under ([[MeasuredEmbedding.adoption]]): none until the loop has
    * written one, whatever an earlier process read under another adoption. `rebuilding` is a constant false: what Haystack embeds again after a change
    * of manifest is seen in the index's counts. Haystack calls no annotation model. A lexical-only server answers
    * `embedding: null`, and its histories nothing: the plane reads a history of whatever store it is given, so it is
    * given [[ServingModels.NothingRead]], and it asks the ledger nothing without a binding. */
  def plane(settings:ModelsPlaneSettings):ModelsPlane=
    new ModelsPlane(embedding.fold(ServingModels.NothingRead)(_=>measurements.readings),embedding.map(measured=>ModelsBinding.of(measured.binding,measured.adoption,ServingModels.NotRebuilding)),
      measurements.adoptions,None,clock,settings)
}
object ServingModels {
  private val NotRebuilding:IO[Boolean]=IO.pure(false)
  /** Readings that hold nothing, for the plane of a lexical-only server: the shared in-memory readings over rows
    * that nothing ever writes (such a server has no loop, and a plane only reads). Every range a history asks of
    * them is checked as a store checks it and answers no point. */
  private val NothingRead:ModelReadingsStore=ModelReadingsStore.memory(new MemoryModelReadings(HaystackStorage.IndexNamespace,new MemoryModelReadings.Rows,1))
}
