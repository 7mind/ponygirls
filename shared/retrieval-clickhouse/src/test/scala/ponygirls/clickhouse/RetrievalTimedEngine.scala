package ponygirls.clickhouse

import cats.effect.{IO, Resource}

/** Let the adapter's owned-server tests observe a non-production timeout on the real engine wire. */
object RetrievalTimedEngine {
  def over(db: TestDatabase, wire: Wire, statements: StatementLimits): Resource[IO, ClickHouseEngine] =
    ClickHouseEngine.over(wire, Engines.config(db, Engines.Units).copy(statements = statements), Pace.system)
}
