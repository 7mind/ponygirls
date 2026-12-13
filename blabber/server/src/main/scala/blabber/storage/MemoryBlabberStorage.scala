package blabber.storage

import blabber.auth.{BlabberAuth, DeclaredIdRecords, Standing}
import cats.effect.IO
import java.time.{Clock, Instant}
import ponygirls.auth.{DeclaredInstallation, IndexingPolicy, IndexingService, MemoryAccountStorage, MemoryMonitor}
import blabber.retrieval.{ProjectionPolicy, SearchIndex}
import ponygirls.auth.AccountStorage
import ponygirls.retrieval.{AdoptedManifest, CandidatePolicy, EmbeddingSpace, IndexingAllowance, ManifestLedger, MemoryManifestLedger, MemoryRetrieval, RetrievalProfile,
  RetrievalReads, RetrievalStore, RetrievalUnit, WorkClaim}
import ponygirls.storage.StorageFailure

/** The hand-written in-memory [[BlabberStorage]]: the in-memory chat store, the shared module's in-memory account
  * storage and the record of declared ids as one store. Nothing survives the process; a server selects it by
  * `storage: memory` (`StoreModules.memory`). Its index is the shared library's in-memory one (below), and there is no
  * layout to bring anywhere.
  *
  * '''One lock.''' Every unit of work of the chat store and of the account storage runs under the one lock of this
  * composition, one at a time, those that only read too, as the units of a store with one writer do. A chat unit that
  * judges its caller reads the account rows as they are, holding the lock, and an account unit that asks which
  * identities chat data retains reads the chat state as it is, holding the lock: neither opens a unit of the other
  * store, so the judgement and the chat unit's work are one unit of work, and so are the answer and the account unit's.
  * No unit waits for a unit of the other store while it holds what that one needs: with a lock for each store, a
  * sign-up and a chat request could wait for each other for ever.
  *
  * '''The record of declared ids''' is a map of this composition. An installation's rule reads and writes it in the
  * installing unit of the account storage (`MemoryAccountStorage.checked`); what the unit wrote of it replaces the
  * record when the unit ends, under the lock, and is dropped when the unit throws. It refuses what the table of the
  * PostgreSQL side refuses: a second record of an id.
  *
  * Where it cannot equal PostgreSQL: nothing waits for a lock that another unit holds, so what PostgreSQL decides
  * after such a wait is stated there only (`PostgresAccountRacesSuite`); a unit of the accounts cannot end while a
  * chat unit is open, where a service's database lets one transaction commit beside another.
  *
  * '''The index''' is the shared library's in-memory one (`ponygirls.retrieval.MemoryRetrieval`), account-controlled by
  * `allowance` (given the composition's account storage). Every chat unit is one unit of it, under the lock of this
  * composition; the embedding worker's units take that lock first, so that the two never wait for each other. The
  * index has no profile until [[profile]] gives it one, as a start does once it knows the embedding identity; the
  * rows are the same under every profile. The record of adopted manifests is the shared in-memory ledger.
  *
  * `window`: the candidate window of a leg of a semantic or hybrid query. `clock` stamps what the account storage creates and measures the index's leases. `standing`: the rule by which a chat unit judges its caller. */
final class MemoryBlabberStorage(clock: Clock, allowance: MemoryAccountStorage => IndexingAllowance, standing: Standing, window: Int) extends BlabberStorage {
  /** The record of declared ids as the installations that ended left it. */
  private var declaredRecord = Map.empty[String, Boolean]
  /** The record as the unit of work that is running leaves it, once that unit wrote it. */
  private var written = Option.empty[Map[String, Boolean]]
  private object monitor extends MemoryMonitor {
    private var running = false
    def unit[A](work: => A): A = synchronized {
      // A call inside a unit, on its thread, is a part of that unit.
      if (running) work
      else {
        running = true
        try {
          val result = work
          written.foreach(next => declaredRecord = next)
          result
        } finally {
          written = None
          running = false
        }
      }
    }
    def held: Boolean = Thread.holdsLock(this)
  }
  private val store = new MemoryChatStore(monitor, () => unprofiledIndex, captured => judgement.of(captured))
  val accounts: MemoryAccountStorage =
    new MemoryAccountStorage(clock, fingerprints => username => fingerprints.retained(username) || store.owns(username), monitor)
  /** The rule over the account rows as a holder of the lock reads them. */
  private val judgement = standing.in(accounts.held)
  val chat: ChatStore = store
  /** The one store: nothing in memory separates capacity. */
  val background: ChatStore = store
  private val rows = new MemoryRetrieval.Rows
  private[blabber] def indexInspection: IO[ponygirls.retrieval.MemoryRetrievalInspection] =
    IO.blocking(monitor.unit(ponygirls.retrieval.MemoryRetrievalInspection.read(rows, SearchIndex.Namespace)))
  private[blabber] val ledger = new MemoryManifestLedger(SearchIndex.Namespace, new MemoryManifestLedger.Rows)
  private def indexOf(profile: Option[RetrievalProfile]): MemoryRetrieval =
    new MemoryRetrieval(SearchIndex.Namespace, profile, window, Some(allowance(accounts)), rows, () => clock.instant())
  private val unprofiledIndex = indexOf(None)
  /** The same storage, its chat store and its index handle bound to `profile`; the rows, the accounts and the ledger
    * are this storage's. A profile the index refuses fails here and leaves nothing. This storage itself stays the one
    * without a profile, with no index for a worker. */
  private[storage] def profiled(profile: RetrievalProfile): BlabberStorage = {
    val current = indexOf(Some(profile))
    val bound = store.over(current)
    val outer = this
    new BlabberStorage {
      val chat: ChatStore = bound
      val background: ChatStore = bound
      def accounts: AccountStorage = outer.accounts
      def declared(check: (DeclaredIdRecords, BlabberAuth) => Unit): DeclaredInstallation[BlabberAuth] = outer.declared(check)
      def declaredIds: IO[Map[String, Boolean]] = outer.declaredIds
      val index: Option[RetrievalStore] = Some(guarded(current))
      def models: Option[ModelMeasurements] = outer.models
      def migrate: IO[Unit] = outer.migrate
    }
  }
  private def guarded(current: MemoryRetrieval): RetrievalStore = new RetrievalStore {
    def namespace: String = current.namespace
    def controlsIndexing: Boolean = current.controlsIndexing
    def unit[A](work: RetrievalUnit => A): IO[A] = IO.blocking(monitor.unit(current.unit(work)))
    def read[A](work: RetrievalReads => A): IO[A] = IO.blocking(monitor.unit(current.read(work)))
    def claim(leaseSeconds: Int, now: Instant): IO[Option[WorkClaim]] = unit(_.claim(leaseSeconds, now))
    def failureCode(error: Throwable): Option[String] = StorageFailure.code(error)
  }
  val index: Option[RetrievalStore] = None
  /** Nothing in memory keeps the models' readings. */
  val models: Option[ModelMeasurements] = None
  val migrate: IO[Unit] = IO.unit

