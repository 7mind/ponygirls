package haystack.storage

import cats.effect.IO
import ponygirls.auth.AccountStorage
import ponygirls.retrieval.{AdoptedManifest, AdoptionHistory, IndexProbe, ManifestLedger, ModelReadingsStore, RetrievalStore}
import java.time.Instant

/** The storage of one Haystack server, whatever keeps it: its items, its accounts and its retrieval index as views of one
  * state, opened for one server configuration (the corpus policy, the embedding profile if any, the accounts' indexing
  * policy). The application, the routes and the indexing worker know these members only; each backend composes them in
  * one place, and no handle of a backend (a connection, a transaction, a lock) passes through a member.
  *
  * '''One state.''' What a unit of work of one member wrote, every later unit of work of any member reads; of a unit of
  * work that did not take effect, none reads anything, and none takes effect in part. What a member reports as done
  * stays done for as long as the store exists. In particular:
  *  - an item commit and its projection are one unit of work ([[ItemRepository]]): the index never holds a revision the
  *    items do not hold, nor the reverse;
  *  - a transaction of `accounts` reads, with the names the accounts themselves retain, the identities the items name
  *    (the creator of an item, the author of a revision, the principal of a recorded write, ASCII letters without case),
  *    as they are when it runs: such a name cannot be registered;
  *  - an indexing preference that a transaction of `accounts` committed decides every later query, claim and
  *    free-text atom: `items` and both index stores read the preferences `accounts` writes, under the indexing policy
  *    the storage was opened with.
  *
  * '''Failures of the store.''' What a member refuses by its own rules (a `Fault`, a refusal of the index, a refusal
  * of the accounts) leaves what that member says: [[ItemRepository]] records the final refusal of a commit, and a
  * commit whose projection the index refuses keeps nothing. Every other failure is the store's own, and its classes
  * are those of every storage port ([[ponygirls.storage.StorageFailureClass]]). A store may bound how long one unit
  * of work lasts and how much it changes: beyond a bound the unit fails `unit-too-long` or `unit-too-large`. A store
  * may fail a unit because another writer committed first, `conflict-with-writer`, after which the unit may be run
  * again. Nothing of a unit that failed in one of these three ways exists. Any other failure of the store leaves the outcome unknown, the whole
  * unit or nothing, and a read made right after it may still precede the unit's effect: the caller repeats only what
  * the store recognises (a write under its request id). A store that knows it could not learn the outcome says
  * `outcome-unknown`.
  *
  * '''Units that only read.''' Every operation of `items` but `commit`, and the `read` of `accounts`, of `index` and
  * of `background`, only read. Where the backend can, they take no part in the order of the units that write: they
  * do not wait for those, nor those for them. After any failure they may be made again.
  *
  * '''Start-up.''' `migrate` first: no other member is used before it has succeeded. `accounts` needs nothing more.
  * `initializeProjection` next, before an item is committed and before the index is read or worked. Storages opened
  * over the same store with other configurations each start this way; the last start-up decides under which corpus
  * policy the current items are projected. */
trait HaystackStorage {
  /** Brings the store to the layout this binary reads and binds it to the activity project, or verifies both: a store
    * bound to another project, or laid out by a binary this one does not know, is refused as a configuration fault
    * (`Fault("config", ..)`; of the account tables, the accounts' own). A backend may also refuse, with a failure of its
    * own, a store whose data it cannot bring to that layout. After a call that was refused every reader finds what it
    * found before and the store counts as laid out as it was; a backend may keep what the call had prepared, and the
    * next call uses it. A call that failed by the store itself is as any unit of work that did: it took effect as a
    * whole, or as a refused call leaves the store, and the next call finds which. Repeating it changes nothing. Of
    * concurrent calls one takes effect; another takes effect after it, or fails with the store's
    * `conflict-with-writer` and, made again, finds the work done. */
  def migrate(activityProjectId: String): IO[Unit]
  /** The items. Its commits project under the corpus policy and its `search` reads the indexing preferences. */
  def items: ItemRepository
  /** The accounts: sessions, issued tokens, the declared directory's fingerprints, imperative accounts and indexing
    * preferences, with Haystack's retained identities. */
  def accounts: AccountStorage
  /** The index of Haystack's namespace for queries, account-controlled by the preferences of `accounts`: each unit of
    * work runs on the capacity requests share. */
  def index: RetrievalStore
  /** The same index for the indexing worker: its units of work run on capacity of their own where the backend
    * separates one, and requests and the reload of the accounts then never wait for capacity behind the worker. Where
    * the backend has one capacity for all, they wait behind no more of the worker than its units in progress: one step
    * of its job and one renewal of its lease, each short, since the worker calls the embedding endpoint outside every
    * unit of work. */
  def background: RetrievalStore
  /** Projects every current item again as a commit would, under the storage's corpus policy and profile, and gives a
    * publication without owners the creator of its item and the author of exactly the revision it was built from
    * (none when the store no longer holds that revision: the publication stays hidden and is rebuilt). In units of
    * work of a bounded number of items, each item with its projection in the unit that read it; an item whose stored
    * text cannot be read fails it `unavailable` and leaves projected the items of the units that ended before its own.
    * Repeating it changes nothing. It never changes an item or its history.
    *
    * A commit and this project a revision by one function of its canonical text (`ProjectionPolicy.project`): an item
    * whose current revision was committed under this corpus policy keeps the head that commit made, whatever order or
    * spelling its request had. Where the index holds other content under the version this projects (the head of a
    * server that projected otherwise), it refuses the projection as a `conflict` and this fails with that refusal, as
    * it does for an item it cannot read. Under a corpus policy of another name every head is another version, which
    * this replaces. */
  def initializeProjection: IO[Unit]
}
object HaystackStorage {
  /** The namespace of Haystack's sources in an index: `index.namespace` of every storage, which the worker's log lines name. */
  val IndexNamespace = "haystack"
}

