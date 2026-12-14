package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.{Check, DomainError, HeldFillWalk, HeldSearchVerify, IndexProfileCatalog, SearchFill, SearchVerify}
import chronicle.EmbeddingLedger
import chronicle.plugins.StoreLaunch
import java.util.UUID
import ponygirls.clickhouse.{KeyRange, ReadView, Row}
import ponygirls.retrieval.AdoptedManifest
import ponygirls.retrieval.RetrievalUnit
import ponygirls.retrieval.clickhouse.{ClickHouseManifestHistory, ClickHouseManifestLedger}
import scala.concurrent.duration.FiniteDuration
import scala.util.Try

/** The strict maintenance commands of the selected ClickHouse launcher that act on a held deployment: `search-fill
  * [PACE_MS]` (the ordinary fill walk, then the held fill walk) and `search-verify-held`. A strict command never
  * bootstraps, adopts, repairs a layout or issues DDL: it reopens the archive the launcher observed, in its store or on its
  * ordinary disk (an ordinary root, ready and held by the caller; a transferred directory is never accepted).
  *
  * One command binds ONE occurrence of the deployment: the one the launcher's probe saw (the placed ledger entry or its
  * absence and the newest space change), compared in a single snapshot with the occurrence the command's own witness is
  * made from. Every unit of both walks, the held reading and the delivered verdict then compare that same witness; none
  * samples the deployment again. A deployment that moved away and came back is another occurrence, never the original. */
private[clickhouse] final class ClickHouseStrictSearchCommands private (storage: ClickHouseStorage, catalog: IndexProfileCatalog,
    saved: Option[AdoptedManifest], kept: ClickHouseHeldReading.Witness) {
  import ClickHouseStrictSearchCommands.*

  /** The ordinary walk, then the held walk, under the one witness. An ordinary error ends the command: its answer is
    * that error, and nothing of the held walk runs behind it. An ordinary walk that completed incompletely still
    * lets the held walk run. `between` is a place for a case, between the two walks. The answer is true only when both
    * walks completed with nothing left. */
  def fill(pace: FiniteDuration, print: String => Unit, between: IO[Unit] = IO.unit): IO[Boolean] = for {
    ordinary <- IO.defer {
      new ClickHouseSearchFillWalk(storage, catalog, saved, RetrievalUnit.MaxManifestPieces, SearchFill.Retries, SearchFill.RetryPause, Some(kept))
        .run(pace, print)
    }
    _ <- IO(print(ordinaryLine(ordinary)))
    _ <- between
    held <- heldFill(print)
    _ <- IO(print(finalLine(ordinary, held)))
  } yield ordinary && held

  private def heldFill(print: String => Unit): IO[Boolean] = IO.defer {
    var examined = 0L
    var quiet = 0L
    val lane = new ClickHouseHeldFillWalk(storage, catalog, kept)
    HeldFillWalk.run(lane, HeldLimits.sources, HeldLimits.advances, HeldLimits.revisits) { (id, result) =>
      examined += 1
      if (silent(result)) quiet += 1 else print(render(id, result))
    }.flatTap { done =>
      IO {
        print(s"search-fill-held results examined=$examined quiet=$quiet")
        print(heldLine(done))
      }
    }
  }

  /** The held verdict, independent of the fill, under the same witness. */
  def verifyHeld(print: String => Unit): IO[Boolean] = IO.defer {
    ClickHouseHeldSearchVerify.on(storage, catalog, kept, IO.sleep(SearchVerify.SecondLookPause)).run(finding => print(render(finding)))
      .flatTap(clean => IO(print(s"search-verify-held clean=$clean")))
  }
}

