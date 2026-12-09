package manure

import cats.effect.IO

/** The store as start-up binds it to a payload root: a port beside [[Metadata]] and [[SearchStore]], over the same
  * store.
  *
  * A store holds at most one binding, the identity of the payload root its artifacts belong to ([[RootBinding]], kept
  * byte for byte). This port writes a binding only into a store that has none and never replaces one: no operation of
  * it changes or removes a stored binding. The one change a stored binding can undergo is
  * [[RootMigrationUnit.finish]], the explicit root-identity migration.
  *
  * Start-up uses the port in this order, and the order is the caller's to keep: `observe` first, before anything is
  * written through this port; then, outside the store, the verification of the payload root against that observation
  * ([[RootOwnership.verify]], the imported payload's inventory); only then `migrate` and `initialize`. `observe` and
  * `initialize` run under the validated root lease of the service, as the units of work of [[Metadata]] do; `migrate`
  * does not, and start-up validates the lease immediately before it.
  *
  * The three operations are three units of work. Nothing makes them one: a failure of `initialize` leaves the schema
  * that `migrate` brought up to date, and what `observe` returned may have changed when `initialize` runs. When the
  * effect of `migrate` or of `initialize` succeeds, what it did is committed. A failure of the store itself is raised
  * as the store's own failure; a refusal carries a [[DomainError]] code. Of the store's own failures the classes of
  * [[Metadata]] hold here: after `unit-too-long`, `unit-too-large` and `conflict-with-writer` nothing of the unit
  * exists, and any other leaves the outcome unknown, the whole unit or nothing (`outcome-unknown` where the store
  * knows it could not tell). A start that meets one ends with the stage and the failure's code, and the next start
  * finds what the unit left.
  */
trait RootBindingStore:
  /** What the store says about its payload root now. It changes nothing and is valid on a store that has no schema
    * yet, where it finds no destination, no binding, no artifact and no receipt. Each of the four is read as it is
    * committed when it is read; they are not promised to belong to one instant.
    *
    * Refused: `migration-required` when the store carries the state of an offline import without exactly one
    * destination record, or more than one binding; `root-binding-invalid` when the stored binding is no binding;
    * `migration-receipt-invalid` when the store cannot vouch that its migration receipt is unchanged, or the receipt
    * is not the plan it names (a stored plan that does not decode at all fails as its decoding fails).
    */
  def observe(): IO[RootOwnershipState]
  /** Schema only: brings the store's layout to the version this build expects. It binds nothing: it writes no
    * binding, and it creates and removes no artifact, whatever the store holds. It may be repeated.
    *
    * A store whose recorded history is not a prefix of this build's is refused by the store's own failure. After a
    * call that was refused every reader finds what it found before, and the store counts as laid out as it was; a
    * store may keep what the call had prepared. A call that failed by the store itself took effect as a whole or as
    * a refused call leaves the store, and the next call finds which. Of calls made at once one takes effect; another
    * takes effect after it, or fails `conflict-with-writer` and, made again, finds the work done. (PostgreSQL: one
    * transaction of the migration ledger under its advisory lock, so a refused call leaves nothing and a second call
    * waits.)
    */
  def migrate(): IO[Unit]
  /** One unit of work on a store whose schema `migrate` brought up to date: `work` runs first, on the binding as this
    * unit sees it, then the store prepares what the search index and the accounts need of it. For the index that is
    * what a start told the search side to open it under ([[SearchStore.opening]]): the start's decision about its
    * embedding manifest is recorded and the index opened under that manifest's profile. All of it takes effect
    * together when the effect succeeds, or not at all: a failure of `work` leaves the store without the binding it
    * adopted, without that record and without that preparation. `work` is synchronous and its argument is not used
    * after it returns. A store whose schema changes are not transactional may keep an empty table it prepared for
    * the profile: it holds no row, is no part of what the ports show, and the next start reuses it.
    *
    * With a `work` that adopts nothing this is schema-only as well: the `migrate` command calls it after
    * schema migration and offline index maintenance, and never adopts a payload root.
    */
  def initialize(work: RootBindingUnit => Unit): IO[Unit]

/** The binding inside the unit of work of [[RootBindingStore.initialize]]. */
trait RootBindingUnit:
  /** Stores `binding` as the store's binding if the store has none; if it has one, changes nothing and does not say
    * so. Of two units of work that adopt at once at most one stores its binding; the other sees the stored one
    * through [[stored]], or fails `conflict-with-writer` and, started again, sees it. The caller decides by comparing
    * [[stored]] with what it adopted. */
  def adopt(binding: RootBinding): Unit
  /** The store's binding as this unit of work sees it, byte for byte as it was stored; none in a store that has
    * none. */
  def stored: Option[Array[Byte]]

/** The receipt of a root-identity migration as a store holds it: the plan it was begun with, and whether the plan is
  * `pending` or `applied`. */
final case class StoredRootMigration(plan: RootMigrationPlan,status: String)
object StoredRootMigration:
  val Pending: String = "pending"
  val Applied: String = "applied"

