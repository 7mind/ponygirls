package chronicle

import cats.effect.IO
import java.sql.Connection
import ponygirls.retrieval.{AdoptedManifest,AdoptionHistory,IndexProbe,IndexState,ModelHistory,ModelReadings,ModelReadingsStore}
import ponygirls.retrieval.postgres.PostgresModelReadings
import ponygirls.runtime.{JdbcFailure,RuntimeFailure,ServerTimeout}
import scala.concurrent.duration.FiniteDuration

/** The store's side of the dashboard's Models view for a serving process on PostgreSQL
  * (docs/drafts/20261205-0030-embedding-models/v1-models-measurements-design.md, sections 3 and 6): where the readings
  * of the process's models are kept, the history of the ledger of adopted manifests, the state of the index and
  * whether the archive is being embedded again. The readings are the shared store's (`PostgresModelReadings`) in three
  * tables of Chronicle's own schema, which migration 041 creates from that store's definition, under the namespace of
  * the ledger ([[EmbeddingLedger]]): an archive is one index, and the adoptions the readings name are that ledger's.
  *
  * `db`: the process's pool as the requests have it. `deployment`: the profile this process embeds under.
  * `probeDeadline`: how long PostgreSQL lets the statement of the index's probe run (a process gives the writer
  * loop's own wait, `ModelReadingsWriter.ProbeDeadline`). `readDeadline`: how long it lets a statement of the two
  * reads of an answer that are no reads of the readings, [[adoptions]] and [[rebuilding]] (a process gives the
  * deadline that the plane gives its own reads, `ModelsPlane.ReadDeadline`). Each at least a millisecond, else
  * `config`.
  *
  * '''Which admission each unit takes.''' What an answer of the view reads ([[readings]], [[adoptions]],
  * [[rebuilding]]) runs on the requests' admission; what the writer loop does once a minute ([[recording]],
  * [[probe]]) on the background admission, beside the worker's short units. Neither takes the publication gate,
  * which long background work and the staging of a publication hold ([[Database.maintenance]],
  * [[Database.publication]]): no unit of this class waits for that gate. Each waits twice before its statement's
  * deadline begins, as every unit of work on the pool does. First for a permit of its admission, at most the pool's
  * queue timeout, and not at all where the admission's queue is full (`BlockingAdmission`): on a pool without a
  * background admission of its own the two admissions are one (`BlockingJdbcDatabase`), and at two connections that
  * one has a single permit beside the renewal's, which a publication's staging transaction can hold. Then for a
  * connection, its borrow and its reset, under the engine's own budget, the connect timeout in whole seconds
  * (`JdbcTransactionEngine.acquire`): with permits free and the pool's connections stale, as after a restart of
  * PostgreSQL, a unit can wait longer than the queue timeout before its first statement. A unit for which either
  * wait runs out fails by the store (`admission-full` or `admission-timeout`, `connection-unavailable`). A statement
  * of an answer's reads and of the probe also waits where another transaction holds a table of the archive against
  * readers, as a start of another process does while it migrates: it waits at most its deadline, and then fails by
  * the store.
  *
  * '''Failures.''' A unit that the store fails leaves as every unit of the PostgreSQL adapters does, a
  * [[StorageFailure]], and the two stores name such a failure by a fixed code ([[ModelMeasurements.failureCode]]). A
  * stored row that the readings' store did not write fails its read with an `IllegalStateException`, which is no
  * failure of the store and has no code. */