private[clickhouse] object ClickHouseStrictSearchCommands {
  /** What a strict command of this entrance asks, parsed from its arguments alone. */
  enum Verb {
    case Verify(pieces: Boolean)
    case Fill(pace: FiniteDuration)
    case VerifyHeld
  }

  /** The held walk's bounds: a page of sources, the advances of one turn and the revisits of a moved or busy source. */
  val HeldLimits: HeldFillWalk.Limits = HeldFillWalk.Limits(128, 128, SearchFill.Retries)

  /** Total over its input, and free of any contact with the store. An invalid argument (`config` for a pace, `invalid` for
    * the verifiers) and a verb this entrance does not have (`unavailable`) are different answers. */
  def parse(command: StoreLaunch.Command): Verb = command match {
    case StoreLaunch.Command("search-verify", Nil) => Verb.Verify(false)
    case StoreLaunch.Command("search-verify", List("pieces")) => Verb.Verify(true)
    case StoreLaunch.Command("search-verify", _) => throw DomainError("invalid", "invalid search-verify arguments")
    case StoreLaunch.Command("search-verify-held", Nil) => Verb.VerifyHeld
    case StoreLaunch.Command("search-verify-held", _) => throw DomainError("invalid", "invalid search-verify-held arguments")
    case StoreLaunch.Command("search-fill", arguments) => Verb.Fill(SearchFill.pace(arguments))
    case _ => throw DomainError("unavailable", "this ClickHouse entrance does not support that command")
  }

  /** The deployment as a probe sees it, without requiring a prepared archive: the placed ledger entry (or its absence) and
    * the newest space change row (or its absence). Placed entries and change orders only grow, so another
    * adoption of the identical manifest after a different one, or another change to the identical space, is not equal to
    * the one observed first. Two bounded reads of one snapshot. */
  final case class Occurrence(ledger: Option[ClickHouseManifestHistory.Entry], change: Option[Row])

  def occurrence(view: ReadView): Occurrence = Occurrence(latestLedger(view), view.range(SpaceChangeRow.latest).headOption)

  private def latestLedger(view: ReadView): Option[ClickHouseManifestHistory.Entry] = {
    val namespace = EmbeddingLedger.namespace
    val prefix = ClickHouseManifestHistory.nativeKey(namespace, 1L).dropRight(ClickHouseManifestLedger.PlaceDigits)
    def invalid(): Nothing = throw DomainError("clickhouse-held-ledger-invalid", "invalid ledger occurrence")
    view.range(KeyRange(ClickHouseManifestLedger.Kind, prefix, None, 1, reverse = true)).headOption.map { row =>
      val place = row.key.stripPrefix(prefix).toLongOption.filter(n => n > 0L && ClickHouseManifestHistory.nativeKey(namespace, n) == row.key)
        .getOrElse(invalid())
      try ClickHouseManifestHistory.get(view, namespace, place, view.maxAnswerBytes).getOrElse(invalid())
      catch {
        case _: ClickHouseManifestHistory.Limit | _: ClickHouseManifestHistory.InvalidRow => invalid()
      }
    }
  }

  /** Binds the command's one occurrence, in ONE snapshot and before anything is written: the launcher's check, the
    * probe's occurrence, a native placement (no archive root), and then the witness of the current layout, profile and
    * space, which refuses a database that was never prepared. Nothing here writes or prepares. */
  def bind(storage: ClickHouseStorage, catalog: IndexProfileCatalog, saved: Option[AdoptedManifest], probed: Occurrence,
      confirm: ReadView => Unit): ClickHouseStrictSearchCommands = bindOn(storage, catalog, saved, probed, None, confirm)

  /** As [[bind]] on a deployment whose archive root is `root` exactly: none (a native placement), or the ready root that the
    * caller holds. Any other root row, a root that was not ready included, is a binding failure and the command binds nothing. */
  def bindOn(storage: ClickHouseStorage, catalog: IndexProfileCatalog, saved: Option[AdoptedManifest], probed: Occurrence,
      root: Option[ClickHouseFileRows.Root], confirm: ReadView => Unit): ClickHouseStrictSearchCommands = {
    val witness = storage.reading { view =>
      confirm(view)
      Check(occurrence(view) == probed, ClickHouseHeldReading.OccurrenceChanged, "the deployment moved after the launcher observed it")
      if (ClickHouseFileRows.archiveRoot(view) != root) ClickHouseFileRows.bindingFailure()
      ClickHouseHeldReading.witnessOn(storage, view, catalog.preferred)
    }
    new ClickHouseStrictSearchCommands(storage, catalog, saved, witness)
  }

  /** The two commands that act on a held deployment, from the observation of the launcher to the verdict. */
  def run(verb: Verb, storage: ClickHouseStorage, catalog: IndexProfileCatalog, saved: Option[AdoptedManifest], probed: Occurrence,
      confirm: ReadView => Unit, print: String => Unit): IO[Boolean] = runOn(verb, storage, catalog, saved, probed, None, confirm, print)

  /** As [[run]] under the root `root` of [[bindOn]]. */
  def runOn(verb: Verb, storage: ClickHouseStorage, catalog: IndexProfileCatalog, saved: Option[AdoptedManifest], probed: Occurrence,
      root: Option[ClickHouseFileRows.Root], confirm: ReadView => Unit, print: String => Unit): IO[Boolean] =
    IO.blocking(bindOn(storage, catalog, saved, probed, root, confirm)).flatMap { commands =>
      verb match {
        case Verb.Fill(pace) => commands.fill(pace, print)
        case Verb.VerifyHeld => commands.verifyHeld(print)
        case Verb.Verify(_) => IO.raiseError(DomainError("internal", "ordinary verification is not a held command"))
      }
    }

  /** The three lines that end a fill: what each walk answered, then the conjunction that the command answers. */
  private[clickhouse] def ordinaryLine(done: Boolean): String = s"search-fill-ordinary complete=$done"
  private[clickhouse] def heldLine(done: Boolean): String = s"search-fill-held complete=$done"
  private[clickhouse] def finalLine(ordinary: Boolean, held: Boolean): String = s"search-fill final ordinary=$ordinary held=$held complete=${ordinary && held}"

  private def silent(result: HeldFillWalk.Result): Boolean = result match {
    case HeldFillWalk.Result.OrdinaryCurrent | HeldFillWalk.Result.RestoredCurrent | HeldFillWalk.Result.NoPublication => true
    case _ => false
  }

  private val Redacted = "<noncanonical>"
  private def canonical(raw: String): String = Try(UUID.fromString(raw)).toOption.filter(_.toString == raw).fold(Redacted)(_.toString)
  private def token(raw: String): String = if (raw.matches("[a-z0-9][a-z0-9_-]{0,63}")) raw else Redacted

  /** One source of the held walk as one line: the type of its result and a session address, never stored text. */
  private[clickhouse] def render(id: UUID, result: HeldFillWalk.Result): String = {
    import HeldFillWalk.Result.*
    val what = result match {
      case UnprovedAdmission(_, reason) => s"UnprovedAdmission(reason=$reason)"
      case HeldOmission(reason) => s"HeldOmission(reason=$reason)"
      case OrdinaryOmission(reason) => s"OrdinaryOmission(reason=$reason)"
      case OrdinaryHold(why) => s"OrdinaryHold($why)"
      case UnfencedWork(_, reason) => s"UnfencedWork(authority=$reason)"
      case Unreadable(_) => "Unreadable"
      case Rejected(_, why) => s"Rejected(code=${token(why.code)})"
      case other => other.toString
    }
    s"search-fill-held $what session=$id"
  }

  /** One held finding as one line: its types, and a session address only where it is a canonical UUID. */
  private[clickhouse] def render(finding: HeldSearchVerify.Finding): String = {
    import HeldSearchVerify.{Address, Failure, Result}
    def option[A](value: Option[A])(show: A => String): String = value.fold("-")(show)
    val where = finding.address match {
      case Address.Sources(after) => s"sources after=${option(after)(_.toString)}"
      case Address.Manifest(after) => s"manifest after=${option(after)(canonical)}"
      case Address.Inventories(heads, installed) => s"inventories source=$heads installed=$installed"
      case Address.Publication(id, slot, count) =>
        s"publication session=${canonical(id)} slot=${option(slot)(_.toString)} count=${option(count)(_.toString)}"
    }
    def failure(value: Failure): String = value match {
      case Failure.Port(code, reason) => s"Port(code=${token(code)} reason=${option(reason)(_.toString)})"
      case Failure.Store(kind) => s"Store($kind)"
      case Failure.Domain(code) => s"Domain(code=${token(code)})"
      case other => other.toString
    }
    val result = finding.result match {
      case Result.OrdinaryOmission(reason) => s"OrdinaryOmission($reason)"
      case Result.HeldOmission(reason) => s"HeldOmission($reason)"
      case Result.Legacy(reason) => s"Legacy($reason)"
      case Result.Unproved(step, because) => s"Unproved(step=$step failure=${failure(because)})"
      case other => other.toString
    }
    s"search-verify-held $result $where"
  }
}
