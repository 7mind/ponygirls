package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.{Check, Config, DomainError, EmbeddingResolution, IndexProfileCatalog, NativeStoreSettings, SearchPolicy, SearchUnits, SessionProjection}
import chronicle.storage.clickhouse.ClickHouseDeclaredBootstrap.Witness
import chronicle.storage.transfer.Manifest.Bounds
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseClient, ClickHouseFailure, CollectionNotPermitted, EngineConfig, HttpWire, ReadView, RuntimeInventory}
import ponygirls.retrieval.{Adoption, EmbeddingSpace, RetrievalLayout, RetrievalProfile}
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import scala.util.control.NonFatal

/** What the selected launcher does with a completed Store import: the observation that selects it, the serving start and
  * the strict commands. It owns no engine, no probe and no root between them: each continuation of the one observation
  * acquires its own (the checked start's own acquisition, which reads the completion again before anything is lent).
  *
  * '''One observation, one route.''' The declared probe classifies the database once; where its standing is a completed
  * import (`Transfer(_, Complete)`, on the ordinary route or on the retained-width route alike) the launcher continues
  * THAT observation here: the checked start's probe reads the completion and the strict commands' occurrence in one
  * snapshot ([[ClickHouseImportedStoreStart.probing]]), and is bound to the database the declared probe saw (its name and
  * native identity). Nothing is probed again by exception, no refusal is retried on another route and nothing is kept
  * live: a refusal is typed by its reason ([[ClickHouseSelectedFailures.importing]]).
  *
  * '''Serving.''' The checked start lends one native handle that has written nothing. Every serving, the first or a later one,
  * then runs the one serving writer ([[ClickHouseImportedQueue.serving]]): namespaces that the import left unbound are bound,
  * only if each is proved empty, and the job queue is repaired as an ordinary start repairs it (a job that a newer revision
  * superseded ends and its claim is rejected; the unfinished heads get their missing waiting time and class), in one unit and
  * only when there is something to do. No owner mutation is replayed and nothing is adopted.
  *
  * '''Strict commands''' reopen on the same checked start and never bind. A transferred directory (a Files
  * reservation, a hand-off, a file root) is refused by the observation: no disk is opened here.
  *
  * '''Reads''' (the engine reads the remainder of a key prefix and whole granules; a `LIMIT` bounds nothing, the prefix does):
  *  - the observation: the completion's (`ClickHouseImportedStoreEvidence.facts`, its prefixes are stated there) and, in the
  *    same snapshot, the ledger's namespace prefix, newest row, reversed, and the exact key of that entry, and the newest
  *    space-change row (`SpaceChangeRow.latest`, one row);
  *  - the serving writer and the strict commands' acquisition: that completion again (`confirm`, the same reads),
  *    and `ClickHouseImportedStoreEvidence.bindings`: the two rule rows by point key and, for a namespace without its rule,
  *    one range of one row for each kind of the index but its rule row and its admission facts, under the prefix of that
  *    namespace's key (the key of its layout row and the beginning of every key of the namespace);
  *  - a command's own units bind the occurrence with the root row by point key (`ClickHouseFileRows.archiveRoot`). */