/** A store as one unit of work of [[RootMigrationStore]] found it. `database` is what identifies the store to a
  * migration plan: the address and the account it was reached by, as configured, and the name and the number the
  * store has for itself. They stay the same for as long as the store exists, and two stores created apart from each
  * other differ in them; a physical copy of a store carries its name and number with it. A plan records them, so
  * that a plan made for one store is stale on a store created apart from it. */
final case class RootMigrationView(database: RootMigrationDatabase,binding: RootBinding,
  destination: Option[ImportedDestination],migration: Option[StoredRootMigration])

/** The store as the root-identity migration commands use it (`plan-root-identity`, `migrate-root-identity`): one
  * binding and at most one migration receipt, which together move a store from a physical binding to a portable one.
  *
  * Every unit of work of this port begins with the same reads, in this order. First the store's guard against
  * another client, of which a store has one of two.
  *
  *  - A store that shows who is connected refuses while it shows another client: `migration-active-clients`. That
  *    is one sample by the store, of the clients it lets the account of this command see; a store may show an
  *    account only its own clients. It refuses a client that is connected at that moment and visible; it keeps
  *    nobody out afterwards, between two units or of an account it does not show. PostgreSQL and the in-memory
  *    store keep this one.
  *  - A store that cannot show who is connected fences instead: once a receipt exists, no unit of work that may
  *    write, of [[Metadata]] or of [[SearchStore]], takes effect for a process whose start observed the store without
  *    that receipt; such a unit fails `root-binding-changed`, and its process ends. No store of this kind is built
  *    yet.
  *
  * Excluding every other writer for the whole command is the operator's, and the physical claim on the payload
  * root, which the command holds from before its first unit of work until after its last, excludes another process
  * of this service on the same root and kernel. Then the store must have a binding:
  * `migration-required` otherwise, also for a store without a schema. The view is what these reads and those of the
  * destination record and of the receipt found; the two are refused as [[RootBindingStore.observe]] refuses them.
  *
  * A store has at most one receipt, for ever: it is created `pending` by [[RootMigrationUnit.begin]], becomes
  * `applied` in [[RootMigrationUnit.finish]], and nothing else about it ever changes; this port has no operation that
  * replaces or removes one. Where the store keeps a guard of its own over that, a guard that is missing or altered
  * refuses every unit of work of this port (`migration-receipt-invalid`) and is never repaired; a store without one
  * keeps the receipt by nothing but the rules of its adapter, which has no other write of it.
  *
  * A unit of work is atomic: what it wrote is committed when its effect succeeds, and none of it when `work` throws.
  * `work` is synchronous and its argument is not used after it returns. A failure of the store itself is raised as
  * the store's own failure. After `unit-too-long`, `unit-too-large` and `conflict-with-writer`
  * (`ponygirls.storage.StorageFailure`) nothing of the unit exists; after any other the outcome is unknown, the whole
  * unit or nothing (`outcome-unknown` where the store knows it could not tell), as when the failure is the commit's.
  * In every case the command is replayed with the same plan, which every state a unit can have left accepts.
  */
trait RootMigrationStore:
  /** A unit of work that cannot write and sees one state of the store: every part of the view is the store as it was
    * at the unit's first read. */
  def snapshot[A](work: RootMigrationView => A): IO[A]
  /** A unit of work that cannot write. Each part of the view is read as it is committed when it is read: the parts
    * are not promised to belong to one instant. */
  def read[A](work: RootMigrationView => A): IO[A]
  /** A unit of work that changes the binding and the receipt alone: no change that another unit of work makes to
    * either takes effect between this unit's first read and its end. Of two such units one takes effect after the
    * other and sees what it committed, or one fails `conflict-with-writer` and nothing of it exists. A store that
    * excludes by waiting bounds the wait: a unit that waits longer fails with the store's own failure, as this one
    * does when it cannot get the binding in that time. It fails so, too, on a store that has no schema.
    * (PostgreSQL holds the binding's table exclusively for the unit, so that another unit's read of the binding
    * waits as well; no store promises that.) */
  def exclusive[A](work: RootMigrationUnit => A): IO[A]

/** One exclusive unit of work of [[RootMigrationStore]]. */
trait RootMigrationUnit:
  /** The store as this unit of work found it when it began, read once, at the unit's first read. */
  def view: RootMigrationView
  /** Creates the receipt of `plan`, `pending`, with the plan's own bytes and hash; the binding stays as it is. Refused
    * by the store's own failure when the store has a receipt already, whatever its plan and state, or when the plan
    * is larger than a receipt may be ([[RootMigrationPlan.MaximumBytes]]). */
  def begin(plan: RootMigrationPlan): Unit
  /** Replaces the binding by `plan.portable` and marks the receipt `applied`, both in this unit of work, so that no
    * other unit of work sees one without the other. Each is a compare-and-set: `migration-plan-stale` unless the
    * stored binding is `plan.legacy` byte for byte, then `migration-receipt-invalid` unless the receipt is the
    * `pending` one of this plan; in a store that never had a receipt the second is refused by the store's own
    * failure instead. `work` must let a refusal through, which ends the unit without effect: what the unit holds
    * after a refusal that `work` kept to itself is not defined. */
  def finish(plan: RootMigrationPlan): Unit
