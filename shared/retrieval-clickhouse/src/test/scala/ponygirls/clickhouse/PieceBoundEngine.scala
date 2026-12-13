package ponygirls.clickhouse

import cats.effect.{IO, Resource}
import scala.concurrent.duration.FiniteDuration

/** Same owned engine as the retrieval lane, with earlier collection floors for the off-lane measurement. */
object PieceBoundEngine {
  def open(db: TestDatabase, wire: Wire, horizon: FiniteDuration): Resource[IO, ClickHouseEngine] =
    ClickHouseEngine.over(wire, Engines.collecting(db, Engines.Units.duration, horizon, horizon), Pace.system)
}
