package manure.storage.clickhouse

import cats.effect.IO
import java.time.Clock
import manure.{Config,RootBindingStore}
import manure.storage.RootLease
import ponygirls.auth.IndexingService
import ponygirls.auth.clickhouse.IndexingPreferenceLayout
import ponygirls.clickhouse.ClickHouseEngine
import ponygirls.retrieval.RetrievalProfile
import ponygirls.retrieval.clickhouse.{ClickHouseRetrieval,PreferenceRows}

/** Manure's storage in one database of a ClickHouse server for a process that serves, on one engine
  * (`shared/clickhouse-runtime`), as far as it is built: the composition point of the start-up port
  * ([[ClickHouseStartup]]) and of the units of work in which the members of `manure.Metadata` run
  * ([[ClickHouseUnits]]), which share what the process's start accepted of its payload root ([[RootFence]]). The
  * store's rows, the accounts' (`shared/service-auth-clickhouse`, kinds `account.`) and the index's
  * (`shared/retrieval-clickhouse`, kinds `retrieval.` and its staged tables) share the database's `control` table.
  * The store of the root-identity commands is not part of it: [[ClickHouseRootMigration]], over an engine of its
  * own and without a lease.
  *
  * Nothing extends `manure.Metadata` yet, and no configuration selects this storage: the port's members come as
  * views of the units, by groups of members, with the slices that build them. Of them the accounts are built
  * (`accounts` of [[WritingUnit]] and of [[ReadingUnit]]).
  *
  * `engine`: the engine of the process, over the store's database. `root`: the lease of the payload root, of the
  * kind the wiring picked with the store: every unit of work runs under it. `index`: the retrieval index of the store
  * ([[ClickHouseStorage.index]]). `clock`: the clock of the account storage of the units ([[ClickHouseUnits]]).
  */
final class ClickHouseStorage(engine: ClickHouseEngine,root: RootLease,index: ClickHouseRetrieval,clock: Clock):
  private val fence = new RootFence
  /** The store as start-up binds it to a payload root. A start's unit of the binding gives the fence what that
    * start accepted, and from then on the units that may write are judged by it. */
  val binding: RootBindingStore = new ClickHouseStartup(engine,root,index,fence)
  private[clickhouse] val units: ClickHouseUnits = new ClickHouseUnits(engine,root,fence,clock)
  /** Ends once a unit of work that may write was refused by the fence (`root-binding-changed`), and not before: the
    * store belongs to another binding than this process started on, and the process is to end, as on the engine's
    * fault (`ClickHouseEngine.faulted`). Nothing here ends it: a service races this with its serving. */
  def fenced: IO[Unit] = fence.refused
object ClickHouseStorage:
  /** The retrieval index of Manure's artifacts on this store: the namespace that PostgreSQL's index has, the
    * embedding profile its caller gives (`profile`: a start decides the profile of an index, with the manifest of
    * its embedding service, and a configuration names none; None is an index without one), and account-controlled
    * by the indexing preferences that the account adapter writes for Manure (`config`'s policy gives the default of
    * an account that has made no choice). */
  def index(config: Config,profile: Option[RetrievalProfile]): ClickHouseRetrieval =
    new ClickHouseRetrieval(Namespace,profile,ClickHouseRetrieval.CandidatesPerLeg,Some(
      PreferenceRows(IndexingPreferenceLayout.Kind,IndexingPreferenceLayout.prefix(IndexingService.Manure),IndexingPreferenceLayout.key,
        IndexingPreferenceLayout.Enabled,IndexingPreferenceLayout.Epoch,config.indexingPolicy.defaultEnabled)))
  /** The index's namespace, as on PostgreSQL. */
  private val Namespace = "manure"
