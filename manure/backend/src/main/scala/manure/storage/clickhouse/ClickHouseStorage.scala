package manure.storage.clickhouse

import cats.effect.IO
import java.time.Clock
import manure.{Config,Metadata,Payloads,RootBindingStore,SearchProjection,SearchStore}
import manure.storage.RootLease
import ponygirls.auth.IndexingService
import ponygirls.auth.clickhouse.IndexingPreferenceLayout
import ponygirls.clickhouse.ClickHouseEngine
import ponygirls.retrieval.RetrievalProfile
import ponygirls.retrieval.clickhouse.{ClickHouseManifestLedger,ClickHouseRetrieval,PreferenceRows}

/** Manure's storage in one database of a ClickHouse server for a process that serves, on one engine
  * (`shared/clickhouse-runtime`): the composition point of the start-up port
  * ([[ClickHouseStartup]]) and of the units of work in which the members of `manure.Metadata` run
  * ([[ClickHouseUnits]]), which share what the process's start accepted of its payload root ([[RootFence]]). The
  * store's rows, the accounts' (`shared/service-auth-clickhouse`, kinds `account.`) and the index's
  * (`shared/retrieval-clickhouse`, kinds `retrieval.` and its staged tables) share the database's `control` table.
  * The store of the root-identity commands is not part of it: [[ClickHouseRootMigration]], over an engine of its
  * own and without a lease.
  *
  * `engine`: the engine of the process, over the store's database. `root`: the lease of the payload root, of the
  * kind the wiring picked with the store. `config`: the projection and indexing policy. `clock`: the account clock.
  */
final class ClickHouseStorage private[manure] (engine: ClickHouseEngine,root: RootLease,config: Config,clock: Clock,
  session: Option[ClickHousePayloadSession]):
  def this(engine: ClickHouseEngine,root: RootLease,config: Config,clock: Clock) = this(engine,root,config,clock,None)
  private val fence = new RootFence
  private val index = ClickHouseStorage.index(config,None)
  private val ledger = new ClickHouseManifestLedger(index.namespace)
  private val opening = new SearchOpening(config,ledger)
  private val projection = new SearchProjection(config)
  private[clickhouse] val units: ClickHouseUnits = new ClickHouseUnits(engine,root,fence,clock,session)
  private val startup = new ClickHouseStartup(engine,root,index,opening,fence,session)
  private[manure] lazy val payloads: Payloads = new ClickHousePayloads(
    session.getOrElse(throw new IllegalStateException("no store payload session")),config.limits)
  private val searchStore = new ClickHouseSearch(engine,units,index,startup.adopted(ledger),opening,projection)
  val metadata: Metadata = new ClickHouseMetadata(units,projection,searchStore.writing)
  val search: SearchStore = searchStore
  val binding: RootBindingStore = startup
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
  private[clickhouse] val Namespace = "manure"
