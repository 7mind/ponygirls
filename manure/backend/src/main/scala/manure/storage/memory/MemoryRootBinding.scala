package manure.storage.memory

import cats.effect.{IO,Resource}
import manure.*
import manure.storage.RootLease

/** A refusal by the in-memory store where PostgreSQL fails a statement (a relation that does not exist, a key or a
  * check violated): the store's own failure, never a domain code. */
final class MemoryStoreFailure(reason: String) extends RuntimeException(reason)

/** One unit of work on what a [[MemoryStore]] holds about its payload root. `clients` are the clients connected when
  * the unit began. */
private[manure] final class MemoryRootUnit(initial: MemoryRootState,emptyArtifacts: Boolean,val clients: Set[AnyRef]) extends RootBindingUnit:
  var state: MemoryRootState = initial
  def observation: RootOwnershipState =
    RootOwnershipState(state.destination,state.binding.map(bytes => RootBinding.decode(bytes.toArray)),emptyArtifacts,state.receipt)
  def adopt(binding: RootBinding): Unit =
    if state.binding.isEmpty then state = state.copy(binding=Some(binding.bytes.toVector))
  def stored: Option[Array[Byte]] = state.binding.map(_.toArray)

/** [[RootBindingStore]] over one [[MemoryStore]]. It is strict where PostgreSQL refuses: the store
  * holds one binding, which `adopt` writes only into a store that has none; `initialize` is refused before `migrate`
  * brought the schema up; a unit of work that throws leaves nothing. As on PostgreSQL, the unit of `initialize` is
  * also the one in which `search`, the search side of the same start, records the start's decision about its
  * embedding manifest and opens its index, after `work`: the binding, the record and the opening are kept together or
  * not at all. The binding proves ownership only within this in-process store; a new process cannot rely on it.
  *
  * Where it cannot equal PostgreSQL:
  *  - One unit of work runs at a time, of any port, so `observe` returns one state and two adoptions never meet.
  *  - The schema is one flag: there are no versions, no recorded history that could mismatch, and nothing of the
  *    accounts to prepare; of the search index there is the record and the opening, and no table.
  *  - The store cannot be in PostgreSQL's half-states: the state of an offline import without its destination record,
  *    two bindings, a receipt that is not the plan it names or whose guard is gone.
  *  - A refusal that is PostgreSQL's own (an SQLSTATE) is a [[MemoryStoreFailure]].
  */
final class MemoryRootBinding(store: MemoryStore,root: RootLease,search: MemoryMetadata) extends RootBindingStore:
  def observe(): IO[RootOwnershipState] = IO.blocking(store.rootUnit(Some(root))(_.observation))
  def migrate(): IO[Unit] = IO.blocking(store.rootUnit(None)(unit => unit.state = unit.state.copy(schema=true)))
  def initialize(work: RootBindingUnit => Unit): IO[Unit] = IO.blocking(store.rootUnit(Some(root)) { unit =>
    if !unit.state.schema then throw new MemoryStoreFailure("the store has no schema")
    // One unit with the ledger of manifests: when `work` or the record throws, neither the binding nor an adoption is kept.
    store.manifests { ledger => work(unit); search.initialize(ledger) }
  })

/** [[RootMigrationStore]] over one [[MemoryStore]], for tests only, as the client `self` of it and for the address and
  * account `config` names. It is strict where PostgreSQL refuses: a unit of work beside any other client, a store
  * without a binding, a second receipt, a plan too large for a receipt, a `finish` in a store that never had a
  * receipt, a binding or a receipt that is not what `finish` expects; and a receipt changes only from `pending` to
  * `applied`, in `finish`.
  *
  * Where it cannot equal PostgreSQL:
  *  - It sees every client of the store (a started in-memory service for as long as it runs, each command, each
  *    client a suite opens). PostgreSQL shows a role only its own sessions, and a service is a client there while its
  *    pool holds a connection.
  *  - One unit of work runs at a time, so `read` sees one state as `snapshot` does, and nothing waits for the binding
  *    or fails by a lock timeout.
  *  - The store's identity is the configured address and account with a name and a number the store gives itself, and
  *    a store cannot be copied.
  *  - The receipt has no guard beside it that could be disabled, and no row whose stored columns could disagree.
  */
final class MemoryRootMigration(store: MemoryStore,config: Config,self: AnyRef) extends RootMigrationStore:
  private def view(unit: MemoryRootUnit): RootMigrationView =
    Require(unit.clients.forall(_ eq self),"migration-active-clients")
    val binding = unit.state.binding.getOrElse(throw DomainError("migration-required"))
    RootMigrationView(RootMigrationDatabase(config.database.jdbcUrl,config.database.user,store.name,store.number),
      RootBinding.decode(binding.toArray),unit.state.destination,unit.state.receipt)
  def snapshot[A](work: RootMigrationView => A): IO[A] = IO.blocking(store.rootUnit(None)(unit => work(view(unit))))
  def read[A](work: RootMigrationView => A): IO[A] = snapshot(work)
  def exclusive[A](work: RootMigrationUnit => A): IO[A] = IO.blocking(store.rootUnit(None) { unit =>
    if !unit.state.schema then throw new MemoryStoreFailure("the store has no schema")
    val found = view(unit)
    work(new RootMigrationUnit:
      val view: RootMigrationView = found
      def begin(plan: RootMigrationPlan): Unit =
        if unit.state.receipt.nonEmpty then throw new MemoryStoreFailure("the store has a receipt")
        if plan.bytes.length > RootMigrationPlan.MaximumBytes then throw new MemoryStoreFailure("the plan is too large for a receipt")
        unit.state = unit.state.copy(receipt=Some(StoredRootMigration(plan,StoredRootMigration.Pending)))
      def finish(plan: RootMigrationPlan): Unit =
        Require(unit.state.binding.contains(plan.legacy.bytes.toVector),"migration-plan-stale")
        if unit.state.receipt.isEmpty then throw new MemoryStoreFailure("the store never had a receipt")
        Require(unit.state.receipt.exists(receipt => receipt.plan.sha256 == plan.sha256 && receipt.status == StoredRootMigration.Pending),"migration-receipt-invalid")
        unit.state = unit.state.copy(binding=Some(plan.portable.bytes.toVector),
          receipt=unit.state.receipt.map(_.copy(status=StoredRootMigration.Applied)))
    )
  })
object MemoryRootMigration:
  /** The store of the root-identity commands: a client of the store from its acquisition to its release. */
  def resource(store: MemoryStore,config: Config): Resource[IO,RootMigrationStore] =
    store.client.map(self => new MemoryRootMigration(store,config,self))
