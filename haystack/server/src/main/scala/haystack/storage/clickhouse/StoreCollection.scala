package haystack.storage.clickhouse

import cats.effect.IO
import haystack.domain.Fault
import haystack.storage.HaystackStorage
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseStart, Collected, CollectionLimits, CollectionNotPermitted}
import ponygirls.retrieval.clickhouse.CollectionTables
import ponygirls.runtime.StartFailure
import scala.concurrent.duration.FiniteDuration

private[haystack] final class StoreCollection(engine: ClickHouseEngine, activityProjectId: String) {
  // The account adapter and Haystack itself store rows only in control. The floor uses this engine's writer queue,
  // as the other background writes do; the engine serializes passes, not removal and foreground requests.
  def once: IO[Collected] = engine.read { view =>
    if (!view.get(HaystackKinds.Store, HaystackKinds.LayoutKey).exists(_.body == HaystackKinds.LayoutVersion.toString))
      throw Fault("config", "collect-store requires a current ClickHouse store; migrate it first")
    if (!view.get(HaystackKinds.Store, HaystackKinds.ActivityKey).exists(_.body == activityProjectId))
      throw Fault("config", "activity namespace mismatch")
    CollectionTables.in(view, HaystackStorage.IndexNamespace)
  }.flatMap(engine.collect)

  def run(delay: IO[Unit], log: String => IO[Unit], error: String => IO[Unit]): IO[Nothing] =
    (delay *> IO.uncancelable { _ =>
      once.attempt.flatMap {
        case Right(report) => log("collection " + report.line)
        case Left(failure) => error(StoreCollection.failureLine(failure))
      }
    }).foreverM
}

private[haystack] object StoreCollection {
  // One pass per ordinary horizon, not per write: eligible versions wait at most one more interval when passes keep up.
  val Interval: FiniteDuration = CollectionLimits.production.horizon
  val Stage = "collect-store"
  val Help = "collect-store runs one ClickHouse pass; beside a writer it may remove at the recorded floor without moving it.\n" +
    "Before revert-store, stop the serving collector and wait for any standalone collect-store to finish; do not start collection during revert-store."
  val known: StartFailure.Known = {
    case refusal: CollectionNotPermitted =>
      ("collection-not-permitted", s"missing ${refusal.missing.mkString(", ")}; deleted data stays until the missing privileges are granted")
    case fault: Fault if fault.code == "config" => (fault.code, fault.message)
  }
  def failureLine(error: Throwable): String =
    StartFailure.line("haystack", Stage, StartFailure.classify(error, known.orElse(ClickHouseStart.known)), None)
}
