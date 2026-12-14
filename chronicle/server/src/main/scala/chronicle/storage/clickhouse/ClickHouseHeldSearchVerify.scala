package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.{DomainError, HeldPiecesWork, HeldSearchVerify, IndexProfileCatalog, PublicationPieces}

/** The shared walk can verify resolved content without enumerating the stored partition. Until
  * the range reader is wired, a resolved publication is explicitly not a clean verdict. */
private[clickhouse] final class ClickHouseHeldSearchVerify(lane: HeldSearchVerify.Lane, beforeSecondLook: IO[Unit]) {
  import ClickHouseHeldReading.{Damage, NeedsSecondLook}
  import HeldSearchVerify.{Failure, Finding, Reading, Result, Step}

  // The neutral walk second-looks classified points; typed read exceptions otherwise bypass that path.
  // Reopen only this damaged publication, not the seek (which could now name a different address).
  private val checked = new HeldSearchVerify.Lane {
    def read[A](step: Step)(work: Reading => A): A = try lane.read(step)(work) catch {
      case first: NeedsSecondLook =>
        val at = first.at
        val same = try {
          lane.read(at.step)(_.borrow(at.id)((legacy, _) => legacy.subject()))
          false
        } catch { case second: NeedsSecondLook => second.at == at }
        if (!same) PublicationPieces.stale()
        at.damage match {
          case Damage.Legacy(reason) => throw new HeldPiecesWork.Invalid(reason)
          case Damage.HeadToken => throw DomainError(ClickHouseHeldSearchVerify.HeadToken, "installed head token disagrees with its receipt")
          case Damage.RangeSurplus => throw DomainError(ClickHouseHeldSearchVerify.RangeSurplus, "a stored range starts past the installed count")
        }
    }
  }

  def run(report: Finding => Unit): IO[Boolean] = IO.defer {
    var unproved = false
    new HeldSearchVerify(checked, beforeSecondLook).run { finding =>
      val reported = finding.result match {
        case Result.Unproved(_, Failure.Domain(ClickHouseHeldSearchVerify.HeadToken)) => finding.copy(result = Result.IndexHeader)
        case Result.Unproved(_, Failure.Domain(ClickHouseHeldSearchVerify.RangeSurplus)) => finding.copy(result = Result.RangeSurplus)
        case _ => finding
      }
      report(reported)
      finding.result match {
        case Result.HeldResolvedPrefix | Result.OrdinaryInstalled =>
          unproved = true
          report(Finding(finding.address, Result.Unproved(Step.Ranges, Failure.Domain(ClickHouseHeldSearchVerify.Ranges))))
        case _ => ()
      }
    }.map(clean => clean && !unproved)
  }
}

private[clickhouse] object ClickHouseHeldSearchVerify {
  private val HeadToken = "clickhouse-held-head-token"
  private val RangeSurplus = "clickhouse-held-ordinary-range-surplus"
  val Ranges = "clickhouse-ranges-not-inspectable"

  def on(storage: ClickHouseStorage, catalog: IndexProfileCatalog, expected: ClickHouseHeldReading.Witness,
      beforeSecondLook: IO[Unit]): ClickHouseHeldSearchVerify =
    new ClickHouseHeldSearchVerify(ClickHouseHeldReading.open(storage, catalog, expected), beforeSecondLook)
}
