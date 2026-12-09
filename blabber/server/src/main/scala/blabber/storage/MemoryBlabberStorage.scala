package blabber.storage

import blabber.auth.{BlabberAuth, DeclaredIdRecords, Standing}
import cats.effect.IO
import java.time.Clock
import ponygirls.auth.{DeclaredInstallation, IndexingPolicy, IndexingService, MemoryAccountStorage, MemoryMonitor}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingSpace, ManifestLedger, RetrievalStore}

/** The hand-written in-memory [[BlabberStorage]]: the in-memory chat store, the shared module's in-memory account
  * storage and the record of declared ids as one store. Tests and local experiments only: nothing survives the process,
  * and production wiring never names it. Its index is the chat store's own, by words ([[MemorySearchIndex]]): it has no
  * embedding profile, so there is nothing for a worker, and there is no layout to bring anywhere.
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
  * `clock` stamps what the account storage creates. `indexedBy`: whether an account's messages are found now
  * ([[MemoryChatStore]]), given the composition's account storage. `standing`: the rule by which a chat unit judges its caller. */
final class MemoryBlabberStorage(clock: Clock, indexedBy: MemoryAccountStorage => String => Boolean, standing: Standing) extends BlabberStorage {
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
  private val store = new MemoryChatStore(monitor, owner => indexedBy(accounts)(owner), captured => judgement.of(captured))
  val accounts: MemoryAccountStorage =
    new MemoryAccountStorage(clock, fingerprints => username => fingerprints.retained(username) || store.owns(username), monitor)
  /** The rule over the account rows as a holder of the lock reads them. */
  private val judgement = standing.in(accounts.held)
  val chat: ChatStore = store
  /** The one store: nothing in memory separates capacity. */
  val background: ChatStore = store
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
  /** The composition as a server selects it (`storage: memory`): an account's messages are found while its indexing
    * preference, under the configured `indexing` policy, enables them, as the other stores' account-controlled index
    * has it. */
  def opening(clock: Clock, standing: Standing, indexing: IndexingPolicy): StoreOpening = {
    val built = new MemoryBlabberStorage(clock, accounts => owner => accounts.preference(IndexingService.Blabber, owner).enabled(indexing), standing)
    new StoreOpening {
      def unprofiled: IO[BlabberStorage] = IO.pure(built)
      def saved: IO[Option[AdoptedManifest]] = IO.pure(None)
      def profiled(space: EmbeddingSpace, record: ManifestLedger => Unit): IO[BlabberStorage] = IO.pure(built)
    }
  }
}
