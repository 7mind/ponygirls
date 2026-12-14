package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.{Check, Config, DomainError, EmbeddingResolution, NativeStoreSettings}
import chronicle.storage.clickhouse.ClickHouseDeclaredBootstrap.Witness
import chronicle.storage.transfer.Manifest.Bounds
import ponygirls.clickhouse.EngineConfig
import ponygirls.retrieval.Adoption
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
  * '''Serving.''' The checked start lends one native handle that has written nothing. Namespaces that the import left
  * unbound are bound by this entrance on that handle, once, and only if each is proved empty ([[bind]]); a bound
  * namespace is not written. Nothing is repaired, no owner mutation is replayed and nothing is adopted.
  *
  * '''Strict commands''' reopen on the same checked start and never bind. A transferred directory (a Files
  * reservation, a hand-off, a file root) is refused by the observation: no disk is opened here.
  *
  * '''Reads''' (the engine reads the remainder of a key prefix and whole granules; a `LIMIT` bounds nothing, the prefix does):
  *  - the observation: the completion's (`ClickHouseImportedStoreEvidence.facts`, its prefixes are stated there) and, in the
  *    same snapshot, the ledger's namespace prefix, newest row, reversed, and the exact key of that entry, and the newest
  *    space-change row (`SpaceChangeRow.latest`, one row);
  *  - the first serving binding and the strict commands' acquisition: that completion again (`confirm`, the same reads),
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
    * database is the one that probe saw, by name and by native identity: another is a change after the observation. */
  def observe(settings: EngineConfig, placement: NativeStoreSettings.Placement, witness: Witness): IO[Observed] =
    ClickHouseImportedStoreStart.probing(settings)(ClickHouseStrictSearchCommands.occurrence).adaptError { case NonFatal(error) => ClickHouseSelectedFailures.importing(error) }
      .flatMap { (probe, strict) =>
        val facts = probe.occurrence.facts
        IO {
          if (facts.database != witness.database || facts.identity != witness.identity) throw ClickHouseSelectedFailures.refusal(ClickHouseDeclaredBootstrap.Reason.Moved)
          // A Store import is started in the store; a disk is the placement of another archive.
          if (placement != NativeStoreSettings.Placement.InStore) throw ClickHouseSelectedFailures.refusal(ClickHouseDeclaredBootstrap.Reason.Placement)
          new Observed(probe, strict)
        }
      }

  /** Only the adoption that the import persisted: another declared embedding is not rebound to a historical transfer. */
  private def kept(resolution: EmbeddingResolution): IO[Unit] =
    IO.raiseUnless(resolution.decision.isInstanceOf[Adoption.Kept])(ClickHouseSelectedFailures.declaration)

  private def lent(settings: EngineConfig, config: Config, resolution: EmbeddingResolution, observed: Observed): Resource[IO, ClickHouseImportedStoreStart.Lent] =
    Resource.eval(kept(resolution)).flatMap(_ => ClickHouseImportedStoreStart.lent(settings, config, resolution, observed.probe, RunBounds)
      .adaptError { case NonFatal(error) => ClickHouseSelectedFailures.importing(error) })

  /** The serving start: the checked start's handle, with the namespaces that the import left unbound bound. */
  def start(settings: EngineConfig, config: Config, resolution: EmbeddingResolution, observed: Observed): Resource[IO, ClickHouseDeclaredBootstrap.Ready] =
    lent(settings, config, resolution, observed).evalTap(handle => bind(handle).adaptError { case NonFatal(error) => ClickHouseSelectedFailures.importing(error) }).map(_.ready)

  /** The first serving binding. In one snapshot the completion is read again and the namespaces are asked for
    * ([[ClickHouseImportedStoreEvidence.bindings]]: a rule row that is present is exact; an absent one is proved empty by
    * kind, and a namespace that holds data without its rule is refused). Both bound: nothing is written. Otherwise one
    * writing unit repeats both readings on its own state, and only if a namespace is still unbound lays out the lexical
    * binding of both (the serving initialization, which validates a bound one). A failure of the unit is no success: the
    * next start reads what is there. */
  private def bind(handle: ClickHouseImportedStoreStart.Lent): IO[Unit] = IO.blocking {
    val native = handle.ready.native
    val catalog = handle.ready.catalog
    val units = native.searchUnits.getOrElse(throw DomainError("internal", "joined ClickHouse storage was not bound"))
    val done = native.reading { view =>
      handle.confirm(view)
      ClickHouseImportedStoreEvidence.bindings(view, catalog)
    }
    if (!done) native.writing { view =>
      handle.confirm(view)
      if (!ClickHouseImportedStoreEvidence.bindings(view, catalog)) units.initialize(view)
    }
  }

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
