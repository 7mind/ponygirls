package manure.storage.clickhouse

import cats.effect.IO
import java.util.concurrent.atomic.AtomicReference
import manure.{RootBindingStore,RootBindingUnit,RootOwnershipState}
import manure.storage.RootLease
import ponygirls.auth.clickhouse.ClickHouseAccounts
import ponygirls.clickhouse.{ClickHouseEngine,Row,WriteView}
import ponygirls.retrieval.AdoptedManifest
import ponygirls.retrieval.clickhouse.{ClickHouseManifestLedger,ClickHouseRetrieval}

/** [[RootBindingStore]] of a serving storage on ClickHouse: the start-up port over the root's rows
  * ([[ClickHouseRootBinding]], whose sentences on the binding, the layout and the mark of a start hold here as they
  * are written there), with what the store's other parts need of a start and with what the start accepted, which the
  * fence of the units goes by ([[RootFence]]).
  *
  * What it adds to each operation:
  *
  *  - '''`observe`''' is that port's, and this port remembers what it found of the receipt: its plan's hash and its
  *    status, or that the store had none.
  *  - '''`migrate`''' lays out the filesystem store through that port. The store-backed writer already laid out
  *    or upgraded its store in the lease acquisition unit; here it checks that layout under the lease. Only then
  *    does it make the index's staged tables (and the payload table for store-backed files). Each statement is
  *    repeatable: an interrupted start can leave a laid-out store whose next `migrate` makes the missing tables.
  *  - '''`initialize`''' is that port's unit, the same code ([[ClickHouseRootBinding.unit]]), with three things
  *    more in it when `work` has returned, as the port says ("`work` runs first ... then the store prepares what
  *    the search index and the accounts need of it"). They run inside the entry of the root lease in which `work`
  *    ran, and the root is validated again after them, before the mark is put and the block is sent: a root that
  *    was replaced under its path while the unit prepared writes nothing. First the receipt's row is read at the
  *    unit's head: where this port observed before, it is the receipt of that observation, by its plan's hash and
  *    its status, or the unit fails `root-binding-changed` ([[StoreRefusal]]) and wrote nothing, neither a binding
  *    it adopted. A start verifies its payload root against its observation, outside the store; a root-identity
  *    migration that began or ended since is one it has not verified. Then the layout of the account kinds is
  *    recorded, or found recorded (`ClickHouseAccounts.initialize`), and the layout of the index's rows
  *    (`ClickHouseRetrieval.migrate`) and any manifest adoption: the binding, the layouts, the adoption and the
  *    mark are one block. In
  *    a store whose rows this build wrote each is one read, and nothing but the mark is written. When the unit has
  *    committed, the fence is given what the start accepted: that receipt's row; and the binding's row as `work`
  *    last saw it, read or adopted, where `work` asked for the binding at all (a start in a mode that enforces none
  *    does not, and has none compared). With store-backed files, the holder settles earlier collection deletes
  *    before returning from initialization.
  *  - '''The unit holds its caller''' (`engine.writeHolding`), where that port's own lets a cancelled caller go
  *    (`engine.write`). A start that is cancelled while its unit runs is let go only when the unit has been
  *    answered: when its block is committed and read back, when the unit has failed, or, for a commit in doubt, at
  *    the unit's deadline, where the answer is `outcome-unknown`. After the first two nothing of the start is on
  *    its way to the store when the caller goes on. After `outcome-unknown` the block may still land, or its slot
  *    be closed, while the engine resolves it: such a start is not decided for its caller by the hold, and what
  *    decides its block for the store is the mark of the next start's unit ([[ClickHouseRootBinding]], "The mark of
  *    a start"). A start that was cancelled has given the fence nothing, and a storage whose start has not ended
  *    runs no unit of work that may write.
  *
  * Failures beside that port's. A store whose account kinds or whose index another layout wrote is refused by that
  * adapter's own refusal, as PostgreSQL's adapter passes the account library's on: `ponygirls.auth.AccountFailure`
  * and `ponygirls.retrieval.RetrievalError`, each `config`; the unit wrote nothing. An index without its layout's
  * row is laid out in the unit: its row is written, and jobs of the layout before the queue, fewer than the page
  * of 1 000 that one unit lays out, are given their rows of the queue. Where there are more, the index asks for
  * further units, which a start's one unit of the binding does not have: no build of this storage has written such
  * rows, each wrote the layout's row in its first start's unit, so the unit is refused `store-layout-unknown`
  * ([[StoreRefusal]]) and wrote nothing.
  *
  * Physical schema is repeatable and outside units: `migrate` makes the lexical staging tables, and a profiled
  * opening can make its dimension's vector table before the binding unit. A refusal of that unit may leave an
  * empty table; it leaves no adoption, layout change or open index from the refused unit.
  *
  * `engine`: the engine of the process. `root`: the lease of the payload root under which the service's units run.
  * `index`: the unprofiled index, for staging tables. `opening`: the start’s profile and manifest decision.
  * `fence`: what the units of this storage are judged by.
  */
