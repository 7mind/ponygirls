package manure

import cats.effect.IO
import ponygirls.retrieval.{AdoptedManifest,AdoptionHistory,AdoptionKey,BoundEmbedding,IndexProbe,MemoryModelReadings,ModelReadingsStore,ModelReadingsWriter,ModelRecorder,ModelsBinding,ModelsPlane,ModelsPlaneSettings,MonotonicNanos}
import java.time.Instant
import scala.concurrent.duration.FiniteDuration

/** What a serving process asks of its store for the Models view of the dashboard (`ponygirls.retrieval.ModelsPlane`,
  * `ponygirls.retrieval.ModelReadingsWriter`; [[ServingModels]] composes them): where the readings of the server's
  * model calls and of its index are kept, the history of the index's ledger, and the state of the index. A port
  * beside [[SearchStore]], over the same store; the contracts are those of the shared types the members answer with,
  * and the failures of the store are those [[SearchStore]] states of every unit of work.
  */
trait ModelMeasurements:
  /** The stored readings for the answers of the view: units of work that only read, on the capacity requests share. */
  def readings: ModelReadingsStore
  /** The same readings for the loop that writes them, once a minute: its units of work count as background work
    * where the store admits requests and background work apart, as the indexing worker's do
    * ([[SearchStore.indexing]]), so that no request waits for capacity behind them. */
  def recording: ModelReadingsStore
  /** The adoptions of the index's ledger, the last one first, in a unit of work that only reads. */
  def adoptions: AdoptionHistory
  /** The state of the index for the loop, at the instant `clock` gives: the artifacts the index is to hold (those
    * that are ready and not expired and whose creator allows indexing), those of them whose current version is
    * published under the profile the index was opened under, those returned by a failed attempt and those that wait.
    * It counts as background work, and the store ends its statement at the loop's own wait
    * (`ModelReadingsWriter.ProbeDeadline`). Of an index opened under a profile only (else `config`): a lexical-only
    * server has no loop to give it to. */
  def probe(clock: IO[Instant]): IndexProbe

/** What a serving process that measures its embedding calls has before its embedding service is bound: the recorder
  * its one embedding client is given (`recorder.embedding`), and the id under which the process writes what the
  * recorder held. A process draws both once, where it makes its client; a restart is another writer. */
final class ModelsRecording private (val recorder: ModelRecorder,val writer: String)
object ModelsRecording:
  /** A recorder on the system's monotonic clock and a drawn writer id (`ModelReadingsWriter.drawWriter`). */
  val draw: IO[ModelsRecording] = ModelReadingsWriter.drawWriter.map(new ModelsRecording(new ModelRecorder(MonotonicNanos.system),_))

/** The embedding of a serving process as its measurements take it: the binding, the adoption of the bound manifest
  * as the ledger gave it to the start ([[IndexOpening.adopted]]), and the recording the binding's client was made
  * with. `adoption` is that adoption's key, made here once: the loop writes the index's readings under it and the
  * plane answers the index under it, so the two are given one key and cannot differ. */
final class MeasuredEmbedding(val binding: BoundEmbedding,adopted: AdoptedManifest,val recording: ModelsRecording):
  val adoption: AdoptionKey = AdoptionKey.of(adopted)

/** The view needs only the live measurements, not authority to start or bind an embedding service. */
trait MeasurementSource:
  def measured: Option[MeasuredEmbedding]

/** The Models view of a serving process: the loop that writes the models' readings and the plane that answers
  * `/api/models/v1`, composed here for the process and for the suite that holds the composition. `embedding` is the
  * embedding service of the server; what the view is composed from is what its start bound
  * ([[SearchEmbedding.measured]]), so [[loop]] and [[plane]] are asked for once the start is done, as the service is
  * wired before it. `clock` names the minutes of the readings and gives the time of an answer; `sleep` is how the
  * loop waits (`IO.sleep` in a server); `say` is the server's log, told the loop's lines: fixed texts, numbers and
  * codes.
  *
  * A lexical-only server (a configuration without the block `embedding`) measures nothing and shows nothing: it has
  * no loop, and its plane is given readings that hold nothing in place of the store's, so neither its summary nor a
  * history reads the store or answers what a server with the block wrote there before it. Those rows stay in the
  * store as they are.
  *
  * Whose figures these are: the whole server's. Nothing here takes an account, a request's text, an address or a
  * credential, and none is in a series, a stored value, a line of the loop or an answer.
  */
final class ServingModels(measurements: Option[ModelMeasurements],embedding: MeasurementSource,clock: IO[Instant],sleep: FiniteDuration => IO[Unit],say: String => IO[Unit]):
  def this(measurements: ModelMeasurements,embedding: MeasurementSource,clock: IO[Instant],sleep: FiniteDuration => IO[Unit],say: String => IO[Unit]) =
    this(Some(measurements),embedding,clock,sleep,say)
  def available: Boolean = measurements.nonEmpty
  /** The loop a serving process starts once, beside its other loops, and cancels with them while its store is open
    * (`ModelReadingsWriter.run`): each minute what the recorder held and the index's state, under the process's
    * writer id and the adoption of its bound manifest. None for a lexical-only server: it calls no model, so it
    * records nothing and writes nothing, and rows of an earlier time with the block stay as they are until a server
    * with the block expires them. */
  def loop: Option[IO[Nothing]] = for
    store <- measurements
    measured <- embedding.measured
  yield new ModelReadingsWriter(measured.recording.recorder,store.recording,
    measured.recording.writer,Some(measured.adoption),store.probe(clock),clock,sleep,say).run
  /** The plane behind the routes' own admission (`settings`). Its binding is the live one: the state of the
    * identity is read at each answer. The index it answers is the last reading under the adoption this process is
    * bound under, which is the key its loop writes under ([[MeasuredEmbedding.adoption]]): none until the loop has
    * written one, whatever an earlier process read under another adoption. `rebuilding` is a constant false: what
    * Manure embeds again after a change of manifest is seen in the index's counts. Manure calls no annotation model.
    * A lexical-only server answers `embedding: null`, and its histories nothing: the plane reads a history of
    * whatever store it is given, so it is given [[ServingModels.NothingRead]], and it asks the ledger nothing
    * without a binding. */
  def plane(settings: ModelsPlaneSettings): ModelsPlane =
    val store = measurements.getOrElse(throw new IllegalStateException("manure invariant: metrics requested on a store without measurements"))
    val measured = embedding.measured
    new ModelsPlane(measured.fold(ServingModels.NothingRead)(_ => store.readings),
      measured.map(bound => ModelsBinding.of(bound.binding,bound.adoption,ServingModels.NotRebuilding)),store.adoptions,None,clock,settings)
object ServingModels:
  private val NotRebuilding: IO[Boolean] = IO.pure(false)
  /** The part of an expiry of readings that are never expired: nothing writes them. */
  private val NoExpiryPart = 1
  /** Readings that hold nothing, for the plane of a lexical-only server: the shared in-memory readings over rows
    * that nothing ever writes (such a server has no loop, and a plane only reads). Every range a history asks of
    * them is checked as a store checks it and answers no point. */
  private val NothingRead: ModelReadingsStore = ModelReadingsStore.memory(new MemoryModelReadings("manure",new MemoryModelReadings.Rows,NoExpiryPart))