private[clickhouse] object ClickHouseSelectedImported {
  /** The bounds the import's run was made under: the transfer command's. A run under others is refused as a declaration. */
  val RunBounds: Bounds = Bounds.Production

  /** The completed import as the one observation read it, with the strict commands' occurrence read in its snapshot. */
  final class Observed(val probe: ClickHouseImportedStoreStart.Probe, val strict: ClickHouseStrictSearchCommands.Occurrence)

  /** The continuation of the declared probe's `witness` (a completed import) in the placement that was asked for. The
    * database is the one that probe saw, by name and by native identity: another is a change after the observation.
    *
    * A store that is started is bound once (the first serving binding), and a bound store is observed again at every start
    * by `ClickHouseCollectionInventory.observing`, which refuses a registered width whose Manifest tables are not among the
    * tables of the database (its lines 98 and 99; `ManifestCollectionTables.in` answers the Manifest tables that exist). A
    * completed import whose registry holds such a width would be served once and refused at every later start, so it is
    * refused here, before any write ([[ClickHouseSelectedFailures.widths]]): from the registry's spaces, read in the same
    * snapshot as the completion (kind Space, whole, pages of `Users.PageRows`), and the tables of the database
    * (`RuntimeInventory.catalog`, the names only). */
  def observe(settings: EngineConfig, catalog: IndexProfileCatalog, placement: NativeStoreSettings.Placement, witness: Witness): IO[Observed] =
    ClickHouseImportedStoreStart.probing(settings)(view => ClickHouseStrictSearchCommands.occurrence(view) -> spaces(view))
      .adaptError { case NonFatal(error) => ClickHouseSelectedFailures.importing(error) }
      .flatMap { (probe, read) =>
        val (strict, registered) = read
        val facts = probe.occurrence.facts
        tables(settings).adaptError { case NonFatal(error) if !error.isInstanceOf[DomainError] => ClickHouseSelectedFailures.importing(error) }.flatMap { (database, names) =>
          IO {
            if (facts.database != witness.database || facts.identity != witness.identity || database != facts.identity)
              throw ClickHouseSelectedFailures.refusal(ClickHouseDeclaredBootstrap.Reason.Moved)
            // A Store import is started in the store; a disk is the placement of another archive.
            if (placement != NativeStoreSettings.Placement.InStore) throw ClickHouseSelectedFailures.refusal(ClickHouseDeclaredBootstrap.Reason.Placement)
            if (!covered(catalog, registered, names)) throw ClickHouseSelectedFailures.widths
            new Observed(probe, strict)
          }
        }
      }

  /** The registry's spaces: kind Space, whole, in pages (the inventory's own read). A row that its codec rejects is damage. */
  private[clickhouse] def spaces(view: ReadView): Vector[EmbeddingSpace] =
    ClickHouseDeclaredBootstrap.decoded(Users.rest(view, ChronicleKinds.Space, view.range(ChronicleKinds.Space.page()(None, Users.PageRows))).map(SpaceRow.checked))
      .getOrElse(throw ClickHouseImportedStoreStart.Refused(ClickHouseImportedStoreStart.Reason.Registry, "a space row"))

  /** The tables of the database: its native identity and the names. A refusal of what cannot be read is typed as the
    * ordinary archive's. */
  private[clickhouse] def tables(settings: EngineConfig): IO[(UUID, Set[String])] =
    Resource.fromAutoCloseable(IO.blocking(HttpWire(settings.endpoint, settings.connectTimeout, settings.maxAnswerBytes))).use { wire =>
      IO.blocking {
        val client = new ClickHouseClient(wire, settings.endpoint.database, settings.statements, () => UUID.randomUUID().toString)
        try { val found = new RuntimeInventory(client, settings.endpoint.database, settings.units).catalog(Nil); found.identity -> found.names.toSet }
        catch {
          case _: CollectionNotPermitted => throw ClickHouseSelectedFailures.refusal(ClickHouseDeclaredBootstrap.Reason.Grants)
          case failure: ClickHouseFailure if failure.kind == ClickHouseFailure.Kind.Layout => throw ClickHouseSelectedFailures.refusal(ClickHouseDeclaredBootstrap.Reason.Catalogue)
        }
      }
    }

  /** The inventory's condition, from the registry and the tables: the tables of both bound indexes and of each registered
    * width's pieces index (the serving profile in that space) all exist. */
  private[clickhouse] def covered(catalog: IndexProfileCatalog, registered: Vector[EmbeddingSpace], names: Set[String]): Boolean = {
    val serving = SearchUnits.profile(catalog.preferred)
    def pieces(profile: RetrievalProfile) = new ClickHouseRetrieval(SessionProjection.piecesNamespace, Some(profile), SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest)
    val heads = new ClickHouseRetrieval(SessionProjection.headsNamespace, None, SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest)
    val needed = pieces(serving).tables ++ heads.tables ++ registered.distinctBy(_.dimensions).flatMap(space => pieces(serving.copy(space = space)).tables)
    needed.forall(table => names(table.name))
  }

  /** Only the adoption that the import persisted: another declared embedding is not rebound to a historical transfer. */
  private def kept(resolution: EmbeddingResolution): IO[Unit] =
    IO.raiseUnless(resolution.decision.isInstanceOf[Adoption.Kept])(ClickHouseSelectedFailures.declaration)

  private def lent(settings: EngineConfig, config: Config, resolution: EmbeddingResolution, observed: Observed): Resource[IO, ClickHouseImportedStoreStart.Lent] =
    Resource.eval(kept(resolution)).flatMap(_ => ClickHouseImportedStoreStart.lent(settings, config, resolution, observed.probe, RunBounds)
      .adaptError { case NonFatal(error) => ClickHouseSelectedFailures.importing(error) })

  /** The serving start: the checked start's handle, with the namespaces that the import left unbound bound and the job
    * queue repaired as an ordinary start repairs it, in one writer ([[ClickHouseImportedQueue.serving]]). */
  def start(settings: EngineConfig, config: Config, resolution: EmbeddingResolution, observed: Observed): Resource[IO, ClickHouseDeclaredBootstrap.Ready] =
    lent(settings, config, resolution, observed).evalTap(handle => serving(handle).adaptError { case NonFatal(error) => ClickHouseSelectedFailures.importing(error) }).map(_.ready)

  /** Every serving, the first or a later one. In one snapshot the completion is read again, the namespaces are asked for
    * ([[ClickHouseImportedStoreEvidence.bindings]]: a rule row that is present is exact; an absent one is proved empty by
    * kind, and a namespace that holds data without its rule is refused) and the queue is read. Both bound and nothing
    * superseded or unfilled: nothing is written. Otherwise one writing unit repeats the readings on its own state, lays
    * out the lexical binding only of a namespace that is still unbound, and repairs the queue. A failure of the unit is
    * no success: the next start reads what is there. The count of its repair is not reported (the engine's own lines
    * are the ordinary start's). */
  private def serving(handle: ClickHouseImportedStoreStart.Lent): IO[Unit] =
    IO.blocking { ClickHouseImportedQueue.serving(handle.ready.native, handle.ready.catalog, handle.confirm); () }

  /** A strict command on the exact Store successor: the checked start (which writes nothing and never binds), the
    * occurrence of the observation compared once more on the lent engine, and then the command. */
  def strict(settings: EngineConfig, config: Config, resolution: EmbeddingResolution, observed: Observed, verb: ClickHouseStrictSearchCommands.Verb,
      print: String => Unit): Resource[IO, IO[Boolean]] =
    for {
      handle <- lent(settings, config, resolution, observed)
      _ <- Resource.eval(handle.engine.read { view =>
        handle.confirm(view)
        Check(ClickHouseStrictSearchCommands.occurrence(view) == observed.strict, ClickHouseHeldReading.OccurrenceChanged,
          "the deployment moved after the launcher observed it")
      })
    } yield ClickHouseSelectedStore.command(verb, handle.ready.native, handle.ready.catalog, Some(observed.probe.adoption), observed.strict, None,
      handle.confirm, print)
}