final class ClickHouseStartup private[clickhouse] (engine: ClickHouseEngine,root: RootLease,index: ClickHouseRetrieval,
  opening: SearchOpening,fence: RootFence,session: Option[ClickHousePayloadSession]) extends RootBindingStore:
  import ManureKinds.*
  private val port = new ClickHouseRootBinding(engine,root)
  /** What this port's last observation found of the receipt: its plan's hash and its status, or that there was
    * none. Nothing before the first observation. */
  private val observed = new AtomicReference(Option.empty[Option[(String,String)]])
  def observe(): IO[RootOwnershipState] =
    val observation = session match
      case Some(_) => port.observe()
      case None => ClickHouseRootBinding.observe(engine,Some(root),ClickHousePayloadLease.requireFilesystem)
    observation.flatTap(state => IO(observed.set(Some(state.migration.map(found => (found.plan.sha256,found.status))))))
  def migrate(): IO[Unit] =
    val migrated = session match
      case None => port.migrate(ClickHousePayloadLease.requireFilesystem)
      case Some(value) => value.reading { view =>
        StoreLayout.payloadLaidOut(view.get(Layout,LayoutKey),throw StoreRefusal(StoreRefusal.Reason.NotLaidOut))
      }
    val tables = index.tables ++ session.toList.map(_ => ClickHousePayloads.Table)
    migrated *> engine.createTables(tables)
  private def checkReceipt(view: WriteView): Option[Row] =
    val receipt = view.get(Root,ReceiptKey)
    val held = receipt.map(ManureRows.receipt).map(found => (found.plan.sha256,found.status))
    if observed.get.exists(_ != held) then throw StoreRefusal(StoreRefusal.Reason.RootBindingChanged)
    receipt
  private def checkPlacement(view: WriteView): Unit = session match
    case Some(value) => value.fence(view)
    case None => ClickHousePayloadLease.requireFilesystem(view)
  /** Pre-opening preparation can still write the retrieval layout, so hold the same lease and receipt check as
    * initialize. A concurrent receipt write either precedes our check or wins the commit slot. */
  private[clickhouse] def adopted(ledger: ClickHouseManifestLedger): IO[Option[AdoptedManifest]] = engine.writeHolding { view =>
    checkPlacement(view)
    val adopted = root.run {
      checkReceipt(view)
      opening.migrate(view,index)
      ledger.current(view)
    }
    root.validate()
    adopted
  }
  def initialize(work: RootBindingUnit => Unit): IO[Unit] = IO.defer {
    val prepared = opening.pending
    val schema = if prepared.request.flatten.nonEmpty then engine.createTables(prepared.index.tables.filterNot(index.tables.contains)) else IO.unit
    schema *> port.unit(work,holding = true,payloadLayout = session.nonEmpty) { (view,binding) =>
      checkPlacement(view)
      val receipt = checkReceipt(view)
      ClickHouseAccounts.initialize(view)
      opening.prepare(view,prepared)
      RootAccepted(receipt,binding.accepted)
    }.flatMap { accepted =>
      session.fold(IO.unit)(StoreCollection.settleAtStart) *> IO {
        fence.accept(accepted)
        opening.accept(prepared)
      }
    }
  }
