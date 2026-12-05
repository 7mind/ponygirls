package manure.storage.clickhouse

/** The store's own failure where this storage refuses by its own rules: where the ports say "refused by the store's
  * own failure", and where PostgreSQL fails a statement by a key, a check or a relation that is not there, or its
  * migration ledger refuses a history. It is never a `manure.DomainError`: where a port names a refusal by a domain
  * code, that code is raised, as PostgreSQL's adapter raises it.
  *
  * It is thrown inside the `work` of a unit of the engine, before the unit wrote anything for the call that is
  * refused: the unit commits nothing, and nothing of it exists. It has no class of `ponygirls.storage.StorageFailure`;
  * a caller that goes by the classes takes it for an unknown outcome, which is less than is known and safe.
  *
  * One reason is told before any unit, by the question every operation of the two ports begins with
  * ([[StoreLayout.readable]]): a store that is partly there. Nothing is written or made then either.
  *
  * The other failures of this store are the engine's and pass through the storage as they are: the four classes
  * (`ponygirls.storage.StorageFailure`), the engine's own (`ponygirls.clickhouse.ClickHouseFailure`: a database
  * without the engine's log fails a unit `store-unavailable`) and those of its queue and its readers' admission.
  * The last are the shared runtime's `ponygirls.runtime.RuntimeFailure` with the codes `admission-full`,
  * `admission-timeout` and `runtime-closed`: the type and the codes by which the service's callers know a refused
  * admission on PostgreSQL as well, so the storage does not translate them. Their unit did not start, on one path
  * but for its end: an `exclusive` unit of the root commands that wrote nothing ends with a reading unit of the
  * engine ([[ClickHouseRootMigration]]), and where the readers' admission refuses that one the caller is answered
  * the refusal after its `work` has run. Only the closing read did not start then; the unit wrote nothing, nothing
  * of it exists, and what its `work` returned is dropped.
  *
  * The message is the reason's code and holds nothing of a row.
  */
final case class StoreRefusal(reason: StoreRefusal.Reason) extends RuntimeException(reason.code):
  def code: String = reason.code

object StoreRefusal:
  /** Every reason this storage refuses for, each with the sentence of the port it serves. */
  enum Reason(val code: String):
    /** The engine's tables are there and the layout of the store is not recorded: `migrate` has not laid the store
      * out, or a call of it was refused or failed after it had made the tables. `RootBindingStore.initialize`: "One
      * unit of work on a store whose schema `migrate` brought up to date"; `RootMigrationStore.exclusive`: "It
      * fails so, too, on a store that has no schema." */
    case NotLaidOut extends Reason("store-not-laid-out")
    /** The store's layout row is not this build's ([[ManureKinds.LayoutVersion]]). `RootBindingStore.migrate`: "A
      * store whose recorded history is not a prefix of this build's is refused by the store's own failure"; and no
      * unit of this storage that reads the layout goes on over rows another layout wrote. So is a store whose search
      * index holds more jobs of its layout before the queue than the start's one unit of the binding lays out
      * ([[ClickHouseStartup]]): no build of this storage wrote them. */
    case OtherLayout extends Reason("store-layout-unknown")
    /** `RootMigrationUnit.begin`: "Refused by the store's own failure when the store has a receipt already, whatever
      * its plan and state". */
    case ReceiptExists extends Reason("receipt-exists")
    /** `RootMigrationUnit.begin`: refused by the store's own failure "when the plan is larger than a receipt may
      * be". */
    case ReceiptTooLarge extends Reason("receipt-too-large")
    /** `RootMigrationUnit.finish`: "in a store that never had a receipt the second is refused by the store's own
      * failure instead". */
    case ReceiptAbsent extends Reason("receipt-absent")
    /** A store that is laid out has no number for itself, or its row holds none: `migrate` writes the number with
      * the layout and nothing changes it, and `migrate` refuses such a store as every unit of the root commands
      * does, and draws no other number for it. `RootMigrationView`: "the name and the number the store has for
      * itself. They stay the same for as long as the store exists"; a store that cannot name itself fails as the
      * store. */
    case IdentityInvalid extends Reason("store-identity-invalid")
    /** The database holds the engine's log, the table `control`, and not the engine's other table, `incarnation`: a
      * state that no statement of the engine or of this storage leaves (a table was dropped, or restored apart from
      * the other). The log may hold a binding and a receipt that no unit of the engine can read, so no operation of
      * the two ports answers for such a store, least of all that it is empty, and none makes the missing table: an
      * operator repairs it. `RootBindingStore.observe` is "valid on a store that has no schema yet", which this is
      * not; `RootBindingStore.migrate`: "After a call that was refused every reader finds what it found before";
      * `RootMigrationStore`: "A failure of the store itself is raised as the store's own failure." */
    case PartlyThere extends Reason("store-partly-there")
    /** The two rows of the store that say which payload root it belongs to, the binding's and the receipt's of a
      * root-identity migration, are not what the start of this process accepted: a migration began or ended since,
      * or the binding was replaced. It is the fence of a store that shows no connected client. `RootMigrationStore`:
      * "once a receipt exists, no unit of work that may write, of [[manure.Metadata]] or of [[manure.SearchStore]],
      * takes effect for a process whose start observed the store without that receipt; such a unit fails
      * `root-binding-changed`, and its process ends." The unit wrote nothing. A start's unit of the binding fails so
      * as well where the receipt is no longer the one that start observed: the start ends, and the next one
      * observes anew. */
    case RootBindingChanged extends Reason("root-binding-changed")