  /** The record in the unit that is running, which holds the lock. */
  private object records extends DeclaredIdRecords {
    private def now: Map[String, Boolean] = {
      if (!monitor.held) throw new IllegalStateException("the record of declared ids was read by a caller that does not hold the storage's monitor")
      written.getOrElse(declaredRecord)
    }
    def recorded: Map[String, Boolean] = now
    def install(id: String): Unit = {
      if (now.contains(id)) throw new IllegalStateException("memory store invariant: a declared id is recorded once")
      written = Some(now.updated(id, false))
    }
    /** An id the record does not hold is named in vain, as the table's `UPDATE` changes no row. */
    def reinstate(id: String): Unit = if (now.contains(id)) written = Some(now.updated(id, false))
    def remove(id: String): Unit = if (now.contains(id)) written = Some(now.updated(id, true))
    def ownsChatData(id: String): Boolean = store.owns(id)
  }
  def declared(check: (DeclaredIdRecords, BlabberAuth) => Unit): DeclaredInstallation[BlabberAuth] = accounts.checked[BlabberAuth](s => check(records, s))
  def declaredIds: IO[Map[String, Boolean]] = IO.blocking(monitor.unit(declaredRecord))
}

object MemoryBlabberStorage {
  /** The composition in which an account's messages are found while `indexed` says so, at one epoch of its preference. */
  def indexing(clock: Clock, indexed: String => Boolean, standing: Standing): MemoryBlabberStorage =
    new MemoryBlabberStorage(clock, _ => new IndexingAllowance {
      def allows(owner: String): Boolean = indexed(owner)
      def epoch(owner: String): Long = 0L
    }, standing, CandidatePolicy.candidatesPerLeg)

  /** The composition whose index is controlled by the accounts' indexing preferences under `indexing`. */
  def preferring(clock: Clock, standing: Standing, indexing: IndexingPolicy): MemoryBlabberStorage = preferring(clock, standing, indexing, CandidatePolicy.candidatesPerLeg)
  /** The same with the candidate window `window` for a leg of a semantic or hybrid query. */
  def preferring(clock: Clock, standing: Standing, indexing: IndexingPolicy, window: Int): MemoryBlabberStorage =
    new MemoryBlabberStorage(clock, accounts => new IndexingAllowance {
      def allows(owner: String): Boolean = accounts.preference(IndexingService.Blabber, owner).enabled(indexing)
      def epoch(owner: String): Long = accounts.preference(IndexingService.Blabber, owner).epoch
    }, standing, window)

  /** The composition as a server selects it (`storage: memory`): an account's messages are found while its indexing
    * preference, under the configured `indexing` policy, enables them, as the other stores' account-controlled index
    * has it. `saved` is the in-memory ledger's last adoption, and `profiled` records in it and gives the index its
    * profile. */
  def opening(clock: Clock, standing: Standing, policy: ProjectionPolicy, indexing: IndexingPolicy): StoreOpening = {
    val built = preferring(clock, standing, indexing)
    new StoreOpening {
      def unprofiled: IO[BlabberStorage] = IO.pure(built)
      def saved: IO[Option[AdoptedManifest]] = IO.blocking(built.ledger.unit(_.current))
      // The index under the profile is built, and refuses an invalid one, before the ledger is written.
      def profiled(space: EmbeddingSpace, record: ManifestLedger => Unit): IO[BlabberStorage] =
        IO.blocking { val handle = built.profiled(RetrievalProfile(space, policy.id)); built.ledger.unit(record); handle }
    }
  }
}
