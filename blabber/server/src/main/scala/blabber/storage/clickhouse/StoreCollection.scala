package blabber.storage.clickhouse

import blabber.domain.ConfigFault
import blabber.retrieval.SearchIndex
import cats.effect.IO
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseStart, Collected, CollectionLimits, CollectionNotPermitted}
import ponygirls.retrieval.clickhouse.CollectionTables
import ponygirls.runtime.StartFailure
import scala.concurrent.duration.FiniteDuration

private[blabber] final class StoreCollection(engine: ClickHouseEngine, readers: Places) {
  // The account adapter and Blabber itself store rows only in control. The shared background reader's place is
  // released after inventory; only the floor joins the normal writer queue, and removal holds neither admission.
  def once: IO[Collected] = readers.run(engine.read { view =>
    ClickHouseTransfer.requireServable(view)
    if (StoreLayout.laid(view).isEmpty) throw ConfigFault("collect-store requires a current ClickHouse store; migrate it first")
    CollectionTables.in(view, SearchIndex.Namespace)
  }).flatMap(engine.collect)

  def run(delay: IO[Unit], log: String => IO[Unit], error: String => IO[Unit]): IO[Nothing] =
    (delay *> IO.uncancelable { _ =>
      once.attempt.flatMap {
        case Right(report) => log("collection " + report.line)
        case Left(failure) => error(StoreCollection.failureLine(failure))
      }
    }).foreverM
}

private[blabber] object StoreCollection {
  // One pass per ordinary horizon, not per write: eligible versions wait at most one more interval when passes keep up.
  val Interval: FiniteDuration = CollectionLimits.production.horizon
  val Stage = "collect-store"
  val Help = "collect-store runs one ClickHouse pass; beside a writer it may remove at the recorded floor without moving it."
  val known: StartFailure.Known = {
    case refusal: CollectionNotPermitted =>
      ("collection-not-permitted", s"missing ${refusal.missing.mkString(", ")}; deleted data stays until the missing privileges are granted")
    case fault: ConfigFault => ("config", fault.message)
    case refusal: blabber.storage.TransferRefused => (refusal.code, refusal.text)
  }
  def failureLine(error: Throwable): String =
    StartFailure.line("blabber", Stage, StartFailure.classify(error, known.orElse(ClickHouseStart.known)), None)
}
