package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.{DomainError, HeldPiecesWork, HeldSearchVerify, IndexProfileCatalog, PublicationPieces}

/** The shared walk's verdict over this store's reading, which enumerates the stored ranges of every installed stage
  * (`ClickHouseHeldReading`): a resolved publication is clean only once they partition its count. The two-argument entrance takes the
  * walk's own page length; the other names it. */
private[clickhouse] final class ClickHouseHeldSearchVerify private (lane: HeldSearchVerify.Lane, beforeSecondLook: IO[Unit], rows: Option[Int]) {
  def this(lane: HeldSearchVerify.Lane, beforeSecondLook: IO[Unit]) = this(lane, beforeSecondLook, None)
  def this(lane: HeldSearchVerify.Lane, beforeSecondLook: IO[Unit], rows: Int) = this(lane, beforeSecondLook, Some(rows))
  import HeldSearchVerify.{Failure, Finding, Result}

  private val checked = ClickHouseHeldSearchVerify.secondLook(lane)

  def run(report: Finding => Unit): IO[Boolean] = IO.defer {
    // The source walk and the inverse walk of one run raise a damaged publication independently; a finding they raise
    // identically (the same address and the same result) is reported once, and any two that differ in either are both.
    val reported = scala.collection.mutable.Set.empty[Finding]
    rows.fold(new HeldSearchVerify(checked, beforeSecondLook))(n => new HeldSearchVerify(checked, beforeSecondLook, n)).run { finding =>
      val named = finding.result match {
        case Result.Unproved(_, Failure.Domain(ClickHouseHeldSearchVerify.HeadToken)) => finding.copy(result = Result.IndexHeader)
        case Result.Unproved(_, Failure.Domain(ClickHouseHeldSearchVerify.RangeSurplus)) => finding.copy(result = Result.RangeSurplus)
        case _ => finding
      }
      if (reported.add(named)) report(named)
    }
  }
}

private[clickhouse] object ClickHouseHeldSearchVerify {
  private val HeadToken = "clickhouse-held-head-token"
  private val RangeSurplus = "clickhouse-held-ordinary-range-surplus"

  /** The reading's signal of damage under an installed head, taken to its second look for every walk over it (the neutral walks do not know it); only the damaged publication is reopened, not the seek. */
  private[clickhouse] def secondLook(lane: HeldSearchVerify.Lane): HeldSearchVerify.Lane = new HeldSearchVerify.Lane {
    import ClickHouseHeldReading.{Damage, NeedsSecondLook}
    def read[A](step: HeldSearchVerify.Step)(work: HeldSearchVerify.Reading => A): A = try lane.read(step)(work) catch {
      case first: NeedsSecondLook =>
        val at = first.at
        val same = try {
          lane.read(at.step)(_.borrow(at.id)((legacy, _) => legacy.subject()))
          false
        } catch { case second: NeedsSecondLook => second.at == at }
        if (!same) PublicationPieces.stale()
        at.damage match {
          case Damage.Legacy(reason) => throw new HeldPiecesWork.Invalid(reason)
          case Damage.HeadToken => throw DomainError(HeadToken, "installed head token disagrees with its receipt")
          case Damage.RangeSurplus => throw DomainError(RangeSurplus, "a stored range starts past the installed count")
        }
    }
  }

  def on(storage: ClickHouseStorage, catalog: IndexProfileCatalog, expected: ClickHouseHeldReading.Witness,
      beforeSecondLook: IO[Unit]): ClickHouseHeldSearchVerify =
    new ClickHouseHeldSearchVerify(ClickHouseHeldReading.open(storage, catalog, expected), beforeSecondLook)
}
