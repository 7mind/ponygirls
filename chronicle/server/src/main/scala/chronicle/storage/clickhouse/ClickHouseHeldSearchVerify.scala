package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.{HeldSearchVerify, IndexProfileCatalog}

/** The shared walk can verify resolved content without enumerating the stored partition. Until
  * the range reader is wired, a resolved publication is explicitly not a clean verdict. */
private[clickhouse] final class ClickHouseHeldSearchVerify(lane: HeldSearchVerify.Lane, beforeSecondLook: IO[Unit]) {
  import HeldSearchVerify.{Failure, Finding, Result, Step}

  def run(report: Finding => Unit): IO[Boolean] = IO.defer {
    var unproved = false
    new HeldSearchVerify(lane, beforeSecondLook).run { finding =>
      report(finding)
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
  val Ranges = "clickhouse-ranges-not-inspectable"

  def on(storage: ClickHouseStorage, catalog: IndexProfileCatalog, expected: ClickHouseHeldReading.Witness,
      beforeSecondLook: IO[Unit]): ClickHouseHeldSearchVerify =
    new ClickHouseHeldSearchVerify(ClickHouseHeldReading.open(storage, catalog, expected), beforeSecondLook)
}