final class ModelMeasurements(db: Database,deployment: IndexProfile,probeDeadline: FiniteDuration,readDeadline: FiniteDuration) {
  import ModelMeasurements.*
  Check(probeDeadline.toMillis>=MinDeadlineMillis,"config","the probe of the index needs a deadline of at least a millisecond")
  Check(readDeadline.toMillis>=MinDeadlineMillis,"config","a read of the Models view needs a deadline of at least a millisecond")
  private val stored=new PostgresModelReadings(tables,namespace)
  /** Tightens the statement timeout of the caller's transaction to `deadline`; it is never loosened. */
  private def within(c: Connection,deadline: FiniteDuration): Unit = { Sql.exec(c,ServerTimeout.tightenTransaction(ServerTimeout.Statement),deadline.toMillis); () }
  /** The readings as a store whose every unit of work is one transaction of `on`. */
  private def units(on: Database): ModelReadingsStore = new ModelReadingsStore {
    def unit[A](work: ModelReadings => A): IO[A] = IO.blocking(on.transaction(c => work(stored.on(c))))
    def read[A](deadline: FiniteDuration)(work: ModelHistory => A): IO[A] = IO.defer {
      Check(deadline.toMillis>=MinDeadlineMillis,"config","a read of model readings needs a deadline of at least a millisecond")
      IO.blocking(on.transaction { c => within(c,deadline); work(stored.on(c)) })
    }
    def failureCode(error: Throwable): Option[String] = ModelMeasurements.failureCode(error)
  }
  /** The stored readings for the answers of the view, on the requests' admission. A unit that only reads bounds each
    * of its statements by its deadline; one that runs out fails by the store. */
  val readings: ModelReadingsStore = units(db)
  /** The same readings for the loop that writes them, on the background admission. */
  val recording: ModelReadingsStore = units(db.background)
  /** The ledger's adoptions, the last one first, in one transaction on the requests' admission that only reads,
    * its statement ended at `readDeadline`. */
  val adoptions: AdoptionHistory = new AdoptionHistory {
    def last(limit: Int): IO[List[AdoptedManifest]] = IO.blocking(db.transaction { c => within(c,readDeadline); EmbeddingLedger.history(c,limit) })
  }
  /** Whether the archive is being embedded again under this process's profile ([[IndexProfiles.rebuilding]]), read
    * anew each time it is asked, on the requests' admission, its statement ended at `readDeadline`. */
  val rebuilding: IO[Boolean] = IO.blocking(db.transaction { c => within(c,readDeadline); IndexProfiles.rebuilding(c,db.indexingDefaultEnabled,deployment) })
  /** The state of the index for the loop, in pieces of published sessions ([[IndexProfiles.archive]],
    * [[IndexProfiles.Archive.index]]): one statement in a transaction of its own on the background admission, which
    * PostgreSQL ends when it has run for `probeDeadline`, counted from the statement's start; the probe then fails
    * by the store, and the loop writes no reading of the index for that minute. The effect is not cancelled while its
    * transaction runs: a loop that gives it up is rid of it when the statement's time has run out, at the latest. */
  val probe: IndexProbe = new IndexProbe {
    def state: IO[Option[IndexState]] = IO.blocking(db.background.transaction { c =>
      within(c,probeDeadline)
      Some(IndexProfiles.archive(c,db.indexingDefaultEnabled,deployment).index)
    })
  }
}
object ModelMeasurements {
  val tables: PostgresModelReadings.Tables = PostgresModelReadings.Tables("ch_model_minutes","ch_model_hours","ch_model_adoptions")
  val namespace: String = EmbeddingLedger.namespace
  private val MinDeadlineMillis = 1L
  /** The code of a storage failure that carries neither a failure of the JDBC runtime nor a class of the stores'
    * common vocabulary: no adapter on PostgreSQL raises one. */
  private val Unclassified = "storage-failure"
  /** The fixed code, fit for a log, of a failure of the store: of a [[StorageFailure]] the code of the failure of the
    * JDBC runtime that it carries (which that runtime has made safe: no text of PostgreSQL's), of a failure of the
    * stores' common type its class's code; None for every other error, a refusal with a [[DomainError]] and a stored
    * row that failed its read among them. Never a text of the failure. */
  def failureCode(error: Throwable): Option[String] = error match {
    case failure: StorageFailure => Some(failure.origin match {
      case jdbc: JdbcFailure => jdbc.code
      case runtime: RuntimeFailure => runtime.code
      case _ => StorageFailure.code(failure).getOrElse(Unclassified)
    })
    case common: ponygirls.storage.StorageFailure => Some(common.failureClass.code)
    case _ => None
  }
}