/** What a serving start asks of a storage about the embedding manifests its store's index was built with: the ledger
  * of the index's namespace ([[ponygirls.retrieval.ManifestLedger]], whose documentation is the contract of what is
  * read and recorded through it). A start reads the last adoption, asks its embedding service with no unit of work
  * open, decides, and opens the storage it serves from under the decided manifest's profile; that storage records
  * the decision where it opens its index. What is embedded again after a change of manifest follows from the index
  * (the profile each source targets), never from these records.
  *
  * The storages of the stores a server keeps its state in give it. The failures of the store are those
  * [[HaystackStorage]] states of every unit of work. */
trait IndexManifests {
  /** The adoption made last; none before the first: one unit of work, after `migrate`, whatever profile this storage
    * was opened under. A store whose index has tables of its own brings them to the layout this binary reads in the
    * same unit, as the start of the index does later: repeating it changes nothing. */
  def saved: IO[Option[AdoptedManifest]]
  /** [[HaystackStorage.initializeProjection]] in two parts, of the storage a server serves from.
    *
    * The effect runs to the end of the unit of work in which the storage makes sure that the store is a server's to
    * write and opens its index under its profile. Inside that unit `record` is given the ledger, once, after
    * everything the unit refuses the store for: what it writes is durable with the unit and absent without it, and
    * what it throws fails the unit, of which nothing then exists. A unit that the store made again (another writer
    * committed first) gives `record` the ledger again, at the new state. A start gives it `Adoption.record` of its
    * decision, so that a start which is refused or fails there leaves the ledger as it was.
    *
    * The answer is the rest: every item not yet projected, as `initializeProjection` projects it. */
  def openIndex(record: ManifestLedger => Unit): IO[IO[Unit]]
}

/** What a serving process asks of a storage for the Models view of the dashboard (`ponygirls.retrieval.ModelsPlane`,
  * `ponygirls.retrieval.ModelReadingsWriter`; [[haystack.ServingModels]] composes them): where the readings of the
  * server's model calls and of its index are kept, the history of the index's ledger, and the state of the index.
  * The contracts are those of the shared types the members answer with.
  *
  * Only the storage of a store that keeps the readings gives it: PostgreSQL's. The readings' store on the ClickHouse
  * engine is not built, so the ClickHouse storage does not give it, and a server on that store has no Models view
  * (`Main` says so where it opens the store). The failures of the store are those [[HaystackStorage]] states of every
  * unit of work. */
trait ModelMeasurements {
  /** The stored readings for the answers of the view: units of work that only read, on the capacity requests share. */
  def readings: ModelReadingsStore
  /** The same readings for the loop that writes them, once a minute: its units of work run on the capacity of the
    * indexing worker ([[HaystackStorage.background]]), so that no request waits for capacity behind them. */
  def recording: ModelReadingsStore
  /** The adoptions of the index's ledger ([[IndexManifests]]), the last one first, in a unit of work that only
    * reads. */
  def adoptions: AdoptionHistory
  /** The state of the index for the loop, at the instant `clock` gives: the records the index is to hold (those
    * whose creator and last author both allow indexing, whatever profile they were last projected for), those of
    * them whose current revision is published under the storage's profile, those returned by a failed attempt and
    * those that wait. It runs on the worker's capacity, and the store ends its statement at the loop's own wait
    * (`ModelReadingsWriter.ProbeDeadline`). Of a storage opened under a profile only (else `config`): a lexical-only
    * server has no loop to give it to. */
  def probe(clock: IO[Instant]): IndexProbe
}
